package com.omestrem.livetv.player

/**
 * O pista audio sau de subtitrare dintr-un flux.
 *
 * Venit din Samus ca `MpvTrack`; aici nu exista mpv, doar ExoPlayer, asa ca
 * numele e neutru. Eticheta ramane neschimbata: fluxurile TS vin des fara
 * limba si fara titlu, iar codecul plus numarul de canale sunt singurul lucru
 * care deosebeste "AC3 5.1" de "AAC stereo".
 */
data class Track(
    val id: Int,
    val type: String,
    val title: String,
    val lang: String,
    val selected: Boolean,
    val codec: String = "",
    val channels: String = "",
) {
    val label: String
        get() {
            val tech = listOf(codec.uppercase(), channels).filter { it.isNotBlank() }.joinToString(" ")
            return when {
                lang.isNotBlank() && title.isNotBlank() -> "${lang.uppercase()} · $title"
                lang.isNotBlank() -> lang.uppercase()
                title.isNotBlank() -> title
                tech.isNotBlank() -> tech
                else -> "Pista $id"
            }
        }
}
