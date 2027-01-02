"""Exercise a slow reader with real kernel windows on a disposable adapter."""
import ipaddress
import os
import platform
import socket
import socketserver
import struct
import sys
import threading
import time
from contextlib import ExitStack

import tunnel

BLOCK = bytes(range(251)) * 4096
BURST = BLOCK[:13_000]
UPLOAD = BLOCK[:65536]


class Sender(socketserver.BaseRequestHandler):
    def handle(self):
        s = self.request
        s.settimeout(260)
        mode = tunnel.exact(s, 1)
        if mode == b"P":
            s.sendall(BLOCK)
        elif mode == b"L":
            s.sendall(BURST)
        elif mode == b"U":
            assert tunnel.exact(s, len(UPLOAD)) == UPLOAD
        assert tunnel.exact(s, 1) == b"D"
        s.sendall(b"done")


def address(family, dns):
    kind, size = (1, 4) if family == socket.AF_INET else (28, 16)
    q = b"\x11\x22\1\0\0\1" + bytes(6) + b"\4item\4test\0" + struct.pack("!HH", kind, 1)
    with socket.socket(family, socket.SOCK_DGRAM) as s:
        s.settimeout(tunnel.LIMIT)
        s.connect((dns, 53))
        s.send(q)
        data = s.recv(512)
        assert data[:8] == b"\x11\x22\x81\x80\0\1\0\1"
        return str(ipaddress.ip_address(data[-size:]))


def check(adapter, engine, port, seconds):
    read, write, fd = adapter
    pauses = {4: threading.Event(), 6: threading.Event()}
    probes = {4: [], 6: []}

    def watch():
        data = read()
        if data:
            version = data[0] >> 4
            proto, start = (data[9], (data[0] & 15) * 4) if version == 4 else (data[6], 40)
            if proto == 6:
                dest = int.from_bytes(data[start+2:start+4], "big")
                if dest == port and data[start+14:start+16] == b"\0\0":
                    pauses[version].set()
        return data

    def send(data):
        version = data[0] >> 4
        proto, start = (data[9], 20) if version == 4 else (data[6], 40)
        if proto == 6 and int.from_bytes(data[start:start+2], "big") == port:
            length = len(data) - start - (data[start+12] >> 4)*4
            if length == 1 and pauses[version].is_set():
                probes[version].append(time.monotonic())
        return write(data)

    with tunnel.pump(engine, (watch, send, fd)), ExitStack() as stack:
        clients = []
        for family, dns in [(socket.AF_INET, tunnel.APP_V4), (socket.AF_INET6, tunnel.APP_V6)]:
            endpoint = (address(family, dns), port)
            s = stack.enter_context(socket.socket(family, socket.SOCK_STREAM))
            s.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
            s.settimeout(15)
            s.connect(endpoint)
            s.sendall(b"P")
            clients.append((s, endpoint))
        assert all(event.wait(10) for event in pauses.values()), "missing zero window"
        begin = time.monotonic()
        print("TUN_PAUSED ipv4=0 ipv6=0", flush=True)
        for _ in range(3):
            time.sleep(seconds / 3)
            for _, endpoint in clients:
                with socket.create_connection(endpoint, timeout=5) as other:
                    other.sendall(b"ND")
                    other.shutdown(socket.SHUT_WR)
                    assert tunnel.exact(other, 4) == b"done" and other.recv(1) == b""
        elapsed = time.monotonic() - begin
        for s, _ in clients:
            assert tunnel.exact(s, len(BLOCK)) == BLOCK
            s.sendall(b"D")
            s.shutdown(socket.SHUT_WR)
            assert tunnel.exact(s, 4) == b"done"
            assert s.recv(1) == b""
        for version, times in probes.items():
            assert len([t for t in times if t < begin + seconds]) >= 5, (version, times)
            print(f"TUN_RESUMED ip={version} seconds={elapsed:.1f} bytes={len(BLOCK)} "
                  f"probes={[round(t - begin, 1) for t in times]} verified=1", flush=True)
        time.sleep(0.2)


def loss(adapter, engine, port):
    read, write, fd = adapter
    dropped = {4: {}, 6: {}}
    fixed = {4: [], 6: []}
    packets = {4: 0, 6: 0}

    def send(data):
        version = data[0] >> 4
        proto, start = (data[9], 20) if version == 4 else (data[6], 40)
        if proto == 6 and int.from_bytes(data[start:start+2], "big") == port:
            length = len(data) - start - (data[start+12] >> 4)*4
            if length:
                seq = data[start+4:start+8]
                if seq in dropped[version]:
                    fixed[version].append((time.perf_counter() - dropped[version].pop(seq)) * 1000)
                else:
                    packets[version] += 1
                    if packets[version] in (1, 4, 7):
                        dropped[version][seq] = time.perf_counter()
                        return True
        return write(data)

    with tunnel.pump(engine, (read, send, fd)):
        for family, dns in [(socket.AF_INET, tunnel.APP_V4), (socket.AF_INET6, tunnel.APP_V6)]:
            endpoint = (address(family, dns), port)
            with socket.create_connection(endpoint, timeout=12) as client:
                client.sendall(b"L")
                assert tunnel.exact(client, len(BURST)) == BURST
                client.sendall(b"D")
                client.shutdown(socket.SHUT_WR)
                assert tunnel.exact(client, 4) == b"done" and client.recv(1) == b""
            v = 4 if family == socket.AF_INET else 6
            print(f"TUN_LOSS ip={v} bytes={len(BURST)} recovered_ms={[round(ms, 2) for ms in fixed[v]]} verified=1", flush=True)
            assert not dropped[v] and len(fixed[v]) == 3
        time.sleep(0.2)
    assert max(fixed[4] + fixed[6]) < 900, "waited for the one-second retransmit timer"


def upload_loss(adapter, engine, port):
    read, write, fd = adapter
    dropped = {4: {}, 6: {}}
    recovered = {4: [], 6: []}
    packets = {4: 0, 6: 0}
    sacks = {4: 0, 6: 0}
    permitted = set()

    def watch():
        data = read()
        if not data:
            return data
        v = data[0] >> 4
        proto, start = (data[9], (data[0] & 15)*4) if v == 4 else (data[6], 40)
        if proto != 6 or int.from_bytes(data[start+2:start+4], "big") != port:
            return data
        length = len(data) - start - (data[start+12] >> 4)*4
        if not length:
            return data
        seq = int.from_bytes(data[start+4:start+8], "big")
        now = time.perf_counter()
        # The client's retransmissions may have different packet boundaries.
        found = [n for n in dropped[v] if (n - seq) % (1 << 32) < length]
        for n in found:
            recovered[v].append((now - dropped[v].pop(n))*1000)
        if not found:
            packets[v] += 1
            if packets[v] in (6, 10, 14):
                dropped[v][seq] = now
                return None
        return data

    def send(data):
        v = data[0] >> 4
        proto, start = (data[9], 20) if v == 4 else (data[6], 40)
        if proto == 6 and int.from_bytes(data[start:start+2], "big") == port:
            options = data[start+20:start+(data[start+12] >> 4)*4]
            if data[start+13] & 2 and options.endswith(b"\4\2\1\1"):
                permitted.add(v)
            if options.startswith(b"\1\1\5"):
                sacks[v] += 1
        return write(data)

    with tunnel.pump(engine, (watch, send, fd)):
        for family, dns in [(socket.AF_INET, tunnel.APP_V4), (socket.AF_INET6, tunnel.APP_V6)]:
            endpoint = (address(family, dns), port)
            with socket.create_connection(endpoint, timeout=12) as client:
                client.sendall(b"U" + UPLOAD + b"D")
                client.shutdown(socket.SHUT_WR)
                assert tunnel.exact(client, 4) == b"done" and client.recv(1) == b""
            v = 4 if family == socket.AF_INET else 6
            print(f"TUN_UPLOAD_LOSS ip={v} verified={len(UPLOAD)} negotiated={int(v in permitted)} "
                  f"sacks={sacks[v]} recovered_ms={[round(t, 2) for t in recovered[v]]}", flush=True)
            assert not dropped[v] and len(recovered[v]) == 3
            assert v in permitted and sacks[v] > 0
        time.sleep(0.2)


def main(seconds=70):
    system = platform.system()
    if system != "Linux" and os.environ.get("GITHUB_ACTIONS") != "true":
        raise RuntimeError("desktop device test requires a disposable runner")
    with ExitStack() as stack:
        adapter = stack.enter_context({"Linux": tunnel.linux, "Darwin": tunnel.macos, "Windows": tunnel.windows}[system](app=True))
        dns = stack.enter_context(tunnel.fixture(socketserver.UDPServer, tunnel.Dns))
        dns.label = b"\4item"
        server = stack.enter_context(tunnel.fixture(socketserver.ThreadingTCPServer, Sender))
        engine = tunnel.Engine(f"DNS,127.0.0.1:{dns.server_address[1]},A\nDOMAIN,item.test,DIRECT\nMATCH,REJECT".encode())
        stack.callback(engine.close)
        assert engine.addresses() == 0
        engine.prepare(adapter)
        if seconds == 0:
            loss(adapter, engine, server.server_address[1])
            upload_loss(adapter, engine, server.server_address[1])
            stats = engine.stats()
            print("TUN_LOSS_STATS", stats.values(), flush=True)
            assert stats.failed == stats.overloaded == stats.active_tcp == stats.invalid == 0
            assert stats.tcp_downloaded == 2*(len(BURST) + 8)
            assert stats.tcp_uploaded == 2*(len(UPLOAD) + 4)
            return
        check(adapter, engine, server.server_address[1], seconds)
        stats = engine.stats()
        print("TUN_PAUSE_STATS", stats.values(), flush=True)
        assert stats.failed == stats.overloaded == stats.active_tcp == stats.invalid == 0
        assert stats.tcp_downloaded == 2*len(BLOCK) + 8*4
        assert stats.tcp_uploaded == 16


if __name__ == "__main__":
    main(0 if sys.argv[1:] == ["--loss"] else 70)
