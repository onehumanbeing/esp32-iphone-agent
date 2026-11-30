#!/usr/bin/env bash
# Install the debug APK. MIUI asks on the phone ("USB安装提示") unless USB debugging (security settings) is on.
set -euo pipefail
source "$(dirname "$0")/env.sh"
adb install -r "$APK"
