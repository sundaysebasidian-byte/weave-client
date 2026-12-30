"""Strict offline verifier for exact PR273 synthetic native QA raw evidence.
Source prep only; no generated fixture can be confused with actual runner output.
All reads/writes explicit UTF-8, no raw profile/ciphertext is an evidence member.
"""
from __future__ import annotations
import argparse, hashlib, json, math, pathlib, struct, xml.etree.ElementTree as ET
from collections import Counter
from verify_share_lifecycle import verify as verify_share_lifecycle
import sys
from verify_extended_native import EXACT_SPECS,load_roster,check_extended,check_actual_timing

MAX_JSON=2*1024*1024
MAX_PNG=16*1024*1024
MIB=1024*1024
MAX_I64=(1<<63)-1
PARENT="c66119674a05027ca93d8a3aaf1a6ad178fb78d3"
TREE="45732bd998a8a268123e9420f65116e9046c5569"
WORKFLOW="1a12dbfdd5ad9c120336d77c0e76878e3bfee8ea"
RECOVERY_BUILD_BLOB="75867631b86bf00432bc645a4ef1130a763dd965"
LICENSE_SHA="3972dc9744f6499f0f9b2dbf76696f2ae7ad8af9b23dde66d6af86c9dfb36986"
LICENSE_BLOB="f288702d2fa16d3cdf0035b15a9fcbc552cd88e7"
LICENSE_URL="https://raw.githubusercontent.com/MetaCubeX/mihomo/v1.19.30/LICENSE"
LICENSE_BYTES=35149
PUSH_REF="refs/heads/windows/qa-055-native1-1230-c661196-context-menu-fit"
PUSH_REPO="sundaysebasidian-byte/weave-client"
TRAFFIC={
 "traffic-saturation-zh-compact":("zh","compact","saturation","Dark"),
 "traffic-full-en-wide":("en","wide","full","Light"),
 "traffic-full-zh-compact":("zh","compact","full","Light"),
 "traffic-localization-en-compact":("en","compact","localization","Dark"),
 "traffic-localization-zh-wide":("zh","wide","localization","Dark"),
}
TRAFFIC.update({
 "traffic-rate-freshness-en-wide":("en","wide","rate-freshness","Light"),
 "traffic-rate-freshness-zh-compact":("zh","compact","rate-freshness","Dark"),
 "traffic-rate-freshness-en-compact":("en","compact","rate-freshness","Dark"),
 "traffic-rate-freshness-zh-wide":("zh","wide","rate-freshness","Light"),
})
TYPED={
 "typed-selected-all":("selected-all","en",2),
 "typed-review-persistence":("review-persistence","zh",3),
 "typed-stale":("stale","en",1),
 "typed-cancel":("cancel","zh",2),
 "typed-observer":("observer","en",1),
 "typed-reopen-selected-all":("reopen","en",0),
 "typed-reopen-cancel":("reopen","zh",0),
 "typed-reopen-observer":("reopen","en",0),
 "typed-share-lifecycle-en-wide":("share-lifecycle","en",0),
 "typed-share-lifecycle-zh-compact":("share-lifecycle","zh",0),
}
STAGES=[
 ("01-unknown",None,"—",""),("01b-rate-only-unknown",None,"—",""),("02-zero",0,"0","KB"),
 ("03-measured",3*MIB,"3.0","MB"),("04-visible-resume",4*MIB,"4.0","MB"),
 ("05a-missing-after-known",None,"—",""),("05-invalid-frame",None,"—",""),
 ("06a-rising-sum-regression",None,"—",""),("06-regression-latches",None,"—",""),
 ("07-generation-resume",9*MIB,"9.0","MB"),("08-saturation",MAX_I64,"8.00","EB"),
]
LOC_STAGES=STAGES[:3]+[("02b-localization-known",3*MIB,"3.0","MB")]
SATURATION_STAGES=STAGES[-1:]
RATE_STAGES=[
 ("rate-positive",4*MIB,"4.0","MB"),("rate-failed",None,"—",""),("rate-zero",6*MIB,"6.0","MB"),
 ("rate-only",None,"—",""),("rate-hidden-failure",None,"—",""),("rate-minimized-resume",8*MIB,"8.0","MB"),("rate-resumed-fresh",8*MIB,"8.0","MB"),
 ("rate-stale-endpoint",None,"—",""),("rate-new-endpoint",0,"0","KB"),
]
RATE_FRAMES=[(7*MIB,5*MIB,(MIB,MIB)),(9*MIB,7*MIB,(2*MIB,2*MIB)),(-1,-1,(5*MIB,5*MIB)),
 (0,0,(3*MIB,3*MIB)),(9*MIB,7*MIB,None),(-1,0,None),(9*MIB,7*MIB,(4*MIB,4*MIB)),
 (-1,-1,None),(6*MIB,4*MIB,(4*MIB,4*MIB)),(11*MIB,13*MIB,None),(5*MIB,4*MIB,(0,0))]
RATE_CAPTURE_INDEXES=[2,3,4,5,6,8,9,10,11]
RATE_EXPECTED={
 "rate-positive":(9*MIB,7*MIB,2), "rate-failed":(None,None,2), "rate-zero":(0,0,3), "rate-only":(9*MIB,7*MIB,4),
 "rate-hidden-failure":(None,None,4), "rate-minimized-resume":(None,None,5), "rate-resumed-fresh":(6*MIB,4*MIB,6), "rate-before-minimize":(9*MIB,7*MIB,5),
 "rate-stale-endpoint":(None,None,0), "rate-new-endpoint":(5*MIB,4*MIB,1),
}
def stages_for(mode):
 return {"full":STAGES,"localization":LOC_STAGES,"saturation":SATURATION_STAGES,"rate-freshness":RATE_STAGES}[mode]

LABELS={
 "en":("Core total","Latest cumulative bytes reported by this connection’s core (includes direct traffic). Not whole-PC usage. — means no reliable cumulative total."),
 "zh":("内核累计","当前连接内核最近报告的累计流量（含直连）；不代表整台电脑用量。无法确认累计数据时显示“—”。"),
}
def must(x,msg):
 if not x: raise ValueError(msg)
def int_is(x): return type(x) is int
def flag(x): return type(x) is bool
def yes(x): return x is True
def no(x): return x is False
def obj_no_dupes(items):
 d={}
 for k,v in items:
  must(k not in d,"duplicate JSON key: "+k);d[k]=v
 return d
def parse(raw):
 return json.loads(raw.decode("utf-8"),object_pairs_hook=obj_no_dupes,parse_constant=lambda s: (_ for _ in ()).throw(ValueError("non-finite JSON "+s)))
def safe_file(root,name,max_size=MAX_JSON):
 q=root/name
 must(not q.is_symlink() and q.is_file(),"missing/unsafe "+str(q))
 # root is the artifact directory; every path below it must be regular.
 must(q.resolve().is_relative_to(root.resolve()),"file escapes raw root")
 must(all(not p.is_symlink() for p in [q,*q.parents] if p==root or root in p.parents),"reparse-equivalent path")
 size=q.stat().st_size;must(0<size<=max_size,"empty/oversized "+str(q));b=q.read_bytes();must(len(b)==size,"raw file changed while bounded reading "+str(q));return b
def read(root,n,max_size=MAX_JSON):return parse(safe_file(root,n,max_size))
def digest(b):return hashlib.sha256(b).hexdigest()
def png(root,n,sha,w,h):
 b=safe_file(root,n,MAX_PNG);must(digest(b)==sha,"PNG SHA mismatch "+n)
 must(b[:8]==b"\x89PNG\r\n\x1a\n" and b[12:16]==b"IHDR" and struct.unpack(">II",b[16:24])==(w,h),"PNG dimensions "+n)
def eq(x,y,msg):must(type(x)==type(y) and x==y,msg)
def trace(root,n):
 lines=safe_file(root,n).splitlines();a=[parse(x) for x in lines if x.strip()]
 must(a and all(int_is(x.get("tick")) for x in a) and all(a[i]["tick"]<=a[i+1]["tick"] for i in range(len(a)-1)),"actual monotonic trace ticks")
 return a
def jobproof(app,driver):
 for k in ("started","startAttempted","drained","cleanupCompleted","normalClose","bodyCompleted"):must(yes(app[k]),"actual app "+k)
 for k in ("cleanupKillRequested","cleanupKillFailed","unsafeContinuation"):must(no(app[k]),"unsafe app "+k)
 must(int_is(app["actualExitCode"]) and app["actualExitCode"]==0 and app["primaryFailure"] is None and app["finalizationErrors"]==[],"app final red")
 for k in ("started","driverDrained","stdoutComplete","stderrComplete"):must(yes(driver[k]),"driver "+k)
 for k in ("timedOut","treeKillRequested"):must(no(driver[k]),"driver "+k)
 must(int_is(driver["actualExitCode"]) and driver["actualExitCode"]==0,"driver nonzero/noninteger")
 j=app["job"]; a=app["ownedProcessId"];d=driver["ownedProcessId"]
 must(int_is(a) and int_is(d) and a>0 and d>0 and a!=d and int_is(j["driverPid"]) and j["driverPid"]==d,"owned distinct PID")
 for k in ("attempted","handleCreated","driverAssigned","driverMemberVerified","initialVerified","appMember","launchVerified","drainVerified","handleClosed"):must(yes(j[k]),"owned job "+k)
 must(no(j["prelaunchUnavailable"]) and no(j["prelaunchCleanupVerified"]) and j["prelaunchReason"] is None and j["prelaunchFailureCode"] is None and
  no(j["prelaunchHadHandle"]) and no(j["prelaunchMemberKnownFalse"]) and no(j["prelaunchHandleClosed"]) and
  j["launchMethod"]=="direct-associated" and j["error"]=="none","no fallback/uncertain job")
 for name,pids,total in (("initial",[d],1),("launch",[a,d],2),("final",[d],None)):
  s=j[name];must(int_is(s["limitFlags"]) and s["limitFlags"]==0 and int_is(s["activeProcesses"]) and s["activeProcesses"]==len(pids) and
    type(s["processIds"]) is list and all(int_is(pid) for pid in s["processIds"]) and sorted(s["processIds"])==sorted(pids),"exact "+name+" integer job member set")
  must(int_is(s["totalProcesses"]) and (s["totalProcesses"]==total if total is not None else s["totalProcesses"]>=2),"actual "+name+" process count")
 return a
def finite_coord(v):
 return (type(v) is int or (type(v) is float and math.isfinite(v))) and -10_000_000<=v<=10_000_000
def peer_geometry(peer):
 x,y,w,h=(peer[k] for k in ("left","top","width","height"))
 must(all(finite_coord(v) for v in (x,y,w,h)) and w>0 and h>0,"actual finite numeric nonempty peer bounds")
 return x,y,w,h
def check_peer(peer,expected,pid,window):
 must(peer and int_is(peer["pid"]) and peer["pid"]==pid and peer["name"]==expected and no(peer["offscreen"]) and peer["runtimeId"],"actual visible owned peer")
 x,y,w,h=peer_geometry(peer)
 # Driver separately checks desktop-absolute left/top against HWND.
 must(w<=window[0] and h<=window[1],"peer exceeds owned window")
def totals(frame):
 t=frame.get("Totals")
 if t is None:return None
 a,b=t["Download"],t["Upload"]
 must(int_is(a) and int_is(b),"counter pair numeric")
 return a,b
class Evidence:
 def __init__(self):self.endpoint=None;self.prev=None;self.latched=False;self.shown=None
 def apply(self,e,pair,valid):
  if e!=self.endpoint:self.endpoint=e;self.prev=None;self.latched=False;self.shown=None
  if not valid or pair is None or min(pair)<0 or self.latched:
   self.shown=None;return None
  if self.prev is not None and (pair[0]<self.prev[0] or pair[1]<self.prev[1]):
   self.latched=True;self.shown=None;return None
  self.prev=pair;self.shown=min(MAX_I64,sum(pair));return self.shown
def traffic_trace(a,receipt,mode,captures=None):
 # Exact closed fixture deliveries, independent of reported self-count.
 zero=(0,0,(0,0));unknown=(9*MIB,7*MIB,None);known=(1,1,(MIB,2*MIB))
 short=[unknown,zero,known]
 full=[unknown,zero,zero,zero,zero,known,(1,1,(2*MIB,2*MIB)),unknown,(-1,-1,(3*MIB,3*MIB)),
       (1,1,(3*MIB,3*MIB)),(1,1,(MIB,8*MIB)),(1,1,(10*MIB,10*MIB)),(1,1,(5*MIB,5*MIB)),
       (1,1,(0,0)),(1,1,(2*MIB,2*MIB)),(1,1,(4*MIB,5*MIB)),(1,1,(MAX_I64,1))]
 wanted=RATE_FRAMES if mode=="rate-freshness" else full if mode=="full" else ([full[-1]] if mode=="saturation" else short)
 starts={};returned={};cancelled={};holds={};dispatch={};running=set();ended=set();all_gens=set()
 model=Evidence();regression=[];last_ticks=-1;skip_init=skip_close=0
 for idx,event in enumerate(a):
  kind=event["kind"];v=event["value"]
  if kind=="sampler-started":
   g=v["generation"];must(int_is(g) and g not in all_gens and (not all_gens or g>max(all_gens)),"duplicate/non-increasing actual sampler");all_gens.add(g);running.add(g)
  elif kind=="sampler-ended":
   g=v["generation"];must(g in running,"unknown sampler drain");running.remove(g);ended.add(g)
  elif kind=="read-start":
   r=v["id"];must(int_is(r) and r not in starts and v["generation"] in running,"duplicate/unknown actual read");starts[r]=(idx,v)
  elif kind in ("read-returned","read-cancelled"):
   r=v["id"];must(r in starts and r not in returned and r not in cancelled,"unknown/duplicate read completion")
   for k in ("generation","endpoint"):must(v[k]==starts[r][1][k],"changed actual read identity")
   if kind=="read-cancelled":must(yes(v["callerTokenCancelled"]),"actual supplied token not canceled");cancelled[r]=(idx,v)
   else:returned[r]=(idx,v)
  elif kind in ("updated-held-after-real-event","updated-dispatched"):
   r=v["requestId"];must(r in returned and returned[r][0]<idx,"Updated without actual returned frame")
   rv=returned[r][1]
   for k in ("generation","endpoint","Down","Up","Totals"):must(v[k]==rv[k],"actual callback frame/identity drift")
   if kind=="updated-held-after-real-event":
    must(r not in holds and r not in dispatch and yes(v["currentEndpoint"]) and v["currentGeneration"]==v["generation"],"held callback not actual current")
    holds[r]=(idx,v);continue
   must(r not in dispatch,"duplicate actual dispatch")
   must(flag(v["passed"]) and flag(v["preSessionMatches"]) and flag(v["preModelMatches"]),"actual guard flags not booleans")
   expected=v["preGeneration"]==v["generation"] and yes(v["preSessionMatches"]) and yes(v["preModelMatches"])
   must(v["passed"]==expected,"actual guard disagrees with captured pre-ApplySample ref/generation")
   dispatch[r]=(idx,v)
   if expected:
    result=model.apply(v["endpoint"],totals(v),v["Down"]>=0 and v["Up"]>=0)
    must(v["shownTotal"]==result,"actual cumulative evidence disagrees with independent pair/latch model")
    if totals(v) in ((MIB,8*MIB),(10*MIB,10*MIB)):regression.append((totals(v),result))
   else:
    must(r in holds,"rejected callback not actually held")
    if v["preGeneration"]==v["generation"]:must(no(v["preSessionMatches"]) and no(v["preModelMatches"]) and v["shownTotal"] is None,"endpoint stale guard")
    else:must(yes(v["preSessionMatches"]) and yes(v["preModelMatches"]) and v["shownTotal"]==(8*MIB if mode=="rate-freshness" else 0),"generation stale guard")
  elif kind=="forbidden-real-call":raise ValueError("actual forbidden traffic call")
  elif kind=="initial-system-proxy-recover-skipped":skip_init+=1
  elif kind=="disconnect-system-proxy-recover-skipped":skip_close+=1
  elif kind=="ambient-network-check-suppressed":pass
  else:raise ValueError("unknown traffic trace event "+kind)
 must(skip_init==skip_close==1,"actual synthetic proxy recovery suppression")
 must(not running and ended==all_gens and set(starts)==set(returned)|set(cancelled),"actual worker/read drain")
 must(set(returned)==set(dispatch) and set(holds)<=set(dispatch) and not (set(cancelled)&set(dispatch)),"returned/cancelled/held callback mismatch")
 delivered=sorted(returned,key=lambda r:returned[r][0])
 eq([(returned[r][1]["Down"],returned[r][1]["Up"],totals(returned[r][1])) for r in delivered],wanted,"actual exact closed fixture returned frames")
 must(all(starts[r][0]<returned[r][0] for r in delivered),"actual frame completion precedes start")
 must(all(starts[r][0]<cancelled[r][0] for r in cancelled),"actual canceled completion precedes start")
 held_expected=([delivered[12],delivered[14]] if mode=="full" else [delivered[7],delivered[9]] if mode=="rate-freshness" else [])
 eq([r for r in delivered if r in holds],held_expected,"exact actual held callback frames")
 eq([r for r in delivered if no(dispatch[r][1]["passed"])],held_expected,"exact rejected callback frames")
 eps=[returned[r][1]["endpoint"] for r in delivered]
 if mode=="full":
  must(len(set(eps))==3 and len(set(eps[:13]))==1 and len(set(eps[13:16]))==1 and eps[16] not in eps[:16] and eps[13] not in eps[:13],"exact three actual endpoint reference groups")
  # App receipt asserts 9.5s interval, page/no-poll guards and real minimize.
  # Raw trace lacks Stopwatch frequency; do not independently convert ticks.
 elif mode=="rate-freshness":
  must(len(set(eps[:10]))==1 and eps[10]!=eps[0],"exact old/new endpoint references")
  must(dispatch[delivered[7]][1]["preGeneration"]!=dispatch[delivered[7]][1]["generation"] and
   dispatch[delivered[9]][1]["preGeneration"]==dispatch[delivered[9]][1]["generation"],"actual obsolete generation then same-generation obsolete endpoint")
 else:must(len(set(eps))==1,"exact localization endpoint")
 if captures is not None:
  indexes=RATE_CAPTURE_INDEXES if mode=="rate-freshness" else [0,1,2,6,7,8,9,11,12,16,17] if mode=="full" else ([1] if mode=="saturation" else [0,1,2,3])
  must(len(captures)==len(indexes),"actual capture request coverage")
  prev=-1
  for cap,n in zip(captures,indexes):
   requested=cap["requested"];gen=cap["generation"]
   final_req=cap["viewportFinalRequested"];final_gen=cap["viewportFinalGeneration"]
   must(int_is(requested) and int_is(gen) and prev<=requested<=len(starts) and gen in all_gens,"actual captured request/generation state")
   must(int_is(final_req) and int_is(final_gen) and final_gen==gen and requested<=final_req<=min(requested+1,len(starts)),"actual final viewport request count bounded by finite trace and same generation")
   if final_req>requested:must(final_req in starts and starts[final_req][1]["generation"]==gen,"actual next pending request traced in held stage generation")
   if n:
    r=delivered[n-1];d=dispatch[r][1]
    stale=mode=="rate-freshness" and n in (8,10)
    stage_gen=starts[delivered[10]][1]["generation"] if stale and n==10 else d["postGeneration"]
    must(d["passed"] is (not stale) and requested>=r and gen==stage_gen and cap["total"]==d["shownTotal"],"actual capture matches exact delivered frame and accepted/stale guard")
    if stale and n==10:must(stage_gen>d["postGeneration"],"new endpoint sampler actually restarted after rejected previous callback")
    if "observedDownload" in cap:
     wanted_pair=(4*MIB,4*MIB) if stale and n==8 else totals(d) if d["shownTotal"] is not None else (None,None)
     eq((cap["observedDownload"],cap["observedUpload"]),wanted_pair,"actual capture exact observed pair identity")
    if mode=="rate-freshness":
     state=cap["rateObservedState"]
     eq(state["lastDispatched"],r,"actual current rate stage dispatched request identity")
     eq(state["endpoint"],eps[10] if n>=10 else eps[0],"actual stage endpoint reference")
     eq(state["generation"],gen,"actual stage callback generation")
    if n<len(delivered):must(final_req<=delivered[n],"capture cannot follow a later delivered fixture request")
   else:must(final_req<=delivered[0] and gen==starts[delivered[0]][1]["generation"],"initial unknown capture")
   prev=final_req
 must(set(starts)==set(range(1,len(starts)+1)),"noncontiguous actual request IDs")
 accepted=sum(yes(v[1]["passed"]) for v in dispatch.values()); rejected=len(dispatch)-accepted
 for k,x in {"requested":len(starts),"dispatched":len(dispatch),"accepted":accepted,"rejected":rejected}.items():eq(receipt[k],x,"actual final "+k)
 must(receipt["forbiddenRealCalls"]==receipt["traceFailures"]==0 and yes(receipt["samplersDrained"]) and yes(receipt["disconnectCleared"]),"actual final traffic drain")
 if mode=="full":
  must(accepted==15 and rejected==2 and len(holds)==2 and regression==[((MIB,8*MIB),None),((10*MIB,10*MIB),None)],"two actual stale controls and both regression observations")
  stale_gen=[v for _,v in dispatch.values() if no(v["passed"]) and v["preGeneration"]!=v["generation"]]
  must(len(stale_gen)==1 and any(c[1]["generation"]==stale_gen[0]["generation"] for c in cancelled.values()),"actual pending read cancelled in held old generation")
  must(receipt["intervalMs"]>=9500 and yes(receipt["staleEndpointRejected"]) and yes(receipt["staleGenerationRejected"]),"actual adaptive/race controls")
 elif mode=="rate-freshness":
  must(accepted==9 and rejected==2 and len(holds)==2 and yes(receipt["staleEndpointRejected"]) and yes(receipt["staleGenerationRejected"]),"exact rate callback guards")
  old=dispatch[delivered[7]][1]
  must(any(c[1]["generation"]==old["generation"] for c in cancelled.values()),"actual old generation pending read cancellation")
 else:must(accepted==(1 if mode=="saturation" else 3) and rejected==0 and not holds,"short locale/saturation exact accepted count/no stale controls")
 return {"requests":len(starts),"accepted":accepted,"rejected":rejected,"canceledReads":len(cancelled)}
def full_frame(shot,pid,width,height,initial=None):
 f=shot["frame"];keys=("owner","dpi","left","top","right","bottom","monitorLeft","monitorTop","monitorRight","monitorBottom","workLeft","workTop","workRight","workBottom")
 must(all(int_is(f[k]) for k in keys) and int_is(shot["ownedHwnd"]) and shot["ownedHwnd"]>0 and f["owner"]==pid and 48<=f["dpi"]<=768,"exact owned physical frame integers")
 must(int_is(width) and int_is(height) and width==f["right"]-f["left"] and height==f["bottom"]-f["top"] and 300<width<=4000 and 300<height<=3000,"complete physical frame dimensions")
 must(f["monitorLeft"]<=f["left"]<f["right"]<=f["monitorRight"] and f["monitorTop"]<=f["top"]<f["bottom"]<=f["monitorBottom"],"full DWM frame not contained by monitor")
 must(f["monitorLeft"]<=f["workLeft"]<f["workRight"]<=f["monitorRight"] and f["monitorTop"]<=f["workTop"]<f["workBottom"]<=f["monitorBottom"],"actual monitor/work rectangle")
 must(f["workLeft"]<=f["left"]<f["right"]<=f["workRight"] and f["workTop"]<=f["top"]<f["bottom"]<=f["workBottom"],"actual full frame not contained by work area")
 if initial is not None:must(shot["ownedHwnd"]==initial["ownedHwnd"],"unexpected actual owned window identity change")
 return f
def viewport(root,pid):
 v=read(root,"viewport-initial.json");f=v["frame"]
 must(int_is(v["stableReads"]) and v["stableReads"]>=3,"actual initial viewport stable")
 full_frame(v,pid,f["right"]-f["left"],f["bottom"]-f["top"])
 return v
def absolute_peer(peer,frame):
 x,y,w,h=peer_geometry(peer)
 must(x>=frame["left"] and y>=frame["top"] and x+w<=frame["right"] and y+h<=frame["bottom"],"actual visible semantic peer outside complete physical frame")
def app_render_geometry(raw,total):
 w,h=raw["groupWidth"],raw["groupHeight"];must(finite_coord(w) and finite_coord(h) and w>0 and h>0 and yes(raw["geometryStable"]),"actual finite numeric stable group")
 rects=[raw["valueRect"]]+([raw["unitRect"]] if total is not None else [])
 for r in rects:
  must(all(finite_coord(r[k]) for k in ("x","y","width","height")) and r["width"]>0 and r["height"]>0 and r["x"]>=-1 and r["y"]>=-1 and r["x"]+r["width"]<=w+1 and r["y"]+r["height"]<=h+1,"actual finite transformed rendered peer outside group")
 if total is not None:must(rects[0]["x"]+rects[0]["width"]<=rects[1]["x"]+1,"actual transformed number overlaps reserved unit")
 a,b=raw["observedDownload"],raw["observedUpload"]
 if total is None:must(a is b is raw["exactBytesTooltip"] is None,"unmeasured pair and tooltip")
 else:
  must(int_is(a) and int_is(b) and 0<=a<=MAX_I64 and 0<=b<=MAX_I64 and min(a+b,MAX_I64)==total,"actual observed pair matches saturated display total")
  want=("≥" if MAX_I64 in (a,b) else "")+f"{a+b:,} B"
  eq(raw["exactBytesTooltip"],want,"actual tooltip exact available pair sum or lower bound")
def label_group_stage_binding(raw,app):
 l=app["labelLayout"];g=l["group"];b=l["basis"];tol=.01
 must(type(b) is dict and set(b)=={"origin","unitX","unitY"} and all(type(p) is dict and set(p)=={"x","y"} for p in b.values()),"actual group basis schema")
 must(all(finite_coord(n) for n in (l["groupActualWidth"],l["groupActualHeight"],raw["groupWidth"],raw["groupHeight"],g["x"],g["y"],g["width"],g["height"],*(n for p in b.values() for n in p.values()))),
      "finite actual label group transform and independent raw size")
 o,x,y=b["origin"],b["unitX"],b["unitY"]
 must(l["groupActualWidth"]>0 and l["groupActualHeight"]>0 and abs(l["groupActualWidth"]-raw["groupWidth"])<=tol and abs(l["groupActualHeight"]-raw["groupHeight"])<=tol and
      abs(g["width"]-l["groupActualWidth"])<=tol and abs(g["height"]-l["groupActualHeight"])<=tol and
      abs(g["x"]-o["x"])<=tol and abs(g["y"]-o["y"])<=tol and abs(x["x"]-o["x"]-1)<=tol and abs(x["y"]-o["y"])<=tol and
      abs(y["x"]-o["x"])<=tol and abs(y["y"]-o["y"]-1)<=tol,"actual group local size matches original capture and translation-only rooted basis")
 pairs=[("TrafficQaValue",l["valueLocal"],raw["valueRect"])]
 if raw["total"] is not None:pairs.append(("TrafficQaUnit",l["unitLocal"],raw["unitRect"]))
 for id,local,localraw in pairs:
  rows=[t["rect"] for t in app["targets"] if t["id"]==id]
  must(len(rows)==1,"exact rooted value or unit from actual group");root=rows[0]
  for r in (root,local,localraw):
   must(type(r) is dict and set(r)=={"x","y","width","height"} and all(finite_coord(n) for n in r.values()) and r["width"]>0 and r["height"]>0,"finite actual raw local and rooted semantic geometry")
  must(all(abs(local[k]-localraw[k])<=tol for k in local),"actual same local value/unit geometry across held stage")
  must(abs(root["x"]-(o["x"]+local["x"]))<=tol and abs(root["y"]-(o["y"]+local["y"]))<=tol and abs(root["width"]-local["width"])<=tol and abs(root["height"]-local["height"])<=tol,
       "actual rooted semantic maps independently measured local rect through group translation")
def app_viewport_anchor(app,client,frame,required,pid,hwnd,stage,generation,requested,layout,theme,final):
 must(type(app) is dict and app["schema"]=="qa-actual-xaml-viewport-v1" and app["stage"]==stage and int_is(app["processId"]) and app["processId"]==pid and
  int_is(app["hwnd"]) and app["hwnd"]==hwnd and int_is(app["generation"]) and app["generation"]==generation and int_is(app["requested"]) and
  (requested<=app["requested"]<=requested+1 if final else app["requested"]==requested) and app["requestToken"]==f"viewport-measure:{stage}:{generation}:{requested}" and app["layout"]==layout and app["theme"]==theme,"actual app viewport stage/owner/generation")
 must(yes(app["reachedScroll"]) and int_is(app["presenterCount"]) and app["presenterCount"]==1 and app["presenterType"]=="Microsoft.UI.Xaml.Controls.ScrollContentPresenter" and
  isinstance(app["presenterName"],str) and type(app["chain"]) is list and 3<=len(app["chain"])<=24 and all(isinstance(n,str) and n for n in app["chain"]) and
  app["chain"][0]=="Microsoft.UI.Xaml.Controls.StackPanel" and app["chain"][-1]=="Microsoft.UI.Xaml.Controls.ScrollViewer" and app["chain"].count("Microsoft.UI.Xaml.Controls.ScrollContentPresenter")==1,"actual exact PageStack presenter ancestor chain")
 must(type(client) is dict and set(client)=={"left","top","right","bottom"} and all(int_is(v) for v in client.values()) and
  0<client["right"]-client["left"]<=4000 and 0<client["bottom"]-client["top"]<=3000,"actual physical HWND client exclusive rectangle")
 pad=app["padding"];must(type(pad) is dict and set(pad)=={"left","top","right","bottom"} and all(finite_coord(n) and n>=0 for n in pad.values()),"actual measured ScrollViewer padding")
 for k in ("xamlWidth","xamlHeight","scale","presenterViewportWidth","presenterViewportHeight","scrollViewportWidth","scrollViewportHeight","zoom","horizontalOffset","verticalOffset","scrollableHeight"):
  must(finite_coord(app[k]),"actual finite measured XAML viewport "+k)
 sc=app["scale"];must(sc>0 and abs(sc-frame["dpi"]/96)<=.005 and app["xamlWidth"]>0 and app["xamlHeight"]>0 and
  abs(app["xamlWidth"]*sc-(client["right"]-client["left"]))<=2 and abs(app["xamlHeight"]*sc-(client["bottom"]-client["top"]))<=2 and
  app["zoom"]==1 and app["horizontalOffset"]==0 and 0<=app["verticalOffset"]<=app["scrollableHeight"]+1 and app["scrollableHeight"]>=0,"actual XAML scale/size matches physical client, no zoom")
 def rect(r):
  must(type(r) is dict and set(r)=={"x","y","width","height"} and all(finite_coord(v) for v in r.values()) and r["width"]>0 and r["height"]>0,"actual XAML rectangle")
  return r
 rr,sr,pr=map(rect,(app["rootRect"],app["scrollRect"],app["presenterRect"]))
 must(rr["x"]>=-1 and rr["y"]>=-1 and rr["x"]+rr["width"]<=app["xamlWidth"]+1 and rr["y"]+rr["height"]<=app["xamlHeight"]+1 and
  min(app["presenterViewportWidth"],app["presenterViewportHeight"],app["scrollViewportWidth"],app["scrollViewportHeight"])>0,"actual positive root/presenter viewport")
 def physical(r):
  return {"left":client["left"]+r["x"]*sc,"top":client["top"]+r["y"]*sc,"right":client["left"]+(r["x"]+r["width"])*sc,"bottom":client["top"]+(r["y"]+r["height"])*sc}
 root=physical(rr)
 padded=physical({"x":sr["x"]+pad["left"],"y":sr["y"]+pad["top"],"width":sr["width"]-pad["left"]-pad["right"],"height":sr["height"]-pad["top"]-pad["bottom"]})
 presenter=physical({"x":pr["x"],"y":pr["y"],"width":min(pr["width"],app["presenterViewportWidth"],app["scrollViewportWidth"]),"height":min(pr["height"],app["presenterViewportHeight"],app["scrollViewportHeight"])})
 clip={k:(max if k in ("left","top") else min)(v[k] for v in (frame,client,root,padded,presenter)) for k in ("left","top","right","bottom")}
 must(clip["left"]<clip["right"] and clip["top"]<clip["bottom"],"actual measured presenter intersection empty")
 targets=app["targets"]
 allids=["TrafficQaLabel","TrafficQaValue","TrafficQaUnit","TrafficQaDownValue","TrafficQaDownUnit","TrafficQaUpValue","TrafficQaUpUnit"]
 must(type(targets) is list and [r["id"] for r in targets]==allids,"exact actual app viewport semantic target roster")
 target={r["id"]:r["rect"] for r in targets}
 for peer in required:
  r=physical(rect(target[peer["id"]]))
  x,y,w,h=peer_geometry(peer)
  def matches(box):
   return all(abs(box[k]-n)<=2 for k,n in (("left",x),("top",y),("right",x+w),("bottom",y+h)))
  match=matches(r)
  if peer["id"]=="TrafficQaLabel":
   label=app["labelLayout"]
   must(type(label) is dict and set(label)=={"parentVerified","firstChildVerified","parentType","alignment","group","slot","groupActualWidth","groupActualHeight","basis","valueLocal","unitLocal"} and
        yes(label["parentVerified"]) and yes(label["firstChildVerified"]) and label["parentType"]=="Microsoft.UI.Xaml.Controls.StackPanel" and label["alignment"]=="Stretch",
        "actual named stretched first-child label parent")
   slot,group=physical(rect(label["slot"])),physical(rect(label["group"]))
   must(abs(slot["left"]-group["left"])<=2 and abs(slot["right"]-group["right"])<=2 and abs(slot["top"]-group["top"])<=2 and slot["bottom"]<=group["bottom"]+2 and
        abs(r["left"]-slot["left"])<=2 and abs(r["top"]-slot["top"])<=2 and abs(r["bottom"]-slot["bottom"])<=2 and r["right"]<=slot["right"]+2,
        "actual rendered label lies in exact first measured allocated row of its group")
   slotmatch=matches(slot);match=match or slotmatch
   if final and slotmatch:must(slot["left"]>=clip["left"] and slot["top"]>=clip["top"] and slot["right"]<=clip["right"] and slot["bottom"]<=clip["bottom"],"final actual allocated label slot is clipped")
  must(match,"actual XAML semantic target maps to owned UIA physical peer (label rendered or measured slot only)")
  if final:must(r["left"]>=clip["left"] and r["top"]>=clip["top"] and r["right"]<=clip["right"] and r["bottom"]<=clip["bottom"],"final actual rendered app target is clipped")
 return {"clip":clip,"client":client,"scale":sc,"scrollableHeightPx":app["scrollableHeight"]*sc,"root":root,"padded":padded,"presenter":presenter}
def static_app_viewport(app):
 # Only these actual offsets/target transforms/next pending read count may change.
 return {k:v for k,v in app.items() if k not in ("verticalOffset","targets","labelLayout","requested")}
def label_layout_movement(before,after,dy_px,scale):
 a,b=before["labelLayout"],after["labelLayout"]
 for k in ("parentVerified","firstChildVerified","parentType","alignment"):eq(a[k],b[k],"actual label type/parent identity stable")
 pairs=[(a[k],b[k]) for k in ("group","slot")]
 pairs.append((next(t["rect"] for t in before["targets"] if t["id"]=="TrafficQaLabel"),next(t["rect"] for t in after["targets"] if t["id"]=="TrafficQaLabel")))
 for a,b in pairs:
  must(all(abs((b[k]-a[k])*scale)<=2 for k in ("x","width","height")) and abs((b["y"]-a["y"])*scale-dy_px)<=2,
       "actual rendered/slot/group label geometry follows measured actual scroll offset")
def app_offset_bound(app,snapshot):
 if yes(snapshot["verticallyScrollable"]):
  must(app["scrollableHeight"]>0 and abs(app["verticalOffset"]/app["scrollableHeight"]*100-snapshot["verticalPercent"])<=2,"actual app offset corresponds to owned UIA percent")
 else:must(app["verticalOffset"]==0,"non-scrollable actual app offset")
 edge=snapshot["coverage"]["boundaryRelief"]
 if edge in ("top","bottom"):
  must(yes(snapshot["patternAvailable"]) and yes(snapshot["verticallyScrollable"]) and finite_coord(snapshot["verticalPercent"]) and app["scrollableHeight"]>0 and
       ((edge=="top" and snapshot["verticalPercent"]==0 and abs(app["verticalOffset"])<=.01) or
        (edge=="bottom" and snapshot["verticalPercent"]==100 and abs(app["scrollableHeight"]-app["verticalOffset"])<=.01)),
       "actual app offset and UIA exact attainable scroll endpoint agree")
  clip,pane,client,scale=snapshot["appClip"],snapshot["pane"],snapshot["client"],app["scale"]
  safe=dict(left=max(clip["left"],pane["left"])+2,top=max(clip["top"],pane["top"])+2,
            right=min(clip["right"],pane["left"]+pane["width"])-2,bottom=min(clip["bottom"],pane["top"]+pane["height"])-2)
  targets={t["id"]:t["rect"] for t in app["targets"]}
  boxes=[targets[p["id"]] for p in snapshot["required"]]
  if "TrafficQaLabel" in [p["id"] for p in snapshot["required"]]:boxes.append(app["labelLayout"]["slot"])
  for r in boxes:
   must(all(finite_coord(r[k]) for k in ("x","y","width","height")) and r["width"]>0 and r["height"]>0 and
        client["left"]+r["x"]*scale>=safe["left"] and client["top"]+r["y"]*scale>=safe["top"] and
        client["left"]+(r["x"]+r["width"])*scale<=safe["right"] and client["top"]+(r["y"]+r["height"])*scale<=safe["bottom"],
        "actual endpoint rendered target/slot lacks full two pixel clip margin")
def actual_app_viewport_proof(raw,final_app,probe,u,required,pid,frame):
 first,last=u["scrollViewport"]["initial"],u["scrollViewport"]["settled"]
 eq(probe,{"frame":first["frame"],"pane":first["pane"],"client":first["client"],"appViewport":raw["viewport"],"required":first["required"]},"exact initial actual raw pane/client/app before all predicates")
 eq(u["appViewportFinal"],final_app,"actual final read-only app viewport receipt")
 label_group_stage_binding(raw,raw["viewport"]);label_group_stage_binding(raw,final_app)
 kwargs=(pid,u["ownedHwnd"],u["stage"],raw["generation"],raw["requested"],u["layout"],u["theme"])
 anchor=app_viewport_anchor(raw["viewport"],first["client"],frame,first["required"],*kwargs,False)
 final_anchor=app_viewport_anchor(final_app,last["client"],frame,required,*kwargs,True)
 eq(anchor,u["appViewportAnchor"],"independent initial actual app viewport intersection")
 eq(anchor,final_anchor,"actual measured final app viewport unchanged")
 eq(static_app_viewport(raw["viewport"]),static_app_viewport(final_app),"exact actual app presenter/client identity static")
 app_offset_bound(raw["viewport"],first);app_offset_bound(final_app,last)
 delta=(raw["viewport"]["verticalOffset"]-final_app["verticalOffset"])*anchor["scale"]
 label_layout_movement(raw["viewport"],final_app,delta,anchor["scale"])
 must(all(abs(b["top"]-a["top"]-delta)<=2 for a,b in zip(first["required"],last["required"])),"actual app offset matches all physical target displacement")
 return anchor
def scroll_viewport_snapshot(v,pid,frame,required_ids,anchor):
 must(type(v) is dict and set(v)=={"frame","pane","client","appClip","required","coverage","patternAvailable","verticallyScrollable","verticalPercent","verticalViewSize"},"exact actual viewport snapshot schema")
 eq(v["frame"],frame,"same screenshot physical frame")
 eq(v["client"],anchor["client"],"same actual owned physical client")
 eq(v["appClip"],anchor["clip"],"exact independently measured visible app clip")
 pane=v["pane"]
 must(pane["id"]=="TrafficQaScroll" and pane["pid"]==pid and int_is(pane["pid"]) and isinstance(pane["runtimeId"],str) and pane["runtimeId"] and isinstance(pane["type"],str) and pane["type"].startswith("ControlType.") and isinstance(pane["name"],str) and no(pane["offscreen"]),"actual owned ContentScroll anchor")
 # Raw UIA ContentScroll is an owned provider anchor, not a visible semantic target.
 required=v["required"]
 must(type(required) is list and [r["id"] for r in required]==required_ids and len({r["runtimeId"] for r in required})==len(required),"exact ordered distinct viewport target roster")
 for r in required:
  must(int_is(r["pid"]) and r["pid"]==pid and isinstance(r["runtimeId"],str) and r["runtimeId"] and isinstance(r["type"],str) and r["type"].startswith("ControlType.") and isinstance(r["name"],str) and flag(r["offscreen"]),"actual owned scroll semantic peer")
  peer_geometry(r)
 x,y,w,h=peer_geometry(pane)
 inset=math.ceil(32*frame["dpi"]/96)
 clip=anchor["clip"]
 must(all(finite_coord(v) for v in clip.values()) and frame["left"]<=clip["left"]<clip["right"]<=frame["right"] and frame["top"]<=clip["top"]<clip["bottom"]<=frame["bottom"],"actual app clip in physical frame")
 base={"left":max(clip["left"],x),"top":max(clip["top"],y),"right":min(clip["right"],x+w),"bottom":min(clip["bottom"],y+h)}
 safe={"left":base["left"],"top":base["top"]+inset,"right":base["right"],"bottom":base["bottom"]-inset}
 rs=[peer_geometry(r) for r in required]
 extent={"left":min(r[0] for r in rs),"top":min(r[1] for r in rs),"right":max(r[0]+r[2] for r in rs),"bottom":max(r[1]+r[3] for r in rs)}
 must(flag(v["patternAvailable"]) and flag(v["verticallyScrollable"]),"strict actual ScrollPattern flags")
 percent,size=v["verticalPercent"],v["verticalViewSize"]
 if yes(v["patternAvailable"]):
  must(finite_coord(percent) and finite_coord(size) and 0<=size<=100 and ((yes(v["verticallyScrollable"]) and 0<=percent<=100) or (no(v["verticallyScrollable"]) and percent==-1)),"actual vertical scroll percentage/size")
 else:must(no(v["verticallyScrollable"]) and percent is size is None,"no fabricated ScrollPattern")
 boundary="none"
 if yes(v["patternAvailable"]) and yes(v["verticallyScrollable"]) and extent["left"]>=base["left"]+2 and extent["right"]<=base["right"]-2 and extent["top"]>=base["top"]+2 and extent["bottom"]<=base["bottom"]-2:
  if percent==0 and extent["top"]<safe["top"] and extent["bottom"]<=safe["bottom"]:
   boundary="top";safe.update(top=base["top"]+2)
  elif percent==100 and extent["bottom"]>safe["bottom"] and extent["top"]>=safe["top"]:
   boundary="bottom";safe.update(bottom=base["bottom"]-2)
 must(safe["top"]<safe["bottom"] and safe["left"]<safe["right"] and extent["left"]>=safe["left"] and extent["right"]<=safe["right"] and extent["bottom"]-extent["top"]<=safe["bottom"]-safe["top"],"actual semantic envelope cannot fit ContentScroll")
 direction="Decrement" if extent["top"]<safe["top"] else "Increment" if extent["bottom"]>safe["bottom"] else "Wait" if any(r["offscreen"] for r in required) else "Fit"
 c=v["coverage"];must(type(c) is dict and set(c)=={"insetPx","boundaryRelief","safe","extent","direction"} and int_is(c["insetPx"]) and c["insetPx"]==inset,"actual conservative viewport inset")
 for k,obj in (("safe",safe),("extent",extent)):
  must(type(c[k]) is dict and set(c[k])==set(obj) and all(finite_coord(n) for n in c[k].values()),"finite exact viewport envelope proof")
  eq(c[k],obj,"independently recomputed actual viewport "+k)
 eq(c["direction"],direction,"actual direction from geometry (not IsOffscreen alone)")
 eq(c["boundaryRelief"],boundary,"actual nominal margin relief only at exact supported endpoint")
 return direction
def viewport_identity(a,b):
 eq(a["frame"],b["frame"],"same physical frame identity")
 keys=("id","pid","runtimeId","name","type","offscreen")
 eq(tuple(a["pane"][k] for k in keys),tuple(b["pane"][k] for k in keys),"same actual owned ContentScroll provider identity")
 eq(a["client"],b["client"],"same actual client")
 eq(a["appClip"],b["appClip"],"same independently measured app clip")
 for k in ("patternAvailable","verticallyScrollable","verticalViewSize"):eq(a[k],b[k],"same actual scroll capability "+k)
 keys=("id","pid","runtimeId","name","type","width","height")
 eq([tuple(p[k] for k in keys) for p in a["required"]],[tuple(p[k] for k in keys) for p in b["required"]],"same ordered actual semantic peer identity/size")
def viewport_no_move(a,b):
 viewport_identity(a,b)
 eq(a["pane"],b["pane"],"no unrecorded raw pane geometry transition")
 eq(a["verticalPercent"],b["verticalPercent"],"no unrecorded scroll movement")
 for key in ("insetPx","boundaryRelief","safe","extent"):eq(a["coverage"][key],b["coverage"][key],"no unrecorded viewport geometry change")
 eq([(p["left"],p["top"]) for p in a["required"]],[(p["left"],p["top"]) for p in b["required"]],"no unrecorded target geometry drift")
 # A visibility-only Wait→Fit transition is allowed; exact final all-visible geometry still required.
def viewport_actual_move(before,after,direction,scroll_span_px):
 viewport_identity(before,after)
 must(yes(before["patternAvailable"]) and yes(before["verticallyScrollable"]) and yes(after["patternAvailable"]) and yes(after["verticallyScrollable"]),"actual owned supported ScrollPattern move")
 must(direction in ("Increment","Decrement") and before["coverage"]["direction"]==direction,"actual geometry requests recorded direction")
 if direction=="Increment":must(after["verticalPercent"]>before["verticalPercent"],"actual scroll percentage increasing")
 else:must(after["verticalPercent"]<before["verticalPercent"],"actual scroll percentage decreasing")
 eq([p["left"] for p in before["required"]],[p["left"] for p in after["required"]],"actual vertical scroll no horizontal peer drift")
 dy=[b["top"]-a["top"] for a,b in zip(before["required"],after["required"])]
 must(all(v<0 if direction=="Increment" else v>0 for v in dy) and max(dy)-min(dy)<=1,"actual all target peers translate in same direction, allow one physical pixel rounding")
 must(finite_coord(scroll_span_px) and scroll_span_px>0,"actual finite anchored scroll span")
 expected=-(after["verticalPercent"]-before["verticalPercent"])/100.0*scroll_span_px
 tolerance=2+min(8,scroll_span_px*.01) # physical rounding + capped one percentage point
 must(all(abs(v-expected)<=tolerance for v in dy),"each actual peer displacement agrees with incremental UIA percent and measured scroll span")
def traffic_scroll_viewport(proof,required,pid,frame,anchor):
 must(type(proof) is dict and set(proof)=={"initial","moves","settled"} and type(proof["moves"]) is list and len(proof["moves"])<=8,"actual bounded owned scroll proof")
 ids=[r["id"] for r in required]
 first,settled=proof["initial"],proof["settled"]
 initial_direction=scroll_viewport_snapshot(first,pid,frame,ids,anchor)
 must(scroll_viewport_snapshot(settled,pid,frame,ids,anchor)=="Fit","actual screenshot peer envelope not fully within owned scroll viewport")
 eq(settled["required"],required,"actual screenshot peer equality")
 must(proof["moves"] or initial_direction in ("Fit","Wait"),"clipped initial viewport needs a recorded actual scroll")
 previous=first
 for move in proof["moves"]:
  must(type(move) is dict and set(move)=={"direction","before","after"},"exact actual scroll movement row")
  before,after=move["before"],move["after"];direction=move["direction"]
  must(direction in ("Increment","Decrement") and scroll_viewport_snapshot(before,pid,frame,ids,anchor)==direction,"actual correct-direction scroll needed")
  scroll_viewport_snapshot(after,pid,frame,ids,anchor)
  viewport_identity(first,before);viewport_identity(first,after)
  viewport_no_move(previous,before)
  viewport_actual_move(before,after,direction,anchor["scrollableHeightPx"])
  previous=after
 viewport_no_move(previous,settled)
 for r in required:absolute_peer(r,frame)
 return True
def geometry_same_shape(actual,expected):
 if type(expected) is dict:return type(actual) is dict and set(actual)==set(expected) and all(geometry_same_shape(actual[k],v) for k,v in expected.items())
 if type(expected) is list:return type(actual) is list and len(actual)==len(expected) and all(geometry_same_shape(a,b) for a,b in zip(actual,expected))
 if finite_coord(expected):return finite_coord(actual)
 return type(actual) is type(expected)
def geometry_exact(actual,expected):
 if type(actual) is not type(expected):return False
 if type(expected) is dict:return set(actual)==set(expected) and all(geometry_exact(actual[k],v) for k,v in expected.items())
 if type(expected) is list:return len(actual)==len(expected) and all(geometry_exact(a,b) for a,b in zip(actual,expected))
 return actual==expected
def root_geometry_stability(raw,final_req):
 rows=raw["geometryHistory"];v=raw["viewport"];req=raw["requested"]
 must(type(rows) is list and 4<=len(rows)<=16 and yes(raw["geometryStable"]),"actual bounded rooted geometry history")
 prev_time=-1;prev_req=req
 for i,row in enumerate(rows):
  must(type(row) is dict and set(row)=={"sample","elapsedMilliseconds","observedRequested","viewport"} and int_is(row["sample"]) and row["sample"]==i,"actual exact root geometry history schema")
  t,r,a=row["elapsedMilliseconds"],row["observedRequested"],row["viewport"]
  must(finite_coord(t) and prev_time<t<=2000 and t>=0 and int_is(r) and prev_req<=r<=min(req+1,final_req),"actual monotonic bounded same-stage time/request history")
  must(type(a) is dict and all(a[k]==v[k] for k in ("schema","stage","requestToken","processId","hwnd","generation","requested","layout","theme")) and
       all(int_is(a[k]) for k in ("processId","hwnd","generation","requested")),"actual same-token rooted viewport identity")
  must(geometry_same_shape(a,v) and [x["id"] for x in a["targets"]]==[x["id"] for x in v["targets"]],"actual entire rooted viewport geometry schema and exact target roster")
  for x in a["targets"]:
   must(type(x["rect"]) is dict and set(x["rect"])=={"x","y","width","height"} and all(finite_coord(n) for n in x["rect"].values()),"actual finite rooted stage sample")
  if i>=len(rows)-4:must(geometry_exact(a,v),"actual entire rooted geometry consecutive stable samples")
  prev_time=t;prev_req=r
 must(rows[-1]["elapsedMilliseconds"]-rows[-4]["elapsedMilliseconds"]>=150,"actual rooted geometry stable interval")
def pre_scroll_stability(rows,first,raw,pid,frame,ids,anchor):
 must(type(rows) is list and len(rows)==4,"actual four independently matched same-token pre-scroll measurements")
 prev_time=-1
 for i,row in enumerate(rows):
  must(type(row) is dict and set(row)=={"sample","elapsedMilliseconds","appToken","snapshot"} and int_is(row["sample"]) and row["sample"]==i and row["appToken"]==raw["viewport"]["requestToken"],"actual same-token pre-scroll row")
  t=row["elapsedMilliseconds"];snap=row["snapshot"]
  must(finite_coord(t) and prev_time<t<=2000 and t>=0,"actual monotonic bounded UIA measurement time")
  must(geometry_exact(snap,first),"actual unchanged pre-scroll owned UIA snapshot")
  scroll_viewport_snapshot(snap,pid,frame,ids,anchor)
  a=raw["viewport"]
  independently=app_viewport_anchor(a,snap["client"],snap["frame"],snap["required"],pid,a["hwnd"],a["stage"],raw["generation"],raw["requested"],raw["layout"],raw["theme"],False)
  eq(independently,anchor,"actual repeatedly matched app/UIA anchor")
  app_offset_bound(a,snap);prev_time=t
 must(rows[-1]["elapsedMilliseconds"]-rows[0]["elapsedMilliseconds"]>=150,"actual pre-scroll UIA stable interval")
RATE_IDS=("TrafficQaDownValue","TrafficQaDownUnit","TrafficQaUpValue","TrafficQaUpUnit")
def rate_format(x):
 if x is None:return "—",""
 return ((str(x//MIB)+".0","MB/s") if x else ("0.0","KB/s"))
def rate_history_for(name):
 initial=[(7*MIB,5*MIB),(9*MIB,7*MIB)]
 if name in ("rate-positive","rate-failed"):return initial
 if name=="rate-zero":return initial+[(0,0)]
 if name in ("rate-only","rate-hidden-failure"):return initial+[(0,0),(9*MIB,7*MIB)]
 if name in ("rate-minimized-resume","rate-before-minimize"):return initial+[(0,0),(9*MIB,7*MIB),(9*MIB,7*MIB)]
 if name=="rate-resumed-fresh":return initial+[(0,0),(9*MIB,7*MIB),(9*MIB,7*MIB),(6*MIB,4*MIB)]
 if name=="rate-stale-endpoint":return []
 if name=="rate-new-endpoint":return [(5*MIB,4*MIB)]
 raise ValueError("unknown exact rate stage")
def native_rate_opacity(actual,nominal):
 return nominal in (.3,.35) and finite_coord(actual) and actual in (nominal,struct.unpack("<f",struct.pack("<f",nominal))[0])

def rate_state(v,name,pid,hwnd,visible=True):
 down,up,count=RATE_EXPECTED[name]
 must(type(v) is dict and int_is(v["processId"]) and v["processId"]==pid and int_is(v["hwnd"]) and v["hwnd"]==hwnd,
      "actual owned rate state")
 must(all(int_is(v[k]) and v[k]>=0 for k in ("requested","generation","revision","count")) and int_is(v["endpoint"]) and v["endpoint"]>0 and
      int_is(v["lastDispatched"]) and 0<v["lastDispatched"]<=v["requested"],"actual rate state exact integer identities")
 eq(v["down"],down,"current observed down");eq(v["up"],up,"current observed up");eq(v["count"],count,"historical count")
 eq(v["total"],(8*MIB if name=="rate-before-minimize" else dict((a,b) for a,b,*_ in RATE_STAGES)[name]),"current cumulative independent from rates")
 hist=rate_history_for(name)
 eq(v["historyDown"],[a for a,b in hist],"actual exact retained down history")
 eq(v["historyUp"],[b for a,b in hist],"actual exact retained up history")
 c=v["chart"];must(yes(c["sameSeries"]),"actual chart series identity")
 eq(c["count"],count,"native chart count");eq(c["revision"],v["revision"],"native chart revision")
 must(flag(v["visible"]) and flag(v["minimized"]) and flag(c["active"]),"actual state flags")
 if not visible:return v
 must(yes(v["visible"]) and no(v["minimized"]) and v["page"]=="0","actual visible home chart")
 eq((v["downValue"],v["downUnit"]),rate_format(down),"actual displayed down rate")
 eq((v["upValue"],v["upUnit"]),rate_format(up),"actual displayed up rate")
 must(c["active"] is (down is not None and count>0),"actual native active flag")
 must(all(finite_coord(c[k]) and 0<=c[k]<=1 for k in ("downOpacity","headOpacity","cursorOpacity","tipOpacity")),"actual chart opacity numeric bounds")
 if down is None or count<2:
  must(no(c["areaPresent"]) and no(c["upPresent"]) and native_rate_opacity(c["downOpacity"],.3) and c["headOpacity"]==0 and
   c["cursorOpacity"]==0 and c["tipOpacity"]==0 and c["visibleTip"] is None,"failed/empty native chart retains no now cursor or curves")
 else:
  must(yes(c["areaPresent"]) and yes(c["upPresent"]) and c["headOpacity"]==1 and c["downOpacity"]==1,"fresh native curves")
 must(type(c["host"]) is dict and all(finite_coord(c["host"][k]) for k in ("x","y","width","height")) and
      c["host"]["width"]>0 and c["host"]["height"]>0,"actual chart host geometry")
 return v
def same_rate_history(a,b):
 for k in ("count","revision","historyDown","historyUp"):eq(a[k],b[k],"unmodified observed history "+k)
def validate_rate_stage_external(raw,u,name,pid,window):
 down,up,_=RATE_EXPECTED[name]
 want=dict(zip(RATE_IDS,(*rate_format(down),*rate_format(up))))
 for field,v in zip(("downloadValue","downloadUnit","uploadValue","uploadUnit"),want.values()):eq(raw[field],v,"actual app rate text")
 hist=rate_history_for(name)
 eq(raw["lastDown"],hist[-1][0] if hist else 0,"actual raw last historical down sample")
 eq(raw["lastUp"],hist[-1][1] if hist else 0,"actual raw last historical up sample")
 rawpeers=u["rateRawPeers"];must(type(rawpeers) is dict and set(rawpeers)==set(RATE_IDS),"exact four raw rate semantic identities")
 visible=[];all_runtime=set()
 for id,n in want.items():
  group=rawpeers[id];must(type(group) is list and len(group)<=1,"ambiguous actual rate semantic peer")
  if n:must(len(group)==1,"missing rate peer "+id)
  if group:
   q=group[0];must(q["id"]==id and int_is(q["pid"]) and q["pid"]==pid and isinstance(q["runtimeId"],str) and q["runtimeId"] and
     q["runtimeId"] not in all_runtime and q["type"]=="ControlType.Text","actual distinct owned rate Text peer")
   all_runtime.add(q["runtimeId"]);eq(q["name"],n,"actual raw rate value")
   if n:check_peer(q,n,pid,window);visible.append(q)
 eq(u["ratePeers"],visible,"strict exact rate peer order and nonempty physical anchors")
 session=[u["label"],u["value"]]+([u["unit"]] if raw["unit"] else [])
 must(not ({q["runtimeId"] for q in session}&all_runtime),"separate session and rate peers")
def verify_rate_delivery(root,p,rawhover,raw,u,name,pid,rect,final,anchor):
 j=read(root,'rate-hover-delivery.json');eq(p['delivery'],j,'exact actual independent driver hover journal')
 must(set(j)=={'schema','frequency','rect','interior','clientReads','initial','readyRequest','readyRequestTick','ready','readyReadTick','startMove','start','startReadTick','targetMove','finalRequestTick','finalReadTick','finished','phase','motionFailure'}and j['schema']=='actual-rate-hover-driver-v56' and j['motionFailure'] is None and j['finished']is True and j['phase']=='complete'and int_is(j['frequency'])and j['frequency']>0,'actual completed original real hover delivery')
 eq(j['rect'],rect,'same original measured chart rectangle')
 f=j['frequency'];h=u['ownedHwnd'];init=j['initial']
 must(set(init)=={'X','Y','Clean'}and int_is(init['X'])and int_is(init['Y'])and init['Clean'] is True,'actual clean physical cursor initial')
 interior=dict(left=math.floor(rect['left'])+1,top=math.floor(rect['top'])+1,right=math.ceil(rect['right'])-1,bottom=math.ceil(rect['bottom'])-1)
 eq(j['interior'],interior,'actual exact integer strict interior of independent client projection')
 eq(j['readyRequest'],f"hover-ready:{raw['viewport']['requestToken']}:{init['X']}:{init['Y']}:{interior['left']}:{interior['top']}:{interior['right']}:{interior['bottom']}",'actual fixed deterministic ready request text')
 ready=read(root,'app-rate-hover-ready-rate-positive.json');start=read(root,'app-rate-hover-start-rate-positive.json')
 eq(j['ready'],ready,'actual independent raw app chart point arm');eq(j['start'],start,'actual independent raw app start event')
 must(set(ready)=={'stage','requestToken','capturedRequested','frequency','armedTick','capacity','count','revision','initialOutside','Geometry','Start','Target'} and
      set(start)=={'stage','requestToken','capturedRequested','frequency','startReadyTick','first'},'exact actual hover stage receipt rosters')
 for r in (ready,start):
  eq(r['stage'],name,'same exact stage');eq(r['requestToken'],raw['viewport']['requestToken'],'same exact viewport token');eq(r['capturedRequested'],raw['requested'],'same sample counter');eq(r['frequency'],f,'same actual QPC frequency')
 must(all(int_is(ready[k])for k in ('armedTick','capacity','count','revision'))and ready['count']==final['count'] and ready['revision']==final['revision'] and ready['capacity']>=ready['count']>=2,'actual active held chart history')
 b=final['chart']['host'];g=ready['Geometry']
 must(type(g)is dict and set(g)=={'host','scale','corners','driverInterior','intersection'} and finite_coord(g['scale']) and g['scale']==anchor['scale'] and g['scale']>0,'actual live rooted chart geometry and held scale')
 eq(g['host'],b,'actual exact live rooted chart host vs held viewport')
 eq(g['driverInterior'],interior,'actual exact independent driver region echoed')
 c=g['corners'];must(type(c)is dict and set(c)==set(interior) and all(int_is(c[k])and finite_coord(c[k])for k in c) and c['left']<c['right']and c['top']<c['bottom']and
  abs(c['right']-c['left']-b['width']*g['scale'])<=2 and abs(c['bottom']-c['top']-b['height']*g['scale'])<=2,'actual independent app screen corner extent')
 initial_outside=init['X']<c['left'] or init['X']>c['right'] or init['Y']<c['top'] or init['Y']>c['bottom']
 must(ready['initialOutside'] is initial_outside,'actual independently recomputed initial cursor outside chart')
 common=dict(left=max(c['left']+1,interior['left']),top=max(c['top']+1,interior['top']),right=min(c['right']-1,interior['right']),bottom=min(c['bottom']-1,interior['bottom']))
 eq(g['intersection'],common,'actual exact intersection of independent physical regions')
 must(common['right']-common['left']>=4 and common['bottom']>common['top'],'actual sufficiently wide and nonempty chart intersection')
 x=common['right'];y=round((common['top']+common['bottom'])/2);sx=x-2 if(init['X'],init['Y'])==(x-4,y) else x-4
 must(common['left']<=sx<x<=common['right']and common['top']<=y<=common['bottom'],'actual exact selected points inside both regions')
 reads=j['clientReads'];must(type(reads)is list and len(reads)==4,'actual four native client checkpoints')
 for readRow,phase in zip(reads,('pre-request','pre-start','pre-target','post-target')):
  must(type(readRow)is dict and set(readRow)=={'phase','client','tick'}and readRow['phase']==phase and int_is(readRow['tick'])and type(readRow['client'])is dict and set(readRow['client'])=={'left','top','right','bottom'}and all(int_is(readRow['client'][k])for k in readRow['client']),'actual precise native client checkpoint')
  eq(readRow['client'],anchor['client'],'actual same independently held client throughout native input')
 for q,px in ((ready['Start'],sx),(ready['Target'],x)):
  must(set(q)=={'x','y','localX','localY','visualDepth','sampleIndex'}and all(int_is(q[k])for k in ('x','y','visualDepth','sampleIndex'))and(q['x'],q['y'])==(px,y)and
       all(finite_coord(q[k])for k in ('localX','localY'))and 0<q['localX']<b['width'] and 0<q['localY']<b['height'] and 0<=q['visualDepth']<=15 and 0<=q['sampleIndex']<ready['count'] and
       q['sampleIndex']==round(q['localX']/b['width']*(ready['capacity']-1))-(ready['capacity']-ready['count']),'actual original chart interior and exact production bin arithmetic')
 must(ready['Target']['sampleIndex']==ready['count']-1,'actual newest measured sample physical point')
 def move(m,bx,by,px,py):
  must(set(m)=={'BeforeX','BeforeY','X','Y','Hit','Root','Foreground','Begin','SendEnd','End','Owner','Clean','Desktop','InputCount','Flags','NormalizedX','NormalizedY'} and all(int_is(m[k])for k in m if k not in ('Clean','Desktop'))and m['Clean']is True and
       (m['BeforeX'],m['BeforeY'],m['X'],m['Y'])==(bx,by,px,py)and(bx,by)!=(px,py)and m['Hit']>0 and m['Root']==m['Foreground']==h and m['Owner']==pid and m['Begin']<=m['SendEnd']<=m['End'] and m['InputCount']==1 and m['Flags']==0xe001,'actual single native SendInput mouse motion (no buttons) with exact placement')
  d=m['Desktop'];must(type(d)is dict and set(d)=={'Left','Top','Width','Height'}and all(int_is(v)for v in d.values())and 2<=d['Width']<=65536 and 2<=d['Height']<=65536,'actual bounded physical virtual desktop')
  def normal(p,o,w):
   i=p-o;must(0<=i<w,'actual point inside physical virtual desktop');return ((i*65536+w-1)//w+((i+1)*65536+w-1)//w-1)//2
  must((m['NormalizedX'],m['NormalizedY'])==(normal(px,d['Left'],d['Width']),normal(py,d['Top'],d['Height'])) and d['Left']<=bx<d['Left']+d['Width'] and d['Top']<=by<d['Top']+d['Height'],'actual independently recomputed exact normalized real mouse input')
 a=j['startMove'];z=j['targetMove'];move(a,init['X'],init['Y'],sx,y);move(z,sx,y,x,y)
 eq(a['Desktop'],z['Desktop'],'actual same physical virtual desktop across both motions')
 d=rawhover['delivery'];must(set(d)=={'frequency','armedTick','startReadyTick','events','detached','overflow'}and d['frequency']==f and d['armedTick']==ready['armedTick'] and d['startReadyTick']==start['startReadyTick']and d['detached']is True and d['overflow']is False and type(d['events'])is list and 2<=len(d['events'])<=16,'actual real bounded routed chart pointer lease')
 eq(d['events'][0],start['first'],'actual exact first independently committed event')
 ticks=[j['readyRequestTick'],ready['armedTick'],j['readyReadTick'],a['Begin'],start['first']['tick'],start['startReadyTick'],j['startReadTick'],z['Begin'],z['End'],j['finalRequestTick'],j['finalReadTick']]
 must(all(int_is(q)for q in ticks)and ticks==sorted(ticks) and a['End']<=j['startReadTick'] and (j['finalReadTick']-j['readyRequestTick'])*1000<=3000*f,'actual original bounded arm/start acknowledgement/target chronology')
 must(reads[0]['tick']<=j['readyRequestTick'] and j['readyReadTick']<=reads[1]['tick']<=a['Begin'] and
  j['startReadTick']<=reads[2]['tick']<=z['Begin'] and z['End']<=reads[3]['tick']<=j['finalRequestTick'],'actual native client checkpoint chronology around both real motions')
 target=False;prev=ready['armedTick'];first=start['first']['pointerId']
 for ordinal,e in enumerate(d['events']):
  must(set(e)=={'kind','tick','pointerId','mouse','buttonDown','x','y','sampleIndex','sourceDepth','valid'}and all(int_is(e[k])for k in ('tick','pointerId','x','y','sampleIndex','sourceDepth'))and e['pointerId']==first>0 and e['mouse']is True and e['buttonDown']is False and e['valid']is True and 0<=e['sourceDepth']<=15 and prev<=e['tick']<=j['finalReadTick'],'actual chronological same routed mouse and exact chart source')
  if(e['x'],e['y'])==(x,y):
   must(e['kind']=='moved' and e['tick']>=z['Begin'] and e['sampleIndex']==ready['Target']['sampleIndex'],'actual final event delivered after real second move to newest sample');target=True
  else:must(not target and(e['kind']=='moved' or ordinal==0 and e['kind']=='entered')and(e['x'],e['y'])==(sx,y)and e['tick']>=a['Begin']and e['sampleIndex']==ready['Start']['sampleIndex'],'actual only prepared first point before final movement')
  prev=e['tick']
 must(target,'actual final chart event required')
 eq(p['pointer'],{'StartX':sx,'StartY':y,'X':x,'Y':y,'Hit':z['Hit'],'Root':h,'Owner':pid},'exact original physical point summary')
 return True
def verify_rate_hover(root,u,raw,name,pid,anchor,final):
 if name!="rate-positive":
  must(u["hoverProof"] is None,"unexpected extra pointer action");return
 rawhover=read(root,"app-rate-hover-rate-positive.json");p=u["hoverProof"];eq(p["actual"],rawhover,"exact actual external hover receipt")
 eq(rawhover["stage"],name,"hover stage");eq(rawhover["requestToken"],raw["viewport"]["requestToken"],"hover token")
 eq(rawhover["capturedRequested"],raw["requested"],"hover stage counter")
 v=rate_state(rawhover["state"],name,pid,u["ownedHwnd"]);same_rate_history(v,final)
 for k in ("generation","endpoint","lastDispatched","down","up","total"):eq(v[k],final[k],"same held native hover sample "+k)
 must(raw["requested"]<=v["requested"]<=raw["requested"]+1 and finite_coord(rawhover["elapsedMs"]) and 0<=rawhover["elapsedMs"]<=3000,
      "actual bounded pointer acknowledgement")
 c=v["chart"];eq(c["visibleTip"],"now   ↓ 9.0 MB/s   ↑ 7.0 MB/s","physical newest hover exact measured rate")
 must(native_rate_opacity(c["cursorOpacity"],.35) and c["tipOpacity"]==1,"actual native live cursor and tooltip")
 eq(c["host"],final["chart"]["host"],"same real chart geometry at hover")
 b=final["chart"]["host"];client,clip,scale=anchor["client"],anchor["clip"],anchor["scale"]
 rect={"left":client["left"]+b["x"]*scale,"top":client["top"]+b["y"]*scale,"right":client["left"]+(b["x"]+b["width"])*scale,"bottom":client["top"]+(b["y"]+b["height"])*scale}
 # PS converts to double. Numeric equality here is intentional, bool is forbidden.
 must(set(p["chartRect"])==set(rect) and all(finite_coord(p["chartRect"][k]) and p["chartRect"][k]==v for k,v in rect.items()),"actual physical chart derived from owned client")
 must(rect["left"]>=clip["left"]+2 and rect["top"]>=clip["top"]+2 and rect["right"]<=clip["right"]-2 and rect["bottom"]<=clip["bottom"]-2 and
      rect["right"]-rect["left"]>=280 and rect["bottom"]-rect["top"]>=50,"actual entire chart inside owned clip")
 must(set(p)=={"chartRect","pointer","actual","delivery"} and set(rawhover)=={"stage","requestToken","capturedRequested","state","elapsedMs","delivery"},"exact actual original hover and strengthened event proof")
 must(verify_rate_delivery(root,p,rawhover,raw,u,name,pid,rect,final,anchor),"actual independently replayed physical chart movement and routed events")
def check_rate_stage_raw(root,raw,u,name,pid,anchor,final_app):
 rows=[]
 for prefix,key in (("rate-state","rateState"),("rate-final","rateFinal")):
  e=read(root,"app-"+prefix+"-"+name+".json");eq(e,u[key],"exact independent app rate receipt")
  must(set(e)=={"stage","requestToken","capturedRequested","state"},"exact rate stage receipt schema")
  eq(e["stage"],name,"rate stage");eq(e["requestToken"],raw["viewport"]["requestToken"],"rate token");eq(e["capturedRequested"],raw["requested"],"rate capture request")
  v=rate_state(e["state"],name,pid,u["ownedHwnd"])
  must(v["generation"]==raw["generation"] and raw["requested"]<=v["requested"]<=raw["requested"]+1,"same bounded actual held frame")
  rows.append(v)
 a,b=rows;same_rate_history(a,b)
 for k in ("generation","endpoint","lastDispatched","down","up","total"):eq(a[k],b[k],"render did not alter actual observed sample "+k)
 must(a["requested"]<=b["requested"] and final_app["requested"]<=b["requested"]<=final_app["requested"]+1,"actual final state counter")
 verify_rate_hover(root,u,raw,name,pid,anchor,b)
 return b
def check_rate_phases(root,events,captures,pid,hwnd):
 stages=[c["rateObservedState"] for c in captures]
 must(len(stages)==9,"all nine actual native rate states including fresh resumed read")
 p=read(root,"app-rate-phases.json")
 for k,name,index in (("before","rate-positive",0),("failed","rate-failed",1),("zero","rate-zero",2),("beforeHidden","rate-only",3),
   ("visible","rate-hidden-failure",4),("resumed","rate-minimized-resume",5),("freshResumed","rate-resumed-fresh",6),("replaced","rate-stale-endpoint",7),("newEndpoint","rate-new-endpoint",8)):
  v=rate_state(p[k],name,pid,hwnd); same_rate_history(v,stages[index])
  for field in ("down","up","total","endpoint"):eq(v[field],stages[index][field],"actual phase↔stage "+k+" "+field)
  if k!="recovered":
   for field in ("generation","lastDispatched"):eq(v[field],stages[index][field],"actual same phase callback "+k+" "+field)
  must(v["requested"]<=stages[index]["requested"]+1,"actual bounded phase causal requests")
 hidden=rate_state(p["hidden"],"rate-hidden-failure",pid,hwnd,False)
 must(no(hidden["visible"]) and no(hidden["minimized"]) and hidden["page"]=="3" and hidden["chart"]["host"] is None,
      "actual hidden page not minimized")
 same_rate_history(p["beforeHidden"],hidden);same_rate_history(hidden,p["visible"])
 for k in ("downValue","downUnit","upValue","upUnit"):eq(hidden[k],p["beforeHidden"][k],"hidden UI kept previous painted values")
 for k in ("generation","endpoint","lastDispatched"):eq(hidden[k],p["visible"][k],"hidden observation painted on same endpoint before delivery")
 must(hidden["requested"]<=p["visible"]["requested"]<=hidden["requested"]+1,"actual no extra read on page resume")
 recovered=rate_state(p["recovered"],"rate-before-minimize",pid,hwnd)
 paused=rate_state(p["paused"],"rate-minimized-resume",pid,hwnd,False)
 must(yes(paused["minimized"]) and no(paused["visible"]) and paused["page"]=="0" and paused["chart"]["host"] is None,
      "actual minimized app not just another page")
 same_rate_history(recovered,paused);same_rate_history(paused,p["resumed"])
 must(p["freshResumed"]["count"]==p["resumed"]["count"]+1 and p["freshResumed"]["revision"]==p["resumed"]["revision"]+1 and p["freshResumed"]["total"]==p["resumed"]["total"] and p["freshResumed"]["endpoint"]==p["resumed"]["endpoint"] and p["freshResumed"]["generation"]==p["resumed"]["generation"],"actual newly observed resumed rate, not invented or stale")
 must(p["oldGen"]==p["recovered"]["generation"] and p["resumed"]["generation"]!=p["oldGen"] and p["oldEndpointGen"]==p["resumed"]["generation"] and p["replaced"]["generation"]>p["oldEndpointGen"] and
      p["replaced"]["endpoint"]!=p["resumed"]["endpoint"] and p["before"]["endpoint"]==p["resumed"]["endpoint"],"actual stale-generation and endpoint phase identities")
 must(yes(p["staleGenerationRejected"]) and yes(p["staleEndpointRejected"]),"actual phase rejected flags")
 ordered=[e["value"] for e in events if e["kind"]=="updated-dispatched"]
 must(len(ordered)==11 and ordered[6]["requestId"]==p["recovered"]["lastDispatched"] and ordered[7]["requestId"]==p["resumed"]["lastDispatched"] and ordered[8]["requestId"]==p["freshResumed"]["lastDispatched"] and
      ordered[9]["requestId"]==p["replaced"]["lastDispatched"],"actual phases tied to genuine dispatches")
 cancels=[e["value"] for e in events if e["kind"]=="read-cancelled"]
 must(int_is(p["readsAtPause"]) and int_is(p["cancelledRequest"]) and p["readsAtPause"]==p["cancelledRequest"] and
      len([v for v in cancels if v["id"]==p["cancelledRequest"] and v["generation"]==p["oldGen"] and yes(v["callerTokenCancelled"])])==1,
      "actual minimized pending read canceled and drained")
 must(p["before"]["chart"]["visibleTip"]=="now   ↓ 9.0 MB/s   ↑ 7.0 MB/s" and native_rate_opacity(p["before"]["chart"]["cursorOpacity"],.35) and p["before"]["chart"]["tipOpacity"]==1,
      "actual prior physical hover now state")
 same_rate_history(p["before"],p["failed"]);must(p["zero"]["revision"]==p["failed"]["revision"]+1,"measured zero actual revision")
 # Body dictionaries read directly after actual operations and raw stages, not a recreated assignment.
 must({q.name for q in root.glob("app-rate-state-*.json")}=={"app-rate-state-"+a[0]+".json" for a in RATE_STAGES} and
      {q.name for q in root.glob("app-rate-final-*.json")}=={"app-rate-final-"+a[0]+".json" for a in RATE_STAGES} and
      {q.name for q in root.glob("app-rate-hover-*.json")}=={"app-rate-hover-rate-positive.json","app-rate-hover-ready-rate-positive.json","app-rate-hover-start-rate-positive.json"} and (root/"rate-hover-delivery.json").is_file(),"exact new actual rate raw roster")

def check_traffic(root,case,pid,loc,layout,mode,theme):
 r=read(root,"app-case-complete.json");must(r["result"]=="PASS" and r["mode"]==mode and yes(r["synthetic"]),"app case completion")
 stages=stages_for(mode)
 initial=viewport(root,pid)
 eq(r["captures"],len(stages),"capture count")
 must(not (root/"app-case-failed.json").exists(),"traffic failure raw present")
 captures=[]
 for name,total,value,unit in stages:
  raw=read(root,"app-capture-"+name+".json");u=read(root,name+".uia.json")
  eq(u["app"],raw,"actual screenshot receipt checkpoint");captures.append(raw)
  for k,v in {"name":name,"lang":loc,"layout":layout,"theme":theme,"total":total,"value":value,"unit":unit,"label":LABELS[loc][0],"tooltip":LABELS[loc][1]}.items():eq(raw[k],v,"actual App field "+name+" "+k)
  must(all(finite_coord(raw[k]) for k in ("compactThresholdDip","clientWidthDip","clientHeightDip")) and raw["compactThresholdDip"]==720 and raw["clientWidthDip"]>0 and raw["clientHeightDip"]>0 and (raw["clientWidthDip"]<720)==(layout=="compact"),"actual layout DIP")
  for k,v in {"stage":name,"locale":loc,"layout":layout,"theme":theme,"mode":mode}.items():eq(u[k],v,"external UIA stage "+k)
  window=(u["windowWidth"],u["windowHeight"]);frame=full_frame(u,pid,*window,initial)
  must(int_is(u["stablePeerReads"]) and u["stablePeerReads"]>=2,"actual bounded UIA settle")
  app_render_geometry(raw,total)
  if name=="08-saturation":must(raw["observedDownload"]==MAX_I64 and raw["observedUpload"]==1,"actual saturation fixture pair")
  check_peer(u["label"],LABELS[loc][0],pid,window);check_peer(u["value"],value,pid,window)
  must(u["label"]["runtimeId"]!=u["value"]["runtimeId"],"distinct label/value")
  if unit:
   check_peer(u["unit"],unit,pid,window)
   must(len({u["unit"]["runtimeId"],u["value"]["runtimeId"],u["label"]["runtimeId"]})==3,"all distinct session peers")
   must(u["value"]["left"]+u["value"]["width"]<=u["unit"]["left"]+1,"actual visible number overlaps unit")
  else:must(u["unit"] is None or u["unit"]["name"]=="","unknown unit not blank")
  if name in ("01b-rate-only-unknown","05a-missing-after-known"):
   for k,v in {"lastDown":9*MIB,"lastUp":7*MIB,"downloadValue":"9.0","downloadUnit":"MB/s","uploadValue":"7.0","uploadUnit":"MB/s"}.items():eq(raw[k],v,"actual rates "+k)
   peers=u["ratePeers"];must(len(peers)==4 and len({p["runtimeId"] for p in peers})==4,"distinct actual rate peers")
   want={"TrafficQaDownValue":"9.0","TrafficQaDownUnit":"MB/s","TrafficQaUpValue":"7.0","TrafficQaUpUnit":"MB/s"}
   must(set(p["id"] for p in peers)==set(want),"actual rate peer identities")
   for p in peers:check_peer(p,want[p["id"]],pid,window)
  elif mode=="rate-freshness":
   validate_rate_stage_external(raw,u,name,pid,window)
  else:must(u["ratePeers"]==[],"unexpected extra rate peers")
  required=[u["label"],u["value"]]+([u["unit"]] if unit else [])+u["ratePeers"]
  for peer in required:absolute_peer(peer,frame)
  final_app=read(root,"app-viewport-final-"+name+".json");probe=read(root,"viewport-probe-"+name+".json")
  anchor=actual_app_viewport_proof(raw,final_app,probe,u,required,pid,frame)
  root_geometry_stability(raw,final_app["requested"])
  pre_scroll_stability(u["preScrollStability"],u["scrollViewport"]["initial"],raw,pid,frame,[p["id"] for p in required],anchor)
  captures[-1]=dict(raw,viewportFinalRequested=final_app["requested"],viewportFinalGeneration=final_app["generation"])
  if mode=="rate-freshness":
   captures[-1]["rateObservedState"]=check_rate_stage_raw(root,raw,u,name,pid,anchor,final_app)
  traffic_scroll_viewport(u["scrollViewport"],required,pid,frame,anchor)
  png(root,name+".png",u["screenshotSha256"],*window)
 actual={p.name for p in root.glob("app-capture-*.json")}
 must(actual=={"app-capture-"+s[0]+".json" for s in stages},"unexpected/missing actual captures")
 must({p.name for p in root.glob("app-viewport-final-*.json")}=={"app-viewport-final-"+s[0]+".json" for s in stages} and
      {p.name for p in root.glob("viewport-probe-*.json")}=={"viewport-probe-"+s[0]+".json" for s in stages},"exact actual viewport pre/final evidence roster")
 events=trace(root,"traffic-native-trace.jsonl")
 result=traffic_trace(events,r,mode,captures)
 if mode=="rate-freshness":check_rate_phases(root,events,captures,pid,initial["ownedHwnd"])
 return result

FILES=("subscriptions.bin","app-routes.bin","preferences.bin")
def records(proof,area,route_mode=None):
 must(route_mode is None or route_mode in ("route-editor","route-editor-reopen"),"exact explicit duplicate-route fixture context")
 if route_mode is not None and "mode" in proof:eq(proof["mode"],route_mode,"exact route record mode")
 a=proof[area]["records" if area=="durable" else "rows"]
 must(len(a)==3 and {r["Name"] for r in a}=={"QA Bad","QA Good","QA Local"},"exact synthetic record set")
 must(all(isinstance(r["Id"],str) and r["Id"] for r in a) and len({r["Id"] for r in a})==3,"exact distinct synthetic subscription IDs")
 by={r["Name"]:r for r in a};ids=[]
 for name in by:
  r=by[name];nodes=r["nodes"];names=[n["Name"] for n in nodes]
  if name=="QA Good":
   if route_mode is not None:
    # Exact fixture's two stable IDs, not arbitrary repeated display text.
    must(r["Id"]=="b52e0de7549e4a59" and [(n["Id"],n["Name"])for n in nodes]==[("62113f378087","Same QA node"),("0a5d3dc985e7","Same QA node")],"exact intentional duplicate-display route fixture identities")
   else:must(names in (["fixed-main","fixed-chain"],["fixed-main","fixed-chain","extra-node"]),"exact Good synthetic nodes")
  elif name=="QA Bad":eq(names,["bad-base"],"exact Bad synthetic nodes")
  else:eq(names,["local-base"],"exact Local synthetic nodes")
  must(all(isinstance(n["Id"],str) and n["Id"] for n in nodes),"exact nonblank synthetic node IDs")
  ids.extend(n["Id"] for n in nodes)
 must(len(ids)==len(set(ids)),"distinct fixture node IDs")
 return by
def identity(r):return (r["Id"],[(n["Id"],n["Name"]) for n in r["nodes"]])
def durable_identity(r):return (*identity(r),r["providerSha256"],r["payloadSha256"],r["updatedUtc"])
def typed_layout(v,loc,case):
 expected_layout="compact" if case in ("typed-review-persistence","typed-cancel","typed-reopen-cancel","typed-share-lifecycle-zh-compact") else "wide"
 must(v["locale"]==loc and v["layout"]==expected_layout and v["theme"]=="Dark" and all(finite_coord(v[k]) for k in ("compactThresholdDip","clientWidthDip","clientHeightDip")) and v["clientWidthDip"]>0 and v["clientHeightDip"]>0 and v["compactThresholdDip"]==720 and (v["clientWidthDip"]<720)==(expected_layout=="compact"),"actual typed native DIP locale/theme")
def pref_semantics(proof):
 p=proof["durable"]["preferences"];good=records(proof,"durable")["QA Good"]
 eq(proof["durable"]["routes"],[{"ProcessName":"fixture.exe","DisplayName":"Fixture","Kind":1,"SubscriptionId":good["Id"],"NodeId":good["nodes"][0]["Id"]}],"actual exact synthetic fixed process route")
 for k,v in {"subscriptionId":good["Id"],"nodeId":good["nodes"][0]["Id"],"chainSubscriptionId":good["Id"],"chainNodeId":good["nodes"][1]["Id"],
  "chain":True,"mode":0,"tun":False,"dns":0,"ipv6":False,"stun":False,"chinaDirect":True,"customDns":"","domainRules":""}.items():eq(p[k],v,"decoded synthetic preference "+k)
 return p
def hashmap(stage):
 h=stage["durable"]["hashes"];must(set(h)==set(FILES) and all(isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v) for v in h.values()),"actual DPAPI three hash fields");return h
def compare_typed_stage(before,after,vault_changed):
 a,b=hashmap(before),hashmap(after)
 must((a["subscriptions.bin"]!=b["subscriptions.bin"])==vault_changed and a["app-routes.bin"]==b["app-routes.bin"] and a["preferences.bin"]==b["preferences.bin"],"actual vault/routes/preferences durability")
 old,new=records(before,"durable"),records(after,"durable")
 for name in ("QA Bad","QA Local"):eq(durable_identity(old[name]),durable_identity(new[name]),"unrelated actual record changed")
 if vault_changed:
  x,y=old["QA Good"],new["QA Good"];must(x["Id"]==y["Id"] and len(x["nodes"])==2 and len(y["nodes"])==3 and set(identity(x)[1])<=set(identity(y)[1]) and y["providerSha256"]!=x["providerSha256"] and y["payloadSha256"]!=x["payloadSha256"] and any(n["Name"]=="extra-node" for n in y["nodes"]),"actual durable stable node identity and changed provider")
 else:eq(durable_identity(old["QA Good"]),durable_identity(new["QA Good"]),"unchanged actual Good record")
 eq(pref_semantics(before),pref_semantics(after),"unchanged decoded unrelated synthetic preferences")
def typed_expected(loc,mode):
 en=loc=="en"
 def summ(u,n,s,f):return f"Updated {u} · Unchanged {n} · Skipped {s} · Failed {f}" if en else f"已更新 {u} · 无变化 {n} · 跳过 {s} · 失败 {f}"
 def cancel(saved):return f"Subscription refresh was cancelled. {saved} saves were confirmed; refreshes without a result were not counted as failures." if en else f"订阅刷新已取消。已确认保存 {saved} 份；未获得结果的刷新未记为失败。"
 if mode=="selected-all":return [(summ(0,0,0,1),1,False),(summ(1,0,0,1),3,True)]
 if mode=="review-persistence":return [(summ(0,0,1,0),1,False),
 ("The subscription update review could not be completed. Saving has not started." if en else "订阅更新预览未能完成，尚未开始保存。",2,False),
 ("Could not confirm that the local subscription save completed. Reopen Weave and verify it before continuing; do not retry blindly." if en else "无法确认本地订阅保存阶段完成。请重新打开 Weave 核对后再继续，不要直接重试。",3,False)]
 if mode=="stale":return [("The subscription changed during review. Load it again." if en else "订阅在预览期间已变化，请重新读取",1,False)]
 if mode=="cancel":return [(cancel(0),1,False),(cancel(1),2,True)]
 if mode=="observer":return [("The subscription library did not fully refresh. The subscriptions were saved. Exit Weave and reopen it. Connecting and changes to subscriptions, routing, and connection preferences are paused until then. You can still disconnect an active session." if en else "订阅列表未完整刷新。已保存的数据仍在；请退出并重新打开 Weave。重新打开前不能连接或修改订阅、分流和连接偏好，已连接的会话仍可断开。",1,True)]
 return []
def typed_trace(a,mode,stages,root,pid,ready):
 events=Counter(x["kind"] for x in a)
 allowed={"forbidden-real-call","initial-system-proxy-recover-skipped","disconnect-system-proxy-recover-skipped","runtime-recovery-skipped",
          "closed-http-handler","fresh-synthetic-seed","ambient-network-check-suppressed","request-start","request-returned","request-caller-cancelled",
          "refresh-begin","actual-row-report-retired","review-phase","actual-review-decision","real-vault-replacement-acknowledged",
          "actual-row-report","injected-local-review-http-shaped","synthetic-vault-locked-before-real-replacement",
          "actual-reference-superseded-by-fresh-vault-reread","actual-refresh-outer-cancel","actual-publication-during-post-ack-cancel",
          "post-ack-token-cancelled","injected-postcommit-observer"}
 must(set(events)<=allowed and events["forbidden-real-call"]==0,"unknown/forbidden actual typed call")
 must(events["fresh-synthetic-seed"]==(0 if mode=="reopen" else 1),"actual fresh/reopen seed distinction")
 if mode!="reopen":
  eq(next(x["value"] for x in a if x["kind"]=="fresh-synthetic-seed"),{"profiles":3,"nodes":4,"routes":1,"preferences":True},"exact actual fixture seed")
 must(events["initial-system-proxy-recover-skipped"]==1 and events["disconnect-system-proxy-recover-skipped"]==1 and events["runtime-recovery-skipped"]==1 and events["closed-http-handler"]==1,"actual typed safe lifecycle")
 starts=[x for x in a if x["kind"]=="request-start"];ends=[x for x in a if x["kind"] in ("request-returned","request-caller-cancelled")]
 must([x["value"]["id"] for x in starts]==list(range(1,len(starts)+1)) and len(ends)==len(starts),"actual closed HTTP request coverage")
 must({(x["operation"],x["value"]["id"],x["value"]["tag"]) for x in starts}=={(x["operation"],x["value"]["id"],x["value"]["tag"]) for x in ends},"actual request result identity")
 must(all(x["value"]["tag"] in ("bad","good") for x in starts),"unexpected actual synthetic remote path")
 ops=[x for x in a if x["kind"]=="refresh-begin"]
 eq([x["operation"] for x in ops],list(range(1,len(stages)+1)),"actual refresh operations")
 wanted={
 "selected-all":[["QA Bad"],["QA Bad","QA Good"]],
 "review-persistence":[["QA Good"]]*3,"stale":[["QA Good"]],"cancel":[["QA Good"]]*2,"observer":[["QA Good"]],"reopen":[]
 }[mode]
 eq([x["value"]["subjects"] for x in ops],wanted,"actual selected/all scope")
 retired=[(i,x["operation"],x["value"]["Name"]) for i,x in enumerate(a) if x["kind"]=="actual-row-report-retired"]
 eq([(op,name) for _,op,name in retired],[(i+1,name) for i,names in enumerate(wanted) for name in names],"actual prior row retirement")
 for i,x in enumerate(a):
  if x["kind"]=="request-start":
   wantedName="QA Bad" if x["value"]["tag"]=="bad" else "QA Good"
   must(any(k<i and op==x["operation"] and name==wantedName for k,op,name in retired),"retirement before actual request")
  if x["kind"]=="request-returned":must(x["value"]["bytes"]==(2 if x["value"]["tag"]=="bad" else 205),"exact actual closed synthetic response bytes")
  if x["kind"]=="request-start":
   op=x["operation"];must(any(y["kind"]=="refresh-begin" and y["operation"]==op for y in a[:i]),"actual request before operation")
   end=[k for k,y in enumerate(a) if y["kind"] in ("request-returned","request-caller-cancelled") and y["value"]["id"]==x["value"]["id"]]
   must(len(end)==1 and i<end[0],"actual request completion order")
 wanted_req={"selected-all":[(1,"bad"),(2,"bad"),(2,"good")],"review-persistence":[(1,"good"),(2,"good"),(3,"good")],"stale":[(1,"good")],"cancel":[(1,"good"),(2,"good")],"observer":[(1,"good")],"reopen":[]}[mode]
 eq([(x["operation"],x["value"]["tag"]) for x in starts],wanted_req,"actual closed handler request set")
 decisions=[(x["operation"],x["value"]["confirmed"]) for x in a if x["kind"]=="actual-review-decision"]
 eq(decisions,{"selected-all":[(2,True)],"review-persistence":[(1,False),(3,True)],"stale":[],"cancel":[(2,True)],"observer":[(1,True)],"reopen":[]}[mode],"actual modal decisions")
 reviews=[(i,x["operation"],x["value"]) for i,x in enumerate(a) if x["kind"]=="review-phase"]
 eq([op for _,op,_ in reviews],{"selected-all":[2],"review-persistence":[1,2,3],"stale":[],"cancel":[2],"observer":[1],"reopen":[]}[mode],"actual review phase operation set")
 for i,op,v in reviews:
  eq(v,{"name":"QA Good","before":2,"after":3},"actual review phase exact shape")
  must(any(y["kind"]=="request-returned" and y["operation"]==op and y["value"]["tag"]=="good" for y in a[:i]),"actual review before good response")
 for i,x in enumerate(a):
  if x["kind"]=="actual-review-decision":
   must(x["value"]["name"]=="QA Good" and flag(x["value"]["confirmed"]) and any(k<i and op==x["operation"] for k,op,_ in reviews),"actual decision before same operation review")
 ack=[(i,x["operation"]) for i,x in enumerate(a) if x["kind"]=="real-vault-replacement-acknowledged"]
 for i,op in ack:
  v=a[i]["value"];must(v["Name"]=="QA Good" and v["Id"]==records(ready,"durable")["QA Good"]["Id"] and
   any(y["kind"]=="actual-review-decision" and y["operation"]==op and yes(y["value"]["confirmed"]) for y in a[:i]),"actual same-ID acknowledged commit order")
 eq([v for _,v in ack],{"selected-all":[2],"review-persistence":[],"stale":[],"cancel":[2],"observer":[1],"reopen":[]}[mode],"actual acknowledged commit set")
 reports=[(x["operation"],x["value"]["Name"],x["value"]["outcome"]) for x in a if x["kind"]=="actual-row-report"]
 eq(reports,{"selected-all":[(1,"QA Bad","InvalidProfile"),(2,"QA Bad","InvalidProfile"),(2,"QA Good","Updated")],"review-persistence":[(1,"QA Good","Declined")],"stale":[],"cancel":[],"observer":[],"reopen":[]}[mode],"actual presentation only acknowledged terminal results")
 for i,x in enumerate(a):
  if x["kind"]=="actual-row-report":
   op=x["operation"];outcome=x["value"]["outcome"]
   if outcome=="Updated":must(any(k<i and n==op for k,n in ack),"actual Updated before acknowledged write")
   if outcome=="Declined":must(any(y["kind"]=="actual-review-decision" and y["operation"]==op and no(y["value"]["confirmed"]) for y in a[:i]),"actual Declined before decision")
   if outcome=="InvalidProfile":must(any(y["kind"]=="request-returned" and y["operation"]==op and y["value"]["tag"]=="bad" for y in a[:i]),"actual malformed row report before response")
 special={"review-persistence":{"injected-local-review-http-shaped":1,"synthetic-vault-locked-before-real-replacement":1},
          "stale":{"actual-reference-superseded-by-fresh-vault-reread":1},
          "cancel":{"actual-refresh-outer-cancel":2,"actual-publication-during-post-ack-cancel":1,"post-ack-token-cancelled":1,"request-caller-cancelled":1},
          "observer":{"injected-postcommit-observer":1}}
 for kind in set().union(*(x.keys() for x in special.values())):
  must(events[kind]==special.get(mode,{}).get(kind,0),"unexpected/missing actual phase "+kind)
 if mode=="review-persistence":
  injected=next(i for i,x in enumerate(a) if x["kind"]=="injected-local-review-http-shaped")
  lock=next(i for i,x in enumerate(a) if x["kind"]=="synthetic-vault-locked-before-real-replacement")
  must(a[injected]["operation"]==2 and reviews[1][0]<injected and a[lock]["operation"]==3 and
   any(x["kind"]=="actual-review-decision" and x["operation"]==3 and yes(x["value"]["confirmed"]) for x in a[:lock]),"actual local review failure and pre-ack persistence lock order")
 if mode=="stale":
  must(events["actual-reference-superseded-by-fresh-vault-reread"]==1,"actual stale replacement")
  stale=[i for i,x in enumerate(a) if x["kind"]=="actual-reference-superseded-by-fresh-vault-reread"][0]
  value=a[stale]["value"];must(value["Name"]=="QA Good" and value["Id"]==records(ready,"durable")["QA Good"]["Id"] and no(value["oldCurrent"]) and yes(value["newCurrent"]),"actual same-Good-ID stale/current reference proof")
  start=[i for i,x in enumerate(a) if x["kind"]=="request-start"][0];end=[i for i,x in enumerate(a) if x["kind"]=="request-returned"][0]
  must(start<stale<end,"actual stale elapsed between request and result")
  held=read(root,"app-held-request-1.json");must(held["id"]==1 and held["operation"]==1 and held["callerPending"] is True and held["deadlineMs"]==15000,"actual atomic held stale request")
 if mode=="cancel":
  c=[x for x in ends if x["kind"]=="request-caller-cancelled"];must(len(c)==1 and c[0]["operation"]==1 and yes(c[0]["value"]["tokenCancelled"]),"actual caller cancellation")
  outer=[(i,x) for i,x in enumerate(a) if x["kind"]=="actual-refresh-outer-cancel"]
  eq([(x["operation"],x["value"]["updated"],x["value"]["callerTokenCancelled"]) for _,x in outer],[(1,0,True),(2,1,True)],"actual outer cancellation confirmed saves")
  held=read(root,"app-held-request-1.json");esc=read(root,"actual-owned-escape.json")
  eq(esc["held"],held,"actual driver atomic pending marker")
  must(held["id"]==1 and held["operation"]==1 and held["callerPending"] is True and held["deadlineMs"]==15000 and held["frequency"]==esc["frequency"] and held["frequency"]>0 and esc["requestId"]==1 and esc["ownedPid"]==pid and esc["ownedHwnd"]>0 and int_is(esc["startTick"]) and int_is(esc["endTick"]) and esc["endTick"]>=esc["startTick"],"actual held/Escape scope")
  must(starts[0]["tick"]<=held["startedTick"]<=esc["startTick"]<=c[0]["tick"] and (c[0]["tick"]-held["startedTick"])*1000<15000*held["frequency"],"actual caller cancel before hold deadline")
  must(a.index(c[0])<outer[0][0]<a.index(starts[1]),"actual pending cancellation before outer cancellation and second request")
  post=[i for i,x in enumerate(a) if x["kind"]=="actual-publication-during-post-ack-cancel"]
  token=[(i,x) for i,x in enumerate(a) if x["kind"]=="post-ack-token-cancelled"]
  must(len(post)==len(token)==1 and yes(token[0][1]["value"]["callerTokenCancelled"]) and ack[0][0]<post[0]<token[0][0]<outer[1][0],"actual post-ack cancellation ordering")
 if mode=="observer":
  post=[i for i,x in enumerate(a) if x["kind"]=="injected-postcommit-observer"]
  must(len(post)==1 and ack[0][0]<post[0],"actual persisted then observer")
 return {"requests":len(starts),"acks":len(ack),"mode":mode}

def typed_shot_frame(root,pid,shot):
 frame=full_frame(shot,pid,shot["width"],shot["height"],viewport(root,pid))
 peers=shot["peers"]
 must(type(peers) is list and len(peers)>0,"actual typed screenshot peer proof roster")
 for peer in peers:
  must(int_is(peer["pid"]) and peer["pid"]==pid and no(peer["offscreen"]) and peer["runtimeId"],"actual visible owned typed screenshot peer")
  absolute_peer(peer,frame)
 return frame
def expected_review_content(loc):
 return 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 0\n\nApp rules using these retained nodes: 0\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\n' if loc=="en" else 'QA Good\n2 → 3\n新增节点: 1\n+ extra-node\n移除节点: 0\n\n引用已移除节点的应用规则: 0\n保留节点配置或显示信息有变化: 0\n\n引用这些保留节点的应用规则: 0\n仅列出前 40 个变化名称。确认后保存，当前连接仍使用旧配置，重新连接后生效。\n'
def canonical_review_text(text):
 must(type(text) is str,"actual review text type")
 return text.replace("\r\n","\n")
def select_review_content(rows,pid,loc):
 must(type(rows) is list and 0<len(rows)<=128,"actual bounded review content candidates")
 seen=set();eligible=[]
 for row in rows:
  must(type(row) is dict and int_is(row["pid"]) and row["pid"]==pid and type(row["runtimeId"]) is str and row["runtimeId"] and row["runtimeId"] not in seen and
       type(row["type"]) is str and flag(row["enabled"]) and flag(row["offscreen"]) and canonical_review_text(row["name"])==expected_review_content(loc),"actual exact owned full review candidate")
  seen.add(row["runtimeId"])
  if row["type"]=="ControlType.Text" and no(row["offscreen"]):eligible.append(row)
 must(len(eligible)==1,"actual unique visible semantic Text review content")
 must(yes(eligible[0]["enabled"]),"actual sole visible semantic Text review content enabled")
 return eligible[0]
def current_review_phase(proof,trace_bytes,op):
 must(type(proof) is dict and set(proof)=={"operation","prefixBytes","prefixSha256","phase"} and int_is(proof["operation"]) and proof["operation"]==op and int_is(proof["prefixBytes"]) and 0<proof["prefixBytes"]<=min(len(trace_bytes),2097152),"actual current operation exact bounded trace prefix")
 prefix=trace_bytes[:proof["prefixBytes"]]
 must(digest(prefix)==proof["prefixSha256"] and prefix.endswith(b"\n"),"actual review trace prefix exact final canonical")
 events=[parse(x) for x in prefix.splitlines() if x.strip()]
 must(events and geometry_exact(events[-1],proof["phase"]),"actual review phase is last original event before choice")
 phase=events[-1];v=phase["value"]
 must(phase["kind"]=="review-phase" and int_is(phase["operation"]) and phase["operation"]==op and int_is(phase["tick"]) and phase["tick"]>0 and v["name"]=="QA Good" and int_is(v["before"]) and int_is(v["after"]) and v["before"]==2 and v["after"]==3 and
      sum(x["operation"]==op and x["kind"]=="review-phase" for x in events)==1 and not any(x["operation"]==op and x["kind"]=="actual-review-decision" for x in events),"actual current pending review identity, no prior decision")
 return phase
def review_title_proof(r,dialog,pid,loc,frame):
 title="Review subscription update" if loc=="en" else "订阅更新预览"
 must(type(r) is dict and set(r)=={"expected","dialogName","visibleTitlePeers"} and r["expected"]==title and r["dialogName"]==dialog["name"] and type(r["visibleTitlePeers"]) is list,"actual review title proof")
 peers=r["visibleTitlePeers"]
 must(all(int_is(x["pid"]) and x["pid"]==pid and x["type"]=="ControlType.Text" and x["name"]==title and no(x["offscreen"]) and type(x["runtimeId"]) is str and x["runtimeId"] for x in peers) and len({x["runtimeId"] for x in peers})==len(peers),"actual distinct visible same-owner review title peers")
 must(dialog["name"]==title or len(peers)==1,"actual dialog title or unique visible Text title")
 for peer in peers:absolute_peer(peer,frame)
def review_content_shot_proof(shot,trace_bytes,pid,loc,op,confirm):
 peers=shot["peers"];r=shot["reviewProof"]
 must(type(peers) is list and len(peers)==3 and all(int_is(e["pid"]) and e["pid"]==pid and no(e["offscreen"]) and yes(e["enabled"]) and type(e["runtimeId"]) is str and e["runtimeId"] for e in peers) and len({e["runtimeId"] for e in peers})==3,"actual distinct owned visible review peer roster")
 must(peers[0]["id"]=="TypedQaActualReviewDialog" and peers[0]["type"]=="ControlType.Window" and peers[1]["type"]=="ControlType.Button" and peers[2]["type"]=="ControlType.Text","actual dialog, button and semantic Text roles")
 want=("Confirm replacement" if loc=="en" else "确认替换") if confirm else ("Cancel" if loc=="en" else "取消")
 eq(peers[1]["name"],want,"actual review choice label")
 must(type(r) is dict and set(r)=={"operation","phase","afterPhase","candidates","afterCandidates","afterPeers","titleProof","afterTitleProof"} and int_is(r["operation"]) and r["operation"]==op,"actual review operation proof schema")
 current_review_phase(r["phase"],trace_bytes,op)
 current_review_phase(r["afterPhase"],trace_bytes,op)
 must(geometry_exact(r["phase"],r["afterPhase"]),"actual unchanged pending operation across screenshot")
 review_title_proof(r["titleProof"],peers[0],pid,loc,shot["frame"])
 review_title_proof(r["afterTitleProof"],r["afterPeers"][0],pid,loc,shot["frame"])
 must(geometry_exact(r["titleProof"],r["afterTitleProof"]),"actual same title across screenshot")
 must(geometry_exact(select_review_content(r["candidates"],pid,loc),peers[2]) and geometry_exact(select_review_content(r["afterCandidates"],pid,loc),r["afterPeers"][2]) and geometry_exact(r["afterPeers"],peers),"actual same unique semantic Text and all owned peers across screenshot")
def typed_ready_peer(root,pid):
 readyShot=read(root,"ready.uia.json");must(readyShot["label"]=="ready" and readyShot["ownedHwnd"]>0 and len(readyShot["peers"])==1,"actual typed ready screenshot proof")
 readyPeer=readyShot["peers"][0]
 must(readyPeer["id"]=="TypedQaList" and readyPeer["type"]=="ControlType.List" and readyPeer["pid"]==pid and no(readyPeer["offscreen"]) and readyPeer["runtimeId"] and readyPeer["width"]>0 and readyPeer["height"]>0,"actual visible owned initial library peer")
 typed_shot_frame(root,pid,readyShot)
 png(root,"ready.png",readyShot["sha256"],readyShot["width"],readyShot["height"])
def typed_row_peers(root,pid,mode,loc,stages):
 # Each actual row status UIA probe is anchored by the standalone driver to
 # its exact selected/visible synthetic row. Compare the exact outcome and
 # actual node-count prefix; dynamic age can legitimately advance seconds.
 if mode in ("selected-all","review-persistence"):
  rawPeers=read(root,"actual-row-peers.json")
  peers=rawPeers if isinstance(rawPeers,list) else [rawPeers]
  expects=[(0,"QA Bad","Invalid profile" if loc=="en" else "配置无效"),(1,"QA Bad","Invalid profile" if loc=="en" else "配置无效"),(1,"QA Good","Updated" if loc=="en" else "已更新")] if mode=="selected-all" else [(0,"QA Good","Kept current" if loc=="en" else "保留原配置")]
  must(len(peers)==len(expects),"actual UIA row state proof count")
  for peer,(index,name,outcome) in zip(peers,expects):
   subject=records(stages[index],"view")[name];count=len(subject["nodes"]);parts=peer["name"].split(" · ")
   must(peer["pid"]==pid and no(peer["offscreen"]) and peer["runtimeId"] and peer["width"]>0 and peer["height"]>0 and
    len(parts)==3 and parts[0]==subject["meta"].split(" · ")[0] and parts[0]==str(count) and bool(parts[1]) and parts[2]==outcome,"actual owned visible row status peer")
   must(subject["meta"].endswith(" · "+outcome),"actual model row status mismatch")
  if mode=="selected-all":must(peers[1]["runtimeId"]!=peers[2]["runtimeId"],"distinct actual Bad/Good simultaneous status peers")
def held_identity(a,b,pid):
 for v in (a,b):
  must(type(v) is dict and type(v.get("id")) is str and type(v.get("name")) is str and type(v.get("type")) is str and
       type(v.get("pid")) is int and v["pid"]==pid and type(v.get("runtimeId")) is str and v["runtimeId"] and flag(v.get("enabled")) and flag(v.get("offscreen")),"actual held peer schema/owner")
 return all(a[k]==b[k] for k in ("id","name","type","pid","runtimeId","enabled"))
def held_rect(p):
 return all(finite_coord(p.get(k)) for k in ("left","top","width","height")) and p["width"]>0 and p["height"]>0
def held_coverage(peer,frame,pane,page,pid,context_menu=False):
 must(type(frame) is dict and int_is(frame.get("owner")) and frame["owner"]==pid and int_is(frame.get("dpi")) and frame["dpi"]>0 and
      all(type(frame.get(k)) is int and finite_coord(frame[k]) for k in ("left","top","right","bottom")),"actual held physical frame")
 l,t,r,b=(frame[k] for k in ("left","top","right","bottom"))
 if page:
  must(held_identity(pane,pane,pid) and pane["id"]=="TypedQaScroll" and pane["type"]=="ControlType.Pane" and no(pane["offscreen"]) and held_rect(pane),"actual owned scroll pane")
  l=max(l,pane["left"]);r=min(r,pane["left"]+pane["width"]);t=max(t,pane["top"])
  b=min(b-math.ceil(28*frame["dpi"]/96)-2,pane["top"]+pane["height"])
 else:must(pane is None,"no page scroll pane for popup")
 if context_menu:
  must(page and peer["id"] in ("NodeQaRow-fixed-main","NodeQaRow-fixed-chain") and peer["type"]=="ControlType.ListItem","exact original context-menu row clearance scope")
  if held_rect(peer):b=min(b,frame["bottom"]-math.ceil(100*frame["dpi"]/96)+peer["height"]/2-1)
 must(l<r and t<b,"nonempty conservative typed physical region")
 direction="Fit"
 if not held_rect(peer):
  must(yes(peer["offscreen"]),"invalid visible held geometry");direction="Unrealized"
 elif peer["left"]<l or peer["left"]+peer["width"]>r:direction="Horizontal"
 elif peer["height"]>b-t:direction="TooTall"
 elif peer["top"]<t:direction="Decrement"
 elif peer["top"]+peer["height"]>b:direction="Increment"
 elif peer["offscreen"]:direction="Unrealized"
 return dict(direction=direction,left=l,top=t,right=r,bottom=b)
def held_same_rect(a,b,pid):
 return held_identity(a,b,pid) and a["offscreen"] is b["offscreen"] and held_rect(a) and held_rect(b) and all(a[k]==b[k] for k in ("left","top","width","height"))
def held_json_equal(a,b):
 return json.dumps(a,sort_keys=True,separators=(",",":"),ensure_ascii=False)==json.dumps(b,sort_keys=True,separators=(",",":"),ensure_ascii=False)
def held_row_check(v,identity,page,pid,context_menu=False):
 must(type(v) is dict and set(v)=={"elapsedMilliseconds","ownedHwnd","peer","frame","pane","descendantMatches","scrollable","percent","coverage"} and
  finite_coord(v["elapsedMilliseconds"]) and v["elapsedMilliseconds"]>=0 and int_is(v["ownedHwnd"]) and v["ownedHwnd"]>0 and held_identity(identity,v["peer"],pid) and flag(v["scrollable"]),"actual held viewport row/identity/HWND/timing")
 required=held_coverage(v["peer"],v["frame"],v["pane"],page,pid,context_menu)
 must(type(v["coverage"]) is dict and set(v["coverage"])==set(required) and v["coverage"]["direction"]==required["direction"] and all(finite_coord(v["coverage"][k]) and v["coverage"][k]==required[k] for k in ("left","top","right","bottom")),"actual conservative held region and direction")
 if not page:must(v["descendantMatches"] is None and no(v["scrollable"]) and v["percent"] is None,"popup never page-scrolls")
 else:
  must(int_is(v["descendantMatches"]) and v["descendantMatches"]==1,"actual exact target in owned page scroll subtree")
  if yes(v["scrollable"]):must(finite_coord(v["percent"]) and 0<=v["percent"]<=100,"actual scrollable percentage")
  else:must(v["percent"] is None or (finite_coord(v["percent"]) and v["percent"]==-1),"actual non-scrollable percentage")
def held_row_signature(v):
 return {k:x for k,x in v.items() if k!="elapsedMilliseconds"}
def held_raw_projection(v):
 return {k:v[k] for k in ("ownedHwnd","peer","frame","pane","descendantMatches","scrollable","percent")}
def held_fresh_row(stable,fresh,earlier,raw,identity,page,pid,context_menu=False):
 held_row_check(fresh,identity,page,pid,context_menu)
 must(held_json_equal(held_row_signature(stable),held_row_signature(fresh)) and fresh["coverage"]["direction"]=="Fit" and no(fresh["peer"]["offscreen"]) and
  0<=fresh["elapsedMilliseconds"]-earlier["elapsedMilliseconds"]<=3000,"actual fresh HWND/pane/scroll/peer/coverage unchanged from stable")
 must(held_json_equal(raw,held_raw_projection(fresh)),"actual distinct raw fresh owned viewport observation")

def held_large_direction(row,large_disabled,context_menu=False):
 peer,c=row["peer"],row["coverage"]
 if not large_disabled and held_rect(peer):
  physical=held_coverage(peer,row["frame"],row["pane"],True,peer["pid"]) if context_menu else c
  if c["direction"]=="Increment" and peer["top"]>=physical["bottom"]:return "LargeIncrement"
  if c["direction"]=="Decrement" and peer["top"]+peer["height"]<=physical["top"]:return "LargeDecrement"
 return c["direction"]

def held_viewport_proof(peer,pid,expected_page,initial,context_menu=False):
 p=peer["viewportProof"]
 must((p.get("contextMenuClearance") is True and context_menu is True) or ("contextMenuClearance" not in p and context_menu is False),"exact original right-click clearance proof only")
 must(p["schema"]=="typed-owned-hold-viewport-v1" and flag(p["allowPageScroll"]) and p["allowPageScroll"] is expected_page and held_identity(p["identity"],peer,pid),"actual owned held viewport proof")
 page=p["allowPageScroll"];rows=p["rows"];groups=p["groups"];moves=p["moves"]
 must(type(rows) is list and 4<=len(rows)<=128 and type(groups) is list and type(moves) is list and 1<=len(groups)==len(moves)+1<=13 and int_is(p["finalIndex"]) and p["finalIndex"]==len(rows)-1,"bounded actual held viewport roster")
 for i,v in enumerate(rows):
  held_row_check(v,p["identity"],page,pid,context_menu)
  must(v["ownedHwnd"]==initial["ownedHwnd"] and held_json_equal(v["frame"],initial["frame"]),"actual held observation exact initial owned HWND/full monitor viewport")
  must(v["elapsedMilliseconds"]<=8100 and (i==0 or v["elapsedMilliseconds"]>=rows[i-1]["elapsedMilliseconds"]),"actual held viewport chronological bounded time")
  if i:
   must(v["ownedHwnd"]==rows[0]["ownedHwnd"] and held_json_equal(v["frame"],rows[0]["frame"]),"same actual HWND/frame throughout hold probe")
   if page:must(held_identity(rows[0]["pane"],v["pane"],pid),"same owned scroll pane identity")
 next_start=0
 for g in groups:
  must(type(g) is dict and set(g)=={"start","end","stableStart","stableReads"} and all(int_is(g[k]) for k in g) and
   g["start"]==next_start and 0<=g["start"]<=g["stableStart"]<=g["end"]<len(rows) and g["stableReads"]==g["end"]-g["stableStart"]+1>=4,"exact held consecutive settle groups")
  start,end=g["stableStart"],g["end"]
  must(rows[end]["elapsedMilliseconds"]-rows[start]["elapsedMilliseconds"]>=150 and rows[end]["elapsedMilliseconds"]-rows[g["start"]]["elapsedMilliseconds"]<=2100,"actual bounded held settle interval")
  anchor=held_row_signature(rows[end])
  must(all(held_json_equal(held_row_signature(rows[j]),anchor) for j in range(start,end+1)),"actual same held rect/owner/HWND/frame/pane/scroll over stable interval")
  next_start=end+1
 must(next_start==len(rows),"all held observation groups covered")
 reset=False;large_disabled=False
 for i,m in enumerate(moves):
  must(page and type(m) is dict and set(m)=={"direction","beforeIndex","afterIndex"} and int_is(m["beforeIndex"]) and int_is(m["afterIndex"]) and
    m["beforeIndex"]==groups[i]["end"] and m["afterIndex"]==groups[i+1]["end"],"recorded actual held scroll move")
  x,y=rows[m["beforeIndex"]],rows[m["afterIndex"]]
  must(yes(x["scrollable"]) and yes(y["scrollable"]) and held_identity(x["pane"],y["pane"],pid) and x["ownedHwnd"]==y["ownedHwnd"] and held_json_equal(x["frame"],y["frame"]),"actual held scroll owner/HWND/frame and scrollable")
  d,c=m["direction"],x["coverage"]["direction"];finite=held_rect(x["peer"]) and held_rect(y["peer"])
  if d=="ResetTop":
   must(not reset and c=="Unrealized" and x["percent"]>0 and y["percent"]==0,"actual once-only top reset");reset=True
  elif d in ("Increment","LargeIncrement","Decrement","LargeDecrement"):
   expected=held_large_direction(x,large_disabled,context_menu)
   must(d==expected or (c=="Unrealized" and d=="Increment"),"actual recorded held scroll amount justified by whole-target physical clip and overshoot state")
   if d.startswith("Large"):must(finite,"actual large held scroll observed finite target before/after")
   if d in ("Increment","LargeIncrement"):
    must(x["percent"]<100 and y["percent"]>x["percent"] and (not finite or y["peer"]["top"]<x["peer"]["top"]),"actual held increment and direction")
   else:must(x["percent"]>0 and y["percent"]<x["percent"] and (not finite or y["peer"]["top"]>x["peer"]["top"]),"actual held decrement and direction")
   if (d=="LargeIncrement" and y["coverage"]["direction"]=="Decrement") or (d=="LargeDecrement" and y["coverage"]["direction"]=="Increment"):large_disabled=True
  else:raise ValueError("unknown held scroll move")
 last=rows[-1]
 must(last["coverage"]["direction"]=="Fit" and no(last["peer"]["offscreen"]) and held_same_rect(last["peer"],peer,pid) and held_same_rect(p["probePeer"],peer,pid) and
  held_json_equal(p["probeFrame"],last["frame"]),"actual final held peer completely in conservative physical region, exact unchanged probe rect")
 must(held_json_equal(p["lastRawProbe"],held_raw_projection(last)),"actual last raw held observation")
 probe=p["probeRow"]
 held_fresh_row(last,probe,last,p["probeRaw"],p["identity"],page,pid,context_menu)
 must(held_json_equal(p["probePeer"],probe["peer"]) and held_json_equal(p["probeFrame"],probe["frame"]),"actual fresh held probe target/frame binding")
 if context_menu:must(last["frame"]["bottom"]-round(peer["top"]+peer["height"]/2)>=math.ceil(100*last["frame"]["dpi"]/96),"actual context-menu pointer center full-frame clearance")
 return p
def held_screenshot_proof(shot,peer,pid,expected_page,initial):
 p=held_viewport_proof(peer,pid,expected_page,initial);a=shot["holdAnchorProof"];last=p["rows"][-1];pre=a["preRow"];post=a["postRow"]
 held_fresh_row(last,pre,p["probeRow"],p["shotPreRaw"],p["identity"],expected_page,pid)
 held_fresh_row(last,post,pre,p["shotPostRaw"],p["identity"],expected_page,pid)
 must(a["label"]==shot["label"] and held_json_equal(a["expected"],peer) and held_same_rect(a["pre"],peer,pid) and held_same_rect(a["post"],peer,pid) and
  held_json_equal(a["pre"],pre["peer"]) and held_json_equal(a["post"],post["peer"]) and int_is(shot["ownedHwnd"]) and shot["ownedHwnd"]==pre["ownedHwnd"]==post["ownedHwnd"]==last["ownedHwnd"] and
  all(held_json_equal(x,shot["frame"]) for x in (a["frameBefore"],a["frameAfter"],p["probeFrame"],pre["frame"],post["frame"])),"actual strict unchanged pre/post held screenshot anchor/HWND and physical frame")

def observer_toast_snapshot(row,pid,initial):
 must(type(row) is dict and set(row)=={"elapsedMilliseconds","ownedHwnd","frame","messages","dismiss"} and finite_coord(row["elapsedMilliseconds"]) and row["elapsedMilliseconds"]>=0 and
  int_is(row["ownedHwnd"]) and row["ownedHwnd"]==initial["ownedHwnd"] and held_json_equal(row["frame"],initial["frame"]),"actual observer toast same owned HWND/full frame")
 for key,id,typ in (("messages","TypedQaMessage","ControlType.Text"),("dismiss","MessageClose","ControlType.Button")):
  peers=row[key]
  must(type(peers) is list and len(peers)<=1 and all(held_identity(p,p,pid) and p["id"]==id and p["type"]==typ and flag(p["enabled"]) and flag(p["offscreen"]) and type(p["name"]) is str for p in peers),"actual owned exact toast control identity")
 ids=[p["runtimeId"] for key in ("messages","dismiss") for p in row[key]]
 must(len(ids)==len(set(ids)),"actual observer toast Text and Dismiss runtime identities distinct")
def observer_toast_clear(row):
 # WinUI intentionally retains the empty TextBlock/button in UIA by
 # opacity/hit test. Independent full optical screenshot remains required.
 return all(p["name"]=="" for p in row["messages"])
def observer_toast_dismiss(root,pid,initial,loc):
 d=read(root,"observer-toast-dismiss.json")
 must(type(d) is dict and set(d)=={"operation","operationShotSha256","action","before","after"} and int_is(d["operation"]) and d["operation"]==1 and
  d["operationShotSha256"]==digest(safe_file(root,"operation-1.uia.json")),"actual exact observer operation1 toast proof before dismissal")
 shot=read(root,"operation-1.uia.json");peer=shot["peers"][0]
 must(peer["id"]=="TypedQaMessage" and peer["name"]==typed_expected(loc,"observer")[0][0],"actual recorded observer toast")
 before,after=d["before"],d["after"]
 observer_toast_snapshot(before,pid,initial);observer_toast_snapshot(after,pid,initial)
 must(observer_toast_clear(after) and 0<=before["elapsedMilliseconds"]<=after["elapsedMilliseconds"]<=2100,"actual bounded observer toast cleared, same owner/frame")
 if d["action"]=="AlreadyClear":
  must(observer_toast_clear(before) and held_json_equal(before,after),"actual already-clear observer toast")
 else:
  must(d["action"] in ("InvokeDismiss","WaitClear") and len(before["messages"])==1 and held_identity(before["messages"][0],peer,pid),"actual same recorded observer toast before action")
  buttons=before["dismiss"];want="Dismiss" if loc=="en" else "关闭提示"
  eligible=len(buttons)==1 and buttons[0]["name"]==want and yes(buttons[0]["enabled"]) and no(buttons[0]["offscreen"]) and held_rect(buttons[0])
  if eligible:
   b,f=buttons[0],before["frame"]
   eligible=b["left"]>=f["left"] and b["top"]>=f["top"] and b["left"]+b["width"]<=f["right"] and b["top"]+b["height"]<=f["bottom"]
  if d["action"]=="InvokeDismiss":
   must(eligible,"actual exact owned visible dismiss control");absolute_peer(buttons[0],before["frame"])
  else:must(not eligible,"actual absent/unavailable dismiss control required for wait")
def observer_toast_shot(shot,pid,initial):
 proof=shot["holdAnchorProof"];before,after=proof["toastBefore"],proof["toastAfter"]
 observer_toast_snapshot(before,pid,initial);observer_toast_snapshot(after,pid,initial)
 must(observer_toast_clear(before) and observer_toast_clear(after) and 0<=before["elapsedMilliseconds"]<=after["elapsedMilliseconds"]<=3000 and before["ownedHwnd"]==after["ownedHwnd"]==shot["ownedHwnd"] and held_json_equal(before["frame"],shot["frame"]) and held_json_equal(after["frame"],shot["frame"]),"actual observer toast clear before/after full held screenshot")

def check_share(root,case,pid,loc):
 # The complete canonical owned lifecycle, with no refresh/model/web request
 # and no actual invitation/code pixels or values copied to artifact storage.
 required={"app-process-final.json","case-exit.txt","case-body-exit.txt","typed-refresh-native-trace.jsonl","app-ready.json","ready.png","ready.uia.json","viewport-initial.json","ipc-signals.json","post-close-durable-hashes.json","share-lifecycle-checks.json","share-revoked-safe.png","share-revoked-safe.uia.json","parent-case-proof.json"}
 must({p.name for p in root.iterdir()}==required,"exact passed Share safe evidence roster")
 ready=read(root,"app-ready.json")
 must(ready["mode"]=="share-lifecycle" and all(int_is(ready["view"][k]) and ready["view"][k]==0 for k in ("requests","forbidden","traceFailures")),"actual Share initial synthetic state")
 hashes=hashmap(ready);durable=records(ready,"durable");visible=records(ready,"view")
 must(len(durable["QA Good"]["nodes"])==2 and len(visible["QA Good"]["nodes"])==2 and yes(ready["view"]["usable"]) and no(ready["view"]["requiresReopen"]),"actual fresh Share seed and library")
 for name in durable:eq(identity(durable[name]),identity(visible[name]),"actual same initial synthetic library identities")
 pref_semantics(ready);typed_layout(ready["view"],loc,case);typed_ready_peer(root,pid)
 must(not (root/"app-case-failed.json").exists() and not list(root.glob("app-operation-*.json")) and not list(root.glob("app-held-request-*.json")) and not list(root.glob("review-*.uia.json")),"no Share refresh, import or failed app evidence")
 initial=viewport(root,pid);proof=read(root,"share-lifecycle-checks.json");tr=trace(root,"typed-refresh-native-trace.jsonl")
 result=verify_share_lifecycle(tr,proof,pid,initial["ownedHwnd"])
 must(int_is(ready["frequency"]) and proof["frequency"]==ready["frequency"],"actual Share common clock frequency")
 for q in proof["qrBounds"]:must(held_json_equal(q["frame"],initial["frame"]),"actual QR uses same initial owned full frame")
 shot=read(root,"share-revoked-safe.uia.json")
 must(shot["label"]=="share-revoked-safe" and shot["ownedHwnd"]==initial["ownedHwnd"] and len(shot["peers"])==1,"actual revoked safe screenshot roster")
 peer=shot["peers"][0]
 must(peer["id"]=="ShareQaStatus" and peer["type"]=="ControlType.Text" and peer["pid"]==pid and peer["page"]=="5" and yes(peer["visibleAtProbe"]) and no(peer["offscreen"]) and peer["name"]==("The previous share address changed or could not be confirmed. Its link was revoked; check the network and generate a new link." if loc=="en" else "旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。"),"actual exact localized safe revocation status anchor")
 held_screenshot_proof(shot,peer,pid,True,initial);typed_shot_frame(root,pid,shot)
 png(root,"share-revoked-safe.png",shot["sha256"],shot["width"],shot["height"])
 for raw_toast in (proof["finalToastBefore"],proof["finalToastAfter"]):
  observer_toast_snapshot(raw_toast,pid,initial)
  must(observer_toast_clear(raw_toast) and held_json_equal(raw_toast["frame"],shot["frame"]),"actual safe screenshot unobstructed and same full-frame")
 close=read(root,"post-close-durable-hashes.json")
 must(yes(close["synthetic"]) and yes(close["drained"]) and yes(close["actualJobDrain"]) and close["caseName"]==case and close["mode"]=="share-lifecycle" and set(close["hashes"])==set(FILES) and all(type(v) is str and len(v)==64 and all(c in "0123456789abcdef" for c in v) for v in close["hashes"].values()),"actual closed Share synthetic hashes")
 for name in ("subscriptions.bin","app-routes.bin"):eq(hashes[name],close["hashes"][name],"Share preview must not import or write route")
 # Preferences may be persisted during actual close. No import is requested;
 # exact initial prefs/selected library state remain independently checked.
 return result

def check_typed(root,case,pid,mode,loc,n):
 ready=read(root,"app-ready.json");must(ready["mode"]==mode and ready["view"]["requests"]==0 and ready["view"]["forbidden"]==0 and ready["view"]["traceFailures"]==0,"actual typed initial state")
 hashmap(ready);records(ready,"durable");records(ready,"view");typed_layout(ready["view"],loc,case);pref_semantics(ready)
 typed_ready_peer(root,pid)
 expected=typed_expected(loc,mode);eq(len(expected),n,"exact expected operations")
 stages=[];before=ready
 for i,(message,count,changed) in enumerate(expected,1):
  s=read(root,f"app-operation-{i}.json");must(s["operation"]==i and s["mode"]==mode and s["view"]["message"]==message and s["view"]["requests"]==count and s["view"]["forbidden"]==s["view"]["traceFailures"]==0 and no(s["view"]["busy"]),"actual typed stage")
  typed_layout(s["view"],loc,case);records(s,"view");compare_typed_stage(before,s,changed)
  u=read(root,f"operation-{i}.uia.json");must(u["label"]==f"operation-{i}" and u["ownedHwnd"]>0 and len(u["peers"])==1,"actual typed UIA operation proof")
  check_peer(u["peers"][0],message,pid,(u["width"],u["height"]));typed_shot_frame(root,pid,u);png(root,f"operation-{i}.png",u["sha256"],u["width"],u["height"])
  if (mode=="review-persistence" and i>=2) or mode in ("stale","cancel","observer"):
   row=records(s,"view")["QA Good"]
   must(len(row["meta"].split(" · "))==2,"unacknowledged or local failure row label was not retired")
   peer=read(root,f"retired-row-{i}.json");check_peer(peer,row["meta"],pid,(u["width"],u["height"]))
  stages.append(s);before=s
 must({p.name for p in root.glob("app-operation-*.json")}=={f"app-operation-{i}.json" for i in range(1,n+1)},"missing/extra typed operation")
 typed_row_peers(root,pid,mode,loc,stages)
 must(not (root/"app-case-failed.json").exists() and not list(root.glob("app-operation-failed-*.json")),"typed failure raw present")
 decisions={"selected-all":{2:True},"review-persistence":{1:False,3:True},"stale":{},"cancel":{2:True},"observer":{1:True},"reopen":{}}[mode]
 for op,confirm in decisions.items():
  shot=read(root,f"review-{op}.uia.json")
  review_content_shot_proof(shot,safe_file(root,"typed-refresh-native-trace.jsonl"),pid,loc,op,confirm)
  typed_shot_frame(root,pid,shot);png(root,f"review-{op}.png",shot["sha256"],shot["width"],shot["height"])
 must({p.name for p in root.glob("review-*.uia.json")}=={f"review-{i}.uia.json" for i in decisions},"actual review popup proof coverage")
 close=read(root,"post-close-durable-hashes.json");must(yes(close["synthetic"]) and yes(close["drained"]) and yes(close["actualJobDrain"]) and close["caseName"]==case and close["mode"]==mode and set(close["hashes"])==set(FILES) and all(isinstance(v,str) and len(v)==64 and all(c in "0123456789abcdef" for c in v) for v in close["hashes"].values()),"actual closed synthetic hashes")
 # The UI close may save a real selection preference. Vault/routes must not
 # change during close; actual decoded prefs and fresh controls independently verified.
 for name in ("subscriptions.bin","app-routes.bin"):eq(close["hashes"][name],hashmap(before)[name],"actual closed vault/route")
 if mode=="selected-all":
  good=records(before,"durable")["QA Good"];v=before["view"]
  must(v["selected"]==good["Id"] and v["fixedNode"]==good["nodes"][0]["Id"] and v["chainSubscription"]==good["Id"] and v["chainNode"]==good["nodes"][1]["Id"],"actual post-refresh fixed/chain selection preserved")
 if mode=="observer":
  must(no(before["view"]["usable"]) and yes(before["view"]["requiresReopen"]) and len(records(before,"view")["QA Good"]["nodes"])==2 and len(records(before,"durable")["QA Good"]["nodes"])==3,"actual observer stale/durable divergence")
  # app V2 must record these actual controls; no silent fallback.
  controls=before["view"]["writeControls"]
  for k in ("subscriptionsEnabled","connectEnabled","nodesEnabled","routeSaveEnabled","chainEnabled","exitSubscriptionEnabled","nodeComboEnabled","quickNodesEnabled","routingModeEnabled","chooseExecutableEnabled","domainSaveEnabled","dnsEnabled","ipv6Enabled","stunEnabled","tunEnabled","chinaDirectEnabled","chainSubscriptionEnabled","chainNodeEnabled","receiveEnabled","domainInputEnabled","customDnsEnabled","importPanelEnabled","routesPanelEnabled","confirmReceiveEnabled"):must(no(controls[k]),"actual app hold "+k)
  hold=read(root,"actual-hold-peers.json")
  expected={
    "library":("Nav1",["TypedQaList","TypedQaRefreshAll","TypedQaTools","TypedQaAdd"]),
    "home":("Nav0",["TypedQaConnect","TypedQaExitSubscription","TypedQaQuickNodes","TypedQaRoutingMode","TypedQaTun"]),
    "chain":("Nav0",["TypedQaChain","TypedQaChainSubscription","TypedQaChainNode"]),
    "routes":("Nav2",["TypedQaChooseExecutable","TypedQaRouteSave","TypedQaDomainExpander","TypedQaDomainInput","TypedQaDomainSave"]),
    "settings":("Nav3",["TypedQaChinaDirect","TypedQaIpv6","TypedQaDns","TypedQaCustomDns","TypedQaStun"]),"sync":("Nav5",["TypedQaReceive"])}
  must(set(hold)==set(expected),"actual hold page set")
  initial=viewport(root,pid)
  observer_toast_dismiss(root,pid,initial,loc)
  for page,(nav,ids) in expected.items():
   peers=hold[page];eq([x["id"] for x in peers],ids,"actual "+page+" hold peer set")
   must(len({x["runtimeId"] for x in peers})==len(ids) and all(x["pid"]==pid and no(x["enabled"]) and no(x["offscreen"]) and
    yes(x["visibleAtProbe"]) and x["page"]==nav and x["width"]>0 and x["height"]>0 and int_is(x["probeTick"]) for x in peers),"actual visible owned affected controls disabled")
   must(all(peers[i]["probeTick"]<=peers[i+1]["probeTick"] for i in range(len(peers)-1)),"actual sequential hold probes")
   for peer in peers:held_viewport_proof(peer,pid,page!="chain",initial)
   shot=read(root,"hold-"+page+".uia.json");eq(shot["peers"],[peers[-1]],"actual hold screenshot last currently visible anchor only")
   held_screenshot_proof(shot,peers[-1],pid,page!="chain",initial);observer_toast_shot(shot,pid,initial);typed_shot_frame(root,pid,shot);png(root,"hold-"+page+".png",shot["sha256"],shot["width"],shot["height"])
  pre=read(root,"domain-expanded-before-hold.json");post=read(root,"domain-expanded-after-hold.json")
  must(pre["prior"] in ("Collapsed","Expanded") and pre["expanded"]==post["expanded"]=="Expanded" and pre["page"]==post["page"]=="Nav2","actual enabled pre-expansion and preserved expanded state")
  must(pre["expander"]["id"]==post["expander"]["id"]=="TypedQaDomainExpander" and pre["expander"]["pid"]==post["expander"]["pid"]==pid and
    yes(pre["expander"]["enabled"]) and no(post["expander"]["enabled"]) and pre["expander"]["runtimeId"]==post["expander"]["runtimeId"],"same actual domain Expander identity before/after hold")
  must([x["id"] for x in pre["inners"]]==["TypedQaDomainInput","TypedQaDomainSave"] and all(x["pid"]==pid and yes(x["enabled"]) and no(x["offscreen"]) and yes(x["visibleAtProbe"]) and x["page"]=="Nav2" for x in pre["inners"]),"actual pre-hold enabled visible domain inner controls")
  for peer in pre["inners"]:held_viewport_proof(peer,pid,True,initial)
  shot=read(root,"before-observer-domain-expand.uia.json");eq(shot["peers"],[pre["inners"][-1]],"actual preexpand screenshot anchor")
  held_screenshot_proof(shot,pre["inners"][-1],pid,True,initial);typed_shot_frame(root,pid,shot);png(root,"before-observer-domain-expand.png",shot["sha256"],shot["width"],shot["height"])
  actual_route_exp=[x for x in hold["routes"] if x["id"]=="TypedQaDomainExpander"];must(len(actual_route_exp)==1 and actual_route_exp[0]["runtimeId"]==post["expander"]["runtimeId"],"posthold same expanded actual route control")
 elif mode!="reopen":must(yes(before["view"]["usable"]) and no(before["view"]["requiresReopen"]),"unexpected typed stale hold")
 tr=typed_trace(trace(root,"typed-refresh-native-trace.jsonl"),mode,stages,root,pid,ready)
 return ready,before,close,tr

def manifest(path):
 data=read(path.parent,path.name,16*MAX_JSON);must(isinstance(data,list) and data,"manifest")
 names=[x["path"] for x in data];must(len(names)==len(set(names)) and all(not n.startswith("/") and ".." not in pathlib.PurePosixPath(n).parts for n in names),"manifest paths")
 for x in data:must(int_is(x["bytes"]) and x["bytes"]>=0 and isinstance(x["sha256"],str) and len(x["sha256"])==64,"manifest pin")
 return data
def source_proof(raw,expected_manifest_sha):
 raw_manifest=safe_file(raw,"source-input-pins.json");eq(digest(raw_manifest),expected_manifest_sha,"independently pinned input manifest bytes")
 p=parse(raw_manifest);must(p["base"]==PARENT and p["tree"]==TREE and p["workflowBlob"]==WORKFLOW and p["qaRecoveryBuildBlob"]==RECOVERY_BUILD_BLOB and p["pushRef"]==PUSH_REF and p["pushRepo"]==PUSH_REPO,"exact QA source manifest")
 events=[parse(line) for line in safe_file(raw,"source-pins.jsonl").splitlines() if line.strip()]
 must(events and all(yes(x["matched"]) for x in events),"all actual source pin checks matched")
 def one(stage,file):
  found=[e for e in events if e["stage"]==stage and e["file"]==file]
  must(len(found)==1,"actual source pin missing/duplicate "+stage+" "+file);return found[0]
 seen=0
 for name,v in p["files"].items():
  e=one("qa-file",name);seen+=1
  must(e["actualSha256"]==e["expectedSha256"]==v["sha256"] and e["actualBytes"]==e["expectedBytes"]==v["bytes"] and yes(e["exists"]),"actual QA input pin "+name)
 pin=one("input-manifest","source-pins.json");seen+=1
 must(pin["actualSha256"]==digest(safe_file(raw,"source-input-pins.json")),"actual input manifest SHA")
 for kind,ov in p["overlays"].items():
  for stage,applied in (("candidate-archive",False),("overlay-applied",True),("overlay-reversed",False),("overlay-reapplied",True),("post-build",True),("post-build-reversed",False)):
   for entry in ov["pins"]:
    absent=not applied and entry["oldSHA256"] is None
    e=one(kind+"-"+stage,entry["path"] if absent else pathlib.PurePosixPath(entry["path"]).name);seen+=1
    if absent:must(yes(e["expectedAbsent"]) and no(e["exists"]),"QA hook remained after reverse")
    else:
     sha=entry["newSHA256" if applied else "oldSHA256"];size=entry["newBytes" if applied else "oldBytes"]
     must(e["actualSha256"]==e["expectedSha256"]==sha and e["actualBytes"]==e["expectedBytes"]==size,"exact source copy pin")
 must(seen==len(events),"extra/missing actual source pin events")
 return p


def parser_proof(raw,pins):
 p=read(raw,"powershell-parse-proof.json")
 must(p["schema"]=="pr273-powershell-parse-v1" and isinstance(p["version"],str) and
      p["version"].startswith("7.") and p["controlError"] is None,"actual PowerShell parser identity")
 names=["Test-SetupBoundary.ps1","Invoke-NativeBatch273Preflight.ps1","build.ps1","Test-DesktopInteraction.ps1","Invoke-NativeBatch273QA.ps1","Test-TrafficUiCase.ps1","Test-TypedRefreshUiCase.ps1"]
 if "Invoke-NativeBatch278Core.ps1" in pins["files"]:names.append("Invoke-NativeBatch278Core.ps1")
 if "Test-ReviewedProfileUiCase.Helpers.ps1" in pins["files"]:names.append("Test-ReviewedProfileUiCase.Helpers.ps1")
 if "Test-NodeQualityUiCase.Helpers.ps1" in pins["files"]:names.append("Test-NodeQualityUiCase.Helpers.ps1")
 if "Test-ProxyRecoveryUiCase.Helpers.ps1" in pins["files"]:names.append("Test-ProxyRecoveryUiCase.Helpers.ps1")
 if "Test-DomainRecoveryUiCase.Helpers.ps1" in pins["files"]:names.append("Test-DomainRecoveryUiCase.Helpers.ps1")
 if "Test-StartupNetworkUiCase.Helpers.ps1" in pins["files"]:names.append("Test-StartupNetworkUiCase.Helpers.ps1")
 must("Test-KnotLifecycleUiCase.Helpers.ps1" in pins["files"],"exact Knot helper manifest pin")
 names.append("Test-KnotLifecycleUiCase.Helpers.ps1")
 must("Test-ShareUiRedDiagnostic.Helpers.ps1" in pins["files"],"exact Share red diagnostic helper manifest pin")
 names.append("Test-ShareUiRedDiagnostic.Helpers.ps1")
 must("Test-ImportPasteFocus.Helpers.ps1" in pins["files"],"exact import focus helper manifest pin")
 names.append("Test-ImportPasteFocus.Helpers.ps1")
 must("Test-CameraPrivacyUiCase.Helpers.ps1" in pins["files"],"exact camera modal helper manifest pin")
 names.append("Test-CameraPrivacyUiCase.Helpers.ps1")
 must("Read-DiagnosticRankFresh.Helpers.ps1" in pins["files"],"exact isolated diagnostic helper manifest pin")
 names.append("Read-DiagnosticRankFresh.Helpers.ps1")
 names += ["Prepare-ReusedOrdinaryForContinuation.ps1","Invoke-NativeBatch278WithIpv6Seed.ps1"]
 eq([x["name"] for x in p["files"]],names,"actual exact parser source files")
 def counts(x,negative):
  n=x["errorCount"];must(int_is(n) and (n>0 if negative else n==0),"actual expected parser red/green")
  must(type(x["errors"]) is list and len(x["errors"])==min(n,16),"actual bounded parser error extent count")
  for e in x["errors"]:
   must(isinstance(e["id"],str) and e["id"] and isinstance(e["message"],str) and 0<len(e["message"])<=512 and
     isinstance(e["extent"],str) and len(e["extent"])<=96 and all(int_is(e[k]) and e[k]>=1 for k in ("startLine","startColumn","endLine","endColumn")) and
     (e["startLine"],e["startColumn"])<=(e["endLine"],e["endColumn"]),"actual bounded parser diagnostic coordinates")
 for x in p["files"]:
  counts(x,False)
  must(int_is(x["bytes"]) and 0<x["bytes"]<=256*1024 and isinstance(x["sha256"],str) and len(x["sha256"])==64 and all(c in "0123456789abcdef" for c in x["sha256"]),"actual parsed exact file pin shape")
  if x["name"]=="build.ps1":
   must(x["sha256"]==pins["qaRecoveryBuildSha256"] and x["bytes"]==pins["qaRecoveryBuildBytes"],"actual pinned recovery build parser source")
  if x["name"] in ("Invoke-NativeBatch273Preflight.ps1","Test-TrafficUiCase.ps1","Test-TypedRefreshUiCase.ps1","Invoke-NativeBatch278Core.ps1","Test-ReviewedProfileUiCase.Helpers.ps1","Test-NodeQualityUiCase.Helpers.ps1","Test-ProxyRecoveryUiCase.Helpers.ps1","Test-DomainRecoveryUiCase.Helpers.ps1","Test-StartupNetworkUiCase.Helpers.ps1","Test-KnotLifecycleUiCase.Helpers.ps1","Test-ShareUiRedDiagnostic.Helpers.ps1","Test-ImportPasteFocus.Helpers.ps1","Test-CameraPrivacyUiCase.Helpers.ps1","Read-DiagnosticRankFresh.Helpers.ps1","Prepare-ReusedOrdinaryForContinuation.ps1","Invoke-NativeBatch278WithIpv6Seed.ps1"):
   pin=pins["files"][x["name"]];must(x["sha256"]==pin["sha256"] and x["bytes"]==pin["bytes"],"actual pinned parser source")
 old=p["priorTraffic"];must(old["sha256"]=="128e9c53f0d93516d96e6b8d7a93861ecb544a947a2799e5241e4cc1b9b5f480" and int_is(old["bytes"]) and old["bytes"]==33110,"actual exact historical full traffic driver")
 counts(old,True);counts(p["oldLiteral"],True);counts(p["newLiteral"],False)
 must(yes(p["valueMatched"]) and p["valueSha256"]=="04644fb060548bd6404073976c19a1e37316c5d5f7e6e42b34a7d64ab6e713dd","actual corrected literal AST Unicode value")
 return {"version":p["version"],"files":len(p["files"]),"priorFullErrors":old["errorCount"],"oldLiteralErrors":p["oldLiteral"]["errorCount"],"newLiteralValueMatched":True}

def push_event(proof,head):
 want={"event":"push","runAttempt":1,"repository":PUSH_REPO,"ref":PUSH_REF,"before":PARENT,"after":head,
       "created":False,"deleted":False,"forced":False,"verified":True}
 must(type(proof) is dict and set(proof)==set(want),"exact early sanitized push event roster")
 must(isinstance(head,str) and len(head)==40 and all(c in "0123456789abcdef" for c in head),"actual checkout SHA shape")
 for k,v in want.items():
  must((proof[k] is v) if type(v) is bool else (int_is(proof[k]) and proof[k]==v) if type(v) is int else (type(proof[k]) is str and proof[k]==v),"exact reviewed push event field "+k)
def license_receipt(raw):
 p=read(raw,"license-preflight.json");b=safe_file(raw,"LICENSE-Mihomo.txt",64*1024)
 must(len(b)==LICENSE_BYTES and digest(b)==LICENSE_SHA and p["schema"]=="qa-pinned-mihomo-license-v1" and p["url"]==LICENSE_URL and
      p["upstreamRef"]=="MetaCubeX/mihomo v1.19.30" and p["upstreamBlob"]==p["checkoutBlob"]==LICENSE_BLOB and
      p["checkoutSha256"]==p["sha256"]==LICENSE_SHA and int_is(p["bytes"]) and p["bytes"]==LICENSE_BYTES and p["result"]=="PASS","exact upstream/checkout/early license bytes")
 attempts=p["attempts"]
 must(type(attempts) is list and 1<=len(attempts)<=3,"bounded exact license fetch attempts")
 for i,row in enumerate(attempts,1):
  must(type(row) is dict and set(row)=={"attempt","status"} and int_is(row["attempt"]) and row["attempt"]==i and int_is(row["status"]),"actual exact HTTP status/attempt schema")
 statuses=[row["status"] for row in attempts]
 if p["source"]=="official-url":must(statuses==[503]*(len(statuses)-1)+[200],"only 503 before official success")
 elif p["source"]=="verified-checkout-identical":must(statuses==[503,503,503],"fallback only after exact three transient failures")
 else:raise ValueError("unknown exact license source")
 return {"source":p["source"],"statuses":statuses,"sha256":LICENSE_SHA,"bytes":LICENSE_BYTES}
def live_trace_share_proof(m,driver_sha):
 want={'schema': 'qa-live-trace-share-v1', 'oldReaderBlocksWriter': 32, 'oldWriterBlocksReadAllBytes': 32, 'secondWriterBlocked': 32, 'firstBytes': 55, 'firstSha256': '493c95eccbfe126d062a7a34671b6697163d20d6ac4f824eed5d753b52b9c6cc', 'firstEvents': 1, 'finalBytes': 109, 'finalSha256': '8cf91fe7e077ee9184e8ac84227c8d4490df17a600bf2ad01c057f68eda51a2b', 'finalEvents': 2, 'writerWhileReaderHeld': True, 'readerWhileWriterHeld': True, 'invalid': [{'name': 'incomplete', 'rejected': True}, {'name': 'malformed', 'rejected': True}, {'name': 'invalid-utf8', 'rejected': True}, {'name': 'empty-line', 'rejected': True}, {'name': 'non-object', 'rejected': True}, {'name': 'oversized', 'rejected': True}, {'name': 'empty', 'rejected': True}], 'fixtureRemoved': True, 'result': 'PASS', 'errorType': None, 'hresult': None}
 want["typedDriverSha256"]=driver_sha
 p=m["liveTraceShare"]
 must(type(p) is dict and set(p)==set(want),"actual exact live trace sharing proof roster")
 for k,v in want.items():
  if k=="invalid":
   must(type(p[k]) is list and len(p[k])==len(v),"actual exact live trace negative roster")
   for got,expected in zip(p[k],v):
    must(type(got) is dict and set(got)==set(expected) and got["name"]==expected["name"] and got["rejected"] is True,"actual trace negative result")
  else:must(type(p[k]) is type(v) and p[k]==v,"actual live trace sharing field "+k)
 return p
def early_preflight(raw,parser):
 p=read(raw,"early-preflight.json");m=read(raw,"managed-void-cleanup-control.json")
 must(p["schema"]=="pr273-early-preflight-push-v1" and p["result"]=="PASS" and p["parent"]==PARENT and p["tree"]==TREE and
  isinstance(p["head"],str) and len(p["head"])==40 and all(c in "0123456789abcdef" for c in p["head"]) and
  p["powershell"]==parser["version"]==m["powershell"] and int_is(p["elapsedMs"]) and p["elapsedMs"]>=0,"actual early exact source/managed preflight")
 push_event(p["pushEvent"],p["head"])
 lic=license_receipt(raw)
 must(p["licenseReceiptSha256"]==digest(safe_file(raw,"license-preflight.json")) and p["licenseSha256"]==LICENSE_SHA,"actual early bound license receipt/bytes")
 must(p["parserSha256"]==digest(safe_file(raw,"powershell-parse-proof.json")) and p["managedSha256"]==digest(safe_file(raw,"managed-void-cleanup-control.json")),"actual transferred early evidence hashes")
 must(m["schema"]=="batch-a-managed-void-cleanup-v1" and len(m["controls"])==2,"actual managed preflight roster")
 for row,good in zip(m["controls"],(True,False)):
  want={"expectSuccess":good,"returned":good,"caught":not good,"expectedException":not good,"continued":True}
  must(set(row)==set(want) and all(row[k] is v for k,v in want.items()),"actual managed positive/negative cleanup proof")
 drivers=[x for x in read(raw,"powershell-parse-proof.json")["files"] if x["name"]=="Test-TypedRefreshUiCase.ps1"]
 must(len(drivers)==1,"actual exact typed driver parser roster")
 live=live_trace_share_proof(m,drivers[0]["sha256"])
 return {"version":p["powershell"],"elapsedMs":p["elapsedMs"],"head":p["head"],"pushEvent":p["pushEvent"],"license":lic,"liveTraceShare":live,"result":"PASS"}
NEW_CORE_NAMES={
 "Weave.Windows.Core.Tests.TelemetryTests.SessionTotalsScaleByBinaryUnitWithoutOversizedValues",
 "Weave.Windows.Core.Tests.TelemetryTests.SessionTotalTooltipRetainsExactCounterBytes",
}
def core_identity(actual,expected,result_count):
 must(len(expected)==796 and len(actual)==result_count==798 and len({v[0] for v in actual.values()})==798 and all(isinstance(v[0],str) and v[0] and v[1]=="Passed" for v in actual.values()),"actual Core identity/outcome")
 must(set(actual)-set(expected)==NEW_CORE_NAMES and set(expected)<=set(actual),"exact two new Core identities")
 eq({k:actual[k] for k in expected},expected,"all prior actual PR273 Core names and IDs")
def core_identity_278(actual,expected,result_count):
 must(type(expected) is dict and len(expected)==1594 and len(actual)==result_count==1594 and len({v[0] for v in actual.values()})==1594,"actual 1594 unique ordinary Core identities")
 must(all(type(v) is list and len(v)==2 and isinstance(v[0],str) and len(v[0])==36 and v[1]=="Passed" for v in actual.values()),"all actual ordinary Core bodies passed")
 eq(actual,expected,"actual exact official previous919 plus675 conditional identities")
ADMISSION_CORRECTION_NAMES={
 "Weave.Windows.Core.Tests.DiagnosticAdmissionCancellationTests.AlreadyCancelledRunEntersNeitherIpNorWebsiteTransport",
 "Weave.Windows.Core.Tests.DiagnosticAdmissionCancellationTests.CancellingAtSlotReleaseNeverEntersQueuedTransport",
}
def core_identity_279_admission(actual,expected,previous1594,correction,result_count):
 must(type(actual) is dict and type(expected) is dict and len(actual)==len(expected)==result_count==1596 and len({v[0] for v in actual.values()})==1596,"actual 1596 unique ordinary Core identities")
 must(type(previous1594) is dict and len(previous1594)==1594 and type(correction) is dict and set(correction)==ADMISSION_CORRECTION_NAMES,"exact 1594 retained and two admission identities")
 must(set(expected)-set(previous1594)==set(correction) and set(previous1594)<=set(expected),"exact previous1594 plus two admission identities")
 eq({k:expected[k] for k in previous1594},previous1594,"all 1594 historical expected identities")
 eq({k:expected[k] for k in correction},correction,"actual new two pinned identities")
 core_identity_278({k:actual[k] for k in previous1594},previous1594,1594)
 must(all(type(v) is list and len(v)==2 and isinstance(v[0],str) and len(v[0])==36 and v[1]=="Passed" for v in actual.values()),"all actual ordinary Core bodies passed")
 eq(actual,expected,"all actual 1596 exact IDs and outcomes")
def strict_current_core_trx(t,count):
 import uuid
 rs=t.findall('.//{*}UnitTestResult');ds=t.findall('.//{*}UnitTest');es=t.findall('.//{*}TestEntry')
 must(type(count)is int and count>0 and len(rs)==len(ds)==len(es)==count,'strict actual Core TRX result/definition/entry cardinality')
 summary=t.findall('.//{*}ResultSummary');counters=t.findall('.//{*}Counters')
 zeros=('failed','error','timeout','aborted','inconclusive','passedButRunAborted','notRunnable','notExecuted','disconnected','warning','completed','inProgress','pending')
 must(len(summary)==len(counters)==1 and summary[0].get('outcome')=='Completed' and counters[0].attrib=={**{k:str(count)for k in ('total','executed','passed')},**{k:'0'for k in zeros}},'strict actual Core TRX all passed counters')
 result={v.get('testId'):v for v in rs};defs={v.get('id'):v for v in ds};entries={v.get('testId'):v for v in es}
 must(len(result)==len(defs)==len(entries)==count and result.keys()==defs.keys()==entries.keys(),'strict actual Core TRX unique three-table identities')
 actual={};executions=set()
 for ident,r in result.items():
  d,e=defs[ident],entries[ident];ex=r.get('executionId');name=r.get('testName');method=d.find('{*}TestMethod');execution=d.find('{*}Execution')
  must(type(ident)is str and type(ex)is str and str(uuid.UUID(ident))==ident and str(uuid.UUID(ex))==ex and ex not in executions and type(name)is str and name not in actual,'strict actual Core TRX unique UUID/execution/name')
  must(execution is not None and type(e.get('testListId'))is str and d.get('name')==name and execution.get('id')==e.get('executionId')==ex and e.get('testListId')==r.get('testListId'),'strict actual Core TRX joined execution/name/list')
  must(method is not None and all(type(method.get(k))is str for k in ('className','name','codeBase')) and type(d.get('storage'))is str and name.startswith(method.get('className')+'.'+method.get('name')) and method.get('codeBase').lower()==d.get('storage').lower() and method.get('codeBase').lower().endswith('weave.windows.core.tests.dll') and r.get('outcome')=='Passed','strict actual Core TRX method/class/assembly/outcome')
  executions.add(ex);actual[name]=[ident,r.get('outcome')]
 return actual
def core_identity_279_navigation(actual,expected,previous1596,changes,previous1594,correction,count):
 must(type(count)is int and type(actual)is dict and type(expected)is dict and len(actual)==len(expected)==count==1614 and len({x[0]for x in actual.values()})==1614,'actual 1614 unique ordinary Core identities')
 must(type(previous1596)is dict and len(previous1596)==1596 and type(changes)is dict and len(changes)==18 and all(type(n)is str and '.PageVisitMemoryTests.' in n for n in changes)and set(changes).isdisjoint(previous1596),'exact 18 navigation additions, no prior change')
 must(set(expected)==set(previous1596)|set(changes),'exact old1596 plus18 new identities')
 eq({k:expected[k]for k in previous1596},previous1596,'all previous1596 exact retained IDs')
 eq({k:expected[k]for k in changes},changes,'exact new navigation IDs')
 core_identity_279_admission({k:actual[k]for k in previous1596},previous1596,previous1594,correction,1596)
 must(all(type(v)is list and len(v)==2 and type(v[0])is str and len(v[0])==36 and v[1]=='Passed'for v in actual.values()),'all actual 1614 ordinary tests pass')
 eq(actual,expected,'exact all current official core test identities/outcomes')
def core_identity_053_debug(actual,expected,prior1614,changes,prior1596,nav18,prior1594,correction,count):
 must(type(count)is int and type(actual)is dict and type(expected)is dict and len(actual)==len(expected)==count==1679 and len({x[0]for x in actual.values()})==1679,'actual 1679 unique ordinary Core identities')
 must(type(prior1614)is dict and len(prior1614)==1614 and type(changes)is dict and len(changes)==65 and set(changes).isdisjoint(prior1614),'exact 65 reviewed debug additions and prior1614')
 must(set(expected)==set(prior1614)|set(changes),'exact old1614+65 new identities')
 eq({k:expected[k]for k in prior1614},prior1614,'all previous1614 exact retained IDs')
 eq({k:expected[k]for k in changes},changes,'exact debug additions')
 core_identity_279_navigation({k:actual[k]for k in prior1614},prior1614,prior1596,nav18,prior1594,correction,1614)
 must(all(type(v)is list and len(v)==2 and type(v[0])is str and len(v[0])==36 and v[1]=='Passed'for v in actual.values()),'all actual 1679 ordinary tests pass')
 eq(actual,expected,'exact all current official core test identities/outcomes')
def core_identity_054_perf(actual,expected,prior1679,perf17,prior1614,debug65,prior1596,nav18,prior1594,correction,count):
 must(type(count)is int and type(actual)is dict and type(expected)is dict and len(actual)==len(expected)==count==1696 and len({x[0]for x in actual.values()})==1696,'actual 1696 unique ordinary Core identities')
 must(type(prior1679)is dict and len(prior1679)==1679 and type(perf17)is dict and len(perf17)==17 and set(perf17).isdisjoint(prior1679),'exact 17 measured perf additions and prior1679')
 must(set(expected)==set(prior1679)|set(perf17),'exact old1679 plus17 new identities')
 eq({k:expected[k]for k in prior1679},prior1679,'all previous1679 exact identities retained')
 eq({k:expected[k]for k in perf17},perf17,'exact 17 new performance identities')
 core_identity_053_debug({k:actual[k]for k in prior1679},prior1679,prior1614,debug65,prior1596,nav18,prior1594,correction,1679)
 must(all(type(v)is list and len(v)==2 and type(v[0])is str and len(v[0])==36 and v[1]=='Passed'for v in actual.values()),'all current actual1696 passed')
 eq(actual,expected,'exact official all 1696 identities/outcomes')
def core_identity_055_feature(actual,expected,prior1696,feature288,prior1679,perf17,prior1614,debug65,prior1596,nav18,prior1594,correction,count):
 must(type(count)is int and type(actual)is dict and type(expected)is dict and len(actual)==len(expected)==count==1984 and len({x[0]for x in actual.values()})==1984,'actual 1984 unique ordinary Core identities')
 must(type(prior1696)is dict and type(feature288)is dict and len(prior1696)==1696 and len(feature288)==288 and set(prior1696).isdisjoint(feature288),'exact prior1696 and 288 distinct feature additions')
 core_identity_054_perf(prior1696,prior1696,prior1679,perf17,prior1614,debug65,prior1596,nav18,prior1594,correction,1696)
 must(set(actual)==set(prior1696)|set(feature288) and all(actual[k]==v for k,v in prior1696.items()) and all(actual[k]==v for k,v in feature288.items()),'all former1696 and exact288 feature identities retained')
 must(all(type(v)is list and len(v)==2 and type(v[0])is str and len(v[0])==36 and v[1]=='Passed'for v in actual.values()),'all current actual1984 passed')
 eq(actual,expected,'exact official all 1984 identities/outcomes')

def check_ipc_signals(root,expected):
 import base64
 a=read(root,"ipc-signals.json",16384)
 must(type(a) is dict and set(a)=={"rows","pending"} and type(a["rows"]) is list and a["pending"]==[],"completed IPC signal publication")
 seen={}
 for row in a["rows"]:
  must(type(row) is dict and set(row)=={"name","bytes","sha256","base64"} and type(row["name"]) is str and row["name"] in expected and row["name"] not in seen and
       int_is(row["bytes"]) and 0<row["bytes"]<=128 and type(row["base64"]) is str and type(row["sha256"]) is str,"exact bounded unique synthetic signal")
  b=base64.b64decode(row["base64"],validate=True)
  must(base64.b64encode(b).decode("ascii")==row["base64"] and len(b)==row["bytes"] and digest(b)==row["sha256"] and b==expected[row["name"]],"exact published synthetic signal bytes/token")
  seen[row["name"]]=b
 must(set(seen)==set(expected),"exact completed IPC signal roster")
 return len(seen)

def traffic_ipc_expected(root,mode):
 expected={"viewport-ready.ack":b"viewport-ready"}
 stages=stages_for(mode)
 for name,*_ in stages:
  a=read(root,"app-capture-"+name+".json")
  must(int_is(a["generation"]) and int_is(a["requested"]),"exact IPC stage generation/request")
  expected["capture-"+name+".viewport-request"]=f"viewport-measure:{name}:{a['generation']}:{a['requested']}".encode("utf-8")
  expected["capture-"+name+".ack"]=b"capture-complete"
  if name=="rate-positive":
   expected["rate-hover-"+name+".request"]=b"hover:"+expected["capture-"+name+".viewport-request"]
   delivery=read(root,"rate-hover-delivery.json");expected["rate-hover-ready-"+name+".request"]=delivery["readyRequest"].encode("ascii")
 return expected

def verify_current_ordinary_reuse(raw,pins,before,current_head):
 s=read(pathlib.Path(__file__).resolve().parent,"official-ordinary-seal.json")
 sbytes=safe_file(pathlib.Path(__file__).resolve().parent,"official-ordinary-seal.json")
 must(digest(sbytes)==pins["actual055OrdinarySeal"] and s["head"]==PARENT and s["tree"]==TREE and yes(s["allOrdinaryStepsSuccessful"]) and yes(s["actualCore1987"]) and s["ordinarySdkSelected"] is None and s["ordinarySdkInstalled"]=="10.0.405" and yes(s["ordinaryRootGlobalJsonAbsent"]) and s["actualPortableAndServiceRuntimeTfm"]=="net10.0","actual exact independent current ordinary seal")
 payload=read(pathlib.Path(__file__).resolve().parent,"current-055-ordinary-before.json")
 must(len(before)==len(payload)==s["ordinaryFiles"]==737 and len({x["path"]for x in before})==737 and {x["path"]:(x["bytes"],x["sha256"])for x in before}=={x["path"]:(x["bytes"],x["sha256"])for x in payload} and sum(x["bytes"]for x in before)==s["ordinaryTotalBytes"],"all actual shared ordinary publication bytes match exact official product")
 must(digest(safe_file(pathlib.Path(__file__).resolve().parent,"current-055-ordinary-before.json"))==s["ordinaryManifestSHA256"],"exact pinned official ordinary manifest")
 arts={x["name"]:x for x in s["ordinaryArtifacts"]};must(len(arts)==8 and len(s["ordinaryArtifacts"])==8,"all original current official artifact receipts")
 x=arts["Weave-Windows-x64-test"]
 f=read(raw,"current-ordinary-reuse.json")
 must(f=={"schema":"weave-native60-current-ordinary-reuse-055-v1","head":current_head,"parent":PARENT,"run":f["run"],"role":"Build","ordinaryRun":s["runId"],"ordinaryHead":PARENT,"portableArtifactId":x["id"],"portableArtifactBytes":x["bytes"],"portableArtifactSHA256":x["sha256"],"ordinaryManifestSHA256":s["ordinaryManifestSHA256"],"ordinaryFiles":737,"ordinaryTotalBytes":s["ordinaryTotalBytes"],"everyFileMatched":True,"coreSHA256":"cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6","ordinaryCoreTRX":s["coreTrxSHA256"],"ordinarySdkInstalled":"10.0.405","ordinarySdkSelected":None,"nativeBuilderSdk":f["nativeBuilderSdk"],"nativeSdkProbeSHA256":f["nativeSdkProbeSHA256"],"sealSHA256":digest(sbytes),"trackedSourceUnchanged":True,"noOrdinaryBuild":True,"dependencyRestoreExit0":True,"directDependencies":{"microsoft.net.test.sdk":"17.12.0","xunit":"2.9.3","xunit.runner.visualstudio":"3.0.0"}},"exact current ordinary raw reuse, originally missing dependencies restored and unchanged source receipt")
 must(all(f[k] is True for k in ("everyFileMatched","trackedSourceUnchanged","noOrdinaryBuild","dependencyRestoreExit0")) and all(type(f[k])is int for k in ("ordinaryRun","portableArtifactId","portableArtifactBytes","ordinaryFiles","ordinaryTotalBytes")),"strict reuse receipt boolean and integer types")
 import re
 must(type(f["run"])is str and re.fullmatch(r"[1-9][0-9]{0,19}",f["run"]) and type(f["nativeBuilderSdk"])is str and re.fullmatch(r"[1-9][0-9]\.(?:0|[1-9][0-9]?)\.[1-9][0-9]{2}",f["nativeBuilderSdk"]) and isinstance(f["nativeSdkProbeSHA256"],str) and re.fullmatch("[0-9a-f]{64}",f["nativeSdkProbeSHA256"]),"actual current native SDK observation (not ordinary selected SDK)")
 return f

def main(raw,expected_core,expected_manifest_sha,sharded=False):
 must(len(PARENT)==40 and all(c in "0123456789abcdef" for c in PARENT),"unbound future product: native receipt forbidden until actual rebind")
 must(raw.is_dir() and not raw.is_symlink(),"raw input root")
 roster=load_roster(sys.modules[__name__])
 all_cases=list(TRAFFIC)+list(TYPED)+list(roster)
 matrix=read(raw,"case-matrix.json");must(matrix["expected"]==all_cases,"exact case matrix")
 rows=matrix["entries"];must(len(rows)==60 and matrix["passed"]==60 and {x["name"] for x in rows}==set(all_cases) and all(x["status"]=="passed" for x in rows),"case matrix incomplete/red")
 before=manifest(raw/"ordinary-before.json");after=manifest(raw/"ordinary-after.json");eq(before,after,"ordinary publication bytes changed")
 packaged=[x for x in before if x["path"]=="LICENSE-Mihomo.txt"]
 must(len(packaged)==1 and packaged[0]["sha256"]==LICENSE_SHA and int_is(packaged[0]["bytes"]) and packaged[0]["bytes"]==LICENSE_BYTES,"actual packaged exact Mihomo license bytes")
 inputPins=source_proof(raw,expected_manifest_sha)
 must(yes(inputPins["modernReady"]),"consolidated modern native scope not source-ready")
 for name in ("extended-raw-roster.json","verify_extended_native.py","verify_status_layout.py","verify_network_settings.py","verify_knot_lifecycle.py","verify_recheck.py","verify_diagnostics.py","verify_route_editor.py","verify_features.py","verify_proxy_recovery.py","verify_domain_recovery.py","verify_startup_network.py","expected-core-919.json","expected-core-968.json","expected-core-1144.json","expected-core-1594.json","expected-core-1596.json","expected-core-1614.json","expected-core-1679.json","debug-core-additions-65.json","expected-core-1987.json","expected-core-1984.json","repair-core-additions-3.json","feature-core-additions-288.json","expected-core-1696.json","perf-core-additions-17.json","modern-required-roster.json"):
  pinned=inputPins["files"][name];current=safe_file(pathlib.Path(__file__).resolve().parent,name)
  must(digest(current)==pinned["sha256"] and len(current)==pinned["bytes"],"exact used extended gate source "+name)
 if sharded:
  import native_shard_join
  timing=native_shard_join.check_joined_timing(raw,all_cases,TRAFFIC,roster,sys.modules[__name__],inputPins)
 else:
  timing=check_actual_timing(raw,all_cases,TRAFFIC,roster,sys.modules[__name__])
 parser=parser_proof(raw,inputPins)
 early=early_preflight(raw,parser)
 reuse=verify_current_ordinary_reuse(raw,inputPins,before,early["head"])
 qapins=read(raw,"qa-build-pins.json");ordinary=[x["sha256"] for x in before if x["path"]=="Weave.Windows.dll"];must(len(ordinary)==1,"ordinary DLL absent")
 must(set(qapins)=={"traffic","typed"} and all(v["dll"]!=ordinary[0] for v in qapins.values()) and qapins["traffic"]["dll"]!=qapins["typed"]["dll"],"separate ordinary/QA binary identities")
 for kind,v in qapins.items():
  qb=manifest(raw/(kind+"-publish-before.json"));qa=manifest(raw/(kind+"-publish-after.json"));eq(qb,qa,"actual QA publish remained unchanged")
  must(v["manifest"]==digest(safe_file(raw,kind+"-publish-before.json",16*MAX_JSON)) and v["patch"]==inputPins["files"][kind+"-overlay.patch"]["sha256"],"QA manifest/patch provenance")
  hashes={x["path"]:x["sha256"] for x in qb}
  must(hashes["Weave.Windows.dll"]==v["dll"] and hashes["Weave.Windows.exe"]==v["exe"] and not any(n.endswith(("mihomo.exe","Weave.Core.Service.exe")) for n in hashes),"exact separate QA DLL/EXE and no real core/service runtime")
 core=safe_file(raw,"ordinary-core-tests.trx",8*MAX_JSON);t=ET.fromstring(core);results=t.findall(".//{*}UnitTestResult")
 expected=read(expected_core.parent,expected_core.name)
 expected_pin=inputPins["files"]["expected-core-1987.json"]
 must(expected_core.name=="expected-core-1987.json" and digest(safe_file(expected_core.parent,expected_core.name))==expected_pin["sha256"],"exact actual 1987 ledger")
 official=inputPins.get("actualCurrentOrdinaryCore1987")
 must(type(official)is dict and official.get("head")==PARENT and official.get("actual1987UniqueAllPassed")is True and official.get("strictResultDefinitionEntryJoin")is True and type(official.get("executionCount"))is int and official["executionCount"]==1987 and official.get("expectedRosterSHA256")==expected_pin["sha256"] and official.get("trxSHA256")==digest(core) and inputPins.get("conditional1987Only")is False,"actual official 1987 identity gate mandatory")
 prior1614=read(pathlib.Path(__file__).resolve().parent,"expected-core-1614.json")
 debug65=read(pathlib.Path(__file__).resolve().parent,"debug-core-additions-65.json")
 prior1596=read(pathlib.Path(__file__).resolve().parent,"expected-core-1596.json")
 prior1594=read(pathlib.Path(__file__).resolve().parent,"expected-core-1594.json")
 previous=read(pathlib.Path(__file__).resolve().parent,"expected-core-1144.json")
 must(len(previous)==1144 and all(prior1594[k]==v for k,v in previous.items()) and len(set(prior1594)-set(previous))==450,"exact actual preceding #279 Core identities plus450")
 prior=read(pathlib.Path(__file__).resolve().parent,"expected-core-919.json")
 must(len(prior)==919 and set(prior)<=set(prior1594) and all(prior1594[k]==v for k,v in prior.items()) and
      set(prior1594)-set(prior)==set(inputPins["integratedCoreFacts"]) and len(inputPins["integratedCoreFacts"])==675,"exact old 919 plus 675 integrated IDs")
 prior1679=read(pathlib.Path(__file__).resolve().parent,"expected-core-1679.json")
 perf17=read(pathlib.Path(__file__).resolve().parent,"perf-core-additions-17.json")
 actual=strict_current_core_trx(t,1987)
 prior1696=read(pathlib.Path(__file__).resolve().parent,"expected-core-1696.json")
 feature288=read(pathlib.Path(__file__).resolve().parent,"feature-core-additions-288.json")
 prior1984=read(pathlib.Path(__file__).resolve().parent,"expected-core-1984.json")
 repair3=read(pathlib.Path(__file__).resolve().parent,"repair-core-additions-3.json")
 must(len(prior1984)==1984 and len(repair3)==3 and set(prior1984).isdisjoint(repair3) and set(actual)==set(prior1984)|set(repair3) and all(actual[k]==v for k,v in repair3.items()),"exact old1984 + 3 independent actual recursive-key security cases")
 core_identity_055_feature({k:actual[k]for k in prior1984},prior1984,prior1696,feature288,prior1679,perf17,prior1614,debug65,prior1596,inputPins["navigationRestoreCoreFacts"],prior1594,inputPins["diagnosticAdmissionCorrectionCoreFacts"],1984)
 eq(actual,expected,"all exact current1987 ordinary Core IDs/outcomes")
 checks={};typed={}
 for case in all_cases:
  c=raw/case;driver=read(raw,case+"-driver.owned-process.json");app=read(c,"app-process-final.json");pid=jobproof(app,driver)
  must(not list(c.glob("red-*")) and not (c/"typed-viewport-diagnostic.json").exists(),"red GUI/viewport diagnostic cannot be credited as passed case")
  must(safe_file(c,"case-exit.txt",65536).decode("utf-8").startswith("PASS:"),"missing complete actual driver proof")
  trName="traffic-native-trace.jsonl" if case in TRAFFIC else "typed-refresh-native-trace.jsonl"
  proof=read(c,"parent-case-proof.json");trace_bytes=safe_file(c,trName)
  must(proof["case"]==case and yes(proof["normalDrainVerified"]) and yes(proof["canonicalTraceMatched"]) and proof["canonicalTraceSHA256"]==digest(trace_bytes) and proof["sourceTraceSHA256"]==digest(trace_bytes) and proof["traceBytes"]==len(trace_bytes),"parent independently verified canonical raw case trace")
  if case in TRAFFIC:
   loc,layout,mode,theme=TRAFFIC[case];eq(app["mode"],mode,"driver mode");eq(app["locale"],loc,"driver locale")
   checks[case]=check_traffic(c,case,pid,loc,layout,mode,theme)
   check_ipc_signals(c,traffic_ipc_expected(c,mode))
  elif case in roster:
   mode,loc,layout,theme=EXACT_SPECS[case];eq(app["mode"],mode,"driver mode");eq(app["locale"],loc,"driver locale")
   checks[case]=check_extended(c,case,pid,sys.modules[__name__],roster)
  else:
   mode,loc,n=TYPED[case];eq(app["mode"],mode,"driver mode");eq(app["locale"],loc,"driver locale")
   if mode=="share-lifecycle":checks[case]=check_share(c,case,pid,loc)
   else:typed[case]=check_typed(c,case,pid,mode,loc,n);checks[case]=typed[case][3]
   check_ipc_signals(c,{"viewport-ready.ack":b"viewport-ready"})
 for source in ("selected-all","cancel","observer"):
  origin=typed["typed-"+source];reopen=typed["typed-reopen-"+source]
  proof=read(raw/("typed-reopen-"+source),"reopen-parent-proof.json")
  must(proof["sourceCase"]=="typed-"+source and proof["sourceMode"]==source and proof["targetCase"]=="typed-reopen-"+source and yes(proof["normalDrainVerified"]),"actual predecessor parent binding")
  sourceRoot=raw/("typed-"+source)
  eq(proof["postCloseSHA256"],digest(safe_file(sourceRoot,"post-close-durable-hashes.json")),"actual predecessor post-close receipt digest")
  eq(proof["appFinalSHA256"],digest(safe_file(sourceRoot,"app-process-final.json")),"actual predecessor app drain digest")
  eq(proof["driverSHA256"],digest(safe_file(raw,"typed-"+source+"-driver.owned-process.json")),"actual predecessor driver drain digest")
  eq(reopen[0]["durable"]["hashes"],origin[2]["hashes"],"actual fresh process copied exact post-close encrypted bytes "+source)
  for name,r in records(origin[1],"durable").items():eq(durable_identity(records(reopen[0],"durable")[name]),durable_identity(r),"actual fresh reopened full durable identity")
  eq(reopen[0]["durable"]["routes"],origin[1]["durable"]["routes"],"actual fresh reopened routes")
  good=records(reopen[0],"durable")["QA Good"]
  must(len(good["nodes"])==3 and yes(reopen[0]["view"]["usable"]) and no(reopen[0]["view"]["requiresReopen"]),"fresh process library readiness")
  # App V2 must expose decrypted synthetic prefs, not only changed ciphertext.
  pref=reopen[0]["durable"]["preferences"];must(pref["nodeId"]==good["nodes"][0]["Id"] and pref["chainNodeId"]==good["nodes"][1]["Id"] and pref["subscriptionId"]==good["Id"] and pref["chainSubscriptionId"]==good["Id"],"actual reopened synthetic fixed and chain preferences")
  v=reopen[0]["view"];must(v["selected"]==pref["subscriptionId"] and v["fixedNode"]==pref["nodeId"] and v["chainSubscription"]==pref["chainSubscriptionId"] and v["chainNode"]==pref["chainNodeId"],"actual fresh controls match decoded preferences")
 # Strict no upload of any data roots/ciphertext. Only approved source,
 # logs, actual raw semantic receipts/checkpoints and screenshots.
 for f in raw.rglob("*"):
  must(not f.is_symlink() and not (f.is_file() and f.name in FILES),"unexpected raw/ciphertext evidence file")
 pins={}
 for name in ["case-matrix.json","ordinary-before.json","ordinary-after.json","source-input-pins.json","source-pins.jsonl","powershell-parse-proof.json","managed-void-cleanup-control.json","license-preflight.json","LICENSE-Mihomo.txt","early-preflight.json","qa-build-pins.json",
              "traffic-publish-before.json","traffic-publish-after.json","typed-publish-before.json","typed-publish-after.json","ordinary-core-tests.trx","qa-timing-before-aggregate.json"]:
  b=safe_file(raw,name,16*MAX_JSON);pins[name]={"bytes":len(b),"sha256":digest(b)}
 if sharded:
  for name in native_shard_join.joined_pin_names():
   b=safe_file(raw,name,16*MAX_JSON);pins[name]={"bytes":len(b),"sha256":digest(b)}
 for case in all_cases:
  for f in sorted((raw/case).iterdir()):
   must(f.is_file() and not f.is_symlink(),"unexpected case artifact")
   name=str(f.relative_to(raw)).replace("\\","/");b=safe_file(raw,name,MAX_PNG);pins[name]={"bytes":len(b),"sha256":digest(b)}
  for suffix in ("owned-process.json","stdout.txt","stderr.txt"):
   name=case+"-driver."+suffix;f=raw/name;must(f.is_file() and not f.is_symlink(),"actual bounded driver stream missing")
   b=f.read_bytes();must(len(b)<=MAX_JSON,"driver stream bound");pins[name]={"bytes":len(b),"sha256":digest(b)}
 receipt={"schema":"pr273-native-qa-v1","parent":PARENT,"tree":TREE,"cases":checks,"core":1987,"actualTiming":timing,"currentOrdinaryReuse":reuse,"parserPreflight":parser,"earlyPreflight":early,"ordinaryDLL":ordinary[0],"qaBuilds":qapins,"artifactPins":pins,"scope":"Actual structural raw checks; independent optical screenshots/tooltip binding, no real external network or release acceptance."}
 return receipt

def self_test(selftest_license):
 # Pure helper negative controls only; never native output.
 m=Evidence();must(m.apply(1,None,True) is None,"no rate integration");must(m.apply(1,(0,0),True)==0,"genuine zero")
 must(m.apply(1,(3*MIB,3*MIB),True)==6*MIB,"pair");must(m.apply(1,(MIB,8*MIB),True) is None,"rising sum component regression");must(m.apply(1,(10*MIB,10*MIB),True) is None,"latch")
 must(m.apply(2,(0,0),True)==0,"same-valued new reference");must(m.apply(2,None,True) is None,"missing after known");must(m.apply(3,(MAX_I64,1),True)==MAX_I64,"saturating pair")
 for v in (b'{"x":1,"x":2}',b'{"x":NaN}',b'{"x":"\xff"}'):
  try:parse(v)
  except (ValueError,UnicodeError):pass
  else:raise AssertionError("invalid JSON accepted")
 # Build only a synthetic logic trace, never an asserted native artifact.
 events=[]
 def add(kind,value=None):events.append({"kind":kind,"tick":len(events)+1,"value":value})
 add("initial-system-proxy-recover-skipped");add("sampler-started",{"generation":1})
 frames=[(9*MIB,7*MIB,None,None),(0,0,{"Download":0,"Upload":0},0),(1,1,{"Download":MIB,"Upload":2*MIB},3*MIB)]
 for id,(down,up,pair,shown) in enumerate(frames,1):
  add("read-start",{"id":id,"generation":1,"endpoint":1})
  add("read-returned",{"id":id,"generation":1,"endpoint":1,"Down":down,"Up":up,"Totals":pair})
  add("updated-dispatched",{"requestId":id,"generation":1,"endpoint":1,"Down":down,"Up":up,"Totals":pair,"shownTotal":shown,
      "preGeneration":1,"postGeneration":1,"passed":True,"preSessionMatches":True,"preModelMatches":True})
 add("read-start",{"id":4,"generation":1,"endpoint":1});add("read-cancelled",{"id":4,"generation":1,"endpoint":1,"callerTokenCancelled":True})
 add("sampler-ended",{"generation":1});add("disconnect-system-proxy-recover-skipped")
 r={"requested":4,"dispatched":3,"accepted":3,"rejected":0,"forbiddenRealCalls":0,"traceFailures":0,"samplersDrained":True,"disconnectCleared":True}
 must(traffic_trace(events,r,"localization")["accepted"]==3,"synthetic valid trace control")
 import copy
 mutations=[(4,"shownTotal",1),(4,"passed",False),(4,"preGeneration",0),(4,"preModelMatches",False),(4,"requestId",2),(7,"shownTotal",None),(12,"callerTokenCancelled",False)]
 for index,key,value in mutations:
  bad=copy.deepcopy(events);bad[index]["value"][key]=value
  try:traffic_trace(bad,r,"localization")
  except ValueError:pass
  else:raise AssertionError("bad synthetic trace accepted "+str((index,key)))
 # Synthetic source-pin producer/verifier contract, exact positive and three
 # negative absence/duplicate controls. No actual repo/build/native evidence.
 import tempfile
 with tempfile.TemporaryDirectory(prefix="weave-source-proof-pure-") as tmp:
  root=pathlib.Path(tmp)
  manifest={"base":PARENT,"tree":TREE,"workflowBlob":WORKFLOW,"qaRecoveryBuildBlob":RECOVERY_BUILD_BLOB,"pushRef":PUSH_REF,"pushRepo":PUSH_REPO,"files":{"fixture.ps1":{"sha256":"1"*64,"bytes":5}},
            "overlays":{"traffic":{"pins":[{"path":"windows/src/FakeTraffic.cs","oldSHA256":None,"oldBytes":None,"newSHA256":"2"*64,"newBytes":6}]},
                        "typed":{"pins":[{"path":"windows/src/FakeTyped.cs","oldSHA256":None,"oldBytes":None,"newSHA256":"3"*64,"newBytes":7}]}}}
  m=(root/"source-input-pins.json");m.write_text(json.dumps(manifest),encoding="utf-8")
  rows=[{"stage":"input-manifest","file":"source-pins.json","matched":True,"exists":True,"actualSha256":digest(m.read_bytes())},
    {"stage":"qa-file","file":"fixture.ps1","matched":True,"exists":True,"actualSha256":"1"*64,"expectedSha256":"1"*64,"actualBytes":5,"expectedBytes":5}]
  for kind,ov in manifest["overlays"].items():
   e=ov["pins"][0]
   for stage,applied in (("candidate-archive",False),("overlay-applied",True),("overlay-reversed",False),("overlay-reapplied",True),("post-build",True),("post-build-reversed",False)):
    if applied:
     rows.append({"stage":kind+"-"+stage,"file":pathlib.PurePosixPath(e["path"]).name,"matched":True,
                  "actualSha256":e["newSHA256"],"expectedSha256":e["newSHA256"],"actualBytes":e["newBytes"],"expectedBytes":e["newBytes"]})
    else:
     rows.append({"stage":kind+"-"+stage,"file":e["path"],"matched":True,"expectedAbsent":True,"exists":False})
  f=root/"source-pins.jsonl"
  def write_rows(data):f.write_text("\n".join(json.dumps(x) for x in data)+"\n",encoding="utf-8")
  write_rows(rows);must(source_proof(root,digest(m.read_bytes()))==manifest,"pure exact source pin positive")
  bad=copy.deepcopy(rows);bad[2].pop("exists")
  bad2=copy.deepcopy(rows);bad2[2]["exists"]=True
  bad3=copy.deepcopy(rows);bad3.append(bad3[2])
  for bad_rows in (bad,bad2,bad3):
   write_rows(bad_rows)
   try:source_proof(root,digest(m.read_bytes()))
   except (ValueError,KeyError):pass
   else:raise AssertionError("bad synthetic source pin contract accepted")
  write_rows(rows)
  negatives=0
  def reject(fn):
   nonlocal negatives
   try:fn()
   except (ValueError,KeyError):negatives+=1
   else:raise AssertionError("invalid pure control accepted")
  reject(lambda:source_proof(root,"0"*64))
  # Adjust counters consistently with an extra accepted frame. Exact fixture
  # roster rejects it independently of self-reported totals.
  t=copy.deepcopy(events);extra=copy.deepcopy(t[8:11])
  # t[8:11] is the third returned/dispatch group by exact indexes (8..10).
  for e in extra:
   if "id" in e["value"]:e["value"]["id"]=4
   if "requestId" in e["value"]:e["value"]["requestId"]=4
  t[11]["value"]["id"]=5;t[12]["value"]["id"]=5
  t[11:11]=extra
  for i,e in enumerate(t):e["tick"]=i+1
  reject(lambda:traffic_trace(t,dict(r,requested=5,dispatched=4,accepted=4),"localization"))
  cs=[{"requested":1,"generation":1,"total":None},{"requested":1,"generation":1,"total":None},
      {"requested":2,"generation":1,"total":0},{"requested":3,"generation":1,"total":3*MIB}]
  for cap in cs:cap.update(viewportFinalRequested=cap["requested"],viewportFinalGeneration=cap["generation"])
  must(traffic_trace(events,r,"localization",cs)["accepted"]==3,"pure capture frame binding")
  bad=copy.deepcopy(cs);bad[2]["requested"]=1;reject(lambda:traffic_trace(events,r,"localization",bad))
  job={k:True for k in ("attempted","handleCreated","driverAssigned","driverMemberVerified","initialVerified","appMember","launchVerified","drainVerified","handleClosed")}
  job.update({k:False for k in ("prelaunchUnavailable","prelaunchCleanupVerified","prelaunchHadHandle","prelaunchMemberKnownFalse","prelaunchHandleClosed")})
  job.update(driverPid=101,prelaunchReason=None,prelaunchFailureCode=None,launchMethod="direct-associated",error="none",
             initial={"limitFlags":0,"activeProcesses":1,"processIds":[101],"totalProcesses":1},
             launch={"limitFlags":0,"activeProcesses":2,"processIds":[101,102],"totalProcesses":2},
             final={"limitFlags":0,"activeProcesses":1,"processIds":[101],"totalProcesses":2})
  app={k:True for k in ("started","startAttempted","drained","cleanupCompleted","normalClose","bodyCompleted")}
  app.update({k:False for k in ("cleanupKillRequested","cleanupKillFailed","unsafeContinuation")})
  app.update(actualExitCode=0,primaryFailure=None,finalizationErrors=[],ownedProcessId=102,job=job)
  driver={k:True for k in ("started","driverDrained","stdoutComplete","stderrComplete")}
  driver.update(timedOut=False,treeKillRequested=False,actualExitCode=0,ownedProcessId=101)
  must(jobproof(app,driver)==102,"pure contained-job contract")
  for k,v in (("prelaunchReason","bad"),("prelaunchFailureCode",5),("prelaunchHadHandle",True),
              ("prelaunchMemberKnownFalse",True),("prelaunchHandleClosed",True)):
   bad=copy.deepcopy(app);bad["job"][k]=v;reject(lambda:jobproof(bad,driver))
  # Integer-only native Job schema: JSON bool, float and string are never
  # accepted as numeric success, ownership, or accounting evidence.
  numeric_negatives=0
  for field in ("actualExitCode",):
   for x in (False,0.0,"0",None):
    malformed=copy.deepcopy(app);malformed[field]=x;reject(lambda:jobproof(malformed,driver));numeric_negatives+=1
    malformed=copy.deepcopy(driver);malformed[field]=x;reject(lambda:jobproof(app,malformed));numeric_negatives+=1
  for x in (101.0,"101",True,None):
   malformed=copy.deepcopy(app);malformed["job"]["driverPid"]=x;reject(lambda:jobproof(malformed,driver));numeric_negatives+=1
  for obj,name,id in ((app,"app",102),(driver,"driver",101)):
   for x in (float(id),str(id),True,None):
    malformed=copy.deepcopy(obj);malformed["ownedProcessId"]=x
    reject(lambda:jobproof(malformed,driver) if name=="app" else jobproof(app,malformed));numeric_negatives+=1
  for key,values in (("limitFlags",(False,0.0,"0")),("activeProcesses",(True,1.0,"1")),
                     ("processIds",([101.0],["101"],[True],101)),("totalProcesses",(True,1.0,"1"))):
   for x in values:
    malformed=copy.deepcopy(app);malformed["job"]["initial"][key]=x;reject(lambda:jobproof(malformed,driver));numeric_negatives+=1
  must(numeric_negatives==33,"exact strict numeric countercontrol count")
  # Pure parser-receipt contract controls; not actual PowerShell execution.
  diag={"id":"SyntheticControl","message":"synthetic parse diagnostic","extent":"x","startLine":1,"startColumn":1,"endLine":1,"endColumn":2}
  parsed={"schema":"pr273-powershell-parse-v1","version":"7.6.11","controlError":None,"files":[],
          "priorTraffic":{"sha256":"128e9c53f0d93516d96e6b8d7a93861ecb544a947a2799e5241e4cc1b9b5f480","bytes":33110,"errorCount":1,"errors":[diag]},
          "oldLiteral":{"errorCount":1,"errors":[diag]},"newLiteral":{"errorCount":0,"errors":[]},"valueMatched":True,"valueSha256":"04644fb060548bd6404073976c19a1e37316c5d5f7e6e42b34a7d64ab6e713dd"}
  parserPins={"files":{},"qaRecoveryBuildSha256":"4"*64,"qaRecoveryBuildBytes":11}
  for name in ["Test-SetupBoundary.ps1","Invoke-NativeBatch273Preflight.ps1","build.ps1","Test-DesktopInteraction.ps1","Invoke-NativeBatch273QA.ps1","Test-TrafficUiCase.ps1","Test-TypedRefreshUiCase.ps1","Invoke-NativeBatch278Core.ps1","Test-ReviewedProfileUiCase.Helpers.ps1","Test-NodeQualityUiCase.Helpers.ps1","Test-ProxyRecoveryUiCase.Helpers.ps1","Test-DomainRecoveryUiCase.Helpers.ps1","Test-StartupNetworkUiCase.Helpers.ps1","Test-KnotLifecycleUiCase.Helpers.ps1","Test-ShareUiRedDiagnostic.Helpers.ps1","Test-ImportPasteFocus.Helpers.ps1","Test-CameraPrivacyUiCase.Helpers.ps1","Read-DiagnosticRankFresh.Helpers.ps1","Prepare-ReusedOrdinaryForContinuation.ps1","Invoke-NativeBatch278WithIpv6Seed.ps1"]:
   parsed["files"].append({"name":name,"sha256":"4"*64,"bytes":11,"errorCount":0,"errors":[]})
   parserPins["files"][name]={"sha256":"4"*64,"bytes":11}
  parserFile=root/"powershell-parse-proof.json";parserFile.write_text(json.dumps(parsed),encoding="utf-8")
  must(parser_proof(root,parserPins)["files"]==20,"pure exact parser receipt control")
  parserNegatives=0
  for key,value in (("valueMatched",False),("valueSha256","0"*64),("version","unknown")):
   a=copy.deepcopy(parsed);a[key]=value;parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  for key,field,value in (("priorTraffic","errorCount",0),("oldLiteral","errorCount",0),("newLiteral","errorCount",1),("priorTraffic","sha256","0"*64)):
   a=copy.deepcopy(parsed);a[key][field]=value;parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop();parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"][5]["sha256"]="0"*64;parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  parserFile.unlink();reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop(-7);oldPins=copy.deepcopy(parserPins);oldPins["files"].pop("Test-KnotLifecycleUiCase.Helpers.ps1");parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,oldPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop(-6);oldPins=copy.deepcopy(parserPins);oldPins["files"].pop("Test-ShareUiRedDiagnostic.Helpers.ps1");parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,oldPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop(-5);oldPins=copy.deepcopy(parserPins);oldPins["files"].pop("Test-ImportPasteFocus.Helpers.ps1");parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,oldPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop(-4);oldPins=copy.deepcopy(parserPins);oldPins["files"].pop("Test-CameraPrivacyUiCase.Helpers.ps1");parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,oldPins));parserNegatives+=1
  a=copy.deepcopy(parsed);a["files"].pop(-3);oldPins=copy.deepcopy(parserPins);oldPins["files"].pop("Read-DiagnosticRankFresh.Helpers.ps1");parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,oldPins));parserNegatives+=1
  for index in (-2,-1):
   a=copy.deepcopy(parsed);a["files"][index]["sha256"]="0"*64;parserFile.write_text(json.dumps(a),encoding="utf-8");reject(lambda:parser_proof(root,parserPins));parserNegatives+=1
  must(parserNegatives==17,"exact parser-receipt controls")
  parserFile.write_text(json.dumps(parsed),encoding="utf-8")
  pp=parser_proof(root,parserPins)
  managed={"schema":"batch-a-managed-void-cleanup-v1","powershell":"7.6.11","controls":[
   {"expectSuccess":True,"returned":True,"caught":False,"expectedException":False,"continued":True},
   {"expectSuccess":False,"returned":False,"caught":True,"expectedException":True,"continued":True}]}
  managed["liveTraceShare"]={'schema': 'qa-live-trace-share-v1', 'oldReaderBlocksWriter': 32, 'oldWriterBlocksReadAllBytes': 32, 'secondWriterBlocked': 32, 'firstBytes': 55, 'firstSha256': '493c95eccbfe126d062a7a34671b6697163d20d6ac4f824eed5d753b52b9c6cc', 'firstEvents': 1, 'finalBytes': 109, 'finalSha256': '8cf91fe7e077ee9184e8ac84227c8d4490df17a600bf2ad01c057f68eda51a2b', 'finalEvents': 2, 'writerWhileReaderHeld': True, 'readerWhileWriterHeld': True, 'invalid': [{'name': 'incomplete', 'rejected': True}, {'name': 'malformed', 'rejected': True}, {'name': 'invalid-utf8', 'rejected': True}, {'name': 'empty-line', 'rejected': True}, {'name': 'non-object', 'rejected': True}, {'name': 'oversized', 'rejected': True}, {'name': 'empty', 'rejected': True}], 'fixtureRemoved': True, 'result': 'PASS', 'errorType': None, 'hresult': None, 'typedDriverSha256': '4444444444444444444444444444444444444444444444444444444444444444'}
  mf=root/"managed-void-cleanup-control.json";mf.write_text(json.dumps(managed),encoding="utf-8")
  license_bytes=selftest_license.read_bytes()
  must(len(license_bytes)==LICENSE_BYTES and digest(license_bytes)==LICENSE_SHA,"pure control exact public license input")
  (root/"LICENSE-Mihomo.txt").write_bytes(license_bytes)
  licensep={"schema":"qa-pinned-mihomo-license-v1","url":LICENSE_URL,"upstreamRef":"MetaCubeX/mihomo v1.19.30","upstreamBlob":LICENSE_BLOB,
      "checkoutBlob":LICENSE_BLOB,"checkoutSha256":LICENSE_SHA,"source":"official-url","attempts":[{"attempt":1,"status":200}],
      "bytes":LICENSE_BYTES,"sha256":LICENSE_SHA,"result":"PASS"}
  lf=root/"license-preflight.json";lf.write_text(json.dumps(licensep),encoding="utf-8")
  must(license_receipt(root)["statuses"]==[200],"pure one successful license receipt")
  official=copy.deepcopy(licensep);official["attempts"]=[{"attempt":i,"status":status} for i,status in enumerate((503,503,200),1)]
  lf.write_text(json.dumps(official),encoding="utf-8")
  must(license_receipt(root)["statuses"]==[503,503,200],"pure exact transient retry then official success")
  fallback=copy.deepcopy(licensep);fallback["source"]="verified-checkout-identical";fallback["attempts"]=[{"attempt":i,"status":503} for i in range(1,4)]
  lf.write_text(json.dumps(fallback),encoding="utf-8")
  must(license_receipt(root)["statuses"]==[503,503,503],"pure exact after503 fallback receipt")
  malformed=copy.deepcopy(fallback);malformed["attempts"][1]["status"]=404
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(fallback);malformed["attempts"].pop()
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(licensep);malformed["attempts"][0]["attempt"]=True
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(licensep);malformed["upstreamBlob"]="0"*40
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(licensep);malformed["attempts"][0]["status"]=200.0
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(licensep);malformed["source"]="verified-checkout-identical"
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  malformed=copy.deepcopy(official);malformed["attempts"][1]["status"]=200
  lf.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:license_receipt(root))
  lf.write_text(json.dumps(licensep),encoding="utf-8")
  (root/"LICENSE-Mihomo.txt").write_bytes(b"incorrect license");reject(lambda:license_receipt(root))
  (root/"LICENSE-Mihomo.txt").write_bytes(license_bytes)
  ep={"schema":"pr273-early-preflight-push-v1","parent":PARENT,"head":"1"*40,"tree":TREE,"powershell":"7.6.11","elapsedMs":3,
      "pushEvent":{"event":"push","runAttempt":1,"repository":PUSH_REPO,"ref":PUSH_REF,"before":PARENT,"after":"1"*40,"created":False,"deleted":False,"forced":False,"verified":True},
      "parserSha256":digest(parserFile.read_bytes()),"managedSha256":digest(mf.read_bytes()),"licenseReceiptSha256":digest(lf.read_bytes()),"licenseSha256":LICENSE_SHA,"result":"PASS"}
  ef=root/"early-preflight.json";ef.write_text(json.dumps(ep),encoding="utf-8")
  must(early_preflight(root,pp)["result"]=="PASS","pure actual early gate contract")
  for field,value in (("parent","other"),("parserSha256","0"*64),("managedSha256","0"*64),("elapsedMs",True),("powershell","7.0")):
   malformed=copy.deepcopy(ep);malformed[field]=value;ef.write_text(json.dumps(malformed),encoding="utf-8");reject(lambda:early_preflight(root,pp))
  # Reject a well-shaped but wrong push, creation, deletion, force, or coercion.
  pushNegatives=0
  for field,value in (("event","workflow_dispatch"),("repository","other/repo"),("ref","refs/heads/main"),
                      ("before","0"*40),("after","2"*40),("created",True),("deleted",True),("forced",True),
                      ("created",0),("deleted","false"),("forced",False+0),("verified",False),("verified",1)):
   altered=copy.deepcopy(ep);altered["pushEvent"][field]=value
   ef.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:early_preflight(root,pp));pushNegatives+=1
  altered=copy.deepcopy(ep);altered["pushEvent"].pop("before")
  ef.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:early_preflight(root,pp));pushNegatives+=1
  for invalid in (2,0,1.0,"1",True,None):
   altered=copy.deepcopy(ep);altered["pushEvent"]["runAttempt"]=invalid
   ef.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:early_preflight(root,pp));pushNegatives+=1
  altered=copy.deepcopy(ep);altered["pushEvent"].pop("runAttempt")
  ef.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:early_preflight(root,pp));pushNegatives+=1
  must(pushNegatives==21,"exact isolated push event and first-attempt negative controls")
  ef.write_text(json.dumps(ep),encoding="utf-8")
  malformed=copy.deepcopy(managed);malformed["controls"][1]["continued"]=1
  mf.write_text(json.dumps(malformed),encoding="utf-8")
  tied=dict(ep,managedSha256=digest(mf.read_bytes()));ef.write_text(json.dumps(tied),encoding="utf-8")
  reject(lambda:early_preflight(root,pp))
  def record(name,id,nodes):
   return {"Name":name,"Id":id,"nodes":[{"Name":n,"Id":n+"-id"} for n in nodes],"meta":str(len(nodes))+" · age"}
  good=record("QA Good","b",["fixed-main","fixed-chain"])
  bad=record("QA Bad","a",["bad-base"]);local=record("QA Local","c",["local-base"])
  prefs={"subscriptionId":"b","nodeId":"fixed-main-id","chainSubscriptionId":"b","chainNodeId":"fixed-chain-id","chain":True,
         "mode":0,"tun":False,"dns":0,"ipv6":False,"stun":False,"chinaDirect":True,"customDns":"","domainRules":""}
  ready={"durable":{"records":[bad,good,local],"preferences":prefs,"routes":[{"ProcessName":"fixture.exe","DisplayName":"Fixture","Kind":1,"SubscriptionId":"b","NodeId":"fixed-main-id"}]}}
  must(pref_semantics(ready)==prefs,"pure fixed route and preference contract")
  altered=copy.deepcopy(ready);altered["durable"]["routes"][0]["NodeId"]="wrong";reject(lambda:pref_semantics(altered))
  altered=copy.deepcopy(ready);altered["durable"]["records"][1]["nodes"][1]["Id"]="fixed-main-id";reject(lambda:records(altered,"durable"))
  held={"id":1,"operation":1,"tag":"good","callerPending":True,"deadlineMs":15000,"startedTick":8,"frequency":1000}
  (root/"app-held-request-1.json").write_text(json.dumps(held),encoding="utf-8")
  typed=[]
  def te(kind,op=0,value=None):typed.append({"kind":kind,"operation":op,"tick":len(typed)+1,"value":value})
  te("initial-system-proxy-recover-skipped");te("runtime-recovery-skipped");te("fresh-synthetic-seed",0,{"profiles":3,"nodes":4,"routes":1,"preferences":True})
  te("refresh-begin",1,{"id":1,"subjects":["QA Good"]});te("actual-row-report-retired",1,{"Name":"QA Good"})
  te("request-start",1,{"id":1,"tag":"good","good":1})
  te("actual-reference-superseded-by-fresh-vault-reread",1,{"Id":"b","Name":"QA Good","oldCurrent":False,"newCurrent":True})
  te("request-returned",1,{"id":1,"tag":"good","bytes":205});te("disconnect-system-proxy-recover-skipped",1);te("closed-http-handler",1)
  must(typed_trace(typed,"stale",[{}],root,102,ready)["requests"]==1,"pure stale trace contract")
  for index,key,value in ((6,"Id","other"),(6,"Name","QA Bad"),(6,"oldCurrent",True),(6,"newCurrent",False),(7,"bytes",0)):
   mutated=copy.deepcopy(typed);mutated[index]["value"][key]=value;reject(lambda:typed_trace(mutated,"stale",[{}],root,102,ready))
  mutated=copy.deepcopy(typed);mutated.append({"kind":"unexpected","operation":1,"tick":11,"value":None});reject(lambda:typed_trace(mutated,"stale",[{}],root,102,ready))
  # Source-only synthetic screenshot HEADER and fake semantic peers: test the
  # parser's mandatory artifact predicates, not an actual PNG/native screenshot.
  peer={"id":"TypedQaList","type":"ControlType.List","pid":102,"runtimeId":"1:2","offscreen":False,"left":12,"top":12,"width":300,"height":200}
  stub=(b"\x89PNG\r\n\x1a\n"+struct.pack(">I",13)+b"IHDR"+struct.pack(">II",400,320))
  (root/"ready.png").write_bytes(stub)
  fr={"owner":102,"dpi":96,"left":8,"top":8,"right":408,"bottom":328,"monitorLeft":0,"monitorTop":0,"monitorRight":1024,"monitorBottom":768,
      "workLeft":0,"workTop":0,"workRight":1024,"workBottom":760}
  (root/"viewport-initial.json").write_text(json.dumps({"ownedHwnd":10,"frame":fr,"stableReads":3}),encoding="utf-8")
  sr={"label":"ready","ownedHwnd":10,"peers":[peer],"sha256":digest(stub),"width":400,"height":320,"frame":fr}
  sj=root/"ready.uia.json";sj.write_text(json.dumps(sr),encoding="utf-8")
  typed_ready_peer(root,102)
  # Direct pure geometry controls (not actual UIA). Bools, strings, NaN and
  # infinity must fail even when arithmetic/equality could coerce them.
  frameNegatives=0
  for key,value in (("left",7),("left",True),("top",float("nan")),("width",float("inf")),("width",True),
                    ("height","200"),("width",397),("height",317),("offscreen",True),("pid",102.0)):
   altered=copy.deepcopy(sr);altered["peers"][0][key]=value
   reject(lambda:typed_shot_frame(root,102,altered));frameNegatives+=1
  altered=copy.deepcopy(sr);altered["peers"]=[];reject(lambda:typed_shot_frame(root,102,altered));frameNegatives+=1
  must(frameNegatives==11,"exact typed absolute frame malformed controls")
  altered=copy.deepcopy(sr);altered["peers"][0]["pid"]=103;sj.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:typed_ready_peer(root,102))
  sj.write_text(json.dumps(sr),encoding="utf-8");(root/"ready.png").unlink();reject(lambda:typed_ready_peer(root,102))
  sj.unlink();reject(lambda:typed_ready_peer(root,102))
  s1=copy.deepcopy(ready["durable"]["records"]);s1[0]["meta"]="1 · age · Invalid profile"
  s2=copy.deepcopy(s1);s2[1]["meta"]="2 · age · Updated"
  stages=[{"view":{"rows":s1}},{"view":{"rows":s2}}]
  rowPeers=[dict(peer,name="1 · later · Invalid profile"),dict(peer,name="1 · later · Invalid profile"),dict(peer,name="2 · later · Updated",runtimeId="1:3")]
  rp=root/"actual-row-peers.json";rp.write_text(json.dumps(rowPeers),encoding="utf-8");typed_row_peers(root,102,"selected-all","en",stages)
  altered=copy.deepcopy(rowPeers);altered[2]["runtimeId"]="1:2";rp.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:typed_row_peers(root,102,"selected-all","en",stages))
  altered=copy.deepcopy(rowPeers);altered[2]["name"]="1 · later · Updated";rp.write_text(json.dumps(altered),encoding="utf-8");reject(lambda:typed_row_peers(root,102,"selected-all","en",stages))
  rp.unlink();reject(lambda:typed_row_peers(root,102,"selected-all","en",stages))
 # Additional independent pure controls for physical frame/full size, exact tooltip and 798 identity.
 frame={"owner":102,"dpi":96,"left":8,"top":8,"right":1008,"bottom":748,
  "monitorLeft":0,"monitorTop":0,"monitorRight":1024,"monitorBottom":768,"workLeft":0,"workTop":0,"workRight":1024,"workBottom":760}
 shot={"ownedHwnd":123,"frame":frame};full_frame(shot,102,1000,740)
 raw={"groupWidth":100,"groupHeight":30,"geometryStable":True,"valueRect":{"x":0,"y":0,"width":58,"height":28},
      "unitRect":{"x":62,"y":0,"width":30,"height":28},"observedDownload":MAX_I64,"observedUpload":1,
      "exactBytesTooltip":"≥9,223,372,036,854,775,808 B"}
 app_render_geometry(raw,MAX_I64)
 more=0
 def reject_extra(f):
  nonlocal more
  try:f()
  except (ValueError,KeyError):more+=1
  else:raise AssertionError("invalid viewport/tooltip/core control accepted")
 for k,v in (("left",-1),("right",1025),("owner",103),("dpi",True),("monitorBottom",747),("workBottom",769)):
  y=copy.deepcopy(shot);y["frame"][k]=v;reject_extra(lambda:full_frame(y,102,1000,740))
 reject_extra(lambda:full_frame(shot,102,999,740))
 for k,v in (("geometryStable",False),("exactBytesTooltip","9,223,372,036,854,775,807 B"),("observedDownload",MAX_I64-1),("unitRect",{"x":50,"y":0,"width":30,"height":28})):
  y=copy.deepcopy(raw);y[k]=v;reject_extra(lambda:app_render_geometry(y,MAX_I64))
 for key,value in (("groupWidth",True),("groupHeight",float("inf")),("groupWidth","100")):
  y=copy.deepcopy(raw);y[key]=value;reject_extra(lambda:app_render_geometry(y,MAX_I64))
 for key,value in (("x",False),("y",float("nan")),("width",True),("height","28"),("width",float("inf"))):
  y=copy.deepcopy(raw);y["valueRect"][key]=value;reject_extra(lambda:app_render_geometry(y,MAX_I64))
 unknown=dict(raw,observedDownload=None,observedUpload=None,exactBytesTooltip=None);app_render_geometry(unknown,None)
 reject_extra(lambda:app_render_geometry(raw,None))
 old={f"prior{i}":[f"id{i}","Passed"] for i in range(796)}
 actual=dict(old)
 for i,n in enumerate(sorted(NEW_CORE_NAMES)):actual[n]=[f"new{i}","Passed"]
 core_identity(actual,old,798)
 changed=copy.deepcopy(actual);changed["prior1"][0]="changed";reject_extra(lambda:core_identity(changed,old,798))
 changed=copy.deepcopy(actual);changed.pop(next(iter(NEW_CORE_NAMES)));changed["unexpected"]=["other","Passed"];reject_extra(lambda:core_identity(changed,old,798))
 # Exact one new saturation short trace; use original synthetic event structure.
 sat=copy.deepcopy(events[:5])+copy.deepcopy(events[-4:])
 for i,e in enumerate(sat):e["tick"]=i+1
 for e in sat:
  v=e["value"]
  if isinstance(v,dict) and e["kind"] in ("read-returned","updated-dispatched"):
   v.update(Down=1,Up=1,Totals={"Download":MAX_I64,"Upload":1})
   if e["kind"]=="updated-dispatched":v["shownTotal"]=MAX_I64
  if isinstance(v,dict) and e["kind"] in ("read-start","read-cancelled") and v.get("id")==4:v["id"]=2
 sr=dict(r,requested=2,dispatched=1,accepted=1)
 must(traffic_trace(sat,sr,"saturation",[{"requested":1,"generation":1,"viewportFinalRequested":1,"viewportFinalGeneration":1,"total":MAX_I64,"observedDownload":MAX_I64,"observedUpload":1}])["accepted"]==1,"pure exact saturation fixture")
 reject_extra(lambda:traffic_trace(events,r,"saturation"))
 # Actual #226 red DWM and target rectangles, versus a deliberately synthetic
 # maximal ContentScroll pane and synthetic moved-up coordinates. The prior
 # runner did not record scroll pane/percentage; never imply it did.
 vf={"owner":9012,"dpi":96,"left":137,"top":8,"right":763,"bottom":713,"monitorLeft":0,"monitorTop":0,"monitorRight":1024,"monitorBottom":768,
     "workLeft":0,"workTop":0,"workRight":1024,"workBottom":728}
 pane={"id":"TrafficQaScroll","name":"","pid":9012,"type":"ControlType.Pane","offscreen":False,"runtimeId":"synthetic-pane","left":137,"top":8,"width":626,"height":705}
 actual_peers=[
 {"id":"TrafficQaLabel","name":"内核累计","pid":9012,"type":"ControlType.Text","offscreen":False,"runtimeId":"42:1507590:4:43","left":246,"top":666,"width":157,"height":16},
 {"id":"TrafficQaValue","name":"8.00","pid":9012,"type":"ControlType.Text","offscreen":False,"runtimeId":"42:1507590:4:44","left":246,"top":688,"width":42,"height":29},
 {"id":"TrafficQaUnit","name":"EB","pid":9012,"type":"ControlType.Text","offscreen":False,"runtimeId":"42:1507590:4:45","left":292,"top":699,"width":13,"height":15}]
 synthetic_anchor={"scrollableHeightPx":400,"client":{"left":137,"top":8,"right":763,"bottom":713},"clip":{"left":137,"top":8,"right":763,"bottom":713}}
 bounds={"left":137,"top":40,"right":763,"bottom":681}
 def vshot(peers,percent,extent,direction):
  return dict(frame=vf,pane=pane,client=synthetic_anchor["client"],appClip=synthetic_anchor["clip"],required=peers,coverage=dict(insetPx=32,boundaryRelief="none",safe=bounds,extent=extent,direction=direction),
      patternAvailable=True,verticallyScrollable=True,verticalPercent=percent,verticalViewSize=80)
 before=vshot(actual_peers,0,{"left":246,"top":666,"right":403,"bottom":717},"Increment")
 moved=[dict(r,top=r["top"]-80) for r in actual_peers]
 after=vshot(moved,20,{"left":246,"top":586,"right":403,"bottom":637},"Fit")
 good={"initial":before,"moves":[{"direction":"Increment","before":before,"after":after}],"settled":after}
 assert traffic_scroll_viewport(good,moved,9012,vf,synthetic_anchor)
 assert traffic_scroll_viewport({"initial":after,"moves":[],"settled":after},moved,9012,vf,synthetic_anchor)
 viewport_neg=0
 def reject_scroll(fn):
  nonlocal viewport_neg
  try:fn()
  except (ValueError,KeyError):viewport_neg+=1
  else:raise AssertionError("invalid actual scroll viewport proof accepted")
 reject_scroll(lambda:traffic_scroll_viewport({"initial":before,"moves":[],"settled":before},actual_peers,9012,vf,synthetic_anchor))
 clipped=[dict(r,top=r["top"]-15) for r in actual_peers]
 # All moved inside DWM but still below conservative actual scroll inset.
 clip=vshot(clipped,5,{"left":246,"top":651,"right":403,"bottom":702},"Increment")
 reject_scroll(lambda:traffic_scroll_viewport({"initial":clip,"moves":[],"settled":clip},clipped,9012,vf,synthetic_anchor))
 for path,key,bad in ((("moves",0),"direction","Decrement"),(("settled","coverage"),"insetPx",0),(("settled","coverage"),"direction","Increment"),
                      (("settled","pane"),"pid",9013),(("settled","pane"),"runtimeId","foreign"),(("settled",),"verticalPercent",21),
                      (("moves",0,"after"),"verticalPercent",0),(("moves",0,"before"),"patternAvailable",False),
                      (("settled","coverage","safe"),"bottom",True),(("settled","required",1),"offscreen",True)):
  badproof=json.loads(json.dumps(good));o=badproof
  for k in path:o=o[k]
  o[key]=bad
  reject_scroll(lambda:traffic_scroll_viewport(badproof,moved,9012,vf,synthetic_anchor))
 reject_scroll(lambda:traffic_scroll_viewport({**good,"moves":good["moves"]*9},moved,9012,vf,synthetic_anchor))
 # V6 review counterexamples: no movement despite clipped initial, replaced
 # ordered runtime target, and unrecorded target geometry drift before movement.
 forged=json.loads(json.dumps(good));forged["moves"]=[];forged["settled"]["verticalPercent"]=forged["initial"]["verticalPercent"]
 reject_scroll(lambda:traffic_scroll_viewport(forged,moved,9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good));forged["moves"][0]["before"]["required"][1]["runtimeId"]="42:forged"
 reject_scroll(lambda:traffic_scroll_viewport(forged,moved,9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good));forged["moves"][0]["before"]["required"][1]["top"]-=5
 # The middle value target is not the top or bottom envelope extremum here; mutate only its top.
 reject_scroll(lambda:traffic_scroll_viewport(forged,moved,9012,vf,synthetic_anchor))
 # Actual visibility-only Wait→Fit can settle without scrolling, same geometry.
 hiding=json.loads(json.dumps(after));hiding["required"][1]["offscreen"]=True;hiding["coverage"]["direction"]="Wait"
 assert traffic_scroll_viewport({"initial":hiding,"moves":[],"settled":after},moved,9012,vf,synthetic_anchor)
 forged=json.loads(json.dumps(good));forged["moves"][0]["after"]["required"][1]["top"]+=5
 # Both final actual target and settled proof follow the changed middle peer,
 # but real vertical scroll moves all peers together; reject unequal displacement.
 forged["settled"]["required"][1]["top"]+=5
 reject_scroll(lambda:traffic_scroll_viewport(forged,forged["settled"]["required"],9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good));forged["moves"][0]["after"]["required"][1]["left"]+=1;forged["settled"]["required"][1]["left"]+=1
 reject_scroll(lambda:traffic_scroll_viewport(forged,forged["settled"]["required"],9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good));forged["settled"]["required"][1]["top"]+=5
 reject_scroll(lambda:traffic_scroll_viewport(forged,forged["settled"]["required"],9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good))
 for snapshot in (forged["initial"],forged["moves"][0]["before"],forged["moves"][0]["after"],forged["settled"]):snapshot["pane"]["runtimeId"]=True
 reject_scroll(lambda:traffic_scroll_viewport(forged,moved,9012,vf,synthetic_anchor))
 forged=json.loads(json.dumps(good))
 for snapshot in (forged["initial"],forged["moves"][0]["before"],forged["moves"][0]["after"],forged["settled"]):snapshot["pane"]["type"]=True
 reject_scroll(lambda:traffic_scroll_viewport(forged,moved,9012,vf,synthetic_anchor))
 # V8 #227 actual frame and peer shape, no actual pane available: synthetic
 # oversized provider rectangle and independently synthetic measured presenter
 # geometry only. Demonstrates why provider entire-frame containment is not
 # a visibility predicate, and measured clip + target mapping remains strict.
 client={"left":138,"top":9,"right":762,"bottom":712}
 def box(x,y,w,h):return dict(x=x,y=y,width=w,height=h)
 allids=["TrafficQaLabel","TrafficQaValue","TrafficQaUnit","TrafficQaDownValue","TrafficQaDownUnit","TrafficQaUpValue","TrafficQaUpUnit"]
 def app_measure(peers,offset,requested=1):
  lookup={r["id"]:r for r in peers}
  ts=[{"id":k,"rect":box(lookup[k]["left"]-138,lookup[k]["top"]-9,lookup[k]["width"],lookup[k]["height"]) if k in lookup else box(100,200,10,10)} for k in allids]
  label=ts[0]["rect"]
  label_layout=dict(parentVerified=True,firstChildVerified=True,parentType="Microsoft.UI.Xaml.Controls.StackPanel",alignment="Stretch",
                    group=box(label["x"],label["y"],label["width"],51),slot=dict(label),
                    groupActualWidth=label["width"],groupActualHeight=51,
                    basis=dict(origin=dict(x=label["x"],y=label["y"]),unitX=dict(x=label["x"]+1,y=label["y"]),unitY=dict(x=label["x"],y=label["y"]+1)),
                    valueLocal=box(ts[1]["rect"]["x"]-label["x"],ts[1]["rect"]["y"]-label["y"],ts[1]["rect"]["width"],ts[1]["rect"]["height"]),
                    unitLocal=box(ts[2]["rect"]["x"]-label["x"],ts[2]["rect"]["y"]-label["y"],ts[2]["rect"]["width"],ts[2]["rect"]["height"]))
  return dict(schema="qa-actual-xaml-viewport-v1",stage="08-saturation",requestToken="viewport-measure:08-saturation:1:1",processId=9012,hwnd=123,generation=1,requested=requested,layout="compact",theme="Dark",
    xamlWidth=624,xamlHeight=703,scale=1,rootRect=box(0,0,624,703),scrollRect=box(72,52,552,650),
    chain=["Microsoft.UI.Xaml.Controls.StackPanel","Microsoft.UI.Xaml.Controls.ScrollContentPresenter","Microsoft.UI.Xaml.Controls.ScrollViewer"],
    reachedScroll=True,presenterCount=1,presenterType="Microsoft.UI.Xaml.Controls.ScrollContentPresenter",presenterName="ScrollContentPresenter",
    presenterRect=box(80,56,528,622),presenterViewportWidth=528,presenterViewportHeight=622,scrollViewportWidth=528,scrollViewportHeight=622,
    padding=dict(left=8,top=4,right=16,bottom=24),zoom=1,horizontalOffset=0,verticalOffset=offset,scrollableHeight=400,labelLayout=label_layout,targets=ts)
 aa=app_measure(actual_peers,0);fa=app_measure(moved,80)
 akw=(9012,123,"08-saturation",1,1,"compact","Dark")
 actual_anchor=app_viewport_anchor(aa,client,vf,actual_peers,*akw,False)
 assert actual_anchor==app_viewport_anchor(fa,client,vf,moved,*akw,True)
 largepane=dict(pane,left=210,top=60,width=554,height=900)
 def ashot(peers,percent,extent,direction):
  clip=actual_anchor["clip"];safe={"left":max(clip["left"],largepane["left"]),"top":max(clip["top"],largepane["top"])+32,
   "right":min(clip["right"],largepane["left"]+largepane["width"]),"bottom":min(clip["bottom"],largepane["top"]+largepane["height"])-32}
  return dict(frame=vf,pane=largepane,client=client,appClip=clip,required=peers,coverage=dict(insetPx=32,boundaryRelief="none",safe=safe,extent=extent,direction=direction),
       patternAvailable=True,verticallyScrollable=True,verticalPercent=percent,verticalViewSize=80)
 ab=ashot(actual_peers,0,{"left":246,"top":666,"right":403,"bottom":717},"Increment")
 af=ashot(moved,20,{"left":246,"top":586,"right":403,"bottom":637},"Fit")
 ar={"initial":ab,"moves":[{"direction":"Increment","before":ab,"after":af}],"settled":af}
 assert traffic_scroll_viewport(ar,moved,9012,vf,actual_anchor)
 u={"ownedHwnd":123,"stage":"08-saturation","layout":"compact","theme":"Dark","scrollViewport":ar,"appViewportAnchor":actual_anchor,"appViewportFinal":fa}
 probe={"frame":vf,"pane":largepane,"client":client,"appViewport":aa,"required":actual_peers}
 raw={"viewport":aa,"generation":1,"requested":1,"total":MAX_I64,
      "groupWidth":aa["labelLayout"]["groupActualWidth"],"groupHeight":aa["labelLayout"]["groupActualHeight"],
      "valueRect":aa["labelLayout"]["valueLocal"],"unitRect":aa["labelLayout"]["unitLocal"]}
 assert actual_app_viewport_proof(raw,fa,probe,u,moved,9012,vf)==actual_anchor
 real_anchor_neg=0
 def reject_anchor(fn):
  nonlocal real_anchor_neg
  try:fn()
  except (ValueError,KeyError):real_anchor_neg+=1
  else:raise AssertionError("invalid measured viewport acceptance")
 # No-motion clipped peer can never earn success from oversized provider.
 reject_anchor(lambda:traffic_scroll_viewport({"initial":ab,"moves":[],"settled":ab},actual_peers,9012,vf,actual_anchor))
 for key,value in (("hwnd",124),("generation",2),("presenterCount",0),("scale",1.25),("zoom",1.5),("xamlWidth",6260),("presenterViewportHeight",False),
                   ("chain",["Microsoft.UI.Xaml.Controls.StackPanel","Microsoft.UI.Xaml.Controls.ScrollViewer"])):
  bad=json.loads(json.dumps(aa));bad[key]=value
  reject_anchor(lambda:app_viewport_anchor(bad,client,vf,actual_peers,*akw,False))
 bad=json.loads(json.dumps(aa));bad["targets"][1]["rect"]["x"]+=5
 reject_anchor(lambda:app_viewport_anchor(bad,client,vf,actual_peers,*akw,False))
 badclient=dict(client,left=client["left"]+6,right=client["right"]+6)
 reject_anchor(lambda:app_viewport_anchor(aa,badclient,vf,actual_peers,*akw,False))
 bad=json.loads(json.dumps(probe));bad["pane"]["top"]+=1
 reject_anchor(lambda:actual_app_viewport_proof(raw,fa,bad,u,moved,9012,vf))
 bad=json.loads(json.dumps(fa));bad["verticalOffset"]=20;uu=dict(u,appViewportFinal=bad)
 reject_anchor(lambda:actual_app_viewport_proof(raw,bad,probe,uu,moved,9012,vf))
 bad=json.loads(json.dumps(fa));bad["presenterRect"]["height"]-=1;uu=dict(u,appViewportFinal=bad)
 reject_anchor(lambda:actual_app_viewport_proof(raw,bad,probe,uu,moved,9012,vf))
 # A valid measured app clip excludes the first real clipped peer even though
 # pane provider extends outside DWM; no arbitrary pane can enlarge it.
 bad=json.loads(json.dumps(af));bad["appClip"]["bottom"]+=100
 reject_anchor(lambda:traffic_scroll_viewport({"initial":ab,"moves":ar["moves"],"settled":bad},moved,9012,vf,actual_anchor))
 # Exact independent V8 per-step countercontrol: legitimate final -80px
 # and 20% over 400px, but impossible two moves -10px at 19% and -70px at 1%.
 middle=[dict(p,top=p["top"]-10) for p in actual_peers]
 mid=ashot(middle,19,{"left":246,"top":656,"right":403,"bottom":707},"Increment")
 forged={"initial":ab,"moves":[{"direction":"Increment","before":ab,"after":mid},{"direction":"Increment","before":mid,"after":af}],"settled":af}
 reject_anchor(lambda:traffic_scroll_viewport(forged,moved,9012,vf,actual_anchor))
 bad=json.loads(json.dumps(fa));bad["requested"]=500000000;uu=dict(u,appViewportFinal=bad)
 reject_anchor(lambda:actual_app_viewport_proof(raw,bad,probe,uu,moved,9012,vf))
 bad=json.loads(json.dumps(fa));bad["requestToken"]="viewport-measure:08-saturation:1:700";uu=dict(u,appViewportFinal=bad)
 reject_anchor(lambda:actual_app_viewport_proof(raw,bad,probe,uu,moved,9012,vf))
 # Final count can advance by exactly one genuine subsequent pending read
 # in the held generation (saturation final cancelled request ID2).
 sc=[{"requested":1,"generation":1,"viewportFinalRequested":2,"viewportFinalGeneration":1,"total":MAX_I64,"observedDownload":MAX_I64,"observedUpload":1}]
 must(traffic_trace(sat,sr,"saturation",sc)["accepted"]==1,"actual finite-next-pending pure positive")
 for field,value in (("viewportFinalRequested",500000000),("viewportFinalRequested",3),("viewportFinalRequested",0),("viewportFinalGeneration",2),("viewportFinalRequested",True)):
  bad=copy.deepcopy(sc);bad[0][field]=value
  reject_anchor(lambda:traffic_trace(sat,sr,"saturation",bad))
 # Explicitly valid short trace whose second (cancelled) request was
 # in a later sampler generation. Only capture-final generation binding
 # should reject claiming that request during the first-generation stage.
 cross=copy.deepcopy(sat)
 cross[5:5]=[{"kind":"sampler-ended","tick":0,"value":{"generation":1}},{"kind":"sampler-started","tick":0,"value":{"generation":2}}]
 for e in cross[7:]:
  if e["kind"] in ("read-start","read-cancelled") and e["value"]["id"]==2:e["value"]["generation"]=2
  if e["kind"]=="sampler-ended":e["value"]["generation"]=2
 for i,e in enumerate(cross):e["tick"]=i+1
 must(traffic_trace(cross,sr,"saturation")["accepted"]==1,"otherwise-valid later-generation pending trace")
 reject_anchor(lambda:traffic_trace(cross,sr,"saturation",sc))
 # New V10 exact known numeric shape: a narrow actual text render and
 # wider first-row allocation. Synthetic slot/group used ONLY in pure control;
 # hosted app independently measures actual LayoutInformation.GetLayoutSlot.
 stretch=copy.deepcopy(aa);stretch["targets"][0]["rect"]["width"]=52.32000732421875
 must(app_viewport_anchor(stretch,client,vf,actual_peers,*akw,False)==actual_anchor,"exact rendered-or-measured slot positive")
 narrow=copy.deepcopy(actual_peers);narrow[0]["width"]=52.32000732421875
 must(app_viewport_anchor(stretch,client,vf,narrow,*akw,False)==actual_anchor,"actual rendered label exact peer positive")
 for k,v in (("parentVerified",False),("firstChildVerified",False),("alignment","Left"),("parentType","unrelated")):
  bad=copy.deepcopy(stretch);bad["labelLayout"][k]=v;reject_anchor(lambda:app_viewport_anchor(bad,client,vf,actual_peers,*akw,False))
 for field,k,v in (("slot","width",300),("slot","x",116),("slot","y",663),("slot","height",35),("group","width",300)):
  bad=copy.deepcopy(stretch);bad["labelLayout"][field][k]=v;reject_anchor(lambda:app_viewport_anchor(bad,client,vf,actual_peers,*akw,False))
 broad=copy.deepcopy(actual_peers);broad[0]["width"]=300
 reject_anchor(lambda:app_viewport_anchor(stretch,client,vf,broad,*akw,False))
 bad=copy.deepcopy(stretch);bad["targets"][1]["rect"]["width"]-=8
 reject_anchor(lambda:app_viewport_anchor(bad,client,vf,actual_peers,*akw,False))
 reject_anchor(lambda:app_viewport_anchor(stretch,client,vf,actual_peers,*akw,True))
 # Even all shapes with valid individual parent/slot predicates are not
 # allowed to change widths/height or logical position across scroll.
 stretched_final=copy.deepcopy(fa);stretched_final["targets"][0]["rect"]["width"]=52.32000732421875
 label_layout_movement(stretch,stretched_final,-80,1)
 bad=copy.deepcopy(stretched_final);bad["targets"][0]["rect"]["width"]=80
 reject_anchor(lambda:label_layout_movement(stretch,bad,-80,1))
 bad=copy.deepcopy(stretched_final);bad["labelLayout"]["group"]["height"]+=5
 reject_anchor(lambda:label_layout_movement(stretch,bad,-80,1))
 bad=copy.deepcopy(stretched_final);bad["labelLayout"]["slot"]["y"]+=5
 reject_anchor(lambda:label_layout_movement(stretch,bad,-80,1))
 # Exact independent V10 correlated width countercontrol: the whole
 # group/slot and UIA label are widened in both snapshots. Existing raw
 # group width remains unchanged and must independently reject this proof.
 correlated=copy.deepcopy(stretch);final_correlated=copy.deepcopy(stretched_final)
 for a in (correlated,final_correlated):
  a["labelLayout"]["group"]["width"]=300;a["labelLayout"]["slot"]["width"]=300;a["labelLayout"]["groupActualWidth"]=300
 wide=[dict(p,width=300) if p["id"]=="TrafficQaLabel" else dict(p) for p in actual_peers]
 wide_moved=[dict(p,top=p["top"]-80) for p in wide]
 must(app_viewport_anchor(correlated,client,vf,wide,*akw,False)==actual_anchor,"individual correlated slot and UIA alone insufficient")
 forged_start=ashot(wide,0,{"left":246,"top":666,"right":546,"bottom":717},"Increment")
 forged_end=ashot(wide_moved,20,{"left":246,"top":586,"right":546,"bottom":637},"Fit")
 forged_scroll={"initial":forged_start,"moves":[{"direction":"Increment","before":forged_start,"after":forged_end}],"settled":forged_end}
 must(traffic_scroll_viewport(forged_scroll,wide_moved,9012,vf,actual_anchor),"correlated UIA alone still physically fits")
 forged_raw=dict(raw,viewport=correlated)
 forged_u=dict(u,scrollViewport=forged_scroll,appViewportFinal=final_correlated)
 forged_probe=dict(probe,appViewport=correlated,required=wide)
 reject_anchor(lambda:actual_app_viewport_proof(forged_raw,final_correlated,forged_probe,forged_u,wide_moved,9012,vf))
 reject_anchor(lambda:label_group_stage_binding(raw,correlated))
 label_group_stage_binding(raw,stretch);label_group_stage_binding(raw,stretched_final)
 for field,value in (("groupActualWidth",300),("groupActualHeight",80),("groupActualWidth",True)):
  bad=copy.deepcopy(stretch);bad["labelLayout"][field]=value;reject_anchor(lambda:label_group_stage_binding(raw,bad))
 for key,axis,delta in (("origin","x",5),("unitX","x",0.2),("unitX","y",0.1),("unitY","x",0.1),("unitY","y",-0.1)):
  bad=copy.deepcopy(stretch);bad["labelLayout"]["basis"][key][axis]+=delta;reject_anchor(lambda:label_group_stage_binding(raw,bad))
 for local,key,delta in (("valueLocal","x",5),("unitLocal","width",5),("valueLocal","height",3)):
  bad=copy.deepcopy(stretch);bad["labelLayout"][local][key]+=delta;reject_anchor(lambda:label_group_stage_binding(raw,bad))
 # Coordinated raw-local value translation but rooted rect cannot move: reject.
 bad=copy.deepcopy(stretch);braw=copy.deepcopy(raw);bad["labelLayout"]["valueLocal"]["x"]+=5;braw["valueRect"]["x"]+=5
 reject_anchor(lambda:label_group_stage_binding(braw,bad))
 # Final actual local rect or basis cannot diverge from immutable capture.
 bad=copy.deepcopy(stretched_final);bad["labelLayout"]["unitLocal"]["y"]+=5;reject_anchor(lambda:label_group_stage_binding(raw,bad))
 bad=copy.deepcopy(stretched_final);bad["labelLayout"]["basis"]["origin"]["y"]+=5;reject_anchor(lambda:label_group_stage_binding(raw,bad))
 # Slot physically clips near right edge despite small allowed rounding.
 testclip=copy.deepcopy(stretched_final);testclip["labelLayout"]["slot"]["width"]=510;testclip["labelLayout"]["group"]["width"]=510
 testwide=copy.deepcopy(moved);testwide[0]["width"]=510
 reject_anchor(lambda:app_viewport_anchor(testclip,client,vf,testwide,*akw,True))
 # Endpoint geometry pure controls. Make a separate fully visible
 # synthetic target 27px below real presenter top while at exact UIA 0;
 # all geometry remains inside true clip and opposite 32 margin remains.
 clip=actual_anchor["clip"];toppeers=[dict(p,top=p["top"]-574) for p in actual_peers]
 def endpoint_snapshot(peers,percent,edge):
  v=ashot(peers,percent,{"left":min(p["left"] for p in peers),"top":min(p["top"] for p in peers),"right":max(p["left"]+p["width"] for p in peers),"bottom":max(p["top"]+p["height"] for p in peers)},"Fit")
  v["coverage"]["boundaryRelief"]=edge
  if edge=="top":v["coverage"]["safe"]["top"]=max(clip["top"],largepane["top"])+2
  if edge=="bottom":v["coverage"]["safe"]["bottom"]=min(clip["bottom"],largepane["top"]+largepane["height"])-2
  return v
 top=endpoint_snapshot(toppeers,0,"top")
 must(scroll_viewport_snapshot(top,9012,vf,[p["id"] for p in toppeers],actual_anchor)=="Fit","pure true top-boundary positive")
 must(traffic_scroll_viewport(dict(initial=top,moves=[],settled=top),toppeers,9012,vf,actual_anchor),"pure exact top endpoint no invented move")
 # Parent current app offset binding independent from same viewport proof.
 top_app=app_measure(toppeers,0);app_offset_bound(top_app,top)
 bad=copy.deepcopy(top_app);bad["verticalOffset"]=.5;reject_anchor(lambda:app_offset_bound(bad,top))
 for pct in (1,True,100):
  aa=copy.deepcopy(top);aa["verticalPercent"]=pct;reject_anchor(lambda:scroll_viewport_snapshot(aa,9012,vf,[p["id"] for p in toppeers],actual_anchor))
 bad=copy.deepcopy(top);bad["patternAvailable"]=False;reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in toppeers],actual_anchor))
 bad=copy.deepcopy(top);bad["coverage"]["safe"]["bottom"]+=30;reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in toppeers],actual_anchor))
 # Coordinate-only edited clip does not agree with independently bound clip.
 bad=copy.deepcopy(top);bad["appClip"]["top"]-=10;reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in toppeers],actual_anchor))
 close=[dict(p,top=p["top"]-(toppeers[0]["top"]-(clip["top"]+1))) for p in toppeers]
 bad=endpoint_snapshot(close,0,"top")
 reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in close],actual_anchor))
 # Even a UIA rectangle at 2px margin cannot conceal an actual render
 # at only 1px from the real clip, independently from the UIA geometry.
 bad=copy.deepcopy(top_app);bad["targets"][0]["rect"]["y"]=clip["top"]-client["top"]+1
 reject_anchor(lambda:app_offset_bound(bad,top))
 # Symmetric bottom endpoint positive with original top 32 unchanged;
 # exact app offset=actual span independently binding.
 baseBottom=min(clip["bottom"],largepane["top"]+largepane["height"])
 botpeers=[dict(p,top=p["top"]-(717-(baseBottom-5))) for p in actual_peers]
 bot=endpoint_snapshot(botpeers,100,"bottom")
 must(scroll_viewport_snapshot(bot,9012,vf,[p["id"] for p in botpeers],actual_anchor)=="Fit","pure true bottom endpoint")
 bot_app=app_measure(botpeers,400);app_offset_bound(bot_app,bot)
 bad=copy.deepcopy(bot_app);bad["verticalOffset"]=399.5;reject_anchor(lambda:app_offset_bound(bad,bot))
 bad=copy.deepcopy(bot);bad["coverage"]["safe"]["top"]-=30;reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in botpeers],actual_anchor))
 # No special relief if existing nominal 32 already fits; fake endpoint
 # cannot just attach a relief to otherwise ordinary stable geometry.
 bad=endpoint_snapshot(moved,0,"top");reject_anchor(lambda:scroll_viewport_snapshot(bad,9012,vf,[p["id"] for p in moved],actual_anchor))
 print(f"ACTUAL #227 RED SHAPE + SYNTHETIC MEASURED APP/CLIENT ANCHOR CONTROLS PASS; {real_anchor_neg} negatives; no native claim")
 print(f"ACTUAL #226 GEOMETRY SHAPE + SYNTHETIC SCROLL PROOF CONTROLS PASS; {viewport_neg} negatives; no native claims")
 print(f"ADDITIONAL VIEWPORT/COUNTER CONTROLS PASS; {more} negatives; no actual native execution")
 print(f"PURE AGGREGATE CONTROLS PASS; 7 original trace + 3 absence/duplicate + {negatives} strict successor negatives ({numeric_negatives} numeric-schema, {parserNegatives} parser-receipt); no native claims")

if __name__=="__main__":
 ap=argparse.ArgumentParser();ap.add_argument("--self-test",action="store_true");ap.add_argument("--self-test-license",type=pathlib.Path);ap.add_argument("--raw-root",type=pathlib.Path);ap.add_argument("--expected-core",type=pathlib.Path);ap.add_argument("--manifest-sha256");ap.add_argument("--output",type=pathlib.Path);ap.add_argument("--check",action="store_true");ap.add_argument("--sharded",action="store_true");ns=ap.parse_args()
 if ns.self_test:
  must(ns.self_test_license is not None,"pure license controls require explicit exact public input")
  self_test(ns.self_test_license)
  must(len(load_roster(sys.modules[__name__]))==41,"exact 41 implemented affected additional native cases")
  import verify_features as feature_checks;feature_checks.self_test(sys.modules[__name__])
 else:
  must(ns.raw_root and ns.expected_core and ns.output and ns.manifest_sha256 and len(ns.manifest_sha256)==64,"missing raw verification parameters including independently pinned manifest SHA")
  result=main(ns.raw_root,ns.expected_core,ns.manifest_sha256,sharded=ns.sharded)
  if ns.check:
   eq(read(ns.output.parent,ns.output.name,16*MAX_JSON),result,"persisted strict aggregate exact replay")
   print("Persisted UTF-8 structural acceptance replay PASS; independent optical review still required.")
  else:
   with ns.output.open("x",encoding="utf-8",newline="\n") as f:json.dump(result,f,ensure_ascii=False,indent=2);f.write("\n")
   print("Native raw structural acceptance PASS, independent optical review still required.")
