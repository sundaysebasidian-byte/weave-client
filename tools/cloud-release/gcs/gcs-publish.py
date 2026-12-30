"""One-object private GCS read to already approved public release. No cloud writes.
Existing reviewed canonical manifest, legal, original certificate, release and
anonymous-download gates are not reimplemented or relaxed.
"""
import hashlib,importlib.util,json,os,re,shutil,ssl,stat,sys,time,urllib.parse,urllib.request
from pathlib import Path
def load(n):
 s=importlib.util.spec_from_file_location(n,Path(__file__).resolve().parent/(n+".py"));m=importlib.util.module_from_spec(s);s.loader.exec_module(m);return m
P=load("publisher");M=load("manifest")
need=M.need
REPO=M.REPO;REF='refs/heads/weave-ftl-cloud-qa';CALLER=REPO+'/.github/workflows/ftl-spark-dispatch.yml@'+REF
PROJECT='weave-arm-qa';PROJECT_ID='796863346067';BUCKET='test-lab-x72xsmdvm16wz-mpy13r6d0yi8w'
WRITER='1e3a280b49c51c87aeb7b4dc9be5498b5ee4cffa107fcb085adf3de0e19c3430'
BASE='https://storage.googleapis.com/storage/v1/b/'+BUCKET+'/o/'
ROOT_NAME='weave-gcs-approved-release'
def canonical(m):return (json.dumps(m,sort_keys=True,separators=(',',':'),ensure_ascii=False)+'\n').encode()
def parse(raw):
 need(type(raw) is str and 0<len(raw.encode())<=50000,'bounded versioned publisher policy')
 q=M.j(raw);need(M.exact(q,'schema manifest_text manifest_sha256 object_generation') and q['schema']=='weave-gcs-final-release-policy-v1' and type(q['manifest_text']) is str and M.hexid(q['manifest_sha256'],64) and type(q['object_generation']) is str and re.fullmatch('[1-9][0-9]{8,24}',q['object_generation']),'exact approved data-only policy')
 b=q['manifest_text'].encode();need(M.sha(b)==q['manifest_sha256'],'exact prior root-approved publication bytes')
 m=M.parse(b);need(b==canonical(m) and 207<=m['version_code']<=999,'canonical adjacent future ARM64 release only')
 return q,m
def object_name(m):
 # Exact same pair key as independently verified private overlay producer.
 d=('weave-signed-overlay-arm36-pair-v2\n'+m['prior']['sha256']+'\n'+m['assets']['apk']['sha256']+'\n'+str(m['version_code'])+'\n').encode()
 return 'weave-private-signed-overlay/'+M.sha(d)+'/new.apk'
def object_url(m,g,media=False):
 need(type(g) is str and re.fullmatch('[1-9][0-9]{8,24}',g),'immutable generation')
 n=object_name(m);query={'generation':g,'alt':'media'} if media else {'generation':g,'projection':'full'}
 return BASE+urllib.parse.quote(n,safe='')+'?'+urllib.parse.urlencode(query)
def validate_meta(v,m,g):
 p=m['assets']['apk'];need(v['bucket']==BUCKET and v['name']==object_name(m) and v['generation']==g and v['size']==str(p['bytes']),'exact private APK metadata and generation')
 need(v.get('contentEncoding') in (None,'identity'),'no content recoding')
 acl=v['acl'];need(type(acl) is list and len(acl)==4,'exact prior private four-ACL roster')
 e={x['entity']:x['role'] for x in acl};need(len(e)==4 and not any(k in ('allUsers','allAuthenticatedUsers') for k in e),'actual nonpublic object')
 fixed={'project-owners-'+PROJECT_ID:'OWNER','project-editors-'+PROJECT_ID:'READER','project-viewers-'+PROJECT_ID:'READER'}
 need(all(e.get(k)==r for k,r in fixed.items()),'exact project convenience ACL')
 w={k:r for k,r in e.items() if k not in fixed};need(len(w)==1 and list(w.values())==['OWNER'] and M.sha(next(iter(w)).encode())==WRITER,'exact independently observed dedicated writer identity')
 return True
def caller(c,worker,env):
 need(M.hexid(worker,40) and env['GITHUB_REPOSITORY']==REPO and env['GITHUB_REF']==REF and env['GITHUB_WORKFLOW_REF']==CALLER and env['GITHUB_EVENT_NAME']=='push' and env['GITHUB_RUN_ATTEMPT']=='1' and env['GITHUB_ACTOR_ID']==str(M.OWNER_ID),'exact current same-owner publisher caller')
 head=env['GITHUB_SHA'];run=int(env['GITHUB_RUN_ID']);need(M.hexid(head,40) and M.num(run),'actual immutable caller identity')
 actual=c.api('/git/ref/heads/weave-ftl-cloud-qa');need(actual['object']['sha']==head,'actual branch lease')
 r=c.api('/actions/runs/'+str(run));need(r['head_sha']==head and r['head_repository']['id']==r['repository']['id']==M.REPO_ID and r['event']=='push' and r['run_attempt']==1 and r['actor']['id']==r['triggering_actor']['id']==M.OWNER_ID and r['path'].split('@')[0]=='.github/workflows/ftl-spark-dispatch.yml','actual official same-owner run')
 event=M.j(Path(env['GITHUB_EVENT_PATH']).read_bytes());need(event['after']==head and event['before']!=head and event['created'] is event['deleted'] is event['forced'] is False and event['ref']==REF,'actual sole nonforce reviewed activation')
 return True
class ReadOnlyGCS:
 def __init__(self,token,opener=None):
  need(type(token) is str and 10<len(token)<12000,'short-lived existing WIF token');self.token=token;self.open=opener or urllib.request.build_opener(P.NoRedirect()).open
 def url(self,url,m,g=None,media=False):
  billing='https://cloudbilling.googleapis.com/v1/projects/'+PROJECT+'/billingInfo'
  need(url==billing or (g is not None and url==object_url(m,g,media)),'only one exact private object and billing GET')
  q=urllib.request.Request(url,headers={'Authorization':'Bearer '+self.token,'User-Agent':'Weave-release-approved-readonly','Accept':'application/octet-stream' if media else 'application/json'},method='GET')
  return self.open(q,timeout=90 if media else 30)
 def json(self,url,m,g=None):
  with self.url(url,m,g) as r:
   need(r.status==200,'actual official read-only response');b=r.read(65537);need(len(b)<=65536,'bounded metadata');return M.j(b)
 def read(self,m,g,out):
  bill=self.json('https://cloudbilling.googleapis.com/v1/projects/'+PROJECT+'/billingInfo',m)
  need(bill['projectId']==PROJECT and bill['billingEnabled'] is False,'actual dedicated Spark billing off, no paid path')
  v=self.json(object_url(m,g),m,g);validate_meta(v,m,g)
  p=m['assets']['apk'];need(not out.exists(),'fresh owned candidate path')
  with self.url(object_url(m,g,True),m,g,True) as r,out.open('xb') as f:
   need(r.status==200 and r.headers.get('Content-Length')==str(p['bytes']),'actual exact immutable APK response length')
   if r.headers.get('x-goog-generation') is not None:need(r.headers['x-goog-generation']==g,'response generation')
   P.stream(r,f,p['bytes'],p['sha256'],180)
  validate_meta(self.json(object_url(m,g),m,g),m,g)
  need(M.pin(out)=={'bytes':p['bytes'],'sha256':p['sha256']},'exact independent APK readback')
  return True
def root_path():
 p=Path(os.environ['RUNNER_TEMP'])/ROOT_NAME;need(p.parent.is_dir() and not p.parent.is_symlink(),'owned runner temp');return p
def write(p,b):
 with p.open('xb') as f:f.write(b)
def bound(root,raw):
 need(root.is_dir() and not root.is_symlink(),'actual owned private stage')
 q,m=parse(raw);need((root/'approved-policy.json').read_bytes()==raw.encode() and (root/'manifest.json').read_bytes()==q['manifest_text'].encode(),'same exact reviewed staged manifest and generation')
 return q,m
def main():
 mode=sys.argv[1];raw=os.environ.pop('WEAVE_RELEASE_POLICY');worker=os.environ['EXPECTED_WORKER_SHA'];root=root_path();q,m=parse(raw)
 if mode=='preflight':
  c=P.Client(os.environ.pop('GH_RELEASE_TOKEN'));caller(c,worker,os.environ);M.previous_and_source(m,c.api);P.no_duplicate(c,m)
  root.mkdir(mode=0o700,exist_ok=False);write(root/'approved-policy.json',raw.encode());write(root/'manifest.json',q['manifest_text'].encode());P.legal_intake(c,m,root)
  print('EXACT_PUBLIC_RELEASE_SOURCE_LEGAL_AND_PRIOR_FENCE_PASS_NO_GOOGLE_NO_RELEASE',flush=True)
 elif mode=='object':
  q,m=bound(root,raw);c=ReadOnlyGCS(os.environ.pop('QA_TOKEN'));c.read(m,q['object_generation'],root/m['assets']['apk']['name'])
  print('ONE_EXACT_PRIVATE_SIGNED_APK_READ_SHA_AND_GENERATION_PASS_NO_CLOUD_WRITE',flush=True)
 elif mode=='publish':
  q,m=bound(root,raw);c=P.Client(os.environ.pop('GH_RELEASE_TOKEN'));caller(c,worker,os.environ);M.previous_and_source(m,c.api);P.no_duplicate(c,m)
  P.check_apk(m,root/m['assets']['apk']['name'],Path(os.environ['WEAVE_RELEASE_TOOLS']))
  result=P.publish(c,m,root);write(root/'actual-public-release-receipt.json',canonical(result));print(json.dumps(result,sort_keys=True),flush=True)
 else:raise M.Hold('fixed stage only')
if __name__=='__main__':
 try:main()
 except Exception as e:print('APPROVED_GCS_PUBLICATION_HOLD',type(e).__name__,flush=True);sys.exit(1)
