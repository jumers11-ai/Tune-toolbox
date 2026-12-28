package com.tunetoolbox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import com.tunetoolbox.UdsBus
import com.tunetoolbox.UdsRunner
import tunetoolbox.obd.DtcResolver
import tunetoolbox.uds.UdsSession

/**
 * Diagnostyka UDS — sterowniki z magistralą CAN.
 *
 * Osobny ekran od „Pamięci błędów" (K-line) i od OBD-II, bo to trzeci, inny świat:
 *
 * * **K-line (KW1281 / KWP2000)** — EDC15 i wczesne EDC16, pięciocyfrowe kody VAG-a.
 * * **OBD-II** — garść znormalizowanych parametrów, każde auto od 2001 roku.
 * * **UDS (tu)** — właściwa diagnostyka aut z CAN-em: numer części sterownika, numer oprogramowania, VIN
 *   zapisany w module i kody usterek ze statusem (aktywna / zapamiętana / potwierdzona).
 *
 * Mieszanie ich w jednej liście sugerowałoby, że to ta sama informacja — a kody z każdego z tych źródeł znaczą
 * co innego i pochodzą z innej numeracji.
 *
 * **Ten stos nie był sprawdzony na prawdziwym aucie.** Robi wyłącznie odczyt; jedyne polecenie, które coś
 * zmienia, to kasowanie kodów i wymaga potwierdzenia.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UdsScreen(state: AppState) {
    val context = LocalContext.current
    val running = UdsBus.running
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
        ScreenHeader("CAN / UDS", "Diagnostyka sterowników z magistralą CAN") {
            if (running) StatusPill("połączono", Live) else StatusPill("rozłączono", Muted)
        }

        SectionCard("Zanim zaczniesz", accent = WarnAmber) {
            Text(
                "Ta część aplikacji nie była sprawdzona na prawdziwym aucie — tylko na symulowanych " +
                    "odpowiedziach w testach rdzenia. Robi wyłącznie odczyt: identyfikacja, kody usterek, " +
                    "dane bieżące. Nie ma tu kodowania, adaptacji ani zapisu do pamięci sterownika.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        InterfaceCard(state, busy = running)

        if (!state.interfaceKind.interpreter) {
            SectionCard("Ten ekran wymaga adaptera ELM327", accent = WarnAmber) {
                Text(
                    "Wybrany jest ${state.interfaceKind.label}. UDS jedzie po magistrali CAN, a ramki składa " +
                        "adapter — surowy kabel K-line (KKL) tego nie potrafi.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ------------------------------------------------------------------ połączenie
        SectionCard("Połączenie") {
            Text(
                UdsBus.status.ifEmpty { "Zapłon włączony, adapter wpięty w gniazdo." },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (UdsBus.protocol.isNotBlank()) KeyValue("Protokół", UdsBus.protocol)
            KeyValue("Adres sterownika", UdsRunner.txHeader)

            if (!running) {
                Spacer(Modifier.height(10.dp))
                Text(
                    "Który sterownik pytać:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((header, label) in UdsTargets) {
                        TargetChip(
                            label = label,
                            header = header,
                            selected = UdsRunner.txHeader == header,
                        ) { UdsRunner.txHeader = header }
                    }
                }
            }

            FlowRow(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!running) {
                    PrimaryButton(
                        enabled = state.interfaceKind.interpreter && state.busy == null,
                        onClick = {
                            val problem = UdsRunner.start(state, context)
                            if (problem != null) {
                                state.logLine(problem, error = true)
                                state.toast = problem
                            }
                        },
                    ) { Text("Połącz", style = MaterialTheme.typography.labelLarge) }
                } else {
                    PrimaryButton(onClick = { UdsRunner.stop(state) }) {
                        Text("Rozłącz", style = MaterialTheme.typography.labelLarge)
                    }
                    SoftButton(onClick = { UdsRunner.readIdentity() }) {
                        Text("Odczytaj dane", style = MaterialTheme.typography.labelLarge)
                    }
                    SoftButton(onClick = { UdsRunner.readDtcs() }) {
                        Text("Odczytaj kody", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        // ------------------------------------------------------------------ identyfikacja
        val id = UdsBus.identity
        if (id != null) {
            SectionCard("Co mówi o sobie sterownik") {
                if (!id.anything) {
                    Text(
                        "Sterownik nie podał żadnego ze standardowych identyfikatorów. " +
                            (UdsBus.refusal?.let { "Odmowa: $it. " } ?: "") +
                            "Najczęściej znaczy to, że pod tym adresem nie ma sterownika albo że to auto nie " +
                            "używa UDS-a — na starszych VAG-ach diagnostyka idzie po K-line.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (id.partNumber.isNotBlank()) KeyValue("Numer części", id.partNumber)
                    if (id.softwareVersion.isNotBlank()) KeyValue("Oprogramowanie", id.softwareVersion)
                    if (id.hardwareNumber.isNotBlank()) KeyValue("Sprzęt", id.hardwareNumber)
                    if (id.calibrationId.isNotBlank()) KeyValue("Kalibracja", id.calibrationId)
                    if (id.supplier.isNotBlank()) KeyValue("Dostawca", id.supplier, mono = false)
                    if (id.vin.isNotBlank()) KeyValue("VIN", id.vin)

                    // Numer części z sterownika wpada do katalogu pojazdów i do definicji — to jest właśnie to,
                    // co łączy diagnostykę z pracą na pliku.
                    val part = id.partNumber.ifBlank { id.softwareVersion }
                    if (part.isNotBlank()) {
                        val hits = remember(part) { tunetoolbox.ecudef.VehicleCatalog.lookup(part) }
                        val defs = remember(part) { tunetoolbox.ecudef.EcuDefLibrary.byPartNumber(part) }
                        if (hits.isNotEmpty() || defs.isNotEmpty()) {
                            Spacer(Modifier.height(10.dp))
                            for (h in hits.take(4)) KeyValue("W katalogu", h.summary, mono = false)
                            for (d in defs.take(4)) KeyValue("Definicja map", d.name, mono = false)
                        }
                    }
                }
            }
        }

        // ------------------------------------------------------------------ kody usterek
        if (UdsBus.dtcsRead || UdsBus.dtcs.isNotEmpty()) {
            SectionCard(
                title = "Kody usterek",
                accent = if (UdsBus.dtcs.isEmpty()) OkGreen else FailRed,
                trailing = { StatusPill("${UdsBus.dtcs.size}", if (UdsBus.dtcs.isEmpty()) OkGreen else FailRed) },
            ) {
                if (UdsBus.dtcs.isEmpty()) {
                    Text(
                        "Sterownik nie zgłosił żadnych zapamiętanych kodów.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                } else {
                    for (d in UdsBus.dtcs) DtcRow(state, d)
                    Spacer(Modifier.height(12.dp))
                    DangerButton("Skasuj kody", enabled = running) { confirmClear = true }
                    Spacer(Modifier.height(6.dp))
                    Hint(
                        "Kasowanie usuwa także dane otoczenia usterki, czyli to, co sterownik zapamiętał o " +
                            "warunkach w chwili jej wystąpienia. Po skasowaniu trudniej dojść, co się działo — " +
                            "najpierw spisz kody.",
                    )
                }
            }
        }
    }

    if (confirmClear) {
        ConfirmDialog(
            title = "Skasować kody usterek?",
            message = "Sterownik usunie zapamiętane kody razem z danymi otoczenia. Jeśli przyczyna nie została " +
                "usunięta, kody wrócą — a informacja o warunkach ich powstania już nie.",
            confirmLabel = "Skasuj",
            dismissLabel = "Anuluj",
            destructive = true,
            onConfirm = {
                confirmClear = false
                UdsRunner.clearDtcs()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

/** Adresy, pod którymi najczęściej siedzą sterowniki na 11-bitowym CAN-ie. */
private val UdsTargets = listOf(
    UdsSession.DEFAULT_ENGINE_TX to "Silnik",
    "7E1" to "Skrzynia",
    "7E2" to "Moduł 7E2",
    UdsSession.FUNCTIONAL_TX to "Wszystkie",
)

@Composable
private fun TargetChip(label: String, header: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surfaceVariant)
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) scheme.primary else scheme.onSurface,
        )
        Text(header, style = TechStyle)
    }
}

/** Jeden kod usterki z opisem i jego źródłem. */
@Composable
private fun DtcRow(state: AppState, d: UdsSession.Dtc) {
    val resolution = remember(d.code, state.dtcLabels) { DtcResolver.resolve(d.code, state.dtcLabels) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(d.code, style = NumberStyle, color = MaterialTheme.colorScheme.onSurface)
            Spacer(Modifier.weight(1f))
            StatusPill(d.stateText, if (d.present) FailRed else WarnAmber)
        }
        val text = resolution.description
        if (text != null) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
            Text(dtcSourceLabel(resolution.source), style = TechStyle)
            if (resolution.needsCaveat) {
                Text(
                    DtcResolver.FOREIGN_CAVEAT,
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        } else {
            Text(
                resolution.reason.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
        }
    }
}
