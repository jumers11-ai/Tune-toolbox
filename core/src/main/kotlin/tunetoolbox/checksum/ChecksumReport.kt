package tunetoolbox.checksum

/**
 * Wynik sprawdzenia sum kontrolnych: co było sprawdzane, co wyszło i czy się zgadza.
 *
 * Istniejące sumy EDC15 ([Edc15pChecksum]) zwracają zliczenia (`ile OK / ile nie`), bo tak działał oryginał.
 * Algorytmy przeniesione z OpenTune znają **każdy blok z osobna**, więc raportują go z adresem — przy złej
 * sumie chce się wiedzieć, który obszar nie gra, a nie tylko że „coś" nie gra.
 */
class ChecksumBlock(
    /** Nazwa bloku, np. `mpc-block@0x1C0000`. */
    val name: String,
    val address: Int,
    val length: Int,
    /** Wartość zapisana w pliku (albo stała, do której blok ma się sumować). */
    val stored: Long,
    /** Wartość policzona z zawartości. */
    val computed: Long,
) {
    val ok: Boolean get() = stored == computed
}

/** Jedna poprawka zapisana przez [ChecksumEngine.correct]. */
class ChecksumFix(
    val name: String,
    /** Gdzie poprawka została zapisana. */
    val offset: Int,
    val oldValue: Long,
    val newValue: Long,
)

class ChecksumReport(
    /** Identyfikator algorytmu: `edc16-mpc`, `me7`, `edc15p`… */
    val algorithm: String,
    val blocks: List<ChecksumBlock>,
    val fixes: List<ChecksumFix> = emptyList(),
    /**
     * Czemu algorytm odmówił, gdy odmówił. Nie-null znaczy: **nie wiadomo**, a nie „jest źle". Zgadnięta suma
     * kontrolna niszczy wsad, więc brak rozpoznania jest tu osobnym wynikiem, nie błędem.
     */
    val refusal: String? = null,
) {
    val recognised: Boolean get() = refusal == null && blocks.isNotEmpty()
    val allOk: Boolean get() = recognised && blocks.all { it.ok }
    val badBlocks: List<ChecksumBlock> get() = blocks.filterNot { it.ok }

    val summary: String
        get() = when {
            refusal != null -> refusal
            blocks.isEmpty() -> "Nie rozpoznałem schematu sum kontrolnych w tym pliku."
            allOk && fixes.isEmpty() -> "Wszystkie sumy kontrolne się zgadzają (${blocks.size})."
            fixes.isNotEmpty() -> "Poprawiłem ${fixes.size} z ${blocks.size} sum kontrolnych."
            else -> "Nie zgadza się ${badBlocks.size} z ${blocks.size} sum kontrolnych."
        }

    companion object {
        fun refused(algorithm: String, why: String) = ChecksumReport(algorithm, emptyList(), emptyList(), why)
    }
}
