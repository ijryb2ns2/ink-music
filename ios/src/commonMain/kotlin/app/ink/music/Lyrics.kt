package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.abs

/**
 * One sung line: when it starts (ms into the song; -1 for words with no times) and its words; [parts], where it's
 * timed word by word (Better Lyrics), each word with when it starts (its space kept in its text), and [roman]
 * when Better Lyrics provides transliteration (romanization).
 */
data class Line(val at: Long, val words: String, val parts: List<Pair<Long, String>> = emptyList(), val roman: String = "")

/**
 * A song's lyrics: Better Lyrics (word-by-word + romanization) -> LRCLIB (exact, structured, and free-text ?q= with
 * cleaned title/artist) -> YouTube Music (timed Musixmatch + untimed description) -> NetEase Cloud Music fallback.
 * Cleans YouTube MV/feat/remaster tags before querying and avoids poisoning cache permanently on transient misses.
 */
object Lyrics {
    const val LEAD = 250L   // a line shown this much early: reading lags hearing

    private val _on = MutableStateFlow(Store.get("lyrics") != "off")
    val on: StateFlow<Boolean> = _on
    fun toggle() { _on.value = !_on.value; Store.set("lyrics", if (_on.value) "on" else "off") }

    private val _roman = MutableStateFlow(Store.get("lyrics.roman") == "on")
    val roman: StateFlow<Boolean> = _roman
    fun toggleRoman() { _roman.value = !_roman.value; Store.set("lyrics.roman", if (_roman.value) "on" else "off") }
    fun romanOf(l: Line): String =
        if (_roman.value && l.roman.isNotBlank() && !l.roman.equals(l.words, ignoreCase = true)) l.roman else ""

    private val dir get() = File(Here.dir, "lyrics")
    private val retry = HashMap<String, Long>()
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

    /** The song's lines (synced, else untimed: at -1); empty for none; null when unreachable. Blocking. */
    fun of(s: Song): List<Line>? {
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
        val lrc = File("$base.v3.lrc")
        val txt = File("$base.v3.txt")
        val better = File("$base.v3.bl")
        val miss = File("$base.v3.miss")
        val roFile = File("$base.v3.ro")
        val seconds = s.duration / 1000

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
                return lines
            }
        }

        // 2. Cached non-empty lyrics (synced or plain)
        if (lrc.exists()) runCatching { lrc.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { text ->
            return withRoman(parse(text), roFile).ifEmpty { plain(txt).ifEmpty { plain(text) } }
        }
        if (txt.exists()) runCatching { txt.readText() }.getOrNull()?.takeIf { it.isNotBlank() }?.let { text ->
            return plain(text)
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
                        return parse(got.first)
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
                return yt.first
            }
            if (bestPlain.isEmpty() && yt.second.isNotEmpty()) {
                bestPlain = yt.second.joinToString("\n")
            }
        }

        // 5. NetEase Cloud Music fallback (especially helpful for Mandarin/Cantonese/Japanese/Korean tracks)
        val netease = askNetease(primaryTitle, artist, seconds)
        if (netease != null) {
            if (netease.first.isNotBlank()) {
                val parsed = parse(netease.first)
                if (parsed.isNotEmpty()) {
                    runCatching { dir.mkdirs(); lrc.writeText(netease.first); miss.delete() }
                    return parsed
                }
            }
            if (bestPlain.isEmpty() && netease.second.isNotBlank()) bestPlain = netease.second
        }

        if (bestPlain.isNotBlank()) {
            runCatching { dir.mkdirs(); txt.writeText(bestPlain); miss.delete() }
            return plain(bestPlain)
        }

        if (!lrclibAnswered && yt == null && netease == null) {
            retry[key] = nowMs() + 60_000
            return null
        }

        runCatching { dir.mkdirs(); miss.writeText(seconds.toString()) }
        return emptyList()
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

    /** Fallback to NetEase Cloud Music public lyric API (strong coverage for Mandarin/Cantonese/Japanese/Korean/pop). */
    private fun askNetease(title: String, artist: String, seconds: Long): Pair<String, String>? = runCatching {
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
        val songs = JSONObject(sr.text).optJSONObject("result")?.optJSONArray("songs") ?: return@runCatching "" to ""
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
        if (pickedId <= 0L) return@runCatching "" to ""
        val lr = http(
            "https://music.163.com/api/song/lyric?id=$pickedId&lv=-1&kv=-1&tv=-1",
            headers = headers,
            connectMs = 4_500,
            readMs = 5_500,
        )
        if (lr.code != 200) return@runCatching null
        val lrcText = JSONObject(lr.text).optJSONObject("lrc")?.optString("lyric").orEmpty()
        if (lrcText.isBlank()) return@runCatching "" to ""
        if (stamp.containsMatchIn(lrcText)) lrcText to "" else "" to lrcText
    }.getOrNull()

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
