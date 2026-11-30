#!/usr/bin/env bash
# Build the debug APK (FLAVOR=oss by default) and run the unit tests.
set -euo pipefail
source "$(dirname "$0")/env.sh"
cd "$ANDROID_DIR"
F="$(tr '[:lower:]' '[:upper:]' <<< "${FLAVOR:0:1}")${FLAVOR:1}"
./gradlew -q "assemble${F}Debug" "test${F}DebugUnitTest"
echo "built $APK"
