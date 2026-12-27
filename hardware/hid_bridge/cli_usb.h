// CLI link over the board's USB serial (the web Playground's WebSerial path; docs/cli-protocol.md, "USB link"):
// the same frames as cli_in / cli_out and the Wi-Fi link, each as [0xA5 0x5A][u16 LE length][frame]. The magic
// never starts a text line, so the `<id> <command>` lines for debugging over USB serial keep working beside it.
#pragma once
#include <Arduino.h>

const int CLI_USB_SLOT = 3;       // after ble_link's two peer slots and the Wi-Fi link
const size_t CLI_USB_MTU = 1460;  // largest frame we send (the "MTU" cli_link.cpp plans chunks with), as Wi-Fi

bool cli_usb_begin();                                // the reader task (it owns USB serial input)
bool cli_usb_up();                                   // a computer sent a frame and keeps the port open
bool cli_usb_active();                               // frames are flowing: plain serial text must not go out
bool cli_usb_send(const uint8_t *p, size_t n);       // one record, whole
void cli_usb_drop();                                 // ends the session (the computer pairs or says hello again)
uint32_t cli_usb_kbps();                             // bytes out, last second
bool cli_usb_line(String &line, bool *overflow = nullptr);  // a text line typed on USB serial, if one came
void cli_usb_print(const String &text);              // a text line out, never inside a record (muted while active)
