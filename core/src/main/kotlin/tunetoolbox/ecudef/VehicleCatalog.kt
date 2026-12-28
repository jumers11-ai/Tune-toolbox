package tunetoolbox.ecudef

/**
 * Katalog pojazdów: numer części sterownika → marka, modele, roczniki.
 *
 * Skąd dane: katalog OpenTune, złożony z [opendbc](https://github.com/commaai/opendbc) (comma.ai, MIT) i ręcznie
 * dopisanych wpisów europejskich. Zapisany jako TSV, bo to 998 wierszy odczytywanych raz i wyszukiwanych po
 * przedrostku — JSON z oryginału ważyłby trzy czwarte megabajta, a nie wnosi tu nic więcej.
 *
 * Do czego służy: po odczytaniu numeru części ze sterownika (albo po wpisaniu go ręcznie) aplikacja mówi, w
 * czym ten sterownik jeździł. To wskazówka, nie identyfikacja pojazdu — ten sam numer bywa w kilku modelach, a
 * sterownik mógł zostać przełożony z innego auta.
 */
object VehicleCatalog {
    class Entry(
        val partNumber: String,
        val make: String,
        val models: List<String>,
        val years: String,
        /** Który sterownik w aucie: `engine`, `abs`, `fwdCamera`… */
        val module: String,
    ) {
        /** Jednolinijkowy opis do pokazania na liście. */
        val summary: String
            get() = buildString {
                append(make)
                if (models.isNotEmpty()) {
                    append(" — ")
                    append(models.joinToString(", "))
                }
                if (years.isNotBlank()) append(" ($years)")
            }
    }

    private val entries: List<Entry> by lazy { load() }

    /** Liczba wpisów w katalogu (0, gdy zasobu nie ma). */
    val size: Int get() = entries.size

    /**
     * Wpisy, których numer części zawiera się w podanym tekście albo odwrotnie.
     *
     * Dopasowanie jest obustronne, bo sterownik raz podaje sam numer (`03G906016AB`), a raz cały napis
     * identyfikacyjny z numerem w środku.
     */
    fun lookup(partNumber: String): List<Entry> {
        val needle = normalize(partNumber)
        if (needle.length < 6) return emptyList()
        return entries.filter { e ->
            val p = normalize(e.partNumber)
            p.length >= 6 && (needle.contains(p) || p.contains(needle))
        }
    }

    /** Wszystkie wpisy marki. */
    fun byMake(make: String): List<Entry> = entries.filter { it.make.equals(make, true) }

    /** Marki obecne w katalogu, alfabetycznie. */
    fun makes(): List<String> = entries.map { it.make }.distinct().sorted()

    private fun normalize(s: String): String =
        s.uppercase().filter { it.isLetterOrDigit() }

    private fun load(): List<Entry> {
        val text = VehicleCatalog::class.java.getResourceAsStream("/catalog/vehicles.tsv")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return emptyList()
        val out = ArrayList<Entry>(1024)
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size < 5) continue
            out.add(
                Entry(
                    partNumber = f[0],
                    make = f[1],
                    models = f[2].split('|').filter { it.isNotBlank() },
                    years = f[3],
                    module = f[4],
                ),
            )
        }
        return out
    }
}
