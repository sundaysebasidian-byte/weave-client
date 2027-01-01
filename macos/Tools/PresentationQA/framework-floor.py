"""One isolated native A/B/B/A dashboard-process floor. Never a product pass."""
import hashlib,json,os,select,statistics,subprocess,sys,time
from pathlib import Path
assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
assert os.environ.get("GITHUB_REPOSITORY_ID")=="1335945585"
assert os.environ.get("GITHUB_REF")=="refs/heads/qa/macos-044-next-architecture-0101"
assert subprocess.check_output(["uname","-m"],text=True).strip()=="arm64"
base=Path(os.environ["RUNNER_TEMP"]).resolve()
out=base/"framework-floor-proof";out.mkdir(exist_ok=False)
src=Path(__file__).with_name("framework-floor.swift")
usage=out/"usage"
subprocess.run(["clang","-Wall","-Werror","-O2","macos/Tools/PresentationQA/usage.c","-o",str(usage)],check=True,timeout=20)
native=out/"appkit-only";linked=out/"linked-presentation"
subprocess.run(["swiftc","-O","-parse-as-library",str(src),"-o",str(native),"-framework","AppKit"],check=True,timeout=90)
subprocess.run(["swiftc","-O","-parse-as-library","-D","LINKED_PRESENTATION",str(src),"-o",str(linked),
                "-framework","AppKit","-framework","SwiftUI","-framework","Vision","-framework","CoreImage","-framework","Charts"],check=True,timeout=90)
def sha(p):return hashlib.sha256(p.read_bytes()).hexdigest()
loads={}
for name,p in [("appkit",native),("linked",linked)]:
    text=subprocess.check_output(["otool","-L",str(p)],text=True,timeout=8)
    if name=="linked":
        for framework in ("SwiftUI","Vision","CoreImage","Charts"):assert framework+".framework/" in text
    else:assert "SwiftUI.framework/" not in text and "Vision.framework/" not in text
    loads[name]={"sha256":sha(p),"size":p.stat().st_size,"loadCommands":text.splitlines()[1:]}
(out/"inputs.json").write_text(json.dumps({"sourceSHA256":sha(src),"sameNativeRusage":True,"binary":loads},indent=2)+"\n")
def getrow(proc,timeout=12):
    if not select.select([proc.stdout],[],[],timeout)[0]:raise TimeoutError("native row missing")
    line=proc.stdout.readline()
    if not line:raise RuntimeError("process exited without native row")
    row=json.loads(line);assert row["pid"]==proc.pid
    return row
def check_sample(row):
    assert row["appVisibleWindowCount"]==0 and row["ownedLargeCGWindows"]==0 and row["mainObjectRetained"] is False
def one(mode,order):
    proc=subprocess.Popen([native if mode=="appkit-cold" else linked,mode],stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True,bufsize=1)
    try:
        ready=getrow(proc)
        warm=None
        if mode=="linked-warm":
            warm=ready
            assert warm["stage"]=="warm-visible" and warm["mainObjectRetained"] is True and warm["appVisibleWindowCount"]>=1
            ready=getrow(proc)
        assert ready["stage"]=="sample-ready" and ready["mode"]==mode;check_sample(ready)
        samples=[]
        for i in range(12):
            started=time.monotonic()
            vals=list(map(int,subprocess.check_output([str(usage),str(proc.pid)],text=True,timeout=3).split()))
            assert len(vals)==7 and vals[0]==proc.pid and min(vals[1:3])>0
            samples.append({"t":started,"procRusage":vals[1:]})
            time.sleep(max(0,1-(time.monotonic()-started)))
        retired=getrow(proc,timeout=15);assert retired["stage"]=="retired-sample";check_sample(retired)
        assert proc.wait(timeout=8)==0
        row={"mode":mode,"order":order,"warm":warm,"ready":ready,"retired":retired,"samples":samples,
             "footprintMedianMB":statistics.median(v["procRusage"][0] for v in samples)/1e6,
             "rssMedianMB":statistics.median(v["procRusage"][1] for v in samples)/1e6}
        with (out/"actual.jsonl").open("a") as f:f.write(json.dumps(row)+"\n")
        return row
    except BaseException:
        # Only our unprivileged, network-free fixture child. No product PID.
        if proc.poll() is None:proc.terminate()
        try:proc.wait(timeout=8)
        except subprocess.TimeoutExpired:pass
        raise
rows=[]
for order,modes in enumerate([("appkit-cold","linked-cold","linked-warm"),("linked-warm","linked-cold","appkit-cold")],1):
    for mode in modes:rows.append(one(mode,order))
result={mode:{key:statistics.mean(r[key] for r in rows if r["mode"]==mode) for key in ("footprintMedianMB","rssMedianMB")} for mode in set(r["mode"] for r in rows)}
(out/"summary.json").write_text(json.dumps({"scope":"actual framework-only process floor, not product app or GPU memory/quality", "pairedMeans":result},indent=2)+"\n")
print(json.dumps(result))
