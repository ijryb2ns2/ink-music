package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Transitions on the iPhone / iPad (2026-12-10): crossfade and automix (two players pre-loaded ahead and blending
 * equal-power, with vocal protection from timed lyrics in automix v2), blend duration, v1/v2 style, and transition
 * log shown in Settings.
 */
object Automix {
    const val OFF = "off"
    const val CROSSFADE = "crossfade"
    const val AUTOMIX = "automix"
    val LENGTHS = listOf(0, 6, 12, 20)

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

    private val _lengthSec = MutableStateFlow(
        Store.get("transitions.length")?.toIntOrNull()?.let { saved ->
            if (saved in LENGTHS) saved else when (saved) { 3, 5, 8 -> 6; else -> 0 }
        } ?: 0,
    )
    val lengthSec: StateFlow<Int> = _lengthSec

    // v1 is the default (long overlapping blends, endings faded smoothly), matching desktop Crossfade.v1
    private val _v1 = MutableStateFlow(Store.get("transitions.v1") != "0")
    val v1: StateFlow<Boolean> = _v1

    private val _mixing = MutableStateFlow<Mixing?>(null)
    val mixing: StateFlow<Mixing?> = _mixing

    private val _point = MutableStateFlow<MixPoint?>(null)
    val point: StateFlow<MixPoint?> = _point

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history

    fun said(): String? = _history.value.lastOrNull()

    fun record(line: String) {
        _history.value = (_history.value + line).takeLast(12)
    }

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

    fun setLength(sec: Int) {
        val v = if (sec in LENGTHS) sec else 0
        _lengthSec.value = v
        Store.set("transitions.length", v.toString())
    }

    fun setV1(on: Boolean) {
        _v1.value = on
        Store.set("transitions.v1", if (on) "1" else "0")
    }

    fun plan(
        cur: Song,
        next: Song?,
        duration: Long,
        shuffled: Boolean,
        repeating: Int,
        queueAllSameAlbum: Boolean = true,
        lyrics: List<Line>? = null,
    ): MixPoint? {
        val m = _mode.value
        if (m == OFF || repeating == Now.REPEAT_ONE || next == null || duration < 20_000L) {
            _point.value = null
            return null
        }
        if (cur.kind == "station" || cur.kind == "episode" || next.kind == "station" || next.kind == "episode") {
            _point.value = null
            return null
        }
        val consecutive = !shuffled && !_records.value && queueAllSameAlbum &&
            cur.albumId.isNotBlank() && cur.albumId == next.albumId && cur.track > 0 && next.track == cur.track + 1
        if (consecutive) {
            _point.value = null
            return null
        }
        val chosenSec = _lengthSec.value
        val baseMs = when {
            chosenSec > 0 -> chosenSec * 1000L
            m == AUTOMIX && _v1.value -> 12_000L
            m == AUTOMIX -> 8_000L
            else -> 6_000L
        }
        var fadeMs = minOf(baseMs, (duration * 2 / 5).coerceAtLeast(4_000L))
        var cutMs = duration - fadeMs
        if (m == AUTOMIX && !_v1.value && chosenSec == 0 && !lyrics.isNullOrEmpty() && lyrics.first().at >= 0) {
            val lastSung = lyrics.lastOrNull { it.at in (duration - 25_000L) until (duration - 3_500L) && it.words.isNotBlank() }
            if (lastSung != null) {
                val safeCut = (lastSung.at + 2_200L).coerceIn(duration - 14_000L, duration - 4_500L)
                if (safeCut > cutMs) {
                    cutMs = safeCut
                    fadeMs = (duration - cutMs).coerceIn(4_500L, 14_000L)
                }
            }
        }
        return MixPoint(cur.id, cutMs, duration, fadeMs).also { _point.value = it }
    }

    fun setPoint(p: MixPoint?) { _point.value = p }

    fun beginFade(from: Song, into: Song, lengthMs: Long) {
        _point.value = null
        _mixing.value = Mixing(from.id, from.cover, from.title, from.album, into.id, nowMs(), lengthMs, _mode.value)
        record("${from.title.lowercase()} -> ${into.title.lowercase()} · ${_mode.value} ${(lengthMs / 100) / 10.0}s")
    }

    fun clearFade() { _mixing.value = null }
}
