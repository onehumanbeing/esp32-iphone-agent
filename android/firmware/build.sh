#!/usr/bin/env bash
# The Manina board's firmware for Android phones: BLE HID with a pen at absolute positions plus a relative mouse,
# on the standard ESP32-S3 8 MB board. Its own copy of hardware/hid_bridge (the iPhone firmware), built as flash.sh
# --android used to build it.
#   ./build.sh                 build only, into build/
#   ./build.sh <port>          build, then flash the board on that serial port (always name the port)
#   ./build.sh <port> --debug  the same with serial logging
set -euo pipefail
cd "$(dirname "$0")"
FQBN="esp32:esp32:esp32s3:USBMode=default,CDCOnBoot=cdc,FlashSize=8M,PSRAM=opi,PartitionScheme=default_8MB"
ports() { for p in /dev/cu.usbmodem* /dev/ttyACM*; do [[ -e $p ]] && echo "$p"; done; return 0; }
PORT="" DEFS=" -DHID_TRANSPORT_BLE=1 -DABS_POINTER=1"
for a in "$@"; do
  case $a in
    --debug) DEFS+=" -DDEBUG_SERIAL=1" ;;
    --*) echo "Unknown option: $a" >&2; exit 1 ;;
    *) PORT=$a ;;
  esac
done
[[ $PWD != *" "* ]] || { echo "the -include path below cannot contain spaces: $PWD"; exit 1; }
DEFS+=" -include $PWD/hid_bridge/nimble_cfg.h"
FLAGS=(--build-property "compiler.cpp.extra_flags=$DEFS" --build-property "compiler.c.extra_flags=$DEFS")
FLAGS+=(--build-property "compiler.c.elf.extra_flags=-Wl,--wrap=tinyusb_init")  # USB VID/PID and names: usb_id.cpp
arduino-cli compile -b "$FQBN" "${FLAGS[@]}" --output-dir build hid_bridge
[[ -n $PORT ]] || { echo "built: build/ (to flash, run ./build.sh <port>)"; exit 0; }
[[ -e $PORT ]] || { echo "no such port: $PORT (boards: $(ports | tr '\n' ' '))"; exit 1; }
BEFORE=$(ports)
stty -f "$PORT" 1200 2>/dev/null || stty -F "$PORT" 1200 2>/dev/null || true
# The ROM bootloader may come back under a new name: follow the port that appeared after the reset, never another board.
new_ports() { comm -13 <(sort <<<"$BEFORE") <(ports | sort); }
for _ in $(seq 120); do sleep 0.5; [[ -n $(new_ports) ]] && break; done
sleep 1
NEW=$(new_ports)
case $(grep -c . <<<"$NEW" || true) in
  0) [[ -e $PORT ]] || { echo "$PORT is gone after the reset and no new port appeared"; exit 1; } ;;
  1) PORT=$NEW ;;
  *) echo "several ports appeared after the reset, not guessing:" $NEW; exit 1 ;;
esac
arduino-cli upload -b "$FQBN" -p "$PORT" --input-dir build hid_bridge
