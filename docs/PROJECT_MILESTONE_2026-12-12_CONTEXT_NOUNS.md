# Odmiana w Polish Hybrid, 12 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. HEAD przed próbą 366cb666b8e25fb0b2c5ca856e8c41a39276670a, wyłącznie dokumentacja od [zielonego CI #227](https://github.com/jakamilek/CleverKeysPL/actions/runs/49018516968) z 1f50e115118e2cbd95df588618892c516eec81cb. [v13](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/README.md) na audit/practical-candidates-v11. Plik dictionary.bin z profilu 0, SHA-256 9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1. Run 38778105546 nie zwrócił artefaktów. Brak oryginalnego language-intelligence.json do pomiaru pokrycia. Nie odbudowywano pakietu.

Sprawdzono LanguageIntelligence, SwipeSurfaceVariants, SuggestionHandler, PolishSuggestionOrder, WordPredictor, ContextModel, SwipeContextRescorer oraz PolishHybrid. Wspólny lemat i część mowy mogą połączyć formy, ale same nie identyfikują wymaganego przypadku. Aplikacja używa danych lokalnych za zgodą, po sprawdzeniu pola i dostępności modelu. Ranking kontekstowy działa przed rozwinięciem wariantów. Dodatkowe propozycje z końcowego paska nie biorą w nim udziału.

## Metoda i odtworzenie

Zewnętrzne źródło do badań offline [UD Polish-PDB r2.17](https://github.com/UniversalDependencies/UD_Polish-PDB/tree/4a551ce2889daf07dae6027df0dd44670552ce87), Alina Wróblewska, IPI PAN, CC BY-NC-SA 4.0. Nie dołączono korpusu ani wyprowadzonych tabel do aplikacji. Kontrole SHA-256 zbiorów w context_probe.py. Po compile.sh zgodnie z [instrukcją](../scripts/pl_swipe_bench/README.md) użyć osobnych nowych katalogów wynikowych.

```bash
B=scripts/pl_swipe_bench
bash "$B/pdb.sh" /tmp/kot /tmp/pdb-test /tmp/ud /path/to/dictionary.bin test
bash "$B/pdb.sh" /tmp/kot /tmp/pdb-dev /tmp/ud /path/to/dictionary.bin dev
```

Generator wybiera wystąpienia rzeczowników z poprzednim słowem w zdaniu i znanym zapisem w CKDT, małymi literami, 2–20 liter i minimum dwa różne klawisze. Pomija złożone tokeny CoNLL-U. Jeden sztuczny ślad na wystąpienie, odchylenie 12 lub 21 px. Poprzednie słowo prawidłowe. Geometric i OpenSwipe widzą tylko ślad. ContextReplay.kt uruchamia produkcyjny PolishHybridRank na trójkach obu silników i SwipeContextRescorer. Pomiar po połączeniu, przed autokorektą i paskiem. Oba silniki zawsze dostępne, bez limitu czasu z telefonu.

- Pary symulują historię wyłącznie na train, co najmniej 2 wystąpienia i 1% udziału, próg awansu na pierwsze miejsce 5%. Bez trójek, wygasania i limitów magazynu telefonu.
- Przypadek to eksperyment na analizach rzeczownikowych z train. Co najmniej 20 obserwacji po poprzednim słowie, dominujący przypadek co najmniej 70%. Zamiana tylko wewnątrz top 3 przy jednym wspólnym lemacie rzeczownikowym, braku pasującego przypadku u lidera i wyniku alternatywy przynajmniej połowy lidera. Zachowano wieloznaczność przypadków. Brak analizy innych części mowy w tej próbie.
- Razem stosuje najpierw pary, potem przypadek. Etykieta docelowa służy wyłącznie do oceny po dekodowaniu. Bez HerBERT. Te same progi dla obu zbiorów.

## Wyniki

| Zbiór | Metoda | Top 1 | Top 3 | Naprawione / utracone top 1 |
|---|---|---:|---:|---:|
| test 7188 | baza | 6107 | 7074 | 0 / 0 |
| test | pary | 6121 | 7077 | 15 / 1 |
| test | przypadek | 6130 | 7074 | 24 / 1 |
| test | razem | 6144 | 7077 | 39 / 2 |
| dev 7457 | baza | 6324 | 7328 | 0 / 0 |
| dev | pary | 6334 | 7330 | 10 / 0 |
| dev | przypadek | 6346 | 7328 | 23 / 1 |
| dev | razem | 6356 | 7330 | 33 / 1 |

Top 1 12431 → 12500, top 3 14402 → 14407 na 14645. Zmiana przypadku tylko przestawia trójkę. Po „do” i „w” próg dominacji przypadku został osiągnięty, po „się” i „dobrą” algorytm wstrzymuje się. Jeden poprzednik nie wystarcza do uogólnienia na „zajmuję się pracą”. Weryfikacja lokalna JVM i C++ zakończona, test powtarzalności generatora A i wejść test zgodny bajtowo. Brak nowego APK z eksperymentem.

Bez wdrożenia. Sprawdzić dostępność analiz przypadków w faktycznym sidecarze v13 z profilu 0 i licencję źródeł przed decyzją. Następnie ocenić na rzeczywistych gestach i lokalnych statystykach bez eksportowania historii pisania. Nie interpretować wyników jako poprawy na telefonie.
