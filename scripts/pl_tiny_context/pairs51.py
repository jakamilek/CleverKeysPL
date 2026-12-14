from v5 import *
from collections import defaultdict, Counter
weights=np.frombuffer(gzip.decompress(Path('v5.bin').read_bytes()),dtype=np.int8).reshape(3,N)
seen=set()
for p in ['external','ldev','lfg','test']:
    ss=list(sentences(p,seen))
    if p=='external':continue
    for full in [True,False]:
        a=[(s,t if full else t[:-1]) for s,t in ss if s.endswith(('.','?')) and len(t)>=(3 if full else 4)]
        x,y=[csr((end(t,k) for s,t in a),N)@weights[k] for k in (0,1)]
        m=(x<16)&(x>=8)&(y>=32)
        print(p,full,'new',sum(m),sum(m & [s.endswith('?') for s,_ in a]))
def scores(s):return {v.rsplit(':',1)[0]:int(v.rsplit(':',1)[1]) for v in s.split()}
index=defaultdict(set)
for p in ['test','lfg']:
 for line in Path(p+'.txt').read_text().splitlines():
    for sent in re.split(r'[.!?…]',line):
        ws=WORD.findall(sent.lower())
        for i in range(1,len(ws)-1):
            index[p,tuple(ws[max(0,i-2):i+1])].add(tuple(ws[i+1:i+3]))
counts=Counter()
out=open("pairs51.tsv","w")
for record,line in zip(open('m-meta'),open('point.tsv'),strict=True):
    part,ctx,w,_=record.rstrip('\n').split('\t')
    _,gs,hs=line.rstrip('\n').split('\t')
    g,h=scores(gs),scores(hs)
    left=WORD.findall(ctx.lower())[-2:]
    right=index[part,tuple(left+[w])]
    if not h or len(right)!=1 or not left:continue
    word=next(iter(h))
    if not word.islower() or len(word)<3:continue
    opts=[word]+[v for v in list(h)[1:5] if v.islower() and len(v)>=3]
    if len(opts)<2:continue
    counts['eligible']+=1
    print(" ".join(left),word," ".join(next(iter(right))),w,gs,hs,sep="\t",file=out)
    ws=left+[word]+list(next(iter(right)))
    z=csr([alt(ws,len(left),v) for v in opts],N)@weights[2]
    j=z.argmax()
    if j==0 or z[j]-z[0]<96 or z[j]-max(np.delete(z,j))<24:continue
    v=opts[j]
    kind='gain' if v==w else 'loss' if word==w else 'other'
    counts['v5',kind]+=1
    if h[v]>0 and h[word]-h[v]<=84 and g.get(v,0)>0 and g.get(word,0)<=2*g[v]:
        counts['gates',kind]+=1
        updated=ws.copy()
        updated[len(left)]=v
        def total(a):
            return sum(csr([alt(a,i,t) for i,t in enumerate(a)],N)@weights[2])
        if total(updated)>total(ws):counts['v51',kind]+=1
print(counts)
