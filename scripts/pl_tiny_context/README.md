# Dwa małe modele dla CleverKeysPL

Eksperyment offline z 13 grudnia 2026 na bazie kompilacji 247. Nie zmienia APK, ustawień, modelu HerBERT ani słownika. Kod służy do badań. Nie publikujemy danych treningowych, wag ani tekstu z telefonu.

## Decyzja

Pozostawić Polish Hybrid bez nowych automatycznych zmian. Prototyp wyboru pisowni przy ostrożnym progu poprawia kolejność słownikową, ale próba nie dowodzi poprawy po rzeczywistych gestach. Połączenie modeli nadal wstawia błędne przecinki. Odróżnienie „Wracam ze” od „Myślę, że” zawodzi, gdy słownik w obu wypadkach podaje „że” jako pierwsze. Ręczne wskazanie „ze” zachowuje wybór użytkownika. Nie trenowano na wiadomościach użytkownika. Przykłady w evaluate.py są kontrolami jakości, nie są cechami modelu.

## Metoda

Dwie niezależne regresje logistyczne z haszowaniem cech tekstowych do 524288 pozycji. Łącznie 4 194 312 bajtów wag FP32 z wyrazami wolnymi. To wielkość samych tablic. Pełnego RAM, zużycia energii i opóźnień na Androidzie nie mierzono. Dane treningowe pochodzą z tekstów, bez destylacji HerBERT-a. Mniejszy [polish-distilroberta](https://huggingface.co/sdadas/polish-distilroberta) przy 82 mln parametrów nawet przy jednym bajcie na parametr przekracza założone 50 MB. [Polish Punctuation Restorer](https://huggingface.co/tomekceszke/polish-punctuation-restorer) uczył się na prozie literackiej. Nie przeprowadzono inferencji tych dwóch modeli.

- tiny.py wykorzystuje do 24 tokenów po lewej. Znaki interpunkcyjne także zajmują miejsce. To uproszczenie w stosunku do okna 24 słów w Androidzie. Wyklucza pierwsze słowa, pozycje bez odstępu oraz pozycje bez poprzedniego tokenu literowego lub liczbowego. Pomija dokładne powtórzenia zdań po normalizacji odstępów i wielkości liter w kolejności train, dev, test, LFG. Poprzedni tekst jest prawidłowy, błędy nie kumulują się.
- Pierwszy model trenuje wybór małych liter z tej samej grupy po usunięciu polskich znaków oraz zadanie pomocnicze wielkiej litery. O kolejności bazowej decyduje mniejsza wartość bajtu rangi CKDT v13. Do testu wariantów trafiają pozycje z poprawnym słowem w grupie. Porównanie pisowni korzysta z ostatnich czterech tokenów. Diagnostyka wielkości liter korzysta także z dalszych tokenów. evaluate.py nie zmienia automatycznie wielkości liter. Pary typu „bazie/będzie” wymagają innego zbioru kandydatów oraz treningu na wynikach dekodera.
- Drugi model dostaje kontekst bez docelowego przecinka i proponowane słowo, bez następnych słów. Trening obejmuje 205 624 pozycje. Wybrano najniższe progi od 0 do 11,9 co 0,1 spełniające na dev co najmniej 30 decyzji i 97% precyzji przecinka albo 95% poprawności proponowanego zastępstwa. Wyszło 2,8 dla logitu przecinka i 5,1 dla przewagi alternatywy. To progi eksperymentalne. Nie są prawdopodobieństwami.
- Przy ręcznym wyborze evaluate.py blokuje zmianę słowa i osobno ocenia przecinek. Dla automatycznej decyzji ostrożny wariant przy małej przewadze lidera wymaga zgodności interpunkcji dla całej grupy. Ten wariant powstał po analizie wyników testu i wymaga niezależnej walidacji.

## Wyniki

| Zbiór | Warianty | Trafienia v13 | Bez progu | Ostrożnie | Naprawy / straty przy progu |
|---|---:|---:|---:|---:|---:|
| PDB test | 3222 | 2704 | 2864 | 2824 | 121 / 1 |
| LFG test | 836 | 731 | 742 | 749 | 18 / 0 |

| Zbiór i wejście modelu przecinków | Trafne | Zbędne | Pominięte |
|---|---:|---:|---:|
| PDB test, prawidłowe słowo bez progu ostrożnego | 925 | 163 | 1048 |
| PDB test, prawidłowe słowo z progiem | 537 | 21 | 1436 |
| PDB test, wybór modelu pisowni z progiem | 542 | 67 | 1431 |
| PDB test, dodatkowa kontrola zgodności | 444 | 30 | 1529 |
| LFG test, prawidłowe słowo z progiem | 87 | 1 | 236 |
| LFG test, wybór modelu pisowni z progiem | 87 | 12 | 236 |
| LFG test, dodatkowa kontrola zgodności | 63 | 1 | 260 |

W tabeli przecinków oceniamy wyłącznie pozycję znaku. Samo słowo może nadal być błędne. Dla 24 365 pozycji PDB test model dostaje wybrany wariant, gdy pozycja należy do grupy, a w pozostałych pozycjach otrzymuje prawidłowe słowo. Nie symuluje pominięcia słowa przez dekoder.

Na [historycznych przykładach v5](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/ebbe16b2cea2a924a7fef4feb635b2cf44ebbed3/experiments/ai_compare_v5_results/RESULTS.md) klasyfikacja małej i wielkiej litery daje 33/64 wobec 32/64 bazowo i 50/64 dla HerBERT-a. Przecinek przy znanym słowie daje 18/20 przy granicy 0,5 oraz 13/20 z progiem ostrożnym wobec 15/20 dla HerBERT-a. To te same zadania z różnymi oknami i adapterami. Użyto zapisanych wyników HerBERT-a. Mała próba nie rozstrzyga przewagi.

Na komputerze mediana i p95 wywołania predict na grupach po rozgrzaniu wyniosły 0,28 i 0,43 ms. Pomiar obejmuje tworzenie cech i decyzję obu modeli z gotowych tokenów. Pomija aplikację, tokenizację i rozpoznawanie gestu.

[Historyczny pomiar Polish Hybrid](../../docs/PROJECT_MILESTONE_2026-12-12_CONTEXT_NOUNS.md) dał 6107/7188 na syntetycznych gestach rzeczowników. Brak plików wynikowych poszczególnych gestów i lokalnego kompilatora Kotlin uniemożliwił tu ponowne porównanie na identycznych listach. Nie zestawiać procentowo z tabelą pisowni. Dodano adapter odtwarzania i sprawdzono jego format na dwóch sztucznych wierszach. Przed integracją trzeba zweryfikować pełne listy i kontekst na niezależnych gestach, licząc brak poprawnego słowa wśród kandydatów, trafienia na pierwszej pozycji i błędne awanse.

## Odtworzenie

Python 3.12.16, Linux x86_64, CPU. W osobnym pustym katalogu poza repozytorium umieść dictionary.bin v13 i [cases.json](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/ebbe16b2cea2a924a7fef4feb635b2cf44ebbed3/experiments/ai_compare_v5/cases.json). Skrypt sprawdza sumy danych. Użyto [UD Polish-PDB r2.17](https://github.com/UniversalDependencies/UD_Polish-PDB/tree/4a551ce2889daf07dae6027df0dd44670552ce87) Aliny Wróblewskiej, IPI PAN, CC BY-NC-SA 4.0, oraz [UD Polish-LFG](https://github.com/UniversalDependencies/UD_Polish-LFG/tree/r2.17), GPL 3.0, tylko test. Korpus PDB ma ograniczenie niekomercyjne. Przed dystrybucją wag potrzebna jest odrębna ocena praw do danych. Do uruchomienia na CPU w GitHub Actions potrzebny jest dostęp do wejść, także lokalnego słownika. Nie dodano workflow ani wysyłania danych.

```bash
B=/path/to/CleverKeysPL/scripts/pl_tiny_context
python -m pip install -r "$B/requirements.txt"
python "$B/prepare.py" /path/to/UD_Polish-PDB /path/to/UD_Polish-LFG
python "$B/tiny.py"
python "$B/evaluate.py"
```

Dla katalogu D z [pdb.sh](../pl_swipe_bench/pdb.sh) i bibliotek K z context.sh można porównać zmiany wewnątrz listy połączonej przez produkcyjny PolishHybridRank. Ten adapter dostaje tylko jedno poprzednie słowo, zgodnie z formatem previous.

```bash
java -cp "$K/*" ContextReplayKt "$D" > "$D/ranked.tsv"
python "$B/evaluate.py" "$D"
```
