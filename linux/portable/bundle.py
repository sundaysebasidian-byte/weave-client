#!/usr/bin/env python3
"""Build and verify an unsigned, private, rootless Linux development bundle.

The caller must obtain the expected archive SHA256 from a trusted channel.
This is integrity checking, not signature trust. Never executes bundle files.
"""
import argparse
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import tarfile

MAX_ELF = 128 * 1024 * 1024
MAX_ARCHIVE = MAX_ELF + 2 * 1024 * 1024
MODES = {"weave-linux-desktop": 0o755, "install-local.py": 0o644,
         "prototype-icon.svg": 0o644, "LICENSE": 0o644,
         "Cargo.lock": 0o644, "README.txt": 0o644}
LIMITS = {name: (MAX_ELF if name == "weave-linux-desktop" else 1024 * 1024) for name in MODES}
LIMITS["manifest.json"] = 64 * 1024
ARCH = {"x86_64": "amd64", "aarch64": "arm64"}
PIN = re.compile(r"[a-f0-9]{64}")
GIT = re.compile(r"[a-f0-9]{40}")

def require(ok, detail):
    if not ok:
        raise ValueError(detail)

def sha(data):
    return hashlib.sha256(data).hexdigest()

def read(path, maximum):
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK), "rb") as stream:
        require(stat.S_ISREG(os.fstat(stream.fileno()).st_mode), "Regular file required.")
        result = stream.read(maximum + 1)
    require(0 < len(result) <= maximum, "File outside bundle bounds.")
    return result

def encode(value):
    return (json.dumps(value, sort_keys=True, separators=(",", ":")) + "\n").encode("ascii")

def unique(rows):
    result = {}
    for key, value in rows:
        require(key not in result, "Duplicate manifest field.")
        result[key] = value
    return result

def describe(members):
    return {name: {"bytes": len(data), "sha256": sha(data), "mode": MODES[name]}
            for name, data in members.items()}

def git(root, rev, kind):
    value = subprocess.check_output(["git", "-C", str(root), "rev-parse", rev + "^{" + kind + "}"], text=True).strip()
    require(bool(GIT.fullmatch(value)), "Invalid source identity.")
    return value

def build(args):
    arch = ARCH.get(os.uname().machine)
    require(arch is not None, "Unsupported host architecture.")
    require(bool(GIT.fullmatch(args.source)) and bool(GIT.fullmatch(args.packager)), "Use exact Git commits.")
    require(git(args.repo, args.packager, "commit") == git(args.repo, "HEAD", "commit") == args.packager,
            "Packaging checkout differs from requested commit.")
    require(git(args.repo, args.source, "commit") == args.source, "Unknown binary source.")
    subprocess.run(["git", "-C", str(args.repo), "diff", "--quiet", "HEAD", "--",
                    "linux/ui/install-local.py", "linux/ui/prototype-icon.svg", "LICENSE",
                    "linux/portable/bundle.py", "linux/portable/README.txt"], check=True)
    require(args.epoch >= 0 and args.epoch == int(subprocess.check_output(
        ["git", "-C", str(args.repo), "show", "-s", "--format=%ct", args.source], text=True).strip()),
        "Source timestamp differs.")
    members = {
        "weave-linux-desktop": read(args.binary, LIMITS["weave-linux-desktop"]),
        "install-local.py": read(args.repo / "linux/ui/install-local.py", LIMITS["install-local.py"]),
        "prototype-icon.svg": read(args.repo / "linux/ui/prototype-icon.svg", LIMITS["prototype-icon.svg"]),
        "LICENSE": read(args.repo / "LICENSE", LIMITS["LICENSE"]),
        "Cargo.lock": subprocess.check_output(["git", "-C", str(args.repo), "show", args.source + ":linux/ui/Cargo.lock"]),
        "README.txt": read(args.repo / "linux/portable/README.txt", LIMITS["README.txt"]),
    }
    require(all(0 < len(data) <= LIMITS[name] for name, data in members.items()), "Member outside bounds.")
    # Verify the trusted local build ELF without running it.
    data = members["weave-linux-desktop"]
    require(len(data) >= 64 and data[:7] == b"\x7fELF\x02\x01\x01" and
            int.from_bytes(data[18:20], "little") == (62 if arch == "amd64" else 183), "ELF architecture mismatch.")
    output = subprocess.check_output(["readelf", "-dW", str(args.binary)], text=True)
    needed = sorted(set(re.findall(r"\(NEEDED\).*\[([^\]\n]+)\]", output)))
    require("libgtk-4.so.1" in needed and all(re.fullmatch(r"[A-Za-z0-9_.+-]+", x) for x in needed),
            "Unexpected default native runtime dependency.")
    metadata = {
        "format": "weave-private-portable-v1", "architecture": arch,
        "source": args.source, "source_tree": git(args.repo, args.source, "tree"),
        "packaging_source": args.packager, "packaging_tree": git(args.repo, args.packager, "tree"),
        "source_date_epoch": args.epoch, "needed": needed,
        "rustc": subprocess.check_output(["rustc", "--version"], text=True).strip(),
        "gtk": subprocess.check_output(["pkg-config", "--modversion", "gtk4"], text=True).strip(),
        "members": describe(members),
    }
    members["manifest.json"] = encode(metadata)
    with args.output.open("xb") as output:
        with gzip.GzipFile(filename="", mode="wb", fileobj=output, mtime=0) as compressed:
            with tarfile.open(fileobj=compressed, mode="w", format=tarfile.USTAR_FORMAT) as tar:
                for name, data in sorted(members.items()):
                    item = tarfile.TarInfo(name)
                    item.size = len(data)
                    item.mode = MODES.get(name, 0o644)
                    item.mtime = args.epoch
                    tar.addfile(item, io.BytesIO(data))
    raw = read(args.output, MAX_ARCHIVE)
    print("WEAVE_PORTABLE_BUNDLE_BUILT", sha(raw), len(raw), metadata["architecture"],
          metadata["source"], metadata["source_tree"], metadata["packaging_source"], metadata["packaging_tree"])
    print("WEAVE_PORTABLE_MANIFEST", encode(metadata).decode().strip())

def inspect(archive, pin):
    require(bool(PIN.fullmatch(pin)), "Expected exact lowercase archive SHA256.")
    raw = read(archive, MAX_ARCHIVE)
    require(sha(raw) == pin, "Archive SHA256 does not match the reviewed value.")
    with gzip.GzipFile(fileobj=io.BytesIO(raw), mode="rb") as compressed:
        payload = compressed.read(MAX_ARCHIVE + 1)
    require(len(payload) <= MAX_ARCHIVE, "Expanded archive exceeds bounds.")
    members = {}
    with tarfile.open(fileobj=io.BytesIO(payload), mode="r:") as tar:
        for item in tar:
            name = item.name
            require(name in LIMITS and name not in members and item.type == tarfile.REGTYPE and
                    item.mode == MODES.get(name, 0o644) and not item.pax_headers and
                    0 < item.size <= LIMITS[name], "Unsafe or unexpected archive member.")
            members[name] = tar.extractfile(item).read()
            require(len(members[name]) == item.size, "Incomplete archive member.")
    require(set(members) == set(LIMITS), "Incomplete archive roster.")
    encoded = members.pop("manifest.json")
    meta = json.loads(encoded.decode("ascii"), object_pairs_hook=unique)
    require(isinstance(meta, dict) and set(meta) == {"format", "architecture", "source", "source_tree", "packaging_source",
            "packaging_tree", "source_date_epoch", "needed", "rustc", "gtk", "members"} and
            meta["format"] == "weave-private-portable-v1" and encode(meta) == encoded, "Invalid manifest.")
    require(meta["architecture"] in ARCH.values() and meta["architecture"] == ARCH.get(os.uname().machine),
            "Archive architecture does not match the host.")
    require(type(meta["source_date_epoch"]) is int and meta["source_date_epoch"] >= 0 and
            isinstance(meta["needed"], list) and all(isinstance(x, str) and re.fullmatch(r"[A-Za-z0-9_.+-]+", x) for x in meta["needed"]) and
            meta["needed"] == sorted(set(meta["needed"])) and "libgtk-4.so.1" in meta["needed"] and
            all(isinstance(meta[key], str) and 0 < len(meta[key]) < 256 for key in ("rustc", "gtk")), "Invalid runtime provenance.")
    require(all(isinstance(meta[key], str) and GIT.fullmatch(meta[key]) for key in
                ("source", "source_tree", "packaging_source", "packaging_tree")), "Invalid source identities.")
    require(meta["members"] == describe(members), "Member digest, size or mode mismatch.")
    binary = members["weave-linux-desktop"]
    require(len(binary) >= 64 and binary[:7] == b"\x7fELF\x02\x01\x01" and
            int.from_bytes(binary[18:20], "little") == (62 if meta["architecture"] == "amd64" else 183),
            "ELF architecture mismatch.")
    members["manifest.json"] = encoded
    return meta, members

def verify(args):
    meta, members = inspect(args.archive, args.sha256)
    if args.destination is not None:
        # Fresh private directory only. No archive-controlled paths, no links,
        # no overwriting existing data, and no execution or install side effect.
        args.destination.mkdir(mode=0o700)
        for name, data in sorted(members.items()):
            fd = os.open(args.destination / name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600)
            with os.fdopen(fd, "wb") as stream:
                stream.write(data)
                os.fchmod(stream.fileno(), MODES.get(name, 0o644))
    print("WEAVE_PORTABLE_BUNDLE_VERIFIED", args.sha256, meta["architecture"], meta["source"], meta["source_tree"])

def main():
    p = argparse.ArgumentParser(description=__doc__)
    commands = p.add_subparsers(dest="command", required=True)
    b = commands.add_parser("build")
    for key in ("repo", "binary", "output"):
        b.add_argument("--" + key, type=Path, required=True)
    for key in ("source", "packager"):
        b.add_argument("--" + key, required=True)
    b.add_argument("--epoch", type=int, required=True)
    v = commands.add_parser("verify")
    v.add_argument("archive", type=Path)
    v.add_argument("--sha256", required=True)
    v.add_argument("--destination", type=Path)
    args = p.parse_args()
    try:
        (build if args.command == "build" else verify)(args)
    except (ValueError, OSError, EOFError, tarfile.TarError, TypeError, subprocess.CalledProcessError) as exc:
        print("Portable bundle refused: " + (str(exc) if type(exc) is ValueError else "invalid input or I/O"), file=sys.stderr)
        return 1
    return 0

if __name__ == "__main__":
    raise SystemExit(main())
