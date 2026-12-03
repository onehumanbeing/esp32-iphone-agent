// Mirrored H.264 from AirPlay to BLE, see video_link.h.
#include "video_link.h"
#include <esp_heap_caps.h>
#include "ble_link.h"
#include "cli_link.h"
#include "wifi_video.h"
#include "src/video/gop.h"
#include "src/airplay/airplay.h"
#include "logbuf.h"

// GOP since the latest IDR. A still screen gets an IDR only every few minutes (iOS 26: maybe once per mirroring
// session), so room for ~30 min of AUs at 6 fps (P-frames of a still screen are tiny). When it fills, it freezes
// (gop.h): a stream that is in step goes on from the tail below, everyone else needs the next IDR (status fz).
#ifndef GOP_CAP_KB
#define GOP_CAP_KB 4096  // flash.sh --small-gop: 256, to test a frozen GOP within minutes
#endif
const size_t GOP_CAP = GOP_CAP_KB * 1024;
// AUs, not bytes, filled first: a still screen still sends ~6 small P-frames a second (~380 B each), so 8192 froze the
// GOP after ~23 min at 3.1 MB (2026-11-22, iPhone X on iOS 16). Room for the bytes to fill first (+128 KB PSRAM).
const int MAX_AUS = 16384;
// The newest AUs after a frozen GOP (a ring), to go on from or resume in. An app suspended longer than the ring
// holds falls out of step for good: iOS sends no IDR (2026-11-27: GOP full 30 min after mirroring began; 512 KB is a
// few seconds of a moving screen at ~300 kbps, and case 40's 33 s suspension froze the picture for 9 min). 2 MB is
// ~55 s of a moving screen; less if PSRAM is short (the size is logged at boot).
const size_t TAIL_CAPS[] = {2048 * 1024, 1024 * 1024, 512 * 1024};
const int TAIL_AUS = 8192;               // ~380 B a still-screen AU: ~6 fps, ~23 min of a still screen
static size_t tailCap;
const size_t TAIL_RESERVE = 1536 * 1024;  // PSRAM left free after a tail bigger than the smallest
const size_t SCRATCH_CAP = 512 * 1024;   // largest access unit we forward
const size_t MAX_CHUNK = 512;

struct Req {
  char id[16];
  uint32_t kb;
  bool bench;
  char who;
};

// One receiver of the video: the app (over Wi-Fi while its session is up, else BLE) or the CLI (its own BLE
// link, cli_link.cpp). Each keeps its own place in the GOP and its own chunk numbering, and runs on its own task
// with its own buffers: a CLI catching up on MBs over BLE, or waiting for room, never holds up the app's video.
// One sink, one task: it sends to one side at a time, the app whenever it is there (Wi-Fi or BLE), else the CLI.
// Two (a task, queue and buffers each) cost ~8 KB of internal RAM while only one side ever drives the phone.
struct Sink {
  char who;          // the side it sends to now
  uint8_t *scratch;  // the AU being sent
  uint8_t cfg[GOP_CFG_MAX];
  QueueHandle_t reqs;
  TaskHandle_t task;
  volatile bool streaming[2];  // each side asked for `stream on` (the app over Wi-Fi streams regardless)
  uint16_t seq[2];             // each side's chunk numbers
  uint32_t txGen = UINT32_MAX;
  int next, tailNext;
  uint32_t lastId, squeezes;  // the GOP AU it copied last, and the GOP's squeezes then (copyAu)
  bool catchingUp;
  volatile uint32_t followGen = UINT32_MAX;  // the generation it sends in order, AU after AU
  volatile bool onTail;                      // it goes on from the tail past a frozen GOP
  bool resumed;                              // the next AU goes on from the app's last one: VF_RESUME
  uint32_t cliGen;                           // the CLI session it streams to (cli_gen()): a new one starts over
};

static gop_buf gop, tail;
static volatile bool tailLive;  // the tail holds every AU since the GOP froze (sent ones may be dropped)
static bool tailTrimmed;        // its oldest AUs were dropped: a resume must land in the tail itself
static Sink sink = {FROM_APP};
static SemaphoreHandle_t lock;
static uint8_t chunk[VCHUNK_HDR + (WV_PAYLOAD > MAX_CHUNK ? WV_PAYLOAD : MAX_CHUNK)];
static uint32_t winStart, winBytes, winFrames, lastIdr;
static volatile uint32_t lastAu;
static volatile uint32_t statKbps, statIdrMs, statAt;
static volatile float statFps;
// For the `diag` lines (video_diag): the sink's counts, and AirPlay's (mirror task).
static VideoDiag diag;
static volatile uint32_t dAus, dBytes, dIdrs, dMaxGap, frozeAt;

static int sideOf(char who) { return who == FROM_CLI; }

// The CLI's `stream on at <ts>` (video_cli_resume): where its decoder is in step, taken by the video task, and the
// session that asked. That session takes VF_RESUME and drops AUs it already has (by timestamp), so its failed sends
// are retried from the same AU instead of starting over from the IDR, which a full GOP can't do (the screen froze
// until mirroring restarted, 2026-11-06).
static volatile uint32_t cliResumeTs, cliResumeGen = UINT32_MAX;
static volatile bool cliResumeAsked;

static bool cliTakeResume(uint32_t *ts) {
  if (!cliResumeAsked) return false;
  *ts = cliResumeTs;
  cliResumeAsked = false;
  return true;
}

// A failed send to a CLI session that resumes: try the same AU again, flagged VF_RESUME. False: start over.
static bool cliRetry(Sink &s) {
  if (s.who != FROM_CLI || cliResumeGen != cli_gen()) return false;
  s.resumed = true;
  return true;
}

static void unfollow(Sink &s, char why);
static uint8_t resumeFlag(Sink &s) {
  bool r = s.resumed;
  s.resumed = false;
  return r ? VF_RESUME : 0;
}

// Points the sink at who; a new side gets the config and the whole GOP first.
static void sendTo(Sink &s, char who) {
  if (s.who == who) return;
  s.who = who;
  s.txGen = UINT32_MAX;
  unfollow(s, 'w');
}

static char owner() { return cli_slot() >= 0 && !ble_app_active() ? FROM_CLI : FROM_APP; }

// Chunk room and send, per sink. The app's video goes over Wi-Fi while it holds a session there, else BLE.
static bool appWifi(const Sink &s) { return s.who == FROM_APP && wv_active(); }
static size_t videoRoom(const Sink &s) {
  if (s.who == FROM_CLI) return min(cli_video_room(), WV_PAYLOAD);  // BLE: under MAX_CHUNK; Wi-Fi: as the app's
  if (appWifi(s)) return WV_PAYLOAD;
  return ble_app_video_yields() ? 0 : min(ble_video_room(), MAX_CHUNK);  // 0: config + GOP again when it resumes
}
// The app's video over BLE comes first: the CLI's shares the same air, so it only goes in the app's pauses.
static bool videoSend(const Sink &s, bool wifi, const uint8_t *p, size_t n) {
  if (s.who == FROM_CLI) return cli_send_video(p, n);
  if (wifi) return wv_send(p, n);
  return !ble_app_video_yields() && ble_video_send(p, n);  // stops mid-AU too: a GOP catch-up can be MBs
}

// One access unit as chunks. A failed chunk still consumes its seq, so the receiver sees a gap.
static bool sendAu(Sink &s, const uint8_t *p, size_t n, uint8_t flags, uint32_t ts) {
  bool wifi = appWifi(s);  // one transport per access unit
  size_t room = videoRoom(s);
  if (room < 5) return false;
  vchunk c;
  vchunk_begin(&c, p, n, flags, ts);
  uint16_t &seq = s.seq[sideOf(s.who)];
  // The app's chunks share one numbering over both links, and its one assembler takes both: a BLE chunk that
  // lands after newer Wi-Fi ones reads as a ~65535 gap there (2026-11-06, fw 0.2.3). Log every switch.
  static int8_t appLink = -1;  // -1 unknown, 0 BLE, 1 Wi-Fi
  if (s.who == FROM_APP && appLink != (int8_t)wifi) {
    if (appLink >= 0) {
      diag.flips++;
      board_log("video: app link %s -> %s at seq %u (%s)", appLink ? "wifi" : "ble", wifi ? "wifi" : "ble", seq,
                wifi ? "wifi session up" : wv_why());
    }
    appLink = wifi;
  }
  for (size_t len; (len = vchunk_next(&c, chunk, room, seq)) > 0;) {
    bool ok = videoSend(s, wifi, chunk, len);
    seq++;
    if (s.who == FROM_APP) {
      (wifi ? diag.wifiChunks : diag.bleChunks)++;
      if (!ok) (wifi ? diag.wifiFails : diag.bleFails)++;
    }
    if (!ok) return false;
  }
  return true;
}

// Copies AU i of generation gen into the sink's scratch; false if the GOP moved on. A squeeze (gop.c) moved the
// indexes since the last copy: i becomes the first AU after the one copied last (lastId), so none is sent twice
// and no reference frame is skipped.
static bool copyAu(Sink &s, uint32_t gen, int &i, uint32_t &lastId, uint32_t &squeezes, gop_au *au) {
  xSemaphoreTake(lock, portMAX_DELAY);
  if (squeezes != gop.squeezes) {
    squeezes = gop.squeezes;
    if (i > 0 && gop.gen == gen) i = gop_after(&gop, lastId);
  }
  bool ok = gop.gen == gen && i < gop.n && gop.aus[i].len <= SCRATCH_CAP;
  if (ok) {
    *au = gop.aus[i];
    lastId = au->id;
    memcpy(s.scratch, gop.arena + au->off, au->len);
  }
  xSemaphoreGive(lock);
  return ok;
}

// Copies tail AU i into the sink's scratch; false if there is none (yet) or the tail broke off.
static bool copyTail(Sink &s, uint32_t gen, int i, gop_au *au) {
  xSemaphoreTake(lock, portMAX_DELAY);
  bool ok = gop.gen == gen && tailLive && s.onTail && i < tail.n && tail.aus[i].len <= SCRATCH_CAP;
  if (ok) {
    *au = tail.aus[i];
    memcpy(s.scratch, tail.arena + au->off, au->len);
  }
  xSemaphoreGive(lock);
  return ok;
}

static bool frozenNow() {
  xSemaphoreTake(lock, portMAX_DELAY);
  bool f = gop.frozen;
  xSemaphoreGive(lock);
  return f;
}

// True while the GOP is empty waiting for the next IDR (boot, or an IDR too big for the buffer;
// an overflow with frames already buffered sets frozen instead). Distinct from frozen: mirroring may still be up, just no decodable snap yet (#25).
// Only meaningful while AirPlay is streaming — wait_idr starts true at boot before any mirror.
static bool waitingIdrNow() {
  xSemaphoreTake(lock, portMAX_DELAY);
  bool w = gop.wait_idr && !gop.frozen;
  xSemaphoreGive(lock);
  return w;
}

// Why the sink last stopped following while it was in step, and when (vdbg): w new side, r resync, n not
// streaming / no room, c/g/t a failed config / GOP / tail send, b fell a whole tail ring behind.
static char lastWhy = '-';
static uint32_t lastWhyAt, tailBreaks;

// The sink fell out of order: its frozen GOP can't go on, the next IDR has to come.
static void unfollow(Sink &s, char why) {
  if (s.followGen != UINT32_MAX) lastWhy = why, lastWhyAt = millis();
  s.followGen = UINT32_MAX;
  s.onTail = false;
  s.resumed = false;
}

// Snapshot of the GOP state: generation, AU count, SPS/PPS. A frozen GOP counts as none (it may end minutes
// ago), except for a stream that goes on from the tail.
static bool snapshot(uint32_t *gen, int *n, uint8_t *cfg, size_t *cfg_len, uint32_t *cfg_ts, const Sink *following,
                     uint32_t *endId = NULL) {
  xSemaphoreTake(lock, portMAX_DELAY);
  *gen = gop.gen;
  if (gop.frozen && !(following && tailLive && following->onTail && following->followGen == gop.gen)) {
    *n = 0;
    *cfg_len = 0;
    xSemaphoreGive(lock);
    return false;
  }
  *n = gop.wait_idr ? 0 : gop.n;
  if (endId) *endId = *n ? gop.aus[*n - 1].id : 0;
  *cfg_len = gop.cfg_len;
  *cfg_ts = gop.cfg_ts;
  memcpy(cfg, gop.cfg, gop.cfg_len);
  xSemaphoreGive(lock);
  return *n > 0 && *cfg_len > 0;
}

static String doSnap(Sink &s) {
  uint8_t *cfg = s.cfg;
  if (!videoRoom(s)) return "err video not subscribed";
  for (int attempt = 0; attempt < 3; attempt++) {
    uint32_t gen, cfg_ts;
    size_t cfg_len;
    int n;
    uint32_t endId;
    if (!snapshot(&gen, &n, cfg, &cfg_len, &cfg_ts, NULL, &endId)) {
      if (frozenNow()) return "err video frozen (restart screen mirroring)";
      // wait_idr is true from boot; only surface the keyframe wait once mirroring is actually up.
      if (waitingIdrNow() && airplay_state() == AIRPLAY_STREAMING) return "err waiting for keyframe";
      return "err no video (start screen mirroring)";
    }
    if (!sendAu(s, cfg, cfg_len, VF_CONFIG | VF_SNAP, cfg_ts)) return "err video send failed";
    bool complete = true;
    uint32_t lastId = 0, squeezes = 0;
    // up to the AU that was newest at the snapshot, by id: a squeeze mid-send moves the indexes
    for (int i = 0; complete && (i == 0 || lastId < endId); i++) {
      gop_au au;
      complete = copyAu(s, gen, i, lastId, squeezes, &au);
      if (complete && !sendAu(s, s.scratch, au.len, VF_SNAP | (au.idr ? VF_IDR : 0), au.ts)) return "err video send failed";
    }
    if (complete) return "ok";  // else a new IDR replaced the GOP mid-send: start over with it
  }
  return "err video changing too fast";
}

static String doBench(Sink &s, uint32_t kb) {
  bool wifi = appWifi(s);
  size_t room = videoRoom(s);
  if (!room) return "err video not subscribed";
  uint32_t start = millis();
  uint16_t &seq = s.seq[sideOf(s.who)];
  memset(chunk + VCHUNK_HDR, 0xA5, room);
  for (size_t left = kb * 1024; left;) {
    size_t n = min(left, room);
    chunk[0] = (uint8_t)seq;
    chunk[1] = (uint8_t)(seq >> 8);
    chunk[2] = VF_BENCH;
    bool ok = videoSend(s, wifi, chunk, VCHUNK_HDR + n);
    seq++;
    if (!ok) return "err video send failed";
    left -= n;
  }
  return "ok " + String(millis() - start);
}

// The app reconnected with its decoder in step up to the AU stamped ts: go on right after it, in the GOP or in
// the tail past a frozen GOP, instead of resending the GOP from its IDR (minutes of P-frames, and impossible once
// the GOP froze: the screen stayed frozen until mirroring restarted, 2026-11-02). False if that AU is gone.
static bool resumeAt(Sink &s, uint32_t ts) {
  xSemaphoreTake(lock, portMAX_DELAY);
  int i = gop.wait_idr ? -1 : gop_find(&gop, ts);
  int j = gop.frozen && tailLive ? gop_find(&tail, ts) : -1;
  if (j < 0 && i >= 0 && gop.frozen && (!tailLive || tailTrimmed)) i = -1;  // the AUs right after it are gone
  bool ok = i >= 0 || j >= 0;
  if (ok) {
    s.txGen = s.followGen = gop.gen;
    s.next = j >= 0 ? gop.n : i + 1;
    s.lastId = s.next > 0 ? gop.aus[s.next - 1].id : 0;
    s.squeezes = gop.squeezes;
    s.tailNext = j >= 0 ? j + 1 : 0;
    s.onTail = gop.frozen;
    s.catchingUp = s.next < gop.n;
    s.resumed = true;
  }
  xSemaphoreGive(lock);
  return ok;
}

// Continuous mode: send every AU once, catching up from the GOP's IDR when streaming starts (P-frames
// can't be skipped: each needs the one before, and the next IDR may be minutes away). After a failed
// send, start over from the GOP's IDR. Past a frozen GOP, go on with the tail.
static void streamStep(Sink &s) {
  sendTo(s, owner());
  uint8_t *cfg = s.cfg;
  bool wifi = appWifi(s);
  // A new transport, or the app lost chunks it can't get back: resend config + whole GOP. Not again while the
  // last resend is still going: a GOP can be MBs (the next IDR may be minutes away), and restarting it at every
  // request (the app asks every 2 s) kept the air full, so mirroring and BLE starved (2026-10-20 03:00 log).
  bool resyncAsked = s.who == FROM_APP && wv_take_resync();
  uint32_t resumeTs = 0;
  bool resumeAsked = wifi && resyncAsked && wv_take_resume(&resumeTs);
  bool resume = resumeAsked && resumeAt(s, resumeTs);
  if (resyncAsked) {
    diag.resyncs++;
    if (resume) diag.resumes++;
    else if (resumeAsked) diag.resumeMisses++;
    // Past a full GOP a restart from its IDR sends nothing (snapshot): the app's screen stays as it is until the
    // next IDR. Logged so a freeze shows how it began; at most every 10 s, with the count.
    static uint32_t deadAt, dead;
    if (!resume && !s.catchingUp && frozenNow()) {
      dead++;
      if (!deadAt || millis() - deadAt >= 10000) {
        board_log("video: app asked for the IDR (%s) but the GOP is full: no video until the next IDR (x%lu)",
                  resumeAsked ? "its resume point is gone" : "no resume point", (unsigned long)dead);
        deadAt = millis() | 1;
        dead = 0;
      }
    }
  }
  // A new transport goes on in place: the app's one assembler takes both links, a new app session asks for the IDR
  // itself (`hello`), and chunks lost on the old link end in a resume (`hello … at`). Resending the GOP at every
  // Wi-Fi/BLE flip replayed minutes of old screens into the decoder, 18 times in 11 min (2026-11-06).
  if (!resume && resyncAsked && !s.catchingUp) s.txGen = UINT32_MAX;
  if (s.who == FROM_CLI && s.cliGen != cli_gen()) {  // a new session (or the same one moved to Wi-Fi / BLE)
    s.cliGen = cli_gen();
    s.txGen = UINT32_MAX;
  }
  uint32_t cliTs;
  if (s.who == FROM_CLI && cliTakeResume(&cliTs) && !(cliTs && resumeAt(s, cliTs)))
    s.txGen = UINT32_MAX;  // its decoder has nothing to go on from (or that AU is gone): the config and the IDR
  if (s.txGen == UINT32_MAX) unfollow(s, 'r');
  // Over Wi-Fi the app stays in step all the time, not only while it asked (`stream on`): turning the stream on
  // at a run start meant resending the whole GOP since mirroring began (a minute and more of P-frames), and the
  // run waited for it (2026-10-20 "waiting frame" log: 1 frame/s arriving, 57 s behind). AirPlay sends little
  // while the screen is still, so the steady stream is cheap.
  if (!(s.streaming[sideOf(s.who)] || wifi) || !videoRoom(s)) {
    s.txGen = UINT32_MAX;  // resend config + whole GOP when streaming resumes
    unfollow(s, 'n');
    return;
  }
  uint32_t gen, cfg_ts;
  size_t cfg_len;
  int n;
  if (!snapshot(&gen, &n, cfg, &cfg_len, &cfg_ts, &s)) return;
  if (gen != s.txGen) {
    s.txGen = gen;
    s.next = s.tailNext = 0;
    s.catchingUp = true;
    if (!sendAu(s, cfg, cfg_len, VF_CONFIG, cfg_ts)) { s.txGen = UINT32_MAX; unfollow(s, 'c'); return; }
    s.followGen = gen;
  }
  uint32_t prevId = s.lastId;
  for (gop_au au; s.next < n && (prevId = s.lastId, copyAu(s, gen, s.next, s.lastId, s.squeezes, &au)); s.next++)
    if (!sendAu(s, s.scratch, au.len, (au.idr ? VF_IDR : 0) | resumeFlag(s), au.ts)) {
      if (cliRetry(s)) { s.lastId = prevId; return; }  // s.next stays on this AU, also across a squeeze
      s.txGen = UINT32_MAX;
      unfollow(s, 'g');
      return;
    }
  if (s.next < n) return;
  s.catchingUp = false;
  for (gop_au au; copyTail(s, gen, s.tailNext, &au); s.tailNext++)
    if (!sendAu(s, s.scratch, au.len, resumeFlag(s), au.ts)) {
      if (cliRetry(s)) return;  // s.tailNext stays on this AU
      s.txGen = UINT32_MAX;
      unfollow(s, 't');
      return;
    }
}

static void videoTask(void *arg) {
  Sink &s = *(Sink *)arg;
  for (;;) {
    Req r;
    if (xQueueReceive(s.reqs, &r, 0) == pdTRUE) {
      sendTo(s, r.who);  // the CLI's only get here while the app is away (arbiter); the stream follows owner() next
      String reply = String(r.id) + " " + (r.bench ? doBench(s, r.kb) : doSnap(s));
      board_log("video: %s", reply.c_str());  // the reply only goes over BLE; mirror it for serial-driven tests
      ble_reply(reply, r.who);
    }
    streamStep(s);
    ulTaskNotifyTake(pdTRUE, pdMS_TO_TICKS(20));
  }
}

bool video_begin() {
  uint8_t *arena = (uint8_t *)heap_caps_malloc(GOP_CAP, MALLOC_CAP_SPIRAM);
  gop_au *aus = (gop_au *)heap_caps_malloc(MAX_AUS * sizeof(gop_au), MALLOC_CAP_SPIRAM);
  uint8_t *tailArena = nullptr;
  for (size_t cap : TAIL_CAPS) {  // AirPlay allocates its frames from PSRAM as they come: leave it room
    if (cap != TAIL_CAPS[2] && heap_caps_get_free_size(MALLOC_CAP_SPIRAM) < cap + TAIL_RESERVE) continue;
    if ((tailArena = (uint8_t *)heap_caps_malloc(cap, MALLOC_CAP_SPIRAM))) { tailCap = cap; break; }
  }
  gop_au *tailAus = (gop_au *)heap_caps_malloc(TAIL_AUS * sizeof(gop_au), MALLOC_CAP_SPIRAM);
  sink.scratch = (uint8_t *)heap_caps_malloc(SCRATCH_CAP, MALLOC_CAP_SPIRAM);
  sink.reqs = xQueueCreate(4, sizeof(Req));
  if (!arena || !aus || !tailArena || !tailAus || !sink.scratch || !sink.reqs) return false;
  gop_init(&gop, arena, GOP_CAP, aus, MAX_AUS);
  gop_init(&tail, tailArena, tailCap, tailAus, TAIL_AUS);
  board_log("video: tail %u KB, PSRAM free %u KB", (unsigned)(tailCap / 1024),
            (unsigned)(heap_caps_get_free_size(MALLOC_CAP_SPIRAM) / 1024));
  lock = xSemaphoreCreateMutex();
  if (xTaskCreatePinnedToCore(videoTask, "video", 6 * 1024, &sink, 2, &sink.task, 1) != pdPASS) return false;
  return true;
}

void video_on_config(const uint8_t *sps_pps, size_t len) {
  xSemaphoreTake(lock, portMAX_DELAY);
  gop_set_config(&gop, sps_pps, len, millis());
  xSemaphoreGive(lock);
}

void video_on_au(const uint8_t *au, size_t len, bool idr) {
  uint32_t now = millis();
  if (lastAu && now - lastAu > dMaxGap) dMaxGap = now - lastAu;
  dAus++;
  dBytes += len;
  if (idr) dIdrs++;
  lastAu = now;
  winBytes += len;
  winFrames++;
  if (idr) {
    if (lastIdr) statIdrMs = now - lastIdr;
    lastIdr = now;
  }
  if (now - winStart >= 1000) {
    statKbps = winBytes * 8 / (now - winStart);
    statFps = winFrames * 1000.0f / (now - winStart);
    statAt = now;
    winBytes = winFrames = 0;
    winStart = now;
  }
  xSemaphoreTake(lock, portMAX_DELAY);
  bool wasFrozen = gop.frozen, wasLive = tailLive;
  uint32_t squeezes = gop.squeezes;
  int before = gop.n;
  gop_push(&gop, au, len, idr, now);
  int squeezed = gop.squeezes != squeezes ? before + (gop.frozen ? 0 : 1) - gop.n : 0;
  bool froze = gop.frozen && !wasFrozen;
  uint32_t frozeFor = idr && wasFrozen && frozeAt ? now - frozeAt : 0;
  if (froze) frozeAt = now;
  if (idr && wasFrozen) frozeAt = 0;
  if (idr && wasFrozen) {  // a new GOP: the tail of the old one is not to be sent after it
    // It was (0.2.5 and before): a stream on the tail sent the new IDR, then the old tail's P-frames once more, and
    // the app's decoder failed on every frame until mirroring restarted (an iPad turned after its GOP filled).
    gop_clear(&tail);
    tailLive = tailTrimmed = false;
    sink.onTail = false;
    sink.tailNext = 0;
  }
  if (froze) {  // the tail runs for everyone: an app that reconnects goes on from it (resume)
    gop_clear(&tail);
    sink.onTail = sink.followGen == gop.gen;
    sink.tailNext = 0;
    tailLive = true;
    tailTrimmed = false;
  }
  // A ring: full drops the oldest. It used to break once full unless the stream was on it at that moment, and a
  // stream off it for a second (a Wi-Fi hiccup) then found nothing to resume from: frozen until mirroring
  // restarted (2026-11-06, three times in a day).
  int dropped = gop.frozen && tailLive ? gop_append_ring(&tail, au, len, now) : 0;
  if (dropped < 0) tailLive = false;  // one AU larger than the whole tail
  if (dropped > 0) {
    tailTrimmed = true;
    if (sink.onTail && (sink.tailNext -= dropped) < 0) {  // it fell a whole ring behind: AUs it never sent are gone
      sink.tailNext = 0;
      sink.onTail = false;
      lastWhy = 'b', lastWhyAt = now;
    }
  }
  bool tailBroke = gop.frozen && !froze && wasLive && !tailLive;
  int aus = gop.n;
  uint32_t kb = gop.used / 1024;
  xSemaphoreGive(lock);
  if (squeezed) board_log("video: GOP full; dropped %d unreferenced AUs, now %d AUs, %lu KB", squeezed, aus,
                          (unsigned long)kb);
  if (froze) board_log("video: GOP full (%d AUs, %lu KB); the streams in step go on from the tail\n", aus,
                           (unsigned long)kb);
  if (frozeFor) board_log("video: an IDR ended the full GOP after %lu s", (unsigned long)(frozeFor / 1000));
  if (tailBroke) tailBreaks++;
  if (tailBroke) board_log("video: a stream fell behind the tail; frozen until the next IDR");
  if (sink.task) xTaskNotifyGive(sink.task);
}

static volatile uint32_t lostPackets;
void video_on_lost() { lostPackets++; }

void video_stream(bool on, char who) { sink.streaming[sideOf(who)] = on; }

void video_cli_resume(uint32_t ts) {
  cliResumeTs = ts;
  cliResumeGen = cli_gen();
  cliResumeAsked = true;  // last: the video task reads the timestamp after it sees this
  if (sink.task) xTaskNotifyGive(sink.task);
}

static void request(const String &id, bool bench, uint32_t kb, char who) {
  Req r = {{0}, kb, bench, who};
  strncpy(r.id, id.c_str(), sizeof r.id - 1);
  if (!sink.reqs || !sink.task || xQueueSend(sink.reqs, &r, 0) != pdTRUE) ble_reply(id + " err busy", who);
}

void video_snap(const String &id, char who) { request(id, false, 0, who); }
void video_bench(const String &id, uint32_t kb, char who) { request(id, true, kb, who); }

VideoStats video_stats(char who) {
  bool fresh = millis() - statAt < 3000;  // mirroring stopped: report zeros, not stale numbers
  xSemaphoreTake(lock, portMAX_DELAY);
  uint32_t gopBytes = gop.used, overflows = gop.overflows;
  bool frozen = gop.frozen && !(tailLive && sink.who == who && sink.onTail);
  xSemaphoreGive(lock);
  uint32_t age = lastAu ? millis() - lastAu : 0;
  return {fresh ? statKbps : 0, statIdrMs, gopBytes, age, fresh ? statFps : 0, overflows, frozen, lostPackets};
}

String video_debug() {
  char b[96];
  xSemaphoreTake(lock, portMAX_DELAY);
  // short: a BLE reply is one notification (a 200-char line never arrived, 2026-11-03)
  snprintf(b, sizeof b, "fz%d tl%d tt%d tn%d ot%d fg%d nx%d/%d tx%d cu%d uf%c %lus tb%lu", gop.frozen, tailLive,
           tailTrimmed, tail.n, sink.onTail, sink.followGen == gop.gen, sink.next, gop.n, sink.tailNext,
           sink.catchingUp, lastWhy, (unsigned long)(lastWhyAt ? (millis() - lastWhyAt) / 1000 : 0),
           (unsigned long)tailBreaks);
  xSemaphoreGive(lock);
  return b;
}

VideoDiag video_diag() {
  uint32_t now = millis(), last = lastAu, gap = last ? now - last : 0;
  VideoDiag d = diag;  // the video task's counts: a torn read only blurs one window
  d.aus = dAus;
  d.bytes = dBytes;
  d.idrs = dIdrs;
  d.maxGapMs = dMaxGap > gap ? dMaxGap : gap;
  dMaxGap = 0;
  d.sinceIdrMs = lastIdr ? now - lastIdr : 0;
  d.tailBreaks = tailBreaks;
  xSemaphoreTake(lock, portMAX_DELAY);
  d.gopAus = gop.n;
  d.gopKb = gop.used / 1024;
  d.gopUnref = 0;
  d.gopUnrefKb = 0;
  for (int i = 0; i + 1 < gop.n; i++)
    if (gop.aus[i].unref) d.gopUnref++, d.gopUnrefKb += gop.aus[i].len;
  d.gopUnrefKb /= 1024;
  d.squeezes = gop.squeezes;
  d.overflows = gop.overflows;
  d.frozen = gop.frozen && !(tailLive && sink.who == FROM_APP && sink.onTail);
  d.frozenMs = gop.frozen && frozeAt ? now - frozeAt : 0;
  d.following = sink.followGen == gop.gen;
  d.lastWhy = lastWhy;
  xSemaphoreGive(lock);
  return d;
}
