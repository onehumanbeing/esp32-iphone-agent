#pragma once
#ifdef HID_TRANSPORT_BLE
#include <Arduino.h>
class NimBLEServer;

void ble_hid_begin(NimBLEServer *server);
void ble_hid_disconnected(uint16_t handle);
bool ble_hid_ready();
void ble_hid_poll(bool timedHold);
uint32_t ble_hid_session();
bool ble_hid_allows(int handle);
void ble_hid_claim(uint16_t handle, bool subscribed);
bool ble_hid_command_begin(uint32_t session);
bool ble_hid_command_ok();
// For the `diag` lines: reports sent, failed and sent only after waiting for host buffers, since boot; the longest a
// sent report waited (ms) since the last call.
void ble_hid_diag(uint32_t *sent, uint32_t *failed, uint32_t *waited, uint32_t *max_ms);

// Match the USB HID interface used by the command handler.
#if ABS_POINTER
// Android build (flash.sh --android): a pen (`abs`, absolute: Linux 4.x+ marks it a direct device, so Android taps
// at X/Y with no cursor or calibration) plus a relative mouse (`move`, `home`: for old kernels, where the pen is a
// touchpad). Same calls as AbsMouse.
class BleHidMouse {
public:
  void begin() {}
  void moveTo(long x, long y);
  void glideTo(long x, long y, int step, int ms);
  void move(int dx, int dy, int8_t wheel = 0, int8_t pan = 0);  // relative moves emulated; no wheel on a pen
  void press(uint8_t buttons);
  void release(uint8_t buttons);
  bool held() const;
};
#else
class BleHidMouse {
public:
  void begin() {}
  void move(int8_t x, int8_t y, int8_t wheel = 0, int8_t pan = 0);
  void press(uint8_t buttons);
  void release(uint8_t buttons);
};
#endif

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
