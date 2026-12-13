# CTC dla polskiego, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Baza f5b7a82d30bfae831d63e9f78ce1a1b151044277 (CI #216 sukces). HEAD implementacji 1aaf0b7c13c85afb0ea4a98da904f449f46c2b5b. Drzewo porównane z GitHub, git diff --check bez błędów.

CtcAzProjection obsługuje ł → l. CtcImportedPackSupport zmienia identyfikator pomiaru na az2, aby CtcInstalledPacks ponownie ocenił już zainstalowane pakiety bez zmiany progów. CtcScriptProjection, UserJoinerPreference i CtcEngineAdapter zachowują polskie warianty obok wyniku dekodera. PredictionResult, InputCoordinator, SuggestionHandler i PolishSuggestionOrder przekazują je na pasek po zatwierdzeniu słowa w polskim trybie jednojęzycznym. Maksymalnie dwa warianty obok słowa, pierwszeństwo ma dotychczasowe porządkowanie końcówek. Bez zmian wag, treningu, domyślnego silnika i HerBERT.

[Zatwierdzone dodatki v13](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/source/approved-practical-v13/approved.json). Osobna kontrola Python dla surfaceKey, małe litery, NFD bez znaków łączących U+0300–036F, pełne dopasowanie [a-z]+. Przed zamianą ł na l 1030/1087, po niej 1087/1087. To wycinek, bez pełnego CKDT i bez pomiaru top3. Pakiet referencyjny cleverkeys-pl-practical-v13.zip, SHA-256 według raportu 30a1a296e0478d6ac89af59bbb28410c18d462e39815611e692db85c6238634a.

CtcScriptProjectionTest rozszerzony o alfabet, kwalifikację syntetycznego pakietu, cache i kolizje. Lokalny Gradle nie pobrał dystrybucji. [CI #217](https://github.com/jakamilek/CleverKeysPL/actions/runs/48980256766) w toku przy zapisie, APK i suma jeszcze niezweryfikowane.

Dalej sprawdzić wynik CI, pełny pomiar v13 oraz faktyczne użycie CTC bez powrotu do geometric na Nubii Polski2. Porównać te same gesty pod względem top1, top3 i opóźnień. Sprawdzić łódź, ze/że, pisze/piszę, praca/pracą, sadza/sądzą i szybkie po. Odbiór telefonu pozostaje otwarty.
