package com.omestrem.livetv

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.omestrem.livetv.providers.AntenaLive
import com.omestrem.livetv.providers.IptvOrgCatalog
import com.omestrem.livetv.providers.RdsLiveCatalog
import com.omestrem.livetv.providers.TvZoneResolver
import com.omestrem.livetv.data.RdsliveVid
import com.omestrem.livetv.providers.Rezolvator
import com.omestrem.livetv.data.Catalog
import com.omestrem.livetv.data.Epg
import com.omestrem.livetv.data.Jurnal
import com.omestrem.livetv.data.ListeM3u
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Ecran de proba: cheama pe rand cei patru furnizori si scrie ce a iesit.
 *
 * Nu e interfata aplicatiei. Exista ca sa aflam pe aparat, nu pe laptop, daca
 * motorul portat chiar raspunde — inainte sa scriem carcasa peste el.
 */
class Diagnostic : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var jurnal: TextView

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val radacina = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1437"))
            setPadding(32, 32, 32, 32)
        }
        radacina.addView(TextView(this).apply {
            text = "OME TV Live · proba furnizori"
            setTextColor(Color.WHITE); textSize = 22f
        })
        val buton = Button(this).apply {
            text = "Pornește proba"
            isFocusable = true
            setOnClickListener { ruleaza() }
        }
        radacina.addView(buton, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = 16; gravity = Gravity.START })

        jurnal = TextView(this).apply {
            setTextColor(Color.parseColor("#C8D4FF")); textSize = 14f
            setPadding(0, 24, 0, 0); text = "Apasă butonul."
        }
        radacina.addView(ScrollView(this).apply { addView(jurnal) })
        setContentView(radacina)
        buton.requestFocus()
    }

    private fun scrie(linie: String) {
        jurnal.text = "${jurnal.text}\n$linie"
    }

    private fun ruleaza() {
        jurnal.text = "Pornit…"
        scope.launch {
            proba("rdslive (catalog împachetat)") {
                RdsLiveCatalog.initialize(this@Diagnostic)
                val arr = RdsLiveCatalog.channels(null, null)
                "${arr.length()} canale"
            }
            proba("antena1live (3 cereri HTTP, fără browser)") {
                val bilet = AntenaLive.bilet()
                "bază=${bilet.optString("base")} pt=${bilet.optString("pt").take(12)}…"
            }
            proba("antena1live (ghid)") {
                val ghid = AntenaLive.ghid()
                "${ghid.length()} canale"
            }
            proba("tvzonehd (rezolvare canal)") {
                val flux = TvZoneResolver.resolve("https://www.tvzonehd.com/antena-1/")
                "flux " + flux.take(48) + "…"
            }
            proba("tvzonehd (playlist HLS chiar merge?)") {
                val flux = TvZoneResolver.resolve("https://www.tvzonehd.com/antena-1/")
                val c = (URL(flux).openConnection() as HttpURLConnection).apply {
                    setRequestProperty("User-Agent", TvZoneResolver.userAgent())
                    setRequestProperty("Referer", "https://www.tvzonehd.com/")
                    connectTimeout = 10_000; readTimeout = 12_000
                }
                val cod = c.responseCode
                val cap = c.inputStream.use { String(it.readBytes().take(64).toByteArray()) }
                c.disconnect()
                if (!cap.trimStart().startsWith("#EXTM3U")) throw RuntimeException("HTTP $cod, nu e playlist")
                val rez = Regex("RESOLUTION=(\\d+x\\d+)").find(cap)?.groupValues?.get(1) ?: "?"
                "HTTP $cod · #EXTM3U · $rez"
            }
            proba("rdslive (poartă: vid sau token Turnstile)") {
                val ok = RdsliveVid.ensure(this@Diagnostic)
                val vid = RdsliveVid.cached()
                when {
                    vid != null -> "vid împerecheat: " + vid.take(16) + "…"
                    ok -> "token Turnstile obținut (fără vid lung)"
                    else -> throw RuntimeException("poarta nu a dat nimic")
                }
            }
            proba("rdslive (bilet + flux, HTTP curat)") {
                val f = Rezolvator.rezolva(listOf(Catalog.Sursa(
                    "rds", "rds:tv-a7", "https://rdslive.net/tv-a7/")))
                "flux " + f.url.take(52) + "…"
            }
            proba("antena1live (bilet + flux)") {
                val f = Rezolvator.rezolva(listOf(Catalog.Sursa(
                    "antena", "antena:antena-1-live", "https://antena1.live/antena-1-live/")))
                "flux " + f.url.take(52) + "…"
            }
            proba("listă M3U din rețea") {
                val url = "https://derzis.xyz/iptv/01.m3u"
                ListeM3u.adauga(this@Diagnostic, "Proba rețea", url)
                val canale = ListeM3u.incarca(this@Diagnostic).size
                Catalog.invalideaza()
                val inCatalog = Catalog.incarca(this@Diagnostic)
                    .count { it.categorie.startsWith(ListeM3u.PREFIX) }
                val exemplu = ListeM3u.canaleIncarcate().firstOrNull()?.nume.orEmpty()
                ListeM3u.scoate(this@Diagnostic, url)
                "$canale canale · $inCatalog în catalog · primul: $exemplu"
            }
            proba("listă M3U din fișier local") {
                // Se scrie in folderul aplicatiei, apoi se citeste ca `file://`:
                // aceeasi cale ca la un fisier ales din documente, fara sa cerem
                // interactiune la fiecare proba.
                val f = java.io.File(getExternalFilesDir(null), "proba.m3u")
                f.writeBytes(
                    java.net.URL("https://derzis.xyz/iptv/01.m3u").readBytes()
                )
                val url = android.net.Uri.fromFile(f).toString()
                ListeM3u.adauga(this@Diagnostic, "Proba fișier", url)
                val canale = ListeM3u.incarca(this@Diagnostic).size
                Catalog.invalideaza()
                val inCatalog = Catalog.incarca(this@Diagnostic)
                    .count { it.categorie.startsWith(ListeM3u.PREFIX) }
                ListeM3u.scoate(this@Diagnostic, url)
                ListeM3u.incarca(this@Diagnostic)
                Catalog.invalideaza()
                "${f.length() / 1024} KB · $canale canale · $inCatalog în catalog"
            }
            proba("redare dintr-o listă proprie (iptv-org)") {
                // Lista de la derzis.xyz are linkuri care nu mai merg, buna
                // pentru afisare; pentru REDARE folosim una iptv-org, ale carei
                // adrese chiar raspund.
                val url = "https://iptv-org.github.io/iptv/countries/ro.m3u"
                ListeM3u.adauga(this@Diagnostic, "Proba redare", url)
                ListeM3u.incarca(this@Diagnostic)
                Catalog.invalideaza()
                val canale = Catalog.incarca(this@Diagnostic)
                    .filter { it.categorie.startsWith(ListeM3u.PREFIX) }
                var reusit = ""
                for (c in canale.take(6)) {
                    val f = runCatching { Rezolvator.rezolva(c.surse) }.getOrNull() ?: continue
                    val cod = runCatching {
                        val cx = (java.net.URL(f.url).openConnection()
                            as java.net.HttpURLConnection).apply {
                            f.antete.forEach { (k, v) -> setRequestProperty(k, v) }
                            connectTimeout = 8_000; readTimeout = 10_000
                        }
                        val r = cx.responseCode
                        cx.disconnect(); r
                    }.getOrDefault(0)
                    if (cod == 200) { reusit = c.nume + " (HTTP 200)"; break }
                }
                ListeM3u.scoate(this@Diagnostic, url)
                ListeM3u.incarca(this@Diagnostic)
                Catalog.invalideaza()
                if (reusit.isEmpty()) throw RuntimeException(
                    "niciun flux din primele 6 nu a raspuns")
                "${canale.size} canale · redabil: $reusit"
            }
            proba("EPG dintr-o listă proprie (XMLTV)") {
                // Lista de la derzis.xyz are `x-tvg-url` in antet, deci ghidul
                // se ia singur, fara ca utilizatorul sa-l scrie.
                val url = "https://derzis.xyz/iptv/01.m3u"
                ListeM3u.adauga(this@Diagnostic, "Proba EPG", url)
                ListeM3u.incarca(this@Diagnostic)
                Catalog.invalideaza()
                val canale = Catalog.incarca(this@Diagnostic)
                    .filter { it.categorie.startsWith(ListeM3u.PREFIX) }
                val cuGhid = canale.count { it.epgUrl.isNotEmpty() }
                var gasit = ""
                for (c in canale.take(25)) {
                    val e = Epg.pentru(c) ?: continue
                    val a = e.acum ?: continue
                    gasit = "${c.nume}: ${a.titlu}"
                    break
                }
                ListeM3u.scoate(this@Diagnostic, url)
                ListeM3u.incarca(this@Diagnostic)
                Catalog.invalideaza()
                if (gasit.isEmpty()) throw RuntimeException(
                    "$cuGhid canale au ghid, dar niciunul n-a dat program")
                "$cuGhid canale cu ghid · $gasit"
            }
            proba("raport: credentialele private se sterg") {
                // Jetoanele furnizorilor PUBLICI raman dinadins (ajuta la
                // diagnosticare); pleaca doar datele de abonament ale
                // testerului, care dau acces la un cont platit.
                val brut = """
                    GET https://pl.rdslive.me/14d9ea33/t_1796145503-kJbQwXzUab/playlist.m3u8
                    vid=MeiOtgwgXowaTxIFqq
                    lista: http://user9:parolaMea@iptv.exemplu.ro/get.php?username=ionel&password=SecretA1&type=m3u
                """.trimIndent()
                val curat = Jurnal.curata(brut)
                // Cautam SECRETELE, nu tiparele: forma redactata se potriveste
                // si ea cu un tipar de user:parola.
                val scapate = listOf("user9", "parolaMea", "ionel", "SecretA1")
                    .filter { it in curat }
                if (scapate.isNotEmpty())
                    throw RuntimeException("au scăpat: " + scapate.joinToString(" | "))
                val pastrate = listOf("t_1796145503-kJbQwXzUab", "MeiOtgwgXowaTxIFqq")
                    .filter { it !in curat }
                if (pastrate.isNotEmpty())
                    throw RuntimeException("sters degeaba: " + pastrate.joinToString(" | "))
                "credențiale șterse, jetoanele publice păstrate"
            }
            proba("ce fel de aparat suntem") {
                val m = getSystemService(android.content.Context.UI_MODE_SERVICE)
                    as? android.app.UiModeManager
                val tv = m?.currentModeType ==
                    android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
                val atingere = com.omestrem.livetv.ui.eAtingere(this@Diagnostic)
                // Pe Cube trebuie sa iasa „televizor": daca ar iesi atingere,
                // am adauga pe televizor comenzi care fura focusul.
                if (atingere) throw RuntimeException("ne crede aparat cu atingere!")
                "televizor=$tv · atingere=$atingere · " +
                    "leanback=${packageManager.hasSystemFeature(
                        android.content.pm.PackageManager.FEATURE_LEANBACK)}"
            }
            proba("iptv-org") {
                val raspuns = withContext(Dispatchers.IO) { IptvOrgCatalog.fetchSincron(this@Diagnostic) }
                "$raspuns canale"
            }
        }
    }

    private suspend fun proba(nume: String, bloc: suspend () -> String) {
        scrie("· $nume …")
        val start = System.currentTimeMillis()
        val rezultat = runCatching { withContext(Dispatchers.IO) { bloc() } }
        val ms = System.currentTimeMillis() - start
        rezultat.fold(
            onSuccess = { scrie("  ✓ $it  (${ms} ms)") },
            onFailure = { scrie("  ✗ ${it.javaClass.simpleName}: ${it.message}  (${ms} ms)") },
        )
    }
}
