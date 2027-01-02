import hashlib,json,sys
from pathlib import Path
root=Path(sys.argv[1]);release_sha=sys.argv[2];rows=[json.loads(x) for x in (root/'receipt.jsonl').read_text().splitlines()]
def one(stage):
 a=[x for x in rows if x['stage']==stage];assert len(a)==1,(stage,len(a));return a[0]
launch=one('launch');assert launch['version']=='0.5.1' and launch['leaf']=='B084291FCB0CB32612587DAE7C7F4E21B7AEF099'
download=one('client-download');assert download['publicZipSHA256']==release_sha and download['version']=='0.5.2' and download['verified'] is True
assert download['archivePurged'] is True and download['stagedVersionPreference']=='0.5.2' and download['sameCompletePublicBundle'] is True
fresh=(root/'public-new-bundle.json').read_bytes();staged=(root/'staged-bundle.json').read_bytes()
installed=(root/'installed-bundle.json').read_bytes();old=(root/'public-old-bundle.json').read_bytes();restored=(root/'restored-bundle.json').read_bytes()
assert len(json.loads(fresh))==download['bundleMembers']>0
assert fresh==staged==installed and old==restored and old!=fresh
assert hashlib.sha256(fresh).hexdigest()==download['bundleManifestSHA']
automation=one('automation');assert automation['helper']=='true'
nav=[]
for op in ('settings','about'):
    selected=[x for x in rows if x['stage']=='native-ax' and x['operation']==op];assert len(selected)==1
    row=selected[0]
    assert row['matches']==1 and row['owned'] is True and row['trusted'] is True and row['dispatched'] is True
    assert (row['exit']==0 and row['status']=='pressed' and row['axResult']==0) or (row['exit']==69 and row['status']=='press-failed' and row['axResult']==-25204)
    nav.append(row)
press=[x for x in rows if x['stage']=='native-ax' and x['operation']=='install'];assert len(press)==1
action=press[0]
assert nav[0]['pid']==nav[1]['pid']==action['pid'] and rows.index(nav[0])<rows.index(nav[1])<rows.index(action)
assert action['matches']==1 and action['owned'] is True and action['trusted'] is True and action['dispatched'] is True
assert (action['exit']==0 and action['status']=='pressed' and action['axResult']==0) or (action['exit']==69 and action['status']=='press-failed' and action['axResult']!=0)
button=one('installation-button')
assert button['dispatchedOnce'] is True and button['axResult']==action['axResult'] and button['returnedSuccess']==(action['exit']==0)
new=one('client-restarted');assert new['automaticRestart'] is True and new['version']=='0.5.2' and new['leaf']==launch['leaf'] and new['binary']!=launch['oldBinary']
assert all(new[k] is True for k in ('samePath','newProcess','encryptedLibraryIdentical','settingsPreserved','sameCompletePublicBundle'))
assert new['bundleManifestSHA']==download['bundleManifestSHA']
restore=one('manual-recovery');assert restore['version']=='0.5.1' and all(restore[k] is True for k in ('samePath','encryptedLibraryIdentical','settingsPreserved','sameCompletePublicBundle'))
assert restore['bundleManifestSHA']==hashlib.sha256(old).hexdigest()
terminal=one('terminal');assert terminal['automaticRestart'] is True and terminal['passed'] is True and terminal['ownedAppRetired'] is True and terminal['ordinaryPermissionUnchanged'] is True
assert terminal['trustedBefore']==terminal['trustedAfter']=='true'
assert not [r for r in rows if r['stage'] in ('automatic-relaunch-timeout','manual-recovery-request','manual-new-launch')]
for name in ('ready.png','restarted.png','restored.png'):
 x=[r for r in rows if r['stage']=='capture' and r['name']==name];assert len(x)==1
 data=(root/name).read_bytes();assert data[:8]==b'\x89PNG\r\n\x1a\n' and len(data)==x[0]['bytes'] and hashlib.sha256(data).hexdigest()==x[0]['sha']
cleanup=json.loads((root/'cleanup.json').read_text())
assert cleanup=={'fixtureKeychainRestored':True,'ownedAppsRetired':True}
print(json.dumps({'actual':True,'oldVersion':launch['version'],'newVersion':new['version'],'oldBinary':launch['oldBinary'],'newBinary':new['binary'],'originalCertificate':launch['leaf'],'installerActualNewProcess':True,'nativeAXReturnedSuccess':button['returnedSuccess'],'nativeAXResult':button['axResult'],'dataPreserved':True,'actualRollback':True,'ownedRetired':True,'publicReleaseSHA256':release_sha,'purgedClientArchive':True,'stagedAndInstalledFullManifestSHA256':download['bundleManifestSHA'],'fullBundleMembers':download['bundleMembers'],'rollbackBundleManifestSHA256':restore['bundleManifestSHA']},indent=2))
