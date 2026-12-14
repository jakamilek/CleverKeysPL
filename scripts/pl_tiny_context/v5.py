from review_fit import WORD,feats as review_features,rows,LEX
from v3 import *
import re
N=65536
def end(ws,q):
    f=['b','n'+str(min(len(ws),10))]
    for i,w in enumerate(ws[:3] if q else ws[-3:][::-1]):
        f += [str(i)+v for v in ['w'+w,'s'+w[-3:],'t'+w[-2:],'f'+w[-1]]]
    if q:f+=['a'+w for w in ws[:8]]
    return f
def alt(ws,i,w):
    f=['b','w'+w,'a'+w[-3:],'n'+str(min(10,len(w)))]
    for j in (-2,-1,1,2):
        if not 0<=i+j<len(ws):continue
        v=ws[i+j]
        for a in ('w'+v,'s'+v[-2:]):
            for b in ('w'+w,'s'+w[-2:],'t'+w[-3:],'f'+w[-1]):f.append(str(j)+a+'|'+b)
    return f
def sentences(p,seen):
    for line in Path(p+'.txt').read_text().splitlines():
        norm=' '.join(line.lower().split())
        if norm in seen:continue
        seen.add(norm)
        ws=WORD.findall(norm)
        if len(ws)>=2:yield norm,ws
def data(p,seen,k):
    if k==2:
        opts={}
        for ctx,w,_,o,_ in read({'external':'l-','ldev':'d-','lfg':''}[p],{p}):
            left=WORD.findall(' '.join(ctx).lower())
            if left:opts[tuple(left[-2:]+[w.lower()])]=o
    for line,ws in sentences(p,seen):
        if k==2:
            for i,w in enumerate(ws):
                if not i or len(w)<3:continue
                o=opts.get(tuple(ws[max(i-2,0):i+1]),[])
                other=next((v for v in o[:5] if v!=w and v.islower() and len(v)>=3 and v in LEX),None)
                if other:
                    yield alt(ws,i,w),1
                    yield alt(ws,i,other),0
        elif line.endswith(('.','?')):
            yield end(ws,k==1),int(k==0 or line.endswith('?'))
            if k==0 and len(ws)>3:
                yield end(ws[:-1],False),0
                yield end(ws[:len(ws)//2],False),0
def fit(k):
    seen=set()
    for p in ['external','ldev','lfg']:
        a=list(data(p,seen,k))
        x=csr((f for f,y in a),N)
        y=np.array([y for f,y in a])
        if p=='external':
            model=LogisticRegression(C=.55,max_iter=300,fit_intercept=False).fit(x,y)
            weights=quant(model.coef_[0])
        z=x@weights
        if k==2:z=z[::2]-z[1::2]
        print(k,p,len(z),[(t,int(sum(z>=t)),int(sum(z<=-t)) if k==2 else int(sum((z>=t)&(y==0)))) for t in (0,8,16,24,32,48,64)])
    return weights
if __name__=='__main__':
    a,b,c=[fit(i) for i in range(3)]
    Path('v5.bin').write_bytes(gzip.compress(a.tobytes()+b.tobytes()+c.tobytes(),mtime=0))
    for s in ['Kiedy będziesz w domu','Nie wiem kiedy będziesz w domu','Czy ktoś może mi pomóc','Jutro będę w pracy','Szybkość jest dobra a interpunkcja całkiem dobra','Nie wiem','Myślę że','Powiedz czy wiesz co jest grane','Sprawdzam jak działa nowa wersja']:
        ws=s.lower().split()
        print(s,[int((csr([end(ws,q)],N)@v)[0]) for q,v in enumerate([a,b])])
    w=np.frombuffer(gzip.decompress(Path('review.bin').read_bytes())[:262144],dtype=np.int8)
    for k in [0,1]:
        seen=set()
        for p in ['external','ldev','lfg']:
            a=list(rows(p,seen,k))
            if p=='external':continue
            z=csr((review_features(ws,i,k) for ws,i,y in a),131072)@w[k*131072:(k+1)*131072]
            y=np.array([y for ws,i,y in a])
            for t in ([0,4,8,12] if not k else [30,36,40,47]):
                mask=(abs(z) if k else z)>=t
                print(k,p,t,sum(mask),sum(mask & ((z>=0)!=y)))
