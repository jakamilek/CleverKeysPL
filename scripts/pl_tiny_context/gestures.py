"""Reproducible proxy gestures for the real OpenSwipe decoder, before Hybrid voting."""
from tiny import samples, fold
from pathlib import Path
import math, random, re, struct, hashlib, json
keys = {}
for r,(row,start) in enumerate([('qwertyuiop',50),('asdfghjkl',100),('zxcvbnm',200)]):
    for i,k in enumerate(row):
        keys[k]=(start+100*i,(r+.5)*400/3)
with open('keys.tsv','w') as f:
    print('letter\tcx\tcy\thalf_w\thalf_h',file=f)
    for k,(x,y) in sorted(keys.items()):
        print(k,x/1000,y/400,.05,1/6,sep='\t',file=f)
b=Path('dictionary.bin').read_bytes()
assert hashlib.sha256(b).hexdigest()=='9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1'
n,i,end=struct.unpack_from('<III',b,12)
lex={}
for _ in range(n):
    k=int.from_bytes(b[i:i+2],'little')
    i+=2
    lex[b[i:i+k].decode()]=b[i+k]
    i+=k+1
assert i==end and len(lex)==205550
with open('lex.tsv','w') as f:
    for w in sorted(lex,key=lex.get):
        print(w,max(1,255-lex[w]),sep='\t',file=f)
def trace(word, noise):
    shift = [rng.gauss(0, noise*0.4) for _ in range(2)]
    targets = [[c + shift[j] + rng.gauss(0, noise) for j, c in enumerate(keys[ch])]
               for ch in word.translate(fold)]
    pts = [targets[0]]
    speed = rng.uniform(24, 55)
    for a, b in zip(targets, targets[1:]):
        steps = max(3, round(math.dist(a, b) / speed))
        for t in range(1, steps+1):
            pts.append([x+(y-x)*t/steps for x, y in zip(a, b)])
    for _ in range(2):
        pts = [pts[0]] + [[(a+2*b+c)/4 for a,b,c in zip(*pts[i-1:i+2])]
                          for i in range(1, len(pts)-1)] + [pts[-1]]
    return " ".join(f"{x:.3f} {y:.3f} {i*12}" for i, (x,y) in enumerate(pts))
seen=set()
with open('traces','w') as out,open('labels.jsonl','w') as labels:
    idx=0
    for part,size in [('train',36000),('dev',5500),('test',5500),('lfg',3000)]:
        rng=random.Random('v2-'+part)
        pool=[(ctx,w,c) for ctx,w,c,_ in samples(part,seen,{}) if w in lex
              and re.fullmatch('[a-z]{2,20}',w.translate(fold)) and len(set(w.translate(fold)))>1]
        for ctx,w,c in rng.sample(pool,min(size,len(pool))):
            level=rng.choice([12,21,30,39])
            print(idx,trace(w,level),file=out)
            print(json.dumps([part,level,ctx,w,c],ensure_ascii=False),file=labels)
            idx+=1
