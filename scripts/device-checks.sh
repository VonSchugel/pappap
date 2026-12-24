#!/usr/bin/env bash
set -euo pipefail
# A disconnected emulator can leave even a diagnostic adb call waiting forever.
# CI runs this script on Linux. Keep local runs usable on systems without GNU timeout.
run_adb() {
  if command -v timeout >/dev/null 2>&1; then
    timeout -k 5s 90s adb "$@"
  else
    adb "$@"
  fi
}
package=ma.marqicci.daybook
run_adb install -r app/build/outputs/apk/debug/app-debug.apk
run_adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
api_level=$(run_adb shell getprop ro.build.version.sdk | tr -d '\r')
if [ "$api_level" -ge 33 ]; then
  run_adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
fi
# Keep the disposable emulator awake during separate instrumentation launches.
# Preserve the Pixel 6 viewport in dp while reducing software rendering work.
run_adb shell svc power stayon true
if [ "$api_level" -eq 35 ]; then
  run_adb shell wm size 720x1600
  run_adb shell wm density 280
fi
run_adb shell settings put global animator_duration_scale 0
failed=0
run_case() {
  local output result
  echo "Running $1"
  result=0
  output=$(run_adb shell am instrument -w -e class "$package.DeviceChecks#$1" "${@:2}" "$package.test/androidx.test.runner.AndroidJUnitRunner" 2>&1) || result=$?
  printf '%s\n' "$output"
  if (( result != 0 )) || ! grep -Fq 'OK (1 test)' <<< "$output"; then
    echo "Instrumentation $1 failed (adb exit $result)"
    if ! run_adb get-state || (( result == 124 || result == 137 )); then
      echo "Device unresponsive during $1. Stopping this run."
      exit 1
    fi
    if [[ "$1" != realServerRecoversPendingChanges ]]; then
      run_adb logcat -d -t 300 -s AndroidRuntime:E ActivityManager:E Watchdog:E TestRunner:E | tail -60 || true
    fi
    failed=1
  fi
}
# Use the system airplane-mode broadcast on the isolated Oreo emulator. Its
# legacy svc wifi process can exit before notifying ConnectivityService.
if [ "$api_level" -eq 26 ]; then
  run_adb root
  run_adb wait-for-device
  run_adb shell settings put global airplane_mode_radios cell,bluetooth,wifi,nfc,wimax
  run_adb shell settings put global airplane_mode_on 1
  run_adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true
  run_adb emu gsm data unregistered
  for interface in wlan0 eth0 rmnet0; do
    if run_adb shell ip link show "$interface" >/dev/null 2>&1; then
      run_adb shell ip link set "$interface" down
    fi
  done
elif [ "$api_level" -ge 30 ]; then
  # The virtual modem can register after "svc data disable" during boot.
  # Keep airplane mode enabled and simulate loss of cellular service.
  run_adb shell cmd connectivity airplane-mode enable
  run_adb emu gsm data unregistered
  run_adb shell cmd connectivity airplane-mode
fi
for radio in wifi data; do
  echo "Disabling $radio on the test emulator"
  for attempt in 1 2 3; do
    if run_adb shell svc "$radio" disable; then break; fi
    sleep 2
  done
done
run_case verifyOfflineTransports
if ((failed)); then
  run_adb shell dumpsys connectivity | head -100 || true
  run_adb shell ip link show || true
  echo "Offline precondition failed. Stopping before the offline scenarios."
  exit 1
fi
mkdir -p build/ui-review
run_case captureScreens
for screen in today schedule brief journal focus; do
  run_adb exec-out run-as "$package" cat "cache/ui-$screen.png" > "build/ui-review/$screen.png"
done
run_adb shell cmd uimode night yes
run_adb shell settings put system font_scale 1.5
run_adb shell am force-stop "$package"
run_case largerDarkToday
run_adb exec-out run-as "$package" cat cache/ui-dark-large.png > build/ui-review/dark-large.png
run_adb shell cmd uimode night no
run_adb shell settings put system font_scale 1.0
run_adb shell am force-stop "$package"
run_case scheduleAndHourlyDisclosure
run_case forecastInputCoverage
run_case thresholdJumpsAndLegacyDaylight
run_adb exec-out run-as "$package" cat cache/ui-rain.png > build/ui-review/rain.png
run_case notebookHistoryAndSavedResearch
for screen in reference week; do
  run_adb exec-out run-as "$package" cat "cache/ui-$screen.png" > "build/ui-review/$screen.png"
done
run_adb shell settings put global animator_duration_scale 1
run_adb shell am force-stop "$package"
run_case forecastPlaybackAndPause
run_adb exec-out run-as "$package" cat cache/ui-forecast.png > build/ui-review/forecast.png
run_adb shell settings put global animator_duration_scale 0
run_adb shell am force-stop "$package"
run_case stepBetweenAgendaItems
run_case customizeAndReadCachedForecast
run_case writeOffline
run_adb shell am force-stop "$package"
run_case readAfterForceStop
run_case editScheduleAndRetryBell
run_case import28Days
run_case createProjectSessionOffline
run_adb shell am force-stop "$package"
run_case resumeAndCompleteAfterRestart
run_case nextWeeklyRunAndLegacyDaily
run_case focusedJournalUsesDraft
run_case headlinesOpenNavigateAndRestore
run_case journalJumpsAndResumesByDate
for screen in story-reader section-picker; do
  run_adb exec-out run-as "$package" cat "cache/ui-$screen.png" > "build/ui-review/$screen.png"
done
run_case resumeEditionAfterRestart
run_adb shell am force-stop "$package"
run_case reopenBriefAfterProcessStop
run_case datedBookmarksAndBeachObservations
run_case archiveFindsEssayOnlyDate
run_case passageExportRetainsReadingAndQuotedLines
run_case malformedEventDeadlineCannotCreateAnAlarm
run_case rapidOfflineEditsStayOnTheirDate
run_case deadlineConversionHandlesMidnightAndPartialDates
run_case badLegacyReminderLeavesAgendaAndOtherAlarmsAvailable
run_case pausingFromScheduleUpdatesToday
run_adb install -r app/build/outputs/apk/preview/app-preview.apk
run_adb shell pm path "$package.preview"
run_adb shell pm path "$package"
run_adb shell am start -W -n "$package.preview/$package.MainActivity"
# ADB forwards loopback even while the emulator's Wi-Fi and mobile data are off.
export APP_TOKEN
APP_TOKEN=$(python -c 'import secrets; print(secrets.token_hex(18))')
export DB_PATH="$PWD/build/ui-review/connected-test.sqlite"
PYTHONPATH=server python scripts/connected_api.py >build/connected-api.log 2>&1 &
api_pid=$!
trap 'kill "$api_pid" 2>/dev/null || true; run_adb reverse --remove tcp:18731 || true' EXIT
curl --retry 20 --retry-delay 1 --retry-connrefused --fail --silent -H "Authorization: Bearer $APP_TOKEN" http://127.0.0.1:18731/v1/preferences >/dev/null
run_adb reverse tcp:18731 tcp:18731
run_case realServerRecoversPendingChanges -e apiToken "$APP_TOKEN"
if (( !failed )); then
  run_adb exec-out run-as "$package" cat cache/ui-lookup.png > build/ui-review/lookup.png
fi
exit "$failed"

