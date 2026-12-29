"""Blind word scanning. No fixtures, error positions or reference spellings in this module."""
from collections import defaultdict
from functools import lru_cache
import gzip
import hashlib
from pathlib import Path
import re

import torch
import torch.ao.quantization as q
from transformers import AutoModelForMaskedLM, AutoTokenizer

from bench import encode
from more.run import MODELS

ABC = 'abcdefghijklmnopqrstuvwxyząćęłńóśźż'
FOLD = str.maketrans('ąćęłńóśźż', 'acelnoszz')
TOKEN = re.compile(r'\b['+ABC+r']{2,32}\b')
SGJP = '756a395fe4ad771ad76eb2de8066010af304da15e3c85aa67003090c80af15f9'


def skeleton(fold):
    return ''.join(ch for ch in fold if ch not in 'aeiouy')


def signatures(w):
    f = w.translate(FOLD)
    yield f
    if len(w) >= 4:
        for i in range(len(f)):
            yield f[:i]+'*'+f[i+1:]
    if len(w) >= 5:
        yield (len(f), f[0], f[-1], skeleton(f))


def lexicon():
    path = Path('sgjp.gz')
    assert hashlib.sha256(path.read_bytes()).hexdigest() == SGJP
    words = set()
    with gzip.open(path,'rt',encoding='utf-8-sig') as source:
        for line in source:
            word = line.partition('\t')[0]
            if TOKEN.fullmatch(word):
                words.add(word)
    assert len(words)>2_000_000
    return words


def index(words, texts):
    # Sparse cache of requested dictionary lookups. Each bucket depends only
    # on the queried form and SGJP. Never use co-occurrence or test counts.
    wanted = {m[0] for text in texts for m in TOKEN.finditer(text)}
    buckets = {s:set() for w in wanted for s in signatures(w)}
    lengths = {len(w) for w in wanted}
    for w in words:
        if len(w) in lengths:
            for s in signatures(w):
                if s in buckets:
                    buckets[s].add(w)
    return {w:sorted(set().union(*(buckets[s] for s in signatures(w))) - {w})
            for w in wanted}


class Detector:
    def __init__(self, key, options):
        torch.set_num_threads(2)
        torch.set_num_interop_threads(1)
        name, rev, safe = MODELS[key]
        self.options = options
        self.tok = AutoTokenizer.from_pretrained(name,revision=rev,trust_remote_code=False)
        model, info = AutoModelForMaskedLM.from_pretrained(
            name,revision=rev,trust_remote_code=False,weights_only=True,use_safetensors=safe,
            output_loading_info=True,torch_dtype=torch.float32,attn_implementation='eager')
        assert model.config._commit_hash == rev and self.tok.is_fast
        allowed = {'bert.pooler.dense.bias','bert.pooler.dense.weight',
                   'cls.seq_relationship.bias','cls.seq_relationship.weight'} if key=='polbert' else set()
        assert set(info['unexpected_keys']) == allowed
        assert not any(info.get(k) for k in ('missing_keys','mismatched_keys','error_msgs'))
        output = model.cls.predictions if key=='polbert' else model.lm_head
        assert output.decoder.weight.data_ptr()==model.get_input_embeddings().weight.data_ptr()
        self.bias = output.decoder.bias.detach().clone() if output.decoder.bias is not None else None
        model.eval()
        self.model = q.quantize_dynamic(model,{torch.nn.Linear:q.default_dynamic_qconfig,
                                               torch.nn.Embedding:q.float_qparams_weight_only_qconfig},inplace=True)
        output.decoder = torch.nn.Identity()
        # Host-only dense projection for comparing different token lengths.
        self.matrix = self.model.get_input_embeddings()(torch.arange(model.config.vocab_size))
        print('PL63 loaded',key,rev,len(options))

    @lru_cache(maxsize=16384)
    def surface(self, idx):
        return self.tok.decode([idx],skip_special_tokens=True).strip()

    @torch.inference_mode()
    def scan(self, text):
        # The only input is the plain text. All edits refer to the unchanged string.
        tasks = {}
        sites = []
        for m in TOKEN.finditer(text):
            word = m[0]
            left, right = text[:m.start()],text[m.end():]
            rows = {}
            def add(w):
                encoded = encode(self.tok,left,w,right)
                if encoded is None:
                    return
                ids, pos, target = encoded
                k = (tuple(ids),tuple(pos))
                tasks[k] = None
                rows[w] = (k,target)
            add(word)
            if word not in rows:
                continue
            original, _ = rows[word]
            ids, pos = original
            single = (ids[:pos[0]]+(self.tok.mask_token_id,)+ids[pos[-1]+1:], (pos[0],))
            tasks[single] = None
            for w in self.options[word]:
                add(w)
            sites.append((m.start(),word,left,right,rows,single))

        # Deterministic batches within a sentence only. Avoid dependence on
        # any other evaluation text or its order in the dataset.
        by_width = defaultdict(list)
        for k in tasks:
            by_width[len(k[0])].append(k)
        for keys in by_width.values():
            for i in range(0,len(keys),24):
                batch = keys[i:i+24]
                ids = torch.tensor([k[0] for k in batch])
                # The default expanded segment view is non-contiguous for batches.
                # Quantized embeddings require explicit dense segment indices.
                hidden = self.model(input_ids=ids,token_type_ids=torch.zeros_like(ids))[0]
                states = torch.cat([hidden[j,list(k[1])] for j,k in enumerate(batch)])
                probs = torch.nn.functional.linear(states,self.matrix,self.bias).log_softmax(-1)
                assert torch.isfinite(probs).all()
                start = 0
                for k in batch:
                    tasks[k] = probs[start:start+len(k[1])]
                    start += len(k[1])

        result = []
        for at,word,left,right,rows,single in sites:
            def value(pair):
                k, target = pair
                return tasks[k][range(len(target)),target].mean().item()
            old = value(rows[word])
            proposals = {}
            # Unrestricted by spelling similarity. Require one round-tripping
            # Polish surface among the top 20 single-token predictions.
            for idx in tasks[single][0].topk(20).indices.tolist():
                w = self.surface(idx)
                if not TOKEN.fullmatch(w):
                    continue
                enc = encode(self.tok,left,w,right)
                if enc is not None and enc[2]==[idx] and (tuple(enc[0]),tuple(enc[1]))==single:
                    if w != word:
                        proposals['open'] = (w,round(tasks[single][0,idx].item()-old,5))
                    break
            for w,item in rows.items():
                if w==word or item==rows[word]:
                    continue
                delta = round(value(item)-old,5)
                for mode in ('near','marks'):
                    if mode=='marks' and word.translate(FOLD)!=w.translate(FOLD):
                        continue
                    if mode not in proposals or delta>proposals[mode][1]:
                        proposals[mode] = (w,delta)
            result.append((at,word,proposals))
        return result
