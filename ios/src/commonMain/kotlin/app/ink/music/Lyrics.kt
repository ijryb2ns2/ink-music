package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/**
 * One sung line: when it starts (ms into the song; -1 for words with no times) and its words; [parts], where it's
 * timed word by word (Better Lyrics), each word with when it starts (its space kept in its text), [roman] when
 * Better Lyrics provides transliteration (romanization), and [translation] when a Chinese translation is available.
 */
data class Line(
    val at: Long,
    val words: String,
    val parts: List<Pair<Long, String>> = emptyList(),
    val roman: String = "",
    val translation: String = "",
)

interface LyricTranslationDriver {
    fun toTraditionalChinese(text: String): String
    fun translateLyrics(title: String, artist: String, lines: List<String>, allowModel: Boolean): List<String>?
}

object LyricTranslationBridge {
    var driver: LyricTranslationDriver? = null
}

/**
 * A song's lyrics: Better Lyrics (word-by-word + romanization) -> LRCLIB (exact, structured, and free-text ?q= with
 * cleaned title/artist) -> YouTube Music (timed Musixmatch + untimed description) -> NetEase Cloud Music fallback.
 * Translations prefer human-written NetEase `tlyric` (converted to Traditional Chinese) and fall back on-device to
 * Apple FoundationModels (iOS 26+) / Translation framework (iOS 18+), cached per song on disk.
 */
object Lyrics {
    const val LEAD = 250L   // a line shown this much early: reading lags hearing

    const val TRANS_OFF = "off"
    const val TRANS_AUTO = "auto"
    const val TRANS_HUMAN = "human only"
    val TRANS_MODES = listOf(TRANS_OFF, TRANS_AUTO, TRANS_HUMAN)

    private val _on = MutableStateFlow(Store.get("lyrics") != "off")
    val on: StateFlow<Boolean> = _on
    fun toggle() { _on.value = !_on.value; Store.set("lyrics", if (_on.value) "on" else "off") }

    private val _roman = MutableStateFlow(Store.get("lyrics.roman") == "on")
    val roman: StateFlow<Boolean> = _roman
    fun toggleRoman() { _roman.value = !_roman.value; Store.set("lyrics.roman", if (_roman.value) "on" else "off") }
    fun romanOf(l: Line): String =
        if (_roman.value && l.roman.isNotBlank() && !l.roman.equals(l.words, ignoreCase = true)) l.roman else ""

    private val _transMode = MutableStateFlow(Store.get("lyrics.trans")?.takeIf { it in TRANS_MODES } ?: TRANS_AUTO)
    val transMode: StateFlow<String> = _transMode

    private val _transOn = MutableStateFlow(_transMode.value != TRANS_OFF)
    val transOn: StateFlow<Boolean> = _transOn

    private val _translating = MutableStateFlow(false)
    val translating: StateFlow<Boolean> = _translating

    private val _transGeneration = MutableStateFlow(0)
    val transGeneration: StateFlow<Int> = _transGeneration

    private var lastActiveTransMode =
        Store.get("lyrics.trans.last")?.takeIf { it == TRANS_AUTO || it == TRANS_HUMAN } ?: TRANS_AUTO

    fun setTransMode(mode: String) {
        if (mode !in TRANS_MODES) return
        if (mode != TRANS_OFF) {
            lastActiveTransMode = mode
            Store.set("lyrics.trans.last", mode)
            // Re-enabling translation always clears negative caches so tapping TRANS retries immediately
            transGuard.run { transNegCache.clear() }
        }
        _transMode.value = mode
        _transOn.value = mode != TRANS_OFF
        Store.set("lyrics.trans", mode)
        if (mode != TRANS_OFF) {
            _transGeneration.value += 1
        }
    }

    fun toggleTrans() {
        setTransMode(if (_transMode.value == TRANS_OFF) lastActiveTransMode else TRANS_OFF)
    }

    fun transOf(l: Line): String =
        if (_transOn.value && l.translation.isNotBlank() && !l.translation.equals(l.words, ignoreCase = true)) l.translation else ""

    fun invalidateTranslationNegCache() {
        transGuard.run { transNegCache.clear() }
        _transGeneration.value += 1
    }

    fun hasHumanCache(s: Song): Boolean {
        val k = keysFor(s)
        val v5 = cachedSourceOf(File("${k.base}.v5.zh"))
        if (v5 == "netease" || v5 == "qq") return true
        val v4 = cachedSourceOf(File("${k.base}.v4.zh"))
        return v4 == "netease"
    }

    fun needsTranslation(s: Song, lines: List<Line>): Boolean {
        val mode = _transMode.value
        if (mode == TRANS_OFF || lines.isEmpty()) return false
        if (isMostlyChinese(lines)) return false
        if (needsUpgrade(s)) return true
        val totalWords = lines.count { it.words.isNotBlank() }
        if (totalWords == 0) return false
        val translated = lines.count { it.words.isNotBlank() && it.translation.isNotBlank() }
        if (mode == TRANS_HUMAN) return translated == 0
        return translated == 0 || (translated * 4 < totalWords && !hasHumanCache(s))
    }

    fun needsUpgrade(s: Song): Boolean {
        if (!AiLyricist.isConfigured || _transMode.value == TRANS_HUMAN || _transMode.value == TRANS_OFF) return false
        val zhFile = File("${keysFor(s).base}.v5.zh")
        val src = cachedSourceOf(zhFile) ?: return false
        if (src == "model") return true
        if (AiLyricist.preferAi.value && src != "ai") return true
        return false
    }

    fun clearModelTranslationCache(): Int {
        var cleared = 0
        runCatching {
            dir.listFiles()?.forEach { f ->
                val name = f.getName()
                if (name.endsWith(".v5.zh") || name.endsWith(".v4.zh")) {
                    val src = cachedSourceOf(f)
                    if (src != "netease" && src != "qq") {
                        if (f.delete()) cleared++
                    }
                }
            }
        }
        invalidateTranslationNegCache()
        return cleared
    }

    private val dir get() = File(Here.dir, "lyrics")
    private val retry = HashMap<String, Long>()
    private val transGuard = Guard()
    private val transNegCache = HashMap<String, Long>()
    private val perSongTransLocks = HashMap<String, Guard>()
    private const val TRANS_FAIL_TTL_MS = 30_000L
    private const val MISS_TTL_MS = 12 * 3_600_000L

    private val tagRe = Regex(
        """\s*(?:[\[(][^)\]]*(?:official|music video|video|m/v|mv|audio|lyrics?|lyric|ver\.|version|performance|live|visualizer|4k|hd|uhd|hq|topic|remaster(?:ed)?|explicit|clean|radio\s*edit|censored|studio|extended|deluxe|bonus|feat\.?|ft\.?|中字|歌詞|純享|動態|高音質|音頻)[^)\]]*[\])]|【[^】]*(?:mv|m/v|audio|official|lyrics?|live|topic|中字|歌詞|純享|動態|高音質|音頻|官方)[^】]*】|「[^」]*(?:mv|audio|official|歌詞|中字)[^」]*」)""",
        RegexOption.IGNORE_CASE,
    )
    private val featRe = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)

    private fun cleanTitle(raw: String): String {
        var t = raw
            .replace(tagRe, "")
            .replace(featRe, "")
            .replace(Regex("""\s*\|\s*(?:official|music\s*video|mv|m/v|audio|lyrics?).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-–]\s*(?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|m/v|mv|\d{4}\s*remaster(?:ed)?|remaster(?:ed)?)\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (t.isBlank()) t = raw.trim()
        return t
    }

    private fun cleanArtist(raw: String): String {
        val first = raw.split(',', '&', '、').firstOrNull().orEmpty()
        return first
            .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+Official$""", RegexOption.IGNORE_CASE), "")
            .replace(featRe, "")
            .trim()
            .ifEmpty { raw.trim() }
    }

    private data class SongKeys(
        val primaryTitle: String,
        val artist: String,
        val titleCandidates: List<String>,
        val artistCandidates: List<String>,
        val key: String,
        val base: String,
    )

    private fun keysFor(s: Song): SongKeys {
        val rawArtist = s.artist.split(',').first().trim()
        val artist = cleanArtist(s.artist)
        val cleaned = cleanTitle(s.title)
        val splitTitle = if (" - " in cleaned && Search.fold(cleaned.substringBefore(" - ")).contains(Search.fold(artist))) {
            cleaned.substringAfter(" - ").trim()
        } else cleaned
        val titleCandidates = listOf(splitTitle, cleaned, s.title.trim()).filter { it.isNotBlank() }.distinct()
        val artistCandidates = listOf(artist, rawArtist).filter { it.isNotBlank() }.distinct()
        val primaryTitle = titleCandidates.firstOrNull().orEmpty()
        val key = "$artist|$primaryTitle"
        val base = File(dir, sha1(key.encodeToByteArray()).hex()).getPath()
        return SongKeys(primaryTitle, artist, titleCandidates, artistCandidates, key, base)
    }

    /** The song's lines (synced, else untimed: at -1); empty for none; null when unreachable. Blocking. */
    fun of(s: Song): List<Line>? {
        val k = keysFor(s)
        val titleCandidates = k.titleCandidates
        val artistCandidates = k.artistCandidates
        val primaryTitle = k.primaryTitle
        val artist = k.artist
        val key = k.key
        val base = k.base
        val lrc = File("$base.v3.lrc")
        val txt = File("$base.v3.txt")
        val better = File("$base.v3.bl")
        val miss = File("$base.v3.miss")
        val roFile = File("$base.v3.ro")
        val zhFile = File("$base.v5.zh")
        val zhLegacy = File("$base.v4.zh")
        val seconds = s.duration / 1000
        val mode = _transMode.value

        fun applyWithLegacy(lines: List<Line>): List<Line> {
            val active = if (zhFile.exists()) zhFile else zhLegacy.takeIf { it.exists() && cachedSourceOf(it) == "netease" }
            return if (active != null) applyCachedTranslation(lines, active, mode) else lines
        }

        // 1. Word-by-word timed lyrics from Better Lyrics (only mark .bl when duration was known)
        if (!better.exists() && seconds > 0) {
            var timed: List<BetterLyrics.Timed>? = null
            outer@ for (t in titleCandidates) {
                for (a in artistCandidates) {
                    val got = BetterLyrics.of(t, a, seconds, AGENT)
                    if (got == null) { timed = null; break@outer }
                    if (got.isNotEmpty()) { timed = got; break@outer }
                    timed = got
                }
            }
            if (timed != null) runCatching { dir.mkdirs(); better.writeText("") }
            if (!timed.isNullOrEmpty()) {
                val lines = timed.map { Line(it.at, it.words, it.parts, it.roman) }
                runCatching {
                    lrc.writeText(lrcOf(lines))
                    if (lines.any { it.roman.isNotEmpty() }) {
                        roFile.writeText(JSONArray().apply {
                            lines.forEach { l -> put(JSONObject().put("at", l.at).put("ro", l.roman)) }
                        }.toString())
                    }
                    miss.delete()
                }
                return applyWithLegacy(lines)
            }
        }

        // 2. Cached non-empty lyrics (synced or plain)
        if (lrc.exists()) runCatching { lrc.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { text ->
            val parsed = withRoman(parse(text), roFile).ifEmpty { plain(txt).ifEmpty { plain(text) } }
            return applyWithLegacy(parsed)
        }
        if (txt.exists()) runCatching { txt.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { text ->
            return applyWithLegacy(plain(text))
        }

        // Short backoff on unreachable, or 12h backoff on prior full miss (bypassed if duration newly arrived)
        if ((retry[key] ?: 0L) > nowMs()) return null
        if (miss.exists()) {
            val prevDur = runCatching { miss.readText().trim().toLongOrNull() ?: 0L }.getOrDefault(0L)
            val freshEnough = nowMs() - miss.lastModified() < MISS_TTL_MS
            val durUnlocked = prevDur <= 0L && seconds > 0L
            if (freshEnough && !durUnlocked) return emptyList()
        }

        // 3. LRCLIB (exact + structured search + free-text ?q= with duration match)
        var bestPlain = ""
        var lrclibAnswered = false
        for (t in titleCandidates) {
            for (a in artistCandidates) {
                val got = askLrcLib(a, t, s.album, seconds)
                if (got != null) {
                    lrclibAnswered = true
                    if (got.first.isNotBlank()) {
                        runCatching { dir.mkdirs(); lrc.writeText(got.first); miss.delete() }
                        return applyWithLegacy(parse(got.first))
                    }
                    if (bestPlain.isEmpty() && got.second.isNotBlank()) bestPlain = got.second
                }
            }
        }

        // 4. YouTube Music (timed Musixmatch, and untimed description if LRCLIB had no plain words either)
        val yt = tube(s, primaryTitle, artist)
        if (yt != null) {
            if (yt.first.isNotEmpty()) {
                runCatching { dir.mkdirs(); lrc.writeText(lrcOf(yt.first)); miss.delete() }
                return applyWithLegacy(yt.first)
            }
            if (bestPlain.isEmpty() && yt.second.isNotEmpty()) {
                bestPlain = yt.second.joinToString("\n")
            }
        }

        // 5. NetEase Cloud Music fallback (CJK/pop + human-curated tlyric)
        val netease = askNetease(primaryTitle, artist, seconds)
        if (netease != null) {
            if (netease.lrc.isNotBlank()) {
                val parsed = parse(netease.lrc)
                if (parsed.isNotEmpty()) {
                    runCatching { dir.mkdirs(); lrc.writeText(netease.lrc); miss.delete() }
                    val merged = mergeNeteaseTlyric(parsed, netease.tlyric)
                    if (merged.any { it.translation.isNotBlank() }) {
                        saveTranslationCache(zhFile, "netease", merged)
                    }
                    return applyWithLegacy(merged)
                }
            }
            if (bestPlain.isEmpty() && netease.plain.isNotBlank()) bestPlain = netease.plain
        }

        // 6. QQ Music fallback (large human-translated CJK/Western pop catalog)
        val qq = if (bestPlain.isEmpty()) askQqMusic(primaryTitle, artist, seconds) else null
        if (qq != null) {
            if (qq.lrc.isNotBlank()) {
                val parsed = parse(qq.lrc)
                if (parsed.isNotEmpty()) {
                    runCatching { dir.mkdirs(); lrc.writeText(qq.lrc); miss.delete() }
                    val merged = mergeNeteaseTlyric(parsed, qq.tlyric)
                    if (merged.any { it.translation.isNotBlank() }) {
                        saveTranslationCache(zhFile, "qq", merged)
                    }
                    return applyWithLegacy(merged)
                }
            }
            if (bestPlain.isEmpty() && qq.plain.isNotBlank()) bestPlain = qq.plain
        }

        if (bestPlain.isNotBlank()) {
            runCatching { dir.mkdirs(); txt.writeText(bestPlain); miss.delete() }
            val plainLines = plain(bestPlain)
            val tSource = when {
                netease?.tlyric?.isNotBlank() == true -> "netease" to netease.tlyric
                qq?.tlyric?.isNotBlank() == true -> "qq" to qq.tlyric
                else -> null
            }
            val merged = tSource?.let { mergeNeteaseTlyric(plainLines, it.second) } ?: plainLines
            if (tSource != null && merged.any { it.translation.isNotBlank() }) {
                saveTranslationCache(zhFile, tSource.first, merged)
            }
            return applyWithLegacy(merged)
        }

        if (!lrclibAnswered && yt == null && netease == null && qq == null) {
            retry[key] = nowMs() + 60_000
            return null
        }

        runCatching { dir.mkdirs(); miss.writeText(seconds.toString()) }
        return emptyList()
    }

    /**
     * Resolves translations with a 3-tier pipeline:
     * 1) Human-curated translations (NetEase `tlyric`, QQ Music `trans`)
     * 2) Whole-song AI Lyricist (`AiLyricist`: Gemini / OpenAI-compatible / Claude, when configured)
     * 3) Upgraded on-device Apple FoundationModels (iOS 26+) / Apple Translation (iOS 18+)
     * Blocking; call from `Here.off`.
     */
    fun translateIfNeeded(s: Song, lines: List<Line>, mode: String): List<Line> {
        if (mode == TRANS_OFF || lines.isEmpty()) return lines
        val k = keysFor(s)
        val perSongLock = transGuard.run { perSongTransLocks.getOrPut(k.key) { Guard() } }
        return perSongLock.run {
            translateIfNeededLocked(s, k, lines, mode)
        }
    }

    private fun translateIfNeededLocked(s: Song, k: SongKeys, lines: List<Line>, mode: String): List<Line> {
        val zhFile = File("${k.base}.v5.zh")
        val zhLegacy = File("${k.base}.v4.zh")

        // Upgrade old on-device "model" cache automatically if user configured an AI Lyricist API key
        val v5Source = cachedSourceOf(zhFile)
        val upgradeFromOnDevice = AiLyricist.isConfigured && v5Source == "model"
        val preferAiOverride = AiLyricist.isConfigured && AiLyricist.preferAi.value && v5Source != "ai" && mode != TRANS_HUMAN

        if (!upgradeFromOnDevice && !preferAiOverride) {
            val cached = applyCachedTranslation(lines, zhFile, mode)
            if (cached.any { it.translation.isNotBlank() }) return cached
            if (!zhFile.exists() && zhLegacy.exists() && cachedSourceOf(zhLegacy) == "netease") {
                val legacyCached = applyCachedTranslation(lines, zhLegacy, mode)
                if (legacyCached.any { it.translation.isNotBlank() }) return legacyCached
            }
        }

        // Don't translate songs that are already Mandarin/Cantonese Chinese
        if (isMostlyChinese(lines)) return lines

        if ((v5Source == "model" || v5Source == "ai") && mode == TRANS_HUMAN) return lines

        val cacheKey = "${k.key}|$mode|${if (AiLyricist.isConfigured) 1 else 0}|${if (AiLyricist.preferAi.value) 1 else 0}"
        val blockedUntil = transGuard.run { transNegCache[cacheKey] ?: 0L }
        if (blockedUntil > nowMs()) return lines

        var working = lines
        var sourceTag = "model"

        fun applyHumanSources() {
            val netease = askNetease(k.primaryTitle, k.artist, s.duration / 1000)
            if (netease != null && netease.tlyric.isNotBlank()) {
                val merged = mergeNeteaseTlyric(working, netease.tlyric)
                if (merged.any { it.translation.isNotBlank() }) {
                    working = merged
                    sourceTag = "netease"
                }
            }
            val missingRatio = working.count { it.words.isNotBlank() && it.translation.isBlank() }
            val totalWords = working.count { it.words.isNotBlank() }.coerceAtLeast(1)
            if (working.none { it.translation.isNotBlank() } || missingRatio * 2 > totalWords) {
                val qq = askQqMusic(k.primaryTitle, k.artist, s.duration / 1000)
                if (qq != null && qq.tlyric.isNotBlank()) {
                    val mergedQq = mergeNeteaseTlyric(working, qq.tlyric)
                    if (mergedQq.count { it.translation.isNotBlank() } > working.count { it.translation.isNotBlank() }) {
                        working = mergedQq
                        if (sourceTag == "model") sourceTag = "qq"
                    }
                }
            }
        }

        if (mode == TRANS_HUMAN) {
            applyHumanSources()
            if (working.any { it.translation.isNotBlank() }) {
                saveTranslationCache(zhFile, sourceTag, working)
                return working
            }
            transGuard.run { transNegCache[cacheKey] = nowMs() + TRANS_FAIL_TTL_MS }
            return lines
        }

        // In "prefer AI" mode, let AI Lyricist translate the whole song cohesively first
        if (AiLyricist.isConfigured && AiLyricist.preferAi.value) {
            _translating.value = true
            val aiTexts = try {
                AiLyricist.translate(k.primaryTitle, k.artist, working.map { it.words }, ::toTraditional)
            } finally {
                _translating.value = false
            }
            if (aiTexts != null && aiTexts.size == working.size) {
                val mapped = working.mapIndexed { idx, l ->
                    val t = aiTexts[idx].trim()
                    if (t.isNotBlank() && !t.equals(l.words.trim(), ignoreCase = true)) l.copy(translation = t) else l
                }
                if (mapped.any { it.translation.isNotBlank() }) {
                    working = mapped
                    sourceTag = "ai"
                }
            }
        }

        // Otherwise (or if AI didn't run / missed lines), check human NetEase + QQ Music translations
        if (working.none { it.translation.isNotBlank() } && (v5Source == null || v5Source == "model")) {
            applyHumanSources()
        }

        // Fill any remaining untranslated lines with AI Lyricist (whole-song context) if configured
        val needAiFill = AiLyricist.isConfigured && working.any { it.words.isNotBlank() && it.translation.isBlank() }
        if (needAiFill) {
            _translating.value = true
            val aiTexts = try {
                AiLyricist.translate(k.primaryTitle, k.artist, working.map { it.words }, ::toTraditional)
            } finally {
                _translating.value = false
            }
            if (aiTexts != null && aiTexts.size == working.size) {
                var filled = 0
                working = working.mapIndexed { idx, l ->
                    if (l.translation.isNotBlank() || l.words.isBlank()) return@mapIndexed l
                    val t = aiTexts[idx].trim()
                    if (t.isNotBlank() && !t.equals(l.words.trim(), ignoreCase = true)) {
                        filled++
                        l.copy(translation = t)
                    } else l
                }
                if (filled > 0 && sourceTag == "model") sourceTag = "ai"
            }
        }

        // Final fallback: upgraded on-device Apple FoundationModels / Translation
        val missingTargets = working.withIndex().filter { it.value.words.isNotBlank() && it.value.translation.isBlank() }
        if (missingTargets.isEmpty()) {
            if (working.any { it.translation.isNotBlank() }) saveTranslationCache(zhFile, sourceTag, working)
            return working
        }

        val driver = LyricTranslationBridge.driver
        if (driver != null) {
            _translating.value = true
            val translatedTexts = try {
                driver.translateLyrics(k.primaryTitle, k.artist, missingTargets.map { it.value.words }, allowModel = true)
            } finally {
                _translating.value = false
            }
            if (translatedTexts != null && translatedTexts.size == missingTargets.size) {
                val byIdx = HashMap<Int, String>(missingTargets.size)
                for (j in missingTargets.indices) {
                    val t = translatedTexts[j].trim()
                    val orig = missingTargets[j].value.words.trim()
                    if (t.isNotBlank() && !t.equals(orig, ignoreCase = true)) {
                        byIdx[missingTargets[j].index] = t
                    }
                }
                if (byIdx.isNotEmpty()) {
                    working = working.mapIndexed { idx, l ->
                        byIdx[idx]?.let { zh -> l.copy(translation = zh) } ?: l
                    }
                }
            }
        }

        if (working.none { it.translation.isNotBlank() }) {
            transGuard.run { transNegCache[cacheKey] = nowMs() + TRANS_FAIL_TTL_MS }
            return lines
        }

        saveTranslationCache(zhFile, sourceTag, working)
        return working
    }

    private fun isMostlyChinese(lines: List<Line>): Boolean {
        var cjk = 0
        var kana = 0
        var hangul = 0
        var latin = 0
        for (l in lines) {
            for (ch in l.words) {
                val code = ch.code
                when {
                    code in 0x3040..0x30FF -> kana++
                    code in 0xAC00..0xD7AF || code in 0x1100..0x11FF -> hangul++
                    code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF -> cjk++
                    ch in 'a'..'z' || ch in 'A'..'Z' -> latin++
                }
            }
        }
        if (kana > 0 || hangul > 0) return false
        return cjk >= 4 && cjk * 10 >= (cjk + latin) * 4
    }

    private fun toTraditional(text: String): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        return LyricTranslationBridge.driver?.toTraditionalChinese(t)?.trim().orEmpty().ifEmpty { t }
    }

    private fun mergeNeteaseTlyric(lines: List<Line>, tlyric: String): List<Line> {
        if (tlyric.isBlank() || lines.isEmpty()) return lines
        val timedOrig = lines.any { it.at >= 0 }
        val timedTrans = stamp.containsMatchIn(tlyric)
        val parsedTrans = if (timedTrans) parse(tlyric) else plain(tlyric)
        val cleanTrans = parsedTrans.map { it.copy(words = toTraditional(it.words)) }
            .filter { it.words.isNotBlank() && !isNeteaseMetaLine(it.words) }
        if (cleanTrans.isEmpty()) return lines

        if (timedOrig && timedTrans) {
            val used = HashSet<Int>()
            var matched = 0
            val result = lines.map { l ->
                if (l.words.isBlank() || l.at < 0) return@map l
                var bestIdx = -1
                var bestDiff = Long.MAX_VALUE
                for (j in cleanTrans.indices) {
                    if (j in used) continue
                    val diff = abs(cleanTrans[j].at - l.at)
                    if (diff <= 1_800L && diff < bestDiff) {
                        bestDiff = diff
                        bestIdx = j
                    }
                }
                if (bestIdx >= 0) {
                    used.add(bestIdx)
                    val zh = cleanTrans[bestIdx].words
                    if (!isCensoredTranslation(zh, l.words)) {
                        matched++
                        l.copy(translation = zh)
                    } else l
                } else l
            }
            val minRequired = if (lines.count { it.words.isNotBlank() } <= 3) 1 else 2
            return if (matched >= minRequired) result else lines
        }

        // Untimed fallback: align non-blank lines sequentially when counts are very close
        val origNonBlank = lines.withIndex().filter { it.value.words.isNotBlank() && !isNeteaseMetaLine(it.value.words) }
        if (origNonBlank.isEmpty() || abs(origNonBlank.size - cleanTrans.size) > 2) return lines
        val count = minOf(origNonBlank.size, cleanTrans.size)
        val byIdx = HashMap<Int, String>(count)
        for (i in 0 until count) {
            val zh = cleanTrans[i].words
            if (!isCensoredTranslation(zh, origNonBlank[i].value.words)) {
                byIdx[origNonBlank[i].index] = zh
            }
        }
        return lines.mapIndexed { idx, l -> byIdx[idx]?.let { l.copy(translation = it) } ?: l }
    }

    private fun isCensoredTranslation(zh: String, orig: String): Boolean {
        if (orig.contains('*')) return false
        return zh.contains("**") || zh.contains("＊＊") || zh.contains("口口") || zh.contains("██")
    }

    private fun isNeteaseMetaLine(words: String): Boolean {
        val w = words.trim()
        return w == "//" ||
            w.startsWith("作词") || w.startsWith("作詞") ||
            w.startsWith("作曲") || w.startsWith("编曲") || w.startsWith("編曲") ||
            w.startsWith("制作人") || w.startsWith("製作人") ||
            w.startsWith("翻译") || w.startsWith("翻譯")
    }

    private fun cachedSourceOf(zhFile: File): String? {
        if (!zhFile.exists()) return null
        return runCatching { JSONObject(zhFile.readText()).optString("source").ifEmpty { null } }.getOrNull()
    }

    private fun saveTranslationCache(zhFile: File, source: String, lines: List<Line>) {
        runCatching {
            dir.mkdirs()
            val arr = JSONArray()
            lines.forEachIndexed { idx, l ->
                if (l.translation.isNotBlank()) {
                    arr.put(
                        JSONObject()
                            .put("i", idx)
                            .put("at", l.at)
                            .put("w", l.words)
                            .put("zh", l.translation),
                    )
                }
            }
            zhFile.writeText(
                JSONObject()
                    .put("source", source)
                    .put("items", arr)
                    .toString(),
            )
        }
    }

    private fun applyCachedTranslation(lines: List<Line>, zhFile: File, mode: String): List<Line> {
        if (mode == TRANS_OFF || !zhFile.exists() || lines.isEmpty()) return lines
        val root = runCatching { JSONObject(zhFile.readText()) }.getOrNull() ?: return lines
        val source = root.optString("source")
        if (mode == TRANS_HUMAN && source != "netease" && source != "qq") return lines
        val items = root.optJSONArray("items") ?: return lines
        if (items.length() == 0) return lines

        val byIdx = HashMap<Int, Pair<String, String>>(items.length())
        val byAt = HashMap<Long, String>(items.length())
        for (i in 0 until items.length()) {
            val o = items.optJSONObject(i) ?: continue
            val zh = o.optString("zh")
            if (zh.isBlank()) continue
            val idx = o.optInt("i", -1)
            val at = o.optLong("at", -1L)
            val w = o.optString("w")
            if (idx >= 0) byIdx[idx] = w to zh
            if (at >= 0) byAt[at] = zh
        }
        val times = byAt.keys.sorted()
        fun near(at: Long): String? {
            if (at < 0 || times.isEmpty()) return null
            val hit = times.minByOrNull { abs(it - at) }?.takeIf { abs(it - at) <= 10 } ?: return null
            return byAt[hit]
        }
        return lines.mapIndexed { idx, l ->
            if (l.words.isBlank()) return@mapIndexed l
            val exactIdx = byIdx[idx]?.takeIf { it.first == l.words || l.at < 0 }?.second
            val zh = exactIdx ?: near(l.at)
            if (!zh.isNullOrBlank()) l.copy(translation = zh) else l
        }
    }

    private fun withRoman(lines: List<Line>, f: File): List<Line> {
        if (!f.exists() || lines.isEmpty()) return lines
        val by = runCatching {
            val a = JSONArray(f.readText())
            (0 until a.length()).associate { i ->
                val o = a.getJSONObject(i)
                o.getLong("at") to o.optString("ro")
            }
        }.getOrNull() ?: return lines
        if (by.isEmpty()) return lines
        val times = by.keys.sorted()
        fun near(at: Long) = times.minByOrNull { abs(it - at) }?.takeIf { abs(it - at) <= 10 }
        return lines.map { l -> near(l.at)?.let(by::get)?.takeIf { it.isNotBlank() }?.let { ro -> l.copy(roman = ro) } ?: l }
    }

    private fun plain(text: String): List<Line> =
        text.lines().map { Line(-1, it.trim()) }.dropWhile { it.words.isEmpty() }.dropLastWhile { it.words.isEmpty() }
    private fun plain(f: File): List<Line> = runCatching { plain(f.readText()) }.getOrDefault(emptyList())

    /** YouTube Music's timed + untimed lyrics for this song. */
    private fun tube(s: Song, cleanTitle: String, cleanArtist: String): Pair<List<Line>, List<String>>? = runCatching {
        val id = if (s.kind == "youtube") s.id else {
            val hits = Tube.api.searchSongs("$cleanArtist $cleanTitle", 3)
            val ft = Search.fold(cleanTitle)
            hits.firstOrNull { t -> Search.fold(cleanTitle(t.title)).let { it == ft || ft in it || it in ft } }?.videoId
                ?: hits.firstOrNull()?.videoId
                ?: return@runCatching emptyList<Line>() to emptyList()
        }
        val (timed, plainLines) = Tube.api.lyricsAll(id)
        timed.map { Line(it.first, if (it.second.trim() == "♪") "" else it.second) } to plainLines
    }.getOrNull()

    /** (synced, plain) from LRCLIB: "" for none, null when unreachable. */
    private fun askLrcLib(artist: String, title: String, album: String, seconds: Long): Pair<String, String>? {
        fun q(vararg kv: Pair<String, Any>) = kv.joinToString("&") { (k, v) -> k + "=" + urlEncode(v.toString()) }
        val urls = buildList {
            if (seconds > 0) {
                add("https://lrclib.net/api/get?" + q("artist_name" to artist, "track_name" to title, "album_name" to album, "duration" to seconds))
            }
            add("https://lrclib.net/api/search?" + q("artist_name" to artist, "track_name" to title))
            add("https://lrclib.net/api/search?" + q("q" to "$artist $title"))
        }
        var answered = false
        var bestPlain = ""
        val foldTitle = Search.fold(title)
        val foldArtist = Search.fold(artist)
        for ((idx, url) in urls.withIndex()) {
            val r = runCatching { http(url, headers = mapOf("User-Agent" to AGENT), connectMs = 7_000, readMs = 8_000) }.getOrNull() ?: continue
            if (r.code == 404) { answered = true; continue }
            if (r.code != 200) continue
            val hits = runCatching { r.text.trim().let { if (it.startsWith("[")) JSONArray(it) else JSONArray().put(JSONObject(it)) } }.getOrNull() ?: continue
            answered = true
            val isFreeQuery = idx == urls.lastIndex
            val candidates = (0 until hits.length()).mapNotNull { hits.optJSONObject(it) }
                .filter { hit ->
                    if (!isFreeQuery) return@filter true
                    val ht = Search.fold(cleanTitle(hit.optString("trackName")))
                    val ha = Search.fold(cleanArtist(hit.optString("artistName")))
                    val titleOk = foldTitle.isEmpty() || ht == foldTitle || ht.contains(foldTitle) || foldTitle.contains(ht)
                    val artistOk = foldArtist.isEmpty() || ha == foldArtist || ha.contains(foldArtist) || foldArtist.contains(ha)
                    val dur = hit.optDouble("duration", 0.0).toLong()
                    val durOk = seconds <= 0 || dur <= 0 || abs(dur - seconds) <= 20
                    titleOk && artistOk && durOk
                }
                .sortedBy { hit ->
                    val dur = hit.optDouble("duration", 0.0).toLong()
                    if (seconds > 0 && dur > 0) abs(dur - seconds) else 999L
                }
            for (hit in candidates) {
                val synced = hit.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" }
                if (synced != null) return synced to ""
                if (bestPlain.isEmpty()) bestPlain = hit.optString("plainLyrics").takeIf { it != "null" }.orEmpty()
            }
        }
        return if (answered) "" to bestPlain else null
    }

    private data class NeteaseResult(val lrc: String, val plain: String, val tlyric: String)

    /** Fallback to NetEase Cloud Music public lyric API (strong coverage for CJK/pop + human-curated `tlyric`). */
    private fun askNetease(title: String, artist: String, seconds: Long): NeteaseResult? = runCatching {
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X)",
            "Referer" to "https://music.163.com/",
        )
        val query = urlEncode("$artist $title".trim())
        val sr = http(
            "https://music.163.com/api/search/get?s=$query&type=1&limit=6&offset=0",
            headers = headers,
            connectMs = 4_500,
            readMs = 5_500,
        )
        if (sr.code != 200) return@runCatching null
        val songs = JSONObject(sr.text).optJSONObject("result")?.optJSONArray("songs") ?: return@runCatching NeteaseResult("", "", "")
        val ft = Search.fold(title)
        val fa = Search.fold(artist)
        var pickedId = 0L
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until songs.length()) {
            val o = songs.optJSONObject(i) ?: continue
            val name = Search.fold(cleanTitle(o.optString("name")))
            val titleOk = ft.isEmpty() || name == ft || name.contains(ft) || ft.contains(name)
            if (!titleOk) continue
            val artistsArr = o.optJSONArray("artists")
            val artistOk = fa.isEmpty() || (0 until (artistsArr?.length() ?: 0)).any { j ->
                val an = Search.fold(artistsArr?.optJSONObject(j)?.optString("name").orEmpty())
                an.isNotEmpty() && (an == fa || an.contains(fa) || fa.contains(an))
            }
            if (!artistOk) continue
            val durSec = o.optLong("duration") / 1000L
            val diff = if (seconds > 0 && durSec > 0) abs(durSec - seconds) else 0L
            if (seconds > 0 && durSec > 0 && diff > 15L) continue
            if (diff < bestDiff) {
                bestDiff = diff
                pickedId = o.optLong("id")
            }
        }
        if (pickedId <= 0L) return@runCatching NeteaseResult("", "", "")
        val lr = http(
            "https://music.163.com/api/song/lyric?id=$pickedId&lv=-1&kv=-1&tv=-1",
            headers = headers,
            connectMs = 4_500,
            readMs = 5_500,
        )
        if (lr.code != 200) return@runCatching null
        val root = JSONObject(lr.text)
        val lrcText = root.optJSONObject("lrc")?.optString("lyric").orEmpty()
        val tlyricText = root.optJSONObject("tlyric")?.optString("lyric").orEmpty()
        if (lrcText.isBlank()) return@runCatching NeteaseResult("", "", tlyricText)
        if (stamp.containsMatchIn(lrcText)) NeteaseResult(lrcText, "", tlyricText) else NeteaseResult("", lrcText, tlyricText)
    }.getOrNull()

    /** Fallback to QQ Music public lyric API (strong coverage for Western pop/hip-hop/CJK + human `trans`). */
    private fun askQqMusic(title: String, artist: String, seconds: Long): NeteaseResult? = runCatching {
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X)",
            "Referer" to "https://y.qq.com/",
        )
        val query = urlEncode("$artist $title".trim())
        val sr = http(
            "https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&n=6&p=1&w=$query",
            headers = headers,
            connectMs = 4_500,
            readMs = 5_500,
        )
        if (sr.code != 200) return@runCatching null
        val sBody = unwrapJsonp(sr.text)
        val list = JSONObject(sBody).optJSONObject("data")?.optJSONObject("song")?.optJSONArray("list")
            ?: return@runCatching NeteaseResult("", "", "")
        val ft = Search.fold(title)
        val fa = Search.fold(artist)
        var pickedMid = ""
        var bestDiff = Long.MAX_VALUE
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val name = Search.fold(cleanTitle(o.optString("songname")))
            val titleOk = ft.isEmpty() || name == ft || name.contains(ft) || ft.contains(name)
            if (!titleOk) continue
            val singers = o.optJSONArray("singer")
            val artistOk = fa.isEmpty() || (0 until (singers?.length() ?: 0)).any { j ->
                val an = Search.fold(singers?.optJSONObject(j)?.optString("name").orEmpty())
                an.isNotEmpty() && (an == fa || an.contains(fa) || fa.contains(an))
            }
            if (!artistOk) continue
            val durSec = o.optLong("interval")
            val diff = if (seconds > 0 && durSec > 0) abs(durSec - seconds) else 0L
            if (seconds > 0 && durSec > 0 && diff > 15L) continue
            val mid = o.optString("songmid")
            if (mid.isNotBlank() && diff < bestDiff) {
                bestDiff = diff
                pickedMid = mid
            }
        }
        if (pickedMid.isBlank()) return@runCatching NeteaseResult("", "", "")
        val lr = http(
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$pickedMid&format=json&nobase64=0",
            headers = headers,
            connectMs = 4_500,
            readMs = 5_500,
        )
        if (lr.code != 200) return@runCatching null
        val root = JSONObject(unwrapJsonp(lr.text))
        val rawLrc = root.optString("lyric").takeIf { it.isNotBlank() }?.let { decodeBase64Text(it) }.orEmpty()
        val rawTrans = root.optString("trans").takeIf { it.isNotBlank() }?.let { decodeBase64Text(it) }.orEmpty()
        val lrcText = decodeHtmlEntities(rawLrc)
        val transText = decodeHtmlEntities(rawTrans)
        if (lrcText.isBlank()) return@runCatching NeteaseResult("", "", transText)
        if (stamp.containsMatchIn(lrcText)) NeteaseResult(lrcText, "", transText) else NeteaseResult("", lrcText, transText)
    }.getOrNull()

    private fun unwrapJsonp(raw: String): String {
        val t = raw.trim()
        val start = t.indexOf('{')
        val end = t.lastIndexOf('}')
        return if (start >= 0 && end > start) t.substring(start, end + 1) else t
    }

    private fun decodeBase64Text(b64: String): String = runCatching {
        val clean = b64.replace("\n", "").replace("\r", "").trim()
        val pad = (4 - clean.length % 4) % 4
        unb64(clean + "=".repeat(pad)).decodeToString()
    }.getOrDefault("")

    private fun decodeHtmlEntities(text: String): String = text
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&quot;", "\"")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&#10;", "\n")

    private val stamp = Regex("""\[(\d+):(\d+(?:\.\d+)?)]""")
    private val wordStamp = Regex("""<(\d+):(\d+(?:\.\d+)?)>([^<]*)""")

    private fun clock(ms: Long): String {
        val m = (ms / 60_000).toString().padStart(2, '0')
        val cs = (ms % 60_000) / 10
        return "$m:${(cs / 100).toString().padStart(2, '0')}.${(cs % 100).toString().padStart(2, '0')}"
    }

    private fun lrcOf(lines: List<Line>) = lines.joinToString("\n") { l ->
        "[${clock(l.at)}]" + if (l.parts.isEmpty()) l.words else l.parts.joinToString("") { (at, w) -> "<${clock(at)}>$w" }
    }

    private fun parse(text: String): List<Line> = text.lineSequence().flatMap { raw ->
        val rest = stamp.replace(raw, "")
        val parts = wordStamp.findAll(rest).mapNotNull { m ->
            val at = ((m.groupValues[1].toLongOrNull() ?: return@mapNotNull null) * 60_000 + (m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null) * 1000).toLong()
            at to m.groupValues[3]
        }.toList()
        val words = if (parts.isEmpty()) rest.trim() else parts.joinToString("") { it.second }.trim()
        stamp.findAll(raw).mapNotNull { m ->
            val min = m.groupValues[1].toLongOrNull() ?: return@mapNotNull null
            val sec = m.groupValues[2].toDoubleOrNull() ?: return@mapNotNull null
            Line((min * 60_000 + sec * 1000).toLong(), words, parts)
        }
    }.sortedBy { it.at }.toList()
}
