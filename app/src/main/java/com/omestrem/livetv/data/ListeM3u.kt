package com.omestrem.livetv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Listele M3U adaugate de utilizator.
 *
 * Se tin in SharedPreferences ca JSON: doar numele si adresa, nu si canalele —
 * acelea se aduc de la fiecare pornire, fiindca listele se schimba la furnizor.
 * Canalele aduse raman in memorie cat traieste aplicatia.
 *
 * O lista proasta (adresa gresita, server picat) NU trebuie sa impiedice
 * pornirea: orice esec lasa lista fara canale si atat.
 */
object ListeM3u {

    private const val FISIER = "liste_m3u"
    private const val CHEIE = "liste"

    /**
     * Fiecare lista isi are categoria ei in bara laterala, cu numele ei — nu
     * toate la gramada sub „Listele mele". Id-ul e stabil, derivat din adresa.
     */
    fun categorieA(lista: Lista) = "m3u:" + lista.url.hashCode()

    /** Prefixul care deosebeste categoriile listelor de cele fixe. */
    const val PREFIX = "m3u:"

    /**
     * O lista salvata. `url` poate fi `http(s)://…` sau un `content://…` ales
     * din fisierele aparatului; `epg` e optional.
     */
    data class Lista(val nume: String, val url: String, val epg: String = "")

    /**
     * Fisier de pe aparat. `content://` vine din alegerea de documente a
     * sistemului; `file://` e acceptat si el, ca o lista pusa direct in
     * folderul aplicatiei sa poata fi incarcata (util si la probe).
     */
    fun eLocala(url: String) =
        url.startsWith("content://") || url.startsWith("file://")

    @Volatile private var canale: List<Catalog.Post> = emptyList()
    /** id de categorie -> numele listei, pentru bara laterala. */
    @Volatile private var numeCategorii: Map<String, String> = emptyMap()

    private fun prefs(c: Context) = c.getSharedPreferences(FISIER, Context.MODE_PRIVATE)

    fun toate(c: Context): List<Lista> = runCatching {
        val arr = JSONArray(prefs(c).getString(CHEIE, "[]"))
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("url")
            if (u.isBlank()) null
            else Lista(o.optString("nume").ifBlank { numeDinUrl(u) }, u, o.optString("epg"))
        }
    }.getOrDefault(emptyList())

    private fun scrie(c: Context, liste: List<Lista>) {
        val arr = JSONArray()
        liste.forEach {
            arr.put(JSONObject().put("nume", it.nume).put("url", it.url).put("epg", it.epg))
        }
        prefs(c).edit().putString(CHEIE, arr.toString()).apply()
    }

    fun adauga(c: Context, nume: String, url: String, epg: String = "") {
        val u = url.trim()
        if (!u.startsWith("http") && !eLocala(u)) return
        val liste = toate(c).filterNot { it.url == u }
        scrie(c, liste + Lista(nume.trim().ifBlank { numeDinUrl(u) }, u, epg.trim()))
    }

    fun scoate(c: Context, url: String) = scrie(c, toate(c).filterNot { it.url == url })

    /** Numele implicit: gazda adresei, cand utilizatorul n-a dat unul. */
    private fun numeDinUrl(url: String): String = when {
        eLocala(url) -> "Listă din fișier"
        else -> runCatching { java.net.URL(url).host }.getOrNull().orEmpty().ifBlank { "Lista mea" }
    }

    /**
     * Aduce canalele din toate listele. Se cheama pe un fir de fundal.
     * Rezultatul se tine in memorie si se intoarce si de [canaleIncarcate].
     */
    fun incarca(c: Context): List<Catalog.Post> {
        val iesire = ArrayList<Catalog.Post>()
        val nume = LinkedHashMap<String, String>()
        for (lista in toate(c)) {
            nume[categorieA(lista)] = lista.nume
            // Fisier de pe aparat vs adresa din retea: continutul se citeste
            // altfel, dar parsarea e aceeasi.
            val pereche = runCatching {
                if (eLocala(lista.url)) {
                    val text = c.contentResolver.openInputStream(android.net.Uri.parse(lista.url))
                        ?.bufferedReader()?.use { it.readText() }
                    text?.let { M3uParser.parse(it) }
                } else {
                    M3uParser.fetchAndParse(lista.url)
                }
            }.getOrNull()
            val (antet, fluxuri) = pereche ?: continue
            // Ghidul: cel dat de utilizator are intaietate; altfel cel din
            // antetul listei (`x-tvg-url`), pe care multi furnizori il pun.
            val ghid = lista.epg.ifBlank { antet.epgUrl.orEmpty() }
            for (f in fluxuri) {
                val url = f.directUrl
                if (url.isBlank()) continue
                iesire.add(
                    Catalog.Post(
                        id = "m3u:" + lista.url.hashCode() + ":" + f.streamId,
                        nume = f.name,
                        logo = f.icon.takeIf { it.startsWith("http") }.orEmpty(),
                        categorie = categorieA(lista),
                        surse = listOf(Catalog.Sursa("m3u", "m3u:" + f.streamId, url)),
                        epgUrl = ghid,
                        epgId = f.epgChannelId,
                    )
                )
            }
        }
        canale = iesire
        numeCategorii = nume
        return iesire
    }

    fun canaleIncarcate(): List<Catalog.Post> = canale

    /**
     * `tvg-id`-urile si numele canalelor din listele proprii, ca [XmltvEpg] sa
     * tina in memorie doar partea de ghid care ne trebuie.
     */
    fun epgIds(): Set<String> = canale.mapNotNullTo(HashSet()) { it.epgId.ifEmpty { null } }
    fun epgNume(): Set<String> = canale.mapTo(HashSet()) { it.nume }

    /** Categoriile listelor, in ordinea in care au fost adaugate. */
    fun categorii(): List<String> = numeCategorii.keys.toList()

    /** Numele listei pentru o categorie de-a ei; gol daca nu e a noastra. */
    fun numeCategorie(id: String): String = numeCategorii[id].orEmpty()
}
