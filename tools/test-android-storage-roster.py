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
    b200 = ('io.weave.client.subscription.QrImageReaderIntegrationTest#largePhotoAndOwnedBitmapDecodeTheSameUnicodePayload', 'io.weave.client.subscription.QrLumaIntegrationTest#imageStripsMatchKotlinAndRespectOutputBoundaries', 'io.weave.client.subscription.QrLumaIntegrationTest#importsLargePngAndComparesLuminancePathsOnArt', 'io.weave.client.transfer.DavIncomingStageAndroidTest#realAtomicFilesKeepOldAndNewVersionsAcrossFailedAndConfirmedPublication')

    @staticmethod
    def event(identity, code):
        cls, method = identity.split("#")
        return f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: {code}\n"

    def transcript(self, names):
        return "".join(self.event(name, 1) + self.event(name, 0) for name in names) + f"OK ({len(names)} tests)\n"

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

    def test_build198_exact_added_storage_identity_and_stale_171_fail(self):
        added = "io.weave.client.subscription.SubscriptionStoreIntegrationTest#incompleteCounterReceiptKeepsQuotaAlertWhileExpiryAdvances"
        b199 = "io.weave.client.routing.RemoteRuleSetStoreIntegrationTest#ruleSetNameAtSupplementaryBoundarySurvivesEncryptedIndexRoundTrip"
        self.assertEqual(verifier.EXPECTED_COUNT, 177)
        self.assertEqual(len(self.names), 177)
        self.assertEqual(self.names.count(added), 1)
        self.assertEqual(self.names.count(b199), 1)
        b199_names = [name for name in self.names if name not in self.b200]
        self.assertEqual(len(b199_names), 173)
        b198_names = [name for name in b199_names if name != b199]
        self.assertEqual(len(b198_names), 172)
        old_names = [name for name in b198_names if name != added]
        self.assertEqual(len(old_names), 171)
        actual = self.transcript(self.names)
        for candidate in (
            self.transcript(old_names),
            actual.replace(self.event(added, 1), ""),
            actual.replace(self.event(added, 0), ""),
            actual + self.event(added, 1),
            actual + self.event(added, 0),
            actual.replace("OK (177 tests)", "OK (171 tests)"),
            actual.replace(added.split("#")[1], "staleQuotaReceipt"),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(self.roster, candidate)
        with self.assertRaises(ValueError):
            verifier.verify("\n".join(old_names), actual)

    def test_build199_exact_rule_set_identity_and_stale_172_fail(self):
        added = "io.weave.client.routing.RemoteRuleSetStoreIntegrationTest#ruleSetNameAtSupplementaryBoundarySurvivesEncryptedIndexRoundTrip"
        self.assertEqual(verifier.EXPECTED_COUNT, 177)
        self.assertEqual(len(self.names), 177)
        self.assertEqual(self.names.count(added), 1)
        prior = [name for name in self.names if name != added and name not in self.b200]
        self.assertEqual(len(prior), 172)
        actual = self.transcript(self.names)
        for candidate in (
            self.transcript(prior),
            actual.replace(self.event(added, 1), ""),
            actual.replace(self.event(added, 0), ""),
            actual + self.event(added, 1),
            actual + self.event(added, 0),
            actual.replace("OK (177 tests)", "OK (172 tests)"),
            actual.replace(added.split("#")[1], "staleRuleSetNameReceipt"),
            self.transcript(prior + ["io.weave.fixture.Unrelated#bad"]),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(self.roster, candidate)
        with self.assertRaises(ValueError):
            verifier.verify("\n".join(prior), actual)

    def test_build200_exact_new_four_and_stale_173_fail(self):
        self.assertEqual(verifier.EXPECTED_COUNT, 177)
        self.assertEqual(len(self.names), 177)
        prior = [name for name in self.names if name not in self.b200]
        self.assertEqual(len(prior), 173)
        actual = self.transcript(self.names)
        with self.assertRaises(ValueError):
            verifier.verify(self.roster, self.transcript(prior))
        with self.assertRaises(ValueError):
            verifier.verify(self.roster, actual.replace("OK (177 tests)", "OK (173 tests)"))
        for added in self.b200:
            self.assertEqual(self.names.count(added), 1)
            for candidate in (
                actual.replace(self.event(added, 1), ""),
                actual.replace(self.event(added, 0), ""),
                actual + self.event(added, 1),
                actual + self.event(added, 0),
                actual.replace(added.split("#")[1], "unrelatedReceipt"),
            ):
                with self.assertRaises(ValueError):
                    verifier.verify(self.roster, candidate)
        with self.assertRaises(ValueError):
            verifier.verify("\n".join(prior), actual)

    def test_missing_summary_or_invalid_roster_fails(self):
        actual = self.transcript(self.names)
        for roster, result in (
            (self.roster, actual.replace(f"OK ({verifier.EXPECTED_COUNT} tests)", "")),
            ("\n".join(self.names[:154]), actual),
            ("\n".join(self.names[:-1] + self.names[:1]), actual),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(roster, result)


if __name__ == "__main__":
    unittest.main()
