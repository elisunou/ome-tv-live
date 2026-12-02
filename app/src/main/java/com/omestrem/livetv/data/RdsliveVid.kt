package com.omestrem.livetv.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Legitimația pentru rdslive.net, născută CHIAR PE APARAT.
 *
 * De ce pe aparat: tokenul de flux pe care îl dă `stream-token` e legat de adresa IP
 * de la care a fost cerut — măsurat pe 22 nov 2026 (acasă 200, VPS Frankfurt și un
 * al doilea IP austriac blocate la WAF-ul Cloudflare). Dacă legitimația se naște pe
 * server, fluxul trebuie să treacă tot prin server, iar asta ne costa 4,17 Mbps per
 * spectator pe un uplink de ~10 Mbps: pe 22 nov `v.rd-s.live` era gazda cea mai
 * proxiată prin casă, 1257 de segmente în 3 ore, 11 clienți.
 *
 * ## Cum, și de ce nu altfel (măsurat pe Cube, 23 nov 2026)
 *
 * Prima variantă aștepta ca **playerul lor** să rezolve Turnstile și să depoziteze
 * rezultatul în `localStorage.rds_vid`. Nu merge, și jurnalul spune exact de ce:
 * după trecerea porții, `script[src*=challenges.cloudflare]` = 1 și
 * `typeof window.turnstile` = `object` — deci API-ul Cloudflare **se încarcă fără
 * probleme** în WebView-ul Amazon (Chromium 138) — dar `.cf-turnstile` = 0 și zero
 * iframe-uri: nimeni nu apelează niciodată `turnstile.render()`. Butonul
 * `[data-player-start]` rămâne în pagină și la 10 s și la 20 s, adică **playerul nu
 * pornește**, nici la `.click()`, nici la un lanț `pointerdown/mousedown/…/click`.
 * În consolă se vede de ce: `%c%o font-size:0;color:transparent` în buclă, cu
 * obiecte `Error` aruncate — cod ofuscat de detectare a consolei. Un strat ca ăsta
 * verifică `event.isTrusted`, iar evenimentele trimise din JS au `isTrusted=false`,
 * deci clicul nostru e invizibil pentru el prin construcție.
 *
 * Așa că nu mai cerem playerului nimic: `window.turnstile` e încărcat în pagina LOR,
 * pe originea LOR, deci chemăm noi `turnstile.render()` cu sitekey-ul din
 * `#rds-player-config` și luăm tokenul `cft`. E exact forma dovedită pe 15 nov cu
 * 2captcha (`stream-token?…&cft=<token>`), doar că rezolvată gratis, local, de pe
 * IP-ul nostru. Poarta tot trebuie trecută: înainte de ea `api.js` nici nu e cerut.
 *
 * `cft` se consumă O SINGURĂ DATĂ (apoi `tsr=used`), deci [consumaCft] îl și șterge.
 * Din el iese un `vid` cu viață lungă, pe care [adopta] îl păstrează pentru toate
 * canalele. Nici `cft`, nici `vid` nu se scriu NICIODATĂ în jurnal.
 */
object RdsliveVid {
    private const val BASE = "https://rdslive.net"
    /** Orice canal al lor servește ca poartă; ăsta e cel folosit și pe server. */
    private const val GATE_SLUG = "romania-protv-hd"
    /** Sitekey-ul lor, rezervă dacă `#rds-player-config` nu se poate citi. */
    private const val SITEKEY = "0x4AAAAAAFU3JylpuAU8mclO"
    /** La ei ttl-ul vid-ului era 14400 s; reînnoim mai devreme, ca să nu expire în redare. */
    private const val TTL_MS = 3L * 60 * 60 * 1000
    /** Un token Turnstile trăiește ~300 s; nu-l ținem până în ultima clipă. */
    private const val CFT_TTL_MS = 240_000L
    private const val TIMEOUT_MS = 45_000L

    /** UA-ul adevărat al WebView-ului, citit la culegere; trebuie dus la `stream-token`. */
    @Volatile private var uaNativ: String? = null

    /** UA-ul cu care a fost rezolvată proba. Rezervă: cel de browser, până la prima culegere. */
    /** UA de browser, fixat local: aplicatia nu mai depinde de niciun serviciu extern. */
    private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    fun ua(): String = uaNativ ?: BROWSER_UA

    @Volatile private var vid: String? = null
    @Volatile private var nascut: Long = 0L
    @Volatile private var cft: String? = null
    @Volatile private var cftNascut: Long = 0L
    private val lacat = Mutex()

    // ───── vid împerecheat (~28 zile), preferat; obținut prin [RdslivePair] ─────
    @Volatile private var vidLung: String? = null
    @Volatile private var vidLungExpira: Long = 0L
    @Volatile private var appCtx: Context? = null
    /** Reînnoim cu o zi înainte de expirarea reală (ts + 28z). */
    private const val LUNG_MARJA_MS = 86_400_000L
    private const val LUNG_PREFS = "rdslive_pair"

    /** Legitimația validă din memorie, fără să culeagă (pentru straturi fără Context). */
    fun cached(): String? {
        val acum = System.currentTimeMillis()
        vidLung?.let { if (acum < vidLungExpira) return it }
        return vid?.takeIf { acum - nascut < TTL_MS }
    }

    /** Păstrează vid-ul scurt întors de `stream-token` după o cerere făcută cu `cft`. */
    fun adopta(nou: String) {
        if (nou.isBlank()) return
        vid = nou
        nascut = System.currentTimeMillis()
    }

    /** Expirarea reală (ms absolut) a unui vid împerecheat `a.ts.c.d`; 0 dacă invalid. */
    private fun expiraLung(v: String): Long {
        val p = v.split(".")
        if (p.size != 4) return 0L
        val ts = p[1].toLongOrNull() ?: return 0L
        return (ts + 28L * 86_400) * 1000L - LUNG_MARJA_MS
    }

    /** Adoptă un vid împerecheat (~28 zile) și îl păstrează pe disc între porniri. */
    fun adoptaLung(context: Context, v: String) {
        val exp = expiraLung(v)
        if (v.isBlank() || exp <= System.currentTimeMillis()) return
        vidLung = v
        vidLungExpira = exp
        appCtx = context.applicationContext
        runCatching {
            appCtx!!.getSharedPreferences(LUNG_PREFS, Context.MODE_PRIVATE)
                .edit().putString("vid", v).putLong("exp", exp).apply()
        }
    }

    /** Încarcă vidul împerecheat salvat (dacă încă e valabil). */
    private fun incarcaLung(context: Context) {
        appCtx = context.applicationContext
        if (vidLung != null && System.currentTimeMillis() < vidLungExpira) return
        runCatching {
            val p = context.getSharedPreferences(LUNG_PREFS, Context.MODE_PRIVATE)
            val v = p.getString("vid", null) ?: return
            val e = p.getLong("exp", 0L)
            if (System.currentTimeMillis() < e) { vidLung = v; vidLungExpira = e }
        }
    }

    /** Tokenul Turnstile, o singură dată: îl întoarce și îl uită în aceeași mișcare. */
    fun consumaCft(): String? {
        val t = cft?.takeIf { System.currentTimeMillis() - cftNascut < CFT_TTL_MS } ?: return null
        cft = null
        cftNascut = 0L
        return t
    }

    /** Șterge legitimația după un refuz (vid_revoked / vid_shared), ca să se nască alta. */
    fun invalidate() {
        vid = null
        nascut = 0L
        vidLung = null
        vidLungExpira = 0L
        runCatching {
            appCtx?.getSharedPreferences(LUNG_PREFS, Context.MODE_PRIVATE)
                ?.edit()?.remove("vid")?.remove("exp")?.apply()
        }
    }

    private fun aremCft(): Boolean =
        cft != null && System.currentTimeMillis() - cftNascut < CFT_TTL_MS

    private fun activity(context: Context): Activity? {
        var current = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            val next = current.baseContext
            if (next === current) break
            current = next
        }
        return null
    }

    /**
     * Se asigură că redarea următoare are cu ce să ceară tokenul: ori un `vid` încă
     * valid, ori un `cft` proaspăt. Lansată „și uitată" de pe ecranul de canale —
     * NU se așteaptă înaintea listării surselor (pe 22 nov, când o așteptam, nu mai
     * apărea nicio sursă).
     */
    suspend fun ensure(context: Context): Boolean {
        incarcaLung(context)
        if (cached() != null || aremCft()) return true
        return lacat.withLock {
            incarcaLung(context)
            if (cached() != null || aremCft()) return@withLock true
            // Întâi asociere de ~28 zile (vezi [RdslivePair]) — o facem o dată pe lună.
            val lung = RdslivePair.obtine(context)
            if (lung != null) {
                adoptaLung(context, lung)
                if (cached() != null) {
                    android.util.Log.i("RDSVID", "vid imperecheat de ~28 zile obtinut pe aparat")
                    return@withLock true
                }
            }
            false
        }
    }

    /** Trece poarta, apoi randează Turnstile cu mâna noastră și întoarce tokenul `cft`. */
    private suspend fun culege(context: Context): String? {
        val web = withContext(Dispatchers.Main) {
            val host = activity(context) ?: return@withContext null
            if (host.isFinishing || host.isDestroyed) return@withContext null
            object : WebView(host) {
                // vezi nota de la addView de mai jos
                override fun dispatchTouchEvent(ev: android.view.MotionEvent?) = false
                override fun onTouchEvent(ev: android.view.MotionEvent?) = false
            }.apply {
                // VIZIBIL pentru sistemul de randare, dar complet transparent pentru
                // ochi. `INVISIBLE` sau `GONE` opresc randarea, iar Turnstile cade pe o
                // pagina necompusa. `alpha = 0` e altceva: Chromium deseneaza mai
                // departe, iar JS-ul din pagina vede un widget de dimensiune normala,
                // fiindca alfa e o proprietate a View-ului nativ, invizibila paginii.
                // Asa pastram exact conditiile in care a mers pe 23 nov, fara sa mai
                // apara fereastra peste interfata.
                visibility = View.VISIBLE
                alpha = 0f
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // NU punem UA de Windows. 23 nov: cu `Chrome/131 Windows NT 10.0` pe un
                // WebView Chromium 138 pe Android 9, Turnstile a răspuns 600010
                // (`generic_challenge_failure`) și cu widget de 1x1 și cu unul de 360x640
                // vizibil. Cloudflare compară ce spune UA-ul cu ce poate motorul de fapt
                // — platformă, atingere, API-uri Android — iar nepotrivirea aia e exact
                // „comportament neobișnuit". Păstrăm UA-ul nativ și îl ducem mai departe
                // la `stream-token`, ca soluția și folosirea ei să vină din același browser.
                uaNativ = settings.userAgentString
                android.util.Log.i("RDSVID", "UA nativ: ${settings.userAgentString}")
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webChromeClient = object : WebChromeClient() {
                    override fun onConsoleMessage(cm: ConsoleMessage): Boolean {
                        val t = cm.message()
                        // Niciodată valori: un token are bucăți lungi despărțite de punct.
                        if (Regex("[A-Za-z0-9_-]{12,}\\.[A-Za-z0-9_-]{12,}").containsMatchIn(t)) return true
                        // Pagina lor latră în buclă (detector de consolă, Permissions-Policy,
                        // WebGPU). Ne interesează doar ce zice Cloudflare.
                        if (!t.contains("urnstile", true) && !t.contains("cloudflare", true) &&
                            cm.messageLevel() != ConsoleMessage.MessageLevel.ERROR
                        ) return true
                        android.util.Log.i("RDSVID", "consola[${cm.messageLevel()}]: ${t.take(180)}")
                        return true
                    }
                }
                webViewClient = WebViewClient()
                isFocusable = false
                isFocusableInTouchMode = false
                // Dimensiune adevarata, nu 1x1: un widget de dimensiune zero e exact
                // semnalul pe care Cloudflare il citeste ca robot. Nu deranjeaza pe
                // nimeni, fiindca `alpha = 0` de mai sus il face invizibil.
                val dp = host.resources.displayMetrics.density
                // NU trebuie sa inghita atingeri: e lipit peste interfata, in
                // decorView. `isFocusable = false` nu ajuta - focusul si atingerea
                // sint lucruri diferite, iar un WebView transparent consuma mai
                // departe orice deget care cade in dreptunghiul lui. Pe tableta
                // (densitate 1,5) asta inseamna 540x960 px din coltul stinga-sus:
                // bara laterala din Live TV si primele doua favorite ramineau moarte
                // pina pleca el, adica pina la un minut. Deci: nu consuma nimic
                // (`dispatchTouchEvent` = false) SI sta sub interfata (indicele 0).
                (host.window.decorView as ViewGroup).addView(
                    this,
                    0,
                    ViewGroup.LayoutParams((360 * dp).toInt(), (640 * dp).toInt())
                )
                loadUrl("$BASE/$GATE_SLUG/")
            }
        } ?: run {
            android.util.Log.w("RDSVID", "fara Activity: nu pot culege legitimatia")
            return null
        }
        return try {
            withTimeoutOrNull(TIMEOUT_MS) {
                var pas = 0
                while (true) {
                    delay(1_000)
                    pas++
                    val gasit = withContext(Dispatchers.Main) { js(web, CITESTE) }
                    if (!gasit.isNullOrBlank() && gasit != "null") return@withTimeoutOrNull gasit
                    val stare = withContext(Dispatchers.Main) { js(web, PAS) }
                    // La fiecare 5 s spunem unde s-a oprit; `stare` nu conține tokenul.
                    if (pas % 5 == 0) android.util.Log.i("RDSVID", "pasul $pas: $stare")
                }
                @Suppress("UNREACHABLE_CODE") null
            }.also {
                if (it == null) {
                    android.util.Log.w("RDSVID", "Turnstile nu a dat token in ${TIMEOUT_MS / 1000}s")
                }
            }
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                (web.parent as? ViewGroup)?.removeView(web)
                web.destroy()
            }
        }
    }

    private suspend fun js(web: WebView, cod: String): String? {
        val cerere = CompletableDeferred<String?>()
        web.evaluateJavascript(cod) { raw -> cerere.complete(deJson(raw)) }
        return cerere.await()
    }

    /** Citește tokenul, fără să atingă pagina. */
    private val CITESTE = "(function(){try{return window.__cft||null}catch(e){return null}})()"

    /**
     * Un pas idempotent: trece poarta dacă e, altfel randează Turnstile o singură dată.
     * Întoarce o stare scurtă pentru jurnal — niciodată tokenul.
     */
    private val PAS = """
        (function(){try{
          if(window.__cft) return JSON.stringify({stare:'gata'});
          var f=document.querySelector('form[data-rp-gate]');
          if(f){ if(f.requestSubmit)f.requestSubmit(); else f.submit();
                 return JSON.stringify({stare:'trec poarta'}); }
          if(typeof turnstile==='undefined')
            return JSON.stringify({stare:'api.js inca neincarcat'});
          if(!window.__cftRendat){
            var sk=null;
            try{ var el=document.querySelector('#rds-player-config');
                 if(el) sk=(JSON.parse(el.textContent||el.innerText)||{}).ts; }catch(e){}
            var dinPagina=!!sk; if(!sk) sk='$SITEKEY';
            var d=document.createElement('div');
            d.style.cssText='position:fixed;left:0;top:0;width:300px;height:65px;z-index:2147483647';
            document.body.appendChild(d);
            window.__cftRendat=1;
            try{
              var w=turnstile.render(d,{sitekey:sk,action:'play',
                callback:function(t){window.__cft=t;},
                'error-callback':function(e){window.__cftErr='respins: '+e;},
                'timeout-callback':function(){window.__cftErr='expirat';}});
              if(w===undefined||w===null) window.__cftErr='render a intors null (sitekey refuzat?)';
            }catch(e){ window.__cftErr='excepție: '+String(e); }
            return JSON.stringify({stare:'am randat eu',sitekeyDinPagina:dinPagina});
          }
          var fr=[];document.querySelectorAll('iframe').forEach(function(f){
            var u=f.getAttribute('src')||'(fara src)';
            fr.push(u.slice(0,60));});
          return JSON.stringify({stare:'aștept proba',err:window.__cftErr||null,iframe:fr});
        }catch(e){ return JSON.stringify({stare:'eroare',e:String(e)}); }})()
    """.trimIndent()

    /** `evaluateJavascript` întoarce JSON: `null` sau un șir cu ghilimele și evadări. */
    private fun deJson(raw: String?): String? {
        if (raw == null || raw == "null") return null
        val s = raw.trim()
        if (!s.startsWith("\"")) return s.takeIf { it.isNotBlank() }
        return s.removeSurrounding("\"")
            .replace("\\\"", "\"").replace("\\/", "/").replace("\\n", "\n").replace("\\\\", "\\")
            .takeIf { it.isNotBlank() }
    }
}
