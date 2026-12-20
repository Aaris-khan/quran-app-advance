# Native app live preview

From the repository root:

```sh
python3 tools/live_preview.py --watch
```

Or run **Tasks: Run Task → Native app: live preview** in VS Code. Open the printed
noVNC URL through the Codespaces Ports panel and keep port **6080 private**.
The URL enables noVNC's documented automatic reconnect after 1.5 seconds when a
background browser tab loses its connection.
The runner reuses an existing display/viewer; otherwise it starts its own Xvfb,
x11vnc and websockify processes. Ctrl+C stops only children owned by this invocation.
It never searches for and kills processes by name or takes over an occupied port.
New desktops default to **520 × 1000** so the native phone fits beside the editor;
`--geometry 600x1000` changes that only when this invocation creates a display.

Prerequisites on Ubuntu (install explicitly once):

```sh
sudo apt-get install openjdk-21-jdk maven xvfb x11vnc novnc websockify openbox x11-xserver-utils
```

JDK **21 or newer with GUI libraries** is required for the observed Robolectric 4.18
interactive screenshot path; its `List.getFirst()` call fails on JDK 17 even
though a simple native Canvas smoke test can pass there. Java sources still
compile with `--release 17`. Use `--java-home` if the JDK is installed elsewhere.
The runner prints missing prerequisites and never silently installs system
packages or the Android SDK. Its pinned standalone AAPT2 comes from Google Maven;
the Apache/dependency NOTICE is preserved. Framework and test dependencies come
from official Maven repositories and stay outside production app dependencies.

The preview runs the actual current `QuranApp`, `MainActivity`, app/core Java,
compiled Android resources and packaged assets under API 35 native graphics.
It is an interactive host simulator, not an installed APK, emulator or phone.
Microphone/provider, background-service, GPU and real-device behavior need their
own validation. No substitute web UI is generated.

Edits settle for 600 ms before compilation. Every build gets a separate source
and class directory under ignored `build/live-preview`; deleting a source cannot
leave an old class in a new generation. The running preview is untouched while
compilation runs. A failed or superseded build leaves it open; the latest
successful build restarts the app. Transient navigation/listening state resets:
this is a native process restart, not hot reload. Runtime startup errors are
printed with the generation log, and the watcher remains available for the next
fix.
Changes to `tools/live_preview.py` itself require stopping and restarting the
watcher once; application, core, resource and Java preview-template edits are watched.

The preview's keyboard adapter preserves text produced by the host keyboard,
including `2:255`, capital letters, Hindi/Arabic and committed IME text. It uses
the focused Android editor's normal `InputConnection`; the application's input
filters and text listeners still run. Ctrl+A selects all. Ctrl+C/X copy or cut to
the host clipboard, and Ctrl+V pastes from it. Clipboard access happens only for
these explicit shortcuts. In noVNC, transfer browser clipboard text using its
Clipboard panel before pasting into the native editor; that panel sends on a
change/blur event, and successful browser-to-X11 transfer must be checked rather
than inferred from its textarea contents. Unicode clipboard requires negotiated
Extended Clipboard support. This adapter replaces
Robolectric 4.18's preview keyboard listener; it is never included in an APK.

On a newly created, PID-verified owned Xvfb, the runner frees rows used only by
XF86 media keys so x11vnc has room to map multilingual characters. It preserves
text, navigation and modifier mappings, records the original/preview maps, and
prints the available slot counts. It never changes an existing/shared display.
This addresses observed missing Arabic characters after Hindi input exhausted
the default Xvfb's small set of empty keycodes. The X keyboard map remains finite;
these slots are not a claim of unlimited distinct Unicode keyboard characters.
Restart the owned display with the current runner to apply this setup. x11vnc's
periodic recycling is not immediate, and its `clear_all` command only releases
pressed keys. Hidden noVNC keyboard textarea contents alone do not prove delivery.

Java-only edits reuse the immutable compiled resource package and generated R
source. Resource, manifest, configuration or packaged-asset changes invalidate
that cache; hundreds of MiB of assets are not copied/repacked on every Java save.
File polling uses path/size/nanosecond-mtime metadata. Touch a file or delete
`build/live-preview/cache/resources` if an external tool deliberately preserves
all those attributes while replacing content. Do that while the preview is stopped.
Generated scripture assets are built from the local source vault only if missing.
Content-authoring changes in the vault still require the normal content builder.

Dependencies use Maven's normal shared repository. Optional `--maven-settings`
and `--maven-repo` support an existing development proxy/cache without embedding
credentials. `--no-watch` runs one prepared generation. The complete log and
exact copied app/core Java hashes are retained in the current generation directory.

Focused watcher check (no display or Maven required):

```sh
python3 tools/test_live_preview.py
```

This check launches real child processes and verifies compilation failure,
superseded edits, recovery, debounce, cache invalidation and ownership-limited cleanup.

Native layout regressions (run with the watcher stopped; no display required):

```sh
python3 tools/live_preview.py --check-layout
```

The tests exercise cold opening, search and reader navigation, the inline
microphone, and playback at 320 and 360 dp including 200% text and RTL layout.
The Yusuf 12:4 case drives RecitationService with a controlled Android media
clock and checks both windows, including the pinned start action for 12:5.
The screenshots draw the reader and the bottom dialog with its own dim amount. They use native Canvas rendering with frame advancement and write PNG
snapshots into the printed generation directory. They do not simulate a speech
provider or validate microphone hardware.

Keyboard and microphone lifecycle checks can run separately or together:

```sh
python3 tools/live_preview.py --check-layout --check-input --check-lifecycle --check-voice-recovery --check-snippets --check-search --check-startup-state
```

The combined command runs layout, input, lifecycle, reader-follow, voice recovery,
dispatch, source/snippet, smart-search and startup-state checks. Individual flags run the selected
families. Each family runs in a fresh JVM so native resources and temporary source
pack copies do not accumulate across families. Complete per-family logs, a combined
summary, and the exact copied app/core Java hashes remain in the generation directory.
The input check sends AWT keyboard/IME events through the preview adapter to the
actual focused search field and verifies the normal app text listener, including
selection replacement after an IME composing span and unchanged ordinary IME revisions. Its
clipboard fixture is an isolated Java clipboard; real noVNC/browser clipboard
transfer needs the live check. Lifecycle checks use Robolectric's official speech
recognizer shadow to check configuration recreation, old-session cleanup,
explicit stop, permission/provider rechecks and search/follow transitions. They
do not claim physical microphone or recognition accuracy validation. Reader-follow
checks cover the accepted source anchor across rotation, manual navigation yielding,
and native line geometry for a long ayah without changing its text or line wrapping.
`--check-voice-recovery` runs both the controller recovery suite and actual Activity/source-worker
dispatch suite: long silence/speech, fixed deadlines, warm reuse, hints, rapid partials,
immediate heard text, manual navigation, Stop and retrying the same words after lookup timeout.
It also runs a small Android 13 compatibility suite against the actual API33 framework,
with a separate 384 MiB JVM and pinned framework dependencies downloaded only for this flag.
The check proves API34 speech-span classes are absent while ordinary results and controller
start/partial/final/Stop still work; it does not emulate a physical microphone.
They also cover service-health fallback within the existing provider choice,
latest-query restoration, completed-result provenance, query-bound source selections,
and retrieval through a previous provider alternative without rewriting the displayed primary.
Retained Hadith cards cannot change a newer query's PDF selection or undo a newer generation's selection.
Reader checks include successful accessibility, keyboard and mouse-wheel scrolling while follow is armed,
and the original one-word ayah body after its stored Bismillah, including a clean recognition alternative.
Snippet checks exercise source-preserving excerpts, combining/surrogate-safe
highlight spans, adjacent negation, and an actual archived Hadith card at normal
and large text sizes. The complete source remains available when opened.
They also run joined-word Quran/Hadith queries through the actual Activity and
search workers, verify unchanged input and source highlights, and reject the
observed positive-only results for a joined negative query.
An earlier reordered word group cannot replace the attested phrase in a repaired
match's excerpt, highlights or initial full-source scroll position.
An archived zero-width joiner stays inside its original highlighted word. A
canceled record request cannot carry its search highlight into another record.

`--check-startup-state` holds source-readiness delivery while the actual Activity
is recreated repeatedly. It checks that the saved search, source selections and
reader anchor survive the splash, that later saves use current UI state, and
that completed document-picker results and a deferred timer intent remain
current. Back exits the pending splash on its first press, and a late readiness
callback cannot reopen that Activity. These checks use the real source stores;
their readiness latch controls only completion order.

`--check-search` exercises exact references without a full-text index, incomplete
and out-of-range coordinates, independent Quran/Hadith completion, stale-result
rejection, Clear/Search controls, keyboard submission, and recoverable source or
translation failures. It also runs one paced scenario matrix through the actual
Activity and source stores: shuffled/distant words, Hindi topics, numeric and
spoken references, scope changes, source-preserving results, cancellations,
query-bound selections and reader round trips.

For an explicit longer endurance run:

```sh
python3 tools/live_preview.py --search-soak-seconds 10800
```

The duration uses monotonic real elapsed time, with repeated real query edits and
assertions throughout; simulated Android frame time is not counted as elapsed
wall time. The accepted range is 0–14400 seconds; 0 runs one complete matrix.
The log reports activity counts, bounded recent latency samples, heap and thread
observations every 30 seconds. These are host simulator diagnostics, not phone
latency, microphone recognition or battery measurements. Long endurance runs are
opt-in; CI runs the short complete matrix.

Live voice has a separate end-to-end provider-event matrix:

```sh
python3 tools/live_preview.py --voice-soak-seconds 0
python3 tools/live_preview.py --voice-soak-seconds 5400
```

The first command runs one complete matrix; the second exercises it for at least
90 minutes of real elapsed time. The range is 0–14400 seconds. The actual controller,
Activity and source workers receive partial/final callbacks from Robolectric's
official speech-provider shadow. Cases include split recitation, final correction,
explicit search/follow boundaries, quiet rearming, stale callbacks, manual Back,
background/resume, rotation and Stop. Source text, bounded dispatch, worker cleanup
and retained-memory assertions stay active throughout. Progress is logged every
30 seconds with bounded latency samples, counts, heap and threads. This is an
application endurance test using recognized text; it does not record a microphone
or measure acoustic/provider accuracy. All state can be placed outside the repo
with `--state-dir /tmp/aaris-voice-check`.

Primary documentation: [Robolectric Simulator](https://robolectric.org/simulator/),
[Robolectric 4.18 source archive](https://repo.maven.apache.org/maven2/org/robolectric/simulator/4.18/simulator-4.18-sources.jar),
[Android input connection](https://developer.android.com/reference/android/view/inputmethod/InputConnection),
[standalone AAPT2](https://developer.android.com/tools/aapt2),
[Codespaces port forwarding](https://docs.github.com/en/codespaces/developing-in-a-codespace/forwarding-ports-in-your-codespace),
[noVNC reconnect options](https://github.com/novnc/noVNC/blob/master/docs/EMBEDDING.md).
The [x11vnc key allocation implementation](https://github.com/LibVNC/x11vnc/blob/master/src/keyboard.c)
and [noVNC input/clipboard handlers](https://github.com/novnc/noVNC/blob/v1.4.0/app/ui.js)
document the separate transport behavior described above.
