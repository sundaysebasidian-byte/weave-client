"""Strict target-only native continuation; preserve distinct old/new run provenance."""
from __future__ import annotations
import argparse, pathlib, os, sys, json, subprocess, xml.etree.ElementTree as ET
import native_shard_join as J
from native_shard_join import need,hexn,keys,safe,read,SHA,pin,same_pin,decode,matrix,PROOFS,LOCAL_FILES,check_local_source,DEPENDENCIES,REF,PARENT,REPO
P=pathlib.Path(__file__).resolve().parent
PRIOR_RUN=52696590482;PRIOR_HEAD='9800765c585b5944451f790506cbc2bec50f62a8';PRIOR_ORD=18218827178;ORD_SHA='0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6';ORD_MAN='ae57bcb102ab3dfe8c4c5122f9f4b3f1f13ca5165b01f0e185098e5739b4437d';CORE_TRX='03ea2e9b74935cb5b9df1d2490f433cb4911b320e283ed7a8062a513c36ab11b'
PRIOR_RAW='1c06653f99fa79013286864c7b8bbefcf96b247c81bc494595cf930f1834aae0'
PRIOR332_STRICT7=['traffic-full-zh-compact', 'traffic-localization-zh-wide', 'typed-node-selection-intent-zh-compact', 'traffic-saturation-zh-compact', 'traffic-full-en-wide', 'traffic-localization-en-compact', 'typed-domain-rule-recovery-zh-compact']
PRIOR335_STRICT6=['typed-navigation-visits-zh-compact', 'traffic-rate-freshness-zh-compact', 'typed-inspector-session-lease-en-wide', 'traffic-rate-freshness-en-compact', 'traffic-rate-freshness-en-wide', 'traffic-rate-freshness-zh-wide']
PRIOR335_STRICT_PINS=[{'case': 'typed-navigation-visits-zh-compact', 'shard': 1, 'artifactId': 18229815221, 'rawSHA256': '6ab8171fa1b34e7958dc0612180f97c42f3352239fd4350c2a5646f93b5cc031', 'sourceTrace': '17c09cbf6f6d17c2815fd4c574e245e9421c945bd09daa677ea77e0424936bb0'}, {'case': 'traffic-rate-freshness-zh-compact', 'shard': 2, 'artifactId': 18228089070, 'rawSHA256': '7fde04ce49a8695c50fc51e09a38577a6c00b8efb51830a3d8e2ffcba00f14f8', 'sourceTrace': 'edf4c3ea0ba1f657cc339a1244a045eb6d1e3f578a141f50ab7a2f623964f00c'}, {'case': 'typed-inspector-session-lease-en-wide', 'shard': 3, 'artifactId': 18228698086, 'rawSHA256': '19ebf2a7d6514b85b5b0f5ef5d649b068434da1d5e034d3b4c5cd0cbd7c1b307', 'sourceTrace': 'a0d318e65d75ffb3e1f6c9bd1beebd253be847096c2515377ffecd82d4a427f5'}, {'case': 'traffic-rate-freshness-en-compact', 'shard': 4, 'artifactId': 18228198312, 'rawSHA256': '498b14e46383d8d4bc54214c1cb857ce55e0899997e7ab8021a5ec4abfc67cb1', 'sourceTrace': 'b170425cecf1f7af1d49d7519fcefb230aba1be1642328fc24c325a476668da0'}, {'case': 'traffic-rate-freshness-en-wide', 'shard': 5, 'artifactId': 18230115302, 'rawSHA256': '87cc026d7190319cabad8dcfed7340729f3997027a4a4c83f116b608a0cfc6c3', 'sourceTrace': '6bffbaf7049a86c532df73df9febe61697ec24edb727c4a14a43d456b0786511'}, {'case': 'traffic-rate-freshness-zh-wide', 'shard': 6, 'artifactId': 18228907162, 'rawSHA256': 'fedbc0def223e30a5f0401af6a524c67125a5a51703aaacb4ed27c901e510399', 'sourceTrace': '69e3488725bef4324d913cf7a4d669bb774e08192fe05b61c6213e1137ce7360'}]
TARGET_GROUPS=[['typed-reviewed-direct-ingress-en-wide']]
SERVICE332={'18221368664': 'sha256:000f624dd5b001fbed761e62c07c13931b9040f539d3afd72ce95f8b1b826748', '18222591873': 'sha256:9fb47e3a861c532b1fad9956f8404a5313fb1293d50a517ae912ca6aa138d234', '18222926036': 'sha256:a93fd911f68cb381722c3843b29b897d371cadef0065dc08ecdb5f4154fc243d', '18223045571': 'sha256:a14180e2b5eb4cc9ff8fccafb4075720c1d228dd5d1903761028b04d8c5f4e0f'}
AFFECTED330={'run': 52700765503, 'head': 'e8e1094fd85d8e33ef629dcddbf1c8848e484c1f', 'rawSHA256': '5b170922814607f503ca5fc8b59932006e5f18ff5254b0282c80b96866de1d36'}
def strict_plan(p,plan,groups,canonical):
 need(p['schema']=='weave-native60-continuation-v59'and p['product']==PARENT and type(p['priorRun'])is int and p['priorRun']==PRIOR_RUN and p['priorHead']==PRIOR_HEAD and
      p['priorSourceManifestSHA256']=='bb52bbe9e013c3f33728125776d573c57e1252be7afb31f86fe04fcb33c8265b'and
      p['priorOriginalPlanSHA256']==SHA(safe(P,'native-shard-plan.json'))and type(p['priorOrdinaryArtifactID'])is int and p['priorOrdinaryArtifactID']==PRIOR_ORD and
      p['priorOrdinaryArtifactSHA256']==ORD_SHA and p['priorOrdinaryManifestSHA256']==ORD_MAN and p['priorRawFullSHA256']==PRIOR_RAW,'exact admitted original run and payload')
 need(p['reopenDependencies']==DEPENDENCIES and type(p['shards'])is list and len(p['shards'])==4,'exact original ten links')
 old=[];new=[];execution=[];elapsed=0
 for i,(row,g,count) in enumerate(zip(p['shards'],groups,(4,2,5,3)),1):
  oldpart=g[:-count];suffix=g[-count:];order=suffix[1:]+suffix[:1]
  need(type(row['shard'])is int and row['shard']==i and row['priorPassed']==oldpart and row['requiredSuffix']==suffix and row['execute']==order and row['originalTuples']==plan['shards'][i-1]['ordered'][-count:] and
       hexn(row['rawZipSHA256'])and hexn(row['priorBindingSHA256'])and row['ordinaryManifestSHA256']==ORD_MAN and type(row['actualRawArtifact'])is int and row['actualRawArtifact']>0 and
       type(row['originalElapsedMs'])is int and 0<row['originalElapsedMs']<=2400000,'exact original ordered and independently selected target suffix')
  old+=oldpart;new+=suffix;execution.append(order);elapsed+=row['originalElapsedMs']
 need(p['priorStrict46']==old and p['required14']==new and len(old)==46 and len(new)==14 and set(old+new)==set(canonical)and len(set(old+new))==60 and
      all(c in old and a in old for c,a in DEPENDENCIES.items())and all(c.startswith('typed-')for c in old),'exact 46 prior all-typed and 14 independent non-reopen cases')
 need(type(p['priorBuilderElapsedMs'])is int and p['priorBuilderElapsedMs']>0 and type(p['priorAllElapsedMs'])is int and p['priorAllElapsedMs']==elapsed+p['priorBuilderElapsedMs']==1143047,'exact old actual complete elapsed incl all four original failures')
 # Second run exact raw independently verified: six strict positives plus
 # one full historical domain replay with unchanged native original. No
 # old partial/unsafe/not-run, no stitched raw, no repeated service gate.
 other=PRIOR332_STRICT7
 need(p['prior332Run']==52706599662 and type(p['prior332Run'])is int and p['prior332Head']=='b9f8d590ab97b4b8d0fe8db464b6c67c9a9fed89' and
      p['prior332SourceManifestSHA256']=='fed07f41b41c587317f573a4e0400a28b4ab4176831f686072ea39f8c40ff637'and p['prior332RawFullSHA256']=='bdf155065505adbd9f536eda066bdafde4b550ee7dc9ef609cf13471cbf659a0'and p['prior332RawReplaySHA256']=='aa44d644a3e4efb519f1748843ad451bfecde26e29e5139bfc6487e1db1b6b1e'and
      p['prior332Strict6']==other[:6] and p['prior332DomainReplayed']==other[6] and p['prior332DomainReplaySHA256']=='ca8a2ee414ae66c2483c3a71812cbe9da136aad08a49f7c1dc25f42ade7c18d6' and p['prior332Strict7']==other and
      p['prior332ActualElapsedMs']==490270 and type(p['prior332ActualElapsedMs'])is int and p['combinedPriorElapsedMs']==2551551 and type(p['combinedPriorElapsedMs'])is int and
      p['combinedPriorElapsedMs']==p['priorAllElapsedMs']+p['prior332ActualElapsedMs']+p['prior333ActualElapsedMs']+p['prior334ActualElapsedMs']+p['prior335ActualElapsedMs'] and p['prior332ServiceJob']==163118426237 and type(p['prior332ServiceJob'])is int and
      p['prior332ServiceArtifacts']==SERVICE332 and p['prior332AffectedSeparate']==AFFECTED330,'exact immutable prior #332 raw, service/affected provenance and aggregate consumed clock')
 need(type(p['prior333Run'])is int and p['prior333Run']==52711862118 and type(p['prior333Head'])is str and p['prior333Head']=='bcccfd8c072a4f3e64cc0bf207a99a9b468a1062' and type(p['prior333SourceManifestSHA256'])is str and p['prior333SourceManifestSHA256']=='144342c50046c7ed293d2c613b0d60243ce1d5b3cc0bd0120b14932a9afa80e7' and type(p['prior333RawFullSHA256'])is str and p['prior333RawFullSHA256']=='9bc0eef213891462939a68f62d540a4aca2e919e030a435ee3936997ee9edb19' and type(p['prior333RawReplaySHA256'])is str and p['prior333RawReplaySHA256']=='96d49f510333e62c479bc9bc16d9637c239e5fa6aca096067011ca4de073a62b' and type(p['prior333ActualElapsedMs'])is int and p['prior333ActualElapsedMs']==240474 and type(p['prior333ActualStrictCount'])is int and p['prior333ActualStrictCount']==0 and type(p['prior333UnsafeCount'])is int and p['prior333UnsafeCount']==4 and type(p['prior333NotRunCount'])is int and p['prior333NotRunCount']==3,'actual prior #333 immutable RED/elapsed and no acceptance credit')
 need(type(p['prior334Run'])is int and p['prior334Run']==52716879965 and type(p['prior334Head'])is str and p['prior334Head']=='0beaa3cc0af7551a4319abe7d8a7912238a4f074' and type(p['prior334SourceManifestSHA256'])is str and p['prior334SourceManifestSHA256']=='d94ae96a010e8c156fed5d6ef562431e818a73b887bc3c4c9fbf38252e5e8f9d' and type(p['prior334RawFullSHA256'])is str and p['prior334RawFullSHA256']=='5b4004f195102fbf3c1731661445ce0a8d3325ae10b47f12444b67ef6e0a042a' and type(p['prior334RawReplaySHA256'])is str and p['prior334RawReplaySHA256']=='17b9f20d4f75c37d17b7178586bda8b8650e0f6cc161f53c9a684579ea3ad9f9' and type(p['prior334ActualElapsedMs'])is int and p['prior334ActualElapsedMs']==287241 and type(p['prior334ActualStrictCount'])is int and p['prior334ActualStrictCount']==0 and type(p['prior334UnsafeCount'])is int and p['prior334UnsafeCount']==7 and type(p['prior334NotRunCount'])is int and p['prior334NotRunCount']==0 and type(p['currentRunBudgetMs'])is int and p['currentRunBudgetMs']==2400000 and type(p['currentRunClockCount'])is int and p['currentRunClockCount']==2 and type(p['historicalTimeIsEfficiencyOnly'])is bool and p['historicalTimeIsEfficiencyOnly']==True,'immutable #334 seven RED zero credit and exact current single-run eight-clock budget')
 need(type(p['prior335Run'])is int and p['prior335Run']==52722520585 and type(p['prior335Head'])is str and p['prior335Head']=='bd3a906708a79df0a7590bc1b991108eff84152a' and type(p['prior335SourceManifestSHA256'])is str and p['prior335SourceManifestSHA256']=='4695b928415024297adf041e1cb712d6ae9024a54c7bc5c57d70508446c27d22' and type(p['prior335RawFullSHA256'])is str and p['prior335RawFullSHA256']=='a25e801399621e2b926f95f4d33a1f295db561765a89c6324a77585febbcaf39' and type(p['prior335RawReplaySHA256'])is str and p['prior335RawReplaySHA256']=='4b4dae04656dce4d8b192e178ad5da6010ca3f13f215951001a1ce1be5d66c0f' and type(p['prior335ActualElapsedMs'])is int and p['prior335ActualElapsedMs']==390519 and type(p['prior335ActualStrictCount'])is int and p['prior335ActualStrictCount']==6 and type(p['prior335UnsafeCount'])is int and p['prior335UnsafeCount']==1 and type(p['prior335NotRunCount'])is int and p['prior335NotRunCount']==0,'exact immutable #335 six strict and one genuine unsafe RED')
 remaining7=[x for x in new if x not in other];prior53=old+other
 need(len(other)==7 and len(prior53)==53 and len(set(prior53))==53 and set(other)<=set(new)and p['requiredRemaining7']==remaining7 and len(remaining7)==7 and set(prior53+remaining7)==set(canonical),'exact prior53 plus previous remaining7 partition')
 need(p['prior335Strict6']==PRIOR335_STRICT6 and p['prior335StrictPins']==PRIOR335_STRICT_PINS and all(type(x['shard'])is int and type(x['artifactId'])is int for x in p['prior335StrictPins'])and set(PRIOR335_STRICT6)<=set(remaining7),'exact independently accepted six actual #335 case artifacts and trace pins')
 all_old=prior53+PRIOR335_STRICT6;remaining=[x for x in remaining7 if x not in PRIOR335_STRICT6]
 need(len(all_old)==len(set(all_old))==59 and len(remaining)==1 and p['requiredRemaining1']==remaining and set(all_old+remaining)==set(canonical),'exact prior59 and sole final original target')
 tuples={r['name']:r for r in plan['originalActualSchedule']}
 need(type(p['nextShards'])is list and len(p['nextShards'])==1,'one exact independent remaining original group')
 for i,(x,g) in enumerate(zip(p['nextShards'],TARGET_GROUPS),1):
  need(type(x['shard'])is int and x['shard']==i and x['execute']==g and x['originalTuples']==[tuples[n]for n in g],'exact independent target and unchanged original tuple/cap')
 flat=[n for g in TARGET_GROUPS for n in g]
 need(len(flat)==1 and len(set(flat))==1 and set(flat)==set(remaining)and all(c in all_old and a in all_old for c,a in DEPENDENCIES.items()),'exact disjoint remaining groups, original linked ten carried')
 return all_old,remaining,TARGET_GROUPS
def continuation_current_budget(before,final):
 # Original aggregate bound on CURRENT run only (original full four-shard
 # J.aggregate_budget still requires five clocks). Target job has exactly
 # one builder and one remaining original shard, hence two clocks.
 need(type(before)is list and type(final)is list and len(before)==len(final)==2 and
      all(type(x)is int and 0<x<=2400000 for x in before+final)and all(a<=b for a,b in zip(before,final))and
      sum(before)<=sum(final)<=2400000,'original same-run actual 2400s elapsed bound, exact one builder plus one current shard clock')
 return sum(before)
def ordinary_rows(b):
 rows=decode(b);need(type(rows)is list and len(rows)==737,'exact 737 actual original ordinary rows')
 m={}
 for r in rows:
  keys(r,('path','bytes','sha256'),'exact ordinary manifest row')
  need(type(r['path'])is str and r['path'] not in m and type(r['bytes'])is int and r['bytes']>=0 and hexn(r['sha256']),'typed unique original ordinary path')
  m[r['path']]=r
 return m
def check_prior_ordinary(b):
 prior=safe(P,'prior-329-ordinary-before.json')
 need(SHA(prior)==ORD_MAN and ordinary_rows(prior)==ordinary_rows(b),'actual original identical 737 publication member bytes')
def reuse_path(root,role,head,run):
 d=read(root,'reuse-receipt.json')
 want=dict(schema='weave-native60-continuation-reuse-v55',head=head,parent=PARENT,run=run,role=role,priorRun=PRIOR_RUN,priorHead=PRIOR_HEAD,priorArtifactId=PRIOR_ORD,priorArtifactBytes=154822648,priorArtifactSHA256=ORD_SHA,priorManifestSHA256=ORD_MAN,ordinaryFiles=737,ordinaryTotalBytes=379724197,everyFileMatched=True,coreSHA256='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6',priorCoreTRX=CORE_TRX if role=='Build'else None,actualSDK=None if role=='Shard'else '11.0.101',trackedSourceUnchanged=True,noOrdinaryBuild=True)
 need(set(d)==set(want)and all(type(d[k])is type(v) and d[k]==v for k,v in want.items()),'actual exact immutable ordinary import, role, run and no duplicate build')
 return pin(safe(root,'reuse-receipt.json'))
def verify_resume_shard(root,i,g,pins,manifest_bytes,s,h,run,trans,builder):
 need(root.is_dir()and not root.is_symlink(),'actual shard root absent')
 binding=read(root,'shard-binding.json')
 want={'schema':'weave-native60-shard-binding-v1','head':h,'parent':PARENT,'repository':REPO,'ref':REF,'runId':run,'runAttempt':1,'shard':i,'planSHA256':s['planSHA256'],'sourceManifestSHA256':SHA(manifest_bytes),**trans,'coreTrxSHA256':s['coreTrxSHA256'],'expected':g}
 need(binding==want and type(binding['shard'])is int and type(binding['runAttempt'])is int,'exact same-run shard identity/transport/plan')
 final=read(root,'shard-final.json')
 keys(final,('schema','shard','head','runId','runAttempt','sharedManifestSHA256','expected','passed','files','complete'),'exact shard final shape')
 need(final['schema']=='weave-native60-shard-final-v1'and type(final['shard'])is int and final['shard']==i and final['head']==h and final['runId']==run and type(final['runAttempt'])is int and final['runAttempt']==1 and final['sharedManifestSHA256']==trans['sharedManifestSHA256']and final['expected']==g and type(final['passed'])is int and final['passed']==len(g) and final['complete']is True,'actual strict shard complete')
 keys(final['files'],LOCAL_FILES,'exact shard pinned final evidence roster')
 for n in LOCAL_FILES:need(same_pin(safe(root,n),final['files'][n]),'actual unchanged shard pinned proof')
 matrix(read(root,'case-matrix.json'),g)
 for n in PROOFS:need(safe(root,n)==safe(builder,n),'exact local and builder proof bytes')
 for n in ('ordinary-after.json','ordinary-final.json','typed-publish-after.json','traffic-publish-after.json'):need(safe(root,n)==safe(builder,n),'actual unchanged shared publication')
 need(read(root,'qa-build-pins.json')==read(root,'qa-build-pins-final.json')==s['buildPins'],'actual exact shared QA binary identity')
 check_local_source(root,pins,manifest_bytes)
 want_names=set(LOCAL_FILES)|{'shard-final.json','git-stage-policy.json'}|set(g)|{n+'-driver.'+ext for n in g for ext in ('owned-process.json','stdout.txt','stderr.txt')}
 need({x.name for x in root.iterdir()}==want_names,'no foreign/missing/extra shard raw member')
 for name in g:
  c=root/name;need(c.is_dir()and not c.is_symlink(),'owned actual case root')
  for f in c.iterdir():
   need(f.is_file()and not f.is_symlink()and f.name not in ('app-routes.bin','preferences.bin','subscriptions.bin')and not f.name.startswith('red-'),'actual authorized nonsensitive case evidence only')
 return final
def check_case(a,root,case,roster):
 c=root/case;driver=a.read(root,case+'-driver.owned-process.json');app=a.read(c,'app-process-final.json');pid=a.jobproof(app,driver)
 a.must(not list(c.glob('red-*'))and not(c/'typed-viewport-diagnostic.json').exists(),'no red raw accepted as passed')
 a.must(a.safe_file(c,'case-exit.txt',65536).decode('utf-8').startswith('PASS:'),'actual driver body and exit evidence')
 name='traffic-native-trace.jsonl'if case in a.TRAFFIC else'typed-refresh-native-trace.jsonl';b=a.safe_file(c,name);proof=a.read(c,'parent-case-proof.json')
 a.must(proof['case']==case and a.yes(proof['normalDrainVerified'])and a.yes(proof['canonicalTraceMatched'])and proof['canonicalTraceSHA256']==proof['sourceTraceSHA256']==SHA(b)and proof['traceBytes']==len(b),'actual parent independently verified trace')
 if case in a.TRAFFIC:
  loc,layout,mode,theme=a.TRAFFIC[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale')
  checked=a.check_traffic(c,case,pid,loc,layout,mode,theme);a.check_ipc_signals(c,a.traffic_ipc_expected(c,mode))
 elif case in roster:
  mode,loc,layout,theme=a.EXACT_SPECS[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale')
  checked=a.check_extended(c,case,pid,a,roster)
 else:
  mode,loc,n=a.TYPED[case];a.eq(app['mode'],mode,'driver mode');a.eq(app['locale'],loc,'driver locale')
  checked=a.check_share(c,case,pid,loc)if mode=='share-lifecycle'else a.check_typed(c,case,pid,mode,loc,n)[3]
  a.check_ipc_signals(c,{'viewport-ready.ack':b'viewport-ready'})
 # Pin the exact actual raw case and driver bytes, not reconstructed inputs.
 result={}
 for f in sorted(c.iterdir()):
  a.must(f.is_file()and not f.is_symlink()and f.name not in a.FILES,'no private/ciphertext/foreign raw evidence')
  data=a.safe_file(c,f.name,a.MAX_PNG);result[f.name]=pin(data)
 for kind in ('stdout.txt','stderr.txt','owned-process.json'):
  n=case+'-driver.'+kind;result[n]=pin(safe(root,n,2*1024*1024,empty=True))
 return dict(semantic=checked,sourceTrace=SHA(b),artifactPins=result)
def verify_core(a,builder,pins):
 core=safe(builder,'ordinary-core-tests.trx');need(SHA(core)==CORE_TRX,'actual original Core TRX exact prior builder bytes')
 t=ET.fromstring(core);results=t.findall('.//{*}UnitTestResult');expect=read(P,'expected-core-1614.json')
 need(same_pin(safe(P,'expected-core-1614.json'),pins['files']['expected-core-1614.json']),'actual exact current Core roster')
 official=pins['actualCurrentOrdinaryCore1614'];need(type(official)is dict and official['head']==PARENT and official['actual1614UniqueAllPassed']is True and official['strictResultDefinitionEntryJoin']is True and type(official['executionCount'])is int and official['executionCount']==1614 and official['expectedRosterSHA256']==pins['files']['expected-core-1614.json']['sha256']and pins['conditional1614Only']is False,'actual official ordinary exact ledger')
 p1596=read(P,'expected-core-1596.json');p1594=read(P,'expected-core-1594.json');p1144=read(P,'expected-core-1144.json');p919=read(P,'expected-core-919.json')
 a.must(len(p1144)==1144 and all(p1594[k]==v for k,v in p1144.items())and len(set(p1594)-set(p1144))==450,'actual old 1144 plus450')
 a.must(len(p919)==919 and set(p919)<=set(p1594) and all(p1594[k]==v for k,v in p919.items()) and set(p1594)-set(p919)==set(pins['integratedCoreFacts']) and len(pins['integratedCoreFacts'])==675,'actual old 919 plus675')
 a.core_identity_279_navigation(a.strict_current_core_trx(t,1614),expect,p1596,pins['navigationRestoreCoreFacts'],p1594,pins['diagnosticAdmissionCorrectionCoreFacts'],len(results))
 return dict(trxSHA256=SHA(core),count=len(results))
def collect(builder,shards,reuse,head,run,trans,build_result,shards_result):
 a=J.load_aggregate();roster=a.load_roster(a);canonical=list(a.TRAFFIC)+list(a.TYPED)+list(roster);m=safe(P,'source-pins.json');pins=decode(m)
 groups=J.current_plan(pins,canonical,a.TRAFFIC,roster);p=read(P,'native-continuation-plan.json');need(same_pin(safe(P,'native-continuation-plan.json'),pins['files']['native-continuation-plan.json']),'exact continuation plan pin')
 old,new,orders=strict_plan(p,read(P,'native-shard-plan.json'),groups,canonical)
 need(build_result=='success'and shards_result=='success','final remaining1 actual builder and exact original segment mandatory')
 need(trans['ordinaryArtifactId']==str(PRIOR_ORD)and trans['ordinaryArtifactDigest']==ORD_SHA,'same exact V53 artifact, not a rebuilt ordinary payload')
 need(safe(builder,'source-input-pins.json')==m,'actual target builder exact source manifest')
 s=J.verify_shared(builder,pins,m,head,run,trans);check_prior_ordinary(safe(builder,'ordinary-before.json'))
 a.source_proof(builder,SHA(m));parser=a.parser_proof(builder,pins);early=a.early_preflight(builder,parser)
 core=verify_core(a,builder,pins)
 reuse_pins={}
 for role,leaf in [('Build','Weave-Windows-resume-reuse-build')]+[('Shard',f'Weave-Windows-resume-reuse-shard-{i}')for i in range(1,2)]:
  reuse_pins[leaf]=reuse_path(reuse/leaf,role,head,run)
 need({x.name for x in reuse.iterdir()}==set(reuse_pins),'only exact current builder/one shard reuse; earlier actual service independently retained, not fabricated')
 need(shards.is_dir()and not shards.is_symlink()and {x.name for x in shards.iterdir()}=={f'Weave-Windows-native60-shard-{i}'for i in range(1,2)},'one exact target artifact root')
 new_before=[];new_final=[];checks={};build_t=read(builder,'qa-timing-before-aggregate.json')
 J.timing_segment(build_t,J.caps_builder(),lambda n:read(builder,n+'.owned-process.json'));btf=read(builder,'qa-timing-final.json');J.final_clock(build_t,btf)
 new_before.append(build_t['elapsedMs']);new_final.append(btf['elapsedMs'])
 for i,g in enumerate(orders,1):
  root=shards/f'Weave-Windows-native60-shard-{i}';verify_resume_shard(root,i,g,pins,m,s,head,run,trans,builder)
  t=read(root,'qa-timing-before-aggregate.json');tf=read(root,'qa-timing-final.json')
  J.timing_segment(t,{n+'-driver':J.cap_case(n,a.TRAFFIC,roster)for n in g},lambda n:read(root,n+'.owned-process.json'));J.final_clock(t,tf)
  new_before.append(t['elapsedMs']);new_final.append(tf['elapsedMs'])
  for name in g:
   need(name not in checks and name in new,'strict exact disjoint target')
   checks[name]=dict(shard=i,**check_case(a,root,name,roster))
 need(set(checks)==set(new)and len(checks)==1 and not set(checks)&set(old),'only one genuine remaining target case')
 current_elapsed=continuation_current_budget(new_before,new_final)
 total=p['combinedPriorElapsedMs']+sum(new_final)
 # Historical failed attempt elapsed is preserved as efficiency information.
 # The original gate is the current-run clock above, never cumulative failed attempts.
 return dict(schema='weave-native60-continuation-actual-target1-v59',scope='1 current actual strict case only; exact prior59 distinct immutable evidence required independently; no single-run60 or release credit',head=head,run=run,shipping=PARENT,priorRun=PRIOR_RUN,priorRawSHA256=PRIOR_RAW,priorStrict46=p['priorStrict46'],prior332Run=p['prior332Run'],prior332Head=p['prior332Head'],prior332RawSHA256=p['prior332RawFullSHA256'],prior332Strict6=p['prior332Strict6'],prior332DomainReplayed=p['prior332DomainReplayed'],prior332DomainReplaySHA256=p['prior332DomainReplaySHA256'],priorStrict59=old,prior335Strict6=p['prior335Strict6'],prior335StrictPins=p['prior335StrictPins'],currentRequired1=new,currentExecutionOrders=orders,currentActualCases=checks,priorOrdinaryArtifactID=PRIOR_ORD,priorOrdinaryArtifactSHA256=ORD_SHA,priorOrdinaryManifestSHA256=ORD_MAN,actualOrdinaryRows=737,core=core,parserPreflight=parser,earlyPreflight=early,actualQA=s['buildPins'],reusePins=reuse_pins,prior333Run=p['prior333Run'],prior333Head=p['prior333Head'],prior333RawSHA256=p['prior333RawFullSHA256'],prior333RawReplaySHA256=p['prior333RawReplaySHA256'],prior333ActualElapsedMs=p['prior333ActualElapsedMs'],prior333StrictCount=0,prior334Run=p['prior334Run'],prior334Head=p['prior334Head'],prior334RawSHA256=p['prior334RawFullSHA256'],prior334RawReplaySHA256=p['prior334RawReplaySHA256'],prior334ActualElapsedMs=p['prior334ActualElapsedMs'],prior334StrictCount=0,prior335Run=p['prior335Run'],prior335Head=p['prior335Head'],prior335RawSHA256=p['prior335RawFullSHA256'],prior335RawReplaySHA256=p['prior335RawReplaySHA256'],prior335ActualElapsedMs=p['prior335ActualElapsedMs'],historicalAttemptElapsedMs=p['combinedPriorElapsedMs'],historicalTimeIsEfficiencyOnly=True,currentActualBeforeAggregateMs=current_elapsed,currentActualFinalElapsedMs=sum(new_final),historicalPlusCurrentElapsedMs=total,currentOriginalBudgetMs=2400000,currentClockCount=2,priorServiceInstaller=dict(run=p['prior332Run'],job=p['prior332ServiceJob'],artifacts=p['prior332ServiceArtifacts'],scope='separate historical actual machine acceptance; not signed production upgrade'),priorAffectedSeparate=p['prior332AffectedSeparate'],actualCurrentTargetCount=1,fullNative60Credit=0)
def main():
 ap=argparse.ArgumentParser();ap.add_argument('--builder',type=pathlib.Path,required=True);ap.add_argument('--shards',type=pathlib.Path,required=True);ap.add_argument('--reuse',type=pathlib.Path,required=True);ap.add_argument('--joined',type=pathlib.Path,required=True);ap.add_argument('--receipt-dir',type=pathlib.Path,required=True);args=ap.parse_args()
 args.receipt_dir.mkdir();result=dict(schema='weave-native60-continuation-disposition-v59',result='RED',fullNative60Credit=0)
 try:
  head,run=J.validate_push();trans=J.transport(os.environ)
  receipt=collect(args.builder,args.shards,args.reuse,head,run,trans,os.environ.get('WEAVE_NATIVE_BUILD_RESULT'),os.environ.get('WEAVE_NATIVE_SHARDS_RESULT'))
  # A second exact replay must give the same receipt. No synthetic merged raw.
  again=collect(args.builder,args.shards,args.reuse,head,run,trans,os.environ.get('WEAVE_NATIVE_BUILD_RESULT'),os.environ.get('WEAVE_NATIVE_SHARDS_RESULT'))
  need(receipt==again,'exact independent repeated strict target1')
  J.write(args.receipt_dir,'target1-receipt.json',receipt);result.update(result='TARGET1_STRUCTURAL_PASS_PENDING_INDEPENDENT_OPTICAL',head=head,run=run,actualCurrentTargetCount=1)
 finally:J.write(args.receipt_dir,'join-disposition.json',result)
if __name__=='__main__':main()
