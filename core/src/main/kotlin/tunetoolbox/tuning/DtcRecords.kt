package tunetoolbox.tuning

/**
 * Wyłączanie kodów usterek **w samym wsadzie** EDC15P.
 *
 * Port z projektu ECU tuner (moduł `dtc_generic`, MIT), gdzie układ rekordu odtworzono z obserwacji plików i
 * sprawdzono bajt w bajt wobec wsadów z wyłączonymi kodami dla trzech wersji oprogramowania.
 *
 * # Czym to różni się od kasowania kodów
 *
 * Kasowanie ([tunetoolbox.uds.UdsSession.clearDtcs], ekran usterek) usuwa **zapamiętane wystąpienie** — kod
 * wróci, gdy usterka nadal jest. To tutaj wyłącza **sam rekord w oprogramowaniu**, więc sterownik przestaje
 * daną usterkę zgłaszać w ogóle, także wtedy, gdy ona występuje.
 *
 * Dlatego to jest operacja na pliku, a nie funkcja diagnostyczna, i dlatego aplikacja nazywa ją po imieniu:
 * usunięcie zgłoszenia usterki nie naprawia usterki, tylko sprawia, że auto przestaje o niej mówić. Dla kodów
 * związanych z emisją spalin oznacza to także, że samochód przestaje spełniać warunki dopuszczenia do ruchu.
 *
 * # Układ rekordu
 *
 * ```text
 *   ... [0x23] [wartość:2 LE] [kod:2 LE] ...
 *        ^m      ^m+1           ^m+3
 * ```
 *
 * `m` to bajt znacznika 0x23, przy czym `buf[m-1] != 0x23` (żeby `m` był początkiem pola, a nie środkiem
 * wypełniacza). `wartość` to wewnętrzna liczba usterki w sterowniku, niezależna od wersji oprogramowania.
 * `kod` to sam kod OBD-II jako słowo 16-bitowe: dwa najstarsze bity to litera układu (0=P, 1=C, 2=B, 3=U), a
 * pozostałe 14 bitów to numer.
 *
 * Wyłączenie zmienia pięć bajtów **przed** znacznikiem: `[m-5], [m-4] → 0xFF 0xFF`, a `[m-3]…[m-1] → 0x00`.
 * Znacznik, wartość i kod zostają, więc rekord nadal daje się rozpoznać i przywrócić.
 *
 * # Pewność trafienia
 *
 * Rekordy są szukane po **dwóch kotwicach naraz** (wartość i kod pod stałymi przesunięciami), bo pojedyncza
 * kotwica trafiałaby w wypełniacz. Mimo to:
 *
 * * [Confidence.High] — kod jest w dołączonej tablicy, a jego wartość różni się od kodu.
 * * [Confidence.Review] — wartość równa się kodowi (np. P2323 = 0x2323), więc bajty wartości są jednocześnie
 *   znacznikiem i dopasowania bywają dwuznaczne w wypełniaczu. **Nie wyłączać bez obejrzenia różnicy.**
 * * [Confidence.Discovered] — kod odczytany wprost z pliku, spoza dołączonej tablicy. Działa, ale nie był z
 *   niczym porównany.
 */
object DtcRecords {

    /** Dolna granica obszaru kalibracji — niżej rekordów usterek nie ma. */
    private const val CAL_LO = 0x10000

    private const val MARKER: Byte = 0x23
    private val CLASS_LETTER = charArrayOf('P', 'C', 'B', 'U')

    enum class Confidence { High, Review, Discovered }

    /** Jedno miejsce rekordu w pliku, razem z bajtami przed i po zmianie. */
    class Site(
        /** Przesunięcie znacznika. */
        val marker: Int,
        /** Początek pięciobajtowego okna, które wyłączenie nadpisuje. */
        val base: Int,
        /** Bajty sprzed zmiany — do przywrócenia. */
        val original: ByteArray,
        /** Czy obok, w sąsiednim slocie co 10 bajtów, leży identyczny rekord. */
        val hasAdjacentDuplicate: Boolean,
    ) {
        /** Czy ten rekord jest już wyłączony. */
        fun isDisabled(image: ByteArray): Boolean {
            if (base + 5 > image.size) return false
            return (image[base].toInt() and 0xFF) == 0xFF &&
                (image[base + 1].toInt() and 0xFF) == 0xFF &&
                image[base + 2] == 0.toByte() &&
                image[base + 3] == 0.toByte() &&
                image[base + 4] == 0.toByte()
        }
    }

    /** Kod usterki znaleziony we wsadzie. */
    class Entry(
        /** Kod w zapisie `P0101`. */
        val code: String,
        /** Kod jako słowo 16-bitowe. */
        val raw: Int,
        /** Wewnętrzna wartość usterki w sterowniku. */
        val value: Int,
        /** Opis z dołączonej tablicy; pusty, gdy go nie ma. */
        val description: String,
        val sites: List<Site>,
        val inMasterTable: Boolean,
        val confidence: Confidence,
    ) {
        val copies: Int get() = sites.size

        /** Czy wszystkie kopie tego kodu są już wyłączone. */
        fun isDisabled(image: ByteArray): Boolean = sites.isNotEmpty() && sites.all { it.isDisabled(image) }

        /** Dlaczego ten wpis ma taką pewność — do pokazania przy nim. */
        val confidenceReason: String
            get() = when (confidence) {
                Confidence.High -> "kod z dołączonej tablicy, dopasowanie jednoznaczne"
                Confidence.Review ->
                    "wewnętrzna wartość usterki równa się kodowi, więc dopasowanie bywa dwuznaczne — " +
                        "obejrzyj różnicę przed zapisem"
                Confidence.Discovered ->
                    "kod odczytany wprost z pliku, spoza dołączonej tablicy — nie był z niczym porównany"
            }
    }

    /**
     * Znajduje kody usterek dające się wyłączyć.
     *
     * Dwa przejścia: najpierw po dołączonej tablicy (precyzyjnie, obie kotwice znane), potem odczyt wprost z
     * pliku dla wszystkiego, czego w tablicy nie ma.
     *
     * Wynik jest posortowany: najpierw pewne, potem do obejrzenia, na końcu odkryte.
     */
    fun discover(image: ByteArray, from: Int = CAL_LO, to: Int = Int.MAX_VALUE): List<Entry> {
        val lo = maxOf(from, 6)
        val hi = minOf(to, image.size)
        if (hi - lo < 16) return emptyList()

        val byCode = LinkedHashMap<String, Entry>()

        // 1. Przejście po dołączonej tablicy.
        for ((code, master) in DtcMasterTable.all()) {
            val raw = rawFromCode(code) ?: continue
            val sites = locate(image, master.value, raw, lo, hi)
            if (sites.isEmpty()) continue
            byCode[code] = Entry(
                code = code,
                raw = raw,
                value = master.value,
                description = master.description,
                sites = sites,
                inMasterTable = true,
                confidence = if (master.value == raw) Confidence.Review else Confidence.High,
            )
        }

        // 2. Odczyt wprost z pliku dla kodów spoza tablicy.
        val discovered = LinkedHashMap<String, MutableList<Site>>()
        val discoveredValue = HashMap<String, Int>()
        var m = lo
        while (m < hi - 14) {
            if (image[m] != MARKER || image[m - 1] == MARKER) {
                m++
                continue
            }
            val value = u16(image, m + 1)
            val raw = u16(image, m + 3)
            val code = codeFromRaw(raw)
            if (byCode.containsKey(code)) {
                m++
                continue
            }
            // Grupujemy tylko znaczniki o tej samej wartości, co pierwszy — inaczej zlałyby się warianty.
            val firstValue = discoveredValue.getOrPut(code) { value }
            if (value != firstValue) {
                m++
                continue
            }
            discovered.getOrPut(code) { ArrayList() }
                .add(siteAt(image, m, value, raw))
            m++
        }
        for ((code, sites) in discovered) {
            val value = discoveredValue[code] ?: continue
            val raw = rawFromCode(code) ?: continue
            byCode[code] = Entry(
                code = code,
                raw = raw,
                value = value,
                description = DtcMasterTable.all()[code]?.description.orEmpty(),
                sites = sites,
                inMasterTable = false,
                confidence = if (value == raw) Confidence.Review else Confidence.Discovered,
            )
        }

        val rank = mapOf(Confidence.High to 0, Confidence.Review to 1, Confidence.Discovered to 2)
        return byCode.values.sortedWith(
            compareBy({ rank[it.confidence] ?: 3 }, { it.code }),
        )
    }

    /**
     * Wyłącza kod: nadpisuje pięciobajtowe okno przed każdym znacznikiem.
     *
     * @return ile miejsc zmieniono.
     */
    fun disable(image: ByteArray, entry: Entry): Int {
        var n = 0
        for (s in entry.sites) {
            if (s.base + 5 > image.size) continue
            if (s.isDisabled(image)) continue
            image[s.base] = 0xFF.toByte()
            image[s.base + 1] = 0xFF.toByte()
            image[s.base + 2] = 0
            image[s.base + 3] = 0
            image[s.base + 4] = 0
            n++
        }
        return n
    }

    /**
     * Przywraca kod: wpisuje z powrotem bajty zapamiętane przy znalezieniu rekordu.
     *
     * Działa tylko dla wpisów z tego samego wczytania pliku — [Site.original] to zdjęcie bajtów sprzed zmiany,
     * a nie wartość wyliczona.
     *
     * @return ile miejsc przywrócono.
     */
    fun restore(image: ByteArray, entry: Entry): Int {
        var n = 0
        for (s in entry.sites) {
            if (s.base + s.original.size > image.size) continue
            var differs = false
            for (i in s.original.indices) {
                if (image[s.base + i] != s.original[i]) {
                    differs = true
                    break
                }
            }
            if (!differs) continue
            s.original.copyInto(image, s.base)
            n++
        }
        return n
    }

    // ------------------------------------------------------------------- wnętrze

    /** Kod OBD-II na słowo 16-bitowe; null, gdy to nie jest kod w tym zapisie. */
    fun rawFromCode(code: String): Int? {
        if (code.length < 2) return null
        val c = CLASS_LETTER.indexOf(code[0].uppercaseChar())
        if (c < 0) return null
        val n = code.substring(1).toIntOrNull(16) ?: return null
        return (c shl 14) or (n and 0x3FFF)
    }

    /** Słowo 16-bitowe na kod OBD-II (`0xF00E` → `U300E`). */
    fun codeFromRaw(raw: Int): String =
        "%c%04X".format(CLASS_LETTER[(raw ushr 14) and 0x03], raw and 0x3FFF)

    private fun siteAt(image: ByteArray, marker: Int, value: Int, raw: Int): Site {
        val base = marker - 5
        val original = ByteArray(5)
        for (i in 0 until 5) original[i] = if (base + i in image.indices) image[base + i] else 0
        return Site(marker, base, original, hasAdjacentDuplicate(image, marker, value, raw))
    }

    /** Czy w sąsiednim slocie co 10 bajtów leży identyczny rekord. */
    private fun hasAdjacentDuplicate(image: ByteArray, m: Int, value: Int, raw: Int): Boolean {
        val up = m + 14 < image.size && image[m + 10] == MARKER &&
            u16(image, m + 11) == value && u16(image, m + 13) == raw
        val down = m - 10 >= 0 && image[m - 10] == MARKER &&
            u16(image, m - 9) == value && u16(image, m - 7) == raw
        return up || down
    }

    /** Miejsca o takiej parze (wartość, kod) — dopasowanie na dwie kotwice. */
    private fun locate(image: ByteArray, value: Int, raw: Int, lo: Int, hi: Int): List<Site> {
        val out = ArrayList<Site>()
        var m = lo
        while (m < hi - 14) {
            if (image[m] == MARKER && image[m - 1] != MARKER &&
                u16(image, m + 1) == value && u16(image, m + 3) == raw
            ) {
                out.add(siteAt(image, m, value, raw))
            }
            m++
        }
        return out
    }

    private fun u16(image: ByteArray, at: Int): Int {
        if (at < 0 || at + 1 >= image.size) return -1
        return (image[at].toInt() and 0xFF) or ((image[at + 1].toInt() and 0xFF) shl 8)
    }
}

/**
 * Dołączona tablica kodów usterek z ich wewnętrznymi wartościami w sterowniku.
 *
 * Wartość jest niezależna od wersji oprogramowania — to ona, razem z samym kodem, pozwala trafić w rekord bez
 * zgadywania. Tablica pochodzi z projektu ECU tuner, gdzie zebrano ją z prawdziwych plików.
 */
object DtcMasterTable {
    class MasterEntry(val value: Int, val description: String)

    private val table: Map<String, MasterEntry> by lazy { load() }

    fun all(): Map<String, MasterEntry> = table

    val size: Int get() = table.size

    fun describe(code: String): String? = table[code.uppercase()]?.description?.takeIf { it.isNotBlank() }

    private fun load(): Map<String, MasterEntry> {
        val text = DtcMasterTable::class.java.getResourceAsStream("/tuning/dtc_master.tsv")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return emptyMap()
        val out = LinkedHashMap<String, MasterEntry>(160)
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size < 2) continue
            val code = f[0].trim().uppercase()
            val value = f[1].trim().toIntOrNull() ?: continue
            if (code.isEmpty()) continue
            out[code] = MasterEntry(value, f.getOrNull(2)?.trim().orEmpty())
        }
        return out
    }
}
