#!/usr/bin/env python3
"""Closed process/receipt controls; the live subprocess is a harmless owned sleeper, never an emulator."""
import copy
import importlib.util
import os
from pathlib import Path
import subprocess
import sys
import unittest
import signal
import shutil
import tempfile
from unittest.mock import patch

p=Path(__file__).with_name("run-hosted-intel-hvf-guest.py")
spec=importlib.util.spec_from_file_location("m",p)
m=importlib.util.module_from_spec(spec);spec.loader.exec_module(m)
born="Tue Dec 29 11:16:37 2026"
def row(pid,parent,pgid,uid=501,birth=born):
    return {"pid":pid,"ppid":parent,"pgid":pgid,"uid":uid,"birth":birth}
def rows():
    return {1:row(1,0,1,0),50:row(50,1,50),51:row(51,50,51),52:row(52,50,52),53:row(53,52,52)}
def ports(a=None,b=None,c=None):
    return {"5041":a or [],"5580":b or [],"5581":c or []}

class HostedLifecycle(unittest.TestCase):
    def test_ps_valid_darwin_kernel_and_rows(self):
        self.assertEqual(m.parse_ps(" 0 0 0 0 Tue Dec 29 11:16:37 2026\n 51 50 51 501 Tue Dec 29 11:16:38 2026\n")[51]["pgid"],51)
    def test_ps_invalid_duplicate_and_empty(self):
        for x in ("", "51 50 51 x Tue Dec 29 11:16:37 2026",f"51 50 51 501 {born}\n51 50 51 501 {born}","51 50 51 501 bad"):
            with self.assertRaises(RuntimeError):m.parse_ps(x)
    def test_lsof_exact(self):
        self.assertEqual(m.parse_lsof(0,"p51\nf3\nf4\np52\nf3\n",""),[51,52])
        self.assertEqual(m.parse_lsof(1,"",""),[])
        for v in [(2,"",""),(1,"p51",""),(0,"x51",""),(0,"p51\nf3\n","error"),(0,"",""),
                  (0,"f3\np51\n",""),(0,"p51\n",""),(0,"p51\nf3\np52\n",""),
                  (0,"p51\nf3\np51\nf4\n",""),(0,"p51\nf3\nf3\n",""),
                  (0,"p51\nf3u\n",""),(0,"p51\nf3",""),(0,"p51\nf3\nx5\n",""),
                  (0,"p0\nf3\n",""),(0,"p51\nf23\n\n",""),(0,"p51\nf3\n","warning")]:
            with self.subTest(v=v),self.assertRaises(RuntimeError):m.parse_lsof(*v)
    def test_real_owned_loopback_listener_fields(self):
        # On hosted Darwin exercises the exact /usr/sbin/lsof already used by controller.
        binary=m.LSOF if sys.platform=="darwin" else shutil.which("lsof")
        self.assertTrue(binary,"actual local lsof unavailable")
        with tempfile.TemporaryDirectory() as d,patch.object(m,"LSOF",binary):
            folder=Path(d);m.probe_listener_contract(folder)
            data=m.json.loads((folder/"listener-probe.json").read_text())
            self.assertEqual(data["pid"],os.getpid())
            self.assertEqual(m.parse_lsof(**{"exit_code":data["raw"]["exit"],"raw":data["raw"]["stdout"],"stderr":data["raw"]["stderr"]}),[os.getpid()])
            # After the context manager closes, no listener remains on that port.
            raw=m.listener_query(data["port"])
            self.assertEqual(m.parse_lsof(raw.returncode,raw.stdout,raw.stderr),[])
    def test_first_malformed_listener_evidence(self):
        with tempfile.TemporaryDirectory() as d:
            folder=Path(d)
            with patch.object(m,"listener_query",return_value=subprocess.CompletedProcess([],0,"p51\nf3\nx5\n","")):
                with self.assertRaises(RuntimeError):m.listeners(folder)
            p=folder/"listener-census-first-RED.json";old=p.read_bytes()
            self.assertEqual(m.json.loads(old)["port"],5041)
            with patch.object(m,"listener_query",return_value=subprocess.CompletedProcess([],0,"p52\nf6\nx8\n","")):
                with self.assertRaises(RuntimeError):m.listeners(folder)
            self.assertEqual(old,p.read_bytes())
    def test_owners(self):
        c=rows()
        self.assertEqual(m.owned_leader(c,51,501,50),c[51])
        for x in ((51,0,50),(53,501,52),(51,501,1),(0,0,0)):
            with self.assertRaises(RuntimeError):m.owned_leader(c,*x)
    def test_stable_birth_and_foreign_group(self):
        c=rows();owner=c[52];self.assertEqual(m.same_leader(c,owner),[52,53])
        for change in ("birth","ppid","uid","pgid"):
            d=copy.deepcopy(c);d[52][change]="bad" if change=="birth" else 999
            with self.assertRaises(RuntimeError):m.same_leader(d,owner)
        d=copy.deepcopy(c);d[53]["uid"]=999
        with self.assertRaises(RuntimeError):m.same_leader(d,owner)
    def test_exact_ports(self):
        c=rows();m.bind_listeners(ports([51]),c,c[51])
        m.bind_listeners(ports([51],[52],[53]),c,c[51],c[52])
        for v in (ports([52],[52],[53]),ports([51],[51],[53]),ports([51],[52],[99]),ports([51],[52],[]),ports([51],[],[53]),ports([51,53],[52],[53])):
            with self.assertRaises(RuntimeError):m.bind_listeners(v,c,c[51],c[52])
        with self.assertRaises(RuntimeError):m.bind_listeners(ports([51],[52]),c,c[51])
    def test_complete_stop_proof_and_residues(self):
        c=rows();owners=(c[51],c[52])
        m.stop_proof(ports(),{1:c[1],50:c[50]},owners,[])
        for a,b,markers in [(ports([51]),{},[]),(ports(),{53:c[53]},[]),(ports(),{},[99])]:
            with self.assertRaises(RuntimeError):m.stop_proof(a,b,owners,markers)
        with self.assertRaises(RuntimeError):m.stop_proof(ports(),{99:row(99,1,99)},owners,[],[99])
    def test_hvf_actual_old_output_shape(self):
        good={"exit":0,"stdout":"accel:\n0\nHypervisor.Framework OS X Version 15.8\naccel\n","stderr":""}
        m.check_accel(good)
        for bad in (good|{"exit":1},good|{"stderr":"error"},good|{"stdout":good["stdout"].replace("0","1")}, good|{"stdout":good["stdout"].replace("Hypervisor.Framework","KVM")}):
            with self.assertRaises(RuntimeError):m.check_accel(bad)
    def test_real_owned_non_emulator_process(self):
        # Hosted CI nonroot; local cloud agent also nonroot. No socket or Android program started.
        proc=subprocess.Popen([sys.executable,"-c","import time;time.sleep(15)"],start_new_session=True)
        try:
            owner=m.child_owned(proc,os.getuid(),os.getpid())
            self.assertEqual(owner["pid"],proc.pid)
            self.assertTrue(m.token(owner).startswith(str(proc.pid)+":"))
            self.assertEqual(m.same_leader(m.census(),owner),[proc.pid])
            self.assertEqual(m.stop_owned(proc,owner),-signal.SIGTERM)
            self.assertFalse(any(x["pgid"]==owner["pid"] for x in m.census().values()))
        finally:
            if proc.poll() is None:proc.terminate();proc.wait(timeout=10)
if __name__=="__main__":unittest.main(verbosity=2)
