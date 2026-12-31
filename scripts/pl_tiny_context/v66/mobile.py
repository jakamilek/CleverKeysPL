"""Offline build step. Only data from the pinned revision, never remote code."""
import hashlib
import json
import re
import struct
import sys
import tempfile
from pathlib import Path

import numpy as np
import onnxruntime as ort
import torch
import torch.nn.functional as F
from huggingface_hub import hf_hub_download
from onnxruntime.quantization import quantize_dynamic, QuantType
from safetensors.torch import load_file
from tokenizers import Tokenizer

REPO = 'seamon67/Dewpoint'
REV = '5a5febf9bae5f069d6e4ef5612dbf2ef9169fb0f'
ALPHABET = '▁abcdefghijklmnopqrstuvwxyząćęłńóśźż'


def source(name):
    return Path(hf_hub_download(REPO, name, revision=REV))


def member(name):
    return source('mmbert-base/' + name)


def vocabulary(folder):
    data = json.loads(member('tokenizer.json').read_text())['model']
    assert data['type'] == 'BPE' and not data['ignore_merges']
    keep = sorted((i, word) for word, i in data['vocab'].items()
                  if i in (1, 2) or re.fullmatch('▁?[' + ALPHABET[1:] + ']+|▁', word))
    ids = {w: i for i, (_, w) in enumerate(keep)}
    merges = {(ids[a], ids[b]): ids[a+b] for a, b in data['merges']
              if a in ids and b in ids and a+b in ids}
    print('CK66 vocabulary', len(ids), len(merges))
    with (folder/'bpe66.bin').open('wb') as out:
        out.write(struct.pack('>iii', ids['<bos>'], ids['<eos>'], len(ALPHABET)))
        for ch in ALPHABET:
            out.write(struct.pack('>Hi', ord(ch), ids[ch]))
        out.write(struct.pack('>i', len(merges)))
        for (a, b), c in merges.items():
            out.write(struct.pack('>iii', a, b, c))
    return [i for i, _ in keep]


class Punctuation(torch.nn.Module):
    """Single sequence, no padding. Up to 64 tokens fit every local attention window."""
    def __init__(self, keep):
        super().__init__()
        config = json.loads(member('config.json').read_text())
        assert config['local_attention'] >= 128 and config['num_hidden_layers'] == 22
        assert {v['rope_theta'] for v in config['rope_parameters'].values()} == {160000}
        state = load_file(str(member('model.safetensors')))
        e = state.pop('encoder.embeddings.tok_embeddings.weight')[keep].float()
        scale = e.abs().amax(dim=1, keepdim=True).clamp(min=1e-8)/127
        self.register_buffer('embedding', (e/scale).round().to(torch.int8))
        self.register_buffer('scale', scale)
        for key, value in state.items():
            if not key.startswith('head_case.'):
                self.register_buffer(key.replace('.', '_'), value.float())
        angle = torch.outer(torch.arange(64).float(), 160000.**(-torch.arange(0, 64, 2).float()/64))
        angle = torch.cat([angle, angle], -1)
        self.register_buffer('cos', angle.cos())
        self.register_buffer('sin', angle.sin())
        own = json.loads(member('vpunct_config.json').read_text())
        assert own['punct_labels'] == ['O', 'COMMA', 'PERIOD', 'QUESTION', 'EXCLAM']
        self.register_buffer('bias', torch.tensor(own.get('punct_bias_per_lang', {}).get('pl', own['punct_bias'])))
        print('CK66 bias', self.bias)

    def forward(self, ids):
        def w(k):
            return getattr(self, k.replace('.', '_'))
        def norm(t, k):
            return F.layer_norm(t, (768,), w(k+'.weight'))
        def rotate(t):
            return t*self.cos[:ids.size(0)] + torch.cat([-t[..., 32:], t[..., :32]], -1)*self.sin[:ids.size(0)]
        x = norm(self.embedding[ids].float()*self.scale[ids], 'encoder.embeddings.norm')
        for i in range(22):
            p = f'encoder.layers.{i}.'
            h = norm(x, p+'attn_norm') if i else x
            qkv = F.linear(h, w(p+'attn.Wqkv.weight')).reshape(-1, 3, 12, 64).permute(1, 2, 0, 3)
            q, k, v = rotate(qkv[0]), rotate(qkv[1]), qkv[2]
            attn = (q @ k.transpose(-1, -2) * 0.125).softmax(-1) @ v
            x = x + F.linear(attn.transpose(0, 1).reshape(-1, 768), w(p+'attn.Wo.weight'))
            u = F.linear(norm(x, p+'mlp_norm'), w(p+'mlp.Wi.weight'))
            x = x + F.linear(F.gelu(u[:, :1152])*u[:, 1152:], w(p+'mlp.Wo.weight'))
        h = norm(x, 'encoder.final_norm')
        z = F.gelu(F.linear(h, w('trunk.0.weight'), w('trunk.0.bias')))
        z = F.layer_norm(z, (768,), w('trunk.2.weight'), w('trunk.2.bias'))
        return (F.linear(h+z, w('head_punct.weight'), w('head_punct.bias')) + self.bias).softmax(-1)


def export(folder):
    torch.set_num_threads(2)
    folder.mkdir(parents=True, exist_ok=True)
    keep = vocabulary(folder)
    model = Punctuation(keep).eval()
    path = folder/'comma66.ck58'
    with tempfile.TemporaryDirectory() as tmp:
        fp = str(Path(tmp)/'model.onnx')
        torch.onnx.export(model, (torch.arange(9),), fp, opset_version=17, dynamo=False,
                          input_names=['ids'], output_names=['p'],
                          dynamic_axes={'ids': {0: 'tokens'}, 'p': {0: 'tokens'}})
        del model
        quantize_dynamic(fp, str(path), weight_type=QuantType.QInt8, per_channel=True,
                         op_types_to_quantize=['MatMul'])
    print('CK66 bytes', path.stat().st_size)
    # Separate changes in exported bytes from host-specific CPU inference.
    with path.open('rb') as model_file:
        digest = hashlib.sha256()
        for block in iter(lambda: model_file.read(1024 * 1024), b''):
            digest.update(block)
    flags = set()
    cpuinfo = Path('/proc/cpuinfo')
    if cpuinfo.is_file():
        for line in cpuinfo.read_text().splitlines():
            if line.startswith('flags'):
                flags = set(line.split())
                break
    print('CK66 ONNX', digest.hexdigest(), 'ORT', ort.__version__, 'CPU',
          sorted(flags & {'avx2', 'avx512f', 'avx512_vnni', 'avx_vnni', 'amx_int8'}))
    notice = (f'https://huggingface.co/{REPO}/tree/{REV}/mmbert-base\n'
              'Base https://huggingface.co/jhu-clsp/mmBERT-base (MIT)\n'
              'CleverKeysPL adaptation: reduced BPE vocabulary, ONNX INT8, punctuation only.\n\n')
    (folder/'NOTICE-Dewpoint.txt').write_text(notice + source('LICENSE').read_text())
    tok = Tokenizer.from_file(str(member('tokenizer.json')))
    lookup = {i: j for j, i in enumerate(keep)}
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    session = ort.InferenceSession(str(path), options, providers=['CPUExecutionProvider'])

    def predict(words, trace=False):
        enc = tok.encode(list(words), is_pretokenized=True)
        ids = np.array([lookup[i] for i in enc.ids], dtype=np.int64)
        if len(ids) > 64:
            return None
        pos = [enc.word_ids.index(i) for i in range(len(words))]
        probs = session.run(None, {'ids': ids})[0][pos]
        if trace:
            print('CK66 sample', words, ids.tolist(), probs[:, 1].round(4).tolist())
        return probs

    for s in ['nie wiek kiedy wracasz', 'nie wiem kiedy wracasz', 'tam gdzie mieszkam jest las',
              'gdy tylko wrócę zadzwonię do ciebie', 'nie wiek ale doświadczenie', 'idę po chleb i mleko']:
        p = predict(s.split(), True)
        if s.startswith('nie wiem'):
            assert p[1, 1] > 0.5
    return predict


def evaluate(predict):
    from data64 import build
    _, _, test = build()
    gold, prob = [], []
    skipped = 0
    for name in ['normal', 'complex', 'questions']:
        for words, labels in test[name]:
            p = predict(words)
            gold.extend(labels[:-1])
            if p is None:
                skipped += 1
                prob.extend([[1., 0, 0, 0, 0]]*(len(words)-1))
            else:
                prob.extend(p[:-1])
    y = np.array(gold) == 1
    p = np.array(prob)
    for threshold in [0, .65, .9, .95]:
        out = (p.argmax(1) == 1) & (p[:, 1] >= threshold)
        tp, fp = int(sum(y & out)), int(sum(~y & out))
        print('CK66 result', threshold, 'skipped', skipped, 'TP FP FN F1', tp, fp, sum(y)-tp,
              2*tp/(sum(y)+tp+fp))
        if not threshold:
            assert 2*tp/(sum(y)+tp+fp) > .82


if __name__ == '__main__':
    if len(sys.argv) == 2:
        export(Path(sys.argv[1]))
    else:
        with tempfile.TemporaryDirectory() as temp:
            evaluate(export(Path(temp)))
