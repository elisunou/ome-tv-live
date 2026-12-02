package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.zIndex
import kotlin.math.roundToInt
import com.omestrem.livetv.data.Jurnal
import com.omestrem.livetv.data.Setari

/**
 * Setarile aplicatiei.
 *
 * Un singur rand focusabil pe setare: OK il schimba, iar la furnizori
 * stanga/dreapta il mut in ordine. Nimic nu are bordura — focusul se vede
 * dintr-o culoare de fundal, ca in restul aplicatiei.
 */
@Composable
fun EcranSetari(
    /** Cate canale are catalogul acum, pentru „Despre". */
    canale: Int,
    versiune: String,
    peSchimbare: () -> Unit,
) {
    val c = LocalContext.current
    val atingere = remember { eAtingere(c) }
    // Setarile se tin in stare Compose, nu se recitesc din preferinte prin
    // `key(...)`: `key` reconstruieste subarborele si PIERDE FOCUSUL, deci
    // dupa prima schimbare telecomanda nu mai avea pe cine sa actioneze
    // (masurat pe Cube: decodarea se comuta, apoi nimic altceva nu raspundea).
    var soft by remember { mutableStateOf(Setari.decodareSoftware(c)) }
    // Dimensiunea imaginii NU mai e aici: se schimba din butonul barei de
    // player, unde vezi pe loc efectul. In Setari trebuia sa iesi din redare,
    // sa alegi si sa te intorci ca sa verifici. Setarea se pastreaza la fel
    // (Setari.imagine), doar locul de unde se schimba s-a mutat.
    var buf by remember { mutableIntStateOf(Setari.buffer(c)) }
    var ordine by remember { mutableStateOf(Setari.ordine(c)) }
    var oprite by remember { mutableStateOf(Setari.oprite(c)) }
    var stareCurat by remember { mutableStateOf("") }
    var stareJurnal by remember { mutableStateOf("") }
    // Fara asta nimic nu e focusat la deschidere si telecomanda pare moarta
    // (vazut pe Cube: ecranul se vede, dar sagetile nu misca nimic).
    val primul = remember { FocusRequester() }
    // Cate un cerere de focus pentru FIECARE furnizor, dupa nume, nu dupa
    // pozitie: cand muti unul, focusul trebuie sa plece CU el. Altfel ramane
    // pe pozitie, iar urmatorul OK opreste alt furnizor decat cel mutat
    // (vazut pe Cube: am mutat TVZone, apoi OK a oprit RDS).
    val cereri = remember { mutableMapOf<String, FocusRequester>() }
    fun cerere(f: String) = cereri.getOrPut(f) { FocusRequester() }
    // Ultimul furnizor atins. Cererea de focus se face intr-un LaunchedEffect,
    // nu pe loc si nici dintr-un `post`: amandoua se executa inainte ca
    // randurile sa fie asezate la locurile noi, deci focusul ramanea pe
    // POZITIE si urmatorul OK cadea pe alt furnizor (masurat pe Cube).
    var atins by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(ordine, oprite) {
        atins?.let { f -> runCatching { cerere(f).requestFocus() } }
    }
    LaunchedEffect(Unit) { runCatching { primul.requestFocus() } }

    Column(
        Modifier.fillMaxSize().background(Culori.Fundal).padding(40.dp, 24.dp),
    ) {
        Text("Setări", color = Culori.Text, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Titlu("Redare") }

            item {
                Rand(
                    "Decodare",
                    if (soft) "Software" else "Hardware",
                    "Software merge pe boxurile unde decodorul hardware dă imagine verde sau cade; costă procesor.",
                    modifier = Modifier.focusRequester(primul),
                ) {
                    soft = !soft
                    Setari.setDecodareSoftware(c, soft)
                    peSchimbare()
                }
            }

            item {
                Rand(
                    "Mărimea buffer-ului",
                    "$buf secunde",
                    "Mai mult taie întreruperile pe linii slabe, dar pornirea și schimbarea canalului durează mai mult.",
                ) {
                    // 2, 4, 8, 16, 30 — pasi care se simt, nu secunda cu secunda
                    val pasi = listOf(2, 4, 8, 16, 30)
                    buf = pasi.firstOrNull { it > buf } ?: pasi.first()
                    Setari.setBuffer(c, buf)
                    peSchimbare()
                }
            }

            item { Spacer(Modifier.height(10.dp)); Titlu("Furnizori") }
            item {
                Text(
                    if (atingere)
                        "Atinge un furnizor ca să-l oprești sau pornești. Ține apăsat și trage ca să-l muți în ordinea în care se încearcă."
                    else
                        "OK oprește sau pornește un furnizor. ◀ ▶ îl mută în ordinea în care se încearcă.",
                    color = Culori.TextSters, fontSize = 13.sp,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }

            item {
                // Cat tine un rand pe ecran, ca sa stim peste cate randuri a
                // fost tras. Se masoara, nu se presupune: inaltimea depinde de
                // scara fontului aparatului.
                var pas by remember { mutableIntStateOf(0) }
                var tras by remember { mutableStateOf<String?>(null) }
                var deplasare by remember { mutableFloatStateOf(0f) }
                val spatiu = with(LocalDensity.current) { 6.dp.toPx() }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ordine.forEachIndexed { i, f ->
                        RandFurnizor(
                            poz = i + 1,
                            nume = Setari.numeFurnizor(f),
                            pornit = f !in oprite,
                            seTrage = tras == f,
                            modifier = Modifier
                                .focusRequester(cerere(f))
                                .onSizeChanged { if (pas == 0) pas = it.height }
                                .zIndex(if (tras == f) 1f else 0f)
                                .offset {
                                    IntOffset(0, if (tras == f) deplasare.roundToInt() else 0)
                                }
                                .then(
                                    // Tragerea e doar pe atingere: pe
                                    // telecomanda ordinea se schimba cu ◀ ▶.
                                    if (!atingere) Modifier
                                    else Modifier.pointerInput(ordine, f) {
                                        detectDragGesturesAfterLongPress(
                                            onDragStart = { tras = f; deplasare = 0f },
                                            onDragCancel = { tras = null; deplasare = 0f },
                                            onDragEnd = {
                                                val h = (pas + spatiu).coerceAtLeast(1f)
                                                val mutat = (deplasare / h).roundToInt()
                                                tras = null; deplasare = 0f
                                                if (mutat != 0) {
                                                    val l = ordine.toMutableList()
                                                    val de = l.indexOf(f)
                                                    val la = (de + mutat)
                                                        .coerceIn(0, l.size - 1)
                                                    l.removeAt(de); l.add(la, f)
                                                    Setari.setOrdine(c, l)
                                                    ordine = Setari.ordine(c)
                                                    atins = f
                                                    peSchimbare()
                                                }
                                            },
                                        ) { _, delta -> deplasare += delta.y }
                                    }
                                ),
                            peComuta = {
                                Setari.setPornit(c, f, f in oprite)
                                oprite = Setari.oprite(c)
                                atins = f
                                peSchimbare()
                            },
                            peMuta = { d ->
                                Setari.mutaFurnizor(c, f, d)
                                ordine = Setari.ordine(c)
                                atins = f
                                peSchimbare()
                            },
                        )
                    }
                }
            }
            item { Spacer(Modifier.height(10.dp)); Titlu("Despre") }
            item {
                Rand(
                    "Golește memoria temporară",
                    stareCurat.ifEmpty { "EPG, catalog, postere" },
                    "Listele tale și favoritele NU se șterg. Folosește-l când un ghid vine stricat sau un logo rămâne greșit.",
                ) {
                    stareCurat = "S-au eliberat ${Setari.golesteCache(c)} KB"
                    peSchimbare()
                }
            }
            item {
                Rand(
                    "Trimite raportul",
                    stareJurnal.ifEmpty { "Pentru când ceva nu merge" },
                    "Scrie un fișier cu aparatul, setările și jurnalul aplicației, îl pune în Descărcări și deschide trimiterea.",
                ) {
                    val f = runCatching { Jurnal.scrie(c) }.getOrNull()
                    if (f == null) { stareJurnal = "Nu am putut scrie raportul"; return@Rand }
                    // Intai copia in Descarcari: ea exista si cand aparatul
                    // n-are cu ce deschide foaia de partajare.
                    val cale = Jurnal.inDescarcari(c, f)
                    val trimis = Jurnal.partajeaza(c, f)
                    stareJurnal = when {
                        cale != null && trimis -> "Salvat: $cale"
                        cale != null -> "Salvat: $cale"
                        trimis -> "Raport pregătit"
                        else -> "Raport scris, dar nu l-am putut trimite"
                    }
                }
            }
            item {
                Info("Versiunea", versiune)
                Info("Canale în catalog", canale.toString())
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun Titlu(text: String) = Text(
    text, color = Culori.Accent, fontSize = 15.sp, fontWeight = FontWeight.Bold,
    modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
)

/** Rand de setare: nume, valoarea curenta, si o explicatie sub ele. */
@Composable
private fun Rand(
    nume: String,
    valoare: String,
    explicatie: String,
    modifier: Modifier = Modifier,
    peOk: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable { peOk() }
            .padding(16.dp, 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                nume, modifier = Modifier.weight(1f),
                color = if (focus) Culori.Fundal else Culori.Text, fontSize = 17.sp,
            )
            Text(
                valoare,
                color = if (focus) Culori.Fundal else Culori.Accent,
                fontSize = 17.sp, fontWeight = FontWeight.Bold,
            )
        }
        Text(
            explicatie, fontSize = 12.sp,
            color = if (focus) Culori.Fundal.copy(alpha = 0.75f) else Culori.TextSters,
        )
    }
}

/** Furnizor: poziția, numele, starea; OK comută, ◀ ▶ mută. */
@Composable
private fun RandFurnizor(
    poz: Int,
    nume: String,
    pornit: Boolean,
    modifier: Modifier = Modifier,
    seTrage: Boolean = false,
    peComuta: () -> Unit,
    peMuta: (Int) -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Row(
        modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            // Cand e tras cu degetul se vede ca e „ridicat" de pe lista.
            .background(
                when {
                    focus -> Culori.PanouFocus
                    seTrage -> Culori.Card
                    else -> Culori.Panou
                }
            )
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .onPreviewKeyEventStangaDreapta(peMuta)
            .clickable { peComuta() }
            .padding(16.dp, 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$poz.", color = if (focus) Culori.Fundal else Culori.TextSters,
            fontSize = 16.sp, modifier = Modifier.width(32.dp),
        )
        Text(
            nume, modifier = Modifier.weight(1f), fontSize = 17.sp,
            color = when {
                focus -> Culori.Fundal
                pornit -> Culori.Text
                // Oprit: scris sters, ca sa se vada din priviri care nu se cheama
                else -> Culori.TextSters.copy(alpha = 0.5f)
            },
        )
        Text(
            if (pornit) "pornit" else "oprit",
            color = if (focus) Culori.Fundal else if (pornit) Culori.Accent else Culori.Progres,
            fontSize = 15.sp, fontWeight = FontWeight.Bold,
        )

    }
}

/**
 * Stanga/dreapta muta randul in ordine, dar numai cand e focusat.
 *
 * `onPreviewKeyEvent` prinde tasta INAINTE ca navigarea sa o foloseasca:
 * altfel focusul ar pleca din rand si mutarea nu s-ar vedea niciodata.
 */
private fun Modifier.onPreviewKeyEventStangaDreapta(peMuta: (Int) -> Unit): Modifier =
    this.onPreviewKeyEvent { ev ->
        if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (ev.key) {
            Key.DirectionLeft -> { peMuta(-1); true }
            Key.DirectionRight -> { peMuta(1); true }
            else -> false
        }
    }

@Composable
private fun Info(nume: String, valoare: String) = Row(
    Modifier.fillMaxWidth().padding(16.dp, 6.dp),
) {
    Text(nume, Modifier.weight(1f), color = Culori.TextSters, fontSize = 15.sp)
    Text(valoare, color = Culori.Text, fontSize = 15.sp)
}
