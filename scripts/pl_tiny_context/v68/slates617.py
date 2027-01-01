"""Public dev pairs only. No path, profile or editor input; no APK asset."""
from collections import Counter, defaultdict
from difflib import SequenceMatcher
from math import log


def generate(training, validation):
    # Exclude artificial sentence joins and truncated rows by using only
    # sequences ending in a terminal and without internal terminals.
    rows = {x for x,y in training if y[-1] >= 2 and max(y[:-1]) < 2}
    assert not rows.intersection(x for x,_ in validation)
    freq = Counter(w for x in rows for w in x)
    counts = Counter()
    def context(x,i,both):
        for d in (-2,-1,1,2):
            if (both or d < 0) and 0 <= i+d < len(x):
                yield d,x[i+d]
    for x in rows:
        for i,w in enumerate(x):
            counts.update((w,k) for k in context(x,i,True))
    buckets = defaultdict(list)
    for w in sorted(freq):
        if len(w) >= 4 and freq[w] >= 2:
            buckets[w[0],w[-1]].append(w)
    def predict(x,i,a,b,both):
        keys = list(context(x,i,both))
        def score(w):
            support = sum(counts[w,k] for k in keys)
            return support, sum(log((counts[w,k]+0.5)/(freq[w]+5))
                                for k in keys if counts[a,k]+counts[b,k])
        sa,u = score(a)
        sb,v = score(b)
        if abs(u-v) < log(2) or (sa if u > v else sb) < 2:
            return '-'
        return a if u > v else b
    cases = []
    for x,_ in validation:
        for i,w in enumerate(x):
            if len(w) < 4 or freq[w] < 2:
                continue
            similar = [(SequenceMatcher(None,w,b).ratio(),b) for b in buckets[w[0],w[-1]]
                       if w != b and abs(len(w)-len(b)) <= 2]
            if similar and max(similar)[0] >= 0.6:
                cases.append(('dev',x,i,max(similar)[1]))
    assert cases
    for sentence,i,b in [('podał mi rękę',0,'pisał'),('podał mi dokumenty',0,'padał'),
                         ('padał deszcz przez cały dzień',0,'podał'),
                         ('złożyłem podanie o pracę',1,'pisanie')]:
        cases.append(('probe',sentence.split(),i,b))
    with open('slates617.tsv','w') as stream:
        for group,x,i,alt in cases:
            print(group,' '.join(x),i,alt,*(predict(x,i,x[i],alt,both)
                  for both in (False,True)),sep='\t',file=stream)
    print('CK617 train',len(rows),'dev sentences',len(validation),'paired sites',len(cases)-4)
