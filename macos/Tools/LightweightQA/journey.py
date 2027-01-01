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
    return command(["pgrep", "-x", name], allow_error=True).returncode == 0


def prefs():
    result = command(["defaults", "export", DOMAIN, "-"], allow_error=True)
    if result.returncode != 0:
        # Only the standard missing-domain result permits an initially absent domain.
        check(b"does not exist" in result.stderr or b"not found" in result.stderr, "cannot read fixture preference domain")
        return None
    value = plistlib.loads(result.stdout)
    check(isinstance(value, dict), "invalid preference domain")
    return value


def idle_product():
    check(not any(exists_process(n) for n in ("WeaveMac", "mihomo", "WeaveCoreServiceHost")),
          "pre-existing Weave or service process")


class Journey:
    def __init__(self, preview, trial, out, work):
        self.preview, self.trial, self.out, self.work = preview, trial, out, work
        self.probe = work / "probe"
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
        self.cleanup = {"ownedProcessRetired": False, "preferencesRestored": False,
                        "keychainRestored": False, "fixtureFilesRetired": False,
                        "proxyBaselineUnchanged": False}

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
        except Exception:
            row = {"ok": False, "reason": "no native JSON"}
        check(isinstance(row, dict), "invalid native response")
        row["nativeExit"] = r.returncode
        if not allowed_failure:
            check(r.returncode == 0 and row.get("ok") is True, f"{action}: native gate failed ({r.returncode})")
        return row

    def observe(self, stage, action="state", target="visibleMain", *, wait=18):
        deadline = time.monotonic() + wait
        while time.monotonic() < deadline:
            row = self.native(action, self.current, self.pid, allowed_failure=True, timeout=6)
            if row.get("ok") and row.get(target, 0) >= 1:
                self.event(stage, **row)
                return row
            time.sleep(.25)
        self.event(stage, **row)
        raise RuntimeError("native observation not reached: " + stage)

    def launch(self, app, stage, *, cold=False, cg_only=False):
        idle_product()
        self.current, self.pid = app, None
        if cold:
            # Observer is armed before the one actual LaunchServices launch.
            with subprocess.Popen([str(self.probe), "watch-cold", str(app), "0"],
                                  stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True) as watch:
                try:
                    with selectors.DefaultSelector() as sel:
                        sel.register(watch.stdout, selectors.EVENT_READ)
                        check(bool(sel.select(timeout=10)), "cold observer was not armed")
                    check(watch.stdout.readline().strip() == "READY", "cold observer rejected preflight")
                    command(["open", "-n", app])
                    raw, _ = watch.communicate(timeout=38)
                    row = json.loads(raw)
                    self.pid = row.get("pid")
                    self.event(stage, **row, nativeExit=watch.returncode)
                    check(watch.returncode == 0 and row.get("ok") is True, "cold native window census failed")
                finally:
                    if watch.poll() is None:
                        watch.terminate()
                        watch.wait(timeout=5)
        else:
            command(["open", "-n", app])
            limit = time.monotonic() + 12
            while time.monotonic() < limit:
                row = self.native("pid", app, allowed_failure=True, timeout=4)
                if row.get("ok"):
                    self.pid = row["pid"]
                    break
                time.sleep(.15)
            check(self.pid is not None, "owned process never appeared")
            self.observe(stage, "cg-state" if cg_only else "state")
        check(isinstance(self.pid, int) and self.pid > 1, "invalid owned pid")

    def quit(self, stage, *, cleanup=False):
        if self.current is None:
            return
        app = self.current
        if self.pid is None:
            row = self.native("pid", app, allowed_failure=True)
            self.pid = row.get("pid")
        pid = self.pid
        if pid is None:
            # An open request may have reached LaunchServices before our first
            # observer failed. Do not remove its fixture while launch ownership
            # could be unresolved. Wait for the actual owned native process, else
            # fail closed and preserve the fixture for disposable host retirement.
            raise RuntimeError("owned launch retirement cannot establish PID")
        def gone():
            return not self.native("pid", app, pid, allowed_failure=True, timeout=4).get("ok", False)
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
        self.event(stage, pid=pid, normalRequested=normal.get("ok") is True,
                   forced=forced, retired=True)
        self.current, self.pid = None, None
        if not cleanup:
            check(normal.get("ok") is True and not forced, "ordinary exit did not retire normally")

    def qualify(self, identity, stage):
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
        # Same physical fixture, idle only. Never attribute unrelated helpers.
        for i in range(4):
            idle = not any(exists_process(n) for n in ("mihomo", "WeaveCoreServiceHost"))
            check(idle, "idle resource fixture unexpectedly started a service")
            check(self.native("pid", self.current, self.pid).get("pid") == self.pid, "sample lost app")
            rss = int(scalar(["ps", "-o", "rss=", "-p", str(self.pid)]))
            check(rss > 0, "missing RSS")
            try:
                footprint = command(["footprint", "-p", str(self.pid)], timeout=12, allow_error=True)
            except subprocess.TimeoutExpired:
                footprint = subprocess.CompletedProcess([], 124, b"", b"")
            matches = re.findall(r"(?m)^\s*Footprint:\s*([\d.]+)\s*(KB|MB|GB|B)\b",
                                 footprint.stdout.decode(errors="replace"))
            mib = None
            if footprint.returncode == 0 and len(matches) == 1:
                n, unit = matches[0]
                mib = float(n) * {"KB": 1/1024, "MB": 1, "GB": 1024, "B": 1/1048576}[unit]
            self.memory.append({"stage": stage, "index": i, "pid": self.pid, "appRSSKiB": rss,
                                "appPhysicalFootprintMiB": mib, "footprintExit": footprint.returncode,
                                "ownedCoreAndHostCount": 0})
            self.save()
            time.sleep(.5)

    def seed(self, mode="full"):
        command([self.probe, "seed", self.work / "fixture.key", self.vault, mode])

    def setup(self):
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
        command(["swiftc", Path(__file__).with_name("probe.swift"), "-o", self.probe], timeout=60)
        if not self.preexisting_empty_support:
            self.support.mkdir(mode=0o700, parents=True)
        self.created_support = True
        key = secrets.token_bytes(32)
        key_file = self.work / "fixture.key"
        key_file.write_bytes(key); key_file.chmod(0o600)
        self.seed()
        self.good_vault = self.vault.read_bytes()
        self.good_sha = sha(self.vault)
        self.password = secrets.token_hex(16)
        command(["security", "create-keychain", "-p", self.password, self.keychain])
        self.created_keychain = True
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
        check(sha(self.vault) == expected, "fixture vault changed unexpectedly")

    def run(self):
        self.launch(self.preview, "preview-ordinary")
        self.observe("preview-ordinary-library-ready", "ready-main", "readyMain")
        self.sample("preview-ordinary-idle")
        row = self.native("settings", self.current, self.pid, allowed_failure=True)
        self.event("settings-rail", **row)
        check(row.get("ok") and row["nativeExit"] == 0, "settings interaction rejected")
        row = self.native("enable", self.current, self.pid, allowed_failure=True)
        self.event("ordinary-ui-opt-in", **row)
        check(row.get("ok") and row["nativeExit"] == 0, "lightweight opt-in interaction rejected")
        self.qualify(self.preview_sha, "real-preview-qualification")
        self.quit("preview-first-exit")
        self.verify_vault(self.good_sha)
        self.launch(self.preview, "preview-cold-before-any-menu", cold=True)
        self.sample("preview-cold-idle")
        row = self.native("menu-open-main", self.current, self.pid, allowed_failure=True)
        self.event("actual-status-menu-open", **row)
        check(row.get("ok") and row["nativeExit"] == 0, "main menu interaction rejected")
        self.observe("restored-main-same-pid")
        row = self.native("menu-open-mini", self.current, self.pid, allowed_failure=True)
        self.event("actual-status-menu-mini", **row)
        check(row.get("ok") and row["nativeExit"] == 0, "mini menu interaction rejected")
        self.observe("restored-mini-same-pid", target="visibleMini")
        self.quit("preview-restored-main-mini-exit")
        self.verify_vault(self.good_sha)
        # No simulated marker: the current hash is the one written by preview UI.
        check((prefs() or {}).get(QUAL) == self.preview_sha, "old real qualification lost")
        self.launch(self.trial, "different-executable-first-ordinary")
        self.qualify(self.trial_sha, "requalified-by-real-ordinary-launch")
        self.sample("trial-ordinary-idle")
        self.quit("trial-first-exit")
        self.launch(self.trial, "trial-cold-with-prior-window-restoration", cold=True)
        self.sample("trial-cold-idle")
        old_pid = self.pid
        command(["open", self.trial])  # real LaunchServices reopen, not a new process
        self.observe("launch-services-reopen-main")
        check(self.pid == old_pid, "reopen replaced process")
        self.quit("trial-reopen-exit")
        self.verify_vault(self.good_sha)
        check((prefs() or {}).get(QUAL) == self.trial_sha, "actual qualification drifted")

        # Real malformed UTF-8 item, in this new throwaway keychain only.
        command(["security", "add-generic-password", "-s", DOMAIN + ".override", "-a", "config",
                 "-X", "fffe", "-T", self.trial / "Contents/MacOS/WeaveMac", self.keychain])
        self.launch(self.trial, "malformed-override-ordinary-fallback")
        self.observe("malformed-override-ordinary-library-ready", "ready-main", "readyMain")
        self.verify_vault(self.good_sha)
        self.quit("malformed-override-exit")
        command(["security", "delete-generic-password", "-s", DOMAIN + ".override", "-a", "config", self.keychain])

        self.seed("empty"); empty_sha = sha(self.vault)
        self.launch(self.trial, "valid-empty-vault-ordinary-fallback")
        self.observe("empty-vault-ordinary-library-ready", "ready-main", "readyMain")
        self.verify_vault(empty_sha)
        self.quit("empty-vault-exit")
        self.vault.write_bytes(self.good_vault)
        self.verify_vault(self.good_sha)

        self.launch(self.trial, "restored-readable-fixture-cold", cold=True)
        self.quit("restored-readable-fixture-exit")
        self.verify_vault(self.good_sha)

        # A genuinely locked synthetic item must not silently take the cold
        # route. Observe the actual ordinary window without interacting with
        # SecurityAgent, then retire our own fixture (forced cleanup is distinct).
        check((prefs() or {}).get(QUAL) == self.trial_sha, "protected fixture not qualified")
        command(["security", "lock-keychain", self.keychain])
        self.launch(self.trial, "locked-fixture-ordinary-window", cg_only=True)
        self.verify_vault(self.good_sha)
        self.quit("locked-fixture-retirement", cleanup=True)
        # Locked fixture is the last case. Do not answer or unlock a prompt.
        self.event("all-native-journeys", ok=True)

    def retire(self):
        # Restore only after all exact owned native processes are retired. Do
        # not delete a keychain or state while a protected prompt may be live.
        if self.current is not None:
            self.quit("failure-retirement", cleanup=True)
        idle_product()
        self.cleanup["ownedProcessRetired"] = True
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
        self.cleanup["keychainRestored"] = True
        if self.fixture_prefs:
            if self.prior_prefs is None:
                command(["defaults", "delete", DOMAIN])
            else:
                prior_file = self.work / "prior.plist"
                prior_file.write_bytes(plistlib.dumps(self.prior_prefs))
                command(["defaults", "import", DOMAIN, prior_file])
            check(prefs() == self.prior_prefs, "preference baseline not restored")
        self.cleanup["preferencesRestored"] = True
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
            check(support_restored and not self.saved_state.exists(), "fixture state not retired")
        self.cleanup["fixtureFilesRetired"] = True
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
    finally:
        try:
            j.retire()
        except Exception as e:
            j.event("cleanup-hold", reason=str(e) if isinstance(e, RuntimeError) else type(e).__name__)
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
