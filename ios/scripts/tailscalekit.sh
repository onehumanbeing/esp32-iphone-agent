#!/bin/bash
# Builds TailscaleKit.xcframework (device + simulator) from source, github.com/tailscale/libtailscale (BSD-3-Clause)
# at LIBTAILSCALE_REF, into ios/Vendor/ (ignored by git), where project.yml's Tailnet target finds it. Needs Go
# (any 1.21+: it fetches the version libtailscale's go.mod asks for), Xcode and network. No binary is kept in git.
#
# The build (a few minutes) is kept in $TAILSCALEKIT_CACHE/<key> (default ~/Library/Caches/tailscalekit); later runs
# with the same key only copy it (seconds). CI runs this before building the app; developers run it once per clone.
# `tailscalekit.sh --key` prints the key, for a CI cache. Change BUILD when the build steps change, so old caches miss.
set -euo pipefail

LIBTAILSCALE_REF=6e39932dde8ba75d13a79281cb0792d78e74e79f  # main of 2026-12-08 (tailscale.com v1.106.3)
BUILD=1
key="$LIBTAILSCALE_REF-$BUILD"
[[ "${1:-}" == "--key" ]] && { echo "$key"; exit 0; }

here="$(cd "$(dirname "$0")/.." && pwd)"
vendor="$here/Vendor"
cache="${TAILSCALEKIT_CACHE:-$HOME/Library/Caches/tailscalekit}"
built="$cache/$key"  # TailscaleKit.xcframework + LICENSE

if [[ -d "$built/TailscaleKit.xcframework" ]]; then
  echo "TailscaleKit: cached build $key"
else
  echo "TailscaleKit: building libtailscale $LIBTAILSCALE_REF (no cached build)"
  start=$SECONDS
  src="$(mktemp -d)"
  trap 'rm -rf "$src"' EXIT
  git -C "$src" init -q
  git -C "$src" fetch -q --depth 1 https://github.com/tailscale/libtailscale.git "$LIBTAILSCALE_REF"
  git -C "$src" checkout -q FETCH_HEAD
  GOTOOLCHAIN="${GOTOOLCHAIN:-auto}" make -C "$src/swift" ios-fat XCPRETTIFIER=cat >"$src/build.log" 2>&1 \
    || { tail -50 "$src/build.log"; echo "TailscaleKit: build failed (log above)" >&2; exit 1; }
  out="$src/out"
  mkdir -p "$out"
  cp -R "$src/swift/build/Build/Products/Release-iphonefat/TailscaleKit.xcframework" "$out/"
  cp "$src/LICENSE" "$out/LICENSE"
  for fw in "$out"/TailscaleKit.xcframework/*/TailscaleKit.framework; do
    strip -x "$fw/TailscaleKit"  # local symbols out: about 2.4 MB less on a device (Xcode signs it on embed)
  done
  mkdir -p "$cache"
  rm -rf "$built"
  mv "$out" "$built"  # whole or not at all: an interrupted build leaves no cache behind
  echo "TailscaleKit: built in $((SECONDS - start)) s"
fi

mkdir -p "$vendor"
rm -rf "$vendor/TailscaleKit.framework" "$vendor/TailscaleKit.xcframework"
cp -R "$built/TailscaleKit.xcframework" "$vendor/"
cp "$built/LICENSE" "$vendor/TailscaleKit-LICENSE"
# its privacy manifest (the required-reason APIs the Go runtime calls), in each slice: an App Store upload
# without one is refused (ITMS-91053)
manifest="$here/Tailnet/PrivacyInfo.xcprivacy"
if [[ -f "$manifest" ]]; then
  for fw in "$vendor"/TailscaleKit.xcframework/*/TailscaleKit.framework; do
    cp "$manifest" "$fw/PrivacyInfo.xcprivacy"
  done
else
  echo "TailscaleKit: no $manifest yet, so no privacy manifest in the framework (an App Store upload needs one)"
fi
echo "TailscaleKit.xcframework → $vendor ($(du -sh "$vendor/TailscaleKit.xcframework/ios-arm64" | cut -f1) on a device)"
