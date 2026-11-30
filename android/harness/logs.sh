#!/usr/bin/env bash
# The app's log (tag Manina, plus crashes). -f follows it live; otherwise it is also saved into the current trace.
set -euo pipefail
source "$(dirname "$0")/env.sh"
if [ "${1:-}" = "-f" ]; then exec adb logcat -v time -s Manina:V AndroidRuntime:E; fi
out="$(current_trace)"
adb logcat -d -v time -s Manina:V AndroidRuntime:E | tee ${out:+"$out/logcat.txt"}
