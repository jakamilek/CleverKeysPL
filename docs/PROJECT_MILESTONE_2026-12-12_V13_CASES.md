# Przypadki rzeczowników w v13, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5, baza d32edd4fde07b552029523258456a852e6a2a7c6. CI #229 w toku podczas kontroli. Kontynuacja [próby rzeczowników](PROJECT_MILESTONE_2026-12-12_CONTEXT_NOUNS.md) na zamrożonych wynikach obu dekoderów. [Raport v13](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/reviewed-build-report.json) z audit/practical-candidates-v11. Nie zmieniano aplikacji ani pakietu.

## Kontrola danych

Użytkownik dostarczył language-intelligence.json.zip. SHA-256 samego JSON f354ad5d59bb79bd279a92c0aca1188b8aca8ae64823728f736d7431f743cae9. Zgodne z raportem rozmiar 28 756 734 bajty i 115 386 unikalnych kluczy, wszystkie występują w CKDT. Wewnętrzne skróty dictionary.bin i approved.json zgodne z plikiem z telefonu i zatwierdzonymi danymi. Raport nie zawiera niezależnego skrótu JSON. Wejść użytkownika nie dodano do Git.

Sprawdzono LanguageIntelligence.kt, build_compact_source_trial.py i build_approved_practical_v13.py. 115 377 wpisów ma lexicalReadings bez pełnego tagu, pozostałe 9 zawiera generatedFormProofs. Dla małych liter znaleziono w nich 5 zapisów rzeczownikowych. Praca jako nazwa i praca jako rzeczownik pospolity mają różne identyfikatory źródłowe. „Kapitalizacja” i „kapitalizacji” są w CKDT. „Kapitalizacją” występuje w SGJP jako subst:sg:inst:f, ale brakuje jej w CKDT. Nie należy do 269 odrzuconych. Brak decyzji o dodaniu.

## Odtworzenie

Po teście bazowym z podlinkowanego raportu, z zachowaniem katalogów wynikowych i context.jar, użyć morfeusz2==1.99.15, pl.sgjp.sgjp-2026.06.01 jak w commonFormsExpansion. Python 3.12.

```bash
python -B scripts/pl_swipe_bench/v13_cases.py /path/to/language-intelligence.json.zip /tmp/ud /tmp/kot /tmp/pdb-test /tmp/pdb-dev
```

Porównujemy formy małoliterowe subst. Wariant matched wymaga zgodności dokładnego lematu z wpisem v13 i maską małych liter albo dowodem formy. Full sprawdza istniejące słowa z CKDT bez tego ograniczenia. Oba wykorzystują SGJP. Compact pomija niejednoznaczne lematy rzeczownikowe oraz grupy z tylko jednym zapisem, zachowuje wszystkie potwierdzone przypadki. We wszystkich wariantach te same rozkłady przypadków z UD Polish-PDB train i te same progi. Dane UD pozostają w eksperymencie offline.

| Wariant | Klucze | Top 1 test / dev bez par | Top 1 test / dev z parami |
|---|---:|---:|---:|
| Bezpośrednie tagi v13 | 5 | 6107 / 6324 | 6121 / 6334 |
| matched | 46560 | 6117 / 6337 | 6131 / 6347 |
| full | 80350 | 6133 / 6354 | 6147 / 6364 |
| compact | 65886 | 6133 / 6354 | 6147 / 6364 |

Dodanie compact do par poprawiło 58 wyborów, zepsuło 2 i zmieniło jeden błędny na inny błędny. Top 3 bez zmian względem par (14 407 / 14 645), ponieważ reguła wyłącznie przestawia tę trójkę. Próba dotyczy rzeczowników i sztucznych gestów. Brak pomiaru na telefonie.

## Koszt i decyzja

Prototyp sprawdzony przez zapis i odczyt w pamięci. 13 715 grup, identyfikator 16 bitów i maska przypadków 8 bitów na każdą z 205 550 pozycji lex.tsv. 616 650 bajtów, po zlib poziom 9 224 656 bajtów, bez nagłówka i bez statystyk kontekstu. Nie jest to pomiar pamięci aplikacji. Indeks jest zależny od kolejności bazowej, nie wolno go adresować po pozycji zmienionej przez filtrację lub wpisy użytkownika.

Następnie sprawdzić mapowanie po kluczu, koszt oraz źródło reguł dopuszczone do dystrybucji. Przed zmianą rankingu ocenić też błędne awanse na innych częściach mowy i rzeczywistych gestach. Bez nowego APK, bez zmiany słownika i bez HerBERT.
