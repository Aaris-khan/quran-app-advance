"""Reproducible ranking inputs for check_federated_search.py --challenge."""
from collections import defaultdict
from types import SimpleNamespace
from pathlib import Path
import random
import re
import sqlite3
import subprocess
import unicodedata

# Don't manufacture test variants by deleting protected particles.
EXCLUDE = set("لا لم لن غير ليس ما ولا ولم دون فلا وما فما".split())


def arabic(word):
    return re.sub("[^ء-غف-ي]", "", word.translate(str.maketrans("أإآىٱ", "ااايا")))


def roman(word):
    return re.sub("[^a-z]", "", unicodedata.normalize("NFD", (word or "").lower()))


def groups(root: Path, holdout=False):
    cases = defaultdict(list)
    # Select a fresh set after tuning. No expected coordinate or literal input
    # from the original challenge (including the manual cases) may reappear.
    excluded, used = set(), set()
    if holdout:
        for group in groups(root).values():
            for query in group:
                coordinate, text = query.split(" ", 1)
                excluded.add(coordinate)
                used.add(text)
    db = sqlite3.connect((root / "app/src/main/assets/quran.sqlite").as_uri() + "?mode=ro", uri=True)
    try:
        for surah in range(1, 115):
            rows = defaultdict(list)
            for verse, ar, en in db.execute("""
                SELECT a.number,w.arabic,w.transliteration FROM word w JOIN ayah a ON a.id=w.ayah_id
                WHERE a.surah=? ORDER BY a.number,w.position""", (surah,)):
                rows[verse].append((arabic(ar), roman(en)))
            windows = [(n, row[i:i+4]) for n, row in rows.items()
                       for i in range(4 if n == 1 and surah not in (1, 9) else 0, len(row)-3)]
            random.Random((20261216 if holdout else 8273) + surah).shuffle(windows)
            selected = {}
            for num, window in windows:
                if f"{surah}:{num}" in excluded:
                    continue
                ar, rom = zip(*window)
                if any(not a or not b for a, b in window) or len(set(ar)) < 4:
                    continue
                key = f"{surah}:{num} "
                selected.setdefault("exact", key + " ".join(ar))
                if EXCLUDE.intersection(ar):
                    continue
                joined = "".join(rom)
                if 14 <= len(joined) <= 35:
                    mid = len(joined) // 2
                    selected.setdefault("joined", key + joined[:mid] + " " + joined[mid:])
                    selected.setdefault("mixed", key + ar[0] + " " + rom[1] + rom[2] + " " + rom[3][:-1])
                    selected.setdefault("missing", key + joined[:5] + joined[6:])
                if len(ar[0]) >= 4 and len(ar[1]) >= 4 and len(ar[3]) >= 5 and ar[1][1] != ar[1][2]:
                    swap = ar[1][0] + ar[1][2] + ar[1][1] + ar[1][3:]
                    selected.setdefault("spelling", key + " ".join((ar[0], swap, ar[2], ar[3][:3])))
            for name, query in selected.items():
                if query.split(" ", 1)[1] not in used:
                    cases[name].append(query)
    finally:
        db.close()
    if not holdout:
        cases["manual"] = (root / "tools/voice-search/queries.txt").read_text(encoding="utf-8").splitlines()
    return cases


def recorded_groups(clips, whisper, java):
    """One independent final per recording. Preserve missing speech as a miss."""
    from replay_recitation import RATE, decode, pcm, recognition, whisper_model

    cases = defaultdict(list)
    model = whisper_model(whisper)
    filter_audio = [*java, "com.aaris.quran.RecitationReplay", "--filter"]
    for surah, first, last in [(102, 6169, 6176), (103, 6177, 6179), (110, 6214, 6216),
                               (111, 6217, 6221), (94, 6091, 6098), (106, 6194, 6197),
                               (107, 6198, 6204), (97, 6126, 6130), (105, 6189, 6193),
                               (112, 6222, 6225)]:
        parts = decode([clips / f"{n}.mp3" for n in range(first, last+1)])
        for speed, level, noise in [(1, 0, 0), (.85, 52, 0), (1.25, 48, 6), (1, 44, 12)]:
            config = SimpleNamespace(speed=speed, attenuate=level, noise=noise, seed=411+first,
                                     lead_ms=800, whisper=whisper)
            _, data = pcm(config, parts)
            filtered = subprocess.check_output(filter_audio, input=data)
            _, events = recognition(config, filtered, model)
            # Associate words by end time only, without aligning the transcript
            # to the expected text. The search engine never sees the coordinate.
            words = []
            for event in events.splitlines():
                end_ms, word = event.split("\t", 1)
                words.append(((int(end_ms) - config.lead_ms) * speed, word))
            start = 0
            for verse, part in enumerate(parts, 1):
                end = start + len(part)*1000/(2*RATE)
                query = " ".join(word for t, word in words if start < t <= end)
                cases[f"recording-{level}dB"].append(f"{surah}:{verse} {query}")
                start = end
        print(f"Recognized surah {surah}", flush=True)
    return cases
