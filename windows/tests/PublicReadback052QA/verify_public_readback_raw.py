"""Strict raw post-publication old GUI notification + real old-parser exact bytes.
No UAC/install via GUI claim, and no public mutation."""
from pathlib import Path
import argparse,hashlib,json,re,struct,sys
OLD='dfc043eac647b1bfbefbcaf0e0d14575c581cba198ba5463f8ed3b4f5cd2527b'
NEW='0404fee18469c3b58b79940fe65148bb907bee83746fc3928b31b1bd3f7f1852'
FEED='345dff3bb775384b2e3a5f1b0e6f555411bd4a2d0d1a36ca24d40eee06ca08f0'
PARENT='6050d85bdfb6bbf6fed9044dad9484f16efadcd6';CERT='77e13c17a419f0172d6799e805dbe46b07a068514c13ae296b8b57345a8c790e';K0='2514ea32cb049f99cfa86c2b2c00e94d36121161f87cd831a517758ab2fa5873'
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
def offer_ownership(x,title):
 keys(x,'scope before after lastCensus actualLaterDismissed','actual owned modal receipt schema');yes(x,'actualLaterDismissed')
 a=x['before'];must(a==x['after'],'actual pre/post modal unchanged');keys(a,'pid root titleText primary later','exact selected owned roles')
 pid=a['pid'];must(integer(pid) and pid>0,'exact owned PID');root=a['root'];pr=a['primary'];la=a['later'];tt=a['titleText']
 rows=[root,pr,la]+([] if tt is None else [tt]);ids=set()
 for q in rows:
  keys(q,'id pid role name enabled visible bounds ancestors','actual selected peer raw fields');must(integer(q['pid']) and q['pid']==pid and type(q['id'])is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+)+',q['id']) and q['id']not in ids and q['visible']is True and type(q['enabled'])is bool,'exact distinct same PID visible peer');ids.add(q['id'])
  anc=q['ancestors'];must(type(anc)is list and 0<len(anc)<=48 and len(set(anc))==len(anc) and q['id']not in anc and all(type(y)is str and re.fullmatch(r'-?[0-9]+(?::-?[0-9]+)+',y) for y in anc),'actual bounded raw ancestors')
  b=q['bounds'];must(type(b)is list and len(b)==4 and all(type(n)in(int,float) and __import__('math').isfinite(n)for n in b)and b[2]>0 and b[3]>0,'actual finite visible geometry')
 must(root['role']=='ControlType.Window' and root['name']==title and pr['role']==la['role']=='ControlType.Button' and pr['enabled']is True and la['enabled']is True,'one actual Window and enabled buttons')
 loc=0 if title=='Update available: 0.5.11' else 1
 must(pr['name']==('Download and install','下载并安装')[loc]and la['name']==('Later','稍后')[loc],'exact same locale actions')
 if tt is not None:must(tt['role']=='ControlType.Text' and tt['name']==title,'same exact title text inside dialog')
 rb=root['bounds']
 for q in rows[1:]:
  b=q['bounds'];must(root['id']in q['ancestors'] and q['ancestors'][q['ancestors'].index(root['id'])+1:]==root['ancestors'] and b[0]>=rb[0]-1 and b[1]>=rb[1]-1 and b[0]+b[2]<=rb[0]+rb[2]+1 and b[1]+b[3]<=rb[1]+rb[3]+1,'actual descendant within same modal')
 c=x['lastCensus'];keys(c,'titles primary later','actual exact raw final census');must(c['primary']==[pr]and c['later']==[la]and sorted(c['titles'],key=lambda q:q['id'])==sorted([root]+([]if tt is None else [tt]),key=lambda q:q['id']),'actual exact final selected role census')

def frame_rect(x):
 keys(x,'left top right bottom','actual physical native rect')
 must(all(integer(v) and -(2**31)<=v<2**31 for v in x.values()) and 0<x['right']-x['left']<=16384 and 0<x['bottom']-x['top']<=16384,'actual finite native geometry')
 return x
def frame_contains(a,b):
 return a['left']<=b['left']<b['right']<=a['right'] and a['top']<=b['top']<b['bottom']<=a['bottom']
def frame_geo(x):
 keys(x,'pid hwnd foreground monitorId window frame monitor work','exact native frame geometry')
 must(all(integer(x[k]) and x[k]>0 for k in ('pid','hwnd','foreground','monitorId')) and x['hwnd']==x['foreground'],'actual same foreground native owner')
 for k in ('window','frame','monitor','work'):frame_rect(x[k])
 must(frame_contains(x['window'],x['frame']) and frame_contains(x['monitor'],x['work']),'actual exact native outer/DWM and monitor/work mapping')
 return x
def frame_identity(x):return tuple(x[k]for k in ('pid','hwnd','foreground','monitorId','monitor','work'))
def frame_plan(x):
 x=frame_geo(x);w=x['window'];f=x['frame'];a=x['work'];width=w['right']-w['left'];height=w['bottom']-w['top']
 if frame_contains(a,f):return dict(move=False,x=w['left'],y=w['top'],width=width,height=height)
 width=min(width,a['right']-a['left']-32);height=min(height,a['bottom']-a['top']-32)
 must(300<=width<=8192 and 200<=height<=8192,'actual usable physical work area')
 return dict(move=True,x=max(a['left']+16,min(w['left'],a['right']-16-width)),y=max(a['top']+16,min(w['top'],a['bottom']-16-height)),width=width,height=height)
def frame_proof(f,c,o,shot):
 keys(f,'scope before plan after moveCount samples complete','actual native owned fit receipt');yes(f,'complete')
 b=frame_geo(f['before']);a=frame_geo(f['after']);plan=frame_plan(b);keys(f['plan'],'move x y width height','exact frame plan')
 must(type(f['plan']['move'])is bool and all(integer(f['plan'][k])for k in ('x','y','width','height')) and f['plan']==plan and integer(f['moveCount']) and f['moveCount']==int(plan['move']),'actual exact zero/one native fit plan')
 must(frame_identity(a)==frame_identity(b) and frame_contains(a['work'],a['frame']),'actual same owned monitor/contained physical final frame')
 samples=f['samples'];must(type(samples)is list and 2<=len(samples)<=20,'actual bounded native settle samples')
 last=-1;previous=None
 for i,s in enumerate(samples):
  keys(s,'ms geometry','actual sample shape');x=frame_geo(s['geometry']);must(integer(s['ms']) and last<=s['ms']<=2300 and frame_identity(x)==frame_identity(b),'actual bounded exact same-owner fit samples');eligible=previous is not None and s['ms']-last>=100 and previous==x and frame_contains(x['work'],x['frame']);must(eligible is (i==len(samples)-1),'actual first bounded stable fit group');last=s['ms'];previous=x
 must(samples[-1]['geometry']==samples[-2]['geometry']==a and samples[-1]['ms']-samples[-2]['ms']>=100,'actual stable exact native rect')
 keys(c,'before after singleCapture','actual one screenshot native geometry');yes(c,'singleCapture');s=frame_geo(c['before']);must(s==c['after'] and frame_identity(s)==frame_identity(a) and frame_contains(s['work'],s['frame']),'actual entire same owned DWM frame and stable capture')
 must(s['pid']==o['before']['pid'] and s['frame']['right']-s['frame']['left']==shot['width'] and s['frame']['bottom']-s['frame']['top']==shot['height'],'actual independently joined UIA owner and complete PNG rectangle')
 for q in (o['before']['titleText'],o['before']['primary'],o['before']['later']):
  if q is None:continue
  r=q['bounds'];x=s['frame'];must(x['left']<=r[0] and x['top']<=r[1] and r[0]+r[2]<=x['right'] and r[1]+r[3]<=x['bottom'],'actual exact visible modal action/title within full DWM image')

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
 must(m['head']==head and m['run']==run and m['releaseId']==505816233 and m['tag']=='refs/tags/windows-v0.5.11' and m['tagCommit']==PARENT and type(m['publishedAt'])is str and re.fullmatch(r'\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z',m['publishedAt']) and m['draft']is False and m['installerId']==980125670 and m['installerSHA256']=='sha256:'+NEW and m['installerBytes']==119341456 and m['feedId']==980125669 and m['feedSHA256']=='sha256:'+FEED and m['feedBytes']==633,'exact actually public metadata')
 p=j(root,'public-old-parser-readback.json');keys(p,'scope version feedSHA256 installerSHA256 bytes actualOldParser actualPublicTransport actualGuiOffer actualInstallation','real deployed-source parser')
 must(p['version']=='0.5.11' and p['feedSHA256']==FEED and p['installerSHA256']==NEW and p['bytes']==119341456,'actual staged exact signed candidate');yes(p,'actualOldParser','actualPublicTransport');no(p,'actualGuiOffer','actualInstallation')
 s=j(root,'public-old-signature.json');keys(s,'signatureType status keySha256 certSha256 version selfIssued','actual old native signature');must(s['signatureType']=='Authenticode' and integer(s['status']) and (s['status']==0 or s['status']==2148204809 and s['selfIssued']is True) and s['keySha256']==K0 and s['certSha256']==CERT and s['version']=='0.5.10' and type(s['selfIssued'])is bool,'exact old signed binary trust')
 o=j(root,'old-live-offer.json');keys(o,'scope actualOldVersion releasedVersion actualOfferedTitle actualOffer actualNormalExit ordinaryNonAdmin ownerMatched actualCapture installerInvoked errorHResult','actual installed old GUI receipt')
 must(o['actualOldVersion']=='0.5.10' and o['releasedVersion']=='0.5.11' and o['actualOfferedTitle']in('Update available: 0.5.11','发现新版本 0.5.11') and integer(o['errorHResult']) and o['errorHResult']==0,'actual old exact public version dialog');yes(o,'actualOffer','actualNormalExit','ordinaryNonAdmin','ownerMatched');no(o,'installerInvoked');offer_ownership(j(root,'old-live-ownership.json'),o['actualOfferedTitle'])
 x=o['actualCapture'];keys(x,'sha256 width height physicalOwnedForeground','actual physical capture');yes(x,'physicalOwnedForeground');b=raw(root,'actual-old-live-offer.png',16*1024*1024);must(hexn(x['sha256'],64) and h(b)==x['sha256'] and b[:8]==b'\x89PNG\r\n\x1a\n' and b[12:16]==b'IHDR' and integer(x['width']) and integer(x['height']) and 300<=x['width']<=8192 and 200<=x['height']<=8192 and struct.unpack('>II',b[16:24])==(x['width'],x['height']),'actual owned modal PNG hash/geometry')
 frame_proof(j(root,'actual-window-fit.json'),j(root,'actual-capture-frame.json'),j(root,'old-live-ownership.json'),x)
 tr=j(root,'public-metadata-transport.json');must(tr['noCrossHostToken']is True and len(tr['actualRows'])==2,'actual public metadata transport');expected_meta=['/repos/sundaysebasidian-byte/weave-client/releases/505816233','/repos/sundaysebasidian-byte/weave-client/git/ref/tags/windows-v0.5.11']
 for row,path in zip(tr['actualRows'],expected_meta):
  must(row['path']==path and row['noRedirect']is True,'exact fixed metadata paths')
  if row['authenticatedFallback']:must(row['anonymousStatus']in (403,429)and row['rateLimited']is True and row['rateMessage']is True and (row['remainingZero']is True or row['retryAfter']is True)and row['authenticatedStatus']==200,'actual explicit provider rate limit and exact same-repo fallback')
  else:must(row['anonymousStatus']==200 and row['rateLimited']is False,'actual anonymous public metadata')
 iroot=root/'interactive-public-install';it=j(iroot,'interactive-terminal.json');ps=j(iroot,'actual-primary-stage.json')
 must(it['stage']=='complete' and it['errorType']is None and all(it[k]is True for k in ('allPassed','admitted','primaryClicked','stageVerified','actualInstallerStarted','actualNewInstalled','actualOldNormalExit','actualInstallerNormalExit','markerAndTrayPreferenceUnchanged'))and it['actualLegacyExplicitTrayExit']is False and it['uacPolicyChanged']is False and it['actualOrdinaryUacConsentTested']is False,'actual hosted primary download and completed installer, not UAC consent claim')
 must(ps['primaryClicked']is True and ps['exactStageSHA']is True and ps['existingHostedAdmin']is True and ps['uacPolicyChanged']is False and ps['offer']==it['actualOffer'] and ps['installer']==it['actualInstaller'],'same actual primary offer and exact staged installer')
 before=j(iroot,'old-primary-owner-before.json');after=j(iroot,'old-primary-owner-after.json')
 must(before['pid']==after['pid']==ps['offer']['oldPid'] and before['birthUTC']==after['birthUTC']==ps['offer']['birthUTC'] and before['defaultTray']is True and before['manualQuitInvoked']is False and after['manualQuitInvoked']is False and after['retired']is True and integer(after['exitCode'])and after['exitCode']==0 and after['sameImageSHA256']==before['imageSHA256']and after['markerUnchanged']is True and after['trayPreferenceUnchanged']is True and hexn(before['imageSHA256'],64)and hexn(before['markerSHA256'],64)and hexn(before['closeSHA256'],64),'actual same .10 primary GUI normal retirement without manual quit')
 ip=ps['installer'];offer=ps['offer'];must(ip['sha256']==NEW and ip['bytes']==119341456 and ip['actualUpdateMode']is True and integer(ip['pid'])and ip['pid']>0 and ip['pid']!=offer['oldPid']and ip['parentGuiPid']==offer['oldPid']and ip['downloadMS']>=0 and re.search(r'(?i)\\weave-public-primary-011-profile\\windows-updates\\[a-f0-9]{32}\\weave-setup\.exe$',ip['actualStagePath']) is not None,'actual signed public stage exact bytes and process')
 b=raw(iroot,'actual-primary-offer.png',16*1024*1024);x=offer['capture'];must(h(b)==x['sha256']and struct.unpack('>II',b[16:24])==(x['width'],x['height'])and x['physicalOwnedForeground']is True and offer['actualOffer']['pid']==offer['oldPid']and offer['exactPrimary']in ('Download and install','下载并安装'),'actual same owned primary modal PNG')
 frame_proof(j(iroot,'actual-window-fit.json'),j(iroot,'actual-capture-frame.json'),{'before':offer['actualOffer']},x)
 ac=it['actualOwnerActions'];must(type(ac)is list and 2<=len(ac)<=6 and sum(r['name']=='Install'for r in ac)==sum(r['name']=='Finish'for r in ac)==1 and sum(r['name']in ('Next','Next >')for r in ac)<=3 and all(r['name']in ('Next','Next >','Install','Finish','OK')and integer(r['pid'])and r['pid']>0 and integer(r['hwnd'])and r['hwnd']>0 and type(r['birthUTC'])is str and r['ownerClass']in ('TWizardForm','#32770')for r in ac),'actual exact owned wizard actions')
 alias=j(iroot,'setup-native-alias-preflight.json');must(alias['verifiedCanonicalIdentity'] is True and 1<=len(alias['actualResolvedAliases'])<=4 and len({q.lower() for q in alias['actualResolvedAliases']})==len(alias['actualResolvedAliases']) and all(type(q)is str and re.match(r'(?i)^[a-z]:\\',q)for q in alias['actualResolvedAliases']),'actual exact native TEMP alias admission')
 owners_receipt=j(iroot,'setup-native-owner-terminal.json');known={};must(owners_receipt['primaryPID']==ip['pid'] and owners_receipt['ownedRetired'] is True and owners_receipt['noForce'] is True and 1<=len(owners_receipt['actualOwners'])<=16,'actual retained setup handles')
 for row in owners_receipt['actualOwners']:
  must(integer(row['pid']) and row['pid']>0 and row['pid'] not in known and type(row['birthUTC'])is str and type(row['nativeImage'])is str and type(row['image'])is str and row['retired']is True and integer(row['nativeExitCode'])and 0<=row['nativeExitCode']<=4294967295,'actual unique retired native owner')
  if row['pid']==ip['pid']:must(not known and row['birthUTC']==ip['birthUTC']and row['image'].lower()==ip['actualStagePath'].lower()and row['nativeExitCode']==0 and row['parent']==ip['observedParentPid'],'actual exact staged installer retained handle exit0')
  else:must(row['parent']in known and any(n.lower().startswith(a.lower()+'\\') for n in (row['image'],row['nativeImage'])for a in alias['actualResolvedAliases']) and re.search(r'(?i)\\(?:weave-setup|weave-windows-0\.5\.11-x64-setup|setup|_setup)\.tmp$',row['image'])is not None,'actual retained exact setup descendant and owned TEMP')
  known[row['pid']]=row
 must(all(r['pid']in known and r['birthUTC']==known[r['pid']]['birthUTC'] and r['kind']in ('UIA.Invoke','exact-owned physical click','exact-owned native button physical click')for r in ac),'all real wizard actions joined to actual native retained process identity')
 titleControls=j(iroot,'setup-title-match-controls.json');expected=[('Setup - Weave Windows 0.5.11',True,True),('Setup',True,True),('Setup - Weave',True,True),('Weave Setup',True,False),('Information',False,True),('Weave Windows 0.5.11',False,True),('Setup - Weave Windows 0.5.10',False,False),('Setup - Weave Windows 0.5.110',False,False),('Setup - Weave Windows 0.5.11 (Other)',False,False),('Other Setup - Weave Windows 0.5.11',False,False),('Setup - Weave Windows 0x5y11',False,False),('',False,False)];must(titleControls['controls']==[dict(title=t,wizard=w,info=i)for t,w,i in expected],'actual exact version-bound observed title controls')
 census=j(iroot,'setup-window-owner-census.json');must(census['actualPrimaryPID']==ip['pid'] and census['noForce']is True and census['endOwners']==owners_receipt['actualOwners']and 1<=len(census['windowChanges'])<=120 and len(census['children'])<=120 and len(census['focusAttempts'])<=32,'actual bounded exact owned window and native child census')
 for row in census['children']:
  if row['admitted']:must(row['pid']in known and row['parent']==known[row['pid']]['parent']and row['birthUTC']==known[row['pid']]['birthUTC']and row['nativeImage']==known[row['pid']]['nativeImage']and row['reason']=='retained-native-child','actual native child observation bound')
 observed={(q['pid'],q['hwnd']) for row in census['windowChanges']for q in row['ownedWindows']};must(all((r['pid'],r['hwnd'])in observed for r in ac),'all actual wizard actions joined to observed owned native window')
 native=j(iroot,'setup-native-button-census.json');must(type(native['rows'])is list and len(native['rows'])<=120,'bounded actual native child fallback')
 for action in ac:
  if action['kind']!='exact-owned native button physical click':continue
  n=action['nativeButton'];must(integer(n['hwnd'])and n['hwnd']>0 and n['pid']==action['pid']and n['caption']==action['name']and n['class']in('TNewButton','TButton','Button')and n['enabled']is True and len(n['bounds'])==4 and all(integer(v)for v in n['bounds'])and n['bounds'][2]-n['bounds'][0]>=4 and n['bounds'][3]-n['bounds'][1]>=4,'actual exact native button identity/readability')
  must(any(q['topHwnd']==action['hwnd']and q['pid']==action['pid']and q['birthUTC']==action['birthUTC']and q['foreground']is True and n in q['rows'] and action['name']in q['allowed'] for q in native['rows']),'actual matched native descendant observed before one physical click')
 ok=[r for r in ac if r['name']=='OK'];modal=j(iroot,'setup-native-completion-modal-census.json');must(type(modal['rows'])is list and len(modal['rows'])<=40 and len(ok)<=1,'bounded actual owned completion receipt')
 if ok:
  matched=[q for q in modal['rows'] if q['pid']==ok[0]['pid']and q['birthUTC']==ok[0]['birthUTC']and q['topHwnd']==ok[0]['hwnd']and q['class']=='#32770'and q['title']in ('Setup','Setup - Weave Windows 0.5.11','Information','Weave','Weave Windows 0.5.11','Setup - Weave')and q['foreground']is True and q['messageMatched']is True and q['canonicalMessage']=='Weave was updated. Open it again from the Start menu.']
  must(len(matched)>=1,'actual matching same-owner completion message prior to one OK')
  for q in matched:
   if q['source']=='actual native Static text':
    k=[r for r in q['nativeRows'] if r['pid']==q['pid']and r['class']=='Static'and r['text']==q['canonicalMessage']]
    must(q['uiaExactCount']==0 and q['nativeExactCount']==len(k)==1 and integer(k[0]['hwnd'])and k[0]['hwnd']>0 and len(k[0]['bounds'])==4 and all(integer(v)for v in k[0]['bounds']),'actual bounded native exact message, no guessed approval')
   else:must(q['source']=='actual UIA Text'and q['uiaExactCount']==1,'actual known exact UIA completion message')
 shots=[(ac[0],'actual-first-wizard.png'),(next(r for r in ac if r['name']=='Finish'),'actual-finish-wizard.png')]+([(ok[0],'actual-update-complete-message.png')]if ok else [])
 for action,shot in shots:
  cap=action['capture'];bshot=raw(iroot,shot,16*1024*1024);must(cap['name']==shot and h(bshot)==cap['sha256']and struct.unpack('>II',bshot[16:24])==(cap['width'],cap['height']),'actual exact wizard action optical evidence')
 c=it['actualCommit'];must(c['version']=='0.5.11'and c['serviceRunning']is True and c['oldPayloadPresent']is True and c['newGuiSHA256']=='2ef113a66cc2e1575cf618edfc0f1834341d94251bf65679b4c1ba84fae80c4f'and (PARENT+'-')in c['servicePath']and c['newGui'].endswith('Weave.Windows.exe'),'actual committed installed exact ordinary app with old rollback present')
 t=j(root,'terminal.json');keys(t,'scope head run manifestSHA256 stage allPassed ownedOrdinaryAccountRetired ownedOrdinaryProfileRetired oldInstallRetired interactiveUpgradeInvoked errorHResult steps','actual terminal exact');must(t['head']==head and t['run']==run and t['manifestSHA256']==manifest_sha and t['stage']=='complete' and t['errorHResult']==0 and integer(t['errorHResult']) and type(t['steps'])is list and len(t['steps'])==2,'actual complete same-run old install/uninstall');yes(t,'allPassed','ownedOrdinaryAccountRetired','ownedOrdinaryProfileRetired','oldInstallRetired');yes(t,'interactiveUpgradeInvoked')
 for step,name,digest in zip(t['steps'],('signed-old-install','uninstall'),(OLD,None)):
  keys(step,'name exitCode expectedSuccess updateMode installerSHA256 postInstallerFile elapsedMs logSHA256','actual exact individual setup')
  must(step['name']==name and integer(step['exitCode']) and step['exitCode']==0 and step['expectedSuccess']is True and step['updateMode']is False and hexn(step['installerSHA256'],64) and (digest is None or step['installerSHA256']==digest) and step['postInstallerFile']in(('same','retired') if digest is None else ('same',)) and integer(step['elapsedMs']) and 0<=step['elapsedMs']<=250000 and h(raw(root,name+'.log',16*1024*1024))==step['logSHA256'],'actual same exact old install or uninstall')
 uninstall_drain(root,t['steps'][-1])
 return dict(scope='Actual public release, signed bytes through deployed 0.5.10 source parser, actual installed 0.5.10 GUI offer & Later and real hosted primary download/install, no ordinary UAC consent claim; account/install retired',head=head,run=run,manifestSHA256=manifest_sha,publicReleaseId=505816233,exactInstallerSHA256=NEW,exactFeedSHA256=FEED,actualPublicReadback=True,actualOldGuiOffered=True,actualNormalClose=True,oldInstallRetired=True,actualUninstallSecondPhaseRetired=True,interactiveUpgradeInvoked=True,actualPublicInteractiveInstall=True,opticalIndependentReviewRequired=True)
if __name__=='__main__':
 p=argparse.ArgumentParser();p.add_argument('--raw',type=Path,required=True);p.add_argument('--head',required=True);p.add_argument('--run',required=True);p.add_argument('--manifest-sha',required=True);a=p.parse_args();print(json.dumps(verify(a.raw,a.head,a.run,a.manifest_sha),indent=2))
