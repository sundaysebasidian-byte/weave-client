#!/usr/bin/env python3
"""Retain exact fresh ordinary host-qualification XML from one actual or failed task; never approve."""
import argparse,hashlib,json,os,pathlib,re,stat,time
import read_profiles as R

def need(ok,why):
    if not ok:raise ValueError(why)
def regular(path,max_bytes):
    fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
    try:
        a=os.fstat(fd);need(stat.S_ISREG(a.st_mode) and 0<a.st_size<=max_bytes,"EXACT_BOUNDED_FILE")
        with os.fdopen(fd,"rb",closefd=False) as f:data=f.read(max_bytes+1)
        z=os.fstat(fd);need(len(data)==a.st_size==z.st_size and (a.st_ino,a.st_dev,a.st_mtime_ns)==(z.st_ino,z.st_dev,z.st_mtime_ns),"RAW_CHANGED")
        return data,a
    finally:os.close(fd)
def expected(manifest):return {"TEST-"+x["class"]+".xml" for x in manifest["profiles"]+manifest["parityClasses"]}
def write(p,d):
    with p.open("x") as f:json.dump(d,f,indent=2,sort_keys=True);f.write("\n")
def prepare(root,out,manifest,identity):
    need(not out.exists() and not out.is_symlink(),"DEST_EXISTS")
    out.mkdir(mode=0o700)
    reports=root/"app/build/test-results/testDebugUnitTest"
    need(not reports.is_symlink() and not list(reports.glob("TEST-*.xml")),"STALE_XML_PREFLIGHT")
    write(out/"pending.json",{"binding":identity,"startedAfterNs":time.time_ns(),"expected":sorted(expected(manifest))})
def capture(root,out,manifest,identity,exitcode):
    pending_raw,_=regular(out/"pending.json",1_000_000)
    def unique(items):
        data={}
        for k,v in items:need(k not in data,"DUPLICATE_PENDING_KEY");data[k]=v
        return data
    pending=json.loads(pending_raw.decode("utf-8"),object_pairs_hook=unique)
    need(set(pending)=={"binding","startedAfterNs","expected"} and pending["binding"]==identity and pending["expected"]==sorted(expected(manifest)) and type(pending["startedAfterNs"]) is int and pending["startedAfterNs"]>0,"PREP_BINDING")
    log,_=regular(out/"task.log",32*1024*1024);lines=log.decode("utf-8","strict").splitlines()
    tasks=[l for l in lines if re.fullmatch(r"> Task :app:testDebugUnitTest(?: FAILED)?",l)]
    started=len(tasks)==1
    terminals=[l for l in lines if l.startswith(("BUILD SUCCESSFUL in ","BUILD FAILED in "))]
    success=started and tasks[0]=="> Task :app:testDebugUnitTest" and len(terminals)==1 and terminals[0].startswith("BUILD SUCCESSFUL in ") and exitcode==0
    raw=out/"raw";raw.mkdir(mode=0o700);files={};missing=[];extras=[];extra_files={}
    if started:
        reports=root/"app/build/test-results/testDebugUnitTest";need(not reports.is_symlink(),"REPORTS_SYMLINK")
        observed={p.name for p in reports.glob("TEST-*.xml")}
        extras=sorted(observed-expected(manifest))
        if extras:
            keep=out/"unexpected";keep.mkdir(mode=0o700);total=0
            for name in extras[:16]:
                if not re.fullmatch(r"TEST-[A-Za-z0-9_.$-]{1,180}\.xml",name):continue
                try:
                    data,st=regular(reports/name,524288)
                    need(st.st_mtime_ns>=pending["startedAfterNs"] and total+len(data)<=4194304,"UNEXPECTED_LIMIT_OR_STALE")
                    (keep/name).write_bytes(data);total+=len(data);extra_files[name]={**R.pin(data),"mtimeNs":st.st_mtime_ns}
                except (OSError,ValueError):pass
        for name in sorted(expected(manifest)):
            try:
                data,s=regular(reports/name,2_000_000);need(s.st_mtime_ns>=pending["startedAfterNs"],"STALE_XML")
                (raw/name).write_bytes(data);files[name]={**R.pin(data),"mtimeNs":s.st_mtime_ns}
            except (OSError,ValueError):pass
    missing=sorted(expected(manifest)-set(files))
    receipt={"schema":"b198-profile-host-capture-v1","binding":identity,"actualTaskStarted":started,"gradleExitCode":exitcode,
      "logPin":R.pin(log),"pendingPin":R.pin(pending_raw),"files":files,"missing":missing,"unexpected":extras,"unexpectedFiles":extra_files,
      "actualTaskSuccess":success,"complete":success and not missing and not extras,"actualNative":False,"releaseReady":False}
    write(out/"capture.json",receipt)
    return receipt
def main():
    p=argparse.ArgumentParser();p.add_argument("mode",choices=["prepare","capture"]);p.add_argument("--root",type=pathlib.Path,required=True);p.add_argument("--out",type=pathlib.Path,required=True);p.add_argument("--manifest",type=pathlib.Path,required=True);p.add_argument("--source-sha",required=True);p.add_argument("--source-parent",required=True);p.add_argument("--control-sha",required=True);p.add_argument("--control-tree",required=True);p.add_argument("--run",required=True);p.add_argument("--exit",type=int)
    a=p.parse_args();m=R.load(a.manifest)
    need(all(re.fullmatch("[0-9a-f]{40}",x) for x in (a.source_sha,a.source_parent,a.control_sha,a.control_tree)) and re.fullmatch("[1-9][0-9]{0,19}",a.run),"EXACT_IDENTITY")
    identity={"source":a.source_sha,"sourceParent":a.source_parent,"sourceTree":m["profileTree"],"control":a.control_sha,"controlTree":a.control_tree,"run":a.run,"attempt":1,"profileManifestSHA256":R.PROFILE_MANIFEST_SHA256}
    if a.mode=="prepare":prepare(a.root,a.out,m,identity)
    else:
        need(a.exit is not None,"EXIT_REQUIRED");r=capture(a.root,a.out,m,identity,a.exit)
        print("actual host task began",r["actualTaskStarted"],"captured",len(r["files"]),"complete",r["complete"])
        if not r["complete"]:raise SystemExit(2)
if __name__=="__main__":main()
