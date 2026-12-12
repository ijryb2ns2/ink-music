package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * Transitions on the iPhone / iPad (matching desktop Crossfade.kt): off, crossfade, or automix (silence/fade-out/cold
 * trimming, beat-matching on bar boundaries, drop alignment, key harmony, bidirectional Vocals.check, equal-power /
 * v1 / cold gain curves, bass/top crossover filtering, and loudness ride/keep).
 */
object Automix {
    const val OFF = "off"
    const val CROSSFADE = "crossfade"
    const val AUTOMIX = "automix"
    val LENGTHS = listOf(0, 6, 12, 20)

    private const val FADE = 6_000L
    private const val COLD = 2_000L
    private const val SURE = Beat.SURE
    private const val LOOSE = 2.8

    data class Beats(
        val period: Double,
        val first: Double,
        val sure: Double,
        val downbeat: Double = first,
        val bars: List<Beat.Bar> = emptyList(),
    ) {
        val bpm get() = 60_000.0 / period
        fun barNear(t: Double) = downbeat + kotlin.math.round((t - downbeat) / (4 * period)).toLong() * 4 * period
    }

    data class Ends(
        val lastSound: Long,
        val handover: Long,
        val firstSound: Long,
        val tail: Beats?,
        val head: Beats?,
        val duration: Long,
        val tailKey: Key.Found? = null,
        val headKey: Key.Found? = null,
        val headLv: FloatArray = FloatArray(0),
        val tailLv: FloatArray = FloatArray(0),
        val tailFrom: Long = 0,
        val fullAt: Long = 0,
        val fading: Long? = null,
        val cold: Boolean = false,
        val startsCold: Boolean = false,
        val plain: Long = 0,
        val headVocalMask: FloatArray = FloatArray(0),
        val tailVocalMask: FloatArray = FloatArray(0),
        val headBass: FloatArray = FloatArray(0),
        val tailBass: FloatArray = FloatArray(0),
    )

    data class Mixing(
        val fromId: String,
        val fromCover: String?,
        val fromTitle: String,
        val fromAlbum: String,
        val intoId: String,
        val start: Long,
        val length: Long,
        val mode: String,
        val bpmFrom: Double = 0.0,
        val bpmTo: Double = 0.0,
        val beatFirst: Double = 0.0,
        val beatPeriod: Double = 0.0,
        val echoOut: Boolean = false,
        val pitchShift: Int = 0,
    ) {
        fun through(now: Long): Float? = if (length <= 0 || now >= start + length + 50) null else ((now - start).toFloat() / length).coerceIn(0f, 1f)
    }

    data class MixPoint(
        val songId: String,
        val cutMs: Long,
        val duration: Long,
        val fadeMs: Long,
        val startMs: Long = 0L,
        val speed: Double = 1.0,
        val filter: Boolean = false,
        val hold: Double = 0.0,
        val cold: Boolean = false,
        val v1: Boolean = false,
        val matched: Boolean = false,
        val echoOut: Boolean = false,
        val pitchShift: Int = 0,
        val echoPeriodMs: Long = 375L,
        val bpmFrom: Double = 0.0,
        val bpmTo: Double = 0.0,
        val beatFirst: Double = 0.0,
        val beatPeriod: Double = 0.0,
        val camelotFrom: String? = null,
        val camelotTo: String? = null,
        val note: String = "",
    )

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

    private val _endsVersion = MutableStateFlow(0)
    val endsVersion: StateFlow<Int> = _endsVersion
    private var endsLookup: ((String) -> Ends?)? = null
    fun registerEndsLookup(fn: (String) -> Ends?) { endsLookup = fn }
    fun endsOf(songId: String): Ends? = endsLookup?.invoke(songId)
    fun notifyEndsUpdated() { _endsVersion.value += 1 }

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

    /** Automix v1 gains (desktop Crossfade.gainsV1). */
    fun gainsV1(k: Double, hold: Double, matched: Boolean): Pair<Double, Double> {
        if (k >= 1.0) return 1.0 to 0.0
        val kOld = if (hold > 0.0) ((k - 0.8 * hold) / (1.0 - 0.8 * hold)).coerceIn(0.0, 1.0) else k
        val kNew = if (hold > 0.0) (k / (1.0 - 0.5 * hold)).coerceIn(0.0, 1.0) else k
        return if (matched) (sin(kNew * PI / 2.0) + kNew) / 2.0 to (cos(kOld * PI / 2.0) + 1.0 - kOld) / 2.0
        else sin(kNew * PI / 2.0) to cos(kOld * PI / 2.0)
    }

    /** Automix v2 / Crossfade / Cold gains (desktop Crossfade.gains). */
    fun gains(k: Double, hold: Double, matched: Boolean, cold: Boolean): Pair<Double, Double> {
        if (k >= 1.0) return 1.0 to 0.0
        if (cold) return sin(k * PI / 2.0) to (1.0 - k * k * k * k)
        val kOld = if (hold > 0.0) ((k - 0.8 * hold) / (1.0 - 0.8 * hold)).coerceIn(0.0, 1.0) else k
        val kNew = if (hold > 0.0) (k / (1.0 - 0.5 * hold)).coerceIn(0.0, 1.0) else k
        if (matched) {
            return sin((2.0 * kNew).coerceAtMost(1.0) * PI / 2.0) to (if (kOld < 0.5) 1.0 else cos((2.0 * kOld - 1.0) * PI / 2.0))
        }
        return sin(kNew * PI / 2.0) to cos(kOld * PI / 2.0)
    }

    fun plan(
        cur: Song,
        next: Song?,
        duration: Long,
        shuffled: Boolean,
        repeating: Int,
        queueAllSameAlbum: Boolean = true,
        es: Ends? = null,
        en: Ends? = null,
        vo: List<LongRange>? = null,
        vn: List<LongRange>? = null,
    ): MixPoint? {
        val m = _mode.value
        val dur = es?.duration?.takeIf { it > 0 } ?: duration
        if (m == OFF || repeating == Now.REPEAT_ONE || next == null || dur < FADE * 3) {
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

        val v1On = m == AUTOMIX && _v1.value
        val chosen = _lengthSec.value * 1_000L

        if (es != null && en != null) {
            if (m == AUTOMIX) {
                matched(cur, es, en, chosen, v1On, vo, vn)?.let {
                    _point.value = it
                    return it
                }
            }
            if (es.cold && !v1On) {
                val fade = if (en.startsCold) 500L else COLD
                val useEcho = m == AUTOMIX && fade >= 1_800L
                val echoMs = es.tail?.period?.let { (it * 0.5).toLong().coerceIn(220L, 460L) } ?: 375L
                return MixPoint(
                    songId = cur.id,
                    cutMs = (es.lastSound - fade).coerceAtLeast(0L),
                    duration = dur,
                    fadeMs = fade,
                    startMs = en.firstSound,
                    cold = true,
                    echoOut = useEcho,
                    echoPeriodMs = echoMs,
                    note = if (useEcho) "cold · echo-out" else "cold",
                ).also { _point.value = it }
            }
            var cut = when {
                chosen > 0 -> (es.lastSound - chosen).coerceAtLeast(es.tailFrom)
                v1On && es.plain > 0 -> es.plain
                else -> es.handover
            }
            val shift = if (m == AUTOMIX) Key.semitoneShift(es.tailKey, en.headKey) else 0
            val clash = Key.clash(es.tailKey, en.headKey) && shift == 0
            val echoMs = es.tail?.period?.let { (it * 0.5).toLong().coerceIn(220L, 460L) } ?: 375L
            val useEcho = m == AUTOMIX && !v1On
            var fade = (es.lastSound - cut).coerceIn(2_000L, maxOf(12_000L, chosen)).let {
                if (clash && chosen == 0L) it.coerceAtMost(5_000L)
                else if (useEcho && chosen == 0L) it.coerceIn(4_000L, 8_000L)
                else it
            }
            var note = buildString {
                append(if (clash) "key-clash" else "trimmed")
                if (useEcho) append(" · echo-out")
                if (shift != 0) append(" · ${if (shift > 0) "+$shift" else "$shift"}st")
            }
            if (m == AUTOMIX && !v1On && !vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
                val hold0 = ((en.fullAt - en.firstSound).toDouble() / fade).coerceIn(0.0, 0.7)
                fun check(a: Long, f: Long) = Vocals.check(vo, a.toDouble(), 1.0, vn, en.firstSound.toDouble(), f) { k -> gains(k, hold0, false, false) }
                val was = check(cut, fade)
                if (!was.clean) {
                    val lineEnd = vo.firstOrNull { cut in it }?.last?.plus(100)?.takeIf { it <= es.lastSound - 3_000L }
                    val tries = listOfNotNull(cut, lineEnd).flatMap { a ->
                        val most = (es.lastSound - a).coerceIn(2_000L, fade)
                        generateSequence(most) { it - 1_000L }.takeWhile { it >= 2_000L }.map { a to it }.toList()
                    }.filter { (a, _) -> a >= es.tailFrom }
                    val best = tries.minByOrNull { (a, f) -> check(a, f).cost + (fade - f) / 4_000.0 }
                    if (best != null) {
                        val bc = check(best.first, best.second)
                        cut = best.first
                        fade = if (bc.clash > Vocals.MOST) best.second.coerceAtMost(4_000L) else best.second
                        note += " · vocals"
                    }
                }
            }
            val hold = ((en.fullAt - en.firstSound).toDouble() / fade).coerceIn(0.0, 0.7)
            return MixPoint(
                songId = cur.id,
                cutMs = cut,
                duration = dur,
                fadeMs = fade,
                startMs = en.firstSound,
                filter = m == AUTOMIX,
                hold = hold,
                v1 = v1On,
                echoOut = useEcho,
                pitchShift = shift,
                echoPeriodMs = echoMs,
                camelotFrom = es.tailKey?.camelot,
                camelotTo = en.headKey?.camelot,
                note = note,
            ).also { _point.value = it }
        }

        // Fallback before PCM decode completes
        val baseMs = when {
            chosen > 0 -> chosen
            v1On -> 12_000L
            m == AUTOMIX -> 8_000L
            else -> 6_000L
        }
        val fadeMs = minOf(baseMs, (dur * 2 / 5).coerceAtLeast(4_000L))
        var cutMs = dur - fadeMs
        if (m == AUTOMIX && !v1On && chosen == 0L && !vo.isNullOrEmpty()) {
            val lastSung = vo.lastOrNull { it.last in (dur - 25_000L) until (dur - 3_500L) }
            if (lastSung != null) {
                val safeCut = (lastSung.last + 200L).coerceIn(dur - 14_000L, dur - 4_500L)
                if (safeCut > cutMs) cutMs = safeCut
            }
        }
        val finalFade = (dur - cutMs).coerceIn(2_000L, maxOf(12_000L, chosen))
        return MixPoint(
            songId = cur.id,
            cutMs = cutMs,
            duration = dur,
            fadeMs = finalFade,
            filter = m == AUTOMIX,
            v1 = v1On,
            note = "duration-fallback",
        ).also { _point.value = it }
    }

    private fun spectralVocalOverlap(
        e: Ends,
        outMs: Double,
        speed: Double,
        next: Ends,
        inMs: Double,
        fadeMs: Long,
        hold: Double,
    ): Double {
        if (e.tailVocalMask.isEmpty() || next.headVocalMask.isEmpty()) return 0.0
        val steps = (fadeMs / 200L).toInt().coerceIn(5, 40)
        var clash = 0.0
        for (i in 0 until steps) {
            val k = (i + 0.5) / steps
            val tOut = ((outMs + k * fadeMs * speed - e.tailFrom) / 100.0).toInt()
            val tIn = ((inMs + k * fadeMs) / 100.0).toInt()
            val vOut = e.tailVocalMask.getOrNull(tOut)?.toDouble() ?: 0.0
            val vIn = next.headVocalMask.getOrNull(tIn)?.toDouble() ?: 0.0
            val (gIn, gOut) = gains(k, hold, true, false)
            clash += (vOut * gOut) * (vIn * gIn)
        }
        return clash / steps
    }

    private fun bassDropBonus(e: Ends, atMs: Double): Double {
        if (e.tailBass.isEmpty()) return 0.0
        val idx = ((atMs - e.tailFrom) / 100.0).toInt()
        val before = (idx - 30 until idx).mapNotNull { e.tailBass.getOrNull(it)?.toDouble() }
        val after = (idx until idx + 25).mapNotNull { e.tailBass.getOrNull(it)?.toDouble() }
        if (before.size < 10 || after.size < 8) return 0.0
        val avgBefore = before.average()
        val avgAfter = after.average()
        return ((avgBefore - avgAfter) * 1.4).coerceIn(-0.4, 1.0)
    }

    private fun matched(
        s: Song,
        e: Ends,
        next: Ends,
        chosen: Long,
        v1On: Boolean,
        vo: List<LongRange>?,
        vn: List<LongRange>?,
    ): MixPoint? {
        val a = e.tail ?: return null
        val b = next.head ?: return null
        val pa = listOf(1.0, 2.0, 0.5).map { a.period * it }.minByOrNull { abs(it / b.period - 1.0) }!!
        val speed = pa / b.period
        if (speed > 1.12 || speed < 0.90) return null
        val needed = if (abs(speed - 1.0) <= 0.03) LOOSE else SURE
        if (a.sure < needed || b.sure < needed) return null

        val bar = 4.0 * b.period
        var b0 = b.downbeat
        while (b0 < next.firstSound - 60.0) b0 += bar
        while (b0 - bar >= next.firstSound - 60.0) b0 -= bar

        // Incoming entry candidates: b0 (start of groove) plus bar-locked pickup before first strong bar
        val peakHeadLoud = b.bars.take(12).maxOfOrNull { it.loud } ?: 0f
        val firstGrooveBar = if (!next.startsCold && peakHeadLoud > 0f) {
            b.bars.firstOrNull { br ->
                br.at >= b0 + 2.0 * bar && br.at <= 24_000.0 && br.loud >= peakHeadLoud * 0.72f
            }?.at
        } else null
        val firstVocalMs = vn?.firstOrNull()?.first?.toDouble() ?: Double.POSITIVE_INFINITY
        val entryCandidates = buildList {
            add(b0)
            if (firstGrooveBar != null) {
                for (barsBefore in listOf(2.0, 1.0)) {
                    val cand = b.barNear(firstGrooveBar - barsBefore * bar).coerceAtLeast(b0)
                    if (cand >= next.firstSound && cand < firstVocalMs && cand !in this) add(cand)
                }
            }
        }.distinct()

        // Outgoing phrase boundary candidates across the last 40s window
        val minTailMs = maxOf((e.tailFrom + 500L).toDouble(), a.first)
        val latest = e.lastSound - 8.0 * pa
        val outro = a.bars.withIndex().filter { (i, br) ->
            i >= 4 && br.at in maxOf(minTailMs, e.lastSound - 52.0 * pa)..latest &&
                br.loud < 0.72f * (i - 4 until i).map { a.bars[it].loud }.average()
        }.lastOrNull()?.value?.at

        val defaultPhraseBars = if (v1On) 24.0 else 16.0
        val defaultOut = (outro ?: a.barNear(e.lastSound - defaultPhraseBars * pa).let { if (it > latest) it - 4.0 * a.period else it }).let { o ->
            val f = e.fading?.toDouble() ?: return@let o
            if (o <= f - 500.0) o else a.barNear(f - 500.0).let { if (it > f - 500.0) it - 4.0 * a.period else it }
        }.coerceAtLeast(minTailMs)

        val outCandidates = buildList {
            add(defaultOut)
            if (outro != null && outro != defaultOut) add(outro)
            val barOut = 4.0 * pa
            for (barsBack in listOf(12.0, 16.0, 20.0, 24.0, 28.0)) {
                val cand = a.barNear(e.lastSound - barsBack * pa)
                if (cand in minTailMs..latest && (e.fading == null || cand <= e.fading - 500.0)) {
                    if (none { abs(it - cand) < barOut * 0.5 }) add(cand)
                }
            }
        }

        val shift = Key.semitoneShift(e.tailKey, next.headKey)
        val fit = Key.fit(e.tailKey, next.headKey) || shift != 0
        val clash = Key.clash(e.tailKey, next.headKey) && shift == 0

        fun fadeFor(o: Double, eBar: Double): Long {
            val cut = o.toLong()
            var f = (if (chosen > 0) {
                min(chosen.toDouble(), (e.lastSound - cut) / speed).toLong().coerceIn(4_000L, maxOf(4_000L, chosen))
            } else {
                min((if (fit) 28 else 20) * b.period, (e.lastSound - cut) / speed).toLong().coerceIn(5_000L, if (fit) 22_000L else 15_000L)
            }).let { len ->
                listOf(e.duration, next.duration).filter { it > 0 }.minOrNull()?.let { d -> len.coerceAtMost((d * 2 / 5).coerceAtLeast(4_000L)) } ?: len
            }
            val bounds = (eBar + 4_000.0)..(eBar + min(if (fit) 22_000.0 else 15_000.0, (e.lastSound - cut) / speed))
            val drop = b.bars.withIndex().firstOrNull { (j, br) ->
                j >= 2 && j + 1 < b.bars.size && br.at >= eBar + 2.0 * bar && br.at in bounds &&
                    (b.bars[j].loud + b.bars[j + 1].loud) >= 1.24f * (b.bars[j - 1].loud + b.bars[j - 2].loud)
            }?.value?.at
            if (drop != null && b.sure >= LOOSE && chosen == 0L && !v1On) {
                f = (drop - eBar).toLong().coerceIn(4_000L, 18_000L)
            }
            return f
        }

        // Score every (outBar, entryBar) pair across phrase bass-drop, lyric vocal-clash, and spectral vocal-mask clash
        var bestOut = defaultOut
        var bestEntry = entryCandidates.first()
        var bestFade = fadeFor(bestOut, bestEntry)
        var bestScore = Double.NEGATIVE_INFINITY

        for (o in outCandidates) {
            if (o < minTailMs) continue
            for (eBar in entryCandidates) {
                val f = fadeFor(o, eBar)
                if (f < 4_000L) continue
                val hold0 = ((next.fullAt - eBar).coerceAtLeast(0.0) / f).coerceIn(0.0, 0.7)
                val lyricCost = if (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
                    Vocals.check(vo, o, speed, vn, eBar, f) { k -> gains(k, hold0, true, false) }.cost
                } else 0.0
                val specCost = spectralVocalOverlap(e, o, speed, next, eBar, f, hold0) * 1.8
                val dropBonus = bassDropBonus(e, o)
                val cueBonus = if (eBar > b0 + 500.0) 0.25 else 0.0
                val defaultBonus = if (abs(o - defaultOut) < 100.0) 0.18 else 0.0
                val totalScore = dropBonus + cueBonus + defaultBonus - lyricCost - specCost
                if (totalScore > bestScore) {
                    bestScore = totalScore
                    bestOut = o
                    bestEntry = eBar
                    bestFade = f
                }
            }
        }

        var out = bestOut
        var entryBar = bestEntry
        var cut = out.toLong()
        var fade = bestFade
        if (cut < minTailMs.toLong()) return null

        // Fine vocal safety pass around the winning phrase boundary if lyric clash remains high
        if (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
            val hold0 = ((next.fullAt - entryBar).coerceAtLeast(0.0) / fade).coerceIn(0.0, 0.7)
            fun check(o: Double, f: Long) = Vocals.check(vo, o, speed, vn, entryBar, f) { k -> gains(k, hold0, true, false) }
            val wasCheck = check(out, fade)
            if (!wasCheck.clean) {
                val step = (4.0 * b.period).toLong().coerceAtLeast(1_000L)
                val tries = buildList {
                    var f = fade - step
                    while (f >= 4_000L) { add(out to f); f -= step }
                    for (k in listOf(-2, -1, 1, -3)) add(out + k * 4.0 * a.period to fade)
                }.mapNotNull { (o, f) ->
                    val c2 = o.toLong()
                    val f2 = min(f.toDouble(), (e.lastSound - c2) / speed).toLong()
                    (o to f2).takeIf { o <= latest + 1.0 && c2 >= minTailMs.toLong() && f2 >= 4_000L }
                }
                val safe = tries.firstOrNull { (o, f) -> check(o, f).clean }
                    ?: tries.minByOrNull { (o, f) -> check(o, f).cost }?.takeIf { (o, f) -> check(o, f).cost < wasCheck.cost }
                if (safe != null) {
                    out = safe.first
                    cut = out.toLong()
                    fade = safe.second
                }
            }
        }

        val entryMs = entryBar.toLong().coerceAtLeast(0L)
        val hold = ((next.fullAt - entryBar).coerceAtLeast(0.0) / fade).coerceIn(0.0, 0.7)
        val speedStr = ((speed * 1000.0).roundToLong() / 1000.0).toString()
        val bpmA = ((a.bpm * 10.0).roundToLong() / 10.0)
        val bpmB = ((b.bpm * 10.0).roundToLong() / 10.0)
        val keys = listOfNotNull(e.tailKey?.camelot, next.headKey?.camelot).takeIf { it.size == 2 }?.joinToString("->")
        val note = buildString {
            append("beat ${bpmA}->${bpmB}bpm ${speedStr}x")
            if (entryMs > 1_000L) append(" · cue ${(entryMs / 100) / 10.0}s")
            if (shift != 0) append(" · ${if (shift > 0) "+$shift" else "$shift"}st")
            if (keys != null) append(" · $keys")
            if (clash) append(" · clash-filter")
        }
        return MixPoint(
            songId = s.id,
            cutMs = cut,
            duration = e.duration,
            fadeMs = fade,
            startMs = entryMs,
            speed = speed,
            filter = clash,
            hold = hold,
            cold = false,
            v1 = v1On,
            matched = true,
            echoOut = false,
            pitchShift = shift,
            echoPeriodMs = (a.period * 0.5).toLong().coerceIn(220L, 460L),
            bpmFrom = a.bpm,
            bpmTo = b.bpm,
            beatFirst = entryBar,
            beatPeriod = b.period,
            camelotFrom = e.tailKey?.camelot,
            camelotTo = next.headKey?.camelot,
            note = note,
        )
    }

    fun setPoint(p: MixPoint?) { _point.value = p }

    fun beginFade(
        from: Song,
        into: Song,
        lengthMs: Long,
        note: String = "",
        bpmFrom: Double = 0.0,
        bpmTo: Double = 0.0,
        beatFirst: Double = 0.0,
        beatPeriod: Double = 0.0,
        echoOut: Boolean = false,
        pitchShift: Int = 0,
    ) {
        _point.value = null
        _mixing.value = Mixing(
            fromId = from.id,
            fromCover = from.cover,
            fromTitle = from.title,
            fromAlbum = from.album,
            intoId = into.id,
            start = nowMs(),
            length = lengthMs,
            mode = _mode.value,
            bpmFrom = bpmFrom,
            bpmTo = bpmTo,
            beatFirst = beatFirst,
            beatPeriod = beatPeriod,
            echoOut = echoOut,
            pitchShift = pitchShift,
        )
        val suffix = if (note.isNotBlank()) " · $note" else ""
        record("${from.title.lowercase()} -> ${into.title.lowercase()} · ${_mode.value} ${(lengthMs / 100) / 10.0}s$suffix")
    }

    fun syncStart(elapsedMs: Long) {
        val m = _mixing.value ?: return
        _mixing.value = m.copy(start = nowMs() - elapsedMs)
    }

    fun clearFade() { _mixing.value = null }
}
