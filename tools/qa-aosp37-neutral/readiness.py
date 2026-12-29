#!/usr/bin/env python3
"""Wait for services, not just the boot flag, on an explicitly isolated emulator."""
import os
from pathlib import Path
import re
import subprocess
import sys
import time


SETTINGS_PACKAGE = "com.android.settings"
_COMPONENT = r"[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+"
_RECORD = r"ActivityRecord\{([^\s}]+)\s+u(\d+)\s+(" + _COMPONENT + r")\s+t(\d+)(?:\s|\})"


def canonical_component(component):
    if not re.fullmatch(_COMPONENT, component):
        return None
    package, activity = component.split("/", 1)
    return package + "/" + (package + activity if activity.startswith(".") else activity)


def resolve_settings_component(output):
    # The package manager resolver may emit priority metadata before the one
    # flattened component. Do not infer the component from a substring.
    matches = [line.strip() for line in output.splitlines() if re.fullmatch(_COMPONENT, line.strip())]
    if len(matches) != 1 or not matches[0].startswith(SETTINGS_PACKAGE + "/"):
        return None
    return matches[0]


def accepted_settings_start(code, output, component):
    if code != 0 or re.search(r"^\s*(?:Error|Warning|Exception|SecurityException)(?:[:\s]|$)",
                             output, re.MULTILINE | re.IGNORECASE):
        return False
    starts = re.findall(r"^Starting:\s+Intent\s+\{([^\n}]*)\}\s*$", output, re.MULTILINE)
    if len(starts) != 1:
        return False
    fields = starts[0].split()
    selected = [part.removeprefix("cmp=") for part in fields if part.startswith("cmp=")]
    return ("act=android.settings.SETTINGS" in fields and len(selected) == 1 and
            canonical_component(selected[0]) == canonical_component(component))


def unique_match(matches):
    return matches[0] if matches and len(set(matches)) == 1 else None


def focused_owner(windows):
    focus = re.findall(r"^\s*mCurrentFocus=(.*)$", windows, re.MULTILINE)
    if any(re.search(r"Application Not Responding: com\.android\.systemui(?:[}\s]|$)", line) for line in focus):
        raise RuntimeError("Android guest failure before APK install: SystemUI ANR owns the window")
    if any(re.search(r"Application Not Responding:", line) for line in focus):
        raise RuntimeError("Android guest failure before APK install: ANR owns the window")
    if len(focus) != 1:
        return None
    m = re.match(r"Window\{[^\s}]+\s+u(\d+)\s+(" + _COMPONENT + r")(?:\s|\})", focus[0])
    return (m.group(1), canonical_component(m.group(2))) if m else None


def record_identity(matches):
    return unique_match([(token, user, canonical_component(component), task)
                         for token, user, component, task in matches])


def settings_drawn_identity(windows, activities, component, user):
    target = canonical_component(component)
    if focused_owner(windows) != (user, target):
        return None
    focused = record_identity(re.findall(r"^\s*mFocusedApp=" + _RECORD, windows, re.MULTILINE))
    top = re.findall(r"^\s*topResumedActivity[=:]\s*" + _RECORD, activities, re.MULTILINE)
    resumed = record_identity(top if top else re.findall(
        r"^\s*mResumedActivity[=:]\s*" + _RECORD, activities, re.MULTILINE))
    if focused is None or resumed != focused or focused[1:3] != (user, target):
        return None
    return focused


def check_guest_ui(adb, serial, port, report, launcher="com.android.launcher3"):
    """Require a real neutral Settings foreground and return on the same isolated guest."""
    if launcher not in {"com.android.launcher3", "com.google.android.apps.nexuslauncher"}:
        raise ValueError("Expected a supported stock launcher for the selected system image")
    target = [adb, "-P", str(port), "-s", serial, "shell"]

    def query(label, *command, deadline=None):
        try:
            budget = 20 if deadline is None else min(20, deadline - time.monotonic())
            if budget <= 0:
                raise subprocess.TimeoutExpired(command, 0)
            result = subprocess.run(target + list(command), capture_output=True,
                                    text=True, timeout=budget, check=False)
            output = result.stdout + result.stderr
            code = result.returncode
        except subprocess.TimeoutExpired:
            output, code = "ADB command timed out", 124
        with report.open("a", encoding="utf-8") as log:
            log.write(f"{label} (exit {code}):\n{output}\n")
        return code, output

    def same_server_user(server, user):
        pcode, pid = query("Verify same system server", "pidof", "system_server")
        ucode, current = query("Verify same guest user", "am", "get-current-user")
        if pcode or ucode or pid.strip() != server or current.strip() != user:
            raise RuntimeError("Android guest system server or current user changed during UI preflight")

    def wait_launcher(limit):
        deadline = time.monotonic() + limit
        stable = 0
        while time.monotonic() < deadline:
            code, windows = query("Stock launcher window", "dumpsys", "window", deadline=deadline)
            own = focused_owner(windows) if code == 0 else None
            valid = own is not None and own[0] == user and own[1].split("/", 1)[0] == launcher
            stable = stable + 1 if valid else 0
            if stable >= 2:
                return
            time.sleep(min(1, max(0, deadline-time.monotonic())))
        raise RuntimeError("Android guest UI preflight did not reach the stock launcher after setup/return")

    for label, command in (
        ("Keep display awake", ("svc", "power", "stayon", "true")),
        ("Wake disposable display", ("input", "keyevent", "KEYCODE_WAKEUP")),
        ("Dismiss stock emulator keyguard", ("wm", "dismiss-keyguard")),
    ):
        query(label, *command)
    pcode, pid = query("Read stable system server", "pidof", "system_server")
    ucode, current = query("Read current guest user", "am", "get-current-user")
    server, user = pid.strip(), current.strip()
    if pcode or ucode or not server.isdigit() or int(server) <= 0 or not user.isdigit():
        raise RuntimeError("Android guest identity unavailable before UI preflight")

    wait_launcher(90)
    code, out = query("Resolve exact platform Settings", "cmd", "package", "resolve-activity",
                      "--brief", "-a", "android.settings.SETTINGS")
    component = resolve_settings_component(out) if code == 0 else None
    if component is None:
        raise RuntimeError("Android guest UI preflight could not resolve exact platform Settings")
    # One nonblocking ActivityManager launch. The old -W wait blocked while
    # ActivityRecord was already focused but no Window existed. Never credit
    # a timed-out/rejected dispatch; independently require actual draw/focus.
    code, launch = query("Dispatch platform Settings once", "am", "start",
                         "-a", "android.settings.SETTINGS", "-n", component)
    if not accepted_settings_start(code, launch, component):
        raise RuntimeError("Android guest UI preflight exact Settings dispatch failed")
    deadline = time.monotonic() + 45
    stable = 0
    prior = None
    while time.monotonic() < deadline:
        wcode, windows = query("Settings focused window", "dumpsys", "window", deadline=deadline)
        # Detect an ANR even where the activity dump cannot confirm a draw.
        if wcode == 0:
            focused_owner(windows)
        acode, activities = query("Settings resumed activity", "dumpsys", "activity", "activities",
                                  deadline=deadline)
        observed = settings_drawn_identity(windows, activities, component, user) if wcode == acode == 0 else None
        stable = (stable + 1 if observed == prior else 1) if observed is not None else 0
        prior = observed
        if stable >= 2 and time.monotonic() <= deadline:
            break
        time.sleep(min(1, max(0, deadline-time.monotonic())))
    else:
        raise RuntimeError("Android guest UI preflight failed: exact Settings focused/resumed identity not stable")
    same_server_user(server, user)
    home_code, _ = query("Return to launcher", "input", "keyevent", "KEYCODE_HOME")
    if home_code:
        raise RuntimeError("Android guest UI preflight could not return to the launcher")
    wait_launcher(30)
    same_server_user(server, user)
    with report.open("a", encoding="utf-8") as log:
        log.write("NEUTRAL_SETTINGS_ACTUAL_FOCUS_AND_RESUME_TWO_SAME_TASK_SAMPLES_AND_LAUNCHER_RETURN\n")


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
