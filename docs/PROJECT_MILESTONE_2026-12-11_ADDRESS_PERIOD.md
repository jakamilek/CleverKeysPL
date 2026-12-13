# Kropka w pasku adresu i wyszukiwaniu, 11 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza ea2adfb10e6d15709fec5cbdacf92fda86dc7586, CI #211 zakończony pomyślnie.

EditorSpacingPolicy rozpoznaje akcję wyszukiwania, pola URI i filtrowania oraz jednowierszowe pola tekstu zwykłego lub WWW z akcją przejścia. KeyEventHandler stosuje tę regułę przy kropce i zamianie dwóch spacji na kropkę. SuggestionHandler stosuje ją przy kolejnym maźnięciu i wyborze podpowiedzi. EditorSpacingIntegrationTest i SwipeAutocapCommitTest zawierają przypadki regresji.

Do potwierdzenia na telefonie po CI: wpisać adres.pl w tym samym pasku przeglądarki, sprawdzić również kolejne słowo maźnięciem po kropce. Dokładne flagi tego edytora pozostają nieustalone. Na etapie zapisu brak wyniku nowego CI, artefaktu i sumy kontrolnej.

## Druga kropka w domenie z www

Baza 69d8dac783f60718bfc464b755e304f9da325e10, CI #212 zakończony pomyślnie. Użytkownik podał przykład „www.chatgpt. com”. SmartAutoSpace rozpoznaje wpisywany host zaczynający się od www. także w zwykłym polu tekstowym. Obsługa kropki i podpowiedzi korzysta ze wspólnej reguły. Dodano test wpisania całego adresu i test maźnięcia „com” po drugiej kropce. Następny krok to sprawdzenie CI tej zmiany i próba w pasku przeglądarki na Nubii.

## Spacja w chwili naciśnięcia kropki

Użytkownik potwierdził objaw w pasku przeglądarki i w czacie. Baza 6b043669cc456259cbc10b0d05e5e96e104bca19, zielony CI #213. KeyEventHandler sprawdza dodatkowy kontekst kursora, gdy pierwszy odczyt zawiera wyłącznie krótką etykietę domeny. EditorSpacingIntegrationTest sprawdza stan bezpośrednio po drugiej kropce przy skróconym odczycie. Dokładna odpowiedź edytora telefonu pozostaje nieznana. Sprawdzić nowy CI i wpisać www.chatgpt.pl na Nubii.
Dla ciągłego wpisywania po rozpoznaniu www. klawiatura śledzi również bieżący człon (maksymalnie 63 znaki) w pamięci sesji. Osobny test odtwarza brak szerszego kontekstu.

CI #214 (48854700772), HEAD 58bd3e429f19b8baaafa86a52527998277e3d82b. Kompilacja przeszła. W EditorSpacingIntegrationTest 1 z 24 prób zakończyła się błędem: odczyt samej etykiety, oczekiwane „www.chatgpt.”, otrzymane „www.chatgpt. ”. Poprawiono przygotowanie zapytania ExtractedTextRequest w teście JVM i dodano kontrolę faktycznego odczytu z połączenia. W aplikacji zapytanie jest tworzone leniwie i używane ponownie. Nadal wymagany wynik ponownego CI i próba na telefonie.
