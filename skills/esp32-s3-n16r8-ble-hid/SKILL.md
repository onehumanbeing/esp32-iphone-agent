---
name: esp32-s3-n16r8-ble-hid
description: Build and flash ESP32-S3-N16R8 with Android BLE HID firmware for this repo, including N16R8 partitions, PSRAM, required defines, and manifest-safe workflow. Use when working on ESP32-S3-N16R8 firmware or Android BLE HID bridge.
license: MIT-0
metadata:
  openclaw:
    requires:
      bins: [arduino-cli]
---

# ESP32-S3-N16R8 BLE HID firmware

Use when building/flashing the Android BLE HID firmware for ESP32-S3-N16R8 in this repository.

## Verified facts

- Board: ESP32-S3 with 16 MB flash and 8 MB PSRAM.
- Bridge: Android BLE HID firmware under `android/firmware/hid_bridge`.
- ESP32 acts as BLE HID keyboard/mouse to Android.
- Preserve existing firmware edits. Do not reset or revert working tree changes.
- ADB and BLE HID can both be connected; use one active input controller at a time.

## Build FQBN and defines

```bash
FQBN='esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=fatflash'
DEFS='-DHID_TRANSPORT_BLE=1 -DABS_POINTER=1'
```

## Helper scripts

- `android/firmware/build-n16r8.sh`
- `hardware/flash-n16r8.sh`

These are already present in the working tree. Run them instead of inventing new Arduino CLI flags.

## Workflow

1. Check `git status --short`; keep existing local modifications.
2. Build from `android/firmware` with the N16R8 script.
3. Flash the board with the N16R8 flash script.
4. Pair/reconnect BLE HID on the phone if needed.
5. Verify with a harmless action, e.g. a visible cursor or a key such as HOME, not a public post.

## Safety

- Do not flash during active automation.
- Do not assume Android BLE HID can input Chinese reliably; ADB Keyboard is the verified Chinese path.
- Coordinate with `scripts/phone-control/device-lock.sh` before any input action.
