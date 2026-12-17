#!/usr/bin/env bash
set -euo pipefail

root=$(cd "$(dirname "$0")/../../.." && pwd)
cd "$root"

echo "--- git status ---"
git status --short

echo "--- N16R8 helpers ---"
for f in android/firmware/build-n16r8.sh hardware/flash-n16r8.sh; do
  [[ -f "$f" ]] || { echo "missing $f" >&2; exit 1; }
  echo "ok: $f"
done

echo "--- arduino-cli ---"
command -v arduino-cli >/dev/null || { echo "arduino-cli not found" >&2; exit 1; }
arduino-cli version

echo "N16R8 firmware prerequisites OK"
