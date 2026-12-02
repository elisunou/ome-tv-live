package com.omestrem.livetv

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.result.contract.ActivityResultContracts
import com.omestrem.livetv.data.ListeM3u
import com.omestrem.livetv.ui.EcranListe
import com.omestrem.livetv.ui.eAtingere
import com.omestrem.livetv.ui.EcranSetari
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.lifecycleScope
import com.omestrem.livetv.data.Catalog
import com.omestrem.livetv.providers.IptvOrgCatalog
import com.omestrem.livetv.data.FavoriteStore
import com.omestrem.livetv.data.RdsliveVid
import com.omestrem.livetv.ui.DialogIesire
import com.omestrem.livetv.ui.EcranLiveTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    /**
     * Cautarea deschisa. Sta AICI, nu in ecran, fiindca tasta Inapoi se prinde
     * in activitate: `BackHandler` din Compose nu se declanseaza pe Fire TV
     * (incercat, nu primeste evenimentul), iar `onKeyDown` e tiparul care
     * merge deja in ecranul de redare.
     */
    private var cautareDeschisa by mutableStateOf(false)

    /** Garda la iesire: Inapoi din grila intreaba intai. */
    private var confirmaIesirea by mutableStateOf(false)

    /** Ecranul listelor M3U proprii. */
    private var listeDeschise by mutableStateOf(false)
    private var setariDeschise by mutableStateOf(false)
    private var cerereFavorite by mutableIntStateOf(0)
    private var liste by mutableStateOf<List<ListeM3u.Lista>>(emptyList())
    private var fisierAles by mutableStateOf("")
    private var stareListe by mutableStateOf("")

    /**
     * Alegerea unui fisier de pe aparat. Cerem si dreptul permanent de citire:
     * altfel adresa `content://` ar fi valabila doar pana la repornire, iar
     * lista salvata ar ramane fara canale.
     */
    private val alegeFisier = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        fisierAles = uri.toString()
    }

    /**
     * Inapoi se prinde AICI, in `dispatchKeyEvent`, nu in `onKeyDown`.
     *
     * Masurat pe Fire Cube: cu tastatura deschisa trebuiau TREI apasari —
     * prima o inghitea tastatura sistemului ca sa se ascunda, a doua o manca
     * BasicTextField-ul (chiar si cu `onPreviewKeyEvent` care nu consuma), si
     * abia a treia ajungea la `onKeyDown`. `dispatchKeyEvent` ruleaza inaintea
     * ierarhiei de vederi, deci campul nu mai apuca sa o manance.
     *
     * Cand tastatura e deschisa, sistemul o consuma inainte sa ajunga aici,
     * deci ordinea ramane fireasca: o apasare ascunde tastatura, urmatoarea
     * inchide cautarea.
     */
    private companion object {
        val CULORI = setOf(
            KeyEvent.KEYCODE_PROG_RED, KeyEvent.KEYCODE_PROG_GREEN,
            KeyEvent.KEYCODE_PROG_YELLOW, KeyEvent.KEYCODE_PROG_BLUE,
        )
    }

    override fun dispatchKeyEvent(ev: KeyEvent): Boolean {
        // Telecomenzile cu patru butoane colorate: scurtaturi din grila spre
        // lucrurile dupa care altfel trebuie sa navighezi pana sus in dreapta.
        // Doar din grila: cu un ecran peste, butoanele n-ar avea unde sa duca.
        if (ev.action == KeyEvent.ACTION_UP &&
            !setariDeschise && !listeDeschise && !confirmaIesirea
        ) {
            when (ev.keyCode) {
                KeyEvent.KEYCODE_PROG_RED -> { cautareDeschisa = false; cerereFavorite++; return true }
                KeyEvent.KEYCODE_PROG_GREEN -> { cautareDeschisa = !cautareDeschisa; return true }
                KeyEvent.KEYCODE_PROG_YELLOW -> { cautareDeschisa = false; listeDeschise = true; return true }
                KeyEvent.KEYCODE_PROG_BLUE -> { cautareDeschisa = false; setariDeschise = true; return true }
            }
        }
        // Apasarea in jos a aceleiasi taste nu trebuie sa ajunga mai departe,
        // altfel ecranul de dedesubt o primeste si face altceva.
        if (ev.action == KeyEvent.ACTION_DOWN && ev.keyCode in CULORI) return true

        if (ev.keyCode == KeyEvent.KEYCODE_BACK) {
            // Inapoi desface cate un strat: intai cautarea, apoi intrebarea de
            // iesire. Din grila, prima apasare NU inchide aplicatia.
            when {
                setariDeschise -> {
                    if (ev.action == KeyEvent.ACTION_UP) setariDeschise = false
                    return true
                }
                listeDeschise -> {
                    if (ev.action == KeyEvent.ACTION_UP) listeDeschise = false
                    return true
                }
                cautareDeschisa -> {
                    if (ev.action == KeyEvent.ACTION_UP) cautareDeschisa = false
                    return true
                }
                confirmaIesirea -> {
                    if (ev.action == KeyEvent.ACTION_UP) confirmaIesirea = false
                    return true
                }
                else -> {
                    if (ev.action == KeyEvent.ACTION_UP) confirmaIesirea = true
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(ev)
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        if (state == null) lifecycleScope.launch {
            val update = withContext(Dispatchers.IO) {
                try { GitHubUpdates.check(applicationContext) }
                catch (_: java.io.IOException) { null }
                catch (_: org.json.JSONException) { null }
            }
            if (update != null) GitHubUpdates.show(this@MainActivity, update)
        }

        // Pe telefon toata aplicatia sta in landscape, nu doar redarea: in
        // portret grila de posturi se ingramadeste (trei cartele pe rand si o
        // bara de categorii ingusta), iar fluxurile sunt oricum 16:9. Cerut
        // explicit de user, dupa ce a vazut portretul pe telefon.
        // Pe televizor si box nu cerem nimic: acolo orientarea e fixa.
        if (eAtingere(this)) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        // Poarta rdslive dureaza ~20 s. Se lanseaza „si se uita", NU se asteapta:
        // ecranul trebuie sa apara imediat, iar tokenul e nevoie abia la redare.
        lifecycleScope.launch { runCatching { RdsliveVid.ensure(this@MainActivity) } }

        setContent {
            var posturi by remember { mutableStateOf<List<Catalog.Post>>(emptyList()) }
            var favorite by remember { mutableStateOf(emptySet<String>()) }

            // Reincarca listele proprii, apoi catalogul. `reimprospateaza`
            // creste la fiecare schimbare de lista, ca sa se reia tot lantul.
            var reimprospateaza by remember { mutableIntStateOf(0) }
            LaunchedEffect(reimprospateaza) {
                liste = ListeM3u.toate(this@MainActivity)
                if (liste.isNotEmpty()) stareListe = "Se încarcă listele…"
                withContext(Dispatchers.IO) {
                    ListeM3u.incarca(this@MainActivity)
                    Catalog.invalideaza()
                }
                posturi = withContext(Dispatchers.IO) { Catalog.incarca(this@MainActivity) }
                favorite = FavoriteStore.toate(this@MainActivity).map { it.id }.toSet()
                stareListe = if (liste.isEmpty()) "" else
                    "${ListeM3u.canaleIncarcate().size} canale din listele tale"
            }

            // Lista iptv-org se aduce din retea, in fundal, cu cache de 6 ore.
            // Cand soseste — la prima pornire, sau dupa expirare — catalogul se
            // reface, altfel canalele ei s-ar vedea abia la urmatoarea
            // deschidere a aplicatiei.
            DisposableEffect(Unit) {
                IptvOrgCatalog.laIncarcare {
                    runOnUiThread { Catalog.invalideaza(); reimprospateaza++ }
                }
                onDispose { IptvOrgCatalog.laIncarcare(null) }
            }

            // De la Android 15 sistemul deseneaza aplicatia SUB bare, deci
            // ceasul si bateria stateau peste randul de sus (raportat de user
            // pe Android 17). Marginile de siguranta tin continutul in afara
            // lor. Pe televizor sunt zero, deci nu se schimba nimic acolo.
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            EcranLiveTv(
                posturi = posturi,
                favorite = favorite,
                cautareDeschisa = cautareDeschisa,
                peCautare = { cautareDeschisa = it },
                peListe = { listeDeschise = true },
                peSetari = { setariDeschise = true },
                cerereFavorite = cerereFavorite,
                peCanal = { post ->
                    startActivity(Intent(this@MainActivity, Redare::class.java)
                        .putExtra(Redare.EXTRA_ID, post.id)
                        .putExtra(Redare.EXTRA_CATEGORIE, post.categorie))
                },
                peFavorit = { post ->
                    FavoriteStore.comuta(this@MainActivity, FavoriteStore.Canal(
                        id = post.id, nume = post.nume, logo = post.logo,
                        furnizor = post.surse.firstOrNull()?.furnizor.orEmpty(),
                        categorie = post.categorie,
                    ))
                    favorite = FavoriteStore.toate(this@MainActivity).map { it.id }.toSet()
                },
            )

            if (setariDeschise) {
                EcranSetari(
                    canale = posturi.size,
                    versiune = runCatching {
                        packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
                    }.getOrDefault("?"),
                    // Orice setare schimbata poate schimba ce se vede: un
                    // furnizor oprit scoate canalele care-l aveau singura sursa.
                    peSchimbare = { reimprospateaza++ },
                )
            }

            if (listeDeschise) {
                EcranListe(
                    liste = liste,
                    stare = stareListe,
                    fisierAles = fisierAles,
                    peAlegeFisier = {
                        runCatching { alegeFisier.launch(arrayOf("*/*")) }
                            .onFailure { stareListe = "Nu pot deschide alegerea de fișiere." }
                    },
                    peAdauga = { nume, url, epg ->
                        ListeM3u.adauga(this@MainActivity, nume, url, epg)
                        fisierAles = ""
                        reimprospateaza++
                    },
                    peSterge = { l ->
                        ListeM3u.scoate(this@MainActivity, l.url)
                        reimprospateaza++
                    },
                )
            }

            // DUPA ecran: in Compose, ce e scris la urma se deseneaza deasupra.
            if (confirmaIesirea) {
                DialogIesire(
                    peDa = { finish() },
                    peNu = { confirmaIesirea = false },
                )
            }
            }
        }
    }
}
