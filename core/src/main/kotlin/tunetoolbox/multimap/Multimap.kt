package tunetoolbox.multimap

/**
 * Multimapa: przełącznik 2–3 zestawów map w samym sterowniku EDC15P.
 *
 * Port z projektu ECU tuner (`web/mm_core.js`, MIT).
 *
 * # Co to jest i czym się różni od wszystkiego innego w tej aplikacji
 *
 * Każda inna operacja na wsadzie zmienia **dane** — wartości w mapach, bajt przełącznika, sumę kontrolną. Ta
 * jedna **dokłada do oprogramowania sterownika własną procedurę** i przekierowuje do niej jeden skok w kodzie
 * fabrycznym. Od tej chwili sterownik przy każdym starcie wykonuje kod, którego producent tam nie umieścił.
 *
 * Działa to tak: EDC15P trzyma do trzech banków kalibracji ([CODEBLOCKS]). Fabrycznie czyta zawsze ten sam.
 * Doklejona procedura sprawdza stan przełącznika w aucie (sprzęgło i tempomat, albo hamulec i gaz — zależnie
 * od profilu) i przestawia rejestr wskazujący bank, więc silnik zaczyna liczyć z innego zestawu map.
 * Opcjonalnie zapisuje wybór w EEPROM-ie i pokazuje numer mapy obrotomierzem.
 *
 * # Na czym to było sprawdzone — i na czym nie
 *
 * W projekcie źródłowym: **na stanowisku, na jednej wersji oprogramowania (1037366500)**. Strukturalnie
 * (instalacja, zapieczętowanie, weryfikacja) przechodzi na 39 z 40 przebadanych numerów części, ale
 * **uruchomienia na innych wersjach nikt nie potwierdził**. Ten port nie był uruchomiony na żadnym
 * sterowniku — ani razu.
 *
 * To nie jest ostrzeżenie dla formalności. Procedura dla złej wersji oprogramowania wykona się w kontekście,
 * którego nie zna; najłagodniejszy skutek to sterownik, który nie wstaje.
 *
 * # Czego ten kod pilnuje, zanim cokolwiek zapisze
 *
 * [install] odmawia, gdy: plik nie ma 512 kB, układ sum kontrolnych nie został rozpoznany, nie ma sygnatury
 * punktu zaczepienia (czyli ta wersja oprogramowania jest nieobsługiwana), multimapa już jest zainstalowana,
 * nie ma procedury zapisu do EEPROM-u (gdy wybrano zapis), bajty punktu zaczepienia nie zgadzają się co do
 * jednego, albo nie ma dość miejsca w skasowanym obszarze. Przy każdej z tych odmów nie zapisuje **ani jednego
 * bajtu**.
 */
object Multimap {

    /** Flash mapuje się w przestrzeń procesora pod tym adresem. */
    const val FLASH_BASE = 0x80000

    /** Multimapa dotyczy wyłącznie pełnego odczytu 512 kB. */
    const val IMAGE_SIZE = 0x80000

    /** Długość banku kalibracji. */
    const val BANK_LEN = 0xC000

    /** Bank kalibracji: rejestr DPP, położenie w pliku i rola. */
    class CodeBlock(val name: String, val dpp: Int, val offset: Int, val note: String)

    val CODEBLOCKS = listOf(
        CodeBlock("cb1", 0x3C, 0x70000, "bank startowy — na nim sterownik wstaje"),
        CodeBlock("cb2", 0x34, 0x50000, "zestaw dodatkowy"),
        CodeBlock("cb3", 0x38, 0x60000, "zestaw dodatkowy"),
    )

    /** Co znaczy numer banku: 1 = automat, 2 = manual, 3 = napęd na cztery koła. */
    val BLOCK_TYPES = mapOf(1 to "automat", 2 to "manual", 3 to "4x4")

    /**
     * Gdzie w banku leży jego numer — zależnie od wersji oprogramowania. Gdy wersji nie ma na liście,
     * sprawdzane są obie znane pozycje i wygrywa ta, która daje sensowne numery.
     */
    private val BLOCK_ID_OFFSETS = mapOf(
        "1037360018" to 0x1B62,
        "1037360763" to 0x1B62,
        "1037366500" to 0x1CB8,
    )

    /** Punkt zaczepienia: miejsce w kodzie fabrycznym, które zostaje zamienione na skok do procedury. */
    const val HOOK_SIG = "08 04 F0 94 F7 F8 ?? ?? F0 49 BC 84"

    /** To samo miejsce po instalacji — zaczyna się instrukcją `CALLS`. */
    private const val HOOK_SIG_PATCHED = "DA ?? ?? ?? F7 F8 ?? ?? F0 49 BC 84"

    /** Procedura zapisu do EEPROM-u, potrzebna, żeby wybór mapy przeżył wyłączenie zapłonu. */
    private const val EE_SIG =
        "DA ?? ?? ?? 8A F2 15 F0 C0 54 5C 94 76 F4 80 AC " +
            "DA ?? ?? ?? 4D 0E E7 F8 80 00 F1 94 " +
            "DA ?? ?? ?? 4D 08 E7 F8 80 00 F1 9A " +
            "DA ?? ?? ?? 4D 02 DA ?? ?? ?? DB 00"

    /** Który przełącznik czyta doklejona procedura. */
    enum class Profile(val id: String, val label: String, val description: String) {
        Clutch(
            "clutch",
            "Sprzęgło + tempomat (GRA SET)",
            "Jedyny profil z zapisem wyboru w EEPROM-ie i pokazaniem numeru mapy obrotomierzem. " +
                "Wymaga znalezienia procedury zapisu do EEPROM-u.",
        ),
        Brake(
            "brake",
            "Hamulec + pełny gaz",
            "Blokada przez pierwsze pięć sekund po starcie. Bez zapisu w EEPROM-ie: po wyłączeniu zapłonu " +
                "wraca bank startowy.",
        ),
        ClutchSet(
            "clutchset",
            "Sprzęgło + SET (wariant prosty)",
            "Wyjęty z gotowego wsadu. Bez zapisu w EEPROM-ie i bez obrotomierza.",
        ),
    }

    class MultimapException(message: String) : Exception(message)

    // ------------------------------------------------------------------ rozpoznanie

    /** Znaleziony punkt zaczepienia. */
    class Hook(val offset: Int, val patched: Boolean, val target: Int?)

    /** Co w tym pliku jest, z punktu widzenia multimapy. */
    class Analysis(
        val partNumber: String?,
        val softwareNumber: String?,
        val hook: Hook?,
        /** Przesunięcie procedury zapisu do EEPROM-u w pliku; null, gdy nie znaleziono. */
        val eeOffset: Int?,
        val banks: List<BankInfo>,
        val layout: Edc15pSeal.Layout,
        val badBlocks: List<Edc15pSeal.BadBlock>,
        /** Czy multimapa już jest zainstalowana. */
        val installed: Boolean,
        /** Gdzie leży doklejona procedura; null, gdy nie ma. */
        val stubOffset: Int?,
        val profile: Profile?,
        /** Stan bramki VIN w zainstalowanej procedurze: `usunięta`, `obecna` albo null. */
        val vinGate: String?,
        /** Największy wolny, skasowany obszar, w którym zmieściłaby się procedura. */
        val freeOffset: Int?,
    ) {
        /** Czy instalacja w ogóle wchodzi w grę — bez sprawdzania, czy się uda. */
        val installable: Boolean
            get() = !installed && hook != null && layout.complete

        /** Czemu instalacja nie wchodzi w grę; null, gdy wchodzi. */
        val blocker: String?
            get() = when {
                installed -> "Multimapa jest już zainstalowana w tym pliku."
                hook == null ->
                    "Nie znalazłem punktu zaczepienia — ta wersja oprogramowania nie jest obsługiwana. " +
                        "Procedury nie ma gdzie podpiąć i aplikacja nie będzie zgadywać miejsca."
                !layout.complete ->
                    "Nie rozpoznałem układu sum kontrolnych tego pliku. Bez tego nie da się go po instalacji " +
                        "zapieczętować, a wsad z błędnymi sumami sterownik odrzuci."
                else -> null
            }
    }

    /** Stan jednego banku kalibracji. */
    class BankInfo(
        val name: String,
        val dpp: Int,
        val offset: Int,
        val note: String,
        /** Numer banku z pliku (1–3); null, gdy nieodczytany. */
        val id: Int?,
        val type: String?,
        /** Czy bank jest pusty (prawie same bajty skasowane). */
        val empty: Boolean,
        /** Udział bajtów skasowanych, w procentach. */
        val erasedPercent: Double,
    ) {
        val label: String
            get() = when {
                id != null -> "bank $id (${type ?: "nieznany"})"
                empty -> "pusty"
                else -> name
            }
    }

    /** Numery części i oprogramowania wyczytane z pliku. */
    fun softwareId(image: ByteArray): Pair<String?, String?> {
        val text = StringBuilder(image.size)
        for (b in image) text.append(((b.toInt() and 0xFF).toChar()))
        val s = text.toString()
        val part = Regex("(0\\d{2}9060\\d{2,3}[A-Z]{0,2})\\s+\\d,\\dl").find(s)?.groupValues?.getOrNull(1)
        val sw = Regex("1037\\d{6}").find(s)?.value
        return part to sw
    }

    /** Numery banków odczytane z pliku. */
    fun blockIds(image: ByteArray): Map<Int, Int> {
        val sw = softwareId(image).second
        val offsets = BLOCK_ID_OFFSETS[sw]?.let { listOf(it) } ?: listOf(0x1B62, 0x1CB8)
        var best: Map<Int, Int> = emptyMap()
        var bestOffset = offsets.first()
        for (off in offsets) {
            val byDpp = LinkedHashMap<Int, Int>()
            for (c in CODEBLOCKS) {
                val at = c.offset + off
                if (at >= image.size) continue
                val b = image[at].toInt() and 0xFF
                if (b in 1..3) byDpp[c.dpp] = b
            }
            if (byDpp.size > best.size) {
                best = byDpp
                bestOffset = off
            }
        }
        blockIdOffset = bestOffset
        return best
    }

    /** Przesunięcie numeru banku użyte przy ostatnim [blockIds]. */
    var blockIdOffset: Int = 0x1B62
        private set

    /** Czy bank jest pusty: co najmniej 98 % bajtów to 0xC3 albo 0xFF. */
    fun bankEmpty(image: ByteArray, offset: Int): Boolean {
        if (offset + BANK_LEN > image.size) return true
        var erased = 0
        for (i in 0 until BANK_LEN) {
            val v = image[offset + i].toInt() and 0xFF
            if (v == 0xC3 || v == 0xFF) erased++
        }
        return erased >= 0.98 * BANK_LEN
    }

    private fun bankInfo(image: ByteArray): List<BankInfo> {
        val ids = blockIds(image)
        return CODEBLOCKS.map { c ->
            var erased = 0
            if (c.offset + BANK_LEN <= image.size) {
                for (i in 0 until BANK_LEN) {
                    val v = image[c.offset + i].toInt() and 0xFF
                    if (v == 0xC3 || v == 0xFF) erased++
                }
            }
            val id = ids[c.dpp]
            BankInfo(
                name = c.name,
                dpp = c.dpp,
                offset = c.offset,
                note = c.note,
                id = id,
                type = id?.let { BLOCK_TYPES[it] },
                empty = erased >= 0.98 * BANK_LEN,
                erasedPercent = if (BANK_LEN > 0) 100.0 * erased / BANK_LEN else 0.0,
            )
        }
    }

    /** Szuka punktu zaczepienia — najpierw nietkniętego, potem już podpiętego. */
    fun findHook(image: ByteArray): Hook? {
        val plain = find(image, HOOK_SIG, 0, 0x7C000, 1)
        if (plain.isNotEmpty()) return Hook(plain[0], patched = false, target = null)
        val patched = find(image, HOOK_SIG_PATCHED, 0, 0x7C000, 1)
        if (patched.isNotEmpty() && (image[patched[0]].toInt() and 0xFF) == 0xDA) {
            val o = patched[0]
            val target = ((image[o + 1].toInt() and 0xFF) shl 16) or
                (image[o + 2].toInt() and 0xFF) or
                ((image[o + 3].toInt() and 0xFF) shl 8)
            return Hook(o, patched = true, target = target)
        }
        return null
    }

    /** Szuka procedury zapisu do EEPROM-u. */
    fun findEepromWrite(image: ByteArray): Int? = find(image, EE_SIG, 0, 0x7C000, 1).firstOrNull()

    /**
     * Szuka wolnego, skasowanego miejsca na procedurę.
     *
     * Preferowany jest obszar poniżej 0x4C000 — czyli program, nie kalibracja — żeby procedura nie wylądowała w
     * banku, który multimapa będzie przełączać.
     *
     * **Czego trzeba przy tym pilnować:** gdy w obszarze programu nie ma miejsca, procedura trafi do pustego
     * banku kalibracji, bo pusty bank to kilkadziesiąt kilobajtów skasowanego flasha. Taki bank jest potem
     * naturalnym celem kopiowania ([cloneBank]) — a skopiowanie banku NA procedurę ją zamaże i sterownik
     * skoczy w nieswoje dane. Dlatego banki kopiuje się **przed** instalacją, nie po.
     */
    fun findFree(image: ByteArray, size: Int, avoid: List<IntArray> = emptyList()): Int? {
        val runs = ArrayList<IntArray>()
        var i = 0x10000
        val end = minOf(0x7C000, image.size)
        while (i < end) {
            if ((image[i].toInt() and 0xFF) == 0xC3) {
                var j = i
                while (j < end && (image[j].toInt() and 0xFF) == 0xC3) j++
                if (j - i >= size) runs.add(intArrayOf(i, j))
                i = j
            } else {
                i++
            }
        }
        fun overlaps(a: Int, b: Int) = avoid.any { !(b <= it[0] || a >= it[1]) }
        var candidates = runs.filter { it[1] <= 0x4C000 && !overlaps(it[0], it[1]) }
        if (candidates.isEmpty()) {
            candidates = runs.filter { (it[1] <= 0x50000 || it[0] >= 0x7C000) && !overlaps(it[0], it[1]) }
        }
        if (candidates.isEmpty()) candidates = runs
        if (candidates.isEmpty()) return null
        val best = candidates.maxByOrNull { it[1] - it[0] }!!
        var a = (best[0] + 0xFF) and 0xFF.inv()
        if (a + size > best[1]) a = best[0] + (best[0] and 1)
        return a
    }

    private fun stubPresent(image: ByteArray, at: Int, stub: ByteArray): Boolean {
        if (at < 0 || at + 8 > image.size) return false
        for (i in 0 until 8) if (image[at + i] != stub[i]) return false
        return true
    }

    /** Co w tym pliku jest, z punktu widzenia multimapy. */
    fun analyze(image: ByteArray): Analysis {
        val (part, sw) = softwareId(image)
        val hook = findHook(image)
        val ee = findEepromWrite(image)
        val layout = Edc15pSeal.derive(image)
        val bad = if (layout.complete) Edc15pSeal.verify(image, layout) else emptyList()

        var installed = false
        var stubOffset: Int? = null
        var profile: Profile? = null
        var vinGate: String? = null

        if (hook != null && hook.patched && hook.target != null) {
            val so = hook.target - FLASH_BASE
            when {
                stubPresent(image, so, MultimapStubs.BRAKE2_STUB) -> {
                    installed = true; stubOffset = so; profile = Profile.Brake
                }
                stubPresent(image, so, MultimapStubs.BRAKE_STUB) -> {
                    installed = true; stubOffset = so; profile = Profile.Brake
                }
                stubPresent(image, so, MultimapStubs.CLUTCHSET_STUB) -> {
                    installed = true; stubOffset = so; profile = Profile.ClutchSet
                }
                stubPresent(image, so, MultimapStubs.STUB) -> {
                    installed = true
                    stubOffset = so
                    profile = Profile.Clutch
                    vinGate = if (matches(image, so + MultimapStubs.OFF_VIN_GATE, MultimapStubs.VIN_GATE_PATCH))
                        "usunięta" else "obecna"
                }
            }
        }

        val free = if (!installed) {
            findFree(
                image,
                MultimapStubs.STUB.size,
                if (hook != null) listOf(intArrayOf(hook.offset, hook.offset + 12)) else emptyList(),
            )
        } else {
            null
        }

        return Analysis(
            partNumber = part,
            softwareNumber = sw,
            hook = hook,
            eeOffset = ee,
            banks = bankInfo(image),
            layout = layout,
            badBlocks = bad,
            installed = installed,
            stubOffset = stubOffset,
            profile = profile,
            vinGate = vinGate,
            freeOffset = free,
        )
    }

    // -------------------------------------------------------------------- instalacja

    /** Co ma robić doklejona procedura. */
    class Options(
        val profile: Profile = Profile.Clutch,
        /** Czy zapisywać wybór w EEPROM-ie (tylko profil [Profile.Clutch]). */
        val persist: Boolean = true,
        /** Czy pokazywać numer mapy obrotomierzem (tylko profil [Profile.Clutch]). */
        val gauge: Boolean = true,
        /**
         * Obroty pokazywane dla banków 0x34 / 0x38 / 0x3C.
         *
         * Zegary dzielą wartość z magistrali przez cztery, więc pokazanie 1000, 2000 i 3000 obr/min wymaga
         * wpisania 4000, 8000 i 12000.
         */
        val tacho: IntArray = intArrayOf(4000, 8000, 12000),
    )

    /** Wynik instalacji. */
    class InstallResult(
        /** Gdzie trafiła procedura. */
        val stubOffset: Int,
        /** Który skok został przekierowany. */
        val hookOffset: Int,
        /** Adres procesora, pod który skacze. */
        val target: Int,
        /** Ile sum kontrolnych zostało przeliczonych. */
        val checksumsChanged: Int,
        val profile: Profile,
        val persist: Boolean,
    )

    /**
     * Buduje procedurę profilu [Profile.Clutch] wedle opcji.
     *
     * Bramka VIN jest **zawsze** usuwana, a jej ciało wyzerowane: w źródłowym bloku kodu procedura przerywała
     * działanie, gdy VIN nie zgadzał się z tym, dla którego ją zrobiono. Bez tej podmiany procedura nie
     * zadziałałaby w żadnym innym aucie.
     */
    fun buildStub(eepromWriteCpuAddress: Int?, options: Options): ByteArray {
        val s = MultimapStubs.STUB.copyOf()
        if (options.persist) {
            if (eepromWriteCpuAddress == null) {
                throw MultimapException("Brak adresu procedury zapisu do EEPROM-u.")
            }
            callsBytes(eepromWriteCpuAddress).copyInto(s, MultimapStubs.OFF_EE_CALLS)
        }
        MultimapStubs.VIN_GATE_PATCH.copyInto(s, MultimapStubs.OFF_VIN_GATE)
        for (i in MultimapStubs.VIN_BLOCK[0] until MultimapStubs.VIN_BLOCK[1]) s[i] = 0
        if (!options.persist) s[MultimapStubs.OFF_NOPERSIST] = 0x0D
        if (!options.gauge) MultimapStubs.GAUGE_OFF_PATCH.copyInto(s, MultimapStubs.OFF_GAUGE)
        val tacho = options.tacho
        listOf(0x34, 0x38, 0x3C).forEachIndexed { k, dpp ->
            val v = tacho.getOrElse(k) { 0 }
            val o = MultimapStubs.OFF_TACHO.getValue(dpp)
            s[o + 2] = (v and 0xFF).toByte()
            s[o + 3] = ((v ushr 8) and 0xFF).toByte()
        }
        return s
    }

    /**
     * Instaluje multimapę w [image], **w miejscu**, i pieczętuje wsad.
     *
     * Każdy warunek sprawdzany jest **przed** pierwszym zapisem, więc odmowa zostawia plik nietknięty.
     *
     * @throws MultimapException z powodem, gdy instalacja nie jest możliwa.
     */
    fun install(image: ByteArray, options: Options = Options()): InstallResult {
        if (image.size != IMAGE_SIZE) {
            throw MultimapException(
                "To nie jest pełny odczyt EDC15P (512 kB) — multimapa dotyczy tylko takiego pliku.",
            )
        }
        val layout = Edc15pSeal.derive(image)
        if (!layout.complete) {
            throw MultimapException(
                "Nie rozpoznałem układu sum kontrolnych tego pliku, więc nie dałoby się go po instalacji " +
                    "zapieczętować. Odmawiam zapisu.",
            )
        }
        val hook = findHook(image)
            ?: throw MultimapException(
                "Nie znalazłem punktu zaczepienia — ta wersja oprogramowania nie jest obsługiwana.",
            )
        if (hook.patched) {
            throw MultimapException("Multimapa jest już zainstalowana w tym pliku.")
        }

        val ee = findEepromWrite(image)
        val wantPersist = options.persist && options.profile == Profile.Clutch
        if (ee == null && wantPersist) {
            throw MultimapException(
                "Nie znalazłem procedury zapisu do EEPROM-u, więc wybór mapy nie przeżyłby wyłączenia " +
                    "zapłonu. Wyłącz zapamiętywanie albo wybierz inny profil.",
            )
        }

        val stub = when (options.profile) {
            Profile.Brake -> MultimapStubs.BRAKE2_STUB.copyOf()
            Profile.ClutchSet -> MultimapStubs.CLUTCHSET_STUB.copyOf()
            Profile.Clutch -> buildStub(ee?.plus(FLASH_BASE), options)
        }

        val free = findFree(image, stub.size, listOf(intArrayOf(hook.offset, hook.offset + 12)))
            ?: throw MultimapException(
                "W tym pliku nie ma skasowanego obszaru na ${stub.size} bajtów procedury.",
            )

        // Ostatnie sprawdzenie tuż przed zapisem: bajty punktu zaczepienia co do jednego.
        val expected = intArrayOf(0x08, 0x04, 0xF0, 0x94)
        for (i in 0 until 4) {
            if ((image[hook.offset + i].toInt() and 0xFF) != expected[i]) {
                throw MultimapException("Bajty punktu zaczepienia nie zgadzają się — odmawiam zapisu.")
            }
        }

        stub.copyInto(image, free)
        val target = free + FLASH_BASE
        callsBytes(target).copyInto(image, hook.offset)
        val changed = Edc15pSeal.reseal(image, layout)

        return InstallResult(
            stubOffset = free,
            hookOffset = hook.offset,
            target = target,
            checksumsChanged = changed,
            profile = options.profile,
            persist = wantPersist,
        )
    }

    /**
     * Usuwa bramkę VIN z już zainstalowanej procedury (gdy wsad pochodzi od kogoś innego) i pieczętuje plik.
     *
     * @throws MultimapException gdy multimapy nie ma albo procedura jest innego profilu.
     */
    fun stripVin(image: ByteArray): Int {
        val hook = findHook(image)
        if (hook == null || !hook.patched || hook.target == null) {
            throw MultimapException("W tym pliku nie ma zainstalowanej multimapy.")
        }
        val so = hook.target - FLASH_BASE
        if (!stubPresent(image, so, MultimapStubs.STUB)) {
            throw MultimapException(
                "Pod adresem skoku nie leży procedura profilu „sprzęgło + GRA SET” — bramki VIN nie ma " +
                    "w pozostałych profilach.",
            )
        }
        MultimapStubs.VIN_GATE_PATCH.copyInto(image, so + MultimapStubs.OFF_VIN_GATE)
        for (i in MultimapStubs.VIN_BLOCK[0] until MultimapStubs.VIN_BLOCK[1]) image[so + i] = 0
        val layout = Edc15pSeal.derive(image)
        return if (layout.complete) Edc15pSeal.reseal(image, layout) else 0
    }

    /**
     * Kopiuje bank kalibracji do pozostałych banków — żeby multimapa miała co przełączać.
     *
     * Bez tego przełącznik przestawia sterownik na bank, w którym stoi skasowany flash, i silnik nie zapali.
     *
     * @param overwrite czy wolno nadpisać bank, w którym już coś jest.
     * @return opis tego, co zrobiono, jedna linia na bank.
     * @throws MultimapException gdy bank źródłowy jest pusty albo docelowy zajęty bez zgody na nadpisanie.
     */
    fun cloneBank(image: ByteArray, sourceDpp: Int, targets: List<Int>, overwrite: Boolean): List<String> {
        val src = CODEBLOCKS.firstOrNull { it.dpp == sourceDpp }
            ?: throw MultimapException("Nieznany bank źródłowy 0x${sourceDpp.toString(16)}.")
        if (bankEmpty(image, src.offset)) {
            throw MultimapException("Bank źródłowy 0x${sourceDpp.toString(16)} jest pusty — nie ma czego kopiować.")
        }
        val ids = blockIds(image)
        val idOffset = blockIdOffset
        val used = HashSet<Int>()
        for (c in CODEBLOCKS) {
            val id = ids[c.dpp]
            if (id != null && !bankEmpty(image, c.offset)) used.add(id)
        }

        val log = ArrayList<String>()
        for (d in targets) {
            if (d == sourceDpp) continue
            val t = CODEBLOCKS.firstOrNull { it.dpp == d } ?: continue
            val empty = bankEmpty(image, t.offset)
            if (!empty && !overwrite) {
                throw MultimapException(
                    "Bank 0x${d.toString(16)} nie jest pusty — nadpisanie wymaga osobnej zgody.",
                )
            }
            var targetId: Int? = if (!empty) ids[d] else null
            if (empty) {
                val missing = (1..3).filterNot { used.contains(it) }
                if (missing.size == 1) targetId = missing[0]
            }
            image.copyInto(image, t.offset, src.offset, src.offset + BANK_LEN)
            if (targetId != null && t.offset + idOffset < image.size) {
                image[t.offset + idOffset] = targetId.toByte()
            }
            log.add(
                buildString {
                    append(if (empty) "wypełniony pusty bank 0x" else "NADPISANY bank 0x")
                    append(d.toString(16))
                    append(" (plik 0x")
                    append(t.offset.toString(16))
                    append(") zawartością banku 0x")
                    append(sourceDpp.toString(16))
                    if (targetId != null) {
                        append(if (empty) "; nadany numer " else "; zachowany numer ")
                        append(targetId)
                    }
                },
            )
            if (targetId != null) used.add(targetId)
        }
        return log
    }

    // ---------------------------------------------------------------------- narzędzia

    /** Instrukcja `CALLS` skacząca pod adres procesora. */
    private fun callsBytes(target: Int): ByteArray = byteArrayOf(
        0xDA.toByte(),
        ((target ushr 16) and 0xFF).toByte(),
        (target and 0xFF).toByte(),
        ((target ushr 8) and 0xFF).toByte(),
    )

    private fun matches(image: ByteArray, at: Int, pattern: ByteArray): Boolean {
        if (at < 0 || at + pattern.size > image.size) return false
        for (i in pattern.indices) if (image[at + i] != pattern[i]) return false
        return true
    }

    /** Szukanie sygnatury z bajtami dowolnymi (`??`). */
    private fun find(image: ByteArray, signature: String, from: Int, to: Int, limit: Int = 0): List<Int> {
        val parts = signature.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val pattern = IntArray(parts.size) { i ->
            val p = parts[i]
            if (p == "??" || p == "?") -1 else (p.toIntOrNull(16) ?: -1)
        }
        if (pattern.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        var i = maxOf(0, from)
        val end = minOf(to, image.size) - pattern.size
        while (i <= end) {
            var ok = true
            for (k in pattern.indices) {
                val p = pattern[k]
                if (p >= 0 && (image[i + k].toInt() and 0xFF) != p) {
                    ok = false
                    break
                }
            }
            if (ok) {
                out.add(i)
                if (limit > 0 && out.size >= limit) break
                i += pattern.size
            } else {
                i++
            }
        }
        return out
    }
}
