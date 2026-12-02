package com.omestrem.livetv.data

import android.util.Log
import android.util.Xml
import com.omestrem.livetv.net.Http
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/**
 * Ghidul XMLTV al unei liste M3U (`url-tvg`, sau `/xmltv/` la TVHeadend).
 *
 * Fișierele pot avea zeci de MB, deci se citesc pe flux și se păstrează doar
 * programele de la -6 h la +36 h, pentru posturile listei. Un ghid descărcat
 * ține [VALABIL_MS]; cererile simultane pentru același ghid îl așteaptă pe primul.
 */
object XmltvEpg {
    private const val TAG = "XmltvEpg"
    /**
     * Cat tinem un ghid adus cu succes. Un XMLTV acopera de obicei cel putin o
     * zi, deci nu are rost sa-l descarcam mai des — sunt fisiere mari si
     * comprimate, iar pe un aparat TV prima aducere dureaza.
     */
    private const val VALABIL_MS = 24 * 3600_000L

    /**
     * Cat tinem minte un ESEC. Deliberat scurt: un ghid picat trebuie
     * reincercat in aceeasi zi, nu peste 24 de ore. Fara el, o pana de zece
     * minute la furnizor ar lasa lista fara program pana a doua zi.
     */
    private const val ESEC_MS = 15 * 60_000L

    private class Ghid(val cand: Long, val programe: Map<String, List<EpgProgram>>, val dupaNume: Map<String, String>)

    private val ghiduri = java.util.concurrent.ConcurrentHashMap<String, Ghid>()

    /**
     * Creste de fiecare data cand un ghid termina de incarcat. Interfata il
     * priveste si cere programul din nou, ca el sa apara cand e gata, fara ca
     * lista de posturi sa fi asteptat.
     */
    private val gataIntern = kotlinx.coroutines.flow.MutableStateFlow(0)
    val gata: kotlinx.coroutines.flow.StateFlow<Int> get() = gataIntern

    /** Ghidurile care se aduc chiar acum, ca sa nu pornim de doua ori acelasi. */
    private val inLucru = java.util.Collections.newSetFromMap(
        java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    )
    private val lacate = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private val client by lazy {
        Http.base.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    /** Programele postului, după `tvg-id`, apoi după nume (TVHeadend pune id-uri numerice). */
    fun programe(
        epgUrl: String,
        stream: IptvStream,
        /**
         * Canalele care ne intereseaza: `tvg-id`-urile si numele din listele
         * utilizatorului. Fara ele am tine in memorie tot ghidul — cel din
         * lista de proba are 3.214 canale si 758.883 de programe, 440 MB
         * necomprimat, din care ne trebuie sub o cincime.
         */
        idsNecesare: Set<String> = emptySet(),
        numeNecesare: Set<String> = emptySet(),
    ): List<EpgProgram> {
        val numeN = numeNecesare.map { cheieNume(it) }.toSet()
        // NU se asteapta aici: un ghid mare cere minute de procesor, iar pana
        // atunci lista de posturi trebuie sa se vada. Daca nu-l avem, pornim
        // aducerea in fundal si raspundem „inca nimic"; cand termina, creste
        // [gata] si interfata intreaba din nou.
        val g = dinCache(epgUrl) ?: run { adu(epgUrl, idsNecesare, numeN); return emptyList() }
        if (g.programe.isEmpty()) return emptyList()
        val id = stream.epgChannelId
        g.programe[id]?.let { return it }
        val dupaNume = g.dupaNume[cheieNume(stream.name)] ?: g.dupaNume[cheieNume(id)] ?: return emptyList()
        return g.programe[dupaNume].orEmpty()
    }

    /** Cat e valabil ce avem deja: o zi la succes, un sfert de ora la esec. */
    private fun proaspat(g: Ghid): Boolean {
        val prag = if (g.programe.isEmpty()) ESEC_MS else VALABIL_MS
        return System.currentTimeMillis() - g.cand < prag
    }

    /** Ghidul din memorie sau de pe disc, fara sa atinga reteaua. */
    private fun dinCache(url: String): Ghid? {
        ghiduri[url]?.let { if (proaspat(it)) return it }
        dePeDisc(url)?.let { ghiduri[url] = it; return it }
        return null
    }

    /** Porneste aducerea in fundal, o singura data per ghid. */
    private fun adu(url: String, ids: Set<String>, nume: Set<String>) {
        if (!inLucru.add(url)) return
        Thread {
            try {
                ghid(url, ids, nume)
            } finally {
                inLucru.remove(url)
                gataIntern.value = gataIntern.value + 1
            }
        }.apply {
            isDaemon = true
            // Prioritate mica: parsarea unui ghid mare nu trebuie sa concureze
            // cu redarea sau cu derularea listei.
            priority = Thread.MIN_PRIORITY
            name = "ghid-epg"
        }.start()
    }

    private fun ghid(
        url: String,
        ids: Set<String> = emptySet(),
        nume: Set<String> = emptySet(),
    ): Ghid? = synchronized(lacate.getOrPut(url) { Any() }) {
        // Pe disc inainte de retea: un ghid mare costa minute de procesor la
        // parsare (cel din lista de proba, 440 MB necomprimat, tine un Fire
        // Cube ocupat minute intregi). Fara pasul asta, cele 24 de ore ar fi
        // doar in memorie si s-ar pierde la fiecare pornire a aplicatiei.
        dinCache(url)?.let { return it }
        val nou = runCatching { descarca(url, ids, nume) }.onFailure {
            Log.w(TAG, "ghid ${url.replace(Regex("//[^/@]*@"), "//")}: ${it.message}")
        }.getOrNull()
        // Și eșecul se ține minte (gol), ca un ghid mort să nu fie cerut la fiecare post.
        val g = nou ?: Ghid(System.currentTimeMillis(), emptyMap(), emptyMap())
        ghiduri[url] = g
        if (g.programe.isNotEmpty()) peDisc(url, g)
        return g.takeIf { it.programe.isNotEmpty() }
    }

    private fun descarca(url: String, ids: Set<String>, nume: Set<String>): Ghid {
        val parsed = url.toHttpUrlOrNull() ?: error("adresă invalidă")
        val b = Request.Builder().header("User-Agent", "VLC/3.0.20 LibVLC/3.0.20")
        if (parsed.username.isNotEmpty()) {
            b.url(parsed.newBuilder().username("").password("").build())
                .header("Authorization", Credentials.basic(parsed.username, parsed.password))
        } else b.url(parsed)
        client.newCall(b.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val corp = BufferedInputStream(resp.body?.byteStream() ?: error("fără corp"))
            corp.mark(2)
            val gz = corp.read() == 0x1f && corp.read() == 0x8b
            corp.reset()
            return citeste(if (gz) GZIPInputStream(corp) else corp, ids, nume)
        }
    }

    private fun citeste(input: InputStream, ids: Set<String>, nume: Set<String>): Ghid {
        val acum = System.currentTimeMillis() / 1000
        val dela = acum - 6 * 3600
        val panaLa = acum + 36 * 3600
        val programe = HashMap<String, MutableList<EpgProgram>>()
        val dupaNume = HashMap<String, String>()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(input, null)
        // Canalele pe care le pastram: cele cerute, plus cele al caror nume
        // afisat se potriveste cu un canal de-al nostru (furnizorii pun des
        // id-uri numerice care nu se regasesc nicaieri).
        val dorite = HashSet<String>()
        val filtram = ids.isNotEmpty() || nume.isNotEmpty()
        var canal: String? = null
        var prog: Triple<String, Long, Long>? = null
        var titlu = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            when (ev) {
                XmlPullParser.START_TAG -> when (p.name) {
                    "channel" -> {
                        canal = p.getAttributeValue(null, "id")
                        canal?.let { if (it in ids) dorite += it }
                    }
                    "display-name" -> canal?.let { id ->
                        val numeAfisat = p.nextText().trim()
                        if (numeAfisat.isNotEmpty()) {
                            val cheie = cheieNume(numeAfisat)
                            dupaNume.putIfAbsent(cheie, id)
                            if (cheie in nume) dorite += id
                        }
                    }
                    "programme" -> {
                        val start = timp(p.getAttributeValue(null, "start"))
                        val stop = timp(p.getAttributeValue(null, "stop"))
                        val id = p.getAttributeValue(null, "channel")
                        val vrem = !filtram || (id != null && id in dorite)
                        prog = if (vrem && id != null && start != null && stop != null &&
                            stop > dela && start < panaLa) Triple(id, start, stop) else null
                        titlu = ""
                    }
                    "title" -> if (prog != null && titlu.isEmpty()) titlu = p.nextText().trim()
                    // „desc" se sare dinadins: nu o afisam nicaieri, iar pe un
                    // ghid mare descrierile sunt partea cea mai grea.
                }
                XmlPullParser.END_TAG -> when (p.name) {
                    "channel" -> canal = null
                    "programme" -> {
                        prog?.let { (id, start, stop) ->
                            if (titlu.isNotEmpty()) programe.getOrPut(id) { mutableListOf() } +=
                                EpgProgram(titlu, "", start, stop)
                        }
                        prog = null
                    }
                }
            }
            ev = p.next()
        }
        programe.values.forEach { it.sortBy { x -> x.start } }
        Log.i(TAG, "ghid: ${programe.size} posturi, ${programe.values.sumOf { it.size }} programe")
        return Ghid(System.currentTimeMillis(), programe, dupaNume)
    }

    /** „20261018193000 +0200” → secunde UTC. */
    private fun timp(v: String?): Long? {
        if (v.isNullOrBlank()) return null
        val t = v.trim()
        return runCatching {
            val f = if (t.length > 14) SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
                else SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            f.parse(if (t.length > 14) t.take(14) + " " + t.substring(14).trim() else t.take(14))!!.time / 1000
        }.getOrNull()
    }

    /** Uita ghidurile din memorie (dupa golirea cache-ului). */
    fun uita() {
        ghiduri.clear()
        gataIntern.value = gataIntern.value + 1
    }

    // ---- ghidul parsat, tinut pe disc ----

    private fun fisier(url: String): java.io.File? =
        com.omestrem.livetv.App.dosarCache?.let {
            java.io.File(it, "ghid-" + url.hashCode() + ".json")
        }

    /** Ghidul deja filtrat, scris compact: zeci de mii de intrari, nu milioane. */
    private fun peDisc(url: String, g: Ghid) {
        val f = fisier(url) ?: return
        runCatching {
            val o = org.json.JSONObject()
            o.put("cand", g.cand)
            val pr = org.json.JSONObject()
            for ((id, lista) in g.programe) {
                val a = org.json.JSONArray()
                for (e in lista) a.put(
                    org.json.JSONArray().put(e.title).put(e.start).put(e.end)
                )
                pr.put(id, a)
            }
            o.put("programe", pr)
            val nm = org.json.JSONObject()
            for ((k, v) in g.dupaNume) nm.put(k, v)
            o.put("dupaNume", nm)
            f.writeText(o.toString())
            Log.i(TAG, "ghid pe disc: ${f.length() / 1024} KB")
        }.onFailure { Log.w(TAG, "scriere ghid: ${it.message}") }
    }

    private fun dePeDisc(url: String): Ghid? {
        val f = fisier(url)?.takeIf { it.isFile } ?: return null
        return runCatching {
            val o = org.json.JSONObject(f.readText())
            val cand = o.getLong("cand")
            if (System.currentTimeMillis() - cand >= VALABIL_MS) {
                f.delete(); return null
            }
            val pr = o.getJSONObject("programe")
            val programe = HashMap<String, List<EpgProgram>>()
            for (id in pr.keys()) {
                val a = pr.getJSONArray(id)
                programe[id] = (0 until a.length()).map { i ->
                    val e = a.getJSONArray(i)
                    EpgProgram(e.getString(0), "", e.getLong(1), e.getLong(2))
                }
            }
            val nm = o.getJSONObject("dupaNume")
            val dupaNume = HashMap<String, String>()
            for (k in nm.keys()) dupaNume[k] = nm.getString(k)
            Log.i(TAG, "ghid de pe disc: ${programe.size} posturi")
            Ghid(cand, programe, dupaNume)
        }.onFailure { f.delete() }.getOrNull()
    }

    private fun cheieNume(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("\\b(hd|fhd|uhd|sd|4k)\\b"), "")
            .replace(Regex("[^a-z0-9]"), "")
}
