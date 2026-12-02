package com.omestrem.livetv

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.omestrem.livetv.player.ExoLiveTvPlayer
import com.omestrem.livetv.providers.TvZoneResolver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Proba de redare efectiva: rezolva un canal tvzonehd si il da in ExoPlayer.
 *
 * Pana aici dovedisem doar ca playlistul se descarca. Asta arata daca se si
 * vede — fara WebView in calea fluxului, cu bufferul reglabil din
 * [ExoLiveTvPlayer] (8 s pornire / 30 s rezerva).
 */
class PlayerProba : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var redare: ExoLiveTvPlayer? = null
    private lateinit var stare: TextView

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        val radacina = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val suprafata = SurfaceView(this)
        radacina.addView(suprafata, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        stare = TextView(this).apply {
            setTextColor(Color.YELLOW); textSize = 16f
            setPadding(24, 24, 24, 24)
            setBackgroundColor(Color.parseColor("#AA000000"))
            text = "pornesc…"
        }
        radacina.addView(stare)
        setContentView(radacina)

        scope.launch {
            val pagina = "https://www.tvzonehd.com/antena-1/"
            stare.text = "rezolv $pagina"
            val flux = runCatching { withContext(Dispatchers.IO) { TvZoneResolver.resolve(pagina) } }
                .getOrElse { stare.text = "eroare rezolvare: ${it.message}"; return@launch }
            stare.text = "flux obtinut, pornesc ExoPlayer…"
            val antete = mapOf(
                "User-Agent" to TvZoneResolver.userAgent(),
                "Referer" to "https://www.tvzonehd.com/",
                "Origin" to "https://www.tvzonehd.com",
            )
            val p = ExoLiveTvPlayer(this@PlayerProba, flux, antete, true, hlsExplicit = true) {
                stare.text = "ExoPlayer: fara primul cadru (onFail)"
            }
            redare = p
            p.player.setVideoSurfaceView(suprafata)
            p.player.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(st: Int) {
                    stare.text = "stare=" + when (st) {
                        Player.STATE_IDLE -> "IDLE"; Player.STATE_BUFFERING -> "BUFFERING"
                        Player.STATE_READY -> "READY"; else -> "ENDED"
                    }
                }
                override fun onVideoSizeChanged(size: androidx.media3.common.VideoSize) {
                    stare.text = "REDA ${size.width}x${size.height}"
                }
                override fun onPlayerError(e: PlaybackException) {
                    stare.text = "EROARE ${e.errorCodeName}: ${e.message}"
                }
            })
        }
    }

    override fun onDestroy() {
        redare?.close()
        super.onDestroy()
    }
}
