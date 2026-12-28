#!/usr/bin/env python3
"""Exact test-only guard: never change production, release, or runner settings."""
import argparse,hashlib,json,os,pathlib,re,subprocess
P=pathlib.Path(__file__).resolve().parent
S='66e4c6cc330c5865a21dd33cac8aeaf6868961e9';T='93103066a5f771c3676408b467a5964147f869e1'
BR='qa/b197-v7-isolated-host-stability-jar-gate-20261228'
def need(x,c):
 if not x:raise ValueError(c)
def git(p,*a):return subprocess.check_output(['git','-C',str(p),*a],text=True).strip()
def filepins(p):
 b=p.read_bytes();return {'bytes':len(b),'sha256':hashlib.sha256(b).hexdigest(),'gitBlob':hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()}
def verify_source(s,stage):
 data=json.loads((P/'overlay-pins.json').read_text())
 need(data['source']==S and data['tree']==T,'OVERLAY_HEADER')
 need(git(s,'rev-parse','HEAD')==S and git(s,'rev-parse','HEAD^{tree}')==T,'SOURCE_IDENTITY')
 paths=set(data['files'])
 need(len(paths)==5 and all(x.startswith('app/src/test/java/io/weave/client/') and '..' not in x.split('/') for x in paths),'ONLY_HOST_TEST_PATHS')
 changed=set(filter(None,git(s,'diff','--cached','--name-only','HEAD','--').splitlines()))
 need(changed==(paths if stage=='new' else set()) and not git(s,'diff','--name-only','--') and not git(s,'ls-files','--others','--exclude-standard'),'EXACT_CHANGED_PATHS')
 for name,pair in data['files'].items():
  f=s/name;expected=pair[stage]
  need(not f.is_symlink(),'SYMLINK')
  if expected is None:need(not f.exists(),'ABSENT_PATH')
  else:need(f.is_file() and filepins(f)==expected,'OVERLAY_PIN:'+name)
 return {'source':S,'tree':T,'stage':stage,'paths':sorted(paths)}
def scope(s,c,env):
 need(env.get('GITHUB_REPOSITORY')=='sundaysebasidian-byte/weave-client' and env.get('GITHUB_REPOSITORY_ID')=='1335945585' and env.get('GITHUB_REPOSITORY_OWNER_ID')=='292981763' and env.get('GITHUB_REF')=='refs/heads/'+BR and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1','SCOPE')
 event=json.loads(pathlib.Path(env['GITHUB_EVENT_PATH']).read_text())
 need(event.get('ref_type')=='branch' and event.get('ref')==BR,'CREATE_EVENT')
 h=env.get('GITHUB_SHA','');need(re.fullmatch('[a-f0-9]{40}',h) and re.fullmatch('[1-9][0-9]{0,19}',env.get('GITHUB_RUN_ID','')),'RUN_ID')
 need(git(c,'rev-parse','HEAD')==h and git(c,'show','-s','--format=%P','HEAD')==S,'CONTROLLER_ANCESTRY')
 roster=set((P/'control-roster.txt').read_text().splitlines())
 changes=git(c,'diff','--name-status','HEAD^','HEAD','--').splitlines()
 need(set(changes)=={'A\t'+n for n in roster} and len(changes)==len(roster),'CONTROLLER_ONLY_ADDITIONS')
 need(not git(c,'status','--porcelain') and not (s/'app/build').exists(),'CLEAN_INITIAL')
 return verify_source(s,'old')
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('mode',choices=['scope','old','new']);p.add_argument('source',type=pathlib.Path);p.add_argument('--control',type=pathlib.Path);a=p.parse_args()
 print(json.dumps(scope(a.source,a.control,os.environ) if a.mode=='scope' else verify_source(a.source,a.mode),sort_keys=True))
