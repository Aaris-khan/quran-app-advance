# Microphone, search, downloads and operation lifecycle audit — 14 December 2026

This change starts from `c5022e802ffe2132a162576c413261e084faa3d2`. It fixes reproducible failures in microphone ownership, search intent, download recovery, device speech and ordinary backup round trips. The Quran, Hadith, translations, word alignment data and sealed historical review expectations are unchanged.

## User-visible behavior

### Microphone and playback

Starting or resuming microphone capture pauses this app's recitation with an idempotent command, stops word/device speech and revokes earlier asynchronous playback work. This includes an intent already dispatched to Android, a command waiting for content readiness, a decoder waiting for its prepared callback, and an old notification action. A fresh explicit playback action remains usable.

The same handoff runs when an enabled microphone returns from the background. Explicit in-app Listen, Replay and translation-preview actions stop capture first. Accepted notification and media-session playback actions also stop capture, including a microphone suspended in the background; their sequence prevents an older configuration-resume request from overriding the user's later playback action. Merely inspecting a word during following does not start an implicit pronunciation behind the microphone.

Recognition requests retain the provider, capability and hint state that actually produced them. Switching provider after a lifecycle pause invalidates the previous provider's capability knowledge. Optional-feature fallback uses the extras actually sent with the failed request. Background/foreground transitions preserve pending provider cooldowns.

Following uses a total evidence ordering, checks every competing passage before choosing an automatic move, and retains bounded adjacent negative context in the alignment window. A repeated passage cannot hide another equally supported candidate farther down the ranked list.

### Download progress and recovery

The reader operation banner and audio panel show a horizontal progress bar, transferred bytes and saved-item counts. The panel offers Pause, Resume or Retry for the retained request and disables repeated taps while pausing. Rotation does not transfer ownership away from the application worker, and the newly opened panel observes completion without relying on the original Activity's callback.

| Download type | Progress meaning |
| --- | --- |
| Isolated word audio, one Surah | Received bytes against the pinned catalog size |
| All isolated word audio | Installed plus received bytes against the pinned complete catalog size |
| Reciter audio | Completed ayahs plus the current ayah's fraction when its size is known |
| Reciter bytes | Explicitly labeled **Current ayah**; there is no invented total byte size for the batch |
| Unknown size | Indeterminate byte progress, or the known saved-ayah count |
| Verification and installation | Capped at 99% until validated completion |

Pausing disconnects an active HTTP connection and wakes a word-pack retry delay. Partial files are retained. Resume validates the complete `Content-Range`, including the actual response length when `Content-Length` is absent, and reciter resumes also carry the saved `If-Range` validator. Excess response bytes are rejected before writing and the malformed response is rolled back to its prior prefix, so a later retry cannot mistake it for a complete file. A replacement 200 response removes the old partial before storing a replacement validator, including when opening the response body fails. A network timeout produces a retryable failure rather than being mislabeled as a user pause.

Pinned word-pack hashes remain the installation authority. Reciter files retain decoder validation and a local SHA-256 digest for subsequent corruption detection; that digest is not an upstream authenticity signature. Completion-marker publication and worker cache reads share a per-Surah lock, preventing a simultaneous inventory scan from caching a missing marker and rejecting a valid completed download. Terminal state is published before releasing the download reservation. UI notifications are coalesced, and render-only completion and installed-word lookup reads do not wait behind disk-verification monitors.

Large-font audio controls stack where needed, and sheet titles can use two lines. The microphone dock stays above the measured download/status, paused-recitation and navigation controls, then releases that space when a footer disappears. Search keeps its lower-right microphone placement because its status area is near the header. Four native regressions cover 320/360 dp, 150%/200% text and RTL, including visible/removed footers and search navigation. Progress remains accessible through labels and state descriptions, and quiet reading keeps the operation banner hidden.

### Search and source evidence

Malformed numeric citations such as `Bukhari 1.2`, `Bukhari -1` and numeric footnotes cannot silently become another exact Hadith number or a collection browse. Generated long-query probes preserve the original lexical intent and collection filter; they cannot manufacture a Quran coordinate or Hadith number from extracted words/digits. Their cache identity includes the scope and complete lexical text, so identical display text cannot substitute another collection's results or a different highlight assertion. Urdu negative forms use the same canonical normalization as the retrieval path.

Source highlighting preserves invisible joining characters inside the exact archived source token. A canceled Hadith detail request owns its own highlight query, so a later unrelated record cannot inherit it. Startup state is retained through repeated recreation while the initial source stores are still opening.

The detailed search cases and fixed core-source fingerprints are recorded in [SEARCH_REFERENCE_BOUNDARIES_2026_12_14.md](SEARCH_REFERENCE_BOUNDARIES_2026_12_14.md). Recognition-policy and following cases are described in [VOICE_REQUEST_BOUNDARIES_2026_12_14.md](VOICE_REQUEST_BOUNDARIES_2026_12_14.md).

### Audio and backups

Word playback owns its descriptor and player before fallible setup and rejects errors from an older playlist player. Speech pauses on ducking/focus loss. Recitation preserves a valid resume intent through stacked transient focus interruptions, revokes it on explicit pause, and ignores a queued completion after the user pauses.

Device translation speech filters unavailable offline voices, owns audio focus, stops on a route change, and fences utterance and initialization callbacks. A disconnected engine is reset and recreated only after another explicit action. That retry also works in an already-open voice chooser.

Normal backups now accept the app's existing Fatiha-Hindi preference, bounded Hadith reading position and supported Arabic size up to 54. Restore cancellation clears the pending result. Rotation preserves an unconfirmed result, and dismissing an older prompt exposes a newer validated result instead of stranding it. Transactional restore, immutable-event conflict detection and newer-local-note precedence remain covered by the storage tests.

## Verification record

The final pull request records the exact published commit, completed suite counts, CI jobs, source fingerprints and elapsed-time evidence. Tests use actual application classes and source databases under the API 35 native Robolectric runtime; HTTP responses and Android media/recognition callbacks are controlled at their platform boundaries.

The additional test families are `DownloadLifecycleTest`, `DownloadUiTest`, `AudioLifecycleTest`, `TranslationSpeechTest`, `StorageLifecycleTest` and `StartupStateTest`, alongside expanded core, runtime search, Hadith snippets and voice-dispatch/recovery tests. The regular verification workflow runs these families. The existing search endurance harness exercises real Activity edits, scope changes, source identities, stale-result cancellation and reader returns using wall time.

Baseline comparisons reproduce the newly added microphone and audio/storage assertions against the original production classes. A process terminated by host memory pressure is recorded as an infrastructure failure and is rerun with controlled JVM concurrency and disk-backed temporary source copies.

### Existing reader fixture drift

[PR #220](https://github.com/sundamunda299-rok/quran-app-advance/pull/220) documents seven pre-existing failures in the separate historical `reader-taps` job after accepted Hindi wording changes at 6:164, 7:157, 8:22, 24:24 and 25:12. Its baseline and final runs executed 24 of 337 planned methods: 17 passed, seven failed, and 313 were not executed. This upgrade preserves the source wording, fixture expectations and test gates. The new PR compares its executed reader results with that baseline and reports the actual status separately from the search/voice/download suite.

### Practical limits

The checks establish application state, source identity, native UI behavior and Android packaging in the host runtime. Physical-phone microphone providers, acoustic quality, battery consumption and phone frame times require device measurements. Downloads continue through Activity recreation and retain partial files for subsequent requests; this change does not introduce a persistent background download service.
