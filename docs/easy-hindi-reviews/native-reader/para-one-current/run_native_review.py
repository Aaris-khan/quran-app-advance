#!/usr/bin/env python3
"""Run the current Para 1 API 35 suite without rewriting sealed review evidence.

First prepare the native-reader workspace with its existing prepare.py. This
runner copies the active ParaOneReviewTest beside this file; its fixture DIRECTORY
still names the immutable 2026-12-10 review. The original harness and runner stay
archived there. Current wording and gesture compatibility belong to this active
suite, not to that historical review's approval.

All ten archived method identities, every copied Java input and the current
reader's complete input manifest remain mandatory. Changed inputs, incomplete
XML coverage and skipped/failed tests are failures, never passing evidence.
"""
import argparse
from datetime import datetime, timezone
import hashlib
import importlib.util
import json
from pathlib import Path
import re
import shutil
import subprocess
import time
import xml.etree.ElementTree as ET


CLASS_NAME = 'com.aaris.quran.ParaOneReviewTest'
HISTORICAL = Path('docs/easy-hindi-reviews/juz-01-word-review-2026-12-10')
ACTIVE = Path('docs/easy-hindi-reviews/native-reader/para-one-current')
FIXTURES = ('literal-cases.json', 'reverse-cases.json', 'note-cases.json',
            'neutral-cases.json', 'clause-cases.json', 'native-inline-transition-cases.json')
PUBLICATIONS = ('juz-01-10-clarity-2026-12-13.json', 'juz-10-20-clarity-2026-12-13.json',
                'juz-20-30-clarity-2026-12-13.json')


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def load_module(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def discover_methods(source):
    """Retain source order and reject any undiscovered or duplicate annotation."""
    source = re.sub(r'/\*.*?\*/|//[^\n]*', '', source, flags=re.S)
    methods = re.findall(r'@Test(?:\s*\([^)]*\))?\s+public\s+void\s+(\w+)\s*\(', source)
    if not methods or len(methods) != len(re.findall(r'@Test\b', source)) or len(set(methods)) != len(methods):
        raise ValueError('Cannot uniquely discover every @Test method')
    return methods


def current_methods(repo):
    methods = discover_methods((repo / ACTIVE / 'ParaOneReviewTest.java').read_text())
    historical = discover_methods((repo / HISTORICAL / 'ParaOneReviewTest.java').read_text())
    if len(historical) != 10 or methods != historical:
        raise ValueError('The current suite must retain all ten historical method identities in order')
    return methods


def select_methods(methods, requested):
    selected = requested.split(',') if requested is not None else list(methods)
    if not selected or len(selected) != len(set(selected)) or not set(selected) <= set(methods):
        raise ValueError('Unknown or duplicate method')
    return selected


def extra_inputs(repo):
    # The common reader manifest covers all source assets and composed fixture
    # transitions. These inputs additionally identify this current execution,
    # its immutable predecessor and the publication records used by clarity cases.
    paths = [repo / ACTIVE / name for name in ('ParaOneReviewTest.java', 'run_native_review.py')]
    paths += [repo / HISTORICAL / name for name in ('ParaOneReviewTest.java', 'run_native_review.py', *FIXTURES)]
    paths += [repo / 'docs/easy-hindi-reviews' / name for name in PUBLICATIONS]
    paths += [repo / 'docs/easy-hindi-reviews/native-reader/prepare.py', repo / 'data/easy-hindi/001.json']
    return paths


def input_hashes(repo, work, copied, common_runner):
    snapshot = common_runner.input_hashes(repo, work)
    snapshot.update((str(path.relative_to(repo)), sha256(path)) for path in extra_inputs(repo))
    if not inputs_stable(repo, snapshot, copied):
        raise ValueError('Prepared Java/POM differ from recorded current inputs')
    return snapshot


def inputs_stable(repo, snapshot, copied):
    return (all((repo / relative).is_file() and sha256(repo / relative) == expected
                for relative, expected in snapshot.items())
            and all(target.is_file() and sha256(target) == snapshot[str(source.relative_to(repo))]
                    for source, target in copied))


def read_report(path):
    """Authenticate one ordinary Surefire suite without accepting rerun substitutes."""
    root = ET.parse(path).getroot()
    if root.tag != 'testsuite' or root.get('name') != CLASS_NAME:
        raise ValueError('Unexpected Surefire suite')
    cases = root.findall('testcase')
    if len(cases) != len(root.findall('.//testcase')):
        raise ValueError('Nested test cases are not supported')
    tests = []
    for case in cases:
        if case.get('classname') != CLASS_NAME:
            raise ValueError('Unexpected Surefire test class')
        if any(case.find(tag) is not None for tag in
               ('flakyFailure', 'flakyError', 'rerunFailure', 'rerunError')):
            raise ValueError('A rerun cannot replace an initially failing test')
        tests.append({'name': case.get('name'), 'class': case.get('classname'),
                      'seconds': float(case.get('time', '0')),
                      'failed': case.find('failure') is not None,
                      'error': case.find('error') is not None,
                      'skipped': case.find('skipped') is not None})
    counts = [('tests', len(tests)), ('failures', sum(test['failed'] for test in tests)),
              ('errors', sum(test['error'] for test in tests)),
              ('skipped', sum(test['skipped'] for test in tests))]
    for attribute, expected in counts:
        if int(root.get(attribute, '-1')) != expected:
            raise ValueError('Surefire count disagrees with test outcomes: ' + attribute)
    return tests


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--repo', type=Path, required=True)
    parser.add_argument('--workdir', type=Path, required=True)
    parser.add_argument('--results-dir', type=Path, required=True)
    parser.add_argument('--maven', default='mvn')
    parser.add_argument('--maven-arg', action='append', default=[])
    parser.add_argument('--methods', help='Explicit comma-separated subset; recorded as partial coverage.')
    args = parser.parse_args()
    repo, work, results = args.repo.resolve(), args.workdir.resolve(), args.results_dir.resolve()
    here = repo / ACTIVE
    common = repo / 'docs/easy-hindi-reviews/native-reader'
    if Path(__file__).resolve() != here / 'run_native_review.py':
        parser.error('Run the active runner from the same --repo checkout whose inputs are recorded.')
    if not (work / 'libs/monitor.jar').is_file() or not (work / 'libs/idling.jar').is_file():
        parser.error('Run native-reader/prepare.py for this workspace first.')
    if results.exists() and any(results.iterdir()):
        parser.error('--results-dir must be absent or empty; retain earlier evidence.')
    results.mkdir(parents=True, exist_ok=True)
    prepare = load_module('native_prepare', common / 'prepare.py')
    common_runner = load_module('native_reader_manifest', common / 'run_all.py')
    package = work / 'src/test/java/com/aaris/quran'
    package.mkdir(parents=True, exist_ok=True)
    copied = []
    for name in prepare.APP_SOURCES:
        source, target = repo / 'app/src/main/java/com/aaris/quran' / name, package / name
        shutil.copy2(source, target)
        copied.append((source, target))
    shutil.copytree(repo / 'core/src/main/java/com/aaris/quran/core', package / 'core', dirs_exist_ok=True)
    shutil.copy2(common / 'ReaderHitTest.java', package / 'ReaderHitTest.java')
    shutil.copy2(here / 'ParaOneReviewTest.java', package / 'ParaOneReviewTest.java')
    shutil.copy2(common / 'pom.xml', work / 'pom.xml')
    copied += [(source, package / 'core' / source.name)
               for source in sorted((repo / 'core/src/main/java/com/aaris/quran/core').glob('*.java'))]
    copied += [(common / 'ReaderHitTest.java', package / 'ReaderHitTest.java'),
               (here / 'ParaOneReviewTest.java', package / 'ParaOneReviewTest.java'),
               (common / 'pom.xml', work / 'pom.xml')]
    methods = current_methods(repo)
    selected = select_methods(methods, args.methods)
    snapshot = input_hashes(repo, work, copied, common_runner)
    (results / 'inputs.json').write_text(json.dumps(snapshot, indent=2) + '\n')
    began = datetime.now(timezone.utc).isoformat()
    executions = []
    for index, method in enumerate(selected):
        batch = results / f'{index + 1:02d}-{method}'
        batch.mkdir()
        reportdir = work / 'target/surefire-reports'
        if reportdir.exists():
            shutil.rmtree(reportdir)
        command = [args.maven, '-B', '-ntp', *args.maven_arg, '-DargLine=-Xmx1400m',
                   '-Daaris.repo=' + str(repo), '-Dtest=ParaOneReviewTest#' + method, 'test']
        started = time.monotonic()
        with (batch / 'maven.log').open('w') as log:
            process = subprocess.run(command, cwd=work, stdout=log, stderr=subprocess.STDOUT)
        xml_paths = sorted(reportdir.glob('TEST-*.xml')) if reportdir.exists() else []
        tests, report_errors = [], []
        saved_reports = batch / 'surefire'
        saved_reports.mkdir()
        for path in xml_paths:
            # Keep the original XML even when its aggregate or outcomes are invalid.
            # The concise JSON receipt contains only the independently checked cases.
            shutil.copy2(path, saved_reports / path.name)
            try:
                tests.extend(read_report(path))
            except (ET.ParseError, ValueError, TypeError) as error:
                report_errors.append({'file': path.name, 'error': str(error)})
        stable = inputs_stable(repo, snapshot, copied)
        ok = (process.returncode == 0 and stable and len(xml_paths) == 1 and not report_errors
              and len(tests) == 1 and tests[0]['name'] == method
              and tests[0]['class'] == CLASS_NAME
              and not any(tests[0][key] for key in ('failed', 'error', 'skipped')))
        receipt = {'method': method, 'exitCode': process.returncode, 'inputHashesStable': stable,
                   'seconds': round(time.monotonic() - started, 3), 'passed': ok, 'tests': tests,
                   'reportErrors': report_errors}
        (batch / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        executions.append(receipt)
        print(json.dumps(receipt), flush=True)
        if not ok:
            break
    complete = args.methods is None and len(executions) == len(methods)
    success = len(executions) == len(selected) and all(row['passed'] for row in executions)
    result = {'beganAtUtc': began, 'endedAtUtc': datetime.now(timezone.utc).isoformat(),
              'api': 35, 'engine': 'Robolectric 4.16.1 native Android text/graphics',
              'physicalDeviceTest': False, 'completeSuite': complete, 'passed': success,
              'declaredMethods': methods, 'selectedMethods': selected, 'executions': executions,
              'inputCount': len(snapshot), 'inputHashesFile': 'inputs.json',
              'activeHarness': str(ACTIVE / 'ParaOneReviewTest.java'),
              'historicalHarness': str(HISTORICAL / 'ParaOneReviewTest.java'),
              'historicalReviewApprovedCurrentRuntime': False}
    (results / 'results.json').write_text(json.dumps(result, indent=2) + '\n')
    if not success:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
