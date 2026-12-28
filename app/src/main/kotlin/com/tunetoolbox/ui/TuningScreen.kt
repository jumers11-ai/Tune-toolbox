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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import tunetoolbox.tuning.Edc15Switches
import tunetoolbox.tuning.EngineTable
import tunetoolbox.tuning.Stage1

/**
 * Strojenie wsadu EDC15P: gotowe nastawienia dawki i doładowania oraz pojedyncze przełączniki.
 *
 * Ekran jest zbudowany tak, żeby **nic nie działo się jednym dotknięciem**: najpierw plan albo odczyt stanu,
 * potem widać, co dokładnie się zmieni, i dopiero wtedy jest przycisk zapisu. Powód jest prosty — każda z tych
 * operacji zmienia wsad, który potem wgrywa się do sterownika, a cofnąć ją można tylko tak długo, jak długo ma
 * się oryginalny plik.
 *
 * Po każdej zmianie trzeba poprawić sumy kontrolne — ekran o tym przypomina i prowadzi na ekran wsadu.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TuningScreen(state: AppState) {
    val session = state.session
    @Suppress("UNUSED_VARIABLE")
    val rev = state.revision

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
        ScreenHeader("Strojenie", "Nastawienia i przełączniki wsadu EDC15P")

        if (session == null) {
            SectionCard("Najpierw otwórz wsad") {
                Text(
                    "Te narzędzia pracują na otwartym pliku .bin, nie na podłączonym sterowniku.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        SectionCard("Zanim zaczniesz", accent = WarnAmber) {
            Text(
                "Wyliczenia są kalibracyjne: nie były sprawdzane ani na hamowni, ani na drodze. Nastawienia " +
                    "podnoszą ograniczniki dawki i cel doładowania w granicach, jakie dopuszcza tabela silnika " +
                    "— nie wiedzą nic o stanie Twojego silnika, sprzęgła ani wtryskiwaczy.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Zachowaj oryginalny odczyt i po każdej zmianie popraw sumy kontrolne na ekranie „Wsad”.",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }

        // ------------------------------------------------------------------- Stage 1
        Stage1Card(state)

        // --------------------------------------------------------------- przełączniki
        SwitchesCard(state)

        // ------------------------------------------------------------------- N75
        N75Card(state)

        // ------------------------------------------------------- masa powietrza i banki
        SectionCard("Masa powietrza i banki kodu") {
            var percent by remember { mutableStateOf("10") }
            Text(
                "Skalowanie map masy powietrza przesuwa cały model napełnienia — to, ile sterownik myśli, że " +
                    "dostał powietrza. Używa się tego po zmianie przepływomierza; tym samym łatwo rozstroić " +
                    "wszystko, co od masy powietrza zależy.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = percent,
                onValueChange = { v -> percent = v.filter { it.isDigit() || it == '-' }.take(4) },
                label = { Text("Zmiana w procentach") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(onClick = { state.tuningScaleAirMass(percent.toDoubleOrNull() ?: 0.0) }) {
                    Text("Przeskaluj masę powietrza", style = MaterialTheme.typography.labelLarge)
                }
                SoftButton(onClick = { state.tuningSyncCodeBlocks() }) {
                    Text("Wyrównaj banki kodu", style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(8.dp))
            Hint(
                "EDC15P trzyma po kilka banków kalibracji i sterownik może sięgnąć do innego niż ten, w którym " +
                    "edytowało się mapy — wtedy zmiany „znikają”. Wyrównanie kopiuje mapy z banku startowego do " +
                    "pozostałych, ale tylko te o tej samej nazwie i rozmiarze.",
            )
        }

        // ------------------------------------------------------------- multimapa
        SectionCard("Multimapa", accent = FailRed) {
            Text(
                "Przełącznik 2–3 zestawów map w sterowniku. To jedyna operacja w tej aplikacji, która dokłada " +
                    "do oprogramowania sterownika własną procedurę — ma własny ekran, bo wymaga osobnego " +
                    "przygotowania wsadu i osobnej zgody.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            SoftButton(onClick = { state.go(com.tunetoolbox.Screen.Multimap) }) {
                Text("Otwórz multimapę", style = MaterialTheme.typography.labelLarge)
            }
        }

        // ----------------------------------------------------- kody usterek we wsadzie
        DtcInFileCard(state)
    }
}

// --------------------------------------------------------------------------- Stage 1

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stage1Card(state: AppState) {
    var engineCode by remember { mutableStateOf(state.tuningEngineCode) }
    var showEngines by remember { mutableStateOf(false) }
    val engine = remember(engineCode) { EngineTable.byCode(engineCode) }
    val plan = state.stage1Plan

    SectionCard(
        title = "Nastawienia (Stage)",
        trailing = { if (plan != null) StatusPill("${plan.items.size} map", Live) },
    ) {
        // Wybór silnika — bez niego nie ma skąd wziąć celów.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    engine?.summary ?: "Nie wybrano silnika",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    if (engine == null) "Cele dawki i doładowania biorą się z tabeli silnika."
                    else if (!engine.usableForStage1) "Ten silnik nie ma w tabeli danych do policzenia celu."
                    else "Turbosprężarka: ${engine.turbo.ifBlank { "nieznana" }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SoftButton(onClick = { showEngines = !showEngines }) {
                Text(if (showEngines) "Zwiń" else "Wybierz", style = MaterialTheme.typography.labelLarge)
            }
        }

        if (showEngines) {
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (e in EngineTable.tunable()) {
                    Chip(label = e.code, selected = e.code == engineCode) {
                        engineCode = e.code
                        state.tuningEngineCode = e.code
                        showEngines = false
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            Hint(
                "Kod silnika jest na tabliczce i w dowodzie rejestracyjnym. Jeśli Twojego nie ma na liście, " +
                    "tabela nie ma dla niego danych i automatyczny plan się nie policzy.",
            )
        }

        Spacer(Modifier.height(12.dp))

        // Nastawienie.
        Text(
            "Nastawienie:",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(6.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in Stage1.Preset.values()) {
                Chip(label = p.label, selected = p == state.stage1Preset) { state.stage1Preset = p }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            state.stage1Preset.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        if (state.stage1Preset == Stage1.Preset.Custom) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = state.stage1CustomFuel,
                    onValueChange = { v -> state.stage1CustomFuel = v.filter { it.isDigit() || it == '.' }.take(5) },
                    label = { Text("Dawka mg") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                OutlinedTextField(
                    value = state.stage1CustomBoost,
                    onValueChange = { v -> state.stage1CustomBoost = v.filter { it.isDigit() }.take(5) },
                    label = { Text("Doładowanie mbar") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
            }
        }

        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                enabled = engine != null && engine.usableForStage1 && state.busy == null,
                onClick = { state.stage1BuildPlan() },
            ) { Text("Policz plan", style = MaterialTheme.typography.labelLarge) }
            if (plan != null && !plan.isEmpty) {
                SoftButton(onClick = { state.stage1Apply() }) {
                    Text("Zapisz do wsadu", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Podsumowanie planu.
        if (plan != null) {
            Spacer(Modifier.height(14.dp))
            val t = plan.targets
            KeyValue("Cel dawki", "%.1f mg (sufit %.1f)".format(t.fuel, t.cap))
            KeyValue("Cel doładowania", "%.0f mbar (sufit %.0f)".format(t.boost, t.ceiling))
            t.fuelGainPercent?.let { KeyValue("Wobec fabrycznej", "+%.0f %%".format(it)) }
            KeyValue("Powietrze na suw", "%.0f mg".format(plan.review.airMgPerStroke))
            KeyValue(
                "Współczynnik λ w szczycie",
                "%.2f".format(plan.review.lambda),
                valueColor = if (plan.review.lambda < 1.15) FailRed else OkGreen,
            )
            KeyValue("Szacowany moment", "~%.0f Nm".format(plan.review.torqueNm))

            Spacer(Modifier.height(10.dp))
            Text(plan.summary, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            for (item in plan.items) {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "0x%06X · %.1f → %.1f · %d komórek".format(
                                item.address, item.peak, item.newPeak, item.changedCells,
                            ),
                            style = TechStyle,
                        )
                    }
                }
            }
            if (plan.skipped.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Pominięte:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                for (s in plan.skipped.take(8)) {
                    Text("• ${s.name} — ${s.why}", style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            for (note in plan.notes) {
                Spacer(Modifier.height(8.dp))
                Text(note, style = MaterialTheme.typography.bodySmall, color = WarnAmber)
            }
        }
    }
}

// ----------------------------------------------------------------------- przełączniki

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwitchesCard(state: AppState) {
    val session = state.session ?: return
    val rev = remember(state.revision) { Edc15Switches.revLimiterSites(session.image) }
    val immo = remember(state.revision) { Edc15Switches.immoSites(session.image) }
    val boot = remember(state.revision) { Edc15Switches.bootCheckSites(session.image) }
    var rpm by remember(state.revision) { mutableStateOf(rev.firstOrNull()?.rpm?.toString() ?: "") }

    SectionCard("Przełączniki we wsadzie") {
        // Ogranicznik obrotów.
        Text("Ogranicznik obrotów", style = MaterialTheme.typography.titleSmall)
        if (rev.isEmpty()) {
            Text(
                "Nie znalazłem bloku ogranicznika obrotów w tym pliku. To nie znaczy, że go nie ma — znaczy, " +
                    "że nie pasuje do sygnatury, którą aplikacja zna.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (s in rev) {
                KeyValue("0x%05X".format(s.valueOffset), "${s.rpm} obr/min (histereza ${s.hysteresis})")
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = rpm,
                    onValueChange = { v -> rpm = v.filter { it.isDigit() }.take(4) },
                    label = { Text("Obroty") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                PrimaryButton(
                    enabled = rpm.isNotBlank(),
                    onClick = { state.tuningSetRevLimiter(rpm.toIntOrNull() ?: 0) },
                ) { Text("Ustaw", style = MaterialTheme.typography.labelLarge) }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Immobilizer we wsadzie.
        Text("Immobilizer (we wsadzie)", style = MaterialTheme.typography.titleSmall)
        if (immo.isEmpty()) {
            Text(
                "Nie znalazłem rekordu immobilizera w tym pliku.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (s in immo) {
                KeyValue(
                    "0x%05X".format(s.offset),
                    when (s.state) {
                        Edc15Switches.ImmoState.On -> "włączony"
                        Edc15Switches.ImmoState.Off -> "wyłączony"
                        Edc15Switches.ImmoState.Unknown -> "nierozpoznany"
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton(onClick = { state.tuningSetImmo(true) }) {
                    Text("Wyłącz", style = MaterialTheme.typography.labelLarge)
                }
                SoftButton(onClick = { state.tuningSetImmo(false) }) {
                    Text("Włącz", style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(6.dp))
            Hint(
                "To jest przełącznik we wsadzie. Sterownik sprawdza także stan w EEPROM-ie (ekran „EEPROM”), " +
                    "więc sama zmiana tutaj nie wystarczy.",
            )
        }

        Spacer(Modifier.height(16.dp))

        // Kontrola sum kontrolnych przy starcie.
        Text("Kontrola sum przy starcie", style = MaterialTheme.typography.titleSmall)
        if (boot.isEmpty()) {
            Text(
                "Nie znalazłem tego przełącznika w tym pliku.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            for (s in boot) {
                KeyValue(
                    "0x%05X".format(s.offset),
                    when (s.state) {
                        Edc15Switches.BootCheckState.Active -> "sprawdzanie włączone"
                        Edc15Switches.BootCheckState.Bypassed -> "pominięte"
                        Edc15Switches.BootCheckState.Unknown -> "nierozpoznane"
                    },
                )
            }
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SoftButton(onClick = { state.tuningSetBootCheck(true) }) {
                    Text("Wyłącz kontrolę", style = MaterialTheme.typography.labelLarge)
                }
                SoftButton(onClick = { state.tuningSetBootCheck(false) }) {
                    Text("Przywróć", style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "To furtka serwisowa, nie sposób na pominięcie poprawiania sum: wsad z błędnymi sumami nadal " +
                    "będzie pokazywany jako niepoprawny, a przywrócenie kontroli bez poprawienia sum zablokuje " +
                    "sterownik.",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }
    }
}

// ------------------------------------------------------------------------------ N75

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun N75Card(state: AppState) {
    SectionCard("Geometria turbiny (N75)") {
        Text(
            "Dwie zmiany w mapie wypełnienia zaworu N75. Obie dotyczą tylko tej mapy i obie da się cofnąć " +
                "przyciskiem cofania na ekranie map.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(onClick = { state.tuningDeepIdle() }) {
                Text("Głęboki bieg jałowy", style = MaterialTheme.typography.labelLarge)
            }
            SoftButton(onClick = { state.tuningVntFlutter() }) {
                Text("Trzepotanie geometrii", style = MaterialTheme.typography.labelLarge)
            }
        }
        Spacer(Modifier.height(10.dp))
        Hint(
            "Głęboki bieg jałowy trzyma geometrię przymkniętą przy niskich obrotach i małej dawce — " +
                "szybciej buduje się doładowanie przy ruszaniu. Trzepotanie ustawia 0 % przy zerowym " +
                "obciążeniu, przez co przy puszczeniu gazu powietrze ucieka przez sprężarkę z " +
                "charakterystycznym dźwiękiem; to zmiana wyłącznie dla efektu i obciąża łożyskowanie " +
                "turbosprężarki.",
        )
    }
}

// ------------------------------------------------------------ kody usterek we wsadzie

@Composable
private fun DtcInFileCard(state: AppState) {
    val found = state.dtcInFile

    SectionCard(
        title = "Kody usterek we wsadzie",
        accent = if (found.isNullOrEmpty()) MaterialTheme.colorScheme.primary else WarnAmber,
        trailing = { if (found != null) StatusPill("${found.size}", Muted) },
    ) {
        Text(
            "To nie jest kasowanie usterek. Tu wyłącza się sam rekord w oprogramowaniu, więc sterownik " +
                "przestaje daną usterkę zgłaszać także wtedy, gdy ona występuje.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "Dla kodów związanych z emisją spalin oznacza to, że auto przestaje spełniać warunki dopuszczenia " +
                "do ruchu. Usunięcie zgłoszenia nie naprawia usterki — sprawia tylko, że samochód o niej milczy.",
            style = MaterialTheme.typography.bodySmall,
            color = WarnAmber,
        )
        Spacer(Modifier.height(12.dp))
        PrimaryButton(enabled = state.busy == null, onClick = { state.dtcScanFile() }) {
            Text(
                if (found == null) "Przeszukaj wsad" else "Przeszukaj jeszcze raz",
                style = MaterialTheme.typography.labelLarge,
            )
        }

        if (found != null) {
            Spacer(Modifier.height(12.dp))
            if (found.isEmpty()) {
                Text(
                    "Nie znalazłem rekordów usterek w tym pliku.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (e in found.take(40)) {
                    val disabled = state.session?.let { e.isDisabled(it.image) } ?: false
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(e.code, style = NumberStyle)
                                Spacer(Modifier.width(8.dp))
                                StatusPill(
                                    when (e.confidence) {
                                        tunetoolbox.tuning.DtcRecords.Confidence.High -> "pewne"
                                        tunetoolbox.tuning.DtcRecords.Confidence.Review -> "do obejrzenia"
                                        tunetoolbox.tuning.DtcRecords.Confidence.Discovered -> "odkryte"
                                    },
                                    when (e.confidence) {
                                        tunetoolbox.tuning.DtcRecords.Confidence.High -> OkGreen
                                        tunetoolbox.tuning.DtcRecords.Confidence.Review -> WarnAmber
                                        tunetoolbox.tuning.DtcRecords.Confidence.Discovered -> Muted
                                    },
                                )
                            }
                            if (e.description.isNotBlank()) {
                                Text(e.description, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("${e.copies} kopii · ${e.confidenceReason}", style = TechStyle)
                        }
                        SoftButton(
                            onClick = {
                                if (disabled) state.dtcRestoreInFile(e) else state.dtcDisableInFile(e)
                            },
                        ) {
                            Text(
                                if (disabled) "Przywróć" else "Wyłącz",
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                if (found.size > 40) {
                    Text(
                        "…i jeszcze ${found.size - 40} kodów.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Muted,
                    )
                }
            }
        }
    }
}

/** Plakietka wyboru — jedna, wspólna dla wszystkich list na tym ekranie. */
@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(14.dp)
    Text(
        label,
        style = MaterialTheme.typography.labelLarge,
        color = if (selected) scheme.primary else scheme.onSurface,
        modifier = Modifier
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surfaceVariant)
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
    )
}
