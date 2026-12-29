"""Small fixed diagnostic for the existing PolishReview.score weights. Run from repo root.
Only single-sentence fixtures with letters and spaces. Compare exact comma positions.
This is a model replay, not an Android test or an independent quality estimate.
"""
import gzip
from pathlib import Path
from zlib import crc32

DATA = memoryview(gzip.decompress(Path('src/main/assets/pl_tiny/review.bin').read_bytes())).cast('b')
CASES = """
Jeżeli aplikacja znika wszędzie tam, gdzie działają podpowiedzi klawiatury, to mocno utrudni to pisanie.
Skoro nie możesz przyjść, to zadzwoń.
Skoro już tu jesteś, pomóż mi.
Jeśli zdążysz, to napisz.
Jeśli wrócisz wcześniej, to daj mi znać.
Tam, gdzie mieszkam, często pada.
Zostaw to tam, gdzie było.
Nie wiem, kiedy będziesz w domu.
Wiem, że jutro wyjeżdżasz.
Zadzwoń, jak będziesz na miejscu.
Chciałem przyjść, ale nie zdążyłem.
Gdy skończysz pracę, zadzwoń do mnie.
Czy ktoś może mi pomóc?
Kiedy będziesz w domu?
Dziękuję za pomoc.
Podpowiedzi klawiatury działają bardzo dobrze.
Możesz to zrobić jutro.
Zostaw to na stole.
Wrócę za kilka minut.
Czekam na odpowiedź i potwierdzenie.
To bardzo utrudni weryfikację.
Sprawdzam działanie nowej wersji klawiatury.
Spotkajmy się jutro po pracy.
Wczoraj padało i było zimno.
""".strip().splitlines()


def score(words, i):
    def weight(key):
        return DATA[crc32(key.encode('utf-8')) & 131071]
    w = words[i]
    value = sum(map(weight, ('bias','w'+w,'s'+w[-3:],'f'+w[-1],
                            'p'+str(min(i,6)), 'n'+str(min(len(words)-1-i,5)))))
    for j in range(-3,4):
        if j == 0 or not 0 <= i+j < len(words):
            continue
        v = words[i+j]
        for feature in ('w'+v,'s'+v[-2:],'t'+v[-3:]):
            key = str(j)+feature
            value += weight(key)
            if abs(j) == 1:
                value += weight(key+'|'+w)+weight(key+'|'+w[-1])
    if 0 < i < len(words)-1:
        value += weight('lr'+words[i-1]+'|'+words[i+1])
    return value


def evaluate(threshold):
    hits = extra = missing = correct = 0
    for case in CASES:
        tokens = case.rstrip('.?').split()
        expected = {i+1 for i,t in enumerate(tokens) if t.endswith(',')}
        words = [t.rstrip(',').lower() for t in tokens]
        assert all(w.isalpha() for w in words)
        predicted = {i for i in range(1,len(words)) if score(words,i) >= threshold}
        hits += len(predicted & expected)
        extra += len(predicted-expected)
        missing += len(expected-predicted)
        correct += int(predicted == expected)
        if predicted != expected:
            print(case, 'extra before', [words[i] for i in sorted(predicted-expected)],
                  'missing before', [words[i] for i in sorted(expected-predicted)])
    print('threshold', threshold, 'exact', correct, '/',len(CASES),
          'hits',hits,'extra',extra,'missing',missing)


if __name__ == '__main__':
    evaluate(4)
    evaluate(12)
