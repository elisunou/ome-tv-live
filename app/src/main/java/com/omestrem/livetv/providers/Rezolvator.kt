package com.omestrem.livetv.providers

import android.content.Context
import com.omestrem.livetv.data.Catalog
import com.omestrem.livetv.data.Setari

/**
 * Transforma o sursa de canal intr-un flux redabil.
 *
 * Fiecare furnizor are reteta lui. Ce e gata si dovedit pe aparat e marcat ca
 * atare; restul intorc o eroare limpede, ca utilizatorul sa stie ce se intampla
 * si noi sa stim ce mai avem de scris.
 */
object Rezolvator {

    /** Un flux gata de dat in player. */
    data class Flux(
        val url: String,
        val antete: Map<String, String>,
        /** `true` cand stim ca e HLS chiar daca URL-ul nu se termina in `.m3u8`. */
        val hls: Boolean,
    )

    class NeimplementatInca(furnizor: String) :
        RuntimeException("Sursa „$furnizor” nu e inca legata in aplicatia noua.")

    class FurnizorCazut(furnizor: String, motiv: String) :
        RuntimeException("$furnizor: $motiv")

    /**
     * Rezolva prima sursa care merge, in ordinea aleasa de utilizator
     * ([Setari.ordine]); implicit tvzonehd primul, fiind cel dovedit cap-coada.
     *
     * [context] lipseste doar in probe; fara el se foloseste ordinea implicita
     * si nu se opreste nimic.
     */
    @JvmStatic
    @JvmOverloads
    fun rezolva(surse: List<Catalog.Sursa>, context: Context? = null): Flux {
        // Un furnizor oprit nu se mai cheama deloc: cand e cazut, altfel
        // fiecare deschidere de canal ar astepta degeaba termenul lui.
        val ordonate = context?.let { Setari.ordoneaza(it, surse) } ?: surse
        var ultima: Exception? = null
        for (s in ordonate) {
            try {
                return rezolvaUna(s)
            } catch (e: Exception) {
                ultima = e
            }
        }
        throw ultima ?: RuntimeException("Canalul nu are nicio sursa.")
    }

    /**
     * Daca furnizorul are reteta scrisa. Ecranul de redare o foloseste ca sa
     * porneasca pe o sursa care chiar merge: multe posturi au rdslive primul
     * in grup, iar acela inca nu e legat local.
     */
    @JvmStatic
    fun stieSaRezolve(furnizor: String): Boolean = when (furnizor) {
        "tvzone", "iptvorg", "m3u" -> true
        // Au nevoie de legitimatia aparatului, obtinuta in fundal la pornire.
        // Si fara vid: Redare asteapta asocierea inainte sa ceara fluxul.
        // Altfel, in primele ~20 s de la pornire canalele astea pareau ca n-au
        // nicio sursa, desi aveau.
        "antena", "rds" -> true
        else -> false
    }

    private const val UA_IMPLICIT =
        "Mozilla/5.0 (Linux; Android 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/138.0 Safari/537.36"

    private val SIT_ANTENA = BackendRds.Sit("https://antena1.live", "a1_play", "a1_src")
    private val SIT_RDSLIVE = BackendRds.Sit("https://rdslive.net", "rds_play", "rds_up_src")

    private fun vidSauEroare(nume: String): String =
        com.omestrem.livetv.data.RdsliveVid.cached()
            ?: throw FurnizorCazut(nume, "aparatul nu e încă asociat (se face la pornire)")

    private fun rezolvaUna(sursa: Catalog.Sursa): Flux = when (sursa.furnizor) {

        // Dovedit pe Fire Cube: pagina -> _slug + _pageToken -> POST stream.php
        // -> master playlist HLS. Playlistul vine pe o cale `.htm`, deci tipul
        // trebuie declarat explicit, altfel ExoPlayer il ia drept fisier progresiv.
        "tvzone" -> Flux(
            url = TvZoneResolver.resolve(sursa.pagina),
            antete = mapOf(
                "User-Agent" to TvZoneResolver.userAgent(),
                "Referer" to "https://www.tvzonehd.com/",
                "Origin" to "https://www.tvzonehd.com",
            ),
            hls = true,
        )

        // Bilet (3 cereri, fara browser) -> stream-token cu legitimatia
        // aparatului. Gazda vine din bilet, nu din cod: pe 30 nov 2026 s-a
        // mutat de pe stream.rd-s.live pe stream.rdslive.me.
        "antena" -> BackendRds.flux(SIT_ANTENA, sursa.pagina, vidSauEroare("antena1live"))

        // Acelasi lant ca antena, doar cu alte nume de actiuni. Prima
        // incercare folosise `rds_np_src`, care e endpointul de VOD si
        // raspunde 403; cel bun e `rds_up_src`, precedat de `rds_play=1`.
        //
        // ATENTIE, ca sa nu se citeasca gresit: rdslive.net ARE Turnstile, si
        // WebView-ul ramane necesar — dar O SINGURA DATA, pentru legitimatia
        // aparatului (vid), nu la fiecare redare. Cu un vid valid in mana,
        // biletul si `stream-token` merg cu HTTP curat. Vezi [RdsliveVid]
        // (poarta) si [RdslivePair] (imperecherea de ~28 de zile, care are si
        // ea un Turnstile la confirmare).
        "rds" -> BackendRds.flux(SIT_RDSLIVE, sursa.pagina, vidSauEroare("rdslive"))

        // iptv-org da URL-ul direct in lista M3U, fara bilet si fara poarta.
        // Antetele (Referer/User-Agent) vin tot din lista, cand sunt cerute.
        "iptvorg" -> {
            val j = IptvOrgCatalog.playable(sursa.id)
                ?: throw RuntimeException("IPTV.org: canalul nu mai e în listă")
            val url = j.optString("url")
            if (!url.startsWith("http")) throw RuntimeException("IPTV.org: fără URL")
            val h = HashMap<String, String>()
            j.optJSONObject("headers")?.let { o ->
                o.keys().forEach { k -> h[k] = o.optString(k) }
            }
            if (!h.containsKey("User-Agent")) h["User-Agent"] = UA_IMPLICIT
            Flux(url, h, hls = url.contains(".m3u8", ignoreCase = true))
        }

        // Listele proprii: URL-ul e chiar in lista, nu se rezolva nimic.
        "m3u" -> Flux(
            url = sursa.pagina,
            antete = mapOf("User-Agent" to UA_IMPLICIT),
            hls = sursa.pagina.contains(".m3u8", ignoreCase = true),
        )

        else -> throw NeimplementatInca(sursa.furnizor)
    }
}
