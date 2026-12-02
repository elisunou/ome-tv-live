package com.omestrem.livetv.providers

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.Executors
import java.util.regex.Pattern

/** Page URLs only. Stream credentials are never cached or bundled. */
internal object RdsLiveCatalog {
    const val CATEGORY = "__rdslive__"
    @JvmField val GENRES = arrayOf("generaliste", "stiri", "sport", "filme", "copii",
        "documentare", "muzica", "regionale", "religioase", "diverse")
    private val work = Executors.newSingleThreadExecutor()
    private const val CACHE_PREFS = "ome_stream_rds_catalog"
    private const val REFRESH_MS = 6 * 60 * 60 * 1000L
    private const val RETRY_MS = 30 * 60 * 1000L
    @Volatile private var snapshot = JSONArray()
    @Volatile private var tvZoneSnapshot = JSONArray()
    private var refreshing = false

    @JvmStatic fun initialize(context: Context) {
        val app = context.applicationContext
        if (snapshot.length() == 0) {
            try { app.assets.open("rdslive-channels.json").use { snapshot = JSONArray(read(it)) } }
            catch (_: Exception) { }
            try {
                app.assets.open("tvzone-channels.json").use { tvZoneSnapshot = JSONArray(read(it)) }
                snapshot = TvZoneCatalog.merge(snapshot, tvZoneSnapshot)
            } catch (_: Exception) { }
            // Channel names, page URLs and logo URLs are stable catalogue data.
            // Never persist viewer IDs, cookies, stream URLs or expiring tokens.
            try {
                val saved = app.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
                    .getString("channels", null)
                if (saved != null) {
                    val cached = JSONArray(saved)
                    if (cached.length() >= 90) snapshot = TvZoneCatalog.merge(cached, tvZoneSnapshot)
                }
            } catch (_: Exception) { }
        }
        val prefs = app.getSharedPreferences(CACHE_PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("updated_at", 0) < REFRESH_MS ||
            now - prefs.getLong("attempted_at", 0) < RETRY_MS) return
        synchronized(this) {
            if (refreshing) return
            refreshing = true
        }
        work.execute {
            var connection: HttpURLConnection? = null
            try {
                prefs.edit().putLong("attempted_at", System.currentTimeMillis()).apply()
                connection = URL("https://rdslive.net/canale-tv-gratis/")
                    .openConnection() as HttpURLConnection
                connection.connectTimeout = 10_000
                connection.readTimeout = 15_000
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 OmeStreamCatalog/1")
                if (connection.responseCode == 200) {
                    val fresh = parse(read(connection.inputStream))
                    // A challenge/error page must never replace the bundled catalogue.
                    if (fresh.length() >= 90) {
                        snapshot = TvZoneCatalog.merge(fresh, tvZoneSnapshot)
                        prefs.edit().putString("channels", fresh.toString())
                            .putLong("updated_at", System.currentTimeMillis()).apply()
                    }
                }
            } catch (_: Exception) {
                // The bundled catalogue remains usable when the site is offline.
            } finally {
                connection?.disconnect()
                synchronized(this) { refreshing = false }
            }
        }
    }

    @JvmStatic fun parse(html: String): JSONArray {
        val result = JSONArray()
        val seen = HashSet<String>()
        val articles = Pattern.compile("<article\\b([^>]*)>(.*?)</article>",
            Pattern.DOTALL or Pattern.CASE_INSENSITIVE).matcher(html)
        while (articles.find()) {
            val attrs = articles.group(1).orEmpty()
            val body = articles.group(2).orEmpty()
            val name = displayName(attr(attrs, "data-title"))
            val category = attr(attrs, "data-cats").replace("tv-", "")
                .split(Regex("\\s+"))[0]
            val link = Pattern.compile("<a\\b[^>]*href=[\"']([^\"']+)[\"']",
                Pattern.CASE_INSENSITIVE).matcher(body)
            if (name.isEmpty() || !link.find()) continue
            val page = Html.fromHtml(link.group(1).orEmpty(), 0).toString()
            if (!validPage(page) || !seen.add(page)) continue
            val image = Pattern.compile("<img\\b([^>]*)>",
                Pattern.CASE_INSENSITIVE).matcher(body)
            var logo = ""
            if (image.find()) {
                logo = attr(image.group(1).orEmpty(), "data-lazy-src")
                if (logo.isEmpty()) logo = attr(image.group(1).orEmpty(), "src")
                if (!logo.startsWith("https://rdslive.net/")) logo = ""
            }
            val slug = URL(page).path.replace(Regex("^/|/$"), "")
            result.put(JSONObject().put("id", "rds:$slug").put("name", name)
                .put("category", category).put("logo", logo).put("rdsPage", page)
                .put("provider", "RDSLive"))
        }
        return result
    }

    @JvmStatic fun validPage(value: String?): Boolean {
        if (value == null) return false
        return try {
            val url = URL(value)
            TvZoneCatalog.validPage(value) ||
                (url.protocol == "https" && url.host.equals("rdslive.net", true)
                    && url.port == -1 && url.userInfo == null && url.query == null
                    && url.ref == null && url.path.matches(Regex("/[a-zA-Z0-9_-]+/")))
        } catch (_: Exception) { false }
    }

    @JvmStatic fun displayName(name: String): String = name.replace(
        Regex("(?i)\\s*[–—]\\s*[^\\r\\n]*(?:rdslive(?:\\.net)?|program tv online)[^\\r\\n]*$"),
        "").trim()

    @JvmStatic fun channels(category: String?, query: String?): JSONArray {
        val output = JSONArray()
        val current = snapshot
        val needle = query.orEmpty().trim().lowercase(Locale.ROOT)
        for (i in 0 until current.length()) {
            val item = current.optJSONObject(i) ?: continue
            if (!category.isNullOrEmpty() && category != CATEGORY
                && category != item.optString("category")) continue
            if (!item.optString("name").lowercase(Locale.ROOT).contains(needle)) continue
            output.put(item)
        }
        return output
    }

    @JvmStatic fun channels(category: String?, query: String?, callback: Callback) {
        try {
            val result = JSONObject().put("items", channels(category, query))
            Handler(Looper.getMainLooper()).post { callback.done(result, null) }
        } catch (error: Exception) { callback.done(null, error) }
    }

    private fun attr(text: String, name: String): String {
        val match = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) +
            "\\s*=\\s*[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE).matcher(text)
        return if (match.find()) Html.fromHtml(match.group(1).orEmpty(), 0).toString() else ""
    }

    private fun read(input: InputStream): String = input.use { stream ->
        val output = ByteArrayOutputStream()
        val bytes = ByteArray(8192)
        while (true) {
            val count = stream.read(bytes)
            if (count == -1) break
            if (output.size() + count > 4 * 1024 * 1024)
                throw IllegalStateException("Catalog too large")
            output.write(bytes, 0, count)
        }
        output.toString(StandardCharsets.UTF_8.name())
    }
}
