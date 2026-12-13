"""Public PDB training split only. Export anonymous quantized teacher targets."""
import base64, hashlib, random, re, zlib
from collections import Counter, defaultdict
from pathlib import Path

MODEL='allegro/herbert-base-cased'
REV='50e33e0567be0c0b313832314c586e3df0dc2297'
SHA='2962577ea44bd2ab9b1139e5d8ac047c9645cdf7d702e01041d5c07ffbc4f8d6'
fold=str.maketrans('ąćęłńóśźż','acelnoszz')

def queries(text):
    assert hashlib.sha256(text.encode()).hexdigest()==SHA
    rows=[]
    counts=Counter()
    seen=set()
    for line in text.splitlines():
        norm=' '.join(line.lower().split())
        if norm in seen: continue
        seen.add(norm)
        ctx=[]
        for m in re.finditer(r'[^\W\d_]+|\d+|[^\s\w]',line):
            w=m[0]
            if w in '.!?…':
                ctx=[]
                continue
            if ctx and w.isalpha() and w.islower() and line[m.start()-1].isspace():
                left=ctx[:-1] if ctx[-1]==',' else ctx
                if left and left[-1].isalnum():
                    rows.append((tuple(left[-24:]),w))
                    counts[w]+=1
            ctx.append(w)
    groups=defaultdict(list)
    for w in counts:
        groups[w.translate(fold)].append(w)
    pairs=[]
    for ctx,w in rows:
        options=groups[w.translate(fold)]
        if len(options)>1:
            a,b=sorted((w,max((v for v in options if v!=w),key=counts.get)))
            pairs.append((ctx,a,b))
    return random.Random(247).sample(pairs,min(8192,len(pairs)))

def infer():
    import torch
    from transformers import AutoTokenizer, AutoModelForMaskedLM
    torch.set_num_threads(3)
    text=''.join(line[9:]+'\n' for line in Path('train.conllu').read_text().splitlines()
                 if line.startswith('# text = '))
    rows=queries(text)
    assert hashlib.sha256(repr(rows).encode()).hexdigest()=='0f44960c27f61e59d1bbe80b5f0baf1d9db359faa2634f0bedd8d5fbbffe9146'
    tok=AutoTokenizer.from_pretrained(MODEL,revision=REV,trust_remote_code=False)
    model=AutoModelForMaskedLM.from_pretrained(MODEL,revision=REV,trust_remote_code=False).eval()
    assert model.config._commit_hash==REV
    def ids(s):
        return tok.encode(s,add_special_tokens=False)
    # Whole-word masking, teacher sees exactly the same prefix for both options.
    jobs=[]
    for i,(ctx,a,b) in enumerate(rows):
        left=ids(' '.join(ctx))[-64:]
        for j,w in enumerate((a,b)):
            t=ids(w)
            assert t and tok.unk_token_id not in t
            jobs.append((i,j,left,t))
    scores=torch.zeros(len(rows),2)
    jobs.sort(key=lambda x:len(x[2])+len(x[3]))
    with torch.inference_mode():
        for start in range(0,len(jobs),48):
            batch=jobs[start:start+48]
            inputs=[]; pos=[]; targets=[]
            for n,(_,_,left,t) in enumerate(batch):
                inputs.append([tok.cls_token_id]+left+[tok.mask_token_id]*len(t)+[tok.sep_token_id])
                pos.extend((n,1+len(left)+k) for k in range(len(t)))
                targets.extend(t)
            width=max(map(len,inputs))
            x=torch.tensor([v+[tok.pad_token_id]*(width-len(v)) for v in inputs])
            hidden=model.bert(input_ids=x,attention_mask=x.ne(tok.pad_token_id).long()).last_hidden_state
            r,c=zip(*pos)
            logits=model.cls.predictions(hidden[list(r),list(c)]).log_softmax(-1)
            values=logits[torch.arange(len(targets)),targets]
            off=0
            for i,j,_,t in batch:
                scores[i,j]=values[off:off+len(t)].mean()
                off+=len(t)
    assert torch.isfinite(scores).all()
    data=bytes((255*torch.sigmoid((scores[:,1]-scores[:,0])/2)).round().int().tolist())
    print('TEACHER_DIGEST',len(data),hashlib.sha256(data).hexdigest())
    blob=base64.b64encode(zlib.compress(data)).decode()
    for i in range(0,len(blob),300):
        print('TEACHER_DIST',blob[i:i+300])

if __name__=='__main__':
    infer()
