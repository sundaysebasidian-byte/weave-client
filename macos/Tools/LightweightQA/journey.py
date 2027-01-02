#!/usr/bin/env python3
"""Real hosted desktop acceptance, offline synthetic library only. No preference
qualification injection, signing, service install, production data, or prompt input."""
import hashlib
import json
import os
from pathlib import Path
import plistlib
import re
import secrets
import selectors
import shlex
import shutil
import subprocess
import statistics
import sys
import tempfile
import time

DOMAIN = "io.weave.client.macos"
OPT = "weave.macos.lightweight-startup"
QUAL = "weave.macos.lightweight-qualified-binary"
EXPECTED = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted",
            "GITHUB_REPOSITORY_ID": "1335945585", "GITHUB_WORKFLOW": "macOS integrity",
            "GITHUB_JOB": "test-and-build"}


def check(value, reason):
    if not value:
        raise RuntimeError(reason)


def command(args, *, timeout=20, allow_error=False, data=None):
    r = subprocess.run([str(x) for x in args], input=data, capture_output=True,
                       timeout=timeout, check=False)
    if not allow_error:
        check(r.returncode == 0, f"{Path(str(args[0])).name}: exit {r.returncode}")
    return r


def scalar(args):
    return command(args).stdout.decode().strip()


def sha(path):
    h = hashlib.sha256()
    with open(path, "rb") as fp:
        for data in iter(lambda: fp.read(65536), b""):
            h.update(data)
    return h.hexdigest()


def privacy_preflight():
    check(all(os.environ.get(k) == v for k, v in EXPECTED.items()), "not exact disposable integrity job")
    check(sys.platform == "darwin" and os.uname().machine == "arm64", "not native arm64 Mac")
    version = int(scalar(["sw_vers", "-productVersion"]).split(".")[0])
    check(version >= 15, "cold launch test requires macOS 15+")


def exists_process(name):
    exit_code = command(["pgrep", "-x", name], allow_error=True).returncode
    check(exit_code in (0, 1), "process census unavailable")
    return exit_code == 0


def prefs():
    result = command(["defaults", "export", DOMAIN, "-"], allow_error=True)
    if result.returncode != 0:
        # Only the standard missing-domain result permits an initially absent domain.
        check(b"does not exist" in result.stderr or b"not found" in result.stderr, "cannot read fixture preference domain")
        return None
    value = plistlib.loads(result.stdout)
    check(isinstance(value, dict), "invalid preference domain")
    # Foundation defines a domain with no keys as absent. The defaults CLI
    # may export an empty dictionary after deleting a domain.
    return value or None


def preference_delta(expected, actual):
    """Count differences without exposing names or values; preserve plist types."""
    before, after = expected or {}, actual or {}
    common = before.keys() & after.keys()
    changed = sum(plistlib.dumps(before[k], fmt=plistlib.FMT_BINARY, sort_keys=True) !=
                  plistlib.dumps(after[k], fmt=plistlib.FMT_BINARY, sort_keys=True)
                  for k in common)
    return {"missingPreferenceKeys": len(before.keys() - after.keys()),
            "extraPreferenceKeys": len(after.keys() - before.keys()),
            "changedPreferenceValues": changed}


def idle_product():
    check(not any(exists_process(n) for n in ("WeaveMac", "mihomo", "WeaveCoreServiceHost")),
          "pre-existing Weave or service process")


# Only newly observed, fixed categorical statuses and bounded booleans/integers
# are emitted to ordinary job logs. Never replay an artifact, native stdout/stderr,
# subprocess arguments, fixture paths, user preferences, or arbitrary exception text.
SAFE_PHASES = frozenset(["preview-close-main", "preview-legacy-menu-only", "preview-legacy-menu-idle",
                         "preview-legacy-menu-reopen", "preview-legacy-reopened-main",
                         "trial-close-main", "trial-legacy-menu-only", "trial-legacy-menu-idle", 'actual-status-menu-mini', 'actual-status-menu-open', 'all-native-journeys', 'different-executable-first-ordinary', 'empty-vault-exit', 'empty-vault-ordinary-library-ready', 'empty-vault-seed', 'failure-retirement', 'initial', 'launch-services-reopen-main', 'locked-fixture-ordinary-window', 'locked-fixture-retirement', 'locked-keychain', 'locked-keychain-status-before', 'locked-keychain-status-after', 'malformed-override-exit', 'malformed-override-ordinary-fallback', 'malformed-override-ordinary-library-ready', 'malformed-override-remove', 'malformed-override-seed', 'ordinary-ui-opt-in', 'package-identity', 'preview-cold-before-any-menu', 'preview-cold-idle', 'preview-first-exit', 'preview-ordinary', 'preview-ordinary-idle', 'preview-ordinary-library-ready', 'preview-restored-main-mini-exit', 'real-preview-qualification', 'requalified-by-real-ordinary-launch', 'restored-main-same-pid', 'restored-mini-same-pid', 'restored-readable-fixture-cold', 'restored-readable-fixture-exit', 'restored-vault', 'retire-files', 'retire-keychain', 'retire-owned', 'retire-preferences', 'retire-proxy', 'settings-rail', 'setup-fresh-baseline', 'setup-keychain-create', 'setup-keychain-fixture', 'setup-observer-build', 'setup-observer-capability', 'setup-package-identity', 'setup-prefs', 'setup-seed', 'setup-support', 'synthetic-fixture', 'trial-cold-idle', 'trial-cold-with-prior-window-restoration', 'trial-first-exit', 'trial-ordinary-idle', 'trial-reopen-exit', 'trial-reopen-request', 'valid-empty-vault-ordinary-fallback', 'verify-vault'])
SAFE_NATIVE_REASONS = frozenset(['no unique main close button', 'AX or CG observation unavailable', 'CG census unavailable', 'cold app not found', 'force requires exact PID', 'lightweight setting not unique/visible', 'lost exact owned app or CG census', 'main readiness not observable', 'no status scope', 'no unique main window', 'not a fresh observable cold launch', 'preexisting open menu', 'settings rail not unique/visible', 'settings scroll not unique', 'settings scroll refused', 'status item not unique', 'status open refused', 'unique exact owned app missing', 'unknown action', 'unowned scroll', 'unowned status scope', 'visible exact menu action not unique', 'no native JSON', 'invalid native response']) | frozenset(("no unique owned host resource window", "host rail not unique/visible", "host rail action refused", "lost exact owned host resource app"))
SAFE_NATIVE_ACTIONS = frozenset(("preferences-verify", "capabilities", "pid", "state", "cg-state", "ready-main",
                                 "settings", "enable", "menu-open-main", "menu-open-mini", "close-main",
                                 "watch-cold", "watch-ordinary", "keychain-status", "quit", "force-quit",
                                 "host-rail-connection", "host-rail-routes", "host-rail-subscriptions",
                                 "host-rail-transfer", "host-rail-diagnostics", "host-rail-settings", "host-connected-home"))
SAFE_NUMBERS = ("nativeExit", "axStatus", "visibleMain", "visibleMini", "readyMain",
                "settingsRailMatches", "samples", "knownAX", "peakMain", "peakMini",
                "peakAX", "finalAXStatus", "finalAXWindows", "axResult", "menuOpen",
                "actionResult", "visibleMatches", "visibleMenuCount", "visibleItemCount",
                "missingPreferenceKeys", "extraPreferenceKeys", "changedPreferenceValues",
                "keychainStatus", "regularDockSamples", "semanticMatches", "connectedHeadlineMatches", "disconnectActionMatches")
SAFE_BOOLEANS = ("ok", "axTrusted", "cgAllowed", "axObserved", "singlePress",
                 "defaultUnlocked", "defaultReadable", "dockRegular", "dockAccessory", "semanticObserved")
CLEANUP_FIELDS = ("ownedProcessRetired", "preferencesRestored", "keychainRestored",
                  "fixtureFilesRetired", "proxyBaselineUnchanged")


def physical_ledger(result):
    """Return an unprivileged exact-owned process footprint, or explicit OS refusal."""
    try:
        row = json.loads(result.stdout.decode())
    except (ValueError, UnicodeError):
        raise RuntimeError("native resource observation invalid")
    check(isinstance(row, dict), "native resource observation invalid")
    if result.returncode == 1:
        check(row.get("ok") is False and type(row.get("osError")) is int and
              0 <= row["osError"] < 2**31, "native resource observation invalid")
        return None, row["osError"]
    check(result.returncode == 0 and row.get("ok") is True and
          all(type(row.get(k)) is int and 0 < row[k] < 2**48 for k in ("residentBytes","physicalBytes")),
          "native resource observation invalid")
    return row["physicalBytes"] / 1048576, 0


def native_pass(row):
    return (isinstance(row, dict) and row.get("ok") is True and
            type(row.get("nativeExit")) is int and row["nativeExit"] == 0)


def actual_menu_only(row, pid):
    return (native_pass(row) and type(row.get("pid")) is int and row["pid"] == pid and
            all(type(row.get(k)) is int and row[k] == 0 for k in ("visibleMain", "visibleMini")) and
            row.get("dockAccessory") is True)


def safe_native(action, row):
    result = {"action": action if action in SAFE_NATIVE_ACTIONS else "unknown"}
    for k in SAFE_NUMBERS:
        value = row.get(k)
        if type(value) is int and -2**31 <= value < 2**31:
            result[k] = value
    for k in SAFE_BOOLEANS:
        value = row.get(k)
        if type(value) is bool:
            result[k] = value
    reason = row.get("reason")
    if isinstance(reason, str):
        result["reason"] = reason if reason in SAFE_NATIVE_REASONS else "unclassified native failure"
    return result


def safe_error_code(error):
    if isinstance(error, subprocess.TimeoutExpired):
        return "command-timeout"
    if isinstance(error, RuntimeError):
        value = str(error)
        fixed = {
            "native observer permissions unavailable": "observer-permission",
            "invalid native observer capability result": "observer-result-invalid",
            "process census unavailable": "process-census",
            "owned launch retirement cannot establish PID": "retirement-pid-unresolved",
            "owned process retirement observation invalid": "retirement-observation-invalid",
            "fixture baseline not observed": "baseline-unobserved",
            "keychain baseline not restored": "keychain-restore",
            "keychain configuration changed independently": "keychain-baseline-drift",
            "preference baseline not restored": "preferences-restore",
            "fixture state not retired": "fixture-files-restore",
            "unknown keychain configuration": "keychain-config-unknown",
            "cleanup not established": "cleanup-not-established",
            "cold native window census failed": "cold-census",
            "ordinary native window census failed": "ordinary-census",
            "default fixture keychain status not established": "fixture-keychain-status",
            "native resource observation invalid": "resource-observer-invalid",
            "cold observer was not armed": "cold-observer-not-armed",
            "cold observer rejected preflight": "cold-observer-refused",
            "owned process never appeared": "owned-process-missing",
            "ordinary exit did not retire normally": "normal-quit-failed",
            "real ordinary UI did not produce exact executable qualification": "qualification-missing",
            "fixture vault changed unexpectedly": "fixture-vault-drift",
            "settings interaction rejected": "settings-interaction",
            "lightweight opt-in interaction rejected": "opt-in-interaction",
            "main menu interaction rejected": "main-menu-interaction",
            "mini menu interaction rejected": "mini-menu-interaction",
        }
        if value in fixed:
            return fixed[value]
        if value.startswith("native observation not reached: "):
            return "native-observation-timeout"
        m = re.fullmatch(r"(defaults|security|scutil|swiftc|codesign|git|open|probe|ps|pgrep|sw_vers): exit (-?[0-9]{1,4})", value)
        if m:
            return "command-" + m.group(1) + "-exit-" + m.group(2)
        return "unclassified-runtime-error"
    return "invalid-result" if isinstance(error, (ValueError, TypeError, KeyError)) else "unclassified-error"


class Journey:
    def __init__(self, preview, trial, out, work):
        self.preview, self.trial, self.out, self.work = preview, trial, out, work
        self.probe = work / "probe"
        self.resource_probe = work / "resource-census"
        self.resource_compiled = False
        self.resource_compile_exit = None
        self.support = Path.home() / "Library/Application Support/Weave"
        self.vault = self.support / "subscriptions.enc"
        self.saved_state = Path.home() / "Library/Saved Application State" / (DOMAIN + ".savedState")
        self.keychain = work / "lightweight-fixture.keychain"
        self.created_support = self.created_keychain = self.fixture_prefs = False
        self.preexisting_empty_support = False
        self.current = None
        self.pid = None
        self.rows = []
        self.memory = []
        self.phase, self.last_native = "initial", None
        self.cleanup = {"ownedProcessRetired": False, "preferencesRestored": False,
                        "keychainRestored": False, "fixtureFilesRetired": False,
                        "proxyBaselineUnchanged": False}

    def begin(self, stage):
        self.phase = stage
        self.last_native = None

    def report_failure(self, kind, error):
        # kind/phase and native fields come from the fixed allowlist above.
        record = {"event": kind if kind in ("journey-hold", "cleanup-hold") else "hold",
                  "phase": self.phase if self.phase in SAFE_PHASES else "unknown",
                  "errorCode": safe_error_code(error),
                  "native": self.last_native,
                  "cleanup": {name: self.cleanup.get(name) is True for name in CLEANUP_FIELDS}}
        print("WeaveLightweightQA " + json.dumps(record, sort_keys=True), file=sys.stderr, flush=True)

    def save(self):
        (self.out / "journey.json").write_text(json.dumps({
            "schema": 1, "fixture": "offline-synthetic-150-nodes", "rows": self.rows,
            "memory": self.memory, "cleanup": self.cleanup}, indent=2, sort_keys=True) + "\n")

    def event(self, stage, **fields):
        self.rows.append({"stage": stage, **fields})
        self.save()

    def key_state(self):
        default = shlex.split(scalar(["security", "default-keychain", "-d", "user"]))
        search = shlex.split(scalar(["security", "list-keychains", "-d", "user"]))
        check(len(default) == 1 and search, "ambiguous baseline keychain configuration")
        return default[0], search

    def native(self, action, app, pid=0, *, allowed_failure=False, timeout=25):
        r = command([self.probe, action, app, str(pid)], timeout=timeout, allow_error=True)
        try:
            row = json.loads(r.stdout.decode())
        except (ValueError, UnicodeError):
            row = {"ok": False, "reason": "no native JSON"}
        if not isinstance(row, dict):
            row = {"ok": False, "reason": "invalid native response"}
        row["nativeExit"] = r.returncode
        self.last_native = safe_native(action, row)
        if not allowed_failure:
            check(native_pass(row), f"{action}: native gate failed ({r.returncode})")
        return row

    def observe(self, stage, action="state", target="visibleMain", *, wait=18):
        self.begin(stage)
        deadline = time.monotonic() + wait
        row = {"ok": False, "nativeExit": 124}
        while time.monotonic() < deadline:
            row = self.native(action, self.current, self.pid, allowed_failure=True, timeout=6)
            value = row.get(target)
            if (native_pass(row) and row.get("pid") == self.pid and
                    type(value) is int and value >= 1):
                self.event(stage, **row)
                return row
            time.sleep(.25)
        self.event(stage, **row)
        raise RuntimeError("native observation not reached: " + stage)

    def launch(self, app, stage, *, cold=False, cg_only=False):
        self.begin(stage)
        idle_product()
        self.current, self.pid = app, None
        if cold or cg_only:
            # Arm before actual LaunchServices, including the locked ordinary
            # fallback. A legitimate system auth prompt may obscure a window
            # after it appears; prove actual native visibility as it happens.
            watch_action = "watch-cold" if cold else "watch-ordinary"
            with subprocess.Popen([str(self.probe), watch_action, str(app), "0"],
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as watch:
                try:
                    with selectors.DefaultSelector() as sel:
                        sel.register(watch.stdout, selectors.EVENT_READ)
                        check(bool(sel.select(timeout=10)), "cold observer was not armed")
                    check(watch.stdout.readline().strip() == "READY", "cold observer rejected preflight")
                    command(["open", "-n", app])
                    raw, _ = watch.communicate(timeout=45 if cg_only else 38)
                    row = json.loads(raw)
                    check(isinstance(row, dict), "invalid native response")
                    row["nativeExit"] = watch.returncode
                    self.last_native = safe_native(watch_action, row)
                    self.pid = row.get("pid")
                    self.event(stage, **row)
                    if cold:
                        check(native_pass(row) and row.get("dockAccessory") is True, "cold native window census failed")
                    else:
                        check(native_pass(row) and type(row.get("visibleMain")) is int and row["visibleMain"] >= 1
                              and row.get("dockRegular") is True, "ordinary native window census failed")
                finally:
                    if watch.poll() is None:
                        watch.terminate()
                        watch.wait(timeout=5)
        else:
            command(["open", "-n", app])
            limit = time.monotonic() + 12
            while time.monotonic() < limit:
                row = self.native("pid", app, allowed_failure=True, timeout=4)
                if native_pass(row) and type(row.get("pid")) is int and row["pid"] > 1:
                    self.pid = row["pid"]
                    break
                time.sleep(.15)
            check(self.pid is not None, "owned process never appeared")
            self.observe(stage, "cg-state" if cg_only else "state")
        check(type(self.pid) is int and self.pid > 1, "invalid owned pid")

    def quit(self, stage, *, cleanup=False):
        self.begin(stage)
        if self.current is None:
            return
        app = self.current
        if self.pid is None:
            row = self.native("pid", app, allowed_failure=True)
            self.pid = row.get("pid") if native_pass(row) else None
        pid = self.pid
        if type(pid) is not int or pid <= 1:
            # An open request may have reached LaunchServices before our first
            # observer failed. Do not remove its fixture while launch ownership
            # could be unresolved. Wait for the actual owned native process, else
            # fail closed and preserve the fixture for disposable host retirement.
            raise RuntimeError("owned launch retirement cannot establish PID")
        def gone():
            row = self.native("pid", app, pid, allowed_failure=True, timeout=4)
            if native_pass(row) and row.get("pid") == pid:
                return False
            # A failed/invalid probe is not proof of retirement. Only the
            # native exact-ownership absence result followed by idle_product()
            # can admit cleanup. All other observations fail closed.
            check(row.get("ok") is False and row.get("nativeExit") == 1 and
                  row.get("reason") == "unique exact owned app missing",
                  "owned process retirement observation invalid")
            return True
        if gone():
            idle_product()
            self.current, self.pid = None, None
            if not cleanup:
                raise RuntimeError("owned app disappeared before requested termination")
            return
        normal = self.native("quit", app, pid, allowed_failure=True, timeout=5)
        until = time.monotonic() + 12
        while not gone() and time.monotonic() < until:
            time.sleep(.25)
        forced = False
        if not gone():
            # Only this own disposable fixture, and only explicit cleanup.
            forced = True
            self.native("force-quit", app, pid, allowed_failure=True, timeout=5)
            until = time.monotonic() + 8
            while not gone() and time.monotonic() < until:
                time.sleep(.25)
        idle_product()
        normal_ok = native_pass(normal) and normal.get("pid") == pid
        self.event(stage, pid=pid, normalRequested=normal_ok, forced=forced, retired=True)
        self.current, self.pid = None, None
        if not cleanup:
            check(normal_ok and not forced, "ordinary exit did not retire normally")

    def qualify(self, identity, stage):
        self.begin(stage)
        deadline = time.monotonic() + 12
        actual = None
        while time.monotonic() < deadline:
            p = prefs() or {}
            actual = p.get(QUAL)
            if p.get(OPT) is True and actual == identity:
                self.event(stage, opted=True, qualifiedSHA256=actual)
                return
            time.sleep(.25)
        self.event(stage, opted=(p.get(OPT) is True), qualificationMatches=actual == identity)
        raise RuntimeError("real ordinary UI did not produce exact executable qualification")

    def sample(self, stage):
        self.begin(stage)
        # Same physical fixture, idle only. Never attribute unrelated helpers.
        for i in range(4):
            idle = not any(exists_process(n) for n in ("mihomo", "WeaveCoreServiceHost"))
            check(idle, "idle resource fixture unexpectedly started a service")
            check(self.native("pid", self.current, self.pid).get("pid") == self.pid, "sample lost app")
            rss = int(scalar(["ps", "-o", "rss=", "-p", str(self.pid)]))
            check(rss > 0, "missing RSS")
            # Exact same PID/path and same user. The legacy unprivileged
            # footprint command produced zero measured samples in the
            # prior actual run; query the native process ledger directly.
            mib, os_error, resource_exit = None, None, self.resource_compile_exit
            if self.resource_compiled:
                try:
                    native_resource = command([self.resource_probe, str(self.pid),
                                              self.current / "Contents/MacOS/WeaveMac"],
                                              timeout=8, allow_error=True)
                    resource_exit = native_resource.returncode
                    mib, os_error = physical_ledger(native_resource)
                except subprocess.TimeoutExpired:
                    resource_exit = 124
                except OSError:
                    resource_exit = 127
                except RuntimeError:
                    # Invalid observer output is never accepted as a sample.
                    # The functional cold gate remains a separate actual test.
                    os_error = None
            check(self.native("pid", self.current, self.pid).get("pid") == self.pid, "sample lost app")
            self.memory.append({"stage": stage, "index": i, "pid": self.pid, "appRSSKiB": rss,
                                "appPhysicalFootprintMiB": mib, "footprintExit": resource_exit,
                                "resourceOSError": os_error, "ownedCoreAndHostCount": 0})
            self.save()
            time.sleep(.5)
        # Newly measured synthetic-fixture aggregates only, no PID, file path,
        # preference, arbitrary stdout, key or subscription contents.
        rows = [r for r in self.memory if r["stage"] == stage]
        rss = [r["appRSSKiB"] for r in rows]
        footprints = [r["appPhysicalFootprintMiB"] for r in rows
                      if r["appPhysicalFootprintMiB"] is not None]
        if stage in SAFE_PHASES and len(rss) == 4 and all(r["ownedCoreAndHostCount"] == 0 for r in rows):
            print("WeaveLightweightResource " + json.dumps({
                "stage": stage, "samples": len(rss), "ownedCoreAndHostCount": 0,
                "appRSSKiBMedian": statistics.median(rss),
                "appPhysicalFootprintSamples": len(footprints),
                "appPhysicalFootprintMethod": "proc_pid_rusage",
                "appPhysicalFootprintCompileExit": self.resource_compile_exit,
                "appPhysicalFootprintOSErrorCounts": {str(code): sum(r["resourceOSError"] == code for r in rows)
                                                       for code in sorted({r["resourceOSError"] for r in rows
                                                                           if r["resourceOSError"] is not None})},
                "appPhysicalFootprintUnavailableSamples": len(rows) - len(footprints),
                "appPhysicalFootprintMiBMedian": statistics.median(footprints) if footprints else None
            },sort_keys=True),flush=True)

    def seed(self, mode="full"):
        command([self.probe, "seed", self.work / "fixture.key", self.vault, mode])

    def verify_packages(self):
        self.begin("setup-package-identity")
        self.preview_sha = sha(self.preview / "Contents/MacOS/WeaveMac")
        self.trial_sha = sha(self.trial / "Contents/MacOS/WeaveMac")
        check(self.preview_sha != self.trial_sha, "actual separately packaged executables are identical")
        source_sha = os.environ.get("GITHUB_SHA", "")
        check(re.fullmatch("[0-9a-f]{40}", source_sha), "missing exact checkout SHA")
        root = Path(__file__).resolve().parents[3]
        check(scalar(["git", "-C", root, "rev-parse", "HEAD"]) == source_sha, "checkout SHA differs")
        for app, expected in ((self.preview, "ad-hoc-preview"), (self.trial, "identity-signed")):
            manifest = json.loads((app.parent / "manifest.json").read_text())
            build = json.loads((app / "Contents/Resources/build-info.json").read_text())
            check(manifest.get("source_commit") == source_sha and build.get("commit") == source_sha and
                  manifest.get("source_dirty") is False and build.get("dirty") is False and
                  manifest.get("architecture") == build.get("architecture") == "arm64" and
                  manifest.get("signing") == expected and manifest.get("notarized") is False,
                  "not exact current non-production package")
            command(["codesign", "--verify", "--deep", "--strict", app])
        self.event("package-identity", sourceCommit=source_sha, previewExecutableSHA256=self.preview_sha,
                   trialExecutableSHA256=self.trial_sha, differentExecutable=True)

    def setup(self):
        self.begin("setup-fresh-baseline")
        idle_product()
        check(not self.saved_state.exists() and not self.saved_state.is_symlink(), "non-fresh saved state; refuse fixture")
        if self.support.exists():
            check(self.support.is_dir() and not self.support.is_symlink() and not any(self.support.iterdir()),
                  "non-fresh user data; refuse fixture")
            self.preexisting_empty_support = True
        check(not self.support.is_symlink(), "non-fresh support path; refuse fixture")
        self.prior_prefs = prefs()
        check(not self.prior_prefs or (OPT not in self.prior_prefs and QUAL not in self.prior_prefs),
              "preexisting lightweight preference; refuse fixture")
        self.prior_default, self.prior_search = self.key_state()
        self.proxy = hashlib.sha256(command(["scutil", "--proxy"]).stdout).hexdigest()
        self.verify_packages()
        self.begin("setup-observer-build")
        command(["swiftc", Path(__file__).with_name("probe.swift"), "-o", self.probe], timeout=60)
        try:
            measured = command(["clang", "-std=gnu11", "-O2", "-Wall", "-Wextra", "-Werror",
                                Path(__file__).with_name("resource-census.c"), "-o", self.resource_probe],
                               timeout=30, allow_error=True)
        except subprocess.TimeoutExpired:
            measured = subprocess.CompletedProcess([], 124, b"", b"")
        except OSError:
            measured = subprocess.CompletedProcess([], 127, b"", b"")
        self.resource_compile_exit = measured.returncode
        self.resource_compiled = (measured.returncode == 0 and self.resource_probe.is_file()
                                  and not self.resource_probe.is_symlink())
        # Optional measurement only. A toolchain/census refusal cannot weaken
        # the actual cold lifecycle gate or invent a physical footprint.
        print("WeaveLightweightResourceSetup " + json.dumps({
            "compiled": self.resource_compiled, "nativeExit": measured.returncode
        }, sort_keys=True), flush=True)
        # The very same compiled native observer must already have both
        # permissions. Query only, before synthetic state or keychain mutation.
        self.begin("setup-observer-capability")
        capability = self.native("capabilities", self.preview, allowed_failure=True)
        check(type(capability.get("axTrusted")) is bool and type(capability.get("cgAllowed")) is bool,
              "invalid native observer capability result")
        self.event("native-observer-capability", axTrusted=capability["axTrusted"],
                   cgAllowed=capability["cgAllowed"], nativeExit=capability["nativeExit"])
        check(native_pass(capability) and capability["axTrusted"] and capability["cgAllowed"],
              "native observer permissions unavailable")
        self.begin("setup-support")
        if not self.preexisting_empty_support:
            self.support.mkdir(mode=0o700, parents=True)
        self.created_support = True
        self.begin("setup-seed")
        key = secrets.token_bytes(32)
        key_file = self.work / "fixture.key"
        key_file.write_bytes(key); key_file.chmod(0o600)
        self.seed()
        self.good_vault = self.vault.read_bytes()
        self.good_sha = sha(self.vault)
        self.password = secrets.token_hex(16)
        self.begin("setup-keychain-create")
        command(["security", "create-keychain", "-p", self.password, self.keychain])
        self.created_keychain = True
        self.begin("setup-keychain-fixture")
        command(["security", "unlock-keychain", "-p", self.password, self.keychain])
        # Create only the synthetic item, with the two actual test executables
        # as trusted applications. No changes to an existing item, production
        # ACL, partition list, trust settings, authentication policy, or prompt.
        command(["security", "add-generic-password", "-s", DOMAIN, "-a", "subscription-master-key-v1",
                 "-X", key.hex(), "-T", self.preview / "Contents/MacOS/WeaveMac",
                 "-T", self.trial / "Contents/MacOS/WeaveMac", self.keychain])
        command(["security", "default-keychain", "-d", "user", "-s", self.keychain])
        command(["security", "list-keychains", "-d", "user", "-s", self.keychain])
        self.fixture_key_state = self.key_state()
        self.begin("setup-prefs")
        self.fixture_prefs = True
        for name, kind, value in [
            ("permission-guide", "-bool", "true"), ("menu-bar", "-bool", "true"),
            ("start-in-menu", "-bool", "false"), ("app-lock", "-bool", "false"),
            ("connect-at-launch", "-bool", "false"), ("tun-enabled", "-bool", "false"),
            ("auto-update-app", "-bool", "false"), ("reconnect-on-failure", "-bool", "false"),
            ("subscription-hours", "-int", "0"), ("language", "-string", "zh-CN"),
            ("palette", "-string", "system"),
        ]:
            command(["defaults", "write", DOMAIN, "weave.macos." + name, kind, value])
        check(QUAL not in (prefs() or {}) and OPT not in (prefs() or {}), "qualification was pre-seeded")
        self.event("synthetic-fixture", originalNoQualification=True, syntheticVaultSHA256=self.good_sha)

    def verify_vault(self, expected):
        self.begin("verify-vault")
        check(sha(self.vault) == expected, "fixture vault changed unexpectedly")

    def close_to_menu_and_sample(self, label):
        # Compare the already-loaded ordinary scene after the real external
        # 0.5.2 close-to-menu and allocator release; no claim that it never
        # constructed a window. Same synthetic vault and exact owned process.
        stage = label + "-close-main"
        self.begin(stage)
        row = self.native("close-main", self.current, self.pid, allowed_failure=True)
        self.event(stage, **row)
        check(native_pass(row) and row.get("singlePress") is True, "ordinary close interaction rejected")
        stage = label + "-legacy-menu-only"
        self.begin(stage)
        due = time.monotonic() + 18
        while time.monotonic() < due:
            row = self.native("cg-state", self.current, self.pid, allowed_failure=True, timeout=6)
            if actual_menu_only(row, self.pid):
                self.event(stage, **row)
                self.sample(label + "-legacy-menu-idle")
                return
            time.sleep(.25)
        self.event(stage, **row)
        raise RuntimeError("native observation not reached: " + stage)

    def run(self):
        self.launch(self.preview, "preview-ordinary")
        self.observe("preview-ordinary-library-ready", "ready-main", "readyMain")
        self.sample("preview-ordinary-idle")
        self.close_to_menu_and_sample("preview")
        self.begin("preview-legacy-menu-reopen")
        row = self.native("menu-open-main", self.current, self.pid, allowed_failure=True)
        self.event("preview-legacy-menu-reopen", **row)
        check(native_pass(row), "main menu interaction rejected")
        self.observe("preview-legacy-reopened-main", "ready-main", "readyMain")
        self.begin("settings-rail")
        row = self.native("settings", self.current, self.pid, allowed_failure=True)
        self.event("settings-rail", **row)
        check(native_pass(row), "settings interaction rejected")
        self.begin("ordinary-ui-opt-in")
        row = self.native("enable", self.current, self.pid, allowed_failure=True)
        self.event("ordinary-ui-opt-in", **row)
        check(native_pass(row), "lightweight opt-in interaction rejected")
        self.qualify(self.preview_sha, "real-preview-qualification")
        self.quit("preview-first-exit")
        self.verify_vault(self.good_sha)
        self.launch(self.preview, "preview-cold-before-any-menu", cold=True)
        self.sample("preview-cold-idle")
        self.begin("actual-status-menu-open")
        row = self.native("menu-open-main", self.current, self.pid, allowed_failure=True)
        self.event("actual-status-menu-open", **row)
        check(native_pass(row), "main menu interaction rejected")
        # Wait for the actual main library rail, not a sized placeholder.
        self.observe("restored-main-same-pid", "ready-main", "readyMain")
        self.begin("actual-status-menu-mini")
        row = self.native("menu-open-mini", self.current, self.pid, allowed_failure=True)
        self.event("actual-status-menu-mini", **row)
        check(native_pass(row), "mini menu interaction rejected")
        self.observe("restored-mini-same-pid", target="visibleMini")
        self.quit("preview-restored-main-mini-exit")
        self.verify_vault(self.good_sha)
        # No simulated marker: the current hash is the one written by preview UI.
        check((prefs() or {}).get(QUAL) == self.preview_sha, "old real qualification lost")
        self.launch(self.trial, "different-executable-first-ordinary")
        self.qualify(self.trial_sha, "requalified-by-real-ordinary-launch")
        self.sample("trial-ordinary-idle")
        self.close_to_menu_and_sample("trial")
        self.quit("trial-first-exit")
        self.launch(self.trial, "trial-cold-with-prior-window-restoration", cold=True)
        self.sample("trial-cold-idle")
        old_pid = self.pid
        self.begin("trial-reopen-request")
        command(["open", self.trial])  # real LaunchServices reopen, not a new process
        self.observe("launch-services-reopen-main")
        check(self.pid == old_pid, "reopen replaced process")
        self.quit("trial-reopen-exit")
        self.verify_vault(self.good_sha)
        check((prefs() or {}).get(QUAL) == self.trial_sha, "actual qualification drifted")

        # Real malformed UTF-8 item, in this new throwaway keychain only.
        self.begin("malformed-override-seed")
        command(["security", "add-generic-password", "-s", DOMAIN + ".override", "-a", "config",
                 "-X", "fffe", "-T", self.trial / "Contents/MacOS/WeaveMac", self.keychain])
        self.launch(self.trial, "malformed-override-ordinary-fallback")
        self.observe("malformed-override-ordinary-library-ready", "ready-main", "readyMain")
        self.verify_vault(self.good_sha)
        self.quit("malformed-override-exit")
        self.begin("malformed-override-remove")
        command(["security", "delete-generic-password", "-s", DOMAIN + ".override", "-a", "config", self.keychain])

        self.begin("empty-vault-seed")
        self.seed("empty"); empty_sha = sha(self.vault)
        self.launch(self.trial, "valid-empty-vault-ordinary-fallback")
        self.observe("empty-vault-ordinary-library-ready", "ready-main", "readyMain")
        self.verify_vault(empty_sha)
        self.quit("empty-vault-exit")
        self.begin("restored-vault")
        self.vault.write_bytes(self.good_vault)
        self.verify_vault(self.good_sha)

        self.launch(self.trial, "restored-readable-fixture-cold", cold=True)
        self.quit("restored-readable-fixture-exit")
        self.verify_vault(self.good_sha)

        # A genuinely locked synthetic item must not silently take the cold
        # route. Observe the actual ordinary window without interacting with
        # SecurityAgent, then retire our own fixture (forced cleanup is distinct).
        check((prefs() or {}).get(QUAL) == self.trial_sha, "protected fixture not qualified")
        self.check_fixture_keychain_status("locked-keychain-status-before", unlocked=True)
        self.begin("locked-keychain")
        command(["security", "lock-keychain", self.keychain])
        self.check_fixture_keychain_status("locked-keychain-status-after", unlocked=False)
        self.launch(self.trial, "locked-fixture-ordinary-window", cg_only=True)
        self.verify_vault(self.good_sha)
        self.quit("locked-fixture-retirement", cleanup=True)
        # Locked fixture is the last case. Do not answer or unlock a prompt.
        self.event("all-native-journeys", ok=True)

    def check_fixture_keychain_status(self, stage, *, unlocked):
        self.begin(stage)
        check(self.key_state() == self.fixture_key_state, "unknown keychain configuration")
        row = self.native("keychain-status", self.trial, allowed_failure=True)
        self.event(stage, **row)
        check(native_pass(row) and row.get("defaultUnlocked") is unlocked and
              type(row.get("defaultReadable")) is bool and
              (not unlocked or row["defaultReadable"]), "default fixture keychain status not established")

    def restore_preferences(self):
        # Exactly one scoped write when needed, only after process retirement.
        # No daemon restart, broad deletion, repeated overwrites or trust change.
        idle_product()
        if self.fixture_prefs:
            if self.prior_prefs is None:
                # Avoid issuing a delete against an already absent domain.
                if prefs() is not None:
                    command(["defaults", "delete", DOMAIN])
            else:
                prior_file = self.work / "prior.plist"
                prior_file.write_bytes(plistlib.dumps(self.prior_prefs))
                command(["defaults", "import", DOMAIN, prior_file])
        # The OS persists preference changes asynchronously. Observe two exact
        # typed reads with a small bounded settle interval; never treat an
        # unavailable read or non-empty unexpected domain as restored.
        consecutive = 0
        deadline = time.monotonic() + 5
        while True:
            delta = preference_delta(self.prior_prefs, prefs())
            self.last_native = safe_native("preferences-verify", delta)
            if not any(delta.values()):
                consecutive += 1
                if consecutive == 2:
                    idle_product()
                    self.event("preference-baseline-readback", **delta)
                    return
            else:
                consecutive = 0
            if time.monotonic() >= deadline:
                break
            time.sleep(.15)
        raise RuntimeError("preference baseline not restored")

    def before_retire_files(self):
        """Ordinary fixtures do not own live network changes."""

    def retire(self):
        # Restore only after all exact owned native processes are retired. Do
        # not delete a keychain or state while a protected prompt may be live.
        self.begin("retire-owned")
        if self.current is not None:
            self.quit("failure-retirement", cleanup=True)
        idle_product()
        self.cleanup["ownedProcessRetired"] = True
        self.begin("retire-keychain")
        check(hasattr(self, "prior_default") and hasattr(self, "prior_search"),
              "fixture baseline not observed")
        if self.created_keychain:
            current = self.key_state()
            # Known partially initialized setup configurations only.
            original = (self.prior_default, self.prior_search)
            fixture = getattr(self, "fixture_key_state", None)
            if fixture is not None:
                check(current in [fixture, original], "keychain configuration changed independently")
            else:
                def owned_chain(p):
                    return Path(p).parent == self.work and Path(p).name in {
                        self.keychain.name, self.keychain.name+"-db"}
                check((current[0] == original[0] or owned_chain(current[0])) and
                      (current[1] == original[1] or (len(current[1]) == 1 and owned_chain(current[1][0]))),
                      "unknown keychain configuration")
            command(["security", "default-keychain", "-d", "user", "-s", self.prior_default])
            command(["security", "list-keychains", "-d", "user", "-s", *self.prior_search])
            check(self.key_state() == original, "keychain baseline not restored")
            command(["security", "delete-keychain", self.keychain])
            check(self.key_state() == original, "keychain baseline drift after retirement")
        else:
            # Even a capability/refusal with no fixture creation must verify
            # the actually read baseline, not assert cleanup from flags alone.
            check(self.key_state() == (self.prior_default, self.prior_search),
                  "keychain baseline not restored")
            check(not self.keychain.exists() and not self.keychain.is_symlink() and
                  not Path(str(self.keychain) + "-db").exists() and
                  not Path(str(self.keychain) + "-db").is_symlink(), "unknown keychain configuration")
        self.cleanup["keychainRestored"] = True
        self.begin("retire-preferences")
        check(hasattr(self, "prior_prefs"), "fixture baseline not observed")
        self.restore_preferences()
        self.cleanup["preferencesRestored"] = True
        # Connected fixtures may still need their owned restoration journal.
        # Retire independent keychain/preferences first, then require exact
        # network state before deleting the fixture support directory.
        self.before_retire_files()
        self.begin("retire-files")
        if self.created_support:
            check(self.support.is_dir() and not self.support.is_symlink(), "fixture support changed unexpectedly")
            if self.preexisting_empty_support:
                for entry in self.support.iterdir():
                    if entry.is_dir() and not entry.is_symlink(): shutil.rmtree(entry)
                    else: entry.unlink()
            else:
                shutil.rmtree(self.support)
            if self.saved_state.exists():
                check(self.saved_state.is_dir() and not self.saved_state.is_symlink(), "unexpected saved-state path")
                shutil.rmtree(self.saved_state)
        support_restored = (self.support.is_dir() and not any(self.support.iterdir())) if self.preexisting_empty_support else not self.support.exists()
        check(support_restored and not self.support.is_symlink() and
              not self.saved_state.exists() and not self.saved_state.is_symlink(), "fixture state not retired")
        self.cleanup["fixtureFilesRetired"] = True
        self.begin("retire-proxy")
        if hasattr(self, "proxy"):
            self.cleanup["proxyBaselineUnchanged"] = hashlib.sha256(command(["scutil", "--proxy"]).stdout).hexdigest() == self.proxy
        check(all(self.cleanup.values()), "cleanup not established")


def main():
    privacy_preflight()
    check(len(sys.argv) == 4, "usage: journey.py preview.app trial.app evidence")
    root = Path(__file__).resolve().parents[2]
    preview, trial, out = [Path(x).resolve() for x in sys.argv[1:]]
    runner = Path(os.environ["RUNNER_TEMP"]).resolve()
    check(preview.parent.parent == root/"build" and preview.name == "Weave.app" and
          preview.parent.name.startswith("package."), "wrong existing preview package")
    check(trial.parent.parent == runner/"weave-trial" and trial.name == "Weave.app" and
          trial.parent.name.startswith("package."), "wrong existing trial package")
    check(out == runner/"weave-launch"/"lightweight", "wrong exclusive evidence directory")
    out.mkdir(parents=True, exist_ok=False)
    work = Path(tempfile.mkdtemp(prefix="weave-lite-fixture.", dir=runner))
    j = Journey(preview, trial, out, work)
    error = None
    try:
        j.setup()
        j.run()
    except Exception as e:
        error = type(e).__name__ + ": " + str(e)
        # Do not put arbitrary command arguments (including synthetic key) or raw stderr
        # into the public artifact. RuntimeError reasons above are fixed safe strings.
        if not isinstance(e, RuntimeError):
            error = type(e).__name__
        j.event("native-hold", reason=error)
        j.report_failure("journey-hold", e)
    finally:
        try:
            j.retire()
        except Exception as e:
            j.event("cleanup-hold", reason=str(e) if isinstance(e, RuntimeError) else type(e).__name__)
            j.report_failure("cleanup-hold", e)
            error = error or "fixture cleanup not established"
        j.save()
        if all(j.cleanup.values()):
            shutil.rmtree(work)
    check(error is None, "native lightweight journey failed; see scalar evidence")
    print("PASS native lightweight cold, real opt-in, requalification, reopen and fixture retirement")


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as e:
        print("HOLD:", str(e), file=sys.stderr)
        sys.exit(1)
