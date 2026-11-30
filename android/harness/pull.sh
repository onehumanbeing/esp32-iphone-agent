#!/usr/bin/env bash
# Copy the app's own per-step frames and result (debug builds keep them) into the current trace folder's app/.
# On the phone: /sdcard/Android/data/<pkg>/files/traces/<run id>/NN.jpg + result.json, one folder per run.
set -euo pipefail
source "$(dirname "$0")/env.sh"
dir="$(current_trace)"; dir="${dir:?no current trace: start one with run.sh}"
src="/sdcard/Android/data/$PKG/files/traces"
# newest run folder; Android 6's toolbox ls has no -t, so sort its "ls -l" by date and time
latest="$(adb shell ls -l "$src" 2>/dev/null | tr -d '\r' | awk 'NF>=3 {print $(NF-2), $(NF-1), $NF}' | sort | tail -1 | awk '{print $3}')"
[ -n "$latest" ] || { echo "no app traces on the phone yet"; exit 1; }
mkdir -p "$dir/app"
adb pull "$src/$latest/." "$dir/app/" >/dev/null
echo "pulled run $latest -> $dir/app"
[ -f "$dir/app/result.json" ] && python3 -c 'import json,sys; r=json.load(open(sys.argv[1])); print(r["status"], "-", r["message"], "-", len(r["steps"]), "steps")' "$dir/app/result.json"
