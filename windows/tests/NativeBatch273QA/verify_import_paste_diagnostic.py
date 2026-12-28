"""Exact owned all-seven original import-only diagnostic, not full native60.
Strict original full feature checker, no raw clipboard/invite/error disclosure.
"""
from pathlib import Path
import argparse,sys,importlib.util,json,copy
import verify_features as feat
HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('exact_import_diag_agg',HERE/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(spec);sys.modules[spec.name]=agg;spec.loader.exec_module(agg)
CASE='typed-import-ingress-en-wide';MODE='import-ingress'
SITES=['case-start', 's1-request', 's1-armed', 's1-done', 's1-actual', 's1-ack', 's2-request', 's2-armed', 's2-done', 's2-actual', 's2-ack', 's3-request', 's3-armed', 's3-done', 's3-actual', 's3-ack', 's4-request', 's4-armed', 's4-done', 's4-actual', 's4-ack', 's5-request', 's5-armed', 's5-done', 's5-actual', 's5-ack', 's6-request', 's6-armed', 's6-done', 's6-actual', 's6-ack', 's7-request', 's7-armed', 's7-open-begin', 's7-open-end', 's7-expand-begin', 's7-expand-end', 's7-clear-begin', 's7-clear-end', 's7-focus-find-begin', 's7-focus-find-end', 's7-focus-held-end', 's7-focus-set-begin', 's7-focus-set-end', 's7-focus-asserted', 's7-focus-foreground', 's7-key-begin', 's7-key-end', 's7-value-begin', 's7-value-end', 's7-done', 's7-actual', 's7-ack', 'case-complete']
TYPES={'MethodInvocationException','RuntimeException','COMException','InvalidOperationException','ElementNotAvailableException','ElementNotEnabledException','ArgumentException','TimeoutException','Win32Exception','UnauthorizedAccessException','NotSupportedException','TargetInvocationException','other'}
SCHEMA={'schema','diagnosticOnly','target','frequency','tick','ownedPid','failed','incomplete','steps','siteLines','exceptions'}
must=agg.must
def integer(v,a,b):return type(v)is int and a<=v<=b
def journal(j,mode,pid,freq,lines):
 must(type(j)is dict and set(j)==SCHEMA and j['schema']=='import-paste-diagnostic-v18'and j['target']==CASE and j['diagnosticOnly']is True and j['failed']is(mode=='red')and j['incomplete']is False,'strict bounded diagnostic schema/disposition')
 must(integer(pid,1,2**32-1)and integer(freq,1,2**63-1)and j['ownedPid']==pid and type(j['ownedPid'])is int and j['frequency']==freq and type(j['frequency'])is int and integer(j['tick'],1,2**63-1),'actual diagnostic PID/clock')
 rows=j['steps'];must(type(rows)is list and 1<=len(rows)<=len(SITES),'exact bounded diagnostic prefix')
 prior=0
 for i,r in enumerate(rows):
  must(type(r)is dict and set(r)=={'site','tick'}and r['site']==SITES[i]and integer(r['tick'],max(1,prior),j['tick']),'exact ordered monotonic diagnostic site')
  prior=r['tick']
 sites=j['siteLines'];errors=j['exceptions']
 must(type(sites)is list and len(sites)<=32 and all(type(n)is dict and set(n)=={'file','line'}and n['file']in lines and integer(n['line'],1,lines[n['file']])for n in sites),'only exact bounded source site integers')
 must(type(errors)is list and len(errors)<=6 and all(type(n)is dict and set(n)=={'type','hresult'}and n['type']in TYPES and integer(n['hresult'],-2**31,2**31-1)for n in errors),'safe bounded exception type/HRESULT only')
 if mode=='green':must(len(rows)==len(SITES)and not sites and not errors,'complete exact seven-stage journal with no exception')
 else:must(sites and errors,'red only actual safe source and exception sites')
 return {x['site']:x['tick']for x in rows}
def roster():return list(agg.TRAFFIC)+list(agg.TYPED)+list(agg.load_roster(agg))
def matrix(m,mode):
 names=roster();must(type(m)is dict and set(m)=={'schema','diagnosticOnly','expected','entries','passed'}and m['schema']=='pr273-import-paste-diagnostic-only-v1'and m['diagnosticOnly']is True and m['expected']==names and type(m['passed'])is int and m['passed']==0 and len(names)==60,'exact full roster, zero acceptance credit')
 must(m['entries']==[{'name':c,'status':('diagnostic-prefix-complete'if mode=='green'else'unsafe-stop')if c==CASE else'not-run'}for c in names],'exact only one diagnostic case')
def verify(raw,mode):
 a=agg.read(raw,'diagnostic-admission.json');must(a=={'schema':'import-paste-diagnostic-admission-v18','diagnosticOnly':True,'productParent':agg.PARENT,'ordinaryDllSha256':'a2ab2d60cc996201b13be417269a631100e415f946836120353c0915aa93f232','target':CASE,'requiredEntireFinalGate':60,'ordinaryCorePreviouslyVerified':1596,'noAcceptanceCredit':True}and a['diagnosticOnly']is True and a['noAcceptanceCredit']is True and type(a['requiredEntireFinalGate'])is int and type(a['ordinaryCorePreviouslyVerified'])is int,'exact diagnostic-only admission')
 pins=agg.read(raw,'source-input-pins.json');must(agg.safe_file(raw,'source-input-pins.json')==(HERE/'source-pins.json').read_bytes() and pins['diagnosticOnly']is True and pins['diagnosticTarget']==CASE and type(pins['requiredFullNativeCases'])is int and pins['requiredFullNativeCases']==60,'actual exact diagnostic source')
 parser=agg.parser_proof(raw,pins);early=agg.early_preflight(raw,parser);matrix(agg.read(raw,'case-matrix.json'),mode)
 root=raw/CASE;app=agg.read(root,'app-process-final.json');driver=agg.read(raw,CASE+'-driver.owned-process.json');pid=app['ownedProcessId']
 must(integer(pid,1,2**32-1)and app['mode']==MODE and app['locale']=='en','actual owned exact target')
 ready=agg.read(root,'app-ready.json');must(ready['mode']==MODE,'actual fixture mode');feat.state(ready,MODE,'en','wide','Dark',agg);agg.eq(feat.rowset(ready,agg),feat.BASE,'actual exact seed');agg.pref_semantics(ready);agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 tr=agg.trace(root,'typed-refresh-native-trace.jsonl');must(not any(x['kind']=='forbidden-real-call' for x in tr),'no external transport')
 j=agg.read(root,'import-paste-diagnostic.json',16384);ticks=journal(j,mode,pid,ready['frequency'],{n:len((HERE/n).read_text().splitlines())for n in ('Test-TypedRefreshUiCase.ps1','Test-ImportPasteFocus.Helpers.ps1')})
 if mode=='green':
  must(agg.jobproof(app,driver)==pid,'actual normal owned drain')
  must(agg.safe_file(root,'case-exit.txt',1024).decode('utf-8-sig').startswith('DIAGNOSTIC PREFIX ONLY: owned native import prefix and final cleanup completed; no acceptance credit'),'exact diagnostic-only marker')
  t=agg.safe_file(root,'typed-refresh-native-trace.jsonl');q=agg.read(root,'parent-case-proof.json');must(q=={'case':CASE,'normalDrainVerified':True,'canonicalTraceMatched':True,'canonicalTraceSHA256':agg.digest(t),'sourceTraceSHA256':agg.digest(t),'traceBytes':len(t)}and q['normalDrainVerified']is True and q['canonicalTraceMatched']is True and type(q['traceBytes'])is int,'canonical actual trace')
  must(len(feat.SPECS[MODE][3])==7,'entire ORIGINAL seven not a truncated fixture')
  result=feat.check(root,CASE,pid,MODE,'en','wide','Dark',agg)
  must(result['stages']==7 and result['requests']==0 and result['exactOwnedFrames']==7 and result['privatePayloadFilesExported']==0,'actual strict whole original import-only case')
  required=set(feat.roster(MODE)[0])|{'import-paste-diagnostic.json'}
  must(set(x.name for x in root.iterdir())==required,'exact complete nonsecret target roster')
  for ix,(stage,action)in enumerate(feat.SPECS[MODE][3],1):
   sig=f'feature-{ix}-{stage}';armed=agg.read(root,'app-'+sig+'-armed.json');actual=agg.read(root,'app-'+sig+'.json')
   must(ticks[f's{ix}-request']<=armed['tick']<=ticks[f's{ix}-armed']<=ticks[f's{ix}-done']<=ticks[f's{ix}-actual']<=ticks[f's{ix}-ack'] and armed['tick']<=actual['tick']<=ticks[f's{ix}-actual'],'actual full stage chronology')
  row=agg.read(root,'feature-checks.json')['rows'][-1]['action']
  must(ticks['s7-key-begin']<=row['startTick']<=row['endTick']<=ticks['s7-key-end']<=ticks['s7-value-begin']<=ticks['s7-value-end'],'actual editable key and exact value confirmation')
  status='diagnostic-prefix-complete';detail={'completedStages':7,'originalSevenStrictReplay':result,'normalDrain':True}
 else:
  must(app['bodyCompleted']is False and type(app['primaryFailure'])is dict and app['primaryFailure']['errorId']=='share-native-control-failed' and app['primaryFailure']['type']in TYPES and j['exceptions'][0]['type']==app['primaryFailure']['type'] and all(driver[k]is True for k in ('started','driverDrained','stdoutComplete','stderrComplete'))and driver['timedOut']is False and type(driver['actualExitCode'])is int and driver['actualExitCode']!=0,'actual red driver only')
  allowed=set(feat.roster(MODE)[1])|{'import-paste-diagnostic.json','parent-red-diagnostic.json','parent-red-recovered-typed-refresh-native-trace.jsonl'}
  must(all(x.is_file()and not x.is_symlink()and x.name in allowed for x in root.iterdir()),'exact nonsecret bounded RED roster')
  prefix=[]
  for ix,(stage,action)in enumerate(feat.SPECS[MODE][3],1):
   sig=f'feature-{ix}-{stage}';armedFile=root/('app-'+sig+'-armed.json');actualFile=root/('app-'+sig+'.json')
   if not armedFile.exists():
    must(not actualFile.exists(),'no orphan stage proof');break
   armed=agg.read(root,armedFile.name)
   must(armed['stage']==stage and armed['ordinal']==ix and armed['action']==action and type(armed['view']['importOpen'])is bool,'actual red stage arm state')
   feat.state(armed,MODE,'en','wide','Dark',agg)
   if f's{ix}-armed'in ticks:must(ticks[f's{ix}-request']<=armed['tick']<=ticks[f's{ix}-armed'],'actual red arm chronology')
   if not actualFile.exists():prefix.append({'stage':stage,'actualComplete':False,'alreadyOpen':armed['view']['importOpen']});break
   actual=agg.read(root,actualFile.name);feat.state(actual,MODE,'en','wide','Dark',agg);feat.validate_actions(tr,MODE,stage,action,armed,actual,agg);must(actual['stage']==stage and actual['ordinal']==ix,'actual red completed stage identity')
   prefix.append({'stage':stage,'actualComplete':True,'alreadyOpen':armed['view']['importOpen']})
  status='diagnostic-red';detail={'actualStagePrefix':prefix,'lastCheckpoint':j['steps'][-1]['site'],'exceptionCodes':j['exceptions'],'actualSourceLines':j['siteLines']}
 return {'schema':'import-paste-diagnostic-receipt-v18','diagnosticOnly':True,'case':CASE,'status':status,'actualHead':early['head'],'actualJournalSHA256':agg.digest(agg.safe_file(root,'import-paste-diagnostic.json',16384)),'detail':detail,'fullNativeCredit':0,'requiredFinalNativeCases':60}
def self_test():
 lines={n:len((HERE/n).read_text().splitlines())for n in ('Test-TypedRefreshUiCase.ps1','Test-ImportPasteFocus.Helpers.ps1')};pid=1234;freq=10000000
 base={'schema':'import-paste-diagnostic-v18','diagnosticOnly':True,'target':CASE,'frequency':freq,'tick':1000,'ownedPid':pid,'failed':False,'incomplete':False,'steps':[{'site':s,'tick':i+1}for i,s in enumerate(SITES)],'siteLines':[],'exceptions':[]}
 journal(base,'green',pid,freq,lines);pos=1;neg=0
 def deny(fn):
  nonlocal neg
  try:fn()
  except (ValueError,KeyError,TypeError,IndexError):neg+=1;return
  raise AssertionError('strict diagnostic false pass')
 for i in range(1,len(SITES)+1):
  r=copy.deepcopy(base);r['failed']=True;r['steps']=r['steps'][:i];r['siteLines']=[{'file':'Test-TypedRefreshUiCase.ps1','line':1}];r['exceptions']=[{'type':'RuntimeException','hresult':-2146233087}]
  journal(r,'red',pid,freq,lines);pos+=1
  deny(lambda:journal(r,'green',pid,freq,lines))
  y=copy.deepcopy(r);y['steps'][-1]['site']='foreign';deny(lambda:journal(y,'red',pid,freq,lines))
  y=copy.deepcopy(r);y['steps'][-1]['tick']=True;deny(lambda:journal(y,'red',pid,freq,lines))
  y=copy.deepcopy(r);y['exceptions'][0]['rawMessage']='secret';deny(lambda:journal(y,'red',pid,freq,lines))
  y=copy.deepcopy(r);y['siteLines'][0]['file']='secret';deny(lambda:journal(y,'red',pid,freq,lines))
 for k,v in [('diagnosticOnly',False),('ownedPid',True),('frequency',True),('incomplete',True),('target','wrong')]:
  y=copy.deepcopy(base);y[k]=v;deny(lambda:journal(y,'green',pid,freq,lines))
 for mode in ('green','red'):
  names=roster();d={'schema':'pr273-import-paste-diagnostic-only-v1','diagnosticOnly':True,'expected':names,'entries':[{'name':c,'status':('diagnostic-prefix-complete'if mode=='green'else'unsafe-stop')if c==CASE else'not-run'}for c in names],'passed':0}
  matrix(d,mode);pos+=1
  for k,v in [('passed',1),('diagnosticOnly',False),('expected',names[:-1])]:
   y=copy.deepcopy(d);y[k]=v;deny(lambda:matrix(y,mode))
  y=copy.deepcopy(d);y['entries'][0]['status']='passed';deny(lambda:matrix(y,mode))
 print('V18 bounded journal and exact diagnostic roster PASS',pos,'positive',neg,'adverse; no native')
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw-root',type=Path);p.add_argument('--mode',choices=('green','red'));p.add_argument('--self-test',action='store_true');a=p.parse_args()
 if a.self_test:self_test()
 else:
  must(a.raw_root and a.mode,'exact diagnostic invocation')
  r=verify(a.raw_root,a.mode);(a.raw_root/'import-paste-diagnostic-receipt.json').write_text(json.dumps(r,indent=2)+'\n')
  print(json.dumps(r,ensure_ascii=False))
