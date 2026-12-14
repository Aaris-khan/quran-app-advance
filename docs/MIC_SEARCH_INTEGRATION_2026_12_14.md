# Microphone, search and download integration — 14 December 2026

This integration combines the microphone/download work through
`6e8afc35771dddb40f5f8a36896dae8095eebbfb` with the independently reviewed
recitation and cold-search work in [PR 221](https://github.com/sundamunda299-rok/quran-app-advance/pull/221),
revision `244ee29f3ec56e28050fdd362a92d8b6e2a07048`. Both started from
`c5022e802ffe2132a162576c413261e084faa3d2`. The pull request records the final
published revisions and completed remote results; this document describes the
integration decisions and the local evidence available before extended runs.

## Runtime behavior preserved and combined

Application-owned full-index preparation now survives cancellation of the query
that requested it. An independent source-only Arabic index supports cold
recitation following while translation preparation is busy. Its temporary cache
is released after the full index becomes available. UI callbacks and readiness
polls remain owned by the live query generation, so leaving search cannot replay
an obsolete query into a later screen.

Source-only following cannot lose its limited candidate slots to translation
hits. The merged planner retains reference eligibility for original user input
and keeps generated lexical windows, spelling repairs and numeric-reference
interpretation separate. Existing malformed-Hadith-number, collection-scope,
probe-cache identity and original-source highlighting protections remain.

The speech queue preserves a bounded sequence of final endpoints needed to prove
recitation continuity, alongside the latest partial. Following supports split
and cumulative source evidence, actual prior-final identity, silence gaps,
corrected finals and deferred visual movement while the reader controls scrolling.
Explicit source/mode changes still clear stale phrase intent. Automatic following
does not accidentally trigger that manual reset.

The integration preserves the explicit microphone/playback handoff, all-live-
Activity listener registry, retained configuration sequence, request-owned
recognizer hints, provider capability reset and cooldown scheduling. Download
progress, validated partial-file recovery, backup/startup behavior and the measured
mic clearance above download/player/navigation footers are retained.

## Additional defects found during integration

### Phrase reset and provider cooldown

A textually clean merge of `VoiceSessionPolicy.restart` could shorten a pending
rate-limit deadline. A rate limit at time 0 scheduled 5000 ms, but a phrase reset
at 100 ms could permit a request at 400 ms and erase escalation. The new regression
failed before the repair. Restart now retains the maximum of the existing deadline
and an overflow-safe release gap, preserves the failure count and invalidates the
old request. Foreground transitions cannot bypass that stored deadline.

### Retained Arabic boundary context

The transcript could retain a leading `ما` while alignment silently ignored it,
reported ten exact matches with full coverage, and followed a positive-only
source. A synthetic non-scripture reproduction exercised the actual tracker,
alongside source-attested and ordinary controls. Attached `وما` and `فما` exposed
the same boundary loss.

The voice-specific predicate now retains those particles and requires the leading
retained token to have its own source witness. The 24-token alignment cutoff keeps
one such adjacent context token before the entire bounded negative run. Excessive
runs still abstain. These ambiguous particles are not global semantic negatives.
The 31 additional controls pass in both the standalone correction and this merged
tracker; source-attested matches preserve the original active-word offsets.

The optional API34 speech-span adapter initially used a different protection list.
Four native controls showed that it could remove `وما`/`فما`, including losing one
of two occurrences. It now calls the same boundary predicate and retains the
existing occurrence-count check. All 16 optional-span tests pass; the provider's
primary transcript and whole-result order remain unchanged.

### Verification bootstrap

Two fresh remote UI jobs stopped before tests because Maven Central returned
HTTP 429, once for a pinned standalone framework and once for native runtime
dependency resolution. The workflow now uses the repository's existing Central
mirror settings for Maven. Standalone Central downloads may try that fixed
mirror once after 429 or 503. Other hosts/statuses, transport errors and integrity
failures do not grant fallback. Temporary bytes must satisfy the original pinned
SHA-256 before publication, and failed transfers remove their partial file.
The complete helper/control suite passes 21 tests, including 12 new file and
controlled-response tests. Dependency versions and hashes are unchanged.

## Current reader verification without changing the archive

The accepted content already contains newer Hindi wording, while historical
expectations describe earlier editions. The previous unchanged reader run executed
24 of 337 planned methods and stopped with seven known assertion failures; its
313 unexecuted methods were never counted as passing.

The reviewed native fixture adapter from PR221 records 69 exact successors across
35 sealed files, retaining all 6,777 effective cases. It checks predecessor bytes,
publication identity, source owners and assertion structure before applying each
recorded successor in memory. Canonical source content and archived fixture files
remain unchanged.

The separate archived Para1 harness also reads a private `pinned` field removed
by an earlier accepted app change. Editing that archived Java directly fails
`check_para1_preservation.py`. This integration restores its exact sealed bytes
and adds [a current runner](../tools/run_para1_current.py) outside the archive.
Only its temporary compiled Java receives six exact substitutions:

1. Five obsolete field expressions call the existing details-visibility helper,
   which checks both the explanation panel and details child.
2. The lexical target count becomes 5459, authenticated against edition 1.3.99.

Independent enumeration covers all 148 rows: 5446 body targets became 5447, while
the additional opening contributes the same 12. The sole count change is 1:7,
Arabic owner 6, where the already accepted phrase has three lexical runs instead
of two. The 2:97 note change does not change its 38 targets; neutral targets remain
10. The existing authenticated literal-case successor covers the corresponding
old wording without another fixture rewrite.

The derived Java has SHA-256
`38bbc92f7a7271c94b7a279dcf6037bab25e774520b2c8e6660f35a6992bec9d`.
Reverse substitution reproduces the sealed input exactly. All ten original methods
and 97 actual JUnit assertion/fail calls remain. Each fresh JVM has immediate
preflight and postflight hash checks across 560 source inputs and 46 copied files,
including every runtime Hindi asset the reader actually copies. A failed preflight
starts no process and cannot claim execution coverage. Skips, rerun substitutes,
wrong or duplicate reports, failures and nonzero exits remain failures.

The new 24 fault controls and the original eight receipt controls pass. Independent
inspection confirmed all 198 archived review files and 403 protected inputs retain
their exact historical identities. The real ten-method native suite then passed
completely, from 04:35:53.259 to 04:38:58.763 UTC: every method was invoked once,
every preflight/postflight input check passed, and no method failed, errored or
skipped. These actual gesture results are separate from the runner fault controls
and the final remote gates.

## Reconciliation with the merged recitation work

PR221 subsequently restored its sealed Para1 archive and moved its current Java
and runner into `native-reader/para-one-current` before being merged as
`9f1f31c5ec9cb55eac37e6c28a027f6cf165d5b4`. Its runtime sources and resources are
identical to the already integrated `244ee29` revision. This integration preserves
all three newly merged current-review files and their 15 runner controls, along
with the early archive-authentication workflow step and historical evidence notes.

The active combined CI path remains `tools/run_para1_current.py`, which additionally
authenticates the exact sealed-to-current derivation and checks inputs immediately
before each JVM. Both routes retain the same ten method identities and 97 JUnit
assertion/fail calls. Their separate runner controls remain enabled; current app
verification does not replace or modify the historical replay.

## Coordinated local verification

The immutable application snapshot `1797222363626876572-fdd4ba39` passed **207 native
methods across 20 families**, with its 70 captured runtime Java sources still
matching the integration. The run covers API35 application/UI behavior and a
separate genuine API33 framework classpath. It contains no background uncaught
exception or out-of-memory diagnostic. Its search and voice endurance cases ran
one short matrix each; they are not three-hour results.

The complete repository check passed **53,383 core assertions**, 32/32 corpus
retrieval cases, 20 absent-query controls, 6,236 coordinates, 77,881 word ranges
and identity checks for all 31,180 translation texts. Android resource/manifest
linking and Java compilation passed. The original historical preservation gate
also passed after the archive was restored.

Debug APK, release APK/AAB and core/app lint built successfully: 116 tasks in
2 minutes 51 seconds. Debug/release lint reports have zero errors and 50 warnings.
The 49 prior warning identities remain; the additional annotation recommendation
concerns a private API34 helper whose only call is SDK-guarded. The real API33
compatibility family passes all four methods, including absent newer speech
classes and the basic recognition path.

## Extended execution and practical limits

Separate audit-only workflows exercise real Activity search and simulated provider
callbacks for at least 10,800 measured seconds each. Their logs retain requested
and actual elapsed time, source identities, stale-callback/cancellation checks,
resource samples and captured source hashes. Completion is reported only after
the actual runs finish. Audit-only workflow files do not belong in the application
merge.

The first combined voice endurance run failed its unchanged 128 MiB retained-heap
growth alarm after roughly 84 minutes. Its failed run and artifact remain evidence
of a failure, not a completed three-hour pass. The pinned Robolectric 4.18 dialog
shadow records every shown dialog in a static list and does not remove dismissed
entries. Each voice-mode choice therefore kept an otherwise retired Activity
reachable from this test recorder.

A faithful navigation/recreation diagnostic reproduced 160 retained Activities
and 320 recorded dialogs at 366.956 MiB. Releasing only the verified closed-dialog
recorders reduced retained heap to 187.727 MiB and left one bounded fixture owner.
Another 160 cycles stayed bounded, finishing at 189.090 MiB with one old Activity
and zero Toast entries. This diagnosis ran against the unchanged app runtime;
it did not clear application callbacks or change Activity cleanup.

The narrower committed repair asserts that each chosen options dialog has closed
and removes exactly that dialog from the shadow's list. It leaves unrelated
dialogs, both latest-dialog pointers and application state untouched. The heap,
thread and real elapsed-time limits remain unchanged. Every post-GC measurement
now prints its exact byte values before assertions, including the recorded-dialog
count. A fresh complete voice endurance run is required; the PR records its
outcome separately from the failed first run.

These results cover application state, actual archived data, native text/layout,
controlled HTTP/media/recognition boundaries and Android packaging. They do not
measure a physical phone's microphone acoustics, speech-provider accuracy, battery
life or frame times. Download requests survive Activity recreation and retain
partial files; a persistent background download service is outside this change.
