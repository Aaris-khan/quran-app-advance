#!/usr/bin/env python3
"""Replay short, local test recordings through VoiceGain, a host ASR and the local reader.

No network, recording or downloads. This optional experiment is separate from the
app, CI and the deterministic ReaderFollowTest. See docs/RECITATION_SEARCH_2026_12_16.md.
"""
import argparse
import hashlib
import json
import os
import re
import sqlite3
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
RATE = 16000
FRAME = RATE // 50
FORMAT = ("-f", "s16le", "-ar", str(RATE), "-ac", "1")
FFMPEG = ("ffmpeg", "-loglevel", "error", "-protocol_whitelist", "file,pipe")


def host(dependencies, work):
    lock = json.loads((ROOT / "tools/host-search/dependencies.json").read_text())
    jars = []
    for artifact in lock["artifacts"]:
        jar = dependencies.resolve() / artifact["file"]
        if hashlib.sha256(jar.read_bytes()).hexdigest() != artifact["sha256"]:
            raise ValueError("Incorrect dependency " + jar.name)
        jars.append(str(jar))
    files = list((ROOT / "core/src/main/java").rglob("*.java"))
    files += list((ROOT / "tools/host-search/android").rglob("*.java"))
    files += [ROOT / "app/src/main/java/com/aaris/quran" / (name + ".java") for name in
              ("ContentStore", "TranslationStore", "EasyHindiStore", "ReadingAlignment")]
    files.append(ROOT / "tools/federated-search/RecitationReplay.java")
    subprocess.run(["javac", "--release", "17", "-encoding", "UTF-8", "-cp", os.pathsep.join(jars),
                    "-d", str(work), *map(str, files)], check=True)
    return ["java", "-Xmx128m", "-cp", os.pathsep.join([str(work), *jars]), "com.aaris.quran.RecitationReplay"]


def decode(files):
    return [subprocess.check_output([*FFMPEG, "-i", str(path.resolve()), *FORMAT, "pipe:1"])
            for path in files]


def pcm(args, parts):
    import numpy as np
    raw = b"".join(parts)
    adjusted = subprocess.check_output([*FFMPEG, *FORMAT, "-i", "pipe:0", "-af", f"atempo={args.speed}",
                                        "-f", "s16le", "pipe:1"], input=raw)
    samples = np.frombuffer(adjusted, dtype="<i2").astype(float)
    samples *= 10 ** (-args.attenuate / 20)
    if args.lead_ms:
        samples = np.r_[np.zeros(RATE * args.lead_ms // 1000), samples]
    reference = np.round(samples).astype("<i2").tobytes()
    if args.noise:
        rng = np.random.default_rng(args.seed)
        samples += args.noise * (rng.standard_normal(len(samples))
                                + .7 * np.sin(2 * np.pi * 60 * np.arange(len(samples)) / RATE))
    return reference, np.clip(np.round(samples), -32768, 32767).astype("<i2").tobytes()


def frame_quality(reference, filtered, threshold):
    """Equal-weight active frames. Projection removes the gain of each block."""
    import numpy as np
    count = min(len(reference), len(filtered)) // (2 * FRAME)
    ref, out = (np.frombuffer(data, dtype="<i2", count=count*FRAME).astype(float).reshape(count, FRAME)
                for data in (reference, filtered))
    energy = (ref*ref).sum(axis=1)
    active = energy >= FRAME * threshold**2
    if active.any():
        projection = (ref*out).sum(axis=1)**2 / np.maximum(energy, 1)
        residual = (out*out).sum(axis=1) - projection
        ratios = 10*np.log10(np.maximum(projection[active], 1) / np.maximum(residual[active], 1))
        print(f"Active frames {len(ratios)}, mean projected signal to residual {ratios.mean():.4f} dB",
              flush=True)


def score_surah(start, events):
    """Diagnostic for whole surahs recorded without the printed preface."""
    def normalize(text):
        text = text.replace("ىٰ", "ى").replace("ٰ", "ا").translate(str.maketrans("أإآٱى", "ااااي"))
        return re.sub("[^ء-غف-ي ]", "", text).split()

    _, surah, _ = start.split(":")
    db = sqlite3.connect((ROOT / "app/src/main/assets/quran.sqlite").as_uri() + "?mode=ro", uri=True)
    try:
        words = normalize(" ".join(row[0] for row in db.execute(
            "SELECT arabic FROM ayah WHERE surah=? ORDER BY number", (int(surah),))))
    finally:
        db.close()
    if int(surah) not in (1, 9):
        words = words[4:]
    heard = normalize(" ".join(row.split("\t")[-1] for row in events.splitlines()))
    previous = list(range(len(heard) + 1))
    for i, word in enumerate(words):
        current = [i+1]
        for j, token in enumerate(heard):
            current.append(min(current[-1]+1, previous[j+1]+1, previous[j]+(word != token)))
        previous = current
    print(f"Independent recognizer word edits {previous[-1]} over {len(words)} reference words", flush=True)


def describe(name, data):
    import numpy as np
    samples = np.frombuffer(data, dtype="<i2").astype(float)
    print(f"{name} {len(samples)/RATE:.3f}s RMS {np.sqrt(np.mean(samples**2)):.1f} "
          f"peak {max(abs(samples)):.0f}", flush=True)


def whisper_model(directory):
    from faster_whisper import WhisperModel
    return WhisperModel(str(directory.resolve()), device="cpu", compute_type="int8",
                        cpu_threads=3, local_files_only=True)


def recognition(args, data, model=None):
    if args.whisper:
        import numpy as np
        if model is None:
            model = whisper_model(args.whisper)
        segments, _ = model.transcribe(np.frombuffer(data, dtype="<i2").astype(np.float32) / 32768,
                                       language="ar", beam_size=4, temperature=0., word_timestamps=True,
                                       condition_on_previous_text=False, vad_filter=False)
        return "--words", "".join(f"{int(w.end*1000)}\t{w.word.strip()}\n"
                                  for segment in segments for w in segment.words if w.word.strip())
    import vosk
    vosk.SetLogLevel(-1)
    recognizer = vosk.KaldiRecognizer(vosk.Model(str(args.vosk.resolve())), RATE)
    callbacks, previous = [], ""
    for offset in range(0, len(data), FRAME * 2):
        done = recognizer.AcceptWaveform(data[offset:offset + FRAME * 2])
        text = json.loads(recognizer.Result() if done else recognizer.PartialResult())["text" if done else "partial"]
        if text and (text != previous or done):
            callbacks.append(f"{offset * 500 // RATE + 20}\t{int(done)}\t{text}\n")
        previous = text
    final = json.loads(recognizer.FinalResult())["text"]
    if final:
        callbacks.append(f"{len(data)*500//RATE}\t1\t{final}\n")
    return "--events", "".join(callbacks)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dependencies", type=Path, required=True)
    model = parser.add_mutually_exclusive_group(required=True)
    model.add_argument("--corpus", action="store_true", help="Replay every ayah locally without audio or an ASR")
    model.add_argument("--whisper", type=Path, help="Local faster-whisper model directory")
    model.add_argument("--vosk", type=Path, help="Local Vosk model directory")
    parser.add_argument("--speed", type=float, default=1.5)
    parser.add_argument("--attenuate", type=float, default=42)
    parser.add_argument("--lead-ms", type=int, default=0, help="Leading background duration in ms")
    parser.add_argument("--noise", type=float, default=0, help="White noise RMS in PCM units, plus a 60 Hz tone at 0.7x")
    parser.add_argument("--seed", type=int, default=411)
    parser.add_argument("--score-surah", action="store_true",
                        help="Score a complete local Whisper recording without the printed preface")
    parser.add_argument("--start", default="Q:1:1")
    parser.add_argument("files", nargs="*", type=Path)
    args = parser.parse_args()
    if not 0 <= args.lead_ms <= 5000 or not 0 <= args.noise <= 32767 or args.seed < 0:
        parser.error("Use a 0–5000 ms lead, noise 0–32767 and nonnegative seed")
    if args.score_surah and (not args.whisper or not re.fullmatch(r"Q:(?:[1-9]|[1-9][0-9]|10[0-9]|11[0-4]):1", args.start)):
        parser.error("Scoring requires --whisper and --start Q:SURAH:1")
    if args.corpus == bool(args.files):
        parser.error("Provide audio files only with --whisper or --vosk")
    if not 0.5 <= args.speed <= 2 or not 0 <= args.attenuate <= 80:
        parser.error("Use speed 0.5–2 and attenuation 0–80 dB")
    with tempfile.TemporaryDirectory(prefix="aaris-replay-") as temporary:
        work = Path(temporary)
        command = host(args.dependencies, work)
        if args.corpus:
            subprocess.run([*command, "--corpus", str(ROOT / "app/src/main/assets"), str(work)], check=True)
            return
        reference, raw = pcm(args, decode(args.files))
        filtered = subprocess.check_output([*command, "--filter"], input=raw)
        if not filtered:
            parser.error("Provide at least one complete 20 ms audio frame")
        describe("Input", raw)
        describe("Filtered", filtered)
        if args.noise:
            frame_quality(reference, filtered, args.noise)
        mode, events = recognition(args, filtered)
        if args.score_surah:
            score_surah(args.start, events)
        if not events:
            raise SystemExit("Recognizer supplied no words")
        print("Audio time (ms)\tSpeech\tAnchor\tWord (1-based)", flush=True)
        subprocess.run([*command, mode, str(ROOT / "app/src/main/assets"), str(work), args.start],
                       check=True, input=events.encode("utf-8"))


if __name__ == "__main__":
    main()
