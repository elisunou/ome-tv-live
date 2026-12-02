package com.omestrem.livetv.providers

import android.net.Uri
import android.webkit.CookieManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

/** Resolves a TVZone page only when the viewer selects that source. */
object TvZoneResolver {
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 16; Mobile) " +
        "AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36"

    @JvmStatic
    fun userAgent(): String = USER_AGENT

    @JvmStatic
    fun resolve(page: String): String {
        val pageUrl = URL(page)
        if (pageUrl.protocol != "https" || !pageUrl.host.equals("www.tvzonehd.com", true) ||
            pageUrl.port != -1 || pageUrl.userInfo != null) {
            throw IllegalArgumentException("Pagina TVZone nu este validă")
        }
        val request = connection(pageUrl, page)
        val html = try {
            if (request.responseCode != 200) throw Exception("Pagina TVZone nu răspunde")
            saveCookies(request, pageUrl)
            read(request.inputStream, 1024 * 1024)
        } finally {
            request.disconnect()
        }
        val slug = match(html, "_slug\\s*=\\s*['\"]([^'\"]+)['\"]")
        val token = match(html, "_pageToken\\s*=\\s*['\"]([^'\"]+)['\"]")
        if (slug.isEmpty() || token.isEmpty()) throw Exception("Canalul TVZone nu are player disponibil")
        val stream = connection(URL("https://www.tvzonehd.com/stream.php"), page)
        stream.requestMethod = "POST"
        stream.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        stream.setRequestProperty("Origin", "https://www.tvzonehd.com")
        stream.setRequestProperty("X-Requested-With", "XMLHttpRequest")
        stream.doOutput = true
        val body = ("s=" + URLEncoder.encode(slug, "UTF-8") + "&pt=" +
            URLEncoder.encode(token, "UTF-8")).toByteArray(StandardCharsets.UTF_8)
        try {
            stream.outputStream.use { it.write(body) }
            if (stream.responseCode != 200) throw Exception("Serverul TVZone nu răspunde")
            saveCookies(stream, URL("https://www.tvzonehd.com/stream.php"))
            val response = JSONObject(read(stream.inputStream, 32 * 1024))
            val url = response.optString("url")
            val uri = Uri.parse(url)
            val path = uri.path
            if (uri.scheme != "https" || uri.host == null || uri.userInfo != null ||
                path == null || !(path.endsWith(".m3u8") || path.endsWith(".htm"))) {
                throw Exception("TVZone nu a furnizat un flux HLS valid (error=" +
                    response.optString("error", "none") + ", hasUrl=" + url.isNotEmpty() + ")")
            }
            return url
        } finally {
            stream.disconnect()
        }
    }

    private fun connection(url: URL, page: String): HttpURLConnection {
        val result = url.openConnection() as HttpURLConnection
        result.connectTimeout = 10000
        result.readTimeout = 15000
        result.setRequestProperty("User-Agent", USER_AGENT)
        result.setRequestProperty("Referer", page)
        CookieManager.getInstance().getCookie(url.toString())?.takeIf { it.isNotEmpty() }?.let {
            result.setRequestProperty("Cookie", it)
        }
        return result
    }

    private fun saveCookies(connection: HttpURLConnection, url: URL) {
        connection.headerFields.forEach { (name, values) ->
            if (name.equals("Set-Cookie", true)) values?.forEach { value ->
                CookieManager.getInstance().setCookie(url.toString(), value)
            }
        }
    }

    private fun match(input: String, expression: String): String {
        val matcher = Pattern.compile(expression).matcher(input)
        return if (matcher.find()) matcher.group(1) ?: "" else ""
    }

    private fun read(input: InputStream, limit: Int): String = input.use { source ->
        ByteArrayOutputStream().use { output ->
            val buffer = ByteArray(8192)
            while (true) {
                val count = source.read(buffer)
                if (count == -1) break
                if (output.size() + count > limit) throw Exception("Răspuns TVZone prea mare")
                output.write(buffer, 0, count)
            }
            output.toString(StandardCharsets.UTF_8.name())
        }
    }
}
