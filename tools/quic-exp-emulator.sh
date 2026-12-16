#!/usr/bin/env bash
# QUIC experiment Step 3 (exp/quic only): run inside the
# emulator job. Runs the instrumented tests, then dumps the
# QUICEXP-prefixed measurement lines from logcat whether
# the tests passed or not, and exits with the test result.
adb logcat -c
./gradlew :app:connectedDebugAndroidTest --stacktrace
TEST_EXIT=$?
echo "===== QUICEXP logcat lines ====="
adb logcat -d | grep QUICEXP || echo "no QUICEXP lines in logcat"
echo "===== end QUICEXP (test exit $TEST_EXIT) ====="
exit $TEST_EXIT
