package tunetoolbox.ecudef

/**
 * Biblioteka definicji sterowników dołączonych do aplikacji.
 *
 * Pliki leżą w zasobach modułu (`/ecudefs/`), więc działają tak samo w aplikacji i w testach rdzenia. Lista
 * nazw jest w `/ecudefs/index.txt` — zasobów nie da się przeglądać katalogiem ani w JAR-ze, ani w APK.
 *
 * Definicje wczytują się leniwie i tylko raz: pliki mają po kilkadziesiąt kilobajtów, a ekran listy map pyta o
 * nie przy każdym otwarciu wsadu.
 */
object EcuDefLibrary {
    private const val DIR = "/ecudefs"

    private val loaded: List<EcuDefinition> by lazy { loadAll() }

    /** Wszystkie dołączone definicje. */
    fun all(): List<EcuDefinition> = loaded

    /** Definicja o takim identyfikatorze (`bosch-edc16u34`), albo null. */
    fun byId(id: String): EcuDefinition? = loaded.firstOrNull { it.id.equals(id, true) }

    /** Definicje dla rodziny sterowników (`EDC16`, `EDC15`…), bez względu na wielkość liter. */
    fun byFamily(family: String): List<EcuDefinition> =
        loaded.filter { it.family.equals(family, true) }

    /**
     * Definicje pasujące do wsadu o takim rozmiarze i (jeśli znany) numerze oprogramowania.
     *
     * Dopasowanie po rozmiarze jest słabą przesłanką — 512 KiB ma i EDC15, i pół EDC16 — więc wynik jest
     * posortowany: najpierw trafienia po numerze części, potem po rodzinie i rozmiarze.
     */
    fun candidatesFor(imageSize: Int, partNumber: String? = null, family: String? = null): List<EcuDefinition> {
        val pn = partNumber?.filter { !it.isWhitespace() }?.uppercase().orEmpty()
        return loaded
            .map { def ->
                var score = 0
                if (pn.isNotEmpty() && def.partNumbers.any { pn.contains(it.uppercase()) }) score += 100
                if (family != null && def.family.equals(family, true)) score += 20
                if (def.matchesSize(imageSize)) score += 5
                def to score
            }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
    }

    /** Definicje, które rozpoznają ten numer części sterownika. */
    fun byPartNumber(partNumber: String): List<EcuDefinition> {
        val pn = partNumber.filter { !it.isWhitespace() }.uppercase()
        if (pn.isEmpty()) return emptyList()
        return loaded.filter { def -> def.partNumbers.any { pn.contains(it.uppercase()) } }
    }

    private fun loadAll(): List<EcuDefinition> {
        val names = resourceText("$DIR/index.txt")
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }
            ?.toList()
            .orEmpty()
        val out = ArrayList<EcuDefinition>(names.size)
        for (n in names) {
            val text = resourceText("$DIR/$n") ?: continue
            EcuDefinition.parse(text)?.let { out.add(it) }
        }
        return out
    }

    private fun resourceText(path: String): String? =
        EcuDefLibrary::class.java.getResourceAsStream(path)?.use { it.readBytes().toString(Charsets.UTF_8) }
}
