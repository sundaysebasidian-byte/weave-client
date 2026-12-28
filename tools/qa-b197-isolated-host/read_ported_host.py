#!/usr/bin/env python3
"""Strict same-run evidence only; no automatic performance/release approval."""
import argparse, csv, hashlib, io, json, os, re, statistics, subprocess
from pathlib import Path
from xml.etree import ElementTree as ET

TREE="93103066a5f771c3676408b467a5964147f869e1"
PORTS="io.weave.client.benchmark.Android197AdditionalHostBenchmarkTest"
DECODER="io.weave.client.subscription.StoredUsageActualHostBenchmarkTest"
OVERFLOW="io.weave.client.subscription.StoredUsageDecoderOverflowTest"
CHOICE="io.weave.client.core.quality.ThroughputSamplesTest"
EXPECTED={
    PORTS:{"trafficRankPortsSaturationOrderAndMeasuredWork","sparseThroughputPortsPositiveTieFreshnessAndMeasuredWork"},
    DECODER:{"actualStoredUsageWithKotlinDomainAndPairedHostWorkloads"},
    OVERFLOW:{"fixedOverflowQuotientPreservesAllFourFieldBoundaries"},
    CHOICE:{"requiresObservedFixedMemberAndFreshSamplesOnTheSameTransport","sparseRecommendationKeepsFirstEqualRateAndFreshUpdatedNetwork"},
}
LABELS={"traffic-rank-0","traffic-rank-1","traffic-rank-12","traffic-rank-419","traffic-rank-420","traffic-rank-421","traffic-rank-3600",
        "traffic-rank-420-high-unique","traffic-rank-420-all-unique","traffic-rank-3600-high-unique","traffic-rank-3600-all-unique",
        "throughput-48-4","throughput-48-48","throughput-1024-12","throughput-8192-16"}
CSV_HEADER="fork,label,n,repeat,pair,first,old_cpu,old_alloc,old_wall,new_cpu,new_alloc,new_wall"

def need(value,message):
    if not value:raise ValueError(message)

def digest(data):return hashlib.sha256(data).hexdigest()

def suite(path,name):
    need(path.is_file() and not path.is_symlink(),"EXACT_REGULAR_XML")
    raw=path.read_bytes()
    need(0<len(raw)<=2*1024*1024 and not re.search(br"<!\s*(?:DOCTYPE|ENTITY)",raw,re.I),"XML_LIMIT_OR_DECLARATION")
    root=ET.fromstring(raw)
    methods=EXPECTED[name]
    need(root.tag=="testsuite" and root.get("name")==name and root.get("tests")==str(len(methods)) and
         all(root.get(k)=="0" for k in ("skipped","errors","failures")),"XML_SUITE_STATUS")
    cases=root.findall("testcase")
    need(len(cases)==len(methods) and {c.get("name") for c in cases}==methods and
         all(c.get("classname")==name and not any(c.find(k) is not None for k in ("skipped","failure","error")) for c in cases),"XML_EXACT_TEST_IDENTITIES")
    stdout=root.findall("system-out");stderr=root.findall("system-err")
    need(len(stdout)<=1 and len(stderr)<=1,"XML_DUPLICATE_OUTPUT")
    return {"bytes":len(raw),"sha256":digest(raw),"testNames":sorted(methods)}, (stdout[0].text or "" if stdout else ""), (stderr[0].text or "" if stderr else "")

def metric(old,new):
    need(len(old)==len(new)>0 and all(x>=0 for x in old+new),"METRIC_CONTRACT")
    # Zero old allocation is permitted; preserve undefined ratio instead of dividing by zero.
    ratios=[b/a for a,b in zip(old,new) if a>0]
    return {"priorMedian":statistics.median(old),"currentMedian":statistics.median(new),
            "pairedMedianRatio":statistics.median(ratios) if ratios else None,
            "zeroPrior":sum(a==0 for a in old),"currentWins":sum(b<a for a,b in zip(old,new))}

def aggregate(rows,indices):
    return {"pairs":len(indices),
            **{k:metric([rows[i][0][c] for i in indices],[rows[i][1][c] for i in indices])
               for c,k in enumerate(("cpu","wall","allocatedBytes"))}}

def port_records(stdout):
    parities=[l for l in stdout.splitlines() if l.startswith("BUILD197-PORT-PARITY")]
    need(sorted(parities)==["BUILD197-PORT-PARITY throughput=12","BUILD197-PORT-PARITY traffic-boundary=11","BUILD197-PORT-PARITY traffic-signed=32","BUILD197-PORT-PARITY traffic=203"],"PORT_PARITY")
    rs={}
    for line in stdout.splitlines():
        if not line.startswith("BUILD197-PORT "):continue
        m=re.fullmatch(r"BUILD197-PORT ([A-Za-z0-9-]+) old=([0-9,;]+) new=([0-9,;]+)",line)
        need(m is not None,"PORT_RAW_FORMAT")
        label,a,b=m.groups();need(label in LABELS and label not in rs,"PORT_ROSTER_DUPLICATE")
        def decode(s):
            x=[list(map(int,p.split(","))) for p in s.split(";")]
            need(len(x)==40 and all(len(r)==4 and r[0]>0 and r[1]>0 and r[2]>=0 and r[3]>=0 for r in x),"PORT_ROW_CONTRACT")
            return x
        pairs=list(zip(decode(a),decode(b)))
        no_gc=[i for i,(x,y) in enumerate(pairs) if x[3]==0 and y[3]==0]
        need(len(no_gc)>=20,"INSUFFICIENT_NO_GC_PAIRS")
        rs[label]={"all":aggregate(pairs,list(range(40))),"noGC":aggregate(pairs,no_gc),
                   "gcAffectedPairs":40-len(no_gc)}
    need(set(rs)==LABELS,"PORT_MISSING_LABELS")
    return rs

def decoder_records(stdout,stderr):
    need(stderr.splitlines().count("exact Java decoder parity 40674 cases")==1,"DECODER_PARITY")
    lines=stdout.splitlines();need(lines.count(CSV_HEADER)==1,"DECODER_HEADER")
    index=lines.index(CSV_HEADER); rows={}
    for line in lines[index+1:]:
        if not line:continue
        parts=line.split(",")
        need(len(parts)==12 and parts[0]=="0" and parts[1] in {"normal","wide","mixed"} and
             parts[2] in {"16","256","4096"},"DECODER_ROW_FORMAT")
        label,n=parts[1],int(parts[2]); rep,pair=int(parts[3]),int(parts[4])
        need(rep==max(2,2048//n) and 0<=pair<60 and parts[5]==("old" if pair%2==0 else "new"),"DECODER_ORDER")
        need(all(re.fullmatch(r"[0-9]+",s) for s in parts[6:]),"DECODER_NUMBER")
        a,al,aw,b,bl,bw=map(int,parts[6:]);need(min(a,aw,b,bw)>0,"DECODER_TIMING")
        key=label+"-"+str(n); group=rows.setdefault(key,{})
        need(pair not in group,"DECODER_DUPLICATE_PAIR");group[pair]=([a,aw,al],[b,bw,bl])
    need(set(rows)=={s+"-"+str(n) for s in ("normal","wide","mixed") for n in (16,256,4096)},"DECODER_MISSING_STRATUM")
    out={}
    for k,g in rows.items():
        need(set(g)==set(range(60)),"DECODER_MISSING_PAIR")
        out[k]=aggregate([g[i] for i in range(60)],list(range(60)))
    return out

def read_group(report_dir):
    files={}; captured={}
    for name in EXPECTED:
        filename="TEST-"+name+".xml"
        spec,out,err=suite(report_dir/filename,name)
        files[filename]=spec;captured[name]=(out,err)
    p=port_records(captured[PORTS][0]);d=decoder_records(*captured[DECODER])
    flags=[]
    for label,result in p.items():
        for view in ("all","noGC"):
            for m in ("cpu","wall","allocatedBytes"):
                ratio=result[view][m]["pairedMedianRatio"]
                if ratio is not None and ratio>1:flags.append({"label":label,"view":view,"metric":m,"ratio":ratio})
    for label,result in d.items():
        for m in ("cpu","wall","allocatedBytes"):
            ratio=result[m]["pairedMedianRatio"]
            if ratio is not None and ratio>1:flags.append({"label":"decoder-"+label,"view":"all","metric":m,"ratio":ratio})
    return {"counts":{"testSuites":4,"testMethods":6,"KotlinPortPairs":600,"decoderPairs":540,
                      "trafficParityControls":203,"trafficBoundaryParityControls":11,"trafficSignedParityControls":32,"throughputEdgeParityControls":12,"decoderParityControls":40674},
            "files":files,"actualKotlinHostPorts":p,"actualDomainJavaDecoder":d,
            "allObservedAdverseMedianFlags":flags,
            "releaseReady":False,"performanceApprovalClaimed":False,"nativeExecutionClaimed":False}

def bind(source,expected_commit,run_id,attempt):
    need(re.fullmatch(r"[a-f0-9]{40}",expected_commit) is not None and
         re.fullmatch(r"[1-9][0-9]{0,19}",run_id) is not None and attempt=="1","RUN_SCOPE")
    def rev(ref):
        return subprocess.check_output(["git","-C",str(source),"rev-parse",ref],text=True).strip()
    need(rev("HEAD")==expected_commit and rev("HEAD^{tree}")==TREE,"SOURCE_BINDING")
    return {"commit":expected_commit,"tree":TREE,"runId":run_id,"attempt":1}

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--source",type=Path,required=True)
    p.add_argument("--expected-commit",required=True)
    p.add_argument("--run-id",required=True);p.add_argument("--attempt",required=True)
    p.add_argument("--out",type=Path,required=True);args=p.parse_args()
    identity=bind(args.source,args.expected_commit,args.run_id,args.attempt)
    result=read_group(args.source/"app/build/test-results/testDebugUnitTest")
    with args.out.open("x") as f:json.dump({"schema":"b197-three-independent-ported-host-actual-v1","binding":identity,**result},f,sort_keys=True,indent=2);f.write("\n")
if __name__=="__main__":main()
