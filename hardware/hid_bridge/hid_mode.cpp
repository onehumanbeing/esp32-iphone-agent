#ifdef HID_DUAL
#include "hid_mode.h"
#include <Preferences.h>
#include "src/hid/ptr_mode.h"

static ptr_mode_boot_t bootState;

void hid_mode_load() {
  Preferences p;
  p.begin("hid", false);
  bool ble = p.getBool("ble", false);  // a board that never chose: USB, as the standard firmware
  bool storedChanged = p.getBool("changed", false);
  // The pointer the mouse was built with (hid_dual.cpp, before setup). Saved as the USB choice only in USB mode: BLE
  // mode is always relative (ptr_mode.h), and that must not make a later USB boot relative too.
  bool abs = hid_abs_boot();
  if (!ble && !p.isKey("abs")) p.putBool("abs", abs);
  if (!p.isKey("gen")) p.putUChar("gen", 2);
  // BLE mode: the report map the phone last read. Another one (`ptrmode` switched it, or a Unicode upgrade) is
  // announced with Service Changed, kept pending in NVS until hid_mode_told() runs on reconnect.
  int last = ble && p.isKey("blemap") ? p.getUChar("blemap") : -1;  // isKey: no NVS error log
  p.end();
  bootState = ptr_mode_boot_state(ble, true, abs, storedChanged, last);
}

bool hid_ble() { return bootState.ble; }
bool hid_mode_changed() { return bootState.changed; }

void hid_mode_told() {
  bootState.changed = false;
  if (!bootState.clear_changed && !bootState.save_blemap) return;
  Preferences p;
  if (!p.begin("hid", false)) return;
  if (bootState.clear_changed && p.putBool("changed", false) == 1) bootState.clear_changed = false;
  if (bootState.save_blemap && p.putUChar("blemap", (uint8_t)bootState.blemap) == 1) bootState.save_blemap = false;
  p.end();
}

bool hid_abs_save(bool on) {
  Preferences p;
  if (!p.begin("hid", false)) return false;
  bool ok = p.putBool("abs", on) == 1;
  p.end();
  return ok;
}

bool hid_mode_save(bool ble) {
  Preferences p;
  if (!p.begin("hid", false)) return false;
  bool ok = p.putBool("ble", ble) == 1;
  if (ok && ble != bootState.ble) {
    // Do not let a reconnect during the 500 ms restart delay clear the pending switch flag.
    bootState.changed = false;
    bootState.clear_changed = false;
    p.putBool("changed", true);
  }
  p.end();
  return ok;
}
#endif
