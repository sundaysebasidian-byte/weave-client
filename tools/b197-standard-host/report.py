#!/usr/bin/env python3
"""B197 standard CI: report actual ordinary unit XML; strict isolated performance remains separate."""
import argparse, hashlib, importlib.util, json, os, pathlib, re, stat, subprocess, tempfile, time
import read_ported_host as ports
import read_ordinary_extra as extras
import read_traffic_rollback_diagnostic as rollback
from xml.etree import ElementTree as ET

LEGACY = {"TEST-io.weave.client.benchmark.Android197HostBenchmarkTest.xml",
          "TEST-io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest.xml"}
ADDED = "TEST-" + ports.PORTS + ".xml"
THREE = LEGACY | {ADDED}
EXPECTED = LEGACY | {"TEST-" + name + ".xml" for name in ports.EXPECTED} | {
    "TEST-" + extras.LATENCY + ".xml", "TEST-" + extras.NODE + ".xml", "TEST-" + rollback.NAME + ".xml"}
assert len(EXPECTED)==9
GLOB = "TEST-*Android197*BenchmarkTest.xml"
REPORTS = "app/build/test-results/testDebugUnitTest"
MAX = 2_000_000

def need(ok, code):
    if not ok: raise ValueError(code)

def regular(path, limit=MAX):
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    try:
        a=os.fstat(fd);need(stat.S_ISREG(a.st_mode) and 0<a.st_size<=limit,"BOUNDED_REGULAR_FILE")
        with os.fdopen(fd,"rb",closefd=False) as f:b=f.read(limit+1)
        z=os.fstat(fd);need(len(b)==a.st_size==z.st_size and (a.st_dev,a.st_ino,a.st_mtime_ns)==(z.st_dev,z.st_ino,z.st_mtime_ns),"FILE_CHANGED")
        return b,a
    finally: os.close(fd)

def pin(b):return {"bytes":len(b),"sha256":hashlib.sha256(b).hexdigest()}
def write(path,value):path.open("x").write(json.dumps(value,sort_keys=True,indent=2)+"\n")
def read_json(path):
    def unique(pairs):
        result={}
        for key,val in pairs:need(key not in result,"DUPLICATE_JSON_KEY");result[key]=val
        return result
    return json.loads(regular(path)[0],object_pairs_hook=unique)

def binding(root):
    def rev(x):return subprocess.check_output(["git","-C",str(root),"rev-parse",x],text=True).strip()
    sha,tree=rev("HEAD"),rev("HEAD^{tree}")
    env=os.environ
    need(env.get("GITHUB_EVENT_NAME")=="pull_request" and env.get("GITHUB_HEAD_REF")=="ux/android-daily-2026-12-27-b197" and
         env.get("GITHUB_REPOSITORY")=="sundaysebasidian-byte/weave-client" and env.get("GITHUB_REF")=="refs/pull/277/merge" and
         env.get("GITHUB_SHA")==sha and env.get("GITHUB_RUN_ATTEMPT")=="1" and re.fullmatch(r"[1-9][0-9]{0,19}",env.get("GITHUB_RUN_ID","")) and re.fullmatch("[0-9a-f]{40}",tree),"STANDARD_B197_SCOPE")
    event=read_json(pathlib.Path(env["GITHUB_EVENT_PATH"]))
    pr=event["pull_request"];head=pr["head"];base=pr["base"]
    need(event["number"]==277 and pr["number"]==277 and
         event["repository"]["full_name"]=="sundaysebasidian-byte/weave-client" and
         head["repo"]["full_name"]==base["repo"]["full_name"]=="sundaysebasidian-byte/weave-client" and
         head["ref"]==env["GITHUB_HEAD_REF"] and re.fullmatch("[0-9a-f]{40}",head["sha"]),"STANDARD_B197_EVENT")
    return {"commit":sha,"tree":tree,"headCommit":head["sha"],"pr":277,"run":env["GITHUB_RUN_ID"],"attempt":1}

def prepare(root,out,identity):
    need(not out.exists() and not out.is_symlink(),"RAW_DESTINATION_EXISTS")
    out.mkdir(mode=0o700)
    reports=root/REPORTS
    need(not reports.is_symlink() and not any(os.path.lexists(reports/n) for n in EXPECTED)
         and not list(reports.glob(GLOB)),"STALE_XML_BEFORE_UNIT")
    write(out/"pending.json",{"schema":"b197-standard-ordinary-pending-v1","binding":identity,"startedAfterNs":time.time_ns(),"expected":sorted(EXPECTED)})

def task_status_bytes(b):
    if b is None:return False,False
    lines=b.decode("utf-8",errors="strict").splitlines()
    events=[l for l in lines if re.fullmatch(r"> Task :app:testDebugUnitTest(?: (?:FAILED|UP-TO-DATE|FROM-CACHE|SKIPPED|NO-SOURCE))?",l)]
    actual=len(events)==1 and events[0] in ("> Task :app:testDebugUnitTest","> Task :app:testDebugUnitTest FAILED")
    terminals=[l for l in lines if l.startswith(("BUILD SUCCESSFUL in ","BUILD FAILED in "))]
    success=actual and events[0]=="> Task :app:testDebugUnitTest" and len(terminals)==1 and terminals[0].startswith("BUILD SUCCESSFUL in ")
    return actual,success

def capture(root,out,log,identity):
    if not out.exists():out.mkdir(mode=0o700)
    need(out.is_dir() and not out.is_symlink() and not (out/"capture.json").exists(),"CAPTURE_LOCATION")
    rawdir=out/"raw";rawdir.mkdir(mode=0o700)
    pending=out/"pending.json"
    unit_log=regular(log,16*1024*1024)[0] if os.path.lexists(log) else None
    if unit_log is not None:(out/"unit-task.log").write_bytes(unit_log)
    actual,success=task_status_bytes(unit_log)
    data=read_json(pending) if os.path.lexists(pending) else None
    pending_pin=pin(regular(pending)[0]) if data is not None else None
    if data is not None:
        need(set(data)=={"schema","binding","startedAfterNs","expected"} and data["schema"]=="b197-standard-ordinary-pending-v1" and data["binding"]==identity and data["expected"]==sorted(EXPECTED) and type(data["startedAfterNs"]) is int and data["startedAfterNs"]>0,"PENDING_SCOPE")
    files={};bad=[];roster=[];unexpected={}
    if data is not None and actual:
        reports=root/REPORTS;need(not reports.is_symlink(),"REPORTS_SYMLINK")
        roster=sorted(p.name for p in reports.glob(GLOB))
        # Unknown matching suites invalidate the exact legacy/current census, never hide them.
        need(all(re.fullmatch("[A-Za-z0-9_.-]{1,200}",n) for n in roster),"MALFORMED_BENCHMARK_NAME")
        for name in sorted(set(roster)-THREE):
            try:
                b,s=regular(reports/name);need(s.st_mtime_ns>=data["startedAfterNs"],"STALE_UNEXPECTED_XML")
                extra_dir=out/"unexpected";extra_dir.mkdir(mode=0o700,exist_ok=True)
                (extra_dir/name).write_bytes(b);unexpected[name]={**pin(b),"mtimeNs":s.st_mtime_ns}
            except (OSError,ValueError):pass
        for name in sorted(EXPECTED):
            try:
                b,s=regular(reports/name);need(s.st_mtime_ns>=data["startedAfterNs"],"STALE_ORDINARY_XML")
                (rawdir/name).write_bytes(b);files[name]={**pin(b),"mtimeNs":s.st_mtime_ns}
            except (OSError,ValueError):bad.append(name)
    complete=data is not None and actual and success and set(roster)==THREE and set(files)==EXPECTED and not bad
    row={"schema":"b197-standard-ordinary-capture-v1","binding":identity,"actualUnitTaskExecuted":actual and data is not None,"actualUnitTaskSuccess":success and data is not None,
         "observedBenchmarkGlob":roster,"files":files,"unexpectedFiles":unexpected,
         "pendingMarkerPin":pending_pin,"unitTaskLogPin":pin(unit_log) if unit_log is not None else None,
         "missingOrInvalid":sorted(EXPECTED-set(files)),"completeExactRoster":complete,
         "releaseReady":False,"performanceApprovalClaimed":False}
    write(out/"capture.json",row);return row

def ordinary_identity(path,classname,methods):
    raw=regular(path)[0];doc=raw.decode("utf-8",errors="strict")
    need("\x00" not in doc and not re.search(r"<!\s*(?:DOCTYPE|ENTITY)",doc,re.I),"ORDINARY_XML_DECLARATION")
    t=ET.fromstring(doc)
    need(t.tag=="testsuite" and t.get("name")==classname and t.get("tests")==str(len(methods)) and
         all(t.get(k)=="0" for k in ("failures","errors","skipped")),"ORDINARY_SUITE_STATUS")
    cases=t.findall("testcase")
    need(len(cases)==len(methods)==len(list(t.iter("testcase"))) and {c.get("name") for c in cases}==methods and
         all(c.get("classname")==classname for c in cases) and not any(list(t.iter(k)) for k in ("failure","error","skipped")),"ORDINARY_EXACT_TEST_IDENTITIES")
    for key in ("system-out","system-err"):
        direct=t.findall(key)+[o for c in cases for o in c.findall(key)]
        need(len(direct)==len(list(t.iter(key))),"ORDINARY_OUTPUT_NESTING")
        for o in direct:need(not any(line.startswith("BUILD197-DIAG-") for line in (o.text or "").splitlines()),"ISOLATED_XML_NOT_ORDINARY")
    return {"testNames":sorted(methods),**pin(raw)},t

def observations(raw,legacy_reader):
    need(raw.is_dir() and not raw.is_symlink() and set(p.name for p in raw.iterdir())==EXPECTED,"EXACT_NINE_XML_ROSTER")
    need(set(p.name for p in raw.glob(GLOB))==THREE,"EXACT_THREE_BENCHMARK_GLOB")
    identities={
      "io.weave.client.benchmark.Android197HostBenchmarkTest":{"pairedHostBenchmarks"},
      "io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest":{"pairedTrafficAggregation"},
      **ports.EXPECTED,extras.LATENCY:{extras.LATENCY_METHOD},extras.NODE:{extras.NODE_METHOD},rollback.NAME:{rollback.METHOD}}
    need({"TEST-"+c+".xml" for c in identities}==EXPECTED,"EXPECTED_TEST_IDENTITY_ROSTER")
    receipts={}
    for classname,methods in identities.items():
        key="TEST-"+classname+".xml";receipt,t=ordinary_identity(raw/key,classname,methods);receipts[key]=receipt
        if key==ADDED:
            lines=[line for o in t.iter("system-out") for line in (o.text or "").splitlines()]
            need([l for l in lines if l.startswith("BUILD197-SINGLETON-PARITY")]==["BUILD197-SINGLETON-PARITY cases=729 empty=1"],"ORDINARY_SINGLETON_PARITY")
    # The unchanged legacy reader demands exactly two matching classes. Use a
    # private view only after verifying the complete expected nine and exact three.
    spec=importlib.util.spec_from_file_location("original_b197_legacy",legacy_reader)
    old=importlib.util.module_from_spec(spec);spec.loader.exec_module(old)
    with tempfile.TemporaryDirectory() as d:
        p=pathlib.Path(d)
        for name in LEGACY:(p/name).write_bytes(regular(raw/name)[0])
        legacy=old.host(p)
    ported=ports.read_group(raw)
    latency=extras.ordinary_latency(raw/("TEST-"+extras.LATENCY+".xml"))
    node=extras.ordinary_node(raw/("TEST-"+extras.NODE+".xml"))
    e=rollback.parse(raw/("TEST-"+rollback.NAME+".xml"))
    return {"schema":"b197-standard-ordinary-host-observations-v1",
        "legacyOriginalReader":legacy,"portedActualRaw":ported,"latencyActualRaw":latency,"nodeActualRaw":node,"withdrawnEDiagnostic":e,
        "exactXmlIdentities":receipts,"singletonParity":{"signedCases":729,"emptyCases":1},
        "performanceApprovalClaimed":False,"releaseReady":False,"strictIsolatedQualificationStillRequired":True}

def report(root,out,identity):
    r=read_json(out/"capture.json")
    need(r["schema"]=="b197-standard-ordinary-capture-v1" and r["binding"]==identity and
         r["actualUnitTaskExecuted"] is True and r["actualUnitTaskSuccess"] is True and r["completeExactRoster"] is True and
         r["performanceApprovalClaimed"] is False and r["releaseReady"] is False and
         r["observedBenchmarkGlob"]==sorted(THREE) and r["unexpectedFiles"]=={} and r["missingOrInvalid"]==[] and set(r["files"])==EXPECTED,"ORDINARY_CAPTURE_NOT_COMPLETE")
    pending=regular(out/"pending.json")[0];log=regular(out/"unit-task.log",16*1024*1024)[0]
    need(pin(pending)==r["pendingMarkerPin"] and pin(log)==r["unitTaskLogPin"] and task_status_bytes(log)==(True,True),"ORDINARY_TASK_PROOF_PIN")
    data=read_json(out/"pending.json")
    need(data["binding"]==identity and data["expected"]==sorted(EXPECTED) and type(data["startedAfterNs"]) is int and
         all(type(row["mtimeNs"]) is int and row["mtimeNs"]>=data["startedAfterNs"] for row in r["files"].values()),"ORDINARY_TASK_FRESHNESS")
    raw=out/"raw"
    for name,row in r["files"].items():need({k:row[k] for k in ("bytes","sha256")}==pin(regular(raw/name)[0]),"CAPTURE_XML_HASH")
    data=observations(raw,root/"tools/read-android-b197-benchmarks.py")
    write(out/"actual-ordinary-report.json",{"binding":identity,**data})
    print("B197 exact nine ordinary XML; original legacy and current benchmark/diagnostics parsed; independent strict performance and release decision separate.")

def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["prepare","capture","report"]);p.add_argument("--root",required=True,type=pathlib.Path);p.add_argument("--out",required=True,type=pathlib.Path);p.add_argument("--log",type=pathlib.Path)
    a=p.parse_args();identity=binding(a.root)
    if a.mode=="prepare":prepare(a.root,a.out,identity)
    elif a.mode=="capture":
        need(a.log is not None,"TASK_LOG_REQUIRED")
        r=capture(a.root,a.out,a.log,identity)
        print("B197 ordinary raw capture",json.dumps({"actualTask":r["actualUnitTaskExecuted"],"complete":r["completeExactRoster"],"captured":len(r["files"])}))
    else:report(a.root,a.out,identity)
if __name__=="__main__":main()
