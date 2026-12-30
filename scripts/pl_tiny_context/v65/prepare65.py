"""Re-use the v6.4 split. Preserve commas, vary only the final character in Kotlin."""
from pathlib import Path
import data64

_, _, groups = data64.build()
with Path("sign65.tsv").open("w", encoding="utf-8") as out:
    for group in ("normal", "complex", "questions", "legacy", "chat", "pause"):
        for words, labels in groups[group]:
            assert labels[-1] in ((0,) if group == "pause" else (2, 3))
            text = " ".join(w + (data64.LABELS[t] if t else "")
                            for w, t in zip(words, labels, strict=True))
            out.write(group + "\t" + text + "\n")
