"""Follow-up to v6.2. Only public fixtures and corpus text, never editor input."""
from pathlib import Path
import statistics
import sys
import time
from tempfile import TemporaryDirectory

import bench
from challenge.probe import challenge, measure

MODELS = {
    'basev2': ('sdadas/polish-roberta-base-v2', '4a0bda6ba39e467e204c913cd642700544fc4d3a', True),
    'polbert': ('dkleczek/bert-base-polish-cased-v1', 'fed744e81ebd16cf099b5c64c40688bc3e6ace67', False)
}


def run(key):
    import torch
    import torch.ao.quantization as q
    from transformers import AutoModelForMaskedLM, AutoTokenizer
    torch.set_num_threads(2)
    torch.set_num_interop_threads(1)
    rows = list(bench.examples())
    name, rev, safe = MODELS[key]
    tok = AutoTokenizer.from_pretrained(name, revision=rev, trust_remote_code=False)
    assert tok.is_fast and tok.mask_token_id is not None
    model, info = AutoModelForMaskedLM.from_pretrained(
        name, revision=rev, use_safetensors=safe, weights_only=True, trust_remote_code=False,
        output_loading_info=True, torch_dtype=torch.float32, attn_implementation='eager')
    print('CK62 loading', key, rev, str(info)[:500])
    assert model.config._commit_hash == rev
    # Ignore only auxiliary pretraining heads and the static position index.
    allowed = {'bert.pooler.dense.bias', 'bert.pooler.dense.weight',
               'cls.seq_relationship.bias', 'cls.seq_relationship.weight',
               'bert.embeddings.position_ids', 'roberta.embeddings.position_ids'}
    assert set(info.get('unexpected_keys', [])) <= allowed
    assert not any(info.get(k) for k in ('missing_keys','mismatched_keys','error_msgs'))
    output = model.cls.predictions if key == 'polbert' else model.lm_head
    tied = output.decoder.weight.data_ptr() == model.get_input_embeddings().weight.data_ptr()
    if tied:
        bias = output.decoder.bias
        model.register_buffer('shared_bias', None if bias is None else bias.detach().clone())
    model.eval()

    @torch.inference_mode()
    def score(left, x, y, right):
        a, b = [bench.encode(tok, left, w, right) for w in (x,y)]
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
    if tied:
        modes.append('shared')
    for mode in modes:
        if mode == 'shared':
            # Reuse the quantized input table for the output projection.
            output.decoder = torch.nn.Identity()
            for left, x, y, right in [('Idę ', 'ze', 'że', ' szkoły.'), ('Czy mogę ', 'pomoc', 'pomóc', ' teraz?')]:
                a, b = [bench.encode(tok, left, w, right) for w in (x, y)]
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
            model = q.quantize_dynamic(model, {torch.nn.Linear: q.default_dynamic_qconfig,
                                               torch.nn.Embedding: q.float_qparams_weight_only_qconfig},
                                       inplace=True)
        label = key + '-' + mode
        with TemporaryDirectory() as tmp:
            file = Path(tmp)/'weights.pt'
            torch.save(model.state_dict(), file)
            print('CK62 size', label, file.stat().st_size)
        bench.evaluate(label, rows, score)
        measure(label, list(challenge()), score)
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
    if sys.argv[1] == 'corrector':
        from tagger import check
        check()
    else:
        run(sys.argv[1])
