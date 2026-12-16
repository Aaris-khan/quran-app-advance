#!/usr/bin/env python3
"""Exercise actual federated search with the existing pinned host SQLite adapters.

No dependencies are downloaded or added to the app. Requires the generated Hadith
pack, the same three host JARs used by check_hadith_runtime.py, and Java 17+.
"""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--dependencies", required=True, type=Path)
    diagnostic = parser.add_mutually_exclusive_group()
    diagnostic.add_argument("--challenge", action="store_true", help="Run the extended voice and ranking diagnostic alone")
    diagnostic.add_argument("--holdout", action="store_true", help="Another seed excluding original coordinates and inputs")
    diagnostic.add_argument("--recordings", type=Path, help="Local Arabic clips for the voice search comparison")
    parser.add_argument("--whisper", type=Path, help="Local faster-whisper model for --recordings")
    args = parser.parse_args()
    if bool(args.recordings) != bool(args.whisper):
        parser.error("Use --recordings and --whisper together")
    lock = json.loads((ROOT / "tools/host-search/dependencies.json").read_text())
    jars = []
    for artifact in lock["artifacts"]:
        jar = args.dependencies.resolve() / artifact["file"]
        if not jar.is_file() or hashlib.sha256(jar.read_bytes()).hexdigest() != artifact["sha256"]:
            raise SystemExit("Missing or incorrect host dependency: " + artifact["file"])
        jars.append(jar)
    sources = list((ROOT / "core/src/main/java").rglob("*.java"))
    sources += [source for source in (ROOT / "tools/host-search").rglob("*.java")
                if source.name != "ContentStore.java"]
    sources += list((ROOT / "tools/federated-search").rglob("*.java"))
    sources += [ROOT / "app/src/main/java/com/aaris/quran" / filename
                for filename in ("HadithStore.java", "FederatedSearch.java", "ContentStore.java",
                                 "TranslationStore.java", "EasyHindiStore.java", "ReadingAlignment.java")]
    with tempfile.TemporaryDirectory(prefix="aaris-federated-runtime-") as temporary:
        scratch = Path(temporary)
        classes, files = scratch / "classes", scratch / "files"
        classes.mkdir()
        files.mkdir()
        dependencies = ":".join(map(str, jars))
        subprocess.run([
            "java", "-m", "jdk.compiler/com.sun.tools.javac.Main", "-source", "17",
            "-target", "17", "-Xlint:-options", "-encoding", "UTF-8",
            "-cp", dependencies, "-d", str(classes), *map(str, sources)
        ], check=True)
        if args.challenge or args.holdout or args.recordings:
            from voice_challenge import groups, recorded_groups
            java = ["java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies]
            cases = (recorded_groups(args.recordings, args.whisper, java) if args.recordings
                     else groups(ROOT, holdout=args.holdout))
            queries = "".join(f"{group} {query}\n" for group, rows in cases.items() for query in rows)
            subprocess.run([*java, "com.aaris.quran.VoiceSearchChallenge",
                            str(ROOT / "app/src/main/assets"), str(files), "recordings" if args.recordings else "mixed"],
                           input=queries.encode("utf-8"), check=True, timeout=600)
            return
        subprocess.run([
            "java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies,
            "com.aaris.quran.FederatedRuntimeChecks", str(ROOT / "app/src/main/assets"), str(files)
        ], check=True, timeout=90)
        subprocess.run([
            "java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies,
            "com.aaris.quran.SmartQuranRuntimeChecks", str(ROOT / "app/src/main/assets"), str(files)
        ], check=True, timeout=90)
        subprocess.run([
            "java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies,
            "com.aaris.quran.TranslationBatchRuntimeChecks", str(ROOT / "app/src/main/assets"), str(files)
        ], check=True, timeout=90)
        subprocess.run([
            "java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies,
            "com.aaris.quran.FieldBoundaryRuntimeChecks", str(ROOT / "app/src/main/assets"), str(files)
        ], check=True, timeout=90)
        subprocess.run([
            "java", "-Xmx256m", "-cp", str(classes) + ":" + dependencies,
            "com.aaris.quran.JoinedReadingRuntimeChecks", str(ROOT / "app/src/main/assets")
        ], check=True, timeout=90)


if __name__ == "__main__":
    main()
