#!/usr/bin/env python3
"""Create local, independently addressable Ogg Opus streams from the locked audio releases."""

import argparse
import concurrent.futures as cf
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile
import threading
import zipfile

ROOT = Path(__file__).resolve().parents[2]
ASSETS = ROOT / "app/src/main/assets"
VAULT = ROOT / "source-vault/quran-audio"
AR = json.loads((VAULT / "ayah-source.json").read_text())
UR = json.loads((ASSETS / "urdu-audio.json").read_text())
WORDS = json.loads((ASSETS / "quran-audio-word-catalog.json").read_text())
BASE = AR["releaseBase"]
VOICE = AR["editions"]["ar.alafasy"]
MAGIC = b"AAROP01\n"
RECORD = struct.Struct(">III")
CLIP_LIMIT = 20 * 1024 * 1024
FFMPEG = ["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-threads", "1"]


def sha(data):
    return hashlib.sha256(data).hexdigest()


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def acquire(cache, url, digest, base=BASE):
    require(url.startswith(base) and base.startswith("https://") and ".." not in url, url)
    relative = url[len(base):]
    require(relative and not relative.startswith("/"), "Invalid asset name")
    target = cache / relative
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_file() and file_digest(target) == digest:
        return target
    with tempfile.TemporaryDirectory(dir=target.parent) as temp:
        path = Path(temp) / "source"
        subprocess.run(["curl", "-q", "--proto", "=https", "-fsSL", "--retry", "4",
                        "--connect-timeout", "40", "--max-time", "600",
                        "--max-filesize", "200000000", "-o", str(path), url], check=True)
        require(file_digest(path) == digest, "Rejected inconsistent source " + url)
        path.replace(target)
    return target


def key(s, a, w=0):
    require(1 <= s <= 114 and 1 <= a < len(UR["surahs"][str(s)]["ms"]) and 0 <= w < 1024,
            f"Invalid coordinate {s}:{a}:{w}")
    return s << 20 | a << 10 | w


def encode(work, fmt, data):
    # Seekable input is important for MP3 gapless metadata. Each file starts a fresh encoder.
    source = work / f"{threading.get_ident()}.{fmt}"
    source.write_bytes(data)
    # The native FFmpeg Opus decoder can introduce a burst in these Muallim
    # recordings (e.g. 34:31:16). Select the reference decoder *before* -i.
    decoder = ["-c:a", "libopus"] if fmt == "opus" else []
    command = FFMPEG + decoder + ["-i", str(source), "-map", "0:a:0", "-vn", "-ar", "24000",
                        "-ac", "1", "-c:a", "libopus", "-b:a", "20k", "-vbr", "constrained",
                        "-application", "audio", "-frame_duration", "40", "-map_metadata", "-1",
                        "-fflags", "+bitexact", "-f", "opus", "pipe:1"]
    audio = subprocess.run(command, stdout=subprocess.PIPE, check=True).stdout
    require(audio.startswith(b"OggS") and b"OpusHead" in audio[:80] and len(audio) > 100,
            f"Encoder returned no Opus audio for {sha(data)}")
    # Do not spend more bytes (or another lossy generation) on an already smaller Opus clip.
    return data if fmt == "opus" and len(data) <= len(audio) else audio


class Writer:
    """Serial pack order is deterministic even when clips finish encoding out of order."""
    def __init__(self, directory, name, workers, scratch):
        self.directory = directory
        self.name = name
        self.scratch = scratch
        self.workers = workers
        self.entries = []
        self.offsets = {}
        self.handle = (scratch / (name + ".ogg")).open("wb")

    def append(self, rows, fmt):
        new = {}
        for address, identity, data in rows:
            if self.name != "words":
                # Whole ayahs always own consecutive, independent byte ranges.
                require(identity not in self.offsets and identity not in new,
                        f"Duplicate ayah source in {self.name} at {address >> 20}:{address >> 10 & 1023}")
            if identity not in self.offsets and identity not in new:
                new[identity] = self.workers.submit(encode, self.scratch, fmt, data)
        for address, identity, _ in rows:
            if identity not in self.offsets:
                audio = new.pop(identity).result()
                self.offsets[identity] = self.handle.tell(), len(audio)
                self.handle.write(audio)
            require(not self.entries or address > self.entries[-1][0], "Duplicate or unordered address")
            self.entries.append((address, *self.offsets[identity]))

    def finish(self):
        size = self.handle.tell()
        self.handle.close()
        count = len(self.entries)
        require(count == (77433 if self.name == "words" else 6236), "Incomplete " + self.name)
        index = self.scratch / (self.name + ".vix")
        with index.open("wb") as f:
            f.write(MAGIC + struct.pack(">II", count, size))
            for entry in self.entries:
                f.write(RECORD.pack(*entry))
        for src in (Path(self.handle.name), index):
            src.replace(self.directory / src.name)
        print(self.name, count, "positions", len(self.offsets), "streams", size, "bytes", flush=True)


def sources(cache, urls):
    # Fetch independent archives concurrently, consume them in Quran order.
    with cf.ThreadPoolExecutor(5) as pool:
        jobs = [pool.submit(acquire, cache, url, digest) for url, digest in urls]
        for number, job in enumerate(jobs, 1):
            yield number, job.result()


def arabic(cache, writer):
    index = (ASSETS / "ayah-audio/ar.alafasy.idx").read_bytes()
    require(sha(index) == VOICE["indexSha256"], "Alafasy index changed")
    base = BASE + VOICE["tag"] + "/"
    sums = acquire(cache, base + "SHA256SUMS", VOICE["checksumsSha256"])
    checksums = {filename: digest for digest, filename in map(str.split, sums.read_text().splitlines())}
    ordinal = 0
    archives = [(base + f"{s:03}.zip", checksums[f"{s:03}.zip"]) for s in range(1, 115)]
    for s, path in sources(cache, archives):
        rows = []
        with zipfile.ZipFile(path) as z:
            for a in range(1, len(UR["surahs"][str(s)]["ms"])):
                _, length, _, digest = struct.unpack_from(">III32s", index, 44 * ordinal)
                ordinal += 1
                data = z.read(f"{ordinal:04}.mp3")
                require(len(data) == length and sha(data) == digest.hex(), f"Alafasy {s}:{a}")
                # Match RecitationDownloads.recitationStart. The locked master repeats 37:151.
                if (s, a) == (37, 152):
                    require(sha(data) == "64e7499e7977a274137f5a6c494f540a1096bd8d6468d2d546ab5f96ac124e77",
                            "Unreviewed 37:152")
                    data = data[209396:]
                rows.append((key(s, a), sha(data), data))
        writer.append(rows, "mp3")
        print("Alafasy", s, ordinal, writer.handle.tell(), flush=True)


def supplemental(cache, writer):
    # Nine verse bodies were absent from the v1 containers. The source has 103 complete
    # recordings for 107 positions. Four explicitly joined pairs share a single clip.
    lock = json.loads((VAULT / "muallim-extra.json").read_text())
    origin = ("https://huggingface.co/datasets/" + WORDS["repo_id"] +
              "/resolve/" + WORDS["source_revision"] + "/muallim/")
    rows = []
    with cf.ThreadPoolExecutor(5) as pool:
        for ref, meta in lock.items():
            s, a = map(int, ref.split(":"))
            jobs = []
            for j, digest in enumerate(meta["sha256"], 1):
                name = f"{s:03}/{s:03}_{a:03}_{j:03}.opus"
                jobs.append(pool.submit(acquire, cache / "muallim", origin + name, digest, origin))
            data = [job.result().read_bytes() for job in jobs]
            positions = meta["positions"]
            require(sorted(set(positions)) == list(range(1, len(jobs)+1))
                    and positions == sorted(positions), "Unordered Muallim mapping " + ref)
            for w, index in enumerate(positions, 1):
                clip = data[index - 1]
                rows.append((key(s, a, w), opus_identity(clip), clip))
    require(len(rows) == 107 and len(writer.entries) == 77326, "Word release changed")
    original = writer.entries
    writer.entries = []
    writer.append(sorted(rows), "opus")
    writer.entries = sorted(original + writer.entries)
    require(len({entry[0] for entry in writer.entries}) == 77433, "Word keys overlap")


def build(name, generator, cache, output, threads):
    output.mkdir(exist_ok=True, parents=True)
    with tempfile.TemporaryDirectory(dir=output.parents[1]) as tmp, cf.ThreadPoolExecutor(threads) as pool:
        writer = Writer(output, name, pool, Path(tmp))
        try:
            generator(cache, writer)
            writer.finish()
        finally:
            writer.handle.close()


def urdu(cache, writer):
    temp = writer.scratch
    tracks = UR["surahs"]
    sizes = temp / "sizes"
    with sizes.open("w") as out:
        for s, t in tracks.items():
            print(s, t["bytes"], file=out)
    source = Path(__file__).resolve().with_name("PrepareUrdu.java")
    subprocess.run(["javac", "-d", str(temp), str(source),
                    str(ROOT / "app/src/main/java/com/aaris/quran/UrduAac.java")], check=True)
    with cf.ThreadPoolExecutor(5) as pool:
        downloads = [pool.submit(acquire, cache, UR["release"] + s + ".m4a", t["sourceSha256"])
                     for s, t in tracks.items()]
        for job in downloads:
            directory = job.result().parent
    subprocess.run(["java", "-cp", str(temp), "com.aaris.quran.PrepareUrdu",
                    str(directory), str(temp), str(sizes)], check=True)
    for s, t in sorted(tracks.items(), key=lambda row: int(row[0])):
        data = (temp / (s + ".aac")).read_bytes()
        require(sha(data) == t["sha256"], "Urdu source " + s)
        offsets = t["offset"][:]
        edit = UR["endings"].get(s)
        if edit:
            # These five source recordings stop in mid-word. Reuse the approved repairs.
            donor = (temp / f"{edit['donor']}.aac").read_bytes()
            v = edit["verse"]
            data = data[:edit["cut"]] + donor[edit["start"]:edit["end"]] + data[offsets[v]:]
            offsets[v:] = edit["offset"]
            require(sha(data) == edit["sha256"], "Urdu ending " + s)
        rows = []
        for a, (start, end) in enumerate(zip(offsets, offsets[1:]), 1):
            clip = data[start:end]
            require(clip.startswith(b"\xff\xf1") and len(clip) == end - start, f"Urdu {s}:{a}")
            rows.append((key(int(s), a), sha(clip), clip))
        writer.append(rows, "aac")
        print("Urdu", s, len(writer.entries), writer.handle.tell(), flush=True)


def opus_identity(data):
    """Only the stream serial and dependent page CRC vary between redundant Ogg copies."""
    normalized = bytearray(data)
    pos = 0
    while pos < len(data):
        require(data[pos:pos+4] == b"OggS" and pos + 27 <= len(data), "Malformed Ogg page")
        table = pos + 27
        end = table + data[pos+26]
        normalized[pos+14:pos+18] = bytes(4)
        normalized[pos+22:pos+26] = bytes(4)
        pos = end + sum(data[table:end])
    require(pos == len(data) and b"OpusHead" in data[:80], "Truncated isolated word")
    return sha(normalized)


def words(cache, writer):
    packs = [WORDS["packs"][f"{s:03}"] for s in range(1, 115)]
    for s, path in sources(cache, [(m["url"], m["sha256"]) for m in packs]):
        meta = packs[s - 1]
        data = path.read_bytes()
        require(data[:9] == b"AARISQW1\n" and len(data) == meta["bytes"], path.name)
        base = 13 + int.from_bytes(data[9:13], "big")
        rows = []
        cursor = 0
        for line in data[13:base].splitlines():
            a, w, offset, size = map(int, line.split(b"\t"))
            require(w > 0 and offset == cursor and 32 <= size <= CLIP_LIMIT, f"Word {s}:{a}:{w}")
            clip = data[base+offset:base+offset+size]
            # Keep every coordinate. Never use spelling, duration or the transcript as a key.
            rows.append((key(s, a, w), opus_identity(clip), clip))
            cursor += size
        require(len(rows) == meta["words"] and base + cursor == len(data), path.name)
        writer.append(rows, "opus")
        print("Words", s, len(writer.entries), len(writer.offsets), writer.handle.tell(), flush=True)

    supplemental(cache, writer)


def file_digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def recipe(name):
    sources = [Path(__file__), ASSETS / "urdu-audio.json"]
    if name == "alafasy":
        sources += [VAULT / "ayah-source.json", ASSETS / "ayah-audio/ar.alafasy.idx"]
    elif name == "urdu":
        sources += [Path(__file__).with_name("PrepareUrdu.java"),
                    ROOT / "app/src/main/java/com/aaris/quran/UrduAac.java"]
    else:
        sources += [ASSETS / "quran-audio-word-catalog.json", VAULT / "muallim-extra.json"]
    return [file_digest(source) for source in sources]


def receipt(name, output):
    return {"recipe": recipe(name),
            "data": file_digest(output / (name + ".ogg")),
            "index": file_digest(output / (name + ".vix"))}


def write_receipt(name, output):
    destination = output.parents[1] / (name + ".opus.json")
    temp = destination.with_suffix(".tmp")
    temp.write_text(json.dumps(receipt(name, output)))
    temp.replace(destination)


def available(name, output):
    marker = output.parents[1] / (name + ".opus.json")
    try:
        return json.loads(marker.read_text()) == receipt(name, output)
    except (OSError, ValueError):
        return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=ROOT / "build/offline-assets/voice")
    parser.add_argument("--cache", type=Path, default=os.environ.get("AARIS_AUDIO_CACHE", ROOT / "build/audio-cache"))
    parser.add_argument("--jobs", type=int, default=min(8, os.cpu_count() or 2))
    parser.add_argument("--only", choices=("alafasy", "urdu", "words"))
    args = parser.parse_args()
    for name, generate in (("alafasy", arabic), ("urdu", urdu), ("words", words)):
        if not args.only or name == args.only:
            if available(name, args.output):
                print("Using prepared", name, flush=True)
                continue
            build(name, generate, args.cache, args.output, args.jobs)
            write_receipt(name, args.output)


if __name__ == "__main__":
    main()
