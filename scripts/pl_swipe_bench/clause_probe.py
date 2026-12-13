"""Research-only left-context benchmark. No phone text, no model export."""
import os
for k in ('MKL_NUM_THREADS','OPENBLAS_NUM_THREADS','OMP_NUM_THREADS'): os.environ[k]='1'
from pathlib import Path
from collections import Counter,defaultdict
import re, json, time, sys, resource, hashlib, zipfile, struct
import numpy as np
from sklearn.feature_extraction import FeatureHasher
from sklearn.neural_network import MLPClassifier
from sklearn.linear_model import LogisticRegression

# Rebuild from # text records. Use lemma and POS only in TRAIN, never gold tags on test.
def prepare(pdb,lfg):
    freq=Counter()
    for part in ('train','dev','test','lfg'):
        src=Path(lfg)/'pl_lfg-ud-test.conllu' if part=='lfg' else Path(pdb)/f'pl_pdb-ud-{part}.conllu'
        with open(part+'.txt','w',encoding='utf8') as out:
            for line in src.read_text(encoding='utf8').splitlines():
                if line.startswith('# text = '):print(line[9:],file=out)
                if part=='train' and re.match(r'^\d+\t',line):freq['\t'.join(line.split('\t')[1:4])]+=1
    with open('tags.tsv','w',encoding='utf8') as out:
        for x,n in freq.items():print(x,n,sep='\t',file=out)
if len(sys.argv)==3:
    prepare(*sys.argv[1:])
    src=Path(sys.argv[2])/'pl_lfg-ud-train.conllu'
    Path('external.txt').write_text(''.join(l[9:]+'\n' for l in src.read_text().splitlines() if l.startswith('# text = ')))
lex=defaultdict(Counter)
for line in Path('tags.tsv').read_text().splitlines():
    w,l,p,c=line.split('\t')
    lex[w.lower()][l.lower(),p]+=int(c)
lex={w:c.most_common(1)[0][0] for w,c in lex.items()}
def tag(w):return lex.get(w,(w,'?'))
fold=str.maketrans('ąćęłńóśźż','acelnoszz')
pattern=re.compile(r'(?<=\s)(ze|że|żeby|zęby|czy|jak|kiedy|gdzie|dlaczego|aby)\b')
def examples(part,seen):
    vals=[]; total=0
    for s in Path(part+'.txt').read_text().splitlines():
        norm=' '.join(s.lower().split())
        if norm in seen:continue
        seen.add(norm);total+=1
        for match in pattern.finditer(s):
            before=s[:match.start()].rstrip()
            word=match[0]
            key=word.translate(fold)
            truth=before.endswith(',')
            left=before.removesuffix(',').rstrip().lower()[-63:]
            if not left:continue
            # 0 = no comma, 1 = comma. At prediction time only the folded key is known.
            vals.append((left,key,int(truth),word))
    print(part,total,len(vals),sum(r[2] for r in vals))
    return vals
seen=set()
train,dev,test,lfg=[examples(p,seen) for p in ['train','dev','test','lfg']]
that=set('wiem myślę sądzę czuję uważam widzę wierzę mówi powiedział powiedziała powiedziałem powiedziałam twierdzi przyznaję słyszałem słyszałam przypuszczam pamiętam rozumiem'.split())
wish=set('chcę chciałbym chciałabym proszę wolę'.split())
ask=set('sprawdź sprawdzę powiedz zapytaj pytam zapytał zapytała'.split())
def old(t,k):
    last=t.split()[-1] if t.split() else ''
    phrase=lambda p:t==p or t.endswith(' '+p)
    if k=='ze':return last in that or any(phrase(p) for p in ['mam nadzieję','okazuje się','wydaje mi się','cieszę się'])
    if k in ['zeby','aby']:return last in wish
    return (k=='czy' or k in ['kiedy','jak','gdzie','dlaczego']) and (phrase('nie wiem') or last in ask or phrase('zastanawiam się'))
def tokens(t):return re.findall(r'[^\W\d_]+|\d+|[^\w\s]',t)[-7:]
say=set('wiedzieć myśleć sądzić uważać widzieć wierzyć słyszeć mówić powiedzieć twierdzić przypuszczać pamiętać rozumieć informować uznać zapewniać przypominać odpowiadać zauważyć stwierdzić przyznać uważać przyznać podkreślić dodać zaznaczyć czuć ujawnić okazać udowodnić oznaczać dowiedzieć pokazać przypomnieć wyjaśnić podejrzewać zdradzić wynikać przekonać obawiać cieszyć sugerować wskazywać wspomnieć zdecydować przyznać'.split())
skip=set('mi ci mu jej nam wam im mnie to się też już wtedy wczoraj dziś dzisiaj jednak tylko chyba właśnie wyraźnie dobrze teraz wcześniej jeszcze zawsze nigdy przecież jasno'.split())
def head(ws):
    for w in ws[::-1][:4]:
        if w not in skip:return tag(w)[0]
    return ''
def morph(t,k):
    ws=tokens(t);h=head(ws);last=ws[-1] if ws else ''
    if k=='ze':
        if last in {'mimo','pomimo','chyba','dlatego','tyle','tylko','jako','zwłaszcza'}:return False
        return h in say or last in {'nadzieję','wiadomo','pewien','pewna','przekonany','przekonana','oczywiste','szkoda'} or t.endswith('wydaje mi się')
    if k in ['zeby','aby']:return h in ('chcieć','prosić','woleć','pragnąć','potrzebować','poprosić')
    return h in ('zapytać','pytać','sprawdzić','zastanawiać','wiedzieć','powiedzieć')
def features(t,k):
    ws=tokens(t)[::-1]
    f=['target='+k]
    for i,w in enumerate(ws[:5]):
        l,p=tag(w)
        a=[str(i)+'p'+p,str(i)+'l'+l,str(i)+'w'+w]
        if i<2:a+=['s'+str(i)+w[-j:] for j in (2,3,4)]
        f.extend(a)
        if i<3:f.extend(k+'|'+v for v in a)
    if ws:f.extend([k+'|head='+head(ws[::-1]),k+'|bi='+' '.join(ws[:2]),k+'|tags='+' '.join(tag(w)[1] for w in ws[:2])])
    return f
stats=defaultdict(Counter)
for t,k,y,_ in train:
    ws=tokens(t)
    for n in (1,2):stats[k,tuple(ws[-n:])][y]+=1
def ngram(t,k):
    ws=tokens(t)
    for n in (2,1):
        a=stats[k,tuple(ws[-n:])]
        if sum(a.values())>=2:return a[1]/sum(a.values())
    return 0.
vector=FeatureHasher(n_features=8192,input_type='string',dtype=np.float32)
def X(rows):return vector.transform(features(t,k) for t,k,_,_ in rows)
def Y(rows):return np.array([x[2] for x in rows])
x,y=X(train),Y(train)
mlp=MLPClassifier(hidden_layer_sizes=(24,),max_iter=45,alpha=.02,batch_size=128,random_state=243,early_stopping=True,n_iter_no_change=6)
lr=LogisticRegression(C=.7,max_iter=400)
for clf in (mlp,lr):clf.fit(x,y)
def proba(rows):
    x=X(rows)
    a=np.array([old(t,k) for t,k,_,_ in rows])
    b=np.array([morph(t,k) for t,k,_,_ in rows])
    n=np.array([ngram(t,k) for t,k,_,_ in rows])
    p=mlp.predict_proba(x)[:,1]
    q=lr.predict_proba(x)[:,1]
    return dict(ci243=a,morph=b,ngram=n,neural=p,linear=q,agreement=np.minimum(p,q),hybrid=np.where(b,(p+q+1)/3,(p+q)/3))
def metrics(rows,pred):
    y=Y(rows)>0
    tp=int(sum(pred&y)); fp=int(sum(pred&~y)); fn=int(sum(~pred&y))
    return [tp,fp,fn,round(tp/max(1,tp+fp),4),round(tp/max(1,tp+fn),4),sum(int(h and w=='ze') for h,(*_,w) in zip(pred,rows))]
def threshold(rows,p):
    choices=[]
    for cut in np.arange(50,101)/100:
        tp,fp,fn,pr,rec,_=metrics(rows,p>=cut)
        if pr>=.97 and tp>=20:choices.append((tp,-fp,cut))
    return float(max(choices)[2]) if choices else 1.01
cuts={k:threshold(dev,p) if k not in ('ci243','morph','ngram') else .99 for k,p in proba(dev).items()}
print('cuts',cuts)
for name,rows in [('dev',dev),('test',test),('lfg',lfg)]:
    print(name,'ze/że count',Counter(w for t,k,y,w in rows if k=='ze'))
    for k,p in proba(rows).items():
        sub=np.array([r[1]=='ze' for r in rows])
        print(k,metrics(rows,p>=cuts[k]),metrics([r for r in rows if r[1]=='ze'],(p>=cuts[k])[sub]))
probes=['powiedział mi','gdyby wiedział','miałaś nadzieję','myślę','wróciłem','rozmawiam','wraz','mimo','nie zgadzam się','powiedział mi, że gdyby wiedział','powiedział mi, że gdyby wiedział, że miałaś nadzieję']
for k,p in proba([(s,'ze',0,'') for s in probes]).items():print(k, np.round(p.astype(float),3))
print('iterations',mlp.n_iter_,'weights bytes',sum(a.nbytes for a in mlp.coefs_+mlp.intercepts_),lr.coef_.nbytes+lr.intercept_.nbytes)
for name,fn in [('morph',morph),('ngram',ngram),('mlp',lambda t,k:mlp.predict_proba(X([(t,k,0,'')]))),('lr',lambda t,k:lr.predict_proba(X([(t,k,0,'')])))]:
    times=[]
    for t,k,*_ in test*3:
        start=time.perf_counter_ns();fn(t,k);times.append(time.perf_counter_ns()-start)
    print(name,'median,p95 us',np.percentile(times[50:],[50,95])/1000)
print('whole process RSS max KiB',resource.getrusage(resource.RUSAGE_SELF).ru_maxrss)

# Separate portable candidate, evaluated with a mirrored parser and the actual Kotlin stem tables.
src=Path('PolishClause.kt').read_text()
forms,past,plural={},{},{}
for f,a,b,c in re.findall(r'register\(Frame\.(\w+), "(.*?)", "(.*?)", "(.*?)"\)',src):
    for lut,items in zip([forms,past,plural],[a,b,c]):lut.update(dict.fromkeys(items.split(),f))
sing,pl,bridge=[re.search('val '+name+r' = "(.*?)"',src)[1].split() for name in ('singularEnd','pluralEnd','bridge')]
plain=[({k.translate(fold):v for k,v in lut.items()},[s.translate(fold) for s in endings]) for lut,endings in [(past,sing),(plural,pl)]]
plain_forms={k.translate(fold):v for k,v in forms.items()}
def frame(w):
    if w in forms:return forms[w]
    for lut,ends in [(past,sing),(plural,pl)]:
        for e in ends:
            if w.endswith(e) and w[:-len(e)] in lut:return lut[w[:-len(e)]]
    if w.isascii():
        if w in plain_forms:return plain_forms[w]
        for lut,ends in plain:
            for e in ends:
                if w.endswith(e) and w[:-len(e)] in lut:return lut[w[:-len(e)]]
def portable(t,k):
    refl=hope=False
    q=k in ('czy','kiedy','jak','gdzie','dlaczego')
    for i,w in enumerate(t.split()[::-1][:5]):
        if not w.isalpha():return False
        if not i and w in ('nadzieję','nadzieje'):hope=True
        elif w in ('się','sie') and not refl:refl=True
        elif w not in bridge:
            f=frame(w)
            if hope:return not refl and f=='HAVE' and k=='ze'
            if refl:return (f=='APPEAR' and k=='ze') or (f=='REFLECT' and q)
            if f in ('KNOW','SAY','NOTICE'):return k=='ze' or q
            if f=='REPORT':return k=='ze'
            if f=='REQUEST':return k in ('zeby','aby')
            return f in ('ASK','VERIFY') and q
    return False
external=examples('external',seen)
for name,rows in [('dev',dev),('test',test),('lfg',lfg),('external',external)]:
    sel=np.array([r[1]=='ze' for r in rows])
    print('PORTABLE',name)
    scores=proba(rows)
    scores['portable']=np.array([portable(t,k) for t,k,_,_ in rows])
    for key,p in scores.items():
        pred=p>=cuts.get(key,.99)
        print(key,metrics(rows,pred),metrics([r for r in rows if r[1]=='ze'],pred[sel]))
    print('fp heads',Counter((t.split()[-1],w) for t,k,y,w in rows if not y and portable(t,k)))
print('probes portable',[portable(t,'ze') for t in probes])

print('Counterfactual only: strip punctuation and accents across the full prefix')
for name,rows in [('test',test),('external',external)]:
    stress=[(' '.join(tokens(re.sub(r'[^\w\s]',' ',t.translate(fold)))),k,y,w) for t,k,y,w in rows]
    print('stress',name,'portable',metrics(rows,np.array([portable(t,k) for t,k,_,_ in stress])))
    print('timing not comparable to Android; inputs only')
    for key in ['ci243','portable','ngram','neural']:
        chosen=([portable(t,k) for t,k,_,_ in rows] if key=='portable' else proba(rows)[key]>=cuts[key])
        errors=Counter(w for h,(*_,w) in zip(chosen,rows) if h and w in ('ze','zęby'))
        print('homographs',name,key,dict(errors))
print('test subsets use each matched lower-case word following whitespace; actual predictions not replayed')
