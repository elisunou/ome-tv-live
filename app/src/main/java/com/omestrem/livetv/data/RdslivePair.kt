package com.omestrem.livetv.data

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Împerechere pe aparat → legitimație (`vid`) cu viață lungă (~28 zile).
 *
 * De ce: [RdsliveVid] năștea până acum un `vid` scurt (3-4 h) rezolvând Turnstile în
 * WebView la fiecare ~3 h (~8×/zi). Fluxul de asociere `/tv/` de pe antena1.live dă
 * în schimb un `vid` valabil ~28 de zile (confirmat 28 nov 2026: format `a.ts.c.d`,
 * expiră `ts + 28z`). Și — esențial — `stream.rd-s.live` e ACELAȘI backend pentru
 * antena1.live, rdslive.net și rdslive.com, deci un singur `vid` împerecheat le
 * acoperă pe toate trei (testat: `stream-token` rdslive.net l-a acceptat, 200).
 *
 * Pașii de rețea (ticket + pair/start + pair/poll) NU sunt legați de IP, dar
 * confirmarea `/tv/?c=<code>` cere trecerea unui Turnstile, deci o facem în WebView
 * pe aparat (IP rezidențial), exact ca [Antena1Pair]. Aici ținem vidul LOCAL (spre
 * deosebire de antena, al cărei vid stă pe server), fiindcă `stream-token`-ul rdslive
 * e blocat la WAF de pe datacenter — trebuie cerut tot de pe aparat.
 *
 * Nici `vid`-ul, nici `code`-ul nu se scriu vreodată în jurnal.
 */
object RdslivePair {
    private const val A1 = "https://antena1.live"

    /**
     * Domeniile backendului comun. Pe 29 nov 2026 `stream.rd-s.live` a disparut
     * din DNS, iar pe 30 nov biletul a inceput sa indice `stream.rdslive.me`:
     * si-au mutat fluxul. De aceea gazda NU se compara exact — se verifica doar
     * sa fie https si din familia cunoscuta, iar cea reala se ia din bilet.
     */
    private val FAMILIE = listOf("rd-s.live", "rdslive.net", "rdslive.com", "rdslive.me")
    /** Orice canal cu player servește ca poartă pentru bilet. */
    private const val GATE_PAGE = "$A1/live-tv/digi-sport-1/"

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
     * Obține un `vid` de ~28 zile, sau `null` dacă asocierea nu reușește (caz în care
     * [RdsliveVid] cade pe culegerea de `cft` de 3 h). Cheamă pe un fir de fundal; are
     * nevoie de un [Activity] viu pentru WebView-ul de confirmare.
     */
    suspend fun obtine(context: Context): String? {
        if (activity(context) == null) return null
        val (base, pt, ch) = withContext(Dispatchers.IO) { runCatching { bilet() }.getOrNull() } ?: run {
            android.util.Log.i("RDSPAIR", "biletul de asociere a esuat"); return null
        }
        val cod = withContext(Dispatchers.IO) { runCatching { pairStart(base, pt, ch) }.getOrNull() } ?: run {
            android.util.Log.i("RDSPAIR", "pair/start a esuat"); return null
        }
        val (code, poll) = cod
        return confirmaSiAsteapta(context, base, code, poll)
    }

    // ───────────────────────── rețea ─────────────────────────

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun http(
        metoda: String, url: String, corp: String?, cookies: MutableMap<String, String>,
        referer: String = "$A1/", urmaresteRedirect: Boolean = true,
    ): String? {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.requestMethod = metoda
            conn.instanceFollowRedirects = urmaresteRedirect
            conn.connectTimeout = 15_000
            conn.readTimeout = 25_000
            conn.setRequestProperty("User-Agent", RdsliveVid.ua())
            conn.setRequestProperty("Accept-Language", "ro-RO,ro;q=0.9,en;q=0.8")
            conn.setRequestProperty("Referer", referer)
            conn.setRequestProperty("Origin", A1)
            if (cookies.isNotEmpty()) {
                conn.setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
            }
            if (corp != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                conn.outputStream.use { it.write(corp.toByteArray()) }
            }
            val cod = conn.responseCode
            conn.headerFields["Set-Cookie"]?.forEach { brut ->
                val kv = brut.substringBefore(';')
                val k = kv.substringBefore('=').trim()
                if (k.isNotEmpty()) cookies[k] = kv.substringAfter('=', "")
            }
            if (cod in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }


    /** `https` + gazda din familia furnizorului; vezi nota de la [bilet]. */
    private fun bazaAcceptata(base: String): Boolean = try {
        val u = URL(base)
        val h = u.host.lowercase()
        u.protocol == "https" && u.userInfo == null &&
            FAMILIE.any { h == it || h.endsWith(".$it") }
    } catch (_: Exception) { false }

    /** Bilet antena1.live → (base, pt, ch) pentru pair/start. */
    private fun bilet(): Triple<String, String, String>? {
        val cookies = HashMap<String, String>()
        http("GET", GATE_PAGE, null, cookies, GATE_PAGE) ?: return null
        // a1_play fără redirect automat (un 301 ar transforma POST-ul în GET).
        val poarta = http("POST", GATE_PAGE, "a1_play=1", cookies, GATE_PAGE, urmaresteRedirect = false)
            ?: return null
        val channel = Regex("data-channel=\"([^\"]+)\"").find(poarta)?.groupValues?.get(1) ?: return null
        val gk = Regex("data-gk=\"([^\"]+)\"").find(poarta)?.groupValues?.get(1)
            ?.replace("&amp;", "&") ?: return null
        val corp = "action=a1_src&channel=${enc(channel)}&gk=${enc(gk)}&vod="
        val biletJson = http("POST", "$A1/wp-admin/admin-ajax.php", corp, cookies, GATE_PAGE) ?: return null
        val root = JSONObject(biletJson)
        if (!root.optBoolean("success")) return null
        val data = root.optJSONObject("data") ?: return null
        val base = data.optString("base").trimEnd('/')
        // Gazda NU se compara exact. Pe 29 nov 2026 `stream.rd-s.live` a disparut
        // din DNS (NXDOMAIN la serverul autoritar, toate subdomeniile), iar biletul
        // o indica in continuare. Cand furnizorul muta fluxul, o potrivire fixa ar
        // refuza un bilet perfect valabil si ar cere versiune noua de aplicatie.
        // Acceptam ce spune biletul daca e https si gazda e din familia cunoscuta,
        // si notam unde ne-a trimis, ca sa se vada mutarea in jurnal.
        if (!bazaAcceptata(base)) {
            android.util.Log.w("RDSPAIR", "bilet cu gazda neasteptata: $base")
            return null
        }
        android.util.Log.i("RDSPAIR", "backend de asociere: $base")
        val pt = data.optString("pt")
        val surse = data.optJSONArray("sources") ?: return null
        var ch: String? = null
        for (i in 0 until surse.length()) {
            val s = surse.optJSONObject(i) ?: continue
            if (s.optString("k") != "rds") continue
            val variants = s.optJSONArray("variants") ?: continue
            val p = variants.optJSONObject(0)?.optString("p") ?: continue
            ch = p.substringBefore("/"); break
        }
        return ch?.let { Triple(base, pt, it) }
    }

    /** pair/start → (code, poll). */
    private fun pairStart(base: String, pt: String, ch: String): Pair<String, String>? {
        val corp = "pt=${enc(pt)}&ch=${enc(ch)}"
        val js = http("POST", "$base/pair/start", corp, HashMap(), "$A1/") ?: return null
        val d = JSONObject(js)
        val code = d.optString("code")
        val poll = d.optString("poll")
        if (!code.matches(Regex("[A-Z0-9]{6}")) || poll.isBlank()) return null
        return code to poll
    }

    /** Un singur pair/poll → vid, sau null dacă încă nu e confirmat / a eșuat. */
    private fun pairPoll(base: String, code: String, poll: String): String? {
        val corp = "code=${enc(code)}&poll=${enc(poll)}"
        val js = http("POST", "$base/pair/poll", corp, HashMap(), "$A1/") ?: return null
        val d = JSONObject(js)
        if (d.optString("status") == "ok") return d.optString("vid").takeIf { it.isNotBlank() }
        return null
    }

    // ───────────────────────── confirmare în WebView + așteptare ─────────────────────────

    private suspend fun confirmaSiAsteapta(context: Context, base: String, code: String, poll: String): String? {
        val web = withContext(Dispatchers.Main) {
            val host = activity(context) ?: return@withContext null
            if (host.isFinishing || host.isDestroyed) return@withContext null
            // Cat e ASCUNS nu primeste atingeri — altfel ar inghiti degetul
            // peste interfata (bug cunoscut din Samus). Dar cand il ARATAM ca
            // utilizatorul sa rezolve proba, trebuie sa poata fi folosit;
            // inainte ramanea blocat, deci „arata-l ca sa-l rezolve" era o
            // promisiune goala.
            object : WebView(host) {
                override fun dispatchTouchEvent(ev: android.view.MotionEvent?) =
                    if (visibility == View.VISIBLE) super.dispatchTouchEvent(ev) else false
                override fun onTouchEvent(ev: android.view.MotionEvent?) =
                    if (visibility == View.VISIBLE) super.onTouchEvent(ev) else false
            }.apply {
                visibility = View.VISIBLE
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = WebViewClient()
                (host.window.decorView as ViewGroup).addView(this, ViewGroup.LayoutParams(-1, -1))
                requestFocus()
                loadUrl("$A1/tv/?c=$code")
            }
        } ?: run {
            android.util.Log.w("RDSPAIR", "confirmarea n-a pornit (fara activitate vizibila)")
            return null
        }
        var motiv = "fara raspuns in 120 s"
        return try {
            withTimeoutOrNull(120_000) {
                while (true) {
                    delay(3_000)
                    val vid = withContext(Dispatchers.IO) { runCatching { pairPoll(base, code, poll) }.getOrNull() }
                    if (vid != null) return@withTimeoutOrNull vid
                }
                @Suppress("UNREACHABLE_CODE") null
            }.also {
                // Pana acum pasul asta tacea: in raportul unui tester se vedea
                // „backend de asociere" si apoi nimic, deci nu stiam unde pica.
                if (it == null) android.util.Log.w("RDSPAIR", "asocierea a esuat: $motiv")
                else android.util.Log.i("RDSPAIR", "asociere reusita")
            }
        } finally {
            withContext(Dispatchers.Main + NonCancellable) {
                (web.parent as? ViewGroup)?.removeView(web); web.destroy()
            }
        }
    }
}
