"""First-pass GECToR probe. Read data files only, no third-party runner or app rules."""
import json
from pathlib import Path
import re
import statistics
import time

import numpy as np
import onnxruntime as ort
from huggingface_hub import hf_hub_download
from transformers import BertTokenizerFast

import bench
from challenge.probe import challenge

REV = 'ab8a9106583beb40bdcd7aec3db840b705d3e53d'


def fetch(file):
    return Path(hf_hub_download('proofbird/gector-bert-pl', filename=file, revision=REV))


def check():
    meta = json.loads(fetch('gector-meta.json').read_text())
    labels = json.loads(fetch('config.json').read_text())['id2label']
    assert len(labels) == 778 and meta['defaults']['keep_confidence'] == 0
    threshold = meta['defaults']['min_error_prob']
    assert threshold == 0.7
    tok = BertTokenizerFast(tokenizer_file=str(fetch('tokenizer.json')),
                            vocab_file=str(fetch('vocab.txt')), do_lower_case=False)
    path = fetch('model.onnx')
    options = ort.SessionOptions()
    options.intra_op_num_threads = 2
    options.inter_op_num_threads = 1
    session = ort.InferenceSession(str(path), options, providers=['CPUExecutionProvider'])
    print('GEC model', REV, path.stat().st_size)
    # Model card example, including the first split word and both special tokens.
    probe = 'Dzieci gra w ogrodzie i sie śmieją.'
    ids = tok(probe).input_ids
    print('GEC tokenizer', ids)
    assert ids == [2,7764,1360,91,19971,77,1242,4262,804,18,4]

    def detect(text):
        # No expected word, position, or candidate list enters inference.
        enc = tok(text, return_offsets_mapping=True, return_token_type_ids=False)
        inputs = {k:np.asarray([enc[k]],dtype=np.int64) for k in ['input_ids','attention_mask']}
        edits, errors = session.run(['logits_labels','logits_d'], inputs)
        assert np.isfinite(edits).all() and np.isfinite(errors).all()
        found = []
        last = None
        for i, word_id in enumerate(enc.word_ids()):
            if i and (word_id is None or word_id == last):
                continue
            last = word_id
            at = enc.offset_mapping[i][0] if i else -1
            label = labels[str(int(edits[0,i].argmax()))]
            p = float(np.exp(errors[0,i,1] - np.logaddexp(*errors[0,i])))
            if p >= threshold and label != '$KEEP':
                found.append((at,label,round(p,4)))
        return found

    sanity = detect(probe)
    print('GEC probe', sanity)
    assert [a for a,_,_ in sanity] == [7,24], sanity

    def audit(group, rows):
        counts = [0,0,0,0]
        for i, (_, left, a, b, right) in enumerate(rows):
            wrong = detect(left+b+right)
            clean = detect(left+a+right)
            pos = len(left)
            hit = any(j == pos for j,_,_ in wrong)
            off = any(j != pos for j,_,_ in wrong)
            fp = any(j == pos for j,_,_ in clean)
            counts = [n+int(v) for n,v in zip(counts,[hit,off,fp,bool(clean)])]
            print('GEC row',group,i,pos,json.dumps([wrong,clean],ensure_ascii=False,separators=(',',':')))
        print('GEC summary',group,len(rows),*counts)

    audit('main',list(bench.fixtures()))
    audit('extra',list(challenge()))
    audit('bare', [row for row in bench.examples() if row[0]=='bare'])
    # Shared 24-sentence punctuation diagnostic. Compare raw edit tags at character offsets.
    text = (Path(bench.__file__).resolve().parents[1]/'check_commas61.py').read_text()
    examples = text.split('CASES = """')[1].split('"""')[0].strip().splitlines()
    assert len(examples)==24
    for i, sentence in enumerate(examples):
        raw = sentence.replace(',','')
        expected = [m.start()-n for n,m in enumerate(re.finditer(',',sentence))]
        print('GEC commas',i,json.dumps([expected,detect(raw)],ensure_ascii=False,separators=(',',':')))
    for size in (8,32,64):
        prefix = ('Wczoraj po pracy w domu rozmawialiśmy o tym '*8).split()[:size-4]
        text = ' '.join(prefix)+' mogę ci pomoc jutro.'
        times = []
        for _ in range(12):
            start = time.perf_counter()
            detect(text)
            times.append(1000*(time.perf_counter()-start))
        print('GEC ms',size,round(statistics.median(times[2:]),2))
