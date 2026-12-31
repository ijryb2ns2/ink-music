package app.ink.music

import kotlinx.coroutines.launch

/** The iPhone's runners for YouTube's streams (iosMain: JavaScriptCore and a hidden WKWebView). */
expect fun tubeJs(): TubeJs

/**
 * YouTube Music on the iPhone (2026-11-07): its search, records, playlists and mixes by InnerTube (shared with the
 * phone and the computer); its songs' audio found as each plays ([TubeStream]). Signed in on this iPhone
 * ([youtubeSignIn]), or by the sign-in your computer hands on in sync (the phone's, handed it), kept in youtube.json.
 * A song's id is YouTube's ("youtube" its kind), a record's or list's its browse id.
 */
object Tube {
    data class Who(val name: String, val handle: String)

    private val file get() = File(Here.dir, "youtube.json")
    val who = kotlinx.coroutines.flow.MutableStateFlow<Who?>(null)
    private var signed: InnerTube? = null
    private var signedOut: InnerTube? = null
    private var tubeStreams: TubeStream? = null

    /** YouTube Music as you if signed in, else as a visitor. */
    val api: InnerTube get() = guard.run { signed ?: signedOut ?: InnerTube().also { signedOut = it } }
    private val streams: TubeStream get() = guard.run {
        tubeStreams ?: TubeStream(tubeJs(), Here.dir, signed).apply { log = { println("ink-youtube $it") } }.also { tubeStreams = it }
    }

    private fun of(o: JSONObject) = InnerTube(o.optString("cookie"), o.optString("visitor").ifEmpty { null }, o.optString("sync").ifEmpty { null },
        o.optString("version").ifEmpty { InnerTube.VERSION })

    /** The kept sign-in read, as the app opens. */
    fun start() {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
        guard.run { signed = of(o); tubeStreams = null; found.clear() }
        who.value = Who(o.optString("name"), o.optString("handle"))
    }

    /** A sign-in handed on by the computer: tried (who are they?), kept if it works. Blocking. */
    fun take(auth: String) {
        val o = runCatching { JSONObject(auth) }.getOrNull() ?: return
        val cookie = o.optString("cookie").ifEmpty { return }
        if (runCatching { JSONObject(file.readText()).optString("cookie") }.getOrNull() == cookie) return
        val w = of(o).who() ?: return
        Keep.write(file, JSONObject(auth).put("name", w.name).put("handle", w.handle).toString())
        start()
        library.value = null
        warm()
    }

    fun signOut() {
        file.delete()
        guard.run { signed = null; tubeStreams = null; found.clear() }
        who.value = null; library.value = null
    }

    /** Your YouTube Music, read once a run (and after a sign-in): your mixes, your playlists, your liked songs, your history, your home, your saved albums. */
    data class Library(
        val mixes: List<Album>,
        val lists: List<Album>,
        val liked: List<Song>,
        val history: List<Song>,
        val home: List<Pair<String, List<Album>>>,
        val albums: List<Album> = emptyList(),
    )
    val library = kotlinx.coroutines.flow.MutableStateFlow<Library?>(null)
    val history = kotlinx.coroutines.flow.MutableStateFlow<List<Song>>(emptyList())
    val albumUpgrades = kotlinx.coroutines.flow.MutableStateFlow(0)

    private val albumMapFile get() = File(Here.dir, "album-versions.json")
    private val liveToStudioFile get() = File(Here.dir, "live-to-studio.json")
    private val aliasFile get() = File(Here.dir, "tube-aliases.json")
    private var albumMapLoaded = false
    private val albumMap = HashMap<String, Song>()
    private val liveToStudioMap = HashMap<String, Song>()
    private val liveToStudioTried = HashSet<String>()
    private val rawAliases = HashMap<String, MutableSet<String>>()
    private val albumTried = HashSet<String>()
    private val explicitIds = HashSet<String>()
    private val explicitChecked = HashSet<String>()
    private val videoThumbIds = HashSet<String>()

    private fun loadAlbumMapLocked() {
        if (albumMapLoaded) return
        albumMapLoaded = true
        runCatching { JSONObject(aliasFile.readText()) }.getOrNull()?.let { ao ->
            ao.keys().forEach { k ->
                val arr = ao.optJSONArray(k) ?: return@forEach
                val set = rawAliases.getOrPut(k) { HashSet() }
                for (i in 0 until arr.length()) arr.optString(i).takeIf(String::isNotEmpty)?.let { set += it }
            }
        }
        fun loadMapInto(file: File, dst: MutableMap<String, Song>) {
            val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return
            o.keys().forEach { k ->
                val v = o.optJSONObject(k) ?: return@forEach
                val id = v.optString("id").ifEmpty { return@forEach }
                dst[k] = Song(
                    id = id,
                    title = v.optString("title"),
                    artist = v.optString("artist"),
                    album = v.optString("album"),
                    albumId = v.optString("albumId"),
                    cover = v.optString("cover").ifEmpty { null },
                    duration = v.optLong("duration"),
                    track = 0,
                    disc = 1,
                    kind = "youtube",
                )
            }
        }
        loadMapInto(albumMapFile, albumMap)
        loadMapInto(liveToStudioFile, liveToStudioMap)
    }

    private fun saveSongMapLocked(file: File, src: Map<String, Song>, limit: Int = 600) {
        val o = JSONObject()
        src.entries.toList().takeLast(limit).forEach { (k, s) ->
            o.put(
                k,
                JSONObject()
                    .put("id", s.id)
                    .put("title", s.title)
                    .put("artist", s.artist)
                    .put("album", s.album)
                    .put("albumId", s.albumId)
                    .put("cover", s.cover.orEmpty())
                    .put("duration", s.duration),
            )
        }
        Keep.write(file, o.toString())
    }

    private fun saveAlbumMapLocked() = saveSongMapLocked(albumMapFile, albumMap, 600)
    private fun saveLiveToStudioMapLocked() = saveSongMapLocked(liveToStudioFile, liveToStudioMap, 400)

    private val nonSquareThumbRe = Regex("""=w(\d+)-h(\d+)""")
    private val cleanVersionRe = Regex("""(?:[\[(]\s*(?:clean(?:\s+(?:version|edit))?|censored|radio\s*edit)\s*[\])]|\bclean\s+(?:version|edit)\b)""", RegexOption.IGNORE_CASE)
    private val videoTagRe = Regex(
        """\s*(?:[\[(][^)\]]*(?:official|music video|video|m/v|mv|audio|lyrics?|lyric|ver\.|version|performance|live|visualizer|4k|hd|uhd|hq|topic|remaster|explicit|clean|studio|中字|歌詞|純享|動態|高音質|音頻)[^)\]]*[\])]|【[^】]*(?:mv|m/v|audio|official|lyrics?|live|topic|中字|歌詞|純享|動態|高音質|音頻|官方)[^】]*】|「[^」]*(?:mv|audio|official|歌詞|中字)[^」]*」)""",
        RegexOption.IGNORE_CASE,
    )

    private fun cleanYtTitle(raw: String): String = raw
        .replace(videoTagRe, "")
        .replace(Regex("""\s*\|\s*(?:official|music\s*video|mv|m/v|audio|lyrics?).*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*[-–]\s*(?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|m/v|mv)\s*$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s*(?:official\s*(?:music\s*)?video|official\s*audio|m/v)\s*$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun cleanYtArtist(raw: String): String = raw
        .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""\s+Official$""", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun isNonSquareGoogleThumb(url: String?): Boolean {
        if (url == null || "lh3.googleusercontent.com" !in url) return false
        val m = nonSquareThumbRe.find(url) ?: return false
        val w = m.groupValues[1].toIntOrNull() ?: return false
        val h = m.groupValues[2].toIntOrNull() ?: return false
        return w > 0 && h > 0 && w != h
    }

    private fun isVideoThumbUrl(url: String?): Boolean =
        url.isNullOrBlank() || "i.ytimg.com" in url || isNonSquareGoogleThumb(url)

    private val featSuffixRe = Regex("""\s*(?:[\[(]\s*(?:feat\.?|ft\.?|with)\b[^)\]]*[\])]|\b(?:feat\.?|ft\.?)\s+.*)$""", RegexOption.IGNORE_CASE)
    private val variantVersionRe = Regex("""\b(?:extended|slowed|sped\s*up|reverb|nightcore|mashup|remix|live|acoustic|karaoke|instrumental|acapella|a\s*capella|8d|loop|hour|medley|cover)\b""", RegexOption.IGNORE_CASE)
    private val liveBracketRe = Regex("""\s*[\[(【「][^)\]}】」]*(?:\blive\b|\bin\s+concert\b|\bconcert\b|\bunplugged\b|\btour\b|演唱會|現場|巡迴|巡演|不插電|ライブ|コンサート)[^)\]}】」]*[\])】」]""", RegexOption.IGNORE_CASE)
    private val liveDashSuffixRe = Regex("""\s*[-–—/|]\s*(?:live(?:\s+(?:at|from|in|on|version|ver\.?|performance|session|recording|tour|concert|20\d{2}|19\d{2}))?.*|in\s+concert.*|concert\s+(?:ver\.?|version).*|mtv\s+unplugged.*|unplugged.*|tiny\s+desk.*|(?:演唱會|現場版?|現場演唱|巡迴|巡演|不插電|ライブ|コンサート).*)$""", RegexOption.IGNORE_CASE)
    private val liveInlineMarkerRe = Regex("""\b(?:live\s+(?:at|from|in|on|version|ver\.?|performance|session|recording)|in\s+concert|concert\s+ver\.?|concert\s+version|mtv\s+unplugged|tiny\s+desk|world\s+tour|fancam)\b|(?:演唱會|現場版|現場演唱|巡迴演唱會|巡演現場|不插電|ライブ|コンサート)""", RegexOption.IGNORE_CASE)
    private val liveAlbumRe = Regex("""\b(?:live(?:\s+(?:at|from|in|on))?|in\s+concert|unplugged|tiny\s+desk)\b|(?:演唱會|現場|巡迴|巡演|不插電|ライブ|コンサート)""", RegexOption.IGNORE_CASE)

    fun isLiveTitle(title: String, album: String = ""): Boolean {
        if (liveBracketRe.containsMatchIn(title) || liveDashSuffixRe.containsMatchIn(title) || liveInlineMarkerRe.containsMatchIn(title)) return true
        if (album.isNotBlank() && liveAlbumRe.containsMatchIn(album)) return true
        return false
    }

    fun isLiveVersion(s: Song): Boolean = s.kind == "youtube" && isLiveTitle(s.title, s.album)

    private fun stripLiveMarkers(raw: String): String =
        raw.replace(liveBracketRe, "")
            .replace(liveDashSuffixRe, "")
            .replace(liveInlineMarkerRe, "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('-', '–', '—', '/', '|')
            .trim()

    private fun variantTags(raw: String): Set<String> =
        variantVersionRe.findAll(raw).map { it.value.lowercase().replace(Regex("""\s+"""), " ") }.toSet()

    private fun sameVariant(origTitle: String, resTitle: String): Boolean {
        val origTags = variantTags(origTitle)
        val resTags = variantTags(resTitle)
        return resTags.all { it in origTags }
    }

    private fun baseTrackTitle(raw: String): String {
        val cleaned = cleanYtTitle(raw).ifEmpty { raw }
        return cleaned.replace(featSuffixRe, "").trim().ifEmpty { cleaned }
    }

    private fun trackTitleOptions(raw: String): Set<String> {
        val cleaned = cleanYtTitle(raw).ifEmpty { raw }
        val splitSecond = if (" - " in cleaned) cleaned.substringAfter(" - ").trim() else null
        return buildSet {
            Search.fold(cleaned).takeIf { it.isNotEmpty() }?.let(::add)
            Search.fold(baseTrackTitle(cleaned)).takeIf { it.isNotEmpty() }?.let(::add)
            if (!splitSecond.isNullOrBlank()) {
                Search.fold(splitSecond).takeIf { it.isNotEmpty() }?.let(::add)
                Search.fold(baseTrackTitle(splitSecond)).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }

    private fun artistTokens(raw: String): List<String> =
        cleanYtArtist(raw)
            .split(", ", " & ", " feat. ", " ft. ", " x ", " X ")
            .map { Search.fold(cleanYtArtist(it)) }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun isCompatibleUpgrade(orig: Song, resolved: Song): Boolean {
        if (orig.id == resolved.id) return true
        if (orig.albumId.startsWith("MPREb") && !hasVideoMarkers(orig.title) && !isCleanTitle(orig.title)) return false
        if (!sameVariant(orig.title, resolved.title)) return false
        if (orig.duration > 0L && resolved.duration > 0L && kotlin.math.abs(resolved.duration - orig.duration) > 25_000L) return false
        val origTitles = trackTitleOptions(orig.title)
        val resTitles = trackTitleOptions(resolved.title)
        if (origTitles.isNotEmpty() && resTitles.isNotEmpty() && origTitles.none { it in resTitles }) return false
        val origArtists = artistTokens(orig.artist)
        val resArtists = artistTokens(resolved.artist)
        val looksLikeUploader = " - Topic" in orig.artist || "vevo" in orig.artist.lowercase() || " - " in cleanYtTitle(orig.title)
        if (!looksLikeUploader && origArtists.isNotEmpty() && resArtists.isNotEmpty()) {
            val artistMatches = origArtists.any { a -> resArtists.any { b -> a == b || a.contains(b) || b.contains(a) } }
            if (!artistMatches) return false
        }
        return true
    }

    private fun isCleanTitle(title: String): Boolean =
        cleanVersionRe.containsMatchIn(title)

    private fun hasVideoMarkers(title: String): Boolean =
        cleanYtTitle(title) != title.trim()

    private fun isOfficialSquare(s: Song): Boolean =
        !isVideoThumbUrl(s.cover) &&
            s.album.isNotBlank() &&
            !hasVideoMarkers(s.title) &&
            !isCleanTitle(s.title) &&
            (s.albumId.isNotBlank() || "mzstatic.com" in s.cover.orEmpty() || "dzcdn.net" in s.cover.orEmpty()) &&
            guard.run { s.id !in videoThumbIds }

    private fun recordAliasLocked(a: String, b: String) {
        if (a.isBlank() || b.isBlank() || a == b) return
        loadAlbumMapLocked()
        val sa = rawAliases.getOrPut(a) { HashSet() }
        val sb = rawAliases.getOrPut(b) { HashSet() }
        if (sa.add(b) or sb.add(a)) {
            val o = JSONObject()
            rawAliases.entries.toList().takeLast(600).forEach { (k, v) ->
                if (v.isNotEmpty()) o.put(k, JSONArray(v.toList()))
            }
            Keep.write(aliasFile, o.toString())
        }
    }

    /** All YouTube videoIds linked to [id] via [albumMap] or MPTC [rawAliases] (original MV/clean id <-> upgraded official album id). */
    fun aliasesOf(id: String): Set<String> = guard.run {
        loadAlbumMapLocked()
        val seen = HashSet<String>()
        val queue = ArrayDeque<String>()
        queue += id
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            if (!seen.add(cur)) continue
            albumMap[cur]?.id?.let { if (it !in seen) queue += it }
            albumMap.forEach { (k, v) ->
                if (v.id == cur && k !in seen) queue += k
                if (k == cur && v.id !in seen) queue += v.id
            }
            rawAliases[cur]?.forEach { if (it !in seen) queue += it }
        }
        seen
    }

    /** Synchronous cached album-version lookup (never blocks). Live/concert tracks stay untouched unless [allowLiveToStudio] is true. */
    fun cachedAlbum(s: Song, allowLiveToStudio: Boolean = false): Song {
        if (s.kind != "youtube") return s
        if (isLiveVersion(s)) {
            if (!allowLiveToStudio) return s
            val liveHit = guard.run {
                loadAlbumMapLocked()
                liveToStudioMap[s.id]
            } ?: return s
            return liveHit.copy(track = s.track, disc = s.disc)
        }
        if (!SoundPrefs.preferAlbumVersion.value) return s
        val found = guard.run {
            loadAlbumMapLocked()
            val hit = albumMap[s.id] ?: return@run null
            if (!isCompatibleUpgrade(s, hit)) {
                albumMap.remove(s.id)
                saveAlbumMapLocked()
                null
            } else hit
        } ?: return s
        return found.copy(track = s.track, disc = s.disc)
    }

    /** True if this YouTube track looks like a music video / clean edit / non-album upload (not already an official album square track). */
    fun needsAudioUpgrade(s: Song, allowLiveToStudio: Boolean = false): Boolean {
        if (s.kind != "youtube") return false
        if (isLiveVersion(s)) {
            return allowLiveToStudio && guard.run {
                loadAlbumMapLocked()
                s.id !in liveToStudioMap && s.id !in liveToStudioTried
            }
        }
        if (!SoundPrefs.preferAlbumVersion.value) return false
        if (isOfficialSquare(s)) return false
        if (s.albumId.startsWith("MPREb") && !hasVideoMarkers(s.title) && !isCleanTitle(s.title) && !isVideoThumbUrl(s.cover) && guard.run { s.id !in videoThumbIds }) {
            return false
        }
        val cached = guard.run { loadAlbumMapLocked(); albumMap[s.id]?.takeIf { isCompatibleUpgrade(s, it) } }
        if (cached != null && isOfficialSquare(cached)) return false
        if (guard.run { s.id in albumTried }) return false
        return isVideoThumbUrl(s.cover) || hasVideoMarkers(s.title) || isCleanTitle(s.title) || s.albumId.isBlank() || guard.run { s.id in videoThumbIds }
    }

    /**
     * True only when the track's actual audio likely differs from the official studio version (MV / clean / live),
     * so we avoid blocking playback startup on InnerTube search just because metadata lacks `albumId` or square art.
     */
    fun needsFastAudioSwap(s: Song, allowLiveToStudio: Boolean = false): Boolean {
        if (s.kind != "youtube") return false
        if (isLiveVersion(s)) {
            return allowLiveToStudio && guard.run {
                loadAlbumMapLocked()
                s.id !in liveToStudioMap && s.id !in liveToStudioTried
            }
        }
        if (!SoundPrefs.preferAlbumVersion.value) return false
        if (guard.run { s.id in albumTried }) return false
        val cached = guard.run { loadAlbumMapLocked(); albumMap[s.id]?.takeIf { isCompatibleUpgrade(s, it) } }
        if (cached != null && isOfficialSquare(cached)) return false
        return hasVideoMarkers(s.title) || isCleanTitle(s.title)
    }

    private fun resolveStudioFromLive(s: Song): Song {
        val cached = guard.run {
            loadAlbumMapLocked()
            val hit = liveToStudioMap[s.id]
            if (hit != null) return@run hit.copy(track = s.track, disc = s.disc)
            if (s.id in liveToStudioTried) return@run s
            liveToStudioTried += s.id
            null
        }
        if (cached != null) return cached
        val baseTitle = stripLiveMarkers(cleanYtTitle(s.title).ifEmpty { s.title }).ifBlank { return s }
        val cleanArtist = cleanYtArtist(s.artist)
        val primaryArtist = cleanArtist.substringBefore(", ").substringBefore(" feat.").substringBefore(" ft.").trim()
        val splitParts = if (" - " in baseTitle) {
            baseTitle.substringBefore(" - ").trim() to baseTitle.substringAfter(" - ").trim()
        } else null
        val foldedTitles = trackTitleOptions(baseTitle)
        val rawArtists = (artistTokens(s.artist) + listOfNotNull(splitParts?.first?.let { Search.fold(cleanYtArtist(it)) }.takeIf { !it.isNullOrEmpty() }))
            .distinct()

        fun sameTrack(t: InnerTube.Track): Boolean {
            if (isLiveTitle(t.title, t.album.orEmpty())) return false
            if (!sameVariant(baseTitle, t.title)) return false
            val candidates = trackTitleOptions(t.title)
            return foldedTitles.any { it in candidates }
        }
        fun sameArtist(t: InnerTube.Track): Boolean {
            if (rawArtists.isEmpty()) return true
            val ta = t.artists.flatMap(::artistTokens)
            return rawArtists.any { a -> ta.any { it == a || it.contains(a) || a.contains(it) } }
        }

        val queries = buildList {
            if (primaryArtist.isNotEmpty()) add("$primaryArtist $baseTitle".trim())
            if (splitParts != null && splitParts.second.isNotEmpty()) add("${splitParts.first} ${splitParts.second}".trim())
            if (baseTitle.length >= 3) add(baseTitle)
        }.distinct()
        var candidate: InnerTube.Track? = null
        for (q in queries) {
            val hits = runCatching { api.searchSongs(q, 10) }.getOrDefault(emptyList())
                .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
            candidate = hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && (t.seconds == 0 || t.seconds >= 45) && sameTrack(t) && sameArtist(t) && !isVideoThumbUrl(t.art) && t.albumId != null }
                ?: hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && (t.seconds == 0 || t.seconds >= 45) && sameTrack(t) && sameArtist(t) && !isVideoThumbUrl(t.art) }
                ?: hits.firstOrNull { t -> !t.isVideo && (t.seconds == 0 || t.seconds >= 45) && sameTrack(t) && sameArtist(t) }
            if (candidate != null) break
        }
        val resolved = candidate?.let { song(it, null, null) }
            ?.takeIf { it.id != s.id && !isLiveVersion(it) }
            ?: return s
        guard.run {
            loadAlbumMapLocked()
            liveToStudioMap[s.id] = resolved
            explicitChecked += resolved.id
            saveLiveToStudioMapLocked()
        }
        return resolved.copy(track = s.track, disc = s.disc)
    }

    /** Fast audio-only upgrade (YouTube album/song lookup only, skipping Apple Music / CoverArtArchive art searches). */
    fun preferAlbumAudio(s: Song, allowLiveToStudio: Boolean = false): Song {
        if (isLiveVersion(s)) return if (allowLiveToStudio) resolveStudioFromLive(s) else s
        if (!needsAudioUpgrade(s, allowLiveToStudio)) return cachedAlbum(s, allowLiveToStudio)
        val alreadyOfficialSquare = s.albumId.startsWith("MPREb") && !hasVideoMarkers(s.title) && !isCleanTitle(s.title) && !isVideoThumbUrl(s.cover) && guard.run { s.id !in videoThumbIds }
        val rawCleanTitle = cleanYtTitle(s.title).ifEmpty { s.title }
        val cleanArtist = cleanYtArtist(s.artist)
        val primaryArtist = cleanArtist.substringBefore(", ").substringBefore(" feat.").substringBefore(" ft.").trim()
        val splitParts = if (" - " in rawCleanTitle) {
            rawCleanTitle.substringBefore(" - ").trim() to rawCleanTitle.substringAfter(" - ").trim()
        } else null
        val foldedTitles = trackTitleOptions(s.title)
        val rawArtists = (artistTokens(s.artist) + listOfNotNull(splitParts?.first?.let { Search.fold(cleanYtArtist(it)) }.takeIf { !it.isNullOrEmpty() }))
            .distinct()

        fun sameTrack(t: InnerTube.Track): Boolean {
            if (!sameVariant(s.title, t.title)) return false
            val candidates = trackTitleOptions(t.title)
            return foldedTitles.any { it in candidates }
        }
        fun sameArtist(t: InnerTube.Track): Boolean {
            if (rawArtists.isEmpty()) return true
            val ta = t.artists.flatMap(::artistTokens)
            return rawArtists.any { a -> ta.any { it == a || it.contains(a) || a.contains(it) } }
        }
        fun sameDuration(t: InnerTube.Track): Boolean {
            if (s.duration <= 0L || t.seconds <= 0) return true
            return kotlin.math.abs(t.seconds * 1000L - s.duration) <= 25_000L
        }

        var candidate: InnerTube.Track? = null
        if (!alreadyOfficialSquare && s.albumId.startsWith("MPREb") && !isCleanTitle(s.title)) {
            val albumTracks = runCatching { api.album(s.albumId).second }.getOrDefault(emptyList())
                .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
            candidate = albumTracks.firstOrNull { sameTrack(it) && sameDuration(it) && !it.isVideo && !isVideoThumbUrl(it.art) && !isCleanTitle(it.title) }
                ?: albumTracks.firstOrNull { sameTrack(it) && sameDuration(it) && !it.isVideo && !isCleanTitle(it.title) }
        }
        if (candidate == null) {
            val q = if (primaryArtist.isNotEmpty()) "$primaryArtist $rawCleanTitle".trim() else rawCleanTitle
            if (q.length >= 3) {
                val hits = runCatching { api.searchSongs(q, 8) }.getOrDefault(emptyList())
                    .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
                val explicitHit = hits.firstOrNull { t -> t.isExplicit && !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) }
                if (explicitHit != null) {
                    candidate = explicitHit
                } else if (!alreadyOfficialSquare) {
                    candidate = hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) && t.albumId != null }
                        ?: hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) }
                }
            }
        }
        guard.run { explicitChecked += s.id; albumTried += s.id }
        val resolved = candidate?.let { song(it, s.album.ifBlank { null }, s.cover) }
            ?.takeIf { !it.cover.isNullOrBlank() && isCompatibleUpgrade(s, it) }
            ?: return s
        guard.run {
            loadAlbumMapLocked()
            albumMap[s.id] = resolved
            albumMap[resolved.id] = resolved
            explicitChecked += resolved.id
            if (!isVideoThumbUrl(resolved.cover)) videoThumbIds.remove(resolved.id)
            saveAlbumMapLocked()
        }
        return resolved.copy(track = s.track, disc = s.disc)
    }

    /** Upgrade a YouTube Music MV / `(Audio)` / video-thumb track to its official album track (square studio art + album name). */
    fun preferAlbum(s: Song, allowLiveToStudio: Boolean = false): Song {
        if (s.kind != "youtube") return s
        if (isLiveVersion(s)) return if (allowLiveToStudio) resolveStudioFromLive(s) else s
        if (!SoundPrefs.preferAlbumVersion.value) return s
        if (isOfficialSquare(s)) return s
        val existing: Song? = guard.run {
            loadAlbumMapLocked()
            val cached = albumMap[s.id]?.takeIf { isCompatibleUpgrade(s, it) }
            if (cached != null && isOfficialSquare(cached)) cached
            else if (s.id in albumTried) s
            else {
                albumTried += s.id
                null
            }
        }
        if (existing != null) return if (existing === s) s else existing.copy(track = s.track, disc = s.disc)

        val rawCleanTitle = cleanYtTitle(s.title).ifEmpty { s.title }
        val cleanArtist = cleanYtArtist(s.artist)
        val primaryArtist = cleanArtist.substringBefore(", ").substringBefore(" feat.").substringBefore(" ft.").trim()
        val splitParts = if (" - " in rawCleanTitle) {
            rawCleanTitle.substringBefore(" - ").trim() to rawCleanTitle.substringAfter(" - ").trim()
        } else null
        val foldedTitles = trackTitleOptions(s.title)
        val rawArtists = (artistTokens(s.artist) + listOfNotNull(splitParts?.first?.let { Search.fold(cleanYtArtist(it)) }.takeIf { !it.isNullOrEmpty() }))
            .distinct()

        fun sameTrack(t: InnerTube.Track): Boolean {
            if (!sameVariant(s.title, t.title)) return false
            val candidates = trackTitleOptions(t.title)
            return foldedTitles.any { it in candidates }
        }
        fun sameArtist(t: InnerTube.Track): Boolean {
            if (rawArtists.isEmpty()) return true
            val ta = t.artists.flatMap(::artistTokens)
            return rawArtists.any { a -> ta.any { it == a || it.contains(a) || a.contains(it) } }
        }
        fun sameDuration(t: InnerTube.Track): Boolean {
            if (s.duration <= 0L || t.seconds <= 0) return true
            return kotlin.math.abs(t.seconds * 1000L - s.duration) <= 25_000L
        }

        var candidate: InnerTube.Track? = null
        if (s.albumId.startsWith("MPREb") && !isCleanTitle(s.title)) {
            val albumTracks = runCatching { api.album(s.albumId).second }.getOrDefault(emptyList())
                .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
            candidate = albumTracks.firstOrNull { sameTrack(it) && sameDuration(it) && !it.isVideo && !isVideoThumbUrl(it.art) && !isCleanTitle(it.title) }
                ?: albumTracks.firstOrNull { sameTrack(it) && sameDuration(it) && !it.isVideo && !isCleanTitle(it.title) }
        }
        if (candidate == null && !(s.albumId.startsWith("MPREb") && !hasVideoMarkers(s.title) && !isCleanTitle(s.title))) {
            val queries = buildList {
                if (primaryArtist.isNotEmpty()) add("$primaryArtist $rawCleanTitle".trim())
                if (splitParts != null && splitParts.second.isNotEmpty()) add("${splitParts.first} ${splitParts.second}".trim())
                if (rawCleanTitle.length >= 3) add(rawCleanTitle)
            }.distinct()
            for (q in queries) {
                val hits = runCatching { api.searchSongs(q, 8) }.getOrDefault(emptyList())
                    .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
                candidate = hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) && t.albumId != null }
                    ?: hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) }
                if (candidate != null) break
            }
        }

        var resolved = candidate?.let { song(it, s.album.ifBlank { null }, s.cover) }
            ?.takeIf { !it.cover.isNullOrBlank() && isCompatibleUpgrade(s, it) }
            ?: s
        if (!isOfficialSquare(resolved)) {
            val lookupTitle = if (resolved !== s) cleanYtTitle(resolved.title).ifEmpty { rawCleanTitle } else rawCleanTitle
            val lookupArtist = if (resolved !== s) cleanYtArtist(resolved.artist).ifEmpty { primaryArtist } else primaryArtist
            val appleMatch = runCatching {
                MotionCover.resolveTrack(lookupArtist, lookupTitle)
                    ?: splitParts?.let { (sa, st) -> MotionCover.resolveTrack(cleanYtArtist(sa), st) }
            }.getOrNull()
            if (appleMatch != null) {
                resolved = resolved.copy(
                    title = if (hasVideoMarkers(resolved.title)) appleMatch.title else resolved.title,
                    artist = if (resolved.artist.isBlank() || " - Topic" in resolved.artist || resolved.artist == splitParts?.first) appleMatch.artist else resolved.artist,
                    album = resolved.album.ifBlank { appleMatch.album },
                    cover = appleMatch.coverUrl ?: resolved.cover,
                )
            } else if (isVideoThumbUrl(resolved.cover)) {
                val fallbackCover = runCatching { FoundCovers.song(File(Here.dir, "covers"), lookupTitle, lookupArtist) }.getOrNull()
                    ?: splitParts?.let { (sa, st) -> runCatching { FoundCovers.song(File(Here.dir, "covers"), st, cleanYtArtist(sa)) }.getOrNull() }
                if (fallbackCover != null) {
                    resolved = resolved.copy(
                        title = if (hasVideoMarkers(resolved.title)) lookupTitle else resolved.title,
                        artist = cleanYtArtist(resolved.artist).ifBlank { resolved.artist },
                        cover = fallbackCover,
                    )
                }
            }
        }
        if (resolved == s) return s

        guard.run {
            loadAlbumMapLocked()
            albumMap[s.id] = resolved
            albumMap[resolved.id] = resolved
            if (!isVideoThumbUrl(resolved.cover)) videoThumbIds.remove(resolved.id)
            saveAlbumMapLocked()
        }
        // refresh cached library/history entries in place
        history.value = history.value.map { if (it.id == s.id) resolved else it }
        library.value = library.value?.let { lib ->
            lib.copy(
                liked = lib.liked.map { if (it.id == s.id) resolved else it },
                history = lib.history.map { if (it.id == s.id) resolved else it },
            )
        }
        Loved.upgrade(s.id, resolved)
        albumUpgrades.value += 1
        return resolved.copy(track = s.track, disc = s.disc)
    }

    private var upgrading = false

    /** Upgrade a list of YouTube songs in the background (single-runner, capped and gently paced so it never floods InnerTube). */
    fun upgradeSongs(songs: List<Song>) {
        if (!SoundPrefs.preferAlbumVersion.value) return
        val todo = guard.run {
            if (upgrading) return@run emptyList()
            val picked = songs.filter { it.kind == "youtube" && !isLiveVersion(it) && !isOfficialSquare(it) && it.id !in albumTried && cachedAlbum(it) == it }
                .distinctBy { it.id }
                .take(6)
            if (picked.isEmpty()) return@run emptyList()
            upgrading = true
            picked
        }
        if (todo.isEmpty()) return
        Here.work.launch {
            try {
                for ((idx, s) in todo.withIndex()) {
                    if (backoffRemainingMs() > 0L) break
                    if (idx > 0) kotlinx.coroutines.delay(350L)
                    preferAlbum(s)
                }
            } finally {
                guard.run { upgrading = false }
            }
        }
    }

    fun readLibrary(): Library? {
        if (who.value == null) return null
        library.value?.let { return it }
        val t = api
        val home = runCatching { t.home(12) }.getOrDefault(emptyList())
        val mixes = home.flatMap { s -> s.items.filter { it.kind == InnerTube.Kind.PLAYLIST && (it.id.startsWith("VLRDTMAK") || it.id.startsWith("RDTMAK") || "mix" in s.title.lowercase()) } }
            .distinctBy { it.id }.map(::list)
        val lists = runCatching { t.items("FEmusic_liked_playlists", 200) }.getOrDefault(emptyList())
            .filter { it.kind == InnerTube.Kind.PLAYLIST && it.id != "VLLM" && it.id != "VLSE" }.map(::list)
        val likedFetch = runCatching { t.tracks("VLLM", LIKED_MOST).map { cachedAlbum(song(it)) } }
        val liked = likedFetch.getOrNull().orEmpty()
        val hist = runCatching { t.tracks("FEmusic_history", 100) }.getOrDefault(emptyList()).map { cachedAlbum(song(it)) }
        history.value = hist
        if (likedFetch.isSuccess) Loved.reconcileTube(liked)
        val syncedLiked = if (likedFetch.isSuccess) Loved.songs.value.filter { it.kind == "youtube" } else liked
        val shelves = home.filter { s -> s.items.any { it.kind == InnerTube.Kind.RECORD } }
            .map { s -> s.title to s.items.filter { it.kind == InnerTube.Kind.RECORD }.map(::record) }.filter { it.second.isNotEmpty() }
        val savedAlbums = runCatching { t.items("FEmusic_liked_albums", 200) }.getOrDefault(emptyList())
            .filter { it.kind == InnerTube.Kind.RECORD }.map(::record)
        upgradeSongs(hist + syncedLiked)
        val vidRecords = shelves.flatMap { it.second }.filter { "i.ytimg.com" in it.cover.orEmpty() }
        if (vidRecords.isNotEmpty() && SoundPrefs.preferAlbumVersion.value) {
            Here.work.launch {
                val fixed = HashMap<String, String>()
                vidRecords.take(20).forEach { a ->
                    runCatching { FoundCovers.link(File(Here.dir, "covers"), a.title, a.artist) }.getOrNull()?.let { fixed[a.id] = it }
                }
                if (fixed.isNotEmpty()) {
                    library.value = library.value?.let { lib ->
                        lib.copy(home = lib.home.map { (t, recs) -> t to recs.map { r -> fixed[r.id]?.let { r.copy(cover = it) } ?: r } })
                    }
                    albumUpgrades.value += 1
                }
            }
        }
        return Library(mixes, lists, syncedLiked, hist, shelves, savedAlbums).also { library.value = it }
    }

    /** Re-fetches YouTube Music liked songs (`VLLM`) live so likes and unlikes from YouTube Music sync both ways. */
    fun refreshLiked(): List<Song> {
        if (who.value == null) return emptyList()
        if (library.value == null) return readLibrary()?.liked.orEmpty()
        val fresh = runCatching { api.tracks("VLLM", LIKED_MOST) }.getOrNull()?.map { cachedAlbum(song(it)) } ?: return library.value?.liked.orEmpty()
        library.value = library.value?.copy(liked = fresh)
        Loved.reconcileTube(fresh)
        upgradeSongs(fresh)
        return library.value?.liked.orEmpty()
    }

    /** Re-fetches YouTube Music listening history (`FEmusic_history`) live. */
    fun refreshHistory(): List<Song> {
        if (who.value == null) return emptyList()
        if (library.value == null) return readLibrary()?.history.orEmpty()
        val fresh = runCatching { api.tracks("FEmusic_history", 100) }.getOrNull()?.map { cachedAlbum(song(it)) } ?: return history.value
        history.value = fresh
        library.value = library.value?.copy(history = fresh)
        upgradeSongs(fresh)
        return fresh
    }

    fun isAlbumSaved(albumId: String): Boolean = library.value?.albums?.any { it.id == albumId } == true

    fun saveAlbum(album: Album, on: Boolean): Boolean {
        if (who.value == null || !album.id.startsWith("MPREb")) return false
        val playlistId = runCatching { api.albumPlaylist(album.id) }.getOrNull() ?: return false
        val ok = runCatching { api.save(playlistId, on) }.getOrDefault(false)
        if (!ok) return false
        library.value = library.value?.let { lib ->
            val next = if (on) (listOf(album) + lib.albums.filterNot { it.id == album.id })
            else lib.albums.filterNot { it.id == album.id }
            lib.copy(albums = next)
        }
        return true
    }

    /** A playlist or a mix as a record-shaped thing: its id, its name, whose, its picture. */
    fun list(i: InnerTube.Item): Album = Album(i.id, i.title, i.subtitle.substringAfter(" • ", "").ifEmpty { i.subtitle }, i.art, 0, youtube = true)

    /** Heard here: told to YouTube's history (so its mixes know), respecting Private Listening and history setting. */
    fun played(id: String) { if (who.value != null && SoundPrefs.tellYoutube.value && !ListeningPrefs.privateOn.value) runCatching { api.played(id) } }

    /** Keep YouTube's history list up to date immediately when a YouTube song finishes 30s here. */
    fun recordLocalHistory(s: Song) {
        if (s.kind != "youtube") return
        val cur = history.value
        val next = (listOf(s) + cur.filter { it.id != s.id }).take(100)
        history.value = next
        library.value = library.value?.copy(history = next)
    }

    fun addToPlaylist(listId: String, s: Song): Boolean {
        if (who.value == null) return false
        val vid = if (s.kind == "youtube") s.id else api.searchSongs("${s.artist} ${s.title}", 1).firstOrNull()?.videoId ?: return false
        return runCatching { api.addTo(listId.removePrefix("VL"), vid) }.getOrDefault(false)
    }

    fun makePlaylist(name: String, songs: List<Song>): Album? {
        if (who.value == null || songs.isEmpty()) return null
        val vids = songs.mapNotNull { s ->
            if (s.kind == "youtube") s.id else api.searchSongs("${s.artist} ${s.title}", 1).firstOrNull()?.videoId
        }.distinct()
        if (vids.isEmpty()) return null
        val id = runCatching { api.makePlaylist(name, vids) }.getOrNull() ?: return null
        val made = Album("VL$id", name, "", songs.firstOrNull()?.cover, 0, youtube = true)
        library.value = library.value?.let { it.copy(lists = listOf(made) + it.lists) }
        return made
    }

    fun refreshLibrary(): Library? {
        library.value = null
        return readLibrary()
    }
    private val found = HashMap<String, Pair<String, Long>>()
    private val streamLocks = HashMap<String, Guard>()
    private val guard = Guard()

    private val moodChipCache = HashMap<String, List<InnerTube.QueueChip>>()
    private val artistGraphCache = HashMap<String, ArtistGraphSnapshot>()
    private val seedStyleCache = HashMap<String, List<String>>()
    private val moodCatalogCache = ArrayList<InnerTube.Mood>()
    private val moodPlaylistTracksCache = HashMap<String, List<InnerTube.Track>>()
    private val DISCOVER_KEYWORDS = listOf("discover", "explore", "new", "fresh", "探索", "發現", "新歌", "新發現")

    private data class ArtistGraphSnapshot(
        val similarNames: List<String>,
        val tracks: List<InnerTube.Track>,
        val featuredPlaylists: List<InnerTube.Item>,
        val about: String,
    )

    enum class UpMood(
        val id: String,
        val label: String,
        val keywords: List<String>,
        val queryHint: String,
        val songHint: String,
    ) {
        ALL("all", "all", listOf("all", "similar", "familiar", "全部", "所有"), "", ""),
        SLEEP(
            "sleep",
            "sleep",
            listOf("sleep", "calm", "mellow", "acoustic", "peaceful", "lullaby", "soft", "ambient", "舒眠", "睡眠", "平靜", "柔和"),
            "sleep calm acoustic",
            "acoustic",
        ),
        CHILL(
            "chill",
            "chill",
            listOf("chill", "relax", "downbeat", "downtempo", "lofi", "lo-fi", "laid back", "mellow", "放鬆", "慵懶", "輕鬆", "舒緩"),
            "chill relax mellow",
            "chill",
        ),
        EXCITED(
            "excited",
            "excited",
            listOf("energize", "feel good", "feel-good", "upbeat", "workout", "hype", "pump", "boost", "energy", "happy", "興奮", "活力", "精力充沛", "運動", "熱血", "提神", "開心"),
            "energize upbeat feel good",
            "upbeat",
        ),
        SAD(
            "sad",
            "sad",
            listOf("sad", "melancholy", "heartbreak", "blue", "cry", "emotional", "broken", "難過", "傷感", "抒情", "悲傷", "心碎"),
            "sad heartbreak ballad",
            "ballad",
        ),
        FOCUS(
            "focus",
            "focus",
            listOf("focus", "study", "deep focus", "deep", "instrumental", "concentration", "ambient", "專注", "集中", "讀書", "純音樂"),
            "focus study instrumental",
            "instrumental",
        ),
        PARTY(
            "party",
            "party",
            listOf("party", "dance", "feel good", "happy", "club", "groove", "night out", "派對", "舞曲", "開心", "歡樂"),
            "party dance groove",
            "dance",
        ),
    }

    private data class ScriptProfile(
        val thai: Boolean,
        val hangul: Boolean,
        val kana: Boolean,
        val han: Boolean,
        val cyrillic: Boolean,
        val arabic: Boolean,
        val indic: Boolean,
    ) {
        val pureLatin get() = !thai && !hangul && !kana && !han && !cyrillic && !arabic && !indic
    }

    private fun scriptOf(text: String): ScriptProfile {
        var thai = false; var hangul = false; var kana = false; var han = false
        var cyrillic = false; var arabic = false; var indic = false
        for (ch in text) {
            when (ch.code) {
                in 0x0E00..0x0E7F -> thai = true
                in 0xAC00..0xD7AF, in 0x1100..0x11FF -> hangul = true
                in 0x3040..0x30FF -> kana = true
                in 0x4E00..0x9FFF, in 0x3400..0x4DBF -> han = true
                in 0x0400..0x04FF -> cyrillic = true
                in 0x0600..0x06FF -> arabic = true
                in 0x0900..0x0DFF -> indic = true
            }
        }
        return ScriptProfile(thai, hangul, kana, han, cyrillic, arabic, indic)
    }

    /** Prevents radio/mood queues from jumping abruptly across unrelated languages (e.g., English -> Thai). */
    fun matchesScript(seed: Song, candidate: Song): Boolean {
        val s = scriptOf("${seed.title} ${seed.artist}")
        val c = scriptOf("${candidate.title} ${candidate.artist}")
        if (s.pureLatin) return c.pureLatin
        if (c.thai && !s.thai) return false
        if (c.cyrillic && !s.cyrillic) return false
        if (c.arabic && !s.arabic) return false
        if (c.indic && !s.indic) return false
        if (c.hangul && !s.hangul) return false
        if (c.kana && !s.kana) return false
        if (c.han && !s.han && !s.kana) return false
        return true
    }

    private fun normSongKey(title: String, artist: String): String =
        Search.fold(cleanYtTitle(title)) + "|" + Search.fold(cleanYtArtist(artist.substringBefore(",")))

    private data class FamiliarityIndex(
        val lovedIds: Set<String>,
        val lovedKeys: Set<String>,
        val totalById: Map<String, Int>,
        val totalByKey: Map<String, Int>,
        val recentById: Map<String, Int>,
        val recentByKey: Map<String, Int>,
    ) {
        fun isLoved(s: Song): Boolean {
            if (s.id in lovedIds) return true
            if (aliasesOf(s.id).any { it in lovedIds }) return true
            val k = normSongKey(s.title, s.artist)
            return k != "|" && k in lovedKeys
        }

        fun totalPlays(s: Song): Int {
            val k = normSongKey(s.title, s.artist)
            val byId = maxOf(totalById[s.id] ?: 0, aliasesOf(s.id).maxOfOrNull { totalById[it] ?: 0 } ?: 0)
            val byKey = if (k != "|") totalByKey[k] ?: 0 else 0
            return maxOf(byId, byKey)
        }

        fun recentPlays(s: Song): Int {
            val k = normSongKey(s.title, s.artist)
            val byId = maxOf(recentById[s.id] ?: 0, aliasesOf(s.id).maxOfOrNull { recentById[it] ?: 0 } ?: 0)
            val byKey = if (k != "|") recentByKey[k] ?: 0 else 0
            return maxOf(byId, byKey)
        }

        fun isFresh(s: Song): Boolean = !isLoved(s) && recentPlays(s) == 0 && totalPlays(s) <= 1
    }

    private fun buildFamiliarityIndex(): FamiliarityIndex {
        val lib = library.value
        val lovedSongs = Loved.all(lib?.liked.orEmpty())
        val lovedIds = HashSet<String>(Loved.ids.value)
        val lovedKeys = HashSet<String>()
        for (s in lovedSongs) {
            lovedIds += s.id
            lovedIds += aliasesOf(s.id)
            val k = normSongKey(s.title, s.artist)
            if (k != "|") lovedKeys += k
        }
        val totalById = HashMap<String, Int>()
        val totalByKey = HashMap<String, Int>()
        val recentById = HashMap<String, Int>()
        val recentByKey = HashMap<String, Int>()
        val recentCutoff = nowMs() - 30L * 86_400_000L
        for (o in Heard.all()) {
            val rawId = o.optString("id")
            val yid = if (rawId.startsWith("y")) rawId.drop(1) else rawId
            val at = o.optLong("at")
            val title = o.optString("title")
            val artist = o.optString("artist")
            val k = if (title.isNotEmpty() && artist.isNotEmpty()) normSongKey(title, artist) else "|"
            if (yid.isNotEmpty()) {
                totalById[yid] = (totalById[yid] ?: 0) + 1
                if (at >= recentCutoff) recentById[yid] = (recentById[yid] ?: 0) + 1
            }
            if (k != "|") {
                totalByKey[k] = (totalByKey[k] ?: 0) + 1
                if (at >= recentCutoff) recentByKey[k] = (recentByKey[k] ?: 0) + 1
            }
        }
        for (h in lib?.history.orEmpty()) {
            if (h.id.isNotEmpty()) {
                totalById.getOrPut(h.id) { 1 }
                recentById.getOrPut(h.id) { 1 }
            }
            val k = normSongKey(h.title, h.artist)
            if (k != "|") {
                totalByKey.getOrPut(k) { 1 }
                recentByKey.getOrPut(k) { 1 }
            }
        }
        return FamiliarityIndex(lovedIds, lovedKeys, totalById, totalByKey, recentById, recentByKey)
    }

    private fun fetchChipTracks(chip: InnerTube.QueueChip, vid: String, max: Int): List<InnerTube.Track> = when {
        chip.continuation.isNotEmpty() -> api.queueWithChips("", max, vid, continuation = chip.continuation).tracks
        else -> {
            val pid = chip.playlistId.ifEmpty { "RDAMVM$vid" }
            api.queue(pid, max, vid, params = chip.params.ifEmpty { null })
        }
    }

    /**
     * Discovers fresh, unheard tracks in [seed]'s style neighborhood by walking YouTube similar artists (`artist.like`),
     * featured playlists (`artist.featured`), ListenBrainz session similarity, and Deezer artist radio, cached per lead artist.
     */
    private fun discoverSimilarArtistTracks(seed: Song, artistLead: String): ArtistGraphSnapshot {
        if (artistLead.isBlank()) return ArtistGraphSnapshot(emptyList(), emptyList(), emptyList(), "")
        val cacheKey = Search.fold(cleanYtArtist(artistLead))
        guard.run { artistGraphCache[cacheKey] }?.let { return it }

        if (Similar.dir == null) Similar.dir = Here.dir

        val artistId = api.searchItems(artistLead, InnerTube.Kind.ARTIST, 3)
            .firstOrNull { Search.fold(it.title) == cacheKey || cacheKey in Search.fold(it.title) }?.id
            ?: api.artistByRecord(seed.title, artistLead)
        val artistPage = artistId?.let { runCatching { api.artist(it) }.getOrNull() }

        val collected = ArrayList<InnerTube.Track>()
        val simNames = ArrayList<String>()
        val seenArtistFold = HashSet<String>().apply { if (cacheKey.isNotEmpty()) add(cacheKey) }

        // 1) YouTube Music "Fans might also like"
        val ytSimilar = artistPage?.like.orEmpty()
            .filter { sim -> matchesScript(seed, Song(sim.id, sim.title, sim.title, "", "", null, 0, 0, 1, kind = "youtube")) }
            .take(4)
        for (sim in ytSimilar) {
            val fold = Search.fold(cleanYtArtist(sim.title))
            if (fold.isNotEmpty()) seenArtistFold += fold
            simNames += sim.title
            runCatching { api.artist(sim.id) }.getOrNull()?.let { sp ->
                collected += sp.top.take(8)
            }
        }

        // 2) ListenBrainz 20-year listener-session similar artists (adds kin YouTube missed)
        val lbSimilar = runCatching { Similar.listenBrainzArtists(artistLead, 6) }.getOrDefault(emptyList())
        var extraLb = 0
        for ((name, _) in lbSimilar) {
            val fold = Search.fold(cleanYtArtist(name))
            if (fold.isEmpty() || !seenArtistFold.add(fold)) continue
            if (!matchesScript(seed, Song(name, name, name, "", "", null, 0, 0, 1, kind = "youtube"))) continue
            simNames += name
            if (extraLb < 2) {
                val aid = api.searchItems(name, InnerTube.Kind.ARTIST, 2)
                    .firstOrNull { Search.fold(cleanYtArtist(it.title)) == fold || fold in Search.fold(cleanYtArtist(it.title)) }?.id
                if (aid != null) {
                    runCatching { api.artist(aid) }.getOrNull()?.let { sp ->
                        collected += sp.top.take(6)
                        extraLb++
                    }
                }
            }
        }

        // 3) Deezer artist radio (cross-platform style kin)
        val deezer = runCatching { Similar.deezerRadio(artistLead, 12) }.getOrDefault(emptyList())
        var resolvedDeezer = 0
        for (dt in deezer) {
            val afold = Search.fold(cleanYtArtist(dt.artist))
            if (afold.isNotEmpty() && afold !in seenArtistFold &&
                matchesScript(seed, Song(dt.artist, dt.title, dt.artist, "", "", null, 0, 0, 1, kind = "youtube"))
            ) {
                if (seenArtistFold.add(afold)) simNames += dt.artist
                if (resolvedDeezer < 3) {
                    val hits = api.searchSongs("${dt.artist} ${dt.title}", 3)
                    val hit = hits.firstOrNull {
                        !isCoverOrAiTrack(it) && !pianoOrBoxRemakeRe.containsMatchIn(it.title) && !(it.isUgc && it.albumId == null)
                    }
                    if (hit != null && matchesScript(seed, song(hit))) {
                        collected += hit
                        resolvedDeezer++
                    }
                }
            }
        }

        // 4) Playlists featuring the seed artist (curated vibe/genre mixes containing new artists)
        val featured = artistPage?.featured.orEmpty()
        for (pl in featured.take(2)) {
            val pid = pl.id.removePrefix("VL")
            if (pid.isNotEmpty()) {
                runCatching { api.tracks(pid, 16) }.getOrNull()?.let { collected += it }
            }
        }

        val snap = ArtistGraphSnapshot(
            similarNames = simNames.distinct(),
            tracks = collected.distinctBy { it.videoId },
            featuredPlaylists = featured,
            about = artistPage?.about.orEmpty(),
        )
        guard.run {
            if (artistGraphCache.size > 40) artistGraphCache.clear()
            artistGraphCache[cacheKey] = snap
        }
        return snap
    }

    private fun scriptLangTag(seed: Song): String {
        val sp = scriptOf("${seed.title} ${seed.artist}")
        return when {
            sp.kana -> "japanese"
            sp.hangul -> "korean"
            sp.han -> "chinese mandopop"
            sp.thai -> "thai"
            else -> ""
        }
    }

    private val STYLE_KEYWORDS = listOf(
        "k-pop", "kpop", "j-pop", "jpop", "city pop", "mandopop", "cantopop",
        "r&b", "soul", "neo-soul", "hip hop", "hip-hop", "rap", "trap",
        "indie", "alternative", "dream pop", "shoegaze", "bedroom pop", "lo-fi", "lofi",
        "synthpop", "synthwave", "electronic", "edm", "house", "techno", "dance",
        "rock", "punk", "metal", "folk", "acoustic", "jazz", "bossa nova", "ambient", "classical", "country", "latin",
    )

    private fun normalizeStyleTag(raw: String): String {
        val l = raw.lowercase().trim()
        return when {
            l.isEmpty() -> ""
            "k-pop" in l || "kpop" in l -> "k-pop"
            "j-pop" in l || "jpop" in l -> "j-pop"
            "mandopop" in l -> "mandopop"
            "cantopop" in l -> "cantopop"
            "r&b" in l || "rnb" in l || "soul" in l -> "r&b"
            "hip-hop" in l || "hip hop" in l || "rap" in l -> "hip hop"
            "singer/songwriter" in l || "folk" in l || "acoustic" in l -> "acoustic indie"
            "alternative" in l || "indie" in l -> "indie"
            "electronic" in l || "house" in l || "techno" in l -> "electronic"
            "dance" in l -> "dance pop"
            "rock" in l -> "rock"
            "jazz" in l -> "jazz"
            "pop" in l -> "pop"
            else -> l
        }
    }

    /**
     * Detects the seed's musical style/genre tags using cached iTunes genre metadata + YouTube artist bio &
     * featured playlist titles + script language tags.
     */
    private fun detectSeedStyle(seed: Song, artistLead: String, snap: ArtistGraphSnapshot): List<String> {
        val cacheKey = Search.fold(cleanYtArtist(artistLead)).ifEmpty { seed.id }
        guard.run { seedStyleCache[cacheKey] }?.let { return it }

        val tags = ArrayList<String>()
        val q = listOf(artistLead, cleanYtTitle(seed.title)).filter { it.isNotBlank() }.joinToString(" ")
        if (q.isNotBlank()) {
            runCatching {
                val r = http("https://itunes.apple.com/search?term=${urlEncode(q)}&entity=song&limit=3", connectMs = 3_000, readMs = 4_000)
                if (r.code == 200) {
                    val results = JSONObject(r.text).optJSONArray("results")
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val genre = results.optJSONObject(i)?.optString("primaryGenreName").orEmpty()
                            val norm = normalizeStyleTag(genre)
                            if (norm.isNotEmpty() && norm !in tags && norm != "music") tags += norm
                        }
                    }
                }
            }
        }
        val textBlob = (snap.about + " " + snap.featuredPlaylists.joinToString(" ") { it.title }).lowercase()
        for (kw in STYLE_KEYWORDS) {
            if (kw in textBlob) {
                val norm = normalizeStyleTag(kw)
                if (norm.isNotEmpty() && norm !in tags) tags += norm
            }
        }
        val lang = scriptLangTag(seed)
        if (lang.isNotEmpty() && lang !in tags) tags += lang

        val result = tags.distinct().take(3)
        guard.run {
            if (seedStyleCache.size > 60) seedStyleCache.clear()
            seedStyleCache[cacheKey] = result
        }
        return result
    }

    private val holidayOrSeasonalRe = Regex(
        """\b(?:christmas|xmas|x-mas|holiday|holidays|santa\s*claus|jingle\s*bells?|silent\s*night|white\s*christmas|winter\s*wonderland|deck\s*the\s*halls|sleigh\s*ride|mistletoe|feliz\s*navidad|noel|joyeux\s*noël|rudolph|frosty\s*the\s*snowman|let\s*it\s*snow|last\s*christmas|all\s*i\s*want\s*for\s*christmas|o\s*holy\s*night|hark!\s*the\s*herald|carol\s*of\s*the\s*bells|nutcracker|hanukkah|kwanzaa|yule|yuletide)\b|聖誕|耶誕|平安夜|クリスマス|크리스마스""",
        RegexOption.IGNORE_CASE,
    )

    private fun isHolidayOrSeasonal(title: String, artist: String = "", album: String = ""): Boolean =
        holidayOrSeasonalRe.containsMatchIn(title) ||
            (artist.isNotBlank() && holidayOrSeasonalRe.containsMatchIn(artist)) ||
            (album.isNotBlank() && holidayOrSeasonalRe.containsMatchIn(album))

    private fun playlistFitsMood(mood: UpMood, title: String, allowHoliday: Boolean = false): Boolean {
        val l = title.lowercase()
        if (!allowHoliday && isHolidayOrSeasonal(title)) return false
        val editConflict = listOf(
            "sped up", "speed up", "sped-up", "speed-up", "nightcore", "slowed", "reverb",
            "tiktok", "8d", "mashup", "karaoke", "remix", "a.i.", "ai cover", "ai翻唱",
            "變速", "加速", "倍速", "減速", "降速", "배속", "스피드업",
        )
        if (editConflict.any { it in l }) return false
        if (mood != UpMood.FOCUS && mood != UpMood.SLEEP) {
            val coverOrPianoConflict = listOf(
                "piano cover", "piano ver", "piano solo", "music box", "lullaby",
                "鋼琴版", "純鋼琴", "音樂盒", "八音盒", "翻唱", "伴奏",
            )
            if (coverOrPianoConflict.any { it in l }) return false
        }
        val calmConflict = listOf("party", "workout", "gym", "club", "rave", "edm", "hype", "pump", "running", "cardio", "hardstyle", "metal")
        val hypeConflict = listOf("sleep", "lullaby", "white noise", "brown noise", "rain sound", "asmr", "meditation", "study", "classical sleep", "ambient sleep", "piano", "instrumental")
        return when (mood) {
            UpMood.SLEEP -> calmConflict.none { it in l } && "rock" !in l
            UpMood.CHILL, UpMood.SAD, UpMood.FOCUS -> calmConflict.none { it in l }
            UpMood.EXCITED, UpMood.PARTY -> hypeConflict.none { it in l }
            UpMood.ALL -> true
        }
    }

    private fun isOfficialYtMusicPlaylist(pl: InnerTube.Item): Boolean {
        val sub = pl.subtitle.lowercase()
        return pl.id.startsWith("VLRDCLAK5uy_") || "youtube music" in sub
    }

    private val coverBracketRe = Regex(
        """[\[(【「][^)\]}】」]*\b(?:cover|covers|covered|a\.?i\.?\s*cover|a\.?i\.?\s*ver(?:sion)?|a\.?i\.?|karaoke|tribute|soundalike|utau|rvc|suno|udio)\b[^)\]}】」]*[\])】」]""",
        RegexOption.IGNORE_CASE,
    )
    private val cjkCoverBracketRe = Regex(
        """[\[(【「][^)\]}】」]*(?:翻唱|翻奏|重唱|彈唱|翻彈|歌ってみた|弾いてみた|カバー|カヴァー|커버|불러보았다|ai翻唱|ai版|ai生成|ai演唱|鋼琴版|純鋼琴|音樂盒|八音盒)[^)\]}】」]*[\])】」]""",
        RegexOption.IGNORE_CASE,
    )
    private val coverTitlePhraseRe = Regex(
        """\b(?:acoustic|piano|guitar|vocal|drum|bass|violin|cello|sax|saxophone|ukulele|flute|harp|rock|metal|punk|pop|jazz|lofi|lo-fi|chill|synth|english|eng|japanese|jp|korean|kr|chinese|mandarin|cantonese|spanish|french|female|male|girl|boy|band|duo|duet|full|short|live|studio|official|acapella|a\s*capella|fingerstyle|orchestral|instrumental|karaoke|tribute|reggae|country|edm|house|r&b|metalcore|punk\s*rock|8-?bit|chiptune|lullaby|music\s*box)\s+covers?\b|\bcover(?:ed)?\s+(?:by|ver\.?|version)\b|\b(?:originally\s+(?:performed|sung)\s+by|made\s+famous\s+by|in\s+the\s+style\s+of|karaoke\s+version|tribute\s+to)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val pianoOrBoxRemakeRe = Regex(
        """\b(?:piano\s*(?:ver\.?|version|cover|solo|arrangement|tribute|mix|edit|rendition|style|instrumental)|music\s*box\s*(?:ver\.?|version|cover)?|lullaby\s*(?:ver\.?|version|cover)|(?:8-?bit|chiptune|kalimba|orchestral|string\s+quartet|instrumental|karaoke|off\s*vocal)\s*(?:ver\.?|version|cover))\b|[\[(【「][^)\]}】」]*\b(?:piano|music\s*box|lullaby|instrumental|inst\.?|off\s*vocal|karaoke|8-?bit|chiptune)\b[^)\]}】」]*[\])】」]|鋼琴版|純鋼琴|鋼琴演奏|鋼琴翻彈|鋼琴改編|音樂盒|八音盒|水晶音樂|純音樂版|伴奏版|無人聲|消音版|ピアノ版|ピアノカバー|オルゴール|피아노\s*(?:버전|커버|연주)|오르골""",
        RegexOption.IGNORE_CASE,
    )
    private val coverSuffixRe = Regex(
        """(?:[-–|•/])\s*(?:[^-–|]{0,36}\b)?covers?\s*(?:by\b.*|ver\.?.*|version.*)?$""",
        RegexOption.IGNORE_CASE,
    )
    private val cjkCoverRe = Regex(
        """翻唱|翻奏|彈唱|翻彈|歌ってみた|弾いてみた|カバー|カヴァー|커버|노래방|불러보았다|原唱\s*[:：]|原曲\s*[:：]""",
        RegexOption.IGNORE_CASE,
    )
    private val aiTitlePhraseRe = Regex(
        """\b(?:a\.?i\.?\s+(?:cover|covers|version|ver\.?|remix|generated|music|song|songs|vocal|vocals|voice|voices|singer|duet|mashup|edit|band|artist|slop|track|era)|(?:generated|made|created|sung|performed)\s+(?:by|with)\s+a\.?i\.?|100%\s*a\.?i\.?|(?:suno|udio)\s*(?:a\.?i\.?|v[2345](?:\.\d)?)|so-vits(?:-svc)?|diff-svc|rvc\s+a\.?i\.?|a\.?i\.?\s+rvc|voice\s*clone|deepfake|vocaloid|utau|synthesizer\s*v|cevio)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val aiSuffixRe = Regex(
        """(?:[-–|•/])\s*a\.?i\.?(?:\s+(?:cover|ver\.?|version|remix|generated|翻唱|版))?\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val cjkAiRe = Regex(
        """(?<![a-z0-9])a\.?i\.?\s*[-–·]?\s*(?:翻唱|翻奏|版|生成|演唱|合唱|對唱|調教|音樂|歌手|創作|作曲|編曲|混音|カバー|カヴァー|커버)|(?:翻唱|版|生成|演唱|歌手|創作|カバー|커버)\s*a\.?i\.?(?![a-z0-9])|人工智慧|人工智能|虛擬歌手|虛擬歌姬|(?:^|[\s(\[【「])a\.?i\.?\s*[\u4e00-\u9fff]{2,5}(?=[\s)\]}】」\-–|]|$)|[\u4e00-\u9fff]{2,5}\s*a\.?i\.?(?=$|[\s)\]}】」\-–|])""",
        RegexOption.IGNORE_CASE,
    )
    private val coverArtistRe = Regex(
        """\b(?:tribute\s+band|cover\s+band|karaoke|soundalike|lullaby\s+versions|rockabye\s+baby|kidz\s+bop|vitamin\s+string\s+quartet|8-?bit\s+universe|piano\s+tribute|acoustic\s+tribute|piano\s+covers?|lullaby)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val aiArtistRe = Regex(
        """\b(?:a\.?i\.?\s+(?:covers?|music|songs?|radio|records|studio|beats|vocals?|voice|singer|band|slop|generated|project)|suno\s*a\.?i\.?|udio\s*a\.?i\.?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val coverAlbumRe = Regex(
        """\bcovers\b|\b(?:acoustic|piano|guitar|youtube|pop|rock|indie|anime|k-?pop|j-?pop|tiktok|ai|a\.i\.)\s+cover\b|\bcover\s+(?:sessions?|album|collection|vol\.?)\b|\b(?:tribute\s+to|karaoke|music\s*box|lullaby\s+versions)\b|翻唱|歌ってみた|カバー|カヴァー|커버|鋼琴版|音樂盒""",
        RegexOption.IGNORE_CASE,
    )

    fun isCoverOrAi(title: String, artist: String, album: String = ""): Boolean {
        val t = title.trim()
        val a = artist.trim()
        val al = album.trim()
        if (t.isNotEmpty()) {
            if (coverBracketRe.containsMatchIn(t) ||
                cjkCoverBracketRe.containsMatchIn(t) ||
                coverTitlePhraseRe.containsMatchIn(t) ||
                coverSuffixRe.containsMatchIn(t) ||
                cjkCoverRe.containsMatchIn(t) ||
                aiTitlePhraseRe.containsMatchIn(t) ||
                aiSuffixRe.containsMatchIn(t) ||
                cjkAiRe.containsMatchIn(t)
            ) return true
        }
        if (a.isNotEmpty()) {
            if (coverArtistRe.containsMatchIn(a) ||
                aiArtistRe.containsMatchIn(a) ||
                cjkCoverRe.containsMatchIn(a) ||
                cjkAiRe.containsMatchIn(a)
            ) return true
        }
        if (al.isNotEmpty()) {
            if (coverAlbumRe.containsMatchIn(al) ||
                aiTitlePhraseRe.containsMatchIn(al) ||
                cjkAiRe.containsMatchIn(al)
            ) return true
        }
        return false
    }

    fun isCoverOrAiSong(s: Song): Boolean = isCoverOrAi(s.title, s.artist, s.album)

    private fun isCoverOrAiTrack(t: InnerTube.Track): Boolean =
        isCoverOrAi(t.title, t.artists.joinToString(", "), t.album.orEmpty())

    private val speedEditRe = Regex(
        """\b(?:sped\s*up|speed\s*up|sped-up|speed-up|nightcore|slowed(?:\s*(?:\+|&|and)?\s*(?:reverb|down))?|8d(?:\s+audio)?|pitched\s*up|high\s*pitch|tiktok\s*(?:ver\.?|version)|1\.\d+x)\b|變速|加速版|倍速|減速版|降速|早送り|배속|스피드업""",
        RegexOption.IGNORE_CASE,
    )

    private fun isNoiseOrLoopTrack(mood: UpMood, title: String, seconds: Int, album: String = ""): Boolean {
        if (seconds > 660) return true
        val l = title.lowercase()
        val alwaysNoise = listOf("8d audio", "1 hour", "2 hours", "10 hours", "white noise", "brown noise", "pink noise", "karaoke", "ringtone", "asmr", "rain sounds")
        if (alwaysNoise.any { it in l }) return true
        if (speedEditRe.containsMatchIn(title) || (album.isNotBlank() && speedEditRe.containsMatchIn(album))) return true
        return false
    }

    private fun fetchMoodOfficialTracks(
        seed: Song,
        mood: UpMood,
        styleTags: List<String>,
        featuredPlaylists: List<InnerTube.Item>,
        allowHoliday: Boolean = false,
    ): List<InnerTube.Track> {
        val langTag = scriptLangTag(seed)
        val primaryStyle = styleTags.firstOrNull { it != langTag }.orEmpty()
        val cacheKey = "${mood.id}|$langTag|$primaryStyle|$allowHoliday"

        val collected = ArrayList<InnerTube.Track>()
        // 1) Official "Featured On" playlists on the seed artist's YouTube Music page matching the mood
        for (pl in featuredPlaylists) {
            val l = pl.title.lowercase()
            if (mood.keywords.any { kw -> kw in l } && playlistFitsMood(mood, pl.title, allowHoliday)) {
                val pid = pl.id.removePrefix("VL")
                if (pid.isNotEmpty()) {
                    runCatching { api.tracks(pid, 20) }.getOrNull()?.let { collected += it }
                }
            }
        }

        val cachedStyleTracks = guard.run { moodPlaylistTracksCache[cacheKey] }
        if (cachedStyleTracks != null) {
            return (collected + cachedStyleTracks).distinctBy { it.videoId }
        }

        val stylePlaylistTracks = ArrayList<InnerTube.Track>()
        // 2) Official YouTube Music curated playlists matching style + mood (strictly RDCLAK5uy_ / YouTube Music official, NEVER community spam playlists)
        if (primaryStyle.isNotEmpty() || langTag.isNotEmpty()) {
            val styledQuery = listOf(langTag, primaryStyle, mood.queryHint).filter { it.isNotEmpty() }.joinToString(" ")
            val playlists = runCatching { api.searchItems(styledQuery, InnerTube.Kind.PLAYLIST, 8) }.getOrDefault(emptyList())
                .filter { isOfficialYtMusicPlaylist(it) && playlistFitsMood(mood, it.title, allowHoliday) }
                .sortedByDescending { pl ->
                    val l = pl.title.lowercase()
                    mood.keywords.count { it in l } * 2 + if (primaryStyle.isNotEmpty() && primaryStyle in l) 1 else 0
                }
            for (pl in playlists.take(2)) {
                val pid = pl.id.removePrefix("VL")
                if (pid.isNotEmpty()) {
                    runCatching { api.tracks(pid, 22) }.getOrNull()?.let { stylePlaylistTracks += it }
                }
            }
        }

        // 3) YouTube Music's own official Moods & Genres catalog (FEmusic_moods_and_genres — editorial mixes only)
        if (stylePlaylistTracks.size < 20) {
            val catalog = guard.run { moodCatalogCache.toList() }.ifEmpty {
                runCatching { api.moods() }.getOrDefault(emptyList()).also { list ->
                    if (list.isNotEmpty()) guard.run { moodCatalogCache.clear(); moodCatalogCache.addAll(list) }
                }
            }
            val matchedCatalog = catalog.firstOrNull { m ->
                val l = m.title.lowercase()
                (allowHoliday || !isHolidayOrSeasonal(m.title)) && (mood.keywords.any { kw -> kw in l } || mood.id in l)
            }
            if (matchedCatalog != null) {
                val playlists = runCatching { api.mood(matchedCatalog.params) }.getOrDefault(emptyList())
                    .flatMap { it.items }
                    .filter { it.kind == InnerTube.Kind.PLAYLIST && isOfficialYtMusicPlaylist(it) && playlistFitsMood(mood, it.title, allowHoliday) }
                    .take(2)
                for (pl in playlists) {
                    val pid = pl.id.removePrefix("VL")
                    if (pid.isNotEmpty()) {
                        runCatching { api.tracks(pid, 20) }.getOrNull()?.let { stylePlaylistTracks += it }
                    }
                }
            }
        }

        val dedupedStyle = stylePlaylistTracks.distinctBy { it.videoId }
        if (dedupedStyle.isNotEmpty()) {
            guard.run {
                if (moodPlaylistTracksCache.size > 36) moodPlaylistTracksCache.clear()
                moodPlaylistTracksCache[cacheKey] = dedupedStyle
            }
        }
        return (collected + dedupedStyle).distinctBy { it.videoId }
    }

    private fun moodTitleScore(mood: UpMood, title: String, artist: String = "", seedIsRemix: Boolean = false): Int {
        val l = title.lowercase()
        val al = artist.lowercase()
        val calmWords = listOf(
            "acoustic", "piano", "lofi", "lo-fi", "ambient", "sleep", "slow", "ballad",
            "unplugged", "soft", "instrumental", "rain", "lullaby", "stripped", "night", "moon", "dream",
        )
        val hypeWords = listOf(
            "club", "dance", "party", "workout", "hype", "pump", "energy", "feel good",
            "bounce", "festival", "disco", "funk", "groove", "anthem",
        )
        val remixWords = listOf("remix", "mashup", "bootleg", "dj mix", "megamix")
        val sadWords = listOf("sad", "cry", "tears", "heartbreak", "lonely", "goodbye", "broken", "hurt", "miss you", "memories", "blue", "ballad")
        val edmArtists = listOf("alan walker", "david guetta", "tiesto", "tiësto", "calvin harris", "marshmello", "skrillex", "martin garrix", "diplo", "steve aoki", "zedd", "chainsmokers")
        val remixPenalty = if (!seedIsRemix && remixWords.any { it in l }) -220 else 0
        return remixPenalty + when (mood) {
            UpMood.SLEEP -> {
                val pos = if (calmWords.any { it in l }) 160 else 0
                val neg = (if (hypeWords.any { it in l }) -300 else 0) + (if (edmArtists.any { it in al }) -320 else 0)
                pos + neg
            }
            UpMood.CHILL -> {
                val pos = if (calmWords.any { it in l } || "chill" in l || "vibe" in l) 140 else 0
                val neg = if (hypeWords.any { it in l }) -200 else 0
                pos + neg
            }
            UpMood.SAD -> {
                val pos = if (sadWords.any { it in l } || "acoustic" in l || "piano" in l) 160 else 0
                val neg = (if (hypeWords.any { it in l }) -240 else 0) + (if (edmArtists.any { it in al }) -200 else 0)
                pos + neg
            }
            UpMood.FOCUS -> {
                val pos = if ("instrumental" in l || "piano" in l || "ambient" in l || "lo-fi" in l || "lofi" in l || "study" in l || "acoustic" in l) 200 else 0
                val neg = (if (hypeWords.any { it in l } || "live" in l || "karaoke" in l) -260 else 0) + (if (edmArtists.any { it in al }) -220 else 0)
                pos + neg
            }
            UpMood.EXCITED, UpMood.PARTY -> {
                val pos = if (hypeWords.any { it in l }) 90 else 0
                val neg = if (calmWords.any { it in l } || sadWords.any { it in l }) -260 else 0
                pos + neg
            }
            UpMood.ALL -> 0
        }
    }

    private fun moodVibeScore(mood: UpMood, track: InnerTube.Track, song: Song, seedIsRemix: Boolean = false): Int {
        var s = moodTitleScore(mood, track.title, song.artist, seedIsRemix)
        if (!track.isVideo && track.albumId != null && "live" !in track.title.lowercase()) s += 90
        val ends = Automix.endsOf(song.id)
        val bpm = ends?.head?.takeIf { it.sure >= Beat.SURE }?.bpm
            ?: ends?.tail?.takeIf { it.sure >= Beat.SURE }?.bpm
        if (bpm != null && bpm > 0.0) {
            s += when (mood) {
                UpMood.SLEEP -> when {
                    bpm > 118.0 -> -320
                    bpm in 40.0..98.0 -> 160
                    else -> 0
                }
                UpMood.CHILL -> when {
                    bpm > 128.0 -> -200
                    bpm in 55.0..108.0 -> 110
                    else -> 0
                }
                UpMood.SAD -> when {
                    bpm > 125.0 -> -180
                    bpm in 50.0..105.0 -> 100
                    else -> 0
                }
                UpMood.FOCUS -> if (bpm > 132.0) -160 else 0
                UpMood.EXCITED, UpMood.PARTY -> when {
                    bpm in 1.0..92.0 -> -240
                    bpm >= 112.0 -> 140
                    else -> 0
                }
                UpMood.ALL -> 0
            }
        }
        return s
    }

    /**
     * Fetches YouTube Music's related Up Next queue for [seed] filtered by [mood], anchored to [seed]'s style
     * neighborhood (`RDAMVM` + `Discover` + YouTube/ListenBrainz/Deezer similar artists + iTunes/YouTube genre
     * detection) for `ALL`, or style-matched mood chips/featured playlists/curated playlists/BPM-aware scoring
     * for specific moods, keeping same-script coherence and prioritizing fresh unheard tracks.
     */
    fun moodQueue(seed: Song, mood: UpMood, max: Int = 35): List<Song> {
        val vid = if (seed.kind == "youtube") seed.id
        else api.searchSongs("${seed.artist} ${seed.title}", 1).firstOrNull()?.videoId ?: return emptyList()

        val avoidCoverAi = SoundPrefs.avoidCoversAndAi.value
        val seedIsRemix = "remix" in seed.title.lowercase()
        val seedIsInstrumental = pianoOrBoxRemakeRe.containsMatchIn(seed.title) || "instrumental" in seed.title.lowercase()
        val seedIsHoliday = isHolidayOrSeasonal(seed.title, seed.artist, seed.album)
        val fam = buildFamiliarityIndex()
        val base = api.queueWithChips("RDAMVM$vid", max, vid)
        if (base.chips.isNotEmpty()) guard.run { moodChipCache[vid] = base.chips }
        val chips = guard.run { moodChipCache[vid] } ?: base.chips

        fun isTrackClean(t: InnerTube.Track, s: Song): Boolean {
            if (!seedIsHoliday && (isHolidayOrSeasonal(t.title, t.artists.joinToString(", "), t.album.orEmpty()) || isHolidayOrSeasonal(s.title, s.artist, s.album))) {
                return false
            }
            if (isNoiseOrLoopTrack(mood, t.title, t.seconds, t.album.orEmpty())) return false
            if (isNoiseOrLoopTrack(mood, s.title, t.seconds, s.album)) return false
            if (avoidCoverAi) {
                if (isCoverOrAiTrack(t) || isCoverOrAiSong(s)) return false
                if (t.isUgc && t.albumId == null) return false
                if (!seedIsInstrumental && (pianoOrBoxRemakeRe.containsMatchIn(t.title) || pianoOrBoxRemakeRe.containsMatchIn(s.title) || pianoOrBoxRemakeRe.containsMatchIn(s.album))) {
                    return false
                }
            }
            return true
        }

        val baseTracks = base.tracks
        val baseIds = baseTracks.mapTo(HashSet()) { it.videoId }
        val baseOrder = HashMap<String, Int>(baseTracks.size)
        baseTracks.forEachIndexed { idx, t -> if (t.videoId !in baseOrder) baseOrder[t.videoId] = idx }
        val relatedArtists = buildSet {
            addAll(artistTokens(seed.artist))
            baseTracks.forEach { t -> addAll(t.artists.flatMap(::artistTokens)) }
        }

        val discoverChip = if (mood == UpMood.ALL) chips.firstOrNull { chip ->
            val l = chip.label.lowercase()
            DISCOVER_KEYWORDS.any { kw -> kw in l }
        } else null
        val matchedChip = if (mood == UpMood.ALL) null else chips.firstOrNull { chip ->
            val l = chip.label.lowercase()
            mood.keywords.any { kw -> kw in l }
        }

        val discoverTracks = if (discoverChip != null) fetchChipTracks(discoverChip, vid, max) else emptyList()
        val discoverIds = discoverTracks.mapTo(HashSet()) { it.videoId }

        val moodChipTracks = ArrayList<InnerTube.Track>()
        if (matchedChip != null) moodChipTracks += fetchChipTracks(matchedChip, vid, max)
        val moodChipIds = HashSet<String>(moodChipTracks.map { it.videoId })
        val moodSourceIds = HashSet<String>(moodChipIds)

        val artistLead = seed.artist.split(',', '&', '、').firstOrNull().orEmpty().trim()
        val leadFold = Search.fold(cleanYtArtist(artistLead))

        val graphTracks = ArrayList<InnerTube.Track>()
        val graphIds = HashSet<String>()
        val similarArtistTokens = HashSet<String>()
        val similarArtistNames = ArrayList<String>()
        var artistSnap = ArtistGraphSnapshot(emptyList(), emptyList(), emptyList(), "")

        fun validTrackCount(list: List<InnerTube.Track>): Int = list.distinctBy { it.videoId }.count { t ->
            val s = song(t)
            s.id != seed.id && !Blocked.isBlocked(s) && matchesScript(seed, s) && isTrackClean(t, s)
        }

        if (mood == UpMood.ALL) {
            // Prioritize YouTube Music's own RDAMVM Up Next + Discover chip first; only query similar artists if Up Next is thin
            val upNextCount = validTrackCount(baseTracks + discoverTracks)
            if (upNextCount < 14 && artistLead.isNotEmpty()) {
                artistSnap = discoverSimilarArtistTracks(seed, artistLead)
                artistSnap.similarNames.forEach {
                    similarArtistNames += it
                    similarArtistTokens += artistTokens(it)
                }
                graphTracks += artistSnap.tracks
                artistSnap.tracks.forEach { graphIds += it.videoId }
            }
        }

        val styledBaseTracks = if (mood != UpMood.ALL) {
            baseTracks.filter { t ->
                val s = song(t)
                isTrackClean(t, s) && moodVibeScore(mood, t, s, seedIsRemix) >= 0
            }
        } else emptyList()

        val radioTracks = ArrayList<InnerTube.Track>()
        val radioIds = HashSet<String>()
        val officialMoodTracks = ArrayList<InnerTube.Track>()
        val officialMoodIds = HashSet<String>()

        if (mood != UpMood.ALL) {
            // Step 1 & 2: Stay inside YouTube Music's Up Next neighborhood first (Up Next mood chip + mood-matching RDAMVM tracks + secondary RDAMVM)
            val upNextMoodSeeds = (moodChipTracks + styledBaseTracks).asSequence()
                .filter { t ->
                    val s = song(t)
                    t.videoId != vid && !t.isUgc && matchesScript(seed, s) && isTrackClean(t, s) &&
                        moodVibeScore(mood, t, s, seedIsRemix) >= 0
                }
                .map { it.videoId }
                .distinct()
                .take(2)
                .toList()

            if (validTrackCount(moodChipTracks + styledBaseTracks) < 20) {
                for (rVid in upNextMoodSeeds) {
                    val sub = api.queueWithChips("RDAMVM$rVid", max, rVid)
                    val subChip = sub.chips.firstOrNull { c -> mood.keywords.any { kw -> kw in c.label.lowercase() } }
                    if (subChip != null) {
                        val subChipTracks = fetchChipTracks(subChip, rVid, max)
                        moodChipTracks += subChipTracks
                        subChipTracks.forEach { moodChipIds += it.videoId; moodSourceIds += it.videoId }
                    } else {
                        radioTracks += sub.tracks
                        sub.tracks.forEach { radioIds += it.videoId; moodSourceIds += it.videoId }
                    }
                }
            }

            // Step 3: Only fall back to similar-artist graph & official style playlists when YouTube Music Up Next didn't supply enough mood tracks
            val upNextMoodCount = validTrackCount(moodChipTracks + styledBaseTracks + radioTracks)
            if (upNextMoodCount < 14) {
                if (artistLead.isNotEmpty()) {
                    artistSnap = discoverSimilarArtistTracks(seed, artistLead)
                    artistSnap.similarNames.forEach {
                        similarArtistNames += it
                        similarArtistTokens += artistTokens(it)
                    }
                    graphTracks += artistSnap.tracks
                    artistSnap.tracks.forEach { graphIds += it.videoId }
                }
                val styleTags = detectSeedStyle(seed, artistLead, artistSnap)
                val fetchedOfficial = fetchMoodOfficialTracks(seed, mood, styleTags, artistSnap.featuredPlaylists, allowHoliday = seedIsHoliday)
                officialMoodTracks += fetchedOfficial
                fetchedOfficial.forEach { officialMoodIds += it.videoId; moodSourceIds += it.videoId }
            }
        }

        val combined = when (mood) {
            UpMood.ALL -> (baseTracks + discoverTracks + graphTracks).distinctBy { it.videoId }
            else -> {
                val styledGraphTracks = graphTracks.filter { t ->
                    val s = song(t)
                    isTrackClean(t, s) && moodVibeScore(mood, t, s, seedIsRemix) >= 0
                }
                val moodPool = (moodChipTracks + styledBaseTracks + radioTracks + styledGraphTracks + officialMoodTracks).distinctBy { it.videoId }
                if (validTrackCount(moodPool) >= 10) moodPool
                else (moodPool + baseTracks + graphTracks).distinctBy { it.videoId }
            }
        }

        val seedEnds = Automix.endsOf(seed.id)
        val seedBpm = seedEnds?.head?.takeIf { it.sure >= Beat.SURE }?.bpm
            ?: seedEnds?.tail?.takeIf { it.sure >= Beat.SURE }?.bpm

        val seenKeys = HashSet<String>()
        val ranked = combined
            .asSequence()
            .map { t -> t to cachedAlbum(song(t), allowLiveToStudio = true) }
            .filter { (t, s) ->
                s.id != seed.id &&
                    !Blocked.isBlocked(s) &&
                    matchesScript(seed, s) &&
                    !Similar.namesake(s.title, s.artist, seed.title, seed.artist) &&
                    isTrackClean(t, s)
            }
            .distinctBy { (_, s) -> s.id }
            .filter { (_, s) ->
                val dedup = normSongKey(s.title, s.artist)
                dedup == "|" || seenKeys.add(dedup)
            }
            .sortedWith(
                compareByDescending<Pair<InnerTube.Track, Song>> { (t, s) ->
                    val loved = fam.isLoved(s)
                    val totalPlays = fam.totalPlays(s)
                    val recentPlays = fam.recentPlays(s)
                    val fatigued = recentPlays >= 2 || totalPlays >= 4

                    // Dominant freshness tier (soft-demote: fresh new tracks always rank first,
                    // loved or overplayed songs are heavily demoted to the bottom as fallback only)
                    var score = when {
                        !loved && totalPlays == 0 -> 600
                        !loved && recentPlays == 0 && totalPlays <= 2 -> 380
                        !loved && !fatigued -> 140
                        loved && !fatigued -> -400
                        !loved && fatigued -> -720
                        else -> -950
                    }

                    val ta = t.artists.flatMap(::artistTokens)
                    val isSeedArtist = leadFold.isNotEmpty() && leadFold in ta
                    val upNextBonus = baseOrder[t.videoId]?.let { (40 - it).coerceAtLeast(0) * 4 } ?: 0
                    if (mood == UpMood.ALL) {
                        // Prioritize YouTube Music's Up Next (RDAMVM) first, then Discover chip, then similar-artist fallback
                        when {
                            t.videoId in baseIds -> score += 420 + upNextBonus
                            t.videoId in discoverIds -> score += 300
                            t.videoId in graphIds -> score += 160
                        }
                        if (ta.any { it in similarArtistTokens }) score += 60
                        if (ta.any { it in relatedArtists }) score += 50
                        if (seedBpm != null && seedBpm > 0.0) {
                            val candBpm = Automix.endsOf(s.id)?.head?.takeIf { it.sure >= Beat.SURE }?.bpm
                            if (candBpm != null && candBpm > 0.0) {
                                val ratio = if (candBpm > seedBpm) candBpm / seedBpm else seedBpm / candBpm
                                if (ratio <= 1.08 || kotlin.math.abs(ratio - 2.0) <= 0.10) score += 35
                            }
                        }
                    } else {
                        // Prioritize YouTube Music's Up Next mood chip -> mood-compatible RDAMVM Up Next -> secondary RDAMVM -> fallback playlists
                        val vibe = moodVibeScore(mood, t, s, seedIsRemix)
                        when {
                            t.videoId in moodChipIds -> score += 920
                            t.videoId in baseIds && vibe >= 0 -> score += 760 + upNextBonus
                            t.videoId in radioIds -> score += 620
                            t.videoId in graphIds -> score += 340
                            t.videoId in officialMoodIds -> score += 160
                            t.videoId in moodSourceIds -> score += 260
                            else -> score -= 400
                        }
                        if (isSeedArtist && t.videoId in baseIds) score -= 120
                        if (ta.any { it in similarArtistTokens }) score += 55
                        if (ta.any { it in relatedArtists }) score += 45
                        score += vibe
                    }
                    if (seedEnds != null) {
                        val candEnds = Automix.endsOf(s.id)
                        if (candEnds != null) {
                            score += (Automix.sequenceScore(seed, seedEnds, s, candEnds) * 28).toInt().coerceIn(-30, 50)
                        }
                    }
                    if (t.isUgc) score -= 350
                    else if (t.isVideo && t.albumId == null && t.videoId !in moodChipIds) score -= 240
                    if (isSeedArtist) score -= 45 // nudge new similar-style artists ahead of repeating the same artist
                    if (t.isExplicit) score += 30
                    if (isCleanTitle(s.title) || isCleanTitle(t.title)) score -= 220
                    score
                },
            )
            .map { it.second }
            .toList()

        // Diversity pass: max 2 tracks per lead artist in the primary wave, remainder appended in order
        val perArtist = HashMap<String, Int>()
        val primary = ArrayList<Song>(ranked.size)
        val overflow = ArrayList<Song>()
        for (s in ranked) {
            val ak = Search.fold(cleanYtArtist(s.artist.substringBefore(","))).ifEmpty { s.id }
            val count = perArtist[ak] ?: 0
            if (count < 2) {
                perArtist[ak] = count + 1
                primary += s
            } else {
                overflow += s
            }
        }
        return (primary + overflow).take(max)
    }

    fun song(t: InnerTube.Track, record: String? = null, coverFallback: String? = null): Song {
        val cover = t.art ?: coverFallback
        guard.run {
            if (t.isVideo || isVideoThumbUrl(cover)) videoThumbIds += t.videoId
            if (t.isExplicit) explicitIds += t.videoId
            t.rawVideoId?.let { raw -> recordAliasLocked(t.videoId, raw) }
        }
        return Song(t.videoId, t.title, t.artists.joinToString(", "), t.album ?: record.orEmpty(),
            t.albumId.orEmpty(), cover, t.seconds * 1000L, 0, 1, kind = "youtube")
    }

    fun record(i: InnerTube.Item): Album = Album(i.id, i.title, i.subtitle.split(" • ").getOrNull(1) ?: i.subtitle, i.art,
        i.subtitle.split(" • ").lastOrNull()?.toIntOrNull() ?: 0, youtube = true)

    /** The first song's slow parts made as the app opens (blocking). */
    fun warm() { runCatching { streams.warm() } }

    /** A cached stream link if already found and still fresh (never blocks). */
    fun cachedStream(id: String): String? =
        guard.run { found[id]?.takeIf { nowMs() - it.second < 4 * 3_600_000L }?.first }

    /** Forget a cached stream link (e.g. when AVPlayer fails on an expired/broken URL). */
    fun invalidateStream(id: String, rejected: Boolean = false) {
        guard.run { found.remove(id) }
        if (rejected) streams.markStreamRejected(id)
    }

    /** Remaining rate-limit / bot-check cooldown in ms (0 when healthy). */
    fun backoffRemainingMs(): Long = streams.backoffRemainingMs()

    /** A song's stream link (blocking), kept a few hours (YouTube's links last six), deduplicated per song id. */
    fun stream(id: String, preferAnonymous: Boolean = SoundPrefs.stealthStreams.value): String? {
        cachedStream(id)?.let { return it }
        val perId = guard.run { streamLocks.getOrPut(id) { Guard() } }
        return perId.run {
            cachedStream(id)?.let { return@run it }
            val s = streams.stream(id, preferAnonymous = preferAnonymous) ?: return@run null
            guard.run {
                found[id] = s.url to nowMs()
                rates[id] = s.kbps
                if (s.durationMs > 0L) streamDurations[id] = s.durationMs
            }
            s.url
        }
    }

    private val rates = HashMap<String, Int>()
    private val streamDurations = HashMap<String, Long>()
    /** What's heard of a song found (the player's, between its times): "aac 256" on Premium. */
    fun quality(id: String): String? = guard.run { rates[id] }?.let { "aac $it" }
    /** Ground-truth stream duration from YouTube's player metadata (`approxDurationMs`), immune to AVAsset 2x estimates. */
    fun streamDuration(id: String): Long? = guard.run { streamDurations[id] }

    /** A record's songs, in order; a playlist's; a mix's first page (a mix never ends). */
    fun songs(a: Album): List<Song> {
        val raw = when {
            a.id.startsWith("MPREb") -> api.album(a.id).second.map { t ->
                song(t, a.title, a.cover).let { s ->
                    s.copy(
                        artist = s.artist.ifBlank { a.artist },
                        album = s.album.ifBlank { a.title },
                        albumId = s.albumId.ifBlank { a.id },
                    )
                }
            }
            a.id.removePrefix("VL").startsWith("RD") -> api.queue(a.id.removePrefix("VL"), 50).map { cachedAlbum(song(it)) }
            else -> api.tracks(if (a.id.startsWith("VL")) a.id else "VL" + a.id, 500).map { cachedAlbum(song(it)) }
        }.mapIndexed { i, s -> s.copy(track = i + 1) }
        if (!a.id.startsWith("MPREb")) upgradeSongs(raw)
        return raw
    }

    /** A critic's pick found on YouTube Music: its record of that name by that artist (a song's, for a song), or null. */
    fun find(title: String, artist: String, record: Boolean): Album? {
        val t = Search.fold(title.substringBefore(" (").substringBefore(" [")); val a = Search.fold(artist)
        fun by(s: String) = Search.fold(s).let { it == a || it.contains(a) || a.contains(it) }
        return if (record) api.searchItems("$artist $title", InnerTube.Kind.RECORD, 8).firstOrNull { i ->
            Search.fold(i.title.substringBefore(" (")) == t && by(i.subtitle)
        }?.let(::record)
        else api.searchSongs("$artist $title", 8).firstOrNull { s -> Search.fold(s.title.substringBefore(" (")) == t && s.artists.any(::by) }
            ?.let { s -> s.albumId?.let { Album(it, s.album.orEmpty(), s.artists.joinToString(", "), s.art, 0, youtube = true) } }
    }

    data class MvCandidate(
        val videoId: String,
        val title: String,
        val artist: String,
        val cover: String?,
        val durationMs: Long,
        val official: Boolean,
        val kindLabel: String,
    )

    private val foundVideos = HashMap<String, Pair<TubeStream.VideoStream, Long>>()
    private val mvSearchCache = HashMap<String, List<MvCandidate>>()
    private val mvJunkRe = Regex(
        """\b(?:reaction|reacts|cover\s+by|piano\s+cover|guitar\s+cover|drum\s+cover|vocal\s+cover|karaoke|off\s+vocal|instrumental|slowed|sped\s+up|nightcore|8d\s+audio|1\s+hour|teaser|trailer|making\s+of|behind\s+the\s+scenes|fancam|unboxing|dance\s+practice)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val mvOfficialWordRe = Regex(
        """\b(?:official\s*(?:music\s*)?video|official\s*m/v|m/v|mv)\b|官方\s*mv|官方版""",
        RegexOption.IGNORE_CASE,
    )
    private val mvLyricWordRe = Regex("""\b(?:lyric\s*video|lyrics?)\b|歌詞版|動態歌詞""", RegexOption.IGNORE_CASE)
    private val mvVisualizerRe = Regex("""\bvisualizer\b|視覺""", RegexOption.IGNORE_CASE)
    private val mvAudioWordRe = Regex("""\b(?:official\s*audio|audio\s*only|topic)\b|純享|音頻""", RegexOption.IGNORE_CASE)

    /** Finds ranked official music video candidates for [song] (works for both YouTube and server songs). */
    fun findMusicVideos(song: Song, max: Int = 6): List<MvCandidate> {
        val cacheKey = "${song.id}|${song.title}|${song.artist}"
        guard.run { mvSearchCache[cacheKey] }?.let { return it }

        val cleanTitle = cleanYtTitle(song.title).ifEmpty { song.title }.trim()
        val baseTitle = baseTrackTitle(song.title).ifEmpty { cleanTitle }
        val leadArtist = cleanYtArtist(song.artist.substringBefore(',')).ifEmpty { song.artist }.trim()
        val primaryQuery = listOf(cleanTitle, leadArtist).filter { it.isNotBlank() }.joinToString(" ")
        if (primaryQuery.isBlank()) return emptyList()

        val rawPrimary = runCatching { api.searchVideos(primaryQuery, 15) }.getOrDefault(emptyList())
        val hasStrongOmv = rawPrimary.any { it.musicVideoType == "MUSIC_VIDEO_TYPE_OMV" }
        val rawSecondary = if (!hasStrongOmv) {
            val q2 = listOf(baseTitle, leadArtist, "official music video").filter { it.isNotBlank() }.joinToString(" ")
            runCatching { api.searchVideos(q2, 10) }.getOrDefault(emptyList())
        } else emptyList()

        val aliases = if (song.kind == "youtube") aliasesOf(song.id) else emptySet()
        val aliasVideoIds = guard.run {
            aliases.filter { it in videoThumbIds }
        }.toSet()

        val songLower = song.title.lowercase()
        val songIsLive = isLiveVersion(song)
        val songTitles = trackTitleOptions(song.title)
        val songArtists = artistTokens(song.artist)
        val baseFold = Search.fold(baseTitle)

        val candidates = (rawPrimary + rawSecondary)
            .distinctBy { it.videoId }
            .filter { t ->
                val tl = t.title.lowercase()
                val junkHit = mvJunkRe.find(tl)?.value
                if (junkHit != null && junkHit !in songLower) return@filter false
                if (t.seconds in 1..44 && song.duration > 60_000L) return@filter false
                if (t.videoId in aliasVideoIds) return@filter true
                val candTitles = trackTitleOptions(t.title)
                val candFold = Search.fold(cleanYtTitle(t.title).ifEmpty { t.title })
                val titleOk = (songTitles.isNotEmpty() && candTitles.any { it in songTitles }) ||
                    (baseFold.length >= 2 && candFold.contains(baseFold)) ||
                    (candFold.length >= 2 && baseFold.contains(candFold))
                titleOk
            }
            .map { t ->
                val tl = t.title.lowercase()
                val al = t.artists.joinToString(", ").lowercase()
                val isOmv = t.musicVideoType == "MUSIC_VIDEO_TYPE_OMV"
                val isAlias = t.videoId in aliasVideoIds
                val isLyric = mvLyricWordRe.containsMatchIn(tl)
                val isVis = mvVisualizerRe.containsMatchIn(tl)
                val isAudio = mvAudioWordRe.containsMatchIn(tl) || mvAudioWordRe.containsMatchIn(al)
                val isLive = isLiveTitle(t.title)
                val hasOfficialWord = mvOfficialWordRe.containsMatchIn(tl) || "vevo" in al

                var score = 0
                if (isAlias) score += 280
                if (isOmv) score += 520
                if (!t.isUgc) score += 140 else score -= 240
                if (hasOfficialWord) score += 180
                if (isLyric) score -= 85
                if (isVis) score -= 65
                if (isAudio) score -= 220
                if (isLive && !songIsLive) score -= 110

                val candArtists = t.artists.flatMap(::artistTokens)
                val candTitleFold = Search.fold(t.title)
                val artistMatch = songArtists.isNotEmpty() && (
                    songArtists.any { a -> candArtists.any { b -> a == b || a in b || b in a } } ||
                        songArtists.any { a -> a.length >= 2 && a in candTitleFold }
                    )
                if (artistMatch) score += 150 else if (songArtists.isNotEmpty()) score -= 120

                if (song.duration > 0L && t.seconds > 0) {
                    val diff = kotlin.math.abs(t.seconds * 1000L - song.duration)
                    if (diff <= 45_000L) score += 60
                    else if (t.seconds * 1000L > maxOf(song.duration * 2, song.duration + 180_000L)) score -= 200
                }

                val official = (isOmv || hasOfficialWord || isAlias) && !t.isUgc && !isLyric && !isAudio && (!isLive || songIsLive)
                val kindLabel = when {
                    official && !isVis -> "OFFICIAL MV"
                    isLive -> "LIVE"
                    isLyric -> "LYRIC VIDEO"
                    isVis -> "VISUALIZER"
                    else -> "VIDEO"
                }
                score to MvCandidate(
                    videoId = t.videoId,
                    title = t.title,
                    artist = t.artists.joinToString(", ").ifBlank { song.artist },
                    cover = t.art ?: song.cover,
                    durationMs = t.seconds * 1000L,
                    official = official,
                    kindLabel = kindLabel,
                )
            }
            .sortedByDescending { it.first }
            .map { it.second }
            .toMutableList()

        // Ensure linked MPTC->rawVideoId alias is always available even if search didn't surface it
        for (aid in aliasVideoIds) {
            if (candidates.none { it.videoId == aid }) {
                candidates.add(
                    0,
                    MvCandidate(
                        videoId = aid,
                        title = song.title,
                        artist = song.artist,
                        cover = song.cover,
                        durationMs = song.duration,
                        official = true,
                        kindLabel = "OFFICIAL MV",
                    ),
                )
            }
        }

        val final = candidates.distinctBy { it.videoId }.take(max)
        if (final.isNotEmpty()) guard.run {
            if (mvSearchCache.size > 128) mvSearchCache.clear()
            mvSearchCache[cacheKey] = final
        }
        return final
    }

    /** Resolves and caches a playable music video stream (HLS preferred, muxed MP4 fallback). */
    fun videoStream(videoId: String, preferAnonymous: Boolean = SoundPrefs.stealthStreams.value): TubeStream.VideoStream? {
        guard.run {
            foundVideos[videoId]?.takeIf { nowMs() - it.second < 4 * 3_600_000L }?.first
        }?.let { return it }
        val perId = guard.run { streamLocks.getOrPut("vid:$videoId") { Guard() } }
        return perId.run {
            guard.run {
                foundVideos[videoId]?.takeIf { nowMs() - it.second < 4 * 3_600_000L }?.first
            }?.let { return@run it }
            val vs = streams.videoStream(videoId, preferAnonymous = preferAnonymous) ?: return@run null
            guard.run {
                if (foundVideos.size > 64) foundVideos.clear()
                foundVideos[videoId] = vs to nowMs()
            }
            vs
        }
    }

    fun invalidateVideoStream(videoId: String) {
        guard.run { foundVideos.remove(videoId) }
    }
}
