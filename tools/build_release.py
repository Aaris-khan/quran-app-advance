#!/usr/bin/env python3
"""Build this dependency-free native app with the official Android SDK, without Gradle downloads.

Produces a signed, non-debuggable release APK, never an AAB. Secrets stay outside the repository.
The conventional Gradle build remains supported; this bounded route refuses extra dependencies.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parents[1]
ANDROID = '{http://schemas.android.com/apk/res/android}'


def run(args, capture=False):
    return subprocess.run(list(map(str, args)), check=True, text=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def digest(path):
    result = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(65536), b''):
            result.update(chunk)
    return result.hexdigest()


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--android-jar', type=Path, required=True)
    p.add_argument('--build-tools', type=Path, required=True)
    p.add_argument('--keystore', type=Path, required=True)
    p.add_argument('--alias', required=True)
    p.add_argument('--password-file', type=Path, required=True,
                   help='File containing the keystore password')
    p.add_argument('--key-password-file', type=Path,
                   help='Optional file containing a different private-key password')
    p.add_argument('--output', type=Path, required=True)
    args = p.parse_args()
    java = Path(os.environ.get('JAVA_HOME', '/usr/lib/jvm/java-17-openjdk-amd64')) / 'bin/java'
    aapt = args.build_tools / 'aapt2'
    align = args.build_tools / 'zipalign'
    d8 = args.build_tools / 'lib/d8.jar'
    signer = args.build_tools / 'lib/apksigner.jar'
    required_files = [java, aapt, align, d8, signer, args.android_jar, args.keystore, args.password_file]
    if args.key_password_file is not None:
        required_files.append(args.key_password_file)
    for file in required_files:
        if not file.is_file():
            raise SystemExit(f'Required build input missing: {file.name}')
    if args.output.suffix != '.apk':
        raise SystemExit('Output must be an APK')
    if args.output.exists():
        raise SystemExit('Choose a new output path; an existing APK will not be overwritten')
    gradle = (ROOT / 'app/build.gradle').read_text()
    dependencies = re.search(r'dependencies\s*\{([^}]+)\}', gradle)
    if not dependencies or re.sub(r'\s+', '', dependencies[1]) != "implementationproject(':core')":
        raise SystemExit('Dependencies changed. Use Gradle or explicitly update this builder.')
    if list((ROOT / 'app/src').rglob('*.kt')) or list((ROOT / 'app/src/main').rglob('*.so')):
        raise SystemExit('Kotlin/native dependencies require the Gradle build')
    def setting(name, quoted=False):
        pattern = rf"\b{name}\s+'([^']+)'" if quoted else rf'\b{name}\s+(\d+)'
        found = re.search(pattern, gradle)
        if not found:
            raise SystemExit(f'Dynamic {name} requires the Gradle build')
        return found[1]
    app_id = setting('applicationId', True)
    version_name, version_code = setting('versionName', True), setting('versionCode')
    min_sdk, target_sdk = setting('minSdk'), setting('targetSdk')
    # Use the same content and generated Opus assets as Gradle.
    run(['python3', ROOT / 'tools/check_offline_contract.py'])
    run(['python3', ROOT / 'tools/build_content.py'])
    assets = ROOT / 'app/src/main/assets'
    content = json.loads((assets / 'content-manifest.json').read_text())
    if digest(assets / 'quran.sqlite') != content['sqlite_sha256']:
        raise SystemExit('Content pack differs from its manifest')

    # Reproduce Gradle's local-only Hadith selection. A verified explicit pack wins; otherwise
    # derive the bundled core-nine pack only from the checked-in, hash-locked vendored source.
    hadith_sqlite = assets / 'hadith.sqlite'
    hadith_manifest_path = assets / 'hadith-manifest.json'
    hadith_sqlite.unlink(missing_ok=True)
    hadith_manifest_path.unlink(missing_ok=True)
    explicit_hadith = ROOT / 'source-vault/hadith/active'
    vendored_hadith = ROOT / 'source-vault/hadith/open-hadith-data'
    generated_hadith = ROOT / 'build/generated/hadith-source'
    hadith_source = None
    if (explicit_hadith / 'manifest.json').is_file():
        hadith_source = explicit_hadith
    elif (vendored_hadith / 'SOURCE.json').is_file():
        run(['python3', ROOT / 'tools/prepare_open_hadith_data.py',
             '--source', vendored_hadith, '--output', generated_hadith])
        hadith_source = generated_hadith
    if hadith_source is not None:
        run(['python3', ROOT / 'tools/build_hadith.py',
             '--source', hadith_source, '--output', hadith_sqlite])
    hadith_manifest = json.loads(hadith_manifest_path.read_text()) if hadith_manifest_path.is_file() else None
    if (hadith_manifest is None) != (not hadith_sqlite.is_file()):
        raise SystemExit('Incomplete generated Hadith release assets')

    # Keep raw and legacy data out of the APK. Only package the three indexed pairs.
    audio_payload = ROOT / 'source-vault/quran-audio/active/quran-audio'
    accidental_audio_asset = assets / 'quran-audio'
    binary_audio_assets = [
        p for p in assets.rglob('*')
        if p.is_file() and p.suffix.lower() in {'.vix','.ogg','.aqp','.opus','.pb','.pack','.m4a','.aac','.mp3','.zip'}
    ]
    if audio_payload.exists() or accidental_audio_asset.exists() or binary_audio_assets:
        raise SystemExit('Raw audio in the content pack')
    audio_catalog = assets / 'quran-audio-word-catalog.json'
    if not audio_catalog.is_file():
        raise SystemExit('Missing isolated-word Quran audio catalog')
    catalog = json.loads(audio_catalog.read_text())
    if (catalog.get('schema') != 1 or
        catalog.get('delivery') != 'ISOLATED_WORD_SURAH_CONTAINER_V1' or
        catalog.get('surahs') != 114 or
        catalog.get('canonical_quran_audio_words') != 77326):
        raise SystemExit('Invalid isolated-word Quran audio catalog')
    audio_policy = json.loads((ROOT / 'source-vault/quran-audio/release-policy.json').read_text())
    run(['python3', ROOT / 'tools/opus/pack.py'])
    voice = ROOT / 'build/offline-assets/voice'
    packaged = [voice / (name + ext) for name in ('alafasy', 'urdu', 'words') for ext in ('.ogg', '.vix')]

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='aaris-release-') as temporary:
        work = Path(temporary)
        packaging_assets = work / 'assets'
        shutil.copytree(assets, packaging_assets)
        (packaging_assets / 'voice').mkdir()
        for item in packaged:
            shutil.copyfile(item, packaging_assets / 'voice' / item.name)
        manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml')
        manifest.getroot().set('package', app_id)
        application = manifest.getroot().find('application')
        application.set(ANDROID + 'debuggable', 'false')
        application.set(ANDROID + 'testOnly', 'false')
        # This builder bypasses Gradle's manifest merger. Expand the one supported placeholder
        # ourselves and reject any unknown placeholder instead of shipping a literal authority.
        for node in manifest.getroot().iter():
            for key, value in list(node.attrib.items()):
                expanded = value.replace('${applicationId}', app_id)
                if '${' in expanded:
                    raise SystemExit(f'Unsupported Android manifest placeholder in {key}: {expanded}')
                if expanded != value:
                    node.set(key, expanded)
        ET.register_namespace('android', 'http://schemas.android.com/apk/res/android')
        manifest_file = work / 'AndroidManifest.xml'
        manifest.write(manifest_file, encoding='utf-8', xml_declaration=True)
        resources, unsigned, aligned = work / 'resources.zip', work / 'unsigned.apk', work / 'aligned.apk'
        generated, classes, dex = work / 'generated', work / 'classes', work / 'dex'
        for folder in [generated, classes, dex]:
            folder.mkdir()
        run([aapt, 'compile', '--dir', ROOT / 'app/src/main/res', '-o', resources])
        run([aapt, 'link', '--manifest', manifest_file, '-I', args.android_jar, '-A', packaging_assets,
             '-0', 'ogg',
             '--min-sdk-version', min_sdk, '--target-sdk-version', target_sdk,
             '--version-code', version_code, '--version-name', version_name,
             '--java', generated, '-o', unsigned, resources])
        sources = sorted((ROOT / 'core/src/main/java').rglob('*.java')) + sorted((ROOT / 'app/src/main/java').rglob('*.java')) + sorted(generated.rglob('*.java'))
        run([java, 'com.sun.tools.javac.Main', '--release', '17', '-encoding', 'UTF-8',
             '-g:source,lines', '-cp', args.android_jar, '-d', classes, *sources])
        archive = work / 'classes.jar'
        with zipfile.ZipFile(archive, 'w', zipfile.ZIP_DEFLATED) as z:
            for file in sorted(classes.rglob('*.class')):
                entry = zipfile.ZipInfo(file.relative_to(classes).as_posix(), (2000, 1, 1, 0, 0, 0))
                entry.compress_type = zipfile.ZIP_DEFLATED
                z.writestr(entry, file.read_bytes())
        run([java, '-cp', d8, 'com.android.tools.r8.D8', '--release', '--min-api', min_sdk,
             '--lib', args.android_jar, '--output', dex, archive])
        dex_files = sorted(dex.glob('classes*.dex'))
        if not dex_files:
            raise SystemExit('No Android bytecode produced')
        with zipfile.ZipFile(unsigned, 'a', zipfile.ZIP_DEFLATED) as z:
            for file in dex_files:
                z.write(file, file.name)
        run([align, '-P', '16', '-f', '4', unsigned, aligned])
        signed = work / 'signed-release.apk'
        signer_args = [
            java, '-jar', signer, 'sign', '--ks', args.keystore, '--ks-key-alias', args.alias,
            '--ks-pass', 'file:' + str(args.password_file),
        ]
        if args.key_password_file is not None:
            signer_args += ['--key-pass', 'file:' + str(args.key_password_file)]
        signer_args += [
            '--v1-signing-enabled', 'true', '--v2-signing-enabled', 'true', '--v3-signing-enabled', 'true',
            '--v4-signing-enabled', 'false', '--out', signed, aligned,
        ]
        run(signer_args)
        verification = run([java, '-jar', signer, 'verify', '--verbose', '--print-certs', signed], capture=True)
        if 'Android Debug' in verification or 'Verified using v2 scheme (APK Signature Scheme v2): true' not in verification:
            raise SystemExit('Release signature verification failed')
        run([align, '-c', '-P', '16', '4', signed], capture=True)
        badging = run([aapt, 'dump', 'badging', signed], capture=True)
        sdk_line = re.search(rf"(?m)^(?:minSdkVersion|sdkVersion):'{min_sdk}'$", badging)
        if 'application-debuggable' in badging or f"name='{app_id}'" not in badging or sdk_line is None:
            raise SystemExit('Unexpected package identity/debug/SDK flags')
        with zipfile.ZipFile(signed) as z:
            required = ['AndroidManifest.xml', 'resources.arsc', 'classes.dex', 'assets/quran.sqlite', 'assets/fonts/AmiriQuran.ttf']
            audio_metadata = ['quran-audio-word-catalog.json', 'urdu-audio.json']
            audio_metadata += [f'ayah-audio/{voice}.idx' for voice in ('ar.alafasy', 'ar.husary', 'ar.minshawi')]
            for filename in audio_metadata:
                if z.read('assets/' + filename) != (assets / filename).read_bytes():
                    raise SystemExit('APK audio metadata mismatch for ' + filename)
            if hadith_manifest is not None:
                required += ['assets/hadith.sqlite', 'assets/hadith-manifest.json']
            required += ['assets/voice/' + item.name for item in packaged]
            if z.testzip() is not None or any(name not in z.namelist() for name in required):
                raise SystemExit('APK payload is incomplete')
            if hashlib.sha256(z.read('assets/quran.sqlite')).hexdigest() != content['sqlite_sha256']:
                raise SystemExit('APK scripture pack changed during packaging')
            if hadith_manifest is not None:
                if hashlib.sha256(z.read('assets/hadith.sqlite')).hexdigest() != hadith_manifest['sqlite_sha256']:
                    raise SystemExit('APK Hadith pack changed during packaging')
            for item in packaged:
                info = z.getinfo('assets/voice/' + item.name)
                if item.suffix == '.ogg' and info.compress_type != zipfile.ZIP_STORED:
                    raise SystemExit(f'{item.name} must support direct file descriptor playback')
                h = hashlib.sha256()
                with z.open(info) as stream:
                    for block in iter(lambda: stream.read(1024 * 1024), b''):
                        h.update(block)
                if h.hexdigest() != digest(item):
                    raise SystemExit('Changed voice asset ' + item.name)
        shutil.copyfile(signed, args.output)
    report = {
        'application_id': app_id, 'version_name': version_name, 'version_code': int(version_code),
        'min_sdk': int(min_sdk), 'target_sdk': int(target_sdk), 'variant': 'release',
        'debuggable': False, 'aab_built': False, 'apk_sha256': digest(args.output),
        'apk_bytes': args.output.stat().st_size, 'quran_pack_sha256': content['sqlite_sha256'],
        'hadith_pack_bundled': hadith_manifest is not None,
        'hadith_records': int(hadith_manifest['records']) if hadith_manifest is not None else 0,
        'quran_audio_policy_state': audio_policy.get('state'),
        'quran_audio_delivery': audio_policy['current_delivery'],
        'quran_audio_bundled': True,
        'quran_audio_catalog_sha256': digest(audio_catalog),
        'quran_audio_source_revision': catalog['source_revision'],
        'quran_audio_style': catalog.get('style'),
        'quran_audio_words': audio_policy['word_positions'],
        'quran_audio_on_demand': audio_policy['on_demand'],
        'quran_audio_pack_files': len(packaged),
        'quran_audio_packed_bytes': sum(p.stat().st_size for p in packaged),
        'quran_audio_assets': {p.name: digest(p) for p in packaged},
        'source_commit': run(['git', '-C', ROOT, 'rev-parse', 'HEAD'], capture=True).strip(),
        'source_tree': run(['git', '-C', ROOT, 'rev-parse', 'HEAD^{tree}'], capture=True).strip(),
        'source_tree_dirty': bool(run(['git', '-C', ROOT, 'status', '--porcelain'], capture=True).strip()),
        'builder': 'Official SDK aapt2 + javac + D8 --release + zipalign + apksigner',
        'signature_verification': verification.strip().splitlines(),
        'apk_badging': badging.strip().splitlines(),
        'tools_sha256': {file.name: digest(file) for file in [aapt, d8, signer, args.android_jar]},
        'not_tested': ['Android device/emulator launch', 'physical overlay/RTL layout', 'Android PDF rendering/document-provider integration'],
    }
    args.output.with_suffix('.build.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps({key: report[key] for key in ['application_id', 'version_name', 'apk_bytes', 'apk_sha256', 'source_tree_dirty']}, indent=2))


if __name__ == '__main__':
    main()
