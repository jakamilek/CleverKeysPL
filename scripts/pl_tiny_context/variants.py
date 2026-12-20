"""Generate unambiguous alternative paths locally. Never modifies the dictionary."""
import hashlib
import itertools
import struct
import sys
from collections import defaultdict
from pathlib import Path

data = Path(sys.argv[1]).read_bytes()
if hashlib.sha256(data).hexdigest() != '9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1':
    sys.exit('Expected dictionary.bin from Polish v13')
count, offset = struct.unpack_from('<II', data, 12)
fold = str.maketrans('ąćęłńóśźż', 'acelnoszz')
known = set()
aliases = defaultdict(set)
changes = [('ó', 'u'), ('rz', 'z'), ('ż', 'rz'), ('ch', 'h'), ('h', 'ch')]

def path(keys):
    return ''.join(k for k, _ in itertools.groupby(keys))

for _ in range(count):
    length, = struct.unpack_from('<H', data, offset)
    word = data[offset + 2:offset + 2 + length].decode()
    offset += length + 3
    keys = word.lower().translate(fold)
    if not keys.isascii() or not keys.isalpha() or len(set(keys)) < 2:
        continue
    known.add(path(keys))
    if not word.islower():
        continue
    for i, letter in enumerate(word):
        for source, target in changes:
            if source == 'h' and i and word[i-1] == 'c':
                continue
            if word.startswith(source, i):
                variant = keys[:i] + target + keys[i+len(source):]
                aliases[path(variant)].add(word)

print('Paths:', len(aliases), 'existing:', len(known.intersection(aliases)),
      'ambiguous new:', sum(len(v) > 1 and k not in known for k, v in aliases.items()),
      file=sys.stderr)
for keys, candidates in sorted(aliases.items()):
    if keys not in known and len(candidates) == 1 and len(keys) >= 4:
        print(keys, next(iter(candidates)))
# The phone also indexes ambiguous paths as vetoes. They cannot be offered.
if '--with-veto' in sys.argv[2:]:
    for keys, candidates in sorted(aliases.items()):
        if keys not in known and len(candidates) > 1 and len(keys) >= 4:
            print(keys, '-')
