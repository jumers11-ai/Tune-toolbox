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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import tunetoolbox.multimap.Multimap

/**
 * Multimapa: przełącznik zestawów map w sterowniku.
 *
 * Ten ekran jest zbudowany inaczej niż reszta aplikacji i celowo stawia opór. Każda inna operacja zmienia dane
 * we wsadzie; ta **dokłada do oprogramowania sterownika procedurę, której producent tam nie umieścił**, i
 * przekierowuje do niej jeden skok w kodzie fabrycznym. Dlatego:
 *
 * * najpierw jest odczyt stanu, bez żadnego przycisku zapisu,
 * * przeszkody są wypisane wprost, zamiast wyszarzonego przycisku bez wyjaśnienia,
 * * instalacja wymaga osobnego potwierdzenia, w którym napisane jest, co dokładnie się stanie,
 * * i jest powiedziane, czego nikt nie sprawdził.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MultimapScreen(state: AppState) {
    val session = state.session
    @Suppress("UNUSED_VARIABLE")
    val rev = state.revision
    var confirmInstall by remember { mutableStateOf(false) }
    var confirmClone by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
        ScreenHeader("Multimapa", "Przełącznik 2–3 zestawów map w sterowniku")

        SectionCard("Czym to się różni od reszty aplikacji", accent = FailRed) {
            Text(
                "Multimapa dokłada do oprogramowania sterownika własną procedurę i przekierowuje do niej skok w " +
                    "kodzie fabrycznym. Od tej chwili sterownik przy każdym starcie wykonuje kod, którego " +
                    "producent tam nie umieścił.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "W projekcie, z którego ta funkcja pochodzi, została sprawdzona NA STANOWISKU, NA JEDNEJ " +
                    "wersji oprogramowania (1037366500). Na pozostałych wersjach zgadza się tylko struktura " +
                    "pliku — tego, że sterownik z taką procedurą wstanie, nikt nie potwierdził. Ten port nie " +
                    "był uruchomiony na żadnym sterowniku ani razu.",
                style = MaterialTheme.typography.bodyMedium,
                color = FailRed,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Rób to na sterowniku, który możesz stracić, i zachowaj oryginalny odczyt.",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }

        if (session == null) {
            SectionCard("Najpierw otwórz wsad") {
                Text(
                    "Multimapa dotyczy pełnego odczytu EDC15P o rozmiarze 512 kB.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }

        val a = state.multimapAnalysis

        SectionCard(
            title = "Stan wsadu",
            trailing = {
                if (a != null) {
                    StatusPill(
                        if (a.installed) "zainstalowana" else "brak",
                        if (a.installed) Live else Muted,
                    )
                }
            },
        ) {
            if (a == null) {
                Text(
                    "Przeczytaj wsad, żeby zobaczyć, czy multimapa da się w nim zainstalować. Samo czytanie " +
                        "niczego nie zmienia.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(12.dp))
                PrimaryButton(enabled = state.busy == null, onClick = { state.multimapAnalyze() }) {
                    Text("Przeczytaj wsad", style = MaterialTheme.typography.labelLarge)
                }
            } else {
                KeyValue("Numer oprogramowania", a.softwareNumber ?: "nie odczytano")
                KeyValue("Numer części", a.partNumber ?: "nie odczytano")
                KeyValue(
                    "Punkt zaczepienia",
                    a.hook?.let { "0x%05X%s".format(it.offset, if (it.patched) " (podpięty)" else "") }
                        ?: "nie znaleziono",
                    valueColor = if (a.hook == null) FailRed else MaterialTheme.colorScheme.onSurface,
                )
                KeyValue(
                    "Zapis do EEPROM-u",
                    a.eeOffset?.let { "0x%05X".format(it) } ?: "nie znaleziono",
                    valueColor = if (a.eeOffset == null) WarnAmber else MaterialTheme.colorScheme.onSurface,
                )
                KeyValue(
                    "Układ sum kontrolnych",
                    if (a.layout.complete) "${a.layout.blocks.size} bloków (${a.layout.source})"
                    else "nierozpoznany",
                    valueColor = if (a.layout.complete) OkGreen else FailRed,
                )
                if (a.layout.complete) {
                    KeyValue(
                        "Sumy",
                        if (a.badBlocks.isEmpty()) "zgadzają się" else "${a.badBlocks.size} nie zgadza się",
                        valueColor = if (a.badBlocks.isEmpty()) OkGreen else WarnAmber,
                        mono = false,
                    )
                }
                if (a.installed) {
                    KeyValue("Profil", a.profile?.label ?: "nierozpoznany", mono = false)
                    a.stubOffset?.let { KeyValue("Procedura pod", "0x%05X".format(it)) }
                    a.vinGate?.let {
                        KeyValue("Bramka VIN", it, valueColor = if (it == "obecna") WarnAmber else OkGreen, mono = false)
                    }
                } else {
                    a.freeOffset?.let { KeyValue("Wolne miejsce", "0x%05X".format(it)) }
                }

                Spacer(Modifier.height(10.dp))
                SoftButton(enabled = state.busy == null, onClick = { state.multimapAnalyze() }) {
                    Text("Przeczytaj jeszcze raz", style = MaterialTheme.typography.labelLarge)
                }

                a.blocker?.let { why ->
                    Spacer(Modifier.height(12.dp))
                    Text(why, style = MaterialTheme.typography.bodyMedium, color = WarnAmber)
                }
            }
        }

        if (a == null) return@Column

        // ------------------------------------------------------------------ banki
        SectionCard("Banki kalibracji") {
            for (b in a.banks) {
                KeyValue(
                    "0x%05X (DPP 0x%02X)".format(b.offset, b.dpp),
                    b.label + (if (b.dpp == 0x3C) " · startowy" else ""),
                    mono = false,
                    valueColor = if (b.empty) WarnAmber else MaterialTheme.colorScheme.onSurface,
                )
            }
            Spacer(Modifier.height(10.dp))
            val emptyCount = a.banks.count { it.empty }
            if (emptyCount > 0) {
                Text(
                    "Pustych banków: $emptyCount. Przełącznik przestawia sterownik na wybrany bank — jeśli ten " +
                        "bank jest pusty, silnik na nim nie zapali. Skopiuj bank startowy do pustych, zanim " +
                        "zainstalujesz multimapę, i dopiero potem edytuj kopie.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = WarnAmber,
                )
                Spacer(Modifier.height(10.dp))
                PrimaryButton(
                    enabled = !a.installed && state.busy == null,
                    onClick = { confirmClone = true },
                ) {
                    Text("Skopiuj bank startowy do pustych", style = MaterialTheme.typography.labelLarge)
                }
                if (a.installed) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Kopiowanie jest wyłączone, bo multimapa jest już zainstalowana: procedura może leżeć " +
                            "w jednym z tych banków i kopiowanie by ją zamazało.",
                        style = MaterialTheme.typography.bodySmall,
                        color = FailRed,
                    )
                }
            } else {
                Text(
                    "Wszystkie banki mają zawartość — przełącznik ma co przełączać.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = OkGreen,
                )
            }
        }

        // ------------------------------------------------------------- instalacja
        if (!a.installed) {
            SectionCard("Instalacja") {
                Text(
                    "Profil decyduje, który przełącznik w aucie czyta doklejona procedura:",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                for (p in Multimap.Profile.values()) {
                    ProfileRow(
                        profile = p,
                        selected = p == state.multimapProfile,
                        onClick = { state.multimapProfile = p },
                    )
                }

                if (state.multimapProfile == Multimap.Profile.Clutch) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Zapamiętuj wybór", style = MaterialTheme.typography.titleSmall)
                            Text(
                                if (a.eeOffset == null)
                                    "Niedostępne: w tym wsadzie nie ma procedury zapisu do EEPROM-u."
                                else "Wybrany bank przeżyje wyłączenie zapłonu.",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (a.eeOffset == null) WarnAmber
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.multimapPersist && a.eeOffset != null,
                            enabled = a.eeOffset != null,
                            onCheckedChange = { state.multimapPersist = it },
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(end = 12.dp)) {
                            Text("Pokaż numer mapy obrotomierzem", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "Po przełączeniu wskazówka pokazuje 1000, 2000 albo 3000 obr/min.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = state.multimapGauge,
                            onCheckedChange = { state.multimapGauge = it },
                        )
                    }
                }

                Spacer(Modifier.height(14.dp))
                if (a.blocker != null) {
                    Text(
                        "Instalacja jest niemożliwa w tym pliku — powód wyżej.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = WarnAmber,
                    )
                } else {
                    DangerButton("Zainstaluj multimapę", enabled = state.busy == null) { confirmInstall = true }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Po instalacji wsad zostaje automatycznie zapieczętowany — sum kontrolnych nie trzeba " +
                            "poprawiać osobno.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            // ----------------------------------------------------- wsad od kogoś innego
            SectionCard("Zainstalowana multimapa") {
                Text(
                    "Multimapa jest w tym pliku. Usunąć jej ta aplikacja nie potrafi — do stanu fabrycznego " +
                        "wraca się, wgrywając zachowany oryginalny odczyt.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (a.vinGate == "obecna") {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Procedura ma czynną bramkę VIN: przerywa działanie, gdy numer nadwozia nie zgadza się " +
                            "z tym, dla którego ją zrobiono. W cudzym wsadzie znaczy to, że w Twoim aucie " +
                            "multimapa nie zadziała.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = WarnAmber,
                    )
                    Spacer(Modifier.height(10.dp))
                    PrimaryButton(enabled = state.busy == null, onClick = { state.multimapStripVin() }) {
                        Text("Usuń bramkę VIN", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    if (confirmClone) {
        val a = state.multimapAnalysis
        ConfirmDialog(
            title = "Skopiować bank startowy?",
            message = "Zawartość banku startowego (0x70000) zostanie skopiowana do pustych banków. " +
                "To ${(a?.banks?.count { it.empty } ?: 0) * 48} kB zapisu we wsadzie. " +
                "Operację da się cofnąć przyciskiem cofania, dopóki nie zapiszesz pliku.",
            confirmLabel = "Skopiuj",
            dismissLabel = "Anuluj",
            onConfirm = {
                confirmClone = false
                state.multimapCloneBanks()
            },
            onDismiss = { confirmClone = false },
        )
    }

    if (confirmInstall) {
        val profile = state.multimapProfile
        ConfirmDialog(
            title = "Zainstalować multimapę?",
            message = "Do wsadu zostanie dopisana procedura profilu „${profile.label}”, jeden skok w kodzie " +
                "fabrycznym zostanie przekierowany na nią, a plik zostanie zapieczętowany od nowa.\n\n" +
                "Sprawdzone na stanowisku na JEDNEJ wersji oprogramowania. Jeśli Twoja jest inna, sterownik " +
                "może nie wstać. Upewnij się, że masz zachowany oryginalny odczyt.",
            confirmLabel = "Zainstaluj",
            dismissLabel = "Anuluj",
            destructive = true,
            onConfirm = {
                confirmInstall = false
                state.multimapInstall()
            },
            onDismiss = { confirmInstall = false },
        )
    }
}

/** Jeden profil na liście wyboru: nazwa, opis i zaznaczenie. */
@Composable
private fun ProfileRow(profile: Multimap.Profile, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .background(if (selected) scheme.primaryContainer else scheme.surfaceVariant)
            .border(1.dp, if (selected) scheme.primary else scheme.outlineVariant, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(
            profile.label,
            style = MaterialTheme.typography.titleSmall,
            color = if (selected) scheme.primary else scheme.onSurface,
        )
        Text(
            profile.description,
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
        )
    }
}
