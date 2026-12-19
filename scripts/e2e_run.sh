#!/usr/bin/env bash
# E2E script executed inside the emulator-runner step. Kept as a file so the
# whole flow runs in ONE shell process (the runner executes multi-line
# `script:` blocks line-by-line in separate shells).
set -uo pipefail

echo "::group::Verify app launches"
adb shell am start -W -n network.sentinel.dvpn/.MainActivity 2>&1 | head -12
sleep 3
adb shell "dumpsys activity activities | grep -E 'mResumedActivity|mFocusedApp'" | head -4
adb exec-out screencap -p > /tmp/launch.png 2>/dev/null || true
echo "screencap bytes: $(stat -c%s /tmp/launch.png 2>/dev/null || echo 0)"
echo "::endgroup::"

echo "::group::Instrumented tests"
./gradlew :app:connectedDebugAndroidTest --stacktrace
TEST_STATUS=$?
echo "::endgroup::"

echo "::group::Emulator logcat (app + crashes)"
adb logcat -d | grep -iE "network.sentinel.dvpn|AndroidRuntime|FATAL" | tail -80 || true
echo "::endgroup::"

exit $TEST_STATUS
