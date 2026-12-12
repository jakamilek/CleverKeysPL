# Polish Hybrid, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. HEAD przed integracją f9ab88b062ea54627cc4a95a5f46a405c1e5415f. CI #221 w toku podczas kontroli. [Porównanie pełnego CKDT v13](PROJECT_MILESTONE_2026-12-12_SWIPE_V13.md). Ten commit to próba integracji bez zmiany domyślnych ustawień, gałęzi main i słownika.

## Realizacja

SwipeTypingSection, SwipeEngineRouter i Pointers obsługują polish_hybrid jako osobny wybór przez ścieżkę geometric, w tym końcowy punkt krótkiego gestu. Stare hybrid nie aktywuje próby. GeometricEngineAdapter uruchamia PolishHybrid dla PL z 26 literami a–z. Podczas inicjalizacji, niedostępności modelu, zajętości lub przekroczenia dodatkowych 20 ms oczekiwania pozostaje wynik geometric. Pierwsze ustawienie czasu jest próbne. Odpowiedź OpenSwipe nie ma niezależnego dostępu do edytora. Oba wyniki korzystają z kontroli aktualności geometric. Telematria źródła nadal grupuje ten tryb z geometric.

ArrayBackedDictionary, CkdtDictionaryReader i GeometricUserWordMerge przenoszą polskie wagi po filtracji i dodaniu osobistych wpisów. Nowy indeks na zmianę wersji. Osobny wątek jest właścicielem sesji JNI. Dane gestów nie są zapisywane. PolishHybridRank stosuje 3/2/1, remisy według pierwszej pozycji na połączonych listach, z zachowaniem dalszych słów. Nie zastosowano specjalnej zmiany wag krótkich gestów, bo długości słowa nie znamy przed rozpoznaniem.

## Źródła i próby

- build.gradle, src/main/cpp/CMakeLists.txt, hybrid.cpp i oryginalne pliki swipe_net, swipe_layout, swipe_beam z [OpenSwipe](https://github.com/itsdestin/openswipe/tree/bd385eae89a2b427675e03920ebf2bf9e5597de2/engine). MIT. W src/main/assets/openswipe dołączono wymagane licencje i NOTICE.
- [YouCoded swipe-model.bin](https://huggingface.co/youcoded/swipe-typing), 2115260 bajtów, SHA-256 941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110. Model lokalny. Models trained and released by Destin Moss via youcoded.ai, 2026.
- Linux x86_64, Kotlin 2.1.20, JDK 21 z -Xcheck:jni, g++ 14, oryginalny v13. Dwa lokalne przebiegi na pierwszych 500 śladach próby A. Zgodność uporządkowanych trójek z wcześniejszym odtworzeniem 500/500 dla OpenSwipe i 500/500 dla geometric. Połączenie top3 487/500. Dodatkowe kontrole złych wag modelu, zamknięcia, usunięcia i dodania wpisu oraz remisów. Rozszerzono SwipeEngineRouterTest. git diff --check bez błędów. Kompilator GCC jak w próbie A ostrzegł o memcmp w zewnętrznym sortowaniu. Android i APK niezweryfikowane podczas zapisu. Sprawdzić nowy CI i SHA artefaktu.

## Telefon

Włączyć Polish Hybrid w wyborze silnika swipe na profilu 0 z v13. Sprawdzić pierwsze gesty i kolejne po rozgrzaniu, po, ze/że, pisze/piszę, praca/pracą, długie słowa, obroty ekranu, zmianę edytora podczas gestu, tryb prywatny, wyłączenie i dodanie słowa, powrót do geometric. Zmierzyć rzeczywistą aktywność OpenSwipe, czas i pamięć na Nubii przed zmianą ustawień domyślnych.
