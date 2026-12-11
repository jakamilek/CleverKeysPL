# Swipe po zapisie słowa, odstępy w treści wiadomości i położenie cyfr

11 grudnia 2026, CleverKeysPL, trial/polish-keyboard-controls, PR #5. Bazowy HEAD 99625510d1a4ce79b03c367a12a092f1b18ff274. Poprzedni CI #210 zakończył się pomyślnie. Użytkownik nadal obserwował zwłokę na telefonie.

SuggestionHandler wpisuje wynik bezpośrednio z uporządkowanych kandydatów swipe. GeometricEngineAdapter zachowuje bazę CKDT dla tego samego źródła. TemplateCache i TemplateIndex mogą wykorzystać zgodny końcowy fragment poprzedniego indeksu dla tej samej geometrii i języka. Kolejność słów i kubełki są wyznaczane dla aktualnego słownika.

KeyEventHandler weryfikuje pozycję i treść przed kursorem przed dołączeniem spacji do kolejnej litery. Obejmuje to maźnięte słowo i sformatowany przecinek przed istniejącym odstępem. Pointers wyświetla preferowaną cyfrę pośrodku listy. Przy parzystej liczbie znaków zajmuje prawe ze środkowych pól.

Dodano przypadki regresji do SwipeAutocapCommitTest, GeoDecoderCoreTest, EditorSpacingIntegrationTest i PointersSubkeyPopoverTest. Lokalny Gradle wymaga pobrania niedostępnej dystrybucji. Wynik CI, artefakt i suma kontrolna oczekują na kompilację tej rewizji. Próba na Nubii obejmuje dodanie słowa i natychmiastowy gest „po”, przytrzymanie E i wybór sąsiedniego znaku oraz wpisanie „i” i „w” po maźnięciu i przecinku w treści wiadomości FairMail.
