#!/usr/bin/env python3
"""Same-invocation public-metadata rescue before optional classifier; no raw Maven binaries exported."""
import argparse,collections,hashlib,json,pathlib,re,shutil
import collect as C,verify_release as V,capture_same_build_v3 as CAP,compare_capture_v3 as Q
ALLOW_SHA='dd8390832aa34f17c86fd72d6c294605ee5a328a257d2b4a230ac6c537f3015b'
def need(ok,code):V.need(ok,code)
def h(s):return hashlib.sha256(s.encode('utf-8')).hexdigest()
def sha_bytes(b):return hashlib.sha256(b).hexdigest()
def read(p,limit=8*1024*1024):
 need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=limit,'RAW_INPUT_FILE')
 b=p.read_bytes();need(len(b)==p.stat().st_size,'RAW_SIZE');return b,json.loads(b.decode('utf-8'),object_pairs_hook=V.pairs)
def expected_build(run):
 return {'commit':C.C,'tree':C.T,'run':run,'attempt':1,'gradle':'9.4.1','agp':'9.2.0','configuration':'releaseRuntimeClasspath','r8Task':':app:minifyReleaseWithR8','r8Executed':True}
def metadata_atom(s):
 need(type(s) is str and re.fullmatch(r'[A-Za-z0-9_.+(),= -]{1,250}',s) and not re.search(r'password|secret|token|credential|bearer|apikey|privatekey|runnerhome|account',s,re.I),'RAW_METADATA_ATOM')
 return s
def allowlist(p):
 raw,a=read(p);need(sha_bytes(raw)==ALLOW_SHA and a['schema']=='B197-prior-public-build-raw-metadata-hash-allowlist-v1' and a['actualSourceArtifactId']==18023585930 and a['actualMetadataSHA256']=='3625758d0f1d5b4d9c619e9ea30053162777ef129bdfca99f432abe59b54ce3b','ALLOWLIST_ORIGIN')
 V.keys(a,'schema actualSourceArtifactId actualSourceArtifactSHA256 actualMetadataSHA256 coordinates attributeHashPairs capabilitySHA256 artifactBasenameSHA256')
 coords=set(a['coordinates']);attrs={tuple(x) for x in a['attributeHashPairs']};caps=set(a['capabilitySHA256']);names=set(a['artifactBasenameSHA256'])
 need(len(coords)==145 and len(attrs)==16 and len(caps)==145 and len(names)==105,'ALLOWLIST_CENSUS')
 return coords,attrs,caps,names
def guard_variant(v,allowed,depth=0):
 V.variant(v);coords,attrs,caps,_=allowed;need(depth<=12 and v['owner'] in coords,'RAW_VARIANT_OWNER')
 for k,x in v['attributes'].items():metadata_atom(k);metadata_atom(x);need((h(k),h(x)) in attrs,'RAW_ATTRIBUTE_NOT_KNOWN_PUBLIC_HASH')
 for c in v['capabilities']:
  for k,x in c.items():
   if x is not None:metadata_atom(x)
  cap_hash=h(json.dumps(c,sort_keys=True,separators=(',',':')));need(cap_hash in caps,'RAW_CAPABILITY_NOT_KNOWN_PUBLIC_HASH')
 if v['externalVariant'] is not None:guard_variant(v['externalVariant'],allowed,depth+1)
def inspect(root,d,expected,allowed,rawrescue,lock_sha=CAP.LOCK):
 V.keys(d,'schema build lock apk mapping components artifacts r8Inputs native')
 need(d['schema']=='weave-release-provenance-v2' and d['build']==expected and d['native']==[],'RAW_MANIFEST_BUILD')
 coords,attrs,caps,names=allowed
 roles=collections.defaultdict(set);coords_by=collections.defaultdict(set);records={}
 def obj(rec,role,coordinate=None):
  p=V.file_record(root,rec);need(rec['path']=='objects/'+rec['sha256'],'RAW_CONTENT_ADDRESS')
  z=rec['sha256'];old=records.setdefault(z,rec);need(old==rec,'RAW_OBJECT_ALIAS');roles[z].add(role)
  if coordinate:coords_by[z].add(coordinate)
  return p
 lock=obj(d['lock'],'lock');need(d['lock']['sha256']==lock_sha and V.lock_coords(lock)==coords,'RAW_LOCK')
 obj(d['apk'],'application-unsigned-apk');obj(d['mapping'],'application-r8-mapping')
 for n,k in [('unsigned-arm64.apk','apk'),('mapping.txt','mapping')]:
  f=rawrescue/n;need(f.is_file() and not f.is_symlink() and f.stat().st_size==d[k]['size'] and C.fs(f)==d[k]['sha256'],'RAW_APK_MAPPING_LINK')
 seen=set()
 for c in d['components']:
  V.keys(c,'coordinate variants');q=V.coord(c['coordinate']);need(q in coords and q not in seen and type(c['variants']) is list and c['variants'],'RAW_COMPONENT');seen.add(q)
  for v in c['variants']:guard_variant(v,allowed);need(v['owner']==q,'RAW_GRAPH_OWNER')
 need(seen==coords,'RAW_GRAPH_CENSUS')
 need(type(d['artifacts']) is list and 0<len(d['artifacts'])<=2000,'RAW_ARTIFACT_COUNT')
 for a in d['artifacts']:
  V.keys(a,'coordinate selectionVariant name evidence scope');c=V.coord(a['coordinate']);guard_variant(a['selectionVariant'],allowed);need(c in coords and a['selectionVariant']['owner']==c and a['scope']=='resolved-runtime-artifact','RAW_ARTIFACT_SCOPE')
  metadata_atom(a['name']);need(h(a['name']) in names,'RAW_ARTIFACT_BASENAME_NOT_KNOWN_PUBLIC_HASH');obj(a['evidence'],'locked-maven-runtime-object',c)
 r=d['r8Inputs'];V.keys(r,'scope roots declaredRoots absentRoots emptyDirectoryRoots');need(r['scope']=='declared-task-inputs-capture-only' and type(r['roots']) is list and r['roots'] and V.uint(r['declaredRoots'],1)==len(r['roots'])+V.uint(r['absentRoots'])+V.uint(r['emptyDirectoryRoots']),'RAW_R8_CENSUS')
 for x in r['roots']:
  V.keys(x,'kind count bytes sha256');need(x['kind'] in ('file','directory'),'RAW_R8_KIND');V.uint(x['count'],1);V.uint(x['bytes']);V.hashval(x['sha256'])
 od=root/'objects';need(od.is_dir() and not od.is_symlink(),'RAW_OBJECT_DIRECTORY');actual={}
 for p in od.iterdir():need(p.is_file() and not p.is_symlink() and V.H.fullmatch(p.name),'RAW_OBJECT_FILE');actual[p.name]=p.stat().st_size
 need(actual=={k:v['size'] for k,v in records.items()} and sum(actual.values())<=2*1024**3,'RAW_OBJECT_COMPLETE_ROSTER')
 return {'schema':'B197-actual-raw-object-index-v1','build':expected,'objectCount':len(records),'objects':{k:{'sha256':k,'bytes':v['size'],'roles':sorted(roles[k]),'coordinates':sorted(coords_by[k])} for k,v in sorted(records.items())},'uploadedObjectBodies':False,'replayLimitation':'Exact original metadata and object digests retained. A transformed runtime binary may not be individually re-downloadable; never substitute a different hash.'}
def freeze(root,rawrescue,out,allow,run,control,ref):
 CAP.actual_scope(run,control,ref);expected=expected_build(run);allowed=allowlist(allow)
 raw,d=read(root/'receipt.pending-native.json');_,rescue=read(rawrescue/'raw-rescue.json')
 need(rescue['sourceCommit']==C.C and rescue['sourceTree']==C.T and rescue['runId']==run and rescue['workflowCommit']==control and rescue['runAttempt']==1 and rescue['releaseReady'] is False and set(rescue['files'])=={'unsigned-arm64.apk','mapping.txt'},'RAW_RESCUE_IDENTITY')
 for n,k in [('unsigned-arm64.apk','apk'),('mapping.txt','mapping')]:need(rescue['files'][n]=={'bytes':d[k]['size'],'sha256':d[k]['sha256']},'RAW_RESCUE_SAME_BUILD')
 idx=inspect(root,d,expected,allowed,rawrescue)
 need(not out.exists(),'RAW_RESCUE_EXISTS');out.mkdir(mode=0o700)
 # Exact original raw JSON copied only after schema/privacy/object checks. NO binary object copies.
 (out/'receipt.pending-native.json').write_bytes(raw);C.output(out/'raw-object-index.json',idx)
 receipt={'schema':'B197-raw-projection-rescue-v1','build':expected,'controlCommit':control,'ref':ref,'actualRawReceiptSHA256':sha_bytes(raw),'apkSha256':d['apk']['sha256'],'mappingSha256':d['mapping']['sha256'],'lockSha256':d['lock']['sha256'],'rawObjectCount':idx['objectCount'],'files':{p.name:{'bytes':p.stat().st_size,'sha256':C.fs(p)} for p in sorted(out.iterdir())},'uploadedObjectBodies':False,'releaseReady':False}
 C.output(out/'raw-projection-rescue.json',receipt);print('RAW SAME-BUILD RECEIPT + ALL OBJECT PINS FROZEN; NO RAW BINARY EXPORT')
def final(early,rawdir,baseline,out,run,control,ref):
 CAP.actual_scope(run,control,ref);expected=expected_build(run)
 _,r=read(rawdir/'raw-projection-rescue.json');_,e=read(early/'early-projection-index.json')
 need(r['schema']=='B197-raw-projection-rescue-v1' and e['schema']=='B197-actual-early-sanitized-projection-v1' and r['build']==e['build']==expected and r['controlCommit']==e['controlCommit']==control and r['ref']==e['ref']==ref and r['releaseReady'] is e['releaseReady'] is False and r['uploadedObjectBodies'] is False,'EARLY_BOUND')
 for d,index,exclude in [(rawdir,r,'raw-projection-rescue.json'),(early,e,'early-projection-index.json')]:
  need(set(index['files'])=={p.name for p in d.iterdir() if p.name!=exclude},'FROZEN_EARLY_ROSTER')
  for n,x in index['files'].items():p=d/n;need(p.is_file() and not p.is_symlink() and x=={'bytes':p.stat().st_size,'sha256':C.fs(p)},'FROZEN_EARLY_PIN')
 need(set(r['files'])=={'receipt.pending-native.json','raw-object-index.json'},'RAW_EXPORT_LIMIT')
 raw,d=read(rawdir/'receipt.pending-native.json');need(sha_bytes(raw)==r['actualRawReceiptSHA256']==e['rawReceiptSHA256'] and d['build']==expected and r['apkSha256']==e['apkSha256']==d['apk']['sha256'] and r['mappingSha256']==e['mappingSha256']==d['mapping']['sha256'],'EARLY_APK_MAP')
 _,m=read(early/'same-build-runtime-metadata.json');need(m['build']==expected and m['sameInvocationSourceAPKMappingLinked'] is True,'EARLY_METADATA')
 braw,B=read(baseline);need(sha_bytes(braw)==CAP.BASELINE_PIN and B['sourceArtifactId']==18018453343 and e['actualFreshBaselineReference']==B['sourceArtifactSha256'],'BASELINE_PIN')
 legal=e['actualDirectNoticeCapture'];need(set(e['files'])==({'same-build-runtime-metadata.json','same-build-observed-runtime-notices.zip'} if legal['status']=='CAPTURED' else {'same-build-runtime-metadata.json'}),'EARLY_EXPORT_LIMIT')
 cmp={'classification':'HOLD_NOTICE_CAPTURE','allFingerprintsExact':False}
 if legal['status']=='CAPTURED':
  try:cmp=Q.compare(Q.fingerprints(m,(early/'same-build-observed-runtime-notices.zip').read_bytes()),B['fingerprints'])
  except ValueError as exc:
   code=str(exc);need(re.fullmatch('[A-Z0-9_]{1,100}',code),'UNKNOWN_COMPARISON_ERROR');cmp={'classification':'HOLD_CAPTURED_COMPARISON_FAILED','allFingerprintsExact':False,'reason':code}
 need(not out.exists(),'FINAL_PROJECTION_EXISTS');out.mkdir(mode=0o700)
 for n in e['files']:shutil.copyfile(early/n,out/n);need(C.fs(out/n)==e['files'][n]['sha256'],'FINAL_FROM_EARLY')
 index={'schema':'weave-B197-same-build-provenance-v3','build':expected,'controlCommit':control,'ref':ref,'status':'EVIDENCE_CAPTURED_NOT_RELEASE','apkSha256':e['apkSha256'],'mappingSha256':e['mappingSha256'],'mappingBodySHA256':e['mappingBodySHA256'],'apkInspection':e['apkInspection'],'actualFreshBaselineReference':B['sourceArtifactSha256'],'priorClassifier':e['priorClassifier'],'actualDirectNoticeCapture':legal,'freshBaselineComparator':cmp,'historicalOriginalMappingRecovered':False,'fullNativeDebugSymbolArchiveRecovered':False,'releaseReady':False}
 index['files']={f.name:{'bytes':f.stat().st_size,'sha256':C.fs(f)} for f in sorted(out.iterdir())};C.output(out/'same-build-index.json',index);print(index['status'],cmp['classification'],legal['status'])
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('action',choices=['freeze','final']);p.add_argument('first',type=pathlib.Path);p.add_argument('second',type=pathlib.Path);p.add_argument('third',type=pathlib.Path);p.add_argument('fourth',type=pathlib.Path);p.add_argument('--run',required=True);p.add_argument('--control',required=True);p.add_argument('--ref',required=True);a=p.parse_args();(freeze if a.action=='freeze' else final)(a.first,a.second,a.third,a.fourth,a.run,a.control,a.ref)
