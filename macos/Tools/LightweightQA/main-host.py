#!/usr/bin/env python3
"""Supplemental same-host comparison: public 0.5.4 versus current trial, main UI only; standalone offline or controlled connected subclass.
No production key, user device, proxy change, traffic, or whole-app/core aggregate.
The original LightweightQA and ordinary launch gates still run in full.
"""
from pathlib import Path
import json
import math
import os
import plistlib
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import time
import zipfile

from memory_regions import capture as capture_memory_regions

from journey import (Journey, DOMAIN, OPT, QUAL, check, command, exists_process,
                     idle_product, native_pass, physical_ledger, prefs, privacy_preflight,
                     scalar, sha, safe_native)

BASE_COMMIT = "1f6771f88fd1f26632956e9b937feae5f7365052"
BASE_URL = "https://github.com/sundaysebasidian-byte/weave-client/releases/download/macos-v0.5.4/Weave-macOS-0.5.4-arm64.zip"
BASE_SHA = "0e3831a5d76b3094d61c380359970bb9f8b1c8aaa86f8d45fabf8be8f72e7d68"
BASE_BYTES = 25451121
ORIGINAL_LEAF = "B084291FCB0CB32612587DAE7C7F4E21B7AEF099"
PAGES = ("routes", "subscriptions", "transfer", "diagnostics", "settings", "connection")
TOUR = PAGES * 4
RETIRE_SECONDS = 48
STAGES = ("ordinary-home", "post-tour-home", "retired-home", "legacy-menu-idle",
          "reopened-home", "second-legacy-menu-idle", "cold-idle")

def finite_timing(value):
    return type(value) in (float, int) and math.isfinite(value) and 0 <= value <= 30_000

def timebase(row):
    names = ("machTimebaseNumerator", "machTimebaseDenominator")
    values = tuple(row.get(k) for k in names)
    return values if all(type(v) is int and 0 < v < 2**32 for v in values) else None

def valid_calibration(result):
    if result.returncode != 0:
        return None
    try:
        row = json.loads(result.stdout.decode())
    except (ValueError,UnicodeError):
        return None
    if type(row) is not dict or row.get("ok") is not True:
        return None
    tb = timebase(row)
    raw, ns = row.get("calibrationRawMachTicks"), row.get("calibrationProcessCPUNs")
    if tb is None or type(raw) is not int or type(ns) is not int or not 0 < raw < 2**63 or not 100_000_000 <= ns < 4_000_000_000:
        return None
    if abs(raw*tb[0]-ns*tb[1])*20 > ns*tb[1]:
        return None
    return tb

def parse_proc(result, calibration=None):
    footprint, error = physical_ledger(result)
    if footprint is None:
        return None, None, None, None, error
    row = json.loads(result.stdout.decode())
    keys = ("cpuUserMachTicks", "cpuSystemMachTicks")
    check(all(type(row.get(k)) is int and 0 <= row[k] < 2**63 for k in keys),
          "invalid main process CPU counters")
    raw = sum(row[k] for k in keys)
    tb = timebase(row)
    # Retain raw counters even if the actual runner did not establish units.
    converted = raw*tb[0]//tb[1] if tb is not None and tb == calibration else None
    return footprint, converted, raw, tb, 0

def resource_summary(rows):
    check(len(rows) == 4 and len({r["pid"] for r in rows}) == 1,
          "incomplete or mixed main process resource samples")
    footprint = [r["physicalMiB"] for r in rows if r["physicalMiB"] is not None]
    cpu = [r["cpuNanoseconds"] for r in rows if r["cpuNanoseconds"] is not None]
    raw_cpu = [r.get("cpuRawMachTicks") for r in rows if r.get("cpuRawMachTicks") is not None]
    if len(raw_cpu) == len(rows):
        check(raw_cpu == sorted(raw_cpu), "main raw CPU counter reversed")
    elapsed = (rows[-1]["monotonicNs"] - rows[0]["monotonicNs"]) / 1e9
    check(elapsed > 0, "resource sample chronology invalid")
    if len(cpu) == len(rows):
        check(cpu == sorted(cpu), "main CPU counter reversed")
    return {"samples": len(rows), "rssKiBMedian": statistics.median(r["rssKiB"] for r in rows),
            "physicalSamples": len(footprint),
            "physicalMiBMedian": statistics.median(footprint) if len(footprint) == len(rows) else None,
            "cpuSamples": len(cpu), "rawCpuSamples": len(raw_cpu),
            "cpuDeltaRawMachTicks": raw_cpu[-1]-raw_cpu[0] if len(raw_cpu) == len(rows) else None,
            "sampleElapsedSeconds": elapsed,
            "cpuCorePercentOverSample": (cpu[-1]-cpu[0]) / 1e7 / elapsed if len(cpu) == len(rows) else None}

def prepare_old(root):
    archive = root/"0.5.4.zip"
    command(["curl","--fail","--silent","--show-error","--location","--proto","=https","--proto-redir","=https",
             "--max-time","90","--output",archive,BASE_URL], timeout=100)
    check(archive.stat().st_size == BASE_BYTES and sha(archive) == BASE_SHA,
          "exact admitted public baseline archive mismatch")
    with zipfile.ZipFile(archive) as z:
        names = z.namelist()
        check(len(names) == len(set(names)) and all(
            (n.startswith("Weave.app/") or n.startswith("__MACOSX/")) and not n.startswith("/") and
            ".." not in Path(n).parts and "\\" not in n for n in names), "unexpected baseline archive paths")
        check(z.testzip() is None, "baseline ZIP CRC failed")
    package = root/"package.054"
    package.mkdir(mode=0o700)
    command(["ditto","-x","-k",archive,package],timeout=30)
    return package/"Weave.app"

class HostJourney(Journey):
    def setup(self):
        self.cpu_calibration = None
        self.vmRegionFailure = None
        super().setup()
        receipt = {"available": False, "nativeExit": self.resource_compile_exit}
        if self.resource_compiled:
            try:
                result = command([self.resource_probe,"--calibrate-self"],timeout=5,allow_error=True)
                self.cpu_calibration = valid_calibration(result)
                receipt = {"available":self.cpu_calibration is not None,"nativeExit":result.returncode}
                if self.cpu_calibration is not None:
                    row = json.loads(result.stdout.decode())
                    for k in ("calibrationRawMachTicks","calibrationProcessCPUNs",
                              "machTimebaseNumerator","machTimebaseDenominator"):
                        receipt[k] = row[k]
            except (OSError,subprocess.TimeoutExpired):
                receipt = {"available":False,"nativeExit":124}
        self.event("host-cpu-timebase-calibration",**receipt)
        print("WEAVE_MAIN_HOST "+json.dumps({"stage":"cpu-calibration",**receipt},sort_keys=True),flush=True)

    def verify_packages(self):
        self.begin("setup-package-identity")
        self.preview_sha = sha(self.preview/"Contents/MacOS/WeaveMac")
        self.trial_sha = sha(self.trial/"Contents/MacOS/WeaveMac")
        check(self.preview_sha != self.trial_sha, "baseline and candidate executables are identical")
        source = os.environ.get("GITHUB_SHA","")
        check(re.fullmatch("[0-9a-f]{40}", source), "missing exact candidate checkout")
        root = Path(__file__).resolve().parents[3]
        check(scalar(["git","-C",root,"rev-parse","HEAD"]) == source, "candidate checkout differs")
        old = json.loads((self.preview/"Contents/Resources/build-info.json").read_text())
        info = plistlib.loads((self.preview/"Contents/Info.plist").read_bytes())
        check(old.get("commit") == BASE_COMMIT and old.get("dirty") is False and old.get("architecture") == "arm64"
              and info.get("CFBundleShortVersionString") == "0.5.4", "actual baseline signed source mismatch")
        command(["codesign","--verify","--deep","--strict","-R",
                 '=identifier "io.weave.client.macos" and certificate leaf = H"'+ORIGINAL_LEAF+'"',self.preview])
        candidate = json.loads((self.trial/"Contents/Resources/build-info.json").read_text())
        manifest = json.loads((self.trial.parent/"manifest.json").read_text())
        check(candidate.get("commit") == manifest.get("source_commit") == source and
              candidate.get("dirty") is False and manifest.get("source_dirty") is False and
              candidate.get("architecture") == manifest.get("architecture") == "arm64" and
              manifest.get("signing") == "identity-signed" and manifest.get("notarized") is False,
              "not exact current non-production candidate trial")
        command(["codesign","--verify","--deep","--strict",self.trial])
        self.event("host-package-identity", baselineSource=BASE_COMMIT, baselineArchiveSHA256=BASE_SHA,
                   baselineExecutableSHA256=self.preview_sha, originalLeafVerified=True,
                   candidateSource=source, candidateExecutableSHA256=self.trial_sha)

    def owned_resource_scope(self):
        check(not any(exists_process(n) for n in ("mihomo","WeaveCoreServiceHost")),
              "offline resource fixture unexpectedly started a core or service")
        return {"coreAndHostCount":0}

    def own_sample(self, stage):
        scope = self.owned_resource_scope()
        check(self.native("pid",self.current,self.pid).get("pid") == self.pid, "main resource PID lost")
        rss = int(scalar(["ps","-o","rss=","-p",str(self.pid)]))
        check(rss > 0, "main RSS unavailable")
        footprint, cpu, raw_cpu, tb, error, native_exit = None, None, None, None, None, self.resource_compile_exit
        if self.resource_compiled:
            try:
                result = command([self.resource_probe,str(self.pid),self.current/"Contents/MacOS/WeaveMac"],
                                 timeout=8,allow_error=True)
                native_exit = result.returncode
                footprint, cpu, raw_cpu, tb, error = parse_proc(result,self.cpu_calibration)
            except subprocess.TimeoutExpired:
                native_exit = 124
            except OSError:
                native_exit = 127
        check(self.native("pid",self.current,self.pid).get("pid") == self.pid, "main resource PID lost")
        check(self.owned_resource_scope() == scope, "owned main resource scope changed")
        return {"stage":stage,"pid":self.pid,"rssKiB":rss,"physicalMiB":footprint,
                "cpuNanoseconds":cpu,"cpuRawMachTicks":raw_cpu,
                "machTimebaseNumerator":tb[0] if tb else None,"machTimebaseDenominator":tb[1] if tb else None,
                "nativeExit":native_exit,"osError":error,
                "monotonicNs":time.monotonic_ns(),**scope}

    def sample(self, stage):
        self.begin(stage)
        rows = []
        for _ in range(4):
            row = self.own_sample(stage)
            rows.append(row)
            self.memory.append(row)
            self.save()
            time.sleep(.5)
        summary = resource_summary(rows)
        self.event("host-resource-summary", resourceStage=stage, **summary)
        print("WEAVE_MAIN_HOST "+json.dumps({"stage":stage,**summary},sort_keys=True),flush=True)

        if stage.endswith(("-ordinary-home","-post-tour-home","-retired-home","-cold-idle")) or (
                stage.endswith("-legacy-menu-idle") and not stage.endswith("-second-legacy-menu-idle")):
            self.memory_region_sample(stage)

    def memory_region_sample(self, stage):
        # No VM addresses or unrestricted text retained. The sampling call is
        # outside the measured page-tour interval; no privilege escalation.
        check(self.native("pid",self.current,self.pid).get("pid")==self.pid, "main VM census PID lost")
        started=time.monotonic_ns()
        if self.vmRegionFailure is None:
            result=capture_memory_regions(self.pid,command)
            if not result["available"]:
                # Without a matching first sample, later snapshots cannot
                # establish a paired result. Preserve the actual first
                # refusal; never repeat the same unavailable native probe.
                self.vmRegionFailure={"firstUnavailableStage":stage,
                                      "firstUnavailableReason":result["reason"]}
        else:
            result={"available":False,"reason":"prior-native-unavailable",**self.vmRegionFailure}
        check(self.native("pid",self.current,self.pid).get("pid")==self.pid, "main VM census PID lost")
        self.event("host-memory-region-summary",resourceStage=stage,pid=self.pid,
                   durationMs=(time.monotonic_ns()-started)/1e6,**result)

    def nav(self, page, label):
        check(page in PAGES, "unknown bounded resource page")
        action = "host-rail-"+page
        row = self.native(action,self.current,self.pid,allowed_failure=True,timeout=8)
        # Keep the actual failed dispatch and proof count as well as success.
        # No arbitrary accessibility strings or screenshot from another process.
        evidence = safe_native(action,row)
        evidence["pidMatches"] = row.get("pid") == self.pid
        for field in ("dispatchMs","semanticMs"):
            if finite_timing(row.get(field)): evidence[field] = row[field]
        self.event("host-nav-attempt",arm=label,page=page,**evidence)
        check(native_pass(row) and row.get("pid") == self.pid and row.get("page") == page and
              row.get("singlePress") is True and row.get("semanticObserved") is True and
              type(row.get("semanticMatches")) is int and row["semanticMatches"] > 0 and
              finite_timing(row.get("dispatchMs")) and finite_timing(row.get("semanticMs")) and
              row["semanticMs"] >= row["dispatchMs"], "native resource rail did not establish page")
        self.event("host-nav", arm=label, page=page, singlePress=True, axResult=row.get("axResult"),
                   dispatchMs=row["dispatchMs"], semanticMs=row["semanticMs"],
                   semanticMatches=row["semanticMatches"])
        time.sleep(.30)
        return row["semanticMs"]

    def reset_modes(self):
        # setup proved this is our disposable data; both opt-in/qualification are
        # created solely by the genuine UI journeys in the two measurement arms.
        idle_product()
        for name in (OPT,QUAL):
            if name in (prefs() or {}):
                command(["defaults","delete",DOMAIN,name])
        check(OPT not in (prefs() or {}) and QUAL not in (prefs() or {}), "fixture mode reset failed")
        if self.saved_state.exists():
            check(self.saved_state.is_dir() and not self.saved_state.is_symlink(), "fixture saved-state path changed")
            shutil.rmtree(self.saved_state)
        check(not self.saved_state.exists() and not self.saved_state.is_symlink(), "fixture saved-state reset failed")
        self.verify_vault(self.good_sha)

    def warm_reopen(self,label):
        began = time.monotonic_ns()
        row = self.native("menu-open-main",self.current,self.pid)
        check(row.get("pid") == self.pid and row.get("singlePress") is True,
              "real owned menu reopen was not established")
        self.observe(label+"-reopened","ready-main","readyMain")
        semantic_ms = (time.monotonic_ns()-began)/1e6
        self.event("host-warm-reopen",arm=label,semanticUsableMs=semantic_ms,
                   samePID=True,singlePress=True)
        print("WEAVE_MAIN_HOST "+json.dumps({"stage":"warm-reopen","arm":label,
                "semanticUsableMs":semantic_ms},sort_keys=True),flush=True)

    def visit_tour(self,label):
        times=[]
        for index,page in enumerate(TOUR):
            times.append(self.nav(page,label))
            if index<len(PAGES):
                row=self.own_sample(label+"-first-visit-"+page)
                row.pop("stage")
                self.event("host-first-page-resource",arm=label,page=page,ordinal=index+1,**row)
        return times

    def arm(self, app, label, executable_sha):
        self.reset_modes()
        self.launch(app,label+"-ordinary")
        self.observe(label+"-library","ready-main","readyMain")
        self.nav("connection",label+"-initial")
        self.sample(label+"-ordinary-home")
        before = self.own_sample(label+"-tour-begin")
        times = self.visit_tour(label)
        after = self.own_sample(label+"-tour-end")
        check(before["pid"] == after["pid"], "main PID changed during UI action sequence")
        self.memory.extend([before,after])
        elapsed = (after["monotonicNs"]-before["monotonicNs"])/1e9
        cpu = None
        if before["cpuNanoseconds"] is not None and after["cpuNanoseconds"] is not None:
            check(after["cpuNanoseconds"] >= before["cpuNanoseconds"], "main CPU counter reversed")
            cpu = (after["cpuNanoseconds"]-before["cpuNanoseconds"])/1e9
        check(elapsed > 0, "invalid tour chronology")
        raw = None
        if before["cpuRawMachTicks"] is not None and after["cpuRawMachTicks"] is not None:
            check(after["cpuRawMachTicks"] >= before["cpuRawMachTicks"], "main raw CPU counter reversed")
            raw = after["cpuRawMachTicks"]-before["cpuRawMachTicks"]
        summary = {"arm":label,"visits":len(times),"semanticMedianMs":statistics.median(times),
                   "semanticMaxMs":max(times),"tourWallSeconds":elapsed,"tourMainCPUSeconds":cpu,
                   "tourMainCPURawMachTicks":raw,"firstVisitResourceSamples":len(PAGES),
                   "tourIncludesFirstVisitResourceSampling":True}
        self.event("host-tour-summary",**summary)
        print("WEAVE_MAIN_HOST "+json.dumps({"stage":"tour",**summary},sort_keys=True),flush=True)
        self.sample(label+"-post-tour-home")
        time.sleep(RETIRE_SECONDS)
        self.observe(label+"-retained-home-ready","ready-main","readyMain")
        self.sample(label+"-retired-home")
        self.close_to_menu_and_sample(label)
        self.warm_reopen(label)
        self.nav("connection",label+"-warm-reopened")
        self.sample(label+"-reopened-home")
        self.close_to_menu_and_sample(label+"-second")
        self.warm_reopen(label+"-second")
        self.nav("settings",label+"-opt-in")
        enabled = self.native("enable",self.current,self.pid)
        check(enabled.get("pid") == self.pid and enabled.get("singlePress") is True,
              "actual owned cold opt-in missing")
        self.qualify(executable_sha,label+"-qualified")
        self.quit(label+"-ordinary-exit")
        self.verify_vault(self.good_sha)
        self.launch(app,label+"-fresh-cold",cold=True)
        self.sample(label+"-cold-idle")
        reopened = self.native("menu-open-main",self.current,self.pid)
        check(reopened.get("pid") == self.pid and reopened.get("singlePress") is True,
              "real cold menu reopen not established")
        self.observe(label+"-cold-reopened","ready-main","readyMain")
        self.quit(label+"-cold-exit")
        self.verify_vault(self.good_sha)

    def run(self):
        self.arm(self.preview,"baseline",self.preview_sha)
        self.arm(self.trial,"candidate",self.trial_sha)
        stages = {r["resourceStage"] for r in self.rows if r.get("stage") == "host-resource-summary"}
        check(stages == {a+"-"+s for a in ("baseline","candidate") for s in STAGES},
              "missing paired host resource stages")

SCALE_FIXTURE = "offline-6-provider-3000-node-main-app-only"
SCALE_JOURNEY_FIXTURE = "offline-synthetic-6-providers-3000-nodes"
SCALE_NUMERIC = {"providers":6, "nodesPerProvider":500, "sourceNodeCount":3000,
                 "currentPayloadBytes":276454, "previousPayloadBytes":88722}
SCALE_OFFERED = [500,500,500,499,450,500]

def checked_scale_seed(row):
    # Scalar native seed custody only. Counts are the deterministic fixture's
    # expected offered rows, not an observation of a product parser result.
    keys = {"ok",*SCALE_NUMERIC,"expectedOfferedCounts","plaintextBytes","fixturePlainSHA256"}
    check(type(row) is dict and set(row)==keys and row["ok"] is True and
          all(type(row[k]) is int and row[k]==v for k,v in SCALE_NUMERIC.items()) and
          type(row["expectedOfferedCounts"]) is list and
          all(type(x) is int for x in row["expectedOfferedCounts"]) and
          row["expectedOfferedCounts"]==SCALE_OFFERED and
          type(row["plaintextBytes"]) is int and 365176<row["plaintextBytes"]<405176 and
          type(row["fixturePlainSHA256"]) is str and
          re.fullmatch("[0-9a-f]{64}",row["fixturePlainSHA256"]),
          "invalid scale fixture scalar seed")
    return row

def scale_home_ready(row,pid):
    return (native_pass(row) and type(row.get("pid")) is int and row["pid"]==pid and
            all(type(row.get(key)) is int and row[key]==1 for key in
                ("readyScaleHome","scaleChooserMatches","enabledConnectMatches")))

class LargeHostJourney(HostJourney):
    """Distinct offline scale scenario only; the inherited original ordinary
    lifecycle and the ConnectedJourney subclass keep the 150-node seed."""
    def save(self):
        (self.out/"journey.json").write_text(json.dumps({"schema":1,
            "fixture":SCALE_JOURNEY_FIXTURE,"rows":self.rows,
            "memory":self.memory,"cleanup":self.cleanup},indent=2,sort_keys=True)+"\n")

    def seed(self,mode="full"):
        check(mode=="full","scale fixture may not replace original empty-vault tests")
        result=command([self.probe,"seed",self.work/"fixture.key",self.vault,"host-scale"])
        row=checked_scale_seed(json.loads(result.stdout.decode()))
        self.event("host-scale-seed",**row)

    def launch(self,app,stage,*,cold=False,cg_only=False):
        if cold or cg_only or not stage.endswith("-ordinary"):
            return super().launch(app,stage,cold=cold,cg_only=cg_only)
        # Measure observed LaunchServices -> real enabled Home under the same
        # bounded PID/AX/census observation overhead in both arms. Retain only
        # sampled resource maxima, never call it the true process peak.
        self.begin(stage)
        idle_product()
        self.current,self.pid=app,None
        started=time.monotonic_ns()
        command(["open","-n",app])
        limit=time.monotonic()+12
        while time.monotonic()<limit:
            row=self.native("pid",app,allowed_failure=True,timeout=4)
            if native_pass(row) and type(row.get("pid")) is int and row["pid"]>1:
                self.pid=row["pid"]
                break
            time.sleep(.15)
        check(self.pid is not None,"owned process never appeared")
        arm=stage.removesuffix("-ordinary")
        limit=time.monotonic()+18
        samples=[]
        ready=False
        while time.monotonic()<limit:
            sample=self.own_sample(stage+"-sample")
            check(sample["pid"]==self.pid,"scale startup PID changed")
            sample.pop("stage")
            samples.append(sample)
            self.event("host-scale-startup-sample",arm=arm,ordinal=len(samples),**sample)
            witness=self.native("host-scale-ready",app,self.pid,allowed_failure=True,timeout=6)
            if scale_home_ready(witness,self.pid):
                ready=True
                break
            time.sleep(.10)
        check(ready,"actual scale Home cache-ready witness unavailable")
        elapsed=(time.monotonic_ns()-started)/1e6
        footprints=[r["physicalMiB"] for r in samples if r["physicalMiB"] is not None]
        self.event("host-scale-startup-ready",arm=arm,pid=self.pid,
                   enabledConnectMatches=witness["enabledConnectMatches"],
                   scaleChooserMatches=witness["scaleChooserMatches"],nativeExit=witness["nativeExit"],
                   semanticReadyMs=elapsed,sampleCount=len(samples),
                   sampledRSSKiBMax=max(r["rssKiB"] for r in samples),
                   sampledPhysicalMiBMax=max(footprints) if len(footprints)==len(samples) else None,
                   physicalSamples=len(footprints),sampledNotTruePeak=True)
        # Preserve the ordinary real native visibility milestone too. The
        # inherited arm immediately rechecks the original ready-main rail.
        self.observe(stage,"state")
        check(type(self.pid) is int and self.pid>1,"invalid owned pid")


def main():
    privacy_preflight()
    check(len(sys.argv) == 3, "usage: main-host.py candidate.app evidence")
    runner = Path(os.environ["RUNNER_TEMP"]).resolve()
    trial,out = [Path(x).resolve() for x in sys.argv[1:]]
    check(trial.parent.parent == runner/"weave-trial" and trial.name == "Weave.app" and
          trial.parent.name.startswith("package.") and out == runner/"weave-launch"/"main-host",
          "not exact owned candidate/evidence paths")
    idle_product()
    out.mkdir(exist_ok=False,parents=True)
    baseline = runner/"weave-main-host-baseline"
    check(not baseline.exists() and not baseline.is_symlink(), "baseline fixture already exists")
    baseline.mkdir(mode=0o700, exist_ok=False)
    os.environ["WEAVE_MAIN_HOST_COMPARISON"] = "1"
    os.environ["WEAVE_MAIN_HOST_SCALE_COMPARISON"] = "1"
    j = None
    work = None
    error = None
    safe = False
    try:
        old = prepare_old(baseline)
        work = Path(tempfile.mkdtemp(prefix="weave-main-host-fixture.",dir=runner))
        j = LargeHostJourney(old,trial,out,work)
        j.setup()
        j.run()
    except Exception as exc:
        error = type(exc).__name__
        if j is not None:
            j.event("host-observation-hold", reason=str(exc) if type(exc) is RuntimeError else error)
            j.report_failure("journey-hold",exc)
        else:
            # No fixture prefs, data or keychain touched before HostJourney.setup.
            print("WEAVE_MAIN_HOST "+json.dumps({"stage":"preflight-hold","error":error}),flush=True)
    finally:
        if j is not None:
            try:
                j.retire()
                safe = all(j.cleanup.values())
            except Exception as exc:
                j.report_failure("cleanup-hold",exc)
                error = error or "cleanup-hold"
            j.save()
        else:
            idle_product()
            safe = True
        (out/"terminal.json").write_text(json.dumps({"actualComparisonComplete":error is None and safe,
              "safeToContinue":safe,"error":error,"fixture":SCALE_FIXTURE,
              "hardwareClaim":False,"baselineOrder":"first","candidateOrder":"second"},sort_keys=True)+"\n")
        if safe:
            if work is not None:
                shutil.rmtree(work)
            if baseline.exists():
                shutil.rmtree(baseline)
    print("WEAVE_MAIN_HOST "+json.dumps({"stage":"terminal","complete":error is None and safe,
              "safeToContinue":safe,"error":error}),flush=True)
    return 0 if error is None and safe else 2

if __name__=="__main__":
    try:
        sys.exit(main())
    except (RuntimeError,ValueError,OSError,subprocess.TimeoutExpired):
        print("WEAVE_MAIN_HOST HOLD: exact preflight or fixture retirement unavailable",file=sys.stderr)
        sys.exit(2)
