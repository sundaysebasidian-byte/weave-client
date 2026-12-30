"""Strict same-run disjoint shard composition. No simulated clock or credit.
Four actual Windows hosts share one verified publication. Original aggregate
per-case semantic checks are reused unchanged; only timing composition differs.
"""
from __future__ import annotations
import argparse,hashlib,json,os,pathlib,re,shutil,subprocess,sys,importlib.util
P=pathlib.Path(__file__).resolve().parent
SHA=lambda b:hashlib.sha256(b).hexdigest()
REF='refs/heads/windows/qa-055-native1-1230-c661196-closed-tooltip-retire'
PARENT='c66119674a05027ca93d8a3aaf1a6ad178fb78d3'
TREE='45732bd998a8a268123e9420f65116e9046c5569'
REPO='sundaysebasidian-byte/weave-client'
LIMIT=16*1024*1024
PROOFS=('ordinary-before.json','typed-publish-before.json','traffic-publish-before.json',
 'powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt','early-preflight.json','source-input-pins.json')
LOCAL_FILES=('shard-binding.json','case-matrix.json','ordinary-before.json','ordinary-after.json','ordinary-final.json','qa-build-pins.json','qa-build-pins-final.json',
 'typed-publish-before.json','typed-publish-after.json','traffic-publish-before.json','traffic-publish-after.json','qa-timing-before-aggregate.json','qa-timing-final.json',
 'source-input-pins.json','source-pins.jsonl','early-preflight.json','powershell-parse-proof.json','managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt')
BUILD_FILES=('ordinary-before.json','ordinary-after.json','ordinary-final.json','source-input-pins.json','source-pins.jsonl','powershell-parse-proof.json',
 'managed-void-cleanup-control.json','license-preflight.json','LICENSE-Mihomo.txt','early-preflight.json','qa-build-pins.json','qa-build-pins-final.json',
 'traffic-publish-before.json','traffic-publish-after.json','typed-publish-before.json','typed-publish-after.json','ordinary-core-tests.trx',
 'qa-timing-before-aggregate.json','qa-timing-final.json','shared-build.json','git-stage-policy.json','current-ordinary-reuse.json')
DEPENDENCIES={
 'typed-reopen-selected-all':'typed-selected-all','typed-reopen-cancel':'typed-cancel','typed-reopen-observer':'typed-observer',
 'typed-network-reopen-en-wide':'typed-network-settings-en-wide','typed-network-reopen-zh-compact':'typed-network-settings-zh-compact',
 'typed-route-editor-reopen-zh-compact':'typed-route-editor-en-wide','typed-batch-delete-reopen-zh-compact':'typed-batch-delete-en-wide',
 'typed-receive-owner-reopen-zh-compact':'typed-receive-owner-en-wide','typed-import-ingress-reopen-zh-compact':'typed-import-ingress-en-wide',
 'typed-reviewed-profile-reopen-zh-compact':'typed-reviewed-profile-import-undo-en-wide'}
def need(x,msg):
 if not x:raise ValueError(msg)
def hexn(x,n=64):return type(x)is str and re.fullmatch(r'[0-9a-f]{'+str(n)+'}',x) is not None
def decimal(x):return type(x)is str and re.fullmatch(r'[1-9][0-9]{0,19}',x)is not None
def keys(x,expected,msg):need(type(x)is dict and set(x)==set(expected),msg)
def dupes(items):
 d={}
 for k,v in items:need(k not in d,'duplicate JSON key');d[k]=v
 return d
def decode(b):return json.loads(b.decode('utf-8-sig'),object_pairs_hook=dupes,parse_constant=lambda x:(_ for _ in ()).throw(ValueError('nonfinite JSON')))
def safe(root,name,max_size=LIMIT,empty=False):
 need(type(name)is str and name and '/' not in name and '\\' not in name and ':' not in name and name not in ('.','..'),'unsafe evidence leaf')
 root=pathlib.Path(root);f=root/name
 need(root.is_dir()and not root.is_symlink()and f.is_file()and not f.is_symlink(),'required owned evidence missing')
 n=f.stat().st_size;need((0 if empty else 1)<=n<=max_size,'bounded raw evidence bytes')
 b=f.read_bytes();need(len(b)==n,'raw evidence changed during read');return b
def read(root,name):return decode(safe(root,name))
def pin(b):return {'sha256':SHA(b),'bytes':len(b)}
def same_pin(actual,expected):
 return type(expected)is dict and set(expected)=={'sha256','bytes'} and type(expected['bytes'])is int and hexn(expected['sha256'])and pin(actual)==expected
def write(root,name,data):
 with (root/name).open('x',encoding='utf8',newline='\n')as f:json.dump(data,f,ensure_ascii=False,indent=2);f.write('\n')
def copy(root,name,dest,as_name=None,max_size=LIMIT,empty=False):
 b=safe(root,name,max_size,empty)
 with (dest/(as_name or name)).open('xb')as f:f.write(b)
def caps_builder():
 caps={'aggregate-pure-preflight':20,'archive':45}
 for kind in ('typed','traffic'):
  for suffix in ('overlay-check','overlay-apply','overlay-reverse-check','overlay-reverse','overlay-reapply-check','overlay-reapply'):caps[kind+'-'+suffix]=30
  caps[kind+'-build']=235
  for suffix in ('post-build-reverse-check','post-build-reverse'):caps[kind+'-'+suffix]=30
 return caps
def cap_case(case,traffic,roster):
 import verify_extended_native as ext
 if case in traffic:return 185 if traffic[case][2]in ('full','rate-freshness')else 65
 if case.startswith('typed-reopen-')or case in roster and (roster[case]['mode']in ('network-reopen','route-editor-reopen','reviewed-profile-reopen')or roster[case]['mode']in ext.features.REOPEN):return 50
 if case in roster and (roster[case]['mode']in ext.features.SPECS or roster[case]['mode']in ('camera-clipboard-privacy','home-applied-exit-member','update-installer-lease','reviewed-profile-import-undo','reviewed-direct-ingress','node-quality-selection','node-selection-intent','proxy-snapshot','proxy-recovery','domain-rule-recovery','reconnect-stop-lease','startup-health-lease','network-event-lease')):return 155
 return 105
def exact_plan(p,canonical,traffic,roster):
 need(p['schema']=='weave-native60-shards-plan-v1'and p['product']==PARENT and p['canonicalRoster']==canonical and len(canonical)==len(set(canonical))==60 and p['oldCaseBudgetSeconds']==2400 and p['oldIndividualCapsUnchanged']is True and p['reopenDependencies']==DEPENDENCIES,'exact original 60/10 plan')
 old=p['originalActualSchedule'];need(type(old)is list and len(old)==60,'exact historical argument schedule')
 by={}
 for i,r in enumerate(old):
  keys(r,('name','kind','mode','locale','layout','theme','tuple','maxSeconds','index'),'exact original case row')
  n=r['name'];need(n in canonical and n not in by and type(r['index'])is int and r['index']==i and type(r['maxSeconds'])is int and r['maxSeconds']==cap_case(n,traffic,roster),'exact original case and cap')
  parts=r['tuple'].split('|') if type(r['tuple'])is str else []
  need(r['kind']in ('typed','traffic') and n.startswith(r['kind']+'-')and parts==[r['mode'],r['locale'],r['layout']]+([r['theme']]if r['theme']is not None else []),'exact original case arguments')
  by[n]=r
 seen={};ordered=[]
 need(type(p['shards'])is list and len(p['shards'])==4,'exact four shards')
 for i,s in enumerate(p['shards'],1):
  need(type(s['shard'])is int and s['shard']==i and s['caseCount']==15 and type(s['ordered'])is list and len(s['ordered'])==15,'exact shard id/count')
  names=[]
  for j,r in enumerate(s['ordered']):
   n=r['name'];need(n in by and n not in seen and r==by[n],'no duplicate/foreign/modified case')
   seen[n]=(i,j);names.append(n)
  need(s['maximumCaseSeconds']==sum(by[n]['maxSeconds']for n in names) and s['dependencies']=={c:a for c,a in DEPENDENCIES.items()if c in names},'exact shard own dependencies and caps')
  ordered.append(names)
 need(set(seen)==set(canonical)and all(seen[c][0]==seen[a][0]and seen[a][1]<seen[c][1]for c,a in DEPENDENCIES.items()),'exact union and same-host predecessors')
 return ordered
def timing_segment(p,caps,driver):
 # Same strict local monotonic predicates as original check_actual_timing,
 # with original cap and exact local driver identity; no cross-host clock merge.
 keys(p,('schema','budgetSeconds','elapsedMs','rows'),'actual local timing shape')
 need(p['schema']=='actual-native-qa-mono-timing-v1'and type(p['budgetSeconds'])is int and p['budgetSeconds']==2400 and type(p['elapsedMs'])is int and 0<p['elapsedMs']<=2400000 and type(p['rows'])is list and len(p['rows'])==len(caps),'actual local bounded timing')
 last=0;seen={}
 for r in p['rows']:
  keys(r,('name','startMs','endMs','elapsedMs','requestedMaxSeconds','remainingAtStartSeconds','effectiveBudgetMs','exit','started','timedOut','drained'),'actual local stage timing fields')
  n=r['name'];need(type(n)is str and n in caps and n not in seen and all(type(r[k])is int for k in ('startMs','endMs','elapsedMs','requestedMaxSeconds','remainingAtStartSeconds','effectiveBudgetMs','exit'))and
   last<=r['startMs']<=r['endMs']<=p['elapsedMs']and r['elapsedMs']==r['endMs']-r['startMs']and 0<r['requestedMaxSeconds']==caps[n]<=235 and
   5<=r['remainingAtStartSeconds']<=2400 and 0<=(2400000-r['startMs'])//1000-r['remainingAtStartSeconds']<=1 and
   r['effectiveBudgetMs']==1000*min(r['requestedMaxSeconds'],r['remainingAtStartSeconds'])and r['elapsedMs']<=r['effectiveBudgetMs']+6000 and
   r['exit']==0 and r['started']is True and r['timedOut']is False and r['drained']is True,'exact bounded local stage and normal drain')
  d=driver(n)
  need(d['started']is True and d['timedOut']is False and d['driverDrained']is True and d['treeKillRequested']is False and d['stdoutComplete']is True and d['stderrComplete']is True and type(d['actualExitCode'])is int and d['actualExitCode']==0 and type(d['ownedProcessId'])is int and d['ownedProcessId']>0,'exact actual owned process normal drain')
  for k,v in {'timingStartMs':'startMs','timingEndMs':'endMs','elapsedMs':'elapsedMs','requestedMaxSeconds':'requestedMaxSeconds','remainingAtStartSeconds':'remainingAtStartSeconds','effectiveBudgetMs':'effectiveBudgetMs'}.items():
   need(type(d[k])is int and d[k]==r[v],'actual local per-process timing bound')
  last=r['endMs'];seen[n]=r
 need(list(seen)==list(caps),'exact actual source/case execution order')
 return seen
def final_clock(before,after):
 keys(after,('schema','budgetSeconds','elapsedMs','rows'),'actual final clock shape')
 need(after['schema']==before['schema']and type(after['budgetSeconds'])is int and after['budgetSeconds']==2400 and type(after['elapsedMs'])is int and before['elapsedMs']<=after['elapsedMs']<=2400000 and after['rows']==before['rows'],'original final timing unchanged and bounded')
def aggregate_budget(before,final):
 need(type(before)is list and type(final)is list and len(before)==len(final)==5 and all(type(x)is int and 0<x<=2400000 for x in before+final)and all(a<=b for a,b in zip(before,final))and sum(before)<=sum(final)<=2400000,'original aggregate actual elapsed budget not extended')
 return sum(before)
def joined_pin_names():
 names=['shared-build.json','native-shard-join.json','builder-qa-timing-final.json']
 names += [n+'.owned-process.json'for n in caps_builder()]
 for i in range(1,5):
  names += [f'shard-{i}-'+f for f in ('binding.json','final.json','timing.json','timing-final.json','source-pins.jsonl')]
 return names
def current_plan(inputPins,canonical,traffic,roster):
 b=safe(P,'native-shard-plan.json')
 need(inputPins['nativeShardCount']==4 and SHA(b)==inputPins['nativeShardPlanSHA256']and same_pin(b,inputPins['files']['native-shard-plan.json'])and same_pin(safe(P,'native_shard_join.py'),inputPins['files']['native_shard_join.py']),'exact pinned sharded gate source')
 return exact_plan(decode(b),canonical,traffic,roster)
def check_joined_timing(raw,canonical,traffic,roster,agg,inputPins):
 groups=current_plan(inputPins,canonical,traffic,roster)
 proof=read(raw,'native-shard-join.json');need(SHA(safe(raw,'shared-build.json'))==proof['sharedManifestSHA256']and proof['schema']=='weave-native60-shard-join-v1'and proof['status']=='STRUCTURAL_INPUTS_COMPLETE'and proof['head']==agg.early_preflight(raw,agg.parser_proof(raw,inputPins))['head']and proof['canonical']==canonical and proof['ordered']==groups and proof['buildResult']=='success'and proof['shardsResult']=='success'and proof['recordedStrictMatrixCases']==60,'exact complete join provenance')
 builder=read(raw,'qa-timing-before-aggregate.json');b=timing_segment(builder,caps_builder(),lambda n:read(raw,n+'.owned-process.json'))
 final_clock(builder,read(raw,'builder-qa-timing-final.json'))
 clocks=[builder['elapsedMs']];final_clocks=[read(raw,'builder-qa-timing-final.json')['elapsedMs']];case_ms={}
 for i,g in enumerate(groups,1):
  t=read(raw,f'shard-{i}-timing.json');binding=read(raw,f'shard-{i}-binding.json');final=read(raw,f'shard-{i}-final.json')
  need(binding['shard']==final['shard']==i and binding['head']==final['head']==proof['head']and binding['runId']==final['runId']==proof['runId']and binding['expected']==final['expected']==g and final['complete']is True and final['passed']==15 and binding['sharedManifestSHA256']==final['sharedManifestSHA256']==proof['sharedManifestSHA256'],'exact shard provenance after join')
  need(same_pin(safe(raw,f'shard-{i}-timing.json'),final['files']['qa-timing-before-aggregate.json'])and same_pin(safe(raw,f'shard-{i}-timing-final.json'),final['files']['qa-timing-final.json'])and same_pin(safe(raw,f'shard-{i}-binding.json'),final['files']['shard-binding.json']),'exact original shard raw timing/binding bytes')
  rows=timing_segment(t,{n+'-driver':cap_case(n,traffic,roster)for n in g},lambda n:read(raw,n+'.owned-process.json'));final_clock(t,read(raw,f'shard-{i}-timing-final.json'))
  clocks.append(t['elapsedMs']);final_clocks.append(read(raw,f'shard-{i}-timing-final.json')['elapsedMs'])
  case_ms.update({n:rows[n+'-driver']['elapsedMs']for n in g})
 need(proof['sumActualBeforeAggregateMs']==aggregate_budget(clocks,final_clocks),'exact joined aggregate local elapsed sum')
 return {'budgetSeconds':2400,'actualBeforeAggregateMs':sum(clocks),'actualStageCount':80,'actualBuildMs':{k:b[k]['elapsedMs']for k in ('traffic-build','typed-build')},'actualCaseMs':{n:case_ms[n]for n in canonical},'clockMode':'independent-host-monotonic-sum','actualLocalElapsedMs':clocks,'actualLocalFinalElapsedMs':final_clocks}
def validate_push():
 e=os.environ
 need(e.get('GITHUB_ACTIONS')=='true'and e.get('RUNNER_OS')=='Linux'and e.get('GITHUB_JOB')=='native_join'and e.get('GITHUB_WORKFLOW')=='Windows preview'and e.get('GITHUB_REPOSITORY')==REPO and e.get('GITHUB_REF')==REF and e.get('GITHUB_EVENT_NAME')=='push'and e.get('GITHUB_RUN_ATTEMPT')=='1'and decimal(e.get('GITHUB_RUN_ID'))and hexn(e.get('GITHUB_SHA'),40),'exact official join attempt')
 root=pathlib.Path(e['RUNNER_TEMP']).resolve();f=pathlib.Path(e['GITHUB_EVENT_PATH'])
 need(f.resolve().is_relative_to(root) and not f.is_symlink(),'owned bounded event file')
 p=decode(safe(f.parent,f.name,2*1024*1024))
 h=e['GITHUB_SHA']
 need(p['repository']['full_name']==REPO and p['ref']==REF and p['before']==PARENT and p['after']==h and p['created']is False and p['deleted']is False and p['forced']is False,'exact single nonforced event')
 def git(*a):return subprocess.check_output(['git',*a],cwd=P,timeout=10,text=True).strip()
 need(git('rev-parse','HEAD')==h and [x for x in git('cat-file','-p','HEAD').splitlines()if x.startswith('parent ')]==['parent '+PARENT]and git('rev-parse',PARENT+'^{tree}')==TREE,'exact joined checkout and sole product parent')
 return h,e['GITHUB_RUN_ID']
def transport(e):
 d={k:e.get(v)for k,v in {'sharedManifestSHA256':'WEAVE_NATIVE_SHARED_MANIFEST','sharedArtifactId':'WEAVE_NATIVE_SHARED_ARTIFACT_ID','sharedArtifactDigest':'WEAVE_NATIVE_SHARED_ARTIFACT_DIGEST','ordinaryArtifactId':'WEAVE_NATIVE_ORDINARY_ARTIFACT_ID','ordinaryArtifactDigest':'WEAVE_NATIVE_ORDINARY_ARTIFACT_DIGEST'}.items()}
 need(hexn(d['sharedManifestSHA256'])and hexn(d['sharedArtifactDigest'])and hexn(d['ordinaryArtifactDigest'])and decimal(d['sharedArtifactId'])and decimal(d['ordinaryArtifactId'])and d['sharedArtifactId']!=d['ordinaryArtifactId'],'exact actual builder transport')
 return d
def matrix(r,expected):
 keys(r,('schema','expected','entries','passed'),'exact matrix schema')
 need(r['schema']=='pr273-native-qa-v1'and r['expected']==expected and type(r['passed'])is int and r['passed']==len(expected)and type(r['entries'])is list and r['entries']==[{'name':n,'status':'passed'}for n in expected],'actual full segment strict PASS only')
 return r['entries']
def check_local_source(root,pins,manifest_bytes):
 rows=[decode(x)for x in safe(root,'source-pins.jsonl').splitlines()if x.strip()]
 want={'source-pins.json':(pin(manifest_bytes),'input-manifest'),**{n:(p,'qa-file')for n,p in pins['files'].items()}}
 need(len(rows)==len(want)and {x['file']for x in rows}==set(want),'actual complete local source checks')
 for x in rows:
  p,stage=want[x['file']]
  need(x['stage']==stage and x['exists']is True and x['matched']is True and x['actualSha256']==x['expectedSha256']==p['sha256']and type(x['actualBytes'])is int and x['actualBytes']==x['expectedBytes']==p['bytes'],'actual local source byte pin')
def verify_shared(builder,pins,manifest_bytes,h,run,trans):
 raw=safe(builder,'shared-build.json');s=decode(raw)
 keys(s,('schema','head','parent','repository','ref','runId','runAttempt','planSHA256','sourceManifestSHA256','coreTrxSHA256','coreTrxBytes','buildPins','proofs'),'exact shared manifest shape')
 need(SHA(raw)==trans['sharedManifestSHA256']and s['schema']=='weave-native60-shared-v1'and s['head']==h and s['parent']==PARENT and s['repository']==REPO and s['ref']==REF and s['runId']==run and type(s['runAttempt'])is int and s['runAttempt']==1 and s['planSHA256']==pins['nativeShardPlanSHA256']and s['sourceManifestSHA256']==SHA(manifest_bytes),'exact same-run shared build identity')
 keys(s['proofs'],PROOFS,'exact shared proof roster')
 for n in PROOFS:need(same_pin(safe(builder,n),s['proofs'][n]),'actual builder proof pin')
 core=safe(builder,'ordinary-core-tests.trx')
 need(type(s['coreTrxBytes'])is int and s['coreTrxBytes']==len(core) and s['coreTrxSHA256']==SHA(core),'actual same build ordinary Core TRX bytes')
 need(s['buildPins']==read(builder,'qa-build-pins.json')==read(builder,'qa-build-pins-final.json'),'actual shared binary pins intact')
 for n in ('ordinary','typed','traffic'):
  before=safe(builder,n+('-before.json'if n=='ordinary'else '-publish-before.json'))
  after=safe(builder,n+('-after.json'if n=='ordinary'else '-publish-after.json'))
  need(before==after,'actual unchanged builder publication')
 need(safe(builder,'ordinary-before.json')==safe(builder,'ordinary-final.json'),'actual final unchanged builder ordinary publication')
 return s
def verify_shard(root,i,g,pins,manifest_bytes,s,h,run,trans,builder):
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
def load_aggregate():
 sp=importlib.util.spec_from_file_location('native_shard_original_agg',P/'aggregate-native-raw.py')
 mod=importlib.util.module_from_spec(sp);sys.modules[sp.name]=mod;sp.loader.exec_module(mod);return mod
def collect(builder,shards,joined,receipts,h,run,trans,build_result,shards_result):
 agg=load_aggregate();roster=agg.load_roster(agg);canonical=list(agg.TRAFFIC)+list(agg.TYPED)+list(roster)
 m=safe(P,'source-pins.json');pins=decode(m);groups=current_plan(pins,canonical,agg.TRAFFIC,roster)
 need(build_result=='success'and shards_result=='success','native join requires original ordinary/affected/service/installer and all shard jobs success')
 need(safe(builder,'source-input-pins.json')==m,'actual builder source manifest matches exact checkout')
 s=verify_shared(builder,pins,m,h,run,trans)
 # Reuse original actual source and early preflight integrity before merge.
 agg.source_proof(builder,SHA(m));agg.early_preflight(builder,agg.parser_proof(builder,pins))
 reuse=agg.verify_current_ordinary_reuse(builder,pins,read(builder,"ordinary-before.json"),h)
 need(reuse["run"]==run,"exact current same-run native builder actual reuse")
 need(shards.is_dir()and not shards.is_symlink()and {x.name for x in shards.iterdir()}=={f'Weave-Windows-native60-shard-{i}'for i in range(1,5)},'exact four independent raw artifact roots')
 actual_rows={};roots=[];clocks=[];final_clocks=[];bt=read(builder,'qa-timing-before-aggregate.json')
 timing_segment(bt,caps_builder(),lambda n:read(builder,n+'.owned-process.json'));final_clock(bt,read(builder,'qa-timing-final.json'));clocks.append(bt['elapsedMs']);final_clocks.append(read(builder,'qa-timing-final.json')['elapsedMs'])
 for i,g in enumerate(groups,1):
  root=shards/f'Weave-Windows-native60-shard-{i}';verify_shard(root,i,g,pins,m,s,h,run,trans,builder);roots.append(root)
  t=read(root,'qa-timing-before-aggregate.json')
  timing_segment(t,{n+'-driver':cap_case(n,agg.TRAFFIC,roster)for n in g},lambda n:read(root,n+'.owned-process.json'));final_clock(t,read(root,'qa-timing-final.json'));clocks.append(t['elapsedMs']);final_clocks.append(read(root,'qa-timing-final.json')['elapsedMs'])
  for r in matrix(read(root,'case-matrix.json'),g):
   need(r['name']not in actual_rows,'actual duplicate case results');actual_rows[r['name']]=r
 need(set(actual_rows)==set(canonical),'all60 actual cases');aggregate_budget(clocks,final_clocks)
 joined.mkdir()
 for n in BUILD_FILES:copy(builder,n,joined,'builder-qa-timing-final.json'if n=='qa-timing-final.json'else None)
 for n in caps_builder():copy(builder,n+'.owned-process.json',joined)
 for i,(root,g) in enumerate(zip(roots,groups),1):
  for old,new in (('shard-binding.json','binding.json'),('shard-final.json','final.json'),('qa-timing-before-aggregate.json','timing.json'),('qa-timing-final.json','timing-final.json'),('source-pins.jsonl','source-pins.jsonl')):copy(root,old,joined,f'shard-{i}-'+new)
  for n in g:
   c=root/n;dst=joined/n;dst.mkdir()
   for f in c.iterdir():copy(c,f.name,dst,max_size=LIMIT,empty=True)
   for ext in ('owned-process.json','stdout.txt','stderr.txt'):copy(root,n+'-driver.'+ext,joined,max_size=2*1024*1024,empty=True)
 write(joined,'case-matrix.json',{'schema':'pr273-native-qa-v1','expected':canonical,'entries':[actual_rows[n]for n in canonical],'passed':60})
 proof={'schema':'weave-native60-shard-join-v1','status':'STRUCTURAL_INPUTS_COMPLETE','head':h,'runId':run,'canonical':canonical,'ordered':groups,'buildResult':build_result,'shardsResult':shards_result,'recordedStrictMatrixCases':60,'sumActualBeforeAggregateMs':sum(clocks),**trans}
 write(joined,'native-shard-join.json',proof);copy(joined,'native-shard-join.json',receipts)
 # Independent exact original aggregate generation and replay (old 60s per call).
 cmd=[sys.executable,'-X','utf8',str(P/'aggregate-native-raw.py'),'--sharded','--raw-root',str(joined),'--manifest-sha256',SHA(m),'--expected-core',str(P/'expected-core-1987.json'),'--output',str(receipts/'native-receipt.json')]
 subprocess.run(cmd,check=True,timeout=60);subprocess.run(cmd+['--check'],check=True,timeout=60)
 return proof
def main():
 ap=argparse.ArgumentParser();ap.add_argument('--builder',type=pathlib.Path,required=True);ap.add_argument('--shards',type=pathlib.Path,required=True);ap.add_argument('--joined',type=pathlib.Path,required=True);ap.add_argument('--receipt-dir',type=pathlib.Path,required=True);a=ap.parse_args()
 a.receipt_dir.mkdir()
 result={'schema':'weave-native60-join-disposition-v1','result':'RED','strictNative60Credit':0}
 try:
  h,run=validate_push();trans=transport(os.environ)
  proof=collect(a.builder,a.shards,a.joined,a.receipt_dir,h,run,trans,os.environ.get('WEAVE_NATIVE_BUILD_RESULT'),os.environ.get('WEAVE_NATIVE_SHARDS_RESULT'))
  result.update(result='STRUCTURAL_PASS_PENDING_INDEPENDENT_OPTICAL',structuralCases=60,head=h,runId=run,sumActualBeforeAggregateMs=proof['sumActualBeforeAggregateMs'])
 finally:write(a.receipt_dir,'join-disposition.json',result)
if __name__=='__main__':main()
