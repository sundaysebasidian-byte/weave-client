#!/usr/bin/env python3
"""Reuse exact installed SDK; fetch only pinned ECJ (or official pinned SDK archive if installed bytes differ)."""
import hashlib,json,os,shutil,urllib.request,zipfile
from pathlib import Path
P=Path(__file__).resolve().parent
pins=json.loads((P/'tool-pins.json').read_text())
def need(x):
 if not x:raise ValueError('exact controller toolkit HOLD')
def pin(p):
 if not p.is_file() or p.is_symlink():return None
 with p.open('rb') as f:return {'bytes':p.stat().st_size,'sha256':hashlib.file_digest(f,'sha256').hexdigest()}
def fetch(url,p,expected):
 req=urllib.request.Request(url,headers={'User-Agent':'Weave pinned Android build'})
 with urllib.request.urlopen(req,timeout=45) as r,p.open('xb') as out:
  need(r.geturl()==url and r.status==200);n=0
  while b:=r.read(1<<20):n+=len(b);need(n<=expected['bytes']);out.write(b)
 need(pin(p)==expected)
def ensure(dst,installed,archive=None,member=None):
 q=out/dst;q.parent.mkdir(exist_ok=True)
 if pin(installed)==pins[dst]:shutil.copyfile(installed,q)
 else:
  path,url,expected=archive
  if not path.exists():fetch(url,path,expected)
  need(pin(path)==expected)
  with zipfile.ZipFile(path) as z:
   x=z.getinfo(member);need(x.file_size==pins[dst]['bytes'])
   with z.open(x) as src,q.open('xb') as dstf:shutil.copyfileobj(src,dstf,1<<20)
 need(pin(q)==pins[dst]);q.chmod(0o755 if dst in ('aapt2','zipalign') else 0o644)
if __name__=='__main__':
 import sys
 out=Path(sys.argv[1]);out.mkdir(mode=0o700);android=Path(os.environ['ANDROID_HOME']);bt=android/'build-tools/36.0.0';plat=android/'platforms/android-37.0';
 build=(out/'build-tools.zip','https://dl.google.com/android/repository/build-tools_r36_linux.zip',{'bytes':63737259,'sha256':'5d9ac77fb6ff43d9da518a337b4fcf8f9097113df531d99ccefe80ef7ce8250b'});platform=(out/'platform.zip','https://dl.google.com/android/repository/platform-37.0_r02.zip',{'bytes':67281901,'sha256':'840b23e827f96e64aea4c89a1194aac3dc5f6bad37edb231c5c795d890330e8d'})
 for n,member in [('aapt2','aapt2'),('zipalign','zipalign'),('apksigner.jar','lib/apksigner.jar'),('d8.jar','lib/d8.jar'),('lib64/libc++.so','lib64/libc++.so')]:ensure(n,bt/member,build,'android-16/'+member)
 ensure('android.jar',plat/'android.jar',platform,'android-37.0/android.jar');fetch('https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.42.0/ecj-3.42.0.jar',out/'ecj-3.42.0.jar',pins['ecj-3.42.0.jar']);print('exact controller SDK tools ready; no global installation')
