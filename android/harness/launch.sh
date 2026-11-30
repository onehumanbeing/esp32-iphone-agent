#!/usr/bin/env bash
# Start (or bring up) the app.
set -euo pipefail
source "$(dirname "$0")/env.sh"
adb shell am start -n "$PKG/$ACTIVITY"
