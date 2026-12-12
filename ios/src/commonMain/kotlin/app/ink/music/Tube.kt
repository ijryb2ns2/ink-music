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
    private val aliasFile get() = File(Here.dir, "tube-aliases.json")
    private var albumMapLoaded = false
    private val albumMap = HashMap<String, Song>()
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
        val o = runCatching { JSONObject(albumMapFile.readText()) }.getOrNull() ?: return
        o.keys().forEach { k ->
            val v = o.optJSONObject(k) ?: return@forEach
            val id = v.optString("id").ifEmpty { return@forEach }
            albumMap[k] = Song(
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

    private fun saveAlbumMapLocked() {
        val o = JSONObject()
        albumMap.entries.toList().takeLast(600).forEach { (k, s) ->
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
        Keep.write(albumMapFile, o.toString())
    }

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

    /** Synchronous cached album-version lookup (never blocks). */
    fun cachedAlbum(s: Song): Song {
        if (s.kind != "youtube" || !SoundPrefs.preferAlbumVersion.value) return s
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

    /** True if this YouTube track looks like a music video / clean edit / non-album upload OR an unverified non-explicit track that may have an Explicit studio version. */
    fun needsAudioUpgrade(s: Song): Boolean {
        if (s.kind != "youtube" || !SoundPrefs.preferAlbumVersion.value) return false
        val cached = guard.run { loadAlbumMapLocked(); albumMap[s.id]?.takeIf { isCompatibleUpgrade(s, it) } }
        if (cached != null && isOfficialSquare(cached) && (cached.id in explicitIds || cached.id in explicitChecked)) return false
        val isCleanAlbumOrUnchecked = s.id !in explicitIds && s.id !in explicitChecked
        if (s.albumId.startsWith("MPREb") && !hasVideoMarkers(s.title) && !isCleanTitle(s.title) && !isCleanAlbumOrUnchecked) return false
        if (guard.run { s.id in albumTried && s.id in explicitChecked }) return false
        return isVideoThumbUrl(s.cover) || hasVideoMarkers(s.title) || isCleanTitle(s.title) || guard.run { s.id in videoThumbIds } || isCleanAlbumOrUnchecked
    }

    /** Fast audio-only upgrade (YouTube album/song lookup only, skipping Apple Music / CoverArtArchive art searches). */
    fun preferAlbumAudio(s: Song): Song {
        if (!needsAudioUpgrade(s)) return cachedAlbum(s)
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
        if (candidate == null || !candidate.isExplicit) {
            val q = if (primaryArtist.isNotEmpty()) "$primaryArtist $rawCleanTitle".trim() else rawCleanTitle
            if (q.length >= 3) {
                val hits = runCatching { api.searchSongs(q, 8) }.getOrDefault(emptyList())
                    .sortedWith(compareByDescending<InnerTube.Track> { it.isExplicit }.thenBy { isCleanTitle(it.title) })
                val explicitHit = hits.firstOrNull { t -> t.isExplicit && !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) }
                if (explicitHit != null) {
                    candidate = explicitHit
                } else if (!alreadyOfficialSquare && candidate == null) {
                    candidate = hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) && t.albumId != null }
                        ?: hits.firstOrNull { t -> !t.isVideo && !isCleanTitle(t.title) && sameTrack(t) && sameArtist(t) && sameDuration(t) && !isVideoThumbUrl(t.art) }
                }
            }
        }
        guard.run { explicitChecked += s.id }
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
    fun preferAlbum(s: Song): Song {
        if (s.kind != "youtube" || !SoundPrefs.preferAlbumVersion.value) return s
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

    /** Upgrade a list of YouTube songs in the background (capped so it never floods playback/stream fetches). */
    fun upgradeSongs(songs: List<Song>) {
        if (!SoundPrefs.preferAlbumVersion.value) return
        val todo = songs.filter { it.kind == "youtube" && !isOfficialSquare(it) }
            .distinctBy { it.id }
            .take(12)
        if (todo.isEmpty()) return
        Here.work.launch {
            todo.forEach { preferAlbum(it) }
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
    private val artistGraphCache = HashMap<String, Pair<List<String>, List<InnerTube.Track>>>()
    private val moodCatalogCache = ArrayList<InnerTube.Mood>()
    private val moodPlaylistTracksCache = HashMap<String, List<InnerTube.Track>>()
    private val DISCOVER_KEYWORDS = listOf("discover", "explore", "new", "fresh", "探索", "發現", "新歌", "新發現")

    enum class UpMood(val id: String, val label: String, val keywords: List<String>, val queryHint: String) {
        ALL("all", "all", listOf("all", "similar", "familiar", "全部", "所有"), ""),
        SLEEP("sleep", "sleep", listOf("sleep", "calm", "mellow", "acoustic", "舒眠", "睡眠", "平靜"), "sleep calm acoustic"),
        CHILL("chill", "chill", listOf("chill", "relax", "downbeat", "lofi", "放鬆", "慵懶", "輕鬆"), "chill relax"),
        EXCITED("excited", "excited", listOf("energize", "workout", "upbeat", "hype", "pump", "興奮", "活力", "運動", "熱血"), "energize upbeat"),
        SAD("sad", "sad", listOf("sad", "melancholy", "heartbreak", "blue", "難過", "傷感", "抒情", "悲傷"), "sad ballad"),
        FOCUS("focus", "focus", listOf("focus", "study", "deep", "instrumental", "專注", "集中"), "focus instrumental"),
        PARTY("party", "party", listOf("party", "dance", "feel good", "happy", "club", "派對", "舞曲", "開心"), "party dance feel good"),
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
     * Discovers fresh, unheard tracks in [seed]'s style neighborhood by walking similar artists (`artist.like`)
     * and featured playlists (`artist.featured`) on YouTube Music, cached per lead artist for fast mood switching.
     */
    private fun discoverSimilarArtistTracks(seed: Song, artistLead: String): Pair<Set<String>, List<InnerTube.Track>> {
        if (artistLead.isBlank()) return emptySet<String>() to emptyList()
        val cacheKey = Search.fold(cleanYtArtist(artistLead))
        guard.run { artistGraphCache[cacheKey] }?.let { (names, tracks) ->
            return names.toHashSet() to tracks
        }
        val artistId = api.searchItems(artistLead, InnerTube.Kind.ARTIST, 3)
            .firstOrNull { Search.fold(it.title) == cacheKey || cacheKey in Search.fold(it.title) }?.id
            ?: api.artistByRecord(seed.title, artistLead)
            ?: return emptySet<String>() to emptyList()

        val artistPage = runCatching { api.artist(artistId) }.getOrNull() ?: return emptySet<String>() to emptyList()
        val collected = ArrayList<InnerTube.Track>()
        val simNames = ArrayList<String>()

        // 1) Similar artists ("Fans might also like"): top tracks from up to 4 script-matching artists
        val similarArtists = artistPage.like
            .filter { sim -> matchesScript(seed, Song(sim.id, sim.title, sim.title, "", "", null, 0, 0, 1, kind = "youtube")) }
            .take(4)
        for (sim in similarArtists) {
            simNames += sim.title
            runCatching { api.artist(sim.id) }.getOrNull()?.let { sp ->
                collected += sp.top.take(8)
            }
        }

        // 2) Playlists featuring the seed artist (curated vibe/genre mixes containing new artists)
        for (pl in artistPage.featured.take(2)) {
            val pid = pl.id.removePrefix("VL")
            if (pid.isNotEmpty()) {
                runCatching { api.tracks(pid, 16) }.getOrNull()?.let { collected += it }
            }
        }

        val deduped = collected.distinctBy { it.videoId }
        guard.run {
            if (artistGraphCache.size > 40) artistGraphCache.clear()
            artistGraphCache[cacheKey] = simNames to deduped
        }
        return simNames.toHashSet() to deduped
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

    private fun fetchMoodOfficialTracks(seed: Song, mood: UpMood): List<InnerTube.Track> {
        val langTag = scriptLangTag(seed)
        val cacheKey = "${mood.id}|$langTag"
        guard.run { moodPlaylistTracksCache[cacheKey] }?.let { return it }

        val collected = ArrayList<InnerTube.Track>()
        // 1) Try YouTube Music's official Moods & Genres catalog first (cached once)
        if (langTag.isEmpty()) {
            val catalog = guard.run { moodCatalogCache.toList() }.ifEmpty {
                runCatching { api.moods() }.getOrDefault(emptyList()).also { list ->
                    if (list.isNotEmpty()) guard.run { moodCatalogCache.clear(); moodCatalogCache.addAll(list) }
                }
            }
            val matchedCatalog = catalog.firstOrNull { m ->
                val l = m.title.lowercase()
                mood.keywords.any { kw -> kw in l } || mood.id in l
            }
            if (matchedCatalog != null) {
                val playlists = runCatching { api.mood(matchedCatalog.params) }.getOrDefault(emptyList())
                    .flatMap { it.items }
                    .filter { it.kind == InnerTube.Kind.PLAYLIST }
                    .take(2)
                for (pl in playlists) {
                    val pid = pl.id.removePrefix("VL")
                    if (pid.isNotEmpty()) {
                        runCatching { api.tracks(pid, 20) }.getOrNull()?.let { collected += it }
                    }
                }
            }
        }
        // 2) Also search mood-curated playlists (script/language-aware) so every mood has rich distinct tracks
        if (collected.size < 16) {
            val q = "$langTag ${mood.queryHint}".trim()
            val playlists = runCatching { api.searchItems(q, InnerTube.Kind.PLAYLIST, 3) }.getOrDefault(emptyList())
            for (pl in playlists.take(2)) {
                val pid = pl.id.removePrefix("VL")
                if (pid.isNotEmpty()) {
                    runCatching { api.tracks(pid, 18) }.getOrNull()?.let { collected += it }
                }
            }
        }
        val deduped = collected.distinctBy { it.videoId }
        if (deduped.isNotEmpty()) {
            guard.run {
                if (moodPlaylistTracksCache.size > 24) moodPlaylistTracksCache.clear()
                moodPlaylistTracksCache[cacheKey] = deduped
            }
        }
        return deduped
    }

    private fun moodTitleScore(mood: UpMood, title: String): Int {
        val l = title.lowercase()
        val calmWords = listOf("acoustic", "piano", "lofi", "lo-fi", "ambient", "sleep", "slow", "ballad", "unplugged", "soft", "instrumental", "rain")
        val hypeWords = listOf("remix", "club", "dance", "party", "workout", "hype", "sped up", "hyper", "bass", "dj")
        return when (mood) {
            UpMood.SLEEP, UpMood.CHILL, UpMood.SAD, UpMood.FOCUS -> {
                val pos = if (calmWords.any { it in l }) 90 else 0
                val neg = if (hypeWords.any { it in l }) -140 else 0
                pos + neg
            }
            UpMood.EXCITED, UpMood.PARTY -> {
                val pos = if (hypeWords.any { it in l }) 90 else 0
                val neg = if (calmWords.any { it in l }) -140 else 0
                pos + neg
            }
            UpMood.ALL -> 0
        }
    }

    /**
     * Fetches YouTube Music's related Up Next queue for [seed] filtered by [mood], anchored to [seed]'s style
     * neighborhood (`RDAMVM`) + YouTube `Discover` chip + similar-artist graph (for `ALL`), or mood-matched
     * chips/searches/official mood playlists (for specific moods), keeping same-script coherence and prioritizing
     * fresh, unheard tracks while soft-demoting liked & overplayed songs to the bottom.
     */
    fun moodQueue(seed: Song, mood: UpMood, max: Int = 35): List<Song> {
        val vid = if (seed.kind == "youtube") seed.id
        else api.searchSongs("${seed.artist} ${seed.title}", 1).firstOrNull()?.videoId ?: return emptyList()

        val fam = buildFamiliarityIndex()
        val base = api.queueWithChips("RDAMVM$vid", max, vid)
        if (base.chips.isNotEmpty()) guard.run { moodChipCache[vid] = base.chips }
        val chips = guard.run { moodChipCache[vid] } ?: base.chips

        val baseTracks = base.tracks
        val baseIds = baseTracks.mapTo(HashSet()) { it.videoId }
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

        val moodChipTracks = if (matchedChip != null) fetchChipTracks(matchedChip, vid, max) else emptyList()
        val moodChipIds = moodChipTracks.mapTo(HashSet()) { it.videoId }
        val moodSourceIds = HashSet<String>(moodChipIds)

        val artistLead = seed.artist.split(',', '&', '、').firstOrNull().orEmpty().trim()
        val leadFold = Search.fold(cleanYtArtist(artistLead))

        // Only count tracks that actually came from a mood-matched source when deciding whether to fetch more mood tracks
        val freshMoodChipCount = moodChipTracks.count { t ->
            val s = song(t)
            s.id != seed.id && !Blocked.isBlocked(s) && matchesScript(seed, s) && fam.isFresh(s)
        }

        val graphTracks = ArrayList<InnerTube.Track>()
        val graphIds = HashSet<String>()
        val similarArtistTokens = HashSet<String>()
        val similarArtistNames = ArrayList<String>()
        if (mood == UpMood.ALL) {
            val freshInitialCount = (discoverTracks + baseTracks).distinctBy { it.videoId }.count { t ->
                val s = song(t)
                s.id != seed.id && !Blocked.isBlocked(s) && matchesScript(seed, s) && fam.isFresh(s)
            }
            if (freshInitialCount < 18) {
                val (simNames, discovered) = discoverSimilarArtistTracks(seed, artistLead)
                simNames.forEach {
                    similarArtistNames += it
                    similarArtistTokens += artistTokens(it)
                }
                graphTracks += discovered
                discovered.forEach { graphIds += it.videoId }
            }
        }

        val extraMoodTracks = ArrayList<InnerTube.Track>()
        val curatedMoodIds = HashSet<String>()
        if (mood != UpMood.ALL && freshMoodChipCount < 16) {
            if (similarArtistNames.isEmpty() && artistLead.isNotEmpty()) {
                val (simNames, discovered) = discoverSimilarArtistTracks(seed, artistLead)
                simNames.forEach {
                    similarArtistNames += it
                    similarArtistTokens += artistTokens(it)
                }
                graphTracks += discovered
                discovered.forEach { graphIds += it.videoId }
            }
            val hits = if (artistLead.isNotEmpty()) api.searchSongs("$artistLead ${mood.queryHint}".trim(), 8) else emptyList()
            val simLead = similarArtistNames.firstOrNull { Search.fold(cleanYtArtist(it)) != leadFold }
            val simHits = if (!simLead.isNullOrEmpty()) api.searchSongs("$simLead ${mood.queryHint}".trim(), 8) else emptyList()
            val officialMoodTracks = fetchMoodOfficialTracks(seed, mood)
            val searchHits = (hits + simHits).distinctBy { it.videoId }
            val radioSeed = searchHits.firstOrNull { t ->
                val s = song(t)
                t.videoId != vid && t.videoId !in baseIds && matchesScript(seed, s) && fam.isFresh(s)
            }?.videoId ?: officialMoodTracks.firstOrNull { t ->
                val s = song(t)
                t.videoId != vid && matchesScript(seed, s) && fam.isFresh(s)
            }?.videoId
            val radioTracks = if (radioSeed != null) api.queue("RDAMVM$radioSeed", max, radioSeed) else emptyList()
            (officialMoodTracks + radioTracks).forEach { curatedMoodIds += it.videoId }
            extraMoodTracks += officialMoodTracks
            extraMoodTracks += radioTracks
            extraMoodTracks += searchHits
            extraMoodTracks.forEach { moodSourceIds += it.videoId }
        }

        val combined = when (mood) {
            UpMood.ALL -> (discoverTracks + graphTracks + baseTracks).distinctBy { it.videoId }
            else -> {
                val moodPool = (moodChipTracks + extraMoodTracks).distinctBy { it.videoId }
                val validMoodCount = moodPool.count { t ->
                    val s = song(t)
                    s.id != seed.id && !Blocked.isBlocked(s) && matchesScript(seed, s)
                }
                if (validMoodCount >= 18) moodPool
                else (moodPool + graphTracks + baseTracks.take(12)).distinctBy { it.videoId }
            }
        }

        val seenKeys = HashSet<String>()
        val ranked = combined
            .asSequence()
            .map { t -> t to cachedAlbum(song(t)) }
            .filter { (_, s) -> s.id != seed.id && !Blocked.isBlocked(s) && matchesScript(seed, s) }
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
                    if (mood == UpMood.ALL) {
                        if (t.videoId in discoverIds || t.videoId in graphIds) score += 110
                        if (ta.any { it in similarArtistTokens }) score += 95
                        if (ta.any { it in relatedArtists }) score += 75
                        if (t.videoId in baseIds) score += 25
                    } else {
                        // For specific moods, mood-matched tracks MUST outrank generic related tracks
                        when {
                            t.videoId in moodChipIds -> score += 760
                            t.videoId in curatedMoodIds -> score += 620
                            t.videoId in moodSourceIds -> score += 480
                            else -> score -= 400
                        }
                        if (isSeedArtist && t.videoId in baseIds) score -= 180
                        if (ta.any { it in similarArtistTokens }) score += 55
                        if (ta.any { it in relatedArtists }) score += 45
                        score += moodTitleScore(mood, t.title)
                    }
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

    /** A song's stream link (blocking), kept a few hours (YouTube's links last six), deduplicated per song id. */
    fun stream(id: String): String? {
        cachedStream(id)?.let { return it }
        val perId = guard.run { streamLocks.getOrPut(id) { Guard() } }
        return perId.run {
            cachedStream(id)?.let { return@run it }
            val s = streams.stream(id) ?: return@run null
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
}
