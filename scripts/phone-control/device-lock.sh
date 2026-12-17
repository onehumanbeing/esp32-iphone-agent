#!/usr/bin/env bash
set -euo pipefail

# Serializes phone automation by device serial using an atomic mkdir lock.
# Works on macOS without flock(1).
# Usage:
#   device-lock.sh --serial SERIAL -- bash -c '...'
#   device-lock.sh --serial SERIAL --wait 30 -- bash -c '...'
# Without a command, prints lock status.

serial="${ANDROID_SERIAL:-}"
wait_secs=0
lockdir="${PHONE_LOCK_DIR:-/tmp/phone-automation-locks}"
stale_secs="${PHONE_LOCK_STALE_SECS:-3600}"
mkdir -p "$lockdir"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --serial) serial="$2"; shift 2 ;;
    --wait) wait_secs="$2"; shift 2 ;;
    --) shift; break ;;
    -h|--help)
      cat <<'USAGE'
Usage:
  device-lock.sh --serial SERIAL [--wait SECONDS] -- command args...
  device-lock.sh --serial SERIAL
USAGE
      exit 0
      ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

[[ -n "$serial" ]] || { echo "missing --serial" >&2; exit 2; }
safe=$(printf '%s' "$serial" | tr -c 'A-Za-z0-9_.-' '_')
lockfile="$lockdir/$safe.lock"

pid_alive() {
  local pid="$1"
  [[ "$pid" =~ ^[0-9]+$ ]] || return 1
  kill -0 "$pid" 2>/dev/null
}

path_mtime() {
  local p="$1"
  if stat -f %m "$p" 2>/dev/null; then return 0; fi
  if stat -c %Y "$p" 2>/dev/null; then return 0; fi
  printf '0\n'
}

is_stale() {
  [[ -d "$lockfile" ]] || return 0
  local owner_file="$lockfile/owner" pid mtime now
  if [[ -f "$owner_file" ]]; then
    pid=$(head -n 1 "$owner_file" 2>/dev/null || true)
    if pid_alive "$pid"; then
      return 1
    fi
    return 0
  fi
  mtime=$(path_mtime "$lockfile")
  now=$(date +%s)
  if [[ "$mtime" =~ ^[0-9]+$ ]] && (( mtime > 0 && now - mtime > stale_secs )); then
    return 0
  fi
  return 1
}

clear_stale() {
  if is_stale; then
    rm -rf "$lockfile"
  fi
}

acquire() {
  local deadline=$((SECONDS + wait_secs))
  while true; do
    clear_stale
    if mkdir "$lockfile" 2>/dev/null; then
      printf '%s\n' "$$" > "$lockfile/owner"
      return 0
    fi
    if (( wait_secs <= 0 || SECONDS >= deadline )); then
      return 1
    fi
    sleep 0.2
  done
}

if [[ $# -eq 0 ]]; then
  if mkdir "$lockfile" 2>/dev/null; then
    rmdir "$lockfile"
    echo "free: $serial ($lockfile)"
  else
    clear_stale
    if mkdir "$lockfile" 2>/dev/null; then
      rmdir "$lockfile"
      echo "free (stale cleared): $serial ($lockfile)"
    else
      pid=$(head -n 1 "$lockfile/owner" 2>/dev/null || true)
      echo "locked: $serial ($lockfile, pid=${pid:-unknown})"
    fi
  fi
  exit 0
fi

if ! acquire; then
  echo "device $serial is locked by another automation (lockfile: $lockfile)" >&2
  exit 75
fi

trap 'rm -rf "$lockfile"' EXIT INT TERM
export PHONE_DEVICE_SERIAL="$serial"
export PHONE_LOCK_FILE="$lockfile"
"$@"
