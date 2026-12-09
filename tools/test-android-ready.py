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

    def test_slow_adb_commands_share_the_same_deadline(self):
        elapsed = 0.0
        timeouts = []

        def run(args, *, timeout, **kwargs):
            nonlocal elapsed
            timeouts.append(timeout)
            if len(timeouts) == 1:
                elapsed += 4.5
                return subprocess.CompletedProcess(args, 0, stdout="1", stderr="")
            elapsed += timeout
            raise subprocess.TimeoutExpired(args, timeout)

        with patch.object(readiness.time, "monotonic", side_effect=lambda: elapsed), \
                patch.object(readiness.time, "sleep") as sleep, \
                patch.object(readiness.subprocess, "run", side_effect=run):
            with self.assertRaisesRegex(RuntimeError, "Timed out"):
                readiness.wait_ready("fake-adb", "emulator-5580", 5041, 5)
        self.assertEqual([5, 0.5], timeouts)
        self.assertEqual(5, elapsed)
        sleep.assert_not_called()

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


if __name__ == "__main__":
    unittest.main()
