#!/usr/bin/env python3
"""Exchange encrypted Weave snapshots with one WebDAV directory. Never decrypt or delete."""
import argparse
import base64
import getpass
import hashlib
import http.client
import os
from pathlib import Path
import re
import sys
import tempfile
import time
import urllib.parse
import xml.etree.ElementTree as ET

NAME = re.compile(r"weave-[0-9]{13}-[0-9a-f]{12}\.weavebackup")
LIMIT = 64 * 1024 * 1024


def checked_envelope(data):
    if not (53 < len(data) <= LIMIT and data[:4] == b"WVBK" and data[4] in (1, 2)
            and 100_000 <= int.from_bytes(data[5:9], "big") <= 5_000_000):
        raise ValueError("Invalid backup envelope")
    return data


def versions(address, data):
    text = data.decode("utf-8", errors="strict")
    if "<!DOCTYPE" in text or "<!ENTITY" in text:
        raise ValueError("Unexpected XML declaration")
    names = set()
    root = ET.fromstring(text)
    if root.tag != "{DAV:}multistatus":
        raise ValueError("Unexpected response")
    for element in root.findall("{DAV:}response/{DAV:}href"):
        href = urllib.parse.urljoin(address, (element.text or "").strip())
        name = href.rsplit("/", 1)[-1]
        if NAME.fullmatch(name) and address + name == href:
            names.add(name)
    return names


class Directory:
    def __init__(self, address, user="", password=""):
        url = urllib.parse.urlsplit(address)
        if (url.scheme != "https" or not url.hostname or url.username is not None
                or url.query or url.fragment or not url.path.endswith("/")
                or any(c.isspace() or c == "\\" for c in address) or ":" in user):
            raise ValueError("Use an HTTPS directory ending in / and a separate username")
        self.address = address
        self.url = url
        self.headers = {"Cache-Control": "no-store"}
        if user:
            token = base64.b64encode(f"{user}:{password}".encode()).decode("ascii")
            self.headers["Authorization"] = "Basic " + token

    def request(self, method, name="", body=None):
        if name and not NAME.fullmatch(name):
            raise ValueError("Invalid version")
        headers = self.headers.copy()
        if method == "PROPFIND":
            headers["Depth"] = "1"
            headers["Content-Type"] = "application/xml"
            body = b'<d:propfind xmlns:d="DAV:"><d:prop><d:getlastmodified/></d:prop></d:propfind>'
        elif method == "PUT":
            headers["If-None-Match"] = "*"
            headers["Content-Type"] = "application/octet-stream"
        conn = http.client.HTTPSConnection(self.url.hostname, self.url.port, timeout=90)
        try:
            conn.request(method, self.url.path + name, body=body, headers=headers)
            response = conn.getresponse()
            if response.status != {"PROPFIND": 207, "GET": 200, "PUT": 201}[method]:
                raise OSError(f"WebDAV status {response.status}")
            if method == "PUT":
                return
            limit = LIMIT if method == "GET" else 512 * 1024
            data = response.read(limit + 1)
            if len(data) > limit:
                raise ValueError("Response too large")
            return data
        finally:
            conn.close()


def pull(directory, folder, name):
    target = folder / name
    if target.is_symlink() or target.exists():
        return False
    data = checked_envelope(directory.request("GET", name))
    with tempfile.NamedTemporaryFile(dir=folder, delete=False) as output:
        temp = Path(output.name)
        try:
            output.write(data)
            output.close()
            os.link(temp, target)  # Commit atomically without replacing another writer's file.
        finally:
            output.close()
            temp.unlink(missing_ok=True)
    return True


def sync(directory, folder, upload=None):
    names = versions(directory.address, directory.request("PROPFIND"))
    if upload is not None:
        with upload.open("rb") as source:
            data = checked_envelope(source.read(LIMIT + 1))
        stamp = upload.stat().st_mtime_ns // 1_000_000
        key = hashlib.sha256(data).hexdigest()[:12]
        name = upload.name if NAME.fullmatch(upload.name) else f"weave-{stamp:013d}-{key}.weavebackup"
        if name not in names:
            directory.request("PUT", name, data)
            names.add(name)
        elif directory.request("GET", name) != data:
            raise ValueError("Version conflict")
    if not names:
        return 0
    return int(pull(directory, folder, max(names)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("url", help="HTTPS WebDAV directory ending in /")
    parser.add_argument("directory", type=Path, help="Local folder for the latest encrypted snapshot")
    parser.add_argument("--user", help="WebDAV account. Password is read from the terminal.")
    parser.add_argument("--upload", type=Path, help="Explicitly upload this encrypted backup once")
    parser.add_argument("--watch", action="store_true", help="Repeat download checks every six hours")
    args = parser.parse_args()
    if args.user and not sys.stdin.isatty():
        parser.error("Interactive terminal required for WebDAV login")
    endpoint = Directory(args.url, args.user or "", getpass.getpass("WebDAV password: ") if args.user else "")
    args.directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    upload = args.upload
    while True:
        count = sync(endpoint, args.directory, upload)
        print(f"New encrypted snapshots saved: {count}", flush=True)
        if not args.watch:
            break
        upload = None
        time.sleep(21600)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, ET.ParseError, http.client.HTTPException):
        sys.exit("Sync failed. Check the folder, login, backup format and version conflicts.")
