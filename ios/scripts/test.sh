#!/usr/bin/env bash
# Run the iOS unit tests, all or a part, on a simulator. Builds once into a derived-data folder kept per checkout
# (a worktree keeps its own), then runs without rebuilding, so a second run of another group starts in seconds.
#
#   ios/scripts/test.sh                      # fast: everything except the slow image tests
#   ios/scripts/test.sh board recovery       # groups (see --list)
#   ios/scripts/test.sh DeviceTests          # a class, or Class/testMethod
#   ios/scripts/test.sh all                  # the whole suite (~4 min of tests on an M-series Mac)
#   ios/scripts/test.sh --no-build agent     # reuse the last build (nothing changed since)
#   ios/scripts/test.sh --list               # the groups and their classes
#
# IOS_TEST_SIM: a simulator name or id (default: the first available iPhone). IOS_TEST_DERIVED: the build folder.
# xcodebuild may hang ~10 min after the last test; it is stopped IOS_TEST_EXIT_GRACE (20) s after the summary.
# It never runs xcodegen: run it yourself after adding or removing files (project.yml).
set -euo pipefail
SELF="$(cd "$(dirname "$0")" && pwd)/$(basename "$0")"
cd "$(dirname "$0")/.."

group() {
  case $1 in
    board) echo DeviceTests FirmwareTests BoardLogTests BoardLogDumpTests LanAuthTests LanJoinFlowTests LanMemoryTests LinkCheckTests TypeChunkTests ;;
    video) echo VideoTests VideoFeedTests VideoReorderTests VideoRetryTests WifiVideoFeedTests OldGOPUnitTests SecureVideoTests CrashFramesTests StillScreenTests AudioTests ;;
    recovery) echo RecoveryTests BackgroundWaitTests StandbyTests UnattendedTests MainStallTests ;;
    agent) echo AgentTests NoProgressTests RepeatGuardTests TouchCheckTests ActionSpeedTests SteerTests CheckpointTests LongRunTests ProgressCountTests ListDoneTests EachTests WaitForTests FallbackTests DefectGuardTests AlreadyOpenTests SpeedFixTests TapTextTests CutReplyTests ReplyRepairTests PayGuardTests AssistiveTouchGuardTests ;;
    ipad) echo IPadAgentTests IPadLoopTests PadKeyboardTests LetterboxTests LargeFramePointerTests ;;
    trial) echo TrialTests RateLimitTests LLMTests StoreTests JevTests ;;
    slow) echo UITreeGoldenTests ChineseOCRTests VisionTests ;;  # image and text recognition: most of the suite's time
    *) return 1 ;;
  esac
}
GROUPS_LIST="board video recovery agent ipad trial slow"

BUILD=1 ARGS=()
for a in "$@"; do
  case $a in
    --no-build) BUILD=0 ;;
    --list) for g in $GROUPS_LIST; do printf '%-9s %s\n' "$g" "$(group "$g")"; done
            echo "fast      everything but slow (the default)"; echo "all       everything"; exit 0 ;;
    -h|--help) sed -n '2,14p' "$SELF" | sed 's/^# \{0,1\}//'; exit 0 ;;
    -*) echo "unknown option $a (see --help)" >&2; exit 1 ;;
    *) ARGS+=("$a") ;;
  esac
done
(( ${#ARGS[@]} )) || ARGS=(fast)

# What to run: -only-testing for groups and classes, -skip-testing for "fast"; "all" is the whole target.
SELECT=()
for a in "${ARGS[@]}"; do
  case $a in
    all) SELECT=(); break ;;
    fast) for c in $(group slow); do SELECT+=("-skip-testing:IPhoneAgentTests/$c"); done ;;
    *) if classes=$(group "$a"); then
         for c in $classes; do SELECT+=("-only-testing:IPhoneAgentTests/$c"); done
       elif [[ $a =~ ^[A-Z][A-Za-z0-9]*Tests(/[A-Za-z0-9_]+)?$ ]]; then
         SELECT+=("-only-testing:IPhoneAgentTests/$a")
       else
         echo "no group or test class named $a (see --list)" >&2; exit 1
       fi ;;
  esac
done

if [[ -n ${IOS_TEST_SIM:-} ]]; then
  SIM=$IOS_TEST_SIM
else
  SIM=$(xcrun simctl list devices available -j | python3 -c '
import json, sys
for runtime, devices in json.load(sys.stdin)["devices"].items():
    if "iOS" in runtime:
        for d in devices:
            if d["name"].startswith("iPhone"):
                print(d["udid"]); sys.exit()')
  [[ -n $SIM ]] || { echo "no iPhone simulator available (set IOS_TEST_SIM)" >&2; exit 1; }
fi
[[ $SIM =~ ^[0-9A-F-]{36}$ ]] && DEST="platform=iOS Simulator,id=$SIM" || DEST="platform=iOS Simulator,name=$SIM"
DD=${IOS_TEST_DERIVED:-/tmp/ios-test-$(pwd -P | shasum | cut -c1-10)}
LOG=$DD/last-test.log
mkdir -p "$DD"
COMMON=(-project IPhoneAgent.xcodeproj -scheme IPhoneAgent -destination "$DEST" -derivedDataPath "$DD")

if (( BUILD )); then
  echo "building for testing in $DD"
  if ! xcodebuild build-for-testing "${COMMON[@]}" -quiet >"$DD/last-build.log" 2>&1; then
    grep -E "error:" "$DD/last-build.log" | grep -v "exit code 0" | head -20
    echo "build failed: $DD/last-build.log"; exit 1
  fi
fi
echo "testing: ${ARGS[*]}"
started=$SECONDS
rc=0
# xcodebuild can stay up for ~10 minutes after the last test passed (2026-11-20: the board group finished in 70 s,
# the command only after 10 min). Once the final suite line is in the log, give it IOS_TEST_EXIT_GRACE seconds.
xcodebuild test-without-building "${COMMON[@]}" ${SELECT[@]+"${SELECT[@]}"} >"$LOG" 2>&1 &
pid=$! done_at=0 grace=${IOS_TEST_EXIT_GRACE:-20} final="^Test Suite '(All tests|Selected tests)' (passed|failed)"
trap 'kill "$pid" 2>/dev/null || true' INT TERM
while kill -0 "$pid" 2>/dev/null; do
  sleep 1
  if (( !done_at )) && grep -qE "$final" "$LOG"; then done_at=$SECONDS; fi
  if (( done_at && SECONDS - done_at >= grace )); then
    echo "xcodebuild still running ${grace} s after the tests finished; stopping it"
    kill "$pid" 2>/dev/null || true; sleep 2; kill -9 "$pid" 2>/dev/null || true
    break
  fi
done
if wait "$pid" 2>/dev/null; then rc=0; else rc=$?; fi
if (( done_at )); then  # the outcome is in the log, whatever the exit status of a stopped xcodebuild
  grep -qE "^Test Suite '(All tests|Selected tests)' failed" "$LOG" && rc=1 || rc=0
fi
grep -E ": error: -\[|^Test Case .* failed" "$LOG" | sort -u | head -40 || true
# || true: no summary (the test app crashed at launch, say) must still reach the line below, not end the script here
summary=$(grep -E "Executed [0-9]+ tests" "$LOG" | tail -1 | sed 's/^[[:space:]]*//' || true)
echo "${summary:-no test summary (see $LOG)} — $((SECONDS - started)) s; log: $LOG"
exit $rc
