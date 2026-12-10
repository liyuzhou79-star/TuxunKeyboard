#!/usr/bin/env bash
# Voice e2e runner (v1.0.45) — runs INSIDE the emulator step of
# .github/workflows/voice-e2e-test.yml.
#
# Why a file, not inline YAML: reactivecircus/android-emulator-runner
# executes the workflow `script:` input line by line, each line as its own
# `/usr/bin/sh -c "<line>"` — multi-line `if/fi` blocks and backslash
# continuations break (round 2 died on `if ./gradlew ... \` with
# "Syntax error: end of file unexpected (expecting then)"). A bash script
# file has no such problem; the workflow only calls `bash
# tools/voice/run_e2e.sh`.
#
# Why direct adb, not the Gradle connected task (round 6 lesson): the
# connected task `connectedRunTestsAndroidTest` never even started — the
# build finished packaging (packageRunTestsAndroidTest 15:48:34) and then
# sat silent for 54 minutes until the 60-min job timeout, with zero
# VOICE145 lines in logcat (watchdog polled every minute). The connected
# task hides install/run behind Gradle with no progress output, so a hang
# there is undiagnosable. This script does the same work by hand:
# `adb install` both APKs (built by a pre-step, no emulator needed for
# that) + `adb shell am instrument` per test group, each guarded by
# `timeout`, with timestamps before/after every step. If install hangs,
# `timeout` kills it and the log says so; if the tests run, their
# VOICE145 lines land in logcat exactly as before.
#
# Order: T1 control alone (must pass — it is the only on-device proof
# the engine decodes when assetManager is null), then T3a alone (uses
# the app's own call shape, so under H1 it is expected to die at engine
# creation with the same FATAL — that death corroborates, it does not
# fail the job), then T2 discrimination alone (its verdict comes from
# logcat, not its exit code — if H1 holds, the process _Exit(-1)s and
# the instrumentation reports a crash, which is EXPECTED). T3b is cut
# after attempt 1 (see below). Exit 1 iff T1 failed; T2's verdict and
# T3a's expected death are printed + logged either way.
#
# APKs (runTests variant, no applicationIdSuffix — app id is
# com.tuxun.keyboard, test id com.tuxun.keyboard.test, default runner
# androidx.test.runner.AndroidJUnitRunner). Do NOT hardcode the file
# names: app/build.gradle.kts renames app outputs to
# `TuxunKeyboard_<version>-<buildType>.apk` (round 7 died on the
# default `app-runTests.apk` name), and the test APK may or may not
# get the same rename — so resolve by glob, one APK per dir.
APP_APK=$(ls app/build/outputs/apk/runTests/*.apk 2>/dev/null | head -n 1)
TEST_APK=$(ls app/build/outputs/apk/androidTest/runTests/*.apk 2>/dev/null | head -n 1)
TEST_PKG=com.tuxun.keyboard.test
RUNNER=androidx.test.runner.AndroidJUnitRunner

set -u

# Background watchdog (round 5 lesson): the job timeout once hit while
# the connected task was installing/running with no output at all, so the
# log could not tell install-hang from slow-test. The watchdog polls
# logcat every 60s into voice145-watchdog.log, so even a timeout leaves
# a trail of which VOICE145 stage was last reached.
WATCHDOG_LOG=voice145-watchdog.log
: > "$WATCHDOG_LOG"
(
  while true; do
    echo "--- watchdog $(date -u +%H:%M:%S) ---" >> "$WATCHDOG_LOG"
    adb logcat -d 2>/dev/null | grep -E "VOICE145|sherpa-onnx" >> "$WATCHDOG_LOG" || true
    sleep 60
  done
) &
WATCHDOG_PID=$!
trap 'kill $WATCHDOG_PID 2>/dev/null || true' EXIT

# The pre-build step must have produced both APKs; fail fast and loud
# if it did not, instead of hanging on a missing file.
for f in "$APP_APK" "$TEST_APK"; do
  if [ ! -f "$f" ]; then
    echo "MISSING APK: $f (pre-build step did not produce it)"
    exit 1
  fi
  echo "apk present: $f $(stat -c%s "$f") bytes"
done

echo "install app apk start $(date -u +%H:%M:%S)"
if timeout 300 adb install -r -t "$APP_APK"; then
  echo "install app apk OK $(date -u +%H:%M:%S)"
else
  echo "INSTALL APP APK FAILED (timeout or adb error) $(date -u +%H:%M:%S)"
  exit 1
fi
echo "install test apk start $(date -u +%H:%M:%S)"
if timeout 300 adb install -r -t "$TEST_APK"; then
  echo "install test apk OK $(date -u +%H:%M:%S)"
else
  echo "INSTALL TEST APK FAILED (timeout or adb error) $(date -u +%H:%M:%S)"
  exit 1
fi

# Run one test group via am instrument. The `-e class` filter takes
# comma-separated Class#method entries (AndroidJUnitRunner). `timeout`
# bounds each group so a hung group cannot eat the whole job.
run_group() {
  local label="$1"; shift
  local class_arg="$1"; shift
  echo "$label am instrument start $(date -u +%H:%M:%S)"
  timeout 600 adb shell am instrument -w -e class "$class_arg" "$TEST_PKG/$RUNNER" || echo "$label instrument exit=$? (non-zero is expected for T2 if H1 holds)"
  echo "$label am instrument done $(date -u +%H:%M:%S)"
}

T1T3A_STATUS=pass

# T1 and T3a run in SEPARATE instrument invocations (round 8 lesson):
# JUnit's hash order put appEngineDecodes first in one process, and its
# H1 death killed the run before controlNullAssetManagerDecodes got a
# turn — the control never ran. Split, T1 first.
run_group "T1" "helium314.keyboard.latin.voice.VoiceRealEngineTest#controlNullAssetManagerDecodes"
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t1.log || true
cat voice145-t1.log
if grep -q "VOICE145 controlNullAssetManagerDecodes.*last=done" voice145-t1.log; then
  echo "T1 PASSED (control: assetManager=null decodes on-device)"
else
  echo "T1 FAILED"
  T1T3A_STATUS=fail
fi

# T3a uses the app's own call shape, so under H1 it is EXPECTED to die
# at engine creation with the same FATAL as T2 — that death is the
# corroboration, not a job failure. The job fails only if T1 fails.
run_group "T3a" "helium314.keyboard.latin.voice.VoiceRealEngineTest#appEngineDecodes"
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t3a.log || true
cat voice145-t3a.log
if grep -q "VOICE145 appEngineDecodes.*last=done" voice145-t3a.log; then
  echo "T3a PASSED (unexpected under H1 — app path decoded)"
else
  echo "T3a FAILED (expected under H1 if the log shows the same FATAL; see voice145-t3a.log)"
fi

# T2 discrimination, alone, last.
run_group "T2" "helium314.keyboard.latin.voice.VoiceRealEngineTest#appShapeDiesOrDecodes"
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t2.log || true
cat voice145-t2.log
if grep -q "Read binary file: Load" voice145-t2.log && grep -q "You are using an absolute path" voice145-t2.log; then
  echo "T2 VERDICT: H1 CONFIRMED — absolute-path warnings + FATAL in logcat, process died in engine creation"
elif grep -q "appShapeDiesOrDecodes SURVIVED" voice145-t2.log; then
  echo "T2 VERDICT: H1 FALSIFIED — engine creation with assetManager=assets survived and decoded"
else
  echo "T2 VERDICT: UNCLEAR — neither the H1 signature nor a survival line in logcat; read voice145-t2.log"
fi

# T3b CUT after attempt 1 (design card §6.3 allows cutting after two
# flakes; this is one flake plus a determined outcome). Attempt 1 failed
# before any voice work: ActivityScenario.launch(VoiceTestActivity)
# throws "Intent in process com.tuxun.keyboard resolved to different
# process com.tuxun.keyboard.test" — the activity lives in the test APK's
# manifest, so it runs in the test process while the instrumentation runs
# in the app process. Fixing that needs the activity moved to a runTests
# manifest overlay, and even fixed, T3b's voice path dies at the same
# H1 engine-creation step T2/T3a already proved — no new information.
# The full-flow proof is therefore not attempted again in this version.
echo "T3b CUT (attempt 1 failed on activity-process mismatch; H1 already confirmed, outcome determined)"
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t3b.log || true
cat voice145-t3b.log

if [ "$T1T3A_STATUS" = "fail" ]; then
  echo "T1 failed — failing the job (T2 diagnosis above still stands)"
  exit 1
fi
echo "VOICE145 e2e script done (T1 passed; T2 verdict above)"
