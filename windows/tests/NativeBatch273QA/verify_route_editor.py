"""Strict route editor extension for the disabled prospective 968 candidate.
Checks actual raw UIA/optical receipts, trace, changed route-only DPAPI hash and
fresh drained predecessor. Source/pure review does not establish a native pass.
"""
import hashlib
def stable(s,n):return hashlib.sha256(s.encode("utf-8")).hexdigest()[:n]
GOOD=stable("https://refresh-qa.invalid/good",16)
FIRST=stable("🇺🇸 Same QA node\nhttp",12)
SECOND=stable("🇯🇵 Same QA node\nhttp",12)
FIRST_LABEL=f"[{FIRST}] Same QA node"
SECOND_LABEL=f"[{SECOND}] Same QA node"
def stages(mode):return ("reopen-inspect",)if mode=="route-editor-reopen"else ("invalid-add","cancel","stale","save")
def route(node):
 return {"ProcessName":"fixture.exe","DisplayName":"Fixture","Kind":1,"SubscriptionId":GOOD,"NodeId":node}
def ipc(mode):
 out={"viewport-ready.ack":b"viewport-ready"}
 for i,stage in enumerate(stages(mode),1):
  sig=f"route-edit-{i}-{stage}"
  out[sig+".request"]=sig.encode("ascii");out[sig+".ack"]=(sig+"-captured").encode("ascii")
  if stage=="stale":out[sig+".resolve"]=(sig+"-resolve").encode("ascii")
 return out
def loc(en,a,b):return a if en else b
def strict_equal(x,y,agg,msg):
 agg.must(type(x)is type(y),msg+" (type)")
 if type(x)is dict:
  agg.must(set(x)==set(y),msg+" (keys)")
  for key in x:strict_equal(x[key],y[key],agg,msg+" "+key)
 elif type(x)is list or type(x)is tuple:
  agg.must(len(x)==len(y),msg+" (length)")
  for a,b in zip(x,y):strict_equal(a,b,agg,msg)
 else:agg.must(x==y,msg)

def raw_peer(p,pid,agg,frame=None):
 agg.must(type(p)is dict and agg.int_is(p["pid"]) and p["pid"]==pid and type(p["runtimeId"])is str and p["runtimeId"] and
          type(p["name"])is str and type(p["type"])is str and type(p["enabled"])is bool and type(p["offscreen"])is bool,"actual exact typed route peer shape")
 if frame is not None:
  agg.must(agg.no(p["offscreen"]),"actual route visible peer");agg.absolute_peer(p,frame)
def selected(p,combo,name,pid,agg):
 agg.must(set(p)=={"peer","selectionContainer","selected"}and agg.yes(p["selected"])and p["selectionContainer"]==combo["runtimeId"],"actual selection owner/selected proof")
 raw_peer(p["peer"],pid,agg)
 agg.must(p["peer"]["name"]==name and p["peer"]["enabled"]is True and p["peer"]["runtimeId"]!=combo["runtimeId"],"actual selected exact display name and distinct peer")
def modal(root,proof,label,node,can_save,en,pid,agg):
 agg.must(set(proof)=={"before","after","label"}and proof["label"]==label,"exact modal screenshot proof")
 before=proof["before"];agg.eq(before,proof["after"],"actual stable modal/selection identities and geometry across screenshot")
 agg.must(set(before)=={"dialog","peers","mode","subscription","node","canSave"}and before["canSave"] is can_save,"actual type-strict modal decision state")
 shot=agg.read(root,label+".uia.json")
 frame=agg.typed_shot_frame(root,pid,shot);agg.png(root,label+".png",shot["sha256"],shot["width"],shot["height"])
 d=before["dialog"];peers=before["peers"]
 agg.eq(shot["peers"],[d,*peers],"actual same modal peers bound to whole native screenshot")
 raw_peer(d,pid,agg,frame)
 agg.must(d["type"]=="ControlType.Window"and d["name"]==loc(en,"Edit route","编辑分流规则")and d["id"]=="SavedRouteEditDialog","actual owned route dialog")
 agg.must(type(peers)is list and len(peers)==7 and len({p["runtimeId"]for p in [d,*peers]})==8,"actual distinct modal semantic peers")
 for p in peers:
  raw_peer(p,pid,agg,frame);agg.must(d["left"]<=p["left"]and d["top"]<=p["top"]and p["left"]+p["width"]<=d["left"]+d["width"]and p["top"]+p["height"]<=d["top"]+d["height"],"actual modal content physically contained")
 agg.eq([p["id"]for p in peers[:5]],["SavedRouteMode","SavedRouteSubscription","SavedRouteNode","SavedRouteProcess","SavedRouteStatus"],"exact product modal controls")
 agg.must(all(p["type"]=="ControlType.ComboBox"and p["enabled"]is True for p in peers[:3])and peers[3]["type"]=="ControlType.Text"and peers[3]["name"]=="fixture.exe"and
   peers[5]["type"]==peers[6]["type"]=="ControlType.Button"and peers[5]["name"]==loc(en,"Save rule","保存规则")and peers[5]["enabled"]is can_save and
   peers[6]["name"]==loc(en,"Cancel","取消")and peers[6]["enabled"]is True,"actual immutable process and primary/cancel semantics")
 selected(before["mode"],peers[0],loc(en,"Specific node","固定节点"),pid,agg)
 selected(before["subscription"],peers[1],"QA Good",pid,agg)
 selected(before["node"],peers[2],node,pid,agg)
 return before
def popup(selection,node_control,pid,agg):
 agg.must(set(selection)=={"combo","choices","actual","selectTick"}and agg.int_is(selection["selectTick"])and selection["selectTick"]>0,"actual scoped node selection action")
 raw_peer(selection["combo"],pid,agg)
 agg.must(selection["combo"]["runtimeId"]==node_control["runtimeId"],"actual same node combo identity")
 options=selection["choices"];agg.must(type(options)is list and len(options)==2,"actual two exact duplicate-display choices")
 for row,label in zip(options,(FIRST_LABEL,SECOND_LABEL)):
  agg.must(set(row)=={"peer","selectionContainer"}and row["selectionContainer"]==node_control["runtimeId"],"actual node option selected container")
  p=row["peer"];raw_peer(p,pid,agg)
  agg.must(p["type"]=="ControlType.ListItem"and p["enabled"]is True and p["offscreen"]is False and p["name"]==label,"actual unique enabled node option with complete stable ID")
 agg.must(options[0]["peer"]["runtimeId"]!=options[1]["peer"]["runtimeId"],"actual distinct duplicate display options")
 selected(selection["actual"],node_control,SECOND_LABEL,pid,agg)
 agg.must(selection["actual"]["peer"]["runtimeId"]==options[1]["peer"]["runtimeId"],"actual selected second stable node")
def focus(proof,pid,agg):
 agg.must(set(proof)=={"actualFocused","focusedRuntimeId","chain"}and agg.yes(proof["actualFocused"])and type(proof["chain"])is list and 1<=len(proof["chain"])<=20,"actual focus proof")
 chain=proof["chain"]
 for p in chain:raw_peer(p,pid,agg)
 agg.must(chain[0]["runtimeId"]==proof["focusedRuntimeId"]and len({p["runtimeId"]for p in chain})==len(chain)and chain[-1]["id"]in ("fixture.exe","RouteQaList"),"actual restored owned route focus chain")
def exact_prefs(ready,agg,mode):
 good=agg.records(ready,"durable",mode)["QA Good"];agg.eq(good["Id"],GOOD,"exact synthetic current profile")
 agg.eq([(n["Id"],n["Name"])for n in good["nodes"]],[(FIRST,"Same QA node"),(SECOND,"Same QA node")],"actual imported distinct raw node IDs and same rendered labels")
 pref=ready["durable"]["preferences"]
 expected={"subscriptionId":GOOD,"nodeId":FIRST,"chainSubscriptionId":GOOD,"chainNodeId":SECOND,"chain":True,"mode":0,"tun":False,"dns":0,"ipv6":False,"stun":False,"chinaDirect":True,"customDns":"","domainRules":""}
 strict_equal(pref,expected,agg,"actual exact unrelated synthetic preferences")
 v=ready["view"]
 for k,value in {"selected":GOOD,"fixedNode":FIRST,"chainSubscription":GOOD,"chainNode":SECOND}.items():agg.eq(v[k],value,"actual unchanged unrelated selected exit "+k)
def trace_events(root,mode,st,rows,agg):
 trace=agg.trace(root,"typed-refresh-native-trace.jsonl")
 for e in trace:
  agg.must(type(e)is dict and set(e)=={"kind","tick","operation","value"}and agg.int_is(e["operation"])and e["operation"]==0,"actual route trace exact schema no refresh")
 filtered=[e for e in trace if e["kind"]!="ambient-network-check-suppressed"]
 for e in trace:
  if e["kind"]=="ambient-network-check-suppressed":agg.must(e["value"]is None,"no ambient payload")
 kinds=[];i=0
 if mode=="route-editor":
  kinds.append("fresh-synthetic-seed")
  agg.eq(filtered[0]["value"],{"profiles":3,"nodes":4,"routes":1,"preferences":True},"actual fixture seed")
 kinds+=["initial-system-proxy-recover-skipped","runtime-recovery-skipped"]
 for stage in st:
  kinds+=["route-editor-armed","route-editor-begin"]
  if stage!="invalid-add":kinds+=["route-editor-opened"]
  if stage in ("cancel","stale","save"):kinds+=["route-editor-selection"]
  if stage=="stale":kinds+=["route-editor-current-reference-changed"]
  if stage in ("invalid-add","save"):kinds+=["route-editor-write-attempt"]
  if stage=="save":kinds+=["route-editor-durable-ack"]
  kinds+=["route-editor-end"]
 kinds+=["disconnect-system-proxy-recover-skipped","closed-http-handler"]
 agg.eq([e["kind"]for e in filtered],kinds,"exact actual causal route operations and owned closed lifecycle, no forbidden network or extra writes")
 for e in filtered:
  if e["kind"] in ("initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler"):agg.must(e["value"]is None,"actual closed lifecycle")
 for ordinal,(stage,row) in enumerate(zip(st,rows),1):
  sig=row["signal"];events={e["kind"]:e for e in filtered if e["kind"].startswith("route-editor-")and e["value"]["stage"]==stage}
  ar=agg.read(root,f"app-{sig}-armed.json");out=agg.read(root,f"app-{sig}.json")
  agg.eq(events["route-editor-armed"]["value"],{"stage":stage,"signal":sig},"actual stage arm")
  agg.must(events["route-editor-armed"]["tick"]<=ar["tick"]<=row["sourceTick"]<=events["route-editor-begin"]["tick"]<=events["route-editor-end"]["tick"]<=out["tick"],"actual stage/source action/end causality")
  action="add" if stage=="invalid-add" else "edit"
  agg.eq(events["route-editor-begin"]["value"],{"stage":stage,"action":action,"process":None if stage=="invalid-add"else "fixture.exe"},"actual owned action entry")
  agg.eq(events["route-editor-end"]["value"],{"stage":stage,"action":action},"actual completed action")
  if stage!="invalid-add":
   started=agg.read(root,f"app-{sig}-opened.json")
   agg.eq(events["route-editor-opened"]["value"],started,"actual modal open raw trace")
   strict_equal({k:v for k,v in started.items()if k!="tick"},{"stage":stage,"process":"fixture.exe","mode":1,"subscriptionId":GOOD,"nodeId":SECOND if stage=="reopen-inspect"else FIRST,"primaryEnabled":False},agg,"actual exact initial semantic selection")
   agg.must(events["route-editor-begin"]["tick"]<=started["tick"]<=events["route-editor-opened"]["tick"]<=row["decisionTick"]<=events["route-editor-end"]["tick"],"actual modal decision after open")
  if stage in ("cancel","stale","save"):
   pick=agg.read(root,f"app-{sig}-selection.json")
   agg.eq(events["route-editor-selection"]["value"],pick,"actual app selection trace")
   strict_equal({k:v for k,v in pick.items()if k!="tick"},{"stage":stage,"subscriptionId":GOOD,"nodeId":SECOND,"primaryEnabled":True},agg,"actual second stable selection accepted before decision")
   agg.must(row["selection"]["selectTick"]<=pick["tick"]<=events["route-editor-selection"]["tick"]<=row["decisionTick"],"actual user selected second before action")
  if stage=="stale":
   moved=agg.read(root,f"app-{sig}-stale.json")
   agg.eq(events["route-editor-current-reference-changed"]["value"],moved,"actual stale collection replacement")
   strict_equal({k:v for k,v in moved.items()if k!="tick"},{"stage":stage,"process":"fixture.exe","oldReferenceRetired":True,"newReferenceCurrent":True,"noDurableWrite":True},agg,"actual same-value old reference invalidated")
   agg.must(events["route-editor-selection"]["tick"]<=row["resolveTick"]<=moved["tick"]<=events["route-editor-current-reference-changed"]["tick"]<=row["decisionTick"],"actual stale generation injected before user save")
  if stage in ("invalid-add","save"):
   write=events["route-editor-write-attempt"];value=write["value"]
   agg.must(value["stage"]==stage and value["ProcessName"]==(".exe" if stage=="invalid-add"else "fixture.exe"),"actual route write entry")
   if stage=="save":
    ack=events["route-editor-durable-ack"]
    strict_equal(value,{"stage":"save","ProcessName":"fixture.exe","Kind":1,"SubscriptionId":GOOD,"NodeId":SECOND},agg,"actual one fixed target write attempt")
    strict_equal(ack["value"],value,agg,"actual matching durable acknowledgement")
    agg.must(row["decisionTick"]<=write["tick"]<=ack["tick"]<=events["route-editor-end"]["tick"],"actual explicit save before durable acknowledgement")
 return len(trace)
def check(root,case,pid,mode,loc_,layout,agg,ready,initial,post):
 en=loc_=="en";st=stages(mode);is_reopen=mode=="route-editor-reopen"
 exact_prefs(ready,agg,mode);initial_node=SECOND if is_reopen else FIRST
 strict_equal(ready["durable"]["routes"],[route(initial_node)],agg,"actual fixed route at fresh start")
 start_hash=agg.hashmap(ready);start_records=agg.records(ready,"durable",mode)
 checks=agg.read(root,"route-editor-checks.json")
 agg.must(set(checks)=={"mode","rows","complete"}and checks["mode"]==mode and type(checks["rows"])is list and len(checks["rows"])==len(st),"exact route driver body roster")
 rows=checks["rows"];draft=None;end_hash=start_hash
 for i,(stage,row) in enumerate(zip(st,rows),1):
  sig=f"route-edit-{i}-{stage}"
  agg.must(set(row)=={"signal","stage","ordinal","source","sourceTick","decisionTick","resolveTick","input","initial","selection","changed","stale","decision","focus","resultPeer","labelPeer"}and
   row["signal"]==sig and row["stage"]==stage and agg.int_is(row["ordinal"])and row["ordinal"]==i and agg.int_is(row["sourceTick"])and row["sourceTick"]>0,"exact typed route stage")
  agg.held_viewport_proof(row["source"],pid,True,initial)
  expected_source="TypedQaRouteSave" if stage=="invalid-add"else "fixture.exe"
  agg.must(row["source"]["id"]==expected_source and row["source"]["enabled"] is True,"actual owned route source")
  a=agg.read(root,f"app-{sig}-armed.json");result=agg.read(root,f"app-{sig}.json")
  agg.must(a["stage"]==result["stage"]==stage and a["ordinal"]==result["ordinal"]==i and agg.int_is(a["tick"])and agg.int_is(result["tick"])and
   agg.no(result["dirty"])and agg.no(result["connected"]),"actual stage bounded same synthetic disconnected state")
  expected_node=SECOND if stage=="save"or is_reopen else FIRST
  strict_equal(result["route"],route(expected_node),agg,"actual published route identity")
  expected_label=loc(en,"Specific node: ","固定节点：")+(SECOND_LABEL if expected_node==SECOND else FIRST_LABEL)+" / QA Good"
  agg.eq(result["label"],{"rowProcess":"fixture.exe","text":expected_label,"tooltip":expected_label,"actualRow":True,"locale":loc_},"actual live resolved and full tooltip binding")
  peer=row["labelPeer"];agg.must(peer["id"]=="RouteQaTargetLabel"and peer["name"]==expected_label and peer["type"]=="ControlType.Text","actual visible stable-ID label")
  agg.held_viewport_proof(peer,pid,True,initial)
  ls=agg.read(root,sig+"-label.uia.json");agg.typed_shot_frame(root,pid,ls);agg.png(root,sig+"-label.png",ls["sha256"],ls["width"],ls["height"]);agg.held_screenshot_proof(ls,peer,pid,True,initial)
  agg.eq(ls["peers"],[peer],"actual label screenshot")
  strict_equal(result["durable"]["routes"],[route(expected_node)],agg,"actual persisted exact rule identity")
  strict_equal(result["durable"]["preferences"],ready["durable"]["preferences"],agg,"actual unrelated decoded preferences unchanged")
  for name,obj in start_records.items():agg.eq(agg.durable_identity(agg.records(result,"durable",mode)[name]),agg.durable_identity(obj),"actual no unrelated provider change")
  h=agg.hashmap(result);agg.must(h["subscriptions.bin"]==start_hash["subscriptions.bin"]and h["preferences.bin"]==start_hash["preferences.bin"]and
       (h["app-routes.bin"]!=start_hash["app-routes.bin"])==(stage=="save"),"actual one route-only durable change after explicit save")
  cnt=result["counts"];want={"began":1,"runs":1,"opened":0 if stage=="invalid-add"else 1,"selected":1 if stage in ("cancel","stale","save")else 0,
       "attempts":1 if stage in ("invalid-add","save")else 0,"commits":1 if stage=="save"else 0,"stale":1 if stage=="stale"else 0,"ended":1}
  agg.must(set(cnt)==set(want)and all(agg.int_is(cnt[k])and cnt[k]==v for k,v in want.items()),"actual per-stage write counters")
  if stage=="invalid-add":
   draft=result["draft"];agg.must(draft["text"]==".exe"and row["input"]["value"]==".exe"and row["input"]["peer"]["id"]=="RouteQaDraftProcess","actual entered invalid route draft")
   for key in ("initial","selection","changed","stale","decision","focus","decisionTick","resolveTick"):agg.must(row[key]is None,"invalid add has no modal actions")
   expected_message=loc(en,"Enter a Windows .exe process name without commas, such as chrome.exe.","请输入不含逗号的 Windows .exe 进程名，例如 chrome.exe")
  else:
   agg.must(row["input"]is None and agg.int_is(row["decisionTick"])and row["decisionTick"]>=row["sourceTick"],"actual modal decision")
   if draft is not None:agg.eq(result["draft"],draft,"actual independent add draft unchanged")
   orig=SECOND_LABEL if is_reopen else FIRST_LABEL
   m=modal(root,row["initial"],sig+"-initial",orig,False,en,pid,agg)
   if stage in ("cancel","stale","save"):
    popup(row["selection"],m["peers"][2],pid,agg)
    modal(root,row["changed"],sig+"-changed",SECOND_LABEL,True,en,pid,agg)
   else:
    agg.must(row["selection"]is None and row["changed"]is None,"fresh inspect only")
   want_button=loc(en,"Save rule","保存规则") if stage in ("stale","save")else loc(en,"Cancel","取消")
   decision=row["decision"];raw_peer(decision,pid,agg,initial["frame"])
   agg.must(decision["name"]==want_button and decision["type"]=="ControlType.Button"and agg.yes(decision["enabled"]),"actual modal decision invoked")
   expected_decision=(row["changed"]or row["initial"])["after"]["peers"][5 if stage in ("stale","save")else 6]
   agg.eq(decision,expected_decision,"actual invoked same visible screenshot decision peer")
   focus(row["focus"],pid,agg)
   if stage=="stale":
    agg.must(agg.int_is(row["resolveTick"])and row["stale"]==agg.read(root,f"app-{sig}-stale.json"),"actual stale injection receipt")
    expected_message=loc(en,"The rule or its target changed. Nothing was saved. Open Edit again.","当前规则已变化，未保存。请重新打开编辑。")
   else:
    agg.must(row["resolveTick"]is None and row["stale"]is None,"no synthetic stale edit for other case")
    expected_message=loc(en,"Route saved for fixture.exe. Reconnect to apply.","已保存 fixture.exe 的分流规则；重新连接后生效") if stage=="save"else None
  if expected_message is not None:
   agg.eq(result["message"],expected_message,"actual localized feedback")
   shot=agg.read(root,sig+"-result.uia.json");agg.typed_shot_frame(root,pid,shot);agg.png(root,sig+"-result.png",shot["sha256"],shot["width"],shot["height"])
   agg.eq(shot["peers"],[row["resultPeer"]],"actual visible screenshot feedback proof")
   agg.must(row["resultPeer"]["name"]==expected_message,"actual visible localized result")
  else:agg.must(row["resultPeer"]is None,"no fabricated outcome screenshot")
  end_hash=h
 done=agg.read(root,"app-route-editor-complete.json");agg.eq(checks["complete"],done,"actual completed route fixture result")
 agg.must(done["mode"]==mode and agg.int_is(done["stages"])and done["stages"]==len(st) and all(agg.int_is(done[k])and done[k]==0 for k in ("requests","forbidden","traceFailures"))and agg.no(done["connected"]),"actual no real transport")
 agg.eq(post["hashes"],end_hash,"actual post-close three exact bytes match last stage")
 if is_reopen:
  origin=root.parent/"typed-route-editor-en-wide";closed=agg.read(origin,"post-close-durable-hashes.json");bind=agg.read(root,"reopen-parent-proof.json")
  agg.must(bind["sourceCase"]=="typed-route-editor-en-wide"and bind["sourceMode"]=="route-editor"and bind["targetCase"]==case and agg.yes(bind["normalDrainVerified"])and bind["postCloseSHA256"]==agg.digest(agg.safe_file(origin,"post-close-durable-hashes.json"))and bind["appFinalSHA256"]==agg.digest(agg.safe_file(origin,"app-process-final.json"))and bind["driverSHA256"]==agg.digest(agg.safe_file(root.parent,"typed-route-editor-en-wide-driver.owned-process.json")),"actual parent-controlled same-product predecessor Job/drain binding")
  agg.must(agg.yes(closed["synthetic"])and agg.yes(closed["drained"])and agg.yes(closed["actualJobDrain"])and closed["mode"]=="route-editor"and closed["caseName"]=="typed-route-editor-en-wide","actual drained source")
  agg.eq(start_hash,closed["hashes"],"actual fresh process exact predecessor encrypted hashes")
  previous=agg.read(origin,"app-route-edit-4-save.json")
  agg.eq(ready["durable"]["routes"],previous["durable"]["routes"],"actual fresh decrypted saved stable fixed route")
  agg.eq(ready["durable"]["preferences"],previous["durable"]["preferences"],"actual fresh unrelated prefs")
  for n,v in agg.records(previous,"durable","route-editor").items():agg.eq(agg.durable_identity(start_records[n]),agg.durable_identity(v),"actual fresh unchanged profile identities")
 trace_count=trace_events(root,mode,st,rows,agg)
 agg.check_ipc_signals(root,ipc(mode))
 return {"mode":mode,"actualStages":len(st),"actualWrites":0 if is_reopen else 1,"actualFreshReopen":is_reopen,"traceCount":trace_count}
