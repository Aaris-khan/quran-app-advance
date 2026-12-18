# Urdu audio maintenance

The files under this directory are maintenance tools. A normal app build uses the committed catalog and performs no network requests. The reader never fetches audio from the Archive or from the alignment model provider.

## Rebuild the index

Use Python 3.12+, NumPy, RapidFuzz, FFmpeg and ONNX Runtime. Keep all working files outside the app. The GitHub Actions jobs are manual, so an app push cannot republish the audio.

1. Run `python3 tools/urdu_audio/mirror.py /tmp/urdu/source`. This verifies each original against the Archive size and SHA-1. Compare the resulting SHA256SUMS with the release. A recording change requires a fresh snapshot and release tag.
2. Run **Align Urdu translation recordings**. Its 16 balanced jobs verify the source bytes, then extract time-coded MMS labels and energy levels. Unzip all result archives into `/tmp/urdu/emissions`. For a local rerun, use the model and SHA-256 in the workflow and run `python3 tools/urdu_audio/recognize.py --model align.onnx --source /tmp/urdu/source --output /tmp/urdu/emissions 1 9 67`. The model and its emissions are build-time tools only.
3. Run `python3 tools/urdu_audio/align.py --emissions /tmp/urdu/emissions --output /tmp/urdu/aligned 1 9 67`. Check the beginning and end of each pilot. Omit the three numbers for all Surahs, or supply a list to rerun a batch.
4. Check the Urdu reference against the heard labels on both sides of each suspect transition. Where necessary, record the start of the next spoken ayah as integer milliseconds under its Surah and ayah key in `review.json`. A single shared boundary avoids overlap. A nonzero first boundary identifies the separate opening before ayah 1. Fatiha and Tawbah both start at zero.
5. Run `python3 tools/urdu_audio/catalog.py --source /tmp/urdu/source --aligned /tmp/urdu/aligned --work /tmp/urdu/adts --samples /tmp/urdu/samples`. Inspect `review-flags.json`, which reports Surah, ayah, words per second, approximate phonetic match, token shift and pause score. The samples cover the first, middle and last ayahs. Rebuild after reviewing corrections.
6. Run `python3 tools/check_offline_contract.py`. Run the live-preview JUnit classes AudioLifecycleTest, DownloadLifecycleTest and DownloadUiTest with `-Daaris.urduFatiha=/tmp/urdu/source/1.m4a` to include the real-file tests. Run Android packaging with `./gradlew :app:assembleDebug`.

## How timing works

MMS emits one distribution every 20 ms. The aligner collapses CTC peaks, matches the normalized Urdu transcript in order using edit distance, and refines adjacent boundaries jointly using local phonetic similarity and measured pauses. This tolerates some spoken substitutions. Automatic alignment can leave timing errors, especially when the narrator joins adjacent verses. The Android index stores one pair of time and byte offsets per boundary, plus an exclusive final boundary. All starts are rounded to complete AAC frames (1024 samples at 44.1 kHz).

The local recording is a single ADTS stream for each Surah. It is validated against a separate FFmpeg-generated SHA-256. Android opens a bounded descriptor for individual translations and one continuous range for translation-only playback through the end of the Surah. Only that continuous range needs a position observer. No timer can advance a mixed-mode track past its byte limit. Changing any source or cue requires an updated catalog in the app.

## First recording release

The [import](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50227794273)
and [speech extraction](https://github.com/sundamunda299-rok/quran-app-advance/actions/runs/50228025755)
cover all 114 original files (1,041,378,386 bytes). The on-device AAC copies total
1,048,853,268 bytes. Their hashes match the outputs of FFmpeg stream copy. All 6,236
bounded clips decoded independently at 44.1 kHz and their lengths matched the indexed
intervals within 1.1 ms. This checks packet integrity and duration.

The first pass flagged 176 ayahs for inspection. Some groups overlap. There were
90 transitions without a clear detected pause, 69 low phonetic scores, 9 larger
alignment shifts and 17 slow readings of isolated letters. Those diagnostics refer
to the automatic path, so they remain visible after a boundary adjustment.
The 65 start-time overrides in [review.json](review.json) reflect closer inspection of
speech labels and energy around the cuts. They include 2:144, 2:268, 42:2 and 112:2.
The recording sometimes paraphrases the reference. Joined phrases can still sound
abrupt. The full corpus has not been independently reviewed by ear.
