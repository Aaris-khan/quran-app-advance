#!/usr/bin/env python3
"""Offline corruption tests for the Quran alignment release gate.

These tests exercise risks that can silently show a different Arabic word, break the
Hindi reading order, or hide unfinished content. They do not assert theological review.
"""
import unittest
import copy
import hashlib
import json
import re
import unicodedata
from easy_hindi_markup import parse_clause
from validate_easy_hindi import InvalidContent, canonical_words, check_continuation, check_row
from build_easy_hindi import ROOT, expanded
from easy_hindi_notes import lexical, enrich, key
from easy_hindi_clauses import refine


CLARITY_101 = ROOT / 'docs/easy-hindi-reviews/juz-20-30-clarity-2026-12-13-fixture-cases.json'
CLARITY_101_SHA256 = 'ee43e4c83b32add0305e0f4ef1777c92d27d6d51770706f7bc9b909929d3c19b'


def clarity_101_rows(path, raw, rows):
    """Replay the exact wording deltas after all previous fixture transitions."""
    record = CLARITY_101.read_bytes()
    assert hashlib.sha256(record).hexdigest() == CLARITY_101_SHA256, 'Changed 1.3.101 expectations'
    fixture = json.loads(record)['files'].get(path.relative_to(ROOT).as_posix())
    if fixture is None:
        return rows
    assert hashlib.sha256(raw).hexdigest() == fixture['sha256'], 'Changed historical fixture'
    seen = set()
    for change in fixture['changes']:
        i, before, after = change['index'], change['before'], change['after']
        assert 0 <= i < len(rows) and i not in seen and rows[i] == before, 'Unexpected predecessor'
        assert before.keys() == after.keys() and before['ref'] == after['ref']
        assert before.get('word') == after.get('word'), 'Arabic owner changed'
        assert len(before.get('pieces', [])) == len(after.get('pieces', [])), 'Selection count changed'
        seen.add(i)
        rows[i] = after
    return rows


def reviewed_fixture_rows(path, *, transitions=None, raw=None):
    """Keep sealed audit inputs and apply the published clarity changes."""
    raw = path.read_bytes() if raw is None else raw
    rows = inherited_fixture_rows(path, transitions=transitions, raw=raw)
    audit = ROOT / 'docs/easy-hindi-reviews'
    early = audit / 'juz-08-10-final-audit-2026-12-07'
    deep = audit / 'juz-10-deep-review-2026-12-09'
    hashes = {
        deep / 'literal-cases.json': '5b2d32062e36ea7f6a411d173be0b5071dbd6878ce29e93c9ec3f8fd7e95519a',
        deep / 'reverse-cases.json': 'dcbfb0bf5622bb6d376584685b542247f7273f49a86a801ec437d21c14a889c4',
        deep / 'base-cases.json': '96d0343826f7b05dfd16237052e6f3ea8c7064da392b9841bcb7b8c665eb8baa',
        early / 'literal-cases.json': 'c8aa3b8a3fc1fa31f9e36c6a62d4fb56440fec67984132b040a5b6cc34a1b12a',
        early / 'reverse-cases.json': '1edb11ae0e99dc0a98bec55db8dd806d879b992e71b4870f7172c97ad9d5e6d7',
        early / 'base-cases.json': '93b2922dd55a619a1a2362a631e9c5c0de13e5d886fff1370364b678d73fd74b',
        deep / 'text-cases.json':
            '344b4d5c3facf3d87d199181915fcd77ea291a77c08a85d76f9813e9e340cb5d',
    }
    if path not in hashes:
        return clarity_101_rows(path, raw, rows)
    assert hashlib.sha256(raw).hexdigest() == hashes[path], 'Changed historical clarity fixture'
    # Preserve the Arabic owners, shared highlights, literal pieces and case count.
    def update(index, ref, word, field, before, after, piece=0):
        row = rows[index]
        assert (row['ref'], row.get('word')) == (ref, word)
        target = row['pieces'][piece] if 'pieces' in row else row
        assert target[field].count(before) == 1
        target[field] = target[field].replace(before, after)

    # Juz 10 appears in two historical audits. Keep both sets of tap targets.
    speaker = 'वे अपने साथी से कह रहे थे', 'रसूल अपने साथी से कह रहे थे'
    metal = 'उस जमा किए हुए सोने-चाँदी को'
    if path.name == 'literal-cases.json':
        index = 163 if path.parent == early else 41
        for piece in (0, 1):
            update(index, '9:40', 17, 'anchor', *speaker, piece=piece)
        update(index, '9:40', 17, 'text', 'वे', 'रसूल')
    if path == deep / 'literal-cases.json':
        update(133, '9:40', 18, 'anchor', *speaker)
    elif path == deep / 'reverse-cases.json':
        for index, word in ((30, 17), (138, 17), (139, 18)):
            update(index, '9:40', word, 'anchor', *speaker)
        update(30, '9:40', 17, 'text', 'वे', 'रसूल')
    elif path == deep / 'base-cases.json':
        update(147, '9:40', 17, 'context', 'वे कह रहे थे', 'रसूल कह रहे थे')
    elif path.name == 'literal-cases.json':
        update(279, '9:35', 3, 'anchor', 'उसे', metal)
        update(279, '9:35', 3, 'text', 'उसे', metal)
        update(101, '7:157', 15, 'anchor', 'वे उन्हें भले काम', 'वे नबी उन्हें भले काम')
    elif path.name == 'reverse-cases.json':
        update(104, '7:157', 13, 'anchor', 'वे उन्हें भले काम', 'वे नबी उन्हें भले काम')
        update(288, '8:22', 7, 'anchor', 'वे बहरे-गूँगे हैं', 'सच के लिए बहरे-गूँगे बने रहते हैं')
    elif path.name == 'base-cases.json':
        update(245, '9:35', 3, 'context', 'उसे', metal)
        update(174, '8:22', 7, 'context', 'गूँगे हैं', 'गूँगे बने रहते हैं')
    else:
        update(20, '9:35', None, 'fullAyahEasy', 'जिस दिन उसे', 'जिस दिन ' + metal)
        update(22, '9:40', None, 'fullAyahEasy', *speaker)
        update(36, '9:79', None, 'fullAyahEasy', 'अल्लाह उनका मज़ाक', 'अल्लाह ताने देने वालों का मज़ाक')
        update(39, '9:90', None, 'fullAyahEasy', 'उन्हें इजाज़त मिल जाए', 'उन्हें पीछे रहने की इजाज़त मिल जाए')
    return rows


def inherited_fixture_rows(path, *, transitions=None, raw=None):
    """Apply exact, authenticated Para 27 answers without editing old fixtures."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-27-second-review-2026-12-08'
    contract = transitions if transitions is not None else json.loads((audit / 'native-fixture-transition-cases.json').read_text())
    assert contract['baselineCommit'] == '0e39094e8b8f3c1006e3576400538d4b74d915b2', 'Unknown fixture transition baseline'
    known_files = {
        'docs/easy-hindi-reviews/juz-27-deep-review-2026-12-08/reviewer-b-literal-cases.json',
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/literal-cases.json',
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/note-cases.json',
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/reverse-cases.json',
    }
    assert set(contract['files']) == known_files, 'Only the four reviewed immutable fixture files may transition'
    assert len(contract['transitions']) == 33, 'Exactly 33 individually reviewed fixture transitions are required'
    relative = path.relative_to(ROOT).as_posix()
    raw = path.read_bytes() if raw is None else raw
    rows = json.loads(raw)
    if relative not in known_files:
        return para8_fresh_reviewed_fixture_rows(path, raw,
                para10_reviewed_fixture_rows(path, raw,
                para23_fresh_reviewed_fixture_rows(path, raw,
                para24_fresh_reviewed_fixture_rows(path, raw,
                        para25_fresh_reviewed_fixture_rows(path, raw, rows)))))
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Immutable fixture file hash changed'
    result, seen = copy.deepcopy(rows), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file in known_files, 'Unreviewed fixture path'
        identity, before, after, index = item['identity'], item['before'], item['after'], item['index']
        assert identity == {'ref': before['ref'], 'word': before['word']}, 'Fixture identity changed'
        assert (51, 31) <= tuple(map(int, identity['ref'].split(':'))) < (58, 1), 'Transition outside Para 27'
        assert after['ref'] == identity['ref'] and item['reason'].strip(), 'Missing transition identity/reason'
        if after.get('kind') in ('continuation', 'neutral'):
            assert item['file'] == 'reverse-cases.json' and 'word' not in after, 'Nonlocal transition must replace a reverse owner'
        else:
            assert 'kind' not in after and after.get('word') == identity['word'], 'Local transition changed its Arabic identity'
        assert type(index) is int and index >= 0 and (file, index) not in seen, 'Duplicate/invalid fixture transition index'
        seen.add((file, index))
        if file != relative:
            continue
        assert index < len(rows) and rows[index] == before, 'Immutable fixture row no longer matches the reviewed before value'
        result[index] = copy.deepcopy(after)
    assert len(result) == len(rows), 'A fixture transition must not drop a case'
    return para10_reviewed_fixture_rows(path, raw,
            para23_fresh_reviewed_fixture_rows(path, raw,
            para24_fresh_reviewed_fixture_rows(path, raw,
                    para25_fresh_reviewed_fixture_rows(path, raw,
                            fresh_reviewed_fixture_rows(path, raw, result)))))


def para10_reviewed_fixture_rows(path, raw, rows):
    """Retain old fixture bytes while replaying the reviewed Para 10 corrections."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-10-deep-review-2026-12-09'
    contract = json.loads((audit / 'native-fixture-transition-cases.json').read_text())
    assert contract['baselineCommit'] == '3494c42760bf614c649965ddd54f609eb302202b', 'Unknown Para 10 fixture baseline'
    assert contract['scope'] == {'first': '8:41', 'last': '9:92'}, 'Only Para 10 may transition'
    permitted = {
        f'docs/easy-hindi-reviews/{directory}/{name}'
        for directory in ('juz-08-10-final-audit-2026-12-07', 'juz-05-10-rereview-2026-12-07')
        for name in ('literal-cases.json', 'reverse-cases.json', 'base-cases.json', 'note-cases.json')
    }
    files = set(contract['files'])
    assert files and files <= permitted, 'Only retained Para 5–10 fixture families may transition'
    relative = path.relative_to(ROOT).as_posix()
    if relative not in files:
        return rows
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Historical Para 10 fixture bytes changed'
    result, seen, observed = copy.deepcopy(rows), set(), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file in files, 'Unreviewed Para 10 fixture path'
        observed.add(file)
        index, identity, before, after = item['index'], item['identity'], item['before'], item['after']
        assert type(index) is int and index >= 0 and (file, index) not in seen, 'Duplicate/invalid Para 10 transition'
        seen.add((file, index))
        assert identity == {'ref': before['ref'], 'word': before['word']}, 'Para 10 predecessor identity changed'
        assert (8, 41) <= tuple(map(int, identity['ref'].split(':'))) < (9, 93), 'Transition outside Para 10'
        assert after['ref'] == identity['ref'] and after['word'] == identity['word'], 'Retain each reviewed Arabic identity'
        assert before != after and item['reason'].strip(), 'Each transition needs an actual correction and reason'
        if file != relative:
            continue
        assert index < len(rows) and rows[index] == before, 'Exact historical Para 10 predecessor differs'
        result[index] = copy.deepcopy(after)
    assert observed == files and len(result) == len(rows), 'Preserve every historical fixture and apply every reviewed file'
    return result


def para8_fresh_reviewed_fixture_rows(path, raw, rows, *, contract_raw=None):
    """Replay only sixteen sealed Para 8 successors; retain every inherited case."""
    prefix = 'docs/easy-hindi-reviews/juz-08-10-final-audit-2026-12-07/'
    permitted = {
        prefix + 'literal-cases.json': {15, 35, 198, 283, 290, 291},
        prefix + 'reverse-cases.json': {16, 190, 246, 251, 252},
        prefix + 'base-cases.json': {12, 248, 272, 273, 277},
    }
    relative = path.relative_to(ROOT).as_posix()
    if relative not in permitted:
        return rows
    audit = ROOT / 'docs/easy-hindi-reviews/juz-08-fresh-reread-2026-12-09'
    contract_raw = ((audit / 'native-fixture-transitions.json').read_bytes()
                    if contract_raw is None else contract_raw)
    assert hashlib.sha256(contract_raw).hexdigest() == '141ca8399c42851227f46b28be3ff60155d4b3e6233d088efccdd7c9dd0abe69', 'Para 8 exact transition contract changed'
    contract = json.loads(contract_raw)
    assert contract['schema'] == 1 and contract['baselineCommit'] == '0e6b6c88084d6959e15a15cc624acd9dc6bd3a21', 'Unknown Para 8 fixture baseline'
    assert contract['scope'] == ['6:111', '7:87'] and contract['transitionCount'] == 16, 'Only sixteen reviewed Para 8 cases may transition'
    assert set(contract['files']) == set(permitted), 'Only three exact historical Para 8 fixture files may transition'
    recorded = contract['files'][relative]
    assert hashlib.sha256(raw).hexdigest() == recorded['sha256'], 'Historical Para 8 fixture bytes changed'
    assert len(rows) == recorded['caseCount'], 'Every inherited fixture case must remain active'
    result, seen = copy.deepcopy(rows), set()
    for item in recorded['replacements']:
        index, before, after = item['index'], item['before'], item['after']
        assert type(index) is int and index in permitted[relative] and index not in seen, 'Duplicate or unreviewed Para 8 fixture index'
        seen.add(index)
        assert index < len(rows) and rows[index] == before, 'Exact inherited Para 8 predecessor differs'
        assert (6, 111) <= tuple(map(int, before['ref'].split(':'))) < (7, 88), 'Fixture successor outside Para 8'
        assert (after['ref'], after['word']) == (before['ref'], before['word']), 'A successor must retain its exact Arabic identity'
        assert set(before) == set(after), 'Every inherited assertion type must remain'
        assert before != after and item['reason'].strip(), 'A successor needs its actual reviewed correction and reason'
        result[index] = copy.deepcopy(after)
    assert seen == permitted[relative] and len(result) == len(rows), 'Apply all exact successors without adding or removing cases'
    return result


def para23_fresh_reviewed_fixture_rows(path, raw, rows, *, contract_raw=None):
    """Replay only the 26 sealed Para 23 successors, retaining all older checks."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-23-fresh-reread-2026-12-09'
    contract_raw = ((audit / 'inherited-fixture-transitions.json').read_bytes()
                    if contract_raw is None else contract_raw)
    assert hashlib.sha256(contract_raw).hexdigest() == '09c59f8ca32845af6905db1a4f195f616c57f05de67ea556ee3eba737f947b41', 'Para 23 exact transition contract changed'
    contract = json.loads(contract_raw)
    assert contract['baselineCommit'] == 'c3d3baeebbf023ca6e46cbbface4cfdd1fd6f07e', 'Unknown Para 23 fixture baseline'
    assert contract['appliesAfter'] == 'juz-22-fresh-reread-2026-12-09/inherited-fixture-transitions.json', 'Retain the reviewed inherited overlay lineage'
    known_files = {
        'docs/easy-hindi-reviews/juz-23-24-review/literal-cases.json',
        'docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/literal-cases.json',
        'docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/reverse-cases.json',
        'docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/note-cases.json',
    }
    assert set(contract['files']) == known_files, 'Only four immutable Para 23 fixture files may transition'
    assert len(contract['transitions']) == 26, 'Exactly 26 inherited assertions were independently reconciled'
    relative = path.relative_to(ROOT).as_posix()
    if relative not in known_files:
        return rows
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Historical Para 23 fixture bytes changed'
    result, seen, observed_files = copy.deepcopy(rows), set(), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file in known_files, 'Unreviewed Para 23 fixture path'
        observed_files.add(file)
        identity, before, after, index = item['identity'], item['before'], item['after'], item['index']
        assert identity == {'ref': before['ref'], 'word': before['word']}, 'Inherited Para 23 identity changed'
        assert (36, 28) <= tuple(map(int, identity['ref'].split(':'))) < (39, 32), 'Transition outside Para 23'
        assert after['ref'] == identity['ref'] and item['reason'].strip(), 'Missing transition identity or reason'
        assert 'kind' not in after and type(after.get('word')) is int, 'These successors retain local word identities'
        if after['word'] != identity['word']:
            assert (file == 'docs/easy-hindi-reviews/juz-23-deep-review-2026-12-08/reverse-cases.json'
                    and index == 11 and identity == {'ref': '37:60', 'word': 3}
                    and after['word'] == 2 and after['text'] == 'यही'), 'Only the exact fused यही reverse owner may migrate'
        assert before != after, 'An inherited transition must make its reviewed correction'
        assert type(index) is int and index >= 0 and (file, index) not in seen, 'Duplicate or invalid Para 23 transition index'
        seen.add((file, index))
        if file != relative:
            continue
        assert index < len(rows) and rows[index] == before, 'Exact historical Para 23 predecessor differs'
        result[index] = copy.deepcopy(after)
    assert observed_files == known_files and len(result) == len(rows), 'All exact transitions must retain every inherited case'
    return result


def para24_fresh_reviewed_fixture_rows(path, raw, rows):
    """Replay 18 reviewed Para 24 answers without rewriting any historical fixture."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-24-fresh-reread-2026-12-09'
    contract_raw = (audit / 'native-fixture-transitions.json').read_bytes()
    assert hashlib.sha256(contract_raw).hexdigest() == '155ad3d4a500847c1b9889c54c0d85a06dbacd3845984916d1892b8ece62dc39', 'Para 24 exact transition contract changed'
    contract = json.loads(contract_raw)
    assert contract['baselineCommit'] == '23dc4622397386c1f2b3b559bd116190f7648ad6', 'Unknown Para 24 fixture baseline'
    assert contract['appliesAfter'] == 'juz-25-fresh-reread-2026-12-09/native-fixture-transitions.json', 'Every older overlay must remain active'
    known_files = {
        'docs/easy-hindi-reviews/juz-23-24-review/literal-cases.json',
        'docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/literal-cases.json',
        'docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/reverse-cases.json',
        'docs/easy-hindi-reviews/juz-24-deep-review-2026-12-08/note-cases.json',
    }
    assert set(contract['files']) == known_files, 'Only four immutable Para 24 fixture files may transition'
    assert len(contract['transitions']) == 18, 'Exactly 18 inherited assertions were independently reconciled'
    relative = path.relative_to(ROOT).as_posix()
    if relative not in known_files:
        return rows
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Historical Para 24 fixture bytes changed'
    result, seen = copy.deepcopy(rows), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file in known_files, 'Unreviewed Para 24 fixture path'
        identity, before, after, index = item['identity'], item['before'], item['after'], item['index']
        assert identity == {'ref': before['ref'], 'word': before.get('word')}, 'Inherited fixture identity changed'
        assert (39, 32) <= tuple(map(int, identity['ref'].split(':'))) < (41, 47), 'Transition outside Para 24'
        assert after['ref'] == identity['ref'] and item['reason'].strip(), 'Missing transition identity or reason'
        if after.get('word') != identity['word']:
            assert item['file'] == 'reverse-cases.json' and identity == {'ref': '39:61', 'word': 1} and after['word'] == 3, 'Only the reviewed correlative reverse owner may migrate'
        assert type(index) is int and index >= 0 and (file, index) not in seen, 'Duplicate or invalid transition index'
        seen.add((file, index))
        if file != relative:
            continue
        assert index < len(rows) and rows[index] == before, 'Exact historical Para 24 predecessor differs'
        result[index] = copy.deepcopy(after)
    assert len(result) == len(rows), 'A transition must not remove an inherited assertion'
    return result


def para25_fresh_reviewed_fixture_rows(path, raw, rows):
    """Replay three exact Para 25 assertions while preserving historical fixture bytes."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-25-fresh-reread-2026-12-09'
    contract = json.loads((audit / 'native-fixture-transitions.json').read_text())
    assert contract['baselineCommit'] == 'ae01510318a6ddf82c4bb7d3606fd6d9842864d8', 'Unknown Para 25 fixture baseline'
    assert contract['appliesAfter'] == 'juz-27-fresh-reread-2026-12-09/native-fixture-transition-cases.json', 'All older overlays must remain active'
    known_file = 'docs/easy-hindi-reviews/juz-25-26-review/literal-cases.json'
    assert set(contract['files']) == {known_file}, 'Only the reviewed immutable literal file may transition'
    assert len(contract['transitions']) == 3, 'Exactly three earlier assertions were independently reconciled'
    relative = path.relative_to(ROOT).as_posix()
    if relative != known_file:
        return rows
    raw = para26_literal_predecessor(raw)
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Historical Para 25/26 fixture bytes changed'
    expected = {11: {'ref': '41:49', 'word': 10}, 12: {'ref': '41:49', 'word': 11}, 55: {'ref': '42:11', 'word': 9}}
    result, seen = copy.deepcopy(rows), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file == known_file, 'Unreviewed Para 25 fixture path'
        identity, before, after, index = item['identity'], item['before'], item['after'], item['index']
        assert type(index) is int and index in expected and index not in seen, 'Duplicate or unreviewed Para 25 fixture index'
        seen.add(index)
        assert identity == expected[index] == {'ref': before['ref'], 'word': before['word']}, 'Para 25 predecessor identity changed'
        assert after['ref'] == identity['ref'] and after['word'] == identity['word'], 'A corrected selection must retain its Arabic identity'
        assert 'kind' not in after and after['pieces'] and item['reason'].strip(), 'Missing exact corrected selection or review reason'
        assert index < len(rows) and rows[index] == before, 'The immutable predecessor no longer matches its exact reviewed row'
        result[index] = copy.deepcopy(after)
    assert seen == set(expected) and len(result) == len(rows), 'All three transitions must preserve every inherited case'
    return result


def para26_literal_predecessor(raw, *, predecessor_raw=None, migrations_raw=None):
    """Authenticate the exact Para 26 successor before checking Para 25's old seal.

    Only the bytes used for the historical digest are restored. The caller's
    live rows retain every reviewed Para 26 correction and Para 25 overlay.
    """
    integration = ROOT / 'docs/easy-hindi-reviews/juz-26-main-integration-2026-12-09'
    review = ROOT / 'docs/easy-hindi-reviews/juz-26-deep-review-2026-12-09'
    predecessor_raw = ((integration / 'para25-literal-predecessor.json').read_bytes()
                       if predecessor_raw is None else predecessor_raw)
    migrations_raw = ((review / 'fixture-migrations.json').read_bytes()
                      if migrations_raw is None else migrations_raw)
    assert hashlib.sha256(raw).hexdigest() == '92eaae844ff6b88a71c8ff4cf04652f948b0e54cb8884f4e6e3b2a0d4d2c7c40', 'Exact reviewed Para 26 literal bytes changed'
    assert hashlib.sha256(predecessor_raw).hexdigest() == '34fec54273033dee5225098db4a825c5f64694ece0386adc257c3f906ffbda35', 'Authenticated Para 25 literal predecessor changed'
    assert hashlib.sha256(migrations_raw).hexdigest() == '72de4292f0686ee76e26a8f1d919ce20055bcad83e8dbc8d630e1d28bb5dcfd5', 'Sealed Para 26 migration receipt changed'
    predecessor, actual, migrations = map(json.loads, (predecessor_raw, raw, migrations_raw))
    assert len(migrations) == 85 and len(predecessor) == len(actual), 'Review migration or fixture inventory changed'
    expected, seen = copy.deepcopy(predecessor), set()
    for item in migrations:
        if item['file'] != 'literal-cases.json':
            continue
        assert item['directory'] == 'juz-25-26-review', 'Unreviewed literal migration path'
        index, identity, before, after = item['index'], item['identity'], item['before'], item['after']
        assert type(index) is int and 0 <= index < len(expected) and index not in seen, 'Duplicate or invalid literal migration index'
        seen.add(index)
        assert identity == {'ref': before['ref'], 'word': before['word']} == {'ref': after['ref'], 'word': after['word']}, 'Literal migration changed its Arabic identity'
        assert (46, 1) <= tuple(map(int, identity['ref'].split(':'))) <= (51, 30), 'Literal migration is outside Para 26'
        assert item['reason'].strip() and before != after, 'Literal migration needs its reviewed correction and reason'
        assert expected[index] == before, 'Literal predecessor differs from its exact reviewed row'
        expected[index] = copy.deepcopy(after)
    assert len(seen) == 46 and expected == actual, 'The complete literal fixture must equal the exact 46 reviewed migrations'
    return predecessor_raw


def fresh_reviewed_fixture_rows(path, raw, rows):
    """Replay the five-row reread only after every older assertion was checked."""
    audit = ROOT / 'docs/easy-hindi-reviews/juz-27-fresh-reread-2026-12-09'
    contract = json.loads((audit / 'native-fixture-transition-cases.json').read_text())
    assert contract['baselineCommit'] == '78d1f837bf302a1491d2b22427d06a97987ff960', 'Unknown fresh fixture baseline'
    assert contract['appliesAfter'] == 'juz-27-second-review-2026-12-08/native-fixture-transition-cases.json', 'Fresh fixtures must follow the second review'
    known_files = {
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/literal-cases.json',
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/reverse-cases.json',
        'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06/note-cases.json',
    }
    assert set(contract['files']) == known_files, 'Only three immutable fixture files have fresh transitions'
    assert len(contract['transitions']) == 16, 'Exactly sixteen fresh assertions were independently reviewed'
    relative = path.relative_to(ROOT).as_posix()
    if relative not in known_files:
        return rows
    assert hashlib.sha256(raw).hexdigest() == contract['files'][relative], 'Fresh reread cannot edit historical fixture bytes'
    result, seen = copy.deepcopy(rows), set()
    for item in contract['transitions']:
        file = f'docs/easy-hindi-reviews/{item["directory"]}/{item["file"]}'
        assert file in known_files, 'Unreviewed fresh fixture path'
        identity, before, after, index = item['identity'], item['before'], item['after'], item['index']
        assert identity == {'ref': before['ref'], 'word': before['word']}, 'Fresh fixture identity changed'
        assert identity['ref'] in {'56:79', '56:89', '57:21'}, 'Fresh fixture transition outside changed selections'
        assert after['ref'] == identity['ref'] and item['reason'].strip(), 'Missing fresh transition identity/reason'
        assert 'kind' not in after and type(after.get('word')) is int, 'Fresh cases retain a local Arabic target'
        if after['word'] != identity['word']:
            assert item['file'] == 'reverse-cases.json' and index in {389, 390} and identity == {'ref': '56:79', 'word': 1} and after['word'] == 3, 'Only the reviewed exclusive-word reverse target changes from la to illa'
        assert type(index) is int and index >= 0 and (file, index) not in seen, 'Duplicate/invalid fresh fixture transition'
        seen.add((file, index))
        if file != relative:
            continue
        assert index < len(rows) and rows[index] == before, 'Fresh predecessor must exactly match the post-second-review assertion'
        result[index] = copy.deepcopy(after)
    assert len(result) == len(rows), 'Fresh reread must retain every inherited case'
    return result


class AlignmentReleaseGate(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.canonical = canonical_words()

    def fixture(self):
        marked = '{2}हम{1} सिर्फ़ तेरी{2} इबादत करते हैं{3} और सिर्फ़ तुझसे{4} मदद माँगते हैं।'
        clause = parse_clause(marked, 1, 4)
        clause.update(startWord=1, endWord=4, connector=None,
                      note='इबादत और मदद के लिए हम अल्लाह ही की ओर लौटते हैं।')
        return {'ref':'1:5', 'fullAyahEasy':clause['clauseHindi'],
                'teacherSummary':'हम सिर्फ़ अल्लाह की इबादत करते हैं और उससे मदद माँगते हैं।',
                'clauses':[clause]}

    def test_arabic_body_excludes_prefatory_bismillah(self):
        self.assertEqual(len(self.canonical['1:1']), 4)
        self.assertEqual(len(self.canonical['7:1']), 1)
        self.assertEqual(len(self.canonical['8:1']), 18)
        self.assertEqual(len(self.canonical['9:1']), 9)
        self.assertEqual(len(self.canonical['8:6']), 12)
        self.assertEqual(len(self.canonical['20:1']), 1)

    def test_continuation_can_identify_an_earlier_word_beyond_the_previous_ayah(self):
        check_continuation('Q:16:5:W:2', '16:8', self.canonical, 'बनाए', '16:8')
        for target in ('Q:15:5:W:2', 'Q:16:8:W:2', 'Q:16:9:W:2', 'Q:16:5:W:99'):
            with self.subTest(target=target), self.assertRaises(InvalidContent):
                check_continuation(target, '16:8', self.canonical, 'बनाए', '16:8')

    def test_previous_extension_keeps_all_1010_ayahs_through_taha(self):
        # A stale ten-surah scope can otherwise pass every old alignment test.
        extension = {ref for ref in self.canonical if 11 <= int(ref.split(':')[0]) <= 20}
        self.assertEqual(len(extension), 1010)
        for surah, last in ((11,123),(12,111),(13,43),(14,52),(15,99),
                            (16,128),(17,111),(18,110),(19,98),(20,135)):
            self.assertIn(f'{surah}:1', extension)
            self.assertIn(f'{surah}:{last}', extension)
            self.assertNotIn(f'{surah}:{last+1}', self.canonical)

    def test_previous_extension_keeps_all_986_ayahs_through_rum(self):
        # Both ends of every new surah must participate in the release gate.
        extension = {ref for ref in self.canonical if 21 <= int(ref.split(':')[0]) <= 30}
        self.assertEqual(len(extension), 986)
        for surah, last in ((21,112),(22,78),(23,118),(24,64),(25,77),
                            (26,227),(27,93),(28,88),(29,69),(30,60)):
            self.assertIn(f'{surah}:1', extension)
            self.assertIn(f'{surah}:{last}', extension)
            self.assertNotIn(f'{surah}:{last+1}', self.canonical)

    def test_complete_quran_reaches_nas_without_missing_final_extension(self):
        # A stale partial scope otherwise passes the earlier range checks.
        extension = {ref for ref in self.canonical if int(ref.split(':')[0]) >= 31}
        self.assertEqual(len(self.canonical), 6236)
        self.assertEqual(len(extension), 2767)
        self.assertEqual({int(ref.split(':')[0]) for ref in extension}, set(range(31, 115)))
        self.assertEqual(sum(len(self.canonical[ref]) for ref in extension), 24618)
        self.assertEqual(sum(map(len, self.canonical.values())), 77433)
        self.assertIn('31:1', extension)
        self.assertIn('114:6', extension)
        self.assertNotIn('114:7', self.canonical)
        self.assertNotIn('115:1', self.canonical)

    def test_split_hindi_realization_and_reordering_are_valid(self):
        row = self.fixture()
        self.assertEqual(check_row(row, self.canonical)['groups'], 4)
        target_ids = [part[0] for part in row['clauses'][0]['hindi']]
        self.assertEqual(target_ids, [2, 1, 2, 3, 4])
        check_row(expanded(row, self.canonical[row['ref']]), self.canonical)

    def test_pending_is_never_release_ready_by_default(self):
        row = self.fixture()
        del row['clauses'][0]['links']; del row['clauses'][0]['hindi']
        with self.assertRaisesRegex(InvalidContent, 'alignment not authored'):
            check_row(row, self.canonical)
        self.assertEqual(check_row(row, self.canonical, allow_pending=True)['pendingClauses'], 1)

    def test_source_word_cannot_disappear(self):
        row = self.fixture(); row['clauses'][0]['links'].pop()
        with self.assertRaisesRegex(InvalidContent, 'omit final'):
            check_row(row, self.canonical)

    def test_source_groups_cannot_overlap(self):
        row = self.fixture(); row['clauses'][0]['links'][0][1] = 2
        with self.assertRaisesRegex(InvalidContent, 'overlap'):
            check_row(row, self.canonical)

    def test_unknown_hindi_link_is_rejected(self):
        row = self.fixture(); row['clauses'][0]['hindi'][0][0] = 99
        with self.assertRaisesRegex(InvalidContent, 'unknown or cross-clause'):
            check_row(row, self.canonical)

    def test_displayed_text_must_reconstruct_exactly(self):
        row = self.fixture(); row['clauses'][0]['hindi'][0][1] = 'तुम'
        with self.assertRaisesRegex(InvalidContent, 'reconstruct'):
            check_row(row, self.canonical)
        row = self.fixture(); row['fullAyahEasy'] += ' और भी।'
        with self.assertRaisesRegex(InvalidContent, 'reconstruct fullAyahEasy'):
            check_row(row, self.canonical)

    def test_reviewer_marker_is_rejected_even_when_reading_text_reconstructs(self):
        # A malformed shared-owner marker actually leaked into 69:33. All
        # source IDs and paragraph/span reconstruction still passed the gate.
        clause = parse_clause(
            '{1}बेशक वह {6}महान {5}अल्लाह पर {4}ईमान {3}नहीं {4}रखता {2}था,', 1, 6)
        clause.update(startWord=1, endWord=6, connector=None,
                      note='वह महान अल्लाह पर ईमान नहीं रखता था।')
        row = {'ref':'69:33', 'fullAyahEasy':clause['clauseHindi'],
               'teacherSummary':'वह महान अल्लाह पर ईमान नहीं रखता था।',
               'clauses':[clause]}
        check_row(row, self.canonical)
        check_row(expanded(copy.deepcopy(row), self.canonical[row['ref']]), self.canonical)

        clause['hindi'][0][1] = 'बेशक {1+2+4}वह '
        clause['clauseHindi'] = ''.join(part[1] for part in clause['hindi'])
        row['fullAyahEasy'] = clause['clauseHindi']
        for form in ('compact', 'expanded'):
            with self.subTest(form=form):
                candidate = (copy.deepcopy(row) if form == 'compact' else
                             expanded(copy.deepcopy(row), self.canonical[row['ref']]))
                candidate_clause = candidate['clauses'][0]
                fragments = ([part[1] for part in candidate_clause['hindi']] if form == 'compact'
                             else [part['text'] for part in candidate_clause['hiTokens']])
                self.assertEqual(''.join(fragments), candidate_clause['clauseHindi'])
                self.assertEqual(candidate_clause['clauseHindi'], candidate['fullAyahEasy'])
                with self.assertRaisesRegex(InvalidContent, 'reviewer word-link marker'):
                    check_row(candidate, self.canonical)

    def test_expanded_arabic_text_cannot_be_normalized_or_replaced(self):
        row = self.fixture(); out = expanded(row, self.canonical[row['ref']])
        out['clauses'][0]['arTokens'][0]['text'] = 'اياك'
        with self.assertRaisesRegex(InvalidContent, 'canonical'):
            check_row(out, self.canonical)

    def test_expanded_colors_and_target_groups_must_agree(self):
        row = self.fixture(); out = expanded(row, self.canonical[row['ref']])
        out['clauses'][0]['hiTokens'][0]['color'] = '#FFFFFF'
        with self.assertRaisesRegex(InvalidContent, 'colors differ'):
            check_row(out, self.canonical)
        out = expanded(row, self.canonical[row['ref']])
        out['clauses'][0]['hiTokens'][0]['wordIds'] = ['w3']
        with self.assertRaisesRegex(InvalidContent, 'wordIds do not match'):
            check_row(out, self.canonical)

    def test_reader_text_rejects_notes_and_heavy_words(self):
        for bad in ('तथा', 'निश्चय ही', '(यहाँ अर्थ)', '[12]',
                    '{1}अर्थ', '{1-3}अर्थ', '{1+2,4}अर्थ', '{1+2+4}अर्थ'):
            row = self.fixture(); row['teacherSummary'] = bad
            with self.assertRaises(InvalidContent):
                check_row(row, self.canonical)

    def test_markup_requires_coverage_even_when_text_looks_complete(self):
        with self.assertRaisesRegex(ValueError, 'omitted'):
            parse_clause('{2}हम इबादत करते हैं{3} और सिर्फ़ तुझसे{4} मदद माँगते हैं।', 1, 4)
        with self.assertRaisesRegex(ValueError, 'Conflicting definitions'):
            parse_clause('{1-2}हम तेरी इबादत करते हैं{1} तेरी{3-4} और तुझसे मदद माँगते हैं।', 1, 4)

    def test_learning_base_meanings_do_not_merge_different_vowels(self):
        self.assertEqual(lexical('مِنْ')[0], 'से या में से')
        self.assertEqual(lexical('مَنْ')[0], 'जो या कौन')
        self.assertIsNone(lexical('قُبُلًا'))
        self.assertIsNotNone(lexical('قَبْلِ'))

    def test_known_word_inside_group_does_not_claim_group_meaning_is_individual(self):
        marked = '{1-4}अल्लाह के नाम से, जो बहुत मेहरबान, बहुत रहम करने वाला है।'
        clause = parse_clause(marked, 1, 4)
        clause.update(startWord=1, endWord=4, connector=None, note='अल्लाह के नाम से शुरुआत है।')
        row = {'ref':'1:1','fullAyahEasy':clause['clauseHindi'],
               'teacherSummary':'अल्लाह के नाम से शुरुआत है।','clauses':[clause]}
        enrich(row, self.canonical['1:1'])
        out = expanded(row, self.canonical['1:1'])
        check_row(out, self.canonical)
        name = out['clauses'][0]['arTokens'][1]
        self.assertEqual(name['baseMeaning'], 'अल्लाह')
        self.assertEqual(name['meaningScope'], 'aligned_phrase')
        self.assertEqual(name['contextMeaning'], name['groupMeaning'])
        self.assertEqual(out['clauses'][0]['hiTokens'][0]['wordIds'], ['w1','w2','w3','w4'])

    def test_compact_group_preserves_reviewed_member_note_and_shared_gloss(self):
        assets = ROOT / 'app/src/main/assets/easy-hindi'
        # Para 1's fresh reading separates fa-qad / dalla in 2:108. Keep the
        # group-serialization regression on the genuine bayna-yadayhi idiom;
        # the old publication's exact 2:108 assertions still run in its
        # accepted-parent replay, and the new split has its own test below.
        row = json.loads((assets / '002.json').read_text())['verses']['97']
        clause = next(clause for clause in row['clauses'] if '14' in clause.get('wordMeanings', {}))
        target = next(link for link in clause['links'] if link[:2] == [14, 15])
        self.assertEqual(target[2], 'इससे पहले मौजूद')
        self.assertIn('दो शब्दों की अभिव्यक्ति', target[3])
        self.assertEqual(clause['wordMeanings']['14']['baseMeaning'], 'बीच')
        self.assertEqual(clause['wordMeanings']['15']['baseMeaning'], 'उसके दोनों हाथ')
        for member in ('14', '15'):
            self.assertEqual(clause['wordMeanings'][member]['contextMeaning'], 'इससे पहले मौजूद')
            self.assertIn('दोनों हाथों के बीच', clause['wordMeanings'][member]['teacherNote'])
        self.assertEqual(next(part for part in clause['hindi'] if part[1] == 'पहले की')[0], 14)

    def test_para_one_result_particle_and_straying_verb_have_precise_individual_links(self):
        row = json.loads((ROOT / 'app/src/main/assets/easy-hindi/002.json').read_text())['verses']['108']
        clause = next(clause for clause in row['clauses'] if any(link[:2] == [15, 15] for link in clause['links']))
        particle = next(link for link in clause['links'] if link[:2] == [15, 15])
        verb = next(link for link in clause['links'] if link[:2] == [16, 16])
        self.assertEqual(particle[2], 'यक़ीनन')
        self.assertEqual(particle[4], 'तो बेशक')
        self.assertIn('यह वह सर्वनाम या भटकने की क्रिया नहीं है', particle[3])
        self.assertEqual(verb[2], 'वह भटक गया')
        self.assertIn('ज़ोर पिछले فَقَدْ से आता है', verb[3])
        self.assertEqual([part[1].strip().rstrip('।') for part in clause['hindi'] if part[0] == 15], ['यक़ीनन'])
        self.assertEqual([part[1].strip().rstrip('।') for part in clause['hindi'] if part[0] == 16], ['वह', 'भटक गया'])

    def test_first_two_paras_clause_notes_follow_the_displayed_range(self):
        pack = json.loads((ROOT / 'app/src/main/assets/easy-hindi/002.json').read_text())
        prefix = 'इस हिस्से को साथ पढ़ो: '
        for number in range(1, 253):
            for clause in pack['verses'][str(number)]['clauses']:
                if clause['note'].startswith(prefix):
                    with self.subTest(ayah=number, start=clause['links'][0][0]):
                        self.assertEqual(clause['note'][len(prefix):],
                                         ''.join(part[1] for part in clause['hindi']))
        first, second = pack['verses']['79']['clauses'][-2:]
        self.assertEqual((first['links'][0][0], first['links'][-1][1]), (16, 20))
        self.assertEqual((second['links'][0][0], second['links'][-1][1]), (21, 24))
        self.assertIn('लिखने', first['note'])
        self.assertIn('कमाई', second['note'])

    def test_juz_ten_has_word_meanings_and_only_reviewed_neutral_hindi(self):
        assets = ROOT / 'app/src/main/assets/easy-hindi'
        # Supplied Hindi connectors have no Arabic lexical owner. Reuse the
        # hand-reviewed exact inventory, never infer exceptions from the assets.
        reviewed = json.loads((ROOT / 'docs/easy-hindi-reviews/'
                               'juz-08-10-final-audit-2026-12-07/neutral-cases.json').read_text())
        expected_neutral = [(case['ref'], case['clauseStart'], case['text'])
                            for case in reviewed
                            if (8, 41) <= tuple(map(int, case['ref'].split(':'))) <= (9, 92)]
        actual_neutral = []
        for surah, first, last in ((8, 41, 75), (9, 1, 92)):
            verses = json.loads((assets / f'{surah:03d}.json').read_text())['verses']
            source_rows = json.loads((ROOT / 'source-vault/easy-hindi' /
                                      f'surah-{surah:03d}.json').read_text())
            source_clauses = {row['ref']: row['clauses'] for row in source_rows}
            for number in range(first, last + 1):
                ref = f'{surah}:{number}'
                with self.subTest(ref=ref):
                    for clause in verses[str(number)]['clauses']:
                        # Reader clauses can split an authored clause, as at 9:38.
                        # The independent fixture records the authored coordinate.
                        clause_first = min(link[0] for link in clause['links'])
                        clause_last = max(link[1] for link in clause['links'])
                        containing = [source for source in source_clauses[ref]
                                      if source['startWord'] <= clause_first
                                      and clause_last <= source['endWord']]
                        self.assertEqual(len(containing), 1, (ref, clause_first, clause_last))
                        source_start = containing[0]['startWord']
                        for owner, fragment, *_ in clause['hindi']:
                            if any(ch.isalpha() or ch.isdigit() for ch in fragment):
                                if owner == 0:
                                    target = (ref, source_start, fragment)
                                    self.assertIn(target, expected_neutral)
                                    actual_neutral.append(target)
                                else:
                                    self.assertGreater(owner, 0, fragment)
                        for start, end, gloss, lesson, base in clause['links']:
                            self.assertTrue(base.strip())
                            if start < end:
                                self.assertTrue(lesson.strip())
                                for pos in range(start, end + 1):
                                    member = clause['wordMeanings'][str(pos)]
                                    self.assertTrue(member['baseMeaning'].strip())
                                    self.assertTrue(member['contextMeaning'].strip())
        self.assertCountEqual(actual_neutral, expected_neutral,
                              'Only the exact reviewed supplied fragments may be neutral')

    def focused_juz_rows(self):
        """Walk the four reviewed paras separately, loading at most one surah."""
        metadata = (ROOT/'source-vault/tanzil/quran-data.js').read_text()
        section = metadata.split('QuranData.Juz = [', 1)[1].split('];', 1)[0]
        starts = [tuple(map(int, match))
                  for match in re.findall(r'\[(\d+),\s*(\d+)\]', section)]
        for juz in range(17, 21):
            first, stop = starts[juz-1], starts[juz]
            last_surah = stop[0] if stop[1] > 1 else stop[0]-1
            for surah in range(first[0], last_surah+1):
                path = ROOT/f'app/src/main/assets/easy-hindi/{surah:03}.json'
                verses = json.loads(path.read_text())['verses']
                for number in sorted(map(int, verses)):
                    if first <= (surah, number) < stop:
                        yield juz, f'{surah}:{number}', verses[str(number)]

    def test_focused_juz_seventeen_to_twenty_follow_tanzil_boundaries(self):
        expected = {
            17: ('21:1', '22:78', 190, 2443, 8),
            18: ('23:1', '25:20', 202, 2641, 12),
            19: ('25:21', '27:55', 339, 2611, 8),
            20: ('27:56', '29:45', 171, 2554, 8),
        }
        observed = {}
        for juz, ref, _ in self.focused_juz_rows():
            item = observed.setdefault(juz, [ref, ref, 0, 0, 0])
            item[1] = ref
            item[2] += 1
            item[3] += len(self.canonical[ref])
            item[4] += 4 if ref.endswith(':1') else 0
        self.assertEqual({juz: tuple(row) for juz, row in observed.items()}, expected)

    def test_focused_juz_seventeen_to_twenty_link_all_spoken_word_meanings(self):
        # Para18 repeats an actual previous-ayah verb. Para20's three supplied
        # narrative verbs and eight supplied remembrance verbs stay neutral.
        # Para19 also has three supplied remembrance verbs without a written
        # Arabic verb. These cases and its five actual continuations each have
        # separate, exact closed inventories and visible explanations.
        expected_continuations = [('23:20', 'हमने बनाया ', 'Q:23:19:W:1')]
        actual_continuations = []
        implied = {
            ('26:10', 'याद करो'),
            ('27:7', 'याद करो'),
            ('27:54', 'याद करो,'),
            ('27:83', 'याद करो'),
            ('27:87', 'याद करो'),
            ('28:62', 'याद करो'),
            ('28:65', 'याद करो'),
            ('28:74', 'याद करो'),
            ('28:76', 'याद करो,'),
            ('29:16', 'याद करो,'),
            ('29:28', 'याद करो,'),
            ('29:36', 'भेजा।'),
            ('29:38', 'तबाह किया।'),
            ('29:39', 'तबाह किया।'),
        }
        observed = []
        continuations = []
        for juz, ref, row in self.focused_juz_rows():
            for clause in row['clauses']:
                for owner, fragment, *extra in clause['hindi']:
                    if any(unicodedata.category(ch)[0] in 'LMN' for ch in fragment):
                        with self.subTest(juz=juz, ref=ref, fragment=fragment):
                            if owner == 0 and extra:
                                self.assertEqual(len(extra), 1)
                                if juz == 18:
                                    target = (ref, fragment, extra[0])
                                    self.assertIn(target, expected_continuations)
                                    actual_continuations.append(target)
                                else:
                                    self.assertEqual(juz, 19)
                                    continuations.append((ref, fragment.strip(), extra[0]))
                            elif owner == 0:
                                self.assertIn((ref, fragment.strip()), implied)
                                self.assertIn('अलग अरबी शब्द', clause['note'])
                                observed.append((ref, fragment.strip()))
                            else:
                                self.assertGreater(owner, 0)
                if juz in (19, 20):
                    for first, last, *_ in clause['links']:
                        self.assertEqual(first, last, f'{ref} must link one Arabic word at a time')
        self.assertCountEqual(actual_continuations, expected_continuations)
        self.assertCountEqual(observed, implied)
        self.assertCountEqual(continuations, [
            ('26:30', 'मुझे क़ैद करोगे', 'Q:26:29:W:6'),
            ('26:58', 'से', 'Q:26:57:W:2'),
            ('26:134', 'से', 'Q:26:133:W:2'),
            ('26:148', 'में,', 'Q:26:147:W:1'),
            ('26:219', 'देखता है।', 'Q:26:218:W:2'),
        ])

    def test_para_twenty_dialogue_and_dependent_clauses_continue_across_ayahs(self):
        rows = {ref: row for juz, ref, row in self.focused_juz_rows() if juz == 20}
        for first, next_ref, continuation in (
                ('27:91', '27:92', 'और यह कि'),
                ('28:30', '28:31', 'और यह कि'),
                ('28:31', '28:32', 'अपना हाथ'),
                ('28:33', '28:34', 'और मेरे भाई'),
                ('28:76', '28:77', 'अल्लाह ने'),
                ('29:16', '29:17', 'अल्लाह को छोड़कर'),
                ('29:28', '29:29', 'क्या तुम'),
                ('29:33', '29:34', 'हम इस बस्ती')):
            with self.subTest(first=first, next_ref=next_ref):
                opening = rows[first]['fullAyahEasy']
                resumed = rows[next_ref]['fullAyahEasy']
                self.assertGreater(opening.rfind('“'), opening.rfind('”'))
                self.assertTrue(resumed.startswith(continuation))
                self.assertIn('”', resumed)
                if '“' in resumed:
                    self.assertLess(resumed.index('”'), resumed.index('“'))
        for first, next_ref, continuation in (
                ('27:83', '27:84', 'यहाँ तक कि'),
                ('28:5', '28:6', 'और उस देश में')):
            with self.subTest(first=first, next_ref=next_ref):
                self.assertTrue(rows[first]['fullAyahEasy'].endswith(','))
                self.assertTrue(rows[next_ref]['fullAyahEasy'].startswith(continuation))

    def test_focused_juz_seventeen_to_twenty_phrase_members_keep_own_meanings(self):
        for juz, ref, row in self.focused_juz_rows():
            for clause in row['clauses']:
                meanings = clause.get('wordMeanings', {})
                for first, last, gloss, note, base in clause['links']:
                    with self.subTest(juz=juz, ref=ref, first=first, last=last):
                        self.assertTrue(gloss.strip())
                        self.assertTrue(base.strip())
                        self.assertTrue(note.strip())
                        if first == last:
                            continue
                        for position in range(first, last+1):
                            member = meanings.get(str(position))
                            self.assertIsNotNone(member, f'{ref}:W:{position}')
                            for field in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                                self.assertTrue(member.get(field, '').strip(),
                                                f'{ref}:W:{position} missing {field}')

    def test_fatiha_notes_attach_to_the_selected_word(self):
        verses = json.loads((ROOT / 'app/src/main/assets/fatiha-hindi.json').read_text())['verses']
        for clauses in verses.values():
            for clause in clauses:
                for first, last, gloss, note, *_ in clause['links']:
                    self.assertEqual(first, last)
                    self.assertTrue(note.strip())
        praise, _, sustainer, _ = verses['2'][0]['links']
        self.assertIn('तारीफ़', praise[3])
        self.assertIn('पालने', sustainer[3])
        self.assertNotEqual(praise[3], sustainer[3])

    def test_shared_hindi_preposition_points_to_both_arabic_occurrences(self):
        # One written हम can realize both Arabic plural verbs without adding
        # another Hindi subject or broadening either verb's other fragments.
        row = self.fixture()
        before = row['fullAyahEasy']
        row['clauses'][0]['hindi'][0].append([4])
        check_row(row, self.canonical)
        out = expanded(row, self.canonical[row['ref']])
        check_row(out, self.canonical)
        self.assertEqual(out['fullAyahEasy'], before)
        self.assertEqual(out['clauses'][0]['hiTokens'][0]['sharedLinkIds'], ['w4'])
        self.assertEqual(out['clauses'][0]['hiTokens'][0]['sharedWordIds'], ['w4'])
        self.assertEqual(out['clauses'][0]['hiTokens'][0]['linkId'], 'w2')
        self.assertEqual([t['text'].strip() for t in out['clauses'][0]['hiTokens']
                          if t['linkId'] == 'w4' or 'w4' in t.get('sharedLinkIds', [])],
                         ['हम', 'मदद माँगते हैं।'])

    def test_invalid_shared_hindi_owners_are_rejected(self):
        for aliases in ([], [2], [4,4], [99], [0], [True], ['4'], [4.0], None):
            row = self.fixture()
            row['clauses'][0]['hindi'][0].append(aliases)
            with self.subTest(aliases=aliases), self.assertRaises(InvalidContent):
                check_row(row, self.canonical)
        row = self.fixture()
        row['clauses'][0]['hindi'][0] = [0, 'हम', [4]]
        with self.assertRaisesRegex(InvalidContent, 'shared Hindi span'):
            check_row(row, self.canonical)

    def test_alias_only_owner_is_covered_and_export_cannot_drop_it(self):
        row = self.fixture()
        # A Hindi phrase can have a primary and a second owner without a
        # second written occurrence. This fixture checks coverage, not meaning.
        clause = row['clauses'][0]
        clause['hindi'][1] = [2, clause['hindi'][1][1], [1]]
        check_row(row, self.canonical)
        out = expanded(row, self.canonical[row['ref']])
        check_row(out, self.canonical)
        del out['clauses'][0]['hiTokens'][1]['sharedWordIds']
        with self.assertRaisesRegex(InvalidContent, 'shared word IDs'):
            check_row(out, self.canonical)

    def test_shared_hindi_span_prevents_cross_clause_split(self):
        row = self.fixture()
        clause = parse_clause('{1}तेरी {2}हम इबादत करते हैं। {3}और तुझसे {4}मदद माँगते हैं।', 1, 4)
        clause.update(startWord=1, endWord=4, connector=None, note='दोनों क्रियाओं में हम शामिल है।')
        # The first sentence's subject is also owned by the second verb.
        clause['hindi'][1:2] = [[2, 'हम ', [4]], [2, 'इबादत करते हैं। ']]
        row['clauses'] = [clause]
        row['fullAyahEasy'] = clause['clauseHindi']
        before = row['fullAyahEasy']
        refine(row)
        self.assertEqual(len(row['clauses']), 1)
        self.assertEqual(row['fullAyahEasy'], before)
        check_row(row, self.canonical)

    def test_shared_attribute_words_do_not_invent_the_subject(self):
        # 7:109 describes a magician as alim; 9:128 describes the Messenger as rahim.
        # A lexical note must not silently replace either subject with Allah.
        for form in ('عَلِيمٌ', 'رَّحِيمٌ', 'حَلِيمٌ'):
            base, note = lexical(form)
            self.assertNotIn('अल्लाह', note)
            self.assertNotEqual(base, 'सब जानने वाला')

    def test_reviewed_popup_meanings_in_the_android_pack(self):
        cases = [(11, 119, 13, 'जिन्न'), (12, 26, 13, 'फाड़ी गई'),
                 (12, 27, 4, 'फाड़ी गई'), (12, 28, 4, 'फाड़ी गई'),
                 (17, 7, 11, 'दूसरा या बाद वाला')]
        assets = ROOT / 'app/src/main/assets/easy-hindi'
        for surah, ayah, word, base in cases:
            pack = json.loads((assets / f'{surah:03}.json').read_text())
            row = pack['verses'][str(ayah)]
            with self.subTest(surah=surah, ayah=ayah, word=word):
                link = next(link for clause in row['clauses'] for link in clause['links']
                            if link[0] <= word <= link[1])
                self.assertEqual(link[4], base)

    def test_reviewed_hindi_keeps_the_referent_and_the_object(self):
        cases = [(20, 39, 'फिर संदूक को नदी में डाल दो'),
                 (24, 43, 'ओलों के पहाड़ों से ओले उतारता है')]
        assets = ROOT / 'app/src/main/assets/easy-hindi'
        for surah, ayah, phrase in cases:
            pack = json.loads((assets / f'{surah:03}.json').read_text())
            with self.subTest(surah=surah, ayah=ayah):
                self.assertIn(phrase, pack['verses'][str(ayah)]['fullAyahEasy'])

    def test_reviewed_god_name_links_do_not_absorb_human_subjects(self):
        # A paragraph can be correct while tapping Allah wrongly teaches वे/तुम.
        # This catches the actual data error found in the first ten juz.
        pronoun = re.compile(r'(?<!\S)(?:वे|वह|तुम|हम|हमने|तुमने|उन्होंने)(?!\S)')
        for surah in range(2, 10):
            rows = json.loads((ROOT/f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
            for row in rows:
                if surah == 9 and int(row['ref'].split(':')[1]) > 92:
                    continue
                for clause in row['clauses']:
                    for first, last, gloss, *notes in clause['links']:
                        if first == last and key(self.canonical[row['ref']][first-1]) in {'الله','والله','بالله','لله'}:
                            with self.subTest(ref=row['ref'], word=first):
                                self.assertIsNone(pronoun.search(gloss), gloss)

    def test_juz20_30_popup_homographs_keep_the_reviewed_context(self):
        # Stripping Arabic vowels conflates jinn/Paradise and there/then; a
        # generic worldly-life note also cannot describe the nearest sky.
        # Check both export tokens and the singleton Android popups that ship.
        cases = [(32,13,14,'जिन्न'), (37,158,4,'जिन्न'),
                 (37,158,8,'जिन्न'), (114,6,2,'जिन्न'),
                 (37,6,4,'क़रीब'), (41,12,13,'क़रीबी'), (67,5,4,'क़रीबी'),
                 (68,17,6,'बाग़'), (76,20,3,'वहाँ'), (81,21,2,'वहाँ')]
        for surah, ayah, word, meaning in cases:
            rows = json.loads((ROOT/f'data/easy-hindi/{surah:03}.json').read_text())
            tokens = [t for c in rows[ayah-1]['clauses'] for t in c['arTokens']]
            token = next(t for t in tokens if t['id'] == f'w{word}')
            pack = json.loads((ROOT/f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())
            link = next(l for c in pack['verses'][str(ayah)]['clauses'] for l in c['links']
                        if l[0] <= word <= l[1])
            with self.subTest(ref=f'{surah}:{ayah}', word=word):
                self.assertIn(meaning, token['baseMeaning'])
                if link[0] == link[1]:
                    self.assertIn(meaning, link[4])
                    self.assertEqual(link[3], token['teacherNote'])
                if meaning == 'वहाँ':
                    self.assertNotIn('अगला पड़ाव', token['teacherNote'])
                if meaning == 'जिन्न':
                    self.assertNotIn('हमेशा के अच्छे ठिकाने', token['teacherNote'])

    def test_juz20_30_context_notes_do_not_turn_statements_into_addresses(self):
        statements = [(34,26,4),(35,34,9),(36,16,2),(41,14,16),(41,30,4),
                      (42,15,20),(43,14,3),(46,13,4),(68,32,9),(72,3,4),(76,10,4)]
        for surah, ayah, word in statements:
            pack = json.loads((ROOT/f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())
            link = next(l for c in pack['verses'][str(ayah)]['clauses'] for l in c['links']
                        if l[0] == l[1] == word)
            with self.subTest(ref=f'{surah}:{ayah}', word=word):
                self.assertNotIn('दुआ में', link[3])
                self.assertIn('हमारा', link[4])
        # Actual direct addresses continue to carry the original prayer note.
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/060.json').read_text())
        link = next(l for c in pack['verses']['5']['clauses'] for l in c['links']
                    if l[0] == l[1] == 1)
        self.assertIn('दुआ में', link[3])

    def test_luqman_phrase_members_all_have_individual_meanings(self):
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/031.json').read_text())
        groups = members = 0
        for verse in pack['verses'].values():
            for clause in verse['clauses']:
                meanings = clause.get('wordMeanings', {})
                for first, last, *_ in clause['links']:
                    if first == last:
                        continue
                    groups += 1
                    for position in range(first, last + 1):
                        members += 1
                        member = meanings.get(str(position))
                        self.assertIsNotNone(member, f'missing 31 phrase member {position}')
                        self.assertTrue(member['baseMeaning'].strip())
                        self.assertTrue(member['contextMeaning'].strip())
                        self.assertTrue(member['teacherNote'].strip())
        self.assertEqual(groups, 0)
        self.assertEqual(members, 0)

        # The noun and resumptive pronoun in 31:33 have distinct Arabic
        # identities. Hindi expresses their common referent once; only the
        # noun owns the indefinite कोई, while बच्चा is shared with वह.
        clauses = pack['verses']['33']['clauses']
        cards = {link[0]: link for clause in clauses for link in clause['links']}
        self.assertEqual(cards[13][:3], [13, 13, 'कोई बच्चा'])
        self.assertEqual(cards[14][:3], [14, 14, 'वह'])
        self.assertEqual(cards[14][4], 'वह')
        self.assertTrue(any(part == [13, 'बच्चा ', [14]]
                            for clause in clauses for part in clause['hindi']))
        self.assertFalse(any(part[0] == 14 or (len(part) == 3 and isinstance(part[2], list)
                             and 14 in part[2]) for clause in clauses for part in clause['hindi']
                             if 'कोई' in part[1]))

        verse = pack['verses']['31']
        self.assertIn('बेशक इसमें ', verse['fullAyahEasy'])
        self.assertNotIn('बेशक इस में ', verse['fullAyahEasy'])
        joined = ''.join(segment[1] for clause in verse['clauses'] for segment in clause['hindi'])
        self.assertIn('बेशक इसमें ', joined)
        self.assertTrue(any(segment[0] == 15 and segment[1] == 'इस'
                            for clause in verse['clauses'] for segment in clause['hindi']))
        self.assertTrue(any(segment[0] == 14 and segment[1].startswith('में')
                            for clause in verse['clauses'] for segment in clause['hindi']))

    def test_sajdah_phrase_members_all_have_individual_meanings(self):
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/032.json').read_text())
        groups = members = 0
        for verse in pack['verses'].values():
            for clause in verse['clauses']:
                meanings = clause.get('wordMeanings', {})
                for first, last, *_ in clause['links']:
                    if first == last:
                        continue
                    groups += 1
                    for position in range(first, last + 1):
                        members += 1
                        member = meanings.get(str(position))
                        self.assertIsNotNone(member, f'missing 32 phrase member {position}')
                        self.assertTrue(member['baseMeaning'].strip())
                        self.assertTrue(member['contextMeaning'].strip())
                        self.assertTrue(member['teacherNote'].strip())
        self.assertEqual(groups, 0)
        self.assertEqual(members, 0)

        verse = pack['verses']['26']
        self.assertIn('बेशक इसमें ', verse['fullAyahEasy'])
        self.assertNotIn('बेशक इस में ', verse['fullAyahEasy'])
        joined = ''.join(segment[1] for clause in verse['clauses'] for segment in clause['hindi'])
        self.assertIn('बेशक इसमें ', joined)
        self.assertTrue(any(segment[0] == 15 and segment[1] == 'इस'
                            for clause in verse['clauses'] for segment in clause['hindi']))
        self.assertTrue(any(segment[0] == 14 and segment[1].startswith('में')
                            for clause in verse['clauses'] for segment in clause['hindi']))

        ma = next(link for clause in pack['verses']['9']['clauses']
                  for link in clause['links'] if link[:2] == [13, 13])
        self.assertEqual(ma[4], 'यहाँ कम पर ज़ोर')
        self.assertEqual(ma[2], 'कितना')
        self.assertIn('कितना कम', ma[3])

    def test_juz20_30_phrase_meanings_do_not_masquerade_as_one_word(self):
        # The focused review split these former groups into individual words.
        # Keep the original semantic guard: min is not the forgiveness verb,
        # and the cognate noun hajran is not the good-manner adjective.
        rows = json.loads((ROOT/'data/easy-hindi/071.json').read_text())
        row = next(row for row in rows if row['ref'] == '71:4')
        tokens = {t['id']:t for c in row['clauses'] for t in c['arTokens']}
        for word, base, context, note in (
            ('w1', 'वह माफ़ करे', 'अल्लाह माफ़ कर देगा', 'कर्ता अल्लाह है, नूह नहीं'),
            ('w2', 'तुम्हारे लिए', 'तुम्हारे', 'माफ़ी तुम्हारे लिए'),
            ('w3', 'से / में से', 'गुनाहों की माफ़ी का संबंध', 'अकेले इसका अर्थ गुनाह नहीं'),
            ('w4', 'तुम्हारे गुनाह', 'तुम्हारे गुनाह', 'गुनाहों का माफ़ी से संबंध मिन'),
        ):
            with self.subTest(ref='71:4', word=word):
                token = tokens[word]
                self.assertEqual(token['baseMeaning'], base)
                self.assertEqual(token['contextMeaning'], context)
                self.assertIn(note, token['teacherNote'])
                self.assertEqual(token['baseMeaningScope'], 'word')
                for field in ('groupId', 'meaningScope', 'groupMeaning'):
                    self.assertNotIn(field, token)
        self.assertNotIn('माफ़', tokens['w3']['baseMeaning'])
        hindi = {t['text'].strip():t for c in row['clauses'] for t in c['hiTokens']}
        for text, primary, shared in (
            ('तुम्हारे', 'w4', ['w2']),
            ('गुनाह', 'w4', ['w3']),
            ('माफ़ कर देगा', 'w1', []),
        ):
            with self.subTest(ref='71:4', hindi=text):
                self.assertEqual(hindi[text]['linkId'], primary)
                self.assertEqual(hindi[text].get('sharedLinkIds', []), shared)
                self.assertEqual(hindi[text].get('sharedWordIds', []), shared)

        rows = json.loads((ROOT/'data/easy-hindi/073.json').read_text())
        row = next(row for row in rows if row['ref'] == '73:10')
        tokens = {t['id']:t for c in row['clauses'] for t in c['arTokens']}
        for word, base, context, note in (
            ('w5', 'और उन्हें छोड़ दो', 'और उनसे दूरी बना लो', 'उनसे अलग होने का हुक्म'),
            ('w6', 'अलग होना / दूरी बनाना', 'दूरी', 'हज्र अलग होने या दूरी बनाने का काम'),
            ('w7', 'अच्छा / सुंदर', 'अच्छे ढंग से', 'व्यवहार अच्छा रहे'),
        ):
            with self.subTest(ref='73:10', word=word):
                token = tokens[word]
                self.assertEqual(token['baseMeaning'], base)
                self.assertEqual(token['contextMeaning'], context)
                self.assertIn(note, token['teacherNote'])
                self.assertEqual(token['baseMeaningScope'], 'word')
                for field in ('groupId', 'meaningScope', 'groupMeaning'):
                    self.assertNotIn(field, token)
        self.assertNotEqual(tokens['w6']['baseMeaning'], 'ढंग से')
        hindi = {t['text'].strip():t for c in row['clauses'] for t in c['hiTokens']}
        for text, primary, shared in (
            ('और उनसे', 'w5', []),
            ('दूरी', 'w6', []),
            ('अच्छे ढंग से', 'w7', []),
            ('बना लो।', 'w5', []),
        ):
            with self.subTest(ref='73:10', hindi=text):
                self.assertEqual(hindi[text]['linkId'], primary)
                self.assertEqual(hindi[text].get('sharedLinkIds', []), shared)
                self.assertEqual(hindi[text].get('sharedWordIds', []), shared)

    def test_juz20_keeps_both_deed_conditions_and_the_observation(self):
        # The old paragraph omitted the second explicit condition in 28:84,
        # and 28:23 lost the first وجد while retaining its surrounding scene.
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/028.json').read_text())
        self.assertIn('जो नेकी लेकर आएगा', pack['verses']['84']['fullAyahEasy'])
        self.assertIn('जो बुराई लेकर आएगा', pack['verses']['84']['fullAyahEasy'])
        self.assertIn('केवल', pack['verses']['84']['fullAyahEasy'])
        # The focused review consistently uses उसने in this narrative; the
        # explicit observation must still survive the wording change.
        self.assertIn('उसने देखा', pack['verses']['23']['fullAyahEasy'])

    def test_juz20_popups_keep_existing_teaching_explanations_after_group_splits(self):
        # Keep the original valid explanation on EVERY former group member.
        # Group boundaries may be corrected without hiding the old note on
        # any of the original tap targets. The native test verifies rendering.
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/029.json').read_text())
        cases = [
            (3, 6, 11, ('अल्लाह पहले अनजान',)),
            (11, 1, 6, ('अल्लाह पहले अनजान', 'ईमान का दिखावा')),
            (20, 11, 13, ('मरने के बाद फिर ज़िंदा',)),
        ]
        for ayah, first, last, explanations in cases:
            for word in range(first, last + 1):
                with self.subTest(ref=f'29:{ayah}', word=word):
                    clause = next(c for c in pack['verses'][str(ayah)]['clauses']
                                  if any(link[0] <= word <= link[1] for link in c['links']))
                    link = next(link for link in clause['links'] if link[0] <= word <= link[1])
                    member = clause.get('wordMeanings', {}).get(str(word), {})
                    visible = link[3] + '\n' + member.get('teacherNote', '')
                    for explanation in explanations:
                        self.assertIn(explanation, visible)

    def test_yusuf_master_meaning_and_emphasis_have_separate_packaged_targets(self):
        pack = json.loads((ROOT/'app/src/main/assets/easy-hindi/012.json').read_text())
        clauses = pack['verses']['23']['clauses']
        clause = next(c for c in clauses if any(a <= 17 <= b for a,b,*_ in c['links']))
        links = {link[0]: link for link in clause['links']}
        self.assertEqual(links[17][:3], [17, 17, 'मेरे मालिक ने'])
        self.assertEqual(links[17][4], 'मेरा मालिक')
        self.assertIn('जिसके घर यूसुफ़ रहते थे', links[17][3])
        self.assertIn('दूसरी व्याख्या रब को अल्लाह मानती है', links[17][3])
        self.assertEqual(links[16][:3], [16, 16, 'बेशक'])
        self.assertEqual(links[16][4], 'बेशक वह')
        for owner, expected in [(16, 'बेशक'), (17, 'मेरे मालिक ने')]:
            self.assertEqual(''.join(s[1] for s in clause['hindi'] if s[0] == owner).strip(), expected)

    def test_reviewed_verb_subjects_survive_clause_and_export_compilation(self):
        # Both directions of a tap use the same group. A subject must stay on its
        # verb after clause splitting/enrichment, not leak onto a nearby name.
        cases = [('3:157',2,'तुम'), ('5:106',32,'वे'), ('5:106',37,'हम'),
                 ('5:107',15,'वे'), ('5:107',22,'हमने'), ('9:61',12,'वे')]
        for ref, word, pronoun in cases:
            surah, ayah = map(int, ref.split(':'))
            source = json.loads((ROOT/f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())[ayah-1]
            row = enrich(refine(copy.deepcopy(source)), self.canonical[ref])
            result = expanded(row, self.canonical[ref])
            check_row(result, self.canonical)
            arabic = {token['id']:token for clause in result['clauses'] for token in clause['arTokens']}
            hindi = [token['text'] for clause in result['clauses'] for token in clause['hiTokens']
                     if token['linkId'] == f'w{word}']
            with self.subTest(ref=ref, word=word):
                self.assertRegex(arabic[f'w{word}']['contextMeaning'], rf'(?<!\S){pronoun}(?!\S)')
                self.assertRegex(' '.join(hindi), rf'(?<!\S){pronoun}(?!\S)')

    def test_unknown_member_base_is_explicitly_a_phrase_fallback(self):
        words = self.canonical['6:16']
        line = 'जिससे उस दिन सज़ा टाल दी गई, उस पर अल्लाह ने रहम किया। यही साफ़ कामयाबी है।'
        clause = parse_clause('{1-'+str(len(words))+'}'+line, 1, len(words))
        clause.update(startWord=1, endWord=len(words), connector=None, note='यह पूरी बात का जुड़ा हुआ अर्थ है।')
        row = {'ref':'6:16','fullAyahEasy':line,'teacherSummary':'सज़ा से बचना अल्लाह का रहम है।','clauses':[clause]}
        out = expanded(row, words)
        check_row(out, self.canonical)
        token = out['clauses'][0]['arTokens'][2]
        self.assertEqual(token['baseMeaningScope'], 'aligned_phrase')
        self.assertEqual(token['baseMeaningSource'], 'aligned_phrase')
        self.assertEqual(token['baseMeaning'], token['groupMeaning'])
        token['baseMeaningSource'] = 'lexicon'
        with self.assertRaisesRegex(InvalidContent, 'unqualified phrase base meaning'):
            check_row(out, self.canonical)

    def test_sentence_pauses_split_without_changing_paragraph_or_source_positions(self):
        row = self.fixture()
        clause = parse_clause('{2}हम{1} सिर्फ़ तेरी{2} इबादत करते हैं।{3} और सिर्फ़ तुझसे{4} मदद माँगते हैं।', 1, 4)
        clause.update(startWord=1, endWord=4, connector=None, note='अल्लाह से दुआ है।')
        row['clauses'] = [clause]; row['fullAyahEasy'] = clause['clauseHindi']
        before = row['fullAyahEasy']
        refine(row)
        self.assertEqual([(c['startWord'], c['endWord']) for c in row['clauses']], [(1,2),(3,4)])
        self.assertEqual(row['clauses'][1]['connector'], 'और')
        self.assertEqual(' '.join(c['clauseHindi'] for c in row['clauses']), before)
        check_row(row, self.canonical)

    def test_shared_phrase_is_not_split_at_a_sentence_pause(self):
        row = self.fixture()
        clause = parse_clause('{1-4}हम तेरी इबादत करते हैं। {1-4}और तुझसे मदद माँगते हैं।', 1, 4)
        clause.update(startWord=1, endWord=4, connector=None, note='पूरी बात साथ समझो।')
        row['clauses'] = [clause]; row['fullAyahEasy'] = clause['clauseHindi']
        refine(row)
        self.assertEqual(len(row['clauses']), 1)
        check_row(row, self.canonical)

    def test_reviewed_vocative_and_its_request_keep_one_reading_clause(self):
        source = json.loads((ROOT/'source-vault/easy-hindi/surah-002.json').read_text())
        row = copy.deepcopy(next(item for item in source if item['ref'] == '2:201'))
        # The exclamation in “हमारे रब! …” addresses the recipient of the
        # request. It must not leave an opening quotation as a lone clause.
        original = copy.deepcopy(row)
        clause = copy.deepcopy(row['clauses'][0])
        clause.update(endWord=14, clauseHindi=row['fullAyahEasy'], keepTogether=True,
                      links=[link for part in row['clauses'] for link in part['links']])
        clause['hindi'] = []
        for part in row['clauses']:
            fragments = copy.deepcopy(part['hindi'])
            if clause['hindi']:
                fragments[0][1] = ' ' + fragments[0][1]
            clause['hindi'].extend(fragments)
        row['clauses'] = [clause]
        before = copy.deepcopy(row)
        refine(row)
        self.assertEqual(row, before)
        self.assertEqual([(c['startWord'], c['endWord']) for c in row['clauses']], [(1,14)])
        self.assertEqual(row['fullAyahEasy'], original['fullAyahEasy'])
        check_row(row, self.canonical)
        check_row(expanded(row, self.canonical['2:201']), self.canonical)

        # Existing, unmarked authored clauses retain the established splitter.
        unmarked = copy.deepcopy(before)
        del unmarked['clauses'][0]['keepTogether']
        refine(unmarked)
        self.assertGreater(len(unmarked['clauses']), 1)
        self.assertEqual(' '.join(c['clauseHindi'] for c in unmarked['clauses']),
                         before['fullAyahEasy'])
        explicitly_split = copy.deepcopy(before)
        explicitly_split['clauses'][0]['keepTogether'] = False
        refine(explicitly_split)
        self.assertEqual([(c['startWord'],c['endWord']) for c in explicitly_split['clauses']],
                         [(c['startWord'],c['endWord']) for c in unmarked['clauses']])

    def test_keep_together_requires_a_real_boolean(self):
        for invalid in ('true', 'false', 0, 1, None, [], {}):
            row = self.fixture()
            row['clauses'][0]['keepTogether'] = invalid
            with self.subTest(value=invalid):
                with self.assertRaisesRegex(InvalidContent, 'expected boolean keepTogether'):
                    check_row(row, self.canonical)

    def test_reordered_source_groups_are_not_cut_into_wrong_order(self):
        row = self.fixture()
        clause = parse_clause('{3-4}हम तुझसे मदद माँगते हैं। {1-2}और तेरी इबादत करते हैं।', 1, 4)
        clause.update(startWord=1, endWord=4, connector=None, note='हिंदी का क्रम रखा गया है।')
        row['clauses'] = [clause]; row['fullAyahEasy'] = clause['clauseHindi']
        refine(row)
        self.assertEqual(len(row['clauses']), 1)
        check_row(row, self.canonical)

class LearningMeaningRegression(unittest.TestCase):
    """Keep reviewed teaching meanings attached to their actual Arabic words.

    Structural coverage alone cannot detect a correct paragraph with an incorrect
    word popup. These cases exercise the published failures, including an honest
    phrase group when Hindi does not realize an Arabic particle independently.
    """

    COLLISIONS = (
        ('3:65', 3, 'क्यों'), ('3:70', 3, 'क्यों'), ('3:71', 3, 'क्यों'),
        ('3:98', 4, 'क्यों'), ('3:99', 4, 'क्यों'), ('4:77', 29, 'क्यों'),
        ('7:164', 5, 'क्यों'), ('9:43', 4, 'क्यों'),
        ('2:145', 30, 'तो|स्थिति'), ('4:140', 24, 'तो|स्थिति'),
        ('5:106', 49, 'तो|स्थिति'), ('5:107', 24, 'तो|स्थिति'),
        ('6:56', 17, 'तो|स्थिति'), ('7:90', 11, 'तो|स्थिति'),
        ('2:177', 6, 'की ओर'), ('5:11', 9, 'इरादा'),
        ('3:164', 2, 'एहसान|मेहरबानी'), ('6:53', 7, 'एहसान|मेहरबानी'),
        ('4:66', 2, 'कि हम'), ('9:8', 8, 'रिश्ता|नाता'),
        ('9:10', 5, 'रिश्ता|नाता'), ('4:7', 14, 'थोड़ा'),
    )
    ALIGNMENT_REFS = (
        '2:90', '2:108', '2:137', '2:235', '2:237', '3:80', '3:185',
        '4:25', '4:113', '6:157', '6:164', '7:62', '7:89',
    )
    NOTE_REFS = (
        '2:230', '2:253', '6:23', '6:82', '6:104', '7:138', '8:42',
        '8:73', '9:15', '9:27', '9:39', '9:40', '9:67', '26:20',
    )

    @classmethod
    def setUpClass(cls):
        cls.canonical = canonical_words()
        cls.sources = {}
        cls.compiled = {}
        cls.runtime = {}
        cls.exports = {}

    def source(self, ref):
        surah = int(ref.split(':')[0])
        if surah not in self.sources:
            path = ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json'
            self.sources[surah] = {row['ref']: row for row in json.loads(path.read_text())}
        return self.sources[surah][ref]

    def result(self, ref):
        if ref not in self.compiled:
            row = enrich(refine(copy.deepcopy(self.source(ref))), self.canonical[ref])
            check_row(row, self.canonical)
            exported = expanded(row, self.canonical[ref])
            check_row(exported, self.canonical)
            self.compiled[ref] = (row, exported)
        return self.compiled[ref]

    def token(self, ref, position):
        return next(token for clause in self.result(ref)[1]['clauses']
                    for token in clause['arTokens'] if token['id'] == f'w{position}')

    def link(self, ref, position):
        return next(link for clause in self.result(ref)[0]['clauses']
                    for link in clause['links'] if link[0] <= position <= link[1])

    def linked_hindi(self, ref, position):
        token = self.token(ref, position)
        group = token.get('groupId', token['id'])
        return ' '.join(target['text'].strip() for clause in self.result(ref)[1]['clauses']
                        for target in clause['hiTokens']
                        if target['linkId'] == group or group in target.get('sharedLinkIds', []))

    def assert_word_or_phrase(self, ref, position, sense, partner):
        """A particle may use its own sense or a real group containing its verb."""
        token = self.token(ref, position)
        first, last, gloss, _ = self.link(ref, position)
        if first == last:
            self.assertRegex(gloss, sense)
            self.assertRegex(token['baseMeaning'], sense)
        else:
            self.assertLessEqual(first, partner)
            self.assertGreaterEqual(last, partner)
            if token.get('meaningScope') == 'word':
                self.assertEqual(token['baseMeaningScope'], 'word')
                self.assertRegex(token['contextMeaning'], sense)
                self.assertNotEqual(token['contextMeaning'], token['groupMeaning'])
            else:
                self.assertEqual(token.get('meaningScope'), 'aligned_phrase')
                self.assertEqual(token['contextMeaning'], token['groupMeaning'])
            if token['baseMeaningScope'] == 'word':
                self.assertRegex(token['baseMeaning'], sense)
            else:
                self.assertEqual(token['baseMeaningScope'], 'aligned_phrase')

    def test_reported_vowel_collisions_have_correct_word_bases(self):
        # Includes 4:7, whose bad lexical base was visible only in the export.
        for ref, position, meaning in self.COLLISIONS:
            with self.subTest(ref=ref, word=position):
                token = self.token(ref, position)
                self.assertRegex(token['baseMeaning'], meaning)
                self.assertEqual(token['baseMeaningScope'], 'word')

    def test_correct_lookalikes_and_unreviewed_forms_do_not_share_a_sense(self):
        ordinary = (
            ('لَمْ', 'नहीं'), ('لَّمْ', 'नहीं'), ('إِذَا', 'जब'),
            ('قَبْلِ', 'पहले'), ('هُمْ', 'वे'), ('مِنْ', 'से या में से'),
            ('مِّنْ', 'से या में से'), ('مَنْ', 'जो या कौन'),
            ('مَّنْ', 'जो या कौन'), ('أَنَا۠', 'मैं'),
            ('إِلَّا', 'सिवा|सिर्फ़'), ('قُلْ', 'कह दो'),
        )
        for arabic, meaning in ordinary:
            with self.subTest(arabic=arabic):
                self.assertIsNotNone(lexical(arabic))
                self.assertRegex(lexical(arabic)[0], meaning)
        for arabic in ('لم', 'هم', 'من', 'قبل', 'قِبَلَ', 'قَٰلَ', 'قُبُلٍ'):
            with self.subTest(unknown_form=arabic):
                self.assertIsNone(lexical(arabic))

    def test_direction_sense_does_not_replace_ability_in_another_ayah(self):
        self.assertRegex(self.token('2:177', 6)['baseMeaning'], 'की ओर')
        # Identical vocalization, but the idiom in 27:37 is inability to resist.
        self.assertNotRegex(self.token('27:37', 6)['baseMeaning'], 'की ओर|पहले')

    def test_equivalent_unicode_mark_order_keeps_vowels_and_shadda_distinct(self):
        # Arabic combining marks can be canonically reordered by an editor.
        # NFC/NFD equivalence must not collapse the verb manna into relative man.
        for form in ('مَنَّ', 'مَّنَّ', 'إِذًا', 'إِلًّا', 'أَنَّا'):
            with self.subTest(form=form):
                self.assertIsNotNone(lexical(form))
                self.assertEqual(lexical(form), lexical(unicodedata.normalize('NFC', form)))
                self.assertEqual(lexical(form), lexical(unicodedata.normalize('NFD', form)))
        self.assertNotEqual(lexical('مَنَّ'), lexical('مَنْ'))
        self.assertNotEqual(lexical('إِلًّا'), lexical('إِلَّا'))

    def test_historical_reply_does_not_acquire_a_hypothetical_result_note(self):
        # 26:20 answers a question about Moses' past action; its identical idhan
        # form needs a reviewed local sense rather than the usual result note.
        self.assertRegex(self.token('26:20', 3)['baseMeaning'], 'उस वक़्त|तब')
        note = self.link('26:20', 3)[3]
        self.assertRegex(note, 'मूसा.*उस समय|उस समय.*मूसा')
        self.assertNotIn('शर्त का नतीजा', note)

    def test_contextual_oath_nearness_and_condition_keep_ordinary_senses(self):
        cases = (
            ('6:23', 8, 'कसम', 'कसम'),
            ('8:42', 4, 'नज़दीक|पास', 'किनार'),
            ('8:73', 6, 'अगर न', 'शर्त'),
            ('9:39', 1, 'अगर न', 'शर्त'),
            ('9:40', 1, 'अगर न', 'शर्त'),
        )
        for ref, position, base, note in cases:
            with self.subTest(ref=ref, word=position):
                self.assertRegex(self.token(ref, position)['baseMeaning'], base)
                self.assertRegex(self.link(ref, position)[3], note)
        self.assertRegex(lexical('وَٱللَّهُ')[0], 'और अल्लाह')
        self.assertEqual(lexical('ٱلدُّنْيَا')[0], 'दुनिया')
        self.assertRegex(lexical('إِلَّا')[0], 'सिवा|सिर्फ़')

    def test_divorce_and_repentance_notes_name_the_correct_actor(self):
        first = self.link('2:230', 2)[3]
        second = self.link('2:230', 13)[3]
        self.assertNotEqual(first, second)
        self.assertRegex(first, 'पहले|तीसरी|दो तलाक़')
        self.assertRegex(second, 'दूसरे|नए')
        self.assertNotIn('तीसरी', second)
        for ref, position in (('9:15', 4), ('9:27', 2)):
            with self.subTest(ref=ref):
                note = self.link(ref, position)[3]
                self.assertIn('अल्लाह', note)
                self.assertRegex(note, 'क[़]?बूल')
                self.assertNotIn('माफी माँगना', note)

    def test_particles_do_not_claim_hindi_pronouns_or_whole_verbs(self):
        cases = (
            ('2:90', 5, 'कि', 6),
            ('2:108', 15, 'तो|बेशक|यक़ीनन', 16),
            ('2:137', 6, 'पर|में', 5),
            ('2:235', 6, 'बात|बारे|उस', 5),
            ('4:25', 10, 'तो|में से', 11),
            ('6:157', 6, 'हम पर', 5),
        )
        for ref, position, sense, partner in cases:
            with self.subTest(ref=ref, word=position):
                self.assert_word_or_phrase(ref, position, sense, partner)

    def test_verb_meaning_stays_on_the_verb_in_both_tap_directions(self):
        cases = (
            ('2:237', 24, 'छोड़ देना', 23, 'छोड़'),
            ('3:80', 8, 'हुक्म देगा', 9, 'हुक्म'),
            ('4:113', 16, 'नुकसान', 18, 'नुकसान'),
            ('6:164', 25, 'खबर देगा', 26, 'खबर'),
            ('7:62', 6, 'जानता हूँ', 9, 'जानता'),
            ('7:89', 12, 'बचा लिया', 14, 'बचा'),
        )
        for ref, verb, sense, neighbor, displaced in cases:
            with self.subTest(ref=ref, verb=verb):
                self.assertRegex(self.link(ref, verb)[2], sense)
                self.assertRegex(self.linked_hindi(ref, verb), sense)
                if self.link(ref, verb)[:2] != self.link(ref, neighbor)[:2]:
                    self.assertNotIn(displaced, self.link(ref, neighbor)[2])

    def test_reward_is_not_taught_as_the_work_itself(self):
        self.assert_word_or_phrase('3:185', 7, 'बदल|इनाम|प्रतिफल', 6)
        self.assertNotEqual(self.token('3:185', 7)['baseMeaning'], 'तुम्हारे कामों का')

    def test_existing_authored_context_notes_are_reachable_on_word_taps(self):
        cases = (
            ('2:253', 20, 'जिबरील|जिब्रील'),
            ('2:253', 21, 'जिबरील|जिब्रील'),
            ('6:82', 6, 'शिर्क|साझी'),
            ('6:104', 13, 'रसूल'),
            ('9:67', 11, 'खर्च न'),
            ('9:67', 12, 'खर्च न'),
        )
        for ref, position, explanation in cases:
            with self.subTest(ref=ref, word=position):
                # The Android reader prefers this link note over clause.note.
                self.assertRegex(self.link(ref, position)[3], explanation)
                self.assertRegex(self.token(ref, position)['teacherNote'], explanation)

    def test_hidden_summary_describes_a_worshipped_deity_not_a_worshipper(self):
        row = self.result('7:138')[0]
        for text in [row['teacherSummary']] + [c['note'] for c in row['clauses']]:
            self.assertNotIn('पूजने वाला', text)
            self.assertRegex(text, 'देवता|जिसकी.*पूजा')

    def test_plural_grammar_is_preserved_in_reader_and_word_meaning(self):
        row = self.result('6:110')[0]
        # The revised Hindi makes the third-person plural subject explicit;
        # a preceding participle must not accidentally attach to divine “we”.
        self.assertIn('वे अपनी हदें तोड़ने की जिद में भटकते रहेंगे', row['fullAyahEasy'])
        self.assertNotIn('भटकता हुआ', row['fullAyahEasy'])
        self.assertNotIn('भटकते हुए हम', row['fullAyahEasy'])
        self.assertEqual('वे भटकते रहेंगे', self.link('6:110', 13)[2])
        self.assertIn('वे', self.linked_hindi('6:110', 13))
        self.assertIn('भटकते रहेंगे', self.linked_hindi('6:110', 13))

    def test_fixed_source_notes_and_links_reach_both_shipped_formats(self):
        # Hashes alone can bless two mutually stale or inconsistent outputs.
        refs = {ref for ref, _, _ in self.COLLISIONS}
        refs.update(self.ALIGNMENT_REFS)
        refs.update(self.NOTE_REFS)
        refs.add('6:110')
        for ref in sorted(refs, key=lambda value: tuple(map(int, value.split(':')))):
            surah, number = map(int, ref.split(':'))
            if surah not in self.runtime:
                self.runtime[surah] = json.loads(
                    (ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
                self.exports[surah] = {row['ref']: row for row in json.loads(
                    (ROOT / f'data/easy-hindi/{surah:03}.json').read_text())}
            row, expected_export = self.result(ref)
            packed = self.runtime[surah][str(number)]
            with self.subTest(ref=ref):
                self.assertEqual(self.exports[surah][ref], expected_export)
                self.assertEqual(packed['fullAyahEasy'], row['fullAyahEasy'])
                self.assertEqual(len(packed['clauses']), len(row['clauses']))
                for actual_clause, source_clause in zip(packed['clauses'], row['clauses']):
                    self.assertEqual(actual_clause['hindi'], source_clause['hindi'])
                    self.assertEqual([link[:4] for link in actual_clause['links']], source_clause['links'])
                    for first, last, gloss, note, base in actual_clause['links']:
                        if first == last:
                            self.assertEqual(base, self.token(ref, first)['baseMeaning'])
                            self.assertEqual(note, self.token(ref, first)['teacherNote'])


class JuzTwentyThreeAndFourGate(unittest.TestCase):
    """Reviewed content expectations, independent of native hit-test implementation."""

    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-23-24-review'
    JUZ = (23, 24)
    BOUNDARIES = [(36, 28), (39, 32), (41, 47)]
    AYAH_TOTALS = [357, 175]

    @staticmethod
    def coordinate(ref):
        return tuple(map(int, ref.split(':')))

    @staticmethod
    def visible(character):
        return unicodedata.category(character)[0] in 'LMN'

    def assert_reviewed_owner_zero(self, row, clause, part):
        supplied = {
            '38:55': 'नेक लोगों का हाल।',
            '39:3': 'वे कहते हैं,',
            '39:9': 'इनकार करने वाले जैसा है?',
            '39:19': 'बच सकेगा?',
            '39:22': 'सख़्त दिल वाले जैसा है?',
            '39:24': 'सुरक्षित आदमी जैसा है?',
        }
        self.assertIn(row['ref'], supplied, 'Meaningful Hindi has no reviewed Arabic owner')
        self.assertEqual(part, [0, part[1]], 'Supplied text must have neither a local nor an earlier word target')
        self.assertEqual(part[1].strip(), supplied[row['ref']], 'Only the complete reviewed supplied phrase may be neutral')
        self.assertIn('अलग अरबी शब्द', clause['note'], 'The visible clause note must explain the supplied words')
        self.assertEqual(sum(candidate[1].strip() == supplied[row['ref']]
                             for current in row['clauses'] for candidate in current['hindi']), 1,
                         'The exact supplied phrase must occur only once in its ayah')

    def test_final_juz_boundaries_and_complete_word_notes(self):
        metadata = (ROOT / 'source-vault/tanzil/quran-data.js').read_text()
        block = metadata.split('QuranData.Juz = [', 1)[1].split('];', 1)[0]
        starts = [tuple(map(int, pair)) for pair in re.findall(r'\[(\d+),\s*(\d+)\]', block)]
        self.assertEqual(starts[self.JUZ[0]-1:self.JUZ[-1]+1], self.BOUNDARIES)
        totals = []
        # Process one para and one surah at a time, including partial boundary surahs.
        for juz in self.JUZ:
            first, stop = starts[juz-1], starts[juz]
            total = 0
            last_surah = stop[0] if stop[1] > 1 else stop[0]-1
            for surah in range(first[0], last_surah+1):
                rows = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
                for row in rows:
                    ref = self.coordinate(row['ref'])
                    if not first <= ref < stop:
                        continue
                    total += 1
                    for clause in row['clauses']:
                        visible_owners = set()
                        for part in clause['hindi']:
                            with self.subTest(ref=row['ref'], hindi=part[1]):
                                if any(map(self.visible, part[1])):
                                    if part[0] == 0:
                                        self.assert_reviewed_owner_zero(row, clause, part)

                                        continue
                                    visible_owners.add(part[0])
                                    if len(part) == 3 and isinstance(part[2], list):
                                        visible_owners.update(part[2])
                        for first_word, last_word, *_ in clause['links']:
                            self.assertIn(first_word, visible_owners, (row['ref'], first_word))
                            if first_word == last_word:
                                continue
                            for word in range(first_word, last_word + 1):
                                with self.subTest(ref=row['ref'], word=word):
                                    sense = row.get('wordMeanings', {}).get(str(word), {})
                                    for key in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                                        self.assertTrue(sense.get(key, '').strip(), key)
            totals.append(total)
        self.assertEqual(totals, self.AYAH_TOTALS)

    def test_final_juz_independently_reviewed_literal_selections(self):
        cases = reviewed_fixture_rows(self.AUDIT / 'literal-cases.json')
        self.assertTrue(cases)
        cache = {}
        for case in cases:
            surah, number = self.coordinate(case['ref'])
            if surah not in cache:
                cache = {surah: json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']}
            row = cache[surah][str(number)]
            text = row['fullAyahEasy']
            expected = set()
            for piece in case['pieces']:
                anchor, fragment = piece['anchor'], piece['text']
                self.assertEqual(text.count(anchor), 1, (case, 'anchor must identify one occurrence'))
                self.assertEqual(anchor.count(fragment), 1, (case, 'fragment must identify one occurrence'))
                start = text.index(anchor) + anchor.index(fragment)
                expected.update(i for i in range(start, start + len(fragment)) if self.visible(text[i]))
            actual = set()
            offset = 0
            reconstructed = []
            for clause in row['clauses']:
                if reconstructed:
                    offset += 1
                groups = {link[0]: set(range(link[0], link[1] + 1)) for link in clause['links']}
                for part in clause['hindi']:
                    owners = set(groups.get(part[0], set()))
                    for shared in part[2] if len(part) == 3 and isinstance(part[2], list) else []:
                        owners.update(groups[shared])
                    if case['word'] in owners:
                        actual.update(offset+i for i, char in enumerate(part[1]) if self.visible(char))
                    offset += len(part[1])
                reconstructed.append(''.join(part[1] for part in clause['hindi']))
            with self.subTest(ref=case['ref'], word=case['word']):
                self.assertEqual(' '.join(reconstructed), text)
                self.assertEqual(actual, expected)

    def test_final_juz_reviewed_meanings_reach_runtime_and_export(self):
        self.assert_meaning_cases('note-cases.json')

    def assert_meaning_cases(self, name, base_only=False):
        cases = reviewed_fixture_rows(self.AUDIT / name)
        self.assertTrue(cases)
        for case in cases:
            surah, number = self.coordinate(case['ref'])
            pack = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())
            export = json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())
            row = pack['verses'][str(number)]
            candidates = [(c, l) for c in row['clauses'] for l in c['links']
                          if l[0] <= case['word'] <= l[1]]
            self.assertEqual(len(candidates), 1)
            clause, link = candidates[0]
            if link[0] == link[1]:
                actual = {'baseMeaning':link[4], 'contextMeaning':link[2], 'teacherNote':link[3]}
            else:
                actual = clause['wordMeanings'][str(case['word'])]
            exported = next(r for r in export if r['ref'] == case['ref'])
            token = next(t for c in exported['clauses'] for t in c['arTokens'] if t['id'] == f'w{case["word"]}')
            with self.subTest(ref=case['ref'], word=case['word']):
                self.assertEqual(actual['baseMeaning'], case['base'])
                if not base_only or 'context' in case:
                    self.assertEqual(actual['contextMeaning'], case['context'])
                if not base_only or 'noteContains' in case:
                    self.assertIn(case['noteContains'], actual['teacherNote'])
                for key in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                    self.assertEqual(actual[key], token[key])

    def test_final_juz_independently_reviewed_reverse_owners(self):
        # Shared highlight membership does not establish the primary Arabic word
        # selected by a Hindi touch. These targets are separately authored.
        cases = reviewed_fixture_rows(self.AUDIT / 'reverse-cases.json')
        self.assertTrue(cases)
        opening = json.loads((ROOT / 'app/src/main/assets/fatiha-hindi.json').read_text())
        opening_text = ''.join(part[1] for clause in opening['verses']['1']
                               for part in clause['hindi'])
        cache = {}
        for case in cases:
            surah, number = self.coordinate(case['ref'])
            if surah not in cache:
                cache = {surah: json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']}
            row = cache[surah][str(number)]
            full = row['fullAyahEasy']
            anchor, fragment = case['anchor'], case['text']
            self.assertEqual(full.count(anchor), 1, (case, 'unique anchor'))
            # The reader prefixes Bismillah in the same TextView as the first ayah.
            # A body-only unique phrase can therefore still identify two tap targets.
            rendered = opening_text + '\n\n' + full if number == 1 and surah not in (1, 9) else full
            self.assertEqual(rendered.count(anchor), 1,
                             (case, 'unique anchor including opening Bismillah'))
            self.assertEqual(sum(''.join(part[1] for part in clause['hindi']).count(anchor)
                                 for clause in row['clauses']), 1,
                             (case, 'anchor survives expanded clause separators'))
            self.assertEqual(anchor.count(fragment), 1, (case, 'unique fragment'))
            start = full.index(anchor) + anchor.index(fragment)
            wanted = {i for i in range(start, start + len(fragment)) if self.visible(full[i])}
            self.assertTrue(wanted, case)
            owners = {}
            offset = 0
            for ci, clause in enumerate(row['clauses']):
                if ci:
                    offset += 1
                for part in clause['hindi']:
                    for i, char in enumerate(part[1]):
                        if self.visible(char):
                            owners[offset + i] = part[0]
                    offset += len(part[1])
            with self.subTest(ref=case['ref'], word=case.get('word', case.get('kind')), text=fragment):
                if case.get('kind') in ('continuation', 'neutral'):
                    self.assert_nonlocal_reverse_case(case, row, wanted, owners)
                else:
                    self.assertEqual({owners[i] for i in wanted}, {case['word']})

    def assert_nonlocal_reverse_case(self, case, row, wanted, owners):
        """Test the stronger remote/no-owner answer instead of an obsolete local word."""
        self.assertEqual({owners[i] for i in wanted}, {0}, 'Nonlocal text must not select a local Arabic neighbor')
        offset, matches = 0, []
        for ci, clause in enumerate(row['clauses']):
            if ci:
                offset += 1
            for part in clause['hindi']:
                positions = {offset + i for i, ch in enumerate(part[1]) if self.visible(ch)}
                if positions & wanted:
                    matches.append((part, clause))
                offset += len(part[1])
        self.assertEqual(len(matches), 1, 'The reviewed reverse text must identify one exact source fragment')
        part, clause = matches[0]
        self.assertEqual(part[1].strip(), case['sourceFragment'].strip())
        if case['kind'] == 'neutral':
            self.assertEqual(len(part), 2, 'An unwritten introduction must have no local or earlier target')
            self.assertIn(case['noteContains'], clause['note'])
            for word in case['seedWords']:
                self.assertTrue(any(link[0] <= word <= link[1] for c in row['clauses'] for link in c['links']))
            return
        self.assertEqual(part, [0, part[1], case['continuedFrom']])
        check_continuation(part[2], case['ref'], canonical_words(), part[1], case['ref'])
        _, surah, ayah, _, word = part[2].split(':')
        self.assertIn(f'{surah}:{ayah}', clause['note'])
        source = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{int(surah):03}.json').read_text())['verses'][ayah]
        expected = set()
        for piece in case['sourcePieces']:
            anchor, text = piece['anchor'], piece['text']
            self.assertEqual(source['fullAyahEasy'].count(anchor), 1)
            self.assertEqual(anchor.count(text), 1)
            start = source['fullAyahEasy'].index(anchor) + anchor.index(text)
            expected.update(i for i in range(start, start + len(text)) if self.visible(source['fullAyahEasy'][i]))
        actual, offset = set(), 0
        for ci, source_clause in enumerate(source['clauses']):
            if ci:
                offset += 1
            for source_part in source_clause['hindi']:
                source_owners = {source_part[0]} | (set(source_part[2]) if len(source_part) == 3 and isinstance(source_part[2], list) else set())
                if int(word) in source_owners:
                    actual.update(offset + i for i, ch in enumerate(source_part[1]) if self.visible(ch))
                offset += len(source_part[1])
        self.assertEqual(actual, expected, 'The earlier Arabic word must return exactly its independently reviewed Hindi meaning')


    def test_every_reviewed_popup_matches_its_exported_word_meaning(self):
        # A singleton editorial context used to reach the export while the
        # Android popup still showed a stale link gloss. Check all reviewed words.
        for juz in self.JUZ:
            first, stop = self.BOUNDARIES[juz-self.JUZ[0]:juz-self.JUZ[0]+2]
            last_surah = stop[0] if stop[1] > 1 else stop[0]-1
            for surah in range(first[0], last_surah+1):
                pack = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
                export = json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())
                for row in export:
                    if not first <= self.coordinate(row['ref']) < stop:
                        continue
                    runtime = pack[row['ref'].split(':')[1]]
                    exported = {int(token['id'][1:]): token for clause in row['clauses']
                                for token in clause['arTokens']}
                    for clause in runtime['clauses']:
                        for start, end, context, note, base in clause['links']:
                            for word in range(start, end+1):
                                actual = ({'baseMeaning': base, 'contextMeaning': context, 'teacherNote': note}
                                          if start == end else clause['wordMeanings'][str(word)])
                                with self.subTest(ref=row['ref'], word=word):
                                    for key in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                                        self.assertTrue(actual[key].strip(), key)
                                        self.assertEqual(actual[key], exported[word][key], key)


class JuzTwentyFiveAndSixGate(JuzTwentyThreeAndFourGate):
    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-25-26-review'
    JUZ = (25, 26)
    BOUNDARIES = [(41, 47), (46, 1), (51, 31)]
    AYAH_TOTALS = [246, 195]
    CONTINUATIONS = {
        ('42:53', 'की ओर,', 'Q:42:52:W:25'),
        ('45:5', 'में,', 'Q:45:4:W:1'),
        ('45:5', 'में', 'Q:45:4:W:1'),
        ('46:25', 'वह आँधी', 'Q:46:24:W:15'),
        ('48:19', 'भी इनाम में दिया,', 'Q:48:18:W:17'),
        ('51:21', 'निशानियाँ हैं।', 'Q:51:20:W:3'),
    }

    def assert_reviewed_owner_zero(self, row, clause, part):
        if len(part) == 2:
            # Only independently read supplied predicates in this new Para 26
            # review may be neutral. Raw authored clauses can be wider than the
            # refined reader clause; the exact runtime bounds are checked below.
            directory = ROOT / 'docs/easy-hindi-reviews/juz-26-deep-review-2026-12-09'
            cases = json.loads((directory / 'neutral-cases.json').read_text())
            matches = [case for case in cases if case['ref'] == row['ref']
                       and case['sourceFragment'].strip() == part[1].strip()]
            self.assertEqual(len(matches), 1, 'Only an exact independently reviewed supplied predicate is neutral')
            expected = matches[0]
            self.assertTrue(clause['startWord'] <= expected['start'] <= expected['end'] <= clause['endWord'])
            self.assertIn(expected['noteContains'], clause['note'])
            return
        self.assertEqual(len(part), 3, 'Meaningful Hindi needs a real source word')
        self.assertIn((row['ref'], part[1].strip(), part[2]), self.CONTINUATIONS,
                      'Only an independently reviewed exact continuation is allowed')

    def test_para_twenty_six_exact_supplied_predicates_remain_neutral(self):
        directory = ROOT / 'docs/easy-hindi-reviews/juz-26-deep-review-2026-12-09'
        cases = json.loads((directory / 'neutral-cases.json').read_text())
        self.assertTrue(cases)
        canonical = canonical_words()
        for case in cases:
            surah, number = self.coordinate(case['ref'])
            self.assertTrue(self.BOUNDARIES[1] <= (surah, number) < self.BOUNDARIES[2])
            source = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
            row = enrich(refine(copy.deepcopy(source[number - 1])), canonical[case['ref']])
            matches = [(part, clause) for clause in row['clauses'] for part in clause['hindi']
                       if part[1].strip() == case['sourceFragment'].strip()]
            self.assertEqual(len(matches), 1, case)
            part, clause = matches[0]
            self.assertEqual(part, [0, part[1]], 'A supplied predicate has neither a false local owner nor a continuation')
            self.assertEqual((clause['startWord'], clause['endWord']), (case['start'], case['end']))
            self.assertIn(case['noteContains'], clause['note'])

    def test_reviewed_literal_base_meanings_reach_the_reader(self):
        self.assert_meaning_cases('base-cases.json', base_only=True)

    def test_para_twenty_six_uses_individual_arabic_links_and_keeps_continuations(self):
        continuations = set()
        for surah in range(46, 52):
            pack = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())
            for number, row in pack['verses'].items():
                ref = f'{surah}:{number}'
                if self.coordinate(ref) >= self.BOUNDARIES[-1]:
                    break
                for clause in row['clauses']:
                    for first, last, *_ in clause['links']:
                        self.assertEqual(first, last, (ref, 'one Arabic identity per link'))
                    for part in clause['hindi']:
                        if part[0] == 0 and len(part) == 3:
                            continuations.add((ref, part[1].strip(), part[2]))
                            previous_ref = ':'.join(part[2].split(':')[1:3])
                            self.assertIn(previous_ref, clause['note'], (ref, 'visible continuation note'))
        self.assertEqual(continuations, {entry for entry in self.CONTINUATIONS
                                         if self.coordinate(entry[0]) >= self.BOUNDARIES[1]})



class JuzTwentyNineNonlocalOwners:
    """Three exact reviewed exceptions, never permission for arbitrary unlinked text."""

    DEEP_AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-29-deep-review-2026-12-08'
    REVIEWED_ZERO_PARTS = {
        ('69:34', 'था।'): {
            'part': [0, 'था।', 'Q:69:33:W:2'], 'start': 1, 'end': 5,
            'text': 'था', 'note': '69:33', 'fixture': 'continuation-cases.json',
        },
        ('72:23', 'मेरे ज़िम्मे है।'): {
            'part': [0, 'मेरे ज़िम्मे है।'], 'start': 1, 'end': 5,
            'text': 'मेरे ज़िम्मे है', 'note': 'अलग अरबी शब्द', 'fixture': 'neutral-cases.json',
        },
        ('77:42', 'के बीच, '): {
            'part': [0, 'के बीच, ', 'Q:77:41:W:3'], 'start': 1, 'end': 3,
            'text': 'के बीच', 'note': '77:41', 'fixture': 'continuation-cases.json',
        },
    }

    def assert_reviewed_owner_zero(self, row, clause, part):
        coordinate = (row['ref'], part[1])
        self.assertIn(coordinate, self.REVIEWED_ZERO_PARTS,
                      'Only the individually reviewed exact fragments may have no local owner')
        expected = self.REVIEWED_ZERO_PARTS[coordinate]
        self.assertEqual(part, expected['part'], 'Do not replace an exact earlier word with a local/neutral target')
        self.assertEqual((clause['startWord'], clause['endWord']), (expected['start'], expected['end']))
        self.assertIn(expected['note'], clause['note'], 'The visible clause must explain this exception')
        fixtures = json.loads((self.DEEP_AUDIT / expected['fixture']).read_text())
        cases = [case for case in fixtures if (case['ref'], case['text']) == (row['ref'], expected['text'])]
        self.assertEqual(len(cases), 1, 'An independent fixture must authorize this exact fragment')
        case = cases[0]
        target = expected['part'][2] if len(expected['part']) == 3 else None
        self.assertEqual(case.get('continuedFrom'), target)
        if 'target' in case:
            self.assertEqual(case['target'], target)
        self.assertEqual(row['fullAyahEasy'].count(case['anchor']), 1)
        self.assertEqual(case['anchor'].count(case['text']), 1)
        self.assertIn(case['anchor'], ''.join(item[1] for item in clause['hindi']))


class JuzTwentyNineAndThirtyGate(JuzTwentyNineNonlocalOwners, JuzTwentyThreeAndFourGate):
    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-29-30-review'
    JUZ = (29, 30)
    BOUNDARIES = [(67, 1), (78, 1), (115, 1)]
    AYAH_TOTALS = [431, 564]

    def test_retained_review_fixture_counts(self):
        for name, count in (('literal-cases.json', 2914), ('reverse-cases.json', 3062),
                            ('note-cases.json', 2247)):
            cases = json.loads((self.AUDIT / name).read_text())
            self.assertEqual(len(cases), count, 'Keep every inherited review case after reconciliation')
            for case in cases:
                self.assertTrue(self.BOUNDARIES[0] <= self.coordinate(case['ref']) < self.BOUNDARIES[-1])

    def test_para_thirty_dependent_clauses_keep_their_own_words(self):
        cases = (
            (80, 24, 'नज़र डाले,', 'कि हमने पानी'),
            (90, 8, 'नहीं दीं,', 'और एक ज़बान और दो होंठ?'),
            (92, 9, 'झुठलाया,', 'तो हम'),
            (96, 9, 'रोकता है,', 'एक बंदे को,'),
            (106, 1, 'की वजह से,', 'यानी सर्दी और गर्मी'),
            (110, 2, 'देखो,', 'तो अपने रब'),
        )
        for surah, ayah, ending, next_start in cases:
            path = ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json'
            verses = json.loads(path.read_text())['verses']
            with self.subTest(ref=f'{surah}:{ayah}'):
                self.assertTrue(verses[str(ayah)]['fullAyahEasy'].endswith(ending))
                self.assertTrue(verses[str(ayah + 1)]['fullAyahEasy'].startswith(next_start))
                if surah in (90, 106):
                    continuation = verses[str(ayah + 1)]['fullAyahEasy']
                    self.assertNotIn('दिए' if surah == 90 else 'की वजह से', continuation)


class JuzTwentySevenAndEightGate(JuzTwentyThreeAndFourGate):
    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-27-28-focused-audit-2026-12-06'
    JUZ = (27, 28)
    BOUNDARIES = [(51, 31), (58, 1), (67, 1)]
    AYAH_TOTALS = [399, 137]
    BODY_TOTALS = [2528, 2618]
    OPENING_TOTALS = [24, 36]

    DEEP_AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-28-deep-review-2026-12-08'
    SECOND_AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-27-second-review-2026-12-08'
    REVIEWED_ZERO_PARTS = {
        ('51:38', 'निशानी है: '): ([0, 'निशानी है: ', 'Q:51:37:W:3'], 1, 8, '51:37', 'निशानी', 'reviewer-a-continued-cases.json'),
        ('51:41', 'निशानी है, '): ([0, 'निशानी है, ', 'Q:51:37:W:3'], 1, 7, '51:37', 'निशानी', 'reviewer-a-continued-cases.json'),
        ('51:43', 'निशानी है, '): ([0, 'निशानी है, ', 'Q:51:37:W:3'], 1, 8, '51:37', 'निशानी', 'reviewer-a-continued-cases.json'),
        ('51:46', 'हमने '): ([0, 'हमने '], 1, 8, 'अरबी में समझी हुई क्रिया', 'हमने', 'reviewer-a-neutral-cases.json'),
        ('51:46', 'तबाह किया। '): ([0, 'तबाह किया। '], 1, 8, 'अरबी में समझी हुई क्रिया', 'तबाह', 'reviewer-a-neutral-cases.json'),
        ('53:37', 'सहीफ़ों की, '): ([0, 'सहीफ़ों की, ', 'Q:53:36:W:6'], 1, 3, '53:36', 'सहीफ़ों', 'reviewer-a-continued-cases.json'),
        ('53:52', 'उसने '): ([0, 'उसने ', 'Q:53:50:W:2'], 1, 9, '53:50', 'उसने', 'reviewer-a-continued-cases.json'),
        ('53:52', 'तबाह किया। '): ([0, 'तबाह किया। ', 'Q:53:50:W:2'], 1, 9, '53:50', 'तबाह', 'reviewer-a-continued-cases.json'),
        ('54:48', 'उनसे कहा जाएगा, “'): ([0, 'उनसे कहा जाएगा, “'], 1, 9, 'अरबी में अलग शब्दों में नहीं लिखा है', 'उनसे कहा जाएगा', 'reviewer-b-neutral-cases.json'),
        ('56:29', 'के बीच।'): ([0, 'के बीच।', 'Q:56:28:W:1'], 1, 2, '56:28', 'के बीच', 'reviewer-c-continued-cases.json'),
        ('56:30', 'में।'): ([0, 'में।', 'Q:56:28:W:1'], 1, 2, '56:28', 'में', 'reviewer-c-continued-cases.json'),
        ('56:43', 'में।'): ([0, 'में।', 'Q:56:42:W:1'], 1, 3, '56:42', 'में', 'reviewer-c-continued-cases.json'),
        ('62:3', 'उसे '): ([0, 'उसे ', 'Q:62:2:W:6'], 1, 8, '62:2', 'उसे'),
        ('62:3', 'भेजा है, '): ([0, 'भेजा है, ', 'Q:62:2:W:3'], 1, 8, '62:2', 'भेजा है'),
        ('64:18', 'वह '): ([0, 'वह ', 'Q:64:17:W:10'], 1, 5, '64:17', 'वह'),
        ('66:4', 'तो बेहतर है, '): ([0, 'तो बेहतर है, '], 1, 7,
                                     'शर्त का परिणाम अरबी में छोड़ा गया है', 'तो बेहतर है'),
        ('66:12', 'मिसाल '): ([0, 'मिसाल ', 'Q:66:11:W:3'], 1, 17, '66:11', 'मिसाल'),
        ('66:12', 'दी, '): ([0, 'दी, ', 'Q:66:11:W:1'], 1, 17, '66:11', 'दी'),
    }

    def assert_reviewed_owner_zero(self, row, clause, part):
        identity = (row['ref'], part[1])
        self.assertIn(identity, self.REVIEWED_ZERO_PARTS,
                      'Every nonlocal Hindi fragment needs its own independent review')
        expected, first, last, explanation, fragment, *reviewed_file = self.REVIEWED_ZERO_PARTS[identity]
        self.assertEqual(part, expected, 'Do not substitute an adjacent or different earlier word')
        self.assertEqual((clause['startWord'], clause['endWord']), (first, last))
        self.assertIn(explanation, clause['note'], 'The reader must explain the nonlocal phrase')
        name = 'continuation-cases.json' if len(expected) == 3 else 'neutral-cases.json'
        path = self.SECOND_AUDIT / reviewed_file[0] if reviewed_file else self.DEEP_AUDIT / name
        cases = [case for case in json.loads(path.read_text())
                 if (case['ref'], case['text']) == (row['ref'], fragment)]
        self.assertEqual(len(cases), 1, 'Exactly one separately authored expectation is required')
        case = cases[0]
        self.assertEqual(case.get('continuedFrom', case.get('target')), expected[2] if len(expected) == 3 else None)
        self.assertEqual(row['fullAyahEasy'].count(case['anchor']), 1)
        self.assertEqual(case['anchor'].count(fragment), 1)
        self.assertIn(case['anchor'], ''.join(item[1] for item in clause['hindi']))

    def test_exact_nonlocal_exceptions_reject_neighbor_and_unreviewed_text(self):
        seen = set()
        for surah in range(51, 67):
            rows = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
            for row in rows:
                if self.coordinate(row['ref']) < self.BOUNDARIES[0]:
                    continue
                for clause in row['clauses']:
                    for part in clause['hindi']:
                        if part[0] != 0 or not any(map(self.visible, part[1])):
                            continue
                        self.assert_reviewed_owner_zero(row, clause, part)
                        identity = (row['ref'], part[1])
                        self.assertNotIn(identity, seen, 'Do not repeat a reviewed exception')
                        seen.add(identity)
                        for mutation in ([1, part[1]], [0, part[1] + ' नया'],
                                         [0, part[1], f'Q:{surah}:1:W:1']):
                            with self.subTest(ref=row['ref'], mutation=mutation), self.assertRaises(AssertionError):
                                self.assert_reviewed_owner_zero(row, clause, mutation)
                        with self.subTest(ref=row['ref'], missing_note=True), self.assertRaises(AssertionError):
                            self.assert_reviewed_owner_zero(row, dict(clause, note=''), part)
        self.assertEqual(seen, set(self.REVIEWED_ZERO_PARTS),
                         'Exactly twelve Para 27 fragments plus the six retained Para 28 fragments')

    def test_final_reviewed_fixture_scope_and_counts(self):
        # Keep the recovered independent review cases in the release gate.
        for name, count in (('literal-cases.json', 1784),
                            ('note-cases.json', 941),
                            ('reverse-cases.json', 1421)):
            cases = json.loads((self.AUDIT / name).read_text())
            self.assertEqual(len(cases), count, name)
            for case in cases:
                self.assertTrue(self.BOUNDARIES[0] <= self.coordinate(case['ref']) < self.BOUNDARIES[-1],
                                (name, case['ref']))

    def test_every_reviewed_source_word_matches_runtime_and_export(self):
        # A matching runtime/export pair can still be stale against the reviewed
        # source. Rebuild each individual row in memory, then compare every word
        # and Hindi owner in all three representations. Keep only one para's
        # canonical words and one surah's source/runtime/export in memory.
        for index, juz in enumerate(self.JUZ):
            first, stop = self.BOUNDARIES[index:index+2]
            canonical = {}
            opening_count = 0
            with (ROOT / 'source-vault/tanzil/quran-uthmani.txt').open() as handle:
                for line in handle:
                    if not re.match(r'^\d+\|\d+\|', line):
                        continue
                    surah, number, arabic = line.rstrip('\n').split('|', 2)
                    coordinate = (int(surah), int(number))
                    if coordinate < first:
                        continue
                    if coordinate >= stop:
                        break
                    words = [match.group() for match in re.finditer(r'\S+', arabic)
                             if any('\u0621' <= character <= '\u064a' or character == 'ٱ'
                                    for character in match.group())]
                    if coordinate[1] == 1 and coordinate[0] not in (1, 9):
                        opening_count += 4
                        words = words[4:]
                    canonical[f'{surah}:{number}'] = words
            self.assertEqual(len(canonical), self.AYAH_TOTALS[index], juz)
            self.assertEqual(sum(map(len, canonical.values())), self.BODY_TOTALS[index], juz)
            self.assertEqual(opening_count, self.OPENING_TOTALS[index], juz)
            seen = set()
            checked_words = 0
            last_surah = stop[0] if stop[1] > 1 else stop[0]-1
            for surah in range(first[0], last_surah+1):
                sources = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
                runtime = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
                exported = {row['ref']: row for row in json.loads(
                    (ROOT / f'data/easy-hindi/{surah:03}.json').read_text())}
                for authored in sources:
                    ref = authored['ref']
                    if not first <= self.coordinate(ref) < stop:
                        continue
                    self.assertNotIn(ref, seen, 'Duplicate reviewed source row')
                    seen.add(ref)
                    words = canonical[ref]
                    row = enrich(refine(copy.deepcopy(authored)), words)
                    expected_export = expanded(row, words)
                    packed = runtime[ref.split(':')[1]]
                    with self.subTest(ref=ref):
                        self.assertEqual(exported[ref], expected_export,
                                         'The export must include the latest source text, links and word notes')
                        self.assertEqual(packed['fullAyahEasy'], row['fullAyahEasy'])
                        self.assertEqual(packed['teacherSummary'], row['teacherSummary'])
                        self.assertEqual(packed['wordCount'], len(words))
                        self.assertEqual(len(packed['clauses']), len(row['clauses']))
                    tokens = {int(token['id'][1:]): token for clause in expected_export['clauses']
                              for token in clause['arTokens']}
                    positions = []
                    for actual_clause, source_clause in zip(packed['clauses'], row['clauses']):
                        with self.subTest(ref=ref, first=source_clause['startWord']):
                            self.assertEqual(actual_clause['hindi'], source_clause['hindi'])
                            self.assertEqual(actual_clause['connector'], source_clause['connector'])
                            self.assertEqual(actual_clause['note'], source_clause['note'])
                            self.assertEqual([link[:4] for link in actual_clause['links']], source_clause['links'])
                        for start, end, context, note, base in actual_clause['links']:
                            for word in range(start, end+1):
                                positions.append(word)
                                actual = ({'baseMeaning': base, 'contextMeaning': context, 'teacherNote': note}
                                          if start == end else actual_clause['wordMeanings'][str(word)])
                                with self.subTest(ref=ref, word=word):
                                    self.assertEqual(tokens[word]['text'], words[word-1])
                                    for key in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                                        self.assertTrue(actual[key].strip(), key)
                                        self.assertEqual(actual[key], tokens[word][key], key)
                    self.assertEqual(positions, list(range(1, len(words)+1)), ref)
                    checked_words += len(positions)
            self.assertEqual(seen, set(canonical), 'Every ayah of the para must be compared')
            self.assertEqual(checked_words, self.BODY_TOTALS[index], juz)


class JuzTwentyNineDeepGate(JuzTwentyNineNonlocalOwners, JuzTwentyThreeAndFourGate):
    """Fresh independent Juz29 expectations plus complete source/runtime/export parity."""

    AUDIT = JuzTwentyNineNonlocalOwners.DEEP_AUDIT
    JUZ = (29,)
    BOUNDARIES = [(67, 1), (78, 1)]
    AYAH_TOTALS = [431]
    BODY_TOTALS = [2661]
    OPENING_TOTALS = [44]

    def test_independent_fixture_scope_and_counts(self):
        for name, count in (('literal-cases.json', 95), ('reverse-cases.json', 109),
                            ('note-cases.json', 35), ('continuation-cases.json', 2),
                            ('neutral-cases.json', 1), ('clause-cases.json', 18),
                            ('clause-note-cases.json', 23)):
            cases = json.loads((self.AUDIT / name).read_text())
            self.assertEqual(len(cases), count, name)
            for case in cases:
                self.assertTrue(self.BOUNDARIES[0] <= self.coordinate(case['ref']) < self.BOUNDARIES[-1],
                                (name, case['ref']))

    def test_every_reviewed_source_word_matches_runtime_and_export(self):
        JuzTwentySevenAndEightGate.test_every_reviewed_source_word_matches_runtime_and_export(self)

    def test_exact_neutral_and_continued_words_survive_all_representations(self):
        # Neutral supplied context has no target; a continued preposition or
        # auxiliary has one precise earlier target. Neither can claim a neighbor.
        canonical = canonical_words()
        seen = set()
        for surah in range(67, 78):
            authored = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
            packed = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
            exported = {row['ref']: row for row in json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())}
            for row in authored:
                for clause in row['clauses']:
                    for part in clause['hindi']:
                        if part[0] != 0 or not any(map(self.visible, part[1])):
                            continue
                        ref = row['ref']
                        with self.subTest(ref=ref, part=part):
                            self.assert_reviewed_owner_zero(row, clause, part)
                            identity = (ref, part[1])
                            self.assertNotIn(identity, seen, 'Do not duplicate an allowed fragment elsewhere')
                            seen.add(identity)
                            runtime = packed[ref.split(':')[1]]
                            matches = [c for c in runtime['clauses']
                                       if (c['links'][0][0], c['links'][-1][1]) == (clause['startWord'], clause['endWord'])]
                            self.assertEqual(len(matches), 1)
                            runtime_clause = matches[0]
                            self.assertEqual(runtime_clause['hindi'].count(part), 1)
                            self.assert_reviewed_owner_zero(
                                dict(runtime, ref=ref),
                                dict(runtime_clause, startWord=runtime_clause['links'][0][0],
                                     endWord=runtime_clause['links'][-1][1]), part)
                            export_clauses = [c for c in exported[ref]['clauses']
                                              if (c['startWord'], c['endWord']) == (clause['startWord'], clause['endWord'])]
                            self.assertEqual(len(export_clauses), 1)
                            tokens = [token for token in export_clauses[0]['hiTokens'] if token['text'] == part[1]]
                            self.assertEqual(len(tokens), 1)
                            token = tokens[0]
                            self.assertIsNone(token['linkId'])
                            self.assertIsNone(token['color'])
                            self.assertNotIn('linkIds', token)
                            self.assertNotIn('sharedLinkIds', token)
                            if len(part) == 3:
                                self.assertEqual(token['continuedFrom'], part[2])
                                check_continuation(part[2], ref, canonical, part[1], ref)
                            else:
                                self.assertNotIn('continuedFrom', token)
        self.assertEqual(seen, set(self.REVIEWED_ZERO_PARTS),
                         'Exactly two earlier-ayah continuations and one explained neutral phrase are reviewed')

    def test_nonlocal_exceptions_cannot_authorize_different_text_or_target(self):
        for ref, fragment in self.REVIEWED_ZERO_PARTS:
            surah = int(ref.split(':')[0])
            row = next(row for row in json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
                       if row['ref'] == ref)
            clause, part = next((clause, part) for clause in row['clauses'] for part in clause['hindi']
                                if part[0] == 0 and part[1] == fragment)
            with self.subTest(ref=ref, mutation='wrong local owner'), self.assertRaises(AssertionError):
                self.assert_reviewed_owner_zero(row, clause, [1, fragment])
            with self.subTest(ref=ref, mutation='different neutral text'), self.assertRaises(AssertionError):
                self.assert_reviewed_owner_zero(row, clause, [0, fragment + ' नया'])
            with self.subTest(ref=ref, mutation='wrong earlier target'), self.assertRaises(AssertionError):
                self.assert_reviewed_owner_zero(row, clause, [0, fragment, f'Q:{surah}:1:W:1'])
            without_explanation = dict(clause, note='')
            with self.subTest(ref=ref, mutation='missing clause explanation'), self.assertRaises(AssertionError):
                self.assert_reviewed_owner_zero(row, without_explanation, part)

    def test_independent_clause_and_cross_ayah_sentence_expectations(self):
        cases = json.loads((self.AUDIT / 'clause-cases.json').read_text())
        cache = {}

        def runtime(ref):
            surah, number = self.coordinate(ref)
            if surah not in cache:
                cache[surah] = json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
            return cache[surah][str(number)]

        for case in cases:
            row = runtime(case['ref'])
            with self.subTest(ref=case['ref']):
                if 'fullAyahEasy' in case:
                    self.assertEqual(row['fullAyahEasy'], case['fullAyahEasy'])
                for field in ('ending', 'endsWith'):
                    if field in case:
                        self.assertTrue(row['fullAyahEasy'].endswith(case[field]), (case, row['fullAyahEasy']))
                if 'noteContains' in case:
                    self.assertIn(case['noteContains'], ' '.join(clause['note'] for clause in row['clauses']))
                if 'continuesInto' in case:
                    self.assertGreater(self.coordinate(case['continuesInto']), self.coordinate(case['ref']))
                    self.assertTrue(runtime(case['continuesInto'])['fullAyahEasy'].startswith(case['nextStarts']))
                if 'sceneConcludesAt' in case:
                    self.assertGreaterEqual(self.coordinate(case['sceneConcludesAt']), self.coordinate(case['ref']))
                    self.assertTrue(runtime(case['sceneConcludesAt'])['fullAyahEasy'].startswith('उस दिन'))


class JuzOneToTenClarity(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = {
            row['ref']: row for s in range(1, 10)
            for row in json.loads((ROOT / f'data/easy-hindi/{s:03}.json').read_text())
            if s < 9 or int(row['ref'].split(':')[1]) <= 92
        }

    def test_scope_and_quotation_boundaries(self):
        self.assertEqual(len(self.rows), 1327)
        self.assertEqual(list(self.rows)[-1], '9:92')
        depth = 0
        for ref, row in self.rows.items():
            for char in row['fullAyahEasy']:
                depth += (char == '“') - (char == '”')
                if depth < 0:
                    self.fail(f'{ref} closes a quotation before it starts')
        self.assertEqual(depth, 0)
        self.assertIn('शैतान ने कहा, “मैं', self.rows['4:118']['fullAyahEasy'])
        self.assertIn('बदलेंगे।” और जो', self.rows['4:119']['fullAyahEasy'])
        self.assertIn('मार डाला।” लेकिन', self.rows['4:157']['fullAyahEasy'])

    def test_context_and_word_notes(self):
        for ref, word, context, note in [
            ('1:7', 6, 'सख़्त नाराज़गी हुई', 'सख़्त नाराज़गी'),
            ('2:97', 9, 'तुम्हारे दिल', 'नबी मुहम्मद'),
            ('2:184', 16, 'रोज़ा रखने की ताक़त रखते हुए भी रोज़ा न रखें', 'अगली आयत'),
            ('3:54', 1, 'और ईसा के विरोधियों ने चाल चली', 'साथियों की दुआ'),
            ('4:34', 29, 'और उन्हें हल्के से मारो', '“हल्के से” व्याख्या है'),
            ('4:119', 1, 'और मैं उन्हें ज़रूर भटकाऊँगा', 'शैतान'),
            ('5:27', 17, 'उसने कहा', 'क़बूल नहीं हुई'),
            ('5:27', 19, 'दूसरे ने कहा', 'क़बूल हुई'),
            ('6:59', 17, 'जिसकी … न', 'अपवाद'),
            ('7:164', 14, 'समझाने वालों ने जवाब दिया', 'दूसरे लोगों'),
            ('8:22', 8, 'जो', 'किन लोगों'),
            ('9:79', 14, 'उनका', 'सदक़ा देते हैं'),
            ('9:79', 17, 'ताने देने वालों का … उन्हीं पर', 'मज़ाक़ उड़ाया था'),
        ]:
            with self.subTest(ref=ref, word=word):
                token, = [t for c in self.rows[ref]['clauses'] for t in c['arTokens'] if t['id'] == f'w{word}']
                self.assertEqual(token['contextMeaning'], context)
                self.assertIn(note, token['teacherNote'])

    def test_conditions_questions_and_negation(self):
        for ref, phrase in [
            ('2:194', 'उसे उसी हद तक जवाब दो'),
            ('2:230', 'तीसरी बार तलाक़'),
            ('3:49', 'तुम क्या खाते हो'),
            ('6:30', 'हाँ, यह सच है'),
            ('6:59', 'एक भी पत्ता ऐसा नहीं गिरता जिसकी ख़बर उसे न हो'),
            ('8:25', 'सिर्फ़ ज़ुल्म करने वालों तक सीमित नहीं रहेगी'),
            ('8:73', 'अगर तुम एक-दूसरे की मदद न करोगे'),
        ]:
            self.assertIn(phrase, self.rows[ref]['fullAyahEasy'], ref)


class JuzEightNineTenGate(JuzTwentyThreeAndFourGate):
    """Keep all three reviewed paras, exact word targets and popup parity in CI."""

    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-08-10-final-audit-2026-12-07'
    JUZ = (8, 9, 10)
    BOUNDARIES = [(6, 111), (7, 88), (8, 41), (9, 93)]
    AYAH_TOTALS = [142, 159, 127]
    BODY_TOTALS = [2566, 2487, 2389]
    OPENING_TOTALS = [4, 4, 0]

    def test_final_juz_boundaries_and_complete_word_notes(self):
        metadata = (ROOT / 'source-vault/tanzil/quran-data.js').read_text()
        block = metadata.split('QuranData.Juz = [', 1)[1].split('];', 1)[0]
        starts = [tuple(map(int, pair)) for pair in re.findall(r'\[(\d+),\s*(\d+)\]', block)]
        self.assertEqual(starts[7:11], self.BOUNDARIES)
        allowed = json.loads((self.AUDIT / 'neutral-cases.json').read_text())
        expected_neutral = []
        for case in allowed:
            self.assertTrue(case['reason'].strip(), 'Supplied context needs an editorial explanation')
            expected_neutral.append((case['ref'], case['clauseStart'], case['text']))
        actual_neutral = []
        fresh = ROOT / 'docs/easy-hindi-reviews/juz-08-fresh-reread-2026-12-09'
        continuation_raw = (fresh / 'continuation-cases.json').read_bytes()
        self.assertEqual(hashlib.sha256(continuation_raw).hexdigest(),
                         '77fb7a2ccdd99b4c4844e2c2fd405cf2624d2cc9e53087ef6f626215a6533033',
                         'Only the nine independently reviewed Para 8 continuation fragments are accepted')
        continued_cases = json.loads(continuation_raw)
        self.assertEqual(len(continued_cases), 9)
        expected_continued, actual_continued, seen_cases = {}, {}, set()
        canonical = canonical_words()
        source_words = {
            'Q:6:156:W:1': ('أَن', ['ताकि', 'न']),
            'Q:7:59:W:2': ('أَرْسَلْنَا', ['हमने', 'भेजा']),
        }
        totals = [0, 0, 0]
        for surah in range(6, 10):
            sources = json.loads((ROOT / f'source-vault/easy-hindi/surah-{surah:03}.json').read_text())
            for row in sources:
                coordinate = self.coordinate(row['ref'])
                if not self.BOUNDARIES[0] <= coordinate < self.BOUNDARIES[-1]:
                    continue
                index = next(i for i in range(3) if self.BOUNDARIES[i] <= coordinate < self.BOUNDARIES[i+1])
                totals[index] += 1
                paragraph = row['fullAyahEasy']
                for case_index, case in enumerate(continued_cases):
                    if case['ref'] != row['ref']:
                        continue
                    self.assertNotIn(case_index, seen_cases)
                    seen_cases.add(case_index)
                    self.assertIn(case['continuedFrom'], source_words)
                    self.assertEqual(paragraph.count(case['anchor']), 1, case)
                    self.assertEqual(case['anchor'].count(case['text']), 1, case)
                    start = paragraph.index(case['anchor']) + case['anchor'].index(case['text'])
                    for position in range(start, start + len(case['text'])):
                        if self.visible(paragraph[position]):
                            target = (row['ref'], position)
                            self.assertNotIn(target, expected_continued, 'Independent continuation targets cannot overlap')
                            expected_continued[target] = case['continuedFrom']
                offset = 0
                for clause in row['clauses']:
                    visible_owners = set()
                    for part in clause['hindi']:
                        part_start = offset
                        self.assertEqual(paragraph[offset:offset + len(part[1])], part[1])
                        offset += len(part[1])
                        if not any(map(self.visible, part[1])):
                            continue
                        if part[0] == 0:
                            if len(part) == 3:
                                self.assertIsInstance(part[2], str)
                                self.assertIn(part[2], source_words, 'An earlier target must be one of the two exact reviewed sources')
                                check_continuation(part[2], row['ref'], canonical, part[1], row['ref'])
                                _, source_surah, source_ayah, _, source_word = part[2].split(':')
                                source_ref, word = f'{source_surah}:{source_ayah}', int(source_word)
                                self.assertEqual(canonical[source_ref][word - 1], source_words[part[2]][0])
                                self.assertIn(source_ref, clause['note'], 'The visible note must explain the exact earlier source')
                                source_row = next(source for source in sources if source['ref'] == source_ref)
                                links = [(link[0], link[1]) for current in source_row['clauses'] for link in current['links']
                                         if link[0] <= word <= link[1]]
                                self.assertEqual(links, [(word, word)], 'The earlier source is one exact Arabic word')
                                parts = [candidate for current in source_row['clauses'] for candidate in current['hindi']
                                         if candidate[0] == word or len(candidate) == 3
                                         and isinstance(candidate[2], list) and word in candidate[2]]
                                self.assertTrue(all(candidate[0] == word for candidate in parts),
                                                'Each continued source piece retains that Arabic word as primary owner')
                                self.assertEqual([''.join(char for char in candidate[1] if self.visible(char))
                                                  for candidate in parts], source_words[part[2]][1])
                                for position in range(part_start, offset):
                                    if self.visible(paragraph[position]):
                                        target = (row['ref'], position)
                                        self.assertNotIn(target, actual_continued)
                                        actual_continued[target] = part[2]
                            else:
                                self.assertEqual(part, [0, part[1]], 'Neutral text has neither a local nor an earlier target')
                                actual_neutral.append((row['ref'], clause['startWord'], part[1]))
                            continue
                        visible_owners.add(part[0])
                        if len(part) == 3:
                            visible_owners.update(part[2])
                    for first, last, *_ in clause['links']:
                        self.assertIn(first, visible_owners, (row['ref'], first))
                        if first == last:
                            continue
                        for word in range(first, last+1):
                            sense = row.get('wordMeanings', {}).get(str(word), {})
                            for field in ('baseMeaning', 'contextMeaning', 'teacherNote'):
                                self.assertTrue(sense.get(field, '').strip(), (row['ref'], word, field))
                    offset += 1
                self.assertEqual(offset, len(paragraph) + 1, 'All authored Hindi fragments reconstruct the complete ayah')
        self.assertEqual(totals, self.AYAH_TOTALS)
        self.assertEqual(actual_neutral, expected_neutral,
                         'Every meaningful unlinked fragment must be reviewed supplied context, never an omitted word link')
        self.assertEqual(seen_cases, set(range(9)), 'Every independent continued fragment is checked')
        self.assertEqual(actual_continued, expected_continued,
                         'All nine continued fragments must retain exactly their earlier Arabic sources, with no extras')

    def test_final_juz_reviewed_meanings_reach_runtime_and_export(self):
        self.assert_meaning_cases('base-cases.json', base_only=True)

    def test_every_reviewed_source_word_matches_runtime_and_export(self):
        JuzTwentySevenAndEightGate.test_every_reviewed_source_word_matches_runtime_and_export(self)

    def test_independent_fixtures_cover_each_reviewed_para(self):
        for name in ('literal-cases.json', 'base-cases.json', 'reverse-cases.json'):
            cases = json.loads((self.AUDIT / name).read_text())
            covered = set()
            self.assertTrue(cases, name)
            for case in cases:
                coordinate = self.coordinate(case['ref'])
                self.assertTrue(self.BOUNDARIES[0] <= coordinate < self.BOUNDARIES[-1], (name, case['ref']))
                covered.add(next(i+8 for i in range(3)
                                 if self.BOUNDARIES[i] <= coordinate < self.BOUNDARIES[i+1]))
            self.assertEqual(covered, {8, 9, 10}, name)


class JuzTenDeepReviewGate(JuzTwentyThreeAndFourGate):
    """Protect the fresh Arabic/Hindi readings with independent semantic cases."""

    AUDIT = ROOT / 'docs/easy-hindi-reviews/juz-10-deep-review-2026-12-09'
    JUZ = (10,)
    BOUNDARIES = [(8, 41), (9, 93)]
    AYAH_TOTALS = [127]

    def assert_reviewed_owner_zero(self, row, clause, part):
        self.fail(f'{row["ref"]}: every Para 10 Hindi lexical fragment needs its reviewed owner: {part!r}')

    def test_final_juz_reviewed_meanings_reach_runtime_and_export(self):
        self.assert_meaning_cases('base-cases.json', base_only=True)

    def test_complete_paragraph_and_summary_corrections(self):
        cases = reviewed_fixture_rows(self.AUDIT / 'text-cases.json')
        self.assertTrue(cases)
        packs = {surah: json.loads((ROOT / f'app/src/main/assets/easy-hindi/{surah:03}.json').read_text())['verses']
                 for surah in (8, 9)}
        seen = set()
        for case in cases:
            ref = self.coordinate(case['ref'])
            self.assertTrue(self.BOUNDARIES[0] <= ref < self.BOUNDARIES[1])
            self.assertNotIn(case['ref'], seen)
            seen.add(case['ref'])
            row = packs[ref[0]][str(ref[1])]
            for field in ('fullAyahEasy', 'teacherSummary'):
                if field in case:
                    self.assertEqual(case[field], row[field], (case['ref'], field))
        for case in json.loads((self.AUDIT / 'clause-cases.json').read_text()):
            surah, number = self.coordinate(case['ref'])
            self.assertTrue(self.BOUNDARIES[0] <= (surah, number) < self.BOUNDARIES[1])
            clauses = [c for c in packs[surah][str(number)]['clauses']
                       if c['links'][0][0] == case['startWord']]
            self.assertEqual(len(clauses), 1, case)
            self.assertEqual(clauses[0]['note'], case['note'], case)


class JuzTenToTwentyClarity(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = {
            row['ref']: row for surah in range(8, 30)
            for row in json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())
            if (8, 41) <= tuple(map(int, row['ref'].split(':'))) <= (29, 45)
        }

    def test_complete_scope_and_speech_boundaries(self):
        self.assertEqual(len(self.rows), 2185)
        self.assertEqual(sum(len(c['arTokens']) for r in self.rows.values() for c in r['clauses']), 28532)
        closing = {'“': '”', '‘': '’'}
        stack = []
        for ref, row in self.rows.items():
            for char in row['fullAyahEasy']:
                if char in closing:
                    self.assertEqual(char, '‘' if stack else '“', ref)
                    stack.append(closing[char])
                elif char in closing.values():
                    self.assertTrue(stack, ref)
                    self.assertEqual(stack.pop(), char, ref)
        self.assertEqual(stack, [])
        self.assertIn('नहीं उठाएगा।” क्यों नहीं! अल्लाह उसे ज़रूर दोबारा उठाएगा।',
                      self.rows['16:38']['fullAyahEasy'])
        self.assertIn('फ़रिश्ते ने कहा, “ऐसा ही होगा।', self.rows['19:21']['fullAyahEasy'])
        self.assertTrue(self.rows['22:15']['fullAyahEasy'].endswith('?'))
        # The three occurrences of झूठ have different grammatical roles.
        self.assertEqual([t['linkId'] for c in self.rows['21:18']['clauses']
                          for t in c['hiTokens'] if 'झूठ' in t['text']], ['w5', 'w6', 'w8'])

    def test_context_and_arabic_owner_of_changed_hindi(self):
        for ref, word, fragment, note in [
            ('10:37', 6, 'गढ़ा हुआ हो', 'खंडन'),
            ('11:13', 7, 'सूरहें', 'अध्याय'),
            ('12:26', 9, 'उस औरत के परिवार', 'गवाही'),
            ('12:27', 8, 'और यूसुफ़', 'कमीज़'),
            ('12:63', 8, 'अगली बार हमें', '12:60'),
            ('16:99', 3, 'शैतान का', 'पनाह'),
            ('20:78', 8, 'फ़िरऔन और उसकी सेना पर', 'पीछा करने वालों'),
            ('21:18', 6, 'सच झूठ का सिर कुचल देता है', 'मिसाल'),
            ('22:15', 16, 'उसे काट भी दे', 'चुनौती'),
            ('23:27', 17, 'एक जोड़ा', 'दो जीव'),
            ('24:23', 7, 'इल्ज़ाम लगाने वालों पर', 'पाकदामन'),
            ('24:33', 46, 'उन औरतों के लिए', 'जिन्हें मजबूर किया गया'),
            ('24:58', 14, 'वक़्तों पर', 'अलग-अलग'),
            ('25:36', 8, 'उन झुठलाने वालों को', 'मूसा और हारून'),
            ('26:60', 1, 'मूसा और बनी इसराईल का पीछा किया', 'फ़िरऔन'),
            ('28:15', 18, 'उसने मूसा से', 'मदद'),
            ('29:24', 11, 'इबराहीम को बचा लिया', 'आग'),
        ]:
            with self.subTest(ref=ref, word=word):
                clauses = self.rows[ref]['clauses']
                token, = [t for c in clauses for t in c['arTokens'] if t['id'] == f'w{word}']
                self.assertIn(note, token['teacherNote'])
                self.assertIn(fragment, token['contextMeaning'])
                ids = [t['linkId'] for c in clauses for t in c['hiTokens'] if fragment in t['text']]
                self.assertEqual(ids, [token['id']])


class JuzTwentyToThirtyClarity(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = {
            row['ref']: row for surah in range(27, 115)
            for row in json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())
            if tuple(map(int, row['ref'].split(':'))) >= (27, 56)
        }

    def test_scope_and_speech_across_ayah_boundaries(self):
        self.assertEqual(len(self.rows), 3022)
        self.assertEqual(sum(len(c['arTokens']) for r in self.rows.values() for c in r['clauses']), 28317)
        stack = []
        for ref, row in self.rows.items():
            for char in row['fullAyahEasy']:
                if char in '“‘':
                    self.assertEqual(char, '‘' if stack else '“', ref)
                    stack.append('’' if char == '‘' else '”')
                elif char in '”’':
                    self.assertTrue(stack, ref)
                    self.assertEqual(stack.pop(), char, ref)
        self.assertEqual(stack, [])
        self.assertIn('सच कर दिखाया।” बेशक हम', self.rows['37:105']['fullAyahEasy'])
        self.assertIn('“क्यों नहीं!” पहरेदार कहेंगे', self.rows['40:50']['fullAyahEasy'])
        self.assertIn('क्या पहली बार पैदा करने से हम थक गए?', self.rows['50:15']['fullAyahEasy'])
        self.assertIn('कि मैं अपने हिसाब का सामना करूँगा।', self.rows['69:20']['fullAyahEasy'])
        self.assertEqual(self.rows['80:41']['fullAyahEasy'], 'कालापन उन्हें ढक रहा होगा।')

    def test_distinct_owners_of_repeated_arabic_and_hindi(self):
        for ref, fragment, owners in [
                ('36:14', 'बस्ती वालों ने', ['w5']),
                ('36:14', 'रसूलों ने', ['w8']),
                ('40:50', 'पहरेदार', ['w1', 'w9']),
                ('40:50', 'आग में पड़े लोग', ['w7']),
                ('48:27', 'कुछ', ['w14', 'w16']),
                ('57:14', 'मुनाफ़िक़', ['w1']),
                ('60:10', 'दे दो', ['w27', 'w36']),
                ('60:10', 'उनके मेहर', ['w37']),
                ('75:16', 'साथ-साथ', ['w3']),
                ('75:16', 'क़ुरआन को', ['w6']),
                ('96:11', 'नमाज़ पढ़ने वाला', ['w3']),
                ('96:13', 'रोकने वाले ने', ['w3'])]:
            with self.subTest(ref=ref, fragment=fragment):
                tokens = [t for c in self.rows[ref]['clauses'] for t in c['hiTokens']]
                self.assertEqual([t['linkId'] for t in tokens if fragment in t['text']], owners)

    def test_all_101_fixture_changes_replay_and_keep_their_word(self):
        def lexical_chars(value):
            return ''.join(c for c in value if unicodedata.category(c)[0] in 'LMN')

        record = json.loads(CLARITY_101.read_bytes())
        self.assertEqual(record['edition'], '1.3.101')
        self.assertEqual(sum(len(v['changes']) for v in record['files'].values()), 149)
        for name, fixture in record['files'].items():
            path = ROOT / name
            cases = reviewed_fixture_rows(path)
            self.assertEqual(len(cases), len(json.loads(path.read_bytes())))
            for change in fixture['changes']:
                case = cases[change['index']]
                self.assertEqual(case, change['after'])
                ref = case['ref']
                if ref in self.rows:
                    row = self.rows[ref]
                else:
                    # The combined Juz 17–20 suite also uses wording from 1.3.100.
                    surah, number = map(int, ref.split(':'))
                    self.assertTrue(21 <= surah <= 29)
                    row = json.loads((ROOT / f'data/easy-hindi/{surah:03}.json').read_text())[number - 1]
                text = row['fullAyahEasy']
                if 'word' not in case:
                    self.assertEqual(text, case['text'])
                    continue
                word = 'w' + str(case['word'])
                token, = [t for c in row['clauses'] for t in c['arTokens'] if t['id'] == word]
                if 'base' in case:
                    self.assertEqual(token['baseMeaning'], case['base'])
                if 'context' in case:
                    self.assertEqual(token['contextMeaning'], case['context'])
                if 'noteContains' in case:
                    parts = case['noteContains']
                    for part in parts if isinstance(parts, list) else [parts]:
                        self.assertIn(part, token['teacherNote'])
                if 'hindi' in case:
                    selected = ''.join(t['text'] for c in row['clauses'] for t in c['hiTokens']
                                       if word == t['linkId'] or word in t.get('sharedWordIds', []))
                    self.assertEqual(lexical_chars(selected), lexical_chars(case['hindi']), ref)
                    self.assertEqual([v['word'] for v in change['before'].get('reverse', [])],
                                     [v['word'] for v in case.get('reverse', [])])
                for piece in case.get('pieces', [case] if 'anchor' in case else case.get('reverse', [])):
                    self.assertEqual(text.count(piece['anchor']), 1)
                    self.assertEqual(piece['anchor'].count(piece['text']), 1)


class JuzSeventeenReaderDataGate(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.rows = {}
        for surah in (21, 22):
            path = ROOT / 'data/easy-hindi' / f'{surah:03}.json'
            cls.rows.update((row['ref'], row) for row in json.loads(path.read_text()))

    def test_all_hindi_words_and_word_parts_have_owners(self):
        expected = {f'{surah}:{ayah}' for surah, last in ((21, 112), (22, 78))
                    for ayah in range(1, last + 1)}
        self.assertEqual(set(self.rows), expected)
        words = 0
        for ref, row in self.rows.items():
            for clause in row['clauses']:
                words += len(clause['arTokens'])
                for part in clause['hiTokens']:
                    if any(unicodedata.category(char)[0] in 'LMN' for char in part['text']):
                        self.assertIsNotNone(part['linkId'], (ref, part['text']))
        self.assertEqual(words, 2443)

    def test_vocatives_stay_with_their_request_or_instruction(self):
        for ref, expected in {
            '21:69': (1, 7), '21:89': (1, 11), '22:1': (1, 4),
            '22:5': (1, 26), '22:49': (1, 8), '22:73': (1, 6), '22:77': (1, 11),
        }.items():
            with self.subTest(ref=ref):
                clause = self.rows[ref]['clauses'][0]
                self.assertEqual((clause['startWord'], clause['endWord']), expected)

    def test_dependent_ayahs_render_as_continuous_hindi(self):
        for previous, following, start in (
            ('21:96', '21:97', 'और सच्चा वादा'),
            ('22:6', '22:7', 'और यह कि'),
            ('22:42', '22:43', 'और इबराहीम'),
            ('22:43', '22:44', 'और मदयन'),
        ):
            with self.subTest(previous=previous, following=following):
                self.assertTrue(self.rows[previous]['fullAyahEasy'].endswith(','))
                self.assertTrue(self.rows[following]['fullAyahEasy'].startswith(start))


if __name__ == '__main__':
    unittest.main()
