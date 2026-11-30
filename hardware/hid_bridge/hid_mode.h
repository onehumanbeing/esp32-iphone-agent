#pragma once
// Which link carries the phone's mouse and keyboard.
//   flash.sh             both compiled in (HID_DUAL; also --dual-hid); the mode is read from NVS at boot and
//                        changed with `hidmode usb|ble`, which saves it and restarts the board (docs/hid-mode-switch.md)
//   flash.sh --usb-only  USB HID, always (also --abs)
//   flash.sh --ble-hid   BLE HID, always (also --note4, --stopwatch)
#ifdef HID_DUAL
#ifndef HID_TRANSPORT_BLE
#error "HID_DUAL needs HID_TRANSPORT_BLE (flash.sh sets both)"
#endif
void hid_mode_load();         // once, before USB.begin() and ble_begin()
bool hid_ble();               // this boot's mode; fixed until the next restart
bool hid_mode_changed();      // this boot is the first one after `hidmode` switched it, until the phone was told
void hid_mode_told();         // the Service Changed indication went out: later reconnects in this boot skip it
bool hid_mode_save(bool ble);  // takes effect at the next boot
// The pointer, USB and Bluetooth alike: absolute (screen fractions, flash.sh --abs before) or relative (calibrated; the default), read at boot by
// hid_dual.cpp (before NVS is otherwise open), so it takes effect at the next boot too.
bool hid_abs_save(bool on);
bool hid_abs_boot();  // the pointer this boot's mice were built with (hid_dual.cpp), in either mode
#elif defined(HID_TRANSPORT_BLE)
inline bool hid_ble() { return true; }
#else
inline bool hid_ble() { return false; }
#endif
