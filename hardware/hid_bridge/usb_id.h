#pragma once
// The board's USB and Bluetooth identity: VID 0x303A (Espressif) / PID 0x841F, granted to "Manina AI - Manina AI
// board" (espressif/usb-pids#493, 2026-11-25). Before it the firmware ran as 0x1001, the PID of the ESP32-S3 ROM's
// install mode, so the website installer could not tell a running board from one in install mode.
// Applied to USB in usb_id.cpp, to the BLE HID's PnP ID in ble_hid.cpp.
#define MANINA_USB_VID 0x303A
#define MANINA_USB_PID 0x841F
#define MANINA_USB_PRODUCT "Manina AI board"
#define MANINA_USB_MANUFACTURER "Manina AI"
