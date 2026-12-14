# Voice request boundaries and conservative reader following

Review date: 14 December 2026. Changes cover request ownership, playback
handoffs, recovery scheduling and evidence selection. Original Quran, Hadith and
translation content is unchanged.

## Provider and request ownership

The controller previously invalidated language capabilities only when an old
recognizer object still existed. Background suspension destroys that object,
so a later on-device/phone provider change could reuse the previous provider's
regional language and downloaded-language list. Provider changes now reset
that knowledge even after the object has been released. The replacement starts
from the selected language and performs its own capability discovery. Optional
feature rejection also belongs to a provider, so a replacement can discover its
own support without inheriting the previous provider's failure.

Source vocabulary updates now have a per-request immutable snapshot. This
keeps capability discovery, the actual listening intent and client-error
recovery consistent. A UI update can prepare the next request's hints without
changing an in-flight request. Clearing future hints no longer suppresses a
basic retry for a current request that actually used hints; adding future hints
does not misclassify a hint-free request's service error. Basic fallback checks
the extras actually attached to that request, including the API-level guards.

These behaviors follow the Android
[SpeechRecognizer request/support contract](https://developer.android.com/reference/android/speech/SpeechRecognizer)
and the provider-specific
[RecognitionSupport language lists](https://developer.android.com/reference/android/speech/RecognitionSupport).
No speech service, network permission or provider consent is added by this change.

## Foreground return respects existing recovery deadlines

Background/foreground transitions formerly reset the retry deadline to the
return time. This bypassed the provider rate-limit cooldown and could issue a
new request too early. The session policy now retains the pending deadline
while capture is suspended. Foreground return either resumes immediately when
it is due or schedules one retry for the remaining interval. The microphone
control remains armed and displays a recovering state. An interrupted active
capture has no pending cooldown and can resume normally. Explicit Stop/new
Start still resets that session's retry policy.

## Playback cannot arrive late behind an armed microphone

The Activity's active-recitation flag is set only after a service Play command
passes its asynchronous content-readiness callback. A Play intent already sent
to Android, or already waiting for that callback, could therefore arrive after
the microphone had started without receiving the Activity's conditional pause.
An in-flight decoder could similarly become ready before the separate pause
intent reached the service.

The application now keeps a playback generation. Starting or resuming voice
capture revokes earlier playback work. App service commands and notification
actions capture their generation when created; the service checks it again at
delivery, content readiness, decoder setup, preparation, completion and automatic
focus recovery. Obsolete work cannot start or repeat recitation. A service that
was created solely for a revoked command stops itself. A later explicit Play
still works. Repeated microphone pause preserves the loaded player's position
and refreshes notification actions with the current generation, so stale Resume
actions are rejected while newly displayed ones remain usable.

Foreground return uses the same audio handoff as an initial microphone start
while the microphone remains armed. It does not create a replacement voice
session or reset its recovery deadline. A newer explicit notification or media
Play/skip action first stops the microphone, including an enabled session that
is currently suspended in the background. Returning afterward keeps playback
running and does not automatically reclaim it for the older microphone intent.

The service performs this ownership handoff synchronously after its generation
and content-readiness checks, before playback can start. Pure Pause, the
microphone's idempotent pause, invalid boundary skips and rejected old commands
do not stop the microphone. The Activity also cancels pending device speech and
word-play checks during an accepted playback handoff. Every live Activity's
callback is registered before asynchronous startup and removed by identity at
destruction. The application invokes a snapshot of this identity-based registry:
an older paused Activity cannot later resume capture over the accepted playback,
and an older concurrently resumed window cannot continue listening behind it.
Destroying any Activity removes only its own callback.

An application sequence records accepted explicit playback even while no
Activity exists. Retained configuration-resume intent includes that sequence;
if the user plays audio during the destroy/recreate gap, the older microphone
intent is discarded. This is process-local intent fencing, not a saved
microphone-on preference or background recording service.

## Ambiguity and negative context stay visible to reader alignment

Reader candidates previously mixed a same-passage continuity preference into
the sort comparator. With a third, different passage of equal evidence, this
preference was non-transitive. The first two candidates could appear to resolve
a repeated-passage tie while hiding the third ambiguous source.

Candidates now have a total evidence/identity order. Current/next passage
continuity is applied separately only within an equal-evidence repeated
passage, and every eligible alternative is checked before moving the reader.
A synthetic three-passage regression failed before the fix; all six candidate
orders must abstain afterward. A positive control still follows the current
occurrence when the only alternatives are repetitions of the same passage.

The local aligner also truncated a rolling query back to 24 normalized tokens
even when the transcript had deliberately kept an adjacent negative as a 25th
token. The aligner now retains a bounded immediately preceding negative run.
An excessive run abstains instead of expanding the alignment matrix without
bound. An absent negative cannot become positive source evidence, while an
attested negative retains its original source offsets. The combined search
correction also recognizes the canonical normalized Urdu spelling of `نہیں`.
This protects explicit local word context; it is not a general grammatical
scope parser.

A later review reproduced a separate boundary loss with ambiguous Arabic
`ما`: a ten-word reader window retained it as an eleventh token, but the local
aligner discarded it as unmatched leading noise and accepted the positive
source with full coverage. The attached forms `وما` and `فما` could be dropped
by the window itself. The voice-specific boundary predicate now retains those
forms, and a retained leading boundary word must have a source witness. These
particles remain outside the general negative classification. At the direct
24-token alignment cutoff, one such adjacent word stays with the entire
bounded explicit-negative run; excessive runs still abstain. Attested particles
and ordinary positive passages continue to follow with their original offsets.

## Reproducible regression checks

The new checks are registered in the existing suites:

- `core/src/test/java/com/aaris/quran/core/VoiceChecks.java`: retry deadlines,
  foreground callback fencing, elapsed deadlines and explicit new sessions.
- `core/src/test/java/com/aaris/quran/core/VoiceFollowChecks.java`: six candidate
  permutations, repeated-source positive control, rolling-window negatives,
  retained Arabic boundary witnesses, unchanged active source offsets and
  excessive-context bounds.
- `tools/live-preview/VoiceRecoveryTest.java`: provider replacement in both
  directions, capability-time hint updates, current/future hint error ownership
  and the actual controller timer after a backgrounded rate limit.
- `tools/live-preview/VoiceDispatchTest.java`: service intents delayed until
  after microphone startup, service readiness already queued at startup, late
  decoder preparation, stale/fresh notification Resume actions, explicit
  background playback followed by foreground return, MediaSession Play/skip,
  playback during configuration replacement, overlapping Activity cleanup,
  multiple retained Activities and simultaneously resumed windows.

Run `python3 tools/check.py` for the core/source gate and
`python3 tools/live_preview.py --check-voice-recovery --check-lifecycle` for
native controller and Activity checks. Host callback tests do not record a
microphone or measure physical-phone acoustic recognition accuracy.

### Observed focused verification

The captured pre-fix controller failed all five new native regression methods;
its 21 existing controller methods passed. The corrected generation passed:

| Suite | Result |
| --- | --- |
| Voice session/transcript core checks | 2,948 assertions passed |
| Source-alignment/glide core checks | 115 assertions passed |
| Actual Activity voice lifecycle | 6 methods passed, 10.438 seconds |
| Native reader-follow geometry | 7 methods passed, 24.302 seconds |
| Controller recovery and new request-boundary regressions | 26 methods passed, 3.119 seconds |
| Actual Activity/source-worker dispatch | 13 methods passed, 62.124 seconds |

The four native families contain 52 passing methods, run in separate JVMs by
the normal runner. The generation was `1797218916550446596-abb59d94`; its captured
controller, session policy, follow tracker, shared text matcher and all four
native test files were compared with the working sources and matched. Java
compilation used JDK 21 with `--release 17`. Existing resource-ID and SQLite
CloseGuard diagnostics were emitted; JUnit reported no failing methods. These
focused results are separate from the final integrated repository/CI gates.

Further service review added late service readiness, late intent delivery,
late decoder preparation and stale-notification regressions. The preserved
pre-fix production sources failed each intended assertion; corrected focused
runs passed them. The final ownership rule also makes a newer explicit playback
choice win over suspended or retained microphone intent. Background-only
pause/resume continues to restart the armed microphone in `VoiceLifecycleTest`.

A second preserved before/after snapshot exercised six explicit playback
scenarios: a fresh service Play after rejecting an older one; refreshed
notification Resume; explicit background playback; MediaSession Play/skip
alongside rejected older commands; playback during the configuration gap; and
old-Activity cleanup after the replacement registers. All six failed at their
intended ownership assertions before the fix, and all six passed afterward.
The same focused run reproduced the still-open device-voice chooser's null
engine crash, then passed its immutable-selection-key fix. Thus that comparison
reported **7 failing before / 7 passing after**, with the corrected native run
taking 29.18 seconds. Logs and captured source hashes were retained separately
for the integration review; they do not replace the final whole-suite gates.

The final ownership pass reproduced two additional failures with a single
Activity callback: an older suspended Activity could reclaim playback on return,
and an older simultaneously resumed window could keep capturing. Both fail
against that preserved version. The identity-registry version passed those two
scenarios and all six preceding playback-ownership controls together:
**8 methods passed in 29.69 seconds**. No recognition provider or physical audio
device was involved in these deterministic callback tests.

The retained-boundary follow-up added 31 source-level assertions. Its first
preserved run failed on the unmatched `ما` wrong positive; after that correction,
a second preserved run failed on the dropped `وما` reader window. The corrected
sources passed **146 VoiceFollowChecks assertions** and the complete
**52,700-assertion CoreChecks family**. The controls cover local reader abstention,
attested and ordinary source matches, the direct 24-token cutoff, attached
particles, whole negative runs and the excessive-context bound. The source
hashes were unchanged during the fresh JDK 21 / `--release 17` compile and run.
These are deterministic text/source checks, separate from native callback gates
and any already-running audit pinned to the earlier production revision.

The complete `VoiceDispatchTest` family now contains **23 methods** and
`TranslationSpeechTest` contains **12 methods**. The normal native runner
includes both families. The focused comparisons exercise platform callback
ordering and source-backed application state; they do not claim measurements
from a physical headset, microphone or speech engine.
