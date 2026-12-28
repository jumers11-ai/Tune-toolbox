package tunetoolbox.tuning

/**
 * Przełączniki w samym wsadzie EDC15P: ogranicznik obrotów, immobilizer i kontrola sum kontrolnych przy starcie.
 *
 * Port z projektu [ECU tuner](https://github.com/) (`index.html`, moduł `mm_core` i `tuning`, MIT) — te same
 * sygnatury bajtowe i te same wartości.
 *
 * # Jak to w ogóle działa
 *
 * Każda z tych rzeczy nie jest mapą, tylko **pojedynczym miejscem w kodzie albo w danych**, które trzeba
 * najpierw znaleźć. Szuka się go po sygnaturze: krótkim ciągu bajtów, który w tym oprogramowaniu występuje
 * tylko wokół tego przełącznika. Dlatego każda funkcja najpierw zwraca **listę znalezionych miejsc** ze stanem,
 * a dopiero osobne wywołanie coś zapisuje — po to, żeby dało się zobaczyć, ile miejsc znaleziono i w jakim są
 * stanie, zanim cokolwiek pójdzie do pliku.
 *
 * Brak trafienia znaczy **nie znalazłem**, a nie „nie ma". Każda z tych funkcji zwraca wtedy pustą listę i nic
 * nie zapisuje.
 *
 * # Po każdej zmianie trzeba poprawić sumy kontrolne
 *
 * Wszystkie te zapisy zmieniają zawartość chronioną sumą kontrolną. Żadna z tych funkcji sum nie poprawia —
 * robi to [tunetoolbox.checksum.ChecksumEngine] na końcu, jednym przejściem dla wszystkich zmian naraz.
 */
object Edc15Switches {

    // ------------------------------------------------------------- ogranicznik obrotów (SVRL)

    /**
     * Blok ogranicznika obrotów niesie stały sześciobajtowy przedrostek, a za nim obroty odcięcia, histerezę i
     * drugi próg. We wszystkich widzianych wsadach fabryczne odcięcie to 5300 obr/min. Sprawdzone na ręcznie
     * zrobionym wsadzie 5300 → 4500.
     */
    private const val SVRL_SIG = "40 42 27 07 00 0E"

    /** Znalezione miejsce ogranicznika obrotów. */
    class SvrlSite(
        /** Początek bloku w pliku. */
        val blockOffset: Int,
        /** Adres samej wartości obrotów (blok + 6). */
        val valueOffset: Int,
        val rpm: Int,
        /** Histereza — o ile obrotów niżej ogranicznik puszcza. */
        val hysteresis: Int,
        /** Drugi próg za histerezą; co dokładnie robi, nie jest ustalone. */
        val next: Int,
    )

    /** Znajduje miejsca ogranicznika obrotów. Pusta lista znaczy: nie znalazłem. */
    fun revLimiterSites(image: ByteArray): List<SvrlSite> {
        val out = ArrayList<SvrlSite>()
        for (o in findSignature(image, SVRL_SIG, 0x40000, 0x78000)) {
            if (o + 12 > image.size) continue
            out.add(
                SvrlSite(
                    blockOffset = o,
                    valueOffset = o + 6,
                    rpm = TuneMap.u16(image, o + 6),
                    hysteresis = TuneMap.u16(image, o + 8),
                    next = TuneMap.u16(image, o + 10),
                ),
            )
        }
        return out
    }

    class SwitchResult(
        /** Ile miejsc znaleziono. */
        val sites: Int,
        /** Ile faktycznie zmieniono (reszta miała już docelową wartość). */
        val changed: Int,
        /** Co zostało ustawione, słowami. */
        val what: String,
    ) {
        val found: Boolean get() = sites > 0
    }

    /**
     * Ustawia obroty odcięcia we wszystkich znalezionych miejscach.
     *
     * Wartość jest przycinana do 1500..8000 obr/min. To nie jest „bezpieczny zakres silnika", tylko zakres, w
     * którym liczba ma sens jako obroty — o tym, ile wytrzyma konkretny silnik, ta funkcja nic nie wie.
     */
    fun setRevLimiter(image: ByteArray, rpm: Int): SwitchResult {
        val target = rpm.coerceIn(1500, 8000)
        val sites = revLimiterSites(image)
        var changed = 0
        for (s in sites) {
            if (TuneMap.u16(image, s.valueOffset) == target) continue
            TuneMap.setU16(image, s.valueOffset, target)
            changed++
        }
        return SwitchResult(sites.size, changed, "ogranicznik obrotów $target obr/min")
    }

    // ------------------------------------------------------------------- immobilizer we wsadzie

    /**
     * Rekord przełącznika immobilizera: 12 bajtów raz na bank kalibracji, a za nim pod +9 bajt stanu
     * (0x01 = włączony, 0xFF = wyłączony). Z dostarczonego wsadu „IMMO OFF".
     *
     * To jest **inne miejsce niż immobilizer w EEPROM-ie** ([tunetoolbox.eeprom.Edc15Eeprom]): ten siedzi we
     * wsadzie (flash), tamten w pamięci EEPROM. Sterownik patrzy na oba.
     */
    private const val IMMO_SIG = "70 17 70 17 30 75 08 00 2C"

    private const val IMMO_STATE_AT = 9
    private const val IMMO_ON: Byte = 0x01
    private const val IMMO_OFF: Byte = 0xFF.toByte()

    enum class ImmoState { On, Off, Unknown }

    class ImmoSite(val offset: Int, val state: ImmoState)

    /** Znajduje rekordy immobilizera we wsadzie. */
    fun immoSites(image: ByteArray): List<ImmoSite> =
        findSignature(image, IMMO_SIG, 0x40000, 0x7C000).mapNotNull { off ->
            val at = off + IMMO_STATE_AT
            if (at >= image.size) return@mapNotNull null
            val state = when (image[at]) {
                IMMO_ON -> ImmoState.On
                IMMO_OFF -> ImmoState.Off
                else -> ImmoState.Unknown
            }
            ImmoSite(off, state)
        }

    /** Włącza albo wyłącza immobilizer we wsadzie, we wszystkich znalezionych rekordach. */
    fun setImmo(image: ByteArray, off: Boolean): SwitchResult {
        val sites = immoSites(image)
        val value = if (off) IMMO_OFF else IMMO_ON
        var changed = 0
        for (s in sites) {
            val at = s.offset + IMMO_STATE_AT
            if (image[at] == value) continue
            image[at] = value
            changed++
        }
        return SwitchResult(sites.size, changed, if (off) "immobilizer wyłączony" else "immobilizer włączony")
    }

    // --------------------------------------------------- kontrola sum kontrolnych przy starcie

    /**
     * Przełącznik kontroli sum kontrolnych w kodzie startowym: `cmpb RL4,#0xD1` i skok warunkowy do ścieżki
     * sprawdzania. 0x2D = sprawdzanie włączone, 0x0D = pominięte.
     */
    private const val CK_VERIFY_SIG = "47 F8 D1 00"

    private const val CK_STATE_AT = 4
    private const val CK_ACTIVE: Byte = 0x2D
    private const val CK_BYPASSED: Byte = 0x0D

    enum class BootCheckState { Active, Bypassed, Unknown }

    class BootCheckSite(val offset: Int, val state: BootCheckState)

    /** Znajduje przełącznik kontroli sum przy starcie. */
    fun bootCheckSites(image: ByteArray): List<BootCheckSite> =
        findSignature(image, CK_VERIFY_SIG, 0x8000, 0x7C000).mapNotNull { off ->
            val at = off + CK_STATE_AT
            if (at >= image.size) return@mapNotNull null
            val state = when (image[at]) {
                CK_ACTIVE -> BootCheckState.Active
                CK_BYPASSED -> BootCheckState.Bypassed
                else -> BootCheckState.Unknown
            }
            BootCheckSite(off, state)
        }

    /**
     * Wyłącza albo przywraca kontrolę sum kontrolnych przy starcie sterownika.
     *
     * **Do czego to służy i czego nie załatwia.** Wyłączenie tej kontroli sprawia, że sterownik przyjmie wsad z
     * niepoprawną sumą — i jest to furtka serwisowa, nie sposób na pominięcie poprawiania sum. Wsad z błędnymi
     * sumami i wyłączoną kontrolą działa, ale każde narzędzie diagnostyczne nadal pokaże go jako niepoprawny, a
     * przywrócenie kontroli bez poprawienia sum zablokuje sterownik. Poprawianie sum jest tańsze i odwracalne —
     * tego nie.
     */
    fun setBootCheck(image: ByteArray, bypassed: Boolean): SwitchResult {
        val sites = bootCheckSites(image)
        val value = if (bypassed) CK_BYPASSED else CK_ACTIVE
        var changed = 0
        for (s in sites) {
            val at = s.offset + CK_STATE_AT
            if (image[at] == value) continue
            image[at] = value
            changed++
        }
        return SwitchResult(
            sites.size,
            changed,
            if (bypassed) "kontrola sum przy starcie wyłączona" else "kontrola sum przy starcie przywrócona",
        )
    }

    // ------------------------------------------------------------------------- szukanie

    /**
     * Szuka sygnatury zapisanej szesnastkowo (`"40 42 27"`). `??` oznacza bajt dowolny.
     *
     * Trafienia nie zachodzą na siebie: po znalezieniu szukanie rusza za końcem dopasowania. Zakres
     * [from, to) ogranicza przeszukiwanie do obszaru, w którym dany przełącznik może leżeć — to zabezpieczenie
     * przed przypadkowym trafieniem w danych kalibracji.
     */
    fun findSignature(image: ByteArray, signature: String, from: Int = 0, to: Int = Int.MAX_VALUE): List<Int> {
        val pattern = parseSignature(signature)
        if (pattern.isEmpty()) return emptyList()
        val out = ArrayList<Int>()
        val start = from.coerceAtLeast(0)
        val end = minOf(to, image.size) - pattern.size
        var i = start
        while (i <= end) {
            var ok = true
            for (k in pattern.indices) {
                val p = pattern[k]
                if (p >= 0 && (image[i + k].toInt() and 0xFF) != p) {
                    ok = false
                    break
                }
            }
            if (ok) {
                out.add(i)
                i += pattern.size
            } else {
                i++
            }
        }
        return out
    }

    /** Sygnatura na bajty; -1 oznacza bajt dowolny (`??`). */
    private fun parseSignature(signature: String): IntArray {
        val parts = signature.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = IntArray(parts.size)
        for ((i, p) in parts.withIndex()) {
            out[i] = if (p == "??" || p == "?") -1 else (p.toIntOrNull(16) ?: -1)
        }
        return out
    }
}
