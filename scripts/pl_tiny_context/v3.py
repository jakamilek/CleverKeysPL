"""LFG-only fit. Quantize before model selection. No teacher or PDB weights."""
from tiny import samples, fold
import numpy as np
from sklearn.linear_model import LogisticRegression
from scipy import sparse
from scipy.special import expit
from scipy.optimize import minimize
from pathlib import Path
from array import array
import json,zlib,hashlib,sys,gzip
from functools import lru_cache

R=1<<18
C=1<<17
S=16

def overlaps(part):
    # Exclude positions from sentences also in LFG training (including duplicated casing).
    norm=lambda s:' '.join(s.lower().split())
    learn={norm(x) for x in Path('external.txt').read_text().splitlines()}
    duplicate=[x for x in Path(part+'.txt').read_text().splitlines() if norm(x) in learn]
    import tempfile
    with tempfile.TemporaryDirectory() as d:
        path=Path(d)/'matches'
        path.with_suffix('.txt').write_text('\n'.join(duplicate))
        return {(ctx,w,c) for ctx,w,c,_ in samples(str(path),set(),{})}

def read(prefix,parts):
    skip=set() if prefix=='l-' else set().union(*(overlaps(k) for k in parts))
    rows=[]
    with open(prefix+'labels.jsonl') as labels,open(prefix+'hybrid.tsv') as results:
        for i,(l,r) in enumerate(zip(labels,results,strict=True)):
            part,noise,ctx,w,c=json.loads(l)
            idx,geo,raw=r.rstrip('\n').split('\t')
            assert int(idx)==i
            if part in parts and (tuple(ctx),w,c) not in skip:
                rows.append((ctx,w,c,raw.split(),noise))
    return rows

@lru_cache(maxsize=300000)
def h(s):
    return zlib.crc32(s.encode())

def feats(ctx,w,j,base):
    w=w.lower()
    a=ctx[-1].lower()
    b=ctx[-2].lower() if len(ctx)>1 else ''
    e=w[-2:]
    yield 'r'+str(j)
    yield 'l'+str(j)+'/'+str(min(10,len(w)))
    yield 'd'+str(j)+'/'+str(int(w.translate(fold)==base.translate(fold)))
    yield 'w'+w
    yield 'e'+e
    yield 'f'+w[-3:]
    yield 'g'+w[-1]
    yield 'a'+a+' '+w
    yield 'b'+b+' '+w
    yield 'c'+a+' '+e
    yield 'k'+a+' '+w[-1]
    yield 'm'+a[-2:]+' '+e
    yield 'p'+b+' '+a+' '+w
    yield 'z'+a[-2:]+' '+w[-1]

def comma(ctx,w):
    w=w.lower()
    yield 'bias'
    yield 'w'+w
    yield 'e'+w[-2:]
    yield 'len'+str(min(8,len(ctx)))
    for i,v in enumerate(reversed(ctx[-4:])):
        v=v.lower()
        for t in ('w'+v,'s'+v[-2:],'t'+v[-3:]):
            key=str(i)+t
            yield key
            if i<2: yield key+'|'+w
    for v in ctx[-24:-4]:
        yield 'f'+v.lower()

def csr(rows,n):
    cols=array('i')
    ptr=array('i',[0])
    for features in rows:
        cols.extend(h(s)&(n-1) for s in features)
        ptr.append(len(cols))
    return sparse.csr_matrix((np.ones(len(cols)),np.frombuffer(cols,dtype=np.int32),
        np.frombuffer(ptr,dtype=np.int32)),shape=(len(ptr)-1,n))

def design(rows):
    return csr((feats(ctx,v,j,opts[0]) for ctx,_,_,opts,_ in rows for j,v in enumerate(opts)),R)

def train():
    rows=[r for r in read('l-',{'external'}) if r[1] in r[3] and len(r[3])>=2]
    print('training slates',len(rows))
    ptr=np.cumsum([0]+[len(r[3]) for r in rows])
    truth=ptr[:-1]+np.array([opts.index(w) for _,w,_,opts,_ in rows])
    X=design(rows)
    def loss(x):
        z=X@x
        ex=np.exp(z)
        den=np.add.reduceat(ex,ptr[:-1])
        grad=ex/np.repeat(den,np.diff(ptr))
        grad[truth]-=1
        return np.log(den).sum()-z[truth].sum()+x@x,X.T@grad+2*x
    result=minimize(loss,np.zeros(R),method='L-BFGS-B',jac=True,options={'maxiter':200,'ftol':1e-8})
    print('rank',result.message,result.nit)
    assert result.success
    return quant(result.x)

def quant(x):
    return np.clip(np.rint(S*x),-127,127).astype(np.int8)

def train_comma():
    data=list(samples('external',set(),{}))
    X=csr((comma(ctx,w) for ctx,w,_,_ in data),C)
    model=LogisticRegression(fit_intercept=False,max_iter=300,C=.6,tol=1e-6).fit(X,[c for _,_,c,_ in data])
    print('comma training',len(data),model.n_iter_)
    return quant(model.coef_[0])

def calc(rows,rank,prior):
    z=(design(rows)@rank)/S
    ptr=np.cumsum([0]+[len(r[3]) for r in rows])
    logits=np.full((len(rows),15),-np.inf)
    for i,(a,b) in enumerate(zip(ptr,ptr[1:])):
        logits[i,:b-a]=z[a:b]
    cp=csr((comma(ctx,w) for ctx,_,_,opts,_ in rows for w in opts),C)@prior
    cm=np.full_like(logits,-1e6)
    for i,(a,b) in enumerate(zip(ptr,ptr[1:])):
        cm[i,:b-a]=cp[a:b]
    return logits,cm

def decide(z,n,t):
    exp=np.exp(z[:,:n])
    j=exp.argmax(1)
    conf=exp.max(1)/np.maximum(exp.sum(1),1e-20)
    return np.where(conf>=t,j,0)

def gold(rows):
    return np.array([opts.index(w) if w in opts else -1 for _,w,_,opts,_ in rows]),np.array([c for _,_,c,_,_ in rows])

def cutoff(y,j,z,n):
    for t in np.arange(60,100)/100:
        a=decide(z,n,t)
        changed=a!=0
        gains=sum(changed&(a==y))
        losses=sum(changed&(y==0))
        if gains>=20 and gains>=.8*changed.sum() and losses<=.03*gains:return float(t)
    return 1.1

def ccut(logit,c,valid):
    for t in range(0,128):
        p=logit>=t
        if p.sum()>=20 and (valid&c)[p].mean()>=.97:return t
    return 100000

def report(rows,z,cm,n,t,tc):
    y,c=gold(rows)
    j=decide(z,n,t)
    ok=j==y
    add=cm[np.arange(len(y)),j]>=tc
    print('width gate N base covered changed fixed lost top1 TP FP FN joint pasted-wrong',
        n,t,len(y),sum(y==0),sum((y>=0)&(y<n)),sum(j!=0),sum(ok&(j!=0)),
        sum((j!=0)&(y==0)),sum(ok),sum(c&add),sum(~c&add),sum(c&~add),sum(ok&(add==c)),sum(add&~ok))

def evaluate(rank,prior):
    limits={}
    for prefix,part in [('d-','ldev'),('','test'),('','lfg')]:
        rows=read(prefix,{part})
        z,cm=calc(rows,rank,prior)
        y,c=gold(rows)
        print(part,'empty',sum(not r[3] for r in rows))
        for n in [3,10,15]:
            if prefix:
                t=cutoff(y,None,z,n)
                j=decide(z,n,t)
                tc=ccut(cm[np.arange(len(y)),j],c,j==y)
                limits[n]=(t,tc)
            t,tc=limits[n]
            report(rows,z,cm,n,t,tc)
            report(rows,z,cm,n,0,0)
        known=csr((comma(ctx,w) for ctx,w,_,_,_ in rows),C)@prior
        if prefix: manual=ccut(known,c,np.ones(len(y),bool))
        add=known>=manual
        print('manual',manual,sum(c&add),sum(~c&add),sum(c&~add))
        print('limits',limits)
    for ctx,w in [('Nie wiem','który'),('Zobaczymy','co'),('Czy ktoś pamięta','żeby'),('Myślę','że'),('Wiem','że'),('Wracam','ze'),('między miastem','a')]:
        print(ctx,w,int((csr([comma(ctx.split(),w)],C)@prior)[0]))
if __name__=='__main__':
    if '--fit-comma' in sys.argv:
        train_comma().tofile('comma.i8')
    if '--fit-rank' in sys.argv:
        train().tofile('rank.i8')
    if '--eval' in sys.argv:
        rank=np.fromfile('rank.i8',dtype='i1')
        prior=np.fromfile('comma.i8',dtype='i1')
        assert len(rank)==R and len(prior)==C
        Path('tiny-pl-v3.gz').write_bytes(gzip.compress(rank.tobytes()+prior.tobytes(),mtime=0))
        evaluate(rank,prior)
