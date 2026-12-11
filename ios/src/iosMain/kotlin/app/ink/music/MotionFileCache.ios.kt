@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package app.ink.music

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.AVURLAsset
import platform.AVFoundation.isPlayable
import platform.AVFoundation.tracksWithMediaType
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSDate
import platform.Foundation.NSFileHandle
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask
import platform.Foundation.closeFile
import platform.Foundation.fileHandleForWritingAtPath
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeData
import platform.UIKit.UIImage

interface LockArtworkDriver {
    fun isSupported(): Boolean
    fun supportsSlot(tall: Boolean): Boolean
    fun publishNowPlaying(
        title: String,
        artist: String,
        album: String,
        isLive: Boolean,
        durationSec: Double,
        elapsedSec: Double,
        rate: Double,
        playing: Boolean,
        queueIndex: Int,
        queueCount: Int,
        coverKey: String?,
        coverImage: UIImage?,
        animToken: String?,
    )
    fun clearNowPlaying()
    fun prepareAnimatedEntries(
        animToken: String,
        squareArtworkId: String?,
        squareVideoPath: String?,
        squarePreviewImage: UIImage?,
        tallArtworkId: String?,
        tallVideoPath: String?,
        tallPreviewImage: UIImage?,
        fallbackArtworkId: String?,
        fallbackImage: UIImage?,
    ): Boolean
}

object LockArtworkBridge {
    var driver: LockArtworkDriver? = null
}

/**
 * Downloads and caches Apple Music `.m3u8` motion artwork streams as local `.mp4` files (64 MiB LRU) so iOS 26+
 * [MPMediaItemAnimatedArtwork] can play crisp, hardware-decoded looping covers on the Lock Screen.
 */
object MotionFileCache {
    private const val MAX_CACHE_BYTES = 128L * 1024L * 1024L
    private const val MAX_VIDEO_BYTES = 35L * 1024L * 1024L
    private const val MAX_SEGMENTS = 256
    private const val AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

    private val lock = Guard()
    private val inFlight = HashMap<String, CompletableDeferred<String?>>()
    private var pinnedFiles = emptySet<String>()

    private val dir: String by lazy {
        val caches = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).firstOrNull() as? String
            ?: NSTemporaryDirectory()
        "$caches/ink/motion-mp4".also {
            NSFileManager.defaultManager.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null)
        }
    }

    private fun cacheKey(sourceUrl: String) = md5("avc1-1080:$sourceUrl")

    fun pin(urls: List<String>) {
        val names = urls.mapTo(HashSet()) { "${cacheKey(it)}.mp4" }
        lock.run { pinnedFiles = names }
    }

    fun prefetch(sourceUrl: String) {
        Here.work.launch { videoPath(sourceUrl) }
    }

    fun cachedPath(sourceUrl: String): String? {
        if (!sourceUrl.startsWith("https://")) return null
        val fileName = "${cacheKey(sourceUrl)}.mp4"
        val dest = "$dir/$fileName"
        return lock.run {
            val fm = NSFileManager.defaultManager
            if (fm.fileExistsAtPath(dest) && fileSize(fm, dest) > 1024L) {
                touchFile(fm, dest)
                dest
            } else null
        }
    }

    @Suppress("unused")
    fun fetchVideo(sourceUrl: String, completion: (String?) -> Unit) {
        Here.work.launch {
            val path = runCatching { videoPath(sourceUrl) }.getOrNull()
            completion(path)
        }
    }

    fun fetchPreviewImage(url: String): UIImage? {
        if (!url.startsWith("https://")) return null
        return runCatching {
            val r = http(url, headers = mapOf("User-Agent" to AGENT), connectMs = 8_000, readMs = 12_000)
            if (r.code in 200..299 && r.body.isNotEmpty()) UIImage.imageWithData(r.body.toNSData()) else null
        }.getOrNull()
    }

    @Suppress("unused")
    fun fetchPreview(url: String, completion: (UIImage?) -> Unit) {
        Here.work.launch {
            completion(fetchPreviewImage(url))
        }
    }

    private sealed class VideoSlot {
        data class Ready(val path: String) : VideoSlot()
        data class Pending(val waiter: CompletableDeferred<String?>, val amOwner: Boolean) : VideoSlot()
    }

    suspend fun videoPath(sourceUrl: String): String? {
        if (!sourceUrl.startsWith("https://")) return null
        val fileName = "${cacheKey(sourceUrl)}.mp4"
        val dest = "$dir/$fileName"

        val slot: VideoSlot = lock.run {
            val fm = NSFileManager.defaultManager
            if (fm.fileExistsAtPath(dest) && fileSize(fm, dest) > 1024L) {
                touchFile(fm, dest)
                return@run VideoSlot.Ready(dest)
            }
            val existing = inFlight[fileName]
            if (existing != null) {
                VideoSlot.Pending(existing, amOwner = false)
            } else {
                val created = CompletableDeferred<String?>()
                inFlight[fileName] = created
                VideoSlot.Pending(created, amOwner = true)
            }
        }
        if (slot is VideoSlot.Ready) return slot.path
        val pending = slot as VideoSlot.Pending
        if (!pending.amOwner) return pending.waiter.await()
        val waiter = pending.waiter

        val tmp = "$dir/$fileName.${nowMs()}.part.mp4"
        var result: String? = null
        try {
            if (downloadMp4(sourceUrl, tmp)) {
                val fm = NSFileManager.defaultManager
                fm.removeItemAtPath(dest, error = null)
                if (fm.moveItemAtPath(tmp, toPath = dest, error = null)) {
                    touchFile(fm, dest)
                    result = dest
                }
            }
        } catch (t: Throwable) {
            println("ink-motion-cache: ${t.message}")
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(tmp, error = null)
            lock.run { inFlight.remove(fileName) }
            waiter.complete(result)
            if (result != null) pruneCache()
        }
        return result
    }

    private data class ByteRange(val length: Long, val offset: Long) {
        val endExclusive: Long get() = offset + length
        val header: String get() = "bytes=$offset-${endExclusive - 1L}"
    }

    private data class Segment(val url: String, val range: ByteRange? = null)

    private sealed class Plan {
        data class Single(val url: String) : Plan()
        data class Parts(val parts: List<Segment>) : Plan()
    }

    private fun downloadMp4(sourceUrl: String, tmpPath: String): Boolean {
        val cleanPath = sourceUrl.substringBefore('?')
        val plan: Plan = if (cleanPath.endsWith(".mp4", ignoreCase = true)) {
            Plan.Single(sourceUrl)
        } else {
            val playlistText = fetchText(sourceUrl) ?: return false
            val (variantUrl, variantText) = if ("#EXT-X-STREAM-INF:" in playlistText) {
                val best = selectVariant(sourceUrl, playlistText) ?: return false
                best to (fetchText(best) ?: return false)
            } else {
                sourceUrl to playlistText
            }
            parseVariant(variantUrl, variantText) ?: return false
        }

        val fm = NSFileManager.defaultManager
        fm.removeItemAtPath(tmpPath, error = null)
        val wrote = when (plan) {
            is Plan.Single -> {
                val bytes = fetchBytes(plan.url, null) ?: return false
                if (bytes.size <= 1024 || bytes.size > MAX_VIDEO_BYTES) return false
                writeAll(tmpPath, listOf(bytes))
            }
            is Plan.Parts -> {
                if (!fm.createFileAtPath(tmpPath, contents = null, attributes = null)) return false
                val handle = NSFileHandle.fileHandleForWritingAtPath(tmpPath) ?: return false
                var total = 0L
                try {
                    for (seg in plan.parts) {
                        val bytes = fetchBytes(seg.url, seg.range?.header) ?: return false
                        total += bytes.size
                        if (total > MAX_VIDEO_BYTES) return false
                        if (bytes.isNotEmpty()) handle.writeData(bytes.toNSData())
                    }
                } finally {
                    handle.closeFile()
                }
                total > 1024L
            }
        }
        if (!wrote) return false
        val asset = AVURLAsset.URLAssetWithURL(NSURL.fileURLWithPath(tmpPath), options = null)
        return asset.isPlayable() && asset.tracksWithMediaType(AVMediaTypeVideo).isNotEmpty()
    }

    private fun writeAll(path: String, chunks: List<ByteArray>): Boolean {
        val fm = NSFileManager.defaultManager
        if (!fm.createFileAtPath(path, contents = null, attributes = null)) return false
        val handle = NSFileHandle.fileHandleForWritingAtPath(path) ?: return false
        try {
            for (c in chunks) if (c.isNotEmpty()) handle.writeData(c.toNSData())
        } finally {
            handle.closeFile()
        }
        return true
    }

    /**
     * Matches Orfeo's HLSArtwork.pickVariant: prefers H.264 (`avc1`) closest to 1080px width (the crispest tier
     * reliably decoded by iOS/iPadOS 26 Lock Screen hardware playback), falling back to non-avc1 only if absent.
     */
    private fun selectVariant(masterUrl: String, body: String): String? {
        data class Choice(val url: String, val isAvc: Boolean, val distance: Int, val bandwidth: Long)
        var info: String? = null
        var bestAvc: Choice? = null
        var bestOther: Choice? = null
        var fallbackUrl: String? = null

        for (raw in body.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-STREAM-INF:")) {
                info = line
            } else if (!line.startsWith("#") && info != null) {
                val url = resolveUrl(masterUrl, line)
                if (url != null && url.startsWith("https://") && url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
                    if (fallbackUrl == null) fallbackUrl = url
                    val res = Regex("""RESOLUTION=(\d+)x(\d+)""").find(info)
                    if (res != null) {
                        val w = res.groupValues[1].toInt()
                        val h = res.groupValues[2].toInt()
                        val bw = Regex("""(?:^|[:,])BANDWIDTH=(\d+)""").find(info)?.groupValues?.get(1)?.toLongOrNull() ?: Long.MAX_VALUE
                        val codecs = Regex("""CODECS="([^"]+)"""").find(info)?.groupValues?.get(1).orEmpty()
                        val isAvc = "avc1" in codecs
                        if (minOf(w, h) <= 1440) {
                            val cand = Choice(url, isAvc, kotlin.math.abs(w - 1080), bw)
                            if (isAvc) {
                                if (bestAvc == null || cand.distance < bestAvc.distance ||
                                    (cand.distance == bestAvc.distance && cand.bandwidth < bestAvc.bandwidth)) {
                                    bestAvc = cand
                                }
                            } else {
                                if (bestOther == null || cand.distance < bestOther.distance ||
                                    (cand.distance == bestOther.distance && cand.bandwidth < bestOther.bandwidth)) {
                                    bestOther = cand
                                }
                            }
                        }
                    }
                }
                info = null
            }
        }
        return bestAvc?.url ?: bestOther?.url ?: fallbackUrl
    }

    private fun parseVariant(variantUrl: String, body: String): Plan? {
        val mapUriRe = Regex("""URI="([^"]+)"""")
        val mapRangeRe = Regex("""BYTERANGE="(\d+)(?:@(\d+))?"""")
        val segRangeRe = Regex("""^#EXT-X-BYTERANGE:(\d+)(?:@(\d+))?$""")
        val keyRe = Regex("""METHOD=([^,\s]+)""")

        var initSeg: Segment? = null
        val segments = ArrayList<Segment>()
        var pendingLen: Long? = null
        var pendingOff: Long? = null
        val nextOffsetByUrl = HashMap<String, Long>()

        for (raw in body.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXT-X-KEY:")) {
                val m = keyRe.find(line)?.groupValues?.get(1)?.uppercase()
                if (m != "NONE") return null
                continue
            }
            if (line.startsWith("#EXT-X-MAP:")) {
                if (initSeg != null) return null
                val uri = mapUriRe.find(line)?.groupValues?.get(1) ?: return null
                val resolved = resolveUrl(variantUrl, uri) ?: return null
                if (!resolved.startsWith("https://") || resolved.substringBefore('?').endsWith(".ts", ignoreCase = true)) return null
                val rm = mapRangeRe.find(line)
                val range = if (rm != null) {
                    val len = rm.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
                    val off = rm.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull() ?: 0L
                    ByteRange(len, off).also { nextOffsetByUrl[resolved] = it.endExclusive }
                } else null
                initSeg = Segment(resolved, range)
                continue
            }
            if (line.startsWith("#EXT-X-BYTERANGE:")) {
                val m = segRangeRe.matchEntire(line) ?: return null
                pendingLen = m.groupValues[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
                pendingOff = m.groupValues[2].takeIf { it.isNotEmpty() }?.toLongOrNull()
                continue
            }
            if (line.startsWith("#")) continue

            if (segments.size >= MAX_SEGMENTS) return null
            val resolved = resolveUrl(variantUrl, line) ?: return null
            if (!resolved.startsWith("https://") || resolved.substringBefore('?').endsWith(".ts", ignoreCase = true)) return null
            val range = if (pendingLen != null) {
                val len = pendingLen
                val off = pendingOff ?: nextOffsetByUrl[resolved] ?: return null
                ByteRange(len, off).also { nextOffsetByUrl[resolved] = it.endExclusive }
            } else null
            pendingLen = null
            pendingOff = null
            segments += Segment(resolved, range)
        }

        if (segments.isEmpty()) return null
        val all = ArrayList<Segment>(segments.size + 1)
        initSeg?.let { all += it }
        all.addAll(segments)

        val firstUrl = all.first().url
        if (all.all { it.url == firstUrl && it.range != null }) {
            return Plan.Single(firstUrl)
        }
        return Plan.Parts(all)
    }

    private fun resolveUrl(baseUrl: String, ref: String): String? {
        val clean = ref.trim()
        if (clean.isEmpty()) return null
        val base = NSURL.URLWithString(baseUrl) ?: return null
        return NSURL.URLWithString(clean, relativeToURL = base)?.absoluteString
    }

    private fun fetchText(url: String): String? {
        val r = runCatching { http(url, headers = mapOf("User-Agent" to AGENT), connectMs = 8_000, readMs = 12_000) }.getOrNull() ?: return null
        return if (r.code in 200..299 && r.body.size <= 1024 * 1024) r.text else null
    }

    private fun fetchBytes(url: String, rangeHeader: String?): ByteArray? {
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = AGENT
        if (rangeHeader != null) headers["Range"] = rangeHeader
        val r = runCatching { http(url, headers = headers, connectMs = 10_000, readMs = 20_000) }.getOrNull() ?: return null
        return if (r.code in 200..299) r.body else null
    }

    private fun fileSize(fm: NSFileManager, path: String): Long {
        val attrs = fm.attributesOfItemAtPath(path, error = null) ?: return 0L
        return (attrs[NSFileSize] as? NSNumber)?.longLongValue ?: 0L
    }

    private fun touchFile(fm: NSFileManager, path: String) {
        fm.setAttributes(mapOf(NSFileModificationDate to NSDate()), ofItemAtPath = path, error = null)
    }

    private fun pruneCache() {
        val fm = NSFileManager.defaultManager
        val names = fm.contentsOfDirectoryAtPath(dir, error = null).orEmpty().filterIsInstance<String>()
        val pinned = lock.run { pinnedFiles }
        data class Entry(val name: String, val path: String, val size: Long, val mtime: Double)
        var total = 0L
        val entries = ArrayList<Entry>()
        val nowSec = nowMs() / 1000.0
        for (n in names) {
            val p = "$dir/$n"
            val attrs = fm.attributesOfItemAtPath(p, error = null) ?: continue
            val sz = (attrs[NSFileSize] as? NSNumber)?.longLongValue ?: 0L
            val mt = (attrs[NSFileModificationDate] as? NSDate)?.timeIntervalSince1970 ?: 0.0
            if (".part.mp4" in n || n.endsWith(".tmp")) {
                if (nowSec - mt > 300.0) fm.removeItemAtPath(p, error = null)
                continue
            }
            if (!n.endsWith(".mp4")) continue
            total += sz
            entries += Entry(n, p, sz, mt)
        }
        if (total <= MAX_CACHE_BYTES) return
        for (e in entries.sortedBy { it.mtime }) {
            if (total <= MAX_CACHE_BYTES * 3 / 4) break
            if (e.name in pinned) continue
            if (fm.removeItemAtPath(e.path, error = null)) total -= e.size
        }
    }
}
