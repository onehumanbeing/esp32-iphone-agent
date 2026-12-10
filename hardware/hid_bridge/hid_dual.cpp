#ifdef HID_DUAL
#include "hid_dual.h"
#include "hid_mode.h"
#include "USBHIDMouse.h"
#include "USBHIDKeyboard.h"
#include "USBHIDConsumerControl.h"
#include "abs_mouse.h"
#include "unicode_hid.h"
#include "src/hid/ptr_mode.h"
#include <new>
#include <nvs.h>
#include <nvs_flash.h>

// Static, like the USB build: CDCOnBoot runs USB.begin() in app_main() before setup(), and TinyUSB refuses an
// interface added after that ("TinyUSB has already started!"). The mode is only known in setup() (NVS), so the
// USB HID interfaces are always in the descriptor and BLE mode just never sends on them (2026-11-19: created in
// setup(), they never reached the phone; every move answered ok and no pointer showed).
//
// The mouse is one of two, chosen here, before app_main(): with both in the descriptor iOS took no click from the
// relative one (iPhone 15, 2026-11-23: it moved, its clicks never reached the screen, calibration failed; the
// same image without the absolute mouse calibrated at once). So the descriptor is either the standard build's or
// the --abs build's, and `ptrmode` restarts the board. NVS is read with the IDF calls: Arduino's initArduino()
// opens it only later (its nvs_flash_init() then finds it open, and goes on as before).
// The same choice is the Bluetooth mouse's in BLE mode (ble_hid_use_absolute): `ptrmode` is one setting for both.
// A board that never chose (no "abs" key) gets the relative mouse: absolute is the user's choice (ptr_mode.h).
// BLE mode always the relative one: the absolute BLE mouse could leave the screen stuck (issue #203, ptr_mode.h).
// Bluetooth input mode, read before app_main() like absAtBoot: then no USB HID interface is built at all, so a
// computer the board is plugged into for power (and the web Playground's USB link) sees a serial port only, never
// a keyboard and mouse (macOS asked to identify the keyboard; 2026-12-01 plan, Brain #1431 follow-up).
static bool bleAtBoot() {
  nvs_handle_t h;
  uint8_t ble = 0;
  if (nvs_flash_init() != ESP_OK || nvs_open("hid", NVS_READONLY, &h) != ESP_OK) return false;
  nvs_get_u8(h, "ble", &ble);
  nvs_close(h);
  return ble == 1;
}
static bool absAtBoot() {
  nvs_handle_t h;
  uint8_t on = 1, ble = 0;
  // no "hid" namespace: a new board (or one whose NVS was erased) that never chose: relative
  if (nvs_flash_init() != ESP_OK || nvs_open("hid", NVS_READONLY, &h) != ESP_OK) return ptr_mode_abs_at_boot(false, 0, 0);
  bool saved = nvs_get_u8(h, "abs", &on) == ESP_OK;  // Preferences::putBool stores a u8
  nvs_get_u8(h, "ble", &ble);
  nvs_close(h);
  return ptr_mode_abs_at_boot(saved, on, ble);
}
alignas(USBHIDMouse) static uint8_t relStore[sizeof(USBHIDMouse)];
alignas(AbsMouse) static uint8_t absStore[sizeof(AbsMouse)];
alignas(USBHIDKeyboard) static uint8_t kbdStore[sizeof(USBHIDKeyboard)];
alignas(USBHIDConsumerControl) static uint8_t ccStore[sizeof(USBHIDConsumerControl)];
alignas(UnicodeHid) static uint8_t uniStore[sizeof(UnicodeHid)];
static USBHIDMouse *relDev;  // exactly one of the two is built (and so in the descriptor); none in BLE mode
static AbsMouse *absDev;
static USBHIDKeyboard *usbKeyboardDev;
static USBHIDConsumerControl *usbConsumerDev;
static UnicodeHid *usbUnicodeDev;
static bool bleBoot;  // BLE mode at boot: no USB HID interface (absDev stays null, so hid_abs() is the BLE mouse's kind below)
static bool bleAbs;
static struct PickDevices {
  PickDevices() {
    bool abs = absAtBoot();
    bleBoot = bleAtBoot();
    if (bleBoot) { bleAbs = abs; return; }
    if (abs) absDev = new (absStore) AbsMouse();
    else relDev = new (relStore) USBHIDMouse();
    usbKeyboardDev = new (kbdStore) USBHIDKeyboard();  // after the mouse: the standard build's order
    usbConsumerDev = new (ccStore) USBHIDConsumerControl();
    usbUnicodeDev = new (uniStore) UnicodeHid();  // last: the other devices keep their descriptors and report IDs
  }
} pickDevices;
static USBHIDMouse *usbMouse;  // set in USB mode only: the routing below
static USBHIDKeyboard *usbKeyboard;
static USBHIDConsumerControl *usbConsumer;
static BleHidMouse bleMouse;
static BleHidKeyboard bleKeyboard;
static BleHidConsumer bleConsumer;

void hid_dual_begin() {
  if (relDev) relDev->begin();
  if (absDev) absDev->begin();
  if (usbKeyboardDev) usbKeyboardDev->begin();
  if (usbConsumerDev) usbConsumerDev->begin();
  if (usbUnicodeDev) usbUnicodeDev->begin();
  ble_hid_use_absolute(hid_abs());  // before ble_begin(): the Bluetooth mouse is the same kind
  if (hid_ble() || bleBoot) return;
  usbMouse = relDev;  // nullptr with the absolute mouse: the calls below go to absDev
  usbKeyboard = usbKeyboardDev;
  usbConsumer = usbConsumerDev;
}

static bool usbInput() { return usbKeyboard != nullptr; }  // USB mode
bool hid_abs() { return absDev != nullptr || bleAbs; }  // either mode: the USB mouse and the Bluetooth one are the same kind
bool hid_abs_boot() { return hid_abs(); }  // hid_mode_load: before hid_dual_begin

bool hid_set_abs(bool on) { return hid_abs_save(on); }

void DualMouse::move(int8_t x, int8_t y, int8_t wheel, int8_t pan) {
  if (usbInput() && absDev) absDev->move(x, y, wheel, pan);  // emulated: `home`, `move` and the scroll wheel still work
  else if (usbMouse) usbMouse->move(x, y, wheel, pan);
  else bleMouse.move(x, y, wheel, pan);
}
void DualMouse::press(uint8_t b) {
  if (usbInput() && absDev) absDev->press(b);
  else if (usbMouse) usbMouse->press(b);
  else bleMouse.press(b);
}
void DualMouse::release(uint8_t b) {
  if (usbInput() && absDev) absDev->release(b);
  else if (usbMouse) usbMouse->release(b);
  else bleMouse.release(b);
}
// Only while hid_abs() (the `abs` command checks it): the USB absolute mouse, or the Bluetooth one in BLE mode
void DualMouse::moveTo(long x, long y) {
  if (usbInput()) { if (absDev) absDev->moveTo(x, y); }
  else bleMouse.moveTo(x, y);
}
void DualMouse::glideTo(long x, long y, int step, int ms) {
  if (usbInput()) { if (absDev) absDev->glideTo(x, y, step, ms); }
  else bleMouse.glideTo(x, y, step, ms);
}
bool DualMouse::held() const { return usbInput() ? absDev && absDev->held() : bleMouse.held(); }

size_t DualKeyboard::press(uint8_t k) {
  if (usbKeyboard) return usbKeyboard->press(k);
  bleKeyboard.press(k);
  return 1;
}
void DualKeyboard::releaseAll() {
  if (usbKeyboard) usbKeyboard->releaseAll();
  else bleKeyboard.releaseAll();
}
size_t DualKeyboard::write(uint8_t v) { return usbKeyboard ? usbKeyboard->write(v) : bleKeyboard.write(v); }

bool hid_unicode() { return usbInput() && usbUnicodeDev; }
bool hid_unicode_send(uint16_t unit) { return hid_unicode() && usbUnicodeDev->send(unit); }

void DualConsumer::press(uint16_t u) {
  if (usbConsumer) usbConsumer->press(u);
  else bleConsumer.press(u);
}
void DualConsumer::release() {
  if (usbConsumer) usbConsumer->release();
  else bleConsumer.release();
}
#endif
