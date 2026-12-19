#!/usr/bin/env python3
"""Offline integrity + JVM regression checks; optionally compile Android sources.

Usage: python3 tools/check.py [--android-jar /path/to/platform/android.jar]
No APK, CI workflow, emulator or downloaded testing dependency is required.
"""
import argparse
import base64
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import sqlite3
import subprocess
import tempfile
import sys
import xml.etree.ElementTree as ET
from build_hadith import search_text as hadith_search_text
from validate_easy_hindi import check_runtime_pack

ROOT = Path(__file__).resolve().parents[1]


def main():
    if not __debug__:
        raise SystemExit('Run checks without -O; integrity assertions must be enabled.')
    parser = argparse.ArgumentParser()
    parser.add_argument('--android-jar', type=Path)
    parser.add_argument('--aapt2', type=Path, help='Optional Android resource compiler (requires --android-jar)')
    args = parser.parse_args()
    if args.aapt2 and not args.android_jar:
        parser.error('--aapt2 requires --android-jar')

    # The manual verification path must enforce the same no-network contract as Gradle.
    subprocess.run([
        sys.executable, str(ROOT / 'tools/check_offline_contract.py')
    ], check=True, cwd=ROOT)
    java = shutil.which('java')
    if not java and os.environ.get('JAVA_HOME'):
        java = str(Path(os.environ['JAVA_HOME']) / 'bin/java')
    if not java:
        raise SystemExit('A Java 17+ runtime containing jdk.compiler is required.')
    wrapper_properties = (ROOT / 'gradle/wrapper/gradle-wrapper.properties').read_text(encoding='utf-8')
    assert 'distributionUrl=https\\://services.gradle.org/distributions/gradle-8.11.1-bin.zip' in wrapper_properties
    assert 'distributionSha256Sum=f397b287023acdba1e9f6fc5ea72d22dd63669d59ed4a289a29b1a76eee151c6' in wrapper_properties, 'Gradle distribution must remain pinned to the reviewed official SHA-256'
    wrapper_jar = ROOT / 'gradle/wrapper/gradle-wrapper.jar'
    assert hashlib.sha256(wrapper_jar.read_bytes()).hexdigest() == '2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046', 'Checked-in Gradle wrapper JAR must match the official Gradle 8.11.1 checksum'
    workflow_text = (ROOT / '.github/workflows/verify-offline-content.yml').read_text(encoding='utf-8')
    assert 'actions/checkout@11d5960a326750d5838078e36cf38b85af677262' in workflow_text, 'Checkout action must stay pinned to the reviewed immutable v4 revision'
    assert 'actions/setup-java@b6effb05e454b25005698d916606bdc6ffcbf961' in workflow_text, 'Java setup action must stay pinned to the reviewed immutable v5 revision'
    for android_task in (':core:lint', ':app:assembleDebug', ':app:lintDebug', ':app:assembleRelease', ':app:lintRelease', ':app:bundleRelease'):
        assert android_task in workflow_text, f'Standard CI must exercise {android_task}'
    root_build_text = (ROOT / 'build.gradle').read_text(encoding='utf-8')
    core_build_text = (ROOT / 'core/build.gradle').read_text(encoding='utf-8')
    quran_text_source = (ROOT / 'app/src/main/java/com/aaris/quran/QuranText.java').read_text(encoding='utf-8')
    assert "id 'com.android.lint' version '8.9.2' apply false" in root_build_text, 'Core lint must stay pinned to the reviewed Android plugin version'
    assert "id 'com.android.lint'" in core_build_text, 'Core search/evidence sources must not be excluded from lint'
    assert 'setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)' in quran_text_source, 'Quran text wrapping must use the API-23 Layout SIMPLE constant on minSdk 26'
    assert '@SuppressLint("WrongConstant")' in quran_text_source, 'The SDK-35 break-strategy annotation mismatch must be suppressed locally on the QuranText constructor'
    assert 'android.graphics.text.LineBreaker' not in quran_text_source, 'Quran text wrapping must not reference the API-29 LineBreaker class on minSdk 26'
    glass_source = (ROOT / 'app/src/main/java/com/aaris/quran/Glass.java').read_text(encoding='utf-8')
    assert 'final Path path=new Path()' in glass_source and 'Path a=path;a.reset();' in glass_source, 'Frequently redrawn icons must reuse their Path instead of allocating one per frame'
    assert workflow_text.count('./gradlew --no-daemon --no-parallel') >= 3 and '--max-workers=1' in workflow_text, 'Large offline assets must package in isolated bounded-memory Gradle phases'
    assert workflow_text.count("- '.github/workflows/release-build.yml'") == 2, 'Signed release workflow changes must trigger standard CI on push and pull_request'
    push_header = workflow_text.split('pull_request:',1)[0]
    assert '      - main\n' in push_header, 'Relevant merges to main must receive a post-merge verification run'
    release_workflow_text = (ROOT / '.github/workflows/release-build.yml').read_text(encoding='utf-8')
    assert 'actions/checkout@11d5960a326750d5838078e36cf38b85af677262' in release_workflow_text, 'Signed release checkout must stay pinned'
    assert 'actions/setup-java@b6effb05e454b25005698d916606bdc6ffcbf961' in release_workflow_text, 'Signed release Java setup must stay pinned'
    assert 'actions/upload-artifact@ea165f8d65b6e75b540449e92b4886f43607fa02' in release_workflow_text, 'Signed release artifact upload must stay pinned'
    assert release_workflow_text.count('-PrequireReleaseSigning=true') >= 2, 'Every publishable APK/AAB Gradle phase must require signing'
    assert ':app:assembleRelease -PrequireReleaseSigning=true' in release_workflow_text and ':app:bundleRelease -PrequireReleaseSigning=true' in release_workflow_text, 'Publishable CI must build both signed APK and signed AAB'
    assert release_workflow_text.count('./gradlew --no-daemon --no-parallel') >= 2 and '--max-workers=1' in release_workflow_text, 'Signed APK/AAB packaging must stay in isolated bounded-memory Gradle phases'
    assert 'secrets.AARIS_KEYSTORE_BASE64' in release_workflow_text and 'secrets.AARIS_KEYSTORE_PASSWORD' in release_workflow_text, 'Signed release workflow must source private signing material only from repository secrets'
    assert 'apksigner" verify --verbose --print-certs' in release_workflow_text and 'jarsigner -verify' in release_workflow_text, 'Signed release workflow must verify both APK and AAB signatures'
    # Hadith source acquisition is frozen/local-only. Provenance URLs may remain as metadata,
    # but no repository workflow or tool may fetch Hadith content from the network.
    for retired in (
        '.github/workflows/capture-hadeethenc.yml',
        'tools/acquire_hadeethenc.py',
        'tools/acquire_sunnah_api.py',
        'tools/check_sunnah_importer.py',
    ):
        assert not (ROOT / retired).exists(), f'Retired Hadith network acquisition wiring returned: {retired}'
    release_builder_text = (ROOT / 'tools/build_release.py').read_text(encoding='utf-8')
    assert "expanded = value.replace('${applicationId}', app_id)" in release_builder_text, 'Non-Gradle release builder must expand applicationId manifest placeholders'
    assert "if '${' in expanded:" in release_builder_text, 'Non-Gradle release builder must reject unknown manifest placeholders instead of packaging them literally'
    for build_control in ("- 'build.gradle'", "- 'settings.gradle'", "- 'gradle.properties'", "- 'gradlew'", "- 'gradlew.bat'", "- 'gradle/wrapper/**'"):
        assert workflow_text.count(build_control) == 2, f'CI path filters must cover {build_control} on push and pull_request'
    assets = ROOT / 'app/src/main/assets'
    easy_hindi = check_runtime_pack(ROOT)
    print(f"PASS: easy Hindi shipped hashes, canonical links and exports ({easy_hindi['ayahs']} ayahs)")
    # Replay the sealed review with its historical runtime; keep all CURRENT content gates.
    subprocess.run([sys.executable, str(ROOT / 'tools/check_para1_preservation.py')], check=True, cwd=ROOT)
    subprocess.run([sys.executable, str(ROOT / 'tools/test_quran_gloss_mapping.py')], check=True, cwd=ROOT)
    manifest = json.loads((assets / 'content-manifest.json').read_text())
    assert manifest.get('schema_version') == 2, 'Quran phrase gloss schema is missing'
    assert manifest.get('word_gloss_review_sha256') == hashlib.sha256(
        (ROOT / 'tools/quran_source_gloss_review.json').read_bytes()).hexdigest(), 'Source gloss review metadata is stale'
    assert "rootProject.file('tools/quran_source_gloss_review.json')" in (
        ROOT / 'app/build.gradle').read_text(), 'Gradle must rebuild the content pack when reviewed gloss spans change'
    pack = assets / 'quran.sqlite'
    assert hashlib.sha256(pack.read_bytes()).hexdigest() == manifest['sqlite_sha256']
    db = sqlite3.connect(f'file:{pack}?mode=ro', uri=True)
    assert db.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
    assert db.execute('SELECT count(*) FROM ayah').fetchone()[0] == 6236
    assert db.execute('SELECT count(*) FROM surah').fetchone()[0] == 114
    assert db.execute('SELECT count(*) FROM word').fetchone()[0] == manifest['words']
    for text, digest in db.execute('SELECT arabic,sha256 FROM ayah'):
        assert hashlib.sha256(text.encode()).hexdigest() == digest
    for text, start, end, word in db.execute(
            'SELECT a.arabic,w.start_cp,w.end_cp,w.arabic FROM word w JOIN ayah a ON a.id=w.ayah_id'):
        assert text[start:end] == word, 'Word/source offset mismatch'
    assert not db.execute('PRAGMA foreign_key_check').fetchall()
    audio_alignment=hashlib.sha256()
    audio_words=0
    for wid,aid,position,word_arabic in db.execute(
            "SELECT id,ayah_id,position,arabic FROM word "
            "WHERE position>0 AND id LIKE '%:W:%' AND mapping_state='SOURCE_ALIGNED' ORDER BY id"):
        audio_alignment.update(f"{wid}\\t{aid}\\t{position}\\t{word_arabic}\\n".encode('utf-8'))
        audio_words += 1
    assert audio_words == 77326, 'Canonical Quran audio word count changed'
    assert manifest.get('audio_alignment_words') == audio_words, 'Audio alignment word metadata mismatch'
    assert manifest.get('audio_alignment_sha256') == audio_alignment.hexdigest(), 'Audio semantic alignment hash mismatch'
    assert manifest.get('backup_quran_policy') == 'SECOND_SOURCE_VERIFICATION_ONLY; TANZIL_REMAINS_CANONICAL', 'Quran backup source must remain verification-only'
    assert manifest.get('backup_quran_source') == 'Data Quran mirror of Quran.com Uthmani word text', 'Quran backup source identity drift'
    assert manifest.get('backup_quran_word_text_sha256') == manifest['sources']['data-quran/word-text/uthmani-qurancom.json'], 'Quran backup source hash drift'
    assert manifest.get('backup_quran_verified_ayahs', -1) + manifest.get('backup_quran_unverified_ayahs', -1) == 6236, 'Quran second-source coverage accounting must span all ayahs'
    assert manifest.get('backup_quran_unverified_ayahs') == manifest.get('unmapped_ayah_count'), 'Second-source mismatches must stay fail-closed with word alignment'
    translation_manifest = json.loads((assets / 'translations-manifest.json').read_text())
    translation_pack = assets / 'translations.sqlite'
    assert hashlib.sha256(translation_pack.read_bytes()).hexdigest() == translation_manifest['sqlite_sha256']
    tdb = sqlite3.connect(f'file:{translation_pack}?mode=ro', uri=True)
    assert tdb.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
    coordinates = {row[0] for row in db.execute('SELECT id FROM ayah')}
    edition_ids = [row[0] for row in tdb.execute('SELECT id FROM edition ORDER BY rowid')]
    assert edition_ids == translation_manifest['editions'], 'Translation manifest/database edition drift'
    assert 'urdu_jalandhari' in edition_ids, 'Fateh Muhammad Jalandhry translation must remain in the offline pack'
    assert tdb.execute("SELECT language,title,version,source FROM edition WHERE id='urdu_jalandhari'").fetchone() == ('ur','Urdu Translation - Fateh Muhammad Jalandhry','snapshot-47ca096b','https://tanzil.net/trans/'), 'Jalandhari provenance metadata drift'
    for edition in edition_ids:
        assert {row[0] for row in tdb.execute('SELECT ayah_id FROM translation WHERE edition_id=?', (edition,))} == coordinates
        archived = json.loads((ROOT / 'source-vault/translations' / (edition + '.json')).read_text())
        for chapter in archived.values():
            for row in chapter:
                aid = f"Q:{row['chapter']}:{row['verse']}"
                assert tdb.execute('SELECT text,footnotes FROM translation WHERE edition_id=? AND ayah_id=?',
                                   (edition, aid)).fetchone() == (row['text'], row.get('footnotes', '')), ('Translation drift', edition, aid)
    translations = {}
    for aid, text in tdb.execute('SELECT ayah_id,text FROM translation'):
        translations[aid] = translations.get(aid, '') + ' ' + text
    print(f"Translation source identity: all {6236 * len(edition_ids):,} texts and footnotes match their archived coordinates")
    tdb.close()

    # Quran pronunciation binaries are not build inputs. Only a tiny immutable catalog may ship.
    legacy_audio = ROOT / 'source-vault/quran-audio/active/quran-audio'
    accidental_audio_asset = ROOT / 'app/src/main/assets/quran-audio'
    binary_audio_assets = [
        p for p in assets.rglob('*')
        if p.is_file() and p.suffix.lower() in {'.aqp','.opus','.pb','.pack'}
    ]
    assert not legacy_audio.exists() and not accidental_audio_asset.exists(), 'Legacy bundled Quran audio must not be present'
    assert not binary_audio_assets, 'Quran pronunciation binary leaked into base APK assets'
    audio_catalog_path = assets / 'quran-audio-word-catalog.json'
    assert audio_catalog_path.is_file(), 'Missing isolated-word Quran pronunciation catalog'
    audio_catalog = json.loads(audio_catalog_path.read_text())
    assert audio_catalog['schema'] == 1
    assert audio_catalog['delivery'] == 'ISOLATED_WORD_SURAH_CONTAINER_V1'
    assert audio_catalog['source_revision'] == '9796e08caae700f44266255da320adf6e5ab4114'
    assert audio_catalog['canonical_quran_alignment_sha256'] == audio_alignment.hexdigest()
    assert audio_catalog['canonical_quran_audio_words'] == 77326
    assert audio_catalog['surahs'] == 114
    assert len(audio_catalog['packs']) == 114
    assert sum(int(v['words']) for v in audio_catalog['packs'].values()) == 77326
    assert sum(int(v['bytes']) for v in audio_catalog['packs'].values()) == int(audio_catalog['total_bytes'])
    for surah in range(1,115):
        key=f'{surah:03d}'; meta=audio_catalog['packs'][key]
        assert len(meta['sha256']) == 64 and int(meta['bytes']) > 64 and int(meta['words']) > 0
        assert meta['url'].startswith('https://github.com/sundamunda299-rok/quran-app-advance/releases/download/quran-word-audio-muallim-v1-9796e08/')
        assert meta['url'].endswith('/'+key+'.aqp')

    # Hadith is a separate optional immutable Arabic-only pack. A build must contain both files or neither.
    hadith_manifest_path = assets / 'hadith-manifest.json'
    hadith_pack = assets / 'hadith.sqlite'
    assert hadith_manifest_path.exists() == hadith_pack.exists(), 'Incomplete generated Hadith pack'
    if hadith_pack.exists():
        hmanifest = json.loads(hadith_manifest_path.read_text())
        assert hmanifest['schema_version'] == 3
        assert hmanifest.get('arabic_only') is True
        assert hmanifest.get('language_coverage') == ['ar']
        assert hashlib.sha256(hadith_pack.read_bytes()).hexdigest() == hmanifest['sqlite_sha256']
        assert hadith_pack.stat().st_size == int(hmanifest['sqlite_bytes']) and int(hmanifest['sqlite_bytes']) > 0
        hdb = sqlite3.connect(f'file:{hadith_pack}?mode=ro', uri=True)
        assert hdb.execute('PRAGMA integrity_check').fetchone()[0] == 'ok'
        assert hdb.execute('PRAGMA user_version').fetchone()[0] == 3
        assert hdb.execute('SELECT count(*) FROM collection').fetchone()[0] == hmanifest['collections']
        assert hdb.execute('SELECT count(*) FROM hadith').fetchone()[0] == hmanifest['records']
        assert hdb.execute('SELECT count(*) FROM hadith_fts').fetchone()[0] == hmanifest['records']
        tables={row[0] for row in hdb.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        assert 'editorial_translation' not in tables and 'search_context' not in tables
        columns={row[1] for row in hdb.execute('PRAGMA table_info(hadith)')}
        assert {'search_ar','source_sha256','record_kind','arabic','source_ref'} <= columns
        for forbidden in ('english','urdu','bangla','narrator_en','isnad_en','matn_en','search_latin'):
            assert forbidden not in columns, f'Non-Arabic Hadith column survived: {forbidden}'
        indexes={row[0] for row in hdb.execute("SELECT name FROM sqlite_master WHERE type='index'")}
        assert 'grade_assertion_lookup' in indexes, 'Hadith grade lookup index missing'
        assert hdb.execute('SELECT count(DISTINCT hadith_rowid) FROM search_token').fetchone()[0] == hmanifest['records']
        assert not hdb.execute('PRAGMA foreign_key_check').fetchall()
        for arabic, expected in hdb.execute('SELECT arabic,source_sha256 FROM hadith'):
            assert hashlib.sha256(arabic.encode()).hexdigest() == expected

        he_source = ROOT / 'source-vault/hadith/hadeethenc/current'
        he_manifest_path = he_source / 'manifest.json'
        if he_manifest_path.exists():
            he_source_manifest = json.loads(he_manifest_path.read_text())
            assert he_source_manifest['provider'] == 'HadeethEnc.com'
            assert he_source_manifest['runtime_network_required'] is False
            he_languages = {item['language']: item for item in he_source_manifest['languages']}
            assert set(he_languages) == {'ar'}
            meta=he_languages['ar']; raw=he_source/'ar.xlsx'
            assert raw.is_file() and raw.stat().st_size == int(meta['bytes'])
            assert hashlib.sha256(raw.read_bytes()).hexdigest() == meta['sha256']
            assert hdb.execute("SELECT count(*) FROM collection WHERE id='hadeethenc'").fetchone()[0] == 1
            assert hdb.execute("SELECT count(*) FROM hadith WHERE collection_id='hadeethenc'").fetchone()[0] > 0
            assert hdb.execute(
                "SELECT count(*) FROM hadith WHERE collection_id='hadeethenc' "
                "AND source_ref NOT LIKE 'HadeethEnc.com · Arabic%'"
            ).fetchone()[0] == 0
            assert hdb.execute(
                "SELECT count(*) FROM hadith WHERE collection_id<>'hadeethenc' "
                "AND source_ref LIKE 'HadeethEnc.com%'"
            ).fetchone()[0] == 0
        hdb.close()
    android = '{http://schemas.android.com/apk/res/android}'
    android_manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml').getroot()
    application = android_manifest.find('application')
    assert application.get(android + 'name') == '.QuranApp', 'Missing startup wiring'
    main_activity = next(a for a in application.findall('activity') if a.get(android + 'name') == '.MainActivity')
    assert main_activity.get(android + 'theme') == '@style/AppLaunchTheme', 'Main activity must use the launch theme'
    styles_text = (ROOT / 'app/src/main/res/values/styles.xml').read_text(encoding='utf-8')
    api27_styles = (ROOT / 'app/src/main/res/values-v27/styles.xml').read_text(encoding='utf-8')
    splash_styles = (ROOT / 'app/src/main/res/values-v31/styles.xml').read_text(encoding='utf-8')
    splash_icon = (ROOT / 'app/src/main/res/drawable/ic_quran_splash.xml').read_text(encoding='utf-8')
    assert 'name="AppLaunchTheme"' in styles_text
    assert 'android:windowLightNavigationBar' not in styles_text and 'android:windowLayoutInDisplayCutoutMode' not in styles_text, 'API 26 base theme must not reference API 27-only window attributes'
    assert 'android:windowLightNavigationBar' in api27_styles and 'android:windowLayoutInDisplayCutoutMode' in api27_styles, 'API 27 theme must restore navigation-bar and display-cutout behavior'
    assert 'android:windowSplashScreenAnimatedIcon' in splash_styles
    assert '@drawable/ic_quran_splash' in splash_styles
    assert '<vector' in splash_icon and '#D8C28A' in splash_icon
    permissions = {p.get(android + 'name') for p in android_manifest.findall('uses-permission')}
    java_sources = '\n'.join(p.read_text(encoding='utf-8') for p in (ROOT / 'app/src/main/java').rglob('*.java'))
    assert 'https://sunnah.com/' not in java_sources, 'Runtime Hadith website dependency returned'

    # Translation speech must recover automatically when Android removes or renames a saved offline voice.
    translation_speech_text = (ROOT / 'app/src/main/java/com/aaris/quran/TranslationSpeech.java').read_text(encoding='utf-8')
    assert 'TranslationSpeech(Context context){' in translation_speech_text and 'this.context=context.getApplicationContext();' in translation_speech_text, 'Translation speech must not retain an Activity context across slow TTS initialization'
    assert 'private Voice preferredVoice(String language,List<Voice> available)' in translation_speech_text, 'Translation speech must resolve a usable offline voice centrally'
    assert 'preferences.edit().putString(language,voiceKey(fallback)).apply();' in translation_speech_text, 'A stale or missing voice preference must be repaired to the best installed offline voice'
    assert 'Voice selected=preferredVoice(entry.edition.language,available);' in translation_speech_text, 'Translation playback must use the resilient voice resolver'
    assert 'Voice current=preferredVoice(sample.edition.language,available);' in translation_speech_text, 'Voice chooser must display the same effective voice used for playback'
    assert 'Your saved device voice is unavailable' not in translation_speech_text, 'A stale saved voice must not block another installed offline voice'

    # Appearance Studio must preserve Arabic shaping while keeping transparent surfaces readable.
    appearance_text = (ROOT / 'app/src/main/java/com/aaris/quran/Appearance.java').read_text(encoding='utf-8')
    appearance_studio_text = (ROOT / 'app/src/main/java/com/aaris/quran/AppearanceStudio.java').read_text(encoding='utf-8')
    arabic_text = (ROOT / 'app/src/main/java/com/aaris/quran/ArabicText.java').read_text(encoding='utf-8')
    glass_text = (ROOT / 'app/src/main/java/com/aaris/quran/Glass.java').read_text(encoding='utf-8')
    quran_text = (ROOT / 'app/src/main/java/com/aaris/quran/QuranText.java').read_text(encoding='utf-8')
    assert '.put("version",9)' in appearance_text, 'Appearance persistence schema was not upgraded safely'
    assert 'effectiveCardOpacity()' in appearance_text and 'effectiveSurfaceAtGradientEnd()' in appearance_text and 'surfaceHighlightAtGradientEnd()' in appearance_text
    assert 'boolean rendersGradient(){return gradient&&!reducedEffects;}' in appearance_text, 'Reduced-effects mode must remove hidden gradient endpoints from contrast calculations'
    assert 'if(style.rendersGradient())' in appearance_studio_text, 'Appearance preview must use the same gradient visibility rule as runtime'
    assert 'style.font=index;style.name="My style";commit();renderControls();' in appearance_studio_text, 'Changing the Quran writing style must clear a stale preset identity'
    for mutation in ('style.textFinish=finishIndex;style.textGlass=finishIndex==Appearance.TEXT_GLASS;style.name="My style"', 'style.glass=true;style.name="My style"', 'style.glass=false;style.name="My style"', 'style.autoBalance=!style.autoBalance;style.name="My style"', 'style.reducedEffects=!style.reducedEffects;style.name="My style"', 'style.gradient=true;style.name="My style"', 'style.autoShadowColor=!style.autoShadowColor;style.name="My style"', 'style.autoBalance=true;style.autoBalanceEffects();style.name="My style"', 'style.gradient=false;style.name="My style"'):
        assert mutation in appearance_studio_text, 'Appearance mutations must not leave a preset falsely selected'
    assert 'private void normalizeEditingLayer()' in appearance_studio_text and 'if(layer==5&&!style.gradient){layer=0;invalidateEditorColor();}' in appearance_studio_text, 'Appearance undo/redo must not leave a hidden gradient layer selected'
    assert 'b.setMinHeight(dp(activity,48))' in appearance_studio_text, 'Appearance compact choices must keep the Android 48dp minimum touch target'
    assert 'line.addView(seek,new LinearLayout.LayoutParams(0,dp(activity,48),1));' in appearance_studio_text, 'Appearance sliders must keep a 48dp touch target'
    assert appearance_studio_text.count('new LinearLayout.LayoutParams(dp(activity,48),dp(activity,48))') >= 2, 'Appearance palette swatches must use 48dp tappable containers'
    assert 'outer.addView(visual,new FrameLayout.LayoutParams(dp(activity,27),dp(activity,27),Gravity.CENTER));' in appearance_studio_text, 'Palette visual dots must stay compact inside the larger touch target'
    assert 'visual.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);' in appearance_studio_text, 'Palette swatches must expose one semantic accessibility node instead of duplicate inner-dot nodes'
    assert 'HorizontalScrollView palette=new HorizontalScrollView(activity)' in appearance_studio_text and 'palette.addView(dots,new HorizontalScrollView.LayoutParams(-2,-2));controls.addView(palette);' in appearance_studio_text, 'Expanded palette touch targets must remain usable on narrow screens'
    assert 'new LinearLayout.LayoutParams(dp(activity,118),dp(activity,48))' in appearance_studio_text, 'Saved appearance chips must keep a 48dp touch target'
    assert 'boolean canUndo=historyIndex>0,canRedo=historyIndex+1<history.size();' in appearance_studio_text, 'Appearance history controls must derive enabled state from the real history cursor'
    assert 'undo.setEnabled(canUndo);undo.setFocusable(canUndo);undo.setAlpha(canUndo?1f:.45f);' in appearance_studio_text and 'redo.setEnabled(canRedo);redo.setFocusable(canRedo);redo.setAlpha(canRedo?1f:.45f);' in appearance_studio_text, 'Unavailable Undo/Redo controls must be visibly and semantically disabled instead of silently no-oping'
    assert 'private void renderControls(){\n        normalizeEditingLayer();' in appearance_studio_text, 'Appearance editor must normalize its editing target before rebuilding controls'
    assert appearance_studio_text.count('public void onStopTrackingTouch(SeekBar s){commit();renderControls();}') >= 2, 'Appearance sliders must rebuild editor controls after commit so swatches and selected states never remain stale'
    assert '!highContrast&&appearance.rendersGradient()&&backgroundGradient!=null' in glass_text, 'Runtime backdrop must share the appearance gradient visibility rule'
    assert 'TEXT_PLAIN=0,TEXT_SOFT=1,TEXT_GLASS=2,TEXT_FOIL=3' in appearance_text
    assert 'shadowAngle' in appearance_text and 'shadowDistance' in appearance_text and 'gradientAngle' in appearance_text
    assert 'style.readabilitySummary()' in appearance_studio_text and 'Smart balance' in appearance_studio_text
    assert 'Shadow angle' in appearance_studio_text and 'Gradient angle' in appearance_studio_text
    assert 'style.textFinish!=Appearance.TEXT_PLAIN' in arabic_text and 'Appearance.TEXT_FOIL' in arabic_text
    assert 'cachedGradientSurface!=style.effectiveSurfaceAtGradientEnd()' in arabic_text
    assert 'shadowDistance=0' in appearance_text, 'Legacy saved themes must keep the previous zero-distance shadow default'
    assert 'wordHighlighted||getSelectionStart()!=getSelectionEnd()' in arabic_text, 'Selected Quran text must bypass decorative shaders'
    assert 'setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)' in quran_text and '@SuppressLint("WrongConstant")' in quran_text and 'android.graphics.text.LineBreaker' not in quran_text, 'Quran TextView break strategy must stay minSdk-safe while locally suppressing the SDK-35 WrongConstant mismatch'
    assert 'appearance.effectiveCardOpacity()' in glass_text and 'appearance.effectiveBorderStrength()' in glass_text
    assert 'cachedGradientAngle!=appearance.gradientAngle' in glass_text
    assert 'setLetterSpacing(' not in quran_text and 'setLetterSpacing(' not in arabic_text, 'Do not alter Quran Arabic tracking/shaping'

    # Large Hadith-pack browsing must never regress to synchronous SQLite reads on the Android UI thread.
    main_activity_text = (ROOT / 'app/src/main/java/com/aaris/quran/MainActivity.java').read_text(encoding='utf-8')
    quran_app_text = (ROOT / 'app/src/main/java/com/aaris/quran/QuranApp.java').read_text(encoding='utf-8')
    learning_store_text = (ROOT / 'app/src/main/java/com/aaris/quran/LearningStore.java').read_text(encoding='utf-8')
    backup_validator_text = (ROOT / 'app/src/main/java/com/aaris/quran/BackupValidator.java').read_text(encoding='utf-8')
    content_store_text = (ROOT / 'app/src/main/java/com/aaris/quran/ContentStore.java').read_text(encoding='utf-8')
    translation_store_text = (ROOT / 'app/src/main/java/com/aaris/quran/TranslationStore.java').read_text(encoding='utf-8')
    hadith_store_text = (ROOT / 'app/src/main/java/com/aaris/quran/HadithStore.java').read_text(encoding='utf-8')
    quran_audio_store_text = (ROOT / 'app/src/main/java/com/aaris/quran/QuranAudioStore.java').read_text(encoding='utf-8')
    quran_audio_downloads_text = (ROOT / 'app/src/main/java/com/aaris/quran/QuranAudioDownloadManager.java').read_text(encoding='utf-8')
    offline_contract_text = (ROOT / 'tools/check_offline_contract.py').read_text(encoding='utf-8')
    assert 'private static final String REPO=' not in quran_audio_downloads_text and 'private static final String REVISION=' not in quran_audio_downloads_text, 'Do not keep dead download-source constants outside the verified audio catalog'
    assert 'runtime pack host repository changed' not in offline_contract_text, 'Offline contract must not bind runtime downloads to a dead Java constant'
    assert 'release_base!=RELEASE_BASE+"quran-word-audio-muallim-v1-9796e08"' in offline_contract_text, 'Offline contract must bind runtime word-audio packs to the public distribution release through the catalog'
    assert 'if(Build.VERSION.SDK_INT>=21)spinner.setIndeterminateTintList' not in main_activity_text, 'minSdk 26 must not retain obsolete API-21 spinner compatibility branches'
    word_audio_player_text = (ROOT / 'app/src/main/java/com/aaris/quran/WordAudioPlayer.java').read_text(encoding='utf-8')
    recitation_downloads_text = (ROOT / 'app/src/main/java/com/aaris/quran/RecitationDownloads.java').read_text(encoding='utf-8')
    listening_mode_text = (ROOT / 'app/src/main/java/com/aaris/quran/ListeningMode.java').read_text(encoding='utf-8')
    recitation_service_text = (ROOT / 'app/src/main/java/com/aaris/quran/RecitationService.java').read_text(encoding='utf-8')
    ambient_service_text = (ROOT / 'app/src/main/java/com/aaris/quran/AmbientRecallService.java').read_text(encoding='utf-8')
    assert 'cleanupOldPacks(folder,target);' in content_store_text and '"install.tmp".equals(name)' in content_store_text, 'Verified Quran pack updates must reclaim obsolete database/staging files'
    assert '"translations.installing".equals(file.getName())' in translation_store_text, 'Verified translation pack updates must reclaim an abandoned install staging file'
    assert 'verifyInstalledPack(target,packHash);' in hadith_store_text and 'SQLiteDatabase.OPEN_READWRITE|SQLiteDatabase.NO_LOCALIZED_COLLATORS' in hadith_store_text and 'opened.rawQuery("PRAGMA quick_check",null)' in hadith_store_text and 'packHash.equals(ContentStore.hash(target))' in hadith_store_text and 'SQLiteDatabase.OPEN_READONLY' in hadith_store_text, 'Hadith installation must permit the Android FTS5 integrity command, preserve the bundled hash, and reopen the verified pack read-only'
    assert 'try{writeVerificationMarker(marker,target,packHash,packBytes);}' in hadith_store_text and 'catch(IOException ignored){}' in hadith_store_text, 'A failed Hadith verification-marker optimization must not hide a cryptographically verified evidence pack'
    assert 'recoverInterruptedInstalls();' in quran_audio_store_text and 'validateContainer(target,meta,true);' in quran_audio_store_text and 'if(!target.exists()&&old.renameTo(target))delete(markerFile(surah));' in quran_audio_store_text, 'Interrupted Quran audio replacement must verify a new target before discarding the rollback pack and restore the rollback when needed'
    assert 'cleanupObsoletePartials();' in quran_audio_store_text and 'name.startsWith(".partial-")' in quran_audio_store_text, 'Quran audio must discard resumable partials from obsolete immutable source revisions'
    assert 'try{writeMarker(marker,markerValue(file,meta));}catch(IOException ignored){}' in quran_audio_store_text, 'A failed optimization marker write must not invalidate a fully verified Quran audio pack'
    download_all = quran_audio_downloads_text.split('synchronized void downloadAll(', 1)[1].split('private synchronized void finish(', 1)[0]
    assert download_all.index('try{') < download_all.index('store.installationSummary()') < download_all.index('catch(Exception e)') < download_all.index('finish(failure);'), 'Word-audio Download All must release its reservation after an installed-pack inspection failure'
    assert 'AudioManager.ACTION_AUDIO_BECOMING_NOISY' in word_audio_player_text and 'registerNoisyReceiverLocked();' in word_audio_player_text, 'Word pronunciation playback must stop if a private audio route disconnects'
    assert 'Context.RECEIVER_NOT_EXPORTED' in word_audio_player_text and 'unregisterNoisyReceiverLocked();abandonFocus();' in word_audio_player_text, 'Word-audio noisy-route receiver must stay private and be released with playback state'
    audio_install_start = quran_audio_store_text.index('    synchronized void installDownloaded(')
    audio_install_end = quran_audio_store_text.index('\n    private static SurahIndex parseIndex', audio_install_start)
    audio_install = quran_audio_store_text[audio_install_start:audio_install_end]
    assert 'SurahIndex index=parseIndex(target,meta,false);' in audio_install and 'try{writeMarker(marker,markerValue(target,meta));}catch(IOException ignored){}' in audio_install, 'Installing a verified word-audio pack must not roll back solely because its optimization marker cannot be written'
    assert 'legacyRoot=new File(c.getFilesDir(),"recitations-v1")' in recitation_downloads_text and 'void cleanupLegacyCache()' in recitation_downloads_text, 'Wrong-coordinate legacy recitation bytes must have an explicit cleanup path'
    assert 'connection.setInstanceFollowRedirects(true)' in recitation_downloads_text and 'connection.setInstanceFollowRedirects(false)' not in recitation_downloads_text, 'Whole-ayah recitation downloads must tolerate normal HTTPS CDN redirects'
    assert 'connection.getURL().getProtocol()' in recitation_downloads_text and 'redirected away from HTTPS' in recitation_downloads_text, 'Recitation redirect handling must reject transport downgrade'
    assert 'connection.setRequestProperty("Range",clip.range(existing))' in recitation_downloads_text and 'connection.setRequestProperty("If-Range",state.validator)' in recitation_downloads_text, 'Interrupted whole-ayah downloads must resume only against the validator-bound remote representation'
    assert 'connection.getHeaderField("Content-Range")' in recitation_downloads_text and 'AudioHttpRange.Range range=response==206?AudioHttpRange.parse(connection.getHeaderField("Content-Range"),start,objectBytes,declared)' in recitation_downloads_text and 'long responseLength=range==null?declared:range.length;' in recitation_downloads_text, 'Resumed whole-ayah bytes must validate the returned range and enforce its interval length before appending'
    assert 'range.end>=clip.offset+clip.length' in recitation_downloads_text and 'clip.sha256.equals(sha)' in recitation_downloads_text, 'Only the catalogued MP3 bytes can become a saved ayah'
    assert 'ResumeState readResumeState' in recitation_downloads_text and 'writeResumeState(resume,stableValidator,total)' in recitation_downloads_text, 'Whole-ayah resume metadata must survive cancellation so the current ayah can continue instead of restarting'
    assert 'Incomplete audio; retry will resume' in recitation_downloads_text and 'finally{' in recitation_downloads_text, 'Interrupted whole-ayah transfers must preserve valid partial bytes for retry'
    assert 'clearPartial(temporary,resume)' in recitation_downloads_text, 'Invalid or unbound whole-ayah partials must be discarded before reuse'
    assert 'directory.getUsableSpace()' in recitation_downloads_text and 'STORAGE_HEADROOM_BYTES' in recitation_downloads_text, 'Whole-ayah downloads must fail cleanly before exhausting known available storage'
    assert 'recitationDownloadWorker.execute(recitationDownloads::cleanupLegacyCache);' in quran_app_text, 'Legacy recitation cleanup must run away from the Android UI thread'
    assert 'private boolean ensureWindowEnvironment()' in ambient_service_text and 'if(display==null)return false;' in ambient_service_text and 'createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,null)' in ambient_service_text, 'Ambient recall must wait for a display-associated window context instead of using a non-visual Service context on API 30+'
    assert 'if(!ensureWindowEnvironment()){handler.removeCallbacks(tick);handler.postDelayed(this::prepareCard,1000L);return;}' in ambient_service_text, 'A transiently unavailable display must retry the pending recall card without crashing or consuming the recall interval'
    assert 'layout.setPadding(left,top,right,bottom);overlay.setPadding(left,top,right,bottom);' in main_activity_text, 'Interactive UI must consume system/IME insets without insetting the full-screen themed backdrop'
    assert 'if(observer!=null)observer.onTouchEvent(event);' in main_activity_text and 'return super.dispatchTouchEvent(event);' in main_activity_text, 'Reader swipe observation must continue to dispatch events to ayah children'
    reader_layout = main_activity_text.split('private void reader(){', 1)[1].split('\n    }', 1)[0]
    reader_tools = main_activity_text.split('private void readerControls(', 1)[1].split('\n    }', 1)[0]
    assert (
        0 <= reader_layout.find('readerControls(linkedFatiha,shareHeader);')
        < reader_layout.find('LinearLayout page=scrollBody()') < reader_layout.find('enableReaderSwipe();')
        and 'header.addView(controls,' in reader_tools
        and 'body.addView(controls,new LinearLayout.LayoutParams(-1,-2));' in reader_tools
    ), 'Both reader toolbars must stay above the verse scroll view, outside page-swipe observation'
    assert 'if(!quietReader){TextView interaction=text(this,"Tap a word for meaning · Tap a card or ⋯ for ayah tools · Swipe sideways to turn pages"' in main_activity_text, 'Reader affordance hint must explain word taps, ayah tools and sideways paging without appearing in focus reading'
    assert 'String listenTitle=activeAyah?(pausedAyah?"Resume":"Pause"):"Listen";' in main_activity_text and 'String listenIcon=activeAyah&&!pausedAyah?"pause":"play";' in main_activity_text and 'ayahShortcut(listenIcon,listenTitle,' in main_activity_text and 'ayahShortcut(saved?"bookmark-filled":"bookmark",saved?"Saved":"Save",' in main_activity_text and 'ayahShortcut("share","Share",' in main_activity_text and 'primary("Listen from "+a.surah+":"+a.number' in main_activity_text, 'Ayah tools must keep listening language, playback state and the three most common actions consistent and immediately scannable'
    assert 'private void refreshAyahActionPlaybackUi()' in main_activity_text and 'ayahActionDialog=dialog;ayahActionListen=listen;ayahActionListenId=a.id;' in main_activity_text and 'refreshAyahActionPlaybackUi();' in main_activity_text and 'if(ayahActionDialog==dialog){ayahActionDialog=null;ayahActionListen=null;ayahActionListenId=null;}' in main_activity_text, 'Open Ayah tools must stay synchronized with external play, pause and resume state without leaking stale sheet views'
    assert 'addGroupRow(study,settingsRow("book","Translations & compare"' in main_activity_text and 'settingsRow("speaker","Reciter & audio"' in main_activity_text and 'actionRow("copy","Copy ayah"' in main_activity_text and 'actionRow("speaker","Listen to translation · Device voice"' in main_activity_text, 'Ayah tools must distinguish navigable destinations from immediate actions instead of showing misleading chevrons everywhere'
    assert 'settingsRow("repeat","Practice next-ayah transition"' in main_activity_text and 'settingsRow("book","Continue from this ayah"' in main_activity_text and 'settingsRow("next","Continue from this ayah"' not in main_activity_text, 'Ayah tool rows must avoid duplicate leading and trailing navigation chevrons'
    assert 'evidenceSelected?"Evidence · Selected":"Add to evidence"' in main_activity_text and 'selectedEvidence.remove(a.id);selectionTrace.remove(a.id);toast("Removed from evidence")' in main_activity_text, 'Reader evidence selection must show current state and support removing an accidental selection in place'
    assert 'HorizontalScrollView quickActions' not in main_activity_text and 'controls.addView(tools,new LinearLayout.LayoutParams(-1,-2));' in main_activity_text, 'Core reader utilities must stay visible without a horizontally hidden control strip'
    assert 'filter.setHint("Surah name or exact number")' in main_activity_text and 'private boolean surahMatchesQuery(ContentStore.Surah surah,String query)' in main_activity_text and 'if(query.matches("\\\\d{1,3}"))return surah.id==Integer.parseInt(query);' in main_activity_text and 'if(!surahMatchesQuery(s,query))continue;' in main_activity_text, 'Surah library numeric search must match the exact Surah number instead of substring-matching 2 against 12, 20, 21 and similar IDs'
    assert 'private View actionRow(String icon,String title,Runnable click)' in main_activity_text and 'actionRow(evidenceSelected?"check":"plus"' in main_activity_text and 'actionRow("close","Clear search history"' in main_activity_text, 'Immediate sheet commands must use action rows without a misleading navigation chevron'
    assert 'titles.addView(label("QURAN · OFFLINE"))' in main_activity_text and 's.name+" · Ayahs "+readerStart+"–"+Math.min(s.count,readerStart+7)' in main_activity_text, 'The fixed reader header must keep Surah and visible ayah range discoverable while scrolling'
    assert 'iconButton("focus","Focus reading",()->{quietReader=true;show();})' in main_activity_text and 'case "focus":' in glass_text, 'Focus reading must use a dedicated focus glyph instead of a theme-like moon icon'
    assert 'iconButton("text","Reading style",this::appearanceStudio)' in main_activity_text, 'Reader style controls must stay directly reachable through a compact icon instead of routing through general settings'
    assert 'readerListenButton=(FrameLayout)primaryIconButton("play","Listen from ayah "+readerStart' in main_activity_text and 'addReaderTool(tools,readerListenButton,true,inlineEdition);' in main_activity_text and 'if(target!=null)toggleReaderPlayback(target);' in main_activity_text, 'Reader quick actions must expose icon-only primary playback with an accessible name'
    assert 'private Ayah readerListenTarget()' in main_activity_text and 'app.recitationAyah>=readerStart&&app.recitationAyah<=last' in main_activity_text and 'return content.ayah("Q:"+readerSurah+":"+readerStart);' in main_activity_text, 'Reader primary playback must follow the active ayah when it is on the visible page instead of unexpectedly restarting the page first ayah'
    assert 'button.setContentDescription(description);' in main_activity_text and 'button.setTooltipText(description);' in main_activity_text and 'icon.setType(currentPage&&!paused?"pause":"play")' in main_activity_text and 'refreshReaderListenUi();' in main_activity_text, 'Reader play and pause symbols and accessible actions must stay synchronized'
    assert 'wordAudioReaderButton=(FrameLayout)iconButton("download",wordAudioReaderLabel(readerSurah),()->audioSurahPrompt(readerSurah))' in main_activity_text and 'private void updateWordAudioReaderButton(FrameLayout target,String label)' in main_activity_text and 'icon.setType(installed?"check":"download")' in main_activity_text and 'value>=0?"Word audio download · "+value+"%":"Downloading word audio"' in main_activity_text, 'Word-audio state must stay compact, visible and semantic without widening the reader toolbar'
    assert 'operationBanner.setVisibility((active>0||reciterVisible||wordVisible)&&!quietReader?View.VISIBLE:View.GONE);' in main_activity_text and 'if(operationDownloadProgress!=null&&(quietReader||reciterVisible&&wordVisible))operationDownloadProgress.setVisibility(View.GONE);' in main_activity_text, 'Focus reading must suppress background-task chrome and progress bars while preserving the running work'
    assert 'new LinearLayout.LayoutParams(0,dp(this,48),1)' in main_activity_text and 'size.setMarginStart(dp(this,8))' in main_activity_text and 'addReaderTool(tools,wordAudioReaderButton,false,inlineEdition);' in main_activity_text, 'Reader utilities must share an aligned 48dp minimum touch row with RTL-aware spacing'
    assert 'TextView counter=text(this,"Ayahs "+readerStart+"–"+Math.min(s.count,readerStart+7)+" of "+s.count' in main_activity_text, 'Reader paging must describe the visible ayah range without adding text Next/Previous buttons'
    assert 'LinearLayout panel=card(page,Surface.Kind.MUSHAF);panel.setBackground(Glass.touch(this,Surface.Kind.MUSHAF,highContrast));Glass.cardMotion(panel);' in main_activity_text and 'panel.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);ayahActions(a);});panel.setTooltipText("Ayah actions");' in main_activity_text and 'ObjectAnimator.ofFloat(view,View.SCALE_X,.993f)' in glass_text, 'Ayah cards should expose ripple, tactile tap-to-actions and restrained large-surface press motion'
    assert 'recitationBanner=recitationMiniPlayer()' in main_activity_text and 'recitationBanner=button("",()->audioControls' not in main_activity_text, 'Active recitation must use one compact transport surface instead of the legacy text-only banner'
    assert 'primaryIconButton("pause","Pause recitation"' in main_activity_text and 'iconButton("close","Exit focus reading"' in main_activity_text, 'Playback and focus-reading controls must remain visually discoverable with icon-first affordances'
    assert 'if(!wasVisible){recitationBanner.setVisibility(View.VISIBLE);Glass.reveal(recitationBanner);}' in main_activity_text, 'The recitation mini-player should reveal smoothly when playback becomes active'
    assert 'Glass.dismiss(recitationBanner' in main_activity_text and 'static void dismiss(View view,Runnable finished)' in glass_text, 'The recitation mini-player must dismiss with motion instead of disappearing abruptly'
    assert 'setAlpha(.72f);setScaleX(.86f);setScaleY(.86f);' in glass_text and 'setDuration(120L)' in glass_text, 'Play/pause glyph changes should use one restrained reduced-motion-aware icon transition'
    assert 'private void setReaderOfflineBadge(FrameLayout button,boolean offline)' in main_activity_text and 'tick.setTag("reader-offline-badge")' in main_activity_text and 'case "check":' in glass_text, 'Downloaded recitation state should use one tiny semantic check badge without widening the ayah toolbar'
    assert 'app.recitationBuffering=buffering' in recitation_service_text and 'app.recitationBuffering?Glass.PlaybackState.LOADING:Glass.PlaybackState.PLAYING' in main_activity_text, 'Display must follow the service buffering state'
    assert 'recitationBannerEyebrow.setText(state.label.toUpperCase(Locale.ROOT)+" · "+address)' in main_activity_text and 'recitationBannerLabel.setText(surahName)' in main_activity_text, 'Mini-player must keep a stable Surah title alongside the current ayah and playback state'
    assert 'Glass.playbackOutline(recitationBanner,state,false,true)' in main_activity_text and 'state!=PlaybackState.PAUSED&&motionEnabled()' in glass_text and 'owner.getWindowVisibility()==View.VISIBLE&&owner.isShown()' in glass_text, 'Playback motion must follow the active visible state and reduced-motion settings'
    assert 'icon.setType(saved?"bookmark-filled":"bookmark")' in main_activity_text and 'case "bookmark-filled":' in glass_text, 'Saved ayahs need an unmistakable filled bookmark state without adding text clutter'
    assert 'f.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);action.run();});' in main_activity_text, 'Icon controls should provide subtle system-respecting tactile confirmation'
    assert 'chip.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click.run();});' in main_activity_text, 'Compact action chips should provide subtle system-respecting tactile confirmation'
    voice_dock_text = (ROOT / 'app/src/main/java/com/aaris/quran/VoiceDock.java').read_text(encoding='utf-8')
    assert 'voiceDock=new VoiceDock(this,this::voiceSearch,this::voiceOptions)' in main_activity_text and 'new Glass.Icon(context,"mic")' in voice_dock_text, 'Voice search must expose the accessible embedded microphone symbol'
    assert 'voiceLayer.setLayoutDirection(View.LAYOUT_DIRECTION_LTR)' in main_activity_text and 'Gravity.END|Gravity.BOTTOM' in main_activity_text, 'The microphone must stay in the requested right corner without changing the reader text direction'
    assert 'Stop microphone' in voice_dock_text and 'button.setContentDescription' in voice_dock_text and 'button.setOnLongClickListener' in voice_dock_text, 'The dock must expose Stop and discoverable voice/language options'
    assert 'b.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click.run();});' in main_activity_text and 'v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);boolean saved=learning.toggleBookmark' in main_activity_text, 'Text CTAs and bookmark actions should keep restrained tactile confirmation'
    assert 'box.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);click.run();});' in main_activity_text, 'Dashboard quick actions should use the same restrained tactile confirmation as the rest of the app'
    assert 'hadithCatalogRow(info.nameEn,info.nameAr,info.count,()->hadithCollection(info.id))' in main_activity_text and 'Glass.cardMotion(entry);' in main_activity_text and 'hadithRecord(record.id,null,null,null,matchedQuery,contiguous);});Glass.cardMotion(c);' in main_activity_text, 'Hadith collection and record rows must use restrained press motion while retaining that record request\'s own highlight evidence'
    assert 'hadithCatalogRow(bookLabel,book.nameAr,book.count,()->hadithBook(collectionId,book))' in main_activity_text and 'entry.setBackground(Glass.roundedTouch' in main_activity_text and 'entry.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);open.run();});' in main_activity_text, 'Hadith book rows must keep ripple and tactile navigation feedback'
    assert 'row.setBackground(Glass.touch(this,Surface.Kind.BUTTON,highContrast));TextView ar=arabic(word.arabic,28)' in main_activity_text and 'wordDetails(word);});Glass.motion(row);page.addView(row);' in main_activity_text, 'Word-by-word rows should look tappable and confirm the tap before opening details'
    assert 'more.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);loadHadithSearch' in main_activity_text and 'more.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);loadQuranResults' in main_activity_text, 'Load-more buttons must retain tactile feedback when replacing their original click listeners'
    assert 'select.setOnClickListener(v->{\n            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);' in main_activity_text, 'Evidence selection must keep tactile feedback after replacing the shared button listener'
    assert 'ScrollView target=activeScroll;' in main_activity_text and 'target.smoothScrollTo(0,0)' in main_activity_text and 'target.scrollTo(0,0)' in main_activity_text and 'activeScroll=sc;' in main_activity_text, 'Re-selecting any active main tab should provide a familiar return-to-top shortcut while respecting reduced motion'
    assert 'v.setBackground(Glass.touch(this,tab==index?Surface.Kind.PRIMARY:Surface.Kind.NAV,highContrast));' in main_activity_text and 'v.setContentDescription(title+(tab==index?", selected":""))' in main_activity_text, 'Bottom navigation must retain ripple feedback, a clear primary selected surface and explicit selected accessibility state'
    assert 'row.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);open(s.id,1);});' in main_activity_text, 'Opening a Surah from the library should use the same restrained tactile confirmation as other navigable rows'
    assert 'Glass.Icon filterIcon=new Glass.Icon(this,"search")' in main_activity_text and 'iconButton("close","Clear Surah search",()->filter.setText(""))' in main_activity_text and 'No Surah matches this name or number.' in main_activity_text, 'Quran library filtering must look searchable, offer an immediate clear affordance and explain an empty result instead of showing a blank screen'
    assert 'recitationBannerPrevious.setContentDescription(previousDescription);recitationBannerPrevious.setTooltipText(previousDescription);' in main_activity_text and 'recitationBannerNext.setContentDescription(nextDescription);recitationBannerNext.setTooltipText(nextDescription);' in main_activity_text, 'Mini-player boundary labels must stay synchronized for TalkBack and long-press tooltips'
    assert 'recitationBannerPrevious=iconButton("skip-previous","Previous ayah"' in main_activity_text and 'recitationBannerNext=iconButton("skip-next","Next ayah"' in main_activity_text and 'case "skip-previous":' in glass_text and 'case "skip-next":' in glass_text, 'Media transport must use skip glyphs that are visually distinct from Quran page-navigation chevrons'
    assert 'pad(info,10,4);info.setMinimumHeight(dp(this,48));info.setGravity(Gravity.CENTER_VERTICAL);' in main_activity_text and 'info.setBackground(Glass.touch(this,Surface.Kind.BUTTON,highContrast));' in main_activity_text, 'Mini-player center details must keep a full touch target and visible ripple affordance'
    assert 'infoSize.setMarginStart(dp(this,4));infoSize.setMarginEnd(dp(this,4));bar.addView(info,infoSize);' in main_activity_text, 'Mini-player center details need breathing room between transport controls'
    assert 'recitationBannerInfo.setContentDescription(infoDescription);recitationBannerInfo.setTooltipText(infoDescription);' in main_activity_text, 'Mini-player visible tooltip and accessibility description must stay synchronized with playback state'
    assert 'button("Review due word",()->review(w.id))' in main_activity_text and 'Selected word · Review meaning' not in main_activity_text, 'Reader recall CTA should describe the actual due-word action instead of implying an active selection'
    assert 'Tap the bookmark icon on any ayah to save it here.' in main_activity_text and 'settingsRow("bookmark",content.surah(a.surah).name+" · Ayah "+a.number' in main_activity_text, 'Bookmarks should teach the direct reader affordance and render saved items as navigable rows'
    assert 'iconButton("back","Back",this::onBackPressed)' in main_activity_text and '"Back to reading"' not in main_activity_text, 'Unified search Back must retain its accurate label and share the hardware Back route'
    assert 'if(searching){startManualVoicePassage();searchGeneration.incrementAndGet();cancelSearchWork();show();return;}' in main_activity_text, 'Leaving search must fence old microphone callbacks, cancel its search work and return to the source context'
    assert 'styleSearchScope(chip,scopes[i],searchScope==i)' in main_activity_text and 'styleSearchScope(scopeChips[j],scopes[j],searchScope==j)' in main_activity_text, 'Initial and changed search scopes must use the same accessible selection styling'
    search_scope_style = main_activity_text.split('    private void styleSearchScope(', 1)[1].split('\n    }', 1)[0]
    assert 'chip.setSelected(selected);chip.setContentDescription(name+(selected?", selected":""))' in search_scope_style and 'int fill=selected?Appearance.readable(appearance.accent,appearance.background):appearance.buttonSurface()' in search_scope_style and 'chip.setBackground(Glass.roundedTouch(this,fill,' in search_scope_style, 'Search scopes must expose semantic selected state, a spoken selected label and a distinct selected surface'
    assert 'choice.setSelected(current);choice.setContentDescription(optionName+(current?", selected":""))' in main_activity_text and 'repeat.setSelected(current);repeat.setContentDescription("Repeat "+n+(current?", selected":""))' in main_activity_text, 'Reciter and repeat choices must expose semantic selected state for accessibility'
    assert 'b.setSelected(current);b.setContentDescription(name+(current?", selected":""))' in main_activity_text, 'Word-meaning language choices must expose semantic selected state for accessibility'
    assert 'settingsRow("download","Export backup",this::backup)' in main_activity_text and 'settingsRow("cards","Restore backup",this::restorePicker)' in main_activity_text, 'Backup settings must describe the actual export and restore actions without ambiguous duplicate wording'
    assert 'private LinearLayout sheet(String title){return sheet(title,null);}' in main_activity_text and 'private LinearLayout sheet(String title,Runnable back)' in main_activity_text and 'if(back!=null){' in main_activity_text and 'iconButton("back","Back",back)' in main_activity_text, 'Nested bottom sheets need one native icon-only back affordance while root sheets keep the existing close-only header'
    assert 'dialog.setOnDismissListener(d->{if(activeDialog==dialog)activeDialog=null;});' in main_activity_text, 'Generic bottom sheets must clear their active-dialog reference when dismissed so later actions never target stale UI state'
    assert 'new HadithPage(title,()->hadithCollection(collectionId),null)' in main_activity_text and 'Runnable backToBook=()->hadithBook(collectionId,book);' in main_activity_text, 'Hadith collection and book hierarchy must remain navigable after opening deeper local evidence'
    assert 'hadithRecordsPage(title,collectionId,bookId,chapterId,offset,back,scrollY)' in main_activity_text and 'hadithRecord(record.id,bookId,chapterId,returnToPage)' in main_activity_text and 'screen.scroll.scrollTo(0,scrollY)' in main_activity_text, 'Hadith detail must return to the original list and scroll position'
    assert 'new HadithPage("Hadith",back,navigation)' in main_activity_text and 'window.setLayout(-1,-1);applyWindowBars(window)' in main_activity_text and 'iconButton("back","Back",dialog::cancel)' in main_activity_text, 'Hadith reading must fill the window and return through the page back action'
    assert 'Gravity.LEFT' not in main_activity_text and 'Gravity.RIGHT' not in main_activity_text, 'Main activity UI must use semantic START/END gravity so Arabic/Urdu and mirrored layouts stay coherent'
    assert '.leftMargin=' not in main_activity_text and '.rightMargin=' not in main_activity_text, 'Main activity spacing must use semantic start/end margins so mirrored layouts do not drift'
    assert 'Gravity.LEFT' not in appearance_studio_text and 'Gravity.RIGHT' not in appearance_studio_text, 'Appearance previews and selection badges must mirror through START/END rather than physical left/right'
    assert '.leftMargin=' not in appearance_studio_text and '.rightMargin=' not in appearance_studio_text, 'Appearance control spacing must use semantic start/end margins'
    assert 'setLayoutDirection(View.LAYOUT_DIRECTION_RTL);' in quran_text_source and 'setGravity(Gravity.START);setIncludeFontPadding(true);' in quran_text_source, 'Quran text must keep intrinsic RTL layout while aligning to semantic START'
    assert 'performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);tapped.onClick(this);performClick();' in quran_text_source, 'Tapping a Quran word should give one subtle system-respecting confirmation before opening meaning'
    assert 'overlay.addView(ribbon,params);Glass.reveal(ribbon);' in main_activity_text, 'Word meaning peek should enter with the shared reduced-motion-aware reveal instead of appearing abruptly'
    assert 'int glyphSize=primary?25:23;' in main_activity_text and 'primaryIconButton("play","Listen to ayah "+a.number' in main_activity_text and 'String action=current?(paused?"Resume":"Pause"):"Listen to";' in main_activity_text and 'new LinearLayout.LayoutParams(dp(this,52),dp(this,52));playSize.setMarginEnd' in main_activity_text, 'Per-ayah playback should use one stable icon-first primary control, consistent listening language and a full touch target instead of width-changing text'
    assert 'for(Map.Entry<String,FrameLayout> entry:readerPlayButtons.entrySet())' in main_activity_text and 'icon.setType(current&&!paused?"pause":"play");' in main_activity_text and 'icon.invalidate();' in main_activity_text, 'Reader playback state must update the original icon control without adding a second playback surface'
    assert 'List<FrameLayout> recitationPlayButtons=new ArrayList<>()' in main_activity_text and 'List<FrameLayout> playButtons' in main_activity_text and 'FrameLayout play=playButtons.get(i);' in main_activity_text and 'setReaderOfflineBadge(play,true);' in main_activity_text and '!(play instanceof LinearLayout)' not in main_activity_text and 'refreshReaderPlaybackUi();' in main_activity_text, 'Async offline-recitation discovery must stay type-safe after icon-first controls and update the compact saved-offline badge'
    assert 'if(activeDialog==dialog){activeDialog=null;if(tab==1&&reading&&!isFinishing()&&!isDestroyed())show();}' in main_activity_text, 'Closing recitation controls from the reader must refresh reciter, download and playback affordances'
    assert 'int[] repeatOptions={1,3,5};' in main_activity_text and 'repeatSize.setMarginStart(dp(this,6))' in main_activity_text, 'Repeat choices must share narrow-screen width instead of crowding each other'
    assert 'dialog.show();Glass.revealSheet(outer);' in main_activity_text and 'static <T extends View> T revealSheet(T view)' in glass_text and 'setTranslationY(dp(view.getContext(),14))' in glass_text and 'setDuration(180L)' in glass_text, 'Bottom sheets should use a restrained bottom-origin reduced-motion-aware entrance motion'
    assert 'translated.setLayoutDirection(translationRtl?View.LAYOUT_DIRECTION_RTL:View.LAYOUT_DIRECTION_LTR);translated.setGravity(Gravity.START)' in main_activity_text, 'Translation alignment must follow the translation language instead of the phone locale'
    assert 'private boolean step(int delta)' in recitation_service_text and 'if(surah<114){surah++;ayah=1;return true;}' in recitation_service_text and 'if(surah>1){surah--;ayah=app.content.surah(surah).count;return true;}' in recitation_service_text, 'Manual recitation transport must cross Surah boundaries in both directions'
    assert 'ayah==app.content.surah(surah).count' in recitation_service_text and 'continuous&&!last?After.ADVANCE:After.STOP' in listening_mode_text, 'Continuous recitation must keep the existing end-of-this-Surah contract'
    assert 'primaryActionChip("book","Continue reading"' in main_activity_text, 'Today resume CTA must describe continuation instead of sounding like a fresh open'
    assert 'settingsRow("search","Search Hadith",()->{searchScope=UnifiedQuery.HADITH;searchScreen();})' in main_activity_text and 'android.R.drawable.ic_menu_search' not in main_activity_text, 'Hadith search must use the same custom icon grammar as the rest of Aaris'
    assert 'settingsRow("text","Translation",this::translationSettings)' in main_activity_text, 'Translation settings must use the text/reading icon instead of the copy glyph'
    assert 'iconButton("settings","Settings",this::settings)' in main_activity_text, 'Top-level settings accessibility text must describe the destination generically'
    activity_layout = main_activity_text.split('    @Override public void onCreate(Bundle state) {', 1)[1].split('});setContentView(root);', 1)[0]
    assert 'layout.setPadding(left,top,right,bottom);overlay.setPadding(left,top,right,bottom)' in activity_layout and 'root.setPadding(' not in activity_layout and 'view.setPadding(' not in activity_layout, 'Keep the Activity backdrop edge-to-edge and apply safe insets to its content'
    activity_result_start = main_activity_text.index('    @Override protected void onActivityResult')
    activity_result_end = main_activity_text.index('\n    @Override public void onBackPressed', activity_result_start)
    activity_result = main_activity_text[activity_result_start:activity_result_end]
    assert 'final AtomicBoolean exportPrepareBusy=new AtomicBoolean(false);' in quran_app_text, 'Export preparation must remain globally reserved across Activity recreation'
    assert 'final AtomicBoolean exportWriteBusy=new AtomicBoolean(false);' in quran_app_text, 'Destination writes need application-scoped busy state so Activity recreation cannot unlock a concurrent export'
    assert 'static final class PreparedExportResult' in quran_app_text and 'PreparedExportResult takePreparedExportResult()' in quran_app_text, 'Prepared export handoff must live in application-scoped state'
    assert 'preparedExportListener=this::deliverPreparedExportResult;app.preparedExportChanged=preparedExportListener' in main_activity_text, 'The current Activity must attach to prepared export results'
    assert 'resumed=true;deliverResearchPdfResult();deliverPreparedExportResult();' in main_activity_text, 'Prepared exports must be claimed only after the recreated Activity resumes'
    assert 'app.preparedExportChanged==preparedExportListener' in main_activity_text, 'Destroyed Activities must detach from prepared export delivery without discarding the pending result'
    assert 'QuranApp.PreparedExportResult result=app.takePreparedExportResult();' in main_activity_text, 'The resumed Activity must atomically claim one prepared export'
    assert 'app.publishPreparedExport(token,name,type)' in main_activity_text and 'app.publishPreparedExportFailure(' in main_activity_text, 'Export preparation must publish success and failure through lifecycle-safe application state'
    assert 'static final class RestoreImportResult' in quran_app_text and 'synchronized RestoreImportResult peekRestoreImportResult()' in quran_app_text, 'Validated backup imports must remain application-scoped until the user decides'
    assert 'clearRestoreImportResult(RestoreImportResult expected)' in quran_app_text, 'Restore confirmation must clear only the exact pending import it displayed'
    assert 'restoreImportListener=this::deliverRestoreImportResult;app.restoreImportChanged=restoreImportListener' in main_activity_text, 'The current Activity must attach to pending restore-import results'
    assert 'deliverPreparedExportResult();deliverRestoreImportResult();' in main_activity_text, 'Pending restore confirmation must be re-delivered after Activity recreation'
    assert 'app.restoreImportChanged==restoreImportListener' in main_activity_text, 'Destroyed Activities must detach restore-import delivery without clearing the pending backup'
    assert 'preparingExport' not in main_activity_text, 'Do not regress export preparation to Activity-local busy state'
    assert 'ui.post(()->{if(!isDestroyed())saveFile(' not in main_activity_text, 'Prepared export completion must not depend on the old Activity handler'
    assert 'EvidenceExporter.build(appContext,content,selection,query,traces)' in main_activity_text, 'Evidence export preparation must not retain the old Activity as its Context'
    assert 'app.exportWriteBusy.set(true);app.notifyOperationChanged();app.io.execute' in activity_result, 'Export must stay visibly busy while the staged file is copied to the chosen destination'
    assert 'finally{discardExport(token);app.exportWriteBusy.set(false);app.notifyOperationChanged();}' in activity_result, 'Destination-write busy state must clear only after the staged token has been consumed or discarded'
    assert 'ui.post(()->toast("File saved"))' not in activity_result, 'Do not report export completion from the old pre-lifecycle completion path'
    assert 'app.publishRestoreImport(backup,count)' in activity_result and 'app.publishRestoreImportFailure(' in activity_result, 'Backup validation success and failure must publish through lifecycle-safe application state'
    assert 'app.getContentResolver().openInputStream(uri)' in activity_result and 'app.learning.validateBackup(backup,app.content)' in activity_result, 'Backup parsing must not retain the Activity while validation runs'
    assert 'MAX_FUTURE_EVENT_SKEW=5*Recall.MINUTE' in learning_store_text and 'if(lastEventTime>now+MAX_FUTURE_EVENT_SKEW)lastEventTime=now;' in learning_store_text, 'Learning event creation must recover from an imported or legacy clock that is implausibly far in the future'
    assert 'String order="event".equals(table)?" ORDER BY seq":"";' in learning_store_text and '"SELECT * FROM "+table+order' in learning_store_text, 'Learning backups must serialize event rows in stable ledger sequence order'
    assert 'MAX_FUTURE_EVENT_SKEW=5*Recall.MINUTE' in backup_validator_text and 'timestamp(row,"at")>now+MAX_FUTURE_EVENT_SKEW' in backup_validator_text, 'Backup validation must reject learning events that would poison the local scheduler clock'
    assert 'pendingRestore' not in main_activity_text, 'Do not keep validated backup payloads in Activity-local state where rotation can discard them'
    assert 'ui.post(()->{if(isDestroyed())return;pendingRestore=backup' not in activity_result, 'Restore preparation must not depend on the Activity that launched validation'
    assert 'pendingExport!=null||app.exportWriteBusy.get()||!app.exportPrepareBusy.compareAndSet(false,true)' in main_activity_text, 'A new export must be blocked by local picker state, destination writes, or an in-flight prepared handoff'
    assert 'exportBusy=app.exportPrepareBusy.get()||app.exportWriteBusy.get()' in main_activity_text, 'Existing operation UI must reflect both export preparation and destination writing'
    assert main_activity_text.count('Preparing or saving export on your phone…') >= 2, 'Operation status must describe both export preparation and destination writes'
    assert 'WindowInsetsController controller=window.getInsetsController();' in main_activity_text and 'applyWindowBars(getWindow());' in main_activity_text and 'controller.setSystemBarsAppearance(lightBars?light:0,light);' in main_activity_text, 'API 30+ system-bar icon contrast must use WindowInsetsController instead of deprecated visibility flags'
    assert 'if(Build.VERSION.SDK_INT<35){window.setStatusBarColor(appearance.background);window.setNavigationBarColor(appearance.background);}' in main_activity_text, 'Android 15 edge-to-edge must not depend on disabled system-bar color setters'
    assert 'entry.setContentDescription(title+", "+recordCount+(arabicName==null?"":", "+arabicName));' in main_activity_text and 'hadithCatalogRow(bookLabel,book.nameAr,book.count' in main_activity_text, 'Hadith book rows must expose the name and count to TalkBack'
    assert 'row.setContentDescription(word.arabic+". "+gloss+(remembered?". Remembered":". Add to memory"))' in main_activity_text and 'row.setContentDescription(word.arabic+". "+gloss+". Remembered")' in main_activity_text, 'Ambient memory rows must expose and refresh their semantic action state'
    assert 'row.setContentDescription(word.arabic+". "+meaning+". "+word.glossAttribution(language)+". Open word details")' in main_activity_text, 'Word-by-word detail rows must expose their meaning, attribution and TalkBack action label'
    assert 'private void updateHighContrast(boolean enabled)' in main_activity_text and 'contrast.setOnCheckedChangeListener((b,v)->updateHighContrast(v));' in main_activity_text, 'High-contrast setting must use the live surface refresh path'
    assert 'highContrast=enabled;learning.set("contrast",""+enabled);\n        show();settings();' in main_activity_text, 'High-contrast changes must rebuild both the underlying screen and the open settings sheet immediately'
    assert 'state.putStringArrayList("hadith_evidence",new ArrayList<>(selectedHadith))' in main_activity_text, 'Selected Hadith evidence must survive Activity recreation'
    assert 'ArrayList<String> hadithIds=state.getStringArrayList("hadith_evidence")' in main_activity_text, 'Recreated search must restore selected Hadith evidence before results render'
    assert 'boolean sameHadithQuery=nextQuery.equals(hadithQuery);' in main_activity_text and 'if(!sameHadithQuery)selectedHadith.clear();' in main_activity_text, 'Same-query Hadith refreshes must preserve user selection while genuinely new queries clear stale IDs'
    assert 'selectedHadith.size()>=ResearchExport.MAX_RECORDS' in main_activity_text and 'Select up to "+ResearchExport.MAX_RECORDS+" Hadith records per PDF' in main_activity_text, 'Hadith selection UI must enforce the same export cap before the user reaches PDF generation'
    assert 'hadithBrowseWorker=worker("hadith-browse")' in quran_app_text, 'Missing dedicated Hadith browse worker'
    assert 'recitationStatusWorker=worker("recitation-status")' in quran_app_text, 'Recitation download status scans need a dedicated background worker'
    def java_method(name, return_type='void', marker=None):
        marker = marker or f'    private {return_type} {name}('
        start = main_activity_text.index(marker)
        indent = marker[:len(marker) - len(marker.lstrip())]
        end = main_activity_text.find(f'\n{indent}private ', start + len(marker))
        return main_activity_text[start:] if end < 0 else main_activity_text[start:end]
    library_rows = java_method('appendLibrarySurahs')
    assert 'arSize.setMarginEnd(dp(this,8))' in library_rows and 'Glass.Icon next=new Glass.Icon(this,"next")' in library_rows and 'row.addView(next,' in library_rows and 'row.setTooltipText("Open "+s.name)' in library_rows, 'Quran library rows need a clear icon-first open affordance without text Next buttons'
    restore_import_delivery = java_method('deliverRestoreImportResult')
    assert 'QuranApp.RestoreImportResult result=app.peekRestoreImportResult();' in restore_import_delivery, 'Restore confirmation must read the retained validated backup instead of Activity-local state'
    assert 'restorePrompt=prompt' in restore_import_delivery and 'app.clearRestoreImportResult(result)' in restore_import_delivery, 'Restore confirmation must survive recreation and clear only on a real user decision'
    research_pdf_delivery = java_method('deliverResearchPdfResult')
    research_pdf_share = java_method('shareResearch', marker='    private void shareResearch(boolean hadith,List<HadithStore.Hit> resolvedHadithHits,')
    assert 'static final class ResearchPdfResult' in quran_app_text and 'synchronized ResearchPdfResult takeResearchPdfResult()' in quran_app_text, 'Research PDF completion must survive Activity recreation in application-scoped state'
    assert 'researchPdfListener=this::deliverResearchPdfResult;app.researchPdfChanged=researchPdfListener' in main_activity_text, 'The current Activity must attach to pending research PDF results'
    assert 'resumed=true;deliverResearchPdfResult();' in main_activity_text, 'Pending research PDFs must be delivered after recreation when the Activity is resumed'
    assert 'app.researchPdfChanged==researchPdfListener' in main_activity_text, 'Destroyed Activities must detach the research PDF listener without clearing pending results'
    assert 'application.publishResearchPdf(uri,researchPrompt);' in research_pdf_share and 'application.publishResearchPdfFailure(' in research_pdf_share, 'Research PDF success and failure must publish through lifecycle-safe application state'
    assert 'ResearchPdfUi' not in main_activity_text, 'Do not regress to an Activity-bound research PDF callback that drops results on recreation'
    assert 'QuranApp.ResearchPdfResult result=app.takeResearchPdfResult();' in research_pdf_delivery and 'Intent.ACTION_SEND' in research_pdf_delivery, 'The resumed Activity must atomically claim and share one pending PDF result'
    assert 'ResearchFiles.discard(getApplicationContext(),result.uri)' in research_pdf_delivery, 'If no receiving app exists, the claimed PDF cache file must be discarded'
    today_method = java_method('today')
    assert 'final Ayah resumeTarget=resume;' in today_method and 'audioControls(resumeTarget)' in today_method, 'Today recitation controls must target the exact ayah shown in Where You Left Off'
    assert 'audioControls(content.ayah("Q:"+readerSurah+":"+readerStart))' not in today_method, 'Today recitation controls must not regress to the canonical 8-ayah page start'
    for method in ('hadithCollection', 'hadithBook'):
        assert 'hadithBrowseWorker.submit' in java_method(method), f'{method} must load Hadith data off the UI thread'
    assert 'hadithRecord(id,bookId,chapterId,back,"",false);' in java_method('hadithRecord') and 'new HadithRecordReader(store,bookId,chapterId,back).load(id,highlightQuery,highlightContiguous);' in main_activity_text, 'Hadith details must open through the scoped reader with highlight evidence owned by that request'
    hadith_reader_load = java_method('load', marker='        private void load(String id,String highlightQuery,boolean highlightContiguous){')
    assert 'load(id,"",false);' in java_method('load', marker='        private void load(String id){'), 'Neighbor navigation must not reuse a canceled record\'s highlight query'
    assert 'hadithBrowseWorker.submit' in hadith_reader_load and 'store.neighbors(record,bookId,chapterId)' in hadith_reader_load, 'Hadith reader must load source data and neighbors off the UI thread'
    assert 'liveHadithBrowse(generation,page)' in hadith_reader_load, 'Hadith reader must ignore stale loads'
    hadith_collection = java_method('hadithCollection')
    hadith_book = java_method('hadithBook')
    hadith_records_page = java_method('hadithRecordsPage', marker='    private void hadithRecordsPage(String title,String collectionId,String bookId,String chapterId,int offset,Runnable back,int scrollY){')
    assert 'hadithBrowseWorker.submit' in hadith_records_page, 'Paged Hadith lists must load off the UI thread'
    hadith_records_render = java_method('renderHadithRecordsPage')
    assert 'store.records(collectionId,null,null,51,0)' in hadith_collection, 'Collection fallback must fetch one lookahead Hadith record'
    assert 'store.records(collectionId,book.id,null,51,0)' in hadith_book, 'Book fallback must fetch one lookahead Hadith record'
    assert 'store.records(collectionId,bookId,chapterId,51,offset)' in hadith_records_page, 'Hadith record pages must fetch one lookahead row'
    assert 'boolean hasNext=records.size()>size;' in hadith_records_render, 'Hadith pager must derive Next from a real lookahead row'
    assert 'records.subList(0,visibleCount)' in hadith_records_render, 'Hadith pager must not render the lookahead row'
    assert 'screen.setFooter(nav)' in hadith_records_render and 'screen.addView(footerArea' in main_activity_text, 'Hadith page controls must sit outside the scrolling list'
    assert 'previous.setEnabled(hasPrevious)' in hadith_records_render and 'next.setEnabled(hasNext)' in hadith_records_render, 'Hadith page controls must stop at the collection boundaries'
    assert 'records.size()==size' not in hadith_records_render, 'A full final Hadith page must not expose a false Next action'
    hadith_search_page = java_method('loadHadithSearch')
    hadith_search_batch = java_method('appendHadithBatch')
    assert 'setSearchBusy(true);status.setText("Loading more Hadith matches…");' in hadith_search_page, 'Hadith search pagination must show immediate progress instead of silently removing the load-more control'
    assert 'pendingSearchJobs++;' in hadith_search_page and 'finishSearch(signal)' in hadith_search_page, 'Hadith search pagination progress must remain tied to the real background search lifecycle'
    assert 'more.setEnabled(false);more.setText("Loading 50 more Hadith matches…");' in hadith_search_page, 'Hadith pagination must keep the existing load-more control visible while loading'
    assert 'more.getParent() instanceof ViewGroup' in hadith_search_page and 'removeView(more)' in hadith_search_page, 'Hadith pagination should remove the old load-more control only after the next page succeeds'
    assert 'more.setEnabled(true);more.setText("Show 50 more Hadith matches");' in hadith_search_page and 'Retry below.' in hadith_search_page, 'Hadith pagination failures must restore the same retry control'
    assert 'catch(CancellationException|OperationCanceledException ignored){ui.post' in hadith_search_page and 'searchGeneration.get()==generation&&more!=null&&more.isAttachedToWindow()' in hadith_search_page, 'Timed-out Hadith pagination must restore retry unless the search generation has actually changed'
    assert 'list.removeView(more)' not in hadith_search_batch and 'loadHadithSearch(q,response.nextOffset,generation,list,status,more)' in hadith_search_batch, 'Hadith load-more taps must not destroy their only retry affordance before success'
    quran_search_page = java_method('loadQuranResults')
    quran_search_batch = java_method('appendQuranBatch')
    assert 'more.setEnabled(false);more.setText("Loading 50 more Quran matches…");' in quran_search_page, 'Quran pagination must keep the existing load-more control visible while loading'
    assert 'more.getParent() instanceof ViewGroup' in quran_search_page and 'removeView(more)' in quran_search_page, 'Quran pagination should remove the old load-more control only after the next page succeeds'
    assert 'more.setEnabled(true);more.setText("Show 50 more matches");' in quran_search_page and 'Retry below.' in quran_search_page, 'Quran pagination failures must restore the same retry control'
    assert 'catch(CancellationException ignored){ui.post' in quran_search_page and 'searchGeneration.get()==generation&&more!=null&&more.isAttachedToWindow()' in quran_search_page, 'Cancelled Quran pagination must restore retry only while the same search is still active'
    assert 'list.removeView(more)' not in quran_search_batch and 'loadQuranResults(list,response,end,status,generation,more)' in quran_search_batch, 'Quran load-more taps must not destroy their only retry affordance before success'
    recitation_status = java_method('fillRecitationSurahDownloads')
    recitation_rows = java_method('appendRecitationSurahDownloads')
    recitation_controls = java_method('audioControls')
    reader_recitation_verify = java_method('verifyReaderRecitationState')
    current_recitation_verify = java_method('verifyCurrentRecitationState')
    reader_method = java_method('reader')
    assert 'int markedCompleteState(String reciter,int surah,int ayahs)' in recitation_downloads_text, 'Render hot paths need a non-blocking recitation completion tri-state'
    assert 'verifiedCompletions.contains(key)' in recitation_downloads_text and 'missingCompletions.contains(key)||invalidCompletions.contains(key)?0:-1' in recitation_downloads_text, 'Recitation tri-state must expose complete only after strong whole-Surah verification and remain filesystem-free on render hot paths'
    assert 'markedComplete(' not in reader_method, 'Quran reader rendering must not parse recitation completion markers on the Android UI thread'
    assert 'markedCompleteState(' in reader_method and 'verifyReaderRecitationState(' in reader_method, 'Quran reader must render from cached recitation state and verify unknown state asynchronously'
    assert 'recitationStatusWorker.execute' in reader_recitation_verify and 'downloads.ready(' in reader_recitation_verify, 'Reader recitation verification must strongly verify the visible Surah on the dedicated background status worker'
    assert 'pageId.equals(renderedPage)' in reader_recitation_verify and 'play.isAttachedToWindow()' in reader_recitation_verify, 'Async reader recitation status must reject stale or detached UI'
    assert 'markedComplete(' not in recitation_controls, 'Opening or tapping recitation controls must not parse completion markers on the Android UI thread'
    assert 'markedCompleteState(' in recitation_controls and 'verifyCurrentRecitationState(' in recitation_controls, 'Recitation controls must use cached state with asynchronous verification for unknown status'
    assert 'String savedReciter=preferences.getString("reciter",RecitationDownloads.IDS[0]);' in recitation_controls and 'String voice=RecitationDownloads.valid(savedReciter);' in recitation_controls, 'Recitation controls must normalize stale saved reciter ids before rendering or verification'
    assert 'if(!voice.equals(savedReciter))preferences.edit().putString("reciter",voice).apply();' in recitation_controls, 'Recovered reciter selection must be persisted so async status checks use the same canonical id'
    assert 'recitationStatusWorker.execute' in current_recitation_verify and 'downloads.ready(' in current_recitation_verify, 'Current-Surah recitation status verification must strongly verify every saved ayah off the Android UI thread'
    assert 'dialog.isShowing()' in current_recitation_verify and 'status.isAttachedToWindow()' in current_recitation_verify, 'Recitation sheet status results must be lifecycle-safe'
    assert 'private volatile int recitationListGeneration;' in main_activity_text, 'Recitation status generation must be visible across UI and background threads'
    assert 'recitationListGeneration++' in recitation_controls and 'setOnDismissListener' in recitation_controls, 'Closing recitation controls must invalidate any stale background status scan'
    assert 'recitationStatusWorker.execute' in recitation_status, 'Recitation Surah status discovery must run off the Android UI thread'
    assert 'markedComplete(' in recitation_status and 'ready(' not in recitation_status, 'Bulk 114-Surah inventory discovery must stay marker-based and avoid hashing the whole recitation library'
    assert 'markedComplete(' not in recitation_rows, 'Rendering the 114-Surah download list must not perform filesystem status reads on the UI thread'
    assert '!list.isAttachedToWindow()' in recitation_rows, 'Detached recitation sheets must stop incremental row rendering'
    play_start = main_activity_text.index('    private void playAyah(Ayah a){')
    play_end = main_activity_text.index('\n    private void audioControls', play_start)
    play_flow = main_activity_text[play_start:play_end]
    assert 'commandRecitation(RecitationService.PLAY,a.surah,a.number)' in play_flow, 'Ayah Play must use the selected reciter'
    assert all(token not in play_flow for token in ('app.wordAudio','app.audio','audioStatusWorker','content.words(','ayahReady(')), 'Play must not depend on pronunciation packs or run cache verification on the UI thread'
    assert 'playSequence' not in word_audio_player_text and 'playGroup(Collections.singletonList(word))' in word_audio_player_text, 'A word tap must own only one pronunciation'
    assert 'app.audio.playGroup(selection.words)' in java_method('linkedWordDetails'), 'Only a requested group should queue linked pronunciations'
    assert 'app.recitationWorker.submit' in recitation_service_text and 'app.recitationDownloads.obtain(voice,record)' in recitation_service_text, 'Recitation checks and downloads run on the service worker'
    assert 'ayahReady(reciter,a,QuranReference.ayahCount(a.surah))' in recitation_downloads_text, 'Verify the selected reciter before reusing a saved MP3'
    assert 'private static boolean verifiedAudioFile(File audio,File digest,long expectedLength)' in recitation_downloads_text, 'Whole-ayah cache reuse needs one strong digest verifier for completed and paused recitations'
    assert 'expected.matches("[a-f0-9]{64}")&&expected.equals(ContentStore.hash(audio))' in recitation_downloads_text, 'Saved recitation reuse must verify the actual MP3 bytes, not only file length'
    ayah_ready_start = recitation_downloads_text.index('    boolean ayahReady(')
    ayah_ready_end = recitation_downloads_text.index('\n    /** Strong whole-Surah verification.', ayah_ready_start)
    ayah_ready = recitation_downloads_text[ayah_ready_start:ayah_ready_end]
    assert 'verifiedAudioFile(audio,digest,expectedLength)' in ayah_ready, 'Completed Surah playback selection must reject same-length corrupted ayah audio'
    strong_ready_start = recitation_downloads_text.index('    boolean ready(')
    strong_ready_end = recitation_downloads_text.index('\n    private static final class ResumeState', strong_ready_start)
    strong_ready = recitation_downloads_text[strong_ready_start:strong_ready_end]
    assert 'verifiedAudioFile(audio,digest,lengths[i])' in strong_ready, 'Whole-Surah completion verification must bind every cached MP3 to its SHA-256 sidecar'
    assert 'verifiedCompletions.add(key)' in strong_ready and 'invalidCompletions.add(key)' in strong_ready, 'Strong verification must be the only source of cached whole-Surah complete/invalid state'
    assert 'return !invalidCompletions.contains(key)&&completionLengths(reciter,surah,ayahs)!=null;' in recitation_downloads_text, 'Bulk inventory may trust only the app completion marker and must honor any corruption already detected this process'
    assert 'verifiedCompletions.add(key)' not in ayah_ready and 'invalidCompletions.add(key)' in ayah_ready, 'Verifying one ayah must never promote the entire Surah and a failed ayah digest must invalidate its Surah status'
    assert 'commandGeneration!=app.recitationPlaybackGeneration()' in recitation_service_text and 'if(!ownsPlayback(token))return;' in recitation_service_text, 'Stop and Mic must cancel stale reciter commands and decoder callbacks'
    assert 'markedCompleteState(reciter,readerSurah,' in main_activity_text and 'if(saved!=Boolean.TRUE.equals(button.getTag()))setReaderOfflineBadge(button,saved);' in main_activity_text, 'A stale offline badge must clear during playback refresh'
    assert 'repeatRemaining' not in recitation_service_text and 'boolean continuous=true' not in recitation_service_text, 'Active recitation must not cache repeat/continue settings for the whole playback session'
    assert 'resetRepeat();play();' in recitation_service_text, 'A fresh Play command must start a fresh repeat cycle'
    assert 'private int generation,mediaCommandGeneration;' in recitation_service_text, 'Media-session readiness handoff needs an independent command generation'
    assert 'public void onPlay(){runMediaWhenReady(()->{app.prepareExplicitRecitationPlayback();resume();});}' in recitation_service_text, 'Media-session Play must wait for app content readiness and claim audio ownership before resuming'
    assert 'public void onSkipToNext(){runMediaWhenReady(()->move(1));}' in recitation_service_text and 'public void onSkipToPrevious(){runMediaWhenReady(()->move(-1));}' in recitation_service_text, 'Media-session navigation must not be dropped during cold-start content loading'
    assert 'final int token=++mediaCommandGeneration;' in recitation_service_text and 'destroyed||token!=mediaCommandGeneration' in recitation_service_text, 'A superseded MediaSession command must not replay after content initialization'
    recitation_start = recitation_service_text[recitation_service_text.index('    @Override public int onStartCommand('):recitation_service_text.index('\n    private void runMediaWhenReady(')]
    assert 'final int commandToken=++mediaCommandGeneration;' in recitation_start, 'Every Service intent must supersede older readiness callbacks'
    assert 'destroyed||commandToken!=mediaCommandGeneration' in recitation_start, 'A stale Service PLAY/PAUSE/NEXT/PREVIOUS callback must not execute after a newer cold-start command'
    assert 'AudioManager.ACTION_AUDIO_BECOMING_NOISY' in recitation_service_text, 'Recitation must pause when headphones or another private audio route disconnects'
    assert 'registerReceiver(noisy,noisyFilter,Context.RECEIVER_NOT_EXPORTED)' in recitation_service_text, 'Audio-route receiver must stay private on modern Android'
    assert 'if(noisyReceiverRegistered){unregisterReceiver(noisy);noisyReceiverRegistered=false;}' in recitation_service_text, 'Recitation must release its noisy-route receiver with the Service lifecycle'
    assert 'mode.completed(phase,repeatCompleted,repeatPreference(),continuousPreference(),' in recitation_service_text, 'Read the current playback settings at completion'
    assert 'case REPEAT:repeatCompleted++;phase=mode.first();play();' in recitation_service_text and 'if(repeatsDone+1<repeat)return After.REPEAT;' in listening_mode_text, 'Each repeat must begin with the first selected phase'
    assert listening_mode_text.index('if(this==BOTH&&phase==Phase.ARABIC)return After.TRANSLATE;') < listening_mode_text.index('if(repeatsDone+1<repeat)'), 'Complete the Urdu translation before considering repeat or advance'
    # Both descriptor bounds must come from the same captured record, even if a
    # newer command changes the service's mutable ayah while the worker runs.
    for token in ('case TRANSLATE:phase=ListeningMode.Phase.TRANSLATION;play(true);',
                  'translation?app.recitationDownloads.obtainUrdu(record.surah):null',
                  'long start=translation?track.start(record.number):RecitationDownloads.recitationStart(voice,record,file);',
                  'long length=translation?track.length(record.number,continuous):file.length()-start;',
                  'offlineClip(voice,translation,record)',
                  'prepare(token,bundled,null,0,0,null)',
                  'if(bundled!=null)bundled.bind(next);',
                  'prepare(token,null,file,start,length,continuous?track:null)',
                  'next.setDataSource(stream.getFD(),start,length);'):
        assert token in recitation_service_text, 'Use the bounded translation for the same ayah: '+token
    assert 'return this==TRANSLATION&&repeat==1&&continuous;' in listening_mode_text and 'continuousTrack.ayahAt(firstInStream,player.getCurrentPosition())' in recitation_service_text, 'Continuous Urdu playback must follow the actual media clock'
    assert 'case ADVANCE:ayah++;resetRepeat();play(true);' in recitation_service_text and 'if(continuousTrack!=null){stopRecitation();return;}' in recitation_service_text, 'Advance by one ayah with the prefetched clip or stop at the end of the Urdu stream'
    audio_controls = java_method('audioControls')
    assert 'if(id.equals(voice))return;' in audio_controls, 'Tapping the already-selected reciter must not restart active playback'
    restart_listening = java_method('restartListeningMode')
    assert 'if(app.recitationActive&&!app.recitationPaused)' in restart_listening and 'commandRecitation(RecitationService.RESTART_CURRENT,app.recitationSurah,app.recitationAyah);' in restart_listening, 'Live switches must keep the playing ayah and respect pause'
    restart = recitation_start.split('if(RESTART_CURRENT.equals(action)){', 1)[1].split('}else if(PLAY.equals(action))', 1)[0]
    assert 'if(stopped||paused||!app.recitationActive)return;' in restart
    assert restart.index('syncContinuousPosition();') < restart.index('selectAudio();resetRepeat();play();'), 'Read the audible ayah before changing mode'
    assert 'if(listening!=ListeningMode.TRANSLATION)restartListeningMode();' in audio_controls and 'restartListeningMode();' in java_method('listeningChoices'), 'Apply live changes to the active audio phases'
    assert 'String selected=listening.downloadKey(voice);' in audio_controls and 'listeningChoices(page,a,preferences,listening);' in audio_controls, 'The Play sheet and download list must share the selected mode'
    recitation_command = main_activity_text.split('private void commandRecitation(', 1)[1].split('private void prepareDeviceVoice(', 1)[0]
    assert 'if(voiceEnabled())stopVoice(false);' in recitation_command and 'RecitationService.command(this,action,surah,ayah);' in recitation_command, 'Explicit reciter transport must hand microphone ownership back before sending the requested command'
    assert 'Switching voice or mode restarts the current ayah' in audio_controls, 'Reciter UI must explain the live-switch behavior instead of silently showing stale playback'
    assert 'recitationControlsStop=iconButton("stop","Stop recitation"' in audio_controls and 'button("Stop playback"' not in audio_controls, 'Recitation transport must use the compact native stop control instead of a redundant text button'
    recitation_controls_ui = java_method('refreshRecitationControlsUi')
    assert 'refreshRecitationControlsUi();' in java_method('refreshRecitation') and 'recitationControlsDialog=dialog;' in audio_controls and 'recitationControlsTransport=transport;' in audio_controls, 'Open recitation controls must consume the same live playback state notifications as the reader and mini-player'
    assert 'boolean canPrevious=surah>1||ayah>1,canNext=surah<114||ayah<content.surah(surah).count;' in recitation_controls_ui, 'Recitation sheet transport must model Quran boundaries from the live playing ayah'
    assert 'recitationControlsPrevious.setEnabled(canPrevious);recitationControlsPrevious.setAlpha(canPrevious?1f:.42f);' in recitation_controls_ui and 'recitationControlsNext.setEnabled(canNext);recitationControlsNext.setAlpha(canNext?1f:.42f);' in recitation_controls_ui, 'Recitation sheet boundary controls must live-update instead of remaining tappable no-ops'
    assert 'icon.setType(paused?"play":"pause")' in recitation_controls_ui and 'Glass.PlaybackState state=recitationState(active);' in recitation_controls_ui and 'status.setText(state.label+" · "+location)' in recitation_controls_ui, 'Recitation sheet must live-update pause/resume state and the current ayah'
    assert audio_controls.index('page.addView(transport)') < audio_controls.index('Choose a reciter for Arabic.'), 'Active playback controls must be reachable before the reciter settings'
    assert 'page.addView(transport);refreshRecitationControlsUi();' in audio_controls, 'Recitation sheet must bind its original controls'
    recitation_dismiss = audio_controls.split('if(recitationControlsDialog==dialog){', 1)[1].split('}', 1)[0]
    for view in ('recitationControlsDialog', 'recitationControlsTransport', 'recitationControlsStatus', 'recitationControlsToggle', 'recitationControlsPrevious', 'recitationControlsNext', 'recitationControlsStop', 'recitationCurrentDownloadStatus', 'recitationCurrentDownloadButton', 'recitationSurahDownloadList', 'recitationDownloadStatus', 'recitationDownloadProgress', 'recitationPauseButton', 'wordAudioDownloadStatus', 'wordAudioDownloadProgress', 'wordAudioPauseButton'):
        assert view + '=null;' in recitation_dismiss, 'Recitation sheet must clear every bound view reference on dismiss: ' + view
    assert 'case "stop":c.drawRoundRect(6,6,18,18,1.5f,1.5f,p);break;' in glass_source, 'Stop transport must use the shared icon engine rather than a one-off view'
    move = recitation_service_text.split('private void move(int delta){', 1)[1].split('private void pause()', 1)[0]
    assert move.index('syncContinuousPosition();') < move.index('if(step(delta)){app.prepareExplicitRecitationPlayback();selectAudio();resetRepeat();play();}'), 'Manual navigation must step from the audible ayah and start a fresh repeat cycle'
    assert 'Intent home=new Intent(this,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP)' in recitation_service_text, 'Recitation notification must reuse the existing reader task instead of stacking another MainActivity'
    assert 'if(app!=null&&app.recitationActive)home.putExtra(OPEN_READER,true).putExtra(OPEN_SURAH,surah).putExtra(OPEN_AYAH,ayah);' in recitation_service_text, 'Active recitation notifications must carry the currently playing ayah without misrouting the initial preparing notification'
    assert 'PendingIntent.getActivity(this,10,home,PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE)' in recitation_service_text, 'Recitation notification must launch the lifecycle-safe reader intent'
    assert 'PendingIntent.getActivity(this,10,new Intent(this,MainActivity.class)' not in recitation_service_text, 'Do not regress to a duplicate-Activity recitation content intent'
    recitation_intent = java_method('openRecitationIntent', 'boolean')
    assert 'RecitationService.OPEN_READER' in recitation_intent and 'RecitationService.OPEN_SURAH' in recitation_intent and 'RecitationService.OPEN_AYAH' in recitation_intent, 'MainActivity must consume the exact recitation notification target'
    assert 'Dialog previous=activeDialog;activeDialog=null;if(previous!=null)previous.dismiss();' in recitation_intent and 'open(surah,ayah);return true;' in recitation_intent, 'Opening recitation from the notification must close stale sheets and reuse canonical reader navigation'
    cold_notification = re.search(r'if\(openRecitationIntent\(getIntent\(\)\)\)\s*(?:return;|\{[^{}]*return;\s*\})', main_activity_text)
    assert cold_notification and main_activity_text.index('content=app.content') < cold_notification.start(), 'Cold-start notification delivery must open the playing ayah after content initialization and return before ordinary startup navigation'
    assert 'if(openRecitationIntent(intent))return;' in main_activity_text, 'Warm notification delivery must immediately open the playing ayah'
    assert 'private void updateBookmarkButton(FrameLayout button,Glass.Icon icon,boolean saved)' in main_activity_text, 'Reader bookmark state needs one original-control update path'
    assert 'button.setContentDescription(action);button.setTooltipText(action);button.setSelected(saved);' in main_activity_text, 'Bookmark toggles must update accessibility state immediately'
    assert 'source.setMinimumHeight(dp(this,48));source.setFocusable(true);source.setContentDescription("Quran source · Tanzil Project · Uthmani 1.1 · Open source details");source.setTooltipText("Open source details");' in main_activity_text, 'Reader source action must keep a full touch target and explicit accessibility affordance'
    assert 'chip.setMinimumHeight(dp(this,48));' in main_activity_text and 'chip.setFocusable(true);chip.setClickable(true);' in main_activity_text, 'Compact recall actions must keep the Android 48dp minimum touch target and keyboard/TalkBack focusability'
    assert 'item.setMinimumHeight(dp(this,48));' in main_activity_text and 'item.setFocusable(true);item.setClickable(true);' in main_activity_text, 'Recitation download rows must keep the Android 48dp minimum touch target and keyboard/TalkBack focusability'
    assert 'icon.color=saved?Appearance.readable(appearance.accent,appearance.buttonSurface()):appearance.buttonInk();icon.invalidate();' in main_activity_text, 'Saved bookmark feedback must remain readable in the active appearance'
    assert 'FrameLayout bookmark=(FrameLayout)iconButton("bookmark","Save ayah",()->{});' in reader_method and 'updateBookmarkButton(bookmark,bookmarkIcon,pageBookmarks.contains(a.id));' in reader_method, 'Reader bookmark controls must bind their initial saved state'
    assert 'readerBookmarkButtons.put(a.id,bookmark);' in reader_method and 'boolean saved=learning.toggleBookmark(a.id);updateReaderBookmarkUi(a.id,saved);toast(saved?"Ayah saved":"Bookmark removed");' in reader_method, 'Reader bookmark toggles must repaint the live control without a full reader rebuild'
    assert 'boolean nowSaved=learning.toggleBookmark(a.id);updateReaderBookmarkUi(a.id,nowSaved);toast(nowSaved?"Bookmark saved":"Bookmark removed");if(dialog!=null)dialog.dismiss();' in main_activity_text, 'Bookmark changes from the ayah action sheet must stay synchronized with the visible reader control'
    assert 'bar.addView(iconButton("bookmark",pageBookmarks.contains(a.id)?' not in reader_method, 'Do not regress to a stale one-shot bookmark control'
    assert 'boolean hasPrevious=readerStart>1||readerSurah>1,hasNext=readerStart+8<=s.count||readerSurah<114;' in reader_method, 'Reader pager must model Quran boundaries explicitly'
    assert 'previous.setEnabled(hasPrevious)' in reader_method and 'next.setEnabled(hasNext)' in reader_method, 'Reader boundary controls must not remain tappable no-ops'
    assert 'iconButton("close","Exit focus reading"' in reader_method, 'Focus reading needs an always-visible explicit exit control in the fixed header'
    assert 'if(quietReader)bottom.setVisibility(View.GONE);' in reader_method and 'header.setVisibility(View.GONE)' not in reader_method, 'Focus reading must hide navigation without trapping the user away from its exit control'
    assert 'if(!quietReader){\n            page.addView(settingsRow("clock","Recall companion · Timer",this::ambientSettings))' in reader_method, 'Focus reading must remove recall/source utility clutter while keeping those actions in the normal reader'
    assert 'source.setOnClickListener(v->{v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);sources();});' in reader_method, 'Reader source affordance should provide the same restrained tactile confirmation as other controls'
    assert '"Start of Quran"' in reader_method and '"End of Quran"' in reader_method, 'Reader boundary controls need explicit user feedback'
    move_start = main_activity_text.index('    private boolean moveReaderPage(')
    move_end = main_activity_text.find('\n    private ', move_start + 1)
    move_reader = main_activity_text[move_start:] if move_end < 0 else main_activity_text[move_start:move_end]
    reader_open = java_method('open')
    reader_prefetch = java_method('prefetchReaderNeighbors')
    assert 'private static int readerPageStart(int ayah){return ((Math.max(1,ayah)-1)/8)*8+1;}' in main_activity_text, 'Reader needs one canonical 8-ayah page-grid calculation'
    assert 'int target=Math.max(1,Math.min(content.surah(readerSurah).count,ayah));readerStart=readerPageStart(target);' in reader_open, 'Opening a searched or saved ayah must land on the canonical reader page containing it'
    assert 'String pageId="Q:"+readerSurah+":"+readerStart,anchorId="Q:"+readerSurah+":"+target;' in reader_open, 'Reader target opening must keep page identity separate from the requested ayah anchor'
    assert 'new ReadingPosition(pageId,anchorId,0,0,target==readerStart)' in reader_open, 'Reader target opening must preserve the requested ayah while keeping canonical pagination'
    assert 'readerPageStart(content.surah(previous).count)' in move_reader, 'Previous across a Surah boundary must land on the canonical non-overlapping last page'
    assert 'readerPageStart(content.surah(prior).count)' in reader_prefetch, 'Reader prefetch must target the same previous-Surah page that navigation opens'
    assert 'Ayah anchor=content.ayah(readingPosition.anchorId);' in main_activity_text and 'readerStart=readerPageStart(anchor.number);' in main_activity_text, 'Legacy shifted saved reader pages must migrate from their real visible anchor onto the canonical page grid'
    assert 'new ReadingPosition(canonicalPage,readingPosition.anchorId,readingPosition.codePoint,readingPosition.lineOffsetDp,false)' in main_activity_text, 'Reader-page migration must preserve the saved Unicode anchor and viewport offset'
    assert 'readerSurah=Math.max(1,Math.min(114,readerSurah));' in main_activity_text and 'readerStart=readerPageStart(Math.max(1,Math.min(content.surah(readerSurah).count,readerStart)));' in main_activity_text, 'Reader fallback state without a viewport anchor must still be clamped onto the canonical page grid'
    assert 'lastReaderPageStart' not in main_activity_text and 'count-7' not in move_reader and 'count-7' not in reader_prefetch, 'Do not reintroduce alternate or overlapping reader page-boundary formulas'
    assert 'synchronized Map<String,Recall.State> states(Collection<String> targets)' in learning_store_text, 'Recall single-target flows need the existing targeted state projection'
    assert 'WHERE target IN (' in learning_store_text, 'Targeted Recall state projection must stay bounded to requested targets when the global cache is cold'
    assert 'if(cachedStates!=null){' in learning_store_text and 'Recall.replay(events(Collections.singleton(target))' in learning_store_text and 'cachedStates=Collections.unmodifiableMap(next);' in learning_store_text, 'Appending one learning event must refresh only that target when the global Recall projection cache is warm'
    assert 'surah>0?"Download stopped · Surah "+surah+": "+message:"Download stopped · "+message' in main_activity_text, 'Word-audio batch preflight failures must not display a fabricated Surah 0 coordinate'
    for method in ('enroll', 'review', 'reviewTransition'):
        recall_flow = java_method(method)
        assert 'learning.states()' not in recall_flow, f'{method} must not replay the complete learning history for one Recall target'
        assert 'learning.states(Collections.singleton(' in recall_flow, f'{method} must use the targeted Recall state lookup'
    assert 'metadata==null?store.translation' not in main_activity_text, 'Search cards must not query Hadith translation on the UI thread'
    assert 'metadata==null?store.grades' not in main_activity_text, 'Search cards must not query Hadith grades on the UI thread'
    assert 'hadith&&app.hadith.record(id)==null' not in main_activity_text, 'Saved Hadith shortcut validation must not query SQLite on the UI thread'
    assert 'Loading Arabic source evidence and grades' in main_activity_text and 'hadithBrowseWorker.submit' in research_pdf_share, 'Hadith comparison preview must load grades off the UI thread'
    assert permissions == {'android.permission.INTERNET', 'android.permission.RECORD_AUDIO', 'android.permission.SYSTEM_ALERT_WINDOW',
                           'android.permission.FOREGROUND_SERVICE',
                           'android.permission.FOREGROUND_SERVICE_SPECIAL_USE',
                           'android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK',
                           'android.permission.POST_NOTIFICATIONS'}
    service = application.find('service')
    assert service.get(android + 'name') == '.AmbientRecallService'
    assert service.get(android + 'exported') == 'false'
    assert service.get(android + 'foregroundServiceType') == 'specialUse'
    assert service.find('property').get(android + 'name') == 'android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE'
    media = next(s for s in application.findall('service') if s.get(android + 'name') == '.RecitationService')
    assert media.get(android + 'exported') == 'false' and media.get(android + 'foregroundServiceType') == 'mediaPlayback'
    provider = next(p for p in application.findall('provider') if p.get(android + 'name') == '.ResearchFiles')
    assert provider.get(android + 'exported') == 'false' and provider.get(android + 'grantUriPermissions') == 'true'
    assert provider.get(android + 'authorities') == '${applicationId}.research', 'Research PDF authority must follow the final applicationId for every build variant'
    sources = sorted((ROOT / 'core/src/main/java').rglob('*.java'))
    tests = sorted((ROOT / 'core/src/test/java').rglob('*.java'))
    with tempfile.TemporaryDirectory(prefix='aaris-check-') as scratch:
        # Always exercise the Hadith builder against a tiny synthetic fixture, even when the
        # real corpus is not installed. This catches schema/placeholder/search-column drift.
        fixture_source = Path(scratch) / 'hadith-source'
        (fixture_source / 'records').mkdir(parents=True)
        (fixture_source / 'LICENSES').mkdir()
        fixture_records = fixture_source / 'records' / 'fixture.jsonl'
        fixture_records.write_bytes((ROOT / 'source-vault/hadith/records.example.jsonl').read_bytes())
        fixture_permission = fixture_source / 'LICENSES' / 'PERMISSION.txt'
        fixture_permission.write_text('Engineering test fixture only; not a distributable Hadith corpus.\n')
        fixture_manifest = {
            'pack_id': 'hadith-builder-fixture',
            'content_version': '0',
            'source_name': 'Aaris synthetic fixture',
            'source_version': 'fixture-1',
            'redistribution_basis': 'Synthetic engineering fixture authored in this repository.',
            'language_coverage': ['ar'],
            'license_files': ['LICENSES/PERMISSION.txt'],
            'files': {
                'records/fixture.jsonl': hashlib.sha256(fixture_records.read_bytes()).hexdigest(),
                'LICENSES/PERMISSION.txt': hashlib.sha256(fixture_permission.read_bytes()).hexdigest(),
            },
        }
        (fixture_source / 'manifest.json').write_text(json.dumps(fixture_manifest, indent=2) + '\n')
        fixture_output = Path(scratch) / 'hadith-fixture' / 'hadith.sqlite'
        subprocess.run([
            sys.executable, str(ROOT / 'tools/build_hadith.py'),
            '--source', str(fixture_source), '--output', str(fixture_output)
        ], check=True, cwd=ROOT, stdout=subprocess.DEVNULL)
        fixture_generated = json.loads((fixture_output.parent / 'hadith-manifest.json').read_text())
        assert fixture_generated['schema_version'] == 3
        assert fixture_generated['arabic_only'] is True
        assert fixture_generated['language_coverage'] == ['ar']
        assert fixture_generated['records'] == 1
        fixture_db = sqlite3.connect(f'file:{fixture_output}?mode=ro', uri=True)
        assert fixture_db.execute('PRAGMA user_version').fetchone()[0] == 3
        columns = {row[1] for row in fixture_db.execute('PRAGMA table_info(hadith)')}
        assert {'search_ar', 'source_sha256', 'record_kind'} <= columns
        assert not {'english','urdu','bangla','narrator_en','isnad_en','matn_en','search_latin'} & columns
        assert fixture_db.execute('SELECT count(*) FROM hadith').fetchone()[0] == 1
        assert fixture_db.execute('SELECT count(*) FROM hadith_fts').fetchone()[0] == 1
        assert fixture_db.execute("SELECT count(*) FROM hadith_fts WHERE hadith_fts MATCH 'تجريبي'").fetchone()[0] == 1
        assert fixture_db.execute("SELECT count(*) FROM search_token WHERE token='تجريبي'").fetchone()[0] == 1
        assert fixture_db.execute('SELECT count(*) FROM grade_assertion').fetchone()[0] == 1
        fixture_tables={row[0] for row in fixture_db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        assert 'editorial_translation' not in fixture_tables and 'search_context' not in fixture_tables
        assert not fixture_db.execute('PRAGMA foreign_key_check').fetchall()
        fixture_db.close()

        classes = Path(scratch) / 'classes'
        classes.mkdir()
        subprocess.run([java, 'com.sun.tools.javac.Main', '--release', '17', '-encoding', 'UTF-8',
                        '-d', str(classes), *map(str, sources + tests)], check=True)
        subprocess.run([java, '-cp', str(classes), 'com.aaris.quran.core.CoreChecks'], check=True, cwd=ROOT)
        subprocess.run([sys.executable, str(ROOT / 'tools/check_hadith_search.py'), '--classes', str(classes)], check=True, cwd=ROOT)
        corpus = Path(scratch) / 'corpus.tsv'
        encode = lambda value: base64.b64encode(value.encode()).decode()
        # Match ContentStore's runtime search document order explicitly. Aggregate input order is
        # undefined without an aggregate ORDER BY and older Android SQLite versions cannot rely on
        # newer group_concat ordering syntax.
        word_hints, word_sounds = {}, {}
        for aid, en, hi, ur, translit in db.execute(
                'SELECT ayah_id,gloss_en,gloss_hi,gloss_ur,transliteration '
                'FROM word ORDER BY ayah_id,position,start_cp'):
            hints = word_hints.setdefault(aid, [])
            hints.extend(value for value in (en, hi, ur, translit) if value)
            if translit:
                word_sounds.setdefault(aid, []).append(translit)
        with corpus.open('w') as out:
            for aid, surah, number, ordinal, arabic in db.execute(
                    'SELECT id,surah,number,ordinal,arabic FROM ayah ORDER BY ordinal'):
                hints = ' '.join(word_hints.get(aid, []))
                translated = translations.get(aid, '')
                if translated:
                    hints = (hints + ' ' + translated).strip()
                sounds = ' '.join(word_sounds.get(aid, []))
                out.write(f'{surah}\t{number}\t{ordinal}\t{encode(arabic)}\t{encode(hints)}\t{encode(sounds)}\n')
        subprocess.run([java, '-Xmx256m', '-cp', str(classes), 'com.aaris.quran.core.CorpusChecks', str(corpus)], check=True, cwd=ROOT)
        generated = Path(scratch) / 'generated'
        generated.mkdir()
        if args.aapt2:
            resources = Path(scratch) / 'resources.zip'
            manifest_tree = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml')
            manifest_tree.getroot().set('package', 'com.aaris.quran')
            # check.py links the raw source manifest without Gradle's manifest merger, so mirror
            # applicationId placeholder expansion before asking aapt2 to validate the manifest.
            for node in manifest_tree.getroot().iter():
                authority = node.get(android + 'authorities')
                if authority:
                    node.set(android + 'authorities', authority.replace('${applicationId}', 'com.aaris.quran'))
            manifest_path = Path(scratch) / 'AndroidManifest.xml'
            ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
            manifest_tree.write(manifest_path, encoding='utf-8', xml_declaration=True)
            subprocess.run([str(args.aapt2), 'compile', '--dir', str(ROOT / 'app/src/main/res'), '-o', str(resources)], check=True)
            subprocess.run([str(args.aapt2), 'link', '--manifest', str(manifest_path), '-I', str(args.android_jar),
                            '--min-sdk-version', '26', '--target-sdk-version', '35',
                            '--java', str(generated), '-o', str(Path(scratch) / 'resources.ap_'), str(resources)], check=True)
            print('Android resource compile and manifest link: PASS (not an installable APK)')
        if args.android_jar:
            if not args.aapt2:
                raise SystemExit('--aapt2 is needed with --android-jar to generate actual resource IDs.')
            app = sorted((ROOT / 'app/src/main/java').rglob('*.java'))
            resources_java = sorted(generated.rglob('*.java'))
            subprocess.run([java, 'com.sun.tools.javac.Main', '--release', '17', '-encoding', 'UTF-8',
                            '-cp', str(args.android_jar), '-d', str(classes),
                            *map(str, sources + app + resources_java)], check=True)
            print('Android Java compile: PASS (API jar; not a device or APK test)')
    hadith_state = 'verified local Hadith pack' if hadith_pack.exists() else 'no Hadith pack bundled'
    print('Content hashes, 6,236 ayahs, 77,881 word ranges, startup manifest, exact isolated-word Surah audio boundary and '+hadith_state+': PASS')


if __name__ == '__main__':
    main()
