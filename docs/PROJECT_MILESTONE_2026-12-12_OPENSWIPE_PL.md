# OpenSwipe i polskie gesty, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. HEAD przed próbą 25d78af819258c3ef651c080c1de8b53034afe7b, CI #218 zakończony sukcesem. Nowa próba poza Androidem, bez zmian APK, ustawień i słownika. Wynik CI nowego commitu do sprawdzenia po publikacji.

## Źródła i decyzja

[OpenSwipe](https://github.com/itsdestin/openswipe/tree/bd385eae89a2b427675e03920ebf2bf9e5597de2) z włączonym PR #35 obsługuje pl_PL. W packaging/assets.lock.json widać osobne zasoby językowe i jeden wspólny swipe-model.bin. [Karta wag](https://huggingface.co/youcoded/swipe-typing) wymienia EN, ES, FR, DE. Brak dowodu treningu na PL. Sprawdzone pliki engine/src/swipe_{layout,net,beam}.cpp oraz scripts/swipe/{train,prep_data,swipelib,synth_swipes}.py. MIT dla tych plików i wag. Przy ewentualnej redystrybucji zachować informacje autorów i licencję danych FUTO zgodnie z kartą. Nie dołączono obcych wag ani danych.

Generator i przygotowanie treningu używają Layout.fold, który pomija ł na QWERTY. C++ przekształca ł w l. W skrypcie próby stosujemy lokalną podklasę i niezależnie porównujemy klawisze z tabelą PL oraz C++. Przed treningiem zapewnić ten sam mechanizm w generowaniu i przygotowaniu etykiet. train.py zawiera trening PyTorch i eksport SKNN, brak gotowego importu wag do dostrajania w tym skrypcie. SKNN nie pasuje bezpośrednio do interfejsu ONNX CleverKeys. Do kolejnego pomiaru wystarczy osobny proces C++.

## Odtworzenie

Potrzebne klony OpenSwipe z powyższym commitem i [pakietu](https://github.com/jakamilek/CleverKeys-langpack-pl/tree/a954a18a0ce8456a55ecc3d2caeaf6e909630909) oraz plik [swipe-model.bin](https://huggingface.co/youcoded/swipe-typing/resolve/main/swipe-model.bin), 2115260 bajtów, SHA-256 941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110. Skrypt sprawdza sumy wag i approved.json. NumPy 2.3.5, g++ 14, seed 20261212.

```sh
python scripts/openswipe_pl_probe.py ../osw ../lp /tmp/osw-hf.bin
```

Dwa poprawne przebiegi dały identyczne liczniki. Wstępną próbę bez lex.finish() odrzucono i dodano kontrolę liczby wpisów. GCC ostrzegał o zakresie memcmp w sortowaniu wektorów w zewnętrznym swipe_beam.cpp. Bez błędu kompilacji.

- 1087 dodatków v13, 57 różnych sekwencji przed poprawką, po niej zgodność 1087/1087. Dodatkowe 10 kontroli liter i par dotyczy tylko przygotowania wejścia.
- Jeden gest na słowo, QWERTY OpenSwipe, równe wagi, bez kontekstu i korekty geometrycznej. Sieć i dekoder CTC dały 1052/1087 top1 i 1077/1087 top3. Puste wyniki dla sald, wadzić, wadził. Pozostałe poza top3 to czosnkowych, grzybobrania, podskoczyło, przemycała, schnięcia, ulatniał, zawiadamiają.
- Mały zamknięty słownik i generator z projektu treningowego ułatwiają zadanie. Wynik nie mierzy jakości na telefonie. Nie trenować na tym teście. Kolejny krok to porównanie geometric, CTC CleverKeys i OpenSwipe na tych samych niezależnych gestach Polski2 z pełnym v13, pomiar top1/top3, pustych odpowiedzi i opóźnień. Zachować geometric jako punkt odniesienia.
