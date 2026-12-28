package tunetoolbox.multimap

/**
 * Pieczętowanie wsadu EDC15P: układ bloków sum kontrolnych odczytany z samego pliku.
 *
 * Port z projektu ECU tuner (`web/mm_core.js`, MIT), gdzie algorytm odtworzono i sprawdzono na prawdziwych,
 * zapieczętowanych wsadach.
 *
 * # Czemu to jest osobne od [tunetoolbox.checksum.Edc15pChecksum]
 *
 * Tamten kod zna **konkretne** układy sum EDC15P (V4.1, V4.1-2002) i ich adresy. Ten podchodzi odwrotnie:
 * przelatuje wszystkie możliwe końce bloków co 16 kB i sprawdza, **który z nich faktycznie się zgadza** z
 * wartością zapisaną w pliku. Co z tego wynika:
 *
 * * potrafi zapieczętować wsad, którego układu nie ma w żadnej tabeli,
 * * i — co ważniejsze — mówi wprost, kiedy układu **nie** rozpoznał ([Layout.complete] = false), a wtedy
 *   instalacja multimapy jest odmawiana, zamiast zapisać stub i zostawić plik z sumami, których nikt nie umie
 *   poprawić.
 *
 * Oba silniki zostają: edytor dalej używa tamtego, bo jest sprawdzony na wsadach użytkowników, a ten obsługuje
 * tę jedną operację, dla której powstał.
 *
 * # Układ
 *
 * Blok kończy się na granicy 16 kB. Ostatnie cztery bajty bloku to dwa 16-bitowe słowa sumy. Liczone jest
 * wszystko od [CK_START] do końca bloku, **z pominięciem** przerw wypełnionych bajtem 0xC3 (skasowany flash) —
 * które z nich pomijać, też wychodzi z dopasowania do zapisanej wartości, a nie z założenia.
 */
object Edc15pSeal {

    /** Liczenie sumy zaczyna się tutaj; niżej leży obszar startowy, którego sumy nie obejmują. */
    const val CK_START = 0x10000

    /** Granica bloku. */
    const val PAGE = 0x4000

    private const val S6 = 0x8631
    private const val S7 = 0xEFCD

    /** Jeden blok: gdzie się kończy i które przerwy pomija. */
    class Block(val end: Int, val skips: List<IntArray>)

    /** Rozpoznany układ bloków. */
    class Layout(
        val blocks: List<Block>,
        /**
         * Czy układ nadaje się do pieczętowania. `false` znaczy **nie rozpoznałem** — nie „jest źle".
         * Instalacja multimapy przy `false` jest odmawiana.
         */
        val complete: Boolean,
        /** Skąd się wziął: `derived` (z pasujących sum), `canonical` (z tabeli rodzin), `tag` (ze znacznika). */
        val source: String,
        /** Rodzina układu, o ile dało się ją nazwać. */
        val family: String? = null,
    ) {
        val ends: List<Int> get() = blocks.map { it.end }
    }

    /** Blok, którego suma się nie zgadza. */
    class BadBlock(val end: Int, val computed: IntArray, val stored: IntArray)

    // ------------------------------------------------------------------ liczenie

    private fun rotl16(value: Int, shift: Int): Int {
        val v = value and 0xFFFF
        val s = shift and 0xF
        return if (s == 0) v else ((v shl s) or (v ushr (16 - s))) and 0xFFFF
    }

    private fun rotr16(value: Int, shift: Int): Int {
        val v = value and 0xFFFF
        val s = shift and 0xF
        return if (s == 0) v else ((v ushr s) or (v shl (16 - s))) and 0xFFFF
    }

    private fun u16(b: ByteArray, at: Int): Int =
        (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)

    /**
     * Bajty objęte sumą bloku: od [CK_START] do [end], bez przerw z [skips].
     *
     * Przerwy są sortowane i sklejane, więc nakładające się zakresy nie wycinają niczego dwa razy.
     */
    fun regionBytes(image: ByteArray, end: Int, skips: List<IntArray>): ByteArray {
        if (skips.isEmpty()) return image.copyOfRange(CK_START, minOf(end, image.size))
        val sorted = skips.sortedBy { it[0] }
        val parts = ArrayList<IntArray>()
        var p = CK_START
        for (s in sorted) {
            if (s[0] > p) parts.add(intArrayOf(p, s[0]))
            p = maxOf(p, s[1])
        }
        if (p < end) parts.add(intArrayOf(p, end))
        var n = 0
        for (r in parts) n += r[1] - r[0]
        val out = ByteArray(n)
        var o = 0
        for (r in parts) {
            val len = r[1] - r[0]
            image.copyInto(out, o, r[0], r[1])
            o += len
        }
        return out
    }

    /**
     * Suma EDC15P: dwa 16-bitowe słowa.
     *
     * Przeniesione krok w krok — akumulatory raz pracują na 32 bitach, raz na 16, i ta nierówność jest
     * częścią algorytmu, a nie pomyłką w zapisie. Dlatego liczone są na `Long` z maskowaniem do 32 bitów,
     * tak jak w źródle robi to `>>> 0`.
     */
    fun hashBytes(a: ByteArray): IntArray {
        val m = 0xFFFFFFFFL
        var bigA = 0L
        var bigB = 0L
        val n = a.size
        if (n < 10) return intArrayOf(0, 0)
        var p = 0
        val guard = n - 8

        while (true) {
            val w0 = u16(a, p)
            bigA = (bigA xor w0.toLong()) and m
            val sh = (bigB and 0xFL).toInt()
            var carry = 0
            if (sh != 0) {
                val rotated = rotl16(bigA.toInt(), sh)
                bigA = rotated.toLong()
                carry = rotated and 1
            }
            val w1 = u16(a, p + 2)
            bigB = (bigA xor ((bigB - (carry + w1)) and m)) and m
            if (guard <= p + 4) break
            val w2 = u16(a, p + 4)
            val w3 = u16(a, p + 6)
            bigA = (bigA - w2 - 0x2554) and m
            val mixed = (w3 xor (bigB and 0xFFFFL).toInt()) and 0xFFFF
            bigB = rotr16(mixed, (bigA and 0xFL).toInt()).toLong()
            p += 8
            if (p >= guard) break
        }

        val wGuard = u16(a, guard)
        val sh2 = (bigB and 0xFL).toInt()
        val mixedTail = (wGuard xor bigA.toInt()) and 0xFFFF
        val rotatedTail = rotl16(mixedTail, sh2)
        val tailValue: Int
        val tailCarry: Int
        if (sh2 != 0) {
            tailValue = rotatedTail
            tailCarry = rotatedTail and 1
        } else {
            tailValue = mixedTail
            tailCarry = 0
        }
        val wLast = u16(a, n - 6)
        val low = (tailValue - S6 - 0x2554) and 0xFFFF
        val high = (rotl16(S7, S6 and 0xF) xor tailValue xor ((bigB - (tailCarry + wLast)) and 0xFFFFL).toInt()) and 0xFFFF
        return intArrayOf(low, high)
    }

    fun hashBlock(image: ByteArray, end: Int, skips: List<IntArray>): IntArray =
        hashBytes(regionBytes(image, end, skips))

    /** Suma zapisana na końcu bloku. */
    fun storedAt(image: ByteArray, end: Int): IntArray {
        if (end < 4 || end > image.size) return intArrayOf(-1, -1)
        return intArrayOf(u16(image, end - 4), u16(image, end - 2))
    }

    // ---------------------------------------------------------------- rozpoznanie

    private fun allErased(image: ByteArray, at: Int): Boolean {
        if (at + PAGE > image.size) return false
        for (i in 0 until PAGE) if (image[at + i] != 0xC3.toByte()) return false
        return true
    }

    /** Ciągi skasowanych stron (same 0xC3) przed końcem bloku. */
    fun erasedGaps(image: ByteArray, end: Int): List<IntArray> {
        val runs = ArrayList<IntArray>()
        var p = CK_START
        while (p + PAGE <= end) {
            if (allErased(image, p)) {
                val s = p
                while (p + PAGE <= end && allErased(image, p)) p += PAGE
                runs.add(intArrayOf(s, p))
            } else {
                p += PAGE
            }
        }
        return runs
    }

    private class Canon(
        val family: String,
        val ends: IntArray,
        val specific: IntArray,
        val v2: Boolean,
    )

    private val CANON = listOf(
        Canon(
            "Edc15pV41",
            intArrayOf(0x14000, 0x4C000, 0x50000, 0x5C000, 0x60000, 0x6C000, 0x70000, 0x7C000),
            intArrayOf(0x4C000, 0x50000, 0x5C000, 0x60000, 0x6C000, 0x70000),
            v2 = false,
        ),
        Canon(
            "Edc15pV41V2",
            intArrayOf(0x14000, 0x58000, 0x64000, 0x7C000),
            intArrayOf(0x58000, 0x64000),
            v2 = true,
        ),
    )

    private fun ruleSkip(canon: Canon, image: ByteArray, end: Int): List<IntArray> {
        if (!canon.v2) return emptyList()
        if (end >= 0x70000) return erasedGaps(image, end).filter { it[0] >= 0x60000 }
        return emptyList()
    }

    /**
     * Układ z tabeli rodzin — używany, gdy część sum się zgadza, ale nie wszystkie (bo plik był już edytowany).
     * Wymaga, żeby pasujące końce należały do jednej rodziny i do żadnej innej.
     */
    private fun canonicalLayout(image: ByteArray, matched: Map<Int, List<IntArray>>): Layout? {
        val df = CANON[0]
        val v2 = CANON[1]
        val dfSpec = df.specific.count { matched.containsKey(it) }
        val v2Spec = v2.specific.count { matched.containsKey(it) }
        val hit = when {
            dfSpec > 0 && v2Spec == 0 -> df
            v2Spec > 0 && dfSpec == 0 -> v2
            else -> return null
        }
        for (e in matched.keys) if (!hit.ends.contains(e)) return null
        val blocks = hit.ends.map { end ->
            Block(end, matched[end] ?: ruleSkip(hit, image, end))
        }
        val broken = hit.ends.filterNot { matched.containsKey(it) }
        if (broken.isEmpty()) return null
        return Layout(blocks, complete = true, source = "canonical", family = hit.family)
    }

    /**
     * Układ odczytany ze znacznika w zakończeniu sumy: zakończenie to wypełniacz, dwubajtowy znacznik i
     * 32-bitowa suma. Znacznik spod 0x13FFA powtarza się na końcu każdego bloku, więc układ przeżywa nawet
     * wtedy, gdy wszystkie sumy są już popsute.
     *
     * **Ograniczenie, o którym trzeba wiedzieć:** to jest przesłanka strukturalna, nie dowód. Plik, w którym ta
     * sama wartość trafia się pod każdą granicą 16 kB — na przykład obraz o okresowej zawartości albo plik z
     * zupełnie innego urządzenia — zostanie uznany za rozpoznany. Dlatego ta metoda jest ostatnia w kolejności:
     * najpierw próbowane jest dopasowanie do faktycznie zapisanych sum ([derive]), które oszukać się nie da.
     */
    private fun tagLayout(image: ByteArray): Layout? {
        if (image.size < 0x13FFC) return null
        val tag = u16(image, 0x13FFA)
        if (tag == 0xC3C3 || tag == 0xFFFF || tag == 0) return null
        val ends = ArrayList<Int>()
        var e = 0x14000
        while (e <= image.size) {
            if (e - 6 >= 0 && u16(image, e - 6) == tag) ends.add(e)
            e += PAGE
        }
        if (ends.size < 2 || ends[0] != 0x14000) return null
        val fam = when {
            ends.contains(0x58000) || ends.contains(0x64000) -> CANON[1]
            ends.contains(0x4C000) || ends.contains(0x5C000) -> CANON[0]
            else -> null
        }
        val blocks = ends.map { end -> Block(end, if (fam != null) ruleSkip(fam, image, end) else emptyList()) }
        return Layout(blocks, complete = true, source = "tag", family = fam?.family)
    }

    /**
     * Rozpoznaje układ bloków.
     *
     * Najpierw próbuje dopasowania wprost: dla każdego możliwego końca bloku liczy sumę w kilku wariantach
     * pomijanych przerw i sprawdza, czy któryś zgadza się z wartością zapisaną w pliku. Gdy znalezionych
     * bloków jest za mało, sięga po tabelę rodzin, a na końcu po znacznik.
     */
    fun derive(image: ByteArray): Layout {
        val blocks = ArrayList<Block>()
        val matched = LinkedHashMap<Int, List<IntArray>>()
        var end = 0x14000
        while (end <= image.size) {
            val st = storedAt(image, end)
            val emptySlot = (st[0] == 0xC3C3 && st[1] == 0xC3C3) || (st[0] == 0 && st[1] == 0)
            if (!emptySlot) {
                val gaps = erasedGaps(image, end)
                val candidates = ArrayList<List<IntArray>>()
                candidates.add(emptyList())
                for (g in gaps) candidates.add(listOf(g))
                if (gaps.size > 1) candidates.add(gaps)
                for (c in candidates) {
                    val h = hashBlock(image, end, c)
                    if (h[0] == st[0] && h[1] == st[1]) {
                        blocks.add(Block(end, c))
                        matched[end] = c
                        break
                    }
                }
            }
            end += PAGE
        }
        val complete = blocks.size >= 2 && blocks.last().end >= 0x7C000
        if (complete) return Layout(blocks, complete = true, source = "derived")
        canonicalLayout(image, matched)?.let { return it }
        tagLayout(image)?.let { return it }
        return Layout(blocks, complete = false, source = "derived")
    }

    /** Bloki, których sumy się nie zgadzają. */
    fun verify(image: ByteArray, layout: Layout): List<BadBlock> {
        val bad = ArrayList<BadBlock>()
        for (b in layout.blocks) {
            val h = hashBlock(image, b.end, b.skips)
            val s = storedAt(image, b.end)
            if (h[0] != s[0] || h[1] != s[1]) bad.add(BadBlock(b.end, h, s))
        }
        return bad
    }

    /**
     * Przelicza i zapisuje sumy wszystkich bloków układu, **w miejscu**.
     *
     * Bloki idą od najwcześniejszego: blok wcześniejszy leży w obszarze liczonym przez późniejszy, więc
     * odwrotna kolejność zostawiłaby późniejszą sumę nieaktualną.
     *
     * @return ile sum faktycznie się zmieniło.
     */
    fun reseal(image: ByteArray, layout: Layout): Int {
        var changed = 0
        for (b in layout.blocks.sortedBy { it.end }) {
            val h = hashBlock(image, b.end, b.skips)
            val old = storedAt(image, b.end)
            image[b.end - 4] = (h[0] and 0xFF).toByte()
            image[b.end - 3] = ((h[0] ushr 8) and 0xFF).toByte()
            image[b.end - 2] = (h[1] and 0xFF).toByte()
            image[b.end - 1] = ((h[1] ushr 8) and 0xFF).toByte()
            if (old[0] != h[0] || old[1] != h[1]) changed++
        }
        return changed
    }
}
