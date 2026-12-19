#!/usr/bin/env python3
"""Static guard for Aaris's offline-first isolated-word Quran pronunciation contract.

Quran text, Hadith, search, learning and recall remain local. Runtime network access is allowed only
after a user requests audio. Pronunciation itself must use complete isolated word
clips; timestamp slicing of a full-Surah recording is forbidden.
"""
import hashlib
import json
import re
import struct
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
MANIFEST=ROOT/"app/src/main/AndroidManifest.xml"
APP_JAVA=ROOT/"app/src/main/java"
ASSETS=ROOT/"app/src/main/assets"
GRADLE=ROOT/"app/build.gradle"
AUDIO_DOWNLOADER=APP_JAVA/"com/aaris/quran/QuranAudioDownloadManager.java"
AUDIO_STORE=APP_JAVA/"com/aaris/quran/QuranAudioStore.java"
AUDIO_PLAYER=APP_JAVA/"com/aaris/quran/WordAudioPlayer.java"
AUDIO_LOCK=ROOT/"source-vault/quran-audio/on-demand-source-lock.json"
AUDIO_CATALOG=ASSETS/"quran-audio-word-catalog.json"
RELEASE_BASE="https://github.com/sundamunda299-rok/quran-app-advance/releases/download/"
AYAH_CATALOG=APP_JAVA/"com/aaris/quran/AyahArchive.java"
RECITATION_DOWNLOADER=APP_JAVA/"com/aaris/quran/RecitationDownloads.java"

# This helper can only cancel an existing transfer or inspect its retry headers.
AUDIO_TRANSFER=APP_JAVA/"com/aaris/quran/AudioTransfer.java"
TRANSFER_IMPORTS={"java.net.HttpURLConnection","java.net.SocketException",
                  "java.net.SocketTimeoutException","java.net.UnknownHostException"}

NETWORK_IMPORTS=("java.net.","okhttp3.","retrofit2.","io.ktor.client.")
ALLOWED_BUILD_SCRIPTS={
    "tools/check_offline_contract.py",
    "tools/build_content.py",
    "tools/prepare_open_hadith_data.py",
    "tools/build_hadith.py",
    "tools/build_translations.py",
    # Reviewed local-only Hindi compiler, authored note lookup and structural validator.
    # These read checked-in text/JSON only; none imports a network client or executes downloads.
    "tools/build_easy_hindi.py",
    "tools/easy_hindi_notes.py",
    "tools/easy_hindi_clauses.py",
    "tools/validate_easy_hindi.py",
    # Network-free HadeethEnc source readers used only against checked-in, hash-locked XLSX files.
    "tools/hadeethenc_source.py",
    "tools/hadeethenc_xlsx.py",
}


def fail(message):
    raise SystemExit("OFFLINE CONTRACT FAILED: "+message)


def check_ayah_catalog(count):
    lock=json.loads((ROOT/"source-vault/quran-audio/ayah-source.json").read_text())
    archive=AYAH_CATALOG.read_text()
    remote=(AYAH_CATALOG.parent/"RemoteAudioConfig.java").read_text()
    voices={"ar.alafasy","ar.husary","ar.minshawi"}
    if (lock.get("schema")!=1 or lock.get("releaseBase")!=RELEASE_BASE
            or set(lock.get("editions",{}))!=voices or RELEASE_BASE not in remote
            or "RemoteAudioConfig.resolve" not in archive
            or "quran-ayah-128-" not in archive or "cdn.islamic.network" in archive):
        fail("recitation release binding changed")
    record=struct.Struct(">III32s")
    for voice,meta in lock["editions"].items():
        data=(ASSETS/"ayah-audio"/(voice+".idx")).read_bytes()
        if (meta["tag"]!="quran-ayah-128-"+voice.replace(".","-")+"-v1"
                or len(data)!=6236*record.size or hashlib.sha256(data).hexdigest()!=meta["indexSha256"]):
            fail("missing or changed recitation index for "+voice)
        number=audio_bytes=zip_bytes=0
        for surah in range(1,115):
            n=count[str(surah)]
            # ZIP_STORED, eight-character MP3 names, no extra fields or comments.
            # Each local header is 38 bytes, each central entry 54 and the trailer 22.
            next_offset=38
            total=None
            for _ in range(n):
                offset,size,expected,digest=record.unpack_from(data,number*record.size)
                if (offset!=next_offset or not 512<=size<=20*1024*1024 or not any(digest)
                        or (total is not None and expected!=total)):
                    fail(f"invalid {voice} MP3 range at global ayah {number+1}")
                next_offset=offset+size+38
                total=expected
                audio_bytes+=size
                number+=1
            if next_offset-38+n*54+22!=total:
                fail(f"invalid {voice} ZIP size at Surah {surah}")
            zip_bytes+=total
        if audio_bytes!=meta["mp3Bytes"] or zip_bytes!=meta["zipBytes"]:
            fail("wrong recording byte totals for "+voice)


def check_urdu_catalog():
    source=ROOT/"source-vault/translations/urdu_jalandhari.json"
    lock=json.loads((ROOT/"source-vault/quran-audio/urdu-source.json").read_text())["files"]
    catalog=json.loads((ASSETS/"urdu-audio.json").read_text())
    tracks=catalog["surahs"]
    if (catalog.get("schema")!=1 or len(tracks)!=114 or len(lock)!=114 or
            catalog.get("textSha256")!=hashlib.sha256(source.read_bytes()).hexdigest() or
            catalog.get("release")!=RELEASE_BASE+"quran-urdu-2-20220903-v1/"):
        fail("Urdu audio catalog no longer matches the verified text or mirror")
    count={str(s):0 for s in range(1,115)}
    for row in json.loads(source.read_text(encoding="utf-8"))["quran"]:
        count[str(row["chapter"])]+=1
    if sum(count.values())!=6236:fail("incomplete Urdu text")
    for s,n in count.items():
        track=tracks[s]
        if track["sourceBytes"]!=lock[s][0] or track["bytes"]!=track["offset"][-1]:
            fail("wrong Urdu source or length in Surah "+s)
        for field in ("sha256","sourceSha256"):
            if not re.fullmatch("[a-f0-9]{64}",track[field]):fail("invalid Urdu digest in "+s)
        for key in ("ms","offset"):
            cuts=track[key]
            if (len(cuts)!=n+1 or cuts[0]<0 or (cuts[0]==0)!=(s in ("1","9"))
                    or any(a>=b for a,b in zip(cuts,cuts[1:]))):
                fail("invalid Urdu ayah boundaries in Surah "+s)
    # Repaired playback can shift later cues, but cannot change any other verse's audio.
    expected={"45":(37,45),"51":(60,51),"74":(37,74),"77":(50,45),"79":(46,89)}
    endings=catalog.get("endings",{})
    if set(endings)!=set(expected):fail("missing or unreviewed Urdu ending")
    for s,(verse,donor) in expected.items():
        edit=endings[s]
        original=tracks[s]
        other=tracks[str(donor)]
        start,end,cut=edit["start"],edit["end"],edit["cut"]
        offsets=original["offset"]
        delta=cut+end-start-offsets[verse]
        if ((edit["verse"],edit["donor"])!=(verse,donor)
                or not offsets[verse-1]<cut<offsets[verse]
                or not 0<=start<end<=other["bytes"] or end-start>65536
                or (s==str(donor) and end>cut)
                or edit["sha256"]==original["sha256"] or not re.fullmatch("[a-f0-9]{64}",edit["sha256"])
                or edit["bytes"]!=original["bytes"]+delta
                or edit["offset"]!=[x+delta for x in offsets[verse:]]):
            fail("invalid Urdu ending in Surah "+s)
        ms=edit["ms"]
        before=original["ms"][verse:]
        if (len(ms)!=len(before) or ms[0]<=original["ms"][verse-1]
                or any(abs((t-u)-(ms[0]-before[0]))>1 for t,u in zip(ms,before))):
            fail("invalid Urdu ending times in Surah "+s)
        if s!=str(donor):
            sizes=edit["sizes"]
            if (not sizes or any(x<1 or x>8184 for x in sizes)
                    or sum(sizes)+7*len(sizes)!=end-start
                    or not 0<=edit["position"]<=other["sourceBytes"]-sum(sizes)):
                fail("invalid Urdu source interval in Surah "+s)
    check_ayah_catalog(count)
    # A review entry identifies one shared boundary. A catalog rebuilt without
    # the overrides would still be contiguous, but could split a spoken phrase.
    reviewed=json.loads((ROOT/"tools/urdu_audio/review.json").read_text())
    for address,ms in reviewed.items():
        surah,ayah=address.split(":")
        index=int(ayah)-1
        frame=round(ms*44.1/1024)
        if not 0<=index<count[surah] or tracks[surah]["ms"][index]!=round(frame*1024/44.1):
            fail("missing reviewed Urdu cue at "+address)


def main():
    manifest=MANIFEST.read_text(encoding="utf-8")
    if manifest.count("android.permission.INTERNET")!=1:
        fail("on-demand pronunciation requires exactly one INTERNET permission")

    offenders=[]
    for path in APP_JAVA.rglob("*.java"):
        text=path.read_text(encoding="utf-8")
        if path == AUDIO_TRANSFER:
            imports = re.findall(r"^\s*import\s+(?:static\s+)?([\w.*]+)\s*;", text, re.MULTILINE)
            for name in imports:
                if name.startswith(NETWORK_IMPORTS) and name not in TRANSFER_IMPORTS:
                    offenders.append(f"AudioTransfer may not import {name}")
            if re.search(r"\b(?:openConnection|openStream|connect|getInputStream|getOutputStream)\s*\(|https?://", text):
                offenders.append("AudioTransfer must not initiate network requests")
            continue
        for prefix in NETWORK_IMPORTS:
            if re.search(r"^\s*import\s+"+re.escape(prefix),text,re.MULTILINE):
                if path.resolve() not in {AUDIO_DOWNLOADER.resolve(),RECITATION_DOWNLOADER.resolve()}:
                    offenders.append(f"{path.relative_to(ROOT)} imports {prefix}*")
    if offenders:
        fail("; ".join(offenders))

    if any(p.is_file() and ("bukhari-v" in p.name.lower() or "bukhari-hi-" in p.name.lower())
           for p in ASSETS.rglob("*")):
        fail("Hadith Hindi data cannot be bundled with the Arabic edition")

    recitation=RECITATION_DOWNLOADER.read_text(encoding="utf-8")
    if ('cdn.islamic.network' in recitation or 'AyahArchive.url(reciter,a.surah)' not in recitation or
        'RecitationAddress.globalNumber(a)' not in recitation or
        'archive.clip(reciter,global)' not in recitation or
        'clip.sha256.equals(sha)' not in recitation or
        'connection.setRequestProperty("Range",clip.range(existing))' not in recitation or
        'setInstanceFollowRedirects(true)' not in recitation or
        'connection.getURL().getProtocol()' not in recitation or
        'redirected away from HTTPS' not in recitation or
        'connection.setRequestProperty("Range","bytes="+existing+"-")' not in recitation or
        'connection.setRequestProperty("If-Range",state.validator)' not in recitation or
        'connection.getHeaderField("Content-Range")' not in recitation or
        'ayahReady(reciter,a,QuranReference.ayahCount(a.surah))' not in recitation or
        'verifiedAudioFile(audio,digest,expectedLength)' not in recitation or
        'expected.equals(ContentStore.hash(audio))' not in recitation):
        fail("optional whole-ayah audio lost its pinned source, resumable HTTPS boundary or local corruption check")

    if not AUDIO_DOWNLOADER.is_file() or not AUDIO_STORE.is_file() or not AUDIO_PLAYER.is_file() or not AUDIO_LOCK.is_file():
        fail("isolated-word Quran pronunciation wiring is incomplete")
    lock=json.loads(AUDIO_LOCK.read_text(encoding="utf-8"))
    if lock.get("schema")!=2 or lock.get("delivery")!="ISOLATED_WORD_SURAH_CONTAINER_V1":
        fail("unsupported isolated-word audio source lock")
    if lock.get("repo_id")!="zaibihassan/Quranic-Word-By-Word-Audio-Data":
        fail("isolated-word source repository changed")
    if lock.get("style")!="muallim" or lock.get("extension")!="opus":
        fail("isolated-word pronunciation style/format changed")
    if lock.get("download_policy")!="EXPLICIT_USER_ACTION_ONLY":
        fail("Quran pronunciation may only download after explicit user action")
    if lock.get("resume_policy")!="REVISION_SCOPED_PARTIAL_HTTP_RANGE":
        fail("Quran pronunciation resume policy is not revision-scoped")
    if lock.get("playback_policy")!="COMPLETE_ISOLATED_CLIP_FROM_ZERO_TO_NATURAL_COMPLETION":
        fail("Quran pronunciation playback policy no longer requires complete isolated clips")
    if lock.get("apk_policy")!="GENERATED_OFFLINE_OPUS":
        fail("Quran pronunciation APK policy changed")
    if int(lock.get("canonical_quran_audio_words") or 0)!=77326:
        fail("canonical isolated-word count changed")

    downloader=AUDIO_DOWNLOADER.read_text(encoding="utf-8")
    store=AUDIO_STORE.read_text(encoding="utf-8")
    player=AUDIO_PLAYER.read_text(encoding="utf-8")
    revision=str(lock.get("revision") or "")
    alignment=str(lock.get("canonical_quran_alignment_sha256") or "")
    if len(revision)!=40 or revision not in store:
        fail("runtime isolated-word source revision differs from reviewed lock")
    if len(alignment)!=64 or alignment not in store:
        fail("runtime pronunciation Quran alignment differs from reviewed lock")
    if lock.get("repo_id") not in store:
        fail("runtime pronunciation source identity differs from reviewed lock")
    if "AARISQW1" not in store or "ISOLATED_WORD_SURAH_CONTAINER_V1" not in store:
        fail("runtime isolated-word container parser is missing")
    if "HttpURLConnection" not in downloader:
        fail("audio downloader no longer has the reviewed HTTPS boundary")
    if 'setRequestProperty("Range","bytes="+existing+"-")' not in downloader:
        fail("audio downloader lost resumable HTTP Range support")
    if '".partial-"+SOURCE_REVISION.substring(0,12)' not in store:
        fail("partial audio is no longer scoped to the immutable source revision")

    # This is the core pronunciation rule: never seek into a continuous recitation and never stop
    # it on a guessed timestamp. Each MediaPlayer data source must already be one complete word clip.
    forbidden_player_tokens=("seekTo(","SEEK_CLOSEST","startMs","endMs","postDelayed(")
    found=[token for token in forbidden_player_tokens if token in player]
    if found:
        fail("timestamp/full-Surah word slicing returned: "+", ".join(found))
    if "setDataSource(opened.getFD(),clip.offset,clip.length)" not in player:
        fail("player no longer addresses one complete isolated clip by byte range")

    # Playback/storage must never contain a network fallback.
    for rel in (
        "com/aaris/quran/QuranAudioStore.java",
        "com/aaris/quran/WordAudioPlayer.java",
        "com/aaris/quran/AmbientRecallService.java",
    ):
        text=(APP_JAVA/rel).read_text(encoding="utf-8")
        # Catalog provenance/download URLs may be stored as inert strings. These classes must not
        # have any networking capability; only QuranAudioDownloadManager may open a connection.
        if re.search(r"URLConnection|HttpURLConnection|java\.net\.",text):
            fail(f"{rel} contains network-capable code; only QuranAudioDownloadManager may download")

    content_store=(APP_JAVA/"com/aaris/quran/ContentStore.java").read_text(encoding="utf-8")
    quran_app=(APP_JAVA/"com/aaris/quran/QuranApp.java").read_text(encoding="utf-8")
    if "audio_alignment_sha256" not in content_store or "audioAlignmentHash" not in quran_app:
        fail("runtime pronunciation is not bound to stable semantic Quran word identity")

    # Catalog is tiny metadata only. Every public URL/hash must be fixed before release.
    if not AUDIO_CATALOG.is_file():
        fail("isolated-word Surah catalog is missing from base assets")
    catalog=json.loads(AUDIO_CATALOG.read_text(encoding="utf-8"))
    release_base=str(catalog.get("release_base_url") or "")
    if (catalog.get("schema")!=1 or catalog.get("delivery")!="ISOLATED_WORD_SURAH_CONTAINER_V1" or
        catalog.get("container_magic")!="AARISQW1" or catalog.get("repo_id")!=lock.get("repo_id") or
        catalog.get("source_revision")!=revision or
        catalog.get("canonical_quran_alignment_sha256")!=alignment or
        int(catalog.get("canonical_quran_audio_words") or 0)!=77326 or
        int(catalog.get("surahs") or 0)!=114 or
        release_base!=RELEASE_BASE+"quran-word-audio-muallim-v1-9796e08"):
        fail("isolated-word Surah catalog binding is invalid")
    packs=catalog.get("packs")
    if not isinstance(packs,dict) or len(packs)!=114:
        fail("isolated-word Surah catalog must contain exactly 114 packs")
    words=0
    total_bytes=0
    for s in range(1,115):
        key=f"{s:03d}";meta=packs.get(key)
        if not isinstance(meta,dict):
            fail(f"missing Surah pack metadata: {key}")
        url=str(meta.get("url") or "")
        sha=str(meta.get("sha256") or "")
        count=int(meta.get("words") or 0);size=int(meta.get("bytes") or 0)
        if (url!=f"{release_base}/{key}.aqp" or not re.fullmatch(r"[a-f0-9]{64}",sha) or
            count<1 or size<64):
            fail(f"invalid immutable Surah pack metadata: {key}")
        words+=count
        total_bytes+=size
    if words!=77326:
        fail("catalog Surah word totals do not equal canonical pronunciation coverage")
    if total_bytes!=int(catalog.get("total_bytes") or 0):
        fail("catalog Surah byte totals do not equal declared download size")

    # Keep raw sources out of versioned assets. Only the generated, bounded Opus set ships.
    check_urdu_catalog()
    binary_suffixes={".ogg",".vix",".aac",".m4a",".aqp",".opus",".pb",".pack",".zip",".mp3",".download",".tmp"}
    accidental=[p for p in ASSETS.rglob("*") if p.is_file() and p.suffix.lower() in binary_suffixes]
    if accidental:
        fail("Quran pronunciation binary found in APK assets: "+", ".join(str(p.relative_to(ROOT)) for p in accidental))

    gradle=GRADLE.read_text(encoding="utf-8")
    network_maintainer_scripts={
        *(p.name for p in (ROOT/"tools").glob("acquire_*.py")),
        "complete_quran_audio_pack.py",
        "build_word_audio_surah_packs.py",
        "ayah_audio/mirror.py",
    }
    for name in sorted(network_maintainer_scripts):
        if name in gradle:
            fail(f"normal Android build references maintainer acquisition/packing tool {name}")
    if "assets.srcDir activeQuranAudioSource" in gradle or "verifyQuranAudioPack" in gradle:
        fail("legacy monolithic Quran audio is still wired into the APK build")

    invoked=set(re.findall(r"['\"](tools/[A-Za-z0-9_.-]+\.py)['\"]",gradle))
    unexpected=invoked-ALLOWED_BUILD_SCRIPTS
    if unexpected:
        fail("unreviewed Python build scripts: "+", ".join(sorted(unexpected)))

    print("Offline source locks intact. Original audio stays outside versioned assets.")


if __name__=="__main__":
    main()
