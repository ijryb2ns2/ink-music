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

    private val _case3D = MutableStateFlow(Store.get("look.case3D") != "off")
    val case3D: StateFlow<Boolean> = _case3D

    fun setCover(l: Look?) {
        val clean = l?.takeIf { it in coverLooks }
        _cover.value = clean
        Store.set("look.cover", clean?.name)
    }

    fun setMarquee(on: Boolean) { _marquee.value = on; Store.set("look.marquee", if (on) "on" else "off") }
    fun setNameSize(s: String) { if (s in SIZES) { _nameSize.value = s; Store.set("look.nameSize", s) } }
    fun setLyricsSize(s: String) { if (s in SIZES) { _lyricsSize.value = s; Store.set("look.lyricsSize", s) } }
    fun setFullScreen(on: Boolean) { _fullScreen.value = on; Store.set("look.fullScreen", if (on) "on" else "off") }
    fun setCase3D(on: Boolean) { _case3D.value = on; Store.set("look.case3D", if (on) "on" else "off") }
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

/**
 * Live 3-band Tone / EQ & Space Reverb preferences, piped straight to Swift's zero-allocation
 * MTAudioProcessingTap DSP (`AudioCrossover.swift`) so listeners can shape sound in real time.
 */
object TonePrefs {
    data class Preset(
        val id: String,
        val label: String,
        val bassDb: Float,
        val midDb: Float,
        val trebleDb: Float,
        val spaceWet: Float,
    )

    val PRESETS = listOf(
        Preset("flat", "flat", 0f, 0f, 0f, 0f),
        Preset("warm", "warm", 3.5f, -1.0f, -2.0f, 0.04f),
        Preset("bass", "bass", 6.0f, 0.0f, 1.0f, 0f),
        Preset("vocal", "vocal", -1.5f, 4.5f, 1.5f, 0.02f),
        Preset("night", "late night", 2.0f, 1.5f, -5.0f, 0f),
    )

    private val _preset = MutableStateFlow(Store.get("tone.preset")?.takeIf { id -> id == "custom" || PRESETS.any { it.id == id } } ?: "flat")
    val preset: StateFlow<String> = _preset

    private val _bassDb = MutableStateFlow(Store.get("tone.bass")?.toFloatOrNull()?.coerceIn(-9f, 9f) ?: 0f)
    val bassDb: StateFlow<Float> = _bassDb

    private val _midDb = MutableStateFlow(Store.get("tone.mid")?.toFloatOrNull()?.coerceIn(-9f, 9f) ?: 0f)
    val midDb: StateFlow<Float> = _midDb

    private val _trebleDb = MutableStateFlow(Store.get("tone.treble")?.toFloatOrNull()?.coerceIn(-9f, 9f) ?: 0f)
    val trebleDb: StateFlow<Float> = _trebleDb

    private val _spaceWet = MutableStateFlow(Store.get("tone.space")?.toFloatOrNull()?.coerceIn(0f, 0.40f) ?: 0f)
    val spaceWet: StateFlow<Float> = _spaceWet

    private var onApply: ((Float, Float, Float, Float) -> Unit)? = null

    fun registerApplier(fn: (Float, Float, Float, Float) -> Unit) {
        onApply = fn
        fn(_bassDb.value, _midDb.value, _trebleDb.value, _spaceWet.value)
    }

    fun applyCurrent() {
        onApply?.invoke(_bassDb.value, _midDb.value, _trebleDb.value, _spaceWet.value)
    }

    fun selectPreset(id: String) {
        val p = PRESETS.firstOrNull { it.id == id } ?: return
        _preset.value = p.id
        _bassDb.value = p.bassDb
        _midDb.value = p.midDb
        _trebleDb.value = p.trebleDb
        _spaceWet.value = p.spaceWet
        save()
        applyCurrent()
    }

    fun setBands(
        bassDb: Float = _bassDb.value,
        midDb: Float = _midDb.value,
        trebleDb: Float = _trebleDb.value,
        spaceWet: Float = _spaceWet.value,
    ) {
        _bassDb.value = bassDb.coerceIn(-9f, 9f)
        _midDb.value = midDb.coerceIn(-9f, 9f)
        _trebleDb.value = trebleDb.coerceIn(-9f, 9f)
        _spaceWet.value = spaceWet.coerceIn(0f, 0.40f)
        val matching = PRESETS.firstOrNull {
            kotlin.math.abs(it.bassDb - _bassDb.value) < 0.05f &&
                kotlin.math.abs(it.midDb - _midDb.value) < 0.05f &&
                kotlin.math.abs(it.trebleDb - _trebleDb.value) < 0.05f &&
                kotlin.math.abs(it.spaceWet - _spaceWet.value) < 0.005f
        }
        _preset.value = matching?.id ?: "custom"
        save()
        applyCurrent()
    }

    fun summary(): String = PRESETS.firstOrNull { it.id == _preset.value }?.label ?: "custom"

    fun isActive(): Boolean =
        kotlin.math.abs(_bassDb.value) > 0.1f ||
            kotlin.math.abs(_midDb.value) > 0.1f ||
            kotlin.math.abs(_trebleDb.value) > 0.1f ||
            _spaceWet.value > 0.005f

    private fun save() {
        Store.set("tone.preset", _preset.value)
        Store.set("tone.bass", _bassDb.value.toString())
        Store.set("tone.mid", _midDb.value.toString())
        Store.set("tone.treble", _trebleDb.value.toString())
        Store.set("tone.space", _spaceWet.value.toString())
    }
}

/**
 * Persistent on/off switches for Ink's interactive & tactile playground features.
 * Every feature can be cleanly disabled without affecting core playback or AutoMix.
 */
object PlayPrefs {
    private val _liveFx = MutableStateFlow(Store.get("play.live_fx") != "off")
    val liveFx: StateFlow<Boolean> = _liveFx
    fun setLiveFx(on: Boolean) {
        _liveFx.value = on
        Store.set("play.live_fx", if (on) "on" else "off")
        if (!on) LiveFx.resetAll()
    }

    private val _turntableBrake = MutableStateFlow(Store.get("play.brake") != "off")
    val turntableBrake: StateFlow<Boolean> = _turntableBrake
    fun setTurntableBrake(on: Boolean) {
        _turntableBrake.value = on
        Store.set("play.brake", if (on) "on" else "off")
    }

    private val _liveWaveform = MutableStateFlow(Store.get("play.waveform") != "off")
    val liveWaveform: StateFlow<Boolean> = _liveWaveform
    fun setLiveWaveform(on: Boolean) {
        _liveWaveform.value = on
        Store.set("play.waveform", if (on) "on" else "off")
    }

    private val _standbyClock = MutableStateFlow(Store.get("play.standby") != "off")
    val standbyClock: StateFlow<Boolean> = _standbyClock
    fun setStandbyClock(on: Boolean) {
        _standbyClock.value = on
        Store.set("play.standby", if (on) "on" else "off")
    }

    private val _receipt = MutableStateFlow(Store.get("play.receipt") != "off")
    val receipt: StateFlow<Boolean> = _receipt
    fun setReceipt(on: Boolean) {
        _receipt.value = on
        Store.set("play.receipt", if (on) "on" else "off")
    }

    const val LYRIC_SCROLL = "scroll"
    const val LYRIC_FLASH = "flash"
    const val LYRIC_CINEMA = "cinema"
    val LYRIC_MODES = listOf(LYRIC_SCROLL, LYRIC_FLASH, LYRIC_CINEMA)

    private val _editorialLyrics = MutableStateFlow(Store.get("play.editorial_lyrics") != "off")
    val editorialLyrics: StateFlow<Boolean> = _editorialLyrics
    fun setEditorialLyrics(on: Boolean) {
        _editorialLyrics.value = on
        Store.set("play.editorial_lyrics", if (on) "on" else "off")
        if (!on) setLyricMode(LYRIC_SCROLL)
    }

    private val _lyricMode = MutableStateFlow(
        if (_editorialLyrics.value) Store.get("play.lyric_mode")?.takeIf { it in LYRIC_MODES } ?: LYRIC_SCROLL
        else LYRIC_SCROLL,
    )
    val lyricMode: StateFlow<String> = _lyricMode
    fun setLyricMode(mode: String) {
        val clean = if (_editorialLyrics.value && mode in LYRIC_MODES) mode else LYRIC_SCROLL
        _lyricMode.value = clean
        Store.set("play.lyric_mode", clean)
    }

    fun cycleLyricMode() {
        val next = LYRIC_MODES[(LYRIC_MODES.indexOf(_lyricMode.value) + 1) % LYRIC_MODES.size]
        setLyricMode(next)
    }

    private val _broadside = MutableStateFlow(Store.get("play.broadside") != "off")
    val broadside: StateFlow<Boolean> = _broadside
    fun setBroadside(on: Boolean) {
        _broadside.value = on
        Store.set("play.broadside", if (on) "on" else "off")
    }

    val POSTER_ART_LOOKS = listOf("clear", "dither", "fluted", "pixels", "mono")
    val POSTER_LAYOUTS = listOf("swiss", "gallery", "obi", "ticket")
    val POSTER_COLOR_MODES = listOf("album", "ink", "paper", "cream", "vermilion", "cobalt", "forest", "oxblood", "ochre", "custom")

    private val _posterArtLook = MutableStateFlow(Store.get("poster.art")?.takeIf { it in POSTER_ART_LOOKS } ?: "dither")
    val posterArtLook: StateFlow<String> = _posterArtLook
    fun setPosterArtLook(look: String) {
        val clean = look.takeIf { it in POSTER_ART_LOOKS } ?: "dither"
        _posterArtLook.value = clean
        Store.set("poster.art", clean)
    }

    private val _posterLayout = MutableStateFlow(Store.get("poster.layout")?.takeIf { it in POSTER_LAYOUTS } ?: "swiss")
    val posterLayout: StateFlow<String> = _posterLayout
    fun setPosterLayout(layout: String) {
        val clean = layout.takeIf { it in POSTER_LAYOUTS } ?: "swiss"
        _posterLayout.value = clean
        Store.set("poster.layout", clean)
    }

    private val _posterColorMode = MutableStateFlow(Store.get("poster.color")?.takeIf { it in POSTER_COLOR_MODES } ?: "album")
    val posterColorMode: StateFlow<String> = _posterColorMode
    fun setPosterColorMode(mode: String) {
        val clean = mode.takeIf { it in POSTER_COLOR_MODES } ?: "album"
        _posterColorMode.value = clean
        Store.set("poster.color", clean)
    }

    private val _posterAlbumDark = MutableStateFlow(Store.get("poster.album_dark") != "off")
    val posterAlbumDark: StateFlow<Boolean> = _posterAlbumDark
    fun setPosterAlbumDark(dark: Boolean) {
        _posterAlbumDark.value = dark
        Store.set("poster.album_dark", if (dark) "on" else "off")
    }

    private val _posterShowTranslation = MutableStateFlow(Store.get("poster.showTrans") != "off")
    val posterShowTranslation: StateFlow<Boolean> = _posterShowTranslation
    fun setPosterShowTranslation(on: Boolean) {
        _posterShowTranslation.value = on
        Store.set("poster.showTrans", if (on) "on" else "off")
    }

    private val _posterCustomHue = MutableStateFlow(Store.get("poster.hue")?.toFloatOrNull()?.coerceIn(0f, 360f) ?: 14f)
    val posterCustomHue: StateFlow<Float> = _posterCustomHue

    private val _posterCustomSat = MutableStateFlow(Store.get("poster.sat")?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.56f)
    val posterCustomSat: StateFlow<Float> = _posterCustomSat

    private val _posterCustomLight = MutableStateFlow(Store.get("poster.light")?.toFloatOrNull()?.coerceIn(0.06f, 0.92f) ?: 0.16f)
    val posterCustomLight: StateFlow<Float> = _posterCustomLight

    fun setPosterCustomColor(hue: Float = _posterCustomHue.value, sat: Float = _posterCustomSat.value, light: Float = _posterCustomLight.value) {
        val h = hue.coerceIn(0f, 360f)
        val s = sat.coerceIn(0f, 1f)
        val l = light.coerceIn(0.06f, 0.92f)
        _posterCustomHue.value = h
        _posterCustomSat.value = s
        _posterCustomLight.value = l
        Store.set("poster.hue", h.toString())
        Store.set("poster.sat", s.toString())
        Store.set("poster.light", l.toString())
    }

    val DESK_FACES = listOf("deck", "grid", "lyric")
    val DESK_BACKDROPS = listOf("fluted", "blur", "dither", "oled")

    private val _deskFace = MutableStateFlow(Store.get("desk.face")?.takeIf { it in DESK_FACES } ?: "deck")
    val deskFace: StateFlow<String> = _deskFace
    fun setDeskFace(face: String) {
        val clean = face.takeIf { it in DESK_FACES } ?: "deck"
        _deskFace.value = clean
        Store.set("desk.face", clean)
    }

    private val _deskBackdrop = MutableStateFlow(Store.get("desk.backdrop")?.takeIf { it in DESK_BACKDROPS } ?: "fluted")
    val deskBackdrop: StateFlow<String> = _deskBackdrop
    fun setDeskBackdrop(backdrop: String) {
        val clean = backdrop.takeIf { it in DESK_BACKDROPS } ?: "fluted"
        _deskBackdrop.value = clean
        Store.set("desk.backdrop", clean)
    }
}

/**
 * Live interactive FX state: Vibe presets (Slowed+Reverb, Nightcore, Tape), XY Filter/Wash pad,
 * Beat-Synced Stutter, independent Key Shift (-6..+6 st), and A-B Practice Loop.
 */
object LiveFx {
    data class Vibe(
        val id: String,
        val label: String,
        val speed: Float,
        val pitchSt: Float,
        val filterNorm: Float,
        val washWet: Float,
    )

    val VIBES = listOf(
        Vibe("normal", "normal", 1.0f, 0f, 0f, 0f),
        Vibe("slowed", "slowed+rev", 0.84f, -2.0f, -0.22f, 0.42f),
        Vibe("nightcore", "nightcore", 1.18f, 2.5f, 0f, 0f),
        Vibe("tape", "tape", 0.97f, -0.5f, -0.18f, 0.14f),
    )

    private val _vibe = MutableStateFlow("normal")
    val vibe: StateFlow<String> = _vibe

    private val _keyShift = MutableStateFlow(0f)
    val keyShift: StateFlow<Float> = _keyShift

    private val _filterNorm = MutableStateFlow(0f)
    val filterNorm: StateFlow<Float> = _filterNorm

    private val _washWet = MutableStateFlow(0f)
    val washWet: StateFlow<Float> = _washWet

    private val _fxHold = MutableStateFlow(false)
    val fxHold: StateFlow<Boolean> = _fxHold

    private val _stutterSubdiv = MutableStateFlow(0)
    val stutterSubdiv: StateFlow<Int> = _stutterSubdiv

    private val _abStartMs = MutableStateFlow<Long?>(null)
    val abStartMs: StateFlow<Long?> = _abStartMs

    private val _abEndMs = MutableStateFlow<Long?>(null)
    val abEndMs: StateFlow<Long?> = _abEndMs

    private var brakeFilterOverride: Float? = null

    private var applier: ((Float, Float, Float, Float, Float, Float) -> Unit)? = null
    private var speedApplier: ((Float) -> Unit)? = null
    private var beatMsProvider: (() -> Double?)? = null

    fun registerApplier(fn: (filterNorm: Float, echoWet: Float, reverbWet: Float, pitchSemitones: Float, stutterMix: Float, stutterSliceMs: Float) -> Unit) {
        applier = fn
        push()
    }

    fun registerSpeedApplier(fn: (Float) -> Unit) {
        speedApplier = fn
    }

    fun registerBeatMsProvider(fn: () -> Double?) {
        beatMsProvider = fn
    }

    fun selectVibe(id: String) {
        val v = VIBES.firstOrNull { it.id == id } ?: return
        _vibe.value = v.id
        _keyShift.value = v.pitchSt
        _filterNorm.value = v.filterNorm
        _washWet.value = v.washWet
        _stutterSubdiv.value = 0
        if (v.id == "slowed" || v.id == "tape") _fxHold.value = true
        else if (v.id == "normal") _fxHold.value = false
        speedApplier?.invoke(v.speed)
        push()
    }

    fun setKeyShift(st: Float) {
        _keyShift.value = st.coerceIn(-6f, 6f)
        if (_vibe.value != "normal") _vibe.value = "custom"
        push()
    }

    fun setXy(filterNorm: Float, washWet: Float) {
        _filterNorm.value = filterNorm.coerceIn(-1f, 1f)
        _washWet.value = washWet.coerceIn(0f, 1f)
        push()
    }

    fun setHold(hold: Boolean) {
        _fxHold.value = hold
        if (!hold && _vibe.value == "normal") {
            _filterNorm.value = 0f
            _washWet.value = 0f
            push()
        }
    }

    fun setStutter(subdiv: Int) {
        _stutterSubdiv.value = subdiv
        push()
    }

    fun setBrakeFilter(filter: Float?) {
        brakeFilterOverride = filter
        push()
    }

    fun tapAb(posMs: Long) {
        val a = _abStartMs.value
        val b = _abEndMs.value
        when {
            a == null -> {
                _abStartMs.value = posMs.coerceAtLeast(0L)
                _abEndMs.value = null
            }
            b == null -> {
                if (posMs > a + 500L) _abEndMs.value = posMs
                else {
                    _abStartMs.value = posMs.coerceAtLeast(0L)
                }
            }
            else -> {
                _abStartMs.value = null
                _abEndMs.value = null
            }
        }
    }

    fun clearAbLoop() {
        _abStartMs.value = null
        _abEndMs.value = null
    }

    fun resetAll() {
        _vibe.value = "normal"
        _keyShift.value = 0f
        _filterNorm.value = 0f
        _washWet.value = 0f
        _fxHold.value = false
        _stutterSubdiv.value = 0
        brakeFilterOverride = null
        clearAbLoop()
        speedApplier?.invoke(1f)
        push()
    }

    fun isActive(): Boolean =
        _vibe.value != "normal" ||
            kotlin.math.abs(_keyShift.value) > 0.05f ||
            kotlin.math.abs(_filterNorm.value) > 0.03f ||
            _washWet.value > 0.03f ||
            _stutterSubdiv.value > 0 ||
            (_abStartMs.value != null && _abEndMs.value != null)

    fun summary(): String {
        val v = VIBES.firstOrNull { it.id == _vibe.value }
        return when {
            v != null && v.id != "normal" -> v.label
            kotlin.math.abs(_keyShift.value) > 0.05f -> {
                val st = kotlin.math.round(_keyShift.value * 2f) / 2f
                "key ${if (st > 0) "+" else ""}$st"
            }
            _abStartMs.value != null && _abEndMs.value != null -> "a-b loop"
            isActive() -> "fx on"
            else -> "fx"
        }
    }

    private fun push() {
        val f = brakeFilterOverride ?: _filterNorm.value
        val w = _washWet.value.coerceIn(0f, 1f)
        val echoWet = (w * 0.48f).coerceIn(0f, 0.55f)
        val revWet = (w * 0.65f).coerceIn(0f, 0.70f)
        val subdiv = _stutterSubdiv.value
        val beatMs = (beatMsProvider?.invoke() ?: 500.0).coerceIn(300.0, 900.0)
        val sliceMs = when (subdiv) {
            2 -> (beatMs * 0.50).toFloat()
            4 -> (beatMs * 0.25).toFloat()
            8 -> (beatMs * 0.125).toFloat()
            else -> 250f
        }
        applier?.invoke(f, echoWet, revWet, _keyShift.value, if (subdiv > 0) 1f else 0f, sliceMs)
    }
}

