"""One exact diagnostic-only owned prefix, NOT full native acceptance.
No raw exception message, clipboard, invite, password, UIA red tree or private screenshot.
"""
from pathlib import Path
import argparse,sys,importlib.util,json,re
import verify_features as feat
HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('exact_import_diag_agg',HERE/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(spec);sys.modules[spec.name]=agg;spec.loader.exec_module(agg)
CASE='typed-import-ingress-en-wide';MODE='import-ingress'
SITES=['case-start','stage1-request','stage1-armed','stage1-actual','stage1-ack','stage2-request','stage2-armed','navigate-begin','navigate-end','find-begin','find-end','held-begin','held-end','refind-begin','refind-end','focusability-probed','setfocus-begin','setfocus-end','focus-assert-begin','focus-assert-end','peer-begin','peer-end','hwnd-begin','hwnd-end','foreground-begin','foreground-end','foreground-assert-end','send-begin','send-end','paste-returned','done-begin','done-end','receipt-begin','receipt-end','stage2-actual','shot-begin','shot-end','stage2-ack','prefix-complete']
TYPES={'MethodInvocationException','RuntimeException','COMException','InvalidOperationException','ElementNotAvailableException','ElementNotEnabledException','ArgumentException','TimeoutException','Win32Exception','UnauthorizedAccessException','NotSupportedException','TargetInvocationException','other'}
SCHEMA={'schema','diagnosticOnly','target','frequency','tick','ownedPid','failed','incomplete','keyboardFocusable','steps','siteLines','exceptions'}
must=agg.must
def valid_int(v,a,b):return type(v)is int and a<=v<=b
def journal(j,mode,pid,frequency,source_lines):
 must(type(j)is dict and set(j)==SCHEMA and j['schema']=='import-paste-diagnostic-v15' and j['target']==CASE and j['diagnosticOnly']is True and j['failed']is(mode=='red') and j['incomplete']is False,'strict diagnostic schema/disposition')
 must(valid_int(pid,1,2**32-1)and type(j['ownedPid'])is int and j['ownedPid']==pid and valid_int(frequency,1,2**63-1)and type(j['frequency'])is int and j['frequency']==frequency and valid_int(j['tick'],1,2**63-1),'exact owned diagnostic PID/clock')
 steps=j['steps'];must(type(steps)is list and 1<=len(steps)<=len(SITES),'bounded exact step roster')
 prior=0
 for i,x in enumerate(steps):
  must(type(x)is dict and set(x)=={'site','tick'} and x['site']==SITES[i] and valid_int(x['tick'],max(1,prior),j['tick']),'exact ordered monotonic checkpoint')
  prior=x['tick']
 keys=[x['site']for x in steps]
 must(j['keyboardFocusable']is None or type(j['keyboardFocusable'])is bool,'strict optional focus boolean')
 if 'focusability-probed'not in keys:must(j['keyboardFocusable']is None,'no focusability before probe')
 sites=j['siteLines'];errs=j['exceptions'];must(type(sites)is list and len(sites)<=32 and all(valid_int(n,1,source_lines)for n in sites),'only bounded actual source line integers')
 must(type(errs)is list and len(errs)<=6 and all(type(x)is dict and set(x)=={'type','hresult'} and x['type']in TYPES and valid_int(x['hresult'],-2**31,2**31-1)for x in errs),'only bounded safe type/HRESULT chain')
 if mode=='green':must(keys==SITES and not sites and not errs,'complete actual prefix with no exceptions')
 else:must(sites and errs and 'stage2-armed'in keys,'red must retain actual stage2 source/exception and causal prefix')
 return {x['site']:x['tick']for x in steps}
def roster_for_matrix():
 return list(agg.TRAFFIC)+list(agg.TYPED)+list(agg.load_roster(agg))
def matrix(m,mode):
 expected=roster_for_matrix()
 must(set(m)=={'schema','diagnosticOnly','expected','entries','passed'} and m['schema']=='pr273-import-paste-diagnostic-only-v1' and m['diagnosticOnly']is True and m['expected']==expected and type(m['entries'])is list and len(m['entries'])==60 and type(m['passed'])is int and m['passed']==0,'exact full roster no acceptance credit')
 must(m['entries']==[{'name':c,'status':('diagnostic-prefix-complete'if mode=='green'else'unsafe-stop')if c==CASE else'not-run'}for c in expected],'only exact one diagnostic case')
def actual_prefix(root,pid):
 # Exact prior actual form prerequisite retains all original semantic
 # checks; red may have no final feature-checks ledger by design.
 ready=agg.read(root,'app-ready.json');must(ready['mode']==MODE,'actual fixture mode')
 feat.state(ready,MODE,'en','wide','Dark',agg);agg.eq(feat.rowset(ready,agg),feat.BASE,'exact seed');agg.pref_semantics(ready);agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 a=agg.read(root,'app-feature-1-form-anonymous-armed.json');b=agg.read(root,'app-feature-1-form-anonymous.json');c=agg.read(root,'app-feature-2-paste-distinct-armed.json')
 for p,stage,action,ordinal in ((a,'form-anonymous','import-form',1),(b,'form-anonymous','import-form',1),(c,'paste-distinct','import-paste',2)):
  must(p['stage']==stage and p['action']==action and type(p['ordinal'])is int and p['ordinal']==ordinal and valid_int(p['tick'],1,2**63-1),'exact original stage boundary')
  feat.state(p,MODE,'en','wide','Dark',agg)
 must(a['tick']<=b['tick']<=c['tick'] and b['view']['busy']is False and c['view']['busy']is False,'actual prefix order')
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl')
 feat.validate_actions(tr,MODE,'form-anonymous','import-form',a,b,agg)
 feat.verify_semantics(MODE,'form-anonymous',a,b,ready,ready,tr,agg)
 feat.shot(root,'feature-1-form-anonymous',pid,agg)
 feat.same(b,c,agg);agg.eq({k:agg.durable_identity(v)for k,v in feat.rows(b,'durable',agg).items()},{k:agg.durable_identity(v)for k,v in feat.rows(c,'durable',agg).items()},'stage2 exact preceding published vault')
 arm=feat.event(tr,'paste-distinct','arm',agg);clip=feat.event(tr,'paste-distinct','clipboard-armed',agg)
 must(arm['value']=={'stage':'paste-distinct','action':'import-paste'}and b['tick']<=arm['tick']<=clip['tick']<=c['tick'] and clip['value']['detail']=={'characters':69,'sha256':'4943015c75d4374cc032f48a35547e0afc1a9bff698dded9d1868247dfd7e043'},'exact owned synthetic clipboard setup hash only')
 must(not any(x['kind']=='forbidden-real-call'for x in tr),'no external transport')
 must(all(x['value'].get('stage')in('form-anonymous','paste-distinct')for x in tr if type(x.get('value'))is dict and 'stage'in x['value']),'no later feature stage')
 return ready,a,b,c,tr,clip
def verify(raw,mode):
 a=agg.read(raw,'diagnostic-admission.json');must(a=={'schema':'import-paste-diagnostic-admission-v15','diagnosticOnly':True,'productParent':agg.PARENT,'ordinaryDllSha256':'a2ab2d60cc996201b13be417269a631100e415f946836120353c0915aa93f232','target':CASE,'requiredEntireFinalGate':60,'ordinaryCorePreviouslyVerified':1596,'noAcceptanceCredit':True} and a['diagnosticOnly']is True and a['noAcceptanceCredit']is True and type(a['requiredEntireFinalGate'])is int and type(a['ordinaryCorePreviouslyVerified'])is int,'exact diagnostic admission only')
 pins=agg.read(raw,'source-input-pins.json');must(agg.safe_file(raw,'source-input-pins.json')==(HERE/'source-pins.json').read_bytes() and pins['diagnosticOnly']is True and pins['diagnosticTarget']==CASE and type(pins['requiredFullNativeCases'])is int and pins['requiredFullNativeCases']==60,'actual exact diagnostic source binding')
 parser=agg.parser_proof(raw,pins);early=agg.early_preflight(raw,parser)
 matrix(agg.read(raw,'case-matrix.json'),mode)
 root=raw/CASE;app=agg.read(root,'app-process-final.json');driver=agg.read(raw,CASE+'-driver.owned-process.json')
 pid=app['ownedProcessId'];must(valid_int(pid,1,2**32-1) and app['mode']==MODE and app['locale']=='en','actual owned app PID/mode/locale')
 ready,a,b,c,tr,clip=actual_prefix(root,pid)
 j=agg.read(root,'import-paste-diagnostic.json',16384);ticks=journal(j,mode,pid,ready['frequency'],len((HERE/'Test-TypedRefreshUiCase.ps1').read_text().splitlines()))
 must(ticks['stage1-request']<=a['tick']<=ticks['stage1-armed']<=b['tick']<=ticks['stage1-actual']<=ticks['stage1-ack']<=ticks['stage2-request']<=c['tick']<=ticks['stage2-armed'],'journal exact actual stage1 and stage2 ready chronology')
 must(clip['tick']<=ticks['stage2-armed'],'actual synthetic clipboard staged before driver')
 if mode=='green':
  must(agg.jobproof(app,driver)==pid,'actual contained normal drain')
  must(agg.safe_file(root,'case-exit.txt',1024).decode('utf-8-sig').startswith('DIAGNOSTIC PREFIX ONLY: owned native import prefix and final cleanup completed; no acceptance credit'),'exact diagnostic-only marker')
  proof=agg.read(root,'parent-case-proof.json');trace=agg.safe_file(root,'typed-refresh-native-trace.jsonl')
  must(proof=={'case':CASE,'normalDrainVerified':True,'canonicalTraceMatched':True,'canonicalTraceSHA256':agg.digest(trace),'sourceTraceSHA256':agg.digest(trace),'traceBytes':len(trace)} and proof['normalDrainVerified']is True and proof['canonicalTraceMatched']is True and type(proof['traceBytes'])is int,'canonical actual trace proof')
  # Reuse exact unchanged feature checker with explicit diagnostic prefix
  # roster in this process only. ALL original per-stage semantic, optical,
  # postclose, IPC and action predicates of stages 1 and 2 remain unchanged.
  original=feat.SPECS[MODE];must(original[3][:2]==[('form-anonymous','import-form'),('paste-distinct','import-paste')]and len(original[3])==7,'original full feature untouched')
  try:
   feat.SPECS[MODE]=(*original[:3],original[3][:2])
   complete=feat.check(root,CASE,pid,MODE,'en','wide','Dark',agg)
   required=set(feat.roster(MODE)[0])-{'app-feature-named-review.json','reviewed-legacy-named-update-top.png','reviewed-legacy-named-update-top.uia.json','reviewed-legacy-named-update-bottom.png','reviewed-legacy-named-update-bottom.uia.json'}
   required.add('import-paste-diagnostic.json');must(set(x.name for x in root.iterdir())==required,'exact private successful diagnostic roster only')
  finally:feat.SPECS[MODE]=original
  d=agg.read(root,'feature-checks.json')['rows'][1]['action'];must(set(d)=={'peer','ownedHwnd','startTick','endTick'},'exact original paste action evidence')
  feat.safe_peer(d['peer'],pid,agg,'TypedQaList');must(d['peer']['type']=='ControlType.List' and d['peer']['enabled']is True,'actual visible owned List focus peer')
  frame=agg.read(root,'viewport-initial.json');must(type(d['ownedHwnd'])is int and d['ownedHwnd']==frame['ownedHwnd'] and ticks['send-begin']<=d['startTick']<=d['endTick']<=ticks['send-end'],'actual owner and Ctrl+V exact send chronology')
  start=feat.event(tr,'paste-distinct','action-begin',agg)
  must(d['startTick']<=start['tick']<=ticks['stage2-actual'],'actual product paste action after real keyboard action')
  status='diagnostic-prefix-complete';detail={'completedStages':2,'originalPrefixReplay':complete,'normalDrain':True}
 else:
  # Red can never be a pass. Retain precise site plus original guarded
  # trace even if failure after a genuine product action, no invented drain.
  must(app['bodyCompleted']is False and type(app['primaryFailure'])is dict and app['primaryFailure']['errorId']=='share-native-control-failed' and app['primaryFailure']['type']in TYPES and j['exceptions'][0]['type']==app['primaryFailure']['type'] and all(driver[k]is True for k in ('started','driverDrained','stdoutComplete','stderrComplete')) and driver['timedOut']is False and type(driver['actualExitCode'])is int and driver['actualExitCode']!=0,'actual red private driver, no success claim')
  safe={'app-case-failed.json','app-feature-1-form-anonymous-armed.json','app-feature-1-form-anonymous.json','app-feature-2-paste-distinct-armed.json','app-feature-2-paste-distinct.json','app-feature-complete.json','app-process-final.json','app-ready.json','case-body-exit.txt','case-exit.txt','feature-1-form-anonymous.png','feature-1-form-anonymous.uia.json','feature-2-paste-distinct.png','feature-2-paste-distinct.uia.json','feature-checks.json','ipc-signals.json','post-close-durable-hashes.json','ready.png','ready.uia.json','typed-refresh-native-trace.jsonl','viewport-initial.json','import-paste-diagnostic.json','parent-red-diagnostic.json','parent-red-recovered-typed-refresh-native-trace.jsonl'}
  must(all(x.is_file() and not x.is_symlink() and x.name in safe for x in root.iterdir()),'exact bounded private red evidence roster')
  began=feat.events(tr,'paste-distinct','feature-action-begin')
  must(len(began)<=1,'at most one actual paste');
  if began:must('send-begin'in ticks and began[0]['tick']>=ticks['send-begin'],'observed genuine paste only after send start')
  status='diagnostic-red';detail={'strictStage1Prerequisite':True,'actualStage2ReceiptPresent':(root/'app-feature-2-paste-distinct.json').is_file(),'actualPasteBeginObserved':bool(began),'lastCheckpoint':j['steps'][-1]['site'],'exceptionCodes':j['exceptions'],'actualSourceLines':j['siteLines'],'keyboardFocusable':j['keyboardFocusable']}
 # Output only bounded safe derived facts. No raw values, names or private traces.
 return {'schema':'import-paste-diagnostic-receipt-v15','diagnosticOnly':True,'case':CASE,'status':status,'actualHead':early['head'],'actualJournalSHA256':agg.digest(agg.safe_file(root,'import-paste-diagnostic.json',16384)),'detail':detail,'fullNativeCredit':0,'requiredFinalNativeCases':60}
def self_test():
 import copy
 source_lines=len((HERE/'Test-TypedRefreshUiCase.ps1').read_text().splitlines())
 pid=1568;freq=10000000
 base={'schema':'import-paste-diagnostic-v15','diagnosticOnly':True,'target':CASE,'frequency':freq,'tick':1000,'ownedPid':pid,'failed':False,'incomplete':False,'keyboardFocusable':True,'steps':[{'site':site,'tick':i+1}for i,site in enumerate(SITES)],'siteLines':[],'exceptions':[]}
 journal(base,'green',pid,freq,source_lines)
 positives=1;negatives=0
 for count in range(7,len(SITES)+1):
  red=copy.deepcopy(base);red['failed']=True;red['steps']=red['steps'][:count];red['keyboardFocusable']=True if count>=16 else None;red['siteLines']=[1];red['exceptions']=[{'type':'MethodInvocationException','hresult':-2146233087}]
  journal(red,'red',pid,freq,source_lines);positives+=1
 def reject(fn):
  nonlocal negatives
  try:fn()
  except (ValueError,AssertionError,KeyError,TypeError):negatives+=1;return
  raise AssertionError('malformed private diagnostic was accepted')
 for key,value in [('schema','other'),('diagnosticOnly',1),('target','wrong'),('frequency',True),('tick',True),('ownedPid',True),('failed',True),('incomplete',True),('keyboardFocusable','true'),('siteLines',[1]),('exceptions',[{'type':'other','hresult':0}]),('clipboard','secret'),('rawError','secret')]:
  q=copy.deepcopy(base);q[key]=value;reject(lambda:journal(q,'green',pid,freq,source_lines))
 for i in range(len(SITES)):
  for mutation in ('omit','rename','duplicate','bool-tick','future-tick','extra-private-field'):
   q=copy.deepcopy(base)
   if mutation=='omit':q['steps'].pop(i)
   elif mutation=='rename':q['steps'][i]['site']='unknown'
   elif mutation=='duplicate':q['steps'].insert(i,copy.deepcopy(q['steps'][i]))
   elif mutation=='bool-tick':q['steps'][i]['tick']=True
   elif mutation=='future-tick':q['steps'][i]['tick']=1001
   else:q['steps'][i]['name']='private'
   reject(lambda:journal(q,'green',pid,freq,source_lines))
 red=copy.deepcopy(base);red['failed']=True;red['steps']=red['steps'][:17];red['siteLines']=[1];red['exceptions']=[{'type':'MethodInvocationException','hresult':-2146233087}]
 for key,v in [('siteLines',[False]),('siteLines',[0]),('siteLines',[source_lines+1]),('siteLines',[]),('exceptions',[]),('exceptions',[{'type':'unknown private data','hresult':0}]),('exceptions',[{'type':'COMException','hresult':True}]),('exceptions',[{'type':'COMException','hresult':2**31}]),('exceptions',[{'type':'COMException','hresult':0,'message':'private'}]),('exceptions',[{'type':'COMException','hresult':0}]*7)]:
  q=copy.deepcopy(red);q[key]=v;reject(lambda:journal(q,'red',pid,freq,source_lines))
 q=copy.deepcopy(red);q['steps']=q['steps'][:10];reject(lambda:journal(q,'red',pid,freq,source_lines))
 expected=roster_for_matrix();m={'schema':'pr273-import-paste-diagnostic-only-v1','diagnosticOnly':True,'expected':expected,'entries':[{'name':c,'status':'diagnostic-prefix-complete'if c==CASE else'not-run'}for c in expected],'passed':0}
 matrix(m,'green');positives+=1
 for i in range(60):
  q=copy.deepcopy(m);q['entries'][i]['status']='passed';reject(lambda:matrix(q,'green'))
 q=copy.deepcopy(m);q['passed']=1;reject(lambda:matrix(q,'green'))
 q=copy.deepcopy(m);q['entries'][expected.index(CASE)]['status']='unsafe-stop';matrix(q,'red');positives+=1
 print('pure diagnostic positive',positives,'strict negatives',negatives,'zero native credit')
 return positives,negatives
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--self-test',action='store_true');p.add_argument('--raw-root',type=Path);p.add_argument('--mode',choices=('green','red'));n=p.parse_args()
 if n.self_test:
  must(n.raw_root is None and n.mode is None,'self-test no raw mutation');self_test();sys.exit(0)
 must(n.raw_root is not None and n.mode is not None,'exact target root/mode required')
 raw=n.raw_root.resolve();r=verify(raw,n.mode)
 f=raw/'import-paste-diagnostic-receipt.json';must(not f.exists(),'fresh diagnostic receipt');f.write_text(json.dumps(r,indent=2)+'\n')
 print('actual diagnostic only',r['status'],'zero full native credit')
