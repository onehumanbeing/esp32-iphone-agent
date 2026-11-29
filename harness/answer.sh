#!/usr/bin/env bash
# Answer the run's question (a confirm, or asking for help) as a tap would: harness/answer.sh yes|no|stop
# Sent through the harness inbox without bringing the app to the front, so the screen the question is about stays.
# Only for what Henry has allowed for that case (e.g. 2026-11-28: agree to the 腾讯文档 mini-program's terms).
set -euo pipefail
cd "$(dirname "$0")/.."; source harness/lib.sh
[[ ${1:-} =~ ^(yes|no|stop)$ ]] || { echo "usage: harness/answer.sh yes|no|stop"; exit 1; }
NO_LAUNCH=1 launch -answer "$1" >/dev/null
echo "answered $1"
