# Pierwsze maźnięcie po dodaniu słowa, 10 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5, bazowy HEAD b4ebec480f1c8a6dd161c5c943876305da4cb716.

ConfigurationManager i PreferenceUIUpdateHandler pomijają odświeżanie konfiguracji oraz ponowne ustawianie klawiatury dla zapisów custom_words i disabled_words danego języka. Keyboard2View.setKeyboard zerował stan dotyku. Odświeżanie słownika swipe pozostaje aktywne. WordPredictor aktualizuje prefiksy osobistych wpisów bez ponownego indeksowania wszystkich bazowych słów. Komunikat i jego obsługa cofnięcia pozostają bez zmian.

Sprawdzono ścieżkę od zapisu preferencji do wyzerowania wskaźników i indeksowania. Zaktualizowano LanguagePreferenceKeysReverseLookupTest i UserDictionaryReachesSwipeTest. Przy zapisie brak nowego artefaktu, sumy kontrolnej i wyniku CI. Bez pomiaru na telefonie nie ustalono czasu przebudowy indeksu geometric. Na Nubii sprawdzić osobno pierwszy gest bez czekania na komunikat, przejście do następnego słowa po spacji i dwukrotne dotknięcie komunikatu w celu cofnięcia dodania.
