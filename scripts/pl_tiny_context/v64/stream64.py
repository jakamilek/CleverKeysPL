"""Measure punctuation delay at a fixed gap while the user continues typing."""
import hashlib
from pathlib import Path
from tempfile import TemporaryDirectory
import numpy as np
import torch
import torch.ao.quantization as q
from transformers import AutoModelForTokenClassification,AutoTokenizer
from data64 import build,evaluate
from ready64 import SOURCES


def gaps(tests):
    examples=[]
    for words,gold in tests['pair']:
        pos=next(i for i,c in enumerate(gold) if c in (2,3))
        examples.append(('boundary',words,pos,gold[pos]))
    # Choose one gap per sentence per class, with 3 words on both sides.
    for category,mark in [('empty',0),('comma',1)]:
        for words,gold in tests['normal']+tests['complex']+tests['questions']:
            positions=[i for i in range(2,len(words)-3) if gold[i]==mark]
            if positions:
                k=int(hashlib.sha256(' '.join(words).encode()).hexdigest(),16)%len(positions)
                examples.append((category,words,positions[k],mark))
    return examples


def run():
    torch.set_num_threads(3)
    torch.set_num_interop_threads(1)
    _,validation,tests=build()
    name,rev=SOURCES['kredor']
    tok=AutoTokenizer.from_pretrained(name,revision=rev,trust_remote_code=False)
    model,info=AutoModelForTokenClassification.from_pretrained(name,revision=rev,trust_remote_code=False,
                use_safetensors=False,weights_only=True,output_loading_info=True)
    assert model.config._commit_hash==rev
    assert not any(info[k] for k in ('missing_keys','mismatched_keys','error_msgs'))
    assert [model.config.id2label[i] for i in range(6)]==['0','.',',','?','-',':']
    model.eval()

    @torch.inference_mode()
    def infer(rows):
        out=[]
        for start in range(0,len(rows),16):
            batch=rows[start:start+16]
            enc=tok([' '.join(x) for x in batch],return_offsets_mapping=True,return_tensors='pt',padding=True)
            offsets=enc.pop('offset_mapping').tolist()
            enc['token_type_ids']=torch.zeros_like(enc.input_ids)
            probs=model(**enc).logits.softmax(-1).numpy()
            for b,x in enumerate(batch):
                end=np.cumsum([len(w)+1 for w in x])-1
                beg=end-np.array(list(map(len,x)))
                aligned=[max(j for j,(l,r) in enumerate(offsets[b]) if l<r and r>a and l<z)
                         for a,z in zip(beg,end)]
                p=probs[b,aligned]
                mapped=np.zeros((len(x),5))
                mapped[:,:4]=p[:,[0,2,1,3]]
                mapped[:,0]+=p[:,4:].sum(1)
                out.append(mapped)
        return out

    examples=gaps(tests)
    for mode in ('fp32','int8'):
        if mode=='int8':
            model=q.quantize_dynamic(model,{torch.nn.Linear:q.default_dynamic_qconfig,
                                           torch.nn.Embedding:q.float_qparams_weight_only_qconfig},inplace=True)
        with TemporaryDirectory() as tmp:
            file=Path(tmp)/'model.pt'
            torch.save(model.state_dict(),file)
            print('PL64 size',mode,file.stat().st_size)
        if mode=='int8':
            full=sum([*validation.values(),*tests.values()],[])
            evaluate('kredor-int8',infer([x for x,y in full]),validation,tests)
        for delay in (0,1,2,3):
            results=infer([x[:pos+1+delay] for _,x,pos,_ in examples])
            for group in ('boundary','empty','comma'):
                pairs=[(p[pos],c) for p,(tag,x,pos,c) in zip(results,examples,strict=True) if tag==group]
                for cutoff in (0,0.9):
                    cm=np.zeros((4,4),int)
                    for dist,c in pairs:
                        idx=int(dist.argmax())
                        cm[c,idx if dist[idx]>=cutoff else 0]+=1
                    print('PL64 gap',mode,delay,group,cutoff,*cm.flatten().tolist())


if __name__=='__main__':
    run()
