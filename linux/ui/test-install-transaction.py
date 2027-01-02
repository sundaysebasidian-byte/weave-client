#!/usr/bin/env python3
"""Disposable transaction controls for the user-local development installer."""
import importlib.util
import os
from pathlib import Path
import tempfile
import sys
import subprocess
import json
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


class LocalDesktopPaths(unittest.TestCase):
    def test_original_ascii_entry_is_byte_exact(self):
        binary=Path("/tmp/weave data/a-b_1/weave-linux-desktop")
        icon=Path("/tmp/weave data/a-b_1/prototype-icon.svg")
        expected=(
            "[Desktop Entry]\nType=Application\nName=Weave Linux Prototype\n"
            "Name[zh_CN]=Weave Linux 开发原型\n"
            "Comment=Local desktop interaction prototype; no network connection\n"
            'Exec="/tmp/weave data/a-b_1/weave-linux-desktop"\n'
            "Icon=/tmp/weave data/a-b_1/prototype-icon.svg\n"
            "Terminal=false\nCategories=Utility;\nStartupNotify=false\n"
        )
        self.assertEqual(I.desktop_entry(binary,icon),expected.encode("utf-8"))

    def test_unicode_path_preserves_literal_filesystem_spelling(self):
        # Decomposed e-accent stays decomposed: never normalize an actual path.
        base=Path("/tmp/数据 e\u0301 路径 １２")
        binary=base/"weave-linux-desktop"
        icon=base/"prototype-icon.svg"
        entry=I.desktop_entry(binary,icon).decode("utf-8")
        self.assertIn(f'Exec="{binary}"\n',entry)
        self.assertIn(f"Icon={icon}\n",entry)
        self.assertNotIn("é",entry)

    def test_reserved_control_field_code_and_format_rejected_before_state(self):
        with tempfile.TemporaryDirectory(prefix="weave-desktop-path-") as root:
            for component in ("a%U","a%","a;b","a=b","a$(b)","a'","a\"","a\\b",
                              "a\nb","a\tb","a\u202eb","a\u2028b","a\udcff","a🙂"):
                with self.subTest(component=repr(component)):
                    target=Path(root)/component
                    with self.assertRaises(I.InstallError):
                        I.path_for_desktop(target)
                    with patch.dict(os.environ,{"XDG_DATA_HOME":str(target)}):
                        with self.assertRaises(I.InstallError):
                            I.Installation("install")
                    self.assertFalse(target.exists())

    def test_unicode_local_transaction_retains_exact_data_and_reversal(self):
        with tempfile.TemporaryDirectory(prefix="weave-desktop-path-") as root:
            target=Path(root)/"数据 e\u0301 路径"
            config=Path(root)/"config";config.mkdir()
            marker=config/"keep";marker.write_bytes(b"untouched")
            with patch.dict(os.environ,{"XDG_DATA_HOME":str(target),"XDG_CONFIG_HOME":str(config)}):
                installation=I.Installation("install")
                # Rollback intentionally validates the prior ELF; use two
                # actual harmless host executables as byte fixtures only.
                first=Path("/usr/bin/true").read_bytes()
                second=Path(sys.executable).read_bytes()
                I.validate_host_elf(first)
                I.validate_host_elf(second)
                self.assertNotEqual(first,second)
                installation.install(first,b"icon")
                a=installation.read_owned()
                installation.install(second,b"icon")
                b=installation.read_owned()
                prior=installation.read_previous_raw()
                self.assertNotEqual(a,b)
                self.assertIn(f'Exec="{installation.files["binary"][0]}"'.encode(),b["desktop"])
                installation.rollback(I.digest(b["receipt"]),I.digest(prior))
                self.assertEqual(installation.read_owned(),a)
                installation.uninstall()
                self.assertFalse(installation.files["desktop"][0].exists())
                self.assertEqual(marker.read_bytes(),b"untouched")


class InterruptedReplacement(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(prefix="weave-interrupted-replacement-")
        self.addCleanup(self.tmp.cleanup)
        self.root=Path(self.tmp.name)
        self.config=self.root/"config";self.config.mkdir()
        self.marker=self.config/"keep";self.marker.write_bytes(b"unchanged local preferences")
        self.env=patch.dict(os.environ,{"XDG_DATA_HOME":str(self.root/"data"),"XDG_CONFIG_HOME":str(self.config)})
        self.env.start();self.addCleanup(self.env.stop)
        self.old_binary=Path("/usr/bin/true").read_bytes()
        self.new_path=Path(sys.executable).resolve()
        self.new_binary=self.new_path.read_bytes()
        self.icon=I.ICON.read_bytes()
        I.validate_host_elf(self.old_binary);I.validate_host_elf(self.new_binary)
        self.assertNotEqual(self.old_binary,self.new_binary)
        # Host ELF byte fixtures are never executed.
        self.i=I.Installation("install")
        self.i.install(self.old_binary,self.icon)
        self.old=self.i.read_owned()

    def actual_bytes(self):
        return tuple((name, path.read_bytes() if path.is_file() and not path.is_symlink() else None)
                     for name,(path,_,_) in self.i.files.items())+(("prior",self.i.read_previous_raw()),)

    def crash(self, action, target):
        """Actual child exit immediately after a durable recognized write."""
        real=I.atomic_write
        def stop_after(path,data,mode):
            real(path,data,mode)
            if path==target:
                os._exit(73)
        child=os.fork()
        if child==0:
            with patch.object(I,"atomic_write",side_effect=stop_after):
                try:action()
                except BaseException:os._exit(74)
            os._exit(75)
        waited,status=os.waitpid(child,0)
        self.assertEqual(waited,child)
        self.assertEqual(os.waitstatus_to_exitcode(status),73)

    def interrupt_replacement(self):
        self.crash(lambda:self.i.install(self.new_binary,self.icon),self.i.files["binary"][0])
        self.assertEqual(self.i.files["binary"][0].read_bytes(),self.new_binary)
        self.assertEqual(self.i.files["receipt"][0].read_bytes(),self.old["receipt"])
        with self.assertRaises(I.InstallError):self.i.read_owned()

    def reviewed(self):
        with self.i.lock(create=False):
            return self.i.interrupted_review(self.new_binary,self.icon)

    def run_cli(self,*args):
        return subprocess.run([sys.executable,str(path),*map(str,args)],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,check=False)

    def test_actual_process_interruption_review_then_cli_restores_exact_prior(self):
        self.interrupt_replacement()
        before=self.actual_bytes()
        review=self.run_cli("review-interrupted",self.new_path)
        self.assertEqual(review.returncode,0,review.stderr)
        self.assertIn("Current binary: intended",review.stdout)
        self.assertIn("Current receipt: prior",review.stdout)
        self.assertEqual(self.actual_bytes(),before)
        _,_,_,_,observed,previous=self.reviewed()
        self.assertIn("Observed interrupted state SHA256: "+observed,review.stdout)
        self.assertIn("Retained prior snapshot SHA256: "+previous,review.stdout)
        stale=self.run_cli("recover-interrupted",self.new_path,"--observed-state","0"*64,"--previous-snapshot",previous)
        self.assertNotEqual(stale.returncode,0)
        self.assertEqual(self.actual_bytes(),before)
        done=self.run_cli("recover-interrupted",self.new_path,"--observed-state",observed,"--previous-snapshot",previous)
        self.assertEqual(done.returncode,0,done.stderr)
        self.assertEqual(self.i.read_owned(),self.old)
        self.assertIsNone(self.i.read_previous_raw())
        self.assertEqual(self.marker.read_bytes(),b"unchanged local preferences")
        print("WEAVE_INTERRUPTED_REPLACEMENT_ACTUAL_OK child_exit73 prior_restored exact_config")

    def test_full_old_current_after_journal_write_can_retire_only_bound_journal(self):
        self.crash(lambda:self.i.install(self.new_binary,self.icon),self.i.previous_path)
        self.assertEqual(self.i.read_owned(),self.old)
        _,_,_,roles,observed,previous=self.reviewed()
        self.assertEqual(roles["binary"],"prior")
        self.i.recover_interrupted(self.new_binary,self.icon,observed,previous)
        self.assertEqual(self.i.read_owned(),self.old)
        self.assertIsNone(self.i.read_previous_raw())

    def test_second_actual_interruption_can_be_reviewed_again_not_stale(self):
        self.interrupt_replacement()
        _,_,_,_,observed,previous=self.reviewed()
        self.crash(lambda:self.i.recover_interrupted(self.new_binary,self.icon,observed,previous),self.i.files["binary"][0])
        self.assertEqual(self.i.read_owned(),self.old)
        before=self.actual_bytes()
        with self.assertRaises(I.InstallError):self.i.recover_interrupted(self.new_binary,self.icon,observed,previous)
        self.assertEqual(self.actual_bytes(),before)
        _,_,_,_,observed2,previous2=self.reviewed()
        self.assertNotEqual(observed,observed2)
        self.assertEqual(previous,previous2)
        self.i.recover_interrupted(self.new_binary,self.icon,observed2,previous2)
        self.assertEqual(self.i.read_owned(),self.old);self.assertIsNone(self.i.read_previous_raw())

    def test_unknown_member_wrong_target_missing_and_mode_refuse_without_write(self):
        self.interrupt_replacement()
        original=self.actual_bytes()
        with self.assertRaises(I.InstallError):self.i.review_interrupted(self.old_binary,self.icon)
        with self.assertRaises(I.InstallError):self.i.review_interrupted(self.new_binary,self.icon+b"changed")
        self.assertEqual(self.actual_bytes(),original)
        target=self.i.files["icon"][0]
        I.atomic_write(target,b"unrecognized fixture",0o600)
        altered=self.actual_bytes()
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertEqual(self.actual_bytes(),altered)
        target.unlink()
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertFalse(target.exists())
        I.atomic_write(target,self.icon,0o644)
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertEqual(target.stat().st_mode&0o777,0o644)
        target.unlink()
        outside=self.root/"outside";outside.write_bytes(self.icon)
        target.symlink_to(outside)
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertTrue(target.is_symlink());self.assertEqual(outside.read_bytes(),self.icon)

    def test_different_retained_launcher_format_is_not_recovered(self):
        self.interrupt_replacement()
        target_pin, prior=I.decode_previous(self.i.read_previous_raw())
        prior["desktop"]+=b"Comment=Unrecognized prior format\n"
        prior["receipt"]=(json.dumps({"format":1,"sha256":{name:I.digest(prior[name]) for name in ("binary","icon","desktop")}},sort_keys=True)+"\n").encode()
        I.atomic_write(self.i.previous_path,I.previous_snapshot(prior,target_pin),0o600)
        before=self.actual_bytes()
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertEqual(self.actual_bytes(),before)

    def test_complete_replacement_retains_ordinary_rollback_and_refuses_recovery(self):
        self.i.install(self.new_binary,self.icon)
        complete=self.i.read_owned();before=self.actual_bytes();raw=self.i.read_previous_raw()
        with self.assertRaises(I.InstallError):self.reviewed()
        self.assertEqual(self.actual_bytes(),before)
        self.i.rollback(I.digest(complete["receipt"]),I.digest(raw))
        self.assertEqual(self.i.read_owned(),self.old)

    def test_recovery_review_refuses_missing_lock_or_directory_without_creating(self):
        self.interrupt_replacement()
        lock=self.i.directory/"install.lock";lock.unlink()
        before=self.actual_bytes()
        r=self.run_cli("review-interrupted",self.new_path)
        self.assertNotEqual(r.returncode,0);self.assertFalse(lock.exists())
        self.assertEqual(self.actual_bytes(),before)
        desktop=self.i.files["desktop"][0];desktop.unlink();self.i.applications.rmdir()
        r=self.run_cli("review-interrupted",self.new_path)
        self.assertNotEqual(r.returncode,0);self.assertFalse(self.i.applications.exists())

    def test_recovery_ordinary_write_failure_retains_known_mixed_snapshot_and_journal(self):
        self.interrupt_replacement()
        _,_,_,_,observed,previous=self.reviewed()
        before=self.actual_bytes();original=I.atomic_write;failed=False
        def fail_once(path,data,mode):
            nonlocal failed
            if path==self.i.files["binary"][0] and not failed:
                failed=True
                raise OSError("synthetic ordinary recovery write failure")
            return original(path,data,mode)
        with patch.object(I,"atomic_write",side_effect=fail_once):
            with self.assertRaises(OSError):self.i.recover_interrupted(self.new_binary,self.icon,observed,previous)
        self.assertTrue(failed);self.assertEqual(self.actual_bytes(),before)
        self.i.recover_interrupted(self.new_binary,self.icon,observed,previous)
        self.assertEqual(self.i.read_owned(),self.old)

if __name__=="__main__":
    unittest.main()
