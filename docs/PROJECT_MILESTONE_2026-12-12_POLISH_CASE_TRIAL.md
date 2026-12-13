# Odmiana po przyimkach, próba z 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza b893f4f65222710bf02598615820f14c3cacf8d5, CI #230 nadal w toku przy kontroli. [Próba pokrycia](PROJECT_MILESTONE_2026-12-12_V13_CASES.md), [decyzja o selekcji form](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-evidence-v2.md). Nie uzupełniamy automatycznie pełnych paradygmatów. CKDT v13, wagi i metadane bez zmian.

## Realizacja

Config, SettingsDefaults, SettingsActivity, SettingsPersistence i SwipeTypingSection udostępniają domyślnie wyłączony przełącznik „Odmiana po przyimkach (eksperymentalna)” w Polish Hybrid. GeometricEngineAdapter w tle sprawdza SHA-256 oryginalnego CKDT i indeksu. PolishCaseIndex wyszukuje po dokładnej pisowni w bazie przed zmianami użytkownika. Nie używa pozycji po scaleniu lub filtrowaniu. PredictionResult i InputCoordinator przekazują funkcję wyboru tylko po połączeniu obu silników. SuggestionHandler może przesunąć drugie albo trzecie słowo razem z punktacją, jeśli należą do tej samej grupy co lider, wynik to minimum połowa wyniku lidera, lider nie pasuje do żadnego dopuszczalnego przypadku, a alternatywa pasuje.

Kontekst pochodzi z maksymalnie 48 jednostek UTF-16 przed kursorem w dozwolonych polach tekstowych. Bez zapisu historii przez tę funkcję. Pomijamy m.in. tryb prywatny sygnalizowany klawiaturze, hasła, Shift, autokapitalizację, HerBERT i awans lidera przez lokalne uczenie. Wyłączony przełącznik nie wymaga ładowania indeksu. Zwykły geometric i nieudane połączenie z OpenSwipe pozostają bez tej reguły.

## Dane i odtworzenie

Morfeusz2 1.99.15, pl.sgjp.sgjp-2026.06.01, oryginalne warunki dystrybucji w src/main/assets/pl_cases/LICENSE.txt. Bez danych UD w APK. Pomijamy klucze z wieloma lematami rzeczownikowymi lub innym odczytaniem małoliterowym i grupy z tylko jednym zapisem. Przyimki zachowują sumę dopuszczalnych przypadków. 11 425 grup, 54 522 zapisy rzeczownikowe i 107 przyimków. cases.bin 327 774 bajty, SHA-256 873877188b7cfe3303e2cbff4198bd7a7ea8775ca1ddaca763777dd2cb6a9a4b. Rekord zawiera pozycję w bazowym CKDT po stabilnym sortowaniu czytnika (3 bajty), grupę (2) i maskę (1), little endian. Grupa zero oznacza przyimek.

Po [przygotowaniu dwóch prób PDB](PROJECT_MILESTONE_2026-12-12_CONTEXT_NOUNS.md) użyć świeżego katalogu dla kontroli pozostałych części mowy.

```bash
B=scripts/pl_swipe_bench
python "$B/build_case_index.py" /tmp/pdb-test/lex.tsv /tmp/cases
cmp /tmp/cases/cases.bin src/main/assets/pl_cases/cases.bin
bash "$B/check_cases.sh" /tmp/kot /path/to/dictionary.bin /tmp/pdb-test /tmp/pdb-dev /tmp/ud /tmp/pdb-other
```

## Weryfikacja

Lokalny CaseReplay.kt, JDK 21, Kotlin 2.1.20. Użyto rzeczywistych wyników dekoderów na sztucznych śladach, bez nauki par, z poprawnym poprzednim słowem. Sprawdzono niepoprawne sumy, zmianę po do/w/przez, interpunkcję, ochronę wielkiej litery, niezgodne długości oraz niski wynik alternatywy.

| Próba | N | Zmiany | Trafiony po zmianie | Utrata trafienia |
|---|---:|---:|---:|---:|
| Rzeczowniki test | 7188 | 47 | 44 | 0 |
| Rzeczowniki dev | 7457 | 54 | 53 | 0 |
| Inne części mowy test | 11333 | 3 | 1 | 1 |

W ostatniej próbie jeden pusty wynik pominięto. Zestaw top 3 na tym etapie pozostaje ten sam. Są to próby rozwojowe, bez końcowej autokorekty i bez oceny na telefonie. git diff --check poprawne. Dodano test integracyjny SwipeAutocapCommitTest. Wynik nowego CI, APK arm64-v8a i jego suma do sprawdzenia. Na telefonie porównać włączone i wyłączone po rozgrzaniu, po przyimkach, przy szybkiej zmianie pola i słownika, w trybie prywatnym oraz sprawdzić opóźnienie. Nie włączać domyślnie.

## Kontrola #231, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, 27ccff35d88da1a2aac10f1bf581fe07b6f82aa2. [CI #231](https://github.com/jakamilek/CleverKeysPL/actions/runs/49024386460) przeszło testy JVM i integracyjne. Lint zgłosił dwa błędy. Log wskazuje MissingTranslation w res/values/polish_cases.xml. SHA-256 archiwum apk-debug 401028a5b513b264486e7eddc35c1f6af7515f6c4dab736467deb00ce4bcc307. Użytkownik testuje, pierwsza ocena pozytywna. Uzupełniono tytuł i opis w pozostałych 20 lokalizacjach. Sprawdzono składnię XML i obecność obu kluczy w 22 zestawach z domyślnym, git diff --check. Bez zmian mechanizmu. Sprawdzić nowy CI.

W indeksie potwierdzono pary praca/pracą, szkoła/szkołą, mama/mamą oraz maski przyimków przed, pod, z. Na rozgrzanym Polish Hybrid porównać te same gesty po tych samych prefiksach przy opcji wyłączonej i włączonej, bez HerBERT i bez zmiany kolejności przez pary słów. Sprawdzić także neutralny prefiks, zgodność pierwszej podpowiedzi i zmianę na alternatywę. Brak różnicy przy poprawnym pierwszym wyniku bazowym nie rozstrzyga o aktywności funkcji.

## Odbiór na telefonie, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD e6304753cf25a7f9dd42e26fa68eb7747ed87999. Po przekazaniu scenariuszy użytkownik potwierdził poprawne działanie testowanej wersji („Wszystko jest dobrze”). Odbiór funkcjonalny pozytywny. Nie zebrano osobnych pomiarów opóźnienia ani liczby interwencji reguły. Pozostawiono opcję domyślnie wyłączoną i v13 bez zmian.

[CI #232](https://github.com/jakamilek/CleverKeysPL/actions/runs/49027153030) po poprawce tłumaczeń w toku podczas zapisu. Kontrola jakości i skan bezpieczeństwa zakończone sukcesem. Sprawdzić wynik lint i artefakt po zakończeniu. Następny proponowany pomiar dotyczy czasu pierwszego gestu Polish Hybrid.
