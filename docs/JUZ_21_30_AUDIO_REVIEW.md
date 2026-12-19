# Juz 21–30 audio review

Reviewed against `2ac67e7` on 2026-12-19. Each ayah has three Arabic recordings and one shared Urdu range. The last two columns count changes at the boundary between adjacent ayahs.

| Juz | Ayahs | Urdu ranges | Arabic files | Urdu flags reviewed | Arabic joins changed | Urdu cuts changed |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 21 | 29:46–33:30 | 178 | 534 | 4 | 2 | 0 |
| 22 | 33:31–36:27 | 169 | 507 | 7 | 2 | 0 |
| 23 | 36:28–39:31 | 357 | 1,071 | 16 | 5 | 1 |
| 24 | 39:32–41:46 | 175 | 525 | 4 | 4 | 0 |
| 25 | 41:47–45:37 | 246 | 738 | 9 | 2 | 1 |
| 26 | 46:1–51:30 | 195 | 585 | 4 | 3 | 0 |
| 27 | 51:31–57:29 | 399 | 1,197 | 16 | 8 | 0 |
| 28 | 58:1–66:12 | 137 | 411 | 5 | 2 | 0 |
| 29 | 67:1–77:50 | 431 | 1,293 | 30 | 5 | 0 |
| 30 | 78:1–114:6 | 564 | 1,692 | 32 | 9 | 0 |
| **Total** | **29:46–114:6** | **2,851** | **8,553** | **127** | **42** | **2** |

## Arabic

Decoded every 128 kbps catalog download from Alafasy, Husary and Minshawi. Compared time-coded [Quran FastConformer CTC](https://huggingface.co/yousifgamalo/quran-asr-onnx/tree/90fc0a4a2d94368d09d9530cd46139bfeeeb6824) output with the local Tanzil verse order, cross-checked the three readers and examined both ends of clips. Recognition misses some isolated letters and repeated phrases. Listening resolved the low match at Minshawi 40:1 as the correct Ha Mim. Alafasy 37:152 was checked with its existing digest-specific start. No new whole-ayah swap was confirmed.

The 40 Husary and two Minshawi joins affect 83 files. Husary 29:58 participates on both sides. Some clips contained the start of the next word, including “dhalika” at Husary 42:22–23. Other clips required preceding quiet frames because the opening MP3 data depends on the bit reservoir in the previous file. Two downloads split a frame between files at 52:48–49 and 54:28–29. Recovering these frames requires omitting the tags between the two payloads. Both Minshawi joins retain one copy of a shared frame.

Listened to the corrected transitions. Independently decoded all 83 outputs and compared samples from frames 6 through 30 of each corrected start to decoding the corresponding joined stream. All 42 comparisons matched within 0.00001 on a normalized scale. Only the pinned source digests use these cuts. A direct tap on the second verse can fetch the preceding MP3 if it is absent from the cache. Original downloads remain intact.

## Urdu

Verified all 86 source hashes and the app's Java AAC rewrap. The 10 ms energy traces matched the [saved MMS extraction](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50228025755). Reproduced the Jalandhari phonetic alignment and compared the actual reviewed ranges with speech labels. Decoded all 2,851 ranges independently, including the revised cuts. Every duration was within 1.1 ms of the indexed interval. Listened around all 127 automatically flagged starts and checked additional close joins and short endings.

| Next ayah | Old ms | New ms | New byte offset | Listening check |
| --- | ---: | ---: | ---: | --- |
| 38:35 | 301279 | 301256 | 4911527 | Keep the initial “aur” in “aur dua ki” after “ruju ki”. |
| 44:46 | 231155 | 231131 | 3767918 | Keep “jis tarah” together after “khaulega”. |

Each cut moves one quiet AAC frame into the next range to prime the decoder. The app shares the boundary between both verses. These two changes keep their original audio hashes.

### Five repaired Urdu endings

The original files end during speech at four Surah endings. The second “chaahe” at 74:37 also cuts short in the continuous recording. A longer interval alone cannot restore those words. After checking the wording against the Jalandhari reference and listening to the source and alternate occurrences, we used complete AAC frames from the same recording series. These are editorial reconstructions. There is no synthesized speech, re-encoding or change to the written Quran or Urdu text. The original masters with complete endings were unavailable.

| Ayah | Spoken ending | Source of replacement | Original end (ms) | Edited end (ms) |
| --- | --- | --- | ---: | ---: |
| 45:37 | دانا ہے | 45:2 | 386148 | 386543 |
| 51:60 | ہے | 51:55 | 303322 | 303624 |
| 74:37 | چاہے | First occurrence in 74:37 | 155272 | 155759 |
| 77:50 | لائیں گے | 45:6 | 176913 | 177284 |
| 79:46 | تھے | 89:11 | 176448 | 176774 |

At 74:38 the next verse now starts at byte 2,539,567. Its first word “har” stays with “shakhs”. All later cues move by 21 AAC frames and are independently rounded to the nearest millisecond. Frames outside the five replaced endings remain byte-identical.

The app verifies a separate playback copy and retains the original download. The five copies take 20,513,299 bytes combined. For 77:50 and 79:46 a missing donor requires an HTTPS range of 10,460 or 6,807 bytes respectively on a Play or Download action. Both ranges returned HTTP 206 and matched the corresponding bytes in the verified source files. A mismatched digest cannot install a repair. If an ending is unavailable during playback, the original remains playable with its original cues, including the short ending. Explicit downloads require the repair to succeed. Once installed the corrected tracks work offline.

### Verification after repair

The Android simulator ran the playback service with genuine recordings. In continuous Urdu, 74:37 stayed highlighted during the added word and the player advanced to 74:38 without restarting. Mixed mode used the new adjacent descriptor ranges. The tests also covered cached originals, missing donors, a deliberately corrupted range, repeat playback and rebuilding from cached donors with network access disabled.

All 249 ayahs in the five exported Java playback files were independently decoded. The largest timing difference was 0.966 ms. The 244 unedited ranges matched their original bytes. All five endings were heard again from the app-generated audio, including the continuous passage 74:36–38. The series sometimes paraphrases the reference text. The audit combined automated coverage and targeted listening. It does not certify every word or physical phone playback.

## Repeating the playback tests

Pass `-Daaris.joinFixtures21to30=/absolute/fixture/directory` to the JVM running `tools/live_preview.py --check-audio` via `JAVA_TOOL_OPTIONS`. Stage the 83 original MP3s named in `AudioLifecycleTest.juz21To30JoinsOnlyApplyToReviewedRecordings` as `husary-<global>.mp3` or `minshawi-<global>.mp3`. Include the original Urdu release files `38.m4a`, `44.m4a`, `45.m4a`, `51.m4a`, `74.m4a`, `77.m4a`, `79.m4a` and `89.m4a` and Alafasy MP3s named `alafasy-4004.mp3`, `alafasy-4005.mp3`, `alafasy-4459.mp3`, `alafasy-4460.mp3`, `alafasy-5532.mp3` and `alafasy-5533.mp3`. Keep all fixtures outside Git.

The simulator checks output hashes on direct taps in reverse order, then exercises Arabic → Urdu → next Arabic → next Urdu at 38:34–35, 44:45–46 and 74:37–38. The continuous Urdu test checks cue transitions at every indexed millisecond boundary. Use a physical device to confirm hardware decoding and audio routes.
