package tunetoolbox.uds

import tunetoolbox.io.SerialTransport
import tunetoolbox.obd.DtcDatabase
import tunetoolbox.obd.Elm327
import tunetoolbox.obd.ElmFrame
import tunetoolbox.obd.ElmNoDataException
import java.util.Locale

/**
 * Diagnostyka UDS (ISO 14229) przez adapter ELM327 na magistrali CAN.
 *
 * # Czym to uzupełnia resztę aplikacji
 *
 * Reszta tej aplikacji rozmawia ze sterownikami **po K-line**: KW1281 i KWP2000, czyli to, co rozumie EDC15 i
 * wczesne EDC16. Auta od mniej więcej 2004–2008 w górę mają diagnostykę na CAN-ie i mówią UDS-em — tam tamte
 * protokoły nie działają w ogóle. Ta klasa dokłada tę warstwę, korzystając z adaptera ELM327, który już jest w
 * aplikacji ([Elm327]) i sam składa ramki ISO-TP.
 *
 * Przeniesione z OpenTune (`crates/opentune-core/src/protocol/uds.rs` i `opentune-dtc`, GPL-3.0-or-later):
 * identyfikatory usług, standardowe DID-y i sposób dekodowania kodów usterek.
 *
 * # Co ta klasa robi, a czego nie
 *
 * Robi **wyłącznie odczyt**: identyfikację sterownika, kody usterek (z możliwością skasowania) i dane na żywo.
 * Nie ma tu kodowania, adaptacji, dostępu zabezpieczonego (`0x27`) ani zapisu do pamięci — te operacje na
 * nieprzetestowanym na aucie stosie potrafią zablokować moduł, a ten stos **nie był sprawdzony na prawdziwym
 * aucie**. Kasowanie kodów jest jedynym poleceniem, które coś zmienia, i jest wołane tylko wprost.
 */
class UdsSession(io: SerialTransport) {

    private val elm = Elm327(io)

    /** Wersja firmware adaptera, po nawiązaniu połączenia. */
    val adapterVersion: String get() = elm.Version

    /** Protokół, którym adapter faktycznie rozmawia. */
    var protocol: String = ""
        private set

    /** Adres (nagłówek CAN) sterownika, z którym trwa rozmowa. */
    var ecuHeader: String = DEFAULT_ENGINE_TX
        private set

    /**
     * Przygotowuje adapter: reset, tryb bez echa, nagłówki włączone, protokół automatyczny.
     *
     * @return opis protokołu, który adapter wybrał.
     */
    fun connect(): String {
        elm.Initialize(0)
        protocol = elm.DescribeProtocol()
        return protocol
    }

    /**
     * Kieruje kolejne żądania do konkretnego sterownika.
     *
     * @param txHeader nagłówek nadawania, np. `7E0` dla silnika, `7E1` dla skrzyni.
     */
    fun target(txHeader: String) {
        ecuHeader = txHeader.uppercase(Locale.ROOT)
        elm.SetHeader(ecuHeader)
    }

    // ------------------------------------------------------------------ identyfikacja

    /** Co sterownik mówi o sobie. Pola, których nie podał, są puste. */
    class Identity(
        val vin: String,
        val partNumber: String,
        val softwareVersion: String,
        val hardwareNumber: String,
        val supplier: String,
        val calibrationId: String,
    ) {
        val anything: Boolean
            get() = listOf(vin, partNumber, softwareVersion, hardwareNumber, supplier, calibrationId)
                .any { it.isNotBlank() }
    }

    /**
     * Czyta standardowe identyfikatory sterownika (`0x22` ReadDataByIdentifier).
     *
     * Żaden z tych DID-ów nie jest obowiązkowy — sterownik odpowiada na te, które zna, a na resztę odmawia.
     * Dlatego brak odpowiedzi nie jest błędem, tylko pustym polem.
     */
    fun readIdentity(): Identity = Identity(
        vin = readDidAscii(DID_VIN),
        partNumber = readDidAscii(DID_ECU_PART_NUMBER),
        softwareVersion = readDidAscii(DID_SW_VERSION),
        hardwareNumber = readDidAscii(DID_HW_NUMBER),
        supplier = readDidAscii(DID_SUPPLIER),
        calibrationId = readDidAscii(DID_CALIBRATION_ID),
    )

    /** Zawartość DID-u jako tekst ASCII (bajty niedrukowalne pomijane). Pusty tekst, gdy brak odpowiedzi. */
    fun readDidAscii(did: Int): String {
        val data = readDid(did) ?: return ""
        val sb = StringBuilder(data.size)
        for (b in data) {
            val c = b.toInt() and 0xFF
            if (c in 0x20..0x7E) sb.append(c.toChar())
        }
        return sb.toString().trim()
    }

    /**
     * Surowa zawartość DID-u, bez identyfikatora usługi i bez numeru DID-u. null, gdy sterownik odmówił albo
     * nie odpowiedział.
     */
    fun readDid(did: Int): ByteArray? {
        val req = "22%04X".format(did)
        val frames = request(req) ?: return null
        val f = frames.firstOrNull { it.data.size >= 3 && (it.data[0].toInt() and 0xFF) == 0x62 } ?: return null
        // 0x62, DID high, DID low, dane…
        val hi = f.data[1].toInt() and 0xFF
        val lo = f.data[2].toInt() and 0xFF
        if (((hi shl 8) or lo) != did) return null
        return f.data.copyOfRange(3, f.data.size)
    }

    // ----------------------------------------------------------------- kody usterek

    /** Jeden zapamiętany kod usterki. */
    class Dtc(
        /** Kod w zapisie `P0101`. */
        val code: String,
        /** Bajt statusu wg ISO 14229-1. */
        val status: Int,
        /** Czwarty bajt rekordu — typ usterki, nie część pięcioznakowego kodu. */
        val failureType: Int,
    ) {
        /** Czy usterka jest potwierdzona (bit 3 statusu). */
        val confirmed: Boolean get() = status and 0x08 != 0

        /** Czy usterka jest aktywna teraz (bit 0 statusu). */
        val present: Boolean get() = status and 0x01 != 0

        /** Opis z dołączonej bazy, o ile jest. */
        val description: String? get() = DtcDatabase.describe(code)

        /** Stan słowami, do pokazania obok kodu. */
        val stateText: String
            get() = when {
                present && confirmed -> "aktywna, potwierdzona"
                present -> "aktywna"
                confirmed -> "zapamiętana, potwierdzona"
                else -> "zapamiętana"
            }
    }

    /**
     * Czyta zapamiętane kody usterek (`0x19` ReadDTCInformation, podfunkcja `0x02`).
     *
     * @param statusMask maska statusu; `0xFF` znaczy „wszystko, co masz".
     */
    fun readDtcs(statusMask: Int = 0xFF): List<Dtc> {
        val frames = request("1902%02X".format(statusMask and 0xFF)) ?: return emptyList()
        val f = frames.firstOrNull { it.data.size >= 3 && (it.data[0].toInt() and 0xFF) == 0x59 }
            ?: return emptyList()
        // 0x59, podfunkcja, maska dostępności, potem rekordy po 4 bajty.
        if (f.data.size <= 3) return emptyList()
        return decodeDtcRecords(f.data.copyOfRange(3, f.data.size))
    }

    /**
     * Kasuje zapamiętane kody (`0x14` ClearDiagnosticInformation, grupa `0xFFFFFF` = wszystkie).
     *
     * To jedyne polecenie tej klasy, które coś w sterowniku zmienia. Kasowanie usuwa też dane otoczenia
     * (freeze frame), więc zdiagnozować usterkę po skasowaniu jest trudniej — wywołuje się je tylko wtedy, gdy
     * użytkownik o to wprost poprosi.
     *
     * @return true, gdy sterownik potwierdził.
     */
    fun clearDtcs(): Boolean {
        val frames = request("14FFFFFF", timeoutMs = 9000) ?: return false
        return frames.any { it.data.isNotEmpty() && (it.data[0].toInt() and 0xFF) == 0x54 }
    }

    // -------------------------------------------------------------------- dane na żywo

    /** Odczyt jednej wartości na żywo: surowe bajty DID-u przeliczone podanym wzorem. */
    class LiveValue(val name: String, val value: Double?, val unit: String, val error: String? = null)

    /**
     * Jak czytać i przeliczać jedną wartość na żywo.
     *
     * DID-y danych bieżących **nie są znormalizowane** — poza garścią identyfikatorów każdy producent ma
     * własne. Dlatego kanały są tu danymi, nie kodem: użytkownik (albo definicja) podaje DID, położenie bajtów
     * i przeliczenie, a ta klasa nie udaje, że zna znaczenie czegokolwiek, czego nie dostała.
     */
    class Channel(
        val name: String,
        val did: Int,
        /** Od którego bajtu danych DID-u czytać. */
        val byteOffset: Int = 0,
        /** Szerokość: 1 albo 2 bajty. */
        val byteCount: Int = 1,
        val bigEndian: Boolean = true,
        val signed: Boolean = false,
        val factor: Double = 1.0,
        val offset: Double = 0.0,
        val unit: String = "",
    )

    /** Czyta jeden kanał. */
    fun read(channel: Channel): LiveValue {
        val data = readDid(channel.did)
            ?: return LiveValue(channel.name, null, channel.unit, "sterownik nie podał DID-u 0x%04X".format(channel.did))
        val at = channel.byteOffset
        if (at < 0 || at + channel.byteCount > data.size) {
            return LiveValue(channel.name, null, channel.unit, "odpowiedź krótsza, niż opisuje kanał")
        }
        var raw = when (channel.byteCount) {
            1 -> data[at].toInt() and 0xFF
            2 -> {
                val a = data[at].toInt() and 0xFF
                val b = data[at + 1].toInt() and 0xFF
                if (channel.bigEndian) (a shl 8) or b else (b shl 8) or a
            }
            else -> return LiveValue(channel.name, null, channel.unit, "kanał musi mieć 1 albo 2 bajty")
        }
        if (channel.signed) {
            raw = if (channel.byteCount == 1) {
                if (raw > 0x7F) raw - 0x100 else raw
            } else {
                if (raw > 0x7FFF) raw - 0x10000 else raw
            }
        }
        return LiveValue(channel.name, raw * channel.factor + channel.offset, channel.unit)
    }

    /** Czyta kanały po kolei. Przy wielu kanałach to jedno żądanie na kanał — tak działa `0x22`. */
    fun readAll(channels: List<Channel>): List<LiveValue> = channels.map { read(it) }

    /**
     * Podtrzymanie sesji (`0x3E` TesterPresent, z żądaniem bez odpowiedzi).
     *
     * Rozszerzona sesja diagnostyczna wygasa po kilku sekundach ciszy. Przy samym odczycie nie ma to znaczenia,
     * ale przy dłuższym logowaniu bez tego sterownik przestaje odpowiadać w połowie nagrania.
     */
    fun testerPresent() {
        try {
            elm.RequestOrEmpty("3E80", 1500)
        } catch (_: Exception) {
            // Cisza w odpowiedzi na żądanie „bez odpowiedzi" jest poprawna.
        }
    }

    /**
     * Wchodzi w rozszerzoną sesję diagnostyczną (`0x10 0x03`).
     *
     * Część DID-ów jest dostępna dopiero w niej. Sama zmiana sesji niczego nie zapisuje, ale bywa, że sterownik
     * ogranicza w niej inne funkcje auta, więc wołamy ją tylko wtedy, gdy odczyt w sesji domyślnej nie wyszedł.
     */
    fun extendedSession(): Boolean {
        val frames = request("1003") ?: return false
        return frames.any { it.data.isNotEmpty() && (it.data[0].toInt() and 0xFF) == 0x50 }
    }

    // ---------------------------------------------------------------------- warstwa niżej

    /**
     * Wysyła żądanie i zwraca ramki odpowiedzi; null, gdy sterownik nie odpowiedział albo odmówił.
     *
     * Odmowa z kodem `0x78` („odpowiedź w przygotowaniu") nie jest odmową ostateczną — sterownik prosi o
     * czekanie, więc żądanie jest ponawiane. Bez tego dłuższe operacje wyglądałyby jak brak obsługi.
     */
    private fun request(hex: String, timeoutMs: Int = 5000): List<ElmFrame>? {
        var attempt = 0
        while (attempt < 4) {
            val frames = try {
                elm.Request(hex, timeoutMs)
            } catch (_: ElmNoDataException) {
                return null
            } catch (_: Exception) {
                return null
            }
            val negative = frames.firstOrNull {
                it.data.size >= 3 && (it.data[0].toInt() and 0xFF) == 0x7F
            }
            if (negative != null) {
                val nrc = negative.data[2].toInt() and 0xFF
                if (nrc == NRC_RESPONSE_PENDING) {
                    attempt++
                    continue
                }
                lastNegativeResponse = nrc
                return null
            }
            lastNegativeResponse = null
            return frames
        }
        lastNegativeResponse = NRC_RESPONSE_PENDING
        return null
    }

    /** Kod ostatniej odmowy sterownika (NRC), albo null. */
    var lastNegativeResponse: Int? = null
        private set

    /** Słowami, co znaczy ostatnia odmowa. */
    fun lastRefusalText(): String? = lastNegativeResponse?.let { nrcText(it) }

    companion object {
        /** Domyślny nagłówek nadawania do sterownika silnika na CAN-ie (11-bitowy). */
        const val DEFAULT_ENGINE_TX = "7E0"

        /** Nagłówek rozgłoszeniowy funkcjonalny — pyta wszystkie sterowniki naraz. */
        const val FUNCTIONAL_TX = "7DF"

        // Standardowe DID-y wg ISO 14229-1 / ISO 14230.
        const val DID_VIN = 0xF190
        const val DID_ECU_PART_NUMBER = 0xF187
        const val DID_SW_VERSION = 0xF189
        const val DID_HW_NUMBER = 0xF191
        const val DID_SUPPLIER = 0xF18A
        const val DID_CALIBRATION_ID = 0xF1A2

        /** NRC 0x78: sterownik prosi o czekanie. */
        const val NRC_RESPONSE_PENDING = 0x78

        /**
         * Pięcioznakowy kod SAE z trzech bajtów rekordu UDS.
         *
         * Dwa najstarsze bity pierwszego bajtu to litera układu, kolejne dwa — pierwsza cyfra, a reszta to
         * cyfry szesnastkowe. Czwarty bajt rekordu (typ usterki) nie należy do kodu.
         */
        fun formatCode(high: Int, mid: Int): String {
            val letter = when ((high ushr 6) and 0b11) {
                0 -> 'P'
                1 -> 'C'
                2 -> 'B'
                else -> 'U'
            }
            val d1 = (high ushr 4) and 0b11
            val d2 = high and 0x0F
            val d3 = (mid ushr 4) and 0x0F
            val d4 = mid and 0x0F
            return "%c%d%X%X%X".format(letter, d1, d2, d3, d4)
        }

        /**
         * Rozkłada listę rekordów `[high, mid, low, status]` na kody. Ogon krótszy niż pełny rekord jest
         * pomijany.
         */
        fun decodeDtcRecords(raw: ByteArray): List<Dtc> {
            val out = ArrayList<Dtc>(raw.size / 4)
            var i = 0
            while (i + 4 <= raw.size) {
                val high = raw[i].toInt() and 0xFF
                val mid = raw[i + 1].toInt() and 0xFF
                val low = raw[i + 2].toInt() and 0xFF
                val status = raw[i + 3].toInt() and 0xFF
                // Rekord samych zer to wypełniacz, nie usterka P0000.
                if (!(high == 0 && mid == 0 && low == 0)) {
                    out.add(Dtc(formatCode(high, mid), status, low))
                }
                i += 4
            }
            return out
        }

        /** Co znaczy kod odmowy (NRC) — tyle, ile mówi norma; reszta zostaje liczbą. */
        fun nrcText(nrc: Int): String = when (nrc) {
            0x10 -> "sterownik odrzucił żądanie (general reject)"
            0x11 -> "sterownik nie obsługuje tej usługi"
            0x12 -> "sterownik nie obsługuje tej podfunkcji"
            0x13 -> "zła długość żądania"
            0x22 -> "warunki nie pozwalają teraz na tę operację"
            0x31 -> "żądanie poza zakresem (np. nieznany identyfikator danych)"
            0x33 -> "wymagany dostęp zabezpieczony"
            0x78 -> "odpowiedź w przygotowaniu"
            0x7E -> "usługa nieobsługiwana w tej sesji"
            0x7F -> "usługa nieobsługiwana w tej sesji"
            else -> "odmowa 0x%02X".format(nrc)
        }
    }
}
