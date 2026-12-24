"""Host-side checks for the Android harness. No connected device is required."""
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[1]
HARNESS = ROOT / "scripts/device-checks.sh"
CHECKS = ROOT / "app/src/androidTest/java/ma/marqicci/daybook/DeviceChecks.kt"
PACKAGE = "ma.marqicci.daybook"


class DeviceCheckCoverage(unittest.TestCase):
    def test_every_instrumentation_test_runs_once(self):
        methods = re.findall(r"^\s*@Test\s+fun\s+(\w+)\(", CHECKS.read_text(encoding="utf-8"), re.M)
        cases = re.findall(r"^run_case\s+(\w+)\b", HARNESS.read_text(encoding="utf-8"), re.M)
        self.assertIn("verifyOfflineTransports", methods)
        self.assertIn("invalidForecastCacheSurvivesOffline", methods)
        self.assertEqual(len(set(cases)), len(cases))
        self.assertCountEqual(methods, cases)

    def test_process_restart_pairs_remain_intact(self):
        script = HARNESS.read_text(encoding="utf-8")
        for write, read in (
            ("writeOffline", "readAfterForceStop"),
            ("createProjectSessionOffline", "resumeAndCompleteAfterRestart"),
            ("resumeEditionAfterRestart", "reopenBriefAfterProcessStop"),
        ):
            with self.subTest(write=write, read=read):
                self.assertRegex(
                    script,
                    rf'(?m)^run_case {write}\s+run_adb shell am force-stop "\$package"\s+run_case {read}$',
                )


# AndroidJUnitRunner can report test failures while adb itself exits successfully.
ADB = r"""#!/usr/bin/env bash
echo "$*" >> calls.txt
[[ "$1" == -s && "$2" == emulator-5554 ]] || exit 91
shift 2
case "$*" in
  get-state) echo device ;;
  'shell getprop ro.kernel.qemu'|'shell getprop sys.boot_completed') echo 1 ;;
  'shell getprop ro.build.version.sdk') echo 35 ;;
  'shell pm path android') echo package:/system/framework/framework-res.apk ;;
  'shell pm list packages'*)
    echo package:android
    if [[ -n "$INSTALLED" ]]; then echo "package:$INSTALLED"; fi ;;
  'shell cmd connectivity airplane-mode') echo enabled ;;
  'shell settings get global airplane_mode_on') echo 1 ;;
  'shell am instrument '*)
    if [[ "$DISCONNECT" == yes ]]; then
      echo 'OK (1 test)'
      if [[ "$*" != *'#verifyOfflineTransports '* ]]; then exit 255; fi
    else
      echo 'FAILURES!!!'
    fi ;;
esac
"""


class DeviceCheckGuards(unittest.TestCase):
    def run_harness(self, serial="emulator-5554", installed="", disconnect=False):
        bash = shutil.which("bash") if os.name != "nt" else r"C:\Program Files\Git\bin\bash.exe"
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "scripts").mkdir()
            (root / "scripts/device-checks.sh").write_bytes(HARNESS.read_bytes().replace(b"\r\n", b"\n"))
            (root / "bin").mkdir()
            for command, stub in (("adb", ADB), ("curl", "#!/usr/bin/env bash\nexit 92\n")):
                path = root / "bin" / command
                path.write_bytes(stub.encode())
                path.chmod(0o755)
            result = subprocess.run(
                [bash, "-c", 'export PATH="$PWD/bin:/usr/bin:/bin"; exec bash scripts/device-checks.sh'],
                cwd=root, env=dict(os.environ, ANDROID_SERIAL=serial, EXPECTED_API="35",
                                   GITHUB_ACTIONS="true", INSTALLED=installed,
                                   DISCONNECT="yes" if disconnect else "no"),
                stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=30,
            )
            log = root / "calls.txt"
            calls = log.read_text().splitlines() if log.exists() else []
            self.assertNotEqual(result.returncode, 0, result.stdout)
            for call in calls:
                self.assertTrue(call.startswith("-s emulator-5554 "), call)
            if any("am instrument" in line for line in calls):
                results = root / "build/device-results"
                failed = "captureScreens" if disconnect else "verifyOfflineTransports"
                rows = (results / "cases.tsv").read_text().splitlines()[1:]
                expected = [["verifyOfflineTransports", "PASS", "0"]] if disconnect else []
                expected.append([failed, "FAIL", "255" if disconnect else "0"])
                self.assertEqual([row.split("\t")[:3] for row in rows], expected)
                self.assertEqual((results / "outcome.txt").read_text().strip(), f"stage={failed} exit=1")
                self.assertTrue((results / f"{failed}-state.txt").exists())
            return calls, result.stdout

    def test_rejects_physical_serial_before_adb(self):
        calls, output = self.run_harness(serial="physical-phone")
        self.assertEqual(calls, [], output)
        self.assertIn("Refusing non-emulator serial", output)

    def test_existing_app_is_never_overwritten(self):
        for existing in (PACKAGE, PACKAGE + ".test", PACKAGE + ".preview"):
            with self.subTest(existing=existing):
                calls, output = self.run_harness(installed=existing)
                self.assertTrue(any("pm list packages" in line for line in calls), output)
                self.assertIn("Cannot verify a fresh emulator with no Marqicci packages", output)
                self.assertNotRegex(
                    "\n".join(calls), r"\b(install|uninstall|clear|stayon|disable|put|instrument)\b"
                )

    def test_offline_failure_stops_even_when_adb_exits_zero(self):
        calls, output = self.run_harness()
        launches = [line for line in calls if "am instrument" in line]
        self.assertEqual(len(launches), 1, output)
        self.assertIn("DeviceChecks#verifyOfflineTransports ", launches[0])
        self.assertIn("-e requireOffline true", launches[0])
        self.assertIn("FAILURES!!!", output)
        self.assertIn("offline precondition failed", output.lower())
        self.assertTrue(any("cat cache/failure-verifyOfflineTransports.png" in line for line in calls))

    def test_adb_disconnect_stops_even_if_output_looks_successful(self):
        calls, output = self.run_harness(disconnect=True)
        launches = [line for line in calls if "am instrument" in line]
        self.assertEqual(len(launches), 2, output)
        self.assertIn("DeviceChecks#verifyOfflineTransports ", launches[0])
        self.assertIn("DeviceChecks#captureScreens ", launches[1])
        self.assertIn("Instrumentation captureScreens failed (adb exit 255)", output)
        self.assertFalse(any("exec-out run-as" in line for line in calls))


if __name__ == "__main__":
    unittest.main()
