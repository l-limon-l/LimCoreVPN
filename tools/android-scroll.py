"""Measure eight swipes on the open LimCore server list. --ping probes the first visible group."""
import argparse
import os
import re
import subprocess
import xml.etree.ElementTree as ET

PACKAGE = "com.limcore.vpn"


def shell(*args):
    return subprocess.check_output(
        [os.environ.get("ADB", "adb"), "shell", *args], encoding="utf-8", timeout=30
    )


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.attrib["bounds"])))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ping", action="store_true", help="start a group latency check first")
    args = parser.parse_args()
    xml = subprocess.check_output(
        [os.environ.get("ADB", "adb"), "exec-out", "uiautomator", "dump", "/dev/tty"],
        encoding="utf-8", timeout=30
    )
    if "<hierarchy" not in xml or "</hierarchy>" not in xml:
        parser.error("Cannot read the active screen")
    root = ET.fromstring(xml[xml.index("<hierarchy"):xml.index("</hierarchy>") + 12])
    for view in root.iter("node"):
        if view.get("package") != PACKAGE or view.get("scrollable") != "true":
            continue
        ping = next((n for n in view.iter("node") if n.get("content-desc") in
                     ("Проверить пинг", "Test ping")), None)
        if ping is not None:
            break
    else:
        parser.error("Open Servers with an expanded group and its ping button visible")
    left, top, right, bottom = bounds(view)
    x = (left + right) // 2
    high = top + (bottom - top) // 5
    low = bottom - (bottom - top) // 5
    if bottom - top < 300 or right - left < 200:
        parser.error("Server list is too small")
    if not any("mCurrentFocus" in line and PACKAGE + "/" in line
               for line in shell("dumpsys", "window").splitlines()):
        parser.error("LimCore lost focus")
    shell("dumpsys", "gfxinfo", PACKAGE, "reset")
    if args.ping:
        a, b, c, d = bounds(ping)
        shell("input", "tap", str((a+c)//2), str((b+d)//2))
    for _ in range(4):
        for start, end in ((low, high), (high, low)):
            if not any("mCurrentFocus" in line and PACKAGE + "/" in line
                       for line in shell("dumpsys", "window").splitlines()):
                parser.error("LimCore lost focus")
            shell(f"input swipe {x} {start} {x} {end} 350; sleep 0.3")
    for line in shell("dumpsys", "gfxinfo", PACKAGE).splitlines():
        if line.startswith(("Total frames rendered:", "Janky frames:")) or "th percentile:" in line:
            print(line)
    for line in shell("dumpsys", "meminfo", PACKAGE).splitlines():
        if "TOTAL PSS:" in line:
            print(line.strip())


if __name__ == "__main__":
    main()
