package tunetoolbox.ecudef

import tunetoolbox.map.CellFormat
import tunetoolbox.map.MapDefinition
import tunetoolbox.map.SignRule
import tunetoolbox.util.Json
import tunetoolbox.util.JsonValue

/**
 * Definicja sterownika w formacie OpenTune (`ecudefs/<nazwa>.json`).
 *
 * Czemu to tu jest: edytor map umie pokazać dowolną tablicę, ale tylko wtedy, gdy ktoś poda jej adres — a adresy
 * map zależą od wersji oprogramowania, nie od modelu auta. OpenTune zebrał je dla kilku rodzin sterowników i
 * **każdą mapę opisał tym, skąd pochodzi** (pole [MapEntry.notes] zaczyna się od `CONFIDENCE:`). Ta klasa
 * czyta te pliki i zamienia mapy na [MapDefinition], których używa edytor.
 *
 * Czego ta klasa nie robi: nie uznaje definicji za pewnik. Adres z definicji trafia do edytora razem z notatką o
 * pochodzeniu i ostrzeżeniem o wersji oprogramowania, bo zapis pod zły adres psuje wsad po cichu.
 */
class EcuDefinition(
    val id: String,
    val name: String,
    val maker: String,
    val family: String,
    val notes: String,
    /** `vwtp20`, `isotp`, `kwp2000`, `kline`… — czym sterownik gada. */
    val protocol: String,
    val diagLayer: String,
    val flashSize: Int,
    val checksum: String,
    val regions: List<Region>,
    val maps: List<MapEntry>,
    /** Fragmenty numerów części i oprogramowania, po których poznaje się ten sterownik. */
    val partNumbers: List<String>,
    val swNumbers: List<String>,
    /** Skąd wzięte i na czym sprawdzone (`real-image-tested`, `synthetic`…). */
    val evidence: String,
    val sources: List<String>,
) {
    class Region(val name: String, val address: Int, val length: Int, val writable: Boolean)

    /** Jedna mapa z definicji, jeszcze bez związku z konkretnym wsadem. */
    class MapEntry(
        val name: String,
        val notes: String,
        val address: Int,
        val dataType: String,
        val endian: String,
        val rows: Int,
        val cols: Int,
        val factor: Double,
        val offset: Double,
        val unit: String,
        val xAxis: Axis?,
        val yAxis: Axis?,
        val min: Double?,
        val max: Double?,
    ) {
        /**
         * Jak pewna jest ta mapa. OpenTune zapisuje to na początku notatki (`CONFIDENCE: HIGH`), bo część map
         * jest wyprowadzona z porównania prawdziwych wsadów, a część zgadnięta z nagłówka w obrazie.
         */
        val confidence: Confidence
            get() {
                val n = notes.uppercase()
                return when {
                    n.startsWith("CONFIDENCE: HIGH") -> Confidence.High
                    n.startsWith("CONFIDENCE: MEDIUM") -> Confidence.Medium
                    n.startsWith("CONFIDENCE: LOW") -> Confidence.Low
                    else -> Confidence.Unknown
                }
            }

        val cell: CellFormat?
            get() {
                val bytes = when (dataType.lowercase()) {
                    "u8", "s8", "i8" -> 1
                    "u16", "s16", "i16" -> 2
                    else -> return null
                }
                val signed = dataType.lowercase().startsWith("s") || dataType.lowercase().startsWith("i")
                return CellFormat(
                    bytes = bytes,
                    bigEndian = !endian.equals("little", true),
                    sign = if (signed) SignRule.TwosComplement else SignRule.Unsigned,
                )
            }

        /** Zamiana na definicję, którą rozumie edytor map. null, gdy formatu komórki nie da się odwzorować. */
        fun toMapDefinition(category: String): MapDefinition? {
            val c = cell ?: return null
            val axisCell = xAxis?.cell ?: yAxis?.cell ?: c
            return MapDefinition(
                name = name,
                address = address,
                columns = cols.coerceAtLeast(1),
                rows = rows.coerceAtLeast(1),
                cell = c,
                factor = factor,
                offset = offset,
                unit = unit,
                xAxisAddress = xAxis?.address ?: 0,
                yAxisAddress = yAxis?.address ?: 0,
                axisCell = axisCell,
                xAxisFactor = xAxis?.factor ?: 1.0,
                xAxisOffset = xAxis?.offset ?: 0.0,
                yAxisFactor = yAxis?.factor ?: 1.0,
                yAxisOffset = yAxis?.offset ?: 0.0,
                xUnit = xAxis?.unit.orEmpty(),
                yUnit = yAxis?.unit.orEmpty(),
                category = category,
            )
        }
    }

    class Axis(
        val name: String,
        val unit: String,
        val count: Int,
        val address: Int,
        val dataType: String,
        val endian: String,
        val factor: Double,
        val offset: Double,
    ) {
        val cell: CellFormat?
            get() {
                val bytes = when (dataType.lowercase()) {
                    "u8", "s8", "i8" -> 1
                    "u16", "s16", "i16" -> 2
                    else -> return null
                }
                val signed = dataType.lowercase().startsWith("s") || dataType.lowercase().startsWith("i")
                return CellFormat(bytes, !endian.equals("little", true), if (signed) SignRule.TwosComplement else SignRule.Unsigned)
            }
    }

    enum class Confidence { High, Medium, Low, Unknown }

    /** Mapy z tej definicji, które mieszczą się we wsadzie o takim rozmiarze. */
    fun mapsFor(imageSize: Int): List<MapDefinition> =
        maps.mapNotNull { it.toMapDefinition("$name — z definicji") }
            .filter { it.fitsIn(imageSize) }

    /** Czy rozmiar wsadu zgadza się z tym, czego definicja dotyczy. */
    fun matchesSize(imageSize: Int): Boolean = flashSize == 0 || flashSize == imageSize

    companion object {
        /** Czyta definicję z tekstu JSON. null, gdy to nie jest definicja sterownika. */
        fun parse(text: String): EcuDefinition? {
            val root = Json.parseOrNull(text) ?: return null
            return from(root)
        }

        fun from(root: JsonValue): EcuDefinition? {
            val id = root["id"]?.asString ?: return null
            val name = root["name"]?.asString ?: id
            val prov = root["provenance"]
            val ident = root["identify"]
            return EcuDefinition(
                id = id,
                name = name,
                maker = root["maker"]?.asString.orEmpty(),
                family = root["family"]?.asString.orEmpty(),
                notes = root["notes"]?.asString.orEmpty(),
                protocol = root["protocol"]?.asString.orEmpty(),
                diagLayer = root["diag_layer"]?.asString.orEmpty(),
                flashSize = root["flash_size"]?.asInt ?: 0,
                checksum = root["checksum"]?.asString.orEmpty(),
                regions = root["regions"]?.asList.orEmpty().mapNotNull { r ->
                    val reg = r["region"] ?: return@mapNotNull null
                    val a = reg["address"]?.asInt ?: return@mapNotNull null
                    val l = reg["length"]?.asInt ?: return@mapNotNull null
                    Region(r["name"]?.asString.orEmpty(), a, l, r["writable"]?.asBool ?: false)
                },
                maps = root["maps"]?.asList.orEmpty().mapNotNull { mapEntry(it) },
                partNumbers = ident?.get("part_numbers")?.asStringList.orEmpty(),
                swNumbers = ident?.get("sw_numbers")?.asStringList.orEmpty(),
                evidence = prov?.get("evidence")?.asString.orEmpty(),
                sources = prov?.get("sources")?.asStringList.orEmpty(),
            )
        }

        private fun mapEntry(m: JsonValue): MapEntry? {
            val name = m["name"]?.asString ?: return null
            val address = m["address"]?.asInt ?: return null
            val scaling = m["scaling"]
            return MapEntry(
                name = name,
                notes = m["notes"]?.asString.orEmpty(),
                address = address,
                dataType = m["data_type"]?.asString ?: "u16",
                endian = m["endian"]?.asString ?: "big",
                rows = m["rows"]?.asInt ?: 1,
                cols = m["cols"]?.asInt ?: 1,
                factor = scaling?.get("factor")?.asDouble ?: 1.0,
                offset = scaling?.get("offset")?.asDouble ?: 0.0,
                unit = m["unit"]?.asString.orEmpty(),
                xAxis = axis(m["x_axis"]),
                yAxis = axis(m["y_axis"]),
                min = m["min"]?.asDouble,
                max = m["max"]?.asDouble,
            )
        }

        private fun axis(a: JsonValue?): Axis? {
            if (a == null || a is JsonValue.Null) return null
            val address = a["address"]?.asInt ?: return null
            val scaling = a["scaling"]
            return Axis(
                name = a["name"]?.asString.orEmpty(),
                unit = a["unit"]?.asString.orEmpty(),
                count = a["count"]?.asInt ?: 0,
                address = address,
                dataType = a["data_type"]?.asString ?: "u16",
                endian = a["endian"]?.asString ?: "big",
                factor = scaling?.get("factor")?.asDouble ?: 1.0,
                offset = scaling?.get("offset")?.asDouble ?: 0.0,
            )
        }
    }
}
