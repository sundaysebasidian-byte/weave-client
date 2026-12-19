import unittest
from startup import launch_command, parse_launch


class LaunchTest(unittest.TestCase):
    def test_launcher_exercises_main_while_historical_component_stays_bare(self):
        package = "io.weave.client.next.acceptance"
        target = ["-n", package + "/io.weave.client.MainActivity"]
        self.assertEqual(launch_command(package, "launcher"), [
            "am", "start", "-W", "-a", "android.intent.action.MAIN",
            "-c", "android.intent.category.LAUNCHER", *target,
        ])
        self.assertEqual(launch_command(package, "component"), ["am", "start", "-W", *target])

    def test_cold(self):
        self.assertEqual(parse_launch("Status: ok\nLaunchState: COLD\nTotalTime: 321\nWaitTime: 500\n"), 321)

    def test_never_counts_warm_or_failed(self):
        for raw in ("Status: ok\nLaunchState: WARM\nTotalTime: 8", "Status: timeout\nLaunchState: COLD\nTotalTime: 8"):
            with self.assertRaises(ValueError):
                parse_launch(raw)
