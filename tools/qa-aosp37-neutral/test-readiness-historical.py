"""Historical emulator-only neutral UI cases against the exact current query contract.
No Android device; the fixtures reply to individual named commands, not a permissive
position-only sequence that silently changes meaning when readiness gains a query.
"""
import importlib.util
from pathlib import Path
from subprocess import CompletedProcess, TimeoutExpired
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location(
    "wait_android_ready", Path(__file__).with_name("readiness.py"))
ready = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ready)

LAUNCHER = "  mCurrentFocus=Window{abc u0 com.android.launcher3/.QuickstepLauncher}\n"
GOOGLE_LAUNCHER = "  mCurrentFocus=Window{abc u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity}\n"
SETUP = "  mCurrentFocus=null\n  mFocusedApp=ActivityRecord{abc u0 com.android.sdksetup/.DefaultActivity t7}\n"
COMPONENT = "com.android.settings/.Settings"
RESOLVED = COMPONENT + "\n"
STARTED = "Starting: Intent { act=android.settings.SETTINGS cmp=" + COMPONENT + " }\n"
SETTINGS = ("  mCurrentFocus=Window{abc u0 com.android.settings/com.android.settings.Settings}\n"
            "  mFocusedApp=ActivityRecord{selected u0 com.android.settings/.Settings t8}\n")
RESUMED = "topResumedActivity=ActivityRecord{selected u0 com.android.settings/.Settings t8}\n"
SYSTEM_UI_ANR = (
    "  mCurrentFocus=Window{7c93f98 u0 Application Not Responding: com.android.systemui}\n"
    "  mFocusedApp=ActivityRecord{266720475 u0 com.android.settings/.Settings t8}\n"
)
DISPATCH = ("am", "start", "-a", "android.settings.SETTINGS", "-n", COMPONENT)
WINDOW = ("dumpsys", "window")
ACTIVITIES = ("dumpsys", "activity", "activities")
HOME = ("input", "keyevent", "KEYCODE_HOME")
RESOLVE = ("cmd", "package", "resolve-activity", "--brief", "-a", "android.settings.SETTINGS")
TERMINAL = "NEUTRAL_SETTINGS_ACTUAL_FOCUS_AND_RESUME_TWO_SAME_TASK_SAMPLES_AND_LAUNCHER_RETURN"


class GuestUiTest(unittest.TestCase):
    def setUp(self):
        tmp = TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.report = Path(tmp.name) / "guest.txt"

    def run_ui(self, *, before_settings=None, windows=None, activities=None,
               dispatch=STARTED, home=None, after_home=None,
               launcher="com.android.launcher3", initial_identity=("703", "0"),
               later_identity=None):
        selected_launcher = GOOGLE_LAUNCHER if launcher == "com.google.android.apps.nexuslauncher" else LAUNCHER
        initial = list(before_settings if before_settings is not None else [selected_launcher])
        drawn = list(windows if windows is not None else [SETTINGS])
        resumed = list(activities if activities is not None else [RESUMED])
        returned = list(after_home if after_home is not None else [selected_launcher])
        elapsed = 0
        phase = "initial"
        dispatched = False
        returned_home = False
        self.calls = []
        self.elapsed = 0

        def sleep(seconds):
            nonlocal elapsed
            self.assertGreaterEqual(seconds, 0)
            elapsed += seconds

        def next_reply(values):
            self.assertTrue(values, "fixture omitted a real named query")
            return values.pop(0) if len(values) > 1 else values[0]

        def reply(value):
            if isinstance(value, Exception):
                raise value
            return value if isinstance(value, CompletedProcess) else self.result(value)

        def run(args, **kwargs):
            nonlocal phase, dispatched, returned_home
            self.assertEqual(args[:6], ["adb", "-P", "5041", "-s", "emulator-5580", "shell"])
            self.assertGreater(kwargs["timeout"], 0)
            self.assertLessEqual(kwargs["timeout"], 20)
            command = tuple(args[6:])
            self.calls.append(command)
            if command in (("svc","power","stayon","true"), ("input","keyevent","KEYCODE_WAKEUP"),
                           ("wm","dismiss-keyguard")):
                self.assertEqual(phase, "initial")
                return self.result("")
            if command == ("pidof", "system_server"):
                owner = initial_identity if phase == "initial" or later_identity is None else later_identity
                return reply(owner[0])
            if command == ("am", "get-current-user"):
                owner = initial_identity if phase == "initial" or later_identity is None else later_identity
                return reply(owner[1])
            if command == WINDOW:
                return reply(next_reply(initial if phase == "initial" else returned if phase == "home" else drawn))
            if command == RESOLVE:
                self.assertEqual(phase, "initial")
                return self.result(RESOLVED)
            if command[:2] == ("am", "start"):
                self.assertEqual(command, DISPATCH)
                self.assertEqual(phase, "initial")
                self.assertFalse(dispatched, "only one explicit nonblocking launch")
                dispatched = True
                phase = "settings"
                return reply(dispatch)
            if command == ACTIVITIES:
                self.assertEqual(phase, "settings")
                return reply(next_reply(resumed))
            if command == HOME:
                self.assertEqual(phase, "settings")
                self.assertFalse(returned_home)
                returned_home = True
                phase = "home"
                return reply("" if home is None else home)
            self.fail("unexpected emulator command: " + repr(command))

        try:
            with patch.object(ready.subprocess, "run", side_effect=run), \
                 patch.object(ready.time, "monotonic", side_effect=lambda: elapsed), \
                 patch.object(ready.time, "sleep", side_effect=sleep):
                ready.check_guest_ui("adb", "emulator-5580", 5041, self.report, launcher=launcher)
        finally:
            self.elapsed = elapsed
            self.assertLessEqual(elapsed, 90 + 45 + 30)
            self.assertLessEqual(self.calls.count(DISPATCH), 1)
            self.assertLessEqual(self.calls.count(HOME), 1)

    @staticmethod
    def result(output, code=0):
        return CompletedProcess([], code, output, "")

    def log(self):
        return self.report.read_text()

    def assert_not_admitted(self):
        self.assertNotIn(TERMINAL, self.log())

    def test_healthy_guest_ignores_unfocused_historical_dialog(self):
        stale = "  Window #5: Window{old u0 Application Not Responding: com.android.systemui}\n"
        self.run_ui(windows=[stale + SETTINGS])
        self.assertIn("Return to launcher (exit 0)", self.log())
        self.assertIn(stale.strip(), self.log())
        self.assertIn(TERMINAL, self.log())
        self.assertEqual(self.calls.count(ACTIVITIES), 2)
        self.assertEqual(self.calls.count(HOME), 1)

    def test_systemui_anr_overrides_an_activity_reported_as_started(self):
        with self.assertRaisesRegex(RuntimeError, "SystemUI ANR owns the window"):
            self.run_ui(windows=[SYSTEM_UI_ANR])
        self.assertIn("com.android.systemui", self.log())
        self.assertIn("Dispatch platform Settings once (exit 0)", self.log())
        self.assertNotIn(HOME, self.calls)
        self.assert_not_admitted()

    def test_timeout_does_not_pass_even_if_settings_claims_focus(self):
        # A drawn Settings fixture is available, but a timed-out dispatch must
        # never be admitted/observed as success merely because it might exist.
        with self.assertRaisesRegex(RuntimeError, "exact Settings dispatch failed"):
            self.run_ui(dispatch=TimeoutExpired("adb", 20), windows=[SETTINGS])
        self.assertIn("Dispatch platform Settings once (exit 124)", self.log())
        self.assertNotIn(ACTIVITIES, self.calls)
        self.assertNotIn(HOME, self.calls)
        self.assert_not_admitted()

    def test_other_dialog_is_not_claimed_as_systemui(self):
        # Accepted dispatch followed by a real different focused ANR is not a
        # SystemUI attribution; it still fails before return or any app install.
        other = "  mCurrentFocus=Window{abc u0 Application Not Responding: com.android.settings}\n"
        with self.assertRaisesRegex(RuntimeError, "ANR owns the window") as caught:
            self.run_ui(windows=[other])
        self.assertNotIn("SystemUI", str(caught.exception))
        self.assertIn(other.strip(), self.log())
        self.assertNotIn(HOME, self.calls)
        self.assert_not_admitted()

    def test_launcher_failure_cannot_leak_a_false_success(self):
        with self.assertRaisesRegex(RuntimeError, "could not return to the launcher"):
            self.run_ui(home=self.result("not connected", 1))
        self.assertEqual(self.calls.count(ACTIVITIES), 2)
        self.assertIn("Return to launcher (exit 1)", self.log())
        self.assert_not_admitted()

    def test_first_run_setup_must_yield_to_a_real_launcher_before_launch(self):
        self.run_ui(before_settings=[SETUP, LAUNCHER])
        log = self.log()
        self.assertLess(log.index("com.android.sdksetup/"), log.index("com.android.launcher3/"))
        self.assertLess(log.index("com.android.launcher3/"), log.index("Dispatch platform Settings"))
        self.assertEqual(self.calls[:self.calls.index(DISPATCH)].count(WINDOW), 3)
        self.assertIn(TERMINAL, log)

    def test_launcher_activity_without_window_does_not_qualify_guest(self):
        no_window = ("  mCurrentFocus=null\n"
                     "  mFocusedApp=ActivityRecord{abc u0 com.android.launcher3/.QuickstepLauncher t8}\n")
        with self.assertRaisesRegex(RuntimeError, "did not reach the stock launcher"):
            self.run_ui(before_settings=[no_window])
        self.assertNotIn(DISPATCH, self.calls)
        self.assertNotIn("Dispatch platform Settings", self.log())
        self.assertEqual(self.elapsed, 90)
        self.assert_not_admitted()

    def test_google_image_requires_its_own_stock_launcher(self):
        self.run_ui(before_settings=[LAUNCHER, GOOGLE_LAUNCHER],
                    launcher="com.google.android.apps.nexuslauncher")
        log = self.log()
        self.assertLess(log.index("com.google.android.apps.nexuslauncher/"),
                        log.index("Dispatch platform Settings"))
        self.assertEqual(self.calls[:self.calls.index(DISPATCH)].count(WINDOW), 3)
        self.assertIn(TERMINAL, log)

    def test_default_image_does_not_accept_google_launcher(self):
        with self.assertRaisesRegex(RuntimeError, "did not reach the stock launcher"):
            self.run_ui(before_settings=[GOOGLE_LAUNCHER])
        self.assertNotIn(DISPATCH, self.calls)
        self.assertNotIn("Dispatch platform Settings", self.log())
        self.assertEqual(self.elapsed, 90)
        self.assert_not_admitted()

    def test_launcher_configuration_cannot_accept_an_arbitrary_package(self):
        with patch.object(ready.subprocess, "run") as run:
            with self.assertRaisesRegex(ValueError, "supported stock launcher"):
                ready.check_guest_ui("adb", "emulator-5580", 5041, self.report,
                                     launcher="com.example.launcher")
        run.assert_not_called()
        self.assertFalse(self.report.exists())

    def test_guest_identity_missing_or_changed_fails_closed(self):
        with self.assertRaisesRegex(RuntimeError, "identity unavailable"):
            self.run_ui(initial_identity=("","0"))
        self.assertNotIn(DISPATCH, self.calls)
        self.assert_not_admitted()
        self.report.unlink()
        with self.assertRaisesRegex(RuntimeError, "system server or current user changed"):
            self.run_ui(later_identity=("703","10"))
        self.assertEqual(self.calls.count(ACTIVITIES), 2)
        self.assertNotIn(HOME, self.calls)
        self.assert_not_admitted()

    def test_return_must_draw_its_own_launcher_twice(self):
        with self.assertRaisesRegex(RuntimeError, "did not reach the stock launcher"):
            self.run_ui(after_home=[GOOGLE_LAUNCHER])
        self.assertEqual(self.calls.count(HOME), 1)
        self.assertEqual(self.calls.count(ACTIVITIES), 2)
        self.assert_not_admitted()

if __name__=="__main__":unittest.main(verbosity=2)
