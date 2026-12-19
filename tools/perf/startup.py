"""Compare cold process startup on a disposable emulator with a pre-seeded Weave install."""
import argparse
import json
import re
import subprocess
import time
from bench import nearest


def parse_launch(raw):
    fields = dict(re.findall(r"^([A-Za-z]+):\s*(\S+)", raw, re.M))
    if fields.get("Status") != "ok" or fields.get("LaunchState") != "COLD":
        raise ValueError("am start did not confirm a successful cold launch")
    return int(fields["TotalTime"])


def launch_command(package, entry):
    args = ["am", "start", "-W"]
    if entry == "launcher":
        args.extend(["-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER"])
    return [*args, "-n", package + "/io.weave.client.MainActivity"]


def adb(serial, *args):
    return subprocess.check_output(["adb", "-s", serial, "shell", *args], text=True, timeout=60)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for flag in ("serial", "package", "build-id", "fixture-id"):
        p.add_argument("--" + flag, required=True)
    p.add_argument("--repeats", type=int, default=15)
    p.add_argument("--entry", choices=("launcher", "component"), default="launcher",
                   help="Use the launcher intent, or component for historical bare-intent comparisons.")
    a = p.parse_args()
    if (not re.fullmatch(r"emulator-[0-9]+", a.serial)
            or not re.fullmatch(r"io\.weave\.client\.next(?:\.acceptance)?", a.package)
            or a.repeats < 3 or adb(a.serial, "getprop", "ro.kernel.qemu").strip() != "1"):
        p.error("use a dedicated local Weave emulator, with at least three runs")
    sh = lambda *args: adb(a.serial, *args)
    fingerprint = sh("getprop", "ro.build.fingerprint").strip()
    runs = []
    for _ in range(a.repeats):
        sh("am", "force-stop", a.package)
        time.sleep(.5)
        launched = sh(*launch_command(a.package, a.entry))
        total = parse_launch(launched)
        time.sleep(2)
        pss = re.search(r"TOTAL PSS:\s*(\d+)", sh("dumpsys", "meminfo", a.package))
        runs.append({"total_ms": total, "post_launch_main_pss_kib": int(pss[1]) if pss else None})
    times = [r["total_ms"] for r in runs]
    print(json.dumps(dict(config=vars(a), fingerprint=fingerprint, p50_ms=nearest(times,.5),
                          p95_ms=nearest(times,.95), samples=runs), indent=2))


if __name__ == "__main__":
    main()
