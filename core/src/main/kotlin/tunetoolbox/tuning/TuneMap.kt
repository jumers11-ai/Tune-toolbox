package tunetoolbox.tuning

import tunetoolbox.map.MapDefinition
import tunetoolbox.model.SymbolHelper

/**
 * Mapa widziana oczami narzędzi strojeniowych: gdzie leży, jaki ma kształt, jak przeliczać komórki i osie.
 *
 * Po co osobny typ, skoro w aplikacji są już [SymbolHelper] i [MapDefinition]: narzędzia przeniesione z
 * projektu ECU tuner pracują na bardzo prostym opisie mapy (adres, rozmiar, mnożnik, offset, znak, adresy i
 * skale osi), a oba istniejące typy niosą go w innym układzie pól — [SymbolHelper] jeszcze z odwróconą
 * konwencją osi po oryginale z Windowsa. Jedna konwersja w jednym miejscu jest tańsza niż tłumaczenie jej w
 * każdym narzędziu z osobna.
 *
 * Ten typ zakłada komórki **16-bitowe little-endian**, bo takie są mapy EDC15P (rdzeń C167) i takie są
 * wszystkie narzędzia w tym pliku. Mapy EDC16 (big-endian) obsługuje edytor przez [MapDefinition], ale te
 * narzędzia ich nie dotykają — stąd [fromDefinition] zwraca null dla komórki big-endian zamiast policzyć coś
 * z odwróconymi bajtami.
 */
class TuneMap(
    val name: String,
    /** Adres pierwszej komórki w pliku. */
    val address: Int,
    /** Liczba kolumn. */
    val nx: Int,
    /** Liczba wierszy. */
    val ny: Int,
    val factor: Double,
    val offset: Double,
    val signed: Boolean,
    val unit: String = "",
    /** Adres wartości osi poziomej; 0, gdy osi nie ma. */
    val xAxisAddress: Int = 0,
    val xFactor: Double = 1.0,
    val xOffset: Double = 0.0,
    /** Adres wartości osi pionowej; 0, gdy osi nie ma. */
    val yAxisAddress: Int = 0,
    val yFactor: Double = 1.0,
    val yOffset: Double = 0.0,
) {
    val cellCount: Int get() = nx * ny
    val lengthBytes: Int get() = cellCount * 2

    fun fitsIn(size: Int): Boolean =
        address >= 0 && nx > 0 && ny > 0 && address.toLong() + lengthBytes <= size

    /** Przesunięcie komórki o indeksie [i] (w kolejności: wiersz po wierszu). */
    fun cellOffset(i: Int): Int = address + 2 * i

    /** Wartość fizyczna komórki [i]. */
    fun realAt(image: ByteArray, i: Int): Double =
        realOf(u16(image, cellOffset(i)))

    /** Wartość fizyczna z surowej liczby. */
    fun realOf(raw: Int): Double {
        var r = raw
        if (signed && r >= 0x8000) r -= 0x10000
        return r * factor + offset
    }

    /** Surowa liczba z wartości fizycznej, przycięta do zakresu komórki. */
    fun rawOf(real: Double): Int {
        val f = if (factor != 0.0) factor else 1.0
        var raw = Math.round((real - offset) / f).toInt()
        if (signed && raw < 0) raw += 0x10000
        return raw.coerceIn(0, 0xFFFF)
    }

    /** Wartości osi poziomej (puste, gdy osi nie ma). */
    fun xAxis(image: ByteArray): DoubleArray = axisValues(image, xAxisAddress, nx, xFactor, xOffset)

    /** Wartości osi pionowej (puste, gdy osi nie ma). */
    fun yAxis(image: ByteArray): DoubleArray = axisValues(image, yAxisAddress, ny, yFactor, yOffset)

    private fun axisValues(image: ByteArray, addr: Int, n: Int, f: Double, o: Double): DoubleArray {
        if (addr <= 0 || n <= 0) return DoubleArray(0)
        if (addr + 2 * n > image.size) return DoubleArray(0)
        return DoubleArray(n) { u16(image, addr + 2 * it) * f + o }
    }

    companion object {
        fun u16(image: ByteArray, at: Int): Int {
            if (at < 0 || at + 1 >= image.size) return 0
            return (image[at].toInt() and 0xFF) or ((image[at + 1].toInt() and 0xFF) shl 8)
        }

        fun setU16(image: ByteArray, at: Int, value: Int) {
            if (at < 0 || at + 1 >= image.size) return
            image[at] = value.toByte()
            image[at + 1] = (value ushr 8).toByte()
        }

        /**
         * Mapa z symbolu edytora.
         *
         * Uwaga na konwencję osi: edytor odziedziczył po oryginale układ, w którym liczba kolumn siedzi w
         * `Y_axis_length`, a liczba wierszy w `X_axis_length` (patrz [MapDefinition.toSymbol]). Tu jest to
         * odkręcone raz, żeby narzędzia mogły myśleć w kategoriach „kolumny i wiersze”.
         */
        fun fromSymbol(sh: SymbolHelper): TuneMap? {
            val cols = sh.Y_axis_length
            val rows = sh.X_axis_length
            if (cols <= 0 || rows <= 0) return null
            return TuneMap(
                name = sh.Varname.orEmpty().ifBlank { sh.Userdescription.orEmpty() },
                address = sh.Flash_start_address.toInt(),
                nx = cols,
                ny = rows,
                factor = sh.Correction,
                offset = sh.Offset,
                // Edytor czyta mapy EDC15 regułą „ujemne dopiero powyżej 0xF000”; dla narzędzi liczy się
                // tylko to, czy górna połowa zakresu jest ujemna, więc bierzemy uzupełnienie do dwóch.
                signed = true,
                unit = sh.Z_axis_descr.orEmpty(),
                xAxisAddress = sh.Y_axis_address,
                xFactor = sh.Y_axis_correction,
                xOffset = sh.Y_axis_offset,
                yAxisAddress = sh.X_axis_address,
                yFactor = sh.X_axis_correction,
                yOffset = sh.X_axis_offset,
            )
        }

        /** Mapa z definicji. null, gdy komórka nie jest 16-bitowa little-endian. */
        fun fromDefinition(def: MapDefinition): TuneMap? {
            if (def.cell.bytes != 2 || def.cell.bigEndian) return null
            return TuneMap(
                name = def.name,
                address = def.address,
                nx = def.columns,
                ny = def.rows,
                factor = def.factor,
                offset = def.offset,
                signed = def.cell.sign != tunetoolbox.map.SignRule.Unsigned,
                unit = def.unit,
                xAxisAddress = def.xAxisAddress,
                xFactor = def.xAxisFactor,
                xOffset = def.xAxisOffset,
                yAxisAddress = def.yAxisAddress,
                yFactor = def.yAxisFactor,
                yOffset = def.yAxisOffset,
            )
        }

        /** Mapy z listy symboli edytora, bez tych, których nie da się odwzorować. */
        fun fromSymbols(symbols: Iterable<SymbolHelper>): List<TuneMap> =
            symbols.mapNotNull { fromSymbol(it) }.filter { it.name.isNotBlank() }
    }
}
