package com.omestrem.livetv.net

import android.content.Context
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * One OkHttp engine for the whole app.
 *
 * Every service used to build its own [OkHttpClient], which meant ~20 separate
 * connection pools, dispatcher thread pools and DNS caches on a box with 2 GB of
 * RAM. They all derive from [base] now — each call site keeps its own timeouts
 * via `Http.base.newBuilder()`, but the sockets and threads underneath are shared.
 *
 * Bulk sweeps (IPTV alive checks) should also install their own [okhttp3.Dispatcher]
 * so they don't fill the shared request queue while the UI is waiting on it.
 */
object Http {

    private var cacheDir: File? = null

    /** Every opt-in cache, so [cacheReport] can describe them without a Context. */
    private val caches = LinkedHashMap<String, Cache>()

    /** Call once from aplicatie (Application.onCreate), before any client is used. */
    fun init(context: Context) {
        cacheDir = context.applicationContext.cacheDir
    }

    val base: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
            // Implicitul OkHttp e 5 cereri simultane PE GAZDĂ, iar ghidul TV cere
            // programul canal cu canal: cu 15 rânduri pe ecran plecau trei valuri
            // de câte cinci, iar un dus-întors de pe cutie costă ~57 ms (măsurat
            // pe Fire Cube, 28 nov 2026) — deci ghidul apărea cu ~200 ms mai
            // târziu decât trebuia.
            //
            // 12, nu mai mult: limita e pe gazdă și ține de tot ce face
            // aplicația. Un plafon mare ar trimite valuri inutile către
            // extractoare și addonuri, de pe o cutie cu procesor modest.
            .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 12 })
            .build()
    }

    /**
     * A disk cache for the clients that opt in (currently TMDB). Deliberately not
     * on [base]: scraper and stream traffic has no business filling it.
     * Returns null before [init], or if the directory can't be created.
     */
    fun diskCache(name: String, sizeMb: Long): Cache? {
        val dir = cacheDir ?: return null
        val cache = runCatching { Cache(File(dir, name), sizeMb * 1024 * 1024) }.getOrNull()
        if (cache != null) synchronized(caches) { caches[name] = cache }
        return cache
    }

    /**
     * Human-readable cache state for the Web UI's Logs tab: how much is on disk,
     * and how many requests this process served without touching the network.
     * Counters reset when the app restarts; the disk contents do not.
     */
    fun cacheReport(): String = synchronized(caches) {
        if (caches.isEmpty()) return "No HTTP cache active."
        caches.entries.joinToString("\n") { (name, cache) ->
            val onDisk = runCatching { cache.size() / 1024 }.getOrDefault(-1L)
            val size = if (onDisk < 0) "size unavailable" else "$onDisk KB on disk"
            "$name: $size · ${cache.hitCount()} hits / " +
                "${cache.requestCount()} requests (${cache.networkCount()} went to network)"
        }
    }
}
