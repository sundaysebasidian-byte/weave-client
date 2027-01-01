#!/usr/bin/env python3
"""Per-user XDG installation for a locally built development prototype.

No network access, elevated installation, service, or update/signature claims.
The prototype's separate XDG configuration directory is never deleted.
"""
import argparse
import contextlib
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import stat
import tempfile
import sys

APP = "io.weave.client.linux.prototype"
MARKER = b"WEAVE_LOCAL_DEVELOPMENT_INSTALL_V1\n"
BINARY_LIMIT = 128 * 1024 * 1024
SMALL_LIMIT = 16 * 1024
ICON = Path(__file__).with_name("prototype-icon.svg")


class InstallError(Exception):
    pass


def safe_directory(path, private=False):
    try:
        info = path.lstat()
    except FileNotFoundError:
        path.mkdir(parents=True, mode=0o700 if private else 0o755)
        info = path.lstat()
    if not stat.S_ISDIR(info.st_mode) or info.st_uid != os.geteuid():
        raise InstallError("Installation directory is not an owned regular directory.")
    mask = 0o077 if private else 0o022
    if info.st_mode & mask:
        raise InstallError("Installation directory permissions are unsafe.")


def read_regular(path, limit, managed=True, missing_ok=False):
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        if missing_ok:
            return None
        raise
    except OSError as exc:
        raise InstallError("Expected a regular file; refusing an unsafe path.") from exc
    with os.fdopen(fd, "rb") as file:
        info = os.fstat(file.fileno())
        if not stat.S_ISREG(info.st_mode):
            raise InstallError("Expected a regular file.")
        if managed and (info.st_uid != os.geteuid() or info.st_nlink != 1 or info.st_mode & 0o022):
            raise InstallError("Managed file ownership or permissions changed.")
        data = file.read(limit + 1)
        if len(data) > limit:
            raise InstallError("File exceeds the permitted size.")
        return data


def atomic_write(path, data, mode):
    fd, temporary = tempfile.mkstemp(prefix=".weave-install-", dir=path.parent)
    temporary = Path(temporary)
    try:
        with os.fdopen(fd, "wb") as file:
            os.fchmod(file.fileno(), mode)
            file.write(data)
            file.flush()
            os.fsync(file.fileno())
        os.replace(temporary, path)
        sync_directory(path.parent)
    finally:
        temporary.unlink(missing_ok=True)


def sync_directory(directory):
    fd = os.open(directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        os.fsync(fd)
    finally:
        os.close(fd)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def path_for_desktop(path):
    # Restrict executable/icon paths to a conservative, unambiguous ASCII
    # subset for this preview. Spaces are supported and tested. Never pass an
    # unverified path or a shell command into Exec.
    value = str(path)
    if not re.fullmatch(r"[A-Za-z0-9_ ./\-]+", value):
        raise InstallError("This prototype installer requires a simple ASCII XDG data path (spaces are allowed).")
    return value


def desktop_entry(binary, icon):
    return (
        "[Desktop Entry]\n"
        "Type=Application\n"
        "Name=Weave Linux Prototype\n"
        "Name[zh_CN]=Weave Linux 开发原型\n"
        "Comment=Local desktop interaction prototype; no network connection\n"
        f'Exec="{path_for_desktop(binary)}"\n'
        f"Icon={path_for_desktop(icon)}\n"
        "Terminal=false\n"
        "Categories=Utility;\n"
        "StartupNotify=false\n"
    ).encode("utf-8")


class Installation:
    def __init__(self, operation):
        self.absent = False
        if os.geteuid() == 0:
            raise InstallError("Run as a normal user, not root.")
        raw = os.environ.get("XDG_DATA_HOME")
        if not raw:
            home = os.environ.get("HOME")
            if not home:
                raise InstallError("No HOME or XDG_DATA_HOME.")
            raw = str(Path(home) / ".local" / "share")
        base = Path(raw)
        if not base.is_absolute() or base == Path("/") or ".." in base.parts:
            raise InstallError("XDG_DATA_HOME must be an absolute user data directory.")
        path_for_desktop(base)
        self.directory = base / "weave-linux-prototype"
        self.applications = base / "applications"
        existed = self.directory.exists() or self.directory.is_symlink()
        launcher = self.applications / f"{APP}.desktop"
        if not existed:
            if launcher.exists() or launcher.is_symlink():
                raise InstallError("An unrecognized desktop entry exists; it was preserved.")
            if operation != "install":
                self.absent = True
                return
        safe_directory(base)
        safe_directory(self.directory, private=True)
        self.marker = self.directory / "owner"
        if not existed:
            atomic_write(self.marker, MARKER, 0o600)
        if read_regular(self.marker, SMALL_LIMIT, missing_ok=True) != MARKER:
            raise InstallError("Existing directory does not belong to this prototype.")
        safe_directory(self.applications)
        self.files = {
            "binary": (self.directory / "weave-linux-desktop", 0o700, BINARY_LIMIT),
            "icon": (self.directory / "prototype-icon.svg", 0o600, SMALL_LIMIT),
            "desktop": (self.applications / f"{APP}.desktop", 0o644, SMALL_LIMIT),
            "receipt": (self.directory / "receipt.json", 0o600, SMALL_LIMIT),
        }

    @contextlib.contextmanager
    def lock(self):
        path = self.directory / "install.lock"
        try:
            fd = os.open(path, os.O_RDWR | os.O_CREAT | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
        except OSError as exc:
            raise InstallError("Unsafe installation lock.") from exc
        try:
            info = os.fstat(fd)
            if not stat.S_ISREG(info.st_mode) or info.st_uid != os.geteuid() or info.st_nlink != 1 or info.st_mode & 0o077:
                raise InstallError("Unsafe installation lock.")
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError as exc:
                raise InstallError("Installation is already running in another process.") from exc
            yield
        finally:
            os.close(fd)

    def read_owned(self):
        snapshot = {
            name: read_regular(path, limit, missing_ok=True)
            for name, (path, _, limit) in self.files.items()
        }
        receipt = snapshot["receipt"]
        if receipt is None:
            if any(snapshot[name] is not None for name in ("binary", "icon", "desktop")):
                raise InstallError("Unrecognized or interrupted installation; existing files were preserved.")
            return snapshot
        if stat.S_IMODE(self.files["receipt"][0].lstat().st_mode) != 0o600:
            raise InstallError("Installation receipt mode changed.")
        try:
            manifest = json.loads(receipt.decode("utf-8"))
        except (UnicodeError, ValueError) as exc:
            raise InstallError("Invalid installation receipt; existing files were preserved.") from exc
        if not isinstance(manifest, dict) or set(manifest) != {"format", "sha256"} or manifest["format"] != 1:
            raise InstallError("Invalid installation receipt.")
        hashes = manifest["sha256"]
        if not isinstance(hashes, dict) or set(hashes) != {"binary", "icon", "desktop"}:
            raise InstallError("Invalid installation receipt.")
        for name in ("binary", "icon", "desktop"):
            data = snapshot[name]
            if data is None or digest(data) != hashes[name]:
                raise InstallError("An installed file changed or is missing; refusing to overwrite or remove it.")
            expected_mode = self.files[name][1]
            actual_mode = stat.S_IMODE(self.files[name][0].lstat().st_mode)
            if actual_mode != expected_mode:
                raise InstallError("An installed file mode changed; existing files were preserved.")
        return snapshot

    def update(self, before, after):
        changed = []
        try:
            order = ("desktop", "binary", "icon", "receipt") if all(data is None for data in after.values()) else ("binary", "icon", "desktop", "receipt")
            for name in order:
                if before[name] == after[name]:
                    continue
                path, mode, limit = self.files[name]
                # Recheck the expected bytes immediately before replacing or removing.
                if read_regular(path, limit, missing_ok=True) != before[name]:
                    raise InstallError("An installed file changed during the operation.")
                changed.append(name)
                if after[name] is None:
                    path.unlink()
                    sync_directory(path.parent)
                else:
                    atomic_write(path, after[name], mode)
        except (OSError, InstallError):
            # Ordinary operation failure is rolled back; a process/power crash
            # is detected as mismatch on the next run, not silently overwritten.
            for name in reversed(changed):
                path, mode, limit = self.files[name]
                current = read_regular(path, limit, missing_ok=True)
                if current not in (after[name], before[name]):
                    raise InstallError("Rollback stopped because an installed file changed; preserved remaining data.")
                if before[name] is None:
                    if current is not None:
                        path.unlink()
                        sync_directory(path.parent)
                else:
                    atomic_write(path, before[name], mode)
            raise

    def install(self, source):
        binary = read_regular(source, BINARY_LIMIT, managed=False)
        if not binary.startswith(b"\x7fELF"):
            raise InstallError("Select the locally built Linux ELF prototype binary.")
        icon = read_regular(ICON, SMALL_LIMIT, managed=False)
        with self.lock():
            before = self.read_owned()
            desktop = desktop_entry(self.files["binary"][0], self.files["icon"][0])
            after = {"binary": binary, "icon": icon, "desktop": desktop}
            after["receipt"] = (json.dumps({"format": 1, "sha256": {name: digest(data) for name, data in after.items()}}, sort_keys=True) + "\n").encode()
            self.update(before, after)
        print("Installed local prototype. No network settings were modified.")

    def uninstall(self):
        if self.absent:
            print("Not installed")
            return
        with self.lock():
            before = self.read_owned()
            self.update(before, {name: None for name in self.files})
        print("Removed owned executable and desktop entry. Configuration and local labels were retained.")

    def status(self):
        if self.absent:
            print("Not installed")
            return
        with self.lock():
            installed = self.read_owned()["receipt"] is not None
        print("Installed" if installed else "Not installed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("install", "uninstall", "status"))
    parser.add_argument("binary", nargs="?", type=Path)
    args = parser.parse_args()
    if (args.operation == "install") != (args.binary is not None):
        parser.error("Provide the locally built ELF binary only for install.")
    try:
        installation = Installation(args.operation)
        if args.operation == "install":
            installation.install(args.binary)
        elif args.operation == "uninstall":
            installation.uninstall()
        else:
            installation.status()
    except (InstallError, OSError) as err:
        # Do not print raw path strings or arbitrary file contents on errors.
        print(str(err) if isinstance(err, InstallError) else "Local installation I/O failed.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
