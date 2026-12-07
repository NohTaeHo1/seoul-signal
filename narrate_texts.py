#!/usr/bin/env python3
"""texts.json (a list of strings) -> out/n01.wav, n02.wav ... spoken by Kokoro TTS, as 16 kHz mono 16-bit PCM.

Kokoro: open weights under Apache-2.0 (huggingface.co/hexgrad/Kokoro-82M), default voice af_heart.
"""
import json
import os
import subprocess
import sys

import numpy as np
import soundfile as sf
from kokoro import KPipeline

VOICE = "af_heart"


def main(src, out):
    texts = json.load(open(src, encoding="utf-8"))
    pipe = KPipeline(lang_code="a")
    for i, text in enumerate(texts, 1):
        parts = []
        for result in pipe(text, voice=VOICE, speed=1.0):
            audio = result[2] if isinstance(result, tuple) else getattr(result, "audio", None)
            if audio is not None:
                parts.append(audio.detach().cpu().numpy() if hasattr(audio, "detach") else np.asarray(audio))
        raw = os.path.join(out, "k%02d.wav" % i)
        sf.write(raw, np.concatenate(parts) if parts else np.zeros(2400, dtype=np.float32), 24000)
        dst = os.path.join(out, "n%02d.wav" % i)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", raw, "-ar", "16000", "-ac", "1", "-sample_fmt", "s16",
                        "-map_metadata", "-1", "-fflags", "+bitexact", "-flags:a", "+bitexact", dst], check=True)
        print("n%02d.wav %.1fs  %s" % (i, sum(len(p) for p in parts) / 24000, text[:70]), flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1], sys.argv[2]))
