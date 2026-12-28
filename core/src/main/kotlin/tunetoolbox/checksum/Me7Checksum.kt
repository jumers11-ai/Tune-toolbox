package tunetoolbox.checksum

/**
 * Sumy kontrolne Bosch Motronic ME7.x (benzyna: VAG, Porsche, Ferrari i inne na C16x/ST10).
 *
 * Port z OpenTune (`crates/opentune-checksum/src/me7.rs`, GPL-3.0-or-later), gdzie kształt algorytmu
 * odtworzono na podstawie otwartego **ME7Sum** (360trev / nyetlabs, licencja BSD) i sprawdzono bajt w bajt na
 * prawdziwych zrzutach ME7.5 i ME7.1. Noty licencyjne z tamtego źródła:
 *
 * ```text
 *   ME7Sum  Copyright (c) 360trev and nyet.  BSD licence.
 * ```
 *
 * # Schemat
 *
 * Obraz ME7 mapuje się w przestrzeń C16x pod bazą [BASE], więc adres z tablic w obrazie to `adres - BASE`.
 * Chronią go dwie struktury:
 *
 * 1. **Główna suma ROM-u (ROMSYS)** — dwa zakresy `{start, end}` sumowane jako 16-bitowe słowa little-endian
 *    do 32-bitowego akumulatora; obie sumy są dodawane. Wynik leży razem ze swoim dopełnieniem jako para
 *    `{wartość, ~wartość}` pod `rozmiar - 0x20`. Klasyczny układ VAG-a pomija okno map `0x81_0000..0x81_FFFF`
 *    — to okno pokrywa tablica wielopunktowa.
 * 2. **Tablica wielopunktowa** — samoopisujące się rekordy po 16 bajtów `{start, end, suma, ~suma}`, każdy z
 *    tą samą sumą 16-bitowych słów po swoim zakresie. Rekordy pokrywają cały ROM kawałkami po 16 KiB, więc
 *    chronią strony kalibracji, które pomija suma główna.
 *
 * Trzeci wariant — CRC-32 kalibracji — bywa w części oprogramowań, ale jego położenie jest zależne od wersji i
 * trzeba je znaleźć w procedurze samego sterownika. Ten kod go **nie zgaduje**.
 *
 * # Znajdowanie struktur
 *
 * Bez pliku konfiguracyjnego: struktury są wyszukiwane po odcisku **niezależnym od danych**, więc obraz z już
 * zepsutą (nieaktualną) sumą nadal zostaje rozpoznany i daje się poprawić.
 */
object Me7Checksum {

    /** Baza ROM-u: ME7 mapuje flash w przestrzeń C16x pod `0x80_0000`. */
    const val BASE: Int = 0x80_0000

    /** Para `{wartość, ~wartość}` głównej sumy leży tyle bajtów przed końcem obrazu. */
    private const val MAIN_FINAL_FROM_END = 0x20

    /** Drugi sumowany zakres zaczyna się tu — za oknem map. */
    private const val RANGE2_START = BASE + 0x2_0000

    /** Tyle kolejnych poprawnych rekordów uznajemy za prawdziwą tablicę (prawdziwe mają 32–64). */
    const val MIN_MULTIPOINT: Int = 8

    /**
     * Wkład pary `{wartość, ~wartość}` do sumy 16-bitowych słów.
     *
     * Suma główna jest zapisana **wewnątrz** drugiego sumowanego zakresu. Sumowanie jej po kolei jest spójne
     * tylko dlatego, że `wartość + ~wartość` to zawsze `0xFFFF_FFFF`, więc cztery słowa tej pary zawsze sumują
     * się do `0x1_FFFE`, niezależnie od wartości. Wyłączenie pary i doliczenie tej stałej robi z wyniku punkt
     * stały nawet wtedy, gdy zapisana wartość została wyzerowana.
     */
    private const val MAIN_PAIR_CONTRIB = 0x1_FFFE

    private const val TERMINATOR = -1 // 0xFFFF_FFFF

    /** Znaleziona struktura głównej sumy: dwa domknięte zakresy i miejsce pary. */
    private class MainStruct(
        val r1Start: Int, val r1End: Int,
        val r2Start: Int, val r2End: Int,
        val finalOff: Int,
    )

    /** Jeden rekord tablicy wielopunktowej. */
    private class Desc(val rec: Int, val start: Int, val end: Int, val stored: Int)

    /** Czy to na pewno układ ME7 — czyli czy jest tablica wielopunktowa. */
    fun recognised(image: ByteArray): Boolean = findMultipoint(image) != null

    /** Sprawdza sumy bez zmieniania [image]. */
    fun verify(image: ByteArray): ChecksumReport {
        val out = ArrayList<ChecksumBlock>()
        findMain(image)?.let { main ->
            val computed = expectedMain(image, main)
            val stored = readU32le(image, main.finalOff)
            if (computed != null) {
                out.add(
                    ChecksumBlock(
                        name = "ROMSYS (suma główna)",
                        address = main.r1Start,
                        length = main.r2End - main.r1Start + 1,
                        stored = stored.toLong() and 0xFFFFFFFFL,
                        computed = computed.toLong() and 0xFFFFFFFFL,
                    ),
                )
            }
        }
        val descs = findMultipoint(image)
        if (descs != null) {
            for (d in descs) {
                val computed = wordSum(image, d.start, d.end) ?: continue
                out.add(
                    ChecksumBlock(
                        name = "wielopunktowa@0x%06X".format(d.start),
                        address = d.start,
                        length = d.end - d.start + 1,
                        stored = d.stored.toLong() and 0xFFFFFFFFL,
                        computed = computed.toLong() and 0xFFFFFFFFL,
                    ),
                )
            }
        }
        if (out.isEmpty()) {
            return ChecksumReport.refused(
                ALGORITHM,
                "Nie rozpoznałem w tym pliku układu Bosch ME7 (nie ma tablicy wielopunktowej).",
            )
        }
        return ChecksumReport(ALGORITHM, out)
    }

    /** Przelicza i zapisuje sumy w [image] w miejscu. Przy nierozpoznanym pliku odmawia. */
    fun correct(image: ByteArray): ChecksumReport {
        if (!recognised(image)) {
            return ChecksumReport.refused(
                ALGORITHM,
                "Odmawiam poprawiania: to nie jest rozpoznany obraz Bosch ME7 (brak tablicy wielopunktowej " +
                    "sum kontrolnych). Zgadywanie, gdzie leżą sumy, niszczy wsad.",
            )
        }
        val fixes = ArrayList<ChecksumFix>()

        // Kolejność ma znaczenie: najpierw rekordy wielopunktowe, potem suma główna.
        //
        // Tablica wielopunktowa bywa położona WEWNĄTRZ zakresu, który obejmuje suma główna. W klasycznym
        // układzie VAG-a leży w oknie map, którego suma główna nie liczy, i wtedy kolejność jest obojętna — ale
        // gdy leży w zakresie liczonym, zapisanie rekordu zmienia sumę główną. Liczenie sumy głównej na końcu
        // daje wynik zgodny w obu układach; odwrotna kolejność zostawiałaby w tym drugim nieaktualną sumę
        // główną, czyli wsad, który sterownik odrzuci.
        findMultipoint(image)?.forEach { d ->
            val computed = wordSum(image, d.start, d.end) ?: return@forEach
            if (computed != d.stored) {
                writeU32le(image, d.rec + 8, computed)
                writeU32le(image, d.rec + 12, computed.inv())
                fixes.add(
                    ChecksumFix(
                        "wielopunktowa@0x%06X".format(d.start),
                        d.rec + 8,
                        d.stored.toLong() and 0xFFFFFFFFL,
                        computed.toLong() and 0xFFFFFFFFL,
                    ),
                )
            }
        }

        // Suma główna: przeliczyć oba zakresy, zapisać wartość i dopełnienie.
        findMain(image)?.let { main ->
            val computed = expectedMain(image, main)
            val stored = readU32le(image, main.finalOff)
            if (computed != null && computed != stored) {
                writeU32le(image, main.finalOff, computed)
                writeU32le(image, main.finalOff + 4, computed.inv())
                fixes.add(
                    ChecksumFix(
                        "ROMSYS (suma główna)",
                        main.finalOff,
                        stored.toLong() and 0xFFFFFFFFL,
                        computed.toLong() and 0xFFFFFFFFL,
                    ),
                )
            }
        }

        val after = verify(image)
        return ChecksumReport(ALGORITHM, after.blocks, fixes)
    }

    // ----------------------------------------------------------------- suma główna

    /**
     * Znajduje strukturę ROMSYS po odcisku niezależnym od danych: 16 bajtów czterech adresów ROM-u
     * `{start1, end1, start2, end2}`, gdzie `start1 == BASE`, `start2 == 0x82_0000`,
     * `end2 == BASE + rozmiar - 1` i `BASE < end1 < start2`.
     */
    private fun findMain(image: ByteArray): MainStruct? {
        val len = image.size
        if (len < MAIN_FINAL_FROM_END + 8) return null
        val end2Addr = BASE + len - 1
        var off = 0
        while (off + 16 <= len) {
            if (readU32le(image, off) == BASE && readU32le(image, off + 8) == RANGE2_START) {
                val e1 = readU32le(image, off + 4)
                val e2 = readU32le(image, off + 12)
                if (e2 == end2Addr && e1 > BASE && e1 < RANGE2_START) {
                    return MainStruct(
                        r1Start = 0,
                        r1End = e1 - BASE,
                        r2Start = RANGE2_START - BASE,
                        r2End = e2 - BASE,
                        finalOff = len - MAIN_FINAL_FROM_END,
                    )
                }
            }
            off += 2
        }
        return null
    }

    /**
     * Oczekiwana suma główna: słowa z obu zakresów, z wyłączeniem 8 bajtów samej pary i doliczeniem
     * [MAIN_PAIR_CONTRIB]. Wynik nie zależy od tego, co w parze aktualnie stoi.
     */
    private fun expectedMain(image: ByteArray, m: MainStruct): Int? {
        val lo = m.finalOff
        val hi = m.finalOff + 8
        val a = wordSumExcluding(image, m.r1Start, m.r1End, lo, hi) ?: return null
        val b = wordSumExcluding(image, m.r2Start, m.r2End, lo, hi) ?: return null
        return a + b + MAIN_PAIR_CONTRIB
    }

    // ------------------------------------------------------------ tablica wielopunktowa

    /**
     * Czy 16 bajtów pod [off] to poprawny strukturalnie rekord: oba adresy w ROM-ie, `start < end`, a zapisane
     * dopełnienie spójne (`suma == ~dopełnienie`). Test dopełnienia działa też wtedy, gdy sumowane **dane**
     * się zmieniły — dlatego rozpoznaje tablicę w zmodyfikowanym wsadzie.
     */
    private fun parseDesc(image: ByteArray, off: Int): Desc? {
        if (off + 16 > image.size) return null
        val s = readU32le(image, off)
        val e = readU32le(image, off + 4)
        val v = readU32le(image, off + 8)
        val iv = readU32le(image, off + 12)
        if (s == TERMINATOR) return null
        val su = s.toLong() and 0xFFFFFFFFL
        val eu = e.toLong() and 0xFFFFFFFFL
        val baseU = BASE.toLong()
        if (su < baseU || eu < baseU || su >= eu) return null
        val fs = (su - baseU).toInt()
        val fe = (eu - baseU).toInt()
        if (fe >= image.size) return null
        if (v != iv.inv()) return null
        return Desc(off, fs, fe, v)
    }

    /** Ile kolejnych poprawnych rekordów zaczyna się pod [off]. */
    private fun runLen(image: ByteArray, off: Int): Int {
        var p = off
        var n = 0
        while (p + 16 <= image.size) {
            if (parseDesc(image, p) != null) {
                n++
                p += 16
            } else {
                break
            }
        }
        return n
    }

    /** Najdłuższy ciąg poprawnych rekordów, o ile sięga [MIN_MULTIPOINT]. Przy remisie wygrywa mniejszy adres. */
    private fun findMultipoint(image: ByteArray): List<Desc>? {
        val len = image.size
        var bestOff = 0
        var bestLen = 0
        var off = 0
        while (off + 16 <= len) {
            val n = runLen(image, off)
            if (n > bestLen) {
                bestLen = n
                bestOff = off
            }
            off += if (n > 1) n * 16 else 2
        }
        if (bestLen < MIN_MULTIPOINT) return null
        val out = ArrayList<Desc>(bestLen)
        var p = bestOff
        repeat(bestLen) {
            val d = parseDesc(image, p) ?: return null
            out.add(d)
            p += 16
        }
        return out
    }

    // ------------------------------------------------------------------- liczenie

    /**
     * Suma 16-bitowych słów little-endian po **domkniętym** zakresie `[start, end]` (przesunięcia w pliku),
     * krokiem co dwa bajty, włącznie ze słowem zawierającym [end]. null, gdy zakres wychodzi poza plik.
     */
    fun wordSum(image: ByteArray, start: Int, end: Int): Int? = wordSumExcluding(image, start, end, 0, 0)

    /** Jak [wordSum], ale słowa z `[skipLo, skipHi)` są pomijane. */
    private fun wordSumExcluding(image: ByteArray, start: Int, end: Int, skipLo: Int, skipHi: Int): Int? {
        if (start < 0 || start > end || end >= image.size) return null
        var acc = 0
        var i = start
        while (i <= end) {
            if (i < skipLo || i >= skipHi) acc += readU16le(image, i)
            i += 2
        }
        return acc
    }

    private fun readU16le(b: ByteArray, at: Int): Int {
        if (at + 1 >= b.size) return b.getOrNull(at)?.toInt()?.and(0xFF) ?: 0
        return (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32le(b: ByteArray, at: Int): Int {
        if (at < 0 || at + 4 > b.size) return 0
        return (b[at].toInt() and 0xFF) or
            ((b[at + 1].toInt() and 0xFF) shl 8) or
            ((b[at + 2].toInt() and 0xFF) shl 16) or
            ((b[at + 3].toInt() and 0xFF) shl 24)
    }

    private fun writeU32le(b: ByteArray, at: Int, v: Int) {
        if (at < 0 || at + 4 > b.size) return
        b[at] = v.toByte()
        b[at + 1] = (v ushr 8).toByte()
        b[at + 2] = (v ushr 16).toByte()
        b[at + 3] = (v ushr 24).toByte()
    }

    const val ALGORITHM: String = "me7"
}
