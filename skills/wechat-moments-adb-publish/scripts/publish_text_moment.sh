#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage:
  publish_text_moment.sh --serial SERIAL --text TEXT [--publish] [--outdir DIR]

Without --publish, the script prepares the draft and leaves it on screen.
With --publish, it publishes after screenshot evidence is captured by the operator.
USAGE
}

serial="${ANDROID_SERIAL:-}"
text=""
publish=0
outdir="/tmp/wechat-moment-$(date +%Y%m%d-%H%M%S)"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial) serial="$2"; shift 2 ;;
    --text) text="$2"; shift 2 ;;
    --publish) publish=1; shift ;;
    --outdir) outdir="$2"; shift 2 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "unknown argument: $1" >&2; usage >&2; exit 2 ;;
  esac
done

[[ -n "$serial" ]] || { echo "missing --serial" >&2; exit 2; }
[[ -n "$text" ]] || { echo "missing --text" >&2; exit 2; }
mkdir -p "$outdir"

adb() { command adb -s "$serial" "$@"; }
shot() { adb exec-out screencap -p > "$outdir/$1.png"; echo "$outdir/$1.png" >&2; }

state=$(adb get-state 2>/dev/null || true)
[[ "$state" == device ]] || { echo "device $serial not online" >&2; exit 1; }

ime=$(adb shell settings get secure default_input_method | tr -d '\r')
[[ "$ime" == "com.android.adbkeyboard/.AdbIME" ]] || {
  echo "ADB Keyboard is not default IME: $ime" >&2
  exit 1
}

adb shell monkey -p com.tencent.mm -c android.intent.category.LAUNCHER 1 >/dev/null
sleep 1
shot 01-wechat-open

adb shell input tap 680 2235
sleep 0.8
shot 02-discover

adb shell input tap 220 300
sleep 0.8
shot 03-moments

adb shell input swipe 1005 160 1005 160 1200
sleep 0.8
shot 04-after-longpress-camera

# Verified ColorOS/WeChat build compatibility dialog.
adb shell input tap 540 2088
sleep 0.5
shot 05-after-dialog-dismiss

adb shell input tap 180 300
sleep 0.4
b64=$(printf '%s' "$text" | base64 | tr -d '\n')
adb shell am broadcast \
  -a ADB_INPUT_B64 \
  --es IME_MESSAGE_B64 "$b64" \
  --es msg "$b64"
sleep 0.8
shot 06-draft

if [[ "$publish" -eq 1 ]]; then
  adb shell input tap 965 160
  sleep 1.5
  shot 07-published
  echo "published"
else
  echo "draft prepared, not published"
fi
