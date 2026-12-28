package tunetoolbox.util

/**
 * Minimalny czytnik JSON-a.
 *
 * Po co własny: moduł `core` jest czystym Kotlinem bez żadnej biblioteki zewnętrznej (to samo źródło kompiluje
 * się na Androidzie i w testach rdzenia uruchamianych zwykłą `javą`), a definicje sterowników z OpenTune są
 * JSON-em. Parser obsługuje pełną składnię RFC 8259 oprócz rzeczy, których te pliki nie używają — i zamiast
 * zgadywać przy błędzie, podaje pozycję znaku, na którym się zatrzymał.
 */
sealed class JsonValue {
    data object Null : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    data class Num(val value: Double) : JsonValue()
    data class Str(val value: String) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Obj(val fields: Map<String, JsonValue>) : JsonValue()

    /** Pole obiektu albo null, gdy to nie obiekt lub pola nie ma. */
    operator fun get(key: String): JsonValue? = (this as? Obj)?.fields?.get(key)

    /** Element tablicy albo null. */
    operator fun get(index: Int): JsonValue? = (this as? Arr)?.items?.getOrNull(index)

    val asString: String? get() = (this as? Str)?.value
    val asDouble: Double? get() = (this as? Num)?.value
    val asBool: Boolean? get() = (this as? Bool)?.value
    val asList: List<JsonValue> get() = (this as? Arr)?.items ?: emptyList()

    /**
     * Liczba całkowita. JSON nie rozróżnia typów liczbowych, a adresy w definicjach bywają zapisane i jako
     * `393216`, i jako `"0x60000"`, więc tekst z przedrostkiem `0x` też się tu liczy.
     */
    val asInt: Int?
        get() = when (this) {
            is Num -> if (value.isFinite() && value >= Int.MIN_VALUE.toDouble() && value <= Int.MAX_VALUE.toDouble()) value.toInt() else null
            is Str -> parseIntLiteral(value)
            else -> null
        }

    val asLong: Long?
        get() = when (this) {
            is Num -> if (value.isFinite()) value.toLong() else null
            is Str -> parseIntLiteral(value)?.toLong()
            else -> null
        }

    /** Lista tekstów — pomija elementy, które tekstem nie są. */
    val asStringList: List<String> get() = asList.mapNotNull { it.asString }

    companion object {
        private fun parseIntLiteral(s: String): Int? {
            val t = s.trim()
            if (t.isEmpty()) return null
            return if (t.startsWith("0x") || t.startsWith("0X")) t.substring(2).toIntOrNull(16)
            else t.toIntOrNull()
        }
    }
}

class JsonException(message: String) : Exception(message)

object Json {
    /** Parsuje cały dokument. Rzuca [JsonException] z pozycją znaku, gdy tekst nie jest poprawnym JSON-em. */
    fun parse(text: String): JsonValue {
        val p = Parser(text)
        p.skipWs()
        val v = p.value()
        p.skipWs()
        if (!p.atEnd) p.fail("nadmiarowy tekst za wartością")
        return v
    }

    /** Jak [parse], ale zamiast rzucać zwraca null. */
    fun parseOrNull(text: String): JsonValue? = try {
        parse(text)
    } catch (_: Exception) {
        null
    }

    private class Parser(private val s: String) {
        private var i = 0
        val atEnd: Boolean get() = i >= s.length

        fun fail(why: String): Nothing = throw JsonException("JSON, znak $i: $why")

        fun skipWs() {
            while (i < s.length && (s[i] == ' ' || s[i] == '\t' || s[i] == '\n' || s[i] == '\r')) i++
        }

        fun value(): JsonValue {
            if (atEnd) fail("spodziewałem się wartości, a tekst się skończył")
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> JsonValue.Str(str())
                't' -> literal("true", JsonValue.Bool(true))
                'f' -> literal("false", JsonValue.Bool(false))
                'n' -> literal("null", JsonValue.Null)
                else -> num()
            }
        }

        private fun literal(word: String, v: JsonValue): JsonValue {
            if (!s.startsWith(word, i)) fail("nieznana wartość")
            i += word.length
            return v
        }

        private fun obj(): JsonValue {
            i++ // {
            val out = LinkedHashMap<String, JsonValue>()
            skipWs()
            if (!atEnd && s[i] == '}') { i++; return JsonValue.Obj(out) }
            while (true) {
                skipWs()
                if (atEnd || s[i] != '"') fail("nazwa pola musi być w cudzysłowie")
                val k = str()
                skipWs()
                if (atEnd || s[i] != ':') fail("po nazwie pola brakuje dwukropka")
                i++
                skipWs()
                out[k] = value()
                skipWs()
                if (atEnd) fail("niedomknięty obiekt")
                when (s[i]) {
                    ',' -> i++
                    '}' -> { i++; return JsonValue.Obj(out) }
                    else -> fail("spodziewałem się przecinka albo }")
                }
            }
        }

        private fun arr(): JsonValue {
            i++ // [
            val out = ArrayList<JsonValue>()
            skipWs()
            if (!atEnd && s[i] == ']') { i++; return JsonValue.Arr(out) }
            while (true) {
                skipWs()
                out.add(value())
                skipWs()
                if (atEnd) fail("niedomknięta tablica")
                when (s[i]) {
                    ',' -> i++
                    ']' -> { i++; return JsonValue.Arr(out) }
                    else -> fail("spodziewałem się przecinka albo ]")
                }
            }
        }

        private fun str(): String {
            i++ // "
            val sb = StringBuilder()
            while (true) {
                if (atEnd) fail("niedomknięty napis")
                when (val c = s[i]) {
                    '"' -> { i++; return sb.toString() }
                    '\\' -> {
                        i++
                        if (atEnd) fail("niedomknięta sekwencja ucieczki")
                        when (val e = s[i]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 >= s.length) fail("skrócona sekwencja \\u")
                                val hex = s.substring(i + 1, i + 5)
                                val code = hex.toIntOrNull(16) ?: fail("\\u$hex to nie liczba szesnastkowa")
                                sb.append(code.toChar())
                                i += 4
                            }
                            // Katalogi opendbc trzymają bajty firmware jako \xNN — to nie jest standardowy JSON,
                            // ale pliki z OpenTune tak wyglądają, więc czytamy to zamiast się wywracać.
                            'x' -> {
                                if (i + 2 >= s.length) fail("skrócona sekwencja \\x")
                                val hex = s.substring(i + 1, i + 3)
                                val code = hex.toIntOrNull(16) ?: fail("\\x$hex to nie liczba szesnastkowa")
                                sb.append(code.toChar())
                                i += 2
                            }
                            else -> fail("nieznana sekwencja ucieczki \\$e")
                        }
                        i++
                    }
                    else -> { sb.append(c); i++ }
                }
            }
        }

        private fun num(): JsonValue {
            val start = i
            if (!atEnd && (s[i] == '-' || s[i] == '+')) i++
            var digits = 0
            while (i < s.length && s[i].isDigit()) { i++; digits++ }
            if (i < s.length && s[i] == '.') {
                i++
                while (i < s.length && s[i].isDigit()) { i++; digits++ }
            }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                i++
                if (i < s.length && (s[i] == '-' || s[i] == '+')) i++
                while (i < s.length && s[i].isDigit()) i++
            }
            if (digits == 0) fail("to nie jest liczba")
            val raw = s.substring(start, i)
            return JsonValue.Num(raw.toDoubleOrNull() ?: fail("nie umiem odczytać liczby „$raw”"))
        }
    }
}
