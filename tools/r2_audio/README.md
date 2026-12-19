# Aaris Quran audio on R2

The app keeps GitHub Releases as its active origin until a complete public readback passes. The current snapshot includes 578 objects and 7,361,282,540 bytes across five releases. Each object key is the existing release tag followed by a slash and the original filename.

| Content | Objects | Android check |
| --- | ---: | --- |
| Three Arabic reciters | 342 ZIPs | 18,708 MP3 ranges and SHA-256 values in the APK indexes |
| Urdu translation | 114 M4As | Source length and digest, AAC rewrap, cues and reviewed endings |
| Muallim | 114 AQP files | 77,326 complete word recordings |
| Release metadata | 8 | Three indexes, four checksum lists and the historic word catalog |

The original word release catalog still refers to a previous GitHub owner. It is preserved for provenance. Android uses its own checked-in catalog. Keep the release keys and original bytes stable, including ZIP headers. Existing downloads, bookmarks and playback boundaries are independent of the host.

## Build and test

Use Python 3.11+ from the repository root. The bundle step fetches three small checksum lists and verifies each against the source lock. The final map of all sizes and hashes must match the independently pinned release snapshot. No Android build runs these tools.

```sh
python3 tools/check_offline_contract.py
python3 tools/r2_audio/mirror.py bundle
```

For a full offline rehearsal, set `AUDIO_DIR` to a local directory of original release files organized as `tag/filename`. Keep it outside the APK and source tree. These commands use local R2 storage and a simulated GitHub response. The test deletes only its own temporary emulator fixtures.

```sh
python3 tools/r2_audio/mirror.py audit --directory "$AUDIO_DIR"
python3 tools/r2_audio/mirror.py bundle --directory "$AUDIO_DIR"
npm install --prefix build/r2-test --no-audit --no-fund miniflare@4.20260730.0
NODE_PATH="$PWD/build/r2-test/node_modules" node tools/r2_audio/test.cjs "$AUDIO_DIR"
```

Run the API 35 download and playback tests with the repository's native preview. Pass `-Daaris.audioReleases=$AUDIO_DIR` and `-Daaris.urduFatiha=$AUDIO_DIR/quran-urdu-2-20220903-v1/1.m4a` to its test JVMs for the real word and Urdu files.

## Rollout after R2 activation

Cloudflare requires an [R2 subscription](https://developers.cloudflare.com/r2/get-started/). The [monthly Standard allowance](https://developers.cloudflare.com/r2/pricing/) is account-wide. The snapshot fits within 10 GB on an otherwise empty account. Overages are billable. Check existing storage, operations and the Workers plan before publishing. Do not change billing through this tool.

1. Use a dedicated private Standard bucket with managed public access disabled. Bind it as `AUDIO` to both ES module Workers. Use compatibility date 2026-12-19 or later after testing. Use a Workers Free account for the bounded request rate. Avoid other public access paths to the bucket. Check the rights and credits in [RECITATION.md](../../source-vault/quran-audio/RECITATION.md) before public distribution.
2. Deploy `build/r2-audio/importer.mjs` temporarily on a dedicated HTTPS host with a random 32-byte secret encoded as hex in the `IMPORT_TOKEN` secret binding. Keep it out of the app, logs and Git. Give the local command the same value via a private environment variable. Set `IMPORT_HOST` to that trusted root URL ending in a slash. Run `python3 tools/r2_audio/mirror.py sync --host "$IMPORT_HOST"`. Each authorized POST streams one pinned GitHub object into R2 with checksum enforcement. Reruns skip verified objects and stop on conflicts. Remove the importer and secret after the sync.
3. Deploy `build/r2-audio/reader.mjs` with just the bucket binding. Use a dedicated HTTPS custom domain for production. This read-only Worker serves the pinned paths, accepts bounded and open-ended ranges, and makes at most one bucket read per request. With the documented [Workers Free limit](https://developers.cloudflare.com/workers/platform/limits/) of 100,000 requests per day, the reader alone can make at most 3.1 million reads in 31 days. This does not cap other account usage.
4. Set `READ_HOST` to that reader root URL ending in a slash. Run `python3 tools/r2_audio/mirror.py verify --host "$READ_HOST" --enable`. It checks the full SHA-256, length, ETag and a separate byte range of every object without redirects. Only a complete pass writes the new root to `AudioMirror.java` in the local checkout. Review the diff, run the app tests and build a new version. Omit `--enable` for a read-only audit.

Android starts downloads only for user actions. If a mirror request fails, it retries against the canonical release and avoids the mirror for two minutes. A cancelled transfer stays cancelled. Returning the release root to an empty string restores GitHub-only delivery in the next build. Keep the original GitHub releases available for installed versions.
