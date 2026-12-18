package app.ink.music

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlin.random.Random

/**
 * Songs kept on this iPhone / iPad (`Application Support/ink/offline/`), ready to play with no signal:
 * your server's (original raw or smaller MP3 320), YouTube Music's (best AAC stream + album upgrade + square cover),
 * and podcast episodes. Each song is downloaded atomically to `<key>.<ext>` alongside `<key>.json` metadata and
 * deduplicated square covers under `offline/covers/`.
 */
object Offline {
    private val dir get() = File(Here.dir, "offline")
    private val coversDir get() = File(dir, "covers")
    private val docsRoot get() = File(documentsFolder())
    private val downloadsDir get() = File(docsRoot, "Downloads")
    private val playlistsFile get() = File(dir, "playlists.json")
    private val EXTS = listOf("m4a", "mp3", "flac", "ogg", "wav", "aac")
    private val clenRe = Regex("""[?&]clen=(\d+)""")
    private val badPathChars = Regex("""[\\/:*?"<>|\u0000-\u001F]""")

    private val guard = Guard()
    private val gate = Semaphore(1)
    private var lastYoutubeDownloadAt = 0L
    private val jobs = HashMap<String, Job>()
    private val keptEntries = HashMap<String, Entry>()
    private val savedPlaylists = LinkedHashMap<String, KeptPlaylist>()

    private data class Entry(val song: Song, val file: File, val bytes: Long, val keptAt: Long)

    data class KeptAlbum(val album: Album, val songs: List<Song>)
    data class KeptPlaylist(val kind: String, val id: String, val name: String, val songIds: List<String>)

    private val _kept = MutableStateFlow<Set<String>>(emptySet())
    val kept: StateFlow<Set<String>> = _kept

    private val _keeping = MutableStateFlow<Set<String>>(emptySet())
    val keeping: StateFlow<Set<String>> = _keeping

    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed

    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    val songs: StateFlow<List<Song>> = _songs

    private val _playlists = MutableStateFlow<List<KeptPlaylist>>(emptyList())
    val playlists: StateFlow<List<KeptPlaylist>> = _playlists

    private val _bytes = MutableStateFlow(0L)
    val bytes: StateFlow<Long> = _bytes

    private val _small = MutableStateFlow(Store.get("offline.small") == "1")
    val small: StateFlow<Boolean> = _small

    fun setSmall(on: Boolean) {
        _small.value = on
        Store.set("offline.small", if (on) "1" else "0")
    }

    fun keepable(s: Song): Boolean =
        (s.kind == "server" && s.id.isNotBlank()) ||
            (s.kind == "youtube" && s.id.isNotBlank()) ||
            (s.kind == "episode" && !s.url.isNullOrBlank())

    private fun keyFor(id: String): String = sha1(id.encodeToByteArray()).hex().take(24)

    private fun coverFile(coverId: String): File = File(coversDir, "${keyFor(coverId)}.jpg")

    private fun cleanPathPart(raw: String): String =
        raw.replace(badPathChars, " ").replace(Regex("""\s+"""), " ").trim().trim('.').take(80)

    private fun targetBaseFile(s: Song, key: String): File {
        val artist = cleanPathPart(s.artist).ifBlank { "Unknown Artist" }
        val title = cleanPathPart(s.title).ifBlank { key }
        val base = if (s.album.isNotBlank() && s.kind != "episode") {
            val alb = cleanPathPart(s.album)
            val folderName = if (artist != "Unknown Artist") "$artist - $alb" else alb
            val prefix = if (s.track > 0) "${s.track.toString().padStart(2, '0')} - " else ""
            val folder = File(downloadsDir, folderName).also { it.mkdirs() }
            File(folder, "$prefix$title")
        } else {
            downloadsDir.mkdirs()
            File(downloadsDir, "$artist - $title")
        }
        val collides = EXTS.any { ext -> File("${base.getPath()}.$ext").exists() }
        return if (collides) File("${base.getPath()} (${key.take(4)})") else base
    }

    private fun relativeDocPath(file: File): String? {
        val root = docsRoot.getPath().trimEnd('/') + "/"
        val p = file.getPath()
        return if (p.startsWith(root)) p.removePrefix(root) else null
    }

    private fun resolveAudioFromJson(o: JSONObject, key: String): File? {
        val rel = o.optString("relPath", "")
        if (rel.isNotBlank()) {
            val f = File(docsRoot, rel)
            if (f.isFile() && f.length() > 4_096L) return f
            return null
        }
        return audioFileByKey(key)
    }

    private fun audioFileByKey(key: String): File? {
        for (ext in EXTS) {
            val f = File(dir, "$key.$ext")
            if (f.isFile() && f.length() > 4_096L) return f
        }
        return null
    }

    /** Resolves an audio file on disk for [id] (including YouTube album-upgrade aliases). */
    fun file(id: String): File? {
        if (id.isBlank()) return null
        val cached = guard.run {
            keptEntries[id]?.file?.takeIf { it.isFile() && it.length() > 4_096L }
                ?: Tube.aliasesOf(id).firstNotNullOfOrNull { alias ->
                    keptEntries[alias]?.file?.takeIf { it.isFile() && it.length() > 4_096L }
                }
        }
        if (cached != null) return cached
        audioFileByKey(keyFor(id))?.let { return it }
        for (alias in Tube.aliasesOf(id)) {
            if (alias == id) continue
            audioFileByKey(keyFor(alias))?.let { return it }
        }
        return null
    }

    fun file(s: Song): File? = file(s.id)

    fun filePath(id: String): String? = file(id)?.getPath()

    fun filePath(s: Song): String? = file(s)?.getPath()

    fun isKept(s: Song, keptSet: Set<String> = _kept.value): Boolean {
        if (s.id in keptSet) return true
        if (s.kind == "youtube") {
            return Tube.aliasesOf(s.id).any { it in keptSet }
        }
        return false
    }

    fun isKeeping(s: Song, keepingSet: Set<String> = _keeping.value): Boolean {
        if (s.id in keepingSet) return true
        if (s.kind == "youtube") {
            return Tube.aliasesOf(s.id).any { it in keepingSet }
        }
        return false
    }

    fun songMeta(id: String): Song? = guard.run {
        keptEntries[id]?.song ?: Tube.aliasesOf(id).firstNotNullOfOrNull { keptEntries[it]?.song }
    }

    fun coverBytes(coverId: String?): ByteArray? {
        if (coverId.isNullOrBlank()) return null
        val f = coverFile(coverId)
        if (f.isFile() && f.length() > 0L) return runCatching { f.readBytes() }.getOrNull()
        if (coverId.startsWith("http") && '=' in coverId) {
            val base = coverId.substringBefore('=')
            val altCover = _songs.value.firstNotNullOfOrNull { s ->
                s.cover?.takeIf { it != coverId && it.substringBefore('=') == base }
            }
            if (altCover != null) {
                val af = coverFile(altCover)
                if (af.isFile() && af.length() > 0L) return runCatching { af.readBytes() }.getOrNull()
            }
        }
        return null
    }

    fun albumsOf(songs: List<Song> = _songs.value): List<KeptAlbum> {
        val grouped = LinkedHashMap<String, MutableList<Song>>()
        for (s in songs) {
            if (s.album.isBlank() || s.kind == "episode" || s.kind == "station") continue
            val key = s.albumId.takeIf { it.isNotBlank() }
                ?: "${s.artist.trim().lowercase()}::${s.album.trim().lowercase()}"
            grouped.getOrPut(key) { ArrayList() }.add(s)
        }
        return grouped.values.map { list ->
            val sorted = list.sortedWith(compareBy<Song>({ if (it.track > 0) it.track else Int.MAX_VALUE }, { it.title.lowercase() }))
            val rep = sorted.firstOrNull { it.albumId.isNotBlank() } ?: sorted.first()
            val alb = Album(
                id = rep.albumId.ifBlank { "offline:${rep.artist.lowercase()}::${rep.album.lowercase()}" },
                title = rep.album,
                artist = rep.artist,
                cover = list.firstNotNullOfOrNull { it.cover },
                year = 0,
                youtube = rep.kind == "youtube",
            )
            KeptAlbum(alb, sorted)
        }
    }

    fun songsForAlbum(a: Album): List<Song> {
        val all = _songs.value
        val byId = if (a.id.isNotBlank() && !a.id.startsWith("offline:")) {
            all.filter { it.albumId == a.id }
        } else emptyList()
        val matched = if (byId.isNotEmpty()) byId else {
            val targetTitle = a.title.trim().lowercase()
            val targetArtist = a.artist.trim().lowercase()
            all.filter {
                it.album.trim().lowercase() == targetTitle &&
                    (targetArtist.isBlank() || it.artist.trim().lowercase() == targetArtist)
            }
        }
        return matched.sortedWith(compareBy<Song>({ if (it.track > 0) it.track else Int.MAX_VALUE }, { it.title.lowercase() }))
    }

    fun recordPlaylist(kind: String, id: String, name: String, songs: List<Song>) {
        if (id.isBlank() || name.isBlank() || songs.isEmpty()) return
        val ids = songs.filter(::keepable).map { it.id }.distinct()
        if (ids.isEmpty()) return
        val k = "$kind:$id"
        guard.run {
            savedPlaylists[k] = KeptPlaylist(kind, id, name, ids)
            savePlaylistsLocked()
            _playlists.value = savedPlaylists.values.toList()
        }
    }

    fun songsForPlaylist(kind: String, id: String): List<Song> {
        val pl = guard.run { savedPlaylists["$kind:$id"] } ?: return emptyList()
        val keptById = guard.run { keptEntries.mapValues { it.value.song } }
        return pl.songIds.mapNotNull { idItem ->
            keptById[idItem] ?: Tube.aliasesOf(idItem).firstNotNullOfOrNull { keptById[it] }
        }
    }

    private fun loadPlaylistsLocked() {
        savedPlaylists.clear()
        runCatching {
            val arr = JSONArray(playlistsFile.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val kind = o.optString("kind")
                val id = o.optString("id")
                val name = o.optString("name")
                val idsArr = o.optJSONArray("songIds") ?: JSONArray()
                val ids = (0 until idsArr.length()).mapNotNull { idsArr.optString(it).takeIf(String::isNotBlank) }
                if (kind.isNotBlank() && id.isNotBlank() && name.isNotBlank() && ids.isNotEmpty()) {
                    savedPlaylists["$kind:$id"] = KeptPlaylist(kind, id, name, ids)
                }
            }
        }
        _playlists.value = savedPlaylists.values.toList()
    }

    private fun savePlaylistsLocked() {
        runCatching {
            dir.mkdirs()
            val arr = JSONArray()
            savedPlaylists.values.forEach { pl ->
                arr.put(
                    JSONObject()
                        .put("kind", pl.kind)
                        .put("id", pl.id)
                        .put("name", pl.name)
                        .put("songIds", JSONArray(pl.songIds)),
                )
            }
            Keep.write(playlistsFile, arr.toString())
        }
    }

    /** Reads all valid offline tracks and total disk usage, migrating legacy hidden files to `Documents/Downloads/`. */
    fun start() {
        guard.run { loadPlaylistsLocked() }
        refresh()
    }

    fun refresh() {
        downloadsDir.mkdirs()
        val list = dir.listFiles()?.toList().orEmpty()
        val found = HashMap<String, Entry>()
        for (f in list) {
            val name = f.getName()
            if (!f.isFile() || !name.endsWith(".json") || name == "playlists.json") continue
            val key = name.removeSuffix(".json")
            val parsed = runCatching {
                val o = JSONObject(f.readText())
                val s = songFromJson(o)
                var audio = resolveAudioFromJson(o, key)
                // Migrate legacy hidden files inside Application Support/ink/offline/ into Documents/Downloads/
                if (audio != null && !o.has("relPath")) {
                    val ext = audio.getName().substringAfterLast('.', "m4a")
                    val target = File("${targetBaseFile(s, key).getPath()}.$ext")
                    if (audio.moveOver(target)) {
                        audio = target
                        relativeDocPath(target)?.let { rel ->
                            o.put("relPath", rel)
                            Keep.write(f, o.toString())
                        }
                    }
                }
                if (audio == null || !audio.isFile() || audio.length() <= 4_096L) {
                    // File was deleted externally (e.g. from Apple Files app): clean up stale metadata
                    f.delete()
                    return@runCatching null
                }
                Entry(s, audio, audio.length(), o.optLong("keptAt", audio.lastModified()))
            }.getOrNull()
            if (parsed != null) found[parsed.song.id] = parsed
        }
        val audioBytes = found.values.sumOf { it.bytes }
        val coverBytes = coversDir.listFiles()?.filter { it.isFile() }?.sumOf { it.length() } ?: 0L
        val sortedSongs = found.values.sortedByDescending { it.keptAt }.map { it.song }
        guard.run {
            keptEntries.clear()
            keptEntries.putAll(found)
        }
        _kept.value = found.keys.toSet()
        _songs.value = sortedSongs
        _bytes.value = audioBytes + coverBytes
    }

    fun keep(songs: List<Song>, auto: Boolean = false) {
        val candidates = songs.filter(::keepable).distinctBy { it.id }
        if (candidates.isEmpty()) return
        if (!auto) {
            KeepLoved.byHand(candidates.map { it.id })
        }
        val toQueue = guard.run {
            candidates.filter { s ->
                !isKeptLocked(s) && !isKeepingLocked(s)
            }
        }
        if (toQueue.isEmpty()) return
        _failed.value = _failed.value - toQueue.map { it.id }.toSet()
        toQueue.forEach { s ->
            val job = Here.work.launch {
                try {
                    gate.withPermit {
                        downloadOne(s)
                    }
                } finally {
                    guard.run { jobs.remove(s.id) }
                    syncKeepingState()
                }
            }
            guard.run { jobs[s.id] = job }
        }
        syncKeepingState()
    }

    private fun isKeptLocked(s: Song): Boolean {
        if (s.id in keptEntries) return true
        if (s.kind == "youtube") return Tube.aliasesOf(s.id).any { it in keptEntries }
        return false
    }

    private fun isKeepingLocked(s: Song): Boolean {
        if (s.id in jobs) return true
        if (s.kind == "youtube") return Tube.aliasesOf(s.id).any { it in jobs }
        return false
    }

    private fun syncKeepingState() {
        _keeping.value = guard.run { jobs.keys.toSet() }
    }

    private suspend fun downloadOne(raw: Song) {
        dir.mkdirs()
        coversDir.mkdirs()
        val s = if (raw.kind == "youtube" && SoundPrefs.preferAlbumVersion.value && OfflineNetworkBridge.online.value) {
            runCatching { Tube.preferAlbum(Tube.cachedAlbum(raw)) }.getOrDefault(raw)
        } else raw

        if (guard.run { isKeptLocked(s) }) return

        val key = keyFor(s.id)
        val basePath = targetBaseFile(s, key).getPath()
        var downloadedPath: String? = null

        when (s.kind) {
            "youtube" -> {
                // Pace consecutive YouTube downloads gently so batch keeps never look like burst scraping
                val sinceLast = nowMs() - guard.run { lastYoutubeDownloadAt }
                if (sinceLast in 0L until 1_400L) {
                    delay(Random.nextLong(1_400L, 3_000L))
                }
                val preferAnon = SoundPrefs.stealthStreams.value || SoundPrefs.safeOfflineDownloads.value
                for (attempt in 0..1) {
                    var cooldown = Tube.backoffRemainingMs()
                    while (cooldown > 0L) {
                        delay(cooldown.coerceAtMost(1_500L))
                        cooldown = Tube.backoffRemainingMs()
                    }
                    if (attempt > 0) {
                        Tube.invalidateStream(s.id)
                        delay(Random.nextLong(900L, 1_800L))
                    }
                    val rawUrl = runCatching { Tube.stream(s.id, preferAnonymous = preferAnon) }.getOrNull() ?: continue
                    val fullUrl = fullYoutubeUrl(rawUrl)
                    downloadedPath = downloadToFile(fullUrl, basePath)
                    if (downloadedPath != null) break
                }
                guard.run { lastYoutubeDownloadAt = nowMs() }
                if (downloadedPath != null && s.duration <= 0L) {
                    // Preserve known stream duration in metadata if track lacked it
                    Tube.streamDuration(s.id)?.takeIf { it > 0L }?.let { d ->
                        return finishKeep(s.copy(duration = d), key, downloadedPath)
                    }
                }
            }
            "server" -> {
                val url = serverDownloadUrl(s)
                if (url != null) {
                    downloadedPath = downloadToFile(url, basePath)
                }
            }
            "episode" -> {
                val url = s.url
                if (!url.isNullOrBlank()) {
                    downloadedPath = downloadToFile(url, basePath)
                }
            }
        }

        if (downloadedPath == null) {
            _failed.value = _failed.value + raw.id + s.id
            return
        }
        finishKeep(s, key, downloadedPath)
    }

    private suspend fun finishKeep(s: Song, key: String, downloadedPath: String) {
        val audioFile = File(downloadedPath)
        if (!audioFile.isFile() || audioFile.length() <= 4_096L) {
            audioFile.delete()
            _failed.value = _failed.value + s.id
            return
        }
        val metaJson = songToJson(s)
            .put("ext", downloadedPath.substringAfterLast('.'))
            .put("bytes", audioFile.length())
            .put("keptAt", nowMs())
        relativeDocPath(audioFile)?.let { metaJson.put("relPath", it) }
        Keep.write(File(dir, "$key.json"), metaJson.toString())

        // Save square cover art locally so kept songs display artwork and lock screen art offline
        val cov = s.cover
        if (!cov.isNullOrBlank()) {
            val covFile = coverFile(cov)
            if (!covFile.isFile() || covFile.length() == 0L) {
                runCatching { Images.bytes(cov, 640) }.getOrNull()?.let { bytes ->
                    if (bytes.isNotEmpty()) {
                        runCatching { covFile.writeBytes(bytes) }
                    }
                }
            }
        }
        // Cache lyrics in background if lyrics are enabled
        if (Lyrics.on.value && s.kind != "episode" && s.kind != "station") {
            Here.work.launch { runCatching { Lyrics.of(s) } }
        }
        // On Wi-Fi, prefetch moving cover .mp4 if enabled so kept songs keep moving art offline
        if (Moving.on.value && OfflineNetworkBridge.unmeteredWifi.value && s.kind != "episode" && s.kind != "station") {
            Here.work.launch {
                runCatching {
                    val firstArtist = s.artist.substringBefore(", ").substringBefore(" & ").substringBefore(" feat. ").substringBefore(" ft. ").trim()
                    val url = if (s.album.isNotBlank()) MotionCover.of(firstArtist, s.album) else MotionCover.ofSong(firstArtist, s.title)
                    if (url != null) prefetchMotionCover(url)
                }
            }
        }
        refresh()
    }

    private fun fullYoutubeUrl(url: String): String {
        if ("range=" in url) return url
        val len = clenRe.find(url)?.groupValues?.get(1)?.toLongOrNull() ?: return url
        return if (len > 0L) "$url&range=0-${len - 1}" else url
    }

    private fun serverDownloadUrl(s: Song): String? {
        s.url?.let { return it }
        val acc = Server.account.value ?: return null
        return if (_small.value) {
            Server.url(acc, "stream", "id" to s.id, "maxBitRate" to 320, "format" to "mp3")
        } else {
            Server.url(acc, "stream", "id" to s.id, "format" to "raw")
        }
    }

    fun remove(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val expanded = HashSet<String>()
        ids.forEach { id ->
            expanded += id
            expanded += Tube.aliasesOf(id)
        }
        val filesToDelete = guard.run {
            expanded.mapNotNull { id ->
                jobs.remove(id)?.cancel()
                keptEntries[id]?.file
            }
        }
        val downloadsPath = downloadsDir.getPath().trimEnd('/')
        for (f in filesToDelete) {
            f.delete()
            val parent = f.getParentFile()
            if (parent != null && parent.getPath().trimEnd('/') != downloadsPath && parent.listFiles()?.isEmpty() == true) {
                parent.delete()
            }
        }
        for (id in expanded) {
            val key = keyFor(id)
            File(dir, "$key.json").delete()
            for (ext in EXTS) {
                File(dir, "$key.$ext").delete()
            }
        }
        _failed.value = _failed.value - expanded
        syncKeepingState()
        refresh()
        pruneUnusedCovers()
    }

    fun removeAll() {
        val allIds = guard.run { keptEntries.keys.toSet() + jobs.keys.toSet() }
        remove(allIds)
        guard.run {
            savedPlaylists.clear()
            savePlaylistsLocked()
            _playlists.value = emptyList()
        }
    }

    private fun pruneUnusedCovers() {
        val activeCoverHashes = _songs.value.mapNotNull { it.cover }.mapTo(HashSet()) { "${keyFor(it)}.jpg" }
        coversDir.listFiles()?.forEach { f ->
            if (f.isFile() && f.getName() !in activeCoverHashes) f.delete()
        }
    }
}

/**
 * Keep what you love (`keep-loved.json`, matching Android's KeepLoved & core's [LoveKeeping]):
 * newly loved songs are downloaded automatically (on Wi-Fi unless set to always), and removed when
 * unloved only if love was what kept them (manual offline downloads stay).
 */
object KeepLoved {
    private val file get() = File(Here.dir, "keep-loved.json")
    private val guard = Guard()
    private var started = false

    private val _mode = MutableStateFlow(LoveKeeping.WIFI)
    val mode: StateFlow<String> = _mode

    private val _offered = MutableStateFlow(false)
    val offered: StateFlow<Boolean> = _offered

    private val _waitingCount = MutableStateFlow(0)
    val waitingCount: StateFlow<Int> = _waitingCount

    private var seen: Set<String>? = null
    private var forLove: Set<String> = emptySet()
    private var waiting: Set<String> = emptySet()

    fun start() {
        val shouldInit = guard.run {
            if (started) false else { started = true; true }
        }
        if (!shouldInit) return

        guard.run {
            runCatching {
                val o = JSONObject(file.readText())
                _mode.value = o.optString("mode", LoveKeeping.WIFI)
                    .takeIf { it in listOf(LoveKeeping.OFF, LoveKeeping.WIFI, LoveKeeping.ALWAYS) }
                    ?: LoveKeeping.WIFI
                _offered.value = o.optBoolean("offered")
                seen = o.optJSONArray("seen")?.let(::toSet)
                forLove = o.optJSONArray("forLove")?.let(::toSet).orEmpty()
                waiting = o.optJSONArray("waiting")?.let(::toSet).orEmpty()
                _waitingCount.value = waiting.size
            }
        }

        OfflineNetworkBridge.onUnmeteredChanged = {
            if (guard.run { waiting.isNotEmpty() }) {
                Here.work.launch { flush() }
            }
        }

        Here.work.launch {
            Loved.ids.collect { ids ->
                val changed = guard.run {
                    val t = LoveKeeping.turn(ids, seen)
                    seen = t.seen
                    if (_mode.value != LoveKeeping.OFF && t.keep.isNotEmpty()) {
                        waiting = waiting + t.keep
                        _waitingCount.value = waiting.size
                        true
                    } else {
                        saveLocked()
                        false
                    }
                }
                if (changed || guard.run { waiting.isNotEmpty() }) flush()
            }
        }
        Here.work.launch {
            Tube.library.collect {
                if (guard.run { waiting.isNotEmpty() }) flush()
            }
        }
    }

    fun setMode(mode: String) {
        val clean = mode.takeIf { it in listOf(LoveKeeping.OFF, LoveKeeping.WIFI, LoveKeeping.ALWAYS) } ?: LoveKeeping.OFF
        _mode.value = clean
        guard.run {
            if (clean == LoveKeeping.OFF) {
                waiting = emptySet()
                _waitingCount.value = 0
            }
            saveLocked()
        }
        if (clean != LoveKeeping.OFF) Here.work.launch { flush() }
    }

    fun before(): List<Song> {
        val have = Offline.kept.value + Offline.keeping.value
        return Loved.all(Tube.library.value?.liked.orEmpty())
            .filter { Offline.keepable(it) && it.id !in have && !Offline.isKept(it, Offline.kept.value) }
    }

    fun answer(keep: Boolean) {
        guard.run {
            if (keep) {
                waiting = waiting + before().map { it.id }
                _waitingCount.value = waiting.size
            }
            _offered.value = true
            saveLocked()
        }
        if (keep) Here.work.launch { flush() }
    }

    fun flushNow() {
        Here.work.launch { flush(ignoreWifi = true) }
    }

    fun unloved(id: String) {
        val affected = Tube.aliasesOf(id) + id
        val dropIds = guard.run {
            seen = seen?.minus(affected)
            waiting = waiting - affected
            _waitingCount.value = waiting.size
            val toDrop = affected.filter { it in forLove }
            forLove = forLove - affected
            saveLocked()
            toDrop
        }
        if (dropIds.isNotEmpty()) Offline.remove(dropIds)
    }

    fun byHand(ids: Collection<String>) {
        if (ids.isEmpty()) return
        val expanded = ids.flatMap { Tube.aliasesOf(it) + it }.toSet()
        guard.run {
            if (expanded.none { it in forLove || it in waiting }) return@run
            forLove = forLove - expanded
            waiting = waiting - expanded
            _waitingCount.value = waiting.size
            saveLocked()
        }
    }

    private fun flush(ignoreWifi: Boolean = false) {
        val songsToKeep = guard.run {
            if (_mode.value == LoveKeeping.OFF || waiting.isEmpty()) {
                saveLocked()
                return@run emptyList()
            }
            if (!OfflineNetworkBridge.online.value) return@run emptyList()
            if (!ignoreWifi && _mode.value == LoveKeeping.WIFI && !OfflineNetworkBridge.unmeteredWifi.value) {
                saveLocked()
                return@run emptyList()
            }
            val allKnown = (Loved.all(Tube.library.value?.liked.orEmpty()) + Loved.songs.value + Offline.songs.value)
                .associateBy { it.id }
            val resolved = waiting.mapNotNull { allKnown[it] }
            val keep = resolved.filter(Offline::keepable)
            val haveKept = Offline.kept.value
            val haveKeeping = Offline.keeping.value
            forLove = forLove + keep.filter { !Offline.isKept(it, haveKept) && !Offline.isKeeping(it, haveKeeping) }.map { it.id }
            waiting = waiting - resolved.map { it.id }.toSet()
            _waitingCount.value = waiting.size
            saveLocked()
            keep
        }
        if (songsToKeep.isNotEmpty()) Offline.keep(songsToKeep, auto = true)
    }

    private fun saveLocked() {
        runCatching {
            val o = JSONObject()
                .put("mode", _mode.value)
                .put("offered", _offered.value)
                .put("forLove", JSONArray(forLove.toList()))
                .put("waiting", JSONArray(waiting.toList()))
            seen?.let { o.put("seen", JSONArray(it.toList())) }
            Keep.write(file, o.toString())
        }
    }

    private fun toSet(a: JSONArray): Set<String> = (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) }.toSet()
}
