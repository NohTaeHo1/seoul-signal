#!/usr/bin/env python3
"""Scripted end-to-end run on a CI emulator, recorded for the demo video.

Real data only: the app talks to the proxy on the CI host, which calls the live CoinGecko API.
Flow: connect (Fake Wallet authorize) -> sign in & import holdings (Fake Wallet signs) ->
add tokens from a shared post and a pasted mint -> check -> alarms (if the live data crosses a threshold).
Every step leaves a screenshot and the UI tree in out/, and is recorded as its own clip (ci/video.py joins them).
"""
import json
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
    screen()
    xml = dump()
    with open(base + ".xml", "w", encoding="utf-8") as f:
        f.write(xml)
    with open(base + ".png", "wb") as f:
        f.write(adb("exec-out", "screencap", "-p").stdout)
    ns = nodes(xml)
    log("[%s] %s" % (name, [n["text"] or "#" + n["rid"] for n in ns if n["text"] or n["rid"]][:30]))
    return ns


def screen():
    """The current UI nodes. A system "isn't responding" dialog (seen on slow CI emulators, e.g. for the launcher)
    covers everything, so answer it with Wait and look again."""
    ns = nodes(dump())
    for _ in range(4):
        if not any(re.search(r"isn.t responding", n["text"], re.I) for n in ns):
            break
        w = next((n for n in ns if re.fullmatch(r"wait", n["text"], re.I)), None)
        log("system dialog: " + next(n["text"] for n in ns if re.search(r"isn.t responding", n["text"], re.I)))
        if w:
            tap_node(w, "dismiss system dialog")
        else:
            shell("input keyevent KEYCODE_BACK")
        time.sleep(3)
        ns = nodes(dump())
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


def tap(rid=None, text=None, why="", tries=10, wait=2.5, edge=False, up=False):
    for _ in range(tries):
        n = find(screen(), rid, text)
        # skip a match in our scrolling list that sits on the bottom edge (under the gesture bar): scroll it up first.
        # edge=True for fixed sheets (the launcher's prompt), whose buttons live near the bottom and don't scroll.
        if n and (edge or 200 < n["cy"] < 2150):
            tap_node(n, why or rid or text)
            time.sleep(wait)
            return True
        # the element may be below the fold (or above it, when searching upwards)
        shell("input swipe 540 900 540 1500 300" if up else "input swipe 540 1700 540 900 300")
        time.sleep(1.5)
    log("could not find %s" % (rid or text))
    return False


def wallet_approve(tag):
    """Approve whatever the Fake Wallet is asking (authorize / sign)."""
    for _ in range(10):
        ns = screen()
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
    # the button sits in the settings card at the very end of the list: come from the bottom
    for _ in range(12):
        shell("input swipe 540 1900 540 500 150")
    time.sleep(1.5)
    if not tap(rid="pin_widget", why="add widget", wait=3, tries=1) and not tap(rid="pin_widget", why="add widget", wait=3, tries=6, up=True):
        return False
    snap("widget_prompt")
    ok = False
    for _ in range(4):  # the launcher's sheet can take a moment to appear; never swipe it away
        n = find(screen(), text=r"^(add|add to home screen|add automatically)$")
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


CLIPS = []


class Clip:
    """Records one step of the demo as its own short clip, with the caption ci/video.py burns into it.

    Android's screenrecord writes frames only when the screen changes, and only one recorder can run at a time,
    so each step gets its own file; video.py joins them into one video under 3 minutes.
    """

    def __init__(self, caption, speed=1.0, hold=1.5):
        self.caption, self.speed, self.hold = caption, speed, hold

    def __enter__(self):
        n = len(CLIPS) + 1
        self.remote = "/sdcard/clip_%02d.mp4" % n
        self.local = os.path.join(OUT, "clip_%02d.mp4" % n)
        shell("rm -f " + self.remote)
        self.proc = subprocess.Popen(["adb", "shell", "screenrecord", "--time-limit", "120", "--bit-rate", "6000000", self.remote])
        time.sleep(1.2)
        return self

    def __exit__(self, *exc):
        time.sleep(self.hold)
        shell("pkill -INT screenrecord")
        try:
            self.proc.wait(timeout=20)
        except subprocess.TimeoutExpired:
            self.proc.kill()
        time.sleep(1.5)
        adb("pull", self.remote, self.local)
        if os.path.exists(self.local) and os.path.getsize(self.local) > 0:
            CLIPS.append({"file": os.path.basename(self.local), "caption": self.caption, "speed": self.speed})
        else:
            log("clip missing: " + self.caption)
        with open(os.path.join(OUT, "clips.json"), "w", encoding="utf-8") as f:
            json.dump(CLIPS, f, indent=1)
        return False


def main():
    log("install fake wallet: " + adb("install", "-r", "-g", os.path.join(OUT, "fakewallet.apk")).stdout.decode().strip())
    log("install app: " + adb("install", "-r", "-g", os.path.join(OUT, "rugbell-demo.apk")).stdout.decode().strip())
    shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % FAKE)
    time.sleep(4)
    shell("input keyevent KEYCODE_HOME")
    time.sleep(8)  # let the launcher settle after boot (a busy emulator shows "isn't responding" otherwise)
    screen()

    with Clip("Rugbell: rug alarms for the Solana tokens you hold. Native Android, built for Seeker.", hold=2.5):
        shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % APP)
        time.sleep(4)
    snap("home")

    with Clip("Connect with Seeker Connect, the Mobile Wallet Adapter. Here: the MWA Fake Wallet.", speed=1.8):
        ok_connect = tap(text=r"^connect with", why="connect") and wallet_approve("authorize")
    snap("connected")

    with Clip("Sign one message to prove the wallet is yours. Rugbell only reads balances.", speed=1.8, hold=2.5):
        ok_sign = tap(rid="verify", why="sign in and import") and wallet_approve("sign")
        time.sleep(5)
    ns = snap("signed")
    signed = any(re.search(r"Signed \(", n["text"]) for n in ns)

    # the Fake Wallet holds nothing, like a judge's test wallet: start from today's trending tokens + SKR
    with Clip("Empty wallet? Start with today's trending Solana tokens on CoinGecko, plus SKR.", speed=1.5, hold=2.5):
        ok_starter = tap(rid="starter", why="starter", wait=12)
    snap("starter")

    with Clip("Share a post from X or Telegram to Rugbell. It finds the contract addresses and starts watching.", hold=2.5):
        share("aping $JOB here, CA: " + JOB + " ... group chat also likes " + ORE + " and " + BP)
    snap("shared_job")

    with Clip("Or paste a mint address.", speed=3.5):
        tap(rid="paste", why="paste box")
        shell("input text " + MIHAO)
        time.sleep(1)
        shell("input keyevent KEYCODE_BACK")
        tap(rid="add", why="watch", wait=6)
    snap("pasted_mihao")

    with Clip("Two sensitivity levels, every threshold spelled out.", speed=1.5, hold=2.5):
        tap(rid="sens_SENSITIVE", why="sensitive")
    snap("sensitivity")

    with Clip("Check now. On live CoinGecko onchain data, Rugbell watches for liquidity pulls, sell waves, whale sells and sharp drops.", speed=1.5, hold=3):
        scroll_top()
        tap(rid="refresh", why="check now", wait=8)
    snap("checked")

    with Clip("Plain-language risk cards for every token.", hold=1.5):
        shell("input swipe 540 1700 540 900 900")
        time.sleep(2.5)
        shell("input swipe 540 1700 540 900 900")
        time.sleep(2.5)
    snap("cards")

    with Clip("A home screen widget puts the riskiest tokens first, with the reason.", speed=1.8, hold=2.5):
        ok_widget = pin_widget()

    with Clip("Alarms arrive as notifications. A background check also runs every 15 minutes, even with the app closed. Tap one to see why.", hold=2):
        shell("cmd statusbar expand-notifications")
        time.sleep(3)
        ns = snap("notifications")
        # a collapsed group opens the app's start screen when tapped: expand it so each alarm opens its own token
        exp = find(ns, rid="expand_button")
        if exp:
            tap_node(exp, "expand alarm group")
            time.sleep(2)
            ns = screen()
        note = find(ns, text=r"^[^ ]+: (selling outweighs|sellers outnumber|one wallet sold|down \d|liquidity pulled|large holders|supply is)")
        if note:
            tap_node(note, "notification")
            time.sleep(4)
        else:
            shell("cmd statusbar collapse")
            time.sleep(1)
            scroll_top()
            tap(text=r"^(JOB|MIHAO|ORE|BP)$", why="token detail", wait=3)
    snap("detail")
    shell("input keyevent KEYCODE_BACK")
    time.sleep(2)

    with open(os.path.join(OUT, "logcat.txt"), "wb") as f:
        f.write(adb("logcat", "-d", "-t", "5000").stdout)
    log("connect=%s sign=%s signedMessageShown=%s starter=%s widget=%s clips=%d" % (ok_connect, ok_sign, signed, ok_starter, ok_widget, len(CLIPS)))
    return 0 if (ok_connect and ok_sign and signed) else 1


if __name__ == "__main__":
    sys.exit(main())
