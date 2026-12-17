# Live recitation and Quran search

Engineering audit and test record, 16 December 2026. The baseline is `94a19975799f1ca84dcad4a841eea370b4b21b25`, version 0.5.5. The Android application uses Java 17, minSdk 26 and compileSdk 35.

## Pre-edit audit

The review covered the app and core modules, the content and index builders, installed source fields, and the Android and host test harnesses. The unchanged core passed 54,574 checks. The rebuilt pack verified 6,236 ayahs and 77,881 source word ranges. Android hardware latency was unavailable. The delays below come from scheduling code and controlled replays.

| Area | Existing strengths | Where the symptoms arise |
| --- | --- | --- |
| Capture and recognition | The controller requested partial updates, restarted the provider, respected lifecycle and mute changes, and supported optional Android 13+ PCM input. | The speech service chooses when it sends callbacks. The boost used a 14× gain ceiling and limited weak unvoiced frames near the changing background level. Empty reads slept 8 ms even when the next audio frame was nearly ready. |
| Reader | The tracker retained exact source offsets, nearby tokens, repeated text and negation safeguards. | The queue waited 45 ms to settle, spaced partial work by 100 ms, and could space the first partial after a final by 200 ms. Each failed local attempt could run ranked Arabic and Hadith retrieval on the worker needed by the next callback. A single intrusion could obscure the next distinct phrase. |
| Auto-scroll | The active source line, variable cadence, manual yield and scroll boundaries were already present. | A forward sequence could outrun the viewport. Immediate off-screen recovery was reserved for the first lock or an explicit reposition. |
| Search | Existing indexes handled Arabic normalization, transliterations, archived translations, references, repeated terms and protected words. | Typo recovery relied on closely adjacent words. The sound path could strip Arabic anchors from a mixed phrase. Word joining and partial endings lost context. Scattered words from independent fields could beat a compact spelling variant, and weak two-word overlaps survived longer queries. |

## Changes

### Live path

- `PersistentVoiceController` calls `VoiceTranscript.acceptReader` while following. The reader carries the preceding primary transcript and current alternatives without constructing the multilingual search beam.
- `VoiceDispatchQueue` has no reader timer. It bounds the queue to one active job, the newest provisional text and up to three pending finals. An identical final is usually redundant. If the local attempt misses, an actual final may request deeper recovery once. The dispatch policy in Search remains separate.
- `ContentStore.followWindow` reuses indexed ordinal blocks. The tracker sees at most 14 rows, from three behind through ten ahead, including a transition across Surahs. An exact continuation inside a locked ayah can skip neighborhood alignment.
- After a proved boundary, a clipped first word needs an unambiguous adjacent opening and a distinctive second word. Up to two unrecognized intrusions can be followed by a distinctive run of at least three literal words within three ayahs. Competing locations and protected qualifiers block that shortcut. Repairs keep their actual exact-word count and source offsets.
- For a substantial unanchored Arabic partial, a unique exact source lookup can still reposition on a distant passage. The reader can release its wait for the optional shared index when new speech arrives. Quran partials never invoke ranked global retrieval or Hadith SQL. Unresolved finals and explicit Hadith following retain discovery. SQLite cancellation has its own signal.
- `VoiceFollowGlide` brings a sequential target below the viewport back into view on the next animation frame and eases the remaining distance. Manual touch keeps priority.
- The optional soft input uses 16 kHz mono, 20 ms frames, a high-pass filter, periodicity, derivative energy, a short hold for consonants, a soft expander for steady background, up to 22× gain and a 30,000 peak limit. Empty reads wait 2–8 ms. No silence gate withholds frames. Standard input remains available. The provider may ignore external audio or require a network connection.

### Search path

- The full index pools sound forms for source words only when transliteration and Arabic word counts agree. `SpokenPhrase` evaluates bounded runs inside the candidate pool. It preserves Arabic anchors while comparing Roman and Devanagari sound sequences, elision, joined articles, pause endings and a bounded internal gap.
- A single incomplete word can be corroborated by other terms in a compact source span. The search can re-evaluate a spelling repair within one original translation. Generated shadows and field boundaries cannot certify a literal phrase. The Hindi variant `सबर` joins the existing spelling group for `सब्र`.
- An additional dictionary split carries a penalty when followed by a sound repair. Low-coverage incidental matches are suppressed for short queries, especially when a strong complete result exists. References, exact-source evidence, long memories and passage results retain their own rules. Search never rewrites the displayed Quran.

## Verification

### Reader, capture and drift

| Experiment | Observation |
| --- | --- |
| Virtual clock, one word every 60 ms, no final and an idle worker | The prior queue dispatched 13 of 25 partials. Its first and last dispatches were 45 ms late and its backlog reached two words. The new queue dispatched all 25 in their arrival tick. This isolates intentional scheduling delay. |
| Java host, 20 warm-up runs and 100 timed runs of 13 callbacks | One run measured median 0.203 ms, p95 0.554 ms and p99 1.523 ms for publication, local matching and state update on the five-ayah fixture. Hardware capture, recognition, worker scheduling and drawing are excluded. |
| Android API 35 Robolectric, native graphics, real Activity and simulated speech callbacks | All six anchors from 1:2 through 1:7 and the last word of each were reached before a final. The page moved and the last line was in the viewport. The uninterrupted run left the cold recitation index unbuilt. |
| Dropped and inserted words | After 1:2, `ضجيج اياك نعبد واياك` recovered at word 3 of 1:5. Replacing the intrusion with a protected negative or duplicating the candidate blocked the jump. A missed first word before `يوم الدين` recovered at 1:4. |
| Entire Quran, incremental SQLite replay | 23,285 callbacks reached all 6,236 final positions. Third-word matches occurred in 5,623 of 5,683 eligible ayahs. Some openings need more context. The largest actual window contained 14 ayahs. |
| Host SQLite replay with a 128 MiB Java heap cap | One run measured median 0.129 ms, p95 0.630 ms, p99 1.623 ms and maximum 48.648 ms for the local callback path. Sampled Java heap reached 78.7 MiB. These are host observations including occasional outliers, with no Android provider, screen drawing, ranked retrieval or recognition latency. |
| Faint signal and transient checks | Reproducibly seeded noise, soft first frames, quiet trailing consonants, mains frequencies, high and low pitches, sudden peaks and clipping limits are tested in `VoiceGainChecks` and `LiveReadingChecks`. |
| Recorded Al-Fatiha at 1.5× speed, digitally attenuated by 42 dB | Input RMS was 24.2 in signed 16-bit units. The old filter produced RMS 323.7, the new one 509.0, peak 3,457. This measures signal level only. |
| Offline Arabic Whisper word timestamps from that filtered recording, replayed as partials | The real Android reader test visited all six ayahs. It reached 1:6 on `الصراط` despite `إهدن` and held the last verified word through `المستقين`. It reached 1:7 on `أنعمت` and finished at word 9. The timestamps describe audio positions. Offline decoding cannot measure live provider delay. |
| Independent Vosk Arabic streaming replay at 1× | The model missed most of the recitation. The reader held at 1:2. Poor recognition can still prevent tracking even with stronger audio. Neither host model is bundled with the app. |

The filter raised the signal level, with no consistent gain in word accuracy established. In the fast clip, Whisper produced `إهدنا` with the prior gain and `إهدن` with the new gain. To isolate matching, replaying the **same clipped transcript** against the old local tracker skipped 1:6. The new tracker locked on its second word. The recording is a single reciter under digital attenuation. Real soft articulation and background noise can differ.

### Search test set

The same 44 targeted queries ran through the Quran scope before and after the change. The first result matched the expected coordinate in **20/44** baseline cases and **44/44** upgraded cases. Half used typed input and half used simulated speech text through `VoiceTranscript`. The expected coordinates are regression targets. An ambiguous quotation can have multiple valid sources. These cases were selected during development and do not estimate general recognition accuracy.

| Input | Query | Old first | New first |
| --- | --- | --- | --- |
| Typed | `الحمد لله رب العالمين` | 1:2 | 1:2 |
| Voice text | `الحمد للہ رب العالمین` | 1:2 | 1:2 |
| Typed | `العالمين الحمد لله` | 1:2 | 1:2 |
| Voice text | `اياك نعبد نستعين` | 1:5 | 1:5 |
| Typed | `يغم الدين` | 1:4 | 1:4 |
| Voice text | `قل هو الله احمد` | 112:1 | 112:1 |
| Typed | `الحمد العال` | None | 1:2 |
| Voice text | `اهدنا المست` | 7:172 | 1:6 |
| Typed | `اياك نستع` | None | 1:5 |
| Voice text | `نور السماو` | None | 24:35 |
| Typed | `مالك يوم الد` | 5:25 | 1:4 |
| Voice text | `الحمد لله rabbil alameen` | 39:75 | 1:2 |
| Typed | `الحمد لله रब्बिल आलमीन` | 6:71 | 1:2 |
| Voice text | `अल्हम्दुलिल्लाह रब्बिल आलमीन` | 7:121 | 1:2 |
| Typed | `कुल हुवल्लाह अहद` | None | 112:1 |
| Voice text | `qul huwallahu ahad` | 72:20 | 112:1 |
| Typed | `qul hu Allah ahad` | 6:90 | 112:1 |
| Voice text | `कुल هو अल्लाह अहद` | 6:90 | 112:1 |
| Typed | `कुल huwa allah احد` | 6:90 | 112:1 |
| Voice text | `alhamdulillahi rabbil alamin` | 26:23 | 1:2 |
| Typed | `alhamdu rabbil alameen` | 39:75 | 1:2 |
| Voice text | `alhamdulilah rab lil almin` | 26:23 | 1:2 |
| Typed | `alhamdu lillahi rabbil ala` | 39:75 | 1:2 |
| Voice text | `ذکر dil sukoon` | 13:28 | 13:28 |
| Typed | `अल्लाह zikr दिल sukoon` | 13:28 | 13:28 |
| Voice text | `اللہ کے ذکر سے دلوں کو اطمینان` | 13:28 | 13:28 |
| Typed | `الله لا اله الا هو الحي القيوم لا تاخذه سنة` | 2:255 | 2:255 |
| Voice text | `كل نفس ذائقة الموت وانما توفون` | 3:185 | 3:185 |
| Typed | `انا اعطيناك الكو` | 12:60 | 108:1 |
| Voice text | `inna atainakal kausar` | 15:64 | 108:1 |
| Typed | `इन्ना आतैनाकल कौसर` | None | 108:1 |
| Voice text | `قل اعوذ birabbil falaq` | 113:1 | 113:1 |
| Typed | `qul auzu bi rabbil falaq` | 12:50 | 113:1 |
| Voice text | `برب الفلق قل` | 113:1 | 113:1 |
| Typed | `اقرأ बिस्मि rabbika` | 87:1 | 96:1 |
| Voice text | `اقرا باسم الذي خلق` | 96:1 | 96:1 |
| Typed | `सबर और नमाज` | 16:110 | 2:45 |
| Voice text | `صبْر اور نماز` | 2:45 | 2:45 |
| Typed | `सब्र नमाज` | 11:87 | 2:45 |
| Voice text | `sabrr aur namaz` | 2:45 | 2:45 |
| Typed | `لکم دینکم ولی دین` | 109:6 | 109:6 |
| Voice text | `lakum deenukum waliya deen` | 109:6 | 109:6 |
| Typed | `تبت يدا لهب وتب` | 111:1 | 111:1 |
| Voice text | `ان الانسان خسر` | 103:2 | 103:2 |

Negative controls included `الرحمن الرحيم xyzabc qzxw`, `الله في blahzz qqq` and `قل هو الله qwerty asdfgh`. Each produced an empty Quran result set. Reordering `दयावान् वाला` and `أعرض عن الجاهلين` retained the same reachable source IDs. During development these controls caught overly broad phonetic matching and an order-dependent filter. Two unanchored translation terms use the existing lexical and pronunciation paths. The final overlap filter relies on coverage and score band.

The independent existing corpus suite passed 32 retrieval expectations and 20 absence controls with MRR@10 of 0.979. It allows a relevant result below first place. The SQLite host adapter passed 868 federated, 1,707 Quran, 93 translation-batch and 138 field-boundary checks under a 256 MiB Java heap limit. Core passed 54,596 checks. Lint reported zero errors and 22 warnings. JVM heap caps do not measure physical RAM, audio power or battery use on Android.

## Reproduce

Build the three offline packs as described in the README. The federation test uses the three host JARs pinned in `tools/host-search/dependencies.json`. The Android screen tests require the native preview prerequisites and JDK 21.

```sh
python3 tools/check.py --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
python3 tools/check_federated_search.py --dependencies "$JARS"
python3 tools/replay_recitation.py --dependencies "$JARS" --corpus
./gradlew :core:coreCheck :core:lint :app:lintDebug :app:assembleDebug
java -cp core/build/classes/java/main:core/build/classes/java/test \
  com.aaris.quran.core.LiveReadingChecks --benchmark
java -cp core/build/classes/java/main tools/federated-search/DispatchCadence.java
python3 tools/live_preview.py --check-lifecycle --check-voice-recovery --check-search
```

The `--corpus` command needs only Java 17+, Python and the pinned host JARs after content preparation. It starts each Surah fresh and feeds the first three partials for ayahs longer than three words, then the full ayah. It times reader transcript publication, queue handling, cached SQLite window access, local matching and position updates. Its measurements vary with JVM warm-up, garbage collection and host load. No model, FFmpeg or microphone input is needed for that mode.

The cadence diagnostic also runs against the old core classes. It uses the common transcript API with the same input and a virtual clock to isolate queue behavior. For the ranking comparison, use the `difficult` matrix and alternating typed or voice input in `SmartQuranRuntimeChecks` with the same content pack. Record the first ID from the merged Quran results for each row.

### Optional recorded-audio experiment

The test used public Mishary Alafasy clips for Al-Fatiha 1:2–7 in order, from [Islamic Network](https://cdn.islamic.network/quran/audio/128/ar.alafasy/2.mp3) with the last filename ranging from `2.mp3` to `7.mp3`. Audio and speech models are external fixtures. The replay reads only local files. It requires FFmpeg, NumPy, the host JARs and a local model. Use short clips without personal information. No microphone permission or Android installation is needed for the replay.

```sh
# faster-whisper 1.2.1 with the local Systran/faster-whisper-small model
python3 tools/replay_recitation.py --dependencies "$JARS" --whisper "$WHISPER_DIR" \
  --speed 1.5 --attenuate 42 2.mp3 3.mp3 4.mp3 5.mp3 6.mp3 7.mp3

# vosk 0.3.45 with the local vosk-model-ar-mgb2-0.4 directory
python3 tools/replay_recitation.py --dependencies "$JARS" --vosk "$VOSK_DIR" \
  --speed 1 --attenuate 42 2.mp3 3.mp3 4.mp3 5.mp3 6.mp3 7.mp3
```

The first run resamples to 16 kHz, adjusts tempo and amplitude, processes complete 320-sample frames with the production gain filter, then synthesizes cumulative partials from offline word timestamps. The second sends actual streaming hypotheses from an independent recognizer. Both use the app's Java queue, source window and tracker. The deterministic Android test `ReaderFollowTest.quietRecordingTranscriptTracksTheNextLineDespiteMisheardWords` plays the observed first transcript and word times through the Activity and verifies scrolling. Recognizer outputs can vary by model, runtime and audio file.

### Physical phone acceptance still open

1. Open Al-Fatiha in Arabic focus mode. Keep the same device, speech service, Arabic language setting and mouth-to-phone distance for all trials.
2. Tap the microphone and choose Arabic. Recite 1:2–7 continuously at normal and fast pace, then repeat quietly. Repeat each condition three times. Current builds adjust gain automatically on compatible Android 13 and later devices. Record which input the service accepts and any fallback.
3. Compare the heard text with the highlighted word and visible line. Note the first usable partial and any incorrect jump, missed ayah, clipped ending or catch-up delay. Repeat with a skipped word, repeated ayah, steady fan noise, manual scroll, mute and app pause.
4. Use Android Studio system tracing and memory profiling for sustained reading, including a cold start and a warm repeat. Measure speech-to-callback delay separately from callback-to-visible-highlight time, dropped frames, peak memory and battery use. No phone measurements are claimed here.
