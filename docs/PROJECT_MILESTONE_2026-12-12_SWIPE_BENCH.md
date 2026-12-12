# Porównanie dekoderów PL, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5, badany HEAD 4da47124e6eb2e27fba285aa00096aeae1b2b76f. #219 w toku przy sprawdzaniu. Nowy commit dodaje wyłącznie narzędzia i dokumentację. Bez zmiany APK, modelu i domyślnego silnika. [Odtworzenie](../scripts/pl_swipe_bench/README.md).

## Zakres i ograniczenia

GitHub Actions dla [v13](https://github.com/jakamilek/CleverKeys-langpack-pl/actions/runs/38778105546) oraz bazowej v11 (38437507820) zwróciły puste listy artefaktów. Workflow v13 przewidywał 30 dni przechowywania. Nie odbudowywano pakietu. Pomiary wyłącznie na zastępczym słowniku wordfreq 3.1.1. Brak wniosków o kwalifikacji v13, treningu i wydajności na Nubii. Brak rzeczywistych gestów i pomiaru geometrii Polski2. Silniki pracowały równolegle na komputerze.

Sprawdzone pliki w scripts/pl_swipe_bench, GeometricSwipeEngine, CkdtDictionaryReader, CtcSwipeDecoder, CtcScoringParams, CtcScriptProjection, OnnxCtcEmissionModel, OpenSwipe swipe_net.cpp, swipe_beam.cpp i swipe_layout.cpp. Porównanie rdzeni bez interfejsu Androida, personalizacji, kontekstu i rozszerzenia wariantów po zatwierdzeniu. CTC CleverKeys ma beam 100, λ 2, fuzzy rescue i dominującą pisownię dla każdego klucza. 190460 ścieżek, 15090 kolizji. OpenSwipe używa oryginalnego modelu i beam search bez dodatkowej korekty geometrycznej. Wszystkie trzy przyjęły 205550 wpisów.

## SHA-256

- CleverKeys ONNX 84718e6ebc8020176f27b9668e50922a765c96838307b640a8db9ab0549e88e5
- OpenSwipe SKNN 941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110
- lex.tsv f8cdd677d2d38319cb34fceaef416aed9bb2aa473cd877222cc5a9042eb25114
- keys.tsv c442fff82709fde0980dec7a6aa30dd1be16af2e1be638fa1c9304e113cdbe5f
- traces A d4a5674afa403bd043d55eeede14cf848047d36fd28d6028ae4a5c26098b7b06
- truth A e79ea6931ef4aee7e9578e1ffb6d5b367342e4ccbf29f2dd52f4b933d458c3f2
- traces B 2648db0fba962f5c7d9ebc05157db481f58d7e06941c19bcbd4cbfea91bac38d
- truth B 91cc22d1b53bd9305f86c24ae4e66f220f35a96c3e78aba7b3c964b76f37f7b7

## Wyniki

Kompilacja JVM i C++ udana. Ostrzeżenie GCC 14 w sortowaniu wektorów zewnętrznego swipe_beam.cpp. Powtórne generowanie A dało identyczne pliki, test błędnej sumy pakietu odrzucił wejście. W każdej próbie 10000 gestów, po cztery na słowo. W A 684 razy OpenSwipe trafił do top3 przy chybieniu geometric, odwrotnie 774 razy. Po obejrzeniu A sprawdzono łączenie list 3/2/1. W B powtórzono tę samą regułę, zero wspólnych słów po usunięciu polskich znaków. Obie próby z jednego generatora.

| Próba | Silnik | Top1 | Top3 |
|---|---|---:|---:|
| A | Geometric | 76,62% | 90,82% |
| A | CleverKeys CTC | 60,53% | 76,08% |
| A | OpenSwipe | 77,20% | 89,92% |
| A | Geometric + OpenSwipe | 79,31% | 95,61% |
| B | Geometric | 75,40% | 90,08% |
| B | OpenSwipe | 76,75% | 89,98% |
| B | Geometric + OpenSwipe | 78,54% | 95,20% |

Decyzja robocza: pozostawić geometric. Dalsze porównanie wymaga oryginalnego v13 i rzeczywistych gestów Polski2. Sprawdzić również czas i pamięć obu dekoderów razem, regresje krótkich słów i zastępowanie propozycji po korekcie. Nie przypisywać tych wyników paskowi podpowiedzi na urządzeniu.

### Raport A

```
geo group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7662 9082 1 9135 3.67 5.58
short 1376 832 1193 1 1207 0.3 2.95
PL 3616 2831 3303 0 3322 3.87 5.78
plain 6384 4831 5779 1 5813 3.52 5.43
po 4 3 3 1 3 0.12 0.12
4 2500 2084 2382 0 2390 3.7 5.55
12 2500 2030 2367 0 2378 3.69 5.57
21 2500 1878 2272 0 2289 3.65 5.58
30 2500 1670 2061 1 2078 3.63 5.61
ctc group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 6053 7608 0 8036 8.63 17.52
short 1376 430 745 0 811 15.86 22.46
PL 3616 2342 2814 0 3042 8.09 14.53
plain 6384 3711 4794 0 4994 9.09 18.38
po 4 3 4 0 4 16.46 18.08
4 2500 1649 2040 0 2154 8.45 17.02
12 2500 1606 1976 0 2087 8.56 17.46
21 2500 1492 1887 0 1997 8.67 17.46
30 2500 1306 1705 0 1798 8.88 18.51
open group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7720 8992 0 9036 3.13 4.11
short 1376 602 932 0 951 3.25 4.26
PL 3616 2906 3355 0 3377 3.1 4.07
plain 6384 4814 5637 0 5659 3.14 4.14
po 4 4 4 0 4 3.77 4.26
4 2500 2025 2326 0 2338 3.13 4.07
12 2500 1997 2293 0 2303 3.12 4.12
21 2500 1917 2234 0 2246 3.12 4.12
30 2500 1781 2139 0 2149 3.13 4.13
top3 correctness by engine (1=hit, 0=miss) geo ctc open
[('000', 201), ('001', 288), ('010', 33), ('011', 396), ('100', 480), ('101', 1423), ('110', 294), ('111', 6885)]
geo ctc top1 delta_pp 16.09 word_SE_pp 0.75
geo ctc top3 delta_pp 14.74 word_SE_pp 0.72
geo open top1 delta_pp -0.58 word_SE_pp 0.67
geo open top3 delta_pp 0.9 word_SE_pp 0.55
ctc open top1 delta_pp -16.67 word_SE_pp 0.72
ctc open top3 delta_pp -13.84 word_SE_pp 0.67
experimental 3/2/1 geo ctc 7644 9235
experimental 3/2/1 geo open 7931 9561
experimental 3/2/1 ctc open 6688 8842

```

### Raport B

```
geo group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7540 9008 2 9079 3.66 5.96
short 1360 793 1169 2 1187 0.34 2.96
PL 3660 2746 3280 0 3324 3.83 6.07
plain 6340 4794 5728 2 5755 3.54 5.88
4 2500 2042 2353 0 2368 3.72 5.98
12 2500 1990 2335 0 2350 3.67 6.03
21 2500 1869 2262 0 2282 3.63 5.79
30 2500 1639 2058 2 2079 3.61 6.04
open group N top1 top3 empty folded3 p50_ms p95_ms
all 10000 7675 8998 0 9044 3.15 4.16
short 1360 565 914 0 934 3.29 4.26
PL 3660 2900 3398 0 3432 3.12 4.13
plain 6340 4775 5600 0 5612 3.16 4.17
4 2500 2013 2327 0 2338 3.15 4.19
12 2500 1979 2303 0 2313 3.14 4.12
21 2500 1903 2235 0 2247 3.15 4.15
30 2500 1780 2133 0 2146 3.15 4.16
experimental 3/2/1 geo open 7854 9520
```
