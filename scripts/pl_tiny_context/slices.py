"""Audit without fitting thresholds on the test data."""
from joint import *
d=read()
for name in ['plain','student']:
    weights=np.fromfile(name+'.f32',dtype='<f4')
    limits=gates(d['dev'],probs(weights,d['dev']))
    for part in ['test','lfg']:
        data=d[part]
        y,c=truth(data)
        p=probs(weights,data)
        j,a=decisions(p,*limits)
        _,a0=decisions(p,0,.5)
        same=np.array([opts[0].translate(fold)==opts[idx].translate(fold)
                       for (_,_,_,opts),idx in zip(data,j)])
        print(name,part,'changed across folds, gains, losses',
              (~same).sum(),((~same)&(j==y)).sum(),((~same)&(y==0)).sum())
        levels=np.array([json.loads(l)[1] for l,r in zip(open('labels.jsonl'),open('decoded.tsv'),strict=True)
                         if len(r.split())==5 and json.loads(l)[0]==part])
        for noise in [12,21,30,39]:
            mask=levels==noise
            print(noise,mask.sum(),(mask&(y==0)).sum(),(mask&(y==-1)).sum(),(mask&(j==y)).sum())
        manual=probs(weights,[(ctx,w,c,[w]) for ctx,w,c,opts in data])
        _,m=decisions(manual,*limits)
        print('manual TP FP FN',sum(m&c),sum(m&~c),sum(~m&c))
