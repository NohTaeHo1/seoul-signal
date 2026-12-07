#!/usr/bin/env python3
"""Drive the app and the Fake Wallet on a CI emulator: connect, then sign a message.

Every step saves a screenshot and the UI tree to out/ so a failed run can be read afterwards.
Exit code 0 only if the app shows a signature.
"""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

OUT = os.path.abspath("out")
os.makedirs(OUT, exist_ok=True)
LOG = open(os.path.join(OUT, "probe.log"), "a", encoding="utf-8")
FAKE_PKG_HINT = "fakewallet"


def log(msg):
    line = time.strftime("%H:%M:%S ") + msg
    print(line, flush=True)
    LOG.write(line + "\n")
    LOG.flush()


def adb(*args, check=False, timeout=120):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    if check and r.returncode != 0:
        raise RuntimeError("adb %s failed: %s" % (" ".join(args), r.stderr.decode(errors="replace")))
    return r


def shell(cmd, timeout=120):
    return adb("shell", cmd, timeout=timeout).stdout.decode(errors="replace")


def screenshot(name):
    r = adb("exec-out", "screencap", "-p")
    with open(os.path.join(OUT, name + ".png"), "wb") as f:
        f.write(r.stdout)


def dump_ui(name):
    for _ in range(4):
        shell("rm -f /sdcard/ui.xml")
        shell("uiautomator dump /sdcard/ui.xml", timeout=60)
        xml = shell("cat /sdcard/ui.xml")
        if xml.strip().startswith("<?xml"):
            with open(os.path.join(OUT, name + ".xml"), "w", encoding="utf-8") as f:
                f.write(xml)
            return xml
        time.sleep(1.5)
    return ""


def nodes(xml):
    out = []
    if not xml:
        return out
    try:
        root = ET.fromstring(xml)
    except ET.ParseError:
        return out
    for n in root.iter("node"):
        text = (n.get("text") or "").strip()
        desc = (n.get("content-desc") or "").strip()
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", n.get("bounds") or "")
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        out.append({
            "label": text or desc,
            "rid": (n.get("resource-id") or "").split("/")[-1],
            "pkg": n.get("package") or "",
            "clickable": n.get("clickable") == "true",
            "cx": (x1 + x2) // 2,
            "cy": (y1 + y2) // 2,
        })
    return out


def find(ns, pattern, exclude=None):
    rx = re.compile(pattern, re.I)
    ex = re.compile(exclude, re.I) if exclude else None
    hits = [n for n in ns if n["label"] and rx.search(n["label"]) and not (ex and ex.search(n["label"]))]
    hits.sort(key=lambda n: (not n["clickable"], len(n["label"])))
    return hits[0] if hits else None


def tap(n, why):
    log("tap '%s' (%s) at %d,%d in %s" % (n["label"], why, n["cx"], n["cy"], n["pkg"]))
    shell("input tap %d %d" % (n["cx"], n["cy"]))


def main():
    apk_app = os.path.join(OUT, "app-debug.apk")
    apk_fake = os.path.join(OUT, "fakewallet.apk")
    before = set(shell("pm list packages -3").split())
    log("install fakewallet: " + adb("install", "-r", "-g", apk_fake).stdout.decode(errors="replace").strip())
    log("install app: " + adb("install", "-r", "-g", apk_app).stdout.decode(errors="replace").strip())
    after = set(shell("pm list packages -3").split())
    new = sorted(p.replace("package:", "") for p in after - before)
    log("new packages: %s" % new)
    app_pkg = next((p for p in new if FAKE_PKG_HINT not in p), None)
    fake_pkg = next((p for p in new if FAKE_PKG_HINT in p), None)
    if not app_pkg:
        log("could not identify the app package")
        return 2

    rec = subprocess.Popen(["adb", "shell", "screenrecord", "--time-limit", "170", "--bit-rate", "4000000", "/sdcard/probe.mp4"])
    time.sleep(1)
    # open the Fake Wallet once so it can create its keypair, then go to the app
    if fake_pkg:
        shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % fake_pkg)
        time.sleep(4)
        screenshot("00_fakewallet_first_open")
        dump_ui("00_fakewallet_first_open")
    shell("monkey -p %s -c android.intent.category.LAUNCHER 1" % app_pkg)
    time.sleep(5)

    stage = "connect"
    signed = False
    for step in range(1, 26):
        name = "%02d_%s" % (step, stage)
        xml = dump_ui(name)
        screenshot(name)
        ns = nodes(xml)
        labels = [n["label"] or ("#" + n["rid"]) for n in ns if n["label"] or n["rid"]]
        log("step %d stage=%s labels=%s" % (step, stage, labels[:25]))
        joined = " | ".join(labels)
        if re.search(r"Signature:\s*\S{20,}", joined):
            signed = True
            log("SUCCESS: signature shown in app")
            break
        if re.search(r"Failed:", joined):
            log("app reported failure: " + joined)
        # Fake Wallet buttons by resource id (layouts in mobile-wallet-adapter/android/fakewallet):
        # authorize and sign payloads both use btn_authorize, sign-in uses btn_sign_in
        fw = next((n for n in ns if n["rid"] in ("btn_authorize", "btn_sign_in", "btn_send_transaction_to_cluster")), None)
        if fw is not None:
            tap(fw, "fake wallet " + fw["rid"])
            time.sleep(3)
            continue
        # other wallet screens (authorize / sign prompts by text)
        w = find(ns,r"^(authorize|approve|allow|accept|sign|sign message|sign and send|confirm|ok|continue|yes)$", exclude=r"decline|reject|cancel|deny")
        in_wallet = w is not None and (fake_pkg is None or w["pkg"] == fake_pkg or stage != "connect")
        if w is not None and (w["pkg"] != app_pkg):
            tap(w, "wallet prompt")
            time.sleep(3)
            continue
        if stage == "connect":
            if re.search(r"Connected:", joined):
                stage = "sign"
                continue
            c = find(ns, r"connect", exclude=r"disconnect|connected")
            if c:
                tap(c, "connect")
                time.sleep(3)
                continue
            # Seeker Connect chooser: pick a wallet entry
            f = find(ns, r"fake|wallet|mobile wallet adapter|other wallet", exclude=r"connect")
            if f:
                tap(f, "wallet choice")
                time.sleep(3)
                continue
        elif stage == "sign":
            s = find(ns, r"^sign message$")
            if s and s["pkg"] == app_pkg:
                tap(s, "sign in app")
                time.sleep(3)
                continue
        if in_wallet and w is not None:
            tap(w, "wallet prompt (fallback)")
            time.sleep(3)
            continue
        log("nothing to tap, waiting")
        time.sleep(3)

    time.sleep(2)
    screenshot("99_final")
    dump_ui("99_final")
    shell("pkill -INT screenrecord")
    try:
        rec.wait(timeout=20)
    except subprocess.TimeoutExpired:
        rec.kill()
    time.sleep(2)
    adb("pull", "/sdcard/probe.mp4", os.path.join(OUT, "probe.mp4"))
    with open(os.path.join(OUT, "logcat.txt"), "wb") as f:
        f.write(adb("logcat", "-d", "-t", "4000").stdout)
    log("result: %s" % ("PASS" if signed else "FAIL"))
    return 0 if signed else 1


if __name__ == "__main__":
    sys.exit(main())
