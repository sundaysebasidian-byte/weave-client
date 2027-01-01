#!/usr/bin/env python3
"""Strictly isolated local integration acceptance, never a production configuration.

All application-side communication is with generated 127.0.0.1 fixtures in a
network-none container. This script refuses other interfaces or root execution.
"""
from contextlib import contextmanager
import http.client
import http.server
import os
from pathlib import Path
import platform
import socket
import subprocess
import tempfile
import threading
import time

BINARY = Path("/fixture/mihomo")
PAYLOAD = b"weave-local-synthetic-response"
HOST = "127.0.0.1"
REQUEST_PATH = "/weave-local-fixture"
EXPECTED_VERSION = "v1.19.35"

def verify_isolation():
    if os.geteuid() == 0:
        raise RuntimeError("Fixture must run as a normal test user.")
    interfaces = sorted(os.listdir("/sys/class/net"))
    if interfaces != ["lo"]:
        raise RuntimeError("Fixture requires a network-none namespace with only loopback.")
    routes = Path("/proc/net/route").read_text().splitlines()
    if any(line.split()[0] != "lo" for line in routes[1:] if line.split()):
        raise RuntimeError("Unexpected non-loopback route.")
    if platform.machine() not in ("x86_64", "aarch64"):
        raise RuntimeError("Unexpected architecture.")
    print("WEAVE_CORE_ISOLATION_OK nonroot loopback-only", flush=True)

class Origin(http.server.BaseHTTPRequestHandler):
    received = 0
    def do_GET(self):
        if self.path != REQUEST_PATH:
            self.send_error(404)
            return
        type(self).received += 1
        self.send_response(200)
        self.send_header("Content-Type", "text/plain")
        self.send_header("Content-Length", str(len(PAYLOAD)))
        self.end_headers()
        self.wfile.write(PAYLOAD)
    def log_message(self, *args):
        pass

def reserve_port():
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind((HOST, 0))
        return sock.getsockname()[1]

def synthetic_config(port):
    # No remote source, DNS service, system changes, TUN or LAN listener.
    # The network namespace independently prevents any external connectivity.
    return f"""mixed-port: {port}
allow-lan: false
bind-address: 127.0.0.1
mode: direct
log-level: error
ipv6: false
tun:
  enable: false
dns:
  enable: false
"""

def fixture_environment(home):
    return {"HOME": str(home), "PATH": "/usr/bin:/bin", "LANG": "C"}

def command(home, config, *args):
    return [str(BINARY), "-d", str(home), "-f", str(config), *args]

def version_and_validate(home, valid, invalid):
    version = subprocess.run([str(BINARY), "-v"], env=fixture_environment(home), cwd=home,
                             stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                             stderr=subprocess.STDOUT, timeout=8, check=True)
    if EXPECTED_VERSION not in version.stdout.decode(errors="replace"):
        raise RuntimeError("Unexpected upstream runtime version.")
    print("WEAVE_CORE_VERSION_OK", version.stdout.decode(errors="replace").splitlines()[0], flush=True)
    for path, success in ((valid, True), (invalid, False)):
        result = subprocess.run(command(home, path, "-t"), env=fixture_environment(home), cwd=home,
                                stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=8)
        if (result.returncode == 0) != success:
            # Only fixed synthetic fixture output is involved, but avoid printing
            # arbitrary process output as this harness will grow into production tests.
            raise RuntimeError("Configuration validation did not match the expected result.")
    print("WEAVE_CORE_VALIDATION_OK valid-accepted malformed-rejected", flush=True)

@contextmanager
def core_process(home, config):
    proc = subprocess.Popen(command(home, config), env=fixture_environment(home), cwd=home,
                            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        yield proc
    finally:
        if proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait(timeout=5)
        if proc.poll() is None:
            raise RuntimeError("Owned core child was not reaped.")

def through_local_core(port, origin_port):
    if port == origin_port:
        raise RuntimeError("Fixture cannot use the origin port as proxy.")
    conn = http.client.HTTPConnection(HOST, port, timeout=0.6)
    try:
        conn.request("GET", f"http://{HOST}:{origin_port}{REQUEST_PATH}", headers={"Connection":"close"})
        reply = conn.getresponse()
        return reply.status == 200 and reply.read(len(PAYLOAD) + 1) == PAYLOAD
    finally:
        conn.close()

def ready(proc, proxy_port, origin_port):
    until = time.monotonic() + 8
    while time.monotonic() < until and proc.poll() is None:
        try:
            if through_local_core(proxy_port, origin_port):
                return
        except (OSError, http.client.HTTPException):
            pass
        time.sleep(0.08)
    raise RuntimeError("No verified local fixture response from the owned core.")

def closed(port):
    deadline = time.monotonic() + 3
    while time.monotonic() < deadline:
        try:
            with socket.create_connection((HOST, port), timeout=0.2):
                pass
        except OSError:
            return True
        time.sleep(0.05)
    return False

def main():
    verify_isolation()
    with tempfile.TemporaryDirectory(prefix="weave-core-") as directory:
        home = Path(directory)
        proxy_port = reserve_port()
        server = http.server.ThreadingHTTPServer((HOST, 0), Origin)
        origin_port = server.server_address[1]
        if origin_port == proxy_port:
            proxy_port = reserve_port()
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        valid = home / "fixture.yaml"
        invalid = home / "invalid.yaml"
        valid.write_text(synthetic_config(proxy_port))
        invalid.write_text("synthetic-invalid: [unterminated\n")
        try:
            version_and_validate(home, valid, invalid)
            before = Origin.received
            with core_process(home, valid) as proc:
                ready(proc, proxy_port, origin_port)
                if Origin.received <= before:
                    raise RuntimeError("Local origin was never contacted through the core.")
                failed = subprocess.run(command(home, invalid, "-t"), env=fixture_environment(home), cwd=home,
                                        stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                        stderr=subprocess.DEVNULL, timeout=8)
                if failed.returncode == 0 or proc.poll() is not None:
                    raise RuntimeError("Rejected candidate disturbed the live local fixture.")
                if not through_local_core(proxy_port, origin_port):
                    raise RuntimeError("Live local fixture did not survive rejected candidate.")
                print("WEAVE_CORE_LOOPBACK_OK verified-synthetic-response rejected-candidate-preserved-session", flush=True)
            if not closed(proxy_port):
                raise RuntimeError("Owned core listener survived stop.")
            with core_process(home, valid) as restarted:
                ready(restarted, proxy_port, origin_port)
            if not closed(proxy_port):
                raise RuntimeError("Restarted core listener survived stop.")
            print("WEAVE_CORE_LIFECYCLE_OK stop-reap listener-closed restart-verified", flush=True)
        finally:
            server.shutdown()
            server.server_close()
            thread.join(timeout=2)

if __name__ == "__main__":
    main()
