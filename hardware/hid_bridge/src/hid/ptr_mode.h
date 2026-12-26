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

typedef struct {
  bool ble;
  bool abs;
  bool changed;
  bool clear_changed;
  bool save_blemap;
  int blemap;
} ptr_mode_boot_t;

// Compute boot mode and pending NVS updates. "changed" and "blemap" stay untouched in NVS until
// hid_mode_told() sends Service Changed on reconnect, so an extra reboot before reconnect keeps the refresh.
static inline ptr_mode_boot_t ptr_mode_boot_state(
    bool ble, bool abs_saved, bool abs_val, bool stored_changed, int last_blemap) {
  bool abs = ptr_mode_abs_at_boot(abs_saved, abs_val, ble);
  bool map_changed = ble && ptr_mode_map_changed(last_blemap, abs);
  ptr_mode_boot_t s = {
    ble,
    abs,
    stored_changed || map_changed,
    stored_changed,
    map_changed,
    ptr_mode_map_revision(abs),
  };
  return s;
}
