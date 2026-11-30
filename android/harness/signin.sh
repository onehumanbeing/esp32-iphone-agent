#!/usr/bin/env bash
# Finishes the app's manina.ai sign-in from the Mac (debug builds): taps nothing itself. Start "用 manina.ai 账号登录"
# in the app (env sandbox), then run this. It reads the port and state the debug build logs, forwards the port and
# posts the harness session (~/.config/manina-harness/session.json, Firebase handsy-sandbox) to the app's
# 127.0.0.1 callback, like the site's /cli/login page does. Never prints the token.
set -euo pipefail
source "$(dirname "$0")/env.sh"
line="$(adb logcat -d -s Manina:D | command grep -o 'signin: port [0-9]* state [0-9a-f]*' | tail -1)"
[ -n "$line" ] || { echo "no sign-in in progress: tap 用 manina.ai 账号登录 first" >&2; exit 1; }
port="$(awk '{print $3}' <<< "$line")"; state="$(awk '{print $5}' <<< "$line")"
adb forward "tcp:$port" "tcp:$port" >/dev/null
python3 - "$port" "$state" <<'PY'
import json, os, sys, urllib.parse, urllib.request
port, state = sys.argv[1], sys.argv[2]
s = json.load(open(os.path.expanduser("~/.config/manina-harness/session.json")))
body = urllib.parse.urlencode({"state": state, "refresh_token": s["refreshToken"], "api_key": s["apiKey"], "email": "harness"}).encode()
r = urllib.request.urlopen(urllib.request.Request(f"http://127.0.0.1:{port}/callback", data=body), timeout=10)
print("callback", r.status)
PY
adb forward --remove "tcp:$port" >/dev/null || true
