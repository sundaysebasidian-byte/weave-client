"""Pure reducer boundary tests, no process, device, network or native UI."""
import importlib.util
import json
import re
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
              "cpuUserMachTicks":100,"cpuSystemMachTicks":30,
              "machTimebaseNumerator":125,"machTimebaseDenominator":3}
        self.assertEqual(host.parse_proc(row(good),(125,3)),(40,5416,130,(125,3),0))
        self.assertEqual(host.parse_proc(row(good)),(40,None,130,(125,3),0))
        self.assertEqual(host.parse_proc(row(good),(1,1)),(40,None,130,(125,3),0))
        self.assertEqual(host.parse_proc(row({"ok":False,"osError":1},1)),(None,None,None,None,1))
        bad=dict(good,cpuUserMachTicks=True)
        with self.assertRaises(RuntimeError):host.parse_proc(row(bad))
        with self.assertRaises(RuntimeError):host.parse_proc(row(good,64))

    def test_actual_timebase_calibration_is_required(self):
        def row(value,exit=0):
            return subprocess.CompletedProcess([],exit,json.dumps(value).encode(),b"")
        good={"ok":True,"calibrationRawMachTicks":2_400_000,"calibrationProcessCPUNs":100_000_000,
              "machTimebaseNumerator":125,"machTimebaseDenominator":3}
        self.assertEqual(host.valid_calibration(row(good)),(125,3))
        self.assertIsNone(host.valid_calibration(row(dict(good,machTimebaseDenominator=1))))
        self.assertIsNone(host.valid_calibration(row(dict(good,calibrationRawMachTicks=True))))
        self.assertIsNone(host.valid_calibration(row(good,1)))
        # Nanosecond identity is valid only when measured against the actual
        # process clock, not assumed from another runner or architecture.
        ns=dict(good,calibrationRawMachTicks=100_000_000,machTimebaseNumerator=1,machTimebaseDenominator=1)
        self.assertEqual(host.valid_calibration(row(ns)),(1,1))

    def test_rail_witness_matches_the_actual_current_page_headers(self):
        # The first actual b5 comparison failed after an accepted Transfer click
        # because the old .044 title was not the current product title.
        # Bind the exact rail witness to current shipped source before native UI.
        path=Path(__file__).resolve()
        source=path.parents[2]/"Sources/WeaveMac"
        probe=path.with_name("probe.swift").read_text()
        block=re.search(r"let railTitles = \[(.*?)\]",probe,re.S)
        self.assertIsNotNone(block)
        mapping=dict(re.findall(r'"([a-z]+)"\s*:\s*"([^"]+)"',block.group(1)))
        expected={"connection":"连接","routes":"分流","subscriptions":"订阅",
                  "transfer":"互传","diagnostics":"检测","settings":"设置"}
        self.assertEqual(mapping,expected)
        shell=(source/"UI/WeaveShell.swift").read_text()
        for page,title in expected.items():
            self.assertIn(f'case {page} = "{title}"',shell)
        files={"routes":"RoutesView","subscriptions":"SubscriptionsView","transfer":"TransferView",
               "diagnostics":"DiagnosticsView","settings":"SettingsView"}
        for page,name in files.items():
            titles=set(re.findall(r'PageHeader\(title: "([^"]+)"', (source/"Pages"/(name+".swift")).read_text()))
            self.assertEqual(titles,{mapping[page]})
        self.assertNotIn("let pageTitles =",probe)
        self.assertIn("labels(e).contains(title)",probe)

    def test_action_boundaries(self):
        self.assertEqual(len(host.TOUR),24)
        self.assertEqual(host.TOUR[-1],"connection")
        self.assertTrue(host.finite_timing(25.4))
        for item in (True,float("inf"),float("nan"),-1,30001,None):
            self.assertFalse(host.finite_timing(item))

class FirstVisitTests(unittest.TestCase):
    def test_exact_first_visit_roster_no_extra_nav(self):
        j=host.HostJourney.__new__(host.HostJourney)
        nav=[];samples=[];rows=[]
        j.nav=lambda page,arm:(nav.append((page,arm)) or 12.0)
        j.own_sample=lambda stage:(samples.append(stage) or {"stage":stage,"pid":123,"rssKiB":456})
        j.event=lambda stage,**fields:rows.append({"stage":stage,**fields})
        self.assertEqual(j.visit_tour("baseline"),[12.0]*len(host.TOUR))
        self.assertEqual([p for p,_ in nav],list(host.TOUR))
        self.assertEqual(samples,["baseline-first-visit-"+p for p in host.PAGES])
        self.assertEqual([(r["page"],r["ordinal"]) for r in rows],list(zip(host.PAGES,range(1,len(host.PAGES)+1))))
        self.assertTrue(all(r["pid"]==123 and r["rssKiB"]==456 for r in rows))

if __name__=="__main__":
    unittest.main()
