"""Join actual exact prior ordinary artifact custody to original affected nine only."""
import argparse,hashlib,json,sys
from pathlib import Path
H=lambda b:hashlib.sha256(b).hexdigest()
PARENT='99214d6860c18e53525acc8e801bd50cf4ed0320';OLD_HEAD='99214d6860c18e53525acc8e801bd50cf4ed0320';OLD_RUN=52750113272;ART=18241780569;ZIP='51c4319335d59b3f7ad8911211f0754ab4a4cb8b942299e2adb9f330342cb52e';MANIFEST='a9e55597e178159018c053dba8ad360ced6f98a15fe1c647a1f0a60dd20aacd8';CORE='cf894375dbc00ab6708c1314ac35bbd29059f4c37f315353aaca7f1a9c566de6'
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
 keys='schema head parent priorRun priorHead priorArtifactId priorArtifactBytes priorArtifactSHA256 priorManifestSHA256 ordinaryFiles ordinaryTotalBytes everyFileMatched ordinarySdkInstalled ordinarySdkSelected fullNativeSDK actualSDK nativeSdkProbeSHA256 coreSHA256 dependencyRestoreExit0 directDependencies trackedSourceUnchanged noOrdinaryBuildOrNative60'.split()
 must(type(receipt)is dict and set(receipt)==set(keys),'exact prior-artifact reuse receipt roster')
 expect=dict(schema='weave-affected9-current-053-reuse-v1',head=head,parent=PARENT,priorRun=OLD_RUN,priorHead=OLD_HEAD,priorArtifactId=ART,priorArtifactBytes=154835306,priorArtifactSHA256=ZIP,priorManifestSHA256=MANIFEST,ordinaryFiles=737,ordinaryTotalBytes=379750836,everyFileMatched=True,ordinarySdkInstalled='10.0.405',ordinarySdkSelected=None,fullNativeSDK='11.0.101',actualSDK='11.0.101',nativeSdkProbeSHA256=receipt['nativeSdkProbeSHA256'],coreSHA256=CORE,dependencyRestoreExit0=True,directDependencies={'microsoft.net.test.sdk':'17.12.0','xunit':'2.9.3','xunit.runner.visualstudio':'3.0.0'},trackedSourceUnchanged=True,noOrdinaryBuildOrNative60=True)
 must(all(type(receipt[k])is type(v)and receipt[k]==v for k,v in expect.items()),'exact immutable prior artifact, current source, SDK and no duplicate-build receipt')
 must(type(receipt['nativeSdkProbeSHA256'])is str and len(receipt['nativeSdkProbeSHA256'])==64 and all(c in '0123456789abcdef' for c in receipt['nativeSdkProbeSHA256']),'exact current actual SDK probe SHA')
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
 b=read(reuse/'reuse-receipt.json');p=read(Path(__file__).resolve().with_name('current-053-ordinary-before.json'));q=read(affected/'ordinary-before.json')
 receipt=parse(b);v=verify_reuse(receipt,p,q,head)
 sdk=parse(read(affected/'sdk-proof.json'));must(sdk['scope']=='current-native-builder' and sdk['ordinarySelected']is None and sdk['nativeVersion']==receipt['actualSDK'] and sdk['nativeProbeSha256']==receipt['nativeSdkProbeSHA256']==H(read(affected/'native-sdk-probe.json')),'same current exact measured SDK and original affected local probe')
 s=seed.verify(root,affected,head,run)
 must(read(affected/'ordinary-after.json')==q,'actual exact ordinary bytes still unchanged through affected original tests')
 must(s['originalAffectedCount']==9 and s['actualAllRestored']is True,'original full affected9 not waived')
 return dict(scope='exact current .53 ordinary payload plus original isolated actual affected9; no native60/service/install/public IPv6 credit',reuse=v,actualOriginal=s)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--affected',type=Path,required=True);p.add_argument('--reuse',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.affected,a.reuse,a.head,a.run),indent=2))
