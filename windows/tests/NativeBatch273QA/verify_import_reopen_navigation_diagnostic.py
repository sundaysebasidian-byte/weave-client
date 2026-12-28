"""Exact three original cases, targeted diagnostic only. Full 60 gate unrun."""
from pathlib import Path
import argparse,sys,importlib.util,json,copy
import verify_features as feat
from verify_extended_native import load_roster,check_extended
HERE=Path(__file__).resolve().parent
spec=importlib.util.spec_from_file_location('exact_v20_diagnostic_agg',HERE/'aggregate-native-raw.py');agg=importlib.util.module_from_spec(spec);sys.modules[spec.name]=agg;spec.loader.exec_module(agg)
must=agg.must
TARGETS=['typed-import-ingress-en-wide','typed-import-ingress-reopen-zh-compact','typed-navigation-visits-zh-compact']
MODES=['import-ingress','import-ingress-reopen','navigation-visits']
EXPECTED=[7,1,6]
ADMISSION={'schema':'import-reopen-navigation-diagnostic-admission-v20','diagnosticOnly':True,'productParent':agg.PARENT,'ordinaryDllSha256':'a2ab2d60cc996201b13be417269a631100e415f946836120353c0915aa93f232','targets':TARGETS,'requiredEntireFinalGate':60,'ordinaryCorePreviouslyVerified':1596,'noAcceptanceCredit':True}
def matrix(m,roster):
 must(type(m)is dict and set(m)=={'schema','diagnosticOnly','expected','entries','passed'}and m['schema']=='pr273-import-reopen-navigation-diagnostic-v20' and m['diagnosticOnly'] is True and m['expected']==roster and len(roster)==60 and len(set(roster))==60 and type(m['passed'])is int and m['passed']==0,'exact original roster and zero full native credit')
 must(m['entries']==[{'name':c,'status':'diagnostic-prefix-complete'if c in TARGETS else'not-run'}for c in roster],'exact three original diagnostic cases, remaining57 unrun')
def diagnostic_source(raw,pins):
 # Strict independent exact source proof from full aggregate adapted only
 # to one actual requested typed QA publication, not imaginary traffic work.
 events=[agg.parse(line)for line in agg.safe_file(raw,'source-pins.jsonl').splitlines()if line.strip()]
 must(events and all(agg.yes(x['matched'])for x in events),'actual source matched')
 seen=set()
 def one(stage,file):
  k=(stage,file);must(k not in seen,'duplicate checked source key');seen.add(k)
  rows=[e for e in events if e['stage']==stage and e['file']==file]
  must(len(rows)==1,'actual exact source check '+stage+' '+file);return rows[0]
 def match(e,h,size):
  must(e['actualSha256']==e['expectedSha256']==h and e['actualBytes']==e['expectedBytes']==size and type(e['actualBytes'])is int and agg.yes(e['exists']),'exact actual pinned bytes')
 for name,v in pins['files'].items():
  rawfile=agg.safe_file(HERE,name)
  must(agg.digest(rawfile)==v['sha256'] and len(rawfile)==v['bytes'],'exact actually used manifest file')
  match(one('qa-file',name),v['sha256'],v['bytes'])
 rawmanifest=agg.safe_file(raw,'source-input-pins.json')
 match(one('input-manifest','source-pins.json'),agg.digest(rawmanifest),len(rawmanifest))
 for stage,applied in (('candidate-archive',False),('overlay-applied',True),('overlay-reversed',False),('overlay-reapplied',True),('post-build',True),('post-build-reversed',False)):
  for e in pins['overlays']['typed']['pins']:
   absent=not applied and e['oldSHA256'] is None
   q=one('typed-'+stage,e['path'] if absent else Path(e['path']).name)
   if absent:must(agg.yes(q['expectedAbsent']) and agg.no(q['exists']),'exact reversed expected absence')
   else:match(q,e['newSHA256']if applied else e['oldSHA256'],e['newBytes']if applied else e['oldBytes'])
 must(len(seen)==len(events),'no missing or extra actual typed source event')
 return len(seen)
def verify(raw):
 a=agg.read(raw,'diagnostic-admission.json')
 must(a==ADMISSION and all(a[x]is True for x in ('diagnosticOnly','noAcceptanceCredit'))and type(a['requiredEntireFinalGate'])is int and type(a['ordinaryCorePreviouslyVerified'])is int,'exact diagnostic-only admission and prior ordinary, not current core')
 pins=agg.read(raw,'source-input-pins.json')
 must(agg.safe_file(raw,'source-input-pins.json')==agg.safe_file(HERE,'source-pins.json') and pins['base']==agg.PARENT and pins['tree']==agg.TREE and pins['workflowBlob']==agg.WORKFLOW and pins['pushRef']==agg.PUSH_REF and pins['pushRepo']==agg.PUSH_REPO and pins['diagnosticOnly']is True and pins['diagnosticTargets']==TARGETS and type(pins['requiredFullNativeCases'])is int and pins['requiredFullNativeCases']==60,'exact diagnostic source, full60 remains mandatory')
 sourcechecks=diagnostic_source(raw,pins)
 parser=agg.parser_proof(raw,pins);early=agg.early_preflight(raw,parser)
 roster=load_roster(agg);names=list(agg.TRAFFIC)+list(agg.TYPED)+list(roster)
 matrix(agg.read(raw,'case-matrix.json'),names)
 q=agg.read(raw,'qa-build-pins.json');must(type(q)is dict and set(q)=={'typed'},'exact one typed QA publish')
 qb=agg.manifest(raw/'typed-publish-before.json');qa=agg.manifest(raw/'typed-publish-after.json');agg.eq(qb,qa,'unchanged actual isolated typed publish');v=q['typed'];h={x['path']:x['sha256']for x in qb}
 must(type(v)is dict and set(v)=={'dll','exe','patch','manifest'}and v['dll']==h['Weave.Windows.dll']!=ADMISSION['ordinaryDllSha256'] and v['exe']==h['Weave.Windows.exe'] and v['manifest']==agg.digest(agg.safe_file(raw,'typed-publish-before.json',16*agg.MAX_JSON))and v['patch']==pins['files']['typed-overlay.patch']['sha256'] and not any(n.endswith(('mihomo.exe','Weave.Core.Service.exe'))for n in h),'exact actual separate QA binary and no real core or service')
 results={}
 for case,mode,count in zip(TARGETS,MODES,EXPECTED):
  root=raw/case;app=agg.read(root,'app-process-final.json');driver=agg.read(raw,case+'-driver.owned-process.json');pid=agg.jobproof(app,driver)
  loc,layout,theme,_=feat.SPECS[mode];must(app['mode']==mode and app['locale']==loc,'exact actual target mode/locale')
  must(agg.safe_file(root,'case-exit.txt',65536).decode('utf-8-sig').startswith('DIAGNOSTIC ONLY: owned original native case and final cleanup completed; no full60 acceptance credit'),'exact diagnostic-only marker')
  t=agg.safe_file(root,'typed-refresh-native-trace.jsonl');p=agg.read(root,'parent-case-proof.json')
  must(p=={'case':case,'normalDrainVerified':True,'canonicalTraceMatched':True,'canonicalTraceSHA256':agg.digest(t),'sourceTraceSHA256':agg.digest(t),'traceBytes':len(t)} and p['normalDrainVerified']is True and p['canonicalTraceMatched']is True and type(p['traceBytes'])is int,'actual verified canonical parent trace')
  supplied=set(x.name for x in root.iterdir());must(supplied==set(feat.roster(mode)[0])==set(roster[case]['required']) and not any(x.is_symlink()or not x.is_file()for x in root.iterdir()),'exact complete safe original scoped raw evidence roster')
  result=check_extended(root,case,pid,agg,roster)
  must(result=={'mode':mode,'stages':count,'requests':0,'exactOwnedFrames':count,'privatePayloadFilesExported':0} and all(type(result[k])is int for k in ('stages','requests','exactOwnedFrames','privatePayloadFilesExported')),'actual strict original case')
  results[case]=result
 for name in set(names)-set(TARGETS):must(not(raw/name).exists(),'foreign original case evidence')
 must(not(raw/'native-receipt.json').exists(),'no fabricated full gate receipt')
 return {'schema':'import-reopen-navigation-diagnostic-receipt-v20','diagnosticOnly':True,'actualHead':early['head'],'sourceChecks':sourcechecks,'actualTargets':results,'actualOriginalStages':14,'remainingOriginalCasesNotRun':57,'fullNativeCredit':0,'requiredFinalNativeCases':60}
def self_test():
 r=list(agg.TRAFFIC)+list(agg.TYPED)+list(load_roster(agg))
 m={'schema':'pr273-import-reopen-navigation-diagnostic-v20','diagnosticOnly':True,'expected':r,'entries':[{'name':c,'status':'diagnostic-prefix-complete'if c in TARGETS else'not-run'}for c in r],'passed':0}
 matrix(m,r);neg=0
 def reject(x):
  nonlocal neg
  try:matrix(x,r)
  except (ValueError,KeyError,TypeError,IndexError):neg+=1;return
  raise AssertionError('false targeted matrix pass')
 for key,v in [('passed',1),('passed',False),('diagnosticOnly',False),('expected',r[:-1])]:
  a=copy.deepcopy(m);a[key]=v;reject(a)
 for i in range(60):
  a=copy.deepcopy(m);a['entries'][i]['status']='passed';reject(a)
  a=copy.deepcopy(m);a['entries'][i]['status']='unsafe-stop';reject(a)
 print('exact targeted three/14 stages, 57 not-run, zero full native credit; matrix controls',neg,'negative')
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--self-test',action='store_true');p.add_argument('--raw-root',type=Path);a=p.parse_args()
 if a.self_test:self_test()
 else:
  must(a.raw_root is not None and a.raw_root.is_dir() and not a.raw_root.is_symlink(),'actual raw root')
  result=verify(a.raw_root)
  with (a.raw_root/'import-reopen-nav-diagnostic-receipt.json').open('x',encoding='utf-8')as f:json.dump(result,f,indent=2);f.write('\n')
  print(json.dumps(result,sort_keys=True))
