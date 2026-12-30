#!/usr/bin/env python3
import importlib.util
from pathlib import Path
import re
import unittest

TOOLS = Path(__file__).parent
spec = importlib.util.spec_from_file_location("storage_roster", TOOLS / "verify-android-storage-roster.py")
verifier = importlib.util.module_from_spec(spec)
spec.loader.exec_module(verifier)
ROSTER = verifier.ROSTER.read_text()
SCRIPT = (TOOLS / "test-android-storage.sh").read_text()


def selectors(variable):
    """Read what the device script passes to the runner for one phase."""
    if variable == "quality_cases":
        return re.search(r"^quality_cases=\(\n(.*?)\n\)$", SCRIPT, re.M | re.S)[1].replace("'", "").split()
    return ",".join(re.findall(rf"^{variable}\+?=,?(.*)$", SCRIPT, re.M)).split(",")


def expand(selector):
    if "#" in selector:
        return [selector]
    source = TOOLS.parent / "app/src/androidTest/java" / (selector.replace(".", "/") + ".kt")
    methods = re.findall(r"^\s*@Test\b(?:\([^\n]*\))?\s+fun\s+(\w+)", source.read_text(), re.M)
    return [f"{selector}#{method}" for method in methods]


class DeviceRosterTests(unittest.TestCase):
    names = verifier.phase_names(ROSTER, "storage")

    @staticmethod
    def event(identity, code):
        cls, method = identity.split("#")
        return f"INSTRUMENTATION_STATUS: class={cls}\nINSTRUMENTATION_STATUS: test={method}\nINSTRUMENTATION_STATUS_CODE: {code}\n"

    def transcript(self, names):
        return "".join(self.event(name, 1) + self.event(name, 0) for name in names) + f"OK ({len(names)} tests)\n"

    def test_every_phase_passes_with_its_exact_roster(self):
        for phase in ("storage", "routing", "import", "quality", "vpn", "picker"):
            names = verifier.phase_names(ROSTER, phase)
            verifier.verify(names, self.transcript(names))

    # A test added to a selected class, or a renamed one, must be caught before any emulator starts.
    def test_the_device_script_selects_exactly_the_roster(self):
        for phase, variable in (("storage", "classes"), ("routing", "routing_classes"),
                                ("quality", "quality_cases"), ("vpn", "vpn_classes")):
            selected = [name for selector in selectors(variable) for name in expand(selector)]
            with self.subTest(phase=phase):
                self.assertCountEqual(selected, verifier.phase_names(ROSTER, phase))

    def test_missing_replaced_or_repeated_tests_fail(self):
        actual, first = self.transcript(self.names), self.names[0]
        for changed in (
            self.transcript(self.names[:-1]),
            self.transcript(self.names[:-1] + ["io.weave.fixture.Unrelated#bad"]),
            actual + self.event(first, 1),
            actual + self.event(first, 0),
            actual.replace(self.event(first, 1), ""),
            actual.replace(self.event(first, 0), ""),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(self.names, changed)

    def test_failed_and_skipped_tests_fail(self):
        # JUnit still prints OK when an assumption skipped a test (-3 or -4).
        for code in (-1, -2, -3, -4):
            with self.assertRaises(ValueError):
                verifier.verify(self.names, self.transcript(self.names).replace(
                    self.event(self.names[0], 0), self.event(self.names[0], code)))

    def test_missing_summary_or_invalid_roster_fails(self):
        actual = self.transcript(self.names)
        for names, result in (
            (self.names, actual.replace(f"OK ({len(self.names)} tests)", "")),
            (self.names[:-1] + self.names[:1], actual),
            ([], "OK (0 tests)\n"),
        ):
            with self.assertRaises(ValueError):
                verifier.verify(names, result)


if __name__ == "__main__":
    unittest.main()
