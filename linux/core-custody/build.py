#!/usr/bin/env python3
"""Build only an ephemeral, optional fixed-core custody package for isolated CI."""
import hashlib
import json
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
LOCK = HERE.parent / "core-fixture/upstream-lock.json"
VERSION = "v1.19.35"
SOURCE = "af0c8cd6fe314e01cad8bb6bfbe3df717262a1a0"
LICENSE_BLOB = "f288702d2fa16d3cdf0035b15a9fcbc552cd88e7"
PACKAGE = "weave-linux-prototype-core"
BINARY = "usr/libexec/weave-linux-prototype/core/mihomo"
IDENTITY = "usr/share/weave-linux-prototype-core/CORE-ID"
COPYRIGHT = "usr/share/doc/weave-linux-prototype-core/copyright"

def digest(path, algorithm="sha256"):
    h = hashlib.new(algorithm)
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()

def main():
    if len(sys.argv) != 4:
        raise SystemExit("build.py dedicated-input-directory ci1|ci2 output.deb")
    source_dir, revision, output = Path(sys.argv[1]), sys.argv[2], Path(sys.argv[3])
    if revision not in ("ci1", "ci2") or not source_dir.is_absolute() or source_dir.is_symlink():
        raise SystemExit("Invalid private fixture input or revision.")
    if not output.is_absolute() or output.exists() or output.is_symlink() or not output.parent.is_dir():
        raise SystemExit("Require a fresh private package output.")
    lock = json.loads(LOCK.read_text())
    if lock["version"] != VERSION or lock["source_commit"] != SOURCE or lock["license"] != "GPL-3.0":
        raise SystemExit("Unexpected upstream lock.")
    arch = platform.machine()
    deb_arch, machine = {"x86_64": ("amd64", 62), "aarch64": ("arm64", 183)}[arch]
    if subprocess.check_output(["dpkg", "--print-architecture"], text=True).strip() != deb_arch:
        raise SystemExit("Architecture mismatch.")
    pin = lock["archives"][arch]
    binary = source_dir / "mihomo"
    license_path = source_dir / "LICENSE"
    if binary.is_symlink() or not binary.is_file() or binary.stat().st_size != pin["binary_size"] or digest(binary) != pin["binary_sha256"]:
        raise SystemExit("Fixed upstream binary size or digest mismatch.")
    with binary.open("rb") as f:
        header = f.read(64)
    if len(header) != 64 or header[:7] != b"\x7fELF\x02\x01\x01" or int.from_bytes(header[18:20], "little") != machine:
        raise SystemExit("Fixed upstream ELF architecture mismatch.")
    if license_path.is_symlink() or not license_path.is_file():
        raise SystemExit("Missing exact upstream license.")
    license_bytes = license_path.read_bytes()
    if len(license_bytes) != 35149 or hashlib.sha1(b"blob " + str(len(license_bytes)).encode("ascii") + b"\x00" + license_bytes).hexdigest() != LICENSE_BLOB:
        raise SystemExit("Pinned upstream GPL license blob mismatch.")
    with tempfile.TemporaryDirectory(prefix="weave-custody-package.", dir=output.parent) as directory:
        root = Path(directory)
        for target in (BINARY, IDENTITY, COPYRIGHT, "DEBIAN/control"):
            (root / target).parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(binary, root / BINARY)
        (root / BINARY).chmod(0o755)
        if digest(root / BINARY) != pin["binary_sha256"]:
            raise SystemExit("Package staging copy digest mismatch.")
        (root / IDENTITY).write_text(
            f"version={VERSION}\nsource_commit={SOURCE}\narchitecture={deb_arch}\n"
            f"binary_bytes={pin['binary_size']}\nbinary_sha256={pin['binary_sha256']}\n"
            f"license_blob={LICENSE_BLOB}\npackage_revision={revision}\n",
            encoding="utf-8",
        )
        (root / COPYRIGHT).write_bytes(
            b"Upstream-Name: Mihomo\n"
            + f"Source: https://github.com/MetaCubeX/mihomo/tree/{SOURCE}\n".encode("ascii")
            + b"License: GPL-3.0\n\n"
            + b"This is an ephemeral internal CI custody package. No public distribution or runtime service is enabled.\n"
              b"A formal distribution must separately provide the complete corresponding source, build instructions and notices for the exact binary.\n\n"
            + license_bytes
        )
        installed_kib = (pin["binary_size"] + 1023) // 1024 + 64
        (root / "DEBIAN/control").write_text(
            f"Package: {PACKAGE}\nVersion: {VERSION[1:]}~{revision}\nArchitecture: {deb_arch}\n"
            f"Maintainer: Weave isolated CI fixture <weave@example.invalid>\nInstalled-Size: {installed_kib}\n"
            "Section: net\nPriority: optional\n"
            "Description: Optional fixed-core custody fixture (no runtime service)\n"
            " This private CI package installs only the exact upstream core and identity.\n"
            " The ordinary Weave Linux preview reads and verifies it without executing it.\n",
            encoding="utf-8",
        )
        (root / "DEBIAN/md5sums").write_text(
            "".join(f"{digest(root / target, 'md5')}  {target}\n" for target in sorted((BINARY, IDENTITY, COPYRIGHT))),
            encoding="ascii",
        )
        for target in (IDENTITY, COPYRIGHT, "DEBIAN/control", "DEBIAN/md5sums"):
            (root / target).chmod(0o644)
        # Root-owned package metadata; no maintainer scripts, configuration,
        # system service, setuid bits, keys or capabilities.
        root.chmod(0o755)
        for child in root.rglob("*"):
            if child.is_dir():
                child.chmod(0o755)
        subprocess.run(["dpkg-deb", "--root-owner-group", "-Zgzip", "--build", str(root), str(output)], check=True)
    print(f"WEAVE_CORE_CUSTODY_PACKAGE_BUILT arch={deb_arch} version={VERSION[1:]}~{revision} binary_sha256={pin['binary_sha256']} package_bytes={output.stat().st_size} package_sha256={digest(output)}")

if __name__ == "__main__":
    main()
