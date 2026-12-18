package app.ink.music

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.io.encoding.Base64

/**
 * Moving art preferences on the iPhone (2026-12-10): moving album sleeves, artist clips, and full-screen Canvas
 * backgrounds behind the player (Spotify Canvas when synced, or Apple Music motion artwork out of the box).
 */
object Moving {
    private val _on = MutableStateFlow(Store.get("moving.on") != "off")
    val on: StateFlow<Boolean> = _on

    private val _canvasOn = MutableStateFlow(Store.get("moving.canvas") != "off")
    val canvasOn: StateFlow<Boolean> = _canvasOn

    private val _artistVideo = MutableStateFlow(Store.get("moving.artist") != "off")
    val artistVideo: StateFlow<Boolean> = _artistVideo

    private val _artistDither = MutableStateFlow(Store.get("moving.artistDither") == "on")
    val artistDither: StateFlow<Boolean> = _artistDither

    private val _lockScreen = MutableStateFlow(Store.get("moving.lock") != "off")
    val lockScreen: StateFlow<Boolean> = _lockScreen

    fun set(
        on: Boolean = _on.value,
        canvasOn: Boolean = _canvasOn.value,
        artistVideo: Boolean = _artistVideo.value,
        artistDither: Boolean = _artistDither.value,
        lockScreen: Boolean = _lockScreen.value,
    ) {
        _on.value = on; Store.set("moving.on", if (on) "on" else "off")
        _canvasOn.value = canvasOn; Store.set("moving.canvas", if (canvasOn) "on" else "off")
        _artistVideo.value = artistVideo; Store.set("moving.artist", if (artistVideo) "on" else "off")
        _artistDither.value = artistDither; Store.set("moving.artistDither", if (artistDither) "on" else "off")
        _lockScreen.value = lockScreen; Store.set("moving.lock", if (lockScreen) "on" else "off")
    }
}

/**
 * Apple Music motion artwork (looping HLS `.m3u8` clips) for album sleeves, canvas backdrops, and artist headers,
 * using Apple Music's anonymous web player pass (no Apple Music account needed).
 */
object MotionCover {
    private const val CATALOG = "https://amp-api.music.apple.com/v1/catalog"
    private const val AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Safari/605.1.15"

    data class MotionPack(
        val squareUrl: String? = null,
        val tallUrl: String? = null,
        val squarePreview: String? = null,
        val tallPreview: String? = null,
    )

    data class TrackMatch(
        val title: String,
        val artist: String,
        val album: String,
        val coverUrl: String?,
    )

    private val lock = Guard()
    private val passLock = Guard()
    private val known = HashMap<String, Pair<MotionPack?, Long>>()
    private val records = HashMap<String, String?>()
    private val trackMatches = HashMap<String, TrackMatch?>()
    private var loaded = false
    private var pass: String? = null
    private var passUntil = 0L
    private var nextTry = 0L
    private val refused = HashSet<String>()

    private val artistShapes = listOf("motionArtistSquare1x1", "motionArtistFullscreen16x9", "motionArtistWide16x9")

    fun of(artist: String, album: String): String? = pack(artist, album)?.let { it.squareUrl ?: it.tallUrl }

    fun ofSong(artist: String, title: String): String? = packForSong(artist, title)?.let { it.squareUrl ?: it.tallUrl }

    fun pack(artist: String, album: String): MotionPack? {
        if (artist.isBlank() || album.isBlank()) return null
        val key = Search.fold("$artist / $album")
        val cached = lock.run {
            load()
            known[key]?.takeIf { (p, at) -> p != null || nowMs() - at < 7 * 86_400_000L }
        }
        if (cached != null) return cached.first

        // Fast path (~150ms, no Apple Music JS bundle download required): artwork.m8tec.top returns both 1:1 & 3:4.
        val m8 = runCatching { askM8tec(artist, cut(album).ifBlank { album }) }
        var found: MotionPack? = m8.getOrNull()
        var ok = m8.isSuccess

        if (found == null || found.tallUrl == null || found.squareUrl == null) {
            var asked: Result<MotionPack?> = Result.failure(IllegalStateException("no pass"))
            for (n in 0 until 4) {
                val bearer = passLock.run { pass() } ?: break
                asked = runCatching { askPack(artist, album, bearer) }
                if (passLock.run { bearer !in refused }) break
            }
            if (asked.isSuccess) {
                ok = true
                val apple = asked.getOrNull()
                if (apple != null) {
                    found = if (found == null) apple else MotionPack(
                        squareUrl = found.squareUrl ?: apple.squareUrl,
                        tallUrl = found.tallUrl ?: apple.tallUrl,
                        squarePreview = found.squarePreview ?: apple.squarePreview,
                        tallPreview = found.tallPreview ?: apple.tallPreview,
                    )
                }
            }
        }
        if (!ok) return null
        lock.run {
            known[key] = found to nowMs()
            save()
        }
        return found
    }

    private fun askM8tec(artist: String, album: String): MotionPack? {
        if (artist.isBlank() || album.isBlank()) return null
        val r = http(
            "https://artwork.m8tec.top/api/v1/artwork/search?artist=${urlEncode(artist)}&album=${urlEncode(album)}",
            headers = mapOf("User-Agent" to AGENT),
            connectMs = 8_000,
            readMs = 12_000,
        )
        if (r.code == 404) return null
        if (r.code !in 200..299) error("m8tec http ${r.code}")
        val o = JSONObject(r.text)
        val sq = o.optString("url").takeIf { it.startsWith("https://") }
        val tl = o.optString("url_tall").takeIf { it.startsWith("https://") }
        if (sq == null && tl == null) return null
        return MotionPack(squareUrl = sq, tallUrl = tl)
    }

    fun packForSong(artist: String, title: String): MotionPack? {
        if (artist.isBlank() || title.isBlank()) return null
        val key = Search.fold("$artist / $title")
        val cachedAlbum = lock.run { if (records.containsKey(key)) true to records[key] else false to null }
        if (cachedAlbum.first) return cachedAlbum.second?.let { pack(artist, it) }
        val bearer = passLock.run { pass() } ?: return null
        val found = runCatching { record(artist, title, bearer) }.getOrElse { return null }
        lock.run { records[key] = found }
        return found?.let { pack(artist, it) }
    }

    fun ofArtist(artist: String): String? {
        if (artist.isBlank()) return null
        val key = "artist:" + Search.fold(artist)
        val cached = lock.run {
            load()
            known[key]?.takeIf { (p, at) -> p != null || nowMs() - at < 7 * 86_400_000L }
        }
        if (cached != null) return cached.first?.squareUrl
        var asked: Result<String?> = Result.failure(IllegalStateException("no pass"))
        for (n in 0 until 4) {
            val bearer = passLock.run { pass() } ?: return null
            asked = runCatching { askArtist(artist, bearer) }
            if (passLock.run { bearer !in refused }) break
        }
        if (asked.isFailure) return null
        val url = asked.getOrNull()
        lock.run {
            known[key] = url?.let { MotionPack(squareUrl = it) } to nowMs()
            save()
        }
        return url
    }

    private fun askArtist(artist: String, bearer: String): String? {
        val term = urlEncode(artist)
        val hits = JSONObject(get("$CATALOG/us/search?term=$term&types=artists&limit=5&extend=editorialVideo", bearer))
            .optJSONObject("results")?.optJSONObject("artists")?.optJSONArray("data") ?: return null
        val a = Search.fold(artist)
        for (i in 0 until hits.length()) {
            val at = hits.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            if (Search.fold(at.optString("name")) != a) continue
            val v = at.optJSONObject("editorialVideo") ?: return null
            return artistShapes.firstNotNullOfOrNull { v.optJSONObject(it)?.optString("video")?.takeIf { u -> u.startsWith("http") } }
        }
        return null
    }

    fun resolveTrack(artist: String, title: String): TrackMatch? {
        if (title.isBlank()) return null
        val key = Search.fold("$artist / $title")
        val cached = lock.run { if (trackMatches.containsKey(key)) true to trackMatches[key] else false to null }
        if (cached.first) return cached.second
        var found: TrackMatch? = null
        var ok = false
        for (n in 0 until 3) {
            val bearer = passLock.run { pass() } ?: return null
            val res = runCatching { searchTrack(artist, title, bearer) }
            if (res.isSuccess) { found = res.getOrNull(); ok = true }
            if (passLock.run { bearer !in refused }) break
        }
        if (!ok) return null
        lock.run {
            trackMatches[key] = found
            if (found != null && found.album.isNotBlank()) records[key] = found.album
        }
        return found
    }

    private fun searchTrack(artist: String, title: String, bearer: String): TrackMatch? {
        val q = if (artist.isNotBlank()) "$artist $title" else title
        val hits = JSONObject(get("$CATALOG/us/search?term=${urlEncode(q)}&types=songs&limit=10", bearer))
            .optJSONObject("results")?.optJSONObject("songs")?.optJSONArray("data") ?: return null
        val a = Search.fold(artist); val t = Search.fold(cut(title))
        fun matchAt(i: Int, strictArtist: Boolean): TrackMatch? {
            val at = hits.optJSONObject(i)?.optJSONObject("attributes") ?: return null
            val theirArtistName = at.optString("artistName")
            val theirArtist = Search.fold(theirArtistName)
            if (strictArtist && a.isNotEmpty() && !(theirArtist == a || theirArtist.startsWith("$a ") || a.startsWith("$theirArtist ") || theirArtist in a || a in theirArtist)) return null
            val theirName = at.optString("name")
            val theirs = Search.fold(cut(theirName))
            if (theirs != t && !(t.length >= 3 && (theirs.startsWith("$t ") || t.startsWith("$theirs ")))) return null
            val albumName = at.optString("albumName").takeIf { it.isNotBlank() } ?: return null
            val artTmpl = at.optJSONObject("artwork")?.optString("url")?.takeIf { it.startsWith("http") }
            val coverUrl = artTmpl?.replace("{w}", "600")?.replace("{h}", "600")?.replace("{c}", "bb")?.replace("{f}", "jpg")
            return TrackMatch(
                title = theirName.ifBlank { title },
                artist = theirArtistName.ifBlank { artist },
                album = albumName,
                coverUrl = coverUrl,
            )
        }
        for (i in 0 until hits.length()) matchAt(i, strictArtist = true)?.let { return it }
        if (a.isEmpty()) for (i in 0 until hits.length()) matchAt(i, strictArtist = false)?.let { return it }
        return null
    }

    private fun record(artist: String, title: String, bearer: String): String? = searchTrack(artist, title, bearer)?.album

    private fun previewUrl(entry: JSONObject?, tw: Int, th: Int): String? {
        val pf = entry?.optJSONObject("previewFrame") ?: return null
        val tmpl = pf.optString("url").takeIf { it.startsWith("http") } ?: return null
        val sw = pf.optInt("width", 0)
        val sh = pf.optInt("height", 0)
        val scale = if (sw > 0 && sh > 0) minOf(sw.toDouble() / tw, sh.toDouble() / th).coerceAtMost(1.0) else 1.0
        val w = (tw * scale).toInt().coerceAtLeast(1)
        val h = (th * scale).toInt().coerceAtLeast(1)
        return tmpl
            .replace("{w}", w.toString())
            .replace("{h}", h.toString())
            .replace("{c}", "bb")
            .replace("{f}", "jpg")
    }

    private fun askPack(artist: String, album: String, bearer: String): MotionPack? {
        val cleanAlbum = cut(album).ifBlank { album }
        val term = urlEncode("$artist $cleanAlbum")
        val text = get("$CATALOG/us/search?term=$term&types=albums&limit=10&extend=editorialVideo", bearer)
        val hits = JSONObject(text).optJSONObject("results")?.optJSONObject("albums")?.optJSONArray("data") ?: return null
        val a = Search.fold(artist); val r = Search.fold(cleanAlbum)
        fun extract(i: Int, exact: Boolean): MotionPack? {
            val at = hits.optJSONObject(i)?.optJSONObject("attributes") ?: return null
            val theirArtist = Search.fold(at.optString("artistName"))
            if (!(theirArtist == a || theirArtist.startsWith("$a ") || a.startsWith("$theirArtist "))) return null
            val theirAlbum = Search.fold(cut(at.optString("name")))
            val matches = if (exact) theirAlbum == r else (theirAlbum == r || (r.length >= 3 && (theirAlbum.startsWith("$r ") || r.startsWith("$theirAlbum "))))
            if (!matches) return null
            val v = at.optJSONObject("editorialVideo") ?: return null
            val squareEntry = listOf("motionDetailSquare", "motionSquareVideo1x1").firstNotNullOfOrNull {
                v.optJSONObject(it)?.takeIf { o -> o.optString("video").startsWith("http") }
            }
            val tallEntry = listOf("motionTallVideo3x4", "motionDetailTall").firstNotNullOfOrNull {
                v.optJSONObject(it)?.takeIf { o -> o.optString("video").startsWith("http") }
            }
            val squareUrl = squareEntry?.optString("video")?.takeIf { it.startsWith("http") }
            val tallUrl = tallEntry?.optString("video")?.takeIf { it.startsWith("http") }
            if (squareUrl == null && tallUrl == null) return null
            return MotionPack(
                squareUrl = squareUrl,
                tallUrl = tallUrl,
                squarePreview = previewUrl(squareEntry, 1400, 1400),
                tallPreview = previewUrl(tallEntry, 1200, 1600),
            )
        }
        for (i in 0 until hits.length()) extract(i, exact = true)?.let { return it }
        for (i in 0 until hits.length()) extract(i, exact = false)?.let { return it }
        return null
    }

    private fun cut(name: String) = name
        .replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "")
        .replace(Regex("\\s+[-–—]\\s+(single|ep|deluxe.*|remaster.*|.*edition|.*version)$", RegexOption.IGNORE_CASE), "")
        .substringBefore(" - ")
        .trim()

    private fun b64(s: String): ByteArray {
        val norm = s.replace('-', '+').replace('_', '/')
        val pad = (4 - norm.length % 4) % 4
        return Base64.Default.decode(norm + "=".repeat(pad))
    }

    private fun pass(): String? {
        val now = nowMs()
        pass?.let { if (now < passUntil - 3_600_000L) return it }
        if (now < nextTry) return null
        nextTry = now + 60_000L
        val page = runCatching { get("https://music.apple.com/us/browse", null) }.getOrNull() ?: return null
        val scripts = Regex("/assets/index(?:-legacy)?[~-][A-Za-z0-9_-]+\\.js").findAll(page).map { it.value }.distinct()
        for (path in scripts) {
            val js = runCatching { get("https://music.apple.com$path", null) }.getOrNull() ?: continue
            val found = Regex("ey[A-Za-z0-9_-]+\\.ey[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+").findAll(js).map { it.value }.distinct()
                .mapNotNull { jwt ->
                    runCatching {
                        val parts = jwt.split(".")
                        val head = b64(parts[0]).decodeToString()
                        val body = b64(parts[1]).decodeToString()
                        val exp = Regex("\"exp\"\\s*:\\s*(\\d+)").find(body)?.groupValues?.get(1)?.toLong()?.times(1000) ?: return@runCatching null
                        Triple(jwt, exp, "WebPlayKid" in head || "AMPWebPlay" in body)
                    }.getOrNull()
                }
                .filter { it.second > now && it.first !in refused }.toList()
            val best = found.firstOrNull { it.third } ?: found.firstOrNull() ?: continue
            pass = best.first; passUntil = best.second
            return best.first
        }
        return null
    }

    private fun get(url: String, bearer: String?): String {
        val h = mutableMapOf("User-Agent" to AGENT)
        if (bearer != null) { h["Authorization"] = "Bearer $bearer"; h["Origin"] = "https://music.apple.com"; h["Referer"] = "https://music.apple.com/" }
        val r = http(url, headers = h, connectMs = 8_000, readMs = 12_000)
        val code = r.code
        if ((code == 401 || code == 403) && bearer != null) {
            passLock.run { refused += bearer; pass = null; passUntil = 0; nextTry = 0 }
        }
        if (code >= 400) error("http $code")
        return r.text
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val f = File(Here.dir, "motion-covers.json")
        runCatching {
            val o = JSONObject(f.readText())
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                val at = e.optLong("at")
                val sq = e.optString("url").ifEmpty { null }
                val tl = e.optString("tallUrl").ifEmpty { null }
                val sqP = e.optString("squarePreview").ifEmpty { null }
                val tlP = e.optString("tallPreview").ifEmpty { null }
                val v = e.optInt("v", 1)
                if (k.startsWith("artist:") || v >= 5 || (v >= 2 && sq != null && tl != null)) {
                    val pack = if (sq != null || tl != null) MotionPack(sq, tl, sqP, tlP) else null
                    known[k] = pack to at
                }
            }
        }
    }

    private fun save() {
        val f = File(Here.dir, "motion-covers.json")
        runCatching {
            val o = JSONObject()
            known.forEach { (k, v) ->
                val p = v.first
                val item = JSONObject().put("v", 5).put("url", p?.squareUrl ?: "").put("at", v.second)
                p?.tallUrl?.let { item.put("tallUrl", it) }
                p?.squarePreview?.let { item.put("squarePreview", it) }
                p?.tallPreview?.let { item.put("tallPreview", it) }
                o.put(k, item)
            }
            Keep.write(f, o.toString())
        }
    }
}

/**
 * Spotify Canvas passes handed from a paired device via sync, used when available to fetch looping vertical `.mp4`
 * Canvas videos behind the player.
 */
object SpotifyHanded {
    private const val QUERY = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val CANVAS = "575138ab27cd5c1b3e54da54d0a7cc8d85485402de26340c2145f0f6bb5e7a9f"
    private const val SEARCH = "bc1ca2fcd0ba1013a0fc88e6cc4f190af501851e3dafd3e1ef85840297694428"

    data class Pass(val bearer: String, val client: String?, val agent: String, val at: Long) {
        val fresh get() = nowMs() - at < 50 * 60_000L
    }

    private val lock = Guard()
    private val kept = HashMap<String, Pair<String?, Long>>()
    private var loaded = false
    private val _pass = MutableStateFlow<Pass?>(null)
    val pass: StateFlow<Pass?> = _pass

    fun start() {
        val f = File(Here.dir, "spotify-pass.json")
        runCatching {
            val o = JSONObject(f.readText())
            val p = Pass(o.getString("bearer").ifEmpty { return }, o.optString("client").ifEmpty { null }, o.getString("agent"), o.getLong("at"))
            if (p.fresh) _pass.value = p
        }
    }

    fun take(json: String) {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return
        val p = Pass(o.optString("bearer").ifEmpty { return }, o.optString("client").ifEmpty { null }, o.optString("agent"), o.optLong("at"))
        if (!p.fresh) return
        Keep.write(File(Here.dir, "spotify-pass.json"), json)
        _pass.value = p
    }

    fun canvas(title: String, artist: String): String? {
        val p = _pass.value?.takeIf { it.fresh } ?: return null
        val key = Search.fold("$artist / $title")
        val cached = lock.run {
            load()
            kept[key]?.takeIf { (u, at) -> u != null || nowMs() - at < 7 * 86_400_000L }
        }
        if (cached != null) return cached.first
        val uri = runCatching { track(title, artist, p) }.getOrNull() ?: return null
        val url = runCatching { canvasOf(uri, p) }.getOrNull()
        lock.run {
            kept[key] = url to nowMs()
            val o = JSONObject()
            kept.forEach { (k, v) -> o.put(k, JSONObject().put("url", v.first ?: "").put("at", v.second)) }
            Keep.write(File(Here.dir, "spotify-canvas.json"), o.toString())
        }
        return url
    }

    private fun track(title: String, artist: String, p: Pass): String? {
        val vars = JSONObject().put("searchTerm", "$title $artist").put("offset", 0).put("limit", 10)
            .put("numberOfTopResults", 5).put("includeAudiobooks", false).put("includePreReleases", false)
        val root = ask("searchTracks", SEARCH, vars, p)
        val items = root.optJSONObject("data")?.optJSONObject("searchV2")?.optJSONObject("tracksV2")?.optJSONArray("items") ?: return null
        val a = Search.fold(artist); val t = Search.fold(title.substringBefore(" (").substringBefore(" - "))
        for (i in 0 until items.length()) {
            val d = items.optJSONObject(i)?.optJSONObject("item")?.optJSONObject("data") ?: continue
            val name = Search.fold(d.optString("name").substringBefore(" (").substringBefore(" - "))
            val artists = d.optJSONObject("artists")?.optJSONArray("items") ?: continue
            val same = (0 until artists.length()).any { j ->
                Search.fold(artists.optJSONObject(j)?.optJSONObject("profile")?.optString("name").orEmpty()).let { n -> n == a || a.startsWith("$n ") || n.startsWith("$a ") }
            }
            if (same && (name == t || name.startsWith(t) || t.startsWith(name))) return d.optString("uri").takeIf { it.startsWith("spotify:track:") }
        }
        return null
    }

    private fun canvasOf(uri: String, p: Pass): String? {
        val root = ask("canvas", CANVAS, JSONObject().put("trackUri", uri), p)
        val url = root.optJSONObject("data")?.optJSONObject("trackUnion")?.optJSONObject("canvas")?.optString("url").orEmpty()
        return url.takeIf { it.startsWith("https://") && Regex("\\.mp4(?:[?#]|$)", RegexOption.IGNORE_CASE).containsMatchIn(it) }
    }

    private fun ask(op: String, hash: String, vars: JSONObject, p: Pass): JSONObject {
        val body = JSONObject().put("variables", vars).put("operationName", op)
            .put("extensions", JSONObject().put("persistedQuery", JSONObject().put("version", 1).put("sha256Hash", hash)))
        val h = mutableMapOf(
            "Authorization" to "Bearer ${p.bearer}",
            "Content-Type" to "application/json;charset=UTF-8",
            "Accept" to "application/json",
            "app-platform" to "WebPlayer",
            "Origin" to "https://open.spotify.com",
            "Referer" to "https://open.spotify.com/",
            "User-Agent" to p.agent,
        )
        p.client?.let { h["client-token"] = it }
        val r = http(QUERY, "POST", h, body.toString().encodeToByteArray(), 10_000, 20_000)
        if (r.code == 401) { _pass.value = null; error("http 401") }
        if (r.code >= 400) error("$op: http ${r.code}")
        return JSONObject(r.text)
    }

    private fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val o = JSONObject(File(Here.dir, "spotify-canvas.json").readText())
            o.keys().forEach { k -> val e = o.getJSONObject(k); kept[k] = e.optString("url").ifEmpty { null } to e.optLong("at") }
        }
    }
}

/** Moving album sleeve (Apple Music motion artwork) faded smoothly over the still cover once ready. */
@Composable
fun MovingCover(artist: String, album: String, title: String, playing: Boolean, modifier: Modifier = Modifier) {
    val on by Moving.on.collectAsState()
    val firstArtist = remember(artist) { artist.substringBefore(", ").substringBefore(" & ").substringBefore(" feat. ").substringBefore(" ft. ").trim() }
    val url by produceState<String?>(null, firstArtist, album, title, on) {
        value = if (!on) null else Here.off {
            if (album.isNotBlank()) MotionCover.of(firstArtist, album) else MotionCover.ofSong(firstArtist, title)
        }
    }
    val u = url ?: return
    var ready by remember(u) { mutableStateOf(false) }
    val alpha by animateFloatAsState(if (ready) 1f else 0f, if (ready) tween(700) else snap(), label = "moving-cover")
    VideoLoop(u, playing, alpha = alpha, modifier = modifier) { ready = it }
}

/** Moving artist clip (Apple Music artist editorialVideo) over the artist header, always looping while on screen. */
@Composable
fun ArtistVideo(name: String, modifier: Modifier = Modifier, onShown: () -> Unit = {}) {
    val on by Moving.on.collectAsState()
    val wanted by Moving.artistVideo.collectAsState()
    val url by produceState<String?>(null, name, on, wanted) {
        value = if (on && wanted) Here.off { MotionCover.ofArtist(name) } else null
    }
    val u = url ?: return
    var ready by remember(u) { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready) onShown() }
    val alpha by animateFloatAsState(if (ready) 1f else 0f, if (ready) tween(800) else snap(), label = "artist-video")
    VideoLoop(u, playing = true, alpha = alpha, modifier = modifier) { ready = it }
}

/**
 * Full-screen moving Canvas background behind the player: uses Spotify Canvas (.mp4) when synced from a paired
 * device, otherwise falls back to Apple Music motion artwork (.m3u8) for the track/album so every user gets Canvas
 * backgrounds automatically.
 */
@Composable
fun CanvasBehind(
    title: String,
    artist: String,
    album: String,
    playing: Boolean,
    strength: Float,
    modifier: Modifier = Modifier,
    mixAlpha: Float = 1f,
    onShown: (Boolean) -> Unit = {},
) {
    val on by Moving.on.collectAsState()
    val canvasOn by Moving.canvasOn.collectAsState()
    val pass by SpotifyHanded.pass.collectAsState()
    if (!on || !canvasOn || strength <= 0f) return
    val firstArtist = remember(artist) { artist.substringBefore(", ").substringBefore(" & ").substringBefore(" feat. ").substringBefore(" ft. ").trim() }
    val lookupKey = "$title|$firstArtist|$album"
    val url by produceState<Pair<String, String?>?>(null, lookupKey, pass != null) {
        value = lookupKey to null
        val found = Here.off {
            SpotifyHanded.canvas(title, firstArtist)
                ?: if (album.isNotBlank()) MotionCover.of(firstArtist, album) else MotionCover.ofSong(firstArtist, title)
        }
        value = lookupKey to found
    }
    val u = url?.takeIf { it.first == lookupKey }?.second
    DisposableEffect(u) {
        if (u == null) onShown(false)
        onDispose { onShown(false) }
    }
    if (u == null) return
    var ready by remember(u) { mutableStateOf(false) }
    LaunchedEffect(ready, u) { onShown(ready) }
    val come by animateFloatAsState(if (ready) 1f else 0f, if (ready) tween(700) else snap(), label = "canvas-behind")
    VideoLoop(u, playing, alpha = (come * strength * mixAlpha).coerceIn(0f, 1f), modifier = modifier) { ready = it }
}
