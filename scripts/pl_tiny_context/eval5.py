from v5 import *
w=np.frombuffer(gzip.decompress(Path('v5.bin').read_bytes()),dtype=np.int8).reshape(3,N)
seen=set()
for p in ['external','ldev','lfg']:
    ss=list(sentences(p,seen))
    if p=='external':continue
    for full in [True,False]:
        a=[(s,t if full else t[:-1]) for s,t in ss if s.endswith(('.','?')) and len(t)>=(3 if full else 4)]
        x,y=[csr((end(t,k) for s,t in a),N)@w[k] for k in (0,1)]
        for t in (0,8,16):
            act=(x>=t)&((y>=8)|(y<=-16))
            print(p,full,t,len(a),sum(act),sum(act & ((y>=8)==[s.endswith('?') for s,_ in a])))
    d=list(data(p,set(),2))
    z=csr((f for f,y in d),N)@w[2]
    diff=z[::2]-z[1::2]
    print('pair',len(diff),sum(diff>=96),sum(diff<=-96))
for s,a in [('nie wiem co to znaczy','wiem'),('rozmawiam z moją żoną','moją'),('nie wiem czy to prawda','wiem'),('to nie jest takie proste','jest'),('czy ktoś może mi pomóc','może')]:
    words=s.split();i=words.index(a)
    for other in ['wiec','wieś','moje','może','jemy','jego','jedz','morze','wiersz','moim','moja','wiem','żeby','wielu']:
        v=csr([alt(words,i,x) for x in [a,other]],N)@w[2]
        if v[0]-v[1]>=96:print(s,a,other,v);break
