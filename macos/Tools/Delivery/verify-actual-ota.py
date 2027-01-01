import hashlib,json,sys
from pathlib import Path
root=Path(sys.argv[1]);release_sha=sys.argv[2];rows=[json.loads(x) for x in (root/'receipt.jsonl').read_text().splitlines()]
def one(stage):
 a=[x for x in rows if x['stage']==stage];assert len(a)==1,(stage,len(a));return a[0]
launch=one('launch');assert launch['version']=='0.4.1' and launch['leaf']=='B084291FCB0CB32612587DAE7C7F4E21B7AEF099'
download=one('client-download');assert download['sha']==release_sha and download['version']=='0.4.2' and download['verified'] is True
automation=one('automation');assert automation['helper']=='true'
press=[x for x in rows if x['stage']=='native-ax' and x['operation']=='install'];assert len(press)==1
assert press[0]['exit']==0 and press[0]['status']=='pressed' and press[0]['matches']==1 and press[0]['owned'] is True and press[0]['trusted'] is True
assert one('installation-button')['pressed'] is True
new=one('client-restarted');assert new['version']=='0.4.2' and new['leaf']==launch['leaf'] and new['binary']!=launch['oldBinary']
assert all(new[k] is True for k in ('samePath','newProcess','encryptedLibraryIdentical','settingsPreserved'))
restore=one('manual-recovery');assert restore['version']=='0.4.1' and all(restore[k] is True for k in ('samePath','encryptedLibraryIdentical','settingsPreserved'))
terminal=one('terminal');assert terminal['passed'] is True and terminal['ownedAppRetired'] is True and terminal['ordinaryPermissionUnchanged'] is True
assert terminal['trustedBefore']==terminal['trustedAfter']=='true'
for name in ('ready.png','restarted.png','restored.png'):
 x=[r for r in rows if r['stage']=='capture' and r['name']==name];assert len(x)==1
 data=(root/name).read_bytes();assert data[:8]==b'\x89PNG\r\n\x1a\n' and len(data)==x[0]['bytes'] and hashlib.sha256(data).hexdigest()==x[0]['sha']
cleanup=json.loads((root/'cleanup.json').read_text())
assert cleanup=={'fixtureKeychainRestored':True,'ownedAppsRetired':True}
print(json.dumps({'actual':True,'oldVersion':launch['version'],'newVersion':new['version'],'oldBinary':launch['oldBinary'],'newBinary':new['binary'],'originalCertificate':launch['leaf'],'installerActualNewProcess':True,'dataPreserved':True,'actualRollback':True,'ownedRetired':True,'releaseSHA256':release_sha},indent=2))
