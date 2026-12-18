#!/usr/bin/env python3
"""Wait for services, not just the boot flag, on an explicitly isolated emulator."""
import os
from pathlib import Path
import re
import subprocess
import sys
import time


def check_guest_ui(adb, serial, port, report, launcher="com.android.launcher3"):
    """An empty emulator must foreground its own Settings before app tests."""
    if launcher not in {"com.android.launcher3", "com.google.android.apps.nexuslauncher"}:
        raise ValueError("Expected a supported stock launcher for the selected system image")
    launcher_window = re.compile(r"\b" + re.escape(launcher) + "/")
    target = [adb, "-P", str(port), "-s", serial, "shell"]

    def query(label, *command):
        try:
            result = subprocess.run(target + list(command), capture_output=True,
                                    text=True, timeout=20, check=False)
            output = result.stdout + result.stderr
            code = result.returncode
        except subprocess.TimeoutExpired:
            output, code = "ADB command timed out", 124
        with report.open("a", encoding="utf-8") as log:
            log.write(f"{label} (exit {code}):\n{output}\n")
        return code, output

    for label, command in (
        ("Keep display awake", ("svc", "power", "stayon", "true")),
        ("Wake disposable display", ("input", "keyevent", "KEYCODE_WAKEUP")),
        ("Dismiss stock emulator keyguard", ("wm", "dismiss-keyguard")),
    ):
        query(label, *command)
    # Boot services can be ready before first-run setup gives the launcher a
    # window. Launching Settings during that transition can be preempted.
    def focused_windows():
        _, windows = query("Focused window", "dumpsys", "window")
        focus = re.findall(r"^\s*mCurrentFocus=(.*)$", windows, re.MULTILINE)
        if any(re.search(r"Application Not Responding: com\.android\.systemui(?:[}\s]|$)", line)
               for line in focus):
            raise RuntimeError("Android guest failure before APK install: SystemUI ANR owns the window")
        return focus

    deadline = time.monotonic() + 90
    while time.monotonic() < deadline:
        if any(launcher_window.search(line) for line in focused_windows()):
            break
        time.sleep(2)
    else:
        raise RuntimeError("Android guest UI preflight did not reach the stock launcher after setup")

    code, _ = query("Resolve platform Settings", "cmd", "package", "resolve-activity",
                    "--brief", "-a", "android.settings.SETTINGS")
    if code:
        raise RuntimeError("Android guest UI preflight could not resolve platform Settings")
    code, launch = query("Launch platform Settings", "am", "start", "-W",
                         "-a", "android.settings.SETTINGS")
    deadline = time.monotonic() + 18
    while time.monotonic() < deadline:
        focus = focused_windows()
        if code == 0 and re.search(r"^Status: ok\s*$", launch, re.MULTILINE) and any(
            re.search(r"\bcom\.android\.settings/", line) for line in focus
        ):
            home_code, _ = query("Return to launcher", "input", "keyevent", "KEYCODE_HOME")
            if home_code:
                raise RuntimeError("Android guest UI preflight could not return to the launcher")
            return
        # A timed-out or rejected launch cannot become a valid neutral control.
        if code != 0 or not re.search(r"^Status: ok\s*$", launch, re.MULTILINE):
            break
        time.sleep(1)
    raise RuntimeError("Android guest UI preflight failed: platform Settings did not own the window")


def wait_ready(adb, serial, port, timeout, emulator_pid=None):
    deadline = time.monotonic() + timeout
    stable = 0
    stable_pid = None
    last_state = None
    def query(*command):
        try:
            result = subprocess.run([adb, "-P", str(port), "-s", serial, "shell", *command],
                                    capture_output=True, text=True, timeout=5, check=False)
            return result.stdout.strip() if result.returncode == 0 else ""
        except subprocess.TimeoutExpired:
            return ""

    while time.monotonic() < deadline:
        if emulator_pid is not None:
            try:
                os.kill(emulator_pid, 0)
            except ProcessLookupError:
                raise RuntimeError("The test emulator exited before its services became ready")
        values = [query("getprop", "ro.kernel.qemu"), query("getprop", "sys.boot_completed")]
        # Do not load system_server with Binder traffic while Android is cold-booting.
        if values == ["1", "1"]:
            values.extend(query(*command) for command in (
                ("pidof", "system_server"), ("cmd", "package", "path", "android"),
                ("am", "get-current-user"), ("dumpsys", "activity", "-a", "processes"),
                ("pidof", "system_server")))
        else:
            values.extend([""] * 5)
        # Binder services can be published before SystemServer finishes startup.
        # sys.boot_completed can also remain set across a system_server restart.
        flags = dict(re.findall(r"\b(mProcessesReady|mSystemReady|mBooted|mBooting)=(true|false)\b", values[5]))
        booted = flags == dict(mProcessesReady="true", mSystemReady="true", mBooted="true", mBooting="false")
        pid = values[2] if values[2].isdigit() and int(values[2]) > 0 and values[2] == values[6] else None
        state = (values[0] == "1", values[1] == "1", values[3].startswith("package:"), values[4].isdigit(), booted, pid)
        if state != last_state:
            print("Emulator readiness (emulated, boot, package, activity, system-ready, stable-pid):", state, flush=True)
            last_state = state
        stable = (stable + 1 if pid == stable_pid else 1) if all(state) else 0
        stable_pid = pid if all(state) else None
        if stable >= 2:
            return
        time.sleep(2)
    raise RuntimeError("Timed out waiting for stable Android package and activity services")


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3):
        raise SystemExit("Usage: wait-android-ready.py emulator-PORT [UI-report-path]")
    serial = sys.argv[1]
    if os.environ.get("WEAVE_ISOLATED_EMULATOR") != "1" or not serial.startswith("emulator-"):
        raise SystemExit("Readiness checks require explicit opt-in to an isolated emulator")
    adb = str(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / "adb")
    port = int(os.environ.get("WEAVE_TEST_ADB_PORT", "5037"))
    wait_ready(adb, serial, port, int(os.environ.get("WEAVE_TEST_BOOT_TIMEOUT", "180")),
               int(os.environ["WEAVE_TEST_EMULATOR_PID"]) if "WEAVE_TEST_EMULATOR_PID" in os.environ else None)
    if len(sys.argv) == 3:
        check_guest_ui(adb, serial, port, Path(sys.argv[2]),
                       os.environ.get("WEAVE_TEST_STOCK_LAUNCHER", "com.android.launcher3"))
