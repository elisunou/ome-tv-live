package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.omestrem.livetv.data.ListeM3u

/**
 * Listele M3U proprii: ce e salvat, plus adaugarea uneia noi.
 *
 * Adresa se scrie in aceeasi caseta ca la cautare, deci mosteneste tiparul de
 * televizor (tastatura numai la OK, sagetile raman ale navigarii).
 */
@Composable
fun EcranListe(
    liste: List<ListeM3u.Lista>,
    stare: String,
    /** Adresa aleasa din fisierele aparatului, sau gol. */
    fisierAles: String,
    peAlegeFisier: () -> Unit,
    peAdauga: (nume: String, url: String, epg: String) -> Unit,
    peSterge: (ListeM3u.Lista) -> Unit,
) {
    var nume by remember { mutableStateOf("") }
    var adresa by remember { mutableStateOf("") }
    var epg by remember { mutableStateOf("") }

    // Cand utilizatorul alege un fisier, acela devine adresa listei.
    LaunchedEffect(fisierAles) { if (fisierAles.isNotEmpty()) adresa = fisierAles }

    Box(
        Modifier.fillMaxSize().background(Color(0xEE0B1437)),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.width(680.dp).padding(top = 40.dp)) {
            Text("Listele mele M3U", color = Culori.Text,
                fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Canalele apar în categoria „Listele mele”. Lista poate fi o adresă din " +
                "rețea sau un fișier de pe aparat.",
                color = Culori.TextSters, fontSize = 13.sp,
                modifier = Modifier.padding(top = 4.dp))

            Spacer(Modifier.height(16.dp))
            Camp("Nume") { CasetaCautare(nume, { nume = it }, Modifier.fillMaxWidth(),
                sugestie = "cum se numește lista (opțional)") }

            Spacer(Modifier.height(10.dp))
            Camp("Adresa listei") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CasetaCautare(adresa, { adresa = it }, Modifier.weight(1f),
                        sugestie = "http://… sau alege un fișier", focusAutomat = false)
                    Spacer(Modifier.width(10.dp))
                    RandApasabil("Fișier…", Modifier.width(130.dp), peClic = peAlegeFisier)
                }
            }

            Spacer(Modifier.height(10.dp))
            Camp("Adresa EPG") { CasetaCautare(epg, { epg = it }, Modifier.fillMaxWidth(),
                sugestie = "http://… XMLTV (opțional)", focusAutomat = false) }

            Spacer(Modifier.height(14.dp))
            RandApasabil("Adaugă lista", Modifier.width(180.dp)) {
                if (adresa.isNotBlank()) {
                    peAdauga(nume, adresa, epg)
                    nume = ""; adresa = ""; epg = ""
                }
            }

            if (stare.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Text(stare, color = Culori.TextSters, fontSize = 13.sp)
            }

            Spacer(Modifier.height(18.dp))
            if (liste.isEmpty()) {
                Text("Nicio listă salvată.", color = Culori.TextSters, fontSize = 14.sp)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(liste) { l ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(l.nume, color = Culori.Text, fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold)
                                Text(
                                    (if (ListeM3u.eLocala(l.url)) "fișier local" else l.url.take(60)) +
                                        (if (l.epg.isNotEmpty()) "  ·  EPG" else ""),
                                    color = Culori.TextSters, fontSize = 11.sp,
                                )
                            }
                            RandApasabil("Șterge", Modifier.width(100.dp)) { peSterge(l) }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))
            Text("Înapoi închide acest ecran.", color = Culori.TextSters, fontSize = 12.sp)
        }
    }
}

/** Eticheta deasupra unui camp, ca sa se stie ce se scrie in el. */
@Composable
private fun Camp(eticheta: String, continut: @Composable () -> Unit) {
    Column {
        Text(eticheta, color = Culori.TextSters, fontSize = 12.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp))
        continut()
    }
}

/** Buton de rand; lumineaza doar la focus, ca peste tot in aplicatie. */
@Composable
private fun RandApasabil(eticheta: String, modifier: Modifier = Modifier, peClic: () -> Unit) {
    var focus by remember { mutableStateOf(false) }
    Box(
        modifier.height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) {
        Text(eticheta, color = if (focus) Culori.Fundal else Culori.Text,
            fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}
