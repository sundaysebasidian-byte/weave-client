"""Whitelist only same-run public-source-derived attachments. No signing/device."""
import argparse,hashlib,json,os,shutil
from pathlib import Path
BASE={'unsigned-arm64.apk','mapping.txt','weave-source.tar.gz','exact-source-notice-and-locks.zip','build-custody.json'}
GRAPH={'runtime-variant-provenance.json','observed-runtime-legal.zip'}
NORMAL={'ordinary-arm64-debug.apk','ordinary-android-test.apk'}
PICKER={'picker-arm64-debug.apk','picker-android-test.apk'}
def need(ok): 
 if not ok:raise ValueError('CUSTODY_INDEX_HOLD')
def fs(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def file(p):need(p.is_file() and not p.is_symlink() and p.stat().st_size>0)
def finish(out,fixtures,outcome):
 actual={p.name for p in out.iterdir()}
 need(actual in (BASE,BASE|GRAPH));data=json.loads((out/'build-custody.json').read_text('utf-8'))
 need((data['captureStatus']=='SINGLE_BUILD_RECEIPT_CAPTURED')==(GRAPH<=actual))
 need(set(data['files'])==actual-{'build-custody.json'})
 for n,m in data['files'].items():
  p=out/n;file(p);need(p.stat().st_size==m['bytes'] and fs(p)==m['sha256'])
 need(outcome in ('success','failure','skipped','cancelled'))
 generated={p.name for p in fixtures.iterdir()}
 needed=NORMAL|PICKER if outcome=='success' else NORMAL
 # Any incomplete picker is not silently classified as a successful pair.
 need(needed<=generated and generated<=NORMAL|PICKER)
 for n in needed:
  p=fixtures/n;file(p);shutil.copyfile(p,out/n)
 manifest={}
 for p in sorted(out.iterdir()):
  file(p);manifest[p.name]={'bytes':p.stat().st_size,'sha256':fs(p)}
 with (out/'artifact-index.json').open('x') as f:json.dump({'schema':'b196-custody-attachment-index-v1','run':data['build'],'pickerOutcome':outcome,'files':manifest,'nativeExecutionClaimed':False,'releaseReady':False},f,indent=2,sort_keys=True);f.write('\n')
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('out',type=Path);p.add_argument('fixtures',type=Path);a=p.parse_args();finish(a.out,a.fixtures,os.environ['WEAVE_PICKER_OUTCOME'])
