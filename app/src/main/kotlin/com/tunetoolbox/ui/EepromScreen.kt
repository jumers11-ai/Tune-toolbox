package com.tunetoolbox.ui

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import tunetoolbox.eeprom.Edc15Eeprom

/**
 * Edytor pamięci EEPROM sterownika EDC15 (24C04, 512 bajtów).
 *
 * Co tu widać i czemu akurat to: zrzut EEPROM-u niesie dane, których nie ma we wsadzie — stan immobilizera,
 * przebieg, kod logowania (PIN do programowania kluczy i adaptacji), VIN i numer immobilizera. Reszta tego
 * zrzutu to liczniki i dane adaptacyjne, których ten ekran celowo nie rusza.
 *
 * **Każda z tych wartości leży w zrzucie w dwóch kopiach** i sterownik porównuje je ze sobą. Ekran zapisuje
 * zawsze obie — nie da się tu zmienić jednej.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EepromScreen(
    state: AppState,
    onOpen: () -> Unit,
    onSaveAs: (ByteArray, String) -> Unit,
) {
    val eeprom = state.eeprom

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 10.dp)) {
        ScreenHeader(
            "EEPROM",
            if (eeprom == null) "Nie wczytano zrzutu" else state.eepromName,
            trailing = {
                if (eeprom != null && eeprom.isModified) StatusPill("zmieniony", WarnAmber)
            },
        )

        if (eeprom == null) {
            SectionCard("Wczytaj zrzut") {
                Text(
                    "Plik o rozmiarze dokładnie 512 bajtów. Albo wczytaj go z dysku, albo odczytaj wprost ze " +
                        "sterownika: ekran „Sterownik” → „Odczytaj EEPROM…”. Odczyt ze sterownika idzie po " +
                        "surowym K-line i wymaga kabla KKL, tak samo jak odczyt wsadu.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                PrimaryButton(onClick = onOpen) {
                    Text("Wczytaj zrzut EEPROM", style = MaterialTheme.typography.labelLarge)
                }
            }

            SectionCard("Co zmienia się w EEPROM-ie, a co we wsadzie", accent = MaterialTheme.colorScheme.outline) {
                KeyValue("Immobilizer", "w obu — EEPROM i wsad", mono = false)
                KeyValue("Przebieg", "tylko EEPROM", mono = false)
                KeyValue("Kod logowania (PIN)", "tylko EEPROM", mono = false)
                KeyValue("VIN, numer immobilizera", "tylko EEPROM (odczyt)", mono = false)
                KeyValue("Mapy, ograniczniki, sumy", "tylko wsad", mono = false)
                Spacer(Modifier.height(8.dp))
                Hint(
                    "Dlatego wyłączenie immobilizera „na pewno” wymaga obu plików: sterownik sprawdza i bajt we " +
                        "wsadzie, i stan w EEPROM-ie. Zmiana jednego z nich zostawia sterownik w stanie, " +
                        "którego jego własne oprogramowanie nie przewiduje.",
                )
            }
            return@Column
        }

        val warnings = remember(eeprom, state.eepromRevision) { eeprom.warnings() }
        if (warnings.isNotEmpty()) {
            SectionCard("Ten zrzut wygląda nietypowo", accent = WarnAmber) {
                for (w in warnings) {
                    Text(
                        "• $w",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "Nie znaczy to, że plik jest zepsuty — znaczy, że nie zgadza się z tym, czego aplikacja " +
                        "się po nim spodziewa. Zanim cokolwiek zapiszesz, upewnij się, że to odczyt z tego " +
                        "sterownika i że jest kompletny.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                )
            }
        }

        // ------------------------------------------------------- spójność i sumy pliku
        val integrity = remember(eeprom, state.eepromRevision) { eeprom.integrity() }
        SectionCard(
            title = "Spójność i sumy",
            trailing = {
                StatusPill(
                    if (integrity.allCopiesMatch) "kopie zgodne" else "kopie rozjechane",
                    if (integrity.allCopiesMatch) OkGreen else FailRed,
                )
            },
        ) {
            for (f in integrity.fields) {
                KeyValue(
                    f.label + (if (f.modified) " · zmienione" else ""),
                    f.value + (if (f.copiesMatch) "" else "  ⚠ kopie różne"),
                    mono = false,
                    valueColor = when {
                        !f.copiesMatch -> FailRed
                        f.modified -> WarnAmber
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                )
                Text(
                    "0x%04X i 0x%04X, %d B".format(f.offsetA, f.offsetB, f.length),
                    style = TechStyle,
                )
            }
            Spacer(Modifier.height(10.dp))
            KeyValue("CRC-32 zawartości", integrity.crc32Text)
            if (integrity.crc32 != integrity.originalCrc32) {
                KeyValue("CRC-32 wczytanego", integrity.originalCrc32Text, valueColor = Muted)
            }
            KeyValue("SHA-256", integrity.sha256.take(16) + "…")
            Spacer(Modifier.height(10.dp))
            Hint(
                "Nad tymi polami NIE MA sumy kontrolnej — widać to na plikach odniesienia: zmiana immobilizera " +
                    "czy przebiegu daje pliki różniące się wyłącznie bajtami tych pól. Spójności pilnują dwie " +
                    "inne rzeczy: każda wartość leży w dwóch kopiach, które sterownik porównuje (aplikacja " +
                    "zapisuje zawsze obie), a rekordy immobilizera sprawdza i poprawia samo oprogramowanie " +
                    "sterownika po starcie. CRC-32 i SHA-256 powyżej to sumy samego pliku, nie część formatu " +
                    "EEPROM-u: służą do odróżnienia dwóch zrzutów i do potwierdzenia zapisu.",
            )
        }

        // ------------------------------------------------------------------ dane pojazdu
        SectionCard("Dane pojazdu", accent = MaterialTheme.colorScheme.outline) {
            KeyValue("VIN", eeprom.vin ?: "nie odczytano")
            KeyValue("Numer immobilizera", eeprom.immobilizerId ?: "nie odczytano")
            val vin = eeprom.vin
            if (vin != null) {
                val info = remember(vin) { tunetoolbox.util.VINDecoder().decodeVINNumber(vin) }
                if (info.Valid) {
                    if (info.Make.isNotBlank()) KeyValue("Marka", info.Make, mono = false)
                    if (info.Model.isNotBlank()) KeyValue("Model", info.Model, mono = false)
                    if (info.Makeyear > 0) KeyValue("Rocznik", info.Makeyear.toString())
                    if (info.EngineType.isNotBlank()) KeyValue("Silnik z VIN-u", info.EngineType, mono = false)
                }
            }
        }

        // ------------------------------------------------------------------ immobilizer
        SectionCard(
            title = "Immobilizer",
            trailing = {
                if (eeprom.isFieldModified(Edc15Eeprom.Field.Immobilizer)) StatusPill("zmieniony", WarnAmber)
            },
        ) {
            val on = eeprom.immo == Edc15Eeprom.ImmoState.On
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        when (eeprom.immo) {
                            Edc15Eeprom.ImmoState.On -> "Włączony"
                            Edc15Eeprom.ImmoState.Off -> "Wyłączony"
                            Edc15Eeprom.ImmoState.Unknown -> "Nierozpoznany"
                        },
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "Zapis idzie w obie kopie bajtu naraz.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = on,
                    onCheckedChange = { state.eepromSetImmo(it) },
                )
            }
            if (eeprom.immo == Edc15Eeprom.ImmoState.Unknown) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Bajty immobilizera mają wartości spoza dwóch znanych. Przełącznik wpisze znaną wartość, " +
                        "ale najpierw sprawdź, czy to na pewno zrzut z EDC15.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                )
            }
            if (eeprom.isFieldModified(Edc15Eeprom.Field.Immobilizer)) {
                Spacer(Modifier.height(8.dp))
                SoftButton(onClick = { state.eepromRestoreImmo() }) {
                    Text("Przywróć", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // ------------------------------------------------------------------ przebieg
        SectionCard(
            title = "Przebieg",
            trailing = {
                if (eeprom.isFieldModified(Edc15Eeprom.Field.Odometer)) StatusPill("zmieniony", WarnAmber)
            },
        ) {
            var text by remember(state.eepromRevision) { mutableStateOf(eeprom.odometerKm.toString()) }
            KeyValue("W zrzucie", "%,d km".format(eeprom.odometerKm))
            if (eeprom.odometerKm != eeprom.originalOdometerKm) {
                KeyValue("Pierwotnie", "%,d km".format(eeprom.originalOdometerKm), valueColor = Muted)
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = text,
                onValueChange = { v -> text = v.filter { it.isDigit() }.take(7) },
                label = { Text("Przebieg w km") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    enabled = text.isNotBlank(),
                    onClick = {
                        val km = text.toLongOrNull()
                        if (km == null) {
                            state.toast = "To nie jest liczba kilometrów."
                        } else {
                            state.eepromSetOdometer(km)
                        }
                    },
                ) { Text("Ustaw", style = MaterialTheme.typography.labelLarge) }
                if (eeprom.isFieldModified(Edc15Eeprom.Field.Odometer)) {
                    SoftButton(onClick = { state.eepromRestoreOdometer() }) {
                        Text("Przywróć", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Hint(
                "Licznik zapisany jest w jednostkach po 10 m, w polu 28-bitowym, w dwóch kopiach. Aplikacja " +
                    "zapisuje obie i zostawia nietknięty starszy półbajt czwartego bajtu, który należy do " +
                    "innego pola. Zakres pola to 0..%,d km.".format(Edc15Eeprom.MAX_ODOMETER_KM),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                "Przebieg pokazywany na liczniku bierze się z kilku modułów naraz — zmiana w sterowniku " +
                    "silnika nie zmienia tego, co pamiętają zegary ani sterownik komfortu. Cofanie przebiegu " +
                    "przed sprzedażą auta jest w Polsce przestępstwem (art. 306a Kodeksu karnego).",
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }

        // ------------------------------------------------------------------ kod logowania
        SectionCard(
            title = "Kod logowania (PIN)",
            trailing = {
                if (eeprom.isFieldModified(Edc15Eeprom.Field.LoginCode)) StatusPill("zmieniony", WarnAmber)
            },
        ) {
            var code by remember(state.eepromRevision) { mutableStateOf(eeprom.loginCode.toString()) }
            KeyValue("W zrzucie", eeprom.loginCodeText)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = code,
                onValueChange = { v -> code = v.filter { it.isDigit() }.take(4) },
                label = { Text("Kod (0–9999)") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    enabled = code.isNotBlank(),
                    onClick = {
                        val v = code.toIntOrNull()
                        if (v == null) state.toast = "To nie jest kod."
                        else state.eepromSetLoginCode(v)
                    },
                ) { Text("Ustaw", style = MaterialTheme.typography.labelLarge) }
                if (eeprom.isFieldModified(Edc15Eeprom.Field.LoginCode)) {
                    SoftButton(onClick = { state.eepromRestoreLoginCode() }) {
                        Text("Przywróć", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Hint(
                "Ten kod podaje się przy programowaniu kluczy i przy adaptacjach. W diagnostyce zapisuje się go " +
                    "pięcioma cyframi, z wiodącym zerem — stąd „${eeprom.loginCodeText}”.",
            )
        }

        // -------------------------------------------------------- zapis do sterownika
        SectionCard("Zapis do sterownika", accent = if (eeprom.isModified) WarnAmber else MaterialTheme.colorScheme.outline) {
            val changes = remember(eeprom, state.eepromRevision) { eeprom.changeSummary() }
            if (changes.isEmpty()) {
                Text(
                    "Nic nie zmieniono, więc nie ma czego zapisywać do sterownika.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text("Do zapisania:", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                for (c in changes) {
                    Text("• $c", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 1.dp))
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "Zapis uruchamia się na ekranie „Sterownik” przyciskiem „Zapisz EEPROM…”, bo to tam leży " +
                        "obsługa kabla i usługa, która nie pozwala Androidowi ubić aplikacji w trakcie.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    "Wysłane zostaną wyłącznie zmienione bajty. Przed zapisem aplikacja odczyta EEPROM ze " +
                        "sterownika i porówna numer immobilizera oraz VIN z tym zrzutem — przy niezgodności nie " +
                        "wyśle nic, bo wgranie zrzutu z innego auta jest najgorszą rzeczą, jaka może się tu " +
                        "zdarzyć.",
                    style = MaterialTheme.typography.bodySmall,
                    color = WarnAmber,
                )
            }

            val backup = state.eepromBackup
            if (backup != null) {
                Spacer(Modifier.height(14.dp))
                Text("Kopia sprzed ostatniego zapisu", style = MaterialTheme.typography.titleSmall)
                Text(
                    "512 bajtów odczytanych ze sterownika tuż przed zapisem. To jedyna droga powrotu — zapisz ją.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                PrimaryButton(onClick = { onSaveAs(backup, state.eepromBackupName.ifBlank { "eeprom-kopia.bin" }) }) {
                    Text("Zapisz kopię", style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // ------------------------------------------------------------------ zapis
        SectionCard("Zapis do pliku") {
            Text(
                if (eeprom.isModified) "Zmienione wartości są w pamięci; plik na dysku jest nietknięty."
                else "Nic nie zmieniono.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    enabled = eeprom.isModified,
                    onClick = {
                        onSaveAs(eeprom.toByteArray(), suggestEepromName(state.eepromName))
                    },
                ) { Text("Zapisz jako…", style = MaterialTheme.typography.labelLarge) }
                SoftButton(enabled = eeprom.isModified, onClick = { state.eepromRevertAll() }) {
                    Text("Cofnij wszystko", style = MaterialTheme.typography.labelLarge)
                }
                SoftButton(onClick = onOpen) {
                    Text("Wczytaj inny", style = MaterialTheme.typography.labelLarge)
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Zachowaj oryginalny odczyt. Zrzut EEPROM-u jest jedynym miejscem, w którym stoi kod logowania " +
                    "i adaptacje — bez kopii nie ma do czego wrócić.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun suggestEepromName(name: String): String {
    val base = name.substringBeforeLast('.', name).ifBlank { "eeprom" }
    return "$base-zmieniony.bin"
}
