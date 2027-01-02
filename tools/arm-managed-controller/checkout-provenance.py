"""Exact PR merge-commit provenance even when default actions/checkout fetches depth=1."""
import hashlib,json,os,re,subprocess
from pathlib import Path
GIT=re.compile(r"[a-f0-9]{40}")
def require(condition,message):
 if not condition:raise ValueError(message)
def unique(rows):
 result={}
 for k,v in rows:
  require(k not in result,'duplicate event JSON field')
  result[k]=v
 return result
def read_git(source,*args):
 env=os.environ|{'GIT_NO_REPLACE_OBJECTS':'1'}
 return subprocess.check_output(['git',*args],cwd=source,env=env,timeout=30)
def raw_header(source,commit):
 require(type(commit) is str and GIT.fullmatch(commit),'exact commit identity')
 raw=read_git(source,'cat-file','commit',commit)
 require(0<len(raw)<=1_000_000 and hashlib.sha1(b'commit '+str(len(raw)).encode()+b'\0'+raw).hexdigest()==commit,'raw commit object hash mismatch')
 header,sep,_=raw.partition(b'\n\n');require(sep,'exact raw commit header')
 rows=header.split(b'\n')
 tree=[r[5:] for r in rows if r.startswith(b'tree ')]
 require(len(tree)==1 and rows[0]==b'tree '+tree[0] and re.fullmatch(rb'[a-f0-9]{40}',tree[0]),'exact raw commit tree')
 return tree[0].decode('ascii'),rows
def raw_commit(source,checkout):
 require(type(checkout) is str and GIT.fullmatch(checkout),'exact checkout identity')
 raw=read_git(source,'cat-file','commit',checkout)
 require(0<len(raw)<=1_000_000 and hashlib.sha1(b'commit '+str(len(raw)).encode()+b'\0'+raw).hexdigest()==checkout,'raw commit object hash mismatch')
 header,sep,_=raw.partition(b'\n\n');require(sep,'exact raw commit header')
 rows=header.split(b'\n')
 tree=[r[5:] for r in rows if r.startswith(b'tree ')]
 parents=[r[7:] for r in rows if r.startswith(b'parent ')]
 require(len(tree)==1 and rows[0]==b'tree '+tree[0] and len(parents)==2 and rows[1:3]==[b'parent '+p for p in parents] and all(re.fullmatch(rb'[a-f0-9]{40}',x) for x in tree+parents) and parents[0]!=parents[1],'raw commit requires unique ordered merge parents')
 return tree[0].decode('ascii'),[x.decode('ascii') for x in parents]
def require_release_tree(head_tree,checkout_tree):
 require(type(head_tree) is str and GIT.fullmatch(head_tree) and type(checkout_tree) is str and GIT.fullmatch(checkout_tree),'exact candidate and tested tree identities')
 require(head_tree==checkout_tree,'release candidate head tree differs from tested merge tree; integrate the current approved base before creating a fresh release candidate')
 return checkout_tree
def verify_checkout(source,head,env):
 require(type(head) is str and GIT.fullmatch(head) and env.get('GITHUB_ACTIONS')=='true' and env.get('GITHUB_RUN_ATTEMPT')=='1' and env.get('GITHUB_EVENT_NAME')=='pull_request' and re.fullmatch(r'[1-9][0-9]{8,15}',env.get('GITHUB_RUN_ID','')),'official first PR attempt')
 checkout=read_git(source,'rev-parse','HEAD').decode('ascii').strip()
 tree,parents=raw_commit(source,checkout)
 require(env.get('GITHUB_SHA')==checkout and read_git(source,'rev-parse','HEAD^{tree}').decode('ascii').strip()==tree,'actual HEAD and tree match official checkout')
 ep=Path(env['GITHUB_EVENT_PATH']);require(ep.is_file() and ep.stat().st_size<=2_000_000,'bounded official event')
 event=json.loads(ep.read_bytes(),object_pairs_hook=unique);pr=event['pull_request']
 require(type(pr['number']) is int and env.get('GITHUB_REF')=='refs/pull/'+str(pr['number'])+'/merge' and event['number']==pr['number'],'exact official PR merge ref')
 # Bind the reviewed task branch to the exact checked-out source version,
 # never a hardcoded prior release or an unrestricted branch prefix.
 gradle=read_git(source,'cat-file','blob',checkout+':app/build.gradle.kts').decode('utf-8')
 require(len(gradle.encode())<=200_000,'bounded checked-out app gradle source')
 codes=re.findall(r'(?m)^\s*versionCode = ([0-9]+)\s*$',gradle)
 names=re.findall(r'(?m)^\s*versionName = "([^"]+)"\s*$',gradle)
 require(len(codes)==len(names)==1 and str(int(codes[0]))==codes[0] and 206<=int(codes[0])<=999,'exact single version code')
 code=int(codes[0]);version='0.8.'+str(code-168)
 require(names[0]==version and type(pr['head']['ref']) is str and re.fullmatch(r'ux/android-daily-'+re.escape(version)+r'-b'+str(code)+r'-[0-9]{4}',pr['head']['ref']),'exact daily PR branch matches checked-out version')
 require(event['repository']['id']==1335945585 and event['repository']['owner']['id']==292981763 and pr['head']['repo']['id']==pr['base']['repo']['id']==1335945585 and pr['base']['ref']=='main','exact owned daily PR scope')
 require(pr['head']['sha']==head and parents==[pr['base']['sha'],head],'raw merge commit ordered official base and head')
 return checkout,tree,parents

def verify_release_checkout(source,head,env):
 # A valid PR merge checkout may still add files missing from the candidate HEAD.
 # A release candidate binds the complete tested tree, not just Android leaves.
 # Verify the parent's raw Git object too; checkout depth >= 2 is required.
 checkout,tree,parents=verify_checkout(source,head,env)
 head_tree,_=raw_header(source,head)
 require_release_tree(head_tree,tree)
 return checkout,tree,parents
if __name__=='__main__':
 import argparse
 a=argparse.ArgumentParser(description='Read-only exact owned release candidate preflight; no build or signing')
 a.add_argument('--head',required=True)
 a=a.parse_args()
 checkout,tree,parents=verify_release_checkout(Path.cwd(),a.head,os.environ)
 print('EXACT_RELEASE_SOURCE_TREE_MATCH',a.head,checkout,tree)
