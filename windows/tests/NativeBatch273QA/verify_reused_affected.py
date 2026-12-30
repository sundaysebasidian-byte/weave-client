"""Join actual exact prior ordinary artifact custody to original affected nine only."""
import argparse,hashlib,json,sys
from pathlib import Path
H=lambda b:hashlib.sha256(b).hexdigest()
PARENT='6623131d779cbb663ff21cc5066606c47d0126f9';OLD_HEAD='9800765c585b5944451f790506cbc2bec50f62a8';OLD_RUN=52696590482;ART=18218827178;ZIP='0d5ded455ceeed3d0f9cabc916331e5fce7ae018aa06638d9916f07a28188ab6';MANIFEST='ae57bcb102ab3dfe8c4c5122f9f4b3f1f13ca5165b01f0e185098e5739b4437d';CORE='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
def must(q,m):
 if not q:raise ValueError(m)
def read(p,limit=262144):
 must(p.is_file()and not p.is_symlink()and 0<p.stat().st_size<=limit,'bounded regular exact file')
 b=p.read_bytes();must(len(b)==p.stat().st_size,'stable bytes');return b
def unique(pairs):
 d={}
 for k,v in pairs:
  must(k not in d,'duplicate JSON field');d[k]=v
 return d
def parse(b):return json.loads(b.decode('utf-8-sig'),object_pairs_hook=unique,parse_constant=lambda _:(_ for _ in ()).throw(ValueError('nonfinite')))
def verify_reuse(receipt,expected,actual,head):
 keys='schema head parent priorRun priorHead priorArtifactId priorArtifactBytes priorArtifactSHA256 priorManifestSHA256 ordinaryFiles ordinaryTotalBytes everyFileMatched priorSDK actualSDK coreSHA256 dependencyRestoreExit0 trackedSourceUnchanged noOrdinaryBuildOrNative60'.split()
 must(type(receipt)is dict and set(receipt)==set(keys),'exact prior-artifact reuse receipt roster')
 expect=dict(schema='weave-affected9-prior-ordinary-reuse-v54',head=head,parent=PARENT,priorRun=OLD_RUN,priorHead=OLD_HEAD,priorArtifactId=ART,priorArtifactBytes=154822648,priorArtifactSHA256=ZIP,priorManifestSHA256=MANIFEST,ordinaryFiles=737,ordinaryTotalBytes=379724197,everyFileMatched=True,priorSDK='11.0.101',actualSDK='11.0.101',coreSHA256=CORE,dependencyRestoreExit0=True,trackedSourceUnchanged=True,noOrdinaryBuildOrNative60=True)
 must(all(type(receipt[k])is type(v)and receipt[k]==v for k,v in expect.items()),'exact immutable prior artifact, current source, SDK and no duplicate-build receipt')
 must(H(expected)==MANIFEST,'exact two-shard actual prior ordinary manifest bytes')
 p,q=map(parse,(expected,actual));must(type(p)is list and type(q)is list and len(p)==len(q)==737,'exact 737 prior/actual ordinary rows')
 def rows(v):
  d={}
  for x in v:
   must(type(x)is dict and set(x)=={'path','sha256','bytes'}and type(x['path'])is str and x['path'] not in d and type(x['bytes'])is int and x['bytes']>=0 and type(x['sha256'])is str and len(x['sha256'])==64,'typed immutable ordinary rows')
   d[x['path']]=x
  return d
 must(rows(p)==rows(q),'actual affected ordinary payload equals every prior builder member')
 return dict(priorRun=OLD_RUN,priorHead=OLD_HEAD,priorArtifactId=ART,priorArtifactSHA256=ZIP,priorManifestSHA256=MANIFEST,actualOrdinaryRows=737,actualSDK='11.0.101')
def verify(root,affected,reuse,head,run):
 import verify_ipv6_seed as seed
 b=read(reuse/'reuse-receipt.json');p=read(Path(__file__).resolve().with_name('prior-329-ordinary-before.json'));q=read(affected/'ordinary-before.json')
 v=verify_reuse(parse(b),p,q,head)
 s=seed.verify(root,affected,head,run)
 must(read(affected/'ordinary-after.json')==q,'actual exact ordinary bytes still unchanged through affected original tests')
 must(s['originalAffectedCount']==9 and s['actualAllRestored']is True,'original full affected9 not waived')
 return dict(scope='exact prior V53 ordinary payload plus original isolated actual affected9; no native60/service/install/public IPv6 credit',reuse=v,actualOriginal=s)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--affected',type=Path,required=True);p.add_argument('--reuse',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.affected,a.reuse,a.head,a.run),indent=2))
