#!/usr/bin/env python3
"""Compact unsigned-only artifact built from current official existing ARM release output; no signing."""
import argparse,hashlib,importlib.util,json,os,re,shutil,stat,subprocess,zipfile
from pathlib import Path
PROD_PKG='io.weave.client.next'
spec=importlib.util.spec_from_file_location('provenance',Path(__file__).resolve().parent/'arm-managed-controller'/'checkout-provenance.py');C=importlib.util.module_from_spec(spec);spec.loader.exec_module(C)
def need(x,m):
 if not x:raise ValueError(m)
def sha(p):
 with p.open('rb') as f:return hashlib.file_digest(f,'sha256').hexdigest()
def command(x,cwd=None):return subprocess.check_output(list(map(str,x)),cwd=cwd,text=True,timeout=45).strip()
def apk(p,aapt,align):
 need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=100_000_000,'exact release APK bound')
 b=command([aapt,'dump','badging',p]);m=re.search(r"(?m)^package: name='([^']+)' versionCode='([0-9]+)' versionName='([^']+)'",b);need(m and m[1]==PROD_PKG and int(m[2])>0 and re.fullmatch(r'0\.8\.[0-9]+',m[3]) and "native-code: 'arm64-v8a'" in b and 'application-debuggable' not in b,'exact production package/ARM64 only')
 command([align,'-c','-P','16','-v','4',p]);
 with zipfile.ZipFile(p) as z:
  rows=z.infolist();names=[x.filename for x in rows];need(len(names)==len(set(names))<15000 and sum(x.file_size for x in rows)<=512*1024**2 and z.testzip() is None,'bounded exact ZIP');need(not any(re.fullmatch(r'META-INF/(?:MANIFEST\.MF|[^/]+\.(?:SF|RSA|DSA|EC))',x,re.I) for x in names),'existing signing metadata');
  with p.open('rb') as f:
   if z.start_dir>=16:f.seek(z.start_dir-16);need(f.read(16)!=b'APK Sig Block 42','existing signing block')
  libs=[n for n in names if n.startswith('lib/') and n.endswith('.so')];need(len(libs)==5 and all(re.fullmatch(r'lib/arm64-v8a/[^/]+\.so',n) for n in libs),'five exact native library ABI paths');native={}
  for n in libs:
   with z.open(n) as f:
    h=f.read(20);need(len(h)==20 and h[:6]==b'\x7fELF\x02\x01' and int.from_bytes(h[18:20],'little')==183,'actual AArch64 ELF');digest=hashlib.sha256(h)
    while chunk:=f.read(1<<20):digest.update(chunk)
   native[n]=digest.hexdigest()
 return {'package':m[1],'version':int(m[2]),'version_name':m[3],'abi':'arm64-v8a','sha256':sha(p),'size':p.stat().st_size,'native_libs':native,'unsigned':True,'production_key_accessed':False}
if __name__=='__main__':
 a=argparse.ArgumentParser();a.add_argument('--apk',type=Path,required=True);a.add_argument('--build-receipt',type=Path,required=True);a.add_argument('--head',required=True);a.add_argument('--out',type=Path,required=True);a=a.parse_args();need(os.getenv('GITHUB_ACTIONS')=='true' and os.getenv('GITHUB_RUN_ATTEMPT')=='1' and re.fullmatch(r'[0-9a-f]{40}',a.head),'official run first attempt');checkout,tree,parent=C.verify_release_checkout(Path.cwd(),a.head,os.environ);run=os.environ['GITHUB_RUN_ID'];need(re.fullmatch(r'[1-9][0-9]{8,15}',run),'actual CI run');bt=Path(os.environ['ANDROID_HOME'])/'build-tools/36.0.0';m=apk(a.apk,bt/'aapt2',bt/'zipalign');raw=a.build_receipt.read_text();lines=raw.splitlines();need(dict(x.split('=',1) for x in lines[:4])=={'commit':checkout,'tree':tree,'workflow_run':run,'run_attempt':'1'} and m['sha256']+'  '+str(a.apk) in lines,'existing final release build receipt matches');a.out.mkdir(mode=0o700);dst=a.out/'unsigned.apk';shutil.copyfile(a.apk,dst);need(sha(dst)==m['sha256'] and dst.stat().st_size==m['size'],'same existing bytes');(a.out/'signing-manifest.json').write_text(json.dumps({'schema':'weave-signing-intake-v1','package':m['package'],'abi':m['abi'],'version':m['version'],'head':a.head,'tree':tree,'apk_sha256':m['sha256'],'apk_size':m['size'],'source_run':int(run),'checkout_commit':checkout,'checkout_parents':parent},sort_keys=True,separators=(',',':'))+'\n');print('same existing unsigned ARM release bytes',m['version'],m['sha256'],m['size'])
