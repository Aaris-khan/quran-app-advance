# Microphone, search and download reliability audit — 14 December 2026

This follow-up starts from main commit
`61ce5c6303ab2fd7c75297b1018b03302ca1402b` (PR 226). It addresses additional
reproducible lifecycle, search and transfer defects in that version. The existing
native circular download indicators, determinate byte progress, source attribution,
and explicit microphone/playback handoff are retained.

The accompanying pull request records the published revision, completed checks,
baseline failures and the actual elapsed time of the requested endurance run.
An uncompleted or failed test is not counted as a pass.

## Live microphone mute

The existing controller checked microphone access at request boundaries. A device
mute during a long live request, an asynchronous support check, or a provider
cooldown could therefore leave the session armed until another boundary occurred.

On API 28 and later the controller now observes Android's dynamic microphone-mute
broadcast while the user-enabled session is in the foreground. It reads the actual
device state, invalidates the session before cancelling recognition, removes pending
work, clears recognition context and shows the access problem. Unmuting cannot
restart capture without another explicit microphone action.

The observer belongs to the application context and is removed on Stop, background,
terminal failure and close. Repeated starts cannot accumulate receivers. Older
devices retain the existing request-boundary checks. API 33 uses the non-exported
receiver registration flag, and the genuine API 33 framework test exercises it.

The broadcast is documented by Android's
[AudioManager API](https://developer.android.com/reference/android/media/AudioManager#ACTION_MICROPHONE_MUTE_CHANGED).
It has no mute-state payload. This change follows the device-mute state exposed by
`isMicrophoneMute()`; it does not claim coverage of every manufacturer's privacy
tile or measure microphone acoustics or speech-provider accuracy.

Five added controller methods and one API 33 method cover live capture, pending
support, cooldown, registration ownership, unmuted notifications, Stop, explicit
restart and rejected stale provider callbacks. The voice endurance matrix adds
mute/unmute/restart and checks receiver ownership across repeated sessions and
Activity recreation.

## Search correctness and long-paste cost

### Independent source fields have no shared distance

The established search policy permits weak remembered-word matches pooled across
independent original source fields. Those results carry zero phrase, sequence and
proximity evidence. Admission nevertheless used temporary physical positions in
the combined index, making an identical query appear or disappear when unrelated
fields were reordered between the matching words.

Sparse pooled-word admission now uses its existing lexical coverage, rarity,
weighting, negation and repeated-token gates without inventing distance between
independent fields. Real distance within a single source field still matters.
Actual compact passage evidence ranks above pooled words. Queries, original
Arabic, coordinates and source hashes remain unchanged.

The added controls cover all three sparse admission branches, adjacent and
separated fields, reordered query words, protected negation, far-apart words in
one field, ordinary pooled recall and the production search result identities.
The original `TextMatch` fails the new storage-order regression. Existing weak
recall expectations are preserved.

### Bound impossible fuzzy-title planning

Hadith reference parsing previously split, copied and rejoined a complete long
paste for as many as ten fuzzy book-title attempts. Its grammar can consume at
most five fuzzy-title words and ten reference words. Longer text cannot match
that shape.

The planner now rejects that impossible fuzzy-title shape before those copies.
It retains the complete remembered text, exact collection scope, ambiguous
narrator-like prefixes as prose, longer exact installed titles, and the longest
supported fuzzy title plus numeric reference on either side.

A controlled host allocation probe used a 100,000-word query, six warmups and
twelve measured parses in a 96 MiB JVM. Thread allocation changed from
770,602,048 bytes to 177,598,432 bytes, approximately 77% less for that workload.
Observed elapsed time changed from 1,528 ms to 947 ms. These are host parser
measurements; they are not phone latency, frame-rate or battery measurements.

## Download interruption and recovery

### Pause while another request owns the file

Reciter playback and an explicit batch can request the same ayah. The old
intrinsic monitor made waiting uninterruptible, so cancelling the waiting request
could keep its single worker occupied until the independent transfer finished or
timed out.

Transfer ownership now uses a timed, interruptible lock. The waiting batch can
pause, or the waiting playback request can be cancelled, while the other owner
continues. The waiter never disconnects the independent connection. File writes
remain exclusive and cancellation is rechecked after acquiring ownership.

Two controlled concurrent tests require the cancelled worker to be released
within two seconds while the original transfer stays active.

### Continue valid server-sized partial ranges

Both downloaders accepted a correctly formed partial interval but then treated
its end before the full file size as an interrupted download. That exhausted the
word-pack retry budget after three valid intervals and stopped reciter transfer
after one.

A completely received, validated HTTP 206 interval now advances the next request
to its exact end. It does not consume a failed-attempt budget. Reciter requests
retain their representation validator. Incorrect offsets, changed totals,
truncated bodies, excessive bytes, redirects away from HTTPS and final integrity
failures retain their previous protections. Each subsequent request rechecks
cancellation and storage availability.

This handling follows the partial-response rules in
[HTTP Semantics, RFC 9110](https://www.rfc-editor.org/rfc/rfc9110.html#name-range).
The new tests require multiple successful server-sized intervals and verify exact
offsets, retained validators, final installation and file identity.

### Retry a verified file after publication failure

Previously any installation exception deleted the complete downloaded word pack,
even when its integrity had passed and only filesystem publication failed. A
retry therefore fetched the entire Surah again.

Validation failures now have an explicit exception type. Invalid bytes are still
discarded. A filesystem replace or rename failure before publication retains the
verified staged download so a later Retry can revalidate and install it. This does
not guarantee recovery from every filesystem error after the file has moved.
A real-filesystem obstruction test
removes that obstruction and verifies successful retry with only one total HTTP
request. A separate malformed-container control confirms that a matching fixture
checksum cannot override index/container validation.

## Audio completion and Stop

The asynchronous `MediaPlayer.onPrepared` callback previously called `start()`
outside the setup error handler. A decoder start failure could escape on the main
loop while retaining focus and player resources.

The callback now handles the device error, releases its player and focus, and
invalidates pending work. Explicit Stop and terminal completion also perform that
cleanup immediately before requesting Android service destruction. A queued
prepared or focus callback cannot start playback in the interval before
`onDestroy`.

The new regressions inject a decoder start failure and issue explicit Stop before
service destruction. Existing focus interruption, stale completion and microphone
handoff controls remain enabled.

### Apply an already-ready media command before old decoder callbacks

The generic application readiness callback deliberately posts onto the main
thread, including when initialization has finished. Using that extra queue hop
for every service command left a short interval after a new Play was accepted
but before it took ownership. An old player's completion or error could stop the
service and discard that newer command.

The service now executes its existing guarded command inline when application
initialization is complete. Its Android command and MediaSession entry points
already run on the main thread. Cold initialization still uses the original
readiness queue and command-generation checks; the generic application callback
keeps its asynchronous semantics for other callers.

Two executed regressions accept a newer Play, deliver the old decoder callback,
and require the new decoder to survive. Cold-start cancellation tests explicitly
hold the real readiness latch, preserving the pending-readiness behavior they
are intended to test.

### Fence Play requests still waiting in an Activity

The deeper event-order review found another owner of pending playback: an Activity
can still be checking its cold word-audio cache or saved reciter file before it
issues a service command. Its local request generation does not observe a Mic
action in a different live Activity, or a notification/MediaSession Stop. The old
continuation could therefore issue the earlier Play with a fresh shared generation
and override the user's newer action.

Both disk-check continuations now retain and compare the shared playback
generation before returning to playback on the main thread. A changed generation
rejects the old result before either the direct word-audio fallback or a reciter
service command can start. A new explicit Play still starts normally.

Explicit notification and MediaSession Stop advance that same shared cancellation
generation. Natural completion and decoder error cleanup retain their local
ownership boundary, so finishing an earlier clip does not cancel a legitimate new
request that is still checking its cache. An already-destroyed service cannot
cancel a newer owner's request through a stale Stop callback.

The first executed regression used a real playing service, two live Activities,
saved local recitation, and a blocked status worker. On published revision
`cb95687a2ceb6bff57c3d28e4f71470450d2875c`, releasing the older cache check after the
second window's Mic had paused playback produced an unwanted `recitation.play`
Intent. This failure occurred at the intended stale-Play assertion, after the
playing/paused setup was verified. Initial fixture setup failures are excluded
from that proof. The accompanying pull request records the final expanded tests
and the restarted endurance runs on the completed revision.

### Give explicit local word playback the same microphone handoff

The offline ayah fallback and explicit isolated-word Replay bypass the reciter
service. They previously stopped only the initiating Activity's microphone, so
another live Activity could retain an enabled microphone while the local word
decoder started.

Both explicit actions now use the existing application-wide playback handoff
before starting local word audio. That revokes microphone and retained preview
intent in all registered Activities and retains the established cancellation
boundary. Automatic word inspection does not dispatch an explicit handoff.

Two actual Activity regressions verify the complete local-playback path: verified
original word clips, no saved target reciter, the actual MediaPlayer playing, and
the other window's microphone off. Both reached the ownership assertion and
failed against the captured pre-fix runtime, then passed after the correction.

## Keep every live screen current

MainActivity instances previously overwrote single application callback slots for
download progress, recitation state and Hadith readiness. Closing a newer window
cleared the callback without restoring the older live window. This could leave
its circular download indicator, Pause/Resume controls, player transport or
pending Hadith results stale.

Each live Activity now owns independent passive observers and removes only its
own registrations. Dispatch remains on the main thread and uses a snapshot so
callbacks can remove registrations safely. Existing operation-notification
coalescing is retained. The separate explicit playback handoff registry is
unchanged.

Actual Activity regressions open two live windows, advance progress in both,
close one and verify the other's paused/resumable state and transport. A Hadith
readiness regression also verifies that two different pending reference searches
refresh independently with their exact original queries and source coordinates.

## Integrate the concurrent main update

While this follow-up's checks were running, PR 228 advanced main to
`1e9ca63c6e1f0b7bffebc10d7dccb9fb3f3c546f`. The integration preserves that update's
optional soft-voice input, cross-ayah following, shared search planning, measured
transfer progress and reader controls together with the fixes described above.
All tests from both branches are retained. Source text and protected historical
evidence remain unchanged.

The combined voice review identified an endpoint-order problem in the optional
input path. `onEndOfSpeech` correctly closes the capture pipe while waiting for
the final provider callback. However, checking only whether that pipe was still
open lost the fact that the pending request had used optional input. A subsequent
client/audio/busy error could therefore use generic provider recovery and lose
the request's bias hints. Repeated immediate empty endpoints could also miss the
intended fallback to standard input.

The controller now retains that request fact until the request finishes or a new
request begins. Closing audio promptly is independent from remembering how its
pending recognition request was configured. Late callbacks from an already closed
input instance cannot restart capture or discard an awaited final result. The
existing provider choice, offline-only consent, hints and retry limits remain.

Two focused regressions failed at their intended assertions on the minimally
merged implementation and passed after this correction. Two additional controls
cover late closed-input callbacks and live mute during boosted capture, including
teardown, rejected stale provider/input callbacks and the required fresh user tap.
The complete 57-method controller suite also passes. The earlier complete hour
and half-hour runs remain explicitly attached to their earlier `0b885fa` source;
the pull request records separate validation of the final integrated revision.

### Preserve the subsequent main update

PR 229 then advanced main to
`ae23a746445f87b4e70206dc4e3e3196e89cddda` while that integrated revision's
verification was running. A separate working tree keeps the running revision
and its evidence immutable while combining this update. The merge retains its
multi-ayah matching, spoken reference parsing, request-time source hints,
soft-input recovery and deferred search parsing. Its bounded HTTP range
follow-ups coexist with the cancellation, byte validation, verified-staging
preservation and measured progress fixes above. Existing and incoming regression
methods are retained together.

Earlier timed runs remain attributed to their exact original commits. The pull
request records the separately verified final integration and required CI
results; results from an earlier tree are not relabelled as the final tree.

## Verification paths

The targeted changes are exercised by the existing CI families:

- `VoiceRecoveryTest`, `VoiceLegacyCompatibilityTest`, `VoiceDispatchTest`,
  `VoiceSoakTest` and the existing voice/reader lifecycle suites.
- `DownloadLifecycleTest`, `DownloadUiTest`, `AudioLifecycleTest` and
  `TranslationSpeechTest`.
- Core `SearchIndexChecks` and `SearchIntentChecks`, the production federated
  search/Hadith runtime checks, `SmartSearchUiTest` and `SearchSoakTest`.
- The complete offline source-identity checks, Android resource/Java compilation,
  Android packaging/lint, reader verification and unchanged historical gates.

The core and actual-pack checks use the checked-in sources and deterministic local
builders. Native tests run the real app classes under Robolectric's API 35 runtime,
plus a separate actual API 33 framework for legacy speech compatibility. Network
and speech/media callbacks are controlled at their platform boundaries.

Long endurance tests use elapsed wall time, repeat real Activity operations,
check stale callback rejection and source identities, and retain heap/thread
telemetry. Their existing duration and resource assertions remain intact. The
final pull request reports actual completion and any failed attempts separately.

No Quran, Hadith, Hindi edition, archived translation, source-vault or sealed
historical reader fixture is changed. Downloads still survive Activity recreation
and retain usable partial files; this work does not add a persistent background
download service. Physical-device acoustics, speech service support, battery and
frame times require device measurements.
