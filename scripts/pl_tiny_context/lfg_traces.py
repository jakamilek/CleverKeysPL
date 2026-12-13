"""Generate independent training/development slates. Reuse the frozen v2 geometry."""
from pathlib import Path
import hashlib
assert hashlib.sha256(Path('external.txt').read_bytes()).hexdigest()=='67960b11888e0de9c628b6945b58fac37d8e95c43cdc4cdcd81c6733f7d42eca'
src=Path(__file__).with_name('gestures.py').read_text()
exec(src[:src.index('seen=set()')])
seen=set()
import sys
prefix='d-' if '--dev' in sys.argv else 'l-'
part='ldev' if prefix=='d-' else 'external'
if prefix=='d-':
    assert hashlib.sha256(Path('ldev.txt').read_bytes()).hexdigest()=='0ad88c8464db164c8695b5a7e88308f7187e3efb03799150a8782f6567214627'
    for _ in samples('external',seen,{}): pass
with open(prefix+'traces','w') as out,open(prefix+'labels.jsonl','w') as labels:
    idx=0
    rng=random.Random(31015 if part=='external' else 31016)
    for ctx,w,c,_ in samples(part,seen,{}):
        if w not in lex or not re.fullmatch('[a-z]{2,20}',w.translate(fold)) or len(set(w.translate(fold)))<2:
            continue
        level=rng.choice([12,21,30,39])
        print(idx,trace(w,level),file=out)
        print(json.dumps([part,level,ctx,w,c],ensure_ascii=False),file=labels)
        idx+=1
