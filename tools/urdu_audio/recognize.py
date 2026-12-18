"""Generate compact 20 ms MMS emissions and 10 ms energy for offline Urdu alignment."""
import argparse
import json
from pathlib import Path
import subprocess
import time

import numpy as np
import onnxruntime as ort

from mirror import LOCK, check, fetch

ALPHABET = "____aienoutsrmkldghybpwcvjzf'qx"
RATE = 16000
WINDOW = 15 * RATE


def recognize(session, path, output):
    pcm = subprocess.check_output(['ffmpeg', '-nostdin', '-v', 'error', '-xerror',
                                   '-i', str(path), '-ac', '1', '-ar', str(RATE),
                                   '-f', 's16le', '-'])
    audio = np.frombuffer(pcm, '<i2').astype(np.float32) / 32768
    energy = (audio[:len(audio)//160*160].reshape(-1, 160)**2).mean(axis=1)
    db = np.rint(-10*np.log10(energy + 1e-10)).clip(0, 100).astype('uint8')
    frames = []
    for start in range(0, len(audio), WINDOW):
        # One second of context on each side, discarded before stitching.
        left = min(start, RATE)
        x = audio[start-left:start+WINDOW+RATE+80]
        x = (x-x.mean()) / np.sqrt(x.var()+1e-7)
        if len(x) < RATE*2:
            x = np.pad(x, (0, RATE*2-len(x)))
        logits = session.run(None, {'input_values': x[None, :]})[0][0]
        if logits.shape[-1] != len(ALPHABET):
            raise ValueError('MMS vocabulary changed')
        frames.append(logits[left//320:left//320+WINDOW//320])
    scores = np.concatenate(frames)[:len(audio)//320]
    # Cache alternatives to the best token so text alignment can tolerate spelling changes.
    scores -= scores.max(axis=1, keepdims=True)
    np.savez_compressed(output, scores=np.rint(scores*4).clip(-127, 0).astype('int8'), db=db)


def batches(count):
    groups = [[] for _ in range(count)]
    sizes = [0]*count
    for n, entry in sorted(LOCK['files'].items(), key=lambda pair: -pair[1][0]):
        i = sizes.index(min(sizes))
        sizes[i] += entry[0]
        groups[i].append(int(n))
    return groups


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--model', type=Path, required=True)
    parser.add_argument('--source', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--threads', type=int, default=3)
    parser.add_argument('--batch', type=int)
    parser.add_argument('surahs', type=int, nargs='*')
    args = parser.parse_args()
    numbers = batches(16)[args.batch] if args.batch is not None else args.surahs
    if not numbers:
        parser.error('Select a batch or Surahs')
    args.source.mkdir(parents=True, exist_ok=True)
    args.output.mkdir(parents=True, exist_ok=True)
    opts = ort.SessionOptions()
    opts.intra_op_num_threads = args.threads
    opts.add_session_config_entry('session.intra_op.allow_spinning', '0')
    session = ort.InferenceSession(str(args.model), sess_options=opts, providers=['CPUExecutionProvider'])
    print('Surahs', numbers, flush=True)
    for number in numbers:
        out = args.output / f'{number}.npz'
        if out.exists():
            continue
        started = time.monotonic()
        fetch(args.source, number)
        tmp = out.with_suffix('.part.npz')
        recognize(session, args.source / f'{number}.m4a', tmp)
        tmp.replace(out)
        print(f'Surah {number} completed in {time.monotonic()-started:.1f}s', flush=True)
