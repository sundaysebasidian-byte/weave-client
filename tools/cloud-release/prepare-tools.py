#!/usr/bin/env python3
"""Only pinned official build-tools binaries for actual APK static verification."""
from pathlib import Path
import hashlib,os,shutil,sys,urllib.request,zipfile
URL='https://dl.google.com/android/repository/build-tools_r36_linux.zip';SIZE=63737259;SHA='5d9ac77fb6ff43d9da518a337b4fcf8f9097113df531d99ccefe80ef7ce8250b'
FILES={'android-16/aapt2':('aapt2','1a6a396b9cd071f7040071fdd108718cb98c3c9f4960044f373b288993d19eb7'),'android-16/zipalign':('zipalign','c5f559e946de5a9e7d58792181db20383b228877812136bc469d97ae00a43b0a'),'android-16/lib/apksigner.jar':('apksigner.jar','3716d9311e55d2b0918a2fd9d54ba9e406c5f6abeea700b287f11259bc163dec'),'android-16/lib64/libc++.so':('lib64/libc++.so','96a19cd2154a4423a61f8444e5d3148a608fa3033bc1a22285d19855a950d05a')}
class NoRedirect(urllib.request.HTTPRedirectHandler):
 def redirect_request(self,*a,**k):return None
def need(x):
 if not x:raise ValueError('exact official build-tools HOLD')
def pin(p,h):
 with p.open('rb') as f:need(hashlib.file_digest(f,'sha256').hexdigest()==h)
def prepare(root,local=None):
 root.mkdir(mode=0o700);p=root/'build-tools.zip'
 if local is not None:shutil.copyfile(local,p)
 else:
  with urllib.request.build_opener(NoRedirect()).open(urllib.request.Request(URL,headers={'User-Agent':'Weave-release'}),timeout=90) as r,p.open('xb') as f:
   need(r.status==200 and r.geturl()==URL);n=0
   while b:=r.read(1<<20):n+=len(b);need(n<=SIZE);f.write(b)
 need(p.stat().st_size==SIZE);pin(p,SHA)
 with zipfile.ZipFile(p) as z:
  need(len(z.namelist())==len(set(z.namelist())) and z.testzip() is None)
  for n,(name,h) in FILES.items():
   q=root/name;q.parent.mkdir(parents=True,exist_ok=True)
   with z.open(n) as a,q.open('xb') as b:shutil.copyfileobj(a,b,1<<20)
   pin(q,h);q.chmod(0o700 if name in ('aapt2','zipalign') else 0o600)
 p.unlink()
if __name__=='__main__':prepare(Path(sys.argv[1]))
