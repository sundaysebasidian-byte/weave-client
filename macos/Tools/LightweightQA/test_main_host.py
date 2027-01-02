"""Pure reducer boundary tests, no process, device, network or native UI."""
import importlib.util
import json
from pathlib import Path
import subprocess
import unittest

spec=importlib.util.spec_from_file_location("main_host",Path(__file__).with_name("main-host.py"))
host=importlib.util.module_from_spec(spec)
spec.loader.exec_module(host)

class ResourceTests(unittest.TestCase):
    def sample(self):
        return [{"pid":22,"rssKiB":100+i*10,"physicalMiB":20+i,"cpuNanoseconds":100_000_000*i,
                "monotonicNs":500_000_000*i} for i in range(4)]

    def test_complete_exact_main_ledger(self):
        result=host.resource_summary(self.sample())
        self.assertEqual(result["rssKiBMedian"],115)
        self.assertEqual(result["physicalMiBMedian"],21.5)
        self.assertAlmostEqual(result["cpuCorePercentOverSample"],20)

    def test_unavailable_is_not_zero(self):
        rows=self.sample()
        rows[0]["physicalMiB"]=None
        rows[0]["cpuNanoseconds"]=None
        result=host.resource_summary(rows)
        self.assertEqual(result["rssKiBMedian"],115)
        self.assertIsNone(result["physicalMiBMedian"])
        self.assertIsNone(result["cpuCorePercentOverSample"])
        self.assertEqual(result["physicalSamples"],3)

    def test_mixed_pid_short_and_reverse_rejected(self):
        rows=self.sample()
        rows[1]["pid"]=23
        with self.assertRaises(RuntimeError):host.resource_summary(rows)
        with self.assertRaises(RuntimeError):host.resource_summary(self.sample()[:3])
        rows=self.sample()
        rows[2]["cpuNanoseconds"]=0
        with self.assertRaises(RuntimeError):host.resource_summary(rows)

    def test_native_ledger_bounds(self):
        def row(value,exit=0):
            return subprocess.CompletedProcess([],exit,json.dumps(value).encode(),b"")
        good={"ok":True,"residentBytes":120*1048576,"physicalBytes":40*1048576,
              "cpuUserNanoseconds":100,"cpuSystemNanoseconds":30}
        self.assertEqual(host.parse_proc(row(good)),(40,130,0))
        self.assertEqual(host.parse_proc(row({"ok":False,"osError":1},1)),(None,None,1))
        bad=dict(good,cpuUserNanoseconds=True)
        with self.assertRaises(RuntimeError):host.parse_proc(row(bad))
        with self.assertRaises(RuntimeError):host.parse_proc(row(good,64))

    def test_action_boundaries(self):
        self.assertEqual(len(host.TOUR),24)
        self.assertEqual(host.TOUR[-1],"connection")
        self.assertTrue(host.finite_timing(25.4))
        for item in (True,float("inf"),float("nan"),-1,30001,None):
            self.assertFalse(host.finite_timing(item))

if __name__=="__main__":
    unittest.main()
