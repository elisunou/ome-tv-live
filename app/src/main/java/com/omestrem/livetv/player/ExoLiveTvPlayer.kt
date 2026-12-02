package com.omestrem.livetv.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import com.omestrem.livetv.data.Setari
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

/** Ce cere ecranul Live TV de la player, oricare ar fi motorul din spate. */
interface LiveTvPlayer {
    val tracks: List<Track>
    fun setAudioTrack(id: Int)
    fun setSubtitleTrack(id: Int?)
    fun setPlaying(value: Boolean)
    /** Timpul efectiv redat de instanța curentă, în secunde. */
    fun elapsedPlaybackSeconds(): Double = 0.0
    /** Poziția curentă în VOD; null până când playerul a început. */
    fun playbackPositionSeconds(): Double? = null
    /** Seek nativ pentru playlist VOD, nu pentru fereastra live. */
    fun seekToSeconds(position: Double): Boolean = false
    /** `stretch` = imaginea intinsa pe tot ecranul (fara bare, fara taiere, cu deformare). */
    fun setFrameMode(panscan: Double, zoom: Double, stretch: Boolean = false)
    /** Multiview: doar panoul activ are sunet, restul rulează mut (dar continuă să ruleze). */
    fun setMuted(muted: Boolean) {}
    /**
     * Plafon de înălțime pentru pista video, în pixeli; 0 sau negativ = fără plafon.
     *
     * Multiview: la 6 ferestre fiecare are ~640×540 pe un ecran 1080p, iar a
     * decoda 1080p pentru ea e risipă care ne scoate din bugetul decodorului
     * (măsurat pe Fire Cube: 135 fps de 1080p, deci 6×1080p30 ar cere 133%).
     * Cu plafonul pus, ExoPlayer alege singur rendition-ul potrivit din HLS.
     */
    fun setMaxHeight(inaltime: Int) {}
    fun close()
}

/**
 * Live TV prin ExoPlayer, pentru fluxurile directe de pe portaluri.
 *
 * mpv merge pe Fire TV doar cu `mediacodec-copy`: fiecare cadru decodat e
 * copiat înapoi și urcat iar în GPU. La HEVC mare (4K) copia nu încape între
 * două cadre și mpv aruncă ~2/3 din ele (măsurat pe Cube: ~17 din 25 pe
 * secundă). ExoPlayer dă cadrele direct suprafeței, fără copie.
 *
 * [onFail] e chemat o singură dată, pe firul principal, dacă fluxul nu ajunge
 * la primul cadru: ecranul cade atunci înapoi pe mpv.
 */
class ExoLiveTvPlayer(
    context: Context,
    url: String,
    headers: Map<String, String>,
    playing: Boolean,
    /** `null` = se deduce din URL; pune `true` cand stii ca e HLS fara extensie. */
    hlsExplicit: Boolean? = null,
    private val onFail: () -> Unit,
) : LiveTvPlayer {
    private val hls = hlsExplicit ?: url.contains(".m3u8", ignoreCase = true)
    private val id = Integer.toHexString(System.identityHashCode(this))
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private var primulCadru = false
    private var cazut = false
    private var reincercari = 0
    private var elapsedMs = 0L
    private var playingSinceMs = 0L

    /** Ecranul citește proprietatea de pe alt fir de execuție decât cel principal; o ținem ca listă imutabilă. */
    @Volatile override var tracks: List<Track> = emptyList()
        private set

    /** Încadrarea; o aplică vederea (PlayerView), nu playerul. */
    var onFrameMode: (panscan: Double, zoom: Double, stretch: Boolean) -> Unit = { _, _, _ -> }

    val player: ExoPlayer

    init {
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value
            ?: "VLC/3.0.20 LibVLC/3.0.20"
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(ua)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setDefaultRequestProperties(headers.filterKeys { !it.equals("User-Agent", true) })
        val renderers = DefaultRenderersFactory(context.applicationContext)
            .setEnableDecoderFallback(true)
            // Decodare software, cand utilizatorul o cere: pe boxurile cu
            // drivere stricate decodorul hardware da imagine verde sau cade.
            .apply {
                if (Setari.decodareSoftware(context)) setMediaCodecSelector { mime, sec, tun ->
                    androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                        .getDecoderInfos(mime, sec, tun)
                        .filter { it.softwareOnly }
                        // Daca nu exista decodor software pentru formatul asta,
                        // lasam lista intreaga: mai bine hardware decat nimic.
                        .ifEmpty {
                            androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                                .getDecoderInfos(mime, sec, tun)
                        }
                }
            }
        // Live: pornim repede, dar ținem o rezervă cât să treacă peste sughițurile portalului.
        // Bufferul e reglabil din Setari: pe linii slabe mai mult taie
        // intreruperile, cu costul unei porniri mai lente.
        val bufMs = Setari.buffer(context) * 1000
        // Pragurile de pornire NU pot depasi bufferul minim: ExoPlayer arunca
        // `IllegalArgumentException` si aplicatia CADE la redare. Se vedea la
        // 2 secunde, unde minimul (2000 ms) ajungea sub pragul fix de reluare
        // (3000 ms) — gasit pe Cube dupa ce userul a zis „ma scoate din video".
        val laPornire = minOf(1_500, bufMs)
        val dupaIntrerupere = minOf(3_000, bufMs)
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(bufMs, maxOf(bufMs * 3, 30_000), laPornire, dupaIntrerupere)
            .build()
        player = ExoPlayer.Builder(context.applicationContext, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(http))
            .setLoadControl(load)
            .build()
        val item = MediaItem.Builder().setUri(url).apply {
            // Tipul se declara explicit, nu se ghiceste din extensie: tvzonehd
            // livreaza playlistul HLS pe o cale terminata in `.htm`, iar fara
            // asta ExoPlayer il ia drept fisier progresiv si cade cu
            // UnrecognizedInputFormatException dupa ce incearca 21 de extractoare.
            if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
        }.build()
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                primulCadru = true
                Log.i(TAG, "primul cadru instance=$id ${player.videoFormat?.let { "${it.sampleMimeType} ${it.width}x${it.height} ${it.frameRate}fps" }}")
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (isPlaying && playingSinceMs == 0L) playingSinceMs = now
                else if (!isPlaying && playingSinceMs != 0L) {
                    elapsedMs += now - playingSinceMs
                    playingSinceMs = 0L
                }
            }
            override fun onTracksChanged(t: Tracks) { citestePiste(t) }
            override fun onPlayerError(error: PlaybackException) {
                Log.w(TAG, "eroare instance=$id primulCadru=$primulCadru: ${error.errorCodeName} ${error.message}")
                if (closed) return
                // Odată pornit, un portal mai taie conexiunea: o luăm de la capăt de câteva ori.
                if (primulCadru && reincercari < 3) {
                    reincercari++
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                cade()
            }
        })
        player.setMediaItem(item)
        player.playWhenReady = playing
        player.prepare()
        Log.i(TAG, "create instance=$id")
        // Fără primul cadru în 15 s, mpv are mai multe șanse (alte formate, alt demuxer).
        main.postDelayed({ if (!primulCadru) { Log.w(TAG, "fără cadru în 15 s instance=$id"); cade() } }, 15_000)
        main.postDelayed(object : Runnable {
            // Cate masuratori la rand n-au adus cadre noi. La Live TV
            // ExoPlayer NU da eroare cand fluxul se opreste: ramane „gata de
            // redare" si arata negru la nesfarsit. Jetonul de flux are termen,
            // deci dupa un timp segmentele nu mai vin — exact „black screen
            // dupa un timp" raportat de un tester.
            private var fara = 0
            private var ultimele = -1

            override fun run() {
                if (closed) return
                val c = player.videoDecoderCounters
                val randate = c?.renderedOutputBufferCount ?: -1
                Log.i(TAG, "monitor instance=$id stare=${player.playbackState} " +
                    "randate=$randate aruncate=${c?.droppedBufferCount} " +
                    "rezerva=${player.totalBufferedDuration}ms decodor=${player.videoFormat?.sampleMimeType}")

                // Numaram doar cand chiar ar trebui sa curga imagine.
                if (primulCadru && player.playWhenReady && randate == ultimele) fara++ else fara = 0
                ultimele = randate
                // 4 masuratori = 20 s fara niciun cadru nou. Destul cat sa nu
                // reactionam la o pauza de retea, putin cat sa nu stea omul
                // in fata unui ecran negru.
                if (fara >= 4) {
                    Log.w(TAG, "blocat: 20 s fara cadru nou instance=$id")
                    fara = 0
                    cade()
                    return
                }
                main.postDelayed(this, 5_000)
            }
        }, 5_000)
    }

    private fun cade() {
        if (cazut || closed) return
        cazut = true
        onFail()
    }

    private fun citestePiste(t: Tracks) {
        val out = ArrayList<Track>()
        var nr = 0
        for (g in t.groups) {
            val tip = when (g.type) { C.TRACK_TYPE_AUDIO -> "audio"; C.TRACK_TYPE_TEXT -> "sub"; else -> continue }
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                nr++
                out.add(Track(
                    id = nr, type = tip, title = f.label.orEmpty(), lang = f.language.orEmpty().takeIf { it != "und" }.orEmpty(),
                    selected = g.isTrackSelected(i),
                    codec = (f.sampleMimeType ?: f.codecs).orEmpty().substringAfter('/'),
                    channels = if (f.channelCount > 0) f.channelCount.toString() else "",
                ))
            }
        }
        tracks = out
    }

    /** `id` e numărul dat în [citestePiste]: ordinea pistelor audio și text din grupuri. */
    private fun gaseste(id: Int): Pair<Tracks.Group, Int>? {
        var nr = 0
        for (g in player.currentTracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO && g.type != C.TRACK_TYPE_TEXT) continue
            for (i in 0 until g.length) { nr++; if (nr == id) return g to i }
        }
        return null
    }

    override fun setAudioTrack(id: Int) = main.post {
        if (closed) return@post
        val (g, i) = gaseste(id) ?: return@post
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build()
    }.let { }

    override fun setSubtitleTrack(id: Int?) = main.post {
        if (closed) return@post
        val b = player.trackSelectionParameters.buildUpon()
        if (id == null) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
        } else {
            val (g, i) = gaseste(id) ?: return@post
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i))
        }
        player.trackSelectionParameters = b.build()
    }.let { }

    override fun elapsedPlaybackSeconds(): Double {
        if (closed || Looper.myLooper() != Looper.getMainLooper()) return 0.0
        val current = if (playingSinceMs == 0L) 0L else android.os.SystemClock.elapsedRealtime() - playingSinceMs
        return (elapsedMs + current).coerceAtLeast(0L) / 1000.0
    }

    override fun playbackPositionSeconds(): Double? {
        if (closed || !primulCadru || Looper.myLooper() != Looper.getMainLooper()) return null
        return player.currentPosition.coerceAtLeast(0L) / 1000.0
    }

    override fun seekToSeconds(position: Double): Boolean {
        if (closed || !position.isFinite() || position < 0) return false
        main.post {
            if (!closed) {
                player.seekTo((position * 1000).toLong())
                elapsedMs = (position * 1000).toLong()
                playingSinceMs = if (player.isPlaying) android.os.SystemClock.elapsedRealtime() else 0L
            }
        }
        return true
    }

    override fun setPlaying(value: Boolean) = main.post {
        if (!closed) player.playWhenReady = value
    }.let { }

    override fun setFrameMode(panscan: Double, zoom: Double, stretch: Boolean) = main.post {
        if (!closed) onFrameMode(panscan, zoom, stretch)
    }.let { }

    override fun setMuted(muted: Boolean) = main.post {
        if (!closed) player.volume = if (muted) 0f else 1f
    }.let { }

    override fun setMaxHeight(inaltime: Int) = main.post {
        if (closed) return@post
        val h = if (inaltime > 0) inaltime else Int.MAX_VALUE
        val w = if (inaltime > 0) inaltime * 16 / 9 else Int.MAX_VALUE
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setMaxVideoSize(w, h).build()
    }.let { }

    override fun close() {
        if (closed) return
        closed = true
        Log.i(TAG, "close instance=$id")
        main.removeCallbacksAndMessages(null)
        player.release()
    }

    private companion object {
        const val TAG = "ExoLiveTvPlayer"
    }
}
