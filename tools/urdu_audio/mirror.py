"""One-time import of the original M4A files. Never invoked by Android builds."""
import concurrent.futures
import hashlib
import json
from pathlib import Path
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
LOCK = json.loads((ROOT / 'source-vault/quran-audio/urdu-source.json').read_text())
BASE = 'https://archive.org/download/' + LOCK['archive'] + '/'


def check(file, number):
    size, digest = LOCK['files'][str(number)]
    if file.is_file() and file.stat().st_size == size:
        with file.open('rb') as stream:
            return hashlib.file_digest(stream, 'sha1').hexdigest() == digest
    return False


def fetch(directory, number):
    file = directory / f'{number}.m4a'
    if not check(file, number):
        temp = file.with_suffix('.part')
        subprocess.run(['curl', '-fsSL', '--proto', '=https', '--retry', '5',
                        '--retry-all-errors', '--connect-timeout', '25', '--max-time', '360',
                        BASE + file.name, '-o', str(temp)], check=True)
        if not check(temp, number):
            raise ValueError(f'Archive file changed for Surah {number}')
        temp.replace(file)
    with file.open('rb') as stream:
        sha = hashlib.file_digest(stream, 'sha256').hexdigest()
    print('Verified', file, sha, flush=True)
    return f'{sha}  {file.name}\n'


if __name__ == '__main__':
    directory = Path(sys.argv[1])
    directory.mkdir(parents=True, exist_ok=True)
    if set(LOCK['files']) != set(map(str, range(1, 115))):
        raise ValueError('Expected all 114 Surahs')
    with concurrent.futures.ThreadPoolExecutor(5) as pool:
        rows = list(pool.map(lambda n: fetch(directory, n), range(1, 115)))
    (directory / 'SHA256SUMS').write_text(''.join(rows))
