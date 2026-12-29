"""Public weights only. No code loaded from third-party model repositories."""
import gc
import gzip
import json
from pathlib import Path
from zlib import crc32

import numpy as np
from huggingface_hub import hf_hub_download

from data64 import evaluate
from check_commas61 import score as comma_score

SOURCES = {
    'restorer': ('tomekceszke/polish-punctuation-restorer','b4ebd9430194d84c69069c584b17abe412300db9'),
    'kredor': ('kredor/punctuate-all','0fe37019de3f5e4fbd83289fd94e07fa588e47df'),
    'dewpoint': ('seamon67/Dewpoint','5a5febf9bae5f069d6e4ef5612dbf2ef9169fb0f')
}


def fetch(key,file):
    repo,rev=SOURCES[key]
    return Path(hf_hub_download(repo,file,revision=rev))


def previous(rows):
    # Replay review.bin and the high-confidence branch of ReviewV5.reviewEnd.
    # No Android timing, clause overrides or editor filters.
    data=memoryview(gzip.decompress(Path('src/main/assets/pl_tiny/v5.bin').read_bytes())).cast('b')
    unfinished=set('i a ale albo lub ani czy oraz że ze bo gdy jeśli kiedy który która które aby żeby od do za pod nad przed bez na nie po dla jak'.split())
    cues=set('małe duże wielkie małą dużą wielką literę litera'.split())
    def boundary(words,q):
        def weight(s):
            return data[int(q)*65536+(crc32(s.encode()) & 65535)]
        score=weight('b')+weight('n'+str(min(len(words),10)))
        for i,v in enumerate(words[:3] if q else words[-3:][::-1]):
            score+=sum(weight(str(i)+part) for part in ('w'+v,'s'+v[-3:],'t'+v[-2:],'f'+v[-1]))
        if q: score+=sum(weight('a'+v) for v in words[:8])
        return score
    out=[]
    for ws,_ in rows:
        def letter(i):return len(ws[i])==1 and ws[i-1] in cues
        y=np.zeros(len(ws),dtype=int)
        for i in range(1,len(ws)):
            if ws[i]!='ze' and not letter(i) and comma_score(ws,i)>=4:
                y[i-1]=1
        if letter(-1) or (len(ws[-1])>=2 and ws[-1] not in unfinished):
            q=boundary(ws,True)
            complete=boundary(ws,False)
            if q>=32 and complete>=16: y[-1]=3
            elif not letter(-1) and q<=-16 and complete>=24: y[-1]=2
        out.append(np.eye(5)[y])
    return out


def mlp(rows):
    from scipy.io import loadmat
    weights=loadmat(fetch('restorer','model_v7.mat'))
    vocab=fetch('restorer','vocab.txt').read_text(encoding='utf-8-sig').splitlines()
    lookup={w:i for i,w in enumerate(vocab)}
    matrix=weights['best_E']
    print('PL64 mlp',len(vocab),matrix.shape)
    assert matrix.shape[0]==len(vocab)+1
    result=[]
    for words,_ in rows:
        indices=np.pad([lookup.get(w,len(vocab)) for w in words],3,constant_values=len(vocab))
        features=matrix[np.lib.stride_tricks.sliding_window_view(indices,7)].reshape(len(words),-1)
        for j in ('1','2'):
            features=features@weights['best_W'+j].T+weights['best_b'+j].reshape(1,-1)
            if j=='1':features=np.maximum(0,features)
        y=np.exp(features-features.max(1,keepdims=True))
        result.append(np.pad(y/y.sum(1,keepdims=True),((0,0),(0,2))))
    return result


def kredor(rows):
    import torch
    from transformers import AutoModelForTokenClassification,AutoTokenizer
    name,rev=SOURCES['kredor']
    tok=AutoTokenizer.from_pretrained(name,revision=rev,trust_remote_code=False)
    model,info=AutoModelForTokenClassification.from_pretrained(name,revision=rev,trust_remote_code=False,
          use_safetensors=False,weights_only=True,output_loading_info=True)
    print('PL64 kredor',info,model.config.id2label)
    assert model.config._commit_hash==rev
    assert not any(info[k] for k in ('missing_keys','mismatched_keys','error_msgs'))
    assert [model.config.id2label[i] for i in range(6)]==['0','.',',','?','-',':']
    model.eval()
    out=[[],[]]
    with torch.inference_mode():
        for start in range(0,len(rows),16):
            batch=rows[start:start+16]
            enc=tok([' '.join(x) for x,_ in batch],return_offsets_mapping=True,return_tensors='pt',padding=True)
            offsets=enc.pop('offset_mapping').tolist()
            probs=model(**enc).logits.softmax(-1).numpy()
            for b,(x,_) in enumerate(batch):
                end=np.cumsum([len(w)+1 for w in x])-1
                beg=end-np.array(list(map(len,x)))
                aligned=[[j for j,(l,r) in enumerate(offsets[b]) if l<r and r>a and l<z]
                         for a,z in zip(beg,end)]
                for side,k in enumerate((-1,0)):
                    p=probs[b,[ix[k] for ix in aligned]]
                    # Unsupported dash and colon are abstentions.
                    mapped=np.zeros((len(x),5))
                    mapped[:,:4]=p[:,[0,2,1,3]]
                    mapped[:,0]+=p[:,4:].sum(1)
                    out[side].append(mapped)
    return out


def member(folder,rows):
    import torch
    from safetensors.torch import load_file
    from tokenizers import Tokenizer
    from transformers import AutoConfig,AutoModel
    def path(f):return fetch('dewpoint',folder+'/'+f)
    settings=json.loads(path('config.json').read_text())
    kind=settings.pop('model_type')
    if kind=='modernbert':
        settings['global_rope_theta']=settings['rope_parameters']['full_attention']['rope_theta']
        settings['local_rope_theta']=settings['rope_parameters']['sliding_attention']['rope_theta']
    settings.pop('dtype',None)
    config=AutoConfig.for_model(kind,**settings)
    config._attn_implementation='eager'
    with torch.device('meta'):
        model=AutoModel.from_config(config,trust_remote_code=False,
                    **({'add_pooling_layer':False} if kind=='xlm-roberta' else {}))
    state=load_file(str(path('model.safetensors')),device='cpu')
    print('PL64 keys',folder,list(state)[:6],list(state)[-6:])
    keys=model.state_dict()
    first=next(k for k in keys if k.endswith(('word_embeddings.weight','tok_embeddings.weight')))
    prefix=next(k[:-len(first)] for k in state if k.endswith(first))
    missing=[k for k in keys if prefix+k not in state]
    other=[(k,tuple(v.shape)) for k,v in state.items() if not k.startswith(prefix) or k[len(prefix):] not in keys]
    print('PL64 head',folder,missing[:6],other[:10])
    assert not missing
    # Construct again on CPU to initialize nonpersistent position buffers.
    del model,keys
    model=AutoModel.from_config(config,trust_remote_code=False,
                 **({'add_pooling_layer':False} if kind=='xlm-roberta' else {}))
    model.load_state_dict({k:state[prefix+k] for k in model.state_dict()},strict=True)
    model.eval()
    heads=[k for k,shape in other if shape==(5,config.hidden_size)]
    assert len(heads)==1,other[:10]
    head=heads[0]
    weight=state[head].float()
    bias=state[head.removesuffix('weight')+'bias'].float()
    # Both published members add a residual MLP before their output heads.
    projection=torch.nn.Sequential(torch.nn.Linear(config.hidden_size,config.hidden_size),
                 torch.nn.GELU(),torch.nn.LayerNorm(config.hidden_size,eps=1e-5))
    projection.load_state_dict({k:state['trunk.'+k] for k in projection.state_dict()},strict=True)
    projection.eval()
    del state
    tok=Tokenizer.from_file(str(path('tokenizer.json')))
    tok.no_truncation()
    tok.no_padding()
    out=[]
    with torch.inference_mode():
        for start in range(0,len(rows),12):
            batch=rows[start:start+12]
            docs=tok.encode_batch([list(w) for w,_ in batch],is_pretokenized=True)
            width=max(len(d.ids) for d in docs)
            assert width<=508
            ids=torch.tensor([d.ids+[config.pad_token_id]*(width-len(d.ids)) for d in docs])
            mask=torch.tensor([[1]*len(d.ids)+[0]*(width-len(d.ids)) for d in docs])
            hidden=model(input_ids=ids,attention_mask=mask).last_hidden_state
            for b,(words,_) in enumerate(batch):
                pos=[docs[b].word_ids.index(i) for i in range(len(words))]
                h=hidden[b,pos]
                logits=torch.nn.functional.linear(h+projection(h),weight,bias)
                out.append(logits.softmax(-1).numpy())
            if start%600==0:print('PL64 processed',folder,start)
    return out


def calibrated(probs,config):
    assert config['punct_labels']==['O','COMMA','PERIOD','QUESTION','EXCLAM']
    bias=config.get('punct_bias_per_lang',{}).get('pl',config['punct_bias'])
    print('PL64 calibration',bias)
    out=[]
    for p in probs:
        y=p*np.exp(bias)
        out.append(y/y.sum(1,keepdims=True))
    return out


def restored(key,validation,tests):
    import torch
    torch.set_num_threads(3)
    torch.set_num_interop_threads(1)
    rows=sum([*validation.values(),*tests.values()],[])
    def report(name,p): evaluate(name,p,validation,tests)
    if key=='restorer':
        report('existing',previous(rows))
        report(key,mlp(rows))
    elif key=='kredor':
        end,first=kredor(rows)
        report('kredor',end)
        report('kredor-first',first)
    elif key=='dewpoint':
        config=json.loads(fetch(key,'ensemble_config.json').read_text())
        assert config['weights']==[0.5,0.5]
        results=[]
        for folder in config['members']:
            prob=member(folder,rows)
            results.append(prob)
            gc.collect()
            own=json.loads(fetch(key,folder+'/vpunct_config.json').read_text())
            report(folder,calibrated(prob,own))
        report(key,calibrated([(p+q)*0.5 for p,q in zip(*results,strict=True)],config))
    else: raise ValueError(key)
