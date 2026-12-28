#!/usr/bin/env python3
"""Strict local parser of actual Kotlin test XML; no timing claim by schema alone."""
import argparse,collections,hashlib,json,pathlib,re,statistics as S,xml.etree.ElementTree as ET
NAME='io.weave.client.core.diagnostics.Android197TrafficRollbackDiagnosticTest'
METHOD='actualLockedKotlinPairedTraffic'
LABELS=('prior-rollback','rollback-retired')
def need(ok,code):
 if not ok:raise ValueError(code)
def parse(p):
 need(p.is_file() and not p.is_symlink() and 0<p.stat().st_size<=2*1024*1024,'XML_FILE')
 raw=p.read_bytes();need(b'<!DOCTYPE' not in raw.upper() and b'<!ENTITY' not in raw.upper(),'XML_DTD')
 t=ET.fromstring(raw);need(t.tag=='testsuite' and t.get('name')==NAME and all(t.get(k)==v for k,v in {'tests':'1','failures':'0','errors':'0','skipped':'0'}.items()),'XML_SUITE')
 cases=t.findall('testcase');need(len(cases)==1 and cases[0].get('classname')==NAME and cases[0].get('name')==METHOD and not list(cases[0]),'TESTCASE')
 streams=t.findall('system-out');need(len(streams)==1,'OUTPUT')
 rows=collections.defaultdict(dict);marker=0
 for line in (streams[0].text or '').splitlines():
  if line.startswith('B197-E-V2-PARITY'):
   need(line=='B197-E-V2-PARITY orderedFrames=360 variants=3','PARITY_MARKER');marker+=1
  elif line.startswith('B197-E-V2-ROW'):
   m=re.fullmatch(r'B197-E-V2-ROW (prior-rollback|rollback-retired) (128|512|4096) ([1-9][0-9]?) (old|new) (\d+,\d+,\d+,\d+) (\d+,\d+,\d+,\d+)',line);need(m,'RAW_ROW');label,n,k,first,a,b=m.groups();n=int(n);k=int(k);a=tuple(map(int,a.split(',')));b=tuple(map(int,b.split(',')))
   need(1<=k<=60 and first==('old' if k%2==0 else 'new') and k not in rows[label,n],'PAIR_SEQUENCE')
   need(all(0<x[0]<=120_000_000_000 and 0<x[1]<=120_000_000_000 and 0<=x[2]<=2**40 and 0<=x[3]<=10000 for x in (a,b)),'RAW_BOUNDS');rows[label,n][k]=(a,b)
  elif line.startswith('B197-E-V2-'):raise ValueError('UNKNOWN_DIAGNOSTIC_ROW')
 need(marker==1 and set(rows)=={(label,n) for label in LABELS for n in (128,512,4096)},'CENSUS')
 out={}
 for key,group in sorted(rows.items()):
  need(set(group)==set(range(1,61)),'PAIR_CENSUS');allpairs=list(group.values());cases={'all':allpairs,'noGC':[p for p in allpairs if p[0][3]==p[1][3]==0]}
  res={}
  for name,x in cases.items():
   m={'pairs':len(x),'gcAffected':60-len(cases['noGC'])}
   for j,k in enumerate(('wallNs','cpuNs','allocatedBytes')):
    a=[v[0][j] for v in x];b=[v[1][j] for v in x];rat=[y/z for z,y in zip(a,b) if z>0]
    m[k]={'priorMedian':S.median(a) if a else None,'currentMedian':S.median(b) if b else None,'pairedMedianRatio':S.median(rat) if rat else None,'currentWins':sum(y<z for z,y in zip(a,b))}
   res[name]=m
  out[f'{key[0]}:{key[1]}']=res
 return {'schema':'B197-E-v2-actual-locked-kotlin-host-diagnostic','xmlSHA256':hashlib.sha256(raw).hexdigest(),'orderedParityFrames':360,'pairedMeasurements':360,'warmFramesPerComparison':60,'results':out,'sourceScope':'Exact corrected production TrafficCounter vs prior literal; QA-only retired dense class renamed from old B197. JVM only, native pending. E optimization withdrawn; no performance improvement inferred by test completion.','releaseReady':False}
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('xml',type=pathlib.Path);p.add_argument('output',type=pathlib.Path);a=p.parse_args();r=parse(a.xml);a.output.open('x').write(json.dumps(r,indent=2,sort_keys=True)+'\n');print('ACTUAL KOTLIN ORDERED PARITY 360; 360 CPU/WALL/ALLOC/GC PAIRS; NATIVE PENDING')
