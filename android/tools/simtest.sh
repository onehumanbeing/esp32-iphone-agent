#!/usr/bin/env bash
# The instrumentation tests on an emulator (or any adb device) with the simulated board (src/androidTest/.../sim):
#   ANDROID_SERIAL=emulator-5580 android/tools/simtest.sh [play|oss] [TestClass[#method]]
# Real runs need the harness's sandbox session: MANINA_SIM_SESSION (a file path) or ~/.config/manina-harness/session.json
# ({apiKey, refreshToken}, the same one harness/signin.sh posts). It goes to the device only for the run and is removed
# after; without it the model tests are skipped. Screenshots: android/build/simtest/<serial>/shots/.
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?set ANDROID_SERIAL to the emulator (adb devices)}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
[ -n "${JAVA_HOME:-}" ] || export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
flavor="${1:-play}"; Flavor="$(tr '[:lower:]' '[:upper:]' <<< "${flavor:0:1}")${flavor:1}"
filter=()
[ -n "${2:-}" ] && filter=("-Pandroid.testInstrumentationRunnerArguments.class=ai.manina.agent.sim.$2")
# SCREEN_CHECK=1: the oss build's read-only accessibility service on (probe/ScreenProbe.kt)
[ "${SCREEN_CHECK:-}" = 1 ] && filter+=("-Pandroid.testInstrumentationRunnerArguments.screenCheck=true")
[ "${MANINA_KEYBOARD:-}" = 1 ] && filter+=("-Pandroid.testInstrumentationRunnerArguments.maninaKeyboard=true")
dir=/data/local/tmp/manina-sim
out="build/simtest/$ANDROID_SERIAL"
session="${MANINA_SIM_SESSION:-$HOME/.config/manina-harness/session.json}"

adb shell "rm -rf $dir && mkdir -p $dir/shots"
cleanup() { adb shell "rm -f $dir/session.json" >/dev/null 2>&1 || true; }
trap cleanup EXIT
if [ -f "$session" ]; then adb push "$session" "$dir/session.json" >/dev/null; echo "session: pushed for this run"
else echo "session: none, the model tests will be skipped"; fi

status=0
./gradlew -q ":app:connected${Flavor}DebugAndroidTest" ${filter[@]+"${filter[@]}"} || status=$?
cleanup
rm -rf "$out" && mkdir -p "$out"
adb pull "$dir/shots" "$out/" >/dev/null 2>&1 || true
cp -R "app/build/outputs/androidTest-results/connected/debug/$flavor" "$out/results" 2>/dev/null || \
  cp -R app/build/outputs/androidTest-results/connected "$out/results" 2>/dev/null || true
echo "screenshots: $out/shots ($(ls "$out/shots" 2>/dev/null | wc -l | tr -d ' '))"
echo "report: app/build/reports/androidTests/connected/debug/flavors/$flavor/index.html"
exit $status
