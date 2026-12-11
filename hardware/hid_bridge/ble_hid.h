#pragma once
#ifdef HID_TRANSPORT_BLE
#include <Arduino.h>
class NimBLEServer;

// The Bluetooth mouse is the absolute one (USB --abs's report, ID 1) instead of the relative one; before
// ble_hid_begin (the report map is fixed then). Off for the BLE-only images; the USB+BLE image follows `ptrmode`.
void ble_hid_use_absolute(bool on);
bool ble_hid_absolute();
void ble_hid_begin(NimBLEServer *server);
void ble_hid_disconnected(uint16_t handle);
void ble_hid_release_target(uint16_t handle);  // mouse unsubscribe; keep the connection's report 11 subscription
bool ble_hid_ready();
void ble_hid_poll(bool timedHold);
uint32_t ble_hid_session();
// The HID service's start handle (0 before the server starts), for hiding it from computers (ble_link.cpp).
uint16_t ble_hid_service_handle();
bool ble_hid_allows(int handle);
void ble_hid_claim(uint16_t handle, bool subscribed);
bool ble_hid_command_begin(uint32_t session);
bool ble_hid_command_ok();
void ble_hid_command_failed(uint32_t session);  // arrange release only for this command's original session
bool ble_hid_unicode_ready();
bool ble_hid_unicode_send(uint16_t unit);
// For the `diag` lines: reports sent, failed and sent only after waiting for host buffers, since boot; the longest a
// sent report waited (ms) since the last call.
void ble_hid_diag(uint32_t *sent, uint32_t *failed, uint32_t *waited, uint32_t *max_ms);

// Match the USB HID interface used by the command handler.
class BleHidMouse {
public:
  void begin() {}
  void move(int8_t x, int8_t y, int8_t wheel = 0, int8_t pan = 0);
  void press(uint8_t buttons);
  void release(uint8_t buttons);
  // The absolute mouse's own calls (ble_hid_use_absolute), for `abs`
  void moveTo(long x, long y);
  void glideTo(long x, long y, int step, int ms);
  bool held() const;
};

class BleHidKeyboard : public Print {
public:
  void begin() {}
  void press(uint8_t key);
  void releaseAll();
  size_t write(uint8_t value) override;
};

class BleHidConsumer {
public:
  void begin() {}
  void press(uint16_t usage);
  void release();
};
#endif
