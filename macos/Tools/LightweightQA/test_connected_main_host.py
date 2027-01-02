"""Pure actual in-memory I/O proof for the task-owned deterministic relay."""
import importlib.util
import copy
import json
import tempfile
import journey
from unittest.mock import patch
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

class RestorationTests(unittest.TestCase):
    def baseline(self):
        p={"ProxyAutoConfigEnable":0,"ProxyAutoDiscoveryEnable":0,"ExceptionsList":["localhost"]}
        for k in ("HTTP","HTTPS","SOCKS"):
            p.update({k+"Enable":0,k+"Proxy":"127.0.0.1",k+"Port":17321})
        return {"typed":{"services":[{"id":"not-output-id","enabled":True,
                "proxyProtocolPresent":True,"proxyProtocolEnabled":True,"proxyConfigPresent":True,
                "proxies":p,"dns":{}}],"routeInterface":"en0","dynamicProxies":{}},
                "rawSHA":"a"*64}

    def test_only_known_reversible_dormant_state(self):
        base=self.baseline()["typed"]
        self.assertTrue(c.initial_proxy_reversible(base))
        for key,value in (("HTTPProxy",""),("HTTPSPort",0),("SOCKSEnable",1),
                          ("ProxyAutoConfigEnable",True),("ExceptionsList",[]),
                          ("SOCKSProxyAuthenticated",1),("HTTPPort",True),("HTTPProxy",{"sha256":"a"*64,"characters":12}),
                          ("ProxyAutoDiscoveryEnable",1),("ProxyAutoConfigURLString",{"sha256":"a"*64,"characters":12})):
            x=copy.deepcopy(base);x["services"][0]["proxies"][key]=value
            self.assertFalse(c.initial_proxy_reversible(x),key)
        x=copy.deepcopy(base);del x["services"][0]["proxies"]["HTTPSProxy"]
        self.assertFalse(c.initial_proxy_reversible(x))
        x=copy.deepcopy(base);del x["services"][0]["proxies"]["ProxyAutoDiscoveryEnable"]
        self.assertFalse(c.initial_proxy_reversible(x))
        x=copy.deepcopy(base);x["services"][0]["proxyProtocolPresent"]=False
        self.assertFalse(c.initial_proxy_reversible(x))
        x=copy.deepcopy(base);x["services"].append({"enabled":True})
        self.assertFalse(c.initial_proxy_reversible(x))
        x=copy.deepcopy(base);x["services"][0]["enabled"]=False
        self.assertFalse(c.initial_proxy_reversible(x))

    def test_full_delta_is_categorical_not_relaxed_or_private(self):
        old=self.baseline();new=copy.deepcopy(old)
        new["typed"]["services"][0]["proxies"].update({"HTTPProxy":"private-endpoint","some private key":"secret"})
        new["typed"]["dynamicProxies"]["HTTPEnable"]=0
        new["typed"]["services"][0]["dns"]={"secret":"private DNS"}
        result=c.network_delta(old,new);text=json.dumps(result)
        self.assertFalse(result["typedEqual"]);self.assertTrue(result["rawEqual"])
        self.assertEqual(result["serviceProxyChangedKnownFields"],["HTTPProxy"])
        self.assertEqual(result["serviceProxyOtherFieldCount"],1)
        self.assertEqual(result["changedDNSServiceCount"],1)
        for value in ("not-output-id","private-endpoint","some private key","secret","private DNS"):
            self.assertNotIn(value,text)

    def test_poll_requires_two_consecutive_full_typed_and_raw_matches(self):
        base=self.baseline();diff=copy.deepcopy(base);diff["rawSHA"]="b"*64
        t=[0.0]
        def sleep(seconds):t[0]+=seconds
        sequence=iter([base,diff,base,base])
        p=c.wait_network_exact(base,lambda:next(sequence),clock=lambda:t[0],sleep=sleep)
        self.assertTrue(p["typedAndRawExact"]);self.assertEqual(p["attempts"],4)
        p=c.wait_network_exact(base,lambda:diff,clock=lambda:t[0],sleep=sleep)
        self.assertFalse(p["typedAndRawExact"]);self.assertEqual(p["attempts"],8)
        self.assertFalse(p["delta"]["rawEqual"])

    def test_missing_read_never_certifies_or_bridges_interrupt(self):
        base=self.baseline();t=[0.0]
        def sleep(seconds):t[0]+=seconds
        seq=iter([base,None,base,base])
        def read():
            x=next(seq)
            if x is None:raise RuntimeError("probe refused")
            return x
        p=c.wait_network_exact(base,read,clock=lambda:t[0],sleep=sleep)
        self.assertTrue(p["typedAndRawExact"]);self.assertEqual(p["attempts"],4)
        self.assertEqual(p["unavailableReads"],1)

    def test_cleanup_drift_does_not_block_independent_retirement_or_delete_journal(self):
        j=c.ConnectedJourney.__new__(c.ConnectedJourney)
        j.restoration=lambda stage:False
        with patch.object(c.offline.HostJourney,"quit") as parent:
            j.quit("failure-retirement",cleanup=True)
            parent.assert_called_once_with("failure-retirement",cleanup=True)
            with self.assertRaisesRegex(RuntimeError,"did not restore"):
                j.quit("normal-exit")
        with self.assertRaisesRegex(RuntimeError,"preserve owned recovery journal"):
            j.before_retire_files()
        j.restoration=lambda stage:True
        j.before_retire_files()

    def test_actual_base_retirement_hook_preserves_journal_after_independent_cleanup(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);j=c.ConnectedJourney.__new__(c.ConnectedJourney)
            j.current=None;j.rows=[];j.memory=[];j.cleanup={k:False for k in journey.CLEANUP_FIELDS}
            j.phase="initial";j.last_native=None;j.save=lambda:None
            j.prior_default="known";j.prior_search=["known"];j.created_keychain=False
            j.keychain=root/"key";j.key_state=lambda:("known",["known"])
            j.prior_prefs={};j.restore_preferences=lambda:None
            j.support=root/"support";j.support.mkdir()
            journal=j.support/"system-proxy-transaction.json";journal.write_text("owned restoration evidence")
            j.created_support=True;j.preexisting_empty_support=False;j.saved_state=root/"saved"
            j.restoration=lambda stage:False
            with patch.object(journey,"idle_product"):
                with self.assertRaisesRegex(RuntimeError,"preserve owned recovery journal"):
                    j.retire()
            self.assertTrue(j.cleanup["ownedProcessRetired"])
            self.assertTrue(j.cleanup["keychainRestored"])
            self.assertTrue(j.cleanup["preferencesRestored"])
            self.assertFalse(j.cleanup["fixtureFilesRetired"])
            self.assertFalse(j.cleanup["proxyBaselineUnchanged"])
            self.assertEqual(journal.read_text(),"owned restoration evidence")

    def test_raised_final_network_read_never_commits_partial_safety(self):
        j=c.ConnectedJourney.__new__(c.ConnectedJourney)
        j.cleanup={k:True for k in journey.CLEANUP_FIELDS}
        j.connection_attempted=False;j.network_baseline=self.baseline()
        j.retire=lambda:None;events=[]
        j.report_failure=lambda tag,error:events.append((tag,type(error).__name__))
        def refused():raise RuntimeError("final exact read failed")
        j.network_readback=refused
        safe,error=c.retire_connected_fixture(j)
        self.assertEqual((safe,error),(False,"cleanup-hold"))
        self.assertEqual(events,[("cleanup-hold","RuntimeError")])
        self.assertFalse(c.may_fallback_offline(True,False,safe,error))
        j.network_readback=lambda:self.baseline()
        self.assertEqual(c.retire_connected_fixture(j),(True,None))
        j.network_readback=lambda:{**self.baseline(),"rawSHA":"b"*64}
        self.assertEqual(c.retire_connected_fixture(j),(False,"cleanup-network-mismatch"))
        j.cleanup={}
        self.assertEqual(c.retire_connected_fixture(j),(False,"cleanup-incomplete"))

    def test_only_safe_prelaunch_reversibility_hold_can_fallback(self):
        for reversible in (False,True):
            for attempted in (False,True):
                for safe in (False,True):
                    for error in (None,"RuntimeError"):
                        self.assertIs(c.may_fallback_offline(reversible,attempted,safe,error),
                                      reversible and not attempted and safe and error is not None)

    def test_resource_native_baseline_admission_is_exact_current_package(self):
        native=Path(__file__).with_name("resource-census.c").read_text()
        self.assertIn("/weave-main-host-baseline/package.054/Weave.app/Contents/MacOS/WeaveMac",native)
        self.assertNotIn("/weave-main-host-baseline/package.053/",native)
        self.assertIn('strcmp(expected, resolved) == 0',native)

if __name__=="__main__":unittest.main()
