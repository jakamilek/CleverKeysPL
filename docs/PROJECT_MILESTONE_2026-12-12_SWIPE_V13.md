# Trzy dekodery z pełnym CKDT v13, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Badany HEAD 3f52fe670304d0a11c96141d7073a02078172734. [Metoda i próba zastępcza](PROJECT_MILESTONE_2026-12-12_SWIPE_BENCH.md), [instrukcja](../scripts/pl_swipe_bench/README.md). Użytkownik dostarczył dictionary.bin z profilu 0. SHA-256 9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1 zgodny z [raportem v13](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/reviewed-build-report.json). Plik pozostał poza repozytorium.

Sprawdzono generate.py, Replay.kt, open.cpp, replay.sh i report.py. Użyto tych samych modeli i geometrii co w poprzedniej próbie. Powtórzenie generowania A dało identyczne pliki. B nie zawiera żadnego słowa z A po usunięciu polskich znaków. Błędna suma wejścia odrzucona. Lokalny test JVM/C++ bez APK i bez testów na urządzeniu. Reguła 3/2/1 ustalona przed obydwoma pomiarami na v13. Drugi sposób liczenia potwierdził trafienia, zyski i straty połączenia.

Pełne 205550 wpisów i oryginalne rangi. Geometric zgłosił 205081 wpisów dostępnych na układzie testowym. OpenSwipe wczytał 205550. Kwalifikacja CTC ELIGIBLE, 205549 odwzorowanych, 1000/1000 w czołówce. 193077 kluczy gestu i 12472 dodatkowe pisownie przy zbieżnych kluczach. Jedyny wpis nieodwzorowany w CTC zawiera spację (Papua-Nowa Gwinea).

## SHA-256 danych generowanych

- lex.tsv a747573373f8f03d7d06f099b9cb88cb52ea4ef60361859ff4d47bd938229bc2
- traces A 2fbebe9743b3dd762b660d64b33d31f47c571b38893dd0b5ae55568d6fede6e1
- truth A 479281c345098c8ec4e12561ca992f29818be632d0bb098b75cdbe3cd2989237
- traces B 0fb190046d22c64e8bac3b74a6effac1254ceb5fdde9589e309cc9563db3f144
- truth B 33c9d4cad739e6b08f0c27e8ad2ae3da69b14044eb1492a0121186c5cfa11140

## Wyniki na 20000 gestów

| Dekoder | Top1 | Top3 |
|---|---:|---:|
| Geometric | 15373 | 18114 |
| CleverKeys CTC | 11542 | 14809 |
| OpenSwipe | 16185 | 18725 |
| Geometric + OpenSwipe | 16015 | 19294 |

Połączenie daje 1299 zysków i 119 strat w top3 względem geometric. Dla słów do trzech liter 49 zysków i 55 strat (2173 zamiast 2179 na 2364). Dla dłuższych słów 1186 trafień więcej. Sam OpenSwipe prowadzi w top1. Wyniki dotyczą surowych list na syntetycznym QWERTY bez sidecara, kontekstu i mechanizmu rozpoznawania przytrzymań. Nie mierzą szybkości połączenia ani trafności na telefonie. Nie zmieniono aplikacji. Proponowany kolejny etap to odtworzenie tych samych rzeczywistych gestów Polski2 i kontrola regresji krótkich słów, czasu i pamięci przed zmianą domyślnego silnika. CI #220 w toku podczas kontroli, nowy CI do sprawdzenia po publikacji.

## Raport A

```
geo group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7699 9095 2 9130 3.83 6.3
short 1196 767 1110 1 1127 0.24 2.29
PL 4072 3059 3685 0 3710 3.94 6.4
plain 5928 4640 5410 2 5420 3.75 6.23
po 4 3 3 0 3 0.21 0.24
4 2500 2068 2358 0 2366 3.84 6.39
12 2500 2024 2352 0 2357 3.83 6.24
21 2500 1929 2287 0 2297 3.8 6.3
30 2500 1678 2098 2 2110 3.84 6.23
ctc group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 5778 7395 0 7770 7.67 13.87
short 1196 423 719 0 812 12.35 18.24
PL 4072 2333 2945 0 3229 7.41 13.3
plain 5928 3445 4450 0 4541 7.85 14.2
po 4 4 4 0 4 11.12 11.58
4 2500 1560 1948 0 2052 7.5 13.66
12 2500 1526 1928 0 2026 7.63 13.85
21 2500 1439 1840 0 1926 7.69 13.98
30 2500 1253 1679 0 1766 7.86 14.01
open group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 8039 9326 0 9360 3.17 4.59
short 1196 613 969 0 989 3.29 4.75
PL 4072 3212 3805 0 3826 3.16 4.6
plain 5928 4827 5521 0 5534 3.18 4.58
po 4 4 4 0 4 3.63 3.96
4 2500 2092 2392 0 2400 3.19 4.61
12 2500 2058 2377 0 2387 3.15 4.58
21 2500 2014 2334 0 2345 3.19 4.56
30 2500 1875 2223 0 2228 3.16 4.56
top3 correctness by engine (1=hit, 0=miss) geo ctc open
[('000', 130), ('001', 333), ('010', 20), ('011', 422), ('100', 339), ('101', 1803), ('110', 185), ('111', 6768)]
geo ctc top1 delta_pp 19.21 word_SE_pp 0.8
geo ctc top3 delta_pp 17 word_SE_pp 0.77
geo open top1 delta_pp -3.4 word_SE_pp 0.64
geo open top3 delta_pp -2.31 word_SE_pp 0.5
ctc open top1 delta_pp -22.61 word_SE_pp 0.79
ctc open top3 delta_pp -19.31 word_SE_pp 0.74
experimental 3/2/1 geo ctc 7625 9242
experimental 3/2/1 geo open 7989 9647
combined vs geo: group N top1 top3 gains losses
12 2500 2079 2445 107 14
21 2500 2000 2428 154 13
30 2500 1805 2317 247 28
4 2500 2105 2457 104 5
PL 4072 3162 3923 260 22
all 10000 7989 9647 612 60
plain 5928 4827 5724 352 38
po 4 3 4 1 0
short 1196 779 1110 27 27
experimental 3/2/1 ctc open 6553 9037
```

## Raport B

```
geo group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7674 9019 0 9058 3.86 6.26
short 1168 767 1069 0 1092 0.25 2.59
PL 4132 3031 3665 0 3692 3.95 6.39
plain 5868 4643 5354 0 5366 3.78 6.18
4 2500 2079 2349 0 2355 3.85 6.24
12 2500 2033 2319 0 2327 3.88 6.15
21 2500 1913 2276 0 2286 3.85 6.32
30 2500 1649 2075 0 2090 3.85 6.34
ctc group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 5764 7414 0 7773 7.47 13.35
short 1168 432 724 0 799 12.31 18.46
PL 4132 2326 2942 0 3243 7.15 12.1
plain 5868 3438 4472 0 4530 7.77 13.92
4 2500 1543 1954 0 2049 7.4 13.05
12 2500 1508 1926 0 2018 7.46 13.19
21 2500 1419 1820 0 1909 7.48 13.59
30 2500 1294 1714 0 1797 7.57 13.71
open group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 8146 9399 0 9419 3.1 4.56
short 1168 637 986 0 996 3.24 4.77
PL 4132 3319 3909 0 3925 3.08 4.51
plain 5868 4827 5490 0 5494 3.11 4.6
4 2500 2126 2398 0 2400 3.09 4.56
12 2500 2108 2396 0 2403 3.11 4.55
21 2500 2032 2341 0 2346 3.1 4.58
30 2500 1880 2264 0 2270 3.09 4.54
top3 correctness by engine (1=hit, 0=miss) geo ctc open
[('000', 122), ('001', 348), ('010', 24), ('011', 487), ('100', 268), ('101', 1848), ('110', 187), ('111', 6716)]
geo ctc top1 delta_pp 19.1 word_SE_pp 0.84
geo ctc top3 delta_pp 16.05 word_SE_pp 0.79
geo open top1 delta_pp -4.72 word_SE_pp 0.66
geo open top3 delta_pp -3.8 word_SE_pp 0.5
ctc open top1 delta_pp -23.82 word_SE_pp 0.8
ctc open top3 delta_pp -19.85 word_SE_pp 0.76
experimental 3/2/1 geo ctc 7660 9246
experimental 3/2/1 geo open 8026 9647
combined vs geo: group N top1 top3 gains losses
12 2500 2091 2458 144 5
21 2500 2008 2415 167 28
30 2500 1807 2317 260 18
4 2500 2120 2457 116 8
PL 4132 3167 3959 320 26
all 10000 8026 9647 687 59
plain 5868 4859 5688 367 33
short 1168 809 1063 22 28
experimental 3/2/1 ctc open 6559 9156
```
