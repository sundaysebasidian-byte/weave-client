"""Independent disposable-userland core-only synthetic resource screen; never product settings."""
from pathlib import Path
import hashlib, json, os, socket, socketserver, statistics, subprocess, sys, tempfile, threading, time

assert os.environ.get("GITHUB_ACTIONS")=="true" and os.environ.get("RUNNER_ENVIRONMENT")=="github-hosted"
assert os.environ.get("GITHUB_REPOSITORY_ID")=="1335945585" and os.environ.get("GITHUB_REF")=="refs/heads/qa/macos-044-proxy-ownership-probe-0101"
root=Path(os.environ["RUNNER_TEMP"]).resolve()
out=Path(sys.argv[1]).resolve()
assert out==root/"resource-proof"
binary=root/"new/Weave.app/Contents/Resources/mihomo"
assert binary.is_file()
cleanup=json.loads((out/"cleanup.json").read_text())
assert all(cleanup.get(k) is True for k in ("serviceRetired","fixtureKeychainRestored","ownedAppsRetired","networkTypedRestored","rawScutilDigestEqual"))
for name in ("WeaveMac","mihomo","WeaveCoreServiceHost"):
    assert subprocess.run(["pgrep","-x",name],capture_output=True).returncode==1
verify=subprocess.run(["codesign","--verify","--strict","-R",'=identifier "io.weave.client.macos.mihomo"',binary],capture_output=True)
assert verify.returncode==0
payload=bytes(range(256))*2048
target="203.0.113.77:18432"
def freeport():
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1",0));return s.getsockname()[1]
def headers(reader):
    top=reader.readline(8192)
    for _ in range(64):
        line=reader.readline(8192)
        if not line.strip():return top
    raise RuntimeError("header bound")
class Origin(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(5)
        line=headers(self.rfile).split()
        if len(line)<2 or line[:2] != [b"CONNECT",target.encode()]:return
        self.wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
        if self.rfile.readline(80)==b"weave-micro\n":self.wfile.write(payload)
class Server(socketserver.ThreadingTCPServer):
    allow_reuse_address=daemon_threads=True
    def handle_error(self,*args):pass
def transfer(port):
    started=time.monotonic()
    with socket.create_connection(("127.0.0.1",port),2) as s:
        s.settimeout(3);s.sendall(f"CONNECT {target} HTTP/1.1\r\nHost: {target}\r\n\r\n".encode())
        with s.makefile("rb") as reader:
            assert b" 200 " in headers(reader)
            s.sendall(b"weave-micro\n");assert reader.read(len(payload))==payload
    return (time.monotonic()-started)*1000
def append(row):
    with (out/"core-micro-raw.jsonl").open("a") as f:print(json.dumps(row,sort_keys=True),file=f)
    print(json.dumps({k:v for k,v in row.items() if k!="samples" and k!="requestMs"},sort_keys=True),flush=True)
def qt(a,p):return sorted(a)[max(0,int(__import__("math").ceil(len(a)*p))-1)]
with tempfile.TemporaryDirectory(prefix="weave-core-micro-",dir=root) as directory,Server(("127.0.0.1",0),Origin) as server:
    directory=Path(directory);origin=server.server_address[1]
    threading.Thread(target=server.serve_forever,daemon=True).start()
    usage=directory/"usage"
    subprocess.run(["clang","-Wall","-Werror","-O2",Path(__file__).with_name("usage.c"),"-o",usage],check=True)
    numer,denom,raw,ns=map(int,subprocess.check_output([usage],text=True).split())
    tick_ns=min([1.0,numer/denom],key=lambda r:abs(ns-raw*r))
    assert raw>0 and abs(ns-raw*tick_ns)<.05*ns
    proxy=freeport()
    lines=[f"mixed-port: {proxy}","allow-lan: false","bind-address: 127.0.0.1","mode: rule","log-level: error",
           "ipv6: false","find-process-mode: off","geo-auto-update: false","proxies:"]
    lines += [f"  - {{name: 'Node {i}', type: http, server: 127.0.0.1, port: {origin}}}" for i in range(1,2501)]
    lines += ["proxy-groups:","  - name: Weave fixture","    type: select","    proxies:"] + [f"      - 'Node {i}'" for i in range(1,2501)]
    lines += ["rules:","  - MATCH,Weave fixture"]
    config="\n".join(lines)+"\n"
    config_sha=hashlib.sha256(config.encode()).hexdigest()
    variants={"default":{},"gc75":{"GOGC":"75"},"soft64m":{"GOMEMLIMIT":"64MiB"}}
    for order,sequence in enumerate((("default","gc75","soft64m"),("soft64m","gc75","default")),1):
        for variant in sequence:
            runtime=directory/(f"{order}-{variant}");runtime.mkdir()
            config_path=runtime/"config.yaml";config_path.write_text(config)
            log_path=out/(f"core-micro-{order}-{variant}.log")
            env={"PATH":"/usr/bin:/bin:/usr/sbin:/sbin","HOME":str(runtime),"TMPDIR":str(runtime)+"/",**variants[variant]}
            began=time.monotonic()
            with log_path.open("wb") as log:
                process=subprocess.Popen([binary,"-d",runtime,"-f",config_path],env=env,stdout=log,stderr=subprocess.STDOUT)
                try:
                    deadline=time.monotonic()+20
                    while True:
                        assert process.poll() is None
                        try:transfer(proxy);break
                        except (OSError,AssertionError):
                            assert time.monotonic()<deadline
                            time.sleep(.15)
                    ready_ms=(time.monotonic()-began)*1000
                    for phase,seconds,active in [("idle",10,False),("capacity",15,True)]:
                        samples=[];request_ms=[];errors=[];stop=threading.Event()
                        def load():
                            while not stop.is_set():
                                try:request_ms.append(transfer(proxy))
                                except Exception as e:errors.append(type(e).__name__);break
                        phase_start=time.monotonic()
                        def sample():
                            assert process.poll() is None
                            fields=list(map(int,subprocess.check_output([usage,str(process.pid)],text=True).split()))
                            assert fields[0]==process.pid and len(fields)==7 and fields[1]>0 and fields[2]>0
                            samples.append({"t":time.monotonic(),"usage":fields[1:]})
                        sample();worker=threading.Thread(target=load)
                        if active:worker.start()
                        try:
                            for i in range(1,seconds+1):
                                time.sleep(max(0,phase_start+i-time.monotonic()));sample()
                        finally:
                            stop.set()
                            if active:worker.join()
                        assert not errors and (not active or len(request_ms)>seconds)
                        transfer(proxy)
                        sec=samples[-1]["t"]-samples[0]["t"];a=samples[0]["usage"];b=samples[-1]["usage"]
                        assert all(b[i]>=a[i] for i in range(2,6))
                        append({"label":f"{order}-{variant}-{phase}","variant":variant,"order":order,
                                "phase":phase,"configurationSHA256":config_sha,"pid":process.pid,
                                "sourceBinarySHA256":hashlib.sha256(binary.read_bytes()).hexdigest(),
                                "declaredNodes":2500,"openToLocalFlowMs":ready_ms,"seconds":sec,"rawTickNs":tick_ns,
                                "samples":samples,"requestMs":request_ms,"errors":errors,
                                "physicalFootprintMeanMB":statistics.mean(x["usage"][0] for x in samples)/1e6,
                                "rssMeanMB":statistics.mean(x["usage"][1] for x in samples)/1e6,
                                "cpuPct":(b[2]-a[2])*tick_ns*1e-7/sec,"idleWakePerSec":(b[4]-a[4])/sec,
                                "throughputMBps":len(request_ms)*len(payload)/sec/1e6,
                                "p95Ms":qt(request_ms,.95) if request_ms else None,
                                "boundary":"core only, fixed local HTTP synthetic 2500 nodes; not normal application or TUN performance"})
                finally:
                    if process.poll() is None:
                        process.terminate()
                        try:process.wait(timeout=10)
                        except subprocess.TimeoutExpired:process.kill();process.wait(timeout=5)
                    assert process.poll() is not None
for name in ("mihomo","WeaveMac","WeaveCoreServiceHost"):
    assert subprocess.run(["pgrep","-x",name],capture_output=True).returncode==1
(out/"core-micro-terminal.json").write_text(json.dumps({"completedRows":12,"variants":["default","gc75","soft64m"],"actualOwnedProcessesRetired":True,"productionEnvironmentChanged":False})+"\n")
