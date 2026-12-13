"""Evaluate locally produced weights with no training or network access."""
from tiny import dictionary, features, samples, score, scanner, fold
import numpy as np
from pathlib import Path
import json
import sys
import time

def read_weights(name):
    w = np.fromfile(name+'.f32', dtype='<f4')
    if w.size != 2**19+1 or not np.isfinite(w).all():
        raise ValueError('bad weights')
    return w

rank = read_weights('rank')
comma = read_weights('comma')
pc, rc = json.loads(Path('gates.json').read_text())
pc = np.inf if pc is None else pc
rc = np.inf if rc is None else rc

def predict(ctx, candidates, manual=False, cautious=True):
    """Candidates are already in source order. Never synthesize a surface."""
    ctx = ctx[-24:]
    first = candidates[0]
    if not ctx:
        return first, False
    chosen = first
    uncertain = False
    if not manual and first.islower():
        group = [w for w in candidates if w.islower() and w.translate(fold)==first.translate(fold)]
        if len(group)>1:
            logits = score(rank, (features(ctx,w,'rank') for w in group))
            j = int(np.argmax(logits))
            uncertain = np.sort(logits)[-1]-np.sort(logits)[-2] < rc
            if logits[j]-logits[0] >= rc:
                chosen = group[j]
    insert = ctx[-1].isalnum() and score(comma,[features(ctx,chosen,'comma')])[0] >= pc
    if cautious and insert and uncertain:
        # Only insert if all possible spellings warrant the same punctuation.
        insert = all(score(comma, [features(ctx,w,'comma')])[0] >= pc for w in group if w!=chosen)
    return chosen, bool(insert)

def replay(folder):
    # Output of ContextReplayKt, paired by trace id with pdb.sh labels.
    def lines(name):
        return (Path(folder)/name).read_text(encoding='utf8').splitlines()
    base = after = gains = losses = 0
    for i,(row,prev,label) in enumerate(zip(lines('ranked.tsv'),lines('previous'),lines('truth'),strict=True)):
        idx,raw,_,_=row.split('\t')
        tid,gold,_=label.split()
        assert int(idx)==int(tid)==i
        words=raw.split()
        pred,_=predict([prev],words)
        b=words[0]==gold
        r=pred==gold
        base+=b
        after+=r
        gains+=r and not b
        losses+=b and not r
    print('Hybrid replay N base proposed gained lost',len(lines('truth')),base,after,gains,losses)

def check():
    assert predict([],['ze','że'])==('ze',False)
    assert predict(['Wiem'],['ze','że'],True)[0]=='ze'
    assert predict(['Wiem',','],['że'],True)==('że',False)
    assert predict(['Nie','wiem'],['bazie','będzie'])[0]=='bazie'
    for left,w in [('Nie wiem','który'),('Zobaczymy','co'),('Czy ktoś pamięta','żeby'),
                   ('między miastem','a'),('Myślę','że'),('Wracam','ze')]:
        print(left,w,predict(left.split(),[w],True))
    groups=dictionary()
    for left,key in [('Wracam','ze'),('Myję','zeby'),('Myślę','ze')]:
        print('dictionary-first',left,groups[key],predict(left.split(),groups[key]))
    timings=[]
    paired=[row for row in samples('test',set(),groups) if row[3]]
    for ctx,w,c,opts in paired:
        start=time.perf_counter_ns()
        out=predict(ctx,opts)
        elapsed=time.perf_counter_ns()-start
        assert out[0] in opts
        timings.append(elapsed/1000)
    print('warm paired calls us p50 p95',np.percentile(timings[100:],[50,95]))
    for part in ('test','lfg'):
        seen=set()
        for split in ['train','dev','test','lfg']:
            rows=list(samples(split,seen,groups))
            if part==split:break
        tp=fp=fn=lost=prevented=0
        for ctx,w,c,opts in rows:
            result,add=predict(ctx,opts or [w])
            if opts and not add:
                _,orig=predict(ctx,opts,cautious=False)
                lost+=orig and c
                prevented+=orig and not c
            tp+=c and add
            fp+=add and not c
            fn+=c and not add
        print(part,'chained punctuation TP FP FN',tp,fp,fn,'withheld TP FP',lost,prevented)
    cases=json.loads(Path('cases.json').read_text())['cases']
    n=0
    for row in cases:
        if row['suite']=='punctuation_before_word':
            ctx=scanner.findall(row['leftContext'])
            n+=predict(ctx,[row['nextWord']],True)[1]==bool(row['goldPunctuation'])
    print('gated v5 punctuation',n)

if __name__=='__main__':
    if len(sys.argv)>1: replay(sys.argv[1])
    else: check()
