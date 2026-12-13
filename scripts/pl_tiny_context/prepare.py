"""Extract raw UD sentences locally. Reject changes to splits or version."""
from pathlib import Path
import hashlib
import sys

checks = dict(
    train='2962577ea44bd2ab9b1139e5d8ac047c9645cdf7d702e01041d5c07ffbc4f8d6',
    dev='7b2b1ecfc6bc744493d202684baa82c7fcf61fa69302bf1fa11dd91f75814997',
    test='aedc73efdc8fec29ce0012287eb7b40a749ad2b8a0871ab29878407387bffcfd',
    lfg='6aec784818c9877fd558a9551a686e7303e167b5dc7a258436540b4007c2b231',
)

def validate():
    for split, expected in checks.items():
        data = Path(split+'.txt').read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise ValueError('unexpected corpus split '+split)
    cases = Path('cases.json').read_bytes().rstrip()+b'\n'
    if hashlib.sha256(cases).hexdigest() != 'f1844a1d26abcf020713dfd86e038157974b7fa65aeffbc98e97cf27f7afa85b':
        raise ValueError('expected ai_compare_v5 cases')

if __name__ == '__main__':
    pdb, lfg = map(Path, sys.argv[1:])
    for split, expected in checks.items():
        src = lfg/'pl_lfg-ud-test.conllu' if split=='lfg' else pdb/f'pl_pdb-ud-{split}.conllu'
        raw = ''.join(line[9:]+'\n' for line in src.read_text(encoding='utf8').splitlines()
                      if line.startswith('# text = ')).encode('utf8')
        if hashlib.sha256(raw).hexdigest() != expected:
            raise ValueError(str(src))
        Path(split+'.txt').write_bytes(raw)
    validate()
