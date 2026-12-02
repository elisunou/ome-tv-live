package com.omestrem.livetv

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.common.VideoSize
import com.omestrem.livetv.data.Catalog
import com.omestrem.livetv.data.Epg
import com.omestrem.livetv.data.Jurnal
import com.omestrem.livetv.data.RdsliveVid
import com.omestrem.livetv.data.Setari
import com.omestrem.livetv.data.XmltvEpg
import com.omestrem.livetv.player.ExoLiveTvPlayer
import com.omestrem.livetv.providers.Rezolvator
import com.omestrem.livetv.ui.PanouControale
import com.omestrem.livetv.ui.eAtingere
import com.omestrem.livetv.ui.etichetePentruSurse
import com.omestrem.livetv.ui.Culori
import com.omestrem.livetv.ui.PanouLateral
import com.omestrem.livetv.ui.numeFurnizor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Ecranul de redare, cu banda de informatie si panoul lateral de surse.
 *
 * Taste: OK arata banda, DREAPTA deschide panoul lateral, SUS/JOS schimba
 * sursa, INAPOI inchide panoul sau iese. Banda se stinge singura dupa 6 s.
 */
class Redare : ComponentActivity() {

    companion object {
        const val EXTRA_NUME = "nume"
        const val EXTRA_LOGO = "logo"
        /** Sursele, ca "furnizor|pagina" separate prin linie noua. */
        const val EXTRA_SURSE = "surse"
        /** Categoria si postul curent: din ele refacem lista pentru CH+/CH-. */
        const val EXTRA_CATEGORIE = "categorie"
        const val EXTRA_ID = "id"

        fun surseCaText(post: Catalog.Post): String =
            post.surse.joinToString("\n") { it.furnizor + "|" + it.pagina }

        fun surseDinText(text: String): List<Catalog.Sursa> =
            text.split("\n").mapNotNull { linie ->
                val f = linie.substringBefore("|"); val p = linie.substringAfter("|", "")
                if (f.isEmpty() || p.isEmpty()) null else Catalog.Sursa(f, "$f:?", p)
            }
    }

    /** Starea tastelor o tine activitatea: Compose n-o primeste direct pe TV. */
    private var peTasta: (Int) -> Boolean = { false }

    override fun onKeyDown(cod: Int, ev: KeyEvent?): Boolean =
        peTasta(cod) || super.onKeyDown(cod, ev)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        peTotEcranul()
        // Cat timp redam, ecranul NU trebuie sa se stinga. Fara steagul asta
        // sistemul vede ca nu se apasa nicio tasta si intra in repaus — exact
        // „imi opreste televizorul dupa un timp", raportat de un tester.
        // Se ridica singur cand activitatea se inchide.
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Pe telefon redarea sta in landscape: un flux de televiziune e 16:9,
        // iar in portret imaginea iese o dunga pe mijlocul ecranului. Grila
        // ramane libera sa se roteasca (cu cartele patrate in portret) —
        // blocam doar ecranul de redare. Pe televizor si box nu atingem nimic:
        // acolo orientarea e fixa si o cerere de rotire n-ar avea sens.
        if (eAtingere(this)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        val categorie = intent.getStringExtra(EXTRA_CATEGORIE).orEmpty()
        val idPornire = intent.getStringExtra(EXTRA_ID).orEmpty()

        setContent {
            // Lista canalelor din aceeasi categorie, ca sa se poata trece la
            // urmatorul fara intoarcere in grila. Catalogul e deja in memorie.
            val lista = remember(categorie) {
                val toate = Catalog.incarca(this@Redare)
                Catalog.filtreaza(toate, categorie, "").ifEmpty { toate }
            }
            // Canalul si sursa stau INTR-O SINGURA stare. Ca doua stari
            // separate, schimbarea canalului declansa efectul de doua ori —
            // o data pentru canal, o data pentru sursa recalculata — deci se
            // creau doua instante de player si se rezolva de doua ori. Pe un
            // canal adormit asta inseamna doua asteptari de cate 20 s.
            // Sursele unui post in ordinea din Setari, fara furnizorii opriti.
            // ATENTIE: indicele de sursa se refera la ACEASTA lista, nu la
            // `post.surse` — altfel „prima sursa buna" se calcula pe o lista
            // si se citea din alta.
            fun surseleLui(p: Catalog.Post?): List<Catalog.Sursa> =
                Setari.ordoneaza(this@Redare, p?.surse.orEmpty())

            fun primaSursaBuna(p: Catalog.Post?): Int =
                surseleLui(p).indexOfFirst { Rezolvator.stieSaRezolve(it.furnizor) }
                    .takeIf { it >= 0 } ?: 0

            var alegere by remember {
                val i = lista.indexOfFirst { it.id == idPornire }.coerceAtLeast(0)
                mutableStateOf(i to primaSursaBuna(lista.getOrNull(i)))
            }
            val indexCanal = alegere.first
            val indexSursa = alegere.second
            val post = lista.getOrNull(indexCanal)
            val nume = post?.nume.orEmpty()
            val logo = post?.logo.orEmpty()
            // Sursele in ordinea aleasa in Setari, fara furnizorii opriti:
            // prima din lista e cea care porneste, deci prioritizarea se simte
            // chiar la deschiderea canalului.
            // Redarea e o activitate separata, pornita la fiecare canal, deci
            // setarile se citesc oricum la intrare.
            val surse = remember(post) { surseleLui(post) }

            /** Trece pe alt canal, cu prima lui sursa utilizabila. */
            fun mergiLaCanal(nou: Int) {
                val n = ((nou % lista.size) + lista.size) % lista.size
                alegere = n to primaSursaBuna(lista.getOrNull(n))
            }
            var mesaj by remember { mutableStateOf("caut sursa…") }
            var redaCeva by remember { mutableStateOf(false) }
            var bandaVizibila by remember { mutableStateOf(true) }
            var panouDeschis by remember { mutableStateOf(false) }
            // A cata incercare pe sursa curenta. Prima cadere se trateaza
            // RELUAND aceeasi sursa: la rds/antena adresa are jeton cu termen,
            // iar cand expira fluxul se opreste fara eroare — un „ecran negru
            // dupa un timp", raportat de un tester. O rezolvare noua aduce
            // jeton proaspat, deci nu are rost sa schimbam furnizorul.
            var incercare by remember { mutableIntStateOf(0) }
            // Fila ceruta de butoanele colorate: rosu = Surse, verde = Program.
            var filaPanou by remember { mutableIntStateOf(0) }
            var epg by remember { mutableStateOf<Epg.AcumUrmeaza?>(null) }
            var player by remember { mutableStateOf<ExoLiveTvPlayer?>(null) }
            // Suprafata se creeaza O SINGURA DATA si NU e stare: pusa prin
            // `mutableStateOf` din `AndroidView.factory`, se schimba la
            // recompunere si, fiind cheie a efectului de mai jos, pornea un
            // ciclu de close/create la fiecare ~2 s (vazut pe Cube).
            val suprafata = remember {
                SurfaceView(this@Redare).apply {
                    // NU focusabila: la schimbarea scalei se reaseaza, iar pe
                    // televizor lua focusul de pe butoanele barei (semnalat de
                    // user: „focusul dispare dupa fiecare apasare").
                    isFocusable = false
                    isFocusableInTouchMode = false
                }
            }
            // Proportia imaginii, ca sa putem alege intre Potrivit/Umple/Zoom.
            // SurfaceView-ul intins pe tot ecranul deformeaza mereu imaginea —
            // adica fara asta setarea „Dimensiunea imaginii" nu facea nimic.
            var propVideo by remember { mutableFloatStateOf(0f) }
            // Stare, nu valoare citita o data: butonul din bara o schimba in
            // timpul redarii, si trebuie sa se vada pe loc.
            var feluImagine by remember { mutableStateOf(Setari.imagine(this@Redare)) }

            // Programul: independent de redare. La listele proprii ghidul
            // XMLTV se aduce in fundal, deci cererea poate raspunde „inca
            // nimic"; `epgGata` creste cand ghidul e gata si o repetam atunci,
            // ca programul sa apara pe masura ce se face, fara sa fi blocat
            // afisarea posturilor.
            val epgGata by XmltvEpg.gata.collectAsState()
            LaunchedEffect(indexCanal, epgGata) {
                val p = post ?: return@LaunchedEffect
                val nou = withContext(Dispatchers.IO) { Epg.pentru(p) }
                // Pastram ce aveam daca noua cerere n-a adus nimic: altfel
                // programul deja afisat ar clipi la fiecare ghid care termina.
                if (nou != null || epg == null) epg = nou
            }
            LaunchedEffect(indexCanal) { epg = null }

            // Banda se stinge singura, dar NUMAI dupa ce se vede imagine: cat
            // timp fluxul inca porneste, textul e singurul semn ca se intampla
            // ceva. Masurat pe Cube: la schimbarea rapida a canalelor, cu 6 s
            // ficse numele disparea inainte sa apuci sa-l citesti.
            // `ultimaActiune` creste la fiecare apasare in bara, ca numaratoarea
            // sa se ia de la capat. Fara ea, bara se stingea la 6 s de la
            // APARITIE chiar daca tocmai apasasei un buton — si odata cu ea
            // pleca si focusul (semnalat de user).
            var ultimaActiune by remember { mutableIntStateOf(0) }
            LaunchedEffect(bandaVizibila, panouDeschis, redaCeva, indexCanal, ultimaActiune) {
                if (bandaVizibila && !panouDeschis && redaCeva) {
                    delay(6000); bandaVizibila = false
                }
            }
            // La schimbarea canalului banda reapare, chiar daca se stinsese.
            LaunchedEffect(indexCanal) { bandaVizibila = true; incercare = 0 }

            // Pornirea fluxului: la prima intrare, la schimbarea sursei SI la
            // schimbarea canalului. `indexCanal` e obligatoriu in chei — fara
            // el, trecerea pe alt post reface `indexSursa` dar valoarea iese de
            // obicei tot 0, deci cheia nu se schimba si playerul ramanea pe
            // canalul vechi: se schimba doar textul din banda (vazut pe Cube).
            /**
             * Trece la sursa urmatoare cand cea curenta nu merge.
             *
             * Pana acum, daca prima sursa cadea (ex. DigiSport 1 pe tvzone),
             * ramaneai cu un mesaj si atat, desi postul avea alte surse bune.
             * Se opreste la capatul listei, deci nu se invarte la nesfarsit.
             */
            fun treciLaUrmatoareaSursa(motiv: String) {
                val urm = indexSursa + 1
                if (urm < surse.size) {
                    // Trecerea e TACUTA: utilizatorul n-are ce face cu
                    // „tvzone a cazut, incerc rds" — el vrea imaginea. Vede un
                    // singur „se încarcă…" cat tine toata cautarea, iar ce
                    // anume a cazut ramane in jurnal, pentru raport.
                    mesaj = "se caută fluxul…"
                    alegere = indexCanal to urm
                } else {
                    // La capat insa spunem adevarul: nu mai avem ce incerca.
                    mesaj = motiv.ifEmpty { "nicio sursă nu a pornit" }
                }
            }

            // Sesiunea media anunta sistemul ca redam, ca sa nu porneasca
            // screensaverul peste imagine (raportat de un tester, fara sa spuna
            // pe ce aparat). Steagul de ecran aprins e deja pus si CHIAR tine
            // (verificat pe telefon: SCREEN_BRIGHT_WAKE_LOCK e al nostru), dar
            // el opreste doar stingerea afisajului; screensaverele de pe
            // televizoare si boxuri au cronometru propriu de inactivitate si se
            // uita la sesiunea media, nu la steag.
            var sesiune by remember { mutableStateOf<MediaSession?>(null) }

            LaunchedEffect(alegere, incercare) {
                // Sesiunea se elibereaza INAINTE de player: doua sesiuni cu
                // acelasi id in acelasi timp arunca IllegalStateException.
                sesiune?.let { runCatching { it.release() } }; sesiune = null
                player?.close(); player = null; redaCeva = false
                val s = surse.getOrNull(indexSursa) ?: run {
                    // Posturile se vad in grila chiar daca furnizorii lor sunt
                    // opriti, deci se poate intra pe unul care n-a ramas cu
                    // nicio sursa. Spunem de ce, in loc sa stam la „caut
                    // sursa…" la nesfarsit.
                    mesaj = "toți furnizorii acestui post sunt opriți în Setări"
                    return@LaunchedEffect
                }
                // Asocierea rdslive dureaza ~20 s si porneste odata cu
                // aplicatia. Pana acum, un canal deschis in fereastra aceea era
                // REFUZAT sec („aparatul nu e inca asociat"), desi nu era nimic
                // stricat — doar nu apucase sa termine. Pe televizor nu se
                // vedea, fiindca navigarea cu telecomanda dura oricum atat; pe
                // telefon ajungi la un canal intr-o secunda, cu degetul.
                if (s.furnizor in setOf("rds", "antena") && RdsliveVid.cached() == null) {
                    mesaj = "se asociază aparatul…"
                    withContext(Dispatchers.IO) {
                        runCatching { RdsliveVid.ensure(this@Redare) }
                    }
                }
                // NU numim furnizorul aici: pe DigiSport 1 scria „tvzone ·
                // caut fluxul" desi tvzone tocmai cazuse si redarea venea de
                // la altul (semnalat de user). Numele sursei se vede in banda,
                // jos, unde e adevarat — dupa ce stim de la cine redam.
                mesaj = "se caută fluxul…"
                val flux = try {
                    withContext(Dispatchers.IO) { Rezolvator.rezolva(listOf(s)) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    // Anularea NU e un esec al sursei: se intampla cand pleci
                    // de pe canal sau schimbi sursa in timp ce cautam. Pana
                    // acum o scriam in raport ca eroare de redare („The
                    // coroutine scope left the composition", vazut intr-un
                    // raport de pe Sony BRAVIA, unde de fapt totul mergea) si,
                    // mai rau, pornea o trecere inutila la alta sursa.
                    throw e
                } catch (e: Exception) {
                    Jurnal.eroare(post?.nume.orEmpty(), s.furnizor, e.message.orEmpty())
                    treciLaUrmatoareaSursa(e.message.orEmpty())
                    return@LaunchedEffect
                }
                mesaj = "se caută fluxul…"
                val p = ExoLiveTvPlayer(this@Redare, flux.url, flux.antete, true,
                    hlsExplicit = flux.hls) {
                    Jurnal.eroare(post?.nume.orEmpty(), s.furnizor, "fluxul s-a oprit")
                    if (incercare == 0) {
                        mesaj = "se caută fluxul…"
                        incercare = 1          // reia ACEEASI sursa, cu jeton nou
                    } else {
                        treciLaUrmatoareaSursa("fluxul s-a oprit")
                    }
                }
                p.player.setVideoSurfaceView(suprafata)
                p.player.addListener(object : Player.Listener {
                    override fun onVideoSizeChanged(size: VideoSize) {
                        redaCeva = true
                        if (size.width > 0 && size.height > 0) {
                            // `pixelWidthHeightRatio` conteaza la fluxurile cu
                            // pixeli nepatrati (SD anamorfic), des la Live TV.
                            val r = if (size.pixelWidthHeightRatio > 0f)
                                size.pixelWidthHeightRatio else 1f
                            propVideo = size.width * r / size.height
                        }
                    }
                    override fun onPlayerError(e: PlaybackException) {
                        redaCeva = false
                        Jurnal.eroare(post?.nume.orEmpty(), s.furnizor, e.errorCodeName)
                        // Si aici, nu doar la rezolvare: o sursa poate rezolva
                        // bine si sa cada abia la redare.
                        if (incercare == 0) {
                            mesaj = "se caută fluxul…"
                            incercare = 1
                        } else {
                            treciLaUrmatoareaSursa("eroare: ${e.errorCodeName}")
                        }
                    }
                })
                player = p
                sesiune = runCatching {
                    MediaSession.Builder(this@Redare, p.player)
                        .setId("ome-livetv")
                        .build()
                }.getOrNull()
            }

            DisposableEffect(Unit) {
                onDispose {
                    sesiune?.let { runCatching { it.release() } }
                    player?.close()
                }
            }

            peTasta = fun(cod: Int): Boolean {
                // Inapoi NU aprinde banda: o stinge. Pe Fire Cube, cu banda
                // ridicata singura la intrarea pe canal, Inapoi te scotea din
                // canal si trebuia sa astepti cele 6 secunde ca sa dispara
                // (semnalat de tester). Acum Inapoi inchide pe rand ce e
                // deschis — panoul, apoi banda — si doar la final iese.
                if (cod == KeyEvent.KEYCODE_BACK) {
                    return when {
                        panouDeschis -> { panouDeschis = false; true }
                        bandaVizibila -> { bandaVizibila = false; true }
                        else -> false
                    }
                }
                bandaVizibila = true
                return when (cod) {
                    KeyEvent.KEYCODE_DPAD_RIGHT -> { panouDeschis = true; true }
                    // Telecomenzile cu patru butoane colorate: scurtaturi spre
                    // cele doua lucruri pe care le vrei in fullscreen.
                    KeyEvent.KEYCODE_PROG_RED -> {
                        filaPanou = 0; panouDeschis = true; true
                    }
                    KeyEvent.KEYCODE_PROG_GREEN -> {
                        filaPanou = 1; panouDeschis = true; true
                    }
                    // Sus/Jos si CH+/CH- schimba CANALUL, nu sursa: asta
                    // asteapta oricine de la o telecomanda. Sursele se aleg din
                    // panoul lateral. Cu panoul deschis, tastele raman ale lui.
                    // ATENTIE la sens: pe telecomanda CH+ merge INAINTE in
                    // lista, iar sageata SUS merge inapoi, ca intr-o lista.
                    // Erau tratate impreuna, deci CH+ ducea la postul anterior
                    // (gasit de user).
                    KeyEvent.KEYCODE_DPAD_UP ->
                        if (panouDeschis) false else {
                            if (lista.size > 1) mergiLaCanal(indexCanal - 1)
                            true
                        }
                    KeyEvent.KEYCODE_DPAD_DOWN ->
                        if (panouDeschis) false else {
                            if (lista.size > 1) mergiLaCanal(indexCanal + 1)
                            true
                        }
                    KeyEvent.KEYCODE_CHANNEL_UP -> {
                        if (lista.size > 1) mergiLaCanal(indexCanal + 1)
                        true
                    }
                    KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        if (lista.size > 1) mergiLaCanal(indexCanal - 1)
                        true
                    }
                    else -> false
                }
            }

            Box(Modifier.fillMaxSize().background(Color.Black)) {
                // Suprafata ramane intinsa pe tot ecranul; o scalam ca sa iasa
                // proportia ceruta. Mai ieftin decat sa-i schimbam marimea, si
                // nu atinge ciclul de viata al suprafetei (care, recreata,
                // oprea redarea).
                var latEcran by remember { mutableIntStateOf(0) }
                var inaltEcran by remember { mutableIntStateOf(0) }
                val (sx, sy) = scalePentru(feluImagine, propVideo, latEcran, inaltEcran)
                val atingere = remember { eAtingere(this@Redare) }
                AndroidView(
                    factory = { suprafata },
                    modifier = Modifier
                        .fillMaxSize()
                        // Pe telefon NIMIC nu raspundea la deget odata intrat
                        // pe un canal: fara bara, fara surse, fara program,
                        // fara schimbare de canal — doar Inapoi. Atingerea pe
                        // imagine arata/ascunde bara, de unde se ajunge la
                        // rest. Pe televizor n-o punem: acolo tastele fac tot,
                        // si un `clickable` ar fura focusul.
                        .then(
                            if (!atingere) Modifier else Modifier
                                .clickable(
                                    indication = null,
                                    interactionSource = remember { MutableInteractionSource() },
                                ) { bandaVizibila = !bandaVizibila }
                                // Glisare in sus/jos = canalul urmator/anterior,
                                // gestul firesc pe telefon. Mai bun decat doua
                                // butoane in bara: nu incarca bara si merge
                                // fara sa fi deschis-o.
                                .pointerInput(lista.size, indexCanal) {
                                    if (lista.size <= 1) return@pointerInput
                                    var adunat = 0f
                                    detectVerticalDragGestures(
                                        onDragEnd = {
                                            // Pragul: sub el e tremur de deget,
                                            // nu intentie.
                                            val prag = 80.dp.toPx()
                                            if (adunat <= -prag) mergiLaCanal(indexCanal + 1)
                                            else if (adunat >= prag) mergiLaCanal(indexCanal - 1)
                                            adunat = 0f
                                        },
                                    ) { _, dy -> adunat += dy }
                                }
                        )
                        .onSizeChanged { latEcran = it.width; inaltEcran = it.height }
                        .graphicsLayer { scaleX = sx; scaleY = sy },
                )
                if (!redaCeva) {
                    Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(nume, color = Culori.Text, fontSize = 24.sp)
                        Text(mesaj, color = Culori.TextSters, fontSize = 16.sp,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
                if (bandaVizibila) {
                    Box(Modifier.align(Alignment.BottomStart)) {
                        PanouControale(
                            nume = nume, logo = logo,
                            sursa = etichetePentruSurse(surse).getOrNull(indexSursa).orEmpty(),
                            imagine = feluImagine.eticheta,
                            cereFocusImagine = ultimaActiune,
                            peImagine = {
                                val v = Setari.Imagine.entries
                                feluImagine = v[(feluImagine.ordinal + 1) % v.size]
                                // Se si tine minte: data viitoare porneste asa.
                                Setari.setImagine(this@Redare, feluImagine)
                                bandaVizibila = true
                                ultimaActiune++
                            },
                            epg = epg,
                            peSurse = { panouDeschis = true },
                        )
                    }
                }
                if (panouDeschis) {
                    PanouLateral(surse, indexSursa, epg, filaInitiala = filaPanou,
                        peSursa = { alegere = indexCanal to it; panouDeschis = false },
                        peInchide = { panouDeschis = false })
                }
            }
        }
    }

    /**
     * Ascunde barele de sistem cat tine redarea.
     *
     * Pe telefon, ceasul, semnalul, bateria si bara de gesturi se vedeau PESTE
     * imagine (raportat de user, cu poza). Pe televizor nu exista, de aceea nu
     * s-a vazut la noi. Nu le luam utilizatorului: raman disponibile la
     * glisare de la margine, doar nu mai stau peste film.
     */
    private fun peTotEcranul() {
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat
                .BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    /** La revenirea din fundal barele reapar singure, deci le ascundem iar. */
    override fun onWindowFocusChanged(areFocus: Boolean) {
        super.onWindowFocusChanged(areFocus)
        if (areFocus) peTotEcranul()
    }

}

/**
 * Cat sa scalam suprafata (intinsa pe tot ecranul) ca sa iasa felul cerut.
 *
 * - Potrivit: toata imaginea se vede, cu bare unde e nevoie
 * - Umple: intinsa pe ecran, cu deformare (suprafata e deja asa)
 * - Zoom: marita pana acopera ecranul, fara deformare, cu taiere
 *
 * Fara proportia imaginii sau fara marimea ecranului nu scalam nimic: mai
 * bine imaginea intinsa decat una sarita la primul cadru.
 */
private fun scalePentru(
    fel: Setari.Imagine,
    propVideo: Float,
    latEcran: Int,
    inaltEcran: Int,
): Pair<Float, Float> {
    if (fel == Setari.Imagine.UMPLE) return 1f to 1f
    if (propVideo <= 0f || latEcran <= 0 || inaltEcran <= 0) return 1f to 1f
    val propEcran = latEcran.toFloat() / inaltEcran
    val maiLataDecatEcranul = propVideo >= propEcran
    return when (fel) {
        Setari.Imagine.POTRIVIT ->
            if (maiLataDecatEcranul) 1f to propEcran / propVideo
            else propVideo / propEcran to 1f
        Setari.Imagine.ZOOM -> {
            // Taierea de proportie, cand e cazul...
            val (x, y) =
                if (maiLataDecatEcranul) propVideo / propEcran to 1f
                else 1f to propEcran / propVideo
            // ...dar pe 16:9 intr-un ecran 16:9 iese 1,0 si butonul pare mort
            // (semnalat de user). Zoom inseamna „mareste si taie", deci
            // marim oricum: taie barele emisiunilor cu chenar.
            val minim = 1.12f
            maxOf(x, minim) to maxOf(y, minim)
        }
        Setari.Imagine.UMPLE -> 1f to 1f
    }
}
