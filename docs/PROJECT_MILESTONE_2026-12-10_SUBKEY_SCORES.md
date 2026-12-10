# Trwałe preferencje podklawiszy, 10 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza 2e80987de5583a655e496afbcb2a383f471fda31. W CI #206 kompilacja przeszła, a SwipeAutocapCommitTest nadal wymagał spacji po kropce w wyszukiwaniu. Zaktualizowano oczekiwany wynik na 3.bowie. Nie opublikowano APK z #206.

SubkeyScores, SubkeyUsage i Keyboard2View przechowują lokalne wyniki według układu, klawisza i wariantu. Po 32 punktach kolejne zatwierdzenie dzieli wcześniejsze wyniki tego klawisza przez dwa, zaokrąglając w dół, i przyznaje jeden punkt. W pliku preferencji są identyfikatory i sumy, bez listy kolejnych naciśnięć. PrivacySection usuwa je przy czyszczeniu wyuczonych danych. Dotychczasowe bramki prywatności pozostają aktywne. SubkeyScoresTest obejmuje ponowne otwarcie magazynu, zmianę nawyku, zmianę przypisania i usunięcie danych.

Następny krok to sprawdzenie CI, pobranie artefaktu arm64-v8a po publikacji oraz próba wyboru po ponownym uruchomieniu na Nubii. Przy sporządzaniu wpisu brak wyników nowego CI, artefaktu i sumy kontrolnej.
