#!/usr/bin/env python3
"""Negative controls in disposable synthetic Git repositories; no source text is edited.

The miniature replay script tests archive/current-input isolation. It is not a
Quran fixture or a semantic approval; the real sealed verifier is exercised by
check_para1_preservation.py against the actual publication.
"""
import copy
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

import check_para1_preservation as C


class RevisionControls(unittest.TestCase):
    def test_pinned_record_and_current_files_are_required(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            record = root / C.REVISION
            record.parent.mkdir(parents=True)
            raw = C.safe_bytes(C.ROOT, C.REVISION)
            record.write_bytes(raw + b' ')
            with self.assertRaisesRegex(AssertionError, 'revision record changed'):
                C.check_revision(root, root)
            record.write_bytes(raw)
            first = root / 'data/easy-hindi/001.json'
            first.parent.mkdir(parents=True)
            first.write_bytes(b'[]')
            with self.assertRaisesRegex(AssertionError, 'revision hash'):
                C.check_revision(root, root)

    def test_juz_10_to_20_record_is_separately_pinned(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            record = root / C.REVISION_100
            record.parent.mkdir(parents=True)
            record.write_bytes(C.safe_bytes(C.ROOT, C.REVISION_100) + b' ')
            with self.assertRaisesRegex(AssertionError, 'revision record changed'):
                C.revision_record(root, C.REVISION_100, C.REVISION_100_SHA256)

    def test_juz_20_to_30_checks_all_three_predecessor_formats(self):
        record = C.revision_record(C.ROOT, C.REVISION_101, C.REVISION_101_SHA256)
        self.assertEqual(record['edition'], '1.3.101')
        for surah in ('27', '28', '29'):
            paths = [p for p in record['sha256'] if p.endswith(f'{int(surah):03}.json')]
            self.assertEqual(len(paths), 3)
            for path in paths:
                before = json.loads(C.git(C.ROOT, 'show', C.EDITION_100 + ':' + path))
                after = json.loads(C.safe_bytes(C.ROOT, path))
                self.assertEqual(C.changed_ayahs(before, after, surah), record['changedAyahs'][surah])
        self.assertGreaterEqual(min(record['changedAyahs']['27']), 56)

    def test_inherited_surah_requires_the_correct_predecessor(self):
        # A valid current file cannot excuse changing an earlier, unlisted ayah.
        old = [{'ref': '8:' + str(i)} for i in range(1, 51)]
        new = copy.deepcopy(old)
        new[-1]['text'] = 'revised'
        current = json.dumps(new).encode()
        paths = ('data/easy-hindi/008.json', 'source-vault/easy-hindi/surah-008.json',
                 'app/src/main/assets/easy-hindi/008.json')
        record = {'changedAyahs': {'8': [50]},
                  'sha256': dict.fromkeys(paths, hashlib.sha256(current).hexdigest())}
        def check():
            return C.check_edition(record, lambda p: json.dumps(old).encode(), lambda p: current)
        self.assertEqual(set(check()), set(paths))
        old[39]['text'] = 'unrelated change'
        with self.assertRaisesRegex(AssertionError, 'revision scope'):
            check()

    def test_row_changes_are_exact_and_keep_coordinates(self):
        rows = [{'ref': '9:' + str(i)} for i in range(1, 94)]
        revised = copy.deepcopy(rows)
        revised[91]['value'] = 'last included'
        revised[92]['value'] = 'outside'
        self.assertEqual(C.changed_ayahs(rows, revised, '9'), [92, 93])
        with self.assertRaisesRegex(AssertionError, 'row coordinates'):
            C.changed_ayahs(rows, revised[::-1], '9')
        with self.assertRaisesRegex(AssertionError, 'runtime coordinates'):
            C.changed_ayahs({'verses': {'1': 1}}, {'verses': {'2': 1}}, '1')
        with self.assertRaisesRegex(AssertionError, 'runtime metadata'):
            C.changed_ayahs({'verses': {}}, {'format': 1, 'verses': {}}, '1')


class PreservationControls(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='para1-scope-control-')
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.git('init', '--quiet')
        self.git('config', 'user.name', 'Preservation test')
        self.git('config', 'user.email', 'preservation-test@example.invalid')
        self.git('config', 'commit.gpgsign', 'false')
        self.git('config', 'core.hooksPath', '/dev/null')
        self.protected_content = {
            'app/src/main/assets/fonts/test.ttf': b'font fixture',
            'source-vault/tanzil/test.txt': b'canonical fixture',
            'source-vault/translations/test.txt': b'translation fixture',
            'source-vault/easy-hindi/surah-003.json': b'["authored fixture"]',
            'app/src/main/assets/easy-hindi/003.json': b'{"runtime":"fixture"}',
            'data/easy-hindi/003.json': b'["expanded fixture"]',
        }
        for path, content in self.protected_content.items():
            self.write(path, content)
        self.reader = 'app/src/main/java/example/Reader.java'
        self.write(self.reader, b'class Reader {}\n')
        self.write('core/src/main/java/example/Logic.java', b'class Logic {}\n')
        rows = [{'ref': '2:' + str(i), 'value': i} for i in range(1, 143)]
        self.write_json('source-vault/easy-hindi/surah-002.json', rows)
        self.write_json('data/easy-hindi/002.json', rows)
        self.write_json('data/easy-hindi/001.json', [])
        self.write_json('app/src/main/assets/easy-hindi/002.json',
                        {'verses': {str(i): row for i, row in enumerate(rows, 1)}})
        self.write_json('app/src/main/assets/fatiha-hindi.json', {'verses': {}})
        self.parent = self.commit('Synthetic accepted parent')
        protected = {path: item for path, item in C.tree(self.root, self.parent).items()
                     if C.protected_path(path)}
        self.baseline = {
            'acceptedParent': self.parent,
            'allowedContentScope': ['1:1–1:7', '2:1–2:141'],
            'unchangedFiles': {path: hashlib.sha256((self.root / path).read_bytes()).hexdigest()
                               for path in protected},
            'baqarahOutsideScopeSha256': C.digest(rows[141:]),
        }
        self.write_json(C.BASELINE, self.baseline)
        self.write_json(C.REVIEW + '/publication.json', {'syntheticFixture': True})
        # A small fail-closed replay fixture proves that CURRENT in-scope inputs are
        # read on the second run, without shipping or changing any scripture fixture.
        self.write(C.VERIFIER, b'''import json
from pathlib import Path
root = Path(__file__).resolve().parents[3]
rows = json.loads((root / 'source-vault/easy-hindi/surah-002.json').read_text())
assert rows[0]['value'] == 1, 'synthetic current input changed'
print(json.dumps({'passed': True, 'scopeAndReadingClosureChecked': True,
                  'ayahs': 148, 'bodyWords': 2522, 'independentCases': {}}))
''')
        for path in C.VERIFIER_IMPORTS:
            self.write(path, b'# Synthetic archive import fixture.\n')
        self.snapshot = self.commit('Synthetic sealed review')
        self.write(self.reader, b'class Reader { int upgraded; }\n')
        self.write('app/src/main/java/example/NewVoice.java', b'class NewVoice {}\n')
        self.head = self.commit('Later authorized runtime upgrade')
        patch = mock.patch.object(C, 'SNAPSHOT', self.snapshot)
        patch.start()
        self.addCleanup(patch.stop)
        # The synthetic publication has no later Hindi changes. Exercise the
        # complete original overlay here and the new file checks separately.
        no_changes = mock.patch.object(C, 'check_revision', return_value={})
        no_changes.start()
        self.addCleanup(no_changes.stop)

    def git(self, *args, input=None):
        return subprocess.check_output(['git', *args], cwd=self.root, input=input,
                                       stderr=subprocess.PIPE).decode().strip()

    def write(self, path, content):
        target = self.root / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content)

    def write_json(self, path, value):
        self.write(path, (json.dumps(value, ensure_ascii=False) + '\n').encode())

    def commit(self, message):
        self.git('add', '.')
        self.git('commit', '--quiet', '-m', message)
        return self.git('rev-parse', 'HEAD')

    def current(self):
        baseline, protected, _ = C.authenticate_history(self.root)
        return C.check_current_content(self.root, baseline, protected)

    def test_later_runtime_changes_and_additions_keep_all_current_content_checks(self):
        self.assertEqual(self.current(), len(self.protected_content))
        result = C.run(self.root)
        self.assertTrue(result['historicalReplayPassed'] and result['unchangedContentReplayPassed'])
        self.assertEqual(result['historicalRuntimeFiles'], 2)
        self.assertFalse(result['currentRuntimeApprovedByHistoricalReview'])

    def test_each_current_protected_content_family_rejects_changed_bytes(self):
        for path, original in self.protected_content.items():
            with self.subTest(path=path):
                try:
                    self.write(path, original + b' changed')
                    with self.assertRaisesRegex(AssertionError, 'current content scope hash'):
                        self.current()
                finally:
                    self.write(path, original)

    def test_added_current_protected_content_fails_inventory(self):
        self.write('data/easy-hindi/004.json', b'[]')
        with self.assertRaisesRegex(AssertionError, 'current-content inventory'):
            self.current()

    def test_missing_current_protected_content_fails_inventory(self):
        (self.root / 'app/src/main/assets/easy-hindi/003.json').unlink()
        with self.assertRaisesRegex(AssertionError, 'current-content inventory'):
            self.current()

    def test_redirected_current_content_fails_even_when_bytes_match(self):
        target = self.root / 'source-vault/translations/test.txt'
        original = target.read_bytes()
        self.write('outside.txt', original)
        target.unlink()
        target.symlink_to(self.root / 'outside.txt')
        with self.assertRaisesRegex(AssertionError, 'protected symlink'):
            self.current()

    def test_current_historical_verifier_cannot_be_rewritten(self):
        target = self.root / C.VERIFIER
        target.write_bytes(target.read_bytes() + b'\n# changed\n')
        with self.assertRaisesRegex(AssertionError, 'historical review evidence changed'):
            C.authenticate_history(self.root)

    def test_current_historical_baseline_cannot_be_restamped(self):
        changed = copy.deepcopy(self.baseline)
        changed['unchangedFiles'][self.reader] = '0' * 64
        self.write_json(C.BASELINE, changed)
        with self.assertRaisesRegex(AssertionError, 'historical review evidence changed'):
            C.authenticate_history(self.root)

    def test_short_snapshot_identifier_is_rejected(self):
        with mock.patch.object(C, 'SNAPSHOT', self.snapshot[:10]):
            with self.assertRaisesRegex(AssertionError, 'full historical snapshot'):
                C.authenticate_history(self.root)

    def test_unmerged_snapshot_is_rejected_even_with_identical_tree(self):
        sibling = self.git('commit-tree', self.git('rev-parse', self.snapshot + '^{tree}'),
                           '-p', self.parent, input=b'Unmerged review fixture\n')
        with mock.patch.object(C, 'SNAPSHOT', sibling):
            with self.assertRaisesRegex(AssertionError, 'ancestor of HEAD'):
                C.authenticate_history(self.root)

    def test_current_runtime_cannot_be_declared_the_old_review_snapshot(self):
        with mock.patch.object(C, 'SNAPSHOT', self.head):
            with self.assertRaisesRegex(AssertionError, 'historical runtime inventory'):
                C.authenticate_history(self.root)

    def test_changed_historical_runtime_blob_is_rejected(self):
        self.git('checkout', '--quiet', '--detach', self.snapshot)
        self.write(self.reader, b'class Reader { int changedBeforeReview; }\n')
        changed = self.commit('Changed historical runtime fixture')
        with mock.patch.object(C, 'SNAPSHOT', changed):
            with self.assertRaisesRegex(AssertionError, 'historical runtime modes and blobs'):
                C.authenticate_history(self.root)

    def test_missing_baseline_inventory_entry_is_rejected(self):
        self.git('checkout', '--quiet', '--detach', self.snapshot)
        changed = copy.deepcopy(self.baseline)
        changed['unchangedFiles'].pop(self.reader)
        self.write_json(C.BASELINE, changed)
        snapshot = self.commit('Incomplete baseline fixture')
        with mock.patch.object(C, 'SNAPSHOT', snapshot):
            with self.assertRaisesRegex(AssertionError, 'protected baseline inventory'):
                C.authenticate_history(self.root)

    def test_each_current_baqarah_tail_is_still_protected(self):
        for path, failure in (
            ('source-vault/easy-hindi/surah-002.json', 'outside-scope authored Baqarah'),
            ('data/easy-hindi/002.json', 'outside-scope expanded Baqarah'),
            ('app/src/main/assets/easy-hindi/002.json', 'outside-scope runtime Baqarah'),
        ):
            with self.subTest(path=path):
                target = self.root / path
                original = target.read_bytes()
                try:
                    changed = json.loads(original)
                    row = changed['verses']['142'] if isinstance(changed, dict) else changed[141]
                    row['value'] = 'changed outside the old scope'
                    self.write_json(path, changed)
                    with self.assertRaisesRegex(AssertionError, failure):
                        self.current()
                finally:
                    target.write_bytes(original)

    def test_current_in_scope_input_must_pass_the_original_replay(self):
        path = 'source-vault/easy-hindi/surah-002.json'
        changed = json.loads((self.root / path).read_bytes())
        changed[0]['value'] = 'current unapproved source'
        self.write_json(path, changed)
        with self.assertRaisesRegex(AssertionError, 'Current Para 1 content with historical runtime evidence failed'):
            C.run(self.root)


if __name__ == '__main__':
    unittest.main()
