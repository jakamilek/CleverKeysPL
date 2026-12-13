from v3 import *
rank=np.fromfile('rank.i8',dtype='i1')
prior=np.fromfile('comma.i8',dtype='i1')
for prefix,part in [('d-','ldev'),('','test'),('','lfg')]:
    rows=read(prefix,{part})
    z,cm=calc(rows,rank,prior)
    y,c=gold(rows)
    j=decide(z,10,.81)
    k=decide(z,3,.84)
    a=np.where((j==0)&(z[:,:10].argmax(1)<3),k,j)
    print(part,len(rows),sum(a!=0),sum((a!=0)&(a==y)),sum((a!=0)&(y==0)),sum(a==y),sum(a>=3))
