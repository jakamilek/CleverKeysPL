"""Measure canonical vocabulary coverage. No corpus or dictionary is copied to the repository."""
import hashlib
from pathlib import Path
import re
import struct
import sys


def vocabulary(filename):
    data = Path(filename).read_bytes()
    if hashlib.sha256(data).hexdigest() != '9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1':
        sys.exit('Expected dictionary.bin from Polish v13')
    count, offset = struct.unpack_from('<II', data, 12)
    lexicon = set()
    for _ in range(count):
        length, = struct.unpack_from('<H', data, offset)
        lexicon.add(data[offset+2:offset+2+length].decode().lower())
        offset += length + 3
    return lexicon


def measure(sentences, lexicon):
    tokens = re.findall(r'(?<![\w-])[a-ząćęłńóśźż]+(?![\w-])', '\n'.join(sentences).lower())
    missing = [w for w in tokens if w not in lexicon]
    print(len(sentences), len(tokens), len(set(tokens)), len(missing), len(set(missing)))


if __name__ == '__main__':
    lexicon = vocabulary(sys.argv[1])
    for filename in sys.argv[2:]:
        lines = Path(filename).read_text(encoding='utf-8').splitlines()
        measure([line[9:] for line in lines if line.startswith('# text = ')], lexicon)
