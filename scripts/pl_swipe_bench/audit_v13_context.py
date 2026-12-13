import hashlib, json, zipfile, struct, collections, sys
from pathlib import Path
b=Path(sys.argv[1]).read_bytes()
assert hashlib.sha256(b).hexdigest()=='9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1'
with zipfile.ZipFile(sys.argv[2]) as z:
    raw=z.read(next(x for x in z.namelist() if x.endswith('.json')))
assert hashlib.sha256(raw).hexdigest()=='f354ad5d59bb79bd279a92c0aca1188b8aca8ae64823728f736d7431f743cae9'
entries={x['surfaceKey'] for x in json.loads(raw)['entries']}
count,i,end=struct.unpack_from('<III',b,12)
words={}
for _ in range(count):
    n=int.from_bytes(b[i:i+2],'little')
    i+=2
    words[b[i:i+n].decode()]=b[i+n]
    i+=n+1
assert i==end and len(words)==count==205550 and len(entries)==115386
fold=str.maketrans('ąćęłńóśźż','acelnoszz')
groups=collections.defaultdict(list)
for w in words: groups[w.lower().translate(fold)].append(w)
amb={k:v for k,v in groups.items() if len({w.lower() for w in v})>1}
print('words, metadata, keys, case only',count,len(entries),len(groups),sum(len(v)>1 and k not in amb for k,v in groups.items()))
print('ambiguous, forms, sizes',len(amb),sum(map(len,amb.values())),collections.Counter(len(v) for v in amb.values()))
print('metadata',collections.Counter('all' if all(w in entries for w in v) else 'some' if any(w in entries for w in v) else 'none' for v in amb.values()))
for k in 'ze ja ta ma sa sad kat paczki laska moze morze lod lud je zeby bede moge chce droga dobra nowa praca mama szkole zrob cos juz sie cie nie ide jak czy gdyz ktory ktora tej swiat musi pan pani na po za wies domy dzieci tylko te moja twoja nasza kaze karze'.split():print(k,groups.get(k,[]))
if len(sys.argv)>3:
    Path(sys.argv[3]).write_text(json.dumps(amb,ensure_ascii=False,indent=1))

if len(sys.argv)>4:
    data=Path(sys.argv[4]).read_bytes()
    assert hashlib.sha256(data).hexdigest()=='873877188b7cfe3303e2cbff4198bd7a7ea8775ca1ddaca763777dd2cb6a9a4b'
    base=sorted(words,key=words.get)
    index={}
    for i in range(0,len(data),6):
        v=data[i:i+6]
        index[base[int.from_bytes(v[:3],'little')]]=(int.from_bytes(v[3:5],'little'),v[5])
    pairs=collections.Counter()
    for forms in amb.values():
        hits=[index[w] for w in forms if w in index and index[w][0]]
        for k,(g,m) in enumerate(hits):
            for h,n in hits[k+1:]:
                if g==h and not m&n: pairs[tuple(sorted([m,n]))]+=1
    print('same family, disjoint cases',sum(pairs.values()),pairs.most_common(10))
    print('suitable noun groups for gen/inst/loc/acc',*[len({g for g,m in index.values() if g and m & bit}) for bit in (2,16,32,8)])
