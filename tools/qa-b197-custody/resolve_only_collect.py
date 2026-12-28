#!/usr/bin/env python3
"""Fresh direct Gradle runtime resolution; never a historic R8 proof or release gate."""
import argparse,collections,hashlib,json,os,pathlib,re,stat,zipfile
import verify_release as V
import collect as C
H=lambda b:hashlib.sha256(b).hexdigest()
def need(x,c):V.need(x,c)
def stable(x):return H(json.dumps(x,sort_keys=True,separators=(',',':')).encode())
LOCK_SHA='02447b131b132f5f25bf0dcdce51dc34fee3eb5cd8e4ee33cb2d747fed6a0c3a'
BRANCH='refs/heads/qa/b196-resolve-only-20261228'
# Public enum values only. Unknown values/keys remain hashes, never echoed.
PUB={'artifactType':{'aar','jar','pom','android-classes','android-classes-jar','android-manifest','android-res','android-assets','android-jni','android-classes-directory','android-symbol-with-package-name','android-processed-jar'},
 'org.gradle.category':{'library','platform','enforced-platform','documentation','verification'},
 'org.gradle.usage':{'java-api','java-runtime','kotlin-api','kotlin-runtime','native-link','native-runtime'},
 'org.gradle.libraryelements':{'jar','classes','resources','classes+resources','aar'},
 'org.gradle.dependency.bundling':{'external','embedded','shadowed'},
 'org.gradle.jvm.environment':{'standard-jvm','android'},
 'org.jetbrains.kotlin.platform.type':{'androidJvm','jvm','common','native','js','wasm'},
 'com.android.build.api.attributes.BuildTypeAttr':{'release','debug'}}
def attrs_redact(attrs):
 out=[]
 for k,v in sorted(attrs.items()):
  a={'keySha256':H(k.encode()),'valueSha256':H(v.encode())}
  if k in PUB:
   a['publicKey']=k
   if v in PUB[k]:a['publicValue']=v
  out.append(a)
 return out
def vr(v):
 V.variant(v)
 return {'idSha256':stable(v),'owner':v['owner'],'displayNameSha256':v['displayNameSha256'],'attributes':attrs_redact(v['attributes']),
 'capabilitySha256':sorted(stable(c) for c in v['capabilities']),'capabilityCount':len(v['capabilities']),
 'externalVariant':vr(v['externalVariant']) if v['externalVariant'] is not None else None}
def safe_basename(a):
 name=a['name'];coord=a['coordinate'].split(':');prefix=coord[1]+'-'+coord[2]
 public_name=name if re.fullmatch(re.escape(prefix)+r'\.(?:jar|aar|pom|module)',name) else None
 return {'sha256':H(name.encode()),'publicMavenBasename':public_name}
def mismatch(g,a):
 ga=g['attributes'];aa=a['attributes'].copy()
 # Reproduce prior rule exactly; do not widen matching.
 if 'artifactType' not in ga:aa.pop('artifactType',None)
 keys=set(ga)|set(aa)
 return {'graphVariantSha256':stable(g),'ownerEqual':g['owner']==a['owner'],'noExternalLinks':g['externalVariant'] is None and a['externalVariant'] is None,
 'capabilitiesEqual':{V.cap(c) for c in g['capabilities']}=={V.cap(c) for c in a['capabilities']},
 'differentAttributeKeySha256':sorted(H(k.encode()) for k in keys if ga.get(k)!=aa.get(k))}
def is_match(x):return x['ownerEqual'] and x['noExternalLinks'] and x['capabilitiesEqual'] and not x['differentAttributeKeySha256']
def legal_export(p,d,out):
 # Name in exported notice index is the digest of the diagnostic basename, not the untrusted text.
 sanitized={'artifacts':[{**a,'name':'basename-sha256-'+H(a['name'].encode())} for a in d['artifacts']]}
 try:
  return {'status':'CAPTURED',**C.legal_archive(p,sanitized,out)}
 except (ValueError,OSError,KeyError,TypeError,RuntimeError,zipfile.BadZipFile) as e:
  if out.exists():out.unlink()
  reason=str(e) if isinstance(e,V.Hold) else type(e).__name__
  need(re.fullmatch(r'[A-Za-z0-9_]{1,100}',reason),'UNKNOWN_LEGAL_ERROR')
  return {'status':'HOLD','reason':reason}
