#!/usr/bin/env python3
"""Reads each demo step's caption aloud with Kokoro TTS (open weights, Apache-2.0, CPU), for ci/video.py.

Input: out/clips.json (captions written by ci/demo.py). Output: out/nar_intro.wav, out/nar_NN.wav, out/nar_outro.wav.
The narration says exactly what the caption says, so the video works with or without sound.
"""
import json
import os
import sys

import numpy as np
import soundfile as sf
from kokoro import KPipeline

OUT = os.path.abspath("out")
VOICE = "af_heart"
RATE = 24000

# shared with ci/video.py (the title cards)
INTRO = "Rugbell. Rug alarms for the Solana tokens you hold. A native Android app for Seeker, built on Seeker Connect and the CoinGecko API."
OUTRO = "Recorded on an Android emulator with the Mobile Wallet Adapter Fake Wallet. Every number and alarm is live CoinGecko data. Nothing is simulated."


def speak(pipe, text, path):
    parts = []
    for result in pipe(text, voice=VOICE, speed=1.05):
        audio = result[2] if isinstance(result, tuple) else getattr(result, "audio", None)
        if audio is None:
            continue
        parts.append(audio.detach().cpu().numpy() if hasattr(audio, "detach") else np.asarray(audio))
    if parts:
        sf.write(path, np.concatenate(parts), RATE)
        print("%s: %.1fs" % (os.path.basename(path), sum(len(p) for p in parts) / RATE), flush=True)


def main():
    path = os.path.join(OUT, "clips.json")
    if not os.path.exists(path):
        print("no clips.json")
        return 1
    clips = json.load(open(path, encoding="utf-8"))
    pipe = KPipeline(lang_code="a")  # American English, matches the af_ voices
    speak(pipe, INTRO, os.path.join(OUT, "nar_intro.wav"))
    for i, c in enumerate(clips, 1):
        speak(pipe, c["caption"].replace("MWA", "Mobile Wallet Adapter"), os.path.join(OUT, "nar_%02d.wav" % i))
    speak(pipe, OUTRO, os.path.join(OUT, "nar_outro.wav"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
