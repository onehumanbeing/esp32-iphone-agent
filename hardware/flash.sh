#!/usr/bin/env bash
# Build and flash the board (needs arduino-cli and the esp32 core 3.3.x).
# Usage: hardware/flash.sh [port] [--debug] [--sta] [--build-only] [--flash-16m]
#   --debug       log commands and the AirPlay handshake on USB serial
#   --sta         test build: join the Wi-Fi in hid_bridge/secrets.h instead of opening a hotspot
#   --build-only  compile only (prints flash/RAM usage)
#   --flash-16m   build for 16 MB flash / OPI PSRAM boards (e.g. generic ESP32-S3-WROOM N16R8) using the
#                 app3M_fat9M_16MB partition scheme (default remains 8 MB / default_8MB)
#   --name NAME   the board's name in Screen Mirroring and Bluetooth (one word; default ESP32 Agent). The board keeps
#                 it in NVS, so a later image built without a name (an OTA update, a rollback) shows it too;
#                 flashing over the wire without --name goes back to the default
#   --no-audio    mirroring only: do not advertise AirPlay audio (keeps audio on the iPhone speaker)
#   --ap-tune     A/B build: hotspot on a 20 MHz channel with 300 TU beacons (more airtime for BLE)
#   --crash-test  an image that aborts at boot (9.9.9), to check the rollback after an OTA update: build only, and
#                 only for builds that take OTA updates (the default, --usb-only, --stopwatch); harness/fw.sh --crash-test
# Targets. The default is the standard 8 MB board with USB and BLE HID in one image, chosen in the app
# (Settings > Board > Input) or with `hidmode usb|ble` (docs/hid-mode-switch.md); it takes OTA updates in both modes.
#   --usb-only    the standard board with USB HID only (the default before 2026-11): a fallback
#   --note4       build BLE HID for the Note 4 (build only)
#   --stopwatch   build BLE HID for the M5Stack StopWatch, with its screen and buttons (build only, experimental).
#                 Needs M5Unified and M5GFX 0.2.x: arduino-cli lib install --no-deps "M5Unified@0.2.29" "M5GFX@0.2.36"
#                 (without --no-deps it pulls M5GFX 0.3.0, which changed the display rotation).
#   --dual-hid    the default; kept so older commands still work
# Deprecated (still built, with a warning):
#   --ble-hid     BLE HID only for the standard board (build only): the default image switched to Bluetooth does this
#   --abs         USB absolute mouse instead of the relative one, a --usb-only build (needs AssistiveTouch; the app
#                 skips calibration). The default image has it as a setting: Settings > Board > Pointer, `ptrmode abs`.
# BLE host: h2zero NimBLE-Arduino (arduino-cli lib install "NimBLE-Arduino"); its buffer sizes live in
# hid_bridge/nimble_cfg.h, force-included into every C/C++ file below.
# A running bridge is a TinyUSB device, so it is first kicked into the ROM
# bootloader with a 1200-baud touch; a blank board is flashed directly.
set -euo pipefail
cd "$(dirname "$0")"
FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=8M,PSRAM=opi,PartitionScheme=default_8MB"
ports() { for p in /dev/cu.usbmodem* /dev/ttyACM*; do [[ -e $p ]] && echo "$p"; done; return 0; }
PORT="" DEFS="" NAMED=0 BUILD_ONLY=0 FLASH_16M=0 OUTPUT=build NOTE4=0 STOPWATCH=0 BLE_HID=0 DUAL=0 USB_ONLY=0 ABS=0 CRASH=0 NAME_NEXT=0
DEPRECATED=""
for a in "$@"; do
  if (( NAME_NEXT )); then
    [[ $a =~ ^[A-Za-z0-9]+$ ]] || { echo "--name takes one word of letters and digits"; exit 1; }
    DEFS+=" -DBOARD_NAME=$a"; NAME_NEXT=0 NAMED=1; continue
  fi
  case $a in
    --note4) NOTE4=1; BLE_HID=1 ;;
    --stopwatch) STOPWATCH=1; BLE_HID=1 ;;
    --ble-hid) BLE_HID=1; DEPRECATED+=" --ble-hid" ;;
    --dual-hid) DUAL=1 ;;
    --usb-only) USB_ONLY=1 ;;
    --name) NAME_NEXT=1 ;;
    --debug) DEFS+=" -DDEBUG_SERIAL=1" ;;
    --sta) [[ -f hid_bridge/secrets.h ]] || { echo "--sta needs hid_bridge/secrets.h (see secrets.example.h)"; exit 1; }
           DEFS+=" -DSTA_FROM_SECRETS=1" ;;
    --build-only) BUILD_ONLY=1 ;;
    --flash-16m) FLASH_16M=1 ;;
    --ap-tune) DEFS+=" -DAP_TUNE=1" ;;
    --abs) ABS=1; USB_ONLY=1; DEPRECATED+=" --abs" ;;
    --no-audio) DEFS+=" -DNO_AIRPLAY_AUDIO=1" ;;
    --crash-test) CRASH=1; DEFS+=" -DOTA_CRASH_TEST=1" ;;  # build only, then push it with ota_push.py
    --small-gop) DEFS+=" -DGOP_CAP_KB=256" ;;  # test build: the GOP fills (freezes) within minutes
    --*) echo "Unknown build option: $a" >&2; exit 1 ;;
    *) PORT=$a ;;
  esac
done
if (( NOTE4 && STOPWATCH )); then
  echo "--note4 and --stopwatch are different boards; pick one." >&2
  exit 1
fi
if (( DUAL && (USB_ONLY || BLE_HID) )); then
  echo "--dual-hid is the default image (USB and BLE HID); it cannot be combined with --usb-only, --abs, --ble-hid, --note4 or --stopwatch." >&2
  exit 1
fi
if (( USB_ONLY && BLE_HID )); then
  if (( ABS )); then echo "--abs requires USB HID and cannot be combined with --ble-hid, --note4 or --stopwatch." >&2
  else echo "--usb-only cannot be combined with --ble-hid, --note4 or --stopwatch." >&2; fi
  exit 1
fi
# The crash-test image aborts at every boot: it only makes sense pushed over Wi-Fi to a board that rolls back
# (OTA). Flashed over the wire nothing rolls back, so it boot-loops until flashed again (hold BOOT if the
# 1200-baud reset misses its 3 s window). --ble-hid and --note4 run no OTA server.
if (( CRASH )); then
  if (( BLE_HID && !STOPWATCH )); then
    echo "--crash-test checks the rollback after an OTA update; --ble-hid and --note4 take no OTA updates." >&2
    exit 1
  fi
  if (( !BUILD_ONLY )); then
    echo "--crash-test needs --build-only: flashed over USB it boot-loops (no rollback). Push it with harness/fw.sh --crash-test or tools/ota_push.py." >&2
    exit 1
  fi
fi
if (( USB_ONLY )); then
  OUTPUT=build/usb-only
  if (( ABS )); then DEFS+=" -DABS_POINTER=1"; fi
elif (( !BLE_HID )); then
  DEFS+=" -DHID_DUAL=1 -DHID_TRANSPORT_BLE=1"  # the default: both inputs, the same release channel as before
fi
for d in $DEPRECATED; do
  case $d in
    --ble-hid) echo "warning: --ble-hid is deprecated: flash the default image and switch it to Bluetooth (Settings > Board > Input, or hidmode ble)." >&2 ;;
    --abs) echo "warning: --abs is deprecated and builds a --usb-only image; the default image has the absolute mouse as a setting (Settings > Board > Pointer, or ptrmode abs)." >&2 ;;
  esac
done
if (( NOTE4 )); then
  FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB"
  DEFS+=" -DZECTRIX_NOTE4=1"; OUTPUT=build/note4
elif (( STOPWATCH )); then
  FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB"
  DEFS+=" -DM5_STOPWATCH=1"; OUTPUT=build/stopwatch
elif (( BLE_HID )); then
  OUTPUT=build/ble-hid
fi
if (( FLASH_16M && !NOTE4 && !STOPWATCH )); then
  FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=16M,PSRAM=opi,PartitionScheme=app3M_fat9M_16MB"
  if [[ $OUTPUT == build ]]; then
    OUTPUT=build/flash-16m
  else
    OUTPUT="${OUTPUT}-16m"
  fi
fi
if (( BLE_HID )); then DEFS+=" -DHID_TRANSPORT_BLE=1"; fi
if (( BLE_HID && !BUILD_ONLY )); then
  echo "BLE HID targets require --build-only. Verify the backup and target partition before flashing." >&2
  exit 1
fi
# Flashed here without --name: the default name, and the one an earlier --name left in NVS is dropped. A build-only
# image (OTA updates, releases) keeps whatever name the board has.
if (( !NAMED && !BUILD_ONLY )); then DEFS+=" -DBOARD_NAME_RESET=1"; fi
[[ $PWD != *" "* ]] || { echo "the -include path below cannot contain spaces: $PWD"; exit 1; }
DEFS+=" -include $PWD/hid_bridge/nimble_cfg.h"
FLAGS=(--build-property "compiler.cpp.extra_flags=$DEFS" --build-property "compiler.c.extra_flags=$DEFS")
FLAGS+=(--build-property "compiler.c.elf.extra_flags=-Wl,--wrap=tinyusb_init")  # USB VID/PID and names: usb_id.cpp

arduino-cli compile -b "$FQBN" "${FLAGS[@]}" --output-dir "$OUTPUT" hid_bridge
(( BUILD_ONLY )) && exit 0
BEFORE=$(ports)
PORT=${PORT:-$(head -n 1 <<<"$BEFORE")}
[[ -n $PORT ]] || { echo "no board found (looked for /dev/cu.usbmodem* and /dev/ttyACM*)"; exit 1; }
stty -f "$PORT" 1200 2>/dev/null || stty -F "$PORT" 1200 2>/dev/null || true
# The ROM bootloader may come back under a new name. Follow the port that appeared after the
# reset rather than the first one listed, so other connected boards are never picked up.
new_ports() { comm -13 <(sort <<<"$BEFORE") <(ports | sort); }
for _ in $(seq 120); do sleep 0.5; [[ -n $(new_ports) ]] && break; done  # macOS took 40 s+ to list the ROM port (2026-11-26)
sleep 1  # let the ROM bootloader's serial come up
NEW=$(new_ports)
case $(grep -c . <<<"$NEW" || true) in
  0) [[ -e $PORT ]] || { echo "$PORT is gone after the reset and no new port appeared"; exit 1; } ;;
  1) PORT=$NEW ;;
  *) echo "several ports appeared after the reset, not guessing:" $NEW; exit 1 ;;
esac
arduino-cli upload -b "$FQBN" -p "$PORT" --input-dir "$OUTPUT" hid_bridge
