"""Fail before native build if any executable driver or app overlay has a stale QA ref."""
from pathlib import Path
import argparse,hashlib,json,re
REF=re.compile(r'refs/heads/windows/qa-[A-Za-z0-9][A-Za-z0-9/_-]*')
REQUIRED=('Invoke-NativeBatch273Preflight.ps1','Invoke-NativeBatch273QA.ps1','Invoke-NativeBatch278Core.ps1','Invoke-NativeBatch278WithIpv6Seed.ps1','Prepare-ReusedOrdinaryForContinuation.ps1','Test-TrafficUiCase.ps1','Test-TypedRefreshUiCase.ps1','aggregate-native-raw.py','native_shard_join.py')
APP={'typed':'TypedRefreshUiQa.cs','traffic':'TrafficUiQa.cs'}
def need(ok,why):
 if not ok:raise ValueError(why)
def read(f,cap=2_000_000):
 need(f.is_file() and not f.is_symlink() and 0<f.stat().st_size<=cap,'exact bounded regular file '+f.name)
 return f.read_bytes()
def refs(s):return REF.findall(s)
def check(qa,workflow,expected,applied=None,kind=None):
 need(type(expected)is str and REF.fullmatch(expected) is not None,'exact isolated QA expected ref')
 m=json.loads(read(qa/'source-pins.json',262144));need(m.get('pushRef')==expected,'authoritative source manifest ref')
 branch=expected.removeprefix('refs/heads/')
 w=read(workflow).decode('utf-8');need(w.count("branches: ['"+branch+"']")==1 and refs(w) and set(refs(w))=={expected},'exact workflow branch and all guarded refs')
 census={}
 for f in sorted(list(qa.glob('*.ps1'))+list(qa.glob('*.py'))):
  found=refs(read(f).decode('utf-8'))
  if found:
   need(set(found)=={expected},'stale or foreign executable QA ref '+f.name);census[f.name]=len(found)
 need(set(REQUIRED)<=set(census),'missing required executable QA ref binding')
 for k in APP:
  f=qa/(k+'-overlay.patch');s=read(f).decode('utf-8')
  added=[line[1:]for line in s.splitlines()if line.startswith('+')and not line.startswith('+++')]
  admitted=[r for line in added for r in refs(line)]
  guard=[line for line in added if 'Environment.GetEnvironmentVariable("GITHUB_REF")'in line]
  need(admitted==[expected] and len(guard)==1 and refs(guard[0])==[expected],'stale/missing/duplicate actual '+k+' app overlay guard')
  census[f.name]=1
 if applied is not None:
  need(kind in APP and applied.is_dir() and not applied.is_symlink(),'exact applied source kind/root')
  n='windows/src/Weave.Windows/'+APP[kind];f=applied/n;raw=read(f);text=raw.decode('utf-8')
  found=refs(text);guard=[line for line in text.splitlines()if 'Environment.GetEnvironmentVariable("GITHUB_REF")'in line]
  need(found==[expected] and len(guard)==1 and refs(guard[0])==[expected],'actual reapplied '+kind+' app ref')
  rows=[x for x in m['overlays'][kind]['pins']if x['path']==n];g=hashlib.sha1(b'blob '+str(len(raw)).encode()+b'\0'+raw).hexdigest()
  need(len(rows)==1 and rows[0]['newBytes']==len(raw) and rows[0]['newSHA256']==hashlib.sha256(raw).hexdigest() and rows[0]['newGit']==g,'actual reapplied app source raw pin')
 return dict(scope='source ref census, applied source when requested; no native case credit',ref=expected,workflowRefCount=len(refs(w)),executableCensus=census,appliedKind=kind,appliedExact=applied is not None)
def main():
 p=argparse.ArgumentParser()
 p.add_argument('--qa',type=Path,required=True);p.add_argument('--workflow',type=Path,required=True);p.add_argument('--expected',required=True);p.add_argument('--applied',type=Path);p.add_argument('--kind',choices=tuple(APP))
 a=p.parse_args();need((a.applied is None)==(a.kind is None),'applied kind/root pair')
 print(json.dumps(check(a.qa,a.workflow,a.expected,a.applied,a.kind),sort_keys=True))
if __name__=='__main__':main()
