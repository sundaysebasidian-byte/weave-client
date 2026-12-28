"""A public-source-only, one-shot CI collection helper. Never signs or uses a device."""
import argparse, collections, gzip, hashlib, io, json, os, pathlib, re, shutil, struct, subprocess, zipfile,zlib
import verify_release as V
C='94e5c989bd911ab98a43f49c32001eb86025e524'; T='d5fa91535a08277a1db6e22a3ed71c34e2813536'
REPO='sundaysebasidian-byte/weave-client'; BRANCH='refs/heads/qa/b197-rank-small-fallback-release-custody-20261228'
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
 need(re.search(r"^package: name='io\.weave\.client\.next' versionCode='197' versionName='0\.8\.29'",badging,re.M),'APK_ID')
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
