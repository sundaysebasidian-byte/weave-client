"""Strict root-approved release data. No signing, test, IAM or network effects."""
import hashlib,json,re
from pathlib import Path
REPO='sundaysebasidian-byte/weave-client';REPO_ID=1335945585;OWNER_ID=292981763;CERT='db8942893e99bc290f7853685542876b62b0d8aca967db6aa1c40071d283320e'
CORE_SHA='65a02aab445b9356ba59d5d9e7526dc283744c25e28e00659629d822444842aa'
REF='refs/heads/weave-release-publisher';CALLER=REPO+'/.github/workflows/weave-release-publish.yml@'+REF;WORKER=REPO+'/.github/workflows/weave-release-worker.yml@'
AUD='weave-approved-release-export-v1';ORIGIN='https://weave-sign-qa.sebasidian.ccwu.cc'
STATUS='ROOT_INDEPENDENT_ALL_REQUIRED_RELEASE_GATES_PASS'
class Hold(ValueError):pass
def need(x,msg='exact release gate denied'):
 if not x:raise Hold(msg)
def exact(x,fields):return type(x) is dict and set(x)==set(fields.split())
def num(x,lo=1,hi=10**15):return type(x) is int and lo<=x<hi
def hexid(x,n):return type(x) is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',x) is not None
def sha(b):return hashlib.sha256(b).hexdigest()
def pin(p):
 need(p.is_file() and not p.is_symlink(),'exact regular asset')
 with p.open('rb') as f:return {'bytes':p.stat().st_size,'sha256':hashlib.file_digest(f,'sha256').hexdigest()}
def j(b):
 def u(p):
  d={}
  for k,v in p:need(k not in d,'duplicate JSON field');d[k]=v
  return d
 return json.loads(b,object_pairs_hook=u)
def version(code):return '0.8.'+str(code-168)
# Build207 was signed but failed original-signed native accessibility acceptance.
# Only the independently admitted replacement Build208 may jump from published206.
B206_PRIOR={'release_id': 503762300, 'tag': 'weave-next-v0.8.38', 'sha256': '203a7ac29c3ea2693e8ddc1fe962e51b3338b07f0b55e754224ff258d7779fe3', 'bytes': 24652452}
B206_ASSET=970984074
B206_COMMIT='bb8c5aef704f7961ff3270d03da8bec74965a55e'
B207_REJECTED_TREE='82a6752bb5ddb90e895306c8304a41c20c51edd7'
B207_REJECTED_SIGNED='0befe039cef6bcb9c4230914c19901ba531c201cdd2d713c4c2a739a06b8c212'
def prior_code(m):
 code=m['version_code']
 need(code!=207,'Build207 permanently rejected; do not create any public release')
 if code==208:
  need(m['prior']==B206_PRIOR and m['candidate_tree']!=B207_REJECTED_TREE and m['unsigned_sha256']!=B207_REJECTED_SIGNED,'only exact published206 to replacement208 source')
  return 206
 return code-1
def tag(code):return 'weave-next-v'+version(code)
def title(code):return 'Weave Next for Android v'+version(code)
def names(code):b='Weave-Next-'+version(code)+'-build'+str(code);return {'apk':b+'-arm64-v8a.apk','source':b+'-ARM64-Corresponding-Source.zip','notices':b+'-ARM64-Notices.zip'}
def typed_asset(p,name,limit):
 need(exact(p,'name bytes sha256') and p['name']==name and num(p['bytes'],1,limit+1) and hexid(p['sha256'],64),'exact bounded asset '+name)
def validate(m):
 need(exact(m,'schema status repository_id package_name abi version_name version_code tag name candidate_head candidate_tree merged_commit official_checkout official_checkout_parents producer_run producer_job producer_verification_job producer_artifact producer_artifact_sha256 producer_artifact_bytes unsigned_sha256 unsigned_bytes signer_cert_sha256 core_sha256 prior assets legal_artifact authority gate body body_sha256 published_before false_scope') and m['schema']=='weave-root-cloud-publish-admission-v1' and m['status']==STATUS and m['repository_id']==REPO_ID and m['package_name']=='io.weave.client.next' and m['abi']=='arm64-v8a' and m['signer_cert_sha256']==CERT and m['core_sha256']==CORE_SHA and m['published_before'] is False and m['false_scope']=='no-public-Internet-or-whole-app-performance-claim','exact root independent production release permission')
 code=m['version_code'];need(num(code,206,1000) and m['version_name']==version(code) and m['tag']==tag(code) and m['name']==title(code),'exact adjacent release identity')
 need(all(hexid(m[k],40) for k in ('candidate_head','candidate_tree','merged_commit','official_checkout')) and type(m['official_checkout_parents']) is list and len(m['official_checkout_parents']) in (1,2) and all(hexid(v,40) for v in m['official_checkout_parents']) and len(set(m['official_checkout_parents']))==len(m['official_checkout_parents']) and (m['official_checkout']==m['candidate_head'] or len(m['official_checkout_parents'])==2 and m['official_checkout_parents'][1]==m['candidate_head']) and all(num(m[k]) for k in ('producer_run','producer_job','producer_verification_job','producer_artifact')) and hexid(m['producer_artifact_sha256'],64) and num(m['producer_artifact_bytes'],1,100_000_001) and hexid(m['unsigned_sha256'],64) and num(m['unsigned_bytes'],1,100_000_001),'exact source producer')
 p=m['prior'];previous=prior_code(m);need(exact(p,'release_id tag sha256 bytes') and num(p['release_id']) and p['tag']==tag(previous) and hexid(p['sha256'],64) and num(p['bytes'],1,100_000_001),'exact adjacent stable predecessor')
 a=m['assets'];n=names(code);need(exact(a,'apk source notices'),'three exact ARM64 distribution assets')
 for k,limit in [('apk',100_000_000),('source',350_000_000),('notices',20_000_000)]:typed_asset(a[k],n[k],limit)
 need(a['apk']['sha256'] not in (p['sha256'],m['unsigned_sha256'],B207_REJECTED_SIGNED) and len({x['sha256'] for x in a.values()})==3,'distinct actual release asset bytes')
 q=m['legal_artifact'];need(exact(q,'id run job head name archive_bytes archive_sha256 receipt_bytes receipt_sha256 source_members notices_members source_tar_sha256') and all(num(q[k]) for k in ('id','run','job')) and hexid(q['head'],40) and q['name']=='Weave-ARM64-legal-material-'+str(code) and num(q['archive_bytes'],1,380_000_001) and hexid(q['archive_sha256'],64) and num(q['receipt_bytes'],1,1000001) and hexid(q['receipt_sha256'],64) and num(q['source_members'],400,1000) and num(q['notices_members'],300,1000) and hexid(q['source_tar_sha256'],64),'exact official public legal material artifact')
 authority=m['authority'];need(exact(authority,'native_compact native_raw native_independent_visual signed_admission signer_receipt overlay_raw_receipt overlay_archive overlay_independent_visual legal_final_receipt legal_plan merged_tree_readback') and all(hexid(v,64) for v in authority.values()),'all exact independently verified root receipt digests')
 v=m['gate'];need(exact(v,'native_cases ordinary_cases picker_cases failures errors skips same_uid_first_install same_guest overlay_screens old_new_fresh_core_reads signed_original_cert native_abi legal_all_members_verified') and type(v['failures']) is int and type(v['errors']) is int and type(v['skips']) is int and v['failures']==v['errors']==v['skips']==0 and all(num(v[k]) for k in ('native_cases','ordinary_cases','picker_cases')) and v['native_cases']==v['ordinary_cases']+v['picker_cases'] and v['picker_cases']==2 and v['ordinary_cases']>=530 and v['same_uid_first_install'] is v['same_guest'] is v['signed_original_cert'] is v['legal_all_members_verified'] is True and v['overlay_screens']==19 and v['old_new_fresh_core_reads']==2 and v['native_abi']=='arm64-v8a','actual strict complete native/same-signature/legal gate')
 if code in (206,208):need(v['native_cases']=={206:532,208:550}[code],'exact reviewed version native denominator')
 need(type(m['body']) is str and 0<len(m['body'].encode('utf-8'))<=100000 and '\x00' not in m['body'] and sha(m['body'].encode('utf-8'))==m['body_sha256'] and '## ' in m['body'],'exact owner approved release notes')
 return m
def parse(raw):
 need(0<len(raw)<=250000,'bounded root manifest');return validate(j(raw))
def merged_tree(m):
 if (m['version_code'],m['candidate_head'],m['candidate_tree'],m['merged_commit'],m['official_checkout'],m['producer_run'])==(208,'021ae93b9330bfd2b9212b6b41ad16488a47006a','6ab57501ffe84c08b99362717bb1216bb452a000','168335ed41d4ad89bc3701c7562b6cbe145fce1b','0134e23f1939d9a6fb1c895506782efa6c413b87',52783584686):
  return '710013d13bca923db6b09dbc49b0326e46138cba'
 return m['candidate_tree']
def verify_projection(m,a,b,get):
 need(a['sha']==m['merged_commit'] and b['sha']==m['candidate_head'] and a['tree']['sha']==merged_tree(m) and b['tree']['sha']==m['candidate_tree'],'actual exact candidate and merged source')
 if merged_tree(m)!=m['candidate_tree']:
  need([v['sha'] for v in a['parents']]==['ead97fa0c443a0e42e8f5fdee03e5558328cdcb6',m['candidate_head']],'exact one approved projected merged parent')
  def leaf(h):
   x=get('/git/trees/'+h+'?recursive=1');need(x['sha']==h and x['truncated'] is False and len(x['tree'])==len({v['path'] for v in x['tree']}),'actual unique complete projected tree')
   return {v['path']:(v['type'],v['mode'],v['sha'],v['size'])for v in x['tree']if v['type']!='tree'}
  old=leaf(m['candidate_tree']);new=leaf(merged_tree(m));f='windows/releases/stable.txt'
  need(len(old)==len(new)==2370 and set(old)==set(new) and old[f]==('blob','100644','044478109051de340863021eb31399a7638cd220',632) and new[f]==('blob','100644','f09c1e5ab93c4f649e81d02682cfaa36721efacb',632) and {p for p in old if old[p]!=new[p]}=={f},'one exact Windows stable feed only, original ARM source untouched')
def previous_and_source(m,get):
 repo=get('/');need(repo['id']==REPO_ID and repo['owner']['id']==OWNER_ID and repo['private'] is False and repo['default_branch']=='main','actual exact public owner repository')
 ref=get('/git/ref/heads/main');need(ref['ref']=='refs/heads/main' and ref['object']['type']=='commit' and ref['object']['sha']==m['merged_commit'],'actual current root-approved main')
 a=get('/git/commits/'+m['merged_commit']);b=get('/git/commits/'+m['candidate_head']);verify_projection(m,a,b,get)
 x=get('/git/commits/'+m['official_checkout']);need(x['sha']==m['official_checkout'] and x['tree']['sha']==m['candidate_tree'] and [v['sha'] for v in x['parents']]==m['official_checkout_parents'],'actual official checkout and ordered parents')
 r0=get('/actions/runs/'+str(m['producer_run']));j0=get('/actions/jobs/'+str(m['producer_job']));v0=get('/actions/jobs/'+str(m['producer_verification_job']));z=get('/actions/artifacts/'+str(m['producer_artifact']));need(r0['id']==m['producer_run'] and r0['head_sha']==m['candidate_head'] and r0['run_attempt']==1 and r0['repository']['id']==r0['head_repository']['id']==REPO_ID and r0['event'] in ('pull_request','push') and r0['path'].split('@')[0]=='.github/workflows/android.yml','actual official formal producer run')
 need(j0['id']==m['producer_job'] and j0['run_id']==m['producer_run'] and j0['head_sha']==m['candidate_head'] and j0['name']=='linux-build' and j0['status']=='completed' and j0['conclusion']=='success','actual official successful signing intake producer')
 need(v0['id']==m['producer_verification_job'] and v0['run_id']==m['producer_run'] and v0['head_sha']==m['candidate_head'] and v0['name']=='linux-verification' and v0['status']=='completed' and v0['conclusion']=='success','actual official Linux verification')
 need(z['id']==m['producer_artifact'] and z['name']=='Weave-Android-ARM64-signing-intake' and z['expired'] is False and z['size_in_bytes']==m['producer_artifact_bytes'] and z['digest']=='sha256:'+m['producer_artifact_sha256'] and z['workflow_run']['id']==m['producer_run'] and z['workflow_run']['head_sha']==m['candidate_head'] and z['workflow_run']['repository_id']==REPO_ID,'actual exact formal signing-intake artifact')
 previous=prior_code(m)
 if m['version_code']==208:
  for path in ('/releases/tags/'+tag(207),'/git/ref/tags/'+tag(207)):
   need(get(path,missing=True) is None,'only official 404 for permanently rejected Build207')
  ref=get('/git/ref/tags/'+tag(206));need(ref['ref']=='refs/tags/'+tag(206) and ref['object']['sha']==B206_COMMIT and ref['object']['type']=='commit','exact historical published206 tag')
 p=m['prior'];r=get('/releases/tags/'+p['tag']);need(r['id']==p['release_id'] and r['tag_name']==p['tag'] and r['draft'] is False and r['prerelease'] is False,'actual adjacent public latest only')
 found=[x for x in r['assets'] if x['name']==names(previous)['apk']];need(len(found)==1 and found[0]['digest']=='sha256:'+p['sha256'] and found[0]['size']==p['bytes'],'actual previous original public APK')
 if m['version_code']==208:need(r['target_commitish']==B206_COMMIT and found[0]['id']==B206_ASSET and found[0]['state']=='uploaded','exact published206 original asset ID and target')
 return True
