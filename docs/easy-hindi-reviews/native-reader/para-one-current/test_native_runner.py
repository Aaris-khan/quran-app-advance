#!/usr/bin/env python3
"""Failure controls for current routing, immutable inputs and native receipts.

The synthetic process below writes XML and does not execute Java or claim native
success. The CI native stage still executes all ten current methods separately.
"""
import ast
import contextlib
import io
import importlib.util
import json
from pathlib import Path
import shutil
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest import mock
import xml.etree.ElementTree as ET


SPEC = importlib.util.spec_from_file_location(
    'para_one_native_runner', Path(__file__).with_name('run_native_review.py'))
RUNNER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUNNER)
REPO = Path(__file__).resolve().parents[4]


class CurrentRoutingControls(unittest.TestCase):
    def test_current_java_and_all_ten_methods_are_the_previously_passed_bytes(self):
        active = REPO / RUNNER.ACTIVE / 'ParaOneReviewTest.java'
        self.assertEqual(RUNNER.sha256(active),
                         '0611565dd481e5dadb7ed12f5302b1d8d8ba2e4aef2ac37c5ec164a886917561')
        self.assertEqual(RUNNER.sha256(REPO / RUNNER.HISTORICAL / active.name),
                         'b915495d4f1d6f1a157b0973febecfd7d04dc69b24133bff975f80e14020494b')
        self.assertEqual(len(RUNNER.current_methods(REPO)), 10)
        self.assertIn('DIRECTORY = "juz-01-word-review-2026-12-10"', active.read_text())

    def test_receipt_parser_retains_the_complete_historical_failure_contract(self):
        def parser(path):
            tree = ast.parse(path.read_text())
            function = next(node for node in tree.body
                            if isinstance(node, ast.FunctionDef) and node.name == 'read_report')
            return ast.dump(function, include_attributes=False)
        self.assertEqual(parser(REPO / RUNNER.ACTIVE / 'run_native_review.py'),
                         parser(REPO / RUNNER.HISTORICAL / 'run_native_review.py'))

    def test_unknown_duplicate_missing_and_unsupported_methods_are_rejected(self):
        methods = RUNNER.current_methods(REPO)
        for requested in ('', 'unknown', methods[0] + ',' + methods[0]):
            with self.subTest(requested=requested), self.assertRaises(ValueError):
                RUNNER.select_methods(methods, requested)
        for source in ('@Test private void hidden() {}', '@Test public void a() {} @Test',
                       '@Test public void a() {} @Test public void a() {}'):
            with self.subTest(source=source), self.assertRaises(ValueError):
                RUNNER.discover_methods(source)
        self.assertEqual(RUNNER.select_methods(methods, None), methods)
        self.assertEqual(RUNNER.select_methods(methods, methods[0]), methods[:1])

    def test_dropped_added_or_reordered_current_methods_cannot_pass_coverage(self):
        original = (REPO / RUNNER.ACTIVE / 'ParaOneReviewTest.java').read_text()
        methods = RUNNER.current_methods(REPO)
        with tempfile.TemporaryDirectory(prefix='para-one-method-controls-') as directory:
            repo = Path(directory)
            historical = repo / RUNNER.HISTORICAL / 'ParaOneReviewTest.java'
            active = repo / RUNNER.ACTIVE / historical.name
            historical.parent.mkdir(parents=True)
            active.parent.mkdir(parents=True)
            historical.write_text(original)
            variants = [original.replace('@Test public void ' + methods[0], 'public void ' + methods[0]),
                        original + '\n@Test public void added() {}',
                        original.replace(methods[0], 'temporaryName').replace(methods[1], methods[0])
                                .replace('temporaryName', methods[1])]
            for source in variants:
                active.write_text(source)
                with self.subTest(source=source[-30:]), self.assertRaises(ValueError):
                    RUNNER.current_methods(repo)

    def set_up_run(self):
        temporary = tempfile.TemporaryDirectory(prefix='para-one-current-runner-')
        self.addCleanup(temporary.cleanup)
        root = Path(temporary.name)
        repo, work, results = root / 'repo', root / 'work', root / 'results'
        for path in RUNNER.extra_inputs(repo):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('immutable synthetic fixture\n')
        for relative in (RUNNER.ACTIVE, RUNNER.HISTORICAL):
            shutil.copyfile(REPO / relative / 'ParaOneReviewTest.java',
                            repo / relative / 'ParaOneReviewTest.java')
        common = repo / 'docs/easy-hindi-reviews/native-reader'
        (common / 'ReaderHitTest.java').write_text('class ReaderHitTest {}\n')
        (common / 'pom.xml').write_text('synthetic POM\n')
        application = repo / 'app/src/main/java/com/aaris/quran/Example.java'
        core = repo / 'core/src/main/java/com/aaris/quran/core/Core.java'
        for path in (application, core):
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text('synthetic production input\n')
        # A helper-read contract outside the Para 1 directory must be retained.
        dependency = repo / 'docs/easy-hindi-reviews/composed-fixture.json'
        dependency.write_text('synthetic current dependency\n')
        (work / 'libs').mkdir(parents=True)
        for name in ('monitor.jar', 'idling.jar'):
            (work / 'libs' / name).write_text('synthetic dependency marker\n')
        common_paths = [application, core, common / 'ReaderHitTest.java', common / 'pom.xml', dependency]
        def common_inputs(_repo, _work):
            self.assertEqual((_repo, _work), (repo, work))
            return {str(path.relative_to(repo)): RUNNER.sha256(path) for path in common_paths}
        modules = {'native_prepare': SimpleNamespace(APP_SOURCES=('Example.java',)),
                   'native_reader_manifest': SimpleNamespace(input_hashes=common_inputs)}
        return repo, work, results, dependency, modules

    def invoke(self, state, requested=None, mutate=None):
        repo, work, results, dependency, modules = state
        active_bytes = (repo / RUNNER.ACTIVE / 'ParaOneReviewTest.java').read_bytes()
        invoked = []
        def process(command, cwd, stdout, stderr):
            self.assertEqual(cwd, work)
            target = work / 'src/test/java/com/aaris/quran/ParaOneReviewTest.java'
            self.assertEqual(target.read_bytes(), active_bytes)
            method = next(value.split('#', 1)[1] for value in command if value.startswith('-Dtest='))
            invoked.append(method)
            if mutate is not None:
                mutate(repo, work, dependency)
            reports = work / 'target/surefire-reports'
            reports.mkdir(parents=True, exist_ok=True)
            (reports / 'TEST-com.aaris.quran.ParaOneReviewTest.xml').write_text(
                f'<testsuite name="{RUNNER.CLASS_NAME}" tests="1" failures="0" errors="0" skipped="0">'
                f'<testcase classname="{RUNNER.CLASS_NAME}" name="{method}" time="0.1"/></testsuite>')
            return SimpleNamespace(returncode=0)
        argv = ['run_native_review.py', '--repo', str(repo), '--workdir', str(work), '--results-dir', str(results)]
        if requested is not None:
            argv += ['--methods', requested]
        with mock.patch.object(RUNNER, '__file__', str(repo / RUNNER.ACTIVE / 'run_native_review.py')), \
             mock.patch.object(RUNNER, 'load_module', side_effect=lambda name, _: modules[name]), \
             mock.patch.object(RUNNER.subprocess, 'run', side_effect=process), \
             mock.patch.object(sys, 'argv', argv), contextlib.redirect_stdout(io.StringIO()):
            RUNNER.main()
        return invoked, json.loads((results / 'results.json').read_text())

    def test_all_ten_current_methods_execute_with_both_archived_and_successor_inputs(self):
        state = self.set_up_run()
        invoked, result = self.invoke(state)
        self.assertEqual(invoked, RUNNER.current_methods(state[0]))
        self.assertTrue(result['passed'])
        self.assertTrue(result['completeSuite'])
        self.assertFalse(result['historicalReviewApprovedCurrentRuntime'])
        self.assertTrue(all(row['inputHashesStable'] for row in result['executions']))
        inputs = json.loads((state[2] / 'inputs.json').read_text())
        for path in RUNNER.extra_inputs(state[0]):
            self.assertIn(str(path.relative_to(state[0])), inputs)
        self.assertIn(str(state[3].relative_to(state[0])), inputs)

    def test_an_explicit_subset_remains_labeled_partial(self):
        state = self.set_up_run()
        method = RUNNER.current_methods(state[0])[0]
        invoked, result = self.invoke(state, method)
        self.assertEqual(invoked, [method])
        self.assertTrue(result['passed'])
        self.assertFalse(result['completeSuite'])

    def test_stale_archived_copy_or_changed_helper_dependency_fails_receipt(self):
        def stale_copy(repo, work, dependency):
            shutil.copyfile(repo / RUNNER.HISTORICAL / 'ParaOneReviewTest.java',
                            work / 'src/test/java/com/aaris/quran/ParaOneReviewTest.java')
        def changed_dependency(repo, work, dependency):
            dependency.write_text('changed while executing\n')
        def changed_fixture(repo, work, dependency):
            (repo / RUNNER.HISTORICAL / 'literal-cases.json').write_text('changed fixture\n')
        for mutate in (stale_copy, changed_dependency, changed_fixture):
            with self.subTest(mutation=mutate.__name__):
                state = self.set_up_run()
                with self.assertRaises(SystemExit) as failed:
                    self.invoke(state, mutate=mutate)
                self.assertEqual(failed.exception.code, 1)
                result = json.loads((state[2] / 'results.json').read_text())
                self.assertFalse(result['passed'])
                self.assertFalse(result['completeSuite'])
                self.assertEqual(len(result['executions']), 1)
                self.assertFalse(result['executions'][0]['inputHashesStable'])


class SurefireReceiptControls(unittest.TestCase):
    def read(self, xml):
        with tempfile.TemporaryDirectory(prefix='para-one-receipt-') as directory:
            path = Path(directory) / 'TEST-ParaOneReviewTest.xml'
            path.write_text(xml)
            return RUNNER.read_report(path)

    def report(self, child='', suite_class=None, case_class=None, **counts):
        totals = dict(tests=1, failures=0, errors=0, skipped=0)
        totals.update(counts)
        attributes = ' '.join(f'{name}="{value}"' for name, value in totals.items())
        suite = suite_class or RUNNER.CLASS_NAME
        case = case_class or RUNNER.CLASS_NAME
        return (f'<testsuite name="{suite}" {attributes}>'
                f'<testcase classname="{case}" name="everyArabicWordTapAndHoldAt360" time="1.25">'
                f'{child}</testcase></testsuite>')

    def test_accepts_one_original_passing_execution(self):
        tests = self.read(self.report())
        self.assertEqual(len(tests), 1)
        self.assertEqual(tests[0]['name'], 'everyArabicWordTapAndHoldAt360')
        self.assertEqual(tests[0]['seconds'], 1.25)
        self.assertFalse(any(tests[0][key] for key in ('failed', 'error', 'skipped')))

    def test_each_rerun_or_flaky_marker_is_rejected_even_with_zero_failure_counts(self):
        for tag in ('flakyFailure', 'flakyError', 'rerunFailure', 'rerunError'):
            with self.subTest(tag=tag), self.assertRaisesRegex(ValueError, 'rerun'):
                self.read(self.report(f'<{tag}>Original attempt failed</{tag}>'))

    def test_each_aggregate_count_must_agree_with_actual_test_outcomes(self):
        for attribute in ('tests', 'failures', 'errors', 'skipped'):
            with self.subTest(attribute=attribute), self.assertRaisesRegex(ValueError, attribute):
                self.read(self.report(**{attribute: 2}))

    def test_failure_error_and_skip_are_retained_as_nonpassing_outcomes(self):
        for tag, total, result in [('failure', 'failures', 'failed'),
                                   ('error', 'errors', 'error'),
                                   ('skipped', 'skipped', 'skipped')]:
            with self.subTest(tag=tag):
                tests = self.read(self.report(f'<{tag}/>', **{total: 1}))
                self.assertTrue(tests[0][result])
                with self.assertRaisesRegex(ValueError, total):
                    self.read(self.report(f'<{tag}/>'))

    def test_another_suite_or_class_cannot_supply_evidence(self):
        with self.assertRaisesRegex(ValueError, 'suite'):
            self.read(self.report(suite_class='com.example.UnrelatedTest'))
        with self.assertRaisesRegex(ValueError, 'class'):
            self.read(self.report(case_class='com.example.UnrelatedTest'))

    def test_nested_cases_cannot_hide_under_consistent_outer_totals(self):
        hidden = '<unexpected><testcase classname="com.example.Hidden" name="hidden"/></unexpected>'
        with self.assertRaisesRegex(ValueError, 'Nested'):
            self.read(self.report().replace('</testsuite>', hidden + '</testsuite>'))

    def test_missing_or_non_numeric_aggregate_is_rejected(self):
        with self.assertRaises(ValueError):
            self.read(self.report().replace(' tests="1"', ''))
        with self.assertRaises(ValueError):
            self.read(self.report(tests='unknown'))

    def test_malformed_xml_cannot_be_a_passing_receipt(self):
        with self.assertRaises(ET.ParseError):
            self.read('<testsuite><testcase>')


if __name__ == '__main__':
    unittest.main(verbosity=2)
