package tunetoolbox.obd

import java.util.Locale

/**
 * Dołączona baza 11 140 opisów kodów usterek, przeniesiona z OpenTune (`opentune-dtc`).
 *
 * # Dlaczego to osobne źródło, a nie dopisek do [DtcText]
 *
 * Aplikacja od początku rozróżnia opisy wedle tego, **jak bardzo im wolno wierzyć**, bo na podstawie opisu
 * usterki kupuje się części. Ta baza dokłada trzeci poziom między opisami wpisanymi w aplikację a plikiem
 * użytkownika, i trzeba go nazwać uczciwie:
 *
 * * **Zakres znormalizowany** (P0…, większość P2…, U0…) — znaczenie ustala SAE J2012 / ISO 15031-6 i jest
 *   jednakowe u każdego producenta. Tu baza jest wiarygodna, po prostu obszerniejsza niż polskie opisy wpisane
 *   w [DtcText] (3562 kody P0 zamiast kilkuset).
 * * **Zakres producenta** (P1…, część P3…, C/B/U1…) — normy nie ma. Baza ma 3380 kodów P1, ale pochodzą ze
 *   zbiorczej tablicy wielu producentów, więc **opis P1xxx może dotyczyć zupełnie innej marki niż to auto**.
 *   Takie trafienia [lookup] zwraca z [Tier.Foreign], a aplikacja pokazuje je z zastrzeżeniem i niżej niż
 *   listę wczytaną przez użytkownika.
 *
 * Opisy są po angielsku — tak, jak w źródle. Nie są tłumaczone, bo tłumaczenie maszynowe opisu technicznego
 * potrafi odwrócić sens („circuit low” / „circuit open”), a to jest dokładnie ta informacja, po którą ktoś tu
 * przychodzi.
 */
object DtcDatabase {

    /** Jak bardzo opisowi wolno wierzyć. */
    enum class Tier {
        /** Kod z zakresu, który definiuje norma — opis obowiązuje u każdego producenta. */
        Standard,

        /** Kod z zakresu producenta — opis pochodzi ze zbiorczej tablicy i może dotyczyć innej marki. */
        Foreign,
    }

    class Hit(val code: String, val description: String, val tier: Tier)

    private val table: Map<String, String> by lazy { load() }

    /** Liczba kodów w bazie (0, gdy zasobu nie dołączono). */
    val size: Int get() = table.size

    /**
     * Opis kodu z dołączonej bazy, albo null.
     *
     * @param code kod w zapisie `P0101` (wielkość liter bez znaczenia).
     */
    fun lookup(code: String): Hit? {
        val key = code.uppercase(Locale.ROOT).trim()
        val desc = table[key] ?: return null
        return Hit(key, desc, if (DtcText.isGenericRange(key)) Tier.Standard else Tier.Foreign)
    }

    /** Sam opis, bez informacji o wiarygodności. */
    fun describe(code: String): String? = lookup(code)?.description

    /**
     * Kody, których opis zawiera podany tekst — do wyszukiwarki w aplikacji. Wynik jest obcięty do [limit]
     * pozycji, bo pełne dopasowanie do krótkiego słowa potrafi zwrócić tysiąc wierszy.
     */
    fun search(query: String, limit: Int = 50): List<Hit> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val upper = q.uppercase(Locale.ROOT)
        val out = ArrayList<Hit>()
        for ((code, desc) in table) {
            if (code.startsWith(upper) || desc.contains(q, ignoreCase = true)) {
                out.add(Hit(code, desc, if (DtcText.isGenericRange(code)) Tier.Standard else Tier.Foreign))
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun load(): Map<String, String> {
        val stream = DtcDatabase::class.java.getResourceAsStream("/dtc/dtc.tsv") ?: return emptyMap()
        val out = HashMap<String, String>(16384)
        stream.bufferedReader(Charsets.UTF_8).use { r ->
            r.lineSequence().forEach { line ->
                if (line.isBlank() || line.startsWith("#")) return@forEach
                val tab = line.indexOf('\t')
                if (tab <= 0) return@forEach
                val code = line.substring(0, tab).trim().uppercase(Locale.ROOT)
                val desc = line.substring(tab + 1).trim()
                if (code.isNotEmpty() && desc.isNotEmpty()) out[code] = desc
            }
        }
        return out
    }
}

/**
 * Wszystkie źródła opisów kodów naraz, w ustalonej kolejności wiarygodności.
 *
 * Kolejność jest celowa i nie jest kwestią gustu:
 *
 * 1. **Lista wczytana przez użytkownika** — pochodzi z jego diagnostyki dla jego marki, więc wygrywa zawsze.
 * 2. **Polskie opisy wpisane w aplikację** ([DtcText]) — tylko zakres znormalizowany, sprawdzone ręcznie.
 * 3. **Dołączona baza OpenTune** ([DtcDatabase]) — reszta zakresu znormalizowanego, a dla kodów producenta
 *    dopiero po oznaczeniu [DtcDatabase.Tier.Foreign].
 *
 * Gdy nie ma nic, [Resolution.reason] mówi, dlaczego — pusty wiersz w tabeli usterek nie tłumaczy niczego.
 */
object DtcResolver {
    class Resolution(
        val code: String,
        val description: String?,
        /** Skąd opis, do pokazania przy nim. null, gdy opisu nie ma. */
        val source: Source?,
        /** Zdanie wyjaśniające brak opisu; null, gdy opis jest. */
        val reason: String?,
    ) {
        /** Czy opis wymaga zastrzeżenia, bo może dotyczyć innej marki. */
        val needsCaveat: Boolean get() = source == Source.ForeignTable
    }

    enum class Source {
        /** Plik wczytany przez użytkownika. */
        UserFile,

        /** Opis znormalizowany wpisany w aplikację, po polsku. */
        Builtin,

        /** Dołączona baza, kod z zakresu znormalizowanego. */
        StandardTable,

        /** Dołączona baza, kod z zakresu producenta — może dotyczyć innej marki. */
        ForeignTable,
    }

    /**
     * @param code kod w zapisie `P0101`.
     * @param userLabels lista wczytana przez użytkownika albo null.
     */
    fun resolve(code: String, userLabels: DtcLabels?): Resolution {
        val key = code.uppercase(Locale.ROOT).trim()

        userLabels?.describe(key)?.let {
            return Resolution(key, it, Source.UserFile, null)
        }
        DtcText.generic(key)?.let {
            return Resolution(key, it, Source.Builtin, null)
        }
        DtcDatabase.lookup(key)?.let { hit ->
            val src = if (hit.tier == DtcDatabase.Tier.Standard) Source.StandardTable else Source.ForeignTable
            return Resolution(key, hit.description, src, null)
        }
        return Resolution(key, null, null, DtcText.missingReason(key))
    }

    /** Zdanie-zastrzeżenie dla opisu z [Source.ForeignTable]. */
    const val FOREIGN_CAVEAT: String =
        "Opis ze zbiorczej tablicy kodów producenta — normy dla tego zakresu nie ma, " +
            "więc może dotyczyć innej marki. Sprawdź, zanim kupisz część."
}
