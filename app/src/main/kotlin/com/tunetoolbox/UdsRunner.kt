package com.tunetoolbox

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tunetoolbox.net.InterfaceConnector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tunetoolbox.uds.UdsSession
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Sesja UDS (diagnostyka na CAN-ie) — połączenie, identyfikacja sterownika, kody usterek, dane na żywo.
 *
 * Zbudowana dokładnie tak jak [ObdRunner] i z tego samego powodu: wątek roboczy trzyma rozmowę ze sterownikiem,
 * a jego stan jest przepisywany na wątek główny przez [UdsBus], bo pola pisane z wątku roboczego nie mogą być
 * stanem Compose. Usługa pierwszoplanowa i blokada uśpienia są tu konieczne tak samo — jazda próbna trwa
 * dłużej, niż Android jest skłonny trzymać proces w tle.
 *
 * Czym to różni się od [ObdRunner]: OBD-II to garść znormalizowanych parametrów, które ma każde auto od 2001
 * roku. UDS to protokół właściwej diagnostyki — stąd numer części sterownika, numer oprogramowania, VIN
 * zapisany w module i kody usterek z pełnym statusem, a nie tylko „zapalona kontrolka".
 */
object UdsBus {

    @Volatile private var rawRunning = false
    @Volatile private var rawStatus = ""
    @Volatile private var rawProtocol = ""
    private val rawIdentity = AtomicReference<UdsSession.Identity?>(null)
    private val rawDtcs = AtomicReference<List<UdsSession.Dtc>>(emptyList())
    private val rawRefusal = AtomicReference<String?>(null)
    private val rawGeneration = AtomicInteger(0)

    val isRunningRaw: Boolean get() = rawRunning

    fun postRunning(v: Boolean) { rawRunning = v; rawGeneration.incrementAndGet() }
    fun postStatus(v: String) { rawStatus = v; rawGeneration.incrementAndGet() }
    fun postProtocol(v: String) { rawProtocol = v; rawGeneration.incrementAndGet() }
    fun postIdentity(v: UdsSession.Identity?) { rawIdentity.set(v); rawGeneration.incrementAndGet() }
    fun postDtcs(v: List<UdsSession.Dtc>) { rawDtcs.set(v); rawGeneration.incrementAndGet() }
    fun postRefusal(v: String?) { rawRefusal.set(v); rawGeneration.incrementAndGet() }

    fun reset() {
        rawRunning = false
        rawStatus = ""
        rawProtocol = ""
        rawIdentity.set(null)
        rawDtcs.set(emptyList())
        rawRefusal.set(null)
        rawGeneration.incrementAndGet()
        pump()
    }

    var generation: Int by mutableStateOf(0)
        private set
    var running: Boolean by mutableStateOf(false)
        private set
    var status: String by mutableStateOf("")
        private set
    var protocol: String by mutableStateOf("")
        private set
    var identity: UdsSession.Identity? by mutableStateOf(null)
        private set
    var dtcs: List<UdsSession.Dtc> by mutableStateOf(emptyList())
        private set

    /** Ostatnia odmowa sterownika, słowami. */
    var refusal: String? by mutableStateOf(null)
        private set

    /** Czy odczyt kodów już się odbył — żeby odróżnić „brak usterek" od „jeszcze nie pytaliśmy". */
    var dtcsRead: Boolean by mutableStateOf(false)
        private set

    fun markDtcsRead() { dtcsRead = true }

    fun pump() {
        val g = rawGeneration.get()
        if (g == generation) return
        generation = g
        running = rawRunning
        status = rawStatus
        protocol = rawProtocol
        identity = rawIdentity.get()
        dtcs = rawDtcs.get()
        refusal = rawRefusal.get()
    }
}

object UdsRunner {

    private val stopping = AtomicBoolean(false)

    @Volatile private var worker: Thread? = null

    /** Nagłówek nadawania sterownika, z którym rozmawiamy; `7E0` to silnik. */
    @Volatile var txHeader: String = UdsSession.DEFAULT_ENGINE_TX

    private val wantIdentity = AtomicBoolean(true)
    private val wantDtcs = AtomicBoolean(false)
    private val wantClear = AtomicBoolean(false)

    val running: Boolean get() = worker != null

    fun readIdentity() { wantIdentity.set(true) }
    fun readDtcs() { wantDtcs.set(true) }

    /**
     * Zleca skasowanie kodów. Wołane dopiero po potwierdzeniu przez użytkownika — kasowanie usuwa także dane
     * otoczenia usterki, więc po nim trudniej zdiagnozować, co się działo.
     */
    fun clearDtcs() { wantClear.set(true) }

    /** @return komunikat, gdy startu nie da się zlecić, albo null. */
    fun start(state: AppState, context: Context): String? {
        if (worker != null) return "Połączenie UDS już trwa."
        if (state.liveReader != null) return "Trwa odczyt na żywo przez kabel — najpierw go zatrzymaj."
        if (state.adaptSession != null) return "Trwa sesja adaptacji — najpierw ją zamknij."
        if (ObdRunner.running) return "Trwa sesja OBD-II — najpierw ją zamknij."
        tunetoolbox.io.InterfaceLimits.needsInterpreter(state.interfaceKind, "Diagnostyka UDS")?.let { return it }

        val kind = state.interfaceKind
        val address = state.interfaceAddress
        UdsBus.reset()
        UdsBus.postStatus("Łączenie…")
        UdsBus.postRunning(true)
        stopping.set(false)
        wantIdentity.set(true)

        state.runJob("Łączenie z interfejsem…") {
            val problem = withContext(Dispatchers.IO) {
                val denied = if (kind.transport == tunetoolbox.io.InterfaceKind.Transport.Usb)
                    com.tunetoolbox.usb.UsbConnector.ensurePermission(context) else null
                denied ?: KeepAliveService.startAndAwait(context, "UDS — " + kind.label)
            }
            if (problem != null) {
                UdsBus.postRunning(false)
                UdsBus.postStatus(problem)
                state.logLine(problem, error = true)
                KeepAliveService.stop(context)
            } else {
                val t = Thread({ run(state, context, kind, address) }, "uds")
                t.isDaemon = true
                worker = t
                t.start()
            }
        }
        return null
    }

    fun stop(state: AppState) {
        stopping.set(true)
        UdsBus.postRunning(false)
        KeepAliveService.stop(state.getApplication())
    }

    private fun run(state: AppState, context: Context, kind: tunetoolbox.io.InterfaceKind, address: String) {
        var why: String? = null
        var io: tunetoolbox.io.SerialTransport? = null
        try {
            val transport = InterfaceConnector.open(context, kind, address) { note -> state.obdLines.add(note) }
            io = transport
            if (kind.transport == tunetoolbox.io.InterfaceKind.Transport.Usb) {
                try { transport.baudRate = 38400 } catch (_: Exception) { }
            }
            val s = UdsSession(transport)

            UdsBus.postStatus("Rozpoznawanie adaptera…")
            val protocol = s.connect()
            UdsBus.postProtocol(protocol)
            state.obdLines.add(
                "Adapter: ${s.adapterVersion.ifBlank { "nieznany" }}, protokół: ${protocol.ifBlank { "nieznany" }}",
            )
            s.target(txHeader)
            state.obdLines.add("Pytam sterownik pod adresem $txHeader.")
            UdsBus.postStatus("Połączono — " + kind.label)

            // Podtrzymanie sesji musi iść rzadziej niż raz na pięć sekund, bo rozszerzona sesja wygasa, a
            // odczyt bywa rzadki — bez tego dłuższe nagranie urywa się w połowie.
            var lastKeepAlive = System.currentTimeMillis()

            while (!stopping.get()) {
                if (wantIdentity.getAndSet(false)) {
                    UdsBus.postStatus("Odczyt danych sterownika…")
                    var id = s.readIdentity()
                    if (!id.anything) {
                        // Część sterowników oddaje identyfikację dopiero w sesji rozszerzonej.
                        state.obdLines.add("Sesja domyślna nic nie zwróciła — próbuję sesji rozszerzonej.")
                        if (s.extendedSession()) id = s.readIdentity()
                    }
                    UdsBus.postIdentity(id)
                    UdsBus.postRefusal(s.lastRefusalText())
                    if (!id.anything) {
                        state.obdLines.add(
                            "Sterownik nie podał żadnego ze standardowych identyfikatorów. " +
                                (s.lastRefusalText()?.let { "Powód: $it." }
                                    ?: "Najczęściej znaczy to, że pod tym adresem nie ma sterownika albo że " +
                                    "to auto nie używa UDS-a."),
                        )
                    }
                    UdsBus.postStatus("Połączono — " + kind.label)
                }
                if (wantClear.getAndSet(false)) {
                    UdsBus.postStatus("Kasowanie kodów…")
                    val ok = s.clearDtcs()
                    state.obdLines.add(
                        if (ok) "Sterownik potwierdził skasowanie kodów."
                        else "Sterownik nie potwierdził skasowania" + (s.lastRefusalText()?.let { ": $it." } ?: "."),
                    )
                    UdsBus.postDtcs(s.readDtcs())
                    UdsBus.markDtcsRead()
                    UdsBus.postStatus("Połączono — " + kind.label)
                }
                if (wantDtcs.getAndSet(false)) {
                    UdsBus.postStatus("Odczyt kodów usterek…")
                    val dtcs = s.readDtcs()
                    UdsBus.postDtcs(dtcs)
                    UdsBus.markDtcsRead()
                    UdsBus.postRefusal(s.lastRefusalText())
                    state.obdLines.add(
                        if (dtcs.isEmpty()) "Sterownik nie zgłosił żadnych zapamiętanych kodów."
                        else "Odczytano ${dtcs.size} kodów.",
                    )
                    UdsBus.postStatus("Połączono — " + kind.label)
                }
                val now = System.currentTimeMillis()
                if (now - lastKeepAlive > 2500) {
                    s.testerPresent()
                    lastKeepAlive = now
                }
                Thread.sleep(200)
            }
        } catch (e: Throwable) {
            why = e.message ?: e.toString()
            state.obdLines.add("Połączenie UDS zakończone: $why")
        } finally {
            try { io?.close() } catch (_: Exception) { }
            worker = null
            UdsBus.postRunning(false)
            UdsBus.postStatus(why ?: "Rozłączono")
        }
    }
}
