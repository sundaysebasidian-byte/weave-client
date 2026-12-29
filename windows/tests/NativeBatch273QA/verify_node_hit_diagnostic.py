"""V35 isolated six original strict stages plus read-only stage7 visual phase.
No original seventh action or full native PASS. Prior ancestry checker retained
only for its original historical closed negative replay.
"""
from pathlib import Path
import argparse,sys,importlib.util,json,copy,re,xml.etree.ElementTree as ET
import verify_app_visual_hit as appvisual
import verify_v35_visual_phase as phaseproof
HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('node_hit_diag_agg',HERE/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(spec);sys.modules[spec.name]=agg;spec.loader.exec_module(agg)
CASE='typed-node-quality-selection-zh-compact';MODE='node-quality-selection';must=agg.must
MARK=phaseproof.MARK
def integer(v,a,b):return type(v)is int and a<=v<=b
def runtime(v):
 if type(v)is not str or not re.fullmatch(r'-?[0-9]+(?::-?[0-9]+){0,31}',v):return False
 a=v.split(':')
 return all(len(x)<=11 and str(int(x))==x and -2**31<=int(x)<2**31 for x in a)
def chain(j,physical,green):
 pid=physical['ownedPid'];hwnd=physical['ownedHwnd'];row=physical['row'];native=physical['nativeHit'];x=round(row['left']+row['width']/2);y=round(row['top']+row['height']/2)
 must(integer(pid,1,2**32-1)and integer(hwnd,1,2**63-1)and row['pid']==pid and row['id']=='TypedQa-bad'and row['type']=='ControlType.ListItem'and row['enabled']is True and row['offscreen']is False and runtime(row['runtimeId']),'actual exact owned visible selected row')
 must(type(native)is dict and set(native)=={'x','y','hit','root','foreground','pid'}and all(integer(native[k],-2**31,2**31-1)for k in ('x','y'))and (native['x'],native['y'])==(x,y) and integer(native['hit'],1,2**63-1)and native['root']==native['foreground']==hwnd and native['pid']==pid,'actual same native root/PID/point corroboration (never substitute UIA ancestry)')
 must(type(j)is dict and set(j)=={'schema','endpoint','ownedPid','ownedHwnd','x','y','phase','rows','errorHResult','completed'}and j['schema']=='physical-hit-chain-red-v1'and j['endpoint']=='node-row'and integer(j['ownedPid'],1,2**32-1)and j['ownedPid']==pid and integer(j['ownedHwnd'],1,2**63-1)and j['ownedHwnd']==hwnd and integer(j['x'],-2**31,2**31-1)and integer(j['y'],-2**31,2**31-1)and (j['x'],j['y'])==(x,y)and j['completed']is green,'exact bounded diagnostic identity/disposition')
 rows=j['rows'];must(type(rows)is list and len(rows)<=16 and (not green or len(rows)>0),'exact bounded ancestry')
 observed=[]
 for i,r in enumerate(rows):
  must(type(r)is dict and set(r)=={'depth','pid','ownerCheckPassed','runtimeId','runtimeReadStatus','runtimeMatches','idMatches','typeMatches','visible','enabled'}and integer(r['depth'],0,15)and r['depth']==i and (r['pid']is None or integer(r['pid'],0,2**32-1))and type(r['ownerCheckPassed'])is bool and type(r['runtimeMatches'])is bool and r['runtimeReadStatus']in ('not-read','numeric','unavailable'),'exact numeric safe ancestry row')
  sr=r['runtimeReadStatus'];must((runtime(r['runtimeId'])if sr=='numeric'else r['runtimeId']is None)and all(r[k]is None or type(r[k])is bool for k in ('idMatches','typeMatches','visible','enabled')),'no arbitrary provider strings or types')
  if r['ownerCheckPassed']:must(r['pid']==pid,'exact admitted owner')
  else:must(r['pid']!=pid and i==len(rows)-1 and not green and j['phase']=='owner'and not r['runtimeMatches']and all(r[k]is None for k in ('idMatches','typeMatches','visible','enabled')),'foreign/unknown terminates, no semantic reads past it')
  if r['runtimeMatches']:
   must(i==len(rows)-1 and r['ownerCheckPassed']and sr=='numeric'and r['runtimeId']==row['runtimeId'],'unique terminal exact target runtime')
   # Short-circuit fields are nullable only after an earlier failed predicate.
   values=[r[k]for k in ('idMatches','typeMatches','visible','enabled')]
   if green:must(values==[True,True,True,True],'actual exact target semantic/type/visibility/enabled')
   else:
    must(j['phase']=='semantic'and values!=[True,True,True,True],'adverse exact semantic boundary')
    # A COM read failure may leave the current and later flags unknown.
    first=next((z for z,v in enumerate(values)if v is not True),4)
    must(all(v is None for v in values[first+1:]),'no later reads after failing target field')
  else:
   # A nonterminal matched owner with a numeric identity never aliases target.
   if r['ownerCheckPassed']and sr=='numeric':must(r['runtimeId']!=row['runtimeId'],'nonterminal must not masquerade as target')
   must(all(r[k]is None for k in ('idMatches','typeMatches','visible','enabled')),'no semantic payload on unselected ancestry')
  if r['ownerCheckPassed']and sr=='numeric':
   must(r['runtimeId']not in observed,'no repeated owned identity');observed.append(r['runtimeId'])
  if i<len(rows)-1:must(r['ownerCheckPassed']and sr=='numeric'and not r['runtimeMatches'],'no foreign/unknown or target traversal')
 if green:
  must(j['phase']=='matched' and j['errorHResult']is None and rows[-1]['runtimeMatches']and physical['completed']is True and physical['failurePhase']is None,'actual original physical action admitted')
  hit=physical['peerHit'];must(type(hit)is dict and hit['depth']==len(rows)-1 and hit['runtimeId']==row['runtimeId'] and hit['id']==row['id'] and hit['pid']==pid and hit['hwnd']==hwnd and (hit['x'],hit['y'])==(x,y),'exact raw chain join to original physical hit')
 else:
  must(j['phase']in ('from-point','walker','owner','runtime','semantic','parent','no-element','depth-limit')and integer(j['errorHResult'],-2**31,2**31-1),'exact red failure phase/HRESULT')
  if j['phase']in ('from-point','walker'):must(not rows,'no chain before actual point/walker failure')
  if j['phase']=='owner':must(rows and not rows[-1]['ownerCheckPassed'],'actual first owner denial')
  if j['phase']=='runtime':must(rows and rows[-1]['ownerCheckPassed']and rows[-1]['runtimeReadStatus']=='not-read','actual runtime read failure')
  if j['phase']=='semantic':must(rows and rows[-1]['runtimeMatches'],'actual target semantic failure')
  if j['phase']=='parent':must(rows and rows[-1]['ownerCheckPassed']and not rows[-1]['runtimeMatches'],'actual parent acquisition failed')
  if j['phase']=='depth-limit':must(len(rows)==16 and rows[-1]['ownerCheckPassed']and not rows[-1]['runtimeMatches'],'actual unchanged 16-depth limit')
  must(physical['phase']==physical['failurePhase']=='hit'and physical['completed']is False and all(physical[k]is None for k in ('peerHit','initial','modifierDown','down','up','modifierUp','action','cleanup')),'actual red before any input')
  must(agg.held_json_equal(physical['failureHitChain'],j),'exact raw RED chain separately retained')
 return {'phase':j['phase'],'examined':len(rows),'numericOwned':len(observed),'firstAdversePid':None if green or not rows or rows[-1]['ownerCheckPassed']else rows[-1]['pid'],'noFullGateCredit':True}
def roster():return list(agg.TRAFFIC)+list(agg.TYPED)+list(agg.load_roster(agg))
def matrix(m,green):
 n=roster();must(type(m)is dict and set(m)=={'schema','diagnosticOnly','expected','entries','passed'}and m['schema']=='pr273-node-hit-diagnostic-only-v1'and m['diagnosticOnly']is True and type(m['passed'])is int and m['passed']==0 and len(n)==60 and m['expected']==n,'exact full60 roster, zero acceptance credit')
 must(m['entries']==[{'name':c,'status':('diagnostic-complete'if green else'unsafe-stop')if c==CASE else'not-run'}for c in n],'exact only selected one-case diagnostic')
def diagnostic_current_ordinary(pins):
 # Same official 1614 admission contract as full aggregate, now enforced
 # independently before a targeted receipt can be interpreted as complete.
 must(re.fullmatch('[0-9a-f]{40}',agg.PARENT) is not None,'unbound future product: diagnostic receipt forbidden until actual rebind')
 pin=pins['files']['expected-core-1614.json'];official=pins.get('actualCurrentOrdinaryCore1614')
 must(pins.get('base')==agg.PARENT and pins.get('tree')==agg.TREE and pins.get('prospectiveActualProductCommit')==agg.PARENT and pins.get('disabledSourcePrep') is False and pins.get('futureProductParentUnbound') is False and pins.get('conditional1614Only') is False and type(official)is dict and official.get('head')==agg.PARENT and official.get('actual1614UniqueAllPassed') is True and official.get('strictResultDefinitionEntryJoin') is True and type(official.get('executionCount'))is int and official['executionCount']==1614 and official.get('expectedRosterSHA256')==pin['sha256'],'actual official1614 identity gate mandatory; disabled conditional source is not diagnostic evidence')
def verify(raw,manifest_sha,green=True):
 must(re.fullmatch('[0-9a-f]{40}',agg.PARENT) is not None,'unbound future product: diagnostic receipt forbidden until actual rebind')
 pins=agg.read(raw,'source-input-pins.json');must(agg.safe_file(raw,'source-input-pins.json')==(HERE/'source-pins.json').read_bytes()and agg.digest(agg.safe_file(raw,'source-input-pins.json'))==manifest_sha and pins['diagnosticOnly']is True and pins['diagnosticTarget']==CASE and pins['requiredFullNativeCases']==60 and set(pins['overlays'])=={'typed'},'exact source-bound diagnostic-only manifest')
 diagnostic_current_ordinary(pins)
 parser=agg.parser_proof(raw,pins);early=agg.early_preflight(raw,parser);matrix(agg.read(raw,'case-matrix.json'),green)
 root=raw/CASE;app=agg.read(root,'app-process-final.json');driver=agg.read(raw,CASE+'-driver.owned-process.json');pid=app['ownedProcessId']
 must(integer(pid,1,2**32-1)and app['mode']==MODE and app['locale']=='zh','actual owned exact target')
 ready=agg.read(root,'app-ready.json');must(ready['mode']==MODE and ready['view']['locale']=='zh' and ready['view']['layout']=='compact'and ready['view']['theme']=='Dark','actual same original window locale/layout/theme')
 if not green:
  must(app['bodyCompleted'] is False and app['drained'] is True and driver['driverDrained'] is True and type(driver['actualExitCode']) is int and driver['actualExitCode']!=0,'actual incomplete read-only diagnostic remains RED')
  return {'schema':'node-app-visual-readonly-phase-diagnostic-receipt-v35','diagnosticOnly':True,'case':CASE,'actualHead':early['head'],'status':'diagnostic-incomplete','fullNativeCredit':0,'requiredFinalNativeCases':60}
 if green:
  must(agg.jobproof(app,driver)==pid,'actual normal isolated drain')
  must(agg.safe_file(root,'case-exit.txt',1024).decode('utf-8-sig').strip()==phaseproof.MARK,'no full native marker')
  t=agg.safe_file(root,'typed-refresh-native-trace.jsonl');q=agg.read(root,'parent-case-proof.json');must(q=={'case':CASE,'normalDrainVerified':True,'canonicalTraceMatched':True,'canonicalTraceSHA256':agg.digest(t),'sourceTraceSHA256':agg.digest(t),'traceBytes':len(t)},'actual parent canonical trace proof')
  agg.source_proof(raw,manifest_sha)
  before=agg.manifest(raw/'ordinary-before.json');after=agg.manifest(raw/'ordinary-after.json');agg.eq(before,after,'actual ordinary publication unchanged')
  builds=agg.read(raw,'qa-build-pins.json');must(set(builds)=={'typed'},'sole diagnostic publication')
  qb=agg.manifest(raw/'typed-publish-before.json');qa=agg.manifest(raw/'typed-publish-after.json');agg.eq(qb,qa,'immutable diagnostic publication')
  p=builds['typed'];h={n['path']:n['sha256'] for n in qb};ordinary=[n['sha256']for n in before if n['path']=='Weave.Windows.dll']
  must(len(ordinary)==1 and p['dll']!=ordinary[0]and p['dll']==h['Weave.Windows.dll']and p['exe']==h['Weave.Windows.exe']and p['patch']==pins['files']['typed-overlay.patch']['sha256']and p['manifest']==agg.digest(agg.safe_file(raw,'typed-publish-before.json',16*agg.MAX_JSON)) and not any(n.endswith(('mihomo.exe','Weave.Core.Service.exe'))for n in h),'exact separate isolated QA assembly, no real core/service')
  exp=agg.read(HERE,'expected-core-1614.json');prior=agg.read(HERE,'expected-core-1596.json');old=agg.read(HERE,'expected-core-1594.json');t=ET.fromstring(agg.safe_file(raw,'ordinary-core-tests.trx',8*agg.MAX_JSON));actual=agg.strict_current_core_trx(t,1614)
  agg.core_identity_279_navigation(actual,exp,prior,pins['navigationRestoreCoreFacts'],old,pins['diagnosticAdmissionCorrectionCoreFacts'],len(t.findall('.//{*}UnitTestResult')))
  result=phaseproof.verify_case(root,CASE,pid,agg,agg.load_roster(agg))
  must(result['actualStrictOriginalStages']==6 and result['stage7PhysicalInput']is False and result['fullNativeCredit']==0 and result['readOnlyPhaseProbe']['noFullGateCredit']is True,'exact read-only diagnostic six strict original stages, never full')
 return {'schema':'node-app-visual-readonly-phase-diagnostic-receipt-v35','diagnosticOnly':True,'case':CASE,'actualHead':early['head'],'status':'diagnostic-complete','exactReadOnlyPhaseProbe':result['readOnlyPhaseProbe'],'detail':result,'fullNativeCredit':0,'requiredFinalNativeCases':60}
def self_test(controls):
 d=json.loads(controls.read_text());p=1234;hwnd=1900566;P=2480;h={'x':404,'y':197,'hit':1900992,'root':hwnd,'foreground':hwnd,'pid':P}
 r={'id':'TypedQa-bad','type':'ControlType.ListItem','pid':P,'enabled':True,'offscreen':False,'runtimeId':'42:2097698:4:42','left':154,'top':167,'width':500,'height':60}
 pos=neg=0
 def deny(fn):
  nonlocal neg
  try:fn()
  except (ValueError,KeyError,TypeError,IndexError):neg+=1;return
  raise AssertionError('diagnostic false pass')
 green=[x for x in d['results']if x['new']['journal']['completed']]
 red=[x for x in d['results']if not x['new']['journal']['completed']]
 # Actual closed producer controls: success and true numeric owner denial.
 for a in green:
  q=a['new'];j=q['journal'];ph=dict(ownedPid=P,ownedHwnd=hwnd,row=r,nativeHit=h,completed=True,failurePhase=None,peerHit=q['value']);chain(j,ph,True);pos+=1
  for k,v in (('ownedPid',True),('ownedHwnd',1),('x',405),('completed',False),('phase','owner'),('errorHResult',1)):
   n=copy.deepcopy(j);n[k]=v;deny(lambda:chain(n,ph,True))
  for k,v in (('pid',2),('runtimeId','1:secret'),('ownerCheckPassed',False),('enabled',False),('visible',False),('typeMatches',False),('idMatches',False)):
   n=copy.deepcopy(j);n['rows'][-1][k]=v;deny(lambda:chain(n,ph,True))
  n=copy.deepcopy(j);n['rows'][-1]['foreignName']='secret';deny(lambda:chain(n,ph,True))
 for a in red:
  if a['case'] in ('wrong-runtime-empty','wrong-runtime-too-long'):continue # unknown numeric ID intentionally diagnostic-incomplete (never a false green)
  q=a['new'];j=q['journal'];ph=dict(ownedPid=P,ownedHwnd=hwnd,row=r,nativeHit=h,completed=False,phase='hit',failurePhase='hit',peerHit=None,initial=None,modifierDown=None,down=None,up=None,modifierUp=None,action=None,cleanup=None,failureHitChain=j)
  chain(j,ph,False);pos+=1
  for k,v in (('down',{'inputCount':1}),('initial',{'read':True}),('completed',True),('peerHit',{})):
   n=copy.deepcopy(ph);n[k]=v;deny(lambda:chain(j,n,False))
  n=copy.deepcopy(j);n['privateName']='secret';deny(lambda:chain(n,ph,False))
 names=roster()
 for green in (True,False):
  m={'schema':'pr273-node-hit-diagnostic-only-v1','diagnosticOnly':True,'expected':names,'entries':[{'name':x,'status':('diagnostic-complete'if green else'unsafe-stop')if x==CASE else'not-run'}for x in names],'passed':0}
  matrix(m,green);pos+=1
  for k,v in (('passed',1),('diagnosticOnly',False),('expected',names[:-1])):
   n=copy.deepcopy(m);n[k]=v;deny(lambda:matrix(n,green))
  n=copy.deepcopy(m);n['entries'][0]['status']='passed';deny(lambda:matrix(n,green))
 print(json.dumps({'scope':'closed actual source-adapter journals/strict parser mutation controls only','positives':pos,'adversaries':neg,'noNativeClaim':True},sort_keys=True))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw-root',type=Path);p.add_argument('--manifest-sha256');p.add_argument('--output',type=Path);p.add_argument('--red',action='store_true');p.add_argument('--self-test',type=Path);a=p.parse_args()
 if a.self_test:self_test(a.self_test)
 else:
  must(a.raw_root and a.manifest_sha256 and a.output,'exact pinned diagnostic invocation')
  v=verify(a.raw_root,a.manifest_sha256,not a.red)
  a.output.write_text(json.dumps(v,ensure_ascii=False,indent=2)+'\n');print(json.dumps(v,ensure_ascii=False))
