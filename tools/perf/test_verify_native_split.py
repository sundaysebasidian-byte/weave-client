"""Only the fixtures are synthetic; exercises packaging and ELF checks on a real host ELF."""
import os
import platform
import subprocess
import tempfile
import unittest
import warnings
import zipfile
from pathlib import Path
from verify_native_split import verify


class SplitTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cc = os.environ.get("ELF_CC")
        if not cc and (platform.system(), platform.machine()) != ("Linux", "x86_64"):
            raise unittest.SkipTest("set ELF_CC and READELF to the Android NDK tools")
        cls.tmp = tempfile.TemporaryDirectory()
        cls.root = Path(cls.tmp.name)
        lib = cls.root / "libtest.so"
        subprocess.run([cc or "cc", "-shared", "-fPIC", "-Wl,-z,max-page-size=16384",
                        "-x", "c", "-", "-o", str(lib)],
                       input=b"void weave_probe(void) {}", check=True)
        cls.elf = lib.read_bytes()
        if cls.elf[18:20] != bytes((62, 0)):
            cls.tmp.cleanup()
            raise unittest.SkipTest("fixture requires x86_64 host cc")
        cls.base = ["lib/x86_64/libclash.so", "lib/x86_64/libbridge.so"]

    @classmethod
    def tearDownClass(cls):
        cls.tmp.cleanup()

    def run_fixture(self, names, abi="x86_64", symbol="weave_probe"):
        apk = self.root / "fixture.apk"
        with zipfile.ZipFile(apk, "w") as z:
            with warnings.catch_warnings():
                warnings.simplefilter("ignore", UserWarning)
                for name in names:
                    z.writestr(name, self.elf)
        verify(apk, abi, "libbridge.so", [symbol])

    def test_ok(self):
        self.run_fixture(self.base)

    def test_rejections(self):
        for names, abi, symbol in (
            (self.base[:1], "x86_64", "weave_probe"),
            (self.base * 2, "x86_64", "weave_probe"),
            (self.base, "x86_64", "missing"),
            (self.base + ["lib/x86/libbridge.so"], "x86_64", "weave_probe"),
            ([n.replace("x86_64", "arm64-v8a") for n in self.base], "arm64-v8a", "weave_probe"),
        ):
            with self.subTest(names=names, abi=abi, symbol=symbol), self.assertRaises(ValueError):
                self.run_fixture(names, abi, symbol)


if __name__ == "__main__":
    unittest.main()
