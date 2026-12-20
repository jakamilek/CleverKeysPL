"""Export keyboard paths from the canonical section of the approved PL v13 dictionary."""
import hashlib
from pathlib import Path
import struct
import sys

data = Path(sys.argv[1]).read_bytes()
if hashlib.sha256(data).hexdigest() != '9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1':
    sys.exit('Expected dictionary.bin from Polish v13')
count, offset = struct.unpack_from('<II', data, 12)
fold = str.maketrans('ąćęłńóśźż', 'acelnoszz')
for _ in range(count):
    length, = struct.unpack_from('<H', data, offset)
    word = data[offset + 2:offset + 2 + length].decode().lower()
    offset += length + 3
    keys = word.translate(fold)
    if keys.isascii() and keys.isalpha() and len(set(keys)) >= 2:
        print(keys, word)
