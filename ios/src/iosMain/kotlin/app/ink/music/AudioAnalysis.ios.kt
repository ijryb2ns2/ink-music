@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package app.ink.music

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import platform.AVFAudio.AVFormatIDKey
import platform.AVFAudio.AVLinearPCMBitDepthKey
import platform.AVFAudio.AVLinearPCMIsBigEndianKey
import platform.AVFAudio.AVLinearPCMIsFloatKey
import platform.AVFAudio.AVLinearPCMIsNonInterleaved
import platform.AVFAudio.AVNumberOfChannelsKey
import platform.AVFAudio.AVSampleRateKey
import platform.AVFoundation.AVAssetReader
import platform.AVFoundation.AVAssetReaderStatusReading
import platform.AVFoundation.AVAssetReaderTrackOutput
import platform.AVFoundation.AVAssetTrack
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.AVURLAssetPreferPreciseDurationAndTimingKey
import platform.AVFoundation.tracksWithMediaType
import platform.CoreAudioTypes.kAudioFormatLinearPCM
import platform.CoreFoundation.CFRelease
import platform.CoreMedia.CMBlockBufferCopyDataBytes
import platform.CoreMedia.CMBlockBufferGetDataLength
import platform.CoreMedia.CMSampleBufferGetDataBuffer
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.CMTimeRangeMake
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataWithBytes
import platform.Foundation.downloadTaskWithURL
import kotlin.coroutines.resume
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sqrt

/** Swift-backed real-time crossover, vocal-pocket EQ, Echo-Out, Reverb/Repeater FX, and Signalsmith pitch-shift driver. */
interface AudioCrossoverDriver {
    fun attach(item: AVPlayerItem, slot: Int)
    fun setCutoffs(slot: Int, highPassHz: Float, lowPassHz: Float)
    fun setMixEffects(
        slot: Int,
        vocalCutDb: Float,
        dryGain: Float,
        echoWet: Float,
        echoDelayMs: Float,
        echoFeedback: Float,
        pitchSemitones: Float,
        pitchEngaged: Boolean,
    )
    fun setRemixFx(
        slot: Int,
        reverbWet: Float,
        reverbDecay: Float,
        repeaterMix: Float,
        repeaterSliceMs: Float,
    )
    fun setToneEq(bassDb: Float, midDb: Float, trebleDb: Float, spaceWet: Float)
    fun setLiveFx(
        filterNorm: Float,
        echoWet: Float,
        reverbWet: Float,
        pitchSemitones: Float,
        stutterMix: Float,
        stutterSliceMs: Float,
    )
    fun currentAudioLevel(): Float
    fun pitchLatencyMs(slot: Int): Double
    fun isItemReady(item: AVPlayerItem, requireBuffered: Boolean): Boolean
    fun isTapReady(slot: Int): Boolean
    fun isSpareReady(slot: Int): Boolean
    fun prepareSpare(player: AVPlayer, item: AVPlayerItem, slot: Int, seekSeconds: Double, rate: Float)
    fun startPrepared(player: AVPlayer, rate: Float)
}

object AudioFilterBridge {
    var driver: AudioCrossoverDriver? = null
        set(value) {
            field = value
            if (value != null) {
                TonePrefs.registerApplier { bass, mid, treble, space ->
                    value.setToneEq(bass, mid, treble, space)
                }
                LiveFx.registerApplier { f, echo, rev, pitch, stutterMix, sliceMs ->
                    value.setLiveFx(f, echo, rev, pitch, stutterMix, sliceMs)
                }
            }
        }
}

/** Swift-backed neural Beat This! + vDSP onset phase-locked beat & downbeat detector. */
interface AudioBeatDriver {
    fun isReady(): Boolean
    fun analyze(pcmData: NSData, sampleRate: Int, startMs: Long): String?
}

object AudioBeatBridge {
    var driver: AudioBeatDriver? = null
}

/**
 * Downloads audio files into a bounded LRU cache (`mix-cache/`) and decodes the head 32 s + tail 75 s
 * at 22,050 Hz mono PCM via AVAssetReader, feeding Automix silence/cold/fade/beat/key/phrase analysis.
 */
object AudioAnalysis {
    private const val RATE = 22_050
    private const val MAX_FILE_BYTES = 32L * 1024L * 1024L
    private const val MAX_CACHE_BYTES = 96L * 1024L * 1024L
    private val EXTS = listOf("m4a", "mp3", "flac", "ogg", "wav")

    private val guard = Guard()
    private val downloadGate = Semaphore(2)
    private val analysisGate = Semaphore(1)
    private val endsMap = HashMap<String, Automix.Ends>()
    private val pathCache = HashMap<String, String?>()
    private val inFlight = HashSet<String>()
    private val attempts = HashMap<String, Int>()
    private var lastPruneAt = 0L
    private val cacheDir get() = File(Here.dir, "mix-cache")

    fun endsOf(songId: String): Automix.Ends? = guard.run { endsMap[songId] }

    fun needsPrepare(songId: String, needBeats: Boolean): Boolean = guard.run {
        val existing = endsMap[songId]
        if (existing != null && (!needBeats || (existing.tail != null && existing.head != null))) return@run false
        if (songId in inFlight) return@run false
        if ((attempts[songId] ?: 0) >= 3) return@run false
        true
    }

    private fun keyFor(songId: String): String = sha1(songId.encodeToByteArray()).hex().take(24)

    fun cachedPath(songId: String): String? {
        var hit = false
        var cached: String? = null
        guard.run {
            if (songId in pathCache) {
                hit = true
                cached = pathCache[songId]
            }
        }
        if (hit) return cached
        val key = keyFor(songId)
        var found: String? = null
        for (ext in EXTS) {
            val f = File(cacheDir, "$key.$ext")
            if (f.exists() && f.length() > 16_384L) {
                found = f.getPath()
                break
            }
        }
        guard.run {
            if (pathCache.size > 200) pathCache.clear()
            pathCache[songId] = found
        }
        return found
    }

    fun dropCached(songId: String) {
        val key = keyFor(songId)
        for (ext in EXTS) {
            runCatching { File(cacheDir, "$key.$ext").delete() }
        }
        guard.run {
            pathCache.remove(songId)
            endsMap.remove(songId)
            attempts.remove(songId)
        }
    }

    suspend fun prepare(
        s: Song,
        streamUrl: String,
        needBeats: Boolean,
        onReady: () -> Unit,
    ) {
        if (s.kind == "station" || s.kind == "episode") return
        val shouldStart = guard.run {
            val existing = endsMap[s.id]
            if (existing != null && (!needBeats || (existing.tail != null && existing.head != null))) return@run false
            if (s.id in inFlight) return@run false
            if ((attempts[s.id] ?: 0) >= 3) return@run false
            inFlight += s.id
            true
        }
        if (!shouldStart) return
        try {
            val offlineLocal = Offline.filePath(s)
            val streamLocal = streamUrl.removePrefix("file://").takeIf { streamUrl.startsWith("file://") }
            val localOnly = offlineLocal ?: streamLocal
            if (localOnly == null && cachedPath(s.id) == null && s.kind == "youtube" && Tube.backoffRemainingMs() > 0L) {
                return
            }
            val path = localOnly ?: cachedPath(s.id) ?: downloadGate.withPermit {
                cachedPath(s.id) ?: download(s.id, streamUrl)
            }
            if (path == null) {
                guard.run { attempts[s.id] = (attempts[s.id] ?: 0) + 1 }
                return
            }
            val knownDur = s.duration.takeIf { it > 0L }
                ?: (if (s.kind == "youtube") Tube.streamDuration(s.id) else null)
                ?: 0L
            val parsed = analysisGate.withPermit {
                Here.off { computeEnds(path, knownDur, needBeats) }
            }
            if (parsed != null) {
                guard.run {
                    if (endsMap.size > 40) {
                        val drop = endsMap.keys.take(16)
                        drop.forEach { endsMap.remove(it); attempts.remove(it) }
                    }
                    endsMap[s.id] = parsed
                    attempts.remove(s.id)
                }
                Automix.recordSignature(s.id, parsed)
                Automix.notifyEndsUpdated()
                onReady()
            } else {
                // Remove unreadable/corrupt mix-cache file (never delete permanent Offline files)
                if (localOnly == null) {
                    runCatching { File(path).delete() }
                    guard.run { pathCache.remove(s.id) }
                }
                guard.run { attempts[s.id] = (attempts[s.id] ?: 0) + 1 }
            }
        } finally {
            guard.run { inFlight -= s.id }
        }
    }

    private val clenRe = Regex("""[?&]clen=(\d+)""")

    private fun fullStreamUrl(url: String): String {
        if ("googlevideo.com" !in url || "range=" in url) return url
        val len = clenRe.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return url
        return if (len > 0L) "$url&range=0-${len - 1}" else url
    }

    private suspend fun download(songId: String, url: String): String? {
        val u = NSURL.URLWithString(fullStreamUrl(url)) ?: return null
        cacheDir.mkdirs()
        pruneCache()
        val key = keyFor(songId)
        return suspendCancellableCoroutine { cont ->
            val task = NSURLSession.sharedSession.downloadTaskWithURL(u) { tmpUrl, response, error ->
                if (error != null || tmpUrl == null) {
                    cont.resume(null)
                    return@downloadTaskWithURL
                }
                val http = response as? NSHTTPURLResponse
                val code = http?.statusCode?.toInt() ?: 200
                if (code == 429) {
                    Tube.invalidateStream(songId)
                    guard.run { attempts[songId] = 3 }
                    cont.resume(null)
                    return@downloadTaskWithURL
                }
                if (code == 403 || code == 410) {
                    Tube.invalidateStream(songId)
                    cont.resume(null)
                    return@downloadTaskWithURL
                }
                if (code >= 400) {
                    cont.resume(null)
                    return@downloadTaskWithURL
                }
                val expectedLen = http?.expectedContentLength ?: -1L
                if (expectedLen > MAX_FILE_BYTES) {
                    cont.resume(null)
                    return@downloadTaskWithURL
                }
                val mime = http?.MIMEType?.lowercase().orEmpty()
                val ext = when {
                    "mpeg" in mime || "mp3" in mime -> "mp3"
                    "flac" in mime -> "flac"
                    "ogg" in mime -> "ogg"
                    "wav" in mime -> "wav"
                    else -> "m4a"
                }
                val destFile = File(cacheDir, "$key.$ext")
                val destUrl = NSURL.fileURLWithPath(destFile.getPath())
                val fm = NSFileManager.defaultManager
                runCatching { fm.removeItemAtURL(destUrl, null) }
                val moved = fm.moveItemAtURL(tmpUrl, destUrl, null)
                if (moved && destFile.exists() && destFile.length() in 16_384L..MAX_FILE_BYTES) {
                    val p = destFile.getPath()
                    guard.run { pathCache[songId] = p }
                    cont.resume(p)
                } else {
                    destFile.delete()
                    cont.resume(null)
                }
            }
            cont.invokeOnCancellation { task.cancel() }
            task.resume()
        }
    }

    private fun pruneCache() {
        val now = nowMs()
        if (now - lastPruneAt < 60_000L) return
        lastPruneAt = now
        val files = cacheDir.listFiles()?.toList().orEmpty()
        var total = files.sumOf { it.length() }
        if (total <= MAX_CACHE_BYTES) return
        var pruned = false
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES * 3 / 4) break
            val len = f.length()
            if (f.delete()) {
                total -= len
                pruned = true
            }
        }
        if (pruned) guard.run { pathCache.clear() }
    }

    private fun detectBeats(pcm: FloatArray, startMs: Long): Automix.Beats? {
        if (pcm.size < RATE * 6) return null
        val driver = AudioBeatBridge.driver
        if (driver != null && driver.isReady()) {
            val maxNeural = RATE * 42
            val sliceStart = (pcm.size - maxNeural).coerceAtLeast(0)
            val sliceStartMs = startMs + sliceStart.toLong() * 1000L / RATE
            val neuralPcm = if (sliceStart == 0) pcm else pcm.copyOfRange(sliceStart, pcm.size)
            val pcmData = neuralPcm.usePinned { pinned ->
                NSData.dataWithBytes(pinned.addressOf(0), (neuralPcm.size * 4).convert())
            }
            val raw = driver.analyze(pcmData, RATE, sliceStartMs)
            if (raw != null) {
                val parts = raw.split(',').mapNotNull { it.toDoubleOrNull() }
                if (parts.size >= 4) {
                    val period = parts[0]
                    val first = parts[1]
                    val sure = parts[2]
                    val downbeat = parts[3]
                    if (period in 250.0..1500.0 && sure >= 0.5) {
                        val bars = Beat.barsOf(pcm, RATE, startMs, downbeat, period)
                        return Automix.Beats(period, first, sure, downbeat, bars)
                    }
                }
            }
        }
        return Beat.find(pcm, RATE, startMs, model = false)?.let {
            Automix.Beats(it.period, it.first, it.sure, it.downbeat, it.bars)
        }
    }

    private fun computeEnds(path: String, fallbackDurationMs: Long, needBeats: Boolean): Automix.Ends? {
        val tailDecoded = decodeSlice(path, -75.0, 75.0, fallbackDurationMs) ?: return null
        val endPcm = tailDecoded.first
        val dur = tailDecoded.second.takeIf { it > 0L } ?: fallbackDurationMs
        if (dur < 18_000L || endPcm.size < RATE) return null
        val start = (dur - 75_000L).coerceAtLeast(0L)
        val headPcm = decodeSlice(path, 0.0, 32.0, dur)?.first
        val end = levels(endPcm)
        val window = 50L
        val loud = end.maxOrNull() ?: return null
        val lastIdx = end.indexOfLast { it > -50f }.takeIf { it >= 0 } ?: return null
        val lastSound = start + (lastIdx + 1) * window

        val quietIdx = (0..lastIdx).firstOrNull { i -> (i..lastIdx).all { end[it] < loud - 15f } }
        val quiet = quietIdx?.let { start + it * window }

        val fading = run {
            if (lastIdx < 200) return@run null
            val pw = end.map { 10.0.pow(it / 10.0) }
            val sec = (0..lastIdx - 20).map { i -> 10.0 * log10((i until i + 20).sumOf { pw[it] } / 20.0 + 1e-12) }
            val bodyLen = (sec.size * 2 / 3).coerceIn(100, 900).coerceAtMost(sec.size)
            val body = sec.take(bodyLen).sorted().let { it[(it.size * 0.8).toInt().coerceAtMost(it.size - 1)] }
            val from = sec.indices.firstOrNull { i -> (i until sec.size).all { sec[it] < body - 4.0 } } ?: return@run null
            if (sec.last() > body - 10.0 || sec.size - from < 60) null else start + from * window
        }

        val cold = lastIdx >= 200 && fading == null && run {
            val pw = end.map { 10.0.pow(it / 10.0) }
            val sec = (0..lastIdx - 19).map { i -> 10.0 * log10((i until i + 20).sumOf { pw[it] } / 20.0 + 1e-12) }
            val usual = sec.sorted()[(sec.size * 0.9).toInt().coerceAtMost(sec.size - 1)]
            sec.last() >= usual - 6.0
        }

        val plain = listOfNotNull(lastSound - 6_000L, quiet?.minus(1_000L), fading?.minus(500L)).minOrNull()!!.coerceAtLeast(start)
        val handover = if (cold) (lastSound - 2_000L).coerceAtLeast(start) else plain

        val firstSound = headPcm?.let { levels(it) }?.indexOfFirst { it > -50f }?.takeIf { it > 0 }?.let { it * window }?.takeIf { it >= 400L } ?: 0L
        val headLv = headPcm?.let { levels(it) }.orEmpty()
        val fullAt = if (headLv.size < 40) 0L else {
            val lv = headLv.map { 10.0.pow(it / 10.0) }
            val sec = (0..lv.size - 20).map { i -> 10.0 * log10((i until i + 20).sumOf { lv[it] } / 20.0 + 1e-12) }
            val usual = sec.sorted()[(sec.size * 0.9).toInt().coerceAtMost(sec.size - 1)]
            sec.indexOfFirst { it >= usual - 6.0 }.coerceAtLeast(0) * 50L
        }
        val startsCold = headPcm != null && firstSound < 500L && fullAt <= firstSound + 500L

        val tailBeats = if (needBeats) detectBeats(endPcm, start) else null
        val headBeats = if (needBeats) headPcm?.let { detectBeats(it, 0L) } else null

        val tailKey = Key.find(endPcm, RATE)
        val headKey = headPcm?.let { Key.find(it, RATE) }
        val (tailVocalMask, tailBass) = Beat.vocalBassProfile(endPcm, RATE)
        val (headVocalMask, headBass) = headPcm?.let { Beat.vocalBassProfile(it, RATE) } ?: (FloatArray(0) to FloatArray(0))
        val tailPhrases = tailBeats?.bars?.takeIf { it.size >= 8 }?.let { Beat.phraseBounds(endPcm, RATE, start, it) } ?: LongArray(0)
        val headPhrases = if (headPcm != null && headBeats != null && headBeats.bars.size >= 8) {
            Beat.phraseBounds(headPcm, RATE, 0L, headBeats.bars)
        } else LongArray(0)
        val tailDb = Beat.lufsDb(endPcm)
        val headDb = headPcm?.let { Beat.lufsDb(it) } ?: tailDb

        return Automix.Ends(
            lastSound = lastSound,
            handover = handover,
            firstSound = firstSound,
            tail = tailBeats,
            head = headBeats,
            duration = dur,
            tailKey = tailKey,
            headKey = headKey,
            headLv = headLv.toFloatArray(),
            tailLv = end.toFloatArray(),
            tailFrom = start,
            fullAt = fullAt,
            fading = fading,
            cold = cold,
            startsCold = startsCold,
            plain = plain,
            headVocalMask = headVocalMask,
            tailVocalMask = tailVocalMask,
            headBass = headBass,
            tailBass = tailBass,
            tailPhrases = tailPhrases,
            headPhrases = headPhrases,
            tailDb = tailDb,
            headDb = headDb,
        )
    }

    private fun levels(p: FloatArray): List<Float> {
        val per = RATE / 20
        return (0 until p.size / per).map { w ->
            var sum = 0.0
            for (k in w * per until (w + 1) * per) sum += p[k] * p[k]
            (20.0 * log10(sqrt(sum / per).coerceAtLeast(1e-9))).toFloat()
        }
    }

    private fun decodeSlice(path: String, fromSec: Double, lengthSec: Double, knownDurationMs: Long = 0L): Pair<FloatArray, Long>? = runCatching {
        val url = NSURL.fileURLWithPath(path)
        val asset = AVURLAsset.URLAssetWithURL(url, mapOf(AVURLAssetPreferPreciseDurationAndTimingKey to true))
        val rawDurSec = CMTimeGetSeconds(asset.duration).takeIf { !it.isNaN() && it > 0.0 } ?: return null
        val rawDurMs = (rawDurSec * 1000.0).toLong()
        // YouTube fragmented MP4 (itag 140) headers can report ~2x asset.duration in CoreMedia; clamp to known metadata duration
        val durMs = if (knownDurationMs > 5_000L && kotlin.math.abs(rawDurMs - knownDurationMs) > 15_000L) knownDurationMs else rawDurMs
        val durSec = durMs / 1000.0
        val track = asset.tracksWithMediaType(AVMediaTypeAudio).firstOrNull() as? AVAssetTrack ?: return null
        val reader = AVAssetReader(asset = asset, error = null)
        val startSec = if (fromSec < 0.0) (durSec + fromSec).coerceAtLeast(0.0) else fromSec.coerceIn(0.0, durSec)
        val readLenSec = lengthSec.coerceAtMost((durSec - startSec).coerceAtLeast(0.0))
        if (readLenSec <= 0.5) return null
        reader.timeRange = CMTimeRangeMake(CMTimeMakeWithSeconds(startSec, 600), CMTimeMakeWithSeconds(readLenSec, 600))
        val settings: Map<Any?, Any?> = mapOf(
            AVFormatIDKey to kAudioFormatLinearPCM,
            AVSampleRateKey to RATE,
            AVNumberOfChannelsKey to 1,
            AVLinearPCMBitDepthKey to 32,
            AVLinearPCMIsFloatKey to true,
            AVLinearPCMIsBigEndianKey to false,
            AVLinearPCMIsNonInterleaved to false,
        )
        val output = AVAssetReaderTrackOutput(track = track, outputSettings = settings)
        output.alwaysCopiesSampleData = false
        if (!reader.canAddOutput(output)) return null
        reader.addOutput(output)
        if (!reader.startReading()) return null

        val chunks = ArrayList<FloatArray>()
        var totalFloats = 0
        try {
            while (reader.status == AVAssetReaderStatusReading) {
                val sb = output.copyNextSampleBuffer() ?: break
                try {
                    val block = CMSampleBufferGetDataBuffer(sb)
                    if (block != null) {
                        val byteLen = CMBlockBufferGetDataLength(block).toInt()
                        if (byteLen >= 4) {
                            val n = byteLen / 4
                            val buf = FloatArray(n)
                            buf.usePinned { pinned ->
                                CMBlockBufferCopyDataBytes(block, 0u, (n * 4).convert(), pinned.addressOf(0))
                            }
                            chunks += buf
                            totalFloats += n
                        }
                    }
                } finally {
                    CFRelease(sb)
                }
            }
        } finally {
            reader.cancelReading()
        }
        if (totalFloats < RATE / 2) return null
        val out = FloatArray(totalFloats)
        var off = 0
        for (c in chunks) {
            c.copyInto(out, off)
            off += c.size
        }
        out to durMs
    }.getOrNull()

    fun rideDb(fromId: String, intoId: String, cutMs: Long, startMs: Long, fadeMs: Long): Double {
        val old = endsOf(fromId) ?: return 0.0
        val new = endsOf(intoId) ?: return 0.0
        fun mean(lv: FloatArray, from: Long, to: Long, at: Long): Double? {
            val a = ((from - at) / 50L).toInt().coerceAtLeast(0)
            val b = ((to - at) / 50L).toInt().coerceAtMost(lv.size)
            if (b - a < 10) return null
            return 10.0 * log10((a until b).sumOf { 10.0.pow(lv[it] / 10.0) } / (b - a))
        }
        val o = mean(old.tailLv, cutMs, cutMs + fadeMs, old.tailFrom) ?: return 0.0
        val w = mean(new.headLv, startMs, startMs + fadeMs, 0L) ?: return 0.0
        return (o - w).coerceIn(-6.0, 0.0)
    }

    fun keepFactor(
        fromId: String,
        intoId: String,
        oldMs: Double,
        newMs: Double,
        gOld: Double,
        gNew: Double,
        t: Double,
        ride: Double,
    ): Double {
        val eo = endsOf(fromId) ?: return 1.0
        val en = endsOf(intoId) ?: return 1.0
        fun at(lv: FloatArray, ms: Double) = lv.getOrNull((ms / 50.0).toInt())?.let { 10.0.pow(it / 10.0) }
        val po = at(eo.tailLv, oldMs - eo.tailFrom) ?: return 1.0
        val pn = at(en.headLv, newMs) ?: return 1.0
        val sum = po * gOld * gOld + pn * gNew * gNew
        val ref = po * (1.0 - t) + pn * ride * ride * t
        return if (sum > ref * 1.26 && sum > 1e-9) sqrt(ref * 1.26 / sum).coerceIn(0.45, 1.0) else 1.0
    }
}
