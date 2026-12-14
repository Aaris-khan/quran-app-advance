# Search reference and source-boundary audit — 2026-12-14

This audit fixes source-identity errors in citation parsing and generated search
probes, protects canonical Urdu negation, and repairs highlighting of an
invisible joining control already present in an archived Hadith. It does not
change Quran, Hadith, translation, or gloss content.

## Correctness findings

### Malformed Hadith numbers could resolve to a different source

The general text normalizer removes punctuation and numeric footnotes. Applying
it before deciding whether a query was a citation produced incorrect lookups:

| Input | Previous interpretation |
| --- | --- |
| `Bukhari -1` | Hadith 1 |
| `Bukhari +556` | Hadith 556 |
| `Bukhari 1.2`, `1-2`, `1/2`, or `1,2` | Hadith 12 |
| `Bukhari ½` | Hadith 12 after compatibility normalization |
| `Bukhari [556]` | Browse the whole Bukhari collection |
| `2:3` with the Hadith-only filter | Hadith 23 |

`HadithQuery` now verifies the numeric part against a second shadow that folds
digits and compatibility characters while retaining numerical signs and
separators. A malformed citation has `invalidReference` set, cannot expose a
reference lookup or collection browse, and returns an empty Hadith search page
before any SQL statement runs. It preserves the original query and pagination
offset so a malformed input cannot advance a cursor.

Legitimate title spellings, bounded title typos, Arabic/Persian/Hindi digits,
spaced spoken digits, leading zeros, explicit edition suffixes, `no.`, title
hyphens, parentheses, and ordinary trailing sentence punctuation remain
supported. This guard does not interpret ranges or arithmetic as a new Hadith
number.

### Quran text windows could manufacture coordinate references

A long input such as `2 255 ` repeated 40 times was compacted to the useful
window `2 255`. The retrieval engine parsed that extracted window as a complete
Quran coordinate and marked Q:2:255 as an exact reference, despite the original
input being numeric prose. Some repetitions also changed the response intent
from long text to coordinate lookup.

Search queries and variants now carry whether they are eligible to express a
complete reference. Extracted windows and spacing repairs remain lexical
queries. That eligibility is also part of variant deduplication, so an explicit
independent formulation cannot lose its reference intent or gain a different
origin through a coincidentally identical text window. Complete original
coordinates, including deliberate independent formulations, retain their exact
reference path.

### Hadith recall probes could manufacture numbers or lose collection scope

The same problem occurred in production Hadith retrieval. Repeated numeric
memory such as `Bukhari 1 2 3 ...` produced the attested global probe `1 2 3`.
Recursively parsing it returned Bukhari 123 as an exact reference. An unscoped
query returned record 123 from multiple collections.

There was a related scope error. A long query explicitly naming `Sahih Muslim`,
`Muwatta Malik`, or `Musnad Ahmad` rebuilt its probes with the short identifiers
`muslim`, `malik`, or `ahmad`. The ordinary parser correctly treats those bare
names in prose as ambiguous, so reparsing a generated probe discarded the user's
explicit collection filter.

`HadithQuery.textProbe` now carries the parsed collection scope and complete
literal probe text into retrieval. It never infers a new reference, title, or
collection browse from an extracted passage. Generated and directly typed
queries have separate cache identities. A cached lexical `1 2 3` probe therefore
cannot replace a later deliberately typed Hadith 123 lookup. Candidate, source
payload, cache, and paging bounds remain in force.

### Identical probe display text could reuse a different scope and assertion

A follow-up review found that separating typed and generated queries was not
enough. An unscoped probe whose literal words begin with `bukhari` and a
Bukhari-scoped probe without that word have identical display text. A cache
key based only on that display text confused the two requests.

The actual-pack regression reproduced this with remembered Arabic wording:
after the global probe ran, the later Bukhari-scoped request reused 173 Bukhari
and 27 Muslim hits from its first 200 results, without another source read.
It also reused a six-word match assertion for a five-word query. The generated
probe key now contains the nullable collection identity, Sahih-group flag, and
full lexical text. Length-prefixing the collection prevents delimiter ambiguity.
The regression checks both collection and group scope, their distinct match
evidence, and interleaved later pages with zero repeated source-body reads.

### Urdu negation had a canonical spelling gap

Normalizing `نہیں` produces `نہيں`: Urdu heh with Arabic yeh. The protected
negation set included the original Urdu spelling and another heh form but
omitted this actual canonical token. The canonical form is now protected.
Regression checks cover literal Urdu evidence, absent-negation rejection,
request-word handling, and the supported direct comparison alias. The search
engine still requires its existing source evidence; this is not a new
cross-script semantic inference lane.

### An archived joining control broke phrase highlights

The unchanged source record `H:hadeethenc:official:4826` contains
`وَبِحَ\u200dمْدِكَ`, with an original zero-width joiner inside the word. Retrieval
removes the control in its search shadow, but `SourceText` treated the control
as a word boundary. A matching phrase could consequently lose its contiguous
highlight witness.

`SourceText` now keeps Unicode formatting controls within original token spans;
its existing `Arabic.safe` keys still remove them for matching. Original source
characters, combining marks, punctuation, and code-point coordinates remain
unchanged. Isolated controls cannot create source words. An actual-pack scan
found no formatting controls in the Quran source, and one within-word control
in the Hadith source. The native regression uses that actual Hadith record.

## Verification

All observed failure cases below were reproduced before their corresponding
fixes. No source database was edited to make a test pass.

| Verification | Result |
| --- | --- |
| Complete dependency-free `CoreChecks` after source-token fix | 52,669 assertions passed |
| `SearchIntentChecks`, including malformed lookup rejection and generated scope preservation | Passed |
| `SearchNoiseChecks`, including numeric long-window coordinates | 45,784 assertions passed |
| `NegationChecks`, including canonical Urdu forms | 101 assertions passed |
| `tools/check_hadith_runtime.py` on the actual immutable pack | Passed, including original 90-second process limits, 256-MiB heaps, and 32-MiB temporary-write checks |
| Additional actual-pack `HadithPagingRuntimeChecks`, rerun after the final probe-key fix | Passed at 256 MiB: malformed numbers issue zero SQL, generated numbers stay lexical, explicit references still work, Muslim/Malik/Ahmad scopes survive, same-display probes keep their own scope and assertion, interleaved paging and cancellation remain stable |
| `tools/check_federated_search.py` on actual Quran, Hadith and translation packs | Passed: 1,325 smart Quran checks, 35,256 original translation rows, and 138 field-boundary checks |
| Native Android source compilation for `HadithSnippetTest` | Passed |
| Native `HadithSnippetTest` execution | Passed: all 11 API 35 native cases, including original joining-control highlighting and request-bound reader highlights, in generation `1797220645364584295-8789a0e8`. The earlier interrupted attempt is not counted as a pass. |

The added native case is
`HadithSnippetTest.archivedJoinerKeepsOneSourceWordAndExactPhraseHighlights`.
It verifies four original source-word highlights, including one whole word
containing its archived joiner, and confirms the original database text remains
identical after previewing.

## Follow-up Activity ownership fixes

Hadith search highlights now travel with the exact asynchronous source request.
Previously a canceled request left a global pending query that the next unrelated
record consumed. The added cancellation test holds the browsing worker, cancels
source A, opens source B, then verifies that only a fresh request for A receives
A's original search highlight.

The Activity also retains its unconsumed startup UI state across repeated
recreation while content readiness is pending. Startup defaults no longer replace
an incoming search or the stored reader anchor. Once validated initialization
finishes, ordinary saves use the current UI. Pending export/permission state is
saved from current fields, and a consumed timer-opening intent survives a
recreation during the splash. `StartupStateTest`, exposed through
`--check-startup-state` and the standard UI CI command, covers these sequences.
Back during the splash now reaches Android on the first press, without consuming
an invisible reader transition; the added case also verifies that a late
readiness callback cannot initialize the Activity after the user leaves.
Native verification of these newly added cases is pending the coordinated run.

## Search production-source snapshot

The production files below include the final semantic probe-cache fix and are
ready for subsequent integration and soak validation. Earlier interrupted soak
attempts used the preceding cache-key snapshot and do not validate this one.
The SHA-256 of the sorted manifest, formatted as
`<sha256><two spaces><relative path><newline>`, is
`4143ec3cff4e534252cf211f1505205cbc74c4d366e885db61a0dea960df9dba`.

| File | SHA-256 |
| --- | --- |
| `app/src/main/java/com/aaris/quran/HadithStore.java` | `f76186d229e05fb191e816f49a0642febcc851a4d37fbed263bf016346aff0cf` |
| `core/src/main/java/com/aaris/quran/core/HadithQuery.java` | `fb4e23356b80a510be132776aa6d114d7b5e63abb996ee5f3e81703ef392556f` |
| `core/src/main/java/com/aaris/quran/core/SearchEngine.java` | `1ce03b343afc248d7a956529797b0dee339e1d8f720245bec49d6c0bd3e958ee` |
| `core/src/main/java/com/aaris/quran/core/SourceText.java` | `633c8f1eaaf50892bc5cb3178bcbfaac89d6ecfeb91aa7ad6240b15d299c7cf7` |
| `core/src/main/java/com/aaris/quran/core/TextMatch.java` | `099451e0b995138ee5ad7f3bcb5a7d15f0b5be2526567a64ef410ffa65c77f3e` |
