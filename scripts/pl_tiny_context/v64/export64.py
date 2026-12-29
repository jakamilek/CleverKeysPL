"""Rebuild the research CSVs from the eleven complete job logs."""
import csv
from pathlib import Path
import re
import sys

from data64 import CASES, CHAT, HEADER

MODELS = ('existing', 'restorer', 'small', 'polbert', 'small-polbert',
          'basev2', 'small-basev2', 'kredor', 'kredor-first',
          'mmbert-base', 'xlm-roberta-large', 'dewpoint', 'kredor-int8')
GROUPS = dict(legacy=24, chat=24, normal=450, complex=300,
              questions=85, pair=160, pause=360)
CLASSES = ('none', 'comma', 'period', 'question', 'exclam')
DEW = ('mmbert-base', 'xlm-roberta-large', 'dewpoint')
SPLIT = '95d054ad2ba8b0601a07c11ae1df858540bf65bf2c8be12ac4952cd4050cf9d5'


def read_logs(paths):
    rows = {}
    seen = 0
    for path in paths:
        for line in Path(path).read_text(encoding='utf-8-sig').splitlines():
            match = re.search(r'\bPL64 (split|gate|score|examples|gap|trace) (.+)$', line)
            if not match:
                continue
            kind, fields = match[1], match[2].split()
            if kind == 'split':
                assert fields[0] == '12399' and fields[-1] == SPLIT
                seen += 1
                continue
            n = dict(gate=1, score=2, examples=2, gap=4, trace=2)[kind]
            key = (kind, *fields[:n])
            assert key not in rows, f'Duplicate entry {key}'
            rows[key] = fields[n:]
    assert seen == 11, f'Expected eleven data splits, received {seen}'
    return rows


def metrics(rows):
    yield ['model', 'group', *HEADER, 'devThreshold']
    for name in MODELS:
        threshold, count = rows['gate', name]
        assert count == '300' and 0 <= float(threshold) <= 1
        for group, n in GROUPS.items():
            values = list(map(int, rows['score', name, group]))
            assert values[0] == n and len(values) == len(HEADER)
            yield [name, group, *values, float(threshold)]


def examples(rows):
    yield ['group', 'row', 'gold', *MODELS]
    for group, lines in [('legacy', CASES), ('chat', CHAT)]:
        rendered = [[] for _ in lines]
        for name in MODELS:
            predictions = rows['examples', name, group]
            for i, (line, tags) in enumerate(zip(lines, predictions, strict=True)):
                words = [w.rstrip(',.?') for w in line.split()]
                rendered[i].append(' '.join(w + ('' if t == '_' else t)
                                            for w, t in zip(words, tags, strict=True)))
            hits = sum(line == out[-1] for line, out in zip(lines, rendered))
            assert hits == int(rows['score', name, group][HEADER.index('exact')])
        for i, (line, out) in enumerate(zip(lines, rendered)):
            yield [group, i+1, line, *out]


def delay(rows):
    yield ['mode', 'rightWords', 'group', 'minProbability', 'n', 'commaHit',
           'extraCommaOnEmpty', 'endHit', 'extraEnd',
           *[f'{a}_{b}' for a in CLASSES for b in CLASSES]]
    sizes = {'boundary': 160}
    for mode in ('fp32', 'int8', *DEW):
        for n in range(4):
            for group in ('boundary', 'empty', 'comma'):
                for cutoff in ('0', '0.9'):
                    cells = list(map(int, rows['gap', mode, str(n), group, cutoff]))
                    assert min(cells) >= 0
                    if mode not in DEW:
                        assert len(cells) == 16
                        cells = [x for i in range(0, 16, 4)
                                 for x in cells[i:i+4]+[0]] + [0]*5
                    assert len(cells) == 25
                    size = sum(cells)
                    assert size == sizes.setdefault(group, size) and size > 0
                    yield [mode, n, group, cutoff, size, cells[6], cells[1],
                           cells[12]+cells[18], sum(cells[2:5]+cells[7:10]), *cells]


def stability(rows):
    # The trace stores predicted classes. Only the location of sentence
    # boundaries is known here, not whether they require a period or question.
    yield ['mode', 'fromWord', 'toWord', 'minProbability', 'boundaries',
           'falseEndsOnEmpty', 'falseEndsOnComma', 'commaHits',
           'falseCommasOnEmpty', 'falseCommasOnBoundary']
    bounds = (0, 160, 749, 1082)
    for mode in DEW:
        for index, threshold in enumerate(('0', '0.9')):
            traces = [rows['trace', mode, str(i)][index] for i in range(4)]
            for i, trace in enumerate(traces):
                assert len(trace) == bounds[-1]
                for g, group in enumerate(('boundary', 'empty', 'comma')):
                    cells = list(map(int, rows['gap', mode, str(i), group, threshold]))
                    segment = trace[bounds[g]:bounds[g+1]]
                    for j in range(5):
                        assert segment.count(str(j)) == sum(cells[j::5])
            for start, stop in ((0, 1), (1, 2), (2, 3), (1, 3)):
                # Accept the exact same sign only if it persists throughout.
                stable = ''.join(v[0] if len(set(v)) == 1 else '0'
                                 for v in zip(*traces[start:stop+1], strict=True))
                a, b, c = [stable[i:j] for i, j in zip(bounds, bounds[1:])]
                ends = [sum(t in '234' for t in s) for s in (a, b, c)]
                yield [mode, start, stop, threshold, *ends, c.count('1'),
                       b.count('1'), a.count('1')]


if __name__ == '__main__':
    data = read_logs(sys.argv[1:])
    tables = {fn.__name__: list(fn(data)) for fn in (metrics, examples, delay, stability)}
    for name, table in tables.items():
        with Path(__file__).with_name(name+'.csv').open('w', encoding='utf-8', newline='') as stream:
            csv.writer(stream, lineterminator='\n').writerows(table)
