# Easy Hindi for Sahih al-Bukhari

This optional reading aid is a draft. It needs bilingual review before it can be described
as checked for religious meaning. The Arabic remains the source for reading, search,
voice following and evidence export.

## Reading and coverage

Open the individual Hadith in the Bukhari collection and tap **आसान हिंदी डाउनलोड करें**.
The caption lists the covered numbers and the button shows the download size.
Each volume works offline after download. A tap in either script marks the corresponding
words. For a split meaning like “मैंने … सुना”, tapping either part selects both
parts of that occurrence. The strip above navigation shows the Arabic and a short Hindi
meaning. Some terms, including वुज़ू and इक़ामत, have an extra explanation there. Tap the strip to scroll to the other
language. Tap the selected word again to hide or show the strip without moving the highlight.
Long press still selects text for copying.

The original volume covers 1–2,000 in this edition. The existing download for
that volume still works. A second download covers 2,001–3,000 and links 77,422 Arabic
words to 80,971 Hindi fragments. The 3,001–3,999 download links 85,671 Arabic word
positions to 90,173 Hindi fragments and includes 6,289 tap explanations.
The other volumes cover 4,000–7,008. Readings 4,000, 5,000 and 6,000
are separate downloads so adjacent volumes can be updated independently.
Numbering can vary across editions. Other records keep their existing Arabic reader.

| Bukhari number | Editable data |
| --- | --- |
| 1–2,000 | [Original volume](../data/hadith/easy-hi/bukhari-v1.jsonl) |
| 2,001–3,000 | [1,000 readings](../data/hadith/easy-hi/bukhari-v1-2001.jsonl) |
| 3,001–3,999 | [999 readings](../data/hadith/easy-hi/bukhari-v1-3001.jsonl) |
| 4,000 | [Single reading](../data/hadith/easy-hi/bukhari-v1-4000.jsonl) |
| 4,001–4,999 | [999 readings](../data/hadith/easy-hi/bukhari-v1-4001.jsonl) |
| 5,000 | [Single reading](../data/hadith/easy-hi/bukhari-v1-5000.jsonl) |
| 5,001–5,999 | [999 readings](../data/hadith/easy-hi/bukhari-v1-5001.jsonl) |
| 6,000 | [Boundary reading](../data/hadith/easy-hi/bukhari-v1-6000.jsonl) |
| 6,001–7,000 | [1,000 readings](../data/hadith/easy-hi/bukhari-v1-6001.jsonl) |
| 7,001–7,008 | [Final 8 readings](../data/hadith/easy-hi/bukhari-v1-7001.jsonl) |

[HadithHindiPack.VOLUMES](../app/src/main/java/com/aaris/quran/HadithHindiPack.java)
lists the downloads. Each file is stored under its own SHA-256. When a volume
changes, tap its download button again to install the revision.

## Notes for bilingual reviewers

The last two volumes cover 1,008 records. All 74,420 Arabic word positions have links.
The source text, including the following readings that warrant particular review, stays
unchanged. The Hindi notes draw on the accompanying Arabic commentary in the
[repository snapshot](../source-vault/hadith/open-hadith-data/vocalized/bukhari.csv.gz).

| Record | Arabic position | What to check |
| --- | --- | --- |
| 6,030 | 25 and 40 | The first question mentions the Hour. For **ساعتكم**, the gloss follows Hisham's explanation at the end of this report, “तुम्हारी मौत”. |
| 6,895 | 80 | This narration reads **للنار**. The Hindi keeps “जहन्नम के लिए” and the tap note flags the parallel reading about Paradise discussed in the commentary. |
| 6,954 | 81 | The snapshot has **الإسكندرية**. The Hindi marks this as a textual issue. Compare **فاسحكوني** in the commentary and **فاسهكوني** in 6,000, both describing grinding. |
| 6,963 | 352–407 | Check the sequence of prophets and the wording of the approach near Sidrat al-Muntaha against this specific narration. |

## Source and format

The original Hindi drafts were written with AI assistance from the vocalized narration column
in the repository's [Open-Hadith-Data](https://github.com/mhashim6/Open-Hadith-Data)
snapshot at revision `1515f6cba21efed20d8916bf55acef1dffa0d2d5`. Repeated transmission
formulas and names use shared Hindi wording. No third-party Hindi translation is imported. See the [source license](../source-vault/hadith/open-hadith-data/LICENSE).

Each line in a volume is a JSON array.
The first two fields are the record number and the SHA-256 of the displayed Arabic UTF-8
string. Remaining fields are arrays containing one Hindi text fragment followed by one or
more one-based Arabic positions. An optional final string is a short tap gloss for that
link. For example, `[" नीयतों से",49,"नीयत यानी वह इरादा जिससे कोई काम किया जाए"]`
shows only the first string in the reading. Keep the gloss on one fragment per set of IDs.
Count whitespace tokens containing an Arabic letter.
Standalone braces stay in the source and take no position. Concatenate fragments exactly,
including their authored spaces and punctuation. A word can own several nonadjacent
fragments. A fragment can be shared. Never infer correspondence by matching equal words.

The Android client checks the exact edition, number, source hash and link coverage. It
reads a commit-pinned file over HTTPS only after a button press, checks size and SHA-256
before atomic replacement and uses app-private storage excluded from backup. A fresh
process verifies local bytes before use. An invalid file needs an explicit retry.
Keep the pack outside app assets and the SQLite evidence database. After editing the pack,
commit it first and use that data commit, byte count, digest, and record count in
`HadithHindiPack.java`. Keep the pinned commit reachable.

## Notes for bilingual review

Use the source text for each number when comparing similar reports. In particular,
check the reading of **عملت** in 2,101 and **حرقه** in 2,722 against the edition.
In 2,170 one report breaks off before a second chain begins. In 2,725 the final
report breaks off mid-sentence. The Hindi preserves both breaks.
Review the historical insult in 2,529 and the indirect speech in 2,708–2,709 in context.
In 2,825 the tap note records an alternative interrogative reading of **هجر**.
In 2,932 the source explicitly has **أهجر** and the Hindi uses a question.

For 3,001–3,999, review 3,344 especially. The source has **أهل الأرض** at
positions 71–72, then **أهل النار** at 97–98. The Hindi follows the displayed text
and flags the difference when the reader taps **الأرض**. The Arabic commentary
quotes a parallel account with **أهل النار**. Some historical accounts of injury
and death use indirect speech or summarize details in Hindi, including 3,685–3,686,
3,749, 3,875, 3,978–3,979 and 3,998. Check these against the Arabic in context.

For 4,000–5,000, compare the following passages with the Arabic commentary
in the repository snapshot.

* In 4,135 and 4,136 the movement is between Safa and Marwa. In 4,814 the
  same Arabic verb describes visiting each wife in turn. In 4,874 and 4,875
  it describes Mughith following Barira.
* In 4,208 the commentary gives two possible readings of **وترغبون أن تنكحوهن**.
  The Hindi in 4,234, 4,702, 4,733 and 4,744 follows Aisha's explanation
  of reluctance to marry. Compare **فيرغب عنها** in 4,733.
* The fasting notes in 4,793 and 4,796 follow the commentary on 4,796,
  which distinguishes voluntary fasting from the obligatory Ramadan fast.
* In 4,969 Hisham reports from both his father and Wahb ibn Kaysan.

For 5,000–6,000, the following details help distinguish similar reports.

* In 5,146 the commentary explains that after three days Ibn Umar ate
  with olive oil in place of the sacrificial meat.
* In 5,162 and 5,168 the first-person account of preparing the drink
  comes from the bride. The preceding account comes from Sahl.
* In 5,320 the Hindi follows one explanation of **من الجني** in the
  commentary, in which one jinn snatches the information from another.
  Compare the shorter wording in 5,745.
* In 5,375 compare **فلان** with the fuller chain in 5,397. In 5,501
  **ربيب ميمونة** refers to Ubaydullah, whom Maymuna raised.
* In 5,669 **وصم وأفطر** refers to fasting on some days and leaving
  others free. Compare the description of David's fast in 5,805.
* For the last mention of **الساعة** in 5,701, compare Hisham's
  explanation in 6,030. The tap note for **التابوت** in 5,841 records
  both literal and figurative readings from the commentary.
* In 6,000 the commentary identifies the speaker of **فحدثت أبا عثمان**
  as Sulayman al-Taymi, Mu'tamir's father.

For 6,001–7,008, the Hindi follows the wording of each report. The
following notes identify the sources for selected clarifications.

* In 6,029 **بين يديه** describes the position of an object in front of
  someone. Both words link to **सामने**.
* In 6,105 the report mentions four things but lists three. The tap note
  points to **عمله** in 2,969, 3,085 and 6,900. The shorter list stays
  intact in the reading.
* For 6,409 see the end of the commentary on 6,182. Firas asks the final
  question and al-Shaʿbi answers it. In 6,467 **فيما بلغنا** introduces a
  report that al-Zuhri attributes to an unnamed source.
* In 6,586 Hafs ibn Asim is Ubaydullah's grandfather. In 6,627 the anger
  is directed at Abdullah ibn Umar. The final sentence in 6,670 refers
  to Abdullah ibn Hisham.
* The commentary on 6,738 identifies Yazid as the person praising Salim.
  In 6,805 the speaker of **فحدثت بهذا الحديث** is Yazid ibn Abdullah.
* In 6,943 compare **فقال** with 3,536, where Gabriel addresses the
  Prophet. In 6,954 Sulayman al-Taymi tells Abu Uthman the story, as in 6,000.
* In 6,963 the note on the sixth heaven points to the different order
  in 3,598. In 6,970 compare **ثم إن علينا أن تقرأه** with record 4,
  which gives both Quran 75:19 and Ibn Abbas's explanation.

## Verification

Build the Android debug variant. Use the same local JAR directory as the host search tests.

```sh
python3 tools/check_offline_contract.py
python3 tools/check_hadith_hindi.py --dependencies "$DEPS" --apk app/build/outputs/apk/debug/app-debug.apk
```

The host test opens every registered record and checks availability, each shipped link
in both directions, repeated words, changed Arabic, truncated and corrupt files and reopening
from disk. Add `--download` to test the pinned GitHub files explicitly. CI uses local files.

Run the tap test in a new temporary directory using the existing native Quran reader harness.

```sh
python3 docs/easy-hindi-reviews/native-reader/prepare.py --repo . --workdir "$TEST_DIR"
cp app/src/main/java/com/aaris/quran/{HadithHindi*,VoiceArabicText,LinkedHadithHindi}.java \
   tools/hadith-hindi-tests/HadithHindiTapTest.java "$TEST_DIR/src/test/java/com/aaris/quran/"
python3 tools/check_hadith_hindi.py --dependencies "$DEPS" --tap-fixture "$TEST_DIR/rows.tsv"
mvn -f "$TEST_DIR/pom.xml" -Dtest=HadithHindiTapTest -Daaris.hadithFixture="$TEST_DIR/rows.tsv" test
```

The fixture test lays out each reading in Android API 35 at 260, 340 or 480 pixels
in rotation. It checks all three widths for records 2,001–7,008.
It checks the center of each word against the reader's
hit test, including wrapped continuations. Full touch events are exercised on a repeated
word example and on records 1, 358, 1,000, 1,001, 1,002, 1,013, 1,014, 1,017,
1,018, 1,102, 1,483, 1,607, 2,000 and selected records across 2,001–7,008.
These taps check the selected ranges in both scripts as well as the meaning strip.
Without the fixture only the example runs.

For a full sweep, add `-Daaris.hadithAllTaps=true` to the Maven command with the fixture.
The test sends touch events at every checked word center and compares the resulting
Arabic and Hindi highlights with the positions in the pack. This also exercises split
meanings and separate occurrences of the same name. To bound memory use, run the
same command in four separate JVMs with `-Daaris.hadithShardCount=4` and
`-Daaris.hadithShard=0`, then 1, 2 and 3. Each run checks its expected number of
records. The default runs the whole fixture. To test a range, use the inclusive
bounds `-Daaris.hadithFirst=5000 -Daaris.hadithLast=6000` with the same fixture.
These bounds also apply when splitting a run across multiple JVMs.

The host checks also cover specific correspondences such as **إلا → सिवा** in 358,
**بين → बीच** in 702 and **لا → नहीं** in 1,000. The latter must stay separate from
the two parts of **ग्रहण … लगता**. In 1,013, 1,014 and 1,017, **ما يجد** must read
**नहीं मिलती** with a separate link for the negation. In 1,018 each **उन्नीस दिन** corresponds to
its own pair of Arabic words. In 1,102 the second reference to Isha must include **और इशा**.
The tests distinguish the narrator **सदक़ा** in 1,017 from charity in 1,353 and check
both mentions of **ज़ुबैर** in 1,483. In 1,607 each of the three **لا حرج** responses must
select its own **कोई हरज नहीं**. In 2,000 the mention of **मुलामसा** and its definition
have separate links even though they share a gloss.

In 2,025 and 2,028 each **هاء وهاء** describes exchange on the spot. In 2,317
each **يدًا بيد** links as a pair to its own **हाथों-हाथ** phrase. The readings
distinguish **بُشَيْر** (बुशैर) from **بَشِير** (बशीर) and follow the doubled
consonant in **الرُّبَيِّع** in 2,669–2,670. Compare the notes on the names
in 2,458 and 2,669 in the Arabic commentary. For **لحياته** in 2,962–2,965,
compare the parallel eclipse reports in 984–986 and 988–990.

In 2,186, 2,476 and 2,479 the seller swears to what he paid. In 2,652,
2,662, 2,713 and 2,815, **ابن عبد المطلب** refers to the Prophet’s
grandfather. In 2,668 the woman is Umm Kulthum bint Ali, his granddaughter.
Tap the Hindi kinship terms to see how the Arabic uses them. In 2,926
the commentary explains **ببحرهم** as **بقريتهم** (their settlement).

In 2,178 the negations in the two clauses have separate links. In 2,605 **सदक़ा**
is the narrator's name and in 2,661 it means charity. The tests check all seven
repeated replies **जिब्रील** in 2,968, the five mentions of **मैंने नमाज़ पढ़ी** in
2,982, both **मुझे चादर ओढ़ा दो** requests in 2,999 and both references to
**दज्जाल** in 3,000, including the last Arabic word.

The checks across 3,000–4,000 cover the three separate **मैंने … देखा** pairs
in 3,000 and the two comparisons with **على** in 3,162. In 3,346 **أبي**
selects **मेरे पिता के** and **منزله** selects **उनके घर**. Compare the name
**صدقة** in 3,062 with charity in 3,435 and obligatory alms in 4,000. Compare
the name **قُرَّة** in 3,511 with the Quran reciters **القراء** in 3,781.

In 3,986–3,989 and 3,992 the question and negation **क्या … नहीं** share a
link separate from **तुम … राज़ी … हो**. In 4,000 **فادعهم** owns both
**तो उन्हें** and **दावत दो**. The intervening **इस बात की** links to **إلى**.

The 3,001–3,999 checks distinguish seven replies of **हाँ** in 3,598, three
mentions of **आँसू** in 3,826 and the two routes **कदा** and **कुदा** in 3,944.
They also check the right and left sides in 3,992 and the reversed order of
honey and barley in 3,997 and 3,998. To exercise all touches in this range
including both adjacent records, run with `-Daaris.hadithAllTaps=true`
and `-Daaris.hadithFirst=3000 -Daaris.hadithLast=4000`.

The checks keep the three occurrences of **بذلك** in 4,000 separate and check split
links in both copies of the quotation in 4,001. They test the explanation of **नबीज़** in
4,020, the three mentions of **तौबा** in 4,899 and both occurrences of **लौकी** in 5,000.

The 4,000–5,000 checks cover 81,344 Arabic words and their linked Hindi
fragments and glosses. In 4,153 **पाँच** counts prayers. Compare **براءة** as a sura
name in 4,287 and **बेगुनाही** in 4,381. In 4,419 and 4,421 **ما** carries
the negation **नहीं**. In 4,522 **عن** identifies a narrator, while in 4,543
it indicates direction. The gloss for **دين** in 4,952 describes a debt.

For the split phrases in 4,881, 4,898 and 4,943, tapping either Arabic word
selects both Hindi pieces. Each Hindi piece links back to the same Arabic pair.
Run the fixture with `-Daaris.hadithAllTaps=true` and
`-Daaris.hadithFirst=4000 -Daaris.hadithLast=5000` to exercise both directions
at all three widths, including both boundary readings.

In 5,565, 5,570, 5,786, 5,916 and 5,922, **أَوَلَمْ** introduces a question.
The tests distinguish these eight occurrences from the wedding meal instruction
**أَوْلِمْ** in 5,618 and 5,907. In 5,830 and 5,890, **أَبِي** refers to the
speaker’s father. In 6,000 the verb **ذَكَرَ** links to both **आपने** and
**ज़िक्र किया**, while **رَجُلًا** selects **एक आदमी का**.

In 5,841 each of the ten occurrences of **نُورًا** has its own **नूर** target. In 5,843
two Arabic words share one Hindi numeral, first **तैंतीस** and later **चौंतीस**.
The tests also check that **الآخرة** in 5,914 gives **आख़िरी** for the last prayer
unit. A gloss about the afterlife would be incorrect in this context.

The tests include cases where the same word appears more than once or the meaning
depends on context.

- In 6,001 the two occurrences of **الجيش** have separate links. In 6,010 **فلم**
  maps to both parts of **मगर … न**.
- **सदक़ा** is a narrator’s name in 6,030 and a donation in 6,620. The last question
  in 6,400 links **لِمَ** and **لَمْ** to **क्यों** and **नहीं** separately.
- In 6,902 and 6,908 the passive verbs link to “तुम्हें दिया गया” and “उन्हें दिया गया”
  respectively. In 6,942 **أَنْفِقْ** means “तुम ख़र्च करो” and **أُنْفِقْ** means “मैं ख़र्च करूँगा”.
- In 6,963 the checks distinguish fifty, ten and five prayers. In 6,986 each **आ**
  has its own link. The two mentions of **अल्लाह** at the end of 7,008 select
  distinct occurrences.

These checks establish coverage and catch regressions in selected readings.
They cannot certify the religious meaning of the translations.
