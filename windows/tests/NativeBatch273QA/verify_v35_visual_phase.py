"""V35 diagnostic-only strict raw checks.
The six completed original stage predicates are the exact V34.1 functions
with only the finite slice and original full armed roster changed. The last
ordered endpoint retirement is verified separately, not hidden from the trace.
No physical input or original seven-stage/native60 credit.
"""
import verify_app_visual_hit as visual
from verify_extended_native import (EXACT_SPECS,NODE_QA_STEPS,NODE_QA_INJECT,NODE_QA_TRIAL,NODE_QA_RETIRED,
 node_qa_profiles,node_qa_same,node_qa_state,node_qa_stage,node_qa_physical,node_qa_delivery,
 node_qa_peer_shot,node_qa_reportshot,node_qa_passive,node_qa_menu,node_qa_toast,
 review_screen,review_inside,features,proxy)

def node_qa_trace_prefix_exact(tr,mode,states,driver,agg):
 steps=NODE_QA_STEPS[mode][:6];d=node_qa_profiles(states[0][0],"durable",agg);good=d["QA Good"];ids={x["Name"]:x["Id"]for x in good["nodes"]}
 lifecycle={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 probeKinds={"armed","endpoint","begin","plan","run","progress","attempt-start","attempt-return","attempt-cancel","release","progress-held","progress-released","same-endpoint-revision","report-published","report-retired","modal-open","modal-retired","modal-close","end"}
 selectionKinds={"armed","node-highlight","library-click","node-click","node-enter","menu-open","menu-copy","clipboard","menu-closed-held","menu-aba-release","menu-set"}
 allowed=lifecycle|{"node-qa-"+k for k in (probeKinds if mode=="node-quality-selection"else selectionKinds)}
 agg.must(type(tr)is list and all(type(e)is dict and set(e)=={"kind","tick","operation","value"}and e["kind"]in allowed and agg.int_is(e["tick"])and e["tick"]>0 and agg.int_is(e["operation"])and e["operation"]==0 for e in tr),"actual finite closed QA trace")
 def indexes(k):return [i for i,e in enumerate(tr)if e["kind"]==k]
 life=["fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler"]
 ix=[indexes(k)for k in life];agg.must(all(len(x)==1 for x in ix),"actual exact seed and lifecycle")
 start=ix[2][0];stop=ix[3][0];agg.must([x[0]for x in ix]==sorted(x[0]for x in ix)and tr[ix[0][0]]["value"]=={"profiles":3,"nodes":6,"routes":1,"preferences":True}and all(tr[x[0]]["value"]is None for x in ix[1:]),"actual only exact owned synthetic lifecycle")
 anchors=indexes("node-qa-armed");agg.must(len(anchors)==len(steps),"actual stage arms")
 consumed=set()
 for k,(stage,action,query)in enumerate(steps):
  lo=anchors[k];hi=anchors[k+1]if k+1<len(anchors)else stop
  a,b=states[k];r=driver[k]
  agg.must(start<lo<hi<=stop,"actual stage inside owned app")
  events=[(i,e)for i,e in enumerate(tr)if lo<=i<hi and e["kind"]not in lifecycle]
  def vals(kind):
   result=[]
   for i,e in events:
    if e["kind"]!="node-qa-"+kind:continue
    v=e["value"];agg.must(type(v)is dict and set(v)=={"stage","detail"}and v["stage"]==stage,"actual scoped node event")
    consumed.add(i);result.append((i,v["detail"]))
   return result
  def one(kind):out=vals(kind);agg.must(len(out)==1,"actual once "+stage+"/"+kind);return out[0]
  arm=one("armed");agg.eq(arm[1],{"Name":stage,"Action":action,"Query":query},"actual exact armed scope")
  if action=="probe":
   begin=one("begin");plan=one("plan");end=one("end")
   agg.must(arm[0]<begin[0]<plan[0]<end[0]and begin[1]=={"filtered":stage!="full"}and end[1]=={"actual":True},"actual exact probe begin/plan/end")
   pp=plan[1];subject=d["QA Bad"]if stage=="invalid"else good
   agg.must(pp["Id"]==subject["Id"]and pp["Name"]==subject["Name"]and pp["filtered"]is (stage!="full")and pp["query"]==query and agg.int_is(pp["catalog"])and pp["catalog"]==len(subject["nodes"]),"actual frozen plan subject/filter/catalog")
   want=NODE_QA_TRIAL.get(stage,{})
   if stage=="invalid":agg.must(pp["failure"]=="InvalidCatalog"and pp["nodes"]is None,"actual hidden duplicate preflight rejects whole catalog")
   else:
    run=one("run");agg.must(plan[0]<run[0]<end[0]and pp["failure"]=="None"and [n["RawName"]for n in pp["nodes"]]==[n["Name"]for n in good["nodes"]if n["Name"]in want]and all(n["Id"]==ids[n["RawName"]]for n in pp["nodes"]),"actual exact captured cohort and stable IDs")
   begins=vals("attempt-start");returns=vals("attempt-return");cancels=vals("attempt-cancel")
   got={(x["raw"],x["attempt"]):(i,x)for i,x in begins}
   expected={(n,i)for n,c in want.items()for i in range(1,c+1)}
   agg.must(set(got)==expected and len(got)==len(begins)and all(agg.int_is(x["attempt"])and x["Id"]==good["Id"]and x["nodeId"]==ids[x["raw"]]and x["controller"]=="weave-"+good["Id"]+"::"+x["raw"]and x["endpoint"]==a["endpoint"]and x["revision"]==a["revision"] and x["held"]is (stage!="full"and x["raw"]=="fixed-main"and x["attempt"]==1)and plan[0]<i<end[0]for i,x in begins),"actual only exact scoped Core invocation per planned identity/round")
   returned={(x["raw"],x["attempt"]):(i,x)for i,x in returns};cancelled={(x["raw"],x["attempt"]):(i,x)for i,x in cancels}
   agg.must(len(returned)==len(returns)and len(cancelled)==len(cancels)and set(returned)|set(cancelled)==expected and not(set(returned)&set(cancelled)),"actual closed every attempted worker")
   for key,(i,x)in returned.items():
    name,attempt=key;delay=None if name=="fixed-chain"else ([40,30,20]if stage=="full"else[20,40,30])[attempt-1]if name=="fixed-main"else[90,100,110][attempt-1]
    agg.must(x["Id"]==good["Id"]and x["nodeId"]==ids[name]and agg.held_json_equal(x["delay"],delay)and got[key][0]<i<end[0],"actual typed exact per-attempt delay/failure")
    if attempt>1:agg.must(all(got[key][0]>j for (n,prev),(j,_)in returned.items()if prev==attempt-1),"actual next round only after entire preceding answers")
   for key,(i,x)in cancelled.items():agg.must(x["Id"]==good["Id"]and x["nodeId"]==ids[key[0]]and agg.yes(x["tokenCancelled"])and got[key][0]<i<end[0],"actual original held worker cancelled, no fabricated failure report")
   if stage in ("cancel","stale-worker"):agg.eq(set(cancelled),{("fixed-main",1)},"actual held worker alone cancelled")
   else:agg.must(not cancels,"actual no unexpected cancelled workers")
   if stage in ("filtered","cancel","stale-worker"):
    held=r["held"];agg.must(held["stage"]==stage and held["Id"]==good["Id"]and held["nodeId"]==ids["fixed-main"]and agg.int_is(held["attempt"])and held["attempt"]==1 and held["endpoint"]==a["endpoint"]and held["revision"]==a["revision"]and agg.int_is(held["begin"])and agg.int_is(held["frequency"])and held["frequency"]>0,"actual original held worker identity")
   if stage=="filtered":
    x=one("release");agg.must(got[("fixed-main",1)][0]<x[0]<returned[("fixed-main",1)][0]and x[1]=={"actual":True},"actual filter changed before release without expanding plan")
   if stage=="stale-worker":
    hold=one("progress-held");rev=one("same-endpoint-revision");rel=one("progress-released")
    agg.must(returned[("fixed-chain",1)][0]<hold[0]<rev[0]<rel[0]<end[0] and rev[1]=={"id":a["endpoint"],"before":a["revision"],"after":b["revision"]}and rel[1]["before"]==rel[1]["after"],"actual held original progress closure did not repaint after network revision")
   pr=vals("progress");last=-1;total=len(expected)if stage not in ("cancel","stale-worker")else 3 if stage=="cancel"else 6
   for i,x in pr:
    agg.must(plan[0]<i<end[0]and agg.int_is(x["complete"])and agg.int_is(x["total"])and x["total"]==total and last<x["complete"]<=total and type(x["text"])is str and x["text"].endswith(f"测速进度 {x['complete']} / {total} 次尝试"),"actual monotonic confirmed progress for captured total")
    last=x["complete"]
   if stage in ("filtered","full"):
    pub=one("report-published");agg.must(pub[0]<end[0]and all(i<pub[0]for i,_ in returns)and agg.held_json_equal(pub[1],b["report"]),"actual ranking only after all matched worker completions")
   if stage=="stale-worker":agg.must(one("report-retired")[1]=={"id":a["report"]["id"]},"actual old report retired on same-reference network change")
  elif action=="report":
   opened=one("modal-open");closed=one("modal-close")
   agg.must(arm[0]<opened[0]<closed[0]and closed[1]=={"actual":True} and opened[1]["report"]==a["report"]["id"]and opened[1]["context"]==a["report"]["context"]and opened[1]["rowCount"]==len(a["report"]["rows"]),"actual one real ranking modal bound to current immutable report")
   if stage=="full-report-retire":
    ep=one("endpoint");rv=one("report-retired");rv0=one("modal-retired")
    agg.must(opened[0]<ep[0]<rv[0]<rv0[0]<closed[0]and ep[1]=={"active":True,"id":b["endpoint"],"revision":b["revision"],"port":0,"providers":3}and rv[1]=={"id":a["report"]["id"]}and rv0[1]=={"context":NODE_QA_RETIRED,"rowCount":0},"actual same-value new endpoint clears exact old modal before actual close")
  elif action=="selection":
   for i,x in vals("node-highlight"):
    agg.must(x["highlight"]is None or x["highlight"]in ids.values(),"actual valid Good node highlight")
   click=vals("library-click")
   if stage=="range":agg.must(all(agg.yes(x["modified"])and x["current"]==good["Id"]for _,x in click),"actual modified management interaction does not select exit")
   else:agg.must(not click,"no unexpected library activation")
   if stage=="right-copy":
    menu=one("menu-open");copy=one("menu-copy");clip=one("clipboard")
    agg.must(menu[0]<copy[0]<clip[0]and menu[1]["profile"]==good["Id"]and menu[1]["node"]==ids["fixed-chain"]and agg.yes(menu[1]["position"])and copy[1]=={"id":ids["fixed-chain"],"current":ids["fixed-main"]} and agg.held_json_equal(clip[1],{"text":"fixed-chain","history":False,"roaming":False,"actualSystemClipboard":False,"ack":True}),"actual right-click copy of current exact target with no default edit or OS clipboard")
   if stage in ("click","enter"):
    n="fixed-chain"if stage=="click"else"other-node";event=one("node-"+stage)
    agg.must(agg.held_json_equal(event[1],{"id":ids[n],"selected":True,"current":ids[n]}),"actual deliberate real explicit action chose current stable node")
   if stage=="menu-aba":
    menus=vals("menu-open");hold=one("menu-closed-held");release=one("menu-aba-release");set0=one("menu-set")
    agg.must(len(menus)==2 and menus[0][1]["node"]==ids["fixed-main"] and menus[1][1]["node"]==ids["fixed-chain"]and all(x["profile"]==good["Id"]and agg.int_is(x["id"])and agg.yes(x["position"])for _,x in menus)and menus[0][1]["id"]!=menus[1][1]["id"] and menus[0][0]<hold[0]<menus[1][0]<release[0]<set0[0]and hold[1]=={"serial":menus[0][1]["id"],"actual":True}and release[1]=={"serial":menus[0][1]["id"],"sameNewOwner":True,"currentNode":ids["fixed-chain"]} and set0[1]=={"id":ids["fixed-chain"],"current":ids["fixed-chain"]},"actual old native close callback cannot clear exact replacement menu")
  if stage=="filtered":agg.must(one("endpoint")[1]=={"active":True,"id":a["endpoint"],"revision":a["revision"],"port":0,"providers":3},"actual starting only owned zero-port synthetic provider session")
  if stage=="invalid":
   ep=one("endpoint");agg.must(ep[1]=={"active":False,"id":0,"revision":b["revision"],"port":0,"providers":0},"actual disposition retires owned synthetic session before close")
 agg.must(consumed=={i for i,e in enumerate(tr)if e["kind"]not in lifecycle},"exact no unrelated transport, action or stale evidence events")

def check_node_quality_prefix_exact(root,case,pid,agg):
 mode=EXACT_SPECS[case][0];steps=NODE_QA_STEPS[mode][:6];ready=agg.read(root,"app-ready.json");agg.eq(ready["mode"],mode,"exact actual node mode")
 d=node_qa_same(ready,ready,agg);good=d["QA Good"];prefs=ready["durable"]["preferences"]
 agg.must(prefs["subscriptionId"]==good["Id"]and prefs["nodeId"]==good["nodes"][0]["Id"]and prefs["chainSubscriptionId"]==good["Id"]and prefs["chainNodeId"]==good["nodes"][1]["Id"],"actual original synthetic selected fixed chain")
 initial=agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 armed=agg.read(root,"app-node-quality-armed.json");agg.eq(armed,{"mode":mode,"stages":[x[0]for x in NODE_QA_STEPS[mode]]},"actual exact stage roster")
 q=agg.read(root,"node-quality-checks.json");rows=q["rows"];agg.must(set(q)=={"mode","rows","complete"}and q["mode"]==mode and type(rows)is list and len(rows)==len(steps),"actual complete node driver ledger")
 states=[];previous=None;ipc={"viewport-ready.ack":b"viewport-ready"}
 def button(p,id0,name):
  features.safe_peer(p,pid,agg,id0);agg.must(p["type"]=="ControlType.Button"and p["name"]==name and agg.yes(p["enabled"]),"actual exact enabled owned action")
  agg.held_viewport_proof(p,pid,True,initial)
 def absent(r,*keys):
  for k in keys:agg.eq(r[k],None,"no invented unrelated "+k+" evidence")
 for i,((stage,action,query),r)in enumerate(zip(steps,rows),1):
  sig=f"node-quality-{i}-{stage}"
  agg.must(set(r)=={"stage","sig","ordinal","setup","filter","action","held","heldControls","progress","second","modal","blockedReport","retired","modalDecision","clear","toast","menu","replacement","selection","key","coverage","result"}and r["stage"]==stage and r["sig"]==sig and agg.int_is(r["ordinal"])and r["ordinal"]==i,"actual precise stage ledger")
  a=agg.read(root,"app-"+sig+"-armed.json");b=agg.read(root,"app-"+sig+".json")
  node_qa_state(a,ready,stage,i,agg);node_qa_stage(stage,action,b,previous,ready,agg);states.append((a,b));previous=b
  agg.must(a["query"]==query,"actual armed scope comes from actual user filter")
  for suffix,token in (("request",sig),("done",sig+"-done"),("ack",sig+"-captured")):ipc[sig+"."+suffix]=token.encode("ascii")
  if stage in NODE_QA_INJECT:
   ipc[sig+".inject"]=(sig+"-inject").encode("ascii");agg.must(agg.held_json_equal(agg.read(root,"app-"+sig+"-injected.json"),{"stage":stage,"actual":True}),"actual owned interleaving signal")
  if action=="probe":
   if stage=="invalid":
    node_qa_physical(r["setup"],pid,initial,"TypedQa-bad","Left","None",agg);node_qa_delivery(root,r["setup"],pid,initial,1,agg)
    raw=agg.read(root,"node-physical-1.json");peer=raw["peerHit"]
    if type(peer)is dict and peer.get("proofKind")=="app-visual-v1":
     for k in ("before","after-park","finished"):
      name="node-quality-7-invalid-hit-"+k;ipc[name+".request"]=name.encode("ascii")
   else:absent(r,"setup")
   f=r["filter"];features.safe_peer(f["peer"],pid,agg,"NodeQaSearch");agg.eq(f["value"],query,"actual real input filter")
   name="测试当前订阅节点"if stage=="full"else"测试筛选节点（1）"if stage in ("cancel","invalid")else"测试筛选节点（2）"
   button(r["action"],"NodeQaTestAll"if stage=="full"else"NodeQaTestFiltered",name)
   if stage in ("filtered","cancel","stale-worker"):
    held=r["held"];agg.must(agg.held_json_equal(held,agg.read(root,"app-node-quality-held-"+stage+".json")),"actual exact held request bytes")
    controls=r["heldControls"]
    agg.must(type(controls)is list and len(controls)==3 and [x["id"]for x in controls]==["NodeQaTestAll","NodeQaTestFiltered","NodeQaStop"]and len({x["runtimeId"]for x in controls})==3 and [x["enabled"]for x in controls]==[False,False,True],"actual bounded held probe button states")
    for x in controls:agg.must(agg.int_is(x["pid"])and x["pid"]==pid and type(x["runtimeId"])is str and x["runtimeId"] and agg.flag(x["enabled"]),"actual same owner held controls")
    text=("筛选时的 1 / 3 个节点（范围已锁定）\n测速进度 0 / 3 次尝试"if stage=="cancel"else"筛选时的 2 / 3 个节点（范围已锁定）\n测速进度 "+("1"if stage=="filtered"else"0")+" / 6 次尝试")
    node_qa_peer_shot(root,r["progress"],pid,initial,sig+"-held",text,"NodeQaProgress",agg)
    if stage=="filtered":features.safe_peer(r["second"]["peer"],pid,agg,"NodeQaSearch");agg.eq(r["second"]["value"],"other-node","actual filter changed while original plan held")
    elif stage=="cancel":button(r["second"],"NodeQaStop","停止")
    else:agg.must(agg.held_json_equal(agg.read(root,"app-node-quality-progress-held.json"),{"stage":"stale-worker","actual":True}),"actual old scheduled partial progress receipt");absent(r,"second")
   else:absent(r,"held","heldControls","progress","second")
   absent(r,"modal","blockedReport","retired","modalDecision","menu","replacement","selection","key","toast","clear")
  elif action=="report":
   button(r["action"],"NodeQaReport","节点质量 / Node quality")
   receipt=agg.read(root,"app-node-quality-modal-"+stage+".json")
   agg.must(agg.held_json_equal(receipt["report"],a["report"])and receipt["context"]==a["report"]["context"]and receipt["rows"]==a["report"]["rowText"]and agg.yes(receipt["opened"])and agg.no(receipt["buttonEnabled"]),"actual same immutable rank context/current only one modal")
   closing=node_qa_reportshot(root,r["modal"],pid,receipt,False,sig+"-modal",agg)
   block=r["blockedReport"];agg.must(set(block)=={"kind","peer"}and block["kind"]in ("UnexposedByActualModal","DisabledNoInvoke","DisabledInvokeRejected","DisabledInvokeReturned"),"actual blocked underlying second opening")
   if block["kind"]=="UnexposedByActualModal":agg.eq(block["peer"],None,"actual underlying control not exposed while modal")
   else:
    x=block["peer"];agg.must(x["id"]=="NodeQaReport"and x["type"]=="ControlType.Button"and agg.int_is(x["pid"])and x["pid"]==pid and agg.no(x["enabled"])and type(x["runtimeId"])is str and x["runtimeId"],"actual underlying rank trigger disabled")
   if stage=="full-report-retire":
    agg.must(agg.held_json_equal(agg.read(root,"app-node-quality-retired.json"),{"context":NODE_QA_RETIRED,"rowCount":0}),"actual retired raw app view")
    closing=node_qa_reportshot(root,r["retired"],pid,receipt,True,sig+"-retired",agg,r["modal"]["after"])
   else:absent(r,"retired")
   agg.must(agg.held_identity(r["modalDecision"],closing,pid),"actual same captured close button invoked")
   absent(r,"setup","filter","held","heldControls","progress","second","menu","replacement","selection","key","toast","clear","coverage")
  elif action=="selection":
   absent(r,"setup","filter","held","heldControls","progress","second","modal","blockedReport","retired","modalDecision","coverage")
   if stage=="passive":node_qa_passive(r["action"],pid,initial,"NodeQaRow-fixed-chain",False,agg)
   if stage=="click":node_qa_physical(r["action"],pid,initial,"NodeQaRow-fixed-chain","Left","None",agg);node_qa_delivery(root,r["action"],pid,initial,4,agg)
   if stage=="enter":node_qa_passive(r["action"],pid,initial,"NodeQaRow-other-node",True,agg)
   if stage=="right-copy":
    node_qa_menu(root,r["menu"],pid,initial,"NodeQaRow-fixed-chain",sig+"-menu",agg);node_qa_delivery(root,r["menu"]["click"],pid,initial,1,agg)
    agg.must(agg.held_json_equal(r["action"],{"copied":True}),"actual copy action")
    node_qa_toast(root,r["toast"],r["clear"],sig+"-copied",pid,initial,agg)
   elif stage=="menu-aba":
    node_qa_menu(root,r["menu"],pid,initial,"NodeQaRow-fixed-main",sig+"-old-menu",agg);node_qa_delivery(root,r["menu"]["click"],pid,initial,5,agg)
    node_qa_menu(root,r["replacement"],pid,initial,"NodeQaRow-fixed-chain",sig+"-new-menu",agg);node_qa_delivery(root,r["replacement"]["click"],pid,initial,6,agg)
    k=r["key"];agg.must(agg.int_is(k["ownedPid"])and k["ownedPid"]==pid and k["ownedHwnd"]==initial["ownedHwnd"]and agg.int_is(k["tick"]),"actual owned Escape retired old menu")
    z=agg.read(root,"app-node-menu-closed-held.json");agg.must(agg.int_is(z["serial"])and z["serial"]>0 and agg.yes(z["actual"]),"actual old native Closed callback held")
    agg.must(agg.held_json_equal(r["action"],{"set":True}),"actual newer menu applied default")
   else:absent(r,"menu")
   if stage!="right-copy":absent(r,"toast","clear")
   if stage!="menu-aba":absent(r,"replacement","key")
   if stage=="range":
    agg.must(type(r["action"])is list and len(r["action"])==2,"actual range two modifier gestures")
    node_qa_physical(r["action"][0],pid,initial,"TypedQa-bad","Left","Ctrl",agg);node_qa_physical(r["action"][1],pid,initial,"TypedQa-local","Left","Shift",agg);node_qa_delivery(root,r["action"][0],pid,initial,2,agg);node_qa_delivery(root,r["action"][1],pid,initial,3,agg)
    ss=r["selection"];agg.must(type(ss)is list and len(ss)==3 and {x["id"]for x in ss}=={"TypedQa-good","TypedQa-bad","TypedQa-local"}and len({x["runtimeId"]for x in ss})==3 and all(agg.int_is(x["pid"])and x["pid"]==pid and x["type"]=="ControlType.ListItem"and agg.flag(x["offscreen"])for x in ss),"actual native multi-selection membership, not a claim all rows co-visible")
   else:absent(r,"selection")
  if stage in ("filtered","full"):
   c=r["coverage"];label=sig+"-coverage";agg.must(c["label"]==label,"actual exact coverage capture")
   p=c["row"];features.safe_peer(p,pid,agg,"TypedQa-good");agg.held_viewport_proof(p,pid,True,initial)
   h=c["help"];features.safe_peer(h["peer"],pid,agg);v=next(x for x in b["history"]if x["Name"]=="QA Good")
   agg.must(h["help"]==v["help"]and h["peer"]["runtimeId"]!=p["runtimeId"],"actual exact visible bound complete-catalog accessible help")
   shot,frame=review_screen(root,label,pid,[p],agg);agg.held_screenshot_proof(shot,p,pid,True,initial);agg.absolute_peer(h["peer"],frame);review_inside(h["peer"],p,agg)
  else:absent(r,"coverage")
  if mode=="node-quality-selection"and b["progress"]:node_qa_peer_shot(root,r["result"],pid,initial,sig+"-result",b["progress"],"NodeQaProgress",agg)
  else:node_qa_peer_shot(root,r["result"],pid,initial,sig+"-result",b["configured"],"NodeQaConfigured",agg)
 done=agg.read(root,"app-node-quality-complete.json")
 agg.must(agg.held_json_equal(q["complete"],done)and agg.held_json_equal(done,{"mode":mode,"stages":len(steps),"requests":0,"forbidden":0,"traceFailures":0}),"actual complete closed native scope")
 closed=agg.read(root,"post-close-durable-hashes.json")
 agg.must(closed["caseName"]==case and closed["mode"]==mode and agg.yes(closed["synthetic"])and agg.yes(closed["drained"])and agg.yes(closed["actualJobDrain"])and set(closed["hashes"])==set(agg.FILES)and all(features.hash64(x)for x in closed["hashes"].values()),"actual normal case close and exact safe hash shape")
 for n in ("subscriptions.bin","app-routes.bin"):agg.eq(closed["hashes"][n],agg.hashmap(ready)[n],"actual no persisted provider/route writes after native close")
 tr=agg.trace(root,"typed-refresh-native-trace.jsonl");check_prefix_trace(tr,mode,states,rows,agg)
 for s in ('before','diagnostic-ack'):
  name="node-quality-7-invalid-hit-"+s;ipc[name+".request"]=name.encode("ascii")
 agg.check_ipc_signals(root,ipc)
 return {"mode":mode,"actualStrictOriginalStages":6,"closedSyntheticNodeAttempts":18,"actualExternalNetwork":False,"actualSystemClipboard":False,"stage7PhysicalInput":False,"fullNativeCredit":0}


CASE='typed-node-quality-selection-zh-compact'
MODE='node-quality-selection'
PHASES=frozenset('scope root-get root-host-visible root-content root-list record record-items container-find container-owner container-loaded container-enabled container-hit-test container-visible container-root container-tag geometry-scale geometry-transform geometry-width geometry-height geometry-bounds geometry-converter geometry-screen-bounds geometry-center geometry-local geometry-roundtrip popup-query popup-count topmost-query topmost-enumerate topmost-ancestry ancestry-root ancestry-parent window matched'.split())
PREDICATE_PHASES=frozenset('scope root-get root-host-visible root-content root-list record record-items container-find container-owner container-loaded container-enabled container-hit-test container-visible container-root container-tag geometry-bounds geometry-screen-bounds geometry-local geometry-roundtrip popup-count topmost-ancestry ancestry-root ancestry-parent window'.split())
MARK='DIAGNOSTIC ONLY: six original owned node-quality stages and read-only phase probe; no stage7 physical input or full native acceptance credit'
def check_prefix_trace(tr,mode,states,rows,agg):
 agg.must(mode==MODE and len(states)==len(rows)==6,'exact six original prior stages only')
 # A real normal close occurs after the read-only diagnostic. The product
 # fixture's existing finally retires the synthetic endpoint under stage6.
 # It must be the sole final node event, after actual modal closed and
 # before lifecycle disconnect; validate its complete shape separately.
 endpoints=[(i,e)for i,e in enumerate(tr)if e.get('kind')=='node-qa-endpoint'and type(e.get('value'))is dict and type(e['value'].get('detail'))is dict and e['value']['detail'].get('active')is False]
 agg.must(len(endpoints)==1,'exact sole diagnostic cleanup endpoint retirement')
 ix,e=endpoints[0]
 agg.must(set(e)=={'kind','tick','operation','value'}and visual.integer(e['tick'],1)and visual.integer(e['operation'],0,0)and agg.held_json_equal(e['value'],{'stage':'full-report-retire','detail':{'active':False,'id':0,'revision':states[-1][1]['revision'],'port':0,'providers':0}}),'actual same prior owned synthetic cleanup')
 close=[i for i,x in enumerate(tr)if x.get('kind')=='node-qa-modal-close'and x.get('value',{}).get('stage')=='full-report-retire']
 stop=[i for i,x in enumerate(tr)if x.get('kind')=='disconnect-system-proxy-recover-skipped']
 agg.must(len(close)==len(stop)==1 and close[0]<ix<stop[0] and all(not x['kind'].startswith('node-qa-')for x in tr[ix+1:]),'actual cleanup retirement after old modal, no further node action')
 node_qa_trace_prefix_exact(tr[:ix]+tr[ix+1:],mode,states,rows,agg)
def proof_outcome(p,row,pid,hwnd,x,y,agg):
 visual.exact(p,'schema caseId stage tag ownerToken phase errorHResult proved sameCurrentReference evidence'.split(),agg,'exact original read-only app visual schema')
 import re
 agg.must(p['schema']=='qa-owned-app-visual-hit-v1'and p['caseId']==CASE and visual.integer(p['stage'],7,7)and p['tag']=='TypedQa-bad'and type(p['ownerToken'])is str and re.fullmatch('[0-9a-f]{32}',p['ownerToken'])and type(p['phase'])is str and type(p['proved'])is bool and type(p['sameCurrentReference'])is bool,'actual exact original app proof fields')
 if p['proved']:
  return 'original-single-proof-matched',visual.proof(p,row,pid,hwnd,x,y,agg)
 agg.must(p['sameCurrentReference'] is False and p['evidence'] is None and p['phase']!='matched','actual original adverse proof remains denied')
 prefix='capture-exception-'
 if p['phase'].startswith(prefix):
  agg.must(p['phase'][len(prefix):]in PHASES and visual.integer(p['errorHResult'],-2**31,-1),'exact observed failed API phase/HRESULT only')
  return 'original-proof-api-exception',None
 agg.must(p['phase']in PREDICATE_PHASES and p['errorHResult']is None,'exact original adverse predicate without exception')
 return 'original-proof-predicate-denied',None
def verify_probe(root,pid,initial,ready,agg):
 j=agg.read(root,'node-v35-visual-phase-driver.json',65536)
 fields='schema caseId stage driverFrequency ownedPid ownedHwnd row x y nativeBefore managedBefore cursorBefore requestTick beforeSHA256 beforeReadTick ownerToken originalPhase originalErrorHResult originalProofOutcome nativeAfter managedAfter cursorAfter ackTick finishedSHA256 finishReadTick physicalInputAuthorized completed'.split()
 visual.exact(j,fields,agg,'exact actual read-only driver receipt')
 f=j['driverFrequency'];hwnd=j['ownedHwnd'];row=j['row'];x=j['x'];y=j['y']
 agg.must(j['schema']=='node-app-visual-phase-driver-v35'and j['caseId']==CASE and visual.integer(j['stage'],7,7)and visual.integer(j['ownedPid'],1,2**31-1)and j['ownedPid']==pid and visual.integer(hwnd,1)and hwnd==initial['ownedHwnd']and visual.integer(f,1)and visual.integer(ready.get('frequency'),1)and f==ready['frequency']and j['physicalInputAuthorized']is False and j['completed']is True,'exact same current owned ready HWND/QPC, no input authorization')
 agg.must(visual.integer(x,-2**31,2**31-1)and visual.integer(y,-2**31,2**31-1)and type(row)is dict and row['id']=='TypedQa-bad'and row['type']=='ControlType.ListItem'and row['enabled']is True and row['offscreen']is False and visual.integer(row['pid'],1)and row['pid']==pid and (x,y)==(round(row['left']+row['width']/2),round(row['top']+row['height']/2)),'actual exact original externally owned visible row and midpoint')
 agg.held_viewport_proof(row,pid,True,initial)
 moves=row['viewportProof']['moves'];agg.must(type(moves)is list and len(moves)<=1 and all(x['direction']=='LargeDecrement'for x in moves),'actual exact zero or one previously observed owned LargeDecrement fixture preparation only')
 keys='id name pid type enabled offscreen runtimeId left top width height'.split();expected={k:row[k]for k in keys}
 agg.must(agg.held_json_equal(j['managedBefore'],expected)and agg.held_json_equal(j['managedAfter'],expected),'exact same current external row identity and rectangle')
 native=j['nativeBefore'];visual.exact(native,'x y hit root foreground pid'.split(),agg,'exact native owner fields')
 agg.must(all(visual.integer(native[k],1)for k in ('hit','root','foreground','pid'))and visual.integer(native['x'],-2**31,2**31-1)and visual.integer(native['y'],-2**31,2**31-1)and (native['x'],native['y'])==(x,y)and native['root']==native['foreground']==hwnd and native['pid']==pid and agg.held_json_equal(j['nativeAfter'],native),'actual native root/pid/foreground and same read-only hit')
 cursor=j['cursorBefore'];visual.exact(cursor,'read x y left right ctrl shift alt'.split(),agg,'exact actual cursor and key fields')
 agg.must(cursor['read']is True and visual.integer(cursor['x'],-2**31,2**31-1)and visual.integer(cursor['y'],-2**31,2**31-1)and all(cursor[k]is False for k in ('left','right','ctrl','shift','alt'))and agg.held_json_equal(j['cursorAfter'],cursor),'actual unchanged read cursor/key state')
 import re
 def read(suffix,h):
  name='app-node-quality-7-invalid-hit-'+suffix+'.json';raw=agg.safe_file(root,name,65536)
  agg.must(type(h)is str and re.fullmatch('[0-9a-f]{64}',h)and agg.digest(raw)==h,'actual exact source-bound raw app phase bytes')
  return agg.read(root,name,65536)
 p=read('before',j['beforeSHA256']);outcome,q=proof_outcome(p,row,pid,hwnd,x,y,agg)
 agg.must(j['ownerToken']==p['ownerToken']and j['originalPhase']==p['phase']and agg.held_json_equal(j['originalErrorHResult'],p['errorHResult'])and j['originalProofOutcome']==outcome,'actual original exact first phase/outcome bound to driver')
 done=read('diagnostic-finished',j['finishedSHA256'])
 visual.exact(done,'schema caseId stage ownerToken pid phase errorHResult proved physicalInputAuthorized handlersArmed frequency endTick'.split(),agg,'actual acknowledged app read-only receipt')
 agg.must(done['schema']=='qa-owned-app-visual-phase-readonly-v35'and done['caseId']==CASE and visual.integer(done['stage'],7,7)and done['ownerToken']==p['ownerToken']and visual.integer(done['pid'],1)and done['pid']==pid and done['phase']==p['phase']and agg.held_json_equal(done['errorHResult'],p['errorHResult'])and done['proved']is p['proved']and done['physicalInputAuthorized']is False and done['handlersArmed']is False and visual.integer(done['frequency'],1)and done['frequency']==f and visual.integer(done['endTick'],1),'actual same raw phase acknowledged, no input or observer was armed')
 agg.must(all(visual.integer(j[k],1)for k in ('requestTick','beforeReadTick','ackTick','finishReadTick'))and j['requestTick']<=j['beforeReadTick']<=j['ackTick']<=done['endTick']<=j['finishReadTick'],'actual chronological QPC request/raw read/ack/finish')
 if q is not None:
  agg.must(q['frequency']==f and j['requestTick']<=q['tick']<=j['beforeReadTick'],'actual original single proof clock joined; still no input credit')
 # Any evidence of a physical delivery or original invalid stage is a hard
 # violation, even if other read-only checks passed.
 absent={'node-physical-1.json','node-app-visual-hit-driver.json','app-node-quality-7-invalid-hit-after-park.json','app-node-quality-7-invalid-hit-events.json','app-node-quality-7-invalid-armed.json','app-node-quality-7-invalid.json','node-quality-7-invalid-result.png','node-quality-7-invalid-result.uia.json'}
 agg.must(not any((root/n).exists()for n in absent),'no stage7 physical event/delivery/action evidence in read-only diagnostic')
 return {'originalProofOutcome':outcome,'firstPhase':p['phase'],'errorHResult':p['errorHResult'],'originalSingleTopmostProofMatched':p['proved'],'frequenciesJoined':f,'physicalInputAuthorized':False,'handlersArmed':False,'noFullGateCredit':True}
def verify_case(root,case,pid,agg,roster):
 agg.must(case==CASE and root.name==CASE and {p.name for p in root.iterdir()}==set(roster[case]['required']),'exact V35 read-only case output roster only')
 r=check_node_quality_prefix_exact(root,case,pid,agg)
 ready=agg.read(root,'app-ready.json');initial=agg.viewport(root,pid)
 p=verify_probe(root,pid,initial,ready,agg);r['readOnlyPhaseProbe']=p
 return r
