"""Strict QA-only receipts for genuine local IPv6 seed and unchanged affected-9. No public IPv6 or user hardware claims."""
from pathlib import Path
import argparse,datetime,hashlib,importlib.util,json,re,uuid,sys
PARENT='72bc94111e488b46426f0dcb11cedc35bdc8a83f'
H=lambda b:hashlib.sha256(b).hexdigest()
def must(x,m):
 if not x:raise ValueError(m)
def keys(x,k,m):must(type(x)is dict and set(x)==set(k.split()),m)
def integer(v):return type(v)is int
def positive(v):return integer(v)and v>0
def hexn(v,n):return type(v)is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',v)is not None
def yes(d,*k):must(all(d[x]is True for x in k),'explicit affirmative fields '+','.join(k))
def no(d,*k):must(all(d[x]is False for x in k),'explicit negative fields '+','.join(k))
def utc(v):
 must(type(v)is str and len(v)<=40,'typed UTC');x=datetime.datetime.fromisoformat(v.replace('Z','+00:00'));must(x.utcoffset()==datetime.timedelta(0),'UTC required');return x
def unique(pairs):
 d={}
 for k,v in pairs:must(k not in d,'duplicate receipt property');d[k]=v
 return d
def parse(b):return json.loads(b.decode('utf-8-sig'),object_pairs_hook=unique,parse_constant=lambda _:(_ for _ in ()).throw(ValueError('nonfinite')))
def read(root,n):
 p=root/n;must(root.is_dir()and not root.is_symlink()and p.is_file()and not p.is_symlink()and p.resolve().parent==root.resolve()and 0<p.stat().st_size<=65536,'bounded regular exact receipt');b=p.read_bytes();must(0<len(b)==p.stat().st_size<=65536,'stable receipt');return parse(b),H(b)
def verify_receipts(root,head,run,affected):
 must(hexn(head,40)and type(run)is str and re.fullmatch('[0-9]+',run)and type(affected)is dict and affected.get('result')=='PASS'and affected.get('head')==head and affected.get('actualNativeBodies')==4 and affected.get('actualPureBodies')==5 and len(affected.get('actualTestIDs',{}))==9 and hexn(affected.get('trxSha256'),64),'actual exact original affected verification join')
 a,ah=read(root,'admission.json');f,fh=read(root,'final.json')
 keys(a,'schema head run osSupportsIpv6 eligibleBefore ipv4Defaults ipv6Defaults productParent sourceBound noIpv6Bypass','admission schema')
 must(a['schema']=='weave-owned-ipv6-seed-admission-v1'and a['head']==head and a['run']==run and a['productParent']==PARENT and integer(a['eligibleBefore'])and a['eligibleBefore']>=0 and positive(a['ipv4Defaults'])and integer(a['ipv6Defaults'])and a['ipv6Defaults']>=0,'actual baseline identity');yes(a,'osSupportsIpv6','sourceBound','noIpv6Bypass')
 must(f['schema']=='weave-owned-ipv6-seed-final-v1'and f['head']==head and f['run']==run and integer(f['eligibleBefore'])and f['eligibleBefore']==a['eligibleBefore'],'same exact terminal identity');yes(f,'originalPassed','defaultRestored','physicalDnsProxyRestored','noIpv6Bypass')
 pins={'admission.json':ah,'final.json':fh}
 if f['mode']=='existing':
  keys(f,'schema mode seedApplied eligibleBefore originalPassed defaultRestored physicalDnsProxyRestored head run noIpv6Bypass','existing mode exact fields');must(a['eligibleBefore']>0,'existing mode cannot fake eligible baseline');no(f,'seedApplied')
 elif f['mode']=='seeded':
  keys(f,'schema mode nonce planSha head run eligibleBefore seedApplied originalPassed taskAbsent rootRetired rootTree coreAdapterAddressAbsent defaultRestored physicalDnsProxyRestored actualGuardianReady actualGuardianFinal noIpv6Bypass','seeded mode exact fields');must(a['eligibleBefore']==0,'only absent eligible baseline seeds');yes(f,'seedApplied','taskAbsent','rootRetired','coreAdapterAddressAbsent','actualGuardianReady','actualGuardianFinal')
  must(hexn(f['nonce'],32)and hexn(f['planSha'],64),'fresh lease exact ID');tree=f['rootTree'];keys(tree,'files bytes directories','retired task root proof');must(positive(tree['files'])and tree['files']<=500 and positive(tree['bytes'])and tree['bytes']<=268435456 and positive(tree['directories'])and tree['directories']<=128,'actual bounded retired task-root scope')
  for name in ('task-binding.json','armed.json','ready.json','done.json','guardian-final.json'):
   v,h=read(root,name);pins[name]=h;must(v['nonce']==f['nonce']and v['planSha']==f['planSha'],'same guardian lease identity');
   if name=='task-binding.json':task=v
   elif name=='armed.json':arm=v
   elif name=='ready.json':ready=v
   elif name=='done.json':done=v
   else:g=v
  keys(task,'schema nonce planSha uniqueTask uniqueAction principalResolved principalMatches executableMatches argumentsMatch workingDirectoryMatches interactiveMatches highestMatches','exact actual task binding');must(task['schema']=='weave-ipv6-seed-task-binding-v1','correct scheduled task proof');yes(task,'uniqueTask','uniqueAction','principalResolved','principalMatches','executableMatches','argumentsMatch','workingDirectoryMatches','interactiveMatches','highestMatches')
  keys(arm,'nonce planSha sameUser guardianPid guardianBirthUtc armedUtc deadlineUtc','exact independent arm');yes(arm,'sameUser');must(positive(arm['guardianPid']),'actual guardian PID');birth,armed,deadline=map(utc,(arm['guardianBirthUtc'],arm['armedUtc'],arm['deadlineUtc']));must(birth<=armed and (deadline-armed).total_seconds()==365,'actual pre-arm bounded lease')
  keys(ready,'nonce planSha guardianPid corePid freshAdapter configValidated adapterGuid adapterIndex ipv4Prefix ipv6Prefix preferred skipAsSource managedEligible defaultStable physicalDnsProxyStable activeStoreOnly utc','exact actual OS seed proof');must(integer(ready['guardianPid'])and ready['guardianPid']==arm['guardianPid']and positive(ready['corePid'])and ready['corePid']!=arm['guardianPid']and positive(ready['adapterIndex'])and str(uuid.UUID(ready['adapterGuid']))==ready['adapterGuid']and uuid.UUID(ready['adapterGuid']).int>0 and integer(ready['ipv4Prefix'])and ready['ipv4Prefix']==30 and integer(ready['ipv6Prefix'])and ready['ipv6Prefix']==128 and integer(ready['managedEligible'])and ready['managedEligible']==1,'exact fresh real seed identity/prefix');yes(ready,'freshAdapter','configValidated','preferred','skipAsSource','defaultStable','physicalDnsProxyStable','activeStoreOnly')
  keys(done,'nonce planSha originalPassed sourceBound utc','exact parent original terminal');yes(done,'originalPassed','sourceBound')
  keys(g,'nonce planSha guardianPid stage ready addressMutated actualOriginalDone originalPassed timedOut addressAbsent coreGone adapterGone defaultRestored physicalDnsProxyRestored streamsDrained errorHResult cleanupHResult utc','exact independently observed cleanup');must(integer(g['guardianPid'])and g['guardianPid']==arm['guardianPid']and g['stage']=='done'and integer(g['errorHResult'])and g['errorHResult']==0 and integer(g['cleanupHResult'])and g['cleanupHResult']==0,'actual guardian clean terminal');yes(g,'ready','addressMutated','actualOriginalDone','originalPassed','addressAbsent','coreGone','adapterGone','defaultRestored','physicalDnsProxyRestored','streamsDrained');no(g,'timedOut')
  rt,dt,gt=map(utc,(ready['utc'],done['utc'],g['utc']));must(armed<=rt<dt<=deadline and dt<=gt<=deadline+datetime.timedelta(seconds=30),'real guardian and original chronology')
 else:raise ValueError('unknown seed mode')
 must({x.name for x in root.iterdir()}==set(pins),'exact raw seed receipt roster')
 return dict(scope='actual local dual-stack product nonce through production TUN; not public IPv6/Windows11 physical/independent guest control',head=head,run=run,mode=f['mode'],originalAffectedCount=9,actualOriginalTrxSha256=affected['trxSha256'],actualSeedReceiptSHA256=pins,actualAllRestored=True)
def verify(root,affected,head,run):
 p=Path(__file__).resolve().parent;spec=importlib.util.spec_from_file_location('affected_exact',p/'verify-affected-native-core.py');a=importlib.util.module_from_spec(spec);spec.loader.exec_module(a)
 return verify_receipts(root,head,run,a.verify(affected))
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--affected',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.affected,a.head,a.run),indent=2))
