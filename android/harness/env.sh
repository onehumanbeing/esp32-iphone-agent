# Shared settings for the Android harness. Pick the phone with ANDROID_SERIAL (adb reads it); no ids in the repo.
HARNESS_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ANDROID_DIR="$(dirname "$HARNESS_DIR")"
FLAVOR="${FLAVOR:-oss}"                       # oss (minSdk 23, Android 6 test phones) or play (minSdk 24)
PKG="ai.manina.agent.debug"                   # debug builds carry the .debug suffix
ACTIVITY="ai.manina.agent.MainActivity"
APK="$ANDROID_DIR/app/build/outputs/apk/$FLAVOR/debug/app-$FLAVOR-debug.apk"
TRACES="${HARNESS_TRACES:-$HARNESS_DIR/traces}"
if [ -z "${JAVA_HOME:-}" ] && [ -d "/Applications/Android Studio.app/Contents/jbr/Contents/Home" ]; then
  export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
fi
# The current task's trace folder (run.sh writes it; shot.sh, logs.sh and pull.sh add to it).
current_trace() { cat "$TRACES/.current" 2>/dev/null; }
