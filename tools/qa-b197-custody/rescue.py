"""Retain only original same-attempt unsigned APK and mapping on collector failure.
No candidate GO; this deliberately independent check avoids losing actual mapping."""
import argparse,hashlib,json,os,pathlib,re,struct,zipfile
def need(ok):
 if not ok:raise ValueError('RAW_RESCUE_HOLD')
def rescue(root,env):
 need(env.get('GITHUB_REPOSITORY')=='sundaysebasidian-byte/weave-client' and env.get('GITHUB_REF')=='refs/heads/qa/b197-H-ports-host-bridge-release-custody-20261228' and env.get('GITHUB_EVENT_NAME')=='create' and env.get('GITHUB_RUN_ATTEMPT')=='1')
 need(env.get('WEAVE_RELEASE_COMMIT')=='df97afbe4da57db17abe7354fe559e7df3e22206' and env.get('WEAVE_RELEASE_TREE')=='8d87df67aac3e2b5ae9b670e6db3b708f336162a')
 need(re.fullmatch('[1-9][0-9]*',env.get('GITHUB_RUN_ID','')) and re.fullmatch('[a-f0-9]{40}',env.get('GITHUB_SHA','')))
 need({x.name for x in root.iterdir()}=={'unsigned-arm64.apk','mapping.txt'})
 files={}
 for p in sorted(root.iterdir()):
  need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=128*1024*1024)
  with p.open('rb') as f:files[p.name]={'bytes':p.stat().st_size,'sha256':hashlib.file_digest(f,'sha256').hexdigest()}
 # independent structural envelope check; shell also uses official apksigner
 # and aapt2. Never upload any present or malformed signing envelope.
 apk=root/'unsigned-arm64.apk'
 with zipfile.ZipFile(apk) as z,apk.open('rb') as f:
  n=z.namelist();need(0<len(n)<=4096 and len(n)==len(set(n)) and not any(re.fullmatch(r'META-INF/(?:MANIFEST\.MF|[^/]+\.(RSA|DSA|EC|SF))',x,re.I) for x in n))
  need(z.start_dir>=24);f.seek(z.start_dir-16);need(f.read(16)!=b'APK Sig Block 42')
  need(z.testzip() is None)
 with (root/'raw-rescue.json').open('x') as f:json.dump({'schema':'b197-raw-rescue-v1','status':'HOLD_UNVERIFIED_CUSTODY','releaseReady':False,'sourceCommit':env['WEAVE_RELEASE_COMMIT'],'sourceTree':env['WEAVE_RELEASE_TREE'],'workflowCommit':env['GITHUB_SHA'],'runId':env['GITHUB_RUN_ID'],'runAttempt':1,'files':files},f,sort_keys=True,indent=2);f.write('\n')
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('raw_directory',type=pathlib.Path);n=p.parse_args();rescue(n.raw_directory,os.environ)
