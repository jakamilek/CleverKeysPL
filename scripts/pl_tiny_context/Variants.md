# Eksperyment przed v5.3 — ścieżki alternatywne

Badanie lokalne na dictionary.bin v13. Nie zmienia APK ani słownika. [Metoda uproszczonej oceny geometrii](V52.md) jest tu używana bez korekty rozpiętości. Do oceny wpływu na telefon potrzebne są jeszcze testy z pełnym dekoderem i hybrydą.

## Dobór kandydatów

Z pisowni słownikowej małymi literami tworzymy po jednej zmianie na próbę. Warianty ó → u, rz → z, ż → rz, ch → h, h → ch (poza ch). Zastępujemy polskie litery odpowiadającymi im klawiszami i scalamy sąsiadujące powtórzenia. Tak otrzymujemy 55 860 ścieżek. Usuwamy 599 ścieżek istniejących w słowniku, 2187 niejednoznacznych nowych oraz ścieżki krótsze niż cztery klawisze. Zostaje 52 973. To sztuczne możliwości pomyłek. Ich częstości w codziennym pisaniu nie znamy.

- ktury prowadzi do który, pomuc do pomóc.
- krul pokrywa się z Krul, morze z morze. Nie należy wymuszać podmiany.
- zeka może prowadzić do rzeka i rzeką. W tej próbie wykluczona.
- muj jest za krótkie przy tym limicie. Rozważyć osobno po pomiarach.
- Próba nie obejmuje zmian odstępów, literówek wielokrotnych ani wszystkich kierunków zamiany.

## Wyniki

Dwie oddzielne listy. Kandydat z dodatkowej listy może wejść na trzecie miejsce, gdy jest spoza pierwszej trójki, ma koszt do 0,45 i wygrywa z liderem o więcej niż badany próg. Przy pustej liście podstawowej oceniamy go jako dodatkową propozycję. Poniżej próg 0,20, najbardziej zachowawczy z czterech wypróbowanych. Liczymy trafienia według formy po zamianie wielkich liter na małe. Zbiory obejmują ścieżki o co najmniej czterech klawiszach po scaleniu powtórzeń, losowane z powtórzeniami.

| Ślady | Szum | Liczba | Trafienia w trójce przed | Propozycje | Odzyskane | Utracone |
|---|---:|---:|---:|---:|---:|---:|
| Kontrolne | 0,15 | 10 000 | 9908 | 0 | 0 | 0 |
| Z zamianą | 0,15 | 10 000 | 5425 | 3564 | 3481 | 3 |
| Kontrolne | 0,25 | 20 000 | 18 528 | 11 | 0 | 1 |
| Z zamianą | 0,25 | 20 000 | 10 161 | 5243 | 4942 | 7 |

Gesty z zamianą powstają z tej samej listy, której używa dekoder. Wyniki pokazują potencjał dopasowania ścieżek znanych z góry. Nie wolno ich interpretować jako skuteczności korekty dowolnych błędów. Próg wybrany po obejrzeniu wyników. Dodatkowe 52 973 ścieżki nie powinny automatycznie powiększać słownika gestów. Przed integracją ocenić zużycie pamięci i koszt ograniczonego wyszukiwania. Wykluczyć również kolizje ze słowami użytkownika, respektować wyłączenia i ręczny wybór.

## Odtworzenie

Uruchomić w katalogu scripts/pl_tiny_context z kompilatorem GCC 14.2 i Pythonem 3. Zmienić ścieżkę do słownika.

```bash
set -eo pipefail
d=/path/to/dictionary.bin
tmp=$(mktemp -d)
g++ -std=c++17 -Wall -O3 -fopenmp variants.cpp -o "$tmp/variants"
python3 v52.py "$d" > "$tmp/words"
python3 variants.py "$d" >> "$tmp/words"
"$tmp/variants" < "$tmp/words"
```
