# Porównanie trzech dekoderów poza Androidem

Uruchamiaj z katalogu głównego CleverKeysPL. Potrzebne są Python 3.12, wordfreq 3.1.1 tylko do próby zastępczej, JDK 21, g++ 14 i klon [OpenSwipe](https://github.com/itsdestin/openswipe/tree/bd385eae89a2b427675e03920ebf2bf9e5597de2). W katalogu K umieść JAR-y Maven Central dla kotlin-compiler-embeddable, kotlin-stdlib, kotlin-daemon-embeddable, kotlin-script-runtime i kotlin-reflect 2.1.20, kotlinx-coroutines-core-jvm 1.8.0, trove4j 1.0.20200330, annotations 13.0 i onnxruntime 1.21.1. Wagi [YouCoded](https://huggingface.co/youcoded/swipe-typing/resolve/main/swipe-model.bin) pobierz osobno.

```bash
B=scripts/pl_swipe_bench
K=/tmp/kot
D=/tmp/proxy
bash "$B/compile.sh" "$K" ../osw
python "$B/generate.py" "$D" proxy
bash "$B/replay.sh" "$K" "$D" /tmp/osw-hf.bin
python "$B/report.py" "$D"
```

Dla faktycznego v13 użyj nowego D. Zastąp polecenie generatora przez poniższe i ponownie uruchom replay.sh i report.py.

```bash
python "$B/generate.py" "$D" /path/to/cleverkeys-pl-practical-v13.zip "$K"
```

Generator sprawdza SHA-256 pakietu i używa produkcyjnego czytnika CKDT. Tryb proxy bierze 205550 najczęstszych zapisów długości 2–20 z alfabetu a–z i polskich znaków, wagę oblicza jako zaokrąglone 32 × Zipf w zakresie 1–255. Geometric otrzymuje kolejność wpisów, oba dekodery neuronowe także wagi. W żadnym trybie generator nie zapisuje danych do klawiatury.

Ziarno 20261212. Słowa kontrolne i losowe krótkie do 250 pozycji, dopełnienie do 1250 z pierwszych 5000 kwalifikujących się słów, 750 z następnych 45000 i 500 z reszty. Każde słowo ma cztery próby. Środki klawiszy QWERTY w prostokącie 1000 × 400 px. Odchylenie standardowe niezależnego błędu celu 4, 12, 21 lub 30 px, wspólnego przesunięcia 40% tej wartości. Odcinki liniowe, dwa wygładzenia, próbki co 12 ms. Brak danych z telefonu. Każdy silnik widzi tylko identyfikator i ślad. Raport sprawdza identyfikatory oraz pisownię. folded3 pomija jedynie różnice polskich znaków. Czas obejmuje dekodowanie poza UI przy równoległym uruchomieniu procesów. Statystyka word_SE_pp opisuje zmienność różnic między wylosowanymi słowami, nie niepewność jakości na telefonie.

## Druga próba

Do próby kontrolnej generator wyklucza wszystkie słowa o tym samym zapisie po usunięciu polskich znaków co pierwsze 2500 słów. Ziarno 20261213. Generator pozostaje ten sam. Dla v13 zastąp proxy ścieżką ZIP i katalogiem K jak wyżej.

```bash
V=/tmp/holdout
python "$B/generate.py" "$V" proxy --holdout "$D"
bash "$B/replay.sh" "$K" "$V" /tmp/osw-hf.bin
python "$B/report.py" "$V" geo open
```

W próbie kontrolnej wystarczą wyniki geo i open. Raport przyznaje pierwszej propozycji 3 punkty, drugiej 2 i trzeciej 1, sumuje punkty identycznych zapisów i zachowuje kolejność pierwszego wystąpienia przy remisie (najpierw lista pierwszego silnika). Wynik liczy wyłącznie na trzech wybranych słowach. Żadna prawidłowa etykieta nie uczestniczy w wyborze.

## Oryginalny plik z zainstalowanego v13

Zamiast ZIP można podać sam dictionary.bin. Skrypt akceptuje tylko plik o sumie zgodnej z [zatwierdzonym raportem](https://github.com/jakamilek/CleverKeys-langpack-pl/blob/a954a18a0ce8456a55ecc3d2caeaf6e909630909/docs/practical-v13/reviewed-build-report.json). Odczytuje wpisy i rangi bez instalacji i bez metadanych. Do obu prób użyj nowych katalogów.

```bash
D=/tmp/v13-A
V=/tmp/v13-B
python "$B/generate.py" "$D" /path/to/dictionary.bin "$K"
python "$B/generate.py" "$V" /path/to/dictionary.bin "$K" --holdout "$D"
for dataset in "$D" "$V"; do
  bash "$B/replay.sh" "$K" "$dataset" /tmp/osw-hf.bin
  python "$B/report.py" "$dataset"
done
```

W raporcie gains i losses porównują obecność dokładnej pisowni w pierwszej trójce po połączeniu list z wynikiem geometric. Testowane słowa są małymi literami, mają od 2 do 20 liter i co najmniej dwa różne klawisze bazowe. Pozostałe wpisy nadal konkurują w słowniku. Porównanie uwzględnia wielkość liter.
