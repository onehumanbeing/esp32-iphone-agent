#pragma once
// The pointer a USB+BLE board boots with, and whether its Bluetooth report map changed (hid_dual.cpp,
// hid_mode.cpp). Pure, for the host tests (hardware/tests/test_ptr_mode.cpp).
#include <stdbool.h>

// saved: the "abs" key is in NVS (abs: its value). Otherwise relative: the absolute mouse is easier for apps to
// tell from a hand, so it is the user's choice (Settings > Board > Pointer), never the default (2026-11-30).
// USB: the saved choice, relative when none. BLE: always relative, whatever was saved. Over BLE an iPhone (13 Pro,
// iOS 27) moves the absolute pointer but takes none of its presses: no tap, no home swipe (2026-11-30; only an iPad
// had been tried), so `ptrmode` is a USB setting until that works.
static inline bool ptr_mode_abs_at_boot(bool saved, bool abs, bool ble) {
  return !ble && saved && abs;
}

// BLE mode: the report map the phone last read ("blemap", -1 none) is not this boot's: send Service Changed.
// None yet is the first BLE boot on this firmware: the map is the one the phone paired with, or a `hidmode` switch
// already asks for the indication.
static inline bool ptr_mode_map_changed(int last, bool abs) {
  return last >= 0 && last != (abs ? 1 : 0);
}
