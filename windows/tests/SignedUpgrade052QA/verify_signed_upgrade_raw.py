"""Independent actual signed-upgrade receipt gate. No publication or live OTA claim from prepublication native install evidence."""
from pathlib import Path
import argparse,hashlib,json,re,struct,sys
K0='2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873';OLD='5fc1f9742e40821b3f096a2aba04a2b34b71a28d374487377ba0b57a700eaf4e';OLD_FEED='31fd72df5b63d3f84ae0964536f668a52902436dea75d567c1fef159a8be030c';PREF='5feceb66ffc86f38d952786c6d696c79c2dbc239dd4e91b46729d73a27fb57e9';CLOSE=hashlib.sha256(b'exit').hexdigest()
def must(x,m):
 if not x:raise ValueError(m)
def keys(v,n,m):must(type(v)is dict and set(v)==set(n.split()),m)
def yes(x,*k):must(all(x[n]is True for n in k),'actual yes '+','.join(k))
def no(x,*k):must(all(x[n]is False for n in k),'actual no '+','.join(k))
def integer(v):return type(v)is int
def hexn(v,n):return type(v)is str and re.fullmatch('[0-9a-f]{'+str(n)+'}',v)is not None
def h(b):return hashlib.sha256(b).hexdigest()
def pairs(rows):
 d={}
 for k,v in rows:must(k not in d,'duplicate JSON property');d[k]=v
 return d
def raw(root,n,limit=8*1024*1024):
 p=root/n;must(root.is_dir()and not root.is_symlink()and p.is_file()and not p.is_symlink()and p.resolve().parent==root.resolve()and 0<p.stat().st_size<=limit,'bounded regular raw file '+n);b=p.read_bytes();must(len(b)==p.stat().st_size,'stable raw bytes');return b
def j(root,n):return json.loads(raw(root,n).decode('utf-8-sig'),object_pairs_hook=pairs,parse_constant=lambda _:(_ for _ in ()).throw(ValueError('nonfinite')))
def tree(d):
 must(type(d)is dict and 1<=len(d)<=2000 and len({x.lower()for x in d})==len(d),'exact bounded regular payload tree');total=0
 for name,v in d.items():
  must(re.fullmatch(r'[a-zA-Z0-9_.-]+(?:/[a-zA-Z0-9_.-]+)*',name)and all(x not in ('.','..')for x in name.split('/')),'actual safe unique payload path');keys(v,'bytes sha256','payload row');must(integer(v['bytes'])and v['bytes']>=0 and hexn(v['sha256'],64),'actual payload member');total+=v['bytes']
 must(total<=2*1024**3,'bounded payload tree bytes');return d

def png(root,n,expected):
 b=raw(root,n,16*1024*1024);must(h(b)==expected and b[:8]==b'\x89PNG\r\n\x1a\n'and b[12:16]==b'IHDR'and len(b)>=33,'actual startup PNG bound hash');w,hg=struct.unpack('>II',b[16:24]);must(100<=w<=8192 and 100<=hg<=8192,'actual startup capture dimensions');return [w,hg]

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
 must(sameclone(d['childPath']) and re.fullmatch(r'[A-Za-z]:\\Program Files\\Weave\\unins000\.exe',d['originalPath'],re.I) and re.fullmatch(r'[A-Za-z]:\\(?:[^\\:"<>|?*]+\\)*windows\\artifacts\\signed-upgrade-acceptance\\uninstall\.log',d['logPath'],re.I) and not any(x in ('.','..') for x in d['logPath'].split('\\')),'actual recorded exact original, second-phase and output paths')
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

def verify(root,manifest,manifestsha,head,run):
 rawmanifest=manifest.read_bytes();must(hexn(manifestsha,64)and h(rawmanifest)==manifestsha and hexn(head,40)and type(run)is str and re.fullmatch('[0-9]+',run),'exact immutable root intake and official head/run');i=json.loads(rawmanifest,object_pairs_hook=pairs);must(i['schema']=='weave-signed-upgrade-intake-v1'and i['version']=='0.5.6'and hexn(i['productCommit'],40),'candidate intake identity');c=i['candidate'];f=i['failureFixture'];cert=c['signerCertSha256'];must(hexn(cert,64)and c['signerKeySha256']==K0 and c['buildCommit']=='81e8d434278b960d7fe6e63e7125dec0b7148444' and c['buildTree']==i['productTree']=='55110db98d68fde705919bce7d228f7017d5bb07','same enrolled signer and original signed installer direct BuildId')
 a=j(root,'signed-inputs.json');keys(a,'scope head run intakeSHA256 oldSHA256 newSHA256 oldFeedSHA256 newFeedSHA256 oldSigner newSigner oldParserActual newParserActual sourceIdenticalToDeployed probeSHA256 probeSourceExact syntheticFailureSHA256','exact actual input receipt');must(a['head']==head and a['run']==run and a['intakeSHA256']==manifestsha and a['oldSHA256']==OLD and a['newSHA256']==c['sha256']and a['oldFeedSHA256']==OLD_FEED and a['newFeedSHA256']==c['feedSha256']and a['syntheticFailureSHA256']==f['sha256'],'same actual signed byte provenance');must(hexn(a['probeSHA256'],64),'actual source-linked probe binary');yes(a,'oldParserActual','newParserActual','sourceIdenticalToDeployed','probeSourceExact')
 for s,version in ((a['oldSigner'],'0.5.5'),(a['newSigner'],'0.5.6')):
  keys(s,'signatureType status keySha256 certSha256 version selfIssued','native signature receipt');must(s['signatureType']=='Authenticode'and s['keySha256']==K0 and s['certSha256']==cert and s['version']==version and type(s['selfIssued'])is bool and integer(s['status'])and (s['status']==0 or s['status']==2148204809 and s['selfIssued']is True),'precise same original K0 native signer status')
 terminal=j(root,'terminal.json');keys(terminal,'scope head run intakeSHA256 stage allPassed uninstallVerified ownedOrdinaryAccountRetired ownedOrdinaryProfileRetired actualInteractiveRelaunch actualExternalLiveOta errorHResult steps','actual terminal schema');must(terminal['head']==head and terminal['run']==run and terminal['intakeSHA256']==manifestsha and terminal['stage']=='complete'and integer(terminal['errorHResult'])and terminal['errorHResult']==0,'actual terminal same official run');yes(terminal,'allPassed','uninstallVerified','ownedOrdinaryAccountRetired','ownedOrdinaryProfileRetired');no(terminal,'actualInteractiveRelaunch','actualExternalLiveOta')
 scenarios=[('signed-old-install',True,False,OLD),('synthetic-candidate-activation-failure',False,True,f['sha256']),('signed-candidate-upgrade',True,True,c['sha256']),('uninstall',True,False,None)];must(type(terminal['steps'])is list and len(terminal['steps'])==len(scenarios),'exact actual setup transaction sequence')
 for step,(name,want,mode,sha)in zip(terminal['steps'],scenarios):
  keys(step,'name exitCode expectedSuccess updateMode installerSHA256 postInstallerFile elapsedMs logSHA256','actual setup receipt');must(step['name']==name and step['expectedSuccess']is want and step['updateMode']is mode and integer(step['exitCode'])and (step['exitCode']==0)is want and integer(step['elapsedMs'])and 0<=step['elapsedMs']<=250000 and hexn(step['installerSHA256'],64)and (sha is None or step['installerSHA256']==sha)and step['postInstallerFile']in (('same','retired')if name=='uninstall'else('same',))and h(raw(root,name+'.log',16*1024*1024))==step['logSHA256'],'actual sequential exact signed/fault setup receipt')
 drain=uninstall_drain(root,terminal['steps'][-1])
 d=j(root,'continuity.json');keys(d,'oldVersion newVersion oldRelease newRelease oldPayloadFiles newPayloadFiles oldRollbackExact oldPayloadPreservedAfterUpgrade oldShortcutsRestored newShortcutsTargetNew oldShortcutHashes rollbackShortcutHashes newShortcutHashes oldData rollbackData newBeforeData newData postUninstallData uninstallServiceAbsent uninstallKnownExecutableAbsent actualInteractiveRelaunch actualExternalLiveOta','actual cross-version continuity schema');must(d['oldVersion']=='0.5.5'and d['newVersion']=='0.5.6'and re.fullmatch('[0-9a-f]{40}-[0-9a-f]{16}',d['oldRelease'])and re.fullmatch(c['buildCommit']+'-[0-9a-f]{16}',d['newRelease'])and d['oldRelease']!=d['newRelease'],'exact real versioned service release identity');yes(d,'oldRollbackExact','oldPayloadPreservedAfterUpgrade','oldShortcutsRestored','newShortcutsTargetNew','uninstallServiceAbsent','uninstallKnownExecutableAbsent');no(d,'actualInteractiveRelaunch','actualExternalLiveOta')
 t=tree(j(root,'old-install-manifest.json'));t2=tree(j(root,'new-install-manifest.json'));must(t==tree(j(root,'rollback-restore-manifest.json'))==tree(j(root,'old-after-upgrade-manifest.json'))and len(t)==d['oldPayloadFiles']and len(t2)==d['newPayloadFiles']and 'Weave.Windows.exe'in t and 'Weave.Windows.exe'in t2 and t['Weave.Windows.exe']['sha256']!=t2['Weave.Windows.exe']['sha256'],'actual exact old payload retained through failed and successful update')
 for k in ('oldShortcutHashes','rollbackShortcutHashes','newShortcutHashes'):must(type(d[k])is list and len(d[k])==2 and all(hexn(x,64)for x in d[k]),'actual two shortcut digests')
 must(d['oldShortcutHashes']==d['rollbackShortcutHashes']and d['newShortcutHashes']!=d['oldShortcutHashes'],'actual preceding shortcuts restored and new targets distinct')
 boundary=j(root,'new-upgrade-boundary.json');keys(boundary,'oldRelease newRelease observedVersion expectedBuildId newServiceImageDistinct exactSignedBuildId oldPayloadExact newShortcutCount newShortcutHashes noPendingRecovery exactNewVersion','actual individually recorded hard upgrade predicates');must(boundary['oldRelease']==d['oldRelease'] and boundary['newRelease']==d['newRelease'] and boundary['observedVersion']=='0.5.6' and boundary['expectedBuildId']==c['buildCommit'] and integer(boundary['newShortcutCount']) and boundary['newShortcutCount']==2 and boundary['newShortcutHashes']==d['newShortcutHashes'],'actual new release exact direct installer provenance and shortcuts');yes(boundary,'newServiceImageDistinct','exactSignedBuildId','oldPayloadExact','noPendingRecovery','exactNewVersion')
 baseline=d['oldData'];keys(baseline,'sentinelHash preferenceHash closeHash exactProfile','actual original ordinary profile');must(hexn(baseline['sentinelHash'],64)and baseline['preferenceHash']==PREF and baseline['closeHash']==CLOSE and baseline['exactProfile']is True,'actual old ordinary preference write');must(all(d[k]==baseline for k in ('rollbackData','newBeforeData','newData','postUninstallData')),'actual same profile data survives rollback/upgrade/uninstall')
 optics={};pids=[]
 for mode,version,start in [('seed-old','0.5.5','On'),('reopened-old','0.5.5','Off'),('opened-new','0.5.6','Off')]:
  x=j(root,mode+'.json');keys(x,'scope mode version ownedPid ordinarySidMatches ordinaryNonAdmin actualReady normalExit toggleBefore toggleAfter sentinelHash preferenceHash captureSHA256 errorHResult','actual installed ordinary UI state');must(x['mode']==mode and x['version']==version and integer(x['ownedPid'])and x['ownedPid']>0 and x['toggleBefore']==start and x['toggleAfter']=='Off'and x['sentinelHash']==baseline['sentinelHash']and x['preferenceHash']==PREF and integer(x['errorHResult'])and x['errorHResult']==0,'actual installed ordinary user saved setting readback');yes(x,'ordinarySidMatches','ordinaryNonAdmin','actualReady','normalExit');optics[mode]=png(root,mode+'.png',x['captureSHA256']);pids.append(x['ownedPid'])
 prior=j(root,'prior-pair-proof.json');must(prior['sourceRun']==52864483342 and prior['sourceHead']=='b35f78fbbb40a760b9d1a14f0cbf11c87445cde4' and prior['actualArtifactId']==18288211218 and prior['actualArtifactSHA256']=='456d12243804b6eec9a3ad450705c1ab667e84a05b09158ace66ed551d908f95' and h(raw(root,'prior-pair-proof.json'))=='67e22aba66a805376b857064097915553fa6d604c7fad7490715df1f50065c0f','exact prior actual same shipping proof, not re-execution')
 summary=prior['summary'];must(summary['allPassed']is True and summary['sequence']==['A1','B1','B2','A2'] and summary['oldAttempted']==summary['newAttempted']==32,'exact paired actual ABBA roster')
 import statistics
 seen=set();oldRows=[];newRows=[]
 for label in ('A1','B1','B2','A2'):
  actual=prior['runs'][label];old=label.startswith('A');expectedHash=(t if old else t2)['Weave.Windows.exe']['sha256']
  must(actual['label']==label and actual['version']==('0.5.5' if old else '0.5.6') and actual['sha256']==expectedHash and actual['admitted'] is True and actual['normalExit'] is True and actual['errorType'] is None and integer(actual['pid']) and actual['pid']>0 and type(actual['birthUTC'])is str and actual['birthUTC'] and (actual['pid'],actual['birthUTC'])not in seen and integer(actual['hwnd']) and actual['hwnd']>0 and len(actual['rows'])==16,'actual exact paired GUI identity and normal exit')
  seen.add((actual['pid'],actual['birthUTC']));pin=prior['actualRawMembers']['signed-upgrade-acceptance/paired-theme/'+label+'/actual-start.png'];must(pin['sha256']==actual['actualInitialCapture'] and pin['bytes']>100,'prior actual screenshot raw archive pin')
  count=0
  for n,row in enumerate(actual['rows']):
   must(row['index']==n and row['pid']==actual['pid']and row['hwnd']==actual['hwnd'] and row['input']==('UIA.Invoke' if old else 'UIA.Toggle') and row['pre']in ('Light','Dark')and row['expected']==('Dark' if row['pre']=='Light' else 'Light') and row['observed']in ('Light','Dark'),'actual paired input identity')
   passed=row['observed']==row['expected'] and row['disk']=='v3:0:'+row['expected'].lower()
   must(row['passed']is passed and type(row['invokeMs'])in (float,int) and row['invokeMs']>=0,'actual native paired action outcome')
   if passed:
    must(type(row['selectionMs'])in (float,int) and row['selectionMs']>=row['invokeMs'] and type(row['durableMs'])in (float,int) and row['durableMs']>=row['invokeMs'],'actual mode and durable timings')
    (oldRows if old else newRows).append(row['selectionMs']);count+=1
  must(count==actual['passCount'] and (old or count==16),'actual candidate all16; old failures retained')
 must(len(newRows)==32 and len(oldRows)==summary['oldPassed'] and summary['newPassed']==32 and abs(statistics.median(newRows)-summary['newSelectionMedianMS'])<1e-6 and ((not oldRows and summary['oldSelectionMedianMS']is None) or abs(statistics.median(oldRows)-summary['oldSelectionMedianMS'])<1e-6),'actual paired median and per-input replay')
 live=root/'live-old-gui';before=j(live,'before.json');after=j(live,'after.json')
 must(before['pid']==after['pid'] and before['birthUTC']==after['birthUTC'] and before['sha256']==t['Weave.Windows.exe']['sha256'] and before['rendered']is True and before['closeMode']=='tray' and after['exited']is True and after['exitCode']==0 and after['markerAndTrayPreferenceUnchanged']is True and after['testDidNotCloseBeforeUpgrade']is False and after['legacyExplicitTrayExit']is True,'actual signed old GUI explicit existing tray exit before signed legacy migration, profile unchanged')
 png(live,'actual-before.png',before['actualCaptureSHA256'])
 menu=j(live,'legacy-tray-action.json');must(menu==j(live,'legacy-tray-admission.json'),'exact same actual pre-action and post-click owning menu receipt');must(menu['pid']==before['pid'] and menu['birthUTC']==before['birthUTC']and menu['hwnd']==before['hwnd']and integer(menu['popup'])and menu['popup']>0 and integer(menu['thread'])and menu['thread']>0 and menu['menuClass']=='#32768'and menu['item']in('Disconnect and quit','断开并退出')and menu['action']=='actual exact owned native menu click'and menu['itemId']==2 and menu['oldDefaultTray']is True and menu['noPreferenceMutation']is True,'actual exact native legacy tray action')
 must(png(live,'actual-legacy-tray-menu.png',menu['captureSHA256'])==[menu['captureWidth'],menu['captureHeight']],'actual native menu screenshot digest/geometry')
 census=j(live,'legacy-native-menu-census.json');must(census['found']is True and census['pid']==before['pid'] and census['birthUTC']==before['birthUTC']and len(census['rows'])>0 and census['rows'][-1]['menuOwnerMatch']is True and census['rows'][-1]['exactQuitCount']==1,'actual native documented menu command census')

 # Optical decode/visual review remains independently required. Header/hash alone is not visual acceptance.
 return dict(scope='actual signed old install/cross-version rollback/new install/ordinary preference persistence/uninstall ONLY; postpublication live OTA and optical review separate',head=head,run=run,oldSignedInstallerSHA256=OLD,newSignedInstallerSHA256=c['sha256'],oldFiles=len(t),newFiles=len(t2),actualFourTransactions=True,actualUninstallSecondPhaseRetired=True,actualUninstallLogLeased=True,actualThreeOrdinaryGuiReopens=True,actualRollbackPayloadUnchanged=True,actualOrdinaryProfileRetired=True,actualPublicOta=False,actualPairedTheme=True,actualOldThemePassed=len(oldRows),actualNewThemePassed=len(newRows),actualLiveOldNormalExit=True,actualLegacyExplicitTrayExit=True,actualOwnerCloseSeparateRequired=True,priorPairedThemeActualSourceRun=52864483342,opticalHeaderGeometry=optics)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--intake',type=Path,required=True);p.add_argument('--intake-sha',required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.intake,a.intake_sha,a.head,a.run),indent=2))
