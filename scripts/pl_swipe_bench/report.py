"""Validate trace alignment, summarize exact and folded candidate matches."""
import statistics
import sys
from pathlib import Path

root = Path(sys.argv[1])
fold = str.maketrans("ąćęłńóśźż", "acelnoszz")
truth = [s.split() for s in (root/"truth").read_text().splitlines()]
assert len(truth) == 10000 and len({w for _,w,_ in truth}) == 2500
assert all(i == str(n) for n,(i,_,_) in enumerate(truth))
assert [s.split(" ", 1)[0] for s in (root/"traces").read_text().splitlines()] == [i for i,_,_ in truth]
pred = {}
for engine in sys.argv[2:] or ["geo","ctc","open"]:
    rows = (root/(engine+".tsv")).read_text().splitlines()
    assert len(rows) == len(truth)
    pred[engine] = []
    for (i,word,level), row in zip(truth,rows):
        j,ns,slate = row.split("\t")
        assert i == j and int(ns) > 0
        words = slate.split()
        assert len(words) <= 3
        pred[engine].append((words[:1] == [word], word in words, not words,
                             any(x.translate(fold) == word.translate(fold) for x in words), int(ns)/1e6))
    print(engine, "group N top1 top3 empty folded3 p50_ms p95_ms")
    groups = {"all": lambda w,l: True, "short": lambda w,l: len(w)<=3,
              "PL": lambda w,l: not w.isascii(), "plain": lambda w,l: w.isascii(),
              "po": lambda w,l: w=="po"}
    for level in ("4","12","21","30"):
        groups[level] = lambda w,l,n=level: l == n
    for name, test in groups.items():
        subset = [r for r,(_,w,l) in zip(pred[engine],truth) if test(w,l)]
        if not subset:
            continue
        times = sorted(r[4] for r in subset)
        print(name,len(subset),*(sum(x) for x in list(zip(*subset))[:4]),
              round(statistics.median(times),2),round(times[int(.95*(len(times)-1))],2))
if len(pred)==3:
    print("top3 correctness by engine (1=hit, 0=miss)", *pred)
    from collections import Counter
    print(sorted(Counter("".join(str(int(v[1])) for v in group)
                         for group in zip(*pred.values())).items()))
    # Four observations from one word form a cluster. Descriptive paired SE only.
    from itertools import combinations
    for a,b in combinations(pred,2):
        for slot in (0,1):
            delta = Counter()
            for (_,w,_),x,y in zip(truth,pred[a],pred[b]):
                delta[w] += (int(x[slot])-int(y[slot]))*25
            assert len(delta)==2500
            se = statistics.stdev(delta.values())/len(delta)**0.5
            print(a,b,("top1","top3")[slot],"delta_pp",round(statistics.mean(delta.values()),2),
                  "word_SE_pp", round(se,2))
if len(pred) >= 2:
    from collections import Counter
    from itertools import combinations
    # Exploratory, no parameter fitting. Score existing proposals only.
    def slates(engine):
        return [s.split("\t")[2].split() for s in (root/(engine+".tsv")).read_text().splitlines()]
    for a,b in combinations(pred,2):
        top1 = top3 = 0
        breakdown = {}
        for (_,w,level),left,right in zip(truth, slates(a), slates(b)):
            points = Counter()
            for row in (left,right):
                for i,word in enumerate(row):
                    points[word] += 3-i
            ranked = [word for word,_ in points.most_common(3)]
            top1 += ranked[:1] == [w]
            top3 += w in ranked
            if (a,b) == ("geo","open"):
                for name, test in groups.items():
                    if test(w,level):
                        block = breakdown.setdefault(name,Counter())
                        block["n"] += 1
                        block["first"] += ranked[:1] == [w]
                        block["three"] += w in ranked
                        block["gain"] += w in ranked and w not in left
                        block["loss"] += w in left and w not in ranked
        print("experimental 3/2/1", a,b,top1,top3)
        if breakdown:
            assert top3 == sum(v[1] for v in pred[a]) + breakdown["all"]["gain"] - breakdown["all"]["loss"]
            print("combined vs geo: group N top1 top3 gains losses")
            for name in sorted(breakdown):
                print(name, *(breakdown[name][k] for k in ("n","first","three","gain","loss")))
