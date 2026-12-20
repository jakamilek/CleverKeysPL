# Pokrycie tekstu przez słownik gestów v13

Porównanie z polami # text korpusu [UD Polish-LFG r2.17](https://github.com/UniversalDependencies/UD_Polish-LFG/tree/r2.17) autorstwa Agnieszki Patejuk i Adama Przepiórkowskiego (GPL 3.0). Skrypt czyta lokalne dane. Pomiar obejmuje tylko formy kanoniczne dictionary.bin, bez metadanych, dodatkowych słowników, generowania odmian, wyłączeń i personalizacji. W obu źródłach litery zamieniono na małe. Pominięto liczby, wyrazy połączone łącznikiem i ciągi spoza polskiego alfabetu rozszerzonego o pozostałe litery ASCII.

| Zbiór | Zdania | Wystąpienia | Różne formy | Brakujące wystąpienia | Różne brakujące formy |
|---|---:|---:|---:|---:|---:|
| dev | 1745 | 10 286 | 5223 | 470 | 463 |
| test | 1727 | 10 304 | 5192 | 504 | 493 |

W obu zbiorach łącznie brakuje 974 z 20 590 wystąpień. Wśród braków są nazwy własne, nietypowa pisownia i poprawne odmiany. Dla par dach → dachom, szarpnąć → szarpnął, grobowiec → grobowcom, rozesłać → roześlijcie i gawędzić → gawędząc w słowniku występuje tylko forma po lewej. Wynik nie mierzy odsetka błędnych podkreśleń w edytorze. Zbiory te służyły również do wcześniejszych badań modeli.

Przy budowie usługi pisowni zachować odrębne wagi i indeks gestów. Przed wskazaniem błędu sprawdzać pełniejsze źródło fleksyjne i słowa użytkownika. Sam brak trafienia w słowniku v13 nie rozstrzyga o błędzie. Nie importować automatycznie listy braków z materiału do oceny.

## Powtórzenie

W katalogu scripts/pl_tiny_context, po podstawieniu katalogu LFG i ścieżki słownika, uruchomić poniższe polecenie.

```bash
python3 coverage.py /path/to/dictionary.bin "$LFG/pl_lfg-ud-dev.conllu" "$LFG/pl_lfg-ud-test.conllu"
```
