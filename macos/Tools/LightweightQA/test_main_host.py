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

class ScaleFixtureTests(unittest.TestCase):
    def good_seed(self):
        return dict(ok=True,providers=6,nodesPerProvider=500,sourceNodeCount=3000,
                    expectedOfferedCounts=[500,500,500,499,450,500],
                    currentPayloadBytes=276454,previousPayloadBytes=88722,
                    plaintextBytes=370000,fixturePlainSHA256="a"*64)

    def test_exact_scale_seed_scalar_and_adverse_controls(self):
        seed=self.good_seed()
        self.assertEqual(host.checked_scale_seed(seed),seed)
        for fields in (
            {"providers":True},{"sourceNodeCount":2999},{"nodesPerProvider":1000},
            {"expectedOfferedCounts":[500]*6},{"expectedOfferedCounts":[500,500,500,499,450,True]},
            {"currentPayloadBytes":276455},{"previousPayloadBytes":0},
            {"plaintextBytes":365176},{"plaintextBytes":405177},
            {"fixturePlainSHA256":"not-a-sha"},{"unexpected":"value"},{"ok":1},
        ):
            with self.subTest(fields=fields),self.assertRaises(RuntimeError):
                host.checked_scale_seed(dict(seed,**fields))

    def test_actual_read_only_ready_witness_requires_exact_owned_matches(self):
        good={"ok":True,"nativeExit":0,"pid":22,"readyScaleHome":1,
              "scaleChooserMatches":1,"enabledConnectMatches":1}
        self.assertTrue(host.scale_home_ready(good,22))
        for fields in ({"pid":23},{"ok":False},{"nativeExit":1},{"readyScaleHome":True},
                       {"enabledConnectMatches":0},{"scaleChooserMatches":2}):
            self.assertFalse(host.scale_home_ready(dict(good,**fields),22))

    def test_source_bound_numerics_seed_modes_and_read_only_home_action(self):
        path=Path(__file__).resolve()
        probe=path.with_name("probe.swift").read_text()
        self.assertIn("for provider in 1...6",probe)
        self.assertIn("profile(provider, 500)",probe)
        self.assertIn("profile(provider, 480)",probe)
        self.assertIn('WEAVE_MAIN_HOST_SCALE_COMPARISON"] == "1"',probe)
        self.assertIn('WEAVE_MAIN_HOST_CONNECTED_COMPARISON"] != "1"',probe)
        self.assertIn('let nodes = (1...150).map',probe) # old ordinary/connected kept
        self.assertIn('guard ["empty", "full"].contains(mode)',probe)
        def name(provider,index):
            return f"🇭🇰 Scale S{provider:02d} N{index:04d}"+(" Retired" if provider==5 and index%10==0 else "")+" x1"
        def payload(provider,count):
            return "proxies:\n"+"\n".join(f"  - {{name: '{name(provider,index)}', type: http, server: example.invalid, port: {10000+provider*600+index}}}" for index in range(1,count+1))+"\n"
        self.assertEqual(sum(len(payload(p,500).encode()) for p in range(1,7)),host.SCALE_NUMERIC["currentPayloadBytes"])
        self.assertEqual(sum(len(payload(p,480).encode()) for p in (2,5)),host.SCALE_NUMERIC["previousPayloadBytes"])
        ready=probe.split('if action == "host-scale-ready" {',1)[1].split('if action == "host-connected-home" {',1)[0]
        self.assertNotIn("AXUIElementPerformAction",ready)
        self.assertNotIn("AXUIElementSetAttributeValue",ready)
        self.assertNotIn("press(",ready)
        self.assertIn('labels(e).contains("选择节点")',ready)
        self.assertIn('labels(e).contains("Scale QA 01")',ready)
        self.assertIn('labels(e).contains("连接")',ready)
        self.assertIn('kAXEnabledAttribute',ready)

    def test_actual_supplement_gate_keeps_unsafe_attempt_out(self):
        source=Path(__file__).resolve().parents[2]/"test-launch.sh"
        script=source.read_text()
        match=re.search(r"<<'PY_FALLBACK'\n(.*?)\nPY_FALLBACK",script,re.S)
        self.assertIsNotNone(match)
        import tempfile,sys
        with tempfile.TemporaryDirectory() as temp:
            terminal=Path(temp)/"terminal.json"
            def admit(row,status):
                terminal.write_text(json.dumps(row))
                return subprocess.run([sys.executable,"-c",match.group(1),str(terminal),str(status)],
                                      capture_output=True,check=False).returncode==0
            prior={"fixtureCleanupExact":True,"offlineFallbackEligible":True,
                   "connectionAttempted":False,"actualConnectedComparisonComplete":False}
            complete=dict(prior,offlineFallbackEligible=False,connectionAttempted=True,actualConnectedComparisonComplete=True)
            self.assertTrue(admit(prior,2))
            self.assertTrue(admit(complete,0))
            self.assertFalse(admit(dict(prior,fixtureCleanupExact=False),2))
            self.assertFalse(admit(dict(prior,connectionAttempted=True),2))
            self.assertFalse(admit(dict(prior,offlineFallbackEligible=False),2))
            self.assertFalse(admit(complete,2))
            self.assertFalse(admit(dict(complete,fixtureCleanupExact=False),0))

if __name__=="__main__":
    unittest.main()
