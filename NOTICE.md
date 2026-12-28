# Pochodzenie kodu i licencje

Ta aplikacja jest rozpowszechniana na licencji **GNU General Public License v3** (plik `LICENSE`).
Wybór tej licencji nie jest przypadkowy: część kodu pochodzi z projektu na GPL-3 i ta licencja
przechodzi na całość.

## Co skąd pochodzi

| Część | Źródło | Licencja |
| --- | --- | --- |
| Protokół KW1281, bloki identyfikacji i pamięci błędów, adaptacje, ścieżka wsadu EDC15 i EDC16, adaptacje EDC16 po KWP2000 | [kw1281test](https://github.com/gmenounos/kw1281test), Greg Menounos | MIT |
| Ścieżka wsadu Bosch ME7 po KWP2000 — sesje, przesyłanie, sekwencja zamykająca, układy sektorów pamięci | [NefMoto Open Source ME7 ECU Flasher](https://github.com/NefMoto/NefMotoOpenSource), Nefarious Motorsports Inc | GPL-3 |
| Edytor map, wykrywanie map i sum kontrolnych EDC15P, łatki, kalkulatory | VAGEDCSuitePlus (kod źródłowy dostarczony przez użytkownika) | — |
| Kroje pisma Barlow, Saira Semi Condensed i JetBrains Mono | Google Fonts / JetBrains | SIL Open Font License 1.1 |
| Baza 11 140 opisów kodów usterek, definicje sterowników (`ecudefs`), katalog numerów części, sumy kontrolne **EDC16 (MPC56x)** i **ME7**, import **XDF**, warstwa **UDS** | [OpenTune](https://github.com/ebjerk01/opentune) (w wariancie „Kazik Tune”) | GPL-3.0-or-later |
| Nastawienia **Stage 1/2/3** wraz z modelem masy powietrza i λ, tabela 71 silników, ogranicznik obrotów (SVRL), immobilizer we wsadzie, kontrola sum kontrolnych przy starcie, narzędzia N75, skalowanie masy powietrza i osi, wyrównywanie banków kodu, wyłączanie rekordów kodów usterek we wsadzie, **multimapa** (bloki kodu, punkt zaczepienia, kopiowanie banków, bramka VIN) wraz z silnikiem pieczętowania wsadu | **ECU tuner** / Vagmulti (kod źródłowy dostarczony przez użytkownika) | MIT |
| Cały edytor **pamięci EEPROM** (immobilizer, przebieg, kod logowania, VIN, numer immobilizera) | [Bosch EDC15 EEPROM Tool](https://github.com/muki01/Bosch_EDC15_EEPROM_Tool), muki01 | GPL-3.0 |
| Szablon definicji XDF (`app/src/main/assets/templates/custom-definition-template.xdf`) | [Nexum Studio](https://github.com/tehfalcon-vw/Nexum-Studio) | plik przykładowy z repozytorium wydania; kodu źródłowego ten projekt nie publikuje |

Teksty licencji krojów pisma są w `app/src/main/assets/licenses/`.

## Wymagane noty

Części wywodzące się z **kw1281test** zachowują notę licencji MIT:

```
MIT License
Copyright © 2021 Greg Menounos

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

Części wywodzące się z **NefMoto Open Source** zachowują notę:

```
Nefarious Motorsports ME7 ECU Flasher
Copyright (C) 2017  Nefarious Motorsports Inc

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.
```

## Zmiany wobec oryginałów

GPL-3 wymaga oznaczenia istotnych zmian. Kod nie jest kopią: został przepisany z C# na Kotlin, z
innym podziałem na klasy i innym interfejsem użytkownika (Android zamiast Windows). Zachowana jest
kolejność i treść ramek protokołu — to one muszą się zgadzać, bo rozmawiają ze sterownikiem w aucie.
Pliki wywodzące się z któregoś ze źródeł mają to napisane w komentarzu na początku.

## Testy wyjść (elementów wykonawczych)

Nazwy wyjść testowych (`OutputTestNames.kt`) i przebieg bloku 04 wywodzą się z projektu kw1281test (licencja MIT),
przetłumaczone na polski. Żadnego kodu ani danych z innych, nieopisanych tu bibliotek nie użyto.

## Noty źródeł dołączonych przy połączeniu projektów

### OpenTune — GPL-3.0-or-later

Z tego projektu pochodzą: tablica kodów usterek (`core/src/main/resources/dtc/dtc.tsv`), definicje sterowników
(`core/src/main/resources/ecudefs/`), katalog pojazdów (`core/src/main/resources/catalog/vehicles.tsv`, złożony
tam z [opendbc](https://github.com/commaai/opendbc) comma.ai na licencji MIT oraz wpisów dopisanych ręcznie),
a także algorytmy sum kontrolnych EDC16 (MPC56x) i ME7, czytnik definicji XDF i warstwa UDS — przeniesione do
Kotlina w plikach `core/src/main/kotlin/tunetoolbox/{checksum,ecudef,xdf,uds}/`.

Algorytm sum ME7 odtworzono w OpenTune na podstawie otwartego **ME7Sum** (360trev i nyet, licencja BSD);
nota z tamtego źródła zostaje zachowana:

```
ME7Sum  Copyright (c) 360trev and nyet.  BSD licence.
```

### ECU tuner (Vagmulti) — MIT

Z tego projektu pochodzą narzędzia strojeniowe w `core/src/main/kotlin/tunetoolbox/tuning/`, multimapa wraz z
silnikiem pieczętowania wsadu w `core/src/main/kotlin/tunetoolbox/multimap/` oraz tabele
`core/src/main/resources/tuning/engines.tsv` i `dtc_master.tsv`.

Bloki kodu multimapy (`MultimapStubs.kt`) to **skompilowane procedury dla rdzenia C167**, przeniesione bajt w
bajt z `web/mm_core.js`. Nie są tłumaczone ani przebudowywane: to kod, który wykona sterownik.

```
MIT License

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

### Bosch EDC15 EEPROM Tool — GPL-3.0

Z tego projektu pochodzi `core/src/main/kotlin/tunetoolbox/eeprom/Edc15Eeprom.kt` — port pliku
`src/Edc15EepromTool/Core/Edc15Eeprom.cs`: te same przesunięcia pól, ta sama obsługa par kopii i te same
kontrole. Przykładowe zrzuty EEPROM-u z tamtego repozytorium **nie są** tu dołączone (zawierają numer VIN
konkretnego auta); port sprawdzono na nich jednorazowo, a testy w repozytorium używają zrzutów budowanych w
pamięci.

### Nexum Studio

Repozytorium publiczne tego projektu zawiera wyłącznie wydanie binarne, README i pliki przykładowe — kodu
źródłowego nie publikuje. Dołączony jest stąd **wyłącznie szablon definicji XDF**, jako punkt wyjścia do
pisania własnych definicji i jako plik testowy czytnika XDF.
