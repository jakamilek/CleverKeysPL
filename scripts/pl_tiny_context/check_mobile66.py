"""Reproduce the two sources of comma proposals on the restoration split.
No editor, history, SGJP clause overrides or incomplete words in this test."""
import tempfile
from pathlib import Path
import numpy as np
from data64 import build, parse, CHAT
from check_commas61 import CASES
from ready64 import previous
from v66.mobile import export, evaluate


def compare(predict, rows, name):
    signals = []
    baseline = previous(rows)
    for (x,y), old in zip(rows, baseline, strict=True):
        p = predict(x)
        if p is None:
            p = np.zeros((len(x),5))
        neural = np.array([s[1] if w != 'ze' else 0 for s,w in zip(p[:-1],x[1:],strict=True)])
        gold = np.array(y[:-1]) == 1
        legacy = old[:-1,1] > .5
        signals.append(np.stack([gold, legacy, neural],axis=1))
        if name == 'fixtures' and len(x) > 10:
            print('CK66 fixture', x, np.flatnonzero(gold), np.flatnonzero(legacy), neural.round(3))
    gold, legacy, neural = np.concatenate(signals).T
    gold = gold.astype(bool)
    old = legacy.astype(bool)
    for kind, selected in [('legacy',old), ('add-high',old | (neural >= .9)),
                           ('with-preview',old | (neural >= .65)),
                           ('agree-or-high',(old & (neural >= .4)) | (neural >= .9))]:
        tp = sum(gold & selected)
        fp = sum(~gold & selected)
        fn = sum(gold & ~selected)
        print('CK66 replay',name,kind,'TP FP FN F1',tp,fp,fn,round(2*tp/(2*tp+fp+fn),4))


if __name__ == '__main__':
    with tempfile.TemporaryDirectory() as tmp:
        predict = export(Path(tmp))
        evaluate(predict)
        _, _, tests = build()
        compare(predict, tests['normal']+tests['complex']+tests['questions'], 'corpus')
        compare(predict, [parse(s) for s in CASES+CHAT], 'fixtures')
