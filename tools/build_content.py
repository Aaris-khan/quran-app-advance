#!/usr/bin/env python3
"""Reproducible, offline-only content builder. Source Arabic is never rewritten."""
import ast
import hashlib
import json
import re
import sqlite3
import unicodedata
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
VAULT = ROOT / 'source-vault'
ASSETS = ROOT / 'app/src/main/assets'
RAW_SHA = '4b91f9e6e8ac645d039e4ed85b3be492e795232a31cd22d668ac58238722e26f'
GLOSS_REVIEW = ROOT / 'tools/quran_source_gloss_review.json'


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def shadow(text):
    # Comparison lane only. No original source field is normalized.
    text = unicodedata.normalize('NFC', text)
    return ''.join(c for c in text if not unicodedata.category(c).startswith('M')
                   and c not in '\u0640\u06de\u06e9\u06e5\u06e6').replace('ٱ', 'ا').strip()


def source_words(text):
    # Waqf/sajdah markers are retained in the display string, excluded from word IDs.
    return [(m.start(), m.end(), m.group()) for m in re.finditer(r'\S+', text)
            if any('\u0621' <= c <= '\u064a' or c == 'ٱ' for c in m.group())]


def usable_source_value(value):
    """A publisher's absence marker is not a translation or a recall answer."""
    if value is None or not value.strip() or value.strip() == '[[MISSING]]':
        return None
    return value


def align_source_words(body, candidates, arabic, reviewed=None):
    """Return verified canonical spans, never infer a shifted positional mapping."""
    if reviewed is None:
        if len(body) != len(candidates) or not all(
                shadow(token[2]) == shadow(arabic.get(key, ''))
                for token, (_, key) in zip(body, candidates)):
            return None
        return [(i, i, key) for i, (_, key) in enumerate(candidates, 1)]
    if ([token[2] for token in body] != reviewed['canonicalWords']
            or len(candidates) != reviewed['sourceWordCount']
            or len(reviewed['spans']) != len(candidates)):
        raise ValueError('Reviewed source span coordinates changed: ' + reviewed['ref'])
    result, next_word = [], 1
    for (first, last), (_, key) in zip(reviewed['spans'], candidates):
        if first != next_word or last < first or last > len(body):
            raise ValueError('Non-contiguous reviewed source span: ' + reviewed['ref'])
        canonical = ' '.join(token[2] for token in body[first - 1:last])
        source = arabic.get(key, '')
        # Only the pinned 5:52 spelling splits the last letter inside a single key.
        # Compare that one token without its stray space. Never join other tokens.
        if reviewed['ref'] == '5:52' and first == last == 12:
            if key != '14708' or source != 'دَآئِرَ ةٌۭ ۚ':
                raise ValueError('Reviewed source Arabic mismatch: 5:52')
            source = source.replace(' ', '', 1)
        # This source uses alif before the final pronoun in place of alif maqsura.
        # Accept only the reviewed pair here, without folding other spellings.
        if reviewed['ref'] == '11:13' and first == last == 3:
            if (key, canonical, source) != ('28315', 'ٱفْتَرَىٰهُ', 'افْتَرَاهُ ۖ'):
                raise ValueError('Reviewed source Arabic mismatch: 11:13')
            source = source.replace('اهُ', 'ىٰهُ')
        # The first source key in 80:25 omits the hamza above the alif.
        # Do not fold hamza elsewhere, or accept a different vowel or key.
        if reviewed['ref'] == '80:25' and first == last == 1:
            if (key, canonical, source) != ('75552', 'أَنَّا', 'اَنَّا'):
                raise ValueError('Reviewed source Arabic mismatch: 80:25')
            source = 'أ' + source[1:]
        if shadow(canonical) != shadow(source):
            raise ValueError('Reviewed source Arabic mismatch: ' + reviewed['ref'])
        result.append((first, last, key))
        next_word = last + 1
    if next_word != len(body) + 1:
        raise ValueError('Incomplete reviewed source span coverage: ' + reviewed['ref'])
    return result


def build():
    # A missing or edited source must not silently become a new release.
    lock = json.loads((ROOT / 'tools/source-lock.json').read_text())
    for relative, expected in lock['source_sha256'].items():
        source = VAULT / relative
        if not source.is_file() or digest(source) != expected:
            raise ValueError(f'Pinned source missing or changed: {relative}')
    raw = VAULT / 'tanzil/quran-uthmani.txt'
    if digest(raw) != RAW_SHA:
        raise ValueError('Quran source changed: release blocked')
    rows = []
    for line in raw.read_text().splitlines():
        if re.match(r'^\d+\|', line):
            s, a, text = line.split('|', 2)
            rows.append((int(s), int(a), text))
    if len(rows) != 6236 or len({(s, a) for s, a, _ in rows}) != 6236:
        raise ValueError('Incomplete or duplicate Quran coordinates')
    meta = (VAULT / 'tanzil/quran-data.js').read_text()
    suras = []
    for line in meta.split('QuranData.Sura = [', 1)[1].split('];', 1)[0].splitlines():
        line = line.strip().rstrip(',')
        if not re.match(r'^\[\d', line):
            continue
        v = ast.literal_eval(line)
        if len(v) != 8:
            continue
        name = v[4]
        if 'Ø' in name or 'Ù' in name:
            # Upstream metadata has mixed Windows-1252/Latin-1 mojibake.
            # Decode only the metadata label; preserve the archived bytes.
            name = b''.join(bytes([ord(c)]) if ord(c) < 256 else c.encode('cp1252') for c in name).decode('utf8')
        suras.append((len(suras) + 1, name, v[5], v[6], v[1], v[7]))
    if len(suras) != 114 or sum(s[4] for s in suras) != 6236:
        raise ValueError('Surah metadata differs from the Quran spine')
    for s in suras:
        if [a for sn, a, _ in rows if sn == s[0]] != list(range(1, s[4] + 1)):
            raise ValueError(f'Non-contiguous coordinates in surah {s[0]}')

    source_dir = VAULT / 'data-quran'
    def data(path):
        return json.loads((source_dir / path).read_text())
    mapping = data('word/word.json')
    arabic = data('word-text/uthmani-qurancom.json')
    glosses = {lang: data(f'word-translation/{lang}-qurancom.json') for lang in ('en', 'hi', 'ur')}
    translit = data('word-transliteration/en-qurancom.json')
    review = json.loads(GLOSS_REVIEW.read_text())
    if (review.get('schema') != 1
            or review.get('sourceCommit') != '023b2f59edcf5cea0f4218a50039c6e6fc7154bc'):
        raise ValueError('Source gloss review has an unsupported schema or source identity')
    reviewed_alignments = {item['ref']: item for item in review['alignments']}
    if len(reviewed_alignments) != len(review['alignments']):
        raise ValueError('Duplicate reviewed source alignment')
    reviewed_phrases = defaultdict(list)
    for phrase in review['phrases']:
        reviewed_phrases[phrase['ref']].append(phrase)
    withheld = {(item['ref'], item['language'], word)
                for item in review['withheld'] for word in item['words']}
    by_ayah = defaultdict(list)
    for key, m in mapping.items():
        by_ayah[(m['surah'], m['ayah'])].append((m['position'], key))
    for group in by_ayah.values():
        group.sort()
    ASSETS.mkdir(parents=True, exist_ok=True)
    output = ASSETS / 'quran.sqlite'
    temporary = ASSETS / 'quran.sqlite.tmp'
    temporary.unlink(missing_ok=True)
    db = sqlite3.connect(temporary)
    db.executescript('''
    PRAGMA page_size=4096;
    PRAGMA user_version=2;
    CREATE TABLE surah(id INTEGER PRIMARY KEY, arabic TEXT NOT NULL, name TEXT NOT NULL,
                      meaning TEXT NOT NULL, count INTEGER NOT NULL, revelation TEXT NOT NULL);
    CREATE TABLE ayah(id TEXT PRIMARY KEY, surah INTEGER NOT NULL, number INTEGER NOT NULL,
                     arabic TEXT NOT NULL, sha256 TEXT NOT NULL, ordinal INTEGER NOT NULL UNIQUE,
                     UNIQUE(surah,number));
    CREATE TABLE word(id TEXT PRIMARY KEY, ayah_id TEXT NOT NULL, position INTEGER NOT NULL,
                      start_cp INTEGER NOT NULL, end_cp INTEGER NOT NULL, arabic TEXT NOT NULL,
                      surface_key TEXT NOT NULL, gloss_en TEXT, gloss_hi TEXT, gloss_ur TEXT,
                      transliteration TEXT, source_ref TEXT, mapping_state TEXT NOT NULL,
                      FOREIGN KEY(ayah_id) REFERENCES ayah(id));
    CREATE INDEX words_by_ayah ON word(ayah_id,position);
    CREATE INDEX words_by_surface ON word(surface_key);
    CREATE TABLE source_gloss_span(
        ayah_id TEXT NOT NULL, language TEXT NOT NULL,
        first_word INTEGER NOT NULL, last_word INTEGER NOT NULL,
        arabic TEXT NOT NULL, gloss TEXT NOT NULL, source TEXT NOT NULL,
        PRIMARY KEY(ayah_id,language,first_word,last_word),
        FOREIGN KEY(ayah_id) REFERENCES ayah(id),
        CHECK(first_word > 0 AND last_word > first_word));
    CREATE TABLE provenance(key TEXT PRIMARY KEY, value TEXT NOT NULL);
    CREATE TABLE hadith_record(id TEXT PRIMARY KEY, collection TEXT NOT NULL, edition TEXT NOT NULL,
                     numbering_scheme TEXT NOT NULL, number TEXT NOT NULL, arabic TEXT NOT NULL,
                     matn TEXT, isnad TEXT, source_url TEXT NOT NULL, pack_id TEXT NOT NULL);
    CREATE TABLE grade_assertion(id TEXT PRIMARY KEY, record_id TEXT NOT NULL, grade TEXT NOT NULL,
                     grader TEXT NOT NULL, source_version TEXT NOT NULL);
    ''')
    db.executemany('INSERT INTO surah VALUES(?,?,?,?,?,?)', suras)
    unmatched, mapped, word_count, backup_verified_ayahs = [], 0, 0, 0
    reviewed_alignment_count = 0
    applied_phrase_count = 0
    applied_withheld = set()
    phrase_count = 0
    bismillah = rows[0][2]
    bismillah_shadow = [shadow(token[2]) for token in source_words(bismillah)]
    if len(bismillah_shadow) != 4:
        raise ValueError('Canonical Bismillah must contain exactly four source words')
    # Tanzil 1.1 deliberately spells the opening Bismillah of Surahs 95 and 97 with a
    # different diacritic shape. Their body words are text-aligned here, but the published
    # Aaris pronunciation catalog v1 was built before that alignment correction. Keep those
    # seven body words outside the v1 audio identity until replacement .aqp packs are published.
    text_only_audio_ayahs = {(95, 1), (97, 1)}
    for ordinal, (s, a, text) in enumerate(rows):
        aid = f'Q:{s}:{a}'
        db.execute('INSERT INTO ayah VALUES(?,?,?,?,?,?)',
                   (aid, s, a, text, hashlib.sha256(text.encode()).hexdigest(), ordinal))
        tokens = source_words(text)
        # Tanzil txt-2 embeds the opening basmala in first ayahs (except 1 and 9).
        # Validate it structurally after removing diacritics instead of requiring byte identity:
        # 95:1 and 97:1 intentionally use بِّسْمِ while the other openings use بِسْمِ.
        prefatory = a == 1 and s not in (1, 9)
        if prefatory:
            if len(tokens) < 5 or [shadow(token[2]) for token in tokens[:4]] != bismillah_shadow:
                raise ValueError(f'Unexpected Tanzil Bismillah structure at {aid}')
        prefix_count = 4 if prefatory else 0
        candidates = by_ayah.get((s, a), [])
        body = tokens[prefix_count:]
        ref = f'{s}:{a}'
        spans = align_source_words(body, candidates, arabic, reviewed_alignments.get(ref))
        valid = spans is not None
        by_position, phrase_words = {}, set()
        if valid:
            for first, last, key in spans:
                for position in range(first, last + 1):
                    by_position[position] = (key, first, last)
                if first != last:
                    phrase_words.update(range(first, last + 1))
                    source_arabic = ' '.join(token[2] for token in body[first - 1:last])
                    for lang in ('en', 'hi', 'ur'):
                        # A reviewed phrase can cover the whole joined key plus
                        # a preposition (Hindi 37:130). Emit it only once below.
                        if any(p['language'] == lang and first <= p['sourceWord'] <= last
                               and p['firstWord'] <= first and last <= p['lastWord']
                               for p in reviewed_phrases.get(ref, [])):
                            continue
                        value = usable_source_value(glosses[lang].get(key))
                        if value is not None:
                            db.execute('INSERT INTO source_gloss_span VALUES(?,?,?,?,?,?,?)',
                                       (aid, lang, first, last, source_arabic, value,
                                        f'data-quran:023b2f59:{key}'))
                            phrase_count += 1
            if ref in reviewed_alignments:
                reviewed_alignment_count += 1
        phrase_gloss_words = set()
        for phrase in reviewed_phrases.get(ref, []):
            first, last, position = phrase['firstWord'], phrase['lastWord'], phrase['sourceWord']
            lang = phrase['language']
            if (not valid or position not in by_position or not 1 <= first < last <= len(body)
                    or not first <= position <= last):
                raise ValueError('Reviewed source phrase has no aligned span: ' + ref)
            key, key_first, key_last = by_position[position]
            if not first <= key_first <= key_last <= last:
                raise ValueError('Reviewed phrase splits a joined source key: ' + ref)
            source_arabic = ' '.join(token[2] for token in body[first - 1:last])
            if (shadow(source_arabic) != shadow(phrase['arabic'])
                    or glosses[lang].get(key) != phrase['gloss']):
                raise ValueError('Reviewed source phrase changed: ' + ref)
            db.execute('INSERT INTO source_gloss_span VALUES(?,?,?,?,?,?,?)',
                       (aid, lang, first, last, source_arabic, phrase['gloss'],
                        f'data-quran:023b2f59:{key}'))
            # Only an explicit reviewed entry can move copies off adjacent keys.
            # Real word repetitions (e.g. 17:7) retain their individual meanings.
            positions = range(first, last + 1) if phrase.get('repeatedOnEachWord') else (position,)
            for word in positions:
                if glosses[lang].get(by_position[word][0]) != phrase['gloss']:
                    raise ValueError('Reviewed repeated source gloss changed: ' + ref)
                phrase_gloss_words.add((lang, word))
            phrase_count += 1
            applied_phrase_count += 1
        if valid:
            # Second-source verification lane: the hash-locked Quran.com/Data-Quran
            # Uthmani word coordinates agree with this Tanzil ayah body after comparison-only
            # mark folding. Verification never replaces or rewrites canonical Tanzil display text.
            backup_verified_ayahs += 1
        else:
            unmatched.append({'ayah': aid, 'source_words': len(body), 'gloss_words': len(candidates),
                              'reason': 'word count or Arabic parity mismatch; no body gloss attached'})
        for i, (start, end, token) in enumerate(tokens):
            # Prefatory IDs are separate from canonical ayah word coordinates.
            pre = i < prefix_count
            position = i + 1 - prefix_count
            key = str(i + 1) if pre else (by_position[position][0] if valid else None)
            wid = f'{aid}:B:{i+1}' if pre else f'{aid}:W:{position}'
            shared_source = not pre and position in phrase_words
            if not pre and key:
                for lang in ('en', 'hi', 'ur'):
                    if (ref, lang, position) in withheld:
                        applied_withheld.add((ref, lang, position))
            g = [usable_source_value(glosses[lang].get(key))
                 if key and not shared_source and (lang, position) not in phrase_gloss_words
                 and (ref, lang, position) not in withheld else None
                 for lang in ('en', 'hi', 'ur')]
            if key:
                mapped += 1
            mapping_state = 'UNMAPPED'
            if key:
                mapping_state = ('SOURCE_ALIGNED_PHRASE_TEXT_ONLY' if shared_source else
                                 'SOURCE_ALIGNED_TEXT_ONLY'
                                 if not pre and ((s, a) in text_only_audio_ayahs
                                                 or ref in reviewed_alignments)
                                 else 'SOURCE_ALIGNED')
            db.execute('INSERT INTO word VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)',
                       (wid, aid, position, start, end, token, shadow(token), *g,
                        usable_source_value(translit.get(key)) if key and not shared_source else None,
                        f'data-quran:023b2f59:{key}' if key else None,
                        mapping_state))
            word_count += 1
    if backup_verified_ayahs + len(unmatched) != 6236:
        raise ValueError(
            f'Quran second-source accounting failed: '
            f'{backup_verified_ayahs}+{len(unmatched)} != 6236'
        )
    if reviewed_alignment_count != len(reviewed_alignments):
        raise ValueError('Not every reviewed source alignment was applied')
    if applied_phrase_count != len(review['phrases']):
        raise ValueError('Not every reviewed source phrase was applied')
    if applied_withheld != withheld:
        raise ValueError('Not every reviewed unreliable source gloss was withheld')
    (ASSETS/'licenses').mkdir(exist_ok=True)
    copyright_start = raw.read_text().index('#  Tanzil Quran Text')
    notice = '\n'.join(line.removeprefix('#').removeprefix(' ') for line in raw.read_text()[copyright_start:].splitlines()
                       if not line.startswith('#===')) + '\n'
    (ASSETS/'licenses/TANZIL.txt').write_text(notice)
    (ASSETS/'licenses/DATA-QURAN.txt').write_text((source_dir/'LICENSE').read_text())
    attribution = ('Quran Arabic: Tanzil Project, Uthmani 1.1. https://tanzil.net/\n'
                   'Word glosses/transliteration: Data Quran, collected by Hablullah team from Quran.com; '
                   'archived at https://github.com/mamun-al-abdullah/quran commit 023b2f59edcf5cea0f4218a50039c6e6fc7154bc.\n'
                   'https://creativecommons.org/licenses/by-nc-nd/4.0/ — non-commercial, unchanged source values.\n'
                   'These are imported source glosses, not a newly reviewed Aaris translation or tafsir. '
                   'Surface alignment is an integrity check, not scholarly validation.\n'
                   'Amiri Quran: Amiri Project Authors, SIL OFL 1.1. https://github.com/aliftype/amiri\n')
    (ASSETS/'licenses/ATTRIBUTION.txt').write_text(attribution)
    for k, v in {'pack_id':'quran-core-1', 'raw_sha256':RAW_SHA,'quran_source':'https://tanzil.net/',
                 'gloss_status':'SOURCE_IMPORTED_NOT_INDEPENDENTLY_REVIEWED',
                 'backup_quran_source':'Data Quran mirror of Quran.com Uthmani word text',
                 'backup_quran_policy':'SECOND_SOURCE_VERIFICATION_ONLY; TANZIL_REMAINS_CANONICAL',
                 'backup_quran_verified_ayahs':str(backup_verified_ayahs),
                 'backup_quran_unverified_ayahs':str(len(unmatched)),
                 'word_gloss_review_sha256':digest(GLOSS_REVIEW),
                 'word_gloss_policy':'MISSING_IS_NULL; REVIEWED_PHRASES_HAVE_EXPLICIT_SPANS',
                 'distribution':'NON_COMMERCIAL_PREVIEW','attribution':attribution}.items():
        db.execute('INSERT INTO provenance VALUES(?,?)', (k, v))
    db.commit()
    # Stable semantic identity for word-audio timing. Never bind audio to raw SQLite bytes:
    # SQLite serialization may differ across engine versions while canonical word identities stay
    # identical. Hash the exact SOURCE_ALIGNED :W: coordinates + Arabic used by playback instead.
    audio_alignment=hashlib.sha256()
    audio_words=0
    for wid,aid,position,word_arabic in db.execute(
            "SELECT id,ayah_id,position,arabic FROM word "
            "WHERE position>0 AND id LIKE '%:W:%' AND mapping_state='SOURCE_ALIGNED' ORDER BY id"):
        audio_alignment.update(f"{wid}\\t{aid}\\t{position}\\t{word_arabic}\\n".encode('utf-8'))
        audio_words += 1
    if audio_words != 77326:
        raise ValueError(f'Canonical Quran audio word identities changed: {audio_words}')
    audio_alignment_sha256=audio_alignment.hexdigest()
    text_only_audio_words=db.execute(
        "SELECT count(*) FROM word WHERE mapping_state IN "
        "('SOURCE_ALIGNED_TEXT_ONLY','SOURCE_ALIGNED_PHRASE_TEXT_ONLY')"
    ).fetchone()[0]
    if text_only_audio_words != 107:
        raise ValueError(f'Expected 107 text-aligned words deferred from audio v1, found {text_only_audio_words}')
    if db.execute('PRAGMA integrity_check').fetchone()[0] != 'ok':
        raise ValueError('SQLite integrity validation failed')
    if db.execute('PRAGMA foreign_key_check').fetchall():
        raise ValueError('Broken canonical content references')
    db.execute('VACUUM')
    db.close()
    temporary.replace(output)
    manifest = {'schema_version':2,'pack_id':'quran-core-1','content_version':'1.1.3',
                'quran_source_sha256':RAW_SHA,'sqlite_sha256':digest(output),
                'audio_alignment_sha256':audio_alignment_sha256,'audio_alignment_words':audio_words,
                'audio_deferred_text_aligned_words':text_only_audio_words,
                'surahs':114,'ayahs':6236,'words':word_count,'source_aligned_words':mapped,
                'unmapped_ayah_count':len(unmatched), 'distribution':'NON_COMMERCIAL_PREVIEW',
                'review_status':'SOURCE_IMPORTED; linguistic review pending',
                'gloss_source_commit':'023b2f59edcf5cea0f4218a50039c6e6fc7154bc',
                'backup_quran_source':'Data Quran mirror of Quran.com Uthmani word text',
                'backup_quran_source_commit':'023b2f59edcf5cea0f4218a50039c6e6fc7154bc',
                'backup_quran_word_text_sha256':lock['source_sha256']['data-quran/word-text/uthmani-qurancom.json'],
                'backup_quran_verified_ayahs':backup_verified_ayahs,
                'backup_quran_unverified_ayahs':len(unmatched),
                'backup_quran_policy':'SECOND_SOURCE_VERIFICATION_ONLY; TANZIL_REMAINS_CANONICAL',
                'word_gloss_review_sha256':digest(GLOSS_REVIEW),
                'source_gloss_spans':phrase_count,
                'reviewed_source_alignment_ayahs':reviewed_alignment_count,
                'builder_version':'3','signature':None,'update_policy':'APK_BUNDLED_ONLY',
                'sources':{relative:digest(VAULT/relative) for relative in sorted(lock['source_sha256'])}}
    (ASSETS/'content-manifest.json').write_text(json.dumps(manifest, indent=2)+'\n')
    report = {'summary':{k:manifest[k] for k in (
                  'surahs','ayahs','words','source_aligned_words','audio_alignment_words',
                  'audio_deferred_text_aligned_words','unmapped_ayah_count',
                  'backup_quran_verified_ayahs','backup_quran_unverified_ayahs',
                  'source_gloss_spans','reviewed_source_alignment_ayahs')},
              'backup_source':{
                  'name':manifest['backup_quran_source'],
                  'commit':manifest['backup_quran_source_commit'],
                  'sha256':manifest['backup_quran_word_text_sha256'],
                  'policy':manifest['backup_quran_policy']},
              'unmapped':unmatched,
              'word_gloss_review': review,
              'policy':'Fail closed per ayah; never infer shifted word mappings. Explicit reviewed spans must cover and match the complete canonical Arabic sequence. Source phrase glosses remain separate from individual word meanings. The Quran.com/Data-Quran word text is a second-source verification lane only and never overwrites canonical Tanzil display text. Text-aligned words excluded from the pinned audio v1 identity remain explicitly marked until replacement audio containers are published.'}
    (ROOT/'docs/content-validation.json').write_text(json.dumps(report, indent=2)+'\n')
    print(json.dumps(report['summary']))
    print('Pack SHA-256:', manifest['sqlite_sha256'])


if __name__ == '__main__':
    build()
    from build_translations import main as build_translations
    build_translations()
    from build_easy_hindi import main as build_easy_hindi
    build_easy_hindi()
