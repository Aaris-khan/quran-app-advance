# Preserving the Para 1 review during later runtime changes

The 10 December 2026 Para 1 review explicitly limited its content changes to
Al-Fatiha and Al-Baqarah 2:1–141. Its preservation gate also compared every app
and core Java file to the accepted parent. That recorded the runtime available
for the original review. Running that same inventory rule on a later authorized
voice and search upgrade would reject any new Java file, even when every source
verse, translation, font and reviewed word card remains unchanged.

The current standard checker therefore calls `tools/check_para1_preservation.py`.
The historical `verify.py`, `publication.json`, scope baseline, reading receipts,
fixtures and native receipts remain byte-for-byte unchanged. No original hash or
approval is updated to imply that the old reviewers examined the new runtime.

## Original 1.3.98 checks

The original successor checker performed these checks.

1. It requires the immutable merged publication
   `4a058cdf45e78a18c38c97396eeb0439a52830b3` to be an ancestor of the current
   checkout. It also requires the scope baseline's accepted parent to be an
   ancestor of that publication.
2. It checks the complete protected baseline inventory and the publication's
   Java inventory, modes, Git blobs and SHA-256 hashes against the original
   accepted parent and unchanged baseline. Every current historical review file
   must still match its published Git blob.
3. It checks the **current** protected scripture, fonts, translations and
   out-of-scope Hindi source/runtime/export inventory and bytes. Baqarah 2:142–286
   must still equal the original accepted source, expanded cards and runtime
   verses. Missing files, additions in protected families, changed hashes and
   redirected files fail the check.
4. In a temporary local archive, it runs the exact original verifier against
   its pinned publication and runtime. It then overlays the five current Para 1
   content inputs and runs the same verifier again. The current 148 ayahs,
   2,522 body words, independent semantic expectations, reading receipts,
   source/export parity and outside-scope assertions therefore remain mandatory.

The archive uses local Git objects, does not fetch anything and does not register
or alter a worktree. It is removed after the run. The result explicitly states
that the historical review does not approve current runtime code. Current Java
changes must pass the present core, Android and interaction checks separately.

Run the preservation gate with:

```bash
python3 tools/check_para1_preservation.py
```

Focused negative controls for inventory, content mutations, snapshot ancestry,
historical evidence and Baqarah boundaries are in
`tools/test_para1_preservation.py`.

## Edition 1.3.99

The [Juz 1–10 review](easy-hindi-reviews/juz-01-10-clarity-2026-12-13.md)
revises 1:7 and 2:97 within Para 1 and lists exactly which later ayahs changed.
The checker verifies the new record hash and each individual file hash. It
compares every source, runtime and export row in those files to the sealed copy
and rejects any additional or missing changes. It rechecks the Baqarah tail
against the accepted parent and validates the live pack against canonical Arabic.

The first replay still uses the complete historical publication. For the second
replay the temporary copy combines unchanged live rows with the historical
versions of the listed revisions. This keeps the previous expectations for the
146 unchanged Para 1 rows. Current edits receive separate automated checks.
No previous reading receipt or native result is extended to these edits.

## Edition 1.3.100

The [Juz 10–20 review](easy-hindi-reviews/juz-10-20-clarity-2026-12-13.md)
starts at 8:41 and ends at 29:45. Only surahs 8 and 9 overlap the previous
file inventory. For these six files the checker reads the intermediate rows
from commit `e3e3aff7404d70fdc631bb711a7df917e9187b1e`, checks the 1.3.99
hashes and exact changes, then compares the live files to that intermediate
edition. The remaining 1.3.100 files are checked against the original
publication. Neither edition changes the earlier review evidence.

## Edition 1.3.101

The [Juz 20–30 review](easy-hindi-reviews/juz-20-30-clarity-2026-12-13.md)
covers 27:56 through 114:6. The nine files for surahs 27–29 overlap the
1.3.100 inventory. The checker authenticates their intermediate rows at
`e96c19a8e527bb740a34b376c418209961ab1cd8` against the 1.3.100 record.
It checks the exact 1.3.101 changes against those rows and compares the
remaining revised files against the sealed publication. The older records
and the original Para 1 evidence remain unchanged.

## CI boundaries

The standard offline workflow retains the original Para 1 integration replay,
publication verifier, semantic controls, integration controls and native-runner
controls in a detached worktree of the pinned publication. Its original
accepted-parent worktree and all older historical replay preparation remain in
place. The separate historical matrix also starts its unchanged Para 1 replay
from that pinned publication. Full checkout history is available in these two
jobs so the ancestry assertions can be verified.

The current checkout rebuilds its own content, runs the successor preservation
gate and its 19 controls, and retains the current source parity,
validation, core, Android, native reader and packaging checks. Its actual
federated search host harness runs beside the Hadith runtime harness using the
same previously verified host JARs, inside the existing offline network
namespace. Action revisions, permissions and release signing remain unchanged.
