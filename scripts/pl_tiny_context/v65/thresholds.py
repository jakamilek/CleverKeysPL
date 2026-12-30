"""Explore thresholds on held-out existing signs only, never on a typing pause."""
import gzip
from pathlib import Path
from zlib import crc32

from data64 import build

model = memoryview(gzip.decompress(Path('src/main/assets/pl_tiny/v5.bin').read_bytes())).cast('b')
questions = set("czy kto co gdzie kiedy jak dlaczego czemu ile który która które skąd dokąd komu kogo czego czym jaki jaka jakie czyj czyja czyje którą którym jakiemu jaką którędy".split())


def question(words):
    def w(key):
        return model[65536+(crc32(key.encode()) & 65535)]
    score = w('b')+w('n'+str(min(len(words),10)))
    for i, v in enumerate(words[:3]):
        score += sum(w(str(i)+part) for part in ('w'+v,'s'+v[-3:],'t'+v[-2:],'f'+v[-1]))
    return score + sum(w('a'+v) for v in words[:8])


def eligible(words, labels):
    first = words[0]
    q = question(words)
    if len(words[-1]) == 1:
        return 0
    if first in questions:
        return q if q >= 6 and (1 not in labels or first == 'czy') else 0
    if q >= 0:
        return q if 1 not in labels and q >= 24 else 0
    if len(words) < 4 or first in {'a','to','może','ale','chyba','więc','że','jednak'}:
        return 0
    if any(v in questions or v in {'ty','wy','wam','ci','cię','ciebie','pani','pan','może','można','tak','prawda'}
           or v.endswith(('sz','ś','my','cie','by','byś','byśmy')) for v in words):
        return 0
    return q


if __name__ == '__main__':
    _, validation, tests = build()
    for name, items in [('dev',validation['whole']), ('test',tests['normal']+tests['complex']+tests['questions'])]:
        scored = [(eligible(x,y),y[-1]) for x,y in items]
        print('CK65',name,'totals',*[sum(t == label for q,t in scored) for label in (2,3)])
        for cutoff in (-96, -88, -80, -72, -64, -56, -48, -40, 6, 24, 32, 40):
            print('CK65',name,cutoff,*[sum(t == label and (q <= cutoff if cutoff < 0 else q >= cutoff)
                                          for q,t in scored) for label in (2,3)])
