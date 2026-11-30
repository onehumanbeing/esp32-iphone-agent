#ifdef HID_DUAL
#include "hid_mode.h"
#include <Preferences.h>
#include "src/hid/ptr_mode.h"

static bool bleMode, changed;

void hid_mode_load() {
  Preferences p;
  p.begin("hid", false);
  bleMode = p.getBool("ble", false);  // a board that never chose: USB, as the standard firmware
  changed = p.getBool("changed", false);
  if (changed) p.putBool("changed", false);
  // The pointer the mouse was built with (hid_dual.cpp, before setup): kept, so a board that ran BLE mode on older
  // firmware stays relative, and marked as this firmware's ("gen") so a later `hidmode ble` still starts absolute.
  bool abs = hid_abs_boot();
  if (!p.isKey("abs")) p.putBool("abs", abs);
  if (!p.isKey("gen")) p.putUChar("gen", 2);
  // BLE mode: the report map the phone last read. Another one (`ptrmode` switched it, here or in USB mode) is
  // announced with Service Changed, as a `hidmode` switch is, so the phone reads it again.
  if (bleMode) {
    int last = p.isKey("blemap") ? p.getUChar("blemap") : -1;  // isKey: no NVS error log
    if (ptr_mode_map_changed(last, abs)) changed = true;
    if (last != (abs ? 1 : 0)) p.putUChar("blemap", abs ? 1 : 0);
  }
  p.end();
}

bool hid_ble() { return bleMode; }
bool hid_mode_changed() { return changed; }
void hid_mode_told() { changed = false; }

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
  if (ok && ble != bleMode) p.putBool("changed", true);
  p.end();
  return ok;
}
#endif
