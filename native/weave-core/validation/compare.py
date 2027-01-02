"""Run the four-way, loopback-only benchmark on a host or disposable emulator."""
import gzip
import hashlib
import io
from pathlib import Path
import platform
import subprocess
import sys
import tempfile
import urllib.request
import zipfile

# Published SHA-256 of each release archive, not a live lookup.
ASSETS = {
    "Linux": ("linux-amd64-v1", "9380a643f794c115f4ac25ee6a78267e88992290222dea2b3e3523ae5e622ccb"),
    "Windows": ("windows-amd64-v1", "41c6bb95874d4975a4438e7afbebbb148cfc3167bf81d421a7243ceb9a338962"),
    "Darwin": ("darwin-arm64", "82964a173f0c8741e22cf361dd9b78da1e8840c02ec0a1af6b5aa849a684aed7"),
    "Darwin-x86_64": ("darwin-amd64-v1", "567882f7d0d037947046a572c5c89e647f9e1fb4d66274f6ecb3d31e880acc4d"),
    "Android": ("android-amd64", "b1ebbd021eef483d04395cd51178ac2e875f31aeabb6325fbcc9bed852f21692"),
}


def fetch(directory, os_name):
    key = "Darwin-x86_64" if os_name == "Darwin" and platform.machine() == "x86_64" else os_name
    tag, digest = ASSETS[key]
    extension = "zip" if os_name == "Windows" else "gz"
    archive = f"mihomo-{tag}-v1.19.35.{extension}"
    url = f"https://github.com/MetaCubeX/mihomo/releases/download/v1.19.35/{archive}"
    print(archive, digest, flush=True)
    with urllib.request.urlopen(url, timeout=60) as response:
        data = response.read()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError("unexpected Mihomo archive digest")
    if extension == "zip":
        with zipfile.ZipFile(io.BytesIO(data)) as zipped:
            exe, = [n for n in zipped.namelist() if n.endswith(".exe")]
            payload = zipped.read(exe)
        path = directory / "mihomo.exe"
    else:
        payload = gzip.decompress(data)
        path = directory / "mihomo"
    path.write_bytes(payload)
    path.chmod(0o700)
    return path


def run(directory, os_name):
    reference = fetch(directory, os_name)
    android = os_name == "Android"
    suffix = ".exe" if os_name == "Windows" else ""
    target = Path("target/x86_64-linux-android" if android else "target") / "release"
    if sys.argv[1:] in (["--scale"], ["--sweep"]):
        target = target.resolve()
        subprocess.run([target / ("examples/compare" + suffix), sys.argv[1], target / ("weave-core" + suffix),
                        reference, directory / "data"], check=True, timeout=360)
        return
    previous = (Path("../../.weave-previous/native/weave-core") / target / ("weave-core" + suffix)).resolve(strict=True)
    target = target.resolve()
    weave = target / ("weave-core" + suffix)
    compare = target / "examples" / ("compare" + suffix)
    if android:
        guest = "/data/local/tmp"
        for binary, name in ((reference, "mihomo"), (weave, "weave-core"), (compare, "compare"), (previous, "previous")):
            subprocess.run(["adb", "push", binary, f"{guest}/{name}"], check=True)
            subprocess.run(["adb", "shell", "chmod", "700", f"{guest}/{name}"], check=True)
        subprocess.run(["adb", "shell", f"{guest}/compare", f"{guest}/weave-core",
                        f"{guest}/mihomo", f"{guest}/previous", f"{guest}/lab-data"], check=True, timeout=360)
    else:
        subprocess.run([compare, weave, reference, previous, directory / "data"], check=True, timeout=360)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as scratch:
        run(Path(scratch), "Android" if sys.argv[1:] == ["android"] else platform.system())
