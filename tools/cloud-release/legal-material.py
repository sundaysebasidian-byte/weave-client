#!/usr/bin/env python3
"""Public legal-only corresponding-source material. Exact fixed prior retained
inventory with current unchanged locked/runtime inputs. No APK, key, auth
exchange, test or release. Actual final authorization remains separate.
"""
import copy,datetime,gzip,hashlib,importlib.util,json,os,re,shutil,subprocess,sys,tarfile,time,urllib.error,urllib.parse,urllib.request,uuid,zipfile
from pathlib import Path,PurePosixPath
P=Path(__file__).resolve().parent
s=importlib.util.spec_from_file_location('M',P/'manifest.py');M=importlib.util.module_from_spec(s);s.loader.exec_module(M);need=M.need
BASELINE=P/'legal-retained-baseline.json';OLD_CODE=204;OLD_HEAD='e8140fd5e4285b15191a8ca4e6da7b4b917c0a4b';OLD_TREE='c021b1527611b4fa94bdeb1fb477cddde694c2d4';OLD_TAG=M.tag(204)
CONTEXT={'COPYRIGHT.md','LICENSE','NOTICE','THIRD_PARTY.md','app/build.gradle.kts','app/gradle.lockfile','build.gradle.kts','core-lock.properties','core-patches/cmfa-weave-runtime.patch','core-patches/mihomo-weave-share.patch','geodata-lock.properties','gradle.properties','gradle/wrapper/gradle-wrapper.jar','gradle/wrapper/gradle-wrapper.properties','gradlew','gradlew.bat','settings.gradle.kts'}
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**kw):return None
def baseline():
 v=M.j(BASELINE.read_bytes());need(v['schema']=='weave-legal-retained-baseline-204-v1' and v['version_code']==204 and v['source_commit']==OLD_HEAD and v['source_tree']==OLD_TREE and v['release_id']==502008941 and v['source_asset_id']==963506784 and v['notice_asset_id']==963514051 and len(v['source_member_pins'])==476 and len(v['notice_member_pins'])==391 and set(v['dependency_inputs'])==CONTEXT,'exact fixed baseline')
 need(v['source_asset']=={'bytes':252133047,'sha256':'35f4df3fd0441c651728ed3705d0a16f4fa44f07570cdc165f408d940a913a30'} and v['notice_asset']=={'bytes':798543,'sha256':'520f19470f55f7ccbd61641981272096a16c6d9b9a623adeeab8b9447123edf2'},'exact verified public original legal assets')
 return v
def plan(p):
 need(M.exact(p,'schema version_code candidate_head merged_commit candidate_tree leaf_count dependency_inventory_baseline_sha256') and p['schema']=='weave-public-legal-material-plan-v1' and M.num(p['version_code'],206,1000) and all(M.hexid(p[k],40) for k in ('candidate_head','merged_commit','candidate_tree')) and M.num(p['leaf_count'],2000,10000) and p['dependency_inventory_baseline_sha256']==M.pin(BASELINE)['sha256'],'exact data-only legal plan')
 if p['version_code'] in (206,207,208):need(p['leaf_count']=={206:2335,207:2369,208:2370}[p['version_code']],'exact known source leaf roster')
 return p
def blob(b):return hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
def tree(rows):
 root={}
 for n,r in rows.items():
  a=root;parts=n.split('/')
  for p in parts[:-1]:a=a.setdefault(p,{})
  need(parts[-1] not in a,'unique leaf');a[parts[-1]]=(r['mode'],r['sha'])
 def enc(a):
  out=b''
  for n,v in sorted(a.items(),key=lambda x:(x[0]+('/' if type(x[1]) is dict else '')).encode()):
   m,h=('40000',enc(v)) if type(v) is dict else v;out+=m.encode()+b' '+n.encode()+b'\0'+bytes.fromhex(h)
  return hashlib.sha1(b'tree '+str(len(out)).encode()+b'\0'+out).hexdigest()
 return enc(root)
def git(root,*args):
 r=subprocess.run(['git','-C',str(root),*args],capture_output=True,timeout=60);need(r.returncode==0,'actual official source Git object read');return r.stdout
def rows(root,p):
 need(git(root,'rev-parse','HEAD').decode().strip()==p['merged_commit'] and git(root,'rev-parse','HEAD^{tree}').decode().strip()==p['candidate_tree'],'actual exact merged source checkout')
 leaves={}
 for raw in git(root,'ls-tree','-r','-l','-z','--full-tree','HEAD').split(b'\0'):
  if not raw:continue
  meta,n=raw.split(b'\t',1);mode,typ,sha,size=meta.decode().split();path=n.decode('utf8')
  need(typ=='blob' and mode in ('100644','100755','120000') and M.hexid(sha,40) and size.isdigit() and path not in leaves and not path.startswith('/') and all(x not in ('','.','..') for x in path.split('/')),'exact canonical Git source leaf')
  leaves[path]={'mode':mode,'sha':sha,'size':int(size)}
 need(len(leaves)==p['leaf_count'] and tree(leaves)==p['candidate_tree'],'independent exact official Git tree')
 return leaves
def archive(root,out,p):
 cmd=['git','-C',str(root),'archive','--format=tar','--prefix=weave-client/',p['merged_commit']]
 with out.open('xb') as f,gzip.GzipFile(filename='',mode='wb',fileobj=f,mtime=0,compresslevel=6) as g:
  proc=subprocess.Popen(cmd,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL);end=time.monotonic()+240;n=0
  try:
   while b:=proc.stdout.read(1<<20):
    n+=len(b);need(n<=450_000_000 and time.monotonic()<end,'bounded git archive');g.write(b)
   need(proc.wait(timeout=5)==0,'actual exact merged git archive')
  finally:
   if proc.poll() is None:proc.kill();proc.wait()
   if proc.stdout is not None:proc.stdout.close()
def source_verify(file,p,leaves,require_comment=True):
 need(tree(leaves)==p['candidate_tree'],'exact prior tree hash');seen={};ctx={};comments=set();names=set()
 with tarfile.open(file,'r|gz') as t:
  for m in t:
   path=PurePosixPath(m.name);need(not path.is_absolute() and path.parts[0]=='weave-client' and '..' not in path.parts and m.name not in names,'exact safe archive member');names.add(m.name)
   if require_comment:need(m.pax_headers.get('comment')==p['merged_commit'],'actual merged git archive PAX commit')
   if m.isdir():continue
   n=PurePosixPath(*path.parts[1:]).as_posix();need(n in leaves and n not in seen and (m.isfile() or m.issym()),'exact tracked source only')
   need(m.issym() or 0<=m.size<=leaves[n]['size']+(leaves[n]['size'] if n.endswith('.bat') else 0),'bounded expected archive member size');b=m.linkname.encode() if m.issym() else t.extractfile(m).read();v=b.replace(b'\r\n',b'\n') if n.endswith('.bat') else b;mode='120000' if m.issym() else '100755' if m.mode&0o111 else '100644'
   need({'sha':blob(v),'size':len(v),'mode':mode}==leaves[n],'actual exact tracked Git bytes '+n)
   seen[n]={'sha':blob(v),'size':len(v),'mode':mode};comments.add(n) if v!=b else None
   if n in CONTEXT:ctx[n]=b
 need(seen==leaves and set(ctx)==CONTEXT and comments<= {'gradlew.bat'},'all exact Git source leaves and context; only documented CRLF normalization')
 return ctx
def zip_pin(z,n):
 with z.open(n) as f:return {'bytes':z.getinfo(n).file_size,'sha256':hashlib.file_digest(f,'sha256').hexdigest()}
def raw_prior_context(z,base):
 c={}
 with z.open('weave-source-'+OLD_HEAD+'.tar.gz') as f,tarfile.open(fileobj=f,mode='r|gz') as t:
  for m in t:
   pp=PurePosixPath(m.name);n=PurePosixPath(*pp.parts[1:]).as_posix()
   if n in CONTEXT:
    need(m.isfile() and n not in c,'exact prior context member');b=t.extractfile(m).read();need({'bytes':len(b),'sha256':M.sha(b)}==base['dependency_inputs'][n],'exact verified prior dependency bytes '+n);c[n]=b
 need(set(c)==CONTEXT,'all 17 prior contexts');return c
def unchanged(c,old,code):
 need(set(c)==set(old)==CONTEXT,'full dependency context')
 for n,b in old.items():
  if n=='app/build.gradle.kts':
   a=b'        versionCode = 204';v=b'        versionName = "0.8.36"';need(b.count(a)==b.count(v)==1,'exact prior version field')
   b=b.replace(a,f'        versionCode = {code}'.encode()).replace(v,f'        versionName = "{M.version(code)}"'.encode())
  if n=='core-lock.properties' and code>=209 and c[n]!=b:
   # Exact independently verified macOS-only metadata update already in the
   # released B209 tree; Android upstream, patches, native ABI pins unchanged.
   need(hashlib.sha256(b).hexdigest()=='25cc20edff89ada8d2e34ea8c7f35dd62e812d3ef3d06a3f3662527c256360fb','exact previous Android legal core context')
   substitutions=(
    (b'# macOS still ships the core built from this earlier commit.\n',b'# The macOS core is the same unpatched upstream commit, built without the Android share patch.\n'),
    (b'mihomo.darwin-arm64.commit=e26714a181ac0e2fa803453c0a8e9a9ce94e31cb\n',b'mihomo.darwin-arm64.commit=af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0\n'),
    (b'mihomo.darwin-arm64.sha256=0cf93bb94fdb322e91120b8c6b67e35997a0962ba7cea7fe1f988a1c7060ee1a\n',b'mihomo.darwin-arm64.sha256=f19ac0b9061159b8101317f3a93ecb0da8326882ad6e97ff6b210d6b4a942e72\n'),
   )
   for before,after in substitutions:
    need(b.count(before)==1 and after not in b,'exact sole macOS metadata line')
    b=b.replace(before,after)
   need(hashlib.sha256(b).hexdigest()=='12a9f5230778754e259a5cde4b1f1a9c9c17dccc27692942e89379f617d7a731','exact updated complete core lock; no Android dependency drift')
  if n=='gradlew.bat':need(c[n].replace(b'\r\n',b'\n')==b.replace(b'\r\n',b'\n'),'documented Git CRLF only')
  else:need(c[n]==b,'sole application version fields may differ: '+n)
 return True
def fetch_old(out,n,expected):
 url='https://github.com/'+M.REPO+'/releases/download/'+OLD_TAG+'/'+n
 o=urllib.request.build_opener(NoRedirect())
 try:
  with o.open(urllib.request.Request(url,headers={'User-Agent':'Weave-legal-material'}),timeout=30):raise M.Hold('expected official anonymous asset redirect')
 except urllib.error.HTTPError as e:
  need(e.code==302,'official public legal asset redirect');u=e.headers.get('Location','')
 x=urllib.parse.urlsplit(u);need(x.scheme=='https' and x.hostname in ('release-assets.githubusercontent.com','objects.githubusercontent.com') and x.port in (None,443) and x.username is None and x.password is None and not x.fragment,'exact public asset CDN')
 with o.open(urllib.request.Request(u,headers={'User-Agent':'Weave-legal-material'}),timeout=90) as r,out.open('xb') as f:
  need(r.status==200,'actual official legal asset HTTP200');n=0;h=hashlib.sha256();end=time.monotonic()+300
  while b:=r.read(1<<20):n+=len(b);need(n<=expected['bytes'] and time.monotonic()<end,'bounded exact prior archive');f.write(b);h.update(b)
 need({'bytes':n,'sha256':h.hexdigest()}==expected,'exact official prior legal archive')
def render(p,b,tar_pin,when,source,notices):
 c=p['version_code'];ver=M.version(c);merged=p['merged_commit'];tree_sha=p['candidate_tree'];member='weave-source-'+merged+'.tar.gz'
 def replace(raw):
  for a,v in [(b'0.8.36',ver.encode()),(b'versionCode 204',f'versionCode {c}'.encode()),(b'build204-ARM64',f'build{c}-ARM64'.encode()),(OLD_HEAD.encode(),merged.encode()),(OLD_TREE.encode(),tree_sha.encode())]:raw=raw.replace(a,v)
  return raw
 metadata=copy.deepcopy(b['prior_metadata']);metadata['weave'].update(commit=merged,gitTree=tree_sha,sourceArchiveSha256=tar_pin['sha256'],trackedBlobOrSymlinkCount=p['leaf_count'],sourceArchiveOriginCandidateCommit=p['candidate_head'],sourceArchiveOriginTree='6ab57501ffe84c08b99362717bb1216bb452a000' if c==208 and merged=='168335ed41d4ad89bc3701c7562b6cbe145fce1b' and tree_sha=='710013d13bca923db6b09dbc49b0326e46138cba' else tree_sha,sourceArchiveGeneratedByMergedGitArchive=True,sourceArchiveIsOriginalGitHubDownload=False)
 metadata['runtimeInventoryProvenance']='Exact locked Gradle and core inputs unchanged except the application version fields; verified prior inventories reproduced. No fresh physical runtime-resolution fingerprint asserted.'
 raw=(json.dumps(metadata,sort_keys=True,indent=2)+'\n').encode();bi=source.read('libclash-buildinfo.txt');need(M.sha(bi)==metadata['arm64CoreBuildInfoSha256'] and bi==notices.read('libclash-buildinfo.txt'),'exact pinned ARM core build-info')
 s={'ARCHIVE-INPUTS.json':raw,'Read-ME.txt':replace(source.read('Read-ME.txt')),'libclash-buildinfo.txt':bi}
 n={'ARCHIVE-INPUTS.json':raw,'Read-ME.txt':replace(notices.read('Read-ME.txt')),'NOTICE':replace(notices.read('NOTICE')),'libclash-buildinfo.txt':bi}
 s['Read-ME.txt']+=b'\nThe Weave tarball was generated by git archive from the exact merged commit. All\ntracked source leaves and modes were independently verified against that tree.\n'
 n['NOTICE']+=b'\nDependency provenance: exact locked runtime inputs remain unchanged except\napplication version fields; verified prior inventories reproduced. No fresh\nphysical resolver fingerprint is asserted.\n'
 for old,new,count in [('Weave-0.8.36-Android-runtime.cdx.json',f'Weave-{ver}-Android-runtime.cdx.json',145),('Weave-0.8.36-Core-ARM64.cdx.json',f'Weave-{ver}-Core-ARM64.cdx.json',120)]:
  v=json.loads(notices.read(old));components=copy.deepcopy(v['components']);need(len(components)==count,'exact prior component inventory')
  v['metadata']['component']['version']=ver;pr=v['metadata']['component']['properties'];need({a['name'] for a in pr}=={'weave:exactSourceCommit','weave:exactSourceTree','weave:androidVersionCode'},'exact prior metadata')
  for a in pr:a['value']={'weave:exactSourceCommit':merged,'weave:exactSourceTree':tree_sha,'weave:androidVersionCode':str(c)}[a['name']]
  v['metadata']['timestamp']=when;v['serialNumber']='urn:uuid:'+str(uuid.uuid5(uuid.NAMESPACE_URL,'https://github.com/'+M.REPO+'/'+merged+'/'+new));need(v['components']==components,'immutable exact dependency components');n[new]=(json.dumps(v,indent=2,ensure_ascii=False)+'\n').encode()
 need(set(s)=={'ARCHIVE-INPUTS.json','Read-ME.txt','libclash-buildinfo.txt'} and len(n)==6 and member.encode() in s['Read-ME.txt'],'all legal metadata names')
 return s,n,member
def pack(path,old,retained,generated,tar=None):
 expected=dict(retained);need(not set(retained)&set(generated),'legal member collision')
 with zipfile.ZipFile(path,'x',zipfile.ZIP_DEFLATED,compresslevel=6) as z:
  for n,e in retained.items():
   need(zip_pin(old,n)==e,'exact prior retained legal member '+n)
   original=old.getinfo(n);fresh=zipfile.ZipInfo(n,date_time=original.date_time);fresh.compress_type=original.compress_type;fresh.external_attr=original.external_attr
   with old.open(n) as a,z.open(fresh,'w',force_zip64=True) as b:shutil.copyfileobj(a,b,1<<20)
  for n,b in generated.items():z.writestr(n,b);expected[n]={'bytes':len(b),'sha256':M.sha(b)}
  if tar:
   n,p=tar;need(n not in expected,'exact source archive member');z.write(p,n,compress_type=zipfile.ZIP_STORED);expected[n]=M.pin(p)
 with zipfile.ZipFile(path) as z:need(z.testzip() is None and len(set(z.namelist()))==len(z.namelist())==len(expected) and set(z.namelist())==set(expected) and all(zip_pin(z,n)==v for n,v in expected.items()),'all actual final legal members exact')
 return M.pin(path)|{'members':len(expected)}
def official_fence(p,fetch=None):
 def official(path):
  q=urllib.request.Request('https://api.github.com/repos/'+M.REPO+path,headers={'Accept':'application/vnd.github+json','User-Agent':'Weave-legal-material'})
  with urllib.request.build_opener(NoRedirect()).open(q,timeout=30) as r:
   need(r.status==200,'actual official source read');b=r.read(1000001);need(len(b)<=1000000,'bounded official source metadata');return M.j(b)
 g=fetch or official
 ref=g('/git/ref/heads/main');need(ref['ref']=='refs/heads/main' and ref['object']['type']=='commit' and ref['object']['sha']==p['merged_commit'],'actual current merged Git source')
 x=g('/git/commits/'+p['candidate_head']);y=g('/git/commits/'+p['merged_commit']);need(x['sha']==p['candidate_head'] and y['sha']==p['merged_commit'] and y['tree']['sha']==p['candidate_tree'],'actual exact formal merged source')
 if x['tree']['sha']!=p['candidate_tree']:
  need(p['version_code']==208 and p['candidate_head']=='021ae93b9330bfd2b9212b6b41ad16488a47006a' and x['tree']['sha']=='6ab57501ffe84c08b99362717bb1216bb452a000' and p['merged_commit']=='168335ed41d4ad89bc3701c7562b6cbe145fce1b' and p['candidate_tree']=='710013d13bca923db6b09dbc49b0326e46138cba' and [z['sha'] for z in y['parents']]==['ead97fa0c443a0e42e8f5fdee03e5558328cdcb6',p['candidate_head']],'exact approved B208 sole Windows feed projection')
  a=g('/git/trees/'+x['tree']['sha']+'?recursive=1');b=g('/git/trees/'+y['tree']['sha']+'?recursive=1')
  def leaves(v):
   need(v['truncated'] is False and len(v['tree'])==len({z['path'] for z in v['tree']}),'complete unique actual recursive legal tree')
   return {z['path']:{'mode':z['mode'],'sha':z['sha'],'size':z['size']} for z in v['tree'] if z['type']=='blob'}
  aa=leaves(a);bb=leaves(b);f='windows/releases/stable.txt'
  need(len(aa)==len(bb)==2370 and tree(aa)==x['tree']['sha'] and tree(bb)==y['tree']['sha'] and set(aa)==set(bb) and aa[f]=={'mode':'100644','sha':'044478109051de340863021eb31399a7638cd220','size':632} and bb[f]=={'mode':'100644','sha':'f09c1e5ab93c4f649e81d02682cfaa36721efacb','size':632} and {n for n in aa if aa[n]!=bb[n]}=={f},'sole exact approved Windows leaf, unchanged Android and corresponding source')
 r=g('/releases/502008941');need(r['id']==502008941 and r['tag_name']==OLD_TAG and r['draft'] is r['prerelease'] is False,'actual fixed prior legal release')
 v=baseline()
 for k,id0,pr in [('source',v['source_asset_id'],v['source_asset']),('notices',v['notice_asset_id'],v['notice_asset'])]:
  aa=[a for a in r['assets'] if a['id']==id0];need(len(aa)==1 and aa[0]['name']==M.names(204)[k] and aa[0]['size']==pr['bytes'] and aa[0]['digest']=='sha256:'+pr['sha256'],'actual exact prior public legal asset metadata')
 return True
def main():
 p=plan(M.j(Path(os.environ['WEAVE_LEGAL_PLAN']).read_bytes()));need(M.sha(Path(os.environ['WEAVE_LEGAL_PLAN']).read_bytes())==os.environ['EXPECTED_LEGAL_PLAN_SHA256'],'exact owner legal-only plan hash')
 official_fence(p);root=Path(os.environ['RUNNER_TEMP'])/'weave-legal-material';root.mkdir(mode=0o700);src=Path(os.environ['WEAVE_SOURCE_CHECKOUT']);leaves=rows(src,p);base=baseline();tar=root/'source.tar.gz';archive(src,tar,p);ctx=source_verify(tar,p,leaves)
 old=root/'prior-source.zip';notice=root/'prior-notices.zip';fetch_old(old,M.names(204)['source'],base['source_asset']);fetch_old(notice,M.names(204)['notices'],base['notice_asset'])
 out=root/'output';out.mkdir(mode=0o700);when=datetime.datetime.now(datetime.timezone.utc).isoformat(timespec='seconds').replace('+00:00','Z')
 with zipfile.ZipFile(old) as a,zipfile.ZipFile(notice) as b:
  need(a.testzip() is None and b.testzip() is None,'actual old public source and notice CRC');unchanged(ctx,raw_prior_context(a,base),p['version_code']);s,n,member=render(p,base,M.pin(tar),when,a,b)
  names=M.names(p['version_code']);sp=pack(out/names['source'],a,base['source_member_pins'],s,(member,tar));np=pack(out/names['notices'],b,base['notice_member_pins'],n)
 need(sp['members']==480 and np['members']==397,'exact full ARM64 legal inventories');official_fence(p)
 rec={'schema':'weave-public-legal-material-v1','candidate_head':p['candidate_head'],'candidate_tree':p['candidate_tree'],'merged_commit':p['merged_commit'],'source_tar_sha256':M.pin(tar)['sha256'],'source_members':sp['members'],'notices_members':np['members'],'source':sp,'notices':np,'all_members_verified':True,'all_17_dependency_contexts_verified':True,'source_leaf_count':len(leaves),'previous_public_source_sha256':base['source_asset']['sha256'],'previous_public_notices_sha256':base['notice_asset']['sha256'],'published':False,'native_or_signed_claim':False}
 (out/'legal-material-receipt.json').write_text(json.dumps(rec,sort_keys=True,indent=2)+'\n');print(json.dumps(rec,sort_keys=True),flush=True)
if __name__=='__main__':
 try:main()
 except M.Hold as e:print('PUBLIC_LEGAL_MATERIAL_HOLD',type(e).__name__,str(e)[:240],flush=True);raise SystemExit(1)
 except Exception as e:print('PUBLIC_LEGAL_MATERIAL_HOLD',type(e).__name__,flush=True);raise SystemExit(1)
