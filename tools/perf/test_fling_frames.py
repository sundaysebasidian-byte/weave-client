import unittest
from fling_frames import report


def block(header, *rows):
    return ["---PROFILEDATA---", header, *rows, "---PROFILEDATA---"]


class FlingFrameTest(unittest.TestCase):
    def test_uses_each_frames_own_deadline_not_60hz_threshold(self):
        data = block("Flags,IntendedVsync,FrameDeadline,FrameInterval,FrameCompleted,",
                     "0,100000000,108333333,8333333,109000000,",
                     "0,200000000,216666666,16666666,210000000,")
        r, = report(data)
        self.assertEqual((r["frames"], r["past_deadline"], r["near_120hz_budget"]), (2, 1, 1))
        self.assertEqual((r["p50_ms"], r["p95_ms"]), (9, 10))

    def test_old_platform_is_unknown_not_zero_misses(self):
        r, = report(block("FrameCompleted,Flags,IntendedVsync", "20,0,10"))
        self.assertIsNone(r["near_120hz_budget"])
        self.assertIsNone(r["past_deadline"])

    def test_invalid_rows_flags_stale_deadline_and_open_windows(self):
        header = "Flags,IntendedVsync,FrameCompleted,FrameDeadline"
        results = report(["irrelevant"] + block(header, "0,100,140,130", "0,100,140,99",
            "1,100,160,120", "0,100,9223372036854775807,0", "0,190,110,200", "0,n/a,200,130")
            + block(header, "0,100,140,140") + ["---PROFILEDATA---", header, "0,1,2,2"])
        self.assertEqual(len(results), 2)
        self.assertEqual((results[0]["frames"], results[0]["discarded"],
                          results[0]["frames_with_deadline"]), (2, 4, 1))
        self.assertEqual(results[1]["past_deadline"], 0)

    def test_empty_bad_header_or_all_invalid_is_not_a_pass(self):
        self.assertEqual(report(block("Flags,IntendedVsync", "0,10")), [])
        r, = report(block("Flags,IntendedVsync,FrameCompleted", "0,0,0"))
        self.assertEqual(r["frames"], 0)
        self.assertIsNone(r["p95_ms"])
