#!/usr/bin/env python3
"""Capture the two original B197 suites without discarding the third legitimate benchmark.
Complete only for the exact 3-class Gradle glob; old reader executes unchanged on the two-class view.
Raw capture (even incomplete) is evidence, not a host/release approval.
"""
import argparse,hashlib,json,os,pathlib,re,stat
OLD={
 'TEST-io.weave.client.benchmark.Android197HostBenchmarkTest.xml',
 'TEST-io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest.xml',
}
ADDED='TEST-io.weave.client.benchmark.Android197AdditionalHostBenchmarkTest.xml'
EXPECTED=OLD|{ADDED}
PATTERN='TEST-*Android197*BenchmarkTest.xml'
MAX=2_000_000
INDEX='legacy-host-capture.json'
SUMS='SHA256SUMS'
def need(ok,code):
 if not ok:raise ValueError(code)
def hashb(b):return hashlib.sha256(b).hexdigest()
def bound(commit,tree,run,attempt):
 need(re.fullmatch('[0-9a-f]{40}',commit) is not None and re.fullmatch('[0-9a-f]{40}',tree) is not None and re.fullmatch('[1-9][0-9]{0,19}',run) is not None and attempt=='1','LEGACY_HOST_BINDING')
 return {'commit':commit,'tree':tree,'runId':run,'attempt':1}
def safe_file(path):
 fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK)
 try:
  a=os.fstat(fd);need(stat.S_ISREG(a.st_mode) and 0<a.st_size<=MAX,'LEGACY_HOST_XML_SIZE_OR_TYPE')
  with os.fdopen(fd,'rb',closefd=False) as f:
   b=f.read(MAX+1)
  z=os.fstat(fd);need(len(b)==a.st_size==z.st_size and a.st_mtime_ns==z.st_mtime_ns and a.st_ino==z.st_ino and a.st_dev==z.st_dev,'LEGACY_HOST_XML_CHANGED')
  return b
 finally:os.close(fd)
def parse_json(p):
 def unique(items):
  d={}
  for k,v in items:need(k not in d,'LEGACY_DUP_KEY');d[k]=v
  return d
 return json.loads(safe_file(p).decode('utf-8'),object_pairs_hook=unique)
def capture(root,out,binding):
 need(not out.exists(),'LEGACY_HOST_DEST_EXISTS')
 out.mkdir(mode=0o700)
 need(not root.is_symlink(),'LEGACY_HOST_REPORT_DIR_SYMLINK')
 paths=list(root.glob(PATTERN)) if root.is_dir() else []
 # Only safe class filenames can be represented in the public receipt; unknown invalid names count against exactness.
 roster=sorted(p.name for p in paths if re.fullmatch('[A-Za-z0-9_.-]{1,200}',p.name))
 malformed=len(paths)-len(roster)
 files={}
 for n in sorted(OLD):
  p=root/n
  if not p.exists() and not p.is_symlink():continue
  try:b=safe_file(p)
  except (OSError,ValueError):continue
  with (out/n).open('xb') as f:f.write(b)
  files[n]={'bytes':len(b),'sha256':hashb(b)}
 extra=None
 try:
  b=safe_file(root/ADDED);extra={'bytes':len(b),'sha256':hashb(b)}
 except (OSError,ValueError):pass
 completeness=malformed==0 and set(roster)==EXPECTED and set(files)==OLD and extra is not None
 receipt={'schema':'B197-original-host-raw-v1','binding':binding,'observedSafeRoster':roster,'malformedRosterCount':malformed,'additionalSuitePin':extra,'captured':files,'missingOriginals':sorted(OLD-set(files)),'completeExactRoster':completeness,'releaseReady':False}
 with (out/SUMS).open('x') as f:f.write(''.join(v['sha256']+'  '+k+'\n' for k,v in sorted(files.items())))
 with (out/INDEX).open('x') as f:f.write(json.dumps(receipt,indent=2,sort_keys=True)+'\n')
 return verify(out,binding)
def _empty_sums(path):
 a=path.lstat();need(stat.S_ISREG(a.st_mode) and a.st_size==0,'LEGACY_HOST_EMPTY_SUMS');return ''
def verify(out,binding):
 need(out.is_dir() and not out.is_symlink(),'LEGACY_HOST_DIR')
 r=parse_json(out/INDEX)
 need(set(r)=={'schema','binding','observedSafeRoster','malformedRosterCount','additionalSuitePin','captured','missingOriginals','completeExactRoster','releaseReady'} and r['schema']=='B197-original-host-raw-v1' and r['binding']==binding and r['releaseReady'] is False,'LEGACY_HOST_RECEIPT')
 roster=r['observedSafeRoster'];m=r['malformedRosterCount'];files=r['captured']
 need(type(roster) is list and roster==sorted(set(roster)) and all(type(k) is str and re.fullmatch('[A-Za-z0-9_.-]{1,200}',k) for k in roster),'LEGACY_HOST_OBSERVED_ROSTER')
 need(type(m) is int and m>=0 and type(files) is dict and set(files)<=OLD,'LEGACY_HOST_RAW_SCOPE')
 need(set(p.name for p in out.iterdir())==set(files)|{INDEX,SUMS},'LEGACY_HOST_CAPTURED_FILES')
 for n,x in files.items():
  b=safe_file(out/n);need(x=={'bytes':len(b),'sha256':hashb(b)},'LEGACY_HOST_XML_PIN')
 need((safe_file(out/SUMS).decode('utf-8') if files else _empty_sums(out/SUMS))==''.join(v['sha256']+'  '+k+'\n' for k,v in sorted(files.items())),'LEGACY_HOST_SUM_ROSTER')
 extra=r['additionalSuitePin'];need(extra is None or (type(extra) is dict and set(extra)=={'bytes','sha256'} and type(extra['bytes']) is int and 0<extra['bytes']<=MAX and re.fullmatch('[0-9a-f]{64}',extra['sha256']) is not None),'LEGACY_HOST_ADDITIONAL_PIN')
 complete=m==0 and set(roster)==EXPECTED and set(files)==OLD and extra is not None
 need(type(r['completeExactRoster']) is bool and r['completeExactRoster']==complete and r['missingOriginals']==sorted(OLD-set(files)),'LEGACY_HOST_COMPLETENESS')
 return r
def assert_additional(receipt,path):
 b=safe_file(path);need(receipt['completeExactRoster'] is True and receipt['additionalSuitePin']=={'bytes':len(b),'sha256':hashb(b)},'LEGACY_HOST_ADDITIONAL_RAW_LINK')
def main():
 p=argparse.ArgumentParser();p.add_argument('--reports',type=pathlib.Path);p.add_argument('--out',required=True,type=pathlib.Path);p.add_argument('--commit',required=True);p.add_argument('--tree',required=True);p.add_argument('--run',required=True);p.add_argument('--attempt',required=True);p.add_argument('--preserve-only',action='store_true');p.add_argument('--additional-xml',type=pathlib.Path)
 a=p.parse_args();b=bound(a.commit,a.tree,a.run,a.attempt)
 if a.out.exists():need(a.preserve_only,'LEGACY_HOST_NO_OVERWRITE');r=verify(a.out,b)
 else:need(a.reports is not None,'LEGACY_HOST_REPORTS_REQUIRED');r=capture(a.reports,a.out,b)
 if a.additional_xml is not None:assert_additional(r,a.additional_xml)
 print('LEGACY_HOST_RAW_CAPTURE',json.dumps({'completeExactRoster':r['completeExactRoster'],'originals':len(r['captured']),'missing':r['missingOriginals']},sort_keys=True))
 if not a.preserve_only:need(r['completeExactRoster'],'LEGACY_HOST_FULL_ROSTER')
if __name__=='__main__':main()
