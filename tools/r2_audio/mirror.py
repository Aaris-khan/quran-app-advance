#!/usr/bin/env python3
"""Build, sync and audit the immutable release set. No credentials or network in app builds."""
import argparse
import concurrent.futures
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import urllib.request
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
ASSETS = ROOT / "app/src/main/assets"
ORIGIN = "https://github.com/sundamunda299-rok/quran-app-advance/releases/download/"
# SHA-256 of the sorted map of keys -> [size, SHA-256], from the five GitHub releases.
SNAPSHOT = "8bb8b976017dca1d0172e2e525df2e71a9075ebdb5875b70f7ba1be7f7189d8c"
INDEX = struct.Struct(">III32s")
URDU = json.loads((ASSETS / "urdu-audio.json").read_text())
WORDS = json.loads((ASSETS / "quran-audio-word-catalog.json").read_text())
ARABIC = json.loads((ROOT / "source-vault/quran-audio/ayah-source.json").read_text())


def require(ok, name):
    if not ok:
        raise ValueError(name)


def encode(files):
    return json.dumps(files, separators=(",", ":"), sort_keys=True)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def plan(directory):
    files = {}
    for voice, meta in ARABIC["editions"].items():
        tag = meta["tag"] + "/"
        sums = tag + "SHA256SUMS"
        if directory:
            data = (directory / sums).read_bytes()
        else:
            with urllib.request.urlopen(ORIGIN + sums, timeout=35) as response:
                require(response.url.startswith("https://") and response.status == 200, sums)
                data = response.read(16384)
        require(sha(data) == meta["checksumsSha256"], sums)
        files[sums] = [len(data), sha(data)]
        hashes = {k: h for h, k in (line.split() for line in data.decode("ascii").splitlines())}
        name = voice + ".idx"
        index = (ASSETS / "ayah-audio" / name).read_bytes()
        require(sha(index) == hashes[name] == meta["indexSha256"], name)
        files[tag + name] = [len(index), sha(index)]
        ordinal = 0
        for n in range(1, 115):
            name = f"{n:03}.zip"
            size = INDEX.unpack_from(index, ordinal * INDEX.size)[2]
            files[tag + name] = [size, hashes[name]]
            ordinal += len(URDU["surahs"][str(n)]["ms"]) - 1
        require(ordinal == 6236 and len(hashes) == 115, tag)

    tag = URDU["release"].removeprefix(ORIGIN)
    sums = ""
    for n in range(1, 115):
        track = URDU["surahs"][str(n)]
        files[f"{tag}{n}.m4a"] = [track["sourceBytes"], track["sourceSha256"]]
        sums += f"{track['sourceSha256']}  {n}.m4a\n"
    files[tag + "SHA256SUMS"] = [len(sums), sha(sums.encode())]
    for pack in WORDS["packs"].values():
        files[pack["url"].removeprefix(ORIGIN)] = [pack["bytes"], pack["sha256"]]
    # Preserve the historical release catalog byte-for-byte. Only the APK catalog directs requests.
    files[WORDS["release_base_url"].removeprefix(ORIGIN) + "/catalog.json"] = [
        31722, "6bbbe9b6ca3cb53da19f99a6f331ad707575c826e939e9e45b2556e295611c36"]
    require(sha(encode(files).encode()) == SNAPSHOT, "Release set changed. Review the app catalogs and release pins.")
    return files


def audit(directory, files):
    for key, (size, digest) in files.items():
        path = directory / key
        with path.open("rb") as data:
            require(path.stat().st_size == size and hashlib.file_digest(data, "sha256").hexdigest() == digest, key)
    for voice, meta in ARABIC["editions"].items():
        index = (ASSETS / "ayah-audio" / (voice + ".idx")).read_bytes()
        ordinal = 0
        for n in range(1, 115):
            path = directory / meta["tag"] / f"{n:03}.zip"
            with zipfile.ZipFile(path) as archive, path.open("rb") as raw:
                require(len(archive.infolist()) == len(URDU["surahs"][str(n)]["ms"]) - 1, path)
                for member in archive.infolist():
                    offset, length, size, digest = INDEX.unpack_from(index, ordinal * INDEX.size)
                    ordinal += 1
                    raw.seek(offset)
                    require(member.filename == f"{ordinal:04}.mp3" and member.compress_type == 0
                            and member.file_size == length and path.stat().st_size == size
                            and member.header_offset + 38 == offset
                            and hashlib.sha256(raw.read(length)).digest() == digest, (voice, ordinal))
        print(voice, ordinal, "MP3s verified against the APK")
    total = 0
    for number, pack in WORDS["packs"].items():
        path = directory / pack["url"].removeprefix(ORIGIN)
        with path.open("rb") as data:
            require(data.read(9) == b"AARISQW1\n", path)
            length = int.from_bytes(data.read(4), "big")
            entries = data.read(length).splitlines()
            require(len(entries) == pack["words"], path)
            base = data.tell()
            position = 0
            seen = set()
            for row in entries:
                verse, word, offset, size = map(int, row.split())
                require(offset == position and size >= 32 and 0 < verse < len(URDU["surahs"][str(int(number))]["ms"])
                        and word > 0 and (verse, word) not in seen, (number, row))
                seen.add((verse, word))
                data.seek(base + offset)
                require(data.read(4) == b"OggS", (number, row))
                position += size
            require(base + position == pack["bytes"], number)
            total += len(seen)
    print(total, "isolated words and 114 Urdu source hashes verified")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


def remote(host, key, spec, token):
    size, expected = spec
    client = urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(host + key, headers={"Accept-Encoding": "identity"})
    if token:
        req.method = "POST"
        req.add_header("Authorization", "Bearer " + token)
        with client.open(req, timeout=240) as response:
            result = json.loads(response.read(1024))
            require(result.get("key") == key and result.get("state") in ("copied", "verified"), key)
        return
    with client.open(req, timeout=180) as response:
        require(response.status == 200 and response.headers.get("Content-Length") == str(size)
                and response.headers.get("ETag") == '"' + expected + '"', key)
        digest = hashlib.sha256()
        # Check a real resume interval against the full object separately.
        start = size // 2
        cursor = 0
        probe = bytearray()
        for block in iter(lambda: response.read(1024 * 1024), b""):
            digest.update(block)
            end = cursor + len(block)
            if cursor < start + 4096 and end > start:
                probe.extend(block[max(0, start - cursor):start + 4096 - cursor])
            cursor = end
        require(cursor == size and len(probe) == min(4096, size - start) and digest.hexdigest() == expected, key)
    end = start + len(probe) - 1
    req.add_header("Range", f"bytes={start}-{end}")
    req.add_header("If-Range", '"' + expected + '"')
    with client.open(req, timeout=45) as response:
        require(response.status == 206 and response.headers.get("Content-Range") == f"bytes {start}-{end}/{size}"
                and response.read(len(probe) + 1) == probe, key)


def enable(host):
    # Only a verified URL goes into the next Android build. No server-side feature flag or key.
    target = ROOT / "app/src/main/java/com/aaris/quran/AudioMirror.java"
    old = target.read_text()
    line = 'static final AudioMirror RELEASE = new AudioMirror("' + host + '");'
    updated, matches = re.subn(r'static final AudioMirror RELEASE = new AudioMirror\("[^"]*"\);', line, old)
    require(matches == 1, "Review the Android audio mirror declaration")
    target.write_text(updated)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["bundle", "audit", "sync", "verify"])
    parser.add_argument("--directory", type=Path, help="Local tag/filename tree for offline checksums or audit")
    parser.add_argument("--host", help="Dedicated HTTPS Worker root, ending in /")
    parser.add_argument("--enable", action="store_true", help="Write verified HTTPS root into the next app build")
    args = parser.parse_args()
    if args.enable and args.action != "verify":
        parser.error("--enable is available only after a successful verify")
    files = plan(args.directory)
    print(len(files), "objects,", sum(s for s, _ in files.values()), "bytes")
    if args.action == "audit":
        if not args.directory:
            parser.error("audit requires --directory")
        audit(args.directory, files)
    elif args.action == "bundle":
        output = ROOT / "build/r2-audio"
        output.mkdir(exist_ok=True, parents=True)
        for name in ("reader.mjs", "importer.mjs"):
            (output / name).write_text("const FILES=" + encode(files) + ";\nconst ORIGIN=" +
                                       json.dumps(ORIGIN) + ";\n" + (HERE / name).read_text())
        print(output)
    else:
        if not re.fullmatch(r"https://[a-z0-9-]+(?:[.][a-z0-9-]+)+/", args.host or ""):
            parser.error("supply the exact HTTPS Worker root")
        token = None
        if args.action == "sync":
            token = os.environ.get("IMPORT_TOKEN", "")
            if len(token) < 32:
                parser.error("import requires a temporary IMPORT_TOKEN")
        with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
            for n, _ in enumerate(pool.map(lambda k: remote(args.host, k, files[k], token), files), 1):
                if n % 20 == 0 or n == len(files):
                    print(args.action, n, "/", len(files), flush=True)
        if args.enable:
            enable(args.host)


if __name__ == "__main__":
    main()
