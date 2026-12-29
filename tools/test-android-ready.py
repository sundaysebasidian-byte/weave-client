#!/usr/bin/env python3
"""Regression coverage for slow or unstable disposable-emulator startup."""
import importlib.util
from pathlib import Path
import subprocess
import sys
import unittest
from unittest.mock import patch

sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("readiness", Path(__file__).with_name("wait-android-ready.py"))
readiness = importlib.util.module_from_spec(spec)
spec.loader.exec_module(readiness)


class ReadinessTests(unittest.TestCase):
    ready = ("1", "1", "2248", "package:/system/framework/framework-res.apk", "0",
             "mProcessesReady=true mSystemReady=true mBooted=true mBooting=false", "2248")

    def run_states(self, states, timeout=30, pid=None):
        elapsed = 0
        calls = []

        def sleep(seconds):
            nonlocal elapsed
            elapsed += seconds

        def run(args, **kwargs):
            commands = (
                ("getprop", "ro.kernel.qemu"), ("getprop", "sys.boot_completed"),
                ("pidof", "system_server"), ("cmd", "package", "path", "android"),
                ("am", "get-current-user"), ("dumpsys", "activity", "-a", "processes"),
                ("pidof", "system_server"),
            )
            round_index = elapsed // 2
            state = states[min(round_index, len(states) - 1)]
            start = next((i for i in range(len(calls) - 1, -1, -1)
                          if tuple(calls[i][6:]) == commands[0]), -1)
            command_index = 0 if tuple(args[6:]) == commands[0] else len(calls) - start
            calls.append(args)
            self.assertEqual(commands[command_index], tuple(args[6:]))
            if state[:2] != ("1", "1"):
                self.assertLess(command_index, 2, "cold-boot poll must not call into Android services")
            value = state[command_index]
            if isinstance(value, Exception):
                raise value
            return subprocess.CompletedProcess(args, 0, stdout=value, stderr="")

        with patch.object(readiness.time, "monotonic", side_effect=lambda: elapsed), \
                patch.object(readiness.time, "sleep", side_effect=sleep), \
                patch.object(readiness.subprocess, "run", side_effect=run):
            readiness.wait_ready("test-adb", "emulator-5580", 5041, timeout, pid)
        self.assertTrue(all(call[:5] == ["test-adb", "-P", "5041", "-s", "emulator-5580"] for call in calls))
        return sum(tuple(call[6:]) == ("getprop", "ro.kernel.qemu") for call in calls)

    def test_boot_flag_does_not_replace_package_and_activity_services(self):
        ready = self.ready
        self.assertEqual(4, self.run_states([(*ready[:3], "", "", *ready[5:]),
                                             (*ready[:4], "", *ready[5:]), ready, ready]))

    def test_transient_failure_resets_stable_samples(self):
        ready = self.ready
        timeout = subprocess.TimeoutExpired("test-adb", 5)
        self.assertEqual(4, self.run_states([ready, (*ready[:3], timeout, *ready[4:]), ready, ready]))

    def test_restarted_system_server_resets_stable_samples(self):
        ready = self.ready
        restarted = (*ready[:2], "3348", *ready[3:6], "3348")
        self.assertEqual(3, self.run_states([ready, restarted, restarted]))

    def test_restart_during_sample_and_incomplete_dump_cannot_confirm_readiness(self):
        ready = self.ready
        self.assertEqual(5, self.run_states([(*ready[:6], "3348"),
            (*ready[:5], "mBooted=true", ready[6]), (*ready[:5], "", ready[6]), ready, ready]))

    def test_cold_boot_never_queries_binder_and_resets_after_restart(self):
        cold = ("1", "0", "", "", "", "", "")
        not_emulator = ("0", "1", "", "", "", "", "")
        self.assertEqual(6, self.run_states([
            not_emulator, cold, self.ready, cold, self.ready, self.ready,
        ]))

    def test_missing_services_fail_with_bounded_wait(self):
        with self.assertRaisesRegex(RuntimeError, "Timed out"):
            self.run_states([("1", "1", "", "", "", "", "")], timeout=6)

    def test_exited_emulator_fails_immediately(self):
        with patch.object(readiness.os, "kill", side_effect=ProcessLookupError), \
                self.assertRaisesRegex(RuntimeError, "emulator exited"):
            self.run_states([], pid=123)

    def test_published_services_during_system_server_startup_are_not_ready(self):
        elapsed = 0

        def sleep(seconds):
            nonlocal elapsed
            elapsed += seconds

        def run(args, **kwargs):
            command = tuple(args[6:])
            values = {
                ("getprop", "ro.kernel.qemu"): "1",
                ("getprop", "sys.boot_completed"): "1",
                ("cmd", "package", "path", "android"): "package:/system/framework/framework-res.apk",
                ("am", "get-current-user"): "0",
                ("pidof", "system_server"): "2248",
                ("dumpsys", "activity", "-a", "processes"):
                    "mProcessesReady=false mSystemReady=false mBooted=false mBooting=true",
            }
            return subprocess.CompletedProcess(args, 0, stdout=values[command], stderr="")

        with patch.object(readiness.time, "monotonic", side_effect=lambda: elapsed), \
                patch.object(readiness.time, "sleep", side_effect=sleep), \
                patch.object(readiness.subprocess, "run", side_effect=run), \
                self.assertRaisesRegex(RuntimeError, "Timed out"):
            readiness.wait_ready("test-adb", "emulator-5580", 5041, 6)


class NeutralSettingsTests(unittest.TestCase):
    component = "com.android.settings/.homepage.SettingsHomepageActivity"
    resolved = "priority=1 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=true\n" + component + "\n"
    launch = "Starting: Intent { act=android.settings.SETTINGS cmp=" + component + " }\n"
    # Exact relevant lines from official raw 52498901868/18134504628.
    launcher = (
        "  mCurrentFocus=Window{4a35cc0 u0 com.google.android.apps.nexuslauncher/com.google.android.apps.nexuslauncher.NexusLauncherActivity}\n"
        "  mFocusedApp=ActivityRecord{254232193 u0 com.google.android.apps.nexuslauncher/.NexusLauncherActivity t6}\n")
    not_drawn_actual = (
        "  mCurrentFocus=null\n"
        "  mFocusedApp=ActivityRecord{231115964 u0 com.android.settings/.homepage.SettingsHomepageActivity t7}\n")
    # Positive draw/resume are deliberately closed synthetic controls, not
    # claimed device evidence. Reuse exact actual resolved task identity.
    drawn = not_drawn_actual.replace("mCurrentFocus=null",
        "mCurrentFocus=Window{6e2a04 u0 com.android.settings/com.android.settings.homepage.SettingsHomepageActivity}")
    resumed = "topResumedActivity=ActivityRecord{231115964 u0 com.android.settings/.homepage.SettingsHomepageActivity t7}\n"

    def run_ui(self, windows, resumed=None, launch=None, launch_status=0, resolve=None, server_change=False, expect_error=None):
        import tempfile
        elapsed=0
        phase="launcher"
        calls=[]
        windows=list(windows)
        activities=list(resumed if resumed is not None else [self.resumed])
        def sleep(seconds):
            nonlocal elapsed
            elapsed+=seconds
        def run(args, **kw):
            nonlocal phase
            command=tuple(args[6:])
            calls.append(command)
            self.assertEqual(args[:6],["test-adb","-P","5041","-s","emulator-5580","shell"])
            if command in (("svc","power","stayon","true"),("input","keyevent","KEYCODE_WAKEUP"),("wm","dismiss-keyguard")):
                return subprocess.CompletedProcess(args,0,"","")
            if command==("pidof","system_server"):
                value="704" if server_change and phase=="settings" else "703"
                return subprocess.CompletedProcess(args,0,value,"")
            if command==("am","get-current-user"):
                return subprocess.CompletedProcess(args,0,"0","")
            if command==("dumpsys","window"):
                value=self.launcher if phase in ("launcher","home") else (windows.pop(0) if len(windows)>1 else windows[0])
                return subprocess.CompletedProcess(args,0,value,"")
            if command==("cmd","package","resolve-activity","--brief","-a","android.settings.SETTINGS"):
                return subprocess.CompletedProcess(args,0,self.resolved if resolve is None else resolve,"")
            if command[:2]==("am","start"):
                self.assertEqual(command,("am","start","-a","android.settings.SETTINGS","-n",self.component))
                phase="settings"
                return subprocess.CompletedProcess(args,launch_status,self.launch if launch is None else launch,"")
            if command==("dumpsys","activity","activities"):
                value=activities.pop(0) if len(activities)>1 else activities[0]
                return subprocess.CompletedProcess(args,0,value,"")
            if command==("input","keyevent","KEYCODE_HOME"):
                phase="home"
                return subprocess.CompletedProcess(args,0,"","")
            self.fail(f"unexpected closed command {command}")
        with tempfile.TemporaryDirectory() as d, \
                patch.object(readiness.time,"monotonic",side_effect=lambda:elapsed), \
                patch.object(readiness.time,"sleep",side_effect=sleep), \
                patch.object(readiness.subprocess,"run",side_effect=run):
            report=Path(d)/"neutral.txt"
            if expect_error:
                with self.assertRaisesRegex(RuntimeError,expect_error):
                    readiness.check_guest_ui("test-adb","emulator-5580",5041,report,
                                             "com.google.android.apps.nexuslauncher")
                self.assertNotIn("NEUTRAL_SETTINGS_ACTUAL_FOCUS_AND_RESUME",report.read_text())
            else:
                readiness.check_guest_ui("test-adb","emulator-5580",5041,report,
                                         "com.google.android.apps.nexuslauncher")
                self.assertIn("NEUTRAL_SETTINGS_ACTUAL_FOCUS_AND_RESUME",report.read_text())
                self.assertEqual(calls.count(("input","keyevent","KEYCODE_HOME")),1)
        self.assertLessEqual(elapsed,90+45+30)
        self.assertLessEqual(sum(c[:2]==("am","start") for c in calls),1)
        return calls

    def test_one_dispatch_and_actual_null_to_two_stable_draws(self):
        calls=self.run_ui([self.not_drawn_actual,self.drawn,self.drawn])
        self.assertEqual(sum(c==("dumpsys","activity","activities") for c in calls),3)

    def test_actual_null_window_with_focused_activity_never_admitted(self):
        self.assertIsNone(readiness.settings_drawn_identity(self.not_drawn_actual,self.resumed,self.component,"0"))
        calls=self.run_ui([self.not_drawn_actual],expect_error="identity not stable")
        self.assertNotIn(("input","keyevent","KEYCODE_HOME"),calls)

    def test_timed_out_dispatch_never_admitted_even_if_drawn(self):
        calls=self.run_ui([self.drawn],launch="ADB command timed out",launch_status=124,expect_error="dispatch failed")
        self.assertNotIn(("dumpsys","activity","activities"),calls)

    def test_bad_resolver_or_dispatch(self):
        for bad in ("com.example/.Malicious\n", self.resolved+self.component+"\n", "No activity found"):
            calls=self.run_ui([self.drawn],resolve=bad,expect_error="resolve exact")
            self.assertFalse(any(c[:2]==("am","start") for c in calls))
        for bad in ("", "Starting: Intent { act=android.settings.SETTINGS cmp=com.other/.Fake }\n",
                    self.launch+"Error: Activity not started\n", self.launch+"Warning: Activity not started\n"):
            self.run_ui([self.drawn],launch=bad,expect_error="dispatch failed")

    def test_wrong_resumed_task_user_or_token_cannot_pass(self):
        for bad in (self.resumed.replace("t7","t8"), self.resumed.replace("u0","u10"),
                    self.resumed.replace("231115964","other"), "", self.resumed+self.resumed.replace("t7","t8")):
            self.run_ui([self.drawn],[bad],expect_error="identity not stable")

    def test_transient_wrong_window_resets_pair(self):
        bad=self.drawn.replace("mCurrentFocus=Window{6e2a04 u0 com.android.settings/com.android.settings.homepage.SettingsHomepageActivity}",
                               "mCurrentFocus=null")
        calls=self.run_ui([self.drawn,bad,self.drawn,self.drawn])
        self.assertEqual(sum(c==("dumpsys","activity","activities") for c in calls),4)

    def test_real_system_server_change_and_anr_denied(self):
        self.run_ui([self.drawn],server_change=True,expect_error="system server or current user changed")
        self.run_ui(["mCurrentFocus=Window{aa u0 Application Not Responding: com.android.systemui}\n"],
                    expect_error="ANR owns")


if __name__ == "__main__":
    unittest.main()
