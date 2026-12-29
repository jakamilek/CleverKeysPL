# CleverKeysPL v6.2 — trzy dodatkowe silniki

[Poprzednie porównanie](V62.md) · [Przebieg i logi](https://github.com/jakamilek/CleverKeysPL/actions/runs/52581751586) · [Zapis pomiarów](v62/more-results.txt)

**Do próby automatycznej korekty na telefonie wybrałbym w pierwszej kolejności Polish RoBERTa Base v2 INT8 ze wspólną tabelą.** Przy progu 2 poprawiła 61 z 64 celowo podmienionych słów i zachowała wszystkie 64 poprawne formy. Dobrze poradziła sobie także z niepełnymi zdaniami. Zajmuje o 42,8 MB więcej niż dotychczasowy faworyt DistilRoBERTa. Ten mniejszy model pozostaje wariantem oszczędnym.

**PolBERT** zasługuje na równoległą próbę przy ostrożniejszym progu 4. Wtedy poprawił 60 z 64 słów i odtworzył 136 ze 149 zapisów korpusowych bez błędnych zmian w tych dwóch próbach. Jednak nawet przy tym progu zamieniłby nazwę miasta „Łódź” na „łódź”. Pozostawiłbym nazwy własne pod kontrolą obecnych reguł. Różnice rzędu kilku przykładów nie przesądzają o wyniku w codziennym pisaniu.

## Dwa modele wybierające między podanymi formami

W komórkach podano liczbę napraw / liczbę błędnych zmian poprawnej formy. Przy braku dostatecznej przewagi model pozostawia wpisaną wersję. Tak jak w [v6.2](V62.md) algorytm dostaje miejsce oraz obie pisownie. To pomiar jakości wyboru, bez samodzielnego wykrywania błędu. Wspólny próg liczbowy nie gwarantuje identycznej pewności różnych modeli.

| Wariant ze wspólną tabelą INT8 | MB | Próg | Pełne zdania (64) | Bez prawej strony (64) | ze/że bez przecinka (16) | UD Polish-LFG (149) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| DistilRoBERTa | 83,0 | 2 | 59/0 | 40/1 | 15/0 | 141/1 |
| ModernBERT | 150,2 | 2 | 59/0 | 30/1 | 16/0 | 141/0 |
| PolBERT | 133,6 | 2 | 62/1 | 46/1 | 16/0 | 146/1 |
| Polish RoBERTa Base v2 | 125,8 | 2 | 61/0 | 46/0 | 16/0 | 140/0 |
| DistilRoBERTa | 83,0 | 4 | 53/0 | 19/0 | 10/0 | 123/0 |
| ModernBERT | 150,2 | 4 | 41/0 | 14/0 | 6/0 | 100/0 |
| PolBERT | 133,6 | 4 | 60/0 | 28/0 | 13/0 | 136/0 |
| Polish RoBERTa Base v2 | 125,8 | 4 | 59/0 | 27/0 | 16/0 | 127/0 |

W zdaniu „Posadziliśmy sad za domem” PolBERT przy progu 2 proponował „sąd”. Polish RoBERTa Base v2 wstrzymała się. W pełnych zdaniach pozostałe dwa pominięcia tego drugiego modelu to „jadą” i „pączki”.

**Wpływ dalszej części zdania.** Dla 16 pozycji „ze/że” po usunięciu przecinków, z samym lewym kontekstem i progiem 2 PolBERT uzyskał 9/0, a Polish RoBERTa Base v2 7/0. Po przywróceniu prawego kontekstu oba uzyskały 16/0. To porównanie dwóch skrajnych długości. Nie określa minimalnej liczby słów potrzebnej do decyzji. Żaden wynik w tej tabeli nie dotyczy wstawiania kropki.

### Dodatkowe 40 przykładów przy progu 2

| Model INT8 ze wspólną tabelą | Nazwy (8) | ze/że (16) | Znaczenie (8) | Nowe pary (8) |
| --- | ---: | ---: | ---: | ---: |
| DistilRoBERTa | brak oceny | 16/0 | 8/0 | 7/0 |
| PolBERT | 5/1 | 16/0 | 8/0 | 8/0 |
| Polish RoBERTa Base v2 | brak oceny | 16/0 | 8/0 | 7/0 |

„Brak oceny” oznacza, że wszystkie osiem par nie przeszło kontroli tokenizacji lub rozróżnialności. Tej grupy nie zaliczamy do trafień. Wersje bez przecinka mogą wymagać dodatkowej korekty interpunkcji. Punktowano wyłącznie badany wyraz.

### Wpływ kompresji

| Model | Zapis wag w MB | Pełne zdania przy progu 2 | LFG przy progu 2 | Mediana 8 / 32 / 64 słowa w ms |
| --- | ---: | ---: | ---: | --- |
| PolBERT FP32 | 529,1 | 62/1 | 145/1 | 58,81 / 75,63 / 110,87 |
| PolBERT INT8 | 179,7 | 62/1 | 145/1 | 7,62 / 12,36 / 19,12 |
| PolBERT INT8 wspólna tabela | 133,6 | 62/1 | 146/1 | 5,97 / 8,98 / 13,44 |
| Polish RoBERTa Base v2 FP32 | 498,3 | 64/0 | 145/0 | 65,91 / 72,63 / 102,13 |
| Polish RoBERTa Base v2 INT8 | 164,2 | 61/0 | 140/0 | 18,87 / 28,13 / 48,91 |
| Polish RoBERTa Base v2 INT8 wspólna tabela | 125,8 | 61/0 | 140/0 | 16,10 / 22,98 / 32,95 |

Pomiary CPU GitHub Actions obejmują jedną parę „pomoc/pomóc” po rozgrzewce. Maszyny mogą się różnić. Podane MB dotyczą stanu modelu PyTorch. Pozostają do sprawdzenia eksport, rozmiar pakietu, zużycie pamięci i rzeczywiste czasy na Nubii. Przed dystrybucją trzeba też potwierdzić warunki użycia wag, szczególnie PolBERT, którego metadane API nie zawierały pola licencji.

## Proofbird GECToR PL — samodzielne wykrywanie

[Model ONNX](https://huggingface.co/proofbird/gector-bert-pl) otrzymał całe zdania. Nie dostał indeksu błędu ani kandydatów. Oceniono pierwszy przebieg z progiem wykrycia 0,7, na pierwszym tokenie słowa. Sprawdzono tokenizację i dwie pozycje w przykładzie kontrolnym autora. Test nie wykonuje kolejnych przebiegów, odmiany na podstawie tabeli czasowników ani reguł aplikacji Proofbird. **Trafienie wskazuje pozycję proponowanej edycji. Nie potwierdza uzyskania właściwego słowa.**

- W 64 zdaniach z błędem model wskazał 26 badanych pozycji. W 7 zdaniach zaznaczył też lub wyłącznie inne miejsce. Przykładowo dla „Dwa który wpłynęły do portu” wskazał zmianę końcówki na „które”, podczas gdy oczekiwaliśmy „kutry”.
- Spośród 64 poprawnych zdań model zaproponował zmianę w jednym, ponownie „sad” na „sąd”.
- W [próbie 24 zdań](check_commas61.py) model zaproponował 2 z 14 wymaganych przecinków i żadnego zbędnego. Pozycję komendy dodania przecinka liczono na końcu wskazanego słowa. Trafienia to „Wiem, że…” i „Chciałem przyjść, ale…”. Dla porównania dotychczasowy mechanizm z [v6.1](V61.md) uzyskał 4 trafienia i 1 zbędny przecinek.
- Model FP32 ONNX zajmuje 528,8 MB. Mediana czasu jednego przebiegu wyniosła 15,25 / 35,02 / 64,16 ms dla 8 / 32 / 64 słów na CPU w CI. Nie kompresowano tego modelu.

## Odtworzenie i odczyt wyników

[Procedura CI](../../.github/workflows/pl-more62.yml) · [PolBERT i RoBERTa](v62/more/run.py) · [GECToR](v62/more/tagger.py) · [zestaw podstawowy](v62/cases.txt) · [dodatkowy](v62/challenge/extra.txt)

Rewizje [PolBERT](https://huggingface.co/dkleczek/bert-base-polish-cased-v1), [Polish RoBERTa Base v2](https://huggingface.co/sdadas/polish-roberta-base-v2) i Proofbird są zapisane w kodzie. Wiersze CK62 mają format jak w poprzednim badaniu. Wiersz GEC row zawiera grupę, numer przykładu od zera, początek badanego słowa oraz dwie listy wykrytych edycji dla wariantu z błędem i kontrolnego. Każda edycja opisuje początek tokenu, operację i prawdopodobieństwo błędu. W GEC summary po liczności grupy podano kolejno liczbę trafień w badane miejsce, zdań ze zmianami poza nim, zmian badanego słowa kontrolnego i zdań kontrolnych z dowolną zmianą. W grupach bare i extra nawet poprawna forma badanego słowa może wymagać przecinka przed nim. Wiersze GEC commas zawierają pozycje wzorcowe i surowe operacje.

Badanie nie zmienia aplikacji, pakietu językowego ani danych użytkownika. Nie dołączono wag modeli.
