// BLE GATT link, see ble_link.h. Host: h2zero NimBLE-Arduino 2.5.x, buffer sizes in nimble_cfg.h.
//
// Send path: replies and status go through a queue drained by one TX task (callers never block on
// the radio); video is sent from the video task and always yields to them. NimBLE's NOTIFY_TX event
// fires when a notify is queued in the host, not when it is on air, so it cannot pace anything.
// Video is paced on the controller's ACL credits instead (the host's count, returned by HCI Number
// of Completed Packets): while commands flow, at most VIDEO_CTRL_PKTS packets in the controller, so a
// reply or an ATT write response never queues behind more than ~2 KB of video. It also leaves MBUF_RESERVE host
// blocks free, and never sends while a reply or status is waiting.
#include "ble_link.h"
#include "ble_hid.h"
#include "ble_hid_target.h"
#include "ble_slots.h"
#include "hid_mode.h"
#include "src/hid/unicode.h"
#include <atomic>
#include <utility>
#include <esp_heap_caps.h>
#include <esp_mac.h>
#include <NimBLEDevice.h>
#include <Preferences.h>
#include "nimble/nimble/host/include/host/ble_hs.h"
extern "C" {
#include "nimble/nimble/host/src/ble_hs_priv.h"  // one link's ATT channel (hideHidFrom), its security procedure (smState)
}
#include "netcfg.h"
#include "cli_link.h"
#include "src/cli/cli_proto.h"
#include "logbuf.h"

static_assert(MYNEWT_VAL(MSYS_1_BLOCK_COUNT) == 64 && MYNEWT_VAL(MSYS_1_BLOCK_SIZE) == 320,
              "nimble_cfg.h not applied: build with hardware/flash.sh");
static_assert(MYNEWT_VAL(MSYS_2_BLOCK_COUNT) == 0 && MYNEWT_VAL(BLE_TRANSPORT_ACL_FROM_LL_COUNT) == 24, "nimble_cfg.h");
static_assert(MYNEWT_VAL(BLE_STORE_MAX_BONDS) == 8, "nimble_cfg.h: bond slots");
static_assert(MYNEWT_VAL(BLE_ATT_PREFERRED_MTU) == 517 && MYNEWT_VAL(BLE_HS_LOG_LVL) == 5, "nimble_cfg.h");
static_assert(MYNEWT_VAL(BLE_MAX_CONNECTIONS) == 5 && !MYNEWT_VAL(BLE_ROLE_OBSERVER), "nimble_cfg.h: handles");
static_assert(!MYNEWT_VAL(BLE_EXT_ADV), "nimble_cfg.h: one legacy advertising set");
static_assert(MYNEWT_VAL(BLE_L2CAP_COC_MAX_NUM) == 1 && MYNEWT_VAL(BLE_L2CAP_COC_MPS) == 247, "nimble_cfg.h");

#define UUID(s) "6e400001-a9e8-4b1b-9c39-6d6f8a3c" s
const size_t CMD_MAX = 512;
const uint32_t SLOW_REPLY_MS = 250;
const size_t TEXT_MAX = 514;               // MTU 517 - 3
const uint32_t VIDEO_TIMEOUT_MS = 1500;    // a full buffer waits; only a stalled link drops the chunk
const uint32_t REPLY_TIMEOUT_MS = 3000;    // replies retry this long (video is paused meanwhile)
const uint32_t STATUS_TIMEOUT_MS = 500;    // a newer status replaces it a second later anyway
const int MBUF_RESERVE = 16;               // of 64 msys blocks; video never takes these
const int VIDEO_CTRL_PKTS = 8;             // ACL packets video may have in the controller while commands flow
const uint32_t CMD_ACTIVE_MS = 1000;       // ... i.e. for this long after a `cmd` write; otherwise all of them
const int MBUF_DATA = MYNEWT_VAL(MSYS_1_BLOCK_SIZE) - 16;  // payload per block (16 B mbuf header)
// Up to MAX_PEERS centrals at once: the phone's app, plus a computer (the esp32agent CLI, or a debug harness).
const int MAX_PEERS = 2;
const uint32_t PLAIN_GRACE_MS = 15000;     // a link with no job by then (ble_slots.h) is dropped
// One legacy advertising set wears one identity at a time: the app's (public address, service 0000) or the CLI's
// (a random static address made at boot, service 0010; it never bonds, so no central holds a stale bond for it,
// docs/cli-protocol.md). Two sets at once need extended advertising, which cost ~9 KB of internal RAM (2026-10-21).
// A link up on one identity advertises the other; with none, the app's holds 3/4 of each second (ble_slots.h).
const uint32_t ADV_CYCLE_MS = 1000, ADV_CLI_MS = 250;

enum { CH_REPLY, CH_STATUS, CH_VIDEO, CH_CLI, CH_COUNT };

struct Command {
#ifdef HID_TRANSPORT_BLE
  uint32_t hidSession;
#endif
  char origin;
  bool tooLong;
  uint32_t recv;  // millis() when it came in, so a slow reply can say where its time went
  char line[CMD_MAX - 1];
};

struct Text {
  char dest;  // FROM_APP or FROM_CLI: whose reply this is
  uint16_t len;
  uint32_t recv, ran, queued;  // a reply's command: when it came in, ms it waited and ran (0: not a command reply)
  char s[TEXT_MAX];
};

static NimBLEServer *server;
static NimBLECharacteristic *chars[CH_COUNT], *netChar, *cliIn, *cliInNR;
static QueueHandle_t cmdQueue, replyQueue;
static SemaphoreHandle_t statusLock;
static Text statusText;
static String cliStatus;
static bool statusDirty, cliStatusDirty;
static volatile uint32_t connAt[MAX_PEERS];
static volatile bool paired[MAX_PEERS];    // a pairing ran on the link: its bond is saved again (saveBond)
static volatile bool tuneDue[MAX_PEERS];   // a bonded phone's link: tuned once encrypted (tuneLink)
static volatile uint32_t tuneAt[MAX_PEERS];
static std::atomic<int> ctrlPending;  // replies queued or sending + a status waiting; video yields to them
static volatile int peers[MAX_PEERS] = {-1, -1};
static volatile bool subscribed[MAX_PEERS][CH_COUNT];
#ifdef HID_TRANSPORT_BLE
static std::atomic<int> trustedPhone[MAX_PEERS] = {-1, -1};
static bool hidSubscribed[MAX_PEERS];  // Only accessed by NimBLE subscription, authentication and disconnect callbacks.
#endif
static uint32_t winStart, winBytes;  // touched by the video task only
static volatile uint32_t kbps;
static std::atomic<uint32_t> drops, replyDrops;
static std::atomic<uint32_t> videoNotifies, videoBytes, notifyWaits, maxNotifyWait;  // ble_diag
static volatile uint32_t lastCmdMs;  // last command or computer frame: answers are expected, keep video's share small
static volatile uint32_t appSeenMs;  // last command from the app that drives the phone
// An app that only pings (every 2 s, in the background too) and logs is idle and lets the CLI in; its next real
// command takes the board back (2026-10-21: the app in the background held the board for good).
const uint32_t APP_IDLE_MS = 10000;

// "<id> <command>": anything but ping, log and the keep-awake nudge (move 1 0, move -1 0) is the app at work.
static bool appWorks(const String &line) {
  int sp = line.indexOf(' ');
  String cmd = sp < 0 ? line : line.substring(sp + 1);
  return cmd != "ping" && !cmd.startsWith("log ") && cmd != "move 1 0" && cmd != "move -1 0" &&
         !cmd.startsWith("hear")  // sharing what it heard with the CLI doesn't take the phone from it
#ifdef M5_STOPWATCH
         && !cmd.startsWith("ui ") && !cmd.startsWith("voice ") && !cmd.startsWith("picks ") && !cmd.startsWith("answer")  // nor what the screen shows
#endif
      ;
}

#if DEBUG_SERIAL
#define BLE_LOG(...) Serial.printf("ble: " __VA_ARGS__)
#else
#define BLE_LOG(...) ((void)0)
#endif

// New phones may pair only this long after power-on (the board is powered by the phone it plugs into, so
// setup always falls in it). Later, only phones bonded before can connect: nobody nearby can pair and drive it.
const uint32_t PAIR_WINDOW_MS = 3 * 60 * 1000;
static uint32_t pairOpened;  // power-on, or the last unpair
static NimBLEAddress known[8];  // bonds at boot plus those made in the window
static int knownCount;

static bool isKnown(const NimBLEAddress &a) {
  for (int i = 0; i < knownCount; i++)
    if (known[i] == a) return true;
  return false;
}

// Commands and notifications need an encrypted (bonded) link: a stranger's plain link gets nothing.
static bool encrypted(int h) {
  ble_gap_conn_desc d;
  return h >= 0 && ble_gap_conn_find(h, &d) == 0 && d.sec_state.encrypted;
}

static bool appLink(int handle) {
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) return ble_hid_allows(handle);
#endif
  return encrypted(handle);
}

static int slotOf(int h) {
  for (int i = 0; i < MAX_PEERS; i++)
    if (peers[i] == h) return i;
  return -1;
}

// The peer's slot, claimed on first sight: a bonded central's restored subscriptions (and its
// encryption) can be reported before onConnect, and must not be lost.
static int slotFor(int h) {
  int i = slotOf(h);
  if (i < 0 && (i = slotOf(-1)) >= 0) {
    for (int c = 0; c < CH_COUNT; c++) subscribed[i][c] = false;
    connAt[i] = millis();  // its grace starts now, not at the last link's onConnect
    peers[i] = h;
  }
  return i;
}

#ifdef HID_TRANSPORT_BLE
// The phones: bonded centrals that used the app (subscribed to its replies or status). Only they may be the keyboard
// target. macOS bonds to the board as a keyboard too and reconnects on its own: as the target it counted as a job,
// so it held a slot for good, the CLI could not link and the iPhone's app was refused (#199). Kept in NVS, so after a
// reboot the phone is the target before its app opens. With none recorded yet (a board updated from an older build),
// any bonded central may be the target, as before; the phone's first app link records it.
static NimBLEAddress phones[8];
static int phoneCount;

static bool isPhone(const NimBLEAddress &a) {
  for (int i = 0; i < phoneCount; i++)
    if (phones[i] == a) return true;
  return false;
}

static void savePhones() {
  ble_addr_t raw[8];
  for (int i = 0; i < phoneCount; i++) raw[i] = *phones[i].getBase();
  Preferences p;
  p.begin("blephone", false);
  if (phoneCount) p.putBytes("a", raw, phoneCount * sizeof *raw);
  else p.remove("a");  // putBytes writes nothing for zero bytes
  p.end();
}

static void loadPhones() {
  ble_addr_t raw[8];
  Preferences p;
  p.begin("blephone", true);
  size_t n = p.getBytesLength("a") / sizeof *raw;
  if (n > 8 || p.getBytes("a", raw, n * sizeof *raw) != n * sizeof *raw) n = 0;
  p.end();
  for (phoneCount = 0; phoneCount < int(n); phoneCount++) phones[phoneCount] = NimBLEAddress(raw[phoneCount]);
}

bool ble_hid_trusted(int handle) {
  ble_gap_conn_desc link;
  if (handle < 0 || ble_gap_conn_find(handle, &link) != 0 || link.our_ota_addr.type != BLE_ADDR_PUBLIC ||
      !link.sec_state.bonded || !link.sec_state.encrypted) return false;
  if (phoneCount && !isPhone(NimBLEAddress(link.peer_id_addr))) return false;
  for (const auto &phone : trustedPhone) if (phone.load() == handle) return true;
  return false;
}

// Records the slot's central as a phone once its app subscription and its encryption are both in (either may come
// first). A central that is no phone loses the target to it: dropped, the target passes on in onDisconnect.
static void notePhone(int slot) {
  int h = peers[slot];
  ble_gap_conn_desc d;
  if (h < 0 || !(subscribed[slot][CH_REPLY] || subscribed[slot][CH_STATUS]) || ble_gap_conn_find(h, &d) != 0 ||
      d.our_ota_addr.type != BLE_ADDR_PUBLIC || !d.sec_state.bonded || !d.sec_state.encrypted) return;
  NimBLEAddress a(d.peer_id_addr);
  if (isPhone(a)) return;
  if (phoneCount == 8) memmove(phones, phones + 1, --phoneCount * sizeof *phones);  // the oldest goes
  phones[phoneCount++] = a;
  savePhones();
  board_log("ble: conn %d: the app's phone (%d known), the keyboard target from now on", h, phoneCount);
  int owner = BleHidTarget::peer(ble_hid_session());
  if (owner >= 0 && owner != h && !ble_hid_trusted(owner)) {
    board_log("ble: conn %d: keyboard target that is no phone, dropped", owner);
    server->disconnect(owner);
  }
  ble_hid_claim(h, hidSubscribed[slot]);
}

void ble_hid_subscribe(uint16_t handle, bool on) {
  int slot = on ? slotFor(handle) : slotOf(handle);
  if (slot < 0) return;
  hidSubscribed[slot] = on;
  if (on) ble_hid_claim(handle, true);
  else ble_hid_release_target(handle);
}
#endif

static int peerCount() {
  int n = 0;
  for (int i = 0; i < MAX_PEERS; i++) n += peers[i] >= 0;
  return n;
}

static int indexOf(NimBLECharacteristic *c) {
  for (int i = 0; i < CH_COUNT; i++)
    if (chars[i] == c) return i;
  return -1;
}

static bool anySubscribed(int ch) {
  for (int i = 0; i < MAX_PEERS; i++)
    if (peers[i] >= 0 && subscribed[i][ch]) return true;
  return false;
}

static void advertise();

// The identity a link came in on: our own address on it is the CLI's random one, or the public one.
static bool viaCli(int h) {
  ble_gap_conn_desc d;
  return h >= 0 && ble_gap_conn_find(h, &d) == 0 && d.our_ota_addr.type == BLE_ADDR_RANDOM;
}

static void logConn(const char *what, NimBLEConnInfo &ci) {
  BLE_LOG("%s conn %u: interval %.2f ms, latency %u, timeout %u ms, mtu %u, %s\n", what, ci.getConnHandle(),
          ci.getConnInterval() * 1.25f, ci.getConnLatency(), ci.getConnTimeout() * 10u, ci.getMTU(),
          ci.isEncrypted() ? (ci.isBonded() ? "encrypted+bonded" : "encrypted") : "plain");
}

// The central's identity (its random address resolved through a bond) is one the board bonded with.
static bool knownPeer(int h) {
  ble_gap_conn_desc d;
  return ble_gap_conn_find(h, &d) == 0 && isKnown(NimBLEAddress(d.peer_id_addr));
}

// NimBLE's security manager procedure on the link (a pairing, or a bonded phone's encryption start), if any.
static int smState(int h) {
  if (h < 0) return BLE_SM_PROC_STATE_NONE;
  ble_hs_lock();
  ble_sm_proc *proc = ble_sm_proc_find(h, BLE_SM_PROC_STATE_NONE, -1, nullptr);
  int state = proc ? proc->state : BLE_SM_PROC_STATE_NONE;
  ble_hs_unlock();
  return state;
}

// NimBLE's NVS store writes a bond only when the number of bonds changes (ble_store_nvs.c). A phone that had a bond
// here and paired again (it had forgotten the board) got its new keys in RAM only; the next boot brought the old ones
// back, the phone's encryption failed and Android dropped the board. Taking the bond out and putting it back moves the
// count both ways, so NVS holds the new keys.
static void saveBond(const NimBLEAddress &a) {
  ble_store_key_sec key{};
  key.peer_addr = *a.getBase();
  ble_store_value_sec ours, peer;
  if (ble_store_read_our_sec(&key, &ours) || ble_store_read_peer_sec(&key, &peer)) return;
  ble_store_delete_our_sec(&key);
  ble_store_delete_peer_sec(&key);
  if (ble_store_write_our_sec(&ours) || ble_store_write_peer_sec(&peer))
    board_log("ble: %s: bond not saved, the phone may need to pair again after a restart", a.toString().c_str());
}

// 15 ms interval, no latency, 4 s supervision; reliable 1M PHY; DLE 251. A bonded phone's link is tuned only once
// it is encrypted: Android starts encryption as it connects, and the parameter update running into it ended the link
// 7 s later (supervision timeout, "BTA_HH_ERR_SEC" on the phone) on most reconnects of our test Android phone.
static void tuneLink(uint16_t h) {
  // Keep the connection on 1M: forcing 2M makes weak links repeatedly time out.
  server->setDataLen(h, 251);
  server->updateConnParams(h, 12, 12, 0, 400);
}

class ServerCb : public NimBLEServerCallbacks {
  void onConnect(NimBLEServer *s, NimBLEConnInfo &ci) override {
    int i = slotFor(ci.getConnHandle());
    if (i < 0) { s->disconnect(ci.getConnHandle()); return; }
    connAt[i] = millis();
    logConn("connect", ci);
    paired[i] = false;
    tuneDue[i] = false;
    if (ble_tune_at_connect(knownPeer(ci.getConnHandle()))) tuneLink(ci.getConnHandle());
    else tuneDue[i] = true, tuneAt[i] = millis();
    advertise();  // advertising stopped with this link; go on as the other side, while there is room
  }
  void onDisconnect(NimBLEServer *s, NimBLEConnInfo &ci, int reason) override {
    int i = slotOf(ci.getConnHandle());
    if (i >= 0) {
#ifdef HID_TRANSPORT_BLE
      trustedPhone[i] = -1;
      hidSubscribed[i] = false;
      ble_hid_disconnected(ci.getConnHandle());
#endif
      for (int c = 0; c < CH_COUNT; c++) subscribed[i][c] = false;
      peers[i] = -1;
      paired[i] = tuneDue[i] = false;
      cli_reset(i);
#ifdef HID_TRANSPORT_BLE
      for (int j = 0; j < MAX_PEERS; j++)  // the target passes to a phone still subscribed to it
        if (peers[j] >= 0 && hidSubscribed[j]) ble_hid_claim(peers[j], true);
#endif
    }
    BLE_LOG("disconnect conn %u, reason 0x%x\n", ci.getConnHandle(), reason);
    advertise();
  }
  void onMTUChange(uint16_t mtu, NimBLEConnInfo &ci) override { BLE_LOG("conn %u: mtu %u\n", ci.getConnHandle(), mtu); }
  void onConnParamsUpdate(NimBLEConnInfo &ci) override { logConn("params", ci); }
  void onPhyUpdate(NimBLEConnInfo &ci, uint8_t tx, uint8_t rx) override {
    BLE_LOG("conn %u: phy tx %uM rx %uM\n", ci.getConnHandle(), tx, rx);
  }
  void onAuthenticationComplete(NimBLEConnInfo &ci) override {
    logConn("security", ci);
    int s = slotOf(ci.getConnHandle());
    if (s >= 0 && tuneDue[s]) tuneDue[s] = false, tuneLink(ci.getConnHandle());
    if (!ci.isEncrypted()) return;
    NimBLEAddress a = ci.getIdAddress();
    if (!isKnown(a)) {
      if (millis() - pairOpened >= PAIR_WINDOW_MS || knownCount >= 8) {
        BLE_LOG("conn %u: new phone outside the pairing window, refused\n", ci.getConnHandle());
        NimBLEDevice::deleteBond(a);
        server->disconnect(ci.getConnHandle());
        return;
      }
      known[knownCount++] = a;
    }
    if (s >= 0 && paired[s]) paired[s] = false, saveBond(a);
#ifdef HID_DUAL
    // First boot in a new input mode: the HID service at the end of the table came or went. Tell the bonded
    // phone to read the table again (the app's own services keep their handles: they come first).
    if (hid_mode_changed()) {
      board_log("ble: conn %u: input mode changed, service-changed indication", ci.getConnHandle());
      server->sendServiceChangedIndication();
      hid_mode_told();  // once: every reconnect re-sending it made iOS drop the cached services again
    }
#endif
#ifdef HID_TRANSPORT_BLE
    // A restored subscription can arrive before encryption. Bind the trusted phone only after both.
    int slot = hid_ble() ? slotFor(ci.getConnHandle()) : -1;
    if (slot >= 0) {
      trustedPhone[slot] = ci.getConnHandle();
      notePhone(slot);
      ble_hid_claim(ci.getConnHandle(), hidSubscribed[slot]);
    }
#endif
  }
};

class CharCb : public NimBLECharacteristicCallbacks {
  void onWrite(NimBLECharacteristic *c, NimBLEConnInfo &ci) override {
    const NimBLEAttValue &raw = c->getValue();
    if (c == cliIn || c == cliInNR) {
      // A computer's frame (pair, hello, a command): its ATT response and our answer go before video. The handshake
      // answers from this task, outside the reply queue, so it holds video off itself; a starved HELLO dropped the
      // link after 15 s (2026-11-30).
      lastCmdMs = millis();
      ctrlPending++;
      cli_on_frame(slotFor(ci.getConnHandle()), raw.data(), raw.length());
      ctrlPending--;
      return;
    }
    String v(raw.c_str(), raw.length());
    if (!ci.isEncrypted()) return;
#ifdef HID_TRANSPORT_BLE
    if (hid_ble() && !ble_hid_allows(ci.getConnHandle())) return;
#endif
    if (c == netChar) { net_request(v); return; }
    if (unicode_payload(v.c_str(), v.length()) > v.length()) v.trim();
    if (appWorks(v)) appSeenMs = millis() | 1;
    ble_push_cmd(FROM_APP, v.c_str(), v.length());
  }
  void onRead(NimBLECharacteristic *c, NimBLEConnInfo &ci) override {
#ifdef HID_TRANSPORT_BLE
    if (hid_ble() && !ble_hid_allows(ci.getConnHandle())) {
      c->setValue("{}");
      return;
    }
    if (c == chars[CH_STATUS]) {
      xSemaphoreTake(statusLock, portMAX_DELAY);
      c->setValue(reinterpret_cast<const uint8_t *>(statusText.s), statusText.len);
      xSemaphoreGive(statusLock);
      return;
    }
#endif
    if (c != netChar) return;
    String j = net_json();
    c->setValue((const uint8_t *)j.c_str(), j.length());
  }
  void onSubscribe(NimBLECharacteristic *c, NimBLEConnInfo &ci, uint16_t sub) override {
    int i = indexOf(c), p = sub & 1 ? slotFor(ci.getConnHandle()) : slotOf(ci.getConnHandle());
    if (i >= 0 && p >= 0) subscribed[p][i] = sub & 1;
#ifdef HID_TRANSPORT_BLE
    if (hid_ble() && p >= 0 && (sub & 1) && (i == CH_REPLY || i == CH_STATUS)) notePhone(p);
#endif
    BLE_LOG("conn %u: %s %s\n", ci.getConnHandle(), sub & 1 ? "subscribed" : "unsubscribed",
            i == CH_REPLY ? "reply" : i == CH_STATUS ? "status" : i == CH_VIDEO ? "video" : "cli");
  }
};

static CharCb charCb;

#ifdef HID_TRANSPORT_BLE
// A computer on the CLI identity must never see the keyboard service. macOS asks its user to pair with any HID
// service it finds ("Connection Request from: Manina04"), even with nothing encrypted to read: the web Playground's
// link waited on that dialog and dropped (no answer in 30 s), and a click on Connect bonded the Mac as a keyboard
// (2026-11-30). The GATT table is one for both identities, so each request on a CLI-identity link runs with the HID
// service hidden; the host task handles one ATT request at a time, so the phone's link never sees it hidden.
static ble_l2cap_rx_fn *attRx;  // NimBLE's own ATT receive, the same for every link

static int cliAttRx(ble_l2cap_chan *chan) {
  uint16_t svc = hid_ble() ? ble_hid_service_handle() : 0;
  if (svc) ble_gatts_svc_set_visibility(svc, 0);
  int rc = attRx(chan);
  if (svc) ble_gatts_svc_set_visibility(svc, 1);
  return rc;
}

static void hideHidFrom(uint16_t h) {
  ble_hs_lock();
  ble_hs_conn *conn = ble_hs_conn_find(h);
  ble_l2cap_chan *chan = conn ? ble_hs_conn_chan_find_by_scid(conn, BLE_L2CAP_CID_ATT) : nullptr;
  if (chan && chan->rx_fn != cliAttRx) {
    attRx = chan->rx_fn;
    chan->rx_fn = cliAttRx;
  }
  ble_hs_unlock();
}
#endif

static bool viaCli(int h);

static int onGap(ble_gap_event *e, void *) {
#ifdef HID_TRANSPORT_BLE
  // Before the link's first ATT request: the connect event comes ahead of its data, on the same host task.
  if (e->type == BLE_GAP_EVENT_CONNECT && e->connect.status == 0 && viaCli(e->connect.conn_handle))
    hideHidFrom(e->connect.conn_handle);
#endif
#if DEBUG_SERIAL  // NimBLEServerCallbacks has no data-length, encryption-status or raw subscribe event
  if (e->type == BLE_GAP_EVENT_DATA_LEN_CHG)
    BLE_LOG("data length tx %u B / %u us, rx %u B / %u us\n", e->data_len_chg.max_tx_octets,
            e->data_len_chg.max_tx_time, e->data_len_chg.max_rx_octets, e->data_len_chg.max_rx_time);
  if (e->type == BLE_GAP_EVENT_ENC_CHANGE) BLE_LOG("conn %u: enc change status %d\n", e->enc_change.conn_handle, e->enc_change.status);
  if (e->type == BLE_GAP_EVENT_SUBSCRIBE)
    BLE_LOG("conn %u: subscribe attr %u notify %d reason %d\n", e->subscribe.conn_handle, e->subscribe.attr_handle,
            e->subscribe.cur_notify, e->subscribe.reason);
  if (e->type == BLE_GAP_EVENT_REPEAT_PAIRING) BLE_LOG("conn %u: repeat pairing\n", e->repeat_pairing.conn_handle);
#endif
  return 0;
}

extern "C" uint16_t ble_hs_hci_avail_pkts;  // free controller ACL buffers (NimBLE host, ble_hs_hci.c)
static uint16_t ctrlMax;                     // the controller's total, read at boot with no links up

// A computer linked on the CLI's identity whose session is not up yet: its setup (MTU, subscribe, PAIR/HELLO and
// their ATT responses) is on the air, so video keeps to its small share until the handshake is done.
static bool computerLinking() {
  for (int i = 0; i < MAX_PEERS; i++)
    if (peers[i] >= 0 && viaCli(peers[i]) && !cli_authed(i)) return true;
  return false;
}

// Room for a video notify of n bytes in the controller: its ACL fragments plus those already in flight.
static bool ctrlRoom(size_t n) {
  if (ble_hs_hci_avail_pkts > ctrlMax) ctrlMax = ble_hs_hci_avail_pkts;
  bool cmds = millis() - lastCmdMs < CMD_ACTIVE_MS || computerLinking();
  int frags = (int)((n + 3 + 4 + 250) / 251), limit = cmds && VIDEO_CTRL_PKTS < ctrlMax ? VIDEO_CTRL_PKTS : ctrlMax;
  return ctrlMax - ble_hs_hci_avail_pkts + frags <= (frags > limit ? frags : limit);
}

// msys blocks one queued notify of n bytes holds: ATT/L2CAP/HCI headers + packet header in the first
// block, plus one for the ACL fragment the host splits off.
static int blocksFor(size_t n) { return (int)((n + 3 + 4 + 4 + 8 + MBUF_DATA - 1) / MBUF_DATA) + 1; }

// One notify through the NimBLE host directly: unlike NimBLECharacteristic::notify() it reports
// "out of buffers", so we can wait instead of silently losing the packet.
static bool notifyOne(int slot, int ch, const uint8_t *p, size_t n, uint32_t start, uint32_t timeout_ms, bool video) {
  int need = blocksFor(n) + (video ? MBUF_RESERVE : 0);
  for (;;) {
    int h = peers[slot];
    // CLI frames are sealed (cli_link.cpp) and go to the CLI's own plain link; everything else needs encryption
    if (h < 0 || !subscribed[slot][ch]) return false;
    if (ch != CH_CLI && !appLink(h)) return false;
    if (!(video && (ctrlPending > 0 || !ctrlRoom(n))) && os_msys_num_free() >= need) {
      os_mbuf *om = ble_hs_mbuf_from_flat(p, n);
      int rc = om ? ble_gatts_notify_custom(h, chars[ch]->getHandle(), om) : BLE_HS_ENOMEM;  // om consumed
      if (rc == 0) {
        uint32_t waited = millis() - start;
        if (waited) {
          notifyWaits++;
          if (waited > maxNotifyWait) maxNotifyWait = waited;
        }
        return true;
      }
      if (rc != BLE_HS_ENOMEM) {
        BLE_LOG("notify ch %d conn %d failed rc=%d\n", ch, h, rc);
        return false;
      }
    }
    if (millis() - start > timeout_ms) {
      BLE_LOG("notify ch %d conn %d gave up after %lu ms (free %d)\n", ch, h, millis() - start, os_msys_num_free());
      return false;
    }
    vTaskDelay(1);
  }
}

// To every subscribed peer within one deadline; true if at least one got it.
static bool notifyRaw(int ch, const uint8_t *p, size_t n, uint32_t timeout_ms) {
  uint32_t start = millis();
  bool any = false;
  for (int i = 0; i < MAX_PEERS; i++) any |= notifyOne(i, ch, p, n, start, timeout_ms, ch == CH_VIDEO);
  return any;
}

static void sendText(int ch, const Text &t, uint32_t timeout_ms) {
  size_t room = ble_mtu() - 3;
  if (ch == CH_STATUS && t.len > room) return;  // If the MTU shrank, wait for the next complete status.
  if (!notifyRaw(ch, (const uint8_t *)t.s, t.len < room ? t.len : room, timeout_ms) && ch == CH_REPLY &&
      anySubscribed(CH_REPLY)) {
    replyDrops++;
    BLE_LOG("reply dropped: %.*s\n", (int)t.len, t.s);
  }
}

static PeerLink peerLink(int i) {
  int h = peers[i];
  if (h < 0) return {};
  bool job = cli_known(i) ||
             (encrypted(h) && (subscribed[i][CH_REPLY] || subscribed[i][CH_STATUS] || subscribed[i][CH_VIDEO]));
#ifdef HID_TRANSPORT_BLE
  job = job || (hid_ble() && BleHidTarget::peer(ble_hid_session()) == h && ble_hid_trusted(h));  // a phone's keyboard
#endif
  bool fresh = millis() - connAt[i] <= PLAIN_GRACE_MS || (!encrypted(h) && ble_pair_window_open());
  return {true, viaCli(h), job, fresh};
}

// A link with no job past its grace holds a slot for nothing (ble_slots.h): drop it. In the board log, since the
// churn it causes (macOS reconnects) looks like a flapping radio from outside.
static void dropIdleLinks() {
  for (int i = 0; i < MAX_PEERS; i++) {
    int h = peers[i];
    int state = smState(h);
    if (state != BLE_SM_PROC_STATE_NONE && state != BLE_SM_PROC_STATE_LTK_RESTORE && state != BLE_SM_PROC_STATE_ENC_RESTORE)
      paired[i] = true;  // new keys, not a bonded phone's encryption start
    if (h >= 0 && tuneDue[i] && ble_tune_late(millis() - tuneAt[i], state != BLE_SM_PROC_STATE_NONE))
      tuneDue[i] = false, tuneLink(h);  // a bonded phone that did not encrypt
    if (!ble_slot_idle(peerLink(i))) continue;
    board_log("ble: conn %d: %s link with no job for %lu s (not the app, the phone's keyboard or a CLI), dropped", h,
              encrypted(h) ? "encrypted" : "plain", (unsigned long)(PLAIN_GRACE_MS / 1000));
    connAt[i] = millis();  // once
    server->disconnect(h);
  }
}

static TaskHandle_t txHandle;
unsigned ble_tx_stack_left() { return txHandle ? (unsigned)uxTaskGetStackHighWaterMark(txHandle) : 0; }

static void txTask(void *) {
  static Text t;
  for (;;) {
    if (xQueueReceive(replyQueue, &t, pdMS_TO_TICKS(20)) == pdTRUE) {
      uint32_t picked = millis();
      if (t.dest == FROM_CLI) cli_send_ctrl('r', t.s, t.len, REPLY_TIMEOUT_MS);
      else sendText(CH_REPLY, t, REPLY_TIMEOUT_MS);
      ctrlPending--;
      uint32_t total = t.recv ? millis() - t.recv : 0;
      if (total > SLOW_REPLY_MS)  // the board's share of a slow command; the app logs the round trip
        board_log("slow reply %.*s: waited %lu, ran %lu, reply queued %lu, sent in %lu ms (%lu on the board)",
                  (int)(t.len < 24 ? t.len : 24), t.s, (unsigned long)t.queued, (unsigned long)t.ran,
                  (unsigned long)(picked - t.recv - t.queued - t.ran), (unsigned long)(millis() - picked),
                  (unsigned long)total);
    }
    xSemaphoreTake(statusLock, portMAX_DELAY);
    bool due = statusDirty, cliDue = cliStatusDirty;
    if (due) t = statusText;
    statusDirty = false;
    xSemaphoreGive(statusLock);
    if (due) {
      sendText(CH_STATUS, t, STATUS_TIMEOUT_MS);
      ctrlPending--;
    }
    if (cliDue) {
      xSemaphoreTake(statusLock, portMAX_DELAY);
      String sending(std::move(cliStatus));
      cliStatusDirty = false;
      xSemaphoreGive(statusLock);
      cli_send_ctrl('s', sending.c_str(), sending.length(), STATUS_TIMEOUT_MS);
      ctrlPending--;
    }
    dropIdleLinks();
    advertise();  // with nobody connected, the identities take turns
  }
}

static void toText(Text &t, const String &s) {
  t.len = s.length() < TEXT_MAX ? s.length() : TEXT_MAX;
  memcpy(t.s, s.c_str(), t.len);
}

static NimBLEAdvertisementData appAdv, cliAdv;
#ifdef HID_TRANSPORT_BLE
static NimBLEAdvertisementData appScan, cliScan;
#endif
static SemaphoreHandle_t advLock;
static AdvId advNow = ADV_NONE;

static AdvId wantedAdv() {
  PeerLink p[MAX_PEERS];
  for (int i = 0; i < MAX_PEERS; i++) p[i] = peerLink(i);
  return ble_wanted_adv(p, MAX_PEERS, millis() % ADV_CYCLE_MS < ADV_CLI_MS);
}

// Brings advertising to the identity wanted now; a connection ends it, so this also restarts it.
static void advertise() {
  xSemaphoreTake(advLock, portMAX_DELAY);
  AdvId want = wantedAdv();
  NimBLEAdvertising *adv = NimBLEDevice::getAdvertising();
  bool active = adv->isAdvertising();
  if (!active || want != advNow) {
    if (active) adv->stop();
    advNow = ADV_NONE;
    if (want != ADV_NONE && NimBLEDevice::setOwnAddrType(want == ADV_CLI ? BLE_OWN_ADDR_RANDOM : BLE_OWN_ADDR_PUBLIC) &&
        adv->setAdvertisementData(want == ADV_CLI ? cliAdv : appAdv) &&
#ifdef HID_TRANSPORT_BLE
        (!hid_ble() || adv->setScanResponseData(want == ADV_CLI ? cliScan : appScan)) &&
#endif
        adv->start())
      advNow = want;
  }
  xSemaphoreGive(advLock);
}

static void setUpAdvertising(const std::string &name) {
  for (auto *d : {&appAdv, &cliAdv}) d->setFlags(BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP);
  appAdv.setCompleteServices(NimBLEUUID(UUID("0000")));
#ifdef HID_TRANSPORT_BLE
  // Advertise HID on the stable app identity; keep the CLI on its own random address.
  // USB mode (--dual-hid) shows no HID at all: a phone that pairs a Bluetooth keyboard hides its own.
  if (hid_ble()) {
    appAdv.addServiceUUID(NimBLEUUID(uint16_t(0x1812)));
    appAdv.addServiceUUID(NimBLEUUID(uint16_t(0x180f)));
    appAdv.setAppearance(0x03c2);
  }
#endif
  cliAdv.setCompleteServices(NimBLEUUID(UUID("0010")));
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) {
    // iOS lists devices by name; keep the board's four-digit suffix for CLI selection.
    appScan.setName(name);
    cliScan.setName("CLI " + name);
  } else
#endif
  {
    NimBLEAdvertisementData scan;
    scan.setName(name);
    NimBLEDevice::getAdvertising()->setScanResponseData(scan);
  }
  // The same random static address every boot, derived from the board's Bluetooth MAC: a new one per boot left
  // Macs and Chrome listing the board once per restart under the same name. XOR keeps it apart from the public one.
  uint8_t mac[6], a[6];
  esp_read_mac(mac, ESP_MAC_BT);
  for (int i = 0; i < 6; i++) a[i] = mac[5 - i] ^ 0xA5;  // NimBLE addresses are little-endian
  a[5] |= 0xC0;  // random static: top two bits set
  if (!NimBLEDevice::setOwnAddr(a)) board_log("ble: no random address for the CLI");
}

// Queue storage in PSRAM (the two below hold ~7 KB); only the control block stays in internal RAM.
static QueueHandle_t psramQueue(UBaseType_t n, UBaseType_t size) {
  StaticQueue_t *q = (StaticQueue_t *)heap_caps_malloc(sizeof(StaticQueue_t), MALLOC_CAP_INTERNAL);
  uint8_t *buf = (uint8_t *)heap_caps_malloc(n * size, MALLOC_CAP_SPIRAM);
  if (q && buf) return xQueueCreateStatic(n, size, buf, q);
  free(q);
  free(buf);
  return xQueueCreate(n, size);
}

void ble_begin(const String &name) {
  cmdQueue = psramQueue(6, sizeof(Command));
  replyQueue = psramQueue(8, sizeof(Text));
  statusLock = xSemaphoreCreateMutex();
  NimBLEDevice::init(name.c_str());
  NimBLEDevice::setMTU(517);
  NimBLEDevice::setPower(9);  // dBm: retain link margin during setup, including a board powered by a Mac.
  NimBLEDevice::setDefaultPhy(BLE_GAP_LE_PHY_1M_MASK, BLE_GAP_LE_PHY_1M_MASK);
  NimBLEDevice::setSecurityAuth(true, false, true);  // bonding, Just Works, LE Secure Connections
  NimBLEDevice::setSecurityIOCap(BLE_HS_IO_NO_INPUT_OUTPUT);
  NimBLEDevice::setSecurityInitKey(BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID);
  NimBLEDevice::setSecurityRespKey(BLE_SM_PAIR_KEY_DIST_ENC | BLE_SM_PAIR_KEY_DIST_ID);
  NimBLEDevice::setCustomGapHandler(onGap);

  for (int i = 0; i < NimBLEDevice::getNumBonds() && knownCount < 8; i++) known[knownCount++] = NimBLEDevice::getBondedAddress(i);
#ifdef HID_TRANSPORT_BLE
  loadPhones();
#endif

  server = NimBLEDevice::createServer();
  server->setCallbacks(new ServerCb());
  NimBLEService *svc = server->createService(UUID("0000"));
  NimBLECharacteristic *cmd = svc->createCharacteristic(UUID("0001"), NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR |
                                                                                   NIMBLE_PROPERTY::WRITE_ENC);
  chars[CH_REPLY] = svc->createCharacteristic(UUID("0002"), NIMBLE_PROPERTY::NOTIFY);
  chars[CH_STATUS] = svc->createCharacteristic(UUID("0003"), NIMBLE_PROPERTY::NOTIFY | NIMBLE_PROPERTY::READ |
                                                                    NIMBLE_PROPERTY::READ_ENC);
  chars[CH_VIDEO] = svc->createCharacteristic(UUID("0004"), NIMBLE_PROPERTY::NOTIFY);
  netChar = svc->createCharacteristic(UUID("0005"), NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE |
                                                        NIMBLE_PROPERTY::READ_ENC | NIMBLE_PROPERTY::WRITE_ENC);
  NimBLEService *cliSvc = server->createService(UUID("0010"));
  cliIn = cliSvc->createCharacteristic(UUID("0011"), NIMBLE_PROPERTY::WRITE, CMD_MAX + 64);
  // The same frames as write commands (no ATT response to wait for), for frames that fit the MTU: a CLI waiting
  // on each write's response stalled behind video and timed out (2026-11-06).
  cliInNR = cliSvc->createCharacteristic(UUID("0013"), NIMBLE_PROPERTY::WRITE_NR, CMD_MAX + 64);
  chars[CH_CLI] = cliSvc->createCharacteristic(UUID("0012"), NIMBLE_PROPERTY::NOTIFY);
  cliIn->setCallbacks(&charCb);
  cliInNR->setCallbacks(&charCb);
  cmd->setCallbacks(&charCb);
  netChar->setCallbacks(&charCb);
  for (auto *c : chars) c->setCallbacks(&charCb);
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) ble_hid_begin(server);  // last, so the app's own services keep their handles in either mode
#endif
  server->start();

  advLock = xSemaphoreCreateMutex();
  setUpAdvertising(name.c_str());
  advertise();
  // 3072 overflowed (0.2.14 crash: board_log's two line buffers + vsnprintf + NimBLE's printf, under heap poisoning
  // the next malloc found the trampled block). `txs` in the CLI status shows what is left.
  xTaskCreatePinnedToCore(txTask, "ble_tx", 6144, NULL, 3, &txHandle, 1);
  ctrlMax = ble_hs_hci_avail_pkts;
  board_log("ble: %s, msys %d x %d (%d free), acl rx %d, controller acl tx %u, mtu %d, coc %d x %d\n",
                NimBLEDevice::getVersion(), os_msys_count(), MYNEWT_VAL(MSYS_1_BLOCK_SIZE), os_msys_num_free(),
                MYNEWT_VAL(BLE_TRANSPORT_ACL_FROM_LL_COUNT), ctrlMax, ble_att_preferred_mtu(),
                MYNEWT_VAL(BLE_L2CAP_COC_MAX_NUM), MYNEWT_VAL(BLE_L2CAP_COC_MPS));
}

bool ble_connected() { return peerCount() > 0; }

bool ble_app_connected() {
  for (int i = 0; i < MAX_PEERS; i++)
    if (appLink(peers[i])) return true;
  return false;
}

bool ble_app_active() { return appSeenMs && millis() - appSeenMs < APP_IDLE_MS && ble_app_connected(); }

// The receive time goes with a queued command so a slow reply can say where its time went
// (2026-11-18: commands took 0.6-2.2 s for 20 s at a run's start, cause unknown).
void ble_push_cmd(char origin, const char *line, size_t n) {
  Command cmd{};
  cmd.origin = origin;
#ifdef HID_TRANSPORT_BLE
  cmd.hidSession = ble_hid_session();
#endif
  if (!n) return;
  cmd.recv = millis();
  if (!unicode_queue_line(line, n, cmd.line, sizeof(cmd.line))) {
    // Oversized or malformed `utype` header: still enqueue so the loop replies rather than dropping it.
    cmd.tooLong = n >= sizeof(cmd.line);
  }
  lastCmdMs = millis();
  xQueueSend(cmdQueue, &cmd, 0);  // full queue: the sender times out and retries
}

static uint32_t replyRecv, replyQueued, replyRan;  // set by the loop for the reply it is about to queue
#ifdef HID_TRANSPORT_BLE
static bool popStale;  // the last popped command was queued for an earlier HID session (loop task only)
bool ble_cmd_stale() { return popStale; }
#endif

bool ble_pop_cmd(String &line, char &origin, uint32_t wait_ms, uint32_t *recv, bool *tooLong) {
  Command cmd;
  if (xQueueReceive(cmdQueue, &cmd, pdMS_TO_TICKS(wait_ms)) != pdTRUE) return false;
#ifdef HID_TRANSPORT_BLE
  // Still run it and answer: only HID input refuses a stale session (drive()), so status, netinfo and CLI
  // commands queued while the phone (re)subscribed are not dropped without a reply.
  popStale = !ble_hid_command_begin(cmd.hidSession);
#endif
  origin = cmd.origin;
  if (recv) *recv = cmd.recv;
  if (tooLong) *tooLong = cmd.tooLong;
  line = cmd.line;
  return true;
}

void ble_reply_timing(uint32_t recv, uint32_t queued, uint32_t ran) { replyRecv = recv, replyQueued = queued, replyRan = ran; }

void ble_reply(const String &line, char dest) {
  if (dest == FROM_CLI ? cli_slot() < 0 : !anySubscribed(CH_REPLY)) return;
  Text t;
  t.dest = dest;
  toText(t, line);
  t.recv = replyRecv, t.queued = replyQueued, t.ran = replyRan;
  replyRecv = replyQueued = replyRan = 0;
  ctrlPending++;
  if (xQueueSend(replyQueue, &t, pdMS_TO_TICKS(200)) != pdTRUE) {  // 8 replies stuck: the link is gone
    ctrlPending--;
    replyDrops++;
  }
}

void ble_cli_status(String full, String compact) {
  int slot = cli_slot();
  if (slot < 0) return;
  const size_t room = cli_ctrl_room(cli_mtu());
  String &s = full.length() <= room ? full : compact;
  if (!s.length() || s.length() > room) return;
  xSemaphoreTake(statusLock, portMAX_DELAY);
  cliStatus = std::move(s);
  if (!cliStatusDirty) ctrlPending++;
  cliStatusDirty = true;
  xSemaphoreGive(statusLock);
}

void ble_status(const String &json) {
#ifndef HID_TRANSPORT_BLE
  chars[CH_STATUS]->setValue((const uint8_t *)json.c_str(), json.length());  // also served on read
#endif
  xSemaphoreTake(statusLock, portMAX_DELAY);
  toText(statusText, json);
  if (!anySubscribed(CH_STATUS)) { xSemaphoreGive(statusLock); return; }
  if (!statusDirty) ctrlPending++;
  statusDirty = true;
  xSemaphoreGive(statusLock);
}

bool ble_app_video_yields() {
  PeerLink p[MAX_PEERS];
  for (int i = 0; i < MAX_PEERS; i++) p[i] = peerLink(i);
  bool yields = ble_video_yields(ble_app_active(), p, MAX_PEERS);
  static bool was;  // the video task is the only caller
  if (yields != was) board_log(yields ? "ble: app idle and a computer linked: the app's BLE video paused"
                                      : "ble: the app's BLE video resumed");
  was = yields;
  return yields;
}

size_t ble_video_room() { return anySubscribed(CH_VIDEO) ? ble_mtu() - 3 - 3 : 0; }

bool ble_video_send(const uint8_t *p, size_t n) {
  if (!notifyRaw(CH_VIDEO, p, n, VIDEO_TIMEOUT_MS)) {
    drops++;
    return false;
  }
  videoNotifies++;
  videoBytes += n;
  uint32_t now = millis();
  winBytes += n;
  if (now - winStart >= 1000) {
    kbps = winBytes * 8 / (now - winStart);
    winBytes = 0;
    winStart = now;
  }
  return true;
}

uint32_t ble_kbps() { return millis() - winStart > 2000 ? 0 : kbps; }
uint32_t ble_drops() { return drops; }
uint32_t ble_reply_drops() { return replyDrops; }
int ble_peers() { return peerCount(); }

uint16_t ble_mtu() {  // the smallest app peer's, so one notify fits every one of them (the CLI has its own)
  uint16_t mtu = 0;
  for (int i = 0; i < MAX_PEERS; i++) {
    int h = peers[i];
    uint16_t m = appLink(h) ? server->getPeerMTU(h) : 0;
    if (m && (!mtu || m < mtu)) mtu = m;
  }
  return mtu ? mtu : 23;
}

uint8_t ble_phy() {
  uint8_t tx = 1, rx = 1;
  int h = peers[0] >= 0 ? peers[0] : peers[1];
  if (h >= 0) ble_gap_read_le_phy(h, &tx, &rx);
  return tx == BLE_GAP_LE_PHY_2M ? 2 : 1;
}

BleDiag ble_diag() {
  return {videoNotifies, videoBytes, notifyWaits, maxNotifyWait.exchange(0)};
}

bool ble_app_conn(uint16_t *interval, uint16_t *latency, uint16_t *timeout) {
  for (int i = 0; i < MAX_PEERS; i++) {
    int h = peers[i];
    ble_gap_conn_desc d;
    if (appLink(h) && ble_gap_conn_find(h, &d) == 0) {
      *interval = d.conn_itvl;
      *latency = d.conn_latency;
      *timeout = d.supervision_timeout;
      return true;
    }
  }
  return false;
}

void ble_unpair() {
  for (int i = 0; i < 100 && ctrlPending > 0; i++) vTaskDelay(pdMS_TO_TICKS(10));  // let the `ok` go out
#ifdef HID_TRANSPORT_BLE
  for (auto &phone : trustedPhone) phone = -1;
  phoneCount = 0;
  savePhones();
#endif
  NimBLEDevice::deleteAllBonds();  // unpairs each bond (also drops it from the controller's resolving list)
  ble_store_clear();               // and any CCCD/peer records left in NVS
  cli_forget_all();                // and paired computers
  knownCount = 0;                  // forgotten phones are strangers now; a new pairing window opens
  pairOpened = millis();
  bool any = false;
  for (int i = 0; i < MAX_PEERS; i++)
    if (peers[i] >= 0) { server->disconnect(peers[i]); any = true; }  // onDisconnect restarts advertising
  if (!any) advertise();
}

// Hooks for cli_link.cpp.
bool ble_pair_window_open() { return millis() - pairOpened < PAIR_WINDOW_MS; }
// A board on its own battery is rarely just powered on when a phone comes to pair (Henry 2026-11-21): open it again.
void ble_pair_open() {
  pairOpened = millis();
  board_log("ble: pairing window open for %lu s", PAIR_WINDOW_MS / 1000);
}
// Yellow on the pairing page (Henry 2026-11-22): the window shuts now; bonded phones still reconnect.
void ble_pair_close() {
  pairOpened = millis() - PAIR_WINDOW_MS;
  board_log("ble: pairing window closed");
}
uint32_t ble_pair_left_ms() { return ble_pair_window_open() ? PAIR_WINDOW_MS - (millis() - pairOpened) : 0; }

uint16_t ble_cli_mtu(int slot) {
  int h = slot >= 0 && slot < MAX_PEERS ? peers[slot] : -1;
  uint16_t m = h >= 0 ? server->getPeerMTU(h) : 0;
  return m ? m : 23;
}

bool ble_cli_subscribed(int slot) { return slot >= 0 && slot < MAX_PEERS && peers[slot] >= 0 && subscribed[slot][CH_CLI]; }

bool ble_cli_notify(int slot, const uint8_t *p, size_t n, bool video, uint32_t timeout_ms) {
  if (slot < 0 || slot >= MAX_PEERS || n > ble_cli_mtu(slot) - 3u) return false;
  bool ok = notifyOne(slot, CH_CLI, p, n, millis(), timeout_ms, video);
  if (video && ok) {
    uint32_t now = millis();
    winBytes += n;
    if (now - winStart >= 1000) {
      kbps = winBytes * 8 / (now - winStart);
      winBytes = 0;
      winStart = now;
    }
  }
  return ok;
}

void ble_cli_drop(int slot) {
  int h = slot >= 0 && slot < MAX_PEERS ? peers[slot] : -1;
  if (h >= 0) server->disconnect(h);
}

void ble_cli_push_cmd(const char *line, size_t n) { ble_push_cmd(FROM_CLI, line, n); }
