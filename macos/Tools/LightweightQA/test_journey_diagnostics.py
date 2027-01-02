"""Pure host-independent regression checks, no Apple APIs or real subprocesses."""
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from contextlib import redirect_stderr
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("weave_lite_journey_test", Path(__file__).with_name("journey.py"))
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)


def completed(code=0, stdout=b""):
    return subprocess.CompletedProcess([], code, stdout, b"")


class Diagnostics(unittest.TestCase):
    def fresh(self):
        j = m.Journey.__new__(m.Journey)
        j.rows, j.memory, j.cleanup = [], [], {}
        j.phase, j.last_native = "initial", None
        j.save = lambda: None
        return j

    def test_process_census_unknown_is_not_absence(self):
        for code, present in [(0, True), (1, False)]:
            with patch.object(m, "command", return_value=completed(code)):
                self.assertIs(m.exists_process("WeaveMac"), present)
        for code in (2, 3, -9):
            with patch.object(m, "command", return_value=completed(code)):
                with self.assertRaisesRegex(RuntimeError, "process census unavailable"):
                    m.exists_process("WeaveMac")

    def test_observation_checks_native_exit_exact_pid_and_real_integer(self):
        for row in (
            {"ok": True, "nativeExit": 1, "pid": 42, "visibleMain": 1},
            {"ok": True, "nativeExit": 0, "pid": 43, "visibleMain": 1},
            {"ok": True, "nativeExit": 0, "pid": 42, "visibleMain": True},
            {"ok": 1, "nativeExit": 0, "pid": 42, "visibleMain": 1},
        ):
            j = self.fresh()
            j.current, j.pid = Path("fixture"), 42
            with patch.object(j, "native", return_value=row), patch.object(m.time, "monotonic", side_effect=[0, 0.1, 19]), patch.object(m.time, "sleep"):
                with self.assertRaisesRegex(RuntimeError, "native observation not reached"):
                    j.observe("preview-ordinary")
        j = self.fresh()
        j.current, j.pid = Path("fixture"), 42
        good = {"ok": True, "nativeExit": 0, "pid": 42, "visibleMain": 1}
        with patch.object(j, "native", return_value=good):
            self.assertEqual(j.observe("preview-ordinary"), good)

    def test_ordinary_menu_only_requires_exact_owned_native_and_typed_visibility(self):
        good = {"ok": True, "nativeExit": 0, "pid": 42, "visibleMain": 0,
                "visibleMini": 0, "dockAccessory": True}
        self.assertTrue(m.actual_menu_only(good, 42))
        for key, value in (("pid", 43), ("nativeExit", 1), ("ok", 1), ("visibleMain", True),
                           ("visibleMini", 1), ("visibleMain", 1), ("dockAccessory", 1),
                           ("dockAccessory", False)):
            self.assertFalse(m.actual_menu_only(dict(good, **{key: value}), 42))
        row = m.safe_native("close-main", dict(good, regularDockSamples=2, dockRegular=False,
                                                arbitrary="do not expose"))
        self.assertIs(row["dockAccessory"], True)
        self.assertIs(row["dockRegular"], False)
        self.assertEqual(row["regularDockSamples"], 2)
        self.assertNotIn("pid", row)
        self.assertNotIn("arbitrary", row)

    def test_no_json_nonzero_and_unexpected_reason_are_not_retirement(self):
        for row in (
            {"ok": False, "nativeExit": 1, "reason": "no native JSON"},
            {"ok": False, "nativeExit": 2, "reason": "unique exact owned app missing"},
            {"ok": True, "nativeExit": 0, "pid": 43},
        ):
            j = self.fresh()
            j.current, j.pid = Path("fixture"), 42
            with patch.object(j, "native", return_value=row) as native:
                with self.assertRaisesRegex(RuntimeError, "retirement observation invalid"):
                    j.quit("failure-retirement", cleanup=True)
                self.assertEqual(native.call_count, 1)
                self.assertEqual(j.current, Path("fixture"))
                self.assertEqual(j.pid, 42)
        j = self.fresh()
        j.current, j.pid = Path("fixture"), 42
        absent = {"ok": False, "nativeExit": 1, "reason": "unique exact owned app missing"}
        with patch.object(j, "native", return_value=absent), patch.object(m, "idle_product") as idle:
            j.quit("failure-retirement", cleanup=True)
            idle.assert_called_once()
            self.assertIsNone(j.current)

    def fixture(self, temp):
        p = Path(temp)
        preview, trial = p/"preview"/"Weave.app", p/"trial"/"Weave.app"
        source = "a"*40
        for app, kind, content in [(preview, "ad-hoc-preview", b"preview"), (trial, "identity-signed", b"trial")]:
            (app/"Contents/MacOS").mkdir(parents=True)
            (app/"Contents/Resources").mkdir()
            (app/"Contents/MacOS/WeaveMac").write_bytes(content)
            (app.parent/"manifest.json").write_text(json.dumps({"source_commit":source, "source_dirty":False,
                         "architecture":"arm64", "signing":kind, "notarized":False}))
            (app/"Contents/Resources/build-info.json").write_text(json.dumps(
                {"commit":source,"dirty":False,"architecture":"arm64"}))
        out, work = p/"out", p/"work"
        out.mkdir(); work.mkdir()
        j = m.Journey(preview, trial, out, work)
        j.support, j.saved_state = p/"support", p/"savedstate"
        j.vault = j.support/"subscriptions.enc"
        return j, source

    def test_permission_refusal_precedes_fixture_mutations_and_restores_real_baseline(self):
        with tempfile.TemporaryDirectory() as temp:
            j, source = self.fixture(temp)
            calls = []
            def command(args, **kwargs):
                calls.append(tuple(str(x) for x in args))
                return completed(0, b"synthetic-proxy")
            cap = {"ok":False, "nativeExit":1, "axTrusted":False, "cgAllowed":True}
            with patch.dict(os.environ, {"GITHUB_SHA":source}), patch.object(m, "command", side_effect=command), patch.object(m, "scalar", return_value=source), patch.object(m, "prefs", return_value=None), patch.object(m, "idle_product"), patch.object(j, "key_state", return_value=("original",["original"])), patch.object(j, "native", return_value=cap):
                with self.assertRaisesRegex(RuntimeError, "native observer permissions unavailable"):
                    j.setup()
                self.assertFalse(j.support.exists())
                self.assertFalse(j.keychain.exists())
                self.assertFalse(j.created_support or j.created_keychain or j.fixture_prefs)
                self.assertFalse((j.work/"fixture.key").exists())
                self.assertTrue(any(c[0]=="swiftc" for c in calls))
                self.assertFalse(any(c[0] in ("security","defaults","open") for c in calls), calls)
                j.retire()
                self.assertTrue(all(j.cleanup.values()))
                self.assertFalse(any(c[0] in ("security","defaults","open") for c in calls), calls)

    def test_unknown_baseline_or_drift_not_certified(self):
        with tempfile.TemporaryDirectory() as temp:
            j, _ = self.fixture(temp)
            j.prior_default, j.prior_search = "original", ["original"]
            with patch.object(m, "idle_product"), patch.object(j, "key_state", return_value=("different",["different"])):
                with self.assertRaisesRegex(RuntimeError, "keychain baseline not restored"):
                    j.retire()
                self.assertFalse(j.cleanup["keychainRestored"])
            j, _ = self.fixture(temp + "/nested")
            with patch.object(m, "idle_product"):
                with self.assertRaisesRegex(RuntimeError, "fixture baseline not observed"):
                    j.retire()
                self.assertFalse(j.cleanup["keychainRestored"])

    def test_empty_export_and_typed_preference_comparison(self):
        import plistlib
        with patch.object(m, "command", return_value=completed(0, plistlib.dumps({}))):
            self.assertIsNone(m.prefs())
        self.assertEqual(m.preference_delta(None, {}), {
            "missingPreferenceKeys":0, "extraPreferenceKeys":0, "changedPreferenceValues":0})
        self.assertEqual(m.preference_delta({"one": True, "old":"x"}, {"one":1, "extra":"x"}), {
            "missingPreferenceKeys":1, "extraPreferenceKeys":1, "changedPreferenceValues":1})

    def test_preference_restore_waits_for_two_exact_typed_reads_and_writes_once(self):
        with tempfile.TemporaryDirectory() as temp:
            j, _ = self.fixture(temp)
            j.prior_prefs, j.fixture_prefs = {"original": True}, True
            rows = [{"original":1}, {"original":True}, {"original":1},
                    {"original":True}, {"original":True}]
            with patch.object(m, "prefs", side_effect=rows) as read, patch.object(m, "idle_product"), patch.object(m, "command", return_value=completed()) as cmd, patch.object(m.time, "sleep"):
                j.restore_preferences()
                self.assertEqual(read.call_count, 5)
                self.assertEqual(cmd.call_count, 1)
                self.assertEqual(cmd.call_args.args[0][:3], ["defaults", "import", m.DOMAIN])
                self.assertEqual(j.rows[-1]["changedPreferenceValues"], 0)

    def test_preference_mismatch_or_no_mutation_drift_cannot_pass(self):
        for changed in (False, True):
            j = self.fresh()
            j.prior_prefs, j.fixture_prefs = None, changed
            with patch.object(m,"idle_product"), patch.object(m,"prefs", return_value={"unexpected":True}), patch.object(m,"command", return_value=completed()) as cmd, patch.object(m.time,"monotonic",side_effect=[0,6]), patch.object(m.time,"sleep"):
                with self.assertRaisesRegex(RuntimeError, "preference baseline not restored"):
                    j.restore_preferences()
                self.assertEqual(cmd.call_count, int(changed))
                self.assertEqual(j.last_native["extraPreferenceKeys"],1)
                self.assertNotIn("unexpected", str(j.last_native))

    def test_fixture_status_must_match_exact_observed_keychain_and_lock_bit(self):
        j = self.fresh()
        j.trial = Path("fixture")
        j.fixture_key_state = ("default", ["default"])
        for row in ({"ok":True,"nativeExit":0,"defaultUnlocked":True,"defaultReadable":True},
                    {"ok":True,"nativeExit":0,"defaultUnlocked":False},
                    {"ok":True,"nativeExit":2,"defaultUnlocked":False,"defaultReadable":True}):
            with patch.object(j, "key_state", return_value=j.fixture_key_state), patch.object(j, "native", return_value=row):
                with self.assertRaisesRegex(RuntimeError, "default fixture keychain status not established"):
                    j.check_fixture_keychain_status("locked-keychain-status-after", unlocked=False)
        with patch.object(j, "key_state", return_value=("different",["different"])), patch.object(j,"native") as native:
            with self.assertRaisesRegex(RuntimeError,"unknown keychain configuration"):
                j.check_fixture_keychain_status("locked-keychain-status-after", unlocked=False)
            native.assert_not_called()
        locked = {"ok":True,"nativeExit":0,"defaultUnlocked":False,"defaultReadable":True}
        with patch.object(j,"key_state",return_value=j.fixture_key_state), patch.object(j,"native",return_value=locked):
            j.check_fixture_keychain_status("locked-keychain-status-after",unlocked=False)

    def test_unprivileged_physical_ledger_distinguishes_exact_measurement_refusal_and_bad_scope(self):
        value = {"ok": True, "residentBytes": 74000 * 1024, "physicalBytes": 45 * 1048576}
        self.assertEqual(m.physical_ledger(completed(0, json.dumps(value).encode())), (45.0, 0))
        self.assertEqual(m.physical_ledger(completed(1, b'{"ok":false,"osError":1}')), (None, 1))
        for reply in (completed(64, b""), completed(0, b'{"ok":true,"residentBytes":1,"physicalBytes":0}'),
                      completed(0, b'{"ok":true,"residentBytes":1,"physicalBytes":true}'),
                      completed(1, json.dumps(value).encode())):
            with self.assertRaisesRegex(RuntimeError,"native resource observation invalid"):
                m.physical_ledger(reply)

    def test_safe_diagnostics_only_fixed_fields(self):
        secret = "fake-secret/value-from-subprocess"
        j = self.fresh()
        j.phase = "setup-observer-capability"
        j.last_native = m.safe_native("capabilities", {
            "nativeExit":1, "ok":False, "axTrusted":False, "cgAllowed":True,
            "reason":secret, "password":secret, "pid":12345, "arbitrary":secret,
            "samples":10**50})
        stream = io.StringIO()
        with redirect_stderr(stream):
            j.report_failure("journey-hold", RuntimeError(secret))
        line = stream.getvalue()
        self.assertNotIn(secret, line)
        self.assertNotIn("password", line)
        self.assertNotIn("12345", line)
        self.assertNotIn("samples", line)
        self.assertIn('"phase": "setup-observer-capability"', line)
        self.assertIn('"axTrusted": false', line)
        self.assertIn('"cgAllowed": true', line)
        self.assertIn("unclassified-runtime-error", line)
        self.assertEqual(m.safe_error_code(RuntimeError("security: exit 47")), "command-security-exit-47")
        self.assertEqual(m.safe_error_code(RuntimeError("native observer permissions unavailable")), "observer-permission")


if __name__ == "__main__":
    unittest.main(verbosity=2)
