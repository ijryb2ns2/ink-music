package app.ink.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import dev.chrisbanes.haze.hazeSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The close row's height (the phone's CLOSE_ROW). */
private val CLOSE_ROW = 40.dp

/**
 * A page over the places, as the phone's FrostedPage: black, the close arrow at the top right, pulled down from its top
 * (a list at its start) it comes with the finger, and past a fifth of the screen or flung, it closes. `content` is
 * given how far down its own words start.
 */
@Composable
fun PageOver(
    onClose: () -> Unit,
    accent: Color? = null,
    scrollFraction: Float = 0f,
    stickyTitle: String? = null,
    content: @Composable (Dp) -> Unit,
) {
    var pull by remember { mutableFloatStateOf(0f) }
    var tall by remember { mutableIntStateOf(1) }
    val close by rememberUpdatedState(onClose)
    val pulling = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (pull <= 0f || available.y >= 0f) return Offset.Zero
                val take = maxOf(available.y, -pull)
                pull += take
                return Offset(0f, take)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                pull += available.y
                return Offset(0f, available.y)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pull <= 0f) return Velocity.Zero
                if (pull > tall / 5f || available.y > 1800f) close()
                else animate(pull, 0f, animationSpec = tween(Motion.EXIT, easing = Motion.expo)) { v, _ -> pull = v }
                return available
            }
        }
    }
    val bar = with(LocalDensity.current) { WindowInsets.statusBars.getTop(this).toDp() }
    Box(Modifier.fillMaxSize().onSizeChanged { tall = it.height }.nestedScroll(pulling).graphicsLayer { translationY = pull }.background(Ink.black)
        .combinedClickable(remember { MutableInteractionSource() }, indication = null) {}) {
        val frost = rememberFrost()
        Box(Modifier.fillMaxSize().hazeSource(frost)) {
            AmbientHeaderGlow(accent, scrollFraction)
            content(bar + CLOSE_ROW)
        }
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(Ink.black.copy(alpha = 0.88f)))
            Row(Modifier.fillMaxWidth().height(CLOSE_ROW).background(Ink.black.copy(alpha = 0.88f)).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !stickyTitle.isNullOrBlank() && scrollFraction > 0.72f,
                        enter = fadeIn(tween(Motion.FADE)),
                        exit = fadeOut(tween(Motion.FADE)),
                    ) {
                        BasicText(
                            stickyTitle.orEmpty().uppercase(),
                            style = headline(15.sp, Ink.ink.copy(alpha = 0.88f)),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    }
                }
                Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
            }
            Box(Modifier.fillMaxWidth().height(BAND).softEdge(frost, towardBottom = false))
        }
    }
}

/** A page's rows arriving in turn as it opens (ink's [arrive]: up and in, 50 ms apart, the first eight). */
@Composable
fun Modifier.cascade(i: Int, opened: Long): Modifier {
    if (Moves.less.value) return this
    val now = remember { nowMs() }
    if (now - opened > 600) return this
    return this.arrive(i.coerceAtMost(8), Unit)
}

private fun plainName(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

/**
 * A record's page, as the phone's: its cover across, its name, whose, its year, songs and minutes; play and shuffle; its
 * songs as words, a tap plays from there. Your server's record made whole from YouTube Music's where it has more (your
 * songs in their places, the rest YouTube's, a step dimmer).
 */
@Composable
fun Record(a: Album, onClose: () -> Unit) {
    val opened = remember(a.id) { nowMs() }
    val mine by produceState<List<Song>?>(null, a.id) {
        value = if (a.id.startsWith("offline:")) {
            Offline.songsForAlbum(a)
        } else {
            val remote = runCatching { if (a.youtube) Here.off { Tube.songs(a) } else Server.songs(a.id) }.getOrDefault(emptyList())
            if (remote.isNotEmpty()) remote
            else Offline.songsForAlbum(a).ifEmpty { Offline.songsForPlaylist("tube", a.id) }
        }
    }
    val whole by produceState(mine.orEmpty(), mine) {
        val yours = mine ?: return@produceState
        value = yours
        if (a.youtube || yours.isEmpty()) return@produceState
        val tracks = Here.off { runCatching { Tube.find(a.title, a.artist, true)?.let { Tube.songs(it) } }.getOrNull() } ?: return@produceState
        if (tracks.size <= yours.size) return@produceState
        val left = yours.toMutableList()
        val placed = tracks.map { t -> left.firstOrNull { plainName(it.title) == plainName(t.title) }?.also { left.remove(it) } ?: t }
        value = placed + left
    }
    val yours = remember(mine) { mine.orEmpty().map { it.id }.toSet() }
    val now by Sound.now.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val who by Tube.who.collectAsState()
    val scope = rememberCoroutineScope()
    val canSaveAlbum = a.youtube && a.id.startsWith("MPREb") && who != null
    val savedAlbum = remember(tubeLib, a.id) { Tube.isAlbumSaved(a.id) }
    var savingAlbum by remember { mutableStateOf(false) }
    val coverId = remember(a.cover, whole) { a.cover ?: whole.firstNotNullOfOrNull { it.cover } }
    val art = rememberCover(coverId, 400)
    val accent = art?.accent
    val listState = rememberLazyListState()
    val scrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 420f).coerceIn(0f, 1f)
        }
    }
    var filterOpen by remember { mutableStateOf(false) }
    var filterText by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(0) } // 0 = order, 1 = title, 2 = duration
    val keptSet by Offline.kept.collectAsState()
    val allKept = remember(whole, keptSet) { whole.isNotEmpty() && whole.all { Offline.isKept(it, keptSet) } }
    val displaySongs = remember(whole, filterText, sortMode) {
        val q = filterText.trim().lowercase()
        val filtered = if (q.isEmpty()) whole else whole.filter {
            q in it.title.lowercase() || q in it.artist.lowercase()
        }
        when (sortMode) {
            1 -> filtered.sortedBy { it.title.lowercase() }
            2 -> filtered.sortedByDescending { it.duration }
            else -> filtered
        }
    }
    PageOver(
        onClose = onClose,
        accent = accent,
        scrollFraction = scrollFraction,
        stickyTitle = a.title,
    ) { top ->
        LazyColumn(
            Modifier.fillMaxSize(),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top + 14.dp, bottom = (if (now != null) 120.dp else 30.dp) + 24.dp),
        ) {
            item {
                BoxWithConstraints(Modifier.widthIn(max = 820.dp).fillMaxWidth().cascade(0, opened)) {
                    val wide = maxWidth >= 600.dp
                    val side = minOf(maxWidth, 560.dp)
                    val rim = lerp(Ink.line, accent ?: Ink.ink, 0.25f)
                    val coverMod = Modifier.graphicsLayer {
                        translationY = scrollFraction * 18f
                    }
                    val meta = @Composable {
                        Column {
                            BasicText(a.title.uppercase(), style = headline(34.sp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(6.dp))
                            // whose: their page
                            if (a.artist.isNotBlank()) {
                                Word(a.artist.lowercase(), pixel(13.sp, Ink.mid), Modifier.padding(vertical = 4.dp)) {
                                    Pages.open(Page.Artist(a.artist.substringBefore(", ")))
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            // Obi metadata strip framed by crisp 1dp hairlines
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    if (mine == null) "reading sleeve"
                                    else listOfNotNull(
                                        a.year.takeIf { it > 0 }?.toString(),
                                        "${whole.size} ${if (whole.size == 1) "song" else "songs"}",
                                        "${yours.size} yours".takeIf { whole.size > yours.size && yours.isNotEmpty() && !a.youtube },
                                        whole.sumOf { it.duration }.takeIf { it > 0 }?.let { "${(it / 60_000).coerceAtLeast(1)} min" },
                                    ).joinToString(" · "),
                                    style = pixel(12.sp, Ink.mid),
                                    modifier = Modifier.weight(1f),
                                )
                                val badge = when {
                                    allKept -> "OFFLINE"
                                    a.youtube -> "YOUTUBE"
                                    whole.isNotEmpty() -> "SERVER"
                                    else -> null
                                }
                                badge?.let {
                                    BasicText(it, style = pixel(11.sp, if (allKept) accent ?: Ink.ink else Ink.dim))
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                            Spacer(Modifier.height(14.dp))
                            if (whole.isNotEmpty() || canSaveAlbum) FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (whole.isNotEmpty()) {
                                    Box(
                                        Modifier.background(Ink.ink)
                                            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(whole, 0) })
                                            .padding(horizontal = 16.dp, vertical = 7.dp),
                                    ) {
                                        BasicText("PLAY", style = pixel(13.sp, Ink.black))
                                    }
                                    Word("shuffle", pixel(14.sp, Ink.mid), touch = 8.dp) { Sound.play(whole.shuffled(), 0) }
                                    if (whole.size > 1) {
                                        Word("mix radio", pixel(14.sp, Ink.mid), touch = 8.dp) {
                                            Sound.playMixRadio(whole.first(), whole)
                                        }
                                    }
                                    val isTubePlaylist = a.youtube && (a.id.startsWith("VL") || a.id.startsWith("PL") || a.id.startsWith("RD") || a.id.startsWith("OLAK5uy_") && a.artist.isBlank())
                                    KeepOfflineWord(
                                        whole,
                                        size = 14.sp,
                                        onKeep = if (isTubePlaylist) ({ Offline.recordPlaylist("tube", a.id, a.title, whole) }) else null,
                                    )
                                }
                                if (canSaveAlbum) {
                                    Word(
                                        if (savingAlbum) "saving" else if (savedAlbum) "saved" else "save to library",
                                        pixel(14.sp, if (savedAlbum) Ink.ink else Ink.mid),
                                        touch = 8.dp,
                                    ) {
                                        if (savingAlbum) return@Word
                                        savingAlbum = true
                                        scope.launch {
                                            Here.off { Tube.saveAlbum(a, !savedAlbum) }
                                            savingAlbum = false
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Column(Modifier.fillMaxWidth()) {
                        if (wide) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                            Box(Modifier.size(260.dp).then(coverMod)) {
                                Cover(coverId, 1200, a.title, Modifier.fillMaxSize())
                                MovingCover(a.artist, a.title, a.title, true, Modifier.fillMaxSize())
                                Box(Modifier.fillMaxSize().border(1.dp, rim))
                            }
                            Spacer(Modifier.width(28.dp))
                            Box(Modifier.weight(1f)) { meta() }
                        } else {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Box(Modifier.size(side).then(coverMod)) {
                                    Cover(coverId, 1200, a.title, Modifier.fillMaxSize())
                                    MovingCover(a.artist, a.title, a.title, true, Modifier.fillMaxSize())
                                    Box(Modifier.fillMaxSize().border(1.dp, rim))
                                }
                            }
                            Spacer(Modifier.height(18.dp))
                            meta()
                        }
                        if (whole.size >= 8) {
                            Spacer(Modifier.height(10.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Word(
                                    if (filterOpen) "hide filter" else "filter",
                                    pixel(12.sp, if (filterOpen || filterText.isNotEmpty()) Ink.ink else Ink.dim),
                                    touch = 6.dp,
                                ) {
                                    filterOpen = !filterOpen
                                    if (!filterOpen) filterText = ""
                                }
                                listOf("order" to 0, "a-z" to 1, "time" to 2).forEach { (label, m) ->
                                    Word(label, pixel(12.sp, if (sortMode == m) Ink.ink else Ink.dim), touch = 6.dp) { sortMode = m }
                                }
                            }
                            if (filterOpen) {
                                Spacer(Modifier.height(6.dp))
                                BasicTextField(
                                    filterText,
                                    { filterText = it },
                                    singleLine = true,
                                    textStyle = pixel(13.sp, Ink.ink),
                                    cursorBrush = SolidColor(Ink.ink),
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    decorationBox = { inner ->
                                        Box {
                                            if (filterText.isEmpty()) BasicText("filter tracks", style = pixel(13.sp, Ink.dim))
                                            inner()
                                        }
                                    },
                                )
                                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
            }
            if (mine == null) {
                item(key = "skeleton") {
                    Box(Modifier.widthIn(max = 820.dp).fillMaxWidth()) {
                        TracklistSkeleton(rows = 7, withLeadingNumber = true)
                    }
                }
            } else {
                itemsIndexed(displaySongs, key = { i, s -> s.id + i }) { i, s ->
                    Box(Modifier.widthIn(max = 820.dp).fillMaxWidth().cascade(i + 1, opened)) {
                        val number = if (sortMode == 0 && filterText.isBlank()) {
                            if (whole.size > yours.size) "${i + 1}" else s.track.takeIf { it > 0 }?.toString() ?: "${i + 1}"
                        } else "${i + 1}"
                        SongRow(s, number = number, yours = a.youtube || s.id in yours) { Sound.play(displaySongs, i) }
                    }
                }
                if (whole.isNotEmpty()) {
                    item(key = "liner") {
                        Column(Modifier.widthIn(max = 820.dp).fillMaxWidth().padding(top = 22.dp)) {
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                BasicText(
                                    listOfNotNull(
                                        a.year.takeIf { it > 0 }?.toString(),
                                        "${whole.size} tracks",
                                        whole.sumOf { it.duration }.takeIf { it > 0 }?.let { clock(it) },
                                    ).joinToString(" · "),
                                    style = pixel(11.sp, Ink.dim),
                                    modifier = Modifier.weight(1f),
                                )
                                if (a.artist.isNotBlank()) {
                                    Word("more by ${a.artist.substringBefore(", ").lowercase()}", pixel(12.sp, Ink.mid), touch = 6.dp) {
                                        Pages.open(Page.Artist(a.artist.substringBefore(", ")))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How far a song is swiped before it's play next (right) or add to queue (left). */
private val SWIPE = 72.dp

/**
 * A song in a list, as the phone's: its number (on a record), its name, whose, how long; the one playing lit, the rest
 * a step back while something plays, one you don't have a step dimmer. Swiped right it plays next, left it goes to the
 * queue's end; held, more: play next, add to queue, love.
 */
@Composable
fun SongRow(s: Song, number: String? = null, yours: Boolean = true, onClick: () -> Unit) {
    val now by Sound.now.collectAsState()
    val on = now?.song?.id == s.id
    var open by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    val tap = felt(then = onClick)
    val scope = rememberCoroutineScope()
    val slid = remember { Animatable(0f) }
    var armed by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(done) { if (done != null) { delay(1_400); done = null } }
    val reach = with(LocalDensity.current) { SWIPE.toPx() }
    Box(Modifier.fillMaxWidth()) {
        if (slid.value != 0f) Row(Modifier.matchParentSize(), verticalAlignment = Alignment.CenterVertically) {
            if (slid.value > 0) BasicText("play next", style = pixel(13.sp, if (armed == 1) Ink.ink else Ink.dim))
            Spacer(Modifier.weight(1f))
            if (slid.value < 0) BasicText("add to queue", style = pixel(13.sp, if (armed == -1) Ink.ink else Ink.dim))
        }
        Column(
            Modifier.fillMaxWidth().offset { IntOffset(slid.value.roundToInt(), 0) }.background(Ink.black)
                .combinedClickable(remember { MutableInteractionSource() }, indication = null, hapticFeedbackEnabled = false,
                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); open = !open },
                    onClick = { if (open) open = false else tap() })
                .pointerInput(s.id) {
                    var pulled = 0f
                    fun letGo(act: Boolean) {
                        if (act) when (armed) {
                            1 -> { Sound.playNext(s); done = "next" }
                            -1 -> { Sound.add(s); done = "queued" }
                        }
                        armed = 0; pulled = 0f
                        scope.launch { slid.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) }
                    }
                    detectHorizontalDragGestures(onDragEnd = { letGo(true) }, onDragCancel = { letGo(false) }) { change, dx ->
                        change.consume()
                        pulled += dx
                        val past = (kotlin.math.abs(pulled) - reach).coerceAtLeast(0f)
                        scope.launch { slid.snapTo(kotlin.math.sign(pulled) * (kotlin.math.abs(pulled) - past * .7f)) }
                        val at = when { pulled > reach -> 1; pulled < -reach -> -1; else -> 0 }
                        if (at != armed) { armed = at; if (at != 0) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick) }
                    }
                }.padding(vertical = 9.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                number?.let { BasicText(it, style = pixel(12.sp, if (on) Ink.ink else Ink.dim), modifier = Modifier.width(30.dp).padding(bottom = 3.dp)) }
                Column(Modifier.weight(1f)) {
                    BasicText(s.title.uppercase(), style = headline(19.sp, when { on -> Ink.ink; !yours -> if (now == null) Ink.mid else Ink.dim; now == null -> Ink.ink; else -> Ink.mid }),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (number == null) BasicText(s.artist.lowercase(), style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                done?.let { BasicText(it, style = pixel(12.sp), modifier = Modifier.padding(start = 12.dp, bottom = 3.dp)) }
                    ?: run {
                        val keptSet by Offline.kept.collectAsState()
                        val keepingSet by Offline.keeping.collectAsState()
                        val isKept = Offline.isKept(s, keptSet)
                        val isKeeping = Offline.isKeeping(s, keepingSet)
                        Row(verticalAlignment = Alignment.Bottom) {
                            if (isKeeping) {
                                BasicText("keeping", style = pixel(11.sp, Ink.ink), modifier = Modifier.padding(start = 10.dp, bottom = 3.dp))
                            } else if (isKept) {
                                BasicText("offline", style = pixel(11.sp, Ink.mid), modifier = Modifier.padding(start = 10.dp, bottom = 3.dp))
                            }
                            if (s.duration > 0) BasicText(clock(s.duration), style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(start = 10.dp, bottom = 3.dp))
                        }
                    }
            }
            if (open) FlowRow(Modifier.padding(start = if (number != null) 30.dp else 0.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                Word("play next", pixel(13.sp), touch = 8.dp) { open = false; Sound.playNext(s) }
                Word("add to queue", pixel(13.sp), touch = 8.dp) { open = false; Sound.add(s) }
                val loved by Loved.ids.collectAsState()
                if (s.kind == "youtube" || s.kind == "server") Word(if (Loved.isLoved(s, loved)) "unlove" else "love", pixel(13.sp), touch = 8.dp) { open = false; Loved.toggle(s) }
                KeepOfflineWord(listOf(s), size = 13.sp)
            }
        }
    }
}
