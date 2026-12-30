#!/usr/bin/env python3
"""PR-side read-only GitHub normal storage gate. No Google credentials or remote test submission."""
import argparse,base64,collections,hashlib,io,json,os,re,stat,sys,time,urllib.error,urllib.parse,urllib.request,zipfile
from pathlib import Path
REPO='sundaysebasidian-byte/weave-client';BRANCH='weave-ftl-cloud-qa';CALLER='.github/workflows/ftl-spark-dispatch.yml';WORKER='.github/workflows/ftl-arm64-worker.yml';API='https://api.github.com/repos/'+REPO
class Hold(ValueError):pass
def need(ok,m):
 if not ok:raise Hold(m)
def unique(items):
 d={}
 for k,v in items:need(k not in d,'duplicate JSON field');d[k]=v
 return d
def load(b):return json.loads(b,object_pairs_hook=unique)
def sha(b):return hashlib.sha256(b).hexdigest()
def is_git(x):return type(x) is str and re.fullmatch(r'[0-9a-f]{40}',x)
def is_sha(x):return type(x) is str and re.fullmatch(r'[0-9a-f]{64}',x)
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**kw):return None
class Git:
 def __init__(self,token):self.token=token;self.client=urllib.request.build_opener(NoRedirect)
 def req(self,path,maxsize=4_000_000):
  need(path.startswith('/') and not '..' in path,'fixed GitHub path');req=urllib.request.Request(API+path,headers={'Authorization':'Bearer '+self.token,'Accept':'application/vnd.github+json','User-Agent':'Weave-ARM-managed-gate'})
  with self.client.open(req,timeout=20) as r:need(r.status==200,'official API HTTP');b=r.read(maxsize+1);need(len(b)<=maxsize,'bounded GitHub response');return load(b)
 def artifact(self,i,size,expected):
  need(type(i) is int and i>0 and 0<size<=100_000_000 and is_sha(expected),'official artifact pin');req=urllib.request.Request(API+'/actions/artifacts/'+str(i)+'/zip',headers={'Authorization':'Bearer '+self.token,'Accept':'application/vnd.github+json','User-Agent':'Weave-ARM-managed-gate'})
  try:self.client.open(req,timeout=15);raise Hold('expected signed artifact redirect')
  except urllib.error.HTTPError as e:
   need(e.code in (302,303,307,308),'official ZIP authorization');url=e.headers['Location']
  p=urllib.parse.urlsplit(url);need(p.scheme=='https' and p.hostname and p.port in (None,443) and p.username is None and p.password is None and (p.hostname.endswith('.blob.core.windows.net') or p.hostname.endswith('.actions.githubusercontent.com') or p.hostname in ('objects.githubusercontent.com','release-assets.githubusercontent.com')),'fixed artifact CDN')
  with self.client.open(urllib.request.Request(url),timeout=60) as r:need(r.status==200,'actual ZIP HTTP');b=r.read(size+1);need(len(b)==size and sha(b)==expected,'official archive exact bytes');return b
def exact_art(items,name,run):
 a=[x for x in items if x['name']==name];need(len(a)==1,'unique required official artifact');a=a[0];w=a['workflow_run'];need(a['expired'] is False and w['id']==run['id'] and w['repository_id']==w['head_repository_id']==1335945585 and w['head_sha']==run['head_sha'] and w['head_branch']==run['head_branch'] and type(a['size_in_bytes']) is int and a['size_in_bytes']>0 and re.fullmatch('sha256:[0-9a-f]{64}',a['digest']),'artifact run linkage');return a

def extract(b,names,cap):
 with zipfile.ZipFile(io.BytesIO(b)) as z:
  rows=z.infolist();need(len(rows)==len(names) and set(z.namelist())==set(names) and all(not q.is_dir() and not stat.S_ISLNK((q.external_attr>>16)&0xffff) and 0<q.file_size<=cap for q in rows) and sum(q.file_size for q in rows)<=cap,'bounded exact archive roster');need(z.testzip() is None,'archive CRC');return {n:z.read(n) for n in names}
def official_worker(run,caller_text,worker_sha):
 need(run['repository']['id']==run['head_repository']['id']==1335945585 and run['event']=='push' and run['run_attempt']==1 and run['head_branch']==BRANCH and run['path']==CALLER and run['status']=='completed' and run['conclusion']=='success' and is_git(run['head_sha']) and is_git(worker_sha),'official managed worker runtime')
 target=REPO+'/'+WORKER+'@'+worker_sha;need(len(re.findall(r'^\s+uses: '+re.escape(target)+r'\s*$',caller_text,re.M))==1 and len(re.findall(r'^\s+expected_worker_sha: [\'\"]?'+worker_sha+r'[\'\"]?\s*$',caller_text,re.M))==1 and len(re.findall(r"^\s+mode: ['\"]?full['\"]?\s*$",caller_text,re.M))==1 and len(re.findall(r'^\s+claim_only: false\s*$',caller_text,re.M))==1,'exact reviewed immutable full worker caller')
def verify_compact(r,roster,sm,source,native,signing_id,head,tree,roster_sha):
 need(set(r)=={'schema','source_run','source_head','source_tree','build_artifact','apk_sha256','abi','api','matrices','native_run','cases','ordinary_cases','picker_cases','failures','errors','skips','roster_sha256','version_code','version_name','phase_counts','device_model','device_form'} and r['schema']=='weave-arm-full-receipt-v4','exact compact native schema')
 need(set(sm)=={'schema','package','abi','version','head','tree','apk_sha256','apk_size','source_run','checkout_commit','checkout_parents'} and sm['schema']=='weave-signing-intake-v1' and sm['package']=='io.weave.client.next' and sm['abi']=='arm64-v8a','exact compact source schema')
 need(sm['head']==r['source_head']==head and sm['tree']==r['source_tree']==tree and sm['source_run']==r['source_run']==source['id'] and r['native_run']==native['id'] and r['build_artifact']==signing_id and sm['apk_sha256']==r['apk_sha256'] and is_sha(sm['apk_sha256']),'source/run/unsigned linkage')
 need(sm['checkout_commit'] and is_git(sm['checkout_commit']) and len(sm['checkout_parents'])==2 and sm['checkout_parents'][1]==head,'exact source checkout parents')
 need(r['abi']=='arm64-v8a' and type(r['api']) is int and r['api']==36 and (r['device_model'],r['device_form']) in (('MediumPhone.arm','VIRTUAL'),('shiba','PHYSICAL')) and type(r['matrices']) is dict and set(r['matrices'])=={'ordinary','picker'} and len(set(r['matrices'].values()))==2 and all(type(v) is str and re.fullmatch(r'matrix-[a-z0-9]+',v) for v in r['matrices'].values()) and type(r['ordinary_cases']) is type(r['picker_cases']) is int and r['ordinary_cases']>=530 and r['picker_cases']==2 and all(type(r[k]) is int and r[k]==0 for k in ('failures','errors','skips')),'actual managed ARM only')
 names=roster.decode('ascii').splitlines();need(names and len(set(names))==len(names) and all(re.fullmatch(r'(?:storage|routing|import|quality|vpn|h1|h4|picker)\|[A-Za-z0-9_.$]+#[A-Za-z0-9_$]+',x) for x in names) and type(r['cases']) is int and r['cases']==len(names) and r['roster_sha256']==sha(roster)==roster_sha,'exact complete phase-qualified roster')
 counts=dict(collections.Counter(x.split('|',1)[0] for x in names));need(set(counts)=={'storage','routing','import','quality','vpn','h1','h4','picker'} and type(r['phase_counts']) is dict and all(type(v) is int for v in r['phase_counts'].values()) and r['phase_counts']==counts and r['ordinary_cases']==sum(v for k,v in counts.items() if k!='picker') and type(r['version_code']) is int and r['version_code']==sm['version']>=207 and r['version_name']==f'0.8.{r["version_code"]-168}','exact dynamic phase and approved version')
 return r

def current_source(g,run,head,tree,checkout):
 x=g.req('/actions/runs/'+str(run));need(x['id']==run and x['head_sha']==head and x['event']=='pull_request' and x['workflow_id']==335580837 and x['run_attempt']==1 and x['repository']['id']==x['head_repository']['id']==1335945585 and x['head_branch'].startswith('ux/android-daily-'),'official source run');commit=g.req('/git/commits/'+checkout);need(commit['sha']==checkout and commit['tree']['sha']==tree and len(commit['parents'])==2 and commit['parents'][1]['sha']==head,'official checkout source/tree');jobs=g.req('/actions/runs/'+str(run)+'/jobs');need(jobs['total_count']==len(jobs['jobs']) and all(any(j['name']==n and j['status']=='completed' and j['conclusion']=='success' for j in jobs['jobs']) for n in ('linux-verification','linux-build')),'both official build jobs must succeed');art=g.req('/actions/runs/'+str(run)+'/artifacts');need(art['total_count']==len(art['artifacts']),'complete current source artifacts');return x,art['artifacts'],[p['sha'] for p in commit['parents']]
def main():
 p=argparse.ArgumentParser();p.add_argument('--head',required=True);p.add_argument('--tree',required=True);p.add_argument('--checkout',required=True);p.add_argument('--worker-sha',required=True);p.add_argument('--roster',type=Path,required=True);p.add_argument('--out',type=Path,required=True);p.add_argument('--deadline-minutes',type=int,default=80);a=p.parse_args();need(os.getenv('GITHUB_ACTIONS')=='true' and os.getenv('GITHUB_RUN_ATTEMPT')=='1' and all(is_git(x) for x in (a.head,a.tree,a.checkout,a.worker_sha)) and 10<=a.deadline_minutes<=80,'official first-attempt source gate, immutable worker required');run=int(os.environ['GITHUB_RUN_ID']);g=Git(os.environ.pop('GH_TOKEN'));source,arts,parents=current_source(g,run,a.head,a.tree,a.checkout);signing=exact_art(arts,'Weave-Android-ARM64-signing-intake',source);b=g.artifact(signing['id'],signing['size_in_bytes'],signing['digest'][7:]);v=extract(b,['unsigned.apk','signing-manifest.json'],100_000_000);sm=load(v['signing-manifest.json']);need(sm['checkout_commit']==a.checkout and sm['checkout_parents']==parents and sm['apk_sha256']==sha(v['unsigned.apk']) and sm['apk_size']==len(v['unsigned.apk']),'actual current unsigned source receipt');del b,v
 seen=set();roster=a.roster.read_bytes();roster_sha=sha(roster);deadline=time.monotonic()+a.deadline_minutes*60
 while time.monotonic()<deadline:
  rs=g.req('/actions/workflows/ftl-spark-dispatch.yml/runs?'+urllib.parse.urlencode({'branch':BRANCH,'event':'push','status':'completed','per_page':30}));need(len(rs['workflow_runs'])<=30,'bounded recent run list')
  for native in rs['workflow_runs']:
   if native['id'] in seen or native['created_at']<source['created_at'] or native['conclusion']!='success':continue
   seen.add(native['id']);files=g.req('/actions/runs/'+str(native['id'])+'/artifacts');need(files['total_count']==len(files['artifacts']),'complete native artifacts');c=[x for x in files['artifacts'] if x['name']=='Weave-Android-ARM64-full-signing-receipt'];
   if not c:continue
   art=exact_art(files['artifacts'],'Weave-Android-ARM64-full-signing-receipt',native);need(art['size_in_bytes']<1_000_000,'compact native receipt only');data=extract(g.artifact(art['id'],art['size_in_bytes'],art['digest'][7:]),['arm-receipt.json','roster.txt'],1_000_000);r=load(data['arm-receipt.json'])
   if r['source_run']!=run:continue
   # Only this actual source-bound receipt is allowed to satisfy storage.
   blob=g.req('/contents/'+CALLER+'?ref='+native['head_sha']);need(blob['encoding']=='base64' and blob['size']<65536,'exact caller source');caller=base64.b64decode(blob['content']).decode('utf8');official_worker(native,caller,a.worker_sha);jobs=g.req('/actions/runs/'+str(native['id'])+'/jobs');need(jobs['total_count']==len(jobs['jobs'])==1 and jobs['jobs'][0]['status']=='completed' and jobs['jobs'][0]['conclusion']=='success','actual one official managed job');verify_compact(r,data['roster.txt'],sm,source,native,signing['id'],a.head,a.tree,roster_sha);need(data['roster.txt']==roster,'exact independent current roster bytes');a.out.write_text(json.dumps({'status':'MANAGED_ARM_STORAGE_ACTUAL_PASS','native_run':native['id'],'native_artifact':art['id'],'native_archive_sha256':art['digest'][7:],'source_signing_artifact':signing['id'],'source_run':run,'case_count':r['cases'],'matrices':r['matrices'],'device_model':r['device_model'],'device_form':r['device_form'],'roster_sha256':roster_sha,'source_head':a.head,'source_tree':a.tree,'source_checkout':a.checkout,'source_checkout_parents':parents,'source_signing_archive_sha256':signing['digest'][7:],'source_signing_manifest':sm,'worker_sha':a.worker_sha},sort_keys=True)+'\n');print(a.out.read_text());return
  time.sleep(30)
 raise Hold('managed ARM full run unavailable within bounded wait; no legacy x86 fallback or silent success')
if __name__=='__main__':
 try:main()
 except Exception as exc:print('MANAGED_ARM_STORAGE_HOLD: '+str(exc),file=sys.stderr);sys.exit(1)
