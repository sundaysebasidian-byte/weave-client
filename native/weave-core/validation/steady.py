"""Live adapter soak with native desktop TLS, local clients and local responders."""
import os
import socket
import socketserver
import struct
import subprocess
import sys
import tempfile
import threading
import time
from contextlib import ExitStack
from pathlib import Path

import encrypted
import tunnel
from tun_compare import SYSTEM, BIN, CHILD, memory, owned

LARGE_PER_FAMILY = 1024 if SYSTEM == "Darwin" else 0


def question(label, kind):
    name = b"".join(bytes([len(part)]) + part.encode("ascii") for part in label.split("."))
    return b"\x12\x34\x01\0\0\1\0\0\0\0\0\0" + name + struct.pack("!BHH", 0, kind, 1)


def datagram(host, port):
    family = socket.AF_INET6 if ":" in host else socket.AF_INET
    sock = socket.socket(family, socket.SOCK_DGRAM)
    sock.settimeout(tunnel.LIMIT)
    sock.connect((host, port))
    return sock


def stream(host, port):
    sock = socket.create_connection((host, port), timeout=tunnel.LIMIT)
    sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    return sock


def exchange(sock, data):
    sock.send(data)
    return sock.recv(8192)


def answer(q, data, address):
    assert data[:8] == b"\x12\x34\x81\x80\0\1\0\1" and data[12:len(q)] == q[12:]
    assert data[len(q):len(q)+6] == b"\xc0\x0c" + q[-4:]
    assert len(data) == len(q)+12+len(address) and data.endswith(address)


def secure(udp, tcp, label):
    # First query is a miss. Request the second family on the other transport.
    q = question(label, 1)
    start = time.perf_counter_ns()
    answer(q, exchange(udp, q), b"\x7f\0\0\1")
    elapsed = (time.perf_counter_ns()-start)//1000
    q = question(label, 28)
    tcp.sendall(struct.pack("!H", len(q)) + q)
    n, = struct.unpack("!H", tunnel.exact(tcp, 2))
    answer(q, tunnel.exact(tcp, n), bytes(15) + b"\1")
    return elapsed


def finish(tcp, trailer=b""):
    tcp.shutdown(socket.SHUT_WR)
    assert tunnel.exact(tcp, len(trailer)) == trailer and tcp.recv(1) == b""


class Echo(socketserver.BaseRequestHandler):
    def handle(self):
        packet, server = self.request
        server.sendto(packet, self.client_address)
        self.server.names += 1


def fragment_stats():
    for proto in ("ip", "ip6"):
        report = subprocess.run(["netstat", "-s", "-p", proto], capture_output=True, text=True)
        for line in report.stdout.splitlines():
            if any(term in line for term in ("fragment", "reassembled", "dropped (", "dropped after", "exceeded limit")):
                print(f"DEVICE_KERNEL {proto}", line.strip(), flush=True)


def drive(pid, seconds, tcp_port, udp_port):
    with ExitStack() as stack:
        channels = []
        for dns, host, kind in [(tunnel.V4, "198.18.0.4", 1), (tunnel.V6, "fdfe:dcba:9876:1::4", 28)]:
            udp = stack.enter_context(datagram(dns, 53))
            tcp = stack.enter_context(stream(dns, 53))
            q = question("item.test", kind)
            answer(q, exchange(udp, q), socket.inet_pton(udp.family, host))
            channels.append((udp, tcp, host, stack.enter_context(datagram(host, udp_port))))
        if LARGE_PER_FAMILY:
            started = time.perf_counter()
            for index in range(LARGE_PER_FAMILY):
                for family, (_, _, _, peer) in enumerate(channels):
                    data = struct.pack("!II", index, family) + bytes(range(251))*24 + bytes(121)
                    assert exchange(peer, data) == data
            print(f"DEVICE_LARGE_UDP ipv4={LARGE_PER_FAMILY} ipv6={LARGE_PER_FAMILY} bytes={len(data)}"
                  f" elapsed_ms={(time.perf_counter()-started)*1000:.2f}", flush=True)
            fragment_stats()
        persistent = stack.enter_context(stream(channels[0][2], tcp_port))
        origin = time.perf_counter()
        samples = []
        for tick in range(seconds):
            payload = struct.pack("!I", tick) + bytes(range(251))*25
            for idx, (udp, tcp, _, peer) in enumerate(channels):
                elapsed = secure(udp, tcp, f"{tick:04x}.{'doh' if idx == 0 else 'dot'}.test")
                samples.append(elapsed)
                block = payload[:6153 if (tick + idx) % 4 == 0 else 1280]
                try:
                    assert exchange(peer, block) == block
                except (OSError, AssertionError):
                    print(f"DEVICE_UDP_FAILURE round={tick+1} v={4 + idx*2} size={len(block)}", flush=True)
                    if SYSTEM == "Darwin":
                        fragment_stats()
                    raise
            persistent.sendall(payload)
            assert tunnel.exact(persistent, len(payload)) == payload
            with stream(channels[1][2], tcp_port) as client:
                client.sendall(payload)
                client.shutdown(socket.SHUT_WR)
                assert tunnel.exact(client, len(payload)+6) == payload+b"closed" and client.recv(1) == b""
            done = tick+1
            if done == 1 or done % 60 == 0 or done == seconds:
                samples.sort()
                print(f"DEVICE_TICK seconds={done} rss_kib={memory(pid)} tcp={done*2} udp={done*2}"
                      f" dns={done*4+2} miss_p50_us={samples[(len(samples)-1)//2]}"
                      f" miss_p95_us={samples[(len(samples)*95-1)//100]} miss_max_us={samples[-1]}", flush=True)
                samples.clear()
            time.sleep(max(0, origin+done-time.perf_counter()))
        finish(persistent, b"closed")
        for _, tcp, _, _ in channels:
            finish(tcp)
        elapsed = time.perf_counter()-origin
        assert elapsed >= seconds
        print(f"DEVICE_LOAD_ELAPSED seconds={elapsed:.3f}", flush=True)


def main(root):
    seconds = int(os.environ["WEAVE_DEVICE_SECONDS"])
    assert 1 <= seconds <= 17280
    if SYSTEM != "Linux" and os.environ.get("GITHUB_ACTIONS") != "true":
        raise RuntimeError("only ephemeral desktop runners may configure an adapter")
    with ExitStack() as stack:
        options = dict(CHILD)
        env = dict(os.environ, WEAVE_TEST_CA=str(root/"lab.der"))
        if SYSTEM == "Windows":
            tunnel.wintun(BIN / "wintun.dll")
            fd = 0
        else:
            _, _, fd = stack.enter_context(tunnel.linux() if SYSTEM == "Linux" else tunnel.macos())
            options["pass_fds"] = (fd,)
        dns = stack.enter_context(tunnel.fixture(socketserver.UDPServer, tunnel.Dns))
        dns.label = b"\x04item"
        tcp = stack.enter_context(tunnel.fixture(socketserver.ThreadingTCPServer, tunnel.Tcp))
        udp = stack.enter_context(tunnel.fixture(socketserver.UDPServer, Echo))
        server = stack.enter_context(encrypted.Server(root))
        thread = threading.Thread(target=server.serve_forever, args=(0.05,), daemon=True)
        thread.start()
        stack.callback(thread.join)
        stack.callback(server.shutdown)
        port = server.server_port
        if SYSTEM == "Darwin":
            env["DYLD_LIBRARY_PATH"] = str(BIN)
            command = ["target/probe", str(port), str(root/"lab.der")]
        elif SYSTEM == "Windows":
            command = encrypted.windows_provider(port)
        else:
            command = [sys.executable, __file__, "--linux-provider", str(port), str(root/"lab.ca")]
        env.update(WEAVE_TEST_TUN=str(fd), WEAVE_PLAIN_PORT=str(dns.server_address[1]),
                   WEAVE_EXPECT_DATAGRAMS=str((seconds + LARGE_PER_FAMILY) * 2))
        log = root / "device.log"
        with log.open("wb") as output, subprocess.Popen(
            command, env=env, stdin=subprocess.PIPE, stdout=output, stderr=output, **options
        ) as engine:
            try:
                limit = time.monotonic()+45
                while b"DEVICE_READY" not in log.read_bytes():
                    assert engine.poll() is None and time.monotonic() < limit, "adapter not ready"
                    time.sleep(0.05)
                if SYSTEM == "Windows":
                    tunnel.windows_addresses("WeaveBench")
                time.sleep(0.75)
                if SYSTEM == "Darwin":
                    fragment_stats()
                drive(engine.pid, seconds, tcp.server_address[1], udp.server_address[1])
                time.sleep(0.2)
                assert engine.poll() is None
            finally:
                if engine.poll() is None:
                    # Ask the pump for its final counters even on a failed exchange.
                    try:
                        engine.communicate(b"stop\n", timeout=15)
                    except subprocess.TimeoutExpired:
                        engine.terminate()
                        engine.wait(timeout=15)
                        raise
                print(log.read_text(errors="replace")[-3000:], flush=True)
                print("DEVICE_SERVER", dict(server.counts), "plain", dns.names, "udp_echo", udp.names, flush=True)
            assert engine.returncode == 0
        assert server.counts == {"authenticated": 2, "DoH1": seconds, "DoH28": seconds,
                                 "DoT1": seconds, "DoT28": seconds}
        assert dns.names >= 1 and udp.names == (seconds + LARGE_PER_FAMILY) * 2
    print(f"DEVICE_LOAD_OK platform={SYSTEM} seconds={seconds} authenticated=2 messages={4*seconds}", flush=True)


if __name__ == "__main__":
    if sys.argv[1:2] == ["--linux-provider"]:
        encrypted.linux(int(sys.argv[2]), Path(sys.argv[3]))
    else:
        with tempfile.TemporaryDirectory(dir=BIN) as temp:
            main(owned(Path(temp)))
