# CleverKeysPL v5.4 — audyt skrótów przed zmianą aplikacji

Stan z 24 grudnia 2026 r. Badana wersja [v5.3.1](https://github.com/jakamilek/CleverKeysPL/tree/8a226faf929f9611542a814c3785d7d374ba8172). Ten etap nie zmienia APK, modelu, ustawień ani indeksu gestów.

## Dane i powtarzalność

- [Pomiar SGJP](https://github.com/jakamilek/CleverKeysPL/actions/runs/51564277635), [skrypt](abbreviations54.py). Źródłem jest [tekstowa lista form SGJP 20261213](https://download.sgjp.pl/morfeusz/20261213/) z sumą SHA-256 archiwum 756a395fe4ad771ad76eb2de8066010af304da15e3c85aa67003090c80af15f9. Badanie liczy różne zapisy z rozróżnieniem wielkości liter, nie liczbę znaczeń.
- SGJP zawiera 374 różne zapisy ze znacznikiem skrótu. 232 występują z brev:pun, 155 z brev:npun, w tym 13 z oboma. 54 małoliterowe formy do 10 znaków mają też analizę poza klasą brev. Grupy mogą się pokrywać. Nie należy traktować 232 jako liczby bezpiecznych automatycznych zamian.
- Słownik gestów v13 ma 205 550 wpisów i zero wpisów zawierających kropkę. Z 32 badanych ciągów 30 występuje po pominięciu wielkości liter. Dot, Art i Al występują tylko z wielką literą. Brakuje m.in oraz p.n.e z wewnętrznymi kropkami. Test obejmuje sekcję słów dictionary.bin, nie wszystkie metadane pakietu.
- Projekt językowy [korzysta już z Morfeusza](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/3223265fbda33f98a3a3488c50947fb11c3c2d0e/docs/PL_MORFEUSZ_SGJP_ATTRIBUTION_2026-09-24.md). W source/abbreviations jest jedynie .gitkeep. Do aplikacji wystarczy wynik przetwarzania podczas budowania. Przy dystrybucji danych zachować autorstwo, warunki i wyłączenie odpowiedzialności z [licencji BSD dla danych fleksyjnych](https://morfeusz.sgjp.pl/doc/license/). Audyt nie eksportuje słownika.
- [Zasady RJP](https://rjp.pan.pl/app/uploads/2025/12/2-zalacznik-do-komunikatu-po-redakcji-do-druku11-25-wersja-ostateczna-jednolita.pdf), rozdziały 6 i 11. Kropka na końcu skrótu może jednocześnie zamykać zdanie. Skróty tytułów zależą od formy gramatycznej. Brak etykiety w SGJP nie jest dowodem błędu pisowni.

```bash
python3 scripts/pl_tiny_context/abbreviations54.py --v13 /path/to/dictionary.bin --sgjp /path/to/sgjp-20261213.tab.gz
```

## Ścieżki w kodzie v5.3.1

1. Autocapitalisation.shouldCapitalizeAtCursor akceptuje dodatni wynik getCursorCapsMode, potem korzysta z Android TextUtils. Rozpoznanie skrótu musi poprzedzać obie decyzje dla trybu początku zdania. Zachować ręczny Shift, nazwy własne, pola z wymuszoną wielkością i opcję kropki po liczbie. Sprawdzić również opóźnione odświeżanie Shift.
2. KeyEventHandler.sendText odpowiada za odstępy po kropce, podwójną spację i adresy. Nie wstawiać spacji wewnątrz m.in. i p.n.e. Z samego m. nie da się ustalić intencji. Najbezpieczniej zaproponować cały zapis jako jedną pozycję. Nie przekształcać min w m.in.
3. SuggestionHandler ma wspólną ścieżkę zatwierdzania gestu i wybranej propozycji, osobno przetwarza stukanie. Przy wpisywaniu ręcznym kropka resetuje okno uczenia. Trzeba odróżnić skrót od końca wypowiedzi także w uczeniu, nie tylko przy Shift.
4. SmartAutoSpace.committedWordDeleteCount akceptuje słowo lub słowo ze spacją. Przy zapamiętanym "np" i tekście "np. " zwraca null. W innych ścieżkach cofania i autokorekty występuje długość słowa + 1. Przechowywać osobno słowo leksykalne, faktycznie zapisany fragment i pozycję w edytorze. Przed zamianą potwierdzać pełny fragment i pozycję. Przy rozbieżności nie usuwać tekstu. Cofnięcie automatycznej kropki nie może powodować jej ponownego dodania po kolejnej spacji.
5. PolishReview.ReviewScope.parts ma własne 16 form. Brakuje dot, itp, itd i tzw. Z kolei ul. zawsze hamuje podział, nawet jako rzeczownik na końcu zdania. PolishReview.suggest pomija cały fragment, jeśli filtr adresu znajdzie ciąg niebiałych znaków po obu stronach kropki. W odtworzeniu wyrażeń regularnych widać to dla m.in., p.n.e., itp., i 3.4. Dla zatwierdzonych skrótów wyłączyć z detekcji adresu wyłącznie dokładny token z granicami, bez zmiany indeksów znaków. Zachować ochronę prawdziwych adresów w tym samym fragmencie.

## Propozycja pierwszego wdrożenia

Wspólna decyzja dla trzech sposobów wpisywania i SI. Osobno ocenić potrzebę kropki i to, czy zamyka zdanie. Przy samym skrócie itp. bez dalszego tekstu nie znamy intencji. Domyślnie kontynuować małą literą, pozwolić na Shift i nowy wiersz. Po dopisaniu dalszej części SI może ocenić granicę ponownie.

- Automatycznie po zatwierdzeniu całego tokenu w zwykłym polskim tekście sprawdzić w pierwszej kolejności np, dot, itp, itd, tj, tzn, tzw i godz. Zachować oryginalną pisownię nazw, wyrazów użytkownika i wersalików. Dla Dot bez dowodu intencji proponować dot. na pasku.
- Dla homonimów ul, im, ust, ok i min użyć propozycji do wyboru. Nie wymuszać kropki po dr, nr, mgr, wg, pkt, zł, km, kg. Obsługę tytułów odmienionych pozostawić kontekstowi. Dla art i inż w pomiarze nie było etykiety brev, co wymaga osobnego sprawdzenia.
- Pominąć edytory haseł, adresów, liczb, terminali i wyszukiwania. Nie korygować wewnątrz wyrazu, zaznaczenia, adresu ani po zmianie kursora. Nie modyfikować wag dekodera.

## Scenariusze akceptacyjne do uruchomienia po integracji

To plan testów, nie wyniki z telefonu. Każdy stosowny przypadek sprawdzić przez stukanie, gest i wybór propozycji, z włączoną i wyłączoną spacją po sugestii.

| Wejście lub czynność | Oczekiwanie |
|---|---|
| Kup np jabłka | Kup np. jabłka |
| Pismo dot zamówienia | Pismo dot. zamówienia, bez utraty początku zdania w SI |
| Kup np. jabłka | Jedna kropka i pojedynczy odstęp |
| Zapytaj np. Annę | Zachowane imię i ręczny Shift |
| Papier itp. kupisz tutaj | SI nie wymusza wielkiej litery |
| Kupiłem papier itp. Wróciłem. | Dwa zdania, bez podwójnej kropki |
| Daj im czas. To był ul. Potem zniknął. | Bez im. i bez sklejenia zdań |
| Przy ul. Leśnej | Zachowana wielka litera nazwy |
| Kup m.in. chleb. | Bez odstępu wewnątrz skrótu, SI nadal analizuje resztę |
| 5 min, 3 km, 10 zł, nr 5 | Bez dodanych kropek |
| Wersja 3.4, liczba 5,2, zdanie kończące się na 3. | Zachowana obsługa liczb i dotychczasowe ustawienia |
| example.pl, a@b.pl, https://np.pl | Bez zmian i bez odblokowania SI dla adresu |
| Po geście np wybrać inne słowo | Pojedyncza zamiana całego zapisu, bez osieroconej kropki |
| Cofnąć dodaną kropkę, następnie spacja | Bez ponownej korekty tego tokenu |
| Przenieść kursor przed wybraniem alternatywy | Brak kasowania w nowej pozycji |
