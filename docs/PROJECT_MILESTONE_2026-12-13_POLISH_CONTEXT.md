# Polish Hybrid · kontekst gestu, 13 grudnia 2026

Punkt odniesienia to przyjęte na Nubii CI #239 (09dc522d). Gałąź trial/polish-keyboard-controls, PR #5. Słownik v13, wagi i indeks SGJP pozostają bez zmian. Warianty dotyczą gestów. Klawiatura nie poprawia historycznego tekstu podczas zwykłego pisania.

## Audyt v13

Z katalogu głównego uruchomić `python3 scripts/pl_swipe_bench/audit_v13_context.py dictionary.bin language-intelligence.json.zip /tmp/variants.json src/main/assets/pl_cases/cases.bin`. Skrypt weryfikuje skróty obu wejść i indeksu. Pliki użytkownika i wygenerowany słownik rodzin pozostają poza repozytorium.

205 550 zapisów, 115 386 kluczy metadanych. Po zmianie wielkości liter i sprowadzeniu ą ć ę ł ń ó ś ź ż do a c e l n o s z z pozostaje 193 078 kluczy. 12 204 grupy różnią się znakami, łącznie 24 676 zapisów. Rozkład liczby form wynosi 11 974 pary, 194 trójki, 34 czwórki i dwie grupy po pięć. Wszystkie formy mają metadane w 3867 grupach, część w 3853, żadna w 4484. Nie oznacza to pełnych tagów morfologicznych. W zweryfikowanym indeksie jest 2928 par o wspólnym identyfikatorze rzeczownika i rozłącznych maskach przypadków, w tym 2901 par mianownik–narzędnik. „Może” i „morze” mają różne klucze.

## Zakres wersji próbnej

- Polish Hybrid, HerBERT wyłączony. Tryb zrównoważony jest domyślny. Można ograniczyć wybór do ze/że, ustawić ostrożny lub rozszerzony (m.in. idę tą). Nazwy własne mają przełącznik i obejmują na razie Łódź/łódź. Wybór zależy od obecności wariantu w wynikach lub słowniku i wyłączeń użytkownika.
- Odmiana rzeczowników korzysta z istniejącego przełącznika. Dodano obsługę jednego rozpoznanego przymiotnika lub zaimka po przyimku. Obowiązuje ten sam lemat, pierwsze trzy pozycje i próg połowy punktacji. Brak pełnego modelu zgody rodzaju i liczby.
- Automatyczne przecinki są wyłączone domyślnie. Wymagają obu automatycznych spacji, końca pola, obsługi odczytu kursora i zaznaczania. Przykłady do sprawdzenia to „Wiem, że”, „Mam nadzieję, że”, „Nie wiem, czy”. Kontrole ujemne to „mimo że”, „chyba że”, „dlatego że”, „Wiem, że” z własnym przecinkiem. Natychmiastowy Backspace powinien usunąć tylko automatyczny przecinek. Zmiana pola lub położenia kursora unieważnia cofanie.
- Obecne lokalne uczenie i opcjonalny ranking według historii zachowują pierwszeństwo przy awansie innego słowa. Nie dodano magazynu treści ani nowego modelu statystycznego. Nie dołączono korpusów. Próbę wykonywać również w trybie prywatnym, wyszukiwarce, po Shift i po zmianie pola.
- Sprawdzić ręcznie „widzę ją”, „to jestem ja”, „wesołych świąt”, „cały świat”, „przed nową szkołą”, „do nowego domu” oraz wybór drugiej propozycji po geście. Wrócić do paska cyfr i sprawdzić, czy po wpisaniu 3007 następuje powrót sugestii.
- Pomiar PL_RULES_WARM_NS obejmuje tylko ciepłe wywołania reguł w JVM. Nie obejmuje komunikacji z edytorem, Androida, dekodowania, odczytów słownika ani pełnego czasu gestu.

## Dane do oceny

[Licencja Morfeusza](https://morfeusz.sgjp.pl/doc/license/), [milionowy podkorpus NKJP](https://nkjp.pl/index.php?page=14), [UD Polish-PDB](https://universaldependencies.org/treebanks/pl_pdb/index.html). PDB r2.17 służy wyłącznie do odrębnej kontroli zachowania reguł. Nie używać wyników na dopasowanych przykładach jako miary trafności dekodera na telefonie.
