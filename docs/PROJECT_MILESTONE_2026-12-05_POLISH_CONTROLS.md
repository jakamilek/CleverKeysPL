# 5 grudnia 2026 — polski dolny rząd i odstępy

CleverKeysPL, gałąź trial/polish-keyboard-controls. Baza trial/herbert-live-v1 0af4690db227cb1ae2d3d5e3ae757a8ae78de2e6. HEAD implementacji 3ed651f4281eb0a5874e8f0747a6cf674c4b9f1e. Zmiany odstępów w a8578986f36aeb6923441a00366ed6e343c63753. Drzewa obu commitów na GitHub są identyczne z lokalną wersją łatki.

Użytkownik potwierdził poprawne działanie importu practical v13 w zaakceptowanym APK v11 na Nubii. [Raport producenta](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/README.md). Pakiet pozostaje bez zmian.

Sprawdzone pliki obejmują res/xml/bottom_row.xml, res/xml/bottom_row_pl.xml, LayoutModifier.kt, KeyboardData.kt, Pointers.kt, SubkeyPopoverState.kt, Keyboard2View.kt, KeyEventHandler.kt i SuggestionHandler.kt. Kontrola XML potwierdziła pięć klawiszy, ich szerokości, przypisania alternatywne i zgodność standardowej spacji. Dodano przypadki regresji przytrzymania i zaktualizowano oczekiwania testów interpunkcji. Gradle wrapper nie pobrał dystrybucji. Brak wyniku kompilacji, JVM, CI, APK oraz testu nowego kodu na urządzeniu.

Do sprawdzenia na urządzeniu: rozpoznana nazwa zapisanego układu Polski2, symbole w używanym motywie, pięć stuknięć oraz przytrzymań, dostępność systemowego dyktowania, gest kursora spacji i Backspace w SimpleX. Sprawdzić A/ą przy szybkim pisaniu, swipe między literami, interpunkcję po dwóch słowach w wyszukiwaniu oraz w edytorach ograniczających dopuszczalne znaki. Kolejno push, sprawdzenie CI, build próbny i odbiór telefonu.

## Kolejne sprawdzenie CI

PR #5, HEAD 47ef77bb0b69bd12a8a52a087152eb4ca17cbee3. W runie 47512706666 przeszły Security Scan, Code Quality Checks i zestaw SwipeAutocapCommitTest. Zestaw SuggestionTapPartialReplaceTest zgłosił cztery błędy. Dwa ujawniły rzeczywistą regresję przy uzupełnianiu adresu https://exa, dwa dotyczyły starych oczekiwań odstępów w wyszukiwaniu i po wyborze wariantu w polu hasła. APK nie został udostępniony.

Poprawka w SmartAutoSpace.kt i SuggestionHandler.kt rozpoznaje schemat URL w tekście przed kursorem. Uzupełnianie adresu zachowuje jego ciągłość, a zwykłe zapytanie w pasku adresu nadal otrzymuje odstępy. SuggestionTapPartialReplaceTest obejmuje oba zastosowania. Do sprawdzenia pozostają wynik kolejnego CI i zachowanie na urządzeniu.

## Kolejna próba na Nubii, 5 grudnia 2026

Gałąź trial/polish-keyboard-controls, PR #5. Poprzedni HEAD 18ebac8425676a6f1f1b9a22fb5f4c38a9674d83. HEAD zmian aplikacji 58dace70c7d3e2fcfd10e175490199acd4c6c4e9.

W build.gradle ograniczono APK tej gałęzi w CI dla PR do arm64-v8a. Pointers i Keyboard2View otwierają aktywne akcje klawisza 123 w jednym rzędzie i przekazują ostatnią próbkę krótkiego gestu do ImprovedSwipeGestureRecognizer. KeyEventHandler i SuggestionHandler obsługują granicę słowa po dodaniu do słownika oraz cofnięcie korekty przy niepełnych odpowiedziach edytora. Dodano przypadki regresji w EditorSpacingIntegrationTest, PointersSubkeyPopoverTest, SwipeNonLatinSwipeTypingTest i LearningFunnelBookkeepingTest.

Kontrola git diff --check przeszła. Lokalny Gradle nie mógł pobrać dystrybucji 8.10.2. Przy sporządzaniu tego wpisu brak wyniku CI, nowego APK i jego sumy kontrolnej. Sprawdzić najnowszy run PR #5, a następnie na telefonie wykonać gest p → o, osobne stuknięcie p, przytrzymanie 123 przy lewej krawędzi oraz wpisanie nieznanego wyrazu, spację, natychmiastowy Backspace, dodanie przywróconego słowa i wpisanie litery a. Porównać w aplikacji, w której wystąpił problem, i w drugim edytorze.

## CI #200, 5 grudnia 2026

PR #5, trial/polish-keyboard-controls, testowany HEAD 1a5c8c0b9671cf324c0af48075a073aefd839868. W runie 47573140621 kompilacja, Security Scan i Code Quality Checks przeszły. Dwa z 2932 testów JVM zakończyły się błędem. ConfigSnapshotRatchetTest wykrył odczyt zmiennej konfiguracji przy oderwaniu palca, a ReleasePackagingDriftTest odczytał listę ABI próby jako listę wydania. Publikacja APK została pominięta, więc brak artefaktu i sumy kontrolnej. Poprawka przenosi wybór trybu do konfiguracji zapamiętanej przy dotknięciu klawisza (Keyboard2View, Pointers, Config, ConfigSnapshot, ConfigSnapshotFixture). W build.gradle wydanie czerpie ABI z mapy kodów wersji, próba wybiera arm64-v8a, a ReleasePackagingDriftTest sprawdza oba warianty. Kolejny krok to sprawdzenie CI, a po uzyskaniu APK test telefonu opisany powyżej.

## CI #201, 5 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD 1ac0e95c3df72ea730f6c5a78eec0db957409659. Run 47574004447 przeszedł kompilację i wszystkie 2932 testy czystej JVM. W LearningFunnelBookkeepingTest 1 z 61 testów zakończył się wyjątkiem Stub! z android.jar przy odczycie kursora po zapisaniu autokorekty. Publikację APK pominięto, brak artefaktu i sumy kontrolnej. SuggestionHandler obsługuje wyjątek przy odczycie pozycji zarówno przed korektą, jak i po niej. Dodano regresję dla niedostępnej pozycji po zapisie. Kolejny krok to weryfikacja nowego CI i test telefonu po publikacji APK.

## Zgłoszenie z pola czatu, 5 grudnia 2026

Na APK z CI #202 (CleverKeysPL, trial/polish-keyboard-controls, HEAD f00a9112e74fbf596332bbf024556cef4846c5e6) użytkownik potwierdził nieskuteczne cofnięcie korekty „ggfdd” → „grze”. W SuggestionHandler poprawiono ustalanie pozycji po korekcie, jeśli tekst przed kursorem i raportowana pozycja przy wpisaniu spacji aktualizują się w różnym czasie. W KeyEventHandler na Androidzie 14+ przywrócenie używa replaceText na sprawdzonym zakresie. LearningFunnelBookkeepingTest obejmuje przykład użytkownika i wywołanie tej ścieżki na symulowanym API 35. Kontrola git diff --check przeszła. Nowy APK, suma kontrolna i wynik testu fizycznego wymagają sprawdzenia po CI.

## CI #203, 5 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, HEAD f46b8ec9c8dc20c23008b1083dd1edfba89efb2c, run 47577385199. Kompilacja aplikacji zakończona powodzeniem. Kompilator testów nie rozpoznał bezpośredniego odwołania do sun.misc.Unsafe w LearningFunnelBookkeepingTest. Zestaw JVM nie ruszył, publikację APK pominięto, brak sumy APK. Test ustawia teraz symulowane API 35 przez refleksję, zgodnie ze sposobem użytym w MonetDynamicColorGateTest. Sprawdzić kolejny przebieg, potem „ggfdd” → „grze” → Backspace w polu czatu na Nubii.
