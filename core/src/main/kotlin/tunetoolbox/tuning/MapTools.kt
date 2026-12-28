package tunetoolbox.tuning

/**
 * Narzędzia działające na mapach: skalowanie, osie, N75 i kopiowanie między bankami kodu.
 *
 * Port z projektu ECU tuner (moduł `tuning`, MIT). Każda funkcja zwraca, ile komórek faktycznie zmieniła, bo
 * „zrobione" i „zrobione, ale nic z tego nie wyszło" to dwie różne odpowiedzi — a przy adresie mapy wziętym z
 * definicji dla innej wersji oprogramowania zdarza się to drugie.
 *
 * Żadna z tych funkcji nie poprawia sum kontrolnych. Robi to [tunetoolbox.checksum.ChecksumEngine] raz, po
 * wszystkich zmianach.
 */
object MapTools {

    class ScaleResult(val maps: Int, val changedCells: Int) {
        val found: Boolean get() = maps > 0
    }

    // ------------------------------------------------------------------- skalowanie

    /**
     * Mnoży każdą komórkę mapy przez [factor], opcjonalnie przycinając do [cap].
     *
     * @return ile komórek się zmieniło.
     */
    fun scaleMap(image: ByteArray, m: TuneMap, factor: Double, cap: Double? = null): Int {
        if (!m.fitsIn(image.size)) return 0
        var changed = 0
        for (i in 0 until m.cellCount) {
            val o = m.cellOffset(i)
            val raw = TuneMap.u16(image, o)
            var v = m.realOf(raw) * factor
            if (cap != null) v = minOf(v, cap)
            val nr = m.rawOf(v)
            if (nr != raw) {
                TuneMap.setU16(image, o, nr)
                changed++
            }
        }
        return changed
    }

    /** Mapy, których nazwa pasuje do wzorca. */
    fun mapsByName(maps: List<TuneMap>, pattern: Regex): List<TuneMap> =
        maps.filter { it.name.isNotBlank() && pattern.containsMatchIn(it.name) }

    /** Mapy masy powietrza. */
    fun airMassMaps(maps: List<TuneMap>): List<TuneMap> =
        mapsByName(maps, Regex("airmass|air mass|masa powietrza", RegexOption.IGNORE_CASE))

    /** Mapy wypełnienia zaworu N75 (sterowanie geometrią turbiny). */
    fun n75Maps(maps: List<TuneMap>): List<TuneMap> =
        mapsByName(maps, Regex("^N75 duty cycle$", RegexOption.IGNORE_CASE))

    /**
     * Skaluje mapy masy powietrza o [percent] procent.
     *
     * Po co: skalowanie masy powietrza przesuwa cały model napełnienia, czyli to, ile sterownik **myśli**, że
     * dostał powietrza. Używa się tego po zmianie przepływomierza albo żeby ominąć ograniczenie dymienia
     * liczone z masy powietrza — i z tego samego powodu łatwo tym rozstroić wszystko, co od masy powietrza
     * zależy, z recyrkulacją spalin włącznie.
     */
    fun scaleAirMass(image: ByteArray, maps: List<TuneMap>, percent: Double): ScaleResult {
        val ms = airMassMaps(maps)
        var changed = 0
        for (m in ms) changed += scaleMap(image, m, 1 + percent / 100.0)
        return ScaleResult(ms.size, changed)
    }

    /**
     * Skaluje wartości osi mapy o [percent] procent — tej dłuższej (poziomej, gdy mapa ma więcej niż jedną
     * kolumnę; w przeciwnym razie pionowej).
     *
     * Zero w osi zostaje zerem: początek osi jest punktem odniesienia, a nie wartością do przeskalowania.
     *
     * @return ile wartości osi się zmieniło.
     */
    fun scaleAxis(image: ByteArray, m: TuneMap, percent: Double): Int {
        val addr: Int
        val n: Int
        if (m.nx > 1) {
            addr = m.xAxisAddress
            n = m.nx
        } else {
            addr = m.yAxisAddress
            n = m.ny
        }
        if (addr <= 0 || n <= 0 || addr + 2 * n > image.size) return 0
        var changed = 0
        for (i in 0 until n) {
            val o = addr + 2 * i
            val raw = TuneMap.u16(image, o)
            if (raw == 0) continue
            val nr = Math.round(raw * (1 + percent / 100.0)).toInt().coerceIn(0, 0xFFFF)
            if (nr != raw) {
                TuneMap.setU16(image, o, nr)
                changed++
            }
        }
        return changed
    }

    // ----------------------------------------------------------------------- N75

    class N75Result(val maps: Int, val cells: Int, val rows: Int = 0) {
        val found: Boolean get() = maps > 0
    }

    /**
     * „Głęboki bieg jałowy": N75 na 100 % w rogu niskich obrotów i małej dawki, żeby geometria turbiny
     * pozostała przymknięta na biegu jałowym.
     *
     * @param rpmMax do ilu obrotów sięga zmiana.
     * @param iqMax do jakiej dawki (mg/wtrysk) sięga zmiana.
     */
    fun deepIdle(image: ByteArray, maps: List<TuneMap>, rpmMax: Double = 1000.0, iqMax: Double = 15.0): N75Result {
        val ms = n75Maps(maps)
        var cells = 0
        for (m in ms) {
            if (!m.fitsIn(image.size)) continue
            val layout = axisLayout(image, m) ?: continue
            // Mapy N75 mają zwykle mnożnik -0.01 i offset 100, więc surowe 0 znaczy 100 %.
            val raw = m.rawOf(100.0)
            for (r in 0 until m.ny) {
                for (c in 0 until m.nx) {
                    val rpm = layout.rpmAt(r, c) ?: continue
                    val iq = layout.loadAt(r, c) ?: continue
                    if (rpm > rpmMax || iq > iqMax) continue
                    val o = m.cellOffset(r * m.nx + c)
                    if (TuneMap.u16(image, o) != raw) {
                        TuneMap.setU16(image, o, raw)
                        cells++
                    }
                }
            }
        }
        return N75Result(ms.size, cells)
    }

    /**
     * „Turbo choo" (trzepotanie geometrii): N75 na 0 % w kolumnie zerowego obciążenia, dla wierszy obrotów w
     * podanym zakresie.
     *
     * Co to właściwie robi: przy puszczeniu gazu geometria turbiny otwiera się na oścież, więc sprężone
     * powietrze ucieka przez sprężarkę z charakterystycznym dźwiękiem. To zmiana **wyłącznie dla efektu
     * dźwiękowego** — nie dodaje mocy, a trzepotanie sprężarki jest obciążeniem dla łożyskowania turbosprężarki.
     */
    fun vntFlutter(
        image: ByteArray,
        maps: List<TuneMap>,
        rpmMin: Double = 1150.0,
        rpmMax: Double = 3507.0,
    ): N75Result {
        val ms = n75Maps(maps)
        var cells = 0
        var rows = 0
        for (m in ms) {
            if (!m.fitsIn(image.size)) continue
            val layout = axisLayout(image, m) ?: continue
            // Indeks zerowego obciążenia na osi dawki.
            val loads = layout.loads
            if (loads.isEmpty()) continue
            var z = -1
            var best = Double.MAX_VALUE
            for ((i, v) in loads.withIndex()) {
                val d = Math.abs(v)
                if (d < best) {
                    best = d
                    z = i
                }
            }
            if (z < 0) continue
            val raw = m.rawOf(0.0)
            var n = 0
            for ((ri, rpm) in layout.rpms.withIndex()) {
                if (rpm < rpmMin || rpm > rpmMax) continue
                val r = if (layout.rpmIsX) z else ri
                val c = if (layout.rpmIsX) ri else z
                if (r >= m.ny || c >= m.nx) continue
                val o = m.cellOffset(r * m.nx + c)
                if (TuneMap.u16(image, o) != raw) {
                    TuneMap.setU16(image, o, raw)
                    cells++
                    n++
                }
            }
            if (n > rows) rows = n
        }
        return N75Result(ms.size, cells, rows)
    }

    /**
     * Która oś mapy jest osią obrotów, a która obciążenia.
     *
     * Rozpoznawane po wartościach, nie po nazwie: oś obrotów ma wartości w zakresie pracy silnika. Nazwy osi
     * bywają puste albo po niemiecku, a wartości są zawsze.
     */
    class AxisLayout(
        val rpmIsX: Boolean,
        val rpms: DoubleArray,
        val loads: DoubleArray,
    ) {
        fun rpmAt(row: Int, col: Int): Double? {
            val i = if (rpmIsX) col else row
            return rpms.getOrNull(i)
        }

        fun loadAt(row: Int, col: Int): Double? {
            val i = if (rpmIsX) row else col
            return loads.getOrNull(i)
        }
    }

    fun axisLayout(image: ByteArray, m: TuneMap): AxisLayout? {
        val xs = m.xAxis(image)
        val ys = m.yAxis(image)
        if (xs.isEmpty() && ys.isEmpty()) return null
        fun looksLikeRpm(v: Double) = v >= 300 && v <= 7000
        val rpmIsX = when {
            xs.isNotEmpty() && ys.isNotEmpty() -> looksLikeRpm(xs[0]) && !looksLikeRpm(ys[0])
            xs.isNotEmpty() -> looksLikeRpm(xs[0])
            else -> false
        }
        val rpms = if (rpmIsX) xs else ys
        val loads = if (rpmIsX) ys else xs
        if (rpms.isEmpty() || loads.isEmpty()) return null
        return AxisLayout(rpmIsX, rpms, loads)
    }

    // ------------------------------------------------------- kopiowanie między bankami

    /** Para map do skopiowania: ta sama mapa w innym banku kodu. */
    class SyncPair(val from: TuneMap, val to: TuneMap)

    /**
     * Numer banku (DPP), w którym leży mapa — po adresie w pliku.
     *
     * Przestrzenie `0x4xxxx` / `0x5xxxx` / `0x6xxxx` / `0x7xxxx` odpowiadają bankom 0x30 / 0x34 / 0x38 / 0x3C.
     */
    fun bankOf(m: TuneMap): Int {
        val hi = m.address ushr 16
        return if (hi >= 4) 0x30 + (hi - 4) * 4 else 0x30
    }

    /**
     * Pary map do skopiowania z banku [sourceBank] do pozostałych banków.
     *
     * Para powstaje tylko dla map o **tej samej nazwie i tym samym rozmiarze** — inaczej kopiowanie wpisałoby
     * dane jednej tablicy w miejsce innej.
     */
    fun syncTargets(maps: List<TuneMap>, sourceBank: Int): List<SyncPair> {
        val src = maps.filter { bankOf(it) == sourceBank }
        val out = ArrayList<SyncPair>()
        for (m in src) {
            for (t in maps) {
                if (t === m) continue
                if (t.name != m.name || t.nx != m.nx || t.ny != m.ny) continue
                if (bankOf(t) == sourceBank) continue
                out.add(SyncPair(m, t))
            }
        }
        return out
    }

    /**
     * Kopiuje mapy między bankami.
     *
     * Po co: EDC15P trzyma po kilka banków kalibracji i sterownik może sięgnąć do innego, niż ten, w którym
     * edytowało się mapy — wtedy zmiany „znikają". Ta operacja wyrównuje banki.
     *
     * @return ile komórek skopiowano.
     */
    fun syncMaps(image: ByteArray, pairs: List<SyncPair>): Int {
        var cells = 0
        for (p in pairs) {
            if (!p.from.fitsIn(image.size) || !p.to.fitsIn(image.size)) continue
            val n = p.from.cellCount
            for (i in 0 until n) {
                val src = p.from.cellOffset(i)
                val dst = p.to.cellOffset(i)
                image[dst] = image[src]
                image[dst + 1] = image[src + 1]
                cells++
            }
        }
        return cells
    }

    // ----------------------------------------------------------------- koperty sprężarek

    /**
     * Zgrubne koperty sprężarek (ciśnienie względne w barach) do sprawdzenia, czy cel doładowania ma sens.
     *
     * To **nie są** mapy producenta, tylko zgrubne granice: pozwalają powiedzieć „ten cel jest poza zakresem
     * tej sprężarki", a nie „tu jest optimum".
     */
    private val TURBO_LIMIT = linkedMapOf(
        "VNT15" to 1.35,
        "VNT17" to 1.55,
        "VNT20" to 1.75,
        "VNT22" to 1.90,
        "GT1749" to 1.50,
        "GT1752" to 1.60,
        "GTB1756" to 1.75,
        "K03" to 1.00,
        "K04" to 1.30,
    )

    class TurboCheck(
        val known: Boolean,
        val turbo: String,
        /** Górna granica ciśnienia bezwzględnego w mbar; null, gdy sprężarka nieznana. */
        val maxBoostMbar: Double?,
        val ok: Boolean,
    )

    /** Czy cel doładowania mieści się w kopercie tej sprężarki. Nieznana sprężarka = brak zastrzeżeń. */
    fun turboCheck(turboName: String?, boostMbar: Double): TurboCheck {
        if (turboName.isNullOrBlank()) return TurboCheck(false, turboName.orEmpty(), null, true)
        val key = turboName.uppercase().filter { it.isLetterOrDigit() }
        for ((t, bar) in TURBO_LIMIT) {
            if (key.contains(t)) {
                // koperty są w barach względnych, cele map w mbar bezwzględnych
                val max = 1000 + bar * 1000
                return TurboCheck(true, t, max, boostMbar <= max + 1e-6)
            }
        }
        return TurboCheck(false, turboName, null, true)
    }
}
