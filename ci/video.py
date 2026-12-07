#!/usr/bin/env python3
"""Joins the step clips recorded by ci/demo.py into one captioned demo video of at most 3 minutes.

Input: out/clips.json, out/clip_NN.mp4 and, if ci/narrate.py ran, out/nar_*.wav.
Output: out/rugbell-demo-video.mp4 (720x1600, H.264 + AAC narration).
Each clip keeps its real screen recording; the only edits are a caption bar, a per-step speed-up while the app
waits on the network, holding the last frame until the narration ends, and a title card at each end.
"""
import json
import os
import subprocess
import sys
import textwrap

OUT = os.path.abspath("out")
W, H = 720, 1600
LIMIT = 178.0
BG = "0x0E1116"
ACCENT = "0xFFB547"
FONT_FILE = "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf"
FONT = ("fontfile=" + FONT_FILE) if os.path.exists(FONT_FILE) else "font=Sans"
ENC = ["-r", "30", "-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-pix_fmt", "yuv420p",
       "-c:a", "aac", "-b:a", "128k", "-ar", "48000", "-ac", "1"]


def audio_input(name):
    """The step's narration from ci/narrate.py if there is one, else silence (every segment needs an audio track to join)."""
    p = os.path.join(OUT, name)
    if os.path.exists(p):
        return ["-i", p], duration(p)
    return ["-f", "lavfi", "-i", "anullsrc=r=48000:cl=mono"], 0.0


def run(args):
    r = subprocess.run(args, capture_output=True, text=True)
    if r.returncode != 0:
        print("ffmpeg failed:", " ".join(args[:6]), r.stderr[-1500:], flush=True)
    return r.returncode == 0


def duration(path):
    r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", path],
                       capture_output=True, text=True)
    try:
        return float(r.stdout.strip())
    except ValueError:
        return 0.0


def wrap(text, width):
    return [line for para in text.split("\n") for line in (textwrap.wrap(para, width) or [""])]


def lines_filter(name, lines, size, color, y0, step):
    """One drawtext per line, each centred: newlines inside a single drawtext render as boxes on the CI's ffmpeg."""
    out = []
    for k, line in enumerate(lines):
        if not line.strip():
            continue
        p = os.path.join(OUT, "%s_%d.txt" % (name, k))
        with open(p, "w", encoding="utf-8") as f:
            f.write(line)
        out.append(f"drawtext={FONT}:textfile={p}:expansion=none:fontsize={size}:fontcolor={color}:x=(w-tw)/2:y={y0}+{k * step}")
    return ",".join(out)


def card(name, title, body, seconds):
    a_in, a_dur = audio_input("nar_%s.wav" % name)
    seconds = max(seconds, a_dur + 0.6)
    y0 = int(H * 0.36)
    vf = (lines_filter(name + "_t", wrap(title, 22), 56, ACCENT, y0, 70) + "," +
          lines_filter(name + "_b", wrap(body, 38), 28, "0xE8EDF5", y0 + 110, 44))
    out = os.path.join(OUT, name + ".mp4")
    ok = run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", f"color=c={BG}:s={W}x{H}:d={seconds:.2f}", *a_in,
              "-filter_complex", f"[0:v]{vf}[v];[1:a]aresample=48000,apad[a]", "-map", "[v]", "-map", "[a]", "-shortest", *ENC, out])
    return out if ok else None


def segment(i, clip):
    lines = wrap(clip["caption"], 40)
    box = 70 + 44 * len(lines)
    speed = float(clip.get("speed") or 1.0)
    src = os.path.join(OUT, clip["file"])
    a_in, a_dur = audio_input("nar_%02d.wav" % i)
    # hold the last frame long enough for the narration to finish
    hold = max(1.2, a_dur + 0.5 - duration(src) / speed)
    vf = (f"setpts=PTS/{speed},fps=30,scale={W}:{H}:force_original_aspect_ratio=decrease,"
          f"pad={W}:{H}:(ow-iw)/2:(oh-ih)/2:color={BG},tpad=stop_mode=clone:stop_duration={hold:.2f},"
          f"drawbox=x=0:y=ih-{box}:w=iw:h={box}:color=black@0.78:t=fill,"
          + lines_filter("cap_%02d" % i, lines, 29, "white", H - box + 35, 44))
    out = os.path.join(OUT, "seg_%02d.mp4" % i)
    ok = run(["ffmpeg", "-y", "-loglevel", "error", "-i", src, *a_in,
              "-filter_complex", f"[0:v]{vf}[v];[1:a]aresample=48000,apad[a]", "-map", "[v]", "-map", "[a]", "-shortest", *ENC, out])
    return out if ok else None


def main():
    path = os.path.join(OUT, "clips.json")
    if not os.path.exists(path):
        print("no clips.json")
        return 1
    clips = json.load(open(path, encoding="utf-8"))
    parts = [card("intro", "Rugbell", "Rug alarms for the Solana tokens you hold.\nNative Android for Seeker.\nSeeker Connect (MWA) + CoinGecko API", 3.5)]
    parts += [segment(i, c) for i, c in enumerate(clips, 1)]
    parts.append(card("outro", "Rugbell",
                      "Recorded on an Android emulator with the MWA Fake Wallet. Every number and alarm is live CoinGecko API data at recording time, nothing simulated.\n\nData provided by CoinGecko", 4))
    parts = [p for p in parts if p]
    with open(os.path.join(OUT, "concat.txt"), "w", encoding="utf-8") as f:
        f.writelines("file '%s'\n" % p for p in parts)
    joined = os.path.join(OUT, "joined.mp4")
    if not run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", os.path.join(OUT, "concat.txt"), "-c", "copy", joined]):
        return 1
    total = duration(joined)
    final = os.path.join(OUT, "rugbell-demo-video.mp4")
    if total > LIMIT:
        # still too long: speed the whole video up evenly to fit the 3 minute limit
        factor = total / LIMIT
        run(["ffmpeg", "-y", "-loglevel", "error", "-i", joined, "-vf", f"setpts=PTS/{factor:.4f}",
             "-af", f"atempo={min(factor, 2.0):.4f}", *ENC, final])
    else:
        os.replace(joined, final)
    print("segments: %s" % ", ".join("%s %.1fs" % (os.path.basename(p), duration(p)) for p in parts))
    print("video: %.1fs before fit, %.1fs final -> %s" % (total, duration(final), final))
    return 0


if __name__ == "__main__":
    sys.exit(main())
