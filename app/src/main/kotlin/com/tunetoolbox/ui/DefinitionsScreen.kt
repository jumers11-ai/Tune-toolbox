package com.tunetoolbox.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import tunetoolbox.ecudef.EcuDefinition
import tunetoolbox.ecudef.VehicleCatalog

/**
 * Definicje sterowników: skąd wziąć adresy map.
 *
 * To jest ekran, który odpowiada na pytanie „skąd mam wiedzieć, pod którym adresem leży mapa dawki". Są trzy
 * drogi i ten ekran pokazuje je obok siebie, bo różnią się wiarygodnością:
 *
 * 1. **Definicje dołączone do aplikacji** (z projektu OpenTune) — każda mapa ma zapisane, skąd się wzięła:
 *    wyprowadzona z porównania prawdziwych wsadów, odczytana z nagłówka w obrazie, czy tylko zgadnięta dla
 *    rodziny. Ta notatka jest tu pokazana, bo bez niej adres jest nie do oceny.
 * 2. **Plik XDF z sieci** — format TunerPro, w którym krąży większość definicji społecznościowych.
 * 3. **Własny plik tekstowy** — jedna mapa w linii, opisany na ekranie „Mapy".
 *
 * Czego ten ekran nie robi: nie dokłada map sam z siebie. Adresy w definicji są przypisane do **wersji
 * oprogramowania** sterownika, a nie do modelu auta, więc dołożenie ich do listy jest decyzją użytkownika i ma
 * być widoczne.
 */
@Composable
fun DefinitionsScreen(state: AppState, onImportXdf: () -> Unit, onImportText: () -> Unit) {
    val session = state.session
    @Suppress("UNUSED_VARIABLE")
    val rev = state.revision

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(
            title = "Definicje map",
            subtitle = "Skąd aplikacja bierze adresy tablic",
        )

        if (session == null) {
            SectionCard("Najpierw otwórz wsad") {
                Text(
                    "Definicje dokłada się do otwartego pliku — dopiero wtedy wiadomo, które mapy się w nim " +
                        "w ogóle mieszczą.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        // ----------------------------------------------------------- dołączone definicje
        val candidates = remember(session, state.revision) { session.definitionCandidates() }

        SectionCard(
            title = "Dołączone definicje",
            trailing = { StatusPill("${candidates.size} pasuje", if (candidates.isEmpty()) Muted else Live) },
        ) {
            if (candidates.isEmpty()) {
                Text(
                    "Żadna z dołączonych definicji nie pasuje do tego pliku — ani numerem części, ani " +
                        "rozmiarem odczytu. To normalne: dołączone są definicje kilkunastu rodzin sterowników, " +
                        "a nie wszystkich.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (def in candidates) {
                    DefinitionRow(state, def, session.image.size)
                }
            }
        }

        // ------------------------------------------------------------------- import
        SectionCard("Wczytaj definicję z pliku") {
            Text(
                "Plik XDF (TunerPro) albo własna lista map. Mapy, które nie mieszczą się w otwartym wsadzie, " +
                    "są pomijane — z wypisanym powodem, a nie po cichu.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(onClick = onImportXdf) {
                    Text("Plik XDF", style = MaterialTheme.typography.labelLarge)
                }
                SoftButton(onClick = onImportText) {
                    Text("Lista tekstowa", style = MaterialTheme.typography.labelLarge)
                }
            }
            if (state.mapDefSummary.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(state.mapDefSummary, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.mapDefProblems.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                for (p in state.mapDefProblems.take(12)) {
                    Text(
                        "• $p",
                        style = MaterialTheme.typography.bodySmall,
                        color = WarnAmber,
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
                if (state.mapDefProblems.size > 12) {
                    Text(
                        "…i jeszcze ${state.mapDefProblems.size - 12}.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ------------------------------------------------------------- katalog pojazdów
        val part = session.info.partnumber.ifBlank { session.info.boschNumber }
        if (part.isNotBlank()) {
            val hits = remember(part) { VehicleCatalog.lookup(part) }
            SectionCard("W czym jeździł ten sterownik", accent = MaterialTheme.colorScheme.outline) {
                if (hits.isEmpty()) {
                    Text(
                        "Numeru $part nie ma w dołączonym katalogu. Katalog obejmuje " +
                            "${VehicleCatalog.size} numerów i jest daleki od kompletnego.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    for (h in hits.take(8)) {
                        KeyValue(h.module.ifBlank { "sterownik" }, h.summary, mono = false)
                    }
                    Spacer(Modifier.height(6.dp))
                    Hint(
                        "To wskazówka, nie identyfikacja auta: ten sam numer bywa w kilku modelach, a sterownik " +
                            "mógł zostać przełożony z innego samochodu.",
                    )
                }
            }
        }

        Spacer(Modifier.height(18.dp))
    }
}

/** Jedna dołączona definicja: co to jest, na czym sprawdzona i przycisk dołożenia jej map. */
@Composable
private fun DefinitionRow(state: AppState, def: EcuDefinition, imageSize: Int) {
    var open by remember(def.id) { mutableStateOf(false) }
    val maps = remember(def.id, imageSize) { def.mapsFor(imageSize) }
    val shape = RoundedCornerShape(16.dp)

    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape)
            .clickable { open = !open }
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).padding(end = 10.dp)) {
                Text(def.name, style = MaterialTheme.typography.titleSmall)
                Text(
                    "${maps.size} map pasuje do tego wsadu · ${def.family}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusPill(evidenceLabel(def.evidence), evidenceColor(def.evidence))
        }

        if (open) {
            Spacer(Modifier.height(10.dp))
            if (def.notes.isNotBlank()) {
                Hint(def.notes)
                Spacer(Modifier.height(8.dp))
            }
            for (m in def.maps.take(40)) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    ConfidenceDot(confidenceColor(m.confidence))
                    Column(Modifier.weight(1f).padding(start = 9.dp)) {
                        Text(m.name, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "0x%06X · %dx%d · %s".format(m.address, m.cols, m.rows, m.unit.ifBlank { "bez jednostki" }),
                            style = TechStyle,
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "Adresy w definicji są przypisane do wersji oprogramowania sterownika. Zanim coś zapiszesz, " +
                    "sprawdź na wykresie, czy mapa wygląda jak mapa: osie rosnące, wartości w sensownym zakresie.",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
            Spacer(Modifier.height(10.dp))
            PrimaryButton(
                onClick = {
                    val added = state.addFoundMaps(maps)
                    state.toast =
                        if (added == 0) "Te mapy są już na liście."
                        else "Dołożyłem $added map z definicji „${def.name}”."
                },
                enabled = maps.isNotEmpty(),
            ) {
                Text("Dołóż ${maps.size} map do listy", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** Kropka pewności mapy: zielona / pomarańczowa / czerwona, wedle notatki o pochodzeniu. */
@Composable
private fun ConfidenceDot(color: Color) {
    Box(
        Modifier
            .padding(top = 6.dp)
            .size(8.dp)
            .clip(CircleShape)
            .background(color),
    )
}

private fun evidenceLabel(evidence: String): String = when {
    evidence.contains("real-image", true) -> "sprawdzone na wsadzie"
    evidence.contains("synthetic", true) -> "tylko testy syntetyczne"
    evidence.isBlank() -> "bez adnotacji"
    else -> evidence
}

@Composable
private fun evidenceColor(evidence: String): Color = when {
    evidence.contains("real-image", true) -> OkGreen
    evidence.contains("synthetic", true) -> WarnAmber
    else -> Muted
}

@Composable
private fun confidenceColor(c: EcuDefinition.Confidence): Color = when (c) {
    EcuDefinition.Confidence.High -> OkGreen
    EcuDefinition.Confidence.Medium -> WarnAmber
    EcuDefinition.Confidence.Low -> FailRed
    EcuDefinition.Confidence.Unknown -> Muted
}
