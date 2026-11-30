#pragma once
#include <stdint.h>

// flash.sh --android: the one BLE HID build with the absolute pointer (flash.sh refuses --abs on every other BLE
// target). It takes updates over Wi-Fi from the Android app, on its own release channel (marker ESPA:android).
#if defined(HID_TRANSPORT_BLE) && !defined(HID_DUAL) && defined(ABS_POINTER) && ABS_POINTER
#define ANDROID_BOARD 1
#endif

void board_begin();
uint8_t board_battery_percent();
const char *board_status_fields();
bool board_supports_usb_release();
extern const char firmware_target[16];
