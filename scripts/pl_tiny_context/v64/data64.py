"""Public lowercased Polish words with a class after each word. No editor data."""
from pathlib import Path
import hashlib
import random
import re
import numpy as np
from check_commas61 import CASES

LABELS = '_,.?!'
pattern = re.compile(r'[a-ząćęłńóśźż]+(?:,? [a-ząćęłńóśźż]+){2,31}[.?]')
CHAT = [
    'Kiedy będziesz w domu?', 'Nie wiem, kiedy będziesz w domu.',
    'Czy ktoś może mi pomóc?', 'Powiedz mi, czy ktoś może mi pomóc.',
    'Wiem, że jutro przyjedziesz.', 'Wracam ze szkoły.',
    'Jeżeli skończysz wcześniej, daj znać, czy zdążysz na autobus.',
    'Nie wiem, czy wiesz, że sklep jest już zamknięty.',
    'Ten rower, który widzieliśmy wczoraj, jest już sprzedany.',
    'Czy człowiek, który do mnie dzwonił, podał swoje nazwisko?',
    'Było już późno, więc pojechaliśmy do domu.',
    'Nie mam pojęcia, dlaczego to tak długo trwa.',
    'Możesz mi powiedzieć, gdzie są klucze?',
    'Chciałem zapytać, czy dojechałeś na miejsce.',
    'Gdy wróciłem do domu, okazało się, że nie ma prądu.',
    'Siedzę w domu i czekam na kuriera.',
    'Sprawdzam, jak działa automatyczne wykrywanie błędów.',
    'Ciekawi mnie, jak będzie działać klawiatura po aktualizacji.',
    'Zobacz, kto przyszedł.', 'Kto przyszedł na spotkanie?',
    'Czy wiesz, co masz zrobić, kiedy dotrzesz na miejsce?',
    'Tam, gdzie kończy się chodnik, zaczyna się ścieżka.',
    'Chciałem wyjść, ale nie wiedziałem, czy będzie padać.',
    'Idę po chleb i mleko.'
]


def parse(line):
    tokens = line.lower().split()
    return tuple(t.rstrip(',.?') for t in tokens), tuple(
        LABELS.index(t[-1]) if t[-1] in ',.?' else 0 for t in tokens)


def source(name):
    raw = Path(name+'.conllu').read_bytes()
    lines = [s[9:] for s in raw.decode().splitlines() if s.startswith('# text = ')]
    digest = hashlib.sha256(('\n'.join(lines)+'\n').encode()).hexdigest()
    print('PL64 corpus', name, digest, len(lines))
    if name=='lfg-test':
        assert digest=='6aec784818c9877fd558a9551a686e7303e167b5dc7a258436540b4007c2b231'
    if name=='pdb-train':
        assert digest=='2962577ea44bd2ab9b1139e5d8ac047c9645cdf7d702e01041d5c07ffbc4f8d6'
    return [parse(s) for s in lines if pattern.fullmatch(s.lower())]


def build():
    rng = random.Random(641)
    seen = set()
    def take(rows,limit):
        rng.shuffle(rows)
        chosen = []
        for x,y in rows:
            if x not in seen:
                seen.add(x)
                chosen.append((x,y))
                if len(chosen)==limit:
                    break
        return chosen
    tests={'legacy':list(map(parse,CASES)), 'chat':list(map(parse,CHAT))}
    for group in tests.values():
        seen.update(x for x,y in group)
    pdb = source('pdb-test')
    lfg = source('lfg-test')
    tests['normal'] = take(lfg[:],450)
    tests['complex'] = take([(x,y) for x,y in pdb+lfg if 1 in y and len(x)>=7],300)
    tests['questions'] = take([(x,y) for x,y in pdb+lfg if y[-1]==3],120)
    assert len(tests['normal'])>=300 and len(tests['complex'])>=150
    def pairs(rows,limit):
        rows = list(rows)
        rng.shuffle(rows)
        return [(x+u,y+v) for (x,y),(u,v) in zip(rows[::2],rows[1::2])][:limit]
    def cuts(rows,limit):
        rows = list(rows)
        rng.shuffle(rows)
        out = []
        used = set()
        for x,y in rows:
            if len(x)<5: continue
            n=len(x)-rng.randint(1,min(3,len(x)-3))
            if x[:n] in used: continue
            out.append((x[:n],y[:n-1]+(0,)))
            used.add(x[:n])
            if len(out)==limit: break
        return out
    whole=tests['normal']+tests['complex']+tests['questions']
    tests['pair'] = pairs(whole,160)
    tests['pause'] = cuts(whole,360)
    seen.update(x for group in tests.values() for x,_ in group)
    dev = take(source('lfg-dev'),600)
    validation={'whole':dev,'pause':cuts(dev,300)}
    seen.update(x for x,y in validation['pause'])
    train = take(source('lfg-train'),4000)+take(source('pdb-train'),4000)
    # Train on short and multi-sentence messages as well as truncated inputs.
    train += [(x,y) for x,y in pairs(train,1200)+cuts(train,3200) if x not in seen]
    rng.shuffle(train)
    assert len(train)>7000
    assert not {x for x,y in train} & {x for g in [*validation.values(),*tests.values()] for x,y in g}
    print('PL64 split',len(train),{k:len(v) for k,v in tests.items()},
          hashlib.sha256(repr((train,validation,tests)).encode()).hexdigest())
    return train,validation,tests


def split(flat,rows):
    stops=np.cumsum([len(x) for x,_ in rows])
    assert len(flat)==stops[-1]
    return np.split(flat,stops[:-1])


def evaluate(name, outputs, validation, tests):
    # outputs in dev+test order, with probability for each class after each word.
    groups = list(validation.items())+list(tests.items())
    cursor=0
    results=[]
    for group,rows in groups:
        pred=outputs[cursor:cursor+len(rows)]
        cursor+=len(rows)
        assert all(p.shape==(len(x),5) and np.isfinite(p).all() for p,(x,_) in zip(pred,rows))
        results.append((group,rows,pred))
    assert cursor==len(outputs)
    # Gate chosen solely on truncated development sentences. A tied cutoff abstains.
    def confidence(p):
        c=int(p[-1].argmax())
        return float(p[-1,c]) if c in (2,3) else 0.
    scores=sorted([confidence(p) for p in results[1][2]],reverse=True)
    threshold=scores[int(len(scores)*0.02)]
    print('PL64 gate',name,threshold,len(scores))
    for group,rows,pred in results[2:]:
        # columns defined by HEADER below. Gold final mark never given to model.
        counts=np.zeros(len(HEADER),dtype=int)
        for (x,y),p in zip(rows,pred):
            out=p.argmax(axis=1)
            gold=np.asarray(y)
            a,b=gold[:-1],out[:-1]
            comma=a==1
            added=b==1
            ends=np.isin(a,[2,3])
            predicted=np.isin(b,[2,3,4])
            pick=int(out[-1])
            terminal=pick in (2,3,4)
            auto=confidence(p)>threshold
            # One injected redundant comma and one misplaced period per eligible
            # item, both at the first unmarked internal gap. Correct class is NONE.
            slot=np.flatnonzero(a==0)
            s=int(slot[0]) if len(slot) else None
            counts+=np.array([1,len(x),sum(comma),sum(comma & added),sum(added & ~comma),
                  int(np.array_equal(added,comma)),sum(ends),sum(ends & (a==b)),sum(predicted & ~ends),
                  int(y[-1]==2),int(y[-1]==2 and pick==2),int(y[-1]==3),int(y[-1]==3 and pick==3),
                  int(terminal),int(auto),int(auto and pick==y[-1]),int(np.array_equal(out,gold)),
                  int(s is not None),int(s is not None and b[s]==0),int(s is not None and added[s]),
                  int(s is not None and b[s]==2)],dtype=int)
        print('PL64 score',name,group,*counts)
        if group in ('legacy','chat'):
            print('PL64 examples',name,group,' '.join(''.join(LABELS[j] for j in p.argmax(1)) for p in pred))


HEADER='rows words commas commaHit commaExtra commaExact innerEnd innerHit innerExtra periods periodHit questions questionHit lastEnd gatedEnd gatedHit exact injected cleared keptComma keptPeriod'.split()
