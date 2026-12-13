#!/usr/bin/env python3
"""Regression checks for source gloss scope and stable Quran word identities."""
import copy
import hashlib
import json
import sqlite3
import unittest

from build_content import ROOT, align_source_words, source_words, usable_source_value


class QuranGlossMapping(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        source = ROOT / 'source-vault/data-quran'
        cls.mapping = json.loads((source / 'word/word.json').read_text())
        cls.arabic = json.loads((source / 'word-text/uthmani-qurancom.json').read_text())
        cls.review = json.loads((ROOT / 'tools/quran_source_gloss_review.json').read_text())
        cls.alignment = cls.review['alignments'][0]
        line = next(line for line in (ROOT / 'source-vault/tanzil/quran-uthmani.txt').read_text().splitlines()
                    if line.startswith('2|181|'))
        cls.body = source_words(line.split('|', 2)[2])
        cls.candidates = sorted((record['position'], key) for key, record in cls.mapping.items()
                                if (record['surah'], record['ayah']) == (2, 181))
        cls.db = sqlite3.connect(f"file:{ROOT / 'app/src/main/assets/quran.sqlite'}?mode=ro", uri=True)
        cls.db.row_factory = sqlite3.Row

    @classmethod
    def tearDownClass(cls):
        cls.db.close()

    def test_missing_publisher_markers_are_absence_not_meaning(self):
        for value in (None, '', ' ', '[[MISSING]]', ' [[MISSING]] '):
            self.assertIsNone(usable_source_value(value))
        self.assertEqual(usable_source_value('नहीं पसंद करता'), 'नहीं पसंद करता')
        self.assertEqual(usable_source_value('  original text  '), '  original text  ')

    def test_joined_source_requires_explicit_reviewed_span(self):
        self.assertIsNone(align_source_words(self.body, self.candidates, self.arabic))
        spans = align_source_words(self.body, self.candidates, self.arabic, self.alignment)
        self.assertEqual(spans[:4], [(1, 1, '3287'), (2, 2, '3288'),
                                    (3, 4, '3289'), (5, 5, '3290')])
        self.assertEqual(spans[-1], (14, 14, '3299'))
        self.assertEqual([word for first, last, _ in spans for word in range(first, last + 1)],
                         list(range(1, 15)))

    def test_review_does_not_accept_changed_arabic_or_shifted_coordinates(self):
        arabic = dict(self.arabic)
        arabic['3290'] = arabic['3291']
        with self.assertRaisesRegex(ValueError, 'Arabic mismatch'):
            align_source_words(self.body, self.candidates, arabic, self.alignment)
        changed = copy.deepcopy(self.alignment)
        changed['spans'][3] = [6, 6]
        with self.assertRaisesRegex(ValueError, 'Non-contiguous'):
            align_source_words(self.body, self.candidates, self.arabic, changed)
        with self.assertRaisesRegex(ValueError, 'coordinates changed'):
            align_source_words(self.body[:-1], self.candidates, self.arabic, self.alignment)

    def test_pack_never_exposes_publisher_missing_marker(self):
        self.assertEqual(self.db.execute('PRAGMA user_version').fetchone()[0], 2)
        count = self.db.execute("SELECT count(*) FROM word WHERE gloss_en LIKE '%[[MISSING]]%' "
                                "OR gloss_hi LIKE '%[[MISSING]]%' OR gloss_ur LIKE '%[[MISSING]]%' "
                                "OR transliteration LIKE '%[[MISSING]]%'").fetchone()[0]
        self.assertEqual(count, 0)

    def test_181_restores_following_word_without_fabricating_individual_phrase_gloss(self):
        words = self.db.execute("SELECT * FROM word WHERE ayah_id='Q:2:181' ORDER BY position").fetchall()
        self.assertEqual(len(words), 14)
        self.assertEqual([word['arabic'] for word in words], [token[2] for token in self.body])
        for position in (3, 4):
            word = words[position - 1]
            self.assertEqual(word['mapping_state'], 'SOURCE_ALIGNED_PHRASE_TEXT_ONLY')
            self.assertEqual(word['source_ref'], 'data-quran:023b2f59:3289')
            self.assertTrue(all(word[field] is None for field in ('gloss_hi', 'gloss_en', 'gloss_ur', 'transliteration')))
        self.assertEqual(words[4]['source_ref'], 'data-quran:023b2f59:3290')
        self.assertEqual(words[4]['gloss_hi'], 'उसने सुना उसे')
        self.assertEqual(words[4]['gloss_en'], 'he (has) heard [it]')
        self.assertIsNone(words[4]['gloss_ur'])  # The archived Urdu value is displaced.
        following = self.db.execute("SELECT source_ref,gloss_en FROM word WHERE id='Q:2:182:W:1'").fetchone()
        self.assertEqual(tuple(following), ('data-quran:023b2f59:3300', 'But whoever'))
        phrase = self.db.execute("SELECT first_word,last_word,gloss FROM source_gloss_span "
                                 "WHERE ayah_id='Q:2:181' AND language='hi'").fetchone()
        self.assertEqual(tuple(phrase), (3, 4, 'बाद उसके जो'))

    def test_negation_is_retained_only_on_its_complete_source_phrase(self):
        # Independently written semantic regressions: the negative source phrase
        # cannot become the answer for the affirmative verb or the noun alone.
        for ayah, word, expected in ((190, 12, 'नहीं पसंद करता'),
                                     (236, 2, 'नहीं कोई गुनाह'),
                                     (249, 38, 'नहीं कोई ताक़त')):
            with self.subTest(ayah=ayah):
                raw = self.db.execute('SELECT gloss_hi FROM word WHERE id=?',
                                      (f'Q:2:{ayah}:W:{word}',)).fetchone()[0]
                self.assertIsNone(raw)
                phrase = self.db.execute('SELECT first_word,last_word,gloss FROM source_gloss_span '
                                         'WHERE ayah_id=? AND language=? AND last_word=?',
                                         (f'Q:2:{ayah}', 'hi', word)).fetchone()
                self.assertEqual(tuple(phrase), (word - 1, word, expected))
        self.assertEqual(self.db.execute('SELECT count(*) FROM source_gloss_span').fetchone()[0], 2413)

    def test_all_declared_spans_keep_the_exact_value_off_the_individual_word(self):
        for item in self.review['phrases']:
            ref, lang = 'Q:' + item['ref'], item['language']
            self.assertIn(lang, ('hi', 'en', 'ur'))
            source = self.db.execute('SELECT * FROM word WHERE ayah_id=? AND position=?',
                                     (ref, item['sourceWord'])).fetchone()
            self.assertIsNone(source['gloss_' + lang], item)
            if item.get('repeatedOnEachWord'):
                words = self.db.execute(
                    'SELECT * FROM word WHERE ayah_id=? AND position BETWEEN ? AND ?',
                    (ref, item['firstWord'], item['lastWord'])).fetchall()
                self.assertEqual(len(words), item['lastWord'] - item['firstWord'] + 1)
                self.assertTrue(all(word['gloss_' + lang] is None for word in words), item)
                self.assertGreater(len({word['surface_key'] for word in words}), 1, item)
            span = self.db.execute(
                'SELECT arabic,gloss,source FROM source_gloss_span WHERE ayah_id=? AND language=? '
                'AND first_word=? AND last_word=?',
                (ref, lang, item['firstWord'], item['lastWord'])).fetchone()
            self.assertEqual(tuple(span), (item['arabic'], item['gloss'], source['source_ref']), item)

    def test_complete_negatives_and_rhetorical_questions(self):
        for ref, first, last, lang, gloss in (
                ('2:255', 8, 9, 'hi', 'नहीं पकड़ती उसे'),
                ('9:74', 3, 4, 'en', '(that) they said nothing'),
                ('9:92', 9, 10, 'hi', 'नहीं मैं पाता'),
                ('10:37', 17, 18, 'hi', 'नहीं कोई शक'),
                ('16:38', 5, 6, 'hi', 'नहीं उठाएगा'),
                ('25:58', 5, 6, 'en', 'does not die'),
                ('28:23', 20, 21, 'hi', 'नहीं हम पानी पिलातीं'),
                ('29:2', 9, 10, 'hi', 'ना वो आज़माए जाऐंगे')):
            rows = self.db.execute('SELECT * FROM word WHERE ayah_id=? AND position BETWEEN ? AND ?',
                                   ('Q:' + ref, first, last)).fetchall()
            self.assertEqual([r['gloss_' + lang] for r in rows], [None, None])
            span = self.db.execute('SELECT gloss FROM source_gloss_span WHERE ayah_id=? AND language=? '
                                   'AND first_word=? AND last_word=?', ('Q:' + ref, lang, first, last)).fetchone()
            self.assertEqual(span[0], gloss)
        for word in ('5:59:W:4', '6:47:W:10', '7:147:W:8', '9:52:W:2',
                     '10:52:W:8', '12:64:W:2', '17:93:W:22', '21:3:W:7', '27:90:W:8'):
            row = self.db.execute('SELECT surface_key,gloss_hi FROM word WHERE id=?', ('Q:' + word,)).fetchone()
            self.assertEqual(tuple(row), ('هل', None))

    def test_552_stray_space_is_specific_to_the_reviewed_token(self):
        item = next(a for a in self.review['alignments'] if a['ref'] == '5:52')
        body = source_words(' '.join(item['canonicalWords']))
        candidates = sorted((record['position'], key) for key, record in self.mapping.items()
                            if (record['surah'], record['ayah']) == (5, 52))
        self.assertIsNone(align_source_words(body, candidates, self.arabic))
        self.assertEqual(align_source_words(body, candidates, self.arabic, item)[11], (12, 12, '14708'))
        for key, value in [('14708', self.arabic['14708'].replace(' ', '  ')),
                           ('14708', self.arabic['14707']), ('14709', 'ف عسى')]:
            with self.assertRaisesRegex(ValueError, 'Arabic mismatch'):
                align_source_words(body, candidates, {**self.arabic, key: value}, item)
        row = self.db.execute("SELECT arabic,gloss_hi,mapping_state FROM word WHERE id='Q:5:52:W:12'").fetchone()
        self.assertEqual(tuple(row), ('دَآئِرَةٌ', 'कोई गर्दिश/मुसीबत', 'SOURCE_ALIGNED_TEXT_ONLY'))

    def test_86_join_does_not_shift_following_word(self):
        rows = self.db.execute("SELECT * FROM word WHERE ayah_id='Q:8:6' ORDER BY position").fetchall()
        self.assertEqual(len(rows), 12)
        for row in rows[3:5]:
            self.assertEqual(row['mapping_state'], 'SOURCE_ALIGNED_PHRASE_TEXT_ONLY')
            self.assertEqual(row['source_ref'], 'data-quran:023b2f59:22614')
            self.assertTrue(all(row[f] is None for f in ('gloss_hi', 'gloss_en', 'gloss_ur', 'transliteration')))
        self.assertEqual((rows[5]['source_ref'], rows[5]['gloss_hi']),
                         ('data-quran:023b2f59:22615', 'वो वाज़ेह हो गया था'))
        spans = self.db.execute("SELECT language,arabic FROM source_gloss_span WHERE ayah_id='Q:8:6' "
                                "AND first_word=4 AND last_word=5 ORDER BY language").fetchall()
        self.assertEqual([tuple(r) for r in spans], [(lang, 'بَعْدَ مَا') for lang in ('en', 'hi', 'ur')])

    def test_1113_only_accepts_the_pinned_alif_spelling(self):
        item = next(a for a in self.review['alignments'] if a['ref'] == '11:13')
        body = source_words(' '.join(item['canonicalWords']))
        candidates = sorted((v['position'], k) for k, v in self.mapping.items()
                            if (v['surah'], v['ayah']) == (11, 13))
        self.assertIsNone(align_source_words(body, candidates, self.arabic))
        self.assertEqual(align_source_words(body, candidates, self.arabic, item)[2], (3, 3, '28315'))
        for key, value in [('28315', 'افترى'), ('28316', 'قال')]:
            with self.assertRaisesRegex(ValueError, 'Arabic mismatch'):
                align_source_words(body, candidates, {**self.arabic, key: value}, item)
        row = self.db.execute("SELECT arabic,gloss_hi,mapping_state FROM word WHERE id='Q:11:13:W:3'").fetchone()
        self.assertEqual(tuple(row), ('ٱفْتَرَىٰهُ', 'उसने गढ़ लिया उसे', 'SOURCE_ALIGNED_TEXT_ONLY'))

    def test_1337_joined_words_keep_the_following_source_in_place(self):
        words = self.db.execute("SELECT * FROM word WHERE ayah_id='Q:13:37' ORDER BY position").fetchall()
        self.assertEqual(len(words), 20)
        for word in words[7:9]:
            self.assertEqual(word['source_ref'], 'data-quran:023b2f59:32556')
            self.assertEqual(word['mapping_state'], 'SOURCE_ALIGNED_PHRASE_TEXT_ONLY')
            self.assertTrue(all(word[f] is None for f in ('gloss_hi', 'gloss_en', 'gloss_ur', 'transliteration')))
        self.assertEqual((words[9]['source_ref'], words[9]['gloss_hi']),
                         ('data-quran:023b2f59:32557', 'आ गया आपके पास'))
        self.assertIsNone(words[15]['gloss_hi'])
        self.assertEqual(words[19]['source_ref'], 'data-quran:023b2f59:32567')
        spans = self.db.execute("SELECT language,gloss FROM source_gloss_span WHERE ayah_id='Q:13:37' "
                                "AND first_word=8 AND last_word=9 ORDER BY language").fetchall()
        self.assertEqual([tuple(r) for r in spans], [('en', 'after what'), ('hi', 'बाद इसके जो'),
                                                     ('ur', 'اس کے بعد کہ')])

    def test_three_word_glosses_are_never_taught_as_single_words(self):
        for ref, first, last, meaning in [('11:13', 13, 15, 'besides Allah'),
                                          ('16:38', 5, 7, 'Allah will not resurrect')]:
            values = self.db.execute('SELECT gloss_en FROM word WHERE ayah_id=? AND position BETWEEN ? AND ?',
                                     ('Q:' + ref, first, last)).fetchall()
            self.assertEqual([v[0] for v in values], [None, None, None])
            spans = self.db.execute("SELECT first_word,last_word,gloss FROM source_gloss_span "
                                    "WHERE ayah_id=? AND language='en' AND first_word BETWEEN ? AND ?",
                                    ('Q:' + ref, first, last)).fetchall()
            self.assertEqual([tuple(r) for r in spans], [(first, last, meaning)])

    def test_real_repetitions_still_have_individual_meanings(self):
        for ref, positions, gloss in [('17:7', (2, 3), 'you do good'), ('26:130', (2, 3), 'you seize')]:
            words = self.db.execute('SELECT surface_key,gloss_en FROM word WHERE ayah_id=? '
                                    'AND position BETWEEN ? AND ?', ('Q:' + ref, *positions)).fetchall()
            self.assertEqual([w['gloss_en'] for w in words], [gloss, gloss])
            self.assertEqual(words[0]['surface_key'], words[1]['surface_key'])

    def test_withheld_glosses_do_not_become_recall_answers(self):
        for item in self.review['withheld']:
            for position in item['words']:
                word = self.db.execute('SELECT * FROM word WHERE ayah_id=? AND position=?',
                                       ('Q:' + item['ref'], position)).fetchone()
                self.assertIsNone(word['gloss_' + item['language']], item)
        for ref, first in [('24:50', 9), ('27:18', 13)]:
            self.assertIsNone(self.db.execute("SELECT 1 FROM source_gloss_span WHERE ayah_id=? "
                                              "AND first_word=? AND language='en'", ('Q:' + ref, first)).fetchone())

    def test_juz_ten_to_twenty_word_coordinates_are_source_aligned(self):
        count, missing = self.db.execute(
            "SELECT count(*), sum(w.mapping_state='UNMAPPED') FROM word w JOIN ayah a ON w.ayah_id=a.id "
            "WHERE w.position>0 AND (a.surah>8 OR (a.surah=8 AND a.number>=41)) "
            "AND (a.surah<29 OR (a.surah=29 AND a.number<=45))").fetchone()
        self.assertEqual((count, missing), (28532, 0))

    def test_juz_twenty_to_thirty_has_no_unmapped_body_words(self):
        result = self.db.execute(
            "SELECT count(*), count(distinct ayah_id), sum(mapping_state='UNMAPPED') "
            "FROM word JOIN ayah ON ayah_id=ayah.id WHERE position>0 "
            "AND (surah>27 OR (surah=27 AND number>=56))").fetchone()
        self.assertEqual(tuple(result), (28317, 3022, 0))

    def test_37130_keeps_the_joined_name_and_hindi_preposition_together(self):
        words = self.db.execute(
            "SELECT * FROM word WHERE ayah_id='Q:37:130' ORDER BY position").fetchall()
        self.assertEqual([w['arabic'] for w in words], ['سَلَٰمٌ', 'عَلَىٰٓ', 'إِلْ', 'يَاسِينَ'])
        self.assertEqual([w['source_ref'].split(':')[-1] for w in words],
                         ['58036', '58037', '58038', '58038'])
        self.assertEqual([w['gloss_hi'] for w in words], ['सलाम हो', None, None, None])
        self.assertEqual(words[1]['gloss_en'], 'upon')
        for word in words[2:]:
            self.assertEqual(word['mapping_state'], 'SOURCE_ALIGNED_PHRASE_TEXT_ONLY')
            self.assertTrue(all(word[key] is None for key in ('gloss_en', 'gloss_ur', 'transliteration')))
        spans = self.db.execute("SELECT language, first_word, last_word, gloss FROM source_gloss_span "
                                "WHERE ayah_id='Q:37:130' ORDER BY language").fetchall()
        self.assertEqual([tuple(row) for row in spans], [
            ('en', 3, 4, 'Elijah'), ('hi', 2, 4, 'ऊपर इल्यास के'), ('ur', 3, 4, 'الیاسین کے')])

    def test_8025_pins_the_hamza_exception_to_one_source_key(self):
        record = next(a for a in self.review['alignments'] if a['ref'] == '80:25')
        body = source_words(' '.join(record['canonicalWords']))
        candidates = [(i, str(75551 + i)) for i in range(1, 5)]
        self.assertIsNone(align_source_words(body, candidates, self.arabic))
        self.assertEqual(align_source_words(body, candidates, self.arabic, record)[0], (1, 1, '75552'))
        for key, spelling in [('75552', 'اِنَّا'), ('75552', 'اَنَا'), ('75553', 'أَنَّا')]:
            with self.assertRaisesRegex(ValueError, 'Arabic mismatch'):
                align_source_words(body, candidates, {**self.arabic, key: spelling}, record)
        with self.assertRaisesRegex(ValueError, 'Arabic mismatch'):
            align_source_words(body, [(1, '0')] + candidates[1:],
                               {**self.arabic, '0': self.arabic['75552']}, record)
        rows = self.db.execute(
            "SELECT * FROM word WHERE ayah_id='Q:80:25' ORDER BY position").fetchall()
        self.assertTrue(all(row['mapping_state'] == 'SOURCE_ALIGNED_TEXT_ONLY' for row in rows))
        self.assertEqual((rows[0]['arabic'], rows[0]['gloss_en'], rows[0]['transliteration']),
                         ('أَنَّا', 'That [We]', 'annā'))
        self.assertIsNone(rows[0]['gloss_hi'])
        self.assertIsNone(rows[0]['gloss_ur'])
        self.assertEqual(rows[2]['gloss_hi'], 'पानी')

    def test_numbers_names_and_negatives_need_their_whole_phrase(self):
        for ref, lang, first, last, gloss in [
                ('31:16', 'en', 18, 20, 'Allah will bring it forth'),
                ('38:23', 'hi', 5, 6, 'निनानवे'),
                ('74:30', 'hi', 2, 3, 'उन्नीस (फ़रिश्ते)'),
                ('75:16', 'hi', 1, 2, 'ना आप हरकत दीजिए'),
                ('97:3', 'hi', 1, 2, 'लैलतुल क़दर'),
                ('97:3', 'hi', 4, 6, 'हज़ार महीनों से'),
                ('109:2', 'hi', 1, 2, 'नहीं मैं इबादत करता')]:
            with self.subTest(ref=ref, lang=lang):
                words = self.db.execute(
                    "SELECT * FROM word WHERE ayah_id=? AND position BETWEEN ? AND ?",
                    ('Q:' + ref, first, last)).fetchall()
                self.assertEqual([w['gloss_' + lang] for w in words], [None] * (last - first + 1))
                row = self.db.execute(
                    "SELECT gloss FROM source_gloss_span WHERE ayah_id=? AND language=? "
                    "AND first_word=? AND last_word=?", ('Q:' + ref, lang, first, last)).fetchone()
                self.assertEqual(row[0], gloss)
        # A genuine repetition and a displaced copy require different answers.
        for ref, lang, expected in [('56:26', 'hi', ['सलाम', 'सलाम']),
                                    ('65:10', 'ur', ['عذاب', None])]:
            positions = (3, 4) if ref == '56:26' else (4, 5)
            words = self.db.execute(
                "SELECT * FROM word WHERE ayah_id=? AND position BETWEEN ? AND ? ORDER BY position",
                ('Q:' + ref, *positions)).fetchall()
            self.assertEqual([w['gloss_' + lang] for w in words], expected)

    def test_audio_word_identity_stays_on_published_catalog(self):
        manifest = json.loads((ROOT / 'app/src/main/assets/content-manifest.json').read_text())
        catalog = json.loads((ROOT / 'app/src/main/assets/quran-audio-word-catalog.json').read_text())
        digest = hashlib.sha256()
        rows = self.db.execute("SELECT id,ayah_id,position,arabic FROM word "
                               "WHERE position>0 AND id LIKE '%:W:%' "
                               "AND mapping_state='SOURCE_ALIGNED' ORDER BY id").fetchall()
        for row in rows:
            digest.update(f"{row[0]}\\t{row[1]}\\t{row[2]}\\t{row[3]}\\n".encode())
        self.assertEqual(len(rows), 77326)
        self.assertEqual(digest.hexdigest(), manifest['audio_alignment_sha256'])
        self.assertEqual(manifest['audio_deferred_text_aligned_words'], 107)
        # The catalog pins the same hash; adding text-only source spans must not
        # invalidate previously downloaded word-recitation containers.
        self.assertEqual(digest.hexdigest(), catalog['canonical_quran_alignment_sha256'])


if __name__ == '__main__':
    unittest.main()
