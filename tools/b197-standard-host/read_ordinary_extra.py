"""Exact prior custody ordinary latency/node parsers (no isolated host or release claim)."""
import hashlib,re
from xml.etree import ElementTree as ET
import read_ported_host as P

PORT_ORDER=['throughput-48-4','throughput-48-48','throughput-1024-12','throughput-8192-16','traffic-rank-0','traffic-rank-1','traffic-rank-12','traffic-rank-419','traffic-rank-420','traffic-rank-421','traffic-rank-3600','traffic-rank-420-high-unique','traffic-rank-420-all-unique','traffic-rank-3600-high-unique','traffic-rank-3600-all-unique']

LOOPS=dict(zip(PORT_ORDER,[800,800,250,70,1200,1200,1200,250,250,250,50,80,80,15,15]))

DECS={l+'-'+str(n) for l in ('normal','wide','mixed') for n in (16,256,4096)}

LATENCY='io.weave.client.core.diagnostics.LatencyReport197HostWorkloadTest'

LATENCY_METHOD='actualLatencyReportParityAndNineMatchedWorkloads'

# B197 historical evidence is immutable; B198 must select its own exact contract.
LATENCY_PARITY_BY_BUILD={
    197:'BUILD197-LATENCY-PARITY reports=3005 ordering=5000 roundedComparator=unchanged',
    198:'BUILD198-LATENCY-PARITY reports=3005 ordering=5000 historicalRoundedOrdering=5000 roundedDisplay=unchanged exactComparator=fractions roundedTieReversed=true',
}

LATENCY_LABELS={'latency-'+str(n)+'-'+m for n in (1,4,20) for m in ('all','mixed','fail')}

LATENCY_RE=re.compile(r'BUILD197-LATENCY ([A-Za-z0-9-]+) old=([0-9,;\-]+) new=([0-9,;\-]+)')

NODE='io.weave.client.ui.NodeMetricSort197HostWorkloadTest'

NODE_METHOD='actualNodeMetricSortParityAndMatchedWorkloads'

NODE_LOOPS={'node-metric-'+str(n):c for n,c in ((1,1200),(12,1200),(48,450),(1024,100),(8192,25))}

NODE_LABELS=set(NODE_LOOPS)

NODE_RE=re.compile(r'BUILD197-NODE-METRIC ([A-Za-z0-9-]+) old=([0-9,;\-]+) new=([0-9,;\-]+)')

def need(x,c):P.need(x,c)

def rows(s,n,k):
 out=[list(map(int,p.split(','))) for p in s.split(';')]
 need(len(out)==n and all(len(x)==k and min(x[:2])>0 and all(v>=0 for v in x[2:4]) and (k!=5 or x[4]>=-1) for x in out),'ROW')
 return out

def latency_suite(path,build=197):
    need(type(build) is int and build in LATENCY_PARITY_BY_BUILD,'LATENCY_UNKNOWN_BUILD')
    need(path.is_file() and not path.is_symlink(),'LATENCY_REGULAR_XML');raw=path.read_bytes()
    need(0<len(raw)<=2*1024*1024 and not re.search(br'<!\s*(?:DOCTYPE|ENTITY)',raw,re.I),'LATENCY_XML_DECLARATION')
    root=ET.fromstring(raw);need(root.tag=='testsuite' and root.get('name')==LATENCY and root.get('tests')=='1' and all(root.get(k)=='0' for k in ('skipped','failures','errors')),'LATENCY_SUITE_STATUS')
    cases=root.findall('testcase');need(len(cases)==1 and cases[0].get('name')==LATENCY_METHOD and cases[0].get('classname')==LATENCY and not any(list(root.iter(k)) for k in ('skipped','failure','error')),'LATENCY_EXACT_IDENTITY')
    out=root.findall('system-out');need(len(out)==1 and len(list(root.iter('system-out')))==1,'LATENCY_OUTPUT')
    text=out[0].text or ''
    markers=[l for l in text.splitlines() if re.match(r'BUILD[0-9]+-LATENCY-PARITY',l)]
    need(markers==[LATENCY_PARITY_BY_BUILD[build]],'LATENCY_PARITY')
    return text

def latency_records(text):
    out={}
    for l in text.splitlines():
        if not l.startswith('BUILD197-LATENCY '):continue
        m=LATENCY_RE.fullmatch(l);need(m and m[1] in LATENCY_LABELS and m[1] not in out,'LATENCY_RAW_ROSTER')
        out[m[1]]=list(zip(rows(m[2],40,5),rows(m[3],40,5)))
    need(set(out)==LATENCY_LABELS,'LATENCY_COMPLETE')
    return out

def ordinary_latency(path,build=197):
    text=latency_suite(path,build);need(not any(x.startswith('BUILD197-DIAG-PROCESS') for x in text.splitlines()),'ORDINARY_LATENCY_NOT_ISOLATED')
    return {'schema':f'b{build}-ordinary-latency-report-measurement-v1','reportSHA256':hashlib.sha256(path.read_bytes()).hexdigest(),'metrics':{k:stats(v,k) for k,v in latency_records(text).items()},'performanceApprovalClaimed':False}

def node_suite(path):
    need(path.is_file() and not path.is_symlink(),'NODE_REGULAR_XML');raw=path.read_bytes()
    need(0<len(raw)<=2*1024*1024 and not re.search(br'<!\s*(?:DOCTYPE|ENTITY)',raw,re.I),'NODE_XML_DECLARATION')
    root=ET.fromstring(raw);need(root.tag=='testsuite' and root.get('name')==NODE and root.get('tests')=='1' and all(root.get(k)=='0' for k in ('skipped','failures','errors')),'NODE_SUITE_STATUS')
    cases=root.findall('testcase');need(len(cases)==1 and cases[0].get('name')==NODE_METHOD and cases[0].get('classname')==NODE and not any(list(root.iter(k)) for k in ('skipped','failure','error')),'NODE_EXACT_IDENTITY')
    out=root.findall('system-out');need(len(out)==1 and len(list(root.iter('system-out')))==1,'NODE_OUTPUT')
    text=out[0].text or ''
    need(text.splitlines().count('BUILD197-NODE-METRIC-PARITY filters=1600 boundary=216 cancellation=36 identity=retained')==1,'NODE_PARITY')
    return text

def node_records(text):
    out={}
    for l in text.splitlines():
        if not l.startswith('BUILD197-NODE-METRIC '):continue
        m=NODE_RE.fullmatch(l);need(m and m[1] in NODE_LABELS and m[1] not in out,'NODE_RAW_ROSTER')
        out[m[1]]=list(zip(rows(m[2],40,5),rows(m[3],40,5)))
    need(set(out)==NODE_LABELS,'NODE_COMPLETE')
    return out

def ordinary_node(path):
    text=node_suite(path);need(not any(x.startswith('BUILD197-DIAG-PROCESS') for x in text.splitlines()),'ORDINARY_NODE_NOT_ISOLATED')
    return {'schema':'b197-ordinary-node-metric-measurement-v1','reportSHA256':hashlib.sha256(path.read_bytes()).hexdigest(),'metrics':{k:stats(v,k) for k,v in node_records(text).items()},'performanceApprovalClaimed':False}

def stats(ps,label):
 allidx=list(range(len(ps)));ng=[i for i,(a,b) in enumerate(ps) if a[3]==b[3]==0]
 need(len(ng)>=20,'INSUFFICIENT_NO_GC_PAIRS')
 loops=600 if label in LATENCY_LABELS else NODE_LOOPS.get(label,LOOPS.get(label))
 if label.startswith('decoder-'):
  n=int(label.rsplit('-',1)[1]);loops=max(2,2048//n)*n
 d={'all':P.aggregate(ps,allidx),'noGC':P.aggregate(ps,ng),'gcAffectedPairs':len(ps)-len(ng),
    'jit':{'oldKnown':sum(a[4]>=0 for a,b in ps),'newKnown':sum(b[4]>=0 for a,b in ps),'oldMillis':sum(max(0,a[4]) for a,b in ps),'newMillis':sum(max(0,b[4]) for a,b in ps)}}
 if loops:d['workCallsPerBatch']=loops;d['allMedianWallPerCallNs']={k:d['all']['wall'][k]/loops for k in ('priorMedian','currentMedian')};d['allMedianCpuPerCallNs']={k:d['all']['cpu'][k]/loops for k in ('priorMedian','currentMedian')}
 return d
