"""Generate one shared trace file. No model or decoder is used here."""
import hashlib
import math
from pathlib import Path
import random
import re
import subprocess
import sys
import tempfile
import zipfile

dst = Path(sys.argv[1])
dst.mkdir(exist_ok=True)
validation = "--holdout" in sys.argv
rng = random.Random(20261213 if validation else 20261212)
fold = str.maketrans("ąćęłńóśźż", "acelnoszz")
lex = dst / "lex.tsv"
keyfile = dst / "keys.tsv"
keys = {}
for r, (letters, start) in enumerate([("qwertyuiop", 50), ("asdfghjkl", 100), ("zxcvbnm", 200)]):
    for i, ch in enumerate(letters):
        keys[ch] = (start + 100*i, (r + 0.5)*400/3)
with keyfile.open("w") as out:
    print("letter\tcx\tcy\thalf_w\thalf_h", file=out)
    for k, (x, y) in sorted(keys.items()):
        print(k, x/1000, y/400, 0.05, 1/6, sep="\t", file=out)
if sys.argv[2] == "proxy":
    from wordfreq import iter_wordlist, zipf_frequency
    with lex.open("w") as out:
        n = 0
        for word in iter_wordlist("pl"):
            if re.fullmatch("[a-ząćęłńóśźż]{2,20}", word):
                print(word, min(255, max(1, round(32*zipf_frequency(word, "pl")))), sep="\t", file=out)
                n += 1
                if n == 205550:
                    break
else:
    pack = Path(sys.argv[2])
    digest = hashlib.sha256(pack.read_bytes()).hexdigest()
    with tempfile.TemporaryDirectory() as tmp:
        if digest == "9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1":
            # Use the same CKDT reader as for a complete archive. No metadata is required.
            wrapper = Path(tmp) / "input.zip"
            with zipfile.ZipFile(wrapper, "w") as archive:
                archive.write(pack, "dictionary.bin")
            pack = wrapper
        elif digest != "30a1a296e0478d6ac89af59bbb28410c18d462e39815611e692db85c6238634a":
            raise ValueError("Unexpected v13 SHA-256")
        with lex.open("w") as out:
            subprocess.run(["java", "-cp", sys.argv[3]+"/*", "ReplayKt", "extract", pack], stdout=out, check=True)
words = [row.split("\t")[0] for row in lex.read_text().splitlines()]
assert len(set(words)) == len(words) == 205550
pool = [w for w in words if re.fullmatch("[a-z]{2,20}", w.translate(fold)) and len(set(w.translate(fold))) > 1]
if "--pdb" in sys.argv:
    if validation:
        raise ValueError("PDB and holdout are separate modes")
    from context_probe import sample
    root, split = sys.argv[sys.argv.index("--pdb")+1:]
    items = sample(root, set(pool), dst, rng, split)
else:
    if validation:
        previous = Path(sys.argv[sys.argv.index("--holdout")+1])
        if (previous/"lex.tsv").read_bytes() != lex.read_bytes() or previous.resolve() == dst.resolve():
            raise ValueError("Holdout needs a different directory and the same lexicon")
        banned = {row.split()[1].translate(fold) for row in (previous/"truth").read_text().splitlines()}
        pool = [w for w in pool if w.translate(fold) not in banned]
    short = [w for w in pool if len(w) <= 3]
    chosen = set("po ze że się pisze piszę praca pracą łódź sadza sądzą".split()) & set(pool)
    for group, count in [(short, 250), (pool[:5000], 1250), (pool[5000:50000], 2000), (pool[50000:], 2500)]:
        chosen.update(rng.sample([w for w in group if w not in chosen], count-len(chosen)))
    items = [(w, level) for w in sorted(chosen) for level in (4, 12, 21, 30)]
    rng.shuffle(items)
# Piecewise linear movement with temporal smoothing, global offset and key jitter.
def trace(word, noise):
    shift = [rng.gauss(0, noise*0.4) for _ in range(2)]
    targets = [[c + shift[j] + rng.gauss(0, noise) for j, c in enumerate(keys[ch])]
               for ch in word.translate(fold)]
    pts = [targets[0]]
    speed = rng.uniform(24, 55)
    for a, b in zip(targets, targets[1:]):
        steps = max(3, round(math.dist(a, b) / speed))
        for t in range(1, steps+1):
            pts.append([x+(y-x)*t/steps for x, y in zip(a, b)])
    for _ in range(2):
        pts = [pts[0]] + [[(a+2*b+c)/4 for a,b,c in zip(*pts[i-1:i+2])]
                          for i in range(1, len(pts)-1)] + [pts[-1]]
    return " ".join(f"{x:.3f} {y:.3f} {i*12}" for i, (x,y) in enumerate(pts))
with (dst/"traces").open("w") as out, (dst/"truth").open("w") as ref:
    for i,(w,level) in enumerate(items):
        print(i, trace(w, level), file=out)
        print(i, w, level, file=ref)
