package com.omestrem.livetv.providers

import android.net.Uri
import org.json.JSONObject

/** Immutable so the ExoPlayer loading thread always sees one complete renewal. */
class RdsLiveStream private constructor(
    @JvmField val url: String,
    @JvmField val token: String,
    @JvmField val mode: String,
    @JvmField val expiresAt: Long
) {
    private val root: Uri = Uri.parse(url)
    private val prefix: String = root.encodedPath!!.let { path ->
        path.substring(0, path.lastIndexOf('/') + 1)
    }

    fun sameMedia(other: RdsLiveStream): Boolean =
        mode == other.mode && root.buildUpon().clearQuery().build() ==
            other.root.buildUpon().clearQuery().build()

    fun resolve(requested: Uri): Uri {
        if (mode == "direct") return requested
        // Never attach a session token to an unrelated CDN, ad URL or key host.
        // Only RDSLive's known manifest/video host pair may share a token.
        val providerVideoHost = mode == "waf" && root.host == "pl.rd-s.live" &&
            requested.host == "v.rd-s.live" && requested.port == -1
        val requestedPath = requested.encodedPath
        if (root.scheme != requested.scheme ||
            (root.authority != requested.authority && !providerVideoHost) ||
            requestedPath == null || !requestedPath.startsWith(prefix)
        ) return requested
        if (mode == "waf-path") return requested
        if (mode == "waf") return requested.buildUpon().encodedQuery(token).build()
        val result = requested.buildUpon().clearQuery()
        for (name in requested.queryParameterNames) {
            if (name == "v") continue
            for (value in requested.getQueryParameters(name)) result.appendQueryParameter(name, value)
        }
        return result.appendQueryParameter("v", token).build()
    }

    companion object {
        @JvmStatic
        fun from(json: JSONObject): RdsLiveStream? {
            val url = json.optString("url")
            val token = json.optString("token")
            val uri = Uri.parse(url)
            val expiry = json.optLong("expiresAt")
            val mode = json.optString("mode")
            val path = uri.path
            if (uri.scheme != "https" || uri.host == null || uri.userInfo != null ||
                uri.port != -1 || path == null ||
                !(path.endsWith(".m3u8") || (mode == "direct" && path.endsWith(".htm"))) ||
                (token.isEmpty() && mode != "direct") || expiry <= System.currentTimeMillis()
            ) return null
            return RdsLiveStream(url, token, mode, expiry)
        }
    }
}
