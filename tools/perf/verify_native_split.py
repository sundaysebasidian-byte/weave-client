"""Host-side smoke check, not a device load test. Run once per Android APK split."""
import argparse
import os
from collections import Counter
from pathlib import Path
import subprocess
import tempfile
import zipfile

# ELF class byte and e_machine.
ABI = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40),
       "x86": (1, 3), "x86_64": (2, 62)}


def verify_elf(path, abi, exports=()):
    with path.open("rb") as f:
        h = f.read(20)
    if (len(h) != 20 or h[:4] != b"\x7fELF" or h[5] != 1 or
            int.from_bytes(h[16:18], "little") != 3 or
            (h[4], int.from_bytes(h[18:20], "little")) != ABI[abi]):
        raise ValueError(f"{path.name}: not an {abi} little-endian shared object")
    # readelf accepts no executable input; no loading of target binaries.
    lines = subprocess.check_output([os.environ.get("READELF", "readelf"), "-lW", str(path)], text=True)
    loads = [line.split() for line in lines.splitlines() if line.strip().startswith("LOAD ")]
    if not loads:
        raise ValueError(f"{path.name}: missing LOAD segments")
    if ABI[abi][0] == 2 and any(int(row[-1], 16) < 16384 or
            (int(row[1], 16)-int(row[2], 16)) % 16384 for row in loads):
        raise ValueError(f"{path.name}: LOAD is not 16 KiB compatible")
    if exports:
        syms = subprocess.check_output([os.environ.get("READELF", "readelf"), "--dyn-syms", "--wide", str(path)], text=True)
        rows = [line.split() for line in syms.splitlines()]
        defined = {r[7].split("@")[0] for r in rows if len(r) >= 8 and
                   r[3] == "FUNC" and r[4] in ("GLOBAL", "WEAK") and
                   r[5] in ("DEFAULT", "PROTECTED") and r[6] != "UND"}
        if set(exports) - defined:
            raise ValueError(f"{path.name}: missing exports {sorted(set(exports) - defined)}")


def verify(apk, abi, bridge, exports):
    with zipfile.ZipFile(apk) as z, tempfile.TemporaryDirectory() as tmp:
        seen = Counter(n for n in z.namelist() if n.startswith("lib/") and n.endswith(".so"))
        for n, count in seen.items():
            parts = n.split("/")
            if len(parts) != 3 or parts[1] != abi or count != 1 or not parts[-1].startswith("lib"):
                raise ValueError(f"{apk}: duplicate, malformed or wrong ABI entry {n}")
        for lib in {"libclash.so", "libbridge.so", bridge}:
            if f"lib/{abi}/{lib}" not in seen:
                raise ValueError(f"{apk}: missing {lib}")
        for n in seen:
            lib = n.split("/")[-1]
            path = Path(tmp) / lib
            with z.open(n) as src, path.open("wb") as dst:
                import shutil
                shutil.copyfileobj(src, dst)
            verify_elf(path, abi, exports if lib == bridge else ())


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("apk")
    p.add_argument("abi", choices=ABI)
    p.add_argument("--bridge", default="libbridge.so", help="library containing the Rust/JNI entry")
    p.add_argument("--export", dest="exports", action="append", default=[])
    args = p.parse_args()
    try:
        verify(args.apk, args.abi, args.bridge, args.exports)
    except (OSError, ValueError, zipfile.BadZipFile, subprocess.CalledProcessError) as e:
        p.exit(1, f"FAIL: {e}\n")
    print(f"PASS: {args.abi} native split structure")
