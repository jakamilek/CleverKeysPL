"""Reproducible, build-time Polish spelling assets. Python 3 standard library."""
from collections import Counter, defaultdict
from pathlib import Path
import array, gzip, hashlib, math, random, re, struct, subprocess, sys
from tempfile import TemporaryDirectory

ABC = 'abcdefghijklmnopqrstuvwxyząćęłńóśźż'
FOLD = str.maketrans('ąćęłńóśźż', 'acelnoszz')
TABLE = str.maketrans(ABC, ''.join(map(chr, range(1,len(ABC)+1))))
ROOT = Path('src/main/assets/pl_spell')
CORPUS = 'https://raw.githubusercontent.com/UniversalDependencies/UD_Polish-LFG/9a0be46202ce87f0a507f427c52594c863a197e2/pl_lfg-ud-'
SOURCE = 'https://download.sgjp.pl/morfeusz/20261213/sgjp-20261213.tab.gz'


def download(folder, name, url, digest):
    dest = folder / name
    subprocess.run(['curl','-fsSL','--retry','3','--max-time','140','--max-filesize',
                    '50000000',url,'-o',str(dest)], check=True)
    data = dest.read_bytes()
    actual = hashlib.sha256(data).hexdigest()
    if actual != digest:
        raise ValueError(f'Unexpected {name} revision')
    print('PL58', name, hashlib.sha256(data).hexdigest())
    return dest


CASES = {case: 1 << (11 + i) for i, case in enumerate('nom gen dat acc inst loc voc'.split())}


def morphology(tag, common):
    # Bits 8..23 share a terminal with the original spelling flags.
    # A union of possible readings, never a unique syntactic parse.
    t = tag.split(':')
    if t[0] == 'subst' and len(t) >= 4:
        cases = t[2].split('.')
        if not common:
            return (1 << 20) if 'voc' in cases else 0
        mask = 0
        for gender in t[3].split('.'):
            mask |= {'m': 256, 'f': 512, 'n': 1024}.get(gender[:1], 0)
        for case in cases:
            mask |= CASES.get(case, 0)
        return mask
    if not common:
        return 0
    return {'pcon': 1 << 18, 'pant': 1 << 18, 'adj': 1 << 19,
            'impt': 1 << 21, 'adv': 1 << 22, 'prep': 1 << 23}.get(t[0], 0)


def syntax(path, train):
    """Keep actual lemma links, which the union of form flags cannot recover."""
    # Only use the existing public training split. Keep the accusative
    # preference for animate nouns separate from the union of form flags.
    noun_counts = Counter(lemma.lower() for row in corpus(train)
                          for _,pos,_,lemma in row if pos == 'NOUN')
    # Limit modifiers to attested lemmas and the closed possessive class.
    modifiers = {lemma.lower() for row in corpus(train)
                 for _,pos,_,lemma in row if pos in ('ADJ','DET')}
    modifiers.update('mój twój nasz wasz swój'.split())
    agreement, past = defaultdict(dict), defaultdict(dict)
    objects, subjects = set(), set()
    places = set()
    travel = set("jechać pojechać dojechać przyjechać wyjechać lecieć polecieć wracać wrócić dotrzeć podróżować zmierzać".split())
    travel_forms = set()
    names, verbs = defaultdict(dict), defaultdict(dict)
    roles = {}
    # Semantic classes apply to whole paradigms. No surface-to-surface
    # replacement table. Only disambiguate candidates from the same stroke.
    groups = {
        'motion': 'padać spaść sypać prószyć lać siąpić kropić zacinać',
        'transfer': 'dać podać przekazać oddać wręczyć przynieść dostarczyć wrzucić przesłać wysłać',
        'message': 'pisać napisać odpisać zapisać wysłać odczytać przeczytać dyktować',
        'submit': 'złożyć składać wnieść rozpatrzyć podpisać przesłać odrzucić przyjąć zatwierdzić',
        'weather': 'deszcz śnieg grad mżawka ulewa krupa śnieżyca szron',
        'physical': 'ręka dłoń ramię noga piłka klucz torba kubek woda butelka książka talerz kurtka',
        'document': 'podanie wniosek prośba skarga dokument pozew zaświadczenie reklamacja pismo',
        'text': 'książka wiadomość list tekst odpowiedź email wiersz artykuł notatka zdanie słowo',
    }
    by_lemma = defaultdict(set)
    for group, words in groups.items():
        for lemma in words.split():
            by_lemma[lemma].add(group)
    accepted = re.compile('['+ABC+']{3,40}').fullmatch
    def add(row, key, value):
        if key not in row:
            row[key] = value
        elif row[key] != value:
            row[key] = None
    pairs = {}
    with gzip.open(path, 'rt', encoding='utf-8-sig') as source:
        for line in source:
            fields = line.rstrip('\n').split('\t', 3)
            if len(fields) < 3:
                continue
            word, ident, tag = fields[:3]
            if tag.startswith('adj:sg:') and ident.split(':')[0] in modifiers:
                _,_,cases,genders,degree,*_ = tag.split(':')
                if degree == 'pos' and accepted(word):
                    for case in cases.split('.'):
                        for gender in genders.split('.'):
                            slot = case + gender[0]
                            if slot in ('nomm','nomf','nomn','accf','instf'):
                                add(agreement[ident],slot,word)
                continue
            if not tag.startswith(('subst:', 'fin:', 'praet:', 'inf:')):
                continue
            lemma = ident.split(':')[0]
            if not accepted(word.lower()):
                continue
            if tag.startswith('praet:') and word.islower() and lemma.islower():
                _,number,genders,aspect,*_ = tag.split(':')
                row = past[ident,aspect]
                for gender in genders.split('.'):
                    add(row,number + ('p' if gender == 'm1' else gender[0] if number == 'sg' else 'o'),word)
            if tag.startswith('subst:pl:') and word.islower() and lemma.islower():
                _,_,cases,genders,*_ = tag.split(':')
                if 'nom' in cases.split('.'):
                    for gender in genders.split('.'):
                        add(pairs,'P'+word,'p' if gender == 'm1' else gender[0])
            if tag.startswith('subst:sg:') and word.islower() and lemma.islower():
                _,_,cases,gender,*_ = tag.split(':')
                readings = cases.split('.')
                if 'nom' in readings and noun_counts[lemma]:
                    subjects.add(word)
                if ('acc' in readings and gender in ('m1','m2') and
                        lemma != word and noun_counts[lemma] >= 2):
                    objects.add(word)
            if lemma in travel and word.islower() and tag.startswith(('fin:', 'praet:', 'inf:')):
                travel_forms.add(word)
            if lemma in by_lemma and word.islower():
                roles.setdefault(word, set()).update(by_lemma[lemma])
            if tag.startswith('subst:sg:') and word.istitle() and lemma.istitle():
                if len(fields) == 4 and 'geograf' in fields[3]:
                    places.add(ident)
                for case in tag.split(':')[2].split('.'):
                    if case in ('nom','gen','loc'):
                        add(names[ident], case, word.lower())
            if tag.startswith('fin:') and ':ter:' in tag and word.islower():
                add(verbs[ident], tag.split(':')[1], word)
    for row in agreement.values():
        values = [row.get(k) for k in ('nomm','nomf','nomn','accf','instf')]
        if all(values):
            for word in set(values):
                add(pairs,'Q'+word,','.join(values))
    for row in past.values():
        if row.get('plp') and row.get('plo'):
            for k,word in row.items():
                if k.startswith('sg') and word:
                    add(pairs,'B'+word,row['plp']+','+row['plo'])
    print('CK617 paradigms',len(pairs),{k:pairs.get(k) for k in
          ('Qmoja','Qdobra','Qpiękny','Pksiążki','Pdzieci','Puczniowie','Bposzedł')})
    for table, a, b, prefix in ((names,'nom','gen','G'),(names,'nom','loc','L'),(verbs,'sg','pl','V')):
        for ident, row in table.items():
            if row.get(a) and row.get(b):
                add(pairs, prefix+row[a], row[b])
                if prefix in ('G','L') and row[a] != row[b] and len(row[a]) >= 6 and ident in places:
                    pairs['C'+prefix+row[b]] = '1'
                    if prefix == 'G':
                        pairs['D'+row[a]] = '1'
    pairs.update(('A'+word, '1') for word in objects - subjects)
    print('CK616 supported accusatives',len(objects-subjects),
          'control', {w:(w in objects, w in subjects, noun_counts[w]) for w in ('kot','kota','mama')})
    pairs.update(('J'+word, '1') for word in travel_forms)
    pairs.update(('R'+key, ','.join(sorted(value))) for key,value in roles.items())
    # Sorted lines let Android look up a key without allocating a large map.
    data = ''.join(key+'\t'+value+'\n' for key,value in sorted(pairs.items())
                   if value and key[1:] != value).encode('utf-8')
    print('CK615 inflection',len(data),hashlib.sha256(data).hexdigest(),
          {k:pairs.get(k) for k in ('Gwarszawa','Lwarszawa','CLwarszawie','Vbawi','Rpadał','Rpodał','Rdeszcz','Rpodanie')})
    (ROOT/'syntax615.tsv').write_bytes(data)


def dictionary(path):
    # Alphabet codes are 1..35. Terminal flags distinguish common nouns
    # and infinitives. All other readings still protect valid spellings.
    forms = {}
    notice = []
    accepted = re.compile('['+ABC+']{3,48}').fullmatch
    with gzip.open(path, 'rt', encoding='utf-8-sig') as source:
        for line in source:
            fields = line.rstrip('\n').split('\t', 3)
            if len(fields) < 3:
                if not forms:
                    notice.append(line)
                continue
            word, lemma, tag = fields[:3]
            lower = word.lower()
            if not accepted(lower):
                continue
            flags = 1 | morphology(tag, word == lower)
            if word == lower:
                flags |= 8
                if tag.startswith('subst:'):
                    flags |= 2
                    if tag.startswith('subst:sg:'):
                        flags |= 16
                    if tag.startswith('subst:pl:'):
                        flags |= 32
                if tag.startswith('inf:'):
                    flags |= 4
                if tag.startswith(('fin:sg:', 'praet:sg:', 'bedzie:sg:')):
                    flags |= 64
                if tag.startswith(('fin:pl:', 'praet:pl:', 'bedzie:pl:')):
                    flags |= 128
            forms[lower] = forms.get(lower,0) | flags
    note = ''.join(notice)
    print('PL58 header',repr(note[:220]),len(note))
    assert 2_000_000 < len(forms) < 8_000_000
    print('PL58 forms',len(forms),[(w,forms.get(w)) for w in
        'pomoc pomóc kutry który różnie rośnie grzyb gzyb żółti żółty rzaba ktury podpowiedziami odpowiedziałbym'.split()])
    from spelling57 import GROUPS
    for name, group in GROUPS.items():
        print('PL58 SGJP', name, sum(w.lower() in forms for w in group),'/',len(group),
              [w for w in group if (w.lower() in forms) == (name=='errors')])
    # SGJP does not list every surface token. Protect frequent whole
    # lower-case tokens in independent training sentences, e.g. clitics.
    tokens = Counter()
    for line in set(Path(path.parent/'train').read_text().splitlines()):
        if line.startswith('# text = '):
            for w in re.findall(r'\b['+ABC+r']{3,48}\b',line[9:]):
                if w not in forms:
                    tokens[w] += 1
    supplement = sorted(w for w,n in tokens.items() if n>=4)
    print('PL58 exact-only supplement',len(supplement),supplement[:30])
    (ROOT/'exact.txt').write_text(''.join(w+'\n' for w in supplement),encoding='utf-8')
    # Audit coverage by token type on the public LFG development set.
    eligible = Counter()
    unknown = Counter()
    for sentence in Path(path.parent/'dev').read_text().split('\n\n'):
        for line in sentence.splitlines():
            if line.startswith('# text = '):
                for w in re.findall('[a-ząćęłńóśźż]{3,48}',line[9:].lower()):
                    eligible[w] += 1
                    if w not in forms:
                        unknown[w] += 1
    print('PL58 dev gaps',sum(eligible.values()),sum(unknown.values()),unknown.most_common(24))
    # Sorted incremental minimal acyclic automaton. Each node is one header
    # (terminal flags and out-degree) followed by sorted 6-bit letter edges.
    rows = sorted((w.translate(TABLE).encode('ascii'),v) for w,v in forms.items())
    del forms
    output = array.array('I')
    nodes = {}
    stack = [[]]
    last = b''
    def shrink(n):
        while len(stack)>n+1:
            edges = stack.pop()
            key = tuple(edges)
            addr = nodes.get(key)
            if addr is None:
                addr = len(output)
                assert addr < 1<<26
                nodes[key] = addr
                output.append((edges[0]<<8) | (len(edges)-1))
                output.extend(edges[1:])
            stack[-1].append((addr<<6) | last[len(stack)-1])
    stack[0].append(0)
    for word, flags in rows:
        k = 0
        while k < min(len(last),len(word)) and last[k]==word[k]:
            k += 1
        shrink(k)
        for _ in range(k,len(word)):
            stack.append([0])
        stack[-1][0] = flags
        last = word
    shrink(0)
    root = len(output)
    output.append(len(stack[0])-1)
    output.extend(stack[0][1:])
    if sys.byteorder != 'little':
        output.byteswap()
    data = struct.pack('<4sII', b'PL58',len(rows),root)+output.tobytes()
    print('PL58 compressed index',len(nodes)+1,'nodes',len(data),'bytes',hashlib.sha256(data).hexdigest())
    if hashlib.sha256(data).hexdigest() != '6c3b352ee1cd1b5ebaf70b009dac41458e7b6489d277435ddc21b61afbf7bb83':
        raise ValueError('Unexpected SGJP morphology index')
    (ROOT/'forms.ck58').write_bytes(data)
    if not ('Saloni' in note and ('BSD' in note or 'MERCHANTABILITY' in note or 'GWARANCJI' in note)):
        raise ValueError('Missing SGJP copyright or conditions')
    (ROOT/'NOTICE-SGJP.txt').write_text('SGJP 20261213\n'+SOURCE+'\n'+note,encoding='utf-8')


def corpus(path):
    seen = set()
    for entry in path.read_text().split('\n\n'):
        rows = [line.split('\t') for line in entry.splitlines() if line.split('\t')[0].isdigit()]
        words = tuple(r[1].lower() for r in rows)
        if not rows or words in seen:
            continue
        seen.add(words)
        yield [(w, r[3], r[5], r[2]) for w,r in zip(words,rows)]


def label(pos, morph):
    if pos == 'NOUN':
        return 0
    if 'VerbForm=Inf' in morph:
        return 1
    if pos in ('DET','ADJ','PRON') and ('PronType=Int' in morph or 'PronType=Rel' in morph):
        return 2
    return -1


def features(seq,i,types):
    yield 'b'
    for side in (-1,1):
        history = ''
        for d in range(1,4):
            j = i+side*d
            w = seq[j] if 0<=j<len(seq) else '#'
            if w in '.?!…':
                w = '#'
            t = types.get(w,w if w in ('#',',') else '_')
            pos = str(d*side)
            yield pos+'w'+w
            yield pos+'t'+t
            if len(w)>=3:
                yield pos+'s'+w[-2:]
            history += '/'+t
            if d>1:
                yield pos+'h'+history
            if w=='#':
                break


def continuations(train):
    # Derive short Polish continuations from the already pinned training split.
    # Do not train across punctuation or include the dev set.
    table = defaultdict(Counter)
    for row in train:
        before = []
        for word,pos,_,_ in row:
            if pos == "PROPN" or not 1 <= len(word) <= 32 or not set(word) <= set(ABC):
                before.clear()
                continue
            for n in (1,2):
                if len(before) >= n and word != before[-1]:
                    table[" ".join(before[-n:])][word] += 1
            before.append(word)
    with (ROOT/"next.tsv").open("w",encoding="utf-8") as out:
        for key in sorted(table):
            best = [w for w,n in table[key].most_common(4) if n >= 2]
            if best:
                print(key,*best,sep="\t",file=out)


def fit(train,dev):
    types = defaultdict(Counter)
    alternatives = Counter()
    for row in train:
        for w,pos,morph,lemma in row:
            y = label(pos,morph)
            if y==2 and len(w)>=4:
                alternatives[w] += 1
            types[w]['INF' if y==1 else pos] += 1
    types = {w:c.most_common(1)[0][0] for w,c in types.items() if sum(c.values())>=2 and w.isalpha()}
    types[','] = ','
    alternatives = sorted(w for w,n in alternatives.items() if n>=2 and w.isalpha())
    print('PL58 possible pronouns',alternatives)
    def examples(rows):
        for row in rows:
            seq = [w for w,*_ in row]
            for i,(w,pos,morph,_) in enumerate(row):
                y = label(pos,morph)
                if y>=0:
                    yield tuple(features(seq,i,types)),y
    cases = list(examples(train))
    freq = Counter(f for fs,y in cases for f in fs)
    weights = {f:[0.0]*3 for f in sorted(freq) if freq[f]>=3}
    samples = [([weights[f] for f in fs if f in weights],y) for fs,y in cases]
    rng = random.Random(58)
    for rate in (.09,.07,.05,.04,.03,.02,.01,.005):
        rng.shuffle(samples)
        for vectors,y in samples:
            a,b,c = (math.exp(sum(v[k] for v in vectors)) for k in range(3))
            s = a+b+c
            u,v,t = rate*((y==0)-a/s),rate*((y==1)-b/s),rate*((y==2)-c/s)
            for x in vectors:
                x[0] += u
                x[1] += v
                x[2] += t
    weights = {f:[round(100*(b-a)),round(100*(c-a))] for f,(a,b,c) in weights.items()}
    def scores(fs):
        fs = tuple(fs)
        return [sum(weights[f][k] for f in fs if f in weights) for k in range(2)]
    valid = [(scores(fs),y) for fs,y in examples(dev)]
    for k in range(2):
        for cutoff in (100,200,300,400):
            pred = Counter(y for s,y in valid if s[k]>=cutoff and s[k]>s[1-k])
            print('PL58 development',k+1,cutoff,dict(pred))
    for s in ['Czy ktoś może mi pomoc?', 'Czy ktoś może mu pomoc?', 'Chcę ci pomoc.',
              'Czy możesz mi pomoc?', 'Dziękuję za pomoc.', 'To wielka pomoc.',
              'Potrzebna jest pomoc.', 'Proszę o pomoc.', 'Kutry wróciły do portu.',
              'Te kutry są duże.', 'Nie wiem, kutry wybrać.', 'Człowiek, kutry tu mieszka.',
              'Kutry z nich jest lepszy?', 'Kutry to numer?', 'W porcie stoją kutry.', 'Nie wiem, kutry jest lepszy.', 'Pociąg, kutry jedzie do domu.', 'Powiedz, kutry mam wybrać.', 'Czy ktoś może nam pomoc?', 'Nie wiem, czy ktoś może mi pomoc.', 'Czy możesz pomoc?', 'Chciałbym ci pomoc.', 'Chcę pomoc.', 'Dziękuję za pomóc.', 'Zobaczyłem kutry rybackie.']:
        seq = re.findall(r'[a-ząćęłńóśźż]+|[,.!?]',s.lower())
        i = next(i for i,w in enumerate(seq) if w in ('pomoc','pomóc','kutry'))
        print('PL58 sample',s,scores(features(seq,i,types)))
    with (ROOT/'context.tsv').open('w',encoding='utf-8') as out:
        for word in alternatives:
            print('A',word,file=out,sep='\t')
        for w,t in sorted(types.items()):
            print('T',w,t,file=out,sep='\t')
        for f,(x,y) in weights.items():
            print('W',f,x,y,file=out,sep='\t')
    print('PL58 model',len(samples),'training targets',len(valid),'dev targets',
          (ROOT/'context.tsv').stat().st_size,'bytes')


if __name__ == '__main__':
    ROOT.mkdir(exist_ok=True,parents=True)
    with TemporaryDirectory() as tmp:
        folder = Path(tmp)
        train = download(folder,'train',CORPUS+'train.conllu','ac2ca65589af5789d2f18255fd80bb5cd07a7b278179e62165f1cf65bfc9acc2')
        dev = download(folder,'dev',CORPUS+'dev.conllu','70cd9b0b6360caa806e4c9380cdb5201f7419038832bf9d080051d4a143b1443')
        continuations(corpus(train))
        fit(list(corpus(train)),list(corpus(dev)))
        source = download(folder,'sgjp.gz',SOURCE,'756a395fe4ad771ad76eb2de8066010af304da15e3c85aa67003090c80af15f9')
        syntax(source, train)
        dictionary(source)
