package com.omestrem.livetv.data

/** Raw scraped Xtream-Codes portal credentials (unverified). */
data class IptvPortal(
    val url: String,
    val username: String,
    val password: String,
    val source: String = "",
    /** "xtream" (default) or "m3u". M3U portals use `url` as the playlist URL,
     *  `username` as a display name, and an empty `password`. */
    val kind: String = "xtream",
    /** XMLTV guide URL, kept with the line so it is ready when EPG lands.
     *  Nothing reads it yet. */
    val epgUrl: String = "",
)

/** Portal that successfully authenticated against /player_api.php. */
data class VerifiedPortal(
    val portal: IptvPortal,
    val name: String,
    val expiry: String,
    val maxConnections: String,
    val activeConnections: String,
)

data class IptvCategory(
    val id: String,
    val name: String,
)

/**
 * Single playable stream entry.
 *  - `kind` = "live" / "vod" / "series"
 *  - For series, `streamId` is actually the series_id; resolution to episodes
 *    happens via a separate API call.
 */
data class IptvStream(
    val streamId: String,
    val name: String,
    val icon: String,
    val categoryId: String,
    val containerExt: String, // "ts" / "mp4" / "mkv"
    val kind: String,
    /** When non-empty, used directly as the playable URL (M3U entries). */
    val directUrl: String = "",
    /** Xtream `epg_channel_id` — the XMLTV id used by get_short_epg. */
    val epgChannelId: String = "",
    /** Provider offers catch-up/timeshift for this channel (`tv_archive` = 1). */
    val tvArchive: Boolean = false,
    /** How many days back the archive reaches (`tv_archive_duration`). */
    val tvArchiveDuration: Int = 0,
)

/**
 * Detaliile unui film din catalogul Xtream (`get_vod_info`).
 *
 * Lista (`get_vod_streams`) da doar nume si poster, asa ca dintr-o grila de
 * mii de titluri nu se putea alege nimic informat. Detaliile vin de la
 * furnizor, pentru id-ul lui exact — nicio potrivire de ghicit, spre deosebire
 * de o cautare la TMDb dupa titlu, care la titluri obscure sau romanesti ar
 * nimeri uneori alt film si ar arata credibil facand asta.
 *
 * Toate campurile sunt optionale: providerii trimit foarte diferit, unii
 * aproape nimic.
 */
data class IptvVodInfo(
    val plot: String = "",
    val cast: String = "",
    val director: String = "",
    val genre: String = "",
    val releaseDate: String = "",
    val rating: String = "",
    /** Durata ca text gata de afisat ("1h 52m"), cum o da providerul. */
    val duration: String = "",
    val backdrop: String = "",
    val trailer: String = "",
) {
    /** Fara nimic de aratat nu deschidem panoul degeaba. */
    val areCeva: Boolean
        get() = plot.isNotBlank() || cast.isNotBlank() || genre.isNotBlank() ||
            rating.isNotBlank() || duration.isNotBlank() || releaseDate.isNotBlank()
}

/**
 * A single EPG programme. [start]/[end] are epoch seconds.
 * [hasArchive] is set when the programme is in the past and inside the
 * channel's catch-up window, so it can be replayed.
 */
data class EpgProgram(
    val title: String,
    val description: String,
    val start: Long,
    val end: Long,
    val hasArchive: Boolean = false,
)

enum class IptvSection { LIVE, VOD, SERIES }

data class IptvEpisode(
    val id: String,
    val title: String,
    val containerExt: String,
    val season: Int,
    val episode: Int,
    val plot: String,
    val image: String,
)
