package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.omestrem.livetv.data.Catalog
import com.omestrem.livetv.data.Epg
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Banda de informatie de peste player, in stilul barei din Samus.
 *
 * NU e focusabila si se stinge singura: la televizor te intereseaza ce post si
 * ce ruleaza, nu butoanele. Programul vine din [Epg]; cand lipseste, se arata
 * doar numele postului, nu un loc gol.
 */
/**
 * Panoul de controale de peste player: informatia in stanga, butoanele in
 * dreapta, pe un fundal semitransparent.
 *
 * Informatia (sigla, nume, ce ruleaza acum cu bara de progres, ce urmeaza,
 * ceas) nu e focusabila — la televizor te intereseaza ce post si ce ruleaza.
 * Focusabil e doar butonul „Surse", care deschide panoul lateral.
 */
@Composable
fun PanouControale(
    nume: String,
    logo: String,
    sursa: String,
    epg: Epg.AcumUrmeaza?,
    peSurse: () -> Unit,
    /** Eticheta felului de imagine (Potrivit / Umple / Zoom) si comutarea lui. */
    imagine: String = "",
    peImagine: () -> Unit = {},
    /** Creste la fiecare apasare pe butonul de imagine: ii redam focusul. */
    cereFocusImagine: Int = 0,
) {
    val cerereImagine = remember { FocusRequester() }
    LaunchedEffect(cereFocusImagine) {
        if (cereFocusImagine > 0) runCatching { cerereImagine.requestFocus() }
    }
    Row(
        Modifier.fillMaxWidth()
            .background(Color(0xCC0B1437))
            .padding(horizontal = 32.dp, vertical = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (logo.isNotEmpty()) {
            AsyncImage(logo, nume, Modifier.size(64.dp).padding(end = 16.dp),
                contentScale = ContentScale.Fit)
        }
        Column(Modifier.weight(1f)) {
            Text(nume, color = Culori.Text, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            val acum = epg?.acum
            if (acum != null) {
                Text("${ora(acum.start)}–${ora(acum.stop)} · ${acum.titlu}",
                    color = Culori.TextSters, fontSize = 16.sp,
                    modifier = Modifier.padding(top = 4.dp))
                val f = epg.fractie
                if (f != null) {
                    // Latime fixa, nu procent din rand: pe un ecran de 1080p
                    // „60% din latime" insemna o bara de peste un metru.
                    Box(Modifier.padding(top = 6.dp).width(260.dp)
                        .height(4.dp).clip(RoundedCornerShape(2.dp))
                        .background(Color(0x40FFFFFF))) {
                        Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Culori.Progres))
                    }
                }
                epg.urmeaza?.let {
                    Text("URMEAZĂ ${ora(it.start)}: ${it.titlu}",
                        color = Culori.TextSters, fontSize = 13.sp,
                        modifier = Modifier.padding(top = 6.dp))
                }
            } else {
                Text("Program indisponibil", color = Culori.TextSters, fontSize = 15.sp,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(ceas(), color = Culori.Text, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text(
                if (imagine.isEmpty()) sursa else "$sursa · $imagine",
                color = Culori.TextSters, fontSize = 14.sp,
                modifier = Modifier.padding(bottom = 10.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // Dimensiunea imaginii se schimba DIN PLAYER: in Setari trebuia
                // sa iesi din redare, sa alegi, si sa te intorci ca sa vezi
                // daca e bine (semnalat de user).
                if (imagine.isNotEmpty()) {
                    ButonRotund(
                        Icons.Filled.AspectRatio, "Imagine: $imagine", peImagine,
                        modifier = Modifier.focusRequester(cerereImagine),
                    )
                }
                ButonRotund(Icons.Filled.Dns, "Surse", peSurse)
            }
        }
    }
}

/**
 * Buton rotund cu pictograma, ca in bara din Samus.
 *
 * Acolo s-a renuntat la cartonase cu text din trei motive platite in buguri:
 * textul se trunchia in ferestre inguste, un singur buton se intindea pe toata
 * banda, iar un chenar de 2 dp nu se vedea ca focus. Pictograma rotunda care
 * creste la focus rezolva toate trei.
 */
@Composable
private fun ButonRotund(
    pictograma: androidx.compose.ui.graphics.vector.ImageVector,
    descriere: String,
    peClic: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focus by remember { mutableStateOf(false) }
    Box(
        modifier.size(if (focus) 54.dp else 48.dp)
            .clip(CircleShape)
            .background(if (focus) Culori.PanouFocus else Color(0x1AFFFFFF))
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) {
        Icon(pictograma, contentDescription = descriere,
            tint = if (focus) Culori.Fundal else Culori.Text,
            modifier = Modifier.size(24.dp))
    }
}

/**
 * Panoul lateral dreapta: sursele postului si programul lui.
 *
 * Doua reguli invatate de pe televizor:
 *  - **sursa activa si cea focusata nu pot arata la fel.** Focusul e fundal
 *    plin deschis; sursa care ruleaza acum e marcata cu o bara subtire in
 *    stanga si o bifa. Altfel nu stii unde esti.
 *  - **programul nu e focusabil.** E text de citit, nu butoane: randuri de
 *    cartonase focusabile faceau panoul lat si zgomotos degeaba.
 */
@Composable
fun PanouLateral(
    surse: List<Catalog.Sursa>,
    sursaActiva: Int,
    epg: Epg.AcumUrmeaza?,
    peSursa: (Int) -> Unit,
    peInchide: () -> Unit,
    /**
     * Fila pe care se deschide panoul: 0 Surse, 1 Program. Butoanele colorate
     * ale telecomenzii intra direct pe cea potrivita, deci valoarea se schimba
     * intre doua deschideri — de aceea e cheie pentru starea filei.
     */
    filaInitiala: Int = 0,
) {
    var fila by remember(filaInitiala) { mutableStateOf(filaInitiala) }
    val areProgram = epg?.acum != null || epg?.program?.isNotEmpty() == true

    Row(Modifier.fillMaxSize()) {
        Spacer(Modifier.weight(1f).fillMaxHeight().clickable(onClick = peInchide))
        Column(
            Modifier.width(300.dp).fillMaxHeight()
                .background(Color(0xF00B1437)).padding(14.dp)
        ) {
            // Capul panoului se imparte in doua, fiecare fila centrata in
            // jumatatea ei. Cand postul n-are program, Surse ia tot randul.
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Fila("Surse", fila == 0, Modifier.weight(1f)) { fila = 0 }
                if (areProgram) Fila("Program", fila == 1, Modifier.weight(1f)) { fila = 1 }
            }
            Spacer(Modifier.height(12.dp))
            if (fila == 0) {
                val etichete = etichetePentruSurse(surse)
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(surse.size) { i ->
                        RandSursa(etichete[i], i == sursaActiva) { peSursa(i) }
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    epg?.acum?.let { a -> item { RandProgram(a, true) } }
                    items(epg?.program.orEmpty()) { e -> RandProgram(e, false) }
                }
            }
        }
    }
}

/** Fila din capul panoului. Mica: e un comutator, nu un buton principal. */
@Composable
private fun Fila(
    eticheta: String,
    activa: Boolean,
    modifier: Modifier = Modifier,
    peClic: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Box(
        // Singurul lucru care lumineaza e FOCUSUL. Fila activa se vede din
        // text, nu din fundal: inainte foloseam Accent pentru activa si
        // PanouFocus pentru focus, doua mov-uri deschise aproape identice,
        // asa ca ambele file pareau aprinse deodata.
        modifier.clip(RoundedCornerShape(8.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .onFocusChanged { focus = it.isFocused }.focusable()
            .clickable(onClick = peClic)
            .padding(vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(eticheta,
            color = when {
                focus -> Culori.Fundal
                activa -> Culori.PanouFocus
                else -> Culori.TextSters
            },
            fontSize = 14.sp,
            fontWeight = if (activa) FontWeight.Bold else FontWeight.Normal)
    }
}

/**
 * O sursa. Doua stari, doua marcaje si atat:
 *  - **focus** = fundal plin deschis;
 *  - **sursa care ruleaza** = bifa in dreapta.
 * Aveam si o bara rosie in stanga, deci trei marcaje pe acelasi rand.
 */
@Composable
private fun RandSursa(eticheta: String, activa: Boolean, peClic: () -> Unit) {
    var focus by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().height(40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (focus) Culori.PanouFocus else Color.Transparent)
            .onFocusChanged { focus = it.isFocused }.focusable()
            .clickable(onClick = peClic),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Bifa sta LANGA nume, nu in marginea din dreapta: pe un panou de
        // 300 dp ajungea atat de departe incat nu se mai lega de rand.
        Text(if (activa) "✓" else "",
            color = if (focus) Culori.Fundal else Culori.Progres,
            fontSize = 14.sp,
            modifier = Modifier.padding(start = 12.dp).width(20.dp))
        Text(eticheta,
            color = if (focus) Culori.Fundal else Culori.Text,
            fontSize = 14.sp,
            fontWeight = if (activa) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f))
    }
}

/** O emisiune: doar text, fara focus si fara cartonas. */
@Composable
private fun RandProgram(e: Epg.Emisiune, acum: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        Text(ora(e.start),
            color = if (acum) Culori.Progres else Culori.TextSters,
            fontSize = 13.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.width(48.dp))
        Text(e.titlu,
            color = if (acum) Culori.Text else Culori.TextSters,
            fontSize = 13.sp,
            fontWeight = if (acum) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f))
    }
}

fun numeFurnizor(f: String): String = when (f) {
    "rds" -> "RDSLive"; "tvzone" -> "TvZone"
    "antena" -> "Antena1Live"; "iptvorg" -> "IPTV.org"; else -> f
}

/**
 * Etichetele surselor, in ordinea data. Fara adrese: la televizor un URL nu
 * spune nimic si taie randul. Cand un furnizor apare de mai multe ori pentru
 * acelasi post, sursele lui se numeroteaza ("TvZone 1", "TvZone 2"); cand
 * apare o singura data, ramane doar numele.
 */
fun etichetePentruSurse(surse: List<Catalog.Sursa>): List<String> {
    val cate = surse.groupingBy { it.furnizor }.eachCount()
    val pana = HashMap<String, Int>()
    return surse.map { s ->
        val nume = numeFurnizor(s.furnizor)
        if ((cate[s.furnizor] ?: 0) <= 1) nume
        else {
            val n = (pana[s.furnizor] ?: 0) + 1
            pana[s.furnizor] = n
            "$nume $n"
        }
    }
}

private fun ora(epocaSecunde: Long): String =
    if (epocaSecunde <= 0) "--:--"
    else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(epocaSecunde * 1000))

private fun ceas(): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
