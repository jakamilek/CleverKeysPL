"""Offline, bidirectional suggestion models. Use only UD Polish-LFG r2.17."""
from v3 import csr, quant
from sklearn.linear_model import LogisticRegression
from pathlib import Path
import numpy as np
import hashlib, gzip, re, json

N = 131072
LEX = set(line.split('\t')[0] for line in Path('lex.tsv').read_text().splitlines())
assert len(LEX)==205550
WORD = re.compile('[a-ząćęłńóśźż]+',re.I)
END = re.compile(r'[.!?…\n]+')
PAIRS = str.maketrans('aąeę','ąaęe')

def feats(words,i,ending):
    w=words[i]
    if ending: w=w[:-1]+w[-1].translate(str.maketrans('ąę','ae'))
    yield 'bias'
    yield 'w'+w
    yield 's'+w[-3:]
    yield 'f'+w[-1]
    yield 'p'+str(min(i,6))
    yield 'n'+str(min(len(words)-1-i,5))
    for j in [-3,-2,-1,1,2,3]:
        if not 0<=i+j<len(words):continue
        v=words[i+j]
        for tag in ('w'+v,'s'+v[-2:],'t'+v[-3:]):
            key=str(j)+tag
            yield key
            if abs(j)==1:
                yield key+'|'+w
                yield key+'|'+w[-1]
    if i and i+1<len(words):
        yield 'lr'+words[i-1]+'|'+words[i+1]

def rows(part,seen,ending):
    for line in Path(part+'.txt').read_text().splitlines():
        norm=' '.join(line.lower().split())
        if norm in seen:continue
        seen.add(norm)
        for sent in END.split(line):
            matches=list(WORD.finditer(sent))
            ws=[x[0].lower() for x in matches]
            for i,m in enumerate(matches):
                if not i or not m[0].islower():continue
                gap=sent[matches[i-1].end():m.start()]
                if gap not in (' ', ', '):continue
                w=ws[i]
                if ending:
                    if len(w)<3 or w[-1] not in 'aąeę' or w not in LEX or w[:-1]+w[-1].translate(PAIRS) not in LEX: continue
                yield ws,i,int(w[-1] in 'ąę' if ending else ',' in gap)

def fit(ending):
    seen=set()
    for part in ('external','ldev','lfg'):
        data=list(rows(part,seen,ending))
        X=csr((feats(ws,i,ending) for ws,i,y in data),N)
        Y=np.array([y for ws,i,y in data],dtype=bool)
        if part=='external':
            model=LogisticRegression(C=.55,max_iter=300,tol=1e-6,fit_intercept=False).fit(X,Y)
            coef=quant(model.coef_[0])
            assert model.n_iter_[0]<300
            print(part,ending,len(Y),sum(Y))
            continue
        scores=X@coef
        if part=='ldev':
            limit=10000
            for cut in range(1,151):
                chosen=np.abs(scores)>=cut if ending else scores>=cut
                if chosen.sum()>=30 and np.mean((scores[chosen]>0)==Y[chosen])>=(.986 if ending else .95):
                    limit=cut
                    break
        use=np.abs(scores)>=limit if ending else scores>=limit
        print(part,ending,len(Y),sum(Y),limit,use.sum(),sum(use&((scores>0)==Y)),sum(use&((scores>0)!=Y)))
    return coef,limit

if __name__=='__main__':
    assert hashlib.sha256(Path('external.txt').read_bytes()).hexdigest()=='67960b11888e0de9c628b6945b58fac37d8e95c43cdc4cdcd81c6733f7d42eca'
    assert hashlib.sha256(Path('ldev.txt').read_bytes()).hexdigest()=='0ad88c8464db164c8695b5a7e88308f7187e3efb03799150a8782f6567214627'
    a,ca=fit(False)
    b,cb=fit(True)
    stems=sorted(w for w in LEX if len(w)>=3 and w[-1] in 'ae' and w[:-1]+w[-1].translate(PAIRS) in LEX and WORD.fullmatch(w) and w.islower())
    import zlib,struct
    hashes=sorted({zlib.crc32(w.encode()) for w in stems})
    out=a.tobytes()+b.tobytes()+b''.join(struct.pack('>I',v) for v in hashes)
    Path('review.bin').write_bytes(gzip.compress(out,mtime=0))
    print(len(stems),len(hashes))
    for sent in ['Szybkość jest odpowiednia a interpunkcja całkiem dobra','między Warszawą a Krakowem','Myślę że znam','Zobaczymy co z tego będzie','Nie wiem który to numer','Piszę szybko ale niedokładnie','Rozmawiam z moją żoną','Co to za różnica','Moją praca jest ciekawa']:
        ws=sent.lower().split()
        print(sent,[(w,int((csr([feats(ws,i,False)],N)@a)[0]),int((csr([feats(ws,i,True)],N)@b)[0])) for i,w in enumerate(ws) if i])
