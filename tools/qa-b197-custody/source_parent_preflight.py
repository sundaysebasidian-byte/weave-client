#!/usr/bin/env python3
"""Validate the actual create-event source checkout and sole-parent controller before SDK/R8."""
import copy, hashlib, os, pathlib, re, sys
import collect as C
import verify_release as V
import capture_same_build_v3 as CAP
PARENT='b0f0484043e46861f1d7511baf36b070762946b3'
SOURCE_COUNT=2138
CONTROL_PATHS=('.github/workflows/b197-E-rollback-release-custody.yml', 'tools/qa-b197-custody/Android197TrafficRollbackDiagnosticTest.kt', 'tools/qa-b197-custody/actual-B196-fresh-baseline-commitments.json', 'tools/qa-b197-custody/capture-release-variants.init.gradle', 'tools/qa-b197-custody/capture_same_build_v3.py', 'tools/qa-b197-custody/collect.py', 'tools/qa-b197-custody/compare_capture_v3.py', 'tools/qa-b197-custody/custody.py', 'tools/qa-b197-custody/legacy_host_view.py', 'tools/qa-b197-custody/preserve_raw_projection.py', 'tools/qa-b197-custody/raw-public-metadata-allowlist.json', 'tools/qa-b197-custody/read_ported_host.py', 'tools/qa-b197-custody/read_traffic_rollback_diagnostic.py', 'tools/qa-b197-custody/rescue.py', 'tools/qa-b197-custody/resolve_only_collect.py', 'tools/qa-b197-custody/source_archive.py', 'tools/qa-b197-custody/source_parent_preflight.py', 'tools/qa-b197-custody/verify_release.py', 'tools/qa-b197-isolated-host/control-roster.txt', 'tools/qa-b197-isolated-host/guard.py', 'tools/qa-b197-isolated-host/host-only.patch', 'tools/qa-b197-isolated-host/init.gradle', 'tools/qa-b197-isolated-host/ordinary-generation.init.gradle', 'tools/qa-b197-isolated-host/ordinary_generation.py', 'tools/qa-b197-isolated-host/overlay-pins.json', 'tools/qa-b197-isolated-host/read_diagnostic.py', 'tools/qa-b197-isolated-host/read_ported_host.py', 'tools/qa-b197-isolated-host/run-fork.sh')
SOURCE_BLOBS={'app/src/androidTest/java/io/weave/client/core/vpn/Android197NativeBenchmarkTest.kt': 'd5337a42e3863abc87b1b3e652243eca5c00985c', 'app/src/main/java/io/weave/client/core/diagnostics/CoreApi.kt': '4139108aab76a374f4d6a73215e7c09689845093', 'app/src/main/java/io/weave/client/core/diagnostics/LineMeasurement.kt': 'f522b825ddeb0cefc5c925767b17c0b02a635341', 'app/src/main/java/io/weave/client/core/diagnostics/TrafficEvidence.kt': '4aa036f5431e89016b6f75997e22e3e3ab8bfc09', 'app/src/main/java/io/weave/client/core/quality/ThroughputSamples.kt': '923ac1ea3363caf1919fc8e5258a6bd3afaeaa2a', 'app/src/main/java/io/weave/client/core/vpn/UnderlyingNetworkMonitor.kt': '3838fd69e079727b40a54a47afb317315d45365b', 'app/src/main/java/io/weave/client/subscription/StoredUsageDecoder.java': 'aa2024ff78c9170f1b30b93deff90af894e891cc', 'app/src/main/java/io/weave/client/ui/NodeExplorer.kt': 'a177af7c7df89c4a3dd152b73afc3d14dc6d7218', 'app/src/main/java/io/weave/client/ui/TrafficEvidencePresentation.kt': '78201f80b947937417ec824dbd60c7c5b003ada3', 'app/src/test/java/io/weave/client/benchmark/Android197AdditionalHostBenchmarkTest.kt': '028f538d06bffccb7769eba82d0697e85b1d32e3', 'app/src/test/java/io/weave/client/core/diagnostics/LatencyReport197HostWorkloadTest.kt': '12292730ee0ebb1d41a9db746b85d5184ad639e5', 'app/src/test/java/io/weave/client/core/quality/PriorB197ThroughputSamples.kt': 'febc386267193bdb279242aaff470c9177a1cb00', 'app/src/test/java/io/weave/client/core/quality/ThroughputSamplesTest.kt': 'a4ca22a22b8b5a7f66f68cd5f98869cd11114882', 'app/src/test/java/io/weave/client/subscription/PriorStoredUsageDecoder.java': 'bb7b7923644c82b186a2dcd9d44f0377156172c9', 'app/src/test/java/io/weave/client/subscription/StoredUsageActualHostBenchmarkTest.java': 'fffdfa469d6e285b797cd8f011a62abd6ed64411', 'app/src/test/java/io/weave/client/subscription/StoredUsageDecoderOverflowTest.java': '751ec2ea61d912a31ef1ddbf4a46f811a905686c', 'app/src/test/java/io/weave/client/subscription/StoredUsageDiagnostic.java': 'fcaea271ed620c21fa67a48b6d0b5822f92cbb19', 'app/src/test/java/io/weave/client/subscription/StoredUsageHostMetrics.kt': '30bbd88e371c90ec1249214c4690d8d7d5e89f80', 'app/src/test/java/io/weave/client/ui/NodeMetricSort197HostWorkloadTest.kt': 'cfde879f9a0d1c9777a070e1bbc07a32eef524ef'}

def need(ok,code):
 V.need(ok,code)

def git(path,*args):
 return C.run(['git','-C',str(path),*args])

def raw_commit(raw,head,tree):
 need(0<len(raw)<=1024*1024 and b'\n\n' in raw,'COMMIT_RAW')
 need(hashlib.sha1(b'commit '+str(len(raw)).encode()+b'\0'+raw).hexdigest()==head,'COMMIT_OBJECT_HASH')
 header=raw.split(b'\n\n',1)[0].splitlines()
 trees=[l[5:].decode('ascii') for l in header if l.startswith(b'tree ')]
 parents=[l[7:].decode('ascii') for l in header if l.startswith(b'parent ')]
 need(trees==[tree] and all(V.G.fullmatch(p) for p in parents),'COMMIT_OBJECT_TREE')
 return parents

def tree_entries(raw):
 entries={}
 for line in raw.split(b'\0'):
  if not line:continue
  header,path=line.split(b'\t',1);mode,kind,digest=header.decode('ascii').split(' ')
  n=path.decode('utf-8');p=pathlib.PurePosixPath(n)
  need(mode in ('100644','100755') and kind=='blob' and V.G.fullmatch(digest),'CONTROL_TREE_BLOB')
  need(not p.is_absolute() and p.as_posix()==n and all(v not in ('.','..','.git') for v in p.parts) and '\\' not in n and n not in entries,'CONTROL_TREE_PATH')
  entries[n]=(mode,digest)
 return entries

def snapshot(path,source):
 need(path.is_dir() and not path.is_symlink(),'CHECKOUT_DIRECTORY')
 head=git(path,'rev-parse','HEAD').decode().strip()
 tree=git(path,'rev-parse','HEAD^{tree}').decode().strip()
 need(V.G.fullmatch(head) and V.G.fullmatch(tree),'CHECKOUT_IDENTITY')
 parents=raw_commit(git(path,'cat-file','commit','HEAD'),head,tree)
 entries=tree_entries(git(path,'ls-tree','-rz','HEAD'))
 return dict(head=head,tree=tree,parents=parents,entries=entries,dirty=bool(git(path,'status','--porcelain')),
             built=source and (path/'app/build').exists())

def validate(env,source,control):
 need(env.get('WEAVE_RELEASE_COMMIT')==C.C and env.get('WEAVE_RELEASE_TREE')==C.T and
      env.get('WEAVE_RELEASE_PARENT')==PARENT and env.get('WEAVE_RELEASE_BRANCH')==C.BRANCH,'RELEASE_ENV_BINDING')
 need(source['head']==C.C and source['tree']==C.T and source['parents']==[PARENT],'SOURCE_ANCESTRY')
 need(control['head']==env.get('GITHUB_SHA') and V.G.fullmatch(control['head']) and V.G.fullmatch(control['tree'])
      and control['parents']==[C.C],'CONTROL_ANCESTRY')
 need(not source['dirty'] and not control['dirty'] and not source['built'],'PRE_TOOL_CLEAN_CHECKOUT')
 s=source['entries'];c=control['entries']
 need(len(s)==SOURCE_COUNT and all(s.get(p)==('100644',value) for p,value in SOURCE_BLOBS.items()),'EXACT_SOURCE_BLOB_ROSTER')
 need(not set(CONTROL_PATHS)&set(s) and set(c)==set(s)|set(CONTROL_PATHS) and
      all(c[p]==v for p,v in s.items()),'CONTROL_ONLY_EXACT_ADDITIONS')
 need(all(c[p][0]=='100644' and V.G.fullmatch(c[p][1]) for p in CONTROL_PATHS),'CONTROL_ADDITION_MODE')

def negative_controls(env,source,control,event):
 other='0'*40
 if env['GITHUB_SHA']==other:other='1'*40
 fixtures=[]
 def e(**change):fixtures.append((dict(env,**change),source,control))
 def s(**change):fixtures.append((env,dict(source,**change),control))
 def c(**change):fixtures.append((env,source,dict(control,**change)))
 e(WEAVE_RELEASE_COMMIT=other);e(WEAVE_RELEASE_TREE=other);e(WEAVE_RELEASE_PARENT=other);e(WEAVE_RELEASE_BRANCH='refs/heads/main')
 s(head=other);s(tree=other);s(parents=[other]);s(parents=[PARENT,other])
 c(head=other);c(tree='invalid');c(parents=[other]);c(parents=[C.C,other])
 s(dirty=True);c(dirty=True);s(built=True)
 ss=dict(source['entries']);ss.pop(next(iter(ss)));s(entries=ss)
 ss=dict(source['entries']);ss[next(iter(SOURCE_BLOBS))]=('100644',other);s(entries=ss)
 cc=dict(control['entries']);cc[next(iter(SOURCE_BLOBS))]=('100644',other);c(entries=cc)
 cc=dict(control['entries']);cc['extra.txt']=('100644',other);c(entries=cc)
 cc=dict(control['entries']);cc.pop(CONTROL_PATHS[0]);c(entries=cc)
 cc=dict(control['entries']);cc[CONTROL_PATHS[0]]=('100755',cc[CONTROL_PATHS[0]][1]);c(entries=cc)
 for bridge_path in ('app/src/test/java/io/weave/client/subscription/StoredUsageDiagnostic.java','app/src/test/java/io/weave/client/subscription/StoredUsageHostMetrics.kt','app/src/main/java/io/weave/client/ui/TrafficEvidencePresentation.kt','app/src/test/java/io/weave/client/benchmark/Android197AdditionalHostBenchmarkTest.kt'):
  ss=dict(source['entries']);ss[bridge_path]=('100644',other);s(entries=ss)
 for extra_path in ('app/src/main/java/io/weave/client/core/diagnostics/CoreApi.kt','app/src/main/java/io/weave/client/core/diagnostics/LineMeasurement.kt','app/src/test/java/io/weave/client/core/diagnostics/LatencyReport197HostWorkloadTest.kt','app/src/main/java/io/weave/client/ui/NodeExplorer.kt','app/src/test/java/io/weave/client/ui/NodeMetricSort197HostWorkloadTest.kt'):
  ss=dict(source['entries']);ss[extra_path]=('100644',other);s(entries=ss)
 need(len(fixtures)==30,'ANCESTRY_NEGATIVE_ROSTER')
 for a,b,d in fixtures:
  try:validate(a,b,d)
  except V.Hold:pass
  else:raise V.Hold('ANCESTRY_NEGATIVE_ACCEPTED')
 old='refs/heads/qa/b197-release-custody-E-rollback-v2-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=old),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],old,dict(event,ref=old.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V3_BRANCH_ACCEPTED')
 prior_v4='refs/heads/qa/b197-H-ports-release-custody-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=prior_v4),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],prior_v4,dict(event,ref=prior_v4.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V4_BRANCH_ACCEPTED')
 prior_v5='refs/heads/qa/b197-H-ports-host-bridge-release-custody-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=prior_v5),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],prior_v5,dict(event,ref=prior_v5.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V5_BRANCH_ACCEPTED')
 prior_v6='refs/heads/qa/b197-rank-small-fallback-release-custody-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=prior_v6),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],prior_v6,dict(event,ref=prior_v6.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V6_BRANCH_ACCEPTED')
 prior_v7='refs/heads/qa/b197-rank-lazy-first-release-custody-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=prior_v7),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],prior_v7,dict(event,ref=prior_v7.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V7_BRANCH_ACCEPTED')
 prior_v8='refs/heads/qa/b197-singleton-latency-release-custody-20261228'
 try:CAP.validate_scope(dict(env,GITHUB_REF=prior_v8),env['GITHUB_RUN_ID'],env['GITHUB_SHA'],prior_v8,dict(event,ref=prior_v8.removeprefix('refs/heads/')))
 except V.Hold:pass
 else:raise V.Hold('PRIOR_V8_BRANCH_ACCEPTED')
 return 36

def main():
 need(len(sys.argv)==3,'PRECHECK_ARGUMENTS')
 source=pathlib.Path(sys.argv[1]);control=pathlib.Path(sys.argv[2]);need(source.resolve()!=control.resolve(),'DISTINCT_CHECKOUTS')
 env=dict(os.environ);event=CAP.actual_scope(env['GITHUB_RUN_ID'],env['GITHUB_SHA'],env['GITHUB_REF'],env)
 a=snapshot(source,True);b=snapshot(control,False)
 validate(env,a,b);n=negative_controls(env,a,b,event)
 print('SOURCE_ANCESTRY_EXACT CONTROL_SOLE_PARENT 2138_SOURCE_BLOBS 28_CONTROL_ADDITIONS '+str(n)+' NEGATIVE CONTROLS PASS BEFORE BUILD')
if __name__=='__main__':main()
