# Cyfry po przytrzymaniu w górnym rzędzie, 10 grudnia 2026

CleverKeysPL, trial/polish-keyboard-controls, PR #5. Bazowy HEAD e471112c42b77ad81f090202438762a7fe5be86c.

LayoutModifier oznacza klawisze literowe pierwszego rzędu liter w polskim układzie. KeyboardData zachowuje to oznaczenie, a Pointers ustawia początkowe zaznaczenie na dostępnej cyfrze. SubkeyPopoverSlots rozpoznaje cyfrę po wpisywanej wartości. Pozostałe rzędy i klawisze bez dostępnej cyfry zachowują dotychczasowe preferencje. Kolejność wyświetlania i ruch palca bez zmian.

Dodano przypadek regresyjny w PointersSubkeyPopoverTest. Nie wykonano testu na telefonie. Wynik CI i sumę archiwum APK trzeba sprawdzić w uruchomieniu dla tego commitu. Na Nubii przytrzymać E po wielokrotnym wyborze Ę i sprawdzić wpisanie 3 bez ruchu palca. Następnie sprawdzić ręczny wybór Ę oraz zapamiętany wariant na dolnym rzędzie liter.
