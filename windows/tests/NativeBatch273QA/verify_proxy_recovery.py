"""Native-only raw verifier for two independent, closed proxy QA cases.
Never establishes real registry/WinInet/broker/TUN/web access."""
import re
SNAP=("live","read-stale","revision","replacement","close-pending")
REC=("local-retry","broker-retry","both-fail","foreign","unconfirmed","unexpected")
STAGES={"proxy-snapshot":SNAP,"proxy-recovery":REC}
MANUAL="The Windows HTTP proxy address exactly matches this Weave session; the HTTPS address does not exactly match."
RETIRED="The connection or network changed. Old proxy settings and local test results are cleared. Close and check again."
AUTO="Windows auto-detection or a proxy script is enabled and may select a different route."
TUN="In TUN mode, browsers may still use the Windows manual proxy. This compares the proxy address, not the TUN route."
CAVEAT="This is a local settings snapshot. No website was contacted. Browser policy, extensions and bypass rules can still change the route."
ANSWER="The local port answered a SOCKS5 handshake. No website was contacted. This does not identify the listener or verify internet access or TUN."
PENDING="Testing local port…"
BUTTON="Test local proxy port"
FAIL="Core stopped. System proxy recovery failed; check Windows Settings."
UNCONFIRMED="Core shutdown is unconfirmed. Check the service status."
ERROR="Core stopped, but system proxy recovery failed. Check Windows proxy settings. The recovery record was kept."
STOPPED="Local core stopped. Check that system networking has recovered."
JOURNAL="核心已停止；系统代理恢复失败，请在 Windows 设置中检查"
JOURNAL_UNCONFIRMED="核心停止尚未确认，请检查服务状态"
FIELDS=("comparison","time","tun","automatic","caveat","result")
def exact(got,want,agg,msg):
 agg.must(agg.held_json_equal(got,want),msg)
def backend(stage,initial=False):
 foreign=stage=="foreign";retry=stage in ("local-retry","broker-retry","both-fail")
 if initial:return dict(stage=stage,attempts=0,notifications=0,stops=0,exits=0,backupRetained=True,enabledKind="DWord",enabled=0 if foreign else 1,server="foreign.qa.invalid:8081" if foreign else "127.0.0.1:1",bypass="foreign.qa.invalid" if foreign else "<local>;localhost;127.*;10.*;192.168.*",history=[],adapter="closed-memory")
 restore=["attempt:1","read","restore-enable","read","restore-bypass","read","restore-server","notify:1"]
 confirmed=["broker-stop" if stage=="broker-retry" else "local-dispose","exit-before","exit-after","stop-confirmed"]
 if foreign:history=["attempt:1","read","notify:1","delete-backup"]+confirmed
 elif stage=="unexpected":history=["exit-before"]+restore+["exit-after"]
 elif stage=="unconfirmed":history=restore+["local-dispose","stop-unconfirmed"]
 else:history=restore+confirmed+["attempt:2","read","notify:2"]+([] if stage=="both-fail" else ["delete-backup"])
 return dict(stage=stage,attempts=2 if retry else 1,notifications=2 if retry else 1,stops=0 if stage=="unexpected" else 1,exits=0 if stage=="unconfirmed" else 1,backupRetained=stage in ("both-fail","unconfirmed","unexpected"),enabledKind="DWord" if foreign else "Missing",enabled=0 if foreign else None,server="foreign.qa.invalid:8081" if foreign else "prior.qa.invalid:8080",bypass="foreign.qa.invalid" if foreign else "prior.qa.invalid",history=history,adapter="closed-memory")
def counters(stage,snapshot):
 return dict(modals=int(snapshot),reads=int(snapshot),probes=int(snapshot and stage!="read-stale"),returns=int(stage=="live"),canceled=int(stage in ("revision","replacement","close-pending")),active=0,closed=int(snapshot),actions=int(not snapshot and stage!="unexpected"),actionReturns=int(not snapshot and stage!="unexpected"))
def field(text,visible=True):return dict(text=text,visible=visible)
def view(raw,stage,i,rev,phase,agg):
 agg.must(type(raw)is dict and set(raw)=={"phase","Stage","Ordinal","revision","primary","enabled","retired","canceled","comparison","time","tun","automatic","caveat","result","active"},"exact proxy actual modal schema")
 for k,v in dict(phase=phase,Stage=stage,Ordinal=i,revision=rev).items():exact(raw[k],v,agg,"actual fixed modal phase identity")
 rs=stage=="read-stale";is_retired=phase=="retired" or phase=="probe-drained" and stage in ("revision","replacement")
 closing=phase=="probe-drained" and stage=="close-pending"
 live_result=phase=="probe-drained" and stage=="live"
 exact(raw["enabled"],not(rs or is_retired or closing),agg,"actual eligible action only")
 exact(raw["retired"],rs or is_retired or closing,agg,"actual lease retirement")
 exact(raw["canceled"],is_retired or closing,agg,"actual owner cancellation")
 agg.must((raw["primary"] in ("",None) if rs else raw["primary"]==BUTTON) and agg.int_is(raw["active"])and (raw["active"] in (0,1) if phase=="retired" else raw["active"]==0),"actual bounded primary/active state")
 exact(raw["comparison"],field(RETIRED if rs or is_retired else MANUAL),agg,"actual comparison exact, no stale address")
 exact(raw["caveat"],field(CAVEAT),agg,"actual noninternet caveat")
 exact(raw["automatic"],None if rs else field("",False) if is_retired else field(AUTO),agg,"automatic cleared on retirement")
 exact(raw["tun"],field(TUN) if stage=="live" else None,agg,"actual synthetic TUN distinction")
 if rs:exact(raw["time"],None,agg,"no stale observation time")
 elif is_retired:exact(raw["time"],field("",False),agg,"actual prior timestamp removed")
 else:agg.must(type(raw["time"])is dict and set(raw["time"])=={"text","visible"} and agg.yes(raw["time"]["visible"]) and type(raw["time"]["text"])is str and re.fullmatch(r"Read completed: \d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2} [+-]\d{2}:\d{2} \(local settings at that time only\)",raw["time"]["text"]),"actual observation timestamp only")
 exact(raw["result"],field(ANSWER) if live_result else field(PENDING) if closing else field("",False),agg,"actual final local-only result or clear")
 return raw
def peer(p,pid,kind,name,agg,aid=None,enabled=True):
 agg.must(type(p)is dict and agg.int_is(p["pid"])and p["pid"]==pid and type(p["runtimeId"])is str and p["runtimeId"] and p["type"]==kind and p["name"]==name and type(p["enabled"])is bool and p["enabled"]is enabled and agg.no(p["offscreen"])and agg.held_rect(p) and (aid is None or p["id"]==aid),"actual exact distinct visible proxy peer")
def rank_list_state(snapshot,pid,agg,retired_prior=None):
 li=snapshot["list"];p=snapshot["peers"]
 agg.must(type(li)is dict and set(li)=={"id","name","pid","type","enabled","offscreen","runtimeId","left","top","width","height"} and li["id"]=="NodeQaReportRows" and li["type"]=="ControlType.List" and agg.int_is(li["pid"]) and li["pid"]==pid and type(li["runtimeId"])is str and li["runtimeId"] and li["runtimeId"]not in {x["runtimeId"]for x in p} and type(li["offscreen"])is bool,"actual distinct owned ranking list")
 if retired_prior is not None:
  rank_list_state(retired_prior,pid,agg)
  old=retired_prior["list"];prior=retired_prior["peers"]
  agg.must(snapshot["items"]==[] and len(p)==3 and len(retired_prior["items"])>0 and len(prior)>=5 and old["offscreen"] is False,"actual same prior live report now has no stale ranking rows")
  agg.must(all(agg.held_json_equal(li[k],old[k])for k in ("id","name","pid","type","enabled","runtimeId")),"actual retired list exact prior semantic owner")
  agg.must(all(agg.held_json_equal(p[i][k],prior[i][k])for i in range(3)for k in ("id","pid","type","enabled","runtimeId")),"actual same retired dialog/context/close owner")
 if li["offscreen"]:
  agg.must(retired_prior is not None and (li["left"],li["top"],li["width"],li["height"])==("Infinity","Infinity","-Infinity","-Infinity"),"actual exact retired empty-list Rect.Empty sentinel only")
 else:
  agg.must(all(agg.finite_coord(li[k])for k in ("left","top","width","height")) and li["width"]>=0 and li["height"]>=0,"actual ranking list finite nonnegative geometry")

def rank_capture_ready(snapshot,agg):
 # Only the original two live ranking fixtures, with all already validated
 # peers and exact list ownership/visibility. No new geometry tolerance.
 items=snapshot["items"];agg.must(len(items) in (2,3) and len(snapshot["peers"])==3+2*len(items),"actual fixed live ranking fixture roster")
 li=snapshot["list"];m=snapshot["peers"][0]
 if not (li["width"]>0 and li["height"]>0 and li["left"]>=m["left"] and li["top"]>=m["top"] and li["left"]+li["width"]<=m["left"]+m["width"] and li["top"]+li["height"]<=m["top"]+m["height"]):return False
 edge=li["top"]
 for it in items:
  r=it["row"];t=it["text"]
  if not (r["left"]==li["left"] and r["width"]==li["width"] and r["top"]==edge and r["top"]+r["height"]<=li["top"]+li["height"] and t["left"]>=r["left"] and t["top"]>=r["top"] and t["left"]+t["width"]<=r["left"]+r["width"] and t["top"]+t["height"]<=r["top"]+r["height"]):return False
  edge=r["top"]+r["height"]
 return edge==li["top"]+li["height"]

def dynamic_open_spec(label,kind,retired_prior):
 if retired_prior is not None:return None
 if kind=="ranking" and label in ("node-quality-2-filtered-report-modal","node-quality-6-full-report-retire-modal"):return "NodeQaReportDialog","节点质量排行"
 if kind=="proxy" and label in tuple(f"proxy-{i}-{s}-opened" for i,s in enumerate(SNAP,1)):return "ProxyQaDialog","Windows proxy snapshot"
 if kind=="journal" and label=="proxy-6-unexpected-journal":return "ProxyQaJournalDialog","Connection events"
 return None

def dynamic_initial_window(q,spec,pid,hwnd,frame,first,frequency,agg):
 ident,title=spec
 agg.must(type(q)is dict and set(q)==set("schema id title ownedPid ownedHwnd frequency startMs endMs budgetMs intervalMs samples complete failure".split()) and q["schema"]=="dynamic-modal-initial-window-v44" and (q["id"],q["title"])==spec,"actual scoped newly opened modal")
 agg.must(agg.int_is(q["ownedPid"])and q["ownedPid"]==pid and agg.int_is(q["ownedHwnd"])and q["ownedHwnd"]==hwnd and agg.int_is(q["frequency"])and q["frequency"]==frequency and q["frequency"]>0 and agg.int_is(q["budgetMs"])and q["budgetMs"]==6000 and agg.int_is(q["intervalMs"])and q["intervalMs"]==75 and agg.yes(q["complete"])and q["failure"]is None,"actual initial modal owner and original budget")
 a,z=q["startMs"],q["endMs"];rows=q["samples"]
 agg.must(agg.finite_coord(a)and agg.finite_coord(z)and 0<=a<=z and z-a<=6000 and type(rows)is list and 1<=len(rows)<=80 and z<=first["elapsedMs"],"actual bounded chronological initial modal discovery")
 current=None;named=False;prev=a
 for i,r in enumerate(rows):
  agg.must(type(r)is dict and set(r)==set("elapsedMs ownedHwnd frame phase peer".split())and agg.finite_coord(r["elapsedMs"])and prev<=r["elapsedMs"]<=z and agg.int_is(r["ownedHwnd"])and r["ownedHwnd"]==hwnd and agg.held_json_equal(r["frame"],frame),"actual initial modal exact owned frame on every read")
  prev=r["elapsedMs"];p=r["peer"]
  if p is None:
   agg.must(current is None and r["phase"]=="missing" and i<len(rows)-1,"actual modal cannot disappear after known identity")
   continue
  agg.must(type(p)is dict and set(p)==set("id name pid type enabled offscreen runtimeId left top width height".split())and p["id"]==ident and p["type"]=="ControlType.Window"and agg.int_is(p["pid"])and p["pid"]==pid and type(p["runtimeId"])is str and 0<len(p["runtimeId"].strip())<=256 and (current is None or current==p["runtimeId"])and type(p["enabled"])is type(p["offscreen"])is bool and (p["name"]==title or p["name"]=="" and not named),"actual exact initial semantic/identity")
  current=p["runtimeId"];named=named or p["name"]==title
  if p["offscreen"]:
   empty=tuple(p[k]for k in ("left","top","width","height"))==("Infinity","Infinity","-Infinity","-Infinity")
   agg.must(r["phase"]=="unrealized" and i<len(rows)-1 and (agg.held_rect(p)or empty),"actual only initial hidden finite or exact sentinel")
  else:
   agg.must(r["phase"]=="visible" and i==len(rows)-1 and p["enabled"]and p["name"]==title,"actual first visible window ends initial discovery")
   agg.absolute_peer(p,frame)
   view=first["snapshot"];peer0=view["peers"][0]if type(view)is dict else view[0]
   agg.must(agg.held_json_equal(p,peer0),"actual exact initial/complete modal owner, semantics and geometry handoff")
 agg.must(rows[-1]["phase"]=="visible","actual visible initial modal required")

def dynamic_modal_settle(root,label,kind,before,after,pid,agg,retired_prior=None):
 # Independently compare all raw owned readings, not a producer boolean.
 # Final screenshot/body semantics are still verified by the original caller.
 j=agg.read(root,label+"-modal-settle.json")
 keys={"schema","label","kind","complete","captureStarted","captureCompleted","failurePhase","samples","rejectedPrechecks","before","after"}
 spec=dynamic_open_spec(label,kind,retired_prior)
 if spec is not None:keys.add("initialWindow")
 if retired_prior is not None:
  agg.must(kind=="ranking" and agg.held_json_equal(j.get("retiredPrior"),retired_prior),"actual retired settlement bound to its original proved live modal")
  keys.add("retiredPrior")
 agg.must(type(j)is dict and set(j)==keys and j["schema"]=="dynamic-modal-settle-v37" and j["label"]==label and j["kind"]==kind and kind in ("ranking","proxy","journal") and j["complete"] is j["captureStarted"] is j["captureCompleted"] is True and j["failurePhase"] is None,"actual complete single dynamic modal capture journal")
 initial=agg.viewport(root,pid);frame=initial["frame"];hwnd=initial["ownedHwnd"]
 # The unchanged original optical proof reader independently checks the PNG,
 # full shot schema and all expected anchor bounds; also bind its exact
 # captured frame/owner to this continuous pre-/post-read proof.
 captured=agg.read(root,label+".uia.json")
 expected_peers=before["peers"] if kind=="ranking" else before
 agg.must(agg.int_is(captured["ownedHwnd"]) and captured["ownedHwnd"]==hwnd and agg.held_json_equal(captured["frame"],frame) and agg.held_json_equal(captured["peers"],expected_peers),"actual single screenshot exact settled owner/frame/peers")
 samples=j["samples"]
 agg.must(type(samples)is list and 3<=len(samples)<=32,"actual bounded complete dynamic modal settlement samples")
 if spec is not None:dynamic_initial_window(j["initialWindow"],spec,pid,hwnd,frame,samples[0],agg.read(root,"app-ready.json")["frequency"],agg)
 rows=[*samples,j["before"],j["after"]];prior=-1
 identities=[];keys=[];ready=[]
 for r in rows:
  agg.must(type(r)is dict and set(r)=={"elapsedMs","ownedHwnd","frame","frameBefore","snapshot"} and agg.finite_coord(r["elapsedMs"]) and r["elapsedMs"]>=prior and agg.int_is(r["ownedHwnd"]) and r["ownedHwnd"]==hwnd and agg.held_json_equal(r["frame"],frame) and agg.held_json_equal(r["frameBefore"],{"ownedHwnd":hwnd,"frame":frame}),"actual chronological full owned modal frame proof before/after every read")
  prior=r["elapsedMs"];v=r["snapshot"]
  if kind=="ranking":
   agg.must(type(v)is dict and set(v)=={"peers","context","items","list"} and type(v["peers"])is list and type(v["items"])is list and len(v["peers"])==3+2*len(v["items"]) and agg.held_json_equal(v["context"],v["peers"][1]),"actual rank sample complete context/row roster")
   shown=v["peers"];allp=[*shown,v["list"]]
   for i,x in enumerate(v["items"]):
    agg.must(type(x)is dict and set(x)=={"row","text"} and agg.held_json_equal([x["row"],x["text"]],shown[3+2*i:5+2*i]),"actual rank sample row/context exact join")
  else:
   agg.must(type(v)is list,"actual dynamic modal sample peer rows");shown=allp=v
  agg.must(3<=len(shown)<=24 and 3<=len(allp)<=24 and all(type(x)is dict and set(x)=={"id","name","pid","type","enabled","offscreen","runtimeId","left","top","width","height"} and type(x["id"])is type(x["name"])is type(x["type"])is str and type(x["enabled"])is bool and type(x["offscreen"])is bool and agg.int_is(x["pid"]) and x["pid"]==pid and type(x["runtimeId"])is str and x["runtimeId"] for x in allp)and len({x["runtimeId"]for x in allp})==len(allp),"actual modal visible exact owner and distinct semantic runtime identities")
  m=shown[0];agg.must(m["type"]=="ControlType.Window" and m["enabled"] is True,"actual dynamic modal root")
  for x in shown:
   agg.must(x["offscreen"] is False,"actual capture peer visible")
   agg.absolute_peer(x,frame);agg.must(x["left"]>=m["left"] and x["top"]>=m["top"] and x["left"]+x["width"]<=m["left"]+m["width"] and x["top"]+x["height"]<=m["top"]+m["height"],"actual modal peer within modal, no clipping")
  if kind=="ranking":rank_list_state(v,pid,agg,retired_prior)
  ready.append(rank_capture_ready(v,agg) if kind=="ranking" and retired_prior is None else True)
  identities.append([{k:x[k]for k in ("id","name","pid","type","enabled","offscreen","runtimeId")}for x in allp])
  keys.append(v)
 agg.must(all(agg.held_json_equal(identities[0],i)for i in identities),"no replacement, wrong text/type, owner, or realization substitution before capture")
 agg.must(j["before"]["elapsedMs"]-samples[0]["elapsedMs"]<=2500 and samples[-1]["elapsedMs"]<=j["before"]["elapsedMs"],"actual strict 2.5s pre-settle window")
 # Every eligible triple must immediately receive the mandatory pre-read.
 # A nonmatching same-identity geometry before capture is its own indexed
 # sample; no earlier confirmed opportunity may be skipped. The final
 # pre-read is exact and followed by the one immutable capture/post proof.
 rejected=j["rejectedPrechecks"]
 agg.must(type(rejected)is list and all(agg.int_is(i) and 3<=i<len(samples)for i in rejected)and rejected==sorted(set(rejected)),"actual unique ordered rejected precheck sample indices")
 expected=[]
 for i in range(2,len(samples)):
  tail=1;k=i
  while k>0 and ready[k] and ready[k-1] and agg.held_json_equal(keys[k],keys[k-1]):tail+=1;k-=1
  eligible=ready[i] and tail>=3 and samples[i]["elapsedMs"]-samples[k]["elapsedMs"]>=150
  if i==len(samples)-1:
   agg.must(eligible,"actual final three identical samples over at least 150ms")
  elif eligible:
   agg.must(not agg.held_json_equal(keys[i],keys[i+1]),"actual earlier eligible triple must have adverse geometry pre-read, not skipped capture")
   expected.append(i+1)
 agg.must(rejected==expected,"actual every earlier eligible triple owns its immediately following rejected precheck")
 agg.must(ready[-2] and ready[-1],"actual complete live ranking tiles the exact owned list across capture")
 agg.must(agg.held_json_equal(samples[-1]["snapshot"],j["before"]["snapshot"])and agg.held_json_equal(j["before"]["snapshot"],before) and agg.held_json_equal(j["after"]["snapshot"],after) and agg.held_json_equal(before,after),"actual stable sample, immediately pre and post capture exact original receipt")

def capture(root,row,label,pid,agg,screen,inside,modal=None,pending=None):
 agg.must(type(row)is dict and set(row)==({"label","before","after","pending"}if modal is not None else {"label","before","after"})and row["label"]==label and agg.held_json_equal(row["before"],row["after"]),"actual stable complete screenshot peers")
 p=row["before"];agg.must(type(p)is list and len(p)>0 and len({x["runtimeId"]for x in p})==len(p),"actual distinct capture peers")
 if modal is not None:
  exact(row["pending"],pending,agg,"actual pending capture flag")
  peer(p[0],pid,"ControlType.Window","Windows proxy snapshot",agg,"ProxyQaDialog")
  expected=[]
  for k in FIELDS:
   value=field(PENDING)if pending and k=="result" else modal[k]
   if value and value["visible"]:expected.append(("ProxyQa"+k.title(),value["text"]))
  agg.must(len(p)==2+len(expected)+bool(modal["primary"]),"actual no stale or missing modal peer")
  for j,(aid,name) in enumerate(expected,1):peer(p[j],pid,"ControlType.Text",name,agg,aid)
  if modal["primary"]:peer(p[-2],pid,"ControlType.Button",BUTTON,agg,enabled=not pending and modal["enabled"])
  peer(p[-1],pid,"ControlType.Button","Close",agg)
  for q in p:inside(q,p[0],agg)
 screen(root,label,pid,p,agg)
 if modal is not None:dynamic_modal_settle(root,label,"proxy",row["before"],row["after"],pid,agg)
 return p
def trace_check(tr,mode,rows,states,armed,agg):
 life={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 actual=[e for e in tr if e["kind"] not in life]
 agg.must(all(type(e)is dict and set(e)=={"kind","tick","operation","value"} and agg.int_is(e["tick"])and e["tick"]>0 and agg.int_is(e["operation"])and e["operation"]==0 for e in tr),"exact owned trace schema")
 lifecycle=[next(e for e in tr if e["kind"]==x)for x in ("fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler")]
 agg.must(all(sum(e["kind"]==x for e in tr)==1 for x in life-{"ambient-network-check-suppressed"})and all(lifecycle[i]["tick"]<=lifecycle[i+1]["tick"]for i in range(4))and all(e["value"]is None for e in tr if e["kind"]in life-{"fresh-synthetic-seed"}),"actual exact guarded startup and normal close")
 exact(lifecycle[0]["value"],dict(profiles=3,nodes=4,routes=1,preferences=True),agg,"exact synthetic seed")
 cursor=0
 def event(kind,value):
  nonlocal cursor
  e=actual[cursor];cursor+=1
  agg.must(e["kind"]=="proxy-"+kind and lifecycle[2]["tick"]<=e["tick"]<=lifecycle[3]["tick"],"actual exact closed operation trace")
  exact(e["value"],value,agg,"actual exact typed proxy trace fields")
 for i,(stage,r,state,a) in enumerate(zip(STAGES[mode],rows,states,armed),1):
  base={"Stage":stage,"Ordinal":i}
  if mode=="proxy-snapshot":
   event("modal-begin",dict(base,revision=a["Revision"]))
   event("read-start",dict(base,port=1))
   event("read-return",dict(base,manual="HttpOnlyWeave",automatic=True))
   if stage!="read-stale":
    event("probe-start",dict(base,port=1,callerPending=True))
    if stage=="live":event("probe-return",dict(base,outcome="Answered"))
    else:event("probe-canceled",dict(base,callerCancelled=True))
    event("probe-adapter-drained",dict(base,active=0))
  elif stage!="unexpected":
   event("stop-action",base);event("stop-action-return",dict(base,status=state["modelStatus"],message=state["message"],connected=False,busy=False))
  else:
   e=actual[cursor];v=e["value"]
   agg.must(set(v)=={"count","first","status"}and agg.int_is(v["count"])and 1<=v["count"]<=64 and v["first"]==r["journal"]["peers"][2]["name"]and v["status"]=="Session status only. Destinations are not recorded.","actual unexpected exit diagnostic journal presentation")
   event("journal-open",v);event("journal-close",{"actual":True})
 agg.must(cursor==len(actual),"no extra closed proxy operations")
def check(root,case,pid,initial,ready,post,agg,screen,inside):
 mode=ready["mode"];stages=STAGES[mode];snapshot=mode=="proxy-snapshot"
 raw=agg.read(root,"proxy-recovery-checks.json");rows=raw["rows"]
 agg.must(set(raw)=={"mode","rows","complete"}and raw["mode"]==mode and type(rows)is list and len(rows)==len(stages),"actual full proxy stage ledger")
 first=agg.read(root,"app-proxy-armed.json")
 agg.must(set(first)=={"mode","stages","frequency"}and first["mode"]==mode and first["stages"]==list(stages)and agg.int_is(first["frequency"])and first["frequency"]>0,"actual exact proxy stage clock/roster")
 ipc={"viewport-ready.ack":b"viewport-ready"};states=[];arms=[];last=-1
 for i,(stage,r) in enumerate(zip(stages,rows),1):
  sig=f"proxy-{i}-{stage}";a=agg.read(root,"app-"+sig+"-armed.json");s=agg.read(root,"app-"+sig+".json");states.append(s);arms.append(a)
  agg.must(set(r)=={"stage","ordinal","sig","action","opened","held","test","during","injected","final","close","status","journal"},"exact stage evidence fields")
  exact([r["stage"],r["ordinal"],r["sig"]],[stage,i,sig],agg,"stage driver identity")
  rev=a["Revision"];agg.must(agg.int_is(rev)and rev>last,"actual new stage revision")
  exact(a,dict(stage=stage,ordinal=i,Revision=rev,port=1,tun=stage=="live",connected=True,preview=False,backend=None if snapshot else backend(stage,True)),agg,"actual stage setup")
  advance=int(stage in ("read-stale","revision","replacement") or not snapshot)
  agg.must(set(s)=={"stage","ordinal","revision","connected","preview","modalOpen","probeCleared","modelStatus","status","message","journal","counters","backend","requests","forbidden"}and type(s["status"])is str and type(s["message"])is str and type(s["journal"])is list and len(s["journal"])<=5 and all(type(x)is str for x in s["journal"]),"actual stage raw shape")
  for k,v in dict(stage=stage,ordinal=i,revision=rev+advance,connected=snapshot,preview=False,modalOpen=False,probeCleared=True,counters=counters(stage,snapshot),backend=None if snapshot else backend(stage),requests=0,forbidden=0).items():exact(s[k],v,agg,"actual settled stage "+k)
  last=s["revision"]
  ipc[sig+".request"]=sig.encode();ipc[sig+".ack"]=(sig+"-captured").encode()
  if snapshot:
   action=r["action"];peer(action,pid,"ControlType.Button","Check Windows proxy",agg,"CheckWindowsProxy");agg.held_viewport_proof(action,pid,True,initial)
   q=view(agg.read(root,"app-"+sig+"-opened.json"),stage,i,rev,"opened",agg)
   opened=capture(root,r["opened"],sig+"-opened",pid,agg,screen,inside,q,False)
   close_source=opened
   if stage!="live":
    exact(r["held"],dict(kind="read" if stage=="read-stale" else "probe",pending=True),agg,"actual held operation")
    exact(r["held"],agg.read(root,"app-"+sig+"-held.json"),agg,"actual raw held identity")
   else:exact(r["held"],None,agg,"no invented hold")
   if stage in ("read-stale","revision","replacement"):
    inj=dict(stage=stage,before=rev,after=rev+1,sameReference=stage!="replacement",held=True,modalOpen=True)
    exact(r["injected"],inj,agg,"actual exact supersession identity")
    exact(r["injected"],agg.read(root,"app-"+sig+"-injected.json"),agg,"exact raw supersession identity")
    ipc[sig+".inject"]=(sig+"-inject").encode()
   else:exact(r["injected"],None,agg,"no invented owner change")
   if stage=="read-stale":
    for k in ("test","during","final"):exact(r[k],None,agg,"stale initial read no action/observation")
   else:
    exact(r["test"],opened[-2],agg,"actual exact test action")
    drained=view(agg.read(root,"app-"+sig+"-probe-drained.json"),stage,i,rev,"probe-drained",agg)
    if stage=="live":
     exact(r["during"],None,agg,"no invented live pending")
     close_source=capture(root,r["final"],sig+"-result",pid,agg,screen,inside,drained,False)
    else:
     close_source=capture(root,r["during"],sig+"-pending",pid,agg,screen,inside,q,True)
     if stage!="close-pending":
      retired=view(agg.read(root,"app-"+sig+"-retired.json"),stage,i,rev,"retired",agg)
      close_source=capture(root,r["final"],sig+"-retired",pid,agg,screen,inside,retired,False)
     else:exact(r["final"],None,agg,"closing pending has no invented final view")
   exact(r["close"],close_source[-1],agg,"same actual modal close control")
   exact(agg.read(root,"app-"+sig+"-closed.json"),dict(drained=True,canceled=True,cleared=True,closing=True,active=0),agg,"actual canceled task/owner drained")
   for k in ("status","journal"):exact(r[k],None,agg,"no unrelated recovery view")
  else:
   if stage!="unexpected":
    peer(r["action"],pid,"ControlType.Button","Disconnect",agg,"ProxyQaConnect");agg.held_viewport_proof(r["action"],pid,True,initial)
   else:exact(r["action"],None,agg,"actual unexpected not manual stop");ipc[sig+".inject"]=(sig+"-inject").encode()
   status=FAIL if stage in ("both-fail","unexpected") else UNCONFIRMED if stage=="unconfirmed" else "Disconnected"
   msg=ERROR if stage=="both-fail" else "Synthetic core shutdown unconfirmed." if stage=="unconfirmed" else STOPPED
   exact(s["modelStatus"],status,agg,"actual truthful recovery outcome")
   exact(s["status"],"Disconnected",agg,"actual disconnected header")
   agg.must(s["journal"]and s["journal"][0]==(JOURNAL if stage in ("both-fail","unexpected") else JOURNAL_UNCONFIRMED if stage=="unconfirmed" else "未连接"),"actual newest recovery journal key")
   p=capture(root,r["status"],sig+"-status",pid,agg,screen,inside)
   agg.must(len(p)==(1 if stage=="unexpected" else 2),"actual exact feedback roster")
   peer(p[0],pid,"ControlType.Text","Disconnected",agg,"ProxyQaStatus")
   if stage!="unexpected":
    exact(s["message"],msg,agg,"actual stop handler feedback")
    peer(p[1],pid,"ControlType.Text",msg,agg,"TypedQaMessage");exact(r["journal"],None,agg,"no unrelated journal action")
   else:
    j=r["journal"];agg.must(set(j)=={"open","label","peers","after"}and agg.held_json_equal(j["peers"],j["after"])and j["label"]==sig+"-journal"and len(j["peers"])==4 and len({x["runtimeId"]for x in j["peers"]})==4,"actual distinct journal modal/row")
    peer(j["open"],pid,"ControlType.Button","Session events",agg,"OpenSessionEvents");agg.held_viewport_proof(j["open"],pid,True,initial)
    q=j["peers"];peer(q[0],pid,"ControlType.Window","Connection events",agg,"ProxyQaJournalDialog")
    agg.must(re.fullmatch(r"\d{2}:\d{2}:\d{2}    "+re.escape(FAIL),q[2]["name"])is not None,"actual latest journal failure row")
    peer(q[1],pid,"ControlType.ListItem",q[1]["name"],agg);peer(q[2],pid,"ControlType.Text",q[2]["name"],agg);peer(q[3],pid,"ControlType.Button","Close",agg)
    for x in q:inside(x,q[0],agg)
    inside(q[2],q[1],agg);screen(root,j["label"],pid,q,agg)
    dynamic_modal_settle(root,j["label"],"journal",j["peers"],j["after"],pid,agg)
   for k in ("opened","held","test","during","injected","final","close"):exact(r[k],None,agg,"no unrelated snapshot operation")
 done=dict(mode=mode,stages=len(stages),requests=0,forbidden=0,traceFailures=0)
 exact(raw["complete"],done,agg,"actual exact proxy case completion")
 exact(agg.read(root,"app-proxy-complete.json"),done,agg,"actual case completion exact app")
 trace_check(agg.trace(root,"typed-refresh-native-trace.jsonl"),mode,rows,states,arms,agg)
 agg.check_ipc_signals(root,ipc)
 return dict(mode=mode,stages=len(stages),closedSyntheticOnly=True,realRegistry=False,realCore=False,realNetwork=False,realWinUIOpticalReviewRequired=True)
