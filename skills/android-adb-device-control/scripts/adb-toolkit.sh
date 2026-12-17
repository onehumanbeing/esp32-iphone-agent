#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'USAGE'
Usage:
  adb-toolkit.sh devices
  adb-toolkit.sh check
  adb-toolkit.sh screenshot <serial> <output.png>
  adb-toolkit.sh tap <serial> <x> <y>
  adb-toolkit.sh swipe <serial> <x1> <y1> <x2> <y2> <duration_ms>
  adb-toolkit.sh longpress <serial> <x> <y> [duration_ms]
  adb-toolkit.sh text <serial> <text>
  adb-toolkit.sh ime-check <serial>
  adb-toolkit.sh launch <serial> <package>
USAGE
}

cmd="${1:-}"
[[ $# -gt 0 ]] && shift

case "$cmd" in
  devices)
    adb kill-server >/dev/null 2>&1 || true
    adb start-server >/dev/null
    adb devices -l
    ;;
  check)
    serial="${1:-${ANDROID_SERIAL:-}}"
    [[ -n "$serial" ]] || { echo "missing serial" >&2; exit 2; }
    state=$(adb -s "$serial" get-state 2>/dev/null || true)
    [[ "$state" == device ]] || { echo "device $serial is not online: ${state:-offline}" >&2; exit 1; }
    echo "$serial online"
    ;;
  screenshot)
    serial="$1"; out="$2"
    adb -s "$serial" exec-out screencap -p > "$out"
    echo "$out"
    ;;
  tap)
    serial="$1"; x="$2"; y="$3"
    adb -s "$serial" shell input tap "$x" "$y"
    ;;
  swipe)
    serial="$1"; x1="$2"; y1="$3"; x2="$4"; y2="$5"; dur="$6"
    adb -s "$serial" shell input swipe "$x1" "$y1" "$x2" "$y2" "$dur"
    ;;
  longpress)
    serial="$1"; x="$2"; y="$3"; dur="${4:-1200}"
    adb -s "$serial" shell input swipe "$x" "$y" "$x" "$y" "$dur"
    ;;
  text)
    serial="$1"; shift
    text="$*"
    b64=$(printf '%s' "$text" | base64 | tr -d '\n')
    adb -s "$serial" shell am broadcast \
      -a ADB_INPUT_B64 \
      --es IME_MESSAGE_B64 "$b64" \
      --es msg "$b64"
    ;;
  ime-check)
    serial="$1"
    adb -s "$serial" shell settings get secure default_input_method
    ;;
  launch)
    serial="$1"; pkg="$2"
    adb -s "$serial" shell monkey -p "$pkg" -c android.intent.category.LAUNCHER 1
    ;;
  *)
    usage >&2
    exit 2
    ;;
esac
