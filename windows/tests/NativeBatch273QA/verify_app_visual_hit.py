"""Target-only V34 actual app visual hit and real event evidence.
This explicitly distinguishes app-side visual ancestry from external UIA ancestry.
Never provides full-native credit or substitutes a synthetic event.
"""
import math,re
CASE='typed-node-quality-selection-zh-compact'
PREFIX='node-quality-7-invalid-hit-'
def integer(v,a=-(2**31),b=2**63-1):return type(v)is int and a<=v<=b
def number(v):return type(v)in(int,float)and math.isfinite(v)and abs(v)<=10000000
def exact(q,keys,agg,msg):agg.must(type(q)is dict and set(q)==set(keys),msg)
def proof(p,row,pid,hwnd,x,y,agg):
 exact(p,'schema caseId stage tag ownerToken phase errorHResult proved sameCurrentReference evidence'.split(),agg,'exact app visual proof schema')
 agg.must(p['schema']=='qa-owned-app-visual-hit-v1'and p['caseId']==CASE and integer(p['stage'],7,7)and p['tag']=='TypedQa-bad' and type(p['ownerToken'])is str and re.fullmatch('[0-9a-f]{32}',p['ownerToken'])and p['phase']=='matched'and p['errorHResult']is None and p['proved']is True and p['sameCurrentReference']is True,'actual preceding app topmost reference proof')
 q=p['evidence'];exact(q,'recordId pid hwnd scale left top right bottom x y localX localY rowX rowY rowWidth rowHeight visualDepth tick frequency'.split(),agg,'actual visual evidence schema')
 agg.must(type(q['recordId'])is str and 1<=len(q['recordId'])<=128 and integer(q['pid'],1,2**31-1)and q['pid']==pid and integer(q['hwnd'],1)and q['hwnd']==hwnd and all(integer(q[k],-2**31,2**31-1)for k in ('left','top','right','bottom','x','y'))and all(number(q[k])for k in ('scale','localX','localY','rowX','rowY','rowWidth','rowHeight'))and q['scale']>0 and q['rowWidth']>0 and q['rowHeight']>0 and integer(q['visualDepth'],0,15)and integer(q['tick'],1)and integer(q['frequency'],1),'actual app current owned visual numeric evidence')
 agg.must((q['left'],q['top'],q['right'],q['bottom'])==(round(row['left']),round(row['top']),round(row['left']+row['width']),round(row['top']+row['height']))and (q['x'],q['y'])==(x,y)and q['left']<x<q['right']and q['top']<y<q['bottom']and q['rowX']<q['localX']<q['rowX']+q['rowWidth']and q['rowY']<q['localY']<q['rowY']+q['rowHeight'],'actual same app/external rectangle and exact physical midpoint')
 return q
def event_proof(p,after,physical,agg):
 exact(p,'schema ownerToken pid hwnd stage detached detachConfirmed complete unsafeObserved firstFailure failureHResult postReleaseTerminalEvents frequency endTick events'.split(),agg,'actual passive event receipt schema')
 q=after['evidence'];d,u=physical['down'],physical['up']
 agg.must(p['schema']=='qa-owned-app-visual-events-v1'and p['ownerToken']==after['ownerToken']and integer(p['pid'],1)and p['pid']==physical['ownedPid']and integer(p['hwnd'],1)and p['hwnd']==physical['ownedHwnd']and integer(p['stage'],7,7)and p['detached']is True and p['detachConfirmed']is True and p['complete']is True and p['unsafeObserved']is False and p['firstFailure']is None and p['failureHResult']is None and integer(p['postReleaseTerminalEvents'],0,4) and integer(p['frequency'],1)and p['frequency']==q['frequency']and integer(p['endTick'],1)and type(p['events'])is list and len(p['events'])==2,'actual original passive event pair and confirmed detach')
 for e in p['events']:
  exact(e,'Kind PointerId Mouse Left Right Ctrl Shift Alt X Y Tick SourceDepth SameCurrentRow Valid'.split(),agg,'actual event receipt strict shape')
  agg.must(integer(e['PointerId'],1,2**32-1)and integer(e['X'],-2**31,2**31-1)and integer(e['Y'],-2**31,2**31-1)and (e['X'],e['Y'])==(q['x'],q['y'])and integer(e['Tick'],1)and integer(e['SourceDepth'],0,15)and e['Mouse']is True and e['Right']is False and e['Ctrl']is False and e['Shift']is False and e['Alt']is False and e['SameCurrentRow']is True and e['Valid']is True,'actual genuine current row pointer event semantic')
 a,b=p['events']
 agg.must(a['Kind']=='pressed'and b['Kind']=='released'and a['Left']is True and b['Left']is False and a['PointerId']==b['PointerId']and integer(d['tick'],1)and integer(u['tick'],1)and q['tick']<=d['tick']<=a['Tick']<=u['tick']<=b['Tick']<=p['endTick']and a['Tick']<b['Tick']and (d['tick']-q['tick'])*1000<=500*q['frequency']and (p['endTick']-q['tick'])*1000<=1000*q['frequency'],'actual external physical Down/Up joined to genuine press/release and fresh app proof')
 return {'eventCount':2,'pointerId':a['PointerId'],'afterReleaseTerminalEvents':p['postReleaseTerminalEvents']}
def original_physical_delivery(physical,row,pid,hwnd,x,y,agg):
 # In a downstream-red diagnostic, do not claim scoped physical delivery
 # just because the app event pair exists. Retain all existing real driver
 # count/state/owner/modifier/action assertions before any scoped credit.
 import verify_extended_native as ext
 exact(physical,'schema ordinal phase completed failurePhase kind modifier ownedPid ownedHwnd row nativeHit peerHit initial modifierDown down up modifierUp action cleanup'.split(),agg,'actual full original native pointer journal')
 agg.must(physical['schema']=='node-native-input-v28'and integer(physical['ordinal'],1,1)and physical['kind']=='Left'and physical['modifier']=='None'and physical['cleanup']is None and physical['modifierDown']is None and physical['modifierUp']is None,'actual original unmodified Left pointer only')
 i,d,u,act=(physical[k]for k in ('initial','down','up','action'))
 exact(i,'x y read left right ctrl shift alt'.split(),agg,'actual initial native state')
 agg.must(integer(i['x'],-2**31,2**31-1)and integer(i['y'],-2**31,2**31-1)and (i['x'],i['y'])==(x,y)and i['read']is True and all(i[k]is False for k in ('left','right','ctrl','shift','alt')),'actual physical initial cursor and all keys')
 exact(d,'tick inputCount held state'.split(),agg,'actual original down journal');exact(u,'tick inputCount released state keysAfter'.split(),agg,'actual original up journal')
 agg.must(integer(d['inputCount'],1,1)and integer(u['inputCount'],1,1)and d['held']is True and u['released']is True and integer(d['tick'],1)and integer(u['tick'],1),'actual real one down and one up original button state')
 ext.review_physical_state(d['state'],x,y,hwnd,pid,agg);ext.review_physical_state(u['state'],x,y,hwnd,pid,agg,left=True);ext.review_physical_keys(u['keysAfter'],agg)
 exact(act,'row kind modifier ownedHwnd ownedPid x y start end'.split(),agg,'actual original action chronology and scope')
 agg.must(act['kind']=='Left'and act['modifier']=='None'and integer(act['ownedHwnd'],1)and act['ownedHwnd']==hwnd and integer(act['ownedPid'],1)and act['ownedPid']==pid and integer(act['x'],-2**31,2**31-1)and integer(act['y'],-2**31,2**31-1)and (act['x'],act['y'])==(x,y)and agg.held_json_equal(act['row'],row)and integer(act['start'],1)and integer(act['end'],1)and act['start']<=d['tick']<=u['tick']<=act['end'],'actual original exact physically delivered action')
def verify(root,physical,green,agg,join_stage=True):
 agg.must(type(join_stage)is bool,"explicit physical-only vs full case stage join")
 agg.must(root.name==CASE,'isolated exact target only')
 ready=agg.read(root,'app-ready.json');agg.must(ready['mode']=='node-quality-selection'and ready['view']['locale']=='zh'and ready['view']['layout']=='compact'and ready['view']['theme']=='Dark','exact native diagnostic app target')
 row=physical['row'];pid=physical['ownedPid'];hwnd=physical['ownedHwnd'];x=round(row['left']+row['width']/2);y=round(row['top']+row['height']/2)
 agg.must(integer(pid,1,2**31-1)and integer(hwnd,1)and row['pid']==pid and row['id']=='TypedQa-bad'and row['type']=='ControlType.ListItem'and row['enabled']is True and row['offscreen']is False and type(row['runtimeId'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',row['runtimeId']),'actual exact current owned external row')
 j=agg.read(root,'node-app-visual-hit-driver.json',16384)
 exact(j,'schema driverFrequency ownedPid ownedHwnd x y nativeBefore managedBefore beforeSHA256 nativeAfterPark managedAfterPark afterParkSHA256 eventsSHA256 phase beforeInputProved completed'.split(),agg,'exact driver app visual journal')
 agg.must(j['schema']=='node-app-visual-hit-driver-v1'and integer(j['ownedPid'],1)and j['ownedPid']==pid and integer(j['ownedHwnd'],1)and j['ownedHwnd']==hwnd and integer(j['x'],-2**31,2**31-1)and integer(j['y'],-2**31,2**31-1)and (j['x'],j['y'])==(x,y)and type(j['beforeInputProved'])is bool and j['completed']is green,'actual synthetic driver scope')
 agg.must(integer(ready.get('frequency'),1) and integer(j['driverFrequency'],1) and j['driverFrequency']==ready['frequency'],'actual ready and driver exact same QPC frequency')
 native=physical['nativeHit'];exact(native,'x y hit root foreground pid'.split(),agg,'actual original native coordinate')
 agg.must((native['x'],native['y'])==(x,y)and integer(native['hit'],1)and native['root']==native['foreground']==hwnd and native['pid']==pid and agg.held_json_equal(j['nativeBefore'],native),'actual original same native root/foreground and owned external hit')
 keys='id name pid type enabled offscreen runtimeId left top width height'.split();expected={k:row[k]for k in keys}
 def read(suffix,h):
  n='app-'+PREFIX+suffix+'.json';raw=agg.safe_file(root,n,65536);agg.must(type(h)is str and re.fullmatch('[0-9a-f]{64}',h)and agg.digest(raw)==h,'actual immutable app '+suffix+' bytes joined driver');return agg.read(root,n,65536)
 def before_after():
  agg.must(agg.held_json_equal(j['managedBefore'],expected)and agg.held_json_equal(j['managedAfterPark'],expected)and agg.held_json_equal(j['nativeAfterPark'],native),'actual same external managed/native anchors pre and post park')
  a=read('before',j['beforeSHA256']);b=read('after-park',j['afterParkSHA256']);aa=proof(a,row,pid,hwnd,x,y,agg);bb=proof(b,row,pid,hwnd,x,y,agg)
  agg.must(aa['frequency']==bb['frequency']==ready['frequency']==j['driverFrequency'],'actual same ready/driver/both app anchor QPC frequency')
  agg.must(a['ownerToken']==b['ownerToken'] and aa['recordId']==bb['recordId'] and {k:v for k,v in aa.items()if k not in ('tick','visualDepth')}=={k:v for k,v in bb.items()if k not in ('tick','visualDepth')} and aa['tick']<=bb['tick'] and (bb['tick']-aa['tick'])*1000<=500*bb['frequency'],'actual fresh owned same reference before and after parking')
  return b
 if green:
  agg.must(j['phase']=='matched'and j['beforeInputProved'] is True and physical['completed'] is True and physical['phase']=='delivered' and physical['failurePhase'] is None,'actual original physical delivery only after positive app proof')
  original_physical_delivery(physical,row,pid,hwnd,x,y,agg)
  b=before_after();q=b['evidence'];peer=physical['peerHit'];exact(peer,'proofKind id runtimeId pid hwnd x y visualDepth ownerToken'.split(),agg,'explicit app visual not UIA ancestry')
  agg.must(peer['proofKind']=='app-visual-v1'and peer['id']==row['id']and peer['runtimeId']==row['runtimeId']and peer['ownerToken']==b['ownerToken']and integer(peer['visualDepth'],0,15)and peer['visualDepth']==q['visualDepth']and peer['pid']==pid and peer['hwnd']==hwnd and (peer['x'],peer['y'])==(x,y),'actual same external row plus actual app visual ancestry')
  ev=event_proof(read('events',j['eventsSHA256']),b,physical,agg)
  stage_join=False
  if join_stage or (root/'app-node-quality-7-invalid.json').is_file():
   final=agg.read(root,'app-node-quality-7-invalid.json');agg.must(final['selectedProfile']==q['recordId'],'actual app event target is same synthetic current record selected by original stage');stage_join=True
  return {'phase':'matched','beforeInputProved':True,'actualEventPair':ev,'actualStageSelectionJoined':stage_join,'frequency':j['driverFrequency'],'source':'app-visual-v1','noFullGateCredit':True}
 else:
  agg.must(physical['completed'] is False and physical['failurePhase']==physical['phase'] and agg.held_json_equal(physical.get('failureAppVisual'),j),'actual first physical failure and same raw journal')
  if j['beforeInputProved'] is False:
   agg.must(all(physical[k]is None for k in ('peerHit','down','up','modifierDown','modifierUp','action','cleanup')),'actual before input hard stop; parking alone not mouse click')
   agg.must(j['phase'] in ('before','after-park'),'actual incomplete before/after park proof')
  else:before_after()
  return {'phase':j['phase'],'beforeInputProved':j['beforeInputProved'],'actualDownCount':None if physical['down'] is None else physical['down']['inputCount'],'actualUpCount':None if physical['up'] is None else physical['up']['inputCount'],'source':'app-visual-v1','noFullGateCredit':True}
