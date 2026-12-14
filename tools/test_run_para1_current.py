#!/usr/bin/env python3
"""Fault controls for the current Para 1 successor runner; no native pass is simulated as evidence."""
from contextlib import redirect_stdout
import io
import json
from pathlib import Path
import shutil
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock

import run_para1_current as R


ROOT = Path(__file__).resolve().parents[1]
SEALED = R.module_at('sealed_para1_receipt_controls', ROOT / R.REVIEW / 'run_native_review.py')


class SourceContractControls(unittest.TestCase):
    def minimal_repo(self):
        temporary = tempfile.TemporaryDirectory(prefix='para1-current-contract-')
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        paths = [R.REVIEW / 'ParaOneReviewTest.java', R.REVIEW / 'run_native_review.py',
                 R.COMMON / 'ReaderHitTest.java', R.EDITION_RECORD, R.NATIVE_OVERLAY]
        paths += [R.REVIEW / name for name in R.FIXTURES]
        paths += [Path(name) for name in R.CURRENT_PARA1]
        overlay = json.loads((ROOT / R.NATIVE_OVERLAY).read_bytes())
        paths += [Path(value['record']) for value in overlay['publications'].values()]
        for path in paths:
            (root / path).parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / path, root / path)
        return root

    def test_exact_sealed_input_yields_the_pinned_complete_current_suite(self):
        raw = (ROOT / R.REVIEW / 'ParaOneReviewTest.java').read_bytes()
        generated, _ = R.authenticate_contract(ROOT)
        self.assertEqual(R.digest(generated), R.DERIVED_JAVA_SHA256)
        self.assertEqual(raw, (ROOT / R.REVIEW / 'ParaOneReviewTest.java').read_bytes())
        self.assertEqual(generated.decode().count(R.CURRENT_FIELD), 5)
        self.assertEqual(sum(R.assertion_inventory(generated.decode()).values()), 97)
        self.assertEqual(len(R.METHODS), 10)

    def test_any_wrong_predecessor_is_rejected_before_derivation(self):
        raw = (ROOT / R.REVIEW / 'ParaOneReviewTest.java').read_bytes()
        for altered in (raw + b'\n', raw.replace(b'HINDI_TARGETS = 5458', b'HINDI_TARGETS = 5459'),
                        raw.replace(b'assertEquals(35,', b'assertEquals(34,', 1)):
            with self.subTest(altered=R.digest(altered)), self.assertRaisesRegex(ValueError, 'predecessor hash'):
                R.derive_java(altered)

    def test_wrong_count_successor_cannot_keep_a_passing_derived_hash(self):
        raw = (ROOT / R.REVIEW / 'ParaOneReviewTest.java').read_bytes()
        for wrong in (5458, 5460, 0):
            with self.subTest(wrong=wrong), mock.patch.object(R, 'CURRENT_TARGETS', wrong):
                with self.assertRaisesRegex(ValueError, 'Derived Java hash'):
                    R.derive_java(raw)

    def test_preparation_records_every_hindi_asset_copied_into_the_reader_apk(self):
        with tempfile.TemporaryDirectory(prefix='para1-current-inventory-') as temporary:
            snapshot, copied, _ = R.prepare_inputs(ROOT, Path(temporary))
            for surah in range(2, 115):
                relative = f'app/src/main/assets/easy-hindi/{surah:03}.json'
                with self.subTest(surah=surah):
                    self.assertEqual(snapshot[relative], R.sha256(ROOT / relative))
            self.assertTrue(R.inputs_stable(ROOT, snapshot, copied))

    def test_changed_publication_record_cannot_authorize_the_count(self):
        root = self.minimal_repo()
        path = root / R.EDITION_RECORD
        path.write_bytes(path.read_bytes() + b' ')
        with self.assertRaisesRegex(ValueError, 'publication hash changed'):
            R.authenticate_contract(root)

    def test_current_content_must_match_the_accepted_publication_bytes(self):
        root = self.minimal_repo()
        path = root / 'app/src/main/assets/fatiha-hindi.json'
        path.write_bytes(path.read_bytes() + b' ')
        with self.assertRaisesRegex(ValueError, 'Accepted current Para 1 input .* hash changed'):
            R.authenticate_contract(root)

    def test_sealed_fixture_change_is_rejected_without_a_directory_exemption(self):
        root = self.minimal_repo()
        path = root / R.REVIEW / 'literal-cases.json'
        path.write_bytes(path.read_bytes() + b' ')
        with self.assertRaisesRegex(ValueError, 'Sealed fixture literal-cases.json hash changed'):
            R.authenticate_contract(root)

    def test_weaker_details_visibility_helper_is_rejected(self):
        root = self.minimal_repo()
        path = root / R.COMMON / 'ReaderHitTest.java'
        text = path.read_text()
        path.write_text(text.replace(R.DETAILS_HELPER,
                                    R.DETAILS_HELPER.replace('panel.getVisibility() == TextView.VISIBLE && ', '')))
        with self.assertRaisesRegex(ValueError, 'retain both panel and child checks'):
            R.authenticate_contract(root)


class BatchReceiptControls(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix='para1-current-batch-')
        self.addCleanup(self.temporary.cleanup)
        base = Path(self.temporary.name)
        self.repo, self.work, self.results = base / 'repo', base / 'work', base / 'results'
        for path in (self.repo, self.work, self.results):
            path.mkdir()
        self.source = self.repo / 'production.java'
        self.source.write_text('original production input\n')
        self.derived = self.work / 'ParaOneReviewTest.java'
        self.derived.write_bytes(R.derive_java((ROOT / R.REVIEW / 'ParaOneReviewTest.java').read_bytes()))
        self.snapshot = {'production.java': R.sha256(self.source)}
        self.copied = {self.derived: R.DERIVED_JAVA_SHA256}
        self.commands = []

    def execute(self, mutation=None, child='', failures=0, errors=0, skipped=0,
                duplicate=False, wrong_method=False, returncode=0):
        def process(command, **kwargs):
            self.commands.append(command)
            method = next(value for value in command if value.startswith('-Dtest=')).split('#')[1]
            if wrong_method:
                method = 'unrequestedMethod'
            case = (f'<testcase classname="{R.CLASS_NAME}" name="{method}" time="0.01">'
                    f'{child}</testcase>')
            if duplicate:
                case += case
            reportdir = self.work / 'target/surefire-reports'
            reportdir.mkdir(parents=True, exist_ok=True)
            (reportdir / ('TEST-' + R.CLASS_NAME + '.xml')).write_text(
                f'<testsuite name="{R.CLASS_NAME}" tests="{2 if duplicate else 1}" '
                f'failures="{failures}" errors="{errors}" skipped="{skipped}">{case}</testsuite>')
            if mutation is not None:
                mutation()
            return SimpleNamespace(returncode=returncode)
        with mock.patch.object(R.subprocess, 'run', side_effect=process), redirect_stdout(io.StringIO()):
            return R.run_batches(self.repo, self.work, self.results, list(R.METHODS[:2]),
                                 self.snapshot, self.copied, SEALED.read_report, 'mock-maven', [])

    def test_unchanged_sources_allow_both_selected_fresh_method_commands(self):
        executions = self.execute()
        self.assertEqual(len(executions), 2)
        self.assertTrue(all(row['passed'] for row in executions))
        self.assertEqual(len(self.commands), 2)
        for command in self.commands:
            self.assertIn('-DreuseForks=false', command)
            self.assertIn('-Dsurefire.rerunFailingTestsCount=0', command)

    def test_changed_source_after_one_method_rejects_its_pass_and_stops_the_next(self):
        executions = self.execute(mutation=lambda: self.source.write_text('changed input\n'))
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['inputHashesStable'])
        self.assertFalse(executions[0]['passed'])
        self.assertEqual(len(self.commands), 1)
        receipt = json.loads(next(self.results.glob('*/receipt.json')).read_text())
        self.assertFalse(receipt['passed'])
        self.assertTrue(receipt['inputHashesStableBefore'])
        self.assertFalse(receipt['inputHashesStableAfter'])

    def test_changed_source_before_the_method_launches_no_process(self):
        self.source.write_text('changed before the method\n')
        executions = self.execute()
        self.assertEqual(self.commands, [])
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['mavenInvoked'])
        self.assertFalse(executions[0]['inputHashesStableBefore'])
        self.assertIsNone(executions[0]['inputHashesStableAfter'])
        self.assertFalse(executions[0]['inputHashesStable'])
        self.assertIn('no process was launched', executions[0]['failureReason'])

    def test_changed_derived_copy_before_the_method_launches_no_process(self):
        self.derived.write_bytes(self.derived.read_bytes() + b'\n')
        executions = self.execute()
        self.assertEqual(self.commands, [])
        self.assertFalse(executions[0]['mavenInvoked'])
        self.assertFalse(executions[0]['inputHashesStable'])

    def test_changed_asset_outside_para_one_prevents_process_launch(self):
        relative = 'app/src/main/assets/easy-hindi/003.json'
        asset = self.repo / relative
        asset.parent.mkdir(parents=True)
        asset.write_text('accepted asset bytes\n')
        self.snapshot[relative] = R.sha256(asset)
        asset.write_text('changed asset bytes\n')
        executions = self.execute()
        self.assertEqual(self.commands, [])
        self.assertFalse(executions[0]['mavenInvoked'])
        self.assertFalse(executions[0]['inputHashesStable'])

    def test_between_method_change_cannot_be_repaired_by_a_hypothetical_next_command(self):
        original = self.source.read_bytes()
        actual_check = R.inputs_stable
        checks = 0
        def change_after_first_postflight(*args):
            nonlocal checks
            checks += 1
            stable = actual_check(*args)
            if checks == 2:
                self.source.write_text('changed between methods\n')
            return stable
        def restore_only_if_second_command_launched():
            if len(self.commands) == 2:
                self.source.write_bytes(original)
        with mock.patch.object(R, 'inputs_stable', side_effect=change_after_first_postflight):
            executions = self.execute(mutation=restore_only_if_second_command_launched)
        self.assertEqual(len(self.commands), 1)
        self.assertEqual(len(executions), 2)
        self.assertTrue(executions[0]['passed'])
        self.assertFalse(executions[1]['mavenInvoked'])
        self.assertFalse(executions[1]['inputHashesStableBefore'])
        self.assertFalse(executions[1]['passed'])
        self.assertNotEqual(self.source.read_bytes(), original)

    def test_tampered_derived_copy_rejects_an_otherwise_passing_method(self):
        executions = self.execute(mutation=lambda: self.derived.write_bytes(self.derived.read_bytes() + b'\n'))
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['inputHashesStable'])
        self.assertFalse(executions[0]['passed'])

    def test_missing_recorded_source_rejects_a_passing_xml(self):
        executions = self.execute(mutation=self.source.unlink)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['inputHashesStable'])
        self.assertFalse(executions[0]['passed'])

    def test_duplicate_or_unrequested_method_is_not_complete_coverage(self):
        executions = self.execute(duplicate=True)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])

    def test_wrong_method_is_not_accepted_as_the_requested_execution(self):
        executions = self.execute(wrong_method=True)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])

    def test_skipped_method_is_a_failure(self):
        executions = self.execute(child='<skipped/>', skipped=1)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])

    def test_failing_method_is_not_replaced_or_retried(self):
        executions = self.execute(child='<failure>genuine failure</failure>', failures=1)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])
        self.assertEqual(len(self.commands), 1)

    def test_rerun_substitute_is_rejected_even_with_zero_aggregate_failures(self):
        executions = self.execute(child='<flakyFailure>earlier failure</flakyFailure>')
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])
        self.assertTrue(executions[0]['reportErrors'])

    def test_nonzero_maven_exit_cannot_be_hidden_by_passing_xml(self):
        executions = self.execute(returncode=1)
        self.assertEqual(len(executions), 1)
        self.assertFalse(executions[0]['passed'])

    def test_noninvoked_last_method_never_completes_the_suite(self):
        receipts = [{'method': method, 'mavenInvoked': True, 'passed': True} for method in R.METHODS]
        receipts[-1].update(mavenInvoked=False, passed=False)
        self.assertEqual(R.suite_outcome(receipts, list(R.METHODS), False), (False, False))

    def test_explicit_method_selection_cannot_claim_complete_suite_coverage(self):
        receipts = [{'method': method, 'mavenInvoked': True, 'passed': True} for method in R.METHODS]
        self.assertEqual(R.suite_outcome(receipts, list(R.METHODS), True), (False, True))


if __name__ == '__main__':
    unittest.main(verbosity=2)
