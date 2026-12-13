# Polish Hybrid · przecinki po odmienionych czasownikach, 13 grudnia 2026

Wersja wyjściowa CI #243, 7070dfecfa082ca4c36c64a7cf9114d516bbfe36. PR #5. Użytkownik potwierdził działanie podstawowych przykładów, wskazał problem z „Powiedział mi ze gdyby wiedział ze miałaś nadzieję że” i zlecił usunięcie dawnego przewidywania przecinków przy wymianie. Stara funkcja oparta na ostatnim słowie i czterech frazach znika z aplikacji. Jej odwzorowanie offline jest tylko punktem odniesienia. Zachowujemy rozpoznawanie po ręcznym przecinku z CI #239, obsługę edytora, cofanie, v13 oraz wyłączenia pól prywatnych. Brak zmian main.

## Wybór metody

[Próba FP32 na Nubii](eval/2026-10-05-herbert-fp32-nubia-phase-v2.md) mierzyła ocenę wariantów. Długi kontekst 32 słów dał 228,0/229,7 ms p50/p95. Próbki PSS całego procesu sięgały 2132,1 MiB. [Wcześniejsze porównanie MLM](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/experiment/polish-mlm-safe-rank-v4/experiments/polish_mlm_fresh_v3_loading_fix_v1_results/COMPARISON.md) dotyczyło form wyrazów. Nie uznajemy tych wyników za pomiar interpunkcji. HerBERT pozostaje opcjonalny i oddzielny.

Wariant wdrażany eksperymentalnie korzysta z autorskich klas czasowników, tematu i końcówki oraz maksymalnie pięciu tokenów przed kursorem. Rozpoznaje m.in. formy czasownika z zaimkiem, przysłówkiem, „się” oraz „mieć nadzieję”. Dopuszcza zapis ASCII. Nie wymaga drugiego słownika. Nie dołączamy korpusów, ich statystyk ani wytrenowanych wag do APK. Nadal istnieją niejednoznaczności, np. „widziałam ze sceny”. Przecinki są opcjonalne, wyłącznie w Polish Hybrid z wyłączonym HerBERT-em. Sprawdzić także ręczne „, że”, „wracam ze szkoły”, „mimo że”, cofnięcie i zmianę pola.

## Porównanie poza aplikacją

Usuwamy przecinek bezpośrednio przed słowem i składamy ze/że oraz zęby/żeby do tego samego klucza. Badamy też czy, kiedy, jak, gdzie, dlaczego i aby. Dostępny tylko lewy kontekst. Usuwamy powtarzające się zdania (małe litery, normalizacja odstępów) w kolejności train, dev, test, LFG test i LFG train. Po deduplikacji 17 655 zdań treningowych PDB, 4781 pozycji. Kalibracja progów modeli probabilistycznych na dev z celem co najmniej 97% precyzji i 20 trafień. Liniowy nie spełnił obu ograniczeń. N-gram wymaga zgodności co najmniej dwóch obserwacji. Mała sieć MLP z 24 neuronami warstwy ukrytej miała 786 628 bajtów parametrów. Pomiar skryptu obejmuje obliczenie cech i predykcję CPU. Czas Python nie jest czasem Androida.

Liczby w komórkach to trafienia / zbędne przecinki względem zapisu w korpusie. Pomiar dotyczy interpunkcji. Osobno kontrolujemy zmianę „ze” na „że”.

| Wariant | PDB test (391 potrzebnych) | LFG train jako próba zewnętrzna (680 potrzebnych) |
|---|---:|---:|
| Reguły #243 | 26 / 0 | 58 / 0 |
| Najczęstszy lemat z train | 70 / 4 | 202 / 0 |
| N-gram | 117 / 4 | 233 / 5 |
| MLP po kalibracji | 22 / 0 | 53 / 0 |
| Lemat + klasyfikatory | 51 / 1 | 158 / 0 |
| Nowy parser fleksyjny | 82 / 4 | 269 / 1 |

Na PDB test nowe rozpoznawanie ze/że trafiło w 68/241 wymaganych przecinków przy 0 nadmiarowych, a poprzednie w 22/241. Na LFG train było 231/485 zamiast 49/485. Wśród decyzji nowej metody w LFG train są trzy przypadki z oryginalnym „ze”, w tym dwa z przecinkiem już obecnym w źródle. W teście bez interpunkcji i bez znaków w całym lewym kontekście uzyskano 83 / 4 i 268 / 1. To symulacja reguł w Pythonie, bez gestów, zachowania edytora i błędów dekodera. PDB i LFG mają częściowo wspólne źródła. Deduplikacja nie eliminuje podobnych zdań. Wyniki służą wyborowi prototypu.

## Odtworzenie

Uruchomić z nowego katalogu roboczego z kopią PolishClause.kt z tego commitu. Python 3, numpy 2.3.5, scikit-learn 1.8.0. Polecenie `python /ścieżka/do/scripts/pl_swipe_bench/clause_probe.py /ścieżka/do/UD_Polish-PDB /ścieżka/do/UD_Polish-LFG`. Skrypt tworzy pliki robocze z tekstami i lematami. Nie dodawać ich do repozytorium. Kolumny to TP, FP, FN, precyzja, czułość i liczba wskazań dla dosłownego ze. Dla każdej tabeli pierwsza lista dotyczy wszystkich kluczy, druga tylko ze/że.

- [UD Polish-PDB](https://github.com/UniversalDependencies/UD_Polish-PDB/tree/4a551ce2889daf07dae6027df0dd44670552ce87), Alina Wróblewska, CC BY-NC-SA 4.0, próba badawcza.
- [UD Polish-LFG](https://github.com/UniversalDependencies/UD_Polish-LFG/tree/dad3a1a1f071f3397d613ce1d57b3d63559bcf6c), Agnieszka Patejuk, Adam Przepiórkowski, GPL 3.0, próba kontrolna.
- [Milionowy podkorpus NKJP](https://nkjp.pl/index.php?page=14), CC BY 4.0, kandydat do dalszych prac. Nie użyto go do trenowania w tej próbie.
