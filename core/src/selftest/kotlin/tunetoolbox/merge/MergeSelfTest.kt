package tunetoolbox.merge

import tunetoolbox.checksum.ChecksumEngine
import tunetoolbox.checksum.Edc16Checksum
import tunetoolbox.checksum.Me7Checksum
import tunetoolbox.ecudef.EcuDefLibrary
import tunetoolbox.ecudef.EcuDefinition
import tunetoolbox.ecudef.VehicleCatalog
import tunetoolbox.obd.DtcDatabase
import tunetoolbox.obd.DtcLabels
import tunetoolbox.obd.DtcResolver
import tunetoolbox.uds.UdsSession
import tunetoolbox.util.Json
import tunetoolbox.xdf.LinearFit
import tunetoolbox.xdf.MathExpr
import tunetoolbox.xdf.XdfImport

/*
 * Testy tego, co zostało przeniesione z OpenTune do rdzenia: czytnika JSON-a, definicji sterowników, katalogu
 * pojazdów, bazy kodów usterek, importu XDF, sum kontrolnych EDC16 i ME7 oraz dekodowania UDS.
 *
 * Sumy kontrolne sprawdzane są na obrazach **zbudowanych tu w pamięci** tak, żeby miały prawdziwą strukturę
 * (katalog bloków EDC16, tablica wielopunktowa ME7). To nie zastępuje sprawdzenia na odczycie z prawdziwego
 * sterownika — sprawdza, że port liczy to samo, co opisuje algorytm, i że przy nierozpoznanym pliku odmawia.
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

private fun near(actual: Double, expected: Double, msg: String, eps: Double = 1e-9) {
    checks++
    if (Math.abs(actual - expected) > eps) {
        throw IllegalStateException("FAILED: $msg: oczekiwano <$expected>, było <$actual>")
    }
}

// --------------------------------------------------------------------------- JSON

private fun testJson() {
    val v = Json.parse(
        """
        { "id": "x", "n": 12, "f": 0.25, "b": true, "nul": null,
          "arr": [1, "two", {"deep": 3}], "esc": "a\nb\u0041\x41" }
        """.trimIndent(),
    )
    eq(v["id"]?.asString, "x", "pole tekstowe")
    eq(v["n"]?.asInt, 12, "liczba całkowita")
    near(v["f"]?.asDouble ?: 0.0, 0.25, "ułamek")
    eq(v["b"]?.asBool, true, "wartość logiczna")
    check(v["nul"] is tunetoolbox.util.JsonValue.Null, "null jest nullem, nie brakiem pola")
    eq(v["arr"]?.asList?.size, 3, "długość tablicy")
    eq(v["arr"]?.get(2)?.get("deep")?.asInt, 3, "obiekt w tablicy")
    eq(v["esc"]?.asString, "a\nbAA", "sekwencje ucieczki, w tym \\x z katalogów opendbc")
    eq(v["brak"], null, "nieistniejące pole to null")

    // Adresy bywają zapisane tekstem z przedrostkiem 0x.
    eq(Json.parse("""{"a":"0x60000"}""")["a"]?.asInt, 0x60000, "adres szesnastkowy w tekście")

    // Błędny JSON nie może wyglądać na pusty obiekt.
    eq(Json.parseOrNull("{oops}"), null, "zepsuty JSON daje null, a nie pusty wynik")
    eq(Json.parseOrNull("""{"a":1"""), null, "niedomknięty obiekt daje null")
}

// ------------------------------------------------------------------ definicje sterowników

private fun testEcuDefs() {
    val defs = EcuDefLibrary.all()
    check(defs.size >= 10, "dołączonych definicji sterowników: ${defs.size}")

    val edc16 = EcuDefLibrary.byId("bosch-edc16u34")
    check(edc16 != null, "definicja bosch-edc16u34 jest dołączona")
    edc16!!
    eq(edc16.family, "EDC16", "rodzina")
    eq(edc16.protocol, "vwtp20", "protokół")
    check(edc16.maps.isNotEmpty(), "definicja niesie mapy: ${edc16.maps.size}")
    check(edc16.partNumbers.isNotEmpty(), "definicja niesie fragmenty numerów części")

    // Pochodzenie każdej mapy musi dać się odczytać — bez tego adres jest nie do oceny.
    val withConfidence = edc16.maps.count { it.confidence != EcuDefinition.Confidence.Unknown }
    check(withConfidence > 0, "mapy mają zapisaną pewność: $withConfidence z ${edc16.maps.size}")

    // Zamiana na definicje edytora: tylko te, które mieszczą się we wsadzie.
    val full = edc16.mapsFor(edc16.flashSize)
    check(full.isNotEmpty(), "mapy przeliczone na definicje edytora: ${full.size}")
    for (m in full) {
        check(m.fitsIn(edc16.flashSize), "mapa „${m.name}” mieści się we wsadzie")
        check(m.columns > 0 && m.rows > 0, "mapa „${m.name}” ma dodatni rozmiar")
    }
    // Wsad o połowę mniejszy nie może dostać map z adresami z pełnego odczytu.
    val half = edc16.mapsFor(edc16.flashSize / 2)
    check(half.size < full.size, "mniejszy wsad dostaje mniej map (${half.size} < ${full.size})")

    // Pierwsza mapa EDC16U34 to ogranicznik dawki — sprawdzamy, że przeliczenie przeszło w całości.
    val limiter = full.firstOrNull { it.name.contains("quantity", true) }
    check(limiter != null, "mapa ogranicznika dawki jest wśród przeliczonych")
    limiter!!
    eq(limiter.cell.bytes, 2, "komórka 16-bitowa")
    check(limiter.cell.bigEndian, "EDC16 stoi na MPC5xx, więc big-endian")
    near(limiter.factor, 0.01, "mnożnik dawki 0,01 mg/wtrysk")
    check(limiter.xAxisAddress > 0 && limiter.yAxisAddress > 0, "obie osie mają adresy")

    // Dopasowanie po numerze części.
    val byPn = EcuDefLibrary.byPartNumber("03G906016AB")
    check(byPn.any { it.id == "bosch-edc16u34" }, "numer części 03G906… trafia w EDC16U34")
    eq(EcuDefLibrary.byPartNumber("").size, 0, "pusty numer części nie dopasowuje niczego")

    val cand = EcuDefLibrary.candidatesFor(edc16.flashSize, "03G906016AB", "EDC16")
    check(cand.firstOrNull()?.id == "bosch-edc16u34", "kandydat z trafionym numerem części jest pierwszy")
}

// ---------------------------------------------------------------------- katalog pojazdów

private fun testCatalog() {
    check(VehicleCatalog.size > 500, "katalog pojazdów ma sensowną liczbę wpisów: ${VehicleCatalog.size}")
    check(VehicleCatalog.makes().size > 5, "katalog obejmuje wiele marek: ${VehicleCatalog.makes().size}")

    val vw = VehicleCatalog.byMake("Volkswagen")
    check(vw.isNotEmpty(), "w katalogu są wpisy Volkswagena: ${vw.size}")

    // Wyszukiwanie obustronne: sam numer i numer w dłuższym napisie identyfikacyjnym.
    val pn = vw.first().partNumber
    check(VehicleCatalog.lookup(pn).isNotEmpty(), "numer części z katalogu znajduje sam siebie")
    check(
        VehicleCatalog.lookup("SW 1037 $pn rev2").isNotEmpty(),
        "numer części znaleziony wewnątrz dłuższego napisu",
    )
    // Za krótkie zapytanie musi zwrócić pustkę, a nie dopasować wszystko po kawałku.
    eq(VehicleCatalog.lookup("03G").size, 0, "za krótki numer nie dopasowuje niczego")
    check(vw.first().summary.contains("Volkswagen"), "opis wpisu zawiera markę")
}

// -------------------------------------------------------------------- kody usterek

private fun testDtc() {
    check(DtcDatabase.size > 10000, "baza kodów usterek wczytana: ${DtcDatabase.size}")

    val p0101 = DtcDatabase.lookup("P0101")
    check(p0101 != null, "P0101 jest w bazie")
    eq(p0101!!.tier, DtcDatabase.Tier.Standard, "P0 to zakres znormalizowany")

    val p1000 = DtcDatabase.lookup("p1000")
    check(p1000 != null, "wielkość liter bez znaczenia")
    eq(p1000!!.tier, DtcDatabase.Tier.Foreign, "P1 to zakres producenta — opis z zastrzeżeniem")

    eq(DtcDatabase.lookup("P9999"), null, "nieistniejący kod nie dostaje zmyślonego opisu")

    // Kolejność źródeł. Opis wpisany w aplikację (polski) wygrywa z bazą zbiorczą…
    val builtin = DtcResolver.resolve("P0299", null)
    eq(builtin.source, DtcResolver.Source.Builtin, "P0299 ma opis wpisany w aplikację")
    check(builtin.description?.contains("adowanie") == true, "i jest on po polsku: ${builtin.description}")

    // …a lista użytkownika wygrywa ze wszystkim.
    val labels = DtcLabels.parse("P0299 = moj wlasny opis")
    val user = DtcResolver.resolve("P0299", labels)
    eq(user.source, DtcResolver.Source.UserFile, "lista użytkownika jest ponad wszystkim")
    eq(user.description, "moj wlasny opis", "i to jej opis widać")

    // Kod producenta bez listy użytkownika: opis z bazy, ale oznaczony jako możliwie nie z tej marki.
    val foreign = DtcResolver.resolve("P1000", null)
    eq(foreign.source, DtcResolver.Source.ForeignTable, "P1000 pochodzi ze zbiorczej tablicy")
    check(foreign.needsCaveat, "i wymaga zastrzeżenia")

    // Brak opisu musi tłumaczyć, dlaczego go nie ma.
    val missing = DtcResolver.resolve("P9999", null)
    eq(missing.description, null, "nieznany kod nie dostaje opisu")
    check(!missing.reason.isNullOrBlank(), "za to dostaje wyjaśnienie: ${missing.reason}")

    check(DtcDatabase.search("P010", 10).isNotEmpty(), "wyszukiwarka znajduje po przedrostku kodu")
    eq(DtcDatabase.search("a", 10).size, 0, "jednoznakowe zapytanie nie zwraca tysiąca wierszy")
}

// --------------------------------------------------------------------------- XDF

private fun testMathExpr() {
    fun lin(eq: String): Pair<Double, Double> {
        val f = MathExpr.linearFrom(eq)
        check(f is LinearFit.Linear, "„$eq” jest liniowy, a wyszło $f")
        f as LinearFit.Linear
        return f.factor to f.offset
    }

    var (f, o) = lin("X*0.01+0")
    near(f, 0.01, "mnożnik z X*0.01")
    near(o, 0.0, "offset z X*0.01")

    val t2 = lin("(45*X)/127-20")
    near(t2.first, 45.0 / 127.0, "mnożnik z (45*X)/127-20", 1e-9)
    near(t2.second, -20.0, "offset z (45*X)/127-20", 1e-9)

    eq(lin("X"), 1.0 to 0.0, "samo X to brak przeliczania")
    eq(lin(""), 1.0 to 0.0, "pusty wzór to brak przeliczania")
    eq(lin("(null)"), 1.0 to 0.0, "(null) to brak przeliczania")
    near(lin("X*0x10").first, 16.0, "stała szesnastkowa")
    near(lin("0.351567 * X + 0.000000").first, 0.351567, "spacje wokół działań", 1e-9)
    near(lin("X/10").first, 0.1, "dzielenie")

    eq(MathExpr.linearFrom("X*X"), LinearFit.NonLinear, "X*X nie jest liniowe")
    eq(MathExpr.linearFrom("X^2"), LinearFit.NonLinear, "X^2 nie jest liniowe")
    eq(MathExpr.linearFrom("sqrt(X)+1"), LinearFit.NonLinear, "pierwiastek nie jest liniowy")
    eq(MathExpr.linearFrom("X*FOO"), LinearFit.Unparsable, "nieznana zmienna to „nie rozumiem”, nie zero")
    eq(MathExpr.linearFrom("X*"), LinearFit.Unparsable, "zła składnia to „nie rozumiem”")
}

private fun xdfSample(): String = """
<XDFFORMAT version="1.60">
  <XDFHEADER>
    <deftitle>Testowa definicja</deftitle>
    <BASEOFFSET offset="0" subtract="0" />
    <DEFAULTS datasizeinbits="16" signed="0" lsbfirst="0" float="0" />
    <CATEGORY index="0x0" name="Dawka" />
    <CATEGORY index="0x1" name="Doladowanie" />
  </XDFHEADER>
  <XDFTABLE uniqueid="0x1">
    <title>Ogranicznik dawki</title>
    <CATEGORYMEM index="0" category="1" />
    <XDFAXIS id="x">
      <EMBEDDEDDATA mmedaddress="0x1000" mmedelementsizebits="16" mmedcolcount="4" />
      <units>mg/skok</units>
      <MATH equation="X*0.1"><VAR id="X" /></MATH>
    </XDFAXIS>
    <XDFAXIS id="y">
      <EMBEDDEDDATA mmedaddress="0x1100" mmedelementsizebits="16" mmedcolcount="3" />
      <units>obr/min</units>
      <MATH equation="X"><VAR id="X" /></MATH>
    </XDFAXIS>
    <XDFAXIS id="z">
      <EMBEDDEDDATA mmedaddress="0x2000" mmedelementsizebits="16" mmedrowcount="3" mmedcolcount="4" mmedtypeflags="0x00" />
      <units>mg/wtrysk</units>
      <MATH equation="X*0.01"><VAR id="X" /></MATH>
    </XDFAXIS>
  </XDFTABLE>
  <XDFTABLE uniqueid="0x2">
    <title>Mapa nieliniowa</title>
    <XDFAXIS id="z">
      <EMBEDDEDDATA mmedaddress="0x3000" mmedelementsizebits="8" mmedrowcount="2" mmedcolcount="2" mmedtypeflags="0x01" />
      <units>%</units>
      <MATH equation="X*X"><VAR id="X" /></MATH>
    </XDFAXIS>
  </XDFTABLE>
  <XDFTABLE uniqueid="0x3">
    <title>Mapa zmiennoprzecinkowa</title>
    <XDFAXIS id="z">
      <EMBEDDEDDATA mmedaddress="0x4000" mmedelementsizebits="32" mmedrowcount="2" mmedcolcount="2" mmedtypeflags="0x10000" />
      <MATH equation="X"><VAR id="X" /></MATH>
    </XDFAXIS>
  </XDFTABLE>
  <XDFTABLE uniqueid="0x4">
    <title>Mapa poza wsadem</title>
    <XDFAXIS id="z">
      <EMBEDDEDDATA mmedaddress="0xF00000" mmedelementsizebits="16" mmedrowcount="8" mmedcolcount="8" mmedtypeflags="0x02" />
      <MATH equation="X"><VAR id="X" /></MATH>
    </XDFAXIS>
  </XDFTABLE>
</XDFFORMAT>
""".trimIndent()

private fun testXdf() {
    val r = XdfImport.parse(xdfSample(), imageSize = 0x8000)
    eq(r.title, "Testowa definicja", "tytuł definicji z nagłówka")
    eq(r.tableCount, 4, "plik miał cztery tablice")

    // Mapa zmiennoprzecinkowa i mapa poza wsadem muszą zostać odrzucone — obie z wyjaśnieniem.
    eq(r.maps.size, 2, "zaimportowane zostały dwie mapy")
    check(r.warnings.any { it.contains("zmiennoprzecinkow") }, "float jest pominięty z wyjaśnieniem")
    check(r.warnings.any { it.contains("poza otwarty wsad") }, "mapa spoza wsadu jest pominięta z wyjaśnieniem")
    check(r.warnings.any { it.contains("nie jest liniowy") }, "wzór nieliniowy jest zgłoszony")

    val limiter = r.maps.first { it.name == "Ogranicznik dawki" }
    eq(limiter.address, 0x2000, "adres z osi z")
    eq(limiter.columns, 4, "kolumny z mmedcolcount")
    eq(limiter.rows, 3, "wiersze z mmedrowcount")
    eq(limiter.cell.bytes, 2, "komórka 16-bitowa")
    check(limiter.cell.bigEndian, "brak flagi lsbfirst znaczy big-endian")
    near(limiter.factor, 0.01, "mnożnik ze wzoru")
    eq(limiter.unit, "mg/wtrysk", "jednostka wartości")
    eq(limiter.xAxisAddress, 0x1000, "adres osi X")
    eq(limiter.yAxisAddress, 0x1100, "adres osi Y")
    near(limiter.xAxisFactor, 0.1, "mnożnik osi X")
    eq(limiter.xUnit, "mg/skok", "jednostka osi X")
    eq(limiter.category, "Dawka", "kategoria z nagłówka (CATEGORYMEM jest 1-based)")

    // Mapa nieliniowa wchodzi bez przeliczania, a nie z mnożnikiem dopasowanym na oko.
    val nonlinear = r.maps.first { it.name == "Mapa nieliniowa" }
    near(nonlinear.factor, 1.0, "mapa nieliniowa ma mnożnik 1")
    near(nonlinear.offset, 0.0, "i offset 0")
    eq(nonlinear.cell.bytes, 1, "komórka 8-bitowa")
    eq(nonlinear.cell.sign, tunetoolbox.map.SignRule.TwosComplement, "flaga signed daje uzupełnienie do dwóch")

    // Zepsuty plik nie może wyglądać na pustą, poprawnie wczytaną definicję.
    val bad = XdfImport.parse("to nie jest xml")
    eq(bad.maps.size, 0, "zepsuty plik nie daje map")
    check(bad.warnings.isNotEmpty(), "i mówi, że jest zepsuty")

    // BASEOFFSET przesuwa adresy.
    val shifted = XdfImport.parse(
        xdfSample().replace("""<BASEOFFSET offset="0" subtract="0" />""", """<BASEOFFSET offset="0x100" subtract="0" />"""),
        imageSize = 0x8000,
    )
    eq(
        shifted.maps.first { it.name == "Ogranicznik dawki" }.address,
        0x2100,
        "BASEOFFSET dodaje się do adresu",
    )
}

// ------------------------------------------------------------------- sumy kontrolne EDC16

/**
 * Buduje obraz EDC16 z prawdziwą strukturą: jeden blok chroniony, rekord katalogu z magicznymi słowami i
 * słowo wyrównujące na końcu bloku.
 */
private fun buildEdc16Image(size: Int = 0x8000, blockStart: Int = 0x1000, blockEnd: Int = 0x2FFF): ByteArray {
    val img = ByteArray(size)
    // Jakaś zawartość, żeby suma nie wyszła przypadkiem zerowa.
    for (i in blockStart..blockEnd) img[i] = ((i * 7) and 0xFF).toByte()
    // Rekord katalogu: { start, end, FADECAFE, CAFEAFFE } — baza ROM-u 0, więc adresy = przesunięcia.
    val rec = 0x40
    writeBe(img, rec, blockStart)
    writeBe(img, rec + 4, blockEnd)
    writeBe(img, rec + 8, 0xFADECAFE.toInt())
    writeBe(img, rec + 12, 0xCAFEAFFE.toInt())
    return img
}

private fun writeBe(b: ByteArray, at: Int, v: Int) {
    b[at] = (v ushr 24).toByte()
    b[at + 1] = (v ushr 16).toByte()
    b[at + 2] = (v ushr 8).toByte()
    b[at + 3] = v.toByte()
}

private fun testEdc16Checksum() {
    val img = buildEdc16Image()

    val blocks = Edc16Checksum.parseDirectory(img)
    eq(blocks.size, 1, "katalog ma jeden blok")
    eq(blocks[0].start, 0x1000, "początek bloku")
    eq(blocks[0].end, 0x2FFF, "koniec bloku")
    eq(blocks[0].storeOffset, 0x2FFC, "słowo wyrównujące to ostatnie słowo bloku")

    // Świeżo zbudowany obraz sumy mieć nie może.
    val before = Edc16Checksum.verify(img)
    check(before.recognised, "obraz rozpoznany jako EDC16")
    check(!before.allOk, "przed poprawieniem suma się nie zgadza")

    // Po poprawieniu każdy blok musi sumować się do stałej Boscha.
    val fixed = Edc16Checksum.correct(img)
    eq(fixed.fixes.size, 1, "poprawione zostało jedno słowo")
    check(fixed.allOk, "po poprawieniu wszystko się zgadza: ${fixed.summary}")
    eq(
        Edc16Checksum.sum32beRange(img, 0x1000, 0x2FFF),
        Edc16Checksum.SUM_CONST,
        "blok sumuje się do stałej 0xD01FE500",
    )

    // Ponowne poprawienie poprawnego obrazu nic nie zapisuje.
    eq(Edc16Checksum.correct(img).fixes.size, 0, "poprawny obraz nie jest ruszany")

    // Zmiana jednego bajtu w bloku psuje sumę — i daje się naprawić.
    img[0x1500] = (img[0x1500] + 1).toByte()
    check(!Edc16Checksum.verify(img).allOk, "zmiana bajtu psuje sumę")
    check(Edc16Checksum.correct(img).allOk, "i daje się poprawić")

    // Obraz bez katalogu: odmowa, nie „jest źle” i na pewno nie zapis w ciemno.
    val cal = ByteArray(0x20000) { ((it * 3) and 0xFF).toByte() }
    val calReport = Edc16Checksum.verify(cal)
    check(!calReport.recognised, "plik bez katalogu nie jest rozpoznany")
    check(calReport.refusal != null, "i mówi dlaczego: ${calReport.refusal}")
    val calCopy = cal.copyOf()
    val refused = Edc16Checksum.correct(cal)
    check(refused.refusal != null, "poprawianie takiego pliku jest odmawiane")
    check(cal.contentEquals(calCopy), "i nie zmienia w nim ANI JEDNEGO bajtu")

    // Adres spoza okna obrazu nie może zrobić widmowego bloku.
    val ghost = ByteArray(0x8000)
    writeBe(ghost, 0x100, 0x400000)
    writeBe(ghost, 0x104, 0x410100)
    writeBe(ghost, 0x108, 0xFADECAFE.toInt())
    writeBe(ghost, 0x10C, 0xCAFEAFFE.toInt())
    eq(Edc16Checksum.parseDirectory(ghost).size, 0, "adresy spoza okna są odrzucane, a nie zawijane")
}

// --------------------------------------------------------------------- sumy kontrolne ME7

/**
 * Buduje obraz ME7 z prawdziwą strukturą: odcisk ROMSYS na początku, para `{wartość, ~wartość}` pod
 * `rozmiar - 0x20` i tablica wielopunktowa rekordów po 16 bajtów.
 */
private fun buildMe7Image(size: Int = 0x80000): ByteArray {
    val img = ByteArray(size)
    for (i in 0x200 until size - 0x100) img[i] = ((i * 11) and 0xFF).toByte()

    // Odcisk głównej sumy: { BASE, end1, 0x820000, BASE + rozmiar - 1 }. Tak wygląda klasyczny układ VAG-a:
    // pierwszy zakres to startup i program (do 0x80FBFF), drugi zaczyna się za oknem map.
    writeLe(img, 0x10, Me7Checksum.BASE)
    writeLe(img, 0x14, Me7Checksum.BASE + 0xFBFF)
    writeLe(img, 0x18, Me7Checksum.BASE + 0x2_0000)
    writeLe(img, 0x1C, Me7Checksum.BASE + size - 1)

    // Tablica wielopunktowa: osiem rekordów po 0x400 bajtów, z dopełnieniem (jeszcze nie z sumą). Rekordy leżą
    // w pierwszym zakresie sumy głównej — czyli w układzie, w którym kolejność poprawiania ma znaczenie.
    var rec = 0x100
    var start = 0x1000
    repeat(Me7Checksum.MIN_MULTIPOINT) {
        writeLe(img, rec, Me7Checksum.BASE + start)
        writeLe(img, rec + 4, Me7Checksum.BASE + start + 0x3FF)
        writeLe(img, rec + 8, 0)
        writeLe(img, rec + 12, 0.inv())
        rec += 16
        start += 0x400
    }
    return img
}

private fun writeLe(b: ByteArray, at: Int, v: Int) {
    b[at] = v.toByte()
    b[at + 1] = (v ushr 8).toByte()
    b[at + 2] = (v ushr 16).toByte()
    b[at + 3] = (v ushr 24).toByte()
}

private fun testMe7Checksum() {
    val img = buildMe7Image()
    check(Me7Checksum.recognised(img), "obraz rozpoznany jako ME7")

    val before = Me7Checksum.verify(img)
    check(before.blocks.size >= Me7Checksum.MIN_MULTIPOINT, "rozpoznane bloki: ${before.blocks.size}")
    check(!before.allOk, "przed poprawieniem sumy się nie zgadzają")

    val fixed = Me7Checksum.correct(img)
    check(fixed.fixes.isNotEmpty(), "coś zostało poprawione")
    check(fixed.allOk, "po poprawieniu wszystko się zgadza: ${fixed.summary}")
    eq(Me7Checksum.correct(img).fixes.size, 0, "poprawny obraz nie jest ruszany")

    // Zmiana w zakresie rekordu psuje jego sumę.
    img[0x1200] = (img[0x1200] + 1).toByte()
    val broken = Me7Checksum.verify(img)
    check(!broken.allOk, "zmiana bajtu psuje sumę")
    eq(broken.badBlocks.size, 2, "psuje dokładnie rekord wielopunktowy i sumę główną")
    check(Me7Checksum.correct(img).allOk, "i daje się poprawić")

    // Nierozpoznany plik: odmowa i żadnego zapisu.
    val junk = ByteArray(0x80000) { ((it * 5) and 0xFF).toByte() }
    val copy = junk.copyOf()
    check(Me7Checksum.correct(junk).refusal != null, "nierozpoznany plik jest odmawiany")
    check(junk.contentEquals(copy), "i nie zmienia w nim ani jednego bajtu")
}

// ------------------------------------------------------------------------ wybór algorytmu

private fun testChecksumEngine() {
    eq(ChecksumEngine.detect(buildEdc16Image()), ChecksumEngine.Family.Edc16Mpc, "EDC16 po katalogu bloków")
    eq(ChecksumEngine.detect(buildMe7Image()), ChecksumEngine.Family.Me7, "ME7 po tablicy wielopunktowej")

    val edc15 = ByteArray(0x80000)
    "V4.1".forEachIndexed { i, c -> edc15[0x50008 + i] = c.code.toByte() }
    eq(ChecksumEngine.detect(edc15), ChecksumEngine.Family.Edc15p, "EDC15P po napisie wersji")

    val unknown = ByteArray(0x40000) { ((it * 13) and 0xFF).toByte() }
    eq(ChecksumEngine.detect(unknown), ChecksumEngine.Family.Unknown, "nierozpoznany plik")
    check(!ChecksumEngine.canCorrect(unknown), "i poprawiania dla niego nie ma")
    val copy = unknown.copyOf()
    val refused = ChecksumEngine.correct(unknown)
    check(refused.refusal != null, "odmowa zamiast zgadywania: ${refused.refusal}")
    check(unknown.contentEquals(copy), "nierozpoznany plik zostaje nietknięty")

    // Najważniejsze: plik EDC16 NIE może trafić do algorytmu EDC15.
    val e16 = buildEdc16Image(size = 0x80000, blockStart = 0x10000, blockEnd = 0x1FFFF)
    eq(ChecksumEngine.detect(e16), ChecksumEngine.Family.Edc16Mpc, "EDC16 o rozmiarze EDC15 to nadal EDC16")
}

// ---------------------------------------------------------------------------- UDS

private fun testUds() {
    // Kodowanie kodu usterki z bajtów rekordu — wg ISO 14229-1.
    eq(UdsSession.formatCode(0x01, 0x01), "P0101", "P0101 z bajtów 01 01")
    eq(UdsSession.formatCode(0x00, 0x00), "P0000", "same zera dają P0000")
    eq(UdsSession.formatCode(0x42, 0x99), "C0299", "dwa najstarsze bity to litera układu")
    eq(UdsSession.formatCode(0xC1, 0x23), "U0123", "U z bitów 11")
    eq(UdsSession.formatCode(0x11, 0xAB), "P11AB", "cyfry są szesnastkowe")

    // Rozkład listy rekordów.
    val raw = byteArrayOf(0x01, 0x01, 0x00, 0x08, 0xC1.toByte(), 0x23, 0x00, 0x09, 0x00, 0x00, 0x00, 0x00, 0x7F)
    val dtcs = UdsSession.decodeDtcRecords(raw)
    eq(dtcs.size, 2, "dwa prawdziwe kody; wypełniacz z zer i niepełny ogon pominięte")
    eq(dtcs[0].code, "P0101", "pierwszy kod")
    eq(dtcs[0].status, 0x08, "jego status")
    check(dtcs[0].confirmed, "status 0x08 to usterka potwierdzona")
    check(!dtcs[0].present, "ale nie aktywna teraz")
    eq(dtcs[1].code, "U0123", "drugi kod")
    check(dtcs[1].present && dtcs[1].confirmed, "status 0x09 to aktywna i potwierdzona")
    check(dtcs[1].stateText.contains("aktywna"), "stan opisany słowami: ${dtcs[1].stateText}")

    // Opis z dołączonej bazy dociąga się do odczytanego kodu.
    check(dtcs[0].description != null, "P0101 ma opis z bazy: ${dtcs[0].description}")

    // Odmowy sterownika tłumaczone słowami, a nieznane zostają liczbą.
    check(UdsSession.nrcText(0x31).contains("poza zakresem"), "NRC 0x31")
    check(UdsSession.nrcText(0x33).contains("zabezpieczony"), "NRC 0x33")
    check(UdsSession.nrcText(0x5A).contains("0x5A"), "nieznany NRC zostaje liczbą")
}

fun main() {
    testJson()
    testEcuDefs()
    testCatalog()
    testDtc()
    testMathExpr()
    testXdf()
    testEdc16Checksum()
    testMe7Checksum()
    testChecksumEngine()
    testUds()
    println("MergeSelfTest OK ($checks sprawdzeń)")
}
