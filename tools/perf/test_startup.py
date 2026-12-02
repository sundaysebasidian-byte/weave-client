import unittest
from startup import parse_launch


class LaunchTest(unittest.TestCase):
    def test_cold(self):
        self.assertEqual(parse_launch("Status: ok\nLaunchState: COLD\nTotalTime: 321\nWaitTime: 500\n"), 321)

    def test_never_counts_warm_or_failed(self):
        for raw in ("Status: ok\nLaunchState: WARM\nTotalTime: 8", "Status: timeout\nLaunchState: COLD\nTotalTime: 8"):
            with self.assertRaises(ValueError):
                parse_launch(raw)
