# Recitation sources and delivery

The installed app includes Alafasy and the Urdu translation for every ayah.
The build also prepares the [Muallim pack](README.md). Husary and Minshawi are
cached on request. `RemoteAudioConfig` resolves runtime URLs for the immutable
archives. A future mirror must preserve all relative release paths, range support and hashes.
The sections below describe the master recordings and the range downloader.

| Reciter | Edition | Release |
| --- | --- | --- |
| Mishary Rashid Alafasy | `ar.alafasy` | [114 ZIPs](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-ayah-128-ar-alafasy-v1) |
| Mahmoud Khalil Al-Husary | `ar.husary` | [114 ZIPs](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-ayah-128-ar-husary-v1) |
| Mohamed Siddiq al-Minshawi | `ar.minshawi` | [114 ZIPs](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-ayah-128-ar-minshawi-v1) |

The [import](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50452810552)
used the same [Islamic Network 128 kbps ayah URLs](https://alquran.cloud/cdn) as
earlier app versions. Each release holds 6,236 original MP3s, the edition's index
and SHA256SUMS. The reciters retain copyright. This educational preview uses
the recordings under the [AlQuran Cloud terms](https://alquran.cloud/terms-and-conditions)
reviewed on 19 December 2026. Credit Islamic Network and each reciter.
Recheck permissions before commercial use.

## Addressing and verification

Each Surah has one uncompressed ZIP, from `001.zip` to `114.zip`. The entries are
complete recordings named by their global ayah numbers, from `0001.mp3` to
`6236.mp3`. For example, Al-Baqarah 2:1 is `0008.mp3` in `002.zip`.
The app also keeps the source indexes under `assets/ayah-audio/`. Each 44-byte
big-endian record contains three 32-bit values (MP3 offset, MP3 size, ZIP size)
and the 32-byte SHA-256 of the original MP3. Record zero addresses global ayah 1.
[The source lock](ayah-source.json) pins each index. The offline build check
validates all entries against the verse counts and ZIP layout.

`RecitationDownloads` first checks the existing v2 recording and its local
checksum. A cache miss uses a bounded HTTPS range. A Surah download can fetch
consecutive missing entries together, verifying and saving one MP3 at a time.
A partial MP3 resumes at the corresponding ZIP position with its validator.
The app rejects unexpected intervals, wrong hashes and undecodable downloads.
The [reviewed playback cuts](../../docs/JUZ_21_30_AUDIO_REVIEW.md) still apply
to the original recordings. The build obtains word recordings from the separate
[Muallim release](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-word-audio-muallim-v1-9796e08).
Bulk downloads require keeping the app open. Saved recordings survive restart.

## Maintenance

Run `python3 tools/check_offline_contract.py` for the offline checks.
For a public network check with JDK 21, run the following from the repository
root. It downloads all 342 archives, verifies every MP3 against the APK indexes,
and tests direct ranges and partial transfers through GitHub redirects.

```sh
classes=$(mktemp -d)
src=app/src/main/java/com/aaris/quran
javac -d "$classes" "$src/RemoteAudioConfig.java" "$src/AyahArchive.java" "$src/AudioHttpRange.java" tools/ayah_audio/VerifyMirror.java
for voice in ar.alafasy ar.husary ar.minshawi; do
  java -cp "$classes" com.aaris.quran.VerifyMirror "$voice"
done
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

The same Play sheet offers Arabic only, Arabic followed by Urdu for each ayah,
and Urdu only. The selected Arabic voice and the listening mode are independent.
Next and Previous move by ayah. Repeat applies to the whole selected sequence.
A mode change begins at the current ayah. Translation-only playback can follow the
recording continuously, with reader highlights updated from the player clock.
The selected reading translation and the existing device speech controls are unchanged.

The [GitHub data release](https://github.com/sundamunda299-rok/quran-app-advance/releases/tag/quran-urdu-2-20220903-v1)
contains 114 original M4A files and SHA256SUMS. The source is
[Internet Archive item 2_20220903_20220903_0442](https://archive.org/details/2_20220903_20220903_0442).
The uploader lists CC0. Recording rights and narrator attribution have not been independently
verified. The app labels the recording as Urdu translation. The Jalandhari Urdu text is the
alignment reference. Some spoken wording differs, including substitutions for the word for God.

The app obtains each Surah following a Play or Download action.
Five cut-off Urdu endings use words from the same recording series.
The [listening report](../../docs/JUZ_21_30_AUDIO_REVIEW.md) lists the source verses.
If needed, 77 and 79 also fetch a short byte range from 45 and 89 respectively.
The five additional playback copies use about 20.5 MB together.
Urdu uses approximately 1.05 GB for the complete set. Allow additional working space
for the current download, up to about 85 MB. The three Arabic voices share this cache.
Both mode downloads the missing recordings for the selected reciter and the shared Urdu track.
Download All uses the same queue, Pause and Resume controls as the Arabic catalog.

See [maintenance and QA](../../tools/urdu_audio/README.md) for the timing and integrity checks.
Confirm the labelled phases, audio routes, lock screen and live headphone behavior on a device.
