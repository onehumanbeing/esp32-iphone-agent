#pragma once
// --dual-hid: the mouse, keyboard and consumer control the command handler calls, sent to USB or BLE by this
// boot's mode (hid_mode.h). The USB HID interfaces exist in both modes (the descriptor is fixed before setup(),
// see hid_dual.cpp); in BLE mode nothing is sent on them.
#ifdef HID_DUAL
#include <Arduino.h>
#include "ble_hid.h"

void hid_dual_begin();  // after hid_mode_load(), before USB.begin()
// The pointer is the absolute mouse instead of the relative one (`ptrmode`, status "abs":1), in both modes: the USB
// descriptor has one of the two (hid_dual.cpp), the Bluetooth report map the same kind. Chosen at boot.
bool hid_abs();
// Keeps the pointer for the next boot (both modes). false when NVS fails.
bool hid_set_abs(bool on);
// The USB Unicode report (unicode_hid.h, `utype`, status "uni":1): USB mode only, Bluetooth has none yet.
bool hid_unicode();
bool hid_unicode_send(uint16_t unit);  // false when the report did not go out

class DualMouse {
public:
  void begin() {}
  void move(int8_t x, int8_t y, int8_t wheel = 0, int8_t pan = 0);
  void press(uint8_t buttons);
  void release(uint8_t buttons);
  // The absolute mouse's own calls (abs_mouse.h), for `abs` while hid_abs()
  void moveTo(long x, long y);
  void glideTo(long x, long y, int step, int ms);
  bool held() const;
};

class DualKeyboard {
public:
  void begin() {}
  size_t press(uint8_t key);
  void releaseAll();
  size_t write(uint8_t value);
};

class DualConsumer {
public:
  void begin() {}
  void press(uint16_t usage);
  void release();
};
#endif
