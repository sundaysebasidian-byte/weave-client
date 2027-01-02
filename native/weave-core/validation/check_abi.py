"""Synthetic admission checks against the actual isolated C ABI library, no transport."""
import ctypes
import os
from pathlib import Path

LIB = Path(__file__).resolve().parents[1] / "target/release/examples/libweave_lab.so"
lib = ctypes.CDLL(str(LIB))
ptr = ctypes.c_void_p
size = ctypes.c_size_t
i32 = ctypes.c_int32
u8ptr = ctypes.POINTER(ctypes.c_uint8)
u32 = ctypes.c_uint32
Open = ctypes.CFUNCTYPE(ptr, ctypes.c_char_p, ctypes.c_uint16,
                        ctypes.c_char_p, u8ptr, u32, u32)
Read = ctypes.CFUNCTYPE(i32, ptr, u8ptr, u32, u32)
Close = ctypes.CFUNCTYPE(None, ptr)
Write = ctypes.CFUNCTYPE(i32, ptr, u8ptr, u32, u32)
calls = []


@Open
def unused_open(*_):
    calls.append("open")
    return None


@Read
def unused_read(*_):
    calls.append("read")
    return -1


@Close
def unused_close(*_):
    calls.append("close")


@Write
def unused_write(*_):
    calls.append("write")
    return -1


class Callbacks(ctypes.Structure):
    _fields_ = [("open", Open), ("read", Read), ("close", Close), ("write", Write)]


callbacks = Callbacks(unused_open, unused_read, unused_close, unused_write)
lib.weave_lab_check_v1.argtypes = [ptr, size]
lib.weave_lab_check_v1.restype = i32
lib.weave_lab_check_tls_v2.argtypes = [ptr, size, ctypes.POINTER(Callbacks)]
lib.weave_lab_check_tls_v2.restype = i32
lib.weave_lab_trim_memory_v1.argtypes = []
lib.weave_lab_trim_memory_v1.restype = i32


def check(data, table=False):
    owned = ctypes.create_string_buffer(data)
    pointer = ctypes.cast(owned, ptr)
    if table:
        return lib.weave_lab_check_tls_v2(pointer, len(data), ctypes.byref(callbacks))
    return lib.weave_lab_check_v1(pointer, len(data))


def own_sockets():
    # Only this dedicated test process, not other processes or network tables.
    result = set()
    for name in os.listdir("/proc/self/fd"):
        try:
            destination = os.readlink(f"/proc/self/fd/{name}")
        except FileNotFoundError:
            continue
        if destination.startswith("socket:["):
            result.add(destination)
    return result


before = own_sockets()
assert lib.weave_lab_trim_memory_v1() == -2
assert check(b"MATCH,REJECT") == 0
assert check(b"AND,((DOMAIN,example.test),(NETWORK,TCP),(DST-PORT,443)),REJECT\nMATCH,DIRECT") == 0
assert check(b"# comment\nUNKNOWN,SYNTHETIC_DO_NOT_ECHO,DIRECT\nMATCH,REJECT") == 2
assert check(b"MATCH,undefined") == 1
assert check(b"") == -1
assert check(b"\xff") == -1
assert check(b"#" * (8 * 1024 * 1024 + 1)) == -1
assert lib.weave_lab_check_v1(None, 1) == -1
encrypted = b"DNS,127.0.0.1:8853,DUAL,DOT,resolver.test\nMATCH,REJECT"
assert check(encrypted) == 1
assert check(encrypted, table=True) == 0
assert check(b"DNS,127.0.0.1:8443,DUAL,DOH,resolver.test,/dns-query\nMATCH,REJECT",
             table=True) == 0
assert check(b"DNS,127.0.0.1:8853,DUAL,DOT,resolver.test\nMATCH,undefined",
             table=True) == 2
assert lib.weave_lab_check_tls_v2(None, 1, ctypes.byref(callbacks)) == -1
assert calls == []
assert lib.weave_lab_trim_memory_v1() == -2
assert own_sockets() == before
print("WEAVE_CORE_ADMISSION_ABI_GREEN owned-bytes plain-host-TLS-line-errors callback-zero stopped socket-fds-unchanged")
