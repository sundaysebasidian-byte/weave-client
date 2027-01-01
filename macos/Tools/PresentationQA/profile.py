"""Fixed isolated Mac resource/interaction comparison, exact old/candidate bundles only."""
from pathlib import Path
import hashlib,ipaddress,json,math,os,re,select,socket,socketserver,statistics,subprocess,sys,threading,time
from time import monotonic as now

assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
assert os.environ.get("GITHUB_REPOSITORY_ID")=="1335945585" and os.getuid()!=0
assert os.environ.get("GITHUB_REF")=="refs/heads/qa/macos-044-resource-r6-0101"
out,w,old,new,probe=map(Path,sys.argv[1:])
assert old.resolve()==(Path(os.environ["RUNNER_TEMP"])/"old/Weave.app").resolve()
assert new.resolve()==(Path(os.environ["RUNNER_TEMP"])/"new/Weave.app").resolve()
out.mkdir(exist_ok=True)
bundle="io.weave.client.macos"
target="203.0.113.77:18531";host,port=target.split(":");port=int(port);body=bytes(range(256))*2048
ledger=Path.home()/"Library/Application Support/Weave/traffic.json"
vault=ledger.with_name("subscriptions.enc")
assert vault.is_file()
vault_pin=hashlib.sha256(vault.read_bytes()).hexdigest()
primary=os.environ["QA_PRIMARY_IFACE"];assert primary and not primary.startswith("utun")
interface_index=socket.if_nametoindex(primary)
bound_opt=int(os.environ["QA_IP_BOUND_IF"]);assert bound_opt>0
domains={"example.com":os.environ["QA_PUBLIC_IP"],"www.gstatic.com":os.environ["QA_GSTATIC_IP"]}
for addr in domains.values():assert ipaddress.ip_address(addr).version==4 and ipaddress.ip_address(addr).is_global
public_ips={v:k for k,v in domains.items()}
assert len(public_ips)==2
counters=dict(example_started=0,example_connected=0,example_bytes_in=0,example_bytes_out=0,gstatic_started=0,otherDenied=0,upstreamErrors=0)
lock=threading.Lock();failures=[]
def write(name,row):
    with (out/name).open("a") as f:print(json.dumps(row,sort_keys=True),file=f)
    if name!="raw-resources.jsonl":print(name,json.dumps(row,sort_keys=True))
def cmd(*args,timeout=45,check=True,data=None):
    process=subprocess.run(list(map(str,args)),input=data,text=True,capture_output=True,timeout=timeout,check=False)
    if check and process.returncode:
        # The native UI helper prints a bounded, synthetic observation row
        # before exiting. Keep its actual error and semantic state, not just
        # the empty stderr. Never print stdout from any other command.
        detail=process.stdout[-1400:] if Path(str(args[0])).name=="owned-ui" else ""
        raise RuntimeError(("command",Path(str(args[0])).name,process.returncode,detail,process.stderr[-600:]))
    return process.stdout.strip()
def snap_counter(): 
    with lock:return dict(counters)
def count(key,n=1):
    with lock:counters[key]+=n
def headers(f):
    top=f.readline(8192)
    for _ in range(64):
        row=f.readline(8192)
        if not row.strip():return top
    raise ValueError("header budget")
class Origin(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(7)
        line=headers(self.rfile).split()
        if len(line)<2 or line[0]!=b"CONNECT":return
        address=line[1].decode("ascii")
        if address==target:
            self.wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
            action=self.rfile.readline(80)
            if action==b"weave-compare\n":self.wfile.write(body)
            elif action==b"weave-hold\n":
                self.wfile.write(b"owned-hold-ready\n")
                # A long-lived owned local tunnel with a bounded read and no
                # upstream, to exercise actual active-connection snapshots.
                self.connection.settimeout(35)
                while self.rfile.readline(80)==b"tick\n":self.wfile.write(b"weave-held-"+b"x"*4096+b"\n")
            return
        name=None
        if address.endswith(":443"):
            key=address.removesuffix(":443")
            name=key if key in domains else public_ips.get(key)
        if name not in domains:count("otherDenied");return
        kind="example" if name=="example.com" else "gstatic"
        count(kind+"_started")
        try:
            # This is the task-owned remote-node *fixture* on the same host.
            # Its two fixed upstreams use the clean physical interface to avoid
            # recapturing its own relay socket through the test TUN.
            with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as upstream:
                upstream.settimeout(6)
                upstream.setsockopt(socket.IPPROTO_IP,bound_opt,interface_index)
                assert upstream.getsockopt(socket.IPPROTO_IP,bound_opt)==interface_index
                upstream.connect((domains[name],443))
                if kind=="example":count("example_connected")
                self.wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
                pair=[self.connection,upstream]
                while True:
                    ready=select.select(pair,[],[],5)[0]
                    if not ready:return
                    for side in ready:
                        b=side.recv(32768)
                        if not b:return
                        if kind=="example":count("example_bytes_out" if side is self.connection else "example_bytes_in",len(b))
                        pair[side is self.connection].sendall(b)
        except (OSError,ValueError):count("upstreamErrors")
class OriginServer(socketserver.ThreadingTCPServer):
    allow_reuse_address=daemon_threads=True
    def handle_error(self,request,addr):pass
def transfer(proxy):
    began=now()
    with socket.create_connection(("127.0.0.1",proxy) if proxy else (host,port),3) as s:
        s.settimeout(3)
        with s.makefile("rb") as reader:
            if proxy:
                s.sendall(f"CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n".encode())
                assert b" 200 " in headers(reader)
            s.sendall(b"weave-compare\n")
            assert reader.read(len(body))==body
            return (now()-began)*1000
def hold_cohort(app,ids,proxy,label,tun):
    from contextlib import ExitStack
    held=32
    with ExitStack() as stack:
        channels=[]
        for _ in range(held):
            sock=stack.enter_context(socket.create_connection(("127.0.0.1",proxy) if proxy else (host,port),3))
            sock.settimeout(3);reader=stack.enter_context(sock.makefile("rb"))
            if proxy:
                sock.sendall(f"CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n".encode())
                assert b" 200 " in headers(reader)
            sock.sendall(b"weave-hold\n")
            assert reader.readline(80)==b"owned-hold-ready\n"
            channels.append((sock,reader))
        def pulse():
            for sock,reader in channels:
                sock.sendall(b"tick\n")
                assert reader.readline(8192)==b"weave-held-"+b"x"*4096+b"\n"
        pulse()
        measure(app,ids,proxy,label+"-32-active-connections",tun,True,True,False,20)
        pulse()
        write("lifecycle.jsonl",{"label":label+"-32-active-connections","ownedLocalConnections":held,
              "beforeAndAfterVerifiedResponses":held*2,"sameOwners":pids()==ids,
              "boundary":"32 simultaneous active owned tunnels, not 32 public peers"})
def pids():
    table={}
    for line in cmd("ps","-axo","pid=,ppid=,comm=").splitlines():
        p,pp,path=line.strip().split(None,2);table[int(p)]=(int(pp),Path(path).name)
    products={}
    for p,(parent,name) in table.items():
        if name in ("WeaveMac","mihomo","WeaveCoreServiceHost"):
            assert name not in products,(name,"duplicate")
            products[name]=p
    # Include all descendants; never hide a helper by shifting its costs.
    if products:
        claimed=set(products.values())
        while True:
            child={p for p,(parent,name) in table.items() if parent in claimed}-claimed
            if not child:break
            for p in sorted(child):products[f"child:{table[p][1]}:{p}"]=p
            claimed.update(child)
    return products
def proxy_port():
    data=cmd("scutil","--proxy");m=re.search(r"HTTPPort\s+: (\d+)",data)
    if m and "HTTPEnable : 1" in data and "HTTPProxy : 127.0.0.1" in data:return int(m[1])
def device():return re.search(r"interface: (\S+)",cmd("route","-n","get",host)).group(1)
def state():
    typed=json.loads(cmd(w/"network-state"));raw=cmd("scutil","--proxy")
    return {"typed":typed,"scutilSHA256":hashlib.sha256(raw.encode()).hexdigest()}
baseline=json.loads((w/"baseline-network.json").read_text())
def typed_diff(a,b,path=""):
    if isinstance(a,dict) and isinstance(b,dict):
        return [x for k in sorted(a.keys()|b.keys()) for x in typed_diff(a.get(k),b.get(k),path+"/"+k)]
    if isinstance(a,list) and isinstance(b,list) and len(a)==len(b):
        return [x for i,(left,right) in enumerate(zip(a,b)) for x in typed_diff(left,right,path+"/"+str(i))]
    return [] if a==b else [{"path":path,"before":a,"after":b}]
def check_restoration(label):
    actual=state();diff=typed_diff(baseline["typed"],actual["typed"])
    write("network-readback.jsonl",{"label":label,"typedRestored":not diff,"rawScutilByteDigestEqual":actual["scutilSHA256"]==baseline["scutilSHA256"],"actual":actual,"diff":diff})
    if diff:raise RuntimeError(("Observed network restoration difference",label,[x["path"] for x in diff]))
    if actual["scutilSHA256"]!=baseline["scutilSHA256"]:raise RuntimeError((label,"raw scutil representation changed"))
def ledger_state():
    if not ledger.exists():return {"totalUp":0,"totalDown":0,"sha256":None}
    b=ledger.read_bytes();days=json.loads(b)["days"]
    return {"totalUp":sum(x["upload"] for x in days.values()),"totalDown":sum(x["download"] for x in days.values()),"sha256":hashlib.sha256(b).hexdigest()}
def ready(tun,connected=True,limit=45):
    end=now()+limit
    while now()<end:
        ids=pids();pid=ids.get("WeaveMac")
        if pid is not None:
            if not connected and "mihomo" not in ids:return ids,None
            if "mihomo" in ids:
                proxy=None if tun else proxy_port()
                if tun and ("WeaveCoreServiceHost" not in ids or not device().startswith("utun")):time.sleep(.25);continue
                if not tun and proxy is None:time.sleep(.25);continue
                try:transfer(proxy);return ids,proxy
                except (OSError,AssertionError):pass
        time.sleep(.25)
    raise RuntimeError(("not ready",tun,connected,pids(),device(),proxy_port()))
def stable_owners(initial,label):
    # An actual short-lived networksetup child was observed during .43 startup.
    # Include every persistent descendant in the steady-state measurement, but
    # explicitly separate the real startup phase from a settled resource window.
    fixed={k:v for k,v in initial.items() if not k.startswith("child:")}
    latest=initial
    seen=[initial]
    stable=1
    deadline=now()+8
    while now()<deadline:
        time.sleep(.30)
        current=pids()
        assert {k:v for k,v in current.items() if not k.startswith("child:")}==fixed,("primary owner changed at settle",fixed,current)
        if current==latest:stable+=1
        else:seen.append(current);latest=current;stable=1
        if stable>=4:
            all_children={k:v for row in seen for k,v in row.items() if k.startswith("child:")}
            write("lifecycle.jsonl",{"label":label+"-owner-settle","stableSamples":stable,"actualStartupTransitions":seen,
                  "steadyOwners":latest,"transientChildrenRetired":{k:v for k,v in all_children.items() if latest.get(k)!=v},
                  "persistentChildrenIncluded":{k:v for k,v in latest.items() if k.startswith("child:")}})
            return latest
    raise RuntimeError(("owned process set never settled",label,seen))
def ui(app,ids,action,*args):
    return json.loads(cmd(w/"owned-ui",ids["WeaveMac"],app,action,*args))
def visible(app,ids,expect,deadline=7,strict_compact=False):
    end=now()+deadline
    while now()<end:
        a=ui(app,ids,"state")
        good=(a["mainWindowCount"]==1 and a["axWindowCount"]>=1 and any(x["onscreen"] for x in a["main"])) if expect else ((a["axWindowCount"]==0 and a["cgMainMiniCount"]==0) if strict_compact else (a["onscreenMainCount"]==0 and a["onscreenMiniCount"]==0))
        if good:return a
        time.sleep(.2)
    raise RuntimeError(("actual window state mismatch",expect,a))
def capture(app,ids,name,state=None):
    a=state or visible(app,ids,True)
    found=[x for x in a["main"] if x["onscreen"]]
    assert len(found)==1
    path=out/(name+".png")
    began=now();cmd("screencapture","-x","-l",found[0]["id"],path)
    b=path.read_bytes();assert len(b)>2000 and b[:8]==b"\x89PNG\r\n\x1a\n"
    return {"image":path.name,"sha256":hashlib.sha256(b).hexdigest(),"captureMs":round((now()-began)*1000,2)}
numer,denom,raw,ns=map(int,cmd(w/"usage").split())
tick_ns=min([1.0,numer/denom],key=lambda r:abs(ns-raw*r))
assert raw>0 and abs(ns-raw*tick_ns)<.05*ns
def resource_snapshot(ids):
    assert pids()==ids,("process roster changed",ids,pids())
    rows=cmd("sudo",w/"usage",*ids.values()).splitlines();records={}
    for (name,pid),line in zip(ids.items(),rows,strict=True):
        a,*vals=map(int,line.split());assert a==pid and len(vals)==6 and vals[0]>0 and vals[1]>0
        records[name]=vals
    return {"t":now(),"procs":records}
def socket_totals(ids):
    # Optional actual macOS per-process socket-summary snapshot. No addresses or
    # connection details; counters can disappear with retired sockets and are
    # not a replacement for the cumulative app ledger.
    if "mihomo" not in ids:return {"available":False,"reason":"no core"}
    pid=ids["mihomo"]
    try:
        r=subprocess.run(["sudo","nettop","-P","-L","1","-x","-p",str(pid),"-J","bytes_in,bytes_out"],capture_output=True,text=True,timeout=8)
    except (OSError,subprocess.TimeoutExpired) as e:return {"available":False,"reason":type(e).__name__}
    import csv
    rows=list(csv.reader(r.stdout.splitlines()));header=None
    for row in rows:
        fields=[x.strip() for x in row]
        if "bytes_in" in fields and "bytes_out" in fields:
            header=fields;continue
        if header is None or (f"mihomo.{pid}" not in fields and str(pid) not in fields):continue
        try:
            incoming=int(fields[header.index("bytes_in")]);outgoing=int(fields[header.index("bytes_out")])
        except (ValueError,IndexError):break
        if r.returncode==0 and incoming>=0 and outgoing>=0:
            return {"available":True,"pid":pid,"bytes_in":incoming,"bytes_out":outgoing,
                    "scope":"nettop process summary snapshot; sockets retired may reduce counters"}
    return {"available":False,"exit":r.returncode,"rows":len(rows),"reason":"not a uniquely parseable process summary"}
def vm_regions(app,ids,label):
    # VM summary is a diagnostic of this proven single owned app only, not
    # whole-system GPU accounting. Missing/denied is explicitly not zero.
    pid=ids["WeaveMac"]
    assert pids()==ids
    result=subprocess.run(["sudo","vmmap","-summary",str(pid)],capture_output=True,text=True,timeout=30)
    if result.returncode:
        write("vm-regions.jsonl",{"label":label,"pid":pid,"available":False,"exit":result.returncode,
                                "diagnostic":result.stderr[-350:]})
        return
    assert pids()==ids
    raw=out/(label+"-vmmap-summary.txt")
    raw.write_text(result.stdout)
    regions=[line.strip() for line in result.stdout.splitlines()
             if re.match(r"^(IOAccelerator|IOSurface|CoreAnimation|Metal|CG image|CoreGraphics|MALLOC|ColorSync)(\s|$)",line.strip(),re.I)]
    write("vm-regions.jsonl",{"label":label,"pid":pid,"available":True,
           "summaryFile":raw.name,"summarySHA256":hashlib.sha256(raw.read_bytes()).hexdigest(),"selectedActualRows":regions,
           "boundary":"actual process VM region summary; no missing region interpreted as zero GPU allocation"})
def measure(app,ids,proxy,label,tun,connected,main,compact,seconds,load=False,interval=.125):
    a=visible(app,ids,main,strict_compact=compact)
    if connected:transfer(proxy)
    before=ledger_state();socket_before=socket_totals(ids) if tun and not main and not load else None
    points=[];errors=[];times=[];stop=threading.Event()
    def worker():
        due=now()
        while not stop.is_set():
            try:times.append(transfer(proxy))
            except Exception as ex:errors.append(type(ex).__name__)
            due+=interval
            if interval:stop.wait(max(0,due-now()))
    started=now();points.append(resource_snapshot(ids))
    t=threading.Thread(target=worker)
    if load:t.start()
    try:
        for i in range(1,seconds+1):
            time.sleep(max(0,started+i-now()));points.append(resource_snapshot(ids))
    finally:
        stop.set()
        if load:t.join()
    socket_after=socket_totals(ids) if socket_before is not None else None
    after=ledger_state()
    if connected:transfer(proxy)
    z=visible(app,ids,main,strict_compact=compact)
    elapsed=points[-1]["t"]-points[0]["t"]
    row=dict(label=label,tick_ns=tick_ns,seconds=elapsed,owners=ids,samples=points,tun=tun,mode="tun" if tun else "proxy",
      connected=connected,mainVisible=main,compact=compact,windowOwnerCount=z["windowOwnerCount"],
      mainWindowCount=z["mainWindowCount"],miniWindowCount=z["miniWindowCount"],axWindowCount=z["axWindowCount"],cgMainMiniCount=z["cgMainMiniCount"],
      onscreenMainCount=z["onscreenMainCount"],onscreenMiniCount=z["onscreenMiniCount"],
      probeBefore=True if connected else None,probeAfter=True if connected else None,transferErrors=len(errors),requests=len(times),transferMs=times,windowProofBefore=a,windowProofAfter=z,nativeSocketBefore=socket_before,nativeSocketAfter=socket_after,ledgerDelta={"upload":after["totalUp"]-before["totalUp"],"download":after["totalDown"]-before["totalDown"],"before":before,"after":after})
    write("raw-resources.jsonl",row)
    write("summary.jsonl",{"label":label,"seconds":round(elapsed,3),"requests":len(times),"errors":len(errors),
      "physicalFootprintMB":round(statistics.mean(sum(x[0] for x in p["procs"].values()) for p in points)/1e6,3),
      "rssMB":round(statistics.mean(sum(x[1] for x in p["procs"].values()) for p in points)/1e6,3),
      "bytesPerSecond":round(len(times)*len(body)/elapsed,2),"windowProof":z})
    assert not errors and (not load or len(times)>=seconds*7)
    if ("-tun-1-home" in label or "-tun-1-all-pages-home" in label or
        "-tun-1-idle-closed" in label or "-compact-" in label or label.endswith("-large-all-pages-5min")):
        try:vm_regions(app,ids,label)
        except (OSError,subprocess.TimeoutExpired) as error:
            write("vm-regions.jsonl",{"label":label,"available":False,"diagnostic":type(error).__name__})
def setpref(key,value,kind="-bool"):cmd("defaults","write",bundle,"weave.macos."+key,kind,str(value))
def launch(app,tun,connected=True,compact=False,paused=False,keep_window=True):
    # This separate resource run never starts connected system-proxy mode.
    assert tun or not connected
    assert not pids() and proxy_port() is None and not device().startswith("utun")
    check_restoration("before-launch")
    setpref("tun-enabled",str(tun).lower());setpref("connect-at-launch",str(connected).lower())
    setpref("start-in-menu",str(not keep_window).lower())
    if compact is None:
        assert cmd("defaults","read",bundle,"weave.macos.compact-mode")=="1","mode was not persisted by the actual UI"
    else:setpref("compact-mode",str(compact).lower())
    setpref("traffic-retention.v1","paused" if paused else "recentRecords90","-string")
    if tun:
        digest=os.environ["QA_TRIAL_LEAF"] if app==new else "b084291fcb0cb32612587dae7c7f4e21b7aef099"
        cmd("codesign","--verify","--deep","--strict","-R",f'=identifier "io.weave.client.macos" and certificate leaf = H"{digest}"',app)
        script=cmd(probe,"comparison-install",app,digest);assert script
        (w/"installed").touch()
        cmd("sudo","/bin/sh",data=script)
        assert cmd(probe,"status",app)=="enabled"
    opened=now()
    cmd("open","-n",app);ids,proxy=ready(tun,connected)
    data_ms=round((now()-opened)*1000,2)
    ids=stable_owners(ids,("candidate" if app==new else "old")+"-"+("tun" if tun else "proxy")+"-startup")
    write("lifecycle.jsonl",{"label":"start","app":"candidate" if app==new else "old","mode":"tun" if tun else "proxy",
      "connected":connected,"coldCompactPersisted":compact is None,"openToDataMs":data_ms,"pid":ids["WeaveMac"],"core":ids.get("mihomo")})
    assert hashlib.sha256(vault.read_bytes()).hexdigest()==vault_pin
    return ids,proxy
def retire(app,ids,tun,label):
    # Retire only the same verified owner, not a foreign/stale process. A
    # normal quit may be deferred by native status-menu tracking. Preserve
    # that observation and allow one ordinary owned menu Quit, never force.
    pid=ids.get("WeaveMac")
    if pid and pids().get("WeaveMac")==pid:
        q={"label":label+"-quit","pid":pid,"fallback":False}
        try:
            qr=ui(app,ids,"quit");q["normalQuitRequested"]=qr["normalQuitRequested"]
        except Exception as error:q["normalQuitError"]=str(error)[:1000]
        end=now()+10
        while now()<end and ("WeaveMac" in pids() or "mihomo" in pids()):time.sleep(.25)
        if pids().get("WeaveMac")==pid:
            q["fallback"]=True
            try:q["nativeMenuQuit"]=ui(app,pids(),"menu-quit")
            except Exception as error:q["nativeMenuQuitError"]=str(error)[:1000]
        end=now()+30
        while now()<end and ("WeaveMac" in pids() or "mihomo" in pids()):time.sleep(.25)
        q["appAndCoreRetired"]="WeaveMac" not in pids() and "mihomo" not in pids()
        write("lifecycle.jsonl",q)
    assert "WeaveMac" not in pids() and "mihomo" not in pids()
    if tun and (w/"installed").exists():
        cmd("sudo","/bin/sh",data=cmd(probe,"comparison-remove"));(w/"installed").unlink()
    end=now()+10
    while now()<end and pids():time.sleep(.25)
    assert not pids() and proxy_port() is None and hashlib.sha256(vault.read_bytes()).hexdigest()==vault_pin
    check_restoration(label)
def observed_dispatch(row):
    return type(row.get("axResult")) is int and row["axResult"] in (0,-25204)
def nav(app,ids,label,page):
    began=now();row=ui(app,ids,"rail",page)
    assert observed_dispatch(row) and row['semanticObserved'] is True and row['page']==page
    assert row['beforeTargetVisible'] is False and row['singleDispatch'] is True
    picture=capture(app,ids,label+"-"+page)
    # AX owns the page field. Merging it a second time with dict(page=...,
    # **row) raised TypeError after the real click/capture in six R3 legs.
    from navigation_receipt import combine
    write("interactions.jsonl",combine(label,page,row,picture,round((now()-began)*1000,3)))
def movie_feedback(app,ids,label):
    a=visible(app,ids,True)
    if not a.get("captureAccess"):
        write("motion.jsonl",{"label":label,"captureAccess":False,"actualFrameCadence":"not available on this runner"})
        return
    found=[x for x in a["main"] if x["onscreen"]]
    assert len(found)==1
    movie=out/(label+"-actual-nav.mov")
    proc=subprocess.Popen(["screencapture","-x","-v","-V","7","-l",str(found[0]["id"]),str(movie)],
                          stdout=subprocess.DEVNULL,stderr=subprocess.PIPE,text=True)
    time.sleep(.6)
    try:
        for page in ("routes","settings","connection"):
            row=ui(app,ids,"rail",page)
            assert observed_dispatch(row) and row["semanticObserved"] is True and row["beforeTargetVisible"] is False and row["singleDispatch"] is True
            write("motion-actions.jsonl",{"label":label,**row})
            time.sleep(.5)
    finally:
        try:_,err=proc.communicate(timeout=15)
        except subprocess.TimeoutExpired:
            proc.terminate();_,err=proc.communicate(timeout=5)
    if proc.returncode or not movie.exists() or movie.stat().st_size<5000:
        write("motion.jsonl",{"label":label,"captureAccess":True,"actualFrameCadence":"capture failed","captureExit":proc.returncode,"stderr":err[-250:]})
        return
    try:
        frames=json.loads(cmd(w/"analyze-frames",movie))
    except (RuntimeError,ValueError) as error:
        write("motion.jsonl",{"label":label,"captureAccess":True,"actualFrameCadence":"decode failed","reason":str(error)})
        return
    raw=out/(label+"-motion-frames.json");raw.write_text(json.dumps(frames,sort_keys=True)+"\n")
    write("motion.jsonl",{"label":label,"captureAccess":True,"artifact":movie.name,"framesFile":raw.name,
          **{k:v for k,v in frames.items() if k!="frames"}})
def public(app,ids,proxy,tun,label):
    before=snap_counter();path=w/(label+".https")
    args=["curl","--silent","--show-error","--fail","--max-time","15","--output",path,"--write-out","%{http_code} %{ssl_verify_result} %{size_download}"]
    if tun:args+=["--noproxy","*","--resolve","example.com:443:"+domains["example.com"]]
    else:args+=["--noproxy","","--proxy",f"http://127.0.0.1:{proxy}"]
    result=subprocess.run(list(map(str,args+["https://example.com/"])),capture_output=True,text=True,timeout=20)
    after=snap_counter();delta={k:after[k]-before[k] for k in after}
    fields=result.stdout.split();n=path.stat().st_size if path.exists() else 0
    ok=result.returncode==0 and len(fields)==3 and fields[:2]==["200","0"] and n==int(float(fields[2])) and n>=128 and delta["example_started"]==1 and delta["example_connected"]==1 and delta["example_bytes_in"]>0 and delta["example_bytes_out"]>0 and pids()==ids
    write("public-tls.jsonl",{"label":label,"mode":"tun" if tun else "proxy","passed":ok,"curlExit":result.returncode,"http":fields[0] if fields else None,"verify":fields[1] if len(fields)>1 else None,"bytes":n,"sha256":hashlib.sha256(path.read_bytes()).hexdigest() if path.exists() else None,"actualRelay":delta,"error":result.stderr[-250:],"sameOwners":pids()==ids})
    if not ok:failures.append(label+" public TLS")
def public_default_transport(app,ids,tun,label):
    before=snap_counter()
    result=subprocess.run([str(w/"public-native")],capture_output=True,text=True,timeout=20)
    after=snap_counter();delta={k:after[k]-before[k] for k in after}
    try:data=json.loads(result.stdout)
    except json.JSONDecodeError:data={}
    ok=result.returncode==0 and data.get("status")==200 and data.get("bytes",0)>=128 and data.get("defaultTLSValidation") is True and data.get("defaultSystemTransport") is True and delta["example_started"]==1 and delta["example_connected"]==1 and delta["example_bytes_in"]>0 and delta["example_bytes_out"]>0 and pids()==ids
    write("public-native-tls.jsonl",{"label":label,"mode":"tun" if tun else "proxy","passed":ok,
          "exit":result.returncode,"result":data,"actualRelay":delta,"sameOwners":pids()==ids,
          "boundary":"native CFNetwork default system transport and TLS, no explicit proxy/resolver"})
    if not ok:failures.append(label+" native default-system TLS")
def normal(app,tun,label):
    ids={}
    try:
        ids,proxy=launch(app,tun)
        actual=visible(app,ids,True)
        began=now()
        while now()-began<8 and not str(actual.get("headline","")).startswith("已连接"):
            time.sleep(.1);actual=ui(app,ids,"state")
        connected_visible=str(actual.get("headline","")).startswith("已连接")
        write("lifecycle.jsonl",{"label":label+"-presentation","actualConnectedHeadline":connected_visible,
                "headline":actual.get("headline"),"afterKnownDataToHeadlineMs":round((now()-began)*1000,2)})
        if not connected_visible:failures.append(label+" GUI status after actual data")
        measure(app,ids,proxy,label+"-home",tun,True,True,False,12)
        scroll_initial=None
        for cycle in range(2):
            for page in ("routes","subscriptions","transfer","diagnostics","settings","connection"):
                nav(app,ids,label+f"-pass{cycle+1}",page)
                if page=="settings" and tun and label.endswith("-1"):
                    state=ui(app,ids,"settings-scroll-set" if cycle==0 else "settings-scroll-read")
                    if cycle==0:scroll_initial=state
                    else:
                        delta=abs(state["position"]-scroll_initial["position"]) if state["available"] and scroll_initial["available"] else None
                        write("lifecycle.jsonl",{"label":label+"-settings-scroll-restoration",
                              "initial":scroll_initial,"revisited":state,"normalizedScrollDelta":delta,
                              "observedPositionRetained":None if delta is None else delta<=.08})
        measure(app,ids,proxy,label+"-all-pages-home",tun,True,True,False,20)
        if tun and label.endswith("-1"):movie_feedback(app,ids,label)
        public(app,ids,proxy,tun,label)
        if label.endswith("-1"):
            public_default_transport(app,ids,tun,label)
            hold_cohort(app,ids,proxy,label,tun)
        measure(app,ids,proxy,label+"-capacity",tun,True,True,False,12,True,0)
        write("lifecycle.jsonl",dict(label=label+"-close",native=ui(app,ids,"close")))
        visible(app,ids,False);assert pids()==ids
        measure(app,ids,proxy,label+"-background-capacity",tun,True,False,False,12,True,0)
        measure(app,ids,proxy,label+"-idle-closed",tun,True,False,False,32)
    finally:
        if ids:retire(app,ids,tun,label)
def selected_fixture_node():
    import plistlib
    preferences=plistlib.loads(subprocess.check_output(["defaults","export",bundle,"-"]))
    data=preferences["weave.macos.connection-selection.v1"]
    selection=json.loads(data)
    selected=selection.get("subscriptionID")
    names=selection.get("nodeNames",{})
    assert selected is not None
    return names[selected]
def compact_menu_journey(ids,proxy,tun,label):
    # Native status-item actions, never direct app model mutation. First check
    # that a different node is not silently discarded, then real reconnection.
    # TUN and proxy both reuse the same synthetic endpoints and original cert.
    before=selected_fixture_node()
    if before!="Node 2":
        a=ui(new,ids,"menu-node2");assert observed_dispatch(a) and a["singleDispatch"]
        deadline=now()+6
        while now()<deadline and selected_fixture_node()!="Node 2":time.sleep(.2)
        assert selected_fixture_node()=="Node 2"
    else:a={"alreadySelectedFromPreviousActualCompactAction":True}
    assert ids["WeaveMac"]==pids()["WeaveMac"]
    parent=ids["WeaveMac"]
    previous=pids()["mihomo"]
    b=ui(new,pids(),"menu-reconnect");assert observed_dispatch(b) and b["singleDispatch"]
    deadline=now()+45
    while now()<deadline and pids().get("mihomo") in (None,previous):time.sleep(.25)
    newids,newproxy=ready(tun)
    newids=stable_owners(newids,label+"-menu-reconnect")
    assert newids["WeaveMac"]==parent and newids["mihomo"]!=previous
    visible(new,newids,False,strict_compact=True)
    assert selected_fixture_node()=="Node 2"
    public(new,newids,newproxy,tun,label+"-after-node-reconnect")
    c=ui(new,newids,"menu-disconnect");assert observed_dispatch(c) and c["singleDispatch"]
    deadline=now()+35
    while now()<deadline and "mihomo" in pids():time.sleep(.25)
    assert "mihomo" not in pids() and pids().get("WeaveMac")==parent
    visible(new,pids(),False,strict_compact=True)
    d=ui(new,pids(),"menu-connect");assert observed_dispatch(d) and d["singleDispatch"]
    final,finalproxy=ready(tun)
    final=stable_owners(final,label+"-menu-recovered")
    assert final["WeaveMac"]==parent and final["mihomo"]!=previous
    visible(new,final,False,strict_compact=True)
    public(new,final,finalproxy,tun,label+"-after-recovery")
    write("lifecycle.jsonl",{"label":label+"-menu-journey","nodeBefore":before,"nodeAfter":selected_fixture_node(),
          "nativeSelection":a,"nativeReconnect":b,"nativeDisconnect":c,"nativeConnect":d,
          "sameAppOwner":True,"oldCore":previous,"reconnectedCore":newids["mihomo"],"recoveredCore":final["mihomo"],
          "stillNoMainOrMini":True,"actualLocalFlow":True})
    return final,finalproxy
def compact_hot(tun,label):
    ids={}
    try:
        ids,proxy=launch(new,tun)
        nav(new,ids,label,"settings")
        write("lifecycle.jsonl",dict(label=label+"-enter",native=ui(new,ids,"compact")))
        visible(new,ids,False,strict_compact=True);assert pids()==ids
        measure(new,ids,proxy,label+"-compact-live",tun,True,False,True,32)
        public(new,ids,proxy,tun,label+"-compact")
        ids,proxy=compact_menu_journey(ids,proxy,tun,label)
        write("lifecycle.jsonl",dict(label=label+"-restore",native=ui(new,ids,"open-full")))
        visible(new,ids,True);assert pids()==ids
        capture(new,ids,label+"-restored")
        nav(new,ids,label+"-again","settings")
        write("lifecycle.jsonl",dict(label=label+"-enter-again",native=ui(new,ids,"compact")))
        visible(new,ids,False,strict_compact=True);assert pids()==ids
    except Exception as error:
        write("lifecycle.jsonl",{"label":label+"-compact-action-error","detail":str(error)[:1400],"type":type(error).__name__})
        raise
    finally:
        if ids:retire(new,ids,tun,label+"-retired-live")
def compact_cold(tun,label):
    ids={}
    try:
        ids,proxy=launch(new,tun,compact=None)
        visible(new,ids,False,strict_compact=True)
        measure(new,ids,proxy,label+"-compact-cold",tun,True,False,True,60)
        write("lifecycle.jsonl",dict(label=label+"-cold-restore",native=ui(new,ids,"open-full")))
        visible(new,ids,True);assert pids()==ids
        capture(new,ids,label+"-cold-restored")
    except Exception as error:
        write("lifecycle.jsonl",{"label":label+"-compact-action-error","detail":str(error)[:1400],"type":type(error).__name__})
        raise
    finally:
        if ids:retire(new,ids,tun,label+"-retired-cold")
def disconnected(app,label):
    ids={}
    try:
        ids,proxy=launch(app,False,connected=False)
        measure(app,ids,proxy,label+"-disconnected",False,False,True,False,12)
    finally:
        if ids:retire(app,ids,False,label)
def paused_tun(app,label):
    ids={}
    seed=ledger_state()
    try:
        ids,proxy=launch(app,True,paused=True,keep_window=False)
        visible(app,ids,False)
        measure(app,ids,proxy,label+"-paused-tun",True,True,False,False,32,True)
        measure(app,ids,proxy,label+"-paused-idle",True,True,False,False,32)
    finally:
        if ids:retire(app,ids,True,label)
    assert ledger_state()["sha256"]==seed["sha256"]
def stress_leg(app,label):
    ids={}
    try:
        ids,proxy=launch(app,True)
        visible(app,ids,True)
        measure(app,ids,proxy,label+"-large-home",True,True,True,False,18)
        for page in ("routes","subscriptions","transfer","diagnostics","settings","connection"):
            nav(app,ids,label+"-large-nav",page)
        measure(app,ids,proxy,label+"-large-all-pages-5min",True,True,True,False,300)
        if app==new:
            nav(app,ids,label+"-large-mode","settings")
            write("lifecycle.jsonl",dict(label=label+"-large-compact",native=ui(app,ids,"compact")))
            visible(app,ids,False,strict_compact=True);assert pids()==ids
            measure(app,ids,proxy,label+"-large-compact-idle",True,True,False,True,300)
        else:
            write("lifecycle.jsonl",dict(label=label+"-large-close",native=ui(app,ids,"close")))
            visible(app,ids,False)
            measure(app,ids,proxy,label+"-large-background",True,True,False,False,300)
    finally:
        if ids:retire(app,ids,True,label)
def install_stress_fixture():
    global vault_pin
    assert not pids() and hashlib.sha256(vault.read_bytes()).hexdigest()==vault_pin
    key=(w/"task-seed.key").read_text().strip();assert len(key)==64
    # Same isolated test key, four subscriptions / 2500 declared nodes; no user content.
    process=subprocess.run(["swift",str(w/"seed.swift"),key,str(vault)],env=dict(os.environ,QA_STRESS="1"),capture_output=True,timeout=45)
    assert process.returncode==0
    vault_pin=hashlib.sha256(vault.read_bytes()).hexdigest()
    receipt_path=vault.with_name("weave-qa-stress-receipt.json")
    receipt=json.loads(receipt_path.read_text());receipt_path.unlink()
    assert receipt["subscriptions"]==4 and receipt["declaredNodes"]==2500 and 10<=receipt["applicationRules"]<=32 and receipt["localRules"]==125
    write("lifecycle.jsonl",{"label":"stress-fixture",**receipt,"encryptedBytes":vault.stat().st_size,"vaultSHA256":vault_pin})
def guarded_leg(label,action,*args):
    try:
        action(*args)
    except Exception as error:
        failures.append(label+" incomplete: "+type(error).__name__)
        write("failed-legs.jsonl",{"label":label,"errorType":type(error).__name__,"detail":str(error)[:700]})
        # A QA failure is never green. Continue collecting genuinely independent
        # legs only after exact existing cleanup succeeded and no owned process or
        # service remains. A changed network baseline terminates the entire run.
        assert not pids() and not (w/"installed").exists() and proxy_port() is None and not device().startswith("utun")
        check_restoration(label+"-failed-leg")
with OriginServer(("127.0.0.1",18999),Origin) as server:
    threading.Thread(target=server.serve_forever,daemon=True).start()
    # Each leg has its own exact cleanup gate. Retain independent warm/cold
    # resource evidence even if a real native menu interaction fails.
    for app in (old,new):
        tag="old" if app==old else "candidate"
        guarded_leg(tag+"-disconnected",disconnected,app,tag)
    for i,order in enumerate(((old,new),(new,old)),1):
        for app in order:
            tag=("old" if app==old else "candidate")+f"-tun-{i}"
            guarded_leg(tag,normal,app,True,tag)
    for app in (old,new):
        tag="old" if app==old else "candidate"
        guarded_leg(tag+"-paused-tun",paused_tun,app,tag)
    guarded_leg("candidate-tun-compact-live",compact_hot,True,"candidate-tun")
    guarded_leg("candidate-tun-compact-cold",compact_cold,True,"candidate-tun")
    install_stress_fixture()
    for app in (old,new):
        tag="old" if app==old else "candidate"
        guarded_leg(tag+"-large",stress_leg,app,tag)
write("terminal.jsonl",{"failures":failures,"vaultExact":hashlib.sha256(vault.read_bytes()).hexdigest()==vault_pin,
                      "scope":"actual hosted TUN-only and disconnected synthetic benchmark; public relay fixed target; no personal network; no system-proxy restoration claim"})
assert not failures
