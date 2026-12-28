#!/usr/bin/env python3
"""Verify exact B197 host JUnit and native paired raw rosters. Performance verdict is independent."""
import argparse
import json
import pathlib
import re
import xml.etree.ElementTree as ET

HOST = {
    "io.weave.client.benchmark.Android197HostBenchmarkTest": (
        "pairedHostBenchmarks",
        {"policy-A", "observe-B", "connection-copy-D", "owner-capacity-F", "stable-snapshot-G",
         "plain-redactor-J", "mixed-redactor-J"},
    ),
    "io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest": (
        "pairedTrafficAggregation", {"traffic-counter-E-4096", "traffic-counter-E-128"},
    ),
}
NATIVE = {"resolve-C", "rank-H-1", "rank-H-4", "route-I-true", "route-I-false"}
HOST_ROW = re.compile(r"BUILD197-RAW ([a-zA-Z0-9-]+) old=([0-9,;]+) new=([0-9,;]+)")
NATIVE_ROW = re.compile(r"BUILD197-NATIVE ([a-zA-Z0-9-]+) old=([0-9,]+) new=([0-9,]+)")
CALLS = re.compile(r"BUILD197-NATIVE-CALLS resolve-C old=(\d+) new=(\d+)")

def require(ok, reason):
    if not ok:
        raise SystemExit(reason)

def summary(a, b, kind):
    require(len(a) == len(b) and bool(a), "paired count mismatch")
    return {"unit": kind, "prior": sorted(a)[len(a)//2], "current": sorted(b)[len(b)//2],
            "currentWins": sum(x > y for x, y in zip(a,b)), "pairs": len(a)}

def host_samples(raw):
    items = [x.split(",") for x in raw.split(";")]
    require(len(items) == 40 and all(len(x) == 2 for x in items), "host pair shape")
    values = [tuple(map(int,x)) for x in items]
    require(all(ns > 0 and alloc >= 0 for ns,alloc in values), "host sample range")
    return values

def host(path):
    expected = {f"TEST-{suite}.xml" for suite in HOST}
    paths = {p.name:p for p in path.glob("TEST-*Android197*BenchmarkTest.xml")}
    require(set(paths) == expected, "host XML roster")
    results = {}
    for suite,(method,labels) in HOST.items():
        p=paths[f"TEST-{suite}.xml"]
        with p.open("rb") as stream:
            raw = stream.read(2_000_001)
        require(len(raw) <= 2_000_000, "host XML size")
        try:
            document = raw.decode("utf-8", errors="strict")
        except UnicodeDecodeError:
            raise SystemExit("host XML must be UTF-8")
        require("\x00" not in document, "host XML must be text")
        require("<!DOCTYPE" not in document.upper() and "<!ENTITY" not in document.upper(), "host XML DTD")
        root=ET.fromstring(document)
        require(root.tag=="testsuite" and root.get("name")==suite and root.get("tests")=="1"
                and all(root.get(k)=="0" for k in ("failures","errors","skipped")), "host suite not actual pass")
        cases=root.findall("testcase")
        require(len(cases)==1 and len(list(root.iter("testcase")))==1 and cases[0].get("name")==method and cases[0].get("classname")==suite
                and all(not list(root.iter(k)) for k in ("failure","error","skipped")), "host testcase")
        local=set()
        output_nodes=root.findall("system-out")+cases[0].findall("system-out")
        require(len(output_nodes)==len(list(root.iter("system-out"))), "host output nesting")
        for node in output_nodes:
            for line in (node.text or "").splitlines():
                if not line.startswith("BUILD197-RAW"): continue
                row=HOST_ROW.fullmatch(line)
                require(row is not None,"malformed host measurement")
                label,old,new=row.groups()
                require(label in labels and label not in local,"host label mismatch")
                local.add(label)
                a,b=host_samples(old),host_samples(new)
                results[label]=[summary([x[0] for x in a],[x[0] for x in b],"ns"),
                                summary([x[1] for x in a],[x[1] for x in b],"allocated bytes")]
        require(local==labels,"missing host samples")
    return results

def native(path):
    require(path.stat().st_size <= 32_768,"native raw size")
    results={}
    counted=False
    for line in path.read_text(encoding="ascii").splitlines():
        call=CALLS.fullmatch(line)
        if call:
            old,new=map(int,call.groups())
            require(not counted and (old,new)==(4,2),"native exact package calls")
            counted=True
            results["resolve-C-calls"]={"unit":"actual PackageManager calls per snapshot","prior":old,"current":new}
            continue
        row=NATIVE_ROW.fullmatch(line)
        require(row is not None,"unexpected native artifact line")
        label,prior,current=row.groups()
        require(label in NATIVE and label not in results,"native label roster")
        a,b=[int(x) for x in prior.split(",")],[int(x) for x in current.split(",")]
        require(len(a)==len(b)==60 and min(a)>0 and min(b)>0,"native sample count/range")
        results[label]=[summary(a,b,"ns")]
    require(counted and set(results)==NATIVE|{"resolve-C-calls"},"native roster incomplete")
    return results

if __name__=="__main__":
    p=argparse.ArgumentParser()
    modes=p.add_mutually_exclusive_group(required=True)
    modes.add_argument("--host",type=pathlib.Path)
    modes.add_argument("--native",type=pathlib.Path)
    args=p.parse_args()
    result=host(args.host) if args.host else native(args.native)
    print(json.dumps(result,sort_keys=True,indent=2))
