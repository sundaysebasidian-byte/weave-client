"""Pure actual in-memory I/O proof for the task-owned deterministic relay."""
import importlib.util
import io
from pathlib import Path
import unittest
p=Path(__file__).with_name("connected-main-host.py")
spec=importlib.util.spec_from_file_location("connected",p)
c=importlib.util.module_from_spec(spec);spec.loader.exec_module(c)

class RelayTests(unittest.TestCase):
    def run_exchange(self,request):
        output=io.BytesIO()
        rows=[]
        c.relay_exchange(io.BytesIO(request),output,lambda:rows.append(1))
        return output.getvalue(),rows
    def exact(self,marker=None):
        return b"CONNECT "+c.TARGET.encode()+b" HTTP/1.1\r\nHost: "+c.TARGET.encode()+b"\r\n\r\n"+(c.MARKER if marker is None else marker)

    def test_only_exact_target_returns_exact_body(self):
        answer,accepted=self.run_exchange(self.exact())
        header,body=answer.split(b"\r\n\r\n",1)
        self.assertEqual(header,b"HTTP/1.1 200 OK")
        self.assertEqual(body,c.PAYLOAD)
        self.assertEqual(len(body),16384)
        self.assertEqual(accepted,[1])
    def test_adverse_targets_methods_ports_are_rejected(self):
        for request in (b"CONNECT example.com:443 HTTP/1.1\r\n\r\n",
                        b"CONNECT 203.0.113.77:18532 HTTP/1.1\r\n\r\n",
                        b"GET http://203.0.113.77:18531 HTTP/1.1\r\n\r\n",
                        b"CONNECT 203.0.113.77:18531.evil HTTP/1.1\r\n\r\n"):
            answer,accepted=self.run_exchange(request)
            self.assertTrue(answer.startswith(b"HTTP/1.1 403"))
            self.assertEqual(accepted,[])
    def test_wrong_marker_does_not_accept_or_emit_payload(self):
        answer,accepted=self.run_exchange(self.exact(b"bad\n"))
        self.assertEqual(answer,b"HTTP/1.1 200 OK\r\n\r\n")
        self.assertEqual(accepted,[])
    def test_header_budget(self):
        with self.assertRaises(ValueError):
            self.run_exchange(b"CONNECT "+c.TARGET.encode()+b" HTTP/1.1\r\n"+b"X: a\r\n"*33+b"\r\n")
        with self.assertRaises(ValueError):
            self.run_exchange(b"CONNECT "+c.TARGET.encode()+b" HTTP/1.1\r\nX: "+b"a"*3000+b"\r\n\r\n")
    def test_routing_admits_only_owned_fixture_and_rejects_rest(self):
        routing=c.fixture_routing(32451)
        self.assertEqual((routing["dns"],routing["customDNS"]),("custom","tls://127.0.0.1:32451"))
        for invalid in (0,1023,65536,"32451",True):
            with self.assertRaises(RuntimeError):c.fixture_routing(invalid)
        self.assertEqual((routing["mode"],routing["cnDirect"],routing["ipv6"]),("rule",False,False))
        rules=routing["rules"]
        self.assertEqual([(x["kind"],x["value"],x["exit"]) for x in rules],
                         [("cidr","203.0.113.77/32",{"main":{}}),
                          ("network","tcp",{"reject":{}}),
                          ("network","udp",{"reject":{}})])
        self.assertEqual(len({x["id"] for x in rules}),3)

if __name__=="__main__":unittest.main()
