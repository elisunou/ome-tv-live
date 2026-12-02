package com.omestrem.livetv.data

import com.omestrem.livetv.providers.AntenaLive
import org.json.JSONObject

/**
 * Programul „acum / urmeaza" pentru un post.
 *
 * Sursa e API-ul antena1.live (`/wp-json/a1/v1/now`), fiindca e singurul dintre
 * cei patru furnizori care publica program. Nu e o limitare mare: 117 din cele
 * 120 de grupuri din `canale-unificate.json` au si un membru antena, deci
 * programul apare si cand fluxul vine de la tvzonehd sau rdslive.
 *
 * Fara program, banda arata doar numele postului — nu un loc gol.
 */
object Epg {

    data class Emisiune(val titlu: String, val start: Long, val stop: Long)

    data class AcumUrmeaza(
        val acum: Emisiune?,
        val urmeaza: Emisiune?,
        /** Programul pe mai departe, pentru fila „Program". */
        val program: List<Emisiune> = emptyList(),
    ) {
        /** Cat s-a scurs din emisiunea curenta, 0..1; null daca nu stim. */
        val fractie: Float?
            get() {
                val a = acum ?: return null
                val durata = (a.stop - a.start).toFloat()
                if (durata <= 0f) return null
                val scurs = (System.currentTimeMillis() / 1000 - a.start).toFloat()
                return (scurs / durata).coerceIn(0f, 1f)
            }
    }

    /**
     * Programul dintr-un ghid XMLTV, pentru canalele din listele M3U.
     *
     * [XmltvEpg] potriveste dupa `tvg-id`, apoi dupa nume; are nevoie de un
     * [IptvStream], pe care il construim din post — doar campurile folosite la
     * potrivire conteaza.
     */
    private fun dinXmltv(post: Catalog.Post, cate: Int): AcumUrmeaza? {
        val stream = IptvStream(
            streamId = post.id, name = post.nume, icon = post.logo,
            categoryId = post.categorie, containerExt = "", kind = "live",
            epgChannelId = post.epgId,
        )
        val toate = runCatching {
            XmltvEpg.programe(post.epgUrl, stream, ListeM3u.epgIds(), ListeM3u.epgNume())
        }
            .getOrDefault(emptyList())
        if (toate.isEmpty()) return null
        val acum = System.currentTimeMillis() / 1000
        val curenta = toate.firstOrNull { acum >= it.start && acum < it.end }
        val urmatoare = toate.filter { it.start > acum }.sortedBy { it.start }.take(cate)
        val catre = { p: EpgProgram -> Emisiune(p.title, p.start, p.end) }
        if (curenta == null && urmatoare.isEmpty()) return null
        return AcumUrmeaza(
            acum = curenta?.let(catre),
            urmeaza = urmatoare.firstOrNull()?.let(catre),
            program = urmatoare.map(catre),
        )
    }

    private fun emisiune(o: JSONObject?): Emisiune? {
        if (o == null) return null
        val titlu = o.optString("title").ifEmpty { o.optString("t") }
        if (titlu.isEmpty()) return null
        return Emisiune(titlu, o.optLong("start"), o.optLong("stop", o.optLong("end")))
    }

    /**
     * Slugul antena al unui post, daca are.
     *
     * Aproape toate paginile sunt `/live-tv/<slug>/`, dar Antena 1 sta la
     * `/antena-1-live/` — singura exceptie din cele 117 grupuri cu antena, si
     * exact canalul pe care s-a vazut intai ca lipseste programul. API-ul vrea
     * `antena-1`, deci pentru paginile din afara lui `/live-tv/` taiem `-live`.
     */
    fun slugAntena(post: Catalog.Post): String? {
        val pagina = post.surse.firstOrNull { it.furnizor == "antena" }?.pagina ?: return null
        val ultim = pagina.trimEnd('/').substringAfterLast('/')
        if (ultim.isEmpty()) return null
        return if (pagina.contains("/live-tv/")) ultim else ultim.removeSuffix("-live")
    }

    /** Cheama pe un fir de fundal; `null` daca postul nu are program. */
    fun pentru(post: Catalog.Post, cate: Int = 12): AcumUrmeaza? {
        // Posturile din listele proprii au ghid XMLTV propriu.
        if (post.epgUrl.isNotEmpty()) return dinXmltv(post, cate)
        val slug = slugAntena(post) ?: return null
        val raspuns = runCatching { AntenaLive.acum(slug, cate) }.getOrNull() ?: return null
        val a = emisiune(raspuns.optJSONObject("now"))
        val lista = ArrayList<Emisiune>()
        val arr = raspuns.optJSONArray("next")
        if (arr != null) for (i in 0 until arr.length()) {
            emisiune(arr.optJSONObject(i))?.let { lista.add(it) }
        }
        return if (a == null && lista.isEmpty()) null
        else AcumUrmeaza(a, lista.firstOrNull(), lista)
    }
}
