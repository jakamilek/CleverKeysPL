# Trwałe preferencje podklawiszy, 10 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza 2e80987de5583a655e496afbcb2a383f471fda31. W CI #206 kompilacja przeszła, a SwipeAutocapCommitTest nadal wymagał spacji po kropce w wyszukiwaniu. Zaktualizowano oczekiwany wynik na 3.bowie. Nie opublikowano APK z #206.

SubkeyScores, SubkeyUsage i Keyboard2View przechowują lokalne wyniki według układu, klawisza i wariantu. Po 32 punktach kolejne zatwierdzenie dzieli wcześniejsze wyniki tego klawisza przez dwa, zaokrąglając w dół, i przyznaje jeden punkt. W pliku preferencji są identyfikatory i sumy, bez listy kolejnych naciśnięć. PrivacySection usuwa je przy czyszczeniu wyuczonych danych. Dotychczasowe bramki prywatności pozostają aktywne. SubkeyScoresTest obejmuje ponowne otwarcie magazynu, zmianę nawyku, zmianę przypisania i usunięcie danych.

Następny krok to sprawdzenie CI, pobranie artefaktu arm64-v8a po publikacji oraz próba wyboru po ponownym uruchomieniu na Nubii. Przy sporządzaniu wpisu brak wyników nowego CI, artefaktu i sumy kontrolnej.

## Wynik CI #207

CleverKeysPL, trial/polish-keyboard-controls, HEAD 71432b9e036d585a0c79cd961cf9da67b7f33efd. W runie 48631052599 kompilacja, testy JVM, kontrola pamięci i wybrane testy integracyjne przeszły. Przed etapem lint opublikowano apk-debug (ID 16450831027, SHA-256 archiwum a14331d808e38944c22a3c4472bbb6597e0aa7340de5109f66977d7e807cc044). Lint zgłosił trzy błędy. Pierwszy dotyczył odczytu SurroundingText.text poza jawnym warunkiem API 31 w SuggestionHandler.idleSnapshot. Poprawka obejmuje warunkiem pobranie danych, odczyt tekstu i obu granic zaznaczenia. Ścieżka dla starszych edytorów zostaje zachowana. Sprawdzić kolejny lint oraz próbę zapamiętania wariantu po restarcie na telefonie.
