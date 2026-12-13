# Pierwszy gest i ładowanie CKDT, 13 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza 7bf71b613d583e725765bb2b2a1e66e24bebd211. [CI #232](https://github.com/jakamilek/CleverKeysPL/actions/runs/49027153030) i [CI #233](https://github.com/jakamilek/CleverKeysPL/actions/runs/49027588219) zakończyły się sukcesem. Obowiązuje [odbiór odmiany](PROJECT_MILESTONE_2026-12-12_POLISH_CASE_TRIAL.md).

Sprawdzono prewarm w CleverKeysService, InputCoordinator i GeometricEngineAdapter, przygotowanie PolishHybrid i mapowania w ContractionOverlay oraz UserJoinerPreference. Zamiast sortować obiekty czytnik CkdtDictionaryReader zlicza rangi od 0 do 255 i w drugim przebiegu umieszcza zapisy w kolejności pliku wewnątrz każdej rangi. Odczyt geometric pomija pośrednie Entry. Wspólny czytnik dotyczy również pozostałych języków. DisplayOrdinals odkłada tworzenie odwrotnej mapy w PL do pierwszego zapytania. Własne słowo z łącznikiem lub apostrofem może wymagać jej już przy inicjalizacji. Zachowano pozostałe języki z wcześniejszym budowaniem mapy. Bez zmiany rankingu, modelu, wag, mechanizmu anulowania i progu 20 ms.

## Testy lokalne

OpenJDK 21, Kotlin 2.1.20 na Linux x86_64. Użyto dictionary.bin z profilu 0, SHA-256 9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1. Z katalogu głównego uruchomić bash scripts/pl_swipe_bench/cold_reader.sh /tmp/kot /path/to/dictionary.bin z zależnościami kompilatora jak w README benchmarku i z historią zawierającą bazowy SHA. Skrypt porównuje każdy wyraz, rangę, przeliczenie wagi PL i zawartość odwrotnej mapy dla v13 oraz siedmiu wbudowanych słowników. Zgodność pełna. Dwa testy ColdDictionaryTest przeszły na JUnit 4.13.2, w tym 256 rang, remisy, obcięty plik i zmiany osobiste.

Mediany po 10 świeżych JVM na wariant, kolejność ABBA × 5, sterta 64–192 MiB, dane wejściowe już w pamięci. Próba bez osobistych wpisów wymagających mapy. Baza buduje mapę od razu. Pomiar kończy się pierwszym dekodowaniem geometric dla syntetycznego gestu „praca”. We wszystkich 20 próbach identyczne 10 wyników i punktacja, 205 081 słów możliwych do odwzorowania.

| Mierzony zakres | Baza | Po zmianie |
|---|---:|---:|
| Czytnik CKDT | 197,20 ms | 67,81 ms |
| Czytnik i przygotowanie mapy | 286,67 ms | 73,67 ms |
| Bajty alokowane przez wątek do tego miejsca | 87,64 MiB | 18,02 MiB |
| Od czytnika przez rozgrzanie geometric do pierwszego wyniku | 881,41 ms | 605,60 ms |

To suma alokacji, bez pomiaru szczytu pamięci telefonu. Poza zakresem są Android, widok klawiatury, sprawdzanie SHA, JNI i OpenSwipe. Brak dowodu usunięcia wszystkich przycięć. Sprawdzić nowy CI i artefakt arm64-v8a po kompilacji. Na Nubii porównać pierwszy gest po zimnym uruchomieniu, szybkie przełączanie edytorów, ponowne otwarcie i odmianę po przyimkach. Pakiet v13 pozostaje zainstalowany.

## Rejestracja testów po CI #234, 13 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD cfad54b28b863105f46ce2c685122143be193ff3. [Pierwsza próba](https://github.com/jakamilek/CleverKeysPL/actions/runs/49084163384/attempts/1) nie pobrała czterech AAR. [Druga próba](https://github.com/jakamilek/CleverKeysPL/actions/runs/49084163384/attempts/2) skompilowała aplikację. Wśród 2941 testów JVM jeden błąd w TestRunnerListDriftTest. Dodano ColdDictionaryTest do pureTestClasses w build.gradle. Lokalna kontrola według wzorców z TestRunnerListDriftTest wykryła 357 klas, w tym 255 pure i 102 mock. Brak pominiętych i nieaktualnych klas oraz części wspólnej list. git diff --check bez błędów. Bez zmian runtime. Sprawdzić nowy CI i artefakt po zakończeniu.
