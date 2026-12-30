"""Inspect pinned public weights, no remote model code."""
import json
import inspect
from ready64 import fetch
from safetensors import safe_open
from tokenizers import Tokenizer
from transformers.models.modernbert import modeling_modernbert as mb

def source(f):
    return fetch('dewpoint','mmbert-base/'+f)

if __name__ == '__main__':
    data=json.loads(source('tokenizer.json').read_text())
    for k,v in data.items():
        print('CK66',k,str(v)[:550])
    print('CK66 model keys',list(data['model']))
    for k,v in data['model'].items():
        print('CK66 model',k,str(v)[:170])
    tok=Tokenizer.from_file(str(source('tokenizer.json')))
    for w in ['nie','wiek','wiem','kiedy','wracasz','słowiańszczyźnie','żółć','mamy','niewiarygodnie']:
        e=tok.encode([w],is_pretokenized=True)
        print('CK66 tok',w,e.tokens,e.ids)
    print('CK66 config',source('config.json').read_text())
    print('CK66 license',fetch('dewpoint','LICENSE').read_text()[:180])
    with safe_open(source('model.safetensors'),framework='pt') as f:
        for k in f.keys():
            if 'layers.' not in k or 'layers.0.' in k or 'layers.1.' in k:print('CK66 param',k,f.get_slice(k).get_shape())
    for fn in [mb.ModernBertMLP.forward,mb.ModernBertEncoderLayer.forward,mb.ModernBertAttention.forward,mb.apply_rotary_pos_emb,mb.eager_attention_forward]:
        print(inspect.getsource(fn)[:1600])
