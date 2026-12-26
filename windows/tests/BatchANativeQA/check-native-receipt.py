#!/usr/bin/env python3
"""Test-only future native assertion comparator. --self-check uses invented data only."""
from pathlib import Path
from decimal import Decimal
import json, hashlib, argparse, copy, re, sys, xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parent
E=json.loads((ROOT/"fixture-expected.json").read_text())
Q=E["lazy"];EXPECTED_TREE="f2927a7bf978d964018e98956de0872372285419"
class Reject(ValueError):pass
def require(ok,msg):
    if not ok:raise Reject(msg)
def verify_controls(c):
    # Compare precise measurements from actual native receipt; no visual inference.
    apps=c["apps"]
    expected_pairs={(scenario,locale) for scenario in ("apps-zero","apps-positive-zero","apps-25-75") for locale in ("en","zh")}
    actual_pairs={(x["scenario"],x["locale"]) for x in apps}
    require(len(apps)==len(expected_pairs)==len(actual_pairs) and actual_pairs==expected_pairs,"six exact scenario/locale app captures required")
    for a in apps:
        expected=E["fixtures"][a["scenario"]];loc=a["locale"]
        require(a["observedDownload"]==expected["download"] and a["observedUpload"]==expected["upload"],"app observed totals differ")
        require(a["direct"]==expected["direct"] and a["unclassified"]==expected["unclassified"],"app coverage difference")
        rows=a["groups"];require(len(rows)==len(expected["groups"]),"app groups missing")
        for got,exp in zip(rows,expected["groups"]):
            require(all(got[k]==exp[k] for k in ("name","connections","download","upload")),"group fields differ")
            name=exp["name"] if exp["name"] is not None else ("Unidentified apps" if loc=="en" else "未识别应用")
            require(got["visibleLabel"]==name,"group label/unknown wrong")
            txt=(f'Down {exp["download"]} B, up {exp["upload"]} B · Connections: {exp["connections"]}' if loc=="en" else f'下载 {exp["download"]} B，上传 {exp["upload"]} B，{exp["connections"]} 个连接')
            require(got["counterText"]==txt,"ordinary measured byte/count label wrong")
            share=exp["sharePercent"];bars=got["bars"]
            if share is None:
                require(bars==[],"zero denominator exposed false percent/bar")
            else:
                value=Decimal(share);label=(f"{value}% of observed proxy traffic" if loc=="en" else f"占本次可见代理流量 {value}%")
                require(len(bars)==1 and Decimal(str(bars[0]["value"]))==value and bars[0]["name"]==label,"positive-denominator share value/accessible Name wrong")
    l=c["lazy"]
    def stage(key,ids,view_count,element_count,selected=None):
        a=l[key]
        require(a["visibleIds"]==ids,key+": wrong visible order/ids")
        require(a["cumulativeFactoryViews"]==view_count and a["cumulativeElements"]==element_count,key+": measured constructor count wrong")
        require(a["selectedId"]==selected,key+": stale or lost selection")
    stage("baselineTen",Q["ten"],100,400)
    stage("candidateTen",Q["ten"],10,40,Q["selected"])
    stage("candidateRevealAll",Q["all"],100,400,Q["selected"])
    stage("candidateQuarter",Q["quarter"],100,400,Q["selected"])
    stage("candidateHideAll",Q["none"],100,400)
    stage("candidateTenAgain",Q["ten"],100,400)
    stage("candidateTcp",Q["tcp"],100,400)
    stage("candidateTenTcp",Q["tenTcp"],100,400)
    require(l["GETsDuringLocalFilters"]==0 and l["DELETEsDuringLocalFilters"]==[],"local filter issued controller request")
    require(l["freshRefreshOldViewReferences"]==0 and l["lateTabExcursionRestoredId"] is None,"stale view/selection")
    require(l["validExplicitCloseIds"]==[Q["selected"]],"explicit close exact target once not verified")
    faults=c["faults"]
    require(set(faults)=={"InvalidOperationException","COMException"},"both deliberate fault paths required; if unavailable native gate stays pending")
    for typ,a in faults.items():
        require(a["selectedBeforeFault"]==Q["selected"] and a["insertedBeforeFault"]==Q["insertBeforeFault"] and a["faultAtId"]==Q["fault"],typ+": not partial insertion")
        require(a["actualVisibleCountAtFault"]==11 and a["oldSelectionAtFault"]==Q["selected"],typ+": did not prove one native new insertion before fault")
        require(a["afterCurrentNull"] is True and a["afterCacheCount"]==0 and a["afterOrderedCount"]==0 and a["afterVisibleCount"]==0 and a["afterSelectedId"] is None and a["afterCloseEnabled"] is False,typ+": actionable/stale partial state")
        require(a["DELETEIds"]==[] and a["afterLocalFilterCloseEnabled"] is False,typ+": stale close enabled or DELETE")
        expected_error="Connections unavailable. Check the session and installed service version." if a["locale"]=="en" else "无法读取连接。请确认仍已连接，并使用与客户端配套的服务。"
        require(a["locale"] in ("en","zh") and a["statusText"]==expected_error,typ+": failure feedback")
        require(a["refreshVisibleIds"]==Q["all"] and a["refreshSelectedId"] is None and a["refreshNewViews"]==100 and a["refreshOldViewReferences"]==0 and a["refreshCurrentPresent"] is True,typ+": recovery not fresh")
    return "6 app locale controls, exact lazy fixture projections and constructor counts, exact 2 partial insertion faults; receipt field comparisons only"
def verify_raw(c,raw_root):
    require(c["schema"]=="weave-batch-a-native-receipt-v1" and c["evidenceMode"]=="native-windows","not a genuine native-mode receipt")
    require(c["sourceTree"]==EXPECTED_TREE,"source tree differs; reconcile after actual merge before comparing")
    for key in ("ordinaryBinarySha256","qaBinarySha256","qaOverlaySha256","rawTrxSha256"):
        require(bool(re.fullmatch(r"[0-9a-f]{64}",c[key])),key+": invalid digest")
    require(c["ordinaryBinarySha256"]!=c["qaBinarySha256"],"QA and normal artifact must be distinct")
    raw_root=raw_root.resolve(strict=True); kinds=set(); used=set(); trx=[]
    for a in c["rawArtifacts"]:
        rel=Path(a["path"])
        require(not rel.is_absolute() and ".." not in rel.parts and rel.as_posix() not in used,"unsafe/repeated raw artifact path")
        used.add(rel.as_posix());p=raw_root/rel
        require(p.is_file() and p.resolve().is_relative_to(raw_root) and not p.is_symlink(),"missing or unsafe raw evidence")
        require(0<p.stat().st_size<=32*1024*1024 and p.stat().st_size==a["bytes"],"invalid raw evidence size")
        b=p.read_bytes();require(hashlib.sha256(b).hexdigest()==a["sha256"],"raw evidence byte pin mismatch "+str(rel))
        if a["kind"]=="ordinary-core-trx":trx.append(b)
        kinds.add(a["kind"])
    require({"native-uia","native-screenshot","native-qa-trace","synthetic-controller-requests","ordinary-core-trx"}<=kinds,"missing raw evidence kinds")
    require(len(trx)==1 and hashlib.sha256(trx[0]).hexdigest()==c["rawTrxSha256"],"ordinary Core raw TRX pin mismatch")
    expected_bytes=(ROOT/"expected-combined-728-display-names.txt").read_bytes()
    require(hashlib.sha256(expected_bytes).hexdigest()=="e0b74bbe5313358308a372dd48332f59033a5857d425449706779555c8c41cd7","expected baseline identity pin mismatch")
    r=ET.fromstring(trx[0]);ns={"t":r.tag.split("}")[0][1:]}
    results=r.findall(".//t:UnitTestResult",ns);defs=r.findall(".//t:UnitTest",ns)
    require(len(results)==len(defs)==len({z.attrib["testId"] for z in results})==728 and all(z.attrib["outcome"]=="Passed" for z in results),"ordinary Core requires actual 728 distinct PASS with no skips")
    require(sorted(z.attrib["testName"] for z in results)==expected_bytes.decode().splitlines(),"ordinary Core name identity changed")
    # These checks prove byte consistency of supplied records, not that their underlying UI observation is truthful.
    return verify_controls(c["controls"])
def invented_control_only():
    # In-process synthetic comparator self-check, never write fake native evidence.
    a=[]
    for scenario in ("apps-zero","apps-positive-zero","apps-25-75"):
        ex=E["fixtures"][scenario]
        for loc in ("en","zh"):
            gs=[]
            for exp in ex["groups"]:
                g=copy.deepcopy(exp)
                g["visibleLabel"]=exp["name"] if exp["name"] is not None else ("Unidentified apps" if loc=="en" else "未识别应用")
                g["counterText"]=(f'Down {exp["download"]} B, up {exp["upload"]} B · Connections: {exp["connections"]}' if loc=="en" else f'下载 {exp["download"]} B，上传 {exp["upload"]} B，{exp["connections"]} 个连接')
                s=exp["sharePercent"];g["bars"]=[] if s is None else [{"value":int(s),"name":f"{s}% of observed proxy traffic" if loc=="en" else f"占本次可见代理流量 {s}%"}]
                gs.append(g)
            a.append({"scenario":scenario,"locale":loc,"observedDownload":ex["download"],"observedUpload":ex["upload"],"direct":ex["direct"],"unclassified":ex["unclassified"],"groups":gs})
    l={}
    for k,ids,v,sel in [("baselineTen","ten",100,None),("candidateTen","ten",10,Q["selected"]),("candidateRevealAll","all",100,Q["selected"]),("candidateQuarter","quarter",100,Q["selected"]),("candidateHideAll","none",100,None),("candidateTenAgain","ten",100,None),("candidateTcp","tcp",100,None),("candidateTenTcp","tenTcp",100,None)]:
        l[k]={"visibleIds":Q[ids],"cumulativeFactoryViews":v,"cumulativeElements":v*4,"selectedId":sel}
    l.update(GETsDuringLocalFilters=0,DELETEsDuringLocalFilters=[],freshRefreshOldViewReferences=0,lateTabExcursionRestoredId=None,validExplicitCloseIds=[Q["selected"]])
    f={}
    for typ,loc in (("InvalidOperationException","en"),("COMException","zh")):
        f[typ]=dict(selectedBeforeFault=Q["selected"],insertedBeforeFault=Q["insertBeforeFault"],faultAtId=Q["fault"],actualVisibleCountAtFault=11,oldSelectionAtFault=Q["selected"],afterCurrentNull=True,afterCacheCount=0,afterOrderedCount=0,afterVisibleCount=0,afterSelectedId=None,afterCloseEnabled=False,DELETEIds=[],afterLocalFilterCloseEnabled=False,locale=loc,statusText="Connections unavailable. Check the session and installed service version." if loc=="en" else "无法读取连接。请确认仍已连接，并使用与客户端配套的服务。",refreshVisibleIds=Q["all"],refreshSelectedId=None,refreshNewViews=100,refreshOldViewReferences=0,refreshCurrentPresent=True)
    return dict(apps=a,lazy=l,faults=f)
def selfcheck():
    c=invented_control_only();verify_controls(c)
    controls=[
      ("false 0% all-zero",lambda d:d["apps"][0]["groups"][0]["bars"].append({"value":0,"name":"0% of observed proxy traffic"})),
      ("legitimate 0% removed",lambda d:next(g for a in d["apps"] if a["scenario"]=="apps-positive-zero" for g in a["groups"] if g["name"]=="zero.exe").update(bars=[])),
      ("extra filtered allocation",lambda d:d["lazy"]["candidateTen"].update(cumulativeFactoryViews=11)),
      ("filter issued read",lambda d:d["lazy"].update(GETsDuringLocalFilters=1)),
      ("selection resurrected",lambda d:d["lazy"].update(lateTabExcursionRestoredId=Q["selected"])),
      ("fault before insertion",lambda d:d["faults"]["InvalidOperationException"].update(actualVisibleCountAtFault=10)),
      ("stale close action",lambda d:d["faults"]["COMException"].update(afterCloseEnabled=True)),
      ("unexpected DELETE",lambda d:d["faults"]["InvalidOperationException"].update(DELETEIds=[Q["selected"]])),
      ("reused stale views",lambda d:d["faults"]["COMException"].update(refreshOldViewReferences=1)),
      ("missing locale",lambda d:d["apps"].pop()),
    ]
    for name,mut in controls:
        x=copy.deepcopy(c);mut(x)
        try:verify_controls(x)
        except Reject:continue
        raise RuntimeError("Comparator accepted negative: "+name)
    print("PASS: one invented positive comparator control, 10 invented negative controls properly rejected. No native evidence generated or accepted.")
if __name__=="__main__":
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--self-check",action="store_true");p.add_argument("--receipt",type=Path);p.add_argument("--raw-root",type=Path)
    a=p.parse_args()
    if a.self_check and not a.receipt and not a.raw_root:selfcheck()
    elif a.receipt and a.raw_root and not a.self_check:
        try: print("STRUCTURAL RECEIPT MATCH, independent native review still required: "+verify_raw(json.loads(a.receipt.read_text()),a.raw_root))
        except (Reject,KeyError,ValueError,OSError,TypeError,ET.ParseError) as e:sys.exit("REJECT: "+str(e))
    else:p.error("choose --self-check OR real --receipt and --raw-root")
