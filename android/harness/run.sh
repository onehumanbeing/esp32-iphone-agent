#!/usr/bin/env bash
# Start a task without typing it: run.sh "<goal>" [--no-board]. HARNESS_STEPS="Open X\nTap Y" gives the run the
# person's own steps instead of a planner's plan (lines split at a literal \n).
# Debug builds only. Opens a new trace folder traces/<UTC stamp>-<slug>/. The first-launch disclosure, the task
# consent ("Start") and Android's screen-capture dialog still need taps on the phone; tap them by hand or with
# `adb shell input tap X Y` (find X Y with shot.sh). Then follow with logs.sh and pull.sh when it ends.
set -euo pipefail
source "$(dirname "$0")/env.sh"
goal="${1:?usage: run.sh \"<goal>\" [--no-board]}"
noboard=false; [ "${2:-}" = "--no-board" ] && noboard=true
slug="$(printf '%s' "$goal" | tr -cs '[:alnum:]' '-' | cut -c1-40 | sed 's/-$//')"
dir="$TRACES/$(date -u +%Y%m%dT%H%M%SZ)-${slug:-task}"
mkdir -p "$dir"
printf '%s\n' "$dir" > "$TRACES/.current"
printf '{"goal": %s, "no_board": %s}\n' "$(python3 -c 'import json,sys; print(json.dumps(sys.argv[1]))' "$goal")" "$noboard" > "$dir/task.json"
adb logcat -c || true
steps=(); [ -n "${HARNESS_STEPS:-}" ] && steps=(--es steps "'$HARNESS_STEPS'")
adb shell am start -n "$PKG/$ACTIVITY" --es goal "'$goal'" ${steps[@]+"${steps[@]}"} --ez no_board "$noboard" >/dev/null
echo "started: $goal  (trace: $dir)"
