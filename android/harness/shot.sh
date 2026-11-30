#!/usr/bin/env bash
# A screenshot of the phone (adb screencap) into the current trace folder as NN.png (or traces/shots/ without one).
set -euo pipefail
source "$(dirname "$0")/env.sh"
dir="$(current_trace)"; dir="${dir:-$TRACES/shots}"
mkdir -p "$dir"
n=$(ls "$dir"/shot-*.png 2>/dev/null | wc -l | tr -d ' ')
f="$dir/shot-$(printf '%02d' $((n + 1))).png"
adb exec-out screencap -p > "$f"
echo "$f"
