package tunetoolbox.tuning

/**
 * Tabela silników: dane potrzebne, żeby policzyć sensowny cel dawki i doładowania.
 *
 * Przeniesione z projektu ECU tuner (MIT): 71 kodów silników grupy VAG z EDC15 — pojemność, liczba cylindrów,
 * obroty maksymalne i momentu obrotowego, moc i moment fabryczny, fabryczna dawka oraz cele i sufity dawki i
 * doładowania.
 *
 * Czego tu nie ma: pustych pól nie zgadujemy. Gdy silnik nie ma podanego celu dawki, [Stage1] wylicza go z
 * dawki fabrycznej — a gdy nie ma i jej, dany silnik po prostu nie nadaje się do automatycznego planu.
 */
class Engine(
    /** Kod silnika, np. `ATD`. */
    val code: String,
    /** Rodzina sterownika: `EDC15P`, `EDC15V`, `EDC15M`… */
    val family: String,
    /** Układ wtryskowy: `PD` (pompowtryskiwacze) albo `VE` (pompa rozdzielaczowa). */
    val injection: String,
    val displacementCc: Double?,
    val cylinders: Int?,
    val turbo: String,
    val redlineRpm: Double?,
    val torqueRpm: Double?,
    val stockHp: Double?,
    val stockNm: Double?,
    /** Fabryczna dawka maksymalna (mg/wtrysk). */
    val stockIq: Double?,
    /** Cel dawki dla Stage 1 (mg/wtrysk). */
    val fuelTarget: Double?,
    /** Sufit dawki — ile dają wtryskiwacze (mg/wtrysk). */
    val fuelCap: Double?,
    /** Cel doładowania (mbar bezwzględne). */
    val boostTarget: Double?,
    /** Sufit doładowania (mbar bezwzględne). */
    val boostCeiling: Double?,
    val notes: String,
) {
    /** Czy da się z tego policzyć plan Stage 1. */
    val usableForStage1: Boolean get() = (fuelTarget != null || stockIq != null)

    val summary: String
        get() = buildString {
            append(code)
            if (family.isNotBlank()) append(" · ").append(family)
            if (injection.isNotBlank()) append(" ").append(injection)
            if (stockHp != null) append(" · ").append(stockHp.toInt()).append(" KM")
            if (stockNm != null) append(" / ").append(stockNm.toInt()).append(" Nm")
        }
}

object EngineTable {
    private val engines: List<Engine> by lazy { load() }

    fun all(): List<Engine> = engines

    /** Silnik o takim kodzie (bez względu na wielkość liter), albo null. */
    fun byCode(code: String): Engine? = engines.firstOrNull { it.code.equals(code.trim(), true) }

    /** Silniki, które nadają się do automatycznego planu Stage 1. */
    fun tunable(): List<Engine> = engines.filter { it.usableForStage1 }

    /** Silniki rodziny EDC15P z pompowtryskiwaczami — to, czego dotyczą narzędzia w tym module. */
    fun pumpeDuese(): List<Engine> =
        engines.filter { it.family.contains("EDC15", true) && it.injection.equals("PD", true) }

    val size: Int get() = engines.size

    private fun load(): List<Engine> {
        val text = EngineTable::class.java.getResourceAsStream("/tuning/engines.tsv")
            ?.use { it.readBytes().toString(Charsets.UTF_8) }
            ?: return emptyList()
        val out = ArrayList<Engine>(80)
        for (line in text.lineSequence()) {
            if (line.isBlank() || line.startsWith("#")) continue
            val f = line.split('\t')
            if (f.size < 15) continue
            val code = f[0].trim()
            if (code.isEmpty()) continue
            out.add(
                Engine(
                    code = code,
                    family = f[1].trim(),
                    injection = f[2].trim(),
                    displacementCc = num(f[3]),
                    cylinders = num(f[4])?.toInt(),
                    turbo = f[5].trim(),
                    redlineRpm = num(f[6]),
                    torqueRpm = num(f[7]),
                    stockHp = num(f[8]),
                    stockNm = num(f[9]),
                    stockIq = num(f[10]),
                    fuelTarget = num(f[11]),
                    fuelCap = num(f[12]),
                    boostTarget = num(f[13]),
                    boostCeiling = num(f[14]),
                    notes = f.getOrNull(15)?.trim().orEmpty(),
                ),
            )
        }
        return out
    }

    private fun num(s: String): Double? {
        val t = s.trim()
        if (t.isEmpty() || t == "?") return null
        return t.toDoubleOrNull()
    }
}
