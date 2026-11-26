# One image, USB HID or BLE HID

`hardware/flash.sh` builds one image for the standard 8 MB board that carries both the USB HID and the BLE HID
input (`--dual-hid` still works and builds the same; `--usb-only` is the USB HID image from before, a fallback). The mode is chosen in the app and kept on the board, so images differ only by hardware (flash,
PSRAM, partitions, board peripherals), not by how the mouse reaches the phone.

```bash
hardware/flash.sh                          # flashed over USB; a board that never chose starts in USB mode, absolute pointer
uv run hardware/tools/hidmode.py [usb|ble] # show or switch over USB serial (board on the Mac), works in both modes
harness/hid.sh "hidmode ble"               # the same through the Debug app over BLE
```

In the app: **Settings › Board › Input** (shown for a board that reports `hidm`), and **Pointer** (both modes):
absolute (the default: taps land where they are aimed, no calibration; the mouse of the former `flash.sh --abs`)
or relative (calibrated, as before). Switching restarts the board;
Screen Mirroring has to be started again. The switch is locked while a task or a recording runs. For Bluetooth, pair the board once in Settings › Accessibility › Touch ›
AssistiveTouch › Devices › Bluetooth Devices; for USB, plug it into the phone's USB-C port.

## How it works

- `hidmode` answers `ok usb` or `ok ble`. `hidmode usb|ble` saves the mode in NVS, answers `ok <mode>, restarting`
  and restarts the board half a second later. A board that never chose runs USB. The CLI cannot send it.
- The mode is read once at boot and stays fixed until the next restart. The status carries `hidm` (`usb`/`ble`),
  also in the compact status sent on a small MTU (a `status` read returns that same object); `hid` appears only in
  BLE mode, which is how the app tells a wireless board.
- **USB mode**: the BLE side is the standard firmware's (no HID service, no HID in the advertisement: a phone that
  pairs a Bluetooth keyboard hides its own).
- **BLE mode**: the HID service, advertisement and single-phone binding of `--ble-hid`. The USB HID interfaces
  stay in the USB descriptor but nothing is sent on them: with `CDCOnBoot=cdc` the core runs `USB.begin()` in
  `app_main()` before `setup()`, and TinyUSB refuses an interface added later, so which interfaces exist cannot
  depend on a mode read from NVS (created in `setup()`, they never reached the phone).
- **Pointer** (both modes, one setting): `ptrmode` answers `ok rel` or `ok abs`; `ptrmode abs|rel` saves it in NVS
  and restarts the board like `hidmode` (the same mode answers at once). A board that never chose (no `abs` key in
  NVS) runs the absolute mouse, except one that ran BLE mode on firmware from before (BLE saved, no `gen` key): its
  phone paired with the relative report map, so it keeps the relative mouse until `ptrmode abs`. The choice is then
  saved (`abs`, `gen`). Only one of the two mice is in the USB descriptor: with
  both, iOS took no click from the relative one (iPhone 15, 2026-11-23: it moved, calibration failed on its
  clicks). The descriptor is fixed before `setup()`, so a static constructor picks the mouse from NVS, read with
  the IDF calls before Arduino opens NVS (`hid_dual.cpp`); either way it is the standard build's descriptor or the
  `--abs` build's. In BLE mode the report map's mouse (report ID 1) is the same kind: the relative one, or the USB
  absolute mouse's report (3 buttons, X and Y 0-32767, wheel), with `move`, `home` and `flick` emulated on it as on
  USB, and a press timed out after 5 s released where the pointer is. The status carries `ptr` (both modes, also in
  the compact status) and `abs: 1` with the absolute mouse, which is what the app's absolute pointer already reads.
  iOS keeps the report map it read when it paired: the first BLE boot with another map than the last one
  (`blemap`) sends Service Changed, as after a `hidmode` switch; if the pointer still does not follow, forget the
  board in Settings › Bluetooth and pair it again.
- The HID service is registered after the app's services, so the app's handles are the same in both modes. On the
  first boot after a switch the board sends a Service Changed indication to every phone that connects.
- Over BLE, Home is the swipe from the home bar (iOS ignores AC Home there), and homing pushes up fewer reports so
  iPadOS does not open Notification Center (the app tunes the count per iPad: `Pointer.homeUp`, `HomeTuning`).
- **Updates**: the image is marked `ESPA:usb-8m`, the standard board's release channel, so the USB-only boards
  already out there take it as their next update and come up in USB mode with the absolute pointer (no `hid` or
  `abs` key in NVS). In both modes its
  OTA listener starts only on `ota on` (as the StopWatch's: BLE mode has less internal RAM to spare), and the
  status carries `"ota":1`, which tells the app to send it first (`BoardStatus.otaOnRequest`). The first USB+BLE
  images (marked `ESPA:dual-8m`, no `ota` in their status) ran no listener: flash those once over the wire.
- The name from `flash.sh --name` is kept in NVS (`board`/`name`), so the release image (built without one) keeps
  showing it after an update, as does any image the board rolls back to. Flashing over the wire without `--name`
  goes back to the default name.
- The OTA server takes any `usb-8m` image, the `--usb-only` one too: pushed to a board in BLE mode, that one comes
  up with no Bluetooth mouse. The release channel ships only the default image.

## Checked on

iPhone 15 and iPad Air M3, a XIAO ESP32-S3 and a two-port ESP32-S3 board (2026-11-19/20): switching both ways
from the app link and over serial, the Bluetooth pointer reconnecting after a switch without pairing again, the
app reconnecting without unpairing, calibration and runs in both modes, the USB state following the cable.

The pointer setting (2026-11-23, iPhone 15 over USB): the relative mouse calibrated as before, and a Notes task
ran with the absolute mouse with no calibration.

The Bluetooth absolute mouse (2026-11-26, iPad Air M3, an experiment image with the same report map, paired anew):
the pointer at four spots and the same spot every time, click, drag, Home swipe, long press, after a power cycle
with no new pairing, and an app task with no calibration. A raw drag released right after the glide scrolled on a
little (inertia); the app's drags rest with small still moves before the lift (Pointer.restStill). Not yet: an
iPhone over Bluetooth with it, and whether Service Changed alone is enough after a `ptrmode` switch.

Not covered yet: Note 4 (its own image). OTA for this image (2026-11-23) is built and unit-tested, not yet
checked on a board: `harness/fw.sh` and `harness/fw.sh --crash-test` in both modes.
