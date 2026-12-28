package com.tunetoolbox.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import com.tunetoolbox.Screen
import tunetoolbox.checksum.ChecksumEngine
import tunetoolbox.ecudef.VehicleCatalog
import tunetoolbox.obd.DtcDatabase

/**
 * Ekran główny — co jest pod ręką i co dalej.
 *
 * Powód istnienia: po połączeniu dwóch projektów aplikacja robi trzy różne rzeczy (pracuje na pliku, gada ze
 * sterownikiem po K-line, gada po CAN-ie) i bez jednego miejsca startowego trzeba by zgadywać, od której
 * zakładki zacząć. Ten ekran odpowiada na dwa pytania: **co jest teraz otwarte / podłączone** i **co mogę z tym
 * zrobić** — i nic poza tym; sama praca dzieje się na ekranach, do których stąd prowadzą kafelki.
 */
@Composable
fun HomeScreen(state: AppState, onOpenFile: () -> Unit) {
    val session = state.session
    @Suppress("UNUSED_VARIABLE")
    val rev = state.revision // odczytane, żeby ekran przerysował się po każdej zmianie wsadu

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ScreenHeader(
            title = "VAG ANYTHING TOOL",
            subtitle = "Edytor map, diagnostyka i programator w jednym",
            trailing = {
                StatusPill(
                    text = if (state.simulation) "symulacja" else state.interfaceKind.label,
                    color = if (state.simulation) WarnAmber else Muted,
                )
            },
        )

        // ------------------------------------------------------------------ otwarty wsad
        if (session == null) {
            SectionCard("Wsad") {
                Text(
                    "Nie masz otwartego pliku. Edytor map, wyszukiwarka tablic i sumy kontrolne pracują na " +
                        "odczycie ze sterownika albo na pliku .bin z dysku.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                PrimaryButton(onClick = onOpenFile) { Text("Otwórz plik", style = MaterialTheme.typography.labelLarge) }
            }
        } else {
            val maps = session.parse.symbols.count { !state.isHidden(it) }
            SectionCard(
                title = session.name,
                trailing = {
                    StatusPill(
                        text = if (session.isModified) "zmieniony" else "bez zmian",
                        color = if (session.isModified) WarnAmber else OkGreen,
                    )
                },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    StatTile("%d kB".format(session.image.size / 1024), "rozmiar", Modifier.weight(1f))
                    StatTile(maps.toString(), "map", Modifier.weight(1f))
                    StatTile(
                        when (session.checksumFamily) {
                            ChecksumEngine.Family.Edc15p -> "EDC15"
                            ChecksumEngine.Family.Edc16Mpc -> "EDC16"
                            ChecksumEngine.Family.Me7 -> "ME7"
                            ChecksumEngine.Family.Unknown -> "—"
                        },
                        "sumy",
                        Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(12.dp))
                if (session.info.partnumber.isNotBlank()) {
                    KeyValue("Numer części", session.info.partnumber)
                }
                if (session.info.softwareNumber.isNotBlank()) {
                    KeyValue("Oprogramowanie", session.info.softwareNumber)
                }
                KeyValue("Schemat sum", session.checksumFamilyName, mono = false)
                if (session.checksumFamily == ChecksumEngine.Family.Unknown) {
                    Spacer(Modifier.height(6.dp))
                    Hint(
                        "Schematu sum kontrolnych tego pliku nie rozpoznałem, więc poprawianie sum jest " +
                            "wyłączone. To nie znaczy, że sumy są złe — znaczy, że nie wiem, gdzie są, a zapis " +
                            "pod zgadnięte adresy niszczy wsad.",
                    )
                }
            }
        }

        // ------------------------------------------------------------------ co robić dalej
        SectionCard("Praca na pliku") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NavTile(AppIcon.File, "Wsad", Modifier.weight(1f)) { state.goRoot(Screen.Files) }
                NavTile(AppIcon.Maps, "Mapy", Modifier.weight(1f)) { state.goRoot(Screen.MapList) }
                NavTile(AppIcon.Sliders, "Strojenie", Modifier.weight(1f)) { state.go(Screen.Tuning) }
                NavTile(AppIcon.Chip, "Definicje", Modifier.weight(1f)) { state.go(Screen.Definitions) }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NavTile(AppIcon.Chip, "EEPROM", Modifier.weight(1f)) { state.go(Screen.Eeprom) }
                NavTile(AppIcon.Sliders, "Multimapa", Modifier.weight(1f)) { state.go(Screen.Multimap) }
                NavTile(AppIcon.Tools, "Narzędzia", Modifier.weight(1f)) { state.goRoot(Screen.Tools) }
                Spacer(Modifier.weight(1f))
            }
        }

        SectionCard("Rozmowa ze sterownikiem") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                NavTile(AppIcon.Gauge, "Na żywo", Modifier.weight(1f)) { state.goRoot(Screen.Live) }
                NavTile(AppIcon.Fault, "Usterki", Modifier.weight(1f)) { state.go(Screen.Faults) }
                NavTile(AppIcon.Obd, "OBD-II", Modifier.weight(1f)) { state.go(Screen.Obd) }
                NavTile(AppIcon.Chip, "CAN / UDS", Modifier.weight(1f)) { state.go(Screen.Uds) }
            }
            Spacer(Modifier.height(10.dp))
            Hint(
                "K-line (KW1281 i KWP2000) obsługuje EDC15 i wczesne EDC16 — to ścieżka „Na żywo”, „Usterki” i " +
                    "„Sterownik”. Auta z diagnostyką na CAN-ie (mniej więcej od 2004–2008) odpowiadają na UDS, " +
                    "czyli zakładka „CAN / UDS”, i wymagają adaptera ELM327.",
            )
        }

        // ------------------------------------------------------------------ co aplikacja wie
        SectionCard("Dołączone dane", accent = MaterialTheme.colorScheme.outline) {
            KeyValue("Opisy kodów usterek", "%,d".format(DtcDatabase.size))
            KeyValue("Katalog pojazdów", "%,d numerów części".format(VehicleCatalog.size), mono = false)
            KeyValue("Definicje sterowników", tunetoolbox.ecudef.EcuDefLibrary.all().size.toString())
            KeyValue("Tabela silników", "%d kodów".format(tunetoolbox.tuning.EngineTable.size), mono = false)
            Spacer(Modifier.height(8.dp))
            Hint(
                "Te zbiory pochodzą z projektu OpenTune i katalogu opendbc. Opisy kodów z zakresu " +
                    "znormalizowanego (P0…, U0…) obowiązują u każdego producenta; opisy kodów P1… pochodzą ze " +
                    "zbiorczej tablicy wielu marek i aplikacja pokazuje je z zastrzeżeniem, bo mogą dotyczyć " +
                    "innego auta.",
            )
        }

        Spacer(Modifier.height(18.dp))
    }
}
