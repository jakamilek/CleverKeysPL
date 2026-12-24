"""Read-only inventory. No editor text, no model changes and no dictionary export."""
import argparse
from collections import defaultdict, Counter
import gzip
import hashlib
from pathlib import Path
import struct

PROBES = "np dot itp itd tzn tj tzw godz prof inż ul im ust art nr dr mgr km kg zł ok min m.in p.n.e wg pkt ds św poz zob tel al".split()


def sgjp(path):
    tags = defaultdict(set)
    other = set()
    with gzip.open(path, 'rt', encoding='utf-8-sig') as source:
        for line in source:
            fields = line.rstrip('\n').split('\t')
            if len(fields) < 3:
                continue
            word, _, tag = fields[:3]
            if tag.startswith('brev'):
                tags[word].add(tag)
            elif len(word) <= 10 and word.islower():
                other.add(word)
    print("Forms by tag", Counter(tag for group in tags.values() for tag in group))
    print("Distinct forms", len(tags))
    print("Multiple tags", sum(len(group) > 1 for group in tags.values()))
    print("Lowercase forms up to 10 characters with other readings", len(other.intersection(tags)))
    for word in PROBES:
        print(word, sorted(tags.get(word, ())), sorted(tags.get(word + '.', ())), "other", word in other)
    if not tags:
        raise ValueError('No abbreviation tags found')


def v13(path):
    data = Path(path).read_bytes()
    if hashlib.sha256(data).hexdigest() != '9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1':
        raise ValueError('Expected Polish v13')
    count, pos = struct.unpack_from('<II', data, 12)
    forms = defaultdict(list)
    dotted = 0
    for _ in range(count):
        size, = struct.unpack_from('<H', data, pos)
        word = data[pos+2:pos+2+size].decode()
        pos += size+3
        dotted += '.' in word
        forms[word.lower()].append(word)
    print("Entries", count, "containing dot", dotted)
    for word in PROBES:
        print(word, forms.get(word, []))


if __name__ == '__main__':
    args = argparse.ArgumentParser()
    args.add_argument('--sgjp')
    args.add_argument('--v13')
    options = args.parse_args()
    if not options.sgjp and not options.v13:
        args.error('Pass --sgjp or --v13')
    if options.v13:
        v13(options.v13)
    if options.sgjp:
        sgjp(options.sgjp)
