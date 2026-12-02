package com.omestrem.livetv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Canalele favorite, ca JSON in SharedPreferences.
 *
 * Rescris fata de varianta din Samus: fara sincronizare pe server si fara
 * randurile de pe ecranul de start Android TV. Aplicatia nu vorbeste cu niciun
 * serviciu propriu, deci favoritele raman pe aparat.
 */
object FavoriteStore {

    private const val FISIER = "livetv"
    private const val CHEIE = "favorite"

    /** Un canal, redus la ce trebuie ca sa-l putem reafisa fara catalog. */
    data class Canal(
        val id: String,
        val nume: String,
        val logo: String = "",
        val furnizor: String = "",
        val categorie: String = "",
    )

    private fun prefs(c: Context) = c.getSharedPreferences(FISIER, Context.MODE_PRIVATE)

    fun toate(c: Context): List<Canal> = runCatching {
        val arr = JSONArray(prefs(c).getString(CHEIE, "[]"))
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            Canal(
                id = o.optString("id"),
                nume = o.optString("nume"),
                logo = o.optString("logo"),
                furnizor = o.optString("furnizor"),
                categorie = o.optString("categorie"),
            )
        }.filter { it.id.isNotEmpty() }
    }.getOrDefault(emptyList())

    fun contine(c: Context, id: String): Boolean = toate(c).any { it.id == id }

    private fun scrie(c: Context, lista: List<Canal>) {
        val arr = JSONArray()
        lista.forEach {
            arr.put(JSONObject().apply {
                put("id", it.id); put("nume", it.nume); put("logo", it.logo)
                put("furnizor", it.furnizor); put("categorie", it.categorie)
            })
        }
        prefs(c).edit().putString(CHEIE, arr.toString()).apply()
    }

    fun adauga(c: Context, canal: Canal) {
        if (canal.id.isEmpty() || contine(c, canal.id)) return
        scrie(c, toate(c) + canal)
    }

    fun scoate(c: Context, id: String) = scrie(c, toate(c).filterNot { it.id == id })

    /** Comuta si intoarce starea noua (true = acum e favorit). */
    fun comuta(c: Context, canal: Canal): Boolean =
        if (contine(c, canal.id)) { scoate(c, canal.id); false }
        else { adauga(c, canal); true }
}
