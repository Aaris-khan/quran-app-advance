# Recitation sources and delivery

The installed app includes Alafasy and the Urdu translation for every ayah.
The build prepares the [Muallim pack](README.md) separately for individual word
pronunciations. Recitation uses only indexed Opus clips from the installed app.
The URLs below are build inputs.

| Reciter | Edition | Release |
| --- | --- | --- |
| Mishary Rashid Alafasy | `ar.alafasy` | [114 ZIPs](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-ayah-128-ar-alafasy-v1) |

The [import](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50452810552)
used the same [Islamic Network 128 kbps ayah URLs](https://alquran.cloud/cdn) as
earlier app versions. The release holds 6,236 original MP3s, the edition's index
and SHA256SUMS. The reciter retains copyright. This educational preview uses
the recordings under the [AlQuran Cloud terms](https://alquran.cloud/terms-and-conditions)
reviewed on 19 December 2026. Credit Islamic Network and Mishary Rashid Alafasy.
Recheck permissions before commercial use.

## Addressing and verification

Each Surah has one uncompressed ZIP, from `001.zip` to `114.zip`. The entries are
complete recordings named by their global ayah numbers, from `0001.mp3` to
`6236.mp3`. For example, Al-Baqarah 2:1 is `0008.mp3` in `002.zip`.
The app also keeps the source index under `assets/ayah-audio/`. Each 44-byte
big-endian record contains three 32-bit values (MP3 offset, MP3 size, ZIP size)
and the 32-byte SHA-256 of the original MP3. Record zero addresses global ayah 1.
[The source lock](ayah-source.json) pins the index. The offline build check
validates all entries against the verse counts and ZIP layout.

At build time, [the packer](../../tools/opus/pack.py) verifies the Alafasy
index and every original MP3. It [corrects the repeated start of 37:152](../../docs/JUZ_21_30_AUDIO_REVIEW.md)
only for the reviewed source hash. Each ayah gets its own stream and index entry.
The service opens that exact byte range in the installed pack. Invalid or missing
clips stop playback. Word recordings never substitute for an ayah.

## Maintenance

Run `python3 tools/check_offline_contract.py` for the offline checks.
For a public network check with JDK 21, run the following from the repository
root. It downloads all 114 archives, verifies every MP3 against the APK indexes,
and tests direct ranges and partial transfers through GitHub redirects.

```sh
classes=$(mktemp -d)
src=app/src/main/java/com/aaris/quran
javac -d "$classes" "$src/RemoteAudioConfig.java" tools/live-preview/AyahArchive.java "$src/AudioHttpRange.java" tools/ayah_audio/VerifyMirror.java
java -cp "$classes" com.aaris.quran.VerifyMirror ar.alafasy
```

To compare an edition with the provider again, use Python 3.10+ and FFmpeg.
For example, `python3 tools/ayah_audio/mirror.py ar.alafasy build/compare-alafasy`
downloads all 6,236 original files and checks the regenerated index against
the released one. This is a separate maintainer operation. The
[original publishing code](https://github.com/sundamunda299-rok/quran-app-advance/tree/10bb4b460dc2ba7203a5bdd6e86081f1cc0cc71f/tools/ayah_audio)
records the draft IDs and source checksums. Use a new release for a revision. Keep previous
URLs stable for installed app versions. Recheck every reviewed join before
changing editions, the numbering scheme or any source bytes.

## Urdu listening

The headphones open Arabic, Arabic + Urdu and Urdu options. Previous and Next
move by ayah. The slider seeks within the current Arabic or Urdu recording.
Repeat applies after every selected phase finishes. A mode change starts the
current ayah in the new mode. During pause it takes effect when playback resumes.
The on-screen translation and device speech settings stay independent.

The [GitHub data release](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-urdu-2-20220903-v1)
contains 114 original M4A files and SHA256SUMS. The source is
[Internet Archive item 2_20220903_20220903_0442](https://archive.org/details/2_20220903_20220903_0442).
The uploader lists CC0. Recording rights and narrator attribution have not been independently
verified. The app labels the recording as Urdu translation. The Jalandhari Urdu text is the
alignment reference. Some spoken wording differs, including substitutions for the word for God.

The packer verifies the original files, applies the reviewed cue points and
repairs five cut-off Urdu endings with words from the same recording series.
The [listening report](../../docs/JUZ_21_30_AUDIO_REVIEW.md) lists the source verses.

See [maintenance and QA](../../tools/urdu_audio/README.md) for the timing and integrity checks.
Confirm the labelled phases, audio routes, lock screen and live headphone behavior on a device.
