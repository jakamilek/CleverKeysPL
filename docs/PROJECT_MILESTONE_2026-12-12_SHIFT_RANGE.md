# Shift w polu czatu — 2026-12-12

CleverKeysPL, trial/polish-keyboard-controls, baza 7066c793aa4af94c3c39d9213af08bffbf069394. [CI #224](https://github.com/jakamilek/CleverKeysPL/actions/runs/49007522029) zakończyło się sukcesem dla bazy.

Użytkownik potwierdził działanie Shift w WhatsApp i brak działania w czacie ChatGPT. Opóźniona widoczność zaznaczenia jest hipotezą. W KeyEventHandler.kt od API 34 zastępujemy pierwszą literę przez replaceText po sprawdzeniu pozycji kursora i kontekstu. Zachowujemy odtworzenie kursora i starszą ścieżkę dla API poniżej 34.

W ShiftWordCapitalizationTest.kt dodano przypadki łódź ↔ Łódź w trzech pozycjach oraz odmowę edycji. Sprawdzono git diff --check. Testy JVM i APK arm64-v8a oczekują na CI tego commitu. Brak nowej sumy kontrolnej. Sprawdzić na telefonie w obu polach dwukrotny Shift po ustawieniu kursora, a także zwykły Shift po spacji. Jeśli problem pozostaje, sprawdzić raportowanie pozycji kursora.
