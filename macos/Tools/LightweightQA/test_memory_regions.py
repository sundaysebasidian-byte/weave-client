import json
import subprocess
from types import SimpleNamespace
import unittest

from memory_regions import capture, parse_summary, MAX_SUMMARY_BYTES

SUMMARY = b"""Process: fixture
Path: /private/never-record
Physical footprint:         31.5M
Physical footprint (peak):  32.6M
                                   VIRTUAL RESIDENT    DIRTY  SWAPPED VOLATILE   NONVOL    EMPTY   REGION
REGION TYPE                           SIZE     SIZE     SIZE     SIZE     SIZE     SIZE     SIZE    COUNT (non-coalesced)
===========                        ======= ========    =====  ======= ========   ======    =====  =======
MALLOC_SMALL                         32.9M    14.4M    14.4M    5424K       0K       0K       0K        82
CoreAnimation                         672K     144K     128K     544K       0K      48K       0K        42
Unknown path /private/fixture          32K      16K      16K      16K       0K       0K       0K        1
===========                        ======= ========    =====  ======= ========   ======    =====  =======
TOTAL                                  2.7G   663.7M    22.7M    9104K       0K    2400K       0K     6325

MALLOC ZONE                                  SIZE       SIZE       SIZE       SIZE      COUNT  ALLOCATED  FRAG SIZE  % FRAG   COUNT
===========                               =======  =========  =========  =========  =========  =========  =========  ======  ======
AttributeGraph_0x12345                      1024K       384K       384K        16K       9731       348K        52K     13%       1
AttributeGraph_0xABCDE                      1024K       384K       384K        16K       9731       348K        52K     13%       1
DefaultMallocZone_0x7777                     32M      15.4M      15.4M       5760K      84314       12M       8634K     41%      123
UnknownZone_0x999                            32K        16K        16K        16K         10        16K        16K     50%        1
TOTAL                                       45.7M      15.4M      15.4M      5760K      84314      12.6M       8634K     41%       125
"""

class MemoryRegionTests(unittest.TestCase):
    def test_allowlisted_regions_and_zone_aggregation_are_numeric_only(self):
        row=parse_summary(SUMMARY)
        self.assertEqual(row["physicalFootprintReportedBytesApprox"],33_030_144)
        self.assertEqual(row["regions"]["MALLOC_SMALL"]["resident"],15_099_494)
        self.assertEqual(row["regions"]["CoreAnimation"]["resident"],147_456)
        self.assertEqual(row["mallocZones"]["AttributeGraph"]["allocated"],712_704)
        self.assertEqual(row["mallocZones"]["AttributeGraph"]["allocationCount"],19_462)
        text=json.dumps(row)
        for disallowed in ("0x12345","0xABCDE","/private/fixture","never-record","UnknownZone"):
            self.assertNotIn(disallowed,text)
        self.assertTrue(row["printedSizesAreRounded"])
        self.assertTrue(row["notAdditiveWithPhysicalFootprint"])

    def test_missing_zone_table_is_unknown_not_zero(self):
        row=parse_summary(SUMMARY.split(b"MALLOC ZONE")[0])
        self.assertIsNone(row["mallocZones"])

    def test_unrecognizable_or_duplicate_region_tables_rejected(self):
        for raw in (SUMMARY.replace(b"REGION TYPE",b"Region type"),
                    SUMMARY.replace(b"TOTAL                                  2.7G",b"missing                                2.7G"),
                    SUMMARY.replace(b"Physical footprint:         31.5M",b"Physical footprint:         unknown"),
                    SUMMARY.replace(b"CoreAnimation",b"MALLOC_SMALL"),
                    SUMMARY+b"\n"+b"x"*(MAX_SUMMARY_BYTES+1)):
            with self.assertRaises(ValueError):parse_summary(raw)

    def test_native_failure_cannot_become_a_success_or_retry_privileged(self):
        calls=[]
        def command(args,**kwargs):
            calls.append((args,kwargs))
            return SimpleNamespace(returncode=1,stdout=SUMMARY)
        self.assertEqual(capture(42,command),{"available":False,"reason":"native-nonzero","nativeExit":1})
        self.assertEqual(calls,[ (["/usr/bin/vmmap","-summary","42"], {"timeout":12,"allow_error":True}) ])
        def timeout(*args,**kwargs):raise subprocess.TimeoutExpired(args[0],12)
        self.assertEqual(capture(42,timeout)["reason"],"timeout")
        with self.assertRaises(ValueError):capture(0,command)
        self.assertEqual(len(calls),1)

    def test_native_success_but_bad_format_is_hold(self):
        result=capture(42,lambda *args,**kwargs:SimpleNamespace(returncode=0,stdout=b"not supported"))
        self.assertEqual(result,{"available":False,"reason":"unsupported-summary","nativeExit":0})

if __name__=="__main__": unittest.main()
