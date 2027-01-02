"""Synthetic owned host projection -> actual compile-only native ABI."""
from check_frame_abi import check, check_v2, frame_v2, swift_golden, lib, calls, own_sockets
from host_projection import project, Refusal

old = (
    (0, ("exact.test", "*.one.test", ".strict.test", "+.wide.test"), "REJECT"),
    (1, ("192.0.2.0/24", "2001:db8::/32"), "DIRECT"),
    (0, ("exact.test",), "DIRECT"),
)
assert project(old, "REJECT", version=1) == swift_golden
assert project(old, "REJECT", version=2) == b"WCP2" + swift_golden[4:]
assert check(swift_golden) == check_v2(project(old, "REJECT", version=2)) == 0
assert check(project(old, "REJECT", version=2)) == -1
assert check_v2(swift_golden) == -1

classic = ("DOMAIN,Exact.test", "DOMAIN-SUFFIX,Local.test", "DOMAIN-KEYWORD,Example",
           "IP-CIDR,198.51.100.3/24,no-resolve", "IP-CIDR6,2001:db8::1/32,no-resolve",
           "DST-PORT,1-65535")
mixed = ((2, classic, "REJECT"), old[0], old[1], (2, ("DST-PORT,443",), "DIRECT"))
actual = project(mixed, "REJECT", version=2)
# Independently specify expected descriptor order vs original policy order.
expected = frame_v2(
    b"RULE-SET,set-0,REJECT\nRULE-SET,set-1,REJECT\nRULE-SET,set-2,DIRECT,no-resolve\n"
    b"RULE-SET,set-3,DIRECT\nMATCH,REJECT",
    [(0, b"set-1", [x.encode("ascii") for x in old[0][1]]),
     (1, b"set-2", [x.encode("ascii") for x in old[1][1]]),
     (2, b"set-0", [b"DOMAIN,exact.test", b"DOMAIN-SUFFIX,local.test",
                   b"DOMAIN-KEYWORD,Example", b"IP-CIDR,198.51.100.3/24,no-resolve",
                   b"IP-CIDR6,2001:db8::1/32,no-resolve", b"DST-PORT,1-65535"]),
     (2, b"set-3", [b"DST-PORT,443"])],
)
assert actual == expected
before = own_sockets()
assert check_v2(actual) == 0
assert check(actual) == -1
assert check_v2(project((), "DIRECT", version=2)) == 0


def refused(sets, fallback="DIRECT", version=2):
    try:
        project(sets, fallback, version=version)
    except Refusal as error:
        assert error.args[0] in ("version", "exit", "sets", "shape", "behavior",
                                 "entries", "entry", "bytes", "frame")
        return
    raise AssertionError("unsafe fixture accepted")


for entry in (
    "PROCESS-NAME,example", "GEOIP,XX", "IP-ASN,123", "GEOSITE,test", "NETWORK,TCP",
    "RULE-SET,recursive", "DOMAIN,*.test", "DOMAIN,123", "DOMAIN,under.test.",
    "DOMAIN,bad\nMATCH,DIRECT", "DOMAIN,nonascii.ñ", "DOMAIN,",
    "DOMAIN-KEYWORD,a b", "IP-CIDR,192.0.2.0/24", "IP-CIDR6,192.0.2.0/24,no-resolve",
    "IP-CIDR,192.0.2.01/24,no-resolve", "IP-CIDR,192.0.2.0/024,no-resolve",
    "IP-CIDR6,fe80::1%eth0/64,no-resolve", "IP-CIDR6,2001:db8::/129,no-resolve",
    "IP-CIDR6,2001:db8:::/32,no-resolve", "DST-PORT,0", "DST-PORT,65536",
    "DST-PORT,9-1", "DST-PORT,1/2", "DOMAIN," + "x" * 300,
):
    refused(((2, (entry,), "DIRECT"),))
refused(mixed, version=1)
refused(old, version=3)
refused(old, version=True)
refused(old, fallback="DIRECT\nMATCH,REJECT")
refused(((True, ("a.test",), "DIRECT"),))
refused(((3, ("a.test",), "DIRECT"),))
refused(((0, (), "DIRECT"),))
refused(((0, ["a.test"], "DIRECT"),))
refused(((0, (object(),), "DIRECT"),))
refused(((0, ("a.test",), object()),))
refused(((0, ("a.test",), "DIRECT"),) * 33)
refused(((2, ("DST-PORT,1",) * 100001, "DIRECT"),))
large = ("DST-PORT,1",) * 100_000
refused(((2, large, "DIRECT"), (2, large, "DIRECT"), (2, ("DST-PORT,1",), "DIRECT")))
# Declared raw aggregate byte limit must reject before semantic parse.
refused(((2, ("x" * 300,) * 28_000, "DIRECT"),))
assert calls == []
assert lib.weave_lab_trim_memory_v1() == -2
assert own_sockets() == before
print(f"WEAVE_CORE_HOST_PROJECTION_GREEN legacy=227 mixed={len(actual)} source-order descriptor-order adverse bounded callback-zero stopped")
