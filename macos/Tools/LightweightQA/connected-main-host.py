#!/usr/bin/env python3
"""Prospective hosted connected main-process comparison (inert until admitted).
A task-owned loopback-only HTTP relay answers exactly one documentation address.
No TUN, service installation, sudo, external relay or real subscription.
Product-owned local proxy mode is the already-tested hosted flow; typed and raw
network-state restoration are required after each owned app retires.
"""
import ctypes
import hashlib
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time

from journey import DOMAIN, CLEANUP_FIELDS, check, command, idle_product, native_pass, privacy_preflight, scalar

spec=importlib.util.spec_from_file_location("offline_main_host",Path(__file__).with_name("main-host.py"))
offline=importlib.util.module_from_spec(spec)
spec.loader.exec_module(offline)
TARGET="203.0.113.77:18531"
TARGET_CIDR="203.0.113.77/32"
MARKER=b"weave-main-host-controlled\n"
PAYLOAD=bytes(range(256))*64
PAYLOAD_SHA=hashlib.sha256(PAYLOAD).hexdigest()
FIXTURE_ID="20000000-0000-4000-8000-000000000001"

# The signed baseline restores endpoints only from nonempty server/port
# snapshots. Refuse empty or absent dormant fields rather than seed them.
PROXY_FIELDS = frozenset(("HTTPEnable","HTTPProxy","HTTPPort",
    "HTTPSEnable","HTTPSProxy","HTTPSPort","SOCKSEnable","SOCKSProxy","SOCKSPort",
    "ProxyAutoConfigEnable","ProxyAutoConfigURLString","ProxyAutoDiscoveryEnable",
    "ExceptionsList","ExcludeSimpleHostnames","HTTPProxyAuthenticated",
    "HTTPSProxyAuthenticated","SOCKSProxyAuthenticated"))

def nonempty_snapshot_text(value):
    if type(value) is str:
        return bool(value)
    return (type(value) is dict and set(value)=={"sha256","characters"} and
            type(value["characters"]) is int and value["characters"]>0 and
            type(value["sha256"]) is str and re.fullmatch(r"[0-9a-f]{64}",value["sha256"]) is not None)

def initial_proxy_reversible(typed):
    """Conservative all-enabled-services check; no system settings writes."""
    services=typed.get("services")
    if type(services) is not list or any(type(r) is not dict or type(r.get("enabled")) is not bool for r in services):
        return False
    enabled=[r for r in services if r["enabled"]]
    if not enabled:
        return False
    for r in enabled:
        if not all(r.get(k) is True for k in ("proxyProtocolPresent","proxyProtocolEnabled","proxyConfigPresent")):
            return False
        values=r.get("proxies")
        if type(values) is not dict:
            return False
        for kind in ("HTTP","HTTPS","SOCKS"):
            if (type(values.get(kind+"Enable")) is not int or values[kind+"Enable"]!=0 or
                values.get(kind+"Proxy") not in ("127.0.0.1","localhost","::1") or
                type(values.get(kind+"Port")) is not int or not 1<=values[kind+"Port"]<=65535):
                return False
        for k in ("ProxyAutoConfigEnable","ProxyAutoDiscoveryEnable"):
            if type(values.get(k)) is not int or values[k]!=0:
                return False
        # No configured PAC may be transiently enabled by the old client's
        # restore command. Missing URL denotes no stored URL; unknown/hashed
        # or nonempty values fail the explicit preflight.
        if values.get("ProxyAutoConfigURLString","")!="":
            return False
        for k in ("HTTPProxyAuthenticated","HTTPSProxyAuthenticated","SOCKSProxyAuthenticated"):
            if k in values and (type(values[k]) is not int or values[k]!=0):
                return False
        # A known nonempty list has a defined inverse in the existing product.
        # An omitted/empty list may be normalized on write: refuse this fixture.
        exceptions=values.get("ExceptionsList")
        if type(exceptions) is not list or not exceptions or not all(nonempty_snapshot_text(x) for x in exceptions):
            return False
    return True

def changed_keys(before,after):
    return {k for k in before.keys() | after.keys() if k not in before or k not in after or before[k]!=after[k]}

def network_delta(before,after):
    """Categorical diff only: no endpoint values, service IDs or DNS."""
    b,a=before["typed"],after["typed"]
    old={r["id"]:r for r in b["services"]}
    new={r["id"]:r for r in a["services"]}
    proxy_keys=set()
    other_proxy=0; dns=0; protocol=0
    for key in old.keys() & new.keys():
        x,y=old[key],new[key]
        diff=changed_keys(x["proxies"],y["proxies"])
        proxy_keys.update(diff & PROXY_FIELDS)
        other_proxy+=len(diff-PROXY_FIELDS)
        dns+=int(x.get("dns")!=y.get("dns"))
        protocol+=len(changed_keys({k:v for k,v in x.items() if k not in ("id","dns","proxies")},
                                   {k:v for k,v in y.items() if k not in ("id","dns","proxies")}))
    dynamic=changed_keys(b["dynamicProxies"],a["dynamicProxies"])
    return {"rawEqual":before["rawSHA"]==after["rawSHA"],
            "typedEqual":b==a,"routeEqual":b["routeInterface"]==a["routeInterface"],
            "serviceRosterEqual":old.keys()==new.keys(),
            "dynamicChangedKnownFields":sorted(dynamic & PROXY_FIELDS),
            "dynamicOtherFieldCount":len(dynamic-PROXY_FIELDS),
            "serviceProxyChangedKnownFields":sorted(proxy_keys),
            "serviceProxyOtherFieldCount":other_proxy,"changedDNSServiceCount":dns,
            "changedServiceProtocolFieldCount":protocol}

def wait_network_exact(baseline,readback,*,clock=time.monotonic,sleep=time.sleep):
    # Require two consecutive exact full typed AND raw snapshots. No ignored
    # difference, field normalization, privilege or network setting write.
    start=clock();deadline=start+7
    attempts=0;consecutive=0;last=None;unavailable=0
    while attempts<8 and clock()<=deadline:
        attempts+=1
        try:
            row=readback()
            last=network_delta(baseline,row)
            consecutive=consecutive+1 if row==baseline else 0
            if consecutive==2:
                return {"typedAndRawExact":True,"attempts":attempts,"unavailableReads":unavailable,
                        "durationMs":round((clock()-start)*1000,3),"delta":last}
        except (RuntimeError,OSError,ValueError,KeyError,TypeError,AttributeError,subprocess.TimeoutExpired):
            unavailable+=1;consecutive=0
        if attempts<8 and clock()<deadline:
            sleep(min(.3,max(0,deadline-clock())))
    return {"typedAndRawExact":False,"attempts":attempts,"unavailableReads":unavailable,
            "durationMs":round((clock()-start)*1000,3),"delta":last}

def retire_connected_fixture(j):
    """Commit safety only after every owned cleanup and final full readback."""
    try:
        j.retire()
        if set(j.cleanup)!=set(CLEANUP_FIELDS) or not all(v is True for v in j.cleanup.values()):
            return False,"cleanup-incomplete"
        if j.network_baseline is None:
            return (False,"cleanup-network-baseline-missing") if j.connection_attempted else (True,None)
        if j.network_readback()!=j.network_baseline:
            return False,"cleanup-network-mismatch"
        return True,None
    except Exception as exc:
        j.report_failure("cleanup-hold",exc)
        return False,"cleanup-hold"

def may_fallback_offline(reversibility_hold,attempted,safe,error):
    return reversibility_hold is True and attempted is False and safe is True and error is not None

def bounded_headers(stream):
    for _ in range(32):
        line=stream.readline(2049)
        if not line or len(line)>2048:
            raise ValueError("invalid fixture HTTP header")
        if line in (b"\r\n",b"\n"):
            return
    raise ValueError("too many fixture HTTP headers")

def relay_exchange(rfile,wfile,accepted):
    """No upstream connection capability; a single exact target and payload."""
    first=rfile.readline(256).split()
    if len(first)!=3 or first[0]!=b"CONNECT" or first[1]!=TARGET.encode() or first[2] not in (b"HTTP/1.0",b"HTTP/1.1"):
        wfile.write(b"HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n")
        wfile.flush()
        return
    bounded_headers(rfile)
    wfile.write(b"HTTP/1.1 200 OK\r\n\r\n")
    wfile.flush()
    if rfile.readline(len(MARKER)+1)!=MARKER:
        return
    accepted()
    wfile.write(PAYLOAD)
    wfile.flush()

class Handler(socketserver.StreamRequestHandler):
    def handle(self):
        self.connection.settimeout(4)
        try: relay_exchange(self.rfile,self.wfile,self.server.record)
        except (OSError,ValueError): return

class LocalRelay(socketserver.ThreadingTCPServer):
    # Each owned handler has a four-second socket timeout. Join workers
    # on server_close so cleanup cannot certify a lingering socket.
    daemon_threads=False
    block_on_close=True
    allow_reuse_address=False
    def __init__(self):
        self.lock=threading.Lock();self.accepted=0
        super().__init__(("127.0.0.1",0),Handler)
        self.thread=threading.Thread(target=self.serve_forever,daemon=True)
        self.thread.start()
    def record(self):
        with self.lock:self.accepted+=1
    def count(self):
        with self.lock:return self.accepted
    @property
    def port(self):return self.server_address[1]
    def retire(self):
        self.shutdown(); self.server_close(); self.thread.join(timeout=5)
        check(not self.thread.is_alive(),"owned local relay retirement incomplete")

def controlled_transit(port, relay):
    check(type(port) is int and 1024<=port<=65535,"invalid actual local proxy port")
    before=relay.count()
    with socket.create_connection(("127.0.0.1",port),timeout=4) as link:
        link.settimeout(4)
        with link.makefile("rb") as stream:
            link.sendall(f"CONNECT {TARGET} HTTP/1.1\r\nHost: {TARGET}\r\n\r\n".encode())
            reply=stream.readline(256).split()
            check(len(reply)>=2 and reply[0].startswith(b"HTTP/") and reply[1]==b"200",
                  "actual product proxy did not establish controlled transit")
            bounded_headers(stream)
            link.sendall(MARKER)
            received=stream.read(len(PAYLOAD))
    check(received==PAYLOAD and relay.count()==before+1,"actual owned local relay transit did not match")
    return {"bytes":len(received),"sha256":PAYLOAD_SHA,"relayAccepted":1}

def product_pids(name):
    result=command(["pgrep","-x",name],allow_error=True)
    check(result.returncode in (0,1),"process census unavailable")
    values=result.stdout.decode().split()
    check(all(x.isdecimal() and int(x)>1 for x in values),"invalid process census")
    return [int(x) for x in values]

def process_path(pid):
    lib=ctypes.CDLL("libproc.dylib")
    method=lib.proc_pidpath
    method.argtypes=(ctypes.c_int,ctypes.c_void_p,ctypes.c_uint32)
    method.restype=ctypes.c_int
    data=ctypes.create_string_buffer(4096)
    check(method(pid,data,len(data))>0,"owned core executable path unavailable")
    return Path(os.fsdecode(data.value)).resolve()

def actual_proxy_port():
    raw=scalar(["scutil","--proxy"])
    port=re.search(r"(?m)^\s*HTTPPort\s*:\s*(\d+)\s*$",raw)
    check(re.search(r"(?m)^\s*HTTPEnable\s*:\s*1\s*$",raw)
          and re.search(r"(?m)^\s*HTTPProxy\s*:\s*127\.0\.0\.1\s*$",raw) and port is not None,
          "product local-only HTTP proxy not observed")
    port=int(port.group(1))
    check(1024<=port<=65535,"invalid product proxy port")
    return port

def fixture_routing(owned_port):
    check(type(owned_port) is int and 1024<=owned_port<=65535,"invalid owned fixture DNS port")
    # Exact source model permits reject exits. All traffic other than the
    # reserved fixture CIDR is rejected, not forwarded by the synthetic relay.
    def rule(i,kind,value,exit):
        return {"id":f"20000000-0000-4000-9000-{i:012d}","kind":kind,
                "value":value,"exit":{exit:{}},"enabled":True}
    return {"mode":"rule","cnDirect":False,"ipv6":False,
            "dns":"custom","customDNS":f"tls://127.0.0.1:{owned_port}",
            "rules":[rule(1,"cidr",TARGET_CIDR,"main"),rule(2,"network","tcp","reject"),
                     rule(3,"network","udp","reject")],"apps":[]}

def write_data(key,value):
    data=json.dumps(value,sort_keys=True,separators=(",",":")).encode()
    command(["defaults","write",DOMAIN,key,"-data",data.hex()])

class ConnectedJourney(offline.HostJourney):
    def __init__(self,old,trial,out,work,relay):
        super().__init__(old,trial,out,work)
        self.relay=relay
        self.network_baseline=None
        self.reversibility_hold=False
        self.connection_attempted=False

    def save(self):
        (self.out/"journey.json").write_text(json.dumps({"schema":1,
            "fixture":"owned-loopback-connected-150-node-main-process-only","rows":self.rows,
            "memory":self.memory,"cleanup":self.cleanup},indent=2,sort_keys=True)+"\n")

    def seed(self,mode="full"):
        check(mode=="full","connected fixture seed does not replace ordinary empty-vault tests")
        super().seed("host-connected:"+str(self.relay.port))

    def network_readback(self):
        typed=json.loads(command([self.network_probe],timeout=10).stdout.decode())
        check(type(typed) is dict and "dynamicProxies" in typed and "services" in typed
              and type(typed.get("routeInterface")) is str,"typed network baseline unavailable")
        raw=hashlib.sha256(command(["scutil","--proxy"]).stdout).hexdigest()
        return {"typed":typed,"rawSHA":raw}

    def setup(self):
        check("WEAVE_MIHOMO_PATH" not in os.environ,"external core override refused")
        super().setup()
        self.network_probe=self.work/"connected-network-state"
        command(["swiftc",Path(__file__).with_name("connected-network-state.swift"),"-o",self.network_probe],timeout=45)
        self.network_baseline=self.network_readback()
        check(self.network_baseline["rawSHA"]==self.proxy,"network changed during isolated fixture setup")
        dynamic=self.network_baseline["typed"]["dynamicProxies"]
        check(type(dynamic) is dict and not any(dynamic.get(k) for k in ("HTTPEnable","HTTPSEnable","SOCKSEnable","ProxyAutoConfigEnable","ProxyAutoDiscoveryEnable")) and
              not self.network_baseline["typed"]["routeInterface"].startswith("utun"),
              "preexisting system proxy or TUN route; refuse connected fixture")
        if not initial_proxy_reversible(self.network_baseline["typed"]):
            self.reversibility_hold=True
            self.event("network-restoration-preflight",reversible=False,
                       reason="original dormant proxy fields not provably reversible")
            raise RuntimeError("initial network restoration not provably reversible")
        check(self.network_readback()==self.network_baseline,"initial network baseline not stable")
        self.event("network-restoration-preflight",reversible=True)
        # Product-owned preferences only after Journey established its exact
        # prior state and fixture ownership; restored by Journey.retire.
        write_data("weave.macos.routing.v1",fixture_routing(self.relay.port))
        write_data("weave.macos.connection-selection.v1",
                   {"subscriptionID":FIXTURE_ID,"nodeNames":{FIXTURE_ID:"Node 1"}})
        command(["defaults","write",DOMAIN,"weave.macos.connect-at-launch","-bool","true"])
        command(["defaults","write",DOMAIN,"weave.macos.tun-enabled","-bool","false"])

    def owned_resource_scope(self):
        check(product_pids("WeaveMac")==[self.pid] and not product_pids("WeaveCoreServiceHost"),
              "unexpected own app or TUN host process")
        cores=product_pids("mihomo")
        check(len(cores)==1,"owned local proxy core must exist exactly once")
        core=cores[0]
        check(int(scalar(["ps","-o","ppid=","-p",str(core)]))==self.pid,
              "local proxy core is not the exact main app child")
        expected={(self.current/"Contents/MacOS/mihomo").resolve(),
                  (self.current/"Contents/Resources/mihomo").resolve()}
        check(process_path(core) in expected,"local proxy core not from the exact signed app")
        return {"coreAndHostCount":1,"corePID":core,"proxyPort":actual_proxy_port()}

    def proof(self):
        before=self.owned_resource_scope()
        row=controlled_transit(before["proxyPort"],self.relay)
        check(before==self.owned_resource_scope(),"owned connection changed during local transit")
        return row

    def launch(self,app,stage,*,cold=False,cg_only=False):
        self.connection_attempted=True
        super().launch(app,stage,cold=cold,cg_only=cg_only)
        deadline=time.monotonic()+45
        while time.monotonic()<deadline:
            try:
                proof=self.proof()
                self.event("actual-connected-local-proof",armStage=stage,mainPID=self.pid,
                           **self.owned_resource_scope(),**proof)
                return
            except (RuntimeError,OSError,ValueError):
                time.sleep(.25)
        raise RuntimeError("actual connected local-only product path not established")

    def sample(self,stage):
        # Visible Home must actually show connected and have a real stop action.
        # Hidden/cold samples instead use the inherited native window census.
        if stage.endswith(("ordinary-home","post-tour-home","retired-home","reopened-home")):
            row=self.native("host-connected-home",self.current,self.pid,allowed_failure=True)
            self.event("connected-home-witness",resourceStage=stage,nativeExit=row.get("nativeExit"),
                       headlineMatches=row.get("connectedHeadlineMatches"),stopMatches=row.get("disconnectActionMatches"))
            check(native_pass(row) and row.get("pid")==self.pid and
                  type(row.get("connectedHeadlineMatches")) is int and row["connectedHeadlineMatches"]>0 and
                  type(row.get("disconnectActionMatches")) is int and row["disconnectActionMatches"]==1,"actual connected Home state missing")
        proof=self.proof()
        super().sample(stage)
        after=self.proof()
        check(proof==after,"controlled actual transit changed")
        self.event("connected-resource-transit",resourceStage=stage,**proof)

    def restoration(self,stage):
        if self.network_baseline is None:
            check(not self.connection_attempted,"network baseline lost after connection attempt")
            return True
        result=wait_network_exact(self.network_baseline,self.network_readback)
        self.event("connected-product-network-restoration",armStage=stage,**result)
        return result["typedAndRawExact"]

    def quit(self,stage,*,cleanup=False):
        super().quit(stage,cleanup=cleanup)
        same=self.restoration(stage)
        # The next normal arm may not proceed when network differs. During
        # failure retirement, super proved app gone; let independent owned
        # keychain/preferences retire, and preserve the support/journal until
        # the separate full network gate admits its deletion.
        if not cleanup:
            check(same,"product local proxy did not restore the exact prior network state")

    def before_retire_files(self):
        check(self.restoration("before-fixture-file-retirement"),
              "network restoration not established; preserve owned recovery journal")


def main():
    privacy_preflight()
    check(len(sys.argv)==3,"usage: connected-main-host.py candidate.app evidence")
    runner=Path(os.environ["RUNNER_TEMP"]).resolve()
    trial,out=[Path(x).resolve() for x in sys.argv[1:]]
    check(trial.parent.parent==runner/"weave-trial" and trial.name=="Weave.app" and
          trial.parent.name.startswith("package.") and out==runner/"weave-launch"/"main-host-connected",
          "not exact connected comparison paths")
    idle_product()
    out.mkdir(exist_ok=False,parents=True)
    baseline=runner/"weave-main-host-baseline"
    check(not baseline.exists() and not baseline.is_symlink(),"baseline fixture path already exists")
    baseline.mkdir(mode=0o700)
    os.environ["WEAVE_MAIN_HOST_COMPARISON"]="1"
    os.environ["WEAVE_MAIN_HOST_CONNECTED_COMPARISON"]="1"
    relay=None;j=None;work=None;error=None;safe=False
    try:
        old=offline.prepare_old(baseline)
        relay=LocalRelay()
        work=Path(tempfile.mkdtemp(prefix="weave-connected-host.",dir=runner))
        j=ConnectedJourney(old,trial,out,work,relay)
        j.setup()
        j.run()
    except Exception as exc:
        error=type(exc).__name__
        if j is not None:
            j.event("connected-observation-hold",reason=str(exc) if type(exc) is RuntimeError else error)
            j.report_failure("journey-hold",exc)
    finally:
        if j is not None:
            safe,cleanup_error=retire_connected_fixture(j)
            error=error or cleanup_error
            j.save()
        else:
            idle_product();safe=True
        try:
            if relay is not None:relay.retire()
        except (OSError,RuntimeError):
            safe=False;error=error or "relay-cleanup-hold"
        attempted=bool(j is not None and j.connection_attempted)
        fallback=may_fallback_offline(bool(j is not None and j.reversibility_hold),attempted,safe,error)
        (out/"terminal.json").write_text(json.dumps({"actualConnectedComparisonComplete":error is None and safe,
            "fixtureCleanupExact":safe,"error":error,"appOnly":True,"coreMemoryIncluded":False,
            "noExternalRelay":True,"proxyMode":"local-only synthetic fixture",
            "connectionAttempted":attempted,"offlineFallbackEligible":fallback},sort_keys=True)+"\n")
        if safe:
            if work is not None:shutil.rmtree(work)
            if baseline.exists():shutil.rmtree(baseline)
    return 0 if error is None and safe else 2

if __name__=="__main__":
    try:sys.exit(main())
    except (RuntimeError,ValueError,OSError,subprocess.TimeoutExpired):
        print("HOLD: exact connected fixture preflight or retirement unavailable",file=sys.stderr)
        sys.exit(2)
