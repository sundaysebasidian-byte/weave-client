#!/usr/bin/env python3
"""Fresh direct Gradle runtime resolution; never a historic R8 proof or release gate."""
import argparse,collections,hashlib,json,os,pathlib,re,stat,zipfile
import verify_release as V
import collect as C
H=lambda b:hashlib.sha256(b).hexdigest()
def need(x,c):V.need(x,c)
def stable(x):return H(json.dumps(x,sort_keys=True,separators=(',',':')).encode())
LOCK_SHA='02447b131b132f5f25bf0dcdce51dc34fee3eb5cd8e4ee33cb2d747fed6a0c3a'
BRANCH='refs/heads/qa/b196-resolve-only-20261228'
# Public enum values only. Unknown values/keys remain hashes, never echoed.
PUB={'artifactType':{'aar','jar','pom','android-classes','android-classes-jar','android-manifest','android-res','android-assets','android-jni','android-classes-directory','android-symbol-with-package-name','android-processed-jar'},
 'org.gradle.category':{'library','platform','enforced-platform','documentation','verification'},
 'org.gradle.usage':{'java-api','java-runtime','kotlin-api','kotlin-runtime','native-link','native-runtime'},
 'org.gradle.libraryelements':{'jar','classes','resources','classes+resources','aar'},
 'org.gradle.dependency.bundling':{'external','embedded','shadowed'},
 'org.gradle.jvm.environment':{'standard-jvm','android'},
 'org.jetbrains.kotlin.platform.type':{'androidJvm','jvm','common','native','js','wasm'},
 'com.android.build.api.attributes.BuildTypeAttr':{'release','debug'}}
def attrs_redact(attrs):
 out=[]
 for k,v in sorted(attrs.items()):
  a={'keySha256':H(k.encode()),'valueSha256':H(v.encode())}
  if k in PUB:
   a['publicKey']=k
   if v in PUB[k]:a['publicValue']=v
  out.append(a)
 return out
def vr(v):
 V.variant(v)
 return {'idSha256':stable(v),'owner':v['owner'],'displayNameSha256':v['displayNameSha256'],'attributes':attrs_redact(v['attributes']),
 'capabilitySha256':sorted(stable(c) for c in v['capabilities']),'capabilityCount':len(v['capabilities']),
 'externalVariant':vr(v['externalVariant']) if v['externalVariant'] is not None else None}
def safe_basename(a):
 name=a['name'];coord=a['coordinate'].split(':');prefix=coord[1]+'-'+coord[2]
 public_name=name if re.fullmatch(re.escape(prefix)+r'\.(?:jar|aar|pom|module)',name) else None
 return {'sha256':H(name.encode()),'publicMavenBasename':public_name}
def mismatch(g,a):
 ga=g['attributes'];aa=a['attributes'].copy()
 # Reproduce prior rule exactly; do not widen matching.
 if 'artifactType' not in ga:aa.pop('artifactType',None)
 keys=set(ga)|set(aa)
 return {'graphVariantSha256':stable(g),'ownerEqual':g['owner']==a['owner'],'noExternalLinks':g['externalVariant'] is None and a['externalVariant'] is None,
 'capabilitiesEqual':{V.cap(c) for c in g['capabilities']}=={V.cap(c) for c in a['capabilities']},
 'differentAttributeKeySha256':sorted(H(k.encode()) for k in keys if ga.get(k)!=aa.get(k))}
def is_match(x):return x['ownerEqual'] and x['noExternalLinks'] and x['capabilitiesEqual'] and not x['differentAttributeKeySha256']
def snapshot(p,d,expected,lock_count=145,lock_sha=LOCK_SHA):
 V.keys(d,'schema build lock components artifacts')
 need(d['schema']=='weave-b196-fresh-runtime-resolution-v1' and d['build']==expected,'FRESH_RESOLUTION_BINDING')
 need(d['build']['r8Executed'] is False and d['build']['historicalBuildClaimed'] is False,'FALSE_HISTORIC_CLAIM')
 lock_path=V.file_record(p,d['lock']);lock=V.lock_coords(lock_path)
 need(len(lock)==lock_count and d['lock']['sha256']==lock_sha and d['lock']['path']=='objects/'+lock_sha,'EXACT_RUNTIME_LOCK')
 comps={}
 need(type(d['components']) is list and len(d['components'])==lock_count,'GRAPH_COMPONENT_COUNT')
 for c in d['components']:
  V.keys(c,'coordinate variants');cid=V.coord(c['coordinate']);need(cid not in comps and type(c['variants']) is list and 0<len(c['variants'])<=64,'GRAPH_COMPONENT')
  ids=[V.variant(x) for x in c['variants']];need(len(set(ids))==len(ids) and all(v[0]==cid for v in ids),'GRAPH_VARIANT')
  comps[cid]=c['variants']
 need(set(comps)==lock,'GRAPH_LOCK_CENSUS')
 need(type(d['artifacts']) is list and 0<len(d['artifacts'])<=2000,'ARTIFACT_COUNT')
 seen=set();arts=[];direct=[];refs={'objects/'+lock_sha};total=0
 for i,a in enumerate(d['artifacts']):
  V.keys(a,'coordinate selectionVariant name evidence scope');cid=V.coord(a['coordinate']);identity=V.variant(a['selectionVariant'])
  need(cid in comps and identity[0]==cid and a['scope']=='resolved-runtime-artifact','GRAPH_ARTIFACT')
  name=V.safe(a['name']);need('/' not in name,'GRAPH_ARTIFACT_NAME')
  f=V.file_record(p,a['evidence']);h=V.hashval(a['evidence']['sha256']);size=V.uint(a['evidence']['size'],1)
  need(a['evidence']['path']=='objects/'+h,'OBJECT_PATH_BINDING')
  key=(cid,identity,name,h);need(key not in seen,'GRAPH_ARTIFACT_DUP');seen.add(key);refs.add(a['evidence']['path']);total+=size
  need(total<=2*1024*1024*1024,'DIRECT_ARTIFACT_TOTAL_LIMIT')
  variant=a['selectionVariant'];diagnostics=[mismatch(g,variant) for g in comps[cid]];count=sum(is_match(x) for x in diagnostics)
  direct.append({'ordinal':i,'coordinate':cid,'selectionVariant':vr(variant),'artifactName':safe_basename(a),'sha256':h,'bytes':size,
      'priorClassifierMatchCount':count,'priorClassifierCandidateDifferences':diagnostics})
  arts.append((cid,variant))
 actual=set()
 for f in (p/'objects').iterdir():
  need(not f.is_symlink() and f.is_file() and V.H.fullmatch(f.name),'UNEXPECTED_RAW_OBJECT')
  actual.add('objects/'+f.name)
 need(actual==refs,'OBJECT_ROSTER')
 try:
  bound=V.graph_variant_bindings(comps,arts);classification={'status':'STRICT_MATCH','matchedVariantCount':len(bound)}
 except V.Hold as err:
  reason=str(err);need(re.fullmatch(r'[A-Z0-9_]{1,100}',reason),'UNKNOWN_CLASSIFIER_ERROR');classification={'status':'HOLD','reason':reason}
 coverage=collections.Counter(a['coordinate'] for a in d['artifacts'])
 return {'schema':'weave-b196-fresh-resolution-public-safe-metadata-v1','build':expected,'lockSha256':lock_sha,'lockedCoordinates':lock_count,
    'graphComponents':[{'coordinate':cid,'selectedGraphVariants':[vr(v) for v in comps[cid]]} for cid in sorted(comps)],
    'directResolvedArtifacts':direct,'directCoverageCoordinates':len(coverage),'directNoFileCoordinates':sorted(set(comps)-set(coverage)),
    'priorGraphArtifactClassifier':classification,'actualSelectionApi':'configuration.incoming.artifacts (default; no variant reselection)',
    'sameHistoricalInvocationClaimed':False,'releaseReady':False}
def legal_export(p,d,out):
 # Name in exported notice index is the digest of the diagnostic basename, not the untrusted text.
 sanitized={'artifacts':[{**a,'name':'basename-sha256-'+H(a['name'].encode())} for a in d['artifacts']]}
 try:
  return {'status':'CAPTURED',**C.legal_archive(p,sanitized,out)}
 except (ValueError,OSError,KeyError,TypeError,RuntimeError,zipfile.BadZipFile) as e:
  if out.exists():out.unlink()
  reason=str(e) if isinstance(e,V.Hold) else type(e).__name__
  need(re.fullmatch(r'[A-Za-z0-9_]{1,100}',reason),'UNKNOWN_LEGAL_ERROR')
  return {'status':'HOLD','reason':reason}
def main(src,p,out):
 env=os.environ
 need(env.get('GITHUB_REPOSITORY')==C.REPO and env.get('GITHUB_REF')==BRANCH and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1','ACTIVATION_SCOPE')
 need(C.run(['git','rev-parse','HEAD'],src).decode().strip()==C.C and C.run(['git','rev-parse','HEAD^{tree}'],src).decode().strip()==C.T,'EXACT_SOURCE')
 need(not C.run(['git','diff','--name-only','HEAD','--'],src).strip(),'TRACKED_SOURCE_MODIFIED')
 run=env.get('GITHUB_RUN_ID','');control=env.get('GITHUB_SHA','');need(re.fullmatch('[1-9][0-9]*',run) and V.G.fullmatch(control),'RUN_ID')
 expected={'commit':C.C,'tree':C.T,'run':run,'attempt':1,'control':control,'gradle':'9.4.1','agp':'9.2.0','configuration':'releaseRuntimeClasspath','sourceApi':'configuration.incoming.artifacts','r8Executed':False,'historicalBuildClaimed':False}
 raw=V.regular(p,'receipt.pending-fresh-resolution.json',8*1024*1024)
 d=json.loads(raw.read_text('utf-8'),object_pairs_hook=V.pairs)
 metadata=snapshot(p,d,expected)
 out.mkdir(mode=0o700)
 C.output(out/'fresh-runtime-artifact-metadata.json',metadata)
 pins={}
 with zipfile.ZipFile(out/'exact-source-notice-lock-inputs.zip','w',zipfile.ZIP_DEFLATED) as z:
  for n in C.LEGAL_SOURCE:
   b=C.run(['git','show',C.C+':'+n],src);need((src/n).read_bytes()==b,'CHECKOUT_INPUT_BYTES');z.writestr(n,b);pins[n]=H(b)
 need(pins['app/gradle.lockfile']==LOCK_SHA,'EXACT_LOCK_SOURCE')
 legal=legal_export(p,d,out/'fresh-observed-runtime-notices.zip')
 result={'schema':'weave-b196-fresh-runtime-resolution-diagnostic-v1','build':expected,'status':'DIAGNOSTIC_CAPTURED','classifier':metadata['priorGraphArtifactClassifier'],'freshNoticeCapture':legal,
   'sourceInputs':pins,'directArtifactCount':len(metadata['directResolvedArtifacts']),'selectedGraphComponents':len(metadata['graphComponents']),
   'historicArtifactEquivalenceClaimed':False,'nativeExecutionClaimed':False,'releaseReady':False}
 result['files']={f.name:{'bytes':f.stat().st_size,'sha256':C.fs(f)} for f in sorted(out.iterdir())}
 C.output(out/'diagnostic-index.json',result)
 print(result['status'],result['classifier']['status'],result['freshNoticeCapture']['status'])
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('source',type=pathlib.Path);p.add_argument('resolution',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);a=p.parse_args()
 main(a.source.resolve(),a.resolution.resolve(),a.output.resolve())
