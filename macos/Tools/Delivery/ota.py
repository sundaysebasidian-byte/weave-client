"""Read-only public release checks plus an actual update in a disposable, empty test home."""
import hashlib,json,os,pathlib,subprocess,sys,time,plistlib
from time import monotonic as now
assert os.environ['RUNNER_ENVIRONMENT']=='github-hosted' and os.environ['GITHUB_REPOSITORY_ID']=='1335945585'
out,w,old,new=map(pathlib.Path,sys.argv[1:])
bid='io.weave.client.macos'
base=pathlib.Path.home()/'Library'
root=base/'Caches'/bid/'update'
vault=base/'Application Support'/'Weave'/'subscriptions.enc'
staged=root/'unpacked'/'Weave.app'
expected='0.4.2'
previous='0.4.1'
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
    return cmd("pgrep","-x","WeaveMac",check=False)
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
        receipt('native-ax-unavailable',operation=operation,exit=proc.returncode,reason=raw[:100])
        if required: raise RuntimeError('Owned native accessibility unavailable')
        return False
    receipt('native-ax',operation=operation,exit=proc.returncode,**{k:result[k] for k in ('status','pid','matches','visited','owned','trusted')})
    passed=proc.returncode==0 and result['status']=='pressed' and result['pid']==int(current) and result['matches']==1
    if required and not passed: raise RuntimeError('Exact unique owned update button was not pressed')
    return passed

def press():
    return 'pressed' if native_action('install',required=True) else 'missing'

def feed():
    import urllib.request,urllib.error
    req=urllib.request.Request("https://api.github.com/repos/sundaysebasidian-byte/weave-client/releases?per_page=50",
         headers={'User-Agent':'Weave-Update','Accept':'application/vnd.github+json'})
    try:
        with urllib.request.urlopen(req,timeout=30) as reply:
            data=reply.read()
            latest=next((r for r in json.loads(data) if r.get('tag_name')=='macos-v'+expected),{})
            eligible=any(a.get('name')=='Weave-macOS-'+expected+'-arm64.zip' and a.get('digest')=='sha256:'+os.environ['RELEASE_SHA']
                        for a in latest.get('assets',[]))
            receipt('anonymous-feed',code=reply.status,size=len(data),expected=eligible,remaining=reply.headers.get('x-ratelimit-remaining'))
    except urllib.error.HTTPError as e:
        receipt('anonymous-feed',code=e.code,remaining=e.headers.get('x-ratelimit-remaining'))
    except Exception as e:receipt('anonymous-feed',error=type(e).__name__)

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
    action=controls('settings')
    time.sleep(1.5)
    receipt('auto-check',selectedSettings=action=='settings',visibleStatus=controls('read'))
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
    cmd('open','-n',old)
    before=condition(pid,15)
    receipt('launch',version=previous,oldBinary=old_hash,leaf=leaf)
    wait_stage()
    time.sleep(5)
    observation()
    ready=validate(staged,expected)
    assert ready==new_hash
    assert digest(root/'update.zip')==os.environ['RELEASE_SHA']
    assert pref('update-checked')
    assert window('ready')
    preserved()
    receipt('client-download',sha=digest(root/'update.zip'),version=expected,verified=True)
    allowed=cmd(w/'window','trusted')
    receipt('automation',helper=allowed, method='typed owned native AX')
    if allowed!='true':
        raise RuntimeError('Existing accessibility permission unavailable. Do not approve or request it.')
    result=press()
    receipt('installation-button',pressed=result=='pressed')
    assert result=='pressed'
    after=condition(lambda: pid() if pid() and pid()!=before else '',45)
    time.sleep(4)
    assert pid()==after
    assert validate(old,expected)==new_hash
    assert window('restarted')
    preserved()
    receipt('client-restarted',version=expected,leaf=leaf,samePath=True,newProcess=True,binary=new_hash,
            encryptedLibraryIdentical=True,settingsPreserved=True)
    cmd(w/'window','quit')
    condition(lambda:not pid(),20)
    # Independent offline restore from the SHA-pinned previous archive, without touching the vault.
    old.rename(w/'updated.app')
    cmd("ditto","-x","-k",pathlib.Path(os.environ["RUNNER_TEMP"])/'old.zip',old.parent)
    assert validate(old,previous)==old_hash
    cmd('defaults','write',bid,'weave.macos.auto-update-app','-bool','false')
    cmd('open','-n',old)
    condition(pid,15)
    time.sleep(4)
    assert window('restored')
    preserved()
    receipt('manual-recovery',version=previous,samePath=True,encryptedLibraryIdentical=True,settingsPreserved=True)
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
