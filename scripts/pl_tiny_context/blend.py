"""Combine the v2 joint model with a comma prior trained on all train positions."""
from joint import *
from scipy.special import expit

def blended(rows,p,prior):
    # Preserve the learned word marginal, average conditional logits.
    z=score(prior,(features(ctx,w,'comma') for ctx,_,_,opts in rows for w in opts))
    mass=p.sum(axis=2)
    cond=expit((z.reshape(mass.shape)+np.log(p[:,:,1]/p[:,:,0]))*.5)
    return np.stack((mass*(1-cond),mass*cond),axis=2)

if __name__=='__main__':
    data=read()
    prior=np.fromfile('comma.f32',dtype='<f4')
    for name in ['plain','student']:
        if not Path(name+'.f32').exists():continue
        model=np.fromfile(name+'.f32',dtype='<f4')
        for part in ('dev','test','lfg'):
            rows=data[part]
            p=blended(rows,probs(model,rows),prior)
            if part=='dev':
                limits=gates(rows,p)
                print(name,limits)
            report(rows,*decisions(p,*limits),part+' '+name+' blend')
