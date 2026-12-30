#pragma once
#include "USBHID.h"
#include "src/hid/unicode.h"

class UnicodeHid : public USBHIDDevice {
public:
  UnicodeHid() { hid.addDevice(this, sizeof descriptor); }  // before CDCOnBoot starts USB
  void begin() { hid.begin(); }
  bool send(uint16_t unit) {
    uint8_t report[] = {static_cast<uint8_t>(unit), static_cast<uint8_t>(unit >> 8)};
    return hid.SendReport(UNICODE_REPORT_ID, report, sizeof report, 20);
  }
  uint16_t _onGetDescriptor(uint8_t *buffer) override {
    memcpy(buffer, descriptor, sizeof descriptor);
    return sizeof descriptor;
  }
private:
  USBHID hid;
  static constexpr uint8_t descriptor[] = { HID_UNICODE_DESCRIPTOR(UNICODE_REPORT_ID) };
};
