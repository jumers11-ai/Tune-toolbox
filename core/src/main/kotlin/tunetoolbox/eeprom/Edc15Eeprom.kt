package tunetoolbox.eeprom

/**
 * Zrzut pamięci EEPROM (24C04, 512 bajtów) sterownika Bosch EDC15.
 *
 * Port rdzenia narzędzia [Bosch EDC15 EEPROM Tool](https://github.com/muki01/Bosch_EDC15_EEPROM_Tool)
 * (`Core/Edc15Eeprom.cs`, GPL-3.0) — te same przesunięcia, ta sama obsługa par kopii i te same kontrole.
 *
 * # Czemu to tu jest
 *
 * Aplikacja **już umie odczytać i zapisać EEPROM** ze sterownika po K-line (`Edc15VM.ReadWriteEeprom`), ale
 * dostawała z tego 512 bajtów bez znaczenia. Ta klasa nadaje im znaczenie: stan immobilizera, przebieg, kod
 * logowania (PIN do programowania kluczy i adaptacji), VIN i numer immobilizera.
 *
 * # Co trzeba wiedzieć o układzie
 *
 * **Każda edytowalna wartość leży w dwóch kopiach** i sterownik porównuje je ze sobą. Dlatego każdy zapis idzie
 * w obie kopie naraz — zapisanie jednej zostawiłoby sterownik z dwiema różnymi wartościami, czyli w stanie,
 * którego nie przewiduje jego własne oprogramowanie.
 *
 * Przebieg jest polem **28-bitowym**: trzy młodsze bajty plus młodszy półbajt czwartego. Starszy półbajt
 * czwartego bajtu należy do czegoś innego i przy zapisie jest zachowywany bez zmian.
 *
 * # Co tu pełni rolę sumy kontrolnej
 *
 * **Nad polami, które ta klasa edytuje, nie ma sumy kontrolnej.** Widać to wprost na plikach odniesienia
 * narzędzia źródłowego: zmiana immobilizera i zmiana przebiegu dają pliki różniące się **wyłącznie** bajtami
 * tych pól — gdyby obejmowała je jakakolwiek suma, zmieniłaby się razem z nimi.
 *
 * Spójności pilnują dwie inne rzeczy i obie są tu obsłużone:
 *
 * 1. **Dwie kopie każdej wartości**, które sterownik porównuje ze sobą. Zapis zawsze idzie w obie; [integrity]
 *    pokazuje, czy w odczytanym zrzucie się zgadzają.
 * 2. **Sam sterownik**: rekordy immobilizera są przez jego oprogramowanie sprawdzane i poprawiane po starcie
 *    (bajty stanu potrafią same się zmienić). Dlatego zapis do sterownika weryfikuje się odczytem kontrolnym
 *    **w tej samej sesji, przed restartem** — po restarcie odczyt może się legalnie różnić.
 *
 * [integrity] podaje też sumy **samego pliku** (CRC-32 i SHA-256). Nie są one częścią formatu EEPROM-u; służą
 * do odróżnienia dwóch zrzutów od siebie i do potwierdzenia, że to, co wróciło ze sterownika, jest tym, co
 * zostało wysłane.
 *
 * # Czego ta klasa nie robi
 *
 * Nie zgaduje przy nierozpoznanych bajtach: stan immobilizera spoza dwóch znanych wartości to
 * [ImmoState.Unknown], a nie „pewnie włączony".
 */
class Edc15Eeprom private constructor(bytes: ByteArray) {

    /** Stan immobilizera zapisany w dwóch bajtach zrzutu. */
    enum class ImmoState {
        /** Bajty nie trzymają ani wartości włączonej, ani wyłączonej, albo są ze sobą niezgodne. */
        Unknown,
        On,
        Off,
    }

    /** Wartość zrzutu, którą ta klasa czyta i zapisuje. */
    enum class Field {
        LoginCode,
        Immobilizer,
        Odometer,
    }

    class InvalidEepromException(message: String) : Exception(message)

    private val original: ByteArray = bytes.copyOf()
    private val data: ByteArray = bytes.copyOf()

    /** Kopia bieżących bajtów — do zapisania do pliku albo wysłania do sterownika. */
    fun toByteArray(): ByteArray = data.copyOf()

    val isModified: Boolean get() = !data.contentEquals(original)

    fun isFieldModified(field: Field): Boolean =
        FIELD_RANGES.filter { it.third == field }.any { (offset, length, _) ->
            !rangeEquals(data, offset, original, offset, length)
        }

    /** Odrzuca wszystkie zmiany. */
    fun revertAll() {
        original.copyInto(data)
    }

    /** Uznaje bieżące bajty za nowy oryginał — np. po zapisaniu pliku. */
    fun acceptChanges() {
        data.copyInto(original)
    }

    // ---------------------------------------------------------------- immobilizer

    val immo: ImmoState get() = readImmo(data)
    val originalImmo: ImmoState get() = readImmo(original)

    /** Ustawia immobilizer; zapisuje **obie** kopie bajtu. */
    fun setImmo(on: Boolean) {
        val value = if (on) IMMO_ON else IMMO_OFF
        data[IMMO_OFFSET] = value
        data[IMMO_MIRROR_OFFSET] = value
    }

    fun restoreImmo() {
        restore(IMMO_OFFSET, 1)
        restore(IMMO_MIRROR_OFFSET, 1)
    }

    // ---------------------------------------------------------------- przebieg

    /** Surowa wartość licznika (w jednostkach po 10 m). */
    val odometerRaw: Long get() = readOdometer(data, ODOMETER_OFFSET)
    val originalOdometerRaw: Long get() = readOdometer(original, ODOMETER_OFFSET)

    /** Przebieg w kilometrach, zaokrąglony w dół. */
    val odometerKm: Long get() = odometerRaw / ODOMETER_SCALE
    val originalOdometerKm: Long get() = originalOdometerRaw / ODOMETER_SCALE

    /**
     * Czy obie kopie przebiegu w oryginalnym zrzucie są zgodne.
     *
     * Porównywane są tylko 28 bitów przebiegu, więc różnica w zarezerwowanym półbajcie się nie liczy.
     */
    val originalOdometerCopiesMatch: Boolean
        get() = readOdometer(original, ODOMETER_OFFSET) == readOdometer(original, ODOMETER_MIRROR_OFFSET)

    /**
     * Ustawia przebieg w kilometrach; zapisuje obie kopie i zachowuje zarezerwowany półbajt.
     *
     * @throws IllegalArgumentException gdy wartość nie mieści się w polu 28-bitowym.
     */
    fun setOdometerKm(km: Long) {
        require(km in 0..MAX_ODOMETER_KM) { "Przebieg musi mieścić się w zakresie 0..$MAX_ODOMETER_KM km." }
        val raw = km * ODOMETER_SCALE
        writeOdometer(ODOMETER_OFFSET, raw)
        writeOdometer(ODOMETER_MIRROR_OFFSET, raw)
    }

    fun restoreOdometer() {
        restore(ODOMETER_OFFSET, 4)
        restore(ODOMETER_MIRROR_OFFSET, 4)
    }

    // ---------------------------------------------------------------- kod logowania

    /** Kod logowania (PIN immobilizera). Pokazuje się go z wiodącym zerem, jako `0XXXX`. */
    val loginCode: Int get() = readU16(data, LOGIN_CODE_OFFSET)
    val originalLoginCode: Int get() = readU16(original, LOGIN_CODE_OFFSET)

    val originalLoginCodeCopiesMatch: Boolean
        get() = rangeEquals(original, LOGIN_CODE_OFFSET, original, LOGIN_CODE_MIRROR_OFFSET, 2)

    /** Kod w zapisie, w jakim podaje się go w diagnostyce: pięć cyfr z wiodącym zerem. */
    val loginCodeText: String get() = "%05d".format(loginCode)

    fun setLoginCode(code: Int) {
        require(code in 0..MAX_LOGIN_CODE) { "Kod logowania musi być w zakresie 0..$MAX_LOGIN_CODE." }
        writeU16(data, LOGIN_CODE_OFFSET, code)
        writeU16(data, LOGIN_CODE_MIRROR_OFFSET, code)
    }

    fun restoreLoginCode() {
        restore(LOGIN_CODE_OFFSET, 2)
        restore(LOGIN_CODE_MIRROR_OFFSET, 2)
    }

    // ------------------------------------------------------- dane pojazdu (tylko odczyt)

    /** VIN albo null, gdy w tym miejscu nie ma 17 znaków VIN-u. */
    val vin: String? get() = readText(VIN_OFFSET, VIN_LENGTH)

    /** Numer immobilizera albo null, gdy w tym miejscu nie ma 14 znaków. */
    val immobilizerId: String? get() = readText(IMMO_ID_OFFSET, IMMO_ID_LENGTH)

    /**
     * Co w zrzucie wygląda nietypowo. Pusta lista znaczy: wszystko na swoim miejscu.
     *
     * Ostrzeżenia są po to, żeby nie edytować zrzutu, który nie jest tym, za co go bierzemy — np. odczytu z
     * innego sterownika albo niekompletnego odczytu.
     */
    fun warnings(): List<String> {
        val out = ArrayList<String>()
        if (originalImmo == ImmoState.Unknown) {
            out.add(
                "Bajty immobilizera mają nierozpoznane wartości (0x%02X i 0x%02X) albo są niezgodne. "
                    .format(original[IMMO_OFFSET].toInt() and 0xFF, original[IMMO_MIRROR_OFFSET].toInt() and 0xFF) +
                    "Znane wartości to 0x%02X (włączony) i 0x%02X (wyłączony)."
                        .format(IMMO_ON.toInt() and 0xFF, IMMO_OFF.toInt() and 0xFF),
            )
        }
        if (!originalOdometerCopiesMatch) {
            out.add(
                "Dwie kopie przebiegu różnią się: %,d km i %,d km. "
                    .format(
                        readOdometer(original, ODOMETER_OFFSET) / ODOMETER_SCALE,
                        readOdometer(original, ODOMETER_MIRROR_OFFSET) / ODOMETER_SCALE,
                    ) + "Sterownik porównuje je ze sobą, więc jedna z nich jest błędna.",
            )
        }
        if (!originalLoginCodeCopiesMatch) {
            out.add("Dwie kopie kodu logowania różnią się — jedna z nich jest błędna.")
        }
        if (originalLoginCode > MAX_LOGIN_CODE) {
            out.add("Kod logowania $originalLoginCode wykracza poza zakres 0..$MAX_LOGIN_CODE.")
        }
        if (vin == null) {
            out.add("W miejscu VIN-u nie ma 17 znaków VIN-u — ten zrzut może pochodzić z innego sterownika.")
        }
        return out
    }

    // -------------------------------------------------- spójność, sumy i zmiany do zapisu

    /** Jedno pole zrzutu i stan jego dwóch kopii. */
    class FieldCheck(
        val field: Field,
        val label: String,
        val offsetA: Int,
        val offsetB: Int,
        val length: Int,
        /** Czy obie kopie są zgodne. */
        val copiesMatch: Boolean,
        /** Wartość do pokazania. */
        val value: String,
        /** Czy to pole zostało w tej sesji zmienione. */
        val modified: Boolean,
    )

    /** Co wiadomo o spójności zrzutu i jak go odróżnić od innego. */
    class IntegrityReport(
        val fields: List<FieldCheck>,
        val warnings: List<String>,
        /** CRC-32 bieżącej zawartości — krótki odcisk do porównania dwóch zrzutów. */
        val crc32: Long,
        /** SHA-256 bieżącej zawartości, w zapisie szesnastkowym. */
        val sha256: String,
        /** CRC-32 zrzutu w stanie, w jakim został wczytany. */
        val originalCrc32: Long,
    ) {
        /** Czy wszystkie pary kopii się zgadzają. */
        val allCopiesMatch: Boolean get() = fields.all { it.copiesMatch }

        val crc32Text: String get() = "%08X".format(crc32)
        val originalCrc32Text: String get() = "%08X".format(originalCrc32)

        val summary: String
            get() = when {
                warnings.isNotEmpty() -> "Zrzut wymaga uwagi: ${warnings.size} rzeczy nie wygląda typowo."
                allCopiesMatch -> "Wszystkie pola mają zgodne obie kopie."
                else -> "Co najmniej jedno pole ma rozjechane kopie."
            }
    }

    /**
     * Stan spójności zrzutu.
     *
     * Nie jest to „sprawdzenie sumy kontrolnej", bo nad tymi polami sumy nie ma — to sprawdzenie tego, czym
     * sterownik faktycznie się posługuje: czy obie kopie każdej wartości są zgodne i czy zawartość mieści się
     * w tym, co da się odczytać.
     */
    fun integrity(): IntegrityReport {
        val fields = listOf(
            FieldCheck(
                field = Field.Immobilizer,
                label = "Immobilizer",
                offsetA = IMMO_OFFSET, offsetB = IMMO_MIRROR_OFFSET, length = 1,
                copiesMatch = data[IMMO_OFFSET] == data[IMMO_MIRROR_OFFSET],
                value = when (immo) {
                    ImmoState.On -> "włączony"
                    ImmoState.Off -> "wyłączony"
                    ImmoState.Unknown -> "0x%02X / 0x%02X".format(
                        data[IMMO_OFFSET].toInt() and 0xFF,
                        data[IMMO_MIRROR_OFFSET].toInt() and 0xFF,
                    )
                },
                modified = isFieldModified(Field.Immobilizer),
            ),
            FieldCheck(
                field = Field.Odometer,
                label = "Przebieg",
                offsetA = ODOMETER_OFFSET, offsetB = ODOMETER_MIRROR_OFFSET, length = 4,
                copiesMatch = readOdometer(data, ODOMETER_OFFSET) == readOdometer(data, ODOMETER_MIRROR_OFFSET),
                value = "%,d km".format(odometerKm),
                modified = isFieldModified(Field.Odometer),
            ),
            FieldCheck(
                field = Field.LoginCode,
                label = "Kod logowania",
                offsetA = LOGIN_CODE_OFFSET, offsetB = LOGIN_CODE_MIRROR_OFFSET, length = 2,
                copiesMatch = rangeEquals(data, LOGIN_CODE_OFFSET, data, LOGIN_CODE_MIRROR_OFFSET, 2),
                value = loginCodeText,
                modified = isFieldModified(Field.LoginCode),
            ),
        )
        return IntegrityReport(
            fields = fields,
            warnings = warnings(),
            crc32 = crc32Of(data),
            sha256 = sha256Of(data),
            originalCrc32 = crc32Of(original),
        )
    }

    /**
     * Bajty, które różnią się od wczytanego oryginału: pary (adres, wartość).
     *
     * To jest dokładnie to, co trzeba wysłać do sterownika — i **tylko** to. Zapis całych 512 bajtów oznaczałby
     * przepisanie liczników i danych adaptacyjnych, których ta aplikacja nie rozumie; zapis samych zmienionych
     * bajtów zostawia je nietknięte.
     */
    fun changedBytes(): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (i in data.indices) {
            if (data[i] != original[i]) out.add(i to (data[i].toInt() and 0xFF))
        }
        return out
    }

    /** Zmiany opisane słowami, do pokazania przed zapisem do sterownika. */
    fun changeSummary(): List<String> {
        val out = ArrayList<String>()
        if (isFieldModified(Field.Immobilizer)) {
            out.add(
                "Immobilizer: " + stateName(originalImmo) + " → " + stateName(immo) +
                    " (0x%04X i 0x%04X)".format(IMMO_OFFSET, IMMO_MIRROR_OFFSET),
            )
        }
        if (isFieldModified(Field.Odometer)) {
            out.add(
                "Przebieg: %,d km → %,d km (0x%04X i 0x%04X)".format(
                    originalOdometerKm, odometerKm, ODOMETER_OFFSET, ODOMETER_MIRROR_OFFSET,
                ),
            )
        }
        if (isFieldModified(Field.LoginCode)) {
            out.add(
                "Kod logowania: %05d → %05d (0x%04X i 0x%04X)".format(
                    originalLoginCode, loginCode, LOGIN_CODE_OFFSET, LOGIN_CODE_MIRROR_OFFSET,
                ),
            )
        }
        return out
    }

    private fun stateName(s: ImmoState): String = when (s) {
        ImmoState.On -> "włączony"
        ImmoState.Off -> "wyłączony"
        ImmoState.Unknown -> "nierozpoznany"
    }

    /**
     * Porównuje odczyt kontrolny ze sterownika z tym, co miało zostać zapisane.
     *
     * Sprawdzane są **wyłącznie adresy, pod które szedł zapis**. Reszta zrzutu może się legalnie różnić:
     * sterownik prowadzi w EEPROM-ie własne liczniki, a rekordy immobilizera sam sprawdza i poprawia.
     *
     * @param readBack zrzut odczytany ze sterownika po zapisie.
     * @return lista niezgodności, pusta gdy wszystko się zgadza.
     */
    fun verifyWrite(readBack: ByteArray): List<String> {
        val problems = ArrayList<String>()
        if (readBack.size != SIZE) {
            problems.add("Odczyt kontrolny ma ${readBack.size} bajtów zamiast $SIZE.")
            return problems
        }
        for ((address, value) in changedBytes()) {
            val got = readBack[address].toInt() and 0xFF
            if (got != value) {
                problems.add("0x%04X: zapisano 0x%02X, sterownik zwrócił 0x%02X.".format(address, value, got))
            }
        }
        return problems
    }

    // ---------------------------------------------------------------- wnętrze

    private fun readText(offset: Int, length: Int): String? {
        for (i in offset until offset + length) {
            val b = original[i].toInt() and 0xFF
            val ok = (b >= '0'.code && b <= '9'.code) || (b >= 'A'.code && b <= 'Z'.code)
            if (!ok) return null
        }
        return String(original, offset, length, Charsets.US_ASCII)
    }

    private fun restore(offset: Int, length: Int) {
        original.copyInto(data, offset, offset, offset + length)
    }

    private fun writeOdometer(offset: Int, raw: Long) {
        // Starszy półbajt czwartego bajtu nie należy do przebiegu i musi zostać.
        val reserved = readU32(data, offset) and ODOMETER_RAW_MASK.inv()
        writeU32(data, offset, reserved or (raw and ODOMETER_RAW_MASK))
    }

    companion object {
        const val SIZE: Int = 512

        const val LOGIN_CODE_OFFSET: Int = 0x012E
        const val LOGIN_CODE_MIRROR_OFFSET: Int = 0x0160
        const val IMMO_ID_OFFSET: Int = 0x0131
        const val IMMO_ID_LENGTH: Int = 14
        const val VIN_OFFSET: Int = 0x0140
        const val VIN_LENGTH: Int = 17
        const val IMMO_OFFSET: Int = 0x01B0
        const val IMMO_MIRROR_OFFSET: Int = 0x01DE
        const val ODOMETER_OFFSET: Int = 0x01BF
        const val ODOMETER_MIRROR_OFFSET: Int = 0x01ED

        const val IMMO_ON: Byte = 0x73
        const val IMMO_OFF: Byte = 0x60

        /** Licznik liczy co 10 m, więc zapisana wartość to kilometry razy 100. */
        const val ODOMETER_SCALE: Long = 100

        /** Przebieg to pole 28-bitowe. */
        private const val ODOMETER_RAW_MASK: Long = 0x0FFF_FFFFL

        /** Największy przebieg, jaki mieści się w polu. */
        const val MAX_ODOMETER_KM: Long = ODOMETER_RAW_MASK / ODOMETER_SCALE

        /** Kod logowania to czterocyfrowy PIN, zapisywany z wiodącym zerem jako `0XXXX`. */
        const val MAX_LOGIN_CODE: Int = 9_999

        private val FIELD_RANGES: List<Triple<Int, Int, Field>> = listOf(
            Triple(LOGIN_CODE_OFFSET, 2, Field.LoginCode),
            Triple(LOGIN_CODE_MIRROR_OFFSET, 2, Field.LoginCode),
            Triple(IMMO_OFFSET, 1, Field.Immobilizer),
            Triple(IMMO_MIRROR_OFFSET, 1, Field.Immobilizer),
            Triple(ODOMETER_OFFSET, 4, Field.Odometer),
            Triple(ODOMETER_MIRROR_OFFSET, 4, Field.Odometer),
        )

        /** Czy ten plik w ogóle może być zrzutem EEPROM-u EDC15 (sam rozmiar). */
        fun looksLikeEeprom(bytes: ByteArray): Boolean = bytes.size == SIZE

        /**
         * @throws InvalidEepromException gdy plik nie ma dokładnie 512 bajtów.
         */
        fun fromBytes(bytes: ByteArray): Edc15Eeprom {
            if (bytes.size != SIZE) {
                throw InvalidEepromException(
                    "Plik ma %,d bajtów. Zrzut EEPROM-u 24C04 ze sterownika Bosch EDC15 ma dokładnie $SIZE bajtów."
                        .format(bytes.size),
                )
            }
            return Edc15Eeprom(bytes)
        }

        private fun readImmo(data: ByteArray): ImmoState {
            val a = data[IMMO_OFFSET]
            val b = data[IMMO_MIRROR_OFFSET]
            return when {
                a == IMMO_ON && b == IMMO_ON -> ImmoState.On
                a == IMMO_OFF && b == IMMO_OFF -> ImmoState.Off
                else -> ImmoState.Unknown
            }
        }

        private fun readOdometer(data: ByteArray, offset: Int): Long =
            readU32(data, offset) and ODOMETER_RAW_MASK

        private fun readU16(data: ByteArray, offset: Int): Int =
            (data[offset].toInt() and 0xFF) or ((data[offset + 1].toInt() and 0xFF) shl 8)

        private fun writeU16(data: ByteArray, offset: Int, value: Int) {
            data[offset] = value.toByte()
            data[offset + 1] = (value ushr 8).toByte()
        }

        private fun readU32(data: ByteArray, offset: Int): Long =
            (data[offset].toLong() and 0xFF) or
                ((data[offset + 1].toLong() and 0xFF) shl 8) or
                ((data[offset + 2].toLong() and 0xFF) shl 16) or
                ((data[offset + 3].toLong() and 0xFF) shl 24)

        private fun writeU32(data: ByteArray, offset: Int, value: Long) {
            data[offset] = value.toByte()
            data[offset + 1] = (value ushr 8).toByte()
            data[offset + 2] = (value ushr 16).toByte()
            data[offset + 3] = (value ushr 24).toByte()
        }

        /** CRC-32 zawartości — krótki odcisk, nie część formatu EEPROM-u. */
        fun crc32Of(bytes: ByteArray): Long {
            val crc = java.util.zip.CRC32()
            crc.update(bytes)
            return crc.value
        }

        /** SHA-256 zawartości, w zapisie szesnastkowym. */
        fun sha256Of(bytes: ByteArray): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it) }

        private fun rangeEquals(a: ByteArray, aOffset: Int, b: ByteArray, bOffset: Int, length: Int): Boolean {
            for (i in 0 until length) if (a[aOffset + i] != b[bOffset + i]) return false
            return true
        }
    }
}
