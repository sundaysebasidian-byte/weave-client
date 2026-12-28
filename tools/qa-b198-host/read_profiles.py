#!/usr/bin/env python3
"""Source-only controller PREP. Validate all exact worker/JUnit/raw evidence; never infer a release."""
import argparse,hashlib,json,os,pathlib,re,statistics,xml.etree.ElementTree as ET
import verify_threeway as T
import verify_paths as P

MARK=re.compile(r"B198-Q-WORKER class=(B198Q\d{3}) kind=(threeway|independent|general) scope=([A-Za-z0-9-]+) warmup=(20|100|152) fork=([123]) worker=(\d+) pid=(\d+) start=(\d+)")
GENERAL=re.compile(r"B198-(?:P1P3|HISTORIC)-RAW label=([A-Za-z0-9-]+) i=(\d+) old=([0-9,]+) new=([0-9,]+)")
DUP=re.compile(r"B198-DUP-RAW count=(\d+) unique=(true|false) i=(\d+) old=([0-9,]+) new=([0-9,]+)")
GRAPH=re.compile(r"BUILD198-Q-TASK-GRAPH (:[A-Za-z0-9:_\[\]-]+) ([A-Za-z0-9_.$]+)")
JARS={":app:bundleDebugClassesToCompileJar",":app:bundleDebugClassesToRuntimeJar"}
JAR_KIND="com.android.build.gradle.internal.feature.BundleAllClasses"
FORBIDDEN=re.compile(r"lint|assemble|r8|minify|connected|bundle|package.*apk|cmake|externalnativebuild|mergenativelib|mergedebugnativelib|mergereleasenativelib|strip.*debugsymbols")
FORBIDDEN_PACKAGE={":app:packageDebug",":app:packageRelease",":app:packageDebugAndroidTest"}

def need(ok,code):
    if not ok:raise ValueError(code)
def pin(b):return {"bytes":len(b),"sha256":hashlib.sha256(b).hexdigest()}
PROFILE_MANIFEST_SHA256 = "3ac7f6babb21bf7cf481647f5a5ca63cd1e5a7950321c14979fd6af3ce514b40"
def load(path):
    need(hashlib.sha256(path.read_bytes()).hexdigest()==PROFILE_MANIFEST_SHA256,"PROFILE_MANIFEST_EXACT_SHA")
    def unique(items):
        obj={}
        for k,v in items:need(k not in obj,"DUPLICATE_JSON");obj[k]=v
        return obj
    return json.loads(path.read_text(),object_pairs_hook=unique)
def xml(path,klass,methods):
    need(path.is_file() and not path.is_symlink(),"RAW_XML_FILE")
    b=path.read_bytes();need(0<len(b)<=2_000_000 and not re.search(br"<!\s*(?:DOCTYPE|ENTITY)",b,re.I),"RAW_XML_LIMIT_OR_DTD")
    t=ET.fromstring(b.decode("utf-8",errors="strict"))
    cases=t.findall("testcase")
    need(t.tag=="testsuite" and t.get("name")==klass and t.get("tests")==str(len(methods)) and
         all(t.get(k)=="0" for k in ("failures","errors","skipped")) and
         len(cases)==len(methods)==len(list(t.iter("testcase"))) and {c.get("name") for c in cases}==set(methods) and
         all(c.get("classname")==klass for c in cases) and not any(list(t.iter(k)) for k in ("failure","error","skipped")),"RAW_EXACT_TEST_METHODS")
    streams=[]
    for k in ("system-out","system-err"):
        direct=t.findall(k)+[o for c in cases for o in c.findall(k)]
        need(len(direct)==len(list(t.iter(k))),"RAW_OUTPUT_NESTING")
        streams.extend((o.text or "") for o in direct)
    return "\n".join(streams),{**pin(b),"methods":sorted(methods)}
def worker(text,profile):
    marks=[MARK.fullmatch(l) for l in text.splitlines() if l.startswith("B198-Q-WORKER")]
    need(len(marks)==1 and marks[0],"EXACT_WRAPPER_WORKER")
    cname,kind,scope,w,f,worker,pid,start=marks[0].groups()
    w,f,worker,pid,start=map(int,(w,f,worker,pid,start))
    need((cname,kind,scope,w,f)==(profile["class"].split(".")[-1],profile["kind"],profile["scope"],profile["warmup"],profile["fork"]) and min(worker,pid,start)>0,"WRAPPER_PROFILE_BINDING")
    return worker,(pid,start)
def values(s):
    a=tuple(map(int,s.split(",")));need(len(a)==4 and min(a[:2])>0 and min(a[2:])>=0,"GENERAL_METRIC_SHAPE");return a
def general(text,profile):
    rows={};labels=set(profile["labels"]);targets=profile["materialTargets"]
    for ln in text.splitlines():
        if ln.startswith("B198-DUP-RAW"):
            m=DUP.fullmatch(ln);need(m and profile["scope"]=="duplicates","DUPLICATE_RAW_FORMAT")
            n,unique,i,a,b=m.groups();label="duplicates-"+n+"-"+unique
        elif ln.startswith(("B198-P1P3-RAW","B198-HISTORIC-RAW")):
            m=GENERAL.fullmatch(ln);need(m and profile["scope"]!="duplicates","GENERAL_RAW_FORMAT")
            wanted_prefix="B198-P1P3-RAW " if profile["scope"] in ("P1-address","P3-quota-mask") else "B198-HISTORIC-RAW "
            need(ln.startswith(wanted_prefix),"GENERAL_RAW_FAMILY")
            label,i,a,b=m.groups()
        else:continue
        i=int(i);g=rows.setdefault(label,{})
        need(label in labels and 0<=i<40 and i not in g,"GENERAL_RAW_ROSTER")
        g[i]=(values(a),values(b))
    need(set(rows)==labels,"GENERAL_MISSING_LABEL")
    out={};holds=[]
    for l,g in sorted(rows.items()):
        need(set(g)==set(range(40)),"GENERAL_PAIR_CENSUS")
        for view,idx in [("all",list(range(40))),("noGC",[i for i,(a,b) in g.items() if a[3]==b[3]==0])]:
            need(len(idx)>=20,"GENERAL_NO_GC")
            metrics={}
            for j,m in enumerate(("cpu","wall","allocatedBytes")):
                a=[g[i][0][j] for i in idx];b=[g[i][1][j] for i in idx]
                z=sum(x==0 and y>0 for x,y in zip(a,b));v=[y/x for x,y in zip(a,b) if x>0]
                ratio=statistics.median(v) if v else (1.0 if not z else None)
                metrics[m]={"ratio":ratio,"zeroBaselinePositiveCurrent":z,"priorMedian":statistics.median(a),"currentMedian":statistics.median(b),"currentWins":sum(y<x for x,y in zip(a,b))}
                if ratio is None or ratio>1 or z:holds.append({"label":l,"view":view,"metric":m,"reason":"adverse"})
            if l in targets and not all(metrics[m]["ratio"] is not None and metrics[m]["ratio"]<=.9 for m in targets[l]):
                holds.append({"label":l,"view":view,"reason":"target-not-material"})
            out.setdefault(l,{})[view]={"pairs":len(idx),"metrics":metrics}
    return {"metrics":out,"holds":holds,"actualNative":False}
def graph(log):
    lines=log.read_text(encoding="utf-8").splitlines();tasks={}
    for l in lines:
        if not l.startswith("BUILD198-Q-TASK-GRAPH"):continue
        m=GRAPH.fullmatch(l);need(m and m[1] not in tasks,"GRAPH_ROSTER");tasks[m[1]]=m[2]
    need(":app:testDebugUnitTest" in tasks,"GRAPH_TEST_MISSING")
    for name,kind in tasks.items():
        if name in JARS:need(kind==JAR_KIND,"GRAPH_CLASS_JAR_KIND")
        else:need(name not in FORBIDDEN_PACKAGE and not FORBIDDEN.search(name.lower()),"GRAPH_FORBIDDEN_TASK")
    events=[l for l in lines if l.startswith("> Task :app:testDebugUnitTest")]
    terminals=[l for l in lines if l.startswith(("BUILD SUCCESSFUL in ","BUILD FAILED in "))]
    need(events==["> Task :app:testDebugUnitTest"] and len(terminals)==1 and terminals[0].startswith("BUILD SUCCESSFUL in "),"ACTUAL_SINGLE_TEST_TASK")
    return tasks
def read(root,manifest,log):
    profiles=manifest["profiles"];parity=manifest["parityClasses"]
    need(len(profiles)==87 and len({p["class"] for p in profiles})==87 and len(parity)==17 and sum(len(x["methods"]) for x in parity)==75,"BOUND_PROFILE_ROSTER")
    need({(p["scope"],p["warmup"],p["fork"]) for p in profiles if p["kind"]=="threeway"}==T.expected("full"),"ORIGINAL_THREEWAY_ROSTER")
    need({(p["scope"],p["warmup"],p["fork"]) for p in profiles if p["kind"]=="independent"}=={(s,w,f) for s in P.ROSTERS for w in (20,152) for f in (1,2,3)},"ORIGINAL_INDEPENDENT_ROSTER")
    expected={"TEST-"+p["class"]+".xml" for p in profiles+parity}
    need(set(p.name for p in root.glob("TEST-*.xml"))==expected,"EXACT_RAW_XML_ROSTER")
    graphdata=graph(log);workers=set();pids=set();results={};groups={};pins={}
    for p in profiles:
        name="TEST-"+p["class"]+".xml";text,proof=xml(root/name,p["class"],[p["method"]]);pins[name]=proof
        wid,pid=worker(text,p);need(wid not in workers and pid not in pids,"DUPLICATE_ACTUAL_WORKER");workers.add(wid);pids.add(pid)
        known=("B198-STAGE ","B198-RAW ","B198-PATH-WORKER ","B198-PATH ","B198-P1P3-RAW ","B198-HISTORIC-RAW ","B198-DUP-RAW ")
        if p["kind"]=="threeway":allowed=known[:2]
        elif p["kind"]=="independent":allowed=known[2:4]
        elif p["scope"]=="duplicates":allowed=(known[6],)
        elif p["scope"] in ("P1-address","P3-quota-mask"):allowed=(known[4],)
        else:allowed=(known[5],)
        need(not any(l.startswith(known) and not l.startswith(allowed) for l in text.splitlines()),"PROFILE_RAW_FAMILY")
        if p["kind"]=="threeway":
            k,other,data=T.receipt(text);need(k==(p["scope"],p["warmup"],p["fork"]) and other==pid and data["worker"]==wid,"THREEWAY_WORKER_CROSSLINK")
            group="node-small" if p["scope"].startswith("node-") else "throughput-fold";holds=data["adverse"]
        elif p["kind"]=="independent":
            k,other,data=P.one(text);need(k==(p["scope"],p["warmup"],p["fork"]) and other==pid and data["worker"]==wid,"INDEPENDENT_WORKER_CROSSLINK")
            group=p["scope"];holds=data["holds"]
        else:
            data=general(text,p);group=p["scope"];holds=data["holds"]
        results[p["class"]]={"profile":p,"data":data,"rawXml":proof,"holds":holds}
        groups.setdefault(group,[]).append({"class":p["class"],"hold":bool(holds)})
    for p in parity:
        name="TEST-"+p["class"]+".xml";_,proof=xml(root/name,p["class"],p["methods"]);pins[name]=proof
    need(len(workers)==len(pids)==87 and len(groups)==12,"GLOBAL_WORKER_SCOPE_CENSUS")
    qualified=sorted(k for k,v in groups.items() if all(not x["hold"] for x in v));held=sorted(set(groups)-set(qualified))
    return {"schema":"b198-single-host-qualification-v1","profileTree":manifest["profileTree"],"workers":len(workers),
      "parityMethods":75,"metrics":results,"groupResults":groups,"allQualifyingScopes":qualified,"allHeldScopes":held,
      "atLeastTenScopes":len(qualified)>=10,"rawXmlPins":pins,"actualTaskGraph":graphdata,"nativeExecutionClaimed":False,
      "releaseReady":False,"performanceApprovalClaimed":False,"note":"Actual shape and candidate-side scope only. Independently review before selecting source; final release requires exact selected source full host/native/same-signer acceptance."}
def verify_capture(root,manifest,log,receipt_path):
    def unique(items):
        out={}
        for k,v in items:need(k not in out,"DUPLICATE_CAPTURE_KEY");out[k]=v
        return out
    receipt=json.loads(receipt_path.read_text(),object_pairs_hook=unique)
    b=receipt["binding"]
    need(receipt["schema"]=="b198-profile-host-capture-v1" and receipt["complete"] is True and receipt["actualTaskStarted"] is True and
         receipt["actualTaskSuccess"] is True and receipt["gradleExitCode"]==0 and receipt["missing"]==receipt["unexpected"]==[] and receipt["unexpectedFiles"]=={} and
         receipt["actualNative"] is False and receipt["releaseReady"] is False and b["sourceTree"]==manifest["profileTree"] and b["attempt"]==1 and b["profileManifestSHA256"]==PROFILE_MANIFEST_SHA256,"ACTUAL_CAPTURE_INCOMPLETE")
    need(b["source"]==os.environ.get("WEAVE_B198_SOURCE_SHA") and b["sourceParent"]==os.environ.get("WEAVE_B198_SOURCE_PARENT") and b["controlTree"]==os.environ.get("WEAVE_B198_CONTROL_TREE") and b["control"]==os.environ.get("GITHUB_SHA") and b["run"]==os.environ.get("GITHUB_RUN_ID") and os.environ.get("GITHUB_RUN_ATTEMPT")=="1","ACTUAL_CAPTURE_BINDING")
    pending=receipt_path.parent/"pending.json";p=pending.read_bytes()
    doc=json.loads(p,object_pairs_hook=unique)
    names={"TEST-"+c["class"]+".xml" for c in manifest["profiles"]+manifest["parityClasses"]}
    need(pin(p)==receipt["pendingPin"] and pin(log.read_bytes())==receipt["logPin"] and doc["binding"]==b and doc["expected"]==sorted(names) and set(receipt["files"])==names,"ACTUAL_CAPTURE_PINS")
    for name,x in receipt["files"].items():
        need({k:x[k] for k in ("bytes","sha256")}==pin((root/name).read_bytes()) and type(x["mtimeNs"]) is int and x["mtimeNs"]>=doc["startedAfterNs"],"ACTUAL_RAW_GENERATION")
    return receipt

def main():
    p=argparse.ArgumentParser();p.add_argument("root",type=pathlib.Path);p.add_argument("manifest",type=pathlib.Path);p.add_argument("log",type=pathlib.Path);p.add_argument("output",type=pathlib.Path);p.add_argument("--capture",required=True,type=pathlib.Path);a=p.parse_args()
    manifest=load(a.manifest);capture=verify_capture(a.root,manifest,a.log,a.capture)
    result=read(a.root,manifest,a.log);result["binding"]=capture["binding"];result["profileManifestSHA256"]=PROFILE_MANIFEST_SHA256;result["captureReceiptSHA256"]=pin(a.capture.read_bytes())["sha256"]
    a.output.open("x").write(json.dumps(result,indent=2,sort_keys=True)+"\n")
    print("ALL 87 exact fresh-worker results; qualified candidate scopes",len(result["allQualifyingScopes"]),"held",len(result["allHeldScopes"]))
    if not result["atLeastTenScopes"]:raise SystemExit(2)
if __name__=="__main__":main()
