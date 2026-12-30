"""Strict raw post-publication old GUI notification + real old-parser exact bytes.
No UAC/install via GUI claim, and no public mutation."""
from pathlib import Path
import argparse,hashlib,json,re,struct,sys
OLD='50cf8a603abd775dbe22ce85639dab98ba34fd919c06f9332d3e8db1e00199d6'
NEW='bfdd827a430e59fd88ee18c79c5b1c1232c2abdfaf2e08c5248f22c69da4163f'
FEED='0fc89cecbf547af31555328bfad5d9ca65c8dbce46100a0089b4b79201c30377'
PARENT='99214d6860c18e53525acc8e801bd50cf4ed0320';CERT='77e13c17a419f0172d6799e805dbe46b07a068514c13ae296b8b57345a8c790e';K0='2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873'
def must(v,m):
 if not v:raise ValueError(m)
def keys(v,n,m):must(type(v)is dict and set(v)==set(n.split()),m)
def yes(x,*ks):must(all(x[k]is True for k in ks),'actual true '+str(ks))
def no(x,*ks):must(all(x[k]is False for k in ks),'actual false '+str(ks))
def integer(x):return type(x)is int
def hexn(x,n):return type(x)is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',x)is not None
def h(b):return hashlib.sha256(b).hexdigest()
def pairs(rows):
 d={}
 for k,v in rows:must(k not in d,'duplicate JSON');d[k]=v
 return d
def raw(root,n,limit=8*1024*1024):
 p=root/n;must(root.is_dir() and not root.is_symlink() and p.is_file() and not p.is_symlink() and p.resolve().parent==root.resolve() and 0<p.stat().st_size<=limit,'bounded exact raw '+n)
 b=p.read_bytes();must(len(b)==p.stat().st_size,'stable bytes');return b
def j(root,n):return json.loads(raw(root,n).decode('utf-8-sig'),object_pairs_hook=pairs,parse_constant=lambda _:(_ for _ in ()).throw(ValueError('nonfinite')))
def uninstall_drain(root,step):
 d=j(root,'uninstall-log-drain.json')
 keys(d,'parentPid childPid childParentPid childKey childPath tempRoots originalPath logPath initialChildren finalChildren observedChild childRetired parentRetired firstSeenMs lastSeenMs firstAbsentMs parentExitedMs elapsedMs zeroSamples censusSamples sharingRetries logBytes logSHA256 readLease completeLog nativeImageSource nativeSameRunnerSid nativeCreationMatched nativeRetainedHandleRetired','exact actual second-phase drain schema')
 yes(d,'observedChild','childRetired','parentRetired','readLease','completeLog','nativeSameRunnerSid','nativeCreationMatched','nativeRetainedHandleRetired');must(d['nativeImageSource']=='QueryFullProcessImageNameW','exact query-limited native process path source')
 must(all(integer(d[k]) for k in ('parentPid','childPid','childParentPid','initialChildren','finalChildren','firstSeenMs','lastSeenMs','firstAbsentMs','parentExitedMs','elapsedMs','zeroSamples','censusSamples','sharingRetries','logBytes')),'typed observed drain counts and clocks')
 must(0<d['parentPid']<2**32 and 0<d['childPid']<2**32 and d['parentPid']!=d['childPid'] and d['childParentPid']==d['parentPid'] and d['initialChildren']==d['finalChildren']==0,'exact owned child and retired process counts')
 must(0<=d['firstSeenMs']<=d['lastSeenMs']<=d['firstAbsentMs']<=d['elapsedMs']<=step['elapsedMs']<240000 and 0<=d['parentExitedMs']<=d['elapsedMs'] and 3<=d['zeroSamples']<=d['censusSamples']-1 and 0<=d['sharingRetries']<=d['zeroSamples']-3,'actual original deadline, child census and lease chronology')
 key=d['childKey'];roots=d['tempRoots'];must(type(key)is str and re.fullmatch(r'is-[0-9A-Z]{10}-uninstall\.tmp\\_unins\.tmp',key) and type(roots)is list and 1<=len(roots)<=4 and len({x.casefold() for x in roots})==len(roots) and all(re.fullmatch(r'[A-Za-z]:\\(?:[A-Za-z0-9_.~ -]+\\)*[A-Za-z0-9_.~ -]+',p,re.I) and not any(c in ('.','..') for c in p.split('\\')) for p in roots) and any(re.fullmatch(r'[A-Za-z]:\\Users\\[A-Za-z0-9_.~ -]+\\AppData\\Local\\Temp',p,re.I) for p in roots),'exact bounded native runner and profile TEMP aliases')
 pre=j(root,'uninstall-alias-preflight.json');keys(pre,'actualResolvedAliases aliasCount verifiedCanonicalIdentity','actual pre-mutation native aliases')
 yes(pre,'verifiedCanonicalIdentity');must(integer(pre['aliasCount']) and pre['aliasCount']==len(roots) and pre['actualResolvedAliases']==roots,'exact same verified native aliases before mutation and during uninstall') 
 def sameclone(p):
  if type(p)is not str:return False
  if re.match(r'^\\\\\?\\[A-Za-z]:\\',p):p=p[4:]
  return any(p.casefold()==(r+'\\'+key).casefold() for r in roots)
 must(sameclone(d['childPath']) and re.fullmatch(r'[A-Za-z]:\\Program Files\\Weave\\unins000\.exe',d['originalPath'],re.I) and re.fullmatch(r'[A-Za-z]:\\(?:[^\\:"<>|?*]+\\)*windows\\artifacts\\public-readback\\uninstall\.log',d['logPath'],re.I) and not any(x in ('.','..') for x in d['logPath'].split('\\')),'actual recorded exact original, second-phase and output paths')
 b=raw(root,'uninstall.log',16*1024*1024);must(len(b)==d['logBytes'] and h(b)==d['logSHA256']==step['logSHA256'],'same actual writer-excluding leased raw log')
 lines=[l for l in b.decode('utf-8-sig').splitlines() if l];prefix=r'^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3}   '
 def field(k):
  vals=[m.group(1) for l in lines if (m:=re.fullmatch(prefix+re.escape(k)+r'(.*)',l))];must(len(vals)==1,'exact single actual log origin '+k);return vals[0]
 must(field('Original Uninstall EXE: ').casefold()==d['originalPath'].casefold() and sameclone(field('Current Uninstall EXE: ')),'raw log same observed actual child and original')
 must(re.fullmatch(r'/SECONDPHASE="'+re.escape(d['originalPath'])+r'" /FIRSTPHASEWND=\$[0-9A-F]+ /VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /LOG="'+re.escape(d['logPath'])+'"',field('Uninstall command line: '),re.I),'raw actual exact two-phase command binding')
 last=-1
 for marker in ('Weave setup uninstall completed.','Uninstallation process succeeded.','Removed all? Yes','Need to restart Windows? No','Log closed.'):
  ix=[i for i,l in enumerate(lines) if re.fullmatch(prefix+re.escape(marker),l)];must(len(ix)==1 and ix[0]>last,'actual unique ordered log closure');last=ix[0]
 must(last==len(lines)-1,'actual complete final log closure')
 return d

def verify(root,head,run,manifest_sha):
 must(hexn(head,40) and re.fullmatch(r'[0-9]+',run) and hexn(manifest_sha,64),'exact official head/run/manifest')
 m=j(root,'public-release-metadata.json');keys(m,'head run releaseId tag tagCommit publishedAt draft installerId installerSHA256 installerBytes feedId feedSHA256 feedBytes','actual public metadata')
 must(m['head']==head and m['run']==run and m['releaseId']==504009221 and m['tag']=='refs/tags/windows-v0.5.3' and m['tagCommit']==PARENT and type(m['publishedAt'])is str and re.fullmatch(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z',m['publishedAt']) and m['draft']is False and m['installerId']==972005705 and m['installerSHA256']=='sha256:'+NEW and m['installerBytes']==105877888 and m['feedId']==972005703 and m['feedSHA256']=='sha256:'+FEED and m['feedBytes']==632,'exact actually public metadata')
 p=j(root,'public-old-parser-readback.json');keys(p,'scope version feedSHA256 installerSHA256 bytes actualOldParser actualPublicTransport actualGuiOffer actualInstallation','real deployed-source parser')
 must(p['version']=='0.5.3' and p['feedSHA256']==FEED and p['installerSHA256']==NEW and p['bytes']==105877888,'actual staged exact signed candidate');yes(p,'actualOldParser','actualPublicTransport');no(p,'actualGuiOffer','actualInstallation')
 s=j(root,'public-old-signature.json');keys(s,'signatureType status keySha256 certSha256 version selfIssued','actual old native signature');must(s['signatureType']=='Authenticode' and integer(s['status']) and (s['status']==0 or s['status']==2148204809 and s['selfIssued']is True) and s['keySha256']==K0 and s['certSha256']==CERT and s['version']=='0.5.1' and type(s['selfIssued'])is bool,'exact old signed binary trust')
 o=j(root,'old-live-offer.json');keys(o,'scope actualOldVersion releasedVersion actualOfferedTitle actualOffer actualNormalExit ordinaryNonAdmin ownerMatched actualCapture installerInvoked errorHResult','actual installed old GUI receipt')
 must(o['actualOldVersion']=='0.5.1' and o['releasedVersion']=='0.5.3' and o['actualOfferedTitle']in('Update available: 0.5.3','发现新版本 0.5.3') and integer(o['errorHResult']) and o['errorHResult']==0,'actual old exact public version dialog');yes(o,'actualOffer','actualNormalExit','ordinaryNonAdmin','ownerMatched');no(o,'installerInvoked')
 x=o['actualCapture'];keys(x,'sha256 width height physicalOwnedForeground','actual physical capture');yes(x,'physicalOwnedForeground');b=raw(root,'actual-old-live-offer.png',16*1024*1024);must(hexn(x['sha256'],64) and h(b)==x['sha256'] and b[:8]==b'\x89PNG\r\n\x1a\n' and b[12:16]==b'IHDR' and integer(x['width']) and integer(x['height']) and 300<=x['width']<=8192 and 200<=x['height']<=8192 and struct.unpack('>II',b[16:24])==(x['width'],x['height']),'actual owned modal PNG hash/geometry')
 t=j(root,'terminal.json');keys(t,'scope head run manifestSHA256 stage allPassed ownedOrdinaryAccountRetired ownedOrdinaryProfileRetired oldInstallRetired interactiveUpgradeInvoked errorHResult steps','actual terminal exact');must(t['head']==head and t['run']==run and t['manifestSHA256']==manifest_sha and t['stage']=='complete' and t['errorHResult']==0 and integer(t['errorHResult']) and type(t['steps'])is list and len(t['steps'])==2,'actual complete same-run old install/uninstall');yes(t,'allPassed','ownedOrdinaryAccountRetired','ownedOrdinaryProfileRetired','oldInstallRetired');no(t,'interactiveUpgradeInvoked')
 for step,name,digest in zip(t['steps'],('signed-old-install','uninstall'),(OLD,None)):
  keys(step,'name exitCode expectedSuccess updateMode installerSHA256 postInstallerFile elapsedMs logSHA256','actual exact individual setup')
  must(step['name']==name and integer(step['exitCode']) and step['exitCode']==0 and step['expectedSuccess']is True and step['updateMode']is False and hexn(step['installerSHA256'],64) and (digest is None or step['installerSHA256']==digest) and step['postInstallerFile']in(('same','retired') if digest is None else ('same',)) and integer(step['elapsedMs']) and 0<=step['elapsedMs']<=250000 and h(raw(root,name+'.log',16*1024*1024))==step['logSHA256'],'actual same exact old install or uninstall')
 uninstall_drain(root,t['steps'][-1])
 return dict(scope='Actual public release, signed bytes through deployed 0.5.1 source parser, actual installed 0.5.1 GUI offer & Later, ordinary account/install retired; no interactive upgrade execution',head=head,run=run,manifestSHA256=manifest_sha,publicReleaseId=504009221,exactInstallerSHA256=NEW,exactFeedSHA256=FEED,actualPublicReadback=True,actualOldGuiOffered=True,actualNormalClose=True,oldInstallRetired=True,actualUninstallSecondPhaseRetired=True,interactiveUpgradeInvoked=False,opticalIndependentReviewRequired=True)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);p.add_argument('--manifest-sha',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.head,a.run,a.manifest_sha),indent=2))
