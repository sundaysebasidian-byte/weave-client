#!/usr/bin/env python3
"""Closed scope and transactional ACL tests; never opens or changes the real device."""
import copy
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("acl", Path(__file__).with_name("qualify-pr292-x86-kvm-single-acl.py"))
acl = importlib.util.module_from_spec(spec)
spec.loader.exec_module(acl)
BEFORE = "user::rw-\ngroup::rw-\nother::---\n"
GRANTED = "user::rw-\nuser:1001:rw-\ngroup::rw-\nmask::rw-\nother::---\n"
FOREIGN = "user::rw-\nuser:1001:rw-\nuser:1002:r--\ngroup::rw-\nmask::rw-\nother::---\n"
FOREIGN_WITHOUT_OWN = "user::rw-\nuser:1002:r--\ngroup::rw-\nmask::rw-\nother::---\n"
RESIDUAL_MASK = "user::rw-\ngroup::rw-\nmask::rw-\nother::---\n"

def context():
    after, merge = "a"*40, "b"*40
    env = dict(GITHUB_REPOSITORY=acl.REPO, GITHUB_REPOSITORY_ID=acl.REPO_ID,
               GITHUB_REPOSITORY_OWNER_ID=acl.OWNER_ID, GITHUB_EVENT_NAME="pull_request",
               GITHUB_REF=acl.REF, GITHUB_RUN_ATTEMPT="1", GITHUB_RUN_ID="52499999999",
               GITHUB_SHA=merge, GITHUB_ACTIONS="true", RUNNER_ENVIRONMENT="github-hosted",
               GITHUB_JOB="native-x86_64-acceptance", RUNNER_OS="Linux")
    repo = dict(full_name=acl.REPO, id=int(acl.REPO_ID))
    event = dict(action="synchronize", number=292, before=acl.PREVIOUS, after=after,
                 repository=repo.copy(), pull_request=dict(head=dict(ref=acl.BRANCH, sha=after,
                 repo=repo.copy()), base=dict(ref="main", sha=acl.BASE)))
    return env, event, merge, [acl.BASE, after], 1001, "x86_64", "Linux"

class Custody:
    def __init__(self):
        self.record = None
    def save(self, rec):
        if self.record is not None:
            raise AssertionError("duplicate pregrant")
        self.record = copy.deepcopy(rec)
    def load(self):
        if self.record is None:
            raise ValueError("missing receipt")
        return copy.deepcopy(self.record)

class Device:
    identity = dict(dev=1, inode=2, rdev=3, mode=0o660, uid=0, gid=107)
    def __init__(self, custody, accessible=False):
        self.custody = custody
        self.text = BEFORE
        self.has_existing = accessible
        self.events = []
    def snapshot(self):
        return self.identity.copy(), self.text
    def accessible(self):
        return self.has_existing or "user:1001:rw-" in self.text
    def grant(self, uid):
        if uid != 1001 or self.custody.record is None:
            raise AssertionError("grant before exact durable receipt")
        self.events.append(("grant", uid))
        self.text = GRANTED
    def revoke_owned_mask_only(self):
        self.events.append(("revoke-owned-mask-only",))
        if self.text != RESIDUAL_MASK:
            raise AssertionError("not the sole task mask")
        self.text = BEFORE
    def revoke(self, uid, owned_mask):
        self.events.append(("revoke", uid, owned_mask))
        if self.text == GRANTED and owned_mask:
            self.text = BEFORE
        elif self.text == FOREIGN and not owned_mask:
            self.text = FOREIGN_WITHOUT_OWN
        else:
            raise AssertionError("unexpected removal")

class ScopeAndAclTests(unittest.TestCase):
    def test_exact_successor_only(self):
        sc = acl.scope(*context())
        self.assertEqual(sc["pr"], 292)
        self.assertEqual(sc["before"], acl.PREVIOUS)
        self.assertEqual(sc["uid"], 1001)
        self.assertEqual(sc["attempt"], 1)

    def test_scope_denies_every_other_host_or_event(self):
        for key, value in (
            ("GITHUB_REPOSITORY", "other/repo"), ("GITHUB_REPOSITORY_ID", "1"),
            ("GITHUB_REPOSITORY_OWNER_ID", "1"), ("GITHUB_EVENT_NAME", "push"),
            ("GITHUB_REF", "refs/pull/291/merge"), ("GITHUB_RUN_ATTEMPT", "2"),
            ("GITHUB_RUN_ID", ""), ("GITHUB_SHA", "c"*40), ("GITHUB_ACTIONS", "false"),
            ("RUNNER_ENVIRONMENT", "self-hosted"), ("GITHUB_JOB", "linux-build"), ("RUNNER_OS", "Windows"),
        ):
            with self.subTest(key=key):
                args = list(context())
                args[0][key] = value
                with self.assertRaises(ValueError):
                    acl.scope(*args)
        for key,value in (("action","opened"),("number",291),("before","c"*40),("after","e"*40)):
            with self.subTest(event=key):
                args = list(context())
                args[1][key] = value
                with self.assertRaises(ValueError):
                    acl.scope(*args)
        for index,value in ((2,"d"*40),(3,["b"*40,"a"*40]),(4,0),(5,"aarch64"),(6,"Darwin")):
            with self.subTest(argument=index):
                args = list(context())
                args[index] = value
                with self.assertRaises(ValueError):
                    acl.scope(*args)
        for part,key,value in (("head","ref","other"),("head","repo",dict(full_name="other/repo",id=1)),
                               ("base","sha","c"*40),("base","ref","other")):
            args=list(context()); args[1]["pull_request"][part][key]=value
            with self.assertRaises(ValueError):
                acl.scope(*args)

    def test_exact_uid_transaction_restores_original_acl(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        g=acl.grant(dev,c,sc)
        self.assertEqual(g["result"],"ONE_UID_RW_GRANTED")
        self.assertEqual(g["afterAcl"],GRANTED)
        self.assertEqual(c.record["beforeAcl"],BEFORE)
        r=acl.revoke(dev,c,sc)
        self.assertTrue(r["restored"])
        self.assertEqual(r["afterAcl"],BEFORE)
        self.assertEqual(dev.events,[("grant",1001),("revoke",1001,True)])

    def test_existing_access_does_not_mutate(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c,True)
        self.assertEqual(acl.grant(dev,c,sc)["result"],"EXISTING_ACCESS_NO_GRANT")
        self.assertTrue(acl.revoke(dev,c,sc)["restored"])
        self.assertEqual(dev.events,[])

    def test_foreign_drift_revokes_only_ours_then_hold(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        acl.grant(dev,c,sc); dev.text=FOREIGN
        with self.assertRaisesRegex(ValueError,"ACL_RESTORE_DRIFT_HOLD"):
            acl.revoke(dev,c,sc)
        self.assertEqual(dev.text,FOREIGN_WITHOUT_OWN)
        self.assertEqual(dev.events[-1],("revoke",1001,False))

    def test_actual_residual_only_task_mask_is_restored(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        acl.grant(dev,c,sc)
        # Actual raw prior run 52498901868: own UID already absent,
        # only task-introduced mask remains, all original entries exact.
        dev.text=RESIDUAL_MASK
        self.assertTrue(acl.revoke(dev,c,sc)["restored"])
        self.assertEqual(dev.text,BEFORE)
        self.assertEqual(dev.events,[("grant",1001),("revoke-owned-mask-only",)])

    def test_foreign_entry_with_owned_uid_already_absent_never_removes_mask(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        acl.grant(dev,c,sc); dev.text=FOREIGN_WITHOUT_OWN
        with self.assertRaisesRegex(ValueError,"ACL_RESTORE_DRIFT_HOLD"):
            acl.revoke(dev,c,sc)
        self.assertEqual(dev.events,[("grant",1001)])
        self.assertEqual(dev.text,FOREIGN_WITHOUT_OWN)

    def test_changed_original_group_with_mask_never_removed(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        acl.grant(dev,c,sc); dev.text=RESIDUAL_MASK.replace("group::rw-","group::r--")
        with self.assertRaisesRegex(ValueError,"ACL_RESTORE_DRIFT_HOLD"):
            acl.revoke(dev,c,sc)
        self.assertEqual(dev.events,[("grant",1001)])

    def test_existing_mask_is_never_treated_as_owned(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        dev.text=RESIDUAL_MASK
        acl.grant(dev,c,sc);dev.text=RESIDUAL_MASK
        self.assertTrue(acl.revoke(dev,c,sc)["restored"])
        self.assertEqual(dev.events,[("grant",1001)])

    def test_exact_uid_removal_residual_only_mask_can_finish(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        acl.grant(dev,c,sc)
        def remove_uid_only(uid, own_mask):
            self.assertTrue(own_mask)
            dev.events.append(("revoke",uid,own_mask))
            dev.text=RESIDUAL_MASK
        dev.revoke=remove_uid_only
        self.assertTrue(acl.revoke(dev,c,sc)["restored"])
        self.assertEqual(dev.events,[("grant",1001),("revoke",1001,True),("revoke-owned-mask-only",)])

    def test_missing_or_tampered_receipt_cannot_revoke(self):
        sc=acl.scope(*context()); c=Custody(); dev=Device(c)
        with self.assertRaises(ValueError): acl.revoke(dev,c,sc)
        acl.grant(dev,c,sc)
        c.record["beforeSHA"]="0"*64
        with self.assertRaisesRegex(ValueError,"EXACT_PREGRANT_RECEIPT"):
            acl.revoke(dev,c,sc)
        self.assertEqual(dev.events,[("grant",1001)])

    def test_preexisting_named_uid_or_invalid_base_fails_closed(self):
        for original in (GRANTED,"user::rw-\ngroup::rw-\nother::rw-\n",
                         "user::rw-\ngroup::rw-\nmask::r--\nother::---\n"):
            with self.assertRaises(ValueError):
                acl.intended(original,1001,True)

    def test_real_command_argument_scope_no_world_acl(self):
        with patch.object(acl,"command",return_value="") as execute:
            dev=acl.Device()
            dev.grant(1001)
            dev.revoke(1001,True)
            dev.revoke(1001,False)
            dev.revoke_owned_mask_only()
        self.assertEqual([call.args[0] for call in execute.call_args_list], [
            ["sudo","-n","setfacl","-P","-n","-m","u:1001:rw","--","/dev/kvm"],
            ["sudo","-n","setfacl","-P","-n","-x","u:1001,m:","--","/dev/kvm"],
            ["sudo","-n","setfacl","-P","-n","-x","u:1001","--","/dev/kvm"],
            ["sudo","-n","setfacl","-P","-n","-x","m:","--","/dev/kvm"],
        ])

if __name__=="__main__":
    unittest.main()
