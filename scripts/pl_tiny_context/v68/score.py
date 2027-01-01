"""Generate one set of INT8 scores for every variant. No editor or user data."""
from pathlib import Path
from tempfile import TemporaryDirectory
from data64 import build, LABELS
from v66.mobile import export

from slates617 import generate

training, validation, groups = build()
generate(training, validation['whole'])
cases = [("UD", " ".join(w + (LABELS[t] if t else "") for w,t in zip(words, tags, strict=True)))
         for name in ("normal","complex","questions") for words,tags in groups[name]]
assert len(cases) == 835
cases.extend(("examples", line) for line in Path(__file__).with_name("examples.txt").read_text().splitlines())
cases.extend(("syntax", line) for line in Path(__file__).with_name("syntax.txt").read_text().splitlines())
cases.extend(("boundaries", line) for line in Path(__file__).with_name("boundaries.txt").read_text().splitlines())
with TemporaryDirectory() as tmp, open("scores68.tsv","w") as out:
    predict = export(Path(tmp))
    for group, text in cases:
        words = text.lower().replace(",", "")[:-1].split()
        scores = predict(words) if 3 <= len(words) <= 32 else None
        values = [0.0]*len(words) if scores is None else scores[:,1]
        print(group, text, " ".join(map(str,values)), sep="\t", file=out)
