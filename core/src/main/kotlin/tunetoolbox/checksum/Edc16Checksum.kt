package tunetoolbox.checksum

/**
 * Sumy kontrolne Bosch EDC16 na rdzeniu MPC56x (PowerPC, big-endian).
 *
 * Port algorytmu z OpenTune (`crates/opentune-checksum/src/edc16.rs`, GPL-3.0-or-later), odtworzonego tam z
 * pełnych zrzutów (boot + program + kalibracja) i sprawdzonego na 14 prawdziwych obrazach BMW EDC16C35 oraz
 * Kia/Hyundai EDC16C39.
 *
 * # Jak to działa
 *
 * Obraz niesie **katalog bloków**: rekordy po 16 bajtów `{ start:u32be, end:u32be, 0xFADECAFE, 0xCAFEAFFE }`.
 * `start` i `end` to domknięte granice adresów procesora chronionego bloku, a dwa magiczne słowa na końcu są
 * strukturalnym odciskiem rekordu. Dla **każdego** bloku sterownik sprawdza, że suma 32-bitowych słów
 * big-endian z całego bloku równa się stałej [SUM_CONST]. Ostatnie słowo bloku jest jego słowem
 * wyrównującym — to ono jest przeliczane przy poprawianiu.
 *
 * # Czego ten kod nie robi
 *
 * Nie zgaduje. Gdy katalogu nie ma (plik to sama kalibracja, bez obszaru boot/program), [verify] mówi, że nie
 * rozpoznał schematu, a [correct] odmawia zamiast cokolwiek zapisać. Adresy spoza okna obrazu są odrzucane, a
 * nie zawijane — zawijanie robiło z przypadkowych par słów widmowe bloki, których poprawienie nadpisałoby
 * prawdziwe dane.
 */
object Edc16Checksum {

    /** Stała Boscha: do tego sumuje się każdy chroniony blok. */
    const val SUM_CONST: Int = 0xD01FE500.toInt()

    /** Najmniejszy akceptowany blok — zabezpieczenie przed przypadkowym trafieniem magicznych słów. */
    private const val MIN_BLOCK_LEN = 0x10

    private val MARK_CS = byteArrayOf(0xFA.toByte(), 0xDE.toByte(), 0xCA.toByte(), 0xFE.toByte())
    private val MARK_CP = byteArrayOf(0xCA.toByte(), 0xFE.toByte(), 0xAF.toByte(), 0xFE.toByte())

    /** Blok z katalogu, już jako przesunięcia w pliku. [end] jest domknięty. */
    class Block(val start: Int, val end: Int) {
        /** Gdzie leży 4-bajtowe słowo wyrównujące (big-endian). */
        val storeOffset: Int get() = end - 3
        val length: Int get() = end - start + 1

        override fun equals(other: Any?): Boolean =
            other is Block && other.start == start && other.end == end

        override fun hashCode(): Int = start * 31 + end
    }

    /** Czy w obrazie jest katalog bloków — czyli czy ten algorytm w ogóle ma tu co robić. */
    fun recognised(image: ByteArray): Boolean = parseDirectory(image).isNotEmpty()

    /** Sprawdza sumy bez zmieniania [image]. */
    fun verify(image: ByteArray): ChecksumReport {
        val blocks = parseDirectory(image)
        if (blocks.isEmpty()) {
            return ChecksumReport.refused(
                ALGORITHM,
                "To nie wygląda na pełny zrzut EDC16 (nie ma katalogu bloków sum kontrolnych). " +
                    "Katalog leży w obszarze boot/program, więc sam plik kalibracji go nie zawiera.",
            )
        }
        val out = blocks.map { b ->
            ChecksumBlock(
                name = "blok@0x%06X".format(b.start),
                address = b.start,
                length = b.length,
                stored = SUM_CONST.toLong() and 0xFFFFFFFFL,
                computed = sum32beRange(image, b.start, b.end).toLong() and 0xFFFFFFFFL,
            )
        }
        return ChecksumReport(ALGORITHM, out)
    }

    /**
     * Poprawia sumy w [image] **w miejscu**: przelicza słowo wyrównujące każdego bloku, który się nie zgadza.
     *
     * Bloki są poprawiane od najbardziej wewnętrznego, więc blok zagnieżdżony jest gotowy, zanim przeliczy się
     * blok, który go obejmuje.
     */
    fun correct(image: ByteArray): ChecksumReport {
        val blocks = parseDirectory(image)
        if (blocks.isEmpty()) {
            return ChecksumReport.refused(
                ALGORITHM,
                "Odmawiam poprawiania: w tym pliku nie ma katalogu bloków EDC16, więc nie wiadomo, " +
                    "co i gdzie liczyć. Zgadnięta suma kontrolna jest gorsza niż jej brak.",
            )
        }
        val fixes = ArrayList<ChecksumFix>()
        for (b in blocks) {
            val store = b.storeOffset
            if (store < 0 || store + 4 > image.size) continue
            // Suma bloku bez jego ostatniego (wyrównującego) słowa.
            val rest = sum32beRange(image, b.start, b.end - 4)
            val want = SUM_CONST - rest
            val old = readU32be(image, store)
            if (old != want) {
                writeU32be(image, store, want)
                fixes.add(
                    ChecksumFix(
                        name = "blok@0x%06X".format(b.start),
                        offset = store,
                        oldValue = old.toLong() and 0xFFFFFFFFL,
                        newValue = want.toLong() and 0xFFFFFFFFL,
                    ),
                )
            }
        }
        val after = verify(image)
        return ChecksumReport(ALGORITHM, after.blocks, fixes)
    }

    /**
     * Czyta katalog bloków z obrazu.
     *
     * Zabezpieczenia przed widmowymi blokami: oba adresy muszą leżeć w oknie obrazu, być wyrównane do słowa,
     * blok musi mieć sens (`start < end`) i co najmniej [MIN_BLOCK_LEN] bajtów. To są przesłanki strukturalne,
     * nie dowód — ostatecznym sprawdzianem jest to, że prawdziwy blok sumuje się do [SUM_CONST].
     */
    fun parseDirectory(image: ByteArray): List<Block> {
        val len = image.size
        if (len < 16) return emptyList()
        val pow2 = (len and (len - 1)) == 0
        val base = if (pow2) detectBase(image) else 0
        val out = ArrayList<Block>()
        var i = 0
        while (i + 8 <= len) {
            if (matches(image, i, MARK_CS) && matches(image, i + 4, MARK_CP) && i >= 8) {
                val sa = readU32be(image, i - 8)
                val ea = readU32be(image, i - 4)
                val start = addrToOffset(sa, len, base, pow2)
                val end = addrToOffset(ea, len, base, pow2)
                if (start != null && end != null) {
                    val aligned = start % 4 == 0 && (end + 1) % 4 == 0
                    val valid = start < end && end < len && (end - start + 1) >= MIN_BLOCK_LEN
                    val blk = Block(start, end)
                    if (aligned && valid && out.none { it == blk }) out.add(blk)
                }
            }
            i += 4 // rekordy i znaczniki są wyrównane do słowa
        }
        // Od najmniejszego końca: blok zagnieżdżony przed tym, który go obejmuje.
        return out.sortedWith(compareBy({ it.end }, { it.start }))
    }

    /**
     * Baza ROM-u obrazu: adresy w katalogu są adresami procesora, więc przesunięcie w pliku to `adres - baza`.
     * Baza jest zgadywana z samych rekordów — wygrywa najmniejsza z najczęstszych.
     */
    private fun detectBase(image: ByteArray): Int {
        val len = image.size
        val mask = (len - 1).inv()
        val counts = HashMap<Int, Int>()
        var i = 0
        while (i + 8 <= len) {
            if (matches(image, i, MARK_CS) && matches(image, i + 4, MARK_CP) && i >= 8) {
                val sa = readU32be(image, i - 8)
                val b = sa and mask
                counts[b] = (counts[b] ?: 0) + 1
            }
            i += 4
        }
        if (counts.isEmpty()) return 0
        var best = 0
        var bestCount = -1
        for (b in counts.keys.sorted()) {
            val c = counts.getValue(b)
            if (c > bestCount) {
                best = b
                bestCount = c
            }
        }
        return best
    }

    /** Adres procesora → przesunięcie w pliku; null, gdy adres leży poza oknem obrazu. */
    private fun addrToOffset(addr: Int, len: Int, base: Int, pow2: Boolean): Int? {
        if (!pow2) {
            val a = addr.toLong() and 0xFFFFFFFFL
            return if (a < len) a.toInt() else null
        }
        val off = (addr.toLong() and 0xFFFFFFFFL) - (base.toLong() and 0xFFFFFFFFL)
        return if (off in 0 until len.toLong()) off.toInt() else null
    }

    /**
     * Addytywna suma 32-bitowych słów big-endian z `image[start..end]` (domknięte), modulo 2^32. Niepełne
     * słowo na końcu jest pomijane — tak samo robi sterownik.
     */
    fun sum32beRange(image: ByteArray, start: Int, end: Int): Int {
        if (start < 0) return 0
        val hi = minOf(end + 1, image.size)
        var acc = 0
        var i = start
        while (i + 4 <= hi) {
            acc += readU32be(image, i)
            i += 4
        }
        return acc
    }

    private fun matches(b: ByteArray, at: Int, pattern: ByteArray): Boolean {
        if (at + pattern.size > b.size) return false
        for (k in pattern.indices) if (b[at + k] != pattern[k]) return false
        return true
    }

    private fun readU32be(b: ByteArray, at: Int): Int {
        if (at < 0 || at + 4 > b.size) return 0
        return ((b[at].toInt() and 0xFF) shl 24) or
            ((b[at + 1].toInt() and 0xFF) shl 16) or
            ((b[at + 2].toInt() and 0xFF) shl 8) or
            (b[at + 3].toInt() and 0xFF)
    }

    private fun writeU32be(b: ByteArray, at: Int, v: Int) {
        b[at] = (v ushr 24).toByte()
        b[at + 1] = (v ushr 16).toByte()
        b[at + 2] = (v ushr 8).toByte()
        b[at + 3] = v.toByte()
    }

    const val ALGORITHM: String = "edc16-mpc"
}
