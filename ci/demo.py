#!/usr/bin/env python3
"""Scripted end-to-end run on a CI emulator, recorded for the demo video.

Real data only: the app talks to the proxy on the CI host, which calls the live Coingecko API.
Flow: connect (Fake Wallet authorize) -> sign in & import holdings (Fake Wallet signs) ->
add tokens from a shared post and a pasted mint -> check -> alarms (if the live data crosses a threshold).
Every step leaves a screenshot and the UI tree in out/.
"""
import os
import re
import shlex
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

OUT = os.path.abspath("out")
os.makedirs(OUT, exist_ok=True)
LOG = open(os.path.join(OUT, "demo.log"), "a", encoding="utf-8")
APP = "com.rugbell"
FAKE = "com.solana.mobilewalletadapter.fakewallet"
STEP = [0]

# long-tail Solana tokens used in the demo (public mints)
JOB = "9Pq7aLAbhDG2tTnS22cm6kuysZVcZpLFE368HWuypump"
MIHAO = "4CxjZyMNoF1p6eXHXHv1TWpS2X47CuUmLwtGe18spump"
ORE = "oreoU2P8bN6jkk3jbaiVxYnG1dCXcYxwhwyK9jSybcp"
BP = "BPxxfRCXkUVhig4HS1Lh7kZqV6SPJhzfEk4x6fVBjPCy"


def log(msg):
    line = time.strftime("%H:%M:%S ") + msg
    print(line, flush=True)
    LOG.write(line + "\n")
    LOG.flush()


def adb(*args, timeout=120):
    return subprocess.run(["adb", *args], capture_output=True, timeout=timeout)


def shell(cmd, timeout=120):
    return adb("shell", cmd, timeout=timeout).stdout.decode(errors="replace")


def dump():
    for _ in range(5):
        shell("rm -f /sdcard/ui.xml")
        shell("uiautomator dump /sdcard/ui.xml", timeout=60)
        xml = shell("cat /sdcard/ui.xml")
        if xml.strip().startswith("<?xml"):
            return xml
        time.sleep(1.5)
    return ""


def nodes(xml):
    out = []
    try:
        root = ET.fromstring(xml)
    except Exception:
        return out
    for n in root.iter("node"):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        out.append({
            "text": (n.get("text") or n.get("content-desc") or "").strip(),
            "rid": (n.get("resource-id") or "").split("/")[-1],
            "pkg": n.get("package") or "",
            "cx": (x1 + x2) // 2, "cy": (y1 + y2) // 2,
        })
    return out


def snap(name):
    STEP[0] += 1
    base = os.path.join(OUT, "%02d_%s" % (STEP[0], name))
    xml = dump()
    with open(base + ".xml", "w", encoding="utf-8") as f:
        f.write(xml)
    with open(base + ".png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p").stdout)
    ns = nodes(xml)
    log("[%s] %s" % (name, [n["text"] or "#" + n["rid"] for n in ns if n["text"] or n["rid"]][:30]))
    return ns


def find(ns, rid=None, text=None):
    for n in ns:
        if rid and n["rid"] == rid:
            return n
    if text:
        rx = re.compile(text, re.I)
        for n in ns:
            if n["text"] and rx.search(n["text"]):
                return n
    return None


def tap_node(n, why):
    log("tap %s (%s / #%s)" % (why, n["text"], n["rid"]))
    shell("input tap %d %d" % (n["cx"], n["cy"]))


def tap(rid=None, text=None, why="", tries=10, wait=2.5, edge=False):
    for _ in range(tries):
        n = find(nodes(dump()), rid, text)
        # skip a match in our scrolling list that sits on the bottom edge (under the gesture bar): scroll it up first.
        # edge=True for fixed sheets (the launcher's prompt), whose buttons live near the bottom and don't scroll.
        if n and (edge or n["cy"] < 2150):
            tap_node(n, why or rid or text)
            time.sleep(wait)
            return True
        # the element may be below the fold
        shell("input swipe 540 1700 540 900 300")
        time.sleep(1.5)
    log("could not find %s" % (rid or text))
    return False


def wallet_approve(tag):
    """Approve whatever the Fake Wallet is asking (authorize / sign)."""
    for _ in range(10):
        ns = nodes(dump())
        b = next((n for n in ns if n["pkg"] == FAKE and n["rid"] in ("btn_authorize", "btn_sign_in")), None)
        if b:
            snap("wallet_" + tag)
            tap_node(b, "fake wallet " + b["rid"])
            time.sleep(3)
            return True
        time.sleep(1.5)
    log("fake wallet prompt did not appear for " + tag)
    return False


def share(text):
    """What Android's share sheet sends when you pick Rugbell. The text is quoted for the device shell ($JOB stays literal)."""
    log("share: " + text)
    shell("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT %s -n %s/.MainActivity"
          % (shlex.quote(text), APP))
    time.sleep(8)


def pin_widget():
    """Ask the launcher to pin the home screen widget, accept its prompt, and show the home screen."""
    scroll_top()
    if not tap(rid="pin_widget", why="add widget", wait=3):
        return False
    snap("widget_prompt")
    ok = False
    for _ in range(4):  # the launcher's sheet can take a moment to appear; never swipe it away
        n = find(nodes(dump()), text=r"^(add|add to home screen|add automatically)$")
        if n:
            tap_node(n, "launcher add")
            time.sleep(4)
            ok = True
            break
        time.sleep(1.5)
    shell("input keyevent KEYCODE_HOME")
    time.sleep(4)
    snap("home_widget")
    shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % APP)
    time.sleep(3)
    return ok


def scroll_top():
    for _ in range(8):
        shell("input swipe 540 700 540 1900 200")
    time.sleep(1)


def main():
    log("install fake wallet: " + adb("install", "-r", "-g", os.path.join(OUT, "fakewallet.apk")).stdout.decode().strip())
    log("install app: " + adb("install", "-r", "-g", os.path.join(OUT, "rugbell-demo.apk")).stdout.decode().strip())
    shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % FAKE)
    time.sleep(4)
    shell("input keyevent KEYCODE_HOME")
    rec = subprocess.Popen(["adb", "shell", "screenrecord", "--time-limit", "180", "--bit-rate", "6000000", "/sdcard/demo.mp4"])
    time.sleep(1)
    shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % APP)
    time.sleep(5)
    snap("home")

    ok_connect = tap(text=r"^connect with", why="connect") and wallet_approve("authorize")
    snap("connected")
    ok_sign = tap(rid="verify", why="sign in and import") and wallet_approve("sign")
    time.sleep(6)
    ns = snap("signed")
    signed = any(re.search(r"Signed \(", n["text"]) for n in ns)

    # the Fake Wallet holds nothing, like a judge's test wallet: start from today's trending tokens + SKR
    ok_starter = tap(rid="starter", why="starter", wait=12)
    snap("starter")

    share("aping $JOB here, CA: " + JOB)
    snap("shared_job")
    tap(rid="paste", why="paste box")
    shell("input text " + MIHAO)
    time.sleep(1)
    shell("input keyevent KEYCODE_BACK")
    tap(rid="add", why="watch", wait=6)
    snap("pasted_mihao")
    share("two more from the group chat: " + ORE + " and " + BP)
    tap(rid="sens_SENSITIVE", why="sensitive")
    snap("sensitivity")
    scroll_top()
    tap(rid="refresh", why="check now", wait=8)
    snap("checked")
    shell("input swipe 540 1700 540 700 400")
    time.sleep(1)
    snap("cards")
    shell("input swipe 540 1700 540 700 400")
    time.sleep(1)
    snap("cards2")
    ok_widget = pin_widget()

    # a second reading a bit later: alarms only fire if the live data moved past a threshold
    time.sleep(65)
    scroll_top()
    tap(rid="refresh", why="check again", wait=8)
    snap("rechecked")
    shell("cmd statusbar expand-notifications")
    time.sleep(3)
    snap("notifications")
    shell("cmd statusbar collapse")
    time.sleep(1)
    scroll_top()
    tap(text=r"^(JOB|MIHAO|ORE|BP)$", why="token detail", wait=3)
    snap("detail")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(2)

    shell("pkill -INT screenrecord")
    try:
        rec.wait(timeout=20)
    except subprocess.TimeoutExpired:
        rec.kill()
    time.sleep(2)
    adb("pull", "/sdcard/demo.mp4", os.path.join(OUT, "demo.mp4"))
    with open(os.path.join(OUT, "logcat.txt"), "wb") as f:
        f.write(adb("logcat", "-d", "-t", "5000").stdout)
    log("connect=%s sign=%s signedMessageShown=%s starter=%s widget=%s" % (ok_connect, ok_sign, signed, ok_starter, ok_widget))
    return 0 if (ok_connect and ok_sign and signed) else 1


if __name__ == "__main__":
    sys.exit(main())
