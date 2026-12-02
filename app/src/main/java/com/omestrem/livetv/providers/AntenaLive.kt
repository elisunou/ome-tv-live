package com.omestrem.livetv.providers

import com.omestrem.livetv.net.Http
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * antena1.live, fara browser.
 *
 * Tradus din `resolvers/antena1_live.py` + `antena1_pair_router.py`. Spre
 * deosebire de rdslive, aici NU exista poarta Cloudflare Turnstile: tot fluxul
 * sunt cereri HTTP obisnuite, deci nu e nevoie de WebView nici macar efemer.
 *
 *   GET  /live-tv/<slug>/                      ia pagina si cookie-urile
 *   POST aceeasi pagina, a1_play=1             intoarce butonul cu data-gk
 *   POST /wp-admin/admin-ajax.php, a1_src      intoarce biletul (base, pt, variante)
 *
 * Catalogul si programul vin din API-ul WordPress al sitului, deci cardurile
 * pot afisa "acum / urmeaza" fara nicio sursa XMLTV externa.
 */
object AntenaLive {

    const val BASE = "https://antena1.live"
    private const val AJAX = "$BASE/wp-admin/admin-ajax.php"
    private const val CANAL_PROBA = "digi-sport-1"

    /** `data-channel` + `data-gk` de pe butonul de redare. */
    private val ETICHETA = Regex("<[^>]+>")
    private val ATRIBUT = Regex("""([\w-]+)\s*=\s*["']([^"']*)["']""")

    private fun antete(pagina: String) = mapOf(
        "Referer" to pagina,
        "Origin" to BASE,
        "User-Agent" to UA,
    )

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private fun text(cerere: Request): String =
        Http.base.newCall(cerere).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code} la ${cerere.url}")
            r.body?.string().orEmpty()
        }

    /** Perechea (canal, cheie) din butonul de redare al paginii. */
    private fun poarta(html: String): Pair<String, String> {
        for (eticheta in ETICHETA.findAll(html).map { it.value }) {
            if (!eticheta.contains("data-channel") || !eticheta.contains("data-gk")) continue
            val a = ATRIBUT.findAll(eticheta).associate { it.groupValues[1] to it.groupValues[2] }
            val canal = a["data-channel"]; val gk = a["data-gk"]
            if (!canal.isNullOrEmpty() && !gk.isNullOrEmpty()) return canal to gk
        }
        throw RuntimeException("antena1live: butonul nu a dat cheia de redare (limită de cereri?)")
    }

    /**
     * Biletul de redare pentru un canal: `{base, pt, prefix}`.
     * Fara argument foloseste un canal de proba, ca sa se poata verifica lantul.
     */
    @JvmStatic
    @JvmOverloads
    fun bilet(slug: String = CANAL_PROBA, paginaData: String? = null): JSONObject {
        // Pagina se primeste din catalog cand o avem. Reconstruita din slug ca
        // „/live-tv/<slug>/" greseste la Antena 1, care sta la „/antena-1-live/";
        // acolo butonul de redare lipseste si lantul cade cu „nu a dat cheia".
        val pagina = paginaData ?: "$BASE/live-tv/$slug/"
        val h = antete(pagina)

        text(Request.Builder().url(pagina).apply { h.forEach { (k, v) -> header(k, v) } }.build())

        val cuButon = text(
            Request.Builder().url(pagina)
                .post(FormBody.Builder().add("a1_play", "1").build())
                .apply { h.forEach { (k, v) -> header(k, v) } }.build()
        )
        val (canal, gk) = poarta(cuButon)

        val raspuns = text(
            Request.Builder().url(AJAX)
                .post(
                    FormBody.Builder()
                        .add("action", "a1_src").add("channel", canal)
                        .add("gk", gk).add("vod", "").build()
                )
                .apply { h.forEach { (k, v) -> header(k, v) } }.build()
        )
        val json = JSONObject(raspuns)
        if (!json.optBoolean("success")) throw RuntimeException("antena1live: bilet indisponibil")
        val date = json.getJSONObject("data")
        val surse = date.optJSONArray("sources") ?: JSONArray()
        // `p` arata ca „14d9ea33/hd": prima parte e canalul, a doua calitatea.
        // Imperecherea are nevoie doar de canal, fluxul de calea INTREAGA —
        // taiata la prima bara, sursa iese „/14d9ea33/index.m3u8" si gazda
        // raspunde 404 la nesfarsit (vazut pe Fire Cube, 30 nov 2026).
        var prefix = ""      // calea completa, pentru flux
        var caleCanal = ""   // doar canalul, pentru imperechere
        for (i in 0 until surse.length()) {
            val s = surse.optJSONObject(i) ?: continue
            val variante = s.optJSONArray("variants")
            if (s.optString("k") != "rds" || variante == null || variante.length() == 0) continue
            // Preferam „hd" cand exista, altfel prima varianta.
            var ales = variante.getJSONObject(0).optString("p")
            for (j in 0 until variante.length()) {
                val v = variante.optJSONObject(j) ?: continue
                if (v.optString("id") == "hd") { ales = v.optString("p"); break }
            }
            prefix = ales
            caleCanal = ales.substringBefore("/")
            break
        }
        return JSONObject()
            .put("base", date.optString("base").trimEnd('/'))
            .put("pt", date.optString("pt"))
            .put("prefix", prefix)
            .put("canal", caleCanal)
    }

    /**
     * Fluxul HLS al unui canal: URL plus antetele cu care trebuie cerut.
     *
     * Peste [bilet] mai vine un pas: `{base}/stream-token`, care are nevoie de
     * legitimatia aparatului (`vid`). Fara ea raspunde `verification_required`.
     * Gazda NU e fixata in cod — se ia din bilet; pe 30 nov 2026 au mutat
     * fluxul de pe `stream.rd-s.live` (disparut din DNS) pe `stream.rdslive.me`.
     */
    @JvmStatic
    fun flux(slug: String, vid: String, paginaData: String? = null): JSONObject {
        val b = bilet(slug, paginaData)
        val baza = b.optString("base")
        val prefix = b.optString("prefix")
        if (baza.isEmpty() || prefix.isEmpty()) throw RuntimeException("antena1live: bilet incomplet")
        val sursa = "$baza/$prefix/index.m3u8"
        val cerere = "$baza/stream-token?source=${codeaza(sursa)}&pt=${codeaza(b.optString("pt"))}" +
            "&vid=${codeaza(vid)}&native=1&wf=1"
        val pagina = paginaData ?: "$BASE/live-tv/$slug/"
        // UA-ul TREBUIE sa fie cel al WebView-ului care a nascut legitimatia.
        // Cu User-Agent-ul fix de mai sus, tokenul se emite dar playlistul da
        // 404 la nesfarsit (verificat pe Fire Cube: serverul, care foloseste
        // UA-ul potrivit, primea 200 din prima incercare pe acelasi canal).
        val uaReal = com.omestrem.livetv.data.RdsliveVid.ua()
        val antetReal = mapOf(
            "User-Agent" to uaReal,
            "Referer" to pagina,
            "Origin" to BASE,
        )
        // Raspunsul la `stream-token` poate pune cookie-uri de care WAF-ul are
        // nevoie la playlist (modul se numeste chiar „waf-path"). Serverul le
        // duce fara sa stie, fiindca refoloseste acelasi client httpx; noi
        // trebuie sa le luam explicit.
        val cookieToken = StringBuilder()
        val raspuns = Http.base.newCall(
            Request.Builder().url(cerere)
                .apply { antetReal.forEach { (k, v) -> header(k, v) } }.build()
        ).execute().use { r ->
            r.headers("Set-Cookie").forEach { c ->
                if (cookieToken.isNotEmpty()) cookieToken.append("; ")
                cookieToken.append(c.substringBefore(';'))
            }
            if (!r.isSuccessful) throw RuntimeException("antena1live: HTTP ${r.code} la stream-token")
            r.body?.string().orEmpty()
        }
        val t = JSONObject(raspuns)
        val eroare = t.optString("error")
        if (eroare.isNotEmpty()) throw RuntimeException("antena1live: $eroare")
        // `waf` / `waf-path` dau direct URL-ul. La `media-native` il construim
        // noi, cu tokenul ca parametru — exact ca rdslive_net.py; tine cat ttl-ul.
        val mod = t.optString("mode")
        val url = if (mod == "waf" || mod == "waf-path") {
            t.optString("url")
        } else {
            val tok = t.optString("token")
            if (tok.isEmpty()) throw RuntimeException("antena1live: fără token (mod=$mod)")
            "$baza/media/$prefix/index.m3u8?v=${codeaza(tok)}"
        }
        if (!url.startsWith("https://")) throw RuntimeException("antena1live: fără URL de redare")

        // Playlistul apare cu intarziere dupa emiterea tokenului: primele cereri
        // dau 404. Serverul face acelasi lucru in resolvers/antena1_live.py —
        // asteapta pana vede `#EXTM3U`. Fara asta, ExoPlayer primeste direct un
        // cod HTTP gresit si cade cu ERROR_CODE_IO_BAD_HTTP_STATUS.
        // Antetele fluxului NU sunt cele ale paginii: serverul cere playlistul
        // cu Referer pe RADACINA sitului. Cu Referer pe pagina canalului, gazda
        // raspunde 404 la nesfarsit.
        val antetFlux = buildMap {
            put("User-Agent", uaReal)
            put("Referer", "$BASE/")
            put("Origin", BASE)
            if (cookieToken.isNotEmpty()) put("Cookie", cookieToken.toString())
        }
        android.util.Log.i("A1FLUX", "cookie=" + cookieToken.toString().take(60))
        android.util.Log.i("A1FLUX", "mod=$mod")
        url.chunked(110).forEachIndexed { i, b -> android.util.Log.i("A1FLUX", "url[$i]=$b") }
        android.util.Log.i("A1FLUX", "sursa=" + sursa)
        // 60 s, nu 20: canalele mai putin urmarite pornesc la cerere, iar
        // playlistul da 404 pana se trezeste fluxul din amonte. Playerul lor
        // asteapta pana la 90 s, din 1,2 in 1,2 s; serverul nostru foloseste 60.
        val limita = System.currentTimeMillis() + 60_000
        var incercare = 0
        while (true) {
            val gata = runCatching {
                val r = Http.base.newCall(Request.Builder().url(url)
                    .apply { antetFlux.forEach { (k, v) -> header(k, v) } }.build()).execute()
                val cod = r.code
                val corp = r.use { it.body?.string().orEmpty() }
                if (incercare++ < 3) {
                    android.util.Log.i("A1FLUX", "cod=$cod corp=" + corp.take(120).replace("\n", " "))
                }
                cod == 200 && corp.trimStart().startsWith("#EXTM3U")
            }.getOrDefault(false)
            if (gata) break
            if (System.currentTimeMillis() > limita) {
                throw RuntimeException("antena1live: fluxul nu s-a trezit în 60 s")
            }
            Thread.sleep(1200)
        }
        return JSONObject().put("url", url).put("pagina", "$BASE/")
    }

    private fun codeaza(v: String): String =
        java.net.URLEncoder.encode(v, "UTF-8")

    /** Lista de canale din API-ul sitului: slug, nume, logo, categorie. */
    @JvmStatic
    fun ghid(): JSONArray {
        val brut = text(Request.Builder().url("$BASE/wp-json/a1/v1/guide").header("User-Agent", UA).build())
        val canale = JSONObject(brut).optJSONArray("channels") ?: JSONArray()
        val iesire = JSONArray()
        for (i in 0 until canale.length()) {
            val c = canale.optJSONObject(i) ?: continue
            val slug = c.optString("s"); val nume = c.optString("n").trim()
            if (slug.isEmpty() || nume.isEmpty()) continue
            iesire.put(
                JSONObject()
                    .put("id", "antena:$slug").put("slug", slug).put("name", nume)
                    .put("logo", c.optString("l")).put("category", c.optString("c"))
                    .put("page", "$BASE/live-tv/$slug/")
            )
        }
        return iesire
    }

    /**
     * Programul canalului: ce ruleaza acum si urmatoarele [cate] emisiuni.
     *
     * `n=1` ajunge pentru banda de sub player; fila „Program" din panoul
     * lateral cere mai multe, iar API-ul le da pe toata ziua.
     */
    @JvmStatic
    @JvmOverloads
    fun acum(slug: String, cate: Int = 1): JSONObject {
        val brut = text(
            Request.Builder().url("$BASE/wp-json/a1/v1/now?ch=$slug&n=$cate")
                .header("User-Agent", UA).build()
        )
        val d = JSONObject(brut)
        // Raspunsul poate veni pe slugul canonic (ex. ceri „antena1", primesti
        // „antena-1"), deci nu mai refuzam pe nepotrivire de nume.
        return JSONObject()
            .put("now", d.opt("now"))
            .put("next", d.optJSONArray("next") ?: org.json.JSONArray())
    }
}
