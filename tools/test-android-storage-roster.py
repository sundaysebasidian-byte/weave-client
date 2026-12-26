#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import unittest

spec = importlib.util.spec_from_file_location("storage_roster", Path(__file__).with_name("verify-android-storage-roster.py"))
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)


class StorageRosterTests(unittest.TestCase):
    roster = Path(__file__).with_name("android-storage-test-roster.txt").read_text()
    names = roster.splitlines()

    @staticmethod
    def event(identity, code):
        cls, method = identity.split("#")
        return f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: {code}\n"

    def transcript(self, names):
        return "".join(self.event(name, 1) + self.event(name, 0) for name in names) + "OK (171 tests)\n"

    def test_exact_roster_passes(self):
        verifier.verify(self.roster, self.transcript(self.names))

    def test_stale_count_and_same_count_replacement_fail(self):
        for names in (self.names[:154], self.names[:-1] + ["io.weave.fixture.Unrelated#bad"]):
            with self.assertRaises(ValueError):
                verifier.verify(self.roster, self.transcript(names))

    def test_duplicate_skip_and_unstarted_pass_fail(self):
        actual = self.transcript(self.names)
        for changed in (
            actual + self.event(self.names[0], 1),
            actual.replace(self.event(self.names[0], 0), self.event(self.names[0], -2)),
            actual.replace(self.event(self.names[0], 1), ""),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(self.roster, changed)

    def test_missing_summary_or_invalid_roster_fails(self):
        actual = self.transcript(self.names)
        for roster, result in (
            (self.roster, actual.replace("OK (171 tests)", "")),
            ("\n".join(self.names[:154]), actual),
            ("\n".join(self.names[:-1] + self.names[:1]), actual),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(roster, result)


if __name__ == "__main__":
    unittest.main()
