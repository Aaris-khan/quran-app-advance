"""Align the Jalandhari Urdu script with MMS emissions, then choose shared pause boundaries."""
import argparse
import json
import re
from pathlib import Path
import numpy as np
from rapidfuzz.distance import Levenshtein
from rapidfuzz import fuzz

ROOT = Path(__file__).resolve().parents[2]
TEXT = ROOT / 'source-vault/translations/urdu_jalandhari.json'
ALPHABET = "____aienoutsrmkldghybpwcvjzf'qx"
# Urdu orthography -> romanized MMS labels, including Urdu-specific phonemes.
ROMAN = str.maketrans(dict(zip('اوی رک ہ ے ن م ت س ں د ل ب ھ ج گ پ خ ئ ع چ ش ف ق ز ح آ ط ڑ ص ٹ غ ذ ض ڈ ؤ ظ ث ه ء ة ي ژ'.replace(' ', ''),
    "a w i r k h ye n m t s n d l b h j g p kh y ' ch sh f q z h a t rr s tt gh z z dd w z s h ' t i zh".split())))
# Phonetic equivalences account for unwritten vowels and alternate romanization.
FOLD = str.maketrans('eiouvq', 'aaawwk')


def phonemes(s):
    return re.sub(r'(.)\1+', r'\1', s.translate(FOLD).replace("'", ''))


def reference():
    groups = {s: [] for s in range(1, 115)}
    for row in json.loads(TEXT.read_text(encoding='utf8'))['quran']:
        s = row['chapter']
        if row['verse'] != len(groups[s])+1:
            raise ValueError('Non-canonical Urdu order')
        t = row['text'].replace('خدا', 'اللہ').translate(ROMAN)
        groups[s].append(re.sub("[^a-z']", '', t))
    return groups


def events(scores):
    # Collapse repeated frames, keeping the 20ms coordinate of each surviving CTC peak.
    labels = scores.argmax(1)
    frames = np.flatnonzero((labels >= 4) & (labels != np.r_[-1, labels[:-1]]))
    heard = ''.join(ALPHABET[k] for k in labels[frames])
    return heard, frames*2+1


def rough(refs, heard):
    text = ''.join(refs)
    ops = Levenshtein.editops(text, heard)
    # Global monotone alignment disambiguates repeated verses and identical refrains.
    anchors = np.zeros(len(text)+1, dtype=int)
    for op,i,j in ops:
        if op == 'insert':
            anchors[i] += 1
        elif op == 'delete':
            anchors[i+1] -= 1
    path = np.arange(len(text)+1)+anchors.cumsum()
    return path[np.cumsum([0]+list(map(len, refs)))]


def pause_candidates(db,times):
    # Score quiet spans at multiple thresholds, merging brief background ticks.
    gaps = {}
    for threshold in (39,36,33,30):
        quiet = np.convolve((db>=threshold).astype(int),np.ones(7,dtype=int),'same')>=5
        bounds = np.flatnonzero(np.diff(np.r_[0,quiet*1,0])).reshape(-1,2)
        for a,b in bounds:
            if b-a<9:continue
            center = (a+b)//2
            i = np.searchsorted(times,center)
            if i==0 or i>=len(times):continue
            span = times[i]-times[i-1]
            if span<12:continue
            quality = min(1.4,(b-a)/45)*0.56+min(1.4,span/57)*0.44-(39-threshold)*.026
            if i not in gaps or quality>gaps[i][1]:
                gaps[i]=(int(center),round(float(quality),3))
    return gaps


def cost(ref,hyp):
    return .58*Levenshtein.distance(ref,hyp)+.42*Levenshtein.distance(phonemes(ref),phonemes(hyp))


def fit(refs, heard, times, db):
    # Refine each text boundary jointly. No durations are inferred from character counts.
    initial = rough(refs, heard)
    gaps = pause_candidates(db,times)
    options = [[(0,0,0.)]]
    for split in initial[1:-1]:
        k = max(1,min(len(heard)-1,int(split)))
        possible = [(j,*gaps[j]) for j in range(max(1,k-42),min(len(times),k+43))
                    if j in gaps and abs(times[j]-times[k])<620]
        # Keep a weakly separated option for narration with no detectable silence.
        for j in range(max(1,k-4),min(len(times),k+5)):
            if j not in gaps:
                possible.append((j,int((times[j-1]+times[j])//2),-.65))
        options.append(sorted(possible))
    options.append([(len(heard),len(db),0.)])
    states = {0:(0.,[])}
    for i,ref in enumerate(refs):
        next_states = {}
        for j,tip in enumerate(options[i+1]):
            end,cut,q = tip
            best = None
            for prev,(score,path) in states.items():
                start,prior,_ = options[i][prev]
                if end<=start or cut-prior<32:continue
                part=heard[start:end]
                total = score+cost(ref,part)-q*5.3+abs(end-initial[i+1])*.078
                if best is None or best[0]>total:best=(total,path+[tip])
            if best is not None:next_states[j]=best
        if not next_states:raise ValueError(f'No monotone speech path near item {i+1}')
        states=next_states
    return [options[0][0]]+states[0][1],initial


def align(s, corpus, emissions):
    with np.load(emissions/f'{s}.npz') as audio:
        heard,times=events(audio['scores'])
        db=audio['db']
    # Basmala is canonical 1:1. At-Tawbah has no opening basmala.
    opening=corpus[1][0]
    intro_score=fuzz.partial_ratio(phonemes(opening),phonemes(heard[:70]))
    intro=s not in (1,9) and intro_score>=66
    refs=([opening] if intro else []) + corpus[s]
    path,approx=fit(refs,heard,times,db)
    rows=[]
    for i,ref in enumerate(refs):
        first,start,q=path[i]
        last,end,_=path[i+1]
        part=heard[first:last]
        similarity=round(fuzz.ratio(phonemes(ref),phonemes(part)),1)
        rows.append(dict(ayah=i+1-int(intro),start=start*10,end=end*10,quiet=q,
                         shift=int(first-approx[i]),similarity=similarity,ref=ref,heard=part))
    return {'surah':s,'introScore':round(intro_score,1),'intro':intro,'rows':rows}


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--emissions',type=Path,required=True)
    parser.add_argument('--output',type=Path,required=True)
    parser.add_argument('surahs',type=int,nargs='*')
    args=parser.parse_args()
    args.output.mkdir(exist_ok=True,parents=True)
    corpus=reference()
    for s in args.surahs or range(1,115):
        item=align(s,corpus,args.emissions)
        (args.output/f'{s}.json').write_text(json.dumps(item,indent=1))
        print(s,len(item['rows']),item['introScore'],min(row['similarity'] for row in item['rows']),flush=True)
