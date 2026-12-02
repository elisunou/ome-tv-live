package com.omestrem.livetv.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.NativeKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.Image
import coil.compose.AsyncImage
import com.omestrem.livetv.R
import com.omestrem.livetv.data.Catalog

/**
 * Ecranul principal: bara de categorii in stanga, grila de canale in dreapta.
 *
 * Reproduce aplicatia existenta, cu o singura schimbare ceruta: categoria
 * "Toate" a fost scoasa, deci pornim pe prima categorie reala.
 */
@Composable
fun EcranLiveTv(
    posturi: List<Catalog.Post>,
    favorite: Set<String>,
    /** Starea cautarii o tine activitatea, ca sa poata prinde ea tasta Inapoi. */
    cautareDeschisa: Boolean,
    peCautare: (Boolean) -> Unit,
    peListe: () -> Unit,
    peSetari: () -> Unit,
    /**
     * Creste cand butonul colorat cere Favorite. Contor, nu boolean: o a doua
     * apasare trebuie sa duca tot acolo, chiar daca eram deja pe Favorite.
     */
    cerereFavorite: Int = 0,
    peCanal: (Catalog.Post) -> Unit,
    peFavorit: (Catalog.Post) -> Unit,
) {
    var categorie by remember { mutableStateOf(Catalog.CATEGORII.first()) }
    var cautare by remember { mutableStateOf("") }
    LaunchedEffect(cerereFavorite) { if (cerereFavorite > 0) categorie = FAVORITE }
    LaunchedEffect(cautareDeschisa) { if (!cautareDeschisa) cautare = "" }

    // Cautarea merge in TOT catalogul, nu doar in categoria curenta: cand
    // cauti un post nu stii in ce categorie l-au pus.
    val afisate = remember(posturi, categorie, cautare, favorite, cautareDeschisa) {
        when {
            cautareDeschisa && cautare.isNotBlank() -> Catalog.filtreaza(posturi, "", cautare)
            cautareDeschisa -> emptyList()
            categorie == FAVORITE -> posturi.filter { it.id in favorite }
            else -> Catalog.filtreaza(posturi, categorie, "")
        }
    }

    Row(Modifier.fillMaxSize().background(Culori.Fundal)) {
        // Alegerea unei categorii inchide cautarea. Cu caseta deschisa grila
        // arata doar rezultatele cautarii, deci apasarea pe o categorie parea
        // „neluata in seama" si trebuia intai Inapoi (semnalat de user pe
        // telefon). Apasarea era luata — doar n-avea ce sa se vada.
        BaraCategorii(categorie) {
            categorie = it
            if (cautareDeschisa) peCautare(false)
        }
        Column(Modifier.weight(1f).padding(start = 24.dp, top = 20.dp, end = 24.dp)) {
            // Capul ecranului: sigla in stanga, unelte in dreapta. Titlul „TV
            // Live" si subtitlul au iesit — sigla spune acelasi lucru, iar
            // butoanele late de Liste si Cautare ocupau un sfert de ecran.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!cautareDeschisa) {
                    Image(painterResource(R.drawable.ic_launcher), "OME TV Live",
                        Modifier.height(44.dp))
                    Spacer(Modifier.weight(1f))
                }
                if (cautareDeschisa) {
                    CasetaCautare(cautare, { cautare = it }, Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ButonUnealta(Icons.Filled.Search, "Caută") {
                        peCautare(!cautareDeschisa)
                        if (cautareDeschisa) cautare = ""
                    }
                    ButonUnealta(Icons.Filled.Dns, "Liste M3U8", peClic = peListe)
                    ButonUnealta(Icons.Filled.Settings, "Setări", peClic = peSetari)
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                when {
                    cautareDeschisa && cautare.isBlank() -> "Scrie ca să cauți în toate categoriile"
                    cautareDeschisa -> "${afisate.size} rezultate pentru „$cautare”"
                    else -> "${afisate.size} canale"
                },
                color = Culori.TextSters, fontSize = 14.sp,
            )
            Spacer(Modifier.height(8.dp))
            // Coloanele dupa latime: 5 pe televizor, 3 pe telefon. Cu 5 fixe,
            // pe un ecran de ~360dp cartelele ies cat o unghie.
            val latime = LocalConfiguration.current.screenWidthDp
            LazyVerticalGrid(columns = GridCells.Fixed(
                when {
                    latime < 600 -> 3
                    latime < 840 -> 4
                    else -> 5
                }
            )) {
                items(afisate, key = { it.id }) { post ->
                    CardCanal(post, post.id in favorite,
                        peClic = { peCanal(post) }, peStea = { peFavorit(post) })
                }
            }
        }
    }
}

const val FAVORITE = "__favorite__"

@Composable
private fun BaraCategorii(selectata: String, peAlegere: (String) -> Unit) {
    LazyColumn(
        // Coloana coboara putin fata de marginea de sus, cat sa nu stea lipita
        // de ea. Aliniata cu grila (86 dp) iesea sub ecran: ultima categorie,
        // „Diverse", nu se mai vedea.
        Modifier.width(if (LocalConfiguration.current.screenWidthDp < 600) 120.dp else 176.dp)
            .fillMaxHeight()
            .padding(start = 10.dp, end = 10.dp, top = 24.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        item { RandCategorie("★ Favorite", selectata == FAVORITE) { peAlegere(FAVORITE) } }
        items(Catalog.CATEGORII) { c ->
            RandCategorie(Catalog.numeCategorie(c), selectata == c) { peAlegere(c) }
        }
    }
}

@Composable
private fun RandCategorie(eticheta: String, activa: Boolean, peClic: () -> Unit) {
    var focus by remember { mutableStateOf(false) }
    Box(
        // Lumineaza DOAR focusul. Categoria aleasa se vede din text, nu din
        // fundal: inainte amandoua foloseau PanouFocus, deci pe ecran pareau
        // doua focusuri deodata (★ Favorite si Generaliste, in acelasi timp).
        Modifier.fillMaxWidth().height(40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) {
        Text(eticheta,
            color = when {
                focus -> Culori.Fundal
                activa -> Culori.PanouFocus
                else -> Culori.Text
            },
            fontSize = 14.sp, fontWeight = if (activa) FontWeight.Bold else FontWeight.Normal)
    }
}

@Composable
private fun Buton(
    eticheta: String, modifier: Modifier = Modifier,
    conturat: Boolean = false, peClic: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Box(
        modifier.height(54.dp).clip(RoundedCornerShape(14.dp))
            .background(if (conturat) Color.Transparent else Culori.Panou)
            .border(if (conturat || focus) 2.dp else 0.dp,
                if (focus) Culori.PanouFocus else Culori.Accent, RoundedCornerShape(14.dp))
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) { Text(eticheta, color = Culori.Text, fontSize = 17.sp, fontWeight = FontWeight.Bold) }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CardCanal(
    post: Catalog.Post, eFavorit: Boolean,
    peClic: () -> Unit, peStea: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    var lungApasat by remember { mutableStateOf(false) }
    Column(Modifier.padding(6.dp)) {
        // In portret cartela e PATRATA: cu inaltime fixa iesea mai inalta
        // decat lata, cu sigla mica in mijlocul unui dreptunghi gol (vazut pe
        // telefon). In peisaj si pe televizor latimea e mare, deci inaltimea
        // fixa arata bine.
        val cfg = LocalConfiguration.current
        val portret = cfg.screenHeightDp > cfg.screenWidthDp
        Box(
            Modifier
                .fillMaxWidth()
                .then(if (portret) Modifier.aspectRatio(1f) else Modifier.height(120.dp))
                .clip(RoundedCornerShape(12.dp))
                .background(Culori.Card)
                .border(if (focus) 3.dp else 0.dp, Culori.PanouFocus, RoundedCornerShape(12.dp))
                .onFocusChanged { focus = it.isFocused }
                .focusable()
                // Apasare lunga pe OK = favorit, ca in Samus.
                //
                // NU prin `combinedClickable`: acela trateaza apasarea lunga
                // pentru ATINGERE, iar pe televizor `onLongClick` nu primeste
                // niciodata tastele telecomenzii (probat pe Cube de user).
                // Android pune singur steagul de apasare lunga pe repetarea
                // tastei, deci o citim de acolo.
                //
                // Si NU prin `onKeyEvent`: acela urca de la nodul interior, iar
                // `clickable` apuca tasta inaintea noastra si porneste canalul
                // (probat pe Cube de user). `onPreviewKeyEvent` coboara de la
                // exterior, deci o vedem primii — aceeasi capcana ca la ◀ ▶ din
                // Setari.
                .onPreviewKeyEvent { ev ->
                    val n: NativeKeyEvent = ev.nativeKeyEvent
                    if (n.keyCode != android.view.KeyEvent.KEYCODE_DPAD_CENTER &&
                        n.keyCode != android.view.KeyEvent.KEYCODE_ENTER
                    ) return@onPreviewKeyEvent false
                    when {
                        n.action == android.view.KeyEvent.ACTION_DOWN && n.isLongPress -> {
                            lungApasat = true; peStea(); true
                        }
                        // Ridicarea de dupa apasarea lunga se inghite, altfel
                        // ar porni si canalul imediat dupa ce l-am pus favorit.
                        n.action == android.view.KeyEvent.ACTION_UP && lungApasat -> {
                            lungApasat = false; true
                        }
                        else -> false
                    }
                }
                // Degetul: apasare lunga = favorit. Tasta e tratata mai sus,
                // separat, fiindca `onLongClick` nu vede telecomanda — asa ca
                // avem nevoie de AMANDOUA, nu de una in locul celeilalte.
                .combinedClickable(onClick = peClic, onLongClick = peStea)
        ) {
            // Numele apare NUMAI cand nu exista sigla. Pus dedesubt „ca sa fie
            // acoperit", razbatea prin siglele cu fundal transparent si se
            // citea dublu peste imagine.
            if (post.logo.isEmpty()) {
                Text(post.nume, color = Culori.TextSters, fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center).padding(8.dp))
            } else {
                AsyncImage(post.logo, post.nume,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
            if (eFavorit) {
                Text("★", color = Culori.Stea, fontSize = 22.sp,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp))
            }
            // Bara de progres a emisiunii curente; umpluta cand avem EPG.
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(0.35f)
                .height(3.dp).background(Culori.Progres))
        }
        // Fara lista de furnizori sub nume: incarca pagina degeaba, iar
        // sursele se vad oricum in panoul lateral din player.
        Text(post.nume, color = Culori.Text, fontSize = 14.sp,
            fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
    }
}


/** Unealta din capul ecranului: pictograma rotunda, creste la focus. */
@Composable
private fun ButonUnealta(
    pictograma: androidx.compose.ui.graphics.vector.ImageVector,
    descriere: String,
    peClic: () -> Unit,
) {
    var focus by remember { mutableStateOf(false) }
    Box(
        Modifier.size(if (focus) 48.dp else 42.dp)
            .clip(CircleShape)
            .background(if (focus) Culori.PanouFocus else Culori.Panou)
            .onFocusChanged { focus = it.isFocused }
            .focusable()
            .clickable(onClick = peClic),
        contentAlignment = Alignment.Center,
    ) {
        Icon(pictograma, descriere,
            tint = if (focus) Culori.Fundal else Culori.Text,
            modifier = Modifier.size(20.dp))
    }
}
