# Polskie warianty na pasku, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza e7a139c2dc34fad6f56af10c71e37e77e01a75df. [CI #225](https://github.com/jakamilek/CleverKeysPL/actions/runs/49010533121) zielone. Użytkownik potwierdził działanie Shift po tej zmianie.

Sprawdzono PolishHybrid, GeometricEngineAdapter, SwipeSurfaceVariants, WordPredictor, SuggestionBar i ścieżki publikacji w SuggestionHandler. W PolishSuggestionOrder po wyczerpaniu dotychczasowych źródeł i tylko przy braku alternatywy sprawdzamy zmiany dwóch lub trzech liter. Limit 32 dodatkowych kroków. Obowiązuje potwierdzenie słownikowe bez adaptacji i kontrola wyłączeń. Gdy na pasku istnieją obie wielkości liter, preferujemy zgodną z wpisem. Przy stukaniu SuggestionHandler bierze język załadowanego słownika, awaryjnie konfigurację. Zmiana wspólna dla polskich podpowiedzi. Bez zmian dekoderów, wag, danych, autokorekty i wyboru słowa do wstawienia. Równoważność klawiszy nie oznacza wspólnego lematu.

## Próba lokalna

Kotlin 2.1.20 na JVM, rzeczywiste PolishSuggestionOrder z bazy i z poprawką, foldPolish ze SwipeSurfaceVariants, zastępczy Predictor oparty na zbiorze małych liter z [CKDT v13](PROJECT_MILESTONE_2026-12-12_SWIPE_V13.md) z profilu 0. SHA-256 dictionary.bin 9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1. Bez wyłączeń, adaptacji i metadanych. Grupowanie unikalnych zapisów lowercase według foldPolish, grupy co najmniej dwuelementowe, kotwica literowa długości 2–48. Wejście to kolejno każdy taki zapis, test1 i test2 z punktacją 100, 80 i 60, committed=true. Mierzono obecność innego członka grupy na drugim miejscu. Wynik 24 114 → 24 632 na 24 644 próby. Bez zmian pierwszego miejsca ani utraty dwóch pozostałych pozycji. 12 braków. Ze/że działało w obu wersjach w izolacji. Brak dowodu na przyczynę sporadycznego problemu w edytorze. Wynik nie mierzy jakości gestów ani odmiany w kontekście.

git diff --check bez błędów. Rozszerzono SwipeAutocapCommitTest i EditorPredictionRegressionTest. Nowe CI i APK arm64-v8a wraz z sumą oczekują na sprawdzenie. Na telefonie porównać stukanie i Polish Hybrid po zmianie języka, ze/że, pisze/piszę, praca/pracą, drze/drżę i zgodność pierwszej pozycji po korekcie. Nie powtarzać benchmarku dekodera z tej okazji.

## Korekta po CI #226, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD przed korektą 70fa451d2b92e5d9b5ef2894b92b1d2a58453b9b. [CI #226](https://github.com/jakamilek/CleverKeysPL/actions/runs/49016533837) zakończone błędem w SwipeAutocapCommitTest, wiersze 310 i 327. Po wyłączeniu HerBERT i po przekroczeniu czasu preferencja identycznej kapitalizacji przesuwała Maliną przed maliną. PolishSuggestionOrder ponownie zachowuje pierwszy wariant według kolejności źródłowej. Zastępuje to opisaną wyżej preferencję wielkości liter. Testów CI nie zmieniono.

Lokalna próba Kotlin/JVM z zastępczym słownikiem odtworzyła błąd przed zmianą i potwierdziła po niej kolejność Malina, maliną, mamoną, malina, Maliną oraz zachowanie punktacji. Sprawdzono także ze/że, pisze/piszę, praca/pracą, drze/drżę i złe/źle. git diff --check bez błędów. Następnie sprawdzić nowe CI, APK i sumę po kompilacji oraz pasek na telefonie.

## Odbiór 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD aplikacji 1f50e115118e2cbd95df588618892c516eec81cb. [CI #227](https://github.com/jakamilek/CleverKeysPL/actions/runs/49018516968) zakończone sukcesem. Sprawdzono wynik i log kompilacji. Artefakt apk-debug (16636411407), SHA-256 archiwum ZIP 2c0531c2c46d3fcbbece037623f89f79508050ff84e2e22b585203167446f661. Suma samego APK niepotwierdzona.

Użytkownik zgłosił „Jest ok”. Korekta paska przyjęta ogólnie. Brak osobnych wyników dla poszczególnych par. Następny proponowany krok to ocena doboru form w kontekście przy zachowaniu tego punktu odniesienia.
