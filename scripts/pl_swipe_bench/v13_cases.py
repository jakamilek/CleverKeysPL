"""Offline v13 proof coverage. No word lists or user histories are exported."""
from collections import Counter, defaultdict
from hashlib import sha256
from importlib.metadata import version
import json
from pathlib import Path
import subprocess
import sys
import zipfile

import morfeusz2
from context_probe import morphology, tokens

META = 'f354ad5d59bb79bd279a92c0aca1188b8aca8ae64823728f736d7431f743cae9'
CKDT = '9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1'
MAP = dict(nom='Nom', gen='Gen', dat='Dat', acc='Acc', inst='Ins', loc='Loc', voc='Voc')


def cases(tag):
    return {MAP[c] for c in tag.split(':')[2].split('.')}


def table():
    return defaultdict(lambda: defaultdict(set))


def compact_probe(full, ordered):
    # Offline size and round-trip only. No Android file or persistent ID assignment.
    from zlib import compress
    single = {w: next(iter(forms.items())) for w, forms in full.items() if len(forms) == 1}
    count = Counter(lemma for lemma, _ in single.values())
    lemmas = sorted(k for k, n in count.items() if n >= 2)
    ids = {lemma: i+1 for i, lemma in enumerate(lemmas)}
    bits = {c: 1 << i for i, c in enumerate(MAP.values())}
    encoded = bytearray()
    for word in ordered:
        lemma, labels = single.get(word, (None, set()))
        idx = ids.get(lemma, 0)
        encoded.extend(idx.to_bytes(2, 'little'))
        encoded.append(sum(bits[c] for c in labels) if idx else 0)
    result = table()
    for offset, word in enumerate(ordered):
        pos = offset * 3
        idx = int.from_bytes(encoded[pos:pos+2], 'little')
        if idx:
            labels = {c for c, bit in bits.items() if encoded[pos+2] & bit}
            assert (lemmas[idx-1], labels) == single[word]
            result[word][lemmas[idx-1]] = labels
    print('compact', len(lemmas), len(result), len(encoded), len(compress(encoded, 9)))
    return result


def analyse(archive, lex):
    with zipfile.ZipFile(archive) as z:
        info = z.getinfo('language-intelligence.json')
        if info.file_size != 28756734:
            raise ValueError('Unexpected length')
        data = z.read(info)
    if sha256(data).hexdigest() != META:
        raise ValueError('Expected v13 profile 0 metadata')
    doc = json.loads(data)
    assert doc['provenance']['dictionarySha256'] == CKDT
    m = morfeusz2.Morfeusz()
    assert version('morfeusz2') == '1.99.15'
    assert m.dict_id() == doc['provenance']['commonFormsExpansion']['sgjpDictionaryId']
    sources = defaultdict(set)
    direct, matched, full = table(), table(), table()
    counts = Counter()
    keys = set()
    for entry in doc['entries']:
        key = entry['surfaceKey']
        assert key not in keys
        keys.add(key)
        ev = entry['metadata']['sourceEvidence']
        if 'lexicalReadings' in ev:
            counts['compact'] += 1
        for row in ev.get('lexicalReadings', []):
            src = doc['sourceLexemes'][row['sourceRef']] if 'sourceRef' in row else row
            if row['surfaceMask'] & 1 and src['partOfSpeech'] == 'subst':
                sources[key].add(src['lemma'])
        if 'generatedFormProofs' in ev:
            counts['tagged'] += 1
        for r in ev.get('generatedFormProofs', []):
            if r['form'] == key and r['tag'].startswith('subst:'):
                direct[key][r['lemma']].update(cases(r['tag']))
                sources[key].add(r['lemma'])
    assert sha256(lex.read_bytes()).hexdigest() == 'a747573373f8f03d7d06f099b9cb88cb52ea4ef60361859ff4d47bd938229bc2'
    ordered = [line.split('\t')[0].lower() for line in lex.read_text().splitlines()]
    words = set(ordered)
    print(counts, 'metadata outside CKDT', len(keys-words), 'noun keys', len(sources))
    for w in sorted(words):
        if not w.isalpha():
            continue
        for start, _, (surface, lemma, tag, names, _) in m.analyse(w):
            if start or surface != w or not tag.startswith('subst:') or not lemma[0].islower():
                continue
            full[w][lemma].update(cases(tag))
            if lemma in sources.get(w, ()):
                matched[w][lemma].update(cases(tag))
    for name, view in [('direct', direct), ('matched', matched), ('full', full)]:
        print(name, len(view), 'single lemma', sum(len(x) == 1 for x in view.values()))
    for w in ('praca', 'pracy', 'pracą', 'pracę', 'kapitalizacja', 'kapitalizacją'):
        print(w, dict(matched.get(w, {})), dict(full.get(w, {})))
    return {'direct': direct, 'matched': matched, 'full': full, 'compact': compact_probe(full, ordered)}


def run(dst, jars, distributions, views):
    replay = subprocess.check_output(['java', '-cp', str(jars/'*'), 'ContextReplayKt', dst], text=True)
    truth = (dst/'truth').read_text().splitlines()
    prevs = (dst/'previous').read_text().splitlines()
    stats = defaultdict(Counter)
    for i, (row, label, prev) in enumerate(zip(replay.splitlines(), truth, prevs, strict=True)):
        idx, raw, points, permutation = row.split('\t')
        tid, target, _ = label.split()
        assert int(idx) == int(tid) == i
        words, scores = raw.split(), list(map(int, points.split()))
        for mode, order in [('base', range(len(words))), ('pairs', list(map(int, permutation.split())))]:
            ranked = [words[j] for j in order]
            values = [scores[j] for j in order]
            for name, view in views.items():
                result = morphology(ranked, values, distributions[prev], view)
                assert set(result[:3]) == set(ranked[:3])
                stats[mode, name].update(
                    covered=bool(view.get(target)), hit=result[0] == target,
                    top3=target in result[:3], changed=result[0] != ranked[0],
                    gain=result[0] == target != ranked[0], loss=ranked[0] == target != result[0])
    for key, counts in stats.items():
        print(dst.name, *key, dict(counts))


if __name__ == '__main__':
    archive, ud, jars, test, dev = map(Path, sys.argv[1:])
    assert (test/'lex.tsv').read_bytes() == (dev/'lex.tsv').read_bytes()
    views = analyse(archive, test/'lex.tsv')
    distributions = defaultdict(Counter)
    for prev, _, _, pos, case in tokens(ud, 'train'):
        if prev and pos == 'NOUN' and case:
            distributions[prev][case] += 1
    for dst in (test, dev):
        run(dst, jars, distributions, views)
