#!/usr/bin/env python3
"""Fixed official standard GitHub release publisher. Root approval is content
hash-frozen; no signing key, public staging, private GCP token or PAT.
"""
import hashlib,http.client,json,os,re,shutil,ssl,subprocess,sys,time,urllib.error,urllib.parse,urllib.request,zipfile,importlib.util
from pathlib import Path
P=Path(__file__).resolve().parent
def mod(n):
 s=importlib.util.spec_from_file_location(n,P/(n+'.py'));m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
M=mod('manifest');need=M.need
API='https://api.github.com/repos/'+M.REPO;UPLOAD='uploads.github.com'
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**k):return None
class Client:
 def __init__(self,token):
  need(type(token) is str and 10<len(token)<10000,'exact official workflow token supplied');self.token=token;self.opener=urllib.request.build_opener(NoRedirect())
 def api(self,p,method='GET',body=None,auth=True,missing=False):
  need(type(p) is str and p.startswith('/') and not p.startswith('//') and '\x00' not in p and method in ('GET','POST','PATCH'),'fixed official REST route')
  h={'Accept':'application/vnd.github+json','X-GitHub-Api-Version':'2022-11-28','User-Agent':'Weave-exact-release-publisher'}
  if auth:h['Authorization']='Bearer '+self.token
  raw=None if body is None else json.dumps(body,separators=(',',':'),ensure_ascii=False).encode('utf-8')
  if raw is not None:h['Content-Type']='application/json'
  q=urllib.request.Request(API+(p if p!='/' else ''),data=raw,method=method,headers=h)
  try:
   with self.opener.open(q,timeout=45) as r:
    need(r.status in ((200,201) if method!='GET' else (200,)),'official REST status');b=r.read(4_000_001);need(len(b)<=4_000_000,'bounded official REST response');return M.j(b)
  except urllib.error.HTTPError as e:
   if missing and e.code==404:return None
   raise
 def artifact(self,row,out):
  # One official authenticated redirect, then an anonymous expiring signed CDN
  # URL. Never forward workflow token to the CDN.
  q=urllib.request.Request(API+'/actions/artifacts/'+str(row['id'])+'/zip',headers={'Authorization':'Bearer '+self.token,'Accept':'application/vnd.github+json','User-Agent':'Weave-exact-release-publisher'})
  try:
   with self.opener.open(q,timeout=30):raise M.Hold('expected official artifact redirect')
  except urllib.error.HTTPError as e:
   need(e.code==302,'actual official artifact redirect');u=e.headers.get('Location','')
  x=urllib.parse.urlsplit(u);need(x.scheme=='https' and x.hostname and (x.hostname.endswith('.blob.core.windows.net') or x.hostname.endswith('.actions.githubusercontent.com')) and x.port in (None,443) and x.username is None and x.password is None and not x.fragment,'exact official artifact CDN only')
  with self.opener.open(urllib.request.Request(u,headers={'User-Agent':'Weave-exact-release-publisher'}),timeout=90) as r,out.open('xb') as f:
   need(r.status==200,'actual artifact HTTP200');stream(r,f,row['archive_bytes'],row['archive_sha256'],300)
 def upload(self,release_id,name,path,expected):
  need(M.num(release_id) and M.pin(path)==expected and re.fullmatch('[A-Za-z0-9_.-]+',name),'exact release upload file')
  q='/repos/'+M.REPO+'/releases/'+str(release_id)+'/assets?'+urllib.parse.urlencode({'name':name})
  c=http.client.HTTPSConnection(UPLOAD,timeout=90,context=ssl.create_default_context())
  try:
   c.putrequest('POST',q);c.putheader('Authorization','Bearer '+self.token);c.putheader('Accept','application/vnd.github+json');c.putheader('X-GitHub-Api-Version','2022-11-28');c.putheader('User-Agent','Weave-exact-release-publisher');c.putheader('Content-Type','application/octet-stream');c.putheader('Content-Length',str(expected['bytes']));c.endheaders()
   end=time.monotonic()+300;n=0;h=hashlib.sha256()
   with path.open('rb') as f:
    while b:=f.read(1<<20):
     need(time.monotonic()<end,'bounded official upload');c.send(b);n+=len(b);h.update(b)
   need(n==expected['bytes'] and h.hexdigest()==expected['sha256'],'actual uploaded exact bytes')
   r=c.getresponse();need(r.status==201,'actual single official upload HTTP201');b=r.read(250001);need(len(b)<=250000,'bounded official upload response');return M.j(b)
  finally:c.close()
 def anonymous(self,url,expected):
  p=urllib.parse.urlsplit(url);need(p.scheme=='https' and p.hostname=='github.com' and p.port in (None,443) and p.username is None and p.password is None and not p.query and not p.fragment,'fixed public GitHub release URL')
  try:
   with self.opener.open(urllib.request.Request(url,headers={'User-Agent':'Weave-exact-release-publisher'}),timeout=30):raise M.Hold('expected public release asset redirect')
  except urllib.error.HTTPError as e:
   need(e.code==302,'actual public release redirect');u=e.headers.get('Location','')
  x=urllib.parse.urlsplit(u);need(x.scheme=='https' and x.hostname in ('release-assets.githubusercontent.com','objects.githubusercontent.com') and x.port in (None,443) and x.username is None and x.password is None and not x.fragment,'exact public release CDN only')
  with self.opener.open(urllib.request.Request(u,headers={'User-Agent':'Weave-exact-release-publisher'}),timeout=90) as r:
   need(r.status==200,'actual anonymous HTTP200');return stream(r,None,expected['bytes'],expected['sha256'],300)|{'http':200}
def stream(r,f,size,expected,seconds):
 end=time.monotonic()+seconds;n=0;h=hashlib.sha256()
 while b:=r.read(1<<20):
  n+=len(b);need(n<=size and time.monotonic()<end,'bounded complete release byte stream');h.update(b)
  if f is not None:f.write(b)
 need(n==size and h.hexdigest()==expected,'exact complete release stream byte digest');return {'bytes':n,'sha256':h.hexdigest()}
def jwt(worker,audience=M.AUD):
 # No token passed outside the intended official OIDC issuer and fixed root bridge.
 u=os.environ['ACTIONS_ID_TOKEN_REQUEST_URL'];k=os.environ['ACTIONS_ID_TOKEN_REQUEST_TOKEN'];x=urllib.parse.urlsplit(u)
 need(x.scheme=='https' and x.hostname and x.hostname.endswith('.actions.githubusercontent.com') and x.port in (None,443) and x.username is None and x.password is None and not x.fragment,'actual official GitHub OIDC request endpoint')
 p=urllib.parse.parse_qsl(x.query,keep_blank_values=True);need(not any(a=='audience' for a,b in p),'fixed OIDC audience')
 req=urllib.request.Request(urllib.parse.urlunsplit((x.scheme,x.netloc,x.path,urllib.parse.urlencode(p+[('audience',audience)]),'')),headers={'Authorization':'Bearer '+k,'Accept':'application/json'})
 with urllib.request.build_opener(NoRedirect()).open(req,timeout=15) as r:
  need(r.status==200,'official GitHub OIDC response');b=r.read(65537);need(len(b)<=65536,'bounded JWT response');t=M.j(b)['value']
 import base64
 p=t.split('.');need(len(p)==3 and len(t)<16000 and all(re.fullmatch('[A-Za-z0-9_-]+',i) for i in p),'exact JWT shape')
 c=M.j(base64.urlsafe_b64decode(p[1]+'='*((-len(p[1]))%4)))
 expected={'iss':'https://token.actions.githubusercontent.com','aud':audience,'repository':M.REPO,'repository_id':str(M.REPO_ID),'repository_owner_id':str(M.OWNER_ID),'sub':'repo:sundaysebasidian-byte@292981763/weave-client@1335945585:ref:'+M.REF,'ref':M.REF,'ref_type':'branch','event_name':'push','sha':os.environ['GITHUB_SHA'],'workflow_sha':os.environ['GITHUB_SHA'],'workflow_ref':M.CALLER,'job_workflow_ref':M.WORKER+worker,'job_workflow_sha':worker,'run_attempt':'1','run_id':os.environ['GITHUB_RUN_ID'],'runner_environment':'github-hosted'}
 need(all(type(c.get(k)) is str and c[k]==v for k,v in expected.items()),'actual exact publisher OIDC claims')
 return t
def bridge(worker,manifest_sha,slot,out=None,expected=None):
 need(M.hexid(worker,40) and M.hexid(manifest_sha,64) and slot in ('manifest','apk'),'exact approved release bridge path')
 url=M.ORIGIN+'/v1/release-export/'+manifest_sha+'/'+slot
 q=urllib.request.Request(url,headers={'Authorization':'Bearer '+jwt(worker),'Accept':'application/json' if slot=='manifest' else 'application/octet-stream','User-Agent':'Weave-exact-release-publisher'})
 with urllib.request.build_opener(NoRedirect()).open(q,timeout=60) as r:
  need(r.status==200,'actual root-approved private export response')
  if slot=='manifest':
   b=r.read(250001);need(len(b)<=250000 and M.sha(b)==manifest_sha,'exact root manifest digest');return M.parse(b)
  need(out is not None and expected is not None and r.headers.get('Content-Length')==str(expected['bytes']),'exact signed export length')
  with out.open('xb') as f:stream(r,f,expected['bytes'],expected['sha256'],180)
def context(worker,manifest_sha):
 need(M.hexid(worker,40) and M.hexid(manifest_sha,64),'exact immutable publisher manifest and worker')
 e=os.environ;need(e['GITHUB_REPOSITORY']==M.REPO and e['GITHUB_REF']==M.REF and e['GITHUB_WORKFLOW_REF']==M.CALLER and e['GITHUB_EVENT_NAME']=='push' and e['GITHUB_RUN_ATTEMPT']=='1' and M.hexid(e['GITHUB_SHA'],40) and not any(e.get(k,'').lower() in ('true','1') for k in ('RUNNER_DEBUG','ACTIONS_RUNNER_DEBUG','ACTIONS_STEP_DEBUG')),'exact actual publisher context')
 event=M.j(Path(e['GITHUB_EVENT_PATH']).read_bytes());need(event['repository']['id']==M.REPO_ID and event['repository']['owner']['id']==M.OWNER_ID and event['ref']==M.REF and event['after']==e['GITHUB_SHA'] and event['before']!=event['after'] and event['created'] is event['deleted'] is event['forced'] is False,'exact official nonforce existing caller event')
 return True
def legal_intake(c,m,root):
 row=m['legal_artifact'];code=m['version_code'];r=c.api('/actions/runs/'+str(row['run']));j=c.api('/actions/jobs/'+str(row['job']));a=c.api('/actions/artifacts/'+str(row['id']))
 need(r['id']==row['run'] and r['head_sha']==row['head'] and r['repository']['id']==M.REPO_ID and r['run_attempt']==1 and r['status']=='completed' and r['conclusion']=='success' and r['path'].split('@')[0]=='.github/workflows/weave-legal-material.yml','actual official legal material producer')
 need(j['id']==row['job'] and j['run_id']==row['run'] and j['head_sha']==row['head'] and j['name']=='legal-material' and j['status']=='completed' and j['conclusion']=='success','actual legal material job')
 need(a['id']==row['id'] and a['name']==row['name'] and a['size_in_bytes']==row['archive_bytes'] and a['digest']=='sha256:'+row['archive_sha256'] and a['expired'] is False and a['workflow_run']['id']==row['run'] and a['workflow_run']['head_sha']==row['head'] and a['workflow_run']['repository_id']==M.REPO_ID,'actual bound official legal artifact')
 p=root/'legal-material.zip';c.artifact(row,p);expected={m['assets'][k]['name']:{i:m['assets'][k][i] for i in ('bytes','sha256')} for k in ('source','notices')};expected['legal-material-receipt.json']={'bytes':row['receipt_bytes'],'sha256':row['receipt_sha256']}
 with zipfile.ZipFile(p) as z:
  ns=z.namelist();need(len(ns)==len(set(ns))==3 and set(ns)==set(expected) and all(not z.getinfo(n).is_dir() and not z.getinfo(n).flag_bits&1 and z.getinfo(n).file_size==expected[n]['bytes'] for n in ns) and z.testzip() is None,'exact three bounded legal producer files CRC')
  for n,x in expected.items():
   info=z.getinfo(n);need(not info.is_dir() and not info.flag_bits&1 and info.file_size==x['bytes'],'exact regular legal artifact member')
   with z.open(n) as r,(root/n).open('xb') as f:stream(r,f,x['bytes'],x['sha256'],120)
 p.unlink()
 receipt=M.j((root/'legal-material-receipt.json').read_bytes());need(receipt['schema']=='weave-public-legal-material-v1' and receipt['candidate_tree']==M.merged_tree(m) and receipt['merged_commit']==m['merged_commit'] and receipt['candidate_head']==m['candidate_head'] and receipt['source_tar_sha256']==row['source_tar_sha256'] and receipt['source_members']==row['source_members'] and receipt['notices_members']==row['notices_members'] and receipt['all_members_verified'] is True and receipt['all_17_dependency_contexts_verified'] is True and receipt['native_or_signed_claim'] is False and receipt['published'] is False and receipt['source']=={**{k:m['assets']['source'][k] for k in ('bytes','sha256')},'members':row['source_members']} and receipt['notices']=={**{k:m['assets']['notices'][k] for k in ('bytes','sha256')},'members':row['notices_members']},'actual complete independent legal material custody')
 for kind,count in [('source',row['source_members']),('notices',row['notices_members'])]:
  p=root/m['assets'][kind]['name']
  with zipfile.ZipFile(p) as z:
   ns=z.namelist();need(len(ns)==len(set(ns))==count and z.testzip() is None,'exact complete legal wrapper CRC/count')
   x=M.j(z.read('ARCHIVE-INPUTS.json'));need(x['weave']['commit']==m['merged_commit'] and x['weave']['gitTree']==M.merged_tree(m) and (M.merged_tree(m)==m['candidate_tree'] or (x['weave']['sourceArchiveOriginCandidateCommit']==m['candidate_head'] and x['weave']['sourceArchiveOriginTree']==m['candidate_tree'])) and x['weave']['sourceArchiveSha256']==row['source_tar_sha256'],'actual legal wrapper source metadata')
 return True
def check_apk(m,path,tools):
 need(M.pin(path)=={k:m['assets']['apk'][k] for k in ('bytes','sha256')},'exact original signed APK')
 env=os.environ|{'LD_LIBRARY_PATH':str(tools/'lib64')}
 def cmd(*a):
  r=subprocess.run(list(map(str,a)),env=env,capture_output=True,timeout=60);need(r.returncode==0,'actual pinned SDK static verification');return (r.stdout+r.stderr).decode('utf8')
 a=cmd(tools/'aapt2','dump','badging',path);need(f"package: name='io.weave.client.next' versionCode='{m['version_code']}' versionName='{m['version_name']}'" in a and 'application-debuggable' not in a and re.findall(r"(?m)^native-code: '([^']+)'$",a)==['arm64-v8a'],'exact source package/version ARM64 only')
 a=cmd('java','-jar',tools/'apksigner.jar','verify','--verbose','--print-certs',path);need(re.findall(r'(?m)^Signer #[0-9]+ certificate SHA-256 digest: ([a-f0-9]{64})$',a)==[M.CERT] and 'Verified using v2 scheme (APK Signature Scheme v2): true' in a and 'Verified using v3 scheme (APK Signature Scheme v3): true' in a,'actual original signer v2/v3')
 cmd(tools/'zipalign','-c','-P','16','-v','4',path)
 with zipfile.ZipFile(path) as z:
  n=z.namelist();need(len(n)==len(set(n)) and z.testzip() is None,'actual APK CRC')
  libs=[x for x in n if x.startswith('lib/') and x.endswith('.so')];need(len(libs)==5 and all(re.fullmatch(r'lib/arm64-v8a/[^/]+\.so',x) for x in libs),'actual five native ARM64 libs')
  for x in libs:
   with z.open(x) as f:
    b=f.read(20);need(b[:6]==b'\x7fELF\x02\x01' and int.from_bytes(b[18:20],'little')==183,'actual AArch64 ELF')
    if x.endswith('/libclash.so'):
     h=hashlib.sha256(b)
     while q:=f.read(1<<20):h.update(q)
     need(h.hexdigest()==M.CORE_SHA,'exact pinned installed core input')
 return True
def no_duplicate(c,m):
 need(c.api('/git/ref/tags/'+m['tag'],missing=True) is None and c.api('/releases/tags/'+m['tag'],missing=True) is None,'release or tag already exists; hold, no duplicate')
 for page in range(1,6):
  rows=c.api('/releases?per_page=100&page='+str(page));need(type(rows) is list and not any(x.get('tag_name')==m['tag'] for x in rows),'existing draft or published release; hold')
  if len(rows)<100:return
 raise M.Hold('complete existing release roster not bounded')
def asset_check(x,expected):
 need(M.num(x['id']) and x['name']==expected['name'] and x['state']=='uploaded' and x['size']==expected['bytes'] and x['digest']=='sha256:'+expected['sha256'],'actual official exact asset digest')
 return True
def tag_target(c,m,missing=False):
 r=c.api('/git/ref/tags/'+m['tag'],missing=missing)
 if r is None:return None
 need(r['ref']=='refs/tags/'+m['tag'] and r['object']['type'] in ('commit','tag'),'actual release tag')
 v=r['object']
 if v['type']=='tag':
  o=c.api('/git/tags/'+v['sha']);need(o['object']['type']=='commit' and o['tag']==m['tag'],'actual annotated release tag');v=o['object']
 need(v['sha']==m['merged_commit'],'exact target merged commit')
 return v['sha']
def publish(c,m,root):
 # All material, independent root admission, exact current source and previous
 # release already validated before entering this function.
 M.previous_and_source(m,c.api);no_duplicate(c,m)
 for p in m['assets'].values():need(M.pin(root/p['name'])=={k:p[k] for k in ('bytes','sha256')},'exact all three admitted bytes before draft')
 intent={'tag_name':m['tag'],'target_commitish':m['merged_commit'],'name':m['name'],'body':m['body'],'draft':True,'prerelease':False,'make_latest':'false'}
 (root/'draft-intent.json').write_text(json.dumps(intent,sort_keys=True)+'\n')
 d=c.api('/releases','POST',intent);rid=d['id'];need(M.num(rid) and d['tag_name']==m['tag'] and d['name']==m['name'] and d['draft'] is True and d['prerelease'] is False and d['body']==m['body'] and d['target_commitish']==m['merged_commit'] and d['upload_url']=='https://uploads.github.com/repos/'+M.REPO+'/releases/'+str(rid)+'/assets{?name,label}' and not d['assets'],'actual exact single draft receipt')
 (root/'draft-id.json').write_text(json.dumps({'id':rid,'tag':m['tag']})+'\n');ids={}
 for k in ('apk','source','notices'):
  p=m['assets'][k];a=c.upload(rid,p['name'],root/p['name'],{i:p[i] for i in ('bytes','sha256')});need(M.num(a['id']),'actual upload id');aid=a['id']
  # One upload; digest may be computed asynchronously. Bounded GET only.
  done=False
  for i in range(8):
   x=c.api('/releases/assets/'+str(aid))
   if x.get('digest'):
    asset_check(x,p);done=True;break
   time.sleep(2)
  need(done,'actual server asset digest missing; retain draft')
  ids[k]=aid
 wanted={p['name']:p for p in m['assets'].values()};r=c.api('/releases/'+str(rid));need(r['id']==rid and r['draft'] is True and r['tag_name']==m['tag'] and len(r['assets'])==3 and set(a['name'] for a in r['assets'])==set(wanted),'exact current three-asset draft')
 for a in r['assets']:asset_check(a,wanted[a['name']])
 M.previous_and_source(m,c.api);tag_target(c,m,True)
 (root/'publish-intent.json').write_text(json.dumps({'id':rid,'assets':ids,'exact_draft_verified':True},sort_keys=True)+'\n')
 f=c.api('/releases/'+str(rid),'PATCH',{'draft':False,'prerelease':False,'make_latest':'true'});need(f['id']==rid and f['tag_name']==m['tag'] and f['draft'] is False and f['prerelease'] is False and f['published_at'],'actual sole public publish response')
 tag_target(c,m);latest=c.api('/releases/latest',auth=False);need(latest['id']==rid and latest['tag_name']==m['tag'] and latest['draft'] is False and latest['prerelease'] is False and len(latest['assets'])==3 and set(a['name'] for a in latest['assets'])==set(wanted),'actual public latest release metadata')
 checks={}
 for a in latest['assets']:
  p=wanted[a['name']];asset_check(a,p);url='https://github.com/'+M.REPO+'/releases/download/'+m['tag']+'/'+p['name'];need(a['browser_download_url']==url,'actual public asset URL')
  checks[a['name']]=c.anonymous(url,p)|{'id':a['id']}
 return {'schema':'weave-public-ARM64-release-actual-v1','status':'PUBLIC_RELEASE_ALL_THREE_ANONYMOUS_SHA256_PASS','release_id':rid,'tag':m['tag'],'target_commit':m['merged_commit'],'source_tree':M.merged_tree(m),'published_at':f['published_at'],'assets':checks,'version':m['version_name'],'signer_cert_sha256':M.CERT,'update_page_verified':False}
def main():
 worker=os.environ.pop('EXPECTED_WORKER_SHA');manifest=os.environ.pop('EXPECTED_MANIFEST_SHA256');context(worker,manifest)
 if os.environ.get('CLAIM_ONLY')=='true':
  import base64
  def nonce(t):
   p=t.split('.')[1];return M.j(base64.urlsafe_b64decode(p+'='*((-len(p))%4)))['jti']
  a=nonce(jwt(worker,'weave-release-publisher-claim-INERT-v1'));b=nonce(jwt(worker,'weave-release-publisher-claim-INERT-v1'));need(a!=b,'actual distinct official JWT nonces');print('ALL_EXACT_PUBLISHER_OIDC_CLAIMS_TRUE_DISTINCT_NONCES_NO_ROOT_BRIDGE_NO_RELEASE',flush=True);return
 need(os.environ.get('CLAIM_ONLY')=='false','typed exclusive publish mode')
 root=Path(os.environ['RUNNER_TEMP'])/'weave-root-approved-release';root.mkdir(mode=0o700);m=bridge(worker,manifest,'manifest');c=Client(os.environ.pop('GH_RELEASE_TOKEN'))
 M.previous_and_source(m,c.api);no_duplicate(c,m)
 # Root approved original-signed APK and independent official public legal material.
 apk=root/m['assets']['apk']['name'];bridge(worker,manifest,'apk',apk,m['assets']['apk']);legal_intake(c,m,root);check_apk(m,apk,Path(os.environ['WEAVE_RELEASE_TOOLS']))
 # No action on an existing or ambiguous draft. Root resolves any real HOLD from API.
 result=publish(c,m,root);print(json.dumps(result,sort_keys=True),flush=True)
 (root/'actual-public-release-receipt.json').write_text(json.dumps(result,sort_keys=True)+'\n')
if __name__=='__main__':
 try:main()
 except Exception as e:print('EXACT_CLOUD_RELEASE_HOLD',type(e).__name__,flush=True);raise SystemExit(1)
