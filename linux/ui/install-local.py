#!/usr/bin/env python3
"""Per-user XDG installation for a locally built development prototype.

No network access, elevated installation, service, or update/signature claims.
The prototype's separate XDG configuration directory is never deleted.
One explicit reviewed prior local version can be restored. A narrowly recognized
interrupted replacement can be reviewed and recovered with the exact intended
local bundle. No production auto-updater, signing or arbitrary recovery is claimed.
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
import struct
import tempfile
import unicodedata
import sys

APP = "io.weave.client.linux.prototype"
MARKER = b"WEAVE_LOCAL_DEVELOPMENT_INSTALL_V1\n"
BINARY_LIMIT = 128 * 1024 * 1024
SMALL_LIMIT = 16 * 1024
PREVIOUS_MAGIC = b"WEAVE_LOCAL_PREVIOUS_INSTALL_V1\n"
PREVIOUS_LIMIT = BINARY_LIMIT + 3 * SMALL_LIMIT + 4096
MEMBERS = ("binary", "icon", "desktop", "receipt")
MEMBER_LIMITS = {"binary": BINARY_LIMIT, "icon": SMALL_LIMIT, "desktop": SMALL_LIMIT, "receipt": SMALL_LIMIT}
ICON = Path(__file__).with_name("prototype-icon.svg")


class InstallError(Exception):
    pass


def safe_directory(path, private=False, create=True):
    try:
        info = path.lstat()
    except FileNotFoundError:
        if not create:
            raise InstallError("An expected installation directory is missing; existing files were preserved.")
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


def validate_host_elf(binary):
    # Format/architecture sanity only, not code authenticity or signature.
    machine = {"x86_64": 62, "aarch64": 183}.get(os.uname().machine)
    if machine is None:
        raise InstallError("This development installer supports native Linux x86_64 and aarch64 only.")
    if len(binary) < 64 or binary[:7] != b"\x7fELF\x02\x01\x01":
        raise InstallError("Select the locally built 64-bit little-endian Linux ELF executable.")
    kind, arch, version, entry, offset, _, _, header_size, ph_size, ph_count, _, _, _ = struct.unpack_from("<HHIQQQIHHHHHH", binary, 16)
    if arch != machine:
        raise InstallError("The selected ELF architecture does not match this Linux machine.")
    if kind not in (2, 3) or version != 1 or header_size != 64 or ph_size != 56 or not 1 <= ph_count <= 1024 or offset < 64 or offset + ph_count * ph_size > len(binary) or entry == 0:
        raise InstallError("The selected ELF does not have a valid executable header.")
    for i in range(ph_count):
        typ, flags, file_offset, address, _, file_size, memory_size, _ = struct.unpack_from("<IIQQQQQQ", binary, offset + i * ph_size)
        if typ == 1 and flags & 1 and file_size <= memory_size and file_offset + file_size <= len(binary) and address <= entry < address + file_size:
            return
    raise InstallError("The selected ELF has no bounded executable load segment containing its entry point.")


def unique(rows):
    result = {}
    for key, value in rows:
        if key in result:
            raise InstallError("Duplicate installation receipt field; existing files were preserved.")
        result[key] = value
    return result


def validate_snapshot(snapshot):
    receipt = snapshot["receipt"]
    if receipt is None:
        if any(snapshot[name] is not None for name in ("binary", "icon", "desktop")):
            raise InstallError("Unrecognized or interrupted installation; existing files were preserved.")
        return
    try:
        manifest = json.loads(receipt.decode("utf-8"), object_pairs_hook=unique)
    except (UnicodeError, ValueError) as exc:
        raise InstallError("Invalid installation receipt; existing files were preserved.") from exc
    if not isinstance(manifest, dict) or set(manifest) != {"format", "sha256"} or type(manifest["format"]) is not int or manifest["format"] != 1:
        raise InstallError("Invalid installation receipt.")
    hashes = manifest["sha256"]
    if not isinstance(hashes, dict) or set(hashes) != {"binary", "icon", "desktop"}:
        raise InstallError("Invalid installation receipt.")
    for name in ("binary", "icon", "desktop"):
        data = snapshot[name]
        if data is None or digest(data) != hashes[name]:
            raise InstallError("An installed file changed or is missing; refusing to overwrite or remove it.")


def previous_snapshot(snapshot, target_receipt):
    validate_snapshot(snapshot)
    if snapshot["receipt"] is None:
        raise InstallError("No verified prior installation to retain.")
    if not re.fullmatch(r"[a-f0-9]{64}", target_receipt):
        raise InstallError("Invalid rollback target identity.")
    header = json.dumps({"format": 1, "target_receipt": target_receipt,
                         "members": {name: {"bytes": len(snapshot[name]), "sha256": digest(snapshot[name])} for name in MEMBERS}},
                        sort_keys=True, separators=(",", ":")).encode("ascii")
    if len(header) > 4096 or any(not 0 < len(snapshot[name]) <= MEMBER_LIMITS[name] for name in MEMBERS):
        raise InstallError("Prior installation exceeds bounded rollback limits.")
    raw = PREVIOUS_MAGIC + struct.pack(">I", len(header)) + header + b"".join(snapshot[name] for name in MEMBERS)
    if len(raw) > PREVIOUS_LIMIT:
        raise InstallError("Prior installation exceeds bounded rollback limits.")
    return raw


def decode_previous(raw):
    if not raw.startswith(PREVIOUS_MAGIC) or len(raw) < len(PREVIOUS_MAGIC) + 4 or len(raw) > PREVIOUS_LIMIT:
        raise InstallError("Invalid private previous installation; existing files were preserved.")
    offset = len(PREVIOUS_MAGIC)
    size = struct.unpack_from(">I", raw, offset)[0]
    offset += 4
    if not 0 < size <= 4096 or offset + size > len(raw):
        raise InstallError("Invalid previous installation header.")
    encoded = raw[offset:offset + size]
    offset += size
    try:
        header = json.loads(encoded.decode("ascii"), object_pairs_hook=unique)
    except (UnicodeError, ValueError) as exc:
        raise InstallError("Invalid previous installation header.") from exc
    if (not isinstance(header, dict) or set(header) != {"format", "target_receipt", "members"}
            or type(header["format"]) is not int or header["format"] != 1
            or not isinstance(header["target_receipt"], str) or not re.fullmatch(r"[a-f0-9]{64}", header["target_receipt"])
            or not isinstance(header["members"], dict) or set(header["members"]) != set(MEMBERS)
            or json.dumps(header, sort_keys=True, separators=(",", ":")).encode("ascii") != encoded):
        raise InstallError("Invalid previous installation header.")
    snapshot = {}
    for name in MEMBERS:
        member = header["members"][name]
        if (not isinstance(member, dict) or set(member) != {"bytes", "sha256"} or type(member["bytes"]) is not int
                or not 0 < member["bytes"] <= MEMBER_LIMITS[name] or offset + member["bytes"] > len(raw)):
            raise InstallError("Invalid previous installation member.")
        data = raw[offset:offset + member["bytes"]]
        if digest(data) != member["sha256"]:
            raise InstallError("Previous installation bytes changed; existing files were preserved.")
        snapshot[name] = data
        offset += member["bytes"]
    if offset != len(raw):
        raise InstallError("Unexpected trailing previous installation data.")
    validate_snapshot(snapshot)
    return header["target_receipt"], snapshot


def path_for_desktop(path):
    # GLib/GIO supports literal UTF-8 desktop-entry paths. Keep a deliberately
    # conservative subset: letters, marks, numbers and the same safe ASCII
    # separators as before. Never normalize a filesystem name or admit a field
    # code, quoting/escape character, control, bidi format, or shell token.
    value = str(path)
    if not value or any(ch not in "_ ./-" and unicodedata.category(ch)[0] not in "LMN" for ch in value):
        raise InstallError("The user data path must use letters, marks, numbers, spaces, underscores, dots, slashes or hyphens.")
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
        recovery = operation in ("review-interrupted", "recover-interrupted")
        safe_directory(base, create=not recovery)
        safe_directory(self.directory, private=True, create=not recovery)
        self.marker = self.directory / "owner"
        self.previous_path = self.directory / "previous-install.bin"
        if not existed:
            atomic_write(self.marker, MARKER, 0o600)
        if read_regular(self.marker, SMALL_LIMIT, missing_ok=True) != MARKER:
            raise InstallError("Existing directory does not belong to this prototype.")
        safe_directory(self.applications, create=not recovery)
        self.files = {
            "binary": (self.directory / "weave-linux-desktop", 0o700, BINARY_LIMIT),
            "icon": (self.directory / "prototype-icon.svg", 0o600, SMALL_LIMIT),
            "desktop": (self.applications / f"{APP}.desktop", 0o644, SMALL_LIMIT),
            "receipt": (self.directory / "receipt.json", 0o600, SMALL_LIMIT),
        }

    @contextlib.contextmanager
    def lock(self, create=True):
        path = self.directory / "install.lock"
        try:
            fd = os.open(path, os.O_RDWR | (os.O_CREAT if create else 0) | os.O_NOFOLLOW | os.O_NONBLOCK, 0o600)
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
        validate_snapshot(snapshot)
        if snapshot["receipt"] is not None:
            for name, (path, mode, _) in self.files.items():
                if stat.S_IMODE(path.lstat().st_mode) != mode:
                    raise InstallError("An installed file mode changed; existing files were preserved.")
        return snapshot

    def read_previous_raw(self):
        raw = read_regular(self.previous_path, PREVIOUS_LIMIT, missing_ok=True)
        if raw is not None and stat.S_IMODE(self.previous_path.lstat().st_mode) != 0o600:
            raise InstallError("Previous installation permissions changed; existing files were preserved.")
        return raw

    def bound_previous(self, current):
        raw = self.read_previous_raw()
        if raw is None:
            return None, None
        target, snapshot = decode_previous(raw)
        if current["receipt"] is None or target != digest(current["receipt"]):
            raise InstallError("Previous installation is not bound to the actual current version; existing files were preserved.")
        return raw, snapshot

    def replace_previous(self, expected, candidate):
        if self.read_previous_raw() != expected:
            raise InstallError("Previous installation changed during the operation.")
        if expected == candidate:
            return
        if candidate is None:
            self.previous_path.unlink()
            sync_directory(self.directory)
        else:
            atomic_write(self.previous_path, candidate, 0o600)
        if self.read_previous_raw() != candidate:
            raise InstallError("Previous installation write was not confirmed.")

    def transaction(self, before, after, prior_before, prior_after):
        # Retain a single immutable private prior, bound to the intended new
        # receipt, before changing current. In-call failures restore both
        # recognized versions; an interrupted/power-loss state is detected,
        # not silently treated as a valid rollback.
        try:
            self.replace_previous(prior_before, prior_after)
            self.update(before, after)
            if self.read_owned() != after or self.read_previous_raw() != prior_after:
                raise InstallError("Local installation result could not be confirmed.")
        except (OSError, InstallError) as error:
            try:
                actual = self.read_owned()
                prior_actual = self.read_previous_raw()
                if actual == before and prior_actual in (prior_before, prior_after):
                    self.replace_previous(prior_actual, prior_before)
                else:
                    raise InstallError("Installation interrupted or changed; existing current and previous data were preserved.")
            except (OSError, InstallError) as recovery_error:
                raise InstallError("Installation result is uncertain; existing current and previous data were preserved.") from recovery_error
            raise error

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

    def intended_snapshot(self, binary, icon):
        desktop = desktop_entry(self.files["binary"][0], self.files["icon"][0])
        after = {"binary": binary, "icon": icon, "desktop": desktop}
        after["receipt"] = (json.dumps({"format": 1, "sha256": {name: digest(data) for name, data in after.items()}}, sort_keys=True) + "\n").encode()
        return after

    def install(self, binary, icon):
        with self.lock():
            before = self.read_owned()
            prior_raw, _ = self.bound_previous(before)
            after = self.intended_snapshot(binary, icon)
            if before != after:
                previous = previous_snapshot(before, digest(after["receipt"])) if before["receipt"] is not None else None
                self.transaction(before, after, prior_raw, previous)
        print("Installed local prototype. No network settings were modified.")

    def review_rollback(self):
        if self.absent:
            raise InstallError("No installed version to review.")
        with self.lock():
            current = self.read_owned()
            raw, prior = self.bound_previous(current)
            if raw is None or prior == current:
                raise InstallError("No distinct verified previous installation.")
            validate_host_elf(prior["binary"])
            print("Current binary SHA256: " + digest(current["binary"]))
            print("Previous binary SHA256: " + digest(prior["binary"]))
            print("Current receipt SHA256: " + digest(current["receipt"]))
            print("Previous snapshot SHA256: " + digest(raw))
            print("Review only. Close Weave before explicitly confirming rollback; configuration is retained.")

    def rollback(self, current_pin, previous_pin):
        if self.absent:
            raise InstallError("No installed version to roll back.")
        with self.lock():
            before = self.read_owned()
            raw, after = self.bound_previous(before)
            if raw is None or after == before:
                raise InstallError("No distinct verified previous installation.")
            if digest(before["receipt"]) != current_pin or digest(raw) != previous_pin:
                raise InstallError("Reviewed installation changed; review rollback again. No files changed.")
            validate_host_elf(after["binary"])
            next_previous = previous_snapshot(before, digest(after["receipt"]))
            self.transaction(before, after, raw, next_previous)
        print("Restored reviewed previous local prototype; original current is now the previous version. Configuration retained.")

    def interrupted_review(self, binary, icon):
        # Caller owns the cooperative lock. The intended bundle must recreate
        # the target receipt already bound to the certified prior. Every current
        # member must be present, correctly owned/mode, and exactly one of the
        # two known versions. Never "repair" arbitrary missing or changed data.
        validate_host_elf(binary)
        target = self.intended_snapshot(binary, icon)
        raw = self.read_previous_raw()
        if raw is None:
            raise InstallError("No retained prior for interruption recovery.")
        target_pin, prior = decode_previous(raw)
        validate_host_elf(prior["binary"])
        if target_pin != digest(target["receipt"]) or prior == target:
            raise InstallError("The supplied intended bundle does not match the retained interruption target.")
        if prior["desktop"] != target["desktop"]:
            raise InstallError("The retained launcher differs from this exact local bundle format; existing files were preserved.")
        actual = {}
        roles = {}
        for name in MEMBERS:
            path, mode, limit = self.files[name]
            data = read_regular(path, limit, missing_ok=True)
            if data is None or stat.S_IMODE(path.lstat().st_mode) != mode:
                raise InstallError("A current member is missing or has unexpected mode; existing files were preserved.")
            old, new = data == prior[name], data == target[name]
            if not (old or new):
                raise InstallError("A current member matches neither known version; existing files were preserved.")
            actual[name] = data
            roles[name] = "shared" if old and new else "prior" if old else "intended"
        if actual == target:
            raise InstallError("The intended installation is already complete; use ordinary rollback if needed.")
        # An interrupted write can leave the entire previous current intact
        # after replacing the private prior journal, or a known mixed snapshot.
        previous_pin = digest(raw)
        observed_pin = digest(json.dumps({
            "format": 1, "previous": previous_pin, "target": target_pin,
            "members": {name: digest(actual[name]) for name in MEMBERS},
        }, sort_keys=True, separators=(",", ":")).encode("ascii"))
        return actual, prior, raw, roles, observed_pin, previous_pin

    def review_interrupted(self, binary, icon):
        if self.absent:
            raise InstallError("No interrupted installation to review.")
        with self.lock(create=False):
            _, prior, _, roles, observed_pin, previous_pin = self.interrupted_review(binary, icon)
            print("Recovery target binary SHA256: " + digest(prior["binary"]))
            for name in MEMBERS:
                print(f"Current {name}: {roles[name]}")
            print("Observed interrupted state SHA256: " + observed_pin)
            print("Retained prior snapshot SHA256: " + previous_pin)
            print("Review only. Close Weave before recovery; configuration is retained and the interrupted prior journal will be retired.")

    def recover_interrupted(self, binary, icon, observed_pin, previous_pin):
        if self.absent:
            raise InstallError("No interrupted installation to recover.")
        with self.lock(create=False):
            actual, prior, raw, _, expected, expected_previous = self.interrupted_review(binary, icon)
            if observed_pin != expected or previous_pin != expected_previous:
                raise InstallError("Reviewed interruption changed; review again. No files changed.")
            # update() rechecks each member immediately and restores its
            # recognized input on ordinary failure. A second interruption can
            # still be reviewed because each changed member is one known value.
            self.update(actual, prior)
            if self.read_owned() != prior:
                raise InstallError("Restored previous installation was not confirmed; retained journal preserved.")
            # The old journal is bound to the abandoned intended receipt,
            # not the recovered current. Do not pretend it is a new rollback
            # snapshot, and do not remove it before current has been verified.
            self.replace_previous(raw, None)
            if self.read_owned() != prior or self.read_previous_raw() is not None:
                raise InstallError("Recovery result could not be confirmed.")
        print("Recovered reviewed previous local prototype; abandoned interruption journal retired. Configuration retained.")

    def uninstall(self):
        if self.absent:
            print("Not installed")
            return
        with self.lock():
            before = self.read_owned()
            raw, _ = self.bound_previous(before)
            self.transaction(before, {name: None for name in self.files}, raw, None)
        print("Removed owned executable, previous snapshot and desktop entry. Configuration and local labels were retained.")

    def status(self):
        if self.absent:
            print("Not installed")
            return
        with self.lock():
            installed = self.read_owned()["receipt"] is not None
        print("Installed" if installed else "Not installed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("install", "uninstall", "status", "review-rollback", "rollback",
                                              "review-interrupted", "recover-interrupted"))
    parser.add_argument("binary", nargs="?", type=Path)
    parser.add_argument("--current-receipt")
    parser.add_argument("--previous-snapshot")
    parser.add_argument("--observed-state")
    args = parser.parse_args()
    needs_binary = args.operation in ("install", "review-interrupted", "recover-interrupted")
    if needs_binary != (args.binary is not None):
        parser.error("Provide the locally built ELF only for install or the exact intended bundle for interruption review/recovery.")
    pins = (args.current_receipt, args.previous_snapshot)
    recovery_pins = (args.observed_state, args.previous_snapshot)
    def complete(values):
        return all(type(pin) is str and re.fullmatch(r"[a-f0-9]{64}", pin) for pin in values)
    if args.operation == "rollback":
        if args.observed_state is not None or not complete(pins):
            parser.error("Rollback requires exact current receipt and previous snapshot SHA256 from review-rollback.")
    elif args.operation == "recover-interrupted":
        if args.current_receipt is not None or not complete(recovery_pins):
            parser.error("Interruption recovery requires exact observed state and retained prior snapshot SHA256 from review-interrupted.")
    elif any(pin is not None for pin in (*pins, args.observed_state)):
        parser.error("Review confirmation pins are only for their corresponding recovery operation.")
    try:
        if needs_binary:
            # Read and validate the input before Installation may create
            # any local data directory, marker or lock.
            binary = read_regular(args.binary, BINARY_LIMIT, managed=False)
            validate_host_elf(binary)
            icon = read_regular(ICON, SMALL_LIMIT, managed=False)
        installation = Installation(args.operation)
        if args.operation == "install":
            installation.install(binary, icon)
        elif args.operation == "uninstall":
            installation.uninstall()
        elif args.operation == "review-rollback":
            installation.review_rollback()
        elif args.operation == "rollback":
            installation.rollback(*pins)
        elif args.operation == "review-interrupted":
            installation.review_interrupted(binary, icon)
        elif args.operation == "recover-interrupted":
            installation.recover_interrupted(binary, icon, *recovery_pins)
        else:
            installation.status()
    except (InstallError, OSError) as err:
        # Do not print raw path strings or arbitrary file contents on errors.
        print(str(err) if isinstance(err, InstallError) else "Local installation I/O failed.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
