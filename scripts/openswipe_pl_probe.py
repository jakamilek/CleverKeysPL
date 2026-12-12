"""Offline input check, no training or inference. Args: OpenSwipe clone, langpack clone, swipe-model.bin."""
import hashlib
import itertools
import json
from pathlib import Path
import subprocess
import sys
import tempfile

import numpy as np

REV = "bd385eae89a2b427675e03920ebf2bf9e5597de2"
PACK = "213866db876faa88f44a46bbacc147766d552dfdc3973ed5092e94e7de961ed3"
FOLD = str.maketrans("ąćęłńóśźż", "acelnoszz")


def run(root, words):
    sys.path.insert(0, str(root))
    import synth_swipes as synth
    import swipelib as lib

    class PolishLayout(lib.Layout):
        def fold(self, ch):
            return super().fold("l" if ch.lower() == "ł" else ch)

    base = lib.Layout(root / "qwerty.tsv")
    layout = PolishLayout(root / "qwerty.tsv")
    rng = np.random.default_rng(20261212)
    cases = ["Łódź", "ze", "że", "pisze", "piszę", "praca", "pracą", "sadza", "sądzą", "po"]
    traces = []
    for group in (words, cases):
        mismatches = 0
        for word in group:
            folded = word.lower().translate(FOLD)
            expected = "".join(k for k, _ in itertools.groupby(folded))
            seq = layout.word_keys(word)
            mismatches += base.word_keys(word) != seq
            if "".join(layout.labels[k] for k in seq) != expected or not 1 <= len(seq) <= 20:
                raise ValueError(word)
            doubles = {i for i, (_, g) in enumerate(itertools.groupby(folded)) if len(list(g)) > 1}
            aspect = 170.3125 / rng.integers(340, 440)
            xy = layout.key_array(aspect)[:, :2]
            pts, ts = synth.make_swipe(rng, xy, seq, doubles, layout.unit, aspect)
            x, y = pts.T / layout.unit
            if group is words:
                samples = np.stack((x, y / aspect, ts), axis=1).ravel()
                traces.append(" ".join(map(str, [word, expected, aspect, len(ts), *samples])))
            f, pos = lib.trace_to_input(x, y / aspect, ts, aspect, layout)
            if (f.shape != (64, 8) or pos.shape != (64, 2) or not np.isfinite(f).all()
                    or not np.isfinite(pos).all() or not (np.diff(ts) > 0).all()):
                raise ValueError(word)
        print(f"valid={len(group)} original_key_mismatches={mismatches}")


    return "\n".join(traces) + "\n"


if __name__ == "__main__":
    repo, pack, model = sys.argv[1:]
    data = (Path(pack) / "source/approved-practical-v13/approved.json").read_bytes()
    if hashlib.sha256(data).hexdigest() != PACK:
        raise ValueError("Unexpected v13 input")
    with tempfile.TemporaryDirectory() as tmp:
        for name in ("swipelib.py", "synth_swipes.py", "layouts/qwerty.tsv"):
            content = subprocess.check_output(["git", "-C", repo, "show", f"{REV}:scripts/swipe/{name}"])
            (Path(tmp) / Path(name).name).write_bytes(content)
        root = Path(tmp)
        words = [item["surfaceKey"] for item in json.loads(data)]
        traces = run(root, words)
        if hashlib.sha256(Path(model).read_bytes()).hexdigest() != (
                "941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110"):
            raise ValueError("Unexpected YouCoded weights")
        lex = root / "lex.tsv"
        lex.write_text("".join(f"{word}\t100\n" for word in words), encoding="utf-8")
        include = root / "swipekb"
        include.mkdir()
        sources = []
        for name in ("swipe_net", "swipe_layout", "swipe_beam"):
            for path, dest in [(f"src/{name}.cpp", root), (f"include/swipekb/{name}.hpp", include)]:
                (dest / Path(path).name).write_bytes(subprocess.check_output(
                    ["git", "-C", repo, "show", f"{REV}:engine/{path}"]))
            sources.append(root / f"{name}.cpp")
        exe = root / "probe"
        subprocess.run(["g++", "-std=c++20", "-O3", "-I", root, Path(__file__).with_suffix(".cpp"),
                        *sources, "-o", exe], check=True)
        subprocess.run([exe, model, root / "qwerty.tsv", lex], input=traces.encode(), check=True)
