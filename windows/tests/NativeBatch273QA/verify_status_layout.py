"""New status/native layout mode strict raw proof; source-only until actual runner.
Integrate into next versioned parent only after independent review."""
import math,copy
NAMES=['unavailable','unknown','ready','notrequested','systemproxy','disconnected','settings']
FAMILIES=['NotConfigured','Unknown','AddressReady','NotRequested','Unknown','None','None']
# Exact production Appearance default palette (index0), actual source
# Appearance.cs plus MainWindow.Appearance.cs mapping type.
COLORS={'Light':{'caution':[255,157,93,0],'sun':[255,155,98,84],'faint':[255,169,178,187]},'Dark':{'caution':[255,232,199,122],'sun':[255,230,178,168],'faint':[255,92,97,104]}}
def color(theme,i):return COLORS[theme]['caution' if i<2 else 'sun' if i<=4 else 'faint']
def must(v,s):
 if not v:raise ValueError(s)
def integer(x):return type(x)is int
def numeric(x):return type(x)in (int,float) and math.isfinite(x)
def expected(locale,stage):
 en=locale=='en';auto='Auto' if en else '自动'
 warnings={'unavailable':'IPv6 TUN unavailable' if en else 'IPv6 TUN 不可用','unknown':'IPv6 TUN status unconfirmed' if en else 'IPv6 TUN 状态未确认'}
 warn=warnings.get(stage,'');connected=stage not in ('disconnected','settings')
 txt=(warn+' · '+auto if warn else auto)if connected else ('Disconnected' if en else '未连接')
 tip=(auto+' · '+('IPv6 TUN unavailable; check system IPv6 and reconnect' if en else 'IPv6 TUN 不可用，检查系统 IPv6 后重连'))if stage=='unavailable' else auto+' · '+warn if stage=='unknown' else None
 return txt,tip,warn,auto,('On window close' if en else '点击关闭按钮时')
def textproof(x,want,trim_ok=False):
 must(type(x)is dict and set(x)=={'text','trimmed','fontSize','width','height','box'} and x['text']==want and type(x['trimmed'])is bool and (trim_ok or not x['trimmed']),'actual exact native text and trim state')
 must(all(numeric(x[k]) and x[k]>0 for k in ('fontSize','width','height')) and type(x['box'])is dict and set(x['box'])=={'x','y','width','height'} and all(numeric(v)for v in x['box'].values()) and x['box']['width']>0 and x['box']['height']>0,'actual finite measured native text bounds')
def applied_identity(x,connected,requires_tun,profile_id,node_count,routing_mode,draft_tun):
 must(type(x)is dict and set(x)=={'source','kind','profileId','profileName','nodeCount','nodeUnset','sameSelectedRecord','usesTun','draftTun','providerCount','providerNodes','endpointMatches','preview','routingMode'},'exact applied synthetic identity schema')
 must(x['source']==('Applied' if connected else 'Draft') and x['kind']=='Automatic' and x['profileId']==profile_id and x['profileName']=='QA Good' and integer(x['nodeCount']) and x['nodeCount']==node_count,'actual correct applied automatic vs disconnected draft identity')
 must(x['nodeUnset']is True and x['sameSelectedRecord']is True and x['endpointMatches']is True and x['preview']is connected and x['usesTun']is (requires_tun if connected else draft_tun) and x['draftTun']is draft_tun and x['routingMode']==routing_mode,'actual selected record/endpoint/preview/mode identity')
 must(integer(x['providerCount']) and x['providerCount']==(1 if connected else 0) and integer(x['providerNodes']) and x['providerNodes']==(node_count if connected else 0),'actual exactly matched synthetic provider binding, no transport')

# Strict additional actual full-span product geometry and exact per-stage
# applied/draft tooltip scope. Bounds are live app root DIPs, not UIA slot
# substitutions; the original independent DWM optical peer checks stay intact.
BOX_KEYS={'content','header','body','title','caption','state','knot'}
LAYOUT_KEYS=BOX_KEYS|{'padLeft','padTop','padRight','padBottom','compact','ownedHeader','ownedBody','ownedTitle','ownedCaption','ownedKnot','headerRow','headerSpan','bodyRow','knotRow','glowRow','knotVisible','glowVisible','titleFont','captionFont','stateFont','titleLines','captionLines','stateLines','titleWrap','captionWrap','stateWrap','stateText','stateTrimmed','titleText','titleTrimmed','captionText','captionTrimmed','titleHelp','captionHelp'}
def actual_box(b):
 must(type(b)is dict and set(b)=={'x','y','width','height'} and all(numeric(v)for v in b.values()) and b['width']>0 and b['height']>0,'actual finite positive layout box')
 return b
def near(a,b):return numeric(a)and numeric(b)and abs(a-b)<=2
def close_box(a,b):return all(near(a[k],b[k])for k in ('x','y','width','height'))
def right(a):return a['x']+a['width']
def bottom(a):return a['y']+a['height']
def contains(a,b):return b['x']>=a['x']-2 and b['y']>=a['y']-2 and right(b)<=right(a)+2 and bottom(b)<=bottom(a)+2
def full_help(i,locale):
 en=locale=='en';auto='Auto'if en else'自动';connected=i<=4
 eyebrow=(('Applied default exit'if en else'已应用的默认出口')+' · 'if connected else'')+'AUTO · QA Good'
 state=('Connected'if en else'已连接') if connected else('Disconnected'if en else'未连接')
 if not connected:return state,auto,eyebrow
 note='This is the applied default exit for this session. Routing rules may use other paths; editing the selectors does not immediately change the connection.'if en else'这是本次连接已应用的默认出口。分流规则可选择其他路径；编辑选择器不会立即更改连接。'
 text=auto+' · QA Good · '+('TUN'if i<=3 else('System proxy'if en else'系统代理'))+'\n'+note
 return state,text,text
def measured_layout(q,i,locale,layout,x):
 if i==6:
  must(q is None,'no off-page fabricated hero geometry');return
 must(type(q)is dict and set(q)==LAYOUT_KEYS,'exact actual header layout schema')
 compact=layout=='compact'
 must(q['compact']is compact and q['knotVisible']is (not compact) and q['glowVisible']is (not compact) and all(q[k]is True for k in ('ownedHeader','ownedBody','ownedTitle','ownedCaption','ownedKnot')),'actual owned named hero topology and responsive art state')
 for k,v in {'headerRow':0,'headerSpan':2,'bodyRow':1,'knotRow':1,'glowRow':1,'titleLines':2,'captionLines':2,'stateLines':2}.items():must(integer(q[k])and q[k]==v,'actual exact separated rows, span and bounded wrap')
 for k,v in {'padLeft':24 if compact else 34,'padTop':22 if compact else 30,'padRight':16,'padBottom':22 if compact else 30,'captionFont':12,'stateFont':15}.items():must(numeric(q[k])and q[k]==v,'actual unchanged readable padding/font')
 must(numeric(q['titleFont'])and 34<=q['titleFont']<=(54 if compact else 92)and q['titleFont']==x['heroTitle']['fontSize'] and q['captionFont']==x['heroEyebrow']['fontSize'] and all(q[k]=='Wrap'for k in ('titleWrap','captionWrap','stateWrap')),'actual measured headline fit and wrapping')
 state,th,ch=full_help(i,locale)
 must(q['stateTrimmed']is False and q['stateText']==state and q['titleTrimmed']is False and q['captionTrimmed']is False and q['titleText']==x['heroTitle']['text'] and q['captionText']==x['heroEyebrow']['text'] and q['titleHelp']==th and q['captionHelp']==ch,'actual exact full hero text/no-trim and tooltip scope before and after real capture')
 c,h,b,t,e,st=[actual_box(q[k])for k in ('content','header','body','title','caption','state')]
 must(near(h['x'],c['x']+q['padLeft'])and near(h['y'],c['y']+q['padTop'])and near(right(h),right(c)-q['padRight'])and near(b['x'],h['x'])and near(b['y'],bottom(h))and near(bottom(b),bottom(c)-q['padBottom']),'actual full-width header and separate body with unchanged padding')
 must(contains(h,e)and contains(h,st)and contains(b,t)and close_box(t,x['heroTitle']['box'])and close_box(e,x['heroEyebrow']['box']),'actual measured visible text boxes bind exact layout; no clipping within named owners')
 if compact:must(q['knot']is None and right(b)<=right(h)+2,'actual collapsed compact art and body within header span')
 else:
  k=actual_box(q['knot'])
  must(k['x']>=right(b)-2 and near(right(k),right(h))and k['y']>=bottom(h)-2 and bottom(k)<=bottom(b)+2,'actual wide knot remains in its separate lower-right row')
def stable_layout(before,after):
 if before is None or after is None:
  must(before is None and after is None,'no fabricated layout across offpage capture');return
 must(set(before)==set(after)==LAYOUT_KEYS and all(before[k]==after[k]for k in LAYOUT_KEYS-BOX_KEYS),'actual exact stable topology, fields, tooltip across ACK')
 for k in BOX_KEYS:
  a,b=before[k],after[k]
  if a is None or b is None:must(a is None and b is None,'actual no art identity swap across ACK')
  else:must(close_box(actual_box(a),actual_box(b)),'actual stable geometry across owned capture ACK')
def post_layout_proof(captures,actual,rows,locale,layout,pid,hwnd):
 must(type(captures)is list and len(captures)==7 and len(actual)==len(rows)==7,'actual exact seven postcapture entries')
 for i,(post,x,row)in enumerate(zip(captures,actual,rows)):
  must(type(post)is dict and set(post)=={'stage','ordinal','signal','page','processId','hwnd','tick','layoutProof'}and
       post['stage']==x['stage']==NAMES[i]and integer(post['ordinal'])and post['ordinal']==i+1 and post['signal']==x['signal'] and post['page']==x['page'] and
       integer(post['processId'])and post['processId']==pid and integer(post['hwnd'])and post['hwnd']==hwnd and integer(post['tick'])and
       row['captureTick']<=post['tick']<=row['postObservedTick']and(i==6 or row['postObservedTick']<rows[i+1]['requestObservedTick']),'actual same stage/token/owner after capture before next processed stage')
  measured_layout(post['layoutProof'],i,locale,layout,x);stable_layout(x['layoutProof'],post['layoutProof'])
def stageproof(x,i,locale,layout,theme,pid,hwnd,profile_id='b52e0de7549e4a59',node_count=2,routing_mode='Rule',draft_tun=False):
 stage=NAMES[i];signal=f'status-{i+1}-{stage}';st,tip,warning,auto,close=expected(locale,stage)
 must(x['stage']==stage and integer(x['ordinal']) and x['ordinal']==i+1 and x['signal']==signal and x['page']==('3' if stage=='settings' else '0'),'exact current actual stage/page')
 must(integer(x['processId'])and x['processId']==pid and integer(x['hwnd']) and x['hwnd']==hwnd and integer(x['tick']) and x['tick']>0,'actual owner and tick')
 must(x['locale']==locale and x['layout']==layout and x['theme']==theme and integer(x['themeIndex']) and x['themeIndex']==0 and all(numeric(x[k]) and x[k]>0 for k in ('clientWidth','clientHeight','scale','threshold')) and x['threshold']==720 and (x['clientWidth']<720)==(layout=='compact'),'actual locale/theme/layout width')
 must(x['connected'] is (i<=4) and x['requiresTun'] is (i<=3) and x['family']==FAMILIES[i] and integer(x['port']) and x['port']==0 and x['sampling'] is False,'actual synthetic no transport state')
 applied_identity(x['appliedIdentity'],i<=4,i<=3,profile_id,node_count,routing_mode,draft_tun)
 must(all(integer(x[k])and x[k]==0 for k in ('forbidden','requests','traceFailures')),'no real calls or raw failures')
 textproof(x['status'],st,trim_ok=bool(warning))
 must(x['tooltip']==tip and type(x['ancestorHitTestVisible'])is bool,'actual full tooltip property and recorded hit-test flag')
 must(numeric(x['warningWidth']) and x['warningWidth']>=0 and ((x['warningWidth']>0 and x['warningWidth']<=x['status']['width']+0.5)if warning else x['warningWidth']==0),'actual warning-first room includes ellipsis')
 must(x['dotMatches'] is True and all(type(x[k])is list and len(x[k])==4 and all(integer(v) and 0<=v<=255 for v in x[k]) and x[k]==color(theme,i) for k in ('actualDot','expectedDot')),'actual caution/sun/faint brush matches measured value')
 if i!=6:
  textproof(x['heroTitle'],auto);textproof(x['heroEyebrow'],(('Applied default exit' if locale=='en'else'已应用的默认出口')+' · ' if i<=4 else '')+'AUTO · QA Good')
  must(layout!='compact' or x['heroTitle']['fontSize']<=54,'actual compact font bounded')
  must(x['closeLabel'] is None,'actual page-specific receipt')
 else:
  textproof(x['closeLabel'],close);must(x['heroTitle'] is None and x['heroEyebrow'] is None,'actual settings-only receipt')
 measured_layout(x['layoutProof'],i,locale,layout,x)
 return signal
def verify(root,case,pid,locale,layout,theme,agg):
 # Actual common typed proof must remain; this mode declares theme explicitly.
 must(not (root/'app-status-layout-red.json').exists() and not (root/'app-status-layout-red.json').is_symlink(),'red-only pre-reset status diagnostic can never earn PASS')
 ready=agg.read(root,'app-ready.json');rh=agg.hashmap(ready);vr=agg.records(ready,'view');dr=agg.records(ready,'durable');agg.pref_semantics(ready);agg.typed_ready_peer(root,pid)
 g=vr['QA Good'];other=dr['QA Good'];profile_id=g['Id'];node_count=len(g['nodes']);pref=ready['durable']['preferences'];mode=pref['mode'];draft_tun=pref['tun'];routing_mode={0:'Rule',1:'Global'}.get(mode)
 must(profile_id=='b52e0de7549e4a59' and profile_id==other['Id'] and [(n['Id'],n['Name'])for n in g['nodes']]==[(n['Id'],n['Name'])for n in other['nodes']]==[('4f194cae1a88','fixed-main'),('3d89be3269cb','fixed-chain')] and node_count==2 and integer(mode) and routing_mode is not None and type(draft_tun)is bool,'exact owned actual ready-record and persisted draft mode')
 v=ready['view'];must(ready['mode']=='status-layout' and v['theme']==theme and v['locale']==locale and v['layout']==layout and (v['clientWidthDip']<720)==(layout=='compact') and v['clientHeightDip']>0 and v['compactThresholdDip']==720 and all(integer(v[k]) and v[k]==0 for k in ('requests','forbidden','traceFailures')),'actual safe startup')
 initial=agg.viewport(root,pid);hwnd=initial['ownedHwnd'];summary=agg.read(root,'status-layout-checks.json')
 must(type(summary)is dict and set(summary)=={'frequency','rows','complete'} and integer(summary['frequency']) and summary['frequency']>0 and summary['frequency']==ready['frequency'] and type(summary['rows'])is list and len(summary['rows'])==7,'exact owned driver stage ledger')
 rows=summary['rows'];actual=[]
 sigs={'viewport-ready.ack':b'viewport-ready'}
 for i,stage in enumerate(NAMES):
  sig=f'status-{i+1}-{stage}';x=agg.read(root,'app-'+sig+'.json');stageproof(x,i,locale,layout,theme,pid,hwnd,profile_id,node_count,routing_mode,draft_tun);actual.append(x)
  row=rows[i];must(set(row)=={'stage','signal','requestObservedTick','captureTick','postObservedTick','heroBefore','heroAfter'} and row['stage']==stage and row['signal']==sig and integer(row['requestObservedTick']) and integer(row['captureTick']) and integer(row['postObservedTick']) and 0<row['requestObservedTick']<=x['tick']<=row['captureTick']<=row['postObservedTick'] and (i==0 or rows[i-1]['postObservedTick']<row['requestObservedTick']),'actual ordered command/action/exact app state/capture')
  shot=agg.read(root,sig+'.uia.json');must(shot['label']==sig and shot['ownedHwnd']==hwnd and len(shot['peers'])==1,'actual full owned screenshot anchor');p=shot['peers'][0]
  want=x['closeLabel']['text'] if stage=='settings' else x['status']['text'];expected_id='StatusQaCloseLabel' if stage=='settings' else 'StatusQaPillText'
  must(p['id']==expected_id and p['name']==want and p['type']=='ControlType.Text' and p['pid']==pid and p['offscreen'] is False and p['page']==x['page'] and p['visibleAtProbe'] is True,'actual exact visible owned semantic text')
  agg.held_screenshot_proof(shot,p,pid,stage=='settings',initial);frame=agg.typed_shot_frame(root,pid,shot);agg.png(root,sig+'.png',shot['sha256'],shot['width'],shot['height'])
  if stage=='settings':must(row['heroBefore']==row['heroAfter']==[],'no fabricated offpage hero')
  else:
   must(agg.held_json_equal(row['heroBefore'],row['heroAfter']) and len(row['heroBefore'])==2,'actual pre/post hero peer continuity')
   for pp,id,want in zip(row['heroBefore'],('StatusQaHeroTitle','StatusQaHeroEyebrow'),(x['heroTitle']['text'],x['heroEyebrow']['text'])):
    must(pp['id']==id and pp['type']=='ControlType.Text' and pp['name']==want and pp['pid']==pid and pp['offscreen'] is False and type(pp['runtimeId'])is str and bool(pp['runtimeId']),'actual native hero text peer');agg.absolute_peer(pp,frame)
   must(len({pp['runtimeId']for pp in row['heroBefore']+[p]})==3,'distinct actual UIA identities')
  sigs[sig+'.request']=sig.encode('ascii');sigs[sig+'.ack']=(sig+'-captured').encode('ascii')
 complete=agg.read(root,'app-status-layout-complete.json')
 must(complete==summary['complete'] and set(complete)=={'stages','syntheticPortZero','forbidden','requests','postCaptures'} and integer(complete['stages'])and complete['stages']==7 and complete['syntheticPortZero'] is True and all(integer(complete[k]) and complete[k]==0 for k in ('forbidden','requests')),'actual completed closed no transport')
 post_layout_proof(complete['postCaptures'],actual,rows,locale,layout,pid,hwnd)
 must([agg.read(root,'app-'+x['signal']+'-post.json')for x in actual]==complete['postCaptures'],'exact independent per-stage postcapture receipts observed by driver')
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl')
 allowed={'status-layout-actual','fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','ambient-network-check-suppressed','disconnect-system-proxy-recover-skipped','closed-http-handler'}
 must(all(set(e)=={'kind','tick','operation','value'}and e['kind'] in allowed and integer(e['operation'])and e['operation']==0 for e in tr),'closed actual status lifecycle')
 evs=[e for e in tr if e['kind']=='status-layout-actual'];got=[e['value']for e in evs];must(got==actual and all(x['tick']<=event['tick']<=row['captureTick'] for x,event,row in zip(actual,evs,rows)),'actual canonical exact stage receipts and timing')
 life=['fresh-synthetic-seed','initial-system-proxy-recover-skipped','runtime-recovery-skipped','disconnect-system-proxy-recover-skipped','closed-http-handler']
 events=[]
 for k in life:
  ev=[e for e in tr if e['kind']==k];must(len(ev)==1,'exact actual startup/close event '+k);events.append(ev[0])
 seed,init,runtime,disconnect,closed=events
 must(seed['value']=={'profiles':3,'nodes':4,'routes':1,'preferences':True} and all(e['value']is None for e in events[1:])and seed['tick']<=init['tick']<=runtime['tick']<actual[0]['tick']<=actual[-1]['tick']<=complete['postCaptures'][-1]['tick']<=disconnect['tick']<=closed['tick'],'actual distinct seed/skip/disposal order')
 must(all(e['value']is None for e in tr if e['kind']=='ambient-network-check-suppressed'),'no ambient data')
 post=agg.read(root,'post-close-durable-hashes.json')
 must(post['caseName']==case and post['mode']=='status-layout' and post['synthetic']is True and post['drained']is True and post['actualJobDrain']is True and set(post['hashes'])==set(rh) and all(type(h)is str and len(h)==64 and all(c in '0123456789abcdef'for c in h)for h in post['hashes'].values()),'actual close and durable hashes')
 for name in ('subscriptions.bin','app-routes.bin'):must(post['hashes'][name]==rh[name],'no profile or rule write')
 agg.check_ipc_signals(root,sigs)
 # A bound ToolTip string is not proof of actual hover access. The exact
 # present product parent is not hit-test visible; root must separately
 # accept actual user interaction improvement before making that claim.
 return {'actualStatusStages':7,'actualAppliedAutomaticStages':5,'actualDisconnectedDraftStages':2,'actualSyntheticPortZero':True,'actualMeasuredHeaderAndBodyAcrossCapture':True,'actualExactBoundHeroTooltips':True,'boundTooltipOnly':True,'physicalTooltipInteractionProven':False,'nativeScreenshotsRequireIndependentOptical':True}
def fixture(i,locale,layout,theme):
 stage=NAMES[i];st,tip,warn,auto,close=expected(locale,stage)
 def tp(text):return dict(text=text,trimmed=False,fontSize=32,width=300,height=22,box=dict(x=10,y=10,width=300,height=22))
 x=dict(stage=stage,ordinal=i+1,signal=f'status-{i+1}-{stage}',page='3'if i==6 else'0',processId=5,hwnd=9,tick=20+i,
 locale=locale,layout=layout,theme=theme,clientWidth=600 if layout=='compact'else 900,clientHeight=700,threshold=720,scale=1,themeIndex=0,
 connected=i<=4,requiresTun=i<=3,family=FAMILIES[i],port=0,sampling=False,forbidden=0,requests=0,traceFailures=0,status=tp(st),tooltip=tip,
 ancestorHitTestVisible=False,warningWidth=200 if warn else 0,dotMatches=True,actualDot=color(theme,i).copy(),expectedDot=color(theme,i).copy(),
 heroTitle=tp(auto)if i!=6 else None,heroEyebrow=tp((('Applied default exit'if locale=='en'else'已应用的默认出口')+' · 'if i<=4 else'')+'AUTO · QA Good')if i!=6 else None,closeLabel=tp(close)if i==6 else None,
 appliedIdentity=dict(source='Applied'if i<=4 else'Draft',kind='Automatic',profileId='b52e0de7549e4a59',profileName='QA Good',nodeCount=2,nodeUnset=True,sameSelectedRecord=True,usesTun=i<=3,draftTun=False,providerCount=1 if i<=4 else 0,providerNodes=2 if i<=4 else 0,endpointMatches=True,preview=i<=4,routingMode='Rule'))
 if i==6:x['layoutProof']=None;return x
 compact=layout=='compact'
 def box(a,b,w,h):return dict(x=a,y=b,width=w,height=h)
 c=box(80,60,528 if compact else 509,300 if compact else 340)
 h=box(104 if compact else 114,82 if compact else 90,488 if compact else 459,42)
 b=box(h['x'],bottom(h),480 if compact else 258,bottom(c)-(22 if compact else 30)-bottom(h))
 t=box(b['x'],b['y']+14,150 if compact else 183,65 if compact else 110)
 e=box(h['x']+54,h['y']+20,h['width']-54,16);stb=box(h['x']+54,h['y']+1,h['width']-54,18)
 art=None if compact else box(right(h)-193,b['y']+15,193,193)
 state,th,ch=full_help(i,locale)
 x['heroTitle'].update(fontSize=54 if compact else 92,width=t['width'],height=t['height'],box=t.copy())
 x['heroEyebrow'].update(fontSize=12,width=e['width'],height=e['height'],box=e.copy())
 x['layoutProof']=dict(content=c,header=h,body=b,title=t,caption=e,state=stb,knot=art,padLeft=24 if compact else 34,padTop=22 if compact else 30,padRight=16,padBottom=22 if compact else 30,
  compact=compact,ownedHeader=True,ownedBody=True,ownedTitle=True,ownedCaption=True,ownedKnot=True,headerRow=0,headerSpan=2,bodyRow=1,knotRow=1,glowRow=1,knotVisible=not compact,glowVisible=not compact,
  titleFont=x['heroTitle']['fontSize'],captionFont=12,stateFont=15,titleLines=2,captionLines=2,stateLines=2,titleWrap='Wrap',captionWrap='Wrap',stateWrap='Wrap',stateText=state,stateTrimmed=False,titleText=x['heroTitle']['text'],titleTrimmed=False,captionText=x['heroEyebrow']['text'],captionTrimmed=False,titleHelp=th,captionHelp=ch)
 return x
if __name__=='__main__':
 positives=neg=0
 for locale in ('en','zh'):
  for layout in ('compact','wide'):
   for theme in ('Dark','Light'):
    for i in range(7):
     x=fixture(i,locale,layout,theme);stageproof(x,i,locale,layout,theme,5,9);positives+=1
     changes=[('family','Other'),('port',1),('sampling',True),('requests',False),('theme','Other'),('ordinal',0),('dotMatches',False),('themeIndex',1),('tooltip','wrong'),('processId',6),('warningWidth',500)]
     for k,val in changes:
      bad=copy.deepcopy(x);bad[k]=val
      try:stageproof(bad,i,locale,layout,theme,5,9)
      except ValueError:neg+=1
      else:raise AssertionError((locale,layout,theme,i,k))
     bad=copy.deepcopy(x);bad['actualDot']=bad['expectedDot']=[255,0,1,2]
     try:stageproof(bad,i,locale,layout,theme,5,9)
     except ValueError:neg+=1
     else:raise AssertionError('correlated wrong palette')
     bad=copy.deepcopy(x);bad['heroTitle'if i!=6 else'closeLabel']['trimmed']=True
     try:stageproof(bad,i,locale,layout,theme,5,9)
     except ValueError:neg+=1
     else:raise AssertionError('optical trim negative')
     for k,val in [('source','Unknown'),('source','Draft' if i<=4 else 'Applied'),('kind','Fixed'),('profileId','different-record'),('profileName','QA Other'),('nodeCount',3),('nodeCount',True),('nodeUnset',False),('sameSelectedRecord',False),('usesTun',not x['appliedIdentity']['usesTun']),('usesTun',1),('draftTun',True),('providerCount',2 if i<=4 else 1),('providerCount',True),('providerNodes',3 if i<=4 else 2),('providerNodes',False),('endpointMatches',False),('preview',i>4),('routingMode','Direct')]:
      bad=copy.deepcopy(x);bad['appliedIdentity'][k]=val
      try:stageproof(bad,i,locale,layout,theme,5,9)
      except ValueError:neg+=1
      else:raise AssertionError((locale,layout,theme,i,k,'identity'))
     if i!=6:
      bad=copy.deepcopy(x);bad['heroEyebrow']['text']='AUTO · QA Good' if i<=4 else ('Applied default exit' if locale=='en'else'已应用的默认出口')+' · AUTO · QA Good'
      try:stageproof(bad,i,locale,layout,theme,5,9)
      except ValueError:neg+=1
      else:raise AssertionError('connected applied vs idle draft eyebrow')
 print(f'{positives} pure synthetic predicate positives + {neg} negatives, no native execution')
