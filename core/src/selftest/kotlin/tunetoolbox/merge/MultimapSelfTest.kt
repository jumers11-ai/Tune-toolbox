package tunetoolbox.merge

import tunetoolbox.multimap.Edc15pSeal
import tunetoolbox.multimap.Multimap

/*
 * Testy multimapy i silnika pieczętowania wsadu EDC15P.
 *
 * Wsad jest budowany tu, w pamięci, z prawdziwą strukturą: sygnatura punktu zaczepienia, sygnatura procedury
 * zapisu do EEPROM-u, skasowany obszar na procedurę, banki kalibracji z numerami, a sumy kontrolne są na końcu
 * **policzone tym samym silnikiem**, który potem ma je rozpoznać. To sprawdza, że rozpoznanie, weryfikacja i
 * pieczętowanie są ze sobą spójne, oraz — co ważniejsze — że każda odmowa zostawia plik nietknięty.
 *
 * Czego te testy NIE sprawdzają: czy doklejony kod wykona się w sterowniku. Tego nie da się sprawdzić bez
 * sterownika, więc nie jest to tu udawane.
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

private fun hexBytes(hex: String): ByteArray {
    val h = hex.replace(" ", "")
    return ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

/**
 * Buduje wsad 512 kB o strukturze, jakiej multimapa oczekuje.
 *
 * @param withHook czy wpisać sygnaturę punktu zaczepienia.
 * @param withEe czy wpisać sygnaturę procedury zapisu do EEPROM-u.
 * @param freeRun ile bajtów skasowanego obszaru zostawić na procedurę.
 * @param seal czy policzyć sumy kontrolne (bez tego układ nie zostanie rozpoznany).
 */
private fun buildImage(
    withHook: Boolean = true,
    withEe: Boolean = true,
    freeRun: Int = 0x1000,
    seal: Boolean = true,
    /**
     * Wypełniacz. `true` (domyślnie) daje `i * 31 + 7` — dokładnie to, czym wypełniono wsad przy uruchomieniu
     * oryginału, więc [testReferenceVectors] ma co porównywać. Ten wzór jest okresowy co 16 kB, więc na
     * niezapieczętowanym wsadzie trafia w rozpoznanie po znaczniku; tam, gdzie testujemy brak rozpoznania,
     * trzeba podać `false`.
     */
    periodicFiller: Boolean = true,
    /** `false` wypełnia wszystkie banki danymi — wtedy w pliku nie ma skasowanego obszaru na procedurę. */
    emptyBanks: Boolean = true,
): ByteArray {
    val img = ByteArray(Multimap.IMAGE_SIZE)
    // Treść inna niż 0xC3, żeby „wolne miejsce" było tylko tam, gdzie je wpiszemy.
    if (periodicFiller) {
        for (i in img.indices) img[i] = ((i * 31 + 7) and 0xFF).toByte()
    } else {
        var seed = 0x12345677
        for (i in img.indices) {
            seed = seed * 1103515245 + 12345
            img[i] = ((seed ushr 16) and 0xFF).toByte()
        }
    }
    // 0xC3 jest bajtem skasowanego flasha — pilnujemy, żeby nie powstał przypadkiem długi ciąg.
    for (i in img.indices) if (img[i] == 0xC3.toByte()) img[i] = 0x11

    // Punkt zaczepienia w obszarze programu.
    if (withHook) {
        hexBytes("0804F094F7F8000 0F049BC84".replace(" ", "")).copyInto(img, 0x12000)
    }

    // Procedura zapisu do EEPROM-u — sygnatura z bajtami dowolnymi, więc wypełniacze mogą być dowolne.
    if (withEe) {
        hexBytes(
            "DA0000008AF215F0C0545C9476F480AC" +
                "DA0000004D0EE7F88000F194" +
                "DA0000004D08E7F88000F19A" +
                "DA0000004D02DA000000DB00",
        ).copyInto(img, 0x13000)
    }

    // Skasowany obszar na procedurę, w obszarze programu (poniżej 0x4C000).
    if (freeRun > 0) {
        for (i in 0 until freeRun) img[0x20000 + i] = 0xC3.toByte()
    }

    // Banki kalibracji: startowy wypełniony, dwa puste. Numer banku pod przesunięciem wersji „1037366500".
    val idOffset = 0x1CB8
    for (i in 0 until Multimap.BANK_LEN) img[0x70000 + i] = ((i * 13 + 5) and 0xFF).toByte()
    img[0x70000 + idOffset] = 2 // manual
    if (emptyBanks) {
        for (i in 0 until Multimap.BANK_LEN) img[0x50000 + i] = 0xC3.toByte()
        for (i in 0 until Multimap.BANK_LEN) img[0x60000 + i] = 0xC3.toByte()
    } else {
        for (i in 0 until Multimap.BANK_LEN) img[0x50000 + i] = ((i * 17 + 3) and 0xFF).toByte()
        for (i in 0 until Multimap.BANK_LEN) img[0x60000 + i] = ((i * 19 + 9) and 0xFF).toByte()
        for (i in 0x50000 until 0x6C000) if (img[i] == 0xC3.toByte()) img[i] = 0x22
    }

    // Numer oprogramowania, żeby rozpoznanie banku trafiło w znane przesunięcie.
    "1037366500".forEachIndexed { i, c -> img[0x1A000 + i] = c.code.toByte() }

    if (seal) {
        // Pieczętujemy wszystkie granice bloków tym samym silnikiem — tak wygląda wsad fabryczny.
        val ends = ArrayList<Int>()
        var e = 0x14000
        while (e <= Multimap.IMAGE_SIZE) {
            ends.add(e)
            e += Edc15pSeal.PAGE
        }
        val layout = Edc15pSeal.Layout(ends.map { Edc15pSeal.Block(it, emptyList()) }, true, "test")
        Edc15pSeal.reseal(img, layout)
    }
    return img
}

// ------------------------------------------------------------------ pieczętowanie

private fun testSeal() {
    val img = buildImage()

    // Suma jest funkcją zawartości: ta sama zawartość daje tę samą parę słów.
    val a = Edc15pSeal.hashBlock(img, 0x14000, emptyList())
    val b = Edc15pSeal.hashBlock(img, 0x14000, emptyList())
    eq(a.toList(), b.toList(), "ta sama zawartość daje tę samą sumę")
    check(a[0] in 0..0xFFFF && a[1] in 0..0xFFFF, "obie połowy sumy są 16-bitowe: ${a.toList()}")

    // Zapieczętowany wsad musi się rozpoznać i zweryfikować.
    val layout = Edc15pSeal.derive(img)
    check(layout.complete, "układ rozpoznany (${layout.source}), bloków: ${layout.blocks.size}")
    check(layout.blocks.size >= 2, "bloków jest co najmniej dwa")
    eq(layout.blocks.last().end, 0x80000, "ostatni blok kończy się na końcu wsadu")
    eq(Edc15pSeal.verify(img, layout).size, 0, "wszystkie sumy się zgadzają")

    // Zmiana jednego bajtu psuje sumy wszystkich bloków, które go obejmują.
    img[0x30000] = (img[0x30000] + 1).toByte()
    val bad = Edc15pSeal.verify(img, layout)
    check(bad.isNotEmpty(), "zmiana bajtu psuje sumy: ${bad.size} bloków")
    check(bad.all { it.end > 0x30000 }, "i są to wyłącznie bloki obejmujące zmieniony bajt")

    // Pieczętowanie naprawia wszystko i jest idempotentne.
    val changed = Edc15pSeal.reseal(img, layout)
    check(changed > 0, "pieczętowanie przeliczyło $changed sum")
    eq(Edc15pSeal.verify(img, layout).size, 0, "po zapieczętowaniu wszystko się zgadza")
    eq(Edc15pSeal.reseal(img, layout), 0, "ponowne pieczętowanie nic nie zmienia")

    // Plik bez sensownych sum: układu nie da się rozpoznać i jest to powiedziane wprost.
    //
    // Treść musi być NIEokresowa. Plik, w którym ta sama wartość wypada pod każdą granicą 16 kB (a tak wychodzi
    // przy prostym `it * 7`, bo 7 × 0x4000 dzieli się przez 256), trafia w rozpoznanie po znaczniku i zostaje
    // uznany za rozpoznany — to udokumentowane ograniczenie tej metody, nie pomyłka portu.
    val junk = ByteArray(Multimap.IMAGE_SIZE)
    var seed = 0x12345677
    for (i in junk.indices) {
        seed = seed * 1103515245 + 12345
        junk[i] = ((seed ushr 16) and 0xFF).toByte()
    }
    val junkLayout = Edc15pSeal.derive(junk)
    check(!junkLayout.complete, "w obcym pliku układ sum nie jest rozpoznany (${junkLayout.source})")

    // Po co są pomijane przerwy: bajt WEWNĄTRZ pominiętego obszaru nie wpływa na sumę, a bajt poza nim — tak.
    // (Uwaga: samo pominięcie obszaru nie musi zmieniać wyniku. Przy tym algorytmie stan akumulatorów potrafi
    // po przejściu takiego obszaru wrócić do tej samej wartości, więc suma z pominięciem i bez bywa identyczna.
    // Tak zachowuje się oryginał i tak samo zachowuje się ten port — sprawdza to testReferenceVectors.)
    val withGap = buildImage(freeRun = 0x8000)
    val skips = listOf(intArrayOf(0x20000, 0x28000))
    val baseline = Edc15pSeal.hashBlock(withGap, 0x80000, skips)
    withGap[0x21000] = (withGap[0x21000] + 1).toByte()
    eq(
        Edc15pSeal.hashBlock(withGap, 0x80000, skips).toList(),
        baseline.toList(),
        "zmiana bajtu w pominiętym obszarze nie zmienia sumy",
    )
    withGap[0x30000] = (withGap[0x30000] + 1).toByte()
    check(
        Edc15pSeal.hashBlock(withGap, 0x80000, skips).toList() != baseline.toList(),
        "a zmiana bajtu poza nim — zmienia",
    )
}

// -------------------------------------------------------------------- rozpoznanie

private fun testAnalyze() {
    val img = buildImage()
    val a = Multimap.analyze(img)

    eq(a.softwareNumber, "1037366500", "numer oprogramowania odczytany")
    check(a.hook != null, "punkt zaczepienia znaleziony")
    eq(a.hook!!.offset, 0x12000, "pod właściwym adresem")
    check(!a.hook!!.patched, "i jest nietknięty")
    check(a.eeOffset != null, "procedura zapisu do EEPROM-u znaleziona: 0x%X".format(a.eeOffset ?: 0))
    check(a.layout.complete, "układ sum rozpoznany")
    eq(a.badBlocks.size, 0, "sumy się zgadzają")
    check(!a.installed, "multimapa jeszcze nie zainstalowana")
    check(a.freeOffset != null, "znalezione wolne miejsce na procedurę")
    check(a.installable, "czyli instalacja wchodzi w grę")
    eq(a.blocker, null, "i nie ma przeszkody: ${a.blocker}")

    // Banki: startowy wypełniony z numerem, dwa puste.
    eq(a.banks.size, 3, "trzy banki kalibracji")
    val start = a.banks.first { it.dpp == 0x3C }
    check(!start.empty, "bank startowy nie jest pusty")
    eq(start.id, 2, "jego numer to 2")
    eq(start.type, "manual", "czyli manual")
    check(a.banks.first { it.dpp == 0x34 }.empty, "bank 0x34 jest pusty")
    check(a.banks.first { it.dpp == 0x38 }.empty, "bank 0x38 jest pusty")

    // Brak punktu zaczepienia = nieobsługiwana wersja oprogramowania, powiedziane wprost.
    val noHook = Multimap.analyze(buildImage(withHook = false))
    check(noHook.hook == null, "bez sygnatury nie ma punktu zaczepienia")
    check(!noHook.installable, "więc instalacja nie wchodzi w grę")
    check(noHook.blocker!!.contains("nie jest obsługiwana"), "powód: ${noHook.blocker}")

    // Brak rozpoznanego układu sum też blokuje instalację.
    val noSeal = Multimap.analyze(buildImage(seal = false, periodicFiller = false))
    check(!noSeal.layout.complete, "bez sum układ nierozpoznany")
    check(noSeal.blocker!!.contains("sum kontrolnych"), "powód: ${noSeal.blocker}")
}

// --------------------------------------------------------------------- instalacja

private fun testInstall() {
    val img = buildImage()
    val before = img.copyOf()

    val r = Multimap.install(img, Multimap.Options(profile = Multimap.Profile.Clutch, persist = true))
    check(r.stubOffset >= 0x10000, "procedura trafiła w obszar programu: 0x%X".format(r.stubOffset))
    eq(r.hookOffset, 0x12000, "przekierowany został właściwy skok")
    eq(r.target, r.stubOffset + Multimap.FLASH_BASE, "adres skoku to adres procesora procedury")
    check(r.checksumsChanged > 0, "wsad został zapieczętowany: ${r.checksumsChanged} sum")
    eq(r.profile, Multimap.Profile.Clutch, "profil zapisany w wyniku")
    check(r.persist, "z zapamiętywaniem wyboru")
    check(!img.contentEquals(before), "wsad się zmienił")

    // Skok musi być instrukcją CALLS pod adres procedury.
    eq(img[r.hookOffset].toInt() and 0xFF, 0xDA, "pierwszy bajt skoku to CALLS")
    val target = ((img[r.hookOffset + 1].toInt() and 0xFF) shl 16) or
        (img[r.hookOffset + 2].toInt() and 0xFF) or
        ((img[r.hookOffset + 3].toInt() and 0xFF) shl 8)
    eq(target, r.target, "i wskazuje na procedurę")

    // Po instalacji wsad jest zapieczętowany i rozpoznawany jako zainstalowany.
    val layout = Edc15pSeal.derive(img)
    check(layout.complete, "układ nadal rozpoznany")
    eq(Edc15pSeal.verify(img, layout).size, 0, "i sumy się zgadzają")

    val a = Multimap.analyze(img)
    check(a.installed, "rozpoznana jako zainstalowana")
    eq(a.profile, Multimap.Profile.Clutch, "z właściwym profilem")
    eq(a.stubOffset, r.stubOffset, "pod właściwym adresem")
    eq(a.vinGate, "usunięta", "bramka VIN jest usunięta — bez tego procedura nie ruszy w innym aucie")
    check(!a.installable, "druga instalacja nie wchodzi w grę")

    // Druga instalacja jest odmawiana i nie zmienia pliku.
    val afterFirst = img.copyOf()
    var refused = false
    try {
        Multimap.install(img)
    } catch (e: Multimap.MultimapException) {
        refused = true
        check(e.message!!.contains("już zainstalowana"), "powód odmowy: ${e.message}")
    }
    check(refused, "druga instalacja odmówiona")
    check(img.contentEquals(afterFirst), "i nie zmieniła ani jednego bajtu")
}

private fun testInstallRefusals() {
    // Brak punktu zaczepienia.
    run {
        val img = buildImage(withHook = false)
        val copy = img.copyOf()
        var why: String? = null
        try {
            Multimap.install(img)
        } catch (e: Multimap.MultimapException) {
            why = e.message
        }
        check(why != null && why.contains("punktu zaczepienia"), "odmowa bez punktu zaczepienia: $why")
        check(img.contentEquals(copy), "i plik nietknięty")
    }

    // Nierozpoznany układ sum.
    run {
        val img = buildImage(seal = false, periodicFiller = false)
        val copy = img.copyOf()
        var why: String? = null
        try {
            Multimap.install(img)
        } catch (e: Multimap.MultimapException) {
            why = e.message
        }
        check(why != null && why.contains("sum kontrolnych"), "odmowa bez rozpoznanych sum: $why")
        check(img.contentEquals(copy), "i plik nietknięty")
    }

    // Brak procedury zapisu do EEPROM-u przy włączonym zapamiętywaniu.
    run {
        val img = buildImage(withEe = false)
        val copy = img.copyOf()
        var why: String? = null
        try {
            Multimap.install(img, Multimap.Options(persist = true))
        } catch (e: Multimap.MultimapException) {
            why = e.message
        }
        check(why != null && why.contains("EEPROM"), "odmowa bez procedury zapisu: $why")
        check(img.contentEquals(copy), "i plik nietknięty")

        // Ten sam plik z wyłączonym zapamiętywaniem instaluje się bez przeszkód.
        val ok = Multimap.install(img, Multimap.Options(persist = false))
        check(!ok.persist, "bez zapamiętywania wyboru")
        check(ok.checksumsChanged > 0, "i wsad zapieczętowany")
    }

    // Za mało wolnego miejsca.
    //
    // Potrzebny jest do tego wsad z zapełnionymi bankami: pusty bank kalibracji to kilkadziesiąt kilobajtów
    // skasowanego flasha, więc dopóki jakikolwiek bank jest pusty, miejsce na procedurę ZAWSZE się znajdzie
    // (oryginał zachowuje się tak samo — woli obszar programu, ale pusty bank przyjmie).
    run {
        val img = buildImage(freeRun = 0x80, emptyBanks = false)
        val copy = img.copyOf()
        var why: String? = null
        try {
            Multimap.install(img)
        } catch (e: Multimap.MultimapException) {
            why = e.message
        }
        check(why != null && why.contains("skasowanego obszaru"), "odmowa przy braku miejsca: $why")
        check(img.contentEquals(copy), "i plik nietknięty")
    }

    // Zły rozmiar pliku.
    run {
        val img = ByteArray(0x40000)
        val copy = img.copyOf()
        var why: String? = null
        try {
            Multimap.install(img)
        } catch (e: Multimap.MultimapException) {
            why = e.message
        }
        check(why != null && why.contains("512 kB"), "odmowa przy złym rozmiarze: $why")
        check(img.contentEquals(copy), "i plik nietknięty")
    }
}

private fun testProfiles() {
    // Każdy profil instaluje swoją procedurę i daje się rozpoznać z powrotem.
    for (p in Multimap.Profile.values()) {
        val img = buildImage()
        val r = Multimap.install(img, Multimap.Options(profile = p, persist = p == Multimap.Profile.Clutch))
        eq(r.profile, p, "profil ${p.label} zainstalowany")
        val a = Multimap.analyze(img)
        check(a.installed, "profil ${p.label} rozpoznany po instalacji")
        // „Hamulec + pełny gaz" i wariant z cudzego wsadu dzielą rozpoznanie, bo to ta sama rodzina.
        check(a.profile != null, "profil ${p.label} ma nazwę po rozpoznaniu: ${a.profile?.label}")
        val layout = Edc15pSeal.derive(img)
        eq(Edc15pSeal.verify(img, layout).size, 0, "i wsad jest zapieczętowany po profilu ${p.label}")
    }

    // Obroty pokazywane obrotomierzem trafiają w swoje miejsca.
    val stub = Multimap.buildStub(0x81000, Multimap.Options(tacho = intArrayOf(4000, 8000, 12000)))
    eq(stub.size, 676, "procedura ma 676 bajtów")
    eq((stub[0x220 + 2].toInt() and 0xFF) or ((stub[0x220 + 3].toInt() and 0xFF) shl 8), 4000, "obroty banku 0x34")
    eq((stub[0x22C + 2].toInt() and 0xFF) or ((stub[0x22C + 3].toInt() and 0xFF) shl 8), 8000, "obroty banku 0x38")
    eq((stub[0x232 + 2].toInt() and 0xFF) or ((stub[0x232 + 3].toInt() and 0xFF) shl 8), 12000, "obroty banku 0x3C")

    // Bramka VIN jest zawsze usuwana, a jej ciało wyzerowane.
    eq(stub[0x54].toInt() and 0xFF, 0xE7, "bramka VIN podmieniona")
    check((0x5C until 0x156).all { stub[it] == 0.toByte() }, "a jej ciało wyzerowane")

    // Bez zapamiętywania procedura nie woła zapisu do EEPROM-u.
    val noPersist = Multimap.buildStub(null, Multimap.Options(persist = false))
    eq(noPersist[0x1A].toInt() and 0xFF, 0x0D, "zapis w EEPROM-ie wyłączony")

    // Bez obrotomierza wstawiony jest skok omijający wskazanie.
    val noGauge = Multimap.buildStub(0x81000, Multimap.Options(gauge = false))
    eq(noGauge[0x292].toInt() and 0xFF, 0x0D, "wskazanie obrotomierzem omijane")
}

private fun testCloneBanks() {
    val img = buildImage()

    // Bank startowy do dwóch pustych.
    val log = Multimap.cloneBank(img, 0x3C, listOf(0x34, 0x38), overwrite = false)
    eq(log.size, 2, "skopiowany do dwóch banków")
    check(log.all { it.contains("wypełniony pusty") }, "oba były puste: $log")

    val a = Multimap.analyze(img)
    check(a.banks.none { it.empty }, "po skopiowaniu żaden bank nie jest pusty")
    // Zawartość musi się zgadzać bajt w bajt poza samym numerem banku.
    val idOff = Multimap.blockIdOffset
    var same = true
    for (i in 0 until Multimap.BANK_LEN) {
        if (i == idOff) continue
        if (img[0x50000 + i] != img[0x70000 + i]) {
            same = false
            break
        }
    }
    check(same, "zawartość banku skopiowana bajt w bajt")

    // Zajęty bank bez zgody na nadpisanie: odmowa.
    var refused = false
    try {
        Multimap.cloneBank(img, 0x3C, listOf(0x34), overwrite = false)
    } catch (e: Multimap.MultimapException) {
        refused = true
        check(e.message!!.contains("nadpisanie"), "powód odmowy: ${e.message}")
    }
    check(refused, "nadpisanie zajętego banku wymaga zgody")

    // Ze zgodą przechodzi.
    val log2 = Multimap.cloneBank(img, 0x3C, listOf(0x34), overwrite = true)
    check(log2.single().contains("NADPISANY"), "i wtedy mówi wprost, że nadpisał: $log2")

    // Pusty bank źródłowy: odmowa.
    val empty = buildImage()
    for (i in 0 until Multimap.BANK_LEN) empty[0x70000 + i] = 0xC3.toByte()
    var srcRefused = false
    try {
        Multimap.cloneBank(empty, 0x3C, listOf(0x34), overwrite = true)
    } catch (e: Multimap.MultimapException) {
        srcRefused = true
        check(e.message!!.contains("pusty"), "powód: ${e.message}")
    }
    check(srcRefused, "pusty bank źródłowy jest odmawiany")
}

private fun testStripVin() {
    // Na wsadzie bez multimapy: odmowa.
    val clean = buildImage()
    var refused = false
    try {
        Multimap.stripVin(clean)
    } catch (e: Multimap.MultimapException) {
        refused = true
        check(e.message!!.contains("nie ma zainstalowanej"), "powód: ${e.message}")
    }
    check(refused, "usuwanie bramki VIN bez multimapy jest odmawiane")

    // Po instalacji bramka jest już usunięta, więc ponowne usunięcie niczego nie psuje.
    val img = buildImage()
    Multimap.install(img, Multimap.Options(profile = Multimap.Profile.Clutch))
    val changed = Multimap.stripVin(img)
    check(changed >= 0, "usunięcie bramki przeliczyło $changed sum")
    eq(Multimap.analyze(img).vinGate, "usunięta", "bramka nadal usunięta")
    val layout = Edc15pSeal.derive(img)
    eq(Edc15pSeal.verify(img, layout).size, 0, "i wsad został zapieczętowany")
}

/**
 * Porównanie z oryginałem.
 *
 * Wartości niżej pochodzą z **uruchomienia oryginalnego kodu** (`web/mm_core.js` z projektu ECU tuner) w Node
 * na dokładnie tym samym wsadzie, który buduje [buildImage]. Jeśli ten port liczy choćby o bit inaczej, te
 * asercje puszczą — razem z sumą SHA-256 całego wsadu po instalacji, która łapie każdy przestawiony bajt.
 */
private fun testReferenceVectors() {
    val img = buildImage()

    eq(
        Edc15pSeal.hashBlock(img, 0x14000, emptyList()).toList(),
        listOf(0x95B7, 0x3217),
        "suma bloku 0x14000 zgodna z oryginałem",
    )
    eq(
        Edc15pSeal.hashBlock(img, 0x80000, emptyList()).toList(),
        listOf(0x99E6, 0xBB2B),
        "suma bloku 0x80000 zgodna z oryginałem",
    )
    eq(
        Edc15pSeal.hashBlock(img, 0x80000, listOf(intArrayOf(0x20000, 0x28000))).toList(),
        listOf(0x99E6, 0xBB2B),
        "i to samo z pominiętym obszarem — tak samo jak oryginał",
    )

    val layout = Edc15pSeal.derive(img)
    eq(layout.source, "derived", "układ rozpoznany tą samą drogą co w oryginale")
    eq(layout.blocks.size, 28, "tyle samo bloków co w oryginale")
    eq(layout.blocks.first().end, 0x14000, "pierwszy blok")
    eq(layout.blocks.last().end, 0x80000, "ostatni blok")

    val a = Multimap.analyze(img)
    eq(a.hook?.offset, 0x12000, "punkt zaczepienia tam, gdzie u oryginału")
    eq(a.eeOffset, 0x13000, "procedura zapisu do EEPROM-u tam, gdzie u oryginału")
    eq(a.freeOffset, 0x20000, "wolne miejsce wskazane tak samo")

    val r = Multimap.install(img, Multimap.Options(profile = Multimap.Profile.Clutch, persist = true))
    eq(r.stubOffset, 0x20000, "procedura wstawiona pod ten sam adres")
    eq(r.hookOffset, 0x12000, "ten sam skok przekierowany")
    eq(r.target, 0xA0000, "ten sam adres docelowy")
    eq(r.checksumsChanged, 2, "tyle samo sum przeliczonych")

    // Najmocniejsze sprawdzenie: cały wsad po instalacji musi być identyczny bajt w bajt.
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(img)
    val hex = digest.joinToString("") { "%02x".format(it) }
    eq(
        hex,
        "bbd30690b8aff9b52c8158c1ef038820ad4fe4e543473d1240bf872e4cbd5221",
        "wsad po instalacji identyczny bajt w bajt z wynikiem oryginału",
    )
}

fun main() {
    testSeal()
    testReferenceVectors()
    testAnalyze()
    testInstall()
    testInstallRefusals()
    testProfiles()
    testCloneBanks()
    testStripVin()
    println("MultimapSelfTest OK ($checks sprawdzeń)")
}
