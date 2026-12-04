#!/usr/bin/env python3
"""Check back navigation on all three non-Home tabs of an English synthetic offline AVD.

Start on Home (no subscriptions), with a disposable emulator. No installation, real
phone, account, network, VPN or application preferences are touched by this test.
"""
import argparse
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "io.weave.client.next"
TABS = ("Routing", "Subscriptions", "Settings")

def main():
    p = argparse.ArgumentParser(description=__doc__)
    for flag in ("adb", "port", "serial", "expected-avd"):
        p.add_argument("--" + flag, required=True)
    args = p.parse_args()
    if not re.fullmatch(r"emulator-[0-9]+", args.serial) or not args.port.isdecimal():
        p.error("This check only runs on an explicitly named disposable emulator")
    adb = [args.adb, "-P", args.port, "-s", args.serial]
    def call(*cmd):
        return subprocess.check_output([*adb, *cmd], text=True, timeout=20).strip()
    assert call("emu", "avd", "name").splitlines()[0] == args.expected_avd, "Wrong emulator"
    assert call("shell","settings","get","global","airplane_mode_on") == "1", "Not offline"
    assert "default via " not in call("shell","ip","route"), "Guest has an upstream route"
    def read():
        path = "/data/local/tmp/weave-offline-tab-property.xml"
        call("shell","uiautomator","dump",path)
        tree = ET.fromstring(call("exec-out","cat",path))
        return [e for e in tree.iter("node") if e.get("package") == PACKAGE]
    def has(nodes, text):
        return any(e.get("text") == text for e in nodes)
    def home(nodes):
        return all(has(nodes, t) for t in ("Weave", "Disconnected", "No subscriptions yet"))
    def tap(nodes, title):
        bounds = [list(map(int,re.findall(r"\d+",e.get("bounds","")))) for e in nodes if e.get("text")==title]
        l,t,r,b = max(bounds, key=lambda box: box[1])
        call("shell","input","tap",str((l+r)//2),str((t+b)//2))
    nodes = read()
    assert home(nodes), "Precondition: new English test profile on Home"
    for tab in TABS:
        tap(nodes,tab)
        page = read()
        assert not home(page) and all(has(page,t) for t in TABS), f"Didn't reach {tab}"
        call("shell","input","keyevent","KEYCODE_BACK")
        for _ in range(3):
            nodes = read()
            if home(nodes): break
            time.sleep(.2)
        assert home(nodes), f"Back from {tab} did not restore Home inside Weave"
        print(f"{tab}: back returned to Home", flush=True)

if __name__=="__main__":
    main()
