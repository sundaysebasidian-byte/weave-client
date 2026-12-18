"""Check the emulator-only neutral UI gate without running an Android device."""
import importlib.util
from pathlib import Path
from subprocess import CompletedProcess, TimeoutExpired
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "wait_android_ready", Path(__file__).with_name("wait-android-ready.py"))
ready = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ready)

LAUNCHER = "  mCurrentFocus=Window{abc u0 com.android.launcher3/.QuickstepLauncher}\n"
GOOGLE_LAUNCHER = "  mCurrentFocus=Window{abc u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity}\n"
SETUP = "  mCurrentFocus=null\n  mFocusedApp=ActivityRecord{abc u0 com.android.sdksetup/.DefaultActivity t7}\n"
RESOLVED = "com.android.settings/.Settings\n"
STARTED = "Status: ok\nActivity: com.android.settings/.Settings\n"
SETTINGS = "  mCurrentFocus=Window{abc u0 com.android.settings/com.android.settings.Settings}\n"
SYSTEM_UI_ANR = (
    "  mCurrentFocus=Window{7c93f98 u0 Application Not Responding: com.android.systemui}\n"
    "  mFocusedApp=ActivityRecord{266720475 u0 com.android.settings/.Settings t8}\n"
)


class GuestUiTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.report = Path(tmp.name) / "guest.txt"

    def run_ui(self, steps, before_settings=None, **kwargs):
        startup = [self.result(LAUNCHER)] if before_settings is None else before_settings
        with patch.object(ready.subprocess, "run", side_effect=[self.result("")] * 3 + startup + steps) as run, \
             patch.object(ready.time, "sleep"):
            ready.check_guest_ui("adb", "emulator-5580", 5041, self.report, **kwargs)
        self.assertTrue(all(c.args[0][:6] == [
            "adb", "-P", "5041", "-s", "emulator-5580", "shell"]
            for c in run.call_args_list))

    @staticmethod
    def result(output, code=0):
        return CompletedProcess([], code, output, "")

    def test_healthy_guest_ignores_unfocused_historical_dialog(self):
        stale = "  Window #5: Window{old u0 Application Not Responding: com.android.systemui}\n"
        self.run_ui([self.result(RESOLVED), self.result(STARTED),
                     self.result(stale + SETTINGS), self.result("")])
        self.assertIn("Return to launcher (exit 0)", self.report.read_text())

    def test_systemui_anr_overrides_an_activity_reported_as_started(self):
        with self.assertRaisesRegex(RuntimeError, "SystemUI ANR owns the window"):
            self.run_ui([self.result(RESOLVED), self.result(STARTED), self.result(SYSTEM_UI_ANR)])
        self.assertIn("com.android.systemui", self.report.read_text())

    def test_timeout_does_not_pass_even_if_settings_claims_focus(self):
        with self.assertRaisesRegex(RuntimeError, "Settings did not own the window"):
            self.run_ui([self.result(RESOLVED), TimeoutExpired("adb", 20), self.result(SETTINGS)])
        self.assertIn("Launch platform Settings (exit 124)", self.report.read_text())

    def test_other_dialog_is_not_claimed_as_systemui(self):
        with self.assertRaisesRegex(RuntimeError, "Settings did not own the window"):
            self.run_ui([self.result(RESOLVED), self.result("Status: timeout"), self.result(
                "  mCurrentFocus=Window{abc u0 Application Not Responding: com.android.settings}\n")])

    def test_launcher_failure_cannot_leak_a_false_success(self):
        with self.assertRaisesRegex(RuntimeError, "could not return to the launcher"):
            self.run_ui([self.result(RESOLVED), self.result(STARTED),
                         self.result(SETTINGS), self.result("not connected", 1)])

    def test_first_run_setup_must_yield_to_a_real_launcher_before_launch(self):
        self.run_ui([self.result(RESOLVED), self.result(STARTED),
                     self.result(SETTINGS), self.result("")],
                    before_settings=[self.result(SETUP), self.result(LAUNCHER)])
        log = self.report.read_text()
        self.assertLess(log.index("com.android.sdksetup/"),
                        log.index("com.android.launcher3/"))
        self.assertLess(log.index("com.android.launcher3/"),
                        log.index("Launch platform Settings"))

    def test_launcher_activity_without_window_does_not_qualify_guest(self):
        no_window = ("  mCurrentFocus=null\n"
                     "  mFocusedApp=ActivityRecord{abc u0 com.android.launcher3/.QuickstepLauncher t8}\n")
        with patch.object(ready.time, "monotonic", side_effect=[0, 1, 91]):
            with self.assertRaisesRegex(RuntimeError, "did not reach the stock launcher"):
                self.run_ui([], before_settings=[self.result(no_window)])
        self.assertNotIn("Launch platform Settings", self.report.read_text())

    def test_google_image_requires_its_own_stock_launcher(self):
        self.run_ui([self.result(RESOLVED), self.result(STARTED),
                     self.result(SETTINGS), self.result("")],
                    before_settings=[self.result(LAUNCHER), self.result(GOOGLE_LAUNCHER)],
                    launcher="com.google.android.apps.nexuslauncher")
        log = self.report.read_text()
        self.assertLess(log.index("com.google.android.apps.nexuslauncher/"),
                        log.index("Launch platform Settings"))

    def test_default_image_does_not_accept_google_launcher(self):
        with patch.object(ready.time, "monotonic", side_effect=[0, 1, 91]):
            with self.assertRaisesRegex(RuntimeError, "did not reach the stock launcher"):
                self.run_ui([], before_settings=[self.result(GOOGLE_LAUNCHER)])
        self.assertNotIn("Launch platform Settings", self.report.read_text())

    def test_launcher_configuration_cannot_accept_an_arbitrary_package(self):
        with self.assertRaisesRegex(ValueError, "supported stock launcher"):
            ready.check_guest_ui("adb", "emulator-5580", 5041, self.report,
                                 launcher="com.example.launcher")
