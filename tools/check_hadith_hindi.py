#!/usr/bin/env python3
"""Guard the Arabic-only Bukhari reader and its offline packaging."""
import argparse
import json
from pathlib import Path
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / 'app/src/main/java/com/aaris/quran'
ASSETS = ROOT / 'app/src/main/assets'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    # Keep the existing offline CI command usable without any Java dependencies.
    parser.add_argument('--dependencies', type=Path, help=argparse.SUPPRESS)
    parser.add_argument('--apk', type=Path, action='append', default=[])
    args = parser.parse_args()

    if any((ROOT / 'data/hadith/easy-hi').glob('bukhari*.jsonl')):
        raise SystemExit('Unexpected Bukhari translation volume')
    for source in APP.glob('*.java'):
        code = source.read_text(encoding='utf-8')
        if any(marker in code for marker in ('HadithHindi', 'data/hadith/easy-hi/', 'आसान हिंदी डाउनलोड करें')):
            raise SystemExit(f'Unexpected Bukhari translation in {source.name}')

    manifest = json.loads((ASSETS / 'hadith-manifest.json').read_text(encoding='utf-8'))
    if manifest['language_coverage'] != ['ar'] or manifest['arabic_only'] is not True:
        raise SystemExit('Expected an Arabic-only Hadith database')
    print('PASS Arabic-only Hadith reader')

    for path in args.apk:
        with zipfile.ZipFile(path) as apk:
            if 'assets/hadith.sqlite' not in apk.namelist():
                raise SystemExit('Missing offline Hadith database')
            for entry in apk.infolist():
                if 'bukhari' in entry.filename.lower() or entry.filename.endswith('.jsonl'):
                    raise SystemExit(f'Bundled Hindi pack: {entry.filename}')
        print('PASS no Bukhari Hindi pack in', path.name)


if __name__ == '__main__':
    main()
