# Checking recitation and passage search

## What changed

* On compatible Android 13 and later devices, the microphone automatically
  adapts to a quieter room during a session. The 16 kHz filter processes one
  20 ms frame at a time. It keeps the existing gain ceiling and peak limiter.
* The reader reserves space for a complete line ahead of the highlighted
  word when it fits. A primary ending can reveal the next card or turn a
  page before the next speech callback. The speech cursor stays on the
  last accepted word until the reader recognizes more of the passage.
* When the first fragment contains only the last few words, the reader
  highlights them and waits for the provider to confirm the ending. The
  confirmation keeps its place ahead of the next partial while the reader
  finishes matching. A correction can cancel it.
* On short landscape screens the controls share the header with the
  surah name. When the app goes into the background, the last visible
  matched word takes priority over an older queued save. A manual scroll
  still gives the reader control of the saved position.
* If a speech provider repeats the old ending as a competing transcript,
  the reader can use two new words when they identify a unique adjacent
  opening in the local window. A competing passage or an uncertain negative
  can still hold the marker.
* With the search index ready, a unique Arabic passage or a possible
  pronunciation match can appear while the other results are ranked.
  Each result retains the query. Sound-based matches have zero literal
  evidence words and cannot move the live reading marker.

## Reproduce the checks

Build the content as described in the [README](../README.md#offline-checks).
Use JDK 21. Set `JARS` to the directory containing the files pinned in
[`dependencies.json`](../tools/host-search/dependencies.json).

```sh
python3 tools/check.py --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
python3 tools/replay_recitation.py --dependencies "$JARS" --corpus
python3 tools/check_federated_search.py --dependencies "$JARS"
python3 tools/check_federated_search.py --dependencies "$JARS" --challenge
python3 tools/check_federated_search.py --dependencies "$JARS" --holdout
python3 tools/live_preview.py --check-search --check-layout --check-lifecycle --check-voice-recovery
```

### Reading transitions

The second pass of `--corpus` sends every growing prefix, one word per
update, with a final at each ayah boundary. It checks every accepted word
against the original source and rejects an early or missing ending. The
77,881 updates produced 71,460 matching positions and 6,421 holds, with
all 6,236 endings confirmed. A hold means the marker waits for more words.
These inputs are clean text. They do not measure microphone accuracy.

Three further passes break each surah into speech segments independently
of ayah boundaries. The 49-word case crosses the 48-token display window.
The 10-word case supplies a stale alternative from the previous segment.
All three passes check every accepted position against the source.

| Words per segment | Words per update | Updates | Holds | Wrong positions | Endings at update boundaries |
| ---: | ---: | ---: | ---: | ---: | ---: |
| 49 | 1 | 77,881 | 6,421 | 0 | 6,236 |
| 10 | 1 | 77,881 | 7,266 | 0 | 6,236 |
| 15 | 3 | 25,996 | 15 | 0 | 2,085 |

A three-word update can pass an ayah boundary and land in the next ayah.
Only updates that end exactly on the last word count in the final column.
The reader can extend a proven position across a clipped display window
while the primary transcript grows unchanged. An edit to the earlier
words breaks that chain, even if those words have left the window.

The challenge sends a final transcript from one ayah followed by a partial
from the next one. Mode 3 supplies two new words plus the last three words
of the old ayah as another hypothesis. Run the same diagnostic harness
against the old and new production classes to compare them.

| Mode 3 after the previous position was confirmed | Base `374d8245` | Updated |
| --- | ---: | ---: |
| Confirmed starting positions | 5,488 | 5,488 |
| Correct next word position | 316 | 4,946 |
| Wrong position or rewind | 8 | 0 |
| Held for more evidence | 5,164 | 542 |

In mode 2 the provider drops the last word, then sends three fresh words
and a stale alternative. Both versions recover 4,716 of 5,111 confirmed
starts with zero wrong positions. The clean transcript replay tests
23,285 callbacks and reaches all 6,236 final positions. These are
transcript tests. They cannot measure the time a phone takes to hear speech.

### Sound and search

`VoiceGainChecks.afterPause` exercises noisy rooms, a loud phrase and
quiet synthetic speech on the same request. It separately checks hiss,
mains hum and clicks. In its breathy onset case, the first 20 ms exceeded
twice the input RMS in 101 of 120 trials, compared with 1 of 120 on
`374d8245`. The lower-frequency case changed from 2 to 99. None of the
120 hiss, hum or click trials in each control group crossed that threshold.
The extra boost re-arms only after louder audio or an established noise
profile. `steadyQuietReading` compares the same next consonant after
140 ms and 360 ms breaths to catch sudden jumps in a quiet passage.
Passing the gain threshold measures signal amplitude.
Actual recognition also depends on the device and its speech provider.

For a separate replay with recorded speech, use the [audio inputs and model
settings](VOICE_STREAM_SEARCH_2026_12_16.md#inputs-and-reproduction) and run
`python3 tools/check_federated_search.py --dependencies "$JARS" --recordings "$CLIPS" --whisper "$MODEL"`.
This compares search results after an independent recognizer transcribes
whole Surahs. A word heard near a boundary can be assigned to either clip
by its timestamp. The recognizer and recordings are test inputs only.

`SmartQuranRuntimeChecks.passagePreviews` compares the early preview
with the final ranking for six Roman, Devanagari and mixed-script queries.
It also checks incomplete endings, reversed ayahs and a missing negative.
The broader challenge and holdout measure top results independently.
Repeated text may belong to several ayahs. A unique page cannot always be
inferred from those words alone.

## Phone checks

1. Tap the microphone on Search. Dismiss the language list and verify
   the microphone stays off. Reopen the list and select Hindi or Urdu.
   Handle the Android permission request if needed. Confirm the selected
   language starts immediately with a supported local model. Stop, reopen
   the list and tap the checked language to start again. Open a Surah with
   the mic running and read aloud.
   Try a low voice after a loud phrase and a pause. Repeat with a fan.
   Check the recognized words and tap the same mic to end capture. Repeat
   with a service that rejects external audio to check automatic fallback.
   On a fresh install without offline speech, choose **Keep offline** if
   offered. Check that the phone service stays off, including on the next tap.
2. Open 2:282 with a translation. Tap the mic and choose Arabic. Read the
   final lines and pause after the last word. Check that the actual 2:283
   card appears above the mic while the counter still shows 2:282. Continue
   reading and verify that the highlight follows the new words. Repeat with
   a larger font and a narrower viewport. Try 2:24 into 2:25 across pages.
3. Speed up, pause, scroll manually and resume. Watch for a jump on the
   first word after a long translation. At the end of 114 there is no
   next Surah to preview.
4. Search for `कुल हुवल्लाह अहद अल्लाहुस समद`. Verify the possible match
   for 112:1–2. Edit the query while results load. Only a current card
   should be able to open an ayah.
