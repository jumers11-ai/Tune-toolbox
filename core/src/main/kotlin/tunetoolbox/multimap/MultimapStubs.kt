package tunetoolbox.multimap

/**
 * Bloki kodu multimapy i ich wewnętrzne przesunięcia.
 *
 * Przeniesione z projektu ECU tuner (`web/mm_core.js`, MIT). To są **gotowe, skompilowane procedury dla rdzenia
 * C167**, zapisane bajt w bajt tak, jak w źródle — nie są tu tłumaczone ani przebudowywane, bo każda zmiana w
 * nich to zmiana w kodzie, który wykona sterownik.
 *
 * # Co robi ten kod w sterowniku
 *
 * Sterownik dostaje w jednym miejscu swojego programu skok ([Multimap.HOOK_SIG]) do tej procedury. Procedura
 * czyta stan wybranego przełącznika w aucie i przestawia rejestr wskazujący bank kalibracji, przez co silnik
 * zaczyna liczyć z innego zestawu map. Przy okazji może zapisać wybór w EEPROM-ie (żeby przeżył wyłączenie
 * zapłonu) i pokazać numer wybranej mapy obrotomierzem.
 *
 * # Czym się różnią profile
 *
 * Każdy profil czyta inny przełącznik, bo w różnych autach pod ręką jest co innego:
 *
 * * [STUB] — sprzęgło i tempomat (GRA SET). Jedyny profil z zapisem w EEPROM-ie i wskazaniem obrotomierzem.
 * * [BRAKE2_STUB] — hamulec i pełne otwarcie przepustnicy, z pięciosekundową blokadą po starcie.
 * * [BRAKE_STUB] — hamulec i gaz, wariant wyjęty z cudzego zainstalowanego wsadu.
 * * [CLUTCHSET_STUB] — sprzęgło i SET, wariant bez zapisu w EEPROM-ie.
 *
 * Tylko [STUB] jest budowany ([Multimap.buildStub]) — pozostałe trzy wchodzą takie, jakie są, bo pochodzą z
 * gotowych wsadów, a nie z kompilacji.
 */
internal object MultimapStubs {

    /** Profil „sprzęgło + GRA SET": 676 bajtów. */
    val STUB: ByteArray = hex(
            "E6F1FFFF42F124C83D05E001F6F124C8F6F126C8E00142F124C82D1CECF0ECF2ECF3ECF5ECF6E6F30080E6070800F2F1" +
            "24C8F051E6F22000DA096A0306F200C8B9A2E001F6F124C8FCF6FCF5FCF3FCF2FCF0007FF3F226C88AF17D00F3F240C9" +
            "57F2DA0047F28D003D75F3F241C957F2DA0047F28C003D6EF3F242C957F2DA0047F28D003D67F3F243C957F2DA0047F2" +
            "80003D60F3F244C957F2DA0047F280003D59F3F245C957F2DA0047F280003D52F3F246C957F2DA0047F2E9003D4BF3F2" +
            "47C957F2DA0047F298003D44F3F248C957F2DA0047F280003D3DF3F249C957F2DA0047F2EE003D36F3F24AC957F2DA00" +
            "47F29F003D2FF3F24BC957F2DA0047F2E9003D28F3F24CC957F2DA0047F2EA003D21F3F24DC957F2DA0047F2ED003D1A" +
            "F3F24EC957F2DA0047F2EE003D13F3F24FC957F2DA0047F2E9003D0CF3F250C957F2DA0047F2E3003D05E112F7F226C8" +
            "0D1C0D5D0D2AF3F26EC39AF15800F3F274C39AF10400E112F7F220CB0D50F3F220CB2D4DE102F7F220CBF3F221CB3D24" +
            "E7F2FF00F7F221CB0D42F3F220C849212D0549222D0B49232D100DDDE6003400E6013500E60236000DD60D79E6003800" +
            "E6013900E6023A000DCEE6003C00E6013D00E6023E000DC7460034002D0D460038002D14E112F7F224C8E6003400E601" +
            "3500E60236000D13E122F7F224C8E6003800E6013900E6023A000D09E132F7F224C8E6003C00E6013D00E6023E00F3F2" +
            "21CB2D122921F7F221CB460034003D03E6F4A00F0D3C460038003D03E6F4401F0D36E6F4E02E0D33F3F26EC39AF12900" +
            "F3F277C39AF10400E112F7F222CB0D21F3F222CB2D1EE102F7F222CBF3F223CB0921F7F223CB49232D100D13F2F436C0" +
            "5C240D15C2F111CBE6F94B000B19F2F40EFE26F4C0125C240D0AE102F7F223CB0D06F3F223CB49212DE949222DEB0804" +
            "F094DB00"
    )

    /** Profil „hamulec + gaz" z cudzego wsadu (rodzina 038906019DF): 258 bajtów. */
    val BRAKE_STUB: ByteArray = hex(
            "0D303FF1F2F240C946F257563D29F2F242C946F2575A3D24F2F244C946F25A5A3D1FF2F246C946F2314A3D1AF2F248C9" +
            "46F241533D15F2F24AC946F244323D10F2F24CC946F233323D0BF2F24EC946F231323D06F3F450C947F433003D013EF1" +
            "CB00F3F2CEE5F3F420C39AF22A00F2F2F2C346F210278D022FF10D249AF122202EF1BBBFE7F42800F7F4CFE50D010000" +
            "460034002D09460038002D0CD130E6003400E60135000D0CD130E6003800E60139000D06D130E6003C00E6013D000D00" +
            "0D012EF1F3F4CFE52D172941F7F4CFE59AF10330E6F4007D0D0F460038002D0646003C002D06E6F4401F0D06E6F4A00F" +
            "0D03E6F4E02E0D00F7F2CEE50804F094DB00"
    )

    /** Profil „sprzęgło + SET" bez zapisu w EEPROM-ie: 142 bajtów. */
    val CLUTCHSET_STUB: ByteArray = hex(
            "F3F2CEE5F3F41DC39AF22600F3F423C39AF202002FF10D219AF11F202EF1E7F42800F7F4CFE5460034002D0946003800" +
            "2D0CD130E6003400E60135000D0CD130E6003800E60139000D06D130E6003C00E6013D000D000D012EF1F3F4CFE52D12" +
            "2941F7F4CFE5460038002D0646003C002D06E6F4401F0D06E6F4A00F0D03E6F4E02E0D00F7F2CEE50804F094DB00"
    )

    /** Profil „hamulec + pełny gaz" z blokadą po starcie: 220 bajtów. */
    val BRAKE2_STUB: ByteArray = hex(
            "F3F223C849203D08E7F27F00F7F222C8E7F20100F7F223C8F3F220C849212D0849222D0D49232D12E7F20100F7F220C8" +
            "E6003400E6013500E60236000D0DE6003800E6013900E6023A000D06E6003C00E6013D00E6023E00F3F220C349202D28" +
            "E6F1102742F1F2C33D23F3F222C849203D1FF3F221C849202D05E7F20100F7F221C80D16F3F221C849202D12E7F20000" +
            "F7F221C8F3F220C849232D0208110D02E7F20100F7F220C8E7F27F00F7F222C8F3F222C849202D0F2811F7F222C8F3F2" +
            "20C8E6F4A00F49212D06E6F4401F49222D02E6F4E02E0804F094DB00"
    )

    // ----------------------------------------------- przesunięcia wewnątrz profilu „sprzęgło + GRA SET"

    /** Gdzie wpisać skok do procedury zapisu w EEPROM-ie. */
    const val OFF_EE_CALLS = 0x38

    /** Bramka sprawdzająca VIN — po podmianie procedura działa w każdym aucie. */
    const val OFF_VIN_GATE = 0x54

    /** `movb RL1,#1` — zawsze „VIN się zgadza". */
    val VIN_GATE_PATCH: ByteArray = hex("E7F20100")

    /** Zakres ciała bramki VIN, zerowany razem z podmianą. */
    val VIN_BLOCK = intArrayOf(0x5C, 0x156)

    /** Bajt wyłączający zapis w EEPROM-ie. */
    const val OFF_NOPERSIST = 0x1A

    /** Miejsce skoku omijającego wskazanie obrotomierzem. */
    const val OFF_GAUGE = 0x292

    /** `jmpr cc_UC` — omiń wskazanie obrotomierzem. */
    val GAUGE_OFF_PATCH: ByteArray = hex("0D05")

    /** Gdzie leży wartość obrotów pokazywana dla danego banku. */
    val OFF_TACHO = mapOf(0x34 to 0x220, 0x38 to 0x22C, 0x3C to 0x232)

    /** Procedura porównująca bajt SET z 0x06/0x08 zamiast testu bitu 0. */
    val ENC_SET_ROUTINE: ByteArray = hex("49262D7E47F208002D7B0D7E")

    /** Komórka EEPROM-u, w której procedura trzyma wybrany bank. */
    const val EEPROM_SLOT = 0x20

    private fun hex(vararg parts: String): ByteArray {
        val s = parts.joinToString("")
        val out = ByteArray(s.length / 2)
        for (i in out.indices) out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        return out
    }
}
