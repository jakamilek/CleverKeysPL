"""Re-run the selected test positions with the actual geometric default cap."""
from v3 import *
skip={s:overlaps(s) for s in ['test','lfg']}
with open('traces') as tr,open('decoded.tsv') as op,open('labels.jsonl') as lab,open('hybrid.tsv') as hy,open('m-traces','w') as t,open('m-decoded.tsv','w') as o,open('m-meta','w') as m:
    for trace,extra,label,combined in zip(tr,op,lab,hy,strict=True):
        part,noise,ctx,w,c=json.loads(label)
        if part not in skip or (tuple(ctx),w,c) in skip[part]:continue
        t.write(trace)
        o.write(extra)
        print(part,' '.join(ctx),w,' '.join(combined.split('\t')[-1].split()[:10]),sep='\t',file=m)
