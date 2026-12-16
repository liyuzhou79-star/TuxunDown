#!/usr/bin/env bash
# QUIC experiment Step 3 (exp/quic only): run inside the
# emulator job. Runs the instrumented tests, then dumps the
# QUICEXP-prefixed measurement lines from logcat whether
# the tests passed or not, and exits with the test result.
# A dependency-resolution failure (e.g. Maven Central 429,
# seen on the first run) is retried with backoff; a real
# test failure is never retried.
adb logcat -c
TEST_EXIT=1
for attempt in 1 2 3; do
  ./gradlew :app:connectedDebugAndroidTest --stacktrace 2>&1 | tee /tmp/quic-exp-gradle.log
  TEST_EXIT=${PIPESTATUS[0]}
  if [ "$TEST_EXIT" -eq 0 ]; then break; fi
  if grep -q "Could not resolve" /tmp/quic-exp-gradle.log; then
    echo "dependency resolution failed (attempt $attempt), backing off"
    sleep $((attempt * 45))
    continue
  fi
  break
done
echo "===== QUICEXP logcat lines ====="
adb logcat -d | grep QUICEXP || echo "no QUICEXP lines in logcat"
echo "===== end QUICEXP (test exit $TEST_EXIT) ====="
exit $TEST_EXIT
