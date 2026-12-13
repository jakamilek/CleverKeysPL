"""Research only. Run from a directory with dictionary.bin, cases.json and UD text splits."""
import os
for key in ('OPENBLAS_NUM_THREADS','MKL_NUM_THREADS','OMP_NUM_THREADS'):
    os.environ[key]='1'
import hashlib, json, re, struct
from pathlib import Path
from collections import defaultdict
import numpy as np
from sklearn.feature_extraction import FeatureHasher
from sklearn.linear_model import LogisticRegression

fold=str.maketrans('ąćęłńóśźż','acelnoszz')
scanner=re.compile(r"[^\W\d_]+|\d+|[^\s\w]")
def dictionary():
    b=Path('dictionary.bin').read_bytes()
    assert hashlib.sha256(b).hexdigest()=='9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1'
    n,i,end=struct.unpack_from('<III',b,12)
    d=defaultdict(dict)
    for _ in range(n):
        k=int.from_bytes(b[i:i+2],'little')
        i+=2
        w=b[i:i+k].decode().lower()
        group=d[w.translate(fold)]
        group[w]=min(group.get(w,256),b[i+k])
        i+=k+1
    assert i==end
    return {k:tuple(sorted(v,key=v.get)) for k,v in d.items() if len(v)>1}

def samples(part,seen,groups):
    for line in Path(part+'.txt').read_text(encoding='utf8').splitlines():
        norm=' '.join(line.lower().split())
        if norm in seen: continue
        seen.add(norm)
        ctx=[]
        for m in scanner.finditer(line):
            word=m[0]
            if word in '.!?…':
                ctx=[]
                continue
            if ctx and word.isalpha() and m.start() and line[m.start()-1].isspace():
                comma=ctx[-1]==','
                left=ctx[:-1] if comma else ctx
                if left and left[-1].isalnum():
                    opts=groups.get(word.translate(fold),())
                    yield tuple(left[-24:]),word,comma,opts if word in opts else ()
            ctx.append(word)

def features(ctx,word,kind):
    w=word.lower()
    prev=ctx[-1].lower()
    target=['w'+w,'s'+w[-2:],'t'+w[-3:],'e'+w[-1]]
    if kind=='case': target=['case']
    x=target+['len'+str(min(len(ctx),8)), 'cap'+str(ctx[-1][0].isupper())]
    for i,raw in enumerate(reversed(ctx)):
        v=raw.lower()
        if i>=4:
            if kind!='rank': x.append('far:'+v)
            continue
        for feat in ['w'+v,'s'+v[-2:],'t'+v[-3:]]:
            f=str(i)+feat
            if kind!='rank': x.append(f)
            if i<2: x.extend(f+'|'+t for t in target)
    if len(ctx)>1: x.append(ctx[-2].lower()+' '+prev+' '+w)
    return x

def matrix(rows):
    return hasher.transform(rows)
def rank_data(data):
    for ctx,w,_,opts in data:
        if opts:
            for v in opts: yield features(ctx,v,'rank'),int(w==v)
        if w.islower() or w.istitle():
            yield features(ctx,w,'case'),int(w.istitle())

def fit(rows):
    labels=[]
    def stream():
        for x,y in rows:
            labels.append(y)
            yield x
    a=matrix(stream())
    model=LogisticRegression(C=.55,max_iter=300,tol=1e-6).fit(a,labels)
    return np.r_[model.coef_[0],model.intercept_].astype('<f4')
def score(weights,rows):
    return matrix(rows)@weights[:-1]+weights[-1]
def choose(p,y,good):
    # Require at least 30 decisions. Disable changes if no cutoff qualifies.
    for cut in np.arange(0,12,.1):
        sel=p>=cut
        if sel.sum()>=30 and y[sel].mean()>=good: return float(cut)
    return float('inf')
def metrics(data):
    y=np.array([c for _,_,c,_ in data])
    p=score(punct,(features(ctx,w,'comma') for ctx,w,_,_ in data))
    sub=[r for r in data if r[3]]
    logits=iter(score(rank,(features(ctx,v,'rank') for ctx,_,_,opts in sub for v in opts)))
    gaps=[]; wins=[]; base=[]
    for _,w,_,opts in sub:
        a=[next(logits) for v in opts]
        j=1+int(np.argmax(a[1:]))
        gaps.append(a[j]-a[0]);wins.append(opts[j]==w);base.append(opts[0]==w)
    return p,y,np.array(gaps),np.array(wins),np.array(base)
def report(m,pc,rc):
    p,y,g,w,b=m
    pred=p>=pc
    changed=g>=rc
    r=np.where(changed,w,b)
    print('comma N TP FP FN',len(y),sum(pred&y),sum(pred&~y),sum(~pred&y),
          'rank N base model gains losses',len(b),sum(b),sum(r),sum(r&~b),sum(~r&b))

def diagnostic():
    rows=json.loads(Path('cases.json').read_text())['cases']
    for suite in ('forms','punctuation_before_word'):
        ok=[]
        for row in rows:
            if row['suite']!=suite:continue
            ctx=scanner.findall(re.split(r'[.!?…]',row['leftContext'])[-1])[-24:]
            if suite=='forms':
                w=row['candidates'][0]['key']
                cap=score(rank,[features(ctx,w,'case')])[0]>0
                ok.append((w.title() if cap else w)==row['goldSurface'])
            else:
                logit=score(punct,[features(ctx,row['nextWord'],'comma')])[0]
                ok.append((logit>=0)==bool(row['goldPunctuation']))
        print('diagnostic',suite,sum(ok),len(ok))

hasher=FeatureHasher(n_features=2**19,input_type='string',dtype=np.float64)
if __name__=='__main__':
    from prepare import validate
    validate()
    groups=dictionary()
    seen=set()
    train=list(samples('train',seen,groups))
    print('train',len(train))
    punct=fit((features(ctx,w,'comma'),int(c)) for ctx,w,c,_ in train)
    rank=fit(rank_data(train))
    for name,model in [('comma',punct),('rank',rank)]:
        model.tofile(name+'.f32')
        assert np.array_equal(model,np.fromfile(name+'.f32',dtype='<f4'))
    del train
    for part in ('dev','test','lfg'):
        data=list(samples(part,seen,groups))
        m=metrics(data)
        if part=='dev':
            pc=choose(m[0],m[1],.97)
            rc=choose(m[2],m[3],.95)
            print('gates',pc,rc)
            Path('gates.json').write_text(json.dumps([v if np.isfinite(v) else None for v in (pc,rc)]))
        print(part)
        report(m,0,0)
        report(m,pc,rc)
    diagnostic()
