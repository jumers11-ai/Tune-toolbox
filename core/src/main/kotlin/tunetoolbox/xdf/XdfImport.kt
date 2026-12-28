package tunetoolbox.xdf

import org.w3c.dom.Element
import org.w3c.dom.Node
import tunetoolbox.map.CellFormat
import tunetoolbox.map.MapDefinition
import tunetoolbox.map.SignRule
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Import definicji map z plików **TunerPro XDF**.
 *
 * Po co: wszystkie adresy map w tej aplikacji muszą skądś pochodzić, bo zależą od wersji oprogramowania
 * sterownika, a nie od modelu auta. XDF to format, w którym krąży większość społecznościowych definicji —
 * jeden plik opisuje dziesiątki map konkretnego oprogramowania. Ten czytnik zamienia je na [MapDefinition],
 * czyli dokładnie to, czym posługuje się edytor.
 *
 * Przeniesione z OpenTune (`crates/opentune-definitions/src/xdf`, GPL-3.0-or-later): te same nazwy pól, ten sam
 * sposób czytania `mmedtypeflags`, to samo podejście do wzorów przeliczających.
 *
 * # Co jest importowane
 *
 * Każdy `<XDFTABLE>` z osią `z` (wartości) o podanym adresie. Z osi `z` bierze się adres, liczbę wierszy i
 * kolumn, rozmiar i znakowanie komórki; z osi `x` i `y` — adresy i jednostki osi; z `<MATH equation>` —
 * mnożnik i offset.
 *
 * # Czego ten czytnik NIE robi
 *
 * * **Nie zgaduje nieliniowych wzorów.** Mapa z wzorem, który nie jest funkcją liniową `X`, importuje się bez
 *   przeliczania (mnożnik 1, offset 0) i trafia na listę ostrzeżeń. Dopasowany „na oko" mnożnik pokazywałby
 *   wartości wyglądające sensownie i nieprawdziwe.
 * * **Nie obraca map po cichu.** Flaga `swapxy` (0x04) znaczy, że dane leżą transponowane. Czytnik ją
 *   rozpoznaje i ostrzega, ale sam nie przestawia wierszy z kolumnami — pomyłka w orientacji przy zapisie
 *   rozsypuje mapę.
 * * **Nie udaje, że rozumie wszystko.** Komórki inne niż 8/16-bitowe całkowite są pomijane z wpisem na liście
 *   ostrzeżeń (edytor ma komórki 1- i 2-bajtowe).
 */
class XdfImport(
    /** Tytuł definicji z nagłówka pliku. */
    val title: String,
    /** Mapy gotowe dla edytora. */
    val maps: List<MapDefinition>,
    /** Co zostało pominięte albo wymaga sprawdzenia — z nazwą mapy, której dotyczy. */
    val warnings: List<String>,
    /** Ile tablic plik zawierał (łącznie z pominiętymi). */
    val tableCount: Int,
) {
    val summary: String
        get() = buildString {
            append("Wczytałem ${maps.size} z $tableCount map")
            if (title.isNotBlank()) append(" z definicji „$title”")
            append(".")
            if (warnings.isNotEmpty()) append(" Do sprawdzenia: ${warnings.size}.")
        }

    companion object {
        /** Flagi `mmedtypeflags` z XDF-a. */
        private const val FLAG_SIGNED = 0x01
        private const val FLAG_LSB_FIRST = 0x02
        private const val FLAG_SWAP_XY = 0x04
        private const val FLAG_FLOAT = 0x10000

        /**
         * Czyta plik XDF.
         *
         * @param text zawartość pliku.
         * @param imageSize rozmiar otwartego wsadu — mapy, które się w nim nie mieszczą, są odrzucane z
         *   ostrzeżeniem, bo definicja bywa dla innego rozmiaru odczytu niż otwarty plik.
         */
        fun parse(text: String, imageSize: Int = Int.MAX_VALUE): XdfImport {
            val warnings = ArrayList<String>()
            val doc = try {
                val f = DocumentBuilderFactory.newInstance()
                // Definicja z sieci jest danymi, nie programem: żadnych encji zewnętrznych ani DTD.
                runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
                f.isXIncludeAware = false
                f.isExpandEntityReferences = false
                val builder = f.newDocumentBuilder()
                // Bez tego parser wypisuje błędy wprost na standardowe wyjście błędów — w aplikacji nikt tego
                // nie zobaczy, a i tak zgłaszamy je dalej jako ostrzeżenia z treścią po polsku.
                builder.setErrorHandler(object : org.xml.sax.ErrorHandler {
                    override fun warning(e: org.xml.sax.SAXParseException) = Unit
                    override fun error(e: org.xml.sax.SAXParseException) = throw e
                    override fun fatalError(e: org.xml.sax.SAXParseException) = throw e
                })
                builder.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
            } catch (e: Exception) {
                return XdfImport("", emptyList(), listOf("To nie jest poprawny plik XDF: ${e.message}"), 0)
            }
            val root = doc.documentElement
                ?: return XdfImport("", emptyList(), listOf("Pusty plik XDF."), 0)

            val header = firstChild(root, "XDFHEADER")
            val title = header?.let { childText(it, "deftitle") }.orEmpty().trim()

            // BASEOFFSET przesuwa wszystkie adresy w pliku: albo dodaje, albo odejmuje.
            var baseOffset = 0
            var baseSubtract = false
            header?.let { h ->
                firstChild(h, "BASEOFFSET")?.let { bo ->
                    baseOffset = parseNum(bo.getAttribute("offset")) ?: 0
                    baseSubtract = (parseNum(bo.getAttribute("subtract")) ?: 0) != 0
                }
            }

            // DEFAULTS ustala, co przyjąć, gdy tablica nie podaje rozmiaru ani flag.
            var defaultSizeBits: Int? = null
            var defaultSigned = false
            var defaultLsbFirst = false
            var defaultFloat = false
            header?.let { h ->
                firstChild(h, "DEFAULTS")?.let { d ->
                    defaultSizeBits = parseNum(d.getAttribute("datasizeinbits"))
                    defaultSigned = (parseNum(d.getAttribute("signed")) ?: 0) != 0
                    defaultLsbFirst = (parseNum(d.getAttribute("lsbfirst")) ?: 0) != 0
                    defaultFloat = (parseNum(d.getAttribute("float")) ?: 0) != 0
                }
            }

            // Kategorie: tablica wskazuje je numerem (1-based w CATEGORYMEM).
            val categories = HashMap<Int, String>()
            header?.let { h ->
                for (c in children(h, "CATEGORY")) {
                    val idx = parseNum(c.getAttribute("index")) ?: continue
                    val nm = c.getAttribute("name")
                    if (nm.isNotBlank()) categories[idx] = nm
                }
            }

            val tables = children(root, "XDFTABLE")
            val maps = ArrayList<MapDefinition>(tables.size)

            for (t in tables) {
                val name = childText(t, "title")?.trim().takeUnless { it.isNullOrBlank() }
                    ?: "tablica ${t.getAttribute("uniqueid")}"

                val z = axis(t, "z")
                if (z == null) {
                    warnings.add("„$name”: tablica nie ma osi wartości (z) — pominięta.")
                    continue
                }
                val emb = firstChild(z, "EMBEDDEDDATA")
                val addrRaw = emb?.let { parseNum(it.getAttribute("mmedaddress")) }
                if (emb == null || addrRaw == null) {
                    warnings.add("„$name”: oś wartości nie podaje adresu — pominięta.")
                    continue
                }
                val address = if (baseSubtract) addrRaw - baseOffset else addrRaw + baseOffset

                val sizeBits = parseNum(emb.getAttribute("mmedelementsizebits")) ?: defaultSizeBits
                if (sizeBits == null) {
                    warnings.add("„$name”: nie podano rozmiaru komórki ani domyślnego w nagłówku — pominięta.")
                    continue
                }
                var flags = parseNum(emb.getAttribute("mmedtypeflags"))
                if (flags == null) {
                    var f = 0
                    if (defaultSigned) f = f or FLAG_SIGNED
                    if (defaultFloat) f = f or FLAG_FLOAT
                    if (defaultLsbFirst && sizeBits > 8) f = f or FLAG_LSB_FIRST
                    if (f != 0) {
                        warnings.add(
                            "„$name”: brak mmedtypeflags — przyjąłem ustawienia domyślne z nagłówka pliku. " +
                                "Sprawdź wartości na znanym wsadzie, zanim coś zapiszesz.",
                        )
                    }
                    flags = f
                }
                if (flags and FLAG_FLOAT != 0) {
                    warnings.add("„$name”: komórki zmiennoprzecinkowe — edytor ich nie obsługuje, pominięta.")
                    continue
                }
                val cell = cellFormat(sizeBits, flags)
                if (cell == null) {
                    warnings.add("„$name”: komórka $sizeBits-bitowa — edytor obsługuje 8 i 16 bitów, pominięta.")
                    continue
                }
                if (flags and FLAG_SWAP_XY != 0) {
                    warnings.add(
                        "„$name”: ustawiona flaga swapxy — dane leżą transponowane. Nie przestawiam ich sam; " +
                            "sprawdź, czy wiersze i kolumny się zgadzają, zanim zapiszesz.",
                    )
                }

                val rows = parseNum(emb.getAttribute("mmedrowcount")) ?: 1
                val cols = parseNum(emb.getAttribute("mmedcolcount")) ?: 1
                if (rows <= 0 || cols <= 0) {
                    warnings.add("„$name”: rozmiar tablicy ${rows}x$cols nie ma sensu — pominięta.")
                    continue
                }

                // Przeliczenie wartości.
                var factor = 1.0
                var offset = 0.0
                when (val fit = equationOf(z)) {
                    is LinearFit.Linear -> {
                        factor = fit.factor
                        offset = fit.offset
                    }
                    LinearFit.NonLinear -> warnings.add(
                        "„$name”: wzór przeliczający nie jest liniowy — mapa wczytana bez przeliczania " +
                            "(wartości surowe).",
                    )
                    LinearFit.Unparsable -> warnings.add(
                        "„$name”: nie rozumiem wzoru przeliczającego — mapa wczytana bez przeliczania " +
                            "(wartości surowe).",
                    )
                }

                // Osie.
                val xa = axis(t, "x")
                val ya = axis(t, "y")
                val xInfo = axisInfo(xa, baseOffset, baseSubtract, defaultSizeBits)
                val yInfo = axisInfo(ya, baseOffset, baseSubtract, defaultSizeBits)

                val category = categoryOf(t, categories).ifBlank { "Z pliku XDF" }

                val def = MapDefinition(
                    name = name,
                    address = address,
                    columns = cols,
                    rows = rows,
                    cell = cell,
                    factor = factor,
                    offset = offset,
                    unit = childText(z, "units")?.trim().orEmpty(),
                    xAxisAddress = xInfo?.address ?: 0,
                    yAxisAddress = yInfo?.address ?: 0,
                    axisCell = xInfo?.cell ?: yInfo?.cell ?: cell,
                    xAxisFactor = xInfo?.factor ?: 1.0,
                    xAxisOffset = xInfo?.offset ?: 0.0,
                    yAxisFactor = yInfo?.factor ?: 1.0,
                    yAxisOffset = yInfo?.offset ?: 0.0,
                    xUnit = xInfo?.unit.orEmpty(),
                    yUnit = yInfo?.unit.orEmpty(),
                    category = category,
                )

                if (!def.fitsIn(imageSize)) {
                    warnings.add(
                        "„$name”: adres 0x%X i rozmiar ${cols}x$rows wychodzą poza otwarty wsad — pominięta. "
                            .format(address) +
                            "Ta definicja jest zapewne dla innego rozmiaru odczytu.",
                    )
                    continue
                }
                maps.add(def)
            }

            return XdfImport(title, maps, warnings, tables.size)
        }

        private class AxisInfo(
            val address: Int,
            val unit: String,
            val factor: Double,
            val offset: Double,
            val cell: CellFormat?,
        )

        private fun axisInfo(
            ax: Element?,
            baseOffset: Int,
            baseSubtract: Boolean,
            defaultSizeBits: Int?,
        ): AxisInfo? {
            if (ax == null) return null
            val emb = firstChild(ax, "EMBEDDEDDATA") ?: return null
            val raw = parseNum(emb.getAttribute("mmedaddress")) ?: return null
            val address = if (baseSubtract) raw - baseOffset else raw + baseOffset
            val sizeBits = parseNum(emb.getAttribute("mmedelementsizebits")) ?: defaultSizeBits ?: 16
            val flags = parseNum(emb.getAttribute("mmedtypeflags")) ?: 0
            var factor = 1.0
            var offset = 0.0
            (equationOf(ax) as? LinearFit.Linear)?.let {
                factor = it.factor
                offset = it.offset
            }
            return AxisInfo(
                address = address,
                unit = childText(ax, "units")?.trim().orEmpty(),
                factor = factor,
                offset = offset,
                cell = cellFormat(sizeBits, flags),
            )
        }

        private fun cellFormat(sizeBits: Int, flags: Int): CellFormat? {
            val bytes = when (sizeBits) {
                8 -> 1
                16 -> 2
                else -> return null
            }
            val signed = flags and FLAG_SIGNED != 0
            // Brak flagi LSB_FIRST znaczy big-endian (Motorola) — tak jest w XDF-ie domyślnie.
            val bigEndian = flags and FLAG_LSB_FIRST == 0
            return CellFormat(
                bytes = bytes,
                bigEndian = bigEndian,
                sign = if (signed) SignRule.TwosComplement else SignRule.Unsigned,
            )
        }

        private fun equationOf(node: Element): LinearFit {
            val m = firstChild(node, "MATH") ?: return LinearFit.Linear(1.0, 0.0)
            val eq = m.getAttribute("equation")
            if (eq.isNullOrBlank()) return LinearFit.Linear(1.0, 0.0)
            // Wzór z inną zmienną niż X (TunerPro pozwala na odwołania do innych tablic) nie jest funkcją
            // samego X, więc liczenie go i tak zawiedzie — ale zostanie to zgłoszone jako „nie rozumiem".
            return MathExpr.linearFrom(eq)
        }

        /**
         * Nazwa kategorii tablicy.
         *
         * W plikach XDF krążą **dwie konwencje numeracji**, obie spotykane w prawdziwych definicjach: TunerPro
         * zapisuje `CATEGORYMEM category` licząc od jedynki (czyli `category="1"` wskazuje `CATEGORY index="0x0"`),
         * a część narzędzi — na przykład szablon Nexum Studio — liczy od zera. Rozróżnić je można tylko po tym,
         * która wskazuje na zadeklarowaną kategorię, więc próbujemy najpierw konwencji TunerPro, a gdy nie trafia,
         * tej liczonej od zera. Obie sięgają wyłącznie do kategorii zadeklarowanych w nagłówku, więc zła próba może
         * najwyżej nie trafić — nigdy nie wymyśli nazwy grupy.
         */
        private fun categoryOf(table: Element, categories: Map<Int, String>): String {
            for (cm in children(table, "CATEGORYMEM")) {
                val c = parseNum(cm.getAttribute("category")) ?: continue
                categories[c - 1]?.let { return it }
                categories[c]?.let { return it }
            }
            return ""
        }

        private fun axis(table: Element, id: String): Element? =
            children(table, "XDFAXIS").firstOrNull { it.getAttribute("id").equals(id, true) }

        private fun children(parent: Element, tag: String): List<Element> {
            val out = ArrayList<Element>()
            val list = parent.childNodes
            for (i in 0 until list.length) {
                val n = list.item(i)
                if (n.nodeType == Node.ELEMENT_NODE && (n as Element).tagName.equals(tag, true)) out.add(n)
            }
            return out
        }

        private fun firstChild(parent: Element, tag: String): Element? = children(parent, tag).firstOrNull()

        private fun childText(parent: Element, tag: String): String? =
            firstChild(parent, tag)?.textContent

        /** Liczba z atrybutu XDF: dziesiętna albo szesnastkowa z przedrostkiem `0x`. */
        private fun parseNum(s: String?): Int? {
            val t = s?.trim() ?: return null
            if (t.isEmpty()) return null
            return if (t.startsWith("0x", true)) t.substring(2).toLongOrNull(16)?.toInt()
            else t.toLongOrNull()?.toInt()
        }
    }
}
