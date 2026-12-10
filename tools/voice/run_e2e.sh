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
# Order: T1 control + T3a app path (must pass), then T2 discrimination
# alone (its verdict comes from logcat, not its exit code — if H1 holds,
# the process _Exit(-1)s and the gradle task fails, which is EXPECTED),
# then one T3b full-flow attempt. Exit 1 iff T1+T3a failed; T2/T3b never
# fail the job by themselves (their verdicts are printed + logged).
#
# Filtering: `connected*AndroidTest` tasks do NOT accept Gradle's `--tests`
# option (round 3 died at config: "Unknown command-line option '--tests'").
# The AGP way is the instrumentation-runner argument property
# `-Pandroid.testInstrumentationRunnerArguments.class=Class#method`
# (comma-separated for several methods); the runner itself does the
# filtering, so the task name stays plain.
set -u

# Background watchdog (round 5 lesson): the 30-min job timeout hit while
# the connected task was installing/running with no Gradle output at all
# (last line: packageRunTestsAndroidTest 15:16:48, cancelled 15:40:18),
# so the log could not tell install-hang from slow-test. The watchdog
# polls logcat every 60s into voice145-watchdog.log, so even a timeout
# leaves a trail of which VOICE145 stage was last reached.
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

T1T3A_STATUS=pass

echo "T1+T3a gradle start $(date -u +%H:%M:%S)"
if ./gradlew connectedRunTestsAndroidTest -PvoiceTestX86 -Pandroid.testInstrumentationRunnerArguments.class="helium314.keyboard.latin.voice.VoiceRealEngineTest#controlNullAssetManagerDecodes,helium314.keyboard.latin.voice.VoiceRealEngineTest#appEngineDecodes"; then
  echo "T1+T3a PASSED"
else
  echo "T1+T3a FAILED"
  T1T3A_STATUS=fail
fi
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t1-t3a.log || true
cat voice145-t1-t3a.log

# T2 discrimination, alone, last.
echo "T2 gradle start $(date -u +%H:%M:%S)"
./gradlew connectedRunTestsAndroidTest -PvoiceTestX86 -Pandroid.testInstrumentationRunnerArguments.class="helium314.keyboard.latin.voice.VoiceRealEngineTest#appShapeDiesOrDecodes" || true
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t2.log || true
cat voice145-t2.log
if grep -q "Read binary file: Load" voice145-t2.log && grep -q "You are using an absolute path" voice145-t2.log; then
  echo "T2 VERDICT: H1 CONFIRMED — absolute-path warnings + FATAL in logcat, process died in engine creation"
elif grep -q "appShapeDiesOrDecodes SURVIVED" voice145-t2.log; then
  echo "T2 VERDICT: H1 FALSIFIED — engine creation with assetManager=assets survived and decoded"
else
  echo "T2 VERDICT: UNCLEAR — neither the H1 signature nor a survival line in logcat; read voice145-t2.log"
fi

# T3b full-flow attempt (once; flaky by design — IME binding timing.
# Two flakes and it gets cut, see design card §6.3).
adb shell ime enable com.tuxun.keyboard/helium314.keyboard.latin.LatinIME || echo "ime enable failed"
adb shell ime set com.tuxun.keyboard/helium314.keyboard.latin.LatinIME || echo "ime set failed"
echo "T3b gradle start $(date -u +%H:%M:%S)"
./gradlew connectedRunTestsAndroidTest -PvoiceTestX86 -Pandroid.testInstrumentationRunnerArguments.class="helium314.keyboard.latin.voice.VoiceFullFlowTest#wavCommitsIntoEditText" || echo "T3b FAILED (attempt 1 of 2 allowed)"
adb logcat -d | grep -E "VOICE145|sherpa-onnx" > voice145-t3b.log || true
cat voice145-t3b.log

if [ "$T1T3A_STATUS" = "fail" ]; then
  echo "T1+T3a failed — failing the job (T2 diagnosis above still stands)"
  exit 1
fi
echo "VOICE145 e2e script done (T1+T3a passed)"
