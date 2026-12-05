# 5 grudnia 2026 — polski dolny rząd i odstępy

CleverKeysPL, gałąź trial/polish-keyboard-controls. Baza trial/herbert-live-v1 0af4690db227cb1ae2d3d5e3ae757a8ae78de2e6. HEAD implementacji 3ed651f4281eb0a5874e8f0747a6cf674c4b9f1e. Zmiany odstępów w a8578986f36aeb6923441a00366ed6e343c63753. Drzewa obu commitów na GitHub są identyczne z lokalną wersją łatki.

Użytkownik potwierdził poprawne działanie importu practical v13 w zaakceptowanym APK v11 na Nubii. [Raport producenta](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/README.md). Pakiet pozostaje bez zmian.

Sprawdzone pliki obejmują res/xml/bottom_row.xml, res/xml/bottom_row_pl.xml, LayoutModifier.kt, KeyboardData.kt, Pointers.kt, SubkeyPopoverState.kt, Keyboard2View.kt, KeyEventHandler.kt i SuggestionHandler.kt. Kontrola XML potwierdziła pięć klawiszy, ich szerokości, przypisania alternatywne i zgodność standardowej spacji. Dodano przypadki regresji przytrzymania i zaktualizowano oczekiwania testów interpunkcji. Gradle wrapper nie pobrał dystrybucji. Brak wyniku kompilacji, JVM, CI, APK oraz testu nowego kodu na urządzeniu.

Do sprawdzenia na urządzeniu: rozpoznana nazwa zapisanego układu Polski2, symbole w używanym motywie, pięć stuknięć oraz przytrzymań, dostępność systemowego dyktowania, gest kursora spacji i Backspace w SimpleX. Sprawdzić A/ą przy szybkim pisaniu, swipe między literami, interpunkcję po dwóch słowach w wyszukiwaniu oraz w edytorach ograniczających dopuszczalne znaki. Kolejno push, sprawdzenie CI, build próbny i odbiór telefonu.
