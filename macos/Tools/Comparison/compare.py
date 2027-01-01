"""Paired, runner-only test: production GUI, disposable local CONNECT endpoint, no user profiles."""
import contextlib, hashlib, json, math, os, pathlib, re, select, shutil, socket, socketserver
import statistics, subprocess, sys, threading, time
from time import monotonic as now

assert os.environ.get("RUNNER_ENVIRONMENT") == "github-hosted" and os.getuid() != 0
out, w, probe, old, new = map(pathlib.Path, sys.argv[1:])
host = "203.0.113.77"
port = 18531
body = bytes(range(256)) * 2048
target = f"{host}:{port}"
bundle = "io.weave.client.macos"
public_hit_lock = threading.Lock()
public_hits = 0

def cmd(*args, check=True, data=None):
    return subprocess.run(list(map(str,args)),check=check,timeout=45,input=data,
                          text=True,stdout=subprocess.PIPE).stdout.strip()

def headers(file):
    top = file.readline(8192)
    for _ in range(64):
        if not file.readline(8192).strip():
            break
    return top

class Origin(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(6)
        line = headers(self.rfile).split()
        if len(line)<2 or line[0]!=b"CONNECT": return
        address = line[1].decode("ascii")
        if address in ("www.gstatic.com:443","example.com:443"):
            # Existing built-in probe plus a single explicitly allowlisted public
            # TLS fixture. No arbitrary proxy destinations, no external credentials.
            global public_hits
            public_host=address.removesuffix(":443")
            with socket.create_connection((public_host,443),4) as there:
                if public_host=="example.com":
                    with public_hit_lock: public_hits+=1
                self.wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
                pair=[self.connection,there]
                while True:
                    ready=select.select(pair,[],[],5)[0]
                    if not ready:return
                    for side in ready:
                        data=side.recv(32768)
                        if not data:return
                        pair[side is self.connection].sendall(data)
        if address != target: return
        self.wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
        if self.rfile.readline(80)==b"weave-compare\n":
            self.wfile.write(body)

class OriginServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = daemon_threads = True
    def handle_error(self, request, addr): pass

def transfer(proxy):
    start=now()
    with socket.create_connection(("127.0.0.1",proxy) if proxy else (host,port),3) as s:
        s.settimeout(3)
        with s.makefile("rb") as reader:
            if proxy:
                s.sendall(f"CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n".encode())
                assert b" 200 " in headers(reader)
            s.sendall(b"weave-compare\n")
            assert reader.read(len(body))==body
            return 1000*(now()-start)

def pids(tun):
    result={}
    for line in cmd("ps","-axo","pid=,comm=").splitlines():
        if not line.strip():continue
        pid,path=line.strip().split(None,1)
        name=os.path.basename(path)
        if name in (["WeaveMac","mihomo","WeaveCoreServiceHost"] if tun else ["WeaveMac","mihomo"]):
            assert name not in result, name
            result[name]=int(pid)
    return result

def proxy_port():
    data=cmd("scutil","--proxy")
    m=re.search(r"HTTPPort\s+: (\d+)", data)
    if m and "HTTPEnable : 1" in data and "HTTPProxy : 127.0.0.1" in data:
        return int(m[1])
    return None

def device():
    return re.search("interface: (\\S+)",cmd("route","-n","get",host)).group(1)

def wait_ready(tun,previous=None,limit=45):
    end=now()+limit
    last="no core"
    while now()<end:
        time.sleep(.25)
        ids=pids(tun)
        if "mihomo" not in ids or ids["mihomo"] == previous: continue
        if tun and ("WeaveCoreServiceHost" not in ids or not device().startswith("utun")): continue
        proxy=None if tun else proxy_port()
        if not tun and not proxy:continue
        try: transfer(proxy)
        except (OSError,AssertionError) as e:
            last=type(e).__name__
            continue
        return ids,proxy
    raise RuntimeError((last,pids(tun),device(),proxy_port(),cmd(w/"window","state",check=False)))

def record(row):
    with (out/"samples.jsonl").open("a") as dest: print(json.dumps(row),file=dest)
    print("RESULT",json.dumps(row))

def publish_test_window(title):
    file=out/(title+".png")
    if not file.is_file():return
    jpeg=w/"fixture.jpg"
    cmd("sips","-s","format","jpeg","-s","formatOptions","72","-Z","832",file,"--out",jpeg)
    import base64
    print("FIXTURE-"+title,base64.b64encode(jpeg.read_bytes()).decode())

def capture(title):
    state=cmd(w/"window","state",check=False)
    print("WINDOW",title,state)
    if state:
        win=state.splitlines()[0].split()[-1]
        cmd("screencapture","-x","-l",win,out/(title+".png"),check=False)
    return state

numer,denom,raw,ns=map(int,cmd(w/"usage").split())
tick_ns=min([1.0,numer/denom],key=lambda ratio:abs(ns-raw*ratio))
print("CALIBRATION",numer,denom,raw,ns,"ns per unit",tick_ns)
assert raw>0 and ns>0 and abs(ns-raw*tick_ns)<.05*ns

def stats(ids):
    rows=cmd("sudo",w/"usage",*ids.values()).splitlines()
    result={}
    for key,row in zip(ids,rows,strict=True):
        pid,*values=map(int,row.split())
        assert pid == ids[key] and values[0]>0
        result[key]=values
    result["app+core"]=[sum(a) for a in zip(result["WeaveMac"],result["mihomo"])]
    if "WeaveCoreServiceHost" in ids:
        result["with-host"]=[sum(a) for a in zip(result["app+core"],result["WeaveCoreServiceHost"])]
    return result

def measure(label,ids,proxy,seconds,load,interval=.125):
    timings=[]; errors=[]; samples=[]
    stop=threading.Event()
    def run():
        next_start=now()
        while not stop.is_set():
            try:timings.append(transfer(proxy))
            except Exception as e:errors.append(type(e).__name__)
            next_start+=interval
            if interval:stop.wait(max(0,next_start-now()))
    thread=threading.Thread(target=run)
    start=now()
    samples.append(stats(ids))
    if load:thread.start()
    try:
        for n in range(1,seconds+1):
            time.sleep(max(0,start+n-now()))
            samples.append(stats(ids))
    finally:
        stop.set()
        if load:thread.join()
    elapsed=now()-start
    row=dict(label=label,seconds=round(elapsed,2),requests=len(timings),errors=len(errors))
    if timings:
        row.update(p95ms=round(sorted(timings)[math.ceil(len(timings)*.95)-1],3),
                   MiBs=round(len(body)*len(timings)/elapsed/(1<<20),3))
    for name in samples[0]:
        mem=[sample[name][0]/(1<<20) for sample in samples]
        cpu,wakeups,idle,writes=[(a-b)/elapsed for a,b in zip(samples[-1][name][1:],samples[0][name][1:])]
        row[name]=dict(cpu=round(cpu*tick_ns*1e-7,3),avg=round(statistics.mean(mem),3),peak=round(max(mem),3),
                       irq_s=round(wakeups,2),idle_s=round(idle,2),diskB_s=round(writes))
    record(row)
    with (out/"raw.jsonl").open("a") as target_file:
        print(json.dumps({"label":label,"samples":samples,"tick_ns":tick_ns,"times_ms":timings}),file=target_file)
    assert not errors and (not load or len(timings)>=seconds*7)
    return row

def service(app):
    cmd("codesign","--verify","--deep","--strict",app)
    cmd("codesign","-d","--extract-certificates="+str(w/"leaf"),app)
    digest=hashlib.sha1((w/"leaf0").read_bytes()).hexdigest()
    assert app in (old,new) and digest=="b084291fcb0cb32612587dae7c7f4e21b7aef099"
    script=cmd(probe,"comparison-install",app,digest)
    assert script.strip()
    (w/"installed").touch()
    cmd("sudo","/bin/sh",data=script)
    assert cmd(probe,"status",app)=="enabled"

def key(k,shift=False):
    cmd(w/"window","active")
    time.sleep(.4)
    mods="{command down, shift down}" if shift else "command down"
    try:
        subprocess.run(["osascript","-e",f'tell application "System Events" to keystroke "{k}" using {mods}'], timeout=8)
    except subprocess.TimeoutExpired:
        print("System Events timed out")
    time.sleep(1.6)

def menu():
    # Read only our own menu items. Ignore unrelated system windows and consent prompts.
    script = """tell application "System Events"
        tell first application process whose bundle identifier is "io.weave.client.macos"
            set extra to first menu bar item of menu bar 2
            click extra
            delay 1
            set labels to name of every menu item of menu 1 of extra
            key code 53
            return labels as text
        end tell
    end tell"""
    try:
        result=subprocess.run(["osascript","-e",script],timeout=7,stdout=subprocess.PIPE,text=True)
        titles=result.stdout
        record(dict(label="menu",opened=bool(titles),status="Weave" in titles,
                    reconnect=any(s in titles for s in ["重新连接","Reconnect"]),
                    mini=any(s in titles for s in ["迷你窗口","Mini window","Mini Window"])))
    except (OSError,subprocess.TimeoutExpired):
        record(dict(label="menu",opened=False))

def reopen_main():
    # Opening the app by URL with the mini still visible just activates
    # that window. Exercise Weave's own menu command on the signed build.
    script="""tell application "System Events"
        tell first application process whose bundle identifier is "io.weave.client.macos"
            set extra to first menu bar item of menu bar 2
            click extra
            delay 0.7
            repeat with opt in menu items of menu 1 of extra
                if name of opt is "打开 Weave" or name of opt is "Open Weave" then
                    click opt
                    return "shown"
                end if
            end repeat
            key code 53
            return "missing"
        end tell
    end tell"""
    result=cmd("osascript","-e",script,check=False)
    record(dict(label="main-via-menu",opened=result=="shown"))
    if result!="shown":cmd("open",new)

def painting(app,n):
    label=("previous" if app==old else "candidate")+f"-monet-{n}"
    print("BEGIN",label)
    assert not pids(False) and not proxy_port()
    cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool","false")
    cmd("defaults","write",bundle,"weave.macos.palette","-string","sunrise")
    try:
        cmd("open","-n",app)
        ids,proxy=wait_ready(False)
        time.sleep(11)
        assert capture(label)
        measure(label+"-home",ids,proxy,30,False)
        measure(label+"-hot",ids,proxy,15,True)
    finally:
        cmd(w/"window","quit",check=False)
        for _ in range(100):
            if not pids(False):break
            time.sleep(.2)
        cmd("defaults","write",bundle,"weave.macos.palette","-string","system")
        assert not pids(False) and not proxy_port()

def signed_public_tls(label,ids,proxy,tun):
    # Outside measured windows: fixed public TLS destination through the actual
    # signed client's selected local node. Require a real relay hit, not merely
    # exit status or a DIRECT route.
    with public_hit_lock: before=public_hits
    file=w/(label+"-public.body")
    args=["curl","--fail","--silent","--show-error","--max-time","20","--output",file,
          "--write-out","%{http_code} %{ssl_verify_result} %{size_download}"]
    args+=["--noproxy","*"] if tun else ["--noproxy","","--proxy",f"http://127.0.0.1:{proxy}"]
    status,verify,size=cmd(*args,"https://example.com/").split()
    data=file.read_bytes()
    with public_hit_lock: after=public_hits
    assert status=="200" and verify=="0" and len(data)==int(float(size))>=128
    assert after-before==1 and pids(tun)==ids
    record(dict(label=label+"-publicTLS",HTTP=200,sslVerifyResult=0,bytes=len(data),
                bodySHA256=hashlib.sha256(data).hexdigest(),actualNodeRelayDelta=after-before,
                sameGUIAndCore=True,mode="tun" if tun else "proxy"))
def signed_proxy_recovery(label,ids):
    # Exactly the task-owned, observed synthetic core on this disposable runner.
    assert pids(False)==ids
    start=now()
    cmd("sudo","kill","-KILL",ids["mihomo"])
    newids,proxy=wait_ready(False,ids["mihomo"],20)
    assert newids["WeaveMac"]==ids["WeaveMac"] and newids["mihomo"]!=ids["mihomo"]
    assert transfer(proxy)>0
    record(dict(label=label+"-recovery",reconnect_s=round(now()-start,3),
                sameGUI=True,newCore=True,actualTransfer=True))

def signed_public_journey(tun):
    # After all paired measurements finish: actual signed public node traffic
    # and a separate owned-core failure path cannot invalidate or waste those
    # already captured independent measurement windows.
    label="signed-"+("tun" if tun else "proxy")+"-final"
    before=device()
    assert not pids(False) and not proxy_port() and not before.startswith("utun")
    cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool",str(tun).lower())
    cmd("defaults","write",bundle,"weave.macos.start-in-menu","-bool","false")
    try:
        if tun:service(new)
        cmd("open","-n",new)
        ids,proxy=wait_ready(tun)
        assert capture(label+"-open"),"Actual signed main window missing"
        signed_public_tls(label,ids,proxy,tun)
        if not tun:
            key("w")
            assert not capture(label+"-closed"),"Actual signed window did not close"
            signed_proxy_recovery(label,ids)
    finally:
        cmd(w/"window","quit",check=False)
        for _ in range(100):
            if not pids(False):break
            time.sleep(.2)
        if tun and (w/"installed").exists():
            cmd("sudo","/bin/sh",data=cmd(probe,"comparison-remove"))
            (w/"installed").unlink()
        assert not pids(False) and not proxy_port() and device()==before
        record(dict(label=label,restored=True))

def pair(app,tun,iteration,seconds):
    label=("previous" if app==old else "candidate")+"-"+("tun" if tun else "proxy")+f"-{iteration}"
    print("BEGIN",label)
    before=device()
    assert not before.startswith("utun") and not proxy_port()
    cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool",str(tun).lower())
    try:
        if tun:service(app)
        start=now()
        cmd("open","-n",app)
        ids,proxy=wait_ready(tun)
        record(dict(label=label,openToData_s=round(now()-start,3)))
        measure(label+"-cold",ids,proxy,5,False)
        assert capture(label+"-open")
        time.sleep(10)
        measure(label+"-home",ids,proxy,30,False)
        if os.environ.get("SUSTAINED")=="1":
            # The original 3-second limit test varied strongly. Compare both
            # signed clients on a longer window with the UI visible and closed.
            measure(label+"-hot",ids,proxy,30,True)
            measure(label+"-capacity",ids,proxy,12,True,0)
            key("w")
            assert not capture(label+"-closed")
            time.sleep(3)
            measure(label+"-background",ids,proxy,12,True,0)
            measure(label+"-idle",ids,proxy,30,False)
            return
        if app==new and not tun:
            capture("production-connected")
            publish_test_window("production-connected")
        measure(label+"-hot",ids,proxy,seconds,True)
        measure(label+"-capacity",ids,proxy,3,True,0)
        key("w")
        if not capture(label+"-closed"):
            measure(label+"-closed",ids,proxy,seconds,True)
            measure(label+"-idle",ids,proxy,seconds,False)
        else:
            record(dict(label=label,windowClose=False))
        if app==new:
            if not tun and iteration==2:menu()
            key("m",True)
            mini=capture(label+"-mini")
            record(dict(label=label,miniVisible=bool(mini and "328 " in mini)))
            if mini and "328 " in mini:
                measure(label+"-mini",ids,proxy,10,True)
                if not tun:
                    capture("production-mini")
                    publish_test_window("production-mini")
                key("w")
        movie=None
        if app==new and not tun:
            reopen_main()
            time.sleep(1.5)
            state=capture(label+"-reopen")
            wins=[v.split()[-1] for v in state.splitlines() if int(v.split()[0])>=800]
            if wins and cmd(w/"window","capture-access")=="true":
                movie=subprocess.Popen(["screencapture","-x","-v","-V","9","-l",wins[0],out/(label+"-recovery.mov")])
        # Only this test core on this disposable runner. Exercise the application's retry path.
        assert pids(tun)["mihomo"]==ids["mihomo"]
        start=now()
        cmd("sudo","kill","-KILL",ids["mihomo"])
        try:
            ids,proxy=wait_ready(tun,ids["mihomo"],20)
            record(dict(label=label,reconnect_s=round(now()-start,3)))
        except RuntimeError:
            if app!=old:raise
            record(dict(label=label,reconnect_s=None,observed_s=round(now()-start,3)))
        if movie:
            record(dict(label=label,captureExit=movie.wait(timeout=18)))
    except Exception:
        capture(label+"-error")
        raise
    finally:
        cmd(w/"window","quit",check=False)
        for _ in range(100):
            if not pids(False):break
            time.sleep(.2)
        if tun and (w/"installed").exists():
            cmd("sudo","/bin/sh",data=cmd(probe,"comparison-remove"))
            (w/"installed").unlink()
        assert not pids(False) and not proxy_port() and device()==before
        record(dict(label=label,restored=True))


def archive_leg(paused,iteration):
    # One production candidate, same host and identical initial synthetic archive.
    # This is a separate workload from the original paired comparison.
    label=f"archive-{'paused' if paused else 'active'}-{iteration}"
    print("BEGIN",label)
    before=device()
    assert not pids(False) and not proxy_port() and not before.startswith("utun")
    from datetime import date
    existing={"upload":123,"download":456,"apps":{"Fixture Baseline":123},"exits":{"Fixture Baseline":456}}
    today=date.today().isoformat()
    seed=json.dumps({"days":{today:existing}},sort_keys=True,separators=(",",":")).encode()
    ledger=pathlib.Path.home()/"Library/Application Support/Weave/traffic.json"
    ledger.write_bytes(seed)
    beforehash=hashlib.sha256(seed).hexdigest()
    policy="paused" if paused else "recentRecords90"
    cmd("defaults","write",bundle,"weave.macos.traffic-retention.v1","-string",policy)
    assert cmd("defaults","read",bundle,"weave.macos.traffic-retention.v1")==policy
    cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool","false")
    cmd("defaults","write",bundle,"weave.macos.start-in-menu","-bool","false")
    try:
        cmd("open","-n",new)
        ids,proxy=wait_ready(False)
        assert capture(label+"-open"),"Actual main window must be visible before closing"
        key("w")
        assert not capture(label+"-closed"),"Actual main window must be closed"
        time.sleep(3)
        hot=measure(label+"-hot",ids,proxy,25,True)
        idle=measure(label+"-idle",ids,proxy,15,False)
    finally:
        cmd(w/"window","quit",check=False)
        for _ in range(100):
            if not pids(False): break
            time.sleep(.2)
        assert not pids(False) and not proxy_port() and device()==before
    after=ledger.read_bytes()
    afterhash=hashlib.sha256(after).hexdigest()
    value=json.loads(after)["days"][today]
    assert value["apps"]["Fixture Baseline"]==123 and value["exits"]["Fixture Baseline"]==456
    assert value["upload"]>=123 and value["download"]>=456
    if paused:
        assert after==seed,"Paused archive changed despite closed consumers"
    else:
        assert value["download"]>456 and after!=seed,"Active archive failed to record actual traffic"
    record(dict(label=label,retention=policy,archiveBeforeSHA256=beforehash,
                archiveAfterSHA256=afterhash,beforeDownload=456,afterDownload=value["download"],
                afterUpload=value["upload"],hotRequests=hot["requests"],hotErrors=hot["errors"],
                idleErrors=idle["errors"],restored=True,existingMarkerPreserved=True))

def sweep(percent,round_id):
    label=f"candidate-proxy-gc{percent}-{round_id}"
    print("BEGIN",label)
    assert not pids(False) and not proxy_port()
    cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool","false")
    cmd("defaults","write",bundle,"weave.macos.start-in-menu","-bool","true")
    cli=subprocess.Popen([new/"Contents/MacOS/WeaveMac"],env=dict(os.environ,GOGC=str(percent)),
                         stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
    try:
        ids,proxy=wait_ready(False)
        assert ids["WeaveMac"]==cli.pid
        time.sleep(4)
        assert not capture(label+"-closed"),"Startup should close the main window"
        measure(label+"-load",ids,proxy,12,True)
        measure(label+"-idle",ids,proxy,6,False)
    finally:
        cmd(w/"window","quit",check=False)
        cli.wait(timeout=25)
        cmd("defaults","write",bundle,"weave.macos.start-in-menu","-bool","false")
        assert not pids(False) and not proxy_port()

with OriginServer(("127.0.0.1",18999),Origin) as server:
    threading.Thread(target=server.serve_forever,daemon=True).start()
    if os.environ.get("ORIGINAL_UI")=="1":
        assert old==new
        cmd("defaults","write",bundle,"weave.macos.tun-enabled","-bool","false")
        try:
            cmd("open","-n",old)
            ids,proxy=wait_ready(False)
            time.sleep(8)
            assert capture("original")
            # Only this temporary synthetic window. No desktop or unrelated process.
            file=out/"original.png"
            assert file.is_file() and file.stat().st_size>2000
            jpeg=w/"old.jpg"
            cmd("sips","-s","format","jpeg","-s","formatOptions","72","-Z","832",file,"--out",jpeg)
            import base64
            print("FIXTURE-original-window",base64.b64encode(jpeg.read_bytes()).decode())
            assert transfer(proxy)>0
            menu()
        finally:
            cmd(w/"window","quit",check=False)
            for _ in range(120):
                if not pids(False):break
                time.sleep(.2)
            assert not pids(False) and not proxy_port()
        sys.exit(0)
    # Production signers, no rebuild of either client. Each leg reads the
    # original encrypted test vault and has to reach our isolated endpoint.
    for app in [new, old]:
        cmd("codesign","--verify","--deep","--strict","-R",'=identifier "io.weave.client.macos" and certificate leaf = H"B084291FCB0CB32612587DAE7C7F4E21B7AEF099"',app)
    clean=cmd("/usr/libexec/PlistBuddy","-c","Print :CFBundleShortVersionString",old/"Contents/Info.plist")=="0.4.1"
    if not clean:print("Skipped comparison to old copy: not the rolled-back 0.4.1")
    vault=pathlib.Path.home()/"Library/Application Support/Weave/subscriptions.enc"
    baseline=hashlib.sha256(vault.read_bytes()).digest()
    if os.environ.get("SUSTAINED")=="1":
        assert clean
        for mode in [True,False]:
            for n,order in enumerate(([new,old],[old,new]),1):
                for app in order:
                    pair(app,mode,n,30)
                    assert hashlib.sha256(vault.read_bytes()).digest()==baseline
        # AB/BA single-bundle closed-window archive policy on the same actual host.
        for n,order in enumerate(([False,True],[True,False]),1):
            for paused in order:
                archive_leg(paused,n)
                assert hashlib.sha256(vault.read_bytes()).digest()==baseline
        cmd("defaults","write",bundle,"weave.macos.traffic-retention.v1","-string","recentRecords90")
        for mode in [True,False]:
            signed_public_journey(mode)
            assert hashlib.sha256(vault.read_bytes()).digest()==baseline
        sys.exit(0)
    for mode in [False,True]:
        for app in ([old,new] if clean else [new]):
            pair(app,mode,2,30)
            assert hashlib.sha256(vault.read_bytes()).digest()==baseline
            print("RECEIPT-SIGNED",("previous" if app==old else "new"),("TUN" if mode else "system proxy"),"read original vault, transferred, restored")

    if clean:
        for app in [new,old]:
            painting(app,2)
            assert hashlib.sha256(vault.read_bytes()).digest()==baseline

    # The transparent test thumbnail cannot show white text against the real
    # dark title bar. Start the isolated locked app in the background and
    # inspect just its floating window. Do not request or answer authentication.
    assert not pids(False) and not proxy_port()
    cmd("defaults","write",bundle,"weave.macos.app-lock","-bool","true")
    cmd("defaults","write",bundle,"weave.macos.palette","-string","dark")
    cmd("defaults","write",bundle,"weave.macos.connect-at-launch","-bool","false")
    try:
        cmd("open","-g","-n",new)
        time.sleep(4)
        command="""tell application "System Events"
            tell first application process whose bundle identifier is "io.weave.client.macos"
                if (count of windows) is not 1 then return "unavailable"
                if (count of sheets of window 1) is not 0 then return "sheet"
                set frontmost to true
                delay 0.4
                if not frontmost or (count of sheets of window 1) is not 0 then return "unavailable"
                keystroke "m" using {command down,shift down}
                return "sent"
            end tell
        end tell"""
        sent=cmd("osascript","-e",command,check=False)
        time.sleep(1.8)
        states=cmd(w/"window","state",check=False)
        matches=[line.split()[-1] for line in states.splitlines() if line.startswith("328 ")]
        record(dict(label="locked-mini",key=sent=="sent",window=bool(matches)))
        if matches:
            cmd("screencapture","-x","-l",matches[0],out/"locked-mini.png",check=False)
            publish_test_window("locked-mini")
    finally:
        cmd(w/"window","quit",check=False)
        assert not proxy_port() and hashlib.sha256(vault.read_bytes()).digest()==baseline
