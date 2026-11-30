#pragma once
// The pointer a USB+BLE board boots with, and whether its Bluetooth report map changed (hid_dual.cpp,
// hid_mode.cpp). Pure, for the host tests (hardware/tests/test_ptr_mode.cpp).
#include <stdbool.h>

// saved: the "abs" key is in NVS (abs: its value). Otherwise absolute, except a board that ran BLE mode on firmware
// from before ("ble" saved, no "gen" key): its phone paired with the relative report map.
// A board that never chose gets the absolute pointer, in either mode, BLE boards from before included (Henry
// 2026-11-30: absolute by default for everyone; a 13 Pro switched rel -> abs over BLE without pairing again).
static inline bool ptr_mode_abs_at_boot(bool saved, bool abs) {
  return saved ? abs : true;
}

// BLE mode: the report map the phone last read ("blemap", -1 none) is not this boot's: send Service Changed.
// None yet is the first BLE boot on this firmware: the map is the one the phone paired with, or a `hidmode` switch
// already asks for the indication.
static inline bool ptr_mode_map_changed(int last, bool abs) {
  return last >= 0 && last != (abs ? 1 : 0);
}
