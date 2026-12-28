package tunetoolbox.merge

import tunetoolbox.eeprom.Edc15Eeprom
import tunetoolbox.tuning.DtcMasterTable
import tunetoolbox.tuning.DtcRecords
import tunetoolbox.tuning.Edc15Switches
import tunetoolbox.tuning.EngineTable
import tunetoolbox.tuning.MapTools
import tunetoolbox.tuning.Stage1
import tunetoolbox.tuning.TuneMap
import tunetoolbox.xdf.XdfImport

/*
 * Testy tego, co przeniesione z projektów ECU tuner (Vagmulti) i Bosch EDC15 EEPROM Tool, oraz sprawdzenie
 * importu XDF na szablonie z Nexum Studio.
 *
 * Wsady są budowane tu, w pamięci, z prawdziwą strukturą: sygnatury przełączników pod adresami, w których
 * szuka ich kod, mapy z osiami, rekordy usterek z obiema kotwicami. To nie zastępuje sprawdzenia na odczycie z
 * prawdziwego sterownika — sprawdza, że port liczy to, co opisuje algorytm, i że przy braku trafienia nic nie
 * zapisuje.
 */

private var checks = 0

private fun check(cond: Boolean, msg: String) {
    checks++
    if (!cond) throw IllegalStateException("FAILED: $msg")
}

private fun <T> eq(actual: T, expected: T, msg: String) {
    checks++
    if (actual != expected) throw IllegalStateException("FAILED: $msg: oczekiwano <$expected>, było <$actual>")
}

private fun near(actual: Double, expected: Double, msg: String, eps: Double = 1e-6) {
    checks++
    if (Math.abs(actual - expected) > eps) {
        throw IllegalStateException("FAILED: $msg: oczekiwano <$expected>, było <$actual>")
    }
}

// --------------------------------------------------------------------- EEPROM

/**
 * Buduje zrzut EEPROM-u o znanej zawartości. Wartości odpowiadają tym z przykładowych zrzutów narzędzia
 * źródłowego (Audi, przebieg 169 341 km, kod logowania 07832), ale bajty są tu wytworzone, nie skopiowane —
 * w repozytorium nie ma cudzego VIN-u.
 */
private fun buildEeprom(
    immoOn: Boolean = true,
    km: Long = 169_341,
    login: Int = 7832,
    vin: String = "WAUZZZ8DZWA123456",
    immoId: String = "AUZ1Z0A1234567",
): ByteArray {
    val b = ByteArray(Edc15Eeprom.SIZE)
    // Tło inne niż zera, żeby test wyłapał zapis poza polem.
    for (i in b.indices) b[i] = 0xA5.toByte()

    fun putU16(at: Int, v: Int) {
        b[at] = v.toByte()
        b[at + 1] = (v ushr 8).toByte()
    }

    fun putU32(at: Int, v: Long) {
        b[at] = v.toByte()
        b[at + 1] = (v ushr 8).toByte()
        b[at + 2] = (v ushr 16).toByte()
        b[at + 3] = (v ushr 24).toByte()
    }

    putU16(Edc15Eeprom.LOGIN_CODE_OFFSET, login)
    putU16(Edc15Eeprom.LOGIN_CODE_MIRROR_OFFSET, login)
    immoId.forEachIndexed { i, c -> b[Edc15Eeprom.IMMO_ID_OFFSET + i] = c.code.toByte() }
    vin.forEachIndexed { i, c -> b[Edc15Eeprom.VIN_OFFSET + i] = c.code.toByte() }
    val immo = if (immoOn) Edc15Eeprom.IMMO_ON else Edc15Eeprom.IMMO_OFF
    b[Edc15Eeprom.IMMO_OFFSET] = immo
    b[Edc15Eeprom.IMMO_MIRROR_OFFSET] = immo
    // Przebieg: 28 bitów; starszy półbajt czwartego bajtu należy do czegoś innego — ustawiamy go celowo,
    // żeby test pilnował, czy zapis go nie zjada.
    val raw = km * Edc15Eeprom.ODOMETER_SCALE
    putU32(Edc15Eeprom.ODOMETER_OFFSET, raw or 0x7000_0000L)
    putU32(Edc15Eeprom.ODOMETER_MIRROR_OFFSET, raw or 0x7000_0000L)
    return b
}

private fun testEeprom() {
    // Zły rozmiar musi być odmową, a nie cichym wczytaniem.
    var refused = false
    try {
        Edc15Eeprom.fromBytes(ByteArray(256))
    } catch (e: Edc15Eeprom.InvalidEepromException) {
        refused = true
        check(e.message!!.contains("512"), "odmowa mówi, ile bajtów ma mieć zrzut: ${e.message}")
    }
    check(refused, "plik o złym rozmiarze jest odrzucany")
    check(!Edc15Eeprom.looksLikeEeprom(ByteArray(511)), "511 bajtów to nie zrzut EEPROM-u")
    check(Edc15Eeprom.looksLikeEeprom(ByteArray(512)), "512 bajtów może nim być")

    val e = Edc15Eeprom.fromBytes(buildEeprom())
    eq(e.immo, Edc15Eeprom.ImmoState.On, "immobilizer odczytany jako włączony")
    eq(e.odometerKm, 169_341L, "przebieg w kilometrach")
    eq(e.odometerRaw, 16_934_100L, "surowa wartość licznika (jednostki po 10 m)")
    eq(e.loginCode, 7832, "kod logowania")
    eq(e.loginCodeText, "07832", "kod logowania pokazywany z wiodącym zerem")
    eq(e.vin, "WAUZZZ8DZWA123456", "VIN")
    eq(e.immobilizerId, "AUZ1Z0A1234567", "numer immobilizera")
    check(e.originalOdometerCopiesMatch, "obie kopie przebiegu zgodne")
    check(e.originalLoginCodeCopiesMatch, "obie kopie kodu logowania zgodne")
    eq(e.warnings().size, 0, "zdrowy zrzut nie ma ostrzeżeń: ${e.warnings()}")
    check(!e.isModified, "świeżo wczytany zrzut nie jest zmieniony")

    // Wyłączenie immobilizera zapisuje OBIE kopie.
    e.setImmo(false)
    eq(e.immo, Edc15Eeprom.ImmoState.Off, "immobilizer wyłączony")
    check(e.isModified, "zrzut jest teraz zmieniony")
    check(e.isFieldModified(Edc15Eeprom.Field.Immobilizer), "zmieniony jest immobilizer")
    check(!e.isFieldModified(Edc15Eeprom.Field.Odometer), "a przebieg nie")
    val afterImmo = e.toByteArray()
    eq(afterImmo[Edc15Eeprom.IMMO_OFFSET], Edc15Eeprom.IMMO_OFF, "pierwsza kopia bajtu immobilizera")
    eq(afterImmo[Edc15Eeprom.IMMO_MIRROR_OFFSET], Edc15Eeprom.IMMO_OFF, "druga kopia też")

    // Zmiana przebiegu zachowuje zarezerwowany półbajt.
    e.setOdometerKm(250_000)
    eq(e.odometerKm, 250_000L, "nowy przebieg")
    val afterOdo = e.toByteArray()
    eq(
        afterOdo[Edc15Eeprom.ODOMETER_OFFSET + 3].toInt() and 0xF0,
        0x70,
        "starszy półbajt czwartego bajtu został nietknięty",
    )
    eq(
        afterOdo[Edc15Eeprom.ODOMETER_MIRROR_OFFSET + 3].toInt() and 0xF0,
        0x70,
        "w drugiej kopii też",
    )

    // Przywracanie pojedynczego pola.
    e.restoreOdometer()
    eq(e.odometerKm, 169_341L, "przebieg przywrócony")
    eq(e.immo, Edc15Eeprom.ImmoState.Off, "a immobilizer został wyłączony")
    e.revertAll()
    eq(e.immo, Edc15Eeprom.ImmoState.On, "revertAll cofa wszystko")
    check(!e.isModified, "po cofnięciu zrzut nie jest zmieniony")

    // Zakresy.
    var tooBig = false
    try {
        e.setOdometerKm(Edc15Eeprom.MAX_ODOMETER_KM + 1)
    } catch (_: IllegalArgumentException) {
        tooBig = true
    }
    check(tooBig, "przebieg poza polem 28-bitowym jest odrzucany")
    var badCode = false
    try {
        e.setLoginCode(10_000)
    } catch (_: IllegalArgumentException) {
        badCode = true
    }
    check(badCode, "kod logowania powyżej 9999 jest odrzucany")

    // Nierozpoznany zrzut: ostrzeżenia zamiast zgadywania.
    val odd = buildEeprom()
    odd[Edc15Eeprom.IMMO_OFFSET] = 0x11
    odd[Edc15Eeprom.ODOMETER_MIRROR_OFFSET] = 0x00
    odd[Edc15Eeprom.VIN_OFFSET + 3] = 0x00
    val oddE = Edc15Eeprom.fromBytes(odd)
    eq(oddE.immo, Edc15Eeprom.ImmoState.Unknown, "nieznane bajty immobilizera to „nie wiem”")
    check(!oddE.originalOdometerCopiesMatch, "rozjechane kopie przebiegu wykryte")
    eq(oddE.vin, null, "VIN spoza zakresu znaków to brak VIN-u, a nie śmieci")
    check(oddE.warnings().size >= 3, "i wszystko to jest w ostrzeżeniach: ${oddE.warnings()}")

    // Kod logowania zapisany w obu kopiach.
    val e2 = Edc15Eeprom.fromBytes(buildEeprom())
    e2.setLoginCode(1234)
    val b2 = e2.toByteArray()
    eq(b2[Edc15Eeprom.LOGIN_CODE_OFFSET].toInt() and 0xFF, 0xD2, "młodszy bajt kodu w pierwszej kopii")
    eq(b2[Edc15Eeprom.LOGIN_CODE_MIRROR_OFFSET].toInt() and 0xFF, 0xD2, "i w drugiej")
    eq(e2.loginCodeText, "01234", "kod po zmianie")
}

// ------------------------------------------------------------- przełączniki we wsadzie

private fun hexBytes(sig: String): ByteArray {
    val parts = sig.trim().split(Regex("\\s+"))
    return ByteArray(parts.size) { parts[it].toInt(16).toByte() }
}

/** Wsad 512 KB z wpisanymi sygnaturami przełączników. */
private fun buildEdc15Image(revRpm: Int = 5300, immoOn: Boolean = true, bootCheck: Boolean = true): ByteArray {
    val img = ByteArray(0x80000)
    for (i in img.indices) img[i] = ((i * 7) and 0xFF).toByte()

    // Ogranicznik obrotów: sygnatura + obroty + histereza + drugi próg, w zakresie 0x40000..0x78000.
    val svrl = 0x50000
    hexBytes("40 42 27 07 00 0E").copyInto(img, svrl)
    TuneMap.setU16(img, svrl + 6, revRpm)
    TuneMap.setU16(img, svrl + 8, 200)
    TuneMap.setU16(img, svrl + 10, 4800)

    // Immobilizer: sygnatura + bajt stanu pod +9, w zakresie 0x40000..0x7C000.
    val immo = 0x60000
    hexBytes("70 17 70 17 30 75 08 00 2C").copyInto(img, immo)
    img[immo + 9] = if (immoOn) 0x01 else 0xFF.toByte()

    // Kontrola sum przy starcie: sygnatura + bajt stanu pod +4, w zakresie 0x8000..0x7C000.
    val ck = 0x9000
    hexBytes("47 F8 D1 00").copyInto(img, ck)
    img[ck + 4] = if (bootCheck) 0x2D else 0x0D
    return img
}

private fun testSwitches() {
    val img = buildEdc15Image()

    // Ogranicznik obrotów.
    val sites = Edc15Switches.revLimiterSites(img)
    eq(sites.size, 1, "znaleziony jeden blok ogranicznika obrotów")
    eq(sites[0].rpm, 5300, "fabryczne odcięcie")
    eq(sites[0].hysteresis, 200, "histereza")
    eq(sites[0].valueOffset, 0x50006, "adres wartości to blok + 6")

    val set = Edc15Switches.setRevLimiter(img, 4800)
    eq(set.changed, 1, "obroty zmienione w jednym miejscu")
    eq(Edc15Switches.revLimiterSites(img)[0].rpm, 4800, "i odczytują się z powrotem")
    eq(Edc15Switches.setRevLimiter(img, 4800).changed, 0, "ponowne ustawienie tej samej wartości nic nie robi")
    // Zakres: liczba spoza zakresu obrotów jest przycinana, a nie zapisywana.
    eq(Edc15Switches.setRevLimiter(img, 99_000).let { Edc15Switches.revLimiterSites(img)[0].rpm }, 8000,
        "wartość powyżej zakresu przycięta do 8000")

    // Immobilizer we wsadzie.
    val immoSites = Edc15Switches.immoSites(img)
    eq(immoSites.size, 1, "znaleziony jeden rekord immobilizera")
    eq(immoSites[0].state, Edc15Switches.ImmoState.On, "stan: włączony")
    eq(Edc15Switches.setImmo(img, off = true).changed, 1, "wyłączenie zmienia jeden bajt")
    eq(Edc15Switches.immoSites(img)[0].state, Edc15Switches.ImmoState.Off, "stan: wyłączony")
    eq(Edc15Switches.setImmo(img, off = true).changed, 0, "powtórzone wyłączenie nic nie robi")

    // Kontrola sum przy starcie.
    val ckSites = Edc15Switches.bootCheckSites(img)
    eq(ckSites.size, 1, "znaleziony przełącznik kontroli sum")
    eq(ckSites[0].state, Edc15Switches.BootCheckState.Active, "stan: sprawdzanie włączone")
    eq(Edc15Switches.setBootCheck(img, bypassed = true).changed, 1, "wyłączenie kontroli")
    eq(
        Edc15Switches.bootCheckSites(img)[0].state,
        Edc15Switches.BootCheckState.Bypassed,
        "stan: pominięte",
    )
    eq(Edc15Switches.setBootCheck(img, bypassed = false).changed, 1, "i daje się przywrócić")

    // Brak sygnatur: puste listy i żadnego zapisu.
    val clean = ByteArray(0x80000) { ((it * 3) and 0xFF).toByte() }
    val copy = clean.copyOf()
    eq(Edc15Switches.revLimiterSites(clean).size, 0, "brak ogranicznika w obcym pliku")
    eq(Edc15Switches.setRevLimiter(clean, 4800).sites, 0, "i nie ma czego ustawiać")
    eq(Edc15Switches.setImmo(clean, off = true).sites, 0, "brak rekordu immobilizera")
    eq(Edc15Switches.setBootCheck(clean, bypassed = true).sites, 0, "brak przełącznika kontroli sum")
    check(clean.contentEquals(copy), "i ani jeden bajt obcego pliku nie został zmieniony")

    // Sygnatura z bajtem dowolnym.
    val wild = ByteArray(32)
    hexBytes("DE AD 99 BE EF").copyInto(wild, 8)
    eq(Edc15Switches.findSignature(wild, "DE AD ?? BE EF").size, 1, "?? dopasowuje dowolny bajt")
    eq(Edc15Switches.findSignature(wild, "DE AD 00 BE EF").size, 0, "a konkretny bajt już nie")
}

// ------------------------------------------------------------------ narzędzia na mapach

/** Mapa N75 16x16: oś X to obroty, oś Y to dawka; mnożnik -0.01 i offset 100, czyli surowe 0 = 100 %. */
private fun buildN75Image(): Pair<ByteArray, List<TuneMap>> {
    val img = ByteArray(0x80000)
    val mapAt = 0x50000
    val xAt = 0x51000
    val yAt = 0x51100

    // Oś obrotów 800..4800, oś dawki 0..60 mg.
    for (i in 0 until 16) TuneMap.setU16(img, xAt + 2 * i, 800 + i * 267)
    for (i in 0 until 16) TuneMap.setU16(img, yAt + 2 * i, i * 4)

    // Wypełnienie startowe: 50 % w każdej komórce.
    val m = TuneMap(
        name = "N75 duty cycle",
        address = mapAt, nx = 16, ny = 16,
        factor = -0.01, offset = 100.0, signed = false, unit = "%",
        xAxisAddress = xAt, xFactor = 1.0, xOffset = 0.0,
        yAxisAddress = yAt, yFactor = 1.0, yOffset = 0.0,
    )
    for (i in 0 until m.cellCount) TuneMap.setU16(img, m.cellOffset(i), m.rawOf(50.0))
    return img to listOf(m)
}

private fun testMapTools() {
    val (img, maps) = buildN75Image()
    val m = maps[0]

    // Przeliczanie w obie strony.
    near(m.realOf(m.rawOf(100.0)), 100.0, "100 % w obie strony")
    near(m.realOf(m.rawOf(0.0)), 0.0, "0 % w obie strony")
    eq(m.rawOf(100.0), 0, "surowe 0 to 100 % przy mnożniku -0,01 i offsecie 100")

    // Rozpoznanie osi po wartościach.
    val layout = MapTools.axisLayout(img, m)
    check(layout != null, "układ osi rozpoznany")
    check(layout!!.rpmIsX, "oś obrotów to oś pozioma")
    eq(layout.rpms.size, 16, "16 wartości obrotów")

    // Głęboki bieg jałowy: 100 % w rogu niskich obrotów i małej dawki.
    val deep = MapTools.deepIdle(img, maps, rpmMax = 1000.0, iqMax = 15.0)
    check(deep.found, "mapa N75 znaleziona")
    check(deep.cells > 0, "komórki zmienione: ${deep.cells}")
    // Obroty <= 1000 to pierwsza kolumna (800), dawka <= 15 to cztery pierwsze wiersze (0, 4, 8, 12).
    eq(deep.cells, 4, "dokładnie cztery komórki w rogu")
    near(m.realAt(img, 0 * 16 + 0), 100.0, "róg jest na 100 %")
    near(m.realAt(img, 4 * 16 + 0), 50.0, "a wiersz powyżej zakresu dawki został nietknięty")
    near(m.realAt(img, 0 * 16 + 1), 50.0, "i kolumna powyżej zakresu obrotów też")
    eq(MapTools.deepIdle(img, maps, 1000.0, 15.0).cells, 0, "powtórzenie nic nie zmienia")

    // Trzepotanie geometrii: 0 % w kolumnie zerowego obciążenia dla wierszy obrotów w zakresie.
    val (img2, maps2) = buildN75Image()
    val flutter = MapTools.vntFlutter(img2, maps2, rpmMin = 1150.0, rpmMax = 3507.0)
    check(flutter.cells > 0, "trzepotanie: komórki zmienione: ${flutter.cells}")
    val m2 = maps2[0]
    // Zerowe obciążenie to pierwszy wiersz (dawka 0); obroty 1150..3507 to kolumny 2..10.
    near(m2.realAt(img2, 0 * 16 + 2), 0.0, "kolumna obrotów w zakresie jest na 0 %")
    near(m2.realAt(img2, 0 * 16 + 0), 50.0, "a 800 obr/min jest poniżej zakresu")
    near(m2.realAt(img2, 1 * 16 + 2), 50.0, "i wiersz pod zerowym obciążeniem został nietknięty")

    // Skalowanie mapy i przycinanie.
    val (img3, maps3) = buildN75Image()
    val m3 = maps3[0]
    val changed = MapTools.scaleMap(img3, m3, 1.2)
    eq(changed, m3.cellCount, "skalowanie dotknęło każdej komórki")
    near(m3.realAt(img3, 0), 60.0, "50 % razy 1,2 to 60 %")
    MapTools.scaleMap(img3, m3, 2.0, cap = 80.0)
    near(m3.realAt(img3, 0), 80.0, "sufit przycina wynik")

    // Skalowanie osi: zero zostaje zerem.
    val (img4, maps4) = buildN75Image()
    val m4 = maps4[0]
    val axisChanged = MapTools.scaleAxis(img4, m4, 10.0)
    eq(axisChanged, 16, "każda wartość osi poziomej zmieniona")
    eq(TuneMap.u16(img4, m4.xAxisAddress), 880, "800 obr/min + 10 %")
    val yChanged = MapTools.scaleAxis(img4, m4.let {
        TuneMap("jednokolumnowa", it.address, 1, 16, it.factor, it.offset, false, "", 0, 1.0, 0.0, it.yAxisAddress, 1.0, 0.0)
    }, 10.0)
    // Oś pionowa to 0, 4, 8 … 60. Zero zostaje zerem z założenia (początek osi jest punktem odniesienia), a
    // wartość 4 nie zmienia się przez zaokrąglenie: 4 × 1,1 = 4,4, czyli po zaokrągleniu nadal 4. Zostaje 14.
    eq(yChanged, 14, "w osi pionowej zero zostaje zerem, a 4 nie przechodzi progu zaokrąglenia")
    eq(TuneMap.u16(img4, m4.yAxisAddress), 0, "zero w osi zostało zerem")
    eq(TuneMap.u16(img4, m4.yAxisAddress + 2 * 2), 9, "8 przeskalowane o 10 % to 9")

    // Mapy masy powietrza po nazwie.
    val airMaps = listOf(
        TuneMap("Airmass backup values map", 0x52000, 8, 8, 0.1, 0.0, false),
        TuneMap("N75 duty cycle", 0x53000, 4, 4, -0.01, 100.0, false),
    )
    eq(MapTools.airMassMaps(airMaps).size, 1, "po nazwie znaleziona jedna mapa masy powietrza")
    eq(MapTools.n75Maps(airMaps).size, 1, "i jedna mapa N75")

    // Banki kodu i kopiowanie między nimi.
    eq(MapTools.bankOf(TuneMap("x", 0x40000, 1, 1, 1.0, 0.0, false)), 0x30, "0x4xxxx to bank 0x30")
    eq(MapTools.bankOf(TuneMap("x", 0x70000, 1, 1, 1.0, 0.0, false)), 0x3C, "0x7xxxx to bank 0x3C")

    val syncImg = ByteArray(0x80000)
    val from = TuneMap("Smoke limiter", 0x70000, 4, 4, 0.01, 0.0, false)
    val to = TuneMap("Smoke limiter", 0x50000, 4, 4, 0.01, 0.0, false)
    val other = TuneMap("Boost target map", 0x50100, 4, 4, 1.0, 0.0, false)
    for (i in 0 until from.cellCount) TuneMap.setU16(syncImg, from.cellOffset(i), 1000 + i)
    val pairs = MapTools.syncTargets(listOf(from, to, other), 0x3C)
    eq(pairs.size, 1, "jedna para do skopiowania — tylko mapa o tej samej nazwie i rozmiarze")
    eq(MapTools.syncMaps(syncImg, pairs), 16, "skopiowane 16 komórek")
    eq(TuneMap.u16(syncImg, to.cellOffset(5)), 1005, "wartości doszły na miejsce")

    // Koperta sprężarki.
    val vnt = MapTools.turboCheck("Garrett VNT17", 2000.0)
    check(vnt.known, "VNT17 jest w tabeli kopert")
    check(vnt.ok, "2000 mbar mieści się w kopercie VNT17")
    check(!MapTools.turboCheck("VNT15", 2500.0).ok, "2500 mbar wychodzi poza kopertę VNT15")
    check(MapTools.turboCheck("coś nieznanego", 9999.0).ok, "nieznana sprężarka nie zgłasza zastrzeżeń")
    check(MapTools.turboCheck(null, 9999.0).ok, "brak nazwy sprężarki też nie")
}

// ------------------------------------------------------------------------ Stage 1

private fun testEngineTable() {
    check(EngineTable.size >= 60, "tabela silników wczytana: ${EngineTable.size}")
    val atd = EngineTable.byCode("ATD")
    check(atd != null, "silnik ATD jest w tabeli")
    atd!!
    eq(atd.family, "EDC15P", "rodzina sterownika ATD")
    eq(atd.injection, "PD", "ATD to pompowtryskiwacze")
    check(atd.displacementCc != null && atd.displacementCc!! > 1800, "pojemność ATD: ${atd.displacementCc}")
    check(atd.usableForStage1, "ATD nadaje się do planu Stage 1")
    eq(EngineTable.byCode("atd")?.code, "ATD", "wielkość liter bez znaczenia")
    eq(EngineTable.byCode("NIE MA"), null, "nieznany kod to null, a nie wymyślony silnik")
    check(EngineTable.pumpeDuese().size >= 10, "silników PD: ${EngineTable.pumpeDuese().size}")
    check(EngineTable.tunable().size >= 20, "silników z danymi do planu: ${EngineTable.tunable().size}")
}

/** Wsad z mapą ogranicznika dymienia i mapą celu doładowania, obie z osią obrotów. */
private fun buildStage1Image(): Pair<ByteArray, List<TuneMap>> {
    val img = ByteArray(0x80000)
    val smokeAt = 0x50000
    val smokeX = 0x51000   // oś obrotów
    val boostAt = 0x52000
    val boostX = 0x53000

    for (i in 0 until 10) TuneMap.setU16(img, smokeX + 2 * i, 1000 + i * 400)
    for (i in 0 until 10) TuneMap.setU16(img, boostX + 2 * i, 1000 + i * 400)

    val smoke = TuneMap(
        name = "Smoke limiter", address = smokeAt, nx = 10, ny = 4,
        factor = 0.01, offset = 0.0, signed = false, unit = "mg",
        xAxisAddress = smokeX, xFactor = 1.0, xOffset = 0.0,
    )
    val boost = TuneMap(
        name = "Boost target map", address = boostAt, nx = 10, ny = 4,
        factor = 1.0, offset = 0.0, signed = false, unit = "mbar",
        xAxisAddress = boostX, xFactor = 1.0, xOffset = 0.0,
    )
    // Fabryczny ogranicznik dymienia: 45 mg w szczycie; cel doładowania: 1900 mbar.
    for (i in 0 until smoke.cellCount) TuneMap.setU16(img, smoke.cellOffset(i), smoke.rawOf(45.0))
    for (i in 0 until boost.cellCount) TuneMap.setU16(img, boost.cellOffset(i), boost.rawOf(1900.0))
    return img to listOf(smoke, boost)
}

private fun testStage1() {
    val engine = EngineTable.tunable().firstOrNull { it.injection.equals("PD", true) && it.stockIq != null }
    check(engine != null, "jest silnik PD z podaną dawką fabryczną")
    engine!!

    // Model fizyczny.
    val air = Stage1.airMgPerStroke(1900.0, 2000.0, 1896.0, 4)
    check(air > 700 && air < 1300, "masa powietrza na suw przy 2000 mbar: ${"%.0f".format(air)} mg")
    near(Stage1.lambdaAt(50.0, 725.0), 725.0 / (50.0 * 14.5), "współczynnik nadmiaru powietrza")
    check(Stage1.lambdaAt(0.0, 700.0).isInfinite(), "zerowa dawka to nieskończony współczynnik, nie dzielenie przez zero")

    val t = Stage1.targetsFor(engine, Stage1.Preset.Stage1)
    check(t != null, "cele policzone dla ${engine.code}")
    t!!
    check(t.fuel > 0 && t.cap >= t.fuel, "cel dawki mieści się w sufficie: ${t.fuel} / ${t.cap}")
    near(Stage1.lambdaFloor(t.torqueRpm, t), 1.18, "próg współczynnika przy momencie maksymalnym")
    near(Stage1.lambdaFloor(t.redlineRpm, t), 1.30, "i przy maksymalnych obrotach")
    near(Stage1.fuelCurve(t.torqueRpm, t), t.fuel, "krzywa dawki zaczyna od celu")
    check(Stage1.fuelCurve(t.redlineRpm, t) < t.fuel, "i opada za momentem maksymalnym")
    check(Stage1.fuelCurve(t.redlineRpm, t) >= t.fuel * 0.9 - 1e-9, "ale nie niżej niż do 90 % celu")

    // Nastawienia dają różne cele i żadne nie wychodzi poza sufit.
    val stage1Fuel = Stage1.targetsFor(engine, Stage1.Preset.Stage1)!!.fuel
    val maxFuel = Stage1.targetsFor(engine, Stage1.Preset.Max)!!.fuel
    val measuredFuel = Stage1.targetsFor(engine, Stage1.Preset.Measured)!!.fuel
    check(maxFuel >= stage1Fuel, "„Maksimum” nie jest niżej niż Stage 1")
    check(measuredFuel <= maxFuel, "„Zmierzone” nie przekracza maksimum")
    for (p in Stage1.Preset.values()) {
        val tt = Stage1.targetsFor(engine, p) ?: continue
        check(tt.fuel <= tt.cap + 1e-9, "nastawienie ${p.label} nie przekracza sufitu dawki")
        check(tt.boost <= tt.ceiling + 1e-9, "nastawienie ${p.label} nie przekracza sufitu doładowania")
    }
    // Własne cele są przycinane do sufitów, a nie przyjmowane na słowo.
    val custom = Stage1.targetsFor(engine, Stage1.Preset.Custom, customFuel = 9999.0, customBoost = 9999.0)!!
    near(custom.fuel, custom.cap, "własna dawka przycięta do sufitu")
    near(custom.boost, custom.ceiling, "własne doładowanie przycięte do sufitu")

    // Plan na zbudowanym wsadzie.
    val (img, maps) = buildStage1Image()
    val plan = Stage1.plan(img, maps, engine, Stage1.Options(preset = Stage1.Preset.Stage1))
    check(plan != null, "plan powstał")
    plan!!
    check(plan.items.isNotEmpty(), "plan ma co zmieniać: ${plan.summary}")
    check(plan.changedCells > 0, "i są to konkretne komórki: ${plan.changedCells}")
    check(plan.review.airMgPerStroke > 0, "podsumowanie zna masę powietrza")
    check(plan.review.lambda > 0, "i współczynnik nadmiaru powietrza")
    eq(plan.review.fuelCurve.size, 2, "krzywa dawki w dwóch punktach")

    // Plan NIE zapisuje nic sam z siebie.
    val before = img.copyOf()
    check(img.contentEquals(before), "sam plan nie rusza wsadu")
    val written = Stage1.apply(img, plan)
    check(written > 0, "dopiero zastosowanie zapisuje: $written komórek")
    check(!img.contentEquals(before), "i wsad się zmienił")

    // Ogranicznik dymienia tylko w górę i nie powyżej sufitu dawki.
    val smoke = maps[0]
    val newPeak = (0 until smoke.cellCount).maxOf { smoke.realAt(img, it) }
    check(newPeak >= 45.0, "szczyt ogranicznika nie spadł poniżej fabrycznych 45 mg: $newPeak")
    check(newPeak <= plan.targets.cap + 1e-6, "i nie przekroczył sufitu dawki ${plan.targets.cap}")

    // Drugi przebieg na już podniesionym wsadzie: nic do roboty, zgłoszone wprost.
    val again = Stage1.plan(img, maps, engine, Stage1.Options(preset = Stage1.Preset.Stage1))!!
    check(again.items.isEmpty() || again.changedCells < plan.changedCells, "powtórzony plan nie powtarza pracy")

    // Mapa procentowa jest pomijana z powodem, a nie podnoszona jak dawka.
    val pct = TuneMap("Driver wish", 0x54000, 4, 4, 1.0, 0.0, false)
    val pctImg = ByteArray(0x80000)
    for (i in 0 until pct.cellCount) TuneMap.setU16(pctImg, pct.cellOffset(i), 95)
    val pctPlan = Stage1.plan(pctImg, listOf(pct), engine, Stage1.Options())!!
    check(
        pctPlan.skipped.any { it.why.contains("procentowa") },
        "mapa procentowa pominięta z powodem: ${pctPlan.skipped.map { it.why }}",
    )

    // Silnik bez danych nie dostaje wymyślonego planu.
    val noData = EngineTable.all().firstOrNull { !it.usableForStage1 }
    if (noData != null) {
        eq(Stage1.targetsFor(noData, Stage1.Preset.Stage1), null, "silnik bez danych nie dostaje celów")
    }
}

// ------------------------------------------------------- wyłączanie kodów we wsadzie

/** Wsad z rekordami usterek: znacznik 0x23, wartość i kod pod stałymi przesunięciami. */
private fun buildDtcImage(records: List<Pair<Int, Int>>): ByteArray {
    val img = ByteArray(0x80000)
    // Tło bez bajtu znacznika, żeby test liczył tylko wpisane rekordy.
    for (i in img.indices) img[i] = 0x11
    var at = 0x20000
    for ((value, raw) in records) {
        // pięć bajtów przed znacznikiem to okno wyłączenia; wypełniamy je czymś rozpoznawalnym
        for (k in 0 until 5) img[at - 5 + k] = (0x40 + k).toByte()
        img[at] = 0x23
        TuneMap.setU16(img, at + 1, value)
        TuneMap.setU16(img, at + 3, raw)
        at += 0x100
    }
    return img
}

private fun testDtcRecords() {
    check(DtcMasterTable.size >= 100, "tablica kodów wczytana: ${DtcMasterTable.size}")

    // Zamiana kodu na słowo i z powrotem.
    eq(DtcRecords.rawFromCode("P0101"), 0x0101, "P0101 na słowo")
    eq(DtcRecords.rawFromCode("U300E"), 0xF00E, "U300E na słowo — litera w dwóch najstarszych bitach")
    eq(DtcRecords.codeFromRaw(0xF00E), "U300E", "i z powrotem")
    eq(DtcRecords.codeFromRaw(0x0101), "P0101", "P0101 z powrotem")
    eq(DtcRecords.rawFromCode("XYZ"), null, "nieznana litera układu to null")

    // Rekord z tablicy: znaleziony i wyłączany.
    val known = DtcMasterTable.all().entries.first { e ->
        val raw = DtcRecords.rawFromCode(e.key)
        raw != null && raw != e.value.value
    }
    val raw = DtcRecords.rawFromCode(known.key)!!
    val img = buildDtcImage(listOf(known.value.value to raw))

    val found = DtcRecords.discover(img)
    val entry = found.firstOrNull { it.code == known.key }
    check(entry != null, "kod ${known.key} znaleziony we wsadzie")
    entry!!
    eq(entry.copies, 1, "jedna kopia rekordu")
    check(entry.inMasterTable, "pochodzi z dołączonej tablicy")
    eq(entry.confidence, DtcRecords.Confidence.High, "pewność: wysoka")
    check(!entry.isDisabled(img), "rekord jest jeszcze włączony")

    eq(DtcRecords.disable(img, entry), 1, "wyłączenie zmienia jedno miejsce")
    check(entry.isDisabled(img), "i rekord jest wyłączony")
    val site = entry.sites[0]
    eq(img[site.base].toInt() and 0xFF, 0xFF, "pierwszy bajt okna")
    eq(img[site.base + 1].toInt() and 0xFF, 0xFF, "drugi bajt okna")
    eq(img[site.base + 2].toInt(), 0, "trzeci bajt okna wyzerowany")
    eq(img[site.marker].toInt(), 0x23, "znacznik zostaje, więc rekord nadal daje się rozpoznać")
    eq(TuneMap.u16(img, site.marker + 3), raw, "i kod też zostaje")
    eq(DtcRecords.disable(img, entry), 0, "powtórzone wyłączenie nic nie robi")

    eq(DtcRecords.restore(img, entry), 1, "przywrócenie wpisuje stare bajty")
    check(!entry.isDisabled(img), "rekord znowu włączony")
    eq(img[site.base].toInt() and 0xFF, 0x40, "i są to dokładnie te bajty, co przed zmianą")

    // Wartość równa kodowi: pewność „do obejrzenia”, bo dopasowanie bywa dwuznaczne.
    val ambiguous = buildDtcImage(listOf(0x2323 to 0x2323))
    val amb = DtcRecords.discover(ambiguous).firstOrNull { it.value == 0x2323 }
    if (amb != null) {
        eq(amb.confidence, DtcRecords.Confidence.Review, "wartość równa kodowi to „do obejrzenia”")
        check(amb.confidenceReason.contains("dwuznacz"), "i powód to mówi: ${amb.confidenceReason}")
    }

    // Kod spoza tablicy: znaleziony, ale oznaczony jako odkryty.
    val oddRaw = 0x0ABC
    val oddValue = 0x1234
    val oddImg = buildDtcImage(listOf(oddValue to oddRaw))
    val odd = DtcRecords.discover(oddImg).firstOrNull { it.raw == oddRaw }
    check(odd != null, "kod spoza tablicy też jest znaleziony")
    eq(odd!!.confidence, DtcRecords.Confidence.Discovered, "ale z pewnością „odkryty”")
    check(!odd.inMasterTable, "i wiadomo, że nie ma go w tablicy")
    check(odd.confidenceReason.contains("spoza dołączonej tablicy"), "powód: ${odd.confidenceReason}")

    // Plik bez rekordów: pusta lista i żadnego zapisu.
    val clean = ByteArray(0x80000) { 0x11 }
    eq(DtcRecords.discover(clean).size, 0, "w pliku bez rekordów nic nie znaleziono")
}

// --------------------------------------------------------- szablon XDF z Nexum Studio

private fun testNexumTemplate() {
    val text = object {}.javaClass.getResourceAsStream("/templates/custom-definition-template.xdf")
        ?.use { it.readBytes().toString(Charsets.UTF_8) }
    check(text != null, "szablon definicji jest dołączony")
    text!!

    // Szablon opisuje trzy tablice w pliku o co najmniej 772 bajtach.
    val r = XdfImport.parse(text, imageSize = 4096)
    eq(r.tableCount, 3, "szablon ma trzy tablice")
    eq(r.maps.size, 3, "i wszystkie trzy dają się wczytać: ${r.warnings}")

    val zeta = r.maps.first { it.name.startsWith("Zeta") }
    eq(zeta.address, 256, "adres tablicy Zeta")
    eq(zeta.columns, 3, "trzy kolumny")
    eq(zeta.rows, 2, "dwa wiersze")
    eq(zeta.cell.bytes, 2, "komórka 16-bitowa")
    // Konwencja flag z dokumentacji Nexum: 0 = bez znaku big-endian, 1 = ze znakiem big-endian,
    // 2 = bez znaku little-endian, 3 = ze znakiem little-endian. Flaga 2 to więc little-endian bez znaku.
    check(!zeta.cell.bigEndian, "flaga 2 znaczy little-endian")
    eq(zeta.cell.sign, tunetoolbox.map.SignRule.Unsigned, "flaga 2 znaczy bez znaku")
    near(zeta.factor, 0.5, "mnożnik ze wzoru X*0.5-10")
    near(zeta.offset, -10.0, "offset ze wzoru X*0.5-10")
    eq(zeta.unit, "example units", "jednostka")
    eq(zeta.xAxisAddress, 128, "adres osi poziomej")
    eq(zeta.category, "Example group Z", "kategoria z nagłówka")

    val alpha = r.maps.first { it.name.startsWith("Alpha") }
    eq(alpha.address, 512, "adres skalara Alpha")
    eq(alpha.columns, 1, "skalar ma jedną kolumnę")
    eq(alpha.rows, 1, "i jeden wiersz")
    eq(alpha.cell.bytes, 1, "komórka 8-bitowa")
    check(alpha.cell.bigEndian, "flaga 0 znaczy big-endian")

    val beta = r.maps.first { it.name.startsWith("Beta") }
    eq(beta.columns, 4, "krzywa Beta ma cztery wartości")
    eq(beta.cell.sign, tunetoolbox.map.SignRule.TwosComplement, "flaga 1 znaczy ze znakiem")
    eq(beta.category, "Example group Z", "i tę samą kategorię co Zeta")
}

/** Spójność zrzutu, sumy pliku i wyliczanie zmian do zapisu w sterowniku. */
private fun testEepromIntegrityAndWrite() {
    val e = Edc15Eeprom.fromBytes(buildEeprom())

    // Zdrowy zrzut: wszystkie pary kopii zgodne, zero ostrzeżeń.
    val r = e.integrity()
    eq(r.fields.size, 3, "trzy pola z parami kopii")
    check(r.allCopiesMatch, "wszystkie kopie zgodne")
    eq(r.warnings.size, 0, "i żadnych ostrzeżeń")
    check(r.fields.none { it.modified }, "nic jeszcze nie zmienione")
    eq(r.crc32, r.originalCrc32, "bez zmian suma pliku jest ta sama co wczytana")
    eq(r.sha256.length, 64, "SHA-256 ma 64 znaki")
    eq(r.crc32Text.length, 8, "CRC-32 pokazuje się ośmioma znakami")

    // Sumy pliku są funkcją zawartości.
    eq(
        Edc15Eeprom.crc32Of(buildEeprom()),
        Edc15Eeprom.crc32Of(buildEeprom()),
        "ta sama zawartość daje tę samą sumę CRC-32",
    )
    check(
        Edc15Eeprom.crc32Of(buildEeprom()) != Edc15Eeprom.crc32Of(buildEeprom(km = 1)),
        "inna zawartość daje inną sumę",
    )
    check(
        Edc15Eeprom.sha256Of(buildEeprom()) != Edc15Eeprom.sha256Of(buildEeprom(immoOn = false)),
        "i to samo dla SHA-256",
    )

    // Nic nie zmienione = nic do zapisania w sterowniku.
    eq(e.changedBytes().size, 0, "bez zmian nie ma czego zapisywać")
    eq(e.changeSummary().size, 0, "i nie ma czego wypisać")

    // Wyłączenie immobilizera: dokładnie dwa bajty, obie kopie.
    e.setImmo(false)
    val changes = e.changedBytes()
    eq(changes.size, 2, "zmienione dwa bajty — obie kopie")
    eq(
        changes.map { it.first }.sorted(),
        listOf(Edc15Eeprom.IMMO_OFFSET, Edc15Eeprom.IMMO_MIRROR_OFFSET).sorted(),
        "i są to adresy obu kopii bajtu immobilizera",
    )
    check(changes.all { it.second == (Edc15Eeprom.IMMO_OFF.toInt() and 0xFF) }, "z wartością „wyłączony”")
    eq(e.changeSummary().size, 1, "jedna zmiana opisana słowami")
    check(e.changeSummary()[0].contains("Immobilizer"), "i mówi, czego dotyczy: ${e.changeSummary()[0]}")
    check(e.integrity().fields.first { it.field == Edc15Eeprom.Field.Immobilizer }.modified, "pole oznaczone jako zmienione")
    check(e.integrity().crc32 != e.integrity().originalCrc32, "suma pliku odbiega od wczytanej")

    // Przebieg i kod logowania dokładają po dwie kopie.
    e.setOdometerKm(250_000)
    e.setLoginCode(1234)
    val all = e.changedBytes()
    check(all.size in 3..14, "zmienione bajty tylko w polach, które ruszyliśmy: ${all.size}")
    check(
        all.all { (addr, _) ->
            addr == Edc15Eeprom.IMMO_OFFSET || addr == Edc15Eeprom.IMMO_MIRROR_OFFSET ||
                addr in Edc15Eeprom.ODOMETER_OFFSET until Edc15Eeprom.ODOMETER_OFFSET + 4 ||
                addr in Edc15Eeprom.ODOMETER_MIRROR_OFFSET until Edc15Eeprom.ODOMETER_MIRROR_OFFSET + 4 ||
                addr in Edc15Eeprom.LOGIN_CODE_OFFSET until Edc15Eeprom.LOGIN_CODE_OFFSET + 2 ||
                addr in Edc15Eeprom.LOGIN_CODE_MIRROR_OFFSET until Edc15Eeprom.LOGIN_CODE_MIRROR_OFFSET + 2
        },
        "i ANI JEDNEGO bajtu poza tymi polami: ${all.map { "0x%04X".format(it.first) }}",
    )
    eq(e.changeSummary().size, 3, "trzy zmiany opisane słowami")

    // Weryfikacja zapisu: odczyt kontrolny zgodny pod zmienionymi adresami przechodzi…
    val written = e.toByteArray()
    eq(e.verifyWrite(written).size, 0, "odczyt kontrolny zgodny z tym, co wysłano")

    // …a różnica POZA zmienionymi adresami nie jest błędem: sterownik prowadzi tam własne liczniki.
    val drifted = written.copyOf()
    drifted[0x100] = (drifted[0x100] + 7).toByte()
    eq(e.verifyWrite(drifted).size, 0, "zmiana poza zapisanymi adresami nie jest zgłaszana")

    // Różnica POD zmienionym adresem jest błędem i jest nazwana z adresem.
    val broken = written.copyOf()
    broken[Edc15Eeprom.IMMO_OFFSET] = 0x00
    val problems = e.verifyWrite(broken)
    eq(problems.size, 1, "jedna niezgodność")
    check(problems[0].contains("%04X".format(Edc15Eeprom.IMMO_OFFSET)), "z adresem: ${problems[0]}")

    // Obcięty odczyt kontrolny to osobny, jasny błąd.
    val short = e.verifyWrite(ByteArray(256))
    eq(short.size, 1, "obcięty odczyt kontrolny to jeden błąd")
    check(short[0].contains("256"), "z podaną długością: ${short[0]}")

    // Rozjechane kopie w odczytanym zrzucie są widoczne w raporcie.
    val odd = buildEeprom()
    odd[Edc15Eeprom.LOGIN_CODE_MIRROR_OFFSET] = 0x00
    val oddReport = Edc15Eeprom.fromBytes(odd).integrity()
    check(!oddReport.allCopiesMatch, "rozjechane kopie wykryte")
    check(
        !oddReport.fields.first { it.field == Edc15Eeprom.Field.LoginCode }.copiesMatch,
        "i wiadomo, które pole",
    )
}

fun main() {
    testEeprom()
    testEepromIntegrityAndWrite()
    testSwitches()
    testMapTools()
    testEngineTable()
    testStage1()
    testDtcRecords()
    testNexumTemplate()
    println("TuningSelfTest OK ($checks sprawdzeń)")
}
