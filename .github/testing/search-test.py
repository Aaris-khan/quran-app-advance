"""Exercise the installed APK in a fresh emulator using its accessibility tree."""
from pathlib import Path
import re
import subprocess
import time
from xml.etree import ElementTree

out = Path("screenshots")
package = "com.aaris.quran.testing"

def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=35)

def capture(name):
    data = adb("exec-out", "screencap", "-p")
    assert data.startswith(b"\x89PNG")
    (out / f"{name}.png").write_bytes(data)

def tree():
    adb("shell", "uiautomator", "dump", "/sdcard/aaris-ui.xml")
    xml = adb("exec-out", "cat", "/sdcard/aaris-ui.xml")
    (out / "last-screen.xml").write_bytes(xml)
    return [n for n in ElementTree.fromstring(xml).iter("node") if n.get("package") == package]

def label(node):
    return node.get("text", "") + " " + node.get("content-desc", "")

def wait_for(description, condition, seconds=75):
    end = time.monotonic() + seconds
    labels = ""
    while time.monotonic() < end:
        try:
            nodes = tree()
        except (ElementTree.ParseError, subprocess.CalledProcessError):
            time.sleep(1)
            continue
        labels = "\n".join(label(n) for n in nodes)
        assert "Why this match?" not in labels and "Remember this match" not in labels
        for node in nodes:
            if condition(node):
                print("PASS", description, flush=True)
                return node
        time.sleep(0.4)
    raise AssertionError(f"Missing {description}, current screen: {labels[:900]}")

def by_name(name):
    return wait_for(name, lambda n: name in [n.get('text'), n.get('content-desc')])

def tap(n):
    x,y,right,bottom = map(int, re.findall(r"\d+", n.get("bounds")))
    adb("shell", "input", "tap", str((x+right)//2), str((y+bottom)//2))

try:
    tap(by_name("Search Quran"))
    example = by_name("Search for 2:255")
    capture("01-search")
    tap(example)
    capture("02-query")
    wait_for("Al-Baqarah 2:255 card", lambda n: "2:255. Open ayah" in label(n) or "· 2:255" in label(n))
    capture("03-reference")
    tap(by_name("Clear search"))
    by_name("Search for 2:255")
    field = wait_for("Search input", lambda n: "EditText" in n.get("class", ""))
    tap(field)
    time.sleep(1)
    adb("shell", "input", "text", "sabr")
    time.sleep(1)
    wait_for("sabr result card", lambda n: ". Open ayah" in label(n) or "· 103:3" in label(n))
    capture("05-results")
    tap(by_name("Clear search"))
    by_name("Search for 2:255")
    capture("06-cleared")
    print("PASS both installs, launch, search, reference result, typed search, cleared state")
except Exception:
    if subprocess.run(["adb","get-state"],timeout=8).returncode==0:
        capture("failure")
        print(adb("logcat","-b","crash","-d","-t","80").decode(errors="replace"))
    raise
