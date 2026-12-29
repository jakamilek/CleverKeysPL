"""Measure the two Dewpoint members and their ensemble on the same prefix gaps."""
import gc
import json
import sys
import numpy as np
import torch

from data64 import build
from ready64 import calibrated, fetch, member
from stream64 import gaps


def run(delay):
    assert delay in range(4)
    torch.set_num_threads(3)
    torch.set_num_interop_threads(1)
    _, _, tests = build()
    examples = gaps(tests)
    rows = [(x[:pos+1+delay], None) for _, x, pos, _ in examples]
    assert all(len(x) == pos+1+delay for (x, _), (_, _, pos, _) in zip(rows, examples))

    def measure(name, probs, config):
        distributions = np.stack(calibrated(probs, config))
        assert distributions.shape == (len(examples), 5)
        assert np.isfinite(distributions).all()
        choices = distributions.argmax(axis=1)
        for group in ('boundary', 'empty', 'comma'):
            for cutoff in (0, 0.9):
                cm = np.zeros((5, 5), dtype=int)
                for i, (tag, _, _, gold) in enumerate(examples):
                    if tag == group:
                        pick = choices[i]
                        cm[gold, pick if distributions[i, pick] >= cutoff else 0] += 1
                print('PL64 gap', name, delay, group, cutoff, *cm.flatten().tolist())
        # Preserve the decisions in deterministic gap order for stability checks.
        print('PL64 trace', name, delay, ''.join(map(str, choices)),
              ''.join(str(v) if p[v] >= 0.9 else '0' for v, p in zip(choices, distributions)))

    config = json.loads(fetch('dewpoint', 'ensemble_config.json').read_text())
    assert config['weights'] == [0.5, 0.5]
    results = []
    for folder in config['members']:
        probs = member(folder, rows)
        focused = np.stack([p[pos] for p, (_, _, pos, _) in zip(probs, examples, strict=True)])
        del probs
        gc.collect()
        results.append(focused)
        own = json.loads(fetch('dewpoint', folder+'/vpunct_config.json').read_text())
        measure(folder, focused, own)
    measure('dewpoint', (results[0]+results[1])*0.5, config)


if __name__ == '__main__':
    run(int(sys.argv[1]))
