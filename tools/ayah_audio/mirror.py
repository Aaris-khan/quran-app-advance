#!/usr/bin/env python3
"""One-time educational mirror. Normal app builds never invoke this tool."""
import argparse
import concurrent.futures
import hashlib
import http.client
from pathlib import Path
import re
import struct
import subprocess
import threading
import time
import urllib.error
import urllib.request
import zipfile

ROOT = Path(__file__).resolve().parents[2]
NAMES = {"ar.alafasy": "Mishary Rashid Alafasy", "ar.husary": "Mahmoud Khalil Al-Husary",
         "ar.minshawi": "Mohamed Siddiq al-Minshawi"}
ORIGIN = "https://cdn.islamic.network/quran/audio/128/"
REPO = "sundamunda299-rok/quran-app-advance"
ENTRY = struct.Struct(">III32s")  # offset, length, archive size, original SHA-256
LIMIT = 20 * 1024 * 1024
gate = threading.Lock()
next_request = 0.0


def counts():
    path = ROOT / "core/src/main/java/com/aaris/quran/core/RecitationAddress.java"
    values = re.search(r"COUNTS\s*=\s*\{([^}]+)", path.read_text())[1]
    result = [int(x) for x in values.split(",")]
    if len(result) != 114 or sum(result) != 6236 or min(result) < 1:
        raise ValueError("Invalid Surah coordinates")
    return result


def reviewed():
    path = ROOT / "app/src/main/java/com/aaris/quran/ReviewedRecitation.java"
    source = path.read_text()
    pairs = re.findall(r'add\("([^"]+)",\s*(\d+),\s*"([a-f0-9]{64})"', source)
    pins = {(name, int(number)): value for name, number, value in pairs}
    if not pins or len(pins) != source.count('add("'):
        raise ValueError("Unrecognized reviewed recording")
    pins["ar.alafasy", 3940] = "64e7499e7977a274137f5a6c494f540a1096bd8d6468d2d546ab5f96ac124e77"
    return pins


def wait_turn():
    # Space requests, including retries, below the provider's 10/s and 70/7s limits.
    global next_request
    with gate:
        time.sleep(max(0, next_request - time.monotonic()))
        next_request = time.monotonic() + 0.12


def fetch(edition, number, pins):
    global next_request
    url = f"{ORIGIN}{edition}/{number}.mp3"
    for attempt in range(8):
        wait_turn()
        try:
            request = urllib.request.Request(url, headers={
                "User-Agent": "Aaris-Quran/1.0 (educational cache; github.com/" + REPO + ")",
                "Accept-Encoding": "identity"})
            with urllib.request.urlopen(request, timeout=35) as response:
                data = response.read(LIMIT + 1)
                if (response.status != 200 or not response.url.startswith("https://")
                        or not 512 <= len(data) <= LIMIT
                        or int(response.headers.get("Content-Length", len(data))) != len(data)):
                    raise OSError("Bad MP3 response")
            digest = hashlib.sha256(data).hexdigest()
            if pins.get((edition, number), digest) != digest:
                raise ValueError(f"Reviewed MP3 has changed: {edition} {number} {digest}")
            # A few reviewed cuts straddle MP3 frame boundaries. Require decoded
            # samples, retaining even the boundary bytes in the archive.
            decode = subprocess.run(["ffmpeg", "-nostdin", "-v", "error", "-threads", "1",
                                     "-f", "mp3", "-i", "pipe:0", "-map", "0:a:0",
                                     "-ac", "1", "-ar", "8000", "-f", "s16le", "pipe:1"],
                                    input=data, capture_output=True, timeout=45)
            if decode.returncode or len(decode.stdout) < 1600:
                raise OSError("Missing decodable MP3 audio")
            return data
        except (OSError, EOFError, http.client.HTTPException, subprocess.TimeoutExpired) as exc:
            if attempt == 7:
                raise RuntimeError(f"Could not fetch {url}") from exc
            delay = min(90, 2 ** (attempt + 1))
            if isinstance(exc, urllib.error.HTTPError) and exc.code == 429:
                retry = exc.headers.get("Retry-After", "")
                delay = max(delay, 10, int(retry) if retry.isdecimal() else 0)
                with gate:
                    next_request = max(next_request, time.monotonic() + delay)
            print(f"Retry {number} after {delay}s: {exc}")
            time.sleep(delay)


def archive(path, first, clips):
    with zipfile.ZipFile(path, "w", allowZip64=False) as pack:
        for number, clip in enumerate(clips, first):
            info = zipfile.ZipInfo(f"{number:04d}.mp3")
            pack.writestr(info, clip, compress_type=zipfile.ZIP_STORED)
    size = path.stat().st_size
    index = bytearray()
    with zipfile.ZipFile(path) as pack, path.open("rb") as raw:
        for info, clip in zip(pack.infolist(), clips, strict=True):
            offset = info.header_offset + len(info.FileHeader())
            raw.seek(offset)
            if raw.read(len(clip)) != clip or pack.read(info) != clip:
                raise ValueError("MP3 range mismatch")
            index += ENTRY.pack(offset, len(clip), size, hashlib.sha256(clip).digest())
    return index


def build(edition, directory):
    directory.mkdir(parents=True, exist_ok=True)
    pins = reviewed()
    index = bytearray()
    first = 1
    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        for surah, count in enumerate(counts(), 1):
            clips = list(pool.map(lambda n: fetch(edition, n, pins), range(first, first + count)))
            index += archive(directory / f"{surah:03d}.zip", first, clips)
            first += count
            print(f"{edition} Surah {surah}: {first - 1}/6236 MP3s checked")
    if len(index) != 6236 * ENTRY.size:
        raise ValueError("Incomplete mirror")
    (directory / f"{edition}.idx").write_bytes(index)
    files = sorted(directory.glob("*.zip")) + [directory / f"{edition}.idx"]
    (directory / "SHA256SUMS").write_text("".join(f"{digest(p)}  {p.name}\n" for p in files))


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description="Recreate a reciter's ZIPs and index for comparison")
    parser.add_argument("edition", choices=NAMES)
    parser.add_argument("directory", type=Path)
    args = parser.parse_args()
    if args.directory.exists() and any(args.directory.iterdir()):
        parser.error("Use an empty output directory")
    build(args.edition, args.directory)
    original = ROOT / "app/src/main/assets/ayah-audio" / f"{args.edition}.idx"
    if digest(original) != digest(args.directory / original.name):
        raise SystemExit("Upstream audio or ZIP layout has changed. Review before making a new release.")
