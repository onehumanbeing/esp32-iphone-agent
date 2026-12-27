# Bluetooth mouse and keyboard

[简体中文](bluetooth-hid.zh-CN.md)

All builds receive app commands over Bluetooth. The standard firmware sends mouse and keyboard input to the iPhone over USB. A BLE HID build sends mouse, keyboard and consumer-control reports over Bluetooth to the same iPhone that sent the command. The command connection and the input connection have separate readiness checks.

## What each part does

| Part | Responsibility |
| --- | --- |
| Shared BLE HID firmware | Pairs and authorizes the iPhone, sends HID reports and checks their destination and connection session. A dropped connection invalidates queued commands; a new session starts with no keys or buttons held. Select it with `HID_TRANSPORT_BLE` on a supported board. |
| App | Reads `hid` for Bluetooth input readiness, guides pairing and handles pauses, recovery and recalibration when input disconnects. The `board` field identifies the hardware. |
| Note 4 adapter | Sets up power, peripheral pins, the battery ADC and discharge curve, and the 16 MB flash layout. See the [Note 4 board guide](note4-bluetooth.md). |
| Firmware updates | Each target has its own build output and image checks. The published USB update channel serves only standard USB images. A BLE HID target would need a compatible image to update over the air. |

Screen capture still uses AirPlay over Wi-Fi. The BLE HID build adds wireless input only. It does not add e-paper or voice features.

## Build the firmware

Run the matching command from the repository root. For the standard 8 MB board, the default image carries both USB and BLE HID and is switched in the app ([one image, USB HID or BLE HID](hid-mode-switch.md)); `--ble-hid` is deprecated. The BLE-only targets require `--build-only` and use relative mouse movement. The deprecated `--abs` option builds a USB-only image.

| Target | Command | Output |
| --- | --- | --- |
| Standard 8 MB, USB and BLE HID | `hardware/flash.sh --build-only` | `hardware/build/` |
| Standard 8 MB USB only | `hardware/flash.sh --usb-only --build-only` | `hardware/build/usb-only/` |
| Standard 8 MB BLE HID (deprecated) | `hardware/flash.sh --ble-hid --build-only` | `hardware/build/ble-hid/` |
| Note 4 BLE HID | `hardware/flash.sh --note4 --build-only` | `hardware/build/note4/` |
| Android (standard 8 MB) | `android/firmware/build.sh [port]` | `android/firmware/build/` |

The standard BLE build uses the reference ESP32-S3 configuration with 8 MB flash and OPI PSRAM. It lets you build BLE HID independently of Note 4. Before flashing, check that the chip, flash, PSRAM and partition layout match your board. Make a full flash backup, then follow the board's wired installation procedure. The web installer and in-app updater distribute only the standard board's firmware.

## Android target

`android/firmware/` holds its own copy of the firmware for an Android phone running the Manina Android app (`android/`). Instead of the plain
mouse it reports a pen digitizer (report 1) and a relative mouse (report 4), with the same keyboard and consumer
reports. It can be flashed directly, because the stock Android flow has no AirPlay step to protect.

- `abs X Y [STEP]` (0-32767 across the screen) moves the pen; `press`, `release` and `click` after it touch there.
  Linux 4.x and later marks a pen as a direct input device, so Android taps at that point with no cursor and no
  calibration. With a pressed pen, `abs` glides (a swipe).
- `move` and `home` drive the mouse; `press`, `release` and `click` after them click at the cursor. This is for old
  kernels (Android 6 on a Mi Note, kernel 3.10), which see the pen as a touchpad. There the mapping is linear
  (about 1.9 px per unit on a 1080x1920 Mi Note after `home`), so the app calibrates it once.
- Back is `key esc`, Home is `key alt+esc` (Generic.kcm falls back to HOME). Never Meta: newer Android versions and
  vendor skins give it system actions of their own (assistant, all apps, shortcut help). `homescreen` is refused
  over Bluetooth HID.
- The multitouch touch-screen descriptor is not used: kernels without `hid-multitouch` bind no driver to it at all,
  keyboard included. The mouse report is created second because Android 6 subscribed only the first three input
  reports.

## Pair and verify

1. Power on the board with the matching BLE firmware. Within the three-minute pairing window, select the board in the app and confirm the iOS pairing request. Its name begins with `ESP32 Agent` by default, or the name you passed to `--name`. The name starting with `CLI` is for the computer.
2. On the iPhone, open **Settings → Accessibility → Touch → AssistiveTouch** and turn it on. Under **Devices → Bluetooth Devices**, pair the same board. No button needs mapping: iOS ignores a Home key over Bluetooth, so the app goes Home by swiping up from the home bar.
3. In the app's diagnostics, check both the command connection and `hid: ok` before starting a task. The latter means the Bluetooth input link is ready.
4. Calibrate the pointer and verify that it moves, clicks and types on the iPhone. If an older experimental firmware left a stale pairing, forget the old device in iOS Settings and pair again.
5. Use [Quick start](../README.md#quick-start) to set up Wi-Fi and AirPlay and check that screen capture works.

Builds, unit tests and protocol simulations exercise the code paths. On each target, also test first pairing, two hosts competing for input, reconnection and input on the phone itself.
