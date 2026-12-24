#!/usr/bin/env bash
# Only for a fresh, disposable emulator. Never clear or overwrite an existing install.
set -euo pipefail
package=ma.marqicci.daybook
serial=${ANDROID_SERIAL:?Select a disposable emulator}
[[ "$serial" =~ ^emulator-[0-9]+$ ]] || { echo "Refusing non-emulator serial"; exit 1; }
[[ "${GITHUB_ACTIONS:-}" == true || "${DISPOSABLE_EMULATOR:-}" == yes ]] ||
  { echo "Local runs require DISPOSABLE_EMULATOR=yes"; exit 1; }
command -v timeout >/dev/null || { echo "GNU timeout is required"; exit 1; }

# Every operation, including diagnostics on a dead transport, has a deadline.
run_adb() { timeout -k 5s 90s adb -s "$serial" "$@"; }
probe() { timeout -k 2s 6s adb -s "$serial" "$@"; }
prop() { probe shell getprop "$1" | tr -d '\r'; }
diag=build/device-results
screens=build/ui-review
mkdir -p build
# No stale results, captures or server database from another run.
mkdir "$diag" "$screens"
printf 'case\tresult\tadb_exit\tseconds\n' > "$diag/cases.tsv"
stage=boot
failed=0
capturable=0
reverse=0
diagnose() {
  local dest="$diag/$stage"
  probe get-state > "$dest-state.txt" 2>&1 || return 0
  probe shell dumpsys connectivity | head -c 32768 > "$dest-network.txt" || true
  probe shell ip link show > "$dest-links.txt" || true
  probe shell dumpsys window | grep -E 'mCurrentFocus|mFocusedApp|mInputMethodTarget' > "$dest-window.txt" || true
  if [[ "$stage" != realServerRecoversPendingChanges ]]; then
    probe logcat -d -t 400 -s AndroidRuntime:E ActivityManager:E Watchdog:E TestRunner:E > "$dest-logcat.txt" || true
  fi
  # Prefer the original failure while the activity was still open. A crash
  # or early setup failure may leave only the post-instrumentation screen.
  if [[ "${1:-}" == assertion ]] &&
      probe exec-out run-as "$package" cat "cache/failure-$stage.png" > "$dest-failure.part" &&
      [[ -s "$dest-failure.part" ]] &&
      python scripts/screen_checks.py validate "$dest-failure.part"; then
    mv "$dest-failure.part" "$dest-failure.png"
  else
    probe exec-out screencap -p > "$dest-after-exit.png" || true
  fi
}
finish() {
  local rc=$?
  trap - EXIT
  set +e
  printf 'stage=%s exit=%s\n' "$stage" "$rc" | tee "$diag/outcome.txt"
  if (( rc != 0 && capturable && !failed )); then diagnose; fi
  if (( reverse )); then probe reverse --remove tcp:18731 || echo "Failed to remove test reverse" >&2; fi
  if [[ -n "${api_pid:-}" ]]; then kill "$api_pid"; wait "$api_pid"; fi
  exit "$rc"
}
trap finish EXIT
# Android's boot property may precede the package manager on a cold boot.
ready=0
deadline=$((SECONDS+90))
while ((SECONDS < deadline)); do
  if [[ "$(prop sys.boot_completed)" == 1 ]] && probe shell pm path android | grep -q '^package:'; then
    ready=1
    break
  fi
  sleep 1
done
(( ready )) || { echo "Boot or package manager timed out"; exit 1; }
[[ "$(prop ro.kernel.qemu)" == 1 || "$(prop ro.boot.qemu)" == 1 ]] ||
  { echo "Refusing non-emulator"; exit 1; }
api_level=$(prop ro.build.version.sdk)
[[ "$api_level" =~ ^(26|35)$ && "$api_level" == "${EXPECTED_API:?Set EXPECTED_API}" ]] ||
  { echo "Unexpected emulator API $api_level"; exit 1; }
installed=$(probe shell pm list packages | tr -d '\r')
[[ "$installed" == *package:android* && "$installed" != *"package:$package"* ]] ||
  { echo "Cannot verify a fresh emulator with no Marqicci packages"; exit 1; }
capturable=1
stage=setup
{
  echo "API $api_level, serial $serial"
  prop ro.build.fingerprint
  probe shell date
  probe shell cat /proc/meminfo | sed -n '1,8p'
} | tee "$diag/environment.txt"
run_adb shell svc power stayon true
run_adb shell input keyevent 82
if [[ "$api_level" == 35 ]]; then
  # Keep the Pixel 6 viewport in dp with fewer software-rendered pixels.
  run_adb shell wm size 720x1600
  run_adb shell wm density 280
fi
run_adb shell wm size >> "$diag/environment.txt"
run_adb shell wm density >> "$diag/environment.txt"
run_adb shell settings put global animator_duration_scale 0
run_adb install app/build/outputs/apk/debug/app-debug.apk
run_adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
if ((api_level >= 33)); then
  run_adb shell pm grant "$package" android.permission.POST_NOTIFICATIONS
fi

run_case() {
  local name=$1 start=$SECONDS output result=0 status=PASS
  local args=(-e requireOffline true)
  stage=$name
  if [[ "$name" == realServerRecoversPendingChanges ]]; then args=(-e apiToken "$APP_TOKEN"); fi
  echo "Running $name"
  output=$(run_adb shell am instrument -w -e class "$package.DeviceChecks#$name" "${args[@]}" \
    "$package.test/androidx.test.runner.AndroidJUnitRunner" 2>&1) || result=$?
  output=${output//$'\r'/}
  if [[ -n "${APP_TOKEN:-}" ]]; then output=${output//"$APP_TOKEN"/REDACTED}; fi
  printf '%s\n' "$output" | tee "$diag/$name.txt"
  if (( result != 0 )) || [[ $(grep -Fxc 'OK (1 test)' <<< "$output") != 1 ]] ||
      grep -Eq 'FAILURES!!!|INSTRUMENTATION_(ABORTED|FAILED)|Process crashed' <<< "$output"; then
    status=FAIL
  fi
  printf '%s\t%s\t%d\t%d\n' "$name" "$status" "$result" "$((SECONDS-start))" >> "$diag/cases.tsv"
  if [[ "$status" == FAIL ]]; then
    echo "Instrumentation $name failed (adb exit $result)"
    failed=1
    if ((result == 0)); then diagnose assertion; else diagnose; fi
    if [[ "$name" == verifyOfflineTransports ]] || (( result != 0 )) ||
        grep -q 'OFFLINE_PRECONDITION' <<< "$output" || [[ "$(probe get-state)" != device ]]; then
      echo "Device or offline precondition failed. Stopping the suite."
      exit 1
    fi
  fi
}

pull_screen() {
  local name=$1 tmp="$screens/$1.png.part"
  if run_adb exec-out run-as "$package" cat "cache/ui-$name.png" > "$tmp" &&
      python scripts/screen_checks.py validate "$tmp"; then
    mv "$tmp" "$screens/$name.png"
  else
    echo "Missing or invalid capture: $name (from $stage)" | tee -a "$diag/capture-errors.txt"
    failed=1
  fi
}

stage=isolation
# Oreo needs the system broadcast and explicit link shutdown. On Android 15,
# airplane mode prevents a late virtual modem registration undoing svc data.
if [[ "$api_level" == 26 ]]; then
  run_adb root
  run_adb wait-for-device
  run_adb shell settings put global airplane_mode_radios cell,bluetooth,wifi,nfc,wimax
  run_adb shell settings put global airplane_mode_on 1
  run_adb shell am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true
else
  run_adb shell cmd connectivity airplane-mode enable
fi
run_adb emu gsm data unregistered
if [[ "$api_level" == 26 ]]; then
  for interface in wlan0 eth0 rmnet0; do
    if probe shell ip link show "$interface" >/dev/null 2>&1; then
      run_adb shell ip link set "$interface" down
    fi
  done
fi
for radio in wifi data; do
  run_adb shell svc "$radio" disable
done
[[ "$(probe shell settings get global airplane_mode_on | tr -d '\r')" == 1 ]] ||
  { echo "Airplane mode is off"; exit 1; }
run_case verifyOfflineTransports
run_case captureScreens
for screen in today schedule brief journal focus; do
  pull_screen "$screen"
done
run_adb shell cmd uimode night yes
run_adb shell settings put system font_scale 1.5
run_adb shell am force-stop "$package"
run_case largerDarkToday
pull_screen dark-large
run_adb shell cmd uimode night no
run_adb shell settings put system font_scale 1.0
run_adb shell am force-stop "$package"
run_case scheduleAndHourlyDisclosure
run_case forecastInputCoverage
run_case thresholdJumpsAndLegacyDaylight
pull_screen rain
run_case notebookHistoryAndSavedResearch
for screen in reference week; do
  pull_screen "$screen"
done
run_adb shell settings put global animator_duration_scale 1
run_adb shell am force-stop "$package"
run_case forecastPlaybackAndPause
pull_screen forecast
run_adb shell settings put global animator_duration_scale 0
run_adb shell am force-stop "$package"
run_case stepBetweenAgendaItems
run_case customizeAndReadCachedForecast
run_case invalidForecastCacheSurvivesOffline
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
  pull_screen "$screen"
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
stage=preview
run_adb install app/build/outputs/apk/preview/app-preview.apk
run_adb shell pm path "$package.preview"
run_adb shell pm path "$package"
launch=$(run_adb shell am start -W -n "$package.preview/$package.MainActivity")
printf '%s\n' "$launch" | tee "$diag/preview.txt"
grep -q '^Status: ok' <<< "$launch" || { echo "Preview launch failed"; exit 1; }

# ADB forwards loopback even while the emulator's radios are off.
stage=server
export APP_TOKEN
APP_TOKEN=$(python -c 'import secrets; print(secrets.token_hex(18))')
if [[ "${GITHUB_ACTIONS:-}" == true ]]; then echo "::add-mask::$APP_TOKEN"; fi
export DB_PATH="$PWD/build/connected-test.sqlite"
[[ ! -e "$DB_PATH" ]] || { echo "Existing test DB"; exit 1; }
PYTHONPATH=server python scripts/connected_api.py >build/connected-api.log 2>&1 &
api_pid=$!
curl --retry 20 --retry-delay 1 --retry-connrefused --retry-max-time 30 --max-time 5 --fail --silent --show-error \
  -H "Authorization: Bearer $APP_TOKEN" http://127.0.0.1:18731/v1/preferences >/dev/null
run_adb reverse tcp:18731 tcp:18731
reverse=1
run_case realServerRecoversPendingChanges
pull_screen lookup
stage=summary
python scripts/screen_checks.py complete "$screens" || failed=1
cat "$diag/cases.tsv"
exit "$failed"
