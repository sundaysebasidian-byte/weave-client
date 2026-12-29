"""Exact single original node-quality case; diagnostic-only, never full native PASS.
Numeric bounded hit ancestry only. No foreign labels or external/private values.
"""
from pathlib import Path
import argparse,sys,importlib.util,json,copy,re,xml.etree.ElementTree as ET
HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('node_hit_diag_agg',HERE/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(spec);sys.modules[spec.name]=agg;spec.loader.exec_module(agg)
CASE='typed-node-quality-selection-zh-compact';MODE='node-quality-selection';must=agg.must
MARK='DIAGNOSTIC ONLY: original seven owned node-quality stages and cleanup completed; no full native acceptance credit'
def integer(v,a,b):return type(v)is int and a<=v<=b
def runtime(v):
 if type(v)is not str or not re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',v):return False
 a=v.split(':')
 return all(len(x)<=11 and str(int(x))==x and -2**31<=int(x)<2**31 for x in a)

def native_chain(q,pid,hwnd,x,y,row):
 must(type(q)is dict and set(q)=={'schema','provider','phase','ownedPid','ownedHwnd','x','y','expectedRuntimeId','expectedControlType','completed','errorHResult','rows'}and q['schema']=='native-uia8-exact-hit-v1'and q['provider']=='CUIAutomation8' and integer(q['ownedPid'],1,2**32-1)and q['ownedPid']==pid and integer(q['ownedHwnd'],1,2**63-1)and q['ownedHwnd']==hwnd and integer(q['x'],-2**31,2**31-1)and integer(q['y'],-2**31,2**31-1)and (q['x'],q['y'])==(x,y)and q['expectedRuntimeId']==row['runtimeId'] and runtime(q['expectedRuntimeId']) and type(q['expectedControlType'])is int and q['expectedControlType']==50007 and type(q['completed'])is bool,'exact official native UIA8 target proof')
 green=q['completed'];rows=q['rows'];phase=q['phase'];must(type(rows)is list and len(rows)<=16 and (not green or len(rows)>0),'bounded native ancestry')
 must(q['errorHResult']is None or integer(q['errorHResult'],-2**31,2**31-1),'numeric exception code only')
 seen=set()
 for i,r in enumerate(rows):
  must(type(r)is dict and set(r)=={'depth','pid','ownerCheckPassed','runtimeId','runtimeReadStatus','runtimeMatches','idMatches','typeMatches','visible','enabled'}and integer(r['depth'],0,15)and r['depth']==i and (r['pid']is None or integer(r['pid'],0,2**32-1))and type(r['ownerCheckPassed'])is bool and type(r['runtimeMatches'])is bool and r['runtimeReadStatus']in ('not-read','numeric','unavailable'),'exact numeric native ancestry row')
  sr=r['runtimeReadStatus'];must((runtime(r['runtimeId']) if sr=='numeric' else r['runtimeId']is None)and all(r[k]is None or type(r[k])is bool for k in ('idMatches','typeMatches','visible','enabled')),'opaque runtime/boolean-only diagnostic')
  if r['ownerCheckPassed']:must(r['pid']==pid,'exact same owner')
  else:must(r['pid']!=pid and i==len(rows)-1 and not green and phase=='owner'and not r['runtimeMatches']and all(r[k]is None for k in ('idMatches','typeMatches','visible','enabled')),'foreign/unknown hard deny, no traversal/semantic')
  if r['runtimeMatches']:
   must(i==len(rows)-1 and r['ownerCheckPassed']and sr=='numeric' and r['runtimeId']==row['runtimeId'],'exact terminal target match')
   values=[r[k]for k in ('idMatches','typeMatches','visible','enabled')]
   if green or phase=='cleanup':must(values==[True,True,True,True],'exact actual semantic identity/type/visible/enabled')
   else:
    must(phase=='semantic'and values!=[True,True,True,True],'actual semantic red')
    first=next(z for z,v in enumerate(values)if v is not True)
    must(all(v is None for v in values[first+1:]),'same short-circuit read order')
  else:
   if r['ownerCheckPassed']and sr=='numeric':must(r['runtimeId']!=row['runtimeId'],'nonterminal cannot equal target')
   must(all(r[k]is None for k in ('idMatches','typeMatches','visible','enabled')),'no semantic reads of unselected ancestry')
  if r['ownerCheckPassed']and sr=='numeric':
   if r['runtimeId']in seen:must(i==len(rows)-1 and phase=='repeated-id'and not green,'any repeated identity stops')
   else:seen.add(r['runtimeId'])
  if i<len(rows)-1:must(r['ownerCheckPassed']and sr=='numeric'and not r['runtimeMatches'],'foreign/unknown/target cannot be traversed')
 if green:
  must(phase=='matched'and q['errorHResult']is None and rows[-1]['runtimeMatches'],'actual native target/descendant match')
 else:
  must(phase in ('activate','from-point','owner','runtime','repeated-id','semantic','parent','no-element','depth-limit','cleanup'),'actual specified native red phase')
  if phase in ('activate','from-point'):must(not rows,'no rows before native acquisition')
  if phase=='owner':must(rows and not rows[-1]['ownerCheckPassed'],'actual first owner denial')
  if phase=='runtime':must(rows and rows[-1]['ownerCheckPassed']and rows[-1]['runtimeReadStatus']in ('not-read','unavailable'),'actual unknown runtime denial')
  if phase=='repeated-id':must(rows and rows[-1]['runtimeId']in [r['runtimeId']for r in rows[:-1]],'actual duplicate identity stop')
  if phase=='semantic':must(rows and rows[-1]['runtimeMatches'],'actual target semantic failure')
  if phase=='parent':must(rows and rows[-1]['ownerCheckPassed']and not rows[-1]['runtimeMatches'],'actual failed parent lookup')
  if phase=='depth-limit':must(len(rows)==16 and rows[-1]['ownerCheckPassed']and not rows[-1]['runtimeMatches'],'actual unchanged 16-depth cap')
  if phase=='cleanup':must(q['errorHResult']is not None,'native reference cleanup unconfirmed')
 return {'phase':phase,'examined':len(rows),'numericOwned':len(seen),'firstAdversePid':None if not rows or rows[-1]['ownerCheckPassed']else rows[-1]['pid'],'nativeMatched':green}
def chain(j,physical,green):
 pid=physical['ownedPid'];hwnd=physical['ownedHwnd'];row=physical['row'];native=physical['nativeHit'];x=round(row['left']+row['width']/2);y=round(row['top']+row['height']/2)
 must(integer(pid,1,2**32-1)and integer(hwnd,1,2**63-1)and row['pid']==pid and row['id']=='TypedQa-bad'and row['type']=='ControlType.ListItem'and row['enabled']is True and row['offscreen']is False and runtime(row['runtimeId']),'exact managed current row')
 must(type(native)is dict and set(native)=={'x','y','hit','root','foreground','pid'}and all(integer(native[k],-2**31,2**31-1)for k in ('x','y'))and (native['x'],native['y'])==(x,y)and integer(native['hit'],1,2**63-1)and native['root']==native['foreground']==hwnd and native['pid']==pid,'exact original native point/window/PID')
 must(type(j)is dict and set(j)=={'schema','endpoint','ownedPid','ownedHwnd','x','y','phase','nativeBefore','managedBefore','proof','managedAfter','nativeAfter','completed'}and j['schema']=='native-uia8-target-hit-proof-v1'and j['endpoint']=='node-row'and integer(j['ownedPid'],1,2**32-1)and j['ownedPid']==pid and integer(j['ownedHwnd'],1,2**63-1)and j['ownedHwnd']==hwnd and integer(j['x'],-2**31,2**31-1)and integer(j['y'],-2**31,2**31-1)and (j['x'],j['y'])==(x,y)and j['completed']is green and agg.held_json_equal(j['nativeBefore'],native),'exact wrapper/point/native ownership join')
 keys=('id','name','pid','type','enabled','offscreen','runtimeId','left','top','width','height')
 expected={k:row[k]for k in keys}
 must(type(j['managedBefore'])is dict and set(j['managedBefore'])==set(keys)and agg.held_json_equal(j['managedBefore'],expected),'actual fresh managed row exactly same before native')
 q=j['proof'];d=native_chain(q,pid,hwnd,x,y,row)
 if green:
  must(j['phase']=='matched'and q['completed']is True and agg.held_json_equal(j['managedAfter'],expected)and agg.held_json_equal(j['nativeAfter'],native),'actual after native same managed rectangle/identity/native HWND before action')
  hit=physical['peerHit'];last=q['rows'][-1];must(physical['completed']is True and physical['failurePhase']is None and type(hit)is dict and hit['depth']==last['depth'] and hit['runtimeId']==last['runtimeId']==row['runtimeId']and hit['id']==row['id']and hit['pid']==pid and hit['hwnd']==hwnd and (hit['x'],hit['y'])==(x,y),'join original physical input to exact native target row/descendant')
 else:
  must(physical['phase']==physical['failurePhase']=='hit'and physical['completed']is False and all(physical[k]is None for k in ('peerHit','initial','modifierDown','down','up','modifierUp','action','cleanup')),'actual stopped before any input')
  must(agg.held_json_equal(physical['failureHitChain'],j),'actual failure evidence same raw')
  if j['phase']=='native-probe':must(q['completed']is False and j['managedAfter']is None and j['nativeAfter']is None,'actual native failure pre-action')
  elif j['phase']=='managed-after':must(q['completed']is True and (j['managedAfter']is None or not agg.held_json_equal(j['managedAfter'],expected))and j['nativeAfter']is None,'actual changed managed after-state')
  elif j['phase']=='native-after':must(q['completed']is True and agg.held_json_equal(j['managedAfter'],expected)and (j['nativeAfter']is None or not agg.held_json_equal(j['nativeAfter'],native)),'actual changed native after-state')
  else:raise ValueError('diagnostic-incomplete before native proof')
 return dict(d,wrapperPhase=j['phase'],noFullGateCredit=True)
def roster():return list(agg.TRAFFIC)+list(agg.TYPED)+list(agg.load_roster(agg))
def matrix(m,green):
 n=roster();must(type(m)is dict and set(m)=={'schema','diagnosticOnly','expected','entries','passed'}and m['schema']=='pr273-node-hit-diagnostic-only-v1'and m['diagnosticOnly']is True and type(m['passed'])is int and m['passed']==0 and len(n)==60 and m['expected']==n,'exact full60 roster, zero acceptance credit')
 must(m['entries']==[{'name':c,'status':('diagnostic-complete'if green else'unsafe-stop')if c==CASE else'not-run'}for c in n],'exact only selected one-case diagnostic')
def verify(raw,manifest_sha,green=True):
 pins=agg.read(raw,'source-input-pins.json');must(agg.safe_file(raw,'source-input-pins.json')==(HERE/'source-pins.json').read_bytes()and agg.digest(agg.safe_file(raw,'source-input-pins.json'))==manifest_sha and pins['diagnosticOnly']is True and pins['diagnosticTarget']==CASE and pins['requiredFullNativeCases']==60 and set(pins['overlays'])=={'typed'},'exact source-bound diagnostic-only manifest')
 parser=agg.parser_proof(raw,pins);pp=agg.read(raw,'powershell-parse-proof.json');want={'compiled':True,'sourceSHA256':pins['nativeUia8ProbeSHA256'],'sourceBytes':pins['nativeUia8ProbeBytes'],'nativeInvoked':False};must(pp.get('nativeUia8Compile')==want and type(pp['nativeUia8Compile']['sourceBytes'])is int and pp['nativeUia8Compile']['compiled']is True and pp['nativeUia8Compile']['nativeInvoked']is False,'actual exact hosted preflight compile only');early=agg.early_preflight(raw,parser);matrix(agg.read(raw,'case-matrix.json'),green)
 root=raw/CASE;app=agg.read(root,'app-process-final.json');driver=agg.read(raw,CASE+'-driver.owned-process.json');pid=app['ownedProcessId']
 must(integer(pid,1,2**32-1)and app['mode']==MODE and app['locale']=='zh','actual owned exact target')
 ready=agg.read(root,'app-ready.json');must(ready['mode']==MODE and ready['view']['locale']=='zh' and ready['view']['layout']=='compact'and ready['view']['theme']=='Dark','actual same original window locale/layout/theme')
 initial=agg.viewport(root,pid);agg.typed_ready_peer(root,pid)
 physical=agg.read(root,'node-physical-1.json');must(physical['ownedPid']==pid and physical['ownedHwnd']==initial['ownedHwnd'],'actual exact current owner')
 agg.held_viewport_proof(physical['row'],pid,True,initial)
 evidence=agg.read(root,'node-hit-chain-diagnostic.json',16384);hit=chain(evidence,physical,green)
 if green:
  must(agg.jobproof(app,driver)==pid,'actual normal isolated drain')
  must(agg.safe_file(root,'case-exit.txt',1024).decode('utf-8-sig').strip()==MARK,'no full native marker')
  t=agg.safe_file(root,'typed-refresh-native-trace.jsonl');q=agg.read(root,'parent-case-proof.json');must(q=={'case':CASE,'normalDrainVerified':True,'canonicalTraceMatched':True,'canonicalTraceSHA256':agg.digest(t),'sourceTraceSHA256':agg.digest(t),'traceBytes':len(t)},'actual parent canonical trace proof')
  agg.source_proof(raw,manifest_sha)
  before=agg.manifest(raw/'ordinary-before.json');after=agg.manifest(raw/'ordinary-after.json');agg.eq(before,after,'actual ordinary publication unchanged')
  builds=agg.read(raw,'qa-build-pins.json');must(set(builds)=={'typed'},'sole diagnostic publication')
  qb=agg.manifest(raw/'typed-publish-before.json');qa=agg.manifest(raw/'typed-publish-after.json');agg.eq(qb,qa,'immutable diagnostic publication')
  p=builds['typed'];h={n['path']:n['sha256'] for n in qb};ordinary=[n['sha256']for n in before if n['path']=='Weave.Windows.dll']
  must(len(ordinary)==1 and p['dll']!=ordinary[0]and p['dll']==h['Weave.Windows.dll']and p['exe']==h['Weave.Windows.exe']and p['patch']==pins['files']['typed-overlay.patch']['sha256']and p['manifest']==agg.digest(agg.safe_file(raw,'typed-publish-before.json',16*agg.MAX_JSON)) and not any(n.endswith(('mihomo.exe','Weave.Core.Service.exe'))for n in h),'exact separate isolated QA assembly, no real core/service')
  exp=agg.read(HERE,'expected-core-1614.json');prior=agg.read(HERE,'expected-core-1596.json');old=agg.read(HERE,'expected-core-1594.json');t=ET.fromstring(agg.safe_file(raw,'ordinary-core-tests.trx',8*agg.MAX_JSON));actual=agg.strict_current_core_trx(t,1614)
  agg.core_identity_279_navigation(actual,exp,prior,pins['navigationRestoreCoreFacts'],old,pins['diagnosticAdmissionCorrectionCoreFacts'],len(t.findall('.//{*}UnitTestResult')))
  result=agg.check_extended(root,CASE,pid,agg,agg.load_roster(agg))
  must(result=={'mode':MODE,'actualStages':7,'closedSyntheticNodeAttempts':18,'actualExternalNetwork':False,'actualSystemClipboard':False},'original entire seven stage strict replay')
 else:
  must(app['bodyCompleted']is False and app['primaryFailure']['stage']=='case-body' and app['drained']is True and driver['driverDrained']is True and type(driver['actualExitCode'])is int and driver['actualExitCode']!=0,'actual RED stopped and drained')
  result={'status':'diagnostic-red','originalFull60Credit':0}
 return {'schema':'node-hit-diagnostic-receipt-v33','diagnosticOnly':True,'case':CASE,'actualHead':early['head'],'status':'diagnostic-complete'if green else'diagnostic-red','exactHitChain':hit,'detail':result,'fullNativeCredit':0,'requiredFinalNativeCases':60}

def self_test(controls):
 data=json.loads(controls.read_text());p=2528;hwnd=1769620
 h={'x':482,'y':197,'hit':2359324,'root':hwnd,'foreground':hwnd,'pid':p}
 row={'id':'TypedQa-bad','name':'QA Bad','type':'ControlType.ListItem','pid':p,'enabled':True,'offscreen':False,'runtimeId':'42:2032168:4:42','left':232,'top':167,'width':500,'height':60}
 pos=neg=0
 def deny(fn):
  nonlocal neg
  try:fn()
  except (ValueError,KeyError,TypeError,IndexError):neg+=1;return
  raise AssertionError('native target proof false pass')
 def create(c):
  green=c['matched']
  q={'schema':'native-uia8-exact-hit-v1','provider':'CUIAutomation8','phase':c['phase'],'ownedPid':p,'ownedHwnd':hwnd,'x':482,'y':197,'expectedRuntimeId':row['runtimeId'],'expectedControlType':50007,'completed':green,'errorHResult':c.get('outcomeHResult'),'rows':c['rows']}
  j={'schema':'native-uia8-target-hit-proof-v1','endpoint':'node-row','ownedPid':p,'ownedHwnd':hwnd,'x':482,'y':197,'phase':'matched'if green else'native-probe','nativeBefore':copy.deepcopy(h),'managedBefore':copy.deepcopy(row),'proof':q,'managedAfter':copy.deepcopy(row) if green else None,'nativeAfter':copy.deepcopy(h) if green else None,'completed':green}
  ph=dict(ownedPid=p,ownedHwnd=hwnd,row=row,nativeHit=h,completed=green,failurePhase=None if green else'hit',phase='delivered'if green else'hit',peerHit={'id':row['id'],'runtimeId':row['runtimeId'],'pid':p,'hwnd':hwnd,'x':482,'y':197,'depth':len(q['rows'])-1}if green else None,initial=None,modifierDown=None,down=None,up=None,modifierUp=None,action=None,cleanup=None)
  if not green:ph['failureHitChain']=j
  return j,ph
 for c in data['results']:
  if 'rows' not in c or c['phase']=='request':continue # malformed request/activation locally tested, not hosted hit receipt
  j,ph=create(c);green=c['matched'];chain(j,ph,green);pos+=1
  for k,v in (('ownedPid',True),('ownedHwnd',1),('x',483),('provider','CUIAutomation'),('expectedRuntimeId','42:2359324'),('expectedControlType',50020)):
   n=copy.deepcopy(j);n['proof'][k]=v;deny(lambda:chain(n,ph,green))
  n=copy.deepcopy(j);n['proof']['arbitrary']='secret';deny(lambda:chain(n,ph,green))
  if green:
   for k,v in (('pid',6740),('runtimeId','42:2359324'),('ownerCheckPassed',False),('visible',False),('enabled',False),('idMatches',False),('typeMatches',False)):
    n=copy.deepcopy(j);n['proof']['rows'][-1][k]=v;deny(lambda:chain(n,ph,True))
   for k,v in (('left',231),('runtimeId','42:2359324'),('enabled',False)):
    n=copy.deepcopy(j);n['managedAfter'][k]=v;deny(lambda:chain(n,ph,True))
   for k,v in (('root',2359324),('foreground',123),('pid',6740)):
    n=copy.deepcopy(j);n['nativeAfter'][k]=v;deny(lambda:chain(n,ph,True))
  else:
   for k,v in (('initial',{}),('down',{'inputCount':1}),('peerHit',{})):
    n=copy.deepcopy(ph);n[k]=v;deny(lambda:chain(j,n,False))
 names=roster()
 for green in (True,False):
  m={'schema':'pr273-node-hit-diagnostic-only-v1','diagnosticOnly':True,'expected':names,'entries':[{'name':x,'status':('diagnostic-complete'if green else'unsafe-stop')if x==CASE else'not-run'}for x in names],'passed':0}
  matrix(m,green);pos+=1
  for k,v in (('passed',1),('diagnosticOnly',False),('expected',names[:-1])):
   n=copy.deepcopy(m);n[k]=v;deny(lambda:matrix(n,green))
 print(json.dumps({'scope':'actual compiled native probe closed journals/strict parser mutations only','positives':pos,'adversaries':neg,'noNativeClaim':True},sort_keys=True))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw-root',type=Path);p.add_argument('--manifest-sha256');p.add_argument('--output',type=Path);p.add_argument('--red',action='store_true');p.add_argument('--self-test',type=Path);a=p.parse_args()
 if a.self_test:self_test(a.self_test)
 else:
  must(a.raw_root and a.manifest_sha256 and a.output,'exact pinned diagnostic invocation')
  v=verify(a.raw_root,a.manifest_sha256,not a.red)
  a.output.write_text(json.dumps(v,ensure_ascii=False,indent=2)+'\n');print(json.dumps(v,ensure_ascii=False))
