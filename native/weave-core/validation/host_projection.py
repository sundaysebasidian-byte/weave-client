"""Isolated compile-only host projection of already materialized rule sets.

This is a synthetic host adapter, not a product parser or runtime connector.
Inputs are owned immutable tuples in the same behavior/entries/exit shape as
the product's RuleSet model. No file, fetch, resolver, TLS or active instance.
"""
import ipaddress
import re
import struct

MAX_SETS = 32
MAX_SET_ENTRIES = 100_000
MAX_ENTRIES = 200_000
MAX_BYTES = 8 * 1024 * 1024
MAX_ENTRY = 300
MAX_FRAME = 2 * MAX_BYTES + 404330
EXITS = ("DIRECT", "REJECT")
LABEL = re.compile(r"[A-Za-z0-9_](?:[A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?\Z")
KEYWORD = re.compile(r"[A-Za-z0-9_.@!+\-]{1,128}\Z")
NUMBER = re.compile(r"[0-9]{1,5}\Z")
NUMERIC_LABEL = re.compile(r"(?:[0-9]+|0x[0-9a-f]*)\Z")


class Refusal(ValueError):
    """Fixed diagnostic only, never raw input."""

    def __init__(self, reason, set_number=0, entry_number=0):
        super().__init__(reason, set_number, entry_number)


def domain(value, pattern=False):
    prefix = ""
    if pattern:
        for candidate in ("+.", "*.", "."):
            if value.startswith(candidate):
                prefix, value = candidate, value[len(candidate):]
                break
    labels = value.split(".")
    if (not 1 <= len(value) <= 253
            or not all(LABEL.fullmatch(label) for label in labels)
            or all(NUMERIC_LABEL.fullmatch(label.lower()) for label in labels)):
        return None
    return prefix + value.lower()


def cidr(value, expected=None):
    # Product shape permits host bits. Verify literal IP/prefix (no resolving),
    # preserve original text, and leave network masking to the native compiler.
    if value.count("/") != 1 or "%" in value:
        return None
    address, prefix = value.split("/")
    if not re.fullmatch(r"(?:0|[1-9][0-9]{0,2})", prefix):
        return None
    try:
        ip = ipaddress.ip_address(address)
    except ValueError:
        return None
    if int(prefix) > ip.max_prefixlen or (expected is not None and ip.version != expected):
        return None
    return value


def normalized(behavior, value):
    if behavior == 0:
        return domain(value, pattern=True)
    if behavior == 1:
        return cidr(value)
    parts = value.split(",")
    if len(parts) == 2:
        kind, argument = parts
        if kind in ("DOMAIN", "DOMAIN-SUFFIX"):
            name = domain(argument)
            return kind + "," + name if name is not None else None
        if kind == "DOMAIN-KEYWORD" and KEYWORD.fullmatch(argument):
            return value
        if kind == "DST-PORT":
            bounds = argument.split("-")
            if len(bounds) in (1, 2) and all(NUMBER.fullmatch(x) for x in bounds):
                lo, hi = int(bounds[0]), int(bounds[-1])
                if 1 <= lo <= hi <= 65535:
                    return value
    if len(parts) == 3 and parts[2] == "no-resolve" and parts[0] in ("IP-CIDR", "IP-CIDR6"):
        if cidr(parts[1], 4 if parts[0] == "IP-CIDR" else 6) is not None:
            return value
    return None


def project(sets, fallback, *, version):
    """Explicit version, original policy order, stable synthetic labels.

    Set tuple: (behavior int 0/1/2, tuple[str,...], exit DIRECT/REJECT).
    WCP2 stores classical sets after ordinary sets for the native error order.
    No normalization of unsupported forms, no dropping entries, no auto-upgrade.
    A successful frame still requires the version-matched native check.
    """
    if type(version) is not int or version not in (1, 2):
        raise Refusal("version")
    if type(fallback) is not str or fallback not in EXITS:
        raise Refusal("exit")
    if type(sets) is not tuple or len(sets) > MAX_SETS:
        raise Refusal("sets")
    count = raw_bytes = 0
    # All shapes and bytes checked before frame allocation or semantic parsing.
    for i, item in enumerate(sets, 1):
        if type(item) is not tuple or len(item) != 3:
            raise Refusal("shape", i)
        behavior, entries, outlet = item
        if type(behavior) is not int or not 0 <= behavior <= version:
            raise Refusal("behavior", i)
        if type(outlet) is not str or outlet not in EXITS:
            raise Refusal("exit", i)
        if (type(entries) is not tuple or not 1 <= len(entries) <= MAX_SET_ENTRIES
                or len(entries) > MAX_ENTRIES - count):
            raise Refusal("entries", i)
        count += len(entries)
        for j, value in enumerate(entries, 1):
            if (type(value) is not str or not 1 <= len(value) <= MAX_ENTRY
                    or not value.isascii() or not all(" " <= c <= "~" for c in value)):
                raise Refusal("entry", i, j)
            if len(value) > MAX_BYTES - raw_bytes:
                raise Refusal("bytes", i, j)
            raw_bytes += len(value)
    # First-match policy uses source order, independent of descriptor order.
    lines = [
        f"RULE-SET,set-{i},{outlet}" + (",no-resolve" if behavior == 1 else "")
        for i, (behavior, _, outlet) in enumerate(sets)
    ]
    lines.append(f"MATCH,{fallback}")
    policy = "\n".join(lines).encode("ascii")
    out = bytearray(struct.pack("<4sI", b"WCP1" if version == 1 else b"WCP2", len(policy)))
    out.extend(policy)
    out.extend(struct.pack("<H", len(sets)))
    order = [i for i, item in enumerate(sets) if item[0] != 2]
    order.extend(i for i, item in enumerate(sets) if item[0] == 2)
    for i in order:
        behavior, entries, _ = sets[i]
        name = f"set-{i}".encode("ascii")
        out.extend(struct.pack("<BHI", behavior, len(name), len(entries)))
        out.extend(name)
        for j, value in enumerate(entries, 1):
            entry = normalized(behavior, value)
            if entry is None:
                raise Refusal("entry", i + 1, j)
            data = entry.encode("ascii")
            out.extend(struct.pack("<H", len(data)))
            out.extend(data)
    if len(out) > MAX_FRAME:
        raise Refusal("frame")
    return bytes(out)
