"""Prospective strict sanitized Share native lifecycle raw verifier.
No actual hosted artifacts are asserted by synthetic self-tests.
"""
import copy,json,re,hashlib
def require(v,m):
 if not v:raise ValueError(m)
def integer(v):return type(v) is int
def boolean(v):return type(v) is bool
def digest(v):return type(v) is str and re.fullmatch('[0-9a-f]{64}',v) is not None
ACT=['ShareQaLibrarySend','ShareQaAddressRefresh','ShareQaGenerate','ShareQaAddress.Selection','ShareQaGenerate','ShareQaCopy','ShareQaAddress.Selection','ShareQaAddressRefresh','ShareQaCopy','ShareQaAddressRefresh','ShareQaAddressRefresh','ShareQaAddress.Selection','ShareQaGenerate','ShareQaReceiveSection','ShareQaReceive','ShareQaSendSection','ShareQaAddressRefresh','ShareQaAddressRefresh','ShareQaAddress.Selection','ShareQaGenerate','ShareQaCopy','ShareQaAddressRefresh']
LABELS=[
 ('cross-page-empty','empty','generate-returned',0),
 ('ambiguous-no-auto','both','refresh',1),
 ('ambiguous-no-listener','both','generate-returned',2),
 ('publish-A','both','generate-returned',4),
 ('copy-current-hash-only','both','copy',5),
 ('different-valid-picker-retains-A','both','refresh',7),
 ('duplicate-copy-revokes-no-clipboard','duplicate','copy',8),
 ('A-drained','duplicate',('refresh','address-retirement-drained','completion-drained'),9),
 ('moved-owner','moved','refresh',10),
 ('publish-new-C','moved','generate-returned',12),
 ('actual-encrypted-one-time-preview','moved','receive-preview',14),
 ('C-natural-drain','moved',('refresh','address-retirement-drained','completion-drained'),16),
 ('A-new-pick','single','refresh',17),
 ('publish-A-again','single','generate-returned',19),
 ('unexpected-read-fault-revokes','unexpected-read-fault','copy',20),
 ('all-owned-listeners-drained','unexpected-read-fault',('refresh','address-retirement-drained','completion-drained'),21)]
STATE_KEYS=set('stage page busy closed selected selectedHost candidates requireExplicit readFailed revision owner publishedHost owned active statusKey statusMatches copyEnabled linkLength linkSha256 linkMatches codeMatches codeVisible codeEmpty qrVisible qrSource actualQrWidth actualQrHeight receivePreviewCount receiveConfirmVisible receivedExactSynthetic inputLinkCleared inputCodeCleared transport forbidden requests traceFailures'.split())
BOOL_KEYS=set('busy closed requireExplicit readFailed owned active statusMatches copyEnabled linkMatches codeMatches codeVisible codeEmpty qrVisible qrSource receiveConfirmVisible receivedExactSynthetic inputLinkCleared inputCodeCleared'.split())
COUNTERS=set('constructors completed completedSuccessfully disposalRecorded drained failedDisposals copies lastCopySha256 receiveAttempts'.split())
OWNERS={'synthetic-A':'127.0.0.1','synthetic-B':'127.0.0.2','synthetic-C':'127.0.0.1'}
RETIRED='旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。'
def state(s):
 require(type(s) is dict and set(s)==STATE_KEYS,'strict sanitized state roster')
 require(all(boolean(s[k]) for k in BOOL_KEYS),'actual boolean values')
 require(s['stage'] in {'clear','refresh','generate-returned','published','old-completion-ignored','completion-drained','address-retirement-drained','stop','copy','receive-preview','ready'},'known actual event stage')
 require(s['page'] in ('1','5'),'exact own Library/Share page')
 require(s['owner'] is None or OWNERS.get(s['owner'])==s['publishedHost'],'synthetic published identity')
 require(s['selected'] is None or OWNERS.get(s['selected'])==s['selectedHost'],'synthetic picker identity')
 require((s['owner'] is None)==(s['publishedHost'] is None) and (s['selected'] is None)==(s['selectedHost'] is None),'identity pair')
 require(type(s['candidates']) is list and len(s['candidates'])<=2 and len({x.get('owner') for x in s['candidates']})==len(s['candidates']),'distinct synthetic choices')
 for c in s['candidates']:require(set(c)=={'owner','host'} and c['owner'] in OWNERS and OWNERS[c['owner']]==c['host'],'exact synthetic projection choice')
 require(not s['owned'] or (s['owner'] is not None and integer(s['revision']) and s['revision']>0),'actual owned publication generation')
 require(s['owned'] or (s['owner'] is None and s['revision'] is None),'no phantom owner')
 require(not s['active'] or s['owned'],'active requires owned')
 require(s['statusKey'] in {'尚未开始分享','正在准备分享…','旧分享地址已改变或无法确认，旧链接已撤销。请确认网络后重新生成。','旧链接已撤销，但通道关闭尚未确认。','分享通道已关闭（已传送、超时或连接中断）。如接收未完成，请重新生成。','所选网络地址已改变，请重新选择后再分享。','正在停止分享…','分享已停止'},'exact finite nonsecret localized key')
 require(integer(s['linkLength']) and 0<=s['linkLength']<=1024 and ((s['linkLength']==0 and s['linkSha256'] is None)or(s['linkLength']>0 and digest(s['linkSha256']))),'bounded hash only')
 import math
 require(all(type(s[k]) in (int,float) and math.isfinite(s[k]) and s[k]>=0 for k in ('actualQrWidth','actualQrHeight')),'finite nonnegative actual QR geometry')
 for k in ('forbidden','requests','traceFailures'):require(integer(s[k]) and s[k]==0,'no actual external actions/evidence error')
 require(integer(s['receivePreviewCount']) and 0<=s['receivePreviewCount']<=1,'synthetic preview roster')
 t=s['transport'];require(type(t) is dict and set(t)==COUNTERS,'exact sanitized transport counts')
 require(all(integer(t[k]) and t[k]>=0 for k in COUNTERS-{'lastCopySha256'}),'strict transport integers')
 require(t['constructors']<=3 and t['completedSuccessfully']<=t['completed']<=t['constructors'] and t['drained']<=t['disposalRecorded']<=t['constructors'] and t['failedDisposals']==0 and t['copies']<=1 and t['receiveAttempts']<=1,'actual contained bounded transport')
 require((t['copies']==0 and t['lastCopySha256'] is None)or(t['copies']==1 and digest(t['lastCopySha256'])),'no raw copy payload')
def closed(s,n):
 require(s['transport']['constructors']==n and not s['owned'] and not s['active'] and not s['copyEnabled'] and s['linkLength']==0 and s['linkSha256'] is None and s['codeEmpty'] and not s['codeVisible'] and not s['qrVisible'] and not s['qrSource'],'fully revoked actual visible controls')
def duplicate_revoked(s,prior_copy_sha):
 state(s);closed(s,1)
 require(s["requireExplicit"] is False and s["readFailed"] is False and s["selected"]=="synthetic-B" and
         s["selectedHost"]=="127.0.0.2" and s["candidates"]==[{"owner":"synthetic-B","host":"127.0.0.2"}],
         "actual explicitly selected surviving B remains current, without new implicit selection")
 require(s["owner"] is None and s["revision"] is None and s["publishedHost"] is None and
         s["transport"]["copies"]==1 and s["transport"]["lastCopySha256"]==prior_copy_sha and
         s["statusKey"]==RETIRED,"ambiguous published A really revoked, no stale copy")
def active(s,n,owner):
 require(s['transport']['constructors']==n and s['owner']==owner and s['publishedHost']=='127.0.0.1' and s['owned'] and s['active'] and s['copyEnabled'] and s['linkMatches'] and s['codeMatches'] and s['codeVisible'] and s['qrVisible'] and s['qrSource'] and s['statusMatches'] and digest(s['linkSha256']) and s['linkLength']>0,'actual active invitation shape and owner')
def drained(s,n):
 closed(s,n);require(s['transport']['completedSuccessfully']==n and s['transport']['completed']==n and s['transport']['disposalRecorded']==n and s['transport']['drained']==n,'fully completed actual owned listeners')
def verify(trace,summary,pid,hwnd):
 require(integer(pid) and pid>0 and integer(hwnd) and hwnd>0,'actual contained owner')
 require(type(summary) is dict and set(summary)=={'frequency','checks','actions','phases','qrBounds','finalToastBefore','finalToastAfter'} and integer(summary['frequency']) and summary['frequency']>0,'exact driver proof schema')
 require(type(summary['actions']) is list and [a.get('id') for a in summary['actions']]==ACT,'exact owned action order')
 aticks=[]
 for a in summary['actions']:
  require(set(a)=={'id','pid','hwnd','tick','runtimeId','type'} and integer(a['pid']) and a['pid']==pid and integer(a['hwnd']) and a['hwnd']==hwnd and integer(a['tick']) and a['tick']>0 and type(a['runtimeId']) is str and len(a['runtimeId'])>0,'owned actual action anchor')
  expected='ControlType.ListItem' if a['id'].endswith('.Selection') else 'ControlType.MenuItem' if a['id']=='ShareQaLibrarySend' else 'ControlType.Button' if not a['id'].endswith('Section') else None
  require(expected is None or a['type']==expected,'actual action peer type')
  aticks.append(a['tick'])
 require(all(a<b for a,b in zip(aticks,aticks[1:])),'actual action monotonic order')
 phases=summary['phases'];phase_order=['empty','both','duplicate','moved','single','unexpected-read-fault'];phase_actions=[0,1,8,10,17,20]
 require(type(phases) is list and [x.get('phase')for x in phases]==phase_order,'exact atomic phase sequence')
 previous='';last_tick=0
 for phase,record,idx in zip(phase_order,phases,phase_actions):
  payload=phase.encode('ascii')
  require(set(record)=={'previous','phase','tick','bytes','sha256'} and record['previous']==previous and integer(record['bytes']) and record['bytes']==len(payload) and record['sha256']==hashlib.sha256(payload).hexdigest() and integer(record['tick']) and last_tick<record['tick']<aticks[idx] and (idx==0 or record['tick']>aticks[idx-1]),'actual atomic bounded phase receipt')
  previous=phase;last_tick=record['tick']
 selected=[];prior_tick=0;life={}
 for e in trace:
  require(type(e) is dict and set(e)=={'kind','operation','tick','value'} and integer(e['operation']) and e['operation']==0 and integer(e['tick']) and e['tick']>=prior_tick and e['tick']>0,'actual closed Share trace/no profile refresh')
  prior_tick=e['tick']
  require(e['kind'] in {'share-actual-state','fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','ambient-network-check-suppressed','disconnect-system-proxy-recover-skipped','closed-http-handler'},'unexpected Share evidence, refresh or external action')
  if e['kind'] not in {'share-actual-state','ambient-network-check-suppressed'}:
   life.setdefault(e['kind'],[]).append(e['tick'])
  if e['kind']=='share-actual-state':state(e['value']);selected.append(e)
  elif e['kind']=='fresh-synthetic-seed':
   require(type(e['value']) is dict and set(e['value'])=={'profiles','nodes','routes','preferences'} and all(integer(e['value'][k]) for k in ('profiles','nodes','routes')) and e['value']=={'profiles':3,'nodes':4,'routes':1,'preferences':True} and e['value']['preferences'] is True,'exact synthetic seed metadata')
  else:require(e['value'] is None,'no hidden raw payload in closed fixture status')
 require(selected and selected[0]['value']['stage'] in ('ready','refresh','clear'),'actual initial Share trace')
 required_life=['fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','disconnect-system-proxy-recover-skipped','closed-http-handler']
 require(set(life)==set(required_life) and all(len(life[k])==1 for k in required_life),'exact actual seed/load/disconnect/HTTP disposal lifecycle')
 seed,init,runtime,disconnect,close=[life[k][0] for k in required_life]
 ready=[e['tick'] for e in selected if e['value']['stage']=='ready']
 require(len(ready)==1 and seed<=init<=runtime<=ready[0]<aticks[0] and disconnect<=close,'actual ordered fresh seed/load/ready and disconnect/disposal')
 require(type(summary['checks']) is list and len(summary['checks'])==len(LABELS),'exact16 actual check roster')
 states=[];last=-1
 for c,(label,phase,stage,action_idx) in zip(summary['checks'],LABELS):
  require(type(c) is dict and set(c)=={'label','phase','index','tick','actionTick','state'} and c['label']==label and c['phase']==phase and integer(c['index']) and last<c['index']<len(selected),'exact ordered unique stage receipts')
  e=selected[c['index']];last=c['index']
  require(c['state']==e['value'] and integer(c['tick']) and c['tick']==e['tick'] and integer(c['actionTick']) and c['actionTick']==aticks[action_idx] and c['tick']>=c['actionTick'],'exact raw state/action causal link')
  require(c['tick']<aticks[action_idx+1] if action_idx+1<len(aticks) else True,'stage before subsequent observed action')
  require(c['state']['stage'] in (stage if isinstance(stage,tuple) else (stage,)),'actual stage kind')
  require(c['state']['page']=='5' and not c['state']['closed'],'actual Share page')
  states.append(c['state'])
 for ph,preceding in zip(phases[1:],(0,5,7,11,13)):
  require(ph['tick']>summary['checks'][preceding]['tick'],'phase changes only after preceding completed observed state')
 q=states
 require(aticks[-1]<summary['checks'][-1]['tick']<=disconnect and summary['checks'][-1]['tick']<=close,'actual teardown after final Share action/check')
 for i in (0,1,2):closed(q[i],0)
 require(not q[0]['candidates'] and q[0]['selected'] is None,'cross page no listener')
 require(q[1]['requireExplicit'] and q[1]['selected'] is None and q[2]['selected'] is None and {x['owner']for x in q[1]['candidates']}=={'synthetic-A','synthetic-B'},'actual ambiguity no auto')
 active(q[3],1,'synthetic-A');active(q[4],1,'synthetic-A');active(q[5],1,'synthetic-A')
 h=q[3]['linkSha256'];r=q[3]['revision']
 require(q[3]['selected']=='synthetic-A' and q[5]['selected']=='synthetic-B' and all(x['linkSha256']==h and x['revision']==r for x in q[3:6]),'other valid choice retains exact published A')
 require(q[3]['transport']['copies']==0 and q[4]['transport']['copies']==1 and q[4]['transport']['lastCopySha256']==h and q[5]['transport']['copies']==1,'explicit actual valid copy hash only')
 duplicate_revoked(q[6],h)
 drained(q[7],1);closed(q[8],1);require(any(c['owner']=='synthetic-C' for c in q[8]['candidates']),'actual reassigned choice observed')
 active(q[9],2,'synthetic-C');require(q[9]['revision']>r and q[9]['linkSha256']!=h,'new exact C generation')
 require(q[10]['receivePreviewCount']==1 and q[10]['receiveConfirmVisible'] and q[10]['receivedExactSynthetic'] and q[10]['inputLinkCleared'] and q[10]['inputCodeCleared'] and q[10]['transport']['receiveAttempts']==1,'actual encrypted receive preview')
 drained(q[11],2);closed(q[12],2);active(q[13],3,'synthetic-A')
 require(q[13]['revision']>q[9]['revision'] and len({h,q[9]['linkSha256'],q[13]['linkSha256']})==3,'distinct new A invitation')
 closed(q[14],3);require(q[14]['readFailed'] and q[14]['transport']['copies']==1 and q[14]['statusKey']==RETIRED,'unexpected read failure safely revokes')
 drained(q[15],3);require(q[15]['statusKey']==RETIRED,'final revocation status remains honest');require(q[15]['inputLinkCleared'] and q[15]['inputCodeCleared'] and q[15]['transport']['receiveAttempts']==1 and q[15]['transport']['copies']==1,'final actual safe visible state')
 require(all(q[i]['transport']['constructors']<=q[i+1]['transport']['constructors'] and q[i]['transport']['copies']<=q[i+1]['transport']['copies'] and q[i]['transport']['receiveAttempts']<=q[i+1]['transport']['receiveAttempts'] for i in range(len(q)-1)),'monotone exact lifecycle counts')
 require(all(not s['active'] or s['publishedHost']=='127.0.0.1' for s in (e['value'] for e in selected)),'never real private bind')
 # Physical native live QR proof does not retain pixels, text or invitation.
 import math
 def num(x):return type(x) in (int,float) and math.isfinite(x)
 qr=summary['qrBounds'];qr_labels=['publish-A','publish-new-C','publish-A-again']
 require(type(qr) is list and [z.get('label')for z in qr]==qr_labels,'exact live QR geometry roster')
 qr_ids=[]
 for z,label,ci in zip(qr,qr_labels,(3,9,13)):
  require(set(z)=={'label','pid','hwnd','id','runtimeId','type','left','top','width','height','frame','coverage','pane','descendantMatches','probeTick'} and z['id']=='ShareQaQr' and z['type']=='ControlType.Image' and integer(z['pid']) and z['pid']==pid and integer(z['hwnd']) and z['hwnd']==hwnd and type(z['runtimeId']) is str and bool(z['runtimeId']) and integer(z['descendantMatches']) and z['descendantMatches']==1,'actual owned visible QR peer')
  require(integer(z['probeTick']) and summary['checks'][ci]['tick']<=z['probeTick']<aticks[LABELS[ci][3]+1],'actual live QR probe before next actual action')
  f=z['frame'];p=z['pane'];cover=z['coverage']
  require(f.get('owner')==pid and integer(f.get('owner')) and num(f.get('dpi')) and f['dpi']>0,'exact owned QR frame')
  require(set(p)=={'id','pid','runtimeId','type','offscreen','left','top','width','height'} and p['id']=='TypedQaScroll' and p['type']=='ControlType.Pane' and integer(p['pid']) and p['pid']==pid and p['offscreen'] is False and type(p['runtimeId']) is str and bool(p['runtimeId']),'actual owned QR pane')
  require(all(num(o[k])for o in (p,z)for k in ('left','top','width','height')) and all(o['width']>0 and o['height']>0 for o in (p,z)) and all(num(f[k])for k in ('left','top','right','bottom')),'actual positive finite QR geometry')
  expect={'left':max(f['left'],p['left']),'top':max(f['top'],p['top']),'right':min(f['right'],p['left']+p['width']),'bottom':min(f['bottom']-math.ceil(28*f['dpi']/96)-2,p['top']+p['height']),'direction':'Fit'}
  require(cover==expect and z['left']>=cover['left'] and z['top']>=cover['top'] and z['left']+z['width']<=cover['right'] and z['top']+z['height']<=cover['bottom'],'actual QR in conservative physical owned frame and pane')
  qr_ids.append(z['runtimeId'])
 def toast(t):
  require(type(t) is dict and set(t)=={'elapsedMilliseconds','ownedHwnd','frame','messages','dismiss'} and integer(t['ownedHwnd']) and t['ownedHwnd']==hwnd and t['frame'].get('owner')==pid and num(t['elapsedMilliseconds']) and 0<=t['elapsedMilliseconds']<=2200,'actual owned bounded toast proof')
  require(type(t['messages']) is list and len(t['messages'])<=1 and all(m.get('name')=='' and integer(m.get('pid')) and m.get('pid')==pid and m.get('id')=='TypedQaMessage' and m.get('type')=='ControlType.Text' and type(m.get('runtimeId')) is str and bool(m['runtimeId']) for m in t['messages']),'actual final unobstructed toast')
  require(type(t['dismiss']) is list and len(t['dismiss'])<=1 and all(integer(b.get('pid')) and b.get('pid')==pid and b.get('id')=='MessageClose' and b.get('type')=='ControlType.Button' and b.get('name') in ('Dismiss','关闭提示') and type(b.get('runtimeId')) is str and bool(b['runtimeId']) for b in t['dismiss']),'actual owned dismiss peer')
  require(not t['messages'] or not t['dismiss'] or t['messages'][0].get('runtimeId')!=t['dismiss'][0].get('runtimeId'),'no toast identity alias')
 toast(summary['finalToastBefore']);toast(summary['finalToastAfter'])
 require(summary['finalToastBefore']['frame']==summary['finalToastAfter']['frame'],'same actual revoked screenshot frame around optical capture')
 # Final canonical raw (after actual app Job exit), not just last selected state:
 final=selected[-1]['value'];drained(final,3)
 require(final['inputLinkCleared'] and final['inputCodeCleared'],'final canonical no live invitation')
 return {'actualSelectedChecks':16,'actualActionReceipts':len(ACT),'realLoopbackShareBodies':1,'clipboardWrites':0,'realPrivateNIC':False}
def fixture():
 trace=[];checks=[];actions=[];h='a'*64;h2='b'*64;h3='c'*64
 for i,name in enumerate(ACT):
  typ='ControlType.ListItem' if name.endswith('.Selection') else 'ControlType.MenuItem' if name=='ShareQaLibrarySend' else 'ControlType.Group' if name.endswith('Section') else 'ControlType.Button'
  actions.append(dict(id=name,pid=9,hwnd=5,tick=100+i*100,runtimeId='1:9:'+str(i+1),type=typ))
 for i,(lab,phase,stage,ix) in enumerate(LABELS):
  owner='synthetic-A' if i in (3,4,5,13) else 'synthetic-C' if i==9 else None
  n=0 if i<3 else 1 if i<9 else 2 if i<13 else 3
  if i in (3,4,5,9,13):completed=n-1
  elif i in (6,7,8,10,11,12,14,15):completed=n
  else:completed=0
  sh=h if i in (3,4,5) else h2 if i==9 else h3 if i==13 else None
  rev=1 if i in (3,4,5) else 3 if i==9 else 5 if i==13 else None
  state={k:False for k in BOOL_KEYS}
  state.update(stage=stage[0] if isinstance(stage,tuple) else stage,page='5',selected=None,selectedHost=None,candidates=[],requireExplicit=i in (1,2),readFailed=i>=14,revision=rev,owner=owner,publishedHost=OWNERS.get(owner),owned=owner is not None,active=owner is not None,statusKey=RETIRED if i in (6,14,15) else '尚未开始分享',statusMatches=owner is not None,copyEnabled=owner is not None,linkLength=100 if owner else 0,linkSha256=sh,linkMatches=owner is not None,codeMatches=owner is not None,codeVisible=owner is not None,codeEmpty=owner is None,qrVisible=owner is not None,qrSource=owner is not None,actualQrWidth=280,actualQrHeight=280,receivePreviewCount=int(i>=10),receiveConfirmVisible=i>=10,receivedExactSynthetic=i>=10,inputLinkCleared=True,inputCodeCleared=True,forbidden=0,requests=0,traceFailures=0,transport=dict(constructors=n,completed=completed,completedSuccessfully=completed,disposalRecorded=completed,drained=completed,failedDisposals=0,copies=int(i>=4),lastCopySha256=h if i>=4 else None,receiveAttempts=int(i>=10)))
  if i in (1,2,3,4,5):state['candidates']=[dict(owner=k,host=OWNERS[k]) for k in ('synthetic-A','synthetic-B')]
  if i in (6,7):state['candidates']=[dict(owner='synthetic-B',host=OWNERS['synthetic-B'])]
  if i in (8,9):state['candidates']=[dict(owner=k,host=OWNERS[k]) for k in ('synthetic-B','synthetic-C')]
  sel='synthetic-B' if i in (5,6,7) else owner
  if sel:state['selected']=sel;state['selectedHost']=OWNERS[sel]
  tick=actions[ix]['tick']+25
  trace.append(dict(kind='share-actual-state',operation=0,tick=tick,value=state))
  checks.append(dict(label=lab,phase=phase,index=i,tick=tick,actionTick=actions[ix]['tick'],state=copy.deepcopy(state)))
 # An initial ready receipt is omitted in this synthetic shape; first raw
 # generate-returned would be rejected; prepend proper initial fixture.
 ready=copy.deepcopy(trace[0]);ready['tick']=10;ready['value']['stage']='ready';ready['value']['page']='1'
 trace.insert(0,ready)
 trace[:0]=[dict(kind='fresh-synthetic-seed',operation=0,tick=1,value=dict(profiles=3,nodes=4,routes=1,preferences=True)),
           dict(kind='initial-system-proxy-recover-skipped',operation=0,tick=2,value=None),
           dict(kind='runtime-recovery-skipped',operation=0,tick=3,value=None)]
 trace.extend([dict(kind='disconnect-system-proxy-recover-skipped',operation=0,tick=100001,value=None),
               dict(kind='closed-http-handler',operation=0,tick=100002,value=None)])
 for c in checks:c['index']+=1
 frame=dict(left=0,top=0,right=800,bottom=700,owner=9,dpi=96)
 pane=dict(id='TypedQaScroll',pid=9,runtimeId='1:9:300',type='ControlType.Pane',offscreen=False,left=0,top=50,width=800,height=700)
 qr=[]
 for ci in (3,9,13):
  qr.append(dict(label=LABELS[ci][0],pid=9,hwnd=5,id='ShareQaQr',runtimeId='1:9:301',type='ControlType.Image',left=100,top=100,width=280,height=280,frame=copy.deepcopy(frame),coverage=dict(left=0,top=50,right=800,bottom=670,direction='Fit'),pane=copy.deepcopy(pane),descendantMatches=1,probeTick=checks[ci]['tick']+10))
 toast=dict(elapsedMilliseconds=100,ownedHwnd=5,frame=frame,messages=[],dismiss=[])
 phases=[];previous=''
 for phase,idx in zip(('empty','both','duplicate','moved','single','unexpected-read-fault'),(0,1,8,10,17,20)):
  phases.append(dict(previous=previous,phase=phase,tick=actions[idx]['tick']-25,bytes=len(phase),sha256=hashlib.sha256(phase.encode()).hexdigest()))
  previous=phase
 return trace,dict(frequency=10000000,actions=actions,checks=checks,phases=phases,qrBounds=qr,finalToastBefore=copy.deepcopy(toast),finalToastAfter=copy.deepcopy(toast))
def atick_for_last(t):return max(e['tick'] for e in t if e['kind']=='share-actual-state')
if __name__=='__main__':
 t,s=fixture();verify(t,s,9,5);print('synthetic exact positive PASS')
 def sync(i,fn):
  t,s=fixture();selected=[e for e in t if e['kind']=='share-actual-state'];fn(selected[i+1]['value']);s['checks'][i]['state']=copy.deepcopy(selected[i+1]['value']);return t,s
 mutants=[
  ('duplicate-copy',lambda:sync(6,lambda v:v['transport'].update(copies=2))),
  ('duplicate-wrong-selected-A',lambda:sync(6,lambda v:v.update(selected='synthetic-A',selectedHost='127.0.0.1'))),
  ('duplicate-unselected-requires-explicit',lambda:sync(6,lambda v:v.update(selected=None,selectedHost=None,requireExplicit=True))),
  ('duplicate-extra-candidate',lambda:sync(6,lambda v:v['candidates'].append(dict(owner='synthetic-C',host=OWNERS['synthetic-C'])))),
  ('duplicate-stale-copy-hash',lambda:sync(6,lambda v:v['transport'].update(lastCopySha256='f'*64))),
  ('duplicate-new-listener',lambda:sync(6,lambda v:v['transport'].update(constructors=2))),
  ('duplicate-retained-link',lambda:sync(6,lambda v:v.update(linkLength=100,linkSha256='a'*64,qrVisible=True))),
  ('duplicate-read-error',lambda:sync(6,lambda v:v.update(readFailed=True))),
  ('ambiguous-unselected-must-not-auto-choose',lambda:sync(1,lambda v:v.update(selected='synthetic-B',selectedHost='127.0.0.2',requireExplicit=False))),
  ('invalid-actual-qualifier',lambda:sync(3,lambda v:v.update(copyEnabled=1))),
  ('wrong-active-host',lambda:sync(3,lambda v:v.update(publishedHost='192.168.74.11'))),
  ('old-host-edited',lambda:sync(5,lambda v:v.update(linkSha256='d'*64))),
  ('stale-new-generation',lambda:sync(9,lambda v:v.update(revision=1))),
  ('same-new-A-link',lambda:sync(13,lambda v:v.update(linkSha256='b'*64))),
  ('no-actual-preview',lambda:sync(10,lambda v:v.update(receivedExactSynthetic=False))),
  ('raw-secret-field',lambda:sync(3,lambda v:v.update(rawInvite='fake-secret'))),('secret-hidden-status',lambda:sync(3,lambda v:v.update(statusKey='fake-secret'))),
  ('lost-drain',lambda:sync(15,lambda v:v['transport'].update(drained=2))),
  ('no-clear-final',lambda:sync(15,lambda v:v.update(inputLinkCleared=False))),
  ('wrong-owner',lambda:sync(3,lambda v:v.update(owner='synthetic-B',publishedHost='127.0.0.2'))),
 ]
 for label,build in mutants:
  tt,ss=build()
  try:verify(tt,ss,9,5)
  except ValueError:print(label,'DENY')
  else:raise AssertionError(label)
 for label,fn in [('missing-check',lambda t,s:s['checks'].pop()),('raw-index-mismatch',lambda t,s:s['checks'][3].update(index=2)),('stale-action-time',lambda t,s:s['checks'][3].update(actionTick=1)),('wrong-action-pid',lambda t,s:s['actions'][0].update(pid=10)),('wrong-action-id',lambda t,s:s['actions'][0].update(id='Wrong')),('tampered-phase-hash',lambda t,s:s['phases'][2].update(sha256='0'*64)),('phase-before-previous-stage',lambda t,s:s['phases'][2].update(tick=s['actions'][7]['tick']+1)),('missing-live-QR',lambda t,s:s['qrBounds'].pop()),('QR-clipped',lambda t,s:s['qrBounds'][0].update(top=600)),('QR-pane-alias',lambda t,s:s['qrBounds'][0]['pane'].update(offscreen=True)),('QR-fabricated-clip',lambda t,s:s['qrBounds'][0]['coverage'].update(bottom=900)),('toast-obscures',lambda t,s:s['finalToastAfter'].update(messages=[dict(name='opaque message',pid=9,id='TypedQaMessage',type='ControlType.Text')])),('extra-forbidden',lambda t,s:t.append(dict(kind='forbidden-real-call',operation=0,tick=100003,value={}))),('incomplete-final-raw',lambda t,s:t.append(dict(kind='share-actual-state',operation=0,tick=100003,value=copy.deepcopy(next(e['value'] for e in t if e['kind']=='share-actual-state' and e['value']['active'])))))]:
  tt,ss=fixture();fn(tt,ss)
  try:verify(tt,ss,9,5)
  except ValueError:print(label,'DENY')
  else:raise AssertionError(label)
 for label,fn in [
  ('missing-actual-disposal',lambda t:t.pop()),
  ('missing-disconnect',lambda t:t.pop(-2)),
  ('duplicate-disposal',lambda t:t.append(copy.deepcopy(t[-1]))),
  ('secret-close-payload',lambda t:t[-1].update(value={'unexpected':1})),
  ('wrong-early-order',lambda t:t[0].update(kind='runtime-recovery-skipped')),
  ('wrong-late-order',lambda t:t[-1].update(tick=9)),
  ('fake-closed-before-last-action',lambda t:t[-2].update(tick=atick_for_last(t)-1)),
 ]:
  tt,ss=fixture();fn(tt)
  try:verify(tt,ss,9,5)
  except ValueError:print(label,'DENY')
  else:raise AssertionError(label)
 print('1 synthetic complete +33 negative controls only; native unexecuted')
