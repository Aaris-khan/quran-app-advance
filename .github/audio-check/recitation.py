"""Exercise the installed APK in a fresh emulator using its accessibility tree."""
from pathlib import Path
import re
import subprocess
import time
from xml.etree import ElementTree

out = Path("screenshots")
package = "com.aaris.quran.testing.audio"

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
    download=by_name("Download word audio")
    capture("01-reader")
    tap(download)
    button=wait_for("Download confirmation",lambda n:n.get('text','').lower()=='download')
    capture("02-pronunciations")
    tap(button)
    by_name("Word audio downloaded")
    capture("03-installed")
    tap(by_name("Listen from ayah 1"))
    wait_for("Reciter picker after installing word pack",lambda n:"Mishary Rashid Alafasy" in label(n))
    capture("04-picker")
    def listen_node():
        return next((n for n in tree() if "Listen from 1:1" in label(n)),None)
    listen=listen_node()
    if listen is None:
        adb("shell","input","swipe","410","1170","410","800","420")
        listen=by_name("Listen from 1:1")
    tap(listen)
    end=time.monotonic()+40
    while time.monotonic()<end:
        log=adb('shell','dumpsys','media_session').decode(errors="replace")
        if 'AarisRecitation' in log or package in log:
            (out/'media_session.txt').write_text(log)
            if 'Mishary Rashid Alafasy' in log and ('state=3' in log or 'state=PLAYING' in log):
                print("PASS Android reports the selected reciter playing with the word pack installed",flush=True)
                capture('05-recitation')
                break
        time.sleep(0.35)
    else:
        raise AssertionError("Selected reciter did not reach PLAYING")
except Exception:
    try:
        capture("last-screen")
    except Exception:
        pass
    raise
