#!/usr/bin/env python3
"""Exact B197 same-invocation evidence adapter PREP. No build, signing or network."""
import argparse,codecs,hashlib,json,os,pathlib,re,stat,zipfile
import collect as C
import verify_release as V
import resolve_only_collect as R
import compare_capture_v3 as Q
LOCK='02447b131b132f5f25bf0dcdce51dc34fee3eb5cd8e4ee33cb2d747fed6a0c3a'
BASELINE_PIN='6e7ffbcc3777a06dc0b0a970866eb75b7450defd0f914548bbf896d13189a746'
def need(x,msg):V.need(x,msg)
def mapping_once(p,expected_id):
 need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=128*1024*1024,'MAPPING_SIZE')
 whole=hashlib.sha256();body=hashlib.sha256();hds={};prefix=bytearray();decode=codecs.getincrementaldecoder('utf-8')()
 with p.open('rb') as f:
  before=os.fstat(f.fileno());need(stat.S_ISREG(before.st_mode),'MAPPING_REGULAR')
  for _ in range(30):
   l=f.readline(65537);need(0<len(l)<=65536,'R8_HEADER_LIMIT');whole.update(l);decode.decode(l)
   m=re.fullmatch(rb'# pg_map_hash: SHA-256 ([a-f0-9]{64})\n',l)
   if m:break
   q=re.fullmatch(rb'# (compiler|compiler_version|pg_map_id): ([^\r\n]+)\n',l)
   if q:
    k=q.group(1);need(k not in hds,'R8_HEADER_DUP');hds[k]=q.group(2)
  else:raise V.Hold('R8_MAPPING_HASH_HEADER')
  need(hds=={b'compiler':b'R8',b'compiler_version':b'9.2.14',b'pg_map_id':expected_id.encode()},'R8_MAPPING_MARKER')
  for c in iter(lambda:f.read(1048576),b''):
   whole.update(c);body.update(c);decode.decode(c)
   if len(prefix)<262144:prefix.extend(c[:262144-len(prefix)])
  decode.decode(b'',final=True);after=os.fstat(f.fileno())
 need((before.st_dev,before.st_ino,before.st_size,before.st_mtime_ns)==(after.st_dev,after.st_ino,after.st_size,after.st_mtime_ns),'MAPPING_MUTATED')
 need(body.hexdigest().encode()==m.group(1),'R8_MAPPING_BODY_HASH')
 need(re.search(rb'^\S+ -> \S+:$',prefix,re.M),'MAPPING_EMPTY')
 return {'mappingSha256':whole.hexdigest(),'mappingBodySHA256':body.hexdigest()}
def mapping_body(p):
 # Kept exclusively for explicit historical exact-Dex proof replay in tests.
 return mapping_once(p,'d9d534c9c2794317d69dd0af92da47af3bd9e32c71a901208b53de75b254b6b7')['mappingBodySHA256']
def project_same_build(root,d,expected,apk_sha,map_sha):
 V.keys(d,'schema build lock apk mapping components artifacts r8Inputs native')
 need(d['schema']=='weave-release-provenance-v2' and d['build']==expected and expected['r8Executed'] is True and expected['r8Task']==':app:minifyReleaseWithR8' and d['native']==[],'ACTUAL_SAME_BUILD')
 refs=set()
 def verify_object(x):
  q=V.file_record(root,x);need(x['path']=='objects/'+x['sha256'],'OBJECT_HASH_PATH');refs.add(x['path']);return q
 lock=verify_object(d['lock']);need(d['lock']['sha256']==LOCK and len(V.lock_coords(lock))==145,'LOCK')
 need(C.fs(verify_object(d['apk']))==apk_sha and C.fs(verify_object(d['mapping']))==map_sha,'APK_MAPPING_SAME_BUILD')
 comps={}
 for c in d['components']:
  V.keys(c,'coordinate variants');cid=V.coord(c['coordinate']);need(cid not in comps and c['variants'],'COMPONENT')
  ids=[V.variant(v) for v in c['variants']];need(len(set(ids))==len(ids) and all(v[0]==cid for v in ids),'GRAPH_VARIANT');comps[cid]=c['variants']
 need(set(comps)==V.lock_coords(lock),'COMPONENT_LOCK_CENSUS')
 seen=set();direct=[];art=[];total=0
 need(type(d['artifacts']) is list and 0<len(d['artifacts'])<=2000,'ARTIFACT_COUNT')
 for i,a in enumerate(d['artifacts']):
  V.keys(a,'coordinate selectionVariant name evidence scope');cid=V.coord(a['coordinate']);v=V.variant(a['selectionVariant'])
  need(cid in comps and v[0]==cid and a['scope']=='resolved-runtime-artifact','ARTIFACT_SCOPE')
  name=V.safe(a['name']);need('/' not in name,'ARTIFACT_BASENAME')
  verify_object(a['evidence']);h=V.hashval(a['evidence']['sha256']);n=V.uint(a['evidence']['size'],1);total+=n;need(total<=2*1024**3,'ARTIFACT_TOTAL')
  k=(cid,v,name,h);need(k not in seen,'ARTIFACT_DUP');seen.add(k)
  matches=[R.mismatch(g,a['selectionVariant']) for g in comps[cid]]
  direct.append({'ordinal':i,'coordinate':cid,'selectionVariant':R.vr(a['selectionVariant']),'artifactName':R.safe_basename(a),'sha256':h,'bytes':n,
    'priorClassifierMatchCount':sum(R.is_match(x) for x in matches),'priorClassifierCandidateDifferences':matches})
  art.append((cid,a['selectionVariant']))
 actual=set()
 for f in (root/'objects').iterdir():
  need(f.is_file() and not f.is_symlink() and V.H.fullmatch(f.name),'OBJECT_ROSTER');actual.add('objects/'+f.name)
 need(actual==refs,'OBJECT_ROSTER')
 r=d['r8Inputs'];V.keys(r,'scope roots declaredRoots absentRoots emptyDirectoryRoots');need(r['scope']=='declared-task-inputs-capture-only' and r['roots'] and V.uint(r['declaredRoots'],1)==len(r['roots'])+V.uint(r['absentRoots'])+V.uint(r['emptyDirectoryRoots']),'R8_INPUT_CENSUS')
 for x in r['roots']:
  V.keys(x,'kind count bytes sha256');need(x['kind'] in ('file','directory'),'R8_ROOT');V.uint(x['count'],1);V.uint(x['bytes']);V.hashval(x['sha256'])
 # This prior heuristic is diagnostic only. Actual graph/direct API evidence and exact baseline determine qualification.
 try:prior={'status':'STRICT_MATCH','matchedVariantCount':len(V.graph_variant_bindings(comps,art))}
 except V.Hold as err:
  reason=str(err);need(re.fullmatch('[A-Z0-9_]{1,100}',reason),'UNKNOWN_PRIOR_CLASSIFIER');prior={'status':'HOLD','reason':reason}
 covered={a['coordinate'] for a in direct}
 return {'schema':'weave-B197-same-build-runtime-artifact-projection-v3','build':expected,'lockSha256':LOCK,'lockedCoordinates':145,'graphComponents':[{'coordinate':c,'selectedGraphVariants':[R.vr(v) for v in comps[c]]} for c in sorted(comps)],
    'directResolvedArtifacts':direct,'directNoFileCoordinates':sorted(set(comps)-covered),'priorGraphArtifactClassifier':prior,
    'rawR8InputRootCommitments':r,'sameInvocationSourceAPKMappingLinked':True,'historicalB196InvocationClaimed':False,'releaseReady':False}
def validate_scope(env,run,control,ref,event):
 need(env.get('GITHUB_REPOSITORY')==C.REPO and env.get('GITHUB_REPOSITORY_ID')=='1335945585' and env.get('GITHUB_REPOSITORY_OWNER_ID')=='292981763' and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1' and env.get('GITHUB_RUN_ID')==run and re.fullmatch(r'[1-9][0-9]*',run) and env.get('GITHUB_SHA')==control and V.G.fullmatch(control) and env.get('GITHUB_REF')==ref==C.BRANCH,'FUTURE_ONE_SHOT_SCOPE')
 need(type(event) is dict and event.get('ref_type')=='branch' and 'refs/heads/'+str(event.get('ref'))==C.BRANCH,'FUTURE_CREATE_EVENT')
def actual_scope(run,control,ref,env=os.environ):
 p=pathlib.Path(env['GITHUB_EVENT_PATH']);need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=1024*1024,'EVENT_FILE')
 event=json.loads(p.read_text('utf-8'),object_pairs_hook=V.pairs);validate_scope(env,run,control,ref,event)
 return event
def scope_preflight():
 env=dict(os.environ);run=env['GITHUB_RUN_ID'];control=env['GITHUB_SHA'];ref=env['GITHUB_REF'];event=actual_scope(run,control,ref,env)
 controls=[
 ({'GITHUB_REPOSITORY':'different/repo'},run,control,ref,event),
 ({'GITHUB_REPOSITORY_ID':'1'},run,control,ref,event),
 ({'GITHUB_REPOSITORY_OWNER_ID':'1'},run,control,ref,event),
 ({'GITHUB_EVENT_NAME':'push'},run,control,ref,event),
 ({'GITHUB_RUN_ATTEMPT':'2'},run,control,ref,event),
 ({'GITHUB_RUN_ID':'1' if run!='1' else '2'},run,control,ref,event),
 ({'GITHUB_SHA':'0'*40 if control!='0'*40 else '1'*40},run,control,ref,event),
 ({'GITHUB_REF':'refs/heads/main'},run,control,ref,event),
 ({'GITHUB_REF':ref+'-extra'},run,control,ref+'-extra',dict(event,ref=event['ref']+'-extra')),
 ({'GITHUB_REF':'refs/heads/qa/b197-release-custody-E-rollback-20261228'},run,control,'refs/heads/qa/b197-release-custody-E-rollback-20261228',dict(event,ref='qa/b197-release-custody-E-rollback-20261228')),
 ({'GITHUB_RUN_ID':'0'},'0',control,ref,event),
 ({'GITHUB_SHA':'invalid'},run,'invalid',ref,event),
 ({},run,control,ref,dict(event,ref_type='tag')),
 ({},run,control,ref,dict(event,ref='main'))]
 for change,r,c,b,e in controls:
  try:validate_scope(dict(env,**change),r,c,b,e)
  except V.Hold:pass
  else:raise V.Hold('SCOPE_NEGATIVE_ACCEPTED')
 print('EXACT ACTUAL SCOPE + 14 NEGATIVE CONTROLS PASS BEFORE BUILD')
def main(src,root,out,baseline,sdk,java,run,control,ref,early_only=False):
 actual_scope(run,control,ref)
 need(C.run(['git','rev-parse','HEAD'],src).decode().strip()==C.C and C.run(['git','rev-parse','HEAD^{tree}'],src).decode().strip()==C.T,'EXACT_B197_TREE')
 need(not C.run(['git','diff','--name-only','HEAD','--'],src).strip(),'TRACKED_SOURCE_MODIFIED')
 need(re.fullmatch('[1-9][0-9]*',run),'RUN_ID')
 need(C.fs(baseline)==BASELINE_PIN,'BASELINE_PIN')
 B=json.loads(baseline.read_text('utf-8'),object_pairs_hook=V.pairs)
 V.keys(B,'schema sourceArtifactId sourceArtifactSha256 fingerprints');need(B['sourceArtifactId']==18018453343 and B['sourceArtifactSha256']=='46be62bd2a6bf0e48dce25c80c0f0fe02f8f64fed2d0a8ecce08a7a816674477','BASELINE_ORIGIN')
 outputs=src/'app/build/outputs'
 apks=list((outputs/'apk/release').glob('*-arm64-v8a-release-unsigned.apk'));need(len(apks)==1,'ARM64_RELEASE_SPLIT')
 apk=apks[0];mapping=outputs/'mapping/release/mapping.txt'
 info=C.inspect_apk(apk,sdk,java);mh=mapping_once(mapping,info['r8MapId']);ms=mh['mappingSha256'];body=mh['mappingBodySHA256'];aps=C.fs(apk)
 raw=V.regular(root,'receipt.pending-native.json',8*1024*1024);raw_bytes=raw.read_bytes();d=json.loads(raw_bytes.decode('utf-8'),object_pairs_hook=V.pairs)
 expected={'commit':C.C,'tree':C.T,'run':run,'attempt':1,'gradle':'9.4.1','agp':'9.2.0','configuration':'releaseRuntimeClasspath','r8Task':':app:minifyReleaseWithR8','r8Executed':True}
 m=project_same_build(root,d,expected,aps,ms)
 out.mkdir(mode=0o700);C.output(out/'same-build-runtime-metadata.json',m)
 legal=R.legal_export(root,d,out/'same-build-observed-runtime-notices.zip')
 if early_only:
  early={'schema':'B197-actual-early-sanitized-projection-v1','rawReceiptSHA256':hashlib.sha256(raw_bytes).hexdigest(),'build':expected,'controlCommit':control,'ref':ref,'apkSha256':aps,'mappingSha256':ms,'mappingBodySHA256':body,'apkInspection':info,'actualDirectNoticeCapture':legal,'actualFreshBaselineReference':B['sourceArtifactSha256'],'priorClassifier':m['priorGraphArtifactClassifier'],'files':{f.name:{'bytes':f.stat().st_size,'sha256':C.fs(f)} for f in sorted(out.iterdir())},'releaseReady':False}
  C.output(out/'early-projection-index.json',early);print('ACTUAL SANITIZED PROJECTION AND NOTICES FROZEN BEFORE COMPARISON',legal['status']);return
 cmp={'classification':'HOLD_NOTICE_CAPTURE','allFingerprintsExact':False}
 if legal['status']=='CAPTURED':
  try:cmp=Q.compare(Q.fingerprints(m,(out/'same-build-observed-runtime-notices.zip').read_bytes()),B['fingerprints'])
  except ValueError as exc:
   code=str(exc);need(re.fullmatch('[A-Z0-9_]{1,100}',code),'UNKNOWN_COMPARISON_ERROR');cmp={'classification':'HOLD_CAPTURED_COMPARISON_FAILED','allFingerprintsExact':False,'reason':code}
 result={'schema':'weave-B197-same-build-provenance-v3','build':expected,'controlCommit':control,'ref':ref,'status':'EVIDENCE_CAPTURED_NOT_RELEASE','apkSha256':aps,'mappingSha256':ms,'mappingBodySHA256':body,'apkInspection':info,'actualFreshBaselineReference':B['sourceArtifactSha256'],'priorClassifier':m['priorGraphArtifactClassifier'],'actualDirectNoticeCapture':legal,'freshBaselineComparator':cmp,'historicalOriginalMappingRecovered':False,'fullNativeDebugSymbolArchiveRecovered':False,'releaseReady':False}
 result['files']={f.name:{'bytes':f.stat().st_size,'sha256':C.fs(f)} for f in sorted(out.iterdir())};C.output(out/'same-build-index.json',result)
 print(result['status'],cmp['classification'],legal['status'])
if __name__=='__main__':
 import sys
 if sys.argv[1:]==['--scope-preflight']:
  scope_preflight();raise SystemExit(0)
 p=argparse.ArgumentParser();p.add_argument('source',type=pathlib.Path);p.add_argument('same_run_objects',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);p.add_argument('baseline',type=pathlib.Path);p.add_argument('sdk',type=pathlib.Path);p.add_argument('java',type=pathlib.Path);p.add_argument('--run',required=True);p.add_argument('--control',required=True);p.add_argument('--ref',required=True);p.add_argument('--early-only',action='store_true');a=p.parse_args()
 main(a.source.resolve(),a.same_run_objects.resolve(),a.output.resolve(),a.baseline.resolve(),a.sdk.resolve(),a.java.resolve(),a.run,a.control,a.ref,a.early_only)
