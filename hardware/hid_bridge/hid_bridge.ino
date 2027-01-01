// HID bridge: an ESP32-S3 (XIAO, 8 MB PSRAM) plugged into the iPhone. It is the phone's
// USB mouse + keyboard, an AirPlay screen-mirroring receiver, and a BLE peripheral for the
// iOS app on the same phone. It holds no logic; the app decides. Protocol: docs/ble-protocol.md.
//
// HID commands (unchanged from the old TCP protocol, the board answers "ok" or "err <why>"):
//   ping | pace | home | move <dx> <dy> [speed] | press | release | click
//   abs <x> <y> [step] (the absolute mouse: `ptrmode abs` on the default image, either mode, or a flash.sh --abs
//   build; 0-32767 across the screen; `home` and `move` still work)
//   scroll <v> <h> | type <ascii text> | key <combo, e.g. cmd+h, enter>
//   homescreen (the consumer-control Home key, "AC Home": iOS goes to the Home Screen, like a keyboard's home key)

#include <esp_task_wdt.h>
#include <esp_mac.h>
#include <esp_wifi.h>
#include <esp_core_dump.h>
#include <esp_app_desc.h>
#include "USB.h"
#include "USBHIDMouse.h"
#include "abs_mouse.h"
#include "USBHIDKeyboard.h"
#include "USBHIDConsumerControl.h"
#include "tusb.h"
#include "ble_link.h"
#include "netcfg.h"
#include "video_link.h"
#include "cli_link.h"
#include "cli_tcp.h"
#include "cli_usb.h"
#include "wifi_video.h"
#include "ota.h"
#include "version.h"
#include "src/airplay/airplay.h"
#include "src/hid/arbiter.h"
#include "src/hid/pace.h"
#include "src/hid/type_budget.h"
#include "src/hid/unicode.h"
#include "src/heard/heard.h"
#include "src/net/lan_lock.h"
#include "src/cli/cli_proto.h"
#include "logbuf.h"
#include "diag.h"
#include "board_support.h"
#include "hid_mode.h"
#include <Preferences.h>
#ifdef HID_TRANSPORT_BLE
#include "ble_hid.h"
#endif
#ifdef HID_DUAL
#include "hid_dual.h"
#endif
#ifdef M5_STOPWATCH
#include "stopwatch_ui.h"
#endif

const int STEP = 10;      // pointer speed per report while moving (any direction, see pace.h)
const int ABS_STEP = 245;      // of 32767, per STEP_MS while dragging with `abs`: the relative mouse's speed
const int ABS_SETTLE_MS = 60;  // between an `abs` move and the press after it: iOS ignores X/Y in a button report
const int STEP_MS = 8;    // report interval; constant pace keeps iOS acceleration predictable
const int HOME_REPORTS = 25;  // per axis
#ifndef DEBUG_SERIAL
#define DEBUG_SERIAL 0  // 1: echo commands and the AirPlay handshake over USB serial
#endif

const int WATCHDOG_MS = 8000;  // a hung loop (e.g. blocked USB) reboots the board instead of staying offline

#if defined(HID_DUAL)
DualMouse mouse;  // USB or BLE, by this boot's mode (hid_dual.h)
DualKeyboard keyboard;
DualConsumer consumer;
#elif defined(HID_TRANSPORT_BLE)
BleHidMouse mouse;
BleHidKeyboard keyboard;
BleHidConsumer consumer;
#else
#if ABS_POINTER
AbsMouse mouse;  // flash.sh --abs: same calls as USBHIDMouse, plus `abs`
#else
USBHIDMouse mouse;
#endif
USBHIDKeyboard keyboard;
USBHIDConsumerControl consumer;
#include "unicode_hid.h"
UnicodeHid unicodeHid;  // append after the existing USB devices, before USB starts
#endif
const uint16_t AC_HOME = 0x0223;  // HID consumer page: AC Home
// The pointer is the absolute mouse now: `abs` works, `move` is emulated on it, the status says "abs":1.
#if ABS_POINTER
static bool absPointer() { return true; }
#elif defined(HID_DUAL)
static bool absPointer() { return hid_abs(); }  // `ptrmode abs`, either mode
#else
static bool absPointer() { return false; }
#endif
// Homing over BLE: iPadOS opens Notification Center when the pointer keeps pushing up at the top edge with an app
// in front. BLE takes a report about every 14 ms whatever the gap, so the USB build's 25 reports up (~50 ms at
// 2 ms) became ~350 ms and opened it every time (iPad Air M3, 2026-11-20, in the app during calibration). Measured
// there: 5 reports up reach the top from the bottom edge (landscape), 18 from near the top did not open it, 25 did.
// 10 leaves room for portrait; the app tunes it per iPad (`home MS UP`). The gap stays short; the link sets the pace.
static int homeReportMs() { return hid_ble() ? 4 : 2; }
static int homeUpReports() { return hid_ble() ? 10 : HOME_REPORTS; }
static uint32_t restartAt;  // `hidmode`: restart once the reply is out (0: none)
static String receiverName = BOARD_NAME_TEXT;

// The name a board was flashed with (`flash.sh --name`) is kept in NVS ("board"/"name"), so an image built
// without one keeps it after a restart: an OTA update to a release image, or a rollback to the image before.
// An image with a name of its own takes it and keeps it; flash.sh without --name over the wire
// (BOARD_NAME_RESET) goes back to the default; any other image without a name uses the kept one.
static String boardName() {
  Preferences p;
  if (!p.begin("board", false)) return BOARD_NAME_TEXT;
#if defined(BOARD_NAME)
  if (!p.isKey("name") || p.getString("name") != BOARD_NAME_TEXT) p.putString("name", BOARD_NAME_TEXT);
  String name = BOARD_NAME_TEXT;
#elif BOARD_NAME_RESET
  if (p.isKey("name")) p.remove("name");
  String name = BOARD_NAME_TEXT;
#else
  String name = p.isKey("name") ? p.getString("name") : String();  // isKey: a missing key logs an NVS error
  if (!name.length()) name = BOARD_NAME_TEXT;
#endif
  p.end();
  return name;
}

void movePaced(long dx, long dy, int step = STEP) {
  pace_t p;
  pace_start(&p, dx, dy, step);
  int sx, sy;
  while (pace_next(&p, &sx, &sy)) {
    mouse.move(sx, sy);
#ifdef HID_TRANSPORT_BLE
    if (!ble_hid_command_ok()) return;
#endif
    esp_task_wdt_reset();  // a long move (a bad calibration's `move 9799 36686`, ~29 s) reset the board at 8 s
    delay(STEP_MS);
  }
}

uint8_t keyCode(const String &k) {
  if (k == "enter") return KEY_RETURN;
  if (k == "esc") return KEY_ESC;
  if (k == "tab") return KEY_TAB;
  if (k == "backspace") return KEY_BACKSPACE;
  if (k == "space") return ' ';
  if (k == "up") return KEY_UP_ARROW;
  if (k == "down") return KEY_DOWN_ARROW;
  if (k == "left") return KEY_LEFT_ARROW;
  if (k == "right") return KEY_RIGHT_ARROW;
  if (k == "cmd") return KEY_LEFT_GUI;
  if (k == "ctrl") return KEY_LEFT_CTRL;
  if (k == "alt") return KEY_LEFT_ALT;
  if (k == "shift") return KEY_LEFT_SHIFT;
  return k.length() == 1 ? k[0] : 0;
}

bool pressCombo(String combo) {
  if (combo == "eject") {
    // iOS toggles the on-screen keyboard once per Consumer Control Eject press.
    consumer.press(HID_USAGE_CONSUMER_EJECT);
    delay(40);
    consumer.release();
    return true;
  }
  combo += '+';
  for (int i; (i = combo.indexOf('+')) >= 0; combo = combo.substring(i + 1)) {
    uint8_t c = keyCode(combo.substring(0, i));
    if (!c) { keyboard.releaseAll(); return false; }
    keyboard.press(c);
  }
  delay(30);
  keyboard.releaseAll();
  return true;
}

// A locked or sleeping phone suspends USB; sending HID reports then can stall. Ask it to wake up instead,
// and report "asleep" right away if it does not, so the board never hangs.
bool usbReady() {
  if (tud_suspended()) {
    tud_remote_wakeup();
    for (int i = 0; i < 50 && tud_suspended(); i++) delay(10);
  }
  return tud_mounted() && !tud_suspended();
}

// `press_for MS`: the button goes up by itself after MS (a long press, or a press then moves: a drag), so a lost
// `release` never leaves it held. 0: nothing pending.
static uint32_t holdUntil;
#ifdef HID_TRANSPORT_BLE
static uint32_t holdSession;  // A timed release belongs to the phone that received the press.
#endif
const long HOLD_MAX_MS = 60000;

String run(const String &line) {
  int sp = line.indexOf(' ');
  String cmd = sp < 0 ? line : line.substring(0, sp);
  String arg = sp < 0 ? "" : line.substring(sp + 1);
  long a = 0, b = 0, c = STEP;
  sscanf(arg.c_str(), "%ld %ld %ld", &a, &b, &c);

  if (cmd == "ping") return "ok";
#if ABS_POINTER || defined(HID_DUAL)
  if (absPointer() && (cmd == "move" || cmd == "flick")) {  // emulated on the absolute mouse; never further than across the screen
    a = constrain(a, -AbsMouse::MAX_MOVE, AbsMouse::MAX_MOVE);
    b = constrain(b, -AbsMouse::MAX_MOVE, AbsMouse::MAX_MOVE);
  }
#endif
  if (cmd == "pace") return "ok " + String(PACE_VERSION);  // how moves are paced: the app recalibrates on a change
#ifdef HID_TRANSPORT_BLE
  if (hid_ble() && !ble_hid_ready()) return "err Bluetooth HID not paired";
#endif
  if (!hid_ble() && !usbReady()) return "err phone usb asleep (unlock the phone)";
  if (cmd == "reset") {
    if (arg.length()) return "err usage: reset";
    // Release held inputs in place so the user keeps the current page and text.
    mouse.release(0xff);
    keyboard.releaseAll();
    consumer.release();
#ifdef HID_TRANSPORT_BLE
    if (!hid_ble() || ble_hid_unicode_ready())
#endif
    unicodeSend(0);
    holdUntil = 0;
    return "ok";
  }
  if (cmd == "home") {  // slam the pointer into the top-left corner: left first, then up along the left edge,
    // so it never rides the top edge from the right (that opened Control Center, 2026-11-06)
    // `home [MS [UP]]`: another report interval (1-30 ms) or number of reports up. The app tunes UP per iPad
    // (Pointer.homeUp); UP 0 goes to the left edge only, and the app then moves up the measured way.
    long gap = homeReportMs(), up = homeUpReports();
    if (arg == "down") {  // `home down`: the bottom-left corner, left first, then down the left edge; a target low on the
      // screen is a short move from there (the move's time grows with its length on Bluetooth, ~1.5 s across the screen)
      for (int i = 0; i < HOME_REPORTS; i++) { mouse.move(-127, 0); delay(gap); }
      for (int i = 0; i < up; i++) { mouse.move(0, 127); delay(gap); }
      return "ok";
    }
    if (arg.length() && (sscanf(arg.c_str(), "%ld %ld", &gap, &up) < 1 || gap < 1 || gap > 30 || up < 0 || up > 60))
      return "err usage: home [MS 1-30 [UP 0-60]]";
    for (int i = 0; i < HOME_REPORTS; i++) { mouse.move(-127, 0); delay(gap); }
    for (int i = 0; i < up; i++) { mouse.move(0, -127); delay(gap); }
    return "ok";
  }
  if (cmd == "move") { movePaced(a, b, constrain(c, 1, 40)); return "ok"; }  // c: speed per report (calibration)
#if ABS_POINTER || defined(HID_DUAL)
  // With the relative mouse it is unknown, as on a build without it: the app goes back to calibrating (Pointer)
  if (cmd == "abs" && absPointer()) {  // absolute position, 0-32767 across the screen; [step]: per report while dragging
    if (mouse.held()) {
      // Lists need the glide (a jump is a flick, and they fly); system gestures need a flick: a glided home swipe
      // took ~1 s and opened the app switcher instead (2026-11-07). The app sends a big step for those.
      long step = sscanf(arg.c_str(), "%*ld %*ld %ld", &c) == 1 ? constrain(c, AbsMouse::MIN_STEP, AbsMouse::FULL) : ABS_STEP;
      mouse.glideTo(a, b, step, STEP_MS);
    } else {
      mouse.moveTo(a, b);
      delay(ABS_SETTLE_MS);
    }
    return "ok";
  }
#endif
  if (cmd == "press") { mouse.press(MOUSE_LEFT); holdUntil = 0; return "ok"; }
  if (cmd == "press_for") {  // cy41 #103: a held long press (a 30 s hold used to come up after 5 s)
    if (a < 1 || a > HOLD_MAX_MS) return "err usage: press_for MS (1-60000)";
#ifdef HID_TRANSPORT_BLE
    holdSession = ble_hid_session();
#endif
    mouse.press(MOUSE_LEFT);
    holdUntil = millis() + a;
    if (!holdUntil) holdUntil = 1;
    return "ok";
  }
  if (cmd == "release") { mouse.release(MOUSE_LEFT); holdUntil = 0; return "ok"; }
  if (cmd == "flick") {  // press, move, release with no pause between: a lingering stroke from the home bar
    // opened the app switcher instead of the Home Screen (iddzz 2026-11-12)
    mouse.press(MOUSE_LEFT);
    movePaced(a, b, constrain(c, 1, 40));
    mouse.release(MOUSE_LEFT);
    holdUntil = 0;
    return "ok";
  }
  if (cmd == "click") { mouse.press(MOUSE_LEFT); delay(60); mouse.release(MOUSE_LEFT); holdUntil = 0; return "ok"; }
  if (cmd == "scroll") { mouse.move(0, 0, a, b); return "ok"; }
  if (cmd == "type") return typeText(arg);
  if (cmd == "utype") return unicodeText(arg);
  if (cmd == "key") return pressCombo(arg) ? "ok" : "err unknown key";
  if (cmd == "homescreen") {
    // iOS ignores AC Home over Bluetooth (consumer reports do arrive: volume up shows), and Button 2 goes Home
    // only after the user maps it in AssistiveTouch, which needs a button the board does not have
    // (iPhone 15, 2026-11-19). The error sends the app to the swipe up from the home bar.
    if (hid_ble()) return "err no Home key over Bluetooth HID: swipe up from the home bar";
    consumer.press(AC_HOME); delay(40); consumer.release();
    return "ok";
  }
  return "err unknown command";
}

// One `type` command. keyboard.print blocked loop() for the whole string and the 8 s task watchdog
// only runs at the top of loop(), so a long text rebooted the board (BLE, hotspot and mirroring dropped).
// Type one byte at a time, feed the watchdog, and stop at TYPE_BUDGET_MS or if USB suspends.
// "ok" when finished; "err typed N of M: budget|asleep" when stopped early. Old apps see a normal err.
String typeText(const String &s) {
  const int total = s.length();
  uint32_t started = millis();
  int typed = 0;
  esp_task_wdt_reset();
  for (int i = 0; i < total; i++) {
    int usb = 1;
    if (i > 0 && (i % TYPE_USB_EVERY) == 0) {
#ifdef HID_TRANSPORT_BLE
      if (hid_ble()) usb = ble_hid_ready() ? 1 : 0;  // no USB link to the phone: the wireless HID is the input
      else
#endif
        usb = usbReady() ? 1 : 0;
      esp_task_wdt_reset();
    }
    type_stop_t stop = type_before_char(i, (uint32_t)(millis() - started), usb);
    if (stop != TYPE_GO) {
      char reply[64];
      type_reply(reply, sizeof reply, typed, total, stop);
      return String(reply);
    }
    if (!keyboard.write((uint8_t)s[i]) && hid_ble()) {  // BLE: the report did not go out; the rest would not either
      char reply[64];
      type_reply(reply, sizeof reply, typed, total, TYPE_STOP_ASLEEP);
      return String(reply);
    }  // USB: 0 is a byte with no key, skipped as before
    esp_task_wdt_reset();
    typed++;
  }
  return "ok";
}

bool unicodeSend(uint16_t unit) {
#if defined(HID_DUAL)
  return hid_unicode_send(unit);
#elif defined(HID_TRANSPORT_BLE)
  return ble_hid_unicode_send(unit);
#else
  return unicodeHid.send(unit);
#endif
}

String unicodeText(const String &text) {
#ifdef HID_TRANSPORT_BLE
  if (hid_ble() && !ble_hid_unicode_ready()) return "err Unicode HID not subscribed (re-pair the board)";
  const uint32_t session = ble_hid_session();
#endif
  uint32_t started = millis();
  auto canStartScalar = [&]() {
    esp_task_wdt_reset();
    return (uint32_t)(millis() - started) < (uint32_t)TYPE_BUDGET_MS;
  };
  auto send = [&](uint16_t unit) {
    esp_task_wdt_reset();
    if (!hid_ble() && !usbReady()) return false;
    if (!unicodeSend(unit)) return false;
    delay(UNICODE_REPORT_MS);
    return true;
  };
  UnicodeResult r = unicode_type(reinterpret_cast<const uint8_t *>(text.c_str()), text.length(), send, canStartScalar);
  if (r.stop == UNICODE_INVALID) return "err utype requires nonempty valid UTF-8 without control characters";
  if (r.stop == UNICODE_TOO_LONG) return "err utype limit is 100 UTF-16 units";
  if (r.stop == UNICODE_OK) return "ok";
  if (r.stop == UNICODE_BUDGET) {
#ifdef HID_TRANSPORT_BLE
    if (hid_ble()) ble_hid_command_failed(session);
    else
#endif
    if (usbReady()) unicodeSend(0);  // best-effort idle only; never retry text or change the budget error
  }
  // Transport failure can still stop between surrogate units or on the final idle report. Never automatically retry this text.
  char reply[96];
  snprintf(reply, sizeof reply, "err typed %u of %u: %s", r.sent, r.total,
           r.stop == UNICODE_BUDGET ? "budget" : "HID send failed");
  return reply;
}

static arb_state arb;  // the app or the CLI drives the phone, never both: src/hid/arbiter.h
static void releaseHeldBy(int side) {
  if (arb_gone(&arb, side)) {
    mouse.release(MOUSE_LEFT);
    holdUntil = 0;
  }
}

const char *const APP_BUSY = "err busy: the app is using the board";

// An HID command from who; the side that leaves lets go of the button it held (loop()).
String drive(const String &line, char who) {
  int sp = line.indexOf(' ');
  String cmd = sp < 0 ? line : line.substring(0, sp);
#ifdef HID_TRANSPORT_BLE
  // Queued for a phone that has since dropped or re-subscribed the pointer: its coordinates are stale.
  if (hid_ble() && ble_cmd_stale() && cmd != "ping" && cmd != "pace") return "err Bluetooth HID session changed";
#endif
  String reply = run(line);
  bool counted = cmd != "ping" && cmd != "pace";  // the app pings every 2 s; neither moves anything
#ifdef HID_TRANSPORT_BLE
  if (hid_ble() && !ble_hid_command_ok()) {
    holdUntil = 0;  // Recovery releases all inputs on the next poll.
    // A `type` that stopped part-way says how far it got, so the app types only the rest.
    if (!reply.startsWith("err typed ")) reply = "err Bluetooth HID report failed";
  }
#endif
  if (counted) diag_hid_command(reply == "ok");
  arb_after(&arb, who == FROM_CLI ? ARB_CLI : ARB_APP, cmd.c_str(), reply == "ok");
  return reply;
}

const char *resetReason() {
  switch (esp_reset_reason()) {
    case ESP_RST_POWERON: return "power-on";
    case ESP_RST_BROWNOUT: return "brownout";
    case ESP_RST_TASK_WDT: case ESP_RST_INT_WDT: case ESP_RST_WDT: return "watchdog";
    case ESP_RST_PANIC: return "crash";
    case ESP_RST_SW: return "software";
    case ESP_RST_USB: return "usb";
    default: return "other";
  }
}

const char *usbState() {
  if (!tud_mounted()) return "off";
  return tud_suspended() ? "asleep" : "ok";
}

// The last crash saved in the core dump partition (kept until the next one): task, PC, backtrace. Read at boot,
// so a crash on a board plugged into the phone can be looked up over BLE (`crash`) without a serial cable.
static String lastCrash = "none";

void readCrash() {
  auto *c = (esp_core_dump_summary_t *)malloc(sizeof(esp_core_dump_summary_t));
  if (c && esp_core_dump_image_check() == ESP_OK && esp_core_dump_get_summary(c) == ESP_OK) {
    char b[200];
    int n = snprintf(b, sizeof b, "%.16s pc %08lx bt", c->exc_task, (unsigned long)c->exc_pc);
    for (int i = 0; i < (int)c->exc_bt_info.depth && i < 12 && n < (int)sizeof b - 10; i++)
      n += snprintf(b + n, sizeof b - n, " %08lx", (unsigned long)c->exc_bt_info.bt[i]);
    // Is it this build's? A dump stays until the next crash; erase it once read, so the next one is fresh
    // (2026-11-13: an mdns dump of unknown age was all there was after a reset).
    char sha[17] = {0};
    esp_app_get_elf_sha256(sha, sizeof sha);
    bool mine = !strncmp((const char *)c->app_elf_sha256, sha, 16);
    lastCrash = String(b) + (mine ? " (this build)" : " (older build)");
    esp_core_dump_image_erase();
  }
  free(c);
}

// The last replies, so a side that lost one can ask what happened (cy41 #105: a `move` done in 848 ms whose reply
// never arrived; the app timed out at 6.3 s and could not tell). `result <id>` -> `ok <the reply>`, read only.
struct Recent {
  String id, reply;
  char who;
};
static Recent recent[8];
static int recentNext;

void keepReply(const String &id, const String &reply, char who) {
  recent[recentNext] = {id, reply, who};
  recentNext = (recentNext + 1) % 8;
}

String recentReply(const String &id, char who) {
  if (!id.length() || id.indexOf(' ') >= 0) return "err usage: result ID";
  for (int i = 1; i <= 8; i++) {
    const Recent &r = recent[(recentNext - i + 8) % 8];
    if (r.who == who && r.id == id) return "ok " + r.reply;
  }
  return "err unknown id (not among the last 8 replies)";
}

// Board-level commands from the app or the CLI (who); everything else is an HID command for run().
static bool appHears;  // the app listens and shares what it heard

// The app's transcripts for the CLI, ~3 KB in PSRAM once the app shares any.
static heard_ring *heardRing() {
  static heard_ring *r;
  if (!r && (r = (heard_ring *)heap_caps_calloc(1, sizeof *r, MALLOC_CAP_SPIRAM))) heard_clear(r);
  return r;
}

String board(const String &line, const String &id, char who) {
  int sp = line.indexOf(' ');
  String cmd = sp < 0 ? line : line.substring(0, sp);
  String arg = sp < 0 ? "" : line.substring(sp + 1);
  long a = 0, b = 0;
  int n = sscanf(arg.c_str(), "%ld %ld", &a, &b);
  // Getting the board back on a network outranks the app's use of it (2026-11-11): `net` goes through.
  if (who == FROM_CLI && !arb_allowed(ARB_CLI, ble_app_active()) && cmd != "crash" && cmd != "net") return APP_BUSY;
  if (cmd == "stream") {
    unsigned long at = 0;
    char extra;
    bool resume = sscanf(arg.c_str(), "on at %lu %c", &at, &extra) == 1;
    if (arg != "on" && arg != "off" && !resume) return "err usage: stream on [at MS]|off";
    video_stream(arg != "off", who);
    if (resume && who == FROM_CLI) video_cli_resume(at);
    return "ok";
  }
  // A computer on the USB link with the board in USB input mode: the board's mouse and keyboard are that computer's
  // own, so a tap would move its pointer. It may only switch the board to Bluetooth input (which restarts it with a
  // serial-only USB port, hid_dual.cpp); no input until then.
  bool usbLink = who == FROM_CLI && cli_slot() == CLI_USB_SLOT;
  if (usbLink && !hid_ble() &&
      (cmd == "move" || cmd == "click" || cmd == "press" || cmd == "release" || cmd == "abs" || cmd == "home" ||
       cmd == "homescreen" || cmd == "flick" || cmd == "scroll" || cmd == "type" || cmd == "utype" || cmd == "key"))
    return "err switch the board to Bluetooth input first (hidmode ble)";
  // The CLI must not change what the app relies on: the mirroring format, the radio, the pairing.
  if (who == FROM_CLI && (cmd == "app" || cmd == "log" || cmd == "unpair" || cmd == "res" || cmd == "fps" ||
                          cmd == "txpower" || cmd == "coex" || (cmd == "hidmode" && !(usbLink && arg == "ble")) ||
                          cmd == "ptrmode"))
    return "err not available from the CLI";
  if (cmd == "net" && who == FROM_CLI) {  // the board's Wi-Fi for the CLI's link (docs/cli-protocol.md, "Wi-Fi link")
    if (arg.length()) {
      if (!arg.startsWith("{")) return "err usage: net [{\"mode\":\"ap\"} | {\"mode\":\"sta\",\"ssid\":...,\"pass\":...}]";
      net_request(arg);  // applied by net_poll(): the reply goes out first
      return "ok";
    }
    return "ok " + net_json(false);
  }
#ifdef M5_STOPWATCH
  if (cmd == "ui" && who == FROM_APP)  // the screen (stopwatch_ui.h); unknown keys are ignored
    return stopwatch_ui_line(arg.c_str()) ? "ok" : "err usage: ui {json} | ui off";
  if (cmd == "swpress" && who == FROM_APP)  // tests over USB serial: a StopWatch button held MS
    return stopwatch_press(arg.c_str()) ? "ok" : "err usage: swpress yellow|blue MS";
  if ((cmd == "answer" || cmd == "answer+") && who == FROM_APP)  // a done task's answer, in parts (stopwatch_ui.h)
    return stopwatch_answer_line(arg.c_str(), cmd == "answer+") ? "ok" : "err no screen";
  if (cmd == "picks" && who == FROM_APP)  // the quick intents: yellow picks one (stopwatch_ui.h)
    return stopwatch_picks_line(arg.c_str()) ? "ok" : "err usage: picks [\"name\", ...]";
  if (cmd == "voice" && who == FROM_APP)  // what the app heard from the StopWatch's mic (voice_rec.h)
    return stopwatch_voice_line(arg.c_str()) ? "ok" : "err usage: voice heard <text> | voice fail <code>";
#endif
  if (cmd == "app" || cmd == "log") {  // debug relay: Mac -> app ("app run ...") and app -> Mac ("log ...")
    ble_reply(cmd + " " + arg);         // every peer sees it; each side ignores lines it doesn't handle
    if (cmd == "log") cli_usb_print("log " + arg);  // and a Mac on USB serial
    return "ok";
  }
  // Phone audio for the CLI (docs/cli-protocol.md, "Phone audio"): the app shares what it heard, the CLI reads it
  // (`heard`) or asks for the raw audio to transcribe itself (`listen raw on`, Wi-Fi only).
  if (cmd == "hear" && who == FROM_APP) {
    appHears = arg == "on";
    if (!appHears && heardRing()) heard_clear(heardRing());
    return "ok";
  }
  if (cmd == "heard" && who == FROM_APP) {
    if (heardRing()) heard_add(heardRing(), millis(), arg.c_str(), arg.length());
    return "ok";
  }
  if (cmd == "heard") {
    static char out[HEARD_LINES * 64 + 64];
    int room = (int)cli_mtu() - 3 - CLI_OVERHEAD - 1 - 16;  // ATT, seal, kind byte, "<id> ok "
    static const heard_ring none = {};
    heard_json(heardRing() ? heardRing() : &none, millis(), appHears, out, room > 0 && room < (int)sizeof out ? room : sizeof out);
    return String("ok ") + out;
  }
  if (cmd == "listen" && who == FROM_CLI) {
    if (arg != "raw on" && arg != "raw off") return "err usage: listen raw on|off";
    if (arg == "raw on" && !cli_wifi()) return "err raw audio needs the Wi-Fi link (esp32agent net)";
    cli_audio(arg == "raw on");
    return "ok";
  }
  if (cmd == "result") return recentReply(arg, who);
#if defined(M5_STOPWATCH) || defined(HID_DUAL)
  if (cmd == "ota") {  // the app's Update Board: start the Wi-Fi listener now (ota.h, ota_open)
    if (arg != "on") return "err usage: ota on";
    const char *why = ota_open();
    return *why ? String("err ") + why : String("ok");
  }
#endif
  if (cmd == "logs") return board_log_page(arg);  // the RAM log, a page at a time (logbuf.h)
  if (cmd == "vdbg") return "ok " + video_debug();  // why a frozen screen stays frozen (video_link.cpp)
  if (cmd == "crash") return String("ok rst ") + resetReason() + ", last dump: " + lastCrash;
  if (cmd == "snap") { video_snap(id, who); return ""; }  // replies when the GOP is sent
  if (cmd == "bench") {
    if (n < 1 || a <= 0 || a > 4096) return "err usage: bench KB (1-4096)";
    video_bench(id, a, who);
    return "";
  }
  if (cmd == "res") {
    if (n < 2 || a < 160 || b < 160 || a > 1920 || b > 2560) return "err usage: res W H";
    cfg_set_res(a, b);
    airplay_set_display(a, b, cfg_fps());
    return "ok";
  }
  if (cmd == "fps") {
    if (n < 1 || a < 1 || a > 60) return "err usage: fps N (1-60)";
    cfg_set_fps(a);
    airplay_set_display(cfg_width(), cfg_height(), a);
    return "ok";
  }
  if (cmd == "txpower") {  // A/B knob in 0.25 dBm (8-84), not stored: every boot starts at 5 dBm
    if (n < 1 || a < 8 || a > 84 || esp_wifi_set_max_tx_power(a) != ESP_OK) return "err usage: txpower 8-84";
    return "ok";
  }
  if (cmd == "coex") {  // A/B knob, not stored: every boot starts at balance
    if (arg.length() && !net_coex(arg)) return "err usage: coex bt|balance|wifi";
    return String("ok ") + net_coex_mode();
  }
  if (cmd == "own") {  // LAN lock (src/net/lan_lock.h): `own` shows the owner, `own off` forgets it, `own IP` sets it
    char ip[16];
    if (arg == "off") net_set_owner(0);
    else if (arg.length()) {
      uint32_t a;
      if (!lan_parse_ip(arg.c_str(), &a) || !a) return "err usage: own [IP | off]";
      if (strcmp(net_mode(), "ap") == 0) return "err not on a home network";
      net_set_owner(a);
    }
    lan_format_ip(lan_owner(), ip);
    return String("ok ") + (lan_owner() ? ip : "none") + (lan_locked() ? " locked" : "");
  }
#ifdef HID_DUAL
  if (cmd == "hidmode") {  // `hidmode` shows it; `hidmode usb|ble` saves it and restarts the board
    if (!arg.length()) return String("ok ") + (hid_ble() ? "ble" : "usb");
    if (arg != "usb" && arg != "ble") return "err usage: hidmode [usb|ble]";
    if (!hid_mode_save(arg == "ble")) return "err could not save the mode";
    restartAt = (millis() + 500) | 1;  // after the reply has gone out (BLE and serial)
    return "ok " + arg + ", restarting";
  }
  // `ptrmode` shows the pointer; `ptrmode abs|rel` keeps it and restarts the board into it, as `hidmode` does
  // (only one of the two mice can be in the USB descriptor, hid_dual.cpp; the Bluetooth report map is fixed at
  // boot too); the same one answers at once. A USB setting: BLE mode is always relative (src/hid/ptr_mode.h).
  // Both need AssistiveTouch on.
  if (cmd == "ptrmode") {
    if (!arg.length()) return String("ok ") + (hid_abs() ? "abs" : "rel");
    if (arg != "abs" && arg != "rel") return "err usage: ptrmode [abs|rel]";
    if (hid_ble() && arg == "abs") return "err the absolute pointer is USB only for now: over Bluetooth it can leave the screen stuck (issue #203)";
    if ((arg == "abs") == hid_abs()) return "ok " + arg;
    if (!hid_set_abs(arg == "abs")) return "err could not save the pointer mode";
    restartAt = (millis() + 500) | 1;
    return "ok " + arg + ", restarting";
  }
#endif
  if (cmd == "unpair") {
    ble_reply(id + " ok");  // answer before the link goes down
    ble_unpair();
    return "";
  }
  return drive(line, who);
}

// "abs":1 in the full and the short status while the pointer is the absolute mouse: the app sends `abs` and skips
// calibration. "ptr" (the default image, either mode): the pointer can be switched with `ptrmode`.
static const char *absField() { return absPointer() ? "\"abs\":1," : ""; }

static const char *cliVia() { return cli_wifi() ? "wifi" : cli_slot() == CLI_USB_SLOT ? "usb" : "ble"; }

String statusJson(bool full, char who) {
  static const char *apStates[] = {"idle", "connected", "streaming"};
  VideoStats v = video_stats(who);
  char s[BOARD_STATUS_CAP];
  snprintf(s, sizeof s,
           "{\"fw\":\"%s\",\"tchunk\":1,\"uni\":1,%s\"up\":%lu,\"rst\":\"%s\",\"heap\":%u,\"psram\":%u,\"usb\":\"%s\",\"net\":\"%s\",\"ip\":\"%s\",\"sta\":%d,"
           "\"ap\":\"%s\",\"w\":%u,\"h\":%u,\"kbps\":%lu,\"fps\":%.1f,\"idr\":%lu,\"gop\":%lu,\"vage\":%lu,\"ovf\":%lu,\"fz\":%d,\"lost\":%lu,\"own\":%d,"
           "\"ble\":{\"mtu\":%u,\"phy\":%u,\"kbps\":%lu,\"drop\":%lu,\"rdrop\":%lu,\"n\":%d},"
           "\"udp\":{\"n\":%d,\"kbps\":%lu,\"nack\":%lu,\"drop\":%lu}}",
           FW_VERSION, absField(), millis(), resetReason(), (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL),
           (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM), usbState(), net_mode(), net_ip().c_str(), net_peers(),
           apStates[airplay_state()], cfg_width(), cfg_height(), (unsigned long)v.kbps, v.fps, (unsigned long)v.idr_ms,
           (unsigned long)v.gop_bytes, (unsigned long)v.age_ms, (unsigned long)v.overflows, v.frozen, (unsigned long)v.lost, lan_locked(), ble_mtu(), ble_phy(), (unsigned long)ble_kbps(), (unsigned long)ble_drops(),
           (unsigned long)ble_reply_drops(), ble_peers(), wv_active(), (unsigned long)wv_kbps(),
           (unsigned long)wv_nacks(), (unsigned long)wv_drops());
  // owner: who drives the phone (app, cli, none); the CLI's busy is 1 while that is the app
  bool app = ble_app_active();
  if (who == FROM_CLI) {  // the CLI's own link, not the app's (ble.mtu above is the app's)
    size_t l = strlen(s);
    snprintf(s + l - 1, sizeof s - l + 1, ",\"link\":{\"via\":\"%s\",\"mtu\":%u,\"kbps\":%lu},\"txs\":%u}", cliVia(),
             cli_mtu(), (unsigned long)(cli_wifi() ? cli_tcp_kbps() : cli_slot() == CLI_USB_SLOT ? cli_usb_kbps() : ble_kbps()),
             ble_tx_stack_left());
  }
  const char *owner = arb_owner_name(arb_owner(app, cli_slot() >= 0));
  size_t len = strlen(s);
  snprintf(s + len - 1, sizeof s - len + 1, "%s,\"src\":\"%s\"}", board_status_fields(), airplay_source());
  len = strlen(s);
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) {  // the app tells a wireless-HID board by this field
    snprintf(s + len - 1, sizeof s - len + 1, ",\"hid\":\"%s\"}", ble_hid_ready() ? "ok" : "off");
    len = strlen(s);
  }
#endif
#ifdef HID_DUAL
  snprintf(s + len - 1, sizeof s - len + 1, ",\"hidm\":\"%s\",\"ptr\":\"%s\"}", hid_ble() ? "ble" : "usb",
           hid_abs() ? "abs" : "rel");
  len = strlen(s);
#endif
  snprintf(s + len - 1, sizeof s - len + 1, ",\"owner\":\"%s\"}", owner);
  // The Bluetooth name (the AirPlay name plus the suffix): iOS caches a peripheral's name, so after a reflash with
  // another --name the app showed the old one until iOS read it again. Letters, digits and spaces only (flash.sh).
  len = strlen(s);
  snprintf(s + len - 1, sizeof s - len + 1, ",\"name\":\"%s %s\"}", receiverName.c_str(), board_suffix().c_str());
  // AirPlay audio: packets, sound segments, a segment going on, sender volume (dB), records lost to the app
  airplay_audio_stats au = airplay_audio();
  len = strlen(s);
  snprintf(s + len - 1, sizeof s - len + 1, ",\"aud\":{\"pk\":%lu,\"seg\":%lu,\"snd\":%d,\"vol\":%.0f,\"drop\":%lu,\"hear\":%d,\"raw\":%d}}",
           (unsigned long)au.packets, (unsigned long)au.segments, au.sound, au.volume, (unsigned long)wv_audio_drops(),
           appHears, cli_audio_wanted());
  if (who == FROM_CLI) {
    len = strlen(s);
    snprintf(s + len - 1, sizeof s - len + 1, ",\"busy\":%d}", app);
  }
  if (full && strlen(s) < sizeof s - 1) return s;
  // On small MTUs, keep control and reconnect fields first; include diagnostics only if they fit.
  snprintf(s, sizeof s, "{\"fw\":\"%s\",\"tchunk\":1,\"uni\":1,%s\"up\":%lu,\"usb\":\"%s\",\"net\":\"%s\",\"ap\":\"%s\",\"src\":\"%s\",\"fz\":%d,\"owner\":\"%s\",\"own\":%d%s",
           FW_VERSION, absField(), millis(), usbState(), net_mode(), apStates[airplay_state()], airplay_source(), v.frozen, owner,
           lan_locked(), board_status_fields());
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) snprintf(s + strlen(s), sizeof s - strlen(s), ",\"hid\":\"%s\"", ble_hid_ready() ? "ok" : "off");
#endif
#ifdef HID_DUAL
  // Required too: a status read returns this same compact object, so without it an app that never saw the full
  // one took a dual board in USB mode for a USB-only board (no Input switch, wrong setup advice).
  snprintf(s + strlen(s), sizeof s - strlen(s), ",\"hidm\":\"%s\",\"ptr\":\"%s\"", hid_ble() ? "ble" : "usb",
           hid_abs() ? "abs" : "rel");
#endif
  if (who == FROM_CLI)
    snprintf(s + strlen(s), sizeof s - strlen(s), ",\"busy\":%d,\"ip\":\"%s\"", app, net_ip().c_str());
  const size_t required = strlen(s);
  snprintf(s + required, sizeof s - required, ",\"lost\":%lu", (unsigned long)v.lost);
  // The CLI's stall check (#192): ms since the board's last frame from AirPlay. fz only says the GOP overflowed.
  if (who == FROM_CLI) snprintf(s + strlen(s), sizeof s - strlen(s), ",\"vage\":%lu", (unsigned long)v.age_ms);
  const size_t withLoss = strlen(s);
  snprintf(s + withLoss, sizeof s - withLoss, ",\"rst\":\"%s\",\"ble\":{\"mtu\":%u}", resetReason(), ble_mtu());
  if (who == FROM_CLI)
    snprintf(s + strlen(s), sizeof s - strlen(s), ",\"link\":{\"via\":\"%s\",\"mtu\":%u}", cliVia(), cli_mtu());
  const size_t room = who == FROM_CLI ? cli_ctrl_room(cli_mtu()) : ble_mtu() - 3u;
  if (strlen(s) + 1 > room) s[withLoss + 1 <= room ? withLoss : required] = 0;
  strlcat(s, "}", sizeof s);
  return s;
}

void statusTask(void *) {
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(1000));
    diag_tick();
    if (!ble_connected()) continue;
    String s = statusJson(true, FROM_APP);
    if (s.length() > ble_mtu() - 3u) s = statusJson(false, FROM_APP);
    ble_status(s);
    if (cli_slot() >= 0) ble_cli_status(statusJson(true, FROM_CLI), statusJson(false, FROM_CLI));
  }
}

// Board log lines to the app ("blog ...", into its debug.log) so a stall on a board plugged into the phone leaves
// evidence: the AirPlay log, and board_log (the video link's switches and resumes, which stayed in the 8 KB RAM log
// and were gone before anyone looked, 2026-11-06). At most 16 a second; the rest are counted and reported later.
void relayLine(const char *msg) {
  static uint32_t windowStart, sent, skipped;
  static portMUX_TYPE mux = portMUX_INITIALIZER_UNLOCKED;
  uint32_t now = millis();
  bool send = false;
  uint32_t dropped = 0;
  portENTER_CRITICAL(&mux);
  if (now - windowStart >= 1000) { windowStart = now; sent = 0; }
  if (sent < 16) { sent++; send = true; dropped = skipped; skipped = 0; } else skipped++;
  portEXIT_CRITICAL(&mux);
  if (!send || !ble_connected()) return;
  String line = String("blog ") + now + " " + msg;
  if (dropped) line += String(" (+") + dropped + " skipped)";
  ble_reply(line);
}

// AirPlay log lines: to USB serial, the RAM log and the app.
void logLine(const char *msg) {
#if DEBUG_SERIAL
  Serial.printf("[%lu] %s\n", millis(), msg);
#endif
  board_log_keep(msg);
  relayLine(msg);
}

void startAirplay() {
  static airplay_cfg cfg;
  cfg.name = receiverName.c_str();
  esp_read_mac(cfg.hwaddr, ESP_MAC_WIFI_STA);
  cfg_ed25519_seed(cfg.ed25519_seed);
  cfg.width = cfg_width();
  cfg.height = cfg_height();
  cfg.max_fps = cfg_fps();
  cfg.on_config = video_on_config;
  cfg.on_au = video_on_au;
  cfg.on_audio = wv_audio;
  cfg.log = logLine;
  cfg.on_lost = video_on_lost;
  cfg.allow_peer = lan_peer_ok;  // on a home network: only the owner's phone mirrors
  if (!airplay_start(&cfg)) board_log("airplay: start failed");
}

void setup() {
  board_begin();
#ifdef HID_DUAL
  hid_mode_load();  // before any HID starts: USB or BLE for this boot
#endif
  Serial.begin(115200);
  board_log("firmware target: %s, input %s", firmware_target, hid_ble() ? "BLE HID" : "USB HID");
#if OTA_CRASH_TEST  // flash.sh --crash-test: an image that never comes up, to check the rollback after an update
  delay(3000);
  abort();
#endif
#if DEBUG_SERIAL
  for (int i = 0; i < 30 && !Serial; i++) delay(100);  // give a serial monitor 3 s to catch the boot lines
#endif
#ifdef HID_DUAL
  hid_dual_begin();  // starts the USB HID devices; routes input to USB or BLE by this boot's mode
#endif
  mouse.begin();
  keyboard.begin();
#if !defined(HID_DUAL) && !defined(HID_TRANSPORT_BLE)
  unicodeHid.begin();
#endif
  consumer.begin();
  USB.begin();  // already up (CDCOnBoot): its VID/PID and names are set in usb_id.cpp
  esp_task_wdt_config_t wdt = {.timeout_ms = WATCHDOG_MS, .idle_core_mask = 0, .trigger_panic = true};
  esp_task_wdt_reconfigure(&wdt);
  esp_task_wdt_add(NULL);
  readCrash();
  receiverName = boardName();

  net_begin();
  if (!video_begin()) board_log("video: no PSRAM for the GOP buffer");
  if (!wv_begin()) board_log("video: Wi-Fi video channel failed to start");
#ifndef HID_TRANSPORT_BLE
  // The signed release channel only ships images for the standard USB board.
  if (board_supports_usb_release() && !ota_begin()) board_log("ota: failed to start");
#elif defined(HID_DUAL)
  ota_log_slots();  // its listener starts on `ota on` (ota_open), in either mode: BLE mode has less RAM to spare
#endif
  arb_init(&arb);
  cli_begin();
  if (!cli_tcp_begin()) board_log("cli: Wi-Fi link failed to start");
  if (!cli_usb_begin()) board_log("cli: USB link failed to start");
  ble_begin(receiverName + " " + board_suffix());
  startAirplay();
  xTaskCreatePinnedToCore(statusTask, "status", 4096, NULL, 1, NULL, 1);
#ifdef M5_STOPWATCH
  stopwatch_ui_start((receiverName + " " + board_suffix()).c_str());
#endif
  board_log("boot %s fw %s: free internal heap %u (largest %u), PSRAM %u, reset %s\n", receiverName.c_str(), FW_VERSION,
                (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL),
                (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL),
                (unsigned)heap_caps_get_free_size(MALLOC_CAP_SPIRAM), resetReason());
}

void loop() {
  static bool linked = false, cliLinked = false;
  esp_task_wdt_reset();
#ifdef HID_TRANSPORT_BLE
  if (hid_ble()) {
    const auto session = ble_hid_session();
    if (holdSession != session) holdUntil = 0;
    ble_hid_command_begin(session);
    ble_hid_poll(holdUntil != 0);
  }
#endif
  if (restartAt && (int32_t)(millis() - restartAt) >= 0) {
    board_log("hidmode/ptrmode: restarting into the new input mode");
    delay(100);
    ESP.restart();
  }
  net_poll();
#ifdef M5_STOPWATCH
  // The screen's buttons, as unprompted reply lines like the `app` relay; the app ignores what it doesn't know.
  stopwatch_ui_link(ble_hid_ready(), ble_app_connected());
  stopwatch_ui_net(ble_peers() > 0 && !ble_app_connected() && !ble_hid_ready(), net_peers() > 0, airplay_state());
  for (char b[32]; stopwatch_ui_next(b, sizeof b);) {
    ble_reply(b);
    cli_usb_print(b);
  }
#endif
  bool cli = cli_slot() >= 0;
  // A gesture cut off mid-way must not leave the button held (long press); only the side that went holds it.
  bool app = ble_app_connected(), appActive = ble_app_active();
  if (linked && !app) {
    releaseHeldBy(ARB_APP);
    keyboard.releaseAll();
    video_stream(false, FROM_APP);
    appHears = false;  // until the app says so again
  }
  if (cliLinked && !cli) {
    releaseHeldBy(ARB_CLI);
    video_stream(false, FROM_CLI);
  }
  // The app wins: a CLI session up alongside it stops at once and is dropped shortly after, once its status
  // (owner app, busy 1) and the `err busy` replies to anything it sent are out, so it doesn't load the radio.
  static uint32_t cliDropAt = 0;
  if (appActive && cli) {
    if (!cliDropAt) {
      releaseHeldBy(ARB_CLI);
      video_stream(false, FROM_CLI);
      ble_cli_status(statusJson(true, FROM_CLI), statusJson(false, FROM_CLI));
      cliDropAt = millis() + 300;
    } else if ((int32_t)(millis() - cliDropAt) >= 0) {
      cli_drop();
      cliDropAt = millis() + 2000;  // once more later if it's still there
    }
  } else {
    cliDropAt = 0;
  }
  linked = app;
  cliLinked = cli;
  // A freshly updated image is kept once it has run a while or the app got through; a crash or watchdog
  // reset before that makes the bootloader go back to the previous one.
  if (holdUntil && (int32_t)(millis() - holdUntil) >= 0) {  // press_for ran out
    mouse.release(MOUSE_LEFT);
    holdUntil = 0;
    arb_after(&arb, arb.pressed, "release", true);
  }
  static bool confirmed = false;
  if (!confirmed && (linked || millis() > 30000)) { ota_confirm(); confirmed = true; }

  String line;
  // USB serial takes the same `<id> <command>` lines, for debugging from a Mac. Never wait for the rest of a line:
  // bytes without a newline (esptool's sync, say) held the loop until the watchdog reset the board.
  // cli_usb.cpp's task reads USB serial: the web Playground's records go to the CLI link, typed lines come here.
  bool serialOverflow = false;
  if (cli_usb_line(line, &serialOverflow)) {
    if (serialOverflow) {
      size_t idStart = 0, idEnd = 0;
      bool validId = unicode_request_id(line.c_str(), line.length(), &idStart, &idEnd) &&
                     idEnd < line.length() && idEnd - idStart <= 16;
      for (size_t i = idStart; validId && i < idEnd; ++i)
        validId = line[i] >= '0' && line[i] <= '9';
      cli_usb_print(validId ? line.substring(idStart, idEnd) + " err line too long" : "err line too long");
      return;
    }
    if (line.endsWith("\r")) line.remove(line.length() - 1);  // serial CRLF framing
    size_t payload = unicode_payload(line.c_str(), line.length());
    bool unicode = payload <= line.length();
    if (!unicode) line.trim();
    if (line.startsWith("0 net ")) { net_request(line.substring(6)); cli_usb_print("0 ok"); return; }
    if (line == "0 netinfo") { cli_usb_print("0 " + net_json(true)); return; }  // what the app reads over BLE (incl. vtok)
    if (line == "0 status") { cli_usb_print("0 " + statusJson(true, FROM_APP)); return; }
    if (line.startsWith("0 usbbench ") && !cli_usb_active()) {  // USB serial throughput: N KB of filler, then the time it took to queue them
      static uint8_t fill[512];
      memset(fill, 0xA5, sizeof fill);
      uint32_t kb = line.substring(11).toInt(), t0 = millis();
      for (uint32_t i = 0; i < kb * 2; i++) Serial.write(fill, sizeof fill);
      Serial.flush();
      Serial.printf("\n0 usbbench %lu KB in %lu ms\n", (unsigned long)kb, (unsigned long)(millis() - t0));
      return;
    }
    int sp = line.indexOf(' ');
    String id = sp < 0 ? line : line.substring(0, sp);
    String rest = sp < 0 ? "" : line.substring(sp + 1);
    if (unicode) {
      id = line.substring(0, unicode_command_start(line.c_str(), line.length()));
      id.trim();
      rest = "utype " + line.substring(payload);
    }
#ifdef HID_TRANSPORT_BLE
    // Unlike queued commands, a raw serial debug line has no captured HID session.
    if (hid_ble() && unicode)
      ble_hid_command_begin(ble_hid_session());
#endif
    cli_usb_print(id + " " + board(rest, id, FROM_APP));
    return;
  }
  char who;
  uint32_t recv = 0;
  bool cmdTooLong = false;
  if (!ble_pop_cmd(line, who, 50, &recv, &cmdTooLong)) return;
  uint32_t popped = millis();
  int sp = line.indexOf(' ');
  String id = sp < 0 ? line : line.substring(0, sp);
  String rest = sp < 0 ? "" : line.substring(sp + 1);
  size_t payload = unicode_payload(line.c_str(), line.length());
  if (payload <= line.length()) {
    id = line.substring(0, unicode_command_start(line.c_str(), line.length()));
    id.trim();
    rest = "utype " + line.substring(payload);
  } else rest.trim();
#if DEBUG_SERIAL
  unsigned long started = millis();
#endif
  String reply = cmdTooLong ? String("err line too long")
                            : (id.toInt() || id == "0" ? board(rest, id, who) : String("err missing request id"));
  if (reply.length()) {
    if (id.length() && !rest.startsWith("result")) keepReply(id, reply, who);
    ble_reply_timing(recv, popped - recv, millis() - popped);
    ble_reply(id.length() ? id + " " + reply : reply, who);
  }
#if DEBUG_SERIAL
  Serial.printf("%s -> %s (%lu ms)\n", line.c_str(), reply.c_str(), millis() - started);
#endif
}
