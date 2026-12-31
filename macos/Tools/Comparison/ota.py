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
        file=out/(title+'.png')
        cmd('screencapture','-x','-l',ident,file,check=False)
        if title in ('ready','restarted','restored','failure','home','checked') and file.is_file():
            import base64
            jpeg=w/'demo.jpg'
            cmd('sips','-s','format','jpeg','-s','formatOptions','70','-Z','750',file,'--out',jpeg)
            print('FIXTURE-ota-'+title,base64.b64encode(jpeg.read_bytes()).decode())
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
            set permitted to {"重启并安装", "Restart and install"}
            repeat 3 times
                repeat with el in entire contents of window 1
                    if role of el is "AXButton" then
                        set matchFound to false
                        try
                            if (name of el as text) is in permitted then set matchFound to true
                        end try
                        try
                            if (description of el as text) is in permitted then set matchFound to true
                        end try
                        if matchFound then
                            click el
                            return "pressed"
                        end if
                    end if
                end repeat
                delay 0.5
            end repeat
        end tell
        return "missing"
    end tell''',timeout=8)

def feed():
    import urllib.request,urllib.error
    req=urllib.request.Request("https://api.github.com/repos/sundaysebasidian-byte/weave-client/releases?per_page=50",
         headers={'User-Agent':'Weave-Update','Accept':'application/vnd.github+json'})
    try:
        with urllib.request.urlopen(req,timeout=30) as reply:
            data=reply.read()
            latest=next((r for r in json.loads(data) if r.get('tag_name')=='macos-v0.4.0'),{})
            eligible=any(a.get('name')=='Weave-macOS-0.4.0-arm64.zip' and a.get('digest')=='sha256:'+os.environ['RELEASE_SHA']
                        for a in latest.get('assets',[]))
            receipt('anonymous-feed',code=reply.status,size=len(data),expected=eligible,remaining=reply.headers.get('x-ratelimit-remaining'))
    except urllib.error.HTTPError as e:
        receipt('anonymous-feed',code=e.code,remaining=e.headers.get('x-ratelimit-remaining'))
    except Exception as e:receipt('anonymous-feed',error=type(e).__name__)

def controls(action):
    script='''on run argv
        set operation to item 1 of argv
        tell application "System Events"
            tell first application process whose bundle identifier is "io.weave.client.macos"
                set frontmost to true
                set allLabels to ""
                repeat with el in entire contents of window 1
                    try
                        set kind to role of el
                        if kind is "AXButton" or kind is "AXStaticText" then
                            set choices to {}
                            try
                                set end of choices to name of el as text
                            end try
                            try
                                set end of choices to description of el as text
                            end try
                            try
                                set end of choices to value of el as text
                            end try
                            repeat with tagName in choices
                                set v to tagName as text
                                if kind is "AXButton" then
                                    if operation is "settings" and (v is "设置" or v is "Settings") then
                                        click el
                                        return "settings"
                                    end if
                                    if operation is "check" and (v is "检查更新" or v is "Check for updates") then
                                        click el
                                        return "check"
                                    end if
                                end if
                                if v contains "更新" or v contains "下载" or v contains "版本" or v contains "签名" or v contains "update" or v contains "download" or v contains "签" or v contains "安装" or v contains "失败" then
                                    set allLabels to allLabels & " / " & v
                                end if
                            end repeat
                        end if
                    end try
                end repeat
                return allLabels
            end tell
        end tell
    end run'''
    return cmd('osascript','-e',script,action,check=False,timeout=18)[:600]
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
    old_hash=validate(old,'0.3.0')
    new_hash=validate(new,expected)
    assert old_hash!=new_hash
    cmd('open','-n',old)
    before=condition(pid,15)
    receipt('launch',version='0.3.0',oldBinary=old_hash,leaf=leaf)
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
    ui_enabled=cmd("osascript","-e",'tell application "System Events" to return UI elements enabled',check=False,timeout=8)
    receipt('automation',helper=allowed,systemEvents=ui_enabled)
    if ui_enabled!='true':
        raise RuntimeError('System accessibility permission unavailable. Do not approve on behalf of the user.')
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
