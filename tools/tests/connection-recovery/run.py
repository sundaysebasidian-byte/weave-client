#!/usr/bin/env python3
"""Breaks a running connection in many ways and measures how long apps are without network.

Needs an emulator with root, the device-test build of this checkout and its test APK installed
(./gradlew assembleDebug assembleDebugAndroidTest -PweaveDeviceTest=true), Go, openssl and a mihomo
binary for this computer. Uses made-up nodes on this computer only.

  MIHOMO=/path/to/mihomo python3 tools/tests/connection-recovery/run.py emulator-5554 [scenario ...]
"""
import os, pathlib, shutil, socketserver, subprocess, sys, tempfile, threading, time

HERE = pathlib.Path(__file__).resolve().parent
SERIAL = sys.argv[1] if len(sys.argv) > 1 else ""
if not SERIAL.startswith("emulator-"):
    sys.exit("Only for an emulator.\n" + __doc__)
APP = "io.weave.client.next.acceptance"
SERVICE = f"{APP}/io.weave.client.core.vpn.WeaveVpnService"
JOB = 4111
work = pathlib.Path(tempfile.mkdtemp(prefix="weave-recovery-"))
nodes = {}


def adb(*args, check=False):
    return subprocess.run(["adb", "-s", SERIAL, *args], capture_output=True, text=True, check=check).stdout.strip()


def shell(command):
    return adb("shell", command.replace("$P", APP))


def node(name, up):
    """The nodes a and b each serve Shadowsocks and Hysteria2."""
    if up:
        environment = {k: v for k, v in os.environ.items() if not k.upper().endswith("_PROXY")}
        environment["SAFE_PATHS"] = str(work)
        with open(work / f"{name}.log", "a") as log:
            nodes[name] = subprocess.Popen([os.environ["MIHOMO"], "-d", str(work / name)], stdout=log, stderr=log, env=environment)
    elif name in nodes:
        nodes.pop(name).kill()


def prepare():
    subprocess.run(["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes", "-days", "2",
                    "-subj", "/CN=node.test", "-keyout", work / "k.pem", "-out", work / "c.pem"], check=True, capture_output=True)
    for offset, name in enumerate("ab"):
        (work / name).mkdir()
        (work / name / "config.yaml").write_text(f"""mode: direct
log-level: warning
dns: {{enable: true, listen: '', use-hosts: true, nameserver: [system]}}
hosts: {{probe.weave-fixture.net: 127.0.0.1}}
listeners:
- {{name: ss, type: shadowsocks, listen: 127.0.0.1, port: {18388 + offset}, cipher: aes-128-gcm, password: fixture}}
- {{name: hy, type: hysteria2, listen: 127.0.0.1, port: {18443 + offset}, users: {{u: fixture}}, certificate: {work}/c.pem, private-key: {work}/k.pem}}
""")
        node(name, True)

    class Pong(socketserver.StreamRequestHandler):
        def handle(self):
            try:
                while self.rfile.readline():
                    self.wfile.write(b"pong\n")
            except OSError:
                pass

    class Server(socketserver.ThreadingTCPServer):
        allow_reuse_address = daemon_threads = True

    threading.Thread(target=Server(("127.0.0.1", 18080), Pong).serve_forever, daemon=True).start()
    arch = {"arm64-v8a": "arm64", "x86_64": "amd64"}[shell("getprop ro.product.cpu.abi")]
    subprocess.run(["go", "build", "-o", work / "probe", "."], cwd=HERE / "probe", check=True,
                   env={**os.environ, "GOOS": "linux", "GOARCH": arch, "CGO_ENABLED": "0"})
    adb("push", str(work / "probe"), "/data/local/tmp/weave-probe", check=True)
    shell("chmod 755 /data/local/tmp/weave-probe; appops set $P ACTIVATE_VPN allow; pm grant $P android.permission.POST_NOTIFICATIONS")


def connect(exit_node):
    shell("am force-stop $P")
    out = shell(f"am instrument -w -e recoveryExit {exit_node} -e class io.weave.client.recovery.RecoveryFixture $P.test/androidx.test.runner.AndroidJUnitRunner")
    if "OK (1 test)" not in out:
        sys.exit("The fixture could not be installed:\n" + out)
    open_app()
    shell(f"su 0 am start-foreground-service -n {SERVICE} -a io.weave.client.action.START")
    for _ in range(40):
        if "172.19.0.1" in shell("ip -4 addr"):
            break
        time.sleep(0.5)
    time.sleep(6 if exit_node == "auto" else 3)


def open_app():
    shell("monkey -p $P -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1")
    time.sleep(1.5)


KILL_VPN = "su 0 kill -9 $(pidof $P:vpn)"
CRASH_VPN = "su 0 kill -ABRT $(pidof $P:vpn)"
FILTER = "for t in iptables ip6tables; do su 0 $t %s INPUT -i tun0 -j DROP; done"

# name: (node, seconds, longest acceptable outage, [(second, action)])
SCENARIOS = {
    "wifi-to-mobile-and-back": ("ss-a", 30, 3, [(4, "svc wifi disable"), (16, "svc wifi enable")]),
    "wifi-to-mobile-quic": ("hy-a", 30, 6, [(4, "svc wifi disable"), (16, "svc wifi enable")]),
    "offline": ("ss-a", 45, 27, [(3, "cmd connectivity airplane-mode enable"), (25, "cmd connectivity airplane-mode disable")]),
    "quic-node-restarts": ("hy-a", 25, 9, [(4, lambda: (node("a", False), time.sleep(1), node("a", True)))]),
    "auto-group-loses-nodes": ("auto", 50, 12, [
        (4, lambda: node("a", False)), (18, lambda: node("a", True)), (28, lambda: node("b", False)), (45, lambda: node("b", True))]),
    "process-killed": ("ss-a", 25, 10, [(3, KILL_VPN)]),
    "crashes-repeatedly": ("ss-a", 55, 10, [(3, CRASH_VPN), (18, CRASH_VPN), (33, CRASH_VPN)]),
    "whole-app-dies": ("ss-a", 30, 12, [
        (3, "su 0 kill -9 $(pidof $P); " + CRASH_VPN), (7, f"su 0 cmd jobscheduler run -f $P {JOB}")]),
    "tunnel-stops-answering": ("ss-a", 45, 36, [(3, FILTER % "-I"), (43, FILTER % "-D")]),
    "deep-sleep": ("hy-a", 35, 3, [
        (3, "input keyevent 223; dumpsys battery unplug; dumpsys deviceidle force-idle"),
        (25, "dumpsys deviceidle unforce; dumpsys battery reset; input keyevent 224")]),
}


def measure(name):
    exit_node, seconds, limit, actions = SCENARIOS[name]
    connect(exit_node)
    start = time.time()

    def act():
        for at, action in actions:
            time.sleep(max(0.0, at - (time.time() - start)))
            action() if callable(action) else shell(action)

    worker = threading.Thread(target=act)
    worker.start()
    lines = shell(f"/data/local/tmp/weave-probe -a probe.weave-fixture.net:18080 -d {seconds}s").splitlines()
    worker.join()
    result = lines[-1]
    worst = float(result.split("worst=")[1].split("s")[0])
    passed = "end=ok" in result and worst <= limit
    print(f"{'ok  ' if passed else 'FAIL'} {name}: {worst:.1f} s without network, limit {limit} s", flush=True)
    if not passed:
        print("\n".join("     " + line for line in lines), flush=True)
    return passed


try:
    prepare()
    chosen = sys.argv[2:] or list(SCENARIOS)
    failed = [name for name in chosen if not measure(name)]
finally:
    for name in list(nodes):
        node(name, False)
    shell("am force-stop $P; rm -f /data/local/tmp/weave-probe")
    shutil.rmtree(work, ignore_errors=True)
sys.exit(1 if failed else 0)
