# Tymczasowy pasek cyfr w Polski2, 13 grudnia 2026

PR #5, trial/polish-keyboard-controls. Baza 2a81708c (CI #235). Po optymalizacji odczytu użytkownik ocenił przełączanie aplikacji jako bardzo szybkie, a oczekiwane słowa zwykle mieściły się w trzech pierwszych wynikach. Brak pomiaru czasu pierwszego gestu na Androidzie. Przed dalszą optymalizacją sprawdzamy ergonomię. Zachować v13, Polish Hybrid, selektywną odmianę i ustawienia. Bez scalania i zmian main.

## Próba na Nubii

1. W zwykłym polu z widocznymi sugestiami przytrzymaj E, wybierz 3. Powinna pojawić się jedna trójka oraz rząd 1–0 w miejscu podpowiedzi. Porównaj położenie liter przed i po.
2. Dotknij kolejno 0, 0, 7. Odczekaj kilka sekund. Oczekiwany tekst to 3007, pasek nadal widoczny.
3. Naciśnij Backspace. Powinno zostać 300 i wrócić podpowiedzi. Powtórz próbę osobno z literą, spacją, Shift i gestem słowa. Pierwsze naciśnięcie ma wykonać zwykłą czynność.
4. Sprawdź zmianę pola, kliknięcie w tekst i ponowne otwarcie klawiatury. Pasek powinien zniknąć. Edytor, który nie zgłasza dotknięcia ani zmiany pola, może pozostawić pasek do kolejnego klawisza.
5. Przytrzymaj literę i wybierz znak diakrytyczny albo anuluj. Pasek nie powinien się pojawić. Sprawdź też zwykły układ 123+, hasło oraz wyłączone podpowiedzi. Pasek nie tworzy dodatkowego miejsca.

Test PointersSubkeyPopoverTest obejmuje wyzwalanie po wyborze cyfry oraz przypadki bez aktywacji. Wygląd i zachowanie w aplikacjach wymagają odbioru na urządzeniu.
