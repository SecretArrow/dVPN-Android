#!/usr/bin/env bash
# E2E script executed inside the emulator-runner step. Kept as a file so the
# whole flow runs in ONE shell process (the runner executes multi-line
# `script:` blocks line-by-line in separate shells, losing variables and
# if/fi blocks).
set -uo pipefail

echo "::group::Instrumented tests"
./gradlew :app:connectedDebugAndroidTest --stacktrace
TEST_STATUS=$?
echo "::endgroup::"

echo "::group::Emulator logcat (crashes)"
adb logcat -d -s AndroidRuntime:E "*:F" 2>/dev/null | head -150 || true
echo "::endgroup::"

exit $TEST_STATUS
