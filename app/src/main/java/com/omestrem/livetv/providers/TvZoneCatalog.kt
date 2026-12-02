package com.omestrem.livetv.providers

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.text.Normalizer
import java.util.Locale

/** Merges TVZone into the existing TV guide without creating duplicate stations. */
object TvZoneCatalog {
    @JvmStatic
    fun merge(original: JSONArray, tvZone: JSONArray): JSONArray {
        val merged = JSONArray()
        val positions = HashMap<String, Int>()
        for (i in 0 until original.length()) {
            val item = original.optJSONObject(i) ?: continue
            try {
                val copy = JSONObject(item.toString())
                positions.putIfAbsent(key(copy.optString("name")), merged.length())
                merged.put(copy)
            } catch (_: Exception) {
            }
        }
        for (i in 0 until tvZone.length()) {
            val item = tvZone.optJSONObject(i) ?: continue
            if (!validPage(item.optString("tvZonePage"))) continue
            try {
                val channelKey = key(item.optString("name"))
                val match = positions[channelKey]
                if (match != null) {
                    merged.getJSONObject(match).put("tvZonePage", item.optString("tvZonePage"))
                } else {
                    val copy = JSONObject(item.toString())
                    copy.put("rdsPage", copy.optString("tvZonePage"))
                    copy.put("provider", "TVZone")
                    positions[channelKey] = merged.length()
                    merged.put(copy)
                }
            } catch (_: Exception) {
            }
        }
        return merged
    }

    @JvmStatic
    fun validPage(value: String?): Boolean = try {
        val url = URL(value)
        url.protocol == "https" && url.host.equals("www.tvzonehd.com", ignoreCase = true) &&
            url.port == -1 && url.userInfo == null && url.query == null && url.ref == null &&
            url.path.matches(Regex("/[a-zA-Z0-9_-]+/"))
    } catch (_: Exception) {
        false
    }

    private fun key(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFD)
        .replace(Regex("\\p{M}+"), "")
        .lowercase(Locale.ROOT)
        .replace(Regex("(?i)\\b(fhd|uhd|hd|ro)\\b"), "")
        .replace(Regex("[^a-z0-9]"), "")
}
