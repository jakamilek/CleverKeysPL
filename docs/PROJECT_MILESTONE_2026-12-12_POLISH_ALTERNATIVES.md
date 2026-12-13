# Przytrzymanie i polskie podpowiedzi, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza 22267e14128deac1efee9f3d2efab9ce85c76929, CI #215 zakończony pomyślnie. Użytkownik potwierdził poprawkę kropki.

Pointers dopuszcza dryf do 30% szerokości klawisza z podklawiszami, z minimum 15 px, przed opuszczeniem strefy startowej. SuggestionHandler i PolishSuggestionOrder porządkują listę po dekodowaniu. Znane pełne słowo z kliknięć i wynik po korekcie swipe trafiają na początek zwykłych polskich podpowiedzi. Do dwóch bliskich pisowni obok, pierwszeństwo końcówki. Nowe warianty wymagają aktywnego wpisu słownika. Zachowano powiązanie istniejących wyników z punktacją.

Sprawdzono diff i przygotowano testy PointersSubkeyPopoverTest, EditorPredictionRegressionTest i SwipeAutocapCommitTest. Wynik nowego CI i suma artefaktu oczekują na kompilację. Próby na Nubii obejmują lekkie przesunięcie podczas przytrzymania E, szybkie „po”, klikane „ze”, „że”, „pisze”, „piszę” oraz porównanie wpisanej formy po swipe z pierwszą propozycją i zastąpienie jej drugą.
