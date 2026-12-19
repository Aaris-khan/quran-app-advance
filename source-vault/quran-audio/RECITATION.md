# Optional whole-ayah recitation

This is independent of the pinned, isolated Muallim word-pronunciation containers.
Word taps still play complete isolated recordings. Whole-ayah playback never
supplies timestamps or sliced audio to the word-learning engine.

The Arabic catalog is limited to Mishary Rashid Alafasy (default), Mahmoud Khalil Al-Husary
and Mohamed Siddiq al-Minshawi, using the edition IDs and 128 kbps ayah format
documented at https://alquran.cloud/cdn (checked 2026-09-23).

Rights basis: https://alquran.cloud/terms-and-conditions, section IV, states that
recitations are offered for free non-commercial redistribution, streaming and
personal/educational downloads; reciters retain copyright. The app remains a
non-commercial preview and credits the reciter and Islamic Network. Recheck terms
before distribution or monetization. No blanket public-domain claim is made.

These sources are **REMOTE_OPTIONAL**, not owned mirrored snapshots. This change
does not archive the recitation bytes in GitHub, promise upstream permanence, or
turn a local integrity hash into a recording-rights or authenticity certificate.
Acquiring an owned mirror requires a separate pinned catalog of source hashes and
recording-rights review. Existing mirrored word audio remains independent.

The only network owner is `RecitationDownloads`. A user Play/Download action starts
acquisition; startup and all content builds stay offline. Each complete MP3 is
validated as decodable audio, installed locally and bound to a local SHA-256 digest.
Surah readiness is specific to reciter and Surah. Bulk downloads retain complete ayahs. A partial response can resume
when the response validator and byte interval agree. Provider failure leaves Quran/Hadith/translation/search intact.

Foreground playback owns a media session, audio focus, notification controls and
completion-driven ayah transitions. Bulk downloads currently require keeping the
app open; completed files survive restart. Real-device playback, incoming-call,
lockscreen, headset and offline/download-failure tests are release gates.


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
