# Urdu audio maintenance

The files under this directory are maintenance tools. A normal app build uses the committed catalog and performs no network requests. The reader never fetches audio from the Archive or from the alignment model provider.

## Rebuild the index

Use Python 3.12+, NumPy, RapidFuzz, FFmpeg and ONNX Runtime. Keep all working files outside the app. The GitHub Actions jobs are manual, so an app push cannot republish the audio.

1. Run `python3 tools/urdu_audio/mirror.py /tmp/urdu/source`. This verifies each original against the Archive size and SHA-1. Compare the resulting SHA256SUMS with the release. A recording change requires a fresh snapshot and release tag.
2. Run **Align Urdu translation recordings**. Its 16 balanced jobs verify the source bytes, then extract time-coded MMS labels and energy levels. Unzip all result archives into `/tmp/urdu/emissions`. For a local rerun, use the model and SHA-256 in the workflow and run `python3 tools/urdu_audio/recognize.py --model align.onnx --source /tmp/urdu/source --output /tmp/urdu/emissions 1 9 67`. The model and its emissions are build-time tools only.
3. Run `python3 tools/urdu_audio/align.py --emissions /tmp/urdu/emissions --output /tmp/urdu/aligned 1 9 67`. Check the beginning and end of each pilot. Omit the three numbers for all Surahs, or supply a list to rerun a batch.
4. Check the Urdu reference against the heard labels on both sides of each suspect transition. Where necessary, record the start of the next spoken ayah as integer milliseconds under its Surah and ayah key in `review.json`. A single shared boundary avoids overlap. A nonzero first boundary identifies the separate opening before ayah 1. Fatiha and Tawbah both start at zero.
5. Run `python3 tools/urdu_audio/catalog.py --source /tmp/urdu/source --aligned /tmp/urdu/aligned --work /tmp/urdu/adts --samples /tmp/urdu/samples`. Inspect `review-flags.json`, which reports Surah, ayah, words per second, approximate phonetic match, token shift and pause score. The samples cover the first, middle and last ayahs. Rebuild after reviewing corrections.
6. Run `python3 tools/check_offline_contract.py`. Run the live-preview JUnit classes AudioLifecycleTest, DownloadLifecycleTest and DownloadUiTest with `-Daaris.urduFatiha=/tmp/urdu/source/1.m4a` to include the real-file tests. Run Android packaging with `./gradlew :app:assembleDebug`.

## How timing works

MMS emits one distribution every 20 ms. The aligner collapses CTC peaks, matches the normalized Urdu transcript in order using edit distance, and refines adjacent boundaries jointly using local phonetic similarity and measured pauses. This tolerates some spoken substitutions. Automatic alignment can leave timing errors, especially when the narrator joins adjacent verses. The Android index stores one pair of time and byte offsets per boundary, plus an exclusive final boundary. All starts are rounded to complete AAC frames (1024 samples at 44.1 kHz).

The local recording is a single ADTS stream for each Surah. It is validated against a separate FFmpeg-generated SHA-256. Android opens a bounded descriptor for individual translations and one continuous range for translation-only playback through the end of the Surah. Only that continuous range needs a position observer. No timer can advance a mixed-mode track past its byte limit. Changing any source or cue requires an updated catalog in the app.

## First recording release

The [import](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50227794273)
and [speech extraction](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50228025755)
cover all 114 original files (1,041,378,386 bytes). The on-device AAC copies total
1,048,853,268 bytes. Their hashes match the outputs of FFmpeg stream copy. All 6,236
bounded clips decoded independently at 44.1 kHz and their lengths matched the indexed
intervals within 1.1 ms. This checks packet integrity and duration.

The first pass flagged 176 ayahs for inspection. Some groups overlap. There were
90 transitions without a clear detected pause, 69 low phonetic scores, 9 larger
alignment shifts and 17 slow readings of isolated letters. Those diagnostics refer
to the automatic path, so they remain visible after a boundary adjustment.
The 65 start-time overrides in [review.json](review.json) reflect closer inspection of
speech labels and energy around the cuts. They include 2:144, 2:268, 42:2 and 112:2.
The recording sometimes paraphrases the reference. Joined phrases can still sound
abrupt. The full corpus has not been independently reviewed by ear.

## Follow-up listening review

The 2026-12-18 audit reproduced the index from the saved MMS outputs, decoded
the app's Java-rewrapped ranges independently and compared the phonetic labels
on each side with the reference. Listening included the original and adjusted
cuts below. Times are actual shared frame boundaries in milliseconds.

| Next ayah | Previous | Updated | What changed |
| --- | ---: | ---: | --- |
| 2:21 | 195071 | 195140 | Keep the vowel of “hai” before “logo”. |
| 2:272 | 4800911 | 4799959 | Keep the address to the Prophet with the blessing. |
| 4:130 | 2286608 | 2288141 | Finish “bara meherban hai” in 4:129. |
| 6:71 | 952390 | 952529 | Finish “the” in 6:70 before “kaho”. |
| 16:39 | 434817 | 434933 | Keep the end of “jaante” before “taake”. |
| 20:99 | 756460 | 756344 | Keep the opening of “is tarah” together. |
| 21:92 | 827373 | 826561 | Start with “logo”. |
| 24:21 | 227881 | 227950 | Finish “raheem hai” before “momino”. |
| 25:24 | 247919 | 247989 | Keep the tail of “denge” before “us din”. |
| 26:206 | 930191 | 930145 | Keep the onset of “phir”. |
| 36:4 | 16138 | 16091 | Keep the initial sibilant of “seedhe”. |
| 36:35 | 223980 | 223097 | Start with “taaki yeh”. |
| 37:41 | 191170 | 191100 | Keep the onset of “yahi” with 37:41. |
| 37:138 | 579663 | 579709 | Keep the previous vowel with “ho” before “aur raat”. |
| 38:23 | 171386 | 171503 | Finish “dijiye” before “baat yeh hai”. |
| 39:10 | 174777 | 173778 | Start with the address “aye nabi”. |
| 42:17 | 227765 | 227927 | Finish “azaab hai” before “Allah”. |
| 44:26 | 140481 | 140504 | Finish “gaye” before “aur khetiyan”. |
| 47:4 | 46115 | 45650 | Keep the conjunction “pas” with “jab tum”. |
| 48:10 | 94668 | 93460 | Start with the address “aye nabi”. |
| 51:24 | 96340 | 95341 | Start with the address “aye nabi”. |
| 57:7 | 70380 | 69451 | Start with “logo”. |
| 73:4 | 12841 | 14814 | Keep “ya us se kuch kam qiyam karo” with 73:3. |
| 84:11 | 52779 | 51897 | Keep “to woh” with the following phrase. |
| 86:17 | 60558 | 57237 | Move “to aye nabi” and the blessing to 86:17. |
| 87:5 | 23499 | 23452 | Preserve the onset of “phir” after “ugaaya”. |
| 106:2 | 8057 | 8011 | Preserve the onset of “yaani”. |

The last five reviewed changes were 37:41, 44:26, 73:4, 86:17 and 106:2.
For 73:3–4 the archived Jalandhari text divides the sentence differently
from the Arabic. The audio follows the Arabic words for “or a little less”
in 73:3 and “or a little more” in 73:4. The reader labels the audible
wording separately on these two cards and preserves the archived edition.

## Juz 21–30 follow-up

The [listening report](../../docs/JUZ_21_30_AUDIO_REVIEW.md) details two additional
AAC lead-ins and the five Urdu ending repairs. Keep the original track offsets in
`surahs`. The `ENDINGS` entries in `catalog.py` use zero-based AAC frames relative to
the original verse, with an exclusive donor end. Rebuild the catalog after any
timing change and listen to each splice again. The generated `endings` entries
hold the replacement cue suffixes, source ranges and verified playback hashes.
Use `-Daaris.endingOutput=/absolute/existing/directory` with the real-file tests
to export the five Java playback files for independent decoding outside Git.

The reciter of the translation says “Ameen” after 1:7. It remains part of the recording.
The reader identifies Jalandhari as a written reference. Spoken wording varies.

Separately, the Islamic Network 128 kbps Alafasy file 3940 repeats 37:151
before 37:152. The service skips the repeat only for the reviewed digest.
Pass `-Daaris.alafasy3940=/path/to/3940.mp3` and
`-Daaris.urduFatiha=/path/to/1.m4a` to AudioLifecycleTest to exercise both
real-file paths. The Android simulator checks descriptor ranges and callbacks.
Audio hardware and playback on a physical phone require separate testing.

## Offline Opus boundary review

Seventeen Urdu starts moved later by one to twelve AAC frames (23–279 ms).
At each join the preceding word or its trailing sound extended into the next
clip. Both playback paths use the same shared boundary. The table lists the
start of the **next** ayah in milliseconds after frame rounding.

| Ayah | Previous | Updated |
| --- | ---: | ---: |
| 2:19 | 154622 | 154691 |
| 2:144 | 2146383 | 2146499 |
| 2:171 | 2568150 | 2568266 |
| 2:197 | 3121017 | 3121110 |
| 3:113 | 1534351 | 1534444 |
| 3:153 | 2059169 | 2059285 |
| 4:2 | 27330 | 27400 |
| 4:13 | 299119 | 299212 |
| 4:65 | 1211849 | 1212012 |
| 6:48 | 598169 | 598448 |
| 7:144 | 1835909 | 1836002 |
| 22:8 | 123971 | 124041 |
| 23:30 | 214994 | 215040 |
| 26:98 | 490777 | 490800 |
| 28:71 | 869193 | 869309 |
| 54:12 | 70473 | 70565 |
| 54:18 | 106185 | 106278 |

Regenerate the Opus assets after any timing edit. Each Urdu ayah in the
offline pack is an independent stream. Only the legacy continuous AAC path
uses the decoder clock to look up the current ayah.
