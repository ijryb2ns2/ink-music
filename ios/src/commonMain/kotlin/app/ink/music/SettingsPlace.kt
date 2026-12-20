package app.ink.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** Collapsible setting rows (as Android's SettingRows): one row per setting, its current value lit at the right. */
private class Opened(initial: String? = null) {
    var name by mutableStateOf(initial)
}

@Composable
private fun rememberOpened(initial: String? = null) = remember { Opened(initial) }

@Composable
private fun SettingRow(name: String, said: String, opened: Opened, why: String? = null, content: @Composable () -> Unit) {
    val open = opened.name == name
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { opened.name = if (open) null else name })
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(name, style = headline(18.sp), modifier = Modifier.padding(end = 16.dp))
            BasicText(
                said,
                style = pixel(13.sp, if (open) Ink.dim else Ink.ink).copy(textAlign = TextAlign.End),
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
        }
        AnimatedVisibility(
            open,
            enter = expandVertically(tween(Motion.ENTER, easing = Motion.expo)) + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = shrinkVertically(tween(Motion.EXIT, easing = Motion.expo)) + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
                why?.let { BasicText(it, style = pixel(12.sp, Ink.mid)); Spacer(Modifier.height(10.dp)) }
                content()
            }
        }
    }
}

@Composable
private fun RowsEnd() = Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))

@Composable
private fun Pick(words: List<Pair<String, Boolean>>, pick: (Int) -> Unit) {
    FlowRow {
        words.forEachIndexed { i, (w, lit) ->
            Word(w, pixel(14.sp, if (lit) Ink.ink else Ink.dim), Modifier.padding(end = 22.dp, bottom = 4.dp), touch = 8.dp) { pick(i) }
        }
    }
}

@Composable
private fun PickLabel(text: String) {
    Spacer(Modifier.height(10.dp))
    BasicText(text, style = pixel(12.sp, Ink.mid))
    Spacer(Modifier.height(4.dp))
}

/**
 * Settings, as the phone's: INK MUSIC big, then five words, each opening its page, how things stand said dim under
 * it: your music (where it comes from), the look, sound, listening, about. `part` is one of those pages.
 */
@Composable
fun SettingsPage(part: String?, onClose: () -> Unit) {
    val opened = remember(part) { nowMs() }
    val title = when (part) { "music" -> "YOUR MUSIC"; "look" -> "THE LOOK"; "sound" -> "SOUND"; "offline" -> "OFFLINE"; "listening" -> "LISTENING"; "about" -> "ABOUT"; else -> "INK MUSIC" }
    val now by Sound.now.collectAsState()
    var showReceipt by remember { mutableStateOf(false) }
    var showBroadside by remember { mutableStateOf(false) }
    PageOver(onClose) { top ->
        Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top, bottom = (if (now != null) 120.dp else 30.dp) + 40.dp),
        ) {
            item {
                Column(Modifier.widthIn(max = 760.dp).fillMaxWidth()) {
                    BasicText(title, style = headline(52.sp), modifier = Modifier.cascade(0, opened))
                    if (part == null) {
                        BasicText("version ${appVersion()}", style = pixel(12.sp, Ink.mid))
                        Spacer(Modifier.height(34.dp))
                        SettingsIndex(opened)
                    } else Spacer(Modifier.height(26.dp))
                    when (part) {
                        "music" -> MusicPart(opened)
                        "look" -> LookPart(opened)
                        "sound" -> SoundPart(opened)
                        "offline" -> OfflinePart(opened)
                        "listening" -> ListeningPart(opened, onPrintReceipt = { showReceipt = true }, onOpenBroadside = { showBroadside = true })
                        "about" -> AboutPart(opened)
                    }
                }
            }
        }
        if (showReceipt) {
            ListeningReceiptSheet { showReceipt = false }
        }
        if (showBroadside) {
            BroadsideSheet(initialSong = now?.song) { showBroadside = false }
        }
        }
    }
}

@Composable
private fun SettingsIndex(opened: Long) {
    val account by Server.account.collectAsState()
    val who by Tube.who.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    val peers by Together.peers.collectAsState()
    val look by Looks.on.collectAsState()
    val coverLook by PlayerLook.cover.collectAsState()
    val movingOn by Moving.on.collectAsState()
    val canvasOn by Moving.canvasOn.collectAsState()
    val lockScreenArt by Moving.lockScreen.collectAsState()
    val lessMotion by Moves.less.collectAsState()
    val transMode by Lyrics.transMode.collectAsState()
    val quality by SoundPrefs.quality.collectAsState()
    val softPause by SoundPrefs.softPause.collectAsState()
    val avoidCoverAi by SoundPrefs.avoidCoversAndAi.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val mixBeatMonitor by Automix.beatMonitor.collectAsState()
    val radio by Sound.radio.collectAsState()
    val keptSongs by Offline.songs.collectAsState()
    val keptBytes by Offline.bytes.collectAsState()
    val keepLovedMode by KeepLoved.mode.collectAsState()
    val lyrics by Lyrics.on.collectAsState()
    val privateOn by ListeningPrefs.privateOn.collectAsState()
    val skipTalking by ListeningPrefs.skipTalking.collectAsState()
    val lb by ListenBrainz.account.collectAsState()
    @Composable
    fun Entry(word: String, said: String, part: String, order: Int) {
        Column(
            Modifier.fillMaxWidth().cascade(order, opened)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Pages.open(Page.SettingsPart(part)) })
                .padding(vertical = 12.dp),
        ) {
            BasicText(word, style = headline(40.sp))
            Spacer(Modifier.height(4.dp))
            BasicText(said, style = pixel(12.sp, Ink.mid), maxLines = 2)
        }
    }
    Entry(
        "YOUR MUSIC",
        listOfNotNull(
            account?.let { it.base.substringAfter("://").substringBefore('/').lowercase() },
            if (justYours) "just your music" else if (who != null) "youtube music, signed in" else "youtube music",
            peers.firstOrNull()?.let { "paired with " + it.name.removePrefix("ink music on ").lowercase() },
        ).joinToString(" · "),
        "music",
        1,
    )
    Entry(
        "THE LOOK",
        listOfNotNull(
            look.word,
            coverLook?.let { "cover ${it.word}" },
            if (movingOn && canvasOn) "canvas" else if (movingOn) "moving art" else "still covers",
            if (lockScreenArt) "lock screen" else null,
            if (!mixBeatMonitor) "beat/key hidden" else null,
            if (transMode != Lyrics.TRANS_OFF) "trans ($transMode)" else null,
            if (lessMotion) "moving less" else null,
        ).joinToString(" · "),
        "look",
        2,
    )
    Entry(
        "SOUND",
        listOfNotNull(
            SoundPrefs.QUALITY_WORDS.getOrNull(quality),
            if (softPause) "soft pause" else null,
            mixMode.takeIf { it != Automix.OFF },
            if (radio) "radio" else null,
            if (avoidCoverAi) "no covers/ai" else null,
        ).joinToString(" · "),
        "sound",
        3,
    )
    Entry(
        "OFFLINE",
        listOfNotNull(
            if (keptSongs.isEmpty()) "none yet" else "${keptSongs.size} ${if (keptSongs.size == 1) "song" else "songs"} · ${LoveKeeping.said(keptBytes).removePrefix("about ")}",
            if (keepLovedMode != LoveKeeping.OFF) "keeping loved ($keepLovedMode)" else "auto-keep off",
        ).joinToString(" · "),
        "offline",
        4,
    )
    Entry(
        "LISTENING",
        listOfNotNull(
            if (lyrics) "lyrics on" else "lyrics off",
            if (privateOn) "private" else null,
            if (skipTalking) "skip talking" else null,
            if (lb != null) "listenbrainz on" else null,
        ).joinToString(" · "),
        "listening",
        5,
    )
    Entry("ABOUT", "version ${appVersion()} · what leaves this device · free and open", "about", 6)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MusicPart(opened: Long) {
    val account by Server.account.collectAsState()
    val peers by Together.peers.collectAsState()
    val said by Together.said.collectAsState()
    val who by Tube.who.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    val hidden by PlaceFilter.hidden.collectAsState()
    val tellYoutube by SoundPrefs.tellYoutube.collectAsState()
    val preferAlbum by SoundPrefs.preferAlbumVersion.collectAsState()
    val stealthStreams by SoundPrefs.stealthStreams.collectAsState()
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var serverChecking by remember { mutableStateOf<String?>(null) }
    var tubeReading by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var serverSaid by remember { mutableStateOf<String?>(null) }
    var tubeSaid by remember { mutableStateOf<String?>(null) }
    val haptic = LocalHapticFeedback.current
    val rowOpen = rememberOpened()

    Column(Modifier.cascade(1, opened)) {
        val a = account
        SettingRow(
            "YOUR SERVER",
            a?.base?.substringAfter("://")?.substringBefore('/')?.lowercase() ?: "sign in",
            rowOpen,
            if (a == null) "navidrome, or any subsonic server: your whole library, streamed from home" else null,
        ) {
            if (a != null) {
                Column(
                    Modifier.combinedClickable(
                        remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); Server.signOut() },
                        onClick = {
                            serverChecking = "checking"
                            scope.launch {
                                serverChecking = if (Server.ping()) "connected" else "couldn't reach it"
                            }
                        },
                    ),
                ) {
                    BasicText(a.base.substringAfter("://"), style = pixel(13.sp))
                    BasicText(a.user + (serverChecking?.let { "   $it" } ?: ""), style = pixel(12.sp, Ink.mid))
                    Spacer(Modifier.height(4.dp))
                    BasicText("tap checks it   hold signs out", style = pixel(12.sp, Ink.mid))
                }
            } else {
                Field("address", address, { address = it }, type = KeyboardType.Uri)
                Field("name", user, { user = it })
                Field("password", password, { password = it }, secret = true, type = KeyboardType.Password)
                Word(if (serverSaid == "signing in") "signing in" else "sign in >", pixel(14.sp, if (serverSaid == "signing in") Ink.dim else Ink.ink), touch = 8.dp) {
                    if (serverSaid == "signing in") return@Word
                    serverSaid = "signing in"
                    scope.launch {
                        serverSaid = runCatching { Server.signIn(address, user, password) }.exceptionOrNull()?.let { "couldn't: ${it.message.orEmpty().lowercase()}" }
                    }
                }
                serverSaid?.takeIf { it != "signing in" }?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 6.dp)) }
            }
        }

        SettingRow(
            "JUST YOUR MUSIC",
            if (justYours) "on" else "off",
            rowOpen,
            "only your own server and library: no youtube music shelves, no radio, no critics' picks or podcasts",
        ) {
            Pick(listOf("everything" to !justYours, "just your music" to justYours)) { PlaceFilter.setJustYours(it == 1) }
        }

        val shownCount = PlaceFilter.ALL.count { it !in hidden }
        SettingRow(
            "PLACES",
            if (hidden.isEmpty()) "all" else "$shownCount of ${PlaceFilter.ALL.size}",
            rowOpen,
            "the places in the menu and swipe pager; lit is shown, tap hides or shows one",
        ) {
            Pick(PlaceFilter.ALL.map { it to (it !in hidden) }) { i -> PlaceFilter.show(PlaceFilter.ALL[i], PlaceFilter.ALL[i] in hidden) }
        }

        val w = who
        SettingRow(
            "YOUTUBE MUSIC",
            w?.name?.lowercase() ?: "sign in",
            rowOpen,
            if (w == null) "sign in here, or pair a computer signed in to youtube music, and it comes across" else null,
        ) {
            if (w != null) {
                Column(
                    Modifier.combinedClickable(
                        remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); Tube.signOut() },
                        onClick = {
                            if (tubeReading) return@combinedClickable
                            tubeReading = true
                            scope.launch { Here.off { Tube.refreshLibrary() }; tubeReading = false }
                        },
                    ),
                ) {
                    BasicText(listOf(w.name, w.handle).filter { it.isNotEmpty() }.joinToString("   ").lowercase(), style = pixel(13.sp))
                    val summary = if (tubeReading) "reading your library"
                    else tubeLib?.let { "${it.lists.size} playlists   ${it.liked.size} liked   ${it.mixes.size} mixes" }
                        ?: "your mixes, liked songs and playlists on listen; premium's 256k"
                    BasicText(summary, style = pixel(12.sp, Ink.mid))
                    Spacer(Modifier.height(4.dp))
                    BasicText("tap reads it again   hold signs out", style = pixel(12.sp, Ink.mid))
                }
                PickLabel("youtube songs you play here, in your history there")
                Pick(listOf("tell youtube" to tellYoutube, "don't" to !tellYoutube)) { SoundPrefs.setTellYoutube(it == 0) }
                PickLabel("auto album version (square cover + official audio over music videos)")
                Pick(listOf("album version" to preferAlbum, "keep as listed" to !preferAlbum)) { SoundPrefs.setPreferAlbumVersion(it == 0) }
                PickLabel("account safety (anonymous audio keeps streaming traffic off your google account; falls back for uploads)")
                Pick(listOf("signed-in (256k)" to !stealthStreams, "anonymous (safer)" to stealthStreams)) { SoundPrefs.setStealthStreams(it == 1) }
            } else {
                Word(if (tubeSaid == "signing in") "signing in" else "sign in to youtube music >", pixel(14.sp, if (tubeSaid == "signing in") Ink.dim else Ink.ink), touch = 8.dp) {
                    if (tubeSaid == "signing in") return@Word
                    tubeSaid = "signing in"
                    scope.launch {
                        val auth = runCatching { youtubeSignIn() }.getOrNull()
                        if (auth != null) {
                            Here.off { Tube.take(auth) }
                            tubeSaid = if (Tube.who.value == null) "youtube music didn't take it. try again" else null
                        } else tubeSaid = "not signed in. try again"
                    }
                }
                tubeSaid?.takeIf { it != "signing in" }?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 6.dp)) }
            }
        }

        SettingRow(
            "YOUR COMPUTER",
            if (peers.isEmpty()) "pair one" else peers.joinToString(", ") { it.name.removePrefix("ink music on ").lowercase() },
            rowOpen,
            if (peers.isEmpty()) "paired, the two keep in step on your wifi: what you've heard, your podcasts, your sign-ins, spotify canvas, what's playing"
            else said ?: "in step on this wifi",
        ) {
            peers.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 8.dp)) {
                    Column(Modifier.weight(1f)) {
                        BasicText(p.name.removePrefix("ink music on ").lowercase(), style = pixel(13.sp))
                        if (p.seen > 0) BasicText("last in step " + Moment.since(p.seen), style = pixel(12.sp, Ink.mid))
                    }
                    Word("forget", pixel(13.sp, Ink.mid), touch = 8.dp) { Together.forget(p.id) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                if (peers.isNotEmpty()) Word(if (syncing) "keeping in step" else "in step now", pixel(14.sp, if (syncing) Ink.mid else Ink.ink), touch = 8.dp) {
                    if (syncing) return@Word
                    syncing = true
                    scope.launch { Together.now(); syncing = false }
                }
                Word("pair a computer >", pixel(14.sp, if (peers.isEmpty()) Ink.ink else Ink.mid), touch = 8.dp) { Pages.pairing = true }
            }
        }
        RowsEnd()
    }
}

@Composable
private fun LookPart(opened: Long) {
    val look by Looks.on.collectAsState()
    val coverLook by PlayerLook.cover.collectAsState()
    val marquee by PlayerLook.marquee.collectAsState()
    val nameSize by PlayerLook.nameSize.collectAsState()
    val fullScreen by PlayerLook.fullScreen.collectAsState()
    val case3D by PlayerLook.case3D.collectAsState()
    val lyricsSize by PlayerLook.lyricsSize.collectAsState()
    val transMode by Lyrics.transMode.collectAsState()
    val aiProvider by AiLyricist.provider.collectAsState()
    val aiKey by AiLyricist.apiKey.collectAsState()
    val aiModel by AiLyricist.model.collectAsState()
    val aiBase by AiLyricist.baseUrl.collectAsState()
    val aiPrefer by AiLyricist.preferAi.collectAsState()
    val movingOn by Moving.on.collectAsState()
    val canvasOn by Moving.canvasOn.collectAsState()
    val artistVideo by Moving.artistVideo.collectAsState()
    val artistDither by Moving.artistDither.collectAsState()
    val lockScreenArt by Moving.lockScreen.collectAsState()
    val motionChoice by Moves.chosen.collectAsState()
    val beatMonitor by Automix.beatMonitor.collectAsState()
    val liveWaveform by PlayPrefs.liveWaveform.collectAsState()
    val standbyClock by PlayPrefs.standbyClock.collectAsState()
    val editorialLyrics by PlayPrefs.editorialLyrics.collectAsState()
    val lyricMode by PlayPrefs.lyricMode.collectAsState()
    val scope = rememberCoroutineScope()
    val rowOpen = rememberOpened("BEHIND THE PLAYER")

    Column(Modifier.cascade(1, opened)) {
        SettingRow("BEHIND THE PLAYER", look.word, rowOpen, "the cover in an effect, across the whole player") {
            Pick(Look.entries.map { it.word to (it == look) }) { i -> Looks.set(Look.entries[i]) }
        }
        val covers = listOf<Look?>(null) + PlayerLook.coverLooks
        SettingRow("THE COVER", coverLook?.word ?: "clear", rowOpen, "the album cover on the player") {
            Pick(covers.map { (it?.word ?: "clear") to (it == coverLook) }) { i -> PlayerLook.setCover(covers[i]) }
        }
        SettingRow(
            "3D ALBUM CASE",
            if (case3D) "on" else "off",
            rowOpen,
            "4-face touch-rotatable physical jewel case / sleeve on the player (front, obi spine, tracklist, spinning disc)",
        ) {
            Pick(listOf("on" to case3D, "off" to !case3D)) { PlayerLook.setCase3D(it == 0) }
        }
        SettingRow("MOVING COVERS", if (movingOn) "on" else "off", rowOpen, "animated album sleeves on the player and record pages (apple music motion artwork, silent)") {
            Pick(listOf("on" to movingOn, "off" to !movingOn)) { Moving.set(on = it == 0) }
        }
        SettingRow("CANVAS BEHIND PLAYER", if (!movingOn) "moving art off" else if (canvasOn) "on" else "off", rowOpen,
            "looping video behind the player (spotify canvas when paired, else apple music motion artwork)") {
            Pick(listOf("on" to canvasOn, "off" to !canvasOn)) { Moving.set(canvasOn = it == 0, on = if (it == 0) true else movingOn) }
        }
        SettingRow("LOCK SCREEN ART", if (lockScreenArt) "on" else "off", rowOpen,
            "animated album art on your iOS 26+ lock screen, even when moving covers or canvas behind player are off") {
            Pick(listOf("on" to lockScreenArt, "off" to !lockScreenArt)) { Moving.set(lockScreen = it == 0) }
        }
        val artistChoice = when {
            artistDither -> "dither"
            artistVideo && movingOn -> "video"
            else -> "photo"
        }
        SettingRow("ARTIST PAGES", artistChoice, rowOpen, "clear photo, moving clip over clear photo, or classic dither dots") {
            Pick(listOf(
                "video" to (artistChoice == "video"),
                "photo" to (artistChoice == "photo"),
                "dither" to (artistChoice == "dither"),
            )) { i ->
                when (i) {
                    0 -> Moving.set(artistVideo = true, artistDither = false, on = true)
                    1 -> Moving.set(artistVideo = false, artistDither = false)
                    else -> Moving.set(artistVideo = false, artistDither = true)
                }
            }
        }
        SettingRow("THE NAME", "${if (marquee) "moving" else "still"} · $nameSize", rowOpen, "the artist's name along the player's foot") {
            Pick(listOf("moving" to marquee, "still" to !marquee)) { PlayerLook.setMarquee(it == 0) }
            PickLabel("its size")
            Pick(PlayerLook.SIZES.map { it to (it == nameSize) }) { PlayerLook.setNameSize(PlayerLook.SIZES[it]) }
        }
        SettingRow("FULL SCREEN", if (fullScreen) "on" else "off", rowOpen, "the player edge-to-edge over status and home indicator space") {
            Pick(listOf("on" to fullScreen, "off" to !fullScreen)) { PlayerLook.setFullScreen(it == 0) }
        }
        SettingRow(
            "AUTOMIX BEAT & KEY",
            if (beatMonitor) "shown" else "hidden",
            rowOpen,
            "live bpm, 4-beat squares and camelot key monitor above the player scrubber when automix is on",
        ) {
            Pick(listOf("shown" to beatMonitor, "hidden" to !beatMonitor)) { Automix.setBeatMonitor(it == 0) }
        }
        SettingRow(
            "LIVE WAVEFORM",
            if (liveWaveform) "on" else "off",
            rowOpen,
            "real-time 1px pixel audio envelope meter above the player scrubber driven by the live audio tap",
        ) {
            Pick(listOf("on" to liveWaveform, "off" to !liveWaveform)) { PlayPrefs.setLiveWaveform(it == 0) }
        }
        SettingRow(
            "STANDBY DESK CLOCK",
            if (standbyClock) "on" else "off",
            rowOpen,
            "full-screen oled desk clock with a spinning vinyl record sleeve, live lyric & bpm/key readout in the player",
        ) {
            Pick(listOf("on" to standbyClock, "off" to !standbyClock)) { PlayPrefs.setStandbyClock(it == 0) }
        }
        SettingRow(
            "EDITORIAL LYRICS",
            if (!editorialLyrics) "off" else lyricMode,
            rowOpen,
            "adds word flash (72sp kinetic word-by-word) and cinema subtitle (16mm grain letterbox) lyric modes in the player",
        ) {
            Pick(listOf("on" to editorialLyrics, "off" to !editorialLyrics)) { PlayPrefs.setEditorialLyrics(it == 0) }
            if (editorialLyrics) {
                PickLabel("default lyric style")
                Pick(PlayPrefs.LYRIC_MODES.map { it to (it == lyricMode) }) { PlayPrefs.setLyricMode(PlayPrefs.LYRIC_MODES[it]) }
            }
        }
        SettingRow("LYRICS SIZE", lyricsSize, rowOpen, "how big the sung lines are on the player") {
            Pick(PlayerLook.SIZES.map { it to (it == lyricsSize) }) { PlayerLook.setLyricsSize(PlayerLook.SIZES[it]) }
        }
        SettingRow(
            "LYRICS TRANSLATION",
            transMode,
            rowOpen,
            "traditional chinese under sung lines: human translations (netease / qq music), whole-song ai lyricist (if set), or upgraded on-device apple translation",
        ) {
            Pick(Lyrics.TRANS_MODES.map { it to (it == transMode) }) { Lyrics.setTransMode(Lyrics.TRANS_MODES[it]) }
            Spacer(Modifier.height(10.dp))
            var cacheNote by remember { mutableStateOf<String?>(null) }
            Word("re-translate ai/device cached songs", pixel(12.sp, Ink.mid), touch = 6.dp) {
                val n = Lyrics.clearModelTranslationCache()
                cacheNote = if (n > 0) "cleared $n cached translations" else "no machine caches to clear"
            }
            cacheNote?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 6.dp)) }
        }
        SettingRow(
            "AI LYRICIST",
            if (aiProvider == AiLyricist.PROVIDER_OFF) "off" else "$aiProvider · ${AiLyricist.effectiveModel(aiProvider, aiModel)}",
            rowOpen,
            "optional api key for natural, whole-song human-style translations on every track (google gemini has a free tier; openai / deepseek / groq / claude / local ollama supported)",
        ) {
            var draftProvider by remember(aiProvider) { mutableStateOf(aiProvider) }
            var draftKey by remember(aiKey) { mutableStateOf(aiKey) }
            var draftModel by remember(aiModel, aiProvider) { mutableStateOf(aiModel) }
            var draftBase by remember(aiBase) { mutableStateOf(aiBase) }
            var testing by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf<String?>(null) }

            Pick(
                AiLyricist.PROVIDERS.map { p ->
                    val label = when (p) {
                        AiLyricist.PROVIDER_GEMINI -> "gemini (free tier)"
                        AiLyricist.PROVIDER_OPENAI -> "openai / compatible"
                        else -> p
                    }
                    label to (p == draftProvider)
                },
            ) { idx ->
                val chosen = AiLyricist.PROVIDERS[idx]
                draftProvider = chosen
                status = null
                if (chosen == AiLyricist.PROVIDER_OFF) {
                    AiLyricist.setProvider(AiLyricist.PROVIDER_OFF)
                }
            }

            if (draftProvider != AiLyricist.PROVIDER_OFF) {
                Spacer(Modifier.height(12.dp))
                if (draftProvider == AiLyricist.PROVIDER_GEMINI) {
                    Word("aistudio.google.com/apikey", pixel(12.sp, Ink.mid), touch = 6.dp) {
                        openLink("https://aistudio.google.com/apikey")
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Field("api key", draftKey, { draftKey = it; status = null }, secret = true)
                Field("model (blank = ${AiLyricist.defaultModelFor(draftProvider)})", draftModel, { draftModel = it; status = null })
                if (draftProvider == AiLyricist.PROVIDER_OPENAI) {
                    Field("base url (blank = ${AiLyricist.DEFAULT_OPENAI_BASE})", draftBase, { draftBase = it; status = null }, type = KeyboardType.Uri)
                }
                PickLabel("priority")
                Pick(
                    listOf(
                        "after netease/qq" to !aiPrefer,
                        "ai first (whole song)" to aiPrefer,
                    ),
                ) { AiLyricist.setPreferAi(it == 1) }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Word(
                        if (testing) "testing..." else "save & test >",
                        pixel(13.sp, if (testing) Ink.dim else Ink.ink),
                        touch = 8.dp,
                    ) {
                        if (testing) return@Word
                        AiLyricist.saveConfig(draftProvider, draftKey, draftModel, draftBase)
                        testing = true
                        status = null
                        scope.launch {
                            val (ok, msg) = Here.off { AiLyricist.testConnection() }
                            status = if (ok) msg else "error: $msg"
                            testing = false
                        }
                    }
                    if (aiProvider != AiLyricist.PROVIDER_OFF) {
                        Word("disconnect", pixel(13.sp, Ink.mid), touch = 8.dp) {
                            AiLyricist.disconnect()
                            draftProvider = AiLyricist.PROVIDER_OFF
                            draftKey = ""
                            draftModel = ""
                            draftBase = ""
                            status = "disconnected"
                        }
                    }
                }
                status?.let {
                    BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp))
                }
            }
        }
        SettingRow("MOTION", motionChoice, rowOpen, "pages rising word by word, cascades, and soft blur bars") {
            Pick(listOf(Moves.FULL, Moves.LESS).map { it to (motionChoice == it) }) { Moves.set(if (it == 0) Moves.FULL else Moves.LESS) }
        }
        RowsEnd()
    }
}

@Composable
private fun SoundPart(opened: Long) {
    val quality by SoundPrefs.quality.collectAsState()
    val softPause by SoundPrefs.softPause.collectAsState()
    val avoidCoverAi by SoundPrefs.avoidCoversAndAi.collectAsState()
    val radio by Sound.radio.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val mixStyle by Automix.style.collectAsState()
    val mixRecords by Automix.records.collectAsState()
    val mixLength by Automix.lengthSec.collectAsState()
    val mixBeatMonitor by Automix.beatMonitor.collectAsState()
    val mixHistory by Automix.history.collectAsState()
    val tonePreset by TonePrefs.preset.collectAsState()
    val liveFxOn by PlayPrefs.liveFx.collectAsState()
    val turntableBrake by PlayPrefs.turntableBrake.collectAsState()
    val rowOpen = rememberOpened("TRANSITIONS")

    Column(Modifier.cascade(1, opened)) {
        SettingRow(
            "QUALITY",
            SoundPrefs.QUALITY_WORDS.getOrElse(quality) { "original" },
            rowOpen,
            "your server's stream (original stays lossless/raw; high is mp3 320; data saver is mp3 128). youtube music uses its best aac (256k with premium)",
        ) {
            Pick(SoundPrefs.QUALITY_WORDS.mapIndexed { i, w -> w to (quality == i) }) { SoundPrefs.setQuality(it) }
        }

        SettingRow(
            "TONE / EQ",
            TonePrefs.PRESETS.firstOrNull { it.id == tonePreset }?.label ?: "custom",
            rowOpen,
            "real-time 3-band bass, vocal presence, air & stereo space applied cleanly through the audio DSP tap",
        ) {
            ToneConsole()
        }

        SettingRow(
            "LIVE FX CONSOLE",
            if (liveFxOn) "on" else "off",
            rowOpen,
            "vibe presets (slowed+reverb, nightcore, tape), xy filter/wash pad, beat-synced stutter pads, key shift (-6..+6 st) & a-b loop in the player",
        ) {
            Pick(listOf("on" to liveFxOn, "off" to !liveFxOn)) { PlayPrefs.setLiveFx(it == 0) }
        }

        SettingRow(
            "TURNTABLE BRAKE",
            if (turntableBrake) "on" else "off",
            rowOpen,
            "analog vinyl motor slowdown when pausing and spin-up when resuming (supersedes plain soft pause)",
        ) {
            Pick(listOf("on" to turntableBrake, "off" to !turntableBrake)) { PlayPrefs.setTurntableBrake(it == 0) }
        }

        SettingRow("SOFT PAUSE", if (softPause) "on" else "off", rowOpen, "a gentle fade out at pause, and fade back in at play") {
            Pick(listOf("on" to softPause, "off" to !softPause)) { SoundPrefs.setSoftPause(it == 0) }
        }

        SettingRow("TRANSITIONS", mixMode, rowOpen, "how one song turns into the next everywhere ink music plays") {
            Pick(listOf(Automix.OFF, Automix.CROSSFADE, Automix.AUTOMIX).map { it to (mixMode == it) }) { i ->
                Automix.setMode(listOf(Automix.OFF, Automix.CROSSFADE, Automix.AUTOMIX)[i])
            }
            BasicText(
                when (mixMode) {
                    Automix.OFF -> "each song plays to its very end, then the next starts: records as they were made"
                    Automix.CROSSFADE -> "the end of each song fades out under the start of the next with an equal-power curve"
                    else -> "picks a clean mix point, protecting vocals from timed lyrics and skipping consecutive album tracks unless shuffled"
                },
                style = pixel(12.sp, Ink.mid),
                modifier = Modifier.padding(top = 8.dp),
            )
            if (mixMode != Automix.OFF) {
                PickLabel("a record played in order")
                Pick(listOf("as made" to !mixRecords, "mixed too" to mixRecords)) { Automix.setRecords(it == 1) }

                PickLabel("how long each blend")
                Pick(Automix.LENGTHS.map { (if (it == 0) "as they fit" else "$it s") to (mixLength == it) }) { Automix.setLength(Automix.LENGTHS[it]) }

                if (mixMode == Automix.AUTOMIX) {
                    PickLabel("automix v4 style")
                    Pick(Automix.STYLES.map { it to (mixStyle == it) }) { Automix.setStyle(Automix.STYLES[it]) }
                    BasicText(
                        when (mixStyle) {
                            Automix.STYLE_BLEND -> "filter expansion & 4th-order bass-swap across beat-matched phrases"
                            Automix.STYLE_SWEEP -> "resonant high-to-low filter sweep with warm dry tail wash"
                            Automix.STYLE_REVERB -> "sweeping filter wash into stereo Schroeder reverb tail"
                            Automix.STYLE_REPEATER -> "beat-synced 1x-2x-4x stutter repeater with resonant sweep"
                            Automix.STYLE_ECHO -> "damped stereo ping-pong echo-out across the outgoing phrase"
                            else -> "auto-picks blend, sweep, reverb, repeater, or echo from beat, key, energy & vocals"
                        },
                        style = pixel(12.sp, Ink.mid),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    PickLabel("beat & key display")
                    Pick(listOf("shown" to mixBeatMonitor, "hidden" to !mixBeatMonitor)) { Automix.setBeatMonitor(it == 0) }
                    BasicText(
                        if (mixBeatMonitor) "live 4-beat squares, bpm and camelot key above the scrubber"
                        else "hides the live bpm, beat squares and key monitor above the scrubber",
                        style = pixel(12.sp, Ink.mid),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }

                val lastSaid = mixHistory.lastOrNull()
                Spacer(Modifier.height(10.dp))
                BasicText("last: ${lastSaid ?: "nothing yet. play a few songs, then look here again"}", style = pixel(12.sp, Ink.mid))
                var copied by remember { mutableStateOf(false) }
                Spacer(Modifier.height(6.dp))
                Word(if (copied) "copied" else "copy what happened", pixel(13.sp, Ink.mid), touch = 8.dp) {
                    val text = (listOf("${deviceName()}, ink music ${appVersion()}, $mixMode, v4, style=$mixStyle, len=$mixLength") +
                        mixHistory.ifEmpty { listOf("nothing recorded yet") }).joinToString("\n")
                    copyText(text)
                    copied = true
                }
            }
        }

        SettingRow(
            "RADIO",
            listOfNotNull(if (radio) "on" else "off", if (avoidCoverAi) "no covers/ai" else null).joinToString(" · "),
            rowOpen,
            "when the queue runs out, more like it: youtube music's radio from the last song",
        ) {
            Pick(listOf("on" to radio, "off" to !radio)) { Sound.radio(it == 0) }
            PickLabel("up next versions (avoid cover & ai songs)")
            Pick(listOf("avoid covers & ai" to avoidCoverAi, "allow all" to !avoidCoverAi)) { Sound.setAvoidCoversAndAi(it == 0) }
        }
        RowsEnd()
    }
}

@Composable
private fun OfflinePart(opened: Long) {
    val keptSongs by Offline.songs.collectAsState()
    val keepingIds by Offline.keeping.collectAsState()
    val keptBytes by Offline.bytes.collectAsState()
    val small by Offline.small.collectAsState()
    val safeDownloads by SoundPrefs.safeOfflineDownloads.collectAsState()
    val keepMode by KeepLoved.mode.collectAsState()
    val offered by KeepLoved.offered.collectAsState()
    val waitingCount by KeepLoved.waitingCount.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val rowOpen = rememberOpened("KEPT")
    var sureRemoveAll by remember { mutableStateOf(false) }

    Column(Modifier.cascade(1, opened)) {
        SettingRow(
            "KEPT",
            when {
                keepingIds.isNotEmpty() && keptSongs.isEmpty() -> "keeping ${keepingIds.size}..."
                keptSongs.isEmpty() -> "none yet"
                else -> "${keptSongs.size} ${if (keptSongs.size == 1) "song" else "songs"} · ${LoveKeeping.said(keptBytes).removePrefix("about ")}"
            },
            rowOpen,
            "songs and episodes kept in the files app under on my iphone/ipad -> ink music -> downloads for offline playback",
        ) {
            if (keepingIds.isNotEmpty()) {
                BasicText("downloading ${keepingIds.size} ${if (keepingIds.size == 1) "track" else "tracks"} in background", style = pixel(12.sp, Ink.ink))
                Spacer(Modifier.height(10.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Word("open kept songs ->", pixel(13.sp, Ink.ink), touch = 8.dp) { Pages.open(Page.Kept) }
                if (keptSongs.isNotEmpty() || keepingIds.isNotEmpty()) {
                    Word(
                        if (sureRemoveAll) "tap again to remove all" else "remove all",
                        pixel(13.sp, if (sureRemoveAll) RED else Ink.mid),
                        touch = 8.dp,
                    ) {
                        if (!sureRemoveAll) sureRemoveAll = true
                        else {
                            sureRemoveAll = false
                            Offline.removeAll()
                        }
                    }
                }
            }
        }

        SettingRow(
            "KEEP AS",
            if (small) "smaller" else "as they are",
            rowOpen,
            "server songs: original (lossless/raw) or smaller (mp3 320). youtube music always keeps its best aac stream",
        ) {
            Pick(listOf("as they are" to !small, "smaller" to small)) { Offline.setSmall(it == 1) }
            PickLabel("youtube download safety (anonymous keeps bulk downloads off your google account; falls back for uploads)")
            Pick(listOf("anonymous (safer)" to safeDownloads, "signed-in (256k)" to !safeDownloads)) { SoundPrefs.setSafeOfflineDownloads(it == 0) }
        }

        SettingRow(
            "KEEP WHAT YOU LOVE",
            keepMode,
            rowOpen,
            "automatically downloads any song you tap heart on (on wi-fi or always); unloving it removes it unless you kept it manually",
        ) {
            val modes = listOf(LoveKeeping.OFF, LoveKeeping.WIFI, LoveKeeping.ALWAYS)
            Pick(modes.map { it to (keepMode == it) }) { i -> KeepLoved.setMode(modes[i]) }
            if (waitingCount > 0) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("$waitingCount waiting for wi-fi", style = pixel(12.sp, Ink.mid))
                    Word("download now", pixel(12.sp, Ink.ink), touch = 6.dp) { KeepLoved.flushNow() }
                }
            }
            if (keepMode != LoveKeeping.OFF && !offered) {
                val before = remember(keptSongs, keepingIds, lovedIds, tubeLib) { KeepLoved.before() }
                if (before.isNotEmpty()) {
                    val estBytes = remember(before, small) {
                        before.sumOf {
                            LoveKeeping.about((it.duration / 1000L).coerceAtLeast(180L), small, it.kind == "youtube")
                        }
                    }
                    PickLabel("keep the ${before.size} you've loved already? ${LoveKeeping.said(estBytes)}")
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Word("keep them", pixel(13.sp, Ink.ink), touch = 8.dp) { KeepLoved.answer(true) }
                        Word("not now", pixel(13.sp, Ink.mid), touch = 8.dp) { KeepLoved.answer(false) }
                    }
                }
            }
        }
        RowsEnd()
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListeningPart(opened: Long, onPrintReceipt: () -> Unit, onOpenBroadside: () -> Unit) {
    val lyrics by Lyrics.on.collectAsState()
    val privateOn by ListeningPrefs.privateOn.collectAsState()
    val skipTalking by ListeningPrefs.skipTalking.collectAsState()
    val receiptOn by PlayPrefs.receipt.collectAsState()
    val broadsideOn by PlayPrefs.broadside.collectAsState()
    val blocked by Blocked.kept.collectAsState()
    val lb by ListenBrainz.account.collectAsState()
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val rowOpen = rememberOpened()

    Column(Modifier.cascade(1, opened)) {
        SettingRow(
            "DAILY BROADSIDE",
            if (broadsideOn) "on" else "off",
            rowOpen,
            "swiss internationalist bilingual lyric poster for yesterday's most-replayed track, exportable at 1080x1920 to your photo library",
        ) {
            Pick(listOf("on" to broadsideOn, "off" to !broadsideOn)) { PlayPrefs.setBroadside(it == 0) }
            Spacer(Modifier.height(10.dp))
            Word("open daily poster ->", pixel(13.sp, Ink.ink), touch = 8.dp, onClick = onOpenBroadside)
        }

        SettingRow(
            "LISTENING RECEIPT",
            if (receiptOn) "on" else "off",
            rowOpen,
            "thermal-paper ink records receipt generated from your listening log, top rotation, average bpm & favorite key",
        ) {
            Pick(listOf("on" to receiptOn, "off" to !receiptOn)) { PlayPrefs.setReceipt(it == 0) }
            Spacer(Modifier.height(10.dp))
            Word("print receipt ->", pixel(13.sp, Ink.ink), touch = 8.dp, onClick = onPrintReceipt)
        }

        SettingRow("LYRICS", if (lyrics) "on" else "off", rowOpen, "the words over the player, line by line as they're sung: better lyrics, lrclib, else youtube music") {
            Pick(listOf("on" to lyrics, "off" to !lyrics)) { if ((it == 0) != lyrics) Lyrics.toggle() }
        }

        SettingRow(
            "PRIVATE LISTENING",
            if (privateOn) "on" else "off",
            rowOpen,
            if (privateOn) "nothing kept or told while on" else "while on, nothing you play is saved to history or sent to scrobblers",
        ) {
            Pick(listOf("on" to privateOn, "off" to !privateOn)) { ListeningPrefs.setPrivate(it == 0) }
        }

        SettingRow("SKIP THE TALKING", if (skipTalking) "on" else "off", rowOpen, "past the talking in music videos, where sponsorblock has it marked") {
            Pick(listOf("on" to skipTalking, "off" to !skipTalking)) { ListeningPrefs.setSkipTalking(it == 0) }
        }

        val nb = blocked.artists.size + blocked.songs.size
        SettingRow(
            "BLOCKED",
            if (nb == 0) "none" else listOfNotNull(
                blocked.artists.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "artist" else "artists"}" },
                blocked.songs.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "song" else "songs"}" },
            ).joinToString(" · "),
            rowOpen,
            "left out of radio and search results",
        ) {
            var who by remember { mutableStateOf("") }
            fun block() { if (who.isNotBlank()) { Blocked.blockArtist(who.trim()); who = "" } }
            Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("block an artist > ", style = pixel(13.sp, Ink.mid))
                Box(Modifier.weight(1f)) {
                    if (who.isEmpty()) BasicText("their name", style = pixel(13.sp, Ink.dim))
                    BasicTextField(
                        who,
                        { who = it },
                        singleLine = true,
                        textStyle = pixel(13.sp),
                        cursorBrush = SolidColor(Ink.ink),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { block() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (who.isNotBlank()) Word("block", pixel(13.sp), touch = 8.dp) { block() }
            }
            if (nb == 0) BasicText("nothing blocked", style = pixel(13.sp, Ink.dim))
            blocked.artists.forEach { a ->
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(a.lowercase(), style = pixel(13.sp), modifier = Modifier.weight(1f, fill = false).padding(end = 20.dp))
                    Word("unblock", pixel(12.sp, Ink.mid), touch = 8.dp) { Blocked.unblockArtist(a) }
                }
            }
            blocked.songs.forEach { b ->
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("${b.title.lowercase()} · ${b.artist.lowercase()}", style = pixel(13.sp), modifier = Modifier.weight(1f, fill = false).padding(end = 20.dp))
                    Word("unblock", pixel(12.sp, Ink.mid), touch = 8.dp) { Blocked.unblockSong(b) }
                }
            }
        }

        val lovedIds by Loved.ids.collectAsState()
        val lovedSongsState by Loved.songs.collectAsState()
        val tubeLib by Tube.library.collectAsState()
        val dupGroups = remember(lovedIds, lovedSongsState, tubeLib) { Loved.findDuplicates(tubeLib?.liked.orEmpty()) }
        val dupExtraCount = remember(dupGroups) { dupGroups.sumOf { it.extras.size } }
        SettingRow(
            "DUPLICATES",
            if (dupExtraCount == 0) "none" else "$dupExtraCount ${if (dupExtraCount == 1) "extra" else "extras"}",
            rowOpen,
            "find and remove overlapping loved songs across youtube music and your server (mv vs album, clean vs explicit)",
        ) {
            var sureRemoveAll by remember { mutableStateOf(false) }
            var dupStatus by remember { mutableStateOf<String?>(null) }
            if (dupExtraCount == 0) {
                BasicText("no duplicate loved songs found", style = pixel(13.sp, Ink.dim))
            } else {
                BasicText(
                    "${dupGroups.size} ${if (dupGroups.size == 1) "song has" else "songs have"} $dupExtraCount duplicate ${if (dupExtraCount == 1) "copy" else "copies"}",
                    style = pixel(12.sp, Ink.mid),
                    modifier = Modifier.padding(bottom = 10.dp),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Word("review duplicates ->", pixel(13.sp, Ink.ink), touch = 8.dp) { Pages.open(Page.Duplicates) }
                if (dupExtraCount > 0) {
                    Word(
                        if (sureRemoveAll) "tap again to remove $dupExtraCount" else "remove all $dupExtraCount",
                        pixel(13.sp, if (sureRemoveAll) RED else Ink.mid),
                        touch = 8.dp,
                    ) {
                        if (!sureRemoveAll) {
                            sureRemoveAll = true
                        } else {
                            Loved.unlikeExtras(dupGroups.flatMap { it.extras })
                            sureRemoveAll = false
                            dupStatus = "removed $dupExtraCount duplicates & synced"
                        }
                    }
                }
            }
            dupStatus?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp)) }
        }

        val lbAcc = lb
        SettingRow(
            "LISTENBRAINZ",
            lbAcc?.user?.lowercase() ?: "connect",
            rowOpen,
            if (lbAcc == null) "what you play, kept as your listening history on listenbrainz.org; or synced from your computer" else null,
        ) {
            if (lbAcc == null) {
                var token by remember { mutableStateOf("") }
                var trying by remember { mutableStateOf(false) }
                var said by remember { mutableStateOf<String?>(null) }
                Word("listenbrainz.org/settings", pixel(13.sp, Ink.mid), touch = 8.dp) { openLink("https://listenbrainz.org/settings/") }
                Spacer(Modifier.height(12.dp))
                Field("user token", token, { token = it }, secret = true)
                said?.let { BasicText(it, style = pixel(12.sp, Ink.ink), modifier = Modifier.padding(bottom = 8.dp)) }
                Word(if (trying) "connecting" else "connect >", pixel(14.sp, if (trying || token.isBlank()) Ink.mid else Ink.ink), touch = 8.dp) {
                    if (trying || token.isBlank()) return@Word
                    trying = true; said = null
                    scope.launch {
                        said = when (ListenBrainz.connect(Here.dir, token)) {
                            ListenBrainz.Connect.OK -> { token = ""; null }
                            ListenBrainz.Connect.WRONG -> "listenbrainz didn't know that token"
                            ListenBrainz.Connect.UNREACHABLE -> "couldn't reach listenbrainz. try again in a moment"
                        }
                        trying = false
                    }
                }
            } else {
                Column(
                    Modifier.combinedClickable(
                        remember { MutableInteractionSource() },
                        indication = null,
                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); ListenBrainz.disconnect(Here.dir) },
                        onClick = {},
                    ),
                ) {
                    BasicText(lbAcc.user.lowercase(), style = pixel(13.sp))
                    BasicText("every song you play, but radio", style = pixel(12.sp, Ink.mid))
                    Spacer(Modifier.height(6.dp))
                    Word("disconnect here", pixel(13.sp, Ink.mid), touch = 8.dp) { ListenBrainz.disconnect(Here.dir) }
                }
            }
        }
        RowsEnd()
    }
}

@Composable
private fun AboutPart(opened: Long) {
    Column(Modifier.cascade(1, opened)) {
        BasicText("WHAT LEAVES THIS DEVICE", style = headline(20.sp))
        Spacer(Modifier.height(6.dp))
        BasicText(
            "nothing of yours, to anyone but your own server and your computer. a song's artist and title go to lrclib and better lyrics for its words " +
                "(and to youtube music when none are found); what you search for goes to youtube music (and, signed in there, your sign-in, " +
                "to read your library, and the youtube songs you play, for your history there); with moving art on, the record or artist playing goes to apple music " +
                "for its motion clip (or to spotify when paired for canvas); with skip the talking on, the first four characters of a scrambled youtube video id go to sponsorblock; " +
                "with listenbrainz connected, what you play goes there. the critics' picks come from their own feeds, podcasts from theirs. no accounts of ours, no tracking, no ads.",
            style = pixel(12.sp, Ink.mid),
        )
        Spacer(Modifier.height(26.dp))
        BasicText("FREE, AND OPEN", style = headline(20.sp))
        Spacer(Modifier.height(6.dp))
        BasicText("gpl-3.0. the fonts are archivo black and silkscreen (sil open font license). lyrics from lrclib.net.", style = pixel(12.sp, Ink.mid))
        Spacer(Modifier.height(26.dp))
    }
    Column(Modifier.cascade(2, opened)) {
        BasicText("FROM THE MAKERS OF INK", style = headline(20.sp))
        Spacer(Modifier.height(6.dp))
        BasicText("ink is a launcher for people who listen: your phone as words, your music on your home screen.", style = pixel(12.sp, Ink.mid))
        Spacer(Modifier.height(8.dp))
        Word("inkhome.app", pixel(13.sp), touch = 8.dp) { openLink("https://inkhome.app") }
    }
}

/**
 * Pairing with the computer: ink music there waits (settings, your phone, pair your phone) and shows a code; here it's
 * found on the wifi (or its address typed), and its code typed.
 */
@Composable
fun Pairing(onClose: () -> Unit) {
    val found = remember { mutableStateListOf<Pair<String, String>>() }
    var picked by remember { mutableStateOf<Pair<String, String>?>(null) }
    var code by remember { mutableStateOf("") }
    var typed by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    var sending by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        val stop = browse(Handover.SERVICE) { n, at -> if (found.none { it.first == n }) found += n to at }
        onDispose { stop() }
    }
    Box(
        Modifier.fillMaxSize().background(Ink.black).windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 20.dp).padding(top = 8.dp, bottom = 40.dp)) {
            Word("back", pixel(14.sp, Ink.mid)) { onClose() }
            BasicText("PAIR A COMPUTER", style = headline(40.sp), modifier = Modifier.padding(top = 10.dp))
            BasicText(
                "on the computer: ink music, settings, your phone, pair your phone. it shows a code, and on the same wifi it's listed here",
                style = pixel(12.sp, Ink.mid),
                modifier = Modifier.padding(top = 8.dp, bottom = 20.dp),
            )
            val p = picked
            if (p == null) {
                if (found.isEmpty()) BasicText("looking on this wifi", style = pixel(13.sp, Ink.mid))
                found.forEach { c -> Word(c.first.removePrefix("ink music on ").uppercase(), headline(28.sp)) { picked = c; said = null } }
                Spacer(Modifier.height(28.dp))
                Field("or its address, under the code", typed, { typed = it.trim() }, type = KeyboardType.Uri)
                Word("NEXT", headline(28.sp, if (':' in typed) Ink.ink else Ink.mid)) {
                    if (':' in typed) { picked = typed.substringBeforeLast(':') to typed; said = null }
                }
            } else {
                BasicText(p.first.removePrefix("ink music on ").uppercase(), style = headline(28.sp))
                Spacer(Modifier.height(14.dp))
                Field("the code on its screen", code, { code = it.filter(Char::isDigit).take(6) }, type = KeyboardType.Number)
                Word(if (sending) "PAIRING" else "PAIR", headline(40.sp, if (sending || code.length < 6) Ink.mid else Ink.ink)) {
                    if (sending || code.length < 6) return@Word
                    sending = true; said = null
                    scope.launch {
                        val r = Together.pair(p.first, p.second, code)
                        said = r; sending = false
                        if (r.startsWith("paired")) onClose()
                    }
                }
                Word("another computer", pixel(13.sp, Ink.mid)) { picked = null; code = ""; said = null }
            }
            said?.let { BasicText(it, style = pixel(13.sp), modifier = Modifier.padding(top = 14.dp)) }
        }
    }
}
