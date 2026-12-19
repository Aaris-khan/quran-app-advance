"""Compile reviewed intervals and independently remuxed AAC packet offsets for Android."""
import argparse
import hashlib
import json
import subprocess
from pathlib import Path
from mirror import ROOT, check

RELEASE = 'https://github.com/sundamunda299-rok/quran-app-advance/releases/download/quran-urdu-2-20220903-v1/'
ASSET = ROOT / 'app/src/main/assets/urdu-audio.json'
TEXT = ROOT / 'source-vault/translations/urdu_jalandhari.json'
FIXES = Path(__file__).with_name('review.json')


def sha256(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def frame_index(data):
    i, offsets = 0, [0]
    while i < len(data):
        if data[i:i+3] != bytes.fromhex('fff150') or data[i+3]&192!=128 or data[i+5]&31!=31 or data[i+6]!=252:
            raise ValueError('Unexpected audio format, need AAC-LC, 44100 Hz, stereo')
        size = int.from_bytes(data[i+3:i+6]) >> 5 & 8191
        if size <= 7 or i+size > len(data):
            raise ValueError('Invalid ADTS packet')
        i += size
        offsets.append(i)
    return offsets


def remux(source, output):
    subprocess.run(['ffmpeg','-nostdin','-v','error','-xerror','-y','-i',str(source),
                    '-c:a','copy','-f','adts',str(output)],check=True)
    return frame_index(output.read_bytes())


def compile_track(s, source, aac, offsets, review, verses, fixes, samples=None):
    if not check(source,s):
        raise ValueError(f'Mismatched original audio {s}')
    rows = [r for r in review['rows'] if r['ayah']]
    if review['surah'] != s or [r['ayah'] for r in rows]!=list(range(1,len(verses)+1)):
        raise ValueError(f'Missing or duplicated verse in {s}')
    starts = [fixes.get(f"{s}:{r['ayah']}",r['start']) for r in rows]
    if s in (1,9) and starts[0]!=0:
        raise ValueError('Fatiha and Tawbah must begin at zero')
    frames = [round(t*44.1/1024) for t in starts] + [len(offsets)-1]
    ms = [round(f*1024/44.1) for f in frames]
    if abs(ms[-1]-rows[-1]['end'])>50 or any(b-a<300 for a,b in zip(ms,ms[1:])):
        raise ValueError(f'Misaligned duration or overlapping interval in {s}')
    positions = [offsets[f] for f in frames]
    warnings = []
    for i,(row,verse) in enumerate(zip(rows,verses)):
        wps = len(verse.split())*1000/(ms[i+1]-ms[i])
        if (row['similarity']<53 or wps<.65 or wps>6 or abs(row['shift'])>13
                or (i and row['quiet']<0)):
            warnings.append((s,i+1,round(wps,2),row['similarity'],row['shift'],row['quiet']))
    if samples:
        for i in (0,len(rows)//2,len(rows)-1):
            clip=samples/f'{s:03}-{i+1:03}.m4a'
            with aac.open('rb') as data:
                data.seek(positions[i])
                packet=data.read(positions[i+1]-positions[i])
            subprocess.run(['ffmpeg','-nostdin','-v','error','-xerror','-y','-f','aac','-i','pipe:0',
                            '-c:a','copy',str(clip)],input=packet,check=True)
            subprocess.run(['ffmpeg','-nostdin','-v','error','-xerror','-i',str(clip),'-f','null','-'],check=True)
    return {'sourceBytes':source.stat().st_size,'sourceSha256':sha256(source),
            'bytes':aac.stat().st_size,'sha256':sha256(aac),'ms':ms,'offset':positions},warnings


# Target ayah and first discarded frame, donor Surah and ayah, [start, end).
# Frame numbers are relative to the start of the original verse.
ENDINGS = {
    45: (37, 226, 45, 2, 187, 226),   # daana hai
    51: (60, 238, 51, 55, 141, 157),  # hai
    74: (37, 195, 74, 37, 130, 159),  # chaahe
    77: (50, 119, 45, 6, 377, 405),   # laayenge
    79: (46, 304, 89, 11, 92, 109),   # the
}


def compile_endings(tracks, source, work):
    """Keep the release and original cache unchanged. Pin a second playback file."""
    repairs = {}
    for s, (verse, keep, donor, donor_verse, first, last) in ENDINGS.items():
        target = tracks[str(s)]
        other = tracks[str(donor)]
        audio = (work / f'{s}.aac').read_bytes()
        donor_audio = (work / f'{donor}.aac').read_bytes()
        dest = frame_index(audio)
        src = frame_index(donor_audio)
        cut = dest[dest.index(target['offset'][verse-1]) + keep]
        stop = target['offset'][verse]
        base = src.index(other['offset'][donor_verse-1])
        left, right = src[base+first], src[base+last]
        if not cut < stop or right > other['offset'][donor_verse]:
            raise ValueError(f'Ending outside reviewed verse at {s}:{verse}')
        if donor == s and right > cut:
            raise ValueError('Local donor must precede the cut')
        clip = donor_audio[left:right]
        repaired = audio[:cut] + clip + audio[stop:]
        frames = frame_index(repaired)
        delta = len(repaired) - len(audio)
        offsets = [x if i < verse else x + delta for i,x in enumerate(target['offset'])]
        ms = [round(frames.index(x)*1024/44.1) for x in offsets]
        patch = dict(verse=verse, cut=cut, donor=donor, start=left, end=right,
                     sha256=hashlib.sha256(repaired).hexdigest(), bytes=len(repaired),
                     offset=offsets[verse:], ms=ms[verse:])
        if s != donor:
            # Only a contiguous small range of the original M4A is needed on a cold cache.
            packets = [donor_audio[src[j]+7:src[j+1]] for j in range(base+first,base+last)]
            payload = b''.join(packets)
            original = (source / f'{donor}.m4a').read_bytes()
            pos = original.find(payload)
            if pos < 0 or original.count(payload) != 1:
                raise ValueError('Donor must be a unique contiguous range of M4A payloads')
            patch.update(position=pos, sizes=list(map(len, packets)))
        repairs[str(s)] = patch
    return repairs


def main():
    p=argparse.ArgumentParser()
    p.add_argument('--source',type=Path,required=True)
    p.add_argument('--aligned',type=Path,required=True)
    p.add_argument('--work',type=Path,required=True)
    p.add_argument('--samples',type=Path)
    p.add_argument('--output',type=Path,default=ASSET)
    a=p.parse_args()
    a.work.mkdir(parents=True,exist_ok=True)
    if a.samples:a.samples.mkdir(parents=True,exist_ok=True)
    fixes=json.loads(FIXES.read_text()) if FIXES.exists() else {}
    verses={n:[] for n in range(1,115)}
    for r in json.loads(TEXT.read_text())['quran']:
        verses[r['chapter']].append(r['text'])
    if sum(map(len,verses.values()))!=6236:raise ValueError('Incomplete Urdu text')
    asset={'schema':1,'release':RELEASE,'textSha256':sha256(TEXT),'surahs':{}}
    warnings=[]
    for s in range(1,115):
        source=a.source/f'{s}.m4a'
        aac=a.work/f'{s}.aac'
        offsets=remux(source,aac)
        review=json.loads((a.aligned/f'{s}.json').read_text())
        track,flags=compile_track(s,source,aac,offsets,review,verses[s],fixes,a.samples)
        asset['surahs'][str(s)]=track
        warnings+=flags
    asset['endings']=compile_endings(asset['surahs'],a.source,a.work)
    (a.work/'review-flags.json').write_text(json.dumps(warnings,indent=2))
    print('114 tracks, 6236 ayahs,',len(warnings),'automated review flags')
    a.output.write_text(json.dumps(asset,separators=(',',':'))+'\n')


if __name__=='__main__':
    main()
