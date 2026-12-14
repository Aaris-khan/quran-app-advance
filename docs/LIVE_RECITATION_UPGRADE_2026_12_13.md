# Live recitation and search reliability

> Historical branch report. The [14 December combined integration audit](MIC_SEARCH_INTEGRATION_2026_12_14.md)
> supersedes this report's final source identities and reader-harness repair notes.
> The integrated version preserves the sealed Para 1 archive byte for byte and
> derives its current-runtime adapter in a temporary test workspace.

Baseline: `c5022e8` (the previously merged search upgrade). Work started on
13 December 2026 at 22:48:44 IST. This change improves the Android speech-session
integration and the source-grounded matching that follows it. It does not install
a new acoustic model, identify a speaker, or grade tajwid or pronunciation.

## Reader behavior

The microphone dock now shows a small input-level meter and a separate, labelled
preview of the provider's current words while following Arabic. Provisional
words are labelled “Hearing”; a final is labelled “Heard”. An accepted reader
coordinate is identified separately. The Quran/Hadith view continues to contain
the original source text, with an independent paint-only word marker.

The preview updates before a source lookup completes. It is bounded to the recent
utterance and does not resize or rewrite the scripture. The compact view may
ellipsize long recognized text. Voice options expose the current bounded preview
on demand. Neither the preview nor the focusable options label announces every
partial through a TalkBack live region. The input meter uses only the provider's
RMS callbacks, expires stale level data, and stops on suspension or Stop. It is
not a recording, waveform analysis, or a recognition-confidence percentage.

An explicit change between spoken search and Arabic following starts a separate
phrase. The old request is invalidated before cancellation; a fresh request
normally rearms after 300 ms. Previously a correctly spoken new reference such
as `2:255` could acquire the preceding recitation as an unwanted prefix. Direct
Search navigation and the Voice options menu now share this boundary. The
existing provider choice and permission are preserved. The configured automatic
search language policy is re-evaluated, so an Arabic-base automatic search does
not accidentally leave automatic language switching enabled during fixed Arabic
following. Ordinary automatic word/ayah following does not restart capture.

An explicit ayah/page or Hadith passage change also invalidates the preceding
speech request before the new source opens. Late callbacks cannot refill the old
words or pull the reader back after its manual-navigation grace period. An
ordinary appearance/layout rebuild, scrolling and an automatic source advance
keep their existing request. This distinction is covered by the real Activity
lifecycle tests.
The same phrase boundary applies when opening a source from spoken search or
pressing Back from search: the selected voice mode and microphone switch remain
on, and only words from the new request can open another search.

Accepted speech also keeps its own bounded, deferred source while manual scrolling
or a passage change gives the visible reader its existing grace period. Previously,
speaking 92:15, 92:16 and 92:17 immediately after selecting 92:15 left the next lookup
anchored to the still-held display; an actual Activity regression stopped at 92:16.
Subsequent lookups now use the already accepted source while the visible highlight,
scroll and saved checkpoint wait for the grace period to end. Manual changes,
mode changes, backgrounding and Stop clear the deferred source with the existing
cancellation generation. A posted Hadith render target also checks that generation
before applying, so it cannot restore a cursor cleared by a newer action.

## Smaller source-only candidate retrieval

The global Quran fallback used by the reader now calls
`QuranApp.recitationSearchIndex().searchRecitation(...)`. This lane uses original
Arabic postings and the existing bounded spelling/spacing safeguards. It does
not let translation, generated Hindi, pronunciation or conversational request
scaffolding displace the source candidates in the reader's small result list.
Each candidate still has to pass independent source-word alignment, ambiguity,
continuity and changed-evidence gates before the reader moves.

This fixes a reproduced ranking failure in which twenty-one matching translation
fields displaced the relevant Uthmani Arabic source beyond a sixteen-candidate
reader budget. Ordinary multilingual search retains its existing lanes.

Cold following can construct a smaller index from the 6,236 immutable ayah rows
without waiting for translation/gloss loading. It has its own lock and temporary
cache; an already completed general index is reused, and completion of the general
index releases the temporary cache. Cancellation never publishes a partial index.
The lightweight index also omits the separate mixed-quotation fragment index,
which source following does not consume. A global one-word guess is skipped
because it cannot pass the distant-follow gate; local short/one-word ayah
continuations are still checked first.

## Ordinary search while the full index prepares

A cold ordinary Arabic query exposed a separate integration problem: its query
worker could spend the active search timeout constructing the full multilingual
index. The query was cancelled even though a separate warm-up later completed
the same index. Source following and the microphone session were still healthy,
but the cancelled search did not acquire those later results.

The Application now owns one shared full-index preparation attempt on a dedicated
worker. Readiness, preparation status and failure are nonblocking snapshots;
reading them never starts another attempt. A completed index is published as a
whole and reused. The Application retains no Activity completion listener.
Each active search owns one readiness polling callback, removed when the query
is cancelled, replaced, navigated away from, or destroyed.

During cold preparation, ordinary search can show original Arabic source matches
from the smaller index. The caption says “Quran text matching is ready. More
languages are preparing…” Coverage and ranking remain provisional while the
full index prepares; the displayed original Arabic text is unchanged. Valid exact references use the source store directly, including a valid
reference accompanied by non-reference recognition alternatives. Non-Arabic
free-text alternatives are skipped by this preview; they still run through the
ordinary multilingual engine when it is ready. An empty source preview is not
a conclusion that the full query has no matches. Hadith results can complete
independently, and the final Quran lane still uses the full ordinary search engine.

The active twenty-second timeout remains in force while preview lookup, Hadith
lookup or result rendering is unfinished. Only after that work settles can a
round waiting solely for shared index preparation pause its query timer and
release its live-speech dispatch ticket. New recognized words can then start
another query without waiting for the full index. Once the index is ready,
the current round starts its full query with a fresh twenty-second timeout.

Cancelling a query cancels its preview, query and rendering work, but does not
interrupt the Application's shared preparation. Generation and cancellation
checks prevent older rounds from restoring results after navigation or a new
query. If full results arrive while a preview is being rendered, the superseded
visual snapshot is discarded before its result and selection identities publish.
Displayed source text, source coordinates and retrieval provenance remain attached
to the actual returned records throughout.

A preparation failure clears the pending state without publishing a partial
index. Available source matches are retained with a retry message. Status polling
does not retry, and automatic warm-up does not repeatedly restart a failed build.
An explicit new query or retry may request a new shared attempt. Failure of the
full query or its rendering also retains the existing actionable retry behavior.
These semantics separate cancellable search work from reusable preparation;
they do not remove timeouts from active queries.

### Contextual short-word typing repair

The installed-corpus query `يمو الدين` previously missed `يوم الدين` in 1:4.
An unknown three-letter Arabic adjacent transposition can now be considered when
an exact neighboring word touches it in the same source order. Known words,
protected negative particles, duplicate typo occurrences, reversed neighbors and
distant neighbors are excluded from this new path. The input, source and repair
provenance remain separate; this is a bounded retrieval aid, not a root stemmer or
a declaration that the user's spelling is wrong.

## Following segmented or ambiguous speech

The controller already accepts ordinary partial/final callbacks and supported
segment callbacks. The source proof now also recognizes a short complete ayah
assembled from consecutive provider utterances when the full primary rolling
source remains available. This fixes the reproduced split reading of 92:15
followed by 92:16. Normalization-only punctuation or vowel-mark changes in a final
do not invalidate the proof, while a changed negative or different normalized
word does. A short last segment cannot stand in for the entire prior source when
deciding that old context was consumed.

The next ayah may itself span several endpoints, including a one-word first
segment. One endpoint may also grow across consecutive complete ayahs when its
actual primary and rolling context retain the exact, untruncated prefixes already
confirmed. A complete-looking partial may shorten to a literal finalized prefix
and resume with the missing words. The tracker retains bounded rollback evidence
for that endpoint instead of treating the provisional completion as irrevocable.

Reordering the same N-best set does not count as new evidence for another movement.
It may certify a source already accepted for that exact evidence set when the
actual primary now supplies its whole text. Alternatives cannot certify a source
that the primary did not complete. Silent/no-match requests may consume request
IDs; the next spoken endpoint still has to identify the actual preceding committed
primary and its exact words. Skipped spoken endpoints, stale revisions, clipped
negative corrections and a context gap over five seconds remain guarded.

The dispatch queue therefore includes the endpoint IDs, current utterances,
previous actual primary and truncation flags in its follow-mode identity. An
identical rolling tail can carry different chronological evidence. Finality and
revision alone still do not trigger duplicate retrieval, and ordinary search-mode
deduplication is unchanged. The transcript retains one previous final; the tracker
holds at most five bounded context references, with no linked history.

Follow dispatch also preserves up to three pending finalized endpoints in arrival
order, plus one coalesced newest partial and one active lookup. Previously, when
the lookup for 92:15 was still running, final results for 92:16 and 92:17 could
replace each other before 92:16 was checked. Its missing proof correctly prevented
the tracker from continuing. The bounded final queue keeps that actual intervening
evidence; same-endpoint corrections replace their pending entry and same-evidence
partials/finals still avoid duplicate retrieval. Search keeps its existing
newest-only dispatch behavior. Overflow drops the oldest pending final without
rewriting the surviving updates' previous-final identity or text. Missing proof
therefore remains a reason to wait; no source-match threshold has been relaxed.
The live heard-text preview remains current while these ordered lookups finish.

The reader's ten-word tail and the tracker's own twenty-four-word limit must not
discard retained adjacent negative/context words. A leading context witness
requires its own source occurrence, including ambiguous `ما`, without changing
the general search engine's semantic treatment of that word. Tests cover both
the real ten-word path and the longer defensive cutoff, positive-only sources,
source-attested controls and an archived 93:3 to 93:4 continuation.

The candidate comparator is now transitive. Continuity preference is applied
within identical strongest passage evidence, and every close competing source
is checked. A second copy of the leading passage can no longer occupy runner-up
and hide a different, equally plausible third candidate. Ambiguous recognition
therefore waits for more evidence instead of moving to an arbitrary source.

These changes do not certify arbitrary long-ayah segmentation, tajwid, phonemes,
reciter identity, or religious correctness. Repeated/shared wording may still
require more speech or an explicitly chosen reader location.

A separate installed-corpus probe sampled 100 canonical adjacent-ayah pairs from
2,414 eligible short pairs using the real twelve-plus-four local candidate windows
and the reader's ten-word tails. All 100 whole-endpoint controls advanced, and all
268 split variants and 268 cumulative-growth variants matched those controls.
The probe exposed a thirteen-word predecessor in 71:21 to 71:22 that the ordinary
ten-word tail could not certify. Current/canonical-next local candidates now have
an additional whole-primary check for two to twenty-four source words. It requires
the entire untruncated actual primary context to equal the full original source;
prefix noise, negatives, changed words, unknown history and secondary alternatives
cannot supply this proof. Global retrieval keeps its existing ten-word queries.
This sample measures source-following behavior, not microphone recognition accuracy.

### Starting with a first ayah's body

The stored first ayah usually includes an unnumbered four-word Bismillah before
its body. Reading only the body could locate that source without certifying its
completion. The resulting missing boundary proof became visible when earlier
recognized words included negatives: a body-only reading of 90:1 stalled before
90:2, and a body-only start at 112:1 advanced through 112:3 but stalled before
112:4. Complete-header controls did not have those stalls.

An already fully matched body can now provide its own completion witness. This
exception requires ayah 1 outside surahs 1 and 9, the exact normalized four-token
Bismillah at the start of the stored source, and an exact match covering every
body word through the source end. The accepted source must be the current or
canonical-next ayah. Its entire actual primary rolling transcript must equal the
body, and current-primary, previous-primary and rolling-context truncation flags
must all be false.

The witness contains only the recognized body; it does not pretend that the
header was spoken or remove it from the Quran view. Original source offsets,
vowel marks and the complete stored text remain intact. Missing body words,
changed or added negatives, arbitrary skipped prefixes, secondary-only matches
and unknown earlier history cannot supply this proof. A changed final can revoke
an earlier provisional completion through the existing revision checks. The
existing local singleton-body rule also applies without granting distant
one-word jumps.

Body witnesses are bounded to twenty-four words, but this change does not widen
the ordinary ten-word retrieval tail. It certifies already fully matched bodies;
it does not establish arbitrary longer first-ayah or incomplete-body segmentation.
The native fixture now includes the 90:1-to-90:2 and complete 112:1-to-112:4
body-only flows with canonical source and word-offset assertions. These flows
passed both their standalone native regression and every complete matrix in the
final 90-minute endurance run recorded below.

## Speech service recovery and optional alternatives

Support inspection errors now follow the same permission and recovery rules as
recognition errors. Permission denial and a synchronous `SecurityException`
cannot fall through into capture. Rate limiting waits for its existing backoff;
service failure can reach a phone provider only under the user's existing policy.
Unavailable optional support inspection still allows ordinary recognition.

Three consecutive sub-second empty/no-match requests without observed speech
trigger bounded retry instead of a permanent rapid restart loop. Real speech,
ordinary silence and valid recognition retain normal warm reuse. Empty final
callbacks no longer count as successful recognition. Installed language tags are
canonicalized before both selected-model lookup and automatic switching.

Source-index construction also observes cooperative cancellation during vocabulary
and Arabic-form construction. The local Hindi alignment loader checks interruption
during asset reads, clause/verse processing and nested values in Android's existing
JSON parser. Interrupted work cannot publish a partial Hindi cache entry or search
index. Real-store tests interrupt the Surah 2 load, confirm a clean 286-row retry,
and compare the complete guarded-parser output with the standard parser.

On Android 14/API 34 and later, provider-supplied `RESULTS_ALTERNATIVES` spans can
supply additional hypotheses when the whole-result list leaves room. The app
keeps the primary result and provider ordering, caps the complete candidate set
at five, and applies at most one provider span per added candidate. It does not
combine unrelated span guesses or substitute a Quran search winner into the
heard text. Bounds, Unicode boundaries, malformed optional parcels, duplicates
and protected negative occurrences are checked. Candidate identity uses the
same whitespace/display bounds as `VoiceTranscript`, so five whitespace copies
cannot hide a genuinely different sixth provider result. Older devices retain
the ordinary whole-result path.

The Android 13/API 33 compatibility fixture runs with both an actual API 33 host
framework and its instrumented sandbox. It asserts that the API 34 speech-span
classes are absent before exercising whole-result extraction and the controller's
start, partial, final and Stop flow. This prevents a newer host classpath from
silently making an older-device test look successful.

Android documents these span alternatives, confidence values, biasing strings
and language controls as optional/provider-dependent. There is no new audio
upload, stored recording, paid API or model download in this change. On-device
only remains a strict provider policy; an allowed phone speech service may use
its own network service, as the existing choice explains.

## Measured engineering sample

The following warm-query measurements are an earlier implementation checkpoint,
not timings of the final progressive-search UI. They use the host JVM and
installed-corpus engineering queries, not a phone microphone or an acoustic
benchmark. The warm comparison
alternated lane order, with two warmups and five measured rounds per lane.

| Arabic query | General search median | Source-only median |
| --- | ---: | ---: |
| Bismillah | 463 ms | 62 ms |
| `قل هو الله احد` | 449 ms | 103 ms |
| `الحمد لله رب العالمين` | 608 ms | 91 ms |
| `اهدنا الصراط المستقيم` | 41 ms | 16 ms |
| Ayat al-Kursi opening | 3,100 ms | 690 ms |

Before the string-sharing change below, separate post-GC construction probes
showed that the lightweight index retained about
19.96 MiB and took 6.44 seconds, versus 147.02 MiB and 26.60 seconds for the probe's
general index. The general probe uses the archived corpus harness; its combined
translation fields do not reproduce every generated Hindi/gloss field of the
native application. These figures are comparisons within that harness, not the
app's total heap footprint or promises of device timing. Native integration tests
also exercise the real production stores and their field boundaries.
After string sharing, a fresh source-only run with a 128 MiB host heap retained
16.82 MiB and constructed in 7.72 seconds. That later run occurred under a different
shared-host load and is not a cold-start speed comparison.

### Retained full-index storage

A separate production-shaped probe includes all 350,480 translation/gloss fields,
including generated Hindi fields. The general index contained 2,008,078 gloss
token occurrences but only 50,222 distinct normalized words. Its construction now
shares equal immutable strings within each index, preserves every positional
occurrence and field/provenance bit, and releases its temporary vocabulary when
construction completes. It does not use a process-wide intern pool.

At the storage-sharing checkpoint, with a 384 MiB host JVM limit, the baseline
retained 184.81 MiB after GC and the changed implementation retained 86.76 MiB:
approximately 98.05 MiB (53%) less in this
index probe. A digest of every ordered token, field boundary, generated flag,
source coordinate, original text and source hash was identical, as was a separate
fourteen-query result digest. Construction was 33.03 versus 33.19 seconds in these
runs; this supports a retained-storage improvement, not a cold-start speed claim.
The deterministic regression also fails against the original storage strategy
and verifies that shared words never merge source and generated evidence. A
mid-count interruption probe aborts within the next 128-token cancellation check.

### Construction allocation and the temporary field cache

A later controlled pair used the same production-shaped fields and a 384 MiB
host JVM limit, with native timing work paused. Both sides already include the
string-sharing change above. This follow-up reuses compiled constant regexes with
the same patterns, flags and operation order, creating a fresh matcher for each
call. It also caches exact raw short-field normalization results only while an
individual index is being built.

The temporary LRU retains at most 4,096 entries. Each cached key has at most 96
UTF16 characters, and each cached value has at most 32 tokens and 192 normalized
UTF16 characters including spaces. Longer or more expansive fields are indexed
in full through the existing uncached path. Reusing token values never combines
fields: every source and generated field keeps its own positions and evidence
flags. The cache is released by `finish()` before the completed index is
published. These are explicit storage bounds, not a measured byte-level peak
memory guarantee.

| Controlled host measurement | Baseline | Optimized |
| --- | ---: | ---: |
| Constructor elapsed time | 13.897 seconds | 14.104 seconds |
| Constructor thread allocation volume | 2,453.70 MiB | 1,359.90 MiB |
| Finished retained heap after GC | 86.82 MiB | 86.74 MiB |

The constructor allocated 1,093.80 MiB less temporary memory, a 44.58% reduction
in allocation volume. This counter totals allocations during construction; it
does not measure peak heap use. Finished retention remained approximately
86.7 MiB, and the elapsed-time pair did not demonstrate a construction speedup.
The short warm-query sample also does not establish a steady-state query-speed
improvement. These figures are separate from the earlier 184.81-to-86.76 MiB
retained-storage checkpoint, and neither comparison is a phone timing or device
memory claim.

Focused validation completed 165 storage/normalization controls, including cache
reuse, eviction, release, size limits, oversized-field preservation and distinct
source/generated boundaries. A separate old/new comparison produced identical
UTF16 outputs for 2,066 fixed and seeded Unicode inputs across eight
normalization/pronunciation methods. The full ordered-token, field-boundary,
generated-flag and source digest also remained identical, as did the separate
fourteen-query result digest. These completed focused checks do not substitute
for the integrated core, native and elapsed-time endurance runs below.

## Verification record

The final application and test snapshot is commit
`b591dd66e82003449019b35c9d56b25a22337b36`, based on `c5022e8`. All **126** frozen
source, test and configuration input hashes were rechecked after the complete
suite and were unchanged. The validation manifest was recorded at
`/tmp/quran-voice-upgrade/final-verification-inputs-b591dd6.json`; its combined
input digest is
`6919c57a768093c3d3538bc1ddfdf3e5bd9bad634e492b2085e63bbc5af0d1f5`.
A documentation-only follow-up records the completed results below.

### Core, content and Android compilation

The final `tools/check.py` run passed **53,258 core checks**, the complete content
integrity checks, official API35 resource/manifest linking and Java compilation.
It verified all **6,236 ayahs**, **77,881 word ranges**, and the existing
**31,180 translation texts/footnotes**. Quran, Hadith and translation source
content was not changed. Corpus checks include 32 positive retrieval cases,
20 absent queries, 6,122 within-surah transitions, 64 literal co-occurrences and
six source-only regressions. These are source/search checks, not an acoustic
recognition score.

Official SDK D8 also passed with `--min-api 26` on the final production app/core
classes and generated resources: **68 production Java files, 216 classes,
913,844 bytes of DEX038**, with no D8 warnings. DEX SHA-256:
`8945af5f3652cb3a109e69c655a912bc715374939550ba324bf51e365103faad`.
The input digest was unchanged before and after verification. This verifies
resource/Java/DEX compilation; it is not an APK, signing, installation, Gradle
lint or physical-device result.

### Complete Android integration suite

All **14 native test families / 121 JUnit tests passed** on the frozen snapshot.
The runner exited with code **0**, including test-owned worker and source-copy
cleanup. These tests drive the actual Activity, controller and source workers in
Robolectric, including native graphics; speech-provider callbacks are simulated.

| Test family | Tests | Result |
| --- | ---: | --- |
| VoiceDockLayoutTest | 4 | PASS |
| PreviewKeyboardTest | 1 | PASS |
| VoiceLifecycleTest | 11 | PASS |
| ReaderFollowTest | 7 | PASS |
| VoiceLegacyCompatibilityTest | 4 | PASS |
| ColdRecitationIndexTest | 7 | PASS |
| VoiceResultCandidatesTest | 9 | PASS |
| VoiceRecoveryTest | 32 | PASS |
| VoiceDispatchTest | 16 | PASS |
| HadithSnippetTest | 9 | PASS |
| SmartSearchUiTest | 14 | PASS |
| SearchPaginationTest | 2 | PASS |
| SearchSoakTest | 1 | PASS |
| VoiceSoakTest | 4 | PASS |

The earlier four-case focused integration run also passed the held cold-index
preview/full-query flow, failed preparation with explicit retry, first-ayah body
continuations and one complete short voice matrix. That short matrix lasted
71.2 real seconds, with 28 finals and 43 capture requests. Its 194.1 MiB final
host reading versus 201.1 MiB baseline is a separate short-run observation, not
the long-run memory result below.

### Completed elapsed-time voice endurance

The requested **5,400 seconds** completed as **5,437.7 real elapsed seconds**
(**90 minutes 37.7 seconds**), finishing the final complete matrix. The sustained
method ran from **14 December 2026, 01:23:06 to 02:53:44 IST**. Its enclosing
four-test family completed in **5,526.841 seconds** and ended `OK (4 tests)`;
the complete runner subsequently exited successfully.

| Sustained-run observation | Completed count |
| --- | ---: |
| Complete behavior matrices | 122 |
| Source/queue/lifecycle checkpoints | 1,586 |
| Partial recognition events | 1,342 |
| Final recognition events | 3,416 |
| Capture requests | 5,246 |
| Deliberately stale callbacks | 1,220 |
| Explicit microphone-mode changes | 244 |
| Silence, Back, rotation and Stop cases | 122 of each |
| Explicit manual source changes | 1,098 |
| Warmed and final host thread counts | 20 and 20 |

The loop uses monotonic elapsed wall time and real-paced main-loop advancement.
Android virtual-clock jumps do not satisfy the requested duration. Each complete
matrix checks partial corrections, split/cumulative source evidence, body-only
starts, ordered final bursts, manual-navigation yield, silence, stale callbacks,
mode changes, background/resume, rotation and Stop. Original source text and
word offsets remain under assertion. The ordinary short matrix and the long
run retain the same behavioral assertions and fixed memory/thread alarms.

**Memory interpretation:** final reported host heap was **329.1 MiB**, compared
with a **201.2 MiB** warmed baseline. The approximately **127.9 MiB** difference
is close to the unchanged **+128 MiB** alarm; the guarded measurements passed.
It is not evidence of flat memory or a device-memory guarantee. The final
telemetry samples used heap after the retained-heap check; its tiny reporting
allocations and any main-loop work after GC are included. Ordinary 30-second
progress snapshots are not a post-GC time series. Retained checks drain all five
Application/Activity worker queues, including the shared index worker.

A read-only audit identified a concrete host-framework retention path in the
installed Robolectric 4.18 dependency: `ShadowDialog.shownDialogs` retains every
shown dialog after dismissal until its test reset. This scenario opens voice
options twice per matrix, so those 244 dialogs can retain their old Activity
contexts through recreation. `ShadowAlertDialog` also keeps a bounded latest
reference. The original long-run observation and its unchanged alarm are retained
above; the diagnostic below does not replace or relax that test.

A separate scratch-only causal diagnostic reused the same immutable application
classes and frozen fixture helpers. After ten actual voice-options/recreation
cycles, all twenty dialogs were dismissed and all ten old voice workers had
terminated. Nevertheless, weak references showed that all ten old Activities and
controllers remained reachable. Clearing only Robolectric's `shownDialogs`
history, then collecting again, produced:

| Isolated host diagnostic | Before history clear | After history clear |
| --- | ---: | ---: |
| Retained old Activities/controllers/workers | 10 each | 2 each |
| Post-GC host heap | 200.188 MiB | 188.185 MiB |
| All Activity instances in class histogram | 11 | 3 |
| Dialog-history entries | 20 | 0 |

Eight old Activities, controllers and workers became collectible, and measured
heap decreased by approximately 12.00 MiB. The two surviving old Activities were
explicitly accounted for by untouched bounded references: the fixture's initial
obsolete request and the framework's latest-dialog pointers. The current Activity
accounts for the third histogram instance. This diagnostic passed one test in
52.972 seconds, exited successfully and preserved all 68 production-file hashes
and the compiled-class digest.

This demonstrates a material host-framework retention mechanism. It does not
attribute every byte of the 90-minute heap increase, establish a device leak-free
guarantee, or change application code, frozen tests or thresholds. No dialog-history
clearing was performed in the original 90-minute run. The diagnostic is additional
evidence outside the 121-test suite. Its receipt is
`/tmp/quran-voice-upgrade/recitation-core/retention-diagnostic/run-1797197267549662339/receipt.json`.
The corresponding upstream implementation is
[ShadowDialog in Robolectric 4.18](https://github.com/robolectric/robolectric/blob/robolectric-4.18/shadows/framework/src/main/java/org/robolectric/shadows/ShadowDialog.java).

### Additional evidence and limits

The independent actual-corpus continuity sample passed 100 whole-source controls,
268 split variants and 268 cumulative-growth variants, with changed/hidden-boundary
rejections and punctuation/diacritic controls preserved. The construction follow-up
passed 165 storage/normalization controls and exact UTF16 comparisons for 2,066
inputs across eight transformations; full ordered-token/field/source and fourteen-
query result digests were unchanged. These checks complement the integrated suite.

The voice tests validate application behavior with recognized-text events. They
do not measure physical microphone acoustics, phone-provider ASR accuracy, speaker
identity, tajwid, battery use or phone latency. The source and memory samples are
bounded engineering checks. Ambiguous wording and arbitrary long segmentation
can still require more speech or an explicit reader location.

### Current-edition reader integration follow-up

[PR #221](https://github.com/sundamunda299-rok/quran-app-advance/pull/221) exposed
seven failures in the first twenty-four methods of the separate full reader-tap
suite. The same twenty-four-method result (17 passed, 7 failed) and identical
printed assertions already existed in the accepted `c5022e8` main run
[49131607118](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/49131607118),
PR #220's final run and the earlier `40bace4` main run. The remaining 313 methods
had not executed in those failing runs. These are distinct from the completed
121-test search/voice integration suite reported above.

The native reader's current expectations had not fully incorporated the already
published Easy Hindi 1.3.99 and 1.3.100 wording changes. Those editions were
published in commits `e3e3aff7404d70fdc631bb711a7df917e9187b1e` and
`e96c19a8e527bb740a34b376c418209961ab1cd8`. Their records describe a single AI
review, not independent human scholarly or physical-device approval.

The follow-up adds a hash-pinned predecessor-to-successor adapter in the active
reader fixture. It authenticates the publication records and original historical
fixture bytes, requires each exact old expectation, and retains canonical ayah/
word identities, case counts, assertion fields and selection/reverse ownership.
Existing 1.3.101 transitions remain active. Sealed historical JSON and application,
Quran and Hindi source content are unchanged; the active expectations now express
the published wording. The explicit 6:164 native assertion follows the same
published wording change while retaining Arabic word 11.

The next full run passed those seven cases and reached 55 passes out of 56
executed methods. It exposed a separate Para 5 fixture loader whose numeric
surah/ayah schema bypassed the shared adapter. Its 4:34 word 29 popup expectation
predated the same accepted 1.3.99 publication. That loader now runs the strict
migration after its existing transition contract, retaining the numeric source
identity, literal base meaning and all note assertions. The bounded review of
that loader also migrates the full 4:34 literal selection and the 4:141 quotation
anchor while preserving selected-piece counts and negative words.

A subsequent full run reached 103 passes out of 104 methods and exposed a
different stale expectation at 19:82: its old anchors still existed, but they
omitted the subject added by the accepted publication. The successor retains the
entire canonical/shared selection for words 2 and 4. A bounded position-set audit
then checked all 396 affected rows among 49 active generic literal fixture files,
including appended Para 13 cases and grouped owners. It identified three further
published-wording successors: the 4:157 quotation anchor and the complete shared
subject at 13:13. All 43 affected hardcoded literal cases independently matched
their full current source-owned character sets. No negative words, owner IDs or
assertion types were removed.

The following native run passed 223 of 224 executed methods and exposed the
appended Para 13 reverse counterpart of that same 13:13 subject. Its exact
successor retains primary word 13 and all 401 effective reverse cases. A finite
review of the affected effective reverse routes, including prior replacements
and appends, passed all 361 generic cases and 77 nested taps from the known
combined 17–20 fixture. That combined fixture's two native methods had also
passed in the completed run; its entries remain unchanged.

The corresponding effective nonliteral audit passed 1,366 field checks in 445
affected rows across 44 active files: 433 card/meaning/note rows, 10 clause rows
and two exact paragraphs, including nine appended Para 13 rows. It compared the
asserted base/context, composed or own notes, required/forbidden fragments,
clause boundaries and exact paragraph text. No further mismatch remained in those
card, note, clause and paragraph routes within the accepted-publication scope.

The next full run reached 279 passes out of 280 methods. Every first-Juz gesture
had completed before its fixed Hindi lexical-run total failed: the accepted 1.3.99
change in 1:7 replaces a two-run W6 phrase with a three-run phrase, preserving the
owner and changing the total from 5,458 to 5,459. The separate Para 1 stage needed
the same fixed total and its independent literal row 4 needed that same exact
two-piece phrase successor. Its first selected piece and canonical word 6 remain
unchanged.

An independent recount checked all 6,236 per-ayah counts and 114 source hashes in
seven publication phases: before/after 1.3.99, before/after 1.3.100, before/after
1.3.101 and current. It counts maximal Unicode letter/mark/number runs separately
within each linked segment, skips neutral and continued text, counts shared or
grouped segments once, and includes the eligible twelve-run opening text. Every
changed fixed total matches its preceding publication and exact per-ayah deltas.

| Juz | Prior fixed total | Published fixed total | Relevant publication |
| --- | ---: | ---: | --- |
| 1 | 5,458 | 5,459 | 1.3.99 |
| 2 | 5,562 | 5,584 | 1.3.99 |
| 3 | 5,758 | 5,763 | 1.3.99 |
| 4 | 5,576 | 5,578 | 1.3.99 |
| 5 | 5,447 | 5,456 | 1.3.99 |
| 6 | 5,471 | 5,474 | 1.3.99 |
| 7 | 6,054 | 6,058 | 1.3.99 |
| 8 | 5,689 | 5,698 | 1.3.99 |
| 9 | 5,514 | 5,529 | 1.3.99 |
| 10 | 5,380 | 5,404 | 1.3.99 and 1.3.100 |
| 11 | 5,884 | 5,911 | 1.3.100 |
| 12 | 5,925 | 5,949 | 1.3.100 |
| 13 | 5,855 | 5,880 | 1.3.100 |
| 14 | 5,683 | 5,698 | 1.3.100 |
| 16 | 5,903 | 5,923 | 1.3.100 |
| 17 | 5,155 | 5,177 | 1.3.100 |
| 18 | 5,499 | 5,525 | 1.3.100 |
| 19 | 5,680 | 5,721 | 1.3.100 |

The existing 20–30 totals and combined 62,353 total already match 1.3.101 and are
unchanged. All 47 explicit traversal ranges retain their canonical ayah, Arabic
word and opening counts. The separate Para 1 constant remains an exact integer,
5,459, with its existing four-times gesture assertion (21,836 per width). No
runtime-derived expected total, minimum threshold, skipped target or shortened
gesture loop replaces the fixed assertions. Count-provenance receipt SHA-256:
`cd9991b100b5955241167dbc056c34f0cb70489da11b47eda6f53cda84c2e001`.

The next native run reached 311 passes out of 312 methods and exposed the separate
shared-grammar fixture for the same 13:13 subject. Its exact published successor
replaces `वे` with `फिर भी ये लोग`, retaining primary word 13, precisely the owners
13 and 14, and the original grammatical explanation. The existing loader applies
the successor after its immutable Para 13 replacements and appends; all 77
effective shared cases remain. The adapter explicitly checks the unchanged
primary and complete owner array. A bounded review found only this active shared
fixture route. Complete character-to-primary/owner maps match at all eleven
affected Para 13 references, including five with no expected shared text.
The twenty hardcoded note oracles in a later, unexecuted method also match their
current composed source notes. These static checks do not substitute for native
execution of the remaining methods.

A bounded audit of the remaining unexecuted methods identified a separate fixed
source-phrase count in the details/Recall check. Replaying the actual historical
builder helpers at `25e5311` yields 27 declared Hindi phrases and one automatic
joined phrase at 2:181: 28 total. The accepted 1.3.99 publication `e3e3aff` adds
exactly sixteen declared phrases, retaining every original row and the same
automatic phrase: 43 + 1 = 44. Current builder rows match that accepted set and
the database whose hash matches the committed content manifest. Repeating the
actual `ContentStore.sourceGlossSpans()` query for all 5,101 eligible words, with
the test's exact ayah/first-word/last-word deduplication, also produces those 44
identities. The test retains a fixed expected integer, now 44, and all per-word
source, range, nonempty-text, authored-meaning and negative assertions. The other
four scoped nonliteral methods match their current source fields. These are
static source checks, not native test results; all methods still run in CI.

The full reader stage in run
[49206525995](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/49206525995)
then passed **337 of 337 methods** across all 70 batches: zero failures, errors
or skips, exact coverage, unchanged inputs and no receipt problems. Its elapsed
time was 2,039.970 seconds. The separate Para 1 stage reached its first method
and reported `NoSuchFieldException: pinned`; its other nine methods did not run.
The already accepted production commit `6120973b1fcb76fc2991ceeb79922e22b88140dd`,
which predates this upgrade's baseline, removed that private flag. Both gestures
retain selection and a hold additionally shows details.

The active separate harness uses the existing full-reader `detailsVisible()` helper
at all five obsolete reflection sites. Its three exact hold-state assertions and
neutral-state capture/comparison remain. The helper checks both the explanation
panel and the details child, preserving the cleared-state behavior as well.
An independent inventory verified all twelve reflected helper signatures, six
direct fields and two indirect fields against the current classes. All ten
methods, assertion-kind counts, gestures and the fixed 5,459 target count remain
unchanged. This compatibility repair changes no application, source content,
fixture overlay or full-reader method. The final CI run must still execute and
pass the complete separate stage.

The next run, [49211033066](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/49211033066),
on `244ee29f3ec56e28050fdd362a92d8b6e2a07048` passed all 337 full-reader methods
in 70 complete batches and all ten separate Para 1 methods. Both artifacts have
exact method coverage, unchanged inputs, and zero failures, errors or skips.
Elapsed times were 1,505.077 seconds for the full reader and 132.971 seconds for
the separate executions. Search/voice passed 121 tests, and both historical
offline jobs passed. The remaining `verify` job rejected the changed archived
Para 1 Java file in `check_para1_preservation.authenticate_history()`.

That Java file belongs to the sealed 2026-12-10 review. The current compatibility
changes had been applied to the wrong location. The follow-up restores the
archived file byte-for-byte from the accepted baseline, which matches the sealed
`4a058cdf45e78a18c38c97396eeb0439a52830b3` publication. The already-passed current
Java is relocated unchanged to
`docs/easy-hindi-reviews/native-reader/para-one-current/ParaOneReviewTest.java`;
its SHA-256 remains
`0611565dd481e5dadb7ed12f5302b1d8d8ba2e4aef2ac37c5ec164a886917561`.
The active runner uses that current source and records its actual inputs while
retaining the archived fixture JSON. Historical runners, tests, evidence and
digests remain untouched. The existing full preservation gate still authenticates
and replays the sealed publication. An additional early authentication step
detects an altered archive before the long offline replay begins.

A bounded inventory compared all 44 then-changed paths with preservation contracts
and all 198 archived review files with their sealed Git blobs. The misplaced Java
file was the sole archived mismatch. Historical runtime is replayed from its own
snapshot; current application behavior remains subject to current tests. The
successful native receipts above establish the relocated Java's behavior, while
the new routing and restoration require their own focused checks and a complete
successful final CI run before merge.

Focused restoration verification passed the unchanged full preservation checker
in 10.37 seconds, including both historical and unchanged-content replays. Its
19 negative controls, the current runner's 15 controls, the archived runner's
eight controls and the common reader runner's 21 controls all passed. An actual
prepared-source manifest probe covered 572 inputs and 46 copied Java/POM files;
it uses the real common manifest, not the synthetic test stub. These checks did
not start a JVM or claim a new native run. The new current runner and its exact
ten-method execution remain part of the final CI gate.

The final record contains 69 exact successors across 35 sealed fixture files,
retaining all 6,777 effective cases in those files. Seventeen successors reproduce
the existing offline contract; the other 52 follow the accepted publication
deltas and their source-owned fields. These are static migration checks, separate
from the full native suite below.

All 337 reader methods and their widths remain enabled. The successor fixture
also has an explicit workflow path trigger. The PR's `reader-taps` gate runs the
complete native suite and the separate Para 1 review; its Actions result is the
authoritative integration result. Neither the old baseline failure nor the local
voice test pass substitutes for that gate.

### Publication status and reproduction

The implementation and verification above were completed locally before
publication. The initial feature-branch push was blocked by automatic approval
review pending the owner's explicit permission to publish the changed code.
On **14 December 2026**, the owner explicitly authorized publishing the prepared
branch, creating its pull request, completing the repository's checks and merging
into `main`. That authorization resolves the earlier publishing block.

The fresh upstream fetch still found `main` at
`c5022e802ffe2132a162576c413261e084faa3d2`, the tested baseline. Application code
and the search/voice fixtures remain identical to `b591dd6`. The later reader
expectation adapter and its workflow trigger are described above; other subsequent
edits record validation and publication status. The pull request and its Actions
results provide the current
publication/merge status. All existing remote gates must pass before the authorized
merge; this report's local results do not replace those gates.

Reproducible commands:

```sh
python3 tools/check.py --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
python3 tools/live_preview.py --check-layout --check-input --check-lifecycle \
  --check-voice-recovery --check-search --check-snippets --voice-soak-seconds 0
python3 tools/live_preview.py --voice-soak-seconds 5400
```

The final local run combined all fourteen families with `--voice-soak-seconds 5400`
and used a 1,200 MiB host JVM limit; the separate API33 compatibility family used
its actual API33 host and instrumented frameworks with a 384 MiB limit. Test
assertions, timeouts and behavioral gates were not bypassed. Temporary evidence
and diagnostics stay outside the repository under `/tmp/quran-voice-upgrade`.

Primary Android API references:

- [SpeechRecognizer results and optional alternatives](https://developer.android.com/reference/android/speech/SpeechRecognizer)
- [AlternativeSpan substring boundaries](https://developer.android.com/reference/android/speech/AlternativeSpan)
- [RecognitionListener callbacks](https://developer.android.com/reference/android/speech/RecognitionListener)
- [RecognizerIntent capabilities and provider-dependent extras](https://developer.android.com/reference/android/speech/RecognizerIntent)
