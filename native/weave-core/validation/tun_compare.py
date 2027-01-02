"""Compare standalone engines using a disposable layer-3 adapter and one echo-only SOCKS fixture."""
import json
import os
import platform
import shutil
import socket
import sys
import subprocess
import tempfile
import time
from contextlib import contextmanager
from pathlib import Path

import compare
import tunnel


SYSTEM = platform.system()
FULL = os.environ.get("WEAVE_TUN_SCALE") == "512"
SUFFIX = ".exe" if SYSTEM == "Windows" else ""
BIN = Path("target/release/examples").resolve()
V4, V6 = "192.0.2.7", "2001:db8:4::7"
# Only the parent needs permission to configure routes. Neither proxy needs it.
CHILD = {}
if SYSTEM != "Windows" and os.geteuid() == 0 and "SUDO_UID" in os.environ:
    CHILD = dict(user=int(os.environ["SUDO_UID"]), group=int(os.environ["SUDO_GID"]), extra_groups=[])


def owned(path):
    if CHILD:
        os.chown(path, CHILD["user"], CHILD["group"])
    return path


def config(port, stack, name, fd, mtu=1500):
    return f"""mode: rule
ipv6: true
log-level: info
find-process-mode: off
tun:
  enable: true
  device: {name}
  stack: {stack}
  file-descriptor: {fd}
  mtu: {mtu}
  auto-route: false
  auto-redirect: false
  auto-detect-interface: false
  dns-mode: disabled
  dns-hijack: []
  inet6-address: ['fdfe:dcba:9876:1::1/112']
dns:
  enable: false
proxies:
  - {{name: lab, type: socks5, server: 127.0.0.1, port: {port}, udp: true}}
rules:
  - IP-CIDR,{V4}/32,lab,no-resolve
  - IP-CIDR6,{V6}/128,lab,no-resolve
  - MATCH,REJECT
"""


@contextmanager
def adapter():
    if SYSTEM == "Linux":
        with tunnel.linux() as (_, _, fd):
            for ip in (V4, V6):
                subprocess.run(["ip", "route", "add", ip, "dev", "weave-lab"], check=True)
                assert "dev weave-lab" in subprocess.check_output(["ip", "route", "get", ip], text=True)
            yield fd
    elif SYSTEM == "Darwin":
        with tunnel.macos([("-inet", V4), ("-inet6", V6)]) as (_, _, fd):
            yield fd
    else:
        yield 0


def powershell(script):
    return subprocess.check_output(["powershell.exe", "-NoProfile", "-NonInteractive",
                                    "-Command", "$ErrorActionPreference='Stop';" + script],
                                   text=True, timeout=45)


def windows_routes(name, weave):
    start = f"$index=(Get-NetAdapter -Name '{name}').ifIndex;"
    if weave:
        start += """
        foreach ($family in 'IPv4','IPv6') {
            Set-NetIPInterface -InterfaceIndex $index -AddressFamily $family -NlMtuBytes 1500 -DadTransmits 0 -PolicyStore ActiveStore
        }
        New-NetIPAddress -InterfaceIndex $index -IPAddress '198.18.0.1' -PrefixLength 30 -PolicyStore ActiveStore | Out-Null
        New-NetIPAddress -InterfaceIndex $index -IPAddress 'fdfe:dcba:9876:1::1' -PrefixLength 112 -PolicyStore ActiveStore | Out-Null
        """
    powershell(start + f"""
        foreach ($prefix in '{V4}/32', '{V6}/128') {{
            New-NetRoute -DestinationPrefix $prefix -InterfaceIndex $index -PolicyStore ActiveStore | Out-Null
            $routes=@(Get-NetRoute -DestinationPrefix $prefix -PolicyStore ActiveStore)
            if ($routes.Length -ne 1 -or $routes[0].InterfaceIndex -ne $index) {{throw 'Unexpected synthetic route'}}
        }}
    """)


def memory(pid):
    if SYSTEM == "Windows":
        return int(powershell(f"(Get-Process -Id {pid}).WorkingSet64")) // 1024
    return int(subprocess.check_output(["ps", "-o", "rss=", "-p", str(pid)]))


class ClientFailure(RuntimeError):
    pass


def measure(engine, tag, version, scale=False):
    verified = False
    count = 512 if FULL else 128
    mode = "full" if FULL else "scale" if scale else "measure"
    args = [BIN / ("tun_bench" + SUFFIX), mode, str(version)]
    with subprocess.Popen(args, text=True, stdin=subprocess.PIPE, stdout=subprocess.PIPE, **CHILD) as client:
        try:
            for line in client.stdout:
                if line.strip() == "TUN_SAMPLE":
                    report = FULL and scale and "engine=weave" in tag.split()
                    if report:
                        engine.stdin.write("sample\n")
                        engine.stdin.flush()
                    usage = memory(engine.pid)
                    if version == "dual":
                        print(f"TUN_UDP_SCALE_MEMORY {tag} ip=dual open_udp={count} rss_kib={usage}", flush=True)
                    elif scale:
                        print(f"TUN_SCALE_MEMORY {tag} ip={version} open_tcp={count} rss_kib={usage}", flush=True)
                        if FULL:
                            time.sleep(3)
                            if report:
                                engine.stdin.write("sample\n")
                                engine.stdin.flush()
                            print(f"TUN_IDLE_MEMORY {tag} ip={version} open_tcp={count} rss_kib={memory(engine.pid)}", flush=True)
                    else:
                        print(f"TUN_MEMORY {tag} ip={version} open_tcp=32 open_udp=8 rss_kib={usage}", flush=True)
                    break
                key, row = line.strip().split(" ", 1)
                if key == "TUN_SCALE":
                    verified = f"verified_mib={count // 8}" in row.split()
                if key == "TUN_UDP_SCALE":
                    trials = int(os.environ.get("WEAVE_UDP_SCALE_TRIALS", "1024"))
                    verified = f"verified={count+trials}" in row.split()
                if key == "TUN_UDP":
                    trials = int(os.environ.get("WEAVE_TUN_UDP_TRIALS", "512"))
                    verified = f"verified={8+trials+2048}" in row.split()
                print(f"{key} {tag} {row}", flush=True)
            else:
                raise ClientFailure(f"{tag} ip={version} mode={mode} exit={client.wait()}")
            output, _ = client.communicate("\n", timeout=30)
            if FULL and scale:
                assert output.strip() == f"TUN_RESUME ip={version} verified=512", output
                print(f"TUN_RESUME {tag} ip={version} verified=512", flush=True)
            assert client.returncode == 0 and engine.poll() is None
            return verified
        finally:
            if client.poll() is None:
                client.terminate()


def run_engine(directory, reference, weave, port, mode, index, queue=None, batch=None, shallow=None, scale_only=False):
    if (reference is not None or FULL) and batch and SYSTEM == "Darwin":
        shallow = 32
    label = "weave" if mode == "weave" else f"mihomo-{mode}"
    tag = f"round={index} engine={label}"
    if queue:
        tag += f" rx_kib={queue[0]} depth={queue[1]}"
    if batch is not None:
        tag += f" batch={batch} shallow={shallow or 0}"
    path = directory / f"{mode}-{index}"
    path.mkdir()
    owned(path)
    log = path / "engine.log"
    name = "WeaveBench" if mode == "weave" else f"Ref{mode}{index}"
    with adapter() as fd, log.open("wb") as stream:
        args = [weave, str(port), str(fd)]
        if batch:
            args.extend(["1500", str(batch)])
        if mode != "weave":
            (path / "config.yaml").write_text(config(port, mode, name, fd))
            owned(path / "config.yaml")
            args = [reference, "-d", path]
        settings = {}
        if scale_only:
            settings["WEAVE_UTUN_QUEUE"] = f"{queue[0]},{queue[1]}"
        with subprocess.Popen(args, cwd=path, text=True, stdin=subprocess.PIPE, stdout=stream,
                              stderr=stream, pass_fds=(fd,) if fd else (),
                              # The Windows runner has no IPv6 address before this isolated adapter exists.
                              env=dict(os.environ, GOGC="50", SKIP_SYSTEM_IPV6_CHECK="true", WEAVE_UTUN_SHALLOW=str(shallow or 0),
                                       HOME=str(path), **settings), **CHILD) as engine:
            try:
                marker = b"DEVICE_READY" if mode == "weave" else b"Tun adapter listening at"
                deadline = time.monotonic() + 30
                while marker not in log.read_bytes():
                    if engine.poll() is not None or time.monotonic() > deadline:
                        raise RuntimeError(f"{label} adapter failed to start")
                    time.sleep(0.05)
                if SYSTEM == "Windows":
                    windows_routes(name, mode == "weave")
                if SYSTEM == "Darwin":
                    with socket.fromfd(fd, socket.PF_SYSTEM, socket.SOCK_DGRAM, socket.SYSPROTO_CONTROL) as dev:
                        if queue and not scale_only:
                            dev.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, queue[0]*1024)
                            dev.setsockopt(socket.SYSPROTO_CONTROL, 16, queue[1])
                        pending = dev.getsockopt(socket.SYSPROTO_CONTROL, 16)
                        rxbuf = dev.getsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF)
                        print(f"UTUN_ACTIVE {tag} rxbuf={rxbuf} pending={pending}", flush=True)
                time.sleep(0.75)
                print("TUN_BEGIN", tag, "idle_kib=" + str(memory(engine.pid)), flush=True)
                losses = [] if scale_only or FULL else [f"{tag} ip={v}" for v in (4, 6) if not measure(engine, tag, v)]
                if FULL or SYSTEM == "Windows" or reference is not None or scale_only or shallow is not None:
                    for version in (4, 6):
                        assert measure(engine, tag, version, scale=True)
                        if FULL:
                            time.sleep(0.5)
                if (FULL or SYSTEM == "Windows" or reference is not None) and not measure(engine, tag, "dual"):
                    losses.append(f"{tag} ip=dual")
                if SYSTEM == "Linux" and FULL:
                    link, = json.loads(subprocess.check_output(["ip", "-s", "-j", "link", "show", "dev", "weave-lab"]))
                    stats = link["stats64"]
                    print(f"TUN_QUEUE {tag} frames={link['txqlen']} tx_dropped={stats['tx']['dropped']} "
                          f"rx_dropped={stats['rx']['dropped']}", flush=True)
                if os.environ.get("WEAVE_UDP_COUNTERS") == "1":
                    subprocess.run(["pktmon", "counters", "--type", "drop", "--drop-reason"], check=True)
                if mode == "weave":
                    engine.communicate("stop\n", timeout=10)
                    assert engine.returncode == 0
                    if FULL:
                        assert log.read_text().count("DEVICE_CAPACITY tcp=512 udp=0 ") == 4
                    if SYSTEM == "Windows" and os.environ.get("WEAVE_WINTUN_QUEUE") == "1":
                        assert b"DEVICE_WINTUN signed=0.14.1 notify=" in log.read_bytes()
                print("TUN_FINISHED", tag, flush=True)
                return losses
            finally:
                if engine.poll() is None:
                    engine.terminate()
                    engine.wait(timeout=8)
                for line in log.read_text(errors="replace").splitlines():
                    if line.startswith("DEVICE_STATS") or "Tun adapter listening" in line or "level=info" not in line:
                        print(line[:420], flush=True)


@contextmanager
def udp_counters():
    if os.environ.get("WEAVE_UDP_COUNTERS") != "1":
        yield
        return
    assert SYSTEM == "Windows" and os.environ["GITHUB_ACTIONS"] == "true"
    # Counters only. Restrict this disposable VM to our two fixture destinations.
    for name, address in (("Weave4", V4), ("Weave6", V6)):
        subprocess.run(["pktmon", "filter", "add", name, "-i", address, "-t", "UDP", "-p", "43434"], check=True)
    subprocess.run(["pktmon", "start", "--capture", "--counters-only"], check=True)
    try:
        yield
    finally:
        subprocess.run(["pktmon", "stop"], check=True)


def prepare_limits():
    import resource
    # A SOCKS UDP flow requires a control stream and a datagram socket.
    # At a 1024-fd soft limit the 509th path could not open its second fd.
    soft, hard = resource.getrlimit(resource.RLIMIT_NOFILE)
    needed = 4096 if FULL else 512
    if soft != resource.RLIM_INFINITY and soft < needed:
        resource.setrlimit(resource.RLIMIT_NOFILE, (needed, hard))
    actual, _ = resource.getrlimit(resource.RLIMIT_NOFILE)
    print(f"TUN_FDS original={soft} soft={actual} hard={hard}", flush=True)


def main(directory):
    if SYSTEM != "Linux" and os.environ.get("GITHUB_ACTIONS") != "true":
        raise RuntimeError("requires an isolated test runner")
    if SYSTEM == "Linux" and [name for _, name in socket.if_nameindex()] != ["lo"]:
        raise RuntimeError("start in a fresh network namespace")
    if SYSTEM != "Windows":
        prepare_limits()
    tune = sys.argv[1:] in (["--utun-queues"], ["--utun-batch"], ["--utun-adaptive"], ["--utun-scale"])
    if tune and SYSTEM != "Darwin":
        raise RuntimeError("utun queue comparison requires macOS")
    local_only = sys.argv[1:] == ["--wintun-queue"]
    if local_only:
        assert SYSTEM == "Windows" and os.environ["WEAVE_WINTUN_QUEUE"] == "1"
    capacity = sys.argv[1:] == ["--capacity"]
    if capacity and not FULL:
        raise RuntimeError("--capacity requires WEAVE_TUN_SCALE=512")
    reference = None if tune or local_only or capacity else Path(os.environ["WEAVE_TEST_MIHOMO"]).resolve()
    weave = BIN / ("tun_device" + SUFFIX)
    if SYSTEM == "Windows":
        tunnel.wintun(directory / "wintun.dll")
        weave = Path(shutil.copy2(weave, directory))
        if reference is not None:
            reference = Path(shutil.copy2(reference, directory))
    with subprocess.Popen([BIN / ("tun_bench" + SUFFIX), "echo"], text=True, stdout=subprocess.PIPE, **CHILD) as echo:
        try:
            ready, number = echo.stdout.readline().split()
            assert ready == "FIXTURE"
            engines = ["weave"] if capacity else ["weave", "mixed", "gvisor"]
            losses = []
            if local_only:
                losses.extend(run_engine(directory, None, weave, int(number), "weave", 1))
            elif sys.argv[1:] == ["--utun-scale"]:
                # Hold kernel receive bytes constant while varying depth and syscall batch.
                configs = [(4096, frames, batch)
                           for frames in (256, 384, 512, 1024) for batch in (16, 32, 64)]
                index = 0
                for _ in range(4):
                    for rx, frames, batch in configs:
                        index += 1
                        losses.extend(run_engine(directory, None, weave, int(number), "weave", index,
                                                 queue=(rx,frames), batch=batch, scale_only=True))
                    configs = configs[5:] + configs[:5]
            elif sys.argv[1:] == ["--utun-adaptive"]:
                shallow = [0, 16, 32, 64]
                index = 0
                for _ in range(4):
                    for count in shallow:
                        index += 1
                        losses.extend(run_engine(directory, None, weave, int(number), "weave", index,
                                                 batch=64, shallow=count))
                    shallow = shallow[1:] + shallow[:1]
            elif sys.argv[1:] == ["--utun-batch"]:
                batches = [0, 8, 16, 32, 64]
                index = 0
                for _ in range(3):
                    for batch in batches:
                        index += 1
                        losses.extend(run_engine(directory, None, weave, int(number), "weave", index, batch=batch))
                    batches = batches[2:] + batches[:2]
            elif tune:
                queues = [(512, 64), (6144, 64), (1024, 256), (2048, 512), (4096, 1024)]
                index = 0
                for _ in range(3):
                    for queue in queues:
                        index += 1
                        losses.extend(run_engine(directory, None, weave, int(number), "weave", index, queue))
                    queues = queues[2:] + queues[:2]
            else:
                for index in range(1, 4):
                    for mode in engines:
                        batch = 64 if SYSTEM == "Darwin" and mode == "weave" else None
                        # Each process gets its own adapter. A client timeout must fail
                        # the comparison without suppressing other engines' trials.
                        try:
                            losses.extend(run_engine(directory, reference, weave, int(number), mode, index, batch=batch))
                        except ClientFailure as failure:
                            print("TUN_CLIENT_FAILED", failure, flush=True)
                            losses.append(str(failure))
                    engines = engines[1:] + engines[:1]
            if losses:
                raise RuntimeError(f"Incomplete TUN measurements {losses}")
        finally:
            echo.terminate()
            echo.wait(timeout=8)


if __name__ == "__main__":
    if sys.argv[1:] == ["--android-prepare"]:
        root = Path("target/vpn-test")
        (root / "assets").mkdir(exist_ok=True)
        (root / "assets/tun-template").write_text(config("@PORT@", "@STACK@", "WeaveRef", 3, "@MTU@"))
    elif sys.argv[1:] == ["--prepare"]:
        reference_dir = Path("target/tun-reference")
        reference_dir.mkdir(exist_ok=True)
        compare.fetch(reference_dir, SYSTEM)
    else:
        with tempfile.TemporaryDirectory(dir=BIN) as root, udp_counters():
            main(owned(Path(root)))
