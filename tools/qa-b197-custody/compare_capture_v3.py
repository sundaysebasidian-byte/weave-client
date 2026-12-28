#!/usr/bin/env python3
"""Same-build comparison against actual fresh dependency evidence, not historical identity."""
import collections,hashlib,io,json,re,zipfile
H=lambda b:hashlib.sha256(b).hexdigest()
def need(ok,why):
 if not ok:raise ValueError(why)
def stable(x):return H(json.dumps(x,sort_keys=True,separators=(',',':'),ensure_ascii=False).encode())
def sha(x):need(type(x) is str and re.fullmatch('[a-f0-9]{64}',x),'SHA');return x
def coord(x):need(type(x) is str and re.fullmatch(r'[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+:[A-Za-z0-9_.+-]+',x),'COORD');return x
def sem(v,depth=0):
 need(depth<=12 and type(v) is dict,'VARIANT')
 need(set(v)=={'idSha256','owner','displayNameSha256','attributes','capabilitySha256','capabilityCount','externalVariant'},'VARIANT_SCHEMA')
 sha(v['idSha256']);sha(v['displayNameSha256']);coord(v['owner'])
 a=[]
 for x in v['attributes']:
  need(set(x)<={'keySha256','valueSha256','publicKey','publicValue'} and {'keySha256','valueSha256'}<=set(x),'ATTRIBUTE_SCHEMA')
  a.append((sha(x['keySha256']),sha(x['valueSha256'])))
 need(len(a)==len({k for k,v in a}),'ATTRIBUTE_DUP')
 caps=sorted(sha(x) for x in v['capabilitySha256']);need(len(caps)==v['capabilityCount']==len(set(caps)),'CAPABILITY_CENSUS')
 ext=sem(v['externalVariant'],depth+1) if v['externalVariant'] is not None else None
 return {'owner':v['owner'],'attributes':sorted(a),'capabilities':caps,'externalVariant':ext}
def fingerprints(m,notice_zip):
 G={}
 for c in m['graphComponents']:
  k=coord(c['coordinate']);need(k not in G and c['selectedGraphVariants'],'COMPONENT_GRAPH')
  need(all(v['owner']==k for v in c['selectedGraphVariants']),'GRAPH_OWNER')
  G[k]=c['selectedGraphVariants']
 need(len(G)==145 and m['lockedCoordinates']==145,'LOCK_GRAPH_CENSUS')
 allv={}
 for c,vs in G.items():
  for v in vs:
   i=sha(v['idSha256']);need(i not in allv,'VARIANT_ID_DUP');allv[i]=v;sem(v)
 A=m['directResolvedArtifacts'];need(len(A)>0 and [x['ordinal'] for x in A]==list(range(len(A))),'DIRECT_ORDINAL')
 by=collections.defaultdict(list)
 for a in A:
  c=coord(a['coordinate']);need(c in G and a['selectionVariant']['owner']==c,'ARTIFACT_OWNER')
  need(type(a['bytes']) is int and a['bytes']>0,'ARTIFACT_SIZE')
  by[c].append((sha(a['sha256']),a['bytes'],sha(a['artifactName']['sha256']),stable(sem(a['selectionVariant']))))
 no=sorted(set(G)-set(by));need(no==m['directNoFileCoordinates'],'NO_FILE_CENSUS')
 for c in no:
  for v in G[c]:
   if v['externalVariant'] is not None:
    e=v['externalVariant'];need(e['idSha256'] in allv and allv[e['idSha256']]==e,'EXTERNAL_TARGET_NOT_EXACT_SELECTED')
    chain={v['idSha256']}
    while e['externalVariant'] is not None:
     need(e['idSha256'] not in chain,'EXTERNAL_CYCLE');chain.add(e['idSha256'])
     q=e['externalVariant'];need(q['idSha256'] in allv and allv[q['idSha256']]==q,'EXTERNAL_CHAIN');e=q
    need(e['owner'] in by,'EXTERNAL_WITHOUT_PHYSICAL_TARGET')
 graph={c:stable(sorted(stable(sem(v)) for v in vs)) for c,vs in G.items()}
 direct={c:stable(sorted(by[c])) for c in G}
 physical={c:stable(sorted(set((h,n,fn) for h,n,fn,v in by[c]))) for c in G}
 observed=collections.defaultdict(list)
 with zipfile.ZipFile(io.BytesIO(notice_zip)) as z:
  need(len(z.namelist())==len(set(z.namelist())) and z.testzip() is None,'NOTICE_ZIP')
  rows=json.loads(z.read('index.json'));need(len(rows)==len(A),'NOTICE_RECORDS')
  seen={'index.json'}
  for a,x in zip(A,rows):
   need((x['coordinate'],x['artifactSHA256'],x['artifactName'])==(a['coordinate'],a['sha256'],'basename-sha256-'+a['artifactName']['sha256']),'NOTICE_ARTIFACT_ID')
   docs=[]
   for v in x['embeddedLegal']:
    p=v['evidence'];need(p not in seen,'NOTICE_DUPLICATE');seen.add(p);b=z.read(p)
    need(sha(v['sha256'])==H(b) and v['bytes']==len(b),'NOTICE_DIGEST')
    docs.append((v['originalName'],v['sha256'],v['bytes']))
   observed[a['coordinate']].append((a['sha256'],stable(sorted(docs))))
  need(seen==set(z.namelist()),'NOTICE_UNLISTED')
 notices={c:stable(sorted(observed[c])) for c in G}
 return {'lockSha256':sha(m['lockSha256']),'graphByCoordinate':graph,'directVariantByCoordinate':direct,'distinctPhysicalByCoordinate':physical,'embeddedNoticeByCoordinate':notices,'counts':{'graph':len(G),'directRecords':len(A),'uniquePhysical':len({(a['coordinate'],a['sha256'],a['bytes']) for a in A}),'noFile':len(no),'withNoticeRecords':sum(bool(x['embeddedLegal']) for x in rows)}}
def compare(actual,expect):
 need(set(expect)==set(actual),'BASELINE_SCHEMA')
 differences={}
 for k in ('graphByCoordinate','directVariantByCoordinate','distinctPhysicalByCoordinate','embeddedNoticeByCoordinate'):
  a=actual[k];b=expect[k];need(type(a) is dict and type(b) is dict,'FINGERPRINT_SHAPE')
  differences[k]=sorted(c for c in set(a)|set(b) if a.get(c)!=b.get(c))
 if actual['lockSha256']!=expect['lockSha256']:differences['lockSha256']=True
 if actual['counts']!=expect['counts']:differences['counts']={'actual':actual['counts'],'expected':expect['counts']}
 equal=not any(differences.values())
 return {'classification':'ACTUAL_SAME_LOCK_FRESH_BASELINE_MATCH' if equal else 'HOLD_CAPTURED_BUT_BASELINE_DIFFERS','allFingerprintsExact':equal,'differences':differences,'counts':actual['counts'],'historicalSameInvocationClaimed':False,'nativeOrReleaseReady':False}
