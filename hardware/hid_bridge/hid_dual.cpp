#ifdef HID_DUAL
#include "hid_dual.h"
#include "hid_mode.h"
#include "USBHIDMouse.h"
#include "USBHIDKeyboard.h"
#include "USBHIDConsumerControl.h"
#include "abs_mouse.h"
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
// A board that never chose (no "abs" key) gets the absolute mouse: taps land where aimed with no calibration.
// Except a board that ran BLE mode on firmware from before (BLE mode saved, no "gen"): its phone paired with the
// relative report map, and keeps it (hid_mode_load saves the choice, so this is decided once).
static bool absAtBoot() {
  nvs_handle_t h;
  uint8_t on = 1, ble = 0, g = 0;
  // no "hid" namespace: a new board (or one whose NVS was erased) that never chose: absolute
  if (nvs_flash_init() != ESP_OK || nvs_open("hid", NVS_READONLY, &h) != ESP_OK) return ptr_mode_abs_at_boot(false, 0, 0, 0);
  bool saved = nvs_get_u8(h, "abs", &on) == ESP_OK;  // Preferences::putBool stores a u8
  nvs_get_u8(h, "ble", &ble);
  bool gen = nvs_get_u8(h, "gen", &g) == ESP_OK;  // this firmware has run: not a board from before
  nvs_close(h);
  return ptr_mode_abs_at_boot(saved, on, ble, gen);
}
alignas(USBHIDMouse) static uint8_t relStore[sizeof(USBHIDMouse)];
alignas(AbsMouse) static uint8_t absStore[sizeof(AbsMouse)];
static USBHIDMouse *relDev;  // exactly one of the two is built (and so in the descriptor)
static AbsMouse *absDev;
static struct PickMouse {
  PickMouse() {
    if (absAtBoot()) absDev = new (absStore) AbsMouse();
    else relDev = new (relStore) USBHIDMouse();
  }
} pickMouse;  // before the keyboard: the descriptor keeps the standard build's order
static USBHIDKeyboard usbKeyboardDev;
static USBHIDConsumerControl usbConsumerDev;
static USBHIDMouse *usbMouse;  // set in USB mode only: the routing below
static USBHIDKeyboard *usbKeyboard;
static USBHIDConsumerControl *usbConsumer;
static BleHidMouse bleMouse;
static BleHidKeyboard bleKeyboard;
static BleHidConsumer bleConsumer;

void hid_dual_begin() {
  if (relDev) relDev->begin();
  if (absDev) absDev->begin();
  usbKeyboardDev.begin();
  usbConsumerDev.begin();
  ble_hid_use_absolute(absDev != nullptr);  // before ble_begin(): the Bluetooth mouse is the same kind
  if (hid_ble()) return;
  usbMouse = relDev;  // nullptr with the absolute mouse: the calls below go to absDev
  usbKeyboard = &usbKeyboardDev;
  usbConsumer = &usbConsumerDev;
}

static bool usbInput() { return usbKeyboard != nullptr; }  // USB mode
bool hid_abs() { return absDev != nullptr; }  // either mode: the USB mouse and the Bluetooth one are the same kind
bool hid_abs_boot() { return absDev != nullptr; }  // hid_mode_load: before hid_dual_begin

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

void DualConsumer::press(uint16_t u) {
  if (usbConsumer) usbConsumer->press(u);
  else bleConsumer.press(u);
}
void DualConsumer::release() {
  if (usbConsumer) usbConsumer->release();
  else bleConsumer.release();
}
#endif
