package app.ink.music

/**
 * What a system runs for YouTube's streams (2026-11-07, the iPhone): yt-dlp's solver for a stream's scrambled
 * signature and speed-limit parameter, and BotGuard for the poToken YouTube asks with each. The iPhone's are
 * JavaScriptCore and a hidden WKWebView; a test's, node.
 */
interface TubeJs {
    /** The answers to a stream's challenges (its signature `sig`, its `n`) from the player whose code is given; null if it couldn't. */
    fun solve(playerUrl: String, playerCode: String, sig: String?, n: String?): Pair<String?, String?>?
    /** A poToken for `id` (a video's id; or the visitor's or account's, for the streaming one); null if BotGuard can't run. */
    fun poToken(id: String): String?
}

/**
 * A song's audio, found three ways in turn, each link tried before it's trusted (its start and its middle: a song
 * asked without what YouTube wants gives its first bytes, then turns the rest away), the best AAC (what AVPlayer plays):
 *  - as YouTube's visionOS app asks, with a visitor's id (NewPipe 0.26.5's way): a plain link, no token, no
 *    challenges; every song played through, tried 2026-11-07;
 *  - as YouTube Music's web player gets it (the phone's signed-in path, YouTubeMusic.signedStream, made shared): the
 *    song's poToken and the player's date, its challenges solved, the streaming poToken on the end (signed out bound
 *    to the visitor, signed in to the account); 256k on Premium. Signed out on the iPhone (2026-11-07) YouTube took
 *    the request but turned a song's bytes away after the first: kept for when the first way closes;
 *  - the iOS app's link, which plays a music video (not a song) with no token.
 * Blocking: off the main thread.
 */
class TubeStream(private val js: TubeJs, private val dir: File, private val signed: InnerTube? = null) {
    data class Stream(val url: String, val mime: String, val kbps: Int, val how: String, val durationMs: Long = 0L)

    private val guard = Guard()
    private var t: InnerTube? = null
    private var session: InnerTube.Session? = null
    private var code: String? = null
    private var sts: Int? = null
    private var streaming: String? = null
    private var cooldownUntilMs = 0L
    private var cooldownStep = 0
    private var blockStreak = 0

    /** Each step's word, for the log ("ink-youtube"). */
    var log: (String) -> Unit = {}

    fun backoffRemainingMs(): Long = guard.run { (cooldownUntilMs - nowMs()).coerceAtLeast(0L) }

    private fun recordHealthy() = guard.run {
        cooldownUntilMs = 0L
        cooldownStep = 0
        blockStreak = 0
    }

    private fun recordRateLimit(severe: Boolean, why: String) {
        val waitMs = guard.run {
            if (!severe) {
                blockStreak += 1
                if (blockStreak < 3) return@run 0L
                blockStreak = 0
            } else {
                blockStreak = 0
            }
            val waits = longArrayOf(30_000L, 120_000L, 300_000L, 600_000L)
            val d = waits[cooldownStep.coerceIn(0, waits.lastIndex)]
            cooldownStep = (cooldownStep + 1).coerceAtMost(waits.lastIndex)
            cooldownUntilMs = maxOf(cooldownUntilMs, nowMs() + d)
            d
        }
        if (waitMs > 0L) log("rate-limit cooldown ${waitMs / 1000}s ($why)")
    }

    private fun isBotOrLimitReason(reason: String?): Boolean {
        val r = reason?.lowercase().orEmpty()
        return "bot" in r || "too many" in r || "rate limit" in r || "unusual traffic" in r
    }

    private fun ready(): Pair<InnerTube, InnerTube.Session>? = guard.run {
        val s = session
        if (t != null && s != null && code != null) return@run t!! to s
        val got = (signed ?: InnerTube()).session() ?: return@run null
        val tube = signed ?: InnerTube(null, got.visitorData)
        val url = got.playerUrl ?: return@run null
        val kept = player(url, tube) ?: return@run null
        t = tube; session = got; code = kept.first; sts = kept.second
        streaming = (if (signed != null) got.dataSyncId else got.visitorData)?.let { js.poToken(it) }
        log("session: ${if (signed != null) "signed in" else "a visitor"}, player ${url.substringAfter("/player/").substringBefore('/')}, " +
            "streaming poToken ${if (streaming != null) "made" else "none"}")
        tube to got
    }

    /** A player's code and date: kept on the disk a version (a few megabytes, asked once). */
    private fun player(url: String, tube: InnerTube): Pair<String, Int?>? {
        val f = File(File(dir, "player"), sha1(url.encodeToByteArray()).hex().take(16) + ".js")
        runCatching { f.readText() }.getOrNull()?.takeIf { it.length > 100_000 }?.let { c ->
            return c to Regex("(?:signatureTimestamp|sts):(\\d{5})").find(c)?.groupValues?.get(1)?.toIntOrNull()
        }
        return tube.playerCode(url)?.also { (c, _) ->
            runCatching { f.getParentFile()?.listFiles()?.forEach { it.delete() }; f.getParentFile()?.mkdirs(); f.writeText(c) }
        }
    }

    /** Forgotten, so the next song makes a new session (a token turned away, the player changed). */
    fun reset() = guard.run { t = null; session = null; code = null; streaming = null }

    /** The slow parts made ahead, as the app opens (visitor id for visionOS, plus signed-in session/player/BotGuard). */
    fun warm() {
        runCatching { ensureVisitor() }
        if (signed == null) return
        val (_, got) = ready() ?: return
        // the solver reads the player once (near two seconds on the iPhone): done now, not on the first song
        runCatching { js.solve(got.playerUrl ?: return, guard.run { code } ?: return, null, "warm") }
    }

    // the web player's turned away or stalled: the fast visionOS path first until healthy again
    private var webMisses = 0
    private var webCooldownUntilMs = 0L
    private val preferVisionIds = HashSet<String>()

    /** Marks a stream returned for [videoId] as rejected by the player so retries prefer another client. */
    fun markStreamRejected(videoId: String) = guard.run {
        preferVisionIds += videoId
        if (preferVisionIds.size > 128) preferVisionIds.clear()
        webMisses += 1
        webCooldownUntilMs = maxOf(webCooldownUntilMs, nowMs() + 300_000L)
    }

    // signed in, use the web player first only when already warmed & healthy; otherwise fast visionOS first
    fun stream(videoId: String, preferAnonymous: Boolean = false): Stream? {
        val t0 = nowMs()
        val (webFirst, allowWeb) = guard.run {
            val now = nowMs()
            val blocked = videoId in preferVisionIds
            val warmed = t != null && session != null && code != null
            val ready = signed != null && !preferAnonymous && warmed && webMisses == 0 && now >= webCooldownUntilMs && !blocked
            val canTryWeb = signed != null && !preferAnonymous && !blocked && now >= webCooldownUntilMs
            ready to canTryWeb
        }
        val s = if (webFirst) {
            web(videoId) ?: vision(videoId) ?: ios(videoId)
        } else {
            vision(videoId) ?: (if (allowWeb) web(videoId) else null) ?: ios(videoId)
        }
        log("$videoId: ${s?.how ?: "none"} in ${nowMs() - t0} ms")
        return s
    }

    private var visitor: String? = null
    private var visitorAtMs = 0L
    private val visitorLock = Guard()
    private val visitorFile get() = File(dir, "vision-visitor.json")

    private fun dropVisitor() {
        guard.run { visitor = null; visitorAtMs = 0L }
        runCatching { visitorFile.delete() }
    }

    private fun ensureVisitor(): String? = visitorLock.run {
        guard.run {
            if (visitor != null && nowMs() - visitorAtMs < 6 * 3_600_000L) return@run visitor
            runCatching { JSONObject(visitorFile.readText()) }.getOrNull()?.let { o ->
                val v = o.optString("v").takeIf { it.isNotEmpty() }
                val at = o.optLong("at")
                if (v != null && nowMs() - at < 6 * 3_600_000L) {
                    visitor = v
                    visitorAtMs = at
                    return@run v
                }
            }
            null
        }?.let { return@run it }
        val client = JSONObject().put("clientName", "VISIONOS").put("clientVersion", VISION_VERSION).put("clientScreen", "WATCH").put("platform", "MOBILE")
            .put("deviceMake", "Apple").put("deviceModel", "RealityDevice14,1").put("osName", "visionOS").put("osVersion", "25.6.0.23O471").put("hl", "en").put("gl", "US")
        val r = runCatching {
            http("https://www.youtube.com/youtubei/v1/visitor_id?prettyPrint=false", "POST",
                mapOf("Content-Type" to "application/json", "User-Agent" to VISION_UA),
                JSONObject().put("context", JSONObject().put("client", client)).toString().encodeToByteArray(),
                connectMs = 4_000, readMs = 4_000)
        }.getOrNull() ?: return@run null
        if (r.code == 429) {
            recordRateLimit(severe = true, "visitor_id 429")
            return@run null
        }
        JSONObject(r.text).optJSONObject("responseContext")?.optString("visitorData")
            ?.takeIf { it.isNotEmpty() }?.also { v ->
                val now = nowMs()
                guard.run { visitor = v; visitorAtMs = now }
                runCatching {
                    dir.mkdirs()
                    visitorFile.writeText(JSONObject().put("v", v).put("at", now).toString())
                }
            }
    }

    /** As YouTube's visionOS app asks: its visitor id made once, then each song's plain link. */
    private fun vision(videoId: String): Stream? = runCatching {
        val client = JSONObject().put("clientName", "VISIONOS").put("clientVersion", VISION_VERSION).put("clientScreen", "WATCH").put("platform", "MOBILE")
            .put("deviceMake", "Apple").put("deviceModel", "RealityDevice14,1").put("osName", "visionOS").put("osVersion", "25.6.0.23O471").put("hl", "en").put("gl", "US")
        fun ask(endpoint: String, body: JSONObject, v: String?): Pair<Int, JSONObject> {
            val headers = mapOf("Content-Type" to "application/json", "User-Agent" to VISION_UA) + (v?.let { mapOf("X-Goog-Visitor-Id" to it) } ?: emptyMap())
            v?.let { client.put("visitorData", it) }
            val reply = http("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false", "POST", headers,
                body.put("context", JSONObject().put("client", client)).toString().encodeToByteArray(),
                connectMs = 5_000, readMs = 6_000)
            return reply.code to JSONObject(reply.text)
        }
        val v = ensureVisitor() ?: return null.also { log("$videoId: no visitor") }
        val cpn = (1..16).map { CPN[kotlin.random.Random.nextInt(CPN.length)] }.joinToString("")
        val (httpCode, answer) = ask("player", JSONObject().put("videoId", videoId).put("cpn", cpn).put("contentCheckOk", true).put("racyCheckOk", true), v)
        if (httpCode == 429) {
            recordRateLimit(severe = true, "vision player 429")
            return null
        }
        if (httpCode == 403) {
            recordRateLimit(severe = false, "vision player 403")
            dropVisitor()
            return null
        }
        val status = answer.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") {
            val st = status?.optString("status")
            val reason = status?.optString("reason")
            log("$videoId visionos: $st $reason")
            if (isBotOrLimitReason(reason)) {
                recordRateLimit(severe = true, "vision $st")
                dropVisitor()
            }
            return null
        }
        val pick = aac(answer) ?: return null
        val link = pick.optString("url").ifEmpty { return null }
        if (!opens(link, pick.optString("contentLength").toLongOrNull())) return null.also { log("$videoId: visionos turned away"); dropVisitor() }
        Stream(link, pick.optString("mimeType").substringBefore(';'), rate(pick) / 1000, "visionos", durationMs(answer, pick)).also { log("$videoId: visionos, itag ${pick.optInt("itag")} ${it.kbps} kbps") }
    }.onFailure { log("$videoId visionos: $it") }.getOrNull()

    private fun web(videoId: String): Stream? = webTried(videoId).also { s ->
        guard.run {
            if (s != null) {
                webMisses = 0
                webCooldownUntilMs = 0L
            } else {
                webMisses += 1
                webCooldownUntilMs = maxOf(webCooldownUntilMs, nowMs() + 300_000L)
            }
        }
    }

    private fun webTried(videoId: String): Stream? = runCatching {
        val (tube, s) = ready() ?: return null.also { log("$videoId: no session") }
        val url = s.playerUrl ?: return null
        val pot = js.poToken(videoId)
        val answer = tube.player(videoId, sts, pot)
        val status = answer.optJSONObject("playabilityStatus")
        if (status?.optString("status") != "OK") {
            val st = status?.optString("status")
            val reason = status?.optString("reason")
            if (isBotOrLimitReason(reason)) recordRateLimit(severe = true, "web $st")
            return null.also { log("$videoId: $st $reason") }
        }
        val pick = aac(answer) ?: return null.also { log("$videoId: no aac") }
        val cipher = pick.optString("signatureCipher").takeIf { it.isNotEmpty() }?.split('&')?.associate { kv ->
            kv.substringBefore('=') to urlDecode(kv.substringAfter('='))
        }
        var link = cipher?.get("url") ?: pick.optString("url").ifEmpty { return null }
        val n = Regex("[?&]n=([^&]+)").find(link)?.groupValues?.get(1)?.let(::urlDecode)
        val (sig, nAnswer) = js.solve(url, code ?: return null, cipher?.get("s"), n) ?: return null.also { log("$videoId: the solver couldn't") }
        if (cipher != null) link += "&" + (cipher["sp"] ?: "signature") + "=" + urlEncode(sig ?: return null)
        if (n != null && nAnswer != null) link = link.replace("n=" + urlEncode(n), "n=" + urlEncode(nAnswer)).let { if (it == link) link.replace("n=$n", "n=$nAnswer") else it }
        streaming?.let { link += "&pot=" + urlEncode(it) }
        val how = "web, ${if (pot != null) "with" else "no"} poToken, ${if (cipher != null) "cipher" else "plain"}, n ${if (nAnswer != null) "solved" else "none"}"
        if (!opens(link, pick.optString("contentLength").toLongOrNull())) return null.also {
            log("$videoId: turned away ($how)")
            if (pot != null && guard.run { webMisses } >= 1) reset()
        }
        Stream(link, pick.optString("mimeType").substringBefore(';'), rate(pick) / 1000, how, durationMs(answer, pick)).also { log("$videoId: itag ${pick.optInt("itag")} ${it.kbps} kbps ($how)") }
    }.onFailure { log("$videoId: $it") }.getOrNull()

    /** The iOS client's link, plain (no challenges): a music video's plays through with no token. */
    private fun ios(videoId: String): Stream? = runCatching {
        val client = JSONObject().put("clientName", "IOS").put("clientVersion", IOS_VERSION).put("deviceMake", "Apple").put("deviceModel", "iPhone16,2")
            .put("osName", "iPhone").put("osVersion", "18.3.2.22D82").put("hl", "en").put("gl", "US")
        val body = JSONObject().put("videoId", videoId).put("context", JSONObject().put("client", client)).put("racyCheckOk", true).put("contentCheckOk", true)
        val r = http("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", "POST",
            mapOf("Content-Type" to "application/json", "User-Agent" to IOS_UA), body.toString().encodeToByteArray())
        val answer = JSONObject(r.text)
        val pick = aac(answer) ?: return null
        val link = pick.optString("url").ifEmpty { return null }
        if (!opens(link, pick.optString("contentLength").toLongOrNull())) return null.also { log("$videoId: the ios client's turned away") }
        Stream(link, pick.optString("mimeType").substringBefore(';'), rate(pick) / 1000, "ios client", durationMs(answer, pick)).also { log("$videoId: ios client, ${it.kbps} kbps") }
    }.onFailure { log("$videoId ios: $it") }.getOrNull()

    private fun durationMs(answer: JSONObject, pick: JSONObject): Long =
        pick.optString("approxDurationMs").toLongOrNull()?.takeIf { it > 0L }
            ?: answer.optJSONObject("videoDetails")?.optString("lengthSeconds")?.toLongOrNull()?.takeIf { it > 0L }?.times(1000L)
            ?: 0L

    private fun rate(f: JSONObject) = f.optInt("averageBitrate").takeIf { it > 0 } ?: f.optInt("bitrate")

    /** The best AAC audio a player answer offers. */
    private fun aac(answer: JSONObject): JSONObject? {
        val formats = answer.optJSONObject("streamingData")?.optJSONArray("adaptiveFormats") ?: return null
        return (0 until formats.length()).map { formats.getJSONObject(it) }.filter { it.optString("mimeType").startsWith("audio/mp4") }.maxByOrNull(::rate)
    }

    /**
     * Whether a link gives its bytes: probe the middle when content length is known (a token-less song gives its
     * first bytes then rejects the middle), avoiding a second round-trip when the middle already succeeds.
     */
    private fun opens(url: String, length: Long?): Boolean = runCatching {
        fun at(from: Long): Boolean {
            val r = http(url, headers = mapOf("Range" to "bytes=$from-${from + 1}"), connectMs = 2_000, readMs = 2_000, follow = 3)
            when (r.code) {
                in 200..206 -> {
                    recordHealthy()
                    return true
                }
                429 -> recordRateLimit(severe = true, "stream 429")
                403 -> recordRateLimit(severe = false, "stream 403")
            }
            return false
        }
        if (length != null && length >= 400_000) at(length / 2) else at(0)
    }.getOrDefault(false)

    companion object {
        private const val CPN = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        const val VISION_VERSION = "1.02"
        const val VISION_UA = "com.google.visionos.youtube/1.02(RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; US)"
        const val IOS_VERSION = "20.10.4"
        const val IOS_UA = "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
    }
}
