#!/usr/bin/env python3
"""Separate the isolated measurement generation from actual ordinary full-suite test output."""
import argparse, hashlib, json, os, pathlib, re, stat, uuid
SOURCE='8943bca59a35cda96f9ed671b9f2f7498026afe9'
TREE='1177113562d8dd16f843ea1d1bb45d9160c1672a'
BRANCH='refs/heads/qa/b197-node-metric-release-custody-20261228'
CLASSES=(
 'io.weave.client.benchmark.Android197HostBenchmarkTest',
 'io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest',
 'io.weave.client.benchmark.Android197AdditionalHostBenchmarkTest',
 'io.weave.client.subscription.StoredUsageActualHostBenchmarkTest',
 'io.weave.client.subscription.StoredUsageDecoderOverflowTest',
 'io.weave.client.core.quality.ThroughputSamplesTest',
 'io.weave.client.core.diagnostics.LatencyReport197HostWorkloadTest',
 'io.weave.client.ui.NodeMetricSort197HostWorkloadTest',
)
ISOLATED=tuple('TEST-'+c+'.xml' for c in CLASSES)
E='TEST-io.weave.client.core.diagnostics.Android197TrafficRollbackDiagnosticTest.xml'
ORDINARY=ISOLATED+(E,)
MAX=2*1024*1024
def need(ok,why):
 if not ok:raise ValueError(why)
def exists(p):return os.path.lexists(p)
def read(p,limit=MAX):
 fd=os.open(p,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
 try:
  a=os.fstat(fd);need(stat.S_ISREG(a.st_mode) and 0<=a.st_size<=limit,'ORDINARY_REGULAR_BOUNDED')
  with os.fdopen(fd,'rb',closefd=False) as f:b=f.read(limit+1)
  z=os.fstat(fd);need((a.st_dev,a.st_ino,a.st_size,a.st_mtime_ns)==(z.st_dev,z.st_ino,z.st_size,z.st_mtime_ns) and len(b)==a.st_size,'ORDINARY_FILE_CHANGED')
  return b,a
 finally:os.close(fd)
def doc(p):return json.loads(read(p)[0])
def put(p,x):
 with p.open('x') as f:json.dump(x,f,sort_keys=True,indent=2);f.write('\n')
def pin(b):return {'bytes':len(b),'sha256':hashlib.sha256(b).hexdigest()}
def exact_scope(e):
 need(e.get('GITHUB_REPOSITORY')=='sundaysebasidian-byte/weave-client' and e.get('GITHUB_REF')==BRANCH and e.get('GITHUB_EVENT_NAME')=='create' and e.get('GITHUB_RUN_ATTEMPT')=='1','ORDINARY_SCOPE')
 need(e.get('WEAVE_RELEASE_COMMIT')==SOURCE and e.get('WEAVE_RELEASE_TREE')==TREE,'ORDINARY_SOURCE')
 control=e.get('GITHUB_SHA','');run=e.get('GITHUB_RUN_ID','')
 need(re.fullmatch('[a-f0-9]{40}',control) and re.fullmatch('[1-9][0-9]{0,19}',run),'ORDINARY_RUN_ID')
 return {'source':SOURCE,'tree':TREE,'control':control,'run':run,'attempt':1,'ref':BRANCH}
def report_dir(source):return source/'app/build/test-results/testDebugUnitTest'
def clean(source,temp,e):
 scope=exact_scope(e);r=report_dir(source);f=temp/'b197-isolated-fork-3';d=temp/'b197-ordinary-generation'
 need(r.is_dir() and not r.is_symlink() and f.is_dir() and not f.is_symlink() and not exists(d),'ORDINARY_CLEAN_SCOPE')
 s=doc(temp/'b197-isolated-all-three.json');final=doc(f/'result.json')
 need(s.get('schema')=='b197-isolated-host-three-forks-v3' and len(s.get('forks',[]))==3 and s['forks'][2]==final and [x['fork'] for x in s['forks']]==[1,2,3],'ORDINARY_FORK3_SUMMARY')
 need(final.get('fork')==3 and final.get('run')==scope['run'] and final.get('control')==scope['control'] and final.get('attempt')==1,'ORDINARY_FORK3_ID')
 need(read(f/'missing.txt')[0]==b'' and {p.name for p in f.glob('TEST-*.xml')}==set(ISOLATED),'ORDINARY_FORK3_COMPLETE')
 binding=read(f/'binding.txt')[0].decode().splitlines()
 need(len(binding)==7 and binding[:4]==[scope['control'],scope['run'],'1','3'] and binding[-1]=='0','ORDINARY_FORK3_BINDING')
 sums={}
 for line in read(f/'SHA256SUMS')[0].decode().splitlines():
  m=re.fullmatch(r'([a-f0-9]{64})  ([A-Za-z0-9_.-]+)',line)
  need(m and m[2] not in sums,'ORDINARY_FORK3_PIN_ROSTER')
  sums[m[2]]=m[1]
 need(set(ISOLATED)<=set(sums),'ORDINARY_FORK3_PINS_MISSING')
 # Validate all eight before deleting any; only exact copies that are already safely retained.
 proofs={};identities={}
 for n in ISOLATED:
  original,identity=read(r/n);retained,_=read(f/n)
  need(original==retained and 0<len(original)<=MAX and pin(original)['sha256']==sums[n],'ORDINARY_ISOLATED_PIN_MISMATCH:'+n)
  proofs[n]=pin(original);identities[n]=identity
 need(not exists(r/E),'ORDINARY_UNEXPECTED_QA_XML')
 for n in ISOLATED:
  a=identities[n];b=(r/n).lstat();need((a.st_dev,a.st_ino,a.st_size,a.st_mtime_ns)==(b.st_dev,b.st_ino,b.st_size,b.st_mtime_ns),'ORDINARY_ISOLATED_PATH_CHANGED')
 d.mkdir(mode=0o700)
 for n in ISOLATED:(r/n).unlink()
 need(all(not exists(r/n) for n in ORDINARY),'ORDINARY_XML_NOT_CLEAN')
 result={'schema':'b197-ordinary-clean-v1','binding':scope,'generation':uuid.uuid4().hex,'removedExactFork3':proofs,'isolatedSummarySha256':pin(read(temp/'b197-isolated-all-three.json')[0])['sha256']}
 put(d/'cleaned.json',result)
 return result
def clean_receipt(temp,e):
 d=temp/'b197-ordinary-generation';need(d.is_dir() and not d.is_symlink(),'ORDINARY_GENERATION_DIR')
 z=doc(d/'cleaned.json');need(z.get('schema')=='b197-ordinary-clean-v1' and z.get('binding')==exact_scope(e) and re.fullmatch('[a-f0-9]{32}',z.get('generation','')) and set(z.get('removedExactFork3',{}))==set(ISOLATED),'ORDINARY_CLEAN_RECEIPT')
 return d,z
def begin(source,temp,e):
 d,z=clean_receipt(temp,e);r=report_dir(source)
 need(not r.is_symlink() and all(not exists(r/n) for n in ORDINARY) and not exists(d/'started.json'),'ORDINARY_STALE_BEFORE_GRADLE')
 put(d/'pending.json',{'schema':'b197-ordinary-pending-v1','binding':z['binding'],'generation':z['generation'],'cleanupSha256':pin(read(d/'cleaned.json')[0])['sha256'],'reports':list(ORDINARY),'task':':app:testDebugUnitTest'})
def receipt(source,temp,e,outcome):
 need(outcome in ('success','failure'),'ORDINARY_UNIT_OUTCOME')
 scope=exact_scope(e);d=temp/'b197-ordinary-generation'
 # Pre-Gradle errors, skipped/never executed task, or up-to-date/cache-only do not qualify.
 if not exists(d/'started.json'):
  need(outcome!='success','ORDINARY_TASK_NOT_STARTED')
  return None
 d,z=clean_receipt(temp,e);pending,pstat=read(d/'pending.json');started,sstat=read(d/'started.json');p=json.loads(pending)
 need(p=={'schema':'b197-ordinary-pending-v1','binding':scope,'generation':z['generation'],'cleanupSha256':pin(read(d/'cleaned.json')[0])['sha256'],'reports':list(ORDINARY),'task':':app:testDebugUnitTest'} and pending==started and sstat.st_mtime_ns>=pstat.st_mtime_ns,'ORDINARY_ACTUAL_TASK_GENERATION')
 r=report_dir(source);need(not r.is_symlink(),'ORDINARY_REPORT_DIR')
 files={}
 for n in ORDINARY:
  path=r/n
  if not exists(path):continue
  b,st=read(path)
  need(st.st_mtime_ns>=sstat.st_mtime_ns,'ORDINARY_STALE_XML:'+n)
  files[n]={**pin(b),'mtimeNs':st.st_mtime_ns}
 missing=sorted(set(ORDINARY)-set(files))
 empty=sorted(n for n,x in files.items() if x['bytes']==0)
 need(outcome!='success' or (not missing and not empty),'ORDINARY_SUCCESS_XML_INCOMPLETE')
 return {'schema':'b197-ordinary-generation-v1','binding':scope,'generation':z['generation'],'actualTestTaskStarted':True,'unitOutcome':outcome,'startedMarkerSha256':pin(started)['sha256'],'pendingMarkerMtimeNs':pstat.st_mtime_ns,'startedMarkerMtimeNs':sstat.st_mtime_ns,'cleanedFork3':z['removedExactFork3'],'freshFiles':files,'missing':missing,'empty':empty,'scope':'ordinary-full-unit-raw','releaseReady':False}
def verify_published(source,temp,e):
    d=temp/'b197-ordinary-generation'
    published=doc(d/'capture-receipt.json')
    need(receipt(source,temp,e,published.get('unitOutcome'))==published,'ORDINARY_CAPTURE_GENERATION_CHANGED')
    return published
def main():
 a=argparse.ArgumentParser();a.add_argument('action',choices=['clean','begin','check','publish','verify-published']);a.add_argument('source',type=pathlib.Path);a.add_argument('temp',type=pathlib.Path);a.add_argument('--outcome',choices=['success','failure']);args=a.parse_args()
 if args.action=='clean':print(json.dumps(clean(args.source,args.temp,os.environ),sort_keys=True))
 elif args.action=='begin':begin(args.source,args.temp,os.environ)
 elif args.action=='verify-published':print(json.dumps(verify_published(args.source,args.temp,os.environ),sort_keys=True))
 else:
  r=receipt(args.source,args.temp,os.environ,args.outcome)
  if args.action=='publish':
   if r is not None:put(args.temp/'b197-ordinary-generation'/'capture-receipt.json',r)
   with open(os.environ['GITHUB_OUTPUT'],'a') as f:f.write('started='+('true' if r is not None else 'false')+'\n')
  print(json.dumps(r,sort_keys=True))
if __name__=='__main__':main()
