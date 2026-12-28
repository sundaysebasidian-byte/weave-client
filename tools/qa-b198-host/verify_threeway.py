#!/usr/bin/env python3
"""Strict new diagnostic data parser. No release decision or synthetic performance credit."""
import argparse, itertools, json, math, pathlib, re, statistics, sys

TARGETS = {"node-1", "throughput-48-4-video"}
SHORT = TARGETS | {"node-0", "node-12", "throughput-48-4-download"}
WARM = {"node-"+str(n) for n in (0,1,12,48,1024,8192)} | {
    "throughput-48-4-video", "throughput-48-48-video", "throughput-1024-12-video",
    "throughput-8192-16-video", "throughput-48-4-download"}
CALLS = {"node-"+str(n): x for n,x in ((0,1200),(1,1200),(12,1200),(48,450),(1024,100),(8192,25))}
CALLS.update({"throughput-"+n: x for n,x in (("48-4-video",800),("48-48-video",800),
    ("1024-12-video",250),("8192-16-video",70),("48-4-download",800))})
STAGE = re.compile(r"B198-STAGE label=([a-z0-9-]+) warmup=(20|152) fork=([123]) worker=(\d+) pid=(\d+) start=(\d+) calls=(\d+) sets=42")
RAW = re.compile(r"B198-RAW A=([0-9,;-]+) B=([0-9,;-]+) C=([0-9,;-]+)")

def rows(s):
    a = [tuple(map(int,x.split(","))) for x in s.split(";")]
    if len(a) != 42 or any(len(x)!=5 or min(x[:2]) <= 0 or min(x[2:4]) < 0 or x[4] < -1 for x in a):
        raise ValueError("raw rows")
    return a

def receipt(text):
    stage = [STAGE.fullmatch(x) for x in text.splitlines() if x.startswith("B198-STAGE")]
    raw = [RAW.fullmatch(x) for x in text.splitlines() if x.startswith("B198-RAW")]
    if len(stage)!=1 or not stage[0] or len(raw)!=1 or not raw[0]:
        raise ValueError("unique exact raw/header")
    label, w, f, worker, pid, start, calls = stage[0].groups()
    w,f,worker,pid,start,calls = map(int,(w,f,worker,pid,start,calls))
    if min(worker,pid,start) <= 0 or CALLS.get(label)!=calls or label not in (SHORT if w==20 else WARM):
        raise ValueError("binding/roster")
    xs = [rows(x) for x in raw[0].groups()]
    pairs = {}
    for ref,x in zip(("A","B"),xs[:2]):
        y=xs[2]
        for view,inds in (("all",list(range(42))),("noGC",[i for i in range(42) if x[i][3]==y[i][3]==0])):
            if len(inds)<20: raise ValueError("insufficient noGC")
            d={}
            for j,m in enumerate(("cpu","wall","allocatedBytes")):
                # Zero baseline allocation may remain zero; never treat a new positive
                # allocation over zero as improvement or drop it from the adverse gate.
                v=[y[i][j]/x[i][j] for i in inds if x[i][j]!=0]
                zero_add=sum(x[i][j]==0 and y[i][j]>0 for i in inds)
                d[m]={"pairedMedianRatio":statistics.median(v) if v else (1.0 if zero_add==0 else None),
                      "zeroBaselinePositiveCandidate":zero_add,
                      "referenceMedian":statistics.median(x[i][j] for i in inds),
                      "candidateMedian":statistics.median(y[i][j] for i in inds),
                      "candidateWins":sum(y[i][j]<x[i][j] for i in inds)}
            pairs[ref,view]=(len(inds),d)
    adverse=[]
    for (ref,view),(n,v) in pairs.items():
        for metric,ds in v.items():
            ratio=ds["pairedMedianRatio"]
            threshold=0.90 if ref=="B" and w==20 and label in TARGETS and metric in ("cpu","wall") else 1.0
            # At each exact target both CPU and wall must improve at least 10%
            # from V9 in the short test in every fresh fork.
            if ratio is None or ds["zeroBaselinePositiveCandidate"] or ratio>threshold:
                adverse.append([ref,view,metric,ratio,threshold])
    return (label,w,f),(pid,start),{"worker":worker,"pairs":{("/".join(k)):{"pairs":v[0],"metrics":v[1]} for k,v in pairs.items()},
        "adverse":adverse,"actualNative":False}

def expected(mode):
    return {(label,w,f) for w,labels in ((20,TARGETS),(152,TARGETS)) for label in labels for f in range(1,4)} if mode=="targets" else {
        (label,w,f) for w,labels in ((20,SHORT),(152,WARM)) for label in labels for f in range(1,4)}

def aggregate(texts,mode):
    out={}; workers=set()
    for text in texts:
        key,worker,value=receipt(text)
        if key in out or worker in workers:raise ValueError("duplicate scope/worker")
        workers.add(worker);out[key]=value
    if set(out)!=expected(mode):raise ValueError("incomplete or extraneous exact roster")
    return {"mode":mode,"workerCount":len(workers),"complete":True,
            "allPassed":all(not v["adverse"] for v in out.values()),
            "actualNative":False,"releaseReady":False,
            "results":{"|".join(map(str,key)):value for key,value in sorted(out.items())}}

def controls():
    # Controller-only synthetic negative tests, not product/JVM measurements.
    def fixture(label="node-1",w=20,f=1,pid=1,cs=80,n=42,gc=0):
        samples=lambda x,g=0: ";".join([f"{x},{x},{x},{g},0"]*n)
        return f"B198-STAGE label={label} warmup={w} fork={f} worker=1 pid={pid} start=1 calls={CALLS[label]} sets=42\nB198-RAW A={samples(100)} B={samples(100)} C={samples(cs,gc)}\n"
    good=fixture()
    assert not receipt(good)[2]["adverse"]
    assert receipt(fixture(cs=91))[2]["adverse"]
    assert receipt(fixture(cs=101))[2]["adverse"]
    bads=[good+good,fixture(n=41),fixture(gc=1),good.replace("calls=1200","calls=1")]
    for bad in bads:
        try: receipt(bad)
        except ValueError: pass
        else: raise AssertionError("invalid receipt accepted")
    texts=[fixture(label,w,f,pid=i+1) for i,(label,w,f) in enumerate(sorted(expected("targets")))]
    assert aggregate(texts,"targets")["allPassed"]
    for bad in [texts[:-1],texts+[texts[0]]]:
        try: aggregate(bad,"targets")
        except ValueError: pass
        else: raise AssertionError("invalid roster accepted")
    print("CONTROLLER SYNTHETIC controls=10 PASS (not Kotlin performance)")

if __name__=="__main__":
    p=argparse.ArgumentParser()
    p.add_argument("--selftest",action="store_true")
    p.add_argument("--mode",choices=("targets","full"),default="targets")
    p.add_argument("logs",type=pathlib.Path,nargs="*")
    a=p.parse_args()
    if a.selftest: controls()
    else:
        r=aggregate([p.read_text() for p in a.logs],a.mode)
        print(json.dumps(r,indent=2,sort_keys=True))
        sys.exit(0 if r["allPassed"] else 1)
