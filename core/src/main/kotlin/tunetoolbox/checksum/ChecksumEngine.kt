package tunetoolbox.checksum

/**
 * Wybór algorytmu sum kontrolnych dla otwartego wsadu.
 *
 * Aplikacja obsługuje trzy rodziny i są one **nawzajem niebezpieczne**: algorytm EDC15 puszczony na pliku
 * EDC16 wpisze wyliczone wartości pod adresy EDC15, czyli po cichu uszkodzi plik w miejscach, które z sumami
 * nie mają nic wspólnego. Dlatego wyboru nie robi użytkownik ani ekran, tylko ten obiekt — i rozpoznaje
 * **po zawartości**, nie po nazwie pliku czy rozmiarze:
 *
 * * **EDC16 (MPC56x)** — po katalogu bloków z magicznymi słowami `FADECAFE`/`CAFEAFFE`.
 * * **ME7 (C16x)** — po tablicy wielopunktowej samoopisujących się rekordów.
 * * **EDC15P (C167)** — po napisie wersji `V4.1` pod znanymi adresami; to zostaje przy starym kodzie
 *   ([Edc15pChecksum]), bo jest sprawdzony i działa.
 *
 * Gdy nie pasuje nic, wynik mówi „nie wiem" ([ChecksumReport.refusal]), a nie „jest źle".
 */
object ChecksumEngine {

    enum class Family {
        Edc15p,
        Edc16Mpc,
        Me7,
        Unknown,
    }

    /**
     * Rozpoznanie rodziny po zawartości. Kolejność prób jest istotna: EDC16 i ME7 mają jednoznaczne odciski
     * strukturalne, więc idą pierwsze; EDC15 rozpoznaje się po napisie, co jest słabszą przesłanką.
     */
    fun detect(image: ByteArray): Family = when {
        Edc16Checksum.recognised(image) -> Family.Edc16Mpc
        Me7Checksum.recognised(image) -> Family.Me7
        looksLikeEdc15p(image) -> Family.Edc15p
        else -> Family.Unknown
    }

    /** Nazwa rodziny do pokazania. */
    fun familyName(f: Family): String = when (f) {
        Family.Edc15p -> "Bosch EDC15P (V4.1)"
        Family.Edc16Mpc -> "Bosch EDC16 (MPC56x)"
        Family.Me7 -> "Bosch ME7.x"
        Family.Unknown -> "nierozpoznany"
    }

    /** Sprawdza sumy bez zmieniania [image]. */
    fun verify(image: ByteArray): ChecksumReport = when (detect(image)) {
        Family.Edc16Mpc -> Edc16Checksum.verify(image)
        Family.Me7 -> Me7Checksum.verify(image)
        Family.Edc15p -> fromLegacy(Edc15pChecksum.verify(image))
        Family.Unknown -> ChecksumReport.refused(
            "nieznany",
            "Nie rozpoznałem schematu sum kontrolnych w tym pliku. Sprawdzane są: EDC15P (po napisie wersji), " +
                "EDC16 na MPC56x (po katalogu bloków) i ME7 (po tablicy wielopunktowej).",
        )
    }

    /**
     * Poprawia sumy w [image] w miejscu.
     *
     * Przy nierozpoznanym pliku **nic nie zapisuje** i mówi dlaczego. To jest celowe: wsad bez poprawnej sumy
     * da się poprawić później, wsad nadpisany w przypadkowych miejscach — nie.
     */
    fun correct(image: ByteArray): ChecksumReport = when (detect(image)) {
        Family.Edc16Mpc -> Edc16Checksum.correct(image)
        Family.Me7 -> Me7Checksum.correct(image)
        Family.Edc15p -> fromLegacy(Edc15pChecksum.correct(image))
        Family.Unknown -> ChecksumReport.refused(
            "nieznany",
            "Odmawiam poprawiania: nie rozpoznałem schematu sum kontrolnych tego pliku, " +
                "a zapis pod zgadnięte adresy niszczy wsad.",
        )
    }

    /** Czy dla tego pliku poprawianie sum jest w ogóle zaimplementowane. */
    fun canCorrect(image: ByteArray): Boolean = detect(image) != Family.Unknown

    /**
     * EDC15P: napis wersji `V4.1` pod jednym z dwóch znanych adresów w pliku 512 KiB. Te same adresy sprawdza
     * [Edc15pChecksum] przed liczeniem czegokolwiek.
     */
    private fun looksLikeEdc15p(image: ByteArray): Boolean {
        if (image.size != 0x80000) return false
        return hasV41(image, 0x50008) || hasV41(image, 0x58008)
    }

    private fun hasV41(b: ByteArray, at: Int): Boolean {
        if (at + 4 > b.size) return false
        return b[at].toInt() == 'V'.code && b[at + 1].toInt() == '4'.code &&
            b[at + 2].toInt() == '.'.code && b[at + 3].toInt() == '1'.code
    }

    /**
     * Stary wynik EDC15 w nowym opakowaniu. Stary kod zlicza sumy, ale nie podaje ich adresów, więc bloki są
     * tu bezadresowe — lepiej pokazać mniej, niż dopisać adres, którego ten algorytm nie zwrócił.
     */
    private fun fromLegacy(r: tunetoolbox.model.ChecksumResultDetails): ChecksumReport {
        val blocks = ArrayList<ChecksumBlock>(r.NumberChecksumsTotal)
        repeat(r.NumberChecksumsOk) { i ->
            blocks.add(ChecksumBlock("suma ${i + 1}", 0, 0, 0, 0))
        }
        repeat(r.NumberChecksumsFail) { i ->
            blocks.add(ChecksumBlock("suma ${r.NumberChecksumsOk + i + 1}", 0, 0, 1, 0))
        }
        return ChecksumReport("edc15p", blocks)
    }
}
