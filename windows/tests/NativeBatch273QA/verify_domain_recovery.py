"""Strict raw proof for actual native synthetic domain editor/durable transaction.
No actual core, registry, system route, DNS or internet claim."""
from verify_proxy_recovery import exact,peer
from verify_startup_network import record_age
SAVED="DOMAIN-SUFFIX,saved.qa.invalid,DIRECT"
BAD="IP-CIDR,192.0.2.1/33,DIRECT"
LATER="DOMAIN-SUFFIX,later.qa.invalid,PROXY"
ACTIVE="DOMAIN-SUFFIX,active.qa.invalid,PROXY"
INACTIVE="DOMAIN-SUFFIX,inactive.qa.invalid,DIRECT"
APPLIED="DOMAIN-SUFFIX,applied.qa.invalid,PROXY"
INVALID="第 1 行：规则 IP 网段无效"
UNSAVED="自订域名规则有未保存的修改。请先在分流页保存或恢复原文，再连接。"
RESTORED="已恢复已保存文本。运行中的连接未改变。"
STALE="规则草稿或已保存文本已变化，未恢复。"
SAVED_RULE="已保存 1 条规则，重新连接后生效"
SAVED_OTHER="已保存 1 条规则。所选模式不使用这些规则。"
UNCHANGED="已检查并保存 1 条规则。文本未变，无需为此重新连接。"
RESTORE_TITLE="恢复已保存规则？"
RESTORE_BODY="仅放弃当前未保存的修改，恢复本地已保存的原文。不写入文件，不改变运行中的连接。"
RESTORE_BUTTON="恢复已保存文本"
# name, action, input, selected, applied, connected, prior-dirty, final-dirty,
# final draft, committed, validation, feedback, actual explicit save, focus.
STEPS=(
("initial-save","save",SAVED,0,0,False,False,False,SAVED,SAVED,"",SAVED_RULE,True,False),
("invalid-save","save",BAD,0,0,False,False,False,BAD,SAVED,INVALID,INVALID,False,True),
("dirty-connect","connect",BAD,0,0,False,False,False,BAD,SAVED,INVALID,UNSAVED,False,True),
("restore-decline","restore",BAD,0,0,False,False,False,BAD,SAVED,INVALID,None,False,False),
("restore-stale","restore",BAD,0,0,False,False,False,LATER,SAVED,"",STALE,False,False),
("restore-accept","restore",LATER,0,0,True,True,True,SAVED,SAVED,"",RESTORED,False,True),
("unchanged-save","save",SAVED,0,0,True,False,False,SAVED,SAVED,"",UNCHANGED,True,False),
("save-active","save",ACTIVE,0,0,True,False,True,ACTIVE,ACTIVE,"",SAVED_RULE,True,False),
("save-inactive","save",INACTIVE,2,2,True,False,False,INACTIVE,INACTIVE,"",SAVED_OTHER,True,False),
("save-applied-rule","save",APPLIED,2,0,True,False,True,APPLIED,APPLIED,"",SAVED_OTHER,True,False),
("dirty-reconnect","reconnect",BAD,0,0,True,True,True,BAD,APPLIED,"",UNSAVED,False,True))
STAGES=[x[0]for x in STEPS]
MODE_PROOF={"save-active","save-inactive","save-applied-rule","dirty-reconnect"}
def status(draft,committed,mode):
 if draft!=committed:return "未保存的修改。使用规则模式连接前，请保存或恢复已保存文本。" if mode==0 else "未保存的修改。所选模式不使用这些规则；草稿未生效。"
 return "当前文本与已保存文本一致。保存不会直接改变运行中的连接。" if mode==0 else "当前文本与已保存文本一致。所选模式不使用这些规则。"
def counts(action,wrote,armed=False):
 return dict(actions=0 if armed else 1,ends=0 if armed else 1,runs=0 if armed else int(action in("connect","reconnect")),writes=0 if armed else int(wrote),acks=0 if armed else int(wrote),decisions=0 if armed else int(action=="restore"),modalOpens=0 if armed else int(action=="restore"))
def state(raw,step,i,previous,armed,agg):
 name,action,_,selected,applied,connected,dirty0,dirty1,draft,saved,validation,message,wrote,focus=step
 if armed:
  draft=previous["draft"] if previous else "";saved=previous["committed"]if previous else "";validation=previous["validation"]if previous else ""
 expected=dict(stage=name,ordinal=i,selected=selected,applied=applied,draft=draft,committed=saved,dirty=draft!=saved,status=status(draft,saved,selected),
   validation=validation,validationVisible=bool(validation),restoreEnabled=draft!=saved,saveEnabled=True,restoreOpen=False,
   connected=connected,sameEndpoint=True,preview=connected,port=0,settingsDirty=dirty0 if armed else dirty1,applyOpen=(dirty0 if armed else dirty1)and connected,busy=False,
   counts=counts(action,wrote,armed),requests=0,forbidden=0,traceFailures=0)
 agg.must(set(raw)==set(expected)|{"page","expanded","focused","message","durable"} and type(raw["page"])is str and type(raw["focused"])is str and type(raw["message"])is str and agg.flag(raw["expanded"]),"exact native domain state schema")
 for k,v in expected.items():exact(raw[k],v,agg,"actual exact domain state "+k)
 if not armed:
  exact(raw["page"],"2",agg,"actual correction editor page");exact(raw["expanded"],True,agg,"actual expanded editor")
  if focus:agg.must(raw["focused"]in("Programmatic","Keyboard","Pointer"),"actual non-unfocused editor")
  if message is not None:exact(raw["message"],message,agg,"actual exact localized feedback")
def durable(raw,ready,previous,after,step,agg,age_cursor,elapsed_seconds):
 a=raw["durable"];prior=previous["durable"] if previous else ready["durable"];base=ready["durable"]
 h=agg.hashmap(raw);hp=prior["hashes"]
 for k in ("subscriptions.bin","app-routes.bin"):exact(h[k],base["hashes"][k],agg,"actual unrelated ciphertext unchanged")
 # Same shipping Meta formatter as startup lifecycle. It is JsonIgnore and
 # computes relative age from unchanged UpdatedAt. Every non-age field,
 # node count, suffix and actual ciphertext remains exact.
 agg.must(type(a["records"])is list and type(base["records"])is list and len(a["records"])==len(base["records"]),"actual exact original compact record roster")
 for prior_record,row in zip(base["records"],a["records"]):
  want,start=record_age(prior_record,agg);got,age=record_age(row,agg)
  exact(got,want,agg,"actual unrelated subscription payload and stable identity unchanged (derived age only)")
  agg.must(start==0 and 0<=age<=elapsed_seconds+60 and age>=age_cursor.get(row["Id"],0),"actual fresh monotonic domain stage-bounded derived age")
  age_cursor[row["Id"]]=age
 exact(a["routes"],base["routes"],agg,"actual exact unrelated app route unchanged")
 expected=dict(prior["preferences"])
 if after and step[12]:
  expected.update(mode=step[3],domainRules=step[9])
  if prior["preferences"]!=expected:agg.must(h["preferences.bin"]!=hp["preferences.bin"],"actual changed valid preference durable ciphertext")
 else:exact(h["preferences.bin"],hp["preferences.bin"],agg,"invalid/decline/restore/error no durable write")
 exact(a["preferences"],expected,agg,"actual decoded complete synthetic preferences; no unintended side effects")
def shot(root,r,label,pid,initial,aid,typ,text,enabled,page,agg,screen):
 agg.must(set(r)=={"label","peer","value"}and r["label"]==label,"actual exact domain control evidence shape")
 q=r["peer"];peer(q,pid,typ,q["name"]if typ=="ControlType.Edit"else text,agg,aid,enabled)
 exact(r["value"],text if typ=="ControlType.Edit"else None,agg,"actual ValuePattern text")
 agg.held_viewport_proof(q,pid,page,initial)
 sr,frame=screen(root,label,pid,[q],agg);agg.held_screenshot_proof(sr,q,pid,page,initial)
def focus_sample(q,pid,initial,agg,identity,fit_required):
 agg.must(type(q)is dict and set(q)=={"view","chain","actualFocused","focusedRuntimeId","tick","fit"}and agg.yes(q["actualFocused"])and agg.int_is(q["tick"])and q["tick"]>0 and agg.flag(q["fit"])and type(q["chain"])is list and 1<=len(q["chain"])<=20,"actual owned native focus chain")
 view=q["view"];p=view["peer"];agg.held_row_check(view,identity["view"]["peer"],True,pid)
 agg.must(p["id"]=="TypedQaDomainInput"and p["type"]=="ControlType.Edit"and agg.yes(p["enabled"])and agg.held_rect(p)and view["coverage"]["direction"]in("Fit","Increment","Decrement","Unrealized")and agg.held_json_equal(view["frame"],initial["frame"])and view["ownedHwnd"]==initial["ownedHwnd"]and agg.held_identity(view["pane"],identity["view"]["pane"],pid),"actual same finite editor within exact owned viewport")
 fit=view["coverage"]["direction"]=="Fit"and agg.no(p["offscreen"])
 agg.must(q["fit"]is fit and (fit or not fit_required),"actual exact whole editor Fit")
 ids=[x["runtimeId"]for x in q["chain"]]
 agg.must(len(ids)==len(set(ids))and all(type(x)is str and x for x in ids)and ids[0]==q["focusedRuntimeId"]==identity["focusedRuntimeId"]and ids[-1]==p["runtimeId"]and len(q["chain"])==len(identity["chain"])and all(agg.held_identity(x,y,pid)for x,y in zip(q["chain"],identity["chain"])),"actual exactly same focused editor or owned descendant")
def same_focus(a,b,agg):
 return agg.held_json_equal(agg.held_row_signature(a["view"]),agg.held_row_signature(b["view"]))and agg.held_json_equal(a["chain"],b["chain"])and a["focusedRuntimeId"]==b["focusedRuntimeId"]and a["fit"]is b["fit"]
def focus_settle(r,label,pid,initial,agg,frequency):
 agg.must(type(r)is dict and set(r)=={"label","frequency","settle","before","after","complete","error","lastProbe"}and r["label"]==label and agg.yes(r["complete"])and r["error"]is None and agg.int_is(r["frequency"])and r["frequency"]==frequency>0,"actual complete exact domain focus receipt and clock")
 s=r["settle"];agg.must(type(s)is list and 3<=len(s)<=20,"actual bounded domain settle samples")
 first=s[0];stable=0;start=None;prior=None
 for q in s:
  focus_sample(q,pid,initial,agg,first,False)
  agg.must(q["view"]["elapsedMilliseconds"]<=1600 and (prior is None or (prior["tick"]<=q["tick"]and prior["view"]["elapsedMilliseconds"]<=q["view"]["elapsedMilliseconds"])),"actual bounded chronological domain settlement")
  if not q["fit"]:stable=0;start=None
  elif prior is not None and prior["fit"] and same_focus(prior,q,agg):stable+=1
  else:stable=1;start=q["tick"]
  prior=q
  if q is not s[-1]:agg.must(not(stable>=3 and (q["tick"]-start)*1000>=150*frequency),"actual no extra settle rows after sufficient exact stable samples")
 agg.must(stable>=3 and (s[-1]["tick"]-start)*1000>=150*frequency and (s[-1]["tick"]-first["tick"])*1000<=1600*frequency,"actual original full Fit confirmed by three stable samples")
 b,a=r["before"],r["after"]
 for q in (b,a):focus_sample(q,pid,initial,agg,first,True)
 agg.must(s[-1]["tick"]<=b["tick"]<=a["tick"]and s[-1]["view"]["elapsedMilliseconds"]<=b["view"]["elapsedMilliseconds"]<=a["view"]["elapsedMilliseconds"] and same_focus(s[-1],b,agg)and same_focus(b,a,agg),"actual stable focus throughout single immutable frame")
 p=r["lastProbe"];agg.must(type(p)is dict and set(p)=={"phase","tick","raw","view","focusedRuntimeId","chain"}and p["phase"]=="after"and agg.int_is(p["tick"])and b["tick"]<=p["tick"]<=a["tick"] and agg.held_json_equal(p["raw"],agg.held_raw_projection(a["view"]))and agg.held_json_equal(p["view"],a["view"])and p["focusedRuntimeId"]==a["focusedRuntimeId"]and agg.held_json_equal(p["chain"],a["chain"]),"actual independent last physical focus probe preserved")
 return b["view"]["peer"]
def focus(root,r,label,pid,initial,agg,screen,frequency):
 p=focus_settle(r,label,pid,initial,agg,frequency)
 exact(r,agg.read(root,label+"-proof.json"),agg,"actual independently retained complete focus proof")
 screen(root,label,pid,[p],agg)
def feedback(root,r,c,label,message,pid,initial,agg,screen):
 agg.must(set(r)=={"label","before","after"}and r["label"]==label and set(c)=={"before","after","action","expected"}and c["expected"]==message,"actual exact feedback/dismiss evidence")
 for x in (r["before"],r["after"],c["before"],c["after"]):agg.observer_toast_snapshot(x,pid,initial)
 b,a=r["before"],r["after"]
 agg.must(len(b["messages"])==1 and b["messages"][0]["name"]==message and agg.no(b["messages"][0]["offscreen"]) and agg.held_json_equal(b["messages"],a["messages"])and b["elapsedMilliseconds"]<=a["elapsedMilliseconds"],"actual stable exact feedback")
 screen(root,label,pid,b["messages"],agg)
 agg.must(agg.observer_toast_clear(c["after"])and 0<=c["before"]["elapsedMilliseconds"]<=c["after"]["elapsedMilliseconds"]<=2300,"actual bounded feedback no longer obscures controls")
 if c["action"]=="AlreadyClear":agg.must(agg.observer_toast_clear(c["before"]),"actual already clear")
 else:
  agg.must(c["action"]in("InvokeDismiss","WaitClear")and len(c["before"]["messages"])==1 and c["before"]["messages"][0]["name"]==message,"same actual toast")
  if c["action"]=="InvokeDismiss":
   agg.must(len(c["before"]["dismiss"])==1 and c["before"]["dismiss"][0]["name"]=="关闭提示"and agg.yes(c["before"]["dismiss"][0]["enabled"])and agg.no(c["before"]["dismiss"][0]["offscreen"]),"actual owned dismiss")
def expected_trace():
 out=[]
 for i,step in enumerate(STEPS,1):
  name,action,value,*_=step;base={"stage":name,"Ordinal":i}
  out.append(("begin",dict(base,action=action)))
  if step[12]:
   out.extend([("write-begin",dict(base,value=value)),("write-ack",dict(base,value=value))])
  if action=="restore":
   out.append(("modal",dict(base,Draft=value,Committed=SAVED)))
   if name=="restore-stale":out.append(("stale-draft",dict(base,old=BAD,current=LATER)))
   out.append(("decision",dict(base,choice="None"if name=="restore-decline"else"Primary")))
  out.append(("end",dict(base,action=action)))
 return out
def trace_check(tr,agg):
 life={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 actual=[e for e in tr if e["kind"]not in life]
 agg.must(all(type(e)is dict and set(e)=={"kind","tick","operation","value"}and agg.int_is(e["tick"])and e["tick"]>0 and agg.int_is(e["operation"])and e["operation"]==0 for e in tr)and all(a["tick"]<=b["tick"]for a,b in zip(tr,tr[1:])),"actual typed monotonic domain trace")
 chain=[next(e for e in tr if e["kind"]==k)for k in ("fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler")]
 agg.must(all(sum(e["kind"]==k for e in tr)==1 for k in life-{"ambient-network-check-suppressed"})and all(x["value"]is None for x in tr if x["kind"]in life-{"fresh-synthetic-seed"})and all(a["tick"]<=b["tick"]for a,b in zip(chain,chain[1:])),"actual exactly one closed startup/shutdown")
 exact(chain[0]["value"],dict(profiles=3,nodes=4,routes=1,preferences=True),agg,"actual original synthetic seed")
 want=expected_trace();agg.must(len(actual)==len(want),"actual exact finite domain operations")
 for e,(k,v) in zip(actual,want):
  agg.must(e["kind"]=="domain-qa-"+k and chain[2]["tick"]<=e["tick"]<=chain[3]["tick"],"actual ordered domain action within closed session")
  exact(e["value"],v,agg,"actual exact domain operation evidence")
def check(root,case,pid,initial,ready,post,agg,screen,inside):
 raw=agg.read(root,"domain-recovery-checks.json");rows=raw["rows"];agg.must(set(raw)=={"rows","complete"}and type(rows)is list and len(rows)==len(STEPS),"actual complete eleven-stage domain roster")
 ard=agg.read(root,"app-domain-recovery-armed.json");agg.must(set(ard)=={"stages","frequency"}and ard["stages"]==STAGES and agg.int_is(ard["frequency"])and ard["frequency"]>0,"actual exact stage roster/clock")
 tr=agg.trace(root,"typed-refresh-native-trace.jsonl");trace_check(tr,agg)
 ticks=[next(e["tick"]for e in tr if e["kind"]=="domain-qa-begin" and e["value"]["Ordinal"]==i)for i in range(1,len(STEPS)+1)]
 retired=next(e["tick"]for e in tr if e["kind"]=="disconnect-system-proxy-recover-skipped")
 origin=tr[0]["tick"];frequency=ard["frequency"]
 elapsed=(tr[-1]["tick"]-origin)/frequency
 agg.must(0<=elapsed<=155 and origin<=ticks[0]<ticks[-1]<=retired<=tr[-1]["tick"],"actual domain case bounded original monotonic trace")
 previous=None;age_cursor={};ipc={"viewport-ready.ack":b"viewport-ready"}
 for i,(step,r) in enumerate(zip(STEPS,rows),1):
  name,action,value,selected,applied,connected,dirty0,dirty1,draft,saved,validation,message,wrote,focused=step;sig=f"domain-recovery-{i}-{name}"
  a=agg.read(root,"app-"+sig+"-armed.json");b=agg.read(root,"app-"+sig+".json")
  state(a,step,i,previous,True,agg);state(b,step,i,previous,False,agg)
  # Armed receipt exists before this action's begin; committed state is
  # read after end, acknowledged before the next action or final retirement.
  first=(ticks[i-1]-origin)/frequency;last=((ticks[i] if i<len(ticks) else retired)-origin)/frequency
  agg.must(0<=first<=last<=elapsed,"actual causal domain receipt age bounds")
  durable(a,ready,previous,False,step,agg,age_cursor,first);durable(b,ready,a,True,step,agg,age_cursor,last)
  ipc[sig+".request"]=sig.encode();ipc[sig+".ack"]=(sig+"-captured").encode()
  agg.must(set(r)=={"stage","ordinal","sig","mode","expander","input","action","modal","decision","injected","focus","feedback","clear","editor","status","validation","restore","apply"},"exact raw driver stage")
  exact([r["stage"],r["ordinal"],r["sig"]],[name,i,sig],agg,"exact driver stage identity")
  x=r["expander"];agg.must(set(x)=={"id","pid","runtimeId","before","after"}and x["id"]=="TypedQaDomainExpander"and agg.int_is(x["pid"])and x["pid"]==pid and type(x["runtimeId"])is str and x["runtimeId"] and x["before"]in("Collapsed","Expanded")and x["after"]=="Expanded","actual expander identity/state")
  if name in MODE_PROOF:
   m=r["mode"];agg.must(set(m)=={"container","selected"},"actual selected routing-mode proof")
   peer(m["container"],pid,"ControlType.List",m["container"]["name"],agg,"TypedQaRoutingMode");agg.held_viewport_proof(m["container"],pid,True,initial)
   peer(m["selected"],pid,"ControlType.ListItem","直连"if selected==2 else"规则",agg);inside(m["selected"],m["container"],agg)
  else:exact(r["mode"],None,agg,"no invented mode UI action")
  inp=r["input"];agg.must(set(inp)=={"peer","value"},"actual input proof")
  peer(inp["peer"],pid,"ControlType.Edit",inp["peer"]["name"],agg,"TypedQaDomainInput");exact(inp["value"],value,agg,"actual exact edited draft")
  p=r["action"];aid,want={"save":("TypedQaDomainSave","检查并保存规则"),"restore":("DomainQaRestore",RESTORE_BUTTON),"connect":("TypedQaConnect","连接"),"reconnect":("DomainQaApply","重新连接并应用")}[action]
  peer(p,pid,"ControlType.Button",want,agg,aid);agg.held_viewport_proof(p,pid,action!="reconnect",initial)
  if action=="restore":
   m=agg.read(root,"app-"+sig+"-modal.json")
   exact(m,dict(stage=name,Ordinal=i,Draft=value,Committed=SAVED,title=RESTORE_TITLE,content=RESTORE_BODY,primary=RESTORE_BUTTON,close="取消"),agg,"actual exact consent scope")
   q=r["modal"];agg.must(set(q)=={"label","before","after"}and q["label"]==sig+"-modal"and agg.held_json_equal(q["before"],q["after"])and len(q["before"])==4 and len({x["runtimeId"]for x in q["before"]})==4,"actual stable distinct restore modal")
   ps=q["before"];peer(ps[0],pid,"ControlType.Window",RESTORE_TITLE,agg,"DomainQaRestoreDialog");peer(ps[1],pid,"ControlType.Text",RESTORE_BODY,agg);peer(ps[2],pid,"ControlType.Button",RESTORE_BUTTON,agg);peer(ps[3],pid,"ControlType.Button","取消",agg)
   for z in ps:inside(z,ps[0],agg)
   exact(r["decision"],ps[3 if name=="restore-decline"else 2],agg,"actual same exact user decision")
   screen(root,q["label"],pid,ps,agg)
   if name=="restore-stale":
    exact(r["injected"],dict(old=BAD,current=LATER,committed=SAVED,modalOpen=True),agg,"explicit synthetic stale scope only")
    exact(r["injected"],agg.read(root,"app-"+sig+"-injected.json"),agg,"actual raw stale scope")
    ipc[sig+".inject"]=(sig+"-inject").encode()
   else:exact(r["injected"],None,agg,"no invented injection")
  else:
   for k in ("modal","decision","injected"):exact(r[k],None,agg,"no invented consent")
  if focused:focus(root,r["focus"],sig+"-focus",pid,initial,agg,screen,ard["frequency"])
  else:exact(r["focus"],None,agg,"no invented keyboard claim")
  if message is None:
   for k in ("feedback","clear"):exact(r[k],None,agg,"no invented decline toast")
  else:feedback(root,r["feedback"],r["clear"],sig+"-feedback",message,pid,initial,agg,screen)
  shot(root,r["editor"],sig+"-editor",pid,initial,"TypedQaDomainInput","ControlType.Edit",draft,True,True,agg,screen)
  shot(root,r["status"],sig+"-status",pid,initial,"DomainQaStatus","ControlType.Text",status(draft,saved,selected),True,True,agg,screen)
  if validation:shot(root,r["validation"],sig+"-validation",pid,initial,"DomainQaValidation","ControlType.Text",validation,True,True,agg,screen)
  else:exact(r["validation"],None,agg,"no stale validation screenshot")
  shot(root,r["restore"],sig+"-restore",pid,initial,"DomainQaRestore","ControlType.Button",RESTORE_BUTTON,draft!=saved,True,agg,screen)
  if connected and dirty1:shot(root,r["apply"],sig+"-apply",pid,initial,"DomainQaApply","ControlType.Button","重新连接并应用",True,False,agg,screen)
  else:exact(r["apply"],None,agg,"no unwarranted reconnect capture")
  previous=b
 exact(post["hashes"],previous["durable"]["hashes"],agg,"actual normal close did not save invalid domain draft or unrelated settings")
 done=dict(stages=len(STEPS),requests=0,forbidden=0,traceFailures=0)
 exact(raw["complete"],done,agg,"actual full domain stage completion")
 exact(agg.read(root,"app-domain-recovery-complete.json"),done,agg,"actual exact completed app receipt")
 agg.check_ipc_signals(root,ipc)
 return dict(mode="domain-rule-recovery",stages=len(STEPS),actualExplicitWrites=5,closedSyntheticOnly=True,realTransport=False,actualWinUIOpticalReviewRequired=True)
