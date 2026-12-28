#!/usr/bin/env python3
"""Deterministic exact Git-blob source archive; no checkout/export EOL transforms."""
import gzip,hashlib,pathlib,re,subprocess,tarfile

def write(out,commit,src=None,gitdir=None):
 if bool(src)==bool(gitdir):raise ValueError('SOURCE_ARCHIVE_LOCATION')
 base=['git']+(['--git-dir='+str(gitdir)] if gitdir else []);where=str(src) if src else None
 raw=subprocess.check_output(base+['ls-tree','-rz',commit],cwd=where,timeout=15);rows=[]
 for line in raw.split(b'\0'):
  if not line:continue
  header,name=line.split(b'\t',1);mode,kind,digest=header.split(b' ')
  if mode not in (b'100644',b'100755') or kind!=b'blob' or not re.fullmatch(rb'[0-9a-f]{40}',digest):raise ValueError('SOURCE_ARCHIVE_BLOB')
  n=name.decode('utf-8');p=pathlib.PurePosixPath(n)
  if p.is_absolute() or p.as_posix()!=n or any(v in ('.','..','.git') for v in p.parts) or '\\' in n:raise ValueError('SOURCE_ARCHIVE_PATH')
  rows.append((mode,digest,n))
 if not 0<len(rows)<=4000 or len({n for _,_,n in rows})!=len(rows):raise ValueError('SOURCE_ARCHIVE_ROSTER')
 proc=subprocess.Popen(base+['cat-file','--batch'],cwd=where,stdin=subprocess.PIPE,stdout=subprocess.PIPE)
 total=0
 class Reader:
  def __init__(self,stream,size):self.stream=stream;self.hash=hashlib.sha1(b'blob '+str(size).encode()+b'\0');self.count=0
  def read(self,n):
   b=self.stream.read(n);self.hash.update(b);self.count+=len(b);return b
 try:
  with out.open('xb') as f,gzip.GzipFile(filename='',mode='wb',fileobj=f,mtime=0,compresslevel=6) as gz,tarfile.open(fileobj=gz,mode='w|',format=tarfile.PAX_FORMAT) as z:
   for mode,digest,n in rows:
    proc.stdin.write(digest+b'\n');proc.stdin.flush();head=proc.stdout.readline(128);m=re.fullmatch(rb'([0-9a-f]{40}) blob ([0-9]+)\n',head)
    if not m or m.group(1)!=digest:raise ValueError('SOURCE_ARCHIVE_OBJECT_HEADER')
    size=int(m.group(2));total+=size
    if size>256*1024*1024 or total>2*1024**3:raise ValueError('SOURCE_ARCHIVE_OBJECT_SIZE')
    info=tarfile.TarInfo('weave-client/'+n);info.mode=0o755 if mode==b'100755' else 0o644;info.size=size;info.mtime=0;info.uid=info.gid=0
    reader=Reader(proc.stdout,size);z.addfile(info,reader)
    if reader.count!=size or reader.hash.hexdigest().encode()!=digest or proc.stdout.read(1)!=b'\n':raise ValueError('SOURCE_ARCHIVE_OBJECT_HASH')
  proc.stdin.close()
  if proc.wait(timeout=30)!=0:raise ValueError('SOURCE_ARCHIVE_CAT_FILE')
 finally:
  if proc.poll() is None:proc.kill();proc.wait()
 return len(rows)
