#pragma once
// USB HID Unicode page (0x10): one 16-bit array field, a UTF-16 code unit per report, for `utype`
// (src/hid/unicode.h). iOS types the character the value names and ignores the keyboard layout and the IME.
// 0 is "nothing pressed"; iOS types when the value changes, so two equal units in a row need a 0 between them,
// and a 0 ends the text (hid_bridge.ino, unicodeText). Its own top-level collection under Generic Desktop /
// Keyboard, added after the other devices (hid_dual.cpp) so their descriptors and report IDs stay as they were.
// Tested on an iPhone Air, iOS 27.2.1, USB input mode (2026-12-09, #279); the Bluetooth report map has no such
// report yet (#277).
#include "USBHID.h"

class UnicodeHid : public USBHIDDevice {
public:
  UnicodeHid() { hid.addDevice(this, sizeof DESCRIPTOR); }
  void begin() { hid.begin(); }

  bool send(uint16_t unit) {
    uint8_t r[2] = {(uint8_t)unit, (uint8_t)(unit >> 8)};
    return hid.SendReport(REPORT_ID, r, sizeof r);
  }

  uint16_t _onGetDescriptor(uint8_t *buffer) override {
    memcpy(buffer, DESCRIPTOR, sizeof DESCRIPTOR);
    return sizeof DESCRIPTOR;
  }

private:
  static const uint8_t REPORT_ID = 11;  // 10 is the absolute mouse (abs_mouse.h)
  static constexpr uint8_t DESCRIPTOR[] = {
    0x05, 0x01, 0x09, 0x06, 0xA1, 0x01,  // Generic Desktop, Keyboard, Application
    0x85, REPORT_ID,
    0x05, 0x10,                          // Usage Page (Unicode)
    0x15, 0x00,                          // Logical Minimum (0)
    0x27, 0xFF, 0xFF, 0x00, 0x00,        // Logical Maximum (65535): in 4 bytes, or it reads as -1
    0x19, 0x00,                          // Usage Minimum (0)
    0x2A, 0xFF, 0xFF,                    // Usage Maximum (0xFFFF)
    0x75, 0x10, 0x95, 0x01,              // 16 bits x 1
    0x81, 0x00,                          // Input (Data, Array, Absolute)
    0xC0,                                // End Collection
  };

  USBHID hid;
};
