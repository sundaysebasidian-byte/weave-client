"""Strict actual V38 seven-gesture receipt join; no semantic/UIA proxy fallback."""
import math,re
GESTURES={
 "typed-node-quality-selection-zh-compact":((7,"TypedQa-bad","Left","None"),),
 "typed-node-selection-intent-zh-compact":((2,"NodeQaRow-fixed-chain","Right","None"),(3,"TypedQa-bad","Left","Ctrl"),(3,"TypedQa-local","Left","Shift"),(4,"NodeQaRow-fixed-chain","Left","None"),(6,"NodeQaRow-fixed-main","Right","None"),(6,"NodeQaRow-fixed-chain","Right","None"))
}
def integer(v,a=-(2**31),b=2**63-1):return type(v)is int and a<=v<=b
def number(v):return type(v)in(int,float)and math.isfinite(v)and abs(v)<=10000000
def exact(q,keys,agg,msg):agg.must(type(q)is dict and set(q)==set(keys),msg)
def gesture(case,ordinal,agg):
 agg.must(case in GESTURES and integer(ordinal,1,len(GESTURES.get(case,()))),"exact original physical case/ordinal only")
 return GESTURES[case][ordinal-1]
def external_box(row):
 return dict(left=round(row['left']),top=round(row['top']),right=round(row['left']+row['width']),bottom=round(row['top']+row['height']))
def box(b,agg):
 exact(b,'left top right bottom'.split(),agg,'actual finite screen box')
 agg.must(all(integer(b[k],-2**31,2**31-1)for k in b)and b['left']<b['right'] and b['top']<b['bottom'],'actual nonempty screen box')
def focus_same(a,b):return a['focusKind']!='invalid'and(a['focusKind'],a['focusToken'])==(b['focusKind'],b['focusToken'])
def stable_popup(a,b):
 return a is not None and a['allowed']is True and b['allowed']is True and focus_same(a,b)and all(a[k]==b[k]for k in ('target','parkX','parkY','popupCount','popupToken','visualBounds','peerBounds','unionBounds'))
def popup_guard(g,target,park,agg,neutral_move_only=False):
 exact(g,'schema phase allowed popupCount focusKind focusToken focusInTarget target parkX parkY popupToken childType observedType popupRoot childRoot popupOpen childOpen childLoaded childVisible hitTestVisible tabStop lightDismiss contentString peerType peerFocusable peerHasFocus visualBounds peerBounds unionBounds errorHResult'.split(),agg,'actual exact popup guard schema')
 agg.must(g['schema']=='qa-owned-node-popup-guard-v40'and type(g['allowed'])is bool and integer(g['popupCount'],-1,16)and g['focusKind']in('none','root-content','invalid')and type(g['focusInTarget'])is bool and integer(g['parkX'],park[0],park[0])and integer(g['parkY'],park[1],park[1])and g['childType']in('None','NoChild','Other','ForeignRoot','ToolTip')and g['peerType']in('None','Other','ToolTip'),'actual precise owned popup/focus point')
 token=lambda t:type(t)is str and re.fullmatch('[0-9a-f]{32}',t)is not None
 agg.must((token(g['focusToken'])if g['focusKind']=='root-content'else g['focusToken']is None and g['focusInTarget']is False)and(g['popupToken']is None or token(g['popupToken'])),'actual per-lease bounded owner tokens')
 agg.must(g['observedType']is None or type(g['observedType'])is str and 1<=len(g['observedType'])<=160,'actual bounded same-root observed CLR type; never name-only admission')
 bools='popupRoot childRoot popupOpen childOpen childLoaded childVisible hitTestVisible tabStop lightDismiss contentString peerFocusable peerHasFocus'.split()
 agg.must(all(g[k]is None or type(g[k])is bool for k in bools)and(g['errorHResult']is None or integer(g['errorHResult'],-2**31,2**31-1)),'actual nullable typed observations')
 box(g['target'],agg);agg.must(g['target']==target,'actual entire target row screen rectangle')
 for k in ('visualBounds','peerBounds','unionBounds'):
  if g[k]is not None:box(g[k],agg)
 ok=False;phase='no-popups'
 if g['focusKind']!='invalid'and g['errorHResult']is None:
  if g['popupCount']==0:
   ok=g['childType']==g['peerType']=='None'and all(g[k]is None for k in ['popupToken','observedType','visualBounds','peerBounds','unionBounds',*bools])
  elif g['popupCount']==1 and g['childType']==g['peerType']=='ToolTip' and g['observedType']=='Microsoft.UI.Xaml.Controls.ToolTip'and token(g['popupToken'])and all(g[k]is True for k in ('popupRoot','childRoot','popupOpen','childOpen','childLoaded','childVisible','contentString'))and all(g[k]is False for k in ('hitTestVisible','tabStop','lightDismiss','peerFocusable','peerHasFocus'))and all(g[k]is not None for k in ('visualBounds','peerBounds','unionBounds')):
   a,b,u=(g[k]for k in ('visualBounds','peerBounds','unionBounds'))
   agrees=all(abs(a[k]-b[k])<=2 for k in a)
   same_extent=abs((a['right']-a['left'])-(b['right']-b['left']))<=2 and abs((a['bottom']-a['top'])-(b['bottom']-b['top']))<=2
   ok=(agrees or (neutral_move_only is True and same_extent))and u==dict(left=min(a['left'],b['left']),top=min(a['top'],b['top']),right=max(a['right'],b['right']),bottom=max(a['bottom'],b['bottom']))and(u['right']<target['left']or u['left']>target['right']or u['bottom']<target['top']or u['top']>target['bottom'])and(park[0]<u['left']or park[0]>u['right']or park[1]<u['top']or park[1]>u['bottom'])
   phase='known-safe-tooltip' if agrees else 'known-safe-tooltip-neutral-move-only'
 agg.must(g['allowed']is ok and(g['phase']==phase if ok else type(g['phase'])is str and re.fullmatch(r'(focus|popup-(query|count|root|child|interactivity|visual-bounds|peer|peer-bounds|geometry-agreement|overlap)|popup-exception-(focus|popup-(query|count|root|child|interactivity|visual-bounds|peer|peer-bounds|geometry-agreement|overlap)))',g['phase'])),'actual independent nonblocking tooltip decision; no invented type or ambiguous bounds')
 return ok
def proof(p,row,pid,hwnd,x,y,case,ordinal,ready,agg):
 stage,tag,kind,modifier=gesture(case,ordinal,agg)
 exact(p,'schema caseId stage ordinal tag kind modifier ownerToken phase errorHResult proved sameCurrentReference popupGuard evidence'.split(),agg,'exact app visual proof schema')
 agg.must(p['schema']=='qa-owned-app-visual-hit-v40'and p['caseId']==case and integer(p['stage'],stage,stage)and integer(p['ordinal'],ordinal,ordinal)and(p['tag'],p['kind'],p['modifier'])==(tag,kind,modifier)and type(p['ownerToken'])is str and re.fullmatch('[0-9a-f]{32}',p['ownerToken'])and p['phase']=='matched'and p['errorHResult']is None and p['proved']is True and p['sameCurrentReference']is True,'actual preceding exact current app topmost reference proof')
 q=p['evidence'];exact(q,'recordId nodeId pid hwnd scale left top right bottom x y localX localY rowX rowY rowWidth rowHeight visualDepth tick frequency'.split(),agg,'actual visual evidence schema')
 recordname={'TypedQa-bad':'QA Bad','TypedQa-local':'QA Local'}.get(tag,'QA Good')
 records=[r for r in ready['durable']['records'] if r['Name']==recordname]
 agg.must(len(records)==1 and type(q['recordId'])is str and 1<=len(q['recordId'])<=128 and q['recordId']==records[0]['Id'],'actual exact original durable fixture record ID')
 if tag.startswith('NodeQaRow-'):
  nodes=[r for r in records[0]['nodes'] if r['Name']==tag[len('NodeQaRow-'):]]
  agg.must(len(nodes)==1 and type(q['nodeId'])is str and 1<=len(q['nodeId'])<=128 and q['nodeId']==nodes[0]['Id'],'actual exact original durable fixture node ID')
 else:agg.must(q['nodeId']is None,'management record without invented node action')
 agg.must(integer(q['pid'],1,2**31-1)and q['pid']==pid and integer(q['hwnd'],1)and q['hwnd']==hwnd and all(integer(q[k],-2**31,2**31-1)for k in ('left','top','right','bottom','x','y'))and all(number(q[k])for k in ('scale','localX','localY','rowX','rowY','rowWidth','rowHeight'))and q['scale']>0 and q['rowWidth']>0 and q['rowHeight']>0 and integer(q['visualDepth'],0,15)and integer(q['tick'],1)and integer(q['frequency'],1),'actual owned visual numeric evidence')
 agg.must((q['left'],q['top'],q['right'],q['bottom'])==(round(row['left']),round(row['top']),round(row['left']+row['width']),round(row['top']+row['height']))and (q['x'],q['y'])==(x,y)and q['left']<x<q['right']and q['top']<y<q['bottom']and q['rowX']<q['localX']<q['rowX']+q['rowWidth']and q['rowY']<q['localY']<q['rowY']+q['rowHeight'],'actual same app/external rectangle and exact physical midpoint')
 return q
def single(event,q,kind,modifier,which,agg):
 e=event;exact(e,'Kind PointerId Mouse Left Right Ctrl Shift Alt X Y Tick SourceDepth SameCurrentRow Valid'.split(),agg,'actual event receipt strict schema')
 agg.must(e['Kind']==which and integer(e['PointerId'],1,2**32-1)and integer(e['X'],-2**31,2**31-1)and integer(e['Y'],-2**31,2**31-1)and(e['X'],e['Y'])==(q['x'],q['y'])and integer(e['Tick'],1)and integer(e['SourceDepth'],0,15)and e['Mouse']is True and e['Left']is (which=='pressed'and kind=='Left') and e['Right']is(which=='pressed'and kind=='Right')and e['Ctrl']is(modifier=='Ctrl')and e['Shift']is(modifier=='Shift')and e['Alt']is False and e['SameCurrentRow']is True and e['Valid']is True,'actual route event exact same row/button/modifier/device/physical coordinate')
def neutral_evidence(q,pid,hwnd,ready,frame,agg):
 exact(q,'recordId nodeId pid hwnd scale titleX titleY titleWidth titleHeight x y localX localY topmost popupCount tick frequency'.split(),agg,'actual neutral evidence schema')
 agg.must(type(q['recordId'])is str and q['recordId'] and (q['nodeId']is None or type(q['nodeId'])is str and q['nodeId']) and integer(q['pid'],pid,pid)and integer(q['hwnd'],hwnd,hwnd)and integer(q['x'],-2**31,2**31-1)and integer(q['y'],-2**31,2**31-1)and integer(q['popupCount'],0,16)and integer(q['tick'],1)and integer(q['frequency'],ready['frequency'],ready['frequency'])and all(number(q[k])for k in ('scale','titleX','titleY','titleWidth','titleHeight','localX','localY'))and q['scale']>0 and q['titleWidth']>=64 and abs(q['titleHeight']-48)<=1 and q['topmost']in ('TitleBarContent','AppTitleBar')and q['titleX']+16<q['localX']<q['titleX']+32 and q['titleY']+8<q['localY']<q['titleY']+q['titleHeight']-8 and frame['left']<q['x']<frame['left']+80*q['scale'] and frame['top']<q['y']<frame['top']+49*q['scale'],'actual exact noninteractive owned left title physical point; no arbitrary/caption/root fallback')
def pending_neutral_popup(g,child_token):
 return (g['allowed'] is False and g['phase']=='popup-interactivity'and g['popupCount']==1 and g['focusKind']!='invalid'and
  g['childType']=='ToolTip'and g['observedType']=='Microsoft.UI.Xaml.Controls.ToolTip'and type(g['popupToken'])is str and re.fullmatch('[0-9a-f]{32}',g['popupToken'])and type(child_token)is str and re.fullmatch('[0-9a-f]{32}',child_token)and
  all(g[k]is True for k in ('popupRoot','childRoot','popupOpen','childOpen','childVisible','contentString'))and
  all(g[k]is False for k in ('childLoaded','hitTestVisible','tabStop','lightDismiss'))and g['peerType']=='None'and
  all(g[k]is None for k in ('peerFocusable','peerHasFocus','visualBounds','peerBounds','unionBounds','errorHResult')))
def closing_neutral_popup(g,child_token):
 return (g['allowed'] is False and g['phase']=='popup-interactivity'and g['popupCount']==1 and g['focusKind']!='invalid'and
  g['childType']=='ToolTip'and g['observedType']=='Microsoft.UI.Xaml.Controls.ToolTip'and type(g['popupToken'])is str and re.fullmatch('[0-9a-f]{32}',g['popupToken'])and type(child_token)is str and re.fullmatch('[0-9a-f]{32}',child_token)and
  all(g[k]is True for k in ('popupRoot','childRoot','popupOpen','childLoaded','childVisible','contentString'))and
  all(g[k]is False for k in ('childOpen','hitTestVisible','tabStop','lightDismiss'))and g['peerType']=='None'and
  all(g[k]is None for k in ('peerFocusable','peerHasFocus','visualBounds','peerBounds','unionBounds','errorHResult')))
class QuietPopup:
 def __init__(self,first_count):
  self.cleared=first_count==0;self.pending=None;self.retired=False;self.zero=0;self.old_closing=False;self.pending_closing=False
 def observe(self,g,child,first_popup,first_child,tick):
  if g['popupCount']==0:
   if g['allowed'] is not True or g['popupToken'] is not None or child is not None:return False
   self.cleared=True
   if self.pending is not None:self.retired=True
   if self.zero==0:self.zero=tick
   return True
  self.zero=0
  closing=closing_neutral_popup(g,child)
  if not self.cleared:
   if first_popup is None or first_child is None or (g['popupToken'],child)!=(first_popup,first_child):return False
   if closing:self.old_closing=True;return True
   return not self.old_closing and g['allowed'] is True
  if self.retired or (not closing and not pending_neutral_popup(g,child)) or (self.pending_closing and not closing):return False
  if self.pending is None:
   if g['popupToken']==first_popup or child==first_child:return False
   self.pending=(g['popupToken'],child)
  if self.pending!=(g['popupToken'],child):return False
  if closing:self.pending_closing=True
  return True
def verify_passive_neutral(p,n,pid,hwnd,ready,frame,target,agg):
 v=p['passive'];exact(v,'attempted startTick endTick frequency samples'.split(),agg,'actual passive neutral evidence schema')
 agg.must(type(v['attempted'])is bool and integer(v['startTick'],1)and integer(v['endTick'],1)and integer(v['frequency'],ready['frequency'],ready['frequency'])and
  n['requestTick']<=v['startTick']<=v['endTick']<=n['readTick']and type(v['samples'])is list and 1<=len(v['samples'])<=21,'actual bounded same-lease passive readiness')
 first=v['samples'][0];prev=v['startTick']
 for i,s in enumerate(v['samples']):
  exact(s,'evidence popupGuard childToken'.split(),agg,'actual passive source sample')
  q=s['evidence'];g=s['popupGuard'];neutral_evidence(q,pid,hwnd,ready,frame,agg);park=(q['x'],q['y'])
  allowed=popup_guard(g,target,park,agg,neutral_move_only=True)
  agg.must(prev<=q['tick']<=v['endTick']and q['popupCount']==g['popupCount']and focus_same(first['popupGuard'],g)and first['popupGuard']['focusInTarget']is g['focusInTarget']and
   {k:x for k,x in first['evidence'].items()if k not in ('popupCount','tick')}=={k:x for k,x in q.items()if k not in ('popupCount','tick')}and
   (s['childToken']is None or type(s['childToken'])is str and re.fullmatch('[0-9a-f]{32}',s['childToken'])),'actual same source subject/geometry/focus and chronological probe')
  if i==0:agg.must(v['attempted']is bool(not allowed and pending_neutral_popup(g,s['childToken'])),'only observed exact initial unloaded tooltip permits passive sampling')
  if v['attempted']:
   agg.must((q['tick']-v['startTick'])*1000<=1000*v['frequency'],'actual bounded initial existing IPC')
   same=g['popupCount']==1 and g['popupToken']==first['popupGuard']['popupToken']and s['childToken']==first['childToken']
   retired=g['popupCount']==0 and g['popupToken']is None and s['childToken']is None
   if i==len(v['samples'])-1:agg.must(allowed and (same or retired),'actual same loaded safe or retired popup before movement')
   else:agg.must(same and not allowed and pending_neutral_popup(g,s['childToken']),'actual only same unloaded popup while waiting')
  else:agg.must(len(v['samples'])==1 and allowed and ((g['popupCount']==0 and s['childToken']is None)or(g['popupCount']==1 and s['childToken']is not None)),'no passive retry for already-ready or unrelated popup')
  prev=q['tick']
 agg.must(v['samples'][-1]['evidence']==p['evidence']and v['samples'][-1]['popupGuard']==p['popupGuard'],'exact last original initial neutral receipt')
def verify_neutral(root,j,raw_before,case,ordinal,ready,initial,row,agg):
 import verify_extended_native as ext
 stage,tag,kind,modifier=gesture(case,ordinal,agg)
 pid=j['ownedPid'];hwnd=j['ownedHwnd'];f=j['driverFrequency'];n=j['neutral']
 exact(n,'schema requestTick readTick sha256 moveCount moveTick moveSucceeded cursorBefore nativeBefore afterMove settleRequestTick settleReadTick settledSHA256 afterSettle complete'.split(),agg,'actual neutral move-only driver journal shape')
 agg.must(n['schema']=='node-neutral-driver-v40'and n['complete']is True and all(integer(n[k],1)for k in ('requestTick','readTick','settleRequestTick','settleReadTick'))and integer(n['moveCount'],0,1),'actual complete bounded neutral prep reader')
 def read(suffix,h):
  name=f'app-node-hit-{ordinal}-{suffix}.json';raw=agg.safe_file(root,name,65536)
  agg.must(type(h)is str and re.fullmatch('[0-9a-f]{64}',h)and agg.digest(raw)==h,'actual immutable neutral preparation receipt digest')
  return agg.read(root,name,65536)
 p=read('neutral',n['sha256']);z=read('neutral-settled',n['settledSHA256'])
 exact(p,'schema caseId stage ordinal ownerToken phase errorHResult proved moveOnly physicalInputAuthorized handlersArmed popupGuard evidence passive'.split(),agg,'actual neutral preparation receipt')
 exact(z,'schema caseId stage ordinal ownerToken phase errorHResult complete moveOnly physicalInputAuthorized handlersArmed startTick endTick frequency samples popupGuard evidence'.split(),agg,'actual neutral settlement receipt')
 for x,sch,phase,key in ((p,'qa-owned-node-neutral-prep-v51','neutral-matched','proved'),(z,'qa-owned-node-neutral-settled-v40','neutral-settled','complete')):
  agg.must(x['schema']==sch and x['caseId']==case and integer(x['stage'],stage,stage)and integer(x['ordinal'],ordinal,ordinal)and x['ownerToken']==raw_before['ownerToken']and x['phase']==phase and x['errorHResult']is None and x[key]is True and x['moveOnly']is True and x['physicalInputAuthorized']is False and x['handlersArmed']is False,'actual same lease neutral movement only, no click or handler authorization')
 a=p['evidence'];b=z['evidence'];neutral_evidence(a,pid,hwnd,ready,initial['frame'],agg);neutral_evidence(b,pid,hwnd,ready,initial['frame'],agg)
 target=external_box(row);park=(a['x'],a['y']);pg=p['popupGuard'];zg=z['popupGuard']
 verify_passive_neutral(p,n,pid,hwnd,ready,initial['frame'],target,agg)
 agg.must(popup_guard(pg,target,park,agg,neutral_move_only=True)is True and pg['popupCount']==a['popupCount']and popup_guard(zg,target,park,agg)is True and zg['popupCount']==b['popupCount']and focus_same(pg,zg),'actual initial/final safe owned popup and exact focus')
 agg.must((a['recordId'],a['nodeId'])==(raw_before['evidence']['recordId'],raw_before['evidence']['nodeId'])and {k:v for k,v in a.items()if k not in ('popupCount','tick')}=={k:v for k,v in b.items()if k not in ('popupCount','tick')},'actual same current subject/root/neutral point')
 c=n['cursorBefore'];exact(c,'x y read keys'.split(),agg,'actual initial cursor/buttons before neutral movement')
 agg.must(integer(c['x'],-2**31,2**31-1)and integer(c['y'],-2**31,2**31-1)and c['read']is True,'actual valid initial cursor read')
 ext.review_physical_keys(c['keys'],agg)
 native=n['nativeBefore'];exact(native,'x y hit root foreground pid'.split(),agg,'actual neutral native point owner')
 agg.must(integer(native['hit'],1)and integer(native['pid'],pid,pid)and integer(native['root'],hwnd,hwnd)and integer(native['foreground'],hwnd,hwnd)and integer(native['x'],a['x'],a['x'])and integer(native['y'],a['y'],a['y']),'actual neutral physical point belongs to same owned foreground root/PID')
 moved=(c['x'],c['y'])!=(a['x'],a['y'])
 agg.must(pg['phase']!='known-safe-tooltip-neutral-move-only' or moved,'actual disagreeing tooltip bounds authorize genuine neutral cursor movement only')
 agg.must(n['moveCount']==int(moved) and ((integer(n['moveTick'],1)and n['moveSucceeded']is True and n['readTick']<=n['moveTick']<=n['settleRequestTick']and(n['moveTick']-a['tick'])*1000<=500*f) if moved else n['moveTick']is None and n['moveSucceeded']is None),'actual at most once cursor-only movement, no artificial input')
 for v in ('afterMove','afterSettle'):ext.review_physical_state(n[v],a['x'],a['y'],hwnd,pid,agg)
 agg.must(integer(z['frequency'],f,f)and integer(z['startTick'],1)and integer(z['endTick'],1)and n['requestTick']<=a['tick']<=n['readTick']<=n['settleRequestTick']<=z['startTick']<=z['endTick']<=n['settleReadTick']<=j['beforeRequestTick'],'actual neutral proof chronology strictly before original target proof')
 samples=z['samples'];agg.must(type(samples)is list and 3<=len(samples)<=32,'bounded neutral popup samples')
 old=z['startTick'];stable=0;stableStart=0;previous=None
 expect_quiet=case=='typed-node-selection-intent-zh-compact' and stage==2 and ordinal==1;quiet=QuietPopup(a['popupCount']);first_child=p['passive']['samples'][-1]['childToken']
 for i,r in enumerate(samples):
  exact(r,('tick popupCount popupGuard childToken' if expect_quiet else 'tick popupCount popupGuard').split(),agg,'actual neutral sample schema')
  agg.must(integer(r['tick'],1)and integer(r['popupCount'],0,16)and old<=r['tick']<=z['endTick']and (r['tick']-z['startTick'])*1000<=1500*f,'actual same 1500ms bounded neutral sampling')
  sg=r['popupGuard'];valid=popup_guard(sg,target,park,agg)
  agg.must(sg['popupCount']==r['popupCount']and focus_same(pg,sg),'actual sample popup count and same current focus')
  if expect_quiet:
   child=r['childToken'];agg.must(child is None or type(child)is str and re.fullmatch('[0-9a-f]{32}',child),'actual exact quiet popup child token')
   agg.must(quiet.observe(sg,child,pg['popupToken'],first_child,r['tick']),'new loaded/foreign/second popup on noninteractive title is actual RED')
  if valid:
   if stable==0 or not stable_popup(previous,sg):stableStart=r['tick'];stable=0
   stable+=1
  else:stable=0
  previous=sg
  eligible=stable>=3 and(r['tick']-stableStart)*1000>=150*f and (not expect_quiet or r['popupCount']==0 and quiet.zero>0 and (r['tick']-quiet.zero)*1000>=750*f)
  agg.must(eligible is(i==len(samples)-1),'actual first stable safe-popup group gates original proof')
  old=r['tick']
 agg.must(b['tick']==old and zg==previous and zg['allowed']is True,'actual final immutable safe popup proof')
 return zg
def verify(root,physical,ordinal,initial,agg):
 case=root.name;stage,tag,kind,modifier=gesture(case,ordinal,agg)
 ready=agg.read(root,'app-ready.json');agg.must(ready['mode']==case[len('typed-'):-len('-zh-compact')]and ready['view']['locale']=='zh'and ready['view']['layout']=='compact'and ready['view']['theme']=='Dark','exact native node case')
 row=physical['row'];pid=physical['ownedPid'];hwnd=physical['ownedHwnd'];x=round(row['left']+row['width']/2);y=round(row['top']+row['height']/2)
 agg.must(physical['kind']==kind and physical['modifier']==modifier and integer(physical['ordinal'],ordinal,ordinal)and integer(pid,1,2**31-1)and integer(hwnd,1)and row['pid']==pid and row['id']==tag and row['type']=='ControlType.ListItem'and row['enabled']is True and row['offscreen']is False and type(row['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',row['runtimeId']),'actual exact current owned external row')
 j=agg.read(root,f'node-app-visual-hit-driver-{ordinal}.json',16384)
 exact(j,'schema caseId stage ordinal driverFrequency ownedPid ownedHwnd x y nativeBefore managedBefore beforeRequestTick beforeSHA256 beforeReadTick nativeAfterPark managedAfterPark afterParkRequestTick afterParkSHA256 afterParkReadTick managedAtArm armPhysicalState armRequestTick armSHA256 armReadTick pressedSHA256 pressedReadTick releasedSHA256 releasedReadTick finishRequestTick eventsSHA256 finishReadTick neutral phase beforeInputProved completed'.split(),agg,'exact driver app visual journal')
 agg.must(j['schema']=='node-app-visual-hit-driver-v50'and j['caseId']==case and integer(j['stage'],stage,stage)and integer(j['ordinal'],ordinal,ordinal)and integer(j['ownedPid'],pid,pid)and integer(j['ownedHwnd'],hwnd,hwnd)and integer(j['x'],x,x)and integer(j['y'],y,y)and j['phase']=='matched'and j['beforeInputProved']is True and j['completed']is True,'actual scoped driver visual proof matched')
 agg.must(integer(ready.get('frequency'),1) and integer(j['driverFrequency'],ready['frequency'],ready['frequency']),'actual ready/driver exact QPC frequency')
 native=physical['nativeHit'];exact(native,'x y hit root foreground pid'.split(),agg,'actual original native coordinate')
 agg.must((native['x'],native['y'])==(x,y)and integer(native['hit'],1)and native['root']==native['foreground']==hwnd and native['pid']==pid and agg.held_json_equal(j['nativeBefore'],native),'actual original same native root/foreground and owned external hit')
 keys='id name pid type enabled offscreen runtimeId left top width height'.split();expected={k:row[k]for k in keys}
 agg.must(agg.held_json_equal(j['managedBefore'],expected)and agg.held_json_equal(j['managedAfterPark'],expected)and agg.held_json_equal(j['managedAtArm'],expected)and agg.held_json_equal(j['nativeAfterPark'],native),'actual same external managed/native anchors pre/post park')
 def read(suffix,h):
  n=f'app-node-hit-{ordinal}-{suffix}.json';raw=agg.safe_file(root,n,65536);agg.must(type(h)is str and re.fullmatch('[0-9a-f]{64}',h)and agg.digest(raw)==h,'actual immutable app '+suffix+' bytes joined driver');return agg.read(root,n,65536)
 a=read('before',j['beforeSHA256']);b=read('after-park',j['afterParkSHA256']);ng=verify_neutral(root,j,a,case,ordinal,ready,initial,row,agg);aa=proof(a,row,pid,hwnd,x,y,case,ordinal,ready,agg);bb=proof(b,row,pid,hwnd,x,y,case,ordinal,ready,agg)
 ag=a['popupGuard'];bg=b['popupGuard'];target=external_box(row);park=(ng['parkX'],ng['parkY'])
 agg.must(popup_guard(ag,target,park,agg)is True and popup_guard(bg,target,park,agg)is True and focus_same(ng,ag)and focus_same(ag,bg),'actual independently proven popup rectangles and unchanged focus pre-input')
 f=j['driverFrequency'];agg.must(aa['frequency']==bb['frequency']==f and a['ownerToken']==b['ownerToken']and {k:v for k,v in aa.items()if k not in ('tick','visualDepth')}=={k:v for k,v in bb.items()if k not in ('tick','visualDepth')}and aa['tick']<=bb['tick']and(bb['tick']-aa['tick'])*1000<=500*f,'actual same fresh original app subject/geometry/frequency')
 c=read('arm',j['armSHA256']);cc=proof(c,row,pid,hwnd,x,y,case,ordinal,ready,agg);cg=c['popupGuard']
 agg.must(popup_guard(cg,target,park,agg)is True and focus_same(bg,cg)and c['ownerToken']==b['ownerToken']and cc['frequency']==f and {k:v for k,v in bb.items()if k not in ('tick','visualDepth')}=={k:v for k,v in cc.items()if k not in ('tick','visualDepth')}and bb['tick']<=cc['tick']and(cc['tick']-bb['tick'])*1000<=1000*f,'actual one bounded final fresh same subject/root/geometry/focus')
 import verify_extended_native as ext
 ext.review_physical_state(j['armPhysicalState'],x,y,hwnd,pid,agg,ctrl=modifier=='Ctrl',shift=modifier=='Shift')
 agg.must(agg.held_json_equal(j['armPhysicalState']['native'],native),'actual exact native target at final prep')
 agg.must(all(integer(j[k],1)for k in ('beforeRequestTick','beforeReadTick','afterParkRequestTick','afterParkReadTick','armRequestTick','armReadTick','pressedReadTick','releasedReadTick','finishRequestTick','finishReadTick')) and j['beforeRequestTick']<=aa['tick']<=j['beforeReadTick']<=j['afterParkRequestTick']<=bb['tick']<=j['afterParkReadTick']<=j['armRequestTick']<=cc['tick']<=j['armReadTick']<=physical['down']['tick'],'actual exact requests/read receipts before physical down')
 if modifier!='None':agg.must(j['afterParkReadTick']<=physical['modifierDown']['tick']<=j['armRequestTick'],'actual original modifier prepared after exact park proof and before final arm')
 peer=physical['peerHit'];exact(peer,'proofKind id runtimeId pid hwnd x y visualDepth ownerToken'.split(),agg,'actual exact explicit app visual not UIA ancestry')
 agg.must(peer['proofKind']=='app-visual-v40'and peer['id']==row['id']and peer['runtimeId']==row['runtimeId']and peer['ownerToken']==b['ownerToken']and integer(peer['visualDepth'],0,15)and peer['visualDepth']==cc['visualDepth']and peer['pid']==pid and peer['hwnd']==hwnd and(peer['x'],peer['y'])==(x,y),'actual current exact external row with positive app root proof')
 checkpoints=[]
 for which in ('pressed','released'):
  c=read(which,j[which+'SHA256']);exact(c,'schema caseId stage ordinal ownerToken frequency eventRow popupGuard'.split(),agg,'actual routed checkpoint schema')
  agg.must(c['schema']=='qa-owned-app-visual-checkpoint-v40'and c['caseId']==case and integer(c['stage'],stage,stage)and integer(c['ordinal'],ordinal,ordinal)and c['ownerToken']==b['ownerToken']and integer(c['frequency'],f,f),'actual same app owner checkpoint')
  if which=='pressed':
   pressed_guard=c['popupGuard'];agg.must(popup_guard(pressed_guard,target,park,agg)is True and(focus_same(cg,pressed_guard)or pressed_guard['focusInTarget']is True),'actual routed press popup safety and focus unchanged or exact target')
  else:agg.must(c['popupGuard']is None,'actual release remains event only')
  single(c['eventRow'],cc,kind,modifier,which,agg);checkpoints.append(c['eventRow'])
 e=read('events',j['eventsSHA256']);exact(e,'schema caseId ordinal ownerToken pid hwnd stage detached detachConfirmed complete unsafeObserved firstFailure failureHResult postReleaseTerminalEvents frequency endTick events lastPopupGuard'.split(),agg,'actual final passive events schema')
 agg.must(e['schema']=='qa-owned-app-visual-events-v40'and e['caseId']==case and integer(e['ordinal'],ordinal,ordinal)and e['ownerToken']==b['ownerToken']and integer(e['pid'],pid,pid)and integer(e['hwnd'],hwnd,hwnd)and integer(e['stage'],stage,stage)and e['detached']is True and e['detachConfirmed']is True and e['complete']is True and e['unsafeObserved']is False and e['firstFailure']is None and e['failureHResult']is None and integer(e['postReleaseTerminalEvents'],0,4)and integer(e['frequency'],f,f)and integer(e['endTick'],1)and agg.held_json_equal(e['events'],checkpoints),'actual detached final same immutable routed events')
 agg.must(e['lastPopupGuard']==pressed_guard,'actual final immutable pressed popup proof')
 p,u=checkpoints;d,z=physical['down'],physical['up']
 agg.must(p['PointerId']==u['PointerId']and cc['tick']<=d['tick']<=p['Tick']<=j['pressedReadTick']<=z['tick']<=u['Tick']<=j['releasedReadTick']<=j['finishRequestTick']<=e['endTick']<=j['finishReadTick']and p['Tick']<u['Tick']and(p['Tick']-cc['tick'])*1000<=500*f and(d['tick']-cc['tick'])*1000<=500*f and(e['endTick']-cc['tick'])*1000<=1000*f,'actual physical down/up and routed events checkpoint chronology')
 if modifier!='None':agg.must(j['releasedReadTick']<=physical['modifierUp']['tick'],'actual physical modifier held through routed release')
 return True

def verify_case_ownership(root,case,agg):
 # Each original physical gesture owns a fresh app lease and completes
 # before the next exact gesture request in the same isolated case.
 tokens=set();previous=0
 for ordinal,_ in enumerate(GESTURES[case],1):
  j=agg.read(root,f'node-app-visual-hit-driver-{ordinal}.json',16384)
  b=agg.read(root,f'app-node-hit-{ordinal}-before.json',65536)
  tok=b['ownerToken']
  agg.must(type(tok)is str and re.fullmatch('[0-9a-f]{32}',tok)and tok not in tokens and integer(j['beforeRequestTick'],1)and integer(j['finishReadTick'],1)and previous<j['beforeRequestTick']<=j['finishReadTick'],'actual fresh distinct sequential original gesture owner')
  tokens.add(tok);previous=j['finishReadTick']
 return True
