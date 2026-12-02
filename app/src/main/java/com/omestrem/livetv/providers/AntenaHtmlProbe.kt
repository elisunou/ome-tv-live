package com.omestrem.livetv.providers

import android.os.Handler
import android.os.Looper
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/** Experimental, test-build-only direct HLS probe. Never invents provider tokens. */
internal object AntenaHtmlProbe {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private const val ua = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/124.0 Mobile Safari/537.36"
    private val hls = Regex("https?://[^\\s\"'<>\\\\]+?\\.m3u8[^\\s\"'<>\\\\]*", RegexOption.IGNORE_CASE)

    fun interface Callback { fun done(url: String?) }

    @JvmStatic fun resolve(page: String, callback: Callback) {
        io.execute {
            val found = try {
                if (!AntenaLiveCatalog.validPage(page)) null else {
                    val html = read(page, "https://antena1.live/", 512 * 1024)
                    hls.findAll(html.replace("\\/", "/").replace("&amp;", "&"))
                        .map { it.value }.firstOrNull { candidate ->
                            try {
                                val parsed = URL(candidate)
                                parsed.protocol == "https" && parsed.userInfo == null
                                    && parsed.host.isNotBlank()
                                    && read(candidate, page, 4096).startsWith("#EXTM3U")
                            } catch (_: Exception) { false }
                        }
                }
            } catch (_: Exception) { null }
            main.post { callback.done(found) }
        }
    }

    private fun read(address: String, referer: String, limit: Int): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 7000
        connection.readTimeout = 7000
        connection.setRequestProperty("User-Agent", ua)
        connection.setRequestProperty("Referer", referer)
        try {
            if (connection.responseCode != 200) return ""
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(4096)
                while (output.size() < limit) {
                    val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size()))
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
                return output.toString("UTF-8")
            }
        } finally { connection.disconnect() }
    }
}
