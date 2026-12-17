# Live recitation and multilingual search • 16 December 2026

The comparison starts at `1a84b07f` (PR #237). All runs use the original local source packs. No scripture, translation, recording or speech model was added to the app.

## Using the microphone in the comparison builds

For current builds, see [One microphone for reading and searching](../README.md#one-microphone-for-reading-and-searching). The steps below refer to the original experiment.

Long-press the microphone to switch between **Search Quran & Hadith** and **Follow Arabic recitation**. Open the reading page first for follow mode. **Soft voice boost** is opt-in on Android 13 and later. A provider must accept external PCM. If it rejects the pipe, the app returns to the standard microphone. In search, choose **Voice search language → Automatic when supported** for mixed speech on Android 14 and later. Actual switching depends on the provider and its installed language models.

The controller requests continuous segments in reader mode. A rejected segment request retries as ordinary phrases before dropping boost. A short endpoint grace period lets the next segment keep the same pipe. Stop, mute and background release it immediately. Optional model discovery has a 450 ms deadline. A service that delivered two changing partials within 2.5 seconds and then froze receives a request to finish after 12 seconds without new primary text. Duplicate alternatives cannot renew that timer. Silence at readiness remains armed.

A corrected search final can supersede its own blocked preliminary search. The original query, evidence type and immutable source remain visible. Mixed pronunciations use aligned per-word transliterations and a bounded three-letter index. Every candidate must still pass a source comparison. Hindi concept substitutions need support in a single translation for the new ordered meaning score. A fourth or fifth Arabic hypothesis can recover a unique exact quotation when just one unprotected word differs. The app retains its provider rank.

## Search experiment

The test includes 99 manually written inputs and a seeded set selected across all 114 surahs. The generator uses four-word windows and takes at most one sample per category per surah. Only 104 surahs have a qualifying Arabic spelling window. A generated test deliberately changes the input. The expected coordinate always comes from the source window. Each group alternates keyboard input and final speech transcripts through the live search entry point in Quran scope.

| Expected coordinate at rank one | Previous | Updated |
| --- | ---: | ---: |
| Manual Arabic, Hindi, Urdu, Hinglish and mixed requests | 70/99 | 88/99 |
| Plain Arabic, without vowel marks | 103/114 | 103/114 |
| Roman letters, word break moved to the middle | 2/114 | 107/114 |
| Arabic plus joined and clipped Roman words | 107/114 | 107/114 |
| Joined Roman words, one deleted letter | 0/114 | 103/114 |
| Arabic internal transposition and clipped last word | 70/104 | 91/104 |
| **All** | **352/659** | **599/659** |

The selected inputs emphasize specific failure modes. They do not estimate the distribution of production queries. Eight manual misses were phrases shared by several ayahs. For example, the opening of 2:255 also appears in 3:2. The requested coordinate ranked second in those eight. Three approximate spoken titles correctly offered a separate 2:255 preview in the UI. All three still count as misses here because the benchmark scores the text list. A guessed title cannot authorize navigation.

### Fresh search inputs

Once the app changes were fixed, a second seed (20261216 plus the surah number) generated windows with the same transformations. The generator excluded all 241 expected coordinates and all literal input strings from the first set. The second set contains 198 other coordinates across 112 surahs. We checked both intersections were empty. This measures generalization to other verses under those transformations. It does not cover every way a person could phrase a request.

| Expected coordinate at rank one | Previous | Updated |
| --- | ---: | ---: |
| Plain Arabic | 102/111 | 102/111 |
| Roman letters with moved word break | 2/109 | 98/109 |
| Arabic plus joined and clipped Roman words | 95/109 | 95/109 |
| Joined Roman words with one missing letter | 0/109 | 90/109 |
| Arabic transposition plus clipped last word | 55/86 | 72/86 |
| **All** | **254/524** | **457/524** |

## Reader and scroll

The replay removed one final word and supplied the next three words in a new utterance 430 ms later. Of 5,119 eligible boundaries, 5,111 had a confirmed prior position on both versions. The eight missing initial locks are excluded. The right position requires both the next ayah and its third word. A wrong movement means the reader rewound or selected an incorrect new position. Other outcomes held or continued within the old ayah.

| Provider input after omission | Correct before | Correct after | Wrong moves before → after |
| --- | ---: | ---: | ---: |
| Three new words | 4,014 | 4,918 | 25 → 0 |
| One leading noise word, then the opening | 4,043 | 4,870 | 25 → 0 |
| New primary and an alternative containing the old ending | 7 | 4,716 | 0 → 0 |

The clean chronological run processed 23,285 updates. All 6,236 final ayah positions were correct on both revisions. Third-word positions rose from 5,623 to 5,635 out of 5,683. A new ambiguous opening can still wait for another word. Long noisy utterances can regain a unique nearby whole ayah with at least four literal words, fixed first and last words and at most one internal spelling change. Recovery does not certify omitted speech.

The ten-second motion test changes the anchor every 500 ms, alternating sets of 205 dp steps with a 120 dp step every two seconds. It measures the scroll controller independently of Android rendering. At 60 Hz the peak distance to the target fell from 617 to 218 dp and frames over 300 dp fell from 513 to zero. The largest step rose from 8 to 9 dp. The updated peak was 213 dp at 30 Hz and 219 dp at 120 Hz. These are model distances. Device frame timing requires an Android trace.

## Recorded Arabic speech


The experiment replayed 52 public verse recordings from one reader, Mishary Rashid Alafasy, as ten complete surahs. Each condition has 221 normalized reference words. The same PCM passed through each revision's production boost path. A fixed local Arabic recognizer then produced words and timestamps. The reader received cumulative partials at these timestamps. Only an accepted highlight counts toward coverage, at most once per ayah per run. Coverage measures how far tracking reaches. It cannot establish that a highlight was on time or that every highlighted word was correct.

| Voice input | Word edits before → after | Ayahs with a highlight before → after |
| --- | ---: | ---: |
| Normal speed and volume, clean | 39 → 39 | 43 → 43 of 52 |
| 0.85× speed, −52 dB, clean | 55 → 55 | 36 → 39 of 52 |
| 1.25× speed, −48 dB, noise 6 | 126 → 114 | 21 → 23 of 52 |
| Normal speed, −44 dB, noise 12 | 169 → 135 | 13 → 23 of 52 |

Word edits count insertions, deletions and substitutions against the whole surah after normalization and removal of the printed four-word preface. Spelling differences still count. Both clean conditions produced identical audio on the two versions. Their coverage difference comes from the tracker. On noisy inputs the total fell from 295 to 249 edits over 442 reference words. Much of this improvement came from avoiding repeated words in surah 107 at noise 12 (46 → 16). Surahs 94 and 110 got worse in that same condition (20 → 22 and 13 → 17). These results still leave substantial recognition errors.

The filter learns stable background power for at least eight 20 ms blocks before applying frequency-dependent gain. It retains no audio history. Across 20,659 noisy blocks with clean RMS at least the specified noise level, the mean projected signal-to-residual ratio rose from 3.43 to 7.35 dB. This metric fits one gain per block against the clean reference and averages the resulting dB values equally. It measures distortion plus remaining noise. It does not measure intelligibility.

### Voice search from the recordings

The same recordings also went through the Quran voice search entry point. For each whole-surah transcript, the test assigns words by their end timestamps to the original clip intervals after compensating for tempo and leading background. Each interval becomes one independent final hypothesis. Only the scorer sees the expected verse number. No spelling correction or expected-text alignment is applied by the diagnostic. The 208 attempts include empty transcripts as misses (three before and four after).

| Expected ayah first | Previous | Updated |
| --- | ---: | ---: |
| Clean | 47/52 | 47/52 |
| Slow and quiet, clean | 47/52 | 47/52 |
| Fast and quiet, noise 6 | 27/52 | 35/52 |
| Normal speed and quiet, noise 12 | 24/52 | 32/52 |
| **All** | **145/208** | **161/208** |

Of the 104 noisy inputs, 22 turned into correct first results and six lost their prior first place. Whole-surah context can help the recognizer. Timestamp drift can assign a word to the adjacent verse. A phone user speaking an isolated phrase may see different results.

### Inputs and reproduction

Use the normal content build, pinned dependencies from the host search checks and a JDK 21 preview environment. The comparison used FFmpeg 7.1.6, signed little-endian mono PCM at 16 kHz and 800 ms of leading background. The noise parameter is the standard deviation in sample units of white Gaussian noise, plus a 60 Hz tone at 0.7 times that amplitude. The NumPy generator seed is 411 plus the first global verse number. The files came from `https://cdn.islamic.network/quran/audio/128/ar.alafasy/{number}.mp3`.

| Surah | Global numbers | Surah | Global numbers |
| --- | --- | --- | --- |
| 94 | 6091–6098 | 106 | 6194–6197 |
| 97 | 6126–6130 | 107 | 6198–6204 |
| 102 | 6169–6176 | 110 | 6214–6216 |
| 103 | 6177–6179 | 111 | 6217–6221 |
| 105 | 6189–6193 | 112 | 6222–6225 |

The independent recognizer used `faster-whisper` 1.2.1 with `Systran/faster-whisper-small` in CPU int8 mode, Arabic, three threads, beam width four, temperature zero, word timestamps, no VAD and no previous-text conditioning. The model.bin SHA-256 was `3e305921506d8872816023e4c273e75d2419fb89b24da97b4fe7bce14170d671`. The harness reads local files. No user audio or model is included.

Set `JARS`, `MODEL` and `CLIPS` to local directories. The last command below reproduces the noisy surah 112 example in Bash. Change the file range, seed, start, speed, attenuation and noise to repeat the other runs.

```bash
python3 tools/build_content.py
python3 tools/check.py
python3 tools/check_federated_search.py --dependencies "$JARS"
python3 tools/check_federated_search.py --dependencies "$JARS" --challenge
python3 tools/check_federated_search.py --dependencies "$JARS" --holdout
python3 tools/check_federated_search.py --dependencies "$JARS" --recordings "$CLIPS" --whisper "$MODEL"
python3 tools/live_preview.py --check-lifecycle --check-voice-recovery --check-search \
  --check-audio --check-layout --check-input --check-snippets --check-downloads \
  --check-storage --check-startup-state --voice-soak-seconds 60
python3 tools/replay_recitation.py --dependencies "$JARS" --corpus
python3 tools/replay_recitation.py --dependencies "$JARS" --whisper "$MODEL" \
  --score-surah --start Q:112:1 --lead-ms 800 --seed 6633 --speed 1 \
  --attenuate 44 --noise 12 "$CLIPS"/{6222..6225}.mp3
```

For a baseline, use a separate checkout of `1a84b07f` with the same source packs. Copy only the diagnostic drivers into it for the challenge and replay commands. These are `tools/check_federated_search.py`, `tools/voice_challenge.py`, `tools/voice-search/queries.txt`, `tools/replay_recitation.py`, and the `VoiceSearchChallenge.java` and `RecitationReplay.java` files from `tools/federated-search`. Leave the app, core and other tests at their original revisions. The challenge prints every miss and its top result.

## Verification limits and phone checks

The core suite reported 54,694 passing checks. Android resources and Java compiled against API 35. Across the local runs, 304 Android JVM tests passed. They covered provider errors, segment transitions, mute, manual navigation, search dispatch, stale results, audio handoff and recovery. A 60-second paced soak used simulated provider callbacks. The reader cancellation test now injects a real pending callback before the loop dispatches it, so Back and mute both exercise cancellation.

The recording replay used a single professional Arabic voice with controlled attenuation and added noise. Hindi, Urdu, Hinglish and mixed requests were evaluated as text and provider hypotheses. Live microphone latency, switching between spoken languages, room noise and actual rendered frames still require device verification.

1. Compare both builds on the same phone, recording the Android version, speech service, installed models, boost state and language setting. Repeat in airplane mode with installed models.
2. Measure tap to readiness and first syllable to first correct highlight. Alternate slow and normal recitation, skip the last word of an ayah and pause before the next phrase. Check the word under the highlight and record long frames in a system trace.
3. Search by voice in each language and mix Arabic with Hindi or Urdu in one utterance. Repeat near a fan, at a distance and in a quiet room. Score the raw transcript and first result separately. Include repeated passages and ambiguous spoken references.
4. Switch modes, interrupt playback, press Back, mute and background the app. Check the system microphone indicator and watch for stale results. Test a provider that declines segmented sessions or external audio.
