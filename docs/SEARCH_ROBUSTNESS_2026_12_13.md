# Search robustness and responsive results

This change starts from accepted main `40bace454d92283641c467c8b2cae36eb8c535a5`.
It improves the existing offline search, result rendering and cancellation paths.
Original Quran text, Hadith records, translations, identifiers, attribution sources,
and historical content-review evidence are unchanged.

## Input and retrieval

- Search treats straight, curly, modifier-letter and full-width apostrophes
  consistently. In particular, variants of `don't` retain their negative meaning
  instead of matching positive-only evidence.
- Long pasted passages can use dots, commas, Arabic punctuation or Hindi danda
  between words without spaces. Window selection recognizes lexical boundaries,
  keeps adjacent negative context and retains bounded coverage across the passage.
- Unicode numeric footnote markers are excluded from textual retrieval. They do
  not become additional content words.
- Bounded spelling distance retains adjacent-transposition support. It uses a
  narrow dynamic-programming band and three reused rows instead of allocating a
  new full row for every character of every vocabulary candidate.
- Copied `H:` and `h:` Hadith identifiers use the parsed exact-ID path and retain
  reference evidence, instead of sending lowercase identifiers to fuzzy search.
- Complete Quran references can be surrounded by balanced brackets/quotes or
  followed by sentence punctuation, for example `(2:255)` and `Quran 2:255.`.
  The fallback accepts only an independently valid whole-input reference;
  decimals, signed values, ranges, dangling brackets and surrounding prose keep
  their existing strict handling.

These changes extend lexical retrieval. Results remain cited original records;
search does not invent scripture, translations or an unrestricted semantic answer.
Existing exact-reference validation, source boundaries, negation safeguards,
pagination and installed-content coverage remain in force.

## Database and memory work

Long-memory vocabulary attestation uses batches of at most 400 SQL parameters.
Every distinct anchor is still checked; batching avoids a separate round trip
for every word in a long paste. Cancellation is checked before batches and while
reading rows.

Completed fuzzy searches use a bounded least-recently-used cache. Three voice
hypotheses can retain their separate results while the user requests later pages.
The cache allows at most four queries, 4,800 hits and four million retained text
characters in total. These are cache-accounting bounds, not a claim about total
application heap. Larger searches still run and simply need not be retained.
A smaller candidate-budget search cannot replace a more complete cached search.

Interrupted Easy Hindi search-index extraction stops between surahs and rows.
The displayed Easy Hindi edition version comes from the successfully validated
installed manifest rather than a stale hardcoded version.

## Search result UI

Hadith preview selection and literal highlight construction run on a worker.
One immutable query plan is reused across matching cards on a page. The main
thread binds the prepared compact text while existing query-generation checks
reject stale results.

A witnessed phrase that exceeds the card's word/character budget now starts at
the actual source passage. Its visible highlight spans are clipped from that
same full-source witness, preserving Unicode boundaries and negative words.
The preview no longer falls back to the opening narration chain merely because
the full matching phrase is long. Contiguous matching uses linear KMP traversal
to avoid repeatedly comparing a long shared prefix.

Detached search editors and their old scope, clear and voice-language controls
cannot change the current search or discard its recognition alternatives.

Cold Quran index construction uses a dedicated lock instead of holding the
Application object's monitor throughout database reads and index preparation.
Activity resume can therefore retrieve pending PDF, export and restore results
while indexing continues. Concurrent index callers still share one successfully
published index, and an interrupted build does not publish a partial index.

## Regression coverage

New permanent checks cover:

- alternate apostrophe negation and Unicode footnotes;
- long punctuation-separated memories, supplementary characters and negative
  context at sampling boundaries;
- bounded distance against an independent full-matrix oracle, exhaustive short
  strings and deterministic mixed-script edits;
- stable pages for three interleaved hypotheses without full-record rereads;
- distant anchors across more than 1,000 distinct noise terms, bounded SQL
  batches and cancellation during a batch;
- uppercase/lowercase exact Hadith IDs and installed edition-version parity;
- decorated exact Quran references through both the parser and actual editor,
  plus malformed/prose inputs that must never become valid coordinates;
- canceled Easy Hindi indexing;
- a long witnessed phrase, repeated prefixes and original-source highlight spans;
- detached UI callbacks and continued operation of current controls;
- pending-result delivery during a deliberately blocked real cold index build,
  with concurrent callers receiving the same completed index instance.

The existing core, real-corpus, host SQLite, native UI, Android build/lint and
historical source-preservation gates remain enabled. The Hadith runtime runner
retains its original primary and storage-budget processes, then always runs the
additional paging/batching regressions in a separate process. Each process keeps
the original 90-second deadline and 256 MiB heap; the storage test retains its
32 MiB temporary-file bound. Verification entry points:

```sh
python3 tools/build_content.py
python3 tools/prepare_open_hadith_data.py --output /tmp/aaris-hadith-source
python3 tools/build_hadith.py --source /tmp/aaris-hadith-source
python3 tools/check.py
python3 tools/check_hadith.py
python3 tools/check_hadith_runtime.py --dependencies /path/to/verified-host-jars
python3 tools/check_federated_search.py --dependencies /path/to/verified-host-jars
python3 tools/live_preview.py --state-dir /tmp/aaris-native-search \
  --check-search --check-snippets --check-layout --check-input \
  --check-lifecycle --check-voice-recovery
```

The native runner uses the actual Android application under Robolectric API 35.
It does not establish physical-phone frame rate, keyboard-provider behavior,
microphone accuracy or battery performance. Exact execution results belong to
the pull request's CI checks and verification record.
