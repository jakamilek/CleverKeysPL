"""Research v2: fit a conditional distribution over (surface, comma) pairs."""
from tiny import samples, fold, features, matrix, score, dictionary
from teacher import queries
from pathlib import Path
from collections import defaultdict
import numpy as np
from scipy.optimize import minimize
from scipy.special import softmax
import json, hashlib, sys, time

freq = {w:int(f) for w,f in (s.split('\t') for s in Path('lex.tsv').read_text().splitlines())}

def tokens(ctx, w, j=None, group=()):
    f=features(ctx,w,'rank')
    f += ['h'+v.lower()+'|'+w for v in ctx[-6:-2]]
    if j is not None:
        same = w.translate(fold)==group[0].translate(fold)
        f+=['pos'+str(j),'posfreq'+str(j)+'/'+str(freq.get(w,0)//25),
            'same'+str(same)+str(j),'length'+str(len(w))+'/'+str(j),
            'freq'+str(freq.get(w,0)//10), 'case'+str(w.islower())+str(j)]
    return f

def read():
    splits=defaultdict(list)
    with open('decoded.tsv') as d,open('labels.jsonl') as lab:
        for i,(l,r) in enumerate(zip(lab,d,strict=True)):
            part,noise,ctx,w,c=json.loads(l)
            idx,_,*opts=r.split()
            assert int(idx)==i and 0<len(set(opts))==len(opts)<=3
            if len(opts)<3:
                print("incomplete",part,i)
                continue
            splits[part].append((ctx,w,c,tuple(opts)))
    return splits

def joint_rows(data):
    for ctx,_,_,opts in data:
        for j,w in enumerate(opts):
            base=tokens(ctx,w,j,opts)
            yield base
            yield base+['P']+['P:'+a for a in features(ctx,w,'comma')]

def objective(x,mat,y):
    # Groups are contiguous. Targets are distributions, including teacher probabilities.
    z=(mat@x).reshape(y.shape)
    p=softmax(z,axis=1)
    return -(y*np.log(p.clip(1e-100))).sum(), mat.T@(p-y).ravel()

def fit(data,teacher):
    rows=[r for r in data if r[1] in r[3]]
    X=matrix(joint_rows(rows))
    Y=np.eye(6)[[2*opts.index(w)+int(c) for _,w,c,opts in rows]]
    tasks=[(1.,X,Y)]
    if teacher:
        raw=Path('teacher.u8').read_bytes()
        qs=queries(Path('train.txt').read_text())
        assert len(raw)==len(qs)
        prob=np.frombuffer(raw,dtype='uint8')/255.
        T=matrix(tokens(ctx,w) for ctx,a,b in qs for w in (a,b))
        tasks.append((.6,T,np.column_stack([1-prob,prob])))
    def loss(x):
        val=x@x
        grad=2*x
        for weight,mat,y in tasks:
            a,b=objective(x,mat,y)
            val+=weight*a
            grad+=weight*b
        return val,grad
    result=minimize(loss,np.zeros(X.shape[1]),method='L-BFGS-B',jac=True,
                    options={'maxiter':160,'ftol':1e-7})
    print('fit',len(rows),teacher,result.nit,result.message,flush=True)
    return result.x.astype('<f4')

def probs(weights,rows):
    return softmax((matrix(joint_rows(rows))@weights).reshape(len(rows),-1,2),axis=(1,2))

def decisions(p,wcut,ccut):
    confidence=p.sum(axis=2)
    j=confidence.argmax(axis=1)
    j=np.where(confidence.max(axis=1)>=wcut,j,0)
    return j,p[np.arange(len(j)),j,1]>=ccut

def truth(data):
    return (np.array([opts.index(w) if w in opts else -1 for _,w,c,opts in data]),
            np.array([c for _,w,c,opts in data]))

def gates(data,p,strict=False):
    y,c=truth(data)
    wc=cc=1.1
    for v in np.arange(50,101)/100:
        j,_=decisions(p,v,1.1)
        change=j!=0
        fixed=(change & (y==j)).sum()
        lost=(change & (y==0)).sum()
        # Missing targets cannot be repaired. Keep the original absolute
        # precision gate as a control, then test a separate risk tradeoff.
        accept=(fixed>=25 and fixed>=.80*change.sum() and lost<=.02*fixed)
        if strict:
            accept=(change.sum()>=25 and fixed>=.95*change.sum())
        if accept:
            wc=float(v)
            break
    for v in np.arange(50,101)/100:
        j,a=decisions(p,wc,v)
        if a.sum()>=20 and (c[a] & (j[a]==y[a])).mean()>=.95:
            cc=float(v)
            break
    return wc,cc

def report(data,j,a,name):
    y,c=truth(data)
    ok=j==y
    print(name, 'N top1 missing fixed damaged TP FP FN joint-correct wrong-word-comma',
          len(y),ok.sum(),(y<0).sum(),(ok&(y!=0)).sum(),(~ok&(y==0)).sum(),
          (a&c).sum(),(a&~c).sum(),(~a&c).sum(),(ok&(a==c)).sum(),(a&~ok).sum())

def v1(data):
    from evaluate import predict
    out=[predict(ctx,opts) for ctx,_,_,opts in data]
    return np.array([r[3].index(o[0]) for r,o in zip(data,out)]),np.array([o[1] for o in out])

def select(weights,ctx,opts,limits,manual=False,manual_cut=None):
    if not ctx: return opts[0],False
    if manual:
        opts=opts[:1]
        if manual_cut is not None:
            limits=(limits[0],manual_cut)
    p=probs(weights,[(ctx[-24:],None,None,opts)])
    j,c=decisions(p,*limits)
    return opts[j[0]],bool(c[0] and ctx[-1].isalnum())

if __name__=='__main__':
    splits=read()
    for part in ('test','lfg'):
        rows=splits[part]
        report(rows,np.zeros(len(rows),int),np.zeros(len(rows),bool),part+' OpenSwipe')
        report(rows,*v1(rows),part+' v1')
    for teacher in [False,True]:
        if teacher and not Path("teacher.u8").exists():
            raise FileNotFoundError("Run unpack.py with the completed teacher job log")
        name='student' if teacher else 'plain'
        if '--reuse' in sys.argv and Path(name+'.f32').exists():
            weights=np.fromfile(name+'.f32',dtype='<f4')
        else:
            weights=fit(splits['train'],teacher)
            weights.tofile(name+'.f32')
        validation=probs(weights,splits['dev'])
        limits=gates(splits['dev'],validation)
        strict=gates(splits['dev'],validation,strict=True)
        print('strict',strict)
        print(name,limits,flush=True)
        for part in ('dev','test','lfg'):
            rows=splits[part]
            p=probs(weights,rows)
            report(rows,*decisions(p,0,.5),part+' '+name+' raw')
            report(rows,*decisions(p,*strict),part+' '+name+' strict')
            report(rows,*decisions(p,*limits),part+' '+name+' gated')
        for s,opts in [('Wracam',['że','ze']),('Myślę',['ze','że']),('Myję',['żeby','zęby']),
                       ('Zobaczymy',['co']),('Nie wiem',['który']),('Chyba',['jedynak','jednak']),
                       ('Zobaczymy co z tego',['bazie','będzie'])]:
            print(s,select(weights,s.split(),opts,limits))
        assert select(weights,['Myślę'],['ze','że'],limits,True)[0]=='ze'
        times=[]
        for ctx,w,c,opts in splits['test'][:1100]:
            start=time.perf_counter_ns()
            select(weights,ctx,opts,limits)
            times.append(time.perf_counter_ns()-start)
        print(name,'us',np.percentile(times[100:],[50,95])/1000)
