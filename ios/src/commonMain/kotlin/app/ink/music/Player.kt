package app.ink.music

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/*
 * The player, as the phone's PlayerPage (2026-11-07: the iPhone the same as the phone): over the cover in its look,
 * where it is in the queue, a pixel speaker, the close arrow; the times over the line ruled along the cover's top edge
 * filling in its colour (drag or tap it, or circle a thumb round the cover, to scrub); the song; the pixel controls on
 * black; up next, lyrics, stop; the artist as the giant marquee along the foot. A new song is the iPod's push. Pull
 * down to close.
 */

/** The player's small words, a size up from the library's and brighter: they're read over the cover's look, not black. */
private val SMALL = 13.sp
private val SAID = Ink.ink.copy(alpha = .75f)
private val OFF = Ink.ink.copy(alpha = .32f)
/** The soft strip over a black bar (the phone's BAND). */
val BAND = 16.dp

/** A scrub in progress (`at`, the finger's), shared by the line and the clickwheel. */
private class Scrub { var at by mutableStateOf<Long?>(null) }

/** Where it is now, read between the player's half-second ticks (a playing song's clock runs on only while audio is actually advancing). */
private fun Now.positionNow(at: Long, since: Long): Long = if (playing && moving) (position + nowMs() - since).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE) else position

@Composable
fun Player(n: Now, onClose: () -> Unit) {
    var dir by remember { mutableIntStateOf(1) }   // the push's way: next in from the right, back from the left
    val close by rememberUpdatedState(onClose)
    val scrub = remember { Scrub() }
    val pull = remember { Animatable(0f) }
    val pullScope = rememberCoroutineScope()
    var queueUp by Pages::queue
    var lockScreen by remember { mutableStateOf(false) }
    Box(
        Modifier.fillMaxSize()
            .pointerInput(lockScreen) {
                if (lockScreen) return@pointerInput
                val speed = VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { speed.resetTracking() },
                    onDragEnd = {
                        val flung = speed.calculateVelocity().y > 1_800f
                        if (pull.value > size.height / 5f || (flung && pull.value > 0f)) close()
                        else pullScope.launch { pull.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) }
                    },
                    onDragCancel = { pullScope.launch { pull.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) } },
                ) { c, dy ->
                    c.consume()
                    speed.addPosition(c.uptimeMillis, c.position)
                    pullScope.launch { pull.snapTo((pull.value + dy).coerceAtLeast(0f)) }
                }
            }
            .graphicsLayer { translationY = pull.value }
            .background(Ink.black)
            .clickable(remember { MutableInteractionSource() }, indication = null) {},   // nothing under it takes a tap
    ) {
        val cover = rememberCover(n.song.cover, 1200)
        val stationColor = remember(n.song.id, n.song.kind) { if (n.song.kind == "station") Color(StationSleeve.colorOf(n.song.id)) else null }
        val accent by animateColorAsState(stationColor ?: cover?.accent ?: Ink.ink, tween(Motion.ENTER), label = "accent")
        Box(Modifier.fillMaxSize()) { Backdrop(cover, n) }
        val sing by Lyrics.on.collectAsState()
        val lines = rememberLines(n.song, sing)
        val lyric = rememberLyric(n, lines)
        val fullScreen by PlayerLook.fullScreen.collectAsState()
        val marqueeOn by PlayerLook.marquee.collectAsState()
        val nameSize by PlayerLook.nameSize.collectAsState()
        val look by Looks.on.collectAsState()
        val mixing by Automix.mixing.collectAsState()
        val mixMode by Automix.mode.collectAsState()
        val mixThrough by produceState<Float?>(null, mixing, n.playing) {
            val m = mixing
            if (m == null) { value = null; return@produceState }
            while (true) {
                val t = m.through(nowMs())
                value = t
                if (t == null || !n.playing) break
                delay(33)
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val wide = maxWidth >= 680.dp && maxWidth > maxHeight
            val maxW = maxWidth
            val maxH = maxHeight
            if (wide) {
                WidePlayer(
                    n = n,
                    cover = cover,
                    accent = accent,
                    look = look,
                    fullScreen = fullScreen,
                    marqueeOn = marqueeOn,
                    nameSize = nameSize,
                    sing = sing,
                    lines = lines,
                    lyric = lyric,
                    scrub = scrub,
                    dir = dir,
                    onDir = { dir = it },
                    mixing = mixing,
                    mixMode = mixMode,
                    mixThrough = mixThrough,
                    maxW = maxW,
                    maxH = maxH,
                    onLock = { lockScreen = true },
                    onClose = onClose,
                )
            } else {
                Column(Modifier.fillMaxSize().then(if (fullScreen) Modifier.padding(top = 10.dp) else Modifier.windowInsetsPadding(WindowInsets.statusBars))) {
                    Fit(least = 12f / 13) {
                        Centred(
                            start = { Word(if (n.count > 1) "${n.index + 1} of ${n.count}" else "queue", pixel(SMALL, SAID), touch = 10.dp) { queueUp = true } },
                            middle = { Box(Modifier.padding(10.dp)) { Sprite(SPEAKER, SAID, 2.dp) } },
                            end = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Pixel(LOCK_ICON, "lock screen", SAID) { lockScreen = true }
                                    Pixel(CLOSE, "close", SAID, onClick = onClose)
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                        )
                    }
                    val words = lyric != null
                    AnimatedContent(words, Modifier.weight(1f),
                        transitionSpec = { fadeIn(tween(Motion.ENTER, easing = Motion.expo)) togetherWith fadeOut(tween(Motion.EXIT, easing = Motion.expo)) },
                        label = "lyrics") { withLyrics ->
                        Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                            Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                                if (withLyrics && lyric != null) {
                                    LyricsBlock(lyric, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp, bottom = 20.dp))
                                    Scrubber(n, accent, scrub, line = 2.dp, mixing = mixing, mixThrough = mixThrough)
                                    Song(n, dir, scrub, 96.dp, small = true, mixing = mixing, mixThrough = mixThrough, onBack = { dir = -1 }, onNext = { dir = 1 })
                                    Spacer(Modifier.height(12.dp))
                                } else Box(Modifier.fillMaxSize()) {
                                    val body = @Composable { room: Dp ->
                                        Column {
                                            Scrubber(n, accent, scrub, mixing = mixing, mixThrough = mixThrough)
                                            Song(n, dir, scrub, room, mixing = mixing, mixThrough = mixThrough, onBack = { dir = -1 }, onNext = { dir = 1 })
                                        }
                                    }
                                    SubcomposeLayout(Modifier.fillMaxSize()) { c ->
                                        val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                                        val whole = subcompose("whole") { body(Dp.Infinity) }.map { it.measure(loose) }
                                        val over = whole.sumOf { it.height } - c.maxHeight
                                        val placed = if (over <= 0) whole else {
                                            val side = minOf(c.maxWidth.toDp(), 420.dp)
                                            val room = (side - over.toDp() - 4.dp).coerceAtLeast(140.dp)
                                            subcompose("fit") { body(room) }.map { it.measure(loose) }
                                        }
                                        val h = placed.sumOf { it.height }
                                        val top = ((c.maxHeight - h).coerceAtLeast(0) / 1.4f).toInt()
                                        layout(c.maxWidth, c.maxHeight) { var y = top; placed.forEach { it.place(0, y); y += it.height } }
                                    }
                                }
                            }
                        }
                    }
                    // active crossfade / automix progress banner above controls
                    AnimatedVisibility(
                        visible = mixing != null && mixThrough != null,
                        enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                        exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
                    ) {
                        val m = mixing
                        val through = mixThrough
                        if (m != null && through != null) MixBar(m, n.song, through, accent)
                    }
                    // full-bleed controls over a soft gradient scrim so album art / animated Canvas runs full screen behind
                    Column(
                        Modifier.fillMaxWidth()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color.Transparent,
                                    0.25f to Ink.black.copy(alpha = 0.56f),
                                    0.72f to Ink.black.copy(alpha = 0.82f),
                                    1f to Ink.black.copy(alpha = 0.94f),
                                ),
                            )
                            .then(if (fullScreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                            .padding(top = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically) {
                            Pixel(SHUFFLE, if (n.shuffle) "shuffle, on" else "shuffle, off", if (n.shuffle) Ink.ink else OFF) { Sound.shuffle() }
                            Pixel(BACK, "back", Ink.ink, cell = 3.dp) { dir = -1; Sound.previous() }
                            Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                            Pixel(NEXT, "next", Ink.ink, cell = 3.dp) { dir = 1; Sound.next() }
                            Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF) { Sound.repeat() }
                        }
                        Spacer(Modifier.height(8.dp))
                        Box(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                            Fit(least = 12f / 14) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Word("up next", pixel(14.sp, SAID), touch = 10.dp) { queueUp = true }
                                    val none = sing && lines?.isEmpty() == true
                                    Word(if (none) "no lyrics" else "lyrics", pixel(14.sp, if (sing && !none) Ink.ink else OFF), touch = 10.dp) { Lyrics.toggle() }
                                    val mixLabel = when (mixMode) { Automix.AUTOMIX -> "automix"; Automix.CROSSFADE -> "xfade"; else -> "mix off" }
                                    Word(mixLabel, pixel(14.sp, if (mixMode != Automix.OFF) Ink.ink else OFF), touch = 10.dp) { Automix.cycleMode() }
                                    Word("stop", pixel(14.sp, if (n.playing) SAID else OFF), touch = 10.dp) { Sound.stop(); onClose() }
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        val artistSp = when (nameSize) { "small" -> 88.sp; "large" -> 152.sp; else -> 120.sp }
                        if (marqueeOn) Marquee(n.song.artist, n.playing, Modifier.fillMaxWidth()
                            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }), size = artistSp)
                        else BasicText(
                            n.song.artist.uppercase(),
                            style = headline(artistSp * 0.45f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }),
                        )
                    }
                }
            }
        }
        AnimatedVisibility(
            queueUp,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .06f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .04f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) { QueuePage { queueUp = false } }
        AnimatedVisibility(
            lockScreen,
            enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            LockScreenOverlay(
                n = n,
                cover = cover,
                accent = accent,
                scrub = scrub,
                lyric = lyric,
                mixing = mixing,
                mixThrough = mixThrough,
                onUnlock = { lockScreen = false },
            )
        }
    }
}

/**
 * iPad landscape player matching Desktop PlayerPage: left cover with dither shadow and top scrubber, right track
 * metadata + controls + inline AutoMix scrubber + inline tabs (RECORD / LYRICS / UP NEXT / NOTES), and full-width
 * marquee at the foot.
 */
@Composable
private fun WidePlayer(
    n: Now,
    cover: Art?,
    accent: Color,
    look: Look,
    fullScreen: Boolean,
    marqueeOn: Boolean,
    nameSize: String,
    sing: Boolean,
    lines: List<Line>?,
    lyric: Lyric?,
    scrub: Scrub,
    dir: Int,
    onDir: (Int) -> Unit,
    mixing: Automix.Mixing?,
    mixMode: String,
    mixThrough: Float?,
    maxW: Dp,
    maxH: Dp,
    onLock: () -> Unit,
    onClose: () -> Unit,
) {
    val artistSp = when (nameSize) { "small" -> 104.sp; "large" -> 164.sp; else -> 140.sp }
    val footReserve = if (marqueeOn) (artistSp.value * 1.12f).dp else 74.dp
    val tabs = remember(n.song.kind) {
        if (n.song.kind == "station" || n.song.kind == "episode") listOf("lyrics", "up next", "notes")
        else listOf("record", "lyrics", "up next", "notes")
    }
    var chosenTab by remember { mutableStateOf("up next") }
    val panel = chosenTab.takeIf { it in tabs } ?: "up next"
    val queue by Sound.songs.collectAsState()
    val radio by Sound.radio.collectAsState()
    val density = LocalDensity.current.density

    Box(Modifier.fillMaxSize().then(if (fullScreen) Modifier.padding(top = 8.dp) else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))) {
        // full-width artist marquee at the foot
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            if (marqueeOn) Marquee(
                n.song.artist,
                n.playing,
                Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }),
                size = artistSp,
            ) else BasicText(
                n.song.artist.uppercase(),
                style = headline(artistSp * 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 12.dp)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }),
            )
        }

        Column(Modifier.fillMaxSize()) {
            // top bar (speaker + close at top right, matching Desktop)
            Row(
                Modifier.fillMaxWidth().padding(start = 32.dp, end = 24.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                Box(Modifier.padding(10.dp)) { Sprite(SPEAKER, SAID, 2.dp) }
                Spacer(Modifier.width(4.dp))
                Pixel(LOCK_ICON, "lock screen", SAID, onClick = onLock)
                Spacer(Modifier.width(4.dp))
                Pixel(CLOSE, "close", SAID, onClick = onClose)
            }

            // two-column main stage
            val bodyH = (maxH - footReserve - 56.dp).coerceAtLeast(220.dp)
            val side = minOf((bodyH - 28.dp) / 1.05f, maxW * 0.42f, 440.dp).coerceAtLeast(160.dp)
            val off = side * 0.05f
            Row(
                Modifier.weight(1f).fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 4.dp, bottom = footReserve),
            ) {
                // LEFT: scrubber along top edge + cover with dither shadow offset down & right
                Column(Modifier.width(side + off)) {
                    Scrubber(n, accent, scrub, line = 1.dp, modifier = Modifier.width(side), mixing = mixing, mixThrough = mixThrough)
                    AnimatedContent(
                        targetState = n,
                        contentKey = { it.song.id + it.index },
                        transitionSpec = {
                            if (mixing?.intoId == targetState.song.id) {
                                ContentTransform(
                                    fadeIn(tween(Motion.ENTER, easing = Motion.expo)) + scaleIn(tween(Motion.ENTER, easing = Motion.expo), initialScale = 0.96f),
                                    fadeOut(tween(Motion.EXIT, easing = Motion.expo)) + scaleOut(tween(Motion.EXIT, easing = Motion.expo), targetScale = 0.96f),
                                )
                            } else ContentTransform(
                                slideInHorizontally(tween(Motion.ENTER, easing = Motion.expo)) { it / 3 * dir } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                                slideOutHorizontally(tween(Motion.EXIT, easing = Motion.expo)) { -it / 3 * dir } + fadeOut(tween(Motion.EXIT)),
                            )
                        },
                        label = "push-wide-desktop",
                    ) { t ->
                        val liveT by rememberUpdatedState(t)
                        val tCover = rememberCover(t.song.cover, 600)
                        val ditherImg by produceState<ImageBitmap?>(null, tCover, side) {
                            val art = tCover ?: return@produceState
                            value = Here.off { Looks.draw(art.image, Look.DITHER, art.accent, side.value * density, density) }
                        }
                        Box(Modifier.size(side + off)) {
                            if (t.song.kind != "station" && look == Look.PLAIN) {
                                ditherImg?.let { img ->
                                    Image(img, null, Modifier.offset(off, off).size(side), contentScale = ContentScale.Crop, filterQuality = FilterQuality.None)
                                }
                            }
                            Sleeve(t, side, Modifier.clickwheel({ liveT }, scrub, { onDir(-1) }, { onDir(1) }), mixing, mixThrough)
                        }
                    }
                }

                Spacer(Modifier.width(44.dp))

                // RIGHT: song title + heart, artist/album, controls + automix word, inline scrubber, tabs + panel content
                Column(Modifier.weight(1f).fillMaxHeight().padding(top = 18.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        FadeText(
                            n.song.title.uppercase(),
                            headline(38.sp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Heart(n.song, 3.dp, Modifier.padding(start = 10.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    if (n.song.kind != "station" && n.song.kind != "episode") {
                        Word(n.song.artist.lowercase(), pixel(14.sp), touch = 2.dp) { openArtist(n.song) }
                    } else {
                        BasicText(n.song.artist.lowercase(), style = pixel(14.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (n.song.album.isNotBlank() && n.song.kind != "episode") {
                        if (n.song.albumId.isNotBlank()) {
                            Word(n.song.album.lowercase(), pixel(13.sp, Ink.mid), touch = 2.dp) {
                                Pages.player = false
                                Pages.open(Page.Record(Album(n.song.albumId, n.song.album, n.song.artist, n.song.cover, 0, youtube = n.song.kind == "youtube")))
                            }
                        } else {
                            BasicText(n.song.album.lowercase(), style = pixel(13.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    Spacer(Modifier.height(18.dp))
                    // controls + automix mode toggle
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        Pixel(SHUFFLE, if (n.shuffle) "shuffle, on" else "shuffle, off", if (n.shuffle) Ink.ink else OFF) { Sound.shuffle() }
                        Pixel(BACK, "back", Ink.ink, cell = 3.dp) { onDir(-1); Sound.previous() }
                        Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                        Pixel(NEXT, "next", Ink.ink, cell = 3.dp) { onDir(1); Sound.next() }
                        Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF) { Sound.repeat() }
                        Spacer(Modifier.width(8.dp))
                        val mixLabel = when (mixMode) { Automix.AUTOMIX -> "AUTOMIX"; Automix.CROSSFADE -> "XFADE"; else -> "MIX OFF" }
                        Word(mixLabel, pixel(13.sp, if (mixMode != Automix.OFF) Ink.ink else OFF), touch = 6.dp) { Automix.cycleMode() }
                    }

                    // second scrubber line under controls (with times at ends + AutoMix tick & dotted tail)
                    if (n.song.kind != "station" && n.duration > 0) {
                        Spacer(Modifier.height(4.dp))
                        Scrubber(n, accent, scrub, line = 1.dp, showMiddle = false, reach = 8.dp, mixing = mixing, mixThrough = mixThrough)
                    } else {
                        Spacer(Modifier.height(14.dp))
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                    }

                    Spacer(Modifier.height(14.dp))
                    // inline panel tab bar
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        tabs.forEach { w ->
                            Word(w.uppercase(), pixel(13.sp, if (w == panel) Ink.ink else Ink.dim), Modifier.padding(end = 24.dp), touch = 6.dp) {
                                if (w == "lyrics" && !sing) Lyrics.toggle()
                                chosenTab = w
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        Word("STOP", pixel(13.sp, if (n.playing) SAID else OFF), touch = 6.dp) { Sound.stop(); onClose() }
                    }

                    Spacer(Modifier.height(12.dp))
                    // inline panel content
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (panel) {
                            "up next" -> WideQueuePanel(queue = queue, activeIndex = n.index, radio = radio)
                            "lyrics" -> {
                                if (!sing) {
                                    Word("turn lyrics on", pixel(13.sp), touch = 6.dp) { Lyrics.toggle() }
                                } else if (lyric == null) {
                                    val none = lines?.isEmpty() == true
                                    BasicText(if (none) "no lyrics found" else "looking for lyrics", style = pixel(13.sp, Ink.mid))
                                } else {
                                    LyricsBlock(lyric, Modifier.fillMaxSize())
                                }
                            }
                            "record" -> WideRecordPanel(n.song)
                            else -> WideNotesPanel(n.song)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WideQueuePanel(queue: List<Song>, activeIndex: Int, radio: Boolean) {
    val list = rememberLazyListState()
    LaunchedEffect(activeIndex, queue.size) {
        if (activeIndex in queue.indices) list.animateScrollToItem(activeIndex)
    }
    Column(Modifier.fillMaxSize()) {
        Word(
            if (radio) "KEEP PLAYING SIMILAR" else "STOPS AT END",
            pixel(12.sp, if (radio) Ink.ink else Ink.mid),
            Modifier.padding(bottom = 8.dp),
            touch = 4.dp,
        ) { Sound.radio(!radio) }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().feather(list), contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(queue) { i, s ->
                val on = i == activeIndex
                val played = i < activeIndex
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.jump(i) })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (on) {
                        Box(Modifier.width(2.dp).height(26.dp).background(Ink.ink))
                        Spacer(Modifier.width(10.dp))
                    } else {
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            s.title.uppercase(),
                            style = headline(16.sp, if (on) Ink.ink else if (played) Ink.dim else Ink.mid),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(
                            s.artist.lowercase(),
                            style = pixel(11.sp, if (on) Ink.ink else Ink.dim),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (s.duration > 0) {
                        BasicText(clock(s.duration), style = pixel(11.sp, if (on) Ink.ink else Ink.dim), modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun WideRecordPanel(song: Song) {
    val tracks by produceState<List<Song>?>(null, song.albumId, song.kind) {
        value = null
        if (song.albumId.isBlank()) { value = emptyList(); return@produceState }
        value = runCatching {
            if (song.kind == "youtube") Here.off { Tube.songs(Album(song.albumId, song.album, song.artist, song.cover, 0, youtube = true)) }
            else Server.songs(song.albumId)
        }.getOrDefault(emptyList())
    }
    val items = tracks
    if (items == null) {
        BasicText("reading record", style = pixel(12.sp, Ink.mid))
        return
    }
    if (items.isEmpty()) {
        BasicText("just this song from ${song.album.ifEmpty { "its record" }.lowercase()} is here", style = pixel(12.sp, Ink.mid))
        return
    }
    val list = rememberLazyListState()
    val at = items.indexOfFirst { it.id == song.id }
    LaunchedEffect(song.id, items.size) { if (at > 2) list.animateScrollToItem(at - 2) }
    LazyColumn(state = list, modifier = Modifier.fillMaxSize().feather(list), contentPadding = PaddingValues(bottom = 12.dp)) {
        itemsIndexed(items, key = { i, s -> s.id + i }) { i, s ->
            val on = i == at
            Row(
                Modifier.fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(items, i) })
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText((if (s.track > 0) s.track else i + 1).toString().padStart(2, '0'), style = headline(16.sp, if (on) Ink.ink else Ink.dim), modifier = Modifier.width(36.dp))
                BasicText(s.title.uppercase(), style = headline(17.sp, if (on) Ink.ink else Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                if (s.duration > 0) BasicText(clock(s.duration), style = pixel(11.sp, if (on) Ink.ink else Ink.dim), modifier = Modifier.padding(start = 12.dp))
            }
        }
    }
}

@Composable
private fun WideNotesPanel(song: Song) {
    val plays = remember(song.id) {
        Heard.all().count { o ->
            val t = o.optString("title"); val a = o.optString("artist")
            t.equals(song.title, ignoreCase = true) && a.equals(song.artist, ignoreCase = true)
        }
    }
    val what = listOfNotNull(
        quality(song).ifEmpty { if (song.kind == "youtube") "youtube music" else if (song.kind == "station") "radio" else "your server" },
    ).joinToString(" · ")
    val rows = listOfNotNull(
        "what it is" to what,
        song.album.takeIf { it.isNotBlank() }?.let { "from" to it },
        "you've played it" to when (plays) { 0 -> "not yet, till this one's done"; 1 -> "once"; else -> "$plays times" },
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        rows.forEach { (k, v) ->
            Column {
                BasicText(k, style = pixel(11.sp, Ink.dim))
                BasicText(v.uppercase(), style = headline(18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The times, then the AutoMix / Crossfade line filling in the cover's colour (desktop MixLine style: square playhead,
 * cut tick, dotted fade tail, and sliding crossfader during a live blend). Drag along it, or tap, to scrub.
 */
@Composable
private fun Scrubber(
    n: Now,
    accent: Color,
    scrub: Scrub,
    line: Dp = 1.dp,
    modifier: Modifier = Modifier,
    showMiddle: Boolean = true,
    reach: Dp = REACH,
    mixing: Automix.Mixing? = null,
    mixThrough: Float? = null,
) {
    var pos by remember { mutableLongStateOf(n.position) }
    LaunchedEffect(n) {
        val since = nowMs()
        while (true) { pos = n.positionNow(0, since); if (!n.playing || !n.moving) break; delay(200) }
    }
    val point by Automix.point.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val activeMix = mixing?.takeIf { it.intoId == n.song.id }
    val activeThrough = if (activeMix != null) mixThrough else null
    val oldCover = activeMix?.fromCover?.let { rememberCover(it, 300) }
    val oldAccent = oldCover?.accent ?: Ink.mid
    val activePoint = if (activeThrough == null) point?.takeIf { it.songId == n.song.id && n.duration > 0 } else null
    val shown = scrub.at ?: pos
    val frac = if (n.duration > 0) (shown.toFloat() / n.duration).coerceIn(0f, 1f) else 0f
    val times by animateColorAsState(if (scrub.at != null) Ink.ink else SAID, tween(Motion.FADE), label = "times")
    val duration by rememberUpdatedState(n.duration)
    fun where(x: Float, width: Int) = ((x / width).coerceIn(0f, 1f) * duration).toLong().coerceAtMost((duration - 500).coerceAtLeast(0))
    Column(
        modifier
            .pointerInput(Unit) {
                detectTapGestures(onPress = { o ->
                    if (duration <= 0) return@detectTapGestures
                    scrub.at = where(o.x, size.width)
                    if (tryAwaitRelease()) scrub.at?.let(Sound::seek)
                    scrub.at = null
                })
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> if (duration > 0) scrub.at = where(o.x, size.width) },
                    onDragEnd = { scrub.at?.let(Sound::seek); scrub.at = null },
                    onDragCancel = { scrub.at = null },
                ) { c, _ -> c.consume(); if (duration > 0) scrub.at = where(c.position.x, size.width) }
            }
            .padding(top = reach),
    ) {
        if (showMiddle && activeThrough == null && mixMode == Automix.AUTOMIX) {
            BeatCounter(n, Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            if (activeMix != null && activeThrough != null) {
                val mixLabel = when {
                    activeMix.bpmTo > 0.0 -> "${kotlin.math.round(activeMix.bpmFrom).toInt()} -> ${kotlin.math.round(activeMix.bpmTo).toInt()} BPM"
                    activeMix.mode == Automix.AUTOMIX -> "AUTOMIX · FADE"
                    else -> "CROSSFADE"
                }
                BasicText(mixLabel, style = pixel(SMALL, Ink.ink), modifier = Modifier.align(Alignment.CenterStart))
                BasicText("MIXING", style = pixel(SMALL, Ink.ink), modifier = Modifier.align(Alignment.CenterEnd))
            } else {
                BasicText(clock(shown), style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterStart))
                if (showMiddle) {
                    val middle = if (activePoint != null && activePoint.cutMs - shown in 0L..15_000L) {
                        "$mixMode in ${((activePoint.cutMs - shown) / 1000L + 1L)}s"
                    } else quality(n.song)
                    BasicText(middle, style = pixel(SMALL, SAID), modifier = Modifier.align(Alignment.Center))
                }
                BasicText(if (n.duration > 0) "-" + clock(n.duration - shown) else "", style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterEnd))
            }
        }
        val held = scrub.at != null
        val thick by animateDpAsState(if (held) maxOf(line, 3.dp) else line, tween(if (held) Motion.ENTER else Motion.EXIT, easing = Motion.expo), label = "line")
        Canvas(Modifier.fillMaxWidth().height(thick + 8.dp)) {
            val linePx = thick.toPx()
            val y = size.height - linePx
            val w = size.width
            if (activeThrough != null && activeMix != null) {
                val x = w * activeThrough.coerceIn(0f, 1f)
                drawRect(accent, Offset(0f, y), Size(x, linePx))
                drawRect(oldAccent, Offset(x, y), Size(w - x, linePx))
                if (activeMix.beatPeriod > 0.0) {
                    val nowMs = activeThrough * activeMix.length
                    var t = ((activeMix.beatFirst % activeMix.beatPeriod) + activeMix.beatPeriod) % activeMix.beatPeriod
                    while (t < activeMix.length) {
                        val tx = (t / activeMix.length * w).toFloat()
                        val since = nowMs - t
                        val lit = if (since < 0) 0.25f else (1f - (since / activeMix.beatPeriod).toFloat()).coerceIn(0.25f, 1f)
                        drawRect(Ink.ink.copy(alpha = lit), Offset(tx - 1.dp.toPx() / 2, y - 4.dp.toPx()), Size(1.dp.toPx(), 4.dp.toPx() + linePx))
                        t += activeMix.beatPeriod
                    }
                }
                val kw = 6.dp.toPx()
                val kh = 6.dp.toPx() + linePx
                drawRect(Ink.ink, Offset((x - kw / 2).coerceIn(0f, (w - kw).coerceAtLeast(0f)), y + linePx / 2 - kh / 2), Size(kw, kh))
            } else if (activePoint != null) {
                val cutFrac = (activePoint.cutMs.toFloat() / n.duration).coerceIn(0.02f, 0.98f)
                val cut = w * cutFrac
                drawRect(Ink.line, Offset(0f, y), Size(cut, linePx))
                drawRect(accent, Offset(0f, y), Size(w * frac.coerceAtMost(cutFrac), linePx))
                // past the mix point: dotted fade tail (desktop MixPointBar)
                val dot = 2.dp.toPx()
                var dx = cut + dot * 2
                while (dx < w) {
                    drawRect(Ink.dim, Offset(dx, y), Size(dot, linePx))
                    dx += dot * 3
                }
                // vertical cut tick
                val tickW = 1.5.dp.toPx()
                val tickH = 5.dp.toPx() + linePx
                drawRect(lerp(Ink.mid, Ink.ink, 0.5f), Offset(cut - tickW / 2, y - 5.dp.toPx()), Size(tickW, tickH))
                // square playhead knob
                val ks = (if (held) 8.dp else 6.dp).toPx()
                drawRect(accent, Offset((w * frac - ks / 2).coerceIn(0f, (w - ks).coerceAtLeast(0f)), y + linePx / 2 - ks / 2), Size(ks, ks))
            } else {
                drawRect(Ink.line, Offset(0f, y), Size(w, linePx))
                drawRect(accent, Offset(0f, y), Size(w * frac, linePx))
                if (n.duration > 0) {
                    val ks = (if (held) 8.dp else 5.dp).toPx()
                    drawRect(accent, Offset((w * frac - ks / 2).coerceIn(0f, (w - ks).coerceAtLeast(0f)), y + linePx / 2 - ks / 2), Size(ks, ks))
                }
            }
        }
    }
}

@Composable
private fun BeatCounter(n: Now, modifier: Modifier = Modifier) {
    val endsVer by Automix.endsVersion.collectAsState()
    val ends = remember(n.song.id, endsVer) { Automix.endsOf(n.song.id) } ?: return
    val head = ends.head?.takeIf { it.sure >= Beat.SURE }
    val tail = ends.tail?.takeIf { it.sure >= Beat.SURE }
    if (head == null && tail == null) return
    val less by Moves.less.collectAsState()
    var t by remember(n) { mutableLongStateOf(n.position) }
    LaunchedEffect(n, less) {
        val since = nowMs()
        t = n.positionNow(0, since)
        if (less || !n.playing || !n.moving) return@LaunchedEffect
        while (true) {
            androidx.compose.runtime.withFrameMillis { t = n.positionNow(0, since) }
        }
    }
    val late = tail != null && (t >= ends.tailFrom - 20_000L || (ends.duration > 45_000L && t >= ends.duration - 45_000L))
    val b = (if (late) tail else head) ?: tail ?: head ?: return
    val key = ((if (late) ends.tailKey else ends.headKey) ?: ends.headKey ?: ends.tailKey)?.camelot.orEmpty()
    val beats = (t - b.downbeat) / b.period
    val step = (((kotlin.math.floor(beats).toLong() % 4L) + 4L) % 4L).toInt()
    val within = (beats - kotlin.math.floor(beats)).toFloat()
    Row(modifier, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.width(52.dp).height(7.dp)) {
            val sq = 7.dp.toPx()
            val gap = (size.width - 4 * sq) / 3f
            for (i in 0 until 4) {
                val lit = if (less || !n.moving) 0f else if (i == step) 1f - within * 0.7f else 0f
                val base = if (i == 0) Ink.mid else Ink.dim
                drawRect(lerp(base, Ink.ink, lit), Offset(i * (sq + gap), 0f), Size(sq, sq))
            }
        }
        Spacer(Modifier.width(10.dp))
        BasicText("${kotlin.math.round(b.bpm).toInt()} BPM" + if (key.isNotEmpty()) "  ·  $key" else "", style = pixel(12.sp, Ink.mid))
    }
}

@Composable
private fun MixBar(m: Automix.Mixing, current: Song, through: Float, accent: Color) {
    Column(
        Modifier.fillMaxWidth().background(Ink.black).padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
                BasicText(
                    "${m.mode} · ${m.fromTitle.lowercase()} -> ${current.title.lowercase()}",
                    style = pixel(11.sp, SAID),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                )
                BasicText("${(through * 100).toInt()}%", style = pixel(11.sp, Ink.ink))
            }
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) {
                Box(Modifier.fillMaxWidth(through.coerceIn(0f, 1f)).height(2.dp).background(accent))
            }
        }
    }
}

/** The song's artist's page (the first named; none for a station or an episode), the player let down under it. */
fun openArtist(s: Song) {
    if (s.kind == "station" || s.kind == "episode") return
    val name = s.artist.split(", ", " & ", " feat. ").first().trim().ifEmpty { return }
    Pages.player = false
    Pages.open(Page.Artist(name))
}

/** What's heard, between the times (the phone's says "flac 16/44.1"): YouTube's AAC, or the server's. */
private fun quality(s: Song): String = when (s.kind) { "youtube" -> Tube.quality(s.id) ?: ""; "station" -> "live"; else -> "" }

private val REACH = 14.dp

/** The song under the line: the cover (its clickwheel) and its words. A new song pushes in (or cross-dissolves during automix). */
@Composable
private fun Song(
    n: Now,
    dir: Int,
    scrub: Scrub,
    room: Dp,
    small: Boolean = false,
    mixing: Automix.Mixing? = null,
    mixThrough: Float? = null,
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    AnimatedContent(
        targetState = n,
        contentKey = { it.song.id + it.index },
        transitionSpec = {
            if (mixing?.intoId == targetState.song.id) {
                ContentTransform(
                    fadeIn(tween(Motion.ENTER, easing = Motion.expo)) + scaleIn(tween(Motion.ENTER, easing = Motion.expo), initialScale = 0.96f),
                    fadeOut(tween(Motion.EXIT, easing = Motion.expo)) + scaleOut(tween(Motion.EXIT, easing = Motion.expo), targetScale = 0.96f),
                )
            } else ContentTransform(
                slideInHorizontally(tween(Motion.ENTER, easing = Motion.expo)) { it / 3 * dir } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                slideOutHorizontally(tween(Motion.EXIT, easing = Motion.expo)) { -it / 3 * dir } + fadeOut(tween(Motion.EXIT)),
            )
        },
        label = "push",
    ) { t ->
        val live by rememberUpdatedState(t)
        // lyrics up: the cover small (96 dp, the mini player's read as too small under the lines), the words beside it
        if (small) Row(verticalAlignment = Alignment.CenterVertically) {
            Sleeve(t, 96.dp, Modifier.clickwheel({ live }, scrub, onBack, onNext), mixing, mixThrough)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.Top) {
                    FadeText(t.song.title.uppercase(), headline(20.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Heart(t.song, 2.dp)
                }
                Spacer(Modifier.height(4.dp))
                FadeText(t.song.artist.lowercase(), pixel(SMALL, SAID), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(t.song) }))
            }
        } else Column(horizontalAlignment = Alignment.CenterHorizontally) {
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val side = minOf(maxWidth, 420.dp, room)
                Sleeve(t, side, Modifier.clickwheel({ live }, scrub, onBack, onNext), mixing, mixThrough)
            }
            Spacer(Modifier.height(20.dp))
            SongWords(t)
        }
    }
}

/** The song's words under its cover: the title (a long one sliding along its line) and the heart, the artist and record, share. */
@Composable
private fun SongWords(t: Now) {
    Column {
        Row(verticalAlignment = Alignment.Top) {
            val slides = t.playing
            FadeText(t.song.title.uppercase(), headline(32.sp), maxLines = 1, softWrap = false,
                overflow = if (slides) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).then(if (slides) Modifier.basicMarquee(iterations = Int.MAX_VALUE, repeatDelayMillis = 2_000, initialDelayMillis = 2_000) else Modifier))
            Heart(t.song, 3.dp, Modifier.padding(start = 8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            Row(Modifier.weight(1f)) {
                FadeText(t.song.artist.lowercase(), pixel(SMALL, SAID), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(t.song) }))
                if (t.song.album.isNotBlank() && t.song.kind != "episode") {
                    Spacer(Modifier.width(14.dp))
                    FadeText(
                        t.song.album.lowercase(),
                        pixel(SMALL, SAID),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).then(
                            if (t.song.albumId.isNotBlank()) Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                Pages.player = false
                                Pages.open(Page.Record(Album(t.song.albumId, t.song.album, t.song.artist, t.song.cover, 0, youtube = t.song.kind == "youtube")))
                            }) else Modifier,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun Sleeve(t: Now, side: Dp, modifier: Modifier, mixing: Automix.Mixing? = null, mixThrough: Float? = null) {
    val c = rememberCover(t.song.cover, 1200)
    val coverLook by PlayerLook.cover.collectAsState()
    val density = LocalDensity.current.density
    val pxSide = side.value * density
    val styledCover by produceState<Pair<androidx.compose.ui.graphics.ImageBitmap, Boolean>?>(null, c, coverLook, pxSide) {
        val art = c ?: return@produceState
        val lk = coverLook ?: run { value = null; return@produceState }
        value = Here.off { Looks.draw(art.image, lk, art.accent, pxSide, density) }?.let { it to lk.crisp }
    }
    val late by produceState(false, t.song.albumId) { delay(1_500); value = true }
    val activeMix = mixing?.takeIf { it.intoId == t.song.id }
    val through = if (activeMix != null) mixThrough else null
    val prevCover = activeMix?.fromCover?.let { rememberCover(it, 1200) }
    val inAlpha = if (through != null) (0.25f + 0.75f * through).coerceIn(0f, 1f) else 1f
    val inScale = if (through != null) 0.96f + 0.04f * through else 1f
    Box(modifier.size(side)) {
        if (through != null && activeMix != null) {
            val outAlpha = (1f - through).coerceIn(0f, 1f)
            val outScale = 1f - 0.04f * through
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = outAlpha; scaleX = outScale; scaleY = outScale }) {
                if (prevCover != null) Image(prevCover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
                else NameCover(activeMix.fromAlbum.ifEmpty { activeMix.fromTitle }, side)
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = inAlpha; scaleX = inScale; scaleY = inScale }) {
            if (t.song.kind == "station") StationCover(t.song, Modifier.fillMaxSize(), moving = t.playing)
            else if (styledCover != null) {
                val (img, crisp) = styledCover!!
                Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = if (crisp) FilterQuality.None else FilterQuality.Low)
            }
            else if (c != null) Image(c.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
            else if (late || t.song.cover == null) NameCover(t.song.album.ifEmpty { t.song.title }, side)
            if (t.song.kind != "station") MovingCover(t.song.artist, t.song.album, t.song.title, t.playing, Modifier.fillMaxSize())
        }
    }
}

/** The cover in its look across the whole page, with optional moving Canvas layered cleanly on top. */
@Composable
private fun Backdrop(cover: Art?, n: Now) {
    val look by Looks.on.collectAsState()
    val canvasOn by Moving.canvasOn.collectAsState()
    var canvasShown by remember(n.song.id) { mutableStateOf(false) }
    val dimStatic by animateFloatAsState(if (canvasShown) 0.42f else 1f, tween(600), label = "canvas-dim")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current.density
        val shown = maxOf(maxWidth, maxHeight).value * density
        if (n.song.kind == "station") {
            val stationRings by produceState<ImageBitmap?>(null, n.song.id, shown) {
                val cells = StationSleeve.cells(shown, density)
                value = Here.off { StationSleeve.rings(n.song.id, cells, 1f, 0) }
            }
            stationRings?.let { img ->
                Image(img, null, Modifier.fillMaxSize().graphicsLayer { alpha = 0.28f }, contentScale = ContentScale.Crop, filterQuality = FilterQuality.None)
            }
            return@BoxWithConstraints
        }
        val drawn by produceState<Pair<androidx.compose.ui.graphics.ImageBitmap, Look>?>(null, cover, look, shown) {
            if (cover == null || look == Look.PLAIN) { value = null; return@produceState }
            Here.off { Looks.draw(cover.image, look, cover.accent, shown, density) }?.let { value = it to look }
        }
        drawn?.let { (img, shape) ->
            val fade = remember(img) { Animatable(0f) }
            LaunchedEffect(img) { fade.animateTo(shape.alpha, tween(600)) }
            Image(img, null, Modifier.fillMaxSize().graphicsLayer { alpha = fade.value * dimStatic },
                alignment = BiasAlignment(0f, -0.45f), contentScale = ContentScale.Crop,
                filterQuality = if (shape.crisp) FilterQuality.None else FilterQuality.Low)
        }
        if ((canvasOn || look != Look.PLAIN) && n.song.kind != "station") {
            CanvasBehind(
                title = n.song.title,
                artist = n.song.artist,
                album = n.song.album,
                playing = n.playing,
                strength = if (look == Look.AS_IS || look == Look.PLAIN) 0.6f else look.alpha.coerceAtLeast(0.45f),
                modifier = Modifier.fillMaxSize(),
                onShown = { canvasShown = true },
            )
            if (canvasShown) Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Ink.black.copy(alpha = 0.22f),
                        0.5f to Ink.black.copy(alpha = 0.12f),
                        1f to Ink.black.copy(alpha = 0.44f),
                    ),
                ),
            )
        }
    }
}

/**
 * The iPod's clickwheel, with the cover as its hub: circle a thumb round it to scrub, clockwise forward, a tick every 15
 * degrees moving the song 5 s; letting go seeks there. It turns only once the thumb is really circling, so a straight
 * swipe never scrubs: a flick sideways is the next song (to the left) or the one before (to the right). A tap: play / pause.
 */
private fun Modifier.clickwheel(now: () -> Now, scrub: Scrub, onBack: () -> Unit, onNext: () -> Unit): Modifier = composed {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val hub = with(density) { 18.dp.toPx() }
    val flick = with(density) { 56.dp.toPx() }
    val stride = with(density) { 6.dp.toPx() }
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown()
            down.consume()
            val t = now()
            val wheel = t.duration > 0
            val centre = Offset(size.width / 2f, size.height / 2f)
            val from = t.position
            var last: Float? = null
            var turned = 0f
            var engaged: Float? = null
            var ticks = 0
            var travel = 0f
            var at = down.position
            var mark = down.position
            var way: Float? = null
            var bent = 0f
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) break
                change.consume()
                at = change.position
                travel += (change.position - change.previousPosition).getDistance()
                if (!wheel) continue
                val step = change.position - mark
                if (step.getDistance() >= stride) {
                    val w = atan2(step.y, step.x)
                    way?.let { bent += wrap(w - it) }
                    way = w; mark = change.position
                }
                val v = change.position - centre
                if (v.getDistance() < hub) { last = null; continue }
                val a = atan2(v.y, v.x)
                last?.let { turned += wrap(a - it) }
                last = a
                if (engaged == null && kotlin.math.abs(bent) >= WHEEL_ENGAGE && bent * turned > 0) engaged = turned
                val base = engaged ?: continue
                val k = ((turned - base) / WHEEL_STEP).toInt()
                if (k != ticks) {
                    ticks = k
                    scrub.at = (from + k * WHEEL_SEEK).coerceIn(0L, t.duration)
                    haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                }
            }
            val moved = at - down.position
            when {
                scrub.at != null -> { scrub.at?.let(Sound::seek); scrub.at = null }
                engaged == null && kotlin.math.abs(moved.x) > flick && kotlin.math.abs(moved.x) > kotlin.math.abs(moved.y) * 1.5f -> {
                    haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                    if (moved.x < 0) { onNext(); Sound.next() } else { onBack(); Sound.previous() }
                }
                travel < viewConfiguration.touchSlop -> Sound.toggle()
            }
        }
    }
}

private fun wrap(d: Float): Float = when {
    d > PI -> d - (2 * PI).toFloat()
    d < -PI -> d + (2 * PI).toFloat()
    else -> d
}

private val WHEEL_STEP = (PI / 12).toFloat()
private const val WHEEL_SEEK = 5_000L
private val WHEEL_ENGAGE = (PI / 3).toFloat()

/** The pixel speaker: a cabinet, its tweeter over its woofer. */
private val SPEAKER = listOf("##########", "#........#", "#...##...#", "#...##...#", "#........#", "#..####..#", "#.#....#.#", "#.#.##.#.#",
    "#.#.##.#.#", "#.#....#.#", "#..####..#", "#........#", "##########")
/** The player's controls as pixels, on the speaker's grid. Play and pause nine high, back and next seven (at 3 dp). */
private val BACK = listOf("#...#", "#..##", "#.###", "#####", "#.###", "#..##", "#...#")
private val PLAY = listOf("#....", "##...", "###..", "####.", "#####", "####.", "###..", "##...", "#....")
private val PAUSE = listOf("##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##")
private val NEXT = listOf("#...#", "##..#", "###.#", "#####", "###.#", "##..#", "#...#")
private val SHUFFLE = listOf("........#..", "##....#####", "..#..#..#..", "...##......", "..#..#..#..", "##....#####", "........#..")
private val REPEAT = listOf("..#........", ".##########", "#.#.......#", "#.........#", "#.......#.#", "##########.", "........#..")
private val REPEAT_ONE = listOf("..#........", ".##########", "#.#.......#", "#....#....#", "#.......#.#", "##########.", "........#..")
/** close: the player goes down, as it's pulled. Also the menu's chevron. */
val CLOSE = listOf("##...##", ".##.##.", "..###..", "...#...")
private val LOCK_ICON = listOf(
    "..###..",
    ".#...#.",
    ".#...#.",
    "#######",
    "###.###",
    "###.###",
    "#######",
)

/**
 * Full-screen iOS Lock Screen / StandBy album animation view: edge-to-edge animated album cover (Apple Music
 * `.m3u8` / Spotify Canvas `.mp4` or breathing high-res sleeve), large iOS Lock Screen date & clock, live synced
 * lyric / AutoMix badge, frosted dark Now Playing card, and swipe-up / tap-to-unlock.
 */
@Composable
private fun LockScreenOverlay(
    n: Now,
    cover: Art?,
    accent: Color,
    scrub: Scrub,
    lyric: Lyric?,
    mixing: Automix.Mixing?,
    mixThrough: Float?,
    onUnlock: () -> Unit,
) {
    DisposableEffect(Unit) {
        setKeepScreenOn(true)
        onDispose { setKeepScreenOn(false) }
    }

    val less by Moves.less.collectAsState()
    var clockPartsNow by remember { mutableStateOf(clockParts()) }
    LaunchedEffect(Unit) {
        while (true) {
            clockPartsNow = clockParts()
            delay(1_000)
        }
    }

    var motionPhase by remember { mutableStateOf(0f) }
    LaunchedEffect(n.playing, n.moving, less) {
        if (less || !n.playing || !n.moving) return@LaunchedEffect
        var lastMs = 0L
        while (true) {
            androidx.compose.runtime.withFrameMillis { ms ->
                if (lastMs > 0L) motionPhase += ((ms - lastMs).coerceIn(0L, 100L) / 1000f) * 0.35f
                lastMs = ms
            }
        }
    }

    var videoShown by remember(n.song.id) { mutableStateOf(false) }
    var chromeHidden by remember { mutableStateOf(false) }
    val unlock by rememberUpdatedState(onUnlock)
    val lift = remember { Animatable(0f) }
    val liftScope = rememberCoroutineScope()

    Box(
        Modifier.fillMaxSize()
            .background(Ink.black)
            .pointerInput(Unit) {
                val speed = VelocityTracker()
                detectVerticalDragGestures(
                    onDragStart = { speed.resetTracking() },
                    onDragEnd = {
                        val flungUp = speed.calculateVelocity().y < -1_500f
                        if (lift.value < -84.dp.toPx() || (flungUp && lift.value < 0f)) unlock()
                        else liftScope.launch { lift.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) }
                    },
                    onDragCancel = { liftScope.launch { lift.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) } },
                ) { c, dy ->
                    c.consume()
                    speed.addPosition(c.uptimeMillis, c.position)
                    liftScope.launch { lift.snapTo((lift.value + dy).coerceAtMost(0f)) }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures { chromeHidden = !chromeHidden }
            }
            .graphicsLayer { translationY = lift.value },
    ) {
        // 1. Full-screen animated album artwork (breathing high-res cover / station rings + .m3u8 / .mp4 motion on top)
        val scale = if (less) 1f else 1.06f + 0.045f * sin(motionPhase)
        val tx = if (less) 0f else 14f * sin(motionPhase * 0.7f)
        val ty = if (less) 0f else 14f * cos(motionPhase * 0.55f)
        val stillAlpha by animateFloatAsState(if (videoShown) 0.35f else 1f, tween(600), label = "lock-still")

        if (n.song.kind == "station") {
            StationCover(n.song, Modifier.fillMaxSize(), moving = n.playing)
        } else {
            cover?.let { art ->
                Image(
                    art.image,
                    null,
                    Modifier.fillMaxSize().graphicsLayer {
                        alpha = stillAlpha
                        scaleX = scale
                        scaleY = scale
                        translationX = tx
                        translationY = ty
                    },
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.Medium,
                )
            }
            LockMotionArt(
                title = n.song.title,
                artist = n.song.artist,
                album = n.song.album,
                playing = n.playing,
                modifier = Modifier.fillMaxSize(),
                onShown = { videoShown = true },
            )
        }

        // Top & bottom contrast gradients so iOS clock and bottom Now Playing card stay crisp over bright artwork
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Ink.black.copy(alpha = 0.52f),
                    0.28f to Ink.black.copy(alpha = 0.14f),
                    0.56f to Color.Transparent,
                    0.78f to Ink.black.copy(alpha = 0.42f),
                    1f to Ink.black.copy(alpha = 0.84f),
                ),
            ),
        )

        // 2. Top iOS Lock Screen date + giant clock + subtle AutoMix / synced lyric line
        val clockShadow = remember { Shadow(color = Ink.black.copy(alpha = 0.6f), offset = Offset(0f, 4f), blurRadius = 18f) }
        Column(
            Modifier.align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(top = 24.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText(
                clockPartsNow.first.uppercase(),
                style = pixel(13.sp, Ink.ink.copy(alpha = 0.9f)).copy(shadow = clockShadow),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            BasicText(
                clockPartsNow.second,
                style = headline(78.sp, Ink.ink).copy(shadow = clockShadow),
                maxLines = 1,
            )
            val activeLyric = lyric?.lines?.getOrNull(lyric.index)?.words?.takeIf { it.isNotBlank() }
            val activeMix = mixing?.takeIf { it.intoId == n.song.id }
            val badge = when {
                activeMix != null && mixThrough != null -> if (activeMix.bpmTo > 0.0) {
                    "AUTOMIX  ·  ${kotlin.math.round(activeMix.bpmFrom).toInt()} -> ${kotlin.math.round(activeMix.bpmTo).toInt()} BPM"
                } else "AUTOMIX"
                activeLyric != null -> activeLyric
                else -> null
            }
            if (badge != null) {
                Spacer(Modifier.height(10.dp))
                BasicText(
                    badge,
                    style = pixel(12.sp, Ink.ink.copy(alpha = 0.86f)).copy(textAlign = TextAlign.Center, shadow = clockShadow),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 360.dp),
                )
            }
        }

        // 3. Bottom frosted dark Now Playing card + unlock pill
        Column(
            Modifier.align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                visible = !chromeHidden,
                enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
            ) {
                Column(
                    Modifier.widthIn(max = 460.dp)
                        .fillMaxWidth()
                        .background(Ink.black.copy(alpha = 0.68f))
                        .border(1.dp, Ink.ink.copy(alpha = 0.18f))
                        .clickable(remember { MutableInteractionSource() }, indication = null) {}
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Sleeve(n, 48.dp, Modifier, mixing, mixThrough)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(
                                n.song.title.uppercase(),
                                style = headline(16.sp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.basicMarquee(),
                            )
                            Spacer(Modifier.height(2.dp))
                            BasicText(
                                n.song.artist.lowercase(),
                                style = pixel(12.sp, SAID),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Heart(n.song, 2.dp, Modifier.padding(start = 6.dp))
                    }
                    if (n.song.kind != "station" && n.duration > 0) {
                        Scrubber(n, accent, scrub, line = 2.dp, reach = 10.dp, mixing = mixing, mixThrough = mixThrough)
                    } else {
                        Spacer(Modifier.height(10.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pixel(SHUFFLE, if (n.shuffle) "shuffle, on" else "shuffle, off", if (n.shuffle) Ink.ink else OFF) { Sound.shuffle() }
                        Pixel(BACK, "back", Ink.ink, cell = 3.dp) { Sound.previous() }
                        Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                        Pixel(NEXT, "next", Ink.ink, cell = 3.dp) { Sound.next() }
                        Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF) { Sound.repeat() }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                Modifier
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onUnlock))
                    .background(Ink.black.copy(alpha = 0.5f))
                    .border(1.dp, Ink.ink.copy(alpha = 0.16f))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Sprite(LOCK_ICON, Ink.ink.copy(alpha = 0.85f), 1.5.dp)
                Spacer(Modifier.width(8.dp))
                BasicText("UNLOCK", style = pixel(12.sp, Ink.ink.copy(alpha = 0.85f)))
            }
        }
    }
}

/** A pixel control: dimmer while pressed (as a word is), felt, room round it to touch. */
@Composable
fun Pixel(rows: List<String>, name: String, colour: Color, modifier: Modifier = Modifier, cell: Dp = 2.dp, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val c by animateColorAsState(if (pressed) Ink.mid else colour, tween(Motion.FADE), label = name)
    Box(modifier.clickable(src, indication = null, onClick = felt(then = onClick)).padding(horizontal = cell * 4, vertical = cell * 6)) { Sprite(rows, c, cell) }
}

/**
 * At the foot (matching Desktop MiniPlayer bar): AutoMix progress + cut tick + dotted tail along top edge; cover,
 * title/artist, full controls on iPad/wide, Heart, NOW (compact floating drawer), and MORE (Desktop BarMenu).
 */
@Composable
fun MiniPlayer(n: Now, onOpen: () -> Unit) {
    val cover = rememberCover(n.song.cover, 400)
    val accent = if (n.song.kind == "station") Color(StationSleeve.colorOf(n.song.id)) else (cover?.accent ?: Ink.ink)
    val mixing by Automix.mixing.collectAsState()
    val point by Automix.point.collectAsState()
    var pos by remember { mutableLongStateOf(n.position) }
    LaunchedEffect(n) { val since = nowMs(); while (true) { pos = n.positionNow(0, since); if (!n.playing || !n.moving) break; delay(250) } }
    val mixThrough by produceState<Float?>(null, mixing, n.playing) {
        val m = mixing
        if (m == null) { value = null; return@produceState }
        while (true) {
            val t = m.through(nowMs())
            value = t
            if (t == null || !n.playing) break
            delay(33)
        }
    }
    val activeMix = mixing?.takeIf { it.intoId == n.song.id }
    val activeThrough = if (activeMix != null) mixThrough else null
    val oldCover = activeMix?.fromCover?.let { rememberCover(it, 300) }
    val oldAccent = oldCover?.accent ?: Ink.mid
    val activePoint = if (activeThrough == null) point?.takeIf { it.songId == n.song.id && n.duration > 0 } else null
    val frac = if (n.duration > 0) (pos.toFloat() / n.duration).coerceIn(0f, 1f) else 0f
    var moreOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        // what scrolls under it softens just above it
        LocalFrost.current?.let { Box(Modifier.fillMaxWidth().height(BAND).softEdge(it, towardBottom = true)) }
        Column(
            Modifier.fillMaxWidth().background(Ink.black).windowInsetsPadding(WindowInsets.navigationBars)
                .padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // AutoMix-aware top bar progress line (matching image-4.png)
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val linePx = 1.dp.toPx()
                val y = 1.dp.toPx()
                val w = size.width
                if (activeThrough != null) {
                    val x = w * activeThrough.coerceIn(0f, 1f)
                    drawRect(accent, Offset(0f, y), Size(x, linePx))
                    drawRect(oldAccent, Offset(x, y), Size(w - x, linePx))
                } else if (activePoint != null) {
                    val cutFrac = (activePoint.cutMs.toFloat() / n.duration).coerceIn(0.02f, 0.98f)
                    val cut = w * cutFrac
                    drawRect(Ink.line, Offset(0f, y), Size(cut, linePx))
                    drawRect(accent, Offset(0f, y), Size(w * frac.coerceAtMost(cutFrac), linePx))
                    val dot = 2.dp.toPx()
                    var dx = cut + dot * 2
                    while (dx < w) {
                        drawRect(Ink.dim, Offset(dx, y), Size(dot, linePx))
                        dx += dot * 3
                    }
                    drawRect(Ink.mid, Offset(cut - 0.75.dp.toPx(), 0f), Size(1.5.dp.toPx(), 4.dp.toPx()))
                } else {
                    drawRect(Ink.line, Offset(0f, y), Size(w, linePx))
                    drawRect(accent, Offset(0f, y), Size(w * frac, linePx))
                }
            }
            Spacer(Modifier.height(6.dp))
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = maxWidth >= 680.dp
                Row(
                    Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onOpen)),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // LEFT: cover + title + artist
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(if (wide) 56.dp else 62.dp)) {
                            if (n.song.kind == "station") StationCover(n.song, Modifier.fillMaxSize(), moving = n.playing)
                            else if (cover != null) Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            else NameCover(n.song.album.ifEmpty { n.song.title }, if (wide) 56.dp else 62.dp)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(n.song.title.uppercase(), style = headline(if (wide) 18.sp else 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(3.dp))
                            val sub = activeMix?.let { "${it.mode} from ${it.fromTitle.lowercase()}" } ?: n.song.artist.lowercase()
                            BasicText(sub, style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }

                    // CENTER (iPad / wide): transport controls matching image-4.png
                    if (wide) {
                        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Pixel(SHUFFLE, "shuffle", if (n.shuffle) Ink.ink else OFF, cell = 2.dp) { Sound.shuffle() }
                            Pixel(BACK, "back", Ink.ink, cell = 2.dp) { Sound.previous() }
                            Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 2.dp) { Sound.toggle() }
                            Pixel(NEXT, "next", Ink.ink, cell = 2.dp) { Sound.next() }
                            Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF, cell = 2.dp) { Sound.repeat() }
                        }
                    }

                    // RIGHT: heart + play/pause (compact) + NOW + MORE
                    Row(
                        modifier = if (wide) Modifier.weight(1f) else Modifier,
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Heart(n.song, if (wide) 3.dp else 2.5.dp)
                        if (!wide) {
                            Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 2.dp) { Sound.toggle() }
                        }
                        Word(
                            "now",
                            pixel(13.sp, if (Pages.nowOpen) Ink.ink else Ink.mid),
                            Modifier.padding(start = 6.dp),
                            touch = 8.dp,
                        ) { Pages.nowOpen = !Pages.nowOpen }
                        Box {
                            Word(
                                "more",
                                pixel(13.sp, if (moreOpen) Ink.ink else Ink.mid),
                                Modifier.padding(start = 10.dp),
                                touch = 8.dp,
                            ) { moreOpen = !moreOpen }
                            if (moreOpen) MoreMenu(
                                n = n,
                                accent = accent,
                                onClose = { moreOpen = false },
                                onOpenQueue = { Pages.nowOpen = false; Pages.queue = true },
                                onOpenNow = { Pages.nowOpen = true },
                                onOpenPlayer = { Pages.nowOpen = false; onOpen() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Desktop's MORE popup menu (image-6.png): UP NEXT, STOP, SIMILAR, TRANSITION, MINI PLAYER, FULL SCREEN,
 * SLEEP timers, and SAVE UP NEXT AS A LIST.
 */
@Composable
private fun MoreMenu(
    n: Now,
    accent: Color,
    onClose: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenNow: () -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val radio by Sound.radio.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val sleepAt by Sleep.at.collectAsState()
    val queue by Sound.songs.collectAsState()
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }

    val groups = listOfNotNull(
        listOf(
            "up next" to onOpenQueue,
            "stop" to { Sound.stop(); Pages.nowOpen = false },
        ),
        listOf(
            "similar: ${if (radio) "on" else "off"}" to { Sound.radio(!radio) },
            "transition: ${if (mixMode == Automix.OFF) "no fades" else mixMode}" to { Automix.cycleMode() },
        ),
        listOf(
            "mini player" to onOpenNow,
            "full screen" to { PlayerLook.setFullScreen(!PlayerLook.fullScreen.value); onOpenPlayer() },
        ),
        if (sleepAt == 0L) {
            listOf(15, 30, 60).map { m -> "sleep in $m min" to { Sleep.set(m) } } +
                listOf("sleep at the song's end" to { Sleep.set(0) })
        } else {
            listOf("${Sleep.said()} · off" to { Sleep.set(null) })
        },
        listOfNotNull(
            ("save up next as a list" to {
                val made = HereLists.make(n.song.title, queue)
                Pages.open(Page.LocalList(made.id, made.name))
            }).takeIf { queue.size > 1 },
        ),
    ).filter { it.isNotEmpty() }

    Popup(
        popupPositionProvider = object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val x = (anchorBounds.right - popupContentSize.width).coerceIn(gap, (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap))
                val y = (anchorBounds.top - popupContentSize.height - gap).coerceAtLeast(gap)
                return IntOffset(x, y)
            }
        },
        onDismissRequest = onClose,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            Modifier.width(IntrinsicSize.Max).widthIn(min = 210.dp)
                .background(Ink.black).border(1.dp, Ink.line)
                .padding(horizontal = 18.dp, vertical = 12.dp),
        ) {
            groups.forEachIndexed { g, rows ->
                if (g > 0) Box(Modifier.padding(vertical = 8.dp).fillMaxWidth().height(1.dp).background(Ink.line))
                val last = g == groups.lastIndex && g > 0 && rows.size == 1
                rows.forEach { (label, act) ->
                    BasicText(
                        label.uppercase(),
                        style = pixel(13.sp, if (last) Ink.mid else Ink.ink),
                        modifier = Modifier.fillMaxWidth()
                            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onClose(); act() })
                            .padding(vertical = 6.dp),
                    )
                }
            }
        }
    }
}

/**
 * Floating NOW drawer (matching image-5.png): AutoMix scrubber at top, small cover + song + heart, controls,
 * AUTOMIX toggle + expand to full Player, UP NEXT / STOP / SLEEP tabs, KEEP PLAYING SIMILAR + queue list.
 */
@Composable
fun NowPanel(n: Now, onClose: () -> Unit, onOpenPlayer: () -> Unit) {
    val cover = rememberCover(n.song.cover, 400)
    val accent = if (n.song.kind == "station") Color(StationSleeve.colorOf(n.song.id)) else (cover?.accent ?: Ink.ink)
    val scrub = remember { Scrub() }
    val mixMode by Automix.mode.collectAsState()
    val mixing by Automix.mixing.collectAsState()
    val sleepAt by Sleep.at.collectAsState()
    val queue by Sound.songs.collectAsState()
    val radio by Sound.radio.collectAsState()
    val mixThrough by produceState<Float?>(null, mixing, n.playing) {
        val m = mixing
        if (m == null) { value = null; return@produceState }
        while (true) {
            val t = m.through(nowMs())
            value = t
            if (t == null || !n.playing) break
            delay(33)
        }
    }
    var sleepOpen by remember { mutableStateOf(false) }

    Box(
        Modifier.fillMaxSize()
            .background(Ink.black.copy(alpha = 0.45f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onClose() },
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val wide = maxWidth >= 680.dp
            val maxH = maxHeight
            val panelMod = if (wide) {
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = 20.dp, bottom = 92.dp)
                    .width(380.dp)
                    .heightIn(max = (maxH - 116.dp).coerceAtLeast(360.dp))
            } else {
                Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 94.dp)
                    .fillMaxWidth()
                    .heightIn(max = (maxH - 120.dp).coerceAtLeast(320.dp))
            }
            Column(
                panelMod
                    .background(Ink.black)
                    .border(1.dp, Ink.line)
                    .clickable(remember { MutableInteractionSource() }, indication = null) {}
                    .padding(16.dp),
            ) {
                Scrubber(n, accent, scrub, line = 1.dp, reach = 4.dp, mixing = mixing, mixThrough = mixThrough)
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (n.song.kind == "station") StationCover(n.song, Modifier.size(64.dp), moving = n.playing)
                    else Cover(n.song.cover, 300, n.song.album.ifEmpty { n.song.title }, Modifier.size(64.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        BasicText(n.song.title.uppercase(), style = headline(18.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(3.dp))
                        BasicText(n.song.artist.lowercase(), style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Heart(n.song, 2.5.dp)
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Pixel(SHUFFLE, "shuffle", if (n.shuffle) Ink.ink else OFF, cell = 2.dp) { Sound.shuffle() }
                    Pixel(BACK, "back", Ink.ink, cell = 2.5.dp) { Sound.previous() }
                    Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 2.5.dp) { Sound.toggle() }
                    Pixel(NEXT, "next", Ink.ink, cell = 2.5.dp) { Sound.next() }
                    Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF, cell = 2.dp) { Sound.repeat() }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val mixLabel = when (mixMode) { Automix.AUTOMIX -> "AUTOMIX"; Automix.CROSSFADE -> "XFADE"; else -> "MIX OFF" }
                    Word(mixLabel, pixel(12.sp, if (mixMode != Automix.OFF) Ink.ink else Ink.mid), touch = 6.dp) { Automix.cycleMode() }
                    Spacer(Modifier.weight(1f))
                    Word("FULL PLAYER", pixel(12.sp, Ink.mid), touch = 6.dp, onClick = onOpenPlayer)
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Word("UP NEXT", pixel(12.sp, if (!sleepOpen) Ink.ink else Ink.dim), touch = 6.dp) { sleepOpen = false }
                    Word("STOP", pixel(12.sp, Ink.mid), touch = 6.dp) { Sound.stop(); onClose() }
                    Word(
                        if (sleepAt == 0L) "SLEEP" else Sleep.said().uppercase(),
                        pixel(12.sp, if (sleepOpen || sleepAt != 0L) Ink.ink else Ink.dim),
                        touch = 6.dp,
                    ) { sleepOpen = !sleepOpen }
                }
                Spacer(Modifier.height(8.dp))
                if (sleepOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60).forEach { m ->
                            Word("SLEEP IN $m MIN", pixel(13.sp), touch = 6.dp) { Sleep.set(m); sleepOpen = false }
                        }
                        Word("SLEEP AT THE SONG'S END", pixel(13.sp), touch = 6.dp) { Sleep.set(0); sleepOpen = false }
                        if (sleepAt != 0L) Word("CANCEL SLEEP", pixel(13.sp, RED), touch = 6.dp) { Sleep.set(null); sleepOpen = false }
                    }
                } else {
                    val list = rememberLazyListState()
                    LaunchedEffect(n.index, queue.size) {
                        if (n.index in queue.indices) list.animateScrollToItem(n.index)
                    }
                    Word(
                        if (radio) "KEEP PLAYING SIMILAR" else "STOPS AT END",
                        pixel(11.sp, if (radio) Ink.ink else Ink.mid),
                        Modifier.padding(bottom = 6.dp),
                        touch = 4.dp,
                    ) { Sound.radio(!radio) }
                    LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().feather(list)) {
                        itemsIndexed(queue) { i, s ->
                            val on = i == n.index
                            val played = i < n.index
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.jump(i) })
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (on) {
                                    Box(Modifier.width(2.dp).height(24.dp).background(accent))
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Spacer(Modifier.width(10.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    BasicText(
                                        s.title.uppercase(),
                                        style = headline(15.sp, if (on) Ink.ink else if (played) Ink.dim else Ink.mid),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    BasicText(
                                        s.artist.lowercase(),
                                        style = pixel(11.sp, if (on) Ink.ink else Ink.dim),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                if (s.duration > 0) {
                                    BasicText(clock(s.duration), style = pixel(11.sp, if (on) Ink.ink else Ink.dim), modifier = Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A song's synced lines and where it is in them (-1 before the first; a blank one is a gap). */
data class Lyric(val lines: List<Line>, val index: Int, val position: Long = 0L)

/** The song's lines while lyrics are on: empty for a song with none; null while looking, or off. */
@Composable
fun rememberLines(s: Song, on: Boolean): List<Line>? {
    val lines by produceState<List<Line>?>(null, s.id, on) {
        value = null
        if (!on || s.kind == "station" || s.kind == "episode") return@produceState
        while (true) {
            value = Here.off { runCatching { Lyrics.of(s) }.getOrNull() }
            if (value != null) break
            delay(60_000)   // out of reach: asked again in a minute
        }
    }
    return lines
}

/** Where the song is in its lines (read every tenth of a second while it plays); null for none, or off. */
@Composable
fun rememberLyric(n: Now, lines: List<Line>?): Lyric? {
    val pos by produceState(n.position, n) {
        val since = nowMs()
        while (true) { value = n.positionNow(0, since); if (!n.playing || !n.moving) break; delay(100) }
    }
    val all = lines
    if (all.isNullOrEmpty()) return null
    return Lyric(all, all.indexOfLast { it.at <= pos + Lyrics.LEAD }, pos)
}

/**
 * The lines, as the phone's: the one being sung big, its words lighting dim to ink as they're sung; the one before
 * small and dim above, the next ones dim below. A new line lifts the block a drift and fades it in. A long line is set
 * a size smaller, never cut. A finger on them shows them all, scrolled by it, the sung one lit, a tap on one plays from
 * there; let go a few seconds and they follow the song again. Words with no times: all of them, scrolled.
 */
@Composable
private fun LyricsBlock(l: Lyric, modifier: Modifier) {
    val drift = with(LocalDensity.current) { Motion.drift.roundToPx() }
    val scroll = androidx.compose.foundation.rememberScrollState()
    val scope = rememberCoroutineScope()
    var touched by remember { mutableLongStateOf(0L) }
    val untimed = l.lines.firstOrNull()?.let { it.at < 0 } == true
    LaunchedEffect(touched) {
        if (touched == 0L) return@LaunchedEffect
        delay(4_000)
        if (!scroll.isScrollInProgress) touched = 0L
    }
    val drag = androidx.compose.foundation.gestures.rememberDraggableState { d -> touched = nowMs(); scroll.dispatchRawDelta(-d) }
    val lyricsSize by PlayerLook.lyricsSize.collectAsState()
    val sizeMul = when (lyricsSize) { "small" -> 0.82f; "large" -> 1.18f; else -> 1.0f }
    BoxWithConstraints(
        modifier.clipToBounds().feather({ if (touched != 0L || (untimed && scroll.value > 0)) 1f else 0f }, { 1f })
            .draggable(drag, androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { v ->
                touched = nowMs()
                scope.launch { scroll.animateScrollBy(-v * .25f, tween(Motion.ENTER * 3, easing = Motion.expo)) }
            }),
    ) {
        val k = minOf(maxHeight / 330.dp, maxWidth / 380.dp).coerceIn(.6f, 1.15f) * sizeMul
        val lines = l.lines
        androidx.compose.animation.Crossfade(untimed || touched != 0L, animationSpec = tween(Motion.ENTER, easing = Motion.expo), label = "all") { all ->
            if (all) {
                val tops = remember { HashMap<Int, Int>() }
                val above = with(LocalDensity.current) { 120.dp.roundToPx() }
                LaunchedEffect(Unit) {
                    if (untimed) return@LaunchedEffect
                    androidx.compose.runtime.withFrameNanos { }
                    tops[l.index]?.let { scroll.scrollTo((it - above).coerceAtLeast(0)) }
                }
                Column(Modifier.fillMaxWidth().verticalScroll(scroll, enabled = false).padding(bottom = 80.dp)) {
                    lines.forEachIndexed { i, line ->
                        if (line.words.isBlank()) { if (untimed) Spacer(Modifier.height(12.dp * k)); return@forEachIndexed }
                        BasicText(line.words.uppercase(), style = headline((if (untimed) 20.sp else 24.sp) * k, if (untimed || i == l.index) Ink.ink else Ink.dim),
                            modifier = Modifier.fillMaxWidth().onPlaced { tops[i] = it.positionInParent().y.toInt() }.then(
                                if (untimed) Modifier else Modifier.clickable(remember { MutableInteractionSource() }, indication = null,
                                    onClick = felt { Sound.seek(line.at); touched = 0L })).padding(bottom = 12.dp * k))
                    }
                }
            } else AnimatedContent(
                targetState = l.index,
                transitionSpec = {
                    (slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { drift } + fadeIn(tween(Motion.ENTER, easing = Motion.expo))) togetherWith
                        (slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { -drift } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)))
                },
                label = "line",
            ) { i ->
                val sung = lines.getOrNull(i)?.takeIf { it.words.isNotBlank() }
                // a line leaving is drawn with its own number over the next song's lyrics (a mix changes them under it): read
                // as far as they go (line 80 of 28 crashed the computer, 2026-11-08)
                val before = (i - 1 downTo 0).asSequence().mapNotNull { lines.getOrNull(it) }.firstOrNull { it.words.isNotBlank() }?.takeIf { sung != null }
                val after = (i + 1 until lines.size).asSequence().map { lines[it] }.filter { it.words.isNotBlank() }.take(3).toList()
                Column(Modifier.fillMaxWidth()) {
                    before?.let {
                        BasicText(it.words.uppercase(), style = headline(20.sp * k, Ink.dim))
                        Spacer(Modifier.height(16.dp * k))
                    }
                    sung?.let {
                        val size = when { it.words.length > 90 -> 28.sp; it.words.length > 48 -> 34.sp; else -> 44.sp }
                        if (it.parts.isNotEmpty()) BasicText(
                            androidx.compose.ui.text.buildAnnotatedString {
                                it.parts.forEach { (at, w) ->
                                    withStyle(androidx.compose.ui.text.SpanStyle(color = if (at <= l.position + Lyrics.LEAD) Ink.ink else Ink.dim)) { append(w.uppercase()) }
                                }
                            },
                            style = headline(size * k),
                        )
                        else FadeText(it.words.uppercase(), headline(size * k), from = Ink.dim)
                        Spacer(Modifier.height(18.dp * k))
                    }
                    after.forEach {
                        BasicText(it.words.uppercase(), style = headline(24.sp * k, Ink.dim))
                        Spacer(Modifier.height(12.dp * k))
                    }
                }
            }
        }
    }
}
