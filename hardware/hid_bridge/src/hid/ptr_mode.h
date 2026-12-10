#pragma once
// The pointer a USB+BLE board boots with, and whether its Bluetooth report map changed (hid_dual.cpp,
// hid_mode.cpp). Pure, for the host tests (hardware/tests/test_ptr_mode.cpp).
#include <stdbool.h>

// saved: the "abs" key is in NVS (abs: its value). Otherwise relative: the absolute mouse is the user's choice
// (Settings > Board > Pointer), never the default (2026-11-30).
// USB: the saved choice, relative when none. BLE: always relative, whatever was saved. Over BLE an iPhone (13 Pro,
// iOS 27) moves the absolute pointer but takes none of its presses: no tap, no home swipe (2026-11-30; only an iPad
// had been tried), so `ptrmode` is a USB setting until that works.
static inline bool ptr_mode_abs_at_boot(bool saved, bool abs, bool ble) {
  return !ble && saved && abs;
}

// Revisions 0/1 predate Unicode; 2/3 append report 11 (relative/absolute).
static inline int ptr_mode_map_revision(bool abs) { return abs ? 3 : 2; }

// Refresh on any mismatch, including -1: a missing key may be an old bond, not just a first boot.
// On a truly new board this harmlessly also requests Service Changed.
static inline bool ptr_mode_map_changed(int last, bool abs) {
  return last != ptr_mode_map_revision(abs);
}
