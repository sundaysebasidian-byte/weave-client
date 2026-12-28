"""Strict isolated diagnostic-only receipt; never creates native60 receipt.
Requires real owned raw case and exact 16 precondition values. No network."""
import argparse,copy,hashlib,importlib.util,json,math,pathlib,sys
import verify_network_settings as v
P=pathlib.Path(__file__).resolve().parent
sp=importlib.util.spec_from_file_location("diagnostic_agg",P/"aggregate-native-raw.py")
a=importlib.util.module_from_spec(sp);sys.modules[sp.name]=a;sp.loader.exec_module(a)
CASE='typed-network-settings-en-wide'
PARENT='3cfed9877330330af56f0df72b1e38297ed209e8'
FIELDS={'Message':str,'Started':int,'Completed':int,'ModelEntries':int,'Validations':int,'Disconnects':int,'AllowedRuns':int,'Committed':str,'Page':str,'Focus':str,'Connected':bool,'SameEndpoint':bool,'SamplingCancellation':bool,'SamplingEndpoint':bool,'Busy':bool,'Forbidden':int,'Requests':int,'TraceFailures':int}
FOCUS={'Unfocused','Keyboard','Programmatic','Pointer'}
PHASES=['before-layout','after-layout','focus-return','after-focus','before-measure']
KEYS={'stage','ordinal','expectedMessage','wantCommitted','observed','failed','focusBeforeWait','focusWaitMs','endpointPresent','port','dnsIndex','dnsDraft','reveal','tick'}
def require(x,m):
 if not x:raise ValueError(m)
def I(x):return type(x)is int
def bounded(x,n):return type(x)is str and len(x)<=n
def failures(s,i,loc='en'):
 require(type(s)is dict and set(s)==set(FIELDS)and all(type(s[k])is t for k,t in FIELDS.items()),'exact pre-final typed fields')
 require(all(0<=s[k]<=10**6 for k,t in FIELDS.items()if t is int)and bounded(s['Message'],1024)and bounded(s['Committed'],4096)and bounded(s['Page'],16)and s['Focus']in FOCUS,'bounded exact precondition values')
 vals=[
 ('message',s['Message']==v.message(i,loc)),('started',s['Started']==1),('completed',s['Completed']==1),
 ('modelEntries',s['ModelEntries']==int(i==6)),('validations',s['Validations']==int(i==6)),('disconnects',s['Disconnects']==int(i==9)),
 ('allowedRuns',s['AllowedRuns']==int(i>=4)),('committed',s['Committed']==(v.GOOD_RULES if i>=2 else '')),
 ('invalidDnsPageFocus',i not in v.FOCUSED_STAGES or (s['Page']=='3'and s['Focus']!='Unfocused')),
 ('connected',s['Connected']is(i==8)),('sameEndpoint',i!=8 or s['SameEndpoint']),
 ('samplingIdle',not s['SamplingCancellation']and not s['SamplingEndpoint']),('busy',not s['Busy']),
 ('forbidden',s['Forbidden']==0),('requests',s['Requests']==0),('traceFailures',s['TraceFailures']==0)]
 return [k for k,ok in vals if not ok]
def snapshot(x,i,loc='en'):
 require(type(x)is dict and set(x)==KEYS and x['stage']==v.NAMES[i] and I(x['ordinal'])and x['ordinal']==i+1,'exact diagnostic stage scope')
 require(x['expectedMessage']==v.message(i,loc) and x['wantCommitted']==(v.GOOD_RULES if i>=2 else ''),'exact diagnostic expectations')
 bad=failures(x['observed'],i,loc)
 require(type(x['failed'])is list and x['failed']==bad,'exact independent diagnostic failure list')
 require(x['focusBeforeWait']in FOCUS and type(x['focusWaitMs'])in (int,float) and math.isfinite(x['focusWaitMs'])and 0<=x['focusWaitMs']<=20000 and type(x['endpointPresent'])is bool and I(x['port']) and 0<=x['port']<=65535 and I(x['dnsIndex'])and -1<=x['dnsIndex']<=16 and bounded(x['dnsDraft'],512)and I(x['tick'])and x['tick']>0,'strict bounded pre-final diagnostic context')
 reveal=x['reveal']
 require(type(reveal)is dict and set(reveal)=={'Rows','Overflow'} and type(reveal['Rows'])is list and len(reveal['Rows'])<=16 and reveal['Overflow']is False,'bounded complete actual focus callback observations')
 require(i in v.FOCUSED_STAGES or reveal['Rows']==[],'no callback in unrelated stage')
 prev=0;current=[]
 for r in reveal['Rows']:
  require(type(r)is dict and set(r)=={'OriginStage','Phase','Tick','Owns','Focus','FocusReturned'} and r['OriginStage']in [v.NAMES[k]for k in v.FOCUSED_STAGES if k<=i] and r['Phase']in PHASES and I(r['Tick'])and prev<=r['Tick']<=x['tick']and r['Tick']>0 and type(r['Owns'])is bool and r['Focus']in FOCUS and ((type(r['FocusReturned'])is bool)if r['Phase']=='focus-return'else r['FocusReturned']is None),'actual callback origin/schema/order')
  if r['OriginStage']==x['stage']:current.append(r)
  prev=r['Tick']
 require([r['Phase']for r in current]==PHASES[:len(current)],'actual current-origin callback prefix')
 for j,r in enumerate(current):
  if j in (0,1,3) and not r['Owns']:require(j==len(current)-1,'current-origin callback continued after ownership loss')
 return bad
def actionproof(x,i,pid,arm,events):
 require(type(x)is dict and set(x)=={'stage','ordinal','input','selected','actualAction','requestObservedTick','invocationReturnedTick'} and x['stage']==v.NAMES[i] and I(x['ordinal'])and x['ordinal']==i+1,'exact driver action journal')
 t=x['requestObservedTick'];u=x['invocationReturnedTick'];require(I(t)and I(u)and 0<t<=arm['tick']<=u and all(I(e['tick'])for e in events),'actual issued/returned chronology')
 p=x['actualAction'];wantId='TypedQaDomainSave'if i<4 else 'NetworkQaReconnect'if i==8 else 'TypedQaConnect';wantName='Validate and save'if i<4 else 'Reconnect and apply'if i==8 else 'Disconnect'if i==9 else 'Connect'
 require(p['id']==wantId and p['name']==wantName and p['type']=='ControlType.Button'and p['pid']==pid and p['enabled']is True and p['offscreen']is False and bounded(p['runtimeId'],512)and p['runtimeId'],'actual owned visible invoked control')
 if i==9:require(x['input']is None and x['selected']is None,'no final edit')
 else:
  q=x['input'];require(type(q)is dict and set(q)=={'peer','value'} and q['value']==v.VALUES[i],'exact actual synthetic input')
  ip=q['peer'];require(ip['id']==('TypedQaDomainInput'if i<4 else'TypedQaCustomDns')and ip['pid']==pid and ip['type']=='ControlType.Edit'and ip['enabled']is True and ip['offscreen']is False and bounded(ip['runtimeId'],512)and ip['runtimeId'],'actual owned input')
  if i<4:require(x['selected']is None,'CIDR independent selection')
  else:
   q=x['selected'];require(type(q)is dict and set(q)=={'combo','selected','alreadySelected'} and type(q['alreadySelected'])is bool,'exact selection proof')
   combo=q['combo'];sel=q['selected'];require(combo['id']=='TypedQaDns'and combo['pid']==sel['pid']==pid and combo['type']=='ControlType.ComboBox'and sel['name']=='Custom DNS'and bounded(combo['runtimeId'],512)and bounded(sel['runtimeId'],512)and combo['runtimeId']and sel['runtimeId']and combo['runtimeId']!=sel['runtimeId'],'actual owned chosen custom DNS')
   if not q['alreadySelected']:require(sel['type']=='ControlType.ListItem'and sel['enabled']is True and sel['offscreen']is False,'actual custom ListItem')
 return t,u
def run(root,mode):
 require(not(root/'native-receipt.json').exists(),'diagnostic cannot produce full native acceptance')
 ad=a.read(root,'diagnostic-admission.json')
 require(ad=={'schema':'settings-diagnostic-admission-v1','diagnosticOnly':True,'productParent':PARENT,'ordinaryDllSha256':'491b8e1188b296ab8df45ab4c6856a3766a91fdee2e90294ec17917d42d5bc0a','target':CASE,'requiredEntireFinalGate':60,'ordinaryCorePreviouslyVerified':1596,'noAcceptanceCredit':True},'exact diagnostic admission')
 m=a.read(root,'case-matrix.json');roster=a.load_roster(a);want=list(a.TRAFFIC)+list(a.TYPED)+list(roster)
 require(m['schema']=='pr273-native-qa-diagnostic-only-v1'and m['diagnosticOnly']is True and m['expected']==want and len(want)==60 and [r['name']for r in m['entries']]==want,'exact diagnostic-only original 60 matrix')
 require(m['passed']==(1 if mode=='green'else 0) and all(r['status']==(('passed'if mode=='green'else'unsafe-stop')if r['name']==CASE else'not-run')for r in m['entries']),'one exact case, no credit for remaining 59')
 case=root/CASE;app=a.read(case,'app-process-final.json');drv=a.read(root,CASE+'-driver.owned-process.json')
 pid=app['ownedProcessId'];require(I(pid)and pid>0 and app['mode']=='network-settings'and app['locale']=='en','actual owned diagnostic process')
 if mode=='green':
  require(a.jobproof(app,drv)==pid,'actual owned normal close/drain')
  proof=a.read(case,'parent-case-proof.json');raw=a.safe_file(case,'typed-refresh-native-trace.jsonl')
  require(proof['case']==CASE and proof['normalDrainVerified']is True and proof['canonicalTraceMatched']is True and proof['traceBytes']==len(raw)and proof['canonicalTraceSHA256']==proof['sourceTraceSHA256']==hashlib.sha256(raw).hexdigest(),'actual canonical trace')
  complete=a.check_extended(case,CASE,pid,a,roster)
  require(complete['actualStages']==10,'entire existing target case strict actual validation')
 else:
  require(drv['started']is True and drv['driverDrained']is True and app['bodyCompleted']is False and app['primaryFailure']is not None,'actual hard-stop preserved')
  complete=None
 ready=a.read(case,'app-ready.json');initial=a.viewport(case,pid);a.typed_ready_peer(case,pid)
 trace=a.trace(case,'typed-refresh-native-trace.jsonl')
 rows=[];first=None;previous=ready
 for i,stage in enumerate(v.NAMES):
  sig=f'settings-{i+1}-{stage}'
  snap=case/('app-'+sig+'-precondition.json');act=case/(sig+'-driver-action.json');end=case/(sig+'-driver-complete.json')
  if not snap.exists():
   require(mode=='red','green cannot omit snapshot')
   first={'stage':stage,'phase':'before-precondition','actionJournalPresent':act.exists()}
   break
  x=a.read(case,snap.name);bad=snapshot(x,i)
  arm=a.read(case,'app-'+sig+'-armed.json');require(arm['stage']==stage and arm['ordinal']==i+1 and arm['expectedAction']==v.action(i) and arm['connected']is(i in (8,9))and arm['syntheticPort']==0,'actual stage arm')
  es=[e for e in trace if type(e['value'])is dict and e['value'].get('stage')==stage]
  require(len(es)>=3 and es[0]['kind']=='network-settings-armed' and es[1]['kind']=='network-settings-action-begin'and any(e['kind']=='network-settings-action-complete'and arm['tick']<=e['tick']<=x['tick']for e in es),'actual pre-final action chronology')
  t,u=actionproof(a.read(case,act.name),i,pid,arm,es)
  require(es[0]['tick']<=arm['tick']<=es[1]['tick']<=x['tick'] and all(es[1]['tick']<=r['Tick']<=x['tick']for r in x['reveal']['Rows']),'same-stage callback chronology')
  if bad or not end.exists():
   require(mode=='red','green cannot contain failed precondition or missing complete evidence')
   require(not end.exists(),'failure cannot claim completed stage')
   first={'stage':stage,'phase':'precondition'if bad else'after-precondition','failed':bad,'preconditionSha256':hashlib.sha256(a.safe_file(case,snap.name)).hexdigest()}
   if bad:
    require(a.read(case,'app-case-failed.json')=={'kind':'InvalidOperationException','message':'Actual settings validation, persistence boundary, focus or synthetic connection state failed'},'actual generic failure bound to captured fields')
   break
  ap=a.read(case,'app-'+sig+'.json');v.stageproof(ap,i,'en')
  curr=a.hashmap(ap);prior=a.hashmap(previous)
  require(all(curr[k]==prior[k]for k in ('subscriptions.bin','app-routes.bin'))and (curr['preferences.bin']!=prior['preferences.bin'])==(i in (2,6)),'actual prior explicit writes only')
  require(ap['durable']['routes']==ready['durable']['routes'],'actual unchanged routes')
  for k,value in ready['durable']['preferences'].items():
   if k not in ('dns','customDns','domainRules'):require(ap['durable']['preferences'][k]==value,'actual unrelated durable preference')
  for name,record in a.records(ready,'durable').items():
   require(a.durable_identity(record)==a.durable_identity(a.records(ap,'durable')[name]),'actual durable subscription identities')
  previous=ap
  r=a.read(case,end.name);actobj=a.read(case,act.name)
  require(all(r[k]==actobj[k]for k in ('stage','input','selected','actualAction','requestObservedTick')) and I(r['captureTick'])and x['tick']<=ap['tick']<=r['captureTick']and u<=r['captureTick'],'actual independent per-stage driver completion')
  shot=a.read(case,sig+'.uia.json')
  require(shot['label']==sig and shot['ownedHwnd']==initial['ownedHwnd'],'exact owned screenshot')
  a.typed_shot_frame(case,pid,shot);a.png(case,sig+'.png',shot['sha256'],shot['width'],shot['height'])
  peers=shot['peers'];require(len(peers)==(3 if i in v.FOCUSED_STAGES else 1),'exact actual visible message screenshot peer count')
  mp=peers[0];require(mp['id']=='TypedQaMessage' and mp['type']=='ControlType.Text' and mp['name']==ap['message']and mp['pid']==pid and mp['offscreen']is False,'exact actual message optical anchor')
  if mode=='green':require(r==a.read(case,'network-settings-checks.json')['rows'][i],'journal equals original strict full target ledger')
  if i in v.FOCUSED_STAGES:
   post=a.read(case,'app-'+sig+'-focus-post.json');last=v.check_app_focus(ap,r,post,sig,pid,initial,ready['frequency']);v.check_driver_focus(ap,r,shot,sig,pid,initial,last,ready['frequency'],a)
  rows.append({'stage':stage,'precondition':'pass','completeJournal':True})
 if mode=='green':require(len(rows)==10 and first is None,'strict complete target only')
 else:require(first is not None and len(rows)<10,'recorded red diagnostic only')
 result={'schema':'settings-diagnostic-v1','diagnosticOnly':True,'noFullNativeAcceptance':True,'target':CASE,'mode':mode,'completedStages':rows,'firstRed':first,'strictCompleteTarget':complete}
 with (root/'settings-diagnostic-receipt.json').open('x',encoding='utf-8')as f:json.dump(result,f,ensure_ascii=False,indent=2);f.write('\n')
 return result
def fixture(i=8):
 s={'Message':v.message(i,'en'),'Started':1,'Completed':1,'ModelEntries':int(i==6),'Validations':int(i==6),'Disconnects':int(i==9),'AllowedRuns':int(i>=4),'Committed':v.GOOD_RULES if i>=2 else '','Page':'3','Focus':'Keyboard','Connected':i==8,'SameEndpoint':i==8,'SamplingCancellation':False,'SamplingEndpoint':False,'Busy':False,'Forbidden':0,'Requests':0,'TraceFailures':0}
 return {'stage':v.NAMES[i],'ordinal':i+1,'expectedMessage':v.message(i,'en'),'wantCommitted':v.GOOD_RULES if i>=2 else '','observed':s,'failed':[],'focusBeforeWait':'Unfocused','focusWaitMs':100.0,'endpointPresent':i==8,'port':0,'dnsIndex':3,'dnsDraft':v.VALUES[i]or'', 'reveal':{'Rows':[],'Overflow':False},'tick':10000}
def selftest():
 positives=negatives=0
 def deny(x,i):
  nonlocal negatives
  try:snapshot(x,i)
  except (ValueError,KeyError,TypeError):negatives+=1;return
  raise AssertionError('invalid diagnostic accepted')
 for i in range(10):
  x=fixture(i);require(snapshot(x,i)==[],'positive stage');positives+=1
  for k,t in FIELDS.items():
   y=copy.deepcopy(x);del y['observed'][k];deny(y,i)
   y=copy.deepcopy(x);y['observed'][k]=None;deny(y,i)
  for k in KEYS:
   y=copy.deepcopy(x);del y[k];deny(y,i)
 for k,val in {'Message':'wrong','Started':0,'Completed':0,'ModelEntries':1,'Validations':1,'Disconnects':1,'AllowedRuns':0,'Committed':'wrong','Page':'0','Focus':'Unfocused','Connected':False,'SameEndpoint':False,'SamplingCancellation':True,'SamplingEndpoint':True,'Busy':True,'Forbidden':1,'Requests':1,'TraceFailures':1}.items():
  y=fixture();y['observed'][k]=val;deny(y,8)
  y['failed']=failures(y['observed'],8);require(len(y['failed'])==1 and snapshot(y,8)==y['failed'],'every adverse exact predicate diagnosed');positives+=1
  y['failed']=['other'];deny(y,8)
 for k,val in [('focusWaitMs',float('nan')),('tick',True),('port',True),('ordinal',True),('endpointPresent',1),('focusBeforeWait','wrong')]:
  y=fixture();y[k]=val;deny(y,8)
 y=fixture();y['reveal']['Rows']=[{'OriginStage':'dns-reconnect','Phase':'before-layout','Tick':10,'Owns':False,'Focus':'Unfocused','FocusReturned':None}]
 require(snapshot(y,8)==[],'valid early callback retirement observation separate from precondition');positives+=1
 y['reveal']['Rows']+=[{'OriginStage':'dns-reconnect','Phase':'after-layout','Tick':20,'Owns':True,'Focus':'Keyboard','FocusReturned':None}]
 deny(y,8)
 y=fixture();y['reveal']['Rows']=[{'OriginStage':'dns-zone','Phase':'before-layout','Tick':10,'Owns':False,'Focus':'Unfocused','FocusReturned':None},{'OriginStage':'dns-reconnect','Phase':'before-layout','Tick':20,'Owns':True,'Focus':'Unfocused','FocusReturned':None}]
 require(snapshot(y,8)==[],'stale previous origin is not attributed to current');positives+=1
 z=copy.deepcopy(y);z['reveal']['Rows'][0]['OriginStage']='dns-disconnect';deny(z,8)
 z=copy.deepcopy(y);z['reveal']['Overflow']=True;deny(z,8)
 z=copy.deepcopy(y);z['reveal']['Rows'][0].pop('OriginStage');deny(z,8)
 print(json.dumps({'syntheticValid':positives,'syntheticRejected':negatives,'strictFields':len(FIELDS),'gatePredicates':16},sort_keys=True))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw-root',type=pathlib.Path);p.add_argument('--mode',choices=['green','red']);p.add_argument('--self-test',action='store_true');n=p.parse_args()
 if n.self_test:selftest()
 else:
  require(n.raw_root is not None and n.mode is not None,'diagnostic scope required');print(json.dumps(run(n.raw_root,n.mode),ensure_ascii=False))
