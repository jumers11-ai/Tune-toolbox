# VAG ANYTHING TOOL

**Edytor map, diagnostyka, programator i edytor EEPROM-u sterowników Bosch EDC15/EDC16 na Androida.**
Interfejs po polsku, motyw AMOLED.

Projekt powstał ze **złożenia pięciu źródeł** w jedną aplikację — co dokładnie skąd pochodzi, opisuje
[NOTICE.md](NOTICE.md) i tabela [Co skąd przyszło](#co-skąd-przyszło) niżej.

---

## ⚠ Przeczytaj, zanim cokolwiek podłączysz

* **Zapis do sterownika może go zniszczyć.** Przerwany zapis zostawia EDC15 bez działającego programu. Telefon
  jest gorszym gospodarzem dla takiej operacji niż laptop: może paść bateria, wtyk USB-OTG potrafi się obluzować,
  a Android bywa skłonny ubić aplikację w tle. Aplikacja trzyma usługę pierwszoplanową, blokadę uśpienia i nie
  pozwala wygasić ekranu w trakcie zapisu, ale to nie uratuje Cię przed wypadniętą wtyczką.
* Trzymaj **prostownik na aucie** i nie dopuść do utraty zasilania silnika, zapłonu ani telefonu podczas zapisu.
* **Zawsze najpierw odczytaj i zachowaj oryginalny wsad oraz zrzut EEPROM-u.**
* **Po każdej edycji wsadu popraw sumy kontrolne** (ekran *Wsad* → *Popraw*).
* **Nic z tego nie było sprawdzone na prawdziwym aucie** poza tym, co wyraźnie zaznaczono w tabeli
  [Na czym to sprawdzono](#na-czym-to-sprawdzono). Pierwszy odczyt potraktuj jak eksperyment, na sterowniku,
  który możesz stracić.
* **Multimapa dokłada do oprogramowania sterownika procedurę, której producent tam nie umieścił.** Była
  sprawdzona na stanowisku na jednej wersji oprogramowania; na innej sterownik może nie wstać. Rób to na
  sterowniku, który możesz stracić.
* Zmiany emisyjne (wyłączenie recyrkulacji spalin, wyłączanie kodów usterek) sprawiają, że auto **przestaje
  spełniać warunki dopuszczenia do ruchu**. Cofanie przebiegu przed sprzedażą auta jest w Polsce przestępstwem
  (art. 306a Kodeksu karnego). Odpowiedzialność jest Twoja.

---

## Budowanie APK

W repozytorium **nie ma skompilowanych plików**: zbudowanie aplikacji na Androida wymaga SDK Google'a. Robi to
za Ciebie GitHub Actions przy pierwszym wypchnięciu:

1. Wypchnij repozytorium na GitHuba.
2. Zakładka **Actions** → przebieg **Build APK** → artefakt `VAG-ANYTHING-TOOL-debug-apk`.
3. Tag `v*` dodatkowo doczepia APK do wydania.

Lokalnie, jeśli masz SDK Androida:

```bash
./gradlew :app:assembleDebug
```

Testy rdzenia nie są uruchamiane w CI (buduje się tam samo APK). Nie potrzebują SDK ani frameworku
testowego — idą samodzielnym kompilatorem Kotlina:

```bash
KOTLINC=/ścieżka/do/kotlinc tools/run-selftests.sh
```

---

## Co aplikacja potrafi

### Praca na wsadzie (offline, bez auta)

| Funkcja | Opis |
| --- | --- |
| Edytor map | Siatka z mapą ciepła, wykres 3D, edycja komórek i osi, cofanie, porównanie z oryginałem |
| Wyszukiwarka map EDC16 | Znajdowanie tablic w pliku, gdy nie ma definicji |
| Definicje map | Dołączone definicje sterowników z OpenTune, import plików **XDF** (TunerPro), własna lista tekstowa |
| Sumy kontrolne | **EDC15P**, **EDC16 na MPC56x**, **ME7** — sprawdzenie z rozbiciem na bloki i poprawianie |
| Strojenie (Stage) | Nastawienia Stage 1/2/3, „Zmierzone”, „Maksimum”, „Dymny”, własne — z modelem powietrza i λ |
| Przełączniki | Ogranicznik obrotów (SVRL), immobilizer we wsadzie, kontrola sum przy starcie |
| Geometria turbiny | Głęboki bieg jałowy, trzepotanie geometrii (N75) |
| Masa powietrza | Skalowanie map masy powietrza i osi, wyrównywanie banków kodu |
| Kody usterek we wsadzie | Znajdowanie i wyłączanie rekordów usterek, z oznaczeniem pewności trafienia |
| **Multimapa** | Przełącznik 2–3 zestawów map w sterowniku: trzy profile wyzwalania, zapamiętywanie wyboru w EEPROM-ie, wskazanie obrotomierzem, kopiowanie banków, usuwanie bramki VIN z cudzego wsadu |
| Pieczętowanie wsadu | Drugi silnik sum EDC15P, odczytujący układ bloków z samego pliku — potrzebny przez multimapę |
| Łatki | Szybka diagnostyka (grupa 96), poprawka gorącego startu, ukryte mapy |
| Edytor hex | Podgląd i edycja pojedynczych bajtów |

### Pamięć EEPROM sterownika

Immobilizer, przebieg, kod logowania (PIN), VIN i numer immobilizera z 512-bajtowego zrzutu kości 24C04.
Każda wartość leży w dwóch kopiach — aplikacja zapisuje zawsze obie.

Zrzut można wczytać z dysku albo **odczytać wprost ze sterownika** (ekran *Sterownik* → *Odczytaj EEPROM…*),
tą samą drogą co odczyt wsadu: program ładowany do RAM-u sterownika, po surowym K-line. Zmiany można
**zapisać z powrotem do sterownika** (*Sterownik* → *Zapisz EEPROM…*).

**O sumach kontrolnych EEPROM-u.** Nad polami, które ten edytor zmienia, **sumy kontrolnej nie ma** — widać to
na plikach odniesienia narzędzia źródłowego: zmiana immobilizera i zmiana przebiegu dają pliki różniące się
wyłącznie bajtami tych pól. Spójności pilnują dwie inne rzeczy i obie są obsłużone: każda wartość leży w
**dwóch kopiach**, które sterownik porównuje (aplikacja zapisuje zawsze obie i pokazuje, czy w odczytanym
zrzucie są zgodne), a **rekordy immobilizera sprawdza i poprawia samo oprogramowanie sterownika** po starcie.
Aplikacja podaje też CRC-32 i SHA-256 samego pliku — nie są częścią formatu, służą do odróżnienia dwóch
zrzutów i do potwierdzenia zapisu.

Co robi zapis do sterownika, po kolei: odczytuje EEPROM i **porównuje numer immobilizera oraz VIN** z
edytowanym zrzutem (niezgodność = nic nie zostaje wysłane), pobiera **kopię sprzed zapisu**, wysyła
**wyłącznie zmienione bajty** (liczniki i dane adaptacyjne zostają nietknięte), po czym odczytuje EEPROM
jeszcze raz **w tej samej sesji, przed restartem** i porównuje bajt w bajt pod zapisanymi adresami. Odczyt
kontrolny jest przed restartem dlatego, że po restarcie sterownik sam poprawia rekordy immobilizera i wynik
mógłby się legalnie różnić.

### Rozmowa ze sterownikiem

| Ścieżka | Czego dotyczy |
| --- | --- |
| **K-line** (KW1281, KWP2000) | EDC15 i wczesne EDC16: dane na żywo, pamięć błędów, adaptacje, testy wykonawcze, próba zapisu do RAM-u |
| **OBD-II** (ELM327) | Znormalizowane parametry i kody — każde auto z gniazdem OBD-II |
| **UDS na CAN-ie** (ELM327) | Nowsze sterowniki: identyfikacja, numer części, kody usterek ze statusem, dane bieżące |
| **Programator EDC15** | Odczyt i zapis wsadu, tryb awaryjny, kontrola napięcia i postępu |

### Opisy kodów usterek

Trzy źródła, **nie mieszane ze sobą**, bo różnią się wiarygodnością — i aplikacja zawsze pisze, z którego
korzysta:

1. **Lista wczytana przez użytkownika** — z jego diagnostyki, dla jego marki. Wygrywa zawsze.
2. **Opisy z normy wpisane w aplikację** (SAE J2012 / ISO 15031-6), po polsku — zakres znormalizowany.
3. **Dołączona baza 11 140 opisów** z OpenTune. Dla kodów producenta (P1…) pochodzi ze zbiorczej tablicy wielu
   marek, więc **może dotyczyć innego auta** — takie opisy są pokazywane z zastrzeżeniem.

Gdy opisu nie ma, aplikacja pisze dlaczego, zamiast zostawiać puste miejsce.

---

## Co skąd przyszło

| Źródło | Licencja | Co z niego weszło |
| --- | --- | --- |
| **Kajvas** (VAG Anything Tool / port VAGEDCSuite+) | GPL-3.0 | Podstawa aplikacji: rdzeń w Kotlinie, parser i sumy EDC15P, edytor map, K-line (KW1281/KWP2000), programator EDC15 i ME7, adaptacje, testy wykonawcze, interfejsy USB/Bluetooth/Wi-Fi, OBD-II |
| **Kazik-tune** (OpenTune) | GPL-3.0-or-later | Baza 11 140 kodów usterek, definicje sterowników (`ecudefs`), katalog 5 133 numerów części, sumy **EDC16 (MPC56x)** i **ME7**, import **XDF**, warstwa **UDS** |
| **ECU tuner** (Vagmulti) | MIT | Nastawienia **Stage 1/2/3** z modelem powietrza i λ, tabela 71 silników, ogranicznik obrotów, immobilizer we wsadzie, kontrola sum przy starcie, N75 (głęboki bieg jałowy, trzepotanie), skalowanie masy powietrza i osi, wyrównywanie banków, wyłączanie kodów usterek we wsadzie, **multimapa** wraz z silnikiem pieczętowania wsadu |
| **Bosch EDC15 EEPROM Tool** | GPL-3.0 | Cały edytor **EEPROM-u**: immobilizer, przebieg, kod logowania, VIN, numer immobilizera |
| **Nexum Studio** | — | Tylko **szablon definicji XDF** (`assets/templates/`). To repozytorium zawiera wyłącznie wydanie binarne i README — kodu źródłowego tam nie ma, więc nic więcej nie dało się stąd wziąć |

Całość jest na **GPL-3.0-or-later**, bo trzy z tych źródeł są na GPL-3 i ta licencja przechodzi na całość.
Części na MIT zachowują swoje noty — zobacz [NOTICE.md](NOTICE.md).

### Czego świadomie **nie** przeniesiono

* **Silnik lokalizujący mapy z ECU tuner** (reguły `loc` i katalog 289 kB) — duży, osobny podsystem; aplikacja
  ma własną wyszukiwarkę map i import definicji.
* **Wyłączenie recyrkulacji spalin i przeskalowanie czujnika MAP** — w źródle są to edycje konkretnych map,
  które w tej aplikacji robi się wprost w edytorze; nie dokładano dla nich osobnego przycisku.
* **Operacje wsadowe na wielu plikach i eksport ZIP** — sensowne na komputerze, nie na telefonie.
* Z **Nexum Studio** — wszystko poza szablonem definicji, bo repozytorium nie zawiera kodu.

---

## Na czym to sprawdzono

| Obszar | Stan |
| --- | --- |
| Edytor EEPROM-u | **Odtwarza wyniki oryginalnego narzędzia bajt w bajt** na jego przykładowych zrzutach: włączenie i wyłączenie immobilizera oraz zmiana przebiegu dają dokładnie te same pliki |
| Sumy EDC15P | Przeniesione z działającego kodu, sprawdzane na prawdziwych wsadach w projekcie źródłowym |
| Sumy EDC16 (MPC56x), ME7 | Algorytm odtworzony i sprawdzony na prawdziwych zrzutach w OpenTune; tutaj port potwierdzony testami na wsadach budowanych w pamięci |
| Import XDF | Sprawdzony na szablonie definicji z Nexum Studio (obie konwencje numeracji kategorii, wszystkie warianty flag bajtów) |
| Stage 1 i narzędzia strojeniowe | **Poziom kalibracji — bez hamowni i bez jazdy.** Model powietrza i λ liczy to, co opisuje algorytm źródłowy |
| Wyłączanie kodów we wsadzie | Układ rekordu sprawdzony w źródle wobec plików z wyłączonymi kodami dla trzech wersji oprogramowania |
| Multimapa — sam port | **Porównany z oryginałem bajt w bajt:** te same sumy kontrolne, ten sam adres procedury i skoku, a cały wsad po instalacji ma tę samą sumę SHA-256 co wynik oryginalnego kodu uruchomionego na tym samym pliku |
| Multimapa — działanie w aucie | **Nie sprawdzone.** W projekcie źródłowym: stanowisko, **jedna** wersja oprogramowania (1037366500); strukturalnie przechodzi na 39 z 40 przebadanych numerów części. Ten port nie był uruchomiony na żadnym sterowniku |
| K-line, programator EDC15, ME7 | Wierny port, **nie sprawdzony na prawdziwym sterowniku** — tylko na symulowanych sterownikach w testach rdzenia |
| UDS na CAN-ie | **Nie sprawdzony na prawdziwym aucie.** Robi wyłącznie odczyt; jedyne polecenie, które coś zmienia, to kasowanie kodów |
| Strojenie na żywo (mapy w RAM-ie) | **Nie istnieje.** Brakuje łatki przekierowującej odczyt mapy na bufor w RAM-ie — sam zapis do RAM-u mapy nie zmieni |

Rdzeń jest czystym Kotlinem bez zależności i ma własne testy (`core/src/selftest`): **32 zestawy, około
399 tysięcy sprawdzeń**, uruchamiane poleceniem wyżej. Testy nowych części tego połączenia
(`MergeSelfTest`, `TuningSelfTest`, `MultimapSelfTest`) to 508 sprawdzeń — w tym to, że każda operacja, która czegoś **nie
rozpoznaje**, nie zapisuje do pliku ani jednego bajtu.

---

## Motyw

Czysta czerń (`#000000`) na całej powierzchni: na ekranie AMOLED czarny piksel jest zgaszony, więc nie świeci w
oczy po ciemku i nie zjada baterii przez pół godziny odczytu sterownika. Hierarchię niosą warstwy i włosowe
obrysy, nie linie i paski. Jeden kolor wiodący — bursztyn, barwa podświetlenia zegarów — a cyjan jest
zarezerwowany wyłącznie dla danych na żywo. Liczby zawsze krojem o stałej szerokości, żeby wartość nie drgała
przy zmianie. Wariant jasny zostaje dla pracy w pełnym słońcu.

## Licencja

GNU General Public License v3 lub nowsza — plik [LICENSE](LICENSE). Pochodzenie poszczególnych części i
wymagane noty: [NOTICE.md](NOTICE.md).
