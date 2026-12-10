package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Transitions on the iPhone (2026-12-10): crossfade and automix (two players blending equal-power, with vocal
 * protection from timed lyrics in automix), and the blend state shown in the player and mini player.
 */
object Automix {
    const val OFF = "off"
    const val CROSSFADE = "crossfade"
    const val AUTOMIX = "automix"

    data class Mixing(
        val fromId: String,
        val fromCover: String?,
        val fromTitle: String,
        val fromAlbum: String,
        val intoId: String,
        val start: Long,
        val length: Long,
        val mode: String,
    ) {
        fun through(now: Long): Float? = if (length <= 0 || now >= start + length + 50) null else ((now - start).toFloat() / length).coerceIn(0f, 1f)
    }

    data class MixPoint(val songId: String, val cutMs: Long, val duration: Long, val fadeMs: Long)

    private val _mode = MutableStateFlow(
        Store.get("transitions")?.takeIf { it == OFF || it == CROSSFADE || it == AUTOMIX } ?: AUTOMIX,
    )
    val mode: StateFlow<String> = _mode

    private val _records = MutableStateFlow(Store.get("transitions.records") == "1")
    val records: StateFlow<Boolean> = _records

    private val _mixing = MutableStateFlow<Mixing?>(null)
    val mixing: StateFlow<Mixing?> = _mixing

    private val _point = MutableStateFlow<MixPoint?>(null)
    val point: StateFlow<MixPoint?> = _point

    fun setMode(m: String) {
        if (m !in listOf(OFF, CROSSFADE, AUTOMIX)) return
        _mode.value = m
        Store.set("transitions", m)
        if (m == OFF) { _point.value = null; _mixing.value = null }
    }

    fun cycleMode() {
        setMode(when (_mode.value) {
            OFF -> CROSSFADE
            CROSSFADE -> AUTOMIX
            else -> OFF
        })
    }

    fun setRecords(on: Boolean) {
        _records.value = on
        Store.set("transitions.records", if (on) "1" else "0")
    }

    fun plan(cur: Song, next: Song?, duration: Long, shuffled: Boolean, repeating: Int, lyrics: List<Line>? = null): MixPoint? {
        val m = _mode.value
        if (m == OFF || repeating == Now.REPEAT_ONE || next == null || duration < 20_000L) {
            _point.value = null
            return null
        }
        if (cur.kind == "station" || cur.kind == "episode" || next.kind == "station" || next.kind == "episode") {
            _point.value = null
            return null
        }
        val consecutive = !shuffled && !_records.value && cur.albumId.isNotBlank() && cur.albumId == next.albumId && cur.track > 0 && next.track == cur.track + 1
        if (consecutive) {
            _point.value = null
            return null
        }
        var fadeMs = minOf(if (m == AUTOMIX) 7_000L else 4_500L, duration / 3)
        var cutMs = duration - fadeMs
        if (m == AUTOMIX && !lyrics.isNullOrEmpty() && lyrics.first().at >= 0) {
            val lastSung = lyrics.lastOrNull { it.at in (duration - 25_000L) until (duration - 1_500L) && it.words.isNotBlank() }
            if (lastSung != null) {
                val safeCut = (lastSung.at + 3_200L).coerceIn(duration - 12_000L, duration - 2_500L)
                if (safeCut > cutMs) {
                    cutMs = safeCut
                    fadeMs = (duration - cutMs).coerceIn(2_500L, 10_000L)
                }
            }
        }
        return MixPoint(cur.id, cutMs, duration, fadeMs).also { _point.value = it }
    }

    fun setPoint(p: MixPoint?) { _point.value = p }

    fun beginFade(from: Song, into: Song, lengthMs: Long) {
        _point.value = null
        _mixing.value = Mixing(from.id, from.cover, from.title, from.album, into.id, nowMs(), lengthMs, _mode.value)
    }

    fun clearFade() { _mixing.value = null }
}
