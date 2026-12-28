#!/usr/bin/env python3
"""Same-run public-source fixture custody. No signing or native execution."""
import argparse,gzip,hashlib,json,os,pathlib,re,shutil,subprocess,zipfile
import collect as C
import verify_release as V
import source_archive as A
BASE={'unsigned-arm64.apk','mapping.txt','raw-rescue.json','weave-source.tar.gz','exact-source-notice-and-locks.zip','source-git-tree.txt','host-benchmark.json','TEST-io.weave.client.benchmark.Android197HostBenchmarkTest.xml','TEST-io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest.xml','ordinary-arm64-debug.apk','ordinary-android-test.apk','TEST-io.weave.client.core.diagnostics.Android197TrafficRollbackDiagnosticTest.xml','traffic-rollback-diagnostic.json'}
PROJECTION={'same-build-index.json','same-build-runtime-metadata.json','same-build-observed-runtime-notices.zip'}
PICKER={'picker-arm64-debug.apk','picker-android-test.apk'}
OUTCOMES={'success','failure','skipped','cancelled'}

def need(ok,code):V.need(ok,code)
def file(p):need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=512*1024*1024,'CUSTODY_FILE')
def pins(out):
 r={}
 for p in sorted(out.iterdir()):file(p);r[p.name]={'bytes':p.stat().st_size,'sha256':C.fs(p)}
 return r
def identity(env):
 need(env.get('GITHUB_REPOSITORY')==C.REPO and env.get('GITHUB_REPOSITORY_ID')=='1335945585' and env.get('GITHUB_REPOSITORY_OWNER_ID')=='292981763' and env.get('GITHUB_REF')==C.BRANCH and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1' and re.fullmatch('[1-9][0-9]*',env.get('GITHUB_RUN_ID','')) and V.G.fullmatch(env.get('GITHUB_SHA','')),'CUSTODY_SCOPE')
 return dict(sourceCommit=C.C,sourceTree=C.T,workflowCommit=env['GITHUB_SHA'],runId=env['GITHUB_RUN_ID'],runAttempt=1,ref=C.BRANCH)
def json_read(p):file(p);need(p.stat().st_size<=16*1024*1024,'CUSTODY_JSON_SIZE');return json.loads(p.read_text('utf-8'),object_pairs_hook=V.pairs)
def copy(a,b):file(a);need(not b.exists(),'CUSTODY_OVERWRITE');shutil.copyfile(a,b)
def gather(src,raw,fixtures,host,diagnostic,out,env=os.environ):
 ident=identity(env)
 need(C.run(['git','rev-parse','HEAD'],src).decode().strip()==C.C and C.run(['git','rev-parse','HEAD^{tree}'],src).decode().strip()==C.T,'CUSTODY_TREE')
 need(not C.run(['git','diff','--name-only','HEAD','--'],src).strip(),'TRACKED_SOURCE_MODIFIED')
 need(set(p.name for p in raw.iterdir())=={'unsigned-arm64.apk','mapping.txt','raw-rescue.json'},'RAW_RESCUE_ROSTER')
 rr=json_read(raw/'raw-rescue.json');need(rr['sourceCommit']==C.C and rr['sourceTree']==C.T and rr['workflowCommit']==ident['workflowCommit'] and rr['runId']==ident['runId'] and rr['runAttempt']==1 and rr['releaseReady'] is False,'RAW_RESCUE_ID')
 need(set(rr['files'])=={'unsigned-arm64.apk','mapping.txt'},'RAW_RESCUE_PINS')
 for n,d in rr['files'].items():file(raw/n);need(d=={'bytes':(raw/n).stat().st_size,'sha256':C.fs(raw/n)},'RAW_RESCUE_PINS')
 out.mkdir(mode=0o700)
 for n in ('unsigned-arm64.apk','mapping.txt','raw-rescue.json'):copy(raw/n,out/n)
 A.write(out/'weave-source.tar.gz',C.C,src=src)
 (out/'source-git-tree.txt').write_bytes(C.run(['git','ls-tree','-r',C.C],src))
 with zipfile.ZipFile(out/'exact-source-notice-and-locks.zip','x',compression=zipfile.ZIP_DEFLATED) as z:
  for n in C.LEGAL_SOURCE:z.writestr(n,C.run(['git','show',C.C+':'+n],src))
 hostnames=BASE & {x for x in BASE if x.startswith('TEST-')}
 for n in hostnames:copy(src/'app/build/test-results/testDebugUnitTest'/n,out/n)
 copy(host,out/'host-benchmark.json')
 copy(diagnostic,out/'traffic-rollback-diagnostic.json')
 import read_traffic_rollback_diagnostic as E
 need(E.parse(out/'TEST-io.weave.client.core.diagnostics.Android197TrafficRollbackDiagnosticTest.xml')==json_read(out/'traffic-rollback-diagnostic.json'),'EXACT_REVISED_HOST_DIAGNOSTIC')
 for n in ('ordinary-arm64-debug.apk','ordinary-android-test.apk'):copy(fixtures/n,out/n)
 need(set(p.name for p in out.iterdir())==BASE,'BASE_ROSTER')
def finish(out,fixtures,projection,env=os.environ):
 ident=identity(env); need(set(p.name for p in out.iterdir())==BASE,'BASE_ROSTER')
 release,proj,pick=(env.get('WEAVE_'+n+'_OUTCOME') for n in ('RELEASE','PROJECTION','PICKER'))
 need({release,proj,pick}<=OUTCOMES,'STEP_STATES')
 if pick=='success':
  for n in sorted(PICKER):copy(fixtures/n,out/n)
 match=False
 if proj=='success':
  files={p.name for p in projection.iterdir()};need(files in (PROJECTION,PROJECTION-{'same-build-observed-runtime-notices.zip'}),'PROJECTION_ROSTER')
  r=json_read(projection/'same-build-index.json');b=r['build'];need(b['commit']==C.C and b['tree']==C.T and b['run']==ident['runId'] and b['attempt']==1 and r['controlCommit']==ident['workflowCommit'] and r['ref']==C.BRANCH and r['releaseReady'] is False,'PROJECTION_ID')
  need(r['apkSha256']==C.fs(out/'unsigned-arm64.apk') and r['mappingSha256']==C.fs(out/'mapping.txt'),'SAME_RUN_ARTIFACTS')
  need(set(r['files'])==files-{'same-build-index.json'},'PROJECTION_PINS')
  for n,d in r['files'].items():file(projection/n);need(d=={'bytes':(projection/n).stat().st_size,'sha256':C.fs(projection/n)},'PROJECTION_PINS')
  match=(files==PROJECTION and r['freshBaselineComparator']['allFingerprintsExact'] is True and r['freshBaselineComparator']['classification']=='ACTUAL_SAME_LOCK_FRESH_BASELINE_MATCH' and r['actualDirectNoticeCapture']['status']=='CAPTURED')
  for n in sorted(files):copy(projection/n,out/n)
 status='COMPLETE_SAME_BUILD_CUSTODY_NATIVE_PENDING' if release==proj==pick=='success' and match else 'HOLD_PARTIAL_CUSTODY'
 index={'schema':'b197-one-build-custody-v1',**ident,'stepOutcomes':dict(release=release,projection=proj,picker=pick),'freshBaselineMatch':match,'status':status,'nativeExecutionClaimed':False,'releaseReady':False,'files':pins(out)}
 C.output(out/'artifact-index.json',index);print(status)
def qualify(out):
 x=json_read(out/'artifact-index.json');need(x['schema']=='b197-one-build-custody-v1' and x['status']=='COMPLETE_SAME_BUILD_CUSTODY_NATIVE_PENDING' and x['freshBaselineMatch'] is True and x['stepOutcomes']==dict(release='success',projection='success',picker='success') and not x['nativeExecutionClaimed'] and not x['releaseReady'],'CUSTODY_HOLD')
 expected=BASE|PROJECTION|PICKER;need(set(x['files'])==expected and set(p.name for p in out.iterdir())==expected|{'artifact-index.json'},'FINAL_ROSTER')
 for n,d in x['files'].items():file(out/n);need(d=={'bytes':(out/n).stat().st_size,'sha256':C.fs(out/n)},'FINAL_PINS')
 import read_traffic_rollback_diagnostic as E
 need(E.parse(out/'TEST-io.weave.client.core.diagnostics.Android197TrafficRollbackDiagnosticTest.xml')==json_read(out/'traffic-rollback-diagnostic.json'),'EXACT_REVISED_HOST_DIAGNOSTIC')
 print('COMPLETE SAME BUILD; NATIVE / SIGN / LEGAL / RELEASE DECISION SEPARATE')
if __name__=='__main__':
 p=argparse.ArgumentParser();s=p.add_subparsers(dest='action',required=True)
 g=s.add_parser('gather');[g.add_argument(n,type=pathlib.Path) for n in ('source','raw','fixtures','host','diagnostic','out')]
 f=s.add_parser('finalize');[f.add_argument(n,type=pathlib.Path) for n in ('out','fixtures','projection')]
 v=s.add_parser('qualify');v.add_argument('out',type=pathlib.Path);a=p.parse_args()
 if a.action=='gather':gather(a.source,a.raw,a.fixtures,a.host,a.diagnostic,a.out)
 elif a.action=='finalize':finish(a.out,a.fixtures,a.projection)
 else:qualify(a.out)
