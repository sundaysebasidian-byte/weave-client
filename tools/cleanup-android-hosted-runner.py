#!/usr/bin/env python3
"""Bound and verify cleanup of the private hosted Linux emulator/ADB on PR 276."""
import ctypes
import json
import os
import re
import signal
import subprocess
import sys
import time
from dataclasses import dataclass
from pathlib import Path

PORT = "5041"
UID = os.getuid()


@dataclass(frozen=True)
class Process:
    pid: int
    start: int
    parent: int
    group: int
    session: int
    uid: int
    state: str

    @property
    def token(self):
        return f"{self.pid}:{self.start}"


def inspect(pid):
    try:
        path = Path("/proc") / str(pid)
        fields = (path / "stat").read_text().rsplit(")", 1)[1].split()
        return Process(pid, int(fields[19]), int(fields[1]), int(fields[2]),
                       int(fields[3]), path.stat().st_uid, fields[0])
    except (FileNotFoundError, ProcessLookupError):
        return None


def owned(token):
    pid, start = map(int, token.split(":"))
    proc = inspect(pid)
    if proc is None or proc.state == "Z":
        return None
    if proc.start != start or proc.uid != UID:
        raise RuntimeError("process identity changed; refusing signal")
    return proc


def signal_owned(token, sig):
    proc = owned(token)
    if proc is None:
        return
    try:
        fd = os.pidfd_open(proc.pid)
    except ProcessLookupError:
        return
    try:
        if owned(token) is not None:
            signal.pidfd_send_signal(fd, sig)
    except ProcessLookupError:
        pass
    finally:
        os.close(fd)


def listener():
    r = subprocess.run(["ss", "-H", "-ltnp", "sport = :" + PORT],
                       capture_output=True, text=True, timeout=5, check=True)
    if not r.stdout.strip():
        return None
    pids = set()
    for row in r.stdout.splitlines():
        if not row.strip():
            continue
        row_pids = set(re.findall(r"\bpid=(\d+)\b", row))
        if len(row_pids) != 1:
            raise RuntimeError("ADB listener row has absent or ambiguous PID")
        pids.update(row_pids)
    if len(pids) != 1:
        raise RuntimeError("ADB port listener is not uniquely identifiable")
    return int(pids.pop())


def capture_adb(adb):
    pid = listener()
    proc = inspect(pid) if pid is not None else None
    if proc is None or proc.uid != UID or proc.state == "Z":
        raise RuntimeError("ADB server not owned")
    if os.path.realpath(f"/proc/{pid}/exe") != os.path.realpath(adb):
        raise RuntimeError("ADB executable identity mismatch")
    return proc.token


def receipt(path, token, kind):
    try:
        value = json.loads(Path(path).read_text())
    except (FileNotFoundError, json.JSONDecodeError):
        return None
    if value.get("token") != token or value.get("kind") != kind:
        raise RuntimeError("emulator supervisor receipt identity mismatch")
    return value


def publish(path, value):
    with open(path, "x") as out:
        json.dump(value, out)
        out.flush()
        os.fsync(out.fileno())


def launch(ready_path, done_path, command):
    os.setsid()
    # Adopt orphan descendants, including pre-EXIT double-fork/setsid daemons.
    libc = ctypes.CDLL(None, use_errno=True)
    if libc.prctl(36, 1, 0, 0, 0) != 0:  # PR_SET_CHILD_SUBREAPER
        raise OSError(ctypes.get_errno(), "failed to establish child subreaper")
    proc = inspect(os.getpid())
    if proc is None or proc.session != proc.pid or proc.group != proc.pid:
        raise RuntimeError("supervisor session identity missing")
    main = subprocess.Popen(command)
    child = inspect(main.pid)
    if child is None or child.parent != proc.pid or child.uid != UID:
        raise RuntimeError("emulator main child identity missing")
    publish(ready_path, {"kind": "subreaper-ready", "token": proc.token,
                         "main_token": child.token})
    main_status = None
    count = 0
    while True:
        try:
            pid, status = os.waitpid(-1, 0)
        except InterruptedError:
            continue
        except ChildProcessError:
            break
        count += 1
        if pid == main.pid:
            main_status = os.waitstatus_to_exitcode(status)
            main.returncode = main_status
    if main_status is None:
        raise RuntimeError("emulator supervisor did not reap main child")
    # ChildProcessError means no children remain, including adopted orphan descendants.
    publish(done_path, {"kind": "all-children-reaped", "token": proc.token,
                        "main_status": main_status, "reaped": count})
    return main_status if main_status >= 0 else 128 - main_status


def main_pid(token, ready_path):
    value = receipt(ready_path, token, "subreaper-ready")
    if not value or not isinstance(value.get("main_token"), str):
        raise RuntimeError("emulator main child receipt missing")
    supervisor = owned(token)
    child = owned(value["main_token"])
    if supervisor is None or child is None or child.parent != supervisor.pid:
        raise RuntimeError("emulator main child not live under its supervisor")
    return child.pid


def capture_session(pid, parent, ready_path):
    for _ in range(40):
        proc = inspect(pid)
        if proc is None or proc.state == "Z":
            break
        if (proc.uid == UID and proc.parent == parent and proc.group == pid and
                proc.session == pid and receipt(ready_path, proc.token, "subreaper-ready")):
            return proc.token
        time.sleep(0.05)
    raise RuntimeError("emulator did not enter its own verified subreaper session")

def adb_command(adb, args, phase):
    try:
        r = subprocess.run([adb, "-P", PORT, *args], stdout=subprocess.DEVNULL,
                           stderr=subprocess.DEVNULL, timeout=8)
        print(f"CLEANUP {phase} exit={r.returncode}", flush=True)
    except subprocess.TimeoutExpired:
        print(f"CLEANUP {phase} timeout; attempting owned-process recovery", flush=True)


def wait_empty(find_live, seconds):
    deadline = time.monotonic() + seconds
    while True:
        live = find_live()
        if not live or time.monotonic() >= deadline:
            return live
        time.sleep(0.1)


def bounded_stop(find_live, phase):
    live = wait_empty(find_live, 2)
    for sig, seconds in ((signal.SIGTERM, 5), (signal.SIGKILL, 5)):
        if not live:
            break
        print(f"CLEANUP {phase} {sig.name} owned={len(live)}", flush=True)
        for token in live:
            signal_owned(token, sig)
        live = wait_empty(find_live, seconds)
    if live:
        raise RuntimeError(f"{phase} still has owned live processes")
    print(f"CLEANUP {phase} verified stopped", flush=True)


def processes_snapshot():
    return [p for item in Path("/proc").iterdir() if item.name.isdecimal()
            if (p := inspect(int(item.name))) is not None]


def stop_emulator(token, graceful, done_path):
    if not token:
        return
    pid, start = map(int, token.split(":"))

    def completion():
        value = receipt(done_path, token, "all-children-reaped")
        return value is not None and type(value.get("reaped")) is int and value["reaped"] >= 1 and type(value.get("main_status")) is int

    def state():
        done = completion()
        proc = inspect(pid)
        exact_live = proc is not None and proc.start == start and proc.uid == UID and proc.state != "Z"
        if done:
            # The original generation completed. Never enumerate or signal a recycled SID/PID.
            return "reaping" if exact_live else "complete"
        if not exact_live:
            # Completion can be published between the first receipt read and /proc read.
            if completion():
                return "complete"
            raise RuntimeError("supervisor exited without all-children-reaped receipt")
        return "live"

    def census():
        if state() != "live":
            return []
        snapshot = processes_snapshot()
        # A valid original can finish while /proc is scanned. Revalidate its generation
        # before admitting ANY newly observed child; completion stops admission entirely.
        if state() != "live":
            return []
        return [p.token for p in snapshot if p.parent == pid and p.uid == UID and p.state != "Z"]

    def signal_child(child_token, sig):
        if state() != "live":
            return
        child = owned(child_token)
        if child is None or child.parent != pid:
            return
        try:
            fd = os.pidfd_open(child.pid)
        except ProcessLookupError:
            return
        try:
            # Pin the actual child generation and recheck the still-live original parent.
            # If it completed all children are reaped; never signal a recycled generation.
            if state() != "live":
                return
            child = owned(child_token)
            if child is not None and child.parent == pid:
                signal.pidfd_send_signal(fd, sig)
        except ProcessLookupError:
            pass
        finally:
            os.close(fd)

    if state() == "live":
        graceful()
    deadline = time.monotonic() + 2
    while state() == "live" and time.monotonic() < deadline:
        time.sleep(0.1)
    # Only direct live children of the original pinned subreaper are eligible. Deeper
    # descendants become its adopted children as parents exit, so drain in bounded waves.
    for sig in (signal.SIGTERM, signal.SIGKILL):
        seen = set()
        deadline = time.monotonic() + 5
        while state() == "live" and time.monotonic() < deadline:
            live = census()
            fresh = [t for t in live if t not in seen]
            if fresh:
                print(f"CLEANUP emulator-descendants {sig.name} owned={len(fresh)}", flush=True)
            for t in fresh:
                signal_child(t, sig)
                seen.add(t)
            time.sleep(0.1)
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        if state() == "complete":
            print("CLEANUP emulator supervisor verified all children reaped", flush=True)
            return
        time.sleep(0.1)
    # Do not signal a live subreaper merely to obtain a green cleanup receipt.
    raise RuntimeError("emulator supervisor completion not verified")

def cleanup(adb, adb_token, emulator_token, done_path):
    errors = []
    def graceful_guest():
        if adb_token and emulator_token:
            try:
                current = listener()
                if current is not None:
                    if capture_adb(adb) != adb_token:
                        raise RuntimeError("ADB port identity changed")
                    adb_command(adb, ["-s", "emulator-5580", "emu", "kill"], "guest-command")
            except (RuntimeError, OSError, subprocess.SubprocessError) as exc:
                errors.append(str(exc))
    try:
        stop_emulator(emulator_token, graceful_guest, done_path)
    except (RuntimeError, OSError) as exc:
        errors.append(str(exc))
    try:
        current = listener()
        if current is not None:
            if not adb_token or capture_adb(adb) != adb_token:
                raise RuntimeError("unowned ADB listener; refusing kill-server")
            adb_command(adb, ["kill-server"], "server-command")
        if adb_token:
            bounded_stop(lambda: [adb_token] if owned(adb_token) is not None else [], "adb-server")
        if listener() is not None:
            raise RuntimeError("private ADB port still listening")
        print("CLEANUP adb-port verified closed", flush=True)
    except (RuntimeError, OSError, subprocess.SubprocessError) as exc:
        errors.append(str(exc))
    for error in errors:
        print("CLEANUP ERROR:", error, flush=True)
    return 1 if errors else 0


if __name__ == "__main__":
    if UID == 0 or os.environ.get("WEAVE_ISOLATED_EMULATOR") != "1":
        raise SystemExit("nonroot disposable emulator only")
    mode, *args = sys.argv[1:]
    if mode == "assert-empty" and not args:
        if listener() is not None:
            raise SystemExit("private ADB port already occupied")
    elif mode == "capture-adb" and len(args) == 1:
        print(capture_adb(args[0]))
    elif mode == "capture-session" and len(args) == 3:
        print(capture_session(int(args[0]), int(args[1]), args[2]))
    elif mode == "main-pid" and len(args) == 2:
        print(main_pid(args[0], args[1]))
    elif mode == "launch" and len(args) >= 4 and args[2] == "--":
        raise SystemExit(launch(args[0], args[1], args[3:]))
    elif mode == "cleanup" and len(args) == 4:
        raise SystemExit(cleanup(*args))
    else:
        raise SystemExit("invalid cleanup invocation")
