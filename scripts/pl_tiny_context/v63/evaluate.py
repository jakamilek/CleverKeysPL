"""Public diagnostic. Only the evaluator sees annotations, never the detector."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import sys

import bench
from challenge.probe import challenge

MODES = ('open','near','marks','agree')
THRESHOLDS = (2,4,6)
LFG = '6aec784818c9877fd558a9551a686e7303e167b5dc7a258436540b4007c2b231'


def fresh():
    for line in Path(__file__).with_name('fresh.txt').read_text().splitlines():
        tag, text = line.split(' ',1)
        gold = {}
        wrong = ''
        end = 0
        for match in re.finditer(r'\[(\w+)\|(\w+)\]',text):
            wrong += text[end:match.start()]
            gold[len(wrong)] = match[1]
            wrong += match[2]
            end = match.end()
        wrong += text[end:]
        assert len(gold)=={'single':1,'double':2}[tag] and '[' not in wrong
        right = re.sub(r'\[(\w+)\|(\w+)\]',r'\1',text)
        assert restore(wrong,gold)==right
        yield tag,wrong,gold,right


def restore(text, changes):
    for at,w in sorted(changes.items(),reverse=True):
        token = re.match(r'\w+',text[at:])
        assert token and w!=token[0]
        text = text[:at]+w+text[at+len(token[0]):]
    return text


def samples():
    for group,rows in [('main',bench.fixtures()),('extra',challenge()),
                       ('corpus',(r for r in bench.examples() if r[0]=='lfg'))]:
        for tag,l,a,b,r in rows:
            yield 'names' if tag=='case' else group,l+b+r,{len(l):a},l+a+r
    yield from fresh()
    # Independent negative controls, excluding the previous LFG targets.
    excluded = {l+a+r for tag,l,a,b,r in bench.examples() if tag=='lfg'}
    pool = [s for s in bench.sample('test.conllu',LFG) if s not in excluded and 4<=len(s.split())<=24]
    for text in sorted(pool,key=lambda s:hashlib.sha256(s.encode()).digest())[:256]:
        yield 'controls',text,{},text


def select(scanned, mode, threshold):
    out = {}
    for at,word,options in scanned:
        if mode=='agree':
            if 'near' not in options or 'open' not in options or options['open'][0]!=options['near'][0]:
                continue
            choice = options['near']
        else:
            choice = options.get(mode)
        if choice and choice[1]>threshold:
            out[at] = choice[0]
    return out


def evaluate(rows, cache):
    for group in ('main','extra','names','single','double','corpus','controls'):
        subset = [(s,g,c) for tag,s,g,c in rows if tag==group]
        for mode in MODES:
            for threshold in THRESHOLDS:
                counts = [0]*8
                for text,gold,clean in subset:
                    before = select(cache[text],mode,threshold)
                    after = select(cache[clean],mode,threshold)
                    exact = sum(gold.get(k)==v for k,v in before.items())
                    wrong = len(before)-exact
                    values = (len(gold),len(before.keys() & gold.keys()),exact,wrong,
                              int(bool(gold) and restore(text,before)==clean),int(wrong>0),
                              len(after),int(bool(after)))
                    counts = [a+b for a,b in zip(counts,values)]
                print('PL63 metric',group,mode,threshold,len(subset),*counts)


def main(key):
    from detect import Detector, index, lexicon
    rows = list(samples())
    assert Counter(row[0] for row in rows)==dict(main=64,extra=32,names=8,single=16,double=8,
                                                 corpus=149,controls=256)
    texts = sorted({t for _,s,_,c in rows for t in (s,c)})
    print('PL63 texts',len(texts),hashlib.sha256('\n'.join(texts).encode()).hexdigest())
    options = index(lexicon(),texts)
    detector = Detector(key,options)
    cache = {}
    for i,text in enumerate(texts):
        cache[text] = detector.scan(text)
        if i%100==0:
            print('PL63 scanned',i)
    # Repeatability and independence of scan order.
    for text in texts[::100]:
        assert detector.scan(text)==cache[text]
    evaluate(rows,cache)
    # Synthetic trace only. Never print corpus sentences or their words.
    for i,(tag,s,g,c) in enumerate(rows):
        if tag in ('controls','corpus'):
            continue
        def trace(text):
            return [[k,w,{m:v for m,v in edits.items() if v[1]>2}] for k,w,edits in cache[text]
                    if any(v[1]>2 for v in edits.values())]
        print('PL63 trace',i,tag,json.dumps([trace(s),trace(c)],ensure_ascii=False,separators=(',',':')))


if __name__=='__main__':
    main(sys.argv[1])
