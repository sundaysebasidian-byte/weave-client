"""Owned synthetic buffers against the existing isolated Linux lab library.
Run after validation/check_abi.py-compatible release example build.
Importing check_abi executes the unchanged legacy admission regression first.
"""
import ctypes
import struct
from check_abi import lib, ptr, size, i32, Callbacks, callbacks, calls, own_sockets

lib.weave_lab_check_frame_v1.argtypes = [ptr, size, ctypes.POINTER(Callbacks)]
lib.weave_lab_check_frame_v1.restype = i32
MAX_FRAME = 2 * 8 * 1024 * 1024 + 404330


def frame(policy, sets=()):
    data = bytearray(b"WCP1" + struct.pack("<I", len(policy)) + policy)
    data += struct.pack("<H", len(sets))
    for kind, name, entries in sets:
        data += struct.pack("<BHI", kind, len(name), len(entries)) + name
        for entry in entries:
            data += struct.pack("<H", len(entry)) + entry
    return bytes(data)


def check(data, table=False):
    owned = ctypes.create_string_buffer(data)
    callback_ptr = ctypes.byref(callbacks) if table else None
    return lib.weave_lab_check_frame_v1(ctypes.cast(owned, ptr), len(data), callback_ptr)


sets = [(0, b"d", [b"exact.test", b"*.one.test", b".strict.test", b"+.wide.test"]),
        (1, b"i", [b"192.0.2.0/24", b"2001:db8::/32"])]
match = b"MATCH,DIRECT"
valid = frame(b"RULE-SET,d,DIRECT\nRULE-SET,i,REJECT,no-resolve\n" + match, sets)
encrypted = b"DNS,127.0.0.1:8853,DUAL,DOT,resolver.test\n" + match
vectors = [
    (frame(match), False, 0),
    (valid, False, 0),
    (frame(encrypted), True, 0),
    (frame(encrypted), False, 1),
    (frame(b"RULE-SET,missing,DIRECT\n" + match, sets), False, 1),
    (frame(b"RULE-SET,d,DIRECT,no-resolve\n" + match, sets), False, 1),
    (frame(b"RULE-SET,i,DIRECT\n" + match, sets), False, 1),
    (frame(b"RULE-SET,d,missing\n" + match, sets), False, 1),
    (frame(match, [(0, b"d", [b"a.*.test"])]), False, -3),
    (frame(match, [(1, b"i", [b"192.0.2.1/33"])]), False, -3),
    (frame(match, [(0, b"d", [b"a.test"]), (0, b"d", [b"b.test"])]), False, -1),
    (b"WCP2" + valid[4:], False, -1),
    (valid + b"\0", False, -1),
    (b"WCP1" + struct.pack("<I", 0xffffffff), False, -2),
]

# Exact 227-byte golden from the independently reviewed Swift projection.
swift_golden = bytes.fromhex("574350315900000052554c452d5345542c7365742d302c52454a4543540a52554c452d5345542c7365742d312c4449524543542c6e6f2d7265736f6c76650a52554c452d5345542c7365742d322c4449524543540a4d415443482c52454a4543540300000500040000007365742d300a0065786163742e746573740a002a2e6f6e652e746573740c002e7374726963742e746573740b002b2e776964652e74657374010500020000007365742d310c003139322e302e322e302f32340d00323030313a6462383a3a2f3332000500010000007365742d320a0065786163742e74657374")
assert len(swift_golden) == 227
vectors.append((swift_golden, False, 0))

before = own_sockets()
assert lib.weave_lab_trim_memory_v1() == -2
for index, (payload, table, wanted) in enumerate(vectors):
    assert check(payload, table) == wanted, index
for n in range(len(valid)):
    assert check(valid[:n]) != 0, n
assert check(b"\0" * (MAX_FRAME + 1)) == -2
assert lib.weave_lab_check_frame_v1(None, 1, None) == -1
assert calls == []
assert lib.weave_lab_trim_memory_v1() == -2
assert own_sockets() == before
print("WEAVE_CORE_HOST_FRAME_GREEN vectors=15 prefix-truncation budget legacy callback-zero stopped socket-fds-unchanged")

# WCP2 is an explicit separate API; old code/format must still refuse it.
lib.weave_lab_check_frame_v2.argtypes = [ptr, size]
lib.weave_lab_check_frame_v2.restype = i32


def frame_v2(policy, sets=()):
    return b"WCP2" + frame(policy, sets)[4:]


def check_v2(data):
    owned = ctypes.create_string_buffer(data)
    return lib.weave_lab_check_frame_v2(ctypes.cast(owned, ptr), len(data))


mixed = sets + [(2, b"c", [b"DOMAIN,example.test", b"DOMAIN-SUFFIX,local.test",
                          b"DOMAIN-KEYWORD,example", b"IP-CIDR,198.51.100.0/24,no-resolve",
                          b"IP-CIDR6,2001:db8::/32,no-resolve", b"DST-PORT,1-65535"])]
good = frame_v2(b"RULE-SET,d,DIRECT\nRULE-SET,i,REJECT,no-resolve\nRULE-SET,c,REJECT\n" + match, mixed)
v2_vectors = [
    (good, 0),
    (b"WCP2" + swift_golden[4:], 0),
    (swift_golden, -1),
    (good + b"\0", -1),
    (frame_v2(match, [(3, b"c", [b"DOMAIN,example.test"])]), -1),
    (frame_v2(match, [mixed[2], mixed[0]]), -1),
    (frame_v2(match, [mixed[2], mixed[2]]), -1),
    (frame_v2(match, [(2, b"c", [b"IP-CIDR,192.0.2.0/24"])]), -3),
    (frame_v2(match, [(2, b"c", [b"PROCESS-NAME,test"])]), -3),
    (frame_v2(b"RULE-SET,c,DIRECT,no-resolve\n" + match, mixed), 1),
    (frame_v2(encrypted), 1),
    (b"WCP2" + struct.pack("<I", 0xffffffff), -2),
]
for index, (payload, wanted) in enumerate(v2_vectors):
    assert check_v2(payload) == wanted, index
for n in range(len(good)):
    assert check_v2(good[:n]) != 0, n
assert check_v2(b"\0" * (MAX_FRAME + 1)) == -2
assert lib.weave_lab_check_frame_v2(None, 1) == -1
assert check(good) == -1
assert calls == []
assert lib.weave_lab_trim_memory_v1() == -2
assert own_sockets() == before
print("WEAVE_CORE_HOST_FRAME_V2_GREEN vectors=12 prefix-truncation budget legacy callback-zero stopped socket-fds-unchanged")
