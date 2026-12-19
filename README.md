# Aaris Quran

A calm native Android Quran reader with a private learning ledger and local evidence search.

The front is a quiet Mushaf. The durable foundation is original source text, stable coordinates,
an append-only learning history and rebuildable indexes. AI never supplies scripture or citations.

On **Today**, [the calendar](docs/TODAY_DATES.md) estimates sunset automatically using the phone's time zone.
Tap **Use my location for sunset** for a local estimate, or choose a city or fixed time without sharing location.
Open **Month calendar** on the date card to see both calendars and the selected day's sunset.
When travelling, check the city and phone clocks in **Date settings** if they disagree.

## Build

Requirements: Python 3.10+, JDK 17, Android SDK 35. No paid service or API key.

```sh
python3 tools/build_content.py
python3 tools/prepare_open_hadith_data.py
python3 tools/build_hadith.py --source build/generated/hadith-source
./gradlew :core:coreCheck :app:assembleDebug
```

For the actual native app in a private browser viewer, with automatic restart after Java/resource edits:
`python3 tools/live_preview.py --watch` (full JDK 21 and desktop prerequisites).
The [live preview guide](tools/live-preview/README.md) also describes the VS Code task,
resource caching, compile failure recovery, and the host simulator's device-testing limits.

Progress and known limitations: [docs/PROGRESS.md](docs/PROGRESS.md).
Reader personalization, translations, recitation and research search: [docs/READER_PERSONALIZATION.md](docs/READER_PERSONALIZATION.md).
The original Aaris easy Hindi edition covers all 6,236 ayahs in all 114 surahs,
with authored Arabic–Hindi word/phrase links and separate learning notes:
[edition, sources and review records](docs/easy-hindi.md).
Architecture coverage and remaining work: [docs/ARCHITECTURE_STATUS.md](docs/ARCHITECTURE_STATUS.md).
Persistent microphone, unified search, Arabic reader following and current verification limits:
[December 2026 voice/search upgrade](docs/VOICE_SEARCH_UPGRADE_2026_12.md).
The [13 December live-recitation update](docs/LIVE_RECITATION_UPGRADE_2026_12_13.md)
adds source-only reader retrieval, segmented-ayah continuity, clearer live feedback,
and explicit phrase boundaries between search and following.
The [14 December combined integration audit](docs/MIC_SEARCH_INTEGRATION_2026_12_14.md)
records the reconciled microphone, search and download fixes, preserved historical
reader inputs, and completed local validation of the combined source.
The generated SQLite pack is not checked in; its archived sources and deterministic builder are.

## Finding a passage in 0.5.5

Choose Arabic in Search and recite consecutive ayahs. You can also paste the Arabic.
For example, the opening three ayahs of Al-Ikhlaas appear together as **112:1–3**.
Tap a numbered button to start reading there. The cards always show the original text.
**Possible match** can indicate one changed, repeated or missing interior word.
Longer Arabic passages can also tolerate two separate one-letter slips in
different ayahs. The first and last words must agree, at least six words must
match, and neither change can affect a protected negative.

Try `qul huwallahu ahad allahus samad` or `कुल हुवल्लाह अहद अल्लाहुस समद`
to find **112:1–2**. For a unique run of two to five complete ayahs, Search
can compare the spoken forms even when the spaces differ. The card says
**Possible match** and explains when pronunciation was used. Check the
Arabic before choosing an ayah. The app keeps the original query.

A separate spacing notice appears for a missing, added or misplaced space,
even between ayahs. For example, `قلهو الله احدالله الصمد لم يلد ولم يولد`
can still find 112:1–3. To suggest two spacing changes, the app needs at
least three intact words, the same letters in order and a unique location.
The app keeps your input and shows the original ayahs.
Spacing suggestions alone cannot move the reader or mark a word as read.
For short spoken searches, a single ayah with closely matching words in
reading order can rank ahead of scattered matches at the same confidence
level. The app requires at least two adjacent literal words and keeps the
original transcript. It leaves ties alone.
Check the wording before using the result. Tied locations, gaps between Surahs and
changes to protected negatives do not qualify for an automatic passage boost.

Arabic speech search retains up to 48 recent words, subject to a character limit.
The first three provider alternatives can search both collections. Two further
alternatives can recover a unique consecutive Quran passage through a word index.
While the full index loads, an unambiguous run of consecutive Arabic ayahs
can appear immediately from the smaller Arabic index. The full results still
follow. Reader following uses its own shorter context. The app never uses a search result
as the transcript. Recognition still depends on the selected Android service.

Try `आयतुल कुर्सी` for 2:255, `surah 112` for a chapter shortcut, or
`zikr dil sukoon` to look for related wording in the translations.

## One microphone for reading and searching

Tap the mic and choose a language to start listening. You can tap the checked
language again or go back to cancel. Tap the same mic to stop. Android may ask
for microphone permission on first use. Listening pauses when you leave the
app. Aaris saves no audio recordings.

- On Search, choose **Hindi**, **Urdu**, **Arabic**, **English** or
  **Automatic**. Your last search choice is checked the next time.
- In a Surah or Hadith, choose **Arabic** to follow the original text.
  Choosing Hindi, Urdu or English opens voice search in that language.
  Arabic reading leaves your search preference in place.
- As you approach the end of an ayah, **Next** shows the beginning of the
  following ayah above a long translation. The preview adapts to the screen,
  font and reading speed.
  It never marks a word as read. Drag the page to take control of scrolling.
- To change the search language or speech privacy, hold the same microphone.
  Opening these settings with the mic off leaves it off.

A new install tries on-device speech first. If the local service or model
is missing, the app can ask once to use the phone’s speech service, which
may send audio to its servers. Choosing **Keep offline** prevents that
fallback. Previously saved speech privacy choices still apply.

On Android 13 and later, Aaris adjusts quiet speech automatically when
the recognizer accepts audio input. The filter samples 20 ms frames,
checks for soft vowels and breathy consonants, reduces rumble and limits
sudden peaks. Quiet surroundings work best because background noise can
also get louder. If the service rejects the input, the app switches to
standard capture without changing the allowed speech service. On older
phones, the speech service handles the audio level.

For repeatable checks, see [recitation and passage tests](docs/RECITATION_AND_PASSAGE_TESTS.md).

## Spoken search

Open Search, tap the mic and choose a language. Opening Search with the mic
already running starts a new query. Try any of these typed or spoken queries.

| Query | Preview |
| --- | --- |
| `कुरान में सूरह दो की आयत दो सौ पचपन दिखाओ` | Quran 2:255 |
| `mujhe surah 2 ki ayat 255 dikhao` | Quran 2:255 |
| `mujhe surah do ki ayat do sau pachpan dikhao` | Quran 2:255 |
| `سورہ دو آیت دو سو پچپن` | Quran 2:255 |
| `chapter two verse two hundred and fifty-five` | Quran 2:255 |
| `افتح سورة البقرة آية ٢٥٥` | Quran 2:255 |
| `مجھے سورہ ۲ آیت ۲۵۵ دکھائیں` | Quran 2:255 |
| `मुझे सूरह दो की २५५वीं आयत दिखाओ` | Quran 2:255 |
| `surah do ki do sau pachpan ayat` | Quran 2:255 |
| `surah do ki pehli ayat` | Quran 2:1 |
| `सूरह दो की तीसरी आयत` | Quran 2:3 |
| `surah do ki do sau pachpanvi ayat` | Quran 2:255 |
| `سورہ دو کی دو سو پچپنویں آیت` | Quran 2:255 |
| `बुखारी हदीस नं. ५५६` | Bukhari 556 |
| `बुखारी हदीस नंबर पाँच सौ छप्पन` | Bukhari 556 |
| `bukhari ki hadees number paanch sau chhappan` | Bukhari 556 |
| `صحیح بخاری حدیث نمبر پانچ سو چھپن` | Bukhari 556 |
| `Bukhari hadith five hundred and fifty-six` | Bukhari 556 |

For a Hadith number in words, include the collection name and the Hadith label.
The preview keeps the spoken wording. Only an exact collection name or alias
can start this kind of lookup. Verify the edition and record in the results.

Tap Search to open a valid ayah. Speech alone keeps the preview open. After the
provider finalizes a complete reference, you can say another one without waiting
five seconds. A number split across callbacks can still continue the same lookup.
For two single digits, use a colon or say the Surah and ayah labels to distinguish
the reference from the beginning of a spaced Hadith number.

Choosing **Automatic** requests language detection on Android 14 and later.
Switching languages depends on the speech service and installed models.
On Android 13, automatic search can use an available Hindi, Urdu or English
model when the offline service reports no Arabic model. Reading always uses
Arabic. A fixed search language still applies when you return to Search.

## Finding and following an ayah

Quran search can use the neighboring words to recover a typo, or shorten a
letter held down accidentally. Try `يغم الدين` or `الحمددددد لله`. A misspelled
Surah name with a valid ayah number, such as `surah al baqraa ayah 255`, can
show a suggested reference. Tap it to preview the ayah. The app keeps your
original query until you choose the suggestion and never guesses a number.

For a missing space and a spelling mistake in the same search, try
`قل هوالله احذ` (112:1) or `اهدناالصراط المستقين` (1:6). The result card shows
**Approximate match** and keeps the original Arabic available for comparison.
Two adjacent misspellings can also use a nearby correctly typed word in the
same source field. These spelling aids never supply a microphone position.

Search can also handle a missing space and a change in word order together.
These are deliberately imperfect search inputs. Check the original Arabic
on the result card.

| Search input | Expected source in this edition |
| --- | --- |
| `المستقيم اهدناالصراط` | Quran 1:6 |
| `الحمدللهربالعالمين` | Quran 1:2 |
| `احد قلهو الله` | Quran 112:1 |
| `الحق ولاتلبسوا بالبطل` | Quran 2:42 |
| `بالنيات انماالاعمال` | Bukhari 1 |
| `المسلمون منسلم` | Bukhari 10 |
| `ابيتالب قال نحاني` | Muslim 3876 |

The first Arabic results can appear while the translations are still loading.
For the 2:42 example the search keeps `ولا` attached to the following word
and checks both against the same source passage. For the Muslim example it
can recover a missing space and two similar sounds. These suggestions
leave the words in the search box unchanged.

If the speech service confuses similar sounds such as ق and ك or ص and س,
nearby words can help identify a passage. Search labels these suggestions
as approximate or pronunciation matches. The reader checks the spoken order
separately. It can follow joined words within an open ayah or Hadith when
the original text identifies a single position. It keeps the transcript and
the displayed source unchanged.

For example, if the service returns `الحمدلله` with Quran 1:2 open, the
reader can highlight the second word immediately. It waits for more words
if that pair occurs twice in the open passage. A short repaired pair alone
cannot switch to a different ayah or narration.

In the reader, tap the mic, select Arabic and read 1:3, repeat `الحمد لله`
from 1:2 and continue forward. A distinctive partial can move the highlight
back immediately. Longer, unique Arabic phrases can also locate another page.
When the same words occur in several places, the reader favors the current
reading sequence or waits for more words. Scrolling adapts to the pace of
confirmed word changes and yields to manual scrolling. On Android 13 and
later, a new listening request can give the speech service short phrases
from the open passage starting near the highlighted word. The service can
ignore these hints. Moving the highlight never restarts the microphone.

With the Search microphone on, open a Surah and start reading the Arabic
on screen. The app can follow that passage without another tap. A new
reference spoken in fixed Arabic search mode can still open Search. The
reader uses Arabic for recitation even if you searched in a different language.
Your language preference remains available when you return to Search.

As you approach the end of an ayah, the reader makes room for the next
Arabic line. The reader measures the space from your current line to the
microphone controls, accounting for your font size. If a long translation
or a page boundary would hide the next ayah, its number and up to three
opening lines appear above the translation, depending on space and pace.
When you start midway through a long ayah, the app can give the speech
service phrases from the visible lines to help it get started. The highlight
and saved position stay on the words you actually read. The preview goes
away when the next ayah takes over or you turn off the microphone.

If you scroll from 55:16 to 55:13 before starting the microphone, the
reader uses the visible occurrence of the repeated verse. On longer ayahs
the thin line below the recognized words tracks the highlighted position
from right to left. When there is room, the counter also shows the word
number in the displayed Arabic. The counter can move back if you repeat
a line. It does not grade your recitation.

If the speech service misses the last word, a distinctive two-word opening
can still move the reader into the next ayah. A joined pair with one more
clear word can also establish the new location. The reader waits when
nearby Arabic repeats or when the missing word could change a negation.

When Arabic dictation spells out opening letters such as `ألف لام ميم`,
the reader can highlight the printed letters in the current ayah. Search
shows the matching openings as pronunciation results. Choose the Surah
you want when several share the same opening.

A single recognition result can contain the end of one ayah and the beginning
of the next. For instance, `الحمد لله رب العالمين الرحمن الرحيم` can take the
reader directly to the final word of 1:3. If the same result continues with
`مالك يوم الدين`, the highlight can reach 1:4. The app checks up to 24 words
across consecutive ayahs in the same Surah. It needs a unique run of at
least five words with at least two from the first and last ayahs. Every
intervening word must be present. Conflicting recognized locations prevent
the shortcut.

You can turn back partway through an ayah without waiting for the speech
service to end its sentence. For instance, recite `الحمد لله رب العالمين`,
then `الرحمن الرحيم`, then repeat `الحمد لله` without stopping. The reader
checks the words already heard against the original passage before using
the new words to change direction. If both neighboring ayahs start alike,
keep reciting until the wording differs. When the speech service sends
several words together, scrolling uses the number of words advanced.

Each changed reader partial is ready to match on the next main-loop turn.
A busy matcher keeps the latest provisional text and up to three completed
endpoints. The sliding window includes the current ayah, up to three earlier
ayahs and ten ahead. Recognition time depends on the device, installed model
and the partial results supplied by the Android speech service.

In Quran search, try `الحمد لله rabbil alameen`, `कुल हुवल्लाह अहद` or
`قل اعوذ birabbil falaq`. The app compares sound and context while keeping
the original text and the spoken or typed query available for review.

A search that spans consecutive ayahs can recover a missing space and
a single spelling error together. Both ends and at least six words must
match. Check the original Arabic in the suggested passage. This kind of
approximate result cannot move the live reader.

See the [recitation and search audit](docs/RECITATION_SEARCH_2026_12_16.md)
for the benchmark, test inputs, audio replay and phone checks.
The [follow-up comparison](docs/VOICE_STREAM_SEARCH_2026_12_16.md) covers
skipped words, noisy recordings, scroll motion and 659 search queries.

## Offline checks

Offline verification (without CI or an APK build):

```sh
python3 tools/build_content.py
python3 tools/prepare_open_hadith_data.py
python3 tools/build_hadith.py --source build/generated/hadith-source
python3 tools/check.py
python3 tools/check_hadith.py
# Also check native Java/resources when the Android SDK is available:
python3 tools/check.py --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --aapt2 "$ANDROID_HOME/build-tools/35.0.0/aapt2"
```

This preview implements Quran reading, a meaning ribbon that preserves text layout, portable
reading anchors, source word meanings, opt-in word/phrase/ayah and consecutive-ayah transition
recall, Quran lexical/fragment search and evidence export. Mixed remembered quotations show
separate cited excerpts, ambiguous alternatives and unmatched words; they never become a new
source quote. The Yaad tab provides an opt-in timed overlay over other apps; Android
permission is required. Hadith browsing and search use the local Arabic edition. A verified
explicit Hadith pack under `source-vault/hadith/active` has priority; otherwise the build derives
one immutable local evidence pack from checked-in sources. The Open-Hadith-Data core-nine contributes
62,169 **vocalized Arabic** records whose numbering and wording are checked against its pinned plain
edition. A separate HadeethEnc collection contributes 3,582 official Arabic records from its
hash-locked Arabic v1.7.0 workbook. The current schema-3 pack contains 65,751 Arabic records in ten
collections, with `language_coverage: ["ar"]` and no bundled Hadith translations. The current
HadeethEnc archive is Arabic-only; older translation reports do not describe the installed pack.
HadeethEnc stays separate instead of guessing one-to-one mappings onto Bukhari/Muslim/etc.
Normal builds use only these archived files: no Hadith website or API is contacted. Local Hadith
phrase/token search indexes Arabic; multilingual collection-name and number parsing does not
imply Hindi, Urdu or English narration text is installed. This is not a claim that every collection in
the wider Sunnah.com catalog is vendored.

All 7,008 Sahih al-Bukhari records use the offline Arabic reader with the original
numbering, Arabic search and voice following.

Today now opens the shared Appearance Studio: preset looks, independent card/button/highlight colors,
live preview, Quran/Naskh/Bold fonts, size/spacing, text depth/shadows/glass sheen, saved styles and undo/redo.
Complete archived Quran translations appear below ayahs with edition attribution: Hindi
Azizul Haq Al-Omari, Urdu Muhammad Ibrahim Junagarhi and Fateh Muhammad Jalandhry, English Rowwad Translation Center and
English Noor International/Saheeh. Arabic word taps stay available. Search accepts paragraphs and ranks textual
overlap, typo and supported pronunciation matches. One shared search box covers Quran and all installed Hadith books, accepts multilingual
collection + number references and vocalized/plain Arabic, and preserves separate narration IDs.
The search runtime also recognizes bounded book-name typos in English/Hindi/Arabic/Urdu. Exact
phrases use indexed pagination; fuzzy text uses bounded candidate ranking, SQLite cancellation
and independent Quran/Hadith workers. See [the runtime fix and checks](docs/SEARCH_RUNTIME_FIX_2026_09_24.md).
Search results can be selected and shared as a local, attributed PDF through Android's share sheet. Whole-ayah recitation adds an optional
Mishary/Al-Husary/Minshawi catalog, continuous playback and selected-reciter downloads.
The Play sheet offers **Arabic only** (default), **Arabic + Urdu** and **Urdu only**.
In bilingual mode each Arabic ayah is followed by its Urdu translation before the
next ayah starts. One outline stays around the active card. The highlight moves
from the Arabic to your selected translation without changing the text or scrolling
again. The Urdu recording can differ in wording from the translation you read.
Switching modes keeps the current ayah. Play saves missing audio
for offline listening. The [Urdu collection](source-vault/quran-audio/RECITATION.md)
covers all 114 Surahs and shares one download per Surah across reciters.
The separate pronunciation download lets you tap a word to hear just that word, including
on recall cards. Installing it never changes Play. Core builds never fetch audio.
Earlier native/offline verification is recorded in [the fix report](docs/SEARCH_READING_FIXES_2026_09.md) and the
[vocalized source report](docs/HADITH_VOCALIZATION_2026_09.md). The wider Sunnah catalog remains
separate unfinished content work; Arabic HadeethEnc evidence is a distinct source collection
and never silently replaces or annotates the Open-Hadith-Data core-nine records.

The audio panel shows downloaded bytes, progress and saved items. Once the
transfer has a speed estimate, it also shows an approximate time remaining
when the size is known. Reciter downloads estimate time for the current ayah.
Word audio uses the remaining bytes for the selected Surah or the full batch.
Resuming excludes previously saved bytes from speed calculations. Progress
reaches 100% after verification and installation. When the server sends only
part of a requested range, the app validates the returned interval and asks
for the next byte automatically.

The reader shows a spinning ring around the current word pack percentage. With
reduced effects the ring stays visible and still. Tap it for the audio panel.
Pause stops the animation and interrupts any retry wait.
An explicit download can retry temporary network failures twice. A server wait
longer than 30 seconds leaves the download available for manual Retry. Saved
recitation bytes require a matching source validator before the app appends to them.

Quran word pronunciation uses on-demand **isolated word recordings** so the base APK stays small
without cutting words out of one continuous recitation. The reviewed source lock pins
`zaibihassan/Quranic-Word-By-Word-Audio-Data` at immutable revision
`9796e08caae700f44266255da320adf6e5ab4114` and the Muallim teacher-style Opus set. A one-time
maintainer packer groups the byte-identical source clips into 114 immutable `.aqp` Surah
containers plus a tiny hash catalog. The user may download one Surah from its reader screen or
choose Download All. Interrupted downloads keep a revision-scoped partial container and resume
with HTTP Range; only a fully SHA-256/index/Ogg-validated container becomes playable. Word taps and
ambient recall overlays address one complete source Ogg stream by byte range and play it from its
own beginning to natural completion — there is no full-Surah `seekTo()`, guessed timestamp stop,
TTS or re-encoding. Quran text, Hadith, search, learning and recall remain usable without audio or
internet. Normal Gradle/direct release builds never bundle Quran pronunciation binaries; only the
tiny catalog metadata is allowed in the APK. The upstream dataset metadata declares Apache-2.0;
this preview remains non-commercial pending independent recording-rights review. The remaining architecture still lacks the full wider
Hadith catalog, reviewed morphology/sense graph, calibrated FSRS and a signed general content-pack updater.

## Signed release APK + AAB

Release signing is wired through `app/build.gradle` without committing private key material. The
permanent upload identity is the Drive backup `Aarish-upload-keystore.jks`, alias `upload`.
Gradle verifies the expected signing-certificate SHA-256 before a configured release is packaged.

For local builds, copy `keystore.properties.example` to the ignored `keystore.properties`, fill
in the private path/password values, then run:

```sh
./gradlew --no-daemon --stacktrace \
  :app:assembleRelease \
  :app:bundleRelease \
  -PrequireReleaseSigning=true
```

This produces the signed APK at `app/build/outputs/apk/release/app-release.apk` and the signed AAB
at `app/build/outputs/bundle/release/app-release.aab`. The strict flag prevents an unsigned
release from being mistaken for a publishable build.

A manual GitHub Actions workflow, **Build signed release APK and AAB**, supports the same release
path once the private repository secrets are installed. See
[docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md) for the locked certificate fingerprint, secret
names, local setup, verification behavior and future `versionCode` update rules.

The dependency-free `tools/build_release.py` path remains available as an APK-only fallback when
the Android Gradle Plugin cannot be downloaded. It accepts the JKS directly and also supports an
optional separate private-key password file:

```sh
python3 tools/build_release.py \
  --android-jar "$ANDROID_HOME/platforms/android-35/android.jar" \
  --build-tools "$ANDROID_HOME/build-tools/35.0.0" \
  --keystore /private/path/Aarish-upload-keystore.jks \
  --alias upload \
  --password-file /private/path/keystore-password.txt \
  --output /private/output/Aaris-Quran-0.4.0-release.apk
```

Keep the signing key and password backup private and reuse the same certificate for every future
update.

## Source notices

Quran: Tanzil Project, Uthmani 1.1 — https://tanzil.net/ (original text unchanged).
Word glosses: Data Quran / Hablullah team, collected from Quran.com, pinned mirror commit
023b2f59edcf5cea0f4218a50039c6e6fc7154bc at https://github.com/mamun-al-abdullah/quran.
Those glosses are CC BY-NC-ND 4.0 and keep their original values. This bundled preview is
non-commercial: no paid sales, subscriptions or ads. They are imported source glosses,
not newly authored tafsir or independently reviewed Aaris meanings. Consult original sources.
Quran translations: QuranEnc snapshots are archived unchanged with source/version metadata for
Hindi Omari, Urdu Junagarhi, English Rowwad and English Noor International/Saheeh. Fateh Muhammad
Jalandhry Urdu is archived verbatim from Tanzil translation `ur.jalandhry` through a pinned
`fawazahmed0/quran-api` mirror revision; Tanzil translations are for non-commercial use unless
separate permission is obtained. All five editions are installed and retain their own attribution.
Font: Amiri Project, SIL OFL 1.1. All notices are available offline inside the app.
Hadith: Open-Hadith-Data at `1515f6cba21efed20d8916bf55acef1dffa0d2d5`,
https://github.com/mhashim6/Open-Hadith-Data — ODbL 1.0 / Database Contents License.
Original vocalized CSVs and commentary are archived losslessly. The reader imports only the
narration column, removing redundant whitespace and U+200F layout markers while retaining every
Arabic letter and vowel mark. The current HadeethEnc archive contains the official Arabic v1.7.0
workbook, kept source-attributed and indexed locally as a separate Arabic collection. The Arabic database contains no translated HadeethEnc payload or cross-edition mapping.

## Recovery

Every checkpoint is a normal fast-forward commit. See docs/PROGRESS.md before resuming.
Never erase user learning or rewrite original source files to fix a UI/search issue.
