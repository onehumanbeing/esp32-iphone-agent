#!/usr/bin/env bash
# Build the iOS app and install it on the test iPhone over Wi-Fi (or a cable), then start it.
# Usage: harness/app.sh [--no-build] [--allow-wired]     device: $HARNESS_IPHONE (devicectl name or id)
# HARNESS_XCODE_SETTINGS: extra build settings, e.g. IA_BUNDLE_ID=... to install over the phone's only copy of the app
set -euo pipefail
source "$(dirname "$0")/lib.sh"
cd "$(dirname "$0")/../ios"
DEVICE=${HARNESS_IPHONE:?set HARNESS_IPHONE to the test iPhone (xcrun devicectl list devices)}
BUILD=1 WIRED=0
for a in "$@"; do case $a in --no-build) BUILD=0 ;; --allow-wired) WIRED=1 ;; *) echo "unknown $a"; exit 1 ;; esac; done
# devicectl's text output changes between Xcode versions ("transportType:" became "Transport Type:"); its JSON does not
INFO=$(mktemp -t harness-device); trap 'rm -f "$INFO"' EXIT
dc device info details --device "$DEVICE" -j "$INFO" >/dev/null 2>&1 || true
field() { plutil -extract "result.$1" raw -o - "$INFO" 2>/dev/null || true; }
transport=$(field connectionProperties.transportType)
[[ -n $transport ]] || { echo "iPhone $DEVICE not reachable (same Wi-Fi as this Mac? unlocked?)"; exit 1; }
[[ $transport != wired || $WIRED == 1 ]] || { echo "iPhone is on the cable; unplug it or pass --allow-wired"; exit 1; }
DD=${HARNESS_DERIVED:-/tmp/harness-ios}
# Debug (keeps every trace) but optimized like Release: unoptimized, a tap took 9.6 s (median, 85 taps) against 2.4 s,
# the first action came at 31 s against 9 s, and iOS suspended the busy app 15 times in 96 min (2026-11-27)
if (( BUILD )); then
  xcodegen >/dev/null
  xcodebuild -project IPhoneAgent.xcodeproj -scheme IPhoneAgent -configuration Debug -destination "id=$(field hardwareProperties.udid)" \
    -derivedDataPath "$DD" -allowProvisioningUpdates -quiet SWIFT_OPTIMIZATION_LEVEL=-O ${HARNESS_XCODE_SETTINGS:-} build
fi
APP=$DD/Build/Products/Debug-iphoneos/IPhoneAgent.app
BUNDLE=$(/usr/libexec/PlistBuddy -c 'Print CFBundleIdentifier' "$APP/Info.plist")
for try in 1 2 3; do  # a wireless tunnel drops now and then
  if DC_TIMEOUT=240 dc device install app --device "$DEVICE" "$APP" >/tmp/harness-install.log 2>&1; then break; fi
  (( try == 3 )) && { tail -5 /tmp/harness-install.log; exit 1; }
  echo "install failed ($transport), retrying"; sleep 3
done
# the old build's process can outlive the install and keep the board's BLE link and the app container
# (2026-11-03: two IPhoneAgent processes after an install, every container copy hung): stop them all first
for pid in $(dc device info processes --device "$DEVICE" 2>/dev/null | awk '/IPhoneAgent\.app\/IPhoneAgent *$/ {print $1}'); do
  dc device process terminate --device "$DEVICE" --pid "$pid" --kill >/dev/null 2>&1 || true
done
dc device process launch --device "$DEVICE" --terminate-existing "$BUNDLE" >/dev/null
echo "installed and started $BUNDLE $(/usr/libexec/PlistBuddy -c 'Print CFBundleVersion' "$APP/Info.plist") over $transport"
