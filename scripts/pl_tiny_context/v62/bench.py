"""Offline diagnostic only. Gold is used for accounting, never passed to a scorer."""
import hashlib
import math
from pathlib import Path
import re
import statistics
import sys
import time
from collections import Counter
from tempfile import TemporaryDirectory

MODELS = {
    'herbert': ('allegro/herbert-base-cased', '50e33e0567be0c0b313832314c586e3df0dc2297', False),
    'distil': ('BartekK/distilHerBERT-base-cased', '7276461b7a8fd668aaf30313c03a68bd11aad642', False),
    'geo': ('Geotrend/distilbert-base-pl-cased', '9002d311e35aac14575bf53ad4fa3d8f8b853c2b', True),
    'modern': ('OPI-PIB/pl-ModernBERT-base', '11ddc82b9bfaa1319df026cabae49253090a1c27', True),
    'roberta': ('sdadas/polish-distilroberta', '849b664fa3134beae84095d28a184c145c6a3aa5', True),
}


def fixtures():
    lines = Path(__file__).with_name('cases.txt').read_text().splitlines()
    assert len(set(lines)) == len(lines) == 64
    for line in lines:
        tag, left, a, b, right = re.fullmatch(r'(\w+) (.+ )\[(\w+)\|(\w+)\](.*)', line).groups()
        assert a != b
        yield tag, left, a, b, right


def sample(path, digest):
    data = ''.join(line[9:]+'\n' for line in Path(path).read_text().splitlines()
                   if line.startswith('# text = '))
    assert hashlib.sha256(data.encode()).hexdigest() == digest
    return list(dict.fromkeys(data.splitlines()))


def examples():
    yield from fixtures()
    for tag, left, a, b, right in fixtures():
        if tag == 'clause':
            yield 'bare', left.replace(',', ''), a, b, right
        yield 'prefix', left.replace(',', ''), a, b, ''
    # Corpus preferences, not guaranteed unambiguous. Skip observed alternatives.
    twin = {a: b for _, _, a, b, _ in fixtures()}
    assert all(twin[b] == a for a, b in twin.items())
    test = sample('test.conllu', '6aec784818c9877fd558a9551a686e7303e167b5dc7a258436540b4007c2b231')
    seen = set(test)
    for line in test:
        for m in re.finditer(r'(?<= )[^\W\d_]+\b', line):
            a = m[0]
            if a in twin and len(line.split()) <= 64:
                left, right = line[:m.start()], line[m.end():]
                if left+twin[a]+right not in seen:
                    yield 'lfg', left, a, twin[a], right


def evaluate(name, rows, score):
    for group in ('main', 'bare', 'prefix', 'lfg'):
        values = []
        for tag, left, a, b, right in rows:
            if (tag if tag in ('bare', 'prefix', 'lfg') else 'main') != group:
                continue
            x, y = sorted((a, b))
            d = score(left, x, y, right)
            if d is not None:
                assert math.isfinite(d)
            values.append(None if d is None else round(d if x == a else -d, 5))
        for margin in (0, 2, 4):
            good = sum(d is not None and d > margin for d in values)
            harm = sum(d is not None and d < -margin for d in values)
            print('CK62 result', name, group, len(values), 'unsupported', values.count(None),
                  'margin', margin, 'restored', good, 'damaged', harm)
        if group != 'lfg':
            print('CK62 delta', name, group, *values)


def tiny(rows):
    # Logistic regression shared across pairs with pair-specific context features.
    import numpy as np
    from sklearn.feature_extraction import FeatureHasher
    from sklearn.linear_model import LogisticRegression

    def features(left, x, y, right):
        pair = x + '/' + y
        yield pair
        for sign, side in (('-', list(reversed(re.findall(r'\w+|[^\s\w]', left.lower())))),
                           ('+', re.findall(r'\w+|[^\s\w]', right.lower()))):
            for i, word in enumerate(side[:4]):
                key = pair + sign + str(i)
                yield key + ':' + word
                for n in (1, 2, 3):
                    yield key + '/' + word[-n:]

    train = sample('train.conllu', '2962577ea44bd2ab9b1139e5d8ac047c9645cdf7d702e01041d5c07ffbc4f8d6')
    twin = {a: b for _, _, a, b, _ in fixtures()}
    test = {left+a+right for _, left, a, _, right in rows}
    X, labels = [], []
    for line in train:
        if line in test:
            continue
        for m in re.finditer(r'(?<= )[^\W\d_]+\b', line):
            if m[0] in twin:
                x, y = sorted((m[0], twin[m[0]]))
                X.append(list(features(line[:m.start()], x, y, line[m.end():])))
                labels.append(int(x == m[0]))
    hasher = FeatureHasher(n_features=131072, input_type='string')
    model = LogisticRegression(solver='liblinear', fit_intercept=False, random_state=62)
    model.fit(hasher.transform(X), labels)
    weights = np.rint(model.coef_[0]*32).clip(-127,127).astype(np.int8)
    print('CK62 train', len(X), 'bytes', weights.nbytes)

    def score(*args):
        return (hasher.transform([list(features(*args))]) @ weights)[0]/32

    evaluate('tiny', rows, score)


def encode(tok, left, word, right):
    s = left + word + right
    start, end = len(left), len(left)+len(word)
    enc = tok(s, return_offsets_mapping=True, return_special_tokens_mask=True)
    ids = list(enc.input_ids)
    pos, target, covered = [], [], set()
    for i, (a, b) in enumerate(enc.offset_mapping):
        if b <= start or a >= end:
            continue
        if enc.special_tokens_mask[i] or s[a:start].strip() or s[end:b].strip():
            return None
        covered.update(range(max(a, start), min(b, end)))
        pos.append(i)
        target.append(ids[i])
        ids[i] = tok.mask_token_id
    if len(covered) != len(word) or tok.unk_token_id in target or len(ids) > 512:
        return None
    return ids, pos, target


def run(key, rows):
    import torch
    from transformers import AutoModelForMaskedLM, AutoTokenizer
    torch.set_num_threads(2)
    torch.set_num_interop_threads(1)
    name, rev, safe = MODELS[key]
    tok = AutoTokenizer.from_pretrained(name, revision=rev, trust_remote_code=False)
    assert tok.is_fast and tok.mask_token_id is not None
    model, info = AutoModelForMaskedLM.from_pretrained(
        name, revision=rev, use_safetensors=safe, weights_only=True, trust_remote_code=False,
        output_loading_info=True, torch_dtype=torch.float32, attn_implementation='eager')
    print('CK62 loading', key, rev, str(info)[:500])
    assert model.config._commit_hash == rev
    # HerBERT ships the sentence-order task and pooler alongside the MLM.
    extra = {'bert.pooler.dense.bias', 'bert.pooler.dense.weight',
             'cls.sso.sso_relationship.bias', 'cls.sso.sso_relationship.weight'}
    assert set(info.get('unexpected_keys', [])) == (extra if key == 'herbert' else set())
    assert not any(info.get(k) for k in ('missing_keys','mismatched_keys','error_msgs'))
    if key in ('modern','roberta'):
        output = model if key == 'modern' else model.lm_head
        assert output.decoder.weight.data_ptr() == model.get_input_embeddings().weight.data_ptr()
        if output.decoder.bias is not None:
            model.register_buffer('shared_bias', output.decoder.bias.detach().clone())
        else:
            model.register_buffer('shared_bias', None)
    model.eval()

    @torch.inference_mode()
    def score(left, x, y, right):
        a, b = [encode(tok, left, w, right) for w in (x,y)]
        if a is None or b is None or a == b:
            return None
        cache = {}
        # With identical masks, the normalization terms cancel exactly. For
        # different token counts keep the full softmax, in vocabulary chunks.
        shared = mode == 'shared'
        common = a[:2] == b[:2]
        if shared:
            table = model.get_input_embeddings()
            bias = model.shared_bias
            if common:
                h = model(input_ids=torch.tensor([a[0]]))[0][0][a[1]]
                def logits(ids):
                    idx = torch.tensor(ids)
                    return (h * table(idx)).sum(-1) + (0 if bias is None else bias[idx])
                return (logits(a[2])-logits(b[2])).mean().item()

        def value(encoded):
            ids, positions, targets = encoded
            k = tuple(ids)
            if k not in cache:
                h = model(input_ids=torch.tensor([ids]))[0][0][positions]
                if shared:
                    pieces = []
                    for start in range(0, model.config.vocab_size, 2048):
                        idx = torch.arange(start, min(start+2048, model.config.vocab_size))
                        pieces.append(torch.nn.functional.linear(h, table(idx), None if bias is None else bias[idx]))
                    h = torch.cat(pieces, dim=-1)
                cache[k] = h
            p = cache[k].log_softmax(-1)
            return p[torch.arange(len(targets)), targets].mean().item()

        return value(a) - value(b)

    modes = ['fp32', 'int8']
    if key in ('modern','roberta'):
        modes.append('shared')
    for mode in modes:
        if mode == 'shared':
            # Reuse the quantized input table for the output projection.
            output.decoder = torch.nn.Identity()
            for left, x, y, right in [('Idę ', 'ze', 'że', ' szkoły.'), ('Czy mogę ', 'pomoc', 'pomóc', ' teraz?')]:
                a, b = [encode(tok, left, w, right) for w in (x, y)]
                def reference(item):
                    ids, pos, target = item
                    with torch.inference_mode():
                        h = model(input_ids=torch.tensor([ids]))[0][0][pos]
                        w = model.get_input_embeddings()(torch.arange(model.config.vocab_size))
                        p = torch.nn.functional.linear(h, w, model.shared_bias).log_softmax(-1)
                        return p[torch.arange(len(target)), target].mean().item()
                assert abs(score(left, x, y, right) - (reference(a)-reference(b))) < 0.0001
            print('CK62 projection checked')
        if mode == 'int8':
            import torch.ao.quantization as q
            model = q.quantize_dynamic(model, {torch.nn.Linear: q.default_dynamic_qconfig,
                                               torch.nn.Embedding: q.float_qparams_weight_only_qconfig},
                                       inplace=True)
        label = key + '-' + mode
        with TemporaryDirectory() as tmp:
            file = Path(tmp)/'weights.pt'
            torch.save(model.state_dict(), file)
            print('CK62 size', label, file.stat().st_size)
        evaluate(label, rows, score)
        for size in (8, 32, 64):
            prefix = ('Wczoraj po pracy w domu rozmawialiśmy o tym ' * 8).split()[:size-4]
            times = []
            for _ in range(12):
                start = time.perf_counter()
                result = score(' '.join(prefix)+' mogę ci ', 'pomoc', 'pomóc', ' jutro.')
                if result is None:
                    break
                times.append(1000*(time.perf_counter()-start))
            if times:
                print('CK62 ms', label, size, round(statistics.median(times[2:]), 2))


if __name__ == '__main__':
    data = list(examples())
    if sys.argv[1] == 'tiny':
        tiny(data)
    else:
        run(sys.argv[1], data)
