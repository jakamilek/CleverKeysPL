"""Export the small experiment's pool in CKDT rank order without changing v13."""
from pathlib import Path
import struct
import sys
from coverage import vocabulary

vocabulary(sys.argv[1])  # verifies the input hash
data = Path(sys.argv[1]).read_bytes()
count, pos = struct.unpack_from('<II', data, 12)
rows = []
for _ in range(count):
    length, = struct.unpack_from('<H', data, pos)
    word = data[pos+2:pos+length+2].decode()
    pos += length+3
    rows.append((data[pos-1], word))
rows.sort(key=lambda t: t[0])
fold = str.maketrans('ąćęłńóśźż', 'acelnoszz')
for i, (_, word) in enumerate(rows[:256]):
    if len(word) == 2 and word.islower():
        keys = word.translate(fold)
        if keys.isascii() and keys.isalpha():
            print(i, word, keys)
