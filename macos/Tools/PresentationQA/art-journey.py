"""Actual disconnected ordinary UI A/B. No TUN/OS-proxy manipulation or Internet."""
from pathlib import Path
import hashlib,json,os,statistics,subprocess,sys,time
from time import monotonic as now
assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
assert os.environ.get("GITHUB_REPOSITORY_ID")=="1335945585" and os.environ.get("GITHUB_REF")=="refs/heads/qa/macos-044-incremental-native-0101"
assert os.getuid()!=0 and subprocess.check_output(["uname","-m"],text=True).strip()=="arm64"
out,w,old,new=map(Path,sys.argv[1:])
bundle="io.weave.client.macos";runner=Path(os.environ["RUNNER_TEMP"]).resolve()
assert old.resolve()==runner/"old/Weave.app" and new.resolve()==runner/"new/Weave.app"
vault=Path.home()/"Library/Application Support/Weave/subscriptions.enc"
vault_pin=hashlib.sha256(vault.read_bytes()).hexdigest()
baseline=json.loads((w/"baseline-network.json").read_text())
def cmd(*args,timeout=20):
    r=subprocess.run(list(map(str,args)),capture_output=True,text=True,timeout=timeout)
    if r.returncode:raise RuntimeError((Path(str(args[0])).name,r.returncode,r.stdout[-1200:] if Path(str(args[0])).name=="owned-ui" else "",r.stderr[-500:]))
    return r.stdout.strip()
def log(name,data):
    with (out/name).open("a") as f:f.write(json.dumps(data,sort_keys=True)+"\n")
    print(name,json.dumps(data,sort_keys=True))
def pids():
    result={}
    for name in ["WeaveMac","mihomo","WeaveCoreServiceHost"]:
        r=subprocess.run(["pgrep","-x",name],text=True,capture_output=True)
        if r.returncode==1:continue
        assert r.returncode==0,(name,r.returncode)
        v=r.stdout.split();assert len(v)==1,(name,v)
        result[name]=int(v[0])
    return result
def exact_network(label):
    raw=cmd("scutil","--proxy")
    typed=json.loads(cmd(w/"network-state"))
    a={"typed":typed,"scutilSHA256":hashlib.sha256(raw.encode()).hexdigest()}
    assert a==baseline,(label,"network changed")
    assert hashlib.sha256(vault.read_bytes()).hexdigest()==vault_pin
    log("network-readback.jsonl",{"label":label,"typedAndRawExact":True,"vaultExact":True})
def pref(key,value,kind="-bool"):cmd("defaults","write",bundle,"weave.macos."+key,kind,str(value))
def read(key):return cmd("defaults","read",bundle,"weave.macos."+key)
def ui(app,pid,action,*args):
    assert pids()=={"WeaveMac":pid},("unexpected owner roster",pids())
    return json.loads(cmd(w/"owned-ui",pid,app,action,*args,timeout=25))
def visible(app,pid,full,deadline=10):
    end=now()+deadline
    while now()<end:
        a=ui(app,pid,"state")
        if full and a["axWindowCount"]>=1 and a["onscreenMainCount"]==1:return a
        if not full and a["mainWindowCount"]==a["miniWindowCount"]==a["cgMainMiniCount"]==a["axWindowCount"]==0:return a
        time.sleep(.2)
    raise RuntimeError(("owned visible state",full,a))
def start(app,label):
    assert not pids();exact_network(label+"-before")
    pref("connect-at-launch","false");pref("start-in-menu","false");pref("tun-enabled","false")
    pref("palette","system","-string")
    launched=now();cmd("open","-n",app);end=now()+30
    while now()<end:
        ids=pids()
        if "WeaveMac" in ids:break
        time.sleep(.2)
    assert set(ids)=={"WeaveMac"}
    pid=ids["WeaveMac"]
    state=visible(app,pid,True,12)
    log("lifecycle.jsonl",{"label":label+"-start","pid":pid,"window":state,"launchToWindowStateMs":(now()-launched)*1000})
    time.sleep(2)
    return pid
def retire(app,pid,label):
    if not pid:return
    assert pids()=={"WeaveMac":pid}
    requested=ui(app,pid,"quit")
    end=now()+30
    while now()<end and pids():time.sleep(.25)
    done=not pids()
    log("lifecycle.jsonl",{"label":label+"-retire","normalQuit":requested,"retired":done})
    assert done
    exact_network(label+"-after")
def capture(app,pid,label):
    a=visible(app,pid,True)
    visible_windows=[x for x in a["main"] if x["onscreen"]]
    assert len(visible_windows)==1
    path=out/(label+".png")
    cmd("screencapture","-x","-l",visible_windows[0]["id"],path)
    b=path.read_bytes();assert len(b)>2000 and b[:8]==b"\x89PNG\r\n\x1a\n"
    return {"image":path.name,"sha256":hashlib.sha256(b).hexdigest(),"bytes":len(b)}
def dispatch_valid(row):return row.get("singleDispatch") is True and row.get("axResult") in (0,-25204)
def nav(app,pid,label,page):
    started=now();row=ui(app,pid,"rail",page)
    assert dispatch_valid(row) and row["semanticObserved"] is True and row["beforeTargetVisible"] is False
    picture=capture(app,pid,label+"-"+page)
    log("interactions.jsonl",{"label":label,"action":"rail",**row,**picture,"captureUpperBoundMs":(now()-started)*1000})
def palette(app,pid,label,name):
    assert read("palette")!=name
    before=now();row=ui(app,pid,"palette",name)
    assert dispatch_valid(row) and row["targetWasVisible"] is True
    deadline=now()+8
    while now()<deadline and read("palette")!=name:time.sleep(.05)
    assert read("palette")==name
    semantic_ms=(now()-before)*1000
    receipt={"label":label,"action":"palette",**row,"persistedTargetObserved":True,"persistedUpperBoundMs":semantic_ms,
             "boundary":"AX dispatch excludes scroll, wall-time semantic/capture includes native observer and scroll; not first display frame"}
    first=capture(app,pid,label+"-"+name+"-first")
    receipt.update(firstCaptureUpperBoundMs=(now()-before)*1000,firstCapture=first)
    time.sleep(.7)
    receipt.update(settledCapture=capture(app,pid,label+"-"+name+"-settled"),settledDelayMs=700)
    log("interactions.jsonl",receipt)
def sample(app,pid,label,seconds=15):
    a=visible(app,pid,True)
    rows=[];began=now()
    for i in range(seconds+1):
        tick=now()
        assert pids()=={"WeaveMac":pid}
        raw=list(map(int,cmd(w/"usage",pid).split()));assert len(raw)==7 and raw[0]==pid and min(raw[1:3])>0
        rows.append({"t":tick,"usage":raw[1:]})
        if i<seconds:time.sleep(max(0,1-(now()-tick)))
    b=visible(app,pid,True)
    r={"label":label,"seconds":now()-began,"nativeBefore":a,"nativeAfter":b,"samples":rows,
       "rssMedianMB":statistics.median(x["usage"][1] for x in rows)/1e6,
       "footprintMedianMB":statistics.median(x["usage"][0] for x in rows)/1e6}
    log("resource.jsonl",r)
def run_leg(app,label):
    pid=None
    try:
        pid=start(app,label)
        sample(app,pid,label+"-home")
        nav(app,pid,label,"settings")
        for theme in ["sunrise","twilight","system"]:
            palette(app,pid,label,theme)
        sample(app,pid,label+"-settings-after-themed")
        for page in ["routes","subscriptions","connection"]:
            nav(app,pid,label,page)
        nav(app,pid,label+"-again","settings")
    finally:
        if pid:retire(app,pid,label)
failures=[]
for app,label in [(old,"old"),(new,"candidate")]:
    try:run_leg(app,label)
    except Exception as e:
        log("failed.jsonl",{"label":label,"error":type(e).__name__,"detail":str(e)[:1500]})
        failures.append(label)
        assert not pids();exact_network(label+"-failed-safe")
log("terminal.jsonl",{"failures":failures,"scope":"native disconnected presentation only; no TUN, core, public-network or signed release claim"})
assert not failures
