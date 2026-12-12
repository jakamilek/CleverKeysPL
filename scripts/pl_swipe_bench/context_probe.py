"""Offline UD Polish-PDB r2.17 experiment. No text is packaged in the IME."""
from collections import Counter, defaultdict
from pathlib import Path
import hashlib
import sys

DIGEST = {
    'dev': '93ad54b46ebe783a01924ea99d5043f11d7c2693e6e35ab5055339836bcaa209',
    'test': '43156d0d6c9a00690ad6dd1d6e4fb9582b1f34ceb6a03a9fb82a1187f2ca0486',
    'train': '92542e258b1c202b259c3841a57554d7b2c5a8bc51440fd418e8ce0af06d18a3',
}


def tokens(root, split):
    data = (Path(root) / f'pl_pdb-ud-{split}.conllu').read_bytes()
    if hashlib.sha256(data).hexdigest() != DIGEST[split]:
        raise ValueError('Expected UD Polish-PDB r2.17')
    prev = ''
    skip = 0
    for line in data.decode().splitlines():
        if line.startswith('#'):
            continue
        if not line:
            prev, skip = '', 0
            continue
        idx, form, lemma, pos, _, features, *_ = line.split('\t')
        if '-' in idx:
            skip = int(idx.split('-')[1])
            prev = ''
            continue
        if not idx.isdigit() or int(idx) <= skip:
            continue
        word = form.lower()
        case = next((f[5:] for f in features.split('|') if f.startswith('Case=')), '')
        yield prev, word, lemma, pos, case
        prev = word if word.isalpha() else ''


def sample(root, pool, dst, rng, split):
    non_nouns = split == 'non-nouns'
    if non_nouns:
        split = 'test'
    rng.seed({'test': 20261214, 'dev': 20261215}[split])
    items = []
    with (dst/'previous').open('w') as out:
        for prev, word, _, pos, _ in tokens(root, split):
            if prev and (pos != 'NOUN') == non_nouns and word in pool:
                print(prev, file=out)
                items.append((word, rng.choice((12, 21))))
    return items


def morphology(words, scores, distribution, analyses):
    # Compare only unambiguous noun lemmas observed in train, retaining case ambiguity.
    if not distribution or distribution.total() < 20:
        return words
    case, n = distribution.most_common(1)[0]
    if n < .70 * distribution.total():
        return words
    entries = analyses[words[0]]
    if len(entries) != 1:
        return words
    lemma, cases = next(iter(entries.items()))
    if not cases or case in cases or '' in cases:
        return words
    for i, word in enumerate(words[1:3], 1):
        forms = analyses[word]
        if (2 * scores[i] >= scores[0] and len(forms) == 1
                and case in forms.get(lemma, set())):
            return [word] + words[:i] + words[i+1:]
    return words


def evaluate(dst, root, jars):
    import subprocess
    pairs = defaultdict(Counter)
    cases = defaultdict(Counter)
    analyses = defaultdict(lambda: defaultdict(set))
    for prev, word, lemma, pos, case in tokens(root, 'train'):
        if prev and word.isalpha():
            pairs[prev][word] += 1
        if pos == 'NOUN':
            analyses[word][lemma].add(case)
            if prev and case:
                cases[prev][case] += 1
    previous = (dst/'previous').read_text().splitlines()
    with (dst/'history').open('w') as out:
        for prev in previous:
            counts = pairs[prev]
            total = counts.total()
            print(total, *(f'{w}:{n}' for w, n in counts.items()
                           if n >= 2 and n * 100 >= total), file=out)
    ranked = subprocess.check_output(
        ['java', '-cp', str(Path(jars)/'*'), 'ContextReplayKt', dst], text=True)
    truth = (dst/'truth').read_text().splitlines()
    totals = defaultdict(Counter)
    for i, (row, prev, label) in enumerate(zip(ranked.splitlines(), previous, truth, strict=True)):
        idx, raw, points, permutation = row.split('\t')
        target_id, target, noise = label.split()
        assert int(idx) == int(target_id) == i
        words = raw.split()
        scores = list(map(int, points.split()))
        order = list(map(int, permutation.split()))
        assert sorted(order) == list(range(len(words))) and len(scores) == len(words)
        local = [words[j] for j in order]
        grammar = morphology(words, scores, cases[prev], analyses)
        combined = morphology(local, [scores[j] for j in order], cases[prev], analyses)
        for method, result in [('base', words), ('pairs', local), ('case', grammar),
                               ('both', combined)]:
            assert sorted(result) == sorted(words)
            for group in ('all', noise):
                totals[method, group].update(
                    n=1, top1=result[0] == target, top3=target in result[:3],
                    changed=result[0] != words[0],
                    gain=result[0] == target != words[0],
                    loss=words[0] == target != result[0])
    for key, counts in totals.items():
        print(*key, dict(counts))


if __name__ == '__main__':
    evaluate(Path(sys.argv[1]), *sys.argv[2:])
