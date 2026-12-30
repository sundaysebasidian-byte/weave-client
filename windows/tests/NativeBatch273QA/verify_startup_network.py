"""Exact isolated lifecycle raw gates. No claim core/network/tray activation
until all actual app/driver/optical evidence is hosted and accepted."""
STAGES={
"reconnect-stop-lease":("cancel-connect","cancel-apply","cancel-escape","cancel-tray","fresh"),
"startup-health-lease":("ready-success","ready-cancel","precheck-retired","health-stale","health-fault"),
"network-event-lease":("queued-old-event","queued-old-resume","preview","debounce-old","busy-old","gate-old","scheduled-stale-fault","scheduled-fault","scheduled-success","manual-success")}
CHECK="Checking connectivity";UNC="Network changed; waiting to verify connectivity"
STOP="Stopping previous connection";CANCEL="Reconnect canceled; finishing stop"
FAILED="Network verification failed. Try reconnecting manually. Weave has not switched to a direct connection."
CANCELLED="Reconnect canceled. The previous core stopped; no new connection was started."
MESSAGES={"cancel-connect","cancel-apply","cancel-escape","cancel-tray","fresh","ready-success","ready-cancel","health-fault","scheduled-fault","manual-success"}
KEYS="actions runs stopCalls stopReturns cancelCalls connectCalls readyCalls readyReturns readyCancels checkCalls checkReturns checkFaults checkCancels recheckCalls rawEvents schedules scheduleEnds gateReturns trayMenus trayChoices busyObserved".split()
CHANGE=("queued-old-event","queued-old-resume","debounce-old","busy-old","gate-old","scheduled-stale-fault")
HOLD={"queued-old-event":"dispatch","queued-old-resume":"dispatch","debounce-old":"debounce","busy-old":"busy","gate-old":"gate","scheduled-stale-fault":"check"}
def expected(mode,s):
 c=dict.fromkeys(KEYS,0);c["cancelSource"]=None
 if mode=="reconnect-stop-lease":
  c.update(actions=1,runs=1,stopCalls=1,stopReturns=1)
  if s=="fresh":c.update(connectCalls=1,readyCalls=1,readyReturns=1,checkCalls=1,checkReturns=1);return c,2,True,"Reachable"
  c.update(cancelCalls=1,cancelSource=s[7:],trayMenus=int(s=="cancel-tray"),trayChoices=int(s=="cancel-tray"))
  return c,0,False,"Unchecked"
 if mode=="startup-health-lease":
  c.update(actions=1,runs=1,connectCalls=1,readyCalls=1)
  if s=="ready-cancel":c["readyCancels"]=1;return c,0,False,"Unchecked"
  c["readyReturns"]=1
  if s=="precheck-retired":return c,1,True,"Unchecked"
  c["checkCalls"]=1
  if s=="health-fault":c.update(checkFaults=1,stopCalls=1,stopReturns=1);return c,0,False,"Unchecked"
  c["checkReturns"]=1;return c,1,True,"Unchecked" if s=="health-stale" else "Reachable"
 if s=="manual-success":c.update(actions=1,runs=1)
 else:c.update(rawEvents=1,schedules=1,scheduleEnds=1,busyObserved=int(s=="busy-old"))
 if s in ("gate-old","scheduled-stale-fault","scheduled-fault","scheduled-success","manual-success"):c.update(recheckCalls=1,gateReturns=1)
 if s in ("scheduled-stale-fault","scheduled-fault","scheduled-success","manual-success"):c.update(checkCalls=1,checkFaults=int("fault" in s),checkReturns=int("success" in s))
 return c,(2 if s in CHANGE[:-1] else 1),True,("Unchecked" if "fault" in s else "Reachable")
def exact(x,y,agg,label):agg.must(agg.held_json_equal(x,y),label)
def state(x,s,i,counts,endpoint,connected,health,agg,done=True):
 # Every raw state uses strict booleans/ints, not Python's coercing equality.
 fields={"stage","ordinal","endpoint","revision","connected","preview","health","modelStatus","status","connect","connectEnabled","apply","applyEnabled","applyOpen","busy","stopOwned","stopCanceled","startOwned","networkOwned","manualOwned","message","messageOpacity","messageHitTest","tun","sampled","counts","requests","forbidden","traceFailures"}
 agg.must(set(x)==fields and x["stage"]==s and agg.int_is(x["ordinal"]) and x["ordinal"]==i and agg.int_is(x["endpoint"])and x["endpoint"]==endpoint and agg.int_is(x["revision"])and x["revision"]>0,"exact current startup state identity")
 exact(x["connected"],connected,agg,"actual connection state");exact(x["preview"],s=="preview",agg,"actual preview identity");exact(x["health"],health,agg,"actual health")
 for k in ("modelStatus","status","connect","apply","message"):agg.must(type(x[k])is str and len(x[k])<=512,"bounded actual UI text")
 for k in ("connectEnabled","applyEnabled","applyOpen","busy","stopOwned","stopCanceled","startOwned","networkOwned","manualOwned","messageHitTest","tun","sampled"):agg.must(agg.flag(x[k]),"actual UI flag")
 for k in ("tun","sampled"):agg.must(agg.no(x[k]),"closed fixture has no TUN/sampling")
 for k in ("requests","forbidden","traceFailures"):agg.must(agg.int_is(x[k]) and x[k]==0,"no actual external request/forbidden/error")
 if counts is not None:exact(x["counts"],counts,agg,"exact action/transport ownership roster")
 agg.must(type(x["messageOpacity"]) in (int,float)and x["messageOpacity"] in (0,1),"actual message render opacity")
 if done:
  if s in MESSAGES:agg.must(bool(x["message"])and x["messageOpacity"]==1 and agg.yes(x["messageHitTest"]),"actual visible completion feedback")
  for k in ("busy","stopOwned","stopCanceled","startOwned","networkOwned","manualOwned","applyOpen"):agg.must(agg.no(x[k]),"actual all lifecycle owners/reconnect bar drained")
  exact(x["connect"],"Disconnect" if connected else "Connect",agg,"actual final action")
  agg.must(agg.yes(x["connectEnabled"]),"actual final button enabled")
  if connected and health=="Unchecked":exact(x["status"],"Connectivity unconfirmed",agg,"actual final no stale checking/success UI")
  elif not connected:exact(x["status"],"Disconnected",agg,"actual final disconnected UI")
  else:agg.must(bool(x["status"])and x["status"] not in (CHECK,STOP,CANCEL,"Connectivity unconfirmed","Disconnected"),"actual no stale pending UI")
def record_age(row,agg):
 # Shipping Models.cs f04e4684... marks Meta JsonIgnore and derives compact age from UtcNow-UpdatedAt. Only that relative age changes; retain node count, exact optional refresh suffix, true UTC and every model field.
 import re
 agg.must(type(row["nodes"])is list and type(row["meta"])is str,"actual compact age field")
 parts=row["meta"].split(" · ",2);agg.must(len(parts)>=2 and parts[0]==str(len(row["nodes"])),"actual compact metadata node count")
 token=parts[1]
 if token=="now":age=0
 else:
  m=re.fullmatch(r"([1-9][0-9]*)(m|h|d)",token);agg.must(m is not None,"exact shipping relative age grammar");n=int(m[1]);unit=m[2];agg.must(unit=="d"or unit=="m"and n<60 or unit=="h"and n<24,"canonical shipping age bucket");age=n*{"m":60,"h":3600,"d":86400}[unit]
 rest=dict(row);rest["meta"]=(parts[0],parts[2]if len(parts)>2 else None)
 return rest,age
def durable(x,ready,agg,age_cursor=None,elapsed_seconds=0):
 base=ready["durable"];d=x["durable"];agg.hashmap(x)
 # Seeded subscriptions are all fresh (now), and the entire actual case trace has a bounded QPC duration. One minute initial bucket width permits exactly the derived monotonic progression, not arbitrary labels/suffix/underlying mutation.
 agg.must(type(d["records"])is list and type(base["records"])is list and len(d["records"])==len(base["records"]),"exact record roster")
 if age_cursor is None:age_cursor={}
 for prior,row in zip(base["records"],d["records"]):
  want,start=record_age(prior,agg);got,age=record_age(row,agg);exact(got,want,agg,"no synthetic record semantic mutation (age derived only)")
  agg.must(start==0 and 0<=age<=elapsed_seconds+60 and age>=age_cursor.get(row["Id"],0),"actual fresh monotonic case-bounded derived age")
  age_cursor[row["Id"]]=age
 for k in ("routes","preferences"):exact(d[k],base[k],agg,"no synthetic data/pref semantic mutation")
 for k in ("subscriptions.bin","app-routes.bin"):exact(d["hashes"][k],base["hashes"][k],agg,"no unrelated encrypted store write")
def phase(root,row,raw,sig,name,pid,initial,agg,screen,apply=False):
 agg.must(type(row)is dict and set(row)=={"status","connect","apply","message"} and (row["apply"] is not None)==apply and (row["message"] is not None)==(name=="final"and raw["stage"] in MESSAGES),"exact screenshot phase roster")
 for key,aid,typ,txt,enabled,scroll in [("status","StartupQaStatus","ControlType.Text",raw["status"],True,False),("connect","TypedQaConnect","ControlType.Button",raw["connect"],raw["connectEnabled"],True)]+([("apply","StartupQaApply","ControlType.Button",raw["apply"],raw["applyEnabled"],False)] if apply else [])+([("message","StartupQaMessage","ControlType.Text",raw["message"],True,False)] if row["message"] is not None else []):
  a=row[key];label=sig+"-"+name+"-"+key
  agg.must(set(a)=={"label","peer"}and a["label"]==label,"actual exact screenshot binding")
  q=a["peer"];peer(q,pid,aid,typ,txt,enabled,scroll,initial,agg)
  shot,_=screen(root,label,pid,[q],agg);agg.held_screenshot_proof(shot,q,pid,scroll,initial)
def peer(q,pid,aid,typ,txt,enabled,scroll,initial,agg):
 agg.must(q["id"]==aid and q["type"]==typ and q["name"]==txt and agg.int_is(q["pid"])and q["pid"]==pid and agg.no(q["offscreen"])and q["enabled"] is enabled and type(q["runtimeId"])is str and q["runtimeId"],"actual exact owned visible control")
 agg.held_viewport_proof(q,pid,scroll,initial)
def event_roster(mode,s):
 if mode=="reconnect-stop-lease":
  a=["action","stop-enter"]
  if s=="cancel-tray":a+=["tray-menu","tray-choice"]
  if s!="fresh":a+=["stop-cancel","stop-return"]
  else:a+=["stop-return","model-connect","ready-enter","ready-return","startup-lease","startup-decision","check-enter","check-return","startup-decision"]
  return a+["action-ended"]
 if mode=="startup-health-lease":
  a=["action","model-connect","ready-enter"]
  if s=="ready-cancel":return a+["ready-canceled","action-ended"]
  a+=["ready-return","startup-lease"]
  if s=="precheck-retired":return a+["fixture-change","startup-decision","action-ended"]
  a+=["startup-decision","check-enter"]
  if s=="health-stale":a+=["fixture-change"]
  return a+(["check-fault","startup-cleanup"] if s=="health-fault" else ["check-return","startup-decision"])+["action-ended"]
 if s=="manual-success":return ["action","recheck-enter","recheck-gate","check-enter","check-return","action-ended"]
 a=["raw-captured"]
 if s.startswith("queued-"):return a+["fixture-change","schedule-enter","schedule-end"]
 a+=["schedule-enter"]
 if s=="preview":return a+["schedule-end"]
 a+=["schedule-lease"]
 if s=="busy-old":a+=["busy-wait"]
 if s in ("debounce-old","busy-old"):return a+["fixture-change","schedule-end"]
 a+=["recheck-enter"]
 if s=="gate-old":return a+["fixture-change","recheck-gate","schedule-end"]
 a+=["recheck-gate","check-enter"]
 if s=="scheduled-stale-fault":a+=["fixture-change"]
 return a+["check-fault" if "fault" in s else "check-return","schedule-end"]
def verify_events(rows,mode,s,i,before,after,changed,agg):
 ex=["fixture-armed"]+event_roster(mode,s)+["fixture-final"]
 agg.must([a["kind"].removeprefix("startup-qa-")for a in rows]==ex,"exact actual producer event roster/order")
 exact(rows[0]["value"],before,agg,"actual armed trace bind");exact(rows[-1]["value"],after,agg,"actual final trace bind")
 for e in rows[1:-1]:
  value=e["value"];kind=e["kind"].removeprefix("startup-qa-")
  if kind=="fixture-change":exact(value,changed,agg,"actual changed trace bind");continue
  agg.must(value["Stage"]==s and agg.int_is(value["Ordinal"])and value["Ordinal"]==i,"actual same original operation")
  if kind=="action":exact(value["action"],"reconnect"if mode=="reconnect-stop-lease"else"connect"if mode=="startup-health-lease"else"manual",agg,"exact user action")
  if kind=="stop-enter":exact(value["cancellable"],False,agg,"actual old stop noncancellable")
  if kind in ("stop-enter","stop-return","raw-captured"):exact(value["endpoint"],1,agg,"actual original endpoint identity")
  if kind=="stop-cancel":exact(value["source"],s[7:],agg,"actual stop cancel owner")
  if kind=="tray-menu":exact(value["toggle"],"Cancel reconnect",agg,"actual native tray text");exact(value["Busy"],False,agg,"actual native tray enabled");exact(value["ReconnectCancellationRequested"],False,agg,"actual uncanceled tray owner")
  if kind=="tray-choice":exact(value["selected"],3,agg,"actual native menu selection")
  if kind in ("ready-enter","check-enter"):exact(value["callerPending"],True,agg,"actual noncanceled caller")
  if kind=="ready-canceled":exact(value["callerCancelled"],True,agg,"actual cancellation token")
  if kind in ("ready-return","startup-lease","startup-decision","startup-cleanup","check-enter","check-return","check-fault"):
   exact(value["endpoint"],2 if mode=="reconnect-stop-lease" else 1,agg,"exact closed ready/check endpoint")
  if kind=="startup-lease":agg.must(agg.int_is(value["revision"])and value["revision"]>=before["revision"],"actual startup evidence revision")
  if kind=="startup-decision":
   lease=next(x["value"]for x in rows if x["kind"]=="startup-qa-startup-lease")
   exact(value["revision"],lease["revision"],agg,"actual same startup lease")
   exact(value["accepted"],not(s=="precheck-retired"or(s=="health-stale"and value["phase"]=="publication")),agg,"actual no stale health publication")
   agg.must(value["phase"] in ("admission","publication"),"exact startup decision phase")
  if kind=="check-enter":exact(value["startup"],mode!="network-event-lease",agg,"actual check path")
  if kind=="check-return":exact(value["health"],"Reachable",agg,"actual closed result")
  if kind=="schedule-enter":exact(value["expected"],1,agg,"actual captured original endpoint");exact(value["current"],2 if s.startswith("queued-")else 1,agg,"actual current endpoint");exact(value["preview"],s=="preview",agg,"actual preview")
  if kind in ("schedule-lease","recheck-enter"):
   exact(value["endpoint"],1,agg,"actual scheduled lease endpoint")
   agg.must(agg.int_is(value["revision"])and value["revision"]>=before["revision"],"actual revision")
   if kind=="recheck-enter"and s!="manual-success":exact(value["revision"],next(x["value"]["revision"]for x in rows if x["kind"]=="startup-qa-schedule-lease"),agg,"actual same delayed lease")
  if kind=="schedule-end":exact(value["phase"],"guard"if s.startswith("queued-")or s=="preview"else"finally",agg,"actual guard or drained schedule")
 decisions=[x["value"]["phase"]for x in rows if x["kind"]=="startup-qa-startup-decision"]
 if decisions:exact(decisions,["admission"]if s in ("precheck-retired","health-fault")else["admission","publication"],agg,"actual ordered decisions")
def native_tray(root,sig,v,pid,initial,frequency,agg):
 from verify_extended_native import review_physical_keys
 must=agg.must;inte=agg.int_is;h=initial['ownedHwnd'];frame=initial['frame'];f=frequency
 fields='schema frequency ownedHwnd anchorX anchorY anchorNative anchorKeys anchorCursor issuedTick open before moveTick moveSucceeded afterMove highlight shot beforeDown keyBefore downTick downReturned downObserved downState upTick upReturned upObserved upCursor result complete phase'.split()
 must(type(v)is dict and set(v)==set(fields) and v['schema']=='startup-native-tray-driver-v52' and v['phase']=='complete' and v['complete']is True and inte(v['frequency'])and v['frequency']==f and v['ownedHwnd']==h,'actual complete genuine native tray driver receipt')
 exact(v,agg.read(root,sig+'-tray-native-driver.json'),agg,'actual exact separate native driver journal')
 must(not(root/('app-'+sig+'-tray-native-red.json')).exists(),'first native menu observer failure remains RED')
 op=agg.read(root,'app-'+sig+'-tray-native-open.json');hi=agg.read(root,'app-'+sig+'-tray-native-highlight.json');ret=agg.read(root,'app-'+sig+'-tray-native-return.json')
 exact(v['open'],op,agg,'actual app created native open popup proof');exact(v['highlight'],hi,agg,'actual app native mouse highlight receipt');exact(v['result'],ret,agg,'actual app TrackPopupMenu exact return')
 names='pid thread hwnd menu popup popupClass owner foreground menuMode count id position flags label item outer x y'.split()
 must(set(op)==set(names+['schema','initTick','tick','frequency'])and op['schema']=='qa-native-tray-menu-v52'and op['frequency']==f and all(inte(op[k])for k in ('pid','thread','hwnd','menu','popup','owner','foreground','menuMode','count','id','position','flags','x','y','initTick','tick')) and
      op['pid']==pid and op['hwnd']==op['owner']==op['foreground']==h and op['menu']>0 and op['popup']>0 and op['popup']!=h and op['thread']>0 and op['popupClass']=='#32768' and op['count']==6 and op['id']==op['position']==3 and op['label']=='Cancel reconnect','actual exact owned app popup, original native enabled command label')
 def rect(b):
  must(type(b)is dict and set(b)=={'left','top','right','bottom'} and all(inte(b[k])for k in b)and b['left']<b['right'] and b['top']<b['bottom'],'actual finite native physical menu rectangle')
 for x in (op['item'],op['outer']):rect(x)
 q,o=op['item'],op['outer'];x,y=op['x'],op['y']
 must(frame['left']<=o['left']<=q['left']<x<q['right']<=o['right']<=frame['right']and frame['top']<=o['top']<=q['top']<y<q['bottom']<=o['bottom']<=frame['bottom']and(x,y)==(q['left']+(q['right']-q['left'])//2,q['top']+(q['bottom']-q['top'])//2),'actual entire visible native popup and exact item center in original owner frame')
 def native(n):
  must(type(n)is dict and set(n)==set(names) and all(inte(n[k])for k in ('pid','thread','hwnd','menu','popup','owner','foreground','menuMode','count','id','position','flags','x','y')),'actual independent native menu snapshot')
  for k in names:
   if k not in ('flags','menuMode'):exact(n[k],op[k],agg,'actual same live owned menu item identity '+k)
  must((n['menuMode']&0x14)==0x14 and not(n['menuMode']&0xA) and(n['flags']&0x913)==0 and 0<=n['flags']<2**32,'actual true popup mode and enabled native command')
 must((op['menuMode']&0x14)==0x14 and not(op['menuMode']&0xA) and(op['flags']&0x913)==0 and 0<=op['flags']<2**32,'actual app native menu mode/enabled item')
 for k in ('before','afterMove','beforeDown','downState'):native(v[k])
 n=v['anchorNative'];c=v['anchorCursor'];ax,ay=v['anchorX'],v['anchorY']
 must(inte(ax)and inte(ay)and(ax,ay)!=(x,y)and(ax,ay)==(round((frame['left']+frame['right'])/2),round((frame['top']+frame['bottom'])/2-100))and
      set(n)=={'x','y','hit','root','foreground','pid'}and all(inte(n[k])for k in n)and(n['x'],n['y'],n['root'],n['foreground'],n['pid'])==(ax,ay,h,h,pid)and n['hit']>0 and set(c)=={'x','y','read'}and(c['x'],c['y'])==(ax,ay)and c['read']is True,'actual original owned main-root physical anchor before opening')
 review_physical_keys(v['anchorKeys'],agg);review_physical_keys(v['keyBefore'],agg)
 must(set(hi)=={'schema','pid','thread','hwnd','menu','id','flags','tick','frequency'}and hi['schema']=='qa-native-tray-highlight-v52' and all(inte(hi[k])for k in ('pid','thread','hwnd','menu','id','flags','tick','frequency')) and(hi['pid'],hi['thread'],hi['hwnd'],hi['menu'],hi['id'],hi['frequency'])==(pid,op['thread'],h,op['menu'],3,f)and(hi['flags']&0x8013)==0x8000 and not(hi['flags']&0x800),'actual native mouse WM_MENUSELECT exact owned command')
 shot=v['shot'];exact(shot,agg.read(root,sig+'-tray-menu-native.json'),agg,'exact independent native optical receipt')
 must(set(shot)=={'frame','sha256','width','height','pre','post','preTick','postTick'}and agg.geometry_exact(shot['frame'],frame)and inte(shot['width'])and inte(shot['height'])and(shot['width'],shot['height'])==(frame['right']-frame['left'],frame['bottom']-frame['top']),'actual full original owned frame single popup PNG')
 native(shot['pre']);native(shot['post']);agg.png(root,sig+'-tray-menu.png',shot['sha256'],shot['width'],shot['height'])
 must(v['moveSucceeded']is True and inte(v['downReturned'])and v['downReturned']==1 and v['downObserved']is True and inte(v['upReturned'])and v['upReturned']==1 and v['upObserved']is True,'actual one native cursor move/one physical down/release confirmed')
 c=v['upCursor'];must(set(c)=={'x','y','read'}and inte(c['x'])and inte(c['y'])and(c['x'],c['y'])==(x,y)and c['read']is True,'actual same physical click point through release')
 must(set(ret)=={'schema','pid','hwnd','menu','selected','openObserved','highlightObserved','tick','frequency'}and ret['schema']=='qa-native-tray-return-v52'and all(inte(ret[k])for k in ('pid','hwnd','menu','selected','tick','frequency'))and(ret['pid'],ret['hwnd'],ret['menu'],ret['selected'],ret['frequency'])==(pid,h,op['menu'],3,f) and ret['openObserved']is True and ret['highlightObserved']is True,'actual real TrackPopupMenu returned exact selected command3')
 times=[v['issuedTick'],op['initTick'],op['tick'],v['moveTick'],hi['tick'],shot['preTick'],shot['postTick'],v['downTick'],v['upTick'],ret['tick']]
 must(all(inte(t)for t in times)and times==sorted(times) and(v['downTick']-v['issuedTick'])*1000<=5000*f and(v['upTick']-v['downTick'])*1000<=1000*f,'actual original bounded popup open, mouse highlight, one optical and one physical click chronology')
 return True

def check(root,case,pid,initial,ready,post,agg,screen,inside):
 mode=ready["mode"];stages=STAGES[mode];rec=agg.read(root,"startup-network-checks.json")
 armed=agg.read(root,"app-startup-network-armed.json");complete=agg.read(root,"app-startup-network-complete.json")
 agg.must(set(armed)=={"stages","frequency"}and armed["stages"]==list(stages)and agg.int_is(armed["frequency"])and armed["frequency"]==ready["frequency"],"exact host clock and roster")
 exact(rec["frequency"],armed["frequency"],agg,"same clock");exact(rec["complete"],complete,agg,"actual complete receipt")
 exact(complete,dict(stages=len(stages),requests=0,forbidden=0,traceFailures=0),agg,"all stages with zero real transport")
 agg.must(set(rec)=={"frequency","rows","complete"}and len(rec["rows"])==len(stages),"actual exact driver roster")
 tr=agg.trace(root,"typed-refresh-native-trace.jsonl")
 lifecycle={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 agg.must(all(set(e)=={"kind","tick","operation","value"}and agg.int_is(e["operation"])and e["operation"]==0 and (e["kind"] in lifecycle or e["kind"].startswith("startup-qa-")) for e in tr),"no unrelated request or forbidden trace")
 baseevents=[e for e in tr if e["kind"]in lifecycle and e["kind"]!="ambient-network-check-suppressed"]
 want=["fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped"]+["disconnect-system-proxy-recover-skipped"]*(len(stages)+1 if mode=="reconnect-stop-lease"else 1)+["closed-http-handler"]
 exact([e["kind"]for e in baseevents],want,agg,"actual startup and stop close lifecycle")
 exact(baseevents[0]["value"],dict(profiles=3,nodes=4,routes=1,preferences=True),agg,"actual fresh synthetic seed")
 agg.must(all(e["value"]is None for e in tr if e["kind"] in lifecycle and e is not baseevents[0]),"no extra lifecycle values")
 events=[e for e in tr if e["kind"].startswith("startup-qa-")]
 cursor=0;ipc={"viewport-ready.ack":b"viewport-ready"};previous=0;latest=None;age_cursor={};elapsed_seconds=(tr[-1]["tick"]-tr[0]["tick"])/ready["frequency"];agg.must(0<=elapsed_seconds<=155,"bounded actual startup lifecycle trace")
 for i,(s,r) in enumerate(zip(stages,rec["rows"]),1):
  sig=f"startup-network-{i}-{s}";a=agg.read(root,"app-"+sig+"-armed.json");f=agg.read(root,"app-"+sig+".json");b=a["state"];z=f["state"];latest=f
  agg.must(set(a)==set(f)=={"state","durable"} and set(r)=={"stage","signal","action","stop","cancel","ready","check","final","cancelAction","tray","escape","signals"} and r["stage"]==s and r["signal"]==sig,"exact stage driver/app join")
  initc=dict.fromkeys(KEYS,0);initc["cancelSource"]=None
  state(b,s,i,initc,0 if mode=="startup-health-lease" else 1,mode!="startup-health-lease","Unchecked" if mode=="startup-health-lease" else "Reachable",agg,False)
  agg.must(b["revision"]>previous and all(agg.no(b[k])for k in ("busy","stopOwned","startOwned","networkOwned","manualOwned")) and b["message"]=="","actual fresh stage baseline")
  c,end,con,health=expected(mode,s);state(z,s,i,c,end,con,health,agg);agg.must(z["revision"]>=b["revision"],"actual monotonic revision")
  previous=z["revision"];changed=None;signals=[];populated={"final"}
  if mode=="reconnect-stop-lease":
   populated|={"action","stop"};peer(r["action"],pid,"StartupQaApply","ControlType.Button","Reconnect and apply",True,False,initial,agg)
   held=agg.read(root,"app-"+sig+"-stop-held.json");exact(held,dict(stage=s,endpoint=1,cancellable=False),agg,"actual noncancelable stop")
   x=agg.read(root,"app-"+sig+"-stop-phase.json");state(x,s,i,None,0,False,"Unchecked",agg,False)
   for k,v in dict(busy=True,stopOwned=True,stopCanceled=False,applyOpen=True,connectEnabled=True,applyEnabled=True,startOwned=False,status=STOP,connect="Cancel reconnect",apply="Cancel reconnect").items():exact(x[k],v,agg,"actual pending stop UI")
   agg.must(x["counts"]["stopCalls"]==1 and x["counts"]["stopReturns"]==x["counts"]["connectCalls"]==0,"actual pending old stop no new core")
   phase(root,r["stop"],x,sig,"stop",pid,initial,agg,screen,True)
   if s!="fresh":
    populated.add("cancel");v=agg.read(root,"app-"+sig+"-canceled.json");exact(v,dict(source=s[7:],stopPending=True,connectCalls=0),agg,"actual stop intent cancel")
    y=agg.read(root,"app-"+sig+"-cancel-phase.json");state(y,s,i,None,0,False,"Unchecked",agg,False)
    for k,w in dict(busy=True,stopOwned=True,stopCanceled=True,applyOpen=True,connectEnabled=False,applyEnabled=False,status=CANCEL,connect="Finishing stop",apply="Finishing stop").items():exact(y[k],w,agg,"actual pending canceled stop UI")
    phase(root,r["cancel"],y,sig,"cancel",pid,initial,agg,screen,True)
    exact(z["message"],CANCELLED,agg,"actual truthful canceled stop completion")
    if s in ("cancel-connect","cancel-apply"):
     populated.add("cancelAction");peer(r["cancelAction"],pid,"TypedQaConnect"if s=="cancel-connect"else"StartupQaApply","ControlType.Button","Cancel reconnect",True,s=="cancel-connect",initial,agg)
    if s=="cancel-escape":
     populated.add("escape");e=r["escape"];agg.must(set(e)=={"hwnd","pid","tick"}and agg.int_is(e["hwnd"])and e["hwnd"]==initial["ownedHwnd"] and agg.int_is(e["pid"])and e["pid"]==pid and agg.int_is(e["tick"]),"actual owned Escape")
    if s=="cancel-tray":
     populated.add("tray");signals.append("tray")
     agg.must(native_tray(root,sig,r["tray"],pid,initial,ready["frequency"],agg),"exact actual native popup command and physical receipt")
   signals.append("release")
  elif mode=="startup-health-lease":
   populated|={"action","ready"};peer(r["action"],pid,"TypedQaConnect","ControlType.Button","Connect",True,True,initial,agg)
   exact(agg.read(root,"app-"+sig+"-ready-held.json"),dict(stage=s,callerPending=True),agg,"actual readiness held")
   x=agg.read(root,"app-"+sig+"-ready-phase.json");state(x,s,i,None,0,False,"Unchecked",agg,False)
   exact(x["status"],"Starting system proxy",agg,"actual startup status before ready");exact(x["startOwned"],True,agg,"actual pending start")
   phase(root,r["ready"],x,sig,"ready",pid,initial,agg,screen)
   if s=="ready-cancel":
    populated.add("cancelAction");peer(r["cancelAction"],pid,"TypedQaConnect","ControlType.Button","Cancel connection",True,True,initial,agg)
   else:
    populated.add("check");signals.append("ready");x=agg.read(root,"app-"+sig+"-check-phase.json");state(x,s,i,None,1,True,"Checking",agg,False)
    exact(x["status"],CHECK,agg,"actual checking status");phase(root,r["check"],x,sig,"check",pid,initial,agg,screen)
    kind="precheck"if s=="precheck-retired"else"check";held=agg.read(root,"app-"+sig+"-"+kind+"-held.json")
    exact(held,dict(stage=s,endpoint=1,revision=x["revision"]) if kind=="precheck" else dict(stage=s,endpoint=1,startup=True,callerPending=True),agg,"actual checked endpoint hold")
    signals.append("change"if s in ("precheck-retired","health-stale")else"check")
  elif s=="manual-success":
   populated.add("action");peer(r["action"],pid,"RecheckQaButton","ControlType.Button","Recheck network",True,True,initial,agg)
   exact(z["message"],"Network connectivity verified",agg,"actual manual success")
  else:
   signals.append("event")
   if s in CHANGE:
    signals.append("change");v=agg.read(root,"app-"+sig+"-"+HOLD[s]+"-held.json");exact(v["stage"],s,agg,"actual held scheduler operation")
  if "change" in signals:
   changed=agg.read(root,"app-"+sig+"-changed.json")
   state(changed,s,i,None,1 if s in ("precheck-retired","health-stale","scheduled-stale-fault")else 2,True,"Unchecked"if s in ("precheck-retired","health-stale","scheduled-stale-fault")else"Reachable",agg,False)
   agg.must(b["revision"]<changed["revision"]<=z["revision"],"actual retired revision")
  if s=="scheduled-fault":exact(z["message"],FAILED,agg,"actual current fault feedback")
  if s in ("scheduled-stale-fault","precheck-retired","health-stale"):exact(z["modelStatus"],UNC,agg,"actual stale result preserves new revision")
  if s=="scheduled-stale-fault":exact(z["message"],"",agg,"stale fault cannot overwrite new UI")
  if s=="health-fault":exact(z["message"],"Synthetic health checker failed.",agg,"actual checker fault preserved")
  if s in ("ready-cancel","health-fault"):exact(z["modelStatus"],"Startup failed",agg,"actual startup failure not falsely connected")
  phase(root,r["final"],z,sig,"final",pid,initial,agg,screen)
  agg.must(all((r[k] is not None)==(k in populated)for k in ("action","stop","cancel","ready","check","final","cancelAction","tray","escape")),"exact required and absent actual phase proof")
  exact(list(r["signals"]),signals,agg,"exact driver control signals")
  if s=="cancel-tray":exact(r["signals"]["tray"],r["tray"]["issuedTick"],agg,"exact native tray signal")
  ipc[sig+".request"]=sig.encode();ipc[sig+".ack"]=(sig+"-captured").encode()
  expected_events=["fixture-armed"]+event_roster(mode,s)+["fixture-final"];chunk=events[cursor:cursor+len(expected_events)];cursor+=len(expected_events)
  verify_events(chunk,mode,s,i,b,z,changed,agg)
  # The durable reads precede their same-stage trace marker in the
  # exact producer; cap each derived age at that marker, not a future stage.
  for snapshot,marker in ((a,chunk[0]),(f,chunk[-1])):
   bound=(marker["tick"]-tr[0]["tick"])/ready["frequency"]
   agg.must(0<=bound<=elapsed_seconds,"actual durable snapshot stage age bound")
   durable(snapshot,ready,agg,age_cursor,bound)
  if s=="cancel-tray":
   menu=next(x for x in chunk if x["kind"]=="startup-qa-tray-menu");choice=next(x for x in chunk if x["kind"]=="startup-qa-tray-choice")
   agg.must(menu["tick"]<=r["tray"]["open"]["initTick"]<=r["tray"]["result"]["tick"]<=choice["tick"] and choice["value"]["selected"]==3,"real native menu proof joined to original exact app cancel event")

  for k in signals:
   v=r["signals"][k];agg.must(agg.int_is(v)and chunk[0]["tick"]<=v<=chunk[-1]["tick"],"actual ordered driver signal timestamp")
   ipc[sig+"."+k]=(sig+"-"+k).encode()
 agg.must(cursor==len(events),"no extra stage events")
 agg.check_ipc_signals(root,ipc)
 for k in ("subscriptions.bin","app-routes.bin","preferences.bin"):exact(post["hashes"][k],latest["durable"]["hashes"][k],agg,"same actual normal close durable final")
 return {"mode":mode,"actualStages":len(stages),"actualExternalNetwork":False,"actualSystemProxyChanged":False}
