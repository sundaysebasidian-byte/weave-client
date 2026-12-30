"""Exact extended native raw roster and common gates; parent owns ordinary,
all per-case Job/drain, canonical trace and full optical independent review."""
import json,pathlib
from verify_status_layout import verify as verify_status
from verify_network_settings import verify as verify_settings,verify_reopen
import verify_knot_lifecycle as knot
import verify_recheck as recheck
import verify_diagnostics as diagnostics
import verify_route_editor as routes
import verify_features as features
import verify_proxy_recovery as proxy
import verify_domain_recovery as domain
import verify_startup_network as startup
ROOT=pathlib.Path(__file__).resolve().parent
EXACT_SPECS={}
for mode,loc,layout,theme in [
 ('status-layout','en','wide','Light'),('status-layout','en','compact','Dark'),('status-layout','zh','wide','Dark'),('status-layout','zh','compact','Light'),
 ('network-settings','en','wide','Dark'),('network-reopen','en','wide','Dark'),('network-settings','zh','compact','Dark'),('network-reopen','zh','compact','Dark'),
 ('knot-lifecycle','en','wide','Dark'),('knot-lifecycle','zh','wide','Light'),
 ('recheck-lifecycle','en','wide','Dark'),('recheck-lifecycle','zh','compact','Dark'),
 ('diagnostics-lifecycle','en','wide','Dark'),('diagnostics-lifecycle','zh','compact','Dark'),
 ('route-editor','en','wide','Dark'),('route-editor-reopen','zh','compact','Light')]:
 EXACT_SPECS[f'typed-{mode}-{loc}-{layout}']=(mode,loc,layout,theme)
for mode,(loc,layout,theme,_) in features.SPECS.items():
 EXACT_SPECS[f'typed-{mode}-{loc}-{layout}']=(mode,loc,layout,theme)
EXACT_SPECS["typed-inspector-session-lease-en-wide"]=("inspector-session-lease","en","wide","Dark")
# Modern group 1: exact raw joins for the actual Connections modal. No raw
# screenshot-only or app self-assertion alone can satisfy this gate.
INSPECTOR_CASE="typed-inspector-session-lease-en-wide"
INSPECTOR_IDS=[f"00000000-0000-4000-8000-{i:012d}" for i in range(1,4)]
INSPECTOR_PHASES=["old-current","endpoint-retired","second-current","revision-retired","fresh-current","closed-fresh-row"]
INSPECTOR_RET="The connection session or network changed. The old snapshot was cleared. Close and reopen to see current connections."
INSPECTOR_STATUS="Showing 1 of 1 connections\nCore total (includes direct): 128 B downloaded, 64 B uploaded"
INSPECTOR_EMPTY="No active connections.\nCore total (includes direct): 128 B downloaded, 64 B uploaded"

def inspector_count(row,want,agg):
 agg.must(type(row)is dict and set(row)==set(want) and all(agg.int_is(row[k]) and row[k]==v for k,v in want.items()),"actual exact Inspector count roster")

def inspector_trace(tr,armed,held,retired,closed,complete,checks,agg):
 # Ordinary lifecycle is independently checked by common_trace; this verifies
 # exact actual closed controller/modal flow and inter-thread causality.
 events=[e for e in tr if e["kind"].startswith("inspector-")]
 kinds={"endpoint":2,"modal-opened":3,"model-read-entered":5,"http-get":5,
        "model-read-returned":4,"model-read-drained":5,"http-held-caller-canceled":1,
        "model-read-canceled":1,"modal-retired":2,"modal-closed":3,
        "same-endpoint-revision":1,"model-close-entered":1,"http-delete":1,
        "model-close-returned":1,"controller-disposed":1,"old-controller-disposed":1}
 by={k:[e for e in events if e["kind"]=="inspector-"+k] for k in kinds}
 agg.must(len(events)==sum(kinds.values()) and all(len(by[k])==n for k,n in kinds.items()) and
  all(agg.int_is(e["tick"]) and e["tick"]>0 and type(e["value"])is dict for e in events),"actual exact finite Inspector trace roster")
 def ordered(*es):
  agg.must(all(a["tick"]<=b["tick"] for a,b in zip(es,es[1:])),"actual Inspector event order")
 def values(e,w):
  v=e["value"];agg.must(set(v)==set(w) and all(type(v[k])is type(x) and v[k]==x for k,x in w.items()),"actual typed Inspector event fields "+e["kind"])
 def one(k):return by[k][0]
 def entry(k,n):return by[k][n-1]
 g=armed["generation"];rev=armed["revision"];freq=armed["frequency"]
 agg.must(set(armed)=={"generation","revision","port","frequency"} and all(agg.int_is(x) for x in armed.values()) and g==1 and rev>=0 and armed["port"]==1 and freq>0 and checks["frequency"]==freq,"actual initial Inspector identity/clock")
 for i,e in enumerate(by["endpoint"],1):values(e,{"generation":i,"port":1,"newReference":True})
 for i,e in enumerate(by["modal-opened"],1):values(e,{"ordinal":i,"generation":1 if i==1 else 2,"revision":rev+int(i==3)})
 for i in range(1,6):
  gen=1 if i<=2 else 2
  ent,get,drain=entry("model-read-entered",i),entry("http-get",i),entry("model-read-drained",i)
  values(ent,{"ordinal":i,"generation":gen,"apps":False,"callerCancelled":False})
  values(get,{"ordinal":i,"callerCancelled":False});values(drain,{"ordinal":i,"activeReads":0})
  ordered(ent,get,drain)
  if i!=2:
   ret=entry("model-read-returned",i if i==1 else i-1);ids=[] if i==5 else [INSPECTOR_IDS[0 if i==1 else i-2]]
   values(ret,{"ordinal":i,"generation":gen,"ids":ids});ordered(get,ret,drain)
  else:
   cancel,model=one("http-held-caller-canceled"),one("model-read-canceled")
   values(cancel,{"ordinal":2,"actual":True});values(model,{"ordinal":2,"generation":1,"callerCancelled":True})
   values(one("old-controller-disposed"),{"generation":1});ordered(get,entry("endpoint",2),cancel,model,one("old-controller-disposed"),drain)
   agg.must(set(held)=={"ordinal","tick","frequency","callerCancelled"} and agg.int_is(held["ordinal"]) and held["ordinal"]==2 and agg.int_is(held["frequency"]) and held["frequency"]==freq and agg.no(held["callerCancelled"]) and
    all(agg.int_is(x) for x in (held["tick"],checks["replaceTick"],checks["reviseTick"])) and get["tick"]<=held["tick"]<=checks["replaceTick"]<=entry("endpoint",2)["tick"]<=cancel["tick"] and
    0<=(cancel["tick"]-held["tick"])*1000/freq<4000 and 0<=(checks["replaceTick"]-held["tick"])*1000/freq<2500,"actual held controller canceled by modal caller before deadline")
 for i in range(1,3):
  e=entry("modal-retired",i);r=retired[i-1]
  want={"ordinal":i,"revision":rev,"observedRevision":rev+int(i==2),"generation":2,"rows":0,"apps":0,"actionsDisabled":True,"canceled":True,"status":INSPECTOR_RET}
  values(e,want);agg.must(set(r)==set(want)|{"counts"} and all(type(r[k])is type(x) and r[k]==x for k,x in want.items()),"actual retired app/trace same state")
  # Clear happens synchronously with cancellation, model read drain can
  # legitimately precede or follow this exact UI clear.
  counts=r["counts"];active=counts["activeReads"]
  agg.must(agg.int_is(active) and active in ([0,1] if i==1 else [0]),"actual bounded held read state")
  inspector_count(counts,dict(generation=2,gets=i+1,deletes=0,activeReads=active,opens=i,closes=i-1,retired=i),agg)
  ordered(entry("modal-opened",i),e,entry("modal-closed",i))
 for i,r in enumerate(closed,1):
  e=entry("modal-closed",i)
  w={"ordinal":i,"readDrained":True,"unsubscribed":True,"closed":True,"canceled":True}
  values(e,w);agg.must(set(r)==set(w)|{"counts"} and all(type(r[k])is type(v) and r[k]==v for k,v in w.items()),"actual modal drain receipt equals trace")
  inspector_count(r["counts"],dict(generation=2,gets=[2,3,5][i-1],deletes=int(i==3),activeReads=0,opens=i,closes=i,retired=min(i,2)),agg)
 ordered(entry("endpoint",1),entry("modal-opened",1),entry("model-read-entered",1),entry("model-read-drained",1),entry("model-read-entered",2),entry("model-read-drained",2),entry("modal-closed",1),entry("modal-opened",2),entry("model-read-entered",3),entry("model-read-drained",3),one("same-endpoint-revision"),entry("modal-retired",2),entry("modal-closed",2),entry("modal-opened",3),entry("model-read-entered",4),entry("model-read-drained",4),one("model-close-entered"),one("http-delete"),one("model-close-returned"),entry("model-read-entered",5),entry("model-read-drained",5),entry("modal-closed",3),one("controller-disposed"))
 ordered(entry("endpoint",2),entry("modal-retired",1));agg.must(entry("model-read-drained",3)["tick"]<=checks["reviseTick"]<=one("same-endpoint-revision")["tick"],"actual revision issued after second current read")
 values(one("same-endpoint-revision"),{"before":rev,"after":rev+1,"generation":2,"sameReference":True})
 values(one("model-close-entered"),{"id":INSPECTOR_IDS[2],"generation":2});values(one("http-delete"),{"id":INSPECTOR_IDS[2]});values(one("model-close-returned"),{"id":INSPECTOR_IDS[2],"generation":2})
 values(one("controller-disposed"),{"actual":True})
 agg.must(set(complete)=={"counts","closedHttpOnly","forbidden","requests","traceFailures"} and agg.yes(complete["closedHttpOnly"]) and all(agg.int_is(complete[k])and complete[k]==0 for k in ("forbidden","requests","traceFailures")),"actual closed-only no forbidden network gate")
 inspector_count(complete["counts"],dict(generation=2,gets=5,deletes=1,activeReads=0,opens=3,closes=3,retired=2),agg)

def inspector_snapshot(s,phase,pid,frame,agg):
 agg.must(set(s)=={"phase","peers","controls","rows","selection"} and s["phase"]==phase and type(s["peers"])is list and type(s["controls"])is list and type(s["rows"])is list,"actual Inspector snapshot schema")
 retired=phase in ("endpoint-retired","revision-retired");empty=phase=="closed-fresh-row"
 active=not(retired or empty)
 ps=s["peers"];cs=s["controls"];rows=s["rows"]
 agg.must(len(ps)==(7 if active else 5) and len(cs)==4 and len(rows)==int(active),"actual exact Inspector peer roster")
 ids=["InspectorQaDialog","InspectorQaStatus","InspectorQaRefresh","InspectorQaEnd"]
 typ=["ControlType.Window","ControlType.Text","ControlType.Button","ControlType.Button","ControlType.Button"]
 names=["Connections",INSPECTOR_RET if retired else INSPECTOR_EMPTY if empty else INSPECTOR_STATUS,"Refresh","End selected connection","Close"]
 seen=set()
 for i,p in enumerate(ps+cs):
  agg.must(agg.int_is(p["pid"]) and p["pid"]==pid and type(p["runtimeId"])is str and p["runtimeId"] and p["runtimeId"] not in seen and agg.flag(p["enabled"]) and agg.flag(p["offscreen"]),"actual distinct owned Inspector peer")
  seen.add(p["runtimeId"])
  if i<len(ps):
   agg.must(agg.no(p["offscreen"]),"actual visible Inspector peer");agg.absolute_peer(p,frame)
   if i:agg.must(p["left"]>=ps[0]["left"] and p["top"]>=ps[0]["top"] and p["left"]+p["width"]<=ps[0]["left"]+ps[0]["width"] and p["top"]+p["height"]<=ps[0]["top"]+ps[0]["height"],"actual peer inside owned modal")
 for i,p in enumerate(ps[:5]):
  agg.must((i==4 or p["id"]==ids[i]) and p["type"]==typ[i] and p["name"].replace("\r\n","\n")==names[i],"actual exact Inspector visible semantic peer")
 for p,w in [(ps[2],not retired),(ps[3],active),(ps[4],True),*[(p,not retired)for p in cs]]:
  agg.must(p["enabled"] is w,"actual Inspector action/control enablement")
 agg.must([p["id"]for p in cs]==["ConnectionInspectorViews","ConnectionInspectorSort","ConnectionInspectorProtocol","InspectorQaFilter"],"actual exact Inspector controls")
 if active:
  i=["old-current","second-current","fresh-current"].index(phase)
  uid=INSPECTOR_IDS[i];host=["old.qa.invalid","second.qa.invalid","fresh.qa.invalid"][i]
  sel=s["selection"];agg.must(type(sel)is dict and set(sel)=={"selected","ownerId","list","host"} and agg.yes(sel["selected"]) and rows==[ps[5]] and
   ps[5]["id"]=="InspectorQaRow-"+uid and ps[5]["type"]=="ControlType.ListItem" and agg.yes(ps[5]["enabled"]) and ps[6]["name"]==host and ps[6]["type"]=="ControlType.Text" and sel["host"]==ps[6],"actual current GUID row and visible target")
  owner=sel["list"];agg.must(owner["id"]=="InspectorQaRows" and owner["type"]=="ControlType.List" and owner["pid"]==pid and type(sel["ownerId"])is str and sel["ownerId"]==owner["runtimeId"] and sel["ownerId"] and sel["ownerId"] not in seen,"actual selected row container identity")
 else:agg.must(s["selection"] is None,"actual no stale selection")

def inspector_controls_coherent(ss,frame,agg,realized):
 # UIA Rect.Empty serializes actual double +/-Infinity as exact strings.
 # Only the two observed Groups may be temporarily unrealized; never count
 # that state, and all four controls must fit within modal and frame.
 ids=('ConnectionInspectorViews','ConnectionInspectorSort','ConnectionInspectorProtocol','InspectorQaFilter')
 types=('ControlType.Group','ControlType.ComboBox','ControlType.Group','ControlType.Edit')
 cs=ss['controls'];dlg=ss['peers'][0];ready=True
 agg.must(len(cs)==4,'actual Inspector exact control roster')
 for i,p in enumerate(cs):
  agg.must(p['id']==ids[i] and p['type']==types[i] and p['pid']==dlg['pid'] and type(p['runtimeId']) is str and p['runtimeId'] and type(p['offscreen']) is bool,'actual Inspector control semantic ownership')
  if p['offscreen']:
   agg.must(i in (0,2) and [p[k] for k in ('left','top','width','height')]==['Infinity','Infinity','-Infinity','-Infinity'],'actual Inspector known Group offscreen Rect.Empty only during realization')
   agg.must(p['id'] not in realized,'actual Inspector Group became unrealized after first visible realization')
   ready=False;continue
  agg.absolute_peer(p,frame)
  agg.must(p['left']>=dlg['left'] and p['top']>=dlg['top'] and p['left']+p['width']<=dlg['left']+dlg['width'] and p['top']+p['height']<=dlg['top']+dlg['height'],'actual Inspector visible control outside dialog')
  if i in (0,2):realized.add(p['id'])
 return ready

def inspector_settle_proof(proof,phase,row,shot,pid,frame,frequency,agg):
 must=agg.must;eq=agg.eq
 must(type(proof)is dict and set(proof)=={'schema','phase','frequency','samples','before','after','shot','captureStarted','captureCompleted','complete'} and proof['schema']=='inspector-physical-settle-v23-1' and proof['phase']==phase and type(proof['frequency'])is int and proof['frequency']==frequency and frequency>0 and proof['shot']=='inspector-'+phase and all(proof[k]is True for k in ('captureStarted','captureCompleted','complete')),'actual completed exact Inspector settlement/capture receipt')
 samples=proof['samples'];must(type(samples)is list and 3<=len(samples)<=32,'actual bounded Inspector sample roster')
 prev=None;identity=None;stable=0;start=None;last=None;realized=set()
 def sample_key(v):return {k:v[k]for k in ('ownedHwnd','frame','snapshot','tooltips')}
 def validate(v,pre=True):
  nonlocal prev,identity
  must(type(v)is dict and type(v.get('valid'))is bool and agg.int_is(v.get('tick')) and v['tick']>=0 and agg.finite_coord(v.get('elapsedMilliseconds')) and v['elapsedMilliseconds']>=0 and (not pre or v['elapsedMilliseconds']<=2500),'actual Inspector sample type/timing and original pre-settle bound')
  if prev is not None:must(v['tick']>prev['tick']and v['elapsedMilliseconds']>=prev['elapsedMilliseconds']and abs((v['tick']-prev['tick'])*1000/frequency-(v['elapsedMilliseconds']-prev['elapsedMilliseconds']))<=10,'actual ordered Stopwatch sample timestamps')
  prev=v
  if not v['valid']:
   must(set(v)=={'valid','tick','elapsedMilliseconds'},'actual failed sample cannot claim state');return False
  must(set(v)=={'valid','tick','elapsedMilliseconds','ownedHwnd','frame','snapshot','tooltips'} and agg.int_is(v['ownedHwnd']) and v['ownedHwnd']==shot['ownedHwnd'] and agg.held_json_equal(v['frame'],frame),'actual exact owned HWND and physical frame in every Inspector observation')
  inspector_snapshot(v['snapshot'],phase,pid,frame,agg)
  ss=v['snapshot'];ps=ss['peers']+ss['controls']+([ss['selection']['list']]if ss['selection']is not None else [])
  current=[{k:(None if k=='offscreen' and i in (len(ss['peers']),len(ss['peers'])+2) else p[k]) for k in ('id','name','pid','type','runtimeId','enabled','offscreen')}for i,p in enumerate(ps)]
  if identity is None:identity=current
  else:must(agg.held_json_equal(identity,current),'actual Inspector owner/semantic runtime identity unchanged throughout settlement')
  tips=v['tooltips'];must(type(tips)is list and len(tips)<=16,'actual bounded visible owned ToolTip observation')
  seen=set()
  for tip in tips:
   must(type(tip)is dict and set(tip)=={'runtimeId','pid','type','offscreen','enabled','geometry'} and type(tip['runtimeId'])is str and tip['runtimeId'] and tip['runtimeId'] not in seen and type(tip['pid'])is int and tip['pid']==pid and tip['type']=='ControlType.ToolTip' and tip['offscreen']is False and agg.flag(tip['enabled']),'actual sanitized owned visible ToolTip identity')
   seen.add(tip['runtimeId']);g=tip['geometry'];must(g is None or(type(g)is dict and set(g)=={'left','top','width','height'}and agg.held_rect(g)),'actual bounded tooltip geometry or explicit unavailable')
  must(seen.isdisjoint(p['runtimeId']for p in ps),'actual separate tooltip runtime identity')
  return inspector_controls_coherent(ss,frame,agg,realized)
 for i,v in enumerate(samples):
  if not validate(v) or v['tooltips']:
   stable=0;start=None;last=None;continue
  key=sample_key(v)
  if last is not None and agg.held_json_equal(last,key):stable+=1
  else:stable=1;start=v['tick']
  last=key
  if stable>=3 and (v['tick']-start)*1000/frequency>=150:must(i==len(samples)-1,'actual stop at first complete three-sample stable settlement')
 must(stable>=3 and last is not None and (samples[-1]['tick']-start)*1000/frequency>=150,'actual three consecutive exact coherent tooltip-free UIA samples over at least150ms')
 before=proof['before'];after=proof['after'];must(validate(before) and not before['tooltips'] and agg.held_json_equal(last,sample_key(before)),'actual immediate before capture same settled state, no tooltip')
 must(validate(after,False) and not after['tooltips'] and agg.held_json_equal(sample_key(before),sample_key(after)),'actual exact post-capture immutable full Inspector state/geometry/tooltip-free proof')
 must(agg.held_json_equal(before['snapshot'],row['before'])and agg.held_json_equal(after['snapshot'],row['after'])and agg.held_json_equal(before['snapshot']['peers'],shot['peers']),'actual exact legacy before/after snapshots and owned screenshot bound to new settlement proof')
 return True

# Disabled local draft: additional intentional local help action only.
# Original six exact pointer-free settlement checks are independent and unchanged.
INSPECTOR_HELP_TEXT='Press Ctrl+F to focus search. Filter by destination, protocol or rule.'
INSPECTOR_HELP_SCHEMA='inspector-local-help-v56'

def inspector_local_help_proof(proof,original,shot_before,shot_clear,closed_tick,pid,agg,inspector_snapshot,inspector_controls_coherent):
    m=agg.must; eq=agg.held_json_equal
    def ints(x):return type(x)is int and x>0
    def has(x,names):return type(x)is dict and set(x)==set(names.split())
    def span(first,last,limit):return (last-first)*1000/frequency<=limit
    def tick(x):m(ints(x),'actual local help monotonic positive tick');return x
    def times(*rows):m(all(a<=b for a,b in zip(rows,rows[1:])),'actual local help causal tick ordering')
    m(has(proof,'schema frequency originalShot ownedHwnd frame initialCloseFocus beforeFocus away key shortcutSamples afterFocus hover showSamples before after closeFocus clearMove clearSamples clearWitnesses clearBefore clearAfter complete') and proof['schema']==INSPECTOR_HELP_SCHEMA and proof['complete'] is True,'actual completed intentional local-help receipt')
    frequency=proof['frequency'];m(ints(frequency) and frequency==original['frequency'],'actual same original system clock')
    frame=original['after']['frame'];hwnd=original['after']['ownedHwnd'];ss=original['after']['snapshot'];status=ss['peers'][1];close=ss['peers'][4];filter_peer=ss['controls'][3]
    m(original['after']['tooltips']==[] and proof['originalShot']=='inspector-closed-fresh-row' and eq(frame,proof['frame']) and ints(proof['ownedHwnd']) and hwnd==proof['ownedHwnd'],'actual local help starts after exact original clean frame')
    inspector_snapshot(ss,'closed-fresh-row',pid,frame,agg)
    realized={'ConnectionInspectorViews','ConnectionInspectorProtocol'}
    m(inspector_controls_coherent(ss,frame,agg,realized),'actual original four controls fully physically visible')
    def focus(p,target,elapsed=False):
        m(has(p,'peer keyboardFocus focusable ownedHwnd tick'+(' elapsedMilliseconds' if elapsed else '')) and p['keyboardFocus'] is True and p['focusable'] is True and ints(p['ownedHwnd']) and p['ownedHwnd']==hwnd and eq(p['peer'],target),'actual exact owned focus target, not stale or unrelated')
        if elapsed:m(agg.finite_coord(p['elapsedMilliseconds']) and 0<=p['elapsedMilliseconds']<=1500,'actual bounded shortcut focus observation')
        return tick(p['tick'])
    def move(p,target):
        m(has(p,'peer ownedHwnd begin end x y hit root foreground pid') and eq(p['peer'],target) and target['id'] in ('InspectorQaStatus','InspectorQaFilter') and all(ints(p[k])for k in ('ownedHwnd','hit','root','foreground','pid')) and p['ownedHwnd']==p['root']==p['foreground']==hwnd and p['pid']==pid,'actual deliberate local hover inside exact owned foreground HWND/PID')
        import math
        m(type(p['x'])is int and type(p['y'])is int and p['x']==math.floor(target['left']+target['width']/2) and p['y']==math.floor(target['top']+target['height']/2) and target['left']<p['x']<target['left']+target['width'] and target['top']<p['y']<target['top']+target['height'],'actual strict interior peer physical hover point')
        agg.absolute_peer(target,frame);start,end=tick(p['begin']),tick(p['end']);times(start,end); return start,end
    initial=focus(proof['initialCloseFocus'],close);away=move(proof['away'],status);before_focus=focus(proof['beforeFocus'],close)
    key=proof['key'];m(has(key,'key begin end') and key['key']=='Ctrl+F','actual one user shortcut');key_begin,key_end=tick(key['begin']),tick(key['end'])
    times(original['after']['tick'],initial,*away,before_focus,key_begin,key_end)
    samples=proof['shortcutSamples'];m(type(samples)is list and 1<=len(samples)<=32,'actual bounded observed shortcut focus samples')
    prev=key_end;prior_elapsed=None;prior_tick=None
    for i,p in enumerate(samples):
        target=filter_peer if i==len(samples)-1 else close
        t=focus(p,target,True);times(prev,t)
        if prior_elapsed is not None:m(p['elapsedMilliseconds']>=prior_elapsed and abs((t-prior_tick)*1000/frequency-(p['elapsedMilliseconds']-prior_elapsed))<=10,'actual shortcut same-clock elapsed')
        prior_elapsed=p['elapsedMilliseconds'];prior_tick=t;prev=t
    after_focus=focus(proof['afterFocus'],filter_peer);hover=move(proof['hover'],filter_peer);times(prev,after_focus,*hover)
    m((proof['hover']['x'],proof['hover']['y'])!=(proof['away']['x'],proof['away']['y']),'actual intentional hover moves from distinct status point')
    m(span(key_end,prev,1500),'actual shortcut not an unbounded delayed focus')
    def state(p,target,pre=True,allow_invalid=False):
        m(has(p,'sample focus helpText filterValueEmpty pointerCurrent pointerBefore pointerAfter tip endTick') and p['helpText']==INSPECTOR_HELP_TEXT and p['filterValueEmpty'] is True and p['pointerCurrent'] is True,'actual exact localized accessible help, no changed draft, actual current pointer')
        mv=proof['hover'] if eq(target,filter_peer) else proof['clearMove'];ptr={k:mv[k]for k in ('x','y','hit','root','foreground','pid')}
        m(eq(p['pointerBefore'],ptr) and eq(p['pointerAfter'],ptr),'actual exact current intentional pointer position hit owner before and after observation')
        s=p['sample'];m(has(s,'valid tick elapsedMilliseconds ownedHwnd frame snapshot tooltips') and (s['valid'] is True or allow_invalid and s['valid'] is False) and ints(s['ownedHwnd']) and s['ownedHwnd']==hwnd and eq(s['frame'],frame) and eq(s['snapshot'],ss) and agg.finite_coord(s['elapsedMilliseconds']) and s['elapsedMilliseconds']>=0 and (not pre or s['elapsedMilliseconds']<=2500),'actual same full original state/owned frame and bounded intentional help observation')
        m(inspector_controls_coherent(s['snapshot'],frame,agg,realized),'actual same four visible controls')
        start=tick(s['tick']);f=focus(p['focus'],target);end=tick(p['endTick']);times(start,f,end)
        tips=s['tooltips'];m(type(tips)is list and len(tips)<=1,'actual at most one owned intentional static tooltip')
        if tips:
            t=tips[0];m(has(t,'runtimeId pid type offscreen enabled geometry') and type(t['runtimeId'])is str and t['runtimeId'] and t['runtimeId'] not in {q['runtimeId']for q in ss['peers']+ss['controls']} and ints(t['pid']) and t['pid']==pid and t['type']=='ControlType.ToolTip' and t['offscreen']is False and t['enabled']is True,'actual separate owned visible tooltip runtime identity')
            g=t['geometry'];m(g is None or(has(g,'left top width height') and agg.held_rect(g)),'actual sanitized tooltip geometry')
        tip=p['tip']
        if s['valid'] is False:m(allow_invalid and tips==[] and tip is None,'actual incomplete tooltip enumeration cannot prove either visible or clear')
        if tip is not None:
            m(len(tips)==1 and has(tip,'runtimeId pid type offscreen geometry nameMatches textMatches text') and all(eq(tip[k],tips[0][k])for k in ('runtimeId','pid','type','offscreen','geometry')) and tip['text']==INSPECTOR_HELP_TEXT and type(tip['nameMatches'])is bool and type(tip['textMatches'])is bool and (tip['nameMatches']or tip['textMatches']) and tip['geometry']is not None,'actual exact same visible intentional static tooltip content and geometry')
            agg.absolute_peer(tip['geometry'],frame)
        else:m(not tips or len(tips)==1,'actual transition may not manufacture a text receipt')
        return start,end
    def chain(rows,target,prev,pre=True,allow_invalid=False):
        prior=None
        for p in rows:
            st,en=state(p,target,pre,allow_invalid);times(prev,st,en);prev=en
            if prior is not None:
                a,b=prior['sample'],p['sample'];m(b['tick']>a['tick'] and b['elapsedMilliseconds']>=a['elapsedMilliseconds'] and abs((b['tick']-a['tick'])*1000/frequency-(b['elapsedMilliseconds']-a['elapsedMilliseconds']))<=10,'actual ordered same-clock tooltip samples')
            prior=p
        return prev
    show=proof['showSamples'];m(type(show)is list and 1<=len(show)<=32 and all(p['tip']is None for p in show[:-1]) and show[-1]['tip']is not None,'actual stop at first exact intentional tooltip content')
    prev=chain(show,filter_peer,hover[1]);before=proof['before'];prev=chain([show[-1],before],filter_peer,show[-1]['sample']['tick']) # exact same-clock pre-capture; first already checked
    m(eq(show[-1]['tip'],before['tip']) and before['tip']is not None,'actual unchanged intentional tooltip immediately before screenshot')
    after=proof['after'];prev=chain([before,after],filter_peer,before['sample']['tick'],False);m(eq(before['tip'],after['tip']) and after['tip']is not None,'actual intentional tooltip same across screenshot, no recapture')
    m(span(hover[1],before['sample']['tick'],2500),'actual intentional hover bounded before capture')
    cf=focus(proof['closeFocus'],close);cm=move(proof['clearMove'],status);times(prev,cf,*cm)
    clear=proof['clearSamples'];m(type(clear)is list and 3<=len(clear)<=32,'actual deliberate leave includes at least three clear observations')
    prev=chain(clear,close,cm[1],allow_invalid=True);n=0;since=None
    witnesses=proof['clearWitnesses'];m(type(witnesses)is list and len(witnesses)==len(clear),'actual one clear identity witness per bounded observation')
    known=after['tip'];previous_end=cm[1]
    for i,p in enumerate(clear):
        w=witnesses[i];m(has(w,'ordinal startTick rows complete incomplete') and type(w['ordinal'])is int and w['ordinal']==i+1 and w['complete'] is True and type(w['incomplete'])is bool,'actual exact completed clear observation witness')
        start=tick(w['startTick']);times(previous_end,start,p['sample']['tick'])
        rows=w['rows'];m(type(rows)is list and len(rows)<=32,'actual bounded witnessed tooltip reads')
        transition=False;visible=False;incomplete=False;rowprev=start
        for j,r in enumerate(rows):
            m(has(r,'first second transition') and has(r['first'],'runtimeId pid type offscreen tick') and has(r['second'],'runtimeId pid type offscreen enabled tick'),'actual exact two-read tooltip witness shape')
            f,s=r['first'],r['second']
            t0,t1=tick(f['tick']),tick(s['tick']);times(rowprev,t0,t1,p['sample']['tick']);rowprev=t1
            if r['transition'] is None:
                m(not incomplete and j==len(rows)-1 and all(q['runtimeId']==''and type(q['pid'])is int and q['pid']==pid and q['type']=='ControlType.Custom'and q['offscreen'] is False for q in (f,s))and s['enabled'] is False,'actual exact twice-read same-PID disabled blank proxy after the original photographed known tooltip; no visible or clear credit')
                incomplete=True
            else:
                m(type(r['transition'])is bool and all(q['runtimeId']==known['runtimeId']and type(q['pid'])is int and q['pid']==pid and q['type']==known['type']=='ControlType.ToolTip'for q in (f,s)) and f['offscreen'] is False and type(s['offscreen'])is bool and s['enabled'] is True and r['transition'] is s['offscreen'],'actual only exact prior owned tooltip may exhibit offscreen transition')
                transition|=r['transition'];visible|=not r['transition']
        tips=p['sample']['tooltips']
        m(p['tip'] is None,'actual clear phase never re-reads retiring tooltip text or manufactures a semantic receipt')
        m(w['incomplete'] is incomplete and p['sample']['valid'] is (not incomplete),'actual invalid clear observation exactly joined to recorded retiring provider evidence')
        if incomplete:m(tips==[] and p['tip'] is None,'actual no clear credit or visible evidence for incomplete enumeration')
        else:m(bool(tips)==visible and all(t['runtimeId']==known['runtimeId'] and t['pid']==pid for t in tips),'actual all visible clear candidates joined to exact prior tooltip witness')
        previous_end=p['endTick']
        if not incomplete and not tips and p['tip'] is None and not transition:
            if n==0:since=p['sample']['tick']
            n+=1
        else:n=0;since=None
        if n>=3 and (p['sample']['tick']-since)*1000/frequency>=150:m(i==len(clear)-1,'actual first fully cleared stable tooltip settlement')
    m(n>=3 and (clear[-1]['sample']['tick']-since)*1000/frequency>=150,'actual three stable clear observations over >=150ms')
    cb=proof['clearBefore'];prev=chain([clear[-1],cb],close,clear[-1]['sample']['tick']);ca=proof['clearAfter'];prev=chain([cb,ca],close,cb['sample']['tick'],False)
    m(cb['sample']['tooltips']==ca['sample']['tooltips']==[] and cb['tip']is ca['tip']is None and span(cm[1],cb['sample']['tick'],2500),'actual tooltip absent across separate clean capture and within original optical bound')
    times(prev,tick(closed_tick))
    for shot,label in ((shot_before,'inspector-intentional-filter-help'),(shot_clear,'inspector-intentional-filter-help-cleared')):
        m(shot['label']==label and eq(shot['frame'],frame) and shot['ownedHwnd']==hwnd and eq(shot['peers'],ss['peers']+[filter_peer]),'actual separate intentional/cleared complete owned screenshot identity and anchors')
    return True


def check_inspector(root,pid,initial,agg):
 x=agg.read(root,"inspector-session-lease-checks.json")
 agg.must(set(x)=={"frequency","opens","shots","closes","refresh","end","replaceTick","reviseTick"} and all(agg.int_is(x[k])and x[k]>0 for k in ("frequency","replaceTick","reviseTick")) and len(x["opens"])==len(x["closes"])==3 and len(x["shots"])==6,"actual Inspector action receipt shape")
 for p in x["opens"]:
  agg.must(p["id"]=="OpenConnections" and p["name"]=="Connections" and p["type"]=="ControlType.Button" and agg.yes(p["enabled"]),"actual open action peer")
  agg.held_viewport_proof(p,pid,True,initial)
 for phase,row in zip(INSPECTOR_PHASES,x["shots"]):
  sig="inspector-"+phase;agg.must(set(row)=={"before","after","shot"} and row["shot"]==sig and row["before"]==row["after"],"actual stable before and after modal snapshot")
  shot=agg.read(root,sig+".uia.json");frame=agg.typed_shot_frame(root,pid,shot)
  agg.eq(shot["peers"],row["before"]["peers"],"actual screenshot bound exact Inspector state")
  inspector_snapshot(row["before"],phase,pid,frame,agg)
  inspector_settle_proof(agg.read(root,sig+"-settle.json"),phase,row,shot,pid,frame,x["frequency"],agg)
  agg.png(root,sig+".png",shot["sha256"],shot["width"],shot["height"])
 agg.eq(x["refresh"],x["shots"][0]["after"]["peers"][2],"actual refresh same visible prior action")
 agg.eq(x["end"],x["shots"][4]["after"]["peers"][3],"actual fresh close same visible action")
 closed=[]
 for i,(c,shotIndex) in enumerate(zip(x["closes"],(1,3,5)),1):
  agg.must(set(c)=={"peer","result"},"actual modal close receipt schema")
  agg.eq(c["peer"],x["shots"][shotIndex]["after"]["peers"][4],"actual dismiss same visible modal")
  result=agg.read(root,f"app-inspector-closed-{i}.json");agg.eq(result,c["result"],"actual close same app receipt");closed.append(result)
 armed=agg.read(root,"app-inspector-armed.json");held=agg.read(root,"app-inspector-held.json")
 retired=[agg.read(root,f"app-inspector-retired-{i}.json")for i in (1,2)]
 complete=agg.read(root,"app-inspector-complete.json")
 tr=agg.trace(root,"typed-refresh-native-trace.jsonl")
 inspector_trace(tr,armed,held,retired,closed,complete,x,agg)
 common_trace(root,"inspector-session-lease",agg)
 agg.check_ipc_signals(root,{"viewport-ready.ack":b"viewport-ready",**{f"inspector-{x}.request":f"inspector-{x}".encode()for x in ("replace","revise","finish")}})
 help_proof=agg.read(root,"inspector-intentional-filter-help.json")
 help_original=agg.read(root,"inspector-closed-fresh-row-settle.json")
 help_screens=[]
 for label in ("inspector-intentional-filter-help","inspector-intentional-filter-help-cleared"):
  help_shot=agg.read(root,label+".uia.json");help_frame=agg.typed_shot_frame(root,pid,help_shot);agg.png(root,label+".png",help_shot["sha256"],help_shot["width"],help_shot["height"]);help_screens.append(help_shot)
 close_ticks=[e["tick"] for e in tr if e["kind"]=="inspector-modal-closed" and e["value"]["ordinal"]==3]
 agg.must(len(close_ticks)==1,"actual final third owned modal close tick")
 inspector_local_help_proof(help_proof,help_original,*help_screens,close_ticks[0],pid,agg,inspector_snapshot,inspector_controls_coherent)
 return {"inspector":complete["counts"],"actualModalFrames":6,"actualIntentionalHelpFrames":2,"actualLiveConnectionFilterShortcutAndLocalHelp":True,"closedControllerOnly":True}


EXACT_SPECS["typed-camera-clipboard-privacy-en-compact"]=("camera-clipboard-privacy","en","compact","Dark")
EXACT_SPECS["typed-home-applied-exit-member-en-wide"]=("home-applied-exit-member","en","wide","Dark")
EXACT_SPECS["typed-update-installer-lease-zh-compact"]=("update-installer-lease","zh","compact","Dark")
EXACT_SPECS["typed-reviewed-profile-import-undo-en-wide"]=("reviewed-profile-import-undo","en","wide","Dark")
EXACT_SPECS["typed-reviewed-direct-ingress-en-wide"]=("reviewed-direct-ingress","en","wide","Dark")
EXACT_SPECS["typed-reviewed-profile-reopen-zh-compact"]=("reviewed-profile-reopen","zh","compact","Dark")
EXACT_SPECS["typed-node-quality-selection-zh-compact"]=("node-quality-selection","zh","compact","Dark")
EXACT_SPECS["typed-node-selection-intent-zh-compact"]=("node-selection-intent","zh","compact","Dark")
CAMERA_CASE="typed-camera-clipboard-privacy-en-compact"
CAMERA_TRACE_COUNTS={"camera-admission":3,"camera-opened":2,"scanner-created":2,"scanner-started":2,"preview-produced":2,"preview-rendered":2,
 "stale-found-queued":1,"camera-closing":2,"scanner-start-canceled":1,"scanner-dispose-entered":2,"found-dispatched":2,"scanner-disposed":2,
 "camera-completed":2,"camera-ended":2,"clipboard-attempt":2,"clipboard-feedback":2,"privacy-opened":3,"privacy-consent":3,
 "browser-creation-held":1,"privacy-revision":1,"browser-creation-returned":1,"browser-post-await":1,"privacy-closed":3}
CAMERA_FINAL_COUNTS={"cameraBegun":2,"cameraBlocked":1,"cameraOpened":2,"scannerCreated":2,"scannerStarted":2,"scannerDisposed":2,
 "foundCallbacks":2,"foundAccepted":1,"cleanupCompletions":2,"previewRendered":2,"copies":2,"privacyOpened":3,"privacyClosed":3,"consents":3,
 "browserCreated":1,"browserContinued":1,"browserNavigation":0}
CAMERA_QR="https://camera-qa.invalid/fresh"
CAMERA_HELP="Point at a subscription or Weave transfer QR code. Images are processed locally, never saved or uploaded."
PRIVACY_HELP="HTTPS exit checks contact ipify. WebRTC sends packets to Google / Cloudflare STUN servers and may reveal your direct public address. Fingerprint features are calculated locally, not uploaded. Results apply only to this built-in browser, not your regular browser."
def camera_trace(tr,rec,fixed,agg):
 es=[e for e in tr if e["kind"].startswith("camera-privacy-")]
 by={k:[e for e in es if e["kind"]=="camera-privacy-"+k] for k in CAMERA_TRACE_COUNTS}
 agg.must(len(es)==sum(CAMERA_TRACE_COUNTS.values()) and all(len(by[k])==n for k,n in CAMERA_TRACE_COUNTS.items()),"actual exact camera clipboard privacy trace roster")
 def ev(k,i=1):return by[k][i-1]
 def order(*xs):agg.must(all(agg.int_is(x["tick"]) and x["tick"]>0 for x in xs)and all(x["tick"]<=y["tick"] for x,y in zip(xs,xs[1:])),"actual closed platform lifecycle order")
 def val(e,w):
  v=e["value"];agg.must(type(v)is dict and set(v)==set(w)and all(type(v[k])is type(x)and v[k]==x for k,x in w.items()),"actual exact camera/privacy event "+e["kind"])
 def counts(c,want):
  agg.must(type(c)is dict and set(c)==set(CAMERA_FINAL_COUNTS) and all(agg.int_is(v) and 0<=v<=CAMERA_FINAL_COUNTS[k] for k,v in c.items()) and all(c[k]==x for k,x in want.items()),"actual bounded camera/privacy counts")
 for i,(ordinal,began) in enumerate(((1,True),(1,False),(2,True)),1):val(ev("camera-admission",i),dict(ordinal=ordinal,began=began))
 for i in (1,2):
  val(ev("camera-opened",i),dict(ordinal=i,admitted=True));val(ev("scanner-created",i),dict(ordinal=i,physical=False));val(ev("scanner-started",i),dict(ordinal=i,canceled=False))
  val(ev("preview-produced",i),dict(ordinal=i,width=16,height=16,bytes=1024));val(ev("preview-rendered",i),dict(ordinal=i,width=16,height=16,sourceSet=True))
  val(ev("camera-closing",i),dict(ordinal=i,canceled=True));val(ev("scanner-dispose-entered",i),dict(ordinal=i));val(ev("scanner-disposed",i),dict(ordinal=i))
  val(ev("found-dispatched",i),dict(ordinal=i,accepted=i==2))
  val(ev("camera-completed",i),dict(ordinal=i,accepted=i==2,cleanup=True,displayed=True,finished=True,url=CAMERA_QR if i==2 else ""))
  val(ev("camera-ended",i),dict(ordinal=i,drained=True))
  order(ev("camera-admission",1 if i==1 else 3),ev("camera-opened",i),ev("scanner-created",i),ev("scanner-started",i),ev("preview-produced",i),ev("preview-rendered",i),ev("camera-closing",i),ev("scanner-dispose-entered",i),ev("scanner-disposed",i),ev("camera-completed",i),ev("camera-ended",i))
  pv=rec[f"camera-preview-{i}"];w=ev("preview-rendered",i)["value"]
  agg.must(set(pv)==set(w)and all(type(pv[k])is type(x)and pv[k]==x for k,x in w.items()),"actual exact typed preview raw receipt")
  e=rec[f"camera-ended-{i}"];agg.must(set(e)=={"ordinal","drained","counts"} and agg.int_is(e["ordinal"]) and e["ordinal"]==i and agg.yes(e["drained"]),"actual camera slot drain receipt")
  counts(e["counts"],{"cameraBegun":i,"scannerDisposed":i,"foundAccepted":i-1,"cleanupCompletions":i,"previewRendered":i})
 val(ev("stale-found-queued"),dict(ordinal=1,actualCallback=True));val(ev("scanner-start-canceled"),dict(ordinal=1,caller=True))
 order(ev("scanner-started",1),ev("stale-found-queued"),ev("camera-closing",1),ev("scanner-start-canceled"),ev("scanner-dispose-entered",1),ev("camera-admission",2),ev("found-dispatched",1),ev("scanner-disposed",1),ev("camera-ended",1),ev("camera-admission",3),ev("preview-rendered",2),ev("found-dispatched",2),ev("camera-closing",2),ev("camera-ended",2))
 for name,w in (("camera-start-held",{"ordinal":1,"started":True,"foundQueued":True,"canceled":False}),("camera-fresh-started",{"ordinal":2,"started":True,"canceled":False})):
  got=rec[name];agg.must(set(got)==set(w)and all(type(got[k])is type(x)and got[k]==x for k,x in w.items()),"actual exact typed camera started receipt")
 h,b=rec["camera-dispose-held"],rec["camera-blocked"]
 agg.must(agg.int_is(h["ordinal"])and h["ordinal"]==1 and agg.yes(h["callerCanceled"])and agg.int_is(b["ordinal"])and b["ordinal"]==1 and agg.yes(b["stillDisposing"]),"actual held disposal and blocked second owner")
 counts(h["counts"],{"cameraBegun":1,"scannerCreated":1,"scannerDisposed":0,"cameraBlocked":0,"foundAccepted":0})
 counts(b["counts"],{"cameraBegun":1,"scannerCreated":1,"scannerDisposed":0,"cameraBlocked":1,"foundAccepted":0})
 for i in (1,2):
  ack=i==1;message="Copied"if ack else "Could not copy. Please try again."
  val(ev("clipboard-attempt",i),dict(ordinal=i,synthetic=True,text="fixed-chain",history=False,roam=False,ack=ack))
  val(ev("clipboard-feedback",i),dict(ordinal=i,copied=ack,message=message,fixedNode=fixed))
  order(ev("camera-ended",2),ev("clipboard-attempt",i),ev("clipboard-feedback",i))
  row=rec[f"camera-clipboard-{i}"];w=ev("clipboard-feedback",i)["value"]
  agg.must(set(row)==set(w)|{"counts"} and all(type(row[k])is type(x) and row[k]==x for k,x in w.items()),"actual private clipboard ACK feedback/raw same result")
  counts(row["counts"],{"copies":i,"cameraBegun":2,"scannerDisposed":2,"privacyOpened":0})
 order(ev("clipboard-feedback",1),ev("clipboard-attempt",2))
 arm=rec["privacy-armed"];rev=arm["revision"];agg.must(set(arm)=={"port","revision","frequency"}and all(agg.int_is(v)for v in arm.values())and arm["port"]==1 and rev>=0 and arm["frequency"]>0,"actual synthetic privacy endpoint")
 for i in (1,2,3):
  val(ev("privacy-opened",i),dict(ordinal=i,dns=False));val(ev("privacy-consent",i),dict(ordinal=i,granted=i==2,accepted=i==2))
  val(ev("privacy-closed",i),dict(ordinal=i,retired=True,inactive=True))
  c=rec[f"privacy-closed-{i}"];agg.must(set(c)=={"ordinal","retired","inactive","counts"}and agg.int_is(c["ordinal"])and c["ordinal"]==i and agg.yes(c["retired"])and agg.yes(c["inactive"]),"actual privacy modal close receipt")
  counts(c["counts"],{"privacyOpened":i,"privacyClosed":i,"consents":i,"browserCreated":int(i>=2),"browserContinued":int(i>=2),"browserNavigation":0})
  order(ev("privacy-opened",i),ev("privacy-consent",i),ev("privacy-closed",i))
 val(ev("browser-creation-held"),dict(ordinal=2,physical=False,callerCanceled=False));val(ev("privacy-revision"),dict(before=rev,after=rev+1,sameReference=True,retired=True));val(ev("browser-creation-returned"),dict(ordinal=2,callerCanceled=True));val(ev("browser-post-await"),dict(ordinal=2,live=False))
 order(ev("clipboard-feedback",2),ev("privacy-opened",1),ev("privacy-closed",1),ev("privacy-opened",2),ev("privacy-consent",2),ev("browser-creation-held"),ev("privacy-revision"),ev("browser-creation-returned"),ev("browser-post-await"),ev("privacy-closed",2),ev("privacy-opened",3),ev("privacy-closed",3))
 held=rec["privacy-browser-held"];agg.must(agg.int_is(held["ordinal"])and held["ordinal"]==2 and agg.no(held["callerCanceled"]),"actual synthetic browser initially live")
 counts(held["counts"],{"browserCreated":1,"browserContinued":0,"browserNavigation":0,"privacyOpened":2,"privacyClosed":1})
 complete=rec["camera-privacy-complete"];counts(complete["counts"],CAMERA_FINAL_COUNTS)
 agg.must(set(complete)=={"counts","closedPlatformOnly","forbidden","requests","traceFailures"}and agg.yes(complete["closedPlatformOnly"])and all(agg.int_is(complete[k])and complete[k]==0 for k in ("forbidden","requests","traceFailures")),"actual no camera hardware, clipboard or browser egress gate")

def camera_modal(row,kind,pid,frame,agg):
 want={"camera":[("CameraQaDialog","Scan QR code","ControlType.Window"),("CameraQaPreview","Synthetic camera preview","ControlType.Image"),("CameraQaHelp",CAMERA_HELP,"ControlType.Text"),(None,"Cancel","ControlType.Button")],
 "consent":[("PrivacyQaConsent","Start the browser privacy lab?","ControlType.Window"),(None,PRIVACY_HELP,"ControlType.Text"),(None,"Cancel","ControlType.Button"),(None,"Allow this test","ControlType.Button")],
 "browser":[("PrivacyQaBrowser","Browser privacy · Local lab","ControlType.Window"),("PrivacyQaHeldBody","Synthetic browser creation held","ControlType.Text"),(None,"Close and clear","ControlType.Button")]}[kind]
 agg.must(type(row)is list and len(row)==len(want),"actual exact modal peer roster")
 seen=set();d=row[0]
 for r,(i,n,t) in zip(row,want):
  agg.must(agg.int_is(r["pid"]) and r["pid"]==pid and type(r["runtimeId"])is str and r["runtimeId"] and r["runtimeId"] not in seen and (i is None or i==r["id"])and r["name"]==n and r["type"]==t and agg.no(r["offscreen"])and agg.yes(r["enabled"]),"actual distinct owned camera/privacy semantic peer")
  seen.add(r["runtimeId"]);agg.absolute_peer(r,frame)
  agg.must(r["left"]>=d["left"]and r["top"]>=d["top"]and r["left"]+r["width"]<=d["left"]+d["width"]and r["top"]+r["height"]<=d["top"]+d["height"],"actual full peer within its modal")
def camera_modal_settle(root,kind,label,pid,initial,ready,expected,agg):
 q=agg.read(root,"camera-modal-settle-"+label+".json",196608)
 spec={"camera":("CameraQaDialog","Scan QR code"),"consent":("PrivacyQaConsent","Start the browser privacy lab?"),"browser":("PrivacyQaBrowser","Browser privacy · Local lab")}
 names={"camera-first":"camera","camera-fresh":"camera","privacy-consent-denied":"consent","privacy-consent-granted":"consent","privacy-browser-held":"browser","privacy-consent-reopened":"consent"}
 ident,title=spec[kind]
 agg.must(type(q)is dict and set(q)==set("schema kind label id title ownedPid ownedHwnd frequency startTick endTick budgetMs intervalMs minimumSpanMs requiredStable samples first last complete failure".split()) and q["schema"]=="camera-modal-settle-v41" and q["kind"]==kind==names[label] and q["label"]==label and q["id"]==ident and q["title"]==title,"actual scoped camera modal settlement identity")
 f=q["frequency"];a=q["startTick"];z=q["endTick"];rows=q["samples"]
 agg.must(agg.int_is(q["ownedPid"]) and q["ownedPid"]==pid and agg.int_is(q["ownedHwnd"]) and q["ownedHwnd"]==initial["ownedHwnd"] and q["ownedHwnd"]>0 and all(agg.int_is(q[k]) and q[k]==v for k,v in (("budgetMs",6000),("intervalMs",75),("minimumSpanMs",150),("requiredStable",3))) and agg.int_is(f) and f==ready["frequency"] and f>0 and agg.int_is(a) and agg.int_is(z) and 0<a<=z and (z-a)*1000<=6000*f and agg.yes(q["complete"]) and q["failure"] is None and type(rows)is list and 3<=len(rows)<=80,"actual bounded camera modal proof owner and original deadline")
 agg.must(agg.held_json_equal(q["first"],rows[0]) and agg.held_json_equal(q["last"],rows[-1]),"actual raw first/last samples retained")
 current=None;named=False;visible=False;stable=0;run_start=None;previous=None;prev_tick=a
 for i,row in enumerate(rows):
  agg.must(type(row)is dict and set(row)==set("tick hwnd frame phase peer".split()) and agg.int_is(row["tick"]) and prev_tick<=row["tick"]<=z and agg.int_is(row["hwnd"]) and row["hwnd"]==q["ownedHwnd"] and agg.held_json_equal(row["frame"],initial["frame"]),"actual camera modal exact sample clock/owned frame")
  tick=row["tick"];prev_tick=tick;p=row["peer"]
  if p is None:
   agg.must(current is None and row["phase"]=="missing","actual modal cannot disappear after known identity");stable=0;previous=None;continue
  agg.must(type(p)is dict and set(p)==set("id name pid type enabled offscreen runtimeId left top width height".split()) and p["id"]==ident and p["type"]=="ControlType.Window" and agg.int_is(p["pid"]) and p["pid"]==pid and type(p["runtimeId"])is str and 0<len(p["runtimeId"].strip())<=256 and type(p["enabled"])is bool and type(p["offscreen"])is bool and (current is None or current==p["runtimeId"]) and (p["name"]==title or p["name"]=="" and not named),"actual exact owned camera modal identity throughout pre-read")
  current=p["runtimeId"];named=named or p["name"]==title
  finite=all(agg.finite_coord(p[k]) for k in ("left","top","width","height")) and p["width"]>0 and p["height"]>0
  empty=[p[k]for k in ("left","top","width","height")]==["Infinity","Infinity","-Infinity","-Infinity"]
  if p["offscreen"]:
   agg.must(not visible and (finite or empty) and row["phase"]=="unrealized","actual allowed only initial owned modal realization, precise sentinel");stable=0;previous=None;continue
  agg.must(named and p["name"]==title and p["enabled"]is True and finite and row["phase"]=="visible","actual visible, enabled, exact semantic modal before capture");agg.absolute_peer(p,row["frame"]);visible=True
  if stable==0 or not agg.held_json_equal(previous,p):stable=0;run_start=tick
  stable+=1;previous=p
  if stable>=3 and (tick-run_start)*1000>=150*f:agg.must(i==len(rows)-1,"actual stop at first eligible 3 stable samples")
 agg.must(stable>=3 and run_start is not None and (rows[-1]["tick"]-run_start)*1000>=150*f and agg.held_json_equal(rows[-1]["peer"],expected),"actual pre-read exact settled modal joins unchanged screenshot before peer")
 return {"samples":len(rows),"stable":stable,"spanMilliseconds":(rows[-1]["tick"]-run_start)*1000/f}
def check_camera_privacy(root,pid,initial,ready,agg):
 q=agg.read(root,"camera-privacy-checks.json")
 agg.must(set(q)=={"cameraActions","cameraShots","cancel","prefill","prefillAfter","clears","copies","privacyActions","privacyShots","decisions"}and all(type(q[k])is list and len(q[k])==n for k,n in (("cameraActions",3),("cameraShots",2),("clears",3),("copies",2),("privacyActions",3),("privacyShots",4),("decisions",3))),"actual grouped camera/privacy driver receipt")
 def screen(label,peers):
  shot=agg.read(root,label+".uia.json");frame=agg.typed_shot_frame(root,pid,shot);agg.eq(shot["peers"],peers,"actual exact screenshot peers "+label);agg.png(root,label+".png",shot["sha256"],shot["width"],shot["height"]);return shot,frame
 for p in q["cameraActions"]+q["privacyActions"]:
  name,id=("Camera scan","CameraQaShareScan")if p in q["cameraActions"]else("WebRTC / Fingerprint","PrivacyQaBrowserOpen")
  agg.must(p["name"]==name and p["id"]==id and p["type"]=="ControlType.Button"and agg.yes(p["enabled"]),"actual exact page action");agg.held_viewport_proof(p,pid,True,initial)
 for r,(kind,label) in zip(q["cameraShots"]+q["privacyShots"],[("camera","camera-first"),("camera","camera-fresh"),("consent","privacy-consent-denied"),("consent","privacy-consent-granted"),("browser","privacy-browser-held"),("consent","privacy-consent-reopened")]):
  agg.must(set(r)=={"kind","label","before","after"}and r["kind"]==kind and r["label"]==label and r["before"]==r["after"],"actual stable full modal screenshot peer state")
  _,frame=screen(label,r["before"]);camera_modal(r["before"],kind,pid,frame,agg)
  camera_modal_settle(root,kind,label,pid,initial,ready,r["before"][0],agg)
 agg.eq(q["cancel"],q["cameraShots"][0]["after"][3],"actual camera Cancel same modal peer")
 for d,ix,button in zip(q["decisions"],(0,1,3),(2,3,2)):agg.eq(d,q["privacyShots"][ix]["after"][button],"actual privacy consent same modal action")
 for field in ("prefill","prefillAfter"):
  value=q[field];agg.must(value["value"]==CAMERA_QR and value["peer"]["id"]=="CameraQaUrl" and value["peer"]["type"]=="ControlType.Edit","actual fresh scanner prefills, not imported")
  agg.held_viewport_proof(value["peer"],pid,True,initial)
 agg.eq(q["prefill"]["peer"]["runtimeId"],q["prefillAfter"]["peer"]["runtimeId"],"actual same QR field across optical capture")
 shot,_=screen("camera-qr-prefill",[q["prefill"]["peer"]]);agg.held_screenshot_proof(shot,q["prefill"]["peer"],pid,True,initial)
 fixed=ready["view"]["fixedNode"];agg.must(type(fixed)is str and fixed,"actual initial durable selected fixed identity")
 for i,c in enumerate(q["copies"],1):
  agg.must(set(c)=={"row","container","focusId","focusRoster","menu","message","result"}and c["row"]["id"]=="TypedQa-node-fixed-chain"and c["row"]["type"]=="ControlType.ListItem"and type(c["container"])is str and c["container"] and type(c["focusRoster"])is list and c["focusId"] in c["focusRoster"] and c["row"]["runtimeId"] in c["focusRoster"],"actual selected/focused own node context action")
  agg.held_viewport_proof(c["row"],pid,True,initial)
  menu,msg=c["menu"],c["message"];want="Copied"if i==1 else "Could not copy. Please try again."
  agg.must(menu["id"]=="CameraQaCopyNode"and menu["type"]=="ControlType.MenuItem"and menu["name"]=="Copy name"and agg.yes(menu["enabled"])and msg["id"]=="TypedQaMessage"and msg["name"]==want,"actual copy menu and feedback")
  screen(f"camera-copy-menu-{i}",[menu]);screen(f"camera-copy-result-{i}",[msg])
  agg.eq(c["result"],agg.read(root,f"app-camera-clipboard-{i}.json"),"actual same clipboard ACK receipt")
 for clear,want in zip(q["clears"],("Subscription link recognized. Review it, then select Import link.","Copied","Could not copy. Please try again.")):
  agg.must(set(clear)=={"before","after","action"},"actual owned toast clear schema")
  for k in ("before","after"):agg.observer_toast_snapshot(clear[k],pid,initial)
  agg.must(agg.observer_toast_clear(clear["after"]) and clear["after"]["elapsedMilliseconds"]>=clear["before"]["elapsedMilliseconds"] and clear["after"]["elapsedMilliseconds"]<=3000,"actual bounded clear, no overlap")
  if clear["action"]=="AlreadyClear":agg.must(agg.observer_toast_clear(clear["before"]),"actual already clear")
  else:
   agg.must(clear["action"]=="InvokeDismiss" and len(clear["before"]["messages"])==len(clear["before"]["dismiss"])==1 and clear["before"]["messages"][0]["name"]==want and agg.yes(clear["before"]["dismiss"][0]["enabled"])and agg.no(clear["before"]["dismiss"][0]["offscreen"]),"actual exact prior feedback dismissal")
 names=("camera-start-held","camera-preview-1","camera-dispose-held","camera-blocked","camera-ended-1","camera-fresh-started","camera-preview-2","camera-ended-2","camera-clipboard-1","camera-clipboard-2","privacy-armed","privacy-browser-held","privacy-closed-1","privacy-closed-2","privacy-closed-3","camera-privacy-complete")
 rec={n:agg.read(root,"app-"+n+".json")for n in names}
 camera_trace(agg.trace(root,"typed-refresh-native-trace.jsonl"),rec,fixed,agg)
 common_trace(root,"camera-clipboard-privacy",agg)
 agg.check_ipc_signals(root,{"viewport-ready.ack":b"viewport-ready",**{x+".request":x.encode("ascii")for x in ("camera-release-stale","camera-fresh-result","privacy-arm","privacy-retire","camera-privacy-finish")}})
 return {"cameraPrivacy":rec["camera-privacy-complete"]["counts"],"actualClosedPlatformOnly":True}

def load_roster(agg):
 raw=agg.safe_file(ROOT,"extended-raw-roster.json")
 roster=agg.parse(raw)
 agg.must(type(roster)is dict and list(roster)==list(EXACT_SPECS),"exact 41 implemented extended mode names/order")
 for name,spec in roster.items():
  agg.must(tuple(spec[k]for k in ("mode","locale","layout","theme"))==EXACT_SPECS[name] and set(spec)=={"mode","locale","layout","theme","required","childAllowed"},"exact extended case spec")
  req,child=spec["required"],spec["childAllowed"]
  for names in (req,child):
   agg.must(type(names)is list and len(names)==len(set(names)) and names==sorted(names) and all(type(n)is str and n and pathlib.PurePosixPath(n).name==n and "\\" not in n and n not in agg.FILES for n in names),"exact safe finite evidence names")
  agg.must({"parent-case-proof.json","app-process-final.json","case-exit.txt","case-body-exit.txt","typed-refresh-native-trace.jsonl","app-ready.json","ready.png","ready.uia.json","viewport-initial.json","ipc-signals.json","post-close-durable-hashes.json"}<=set(req),"common full raw gate")
  parent={"parent-case-proof.json","reopen-parent-proof.json"}
  agg.must(set(req)-parent<=set(child) and not(set(child)&parent),"parent-owned proof cannot come from child")
 return roster

def sig_roster(mode):
 if mode=="knot-lifecycle":prefix,stages="knot",knot.STAGES
 elif mode=="recheck-lifecycle":prefix,stages="recheck",recheck.STAGES
 elif mode=="diagnostics-lifecycle":prefix,stages="diagnostic",diagnostics.STAGES
 else:raise ValueError("unexpected extra IPC mode")
 expected={"viewport-ready.ack":b"viewport-ready"}
 for i,s in enumerate(stages,1):
  sig=f"{prefix}-{i}-{s}"
  expected[sig+".request"]=sig.encode("ascii")
  expected[sig+".ack"]=(sig+"-captured").encode("ascii")
  if mode=="recheck-lifecycle" or mode=="diagnostics-lifecycle" and s in ("stop","stale"):expected[sig+".resolve"]=(sig+"-resolve").encode("ascii")
 return expected
# Modern group 3: exact actual read/return/retirement and real physical UI
# captures. Synthetic closed controller is not an actual network datapath.
DASHBOARD_EVENTS={"history":1,"endpoint":3,"home":4,"ui-result":6,"read-enter":5,"http-get":7,"read-returned":3,"http-held-cancelled":2,"read-cancelled":2,"read-drained":5,"http-disposed":5,"revision":1,"replacement":1}
DASHBOARD_STAGES=("fixed","fixed-draft-auto","automatic","automatic-draft-fixed")
DASHBOARD_RESULTS=("Connect using a default automatic group to read its current member.",
 "Default automatic group member at read time: QA Good / fixed-chain · HTTP",
 "The connection changed. Read the automatic exit again.",
 "The connection changed. Read the automatic exit again.",
 "Cannot verify the default automatic group member. An older service or core may not support this read. No speed test or node switch was performed.",
 "Default automatic group member at read time: QA Good / fixed-main · HTTP")
DASHBOARD_SCOPE="This is a local selection snapshot, not proof of every traffic route or node reachability. Automatic selection may change afterward."
DASHBOARD_EXIT_SCOPE="This is the applied default exit for this session. Routing rules may use other paths; editing the selectors does not immediately change the connection."
DASHBOARD_SIGNALS=("dashboard-draft-auto","dashboard-apply-auto","dashboard-draft-fixed","dashboard-revise","dashboard-replace","dashboard-finish")

def dashboard_counts(c,w,agg):
 agg.must(type(c)is dict and set(c)=={"generation","reads","gets","active","cancelled","returned"} and all(agg.int_is(v) for v in c.values()) and tuple(c[k] for k in ("generation","reads","gets","active","cancelled","returned"))==w,"actual exact dashboard count")
def dashboard_trace(tr,checks,homes,results,held,complete,good_id,fast_id,slow_id,group_ids,freq,agg):
 events=[e for e in tr if e["kind"].startswith("dashboard-auto-")]
 by={k:[e for e in events if e["kind"]=="dashboard-auto-"+k] for k in DASHBOARD_EVENTS}
 agg.must(len(events)==sum(DASHBOARD_EVENTS.values()) and all(len(by[k])==v for k,v in DASHBOARD_EVENTS.items()),"exact finite dashboard trace")
 def emit(k,i=1):return by[k][i-1]
 def val(k,i,v):
  got=emit(k,i)["value"];agg.must(set(got)==set(v) and all(type(got[x])is type(y)and got[x]==y for x,y in v.items()),"exact typed event dashboard "+k)
 def order(*entries):
  agg.must(all(a["tick"]<=b["tick"] and events.index(a)<events.index(b) for a,b in zip(entries,entries[1:])),"actual dashboard causal order")
 groups=sorted("sub-"+x+"-auto" for x in group_ids)
 val("history",1,{"fastId":fast_id,"slowId":slow_id,"fastDelay":33,"slowDelay":77,"synthetic":True})
 rev=homes[0]["revision"];agg.must(agg.int_is(rev)and rev>=0 and agg.int_is(freq)and freq>0,"actual dashboard initial revision/frequency")
 for i in range(1,4):val("endpoint",i,{"generation":i,"port":1,"kind":"Fixed"if i==1 else"Automatic","profileId":good_id,"nodeId":slow_id if i==1 else None,"groups":groups})
 for i,h in enumerate(homes,1):
  val("home",i,h);dashboard_counts(h["counts"],(1 if i<=2 else 2,0,0,0,0,0),agg)
 for i,r in enumerate(results,1):
  val("ui-result",i,r)
  dashboard_counts(r["counts"],[(1,0,0,0,0,0),(2,1,2,0,0,1),(2,2,3,0,1,1),(3,3,4,0,2,1),(3,4,5,0,2,2),(3,5,7,0,2,3)][i-1],agg)
  agg.must(r["revision"]==rev+int(i>=3),"actual result bound revision")
 order(emit("history"),emit("endpoint",1),emit("home",1),emit("home",2),emit("ui-result",1),emit("endpoint",2),emit("home",3),emit("home",4),emit("read-enter",1))
 rix=0;cix=0;gix=0
 for op in range(1,6):
  gen=2 if op<=3 else 3;oldrev=rev+int(op>=3)
  ent=emit("read-enter",op);val("read-enter",op,{"op":op,"generation":gen,"revision":oldrev,"callerCancelled":False})
  gets=[]
  for j in range(1,3 if op in(1,5)else 2):
   gix+=1;val("http-get",gix,{"op":op,"generation":gen,"revision":oldrev,"requestId":j,"path":"/proxies/"+("DEFAULT"if j==1 else"sub-"+good_id+"-auto"),"method":"GET","closedTransport":True});gets.append(emit("http-get",gix))
  drain=emit("read-drained",op);val("read-drained",op,{"op":op,"generation":gen,"active":0})
  val("http-disposed",op,{"op":op,"generation":gen,"revision":oldrev,"actual":True});disposed=emit("http-disposed",op)
  if op in (2,3):
   cix+=1;cancel=emit("http-held-cancelled",cix);v=cancel["value"];h=held[cix-1]
   agg.must(set(v)=={"op","generation","revision","begin","end","frequency","callerCancelled"}and all(agg.int_is(v[k])for k in("op","generation","revision","begin","end","frequency"))and agg.yes(v["callerCancelled"])and v["op"]==op and v["generation"]==gen and v["revision"]==oldrev and v["frequency"]==freq and
    h["actual"]=={"op":op,"generation":gen,"revision":oldrev,"begin":v["begin"],"frequency":freq,"callerCancelled":False} and agg.int_is(h["triggerTick"])and
    gets[0]["tick"]<=v["begin"]<=h["triggerTick"]<=v["end"]<=cancel["tick"] and (h["triggerTick"]-v["begin"])*1000<2000*freq and (v["end"]-v["begin"])<3*freq and
    h["signal"]==("dashboard-revise"if op==2 else"dashboard-replace"),"actual deliberate held cancellation before controller deadline")
   val("read-cancelled",cix,{"op":op,"generation":gen,"revision":oldrev,"callerCancelled":True})
   order(ent,*gets,cancel,emit("read-cancelled",cix),drain,disposed,emit("ui-result",op+1))
   if op==2:
    val("revision",1,{"before":rev,"after":rev+1,"sameReference":True})
    order(gets[0],emit("revision"),emit("ui-result",3))
   else:
    val("replacement",1,{"samePort":True,"changedReference":True,"revision":rev+1})
    order(gets[0],emit("endpoint",3),emit("replacement"),emit("ui-result",4))
  else:
   rix+=1;val("read-returned",rix,{"op":op,"generation":gen,"revision":oldrev,"id":slow_id if op==1 else fast_id if op==5 else None})
   order(ent,*gets,emit("read-returned",rix),drain,disposed,emit("ui-result",op+1))
  if op<5:order(emit("ui-result",op+1),emit("read-enter",op+1))
 dashboard_counts(complete["counts"],(3,5,7,0,2,3),agg)
 agg.must(set(complete)=={"counts","closedTransportOnly","forbidden","requests","traceFailures"} and agg.yes(complete["closedTransportOnly"])and all(agg.int_is(complete[k])and complete[k]==0 for k in("forbidden","requests","traceFailures")),"complete owned closed controller proof")

def check_dashboard_auto(root,pid,initial,ready,agg):
 q=agg.read(root,"dashboard-auto-checks.json")
 agg.must(set(q)=={"homes","choices","actions","results","held"} and all(type(q[k])is list and len(q[k])==n for k,n in (("homes",4),("choices",2),("actions",6),("results",6),("held",2))),"exact dashboard driver receipt roster")
 profiles=agg.records(ready,"durable");good=profiles["QA Good"];gid=good["Id"];ids={n["Name"]:n["Id"] for n in good["nodes"]};fast=ids["fixed-main"];slow=ids["fixed-chain"];rev=None
 def proof(peer,aid,typ,text,page):
  agg.must(peer["id"]==aid and peer["type"]==typ and (text is None or peer["name"].replace("\r\n","\n")==text.replace("\r\n","\n"))and peer["page"]==page and agg.yes(peer["enabled"]),"actual owned visible dashboard control "+aid)
  agg.held_viewport_proof(peer,pid,True,initial)
 def screen(peer,label,aid,text,page):
  proof(peer,aid,"ControlType.Text",text,page)
  shot=agg.read(root,label+".uia.json");agg.typed_shot_frame(root,pid,shot);agg.eq(shot["peers"],[peer],"actual exact dashboard screenshot anchor")
  agg.png(root,label+".png",shot["sha256"],shot["width"],shot["height"]);agg.held_screenshot_proof(shot,peer,pid,True,initial)
 homes=[]
 for ix,(stage,record) in enumerate(zip(DASHBOARD_STAGES,q["homes"])):
  a=agg.read(root,"app-dashboard-"+stage+".json");agg.eq(a,record["actual"],"actual dashboard Home receipt")
  agg.must(set(record)=={"stage","actual","title","eyebrow","latency","visibleLatencyCount"}and record["stage"]==stage and set(a)=={"stage","source","kind","profileId","nodeId","draft","draftAuto","title","eyebrow","latency","latencyVisibility","latencyHelp","exitHelp","revision","counts","fastId","slowId"}and a["stage"]==stage and a["source"]=="Applied"and a["kind"]==("Fixed"if ix<2 else"Automatic") and
   a["profileId"]==gid and a["nodeId"]==(slow if ix<2 else None)and a["draft"]==(fast if ix in(0,3)else None)and (agg.yes(a["draftAuto"])if ix in(1,2)else agg.no(a["draftAuto"]))and a["fastId"]==fast and a["slowId"]==slow and agg.int_is(a["revision"]),"actual applied identity vs independent draft choice")
  if rev is None:rev=a["revision"]
  agg.must(a["revision"]==rev and type(a["title"])is str and a["title"] and a["eyebrow"]==("Applied default exit · fixed-chain"if ix<2 else"Applied default exit · AUTO · QA Good")and
   a["exitHelp"]==("QA Good / fixed-chain · System proxy"if ix<2 else"Auto · QA Good · System proxy")+"\n"+DASHBOARD_EXIT_SCOPE,"actual exact applied exit scope/identity")
  screen(record["title"],"dashboard-"+stage+"-title","DashboardQaTitle",a["title"],"Nav0")
  screen(record["eyebrow"],"dashboard-"+stage+"-eyebrow","DashboardQaEyebrow",a["eyebrow"],"Nav0")
  if ix<2:
   agg.must(a["latency"]=="77 ms"and a["latencyVisibility"]=="Visible"and a["latencyHelp"]=="Last recorded node test, not live connection latency."and record["visibleLatencyCount"]is None,"actual fixed historical latency not live")
   screen(record["latency"],"dashboard-"+stage+"-latency","DashboardQaLatency","77 ms","Nav0")
  else:agg.must(a["title"]=="Auto"and a["latency"]==""and a["latencyVisibility"]=="Collapsed"and a["latencyHelp"]is None and record["latency"]is None and agg.int_is(record["visibleLatencyCount"])and record["visibleLatencyCount"]==0,"actual automatic does not present lowest historical test as live latency")
  homes.append(a)
 for row,aid in zip(q["choices"],("DashboardQaAutoChoice","DashboardQaFixedMain")):
  agg.must(set(row)=={"peer","owner","post","postOwner","selected"}and agg.yes(row["selected"])and row["owner"]["id"]=="TypedQaQuickNodes"and agg.held_identity(row["owner"],row["owner"],pid)and row["owner"]["runtimeId"]!=row["peer"]["runtimeId"]and agg.held_identity(row["owner"],row["postOwner"],pid)and agg.held_identity(row["peer"],row["post"],pid),"actual real quick choice selection owner")
  proof(row["peer"],aid,row["peer"]["type"],None,"Nav0");agg.must(row["peer"]["type"]in("ControlType.ListItem","ControlType.DataItem"),"actual GridView item peer")
 results=[]
 for op,(r,action,expected) in enumerate(zip(q["results"],q["actions"],DASHBOARD_RESULTS)):
  a=agg.read(root,f"app-dashboard-result-{op}.json");agg.eq(a,r["actual"],"actual automatic UI result receipt")
  agg.must(set(r)=={"actual","peer","help","visibleHelpCount"}and set(a)=={"op","result","help","tooltip","readEnabled","resultVisible","helpVisible","busy","member","profile","protocol","revision","counts"}and agg.int_is(a["op"])and a["op"]==op and
   a["result"]==a["tooltip"]==expected and agg.yes(a["readEnabled"])and agg.no(a["busy"])and a["resultVisible"]=="Visible"and agg.int_is(a["revision"]),"actual complete automatic panel")
  proof(action,"ReadAutomaticMember","ControlType.Button","View automatic exit","Nav4")
  screen(r["peer"],f"dashboard-read-{op}","AutomaticMemberResult",expected,"Nav4")
  if op in(1,5):
   agg.must(a["helpVisible"]=="Visible"and type(a["help"])is str and a["help"].startswith("Read at · ")and a["help"].endswith("\n"+DASHBOARD_SCOPE) and a["help"].split("\n")[0][len("Read at · "):].strip() and a["member"]==("fixed-chain"if op==1 else"fixed-main")and a["profile"]=="QA Good"and a["protocol"]=="HTTP"and r["visibleHelpCount"]is None,"actual selected member, read-time and scope")
   screen(r["help"],f"dashboard-help-{op}","AutomaticMemberHelp",a["help"],"Nav4")
  else:agg.must(a["help"]==""and a["helpVisible"]=="Collapsed"and all(a[k]is None for k in ("member","profile","protocol"))and r["help"]is None and agg.int_is(r["visibleHelpCount"])and r["visibleHelpCount"]==0,"actual stale/unknown clears previous member/time")
  results.append(a)
 held=q["held"]
 for op,h in zip((2,3),held):
  agg.must(set(h)=={"actual","triggerTick","signal"},"exact held causal driver shape")
  agg.eq(h["actual"],agg.read(root,f"app-dashboard-held-{op}.json"),"actual held raw before retirement")
 complete=agg.read(root,"app-dashboard-complete.json")
 dashboard_trace(agg.trace(root,"typed-refresh-native-trace.jsonl"),q,homes,results,held,complete,gid,fast,slow,[p["Id"]for p in profiles.values()],ready["frequency"],agg)
 common_trace(root,"home-applied-exit-member",agg)
 agg.check_ipc_signals(root,{"viewport-ready.ack":b"viewport-ready",**{s+".request":s.encode("ascii")for s in DASHBOARD_SIGNALS}})
 return {"dashboardAuto":complete["counts"],"closedTransportOnly":True,"actualOpticalReviewRequired":True}

# Modern group 4. Only the actual signed synthetic feed parser, closed
# HTTP/staging/process handoff and UI receipts are accepted; never an actual
# production installation/signature/upgrade/rollback claim.
UPDATE_SHA="b5a438a9c33f18b64a0bd647c7ea37843e0e38ab3a8fb01dc273f96d56aa80af"
UPDATE_VERSION="65000.0.1"
UPDATE_BYTES=46
UPDATE_FEED="https://raw.githubusercontent.com/sundaysebasidian-byte/weave-client/main/windows/releases/stable.txt"
UPDATE_PACKAGE="https://github.com/sundaysebasidian-byte/weave-client/releases/download/windows-v65000.0.1/Weave-Windows-65000.0.1-x64-Setup.exe"
UPDATE_FIELDS=("op","feeds","packages","feedCanceled","packageCanceled","verified","launchAttempts","acquired","waits","exitReads","disposed","blocked")
UPDATE_COUNTS=((0,0,0,0,0,0,0,0,0,0,0,0),(1,1,0,1,0,0,0,0,0,0,0,0),(2,2,0,1,0,0,0,0,0,0,0,0),(3,3,1,1,1,0,0,0,0,0,0,0),
 (4,4,2,1,1,1,1,1,1,1,1,0),(5,5,3,1,1,2,2,2,2,2,2,0),(6,6,4,1,1,3,3,2,2,2,2,0),(7,7,5,1,1,4,4,3,3,2,3,0))
UPDATE_MESSAGES=("","","","已取消下载","安装程序已退出。请从开始菜单重新打开 Weave，确认当前版本。","安装未报告成功，可能已取消或失败。请按安装程序提示处理后重试。","已取消安装","安装程序可能仍在运行，尚未确认结束。请先处理已打开的安装程序，结束后重新打开 Weave。")
UPDATE_EVENTS={"fixture":1,"toggle":3,"admission":2,"start":7,"http":12,"http-cancelled":2,"parsed":6,"decision":6,"download-user-cancel":1,"verified":4,"launch-attempt":4,
 "launch-cancelled":1,"handle-acquired":3,"wait-enter":3,"wait-release":3,"wait-return":2,"exit-read":2,"handle-disposed":3,"end":7,"closed":1}
UPDATE_SIGNALS=("update-autoskip","update-autostart","update-release-4","update-release-5","update-release-7","update-finish")
def update_counts(c,w,agg):
 agg.must(type(c)is dict and set(c)==set(UPDATE_FIELDS)and all(agg.int_is(c[k])for k in UPDATE_FIELDS)and tuple(c[k]for k in UPDATE_FIELDS)==tuple(w),"actual exact updater count roster")
def update_value(got,w,agg):
 def same(a,b):
  if type(a)is not type(b):return False
  if type(b)is dict:return set(a)==set(b)and all(same(a[k],v)for k,v in b.items())
  if type(b)is list:return len(a)==len(b)and all(same(x,y)for x,y in zip(a,b))
  return a==b
 agg.must(type(got)is dict and type(w)is dict and same(got,w),"actual exact typed updater evidence")
def update_retained(raw,agg):
 update_value(raw,dict(actualJobDrain=True,actualNormalExit=True,synthetic=True,stageCount=1,fileCount=1,basename="Weave-Setup.exe",bytes=UPDATE_BYTES,sha256=UPDATE_SHA,actualInstallerRan=False),agg)
def update_displayed_notice(r,op,expected,last_sequence,agg):
 n=r["rendered"]
 if not expected:
  agg.must(n is None,"actual empty updater has no rendered notice")
  return last_sequence
 kind="Warning" if op in(5,7) else "Info";brush="#FFE8C77A" if kind=="Warning" else "#FFE6B2A8";ms=9000 if kind=="Warning" else 5000
 agg.must(type(n)is dict and set(n)=={"op","sequence","beginSequence","text","kind","brush","visible","hitTest","scheduled","repeating","intervalMs"} and
  agg.int_is(n["op"]) and n["op"]==op and agg.int_is(n["sequence"]) and agg.int_is(n["beginSequence"]) and n["sequence"]>n["beginSequence"]>=last_sequence>=0 and
  n["text"]==expected and n["kind"]==r["messageKind"]==kind and n["brush"]==brush and
  agg.yes(n["visible"]) and agg.yes(n["hitTest"]) and agg.yes(n["scheduled"]) and agg.no(n["repeating"]) and agg.int_is(n["intervalMs"])and n["intervalMs"]==ms,"actual current rendered updater text, severity, physical brush and timer")
 return n["sequence"]
def update_trace(tr,rec,agg):
 events=[e for e in tr if e["kind"].startswith("update-qa-")]
 by={k:[e for e in events if e["kind"]=="update-qa-"+k]for k in UPDATE_EVENTS}
 agg.must(len(events)==sum(UPDATE_EVENTS.values())and all(len(by[k])==v for k,v in UPDATE_EVENTS.items()),"actual finite exact updater event roster")
 def pick(k,i=1):return by[k][i-1]
 def val(k,i,w):update_value(pick(k,i)["value"],w,agg)
 def order(*es):agg.must(all(a["tick"]<=b["tick"]and events.index(a)<events.index(b)for a,b in zip(es,es[1:])),"actual ordered updater path")
 val("fixture",1,dict(version=UPDATE_VERSION,bytes=UPDATE_BYTES,sha256=UPDATE_SHA,syntheticKey=True,nonExecutable=True,closedHttp=True))
 for i,w in enumerate((dict(op=0,enabled=False,feedActive=False,tokenCancelled=False,stored="0"),dict(op=0,enabled=True,feedActive=False,tokenCancelled=False,stored="1"),dict(op=1,enabled=False,feedActive=True,tokenCancelled=True,stored="0")),1):val("toggle",i,w)
 skip=rec["update-auto-skipped"];blocked=rec["update-blocked"]
 for i,a,w in ((1,skip,dict(op=0,reason="automatic-disabled",manual=False,preferenceEnabled=False,inFlight=False,unconfirmed=False,message="",counts=dict(zip(UPDATE_FIELDS,UPDATE_COUNTS[0])))),(2,blocked,dict(op=7,reason="unconfirmed",manual=True,preferenceEnabled=False,inFlight=False,unconfirmed=True,message=UPDATE_MESSAGES[7],counts=dict(zip(UPDATE_FIELDS,UPDATE_COUNTS[7][:-1]+(1,)))))):
  if i==2:
   w["messageKind"]="Warning";w["rendered"]=a["rendered"]
  update_value(a,w,agg);update_counts(a["counts"],tuple(w["counts"].values()),agg);val("admission",i,a)
 order(pick("fixture"),pick("toggle",1),pick("admission",1),pick("toggle",2),pick("start",1))
 held1=rec["update-http-held-1"];held3=rec["update-http-held-3"]
 update_value(held1,dict(op=1,kind="feed",callerCancelled=False),agg);update_value(held3,dict(op=3,kind="package",callerCancelled=False),agg)
 hix=0;wix=0;exitix=0;last_notice=0
 for op in range(1,8):
  start=pick("start",op);val("start",op,dict(op=op,manual=op!=1,preferenceEnabled=op==1))
  hix+=1;feed=pick("http",hix);val("http",hix,dict(op=op,kind="feed",closed=True,method="GET",uri=UPDATE_FEED))
  end=pick("end",op);r=rec["update-result-"+str(op)]
  w=dict(op=op,acquired=op in(4,5,7),exitObserved=op in(4,5),requiresReopen=op==7,mayRemove=op!=7,unconfirmed=op==7,enabled=True,inFlight=False,stage=op==7,stageSha=UPDATE_SHA if op==7 else None,stageBytes=UPDATE_BYTES if op==7 else 0,stagedCount=int(op==7),message=UPDATE_MESSAGES[op],messageKind="Warning"if op in(5,7)else"Info",counts=dict(zip(UPDATE_FIELDS,UPDATE_COUNTS[op])))
  # The existing first-start empty toast kind is not itself a user result.
  if op<=2:
   agg.must(r["messageKind"]in("Info","Warning","Error","Success"),"actual empty prior toast category");w["messageKind"]=r["messageKind"]
  last_notice=update_displayed_notice(r,op,UPDATE_MESSAGES[op],last_notice,agg);w["rendered"]=r["rendered"]
  update_value(r,w,agg);update_counts(r["counts"],UPDATE_COUNTS[op],agg);val("end",op,r)
  if op==1:
   val("http-cancelled",1,dict(op=1,kind="feed",callerCancelled=True))
   order(start,feed,pick("toggle",3),end);order(feed,pick("http-cancelled",1),end)
  else:
   parse=pick("parsed",op-1);val("parsed",op-1,dict(op=op,version=UPDATE_VERSION,size=UPDATE_BYTES,syntheticKey=True))
   dec=pick("decision",op-1);val("decision",op-1,dict(op=op,result="None"if op==2 else"Primary"))
   order(start,feed,parse,dec,end)
   if op>=3:
    hix+=1;pkg=pick("http",hix);val("http",hix,dict(op=op,kind="package",closed=True,method="GET",uri=UPDATE_PACKAGE));order(dec,pkg,end)
    if op==3:
     val("http-cancelled",2,dict(op=3,kind="package",callerCancelled=True))
     val("download-user-cancel",1,dict(op=3,callerCancelled=True,finish=False))
     order(pkg,pick("download-user-cancel"),end);order(pkg,pick("http-cancelled",2),end)
    else:
     k=op-3
     val("verified",k,dict(op=op,bytes=UPDATE_BYTES,sha256=UPDATE_SHA,readOnly=True));verified=pick("verified",k)
     val("launch-attempt",k,dict(op=op,held=True,readOnly=True,args="/WEAVEUPDATE",bytes=UPDATE_BYTES,sha256=UPDATE_SHA,actualProcess=False));launch=pick("launch-attempt",k)
     order(pkg,verified,launch,end)
     if op==6:
      val("launch-cancelled",1,dict(op=6,error=1223,acquired=False));order(launch,pick("launch-cancelled"),end)
     else:
      wix+=1;acq=pick("handle-acquired",wix);val("handle-acquired",wix,dict(op=op,synthetic=True))
      enter=pick("wait-enter",wix);val("wait-enter",wix,dict(op=op,synthetic=True))
      release=pick("wait-release",wix);val("wait-release",wix,dict(op=op,loss=op==7))
      dispose=pick("handle-disposed",wix);val("handle-disposed",wix,dict(op=op,completed=op!=7,terminated=False))
      held=rec["update-wait-held-"+str(op)]
      want=list(UPDATE_COUNTS[op]);want[9]-=int(op!=7);want[10]-=1
      update_value(held,dict(op=op,counts=dict(zip(UPDATE_FIELDS,want)),synthetic=True),agg);update_counts(held["counts"],want,agg)
      if op<7:
       exitix+=1;val("wait-return",exitix,dict(op=op,exactHandle=True))
       val("exit-read",exitix,dict(op=op,code=0 if op==4 else 5))
       order(launch,acq,enter,release,pick("wait-return",exitix),pick("exit-read",exitix),dispose,end)
      else:order(launch,acq,enter,release,dispose,end)
  if op<7:order(end,pick("start",op+1))
 # The repeated identical text is authorized only by a fresh post-clear
 # applied callback for this distinct blocked admission, not op7's sample.
 agg.must(blocked["rendered"]["beginSequence"]>last_notice,"actual prior updater warning cleared before blocked reentry")
 update_displayed_notice(blocked,7,UPDATE_MESSAGES[7],last_notice,agg)
 order(pick("end",7),pick("admission",2),pick("closed"))
 val("closed",1,dict(httpDisposed=True,actualLaunch=False,actualInstall=False,actualProductionKey=False))
 complete=rec["update-complete"];update_value(complete,dict(counts=dict(zip(UPDATE_FIELDS,UPDATE_COUNTS[7][:-1]+(1,))),closedOnly=True,forbidden=0,requests=0,traceFailures=0,packageSha=UPDATE_SHA),agg)
 update_counts(complete["counts"],UPDATE_COUNTS[7][:-1]+(1,),agg)

def update_blocked_settle(q,blocked,toast,pid,initial,agg):
 agg.must(type(q)is dict and set(q)=={"sequence","complete","rows"} and agg.int_is(q["sequence"]) and q["sequence"]>0 and q["sequence"]==blocked["rendered"]["sequence"] and agg.yes(q["complete"]) and type(q["rows"])is list and 1<=len(q["rows"])<=32,"actual fresh bounded blocked-toast settle")
 rows=q["rows"];seen=None;previous_time=-1;key=None;n=0;start=0
 for i,row in enumerate(rows):
  agg.observer_toast_snapshot(row,pid,initial);at=row["elapsedMilliseconds"]
  agg.must(previous_time<=at<=2200,"actual bounded sequential blocked-toast samples");previous_time=at
  p=row["messages"][0] if row["messages"] else None
  if p is not None:
   agg.must((seen is None or seen==p["runtimeId"])and p["name"]in("",UPDATE_MESSAGES[7]),"actual blocked toast same identity and exact text or initially empty")
   seen=p["runtimeId"]
  else:agg.must(seen is None,"actual blocked toast identity lost")
  ready=p is not None and p["name"]==UPDATE_MESSAGES[7] and agg.no(p["offscreen"]) and agg.yes(p["enabled"])
  if ready:
   agg.absolute_peer(p,row["frame"])
   if key is None or not agg.held_json_equal(key,p):key=p;n=1;start=at
   else:n+=1
   stable=n>=3 and at-start>=150
   agg.must(stable==(i==len(rows)-1),"actual first three coherent blocked-toast samples spanning 150ms")
  else:agg.must(n==0 and i<len(rows)-1,"actual blocked toast realization not reversed or missing")
 agg.must(agg.held_json_equal(rows[-1],toast["before"]),"actual settled blocked-toast pre-shot binding")

def check_update_installer(root,pid,initial,ready,agg):
 q=agg.read(root,"update-installer-checks.json")
 agg.must(set(q)=={"toggles","skip","heldAuto","autoBusy","actions","modals","held","busy","results","toasts","clears","blocked"}and all(type(q[k])is list and len(q[k])==v for k,v in (("toggles",3),("actions",7),("modals",7),("held",4),("busy",3),("results",7),("toasts",6),("clears",6))),"actual exact updater UI action/receipt roster")
 rec={n:agg.read(root,"app-"+n+".json")for n in ["update-armed","update-auto-skipped","update-blocked","update-complete","update-http-held-1","update-http-held-3"]+[f"update-result-{i}"for i in range(1,8)]+[f"update-wait-held-{i}"for i in(4,5,7)]}
 update_value(rec["update-armed"],dict(enabled=True,actualInstall=False),agg)
 for k,n in (("skip","update-auto-skipped"),("heldAuto","update-http-held-1"),("blocked","update-blocked")):update_value(q[k],rec[n],agg)
 for i,a in enumerate(q["results"],1):update_value(a,rec["update-result-"+str(i)],agg)
 for a,n in zip(q["held"],("update-http-held-3","update-wait-held-4","update-wait-held-5","update-wait-held-7")):update_value(a,rec[n],agg)
 def page(peer,aid,name,enabled):
  agg.must(peer["id"]==aid and peer["name"]==name and agg.flag(peer["enabled"])and peer["enabled"] is enabled and peer["page"]=="Nav3","actual exact owned settings updater control")
  agg.held_viewport_proof(peer,pid,True,initial)
 def screen(label,peers):
  shot=agg.read(root,label+".uia.json");frame=agg.typed_shot_frame(root,pid,shot);agg.eq(shot["peers"],peers,"actual exact update screenshot peers");agg.png(root,label+".png",shot["sha256"],shot["width"],shot["height"]);return shot,frame
 for i,a in enumerate(q["toggles"]):
  agg.must(set(a)=={"peer","post","before","after"}and a["before"]==("Off"if i==1 else"On")and a["after"]==("On"if i==1 else"Off")and agg.held_identity(a["peer"],a["post"],pid),"actual real automatic TogglePattern state change")
  page(a["peer"],"UpdateQaAutomatic","自动检查更新",True);agg.must(a["peer"]["type"]in("ControlType.Button","ControlType.CheckBox"),"actual switch accessibility type")
 for a in q["actions"]:page(a,"UpdateQaManual","检查更新",True);agg.must(a["type"]=="ControlType.Button","actual manual button")
 for label,b in zip(("update-auto-held","update-wait-4","update-wait-5","update-wait-7"),[q["autoBusy"]]+q["busy"]):
  agg.must(set(b)=={"peer","before","after"},"actual pending updater screenshot shape")
  page(b["peer"],"UpdateQaManual","检查更新",False)
  for k in("before","after"):agg.observer_toast_snapshot(b[k],pid,initial);agg.must(agg.observer_toast_clear(b[k]),"no premature update success while pending")
  shot,_=screen(label,[b["peer"]]);agg.held_screenshot_proof(shot,b["peer"],pid,True,initial)
 for a,(op,kind) in zip(q["modals"],((2,"confirm"),(3,"confirm"),(3,"download"),(4,"confirm"),(5,"confirm"),(6,"confirm"),(7,"confirm"))):
  label=f"update-{kind}-{op}";p=a["before"]
  agg.must(set(a)=={"op","kind","label","before","after","action"}and agg.int_is(a["op"])and a["op"]==op and a["kind"]==kind and a["label"]==label and agg.held_json_equal(p,a["after"])and type(p)is list and len(p)==3,"actual stable owned update modal roster")
  shot,frame=screen(label,p)
  wants=(("UpdateQaConfirm","发现新版本 "+UPDATE_VERSION,"ControlType.Window"),(None,"稍后","ControlType.Button"),(None,"下载并安装","ControlType.Button"))if kind=="confirm"else(("UpdateQaDownload","正在下载安装包","ControlType.Window"),(None,"取消下载","ControlType.Button"),("UpdateQaProgress",None,"ControlType.ProgressBar"))
  seen=set()
  for peer,(aid,text,typ)in zip(p,wants):
   agg.must(agg.int_is(peer["pid"])and peer["pid"]==pid and type(peer["runtimeId"])is str and peer["runtimeId"] and peer["runtimeId"]not in seen and (aid is None or peer["id"]==aid)and (text is None or peer["name"]==text)and peer["type"]==typ and agg.yes(peer["enabled"])and agg.no(peer["offscreen"]),"actual distinct visible update modal peer")
   seen.add(peer["runtimeId"]);agg.absolute_peer(peer,frame);agg.must(peer["left"]>=p[0]["left"]and peer["top"]>=p[0]["top"]and peer["left"]+peer["width"]<=p[0]["left"]+p[0]["width"]and peer["top"]+peer["height"]<=p[0]["top"]+p[0]["height"],"actual full peer within updater modal")
  agg.eq(a["action"],p[1 if op==2 or kind=="download"else 2],"actual same visible chosen update button")
 for t,c,label,msg in zip(q["toasts"],q["clears"],[f"update-feedback-{i}"for i in range(3,8)]+["update-blocked-feedback"],list(UPDATE_MESSAGES[3:])+[UPDATE_MESSAGES[7]]):
  agg.must(set(t)=={"label","before","after"}and t["label"]==label,"actual updater toast capture")
  for k in("before","after"):agg.observer_toast_snapshot(t[k],pid,initial)
  b,a=t["before"],t["after"];agg.must(len(b["messages"])==1 and b["messages"]==a["messages"]and b["messages"][0]["name"]==msg and agg.no(b["messages"][0]["offscreen"])and b["elapsedMilliseconds"]<=a["elapsedMilliseconds"],"actual truthful stable visible updater feedback")
  if label=="update-blocked-feedback":update_blocked_settle(agg.read(root,"update-blocked-settle.json"),rec["update-blocked"],t,pid,initial,agg)
  _,frame=screen(label,b["messages"]);agg.absolute_peer(b["messages"][0],frame)
  agg.must(set(c)=={"before","after","action","expected"}and c["expected"]==msg,"actual updater feedback dismissal")
  for k in("before","after"):agg.observer_toast_snapshot(c[k],pid,initial)
  end=c["after"];begin=c["before"];agg.must(agg.observer_toast_clear(end)and 0<=begin["elapsedMilliseconds"]<=end["elapsedMilliseconds"]<=2300,"actual bounded feedback clear")
  if c["action"]=="AlreadyClear":agg.must(agg.observer_toast_clear(begin),"actual previous feedback expired")
  else:
   agg.must(c["action"]in("InvokeDismiss","WaitClear")and len(begin["messages"])==1 and begin["messages"][0]["name"]==msg,"actual same prior feedback cleared")
   if c["action"]=="InvokeDismiss":agg.must(len(begin["dismiss"])==1 and begin["dismiss"][0]["name"]=="关闭提示" and agg.yes(begin["dismiss"][0]["enabled"])and agg.no(begin["dismiss"][0]["offscreen"]),"actual owned dismiss action")
 update_retained(agg.read(root,"post-close-retained-update.json"),agg)
 update_trace(agg.trace(root,"typed-refresh-native-trace.jsonl"),rec,agg)
 common_trace(root,"update-installer-lease",agg)
 agg.check_ipc_signals(root,{"viewport-ready.ack":b"viewport-ready",**{x+".request":x.encode("ascii")for x in UPDATE_SIGNALS}})
 return {"updateInstaller":rec["update-complete"]["counts"],"actualInstallerRan":False,"actualSyntheticRetainedStage":True,"actualOpticalReviewRequired":True}

def common_trace(root,mode,agg):
 tr=agg.trace(root,"typed-refresh-native-trace.jsonl")
 lifecycle={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler"}
 extra={"recheck-checker-entered","recheck-checker-ended"}if mode=="recheck-lifecycle"else {"actual-diagnostic-request","actual-diagnostic-request-end"}if mode=="diagnostics-lifecycle"else set()
 if mode=="inspector-session-lease":extra={"inspector-"+k for k in ("endpoint","modal-opened","model-read-entered","http-get","model-read-returned","model-read-drained","http-held-caller-canceled","model-read-canceled","modal-retired","modal-closed","same-endpoint-revision","model-close-entered","http-delete","model-close-returned","controller-disposed","old-controller-disposed")}
 if mode=="update-installer-lease":extra={"update-qa-"+k for k in UPDATE_EVENTS}
 if mode=="home-applied-exit-member":extra={"dashboard-auto-"+k for k in DASHBOARD_EVENTS}
 if mode=="camera-clipboard-privacy":extra={"camera-privacy-"+k for k in CAMERA_TRACE_COUNTS}
 allowed=lifecycle|extra|{"ambient-network-check-suppressed"}
 agg.must(all(type(e)is dict and set(e)=={"kind","tick","operation","value"}and e["kind"]in allowed and agg.int_is(e["operation"])and e["operation"]==0 for e in tr),"exact closed mode trace categories; no real requests")
 cursor=[]
 for k in ("fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler"):
  ev=[x for x in tr if x["kind"]==k];agg.must(len(ev)==1,"exact actual closed lifecycle "+k);cursor.append(ev[0])
 seed,init,rt,disconnect,closed=cursor
 agg.must(seed["value"]=={"profiles":3,"nodes":4,"routes":1,"preferences":True}and all(x["value"]is None for x in cursor[1:])and seed["tick"]<=init["tick"]<=rt["tick"]<=disconnect["tick"]<=closed["tick"],"exact startup/close sequence")
 agg.must(all(e["value"]is None for e in tr if e["kind"]=="ambient-network-check-suppressed"),"no ambient payload")
 for e in tr:
  if e["kind"] in extra:agg.must(rt["tick"]<=e["tick"]<=disconnect["tick"],"actual closed synthetic operations within owner lifetime")
def check_extended(root,case,pid,agg,roster):
 spec=roster[case];mode,loc,layout,theme=EXACT_SPECS[case]
 agg.must({p.name for p in root.iterdir()}==set(spec["required"]),"exact passed extended artifact roster")
 if mode in features.SPECS:return features.check(root,case,pid,mode,loc,layout,theme,agg)
 if mode=="reviewed-profile-reopen":return check_reviewed_reopen(root,case,pid,agg)
 if mode in ("node-quality-selection","node-selection-intent"):return check_node_quality(root,case,pid,agg)
 ready=agg.read(root,"app-ready.json");h=agg.hashmap(ready);v=ready["view"];route_mode=mode if mode in ("route-editor","route-editor-reopen") else None;d=agg.records(ready,"durable",route_mode);rows=agg.records(ready,"view",route_mode)
 agg.must(ready["mode"]==mode and v["locale"]==loc and v["layout"]==layout and v["theme"]==theme and
  v["clientWidthDip"]>0 and v["clientHeightDip"]>0 and v["compactThresholdDip"]==720 and (v["clientWidthDip"]<720)==(layout=="compact") and
  all(agg.int_is(v[k])and v[k]==0 for k in ("requests","forbidden","traceFailures"))and agg.yes(v["usable"]) and agg.no(v["requiresReopen"]),"actual fresh extended ready")
 for n in d:agg.eq(agg.identity(d[n]),agg.identity(rows[n]),"actual initial view/durable synthetic identity")
 agg.must(len(d["QA Good"]["nodes"])==2,"actual no import before extended mode")
 if mode not in ("network-reopen","route-editor","route-editor-reopen"):agg.pref_semantics(ready)
 agg.typed_ready_peer(root,pid);initial=agg.viewport(root,pid);hwnd=initial["ownedHwnd"]
 post=agg.read(root,"post-close-durable-hashes.json")
 agg.must(post["caseName"]==case and post["mode"]==mode and agg.yes(post["synthetic"]) and agg.yes(post["drained"]) and agg.yes(post["actualJobDrain"]) and
  set(post["hashes"])==set(h) and all(type(x)is str and len(x)==64 and all(c in "0123456789abcdef"for c in x)for x in post["hashes"].values()),"exact actual normal close safe durable hashes")
 if mode in ("route-editor","route-editor-reopen"):return routes.check(root,case,pid,mode,loc,layout,agg,ready,initial,post)
 if mode in REVIEW_MODES:return check_reviewed_import(root,case,pid,initial,ready,post,agg)
 for n in ("subscriptions.bin","app-routes.bin"):agg.eq(post["hashes"][n],h[n],"extended mode cannot mutate vault/routes")
 if mode in proxy.STAGES:return proxy.check(root,case,pid,initial,ready,post,agg,review_screen,review_inside)
 if mode=="domain-rule-recovery":return domain.check(root,case,pid,initial,ready,post,agg,review_screen,review_inside)
 if mode in startup.STAGES:return startup.check(root,case,pid,initial,ready,post,agg,review_screen,review_inside)
 if mode=="update-installer-lease":return check_update_installer(root,pid,initial,ready,agg)
 if mode=="home-applied-exit-member":return check_dashboard_auto(root,pid,initial,ready,agg)
 if mode=="camera-clipboard-privacy":return check_camera_privacy(root,pid,initial,ready,agg)
 if mode=="inspector-session-lease":return check_inspector(root,pid,initial,agg)
 if mode=="status-layout":return verify_status(root,case,pid,loc,layout,theme,agg)
 if mode=="network-settings":return verify_settings(root,case,pid,loc,layout,agg)
 if mode=="network-reopen":
  source="typed-network-settings-"+loc+"-"+layout
  return verify_reopen(root,case,pid,loc,layout,agg,None,root.parent/source,agg.safe_file(root.parent,source+"-driver.owned-process.json"))
 if mode=="knot-lifecycle":
  result=knot.check_case(root,pid,hwnd,loc,theme)
 elif mode=="recheck-lifecycle":
  result=recheck.check_case(root,pid,hwnd,loc,layout)
  for row in agg.read(root,"recheck-lifecycle-checks.json")["rows"]:
   agg.held_viewport_proof(row["actionPeer"],pid,True,initial)
   for k in ("before","after"):agg.observer_toast_snapshot(row["clearPrevious"][k],pid,initial)
 elif mode=="diagnostics-lifecycle":
  result=diagnostics.check_case(root,pid,hwnd,loc,layout)
  for row in agg.read(root,"diagnostic-lifecycle-checks.json")["rows"]:
   for p in [row["action"]["peer"],*([row["consent"]["peer"]]if row["consent"]is not None else []),*([row["stop"]["peer"]]if row["stop"]is not None else []),*[x["row"]for x in row["rows"]]]:
    agg.held_viewport_proof(p,pid,True,initial)
   for k in ("before","after"):agg.observer_toast_snapshot(row["clearPrevious"][k],pid,initial)
   if row["progress"] is not None:
    shot=agg.read(root,row["signal"]+".uia.json");agg.held_screenshot_proof(shot,row["progress"],pid,True,initial)
   if row["summary"] is not None:
    shot=agg.read(root,row["signal"]+"-summary.uia.json")
    agg.held_viewport_proof(shot["open"]["peer"],pid,True,initial)
 else:raise ValueError("unknown extended native mode")
 common_trace(root,mode,agg)
 agg.check_ipc_signals(root,sig_roster(mode))
 return result

def check_actual_timing(raw,expected_cases,traffic_modes,roster,agg):
 p=agg.read(raw,"qa-timing-before-aggregate.json");rows=p["rows"]
 agg.must(set(p)=={"schema","budgetSeconds","elapsedMs","rows"}and p["schema"]=="actual-native-qa-mono-timing-v1"and agg.int_is(p["budgetSeconds"])and p["budgetSeconds"]==2400 and
  agg.int_is(p["elapsedMs"])and 0<p["elapsedMs"]<=2400000 and type(rows)is list and rows,"actual elapsed bounded parent stage timing")
 seen={};last=0
 for r in rows:
  agg.must(set(r)=={"name","startMs","endMs","elapsedMs","requestedMaxSeconds","remainingAtStartSeconds","effectiveBudgetMs","exit","started","timedOut","drained"}and
   type(r["name"])is str and r["name"] and r["name"]not in seen and all(agg.int_is(r[k])for k in ("startMs","endMs","elapsedMs","requestedMaxSeconds","remainingAtStartSeconds","effectiveBudgetMs","exit"))and
   last<=r["startMs"]<=r["endMs"]<=p["elapsedMs"]and r["elapsedMs"]==r["endMs"]-r["startMs"] and 0<r["requestedMaxSeconds"]<=235 and 5<=r["remainingAtStartSeconds"]<=2400 and
   0<=(2400000-r["startMs"])//1000-r["remainingAtStartSeconds"]<=1 and r["effectiveBudgetMs"]==1000*min(r["requestedMaxSeconds"],r["remainingAtStartSeconds"]) and r["elapsedMs"]<=r["effectiveBudgetMs"]+6000 and r["exit"]==0 and agg.yes(r["started"])and agg.no(r["timedOut"])and agg.yes(r["drained"]),"actual sequential bounded stage")
  last=r["endMs"];seen[r["name"]]=r
 builds=[k for k in seen if k.endswith("-build")]
 agg.must(set(builds)=={"traffic-build","typed-build"}and all(seen[k]["requestedMaxSeconds"]==235 for k in builds),"exact two existing capped QA builds")
 caps={"aggregate-pure-preflight":20,"archive":45}
 for kind in ("typed","traffic"):
  caps[kind+"-build"]=235
  for suffix in ("overlay-check","overlay-apply","overlay-reverse-check","overlay-reverse","overlay-reapply-check","overlay-reapply","post-build-reverse-check","post-build-reverse"):
   caps[kind+"-"+suffix]=30
 expected_names=set(caps)|{n+"-driver" for n in expected_cases}
 agg.must(set(seen)==expected_names and all(seen[k]["requestedMaxSeconds"]==v for k,v in caps.items()),"exact only approved bounded stages")
 drivers={k[:-7] for k in seen if k.endswith("-driver")}
 agg.must(drivers==set(expected_cases),"actual all 60 implemented distinct timed case processes")
 for case in expected_cases:
  r=seen[case+"-driver"]
  if case in traffic_modes:cap=185 if traffic_modes[case][2] in ("full","rate-freshness")else 65
  elif case.startswith("typed-reopen-")or case in roster and roster[case]["mode"] in ("network-reopen","route-editor-reopen","reviewed-profile-reopen"):cap=50
  elif case in roster and roster[case]["mode"] in features.REOPEN:cap=50
  elif case in roster and (roster[case]["mode"] in features.SPECS or roster[case]["mode"]in("camera-clipboard-privacy","home-applied-exit-member","update-installer-lease","reviewed-profile-import-undo","reviewed-direct-ingress","node-quality-selection","node-selection-intent","proxy-snapshot","proxy-recovery","domain-rule-recovery","reconnect-stop-lease","startup-health-lease","network-event-lease")):cap=155
  else:cap=105
  agg.must(r["requestedMaxSeconds"]==cap,"unchanged bounded per-case cap")
  driver=agg.read(raw,case+"-driver.owned-process.json")
  for k,v in {"timingStartMs":"startMs","timingEndMs":"endMs","elapsedMs":"elapsedMs","requestedMaxSeconds":"requestedMaxSeconds","remainingAtStartSeconds":"remainingAtStartSeconds","effectiveBudgetMs":"effectiveBudgetMs"}.items():
   agg.must(agg.int_is(driver[k])and driver[k]==r[v],"actual per-process timing bound")
 return {"budgetSeconds":2400,"actualBeforeAggregateMs":p["elapsedMs"],"actualStageCount":len(rows),"actualBuildMs":{k:seen[k]["elapsedMs"]for k in sorted(builds)},"actualCaseMs":{k:seen[k+"-driver"]["elapsedMs"]for k in expected_cases}}

# Group 5: actual profile identity, durable and semantic review/undo evidence.
REVIEW_TEXT={'url-decline': 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'url-stale': 'QA Good\n3 → 2\nAdded nodes: 0\n\nRemoved nodes: 1\n− extra-node\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'move-bad': 'QA Bad\n1 → 1\nAdded nodes: 0\n\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 0\n\nApp rules using these retained nodes: 0\nSubscription source changed (the link is not shown).\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\n', 'file-change': 'QA File\n1 → 1\nAdded nodes: 0\n\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 1\n~ file-node\nApp rules using these retained nodes: 0\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\n', 'url-confirm': 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'drop-review': 'QA Good\n3 → 2\nAdded nodes: 0\n\nRemoved nodes: 1\n− extra-node\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'decline': 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'approve': 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'ack-hold': 'QA Good\n2 → 3\nAdded nodes: 1\n+ extra-node\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 2\n~ fixed-main\n~ fixed-chain\nApp rules using these retained nodes: 1\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\nThe selected fixed exit has changed configuration or display information. It takes effect after reconnecting.\nThe selected entry node has changed configuration or display information. It takes effect after reconnecting.\n', 'legacy-named-update': 'QA Named\n1 → 1\nAdded nodes: 0\n\nRemoved nodes: 0\n\nApp rules referencing removed nodes: 0\nRetained nodes with changed configuration or display information: 1\n~ named-node\nApp rules using these retained nodes: 0\nUp to 40 names per change category are listed. Confirm to save. The current connection keeps its old configuration until you reconnect.\n'}

REVIEW_MODES={
 "reviewed-profile-import-undo":(("http-all","refresh"),("http-429","refresh"),("http-503","refresh"),("too-large","refresh"),("deadline","refresh"),("caller-cancel","refresh"),("decline","refresh"),("approve","refresh"),("undo-protected","undo"),("undo-stale","undo"),("undo-decline","undo"),("undo-restore","undo"),("ack-hold","url")),
 "reviewed-direct-ingress":(("url-unchanged","url"),("url-decline","url"),("url-confirm","url"),("paste-unchanged","paste"),("file-add","file"),("file-change","file"),("drop-review","drop"),("url-stale","url"),("move-bad","edit"),("collision-add","url"))
}
REVIEW_CHOICES={"decline":False,"approve":True,"ack-hold":True,"url-decline":False,"url-confirm":True,"file-change":True,"drop-review":False,"url-stale":True,"move-bad":True,"legacy-named-update":True}
UNDO_CHOICES={"undo-protected":True,"undo-stale":True,"undo-decline":False,"undo-restore":True}
REVIEW_INJECT={"undo-stale","url-stale","collision-add"}
REVIEW_WRITES={"approve","undo-restore","ack-hold","url-confirm","file-add","file-change","move-bad","collision-add"}
REVIEW_ADDS={"file-add":"QA File","collision-add":"QA Reimported"}
REVIEW_HTTP={
 "http-all":(("bad",401),("good",206)),"http-429":(("good",429),),"http-503":(("good",503),),"too-large":(("good",200),),
 "deadline":(("good",200),),"caller-cancel":(("good",200),),"decline":(("good",200),),"approve":(("good",200),),"ack-hold":(("good",200),),
 "url-unchanged":(("good",200),),"url-decline":(("good",200),),"url-confirm":(("good",200),),"paste-unchanged":(("good",200),),
 "drop-review":(("good",200),),"url-stale":(("good",200),),"move-bad":(("moved",200),),"collision-add":(("bad",200),)
}
REVIEW_SUBJECTS={"QA Good":("fixed-main","fixed-chain"),"QA Bad":("bad-base",),"QA Local":("local-base",),"QA File":("file-node",),"QA Reimported":("bad-base",)}
REVIEW_HTTP_SHORT={206:"Incomplete subscription response",401:"Subscription access denied",429:"Too many requests",503:"Subscription server error"}
def review_profile_map(p,area,agg):
 rows=p[area]["records" if area=="durable" else "rows"];out={}
 agg.must(type(rows)is list and 3<=len(rows)<=5,"actual bounded reviewed library")
 for r in rows:
  name=r["Name"];nodes=r["nodes"]
  agg.must(name in REVIEW_SUBJECTS and name not in out and type(r["Id"])is str and r["Id"] and type(nodes)is list and len({x["Id"]for x in nodes})==len(nodes) and all(type(x["Id"])is str and x["Id"] for x in nodes),"actual unique exact reviewed profile identity")
  actual=tuple(x["Name"]for x in nodes)
  agg.must(actual==REVIEW_SUBJECTS[name] or name=="QA Good" and actual==REVIEW_SUBJECTS[name]+("extra-node",),"actual exact reviewed synthetic node roster")
  agg.must(all(features.hash64(r[k])for k in ("providerSha256","payloadSha256","sourceSha256")) and type(r["updatedUtc"])is str and len(r["updatedUtc"])>=20,"actual protected record pins")
  out[name]=r
 agg.must(set(REVIEW_SUBJECTS)-{"QA File","QA Reimported"}<=set(out) and len({r["Id"]for r in out.values()})==len(out),"actual all original distinct records")
 return out
def review_identity(r,agg):return (*agg.durable_identity(r),r["sourceSha256"])
def review_identity_without_time(r,agg):return (*agg.identity(r),r["providerSha256"],r["payloadSha256"],r["sourceSha256"])
def review_same(a,b,agg,with_time=True):
 f=review_identity if with_time else review_identity_without_time
 agg.eq({k:f(v,agg)for k,v in a.items()},{k:f(v,agg)for k,v in b.items()},"actual exact durable records, excluding ephemeral reports")
def review_hash_url(tag,agg):return agg.digest(("https://refresh-qa.invalid/"+tag).encode("ascii"))
def review_state(p,stage,action,ordinal,total,written,agg,hold=False):
 agg.must(p["stage"]==stage and p["action"]==action and agg.int_is(p["ordinal"])and p["ordinal"]==ordinal and agg.flag(p["chainOn"])and agg.yes(p["chainOn"]),"exact actual reviewed app stage")
 v=p["view"];agg.must(v["locale"]=="en" and v["layout"]=="wide"and v["theme"]=="Dark" and all(agg.finite_coord(v[k])for k in ("clientWidthDip","clientHeightDip","compactThresholdDip"))and v["clientWidthDip"]>=720 and v["clientHeightDip"]>0 and v["compactThresholdDip"]==720 and agg.no(v["busy"]),"actual reviewed visible layout and settled busy")
 for k,w in (("forbidden",0),("traceFailures",0),("requests",total)):features.trueint(v[k],w,agg,"closed reviewed "+k)
 agg.must(v["usable"] is (not hold) and v["requiresReopen"] is hold,"actual library usability/acknowledged hold")
 agg.hashmap(p);d=review_profile_map(p,"durable",agg);pub=review_profile_map(p,"view",agg)
 if not hold:review_same(d,pub,agg)
 else:agg.must(set(d)==set(pub),"actual old view still identifiable during acknowledged hold")
 actual=p["rowsHttp"]
 agg.must(type(actual)is list and len(actual)==len(pub) and {x["Id"]for x in actual}=={r["Id"]for r in pub.values()},"actual complete ephemeral row evidence")
 for r in actual:
  agg.must(r["Name"]in pub and r["Id"]==pub[r["Name"]]["Id"] and r["Meta"]==pub[r["Name"]]["meta"] and type(r["Meta"])is str and (r["help"] is None or type(r["help"])is str)and r["accessible"]==(r["help"] or ""),"actual row report attached to exact record")
 counts=p["counts"];agg.must(set(counts)=={"started","run","ended","requests","totalRequests"},"exact action counter schema")
 for k,w in (("started",written),("run",written),("ended",written),("requests",len(REVIEW_HTTP.get(stage,())) if written else 0),("totalRequests",total)):features.trueint(counts[k],w,agg,"actual stage "+k)
 good=d["QA Good"];p0=p["durable"]["preferences"]
 agg.eq(p["durable"]["routes"],[{"ProcessName":"fixture.exe","DisplayName":"Fixture","Kind":1,"SubscriptionId":good["Id"],"NodeId":good["nodes"][0]["Id"]}],"actual unchanged pinned rule")
 for k,w in {"chainSubscriptionId":good["Id"],"chainNodeId":good["nodes"][1]["Id"],"chain":True,"mode":0,"tun":False,"dns":0,"ipv6":False,"stun":False,"chinaDirect":True,"customDns":"","domainRules":""}.items():agg.eq(p0[k],w,"unchanged decoded unrelated preference "+k)
 agg.must(v["chainSubscription"]==good["Id"] and v["chainNode"]==good["nodes"][1]["Id"],"actual chain preserved")
 agg.eq(good["sourceSha256"],review_hash_url("good",agg),"exact Good source pin")
 if "QA Reimported"in d:agg.eq(d["QA Reimported"]["sourceSha256"],review_hash_url("bad",agg),"actual reimported exact old source")
 return d
def review_http_label(p,subject,status,agg):
 r=[r for r in p["rowsHttp"]if r["Name"]==subject];agg.must(len(r)==1,"exact actual HTTP row")
 x=r[0];short=f"{REVIEW_HTTP_SHORT[status]} (HTTP {status})"
 agg.must(x["Meta"].endswith(" · "+short) and type(x["help"])is str and x["help"].splitlines()[0]==short and len(x["help"].splitlines())==(3 if status in (429,503) else 2) and all(z not in x["help"]for z in ("https://","192.0.2.","qa-private-marker")),"actual typed safe HTTP detail")
 # The exact published advice is language-bound, not merely the numeric status.
 # Exact English source strings are normalized below from pinned shipping localization.
 agg.eq(x["help"].splitlines()[1],REVIEW_HTTP_ADVICE[status],"actual operator guidance")
 if status in (429,503):
  agg.must(x["help"].splitlines()[2].startswith("Server suggested earliest retry: ")and len(x["help"].splitlines()[2])>len("Server suggested earliest retry: "),"actual safe Retry-After guidance, no retry automation")
 return x
def review_candidate(rows,pid,expected,agg):
 agg.must(type(rows)is list and 0<len(rows)<=128,"actual bounded complete candidate roster")
 seen=set();eligible=[]
 for r in rows:
  agg.must(type(r["runtimeId"])is str and r["runtimeId"] and r["runtimeId"] not in seen and agg.int_is(r["pid"])and r["pid"]==pid and agg.flag(r["enabled"])and agg.flag(r["offscreen"])and agg.canonical_review_text(r["name"])==expected,"actual unique owned exact semantic candidate")
  seen.add(r["runtimeId"])
  if r["type"]=="ControlType.Text" and agg.no(r["offscreen"]):eligible.append(r)
 agg.must(len(eligible)==1 and agg.yes(eligible[0]["enabled"]),"actual one visible enabled Text, not Pane alias/disabled duplicate")
 return eligible[0]
def review_diff(raw,stage,old,new,agg):
 en=agg.canonical_review_text(raw["text"])
 agg.must(raw["stage"]==stage and en==REVIEW_TEXT[stage]and agg.yes(raw["identity"])and agg.yes(raw["configuration"])and agg.no(raw["nameChanged"]),"actual exact semantic review, verified identity/configuration")
 a,b=raw["before"],raw["after"]
 for actual,want in ((a,old),(b,new)):
  if want is not None:
   fields=("Id","Name","nodes","providerSha256","payloadSha256")+(("sourceSha256",)if "sourceSha256"in want else ())
   agg.eq({k:actual[k]for k in fields},{k:want[k]for k in fields},"actual reviewed record pinned against durable state")
 agg.must(a["Id"]==b["Id"] and a["Name"]==b["Name"] and all(features.hash64(x[k])for x in (a,b)for k in ("providerSha256","payloadSha256")),"actual same stable reviewed identity")
 a0={x["Name"]:x for x in a["nodes"]};b0={x["Name"]:x for x in b["nodes"]}
 add=set(b0)-set(a0);rem=set(a0)-set(b0)
 agg.eq(raw["added"],[b0[x]for x in b0 if x in add],"actual exact added stable nodes");agg.eq(raw["removed"],[a0[x]for x in a0 if x in rem],"actual exact removed stable nodes")
 for k in set(a0)&set(b0):agg.eq(a0[k]["Id"],b0[k]["Id"],"actual retained node stable identity")
 wantmod=() if stage=="move-bad" else ("file-node",)if stage=="file-change"else("named-node",)if stage=="legacy-named-update"else("fixed-main","fixed-chain")
 agg.eq(raw["modified"],[a0[k]for k in wantmod],"actual exact modified nodes")
 changed=stage!="move-bad"
 agg.must(raw["providerChanged"] is changed and raw["payloadChanged"] is changed and raw["sourceChanged"] is (stage=="move-bad"),"exact provider/source/payload diff classification")
 agg.must((a["providerSha256"]!=b["providerSha256"])is changed and (a["payloadSha256"]!=b["payloadSha256"])is changed,"actual hash difference")
 if stage!="legacy-named-update":agg.must((a["sourceSha256"]!=b["sourceSha256"])is (stage=="move-bad"),"actual source change only deliberate edit")
 impact={"RemovedRules":0,"ModifiedRules":0,"AutomaticRules":0,"FixedRemoved":False,"FixedModified":False,"EntryRemoved":False,"EntryModified":False}
 if stage not in ("move-bad","file-change","legacy-named-update"):impact.update(ModifiedRules=1,FixedModified=True,EntryModified=True)
 agg.must(agg.held_json_equal(raw["impact"],impact),"actual exact rule/fixed/entry impact")
 return en
def review_screen(root,label,pid,peers,agg):
 shot=agg.read(root,label+".uia.json");agg.eq(shot["label"],label,"actual review screenshot label")
 agg.must(agg.held_json_equal(shot["peers"],peers),"actual exact same protected screenshot peers")
 frame=agg.typed_shot_frame(root,pid,shot);agg.png(root,label+".png",shot["sha256"],shot["width"],shot["height"])
 return shot,frame
def review_inside(p,container,agg,tol=0):
 agg.must(p["left"]>=container["left"]-tol and p["top"]>=container["top"]-tol and p["left"]+p["width"]<=container["left"]+container["width"]+tol and p["top"]+p["height"]<=container["top"]+container["height"]+tol,"actual complete visible peer inside owned modal/scroll")
def review_view(v,pid,expected,agg):
 agg.must(set(v)=={"peers","body","candidates","title","titlePeers","scrollable","percent","viewSize"}and agg.flag(v["scrollable"])and v["title"]=="Review subscription update" and type(v["peers"])is list and len(v["peers"])==(4 if v["scrollable"]else 5),"actual review modal and complete body roster")
 p=v["peers"];agg.must(len({x["runtimeId"]for x in p})==len(p),"actual distinct owned modal peers")
 for x in p:features.safe_peer(x,pid,agg);agg.must(agg.yes(x["enabled"]),"actual enabled review peer");review_inside(x,p[0],agg)
 agg.must(p[0]["id"]=="TypedQaActualReviewDialog" and p[0]["type"]=="ControlType.Window" and p[1]["id"]=="ReviewQaScroll" and p[1]["type"]=="ControlType.Pane" and [(x["type"],x["name"])for x in p[2:4]]==[("ControlType.Button","Cancel"),("ControlType.Button","Confirm replacement")],"actual specific review modal subtree")
 for x in v["titlePeers"]:features.safe_peer(x,pid,agg);agg.must(x["type"]=="ControlType.Text"and x["name"]==v["title"],"actual visible title")
 agg.must(p[0]["name"]==v["title"]or len(v["titlePeers"])==1,"actual owned review title")
 agg.must(agg.held_json_equal(review_candidate(v["candidates"],pid,expected,agg),v["body"]),"actual exact visible body")
 agg.must(v["body"]["id"]=="ReviewQaBody" and v["body"]["runtimeId"] not in {x["runtimeId"]for x in p[:4]} and agg.held_rect(v["body"]),"actual exact body ID/geometry")
 if not v["scrollable"]:agg.must(agg.held_json_equal(p[4],v["body"])and v["percent"]==-1 and v["viewSize"]==100,"no invented scroll");review_inside(v["body"],p[1],agg,2)
 else:agg.must(agg.finite_coord(v["percent"])and agg.finite_coord(v["viewSize"])and 0<v["viewSize"]<100,"actual scroll percent/visible size")
 return v
def check_review_capture(root,choice,stage,pid,old,new,agg):
 agg.must(set(choice)=={"stage","app","top","bottom","decision","approved","injected"}and choice["stage"]==stage and choice["approved"]is REVIEW_CHOICES[stage] and choice["injected"]is (stage=="url-stale"),"actual exact reviewed choice state")
 raw=agg.read(root,"app-"+("feature-named-review"if stage=="legacy-named-update"else"review-body-"+stage)+".json")
 agg.must(agg.held_json_equal(raw,choice["app"]),"actual predecision immutable app receipt")
 expected=review_diff(raw,stage,old,new,agg)
 views=[]
 for key,target in (("top",0),("bottom",100)):
  cap=choice[key];label=f"reviewed-{stage}-{key}"
  agg.must(set(cap)=={"label","before","after"}and cap["label"]==label and agg.held_json_equal(cap["before"],cap["after"]),"actual stable same review screenshot")
  v=review_view(cap["after"],pid,expected,agg);shot,frame=review_screen(root,label,pid,v["peers"],agg)
  for x in v["titlePeers"]:agg.absolute_peer(x,frame);review_inside(x,v["peers"][0],agg)
  if v["scrollable"]:agg.must(abs(v["percent"]-target)<=0.1,"actual measured opposite scroll endpoint")
  views.append(v)
 a,b=views;agg.must(a["scrollable"]is b["scrollable"] and all(a["peers"][i]["runtimeId"]==b["peers"][i]["runtimeId"]for i in range(4)) and a["body"]["runtimeId"]==b["body"]["runtimeId"],"actual same dialog, pane, body, buttons")
 if a["scrollable"]:
  p=a["peers"][1];u,v=a["body"],b["body"];dy=u["top"]-v["top"]
  agg.must(all(p[k]==b["peers"][1][k]for k in ("left","top","width","height"))and 0<dy<=p["height"]+2 and u["top"]>=p["top"]-2 and v["top"]+v["height"]<=p["top"]+p["height"]+2 and u["width"]==v["width"] and u["height"]==v["height"] and u["left"]==v["left"] and u["left"]>=p["left"]-2 and u["left"]+u["width"]<=p["left"]+p["width"]+2,"actual same bounded scrolling and complete two-frame visual coverage")
 agg.must(agg.held_json_equal(choice["decision"],b["peers"][3 if choice["approved"]else 2]),"actual exact chosen review button")
 return raw
def review_undo_capture(root,choice,stage,pid,old,agg):
 raw=agg.read(root,"app-review-undo-"+stage+".json")
 agg.must(agg.held_json_equal(raw,choice["app"])and raw["Id"]==old["Id"]and raw["Name"]==old["Name"]and agg.canonical_review_text(raw["text"])=="QA Good\nRestore the previous nodes and settings. Your current connection will not change until you reconnect.","actual exact owned undo semantic content")
 p=choice["before"]
 agg.must(choice["approved"]is UNDO_CHOICES[stage] and choice["injected"]is (stage=="undo-stale")and agg.held_json_equal(p,choice["after"])and type(p)is list and len(p)==4 and len({x["runtimeId"]for x in p})==4,"actual stable undo dialog before/after")
 agg.must(p[0]["id"]=="ReviewQaUndoDialog"and p[0]["type"]=="ControlType.Window" and p[0]["name"]=="Undo last profile update" and p[1]["type"]=="ControlType.Text" and agg.canonical_review_text(p[1]["name"])==agg.canonical_review_text(raw["text"])and [(x["type"],x["name"])for x in p[2:]]==[("ControlType.Button","Cancel"),("ControlType.Button","Restore")],"actual undo semantic controls")
 for x in p:features.safe_peer(x,pid,agg);agg.must(agg.yes(x["enabled"]),"actual enabled undo peer");review_inside(x,p[0],agg)
 review_screen(root,"undo-"+stage,pid,p,agg)
 agg.must(agg.held_json_equal(choice["decision"],p[3 if choice["approved"]else 2]),"actual exact clicked undo decision")
 return raw

REVIEW_HTTP_ADVICE={206: 'The server returned only part of the content. It was not used as a complete subscription. Fetch the complete subscription again.', 401: 'Check access to the subscription link.', 429: 'The subscription server is rate-limiting requests. Retry manually later.', 503: 'The subscription server returned an error. Retry manually later.'}

def review_stage_state(stage,a,b,prior,ready,agg):
 da=review_profile_map(a,"durable",agg);db=review_profile_map(b,"durable",agg)
 orig=review_profile_map(ready,"durable",agg)
 review_same(da,review_profile_map(prior,"durable",agg),agg)
 ha,hb=agg.hashmap(a),agg.hashmap(b);hp=agg.hashmap(prior)
 agg.must(ha["subscriptions.bin"]==hp["subscriptions.bin"]and ha["app-routes.bin"]==hb["app-routes.bin"]==hp["app-routes.bin"]and (ha["subscriptions.bin"]!=hb["subscriptions.bin"])is (stage in REVIEW_WRITES),"actual exact durable mutation or no write")
 change={"approve":"QA Good","undo-restore":"QA Good","ack-hold":"QA Good","url-confirm":"QA Good","file-change":"QA File","move-bad":"QA Bad"}.get(stage)
 add=REVIEW_ADDS.get(stage)
 agg.eq(set(db),set(da)|({add}if add else set()),"actual expected exact library membership")
 for k in da:
  if k!=change:agg.eq(review_identity(da[k],agg),review_identity(db[k],agg),"actual unrelated record untouched")
 if change:
  old,new=da[change],db[change]
  agg.must(old["Id"]==new["Id"] and review_identity(old,agg)!=review_identity(new,agg),"actual reviewed stable replacement")
  if stage=="undo-restore":agg.eq(review_identity(new,agg),review_identity(orig["QA Good"],agg),"actual exact historical restored provider")
  elif stage=="move-bad":
   agg.eq(new["sourceSha256"],review_hash_url("moved",agg),"actual explicit moved source")
   agg.eq(agg.durable_identity(old)[:4],agg.durable_identity(new)[:4],"actual moved source preserves provider, payload and stable nodes")
  elif change=="QA Good":
   agg.must(len(old["nodes"])==2 and len(new["nodes"])==3 and old["nodes"]==new["nodes"][:2]and old["providerSha256"]!=new["providerSha256"]and old["payloadSha256"]!=new["payloadSha256"],"actual accepted modified nodes and one new stable node")
  else:agg.must(old["nodes"]==new["nodes"]and old["sourceSha256"]==new["sourceSha256"]and old["payloadSha256"]!=new["payloadSha256"],"actual same-file reviewed replacement")
 if add:
  row=db[add];agg.must(row["Id"]not in {r["Id"]for r in da.values()} and row["sourceSha256"]not in {r["sourceSha256"]for r in da.values()},"actual independent fresh source and stable ID")
  if stage=="file-add":agg.eq(b["view"]["selected"],row["Id"],"actual new file selected when original draft unchanged")
  else:
   agg.must(a["view"]["selected"]==da["QA File"]["Id"]and b["view"]["selected"]==db["QA Good"]["Id"],"actual newer Good draft preserved despite completed new import")
   agg.eq(row["payloadSha256"],db["QA Bad"]["payloadSha256"],"actual same old-source body with independent identity")
 if stage=="undo-protected":agg.eq(a["view"]["fixedNode"],da["QA Good"]["nodes"][2]["Id"],"actual newly added node selected before undo")
 if stage=="undo-stale":agg.eq(a["view"]["fixedNode"],da["QA Good"]["nodes"][0]["Id"],"actual restored prior fixed draft before stale review")
 if stage=="drop-review":agg.eq(a["view"]["selected"],da["QA Good"]["Id"],"actual review of restored Good default exit");agg.eq(a["view"]["fixedNode"],da["QA Good"]["nodes"][0]["Id"],"actual fixed choice restored before drop")
 if stage in ("approve","undo-protected","undo-stale","undo-decline","ack-hold"):
  agg.eq(b["undoId"],db["QA Good"]["Id"],"actual current undo entry preserved or newly set")
 if stage=="undo-restore":agg.eq(b["undoId"],None,"actual undo consumed")
 if stage=="ack-hold":
  review_same(review_profile_map(b,"view",agg),da,agg)
  for k in ("subscriptionsEnabled","refreshAllEnabled","libraryToolsEnabled","connectEnabled","selectedListEnabled","importPanelEnabled","routesPanelEnabled"):agg.must(agg.no(b["view"]["writeControls"][k]),"actual postack library write controls held")
 if stage in REVIEW_MESSAGES:agg.eq(b["view"]["message"],REVIEW_MESSAGES[stage],"actual truthful localized result for "+stage)
 for subject,status in (("QA Bad",401),("QA Good",206))if stage=="http-all"else (("QA Good",429),)if stage=="http-429"else (("QA Good",503),)if stage=="http-503"else ():review_http_label(b,subject,status,agg)
 if stage in ("too-large","deadline","caller-cancel","decline","approve"):
  row=next(x for x in b["rowsHttp"]if x["Name"]=="QA Good")
  agg.must(row["help"] is None and row["accessible"]=="","actual prior remote HTTP detail retired")
  end={"too-large":"Invalid profile","deadline":"Timed out","decline":"Kept current","approve":"Updated"}.get(stage)
  if end:agg.must(row["Meta"].endswith(" · "+end),"actual typed non-HTTP report")
  else:agg.must(row["Meta"].count(" · ")==1,"actual cancelled attempt has no invented terminal row report")
 return da,db
def review_trace(tr,mode,states,rows,agg):
 stages=REVIEW_MODES[mode];names=[s for s,_ in stages]
 lifecycle={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 ordinary={"refresh-begin","actual-row-report-retired","actual-row-report","review-phase","actual-review-decision","actual-refresh-outer-cancel","real-vault-replacement-acknowledged","actual-reference-superseded-by-fresh-vault-reread"}
 exact={"armed","begin","run","end","http-start","http-return","http-deadline-shaped","http-caller-cancelled","review-body","undo-opened","undo-decision","undo-ack","add-ack","import-receipt","observer-fault","file-picker","clipboard-provider","drag-started","root-drop","drop-classified","http-release"}
 agg.must(type(tr)is list and all(type(e)is dict and set(e)=={"kind","tick","operation","value"}and agg.int_is(e["tick"])and e["tick"]>0 and agg.int_is(e["operation"])and 0<=e["operation"]<=(8 if mode=="reviewed-profile-import-undo"else 0) and e["kind"]in lifecycle|ordinary|{"review-import-"+k for k in exact} for e in tr),"actual finite no-real-call trace schema")
 def indexes(kind):return [i for i,e in enumerate(tr)if e["kind"]==kind]
 def only(kind):ix=indexes(kind);agg.must(len(ix)==1,"exact once lifecycle "+kind);return ix[0]
 seed,init,start,stop,closed=[only(k)for k in ("fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler")]
 agg.must(seed<init<start<stop<closed and tr[seed]["value"]=={"profiles":3,"nodes":4,"routes":1,"preferences":True}and all(tr[i]["value"]is None for i in (init,start,stop,closed)),"actual owned start/stop trace")
 for e in tr:
  if e["kind"]=="ambient-network-check-suppressed":agg.must(e["value"]is None,"no ambient payload")
 anchors=indexes("review-import-armed")
 agg.must(len(anchors)==len(stages),"exact actual stage arm count")
 consumed=set()
 operations=0
 for ix,(stage,action)in enumerate(stages):
  lo=anchors[ix];hi=anchors[ix+1]if ix+1<len(anchors)else stop
  agg.must(start<lo<hi<=stop,"actual stage within owned app")
  events=[(i,e)for i,e in enumerate(tr)if lo<=i<hi and e["kind"]not in lifecycle]
  def vals(kind,ordinary_kind=False):
   want=kind if ordinary_kind else "review-import-"+kind
   out=[]
   for i,e in events:
    if e["kind"]!=want:continue
    v=e["value"]
    if not ordinary_kind:agg.must(type(v)is dict and set(v)=={"stage","detail"}and v["stage"]==stage,"actual stage-owned event");v=v["detail"]
    consumed.add(i);out.append((i,v,e))
   return out
  def one(kind,ordinary_kind=False):v=vals(kind,ordinary_kind);agg.must(len(v)==1,"actual once "+stage+"/"+kind);return v[0]
  def no(kind,ordinary_kind=False):agg.must(vals(kind,ordinary_kind)==[],"unexpected "+stage+"/"+kind)
  arm,begin,run,end=[one(k)for k in ("armed","begin","run","end")]
  agg.must(lo==arm[0]<begin[0]<run[0]<end[0]<hi and all(v[1]=={"action":action}for v in (arm,begin,run,end)),"actual acquired/ran/completed action exactly once")
  if action=="refresh":
   operations+=1;op=one("refresh-begin",True);expected=["QA Bad","QA Good"]if stage=="http-all"else["QA Good"]
   agg.must(run[0]<op[0]<end[0] and op[2]["operation"]==operations and agg.int_is(op[1]["id"])and op[1]["id"]==operations and sorted(op[1]["subjects"])==expected,"actual current refresh subjects")
  else:no("refresh-begin",True)
  starts=vals("http-start");ret=vals("http-return");want=REVIEW_HTTP.get(stage,())
  agg.must(len(starts)==len(want)and sorted((v["tag"],v["status"])for _,v,_ in starts)==sorted(want),"exact actual closed request roster")
  agg.must([v["ordinal"]for _,v,_ in starts]==list(range(1,len(want)+1))and all(agg.int_is(v["ordinal"])and agg.int_is(v["status"])and v["method"]=="GET" and agg.yes(v["closed"])and v["held"]is (stage in ("caller-cancel","collision-add"))and v["large"]is (stage=="too-large")and v["deadline"]is (stage=="deadline")and run[0]<i<end[0] for i,v,_ in starts),"actual exact HTTP start phase")
  if stage in ("caller-cancel","deadline"):agg.must(not ret,"actual no returned response")
  else:
   agg.must(len(ret)==len(starts),"actual each started response finished")
   for (i,v,_),(j,w,_)in zip(starts,ret):
    agg.must(i<j<end[0]and agg.int_is(w["ordinal"])and w["ordinal"]==v["ordinal"] and agg.int_is(w["status"])and w["status"]==v["status"]and agg.int_is(w["bytes"])and w["bytes"]==(140 if stage in ("url-unchanged","drop-review","url-stale")else 72 if stage in ("move-bad","collision-add")else 258) and agg.int_is(w["declaredLength"])and (w["declaredLength"]==5242881 if stage=="too-large" else w["declaredLength"]==w["bytes"])and agg.int_is(w["retrySeconds"])and w["retrySeconds"]==(120 if w["status"]in (429,503)else 0),"actual real bounded response/header")
  if stage=="deadline":
   d=one("http-deadline-shaped")
   agg.must(starts[0][0]<d[0]<end[0] and d[1]=={"callerStillPending":True,"actual60sElapsed":False},"actual deadline-shaped exception, not a 60s native timer claim")
  if stage=="caller-cancel":
   x=one("http-caller-cancelled");y=one("actual-refresh-outer-cancel",True);held=rows[ix]["held"];esc=rows[ix]["escape"]
   agg.must(starts[0][0]<x[0]<y[0]<end[0] and x[1]["begin"]==held["begin"] and agg.int_is(x[1]["end"])and x[1]["end"]>=esc["tick"]>=held["begin"] and (x[1]["end"]-held["begin"])/held["frequency"]<20 and agg.yes(x[1]["tokenCancelled"])and y[1]=={"updated":0,"callerTokenCancelled":True},"actual original held read cancelled before synthetic deadline and zero durable save")
  if stage in REVIEW_CHOICES:
   phase=one("review-phase",True);body=one("review-body");actual=rows[ix]["decision"]["app"]
   agg.must(phase[0]<body[0]<end[0] and agg.held_json_equal(body[1],actual)and phase[1]=={"name":actual["before"]["Name"],"before":len(actual["before"]["nodes"]),"after":len(actual["after"]["nodes"])},"actual reviewed body before choice")
   if stage=="url-stale":no("actual-review-decision",True)
   else:
    decision=one("actual-review-decision",True)
    agg.must(body[0]<decision[0]<end[0] and decision[1]=={"name":actual["before"]["Name"],"confirmed":REVIEW_CHOICES[stage]},"actual same reviewed decision")
  if stage in UNDO_CHOICES:
   opened=one("undo-opened");choice=one("undo-decision")
   agg.must(opened[0]<choice[0]<end[0]and agg.held_json_equal(opened[1],rows[ix]["decision"]["app"])and choice[1]=={"approved":UNDO_CHOICES[stage],"current":stage!="undo-stale"},"actual confirmed/declined/stale undo")
   if stage=="undo-restore":ack=one("undo-ack");agg.must(choice[0]<ack[0]<end[0]and ack[1]["Id"]==states[ix][1]["QA Good"]["Id"]and ack[1]["nodes"]==states[ix][1]["QA Good"]["nodes"],"actual exact restored vault ack")
  if stage in ("undo-stale","url-stale"):
   changed=one("actual-reference-superseded-by-fresh-vault-reread",True)
   agg.must(changed[1]=={"Id":states[ix][0]["QA Good"]["Id"],"Name":"QA Good","oldCurrent":False,"newCurrent":True}and (opened[0]if stage=="undo-stale"else body[0])<changed[0]<(choice[0]if stage=="undo-stale"else end[0]),"actual same-ID new object invalidated review")
  if stage in ("approve","ack-hold","url-confirm","file-change","move-bad"):
   ack=one("real-vault-replacement-acknowledged",True)
   name=actual["before"]["Name"];agg.must(decision[0]<ack[0]<end[0]and ack[1]=={"Id":states[ix][1][name]["Id"],"Name":name},"actual explicit durable replacement ack after confirmation")
  if stage in REVIEW_ADDS:
   ack=one("add-ack");name=REVIEW_ADDS[stage];agg.must(run[0]<ack[0]<end[0]and ack[1]=={"Id":states[ix][1][name]["Id"],"Name":name},"actual additive vault ack")
  if stage=="ack-hold":
   fault=one("observer-fault");agg.must(ack[0]<fault[0]<end[0]and fault[1]=={"afterAck":True},"actual observer failed only after durable acknowledgment")
  disposition={"ack-hold":"Updated","url-unchanged":"Unchanged","url-decline":"Declined","url-confirm":"Updated","paste-unchanged":"Unchanged","file-add":"Added","file-change":"Updated","drop-review":"Declined","collision-add":"Added"}.get(stage)
  if disposition:
   receipt=one("import-receipt");name=REVIEW_ADDS.get(stage,"QA File"if stage=="file-change"else"QA Good")
   agg.must(receipt[0]<end[0]and receipt[1]=={"Id":states[ix][1][name]["Id"],"Name":name,"disposition":disposition,"presentation":"LibraryReopenRequired"if stage=="ack-hold"else"Published"},"actual final direct import presentation")
   if stage in REVIEW_WRITES:agg.must(ack[0]<receipt[0]and (stage!="ack-hold"or fault[0]<receipt[0]),"acknowledged before presentation")
  if stage in ("file-add","file-change"):
   a=one("file-picker");agg.must(a[1]=={"bytes":REVIEW_FILE_BYTES[stage],"synthetic":True,"actualPicker":False}and run[0]<a[0]<ack[0],"actual closed bounded picker path")
  if stage=="paste-unchanged":
   a=one("clipboard-provider");agg.must(a[1]=={"synthetic":True,"actualSystemClipboard":False}and arm[0]<a[0]<begin[0]<run[0]<starts[0][0],"actual scoped in-memory clipboard before verified action begin")
  if stage=="drop-review":
   a,d,c=[one(k)for k in ("drag-started","root-drop","drop-classified")]
   agg.must(a[0]<d[0]<c[0]<starts[0][0] and a[1]=={"synthetic":True,"kind":"remote"}and d[1]=={"actual":True}and c[1]=={"kind":"RemoteSubscription","storage":False},"actual physical drag→Root_Drop→remote classification")
  if stage=="collision-add":
   x=one("http-release");agg.must(starts[0][0]<x[0]<ret[0][0]<ack[0]and x[1]=={"actual":True},"actual held request release after new user selection")
  # Existing ordinary typed refresh/row state evidence remains required, not discarded.
  expected_reports={"http-all":{"QA Bad":"RemoteHttpFailure","QA Good":"RemoteHttpFailure"},"http-429":{"QA Good":"RemoteHttpFailure"},"http-503":{"QA Good":"RemoteHttpFailure"},"too-large":{"QA Good":"InvalidProfile"},"deadline":{"QA Good":"TimedOut"},"decline":{"QA Good":"Declined"},"approve":{"QA Good":"Updated"},"move-bad":{"QA Bad":"Updated"}}.get(stage,{})
  reports=vals("actual-row-report",True);retire=vals("actual-row-report-retired",True)
  agg.must(len(reports)==len(expected_reports)and {v["Name"]:v["outcome"]for _,v,_ in reports}==expected_reports,"actual exact refresh report roster")
  agg.must(sorted(v["Name"]for _,v,_ in retire)==(["QA Bad","QA Good"]if stage=="http-all"else ["QA Bad"]if stage=="move-bad"else["QA Good"]if action=="refresh"else []),"actual retired previous label before fresh result")
  for i,v,_ in reports:
   agg.must(any(j<i and r["Name"]==v["Name"]for j,r,_ in retire)and run[0]<i<end[0],"actual row retire before report")
  for i,v,_ in retire:
   tag="good"if v["Name"]=="QA Good"else "moved"if stage=="move-bad"else "bad"
   agg.must(any(i<j and x["tag"]==tag for j,x,_ in starts),"actual prior label retired before exact request")
 # Every non-lifecycle raw event participates in exact stage semantics.
 agg.must(consumed=={i for i,e in enumerate(tr)if e["kind"]not in lifecycle},"no unknown extra reviewed trace events")

def reviewed_direct_paste_proof(root,pid,a,b,action,tr,agg):
 must=agg.must
 must(a["stage"]==b["stage"]=="paste-unchanged" and a["action"]==b["action"]=="paste" and a["ordinal"]==b["ordinal"]==4,"exact original reviewed direct paste stage")
 aa=a["pasteSelection"];bb=b["pasteSelection"]
 da=review_profile_map(a,"durable",agg);db=review_profile_map(b,"durable",agg)
 expected=da["QA Good"]["Id"]
 must(type(expected)is str and expected and db["QA Good"]["Id"]==expected and all(type(x)is dict and set(x)=={"selectedRows","tick"} and x["selectedRows"]==[expected] and type(x["tick"])is int and x["tick"]>0 for x in (aa,bb)),"actual unique same durable Good selection before/after")
 features.selected_paste_geometry(action,root,pid,"TypedQa-good",agg)
 def event(k,detail):
  events=[e for e in tr if e["kind"]=="review-import-"+k and type(e.get("value"))is dict and e["value"].get("stage")=="paste-unchanged"]
  must(len(events)==1 and events[0]["value"]=={"stage":"paste-unchanged","detail":detail} and type(events[0]["tick"])is int,"exact actual direct paste "+k)
  return events[0]["tick"]
 arm=event("armed",{"action":"paste"});begin=event("begin",{"action":"paste"});run=event("run",{"action":"paste"});clip=event("clipboard-provider",{"synthetic":True,"actualSystemClipboard":False});end=event("end",{"action":"paste"})
 must(type(action["startTick"])is int and type(action["endTick"])is int and 0<arm<=aa["tick"]<=action["startTick"]<=action["endTick"]<=bb["tick"] and action["startTick"]<=clip<=begin<=run<=end<=bb["tick"],"actual owned Ctrl+V before closed reviewed paste, exact callback sequence")
 return True

def review_physical_keys(k,agg,left=False,right=False,ctrl=False,shift=False):
 agg.must(type(k)is dict and set(k)=={"left","right","ctrl","shift","alt"}and all(type(k[x])is bool and k[x] is value for x,value in (("left",left),("right",right),("ctrl",ctrl),("shift",shift),("alt",False))),"actual exact mouse buttons and all modifiers")
def review_physical_state(s,x,y,hwnd,pid,agg,left=False,right=False,ctrl=False,shift=False):
 agg.must(type(s)is dict and set(s)=={"native","cursor","keys"},"actual exact physical state shape")
 n=s["native"];c=s["cursor"]
 agg.must(type(n)is dict and set(n)=={"x","y","hit","root","foreground","pid"}and all(agg.int_is(n[k])for k in n)and n["x"]==x and n["y"]==y and n["hit"]>0 and n["root"]==hwnd and n["foreground"]==hwnd and n["pid"]==pid and type(c)is dict and set(c)=={"x","y","read"}and agg.int_is(c["x"])and agg.int_is(c["y"])and c["x"]==x and c["y"]==y and agg.yes(c["read"]),"actual fresh owned native hit/root/foreground and physical cursor point")
 review_physical_keys(s["keys"],agg,left,right,ctrl,shift)
def review_drag_endpoint_identity(i,label,peer,agg):
 must=agg.must
 names='loaded visible hitTest rootSame contained actualObject sourceSemantics navName navTag navAccelerator peerOwner peerEffectiveId peerRadio'.split()
 must(type(i)is dict and set(i)==set(names)|{'role','attachedId'}and label in ('source','target')and i['role']==label and type(i['attachedId'])is str and all(type(i[k])is bool for k in names),'exact typed app drag endpoint identity')
 must(all(i[k]is True for k in names[:6]),'exact current loaded owned endpoint')
 if label=='source':
  must(peer['id']=='ReviewQaDragSource'and peer['type']=='ControlType.Text'and i['attachedId']=='expected'and i['sourceSemantics']is True and all(i[k]is False for k in names[7:]),'exact explicit synthetic drag source identity')
 else:
  must(peer['id']=='Nav1'and peer['type']=='ControlType.RadioButton'and peer['name']=='Subscriptions'and i['attachedId']in ('empty','expected')and i['sourceSemantics']is False and all(i[k]is True for k in names[7:]),'exact named Nav1 effective same-owner RadioButton automation peer')
def review_drag_root_proof(root,j,key,pid,hwnd,frequency,source,target,sx,sy,tx,ty,agg):
 import re
 from verify_app_visual_hit import popup_guard,focus_same
 must=agg.must;integer=agg.int_is
 def schema(v,keys):must(type(v)is dict and set(v)==set(keys.split()),'actual exact drag full-root receipt schema')
 def hit(n,x,y):
  schema(n,'x y hit root foreground pid')
  must(all(integer(v)for v in n.values())and(n['x'],n['y'],n['root'],n['foreground'],n['pid'])==(x,y,hwnd,hwnd,pid)and n['hit']>0,'actual independent exact native root/PID/foreground')
 v=j[key];phase={'rootProbe':'probe','rootRecheck':'recheck'}[key];schema(v,'phase request requestTick readTick app sourceCurrent targetCurrent native')
 must(v['phase']==phase and v['request']==f'review-drag-hit-{phase}:{sx}:{sy}:{tx}:{ty}'and all(integer(v[k])for k in('requestTick','readTick')),'actual exact driver physical points and chronological request')
 app=v['app'];update_value(app,agg.read(root,f'app-review-drag-hit-{phase}.json'),agg)
 schema(app,'schema phase stage pid hwnd frequency visit ownerToken tick source target')
 must(app['schema']=='qa-owned-review-drag-root-v59'and app['phase']==phase and app['stage']=='drop-review'and all(integer(app[k])for k in ('pid','hwnd','frequency','tick'))and (app['pid'],app['hwnd'],app['frequency'])==(pid,hwnd,frequency) and all(type(app[k])is str and re.fullmatch(r'[0-9a-f]{32}',app[k])for k in ('visit','ownerToken'))and app['visit']!=app['ownerToken'] and v['requestTick']<=app['tick']<=v['readTick']and (v['readTick']-app['tick'])*1000<=750*frequency,'actual fresh app root exact visit reference and owner proof')
 schema(v['native'],'source target')
 for label,peer,x,y,other in (('source',source,sx,sy,(tx,ty)),('target',target,tx,ty,(sx,sy))):
  identity={k:peer[k]for k in ('id','name','pid','type','enabled','offscreen','runtimeId','left','top','width','height')}
  update_value(v[label+'Current'],identity,agg);hit(v['native'][label],x,y)
  row=app[label];schema(row,'tag x y localX localY scale target localRect depth popupGuard identity')
  review_drag_endpoint_identity(row['identity'],label,peer,agg)
  must(row['tag']==peer['id']and all(integer(row[k])for k in ('x','y','depth'))and(row['x'],row['y'])==(x,y)and 0<=row['depth']<16 and all(agg.finite_coord(row[k])for k in ('localX','localY','scale'))and row['scale']>0,'actual exact full-root first-hit depth and physical point')
  b=row['target'];schema(b,'left top right bottom');r=row['localRect'];schema(r,'x y width height')
  must(all(integer(k)for k in b.values())and b['left']<x<b['right']and b['top']<y<b['bottom']and peer['left']<x<peer['left']+peer['width'] and peer['top']<y<peer['top']+peer['height']and all(agg.finite_coord(k)for k in r.values())and r['width']>0 and r['height']>0 and r['x']<row['localX']<r['x']+r['width'] and r['y']<row['localY']<r['y']+r['height'],'actual exact interior intersection of independent app and external UIA rectangles')
  must(popup_guard(row['popupGuard'],b,other,agg)and row['popupGuard']['popupCount']==0,'actual strict zero popup after owned neutral settlement at both physical points')
 must(app['source']['scale']==app['target']['scale']and focus_same(app['source']['popupGuard'],app['target']['popupGuard']),'actual same owned root scale/focus')
 return v
def review_drag_root_pair(root,j,pid,hwnd,frequency,a,b,sx,sy,tx,ty,agg):
 from verify_app_visual_hit import focus_same
 must=agg.must;integer=agg.int_is
 x=review_drag_root_proof(root,j,'rootProbe',pid,hwnd,frequency,a,b,sx,sy,tx,ty,agg)
 y=review_drag_root_proof(root,j,'rootRecheck',pid,hwnd,frequency,a,b,sx,sy,tx,ty,agg)
 first,second=x['app'],y['app']
 must(all(first[k]==second[k]for k in ('visit','ownerToken','frequency','pid','hwnd'))and first['tick']<second['tick']and x['readTick']<=y['requestTick']and agg.held_json_equal(x['native'],y['native'])and agg.held_json_equal(x['native'],j['nativeEndpoints']),'actual same owned lease, native owner and two disjoint current first-hit samples')
 for label in ('source','target'):
  u,v=first[label],second[label]
  must(all(agg.held_json_equal(u[k],v[k])for k in ('tag','x','y','localX','localY','scale','target','localRect','depth','identity'))and focus_same(u['popupGuard'],v['popupGuard'])and agg.held_json_equal(j[label+'Hit'],u),'actual unchanged full-root hit and focus; original driver receipt joined')
 i,down,press=j['initial'],j['down'],j['press']
 must(all(integer(v)for v in (i['tick'],down['tick'],press['tick'],press['screenX'],press['screenY']))and x['readTick']<=i['tick']<=y['requestTick']<=y['readTick']<=down['tick']<=press['tick']and (down['tick']-second['tick'])*1000<=750*frequency and (press['tick']-second['tick'])*1000<=1000*frequency and agg.held_json_equal(down['state']['native'],y['native']['source'])and press['sameProof']is True and press['ownerToken']==second['ownerToken']and(press['screenX'],press['screenY'])==(sx,sy),'actual fresh second app/root/native proof before only down and actual routed source press exact screen point')
 return x,y

def review_drag_delivery(root,pid,initial,frequency,action,tr,agg):
 j=agg.read(root,"review-drag-input.json")
 keys={"schema","stage","phase","completed","failurePhase","ownedPid","ownedHwnd","frequency","driverToken","capability","source","target","sourceHit","targetHit","park","rootProbe","rootRecheck","nativeEndpoints","desk","initial","down","press","pressState","start","path","motionAttempt","release","cleanup"}
 must=agg.must;integer=agg.int_is;yes=agg.yes;no=agg.no
 must(type(j)is dict and set(j)==keys and j["schema"]=="review-native-drag-v57"and j["stage"]=="drop-review"and j["phase"]=="delivered"and yes(j["completed"])and j["failurePhase"]is None and j["cleanup"]is None and integer(j["ownedPid"])and j["ownedPid"]==pid and integer(j["ownedHwnd"])and j["ownedHwnd"]==initial["ownedHwnd"]and integer(j["frequency"])and j["frequency"]==frequency and frequency>0,"actual completed native drag journal identity")
 def exact_int(x,n=None):return integer(x)and(n is None or x==n)
 def token(t):
  must(type(t)is dict and set(t)=={"known","elevated","error"}and agg.flag(t["known"])and exact_int(t["error"])and((yes(t["known"])and agg.flag(t["elevated"])and t["error"]==0)or(no(t["known"])and t["elevated"]is None and t["error"]!=0)),"actual own token elevation evidence or explicit unknown")
 token(j["driverToken"]);c=agg.read(root,"app-review-drag-capability.json");p=agg.read(root,"app-review-drag-press.json");s=agg.read(root,"app-review-drag-start.json")
 update_value(j["capability"],c,agg);update_value(j["press"],p,agg);update_value(j["start"],s,agg)
 must(set(c)=={"pid","stage","token","tick","sourceText"}and exact_int(c["pid"],pid)and c["stage"]=="drop-review"and exact_int(c["tick"])and c["tick"]>0 and yes(c["sourceText"]),"actual exact app drag capability");token(c["token"])
 must(set(p)=={"pid","tick","pointerId","device","left","inside","sourceText","x","y","width","height","screenX","screenY","ownerToken","sameProof"}and exact_int(p["pid"],pid)and exact_int(p["tick"])and exact_int(p["pointerId"])and p["pointerId"]>0 and p["device"]=="Mouse"and yes(p["left"])and yes(p["inside"])and yes(p["sourceText"])and all(agg.finite_coord(p[k])for k in ("x","y","width","height"))and 0<=p["x"]<p["width"]and 0<=p["y"]<p["height"],"actual source mouse pointer press")
 must(set(s)=={"pid","stage","pointerId","pressTick","tick","requestedCopy","actual"}and exact_int(s["pid"],pid)and s["stage"]=="drop-review"and exact_int(s["pointerId"],p["pointerId"])and exact_int(s["pressTick"],p["tick"])and exact_int(s["tick"])and p["tick"]<=s["tick"]and yes(s["requestedCopy"])and yes(s["actual"]),"actual native DragStarting bound to same source pointer")
 must(type(action)is dict and set(action)=={"source","target","ownedHwnd","path","actualPhysicalDrag"}and yes(action["actualPhysicalDrag"])and exact_int(action["ownedHwnd"],j["ownedHwnd"])and agg.held_json_equal(j["source"],action["source"])and agg.held_json_equal(j["target"],action["target"])and agg.held_json_equal(j["path"],action["path"]),"actual driver final action equals independently published input journal")
 a,b=j["source"],j["target"];must(a["id"]=="ReviewQaDragSource"and a["type"]=="ControlType.Text"and a["name"]=="Synthetic QA link"and b["id"]=="Nav1"and a["runtimeId"]!=b["runtimeId"],"actual distinct noninteractive drag source and original drop target")
 for x in(a,b):features.safe_peer(x,pid,agg);agg.absolute_peer(x,initial["frame"]);must(yes(x["enabled"]),"actual enabled owned drag peer")
 sx,sy,tx,ty=(round(a["left"]+a["width"]/2),round(a["top"]+a["height"]/2),round(b["left"]+b["width"]/2),round(b["top"]+b["height"]/2))
 def native_hit(x,X,Y):
  must(type(x)is dict and set(x)=={"x","y","hit","root","foreground","pid"}and exact_int(x["x"],X)and exact_int(x["y"],Y)and exact_int(x["hit"])and x["hit"]>0 and exact_int(x["root"],j["ownedHwnd"])and exact_int(x["foreground"],j["ownedHwnd"])and exact_int(x["pid"],pid),"actual exact native hit owner/root/foreground")
 for key,peer,X,Y in (("source",a,sx,sy),("target",b,tx,ty)):
  native_hit(j["nativeEndpoints"][key],X,Y)
 must(set(j["nativeEndpoints"])=={"source","target"},"actual exact endpoint native samples")
 # Only the same actual root lease that proved the neutral title and
 # real popup disappearance can proceed with the original full-root proof.
 park=j['park'];features.owned_neutral_park(park,root,b,pid,j['ownedHwnd'],initial['frame'],frequency,1,c['tick'],j['rootProbe']['requestTick'],'review-drag-park',agg)
 neutral=park['pre']['receipt']['evidence'];must(neutral['titleBounds']['bottom']<a['top'] and neutral['ownerToken']==j['rootProbe']['app']['ownerToken']==j['rootRecheck']['app']['ownerToken']and (park['motion'] is None or agg.held_json_equal(park['motion']['desk'],j['desk'])),'actual same owned neutral lease and desktop separate from both drag targets')
 review_drag_root_pair(root,j,pid,j["ownedHwnd"],frequency,a,b,sx,sy,tx,ty,agg)
 d=j["desk"];must(type(d)is dict and set(d)=={"left","top","width","height","dragX","dragY"}and all(exact_int(v)for v in d.values())and 2<=d["width"]<=65536 and 2<=d["height"]<=65536 and d["dragX"]>0 and d["dragY"]>0 and abs(tx-sx)+abs(ty-sy)>20,"actual bounded desktop/drag threshold")
 f=initial["frame"];must(d["left"]<=f["monitorLeft"]<f["monitorRight"]<=d["left"]+d["width"]and d["top"]<=f["monitorTop"]<f["monitorBottom"]<=d["top"]+d["height"],"actual same physical monitor contained in virtual desktop")
 i=j["initial"];down=j["down"];up=j["release"]
 must(set(i)=={"x","y","tick","left","read"}and exact_int(i["x"],sx)and exact_int(i["y"],sy)and exact_int(i["tick"])and no(i["left"])and yes(i["read"])and set(down)=={"tick","inputCount","state"}and exact_int(down["tick"])and exact_int(down["inputCount"],1)and set(up)=={"tick","inputCount","leftUp","state","keysAfter"}and exact_int(up["tick"])and exact_int(up["inputCount"],1)and yes(up["leftUp"]),"actual physical initial pointer and verified down/up injection counts")
 review_physical_state(down["state"],sx,sy,j["ownedHwnd"],pid,agg);review_physical_state(j["pressState"],sx,sy,j["ownedHwnd"],pid,agg,left=True);review_physical_state(up["state"],tx,ty,j["ownedHwnd"],pid,agg,left=True);review_physical_keys(up["keysAfter"],agg)
 must(type(j["path"])is list and len(j["path"])==12,"actual exact twelve physical motion samples")
 previous=p["tick"];px,py=sx,sy
 for n,row in enumerate(j["path"],1):
  X=round(sx+(tx-sx)*n/12);Y=round(sy+(ty-sy)*n/12)
  must(type(row)is dict and set(row)=={"x","y","pid","hwnd","tick","inputCount","left","beforeState","targetBefore","afterState"}and exact_int(row["x"],X)and exact_int(row["y"],Y)and exact_int(row["pid"],pid)and exact_int(row["hwnd"],j["ownedHwnd"])and exact_int(row["tick"])and row["tick"]>=previous and exact_int(row["inputCount"],1)and yes(row["left"])and f["left"]<=X<f["right"]and f["top"]<=Y<f["bottom"],"actual ordered exact owned physical held mouse path")
  review_physical_state(row["beforeState"],px,py,j["ownedHwnd"],pid,agg,left=True);native_hit(row["targetBefore"],X,Y);review_physical_state(row["afterState"],X,Y,j["ownedHwnd"],pid,agg,left=True)
  previous=row["tick"];px,py=X,Y
 m=j["motionAttempt"];must(type(m)is dict and set(m)=={"index","x","y","before","beforeLeft","tick","inputCount","cursor","after","afterLeft","beforeState","afterState"}and exact_int(m["index"],12)and exact_int(m["x"],tx)and exact_int(m["y"],ty)and yes(m["beforeLeft"])and yes(m["afterLeft"])and exact_int(m["tick"],j["path"][-1]["tick"])and exact_int(m["inputCount"],1)and type(m["cursor"])is dict and set(m["cursor"])=={"x","y","exact"}and exact_int(m["cursor"]["x"],tx)and exact_int(m["cursor"]["y"],ty)and yes(m["cursor"]["exact"]),"actual last motion attested before/after same target")
 native_hit(m["before"],tx,ty);native_hit(m["after"],tx,ty);update_value(m["beforeState"],j["path"][-1]["beforeState"],agg);update_value(m["afterState"],j["path"][-1]["afterState"],agg)
 def event(k):
  rows=[e for e in tr if e["kind"]=="review-import-"+k and e["value"].get("stage")=="drop-review"];must(len(rows)==1 and exact_int(rows[0]["tick"]),"actual unique same drag stage "+k);return rows[0]["tick"]
 must(0<event("armed")<=c["tick"]<=i["tick"]<=down["tick"]<=p["tick"]<=j["path"][0]["tick"]<=event("drag-started")<=s["tick"]<=up["tick"]<=event("root-drop")<=event("drop-classified")<=event("end")and j["path"][-1]["tick"]<=up["tick"],"actual physical input to native source→production drop causal order")
 return True
def check_reviewed_import(root,case,pid,initial,ready,post,agg):
 mode=ready["mode"];steps=REVIEW_MODES[mode];prefix="review" if mode=="reviewed-profile-import-undo"else"direct"
 q=agg.read(root,"review-import-checks.json");rows=q["rows"]
 agg.must(set(q)=={"mode","rows"}and q["mode"]==mode and type(rows)is list and len(rows)==len(steps),"actual complete reviewed interaction roster")
 agg.eq(agg.read(root,"app-review-import-armed.json"),{"mode":mode,"stages":[s for s,_ in steps]},"actual app-armed exact stage roster")
 prior=ready;total=0;states=[];ipc={"viewport-ready.ack":b"viewport-ready"};tr=agg.trace(root,"typed-refresh-native-trace.jsonl")
 for i,((stage,action),r)in enumerate(zip(steps,rows),1):
  sig=f"{prefix}-{i}-{stage}"
  agg.must(set(r)=={"stage","sig","ordinal","action","decision","held","escape","draft","preDraft","shot","extra","hold"}and r["stage"]==stage and r["sig"]==sig and agg.int_is(r["ordinal"])and r["ordinal"]==i and type(r["action"])is dict and r["action"],"actual exact driver action ledger")
  a=agg.read(root,"app-"+sig+"-armed.json");b=agg.read(root,"app-"+sig+".json")
  da=review_state(a,stage,action,i,total,0,agg);total+=len(REVIEW_HTTP.get(stage,()));db=review_state(b,stage,action,i,total,1,agg,stage=="ack-hold")
  review_stage_state(stage,a,b,prior,ready,agg);states.append((da,db));prior=b
  for suffix,value in (("request",sig),("done",sig+"-done"),("ack",sig+"-captured")):ipc[sig+"."+suffix]=value.encode("ascii")
  if stage in REVIEW_INJECT:
   ipc[sig+".inject"]=(sig+"-inject").encode("ascii")
   agg.eq(agg.read(root,"app-"+sig+"-injected.json"),{"stage":stage,"actual":True},"actual reviewed interleaving receipt")
  if stage in REVIEW_CHOICES:
   name="QA File"if stage=="file-change"else"QA Bad"if stage=="move-bad"else"QA Good"
   v=check_review_capture(root,r["decision"],stage,pid,da[name],db[name]if stage in REVIEW_WRITES else None,agg)
   if stage in ("decline","url-decline"):agg.eq(len(v["after"]["nodes"]),3,"actual review adds extra node")
   if stage in ("url-stale","drop-review"):agg.eq(len(v["after"]["nodes"]),2,"actual review restores prior set but not saved")
  elif stage in UNDO_CHOICES:review_undo_capture(root,r["decision"],stage,pid,da["QA Good"],agg)
  else:agg.eq(r["decision"],None,"no invented reviewed modal")
  if stage in ("caller-cancel","collision-add"):
   h=r["held"];agg.must(agg.held_json_equal(h,agg.read(root,"app-review-http-held-"+stage+".json"))and h["stage"]==stage and agg.int_is(h["ordinal"])and h["ordinal"]==1 and agg.int_is(h["begin"])and h["begin"]>0 and agg.int_is(h["frequency"])and h["frequency"]>0 and agg.yes(h["callerPending"]),"actual held request identity")
   if stage=="caller-cancel":
    esc=r["escape"];agg.must(agg.int_is(esc["ownedPid"])and esc["ownedPid"]==pid and esc["ownedHwnd"]==initial["ownedHwnd"]and agg.int_is(esc["tick"])and esc["tick"]>=h["begin"],"actual owned Escape after held request");features.safe_peer(esc["focus"],pid,agg)
  else:agg.eq(r["held"],None,"no invented held request")
  if stage!="caller-cancel":agg.eq(r["escape"],None,"no unrelated Escape claim")
  # Actual precise physical result screenshots and no still-visible review window.
  def result(row,label,subject=None,status=None):
   agg.must(set(row)=={"label","peer","http","visibleModals"}and row["label"]==label and row["visibleModals"]==[],"actual no reviewed modal left open")
   peer=row["peer"];features.safe_peer(peer,pid,agg);review_screen(root,label,pid,[peer],agg)
   if subject:
    x=review_http_label(b,subject,status,agg);hr=row["http"]
    agg.must(hr["row"]["id"]=="TypedQa-"+("good"if subject=="QA Good"else"bad")and hr["row"]["type"]=="ControlType.ListItem" and hr["meta"]["type"]=="ControlType.Text"and hr["meta"]["name"]==x["Meta"] and agg.held_json_equal(peer,hr["meta"])and agg.canonical_review_text(hr["help"])==agg.canonical_review_text(x["accessible"]),"actual UIA safe label and accessible detail bound to row")
    features.safe_peer(hr["row"],pid,agg)
   else:agg.must(peer["id"]=="Nav1"and row["http"]is None,"actual library page result anchor")
  statuses={"http-all":206,"http-429":429,"http-503":503}
  result(r["shot"],sig+"-result","QA Good"if stage in statuses else None,statuses.get(stage))
  if stage=="http-all":result(r["extra"],sig+"-bad","QA Bad",401)
  else:agg.eq(r["extra"],None,"no invented second HTTP row")
  if stage=="ack-hold":
   agg.must(type(r["hold"])is list and [x["id"]for x in r["hold"]]==["CameraQaUrl","ReviewQaUrlImport","TypedQaList"],"actual required representative held controls")
   for p in r["hold"]:
    agg.must(agg.no(p["enabled"]),"actual disabled control in held library");agg.held_viewport_proof(p,pid,True,initial)
    shot,_=review_screen(root,"review-hold-"+p["id"],pid,[p],agg);agg.held_screenshot_proof(shot,p,pid,True,initial)
  else:agg.eq(r["hold"],None,"no false hold")
  if stage=="drop-review":
   drag=r["action"];agg.must(agg.yes(drag["actualPhysicalDrag"])and drag["ownedHwnd"]==initial["ownedHwnd"]and len(drag["path"])==12 and drag["source"]["id"]=="ReviewQaDragSource"and drag["target"]["id"]=="Nav1","actual source/target owned physical drag")
   for p in (drag["source"],drag["target"]):features.safe_peer(p,pid,agg);agg.absolute_peer(p,initial["frame"])
   for p in drag["path"]:agg.must(agg.int_is(p["pid"])and p["pid"]==pid and p["hwnd"]==initial["ownedHwnd"] and agg.int_is(p["x"])and agg.int_is(p["y"]),"actual precise owned path")
   review_drag_delivery(root,pid,initial,ready["frequency"],drag,tr,agg)
   journal=agg.read(root,'review-drag-input.json')
   ipc['review-drag-park.request']=b'review-drag-park';ipc['review-drag-park-settled.request']=b'review-drag-park-settled'
   for key in ('rootProbe','rootRecheck'):
    phase=journal[key]['phase'];ipc['review-drag-hit-'+phase+'.request']=journal[key]['request'].encode('ascii')
  if stage=="move-bad":
   ac=r["action"];agg.must(ac["value"]=="https://refresh-qa.invalid/moved"and len(ac["peers"])==3 and ac["peers"][0]["id"]=="ReviewQaEditDialog"and ac["peers"][1]["id"]=="ReviewQaEditUrl"and ac["peers"][2]["name"]=="Save","actual source edit modal and exact synthetic new URL")
   review_screen(root,"direct-move-edit",pid,ac["peers"],agg)
  if action=="paste":
   ac=r["action"];agg.must(ac["ownedHwnd"]==initial["ownedHwnd"]and agg.int_is(ac["startTick"])and agg.int_is(ac["endTick"])and ac["startTick"]<=ac["endTick"]and ac["peer"]["id"]=="TypedQaList","actual owned Ctrl+V scope")
   reviewed_direct_paste_proof(root,pid,a,b,ac,tr,agg)
  if stage in ("undo-protected","undo-stale"):
   d=r["draft"];agg.must(agg.yes(d["selected"])and d["peer"]["id"]==("ReviewQaExtra"if stage=="undo-protected"else"ReviewQaFixedMain")and d["owner"]["id"]=="TypedQaQuickNodes"and agg.held_identity(d["owner"],d["postOwner"],pid),"actual draft selection owned")
  if stage=="drop-review":agg.must(type(r["preDraft"])is list and len(r["preDraft"])==2 and r["preDraft"][0]["selected"]["name"]=="QA Good"and agg.yes(r["preDraft"][1]["selected"]),"actual prior fixed draft restored through controls")
  elif stage=="collision-add":agg.must(type(r["preDraft"])is list and len(r["preDraft"])==1 and r["preDraft"][0]["selected"]["name"]=="QA File"and r["draft"]["selected"]["name"]=="QA Good"and agg.no(r["draft"]["alreadySelected"]),"actual newer choice during held remote")
  else:agg.eq(r["preDraft"],None,"no unrelated draft preparation")
  if action=="refresh":
   operation=agg.read(root,"app-operation-"+str(i)+".json")
   agg.must(operation["mode"]==mode and agg.int_is(operation["operation"])and operation["operation"]==i,"actual distinct existing refresh result")
   agg.eq(agg.hashmap(operation),agg.hashmap(b),"actual original refresh receipt and stage same durability")
   review_same(review_profile_map(operation,"durable",agg),db,agg)
 agg.eq(agg.read(root,"app-review-import-complete.json"),{"mode":mode,"requests":total,"forbidden":0,"traceFailures":0,"stages":len(steps)},"actual completed exact closed reviewed stage counts")
 for k in ("subscriptions.bin","app-routes.bin"):agg.eq(post["hashes"][k],agg.hashmap(prior)[k],"actual normal close sealed predecessor data")
 review_trace(tr,mode,states,rows,agg)
 agg.check_ipc_signals(root,ipc)
 return {"mode":mode,"actualStages":len(steps),"closedRequests":total,"physicalNativeRequired":True,"closedPickerClipboard":True,"noActual60sTimerClaim":True,"noPrivateVaultExport":True}

REVIEW_MESSAGES={'undo-protected': 'Before undoing, change the default exit, app rules or proxy chain that use nodes introduced in this update.', 'undo-stale': 'The subscription changed during review. Load it again.', 'undo-restore': 'Previous profile restored.', 'ack-hold': 'The profile update was saved, but the list did not fully refresh. Exit and reopen Weave; do not import it again.', 'url-stale': 'The subscription changed during review. Load it again.', 'url-unchanged': 'The source is unchanged. The existing profile and current exit were preserved.', 'url-decline': 'Replacement canceled. The existing profile and current exit are unchanged.', 'url-confirm': 'Profile updated after review. Reconnect to apply it; the last update can be undone.', 'caller-cancel': 'Subscription refresh was cancelled. 0 saves were confirmed; refreshes without a result were not counted as failures.', 'http-all': 'Updated 0 · Unchanged 0 · Skipped 0 · Failed 2', 'http-429': 'Updated 0 · Unchanged 0 · Skipped 0 · Failed 1', 'http-503': 'Updated 0 · Unchanged 0 · Skipped 0 · Failed 1', 'too-large': 'Updated 0 · Unchanged 0 · Skipped 0 · Failed 1', 'deadline': 'Updated 0 · Unchanged 0 · Skipped 0 · Failed 1', 'decline': 'Updated 0 · Unchanged 0 · Skipped 1 · Failed 0', 'approve': 'Updated 1 · Unchanged 0 · Skipped 0 · Failed 0'}
REVIEW_FILE_BYTES={'file-add': 72, 'file-change': 72}

REVIEW_REOPEN_CASE="typed-reviewed-profile-reopen-zh-compact"
REVIEW_REOPEN_SOURCE="typed-reviewed-profile-import-undo-en-wide"
REVIEW_REOPEN_MODE="reviewed-profile-reopen"
REVIEW_REOPEN_MSG="本次运行没有可撤销的订阅更新"
REVIEW_REOPEN_ROUTE="固定节点：fixed-main / QA Good"
def review_reopen_predecessor(proof,source,closed,original,ready,agg):
 # Exact independent parent receipt checks use already sealed actual bytes,
 # prior owned Job drain and the exact same completed source directory.
 agg.must(set(proof)=={"sourceCase","sourceMode","targetCase","normalDrainVerified","postCloseSHA256","appFinalSHA256","driverSHA256"}and
   proof["sourceCase"]==REVIEW_REOPEN_SOURCE and proof["sourceMode"]=="reviewed-profile-import-undo"and proof["targetCase"]==REVIEW_REOPEN_CASE and agg.yes(proof["normalDrainVerified"]),"actual exact reviewed predecessor identity, not arbitrary file")
 agg.must(closed["caseName"]==REVIEW_REOPEN_SOURCE and closed["mode"]==proof["sourceMode"]and agg.yes(closed["drained"])and agg.yes(closed["synthetic"])and agg.yes(closed["actualJobDrain"])and set(closed["hashes"])==set(agg.FILES) and all(features.hash64(x)for x in closed["hashes"].values()),"actual prior normal closed hash proof")
 agg.must(source["stage"]=="ack-hold"and agg.int_is(source["ordinal"])and source["ordinal"]==13 and agg.no(source["view"]["usable"])and agg.yes(source["view"]["requiresReopen"]),"actual acknowledged replacement and prior publication hold")
 for n in ("subscriptions.bin","app-routes.bin"):agg.eq(closed["hashes"][n],agg.hashmap(source)[n],"actual prior last acknowledged vault/rule digest")
 agg.eq(agg.hashmap(ready),closed["hashes"],"fresh reopened exact three post-drain encrypted pins")
 d=review_profile_map(source,"durable",agg);o=review_profile_map(original,"durable",agg);r=review_profile_map(ready,"durable",agg);pub=review_profile_map(source,"view",agg)
 review_same(d,r,agg);review_same(pub,o,agg)
 agg.must(set(d)=={"QA Good","QA Bad","QA Local"}and len(d["QA Good"]["nodes"])==3 and len(o["QA Good"]["nodes"])==2 and d["QA Good"]["nodes"][:2]==o["QA Good"]["nodes"]and d["QA Good"]["Id"]==o["QA Good"]["Id"]and d["QA Good"]["providerSha256"]!=o["QA Good"]["providerSha256"]and d["QA Good"]["payloadSha256"]!=o["QA Good"]["payloadSha256"],"actual fresh recovered committed three-node provider, not old held UI")
 for name in ("QA Bad","QA Local"):agg.eq(review_identity(d[name],agg),review_identity(o[name],agg),"actual unrelated predecessor providers untouched")
 agg.eq(ready["durable"]["preferences"],source["durable"]["preferences"],"actual decoded prior stable fixed/chain preferences")
 agg.eq(ready["durable"]["routes"],source["durable"]["routes"],"actual decoded prior pinned route")
 return d
def review_reopen_state(p,ready,d,agg,page=None):
 v=p["view"];agg.must(p["mode"]==REVIEW_REOPEN_MODE and v["locale"]=="zh"and v["layout"]=="compact"and v["theme"]=="Dark" and all(agg.finite_coord(v[k])for k in ("clientWidthDip","clientHeightDip","compactThresholdDip"))and 0<v["clientWidthDip"]<720 and v["clientHeightDip"]>0 and v["compactThresholdDip"]==720 and agg.no(v["busy"])and agg.yes(v["usable"])and agg.no(v["requiresReopen"]),"actual fresh compact restored library state")
 for k in ("requests","forbidden","traceFailures"):features.trueint(v[k],0,agg,"no fresh network or unsafe work")
 agg.eq(agg.hashmap(p),agg.hashmap(ready),"actual no writing during fresh read-only inspection")
 review_same(review_profile_map(p,"durable",agg),d,agg);review_same(review_profile_map(p,"view",agg),d,agg)
 agg.eq(p["durable"]["preferences"],ready["durable"]["preferences"],"no changes to decoded preferences during read-only")
 agg.eq(p["durable"]["routes"],ready["durable"]["routes"],"no changes to decoded rules during read-only")
 prefs=agg.pref_semantics(p);good=d["QA Good"]
 for a,k in (("selected","subscriptionId"),("fixedNode","nodeId"),("chainSubscription","chainSubscriptionId"),("chainNode","chainNodeId")):agg.eq(v[a],prefs[k],"actual reopened visible "+a)
 for k in ("subscriptionsEnabled","refreshAllEnabled","libraryToolsEnabled","connectEnabled","selectedListEnabled","importPanelEnabled","routesPanelEnabled"):agg.must(agg.yes(v["writeControls"][k]),"actual earlier hold released: "+k)
 agg.eq(v["missingFixedNode"],None,"actual valid retained fixed choice")
 if page is not None:
  agg.must(p["page"]==page and p["undoId"] is None and agg.yes(p["chainOn"]),"actual read-only reopened stage, volatile undo absent")
  rows=p["rowsHttp"];agg.must(type(rows)is list and len(rows)==3 and {x["Name"]for x in rows}==set(d),"actual exact all three prior report subjects")
  for x in rows:
   rec=d[x["Name"]];agg.must(x["Id"]==rec["Id"]and x["help"] is None and x["accessible"]=="" and type(x["Meta"])is str and len(x["Meta"].split(" · "))==2 and x["Meta"].startswith(str(len(rec["nodes"]))+" · "),"actual no transient error, success or old retry detail after fresh process")
 return v
def review_reopen_trace(tr,route,agg):
 kinds=("initial-system-proxy-recover-skipped","runtime-recovery-skipped","review-reopen-undo-empty","review-reopen-route-observed","disconnect-system-proxy-recover-skipped","closed-http-handler")
 allowed=set(kinds)|{"ambient-network-check-suppressed"}
 agg.must(type(tr)is list and all(type(e)is dict and set(e)=={"kind","tick","operation","value"}and e["kind"]in allowed and agg.int_is(e["operation"])and e["operation"]==0 and agg.int_is(e["tick"])and e["tick"]>0 for e in tr),"actual fresh owned trace, no reseed/request/action")
 seq=[e for e in tr if e["kind"]!="ambient-network-check-suppressed"]
 agg.eq(tuple(e["kind"]for e in seq),kinds,"actual exact fresh ordinary lifecycle and real read-only handler order")
 agg.must(all(seq[i]["value"]is None for i in (0,1,4,5)) and all(e["value"]is None for e in tr if e["kind"]=="ambient-network-check-suppressed"),"actual no other payloads")
 agg.must(agg.held_json_equal(seq[2]["value"],{"actual":True,"undoId":None,"message":REVIEW_REOPEN_MSG})and agg.held_json_equal(seq[3]["value"],route),"actual exact no-entry Undo handler and route observation")
def review_reopen_combo(combo,selection,pid,expected,agg):
 features.safe_peer(combo,pid,agg)
 p=selection["peer"]
 agg.must(combo["type"]=="ControlType.ComboBox"and agg.yes(combo["enabled"])and set(selection)=={"peer","selectionContainer","selected"}and selection["selectionContainer"]==combo["runtimeId"]and agg.yes(selection["selected"])and agg.int_is(p["pid"])and p["pid"]==pid and p["name"]==expected and p["type"]=="ControlType.ListItem"and type(p["runtimeId"])is str and p["runtimeId"] and p["runtimeId"]!=combo["runtimeId"],"actual selection item provider bound to exact combo, selected peer need not be independently visible while collapsed")
def check_reviewed_reopen(root,case,pid,agg):
 agg.eq(case,REVIEW_REOPEN_CASE,"exact reviewed fresh native case")
 source_root=root.parent/REVIEW_REOPEN_SOURCE
 proof=agg.read(root,"reopen-parent-proof.json")
 files={"postCloseSHA256":source_root/"post-close-durable-hashes.json","appFinalSHA256":source_root/"app-process-final.json","driverSHA256":root.parent/(REVIEW_REOPEN_SOURCE+"-driver.owned-process.json")}
 for k,f in files.items():agg.eq(proof[k],agg.digest(agg.safe_file(f.parent,f.name)),"actual exact protected predecessor proof bytes")
 agg.jobproof(agg.read(source_root,"app-process-final.json"),agg.read(root.parent,REVIEW_REOPEN_SOURCE+"-driver.owned-process.json"))
 source=agg.read(source_root,"app-review-13-ack-hold.json");origin=agg.read(source_root,"app-ready.json");prior=agg.read(source_root,"post-close-durable-hashes.json")
 ready=agg.read(root,"app-ready.json");d=review_reopen_predecessor(proof,source,prior,origin,ready,agg)
 review_reopen_state(ready,ready,d,agg)
 initial=agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 q=agg.read(root,"review-reopen-checks.json");agg.must(set(q)=={"mode","predecessorHashes","profiles","nodes","undo","toast","clear","exitPeer","exitSelection","fixedPeer","fixedOwner","fixedSelectionContainer","fixedSelected","chainButton","chainPeers","chainEnabled","entrySelection","nodeSelection","routePeer","complete"}and q["mode"]==REVIEW_REOPEN_MODE and agg.yes(q["fixedSelected"])and agg.yes(q["chainEnabled"]),"actual exact new read-only UIA ledger")
 agg.eq(q["predecessorHashes"],prior["hashes"],"driver same exact prior encrypted hash pins")
 armed=agg.read(root,"app-review-reopen-armed.json");undo=agg.read(root,"app-review-reopen-undo.json");route=agg.read(root,"app-review-reopen-route.json")
 review_reopen_state(armed,ready,d,agg,"1");uv=review_reopen_state(undo,ready,d,agg,"1");review_reopen_state(route["state"],ready,d,agg,"2")
 agg.eq(uv["message"],REVIEW_REOPEN_MSG,"actual previous-process Undo unavailable")
 # Exact visible row + visible name/accessibility on each old profile and
 # each current Good node, no reuse of one peer for multiple identities.
 seen=set()
 def peer(p,text=None,aid=None,kind=None):
  features.safe_peer(p,pid,agg,aid);agg.must(agg.yes(p["enabled"])and (text is None or p["name"]==text)and (kind is None or p["type"]==kind),"actual readable reopened peer")
 def row(r,label,aid,name,meta=None):
  agg.must(set(r)=={"row","name","meta","label"}and r["label"]==label,"actual exact row capture")
  p=r["row"];n=r["name"];peer(p,aid=aid,kind="ControlType.ListItem");peer(n,name,kind="ControlType.Text")
  ids={p["runtimeId"],n["runtimeId"]};agg.must(len(ids)==2 and not(ids&seen),"actual distinct row and name identities");seen.update(ids)
  agg.held_viewport_proof(p,pid,True,initial);shot,frame=review_screen(root,label,pid,[p],agg);agg.held_screenshot_proof(shot,p,pid,True,initial)
  agg.absolute_peer(n,frame);review_inside(n,p,agg)
  if meta is not None:
   m=r["meta"];z=m["peer"];peer(z,meta,kind="ControlType.Text");agg.must(m["help"]==""and z["runtimeId"]not in seen,"actual fresh row no transient HTTP tooltip");seen.add(z["runtimeId"]);agg.absolute_peer(z,frame);review_inside(z,p,agg)
  else:agg.eq(r["meta"],None,"no fabricated node HTTP report")
 profiles=q["profiles"];nodes=q["nodes"];agg.must(type(profiles)is list and len(profiles)==3 and type(nodes)is list and len(nodes)==3,"actual all six precise rows")
 for row0,tag in zip(profiles,("bad","local","good")):
  name="QA "+tag.capitalize();m=next(x["Meta"]for x in armed["rowsHttp"]if x["Name"]==name)
  row(row0,"review-reopen-profile"+("-"+tag if tag!="good"else""),"TypedQa-"+tag,name,m)
 for r,name,tag in zip(nodes,("fixed-main","fixed-chain","extra-node"),("main","chain","extra")):row(r,"review-reopen-node-"+tag,"TypedQa-node-"+name,name)
 peer(q["undo"],"撤销刷新","ReviewQaUndo","ControlType.MenuItem")
 toast=q["toast"];clear=q["clear"];agg.must(set(toast)=={"label","before","after"}and toast["label"]=="review-reopen-undo","actual exact empty undo feedback capture")
 for x in (toast["before"],toast["after"],clear["before"],clear["after"]):agg.observer_toast_snapshot(x,pid,initial)
 b,a=toast["before"],toast["after"]
 agg.must(len(b["messages"])==1 and agg.held_json_equal(b["messages"],a["messages"])and b["messages"][0]["name"]==REVIEW_REOPEN_MSG and b["elapsedMilliseconds"]<=a["elapsedMilliseconds"],"actual stable visible truthful empty Undo status")
 review_screen(root,toast["label"],pid,b["messages"],agg)
 agg.must(clear["expected"]==REVIEW_REOPEN_MSG and agg.observer_toast_clear(clear["after"])and 0<=clear["before"]["elapsedMilliseconds"]<=clear["after"]["elapsedMilliseconds"]<=2300,"actual bounded previous status dismissal")
 if clear["action"]=="AlreadyClear":agg.must(agg.observer_toast_clear(clear["before"]),"actual previous feedback gone")
 else:
  agg.must(clear["action"]in ("InvokeDismiss","WaitClear")and len(clear["before"]["messages"])==1 and clear["before"]["messages"][0]["name"]==REVIEW_REOPEN_MSG,"actual prior same owned status")
  if clear["action"]=="InvokeDismiss":agg.must(len(clear["before"]["dismiss"])==1 and clear["before"]["dismiss"][0]["name"]=="关闭提示"and agg.yes(clear["before"]["dismiss"][0]["enabled"])and agg.no(clear["before"]["dismiss"][0]["offscreen"]),"actual owned close of status only")
 for k,aid,label in (("exitPeer","TypedQaExitSubscription","review-reopen-exit"),("fixedPeer","ReviewQaFixedMain","review-reopen-fixed"),("routePeer","RouteQaTargetLabel","review-reopen-route")):
  z=q[k];peer(z,aid=aid);agg.held_viewport_proof(z,pid,True,initial);shot,_=review_screen(root,label,pid,[z],agg);agg.held_screenshot_proof(shot,z,pid,True,initial)
 review_reopen_combo(q["exitPeer"],q["exitSelection"],pid,"QA Good",agg)
 peer(q["fixedOwner"],aid="TypedQaQuickNodes")
 agg.must(q["fixedPeer"]["type"]=="ControlType.ListItem"and q["fixedPeer"]["runtimeId"]!=q["fixedOwner"]["runtimeId"] and q["fixedSelectionContainer"]==q["fixedOwner"]["runtimeId"],"actual distinct owned current fixed node selection container")
 # Chain flyout may use selected item accessibility offscreen; the actual
 # visible combo controls and current SelectionPattern are separately bound.
 peer(q["chainButton"],"链式代理","FeatureChainFlyout","ControlType.Button")
 cp=q["chainPeers"];agg.must(type(cp)is list and len(cp)==3 and len({p["runtimeId"]for p in cp})==3 and [p["id"]for p in cp]==["TypedQaChain","TypedQaChainSubscription","TypedQaChainNode"],"actual entry-chain toggle and combo peers")
 for p in cp:peer(p)
 agg.must(cp[0]["type"]in ("ControlType.Button","ControlType.CheckBox"),"actual entry chain TogglePattern control")
 review_reopen_combo(cp[1],q["entrySelection"],pid,"QA Good",agg);review_reopen_combo(cp[2],q["nodeSelection"],pid,"fixed-chain",agg)
 review_screen(root,"review-reopen-chain",pid,cp,agg)
 label={"rowProcess":"fixture.exe","text":REVIEW_REOPEN_ROUTE,"tooltip":REVIEW_REOPEN_ROUTE,"actualRow":True,"locale":"zh"}
 agg.must(agg.held_json_equal(route["label"],label)and q["routePeer"]["name"]==REVIEW_REOPEN_ROUTE and q["routePeer"]["type"]=="ControlType.Text","actual restored rule and stable full bound tooltip")
 done=agg.read(root,"app-review-reopen-complete.json");agg.must(agg.held_json_equal(q["complete"],done)and agg.held_json_equal(done,{"mode":REVIEW_REOPEN_MODE,"requests":0,"forbidden":0,"traceFailures":0,"undoAbsent":True}),"fresh completed inspection only")
 post=agg.read(root,"post-close-durable-hashes.json");agg.must(post["caseName"]==case and post["mode"]==REVIEW_REOPEN_MODE and agg.yes(post["synthetic"])and agg.yes(post["drained"])and agg.yes(post["actualJobDrain"])and set(post["hashes"])==set(agg.FILES)and all(features.hash64(x)for x in post["hashes"].values()),"actual reviewed fresh normal close proof")
 for n in ("subscriptions.bin","app-routes.bin"):agg.eq(post["hashes"][n],prior["hashes"][n],"actual reopened read-only vault/rules unchanged after actual normal close")
 review_reopen_trace(agg.trace(root,"typed-refresh-native-trace.jsonl"),route["label"],agg)
 agg.check_ipc_signals(root,{"viewport-ready.ack":b"viewport-ready","review-reopen-undo.request":b"review-reopen-undo","review-reopen-undo.ack":b"review-reopen-undo-captured","review-reopen-route.request":b"review-reopen-route","review-reopen-route.ack":b"review-reopen-route-captured"})
 return {"mode":REVIEW_REOPEN_MODE,"actualPriorJobDrain":True,"actualFreshRecovered":True,"actualUndoVolatile":True,"actualClosedRequests":0,"onlyHashProofNoVaultExport":True}

NODE_QA_RANK={'filtered': {'rows': [{'ControllerIdentity': 'fixed-main', 'Name': 'fixed-main', 'Protocol': 'http', 'MedianLatencyMs': 30, 'P95LatencyMs': 40, 'JitterMs': 15, 'FailedProbePercent': 0, 'SuccessfulSamples': 3, 'TotalSamples': 3, 'StabilityScore': 95}, {'ControllerIdentity': 'fixed-chain', 'Name': 'fixed-chain', 'Protocol': 'http', 'MedianLatencyMs': None, 'P95LatencyMs': None, 'JitterMs': None, 'FailedProbePercent': 100, 'SuccessfulSamples': 0, 'TotalSamples': 3, 'StabilityScore': None}], 'rowText': ['1. fixed-main (http)\n中位数 30 ms · P95 40 ms · 抖动 15 ms\n失败尝试 0 / 3 (0%) · 稳定性 95', '2. fixed-chain (http)\n中位数 — · P95 — · 抖动 —\n失败尝试 3 / 3 (100%) · 稳定性 —'], 'context': ['订阅：QA Good · 2 个节点', '每个节点 3 次 HTTPS 延迟测试；失败尝试不是丢包率。延迟和抖动只统计成功的响应，排行不是实时网络质量或吞吐量。', '筛选时的 2 / 3 个节点；此排行不代表整个订阅。']}, 'full': {'rows': [{'ControllerIdentity': 'fixed-main', 'Name': 'fixed-main', 'Protocol': 'http', 'MedianLatencyMs': 30, 'P95LatencyMs': 40, 'JitterMs': 10, 'FailedProbePercent': 0, 'SuccessfulSamples': 3, 'TotalSamples': 3, 'StabilityScore': 96}, {'ControllerIdentity': 'other-node', 'Name': 'other-node', 'Protocol': 'http', 'MedianLatencyMs': 100, 'P95LatencyMs': 110, 'JitterMs': 10, 'FailedProbePercent': 0, 'SuccessfulSamples': 3, 'TotalSamples': 3, 'StabilityScore': 90}, {'ControllerIdentity': 'fixed-chain', 'Name': 'fixed-chain', 'Protocol': 'http', 'MedianLatencyMs': None, 'P95LatencyMs': None, 'JitterMs': None, 'FailedProbePercent': 100, 'SuccessfulSamples': 0, 'TotalSamples': 3, 'StabilityScore': None}], 'rowText': ['1. fixed-main (http)\n中位数 30 ms · P95 40 ms · 抖动 10 ms\n失败尝试 0 / 3 (0%) · 稳定性 96', '2. other-node (http)\n中位数 100 ms · P95 110 ms · 抖动 10 ms\n失败尝试 0 / 3 (0%) · 稳定性 90', '3. fixed-chain (http)\n中位数 — · P95 — · 抖动 —\n失败尝试 3 / 3 (100%) · 稳定性 —'], 'context': ['订阅：QA Good · 3 个节点', '每个节点 3 次 HTTPS 延迟测试；失败尝试不是丢包率。延迟和抖动只统计成功的响应，排行不是实时网络质量或吞吐量。']}}

NODE_QA_STEPS={
 "node-quality-selection":(("filtered","probe","fixed-"),("filtered-report","report","other-node"),("cancel","probe","fixed-main"),("stale-worker","probe","fixed-"),("full","probe",""),("full-report-retire","report",""),("invalid","probe","bad-base")),
 "node-selection-intent":(("passive","selection",""),("right-copy","selection",""),("range","selection",""),("click","selection",""),("enter","selection",""),("menu-aba","selection",""))
}
NODE_QA_RETIRED="排行所属的网络、连接或订阅已变化。旧结果已清除；关闭后重新测速。"
NODE_QA_BAD="订阅节点标识不唯一，无法安全测速。"
NODE_QA_CONFIG="默认代理出口："
NODE_QA_INJECT={"filtered","stale-worker","full-report-retire","menu-aba"}
NODE_QA_TRIAL={"filtered":{"fixed-main":3,"fixed-chain":3},"cancel":{"fixed-main":1},"stale-worker":{"fixed-main":1,"fixed-chain":1},"full":{"fixed-main":3,"fixed-chain":3,"other-node":3}}
def node_qa_profiles(p,area,agg):
 rows=p[area]["records"if area=="durable"else"rows"]
 agg.must(type(rows)is list and len(rows)==3 and {r["Name"]for r in rows}=={"QA Bad","QA Good","QA Local"}and len({r["Id"]for r in rows})==3,"actual exact isolated quality profile roster")
 d={r["Name"]:r for r in rows}
 for k,names in (("QA Good",["fixed-main","fixed-chain","other-node"]),("QA Bad",["bad-base","bad-other"]),("QA Local",["local-base"])):
  r=d[k];agg.must(type(r["Id"])is str and r["Id"] and all(features.hash64(r[x])for x in ("providerSha256","payloadSha256")) and type(r["updatedUtc"])is str,"actual safe quality record pins")
  agg.eq([n["Name"]for n in r["nodes"]],names,"actual exact quality fixture nodes")
  ids=[n["Id"]for n in r["nodes"]];agg.must(all(type(x)is str and x for x in ids)and len(set(ids))==(1 if k=="QA Bad"else len(ids)),"actual deliberate duplicate ONLY Bad catalog")
 return d
def node_qa_same(p,ready,agg):
 h=agg.hashmap(p);agg.eq(h,agg.hashmap(ready),"actual no vault/rules/settings writes during node inspection")
 d=node_qa_profiles(p,"durable",agg);view=node_qa_profiles(p,"view",agg);orig=node_qa_profiles(ready,"durable",agg)
 for k in d:
  agg.eq(agg.durable_identity(d[k]),agg.durable_identity(orig[k]),"actual original persisted profile untouched")
  agg.eq(agg.durable_identity(view[k]),agg.durable_identity(d[k]),"actual current exact published provider and node identities")
 good=d["QA Good"]
 agg.eq(p["durable"]["routes"],[{"ProcessName":"fixture.exe","DisplayName":"Fixture","Kind":1,"SubscriptionId":good["Id"],"NodeId":good["nodes"][0]["Id"]}],"actual original fixed rule unchanged")
 agg.eq(p["durable"]["preferences"],ready["durable"]["preferences"],"actual unchanged saved preferences until normal close")
 v=p["view"];agg.must(v["locale"]=="zh"and v["layout"]=="compact"and v["theme"]=="Dark"and all(agg.finite_coord(v[k])for k in ("clientWidthDip","clientHeightDip","compactThresholdDip"))and 0<v["clientWidthDip"]<720 and v["clientHeightDip"]>0 and v["compactThresholdDip"]==720 and agg.yes(v["usable"])and agg.no(v["requiresReopen"])and agg.no(v["busy"]),"actual compact usable closed fixture")
 for k in ("requests","forbidden","traceFailures"):features.trueint(v[k],0,agg,"no nonfixture network")
 return d
def node_qa_report(r,mode,good,endpoint,revision,agg):
 import re
 agg.must(set(r)=={"id","endpoint","profile","name","revision","catalog","filtered","rows","context","rowText"}and agg.int_is(r["id"])and r["id"]>0 and agg.int_is(r["endpoint"])and r["endpoint"]==endpoint and agg.int_is(r["revision"])and r["revision"]==revision and r["profile"]==good["Id"]and r["name"]=="QA Good"and agg.int_is(r["catalog"])and r["catalog"]==3 and r["filtered"]is (mode=="filtered"),"actual immutable exact report owner and denominator")
 expected=NODE_QA_RANK[mode];rows=[]
 for x in expected["rows"]:rows.append(dict(x,ControllerIdentity="weave-"+good["Id"]+"::"+x["ControllerIdentity"]))
 agg.must(agg.held_json_equal(r["rows"],rows)and agg.held_json_equal(r["rowText"],expected["rowText"]),"actual exact Core median/P95/jitter/failure-attempt/score rows, never packet loss")
 lines=agg.canonical_review_text(r["context"]).splitlines()
 agg.must(len(lines)==len(expected["context"])+1 and re.fullmatch(r"完整测速快照：\d{4}-\d\d-\d\d \d\d:\d\d:\d\d [+-]\d\d:\d\d",lines[1]) is not None and [lines[0],*lines[2:]]==expected["context"],"actual exact report scope and honest non-real-time meaning")
def node_qa_history(p,d,agg):
 h=p["history"];agg.must(type(h)is list and len(h)==3 and {x["Name"]for x in h}==set(d),"actual all profile histories")
 out={}
 for r in h:
  expected=d[r["Name"]];agg.must(r["Id"]==expected["Id"]and len(r["nodes"])==len(expected["nodes"]),"actual history belongs to exact profile")
  samples={}
  for node,w in zip(r["nodes"],expected["nodes"]):
   agg.must(node["Id"]==w["Id"]and node["RawName"]==w["Name"]and type(node["samples"])is list and len(node["samples"])<=12 and all(x is None or agg.int_is(x) and 1<=x<=10000 for x in node["samples"]),"actual valid scoped history samples")
   samples[node["RawName"]]=node["samples"]
  out[r["Name"]]=samples
 return out
def node_qa_state(p,ready,stage,ordinal,agg):
 d=node_qa_same(p,ready,agg)
 agg.must(p["stage"]==stage and agg.int_is(p["ordinal"])and p["ordinal"]==ordinal and agg.int_is(p["endpoint"])and p["endpoint"]>=0 and agg.int_is(p["revision"])and p["revision"]>=0 and agg.no(p["busy"])and agg.no(p["reportOpen"])and agg.flag(p["reportEnabled"])and agg.flag(p["stopEnabled"])and agg.no(p["stopEnabled"])and agg.yes(p["allEnabled"])and agg.flag(p["progressVisible"])and p["progressVisible"] is bool(p["progress"])and type(p["query"])is str and p["region"]=="*","actual settled stage and progress/stop/region state")
 agg.must(type(p["visible"])is list and type(p["selectedRows"])is list and len(set(p["selectedRows"]))==len(p["selectedRows"]) and set(p["selectedRows"])<={r["Id"]for r in d.values()},"actual finite management selection")
 matching=next((r for r in d.values()if r["Id"]==p["selectedProfile"]),None);agg.must(matching is not None,"actual shown exact profile")
 known={x["Name"]:x["Id"]for x in matching["nodes"]}
 agg.must(all(known.get(x["RawName"])==x["Id"]for x in p["visible"])and len({x["RawName"]for x in p["visible"]})==len(p["visible"]),"actual visible unique raw names and exact stable IDs")
 agg.eq({x["RawName"]for x in p["visible"]},{x for x in known if p["query"]in x},"actual exact current filter expression")
 counts=p["counts"];agg.must(set(counts)=={"started","runs","ended","modalOpens","modalCloses","attempts"}and type(counts["attempts"])is dict and all(agg.int_is(counts[k])and 0<=counts[k]<=1 for k in ("started","runs","ended","modalOpens","modalCloses"))and all(agg.int_is(x)and 0<x<=3 for x in counts["attempts"].values()),"actual bounded run/modal/attempt counters")
 h=node_qa_history(p,d,agg)
 return d,h
def node_qa_stage(stage,action,b,previous,ready,agg):
 d,h=node_qa_state(b,ready,stage,b["ordinal"],agg);good=d["QA Good"];bad=d["QA Bad"]
 counts=b["counts"]
 want={"started":1 if action=="probe"else 0,"runs":1 if action=="probe"and stage!="invalid"else 0,"ended":1 if action=="probe"else 0,"modalOpens":1 if action=="report"else 0,"modalCloses":1 if action=="report"else 0,"attempts":NODE_QA_TRIAL.get(stage,{})}
 agg.must(agg.held_json_equal(counts,want),"actual complete run/blocked duplicate/modal/owned worker roster")
 # Each complete run records only its fully acknowledged rounds, not a
 # cancelled subset or an old-generation worker.
 filtered={"fixed-main":[20,40,30],"fixed-chain":[None,None,None],"other-node":[]}
 full={"fixed-main":[20,40,30,40,30,20],"fixed-chain":[None]*6,"other-node":[90,100,110]}
 if stage in ("filtered","filtered-report","cancel","stale-worker"):expected=filtered
 elif stage in ("full","full-report-retire","invalid"):expected=full
 else:expected={x["Name"]:[]for x in good["nodes"]}
 agg.eq(h["QA Good"],expected,"actual exact real history rounds/cohort")
 agg.eq(h["QA Bad"],{"bad-base":[],"bad-other":[]},"actual no duplicate or unrelated attempted read")
 agg.eq(h["QA Local"],{"local-base":[]},"actual local never probed")
 hg=next(r for r in b["history"]if r["Name"]=="QA Good")
 tested=sum(bool(x)for x in expected.values());respond=sum(bool(x)and x[-1]is not None for x in expected.values())
 agg.eq(hg["shortText"],f"已测 {tested}/3 · 响应 {respond}","actual whole-catalog coverage denominator")
 agg.must(hg["help"]==f"历史测速覆盖：{tested}/3 个节点已有记录；其中 {respond} 个最近一次有响应。未测节点状态未知，不计为失败。此处不是实时连接状态。","actual truthful whole catalog coverage")
 if stage in ("filtered","filtered-report","cancel","full"):
  report=b["report"];node_qa_report(report,"full"if stage=="full"else"filtered",good,b["endpoint"],b["revision"],agg);agg.must(agg.yes(b["reportEnabled"]),"actual current completed report available")
  if stage in ("filtered-report","cancel"):agg.must(agg.held_json_equal(report,previous["report"]),"actual last complete report unchanged on reopen/cancel")
 else:agg.must(b["report"] is None and agg.no(b["reportEnabled"]),"actual stale/unavailable report retired or no run")
 fixed=good["nodes"][0]["Id"]
 if action=="selection":
  expected_fixed=good["nodes"][1]["Id"]if stage in ("click","menu-aba")else good["nodes"][2]["Id"]if stage=="enter"else fixed
  agg.must(b["view"]["selected"]==good["Id"] and b["view"]["fixedNode"]==expected_fixed and b["view"]["chainSubscription"]==good["Id"]and b["view"]["chainNode"]==good["nodes"][1]["Id"],"actual only deliberate current node activation changes default draft")
  name=next(r["Name"]for r in good["nodes"]if r["Id"]==expected_fixed)
  agg.eq(b["configured"],NODE_QA_CONFIG+name,"actual visible configured proxy exit")
  agg.must(b["endpoint"]==0,"actual disconnected selection-only")
  if stage=="passive":agg.eq(b["highlighted"],good["nodes"][1]["Id"],"actual native passive highlight not configured")
  if stage=="range":agg.eq(set(b["selectedRows"]),{r["Id"]for r in d.values()},"actual all management range rows selected, no default change")
 elif stage=="invalid":
  agg.must(b["view"]["selected"]==bad["Id"]and b["selectedProfile"]==bad["Id"]and b["progress"]==NODE_QA_BAD and b["query"]=="bad-base"and len(b["visible"])==1,"actual hidden duplicate stable node rejected even when filtered")
 else:
  agg.must(b["view"]["selected"]==good["Id"]and b["view"]["fixedNode"]==fixed and b["endpoint"]>0,"actual same synthetic endpoint and fixed draft")
 if stage=="filtered":agg.must(b["query"]=="other-node"and [n["RawName"]for n in b["visible"]]==["other-node"]and b["report"]["catalog"]==3,"actual changed live filter cannot expand captured plan")
 if stage=="cancel":agg.must(b["progress"]=="筛选时的 1 / 3 个节点（范围已锁定）\n测速已取消，完成 0 / 3 次尝试。","actual truthful canceled count while last report stays")
 if stage=="stale-worker":agg.must(b["endpoint"]==previous["endpoint"]and b["revision"]==previous["revision"]+1,"actual same endpoint network revision retire")
 if stage=="full-report-retire":agg.must(b["endpoint"]!=previous["endpoint"]and b["revision"]==previous["revision"],"actual equal metadata new endpoint retires ranking")
 return d
def node_qa_trace(tr,mode,states,driver,agg,app_frequency):
 steps=NODE_QA_STEPS[mode];d=node_qa_profiles(states[0][0],"durable",agg);good=d["QA Good"];ids={x["Name"]:x["Id"]for x in good["nodes"]}
 lifecycle={"fresh-synthetic-seed","initial-system-proxy-recover-skipped","runtime-recovery-skipped","disconnect-system-proxy-recover-skipped","closed-http-handler","ambient-network-check-suppressed"}
 probeKinds={"armed","endpoint","begin","plan","run","progress","attempt-start","attempt-return","attempt-cancel","release","progress-held","progress-released","same-endpoint-revision","report-published","report-retired","modal-open","modal-retired","modal-close","end"}
 selectionKinds={"armed","node-highlight","library-click","node-click","node-enter","enter-preview","enter-pointer","menu-open","menu-copy","clipboard","menu-closed-held","menu-aba-release","menu-set"}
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
   if stage=="click":
    event=one("node-click");n="fixed-chain"
    agg.must(agg.held_json_equal(event[1],{"id":ids[n],"selected":True,"current":ids[n]}),"actual deliberate real explicit action chose current stable node")
   if stage=="enter":
    n="other-node";preview=one("enter-preview");actions=vals("node-enter")+vals("node-click")
    agg.must(len(actions)==1 and not vals("enter-pointer"),"actual one native activation after observed Enter, no pointer or duplicate handler")
    event=actions[0];key=r["action"]["key"]
    agg.must(agg.held_json_equal(preview[1],{"id":ids[n],"tag":"NodeQaRow-other-node","focusOwned":True,"originOwned":True,"sameRoot":True,"previousDown":False,"modified":False}),"actual preview Enter on exact current selected node and owned focus/source, no repeat/modifier")
    agg.must(agg.int_is(app_frequency)and app_frequency>0 and key["frequency"]==app_frequency and arm[0]<preview[0]<event[0]<hi and
     key["tick"]<=tr[preview[0]]["tick"]<=tr[event[0]]["tick"]<=key["end"]+app_frequency//4 and
     tr[event[0]]["tick"]-key["tick"]<=2*app_frequency,"actual driver/app shared QPC exact Enter before sole native activation")
    agg.must(agg.held_json_equal(event[1],{"id":ids[n],"selected":True,"current":ids[n]}),"actual deliberate real explicit Enter chose current stable node")
   if stage=="menu-aba":
    menus=vals("menu-open");hold=one("menu-closed-held");release=one("menu-aba-release");set0=one("menu-set")
    agg.must(len(menus)==2 and menus[0][1]["node"]==ids["fixed-main"] and menus[1][1]["node"]==ids["fixed-chain"]and all(x["profile"]==good["Id"]and agg.int_is(x["id"])and agg.yes(x["position"])for _,x in menus)and menus[0][1]["id"]!=menus[1][1]["id"] and menus[0][0]<hold[0]<menus[1][0]<release[0]<set0[0]and hold[1]=={"serial":menus[0][1]["id"],"actual":True}and release[1]=={"serial":menus[0][1]["id"],"sameNewOwner":True,"currentNode":ids["fixed-chain"]} and set0[1]=={"id":ids["fixed-chain"],"current":ids["fixed-chain"]},"actual old native close callback cannot clear exact replacement menu")
  if stage=="filtered":agg.must(one("endpoint")[1]=={"active":True,"id":a["endpoint"],"revision":a["revision"],"port":0,"providers":3},"actual starting only owned zero-port synthetic provider session")
  if stage=="invalid":
   ep=one("endpoint");agg.must(ep[1]=={"active":False,"id":0,"revision":b["revision"],"port":0,"providers":0},"actual disposition retires owned synthetic session before close")
 agg.must(consumed=={i for i,e in enumerate(tr)if e["kind"]not in lifecycle},"exact no unrelated transport, action or stale evidence events")

def node_qa_physical(x,pid,initial,aid,kind,modifier,agg):
 agg.must(set(x)=={"row","kind","modifier","ownedHwnd","ownedPid","x","y","start","end"}and x["kind"]==kind and x["modifier"]==modifier and agg.int_is(x["ownedHwnd"])and x["ownedHwnd"]==initial["ownedHwnd"] and agg.int_is(x["ownedPid"])and x["ownedPid"]==pid and all(agg.int_is(x[k])for k in ("x","y","start","end"))and 0<x["start"]<=x["end"],"actual exact own physical bounded input")
 p=x["row"];features.safe_peer(p,pid,agg,aid);agg.must(p["type"]=="ControlType.ListItem"and agg.yes(p["enabled"])and p["left"]<=x["x"]<p["left"]+p["width"]and p["top"]<=x["y"]<p["top"]+p["height"],"actual physical pointer within exact enabled row")
 agg.held_viewport_proof(p,pid,True,initial,context_menu=(kind=="Right"))
def node_qa_delivery(root,x,pid,initial,ordinal,agg):
 j=agg.read(root,f"node-physical-{ordinal}.json")
 must=agg.must;integer=agg.int_is;yes=agg.yes;no=agg.no
 def eqi(q,n=None):return integer(q)and(n is None or q==n)
 must(type(j)is dict and set(j)=={"schema","ordinal","phase","completed","failurePhase","kind","modifier","ownedPid","ownedHwnd","row","nativeHit","peerHit","initial","modifierDown","down","up","modifierUp","action","cleanup"}and j["schema"]=="node-native-input-v28"and eqi(j["ordinal"],ordinal)and j["phase"]=="delivered"and yes(j["completed"])and j["failurePhase"]is None and j["cleanup"]is None and j["kind"]==x["kind"]and j["modifier"]==x["modifier"]and eqi(j["ownedPid"],pid)and eqi(j["ownedHwnd"],initial["ownedHwnd"])and agg.held_json_equal(j["row"],x["row"])and agg.held_json_equal(j["action"],x),"actual fresh independently recorded node input matches final action")
 a=j["row"];X,Y=round(a["left"]+a["width"]/2),round(a["top"]+a["height"]/2)
 must(eqi(x["x"],X)and eqi(x["y"],Y),"actual exact clickable node row center")
 def native(h):
  must(type(h)is dict and set(h)=={"x","y","hit","root","foreground","pid"}and eqi(h["x"],X)and eqi(h["y"],Y)and eqi(h["hit"])and h["hit"]>0 and eqi(h["root"],j["ownedHwnd"])and eqi(h["foreground"],j["ownedHwnd"])and eqi(h["pid"],pid),"actual node native point owned root and foreground")
 native(j["nativeHit"]);p=j["peerHit"]
 must(type(p)is dict and p.get('proofKind')=='app-visual-v40','all seven exact gestures require actual app visual proof; no provider or semantic fallback')
 i=j["initial"];d=j["down"];u=j["up"]
 must(type(i)is dict and set(i)=={"x","y","read","left","right","ctrl","shift","alt"}and eqi(i["x"],X)and eqi(i["y"],Y)and yes(i["read"])and all(no(i[k])for k in ("left","right","ctrl","shift","alt")),"actual node input initial keys/buttons free")
 for z,k in ((d,"held"),(u,"released")):
  must(type(z)is dict and set(z)==({"tick","inputCount",k,"state"}if k=="held"else {"tick","inputCount",k,"state","keysAfter"})and eqi(z["tick"])and eqi(z["inputCount"],1)and yes(z[k]),"actual node checked mouse delivery and held/released state")
  native(z["state"]["native"])
 must(eqi(x["start"])and eqi(x["end"])and 0<x["start"]<=d["tick"]<=u["tick"]<=x["end"],"actual node same physical down/up order")
 right=x["kind"]=="Right";ctrl=x["modifier"]=="Ctrl";shift=x["modifier"]=="Shift"
 review_physical_state(d["state"],X,Y,j["ownedHwnd"],pid,agg,ctrl=ctrl,shift=shift);review_physical_state(u["state"],X,Y,j["ownedHwnd"],pid,agg,left=not right,right=right,ctrl=ctrl,shift=shift);review_physical_keys(u["keysAfter"],agg,ctrl=ctrl,shift=shift)
 before,after=j["modifierDown"],j["modifierUp"]
 if x["modifier"]=="None":must(before is None and after is None,"no modifier for ordinary physical click")
 else:
  want={"Ctrl":17,"Shift":16}[x["modifier"]]
  must(type(before)is dict and set(before)=={"vk","tick","inputCount","held"}and eqi(before["vk"],want)and eqi(before["tick"])and eqi(before["inputCount"],1)and yes(before["held"])and type(after)is dict and set(after)=={"vk","tick","inputCount","released","keysAfter"}and eqi(after["vk"],want)and eqi(after["tick"])and eqi(after["inputCount"],1)and yes(after["released"])and x["start"]<=before["tick"]<=d["tick"]<=u["tick"]<=after["tick"]<=x["end"],"actual exact held and released Ctrl/Shift on original range gesture")
  review_physical_keys(after["keysAfter"],agg)
 import verify_app_visual_hit as visual
 visual.verify(root,j,ordinal,initial,agg)
 return True
def node_qa_passive(x,pid,initial,aid,enter,agg):
 agg.must(set(x)=={"row","owner","selected","key"}and agg.yes(x["selected"]),"actual read-only selected item")
 features.safe_peer(x["row"],pid,agg,aid);features.safe_peer(x["owner"],pid,agg,"TypedQaNodes")
 agg.must(x["row"]["type"]=="ControlType.ListItem"and x["owner"]["runtimeId"]!=x["row"]["runtimeId"],"actual distinct row and selection owner")
 agg.held_viewport_proof(x["row"],pid,True,initial)
 if enter:
  k=x["key"];agg.must(type(k)is dict and set(k)=={"focus","hwnd","pid","tick","end","frequency","keyboardFocus","keysBefore","keysAfter"}and agg.int_is(k["hwnd"])and k["hwnd"]==initial["ownedHwnd"]and agg.int_is(k["pid"])and k["pid"]==pid and agg.int_is(k["frequency"])and k["frequency"]>0 and agg.int_is(k["tick"])and agg.int_is(k["end"])and 0<k["tick"]<=k["end"]<=k["tick"]+2*k["frequency"] and agg.yes(k["keyboardFocus"]) and agg.held_identity(k["focus"],x["row"],pid),"actual owned exact keyboard focus and Enter")
  clean={"left":False,"right":False,"ctrl":False,"shift":False,"alt":False}
  agg.must(agg.held_json_equal(k["keysBefore"],clean)and agg.held_json_equal(k["keysAfter"],clean),"actual Enter no pointer button or modifier before/after")
 else:agg.eq(x["key"],None,"no invented activation")
def node_qa_peer_shot(root,r,pid,initial,label,text,aid,agg):
 agg.must(set(r)=={"label","peer"}and r["label"]==label,"actual exact stage shot label")
 p=r["peer"];features.safe_peer(p,pid,agg,aid)
 agg.must(p["type"]=="ControlType.Text"and agg.canonical_review_text(p["name"])==agg.canonical_review_text(text),"actual exact visible localized result")
 agg.held_viewport_proof(p,pid,True,initial);shot,_=review_screen(root,label,pid,[p],agg);agg.held_screenshot_proof(shot,p,pid,True,initial)
def node_qa_reportshot(root,r,pid,receipt,retired,label,agg,retired_prior=None):
 agg.must(retired is (retired_prior is not None),"actual retired ranking owner bound to preceding live proof only")
 agg.must(set(r)=={"label","before","after","retired"}and r["label"]==label and r["retired"]is retired and agg.held_json_equal(r["before"],r["after"]),"actual stable complete ranking modal screenshot")
 v=r["after"];p=v["peers"]
 agg.must(set(v)=={"peers","context","items","list"}and type(p)is list and len(p)==3+2*len(v["items"])and len({x["runtimeId"]for x in p})==len(p),"actual unique modal peer roster and actual rows")
 for peer in p:features.safe_peer(peer,pid,agg);review_inside(peer,p[0],agg)
 agg.must(p[0]["id"]=="NodeQaReportDialog"and p[0]["type"]=="ControlType.Window"and p[0]["name"]=="节点质量排行"and p[1]["id"]=="NodeQaReportContext"and p[1]["type"]=="ControlType.Text"and p[2]["type"]=="ControlType.Button"and p[2]["name"]=="关闭"and agg.held_json_equal(p[1],v["context"]),"actual exact owned rank modality/context/close peer")
 agg.eq(agg.canonical_review_text(v["context"]["name"]),agg.canonical_review_text(NODE_QA_RETIRED if retired else receipt["context"]),"actual exact rank context or stale retirement")
 proxy.rank_list_state(v,pid,agg,retired_prior)
 if retired:agg.must(v["items"]==[],"actual stale row roster empty")
 else:
  agg.must(len(v["items"])==len(receipt["rows"]),"actual complete all rank rows")
  for i,x in enumerate(v["items"]):
   a,b=x["row"],x["text"]
   agg.must(a["type"]=="ControlType.ListItem"and b["type"]=="ControlType.Text"and agg.canonical_review_text(b["name"])==agg.canonical_review_text(receipt["rows"][i]) and agg.held_json_equal([a,b],p[3+2*i:5+2*i]),"actual exact genuine rank row text and order")
   review_inside(b,a,agg)
 review_screen(root,label,pid,p,agg)
 proxy.dynamic_modal_settle(root,label,"ranking",r["before"],r["after"],pid,agg,retired_prior)
 return p[2]
def node_qa_menu(root,m,pid,initial,aid,label,agg):
 agg.must(set(m)=={"label","click","set","copy"}and m["label"]==label,"actual exact owned context menu")
 node_qa_physical(m["click"],pid,initial,aid,"Right","None",agg)
 for key,id0,name in (("set","NodeQaMenuSet","设为出口"),("copy","NodeQaMenuCopy","复制名称")):
  p=m[key];features.safe_peer(p,pid,agg,id0);agg.must(p["type"]=="ControlType.MenuItem"and p["name"]==name and agg.yes(p["enabled"]),"actual specific menu choice")
 agg.must(m["set"]["runtimeId"]!=m["copy"]["runtimeId"],"actual distinct owned menu actions")
 review_screen(root,label,pid,[m["set"],m["copy"]],agg)
def node_qa_toast(root,to,clear,label,pid,initial,agg):
 agg.must(to["label"]==label and clear["expected"]=="已复制","actual exact copy success/status scope")
 for x in (to["before"],to["after"],clear["before"],clear["after"]):agg.observer_toast_snapshot(x,pid,initial)
 b,a=to["before"],to["after"];agg.must(len(b["messages"])==1 and agg.held_json_equal(b["messages"],a["messages"])and b["messages"][0]["name"]=="已复制" and b["elapsedMilliseconds"]<=a["elapsedMilliseconds"],"actual stable success only after closed clipboard acknowledgement")
 review_screen(root,label,pid,b["messages"],agg)
 agg.must(agg.observer_toast_clear(clear["after"])and 0<=clear["before"]["elapsedMilliseconds"]<=clear["after"]["elapsedMilliseconds"]<=2300,"actual exact bounded copy feedback dismissal")
 if clear["action"]=="AlreadyClear":agg.must(agg.observer_toast_clear(clear["before"]),"actual already absent")
 else:
  agg.must(clear["action"]in ("InvokeDismiss","WaitClear")and len(clear["before"]["messages"])==1 and clear["before"]["messages"][0]["name"]=="已复制","actual same observed copy feedback")
  if clear["action"]=="InvokeDismiss":agg.must(len(clear["before"]["dismiss"])==1 and clear["before"]["dismiss"][0]["name"]=="关闭提示"and agg.yes(clear["before"]["dismiss"][0]["enabled"])and agg.no(clear["before"]["dismiss"][0]["offscreen"]),"actual owned close button")
def check_node_quality(root,case,pid,agg):
 mode=EXACT_SPECS[case][0];steps=NODE_QA_STEPS[mode];ready=agg.read(root,"app-ready.json");agg.eq(ready["mode"],mode,"exact actual node mode")
 d=node_qa_same(ready,ready,agg);good=d["QA Good"];prefs=ready["durable"]["preferences"]
 agg.must(prefs["subscriptionId"]==good["Id"]and prefs["nodeId"]==good["nodes"][0]["Id"]and prefs["chainSubscriptionId"]==good["Id"]and prefs["chainNodeId"]==good["nodes"][1]["Id"],"actual original synthetic selected fixed chain")
 initial=agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 armed=agg.read(root,"app-node-quality-armed.json");agg.eq(armed,{"mode":mode,"stages":[x[0]for x in steps]},"actual exact stage roster")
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
 import verify_app_visual_hit as visual
 visual.verify_case_ownership(root,case,agg)
 for ordinal,_ in enumerate(visual.GESTURES[case],1):
  for k in ("neutral","neutral-settled","before","after-park","arm","finished"):
   name=f"node-hit-{ordinal}-{k}";ipc[name+".request"]=name.encode("ascii")
 done=agg.read(root,"app-node-quality-complete.json")
 agg.must(agg.held_json_equal(q["complete"],done)and agg.held_json_equal(done,{"mode":mode,"stages":len(steps),"requests":0,"forbidden":0,"traceFailures":0}),"actual complete closed native scope")
 closed=agg.read(root,"post-close-durable-hashes.json")
 agg.must(closed["caseName"]==case and closed["mode"]==mode and agg.yes(closed["synthetic"])and agg.yes(closed["drained"])and agg.yes(closed["actualJobDrain"])and set(closed["hashes"])==set(agg.FILES)and all(features.hash64(x)for x in closed["hashes"].values()),"actual normal case close and exact safe hash shape")
 for n in ("subscriptions.bin","app-routes.bin"):agg.eq(closed["hashes"][n],agg.hashmap(ready)[n],"actual no persisted provider/route writes after native close")
 node_qa_trace(agg.trace(root,"typed-refresh-native-trace.jsonl"),mode,states,rows,agg,ready["frequency"]);agg.check_ipc_signals(root,ipc)
 return {"mode":mode,"actualStages":len(steps),"closedSyntheticNodeAttempts":18 if mode=="node-quality-selection"else 0,"actualExternalNetwork":False,"actualSystemClipboard":False}

for _mode in proxy.STAGES: EXACT_SPECS["typed-"+_mode+"-en-wide"]=(_mode,"en","wide","Dark")
EXACT_SPECS["typed-domain-rule-recovery-zh-compact"]=("domain-rule-recovery","zh","compact","Dark")

for _mode in startup.STAGES: EXACT_SPECS["typed-"+_mode+"-en-wide"]=(_mode,"en","wide","Dark")
