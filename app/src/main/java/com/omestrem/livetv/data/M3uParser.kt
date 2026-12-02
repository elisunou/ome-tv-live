package com.omestrem.livetv.data

import android.util.Log
import com.omestrem.livetv.net.Http
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Lightweight #EXTM3U playlist fetcher + parser.
 *
 * Only LIVE streams are surfaced — VOD/series M3U conventions vary too much
 * across providers to be worth handling generically. Channels are grouped by
 * `group-title` if present, otherwise placed in a single "All Channels" group.
 */
object M3uParser {
    private const val TAG = "M3uParser"

    private val client by lazy {
        Http.base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    private const val UA = "VLC/3.0.20 LibVLC/3.0.20"

    /** In-memory cache: playlist URL → parsed channels. */
    private val cache = mutableMapOf<String, List<IptvStream>>()
    /** Playlist URL → adresa ghidului XMLTV (din antet sau dedusă). */
    private val ghiduri = mutableMapOf<String, String>()

    data class Header(val playlistName: String?, val epgUrl: String? = null)

    /**
     * Ghidul listei: `url-tvg` / `x-tvg-url` din antet (primul, dacă sunt mai
     * multe), altfel TVHeadend, care nu-l scrie în listă, dar îl ține la aceeași
     * adresă cu `/xmltv/` în loc de `/playlist/` (cu tot cu user:parolă).
     */
    fun epgUrl(playlistUrl: String): String? {
        ghiduri[playlistUrl]?.let { return it.ifEmpty { null } }
        getChannels(playlistUrl)
        return ghiduri[playlistUrl]?.ifEmpty { null }
    }

    private fun deduGhid(playlistUrl: String, dinAntet: String?): String {
        dinAntet?.split(',', ' ')?.map { it.trim() }?.firstOrNull { it.startsWith("http", true) }?.let { return it }
        val u = playlistUrl.toHttpUrlOrNull() ?: return ""
        val cale = u.encodedPath
        if (cale.startsWith("/playlist/")) {
            return u.newBuilder().encodedPath("/xmltv/" + cale.removePrefix("/playlist/")).build().toString()
        }
        return ""
    }

    /**
     * Fetch and parse the playlist. Returns null on network failure or if the
     * response doesn't look like a valid M3U.
     */
    fun fetchAndParse(url: String, timeoutMs: Long = 15_000): Pair<Header, List<IptvStream>>? {
        val text = httpGet(url, timeoutMs) ?: return null
        if (!text.contains("#EXTM3U", ignoreCase = true)) {
            Log.w(TAG, "Not an M3U playlist: ${faraParola(url)}")
            return null
        }
        val parsed = parse(text)
        cache[url] = parsed.second
        ghiduri[url] = deduGhid(url, parsed.first.epgUrl)
        return parsed
    }

    /** Get cached channels (or fetch if not cached). */
    fun getChannels(url: String): List<IptvStream> {
        cache[url]?.let { return it }
        return fetchAndParse(url)?.second ?: emptyList()
    }

    fun parse(text: String): Pair<Header, List<IptvStream>> {
        var playlistName: String? = null
        var epgUrl: String? = null
        val out = mutableListOf<IptvStream>()
        var pendingTvgId = ""
        var pendingName: String? = null
        var pendingGroup = ""
        var pendingLogo = ""
        var idx = 0
        for (raw in text.lineSequence().map { it.trim() }) {
            if (raw.isEmpty()) continue
            if (raw.startsWith("#EXTM3U", true)) {
                playlistName = attr(raw, "x-tvg-name")
                epgUrl = attr(raw, "url-tvg") ?: attr(raw, "x-tvg-url")
                continue
            }
            if (raw.startsWith("#EXTINF", true)) {
                pendingGroup = attr(raw, "group-title").orEmpty()
                pendingTvgId = (attr(raw, "tvg-id") ?: attr(raw, "tvg-name")).orEmpty()
                // TVHeadend scrie sigla ca `logo=`, nu `tvg-logo=`.
                pendingLogo = (attr(raw, "tvg-logo") ?: attr(raw, "logo")).orEmpty()
                pendingName = raw.substringAfterLast(',', "").trim().ifEmpty {
                    attr(raw, "tvg-name") ?: "Channel"
                }
                continue
            }
            if (raw.startsWith("#")) continue
            // Stream URL line
            val name = pendingName ?: continue
            pendingName = null
            // Determine container extension from URL path.
            // Doar calea: în host (86.126.115.125) punctele ar da o „extensie” falsă.
            val cleaned = raw.toHttpUrlOrNull()?.encodedPath ?: raw.substringBefore('?').substringBefore('#')
            val ext = cleaned.substringAfterLast('.', "ts").lowercase().take(4)
            val safeExt = if (ext.matches(Regex("[a-z0-9]{2,4}"))) ext else "ts"
            out += IptvStream(
                streamId = "m3u_${idx++}",
                name = name,
                icon = pendingLogo,
                categoryId = pendingGroup.ifEmpty { "" },
                containerExt = safeExt,
                kind = "live",
                directUrl = raw,
                epgChannelId = pendingTvgId,
            )
            pendingGroup = ""
            pendingTvgId = ""
            pendingLogo = ""
        }
        return Header(playlistName, epgUrl) to out
    }

    /** Extract `key="value"` from an #EXTINF line. */
    private fun attr(line: String, key: String): String? {
        val pat = Regex("""${Regex.escape(key)}="([^"]*)"""", RegexOption.IGNORE_CASE)
        return pat.find(line)?.groupValues?.get(1)?.takeIf { it.isNotEmpty() }
    }

    /** URL-ul pentru jurnal, fără `user:parolă@` (jurnalul se vede în tabul Logs). */
    private fun faraParola(url: String): String = url.replace(Regex("//[^/@]*@"), "//")

    private fun httpGet(url: String, timeoutMs: Long): String? = try {
        val c = client.newBuilder()
            .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
        // OkHttp nu trimite singur `user:parolă@` din URL; TVHeadend (și alte
        // servere cu Basic auth) răspund atunci 401, care arăta ca listă invalidă.
        val parsed = url.toHttpUrlOrNull()
        val builder = Request.Builder().header("User-Agent", UA)
        if (parsed != null && parsed.username.isNotEmpty()) {
            builder.url(parsed.newBuilder().username("").password("").build())
                .header("Authorization", Credentials.basic(parsed.username, parsed.password))
        } else {
            builder.url(url)
        }
        val req = builder.build()
        c.newCall(req).execute().use { resp ->
            if (resp.isSuccessful) resp.body?.string() else {
                Log.w(TAG, "fetch failed: HTTP ${resp.code}")
                null
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "fetch failed [${faraParola(url)}]: ${e.message}")
        null
    }
}
