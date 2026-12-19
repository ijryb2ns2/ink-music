package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * AutoMix v4 (James-H42 core sequencer + Foote novelty + Havenmab/cupertino-mix clean-room Apple Music DSP):
 * - On-device neural Beat This! + vDSP onset phase-locked grids + Foote multi-band phrase/section boundaries
 * - 6 transition styles: `auto`, `blend` (filter expansion + bass swap), `sweep` (high-to-low),
 *   `reverb` (filter + stereo reverb wash), `repeater` (beat-synced stutter + filter), `echo` (damped stereo dub)
 * - Wider ±16% bidirectional tempo glide, Camelot key harmony + ±2 semitone Signalsmith pitch shift
 * - Smart DJ `sequenceScore` reordering of auto-queued tracks without disturbing user-queued picks
 */
object Automix {
    const val OFF = "off"
    const val CROSSFADE = "crossfade"
    const val AUTOMIX = "automix"

    const val STYLE_AUTO = "auto"
    const val STYLE_BLEND = "blend"
    const val STYLE_SWEEP = "sweep"
    const val STYLE_REVERB = "reverb"
    const val STYLE_REPEATER = "repeater"
    const val STYLE_ECHO = "echo"
    val STYLES = listOf(STYLE_AUTO, STYLE_BLEND, STYLE_SWEEP, STYLE_REVERB, STYLE_REPEATER, STYLE_ECHO)

    enum class Stage { OFF, ANALYZING, PLANNED, ARMED, MIXING }

    val LENGTHS = listOf(0, 6, 12, 20)

    private const val FADE = 6_000L
    private const val COLD = 2_000L
    private const val SURE = Beat.SURE
    private const val LOOSE = 2.8
    private const val VOCAL_SLACK_MS = 1_500L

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
        val tailPhrases: LongArray = LongArray(0),
        val headPhrases: LongArray = LongArray(0),
        val tailDb: Double = -18.0,
        val headDb: Double = -18.0,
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
        val style: String = STYLE_BLEND,
        val bpmFrom: Double = 0.0,
        val bpmTo: Double = 0.0,
        val beatFirst: Double = 0.0,
        val beatPeriod: Double = 0.0,
        val echoOut: Boolean = false,
        val pitchShift: Int = 0,
        val synced: Boolean = false,
    ) {
        fun through(now: Long): Float? = when {
            length <= 0 -> null
            now >= start + length + 50 -> null
            !synced -> 0f
            else -> ((now - start).toFloat() / length).coerceIn(0f, 1f)
        }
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
        val matched: Boolean = false,
        val echoOut: Boolean = false,
        val style: String = STYLE_BLEND,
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

    private val _style = MutableStateFlow(
        Store.get("transitions.style")?.takeIf { it in STYLES } ?: STYLE_AUTO,
    )
    val style: StateFlow<String> = _style

    private val _records = MutableStateFlow(Store.get("transitions.records") == "1")
    val records: StateFlow<Boolean> = _records

    private val _lengthSec = MutableStateFlow(
        Store.get("transitions.length")?.toIntOrNull()?.let { saved ->
            if (saved in LENGTHS) saved else when (saved) { 3, 5, 8 -> 6; else -> 0 }
        } ?: 0,
    )
    val lengthSec: StateFlow<Int> = _lengthSec

    private val _beatMonitor = MutableStateFlow(Store.get("transitions.beatMonitor") != "0")
    val beatMonitor: StateFlow<Boolean> = _beatMonitor

    private val _mixing = MutableStateFlow<Mixing?>(null)
    val mixing: StateFlow<Mixing?> = _mixing

    private val _point = MutableStateFlow<MixPoint?>(null)
    val point: StateFlow<MixPoint?> = _point

    data class TrackSig(
        val bpm: Int,
        val camelot: String?,
        val pc: Int = -1,
        val minor: Boolean = false,
        val db: Double = -18.0,
    )

    private val _signatures = MutableStateFlow<Map<String, TrackSig>>(emptyMap())
    val signatures: StateFlow<Map<String, TrackSig>> = _signatures
    private val sigFile get() = File(Here.dir, "mix-index.json")
    private var sigsLoaded = false

    fun loadSignatures() {
        if (sigsLoaded) return
        sigsLoaded = true
        runCatching {
            val raw = sigFile.readText()
            if (raw.isBlank()) return@runCatching
            val obj = JSONObject(raw)
            val map = HashMap<String, TrackSig>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                val o = obj.optJSONObject(id) ?: continue
                val bpm = o.optInt("bpm", 0)
                val camelot = o.optString("cam").ifEmpty { null }
                val pc = o.optInt("pc", -1)
                val minor = o.optBoolean("min", false)
                val db = o.optDouble("db", -18.0)
                if (bpm > 0 || camelot != null) {
                    map[id] = TrackSig(bpm, camelot, pc, minor, db)
                }
            }
            if (map.isNotEmpty()) _signatures.value = map
        }
    }

    fun signatureOf(songId: String): TrackSig? = _signatures.value[songId]

    fun recordSignature(songId: String, ends: Ends) {
        val bpmVal = (ends.tail ?: ends.head)?.takeIf { it.sure >= LOOSE }?.bpm?.roundToLong()?.toInt()?.coerceIn(45, 220) ?: 0
        val keyFound = (ends.tailKey ?: ends.headKey)?.takeIf { it.sure >= Key.SURE }
        val db = ends.tailDb
        if (bpmVal <= 0 && keyFound == null) return
        val sig = TrackSig(
            bpm = bpmVal,
            camelot = keyFound?.camelot,
            pc = keyFound?.pc ?: -1,
            minor = keyFound?.minor ?: false,
            db = db,
        )
        val cur = _signatures.value
        if (cur[songId] == sig) return
        val next = LinkedHashMap<String, TrackSig>(cur.size + 1)
        next.putAll(cur)
        next[songId] = sig
        if (next.size > 400) {
            val drop = next.keys.take(next.size - 360)
            drop.forEach { next.remove(it) }
        }
        _signatures.value = next
        runCatching {
            val obj = JSONObject()
            for ((k, v) in next) {
                val entry = JSONObject().put("bpm", v.bpm).put("db", v.db)
                if (v.camelot != null) {
                    entry.put("cam", v.camelot).put("pc", v.pc).put("min", v.minor)
                }
                obj.put(k, entry)
            }
            Keep.write(sigFile, obj.toString())
        }
    }

    /**
     * Builds a harmonically & rhythmically cohesive DJ queue starting from [seed] over [pool],
     * chaining tracks greedily by BPM proximity (including half/double time), Camelot harmonic
     * wheel distance, and loudness match using both live `Ends` and persisted `TrackSig` data.
     */
    fun buildMixRadioQueue(seed: Song, pool: List<Song>, limit: Int = 25): List<Song> {
        val sigs = _signatures.value
        val candidates = pool
            .asSequence()
            .filter { it.id != seed.id && it.kind != "station" && it.kind != "episode" && !Blocked.isBlocked(it) }
            .distinctBy { it.id }
            .toMutableList()
        if (candidates.isEmpty()) return listOf(seed)

        fun sigFor(s: Song): TrackSig? {
            val e = endsOf(s.id)
            if (e != null) {
                val bpm = (e.tail ?: e.head)?.takeIf { it.sure >= LOOSE }?.bpm?.roundToLong()?.toInt() ?: 0
                val kf = (e.tailKey ?: e.headKey)?.takeIf { it.sure >= Key.SURE }
                if (bpm > 0 || kf != null) {
                    return TrackSig(bpm, kf?.camelot, kf?.pc ?: -1, kf?.minor ?: false, e.tailDb)
                }
            }
            return sigs[s.id]
        }

        fun pairScore(a: Song, sa: TrackSig?, b: Song, sb: TrackSig?): Double {
            var sc = 0.0
            if (sa != null && sb != null) {
                if (sa.bpm > 0 && sb.bpm > 0) {
                    val ratio = listOf(1.0, 2.0, 0.5).map { sa.bpm * it }.minByOrNull { abs(it / sb.bpm - 1.0) }!! / sb.bpm
                    val gap = abs(ratio - 1.0)
                    sc += when {
                        gap <= 0.04 -> 2.2
                        gap <= 0.08 -> 1.6
                        gap <= 0.14 -> 0.8
                        gap <= 0.20 -> 0.1
                        else -> -1.4
                    }
                }
                if (sa.pc >= 0 && sb.pc >= 0) {
                    val ka = Key.Found(sa.pc, sa.minor, 1.0f)
                    val kb = Key.Found(sb.pc, sb.minor, 1.0f)
                    val dist = Key.distance(ka, kb)
                    val shift = Key.semitoneShift(ka, kb)
                    sc += when {
                        dist == 0 -> 1.5
                        dist == 1 -> 1.1
                        shift != 0 -> 0.5
                        else -> -0.8
                    }
                }
                sc -= (abs(sa.db - sb.db) / 9.0).coerceIn(0.0, 0.6)
            } else if (sb != null) {
                sc += 0.35 // prefer already-analyzed tracks so DJ transitions arm immediately
            }
            // gentle artist variety penalty so we don't repeat the same artist back-to-back unless matching tightly
            if (a.artist.isNotBlank() && a.artist.equals(b.artist, ignoreCase = true)) sc -= 0.25
            return sc
        }

        val ordered = ArrayList<Song>(minOf(limit, candidates.size + 1))
        ordered += seed
        var cur = seed
        var curSig = sigFor(seed)
        while (candidates.isNotEmpty() && ordered.size < limit) {
            var bestIdx = 0
            var bestScore = Double.NEGATIVE_INFINITY
            for (i in candidates.indices) {
                val cand = candidates[i]
                val sc = pairScore(cur, curSig, cand, sigFor(cand))
                if (sc > bestScore) {
                    bestScore = sc
                    bestIdx = i
                }
            }
            val next = candidates.removeAt(bestIdx)
            ordered += next
            cur = next
            curSig = sigFor(next)
        }
        return ordered
    }

    /**
     * Reorders an already-chosen list of [upcoming] songs greedily starting from [seed] for smoothest BPM &
     * Camelot harmonic transitions, preserving all items (including any duplicate tracks).
     */
    fun orderUpcoming(seed: Song, upcoming: List<Song>): List<Song> {
        if (upcoming.size < 2) return upcoming
        val sigs = _signatures.value
        val remaining = upcoming.toMutableList()
        fun sigFor(s: Song): TrackSig? {
            val e = endsOf(s.id)
            if (e != null) {
                val bpm = (e.tail ?: e.head)?.takeIf { it.sure >= LOOSE }?.bpm?.roundToLong()?.toInt() ?: 0
                val kf = (e.tailKey ?: e.headKey)?.takeIf { it.sure >= Key.SURE }
                if (bpm > 0 || kf != null) {
                    return TrackSig(bpm, kf?.camelot, kf?.pc ?: -1, kf?.minor ?: false, e.tailDb)
                }
            }
            return sigs[s.id]
        }
        fun pairScore(a: Song, sa: TrackSig?, b: Song, sb: TrackSig?): Double {
            var sc = 0.0
            if (sa != null && sb != null) {
                if (sa.bpm > 0 && sb.bpm > 0) {
                    val ratio = listOf(1.0, 2.0, 0.5).map { sa.bpm * it }.minByOrNull { abs(it / sb.bpm - 1.0) }!! / sb.bpm
                    val gap = abs(ratio - 1.0)
                    sc += when {
                        gap <= 0.04 -> 2.2
                        gap <= 0.08 -> 1.6
                        gap <= 0.14 -> 0.8
                        gap <= 0.20 -> 0.1
                        else -> -1.4
                    }
                }
                if (sa.pc >= 0 && sb.pc >= 0) {
                    val ka = Key.Found(sa.pc, sa.minor, 1.0f)
                    val kb = Key.Found(sb.pc, sb.minor, 1.0f)
                    val dist = Key.distance(ka, kb)
                    val shift = Key.semitoneShift(ka, kb)
                    sc += when {
                        dist == 0 -> 1.5
                        dist == 1 -> 1.1
                        shift != 0 -> 0.5
                        else -> -0.8
                    }
                }
                sc -= (abs(sa.db - sb.db) / 9.0).coerceIn(0.0, 0.6)
            } else if (sb != null) {
                sc += 0.35
            }
            if (a.artist.isNotBlank() && a.artist.equals(b.artist, ignoreCase = true)) sc -= 0.25
            return sc
        }
        val ordered = ArrayList<Song>(remaining.size)
        var cur = seed
        var curSig = sigFor(seed)
        while (remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestScore = Double.NEGATIVE_INFINITY
            for (i in remaining.indices) {
                val cand = remaining[i]
                val sc = pairScore(cur, curSig, cand, sigFor(cand))
                if (sc > bestScore) {
                    bestScore = sc
                    bestIdx = i
                }
            }
            val next = remaining.removeAt(bestIdx)
            ordered += next
            cur = next
            curSig = sigFor(next)
        }
        return ordered
    }

    private val _stage = MutableStateFlow(Stage.OFF)
    val stage: StateFlow<Stage> = _stage

    private val _endsVersion = MutableStateFlow(0)
    val endsVersion: StateFlow<Int> = _endsVersion
    private var endsLookup: ((String) -> Ends?)? = null
    private var replanHook: (() -> Unit)? = null

    fun registerEndsLookup(fn: (String) -> Ends?) { endsLookup = fn }
    fun registerReplanHook(fn: () -> Unit) { replanHook = fn }
    fun endsOf(songId: String): Ends? = endsLookup?.invoke(songId)
    fun notifyEndsUpdated() { _endsVersion.value += 1 }
    fun triggerReplan() { replanHook?.invoke() }

    private val _history = MutableStateFlow<List<String>>(emptyList())
    val history: StateFlow<List<String>> = _history

    fun said(): String? = _history.value.lastOrNull()

    fun record(line: String) {
        _history.value = (_history.value + line).takeLast(12)
    }

    fun setMode(m: String) {
        if (m !in listOf(OFF, CROSSFADE, AUTOMIX)) return
        if (_mode.value == m) return
        _mode.value = m
        Store.set("transitions", m)
        if (m == OFF) {
            _point.value = null
            _mixing.value = null
            _stage.value = Stage.OFF
        }
        replanHook?.invoke()
    }

    fun cycleMode() {
        setMode(when (_mode.value) {
            OFF -> CROSSFADE
            CROSSFADE -> AUTOMIX
            else -> OFF
        })
    }

    fun setStyle(s: String) {
        if (s !in STYLES) return
        if (_style.value == s) return
        _style.value = s
        Store.set("transitions.style", s)
        replanHook?.invoke()
    }

    fun cycleStyle() {
        val i = STYLES.indexOf(_style.value)
        setStyle(STYLES[(i + 1) % STYLES.size])
    }

    fun setRecords(on: Boolean) {
        if (_records.value == on) return
        _records.value = on
        Store.set("transitions.records", if (on) "1" else "0")
        replanHook?.invoke()
    }

    fun setLength(sec: Int) {
        val v = if (sec in LENGTHS) sec else 0
        if (_lengthSec.value == v) return
        _lengthSec.value = v
        Store.set("transitions.length", v.toString())
        replanHook?.invoke()
    }

    fun setBeatMonitor(on: Boolean) {
        _beatMonitor.value = on
        Store.set("transitions.beatMonitor", if (on) "1" else "0")
    }

    /**
     * Lily-ios AutoMix v3 equal-power skewed gain curves (`skew = 0.6`).
     * Returns `(gainIn, gainOut)` in `[0, 1]`.
     */
    fun gains(
        k: Double,
        hold: Double,
        matched: Boolean,
        cold: Boolean,
        style: String = STYLE_BLEND,
    ): Pair<Double, Double> {
        if (k >= 1.0) return 1.0 to 0.0
        if (k <= 0.0) return 0.0 to 1.0
        if (cold) return sin(k * PI / 2.0) to (1.0 - k * k * k * k)

        val kOld = if (hold > 0.0) ((k - 0.78 * hold) / (1.0 - 0.78 * hold)).coerceIn(0.0, 1.0) else k
        val kNew = if (hold > 0.0) (k / (1.0 - 0.50 * hold)).coerceIn(0.0, 1.0) else k
        val skew = 0.6

        if (matched && style == STYLE_BLEND) {
            val gIn = sin((2.0 * kNew).coerceAtMost(1.0).pow(skew) * PI / 2.0)
            val gOut = if (kOld < 0.48) 1.0 else cos(((kOld - 0.48) / 0.52).pow(1.0 / skew) * PI / 2.0)
            return gIn to gOut
        }
        if (style == STYLE_REPEATER) {
            val gIn = sin(kNew.pow(0.75) * PI / 2.0)
            val gOut = if (kOld < 0.72) 1.0 else cos(((kOld - 0.72) / 0.28).pow(1.4) * PI / 2.0)
            return gIn to gOut
        }
        if (style == STYLE_REVERB) {
            val gIn = sin(kNew.pow(0.55) * PI / 2.0)
            val gOut = cos(kOld.pow(1.45) * PI / 2.0)
            return gIn to gOut
        }
        if (style == STYLE_SWEEP) {
            val gIn = sin(kNew.pow(skew) * PI / 2.0)
            val gOut = cos(kOld.pow(1.25) * PI / 2.0)
            return gIn to gOut
        }
        val gIn = sin(kNew.pow(skew) * PI / 2.0)
        val gOut = cos(kOld.pow(1.0 / skew) * PI / 2.0)
        return gIn to gOut
    }

    private fun resolveStyle(
        preferred: String,
        matched: Boolean,
        cold: Boolean,
        clash: Boolean,
        speed: Double,
        fit: Boolean,
        vocalRisk: Boolean = false,
        danceEnergy: Boolean = false,
    ): String {
        if (preferred != STYLE_AUTO) return preferred
        return when {
            cold -> if (vocalRisk) STYLE_ECHO else STYLE_REVERB
            !matched -> if (vocalRisk) STYLE_ECHO else STYLE_REVERB
            clash -> STYLE_SWEEP
            vocalRisk -> STYLE_REVERB
            abs(speed - 1.0) > 0.08 -> STYLE_SWEEP
            danceEnergy && fit && abs(speed - 1.0) <= 0.055 -> STYLE_REPEATER
            fit && abs(speed - 1.0) <= 0.08 -> STYLE_BLEND
            else -> STYLE_REVERB
        }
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
            _stage.value = Stage.OFF
            return null
        }
        if (cur.kind == "station" || cur.kind == "episode" || next.kind == "station" || next.kind == "episode") {
            _point.value = null
            _stage.value = Stage.OFF
            return null
        }
        val consecutive = !shuffled && !_records.value && queueAllSameAlbum &&
            cur.albumId.isNotBlank() && cur.albumId == next.albumId && cur.track > 0 && next.track == cur.track + 1
        if (consecutive) {
            _point.value = null
            _stage.value = Stage.OFF
            return null
        }

        val chosen = _lengthSec.value * 1_000L
        val prefStyle = _style.value

        if (es != null && en != null) {
            if (m == AUTOMIX) {
                matched(cur, es, en, chosen, prefStyle, vo, vn)?.let {
                    _point.value = it
                    if (_mixing.value == null) _stage.value = Stage.PLANNED
                    return it
                }
            }
            if (es.cold) {
                val fade = if (en.startsCold) 600L else COLD
                val activeStyle = if (m == AUTOMIX) resolveStyle(prefStyle, matched = false, cold = true, clash = false, speed = 1.0, fit = false) else STYLE_BLEND
                val useEcho = m == AUTOMIX && activeStyle == STYLE_ECHO && fade >= 1_600L
                val echoMs = es.tail?.period?.let { (it * 0.5).toLong().coerceIn(220L, 460L) } ?: 375L
                return MixPoint(
                    songId = cur.id,
                    cutMs = (es.lastSound - fade).coerceAtLeast(0L),
                    duration = dur,
                    fadeMs = fade,
                    startMs = en.firstSound,
                    filter = m == AUTOMIX && (activeStyle == STYLE_SWEEP || activeStyle == STYLE_REVERB),
                    cold = true,
                    echoOut = useEcho,
                    style = activeStyle,
                    echoPeriodMs = echoMs,
                    note = if (useEcho) "cold · echo" else "cold · $activeStyle",
                ).also {
                    _point.value = it
                    if (_mixing.value == null) _stage.value = Stage.PLANNED
                }
            }

            val firstInVocal = vn?.firstOrNull()?.first
            val coldIncoming = en.startsCold || (firstInVocal != null && firstInVocal - en.firstSound <= 2_500L)
            val longIntroIncoming = !coldIncoming && (
                (en.fullAt - en.firstSound >= 5_000L) ||
                    (firstInVocal != null && firstInVocal - en.firstSound >= 6_000L)
                )
            val anchorEnd = minOf(es.lastSound, (es.fading ?: es.lastSound) + 1_500L)

            // Look back up to last outro vocal + 1.5 s slack (Lily-ios sungSlackSeconds) when auto length is chosen
            val lastOutVocalEnd = vo?.lastOrNull { it.last in es.tailFrom..(anchorEnd - 3_000L) }?.last
            val vocalSafeOut = lastOutVocalEnd?.let { (it + VOCAL_SLACK_MS).coerceAtMost(anchorEnd - 3_500L) }

            var cut = when {
                chosen > 0 -> (anchorEnd - chosen).coerceAtLeast(es.tailFrom)
                m == AUTOMIX && longIntroIncoming -> {
                    val targetFade = ((firstInVocal?.minus(en.firstSound)) ?: (en.fullAt - en.firstSound))
                        .coerceIn(7_500L, 16_000L)
                    val desired = (anchorEnd - targetFade).coerceAtLeast(es.tailFrom)
                    val phraseSnap = es.tailPhrases.lastOrNull { it in (desired - 4_500L)..(anchorEnd - 4_000L) }
                    val barCut = phraseSnap ?: es.tail?.barNear(desired.toDouble())?.toLong()?.coerceIn(es.tailFrom, anchorEnd - 4_000L) ?: desired
                    if (vocalSafeOut != null && vocalSafeOut in (es.tailFrom)..(anchorEnd - 4_500L)) {
                        maxOf(barCut, vocalSafeOut)
                    } else barCut
                }
                m == AUTOMIX && coldIncoming -> {
                    val desired = (anchorEnd - 4_200L).coerceAtLeast(es.tailFrom)
                    es.tailPhrases.lastOrNull { it in (desired - 2_500L)..(anchorEnd - 2_200L) }
                        ?: es.tail?.barNear(desired.toDouble())?.toLong()?.coerceIn(es.tailFrom, anchorEnd - 2_200L)
                        ?: desired
                }
                else -> es.handover
            }

            val shift = if (m == AUTOMIX) Key.semitoneShift(es.tailKey, en.headKey) else 0
            val clash = Key.clash(es.tailKey, en.headKey) && shift == 0
            val hasVocalRisk = (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) ||
                (es.tailVocalMask.isNotEmpty() && en.headVocalMask.isNotEmpty())
            val activeStyle = if (m == AUTOMIX) resolveStyle(prefStyle, matched = false, cold = false, clash = clash, speed = 1.0, fit = !clash, vocalRisk = hasVocalRisk) else STYLE_BLEND
            val echoMs = es.tail?.period?.let { (it * 0.5).toLong().coerceIn(220L, 460L) } ?: 375L
            val useEcho = m == AUTOMIX && activeStyle == STYLE_ECHO
            val useSweep = m == AUTOMIX && (activeStyle == STYLE_SWEEP || activeStyle == STYLE_REVERB || clash)

            var fade = (es.lastSound - cut).coerceIn(2_000L, maxOf(16_000L, chosen)).let {
                if (chosen > 0L) it
                else if (clash) it.coerceAtMost(5_500L)
                else if (m == AUTOMIX && coldIncoming) it.coerceIn(2_200L, 4_500L)
                else if (m == AUTOMIX && longIntroIncoming) it.coerceIn(7_500L, 16_000L)
                else if (useEcho) it.coerceIn(4_500L, 9_000L)
                else it
            }

            var note = buildString {
                append(
                    when {
                        clash -> "key-clash"
                        m == AUTOMIX && coldIncoming -> "cold-intro"
                        m == AUTOMIX && longIntroIncoming -> "intro-blend"
                        else -> "trimmed"
                    },
                )
                if (m == AUTOMIX) append(" · $activeStyle")
                if (shift != 0) append(" · ${if (shift > 0) "+$shift" else "$shift"}st")
            }

            if (m == AUTOMIX && !vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
                val hold0 = ((en.fullAt - en.firstSound).toDouble() / fade).coerceIn(0.0, 0.7)
                fun check(a: Long, f: Long) = Vocals.check(vo, a.toDouble(), 1.0, vn, en.firstSound.toDouble(), f) { k ->
                    gains(k, hold0, matched = false, cold = false, style = activeStyle)
                }
                val was = check(cut, fade)
                if (!was.clean) {
                    val lineEnd = vo.firstOrNull { cut in it }?.last?.plus(VOCAL_SLACK_MS)?.takeIf { it <= es.lastSound - 3_000L }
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
            val safeStart = en.duration.takeIf { it > 0L }?.let { d -> en.firstSound.coerceIn(0L, (d - 8_000L).coerceAtLeast(0L)) } ?: en.firstSound
            return MixPoint(
                songId = cur.id,
                cutMs = cut,
                duration = dur,
                fadeMs = fade,
                startMs = safeStart,
                filter = useSweep,
                hold = hold,
                echoOut = useEcho,
                style = activeStyle,
                pitchShift = shift,
                echoPeriodMs = echoMs,
                camelotFrom = es.tailKey?.camelot,
                camelotTo = en.headKey?.camelot,
                note = note,
            ).also {
                _point.value = it
                if (_mixing.value == null) _stage.value = Stage.PLANNED
            }
        }

        // Fallback before PCM decode completes (respects explicit overlap length + vocal slack)
        val activeStyle = if (m == AUTOMIX) {
            if (prefStyle == STYLE_AUTO) STYLE_BLEND else prefStyle
        } else STYLE_BLEND
        val baseMs = when {
            chosen > 0 -> chosen
            m == AUTOMIX -> 9_000L
            else -> 6_000L
        }
        val fadeMs = minOf(baseMs, (dur * 2 / 5).coerceAtLeast(4_000L))
        var cutMs = dur - fadeMs
        if (m == AUTOMIX && chosen == 0L && !vo.isNullOrEmpty()) {
            val lastSung = vo.lastOrNull { it.last in (dur - 45_000L) until (dur - 3_500L) }
            if (lastSung != null) {
                val safeCut = (lastSung.last + VOCAL_SLACK_MS).coerceIn(dur - 38_000L, dur - 4_500L)
                cutMs = safeCut
            }
        }
        val finalFade = (dur - cutMs).coerceIn(2_000L, maxOf(14_000L, chosen))
        return MixPoint(
            songId = cur.id,
            cutMs = cutMs,
            duration = dur,
            fadeMs = finalFade,
            filter = m == AUTOMIX && (activeStyle == STYLE_SWEEP || activeStyle == STYLE_REVERB),
            echoOut = m == AUTOMIX && activeStyle == STYLE_ECHO,
            style = activeStyle,
            note = "pending-pcm · $activeStyle",
        ).also {
            _point.value = it
            if (_mixing.value == null) _stage.value = if (m == AUTOMIX) Stage.ANALYZING else Stage.PLANNED
        }
    }

    private fun spectralVocalOverlap(
        e: Ends,
        outMs: Double,
        speed: Double,
        next: Ends,
        inMs: Double,
        fadeMs: Long,
        hold: Double,
        style: String,
    ): Double {
        if (e.tailVocalMask.isEmpty() || next.headVocalMask.isEmpty()) return 0.0
        val steps = (fadeMs / 200L).toInt().coerceIn(5, 45)
        var clash = 0.0
        for (i in 0 until steps) {
            val k = (i + 0.5) / steps
            val tOut = ((outMs + k * fadeMs * speed - e.tailFrom) / 100.0).toInt()
            val tIn = ((inMs + k * fadeMs) / 100.0).toInt()
            val vOut = e.tailVocalMask.getOrNull(tOut)?.toDouble() ?: 0.0
            val vIn = next.headVocalMask.getOrNull(tIn)?.toDouble() ?: 0.0
            val (gIn, gOut) = gains(k, hold, matched = true, cold = false, style = style)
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
        prefStyle: String,
        vo: List<LongRange>?,
        vn: List<LongRange>?,
    ): MixPoint? {
        val a = e.tail ?: return null
        val b = next.head ?: return null
        val pa = listOf(1.0, 2.0, 0.5).map { a.period * it }.minByOrNull { abs(it / b.period - 1.0) }!!
        val speed = pa / b.period
        // Wider ±16% beat-match range (cupertino-mix 0.16 log-tempo gate / James-H42 tempo ramp)
        if (speed > 1.18 || speed < 0.84) return null
        val needed = if (abs(speed - 1.0) <= 0.03) LOOSE else SURE
        if (a.sure < needed || b.sure < needed) return null

        val shift = Key.semitoneShift(e.tailKey, next.headKey)
        val fit = Key.fit(e.tailKey, next.headKey) || shift != 0
        val clash = Key.clash(e.tailKey, next.headKey) && shift == 0
        val tailBassAvg = if (e.tailBass.isNotEmpty()) e.tailBass.takeLast(min(e.tailBass.size, 150)).average() else 0.0
        val danceEnergy = a.bpm in 110.0..145.0 && tailBassAvg >= 0.42
        val provisionalStyle = resolveStyle(
            prefStyle,
            matched = true,
            cold = e.cold,
            clash = clash,
            speed = speed,
            fit = fit,
            vocalRisk = false,
            danceEnergy = danceEnergy,
        )

        val bar = 4.0 * b.period
        var b0 = b.downbeat
        while (b0 < next.firstSound - 60.0) b0 += bar
        while (b0 - bar >= next.firstSound - 60.0) b0 -= bar

        val peakHeadLoud = b.bars.take(16).maxOfOrNull { it.loud } ?: 0f
        val firstGrooveBar = if (!next.startsCold && peakHeadLoud > 0f) {
            b.bars.firstOrNull { br ->
                br.at >= b0 + 2.0 * bar && br.at <= 28_000.0 && br.loud >= peakHeadLoud * 0.72f
            }?.at
        } else null
        val firstVocalMs = vn?.firstOrNull()?.first?.toDouble() ?: Double.POSITIVE_INFINITY
        val coldIncoming = next.startsCold || (firstVocalMs.isFinite() && firstVocalMs - b0 <= 2_500.0)
        val longIntroIncoming = !coldIncoming && (
            (next.fullAt - b0 >= 5_500.0) ||
                (firstGrooveBar != null && firstGrooveBar - b0 >= 6_000.0) ||
                (firstVocalMs.isFinite() && firstVocalMs - b0 >= 6_500.0)
            )

        val entryCandidates = buildList {
            add(b0)
            for (ph in next.headPhrases) {
                val cand = b.barNear(ph.toDouble()).coerceAtLeast(b0)
                if (cand in next.firstSound.toDouble()..min(22_000.0, firstVocalMs) && none { abs(it - cand) < bar * 0.5 }) {
                    add(cand)
                }
            }
            if (firstGrooveBar != null) {
                for (barsBefore in listOf(4.0, 2.0, 1.0)) {
                    val cand = b.barNear(firstGrooveBar - barsBefore * bar).coerceAtLeast(b0)
                    if (cand >= next.firstSound && cand < firstVocalMs && none { abs(it - cand) < bar * 0.5 }) add(cand)
                }
            }
        }.distinct()

        // Search across the entire 75 s tail for Foote phrase boundaries & outro drop!
        val minTailMs = maxOf((e.tailFrom + 500L).toDouble(), a.first)
        val anchorEnd = minOf(e.lastSound.toDouble(), (e.fading?.toDouble() ?: e.lastSound.toDouble()) + 2.0 * pa)
        val latest = anchorEnd - 6.0 * pa
        val outro = a.bars.withIndex().filter { (i, br) ->
            i >= 4 && br.at in maxOf(minTailMs, anchorEnd - 104.0 * pa)..latest &&
                br.loud < 0.72f * (i - 4 until i).map { a.bars[it].loud }.average()
        }.lastOrNull()?.value?.at

        val defaultPhraseBars = when {
            coldIncoming -> 12.0
            longIntroIncoming -> 28.0
            else -> 20.0
        }
        val footeOutro = e.tailPhrases
            .map { a.barNear(it.toDouble()) }
            .lastOrNull { it in maxOf(minTailMs, anchorEnd - 96.0 * pa)..latest && (e.fading == null || it <= e.fading - 500.0) }
        val defaultOut = (footeOutro ?: outro ?: a.barNear(anchorEnd - defaultPhraseBars * pa).let { if (it > latest) it - 4.0 * a.period else it }).let { o ->
            val f = e.fading?.toDouble() ?: return@let o
            if (o <= f - 500.0) o else a.barNear(f - 500.0).let { if (it > f - 500.0) it - 4.0 * a.period else it }
        }.coerceAtLeast(minTailMs)

        val outCandidates = buildList {
            add(defaultOut)
            val barOut = 4.0 * pa
            for (ph in e.tailPhrases) {
                val cand = a.barNear(ph.toDouble())
                if (cand in minTailMs..latest && (e.fading == null || cand <= e.fading - 500.0)) {
                    if (none { abs(it - cand) < barOut * 0.5 }) add(cand)
                }
            }
            if (outro != null && none { abs(it - outro) < barOut * 0.5 }) add(outro)
            for (barsBack in listOf(8.0, 12.0, 16.0, 20.0, 24.0, 28.0, 32.0, 36.0, 44.0, 52.0, 64.0)) {
                val cand = a.barNear(anchorEnd - barsBack * pa)
                if (cand in minTailMs..latest && (e.fading == null || cand <= e.fading - 500.0)) {
                    if (none { abs(it - cand) < barOut * 0.5 }) add(cand)
                }
            }
        }

        fun fadeFor(o: Double, eBar: Double): Long {
            val cut = o.toLong()
            val availMs = ((e.lastSound - cut) / speed).coerceAtLeast(3_500.0)
            var f = (if (chosen > 0) {
                min(chosen.toDouble(), availMs).toLong().coerceIn(4_000L, maxOf(4_000L, chosen))
            } else if (coldIncoming) {
                val targetBeats = if (fit) 16 else 12
                min(targetBeats * b.period, availMs).toLong().coerceIn(3_800L, if (fit) 9_000L else 6_500L)
            } else {
                val targetBeats = if (longIntroIncoming) (if (fit) 32 else 24) else (if (fit) 28 else 20)
                min(targetBeats * b.period, availMs).toLong().coerceIn(5_000L, if (fit) 24_000L else 16_000L)
            }).let { len ->
                listOf(e.duration, next.duration).filter { it > 0 }.minOrNull()?.let { d -> len.coerceAtMost((d * 2 / 5).coerceAtLeast(4_000L)) } ?: len
            }
            if (chosen == 0L && b.sure >= LOOSE) {
                val maxDropSpan = if (coldIncoming) 10_000.0 else if (fit) 24_000.0 else 16_000.0
                val bounds = (eBar + 3_500.0)..(eBar + min(maxDropSpan, availMs))
                val drop = b.bars.withIndex().firstOrNull { (j, br) ->
                    j >= 2 && j + 1 < b.bars.size && br.at >= eBar + 1.5 * bar && br.at in bounds &&
                        (b.bars[j].loud + b.bars[j + 1].loud) >= 1.22f * (b.bars[j - 1].loud + b.bars[j - 2].loud)
                }?.value?.at
                if (drop != null) {
                    f = (drop - eBar).toLong().coerceIn(3_800L, maxDropSpan.toLong())
                } else if (longIntroIncoming && firstVocalMs.isFinite() && firstVocalMs in (eBar + 4_500.0)..(eBar + min(22_000.0, availMs))) {
                    f = (firstVocalMs - eBar).toLong().coerceIn(4_500L, 20_000L)
                }
            }
            return f
        }

        // Last sung outgoing lyric end in the outro (respect 1.5 s Lily-ios sungSlack)
        val lastOutSung = vo?.lastOrNull { it.last in minTailMs.toLong()..(anchorEnd.toLong() - 3_500L) }?.last?.toDouble()

        var bestOut = defaultOut
        var bestEntry = entryCandidates.first()
        var bestFade = fadeFor(bestOut, bestEntry)
        var bestScore = Double.NEGATIVE_INFINITY

        for (o in outCandidates) {
            if (o < minTailMs) continue
            for (eBar in entryCandidates) {
                val f = fadeFor(o, eBar)
                if (f < 3_800L) continue
                val hold0 = ((next.fullAt - eBar).coerceAtLeast(0.0) / f).coerceIn(0.0, 0.7)
                val lyricCost = if (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
                    Vocals.check(vo, o, speed, vn, eBar, f) { k ->
                        gains(k, hold0, matched = true, cold = false, style = provisionalStyle)
                    }.cost
                } else 0.0
                val specCost = spectralVocalOverlap(e, o, speed, next, eBar, f, hold0, provisionalStyle) * 1.8
                val dropBonus = bassDropBonus(e, o)
                val phraseBonus = if (e.tailPhrases.any { abs(it - o) <= 2.0 * pa }) 0.35 else 0.0
                val cueBonus = if (eBar > b0 + 500.0) 0.25 else 0.0
                val slackBonus = if (lastOutSung != null && o >= lastOutSung + VOCAL_SLACK_MS) 0.30 else 0.0
                val introFitBonus = when {
                    longIntroIncoming && f >= 8_000L -> 0.22
                    coldIncoming && f <= 7_000L -> 0.20
                    else -> 0.0
                }
                val tieBonus = if (abs(o - defaultOut) < 100.0) 0.03 else 0.0
                val totalScore = dropBonus + phraseBonus + cueBonus + slackBonus + introFitBonus + tieBonus - lyricCost - specCost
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

        val holdPrelim = ((next.fullAt - entryBar).coerceAtLeast(0.0) / fade).coerceIn(0.0, 0.7)
        val specClash = spectralVocalOverlap(e, out, speed, next, entryBar, fade, holdPrelim, provisionalStyle)
        val lyricClash = if (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
            Vocals.check(vo, out, speed, vn, entryBar, fade) { k ->
                gains(k, holdPrelim, matched = true, cold = false, style = provisionalStyle)
            }.clash.toDouble()
        } else 0.0
        val vocalRisk = specClash > 0.22 || lyricClash > Vocals.MOST * 0.65
        val activeStyle = resolveStyle(
            prefStyle,
            matched = true,
            cold = e.cold,
            clash = clash,
            speed = speed,
            fit = fit,
            vocalRisk = vocalRisk,
            danceEnergy = danceEnergy,
        )

        if (!vo.isNullOrEmpty() && !vn.isNullOrEmpty()) {
            val hold0 = ((next.fullAt - entryBar).coerceAtLeast(0.0) / fade).coerceIn(0.0, 0.7)
            fun check(o: Double, f: Long) = Vocals.check(vo, o, speed, vn, entryBar, f) { k ->
                gains(k, hold0, matched = true, cold = false, style = activeStyle)
            }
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

        val entryMs = entryBar.toLong().coerceAtLeast(0L).let { em ->
            next.duration.takeIf { it > 0L }?.let { d -> em.coerceAtMost((d - 10_000L).coerceAtLeast(0L)) } ?: em
        }
        val hold = ((next.fullAt - entryBar).coerceAtLeast(0.0) / fade).coerceIn(0.0, 0.7)
        val speedStr = ((speed * 1000.0).roundToLong() / 1000.0).toString()
        val bpmA = ((a.bpm * 10.0).roundToLong() / 10.0)
        val bpmB = ((b.bpm * 10.0).roundToLong() / 10.0)
        val keys = listOfNotNull(e.tailKey?.camelot, next.headKey?.camelot).takeIf { it.size == 2 }?.joinToString("->")
        val note = buildString {
            append("$activeStyle · ${bpmA}->${bpmB}bpm ${speedStr}x")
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
            filter = clash || activeStyle == STYLE_SWEEP || activeStyle == STYLE_REVERB || activeStyle == STYLE_REPEATER,
            hold = hold,
            cold = false,
            matched = true,
            echoOut = activeStyle == STYLE_ECHO,
            style = activeStyle,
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

    /**
     * James-H42 `MixSequencer`-inspired DJ transition compatibility score (higher = smoother mix from [a] into [b]).
     * Combines BPM proximity (including half/double time), Camelot harmonic wheel / ±2st shiftability,
     * loudness delta, and shared/featured artist continuity.
     */
    fun sequenceScore(a: Song, ea: Ends?, b: Song, eb: Ends?): Double {
        var score = 0.0
        val sameArtist = a.artist.isNotBlank() && b.artist.isNotBlank() &&
            (a.artist.equals(b.artist, ignoreCase = true) ||
                a.artist.lowercase() in b.artist.lowercase() ||
                b.artist.lowercase() in a.artist.lowercase())
        if (sameArtist) score += 0.35

        if (ea == null || eb == null) return score

        val ta = ea.tail
        val tb = eb.head
        if (ta != null && tb != null && ta.sure >= LOOSE && tb.sure >= LOOSE) {
            val ratio = listOf(1.0, 2.0, 0.5).map { ta.period * it }.minByOrNull { abs(it / tb.period - 1.0) }!! / tb.period
            val gap = abs(ratio - 1.0)
            score += when {
                gap <= 0.03 -> 1.45
                gap <= 0.07 -> 1.05
                gap <= 0.12 -> 0.55
                gap <= 0.18 -> 0.15
                else -> -0.95
            }
        }

        val ka = ea.tailKey
        val kb = eb.headKey
        if (ka != null && kb != null && ka.sure >= Key.SURE && kb.sure >= Key.SURE) {
            val dist = Key.distance(ka, kb)
            val shift = Key.semitoneShift(ka, kb)
            score += when {
                dist == 0 -> 0.90
                dist == 1 -> 0.65
                shift != 0 -> 0.35
                else -> -0.60
            }
        }

        val dbDelta = abs(ea.tailDb - eb.headDb)
        score -= (dbDelta / 8.0).coerceIn(0.0, 0.7)

        if (!ea.cold && !eb.startsCold) score += 0.15
        return score
    }

    fun setStage(s: Stage) {
        if (_stage.value != s) _stage.value = s
    }

    fun setPoint(p: MixPoint?) { _point.value = p }

    fun beginFade(
        from: Song,
        into: Song,
        lengthMs: Long,
        note: String = "",
        style: String = STYLE_BLEND,
        bpmFrom: Double = 0.0,
        bpmTo: Double = 0.0,
        beatFirst: Double = 0.0,
        beatPeriod: Double = 0.0,
        echoOut: Boolean = false,
        pitchShift: Int = 0,
    ) {
        _point.value = null
        _stage.value = Stage.MIXING
        _mixing.value = Mixing(
            fromId = from.id,
            fromCover = from.cover,
            fromTitle = from.title,
            fromAlbum = from.album,
            intoId = into.id,
            start = nowMs(),
            length = lengthMs,
            mode = _mode.value,
            style = style,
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
        _mixing.value = m.copy(start = nowMs() - elapsedMs, synced = true)
    }

    fun clearFade() {
        _mixing.value = null
        if (_mode.value == OFF) _stage.value = Stage.OFF
    }
}
