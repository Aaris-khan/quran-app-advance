"""Reproducible ranking inputs for check_federated_search.py --challenge."""
from collections import defaultdict
from pathlib import Path
import random
import re
import sqlite3
import unicodedata

# Don't manufacture test variants by deleting protected particles.
EXCLUDE = set("لا لم لن غير ليس ما ولا ولم دون فلا وما فما".split())


def arabic(word):
    return re.sub("[^ء-غف-ي]", "", word.translate(str.maketrans("أإآىٱ", "ااايا")))


def roman(word):
    return re.sub("[^a-z]", "", unicodedata.normalize("NFD", (word or "").lower()))


def groups(root: Path):
    cases = defaultdict(list)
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
            random.Random(8273 + surah).shuffle(windows)
            selected = {}
            for num, window in windows:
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
                cases[name].append(query)
    finally:
        db.close()
    cases["manual"] = (root / "tools/voice-search/queries.txt").read_text(encoding="utf-8").splitlines()
    return cases
