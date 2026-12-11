# Kropka w pasku adresu i wyszukiwaniu, 11 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza ea2adfb10e6d15709fec5cbdacf92fda86dc7586, CI #211 zakończony pomyślnie.

EditorSpacingPolicy rozpoznaje akcję wyszukiwania, pola URI i filtrowania oraz jednowierszowe pola tekstu zwykłego lub WWW z akcją przejścia. KeyEventHandler stosuje tę regułę przy kropce i zamianie dwóch spacji na kropkę. SuggestionHandler stosuje ją przy kolejnym maźnięciu i wyborze podpowiedzi. EditorSpacingIntegrationTest i SwipeAutocapCommitTest zawierają przypadki regresji.

Do potwierdzenia na telefonie po CI: wpisać adres.pl w tym samym pasku przeglądarki, sprawdzić również kolejne słowo maźnięciem po kropce. Dokładne flagi tego edytora pozostają nieustalone. Na etapie zapisu brak wyniku nowego CI, artefaktu i sumy kontrolnej.

## Druga kropka w domenie z www

Baza 69d8dac783f60718bfc464b755e304f9da325e10, CI #212 zakończony pomyślnie. Użytkownik podał przykład „www.chatgpt. com”. SmartAutoSpace rozpoznaje wpisywany host zaczynający się od www. także w zwykłym polu tekstowym. Obsługa kropki i podpowiedzi korzysta ze wspólnej reguły. Dodano test wpisania całego adresu i test maźnięcia „com” po drugiej kropce. Następny krok to sprawdzenie CI tej zmiany i próba w pasku przeglądarki na Nubii.
