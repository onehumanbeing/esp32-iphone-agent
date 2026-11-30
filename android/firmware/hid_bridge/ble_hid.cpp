#ifdef HID_TRANSPORT_BLE
#include "ble_hid.h"
#include "ble_link.h"
#include "hid_keys.h"
#include "board_support.h"
#include "ble_hid_target.h"
#include "usb_id.h"
#include <NimBLEDevice.h>
#include <NimBLEHIDDevice.h>
#include "nimble/nimble/host/include/host/ble_hs.h"
#include "USBHIDKeyboard.h"
#include "tusb.h"
#include "logbuf.h"
#include "abs_mouse.h"  // its screen range and glide bounds (ABS_POINTER)

static NimBLEHIDDevice *hidDevice;
static NimBLECharacteristic *inputs[4];
static BleHidTarget target;
static unsigned lastGeneration;
static bool failed, releasePending;
static uint8_t mouseButtons, keys[8];
static uint32_t batteryAt, lastReportAt;
static volatile uint32_t reportsSent, reportsFailed, reportsWaited, reportMaxMs;  // ble_hid_diag

static const size_t POINTER_REPORT = 5;  // mouse: buttons, x, y, wheel, pan; pen: tip/range, x, y
#if ABS_POINTER
static const int INPUTS = 4;  // pen, keyboard, consumer, mouse
#else
static const int INPUTS = 3;
#endif

static void resetReports() {
  uint8_t zero[8] = {};
  inputs[0]->setValue(zero, POINTER_REPORT);
  inputs[1]->setValue(zero, 8);
  inputs[2]->setValue(zero, 2);
  if (INPUTS > 3) inputs[3]->setValue(zero, 5);
}

class HidSubscription : public NimBLECharacteristicCallbacks {
  void onSubscribe(NimBLECharacteristic *c, NimBLEConnInfo &info, uint16_t sub) override {
    board_log("hid: input %u notify %s", (unsigned)c->getHandle(), sub & 1 ? "on" : "off");
    if (c == inputs[0]) ble_hid_subscribe(info.getConnHandle(), sub & 1);  // the pointer's subscription is the session
  }
};
static HidSubscription hidSubscription;

void ble_hid_begin(NimBLEServer *server) {
  auto *hid = new NimBLEHIDDevice(server);
  hidDevice = hid;
  static uint8_t map[] = {
#if ABS_POINTER
    // Pen, report 1: tip switch, in range, padding, X and Y 0-32767 (5 bytes). Linux 4.x+ marks a pen as a direct
    // device, so Android takes X/Y as screen positions. Not a multitouch touch screen: kernels without hid-multitouch
    // (3.10, Mi Note 2026-11-30) then bind no driver at all, keyboard included.
    0x05, 0x0D, 0x09, 0x02, 0xA1, 0x01, 0x85, 0x01,  // Digitizer, Pen, Application
    0x09, 0x20, 0xA1, 0x00,                          //   Stylus, Physical
    0x09, 0x42, 0x09, 0x32, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x02, 0x81, 0x02,
    0x95, 0x06, 0x81, 0x03,
    0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF, 0x7F, 0x35, 0x00, 0x46, 0xFF, 0x7F,
    0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
    0xC0, 0xC0,
    // Relative mouse, report 4: where the pen is not direct (old kernels see a touchpad), `move`/`home` drive a cursor.
    TUD_HID_REPORT_DESC_MOUSE(HID_REPORT_ID(4)),
#else
    TUD_HID_REPORT_DESC_MOUSE(HID_REPORT_ID(1)),
#endif
    TUD_HID_REPORT_DESC_KEYBOARD(HID_REPORT_ID(2)),
    TUD_HID_REPORT_DESC_CONSUMER(HID_REPORT_ID(3))
  };
  hid->setReportMap(map, sizeof map);
  hid->setManufacturer("ESP32 iPhone Agent");
  hid->setPnp(2, MANINA_USB_VID, MANINA_USB_PID, 0x0101);  // usb_id.h
  hid->setHidInfo(0, 3);
  // Created pointer first, mouse second: Android 6's Bluetooth stack subscribed only the first three input reports
  // (Mi Note, 2026-11-30), and the keyboard and consumer reports matter least there.
  static const int order[] = {0, 3, 1, 2};  // pen, mouse, keyboard, consumer
  for (int i : order) if (i < INPUTS) inputs[i] = hid->getInputReport(i + 1);
  resetReports();
  for (int i = 0; i < INPUTS; i++) inputs[i]->setCallbacks(&hidSubscription);
  hid->getOutputReport(2)->setValue(uint8_t(0));
  // Let the board supply the battery level; a board without a battery reports zero.
  hid->setBatteryLevel(board_battery_percent());
  batteryAt = millis();
}

void ble_hid_disconnected(uint16_t handle) {
  target.disconnect(handle);
}

uint32_t ble_hid_session() { return target.session(); }

void ble_hid_claim(uint16_t handle, bool subscribed) {
  if (target.subscribe(handle, ble_hid_trusted(handle), subscribed)) resetReports();
}

bool ble_hid_allows(int handle) {
  return handle >= 0 && target.allows(handle, ble_hid_trusted(handle));
}

bool ble_hid_ready() {
  return ble_hid_trusted(BleHidTarget::peer(target.session()));
}

bool ble_hid_command_begin(uint32_t session) {
  if (session != target.session()) return false;
  failed = false;
  if (lastGeneration != session) {
    mouseButtons = 0;
    memset(keys, 0, sizeof keys);
    releasePending = false;
    lastGeneration = session;
  }
  return true;
}

bool ble_hid_command_ok() {
  // A press may already have reached the phone. Retry its release in the main loop.
  if (failed) releasePending = true;
  return !failed;
}

static void send(int input, const void *data, size_t size) {
  if (failed) return;
  // A notification can also fail during timer expiry or disconnect cleanup, outside a command.
  int handle = BleHidTarget::peer(lastGeneration);
  uint32_t start = millis();
  for (;;) {
    if (handle < 0 || target.session() != lastGeneration || !ble_hid_ready()) {
      failed = releasePending = true;
      reportsFailed++;
      return;
    }
    // As in the video path, retry only when the host runs out of buffers.
    os_mbuf *packet = ble_hs_mbuf_from_flat(data, size);
    int rc = packet ? ble_gatts_notify_custom(handle, inputs[input]->getHandle(), packet) : BLE_HS_ENOMEM;
    if (rc == 0) {
      lastReportAt = millis();
      uint32_t took = lastReportAt - start;
      reportsSent++;
      if (took) reportsWaited++;
      if (took > reportMaxMs) reportMaxMs = took;
      return;
    }
    if (rc != BLE_HS_ENOMEM || millis() - start >= 100) {
      failed = releasePending = true;
      reportsFailed++;
#if DEBUG_SERIAL
      Serial.printf("BLE HID report failed: rc=%d\n", rc);
#endif
      return;
    }
    vTaskDelay(1);
  }
}

void ble_hid_diag(uint32_t *sent, uint32_t *failedReports, uint32_t *waited, uint32_t *maxMs) {
  *sent = reportsSent;
  *failedReports = reportsFailed;
  *waited = reportsWaited;
  *maxMs = reportMaxMs;
  reportMaxMs = 0;
}

void ble_hid_poll(bool timedHold) {
  uint32_t now = millis();
  if (hidDevice && now - batteryAt >= 30000) {
    hidDevice->setBatteryLevel(board_battery_percent(), true);
    batteryAt = now;
  }
  // An explicit press_for has its own deadline. Unbounded idle presses still expire after five seconds.
  if (ble_hid_ready() && (releasePending || (!timedHold && mouseButtons && now - lastReportAt >= 5000))) {
    if (!ble_hid_command_begin(lastGeneration)) return;
    uint8_t zero[8] = {};
    send(0, zero, POINTER_REPORT);
    send(1, zero, 8);
    send(2, zero, 2);
    if (INPUTS > 3) send(3, zero, 5);
    if (!failed) {
#if DEBUG_SERIAL
      if (releasePending) Serial.println("BLE HID inputs released after command failure");
#endif
      mouseButtons = 0;
      memset(keys, 0, sizeof keys);
      releasePending = false;
    } else {
      releasePending = true;
    }
  }
}

#if ABS_POINTER
// `abs` drives the pen, `move`/`home` the mouse; a press or release goes to whichever moved last.
static uint16_t penX, penY;
static bool penMode = true;
static void sendPen() {
  uint8_t touching = mouseButtons ? 0x03 : 0;  // tip and in range go up and down together: no hover in between
  uint8_t report[] = {touching, (uint8_t)penX, (uint8_t)(penX >> 8), (uint8_t)penY, (uint8_t)(penY >> 8)};
  send(0, report, sizeof report);
}
static void sendMouse(int8_t x, int8_t y, int8_t wheel, int8_t pan) {
  int8_t report[] = {static_cast<int8_t>(mouseButtons), x, y, wheel, pan};
  send(3, report, sizeof report);
}
void BleHidMouse::moveTo(long x, long y) {
  penMode = true;
  penX = constrain(x, 0, AbsMouse::FULL);
  penY = constrain(y, 0, AbsMouse::FULL);
  if (mouseButtons) sendPen();  // a lifted pen has no position to report; the next press carries it
}
void BleHidMouse::glideTo(long x, long y, int step, int ms) {  // bounded like AbsMouse::glideTo
  step = max(step, (int)AbsMouse::MIN_STEP);
  x = constrain(x, 0, AbsMouse::FULL);
  y = constrain(y, 0, AbsMouse::FULL);
  long x0 = penX, y0 = penY;
  long n = min(max(labs(x - x0), labs(y - y0)) / step + 1, (long)AbsMouse::MAX_REPORTS);
  for (long i = 1; i <= n && !failed; i++) {
    moveTo(x0 + (x - x0) * i / n, y0 + (y - y0) * i / n);
    delay(ms);
  }
}
void BleHidMouse::move(int dx, int dy, int8_t wheel, int8_t pan) {
  penMode = false;
  sendMouse(constrain(dx, -127, 127), constrain(dy, -127, 127), wheel, pan);
}
void BleHidMouse::press(uint8_t buttons) { mouseButtons |= buttons; penMode ? sendPen() : sendMouse(0, 0, 0, 0); }
void BleHidMouse::release(uint8_t buttons) {
  mouseButtons &= ~buttons;
  if (penMode) sendPen(); else sendMouse(0, 0, 0, 0);
}
bool BleHidMouse::held() const { return mouseButtons; }
#else
void BleHidMouse::move(int8_t x, int8_t y, int8_t wheel, int8_t pan) {
  int8_t report[] = {static_cast<int8_t>(mouseButtons), x, y, wheel, pan};
  send(0, report, sizeof report);
}
void BleHidMouse::press(uint8_t buttons) { mouseButtons |= buttons; move(0, 0); }
void BleHidMouse::release(uint8_t buttons) { mouseButtons &= ~buttons; move(0, 0); }
#endif

void BleHidKeyboard::press(uint8_t key) {
  if (!hid_key_press(keys, key, KeyboardLayout_en_US)) { failed = true; return; }
  send(1, keys, sizeof keys);
}
void BleHidKeyboard::releaseAll() { memset(keys, 0, sizeof keys); send(1, keys, sizeof keys); }
size_t BleHidKeyboard::write(uint8_t value) {
  if (value >= 128) { failed = true; return 0; }
  press(value);
  if (failed) return 0;  // the key-down never reached the phone: not typed
  delay(8);
  releaseAll();  // if only this fails, the character is in; ble_hid_poll releases the key
  delay(8);
  return 1;
}

void BleHidConsumer::press(uint16_t usage) {
  uint8_t report[] = {static_cast<uint8_t>(usage), static_cast<uint8_t>(usage >> 8)};
  send(2, report, sizeof report);
}
void BleHidConsumer::release() { press(0); }
#endif
