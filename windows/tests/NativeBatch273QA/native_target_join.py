"""Strict current-run continuation of exact .53 24 unaccepted desktop cases.
Previously strict 36 remain separately bound to immutable actual raw. No full60,
prior case credit, ordinary/affected duplication, or synthetic native result.
"""
from pathlib import Path
import argparse,os,sys,hashlib
import native_shard_join as j
H=lambda b:hashlib.sha256(b).hexdigest()
need=j.need
P=Path(__file__).resolve().parent
PRIOR_HEAD='04ccc50a9f3804f32b721f1dcc968f802eea3945'
PRIOR_RAW='7ecc49114c5368dea56f343d2cbec1b271e14893c3f5273b8be62deed2b60ba5'
def target_plan(p,pins,original,canonical):
 need(type(p)is dict and set(p)==set('schema product priorRun priorHead priorSourceManifestSHA256 priorRawSHA256 priorStrictReceiptSHA256 originalPlanSHA256 priorAccepted36 required24 reopenDependencies shards originalSingleRunBudgetMS ordinaryManifestSHA256 oldNativeCredit'.split()),'exact continuation plan field roster')
 need(p['schema']=='weave-native053-target24-v1' and p['product']==j.PARENT and type(p['priorRun'])is int and p['priorRun']==52755773331 and p['priorHead']==PRIOR_HEAD and p['priorRawSHA256']==PRIOR_RAW and p['priorSourceManifestSHA256']=='48801f1389c4d52102cfacef703e81893ec086a438f0efa479ba7f3788098f87' and j.hexn(p['priorStrictReceiptSHA256']) and p['originalPlanSHA256']==pins['nativeShardPlanSHA256'] and p['ordinaryManifestSHA256']=='a9e55597e178159018c053dba8ad360ced6f98a15fe1c647a1f0a60dd20aacd8' and type(p['originalSingleRunBudgetMS'])is int and p['originalSingleRunBudgetMS']==2400000 and type(p['oldNativeCredit'])is int and p['oldNativeCredit']==0,'exact prior source/custody, current actual original payload and no new old credit')
 a,b=p['priorAccepted36'],p['required24']
 need(type(a)is list and type(b)is list and len(a)==len(set(a))==36 and len(b)==len(set(b))==24 and set(a).isdisjoint(b) and set(a)|set(b)==set(canonical) and len(canonical)==60 and a==[x for x in canonical if x in a] and b==[x for x in canonical if x in b],'exact original disjoint 36+24')
 need(p['reopenDependencies']==j.DEPENDENCIES and all((c in a)==(s in a)for c,s in j.DEPENDENCIES.items()),'no predecessor split across actual runs')
 prior={x['name']:x for x in original['originalActualSchedule']};seen={};groups=[]
 need(type(p['shards'])is list and len(p['shards'])==4,'exact four target shards')
 for i,g in enumerate(p['shards'],1):
  need(type(g)is dict and set(g)=={'shard','caseCount','ordered','dependencies'} and type(g['shard'])is int and g['shard']==i and type(g['caseCount'])is int and g['caseCount']==6 and type(g['ordered'])is list and len(g['ordered'])==6,'each exact target6')
  names=[]
  for n,x in enumerate(g['ordered']):
   name=x['name'];need(name in b and name not in seen and x==prior[name],'no old repeat or changed original argument/cap');seen[name]=(i,n);names.append(name)
  need(g['dependencies']=={c:s for c,s in j.DEPENDENCIES.items()if c in names},'exact target dependency roster');groups.append(names)
 need(set(seen)==set(b)and all(seen[c][0]==seen[s][0]and seen[s][1]<seen[c][1]for c,s in j.DEPENDENCIES.items()if c in b),'actual complete24 plan with five exact same-host dependencies')
 return groups
def scoped(a,root,case,roster,typed):
 c=root/case;app=a.read(c,'app-process-final.json');driver=a.read(root,case+'-driver.owned-process.json');pid=a.jobproof(app,driver)
 a.must(not list(c.glob('red-*'))and not(c/'typed-viewport-diagnostic.json').exists(),'no red proof credited')
 a.must(a.safe_file(c,'case-exit.txt',65536).decode('utf-8').startswith('PASS:'),'complete actual case driver')
 n='traffic-native-trace.jsonl'if case in a.TRAFFIC else 'typed-refresh-native-trace.jsonl';p=a.read(c,'parent-case-proof.json');b=a.safe_file(c,n)
 a.must(p['case']==case and a.yes(p['normalDrainVerified'])and a.yes(p['canonicalTraceMatched'])and p['canonicalTraceSHA256']==p['sourceTraceSHA256']==H(b)and p['traceBytes']==len(b),'actual parent trace/drain')
 if case in a.TRAFFIC:
  loc,layout,mode,theme=a.TRAFFIC[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale');v=a.check_traffic(c,case,pid,loc,layout,mode,theme);a.check_ipc_signals(c,a.traffic_ipc_expected(c,mode))
 elif case in roster:
  mode,loc,layout,theme=a.EXACT_SPECS[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale');v=a.check_extended(c,case,pid,a,roster)
 else:
  mode,loc,n=a.TYPED[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale')
  if mode=='share-lifecycle':v=a.check_share(c,case,pid,loc)
  else:typed[case]=a.check_typed(c,case,pid,mode,loc,n);v=typed[case][3]
  a.check_ipc_signals(c,{'viewport-ready.ack':b'viewport-ready'})
 return v
def basic_reopen(a,raw,source,typed):
 origin=typed['typed-'+source];reopen=typed['typed-reopen-'+source];proof=a.read(raw/('typed-reopen-'+source),'reopen-parent-proof.json')
 a.must(proof['sourceCase']=='typed-'+source and proof['sourceMode']==source and proof['targetCase']=='typed-reopen-'+source and a.yes(proof['normalDrainVerified']),'actual predecessor parent binding')
 sr=raw/('typed-'+source)
 a.eq(proof['postCloseSHA256'],a.digest(a.safe_file(sr,'post-close-durable-hashes.json')),'actual predecessor post-close receipt digest')
 a.eq(proof['appFinalSHA256'],a.digest(a.safe_file(sr,'app-process-final.json')),'actual predecessor app drain digest')
 a.eq(proof['driverSHA256'],a.digest(a.safe_file(raw,'typed-'+source+'-driver.owned-process.json')),'actual predecessor driver drain digest')
 a.eq(reopen[0]['durable']['hashes'],origin[2]['hashes'],'actual fresh process copied exact post-close encrypted bytes '+source)
 for n,v in a.records(origin[1],'durable').items():a.eq(a.durable_identity(a.records(reopen[0],'durable')[n]),a.durable_identity(v),'actual fresh reopened full durable identity')
 a.eq(reopen[0]['durable']['routes'],origin[1]['durable']['routes'],'actual fresh reopened routes')
 good=a.records(reopen[0],'durable')['QA Good'];a.must(len(good['nodes'])==3 and a.yes(reopen[0]['view']['usable'])and a.no(reopen[0]['view']['requiresReopen']),'fresh process library readiness')
 pref=reopen[0]['durable']['preferences'];a.must(pref['nodeId']==good['nodes'][0]['Id'] and pref['chainNodeId']==good['nodes'][1]['Id'] and pref['subscriptionId']==good['Id'] and pref['chainSubscriptionId']==good['Id'],'actual reopened synthetic fixed and chain preferences')
 v=reopen[0]['view'];a.must(v['selected']==pref['subscriptionId'] and v['fixedNode']==pref['nodeId'] and v['chainSubscription']==pref['chainSubscriptionId'] and v['chainNode']==pref['chainNodeId'],'actual fresh controls match decoded preferences')
def collect(builder,shards,receipts,h,run,trans,build_result,shards_result):
 a=j.load_aggregate();roster=a.load_roster(a);canonical=list(a.TRAFFIC)+list(a.TYPED)+list(roster)
 m=j.safe(P,'source-pins.json');pins=j.decode(m);j.current_plan(pins,canonical,a.TRAFFIC,roster)
 b=j.safe(P,'native-target-plan.json');need(H(b)==pins['nativeTargetPlanSHA256'] and j.same_pin(b,pins['files']['native-target-plan.json']),'exact pinned target plan')
 p=j.decode(b);original=j.read(P,'native-shard-plan.json');groups=target_plan(p,pins,original,canonical)
 need(build_result=='success'and shards_result=='success','actual same-run target builder/all sharded gates required')
 need(j.safe(builder,'source-input-pins.json')==m,'exact source manifest actual builder')
 s=j.verify_shared(builder,pins,m,h,run,trans);a.source_proof(builder,H(m));a.early_preflight(builder,a.parser_proof(builder,pins))
 reuse=a.verify_current_ordinary_reuse(builder,pins,j.read(builder,'ordinary-before.json'),h);need(reuse['run']==run and reuse['ordinaryHead']==j.PARENT,'exact actual current ordinary reuse')
 import xml.etree.ElementTree as ET
 raw=j.safe(builder,'ordinary-core-tests.trx');c=a.strict_current_core_trx(ET.fromstring(raw),1679);need(c==j.read(P,'expected-core-1679.json') and H(raw)==reuse['ordinaryCoreTRX'],'exact actual Core1679 raw')
 need(shards.is_dir()and not shards.is_symlink()and {x.name for x in shards.iterdir()}=={f'Weave-Windows-native60-shard-{i}'for i in range(1,5)},'exact target four raw roots')
 bt=j.read(builder,'qa-timing-before-aggregate.json');j.timing_segment(bt,j.caps_builder(),lambda n:j.read(builder,n+'.owned-process.json'));j.final_clock(bt,j.read(builder,'qa-timing-final.json'));clocks=[bt['elapsedMs']];final=[j.read(builder,'qa-timing-final.json')['elapsedMs']]
 out={}
 for i,g in enumerate(groups,1):
  root=shards/f'Weave-Windows-native60-shard-{i}';j.verify_shard(root,i,g,pins,m,s,h,run,trans,builder)
  t=j.read(root,'qa-timing-before-aggregate.json');j.timing_segment(t,{n+'-driver':j.cap_case(n,a.TRAFFIC,roster)for n in g},lambda n:j.read(root,n+'.owned-process.json'));j.final_clock(t,j.read(root,'qa-timing-final.json'));clocks.append(t['elapsedMs']);final.append(j.read(root,'qa-timing-final.json')['elapsedMs'])
  typed={}
  for case in g:need(case not in out,'no duplicate actual case');out[case]={'shard':i,'strict':scoped(a,root,case,roster,typed)}
  for source in ('selected-all','cancel'):
   if 'typed-reopen-'+source in typed:basic_reopen(a,root,source,typed)
 need(set(out)==set(p['required24'])and len(out)==24,'exact target24 actual cases only')
 j.aggregate_budget(clocks,final)
 proof={'schema':'weave-native053-target24-actual-v1','scope':'current actual target24 strict structural PASS only; prior36 independently replayed separately; no full60 or optical/release credit','head':h,'run':run,'product':j.PARENT,'sourceManifestSHA256':H(m),'targetPlanSHA256':H(b),'priorRun':p['priorRun'],'priorHead':p['priorHead'],'priorStrictReceiptSHA256':p['priorStrictReceiptSHA256'],'priorRawSHA256':p['priorRawSHA256'],'targetCases':out,'sameOrdinary':reuse,'currentSumMs':sum(final),'currentBeforeAggregateMs':sum(clocks),'priorTimeNotAdded':True,'coreCount':1679,'priorNativeCredit':0}
 j.write(receipts,'target24-receipt.json',proof);return proof
def main():
 ap=argparse.ArgumentParser()
 for n in ('builder','shards','joined','receipt-dir'):ap.add_argument('--'+n,type=Path,required=True)
 a=ap.parse_args();a.receipt_dir.mkdir();result={'schema':'weave-native053-target-disposition-v1','result':'RED','currentStrictCases':0,'strictNative60Credit':0}
 try:
  h,run=j.validate_push();trans=j.transport(os.environ);p=collect(a.builder,a.shards,a.receipt_dir,h,run,trans,os.environ.get('WEAVE_NATIVE_BUILD_RESULT'),os.environ.get('WEAVE_NATIVE_SHARDS_RESULT'));result.update(result='STRUCTURAL_TARGET_PASS_PENDING_INDEPENDENT_OPTICAL',currentStrictCases=24,head=h,runId=run,currentSumMs=p['currentSumMs'])
 finally:j.write(a.receipt_dir,'join-disposition.json',result)
if __name__=='__main__':main()
