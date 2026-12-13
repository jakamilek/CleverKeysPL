"""Simulate tapping an explicitly chosen word. No alternative is allowed."""
from joint import *
from blend import blended
from scipy.special import expit

def check(rows,p,threshold=None):
    labels=np.array([r[2] for r in rows])
    if threshold is None:
        threshold=1.1
        for t in np.arange(50,101)/100:
            a=p>=t
            if a.sum()>=20 and labels[a].mean()>=.97:
                threshold=t
                break
    a=p>=threshold
    print('threshold TP FP FN',threshold,(a & labels).sum(),(a & ~labels).sum(),(~a & labels).sum())
    return threshold

if __name__=='__main__':
    data=read()
    prior=np.fromfile('comma.f32',dtype='<f4')
    for name in ['plain','student']:
        if not Path(name+'.f32').exists():continue
        model=np.fromfile(name+'.f32',dtype='<f4')
        cuts={}
        for part in ('dev','test','lfg'):
            rows=[(ctx,w,c,[w]) for ctx,w,c,opts in data[part]]
            p=probs(model,rows)
            for key,prob in [('joint',p[:,0,1]),('blend',blended(rows,p,prior)[:,0,1]),
                            ('v1',expit(score(prior,(features(ctx,w,'comma') for ctx,w,_,_ in rows))))]:
                print(name,part,key,end=' ')
                cuts[key]=check(rows,prob,cuts.get(key))
