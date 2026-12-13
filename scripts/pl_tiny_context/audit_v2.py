"""Count all visible changes, including incorrect-to-incorrect changes."""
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
        print(name,part,'changed, still wrong, missing among still wrong',
              (j!=0).sum(),((j!=0)&(y!=0)&(j!=y)).sum(),((j!=0)&(y<0)).sum())
