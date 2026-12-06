#!/usr/bin/env python3
"""Check Android XML that replaced legacy exact-match UI copy. No SDK required."""
from pathlib import Path
import re
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "app/src/main/res"
UI = ROOT / "app/src/main/java/io/weave/client/ui"
LOCALES = {p.parent.name for p in RES.glob("values*/strings.xml")}
FILES = ("interface_copy.xml", "link_history.xml", "local_evidence.xml",
         "local_network_evidence.xml", "probe_history.xml", "product_guide.xml",
         "settings_hub.xml")


def strings(path):
    nodes = ET.parse(path).getroot().findall("string")
    rows = {node.attrib["name"]: "".join(node.itertext()) for node in nodes}
    assert len(rows) == len(nodes), f"Duplicate ID in {path}"
    return rows


class InterfaceCopyTest(unittest.TestCase):
    def test_all_app_locales_supply_each_label_and_keep_its_format(self):
        for file in FILES:
            baseline = strings(RES / "values" / file)
            for locale in LOCALES:
                with self.subTest(file=file, locale=locale):
                    actual = strings(RES / locale / file)
                    self.assertEqual(baseline.keys(), actual.keys())
                    for key, text in actual.items():
                        self.assertTrue(text.strip(), key)
                        spec = r"%[0-9]+\$[a-zA-Z]"
                        self.assertCountEqual(re.findall(spec, baseline[key]), re.findall(spec, text), key)

    def test_each_new_label_has_a_rendering_site(self):
        all_screens = "\n".join(p.read_text() for p in UI.glob("*.kt"))
        for key in strings(RES / "values/interface_copy.xml"):
            self.assertRegex(all_screens, rf"stringResource\(R\.string\.{key}\)")

    def test_local_browser_disclosure_matches_the_probe(self):
        browser = (UI / "BrowserPrivacyLab.kt").read_text()
        self.assertRegex(browser, r"iceServers:\s*\[\s*\]")
        self.assertNotIn("stun.l.google.com", browser)
        self.assertIn("R.string.privacy_local_probe", browser)
        center = (UI / "NetworkPrivacyCenter.kt").read_text()
        self.assertIn("R.string.privacy_view_scope", center)
        self.assertNotIn("不代表 Chrome", center)
        for locale in LOCALES:
            rows = strings(RES / locale / "interface_copy.xml")
            self.assertIn("STUN", rows["privacy_local_probe"])
            self.assertNotIn("google.com", rows["privacy_local_probe"])
            self.assertNotEqual(rows["privacy_view_scope"], rows["privacy_no_candidates"])


if __name__ == "__main__":
    unittest.main()
