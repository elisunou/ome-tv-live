package com.omestrem.livetv.data

import android.content.Context

/**
 * Setarile aplicatiei, toate la un loc.
 *
 * Un singur fisier de preferinte si cate o functie de citit/scris pentru
 * fiecare: nimic altceva nu atinge `SharedPreferences`, deci se vede dintr-o
 * privire ce se tine minte intre porniri.
 */
object Setari {

    private const val FISIER = "setari"

    private fun pref(c: Context) =
        c.applicationContext.getSharedPreferences(FISIER, Context.MODE_PRIVATE)

    // ---- redare ----

    /**
     * Decodare software in loc de hardware.
     *
     * Pe boxurile cu drivere stricate decodorul hardware da imagine verde sau
     * cade de tot, iar software e singura cale sa mearga. Costa procesor, deci
     * nu e implicit.
     */
    fun decodareSoftware(c: Context) = pref(c).getBoolean("decodare_software", false)
    fun setDecodareSoftware(c: Context, v: Boolean) =
        pref(c).edit().putBoolean("decodare_software", v).apply()

    /** Cum umple imaginea ecranul. */
    enum class Imagine(val eticheta: String) {
        POTRIVIT("Potrivit"),   // tot cadrul se vede, cu bare daca e nevoie
        UMPLE("Umple"),         // intins pe tot ecranul, cu deformare
        ZOOM("Zoom"),           // marit si taiat, fara deformare
    }

    fun imagine(c: Context): Imagine =
        runCatching { Imagine.valueOf(pref(c).getString("imagine", null) ?: "") }
            .getOrDefault(Imagine.POTRIVIT)

    fun setImagine(c: Context, v: Imagine) =
        pref(c).edit().putString("imagine", v.name).apply()

    /**
     * Cat se incarca inainte de redare, in secunde.
     *
     * Pe linii slabe mai mult buffer taie intreruperile, dar intarzie pornirea
     * si schimbarea canalului. Plafonat: fara plafon, un buffer mare pe un
     * aparat cu putina memorie duce la OOM (vazut in Samus).
     */
    fun buffer(c: Context) = pref(c).getInt("buffer_sec", 8).coerceIn(2, 30)
    fun setBuffer(c: Context, secunde: Int) =
        pref(c).edit().putInt("buffer_sec", secunde.coerceIn(2, 30)).apply()

    // ---- furnizori ----

    /** Furnizorii de fluxuri, in ordinea implicita (cea dovedita cap-coada). */
    val FURNIZORI = listOf("tvzone", "rds", "antena", "iptvorg")

    fun numeFurnizor(f: String) = when (f) {
        "tvzone" -> "TVZone HD"
        "rds" -> "RDS Live"
        "antena" -> "Antena1 Live"
        "iptvorg" -> "iptv.org"
        "m3u" -> "Listele mele"
        else -> f
    }

    /**
     * Ordinea in care se incearca furnizorii la deschiderea unui canal.
     * Cei necunoscuti (adaugati mai tarziu) merg la coada, ca o setare veche
     * sa nu-i ascunda.
     */
    fun ordine(c: Context): List<String> {
        val salvat = pref(c).getString("ordine_furnizori", null)
            ?.split(",")?.filter { it in FURNIZORI } ?: emptyList()
        return salvat + FURNIZORI.filter { it !in salvat }
    }

    fun setOrdine(c: Context, ordine: List<String>) =
        pref(c).edit().putString("ordine_furnizori", ordine.joinToString(",")).apply()

    /** Mută un furnizor cu o poziție mai sus sau mai jos. */
    fun mutaFurnizor(c: Context, furnizor: String, susJos: Int) {
        val l = ordine(c).toMutableList()
        val i = l.indexOf(furnizor)
        val j = i + susJos
        if (i < 0 || j !in l.indices) return
        l[i] = l[j].also { l[j] = l[i] }
        setOrdine(c, l)
    }

    /**
     * Furnizorii opriti. Cand unul se strica, oprirea lui scuteste aplicatia
     * sa-l mai cheme la fiecare canal — altfel fiecare deschidere asteapta
     * degeaba termenul lui de raspuns.
     */
    fun oprite(c: Context): Set<String> =
        pref(c).getStringSet("furnizori_opriti", emptySet()).orEmpty()

    fun pornit(c: Context, furnizor: String) = furnizor !in oprite(c)

    fun setPornit(c: Context, furnizor: String, pornit: Boolean) {
        val l = oprite(c).toMutableSet()
        if (pornit) l -= furnizor else l += furnizor
        pref(c).edit().putStringSet("furnizori_opriti", l).apply()
    }

    /**
     * Sursele unui canal in ordinea aleasa, fara furnizorii opriti.
     *
     * Daca TOATE sursele sunt de la furnizori opriti, lista iese goala: canalul
     * nu se poate deschide, iar [Catalog] il ascunde cu totul — n-are rost sa
     * fie in grila un post pe care nu avem de la cine sa-l cerem.
     */
    fun ordoneaza(c: Context, surse: List<Catalog.Sursa>): List<Catalog.Sursa> {
        val ord = ordine(c)
        val opr = oprite(c)
        return surse.filter { it.furnizor !in opr }
            .sortedBy { ord.indexOf(it.furnizor).let { i -> if (i < 0) ord.size else i } }
    }

    // ---- curatenie ----

    /**
     * Sterge ce tine aplicatia pe aparat: ghidurile EPG parsate, catalogul
     * salvat si pozele. Listele proprii si favoritele NU se sterg — sunt date
     * ale utilizatorului, nu cache.
     *
     * Intoarce cati KB s-au eliberat.
     */
    fun golesteCache(c: Context): Long {
        val app = c.applicationContext
        var octeti = 0L
        fun sterge(f: java.io.File?) {
            f ?: return
            if (f.isDirectory) f.listFiles()?.forEach { sterge(it) }
            else { octeti += f.length(); f.delete() }
        }
        sterge(app.cacheDir)
        sterge(app.externalCacheDir)
        // catalogul si ghidurile tinute in memorie, ca urmatoarea citire sa
        // nu le ia din RAM si sa para ca stergerea n-a avut efect
        Catalog.invalideaza()
        XmltvEpg.uita()
        return octeti / 1024
    }
}
