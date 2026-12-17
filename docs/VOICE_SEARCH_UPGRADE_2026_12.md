# Search, persistent voice and reader following

Implementation report: 11 December 2026. Baseline: `4a058cdf45e78a18c38c97396eeb0439a52830b3`.
Quran retrieval version: `ranked-15-context-windows`.

This update connects typed and spoken search to one Quran/Hadith result list, keeps a foreground
voice session enabled across speech-provider endpoints and silence, and adds source-word following
to the Quran and Hadith readers. Matching uses the installed, attributed corpus. Recognized speech
and retrieval transformations never replace its Arabic text or become a new source quotation.

The implementation and focused verification are described below. Full integrated Android
compilation, packaging and physical-device microphone testing have separate verification status;
the successful logic tests are not a substitute for those checks.

## What the reader can do

| Action | Implemented behavior | Boundary |
| --- | --- | --- |
| Tap the bottom-right microphone | Starts voice search, or voice follow when a passage reader is open; a second tap stops it | First use selects a language and speech-provider policy and requests Android microphone permission |
| Pause speaking | The session remains enabled and starts a new recognition request after silence/no-match/end-of-utterance events | Speech providers can have short capture gaps during restarts; uninterrupted audio capture is not promised |
| Keep the app open through a long silence | There is no application silence deadline that turns the microphone switch off | The ten-minute case was tested with a deterministic clock and callbacks, not ten minutes of physical microphone capture |
| Leave the app and return | Capture is released in the background; an enabled session resumes when the same activity returns | Permission loss or an unavailable service is reported instead of pretending to listen |
| Rotate or change the foreground configuration | A small nonconfiguration intent restores the enabled session after the new reader is ready and permission/preferences are checked again | The old capture controller is closed; process-death Bundle restoration does not restart the microphone |
| Speak a remembered passage | Partial/final text updates a bounded rolling query; several distinct recognition alternatives can be searched | Provider transcription can be wrong, and alternative hypotheses are not independent evidence |
| Read an Arabic passage aloud | Source-grounded alignment highlights the active original word and smoothly follows the passage when evidence is sufficient | A broad meaning/pronunciation search hit alone cannot justify Arabic word offsets or an automatic jump |
| Touch, drag or fling the reader | Automatic motion yields during touch and for four seconds after the latest manual gesture/fling movement | The microphone can remain enabled while scrolling yields |

The microphone dock respects system insets, the bottom navigation area and the reader's usable
viewport. The foreground screen is kept awake while listening is enabled. Starting voice capture
stops word/translation playback and pauses active recitation to avoid searching the app's own audio.
The original Voice options menu has since been replaced by [one microphone](../README.md#one-microphone-for-reading-and-searching). Manually editing the
search field ends the active voice session so incoming recognition does not overwrite the edit.

Implementation: [MainActivity](../app/src/main/java/com/aaris/quran/MainActivity.java),
[VoiceDock](../app/src/main/java/com/aaris/quran/VoiceDock.java),
[PersistentVoiceController](../app/src/main/java/com/aaris/quran/PersistentVoiceController.java).

## Retrieval logic

### One result list with preserved source identities

[FederatedSearch](../app/src/main/java/com/aaris/quran/FederatedSearch.java) runs the independent
Quran and Hadith lanes, retains their source IDs, deduplicates a record appearing under multiple
speech hypotheses and sorts loaded results by the common
[FederatedRank](../core/src/main/java/com/aaris/quran/core/FederatedRank.java) comparator.
Reference identity and text evidence take precedence over the recognizer's alternative order.
The earlier hypothesis breaks otherwise equal evidence; a Quran coordinate breaks an otherwise
equal exact-phrase tie for the same query. Repeating an alternative never multiplies its score.

The federator uses at most three distinct query formulations. Ordinary typed Quran search may
return all 6,236 ayahs; live voice keeps at most 200 Quran results per hypothesis and reports the
cap. Hadith retrieval loads pages of 100 and exposes a way to load remaining records. The result
status says that **loaded matches** are ranked by evidence. Additional pages can change their order.
For several competing hypotheses, the displayed candidate count is not presented as an exact,
deduplicated total for an unseen union of all their source pages.
Stopping the microphone refreshes the current search using the ordinary typed-search allowance,
so the smaller live-voice Quran cap does not silently remain in force. Search generations and
SQLite cancellation reject obsolete work; page rendering also rejects stale render versions.

### Arabic, translation and mixed-script evidence

[SearchEngine](../core/src/main/java/com/aaris/quran/core/SearchEngine.java) retains the existing
Arabic, bundled Quran translation/word-gloss and pronunciation indexes. Unicode/search
normalization is a retrieval shadow; the displayed Quran text keeps its canonical letters,
vowel marks, punctuation, identity and code-point offsets.

The new Arabic lane uses corpus-attested conservative clitic forms rather than guessed roots.
With context, an attested form can also bridge a bounded ordinary/Uthmani spelling difference.
For example, `صبر صلاة` now retrieves the source containing `بِٱلصَّبْرِ وَٱلصَّلَوٰةِ`.
Contextual three-character typo recovery also handles a pair such as `قل احذ`.
Single-letter clitic stripping is restricted on short lexical words. Negation is not repaired
into a positive word, and the source is never rewritten to fit a query.

The subsequent installed-corpus audit reproduced a joined-negation defect: the Q4:29 query
`ولا تقتلوا أنفسكم` admitted Q2:54 after omitting `ولا`, and Q4:66 after repairing `ولا` to `ولو`.
The shared matcher now protects exactly one `و`/`ف` conjunction followed by an already protected
Arabic negative particle. The same particle's `لا`/`ولا`/`فلا` forms may supply approximate source
evidence, but do not become literal-token or exact-quotation evidence. Different particles such
as `لا` and `لم` are not conflated. Lexical words such as `ولادة`, `ولكن` and `فلاح`, and the
context-dependent `ما`, are not broadly classified by their prefix. Core and actual Quran/Hadith
regressions cover missing negatives, unsafe repairs, preserved source hits and repeated-token
allocation. This is a lexical source-witness safeguard, not a semantic interpretation of a
negative particle's scope across an entire passage.

A query such as `الصبر नमाज़` can now use an Arabic match and a Hindi match in the same ayah's
bundled fields. Previously, each separate field could have only one matching token and fail the
two-token acceptance gate. The combined lane counts each query occurrence at most once and does
not call text assembled across fields an exact phrase. Quran multilingual coverage comes from
installed source editions, glosses and explicitly limited retrieval aliases; it is not unrestricted
semantic understanding of every language.

Live testing exposed an error in the old pronunciation lane: equal consonant-only keys could
be reported as exact tokens and an exact phrase. The updated lane uses those keys for candidate
recall, then checks vowel-preserving transliteration forms with a one-to-one token assignment.
Its results carry explicit pronunciation provenance, have zero literal-token credit, and never
claim an exact phrase. The UI labels them as pronunciation matches. This remains approximate
discovery evidence; it does not establish an Arabic word alignment for reader following.
The alias table also no longer equates singular `rakah`/`ركعة` with the explicitly dual `ركعتين`.
See [Arabic](../core/src/main/java/com/aaris/quran/core/Arabic.java) and
[MeaningSearch](../core/src/main/java/com/aaris/quran/core/MeaningSearch.java).

### Spacing, repeated words, reordered phrases and noise

At most two corpus-attested spacing alternatives are generated for one short formulation.
Examples exercised by regressions include `قل هوالله احد`, `silvermoon bright` and `br ight silver`.
The original input remains `Variant.original`; `retrievalText`, `spacingRepaired` and transformation
cost record the retrieval form. A spacing result must cover the whole repaired formulation and
cannot acquire an exact-original-phrase flag. This prevents a false positive found during testing:
`blockchain spaceship` must not retrieve a source merely because `blockchain` can be split into
the attested words `block chain`.

[TextMatch](../core/src/main/java/com/aaris/quran/core/TextMatch.java) chooses a compact occurrence
window containing the available exact query multiset. A common word occurring early in a long
passage therefore does not hide a later compact match. Repeated query occurrences still consume
separate source occurrences. Within the existing evidence bands, proximity precedes simple order
continuity; literal anchors also take precedence over a result made entirely from repairs.

For a noisy longer memory, two adjacent, rarity-weighted anchors can remain a LOW-confidence
candidate when at least one is literal. Missing negation still blocks acceptance. A distant pair
of weak words does not receive that sparse-memory exception. This helps discovery while exposing
how little of the original memory was actually supported.

[LongQuery](../core/src/main/java/com/aaris/quran/core/LongQuery.java) continues to use bounded,
overlapping, compacted windows for large pastes; it now also observes cancellation while planning.
The planner keeps at most eight windows, with at most 28 selected terms per window. The engine
keeps at most 24 retrieval variants. These are finite recall strategies, not exhaustive recovery
of every possible interpretation of an arbitrarily long input.

Long-query regressions also exposed two ways a protected negative could disappear before matching:
a window could begin immediately after it, or a rarity probe could select its following word
without the negative context. [QueryContext](../core/src/main/java/com/aaris/quran/core/QueryContext.java)
now keeps a selected token and its immediately preceding negative run together using positions in
the original token list. Different occurrences of the same negative remain different witnesses;
compacting or ranking the words does not create a new adjacency. A complete group must fit the
budget, and context-only probes are omitted. Hadith windows normally use ten tokens and may use
up to twelve for this context; the global rarity probe also stays within twelve. Negative context
is retained even when it is absent from the installed Arabic vocabulary. Quran character windows
keep complete original words before selecting their bounded terms; an unsafe oversized word can
cause a segmented window to be omitted, rather than produce invented partial words. Independent
positive quotation windows remain available, and neither original query text nor source text is
rewritten. This protects adjacent lexical context; it does not infer the grammatical scope of
every negative in a long paragraph.

HIGH/MEDIUM/LOW, coverage, rarity weights and ranking scores describe text evidence. They are not
probabilities of transcription correctness, source authenticity or religious correctness. The
implementation does not promise that every noisy phrase will be found or that the first result
is the uniquely intended passage.

### Exhaustive two-word Hadith matches and page ordering

[HadithSearchPlan](../core/src/main/java/com/aaris/quran/core/HadithSearchPlan.java) and
[HadithStore](../app/src/main/java/com/aaris/quran/HadithStore.java) now use an indexed intersection
for **two distinct literal terms**. Every installed record containing both terms can be reached,
including separated and reversed occurrences. SQLite computes the count and pages the results;
Java does not materialize tens of thousands of full narrations to show one page.

The database orders a page by forward adjacent phrase, reversed adjacent phrase, first whole-word
occurrence distance in normalized `search_ar`, then stable collection/record keys. First-occurrence
distance is an approximation: a repeated word can have a closer later occurrence. Loaded entries
receive the fuller `TextMatch` minimum-window comparison and the unified list is re-ranked as
pages arrive. Consequently, the first loaded page is not a proof of globally optimal proximity
over every unloaded occurrence.

Exact phrase/single-word paths retain their indexed counts and pagination. Fuzzy and remembered
long-text lanes retain bounded candidate budgets and their `limited` flag. Exhaustive literal-pair
coverage must not be generalized to all spelling variants, duplicate-token multisets or every
speech hypothesis.

## Speech-session behavior

[VoiceSessionPolicy](../core/src/main/java/com/aaris/quran/core/VoiceSessionPolicy.java) separates
the user's enabled switch from a provider request. Results, silence and no-match endpoints rearm
after 300 ms. Transient errors use bounded backoff; rate limits use a longer bounded backoff.
Epoch/request identities reject duplicate terminal events and callbacks arriving after Stop,
background suspension, reconfiguration or destruction. Healthy recognizers are reused after normal
terminal callbacks; fault, backend and lifecycle changes release them. Startup has a 12-second
deadline and an ended phrase has a fixed 15-second final-result deadline. Duplicate endpoints
cannot extend it. Quiet readiness has no timeout. After speech actually starts, ten minutes
without changed recognized text deliberately requests a final result, with a 15-second grace;
this recovery cap can cause a capture gap and is not a claim that missing optional callbacks
prove a failed provider. A valid continuing segment clears its obsolete endpoint deadline.

The language picker offers Arabic, Hindi, Urdu and English, plus automatic language handling when
supported with Hindi fallback. The implementation prefers the Android on-device recognizer on
API 31+ when available. API 33 support inspection checks installed language capabilities; API 34+
language detection is requested where supported, and switching is requested only when suitable
installed models are reported. Unsupported automatic handling falls back to the selected language.
Older/unsupported devices can use a system provider only under the selected provider policy.

“On-device only” does not silently fall back to a network-capable provider. If the user allows the
phone's provider, that provider may use its own service. The app does not save audio recordings or
upload audio itself. No available service, unsupported language and missing/revoked microphone
permission are shown as unavailable states; these conditions cannot be solved by keeping a UI
indicator falsely active. Provider behavior, model availability, noise and restarts remain device
constraints.

[VoiceTranscript](../core/src/main/java/com/aaris/quran/core/VoiceTranscript.java) replaces partial
utterance text and commits a final once. It retains up to five distinct provider alternatives,
48 display tokens/2,048 UTF-16 units, and 24 search tokens/1,024 units, with at most one adjacent
negative token and 33 extra UTF-16 units retained at a rolling boundary. A gap over five seconds
before meaningful new speech starts fresh phrase context; empty callbacks cannot capture stale
context during that gap. Listening remains enabled. Duplicate/stale callbacks do not grow the
transcript. Independent finalized utterances preserve repeated words; overlap is not guessed.
Finality is published even when text is unchanged, without redundant source retrieval.

[VoiceDispatchQueue](../core/src/main/java/com/aaris/quran/core/VoiceDispatchQueue.java) keeps one
active source lookup and only the newest pending update. Partial text settles for 120 ms, with
a 350 ms maximum pending wait while no job is active; finals are eligible immediately after the
current job finishes. Recognized words appear in the search field immediately even if retrieval
is busy. Later words do not cancel every in-progress search. Stop, background and manual navigation
clear pending work; stale completions cannot release a newer ticket. Failed lookup completion
allows the user to repeat the same words without requiring a different query first.

API 33+ requests include optional bounded vocabulary hints from cached collection names and the
explicitly open Arabic reader passage. [VoiceBiasHints](../core/src/main/java/com/aaris/quran/core/VoiceBiasHints.java)
caps hints at 24 entries, 80 code points each and 2,048 UTF-8 bytes total. Adjacent negative words
stay with their predicates; oversized qualified phrases are omitted whole. Hints update on the
next normal request, never by interrupting capture or feeding the previous search winner back
into recognition. Providers may ignore them. This is terminology assistance, not an audio gain
or noise-removal implementation. See the [reliability follow-up](VOICE_RELIABILITY_2026_12.md).

## Reader following

[VoiceFollowTracker](../core/src/main/java/com/aaris/quran/core/VoiceFollowTracker.java) uses bounded
local token alignment against untouched source Arabic. Its half-open code-point spans include the
original vowel marks and safely handle supplementary characters. It requires stronger evidence
for moving the reader than the broad search engine requires for showing a possible result.

The reader first considers the current passage and nearby Quran content, then bounded indexed
discovery when local evidence is insufficient. A current/next Quran passage can follow established
continuity. Distant or cross-source jumps require two changed updates with advancing source evidence
within the contender window; replaying the same partial or appending unmatched noise cannot supply
the extra confirmation. Ambiguous alternatives are held rather than forcing a jump. Hadith IDs are
source-specific and are not interpreted as canonical adjacent Quran ordinals. A Hindi meaning or
Latin pronunciation hit cannot manufacture an Arabic word highlight.

[VoiceFollowGlide](../app/src/main/java/com/aaris/quran/VoiceFollowGlide.java),
[VoiceGlideMotion](../core/src/main/java/com/aaris/quran/core/VoiceGlideMotion.java) and
[VoiceFollowYield](../core/src/main/java/com/aaris/quran/core/VoiceFollowYield.java) keep the active
line in the readable viewport with time-based, speed/acceleration-bounded motion. The optical target
uses 42% of readable height; long passages can begin higher. Mic occlusion and overlapping bottom
padding are accounted for once, and adaptive trailing space allows the final line to reach the
reading zone. Touch/fling yield and motion hysteresis prevent constant nudges or immediate takeover
after manual scrolling. Voice highlights are separate from existing reader interactions.
An accepted target is retained while manual navigation or touch/fling yield prevents movement,
then applied when that yield expires if the same voice session is still active. Reader lookup
keeps only the newest queued transcript while one lookup runs, rather than cancelling every
partially completed lookup as another partial result arrives.

## What is actually in the Hadith pack

The generated pack is **schema 3, Arabic-only**: 65,751 records in ten collections, comprising
62,169 Open-Hadith-Data core-nine records and 3,582 HadeethEnc Arabic records. Its manifest reports
`language_coverage: ["ar"]` and `arabic_only: true`; the schema has no installed English, Urdu,
Hindi or Bangla Hadith translation columns/tables. Multilingual collection-name/number recognition
does not imply translated Hadith text search.

The current checked-in HadeethEnc vault contains the attributed Arabic v1.7.0 workbook and its
hash manifest. Older reports describing translated HadeethEnc layers do not describe the current
runtime pack. This upgrade did not add translations, inferred cross-edition mappings, a wider
Hadith catalog or network acquisition of Hadith content. Published vocalization is retained;
the presence of marks is not a claim that every record is completely or independently vocalized.

Sources and contracts: [HadeethEnc archive](../source-vault/hadith/hadeethenc/current/manifest.json),
[Hadith builder](../tools/build_hadith.py),
[offline contract](../tools/check_offline_contract.py),
[production store regression harness](../tools/host-search/com/aaris/quran/HadithRuntimeChecks.java).

## Verification observed for the initial upgrade

The following measurements describe the initial implementation at `74762111`.
Subsequent live UI findings, pronunciation-ranking corrections and native lifecycle/input
checks are recorded in [the live review](LIVE_UI_REVIEW_2026_12.md).

| Check | Observed result | What it establishes |
| --- | --- | --- |
| Combined `CoreChecks` snapshot | 3,005 assertions passed | Dependency-free retrieval, voice-session, transcript, reader-follow and federated-order logic; the number includes loop assertions, not 3,005 distinct real-world scenarios |
| `VoiceChecks` focused run | 2,747 assertions passed | Deterministic ten-minute silence, retries/backoff, stale callbacks, five-minute rolling speech and transcript bounds |
| `VoiceFollowChecks` focused run | 39 checks passed | Source spans, ambiguity/confirmation, repeated phrases, motion math and touch/fling yield; no physical microphone or display frame-rate measurement |
| `FederatedSearchChecks` | 22 focused checks passed | Comparator/routing behavior, including transitivity/shuffle exercises |
| Actual federator + production HadithStore | 30 runtime checks passed | N-best deduplication, full exact-phrase pagination/counts, mixed-corpus ordering, typed/voice caps, cancellation and immutable previous-page state |
| Full Quran corpus retrieval | 22/22 cases; 20 unsupported-query abstentions | Arabic normalization, pronunciation, two-token typo/word-form, mixed Arabic/Hindi, spacing and noisy-memory cases in this engineering fixture |
| Quran literal pair | All 64 `الله عليم` literal co-occurrences reachable | No early candidate truncation lost a known exact pair occurrence |
| Quran identity/offsets | All 6,236 coordinates and source-token mappings; 6,122 within-surah transitions passed | Source IDs, displayed text and exact span boundaries remain consistent |
| Hadith literal pair | 51,262 `حدثنا قال` co-occurrences independently counted; final page reachable | Exhaustive distinct-literal-pair coverage and stable pagination; only 50 full records read for a 50-record page |
| Existing Hadith phrase/typo/noisy-memory checks | Phrase: 643 matches/50 records read; typo: 1,201 reads; memory: 1,604 reads | Existing exact pagination and bounded fuzzy/probe budgets remain intact, including limited-result reporting |
| Integrated Android resources and Java | Full `tools/check.py` passed, including API 35 resource compilation/manifest link and application Java compilation with strict `--release 17` | Resource and type compatibility for that compilation; no installable APK or physical microphone outcome is established by this check |
| Source hygiene | `git diff --check` passed | No whitespace errors in the reviewed working tree |

The last focused full-corpus run recorded MRR@10 **0.947**, host-JVM p95 **218.0 ms**, and total
**4.8 seconds** with a 256 MiB JVM heap. This is a small engineering regression fixture and host
timing, not a speech-recognition accuracy measurement, population benchmark or phone latency promise.

The final integrated `tools/check.py --android-jar ... --aapt2 ...` run passed using a complete,
checksum-verified Temurin JDK 17 and strict `--release 17`. It verified all 6,236 Quran ayahs,
77,881 source-word ranges, 31,180 attributed translation texts/footnotes, source hashes, offline
acquisition boundaries, generated packs, core/corpus regressions, Android resources and native Java.
The actual HadithStore and federated runtime harnesses also passed separately under that JDK.
An earlier stripped host compiler required `-source 17 -target 17`; the final gate does not use
that workaround.

The sealed Para 1 audit remains byte-identical. Its original runtime inventory is now checked
against its immutable historical publication, while current content and all existing reading
receipts are still verified. The successor gate and 14 negative controls passed. The CI migration
retains the original publication scripts in a pinned historical workspace and runs the current
preservation/runtime checks on HEAD. Workflow YAML and all 85 shell blocks passed syntax checks;
original historical review/integration/native-runner controls also passed in their pinned
worktree. See [the preservation migration](PARA1_RUNTIME_SNAPSHOT_MIGRATION_2026_12.md).
The full nested historical CI matrix, Android packaging and signatures are separate outcomes;
no APK is claimed by resource/Java compilation.

No physical Android microphone/provider session, ten-minute real silence, installed-model switch,
screen reader interaction or real-device smooth-scroll performance was tested in these host checks.
Device QA still needs to exercise permission grant/revocation, on-device/provider policies, missing
language models, foreground/background and activity recreation, long silence, long Arabic reading,
repeated refrains, distant/cross-source ambiguity, manual drag/fling, the final visible line and
stop/restart while results are pending. These tests must distinguish transcription quality from
retrieval and source-alignment behavior.

## Reproduce the checks

Use Python 3.10+, a **complete JDK 17**, and the repository's archived sources. The content builders
below are local-only; Gradle/SDK setup is separate from content acquisition.

```sh
python3 tools/build_content.py
python3 tools/prepare_open_hadith_data.py
python3 tools/build_hadith.py --source build/generated/hadith-source
./gradlew --no-daemon :core:coreCheck
python3 tools/check.py
python3 tools/check_hadith.py
```

`build_content.py` also builds the Quran translation pack. `tools/check.py` compiles the core checks
and runs the full-corpus `CorpusChecks` alongside the broader offline-content contracts. Its output
is the source of truth for the complete invocation; the complete invocation above passed on this integrated change. Separate GitHub matrix and
physical-device results should not be inferred from it.

For the actual production HadithStore and federator harnesses, supply a local directory containing
the three host JARs pinned in [dependencies.json](../tools/host-search/dependencies.json):
`sqlite-jdbc-3.45.3.0.jar`, `json-20240303.jar` and `slf4j-api-2.0.12.jar`.
The scripts verify their SHA-256 values, do not download them, and do not add them to the APK.

```sh
AARIS_HOST_TEST_DEPS=/absolute/path/to/verified-host-jars
python3 tools/check_hadith_runtime.py --dependencies "$AARIS_HOST_TEST_DEPS"
python3 tools/check_federated_search.py --dependencies "$AARIS_HOST_TEST_DEPS"
```

With Android SDK 35 and build-tools 35.0.0 installed, the integrated native checks can be run as:

```sh
python3 tools/check.py \
  --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
./gradlew --no-daemon :core:lint :app:assembleDebug :app:lintDebug
```

Compilation, packaging, APK signature checks and physical-device QA are distinct outcomes. Record
their actual results separately; a passed algorithm test or native compilation does not establish
microphone compatibility, an uninterrupted recording session or release readiness.
