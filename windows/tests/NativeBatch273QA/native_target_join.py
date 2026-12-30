"""Strict current-run continuation of exact .54 two unaccepted desktop cases.
Previously strict 58 remain separately bound to immutable actual raw. No full60,
prior case credit, ordinary/affected duplication, or synthetic native result.
"""
from pathlib import Path
import argparse,os,sys,hashlib
import native_shard_join as j
H=lambda b:hashlib.sha256(b).hexdigest()
need=j.need
P=Path(__file__).resolve().parent
PRIOR_HEAD='0c831e8919170ea2009ce1ff0f82689b8134e950'
PRIOR_RAW='1351eafe31531e70c74c96c52695efe084de843e96643cd661bdd3e8ee64ad73'
def target_plan(p,pins,original,canonical):
 need(type(p)is dict and set(p)==set('schema product priorRun priorHead priorSourceManifestSHA256 priorRawSHA256 priorStrictReceiptSHA256 originalPlanSHA256 priorAccepted59 required1 priorRateActualRun priorRateActualHead priorRateRawSHA256 priorRateReceiptSHA256 reopenDependencies shards originalSingleRunBudgetMS ordinaryManifestSHA256 oldNativeCredit'.split()),'exact continuation plan field roster')
 need(p['schema']=='weave-native054-target1-v1' and p['product']==j.PARENT and type(p['priorRun'])is int and p['priorRun']==52774328744 and p['priorHead']==PRIOR_HEAD and p['priorRawSHA256']==PRIOR_RAW and p['priorSourceManifestSHA256']=='21f639bae19d383821d9c4748cad8540d35e183429cd73b2f5c88423541be857' and p['priorStrictReceiptSHA256']=='7c1304621f7350d51150466f04ff8b5af9dd4762030059f027eeb21a479019bb' and p['originalPlanSHA256']==pins['nativeShardPlanSHA256'] and p['ordinaryManifestSHA256']=='f0f21557b8321e1af95ec6a6deaaa51cdfc4c4b1276280c33d864f20801aeecf' and type(p['originalSingleRunBudgetMS'])is int and p['originalSingleRunBudgetMS']==2400000 and type(p['oldNativeCredit'])is int and p['oldNativeCredit']==0,'exact prior source/custody, current actual original payload and no new old credit')
 need(p['priorRateActualRun']==52782473079 and p['priorRateActualHead']=='b192b3e99442050735e8d70dd4347167771913ae' and p['priorRateRawSHA256']=='702ededc1d613dcd9f5538552702b1142ca37e6d8d0931ab65df4448f9722d7c' and p['priorRateReceiptSHA256']=='0c85043c7a84f4a7604dc301495fa55aff66ee662b64abf82bc92dc1ab1315af', 'exact independently replayed new rate case provenance')
 a,b=p['priorAccepted59'],p['required1']
 need(type(a)is list and type(b)is list and len(a)==len(set(a))==59 and len(b)==len(set(b))==1 and set(a).isdisjoint(b) and set(a)|set(b)==set(canonical) and len(canonical)==60 and a==[x for x in canonical if x in a] and b==[x for x in canonical if x in b],'exact original disjoint 59+1')
 need(p['reopenDependencies']==j.DEPENDENCIES and all((c in a)==(s in a)for c,s in j.DEPENDENCIES.items()),'no predecessor split across actual runs')
 prior={x['name']:x for x in original['originalActualSchedule']};seen={};groups=[]
 need(type(p['shards'])is list and len(p['shards'])==1,'exact one target shard')
 for i,g in enumerate(p['shards'],1):
  need(type(g)is dict and set(g)=={'shard','caseCount','ordered','dependencies'} and type(g['shard'])is int and g['shard']==i and type(g['caseCount'])is int and g['caseCount']==1 and type(g['ordered'])is list and len(g['ordered'])==1,'each exact target1')
  names=[]
  for n,x in enumerate(g['ordered']):
   name=x['name'];need(name in b and name not in seen and x==prior[name],'no old repeat or changed original argument/cap');seen[name]=(i,n);names.append(name)
  need(g['dependencies']=={c:s for c,s in j.DEPENDENCIES.items()if c in names},'exact target dependency roster');groups.append(names)
 need(set(seen)==set(b)and all(seen[c][0]==seen[s][0]and seen[s][1]<seen[c][1]for c,s in j.DEPENDENCIES.items()if c in b),'actual complete1 plan, no unaccepted reopen pairs')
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
 raw=j.safe(builder,'ordinary-core-tests.trx');c=a.strict_current_core_trx(ET.fromstring(raw),1696);need(c==j.read(P,'expected-core-1696.json') and H(raw)==reuse['ordinaryCoreTRX'],'exact actual Core1696 raw')
 need(shards.is_dir()and not shards.is_symlink()and {x.name for x in shards.iterdir()}=={f'Weave-Windows-native60-shard-{i}'for i in range(1,2)},'exact target one raw root')
 bt=j.read(builder,'qa-timing-before-aggregate.json');j.timing_segment(bt,j.caps_builder(),lambda n:j.read(builder,n+'.owned-process.json'));j.final_clock(bt,j.read(builder,'qa-timing-final.json'));clocks=[bt['elapsedMs']];final=[j.read(builder,'qa-timing-final.json')['elapsedMs']]
 out={}
 for i,g in enumerate(groups,1):
  root=shards/f'Weave-Windows-native60-shard-{i}';j.verify_shard(root,i,g,pins,m,s,h,run,trans,builder)
  t=j.read(root,'qa-timing-before-aggregate.json');j.timing_segment(t,{n+'-driver':j.cap_case(n,a.TRAFFIC,roster)for n in g},lambda n:j.read(root,n+'.owned-process.json'));j.final_clock(t,j.read(root,'qa-timing-final.json'));clocks.append(t['elapsedMs']);final.append(j.read(root,'qa-timing-final.json')['elapsedMs'])
  typed={}
  for case in g:need(case not in out,'no duplicate actual case');out[case]={'shard':i,'strict':scoped(a,root,case,roster,typed)}
  for source in ('selected-all','cancel'):
   if 'typed-reopen-'+source in typed:basic_reopen(a,root,source,typed)
 need(set(out)==set(p['required1'])and len(out)==1,'exact target1 actual case only')
 need(len(clocks)==len(final)==2 and all(type(x)is int and 0<x<=2400000 for x in clocks+final) and all(a<=b for a,b in zip(clocks,final)) and sum(clocks)<=sum(final)<=2400000,'original 2400s same-run target clock bound, one builder and one native shard')
 proof={'schema':'weave-native054-target1-actual-v1','scope':'current actual final target1 strict structural PASS only; prior59 independently replayed separately; no full60 or optical/release credit','head':h,'run':run,'product':j.PARENT,'sourceManifestSHA256':H(m),'targetPlanSHA256':H(b),'priorRun':p['priorRun'],'priorHead':p['priorHead'],'priorStrictReceiptSHA256':p['priorStrictReceiptSHA256'],'priorRawSHA256':p['priorRawSHA256'],'targetCases':out,'sameOrdinary':reuse,'currentSumMs':sum(final),'currentBeforeAggregateMs':sum(clocks),'priorTimeNotAdded':True,'coreCount':1696,'priorNativeCredit':0}
 j.write(receipts,'target1-receipt.json',proof);return proof
def main():
 ap=argparse.ArgumentParser()
 for n in ('builder','shards','joined','receipt-dir'):ap.add_argument('--'+n,type=Path,required=True)
 a=ap.parse_args();a.receipt_dir.mkdir();result={'schema':'weave-native054-target-disposition-v1','result':'RED','currentStrictCases':0,'strictNative60Credit':0}
 try:
  h,run=j.validate_push();trans=j.transport(os.environ);p=collect(a.builder,a.shards,a.receipt_dir,h,run,trans,os.environ.get('WEAVE_NATIVE_BUILD_RESULT'),os.environ.get('WEAVE_NATIVE_SHARDS_RESULT'));result.update(result='STRUCTURAL_TARGET_PASS_PENDING_INDEPENDENT_OPTICAL',currentStrictCases=1,head=h,runId=run,currentSumMs=p['currentSumMs'])
 finally:j.write(a.receipt_dir,'join-disposition.json',result)
if __name__=='__main__':main()
