"""Frozen encoders + learned punctuation heads, and a separate small CNN student."""
from zlib import crc32
import numpy as np
import torch
from torch import nn
from torch.nn import functional as F
from transformers import AutoModel, AutoTokenizer
from more.run import MODELS
from data64 import split, evaluate


def seed():
    torch.manual_seed(641)


def extract(key, rows):
    name,rev,safe=MODELS[key]
    tok=AutoTokenizer.from_pretrained(name,revision=rev,trust_remote_code=False)
    model,info=AutoModel.from_pretrained(name,revision=rev,trust_remote_code=False,
        output_loading_info=True,weights_only=True,use_safetensors=safe,
        add_pooling_layer=False,attn_implementation='eager')
    print('PL64 encoder',key,rev,repr(info)[:420])
    assert model.config._commit_hash==rev and tok.is_fast
    assert not any(info.get(k) for k in ('missing_keys','mismatched_keys','error_msgs'))
    assert all(k.startswith(('cls.','lm_head.')) or k in ('pooler.dense.bias','pooler.dense.weight','embeddings.position_ids')
               for k in info.get('unexpected_keys',[]))
    model.eval()
    features=[None]*len(rows)
    order=sorted(range(len(rows)), key=lambda i:len(rows[i][0]))
    with torch.no_grad():
        for start in range(0,len(order),32):
            idx=order[start:start+32]
            texts=[' '.join(rows[i][0]) for i in idx]
            enc=tok(texts,return_offsets_mapping=True,return_tensors='pt',padding=True)
            offsets=enc.pop('offset_mapping').tolist()
            hidden=model(**enc).last_hidden_state
            for b,i in enumerate(idx):
                # Last subtoken of each word, excluding trailing separators.
                pos={end:k for k,(begin,end) in enumerate(offsets[b]) if begin<end}
                ends=(np.cumsum([len(w)+1 for w in rows[i][0]])-1).tolist()
                v=hidden[b,[pos[j] for j in ends]]
                features[i]=torch.cat([v,F.pad(v[1:],(0,0,0,1))],1)
            if start%2048==0:print('PL64 encoded',key,start)
    return torch.cat(features)


def teacher(key,train,rest):
    seed()
    x=extract(key,train+rest)
    y=torch.tensor([c for _,labels in train for c in labels])
    n=len(y)
    mu=x[:n].mean(0)
    x=(x-mu)/x[:n].std(0).clamp(min=0.05)
    clf=nn.Sequential(nn.Dropout(0.25),nn.Linear(x.size(1),128),nn.GELU(),
                      nn.Dropout(0.2),nn.Linear(128,4))
    opt=torch.optim.AdamW(clf.parameters(),lr=0.0015)
    for epoch in range(5):
        for batch in torch.randperm(n).split(1024):
            loss=F.cross_entropy(clf(x[batch]),y[batch])
            opt.zero_grad()
            loss.backward()
            opt.step()
    clf.eval()
    with torch.no_grad():
        logits=torch.cat([clf(a) for a in x.split(1024)])
    probs=F.pad(logits[n:].softmax(-1),(0,1)).numpy()
    return split(probs,rest),split((logits[:n]/1.3).softmax(-1).numpy(),train)


class Small(nn.Module):
    def __init__(self):
        super().__init__()
        self.word=nn.Embedding(8193,40,padding_idx=0)
        self.suffix=nn.Embedding(2049,20,padding_idx=0)
        self.inp=nn.Linear(64,64)
        self.stack=nn.ModuleList(nn.Sequential(nn.Conv1d(64,64,3,dilation=d,padding=d),
                     nn.GELU(),nn.Dropout(0.15)) for d in (1,2,4,1))
        self.norm=nn.ModuleList(nn.LayerNorm(64) for _ in self.stack)
        self.out=nn.Linear(64,4)

    def forward(self,x):
        mask=(x[:,:,0]!=0).unsqueeze(-1)
        z=self.inp(torch.cat([self.word(x[:,:,0]),self.suffix(x[:,:,1]),x[:,:,2:].float()],2))*mask
        for layer,norm in zip(self.stack,self.norm):
            z=norm(z+layer(z.transpose(1,2)).transpose(1,2))*mask
        return self.out(z)


def features(words):
    def h(s,m):return 1+crc32(s.encode())%m
    return torch.tensor([[h(w,8192),h(w[-3:],2048),int(i==0),int(i+1==len(words)),
                         int(i<3),int(len(w)<3)] for i,w in enumerate(words)])


def student(train,rest,soft=None):
    seed()
    net=Small()
    print('PL64 small parameters',sum(p.numel() for p in net.parameters()))
    opt=torch.optim.AdamW(net.parameters(),lr=0.003)
    x=[features(w) for w,_ in train]
    y=[F.one_hot(torch.tensor(labels),4).float() for _,labels in train]
    if soft is not None:
        y=[0.6*a+0.4*torch.from_numpy(b) for a,b in zip(y,soft,strict=True)]
    pad=nn.utils.rnn.pad_sequence
    for epoch in range(9):
        if epoch==7:opt.param_groups[0]['lr']=0.001
        for batch in torch.randperm(len(x)).split(96):
            xx=pad([x[i] for i in batch],batch_first=True)
            yy=pad([y[i] for i in batch],batch_first=True)
            loss=-(net(xx).log_softmax(-1)*yy).sum()/(xx[:,:,0]!=0).sum()
            opt.zero_grad()
            loss.backward()
            nn.utils.clip_grad_norm_(net.parameters(),1.)
            opt.step()
    net.eval()
    out=[]
    with torch.no_grad():
        for start in range(0,len(rest),64):
            batch=rest[start:start+64]
            probs=F.pad(net(pad([features(w) for w,_ in batch],batch_first=True)).softmax(-1),(0,1))
            out.extend(p[:len(w)].numpy() for p,(w,_) in zip(probs,batch))
    return out


def train_models(key,train,validation,tests):
    torch.set_num_threads(3)
    torch.set_num_interop_threads(1)
    rest=sum([*validation.values(),*tests.values()],[])
    if key=='small':
        evaluate(key,student(train,rest),validation,tests)
    else:
        pred,soft=teacher(key,train,rest)
        evaluate(key,pred,validation,tests)
        evaluate('small-'+key,student(train,rest,soft),validation,tests)
