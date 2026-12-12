"""Generate v13-only SGJP case masks for existing decoder keys, without corpus data."""
from collections import Counter, defaultdict
from hashlib import sha256
from pathlib import Path
from importlib.metadata import version
import sys
import morfeusz2

LEX = 'a747573373f8f03d7d06f099b9cb88cb52ea4ef60361859ff4d47bd938229bc2'
BITS = {name: 1 << i for i, name in enumerate('nom gen dat acc inst loc voc'.split())}


def build(lex, dest):
    if sha256(lex.read_bytes()).hexdigest() != LEX or version('morfeusz2') != '1.99.15':
        raise ValueError('Expected v13 ReplayKt lex.tsv and Morfeusz 1.99.15')
    m = morfeusz2.Morfeusz()
    assert m.dict_id() == 'pl.sgjp.sgjp-2026.06.01'
    words = [line.split('\t')[0] for line in lex.read_text().splitlines()]
    nouns = defaultdict(lambda: defaultdict(set))
    prep = defaultdict(set)
    ambiguous = set()
    for w in set(x.lower() for x in words):
        if not w.isalpha():
            continue
        for start, _, (surface, lemma, tag, _, _) in m.analyse(w):
            if start or surface != w or not lemma[0].islower():
                continue
            fields = tag.split(':')
            if fields[0] == 'prep':
                prep[w].update(fields[1].split('.'))
            if fields[0] == 'subst':
                nouns[w][lemma].update(fields[2].split('.'))
            else:
                ambiguous.add(w)
    single = {w: next(iter(forms.items())) for w, forms in nouns.items()
              if w not in ambiguous and len(forms) == 1}
    counts = Counter(lemma for lemma, _ in single.values())
    ids = {lemma: i+1 for i, lemma in enumerate(sorted(k for k, n in counts.items() if n >= 2))}
    rows = {}
    for i, word in enumerate(words):
        if word != word.lower():
            continue
        if word in prep:
            rows[word] = (i, 0, prep[word])
        elif word in single:
            lemma, labels = single[word]
            if lemma in ids:
                rows[word] = (i, ids[lemma], labels)
    data = bytearray()
    for word in sorted(rows):
        offset, group, labels = rows[word]
        data.extend(offset.to_bytes(3, 'little'))
        data.extend(group.to_bytes(2, 'little'))
        data.append(sum(BITS[c] for c in labels))
    dest.mkdir(exist_ok=True, parents=True)
    (dest/'cases.bin').write_bytes(data)
    (dest/'LICENSE.txt').write_text(m.dict_copyright().replace('\r\n', '\n').rstrip()+'\n')
    print(len(ids),len(rows),len(prep),len(data),sha256(data).hexdigest())


if __name__ == '__main__':
    build(*map(Path, sys.argv[1:]))
