#!/usr/bin/env python3
"""Disposable transaction controls for the user-local development installer."""
import importlib.util
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

path=Path(__file__).with_name("install-local.py")
spec=importlib.util.spec_from_file_location("installer",path)
I=importlib.util.module_from_spec(spec)
spec.loader.exec_module(I)

class LocalUpgradeTransaction(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(prefix="weave-install-transaction-")
        self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        self.env=patch.dict(os.environ,{"XDG_DATA_HOME":str(self.root/"data")})
        self.env.start()
        self.addCleanup(self.env.stop)
        # Synthetic payload bytes only; test the internal transaction, never
        # execute or claim these are ELF binaries. Actual architecture and
        # GUI launch are checked separately in test-install.sh.
        self.i=I.Installation("install")
        self.i.install(b"synthetic-version-A",b"icon")
        self.i.install(b"synthetic-version-B",b"icon")

    def assert_failed_upgrade_restores_both(self, member):
        current=self.i.read_owned()
        prior=self.i.read_previous_raw()
        target=self.i.files[member][0]
        real=I.atomic_write
        failed=False
        def fail_once(path,data,mode):
            nonlocal failed
            if path==target and not failed:
                failed=True
                raise OSError("synthetic ordinary write failure")
            return real(path,data,mode)
        with patch.object(I,"atomic_write",side_effect=fail_once):
            with self.assertRaises(OSError):
                self.i.install(b"synthetic-version-C",b"icon")
        self.assertTrue(failed)
        self.assertEqual(self.i.read_owned(),current)
        self.assertEqual(self.i.read_previous_raw(),prior)
        _,decoded=self.i.bound_previous(current)
        self.assertEqual(decoded["binary"],b"synthetic-version-A")

    def test_binary_write_refusal_preserves_current_and_existing_prior(self):
        self.assert_failed_upgrade_restores_both("binary")

    def test_receipt_write_refusal_after_binary_change_restores_both(self):
        self.assert_failed_upgrade_restores_both("receipt")

    def test_unrecognized_previous_symlink_is_never_overwritten(self):
        current=self.i.read_owned()
        outside=self.root/"unrelated"
        outside.write_bytes(b"fixture remains intact")
        self.i.previous_path.unlink()
        self.i.previous_path.symlink_to(outside)
        with self.assertRaises(I.InstallError):
            self.i.install(b"synthetic-version-C",b"icon")
        with self.assertRaises(I.InstallError):
            self.i.uninstall()
        self.assertEqual(self.i.read_owned(),current)
        self.assertTrue(self.i.previous_path.is_symlink())
        self.assertEqual(outside.read_bytes(),b"fixture remains intact")

    def test_prior_bound_to_another_current_is_preserved(self):
        current=self.i.read_owned()
        _,prior=self.i.bound_previous(current)
        stale=I.previous_snapshot(prior,"a"*64)
        I.atomic_write(self.i.previous_path,stale,0o600)
        with self.assertRaises(I.InstallError):
            self.i.install(b"synthetic-version-C",b"icon")
        self.assertEqual(self.i.read_owned(),current)
        self.assertEqual(self.i.read_previous_raw(),stale)

if __name__=="__main__":
    unittest.main()
