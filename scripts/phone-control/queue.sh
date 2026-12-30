#!/usr/bin/env bash
set -euo pipefail

# Durable-ish per-device FIFO queue using an atomic mkdir lock.
# Works on macOS without flock(1).
# Usage:
#   queue.sh submit --serial SERIAL -- command args...
#   queue.sh submit-shell --serial SERIAL -- 'shell command'
#   queue.sh worker --serial SERIAL
# Commands are stored as shell-quoted argv lists, one job per line.

op="${1:-}"; shift || true
serial="${ANDROID_SERIAL:-}"
queue_dir="${PHONE_QUEUE_DIR:-/tmp/phone-automation-queue}"
lock_root="${PHONE_QUEUE_LOCK_DIR:-/tmp/phone-automation-queue-locks}"
mkdir -p "$queue_dir" "$lock_root"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial) serial="$2"; shift 2 ;;
    --) shift; break ;;
    -h|--help)
      cat <<'USAGE'
Usage:
  queue.sh submit --serial SERIAL -- command args...
  queue.sh submit-shell --serial SERIAL -- 'shell command'
  queue.sh worker --serial SERIAL
USAGE
      exit 0
      ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

[[ -n "$serial" ]] || { echo "missing --serial" >&2; exit 2; }
safe=$(printf '%s' "$serial" | tr -c 'A-Za-z0-9_.-' '_')
qfile="$queue_dir/$safe.queue"
lockfile="$lock_root/$safe.lock"

pid_alive() {
  local pid="$1"
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  kill -0 "$pid" 2>/dev/null
}

acquire_lock() {
  local deadline=$((SECONDS + 30)) pid
  while true; do
    if [[ -d "$lockfile" ]]; then
      pid=$(head -n 1 "$lockfile/owner" 2>/dev/null || true)
      if ! pid_alive "$pid"; then
        rm -rf "$lockfile"
      fi
    fi
    if mkdir "$lockfile" 2>/dev/null; then
      printf '%s\n' "$$" > "$lockfile/owner"
      return 0
    fi
    if (( SECONDS >= deadline )); then
      return 1
    fi
    sleep 0.2
  done
}

release_lock() { rm -rf "$lockfile"; }

quote() {
  printf '%q ' "$@"
}

case "$op" in
  submit|submit-shell)
    [[ $# -gt 0 ]] || { echo "missing command after --" >&2; exit 2; }
    acquire_lock || { echo "queue lock timeout for $serial" >&2; exit 75; }
    trap release_lock EXIT INT TERM
    if [[ "$op" == "submit" ]]; then
      quote "$@" >> "$qfile"
      echo "queued for $serial"
    else
      cmd="$*"
      printf 'bash -c %q\n' "$cmd" >> "$qfile"
      echo "queued shell for $serial"
    fi
    release_lock
    trap - EXIT INT TERM
    ;;
  worker)
    acquire_lock || { echo "queue lock timeout for $serial" >&2; exit 75; }
    trap release_lock EXIT INT TERM
    while IFS= read -r line || [[ -n "$line" ]]; do
      [[ -z "$line" ]] && continue
      eval "set -- $line"
      echo "[queue] running: $*" >&2
      "$@" || echo "[queue] job failed: $*" >&2
    done < "$qfile"
    : > "$qfile"
    release_lock
    trap - EXIT INT TERM
    ;;
  *)
    echo "unknown operation: $op" >&2
    exit 1
    ;;
esac
