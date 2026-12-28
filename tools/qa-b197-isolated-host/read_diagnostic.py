#!/usr/bin/env python3
import argparse, collections, hashlib, importlib.util, json, pathlib, re, statistics, sys, tempfile
from xml.etree import ElementTree as ET
import read_ported_host as P
L={
'io.weave.client.benchmark.Android197HostBenchmarkTest':('legacy-host','pairedHostBenchmarks',{'policy-A','observe-B','connection-copy-D','owner-capacity-F','stable-snapshot-G','plain-redactor-J','mixed-redactor-J'}),
'io.weave.client.core.diagnostics.Android197TrafficBenchmarkTest':('legacy-traffic','pairedTrafficAggregation',{'traffic-counter-E-4096','traffic-counter-E-128'})}
PORT_ORDER=['throughput-48-4','throughput-48-48','throughput-1024-12','throughput-8192-16','traffic-rank-0','traffic-rank-1','traffic-rank-12','traffic-rank-419','traffic-rank-420','traffic-rank-421','traffic-rank-3600','traffic-rank-420-high-unique','traffic-rank-420-all-unique','traffic-rank-3600-high-unique','traffic-rank-3600-all-unique']
LOOPS=dict(zip(PORT_ORDER,[800,800,250,70,1200,1200,1200,250,250,250,50,80,80,15,15]))
DECS={l+'-'+str(n) for l in ('normal','wide','mixed') for n in (16,256,4096)}
PROC=re.compile(r'BUILD197-DIAG-PROCESS role=([a-z-]+) fork=([123]) pid=([0-9]+) start=([0-9]+) worker=([0-9]+) warmup=([0-9]+)')
PAIR=re.compile(r'BUILD197-DIAG-(PORT|LEGACY) ([A-Za-z0-9-]+) old=([0-9,;\-]+) new=([0-9,;\-]+)')
DEC=re.compile(r'BUILD197-DIAG-DECODER ([a-z]+-[0-9]+) ([0-9]+) (old|new) old=([0-9,\-]+) new=([0-9,\-]+)')
def need(x,c):P.need(x,c)
CLASS_JARS={":app:bundleDebugClassesToCompileJar",":app:bundleDebugClassesToRuntimeJar"}
JAR_TYPE="com.android.build.gradle.internal.feature.BundleAllClasses"
FORBIDDEN=re.compile(r'lint|assemble|r8|minify|connected|bundle|package.*apk|cmake|externalnativebuild|mergenativelib|mergedebugnativelib|mergereleasenativelib|strip.*debugsymbols')
FORBIDDEN_PACKAGE={":app:packageDebug",":app:packageRelease",":app:packageDebugAndroidTest"}
def check_graph(tasks):
    graph={}
    for t in tasks:
        if not t.startswith('BUILD197-DIAG-TASK-GRAPH '):continue
        m=re.fullmatch(r'BUILD197-DIAG-TASK-GRAPH (:[A-Za-z0-9:_\[\]-]+) ([A-Za-z0-9_.$]+)',t)
        need(m and m[1] not in graph,'TASK_GRAPH_ROSTER')
        graph[m[1]]=m[2]
    need(':app:testDebugUnitTest' in graph,'TASK_GRAPH_TEST_MISSING')
    for name,kind in graph.items():
        if name in CLASS_JARS:need(kind==JAR_TYPE,'WRONG_CLASS_JAR_TYPE')
        else:need(name not in FORBIDDEN_PACKAGE and not FORBIDDEN.search(name.lower()),'FORBIDDEN_BUILD_TASK')
    return graph

def rows(s,n,k):
 out=[list(map(int,p.split(','))) for p in s.split(';')]
 need(len(out)==n and all(len(x)==k and min(x[:2])>0 and all(v>=0 for v in x[2:4]) and (k!=5 or x[4]>=-1) for x in out),'ROW')
 return out
def process(text,fork,role,warm):
 candidates=[x for x in text.splitlines() if x.startswith('BUILD197-DIAG-PROCESS')]
 need(len(candidates)==1,'EXACT_PROCESS_HEADER')
 m=PROC.fullmatch(candidates[0]);need(m is not None,'PROCESS_FORMAT')
 r,f,p,s,w,n=m.groups();need((r,f,n)==(role,str(fork),str(warm)) and min(int(p),int(s),int(w))>0,'PROCESS_BINDING')
 return {'role':r,'fork':fork,'pid':int(p),'startMillis':int(s),'worker':int(w),'warmupPairs':int(n)}
def raw_records(text,kind,labels):
 rs={}
 for line in text.splitlines():
  if not line.startswith('BUILD197-DIAG-'+kind):continue
  m=PAIR.fullmatch(line);need(m and m[1]==kind and m[2] in labels and m[2] not in rs,'PAIR_ROSTER')
  rs[m[2]]=list(zip(rows(m[3],40,5),rows(m[4],40,5)))
 need(set(rs)==set(labels),'COMPLETE_PAIR_ROSTER');return rs
def prior_records(text,prefix,k):
 rs={}
 for x in text.splitlines():
  if not x.startswith(prefix+' '):continue
  m=re.fullmatch(re.escape(prefix)+r' ([A-Za-z0-9-]+) old=([0-9,;]+) new=([0-9,;]+)',x);need(m and m[1] not in rs,'ORIGINAL_RAW_ROSTER')
  a=[list(map(int,p.split(','))) for p in m[2].split(';')];b=[list(map(int,p.split(','))) for p in m[3].split(';')]
  need(len(a)==len(b)==40 and all(len(p)==k and min(p)>=0 for p in a+b),'ORIGINAL_ROW')
  rs[m[1]]=list(zip(a,b))
 return rs
def verify_equal(raw,original,kind):
 need(set(raw)==set(original),'ORIGINAL_LABELS')
 idx=[0,1,2,3] if kind=='PORT' else [1,2]
 for l,ps in raw.items():
  need([tuple([x[j] for j in idx] for x in p) for p in ps]==original[l],'ORIGINAL_VALUE_CROSSCHECK')
def decoder(rawout,rawerr):
 P.decoder_records(rawout,rawerr)
 orig={}
 for line in rawout.splitlines():
  v=line.split(',')
  if len(v)==12 and v[0]=='0':
   label=v[1]+'-'+v[2];i=int(v[4]);a,b,c,d,e,f=map(int,v[6:])
   orig[label,i]=([a,c,b],[d,f,e])
 out={}
 for line in rawerr.splitlines():
  if not line.startswith('BUILD197-DIAG-DECODER'):continue
  m=DEC.fullmatch(line);need(m,'DECODER_EXTRA_FORMAT');l,i,order=m[1],int(m[2]),m[3]
  need(l in DECS and 0<=i<60 and (order=='old')==(i%2==0),'DECODER_EXTRA_ORDER')
  x,y=rows(m[4],1,5)[0],rows(m[5],1,5)[0]
  need(orig.get((l,i))==(x[:3],y[:3]),'DECODER_RAW_CROSSCHECK');g=out.setdefault(l,{})
  need(i not in g,'DECODER_DUPLICATE');g[i]=(x,y)
 need(set(out)==DECS and all(set(g)==set(range(60)) for g in out.values()),'DECODER_COMPLETE')
 return {'decoder-'+k:[g[i] for i in range(60)] for k,g in out.items()}
def stats(ps,label):
 allidx=list(range(len(ps)));ng=[i for i,(a,b) in enumerate(ps) if a[3]==b[3]==0]
 need(len(ng)>=20,'INSUFFICIENT_NO_GC_PAIRS')
 loops=LOOPS.get(label)
 if label.startswith('decoder-'):
  n=int(label.rsplit('-',1)[1]);loops=max(2,2048//n)*n
 d={'all':P.aggregate(ps,allidx),'noGC':P.aggregate(ps,ng),'gcAffectedPairs':len(ps)-len(ng),
    'jit':{'oldKnown':sum(a[4]>=0 for a,b in ps),'newKnown':sum(b[4]>=0 for a,b in ps),'oldMillis':sum(max(0,a[4]) for a,b in ps),'newMillis':sum(max(0,b[4]) for a,b in ps)}}
 if loops:d['workCallsPerBatch']=loops;d['allMedianWallPerCallNs']={k:d['all']['wall'][k]/loops for k in ('priorMedian','currentMedian')};d['allMedianCpuPerCallNs']={k:d['all']['cpu'][k]/loops for k in ('priorMedian','currentMedian')}
 return d
def one(path,source,fork):
 legacy=source/'tools/read-android-b197-benchmarks.py'
 spec=importlib.util.spec_from_file_location('legacy',legacy);lmod=importlib.util.module_from_spec(spec);spec.loader.exec_module(lmod)
 binding=(path/'binding.txt').read_text().splitlines()
 need(len(binding)==7 and re.fullmatch('[a-f0-9]{40}',binding[0]) and re.fullmatch('[1-9][0-9]{0,19}',binding[1]) and binding[2:4]==['1',str(fork)] and all(x.isdecimal() for x in binding[4:]) and binding[6]=='0' and int(binding[5])>int(binding[4]),'ACTUAL_BINDING')
 tasks=(path/'tasks.txt').read_text().splitlines();need(sum(s=='> Task :app:testDebugUnitTest' for s in tasks)==1 and any(x.startswith('BUILD SUCCESSFUL in ') for x in tasks),'TEST_TASK_ACTUAL')
 graph=check_graph(tasks)
 for t in tasks:
  if not t.startswith('> Task '):continue
  name=t.split()[2]
  need(name in graph,'TASK_NOT_IN_PREFLIGHT_GRAPH')
  if fork>1 and (name in CLASS_JARS or re.search(r'compile|ksp|kapt',name.lower())):need(t.endswith((' UP-TO-DATE',' FROM-CACHE',' NO-SOURCE',' SKIPPED')),'REPEATED_COMPILATION')
 need(not (path/'missing.txt').read_text() and set(x.name for x in path.glob('TEST-*.xml'))=={'TEST-'+c+'.xml' for c in set(P.EXPECTED)|set(L)},'EXACT_SIX_XML_ROSTER')
 res=P.read_group(path);procs=[];raw={}
 _,a,b=P.suite(path/('TEST-'+P.PORTS+'.xml'),P.PORTS);procs.append(process(a,fork,'ports',152))
 p=raw_records(a,'PORT',P.LABELS);need(list(p)==PORT_ORDER,'ACTUAL_PORT_ORDER');verify_equal(p,prior_records(a,'BUILD197-PORT',4),'PORT');raw.update(p)
 _,a,b=P.suite(path/('TEST-'+P.DECODER+'.xml'),P.DECODER)
 # Process header precedes original CSV header and never alters data rows.
 procs.append(process(a,fork,'decoder',152));raw.update(decoder(a,b))
 with tempfile.TemporaryDirectory() as d:
  d=pathlib.Path(d)
  for c,(role,method,labels) in L.items():
   f=path/('TEST-'+c+'.xml');(d/f.name).write_bytes(f.read_bytes())
   root=ET.parse(f).getroot();a='\n'.join(x.text or '' for x in root.iter('system-out'))
   procs.append(process(a,fork,role,20));p=raw_records(a,'LEGACY',labels);verify_equal(p,prior_records(a,'BUILD197-RAW',2),'LEGACY');raw.update(p)
  legacy_result=lmod.host(d)
 need(len(raw)==33 and len({(x['pid'],x['startMillis']) for x in procs})==4 and len({x['worker'] for x in procs})==4,'FRESH_WORKERS')
 results={l:stats(v,l) for l,v in raw.items()}
 flags=[{'label':l,'view':m,'metric':k,'ratio':r} for l,v in results.items() for m in ('all','noGC') for k in ('cpu','wall','allocatedBytes') if (r:=v[m][k]['pairedMedianRatio']) is not None and r>1]
 return {'schema':'b197-isolated-host-diagnostic-v1','run':binding[1],'control':binding[0],'attempt':1,'fork':fork,'wallSeconds':(int(binding[5])-int(binding[4]))/1e9,'taskGraph':graph,'processes':procs,'metrics':results,'adverseMedianFlags':flags,'originalPortedReader':res,'originalLegacyReader':legacy_result,'performanceApprovalClaimed':False,'releaseReady':False}
def aggregate(paths,source):
 fs=[one(p,source,i+1) for i,p in enumerate(paths)]
 need(len({(x['run'],x['control']) for x in fs})==1 and len({(p['pid'],p['startMillis']) for x in fs for p in x['processes']})==12,'GLOBAL_DISTINCT_FRESH_WORKERS')
 allflags=[dict(fork=x['fork'],**f) for x in fs for f in x['adverseMedianFlags']]
 return {'schema':'b197-isolated-host-three-forks-v1','forks':fs,'allAdverseMedianFlags':allflags,'noCherryPick':True,'performanceApprovalClaimed':False,'releaseReady':False}
if __name__=='__main__':
 a=argparse.ArgumentParser();a.add_argument('mode',choices=('one','all'));a.add_argument('directory',type=pathlib.Path);a.add_argument('source',type=pathlib.Path);a.add_argument('fork',nargs='?',type=int);x=a.parse_args()
 r=one(x.directory,x.source,x.fork) if x.mode=='one' else aggregate([x.directory/f'b197-isolated-fork-{i}' for i in range(1,4)],x.source)
 print(json.dumps(r,sort_keys=True,indent=2))
