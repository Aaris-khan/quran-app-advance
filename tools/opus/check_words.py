#!/usr/bin/env python3
"""Check known Opus decoder bursts against the cached original Muallim clips."""

import argparse
from array import array
from math import sqrt
import os
from pathlib import Path
import struct
import subprocess
import sys

from pack import BASE, FFMPEG, MAGIC, RECORD, ROOT, WORDS, key, require, sha


# These isolated words gained short bursts in the original offline preview.
PROBES = [(2, 57, 12), (3, 154, 50), (3, 162, 6), (4, 11, 4), (5, 118, 4),
          (11, 82, 6), (15, 74, 3), (20, 12, 7), (20, 114, 13), (23, 18, 6), (34, 31, 16)]


def source_clip(cache, s, a, w):
    meta = WORDS["packs"][f"{s:03}"]
    data = (cache / meta["url"].removeprefix(BASE)).read_bytes()
    require(sha(data) == meta["sha256"], f"Wrong word source for Surah {s}")
    base = 13 + int.from_bytes(data[9:13], "big")
    for line in data[13:base].splitlines():
        verse, word, start, size = map(int, line.split())
        if (verse, word) == (a, w):
            return data[base + start:base + start + size]
    raise ValueError(f"Missing word {s}:{a}:{w}")


def levels(clip):
    # Use the reference decoder on both sides so the test itself cannot add the burst.
    cmd = FFMPEG + ["-c:a", "libopus", "-i", "pipe:0", "-ar", "24000", "-ac", "1",
                    "-f", "f32le" if sys.byteorder == "little" else "f32be", "pipe:1"]
    pcm = array("f", subprocess.run(cmd, input=clip, stdout=subprocess.PIPE, check=True).stdout)
    # Ten milliseconds per window. A full-clip average can hide a loud click.
    return len(pcm), [sqrt(sum(v*v for v in pcm[i:i+240]) / 240)
                      for i in range(0, len(pcm)-239, 240)]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache", type=Path, default=os.environ.get("AARIS_AUDIO_CACHE", ROOT / "build/audio-cache"))
    parser.add_argument("--output", type=Path, default=ROOT / "build/offline-assets/voice")
    args = parser.parse_args()
    index = (args.output / "words.vix").read_bytes()
    audio = args.output / "words.ogg"
    require(struct.unpack(">8sII", index[:16]) == (MAGIC, 77433, audio.stat().st_size), "Invalid word index")
    rows = {k: (off, length) for k, off, length in RECORD.iter_unpack(index[16:])}
    require(len(rows) == 77433, "Missing or repeated word key")
    with audio.open("rb") as stream:
        for s, a, w in PROBES:
            off, size = rows[key(s, a, w)]
            stream.seek(off)
            before, src = levels(source_clip(args.cache, s, a, w))
            after, dst = levels(stream.read(size))
            label = f"{s}:{a}:{w}"
            require(abs(before-after) <= 1 and src and dst, "Changed duration at " + label)
            excess = max(y-x for x, y in zip(src, dst))
            require(excess < 0.15, f"Unexpected RMS increase at {label} (+{excess:.3f})")
            print(label, f"max RMS increase {excess:.3f}")


if __name__ == "__main__":
    main()
