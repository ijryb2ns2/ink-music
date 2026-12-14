package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Motion level (as Android's Moves): full (word-by-word fade, cascades, soft bars), or less (snap cleanly, lighter
 * on battery and gentle for motion sensitivity).
 */
object Moves {
    const val FULL = "full"
    const val LESS = "less"

    private val _chosen = MutableStateFlow(Store.get("motion")?.takeIf { it == FULL || it == LESS } ?: FULL)
    val chosen: StateFlow<String> = _chosen

    private val _less = MutableStateFlow(_chosen.value == LESS)
    val less: StateFlow<Boolean> = _less

    fun set(choice: String) {
        val c = if (choice == LESS) LESS else FULL
        _chosen.value = c
        _less.value = c == LESS
        Store.set("motion", c)
    }
}

/**
 * Player typography & layout look preferences (as Android's LookPage): cover effect, artist marquee moving vs still
 * & size, lyrics size, and full-screen mode over status/home indicator space.
 */
object PlayerLook {
    val SIZES = listOf("small", "medium", "large")

    private val _cover = MutableStateFlow(
        Store.get("look.cover")?.let { n -> runCatching { Look.valueOf(n) }.getOrNull() }?.takeIf { it != Look.PLAIN && it != Look.AS_IS },
    )
    val cover: StateFlow<Look?> = _cover
    val coverLooks = listOf(Look.BLUR, Look.FLUTED, Look.PIXELS, Look.DITHER)

    private val _marquee = MutableStateFlow(Store.get("look.marquee") != "off")
    val marquee: StateFlow<Boolean> = _marquee

    private val _nameSize = MutableStateFlow(Store.get("look.nameSize")?.takeIf { it in SIZES } ?: "medium")
    val nameSize: StateFlow<String> = _nameSize

    private val _lyricsSize = MutableStateFlow(Store.get("look.lyricsSize")?.takeIf { it in SIZES } ?: "medium")
    val lyricsSize: StateFlow<String> = _lyricsSize

    private val _fullScreen = MutableStateFlow(Store.get("look.fullScreen") == "on")
    val fullScreen: StateFlow<Boolean> = _fullScreen

    fun setCover(l: Look?) {
        val clean = l?.takeIf { it in coverLooks }
        _cover.value = clean
        Store.set("look.cover", clean?.name)
    }

    fun setMarquee(on: Boolean) { _marquee.value = on; Store.set("look.marquee", if (on) "on" else "off") }
    fun setNameSize(s: String) { if (s in SIZES) { _nameSize.value = s; Store.set("look.nameSize", s) } }
    fun setLyricsSize(s: String) { if (s in SIZES) { _lyricsSize.value = s; Store.set("look.lyricsSize", s) } }
    fun setFullScreen(on: Boolean) { _fullScreen.value = on; Store.set("look.fullScreen", if (on) "on" else "off") }
}

interface FullScreenDriver {
    fun setFullScreen(hidden: Boolean)
}

/** Syncs full-screen player state to the SwiftUI WindowGroup so status bar & home indicator hide cleanly. */
object FullScreenBridge {
    var driver: FullScreenDriver? = null
    private var current = false
    fun set(hidden: Boolean) {
        if (current == hidden) return
        current = hidden
        driver?.setFullScreen(hidden)
    }
}

/**
 * Audio & source preferences (as Android's Sound & Music settings): server stream quality, soft pause/resume fade,
 * YouTube Music history reporting, and songs-only mode (hide music videos).
 */
object SoundPrefs {
    val QUALITY_WORDS = listOf("original", "high", "data saver")

    private val _quality = MutableStateFlow(Store.get("sound.quality")?.toIntOrNull()?.coerceIn(0, 2) ?: 0)
    val quality: StateFlow<Int> = _quality

    private val _softPause = MutableStateFlow(Store.get("sound.softPause") != "off")
    val softPause: StateFlow<Boolean> = _softPause

    private val _tellYoutube = MutableStateFlow(Store.get("youtube.tell") != "off")
    val tellYoutube: StateFlow<Boolean> = _tellYoutube

    private val _songsOnly = MutableStateFlow(Store.get("youtube.songsOnly") == "on")
    val songsOnly: StateFlow<Boolean> = _songsOnly

    private val _preferAlbumVersion = MutableStateFlow(Store.get("youtube.albumVersion") != "off")
    val preferAlbumVersion: StateFlow<Boolean> = _preferAlbumVersion

    private val _avoidCoversAndAi = MutableStateFlow(Store.get("youtube.avoidCoversAi") != "off")
    val avoidCoversAndAi: StateFlow<Boolean> = _avoidCoversAndAi

    private val _stealthStreams = MutableStateFlow(Store.get("youtube.stealthStreams") == "on")
    val stealthStreams: StateFlow<Boolean> = _stealthStreams

    private val _safeOfflineDownloads = MutableStateFlow(Store.get("offline.safeDownload") != "off")
    val safeOfflineDownloads: StateFlow<Boolean> = _safeOfflineDownloads

    fun setQuality(q: Int) { val v = q.coerceIn(0, 2); _quality.value = v; Store.set("sound.quality", v.toString()) }
    fun setSoftPause(on: Boolean) { _softPause.value = on; Store.set("sound.softPause", if (on) "on" else "off") }
    fun setTellYoutube(on: Boolean) { _tellYoutube.value = on; Store.set("youtube.tell", if (on) "on" else "off") }
    fun setSongsOnly(on: Boolean) { _songsOnly.value = on; Store.set("youtube.songsOnly", if (on) "on" else "off") }
    fun setPreferAlbumVersion(on: Boolean) { _preferAlbumVersion.value = on; Store.set("youtube.albumVersion", if (on) "on" else "off") }
    fun setAvoidCoversAndAi(on: Boolean) { _avoidCoversAndAi.value = on; Store.set("youtube.avoidCoversAi", if (on) "on" else "off") }
    fun setStealthStreams(on: Boolean) { _stealthStreams.value = on; Store.set("youtube.stealthStreams", if (on) "on" else "off") }
    fun setSafeOfflineDownloads(on: Boolean) { _safeOfflineDownloads.value = on; Store.set("offline.safeDownload", if (on) "on" else "off") }
}

/**
 * Listening behavior preferences (as Android's Listening settings): private listening (keeps nothing, tells no
 * scrobbler/YouTube), and Skip the Talking (SponsorBlock music_offtopic segment skipping).
 */
object ListeningPrefs {
    private val _privateOn = MutableStateFlow(Store.get("listening.private") == "on")
    val privateOn: StateFlow<Boolean> = _privateOn

    private val _skipTalking = MutableStateFlow(Store.get("listening.skipTalking") != "off")
    val skipTalking: StateFlow<Boolean> = _skipTalking

    fun setPrivate(on: Boolean) { _privateOn.value = on; Store.set("listening.private", if (on) "on" else "off") }
    fun setSkipTalking(on: Boolean) { _skipTalking.value = on; Store.set("listening.skipTalking", if (on) "on" else "off") }
}

/**
 * Blocked artists & songs (as Android's Blocked): excluded from similar/radio queues and search suggestions, and
 * manageable directly in Listening settings.
 */
object Blocked {
    data class BlockedSong(val id: String, val title: String, val artist: String)
    data class State(val artists: List<String> = emptyList(), val songs: List<BlockedSong> = emptyList())

    private val file get() = File(Here.dir, "blocked.json")
    private val _kept = MutableStateFlow(State())
    val kept: StateFlow<State> = _kept
    private var loaded = false

    fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val o = JSONObject(file.readText())
            val aa = o.optJSONArray("artists")
            val artists = if (aa == null) emptyList() else (0 until aa.length()).mapNotNull { aa.optString(it).takeIf { s -> s.isNotBlank() } }
            val sa = o.optJSONArray("songs")
            val songs = if (sa == null) emptyList() else (0 until sa.length()).mapNotNull { i ->
                sa.optJSONObject(i)?.let { s ->
                    val id = s.optString("id"); val t = s.optString("title"); val a = s.optString("artist")
                    if (id.isNotBlank() && t.isNotBlank()) BlockedSong(id, t, a) else null
                }
            }
            _kept.value = State(artists, songs)
        }
    }

    private fun save(s: State) {
        _kept.value = s
        val o = JSONObject()
        val aa = JSONArray(); s.artists.forEach { aa.put(it) }; o.put("artists", aa)
        val sa = JSONArray(); s.songs.forEach { sa.put(JSONObject().put("id", it.id).put("title", it.title).put("artist", it.artist)) }; o.put("songs", sa)
        Keep.write(file, o.toString())
    }

    fun isBlocked(s: Song): Boolean {
        load()
        val st = _kept.value
        if (st.songs.any { it.id == s.id }) return true
        val folded = s.artist.split(", ", " & ", " feat. ").map { Search.fold(it) }
        return st.artists.any { Search.fold(it) in folded }
    }

    fun blockArtist(name: String) {
        load()
        val clean = name.trim().takeIf { it.isNotEmpty() } ?: return
        val cur = _kept.value
        if (cur.artists.any { Search.fold(it) == Search.fold(clean) }) return
        save(cur.copy(artists = cur.artists + clean))
    }

    fun unblockArtist(name: String) {
        load()
        val f = Search.fold(name)
        save(_kept.value.copy(artists = _kept.value.artists.filterNot { Search.fold(it) == f }))
    }

    fun blockSong(s: Song) {
        load()
        val cur = _kept.value
        if (cur.songs.any { it.id == s.id }) return
        save(cur.copy(songs = cur.songs + BlockedSong(s.id, s.title, s.artist)))
    }

    fun unblockSong(b: BlockedSong) {
        load()
        save(_kept.value.copy(songs = _kept.value.songs.filterNot { it.id == b.id }))
    }
}

/**
 * Visible places & Just Your Music filter (as Android's JustYours & Places): choose which places appear in the pager
 * and menu, or restrict to your own server & library only.
 */
object PlaceFilter {
    val ALL = listOf("listen", "ink", "albums", "radio", "podcasts", "lists", "download")
    private val YOURS = setOf("listen", "albums", "lists", "download")
    private val ONLINE = setOf("ink", "radio", "podcasts")

    private val _justYours = MutableStateFlow(Store.get("music.justYours") == "on")
    val justYours: StateFlow<Boolean> = _justYours

    private val _hidden = MutableStateFlow(
        Store.get("places.hidden")?.lines()?.map { it.trim() }?.filter { it in ALL }?.toSet() ?: emptySet(),
    )
    val hidden: StateFlow<Set<String>> = _hidden

    fun visiblePlaces(): List<String> = ALL.filter { it !in _hidden.value }.ifEmpty { listOf("listen") }

    fun show(place: String, on: Boolean) {
        val next = if (on) _hidden.value - place else _hidden.value + place
        if (YOURS.all { it in next }) return
        _hidden.value = next
        Store.set("places.hidden", next.joinToString("\n"))
    }

    fun setJustYours(on: Boolean) {
        _justYours.value = on
        Store.set("music.justYours", if (on) "on" else "off")
        if (on) {
            val next = _hidden.value + ONLINE
            _hidden.value = next
            Store.set("places.hidden", next.joinToString("\n"))
        } else {
            val next = _hidden.value - ONLINE
            _hidden.value = next
            Store.set("places.hidden", next.joinToString("\n"))
        }
    }
}
