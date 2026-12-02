package com.omestrem.livetv.providers

import com.omestrem.livetv.data.RdsliveVid
import com.omestrem.livetv.net.Http
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backendul comun al antena1.live si rdslive.net/.com.
 *
 * Toate trei siturile emit acelasi fel de bilet si cer fluxul de la aceeasi
 * gazda (pe 30 nov 2026: `stream.rdslive.me`, flux pe `pl.rdslive.me`). Difera
 * doar numele actiunilor AJAX si forma paginii:
 *
 *   antena1.live    `a1_play=1`   -> `a1_src`
 *   rdslive.net/com `rds_play=1`  -> `rds_up_src`
 *
 * De aceea pasii de la bilet incolo stau aici, o singura data.
 *
 * Tot ce e aici merge cu HTTP curat, FARA browser. Asta nu inseamna ca
 * browserul a disparut din lant: legitimatia aparatului (`vid`) se naste
 * printr-un Turnstile, intr-un WebView efemer — vezi [RdsliveVid]. Diferenta e
 * ca se intampla o data la ~28 de zile, nu la fiecare canal deschis.
 */
object BackendRds {

    /** Descrie un sit: unde e pagina si cum se cheama actiunile lui. */
    data class Sit(
        val baza: String,
        val actiunePornire: String,   // „a1_play" / „rds_play"
        val actiuneSursa: String,     // „a1_src" / „rds_up_src"
    )

    private val ETICHETA = Regex("<[^>]+>")
    private val ATRIBUT = Regex("""([\w-]+)\s*=\s*["']([^"']*)["']""")

    private fun text(cerere: Request): String =
        Http.base.newCall(cerere).execute().use { r ->
            if (!r.isSuccessful) throw RuntimeException("HTTP ${r.code} la ${cerere.url}")
            r.body?.string().orEmpty()
        }

    private fun antete(sit: Sit, pagina: String, ua: String) = mapOf(
        "User-Agent" to ua, "Referer" to pagina, "Origin" to sit.baza,
    )

    /** `data-channel` + `data-gk` din butonul de redare. */
    private fun poarta(html: String): Pair<String, String> {
        for (e in ETICHETA.findAll(html).map { it.value }) {
            if (!e.contains("data-channel") || !e.contains("data-gk")) continue
            val a = ATRIBUT.findAll(e).associate { it.groupValues[1] to it.groupValues[2] }
            val c = a["data-channel"]; val g = a["data-gk"]
            if (!c.isNullOrEmpty() && !g.isNullOrEmpty()) return c to g.replace("&amp;", "&")
        }
        throw RuntimeException("butonul nu a dat cheia de redare (limită de cereri?)")
    }

    /** Biletul: `{base, pt, prefix, canal}`. `prefix` e calea INTREAGA („hash/hd"). */
    fun bilet(sit: Sit, pagina: String): JSONObject {
        val ua = RdsliveVid.ua()
        val h = antete(sit, pagina, ua)
        fun cerere(url: String, corp: FormBody? = null) = Request.Builder().url(url)
            .apply { if (corp != null) post(corp); h.forEach { (k, v) -> header(k, v) } }.build()

        text(cerere(pagina))
        val cuButon = text(cerere(pagina,
            FormBody.Builder().add(sit.actiunePornire, "1").build()))
        val (canal, gk) = poarta(cuButon)

        val json = JSONObject(text(cerere("${sit.baza}/wp-admin/admin-ajax.php",
            FormBody.Builder().add("action", sit.actiuneSursa).add("channel", canal)
                .add("gk", gk).add("vod", "").build())))
        if (!json.optBoolean("success")) {
            val cod = json.optJSONObject("data")?.optString("code").orEmpty()
            throw RuntimeException("biletul a fost refuzat${if (cod.isEmpty()) "" else " ($cod)"}")
        }
        val date = json.getJSONObject("data")
        val surse = date.optJSONArray("sources") ?: JSONArray()
        var prefix = ""
        for (i in 0 until surse.length()) {
            val s = surse.optJSONObject(i) ?: continue
            val v = s.optJSONArray("variants")
            if (s.optString("k") != "rds" || v == null || v.length() == 0) continue
            var ales = v.getJSONObject(0).optString("p")
            for (j in 0 until v.length()) {
                val o = v.optJSONObject(j) ?: continue
                if (o.optString("id") == "hd") { ales = o.optString("p"); break }
            }
            prefix = ales; break
        }
        if (prefix.isEmpty()) throw RuntimeException("biletul nu are variante")
        return JSONObject()
            .put("base", date.optString("base").trimEnd('/'))
            .put("pt", date.optString("pt"))
            .put("prefix", prefix)
            .put("canal", prefix.substringBefore("/"))
    }

    /**
     * Din bilet in flux redabil: `stream-token` cu legitimatia aparatului, apoi
     * asteptam sa se trezeasca fluxul.
     */
    fun flux(sit: Sit, pagina: String, vid: String): Rezolvator.Flux {
        val b = bilet(sit, pagina)
        val baza = b.getString("base")
        val prefix = b.getString("prefix")
        val ua = RdsliveVid.ua()
        val sursa = "$baza/$prefix/index.m3u8"

        val cerere = "$baza/stream-token?source=${cod(sursa)}&pt=${cod(b.getString("pt"))}" +
            "&vid=${cod(vid)}&native=1&wf=1"
        val t = JSONObject(text(Request.Builder().url(cerere)
            .apply { antete(sit, pagina, ua).forEach { (k, v) -> header(k, v) } }.build()))

        val eroare = t.optString("error")
        if (eroare == "verification_required" || eroare == "vid_revoked" || eroare == "vid_shared") {
            RdsliveVid.invalidate()
            throw RuntimeException("legitimația aparatului trebuie reînnoită")
        }
        if (eroare.isNotEmpty()) throw RuntimeException(eroare)

        val mod = t.optString("mode")
        val url = if (mod == "waf" || mod == "waf-path") t.optString("url")
        else {
            val tok = t.optString("token")
            if (tok.isEmpty()) throw RuntimeException("fără token (mod=$mod)")
            "$baza/media/$prefix/index.m3u8?v=${cod(tok)}"
        }
        if (!url.startsWith("https://")) throw RuntimeException("fără URL de redare")

        // Canalele mai putin urmarite pornesc la cerere: playlistul da 404 pana
        // se trezeste fluxul din amonte. Playerul lor asteapta pana la 90 s.
        val antetFlux = mapOf(
            "User-Agent" to ua, "Referer" to "${sit.baza}/", "Origin" to sit.baza)
        val limita = System.currentTimeMillis() + 60_000
        while (true) {
            val gata = runCatching {
                text(Request.Builder().url(url)
                    .apply { antetFlux.forEach { (k, v) -> header(k, v) } }.build())
                    .trimStart().startsWith("#EXTM3U")
            }.getOrDefault(false)
            if (gata) break
            if (System.currentTimeMillis() > limita) {
                throw RuntimeException("fluxul nu s-a trezit în 60 s")
            }
            Thread.sleep(1200)
        }
        return Rezolvator.Flux(url, antetFlux, hls = true)
    }

    private fun cod(v: String) = java.net.URLEncoder.encode(v, "UTF-8")
}
