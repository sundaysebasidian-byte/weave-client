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
expected='0.4.0'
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
        cmd('screencapture','-x','-l',ident,out/(title+'.png'),check=False)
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
def press():
    # Only the app's own restart button. Never click an OS consent dialog.
    return cmd('osascript','-e','''tell application "System Events"
        tell first application process whose bundle identifier is "io.weave.client.macos"
            set frontmost to true
            repeat with el in entire contents of window 1
                try
                    if role of el is "AXButton" and ((name of el as text) is "重启并安装" or (name of el as text) is "Restart and install") then
                        click el
                        return "pressed"
                    end if
                end try
            end repeat
        end tell
        return "missing"
    end tell''',timeout=8)
def install():
    assert not pid() and not (root/'update.zip').exists()
    old_hash=validate(old,'0.3.0')
    new_hash=validate(new,expected)
    assert old_hash!=new_hash
    cmd('open','-n',old)
    before=condition(pid,15)
    receipt('launch',version='0.3.0',oldBinary=old_hash,leaf=leaf)
    condition(lambda: (staged/'Contents/Info.plist').is_file(),130)
    time.sleep(5)
    ready=validate(staged,expected)
    assert ready==new_hash
    assert digest(root/'update.zip')==os.environ['RELEASE_SHA']
    assert pref('update-checked')
    assert window('ready')
    preserved()
    receipt('client-download',sha=digest(root/'update.zip'),version=expected,verified=True)
    allowed=cmd(w/'window','trusted')
    ui_enabled=cmd("osascript","-e",'tell application "System Events" to return UI elements enabled',check=False,timeout=8)
    receipt('automation',helper=allowed,systemEvents=ui_enabled)
    if ui_enabled!='true':
        raise RuntimeError('System accessibility permission unavailable. Do not approve on behalf of the user.')
    assert press()=='pressed'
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
    assert validate(old,'0.3.0')==old_hash
    cmd('defaults','write',bid,'weave.macos.auto-update-app','-bool','false')
    cmd('open','-n',old)
    condition(pid,15)
    time.sleep(4)
    assert window('restored')
    preserved()
    receipt('manual-recovery',version='0.3.0',samePath=True,encryptedLibraryIdentical=True,settingsPreserved=True)
    cmd(w/'window','quit')
    condition(lambda:not pid(),20)
for k,v in [('auto-update-app','true'),('connect-at-launch','false'),('tun-enabled','false')]:
    cmd('defaults','write',bid,'weave.macos.'+k,'-bool',v)
beforeVault=digest(vault)
beforePrefs=selection()
try:install()
except Exception:
    window('failure')
    raise
