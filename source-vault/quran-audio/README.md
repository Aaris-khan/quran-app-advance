# Offline Quran audio

The reader and recall cards open complete, human-recorded Muallim clips from the
installed app. Linked word groups play members in order. The four joined pairs can be
played from either word. Playing the two members together plays the source recording once.

## Inputs

The revision of `zaibihassan/Quranic-Word-By-Word-Audio-Data` is
`9796e08caae700f44266255da320adf6e5ab4114`. The original 114 AQP containers
provide 77,326 word positions. [The supplemental map](muallim-extra.json) supplies the other
107 positions across nine ayahs from 103 recordings in that same revision. Each list of
positions is a one-based lookup into a list of pinned SHA-256 hashes, in source order.
The paired positions occur in 2:181, 8:6, 13:37 and 37:130. Opening Bismillah tokens
outside the numbered verses use the four recordings for 1:1.

## Packaging

`tools/opus/pack.py` builds one data file and one index each for Alafasy, Urdu and words.
It reads original streams in coordinate order, reusing offsets only for equivalent isolated words.
For Ogg comparisons SHA-256 includes the original audio packets, granule positions, headers
and tags. Only stream serial numbers and dependent page checksums are ignored.
Word spellings are never used as deduplication keys. Already smaller source Opus streams
stay intact. Other streams are encoded as mono Opus at a 20 kbps constrained VBR target.

Every `.vix` starts with eight bytes `AAROP01\n`, a count and the byte size of the accompanying
`.ogg`. The count and size are big-endian 32-bit unsigned integers. Each sorted record
contains three integers of the same type. These are the key `(surah << 20) | (ayah << 10) | word`,
the byte offset and the byte length. Word zero addresses the whole ayah.
Android opens the uncompressed asset, adds its APK start offset, and gives MediaPlayer
a bounded stream. This avoids extracting hundreds of MB to private storage.

Whole-ayah ranges must be contiguous, in Quran order, and cover the entire data file.
The player rejects repeated, skipped or swapped ranges even if they fit in the file.
To exercise Android asset offsets in the host tests, run AudioLifecycleTest with
`-Daaris.opusApk=/absolute/path/to/packaged.apk` on an APK containing the voice assets.

Use libopus for both decoding and encoding isolated word sources. With FFmpeg's
native decoder several short bursts became part of the re-encoded streams.
After packaging, run `python3 tools/opus/check_words.py` with the same cache and
output paths as the packer. It compares 10 ms RMS levels with the original AQP
clips at known problem positions, including a reused pronunciation. In the
original offline preview these probes gained over 0.20 of full scale in at
least one window. The regression limit is 0.15 to allow for lossy encoding.
This targeted check does not assess pronunciation or translation accuracy.

## AQP v1 source format

Container contract:

```
magic      "AARISQW1\n"
uint32be   index byte length
index      UTF-8 TSV: ayah<TAB>position<TAB>payload_offset<TAB>length
payload    complete source .opus files concatenated in Quran coordinate order
```

The per-Surah SHA-256 and exact byte size live in the generated
`app/src/main/assets/quran-audio-word-catalog.json`. That catalog is tiny metadata and may be
inside the APK. The `.aqp` binaries themselves are never APK assets.

The original AQP format remains available to earlier clients. The source exporter is
`tools/build_word_audio_surah_packs.py`. It binds the upstream audio to semantic word identity.
Do not add source archives, raw tracks or generated audio to versioned assets.

## Source / rights note

The upstream dataset metadata declares Apache-2.0. Aaris currently treats this as a
non-commercial preview pending an independent recording-rights review before commercial
distribution.
