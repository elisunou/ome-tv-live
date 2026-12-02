package com.omestrem.livetv.data

import android.content.Context
import com.omestrem.livetv.providers.IptvOrgCatalog
import org.json.JSONArray
import org.json.JSONObject

/**
 * Lista de canale, unificata din cei patru furnizori.
 *
 * Un "post" (ex. Acasa TV) poate exista la mai multi furnizori. Gruparea vine
 * din `assets/canale-unificate.json`, intretinut in repo-ul OmeStream: 120 de
 * grupuri, fiecare cu membrii lui (`rds:...`, `tvzone:...`, `antena:...`).
 * Canalele care nu sunt in niciun grup raman pe cont propriu.
 *
 * Fisierul e citit o singura data si tinut in memorie.
 */
object Catalog {

    /** O sursa concreta pentru un post: un furnizor si pagina lui. */
    data class Sursa(
        val furnizor: String,   // "rds" | "tvzone" | "antena" | "iptvorg"
        val id: String,         // "rds:tv-acasa-tv-hd"
        val pagina: String,     // URL-ul de pe care se rezolva fluxul
    )

    /** Un post, cu toate sursele lui. */
    data class Post(
        val id: String,
        val nume: String,
        val logo: String,
        val categorie: String,
        val surse: List<Sursa>,
        /** Ghid XMLTV propriu (listele M3U); gol la canalele furnizorilor. */
        val epgUrl: String = "",
        /** `tvg-id` din lista, pentru potrivirea in ghid. */
        val epgId: String = "",
    )

    @Volatile private var posturi: List<Post> = emptyList()

    /** Numele frumos al unei categorii, pentru bara laterala. */
    fun numeCategorie(id: String): String = when (id) {
        "generaliste" -> "Generaliste"
        "stiri" -> "Știri"
        "sport" -> "Sport"
        "filme" -> "Filme"
        "copii" -> "Copii"
        "documentare" -> "Documentare"
        "muzica" -> "Muzică"
        "regionale" -> "Regionale"
        "religioase" -> "Religioase"
        "diverse" -> "Diverse"
        else -> ListeM3u.numeCategorie(id).ifEmpty { id.replaceFirstChar { c -> c.uppercase() } }
    }

    /** Categoriile din bara laterala, in ordinea din aplicatie. */
    /** Categoriile fixe, ale furnizorilor. */
    private val CATEGORII_FIXE = listOf(
        "generaliste", "stiri", "sport", "filme", "copii",
        "documentare", "muzica", "regionale", "religioase", "diverse",
    )

    /**
     * Categoriile din bara laterala: cele fixe, apoi cate una pentru fiecare
     * lista proprie. Se citesc dupa [incarca], cand listele sunt deja aduse.
     */
    val CATEGORII: List<String> get() = CATEGORII_FIXE + ListeM3u.categorii()

    /**
     * Sigle completate de mana, pentru canalele pe care niciun furnizor nu le
     * acopera. Cheia e numele postului, normalizat. Sursa: baza iptv-org
     * (channels.json + logos.json), potrivita pe nume si verificata ca
     * raspunde 200 — doua intrari de pe wikia au fost inlocuite cu variante
     * de pe imgur, fiindca wikia refuza legarea directa (403).
     */
    private var completari: Map<String, String> = emptyMap()

    private fun normalizeaza(nume: String): String =
        java.text.Normalizer.normalize(nume, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .lowercase()
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    /** Forteaza recitirea la urmatorul [incarca] (dupa ce s-a schimbat o lista). */
    @Synchronized
    fun invalideaza() { posturi = emptyList() }

    @Synchronized
    fun incarca(context: Context): List<Post> {
        if (posturi.isNotEmpty()) return posturi
        val app = context.applicationContext

        val brute = HashMap<String, JSONObject>()   // id -> canal brut
        fun adauga(fisier: String, cheiePagina: String) {
            val text = runCatching { app.assets.open(fisier).bufferedReader().use { it.readText() } }
                .getOrNull() ?: return
            val arr = runCatching { JSONArray(text) }.getOrNull() ?: return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                if (id.isNotEmpty()) brute[id] = o.put("_pagina", o.optString(cheiePagina))
            }
        }
        adauga("rdslive-channels.json", "rdsPage")
        adauga("tvzone-channels.json", "tvZonePage")

        completari = runCatching {
            val text = app.assets.open("logo-completari.json").bufferedReader().use { it.readText() }
            val o = JSONObject(text)
            o.keys().asSequence().associate { normalizeaza(it) to o.optString(it) }
        }.getOrDefault(emptyMap())

        val grupuri = runCatching {
            val text = app.assets.open("canale-unificate.json").bufferedReader().use { it.readText() }
            JSONObject(text).optJSONArray("grupuri") ?: JSONArray()
        }.getOrDefault(JSONArray())

        // Perechi pe care fisierul de unificare nu le-a prins (diferente de
        // scriere: „Travel Mixt", „Angelius TV", „Parti Mix"). Verificate una
        // cate una: potrivirea automata pe asemanarea numelui le gaseste, dar
        // da si perechi false — „CNN International" cu „TVR International",
        // „Moldova TV" cu „Moldova 1" — deci nu se poate aplica oarba.
        runCatching {
            val text = app.assets.open("uniri-manuale.json").bufferedReader().use { it.readText() }
            val arr = JSONObject(text).optJSONArray("grupuri") ?: JSONArray()
            for (i in 0 until arr.length()) grupuri.put(arr.get(i))
        }

        val rezultat = ArrayList<Post>()
        val folosite = HashSet<String>()

        // 1. Posturile grupate: un card, mai multe surse.
        for (i in 0 until grupuri.length()) {
            val g = grupuri.optJSONObject(i) ?: continue
            val membri = g.optJSONArray("membri") ?: continue
            val surse = ArrayList<Sursa>()
            var logo = ""; var categorie = ""
            for (j in 0 until membri.length()) {
                val mid = membri.optString(j)
                folosite.add(mid)
                val furnizor = mid.substringBefore(":")
                val pagina = when (furnizor) {
                    "antena" -> g.optString("antena_page")
                    "rds" -> g.optString("_rds_page")
                    "tvzone" -> g.optString("_tvzone_page")
                    else -> ""
                }.ifEmpty { brute[mid]?.optString("_pagina").orEmpty() }
                if (pagina.isEmpty()) continue
                surse.add(Sursa(furnizor, mid, pagina))
                brute[mid]?.let {
                    // NU luam primul logo gasit: catalogul rdslive are la 95%
                    // din canale un SVG gol codat „data:" (marcajul lor de
                    // incarcare lenesa, prins de culegator in loc de sigla).
                    // Cum ordinea membrilor e rds -> tvzone -> antena, asa
                    // alegeam tocmai inlocuitorul gol, desi tvzone si antena
                    // au sigla buna pentru acelasi post. Un URL http bate
                    // orice „data:".
                    val l = it.optString("logo")
                    if (l.startsWith("http") && !logo.startsWith("http")) logo = l
                    else if (logo.isEmpty()) logo = l
                    if (categorie.isEmpty()) categorie = it.optString("category")
                }
            }
            if (surse.isEmpty()) continue
            if (!logo.startsWith("http")) {
                logo = completari[normalizeaza(g.optString("nume"))].orEmpty()
            }
            rezultat.add(Post(
                id = "grup:" + g.optString("nume"),
                nume = g.optString("nume"),
                logo = logo,
                categorie = g.optString("categorie").ifEmpty { categorie.ifEmpty { "diverse" } },
                surse = surse,
            ))
        }

        // 2. Canalele fara pereche: raman singure, cu o sursa.
        for ((id, o) in brute) {
            if (id in folosite) continue
            val pagina = o.optString("_pagina")
            if (pagina.isEmpty()) continue
            // Un „data:" gol nu e logo: mai bine niciunul, ca sa ramana numele
            // scris pe card.
            val logoSingur = o.optString("logo").takeIf { it.startsWith("http") }
                ?: completari[normalizeaza(o.optString("name"))].orEmpty()
            rezultat.add(Post(
                id = id,
                nume = o.optString("name"),
                logo = logoSingur,
                categorie = o.optString("category").ifEmpty { "diverse" },
                surse = listOf(Sursa(id.substringBefore(":"), id, pagina)),
            ))
        }

        // 3. iptv-org: fluxuri publice directe, fara bilet si fara poarta.
        //
        // Furnizorul exista in Setari si Rezolvator stie sa-l rezolve, dar
        // NICIO sursa nu purta eticheta „iptvorg": catalogul se construia doar
        // din rdslive, tvzone si antena. Deci iptv.org nu aducea nimic si nu
        // salva nimic — iar cu ceilalti trei opriti grila iesea goala
        // (semnalat de tester). Canalele care se potrivesc pe nume devin o
        // sursa in plus la postul care exista deja; restul intra ca posturi noi.
        IptvOrgCatalog.initialize(app)
        val indexPeNume = HashMap<String, Int>()
        for (i in rezultat.indices)
            indexPeNume.putIfAbsent(IptvOrgCatalog.key(rezultat[i].nume), i)
        val dinIptvOrg = IptvOrgCatalog.canale()
        for (i in 0 until dinIptvOrg.length()) {
            val o = dinIptvOrg.optJSONObject(i) ?: continue
            val id = o.optString("id")
            // Rezolvarea cere fluxul tot de la IptvOrgCatalog (pe `id`), ca sa
            // ia si antetele; url-ul de aici e doar primul flux al canalului.
            val url = o.optJSONArray("iptvOrgStreams")?.optJSONObject(0)
                ?.optString("url").orEmpty()
            if (id.isEmpty() || !url.startsWith("http")) continue
            val sursa = Sursa("iptvorg", id, url)
            val cheie = IptvOrgCatalog.key(o.optString("name"))
            val j = indexPeNume[cheie]
            if (j != null) {
                val p = rezultat[j]
                if (p.surse.none { it.furnizor == "iptvorg" }) rezultat[j] = p.copy(
                    surse = p.surse + sursa,
                    // Tot ce nu e „http" (inclusiv „data:"-ul gol din rdslive)
                    // se inlocuieste bucuros cu sigla din iptv-org.
                    logo = if (p.logo.startsWith("http")) p.logo else o.optString("logo"),
                    epgId = p.epgId.ifEmpty { o.optString("epgId") },
                )
            } else {
                indexPeNume[cheie] = rezultat.size
                rezultat.add(Post(
                    id = id,
                    nume = o.optString("name"),
                    logo = o.optString("logo").takeIf { it.startsWith("http") }
                        ?: completari[normalizeaza(o.optString("name"))].orEmpty(),
                    categorie = o.optString("category").ifEmpty { "diverse" },
                    surse = listOf(sursa),
                    epgId = o.optString("epgId"),
                ))
            }
        }

        // Canalele din listele proprii stau langa celelalte, sub categoria lor.
        rezultat.addAll(ListeM3u.canaleIncarcate())
        // Grila arata TOATE posturile, indiferent ce furnizori sunt opriti:
        // oprirea unui furnizor priveste doar obtinerea fluxului de la el
        // (vezi [Setari.ordoneaza]), nu ce se vede in lista. Inainte ascundeam
        // posturile ai caror furnizori erau toti opriti, si cu trei din patru
        // opriti grila iesea aproape goala — nu asta e intelesul setarii.
        posturi = rezultat.sortedBy { it.nume.lowercase() }
        return posturi
    }

    /** Filtrare pentru ecran: categorie goala = toate. */
    fun filtreaza(toate: List<Post>, categorie: String, cautare: String): List<Post> {
        val q = cautare.trim().lowercase()
        return toate.filter { p ->
            (categorie.isEmpty() || p.categorie == categorie) &&
                (q.isEmpty() || p.nume.lowercase().contains(q))
        }
    }
}
