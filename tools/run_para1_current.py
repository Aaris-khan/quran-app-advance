#!/usr/bin/env python3
"""Run the complete current Para 1 suite without rewriting its sealed predecessor.

Only the temporary compiled Java receives five private-field compatibility
substitutions and the independently published 1.3.99 lexical-count successor.
The archived Java, runner, fixtures and historical replay gates stay unchanged.
Every method still runs in a fresh JVM with strict original Surefire receipts.
"""
from __future__ import annotations

import argparse
from collections import Counter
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


REVIEW = Path('docs/easy-hindi-reviews/juz-01-word-review-2026-12-10')
COMMON = Path('docs/easy-hindi-reviews/native-reader')
CLASS_NAME = 'com.aaris.quran.ParaOneReviewTest'
ARCHIVED_JAVA_SHA256 = 'b915495d4f1d6f1a157b0973febecfd7d04dc69b24133bff975f80e14020494b'
ARCHIVED_RUNNER_SHA256 = '95a59b7886205169a4c1b6f29c48defb9c5841b22c922abb1e8e312660f9b86e'
DERIVED_JAVA_SHA256 = '38bbc92f7a7271c94b7a279dcf6037bab25e774520b2c8e6660f35a6992bec9d'
EDITION_RECORD = Path('docs/easy-hindi-reviews/juz-01-10-clarity-2026-12-13.json')
EDITION_SHA256 = 'e24d70df130451c479653034d26bf6d1d5efe8f2c5c6bf5b3e9f18c8b728e1a4'
NATIVE_OVERLAY = Path('docs/easy-hindi-reviews/juz-01-20-clarity-2026-12-13-native-fixture-cases.json')
NATIVE_OVERLAY_SHA256 = '22369017072c5cd45ba16f113ba3667b773a9de2b70ad58bf6bfcd61b691e457'
CURRENT_TARGETS = 5459
OLD_FIELD = 'field(linked, "pinned")'
CURRENT_FIELD = 'helper("detailsVisible", new Class<?>[]{LinkedAyahTranslation.class}, linked)'
OLD_COUNT = 'private static final int HINDI_TARGETS = 5458;'
METHODS = (
    'everyArabicWordTapAndHoldAt360', 'everyArabicWordTapAndHoldAt510',
    'everyHindiTargetTapAndHoldAt360', 'everyHindiTargetTapAndHoldAt510',
    'suppliedHindiNeverInventsAnArabicWordOrChangesSelection',
    'reviewedClauseBoundariesAndNotesStayWholeAtBothWidths',
    'independentCompleteHindiSelectionsAtBothWidths',
    'everyPublishedWordCardUsesTheReviewedIndividualFields',
    'independentIndividualMeaningsAndNotesAtBothWidths',
    'independentReverseTargetsAtBothWidths',
)
ASSERTIONS = {'assertEquals': 50, 'fail': 2, 'assertFalse': 8,
              'assertTrue': 25, 'assertSame': 5, 'assertNotNull': 5, 'assertNull': 2}
FIXTURES = {
    'literal-cases.json': '39c2c6c3410a05fc954a5a05a9c71ba902f40bed4f782722f494beca5053d9fd',
    'reverse-cases.json': '02510eaf985ce5b425865aa9d7cb2cafbf68cf362b0faa29c7fef55a75db1fe5',
    'note-cases.json': '2a6cd34a07fcbf9134872217d67d0581b240d7ea9cf7b9279f69d3cf62571a7c',
    'neutral-cases.json': '965458062cd98123d39701309595e311e136dde89bdf2c25e76fac417eb83656',
    'clause-cases.json': '1af7a76c8d09e2a44095c1d857fd4ddf276517c3e6bd0471f89554f23c3216ca',
    'native-inline-transition-cases.json': 'fd594dcb7af3de1f9d2ebf7e38e1ccadbcde0ac62e0f47b686778b60ba6da5ba',
}
CURRENT_PARA1 = (
    'app/src/main/assets/fatiha-hindi.json', 'app/src/main/assets/easy-hindi/002.json',
    'data/easy-hindi/001.json', 'data/easy-hindi/002.json',
    'source-vault/easy-hindi/surah-002.json',
)
DETAILS_HELPER = '''    private static boolean detailsVisible(LinkedAyahTranslation linked) throws Exception {
        android.view.View panel = (android.view.View) privateField(linked, "explanation");
        TextView details = (TextView) privateField(linked, "details");
        return panel.getVisibility() == TextView.VISIBLE && details.getVisibility() == TextView.VISIBLE;
    }'''


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def sha256(path):
    return digest(path.read_bytes())


def require(value, message):
    if not value:
        raise ValueError(message)


def authenticated_bytes(path, expected, label):
    require(path.is_file() and not path.is_symlink(), label + ' must be a regular file')
    raw = path.read_bytes()
    require(digest(raw) == expected, label + ' hash changed')
    return raw


def module_at(name, path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def assertion_inventory(source):
    return Counter(re.findall(r'\b(' + '|'.join(ASSERTIONS) + r')\s*\(', source))


def derive_java(raw):
    require(digest(raw) == ARCHIVED_JAVA_SHA256, 'Sealed Java predecessor hash changed')
    source = raw.decode('utf-8')
    require(source.count(OLD_FIELD) == 5 and source.count(OLD_COUNT) == 1,
            'Exact five reflection sites and one count predecessor required')
    current_count = f'private static final int HINDI_TARGETS = {CURRENT_TARGETS};'
    generated = source.replace(OLD_FIELD, CURRENT_FIELD).replace(OLD_COUNT, current_count)
    declared = tuple(re.findall(r'@Test\s+public\s+void\s+(\w+)\(', generated))
    require(declared == METHODS and len(re.findall(r'@Test\b', generated)) == len(METHODS),
            'The complete ten-method inventory must remain exact')
    require(assertion_inventory(source) == ASSERTIONS == assertion_inventory(generated),
            'Every original JUnit assertion kind and occurrence must remain')
    require(generated.replace(CURRENT_FIELD, OLD_FIELD).replace(current_count, OLD_COUNT) == source,
            'Only the six declared substitutions may change generated Java')
    result = generated.encode('utf-8')
    require(digest(result) == DERIVED_JAVA_SHA256, 'Derived Java hash changed')
    return result


def authenticate_contract(repo):
    archived = authenticated_bytes(repo / REVIEW / 'ParaOneReviewTest.java', ARCHIVED_JAVA_SHA256,
                                   'Sealed Para 1 Java')
    authenticated_bytes(repo / REVIEW / 'run_native_review.py', ARCHIVED_RUNNER_SHA256,
                        'Sealed Para 1 runner')
    for name, expected in FIXTURES.items():
        authenticated_bytes(repo / REVIEW / name, expected, 'Sealed fixture ' + name)
    record = json.loads(authenticated_bytes(repo / EDITION_RECORD, EDITION_SHA256,
                                           'Accepted 1.3.99 publication'))
    require(record['edition'] == '1.3.99' and record['changedAyahs']['1'] == [7]
            and [n for n in record['changedAyahs']['2'] if n <= 141] == [97],
            'Exact accepted Para 1 publication scope required')
    for relative in CURRENT_PARA1:
        authenticated_bytes(repo / relative, record['sha256'][relative],
                            'Accepted current Para 1 input ' + relative)
    # The literal fixture's existing exact successor is consumed by ReaderHitTest;
    # this runner neither rewrites that fixture nor invents a second overlay.
    overlay = json.loads(authenticated_bytes(repo / NATIVE_OVERLAY, NATIVE_OVERLAY_SHA256,
                                            'Current native fixture successor record'))
    for publication in overlay['publications'].values():
        authenticated_bytes(repo / publication['record'], publication['sha256'],
                            'Native successor publication')
    common_source = (repo / COMMON / 'ReaderHitTest.java').read_text(encoding='utf-8')
    require(common_source.count(DETAILS_HELPER) == 1,
            'Current details-visibility helper must retain both panel and child checks')
    return derive_java(archived), overlay


def inputs_stable(repo, snapshot, copied):
    try:
        return (all((repo / relative).is_file() and not (repo / relative).is_symlink()
                    and sha256(repo / relative) == expected for relative, expected in snapshot.items())
                and all(target.is_file() and not target.is_symlink() and sha256(target) == expected
                        for target, expected in copied.items()))
    except OSError:
        return False


def prepare_inputs(repo, work):
    generated, overlay = authenticate_contract(repo)
    prepare = module_at('para1_current_prepare', repo / COMMON / 'prepare.py')
    package = work / 'src/test/java/com/aaris/quran'
    package.mkdir(parents=True, exist_ok=True)
    copies = [(repo / 'app/src/main/java/com/aaris/quran' / name, package / name)
              for name in prepare.APP_SOURCES]
    copies += [(path, package / 'core' / path.name)
               for path in sorted((repo / 'core/src/main/java/com/aaris/quran/core').glob('*.java'))]
    copies += [(repo / COMMON / 'ReaderHitTest.java', package / 'ReaderHitTest.java'),
               (repo / COMMON / 'pom.xml', work / 'pom.xml')]
    for source, target in copies:
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(source, target)
    derived = package / 'ParaOneReviewTest.java'
    derived.write_bytes(generated)
    paths = {source for source, _ in copies}
    paths.update(repo / REVIEW / name for name in FIXTURES)
    paths.update(repo / relative for relative in CURRENT_PARA1)
    paths.update({repo / REVIEW / 'ParaOneReviewTest.java', repo / REVIEW / 'run_native_review.py',
                  repo / COMMON / 'prepare.py', Path(__file__).resolve(),
                  repo / 'tools/test_run_para1_current.py', repo / EDITION_RECORD, repo / NATIVE_OVERLAY,
                  repo / 'app/src/main/assets/easy-hindi/manifest.json',
                  repo / 'app/src/main/assets/fonts/AmiriQuran.ttf',
                  repo / 'source-vault/tanzil/quran-uthmani.txt',
                  repo / 'source-vault/tanzil/quran-data.js'})
    paths.update(repo / publication['record'] for publication in overlay['publications'].values())
    # ReaderHitTest.contextWithAssets builds its APK with every runtime surah,
    # even when this suite subsequently selects only Para 1. Record them all.
    paths.update(repo / f'app/src/main/assets/easy-hindi/{surah:03}.json' for surah in range(2, 115))
    # Common reviewedCases composes existing authenticated successor records.
    # Record those immutable inputs too, including the 1.3.101 clarity overlay.
    reviews = repo / 'docs/easy-hindi-reviews'
    for pattern in ('*cases.json', '*transitions.json', '*migrations.json', '*successors.json'):
        paths.update(reviews.rglob(pattern))
    paths.update(reviews.glob('*clarity*.json'))
    paths.update(repo / 'app/src/main/assets' / name for name in ('quran.sqlite', 'content-manifest.json'))
    snapshot = {str(path.relative_to(repo)): sha256(path) for path in sorted(paths)}
    copied = {target: snapshot[str(source.relative_to(repo))] for source, target in copies}
    copied[derived] = DERIVED_JAVA_SHA256
    require(inputs_stable(repo, snapshot, copied), 'Prepared source or generated Java differs from recorded inputs')
    compatibility = {
        'sealedSnapshot': '4a058cdf45e78a18c38c97396eeb0439a52830b3',
        'sealedJavaSha256': ARCHIVED_JAVA_SHA256, 'sealedRunnerSha256': ARCHIVED_RUNNER_SHA256,
        'derivedJavaSha256': DERIVED_JAVA_SHA256,
        'reflectionReplacementCount': 5, 'reflectionBefore': OLD_FIELD, 'reflectionAfter': CURRENT_FIELD,
        'targetCountBefore': 5458, 'targetCountAfter': CURRENT_TARGETS,
        'countPublication': str(EDITION_RECORD), 'countPublicationSha256': EDITION_SHA256,
        'countReason': 'The accepted 1:7 owner 6 phrase has three linked lexical runs instead of two; '
                       '2:97 has no target-count delta and the opening adds the same twelve targets.',
        'nativeFixtureSuccessors': str(NATIVE_OVERLAY), 'nativeFixtureSuccessorsSha256': NATIVE_OVERLAY_SHA256,
        'assertionKinds': ASSERTIONS, 'assertionCount': sum(ASSERTIONS.values()),
        'declaredMethods': list(METHODS), 'reverseTransformEqualsSealedInput': True,
        'historicalFilesModified': False,
    }
    return snapshot, copied, compatibility


def run_batches(repo, work, results, selected, snapshot, copied, read_report, maven, maven_arg):
    executions = []
    for index, method in enumerate(selected):
        batch = results / f'{index + 1:02d}-{method}'
        batch.mkdir()
        started = time.monotonic()
        stable_before = inputs_stable(repo, snapshot, copied)
        if not stable_before:
            reason = 'Recorded source or copied input changed before Maven; no process was launched.'
            receipt = {'method': method, 'exitCode': None, 'mavenInvoked': False,
                       'inputHashesStableBefore': False, 'inputHashesStableAfter': None,
                       'inputHashesStable': False, 'seconds': round(time.monotonic() - started, 3),
                       'passed': False, 'tests': [], 'reportErrors': [], 'failureReason': reason}
            (batch / 'maven.log').write_text(reason + '\n')
            (batch / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
            executions.append(receipt)
            print(json.dumps(receipt), flush=True)
            break
        reportdir = work / 'target/surefire-reports'
        if reportdir.exists():
            shutil.rmtree(reportdir)
        command = [maven, '-B', '-ntp', *maven_arg, '-DargLine=-Xmx1400m',
                   '-DforkCount=1', '-DreuseForks=false', '-Dsurefire.rerunFailingTestsCount=0',
                   '-DfailIfNoTests=true', '-Dsurefire.failIfNoSpecifiedTests=true',
                   '-Daaris.repo=' + str(repo), '-Dtest=ParaOneReviewTest#' + method, 'test']
        with (batch / 'maven.log').open('w') as log:
            process = subprocess.run(command, cwd=work, stdout=log, stderr=subprocess.STDOUT)
        xml_paths = sorted(reportdir.glob('TEST-*.xml')) if reportdir.exists() else []
        tests, report_errors = [], []
        saved_reports = batch / 'surefire'
        saved_reports.mkdir()
        for path in xml_paths:
            shutil.copy2(path, saved_reports / path.name)
            try:
                tests.extend(read_report(path))
            except (ET.ParseError, ValueError, TypeError) as error:
                report_errors.append({'file': path.name, 'error': str(error)})
        stable_after = inputs_stable(repo, snapshot, copied)
        stable = stable_before and stable_after
        ok = (process.returncode == 0 and stable and len(xml_paths) == 1 and not report_errors
              and len(tests) == 1 and tests[0]['name'] == method and tests[0]['class'] == CLASS_NAME
              and not any(tests[0][key] for key in ('failed', 'error', 'skipped')))
        receipt = {'method': method, 'exitCode': process.returncode, 'mavenInvoked': True,
                   'inputHashesStableBefore': stable_before, 'inputHashesStableAfter': stable_after,
                   'inputHashesStable': stable,
                   'seconds': round(time.monotonic() - started, 3), 'passed': ok,
                   'tests': tests, 'reportErrors': report_errors}
        if not stable_after:
            receipt['failureReason'] = 'Recorded source or copied input changed during the Maven method.'
        (batch / 'receipt.json').write_text(json.dumps(receipt, indent=2) + '\n')
        executions.append(receipt)
        print(json.dumps(receipt), flush=True)
        if not ok:
            break
    return executions


def suite_outcome(executions, selected, explicit_subset):
    invoked = [row['method'] for row in executions if row['mavenInvoked']]
    complete = not explicit_subset and invoked == list(METHODS)
    success = len(executions) == len(selected) and all(row['passed'] for row in executions)
    return complete, success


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
    if not (work / 'libs/monitor.jar').is_file() or not (work / 'libs/idling.jar').is_file():
        parser.error('Run native-reader/prepare.py for this workspace first.')
    if results.exists() and any(results.iterdir()):
        parser.error('--results-dir must be absent or empty; retain earlier evidence.')
    reports = work / 'target/surefire-reports'
    if results == reports or reports in results.parents:
        parser.error('--results-dir cannot be inside Maven generated reports.')
    selected = args.methods.split(',') if args.methods else list(METHODS)
    require(len(selected) == len(set(selected)) and set(selected) <= set(METHODS),
            'Unknown or duplicate method')
    snapshot, copied, compatibility = prepare_inputs(repo, work)
    # Reuse the original strict report parser, after authenticating its exact bytes.
    archived = module_at('sealed_para1_native_runner', repo / REVIEW / 'run_native_review.py')
    results.mkdir(parents=True, exist_ok=True)
    (results / 'inputs.json').write_text(json.dumps(snapshot, indent=2) + '\n')
    began = datetime.now(timezone.utc).isoformat()
    executions = run_batches(repo, work, results, selected, snapshot, copied,
                             archived.read_report, args.maven, args.maven_arg)
    complete, success = suite_outcome(executions, selected, bool(args.methods))
    result = {'beganAtUtc': began, 'endedAtUtc': datetime.now(timezone.utc).isoformat(),
              'api': 35, 'engine': 'Robolectric 4.16.1 native Android text/graphics',
              'physicalDeviceTest': False, 'completeSuite': complete, 'passed': success,
              'declaredMethods': list(METHODS), 'selectedMethods': selected, 'executions': executions,
              'inputCount': len(snapshot), 'inputHashesFile': 'inputs.json',
              'compatibility': compatibility}
    (results / 'results.json').write_text(json.dumps(result, indent=2) + '\n')
    return 0 if success else 1


if __name__ == '__main__':
    raise SystemExit(main())
