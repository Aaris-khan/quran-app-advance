#!/usr/bin/env python3
"""Replay the sealed Para 1 review and preserve its content during later runtime work.

The 2026-12-10 review froze all app/core Java files as evidence of the runtime
that was reviewed then. A later authorized voice/search upgrade must not rewrite
that receipt or present new runtime code as already approved by the old review.
This successor therefore authenticates the immutable publication, replays its
unchanged verifier with its original Java snapshot, and separately checks current
content. Each later Hindi edition has separate file hashes and an exact ayah
delta against its predecessor. Edits cannot inherit earlier reading receipts.

No network, content generation, changed baselines, or modified historical files.
Current Java behavior belongs to the current core, Android and interaction tests.
"""
from __future__ import annotations

import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
import tempfile

if not __debug__:
    raise RuntimeError('Run preservation checks without Python -O; assertions are required.')

ROOT = Path(__file__).resolve().parents[1]
SNAPSHOT = '4a058cdf45e78a18c38c97396eeb0439a52830b3'
REVIEW = 'docs/easy-hindi-reviews/juz-01-word-review-2026-12-10'
REVISION = 'docs/easy-hindi-reviews/juz-01-10-clarity-2026-12-13.json'
REVISION_SHA256 = 'e24d70df130451c479653034d26bf6d1d5efe8f2c5c6bf5b3e9f18c8b728e1a4'
EDITION_99 = 'e3e3aff7404d70fdc631bb711a7df917e9187b1e'
REVISION_100 = 'docs/easy-hindi-reviews/juz-10-20-clarity-2026-12-13.json'
REVISION_100_SHA256 = '88b1f82eb292252891e59ab0544f23fccdba947cdd4e5146a6b2e0acc94b39f2'
EDITION_100 = 'e96c19a8e527bb740a34b376c418209961ab1cd8'
REVISION_101 = 'docs/easy-hindi-reviews/juz-20-30-clarity-2026-12-13.json'
REVISION_101_SHA256 = '2517ba090853d3376be1222e45386af7ea1f0bf86e7fa7bea29531d2ef5355b1'
BASELINE = REVIEW + '/scope-baseline.json'
VERIFIER = REVIEW + '/verify.py'
CONTENT_FAMILIES = (
    'app/src/main/assets/fonts', 'source-vault/tanzil', 'source-vault/translations',
    'source-vault/easy-hindi', 'app/src/main/assets/easy-hindi', 'data/easy-hindi',
)
# These are all current publication inputs read by the sealed Para 1 verifier
# outside its unchanged-file baseline. Every one must exist and be copied exactly.
CURRENT_PARA1 = (
    'source-vault/easy-hindi/surah-002.json',
    'app/src/main/assets/fatiha-hindi.json',
    'data/easy-hindi/001.json',
    'data/easy-hindi/002.json',
    'app/src/main/assets/easy-hindi/002.json',
)
VERIFIER_IMPORTS = (
    'tools/validate_easy_hindi.py', 'tools/easy_hindi_notes.py',
    'tools/easy_hindi_clauses.py', 'tools/build_easy_hindi.py',
)


def git(root, *args):
    return subprocess.check_output(['git', *args], cwd=root)


def digest(value):
    return hashlib.sha256(json.dumps(value, ensure_ascii=False, sort_keys=True,
                                    separators=(',', ':')).encode()).hexdigest()


def runtime_path(path):
    return path.startswith(('app/src/main/java/', 'core/src/main/java/')) and path.endswith('.java')


def protected_path(path):
    if runtime_path(path):
        return True
    if path.startswith(('app/src/main/assets/fonts/', 'source-vault/tanzil/',
                        'source-vault/translations/')):
        return True
    match = re.fullmatch(
        r'(?:source-vault/easy-hindi/surah-|app/src/main/assets/easy-hindi/|data/easy-hindi/)(\d{3})\.json', path)
    return bool(match and 3 <= int(match[1]) <= 114)


def tree(root, revision):
    result = {}
    for entry in git(root, 'ls-tree', '-r', '-z', revision).split(b'\0'):
        if not entry:
            continue
        metadata, raw_path = entry.split(b'\t', 1)
        mode, kind, oid = metadata.decode().split()
        result[raw_path.decode()] = (mode, kind, oid)
    return result


def blob_id(content):
    return hashlib.sha1(b'blob ' + str(len(content)).encode() + b'\0' + content).hexdigest()


def safe_bytes(root, path):
    relative = PurePosixPath(path)
    assert path and not relative.is_absolute() and '..' not in relative.parts, ('unsafe path', path)
    assert relative.as_posix() == path, ('noncanonical path', path)
    target = Path(root)
    for part in relative.parts:
        target = target / part
        assert not target.is_symlink(), (path, 'protected symlink')
    assert target.is_file(), (path, 'missing regular file')
    return target.read_bytes()


def require_ancestor(root, earlier, later, label):
    result = subprocess.run(['git', 'merge-base', '--is-ancestor', earlier, later],
                            cwd=root, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert result.returncode == 0, label


def authenticate_history(root):
    assert re.fullmatch(r'[0-9a-f]{40}', SNAPSHOT), 'full historical snapshot required'
    assert git(root, 'cat-file', '-t', SNAPSHOT).strip() == b'commit', 'historical snapshot is not a commit'
    require_ancestor(root, SNAPSHOT, 'HEAD', 'historical snapshot must be an ancestor of HEAD')
    snapshot = tree(root, SNAPSHOT)
    assert BASELINE in snapshot and VERIFIER in snapshot, 'historical review is incomplete'
    baseline_bytes = git(root, 'show', SNAPSHOT + ':' + BASELINE)
    baseline = json.loads(baseline_bytes)
    assert baseline['allowedContentScope'] == ['1:1–1:7', '2:1–2:141'], 'historical content scope changed'
    parent = baseline['acceptedParent']
    assert isinstance(parent, str) and re.fullmatch(r'[0-9a-f]{40}', parent), 'full accepted parent required'
    assert git(root, 'cat-file', '-t', parent).strip() == b'commit', 'accepted parent is not a commit'
    require_ancestor(root, parent, SNAPSHOT, 'accepted parent must be an ancestor of the review snapshot')
    protected = {path: item for path, item in tree(root, parent).items() if protected_path(path)}
    assert protected and set(baseline['unchangedFiles']) == set(protected), 'protected baseline inventory'
    for path, (mode, kind, _) in protected.items():
        assert kind == 'blob' and mode in ('100644', '100755'), (path, 'regular protected file')
    old_runtime = {path: item for path, item in protected.items() if runtime_path(path)}
    reviewed_runtime = {path: item for path, item in snapshot.items() if runtime_path(path)}
    assert old_runtime and set(reviewed_runtime) == set(old_runtime), 'historical runtime inventory'
    assert reviewed_runtime == old_runtime, 'historical runtime modes and blobs'

    # Preserve every archived reading, fixture, original verifier, native receipt and
    # publication seal. This is not a reseal or a new approval of runtime changes.
    for path, (mode, kind, oid) in snapshot.items():
        if path.startswith(REVIEW + '/'):
            assert kind == 'blob' and mode in ('100644', '100755'), (path, 'regular review evidence')
            assert blob_id(safe_bytes(root, path)) == oid, (path, 'historical review evidence changed')
    return baseline, protected, snapshot


def changed_ayahs(before, after, surah):
    """Compare the same rows in authored, compact runtime and expanded files."""
    if isinstance(before, dict):
        old, new = before.pop('verses'), after.pop('verses')
        assert before == after, (surah, 'runtime metadata changed')
        assert old.keys() == new.keys(), (surah, 'runtime coordinates changed')
        return sorted(int(k) for k in old if old[k] != new[k])
    refs = [f'{surah}:{i}' for i in range(1, len(before) + 1)]
    for rows in (before, after):
        assert [row['ref'] for row in rows] == refs, (surah, 'row coordinates changed')
    return [i for i, (a, b) in enumerate(zip(before, after), 1) if a != b]


def revision_record(root, path, expected):
    raw = safe_bytes(root, path)
    assert hashlib.sha256(raw).hexdigest() == expected, 'Hindi revision record changed'
    return json.loads(raw)


def check_edition(record, previous_bytes, current_bytes):
    """Check every changed row in each representation against the preceding edition."""
    checked = {}
    for surah, numbers in record['changedAyahs'].items():
        name = f'{int(surah):03}.json'
        paths = [f'data/easy-hindi/{name}']
        if surah == '1':
            paths.append('app/src/main/assets/fatiha-hindi.json')
        else:
            paths.extend([f'source-vault/easy-hindi/surah-{name}', f'app/src/main/assets/easy-hindi/{name}'])
        for path in paths:
            current = current_bytes(path)
            assert hashlib.sha256(current).hexdigest() == record['sha256'][path], (path, 'revision hash')
            previous = previous_bytes(path)
            assert changed_ayahs(json.loads(previous), json.loads(current), surah) == numbers, (path, 'revision scope')
            checked[path] = numbers
    assert set(checked) == set(record['sha256']), 'revision inventory'
    return checked


def check_revision(root, publication):
    from validate_easy_hindi import check_runtime_pack
    first = revision_record(root, REVISION, REVISION_SHA256)
    changes = first['changedAyahs']
    assert set(changes) == {str(i) for i in range(1, 10)}, 'revision surahs'
    assert max(changes['9']) <= 92, 'revision exceeds Juz 10'
    assert changes['1'] == [7] and [i for i in changes['2'] if i <= 141] == [97], 'Para 1 revision'

    # Both editions edit surahs 8 and 9. Authenticate their intermediate bytes
    # against the first record, then use those same bytes as the second baseline.
    overlap = {}

    def edition_99(path):
        if path.endswith(('008.json', '009.json')):
            overlap[path] = git(root, 'show', EDITION_99 + ':' + path)
            return overlap[path]
        return safe_bytes(root, path)

    checked = check_edition(first, lambda p: safe_bytes(publication, p), edition_99)
    assert set(CURRENT_PARA1) <= set(checked), 'Para 1 revision inventory'
    require_ancestor(root, EDITION_99, 'HEAD', 'Hindi 1.3.99 must be an ancestor of HEAD')
    second = revision_record(root, REVISION_100, REVISION_100_SHA256)
    changes = second['changedAyahs']
    assert set(changes) == {str(i) for i in range(8, 30)}, 'Juz 10–20 revision surahs'
    assert min(changes['8']) >= 41 and max(changes['29']) <= 45, 'revision exceeds Juz 10–20'

    # Authenticate surahs 27–29 at 1.3.100 before checking the second
    # reading of Juz 20. Other surahs were last published in 1.3.98.
    require_ancestor(root, EDITION_100, 'HEAD', 'Hindi 1.3.100 must be an ancestor of HEAD')
    middle = {}

    def edition_100(path):
        if path.endswith(('027.json', '028.json', '029.json')):
            middle[path] = git(root, 'show', EDITION_100 + ':' + path)
            return middle[path]
        return safe_bytes(root, path)

    previous = check_edition(second, lambda p: overlap[p] if p in overlap else safe_bytes(publication, p),
                             edition_100)
    assert set(checked) & set(previous) == set(overlap) and len(overlap) == 6, 'Hindi revision overlap'
    latest = revision_record(root, REVISION_101, REVISION_101_SHA256)
    changes = latest['changedAyahs']
    assert all(27 <= int(s) <= 114 for s in changes) and min(changes['27']) >= 56, 'revision exceeds Juz 20–30'
    assert sum(map(len, changes.values())) == 226, 'Juz 20–30 revision count'
    current = check_edition(latest, lambda p: middle[p] if p in middle else safe_bytes(publication, p),
                            lambda p: safe_bytes(root, p))
    assert set(previous) & set(current) == set(middle) and len(middle) == 9, 'Juz 20 revision overlap'
    manifest = json.loads(safe_bytes(root, 'data/easy-hindi/manifest.json'))
    assert manifest['version'] == latest['edition'], 'unexpected Hindi edition'
    check_runtime_pack(root)
    return {**checked, **previous, **current}


def check_current_content(root, baseline, protected, revised=frozenset()):
    expected = {path: item for path, item in protected.items() if not runtime_path(path)}
    current = {str(path.relative_to(root)) for family in CONTENT_FAMILIES
               for path in (Path(root) / family).rglob('*')
               if path.is_file() and protected_path(str(path.relative_to(root)))}
    assert current == set(expected), 'protected current-content inventory'
    for path, (_, _, oid) in expected.items():
        if path in revised:
            # The complete file and its exact differences from the sealed copy
            # were checked across all revisions. No directory exemptions.
            continue
        content = safe_bytes(root, path)
        assert hashlib.sha256(content).hexdigest() == baseline['unchangedFiles'][path], (path, 'current content scope hash')
        assert blob_id(content) == oid, (path, 'accepted-parent content blob')
    parent = baseline['acceptedParent']
    def original(path):
        return json.loads(git(root, 'show', parent + ':' + path))
    for path, kind in [('source-vault/easy-hindi/surah-002.json', 'authored'),
                       ('data/easy-hindi/002.json', 'expanded'),
                       ('app/src/main/assets/easy-hindi/002.json', 'runtime')]:
        accepted = original(path)
        if kind == 'authored':
            assert digest(accepted[141:]) == baseline['baqarahOutsideScopeSha256'], 'outside-scope Baqarah digest'
        actual = changed_ayahs(accepted, json.loads(safe_bytes(root, path)), '2')
        allowed = revised[path] if path in revised else []
        assert [i for i in actual if i > 141] == [i for i in allowed if i > 141], 'outside-scope ' + kind + ' Baqarah'
    return len(expected)


def write_snapshot(root, destination, snapshot, baseline):
    wanted = {path: item for path, item in snapshot.items()
              if protected_path(path) or path.startswith(REVIEW + '/')
              or path in CURRENT_PARA1 or path in VERIFIER_IMPORTS}
    assert all(path in wanted for path in (*CURRENT_PARA1, *VERIFIER_IMPORTS)), 'incomplete replay inputs'
    process = subprocess.Popen(['git', 'cat-file', '--batch'], cwd=root,
                               stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    try:
        for path, (mode, kind, oid) in sorted(wanted.items()):
            assert kind == 'blob' and mode in ('100644', '100755'), (path, 'regular replay input')
            process.stdin.write(oid.encode() + b'\n')
            process.stdin.flush()
            header = process.stdout.readline().decode().strip().split()
            assert len(header) == 3 and header[:2] == [oid, 'blob'], (path, 'missing replay blob')
            content = process.stdout.read(int(header[2]))
            assert process.stdout.read(1) == b'\n' and blob_id(content) == oid, (path, 'replay blob mismatch')
            if runtime_path(path):
                assert hashlib.sha256(content).hexdigest() == baseline['unchangedFiles'][path], (path, 'historical runtime scope hash')
            target = destination / path
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(content)
            target.chmod(0o755 if mode == '100755' else 0o644)
        process.stdin.close()
        assert process.wait() == 0, 'snapshot materialization failed'
    finally:
        if process.poll() is None:
            process.kill()
        process.wait()
        for stream in (process.stdin, process.stdout, process.stderr):
            if stream is not None and not stream.closed:
                stream.close()

    # An isolated local object reader gives the unchanged verifier its original Git
    # history without modifying the main repository, registering a worktree or fetching.
    subprocess.run(['git', 'init', '--quiet', str(destination)], check=True)
    objects = Path(git(root, 'rev-parse', '--git-path', 'objects').decode().strip())
    if not objects.is_absolute():
        objects = Path(root) / objects
    (destination / '.git/objects/info/alternates').write_text(str(objects.resolve()) + '\n')
    subprocess.run(['git', 'update-ref', 'HEAD', SNAPSHOT], cwd=destination, check=True)


def replay(destination, label):
    process = subprocess.run([sys.executable, str(destination / VERIFIER)], cwd=destination,
                             text=True, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    assert process.returncode == 0, label + ' failed:\n' + process.stdout + process.stderr
    result = json.loads(process.stdout)
    assert result['passed'] and result['scopeAndReadingClosureChecked'], (label, 'incomplete original gate')
    assert result['ayahs'] == 148 and result['bodyWords'] == 2522, (label, 'review coverage changed')
    return result


def run(root=ROOT):
    root = Path(root).resolve()
    baseline, protected, snapshot = authenticate_history(root)
    with tempfile.TemporaryDirectory(prefix='aaris-para1-review-') as temporary:
        destination = Path(temporary)
        write_snapshot(root, destination, snapshot, baseline)
        historical = replay(destination, 'Sealed historical Para 1 review')
        revised = check_revision(root, destination)
        count = check_current_content(root, baseline, protected, revised)
        # Preserve the second replay for every unchanged live row. The sealed
        # verifier can only attest to its own edition. For the already checked
        # deltas, retain its original rows in this temporary directory only.
        for path in CURRENT_PARA1:
            live = json.loads(safe_bytes(root, path))
            old = json.loads(safe_bytes(destination, path))
            for number in revised.get(path, []):
                if isinstance(live, dict):
                    live['verses'][str(number)] = old['verses'][str(number)]
                else:
                    live[number - 1] = old[number - 1]
            (destination / path).write_text(json.dumps(live, ensure_ascii=False))
        inherited = replay(destination, 'Current Para 1 content with historical runtime evidence')
    return {'passed': True, 'historicalSnapshot': SNAPSHOT,
            'historicalRuntimeFiles': sum(runtime_path(path) for path in protected),
            'currentProtectedContentFiles': count, 'currentPara1Inputs': len(CURRENT_PARA1),
            'ayahs': historical['ayahs'], 'bodyWords': historical['bodyWords'],
            'historicalIndependentCases': historical['independentCases'],
            'historicalReplayPassed': historical['passed'], 'unchangedContentReplayPassed': inherited['passed'],
            'currentRevisionFilesChecked': len(revised), 'currentRevisionApprovedByHistoricalReview': False,
            'currentRuntimeApprovedByHistoricalReview': False}


if __name__ == '__main__':
    print(json.dumps(run(), ensure_ascii=False, indent=2))
