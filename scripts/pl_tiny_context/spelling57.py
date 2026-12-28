"""Independent spelling probes. No user text or dictionary data is exported."""
import ctypes as c
from ctypes.util import find_library
import gzip
import io
import hashlib
from pathlib import Path
import sys
import zipfile

GROUPS = {
    "common": "który żaba żabą żaby którego pomoc pomóc gesty gestu krótkie za ile będziesz odpowiedzi podpowiedzi ósemkę dziś długopisy świętami teraz".split(),
    "inflection": "podpowiedziami maźnięciem klawiaturami niedociągnięciom rozmawiałbyś wyłączylibyśmy przecinkach edytorowi słownikach napisałybyśmy pytajnikami najodleglejszymi alfabetami przeciągnięciom propozycjami żoną odpowiedziałbym podpowiadałabyś zaproponowalibyście czytelniejszego".split(),
    "names": "Kamil Annę Warszawie Bydgoszczy Mysiej Długiej Mikołaja Bartłomiej Krakowie Polska".split(),
    "errors": "ktury rzaba zaba ktory ktroy kturą żabommm gestty krutkie długopissy zaprponował rzekałł żeka muwić chlebekkk hleb kópiłem wyłonczone klawiartura przecienk".split(),
}
probes = {w for group in GROUPS.values() for w in group}


def report(name, found):
    for group, words in GROUPS.items():
        misses = [w for w in words if w not in found]
        print("PROBE", name, group, len(words)-len(misses), "/", len(words),
              "accepted-errors" if group == "errors" else "missed",
              sorted(found.intersection(words)) if group == "errors" else misses)


def rss():
    line = next(s for s in Path("/proc/self/status").read_text().splitlines() if s.startswith("VmRSS:"))
    return int(line.split()[1])


def sgjp(path):
    assert hashlib.sha256(path.read_bytes()).hexdigest() == "756a395fe4ad771ad76eb2de8066010af304da15e3c85aa67003090c80af15f9"
    found = set()
    rows = 0
    with gzip.open(path, 'rt', encoding="utf-8-sig") as src:
        for line in src:
            cols = line.split("\t", 2)
            if len(cols) < 3:
                continue
            rows += 1
            if cols[0] in probes:
                found.add(cols[0])
    print("SOURCE SGJP archive bytes", path.stat().st_size, "rows, including duplicates", rows)
    report("SGJP-raw", found)


def morfeusz():
    before = rss()
    import morfeusz2
    m = morfeusz2.Morfeusz()
    found = set()
    for word in sorted(probes):
        # Paths may include more than one segment, e.g. conditional forms.
        edges = m.analyse(word)
        reachable = {0}
        for start, end, reading in sorted(edges):
            if start in reachable and reading[2] != "ign":
                reachable.add(end)
        if edges and max(edge[1] for edge in edges) in reachable:
            found.add(word)
    print("MEM Morfeusz KiB before/after", before, rss())
    report("Morfeusz", found)


def hunspell(archive):
    print("SOURCE SJP archive bytes", archive.stat().st_size, hashlib.sha256(archive.read_bytes()).hexdigest())
    assert hashlib.sha256(archive.read_bytes()).hexdigest() == "a5b9673e812930ab8ef6b8a28125f80834ca4dee61bc60a6812ea03646cbbf92"

    def extract(source, depth=0):
        with zipfile.ZipFile(source) as z:
            print("Audit archive members", z.namelist()[:20])
            files = [e for e in z.infolist() if 0 < e.file_size < 32*1024*1024]
            for aff in files:
                if not aff.filename.lower().endswith(".aff"):
                    continue
                for dic in files:
                    if dic.filename.lower() == aff.filename[:-4].lower() + ".dic":
                        for entry, ext in [(aff,"aff"),(dic,"dic")]:
                            (archive.parent / ("pl_PL." + ext)).write_bytes(z.read(entry))
                        return True
            if depth < 2:
                for entry in files:
                    if entry.filename.lower().endswith((".zip",".oxt")) and extract(io.BytesIO(z.read(entry)),depth+1):
                        return True
        return False

    assert extract(archive)
    before = rss()
    lib = c.CDLL(find_library("hunspell-1.7") or "libhunspell-1.7.so.0")
    lib.Hunspell_create.argtypes = [c.c_char_p, c.c_char_p]
    lib.Hunspell_create.restype = c.c_void_p
    lib.Hunspell_get_dic_encoding.argtypes = [c.c_void_p]
    lib.Hunspell_get_dic_encoding.restype = c.c_char_p
    lib.Hunspell_spell.argtypes = [c.c_void_p, c.c_char_p]
    lib.Hunspell_destroy.argtypes = [c.c_void_p]
    lib.Hunspell_destroy.restype = None
    h = lib.Hunspell_create(*(bytes(archive.parent / ("pl_PL." + ext)) for ext in ("aff","dic")))
    assert h
    try:
        encoding = lib.Hunspell_get_dic_encoding(h).decode()
        found = {w for w in probes if lib.Hunspell_spell(h, w.encode(encoding))}
        print("MEM Hunspell KiB before/after", before, rss(), encoding)
        report("Hunspell-SJP", found)
    finally:
        lib.Hunspell_destroy(h)


if __name__ == "__main__":
    if sys.argv[1] == "morfeusz":
        morfeusz()
    elif sys.argv[1] == "sgjp":
        sgjp(Path(sys.argv[2]))
    else:
        hunspell(Path(sys.argv[2]))
