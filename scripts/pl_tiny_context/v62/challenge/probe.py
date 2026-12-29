"""Additional adversarial pairs for two finalists. Not for fitting thresholds."""
import re
import sys
from pathlib import Path
import bench


def challenge():
    for line in Path(__file__).with_name('extra.txt').read_text().splitlines():
        tag, left, a, b, right = re.fullmatch(r'(\w+) (.+ )\[(\w+)\|(\w+)\](.*)', line).groups()
        yield tag, left, a, b, right


def measure(label, rows, score):
    for group in ('case','clause','sense','novel'):
        margins = []
        for tag, left, a, b, right in rows:
            if tag != group:
                continue
            x, y = sorted((a,b))
            d = score(left, x, y, right)
            margins.append(None if d is None else round(d if x == a else -d, 5))
        assert len(margins) == (16 if group == 'clause' else 8)
        print('CK62 extra', label, group, *margins)


if __name__ == '__main__':
    bench.evaluate = measure
    bench.run(sys.argv[1], list(challenge()))
