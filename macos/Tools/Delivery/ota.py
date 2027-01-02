"""Read-only public release checks plus an actual update in a disposable, empty test home."""
import hashlib,json,os,pathlib,subprocess,sys,time,plistlib,stat
from time import monotonic as now
assert os.environ['RUNNER_ENVIRONMENT']=='github-hosted' and os.environ['GITHUB_REPOSITORY_ID']=='1335945585'
out,w,old,new=map(pathlib.Path,sys.argv[1:])
bid='io.weave.client.macos'
base=pathlib.Path.home()/'Library'
root=base/'Caches'/bid/'update'
vault=base/'Application Support'/'Weave'/'subscriptions.enc'
staged=root/'unpacked'/'Weave.app'
expected='0.5.1'
previous='0.5.0'
leaf='B084291FCB0CB32612587DAE7C7F4E21B7AEF099'
pin=f'=identifier "{bid}" and certificate leaf = H"{leaf}"'
digest=lambda file:hashlib.sha256(file.read_bytes()).hexdigest()
def cmd(*args,check=True,timeout=30):
    return subprocess.run(list(map(str,args)),text=True,stdout=subprocess.PIPE,
                          timeout=timeout,check=check).stdout.strip()
def receipt(kind,**items):
    line=json.dumps(dict(stage=kind,**items),ensure_ascii=False)
    with (out/'receipt.jsonl').open('a') as file:print(line,file=file)
    print('RECEIPT',line)
def validate(app,expected):
    cmd("codesign","--verify","--deep","--strict","-R",pin,app)
    version=cmd("/usr/libexec/PlistBuddy","-c","Print :CFBundleShortVersionString",app/'Contents/Info.plist')
    assert version==expected
    return digest(app/'Contents/MacOS/WeaveMac')
def bundle_manifest(app):
    assert app.is_dir() and not app.is_symlink()
    items=[]
    for entry in sorted(app.rglob('*')):
        mode=entry.lstat().st_mode
        label=str(entry.relative_to(app))
        assert not label.startswith('/') and '..' not in pathlib.PurePosixPath(label).parts
        if stat.S_ISLNK(mode):
            item={'path':label,'kind':'link','target':os.readlink(entry)}
        elif stat.S_ISDIR(mode):
            item={'path':label,'kind':'directory','mode':stat.S_IMODE(mode)}
        elif stat.S_ISREG(mode):
            with entry.open('rb') as f:
                sha=hashlib.file_digest(f,'sha256').hexdigest()
            item={'path':label,'kind':'file','mode':stat.S_IMODE(mode),'bytes':entry.stat().st_size,'sha256':sha}
        else:
            raise RuntimeError('Unexpected bundle member kind')
        items.append(item)
    assert any(i['path']=='Contents/MacOS/WeaveMac' and i['kind']=='file' for i in items)
    return json.dumps(items,sort_keys=True,separators=(',',':')).encode()

def manifest_file(name,app):
    data=bundle_manifest(app)
    (out/name).write_bytes(data)
    return data

def window(title):
    info=cmd(w/'window','state',check=False)
    if info:
        ident=info.splitlines()[0].split()[-1]
        file=out/(title+'.png')
        cmd('screencapture','-x','-l',ident,file,check=False)
        if file.is_file():
            receipt('capture', name=file.name, sha=digest(file), bytes=file.stat().st_size)
    return info
def pref(k):
    return cmd('defaults','read',bid,"weave.macos."+k)
def condition(fn,seconds):
    limit=now()+seconds
    while now()<limit:
        time.sleep(.5)
        result=fn()
        if result:return result
    raise TimeoutError(fn.__name__)
def pid():
    observation=subprocess.run(["pgrep","-x","WeaveMac"],capture_output=True,text=True,timeout=10)
    assert observation.returncode in (0,1)
    value=observation.stdout.strip()
    assert (observation.returncode==0 and value.isdigit()) or (observation.returncode==1 and not value)
    return value
def selection():
    raw=subprocess.check_output(["defaults","export",bid,"-"],timeout=10)
    obj=plistlib.loads(raw)
    def value(key):
        item=obj["weave.macos."+key]
        return json.loads(item) if isinstance(item,bytes) else item
    return {k:value(k) for k in ["language","routing.v1","connection-selection.v1","menu-bar","tun-enabled"]}
def preserved():
    assert digest(vault)==beforeVault
    assert selection()==beforePrefs
def native_action(operation, required=False):
    current=pid()
    if not current or not current.isdigit(): raise RuntimeError('No single owned app process')
    proc=subprocess.run([str(w/'owned-ax'),current,str(old),operation],text=True,stdout=subprocess.PIPE,timeout=18)
    raw=proc.stdout.strip()
    try:
        result=json.loads(raw)
    except ValueError:
        receipt('native-ax-unavailable',operation=operation,exit=proc.returncode,reason='invalid native JSON')
        if required: raise RuntimeError('Owned native accessibility unavailable')
        return False
    receipt('native-ax',operation=operation,exit=proc.returncode,**{k:result[k] for k in ('status','pid','matches','visited','owned','trusted','dispatched','axResult')})
    owned=result['pid']==int(current) and result['matches']==1 and result['owned'] is True and result['trusted'] is True
    passed=proc.returncode==0 and result['status']=='pressed' and owned and result['dispatched'] is True
    if operation in ('settings','about') and required:
        coherent=(proc.returncode==0 and result['status']=='pressed' and result['axResult']==0) or (
            proc.returncode==69 and result['status']=='press-failed' and result['axResult']==-25204)
        if not (owned and result['dispatched'] is True and coherent):
            raise RuntimeError('No verified owned navigation action dispatched')
        return True
    if operation=='install' and required:
        # The old UI may terminate its process while returning the AX action reply.
        # An error after one verified dispatch is ambiguous, not a reason to press
        # again. Only observing the new same-path original-signed app can pass.
        coherent=(proc.returncode==0 and result['status']=='pressed' and result['axResult']==0) or (
            proc.returncode==69 and result['status']=='press-failed' and result['axResult']!=0)
        if not (owned and result['dispatched'] is True and coherent):
            raise RuntimeError('No verified single owned installation action dispatched')
        return {'returnedSuccess':passed,'axResult':result['axResult'],'once':True}
    return passed

navigation_complete=False
def navigate_about():
    global navigation_complete
    if navigation_complete:
        return
    # The existing 0.5.0 app redesigned Settings into four tabs. Its
    # real UpdateSettings button is only mounted in About, unlike 0.4.4.
    # One actual owned activation of each; a following visible control
    # is the independent witness of the previous action.
    native_action('settings',required=True)
    time.sleep(.4)
    native_action('about',required=True)
    time.sleep(.5)
    navigation_complete=True

def press():
    navigate_about()
    return native_action('install',required=True)

def feed():
    import urllib.request,urllib.error
    req=urllib.request.Request("https://sundaysebasidian-byte.github.io/weave-client/macos-stable.json",
        headers={'User-Agent':'Weave-Update','Accept':'application/json'})
    try:
        with urllib.request.urlopen(req,timeout=20) as reply:
            data=reply.read(4097)
            value=json.loads(data)
            eligible=(len(data)<=4096 and value.get('schema')==1 and value.get('version')==expected
                      and value.get('sha256')==os.environ['RELEASE_SHA'])
            receipt('static-feed',code=reply.status,size=len(data),expected=eligible)
    except urllib.error.HTTPError as e:
        receipt('static-feed',code=e.code)
    except Exception as e:receipt('static-feed',error=type(e).__name__)

def controls(action):
    if action=='read':
        native_action('observe')
        return 'owned accessibility census recorded'
    return action if native_action(action) else 'not-pressed'

def observation():
    checked=bool(cmd("defaults","read",bid,'weave.macos.update-checked',check=False))
    receipt('observation',checked=checked,automatic=pref("auto-update-app"),cache=root.is_dir(),
            zip=(root/'update.zip').is_file(),stagePresent=(staged/'Contents/Info.plist').is_file())
def wait_stage():
    ready=lambda:(staged/'Contents/Info.plist').is_file()
    for _ in range(90):
        if ready():return
        time.sleep(.5)
    observation()
    feed()
    window('home')
    navigate_about()
    time.sleep(1.0)
    receipt('auto-check',selectedSettingsAbout=True,visibleStatus=controls('read'))
    if ready():return
    result=controls('check')
    receipt('manual-check',pressed=result=='check')
    for _ in range(120):
        if ready():return
        time.sleep(.5)
    observation()
    receipt('no-stage',visibleStatus=controls('read'))
    window('checked')
    raise RuntimeError('The running client has not staged the new bundle')

def install():
    assert not pid() and not (root/'update.zip').exists()
    old_hash=validate(old,previous)
    new_hash=validate(new,expected)
    assert old_hash!=new_hash
    old_manifest=manifest_file('public-old-bundle.json',old)
    new_manifest=manifest_file('public-new-bundle.json',new)
    assert old_manifest!=new_manifest
    cmd('open','-n',old)
    before=condition(pid,15)
    receipt('launch',version=previous,oldBinary=old_hash,leaf=leaf)
    wait_stage()
    time.sleep(5)
    observation()
    ready=validate(staged,expected)
    assert ready==new_hash
    # The shipped 0.5.0 AppUpdater removes update.zip in a defer AFTER
    # independently validating exact size/SHA, original certificate and version.
    # Do not fabricate a raw archive readback that the product has purged.
    assert not (root/'update.zip').exists()
    assert pref('update-checked') and pref('update-staged')==expected
    staged_manifest=manifest_file('staged-bundle.json',staged)
    assert staged_manifest==new_manifest
    preserved()
    receipt('client-download',publicZipSHA256=os.environ['RELEASE_SHA'],version=expected,verified=True,
            archivePurged=True,stagedVersionPreference=pref('update-staged'),
            sameCompletePublicBundle=True,bundleManifestSHA=hashlib.sha256(staged_manifest).hexdigest(),
            bundleMembers=len(json.loads(staged_manifest)))
    allowed=cmd(w/'window','trusted')
    receipt('automation',helper=allowed, method='typed owned native AX')
    if allowed!='true':
        raise RuntimeError('Existing accessibility permission unavailable. Do not approve or request it.')
    navigate_about()
    assert window('ready')  # actual About update page before single install dispatch
    result=press()
    receipt('installation-button',dispatchedOnce=result['once'],returnedSuccess=result['returnedSuccess'],axResult=result['axResult'])
    def new_pid():
        current=pid()
        return current if current.isdigit() and current!=before else ''
    after=condition(new_pid,45)
    time.sleep(4)
    assert pid()==after and after.isdigit() and before!=after
    assert validate(old,expected)==new_hash
    installed_manifest=manifest_file('installed-bundle.json',old)
    assert installed_manifest==new_manifest
    assert window('restarted')
    preserved()
    receipt('client-restarted',version=expected,leaf=leaf,samePath=True,newProcess=True,binary=new_hash,
            encryptedLibraryIdentical=True,settingsPreserved=True,
            sameCompletePublicBundle=True,bundleManifestSHA=hashlib.sha256(installed_manifest).hexdigest())
    cmd(w/'window','quit')
    condition(lambda:not pid(),20)
    # Independent offline restore from the SHA-pinned previous archive, without touching the vault.
    old.rename(w/'updated.app')
    cmd("ditto","-x","-k",pathlib.Path(os.environ["RUNNER_TEMP"])/'old.zip',old.parent)
    assert validate(old,previous)==old_hash
    restored_manifest=manifest_file('restored-bundle.json',old)
    assert restored_manifest==old_manifest
    cmd('defaults','write',bid,'weave.macos.auto-update-app','-bool','false')
    cmd('open','-n',old)
    condition(pid,15)
    time.sleep(4)
    assert window('restored')
    preserved()
    receipt('manual-recovery',version=previous,samePath=True,encryptedLibraryIdentical=True,settingsPreserved=True,
            sameCompletePublicBundle=True,bundleManifestSHA=hashlib.sha256(restored_manifest).hexdigest())
    cmd(w/'window','quit')
    condition(lambda:not pid(),20)
    trustedAfter=cmd(w/'window','trusted')
    assert trustedAfter==allowed=='true'
    receipt('terminal', passed=True, ownedAppRetired=True, ordinaryPermissionUnchanged=True,
            trustedBefore=allowed, trustedAfter=trustedAfter)
for k,v in [('auto-update-app','true'),('connect-at-launch','false'),('tun-enabled','false')]:
    cmd('defaults','write',bid,'weave.macos.'+k,'-bool',v)
beforeVault=digest(vault)
beforePrefs=selection()
try:install()
except Exception:
    window('failure')
    raise
