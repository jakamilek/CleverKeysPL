"""Reconstruct scores from the research job log, check order and integrity."""
from teacher import queries
from pathlib import Path
import base64, hashlib, re, sys, zlib

def extract(log):
    digest=re.search(r'TEACHER_DIGEST (\d+) ([0-9a-f]{64})',log)
    if not digest:
        raise ValueError('missing digest')
    payload=''.join(re.findall(r'TEACHER_DIST ([a-zA-Z0-9+/=]+)',log))
    data=zlib.decompress(base64.b64decode(payload,validate=True))
    if len(data)!=int(digest[1]) or hashlib.sha256(data).hexdigest()!=digest[2]:
        raise ValueError('teacher output damaged')
    qs=queries(Path('train.txt').read_text())
    if len(qs)!=len(data) or hashlib.sha256(repr(qs).encode()).hexdigest()!='0f44960c27f61e59d1bbe80b5f0baf1d9db359faa2634f0bedd8d5fbbffe9146':
        raise ValueError('teacher query mismatch')
    return data

if __name__=='__main__':
    Path('teacher.u8').write_bytes(extract(Path(sys.argv[1]).read_text()))
