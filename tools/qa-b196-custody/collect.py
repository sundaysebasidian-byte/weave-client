"""A public-source-only, one-shot CI collection helper. Never signs or uses a device."""
import argparse, collections, gzip, hashlib, io, json, os, pathlib, re, shutil, struct, subprocess, zipfile,zlib
import verify_release as V
C='5da51605951ec7e2be304e7a760a688bb5fe71ff'; T='737925a73f6dbf2def5e14f94fd59c6de336952c'
REPO='sundaysebasidian-byte/weave-client'; BRANCH='refs/heads/qa/b196-release-custody-20261228'
CORE='65a02aab445b9356ba59d5d9e7526dc283744c25e28e00659629d822444842aa'
ASSETS={'lib/arm64-v8a/libclash.so':CORE,'assets/geodata/GeoIP.dat':'1e49d985b16d13f3407d43582af64e0431c76e204a97460e5a8f859537687d13','assets/geodata/GeoSite.dat':'b2c9500f8e3403126a99f47bd9a5bced435c04316823b914bab6d5ee639e8cb7'}
LEGAL_SOURCE=['LICENSE','NOTICE','THIRD_PARTY.md','PRIVACY.md','COPYRIGHT.md','app/gradle.lockfile','core-lock.properties','geodata-lock.properties','app/build.gradle.kts','build.gradle.kts','settings.gradle.kts','gradle.properties','gradle/wrapper/gradle-wrapper.properties']
LEGAL_NAME=re.compile(r'(?:^|/)(?:licen[cs]e|notice|copying|copyright)(?:[._-][A-Za-z0-9_.-]{1,100})?$',re.I)
NATIVE={'lib/arm64-v8a/'+n for n in ['libandroidx.graphics.path.so','libbridge.so','libclash.so','libimage_processing_util_jni.so','libsurface_util_jni.so']}
H=lambda b:hashlib.sha256(b).hexdigest()
def fs(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def run(args,cwd=None,timeout=30):
 r=subprocess.run([str(x) for x in args],cwd=cwd,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=timeout,check=True)
 return r.stdout
def need(ok,code): V.need(ok,code)
def output(path,data): path.write_text(json.dumps(data,sort_keys=True,indent=2)+'\n')
def ident(env):
 need(env.get('GITHUB_REPOSITORY')==REPO and env.get('GITHUB_REF')==BRANCH and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1','ACTIVATION_SCOPE')
 need(env.get('WEAVE_RELEASE_COMMIT')==C and env.get('WEAVE_RELEASE_TREE')==T,'SOURCE_ENV')
 id=env.get('GITHUB_RUN_ID','');control=env.get('GITHUB_SHA','')
 need(re.fullmatch(r'[1-9][0-9]*',id) and V.G.fullmatch(control),'RUN_ID')
 outcome=env.get('WEAVE_ACTUAL_RELEASE_OUTCOME');need(outcome in ('success','failure'),'RELEASE_OUTCOME')
 return {'sourceCommit':C,'sourceTree':T,'workflowCommit':control,'runId':id,'runAttempt':1,'gradleStepOutcome':outcome}
def markers(dex):
 need(len(dex)>=112 and re.fullmatch(rb'dex\n[0-9]{3}\0',dex[:8]),'DEX_HEADER')
 need(struct.unpack_from('<III',dex,32)==(len(dex),112,0x12345678),'DEX_HEADER_SIZE')
 need(dex[12:32]==hashlib.sha1(dex[32:]).digest() and zlib.adler32(dex[12:])&0xffffffff==struct.unpack_from('<I',dex,8)[0],'DEX_HASH')
 n,off=struct.unpack_from('<II',dex,56);need(0<n<=1000000 and off>=112 and off+4*n<=len(dex),'DEX_STRINGS')
 result=[]
 for j in range(n):
  p=struct.unpack_from('<I',dex,off+4*j)[0];need(112<=p<len(dex),'DEX_STRING_OFFSET');u=0
  for k in range(5):
   need(p+k<len(dex),'DEX_ULEB');b=dex[p+k];need(k<4 or b<=15,'DEX_ULEB_OVERFLOW');u|=(b&127)<<(7*k)
   if b<128:break
  else:raise V.Hold('DEX_ULEB_LIMIT')
  a=p+k+1;e=dex.find(b'\0',a);need(e>=a,'DEX_STRING_TERMINATION')
  if dex[a:e].startswith(b'~~R8{'):
   b=dex[a:e];need(len(b)==u and len(b)<2048,'DEX_MARKER_LENGTH');result.append(json.loads(b[4:].decode('ascii'),object_pairs_hook=V.pairs))
 need(len(result)==1,'R8_MARKER_ROSTER');r=result[0]
 need(r.get('backend')=='dex' and r.get('compilation-mode')=='release' and r.get('min-api')==26 and r.get('version')=='9.2.14' and r.get('r8-mode')=='full' and V.H.fullmatch(r.get('pg-map-id','')),'R8_MARKER_SCOPE')
 return r['pg-map-id']
def mapping_match(mapping,id):
 need(mapping.is_file() and not mapping.is_symlink() and 0<mapping.stat().st_size<=128*1024*1024,'MAPPING_SIZE')
 txt=mapping.read_text('utf-8')
 def header(field):return re.findall(r'^# '+field+r': ([^\r\n]+)$',txt,re.M)
 need(header('compiler')==['R8'] and header('compiler_version')==['9.2.14'] and header('pg_map_id')==[id],'MAPPING_MARKER_MISMATCH')
 need(re.search(r'^\S+ -> \S+:$',txt,re.M),'MAPPING_EMPTY')
 # Header id correspondence is additional to direct same-build file hashing;
 # this is not the raw SHA-256 of mapping.txt or a full retrace semantic proof.
 return fs(mapping)
def inspect_apk(apk,sdk,java):
 t=sdk/'build-tools/36.0.0'
 badging=run([t/'aapt2','dump','badging',apk]).decode()
 need(re.search(r"^package: name='io\.weave\.client\.next' versionCode='196' versionName='0\.8\.28'",badging,re.M),'APK_ID')
 need(re.findall(r"^minSdkVersion:'([^']+)'$",badging,re.M)==["26"] and re.findall(r"^targetSdkVersion:'([^']+)'$",badging,re.M)==["36"],'SDK_ID')
 pr=subprocess.run([str(java),'-jar',str(t/'lib/apksigner.jar'),'verify',str(apk)],capture_output=True,text=True,timeout=30)
 need(pr.returncode==1 and 'Missing META-INF/MANIFEST.MF' in pr.stderr,'EXPECTED_UNSIGNED')
 with zipfile.ZipFile(apk) as z:
  rows=z.infolist();ns=[x.filename for x in rows]
  need(0<len(rows)<=4096 and len(set(ns))==len(ns) and sum(x.file_size for x in rows)<=512*1024*1024,'APK_ROSTER')
  need(not any(re.fullmatch(r'META-INF/[^/]+\.(RSA|DSA|EC|SF)',n,re.I) for n in ns),'APK_V1_SIGNER')
  need(z.testzip() is None,'APK_CRC')
  libs={n for n in ns if n.startswith('lib/') and n.endswith('.so')};need(libs==NATIVE,'APK_ABI')
  core_assets={n:H(z.read(n)) for n in ASSETS};need(core_assets==ASSETS,'EXACT_CORE_GEODATA')
  ms=[markers(z.read(n)) for n in ns if re.fullmatch(r'classes(?:\d+)?\.dex',n)];need(ms and len(set(ms))==1,'R8_MULTIDEX_ID')
  legal={n:H(z.read(n)) for n in ns if n.startswith(('assets/licenses/','META-INF/')) and LEGAL_NAME.search(n)}
  return {'r8MapId':ms[0],'dexFiles':len(ms),'entryCount':len(ns),'coreAndGeoData':core_assets,'nativeHashes':{n:H(z.read(n)) for n in sorted(libs)},'packagedLegalHashes':legal}
def capture_graph(p,build,apk,mapping):
 d=json.loads((p/'receipt.pending-native.json').read_text('utf-8'),object_pairs_hook=V.pairs)
 V.keys(d,'schema build lock apk mapping components artifacts r8Inputs native')
 need(d['schema']=='weave-release-provenance-v2' and d['native']==[],'GRAPH_SCHEMA')
 expected={'commit':C,'tree':T,'run':build['runId'],'attempt':1,'gradle':'9.4.1','agp':'9.2.0','configuration':'releaseRuntimeClasspath','r8Task':':app:minifyReleaseWithR8','r8Executed':True}
 need(d['build']==expected,'GRAPH_BUILD_BINDING')
 lock=V.lock_coords(V.file_record(p,d['lock']))
 need(len(lock)==145,'RUNTIME_LOCK_EXPECTED')
 need(fs(apk)==fs(V.file_record(p,d['apk'])) and fs(mapping)==fs(V.file_record(p,d['mapping'])),'GRAPH_ARTIFACT_BINDING')
 comps={}
 for c in d['components']:
  V.keys(c,'coordinate variants');cid=V.coord(c['coordinate']);need(cid not in comps and c['variants'],'GRAPH_COMPONENT')
  ids=[V.variant(x) for x in c['variants']];need(len(set(ids))==len(ids) and all(v[0]==cid for v in ids),'GRAPH_VARIANT')
  comps[cid]=c['variants']
 need(set(comps)==lock,'GRAPH_LOCK_CENSUS')
 arts=[];seen=set()
 for a in d['artifacts']:
  V.keys(a,'coordinate selectionVariant name evidence scope');cid=V.coord(a['coordinate']);variant=V.variant(a['selectionVariant'])
  need(cid in comps and variant[0]==cid and a['scope']=='resolved-runtime-artifact','GRAPH_ARTIFACT')
  name=V.safe(a['name']);need('/' not in name,'GRAPH_ARTIFACT_NAME')
  f=V.file_record(p,a['evidence'])
  key=(cid,variant,name,a['evidence']['sha256']);need(key not in seen,'GRAPH_ARTIFACT_DUP');seen.add(key)
  arts.append((cid,a['selectionVariant']))
 V.graph_variant_bindings(comps,arts)
 r=d['r8Inputs'];V.keys(r,'scope roots declaredRoots absentRoots emptyDirectoryRoots')
 need(r['scope']=='declared-task-inputs-capture-only' and r['roots'] and V.uint(r['declaredRoots'],1)==len(r['roots'])+V.uint(r['absentRoots'])+V.uint(r['emptyDirectoryRoots']),'GRAPH_R8_CENSUS')
 for x in r['roots']:
  V.keys(x,'kind count bytes sha256');need(x['kind'] in ('file','directory'),'GRAPH_R8_INPUT');V.uint(x['count'],1);V.uint(x['bytes']);V.hashval(x['sha256'])
 return d
def legal_members(z):
 seen=set();out=[]
 for i in z.infolist():
  n=i.filename
  if not LEGAL_NAME.search(n):continue
  need(n not in seen and not n.startswith('/') and '..' not in n.split('/') and '\\' not in n and i.file_size<=1024*1024 and not i.is_dir(),'LEGAL_MEMBER')
  seen.add(n);out.append((n,z.read(i)))
 return out
def legal_archive(p,d,dst):
 records=[];total=0
 with zipfile.ZipFile(dst,'w',compression=zipfile.ZIP_DEFLATED) as o:
  for idx,a in enumerate(d['artifacts']):
   f=V.file_record(p,a['evidence']);docs=[]
   if zipfile.is_zipfile(f):
    with zipfile.ZipFile(f) as z:
     docs.extend(legal_members(z))
     if 'classes.jar' in z.namelist():
      i=z.getinfo('classes.jar');need(i.file_size<=128*1024*1024,'NESTED_JAR_LIMIT')
      with zipfile.ZipFile(io.BytesIO(z.read(i))) as j:docs.extend(('classes.jar/'+n,b) for n,b in legal_members(j))
   files=[]
   for j,(name,b) in enumerate(docs):
    total+=len(b);need(total<=32*1024*1024,'LEGAL_TOTAL_LIMIT')
    path=f'notice/{idx:03d}/{j:03d}.txt';o.writestr(path,b);files.append({'originalName':name,'evidence':path,'sha256':H(b),'bytes':len(b)})
   records.append({'coordinate':a['coordinate'],'artifactName':a['name'],'artifactSHA256':a['evidence']['sha256'],'embeddedLegal':files})
  o.writestr('index.json',json.dumps(records,sort_keys=True,indent=2)+'\n')
 return {'artifacts':len(records),'withEmbeddedLegal':sum(bool(a['embeddedLegal']) for a in records),'observedEmbeddedNotices':sum(len(a['embeddedLegal']) for a in records),'legalCoverageClaimedComplete':False}
def collect(src,out):
 build=ident(os.environ)
 need(run(['git','rev-parse','HEAD'],src).decode().strip()==C and run(['git','rev-parse','HEAD^{tree}'],src).decode().strip()==T,'ACTUAL_SOURCE_TREE')
 need(not run(['git','diff','--name-only','HEAD','--'],src).strip(),'TRACKED_SOURCE_MODIFIED')
 out.mkdir(mode=0o700)
 outputs=src/'app/build/outputs'
 apks=list((outputs/'apk/release').glob('*-arm64-v8a-release-unsigned.apk'));need(len(apks)==1,'EXACT_UNSIGNED_APK_COUNT')
 apk=apks[0];mapping=outputs/'mapping/release/mapping.txt'
 info=inspect_apk(apk,pathlib.Path(os.environ['ANDROID_HOME']),pathlib.Path(os.environ['JAVA_HOME'])/'bin/java')
 mapping_match(mapping,info['r8MapId'])
 shutil.copyfile(apk,out/'unsigned-arm64.apk');shutil.copyfile(mapping,out/'mapping.txt')
 # Source archive made from immutable Git object, never caches/private files.
 with (out/'weave-source.tar.gz').open('xb') as f,gzip.GzipFile(filename='',mode='wb',fileobj=f,mtime=0,compresslevel=6) as g:
  p=subprocess.Popen(['git','archive','--format=tar','--prefix=weave-client/',C],cwd=src,stdout=subprocess.PIPE)
  try:shutil.copyfileobj(p.stdout,g,1024*1024);need(p.wait(timeout=60)==0,'SOURCE_ARCHIVE')
  finally:
   if p.poll() is None:p.kill();p.wait()
 with zipfile.ZipFile(out/'exact-source-notice-and-locks.zip','w',compression=zipfile.ZIP_DEFLATED) as z:
  for name in LEGAL_SOURCE:
   data=run(['git','show',C+':'+name],src);z.writestr(name,data)
 reason=None;status='HOLD_PARTIAL_ORIGINALS_PRESERVED';license_scope=None
 p=outputs/'weave-provenance'
 try:
  need(build['gradleStepOutcome']=='success','GRADLE_STEP_FAILED')
  d=capture_graph(p,build,apk,mapping)
  # Never upload raw resolved JAR/AARs, raw logs, unreviewed symbol companions or any signing materials.
  output(out/'runtime-variant-provenance.json',d)
  license_scope=legal_archive(p,d,out/'observed-runtime-legal.zip')
  status='SINGLE_BUILD_RECEIPT_CAPTURED'
 except (ValueError,OSError,KeyError,TypeError,RuntimeError,zipfile.BadZipFile,struct.error) as exc:
  reason=str(exc) if isinstance(exc,V.Hold) else type(exc).__name__
  # Only known fixed-schema controlled HOLD reason; no raw stderr/path/properties.
  need(re.fullmatch(r'[A-Za-z0-9_]{1,100}',reason),'UNKNOWN_HOLD_REASON')
  for n in ['runtime-variant-provenance.json','observed-runtime-legal.zip']:
   if (out/n).exists():(out/n).unlink()
 receipt={'schema':'b196-new-unsigned-custody-v1','build':build,'captureStatus':status,'holdReason':reason,
          'apk':info,'licenseCapture':license_scope,'sourceCorrespondence':'exact Git archive; verified Go dependency bundle must be linked privately after core comparison',
          'originalB196MappingRecovered':False,'nativeFullDebugSymbolsRecovered':False,'newNativeAcceptanceRequired':True,'legacySignedAPKOrKeyPresent':False,'releaseReady':False}
 receipt['files']={x.name:{'bytes':x.stat().st_size,'sha256':fs(x)} for x in sorted(out.iterdir())}
 output(out/'build-custody.json',receipt);print(status)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('source',type=pathlib.Path);p.add_argument('new_output',type=pathlib.Path)
 a=p.parse_args();collect(a.source.resolve(),a.new_output.resolve())
