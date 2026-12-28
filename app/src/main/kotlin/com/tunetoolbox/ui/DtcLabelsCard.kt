package com.tunetoolbox.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.tunetoolbox.AppState
import tunetoolbox.obd.DtcResolver
import tunetoolbox.obd.DtcText

/**
 * Skąd biorą się opisy kodów — i jak dołożyć te, których aplikacja nie zawiera.
 *
 * Rozróżnienie jest tu pokazane wprost, bo na podstawie opisu usterki ktoś kupuje część: opisy kodów
 * znormalizowanych OBD-II pochodzą z normy i są wpisane w aplikację, a opisy kodów VAG-a i kodów producenta
 * pochodzą wyłącznie z pliku, który wczytał użytkownik. Niczego pomiędzy aplikacja nie zmyśla.
 */
@Composable
fun DtcLabelsCard(state: AppState, onImport: () -> Unit) {
    SectionCard("Opisy kodów") {
        KeyValue("Kody znormalizowane OBD-II", DtcText.genericCount.toString() + " opisów po polsku")
        KeyValue("Dołączona baza kodów", "%,d opisów".format(tunetoolbox.obd.DtcDatabase.size), mono = false)
        if (state.dtcLabels.size > 0) {
            KeyValue("Z Twojego pliku", state.dtcLabels.size.toString() + " opisów", valueColor = OkGreen)
            if (state.dtcLabelsName.isNotBlank()) {
                Text(state.dtcLabelsName, style = TechStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Hint(
                "Pięciocyfrowe kody VAG-a (np. 00561) i kody producenta (P1…) nie mają opisów w aplikacji — " +
                    "ich źródłem jest baza oprogramowania diagnostycznego, której nie wolno tu powielać, a " +
                    "wymyślony opis usterki jest gorszy niż jego brak. Możesz wczytać własną listę.",
            )
            Text(
                "Format: jedna linia na kod, kod i opis rozdzielone średnikiem, przecinkiem, tabulatorem, " +
                    "znakiem równości albo spacją. Linie od „#” są pomijane.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                "00561;Adaptacja - granica regulacji\n18010 = Zasilanie, zacisk 30 - zbyt niskie",
                style = TechStyle,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SoftButton(onClick = onImport) {
                Text(
                    if (state.dtcLabels.size > 0) "Wczytaj inny plik" else "Wczytaj plik z opisami",
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            if (state.dtcLabels.size > 0) {
                TextButton(onClick = { state.clearDtcLabels() }) {
                    Text("Usuń", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/**
 * Opis pod kodem: z pliku użytkownika, z normy, albo zdanie mówiące, dlaczego opisu nie ma.
 *
 * Brak opisu jest pokazany jako brak, a nie jako puste miejsce — inaczej wyglądałoby to na usterkę aplikacji
 * zamiast na granicę tego, co ona wie.
 */
@Composable
fun DtcDescription(state: AppState, code: String, obd: Boolean) {
    val r = state.resolveDtc(code)
    val text = r.description
    if (text != null) {
        Text(text, style = MaterialTheme.typography.bodyMedium)
        // Skąd ten opis — jedna linijka drobnym drukiem. Bez niej opis z zakresu producenta wyglądałby tak samo
        // wiarygodnie jak opis z normy, a nie jest.
        Text(dtcSourceLabel(r.source), style = TechStyle)
        if (r.needsCaveat) {
            Text(
                DtcResolver.FOREIGN_CAVEAT,
                style = MaterialTheme.typography.bodySmall,
                color = WarnAmber,
            )
        }
    } else {
        Text(
            if (obd) DtcText.missingReason(code) else "Opisu tego kodu aplikacja nie zawiera — wczytaj własną listę.",
            style = MaterialTheme.typography.bodySmall,
            color = Muted,
        )
    }
}

/** Nazwa źródła opisu, do pokazania pod nim. */
fun dtcSourceLabel(source: DtcResolver.Source?): String = when (source) {
    DtcResolver.Source.UserFile -> "opis z Twojego pliku"
    DtcResolver.Source.Builtin -> "opis z normy, wpisany w aplikację"
    DtcResolver.Source.StandardTable -> "opis z dołączonej bazy (zakres znormalizowany)"
    DtcResolver.Source.ForeignTable -> "opis ze zbiorczej tablicy kodów producenta"
    null -> ""
}
