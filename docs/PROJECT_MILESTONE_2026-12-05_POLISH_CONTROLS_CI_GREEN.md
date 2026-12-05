# Polski2 — APK do testów na telefonie, 5 grudnia 2026

Repozytorium jakamilek/CleverKeysPL, gałąź trial/polish-keyboard-controls, HEAD 26ad94463c10dbed6cbacd9f280cd711e1cffd41, Draft PR #5. Ten raport uzupełnia PROJECT_MILESTONE_2026-12-05_POLISH_CONTROLS.md.

[CI 47544146529](https://github.com/jakamilek/CleverKeysPL/actions/runs/47544146529) zakończyło się sukcesem dla Code Quality Checks, Build and Test, Security Scan i APK Size Analysis. Weryfikacja obejmowała listę artefaktów, wpis ZIP dla ARM64, podpis APK, debug.keystore oraz konfigurację Gradle względem bazy v11 (0b94e323).

Artefakt apk-debug, ID 15942079790, SHA-256 ZIP 029879eddad95455557de5137ee80020e8457ab2b53b71e79e6c992db231f71c. CleverKeys-v2.0.0-arm64-v8a.apk, 35878115 bajtów, SHA-256 8ca7c838d48224de41702f6349ab02d5bc433aca4d73f0db13fabdcd31bcd570. apksigner verify potwierdził certyfikat 99bf7cfc401e8ba02a62e33df2cca93fec41419d5402d02b43fa6772e0ac2c1e, zgodny z kluczem debug w źródłach v11. Wariant debug obu wersji ma identyfikator tribixbite.cleverkeys.debug według konfiguracji kompilacji.

Użytkownik wcześniej zaakceptował v13 na telefonie w APK v11. Następny etap: aktualizacja bez odinstalowania, sprawdzenie aktywnego pakietu i układu Polski2, dolnego rzędu, A/ą, swipe, odstępów w wyszukiwaniu oraz uzupełniania URL. Odbiór nowego APK na telefonie pozostaje otwarty. Brak decyzji o scaleniu lub wydaniu.
