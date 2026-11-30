// The USB device descriptor's VID/PID and names (usb_id.h).
//
// With CDCOnBoot=cdc the core's app_main() calls USB.begin() before setup(), so USB.PID()/productName() in setup()
// come too late (TinyUSB has started; the host kept seeing ESP32S3_DEV, 303A:1001). Build flags (-DUSB_PID) do not
// work either: the variant's pins_arduino.h #defines USB_PID itself, and arduino-cli reuses a cached core.a whose
// cache key leaves out compiler.*.extra_flags, so the core's USB.cpp is not rebuilt with them.
// So flash.sh links with -Wl,--wrap=tinyusb_init: the core's one call that hands the descriptor config to TinyUSB
// comes here first. Nothing else changes: same moment, same interfaces in the same order (CDC, then the HID
// devices built as globals, hid_dual.cpp), same serial number (the MAC). A build without the flag fails to link
// (no __real_tinyusb_init) instead of shipping the old identity.
#include "usb_id.h"
#include "esp32-hal-tinyusb.h"

extern "C" esp_err_t __real_tinyusb_init(tinyusb_device_config_t *config);

extern "C" esp_err_t __wrap_tinyusb_init(tinyusb_device_config_t *config) {
  config->vid = MANINA_USB_VID;
  config->pid = MANINA_USB_PID;
  config->product_name = MANINA_USB_PRODUCT;
  config->manufacturer_name = MANINA_USB_MANUFACTURER;
  return __real_tinyusb_init(config);
}
