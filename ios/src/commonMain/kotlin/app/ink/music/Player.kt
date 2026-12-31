package app.ink.music

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.foundation.layout.displayCutout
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
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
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
private val TOP = 15.sp
private val SAID = Ink.ink.copy(alpha = .75f)
private val OFF = Ink.ink.copy(alpha = .32f)
/** The soft strip over a black bar (the phone's BAND). */
val BAND = 16.dp

/** A scrub in progress (`at`, the finger's), shared by the line and the clickwheel. */
private class Scrub { var at by mutableStateOf<Long?>(null) }

/** Where it is now, read between the player's half-second ticks (a playing song's clock runs on only while audio is actually advancing, scaled by varispeed). */
private fun Now.positionNow(at: Long, since: Long): Long = if (playing && moving) (position + ((nowMs() - since) * speed).toLong()).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE) else position

private fun fmtSpeed(rate: Float): String {
    val hundredths = kotlin.math.round(rate * 100f).toInt()
    val whole = hundredths / 100
    val frac = (hundredths % 100).toString().padStart(2, '0')
    return "$whole.${frac}x"
}

private val MOOD_ALL = listOf("###.###", "###.###", "###.###", ".......", "###.###", "###.###", "###.###")
private val MOOD_SLEEP = listOf("..###.#", ".###...", "###....", "###....", "###....", ".###...", "..###..")
private val MOOD_CHILL = listOf("..#.#..", ".#.#...", ".......", "######.", "#####.#", "######.", ".####..")
private val MOOD_EXCITED = listOf("...###.", "..###..", ".####..", "######.", "..###..", ".###...", "##.....")
private val MOOD_SAD = listOf("..###..", ".#####.", "#######", ".......", ".#.#.#.", ".......", "#.#.#..")
private val MOOD_FOCUS = listOf("..###..", ".#...#.", "#.....#", "#..#..#", "#.....#", ".#...#.", "..###..")
private val MOOD_PARTY = listOf("..#####", "..#...#", "..#...#", ".##..##", "###.###", ".##..##", ".......")

internal fun moodSprite(m: Tube.UpMood): List<String> = when (m) {
    Tube.UpMood.ALL -> MOOD_ALL
    Tube.UpMood.SLEEP -> MOOD_SLEEP
    Tube.UpMood.CHILL -> MOOD_CHILL
    Tube.UpMood.EXCITED -> MOOD_EXCITED
    Tube.UpMood.SAD -> MOOD_SAD
    Tube.UpMood.FOCUS -> MOOD_FOCUS
    Tube.UpMood.PARTY -> MOOD_PARTY
}

private val MOOD_OK = listOf("....#", "...##", "#.##.", ".##..", "..#..")
private val MOOD_NONE = listOf(".#.", ".#.", ".#.", "...", ".#.")

/**
 * Airy pixel mood selector for Up Next radio: picks YouTube Music mood/vibe queues (all, sleep, chill, excited,
 * sad, focus, party) with clear monochrome pixel sprites, uncrowded short labels, and a pixel-style
 * switching -> switched status strip right beneath.
 */
@Composable
fun MoodBar(song: Song?, modifier: Modifier = Modifier) {
    if (song == null || song.kind == "station" || song.kind == "episode") return
    val active by Sound.queueMood.collectAsState()
    val loading by Sound.moodLoading.collectAsState()
    val status by Sound.moodStatus.collectAsState()
    val chosen = active ?: Tube.UpMood.ALL
    val scroll = rememberScrollState()
    var shownStatus by remember { mutableStateOf<MoodStatus?>(null) }
    var pulseFrame by remember { mutableIntStateOf(0) }
    LaunchedEffect(status?.seq, status?.state) {
        val st = status
        if (st == null) {
            shownStatus = null
            return@LaunchedEffect
        }
        shownStatus = st
        if (st.state == MoodStatus.State.LOADING) {
            while (true) {
                delay(240)
                pulseFrame = (pulseFrame + 1) % 3
            }
        } else {
            delay(2_800)
            if (shownStatus?.seq == st.seq) shownStatus = null
        }
    }
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tube.UpMood.entries.forEach { m ->
                val on = chosen == m && active != null
                val col = if (on) Ink.ink else OFF
                val text = if (on && loading) "${m.label.uppercase()}..." else m.label.uppercase()
                Column(
                    Modifier
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.setQueueMood(m) })
                        .padding(horizontal = 2.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Sprite(moodSprite(m), col, 2.dp)
                        Spacer(Modifier.width(5.dp))
                        BasicText(text, style = pixel(11.sp, col), maxLines = 1)
                    }
                    Spacer(Modifier.height(3.dp))
                    Box(
                        Modifier
                            .width(if (on) 18.dp else 0.dp)
                            .height(1.5.dp)
                            .background(if (on) Ink.ink else Color.Transparent),
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = shownStatus != null,
            enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)) + expandVertically(tween(Motion.ENTER, easing = Motion.expo)),
            exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)) + shrinkVertically(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            val st = shownStatus ?: return@AnimatedVisibility
            val label = when (st.state) {
                MoodStatus.State.LOADING -> "TUNING ${st.mood.label.uppercase()}..."
                MoodStatus.State.READY -> "${st.mood.label.uppercase()} READY · ${st.count} TRACKS"
                MoodStatus.State.EMPTY -> "NO ${st.mood.label.uppercase()} TRACKS FOUND"
            }
            val tone = when (st.state) {
                MoodStatus.State.LOADING -> Ink.ink.copy(alpha = 0.85f)
                MoodStatus.State.READY -> Ink.ink
                MoodStatus.State.EMPTY -> Ink.mid
            }
            Row(
                Modifier
                    .padding(top = 4.dp)
                    .border(1.dp, if (st.state == MoodStatus.State.READY) Ink.ink.copy(alpha = 0.45f) else Ink.line)
                    .background(Ink.black.copy(alpha = 0.65f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (st.state) {
                    MoodStatus.State.LOADING -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                            for (i in 0..2) {
                                Box(Modifier.size(4.dp).background(if (i == pulseFrame) Ink.ink else Ink.dim))
                            }
                        }
                    }
                    MoodStatus.State.READY -> Sprite(MOOD_OK, Ink.ink, 1.5.dp)
                    MoodStatus.State.EMPTY -> Sprite(MOOD_NONE, Ink.mid, 1.5.dp)
                }
                Spacer(Modifier.width(7.dp))
                BasicText(label, style = pixel(10.sp, tone), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * Varispeed / sync-pitch slider (0.60x..1.50x): moving faster raises tempo and pitch together, slower lowers both,
 * styled to match Ink Music's 1dp scrubber line with a magnetic 1.00x centre notch.
 */
@Composable
fun PitchSpeedBar(
    speed: Float,
    accent: Color,
    onChange: (Float) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val minR = 0.60f
    val maxR = 1.50f
    val isDefault = kotlin.math.abs(speed - 1f) <= 0.005f
    fun rateFromX(x: Float, width: Int): Float {
        if (width <= 0) return 1f
        val f = (x / width).coerceIn(0f, 1f)
        val raw = minR + f * (maxR - minR)
        return if (kotlin.math.abs(raw - 1f) < 0.025f) 1f else raw
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                "PITCH · ${fmtSpeed(speed).uppercase()}",
                style = pixel(12.sp, if (isDefault) SAID else Ink.ink),
                modifier = Modifier.weight(1f),
            )
            Word(
                if (isDefault) "1.00X" else "RESET 1.00X",
                pixel(12.sp, if (isDefault) Ink.dim else Ink.ink),
                touch = 6.dp,
            ) { onReset() }
        }
        Spacer(Modifier.height(4.dp))
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(22.dp)
                .pointerInput(Unit) {
                    detectTapGestures { o -> onChange(rateFromX(o.x, size.width)) }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { o -> onChange(rateFromX(o.x, size.width)) },
                    ) { c, _ ->
                        c.consume()
                        onChange(rateFromX(c.position.x, size.width))
                    }
                },
        ) {
            val w = size.width
            val y = size.height / 2f
            val linePx = 1.5.dp.toPx()
            val frac = ((speed - minR) / (maxR - minR)).coerceIn(0f, 1f)
            val centerFrac = ((1f - minR) / (maxR - minR)).coerceIn(0f, 1f)
            drawRect(Ink.line, Offset(0f, y - linePx / 2f), Size(w, linePx))
            val cx = w * centerFrac
            val vx = w * frac
            drawRect(Ink.mid, Offset(cx - 0.75.dp.toPx(), y - 5.dp.toPx()), Size(1.5.dp.toPx(), 10.dp.toPx()))
            val startX = minOf(cx, vx)
            val spanW = kotlin.math.abs(vx - cx)
            if (spanW > 0f) drawRect(accent, Offset(startX, y - linePx / 2f), Size(spanW, linePx))
            val ks = 7.dp.toPx()
            drawRect(if (isDefault) Ink.ink else accent, Offset((vx - ks / 2f).coerceIn(0f, (w - ks).coerceAtLeast(0f)), y - ks / 2f), Size(ks, ks))
        }
    }
}

@Composable
fun Player(n: Now, onClose: () -> Unit) {
    var dir by remember { mutableIntStateOf(1) }   // the push's way: next in from the right, back from the left
    val close by rememberUpdatedState(onClose)
    val scrub = remember { Scrub() }
    val pull = remember { Animatable(0f) }
    val pullScope = rememberCoroutineScope()
    var queueUp by Pages::queue
    Box(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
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
        val mixing by Automix.mixing.collectAsState()
        val mixMode by Automix.mode.collectAsState()
        val mixThrough = remember(mixing) { mutableStateOf<Float?>(if (mixing != null) 0f else null) }
        LaunchedEffect(mixing) {
            val m = mixing
            if (m == null) {
                mixThrough.value = null
                return@LaunchedEffect
            }
            while (true) {
                val t = m.through(nowMs())
                mixThrough.value = t
                if (t == null) break
                delay(33)
            }
        }
        val frost = rememberHazeState()
        Box(Modifier.fillMaxSize().hazeSource(frost).background(Ink.black)) { Backdrop(cover, n, mixing, mixThrough) }
        val sing by Lyrics.on.collectAsState()
        val romanOn by Lyrics.roman.collectAsState()
        val transOn by Lyrics.transOn.collectAsState()
        val transMode by Lyrics.transMode.collectAsState()
        val translating by Lyrics.translating.collectAsState()
        val lines = rememberLines(n.song, sing)
        val lyric = rememberLyric(n, lines)
        val fullScreen by PlayerLook.fullScreen.collectAsState()
        androidx.compose.runtime.DisposableEffect(fullScreen) {
            FullScreenBridge.set(fullScreen)
            onDispose { FullScreenBridge.set(false) }
        }
        val marqueeOn by PlayerLook.marquee.collectAsState()
        val nameSize by PlayerLook.nameSize.collectAsState()
        val look by Looks.on.collectAsState()
        val fxEnabled by PlayPrefs.liveFx.collectAsState()
        val standbyEnabled by PlayPrefs.standbyClock.collectAsState()
        val broadsideEnabled by PlayPrefs.broadside.collectAsState()
        val editorialLyrics by PlayPrefs.editorialLyrics.collectAsState()
        val lyricMode by PlayPrefs.lyricMode.collectAsState()
        var standbyUp by remember { mutableStateOf(false) }
        var broadsideUp by remember { mutableStateOf(false) }
        var composerUp by remember { mutableStateOf(false) }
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
                    romanOn = romanOn,
                    transOn = transOn,
                    transMode = transMode,
                    translating = translating,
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
                    fxEnabled = fxEnabled,
                    standbyEnabled = standbyEnabled,
                    broadsideEnabled = broadsideEnabled,
                    editorialLyrics = editorialLyrics,
                    lyricMode = lyricMode,
                    onStandby = { standbyUp = true },
                    onBroadside = { broadsideUp = true },
                    onComposeQueue = { composerUp = true },
                    onClose = onClose,
                )
            } else {
                val tabletPortrait = maxW >= 600.dp
                val allowFold = !tabletPortrait
                val sidePad = if (tabletPortrait) 36.dp else 16.dp
                val colMax = if (tabletPortrait) 680.dp else 560.dp
                var folded by remember { mutableStateOf(false) }
                var moreOpen by remember { mutableStateOf(false) }
                var soundTab by remember { mutableStateOf<String?>(null) } // null | "tone" | "fx" | "pitch"
                val sleepAt by Sleep.at.collectAsState()
                val fold = allowFold && folded && lyric != null
                LaunchedEffect(sing, lyric == null, allowFold) { if (!allowFold || !sing || lyric == null) folded = false }
                val topInsets = if (fullScreen) WindowInsets.displayCutout else WindowInsets.statusBars.union(WindowInsets.displayCutout)
                Column(Modifier.fillMaxSize().windowInsetsPadding(topInsets)) {
                    Fit(least = 12f / 13) {
                        Centred(
                            start = {
                                if (n.song.kind != "station" && n.song.kind != "episode") {
                                    val fadesLabel = when (mixMode) { Automix.AUTOMIX -> "automix"; Automix.CROSSFADE -> "xfade"; else -> "no fades" }
                                    Word(fadesLabel, pixel(TOP, if (mixMode != Automix.OFF) Ink.ink else SAID), touch = 10.dp) { Automix.cycleMode() }
                                }
                            },
                            middle = { Pixel(CLOSE, "close", SAID, cell = 3.dp, onClick = onClose) },
                            end = {
                                val left by produceState(0L, sleepAt) {
                                    while (sleepAt > 0L) { value = sleepAt - nowMs(); delay(15_000) }
                                    value = 0L
                                }
                                val rightLabel = when {
                                    sleepAt == Sleep.END_OF_SONG -> "sleep: end"
                                    sleepAt > 0L -> "sleep ${((left + 59_999L) / 60_000L).coerceAtLeast(1)}m"
                                    else -> "more"
                                }
                                Box {
                                    Word(
                                        rightLabel,
                                        pixel(TOP, if (sleepAt != 0L || moreOpen) Ink.ink else SAID),
                                        touch = 10.dp,
                                    ) { moreOpen = !moreOpen }
                                    if (moreOpen) {
                                        PlayerMorePopup(
                                            song = n.song,
                                            sleepAt = sleepAt,
                                            standbyEnabled = standbyEnabled,
                                            broadsideEnabled = broadsideEnabled,
                                            onClose = { moreOpen = false },
                                            onStandby = { standbyUp = true },
                                            onBroadside = { broadsideUp = true },
                                            onStop = { Sound.stop(); onClose() },
                                        )
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(
                                horizontal = if (tabletPortrait) 32.dp else 16.dp,
                                vertical = if (tabletPortrait) 14.dp else 6.dp,
                            ),
                        )
                    }
                    val words = lyric != null
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        AnimatedContent(words, Modifier.fillMaxSize(),
                            transitionSpec = { fadeIn(tween(Motion.ENTER, easing = Motion.expo)) togetherWith fadeOut(tween(Motion.EXIT, easing = Motion.expo)) },
                            label = "lyrics") { withLyrics ->
                        Box(Modifier.fillMaxSize().padding(horizontal = sidePad), contentAlignment = Alignment.Center) {
                            if (withLyrics && lyric != null) {
                                Column(Modifier.widthIn(max = colMax).fillMaxSize()) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (editorialLyrics) {
                                            Word(
                                                lyricMode.uppercase(),
                                                pixel(12.sp, if (lyricMode != PlayPrefs.LYRIC_SCROLL) Ink.ink else OFF),
                                                Modifier.padding(end = 16.dp),
                                                touch = 8.dp,
                                            ) { PlayPrefs.cycleLyricMode() }
                                        }
                                        Word("ROMAN", pixel(12.sp, if (romanOn) Ink.ink else OFF), Modifier.padding(end = 16.dp), touch = 8.dp) {
                                            Lyrics.toggleRoman()
                                        }
                                        Word(
                                            when {
                                                translating -> "TRANS..."
                                                transMode == Lyrics.TRANS_HUMAN -> "TRANS · HUMAN"
                                                else -> "TRANS"
                                            },
                                            pixel(12.sp, if (transOn) Ink.ink else OFF),
                                            touch = 8.dp,
                                        ) {
                                            if (transOn && !translating && lines != null && Lyrics.needsTranslation(n.song, lines)) {
                                                Lyrics.invalidateTranslationNegCache()
                                            } else {
                                                Lyrics.toggleTrans()
                                            }
                                        }
                                    }
                                    LyricsBlock(
                                        lyric,
                                        Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp, bottom = if (fold) 12.dp else 20.dp),
                                        fill = fold,
                                        onTap = if (allowFold) ({ folded = !folded }) else ({}),
                                    )
                                    Scrubber(n, accent, scrub, line = 2.dp, reach = 8.dp, mixing = mixing, mixThrough = mixThrough)
                                    Box {
                                        Song(n, dir, scrub, 96.dp, small = true, mixing = mixing, mixThrough = mixThrough, onBack = { dir = -1 }, onNext = { dir = 1 })
                                        if (fold) Box(Modifier.matchParentSize().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { folded = false }))
                                    }
                                    Spacer(Modifier.height(10.dp))
                                }
                            } else Box(Modifier.fillMaxSize()) {
                                val cap = if (tabletPortrait) minOf(maxW - 72.dp, maxH * 0.50f, 620.dp) else Dp.Infinity
                                val body = @Composable { room: Dp, maxColW: Dp ->
                                    val colW = minOf(maxColW, cap, room)
                                    Column(Modifier.width(colW)) {
                                        Scrubber(n, accent, scrub, reach = if (tabletPortrait) 12.dp else 8.dp, mixing = mixing, mixThrough = mixThrough)
                                        Song(n, dir, scrub, room, cap = cap, largeWords = tabletPortrait, mixing = mixing, mixThrough = mixThrough, onBack = { dir = -1 }, onNext = { dir = 1 })
                                    }
                                }
                                SubcomposeLayout(Modifier.fillMaxSize()) { c ->
                                    val maxColW = c.maxWidth.toDp()
                                    val loose = c.copy(minHeight = 0, maxHeight = Constraints.Infinity)
                                    val whole = subcompose("whole") { body(Dp.Infinity, maxColW) }.map { it.measure(loose) }
                                    val over = whole.sumOf { it.height } - c.maxHeight
                                    val placed = if (over <= 0) whole else {
                                        val side = minOf(maxColW, cap)
                                        val room = (side - over.toDp() - 4.dp).coerceAtLeast(140.dp)
                                        subcompose("fit") { body(room, maxColW) }.map { it.measure(loose) }
                                    }
                                    val h = placed.sumOf { it.height }
                                    val bias = if (tabletPortrait) 0.45f else 0.42f
                                    val top = ((c.maxHeight - h).coerceAtLeast(0) * bias).toInt()
                                    layout(c.maxWidth, c.maxHeight) { var y = top; placed.forEach { it.place((c.maxWidth - it.width) / 2, y); y += it.height } }
                                }
                            }
                        }
                        }
                        // active crossfade / automix progress banner overlaid at stage bottom so clearing mixing never resizes the cover stage
                        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = !fold && mixing != null,
                                enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                                exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
                            ) {
                                val m = mixing
                                if (m != null) MixBar(m, n.song, mixThrough, accent, colMax)
                            }
                        }
                    }
                    // Android-style controls on Ink black with softEdge feather above; folded away when tapping iPhone lyrics
                    AnimatedVisibility(
                        visible = !fold,
                        enter = expandVertically(tween(Motion.ENTER, easing = Motion.expo), expandFrom = Alignment.Top) + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
                        exit = shrinkVertically(tween(Motion.EXIT, easing = Motion.expo), shrinkTowards = Alignment.Top) + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Box(Modifier.fillMaxWidth().height(BAND).softEdge(frost, towardBottom = true))
                            Column(
                                Modifier.fillMaxWidth()
                                    .background(Ink.black)
                                    .then(if (fullScreen) Modifier.padding(bottom = 4.dp) else Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                                    .padding(top = if (tabletPortrait) 6.dp else 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Row(Modifier.widthIn(max = colMax).fillMaxWidth().padding(horizontal = if (tabletPortrait) 20.dp else 14.dp), horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Pixel(SHUFFLE, if (n.shuffle) "shuffle, on" else "shuffle, off", if (n.shuffle) Ink.ink else OFF) { Sound.shuffle() }
                                    Pixel(BACK, "back", Ink.ink, cell = 3.dp) { dir = -1; Sound.previous() }
                                    Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                                    Pixel(NEXT, "next", Ink.ink, cell = 3.dp) { dir = 1; Sound.next() }
                                    Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF) { Sound.repeat() }
                                }
                                Spacer(Modifier.height(if (tabletPortrait) 10.dp else 6.dp))
                                Box(Modifier.widthIn(max = colMax).fillMaxWidth()) {
                                    val tonePreset by TonePrefs.preset.collectAsState()
                                    val toneOn = tonePreset != "flat" || TonePrefs.isActive()
                                    LiveFx.vibe.collectAsState().value
                                    LiveFx.keyShift.collectAsState().value
                                    LiveFx.abStartMs.collectAsState().value
                                    val fxOn = fxEnabled && LiveFx.isActive()
                                    val spdOn = n.song.kind != "station" && kotlin.math.abs(n.speed - 1f) > 0.005f
                                    if (soundTab != null) {
                                        val tab = soundTab!!
                                        Column(Modifier.fillMaxWidth().padding(horizontal = if (tabletPortrait) 24.dp else 16.dp)) {
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                                Row(
                                                    Modifier.weight(1f),
                                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Word(
                                                        "TONE",
                                                        pixel(12.sp, if (tab == "tone") Ink.ink else if (toneOn) Ink.mid else Ink.dim),
                                                        touch = 6.dp,
                                                    ) { soundTab = "tone" }
                                                    if (fxEnabled) {
                                                        Word(
                                                            "FX",
                                                            pixel(12.sp, if (tab == "fx") Ink.ink else if (fxOn) Ink.mid else Ink.dim),
                                                            touch = 6.dp,
                                                        ) { soundTab = "fx" }
                                                    }
                                                    if (n.song.kind != "station") {
                                                        Word(
                                                            if (spdOn) fmtSpeed(n.speed) else "PITCH",
                                                            pixel(12.sp, if (tab == "pitch") Ink.ink else if (spdOn) Ink.mid else Ink.dim),
                                                            touch = 6.dp,
                                                        ) { soundTab = "pitch" }
                                                    }
                                                }
                                                Word("done", pixel(13.sp, Ink.ink), touch = 6.dp) { soundTab = null }
                                            }
                                            Spacer(Modifier.height(6.dp))
                                            when (tab) {
                                                "fx" -> if (fxEnabled) {
                                                    val fxPos by produceState(n.position, n) {
                                                        val since = nowMs()
                                                        while (true) {
                                                            value = n.positionNow(0, since)
                                                            if (!n.playing || !n.moving) break
                                                            delay(150)
                                                        }
                                                    }
                                                    LiveFxConsole(positionMs = fxPos, accent = accent, compact = true)
                                                }
                                                "pitch" -> if (n.song.kind != "station") {
                                                    PitchSpeedBar(
                                                        speed = n.speed,
                                                        accent = accent,
                                                        onChange = Sound::setSpeed,
                                                        onReset = { Sound.setSpeed(1f); soundTab = null },
                                                        modifier = Modifier.fillMaxWidth(),
                                                    )
                                                }
                                                else -> ToneConsole(accent = accent, compact = true)
                                            }
                                        }
                                    } else {
                                        val soundActive = toneOn || fxOn || spdOn
                                        val soundLabel = when {
                                            fxOn -> LiveFx.summary()
                                            toneOn -> TonePrefs.summary()
                                            spdOn -> fmtSpeed(n.speed)
                                            else -> "sound"
                                        }
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = if (tabletPortrait) 28.dp else 22.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Word("up next", pixel(15.sp, SAID), touch = 10.dp) { queueUp = true }
                                            if (n.song.kind != "station") {
                                                val none = sing && lines?.isEmpty() == true
                                                Word(if (none) "no lyrics" else "lyrics", pixel(15.sp, if (sing && !none) Ink.ink else OFF), touch = 10.dp) { Lyrics.toggle() }
                                            }
                                            if (n.song.kind != "station" && n.song.kind != "episode") {
                                                Word("mv", pixel(15.sp, SAID), touch = 10.dp) { Pages.mvSong = n.song }
                                            }
                                            Word(
                                                soundLabel,
                                                pixel(15.sp, if (soundActive) Ink.ink else OFF),
                                                touch = 10.dp,
                                            ) {
                                                soundTab = when {
                                                    fxOn && fxEnabled -> "fx"
                                                    spdOn && n.song.kind != "station" -> "pitch"
                                                    else -> "tone"
                                                }
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(if (tabletPortrait) 12.dp else 8.dp))
                                val artistSp = if (tabletPortrait) {
                                    when (nameSize) { "small" -> 88.sp; "large" -> 144.sp; else -> 116.sp }
                                } else {
                                    when (nameSize) { "small" -> 68.sp; "large" -> 112.sp; else -> 88.sp }
                                }
                                if (marqueeOn) Marquee(n.song.artist, n.playing, Modifier.fillMaxWidth()
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }), size = artistSp)
                                else BasicText(
                                    n.song.artist.uppercase(),
                                    style = headline(artistSp * 0.45f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = if (tabletPortrait) 32.dp else 16.dp, vertical = 10.dp)
                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(n.song) }),
                                )
                            }
                        }
                    }
                    if (fold && !fullScreen) Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
                }
            }
        }
        AnimatedVisibility(
            queueUp,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .06f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .04f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) { QueuePage { queueUp = false } }
        AnimatedVisibility(
            standbyUp && standbyEnabled,
            enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            StandByClockOverlay(n = n, cover = cover, accent = accent, lyric = lyric, onClose = { standbyUp = false })
        }
        AnimatedVisibility(
            broadsideUp && broadsideEnabled,
            enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            BroadsideSheet(initialSong = n.song) { broadsideUp = false }
        }
        AnimatedVisibility(
            composerUp,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .08f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .05f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            UpNextComposerSheet { composerUp = false }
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
    romanOn: Boolean,
    transOn: Boolean,
    transMode: String,
    translating: Boolean,
    lines: List<Line>?,
    lyric: Lyric?,
    scrub: Scrub,
    dir: Int,
    onDir: (Int) -> Unit,
    mixing: Automix.Mixing?,
    mixMode: String,
    mixThrough: State<Float?>,
    maxW: Dp,
    maxH: Dp,
    fxEnabled: Boolean,
    standbyEnabled: Boolean,
    broadsideEnabled: Boolean,
    editorialLyrics: Boolean,
    lyricMode: String,
    onStandby: () -> Unit,
    onBroadside: () -> Unit,
    onComposeQueue: () -> Unit,
    onClose: () -> Unit,
) {
    val artistSp = when (nameSize) { "small" -> 104.sp; "large" -> 164.sp; else -> 140.sp }
    val footReserve = if (marqueeOn) (artistSp.value * 1.12f).dp else 74.dp
    val tabs = remember(n.song.kind, fxEnabled) {
        buildList {
            if (n.song.kind != "station" && n.song.kind != "episode") add("record")
            add("lyrics")
            add("up next")
            add("tone")
            if (fxEnabled) add("fx")
            add("notes")
        }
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
            // top bar (poster + standby + speaker + close at top right, matching Desktop)
            Row(
                Modifier.fillMaxWidth().padding(start = 32.dp, end = 24.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.weight(1f))
                if (n.song.kind != "station" && n.song.kind != "episode") {
                    Word("MV", pixel(12.sp, SAID), Modifier.padding(end = 14.dp), touch = 8.dp) { Pages.mvSong = n.song }
                }
                if (broadsideEnabled && n.song.kind != "station" && n.song.kind != "episode") {
                    Word("POSTER", pixel(12.sp, SAID), Modifier.padding(end = 14.dp), touch = 8.dp, onClick = onBroadside)
                }
                if (standbyEnabled) {
                    Word("STANDBY", pixel(12.sp, SAID), Modifier.padding(end = 14.dp), touch = 8.dp, onClick = onStandby)
                }
                Box(Modifier.padding(10.dp)) { Sprite(SPEAKER, SAID, 2.dp) }
                Spacer(Modifier.width(8.dp))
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
                                EnterTransition.None togetherWith ExitTransition.None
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
                            Sleeve(t, side, Modifier, mixing, mixThrough, allow3D = true, wheelModifier = Modifier.clickwheel({ liveT }, scrub, { onDir(-1) }, { onDir(1) }))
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
                    // controls + automix mode toggle + sync-pitch toggle (iPad landscape)
                    var pitchOpen by remember { mutableStateOf(false) }
                    val speedChanged = kotlin.math.abs(n.speed - 1f) > 0.005f
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        Pixel(SHUFFLE, if (n.shuffle) "shuffle, on" else "shuffle, off", if (n.shuffle) Ink.ink else OFF) { Sound.shuffle() }
                        Pixel(BACK, "back", Ink.ink, cell = 3.dp) { onDir(-1); Sound.previous() }
                        Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                        Pixel(NEXT, "next", Ink.ink, cell = 3.dp) { onDir(1); Sound.next() }
                        Pixel(if (n.repeat == Now.REPEAT_ONE) REPEAT_ONE else REPEAT, "repeat", if (n.repeat != Now.REPEAT_OFF) Ink.ink else OFF) { Sound.repeat() }
                        Spacer(Modifier.width(4.dp))
                        val mixLabel = when (mixMode) { Automix.AUTOMIX -> "AUTOMIX"; Automix.CROSSFADE -> "XFADE"; else -> "MIX OFF" }
                        Word(mixLabel, pixel(13.sp, if (mixMode != Automix.OFF) Ink.ink else OFF), touch = 6.dp) { Automix.cycleMode() }
                        if (n.song.kind != "station") {
                            Word(
                                if (speedChanged) fmtSpeed(n.speed).uppercase() else "PITCH",
                                pixel(13.sp, if (pitchOpen || speedChanged) Ink.ink else OFF),
                                touch = 6.dp,
                            ) { pitchOpen = !pitchOpen }
                        }
                        KeepOfflineWord(listOf(n.song), size = 13.sp, compact = true, upper = true)
                    }

                    if (n.song.kind != "station" && (pitchOpen || speedChanged)) {
                        Spacer(Modifier.height(10.dp))
                        PitchSpeedBar(
                            speed = n.speed,
                            accent = accent,
                            onChange = Sound::setSpeed,
                            onReset = { Sound.setSpeed(1f); pitchOpen = false },
                            modifier = Modifier.fillMaxWidth(),
                        )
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
                        if (panel == "lyrics" && sing) {
                            if (editorialLyrics) {
                                Word(
                                    lyricMode.uppercase(),
                                    pixel(13.sp, if (lyricMode != PlayPrefs.LYRIC_SCROLL) Ink.ink else OFF),
                                    Modifier.padding(end = 18.dp),
                                    touch = 6.dp,
                                ) { PlayPrefs.cycleLyricMode() }
                            }
                            Word("ROMAN", pixel(13.sp, if (romanOn) Ink.ink else OFF), Modifier.padding(end = 18.dp), touch = 6.dp) {
                                Lyrics.toggleRoman()
                            }
                            Word(
                                when {
                                    translating -> "TRANS..."
                                    transMode == Lyrics.TRANS_HUMAN -> "TRANS · HUMAN"
                                    else -> "TRANS"
                                },
                                pixel(13.sp, if (transOn) Ink.ink else OFF),
                                Modifier.padding(end = 20.dp),
                                touch = 6.dp,
                            ) {
                                if (transOn && !translating && lines != null && Lyrics.needsTranslation(n.song, lines)) {
                                    Lyrics.invalidateTranslationNegCache()
                                } else {
                                    Lyrics.toggleTrans()
                                }
                            }
                        }
                        Word("STOP", pixel(13.sp, if (n.playing) SAID else OFF), touch = 6.dp) { Sound.stop(); onClose() }
                    }

                    Spacer(Modifier.height(12.dp))
                    // inline panel content
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        when (panel) {
                            "up next" -> WideQueuePanel(queue = queue, activeIndex = n.index, radio = radio, onCompose = onComposeQueue)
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
                            "tone" -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                ToneConsole(accent = accent)
                            }
                            "fx" -> {
                                val fxPos by produceState(n.position, n) {
                                    val since = nowMs()
                                    while (true) {
                                        value = n.positionNow(0, since)
                                        if (!n.playing || !n.moving) break
                                        delay(150)
                                    }
                                }
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                    LiveFxConsole(positionMs = fxPos, accent = accent, compact = false)
                                }
                            }
                            else -> WideNotesPanel(n.song)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PixelCheck(checked: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(14.dp)
            .border(1.dp, if (checked) Ink.ink else Ink.mid)
            .padding(3.dp),
    ) {
        if (checked) {
            Box(Modifier.fillMaxSize().background(Ink.ink))
        }
    }
}

@Composable
private fun WideQueuePanel(queue: List<Song>, activeIndex: Int, radio: Boolean, onCompose: () -> Unit) {
    val list = rememberLazyListState()
    val avoidCoverAi by SoundPrefs.avoidCoversAndAi.collectAsState()
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    var savingSet by remember { mutableStateOf(false) }
    var setName by remember { mutableStateOf("") }
    var flash by remember { mutableStateOf<String?>(null) }
    val upcomingCount = if (activeIndex in queue.indices) (queue.size - activeIndex - 1).coerceAtLeast(0) else queue.size
    LaunchedEffect(queue.size) {
        if (selected.isNotEmpty()) selected = selected.filterTo(HashSet()) { it in queue.indices }
        if (queue.isEmpty()) selecting = false
    }
    LaunchedEffect(flash) {
        if (flash != null) {
            delay(2000)
            flash = null
        }
    }
    LaunchedEffect(activeIndex, queue.size, selecting) {
        if (!selecting && activeIndex in queue.indices) list.animateScrollToItem(activeIndex)
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Word(
                if (radio) "KEEP PLAYING SIMILAR" else "STOPS AT END",
                pixel(12.sp, if (radio) Ink.ink else Ink.mid),
                touch = 4.dp,
            ) { Sound.radio(!radio) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Word("+ ADD", pixel(11.sp, Ink.ink), touch = 4.dp, onClick = onCompose)
                Word(
                    if (avoidCoverAi) "NO COVERS/AI: ON" else "NO COVERS/AI: OFF",
                    pixel(11.sp, if (avoidCoverAi) Ink.ink else OFF),
                    touch = 4.dp,
                ) { Sound.toggleAvoidCoversAndAi() }
                if (queue.isNotEmpty()) {
                    Word(
                        if (selecting) "DONE" else "SELECT",
                        pixel(11.sp, if (selecting) Ink.ink else Ink.mid),
                        touch = 4.dp,
                    ) {
                        selecting = !selecting
                        if (!selecting) selected = emptySet()
                    }
                }
            }
        }
        if (!selecting && queue.isNotEmpty()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (upcomingCount >= 2) {
                    Word("MIX ORDER", pixel(11.sp, Ink.mid), touch = 4.dp) {
                        Sound.reorderUpcomingByMix()
                        flash = "ORDERED BY BPM & KEY"
                    }
                    Word("SHUFFLE NEXT", pixel(11.sp, Ink.mid), touch = 4.dp) {
                        Sound.shuffle()
                        flash = "SHUFFLED UPCOMING"
                    }
                }
                if (upcomingCount >= 1) {
                    Word("CLEAR NEXT", pixel(11.sp, Ink.dim), touch = 4.dp) {
                        Sound.clearUpcoming()
                        flash = "CLEARED UPCOMING"
                    }
                }
                Word(
                    if (savingSet) "CANCEL SAVE" else "SAVE SET",
                    pixel(11.sp, if (savingSet) Ink.ink else Ink.mid),
                    touch = 4.dp,
                ) {
                    if (savingSet) savingSet = false
                    else {
                        val base = queue.getOrNull(activeIndex)?.artist?.trim()?.takeIf { it.isNotEmpty() }
                        setName = if (base != null) "$base mix" else "my up next"
                        savingSet = true
                    }
                }
                if (flash != null) {
                    BasicText(flash!!, style = pixel(11.sp, Ink.ink))
                }
            }
        }
        if (savingSet) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .border(1.dp, Ink.line)
                    .background(Ink.plate.copy(alpha = 0.4f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = setName,
                    onValueChange = { setName = it },
                    singleLine = true,
                    textStyle = pixel(12.sp, Ink.ink),
                    cursorBrush = SolidColor(Ink.ink),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (setName.isEmpty()) BasicText("name this set...", style = pixel(12.sp, Ink.dim))
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(10.dp))
                Word("SAVE (${queue.size})", pixel(11.sp, Ink.ink), touch = 4.dp) {
                    val saved = HereLists.make(setName, queue)
                    savingSet = false
                    flash = "SAVED ${saved.name.uppercase()}"
                }
            }
        }
        if (selecting) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    "${selected.size} selected",
                    style = pixel(11.sp, Ink.mid),
                    modifier = Modifier.weight(1f),
                )
                if (selected.isNotEmpty()) {
                    Word("clear", pixel(11.sp, Ink.mid), Modifier.padding(end = 14.dp), touch = 4.dp) {
                        selected = emptySet()
                    }
                    if (activeIndex in queue.indices && selected.any { it != activeIndex }) {
                        Word("next", pixel(11.sp, Ink.ink), Modifier.padding(end = 14.dp), touch = 4.dp) {
                            Sound.moveAllToNext(selected)
                            selected = emptySet()
                            selecting = false
                        }
                    }
                    Word("remove ${selected.size}", pixel(11.sp, RED), touch = 4.dp) {
                        val drop = selected
                        selected = emptySet()
                        selecting = false
                        Sound.removeAll(drop)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Spacer(Modifier.height(6.dp))
        } else {
            MoodBar(queue.getOrNull(activeIndex), Modifier.fillMaxWidth().padding(bottom = 10.dp))
        }
        LazyColumn(state = list, modifier = Modifier.fillMaxSize().feather(list), contentPadding = PaddingValues(bottom = 12.dp)) {
            itemsIndexed(queue) { i, s ->
                val on = i == activeIndex
                val played = i < activeIndex
                val picked = i in selected
                Row(
                    Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                            if (selecting) {
                                selected = if (picked) selected - i else selected + i
                            } else {
                                Sound.jump(i)
                            }
                        })
                        .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selecting) {
                        PixelCheck(picked)
                        Spacer(Modifier.width(10.dp))
                    } else if (on) {
                        Box(Modifier.width(2.dp).height(26.dp).background(Ink.ink))
                        Spacer(Modifier.width(10.dp))
                    } else {
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f)) {
                        BasicText(
                            s.title.uppercase(),
                            style = headline(16.sp, if (picked || on) Ink.ink else if (played) Ink.dim else Ink.mid),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(
                            s.artist.lowercase(),
                            style = pixel(11.sp, if (picked || on) Ink.ink else Ink.dim),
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
    mixThrough: State<Float?> = remember { mutableStateOf(null) },
) {
    var pos by remember { mutableLongStateOf(n.position) }
    LaunchedEffect(n) {
        val since = nowMs()
        while (true) { pos = n.positionNow(0, since); if (!n.playing || !n.moving) break; delay(200) }
    }
    val point by Automix.point.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val mixStage by Automix.stage.collectAsState()
    val showBeatMonitor by Automix.beatMonitor.collectAsState()
    val abStart by LiveFx.abStartMs.collectAsState()
    val abEnd by LiveFx.abEndMs.collectAsState()
    val fxEnabled by PlayPrefs.liveFx.collectAsState()
    val activeMix = mixing?.takeIf { it.intoId == n.song.id }
    val oldCover = activeMix?.fromCover?.let { rememberCover(it, 300) }
    val oldAccent = oldCover?.accent ?: Ink.mid
    val activePoint = if (activeMix == null) point?.takeIf { it.songId == n.song.id && n.duration > 0 } else null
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
        if (showBeatMonitor && showMiddle && activeMix == null && mixMode == Automix.AUTOMIX) {
            BeatCounter(n, Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
        if (showMiddle && activeMix == null) {
            LiveWaveform(
                playing = n.playing && n.moving,
                accent = accent,
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            )
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
            if (activeMix != null) {
                val mixLabel = buildString {
                    when {
                        activeMix.bpmTo > 0.0 -> append("${kotlin.math.round(activeMix.bpmFrom).toInt()} -> ${kotlin.math.round(activeMix.bpmTo).toInt()} BPM · ${activeMix.style.uppercase()}")
                        activeMix.mode == Automix.AUTOMIX -> append("AUTOMIX · ${activeMix.style.uppercase()}")
                        else -> append("CROSSFADE")
                    }
                    if (activeMix.pitchShift != 0) append(" · KEY LOCK")
                }
                BasicText(mixLabel, style = pixel(SMALL, Ink.ink), modifier = Modifier.align(Alignment.CenterStart))
                BasicText("MIXING", style = pixel(SMALL, Ink.ink), modifier = Modifier.align(Alignment.CenterEnd))
            } else {
                BasicText(clock(shown), style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterStart))
                if (showMiddle) {
                    val middle = if (activePoint != null && activePoint.cutMs - shown in 0L..35_000L) {
                        val secs = ((activePoint.cutMs - shown).coerceAtLeast(0L) / 1000L + 1L)
                        val tag = if (mixMode == Automix.AUTOMIX) activePoint.style else mixMode
                        when (mixStage) {
                            Automix.Stage.ANALYZING -> "analyzing · $tag"
                            Automix.Stage.ARMED -> "$tag · armed ${secs}s"
                            else -> "$tag in ${secs}s"
                        }
                    } else quality(n.song)
                    BasicText(middle, style = pixel(SMALL, SAID), modifier = Modifier.align(Alignment.Center))
                }
                BasicText(if (n.duration > 0) "-" + clock(n.duration - shown) else "", style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterEnd))
            }
        }
        val held = scrub.at != null
        val thick by animateDpAsState(if (held) maxOf(line, 3.dp) else line, tween(if (held) Motion.ENTER else Motion.EXIT, easing = Motion.expo), label = "line")
        val targetCutFrac = activePoint?.let { (it.cutMs.toFloat() / n.duration).coerceIn(0.02f, 0.99f) } ?: 0.5f
        val animatedCutFrac by animateFloatAsState(targetCutFrac, tween(280, easing = Motion.expo), label = "cutFrac")
        val targetFadeEndFrac = activePoint?.let { ((it.cutMs + it.fadeMs).toFloat() / n.duration).coerceIn(targetCutFrac, 1f) } ?: 1f
        val animatedFadeEndFrac by animateFloatAsState(targetFadeEndFrac, tween(280, easing = Motion.expo), label = "fadeEndFrac")
        Canvas(Modifier.fillMaxWidth().height(thick + 8.dp)) {
            val linePx = thick.toPx()
            val y = size.height - linePx
            val w = size.width
            val activeThrough = if (activeMix != null) mixThrough.value else null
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
                } else {
                    // Handover midpoint stage tick for un-beatmatched transitions (reverb wash / echo / crossfade)
                    val midX = w * 0.5f
                    drawRect(Ink.ink.copy(alpha = 0.45f), Offset(midX - 0.75.dp.toPx(), y - 4.dp.toPx()), Size(1.5.dp.toPx(), 4.dp.toPx() + linePx))
                }
                val kw = 6.dp.toPx()
                val kh = 6.dp.toPx() + linePx
                drawRect(Ink.ink, Offset((x - kw / 2).coerceIn(0f, (w - kw).coerceAtLeast(0f)), y + linePx / 2 - kh / 2), Size(kw, kh))
            } else if (activePoint != null) {
                val cutFrac = animatedCutFrac.coerceIn(0.02f, 0.99f)
                val cut = w * cutFrac
                val fadeEnd = w * animatedFadeEndFrac.coerceIn(cutFrac, 1f)
                drawRect(Ink.line, Offset(0f, y), Size(cut, linePx))
                drawRect(accent, Offset(0f, y), Size(w * frac.coerceAtMost(cutFrac), linePx))
                // active AutoMix overlap window: dotted fade tail from cut -> cut + fadeMs
                val dot = 2.dp.toPx()
                var dx = cut + dot * 2
                while (dx < fadeEnd) {
                    drawRect(
                        if (mixStage == Automix.Stage.ARMED) lerp(Ink.dim, accent, 0.45f) else Ink.dim,
                        Offset(dx, y),
                        Size(dot, linePx),
                    )
                    dx += dot * 3
                }
                if (fadeEnd < w) {
                    drawRect(Ink.line.copy(alpha = 0.35f), Offset(fadeEnd, y), Size(w - fadeEnd, linePx))
                }
                // Stage-aware vertical ticks: cut-in marker at phrase boundary + fade-out end marker
                val tickW = if (mixStage == Automix.Stage.ARMED) 2.dp.toPx() else 1.5.dp.toPx()
                val tickDrop = when (mixStage) {
                    Automix.Stage.ANALYZING -> 3.5.dp.toPx()
                    Automix.Stage.ARMED -> 6.dp.toPx()
                    else -> 5.dp.toPx()
                }
                val tickColor = when (mixStage) {
                    Automix.Stage.ANALYZING -> Ink.mid.copy(alpha = 0.5f)
                    Automix.Stage.ARMED -> accent
                    else -> lerp(Ink.mid, accent, 0.45f)
                }
                drawRect(tickColor, Offset(cut - tickW / 2, y - tickDrop), Size(tickW, tickDrop + linePx))
                if (fadeEnd - cut > 6.dp.toPx()) {
                    val endTickDrop = 3.dp.toPx()
                    val endColor = if (mixStage == Automix.Stage.ARMED) lerp(Ink.dim, accent, 0.35f) else Ink.dim
                    drawRect(endColor, Offset(fadeEnd - 0.5.dp.toPx(), y - endTickDrop), Size(1.dp.toPx(), endTickDrop + linePx))
                }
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
            val abA = abStart
            if (fxEnabled && n.duration > 0 && abA != null && activeMix == null) {
                val ax = w * (abA.toFloat() / n.duration).coerceIn(0f, 1f)
                drawRect(Ink.ink, Offset(ax - 1.dp.toPx(), y - 5.dp.toPx()), Size(2.dp.toPx(), 10.dp.toPx()))
                abEnd?.let { b ->
                    val bx = w * (b.toFloat() / n.duration).coerceIn(0f, 1f)
                    if (bx > ax) {
                        drawRect(Ink.ink.copy(alpha = 0.45f), Offset(ax, y - 1.dp.toPx()), Size(bx - ax, 2.dp.toPx() + linePx))
                    }
                    drawRect(Ink.ink, Offset(bx - 1.dp.toPx(), y - 5.dp.toPx()), Size(2.dp.toPx(), 10.dp.toPx()))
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
private fun MixBarPercent(mixThrough: State<Float?>) {
    val pct = ((mixThrough.value ?: 0f).coerceIn(0f, 1f) * 100).toInt()
    BasicText("$pct%", style = pixel(11.sp, Ink.ink))
}

@Composable
private fun MixBar(m: Automix.Mixing, current: Song, mixThrough: State<Float?>, accent: Color, colMax: Dp = 560.dp) {
    val label = if (m.mode == Automix.AUTOMIX) "${m.mode} · ${m.style}" else m.mode
    Column(
        Modifier.fillMaxWidth().background(Ink.black).padding(horizontal = 20.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = colMax).fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
                BasicText(
                    "$label · ${m.fromTitle.lowercase()} -> ${current.title.lowercase()}",
                    style = pixel(11.sp, SAID),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(end = 10.dp),
                )
                MixBarPercent(mixThrough)
            }
            Spacer(Modifier.height(4.dp))
            Canvas(Modifier.fillMaxWidth().height(2.dp)) {
                val p = (mixThrough.value ?: 0f).coerceIn(0f, 1f)
                drawRect(Ink.line, Offset.Zero, size)
                drawRect(accent, Offset.Zero, Size(size.width * p, size.height))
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
    cap: Dp = 420.dp,
    largeWords: Boolean = false,
    mixing: Automix.Mixing? = null,
    mixThrough: State<Float?> = remember { mutableStateOf(null) },
    onBack: () -> Unit,
    onNext: () -> Unit,
) {
    AnimatedContent(
        targetState = n,
        contentKey = { it.song.id + it.index },
        transitionSpec = {
            if (mixing?.intoId == targetState.song.id) {
                EnterTransition.None togetherWith ExitTransition.None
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
            Sleeve(t, 96.dp, Modifier, mixing, mixThrough, allow3D = false, wheelModifier = Modifier.clickwheel({ live }, scrub, onBack, onNext))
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
                val side = minOf(maxWidth, cap, room)
                Sleeve(t, side, Modifier, mixing, mixThrough, allow3D = true, wheelModifier = Modifier.clickwheel({ live }, scrub, onBack, onNext))
            }
            Spacer(Modifier.height(if (largeWords) 18.dp else 12.dp))
            SongWords(t, large = largeWords, mixing = mixing, mixThrough = mixThrough)
        }
    }
}

/** The song's words under its cover: the title (a long one sliding along its line) and the heart, the artist and record, share. */
@Composable
private fun SongWords(
    t: Now,
    large: Boolean = false,
    mixing: Automix.Mixing? = null,
    mixThrough: State<Float?> = remember { mutableStateOf(null) },
) {
    val subSize = if (large) 14.sp else SMALL
    val activeMix = mixing?.takeIf { it.intoId == t.song.id }
    fun smoothStep(): Float? = if (activeMix == null) null else mixThrough.value?.let { v ->
        val c = v.coerceIn(0f, 1f)
        c * c * (3f - 2f * c)
    }
    Column {
        Box(Modifier.fillMaxWidth()) {
            if (activeMix != null) {
                FadeText(
                    activeMix.fromTitle.uppercase(),
                    headline(if (large) 38.sp else 32.sp),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().graphicsLayer {
                        val sm = smoothStep() ?: 1f
                        alpha = if (sm >= 0.92f) 0f else (1f - sm * 1.25f).coerceIn(0f, 1f)
                        translationY = -12f * sm
                    },
                )
            }
            Row(
                Modifier.fillMaxWidth().graphicsLayer {
                    val sm = smoothStep()
                    alpha = sm?.let { (it * 1.15f).coerceIn(0f, 1f) } ?: 1f
                    translationY = sm?.let { (1f - it) * 14f } ?: 0f
                },
                verticalAlignment = Alignment.Top,
            ) {
                val slides = t.playing
                FadeText(t.song.title.uppercase(), headline(if (large) 38.sp else 32.sp), maxLines = 1, softWrap = false,
                    overflow = if (slides) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).then(if (slides) Modifier.basicMarquee(iterations = Int.MAX_VALUE, repeatDelayMillis = 2_000, initialDelayMillis = 2_000) else Modifier))
                Heart(t.song, 3.dp, Modifier.padding(start = 8.dp))
            }
        }
        Spacer(Modifier.height(if (large) 10.dp else 6.dp))
        Row(
            Modifier.fillMaxWidth().graphicsLayer {
                alpha = smoothStep()?.let { (it * 1.15f).coerceIn(0f, 1f) } ?: 1f
            },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FadeText(t.song.artist.lowercase(), pixel(subSize, SAID), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { openArtist(t.song) }))
            if (t.song.album.isNotBlank() && t.song.kind != "episode") {
                Spacer(Modifier.width(14.dp))
                FadeText(
                    t.song.album.lowercase(),
                    pixel(subSize, SAID),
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

@Composable
private fun PlayerMorePopup(
    song: Song,
    sleepAt: Long,
    standbyEnabled: Boolean,
    broadsideEnabled: Boolean,
    onClose: () -> Unit,
    onStandby: () -> Unit,
    onBroadside: () -> Unit,
    onStop: () -> Unit,
) {
    val keptSet by Offline.kept.collectAsState()
    val keepingSet by Offline.keeping.collectAsState()
    val songKept = Offline.isKept(song, keptSet)
    val songKeeping = Offline.isKeeping(song, keepingSet)
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }

    Popup(
        popupPositionProvider = object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset {
                val x = (anchorBounds.right - popupContentSize.width).coerceIn(gap, (windowSize.width - popupContentSize.width - gap).coerceAtLeast(gap))
                val y = (anchorBounds.bottom + gap).coerceAtMost((windowSize.height - popupContentSize.height - gap).coerceAtLeast(gap))
                return IntOffset(x, y)
            }
        },
        onDismissRequest = onClose,
        properties = PopupProperties(focusable = true),
    ) {
        Column(
            Modifier
                .width(IntrinsicSize.Max)
                .widthIn(min = 216.dp)
                .background(Ink.black)
                .border(1.dp, Ink.line)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            if (standbyEnabled) {
                BasicText(
                    "DESK MODE",
                    style = pixel(12.sp, Ink.ink),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onClose(); onStandby() })
                        .padding(vertical = 7.dp),
                )
            }
            if (song.kind != "station" && song.kind != "episode") {
                BasicText(
                    "WATCH OFFICIAL MV",
                    style = pixel(12.sp, Ink.ink),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                            onClose()
                            Pages.mvSong = song
                        })
                        .padding(vertical = 7.dp),
                )
            }
            if (broadsideEnabled && song.kind != "station" && song.kind != "episode") {
                BasicText(
                    "LYRIC POSTER",
                    style = pixel(12.sp, Ink.ink),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onClose(); onBroadside() })
                        .padding(vertical = 7.dp),
                )
            }
            if (Offline.keepable(song)) {
                val offLabel = when {
                    songKept -> "REMOVE OFFLINE"
                    songKeeping -> "CANCEL OFFLINE"
                    else -> "KEEP OFFLINE"
                }
                BasicText(
                    offLabel,
                    style = pixel(12.sp, if (songKept) Ink.mid else Ink.ink),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                            onClose()
                            if (songKept || songKeeping) Offline.remove(listOf(song.id)) else Offline.keep(listOf(song))
                        })
                        .padding(vertical = 7.dp),
                )
            }
            val case3DOn by PlayerLook.case3D.collectAsState()
            if (song.kind != "station") {
                BasicText(
                    "3D CASE: ${if (case3DOn) "ON" else "OFF"}",
                    style = pixel(12.sp, if (case3DOn) Ink.ink else Ink.mid),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                            onClose()
                            PlayerLook.setCase3D(!case3DOn)
                        })
                        .padding(vertical = 7.dp),
                )
            }
            Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Ink.line))
            if (sleepAt != 0L) {
                BasicText(
                    "${Sleep.said().uppercase()} · OFF",
                    style = pixel(12.sp, Ink.ink),
                    modifier = Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onClose(); Sleep.set(null) })
                        .padding(vertical = 6.dp),
                )
            } else {
                BasicText("SLEEP TIMER", style = pixel(10.sp, Ink.dim), modifier = Modifier.padding(bottom = 4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf(15 to "15M", 30 to "30M", 60 to "60M", 0 to "END").forEach { (m, w) ->
                        Word(w, pixel(12.sp, Ink.ink), touch = 4.dp) {
                            onClose()
                            Sleep.set(m)
                        }
                    }
                }
            }
            Box(Modifier.padding(vertical = 6.dp).fillMaxWidth().height(1.dp).background(Ink.line))
            BasicText(
                "STOP PLAYBACK",
                style = pixel(12.sp, RED),
                modifier = Modifier.fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onClose(); onStop() })
                    .padding(vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun Sleeve(
    t: Now,
    side: Dp,
    modifier: Modifier,
    mixing: Automix.Mixing? = null,
    mixThrough: State<Float?> = remember { mutableStateOf(null) },
    allow3D: Boolean = true,
    wheelModifier: Modifier = Modifier,
) {
    val c = rememberCover(t.song.cover, 1200)
    val coverLook by PlayerLook.cover.collectAsState()
    val case3D by PlayerLook.case3D.collectAsState()
    val density = LocalDensity.current.density
    val pxSide = side.value * density
    val styledCover by produceState<Pair<androidx.compose.ui.graphics.ImageBitmap, Boolean>?>(null, c, coverLook, pxSide) {
        val art = c ?: return@produceState
        val lk = coverLook ?: run { value = null; return@produceState }
        value = Here.off { Looks.draw(art.image, lk, art.accent, pxSide, density) }?.let { it to lk.crisp }
    }
    val late by produceState(false, t.song.albumId) { delay(1_500); value = true }
    val activeMix = mixing?.takeIf { it.intoId == t.song.id }
    val prevCover = activeMix?.fromCover?.let { rememberCover(it, 1200) }
    val style = activeMix?.style ?: Automix.STYLE_BLEND
    if (allow3D && case3D && t.song.kind != "station") {
        AlbumCase3D(
            t = t,
            side = side,
            cover = c,
            styledCover = styledCover,
            late = late,
            mixing = mixing,
            mixThrough = mixThrough,
            prevCover = prevCover,
            modifier = modifier,
        )
        return
    }
    fun smoothStep(): Float? = if (activeMix == null) null else mixThrough.value?.let { v ->
        val cv = v.coerceIn(0f, 1f)
        cv * cv * (3f - 2f * cv)
    }
    var showMotion by remember(t.song.id) { mutableStateOf(activeMix == null) }
    LaunchedEffect(activeMix == null, t.song.id) {
        if (activeMix == null) {
            if (!showMotion) {
                delay(420)
                showMotion = true
            }
        } else {
            showMotion = false
        }
    }
    Box(modifier.then(wheelModifier).size(side)) {
        if (activeMix != null) {
            Box(Modifier.fillMaxSize().graphicsLayer {
                val smooth = smoothStep()
                if (smooth == null) {
                    alpha = 0f
                    return@graphicsLayer
                }
                alpha = when (style) {
                    Automix.STYLE_ECHO, Automix.STYLE_REVERB -> (1f - smooth * 0.86f).coerceIn(0f, 1f)
                    Automix.STYLE_REPEATER -> if (smooth < 0.45f) 1f else (1f - (smooth - 0.45f) / 0.55f).coerceIn(0f, 1f)
                    else -> (1f - smooth * smooth).coerceIn(0f, 1f)
                }
                val s = when (style) {
                    Automix.STYLE_ECHO, Automix.STYLE_REVERB -> 1f - 0.08f * smooth
                    Automix.STYLE_REPEATER -> 1f + 0.03f * kotlin.math.sin(smooth * kotlin.math.PI.toFloat() * 4f)
                    else -> 1f - 0.05f * smooth
                }
                scaleX = s
                scaleY = s
                translationX = when (style) {
                    Automix.STYLE_SWEEP -> -pxSide * 0.08f * smooth
                    Automix.STYLE_BLEND -> -pxSide * 0.05f * smooth
                    else -> 0f
                }
            }) {
                if (prevCover != null) Image(prevCover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
                else NameCover(activeMix.fromAlbum.ifEmpty { activeMix.fromTitle }, side)
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val smooth = smoothStep()
            alpha = when {
                smooth == null -> 1f
                style == Automix.STYLE_ECHO || style == Automix.STYLE_REVERB -> (smooth * 1.15f).coerceIn(0f, 1f)
                else -> smooth
            }
            val s = when {
                smooth == null -> 1f
                style == Automix.STYLE_SWEEP -> 0.96f + 0.04f * smooth
                style == Automix.STYLE_REPEATER -> 0.92f + 0.08f * smooth
                else -> 0.94f + 0.06f * smooth
            }
            scaleX = s
            scaleY = s
            translationX = when {
                smooth == null -> 0f
                style == Automix.STYLE_SWEEP -> pxSide * 0.08f * (1f - smooth)
                style == Automix.STYLE_BLEND -> pxSide * 0.05f * (1f - smooth)
                else -> 0f
            }
        }) {
            if (t.song.kind == "station") StationCover(t.song, Modifier.fillMaxSize(), moving = t.playing)
            else if (styledCover != null) {
                val (img, crisp) = styledCover!!
                Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = if (crisp) FilterQuality.None else FilterQuality.Low)
            }
            else if (c != null) Image(c.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
            else if (late || t.song.cover == null) NameCover(t.song.album.ifEmpty { t.song.title }, side)
            if (t.song.kind != "station" && activeMix == null && showMotion) MovingCover(t.song.artist, t.song.album, t.song.title, t.playing, Modifier.fillMaxSize())
        }
    }
}

private data class BackdropSlot(val song: Song, val cover: Art?)

/**
 * Behind the player: two alternating fixed slots so outgoing Canvas/cover layers never rebuild mid-fade and
 * smoothly crossfade out/in during AutoMix (locked to [mixThrough]) and manual skips.
 */
@Composable
private fun Backdrop(cover: Art?, n: Now, mixing: Automix.Mixing?, mixThrough: State<Float?>) {
    val look by Looks.on.collectAsState()
    val canvasOn by Moving.canvasOn.collectAsState()
    var activeSlot by remember { mutableIntStateOf(0) }
    var slot0 by remember { mutableStateOf<BackdropSlot?>(BackdropSlot(n.song, cover)) }
    var slot1 by remember { mutableStateOf<BackdropSlot?>(null) }
    var wasAutoMix by remember { mutableStateOf(false) }
    var lastMixProgress by remember { mutableStateOf(1f) }
    val manualMix = remember { Animatable(1f) }

    val activeMix = mixing?.takeIf { it.intoId == n.song.id }
    val latestCover by rememberUpdatedState(cover)

    // Swap slots and run transition strictly on song change so async cover loading never cancels the fade
    LaunchedEffect(n.song.id) {
        val current = if (activeSlot == 0) slot0 else slot1
        if (current?.song?.id == n.song.id) {
            val updated = BackdropSlot(n.song, latestCover)
            if (activeSlot == 0) slot0 = updated else slot1 = updated
        } else {
            val nextSlot = 1 - activeSlot
            val nextItem = BackdropSlot(n.song, latestCover)
            if (nextSlot == 0) slot0 = nextItem else slot1 = nextItem
            activeSlot = nextSlot
            val isAuto = mixing?.intoId == n.song.id
            wasAutoMix = isAuto
            if (isAuto) {
                lastMixProgress = mixThrough.value ?: 0f
                manualMix.snapTo(lastMixProgress)
            } else {
                manualMix.snapTo(0f)
                manualMix.animateTo(1f, tween(650, easing = Motion.expo))
                if (nextSlot == 0) slot1 = null else slot0 = null
            }
        }
    }

    // Update current song's cover asynchronously without interrupting any active fade or cleanup
    LaunchedEffect(cover, n.song.id) {
        val current = if (activeSlot == 0) slot0 else slot1
        if (current?.song?.id == n.song.id && current.cover !== cover) {
            val updated = BackdropSlot(n.song, cover)
            if (activeSlot == 0) slot0 = updated else slot1 = updated
        }
    }

    // Clean up outgoing AutoMix slot once AutoMix finishes (staggered slightly when already faded out so UIKitView release never collides with the transition frame)
    LaunchedEffect(activeMix != null, n.song.id) {
        if (wasAutoMix && activeMix == null) {
            val startAt = lastMixProgress.coerceIn(0f, 1f)
            if (startAt < 0.96f) {
                manualMix.snapTo(startAt)
                manualMix.animateTo(1f, tween(320, easing = Motion.expo))
            } else {
                manualMix.snapTo(1f)
                delay(180)
            }
            if (activeSlot == 0) slot1 = null else slot0 = null
            wasAutoMix = false
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current.density
        val shown = maxOf(maxWidth, maxHeight).value * density
        val slots = listOf(slot0, slot1)
        val hasBoth = slot0 != null && slot1 != null && slot0?.song?.id != slot1?.song?.id
        slots.forEachIndexed { idx, item ->
            if (item == null) return@forEachIndexed
            val isCurrent = idx == activeSlot
            androidx.compose.runtime.key(item.song.id) {
                BackdropLayerContent(
                    item = item,
                    playing = n.playing,
                    look = look,
                    canvasOn = canvasOn,
                    shown = shown,
                    density = density,
                    weightProvider = {
                        val live = if (activeMix != null) mixThrough.value else null
                        if (live != null) lastMixProgress = live
                        val progress = (live ?: manualMix.value).coerceIn(0f, 1f)
                        when {
                            !hasBoth -> if (isCurrent) 1f else 0f
                            isCurrent -> progress
                            else -> 1f - progress
                        }.coerceIn(0f, 1f)
                    },
                    modifier = Modifier.fillMaxSize().zIndex(if (isCurrent) 1f else 0f),
                )
            }
        }
    }
}

@Composable
private fun BackdropLayerContent(
    item: BackdropSlot,
    playing: Boolean,
    look: Look,
    canvasOn: Boolean,
    shown: Float,
    density: Float,
    weightProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val song = item.song
    val cover = item.cover
    var canvasShown by remember(song.id) { mutableStateOf(false) }
    val dimStatic by animateFloatAsState(if (canvasShown) 0.42f else 1f, tween(600), label = "canvas-dim")

    Box(modifier.graphicsLayer { alpha = weightProvider() }) {
        if (song.kind == "station") {
            val stationRings by produceState<ImageBitmap?>(null, song.id, shown) {
                val cells = StationSleeve.cells(shown, density)
                value = Here.off { StationSleeve.rings(song.id, cells, 1f, 0) }
            }
            stationRings?.let { img ->
                Image(
                    img,
                    null,
                    Modifier.fillMaxSize().graphicsLayer { alpha = 0.28f },
                    contentScale = ContentScale.Crop,
                    filterQuality = FilterQuality.None,
                )
            }
            return@Box
        }
        val drawn by produceState<Pair<ImageBitmap, Look>?>(null, song.id, cover, look, shown) {
            if (cover == null || look == Look.PLAIN) {
                value = null
                return@produceState
            }
            val rendered = Here.off { Looks.draw(cover.image, look, cover.accent, shown, density) }
            value = rendered?.let { it to look }
        }
        drawn?.let { (img, shape) ->
            val fade = remember(img) { Animatable(0f) }
            LaunchedEffect(img) { fade.animateTo(shape.alpha, tween(600)) }
            Image(
                img,
                null,
                Modifier.fillMaxSize().graphicsLayer { alpha = fade.value * dimStatic },
                alignment = BiasAlignment(0f, -0.45f),
                contentScale = ContentScale.Crop,
                filterQuality = if (shape.crisp) FilterQuality.None else FilterQuality.Low,
            )
        }
        if (canvasOn || look != Look.PLAIN) {
            CanvasBehind(
                title = song.title,
                artist = song.artist,
                album = song.album,
                playing = playing,
                strength = if (look == Look.AS_IS || look == Look.PLAIN) 0.6f else look.alpha.coerceAtLeast(0.45f),
                modifier = Modifier.fillMaxSize(),
                onShown = { canvasShown = it },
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
internal val PLAY = listOf("#....", "##...", "###..", "####.", "#####", "####.", "###..", "##...", "#....")
internal val PAUSE = listOf("##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##", "##.##")
internal val NEXT = listOf("#...#", "##..#", "###.#", "#####", "###.#", "##..#", "#...#")
internal val SHUFFLE = listOf("........#..", "##....#####", "..#..#..#..", "...##......", "..#..#..#..", "##....#####", "........#..")
private val REPEAT = listOf("..#........", ".##########", "#.#.......#", "#.........#", "#.......#.#", "##########.", "........#..")
private val REPEAT_ONE = listOf("..#........", ".##########", "#.#.......#", "#....#....#", "#.......#.#", "##########.", "........#..")
/** close: the player goes down, as it's pulled. Also the menu's chevron. */
val CLOSE = listOf("##...##", ".##.##.", "..###..", "...#...")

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
    val mixThrough = remember(mixing, n.playing) { mutableStateOf<Float?>(if (mixing != null) 0f else null) }
    LaunchedEffect(mixing, n.playing) {
        val m = mixing
        if (m == null) {
            mixThrough.value = null
            return@LaunchedEffect
        }
        while (true) {
            val t = m.through(nowMs())
            mixThrough.value = t
            if (t == null || !n.playing) break
            delay(33)
        }
    }
    val activeMix = mixing?.takeIf { it.intoId == n.song.id }
    val oldCover = activeMix?.fromCover?.let { rememberCover(it, 300) }
    val oldAccent = oldCover?.accent ?: Ink.mid
    val activePoint = if (activeMix == null) point?.takeIf { it.songId == n.song.id && n.duration > 0 } else null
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
            // AutoMix-aware top bar progress line (dynamic cut position + overlap window)
            val targetCutFrac = activePoint?.let { (it.cutMs.toFloat() / n.duration).coerceIn(0.02f, 0.99f) } ?: 0.98f
            val animatedCutFrac by animateFloatAsState(targetCutFrac, tween(280, easing = Motion.expo), label = "miniCutFrac")
            val targetFadeEndFrac = activePoint?.let { ((it.cutMs + it.fadeMs).toFloat() / n.duration).coerceIn(targetCutFrac, 1f) } ?: 1f
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val linePx = 1.dp.toPx()
                val y = 1.dp.toPx()
                val w = size.width
                val activeThrough = if (activeMix != null) mixThrough.value else null
                if (activeThrough != null) {
                    val x = w * activeThrough.coerceIn(0f, 1f)
                    drawRect(accent, Offset(0f, y), Size(x, linePx))
                    drawRect(oldAccent, Offset(x, y), Size(w - x, linePx))
                } else if (activePoint != null) {
                    val cutFrac = animatedCutFrac.coerceIn(0.02f, 0.99f)
                    val cut = w * cutFrac
                    val fadeEnd = w * targetFadeEndFrac.coerceIn(cutFrac, 1f)
                    drawRect(Ink.line, Offset(0f, y), Size(cut, linePx))
                    drawRect(accent, Offset(0f, y), Size(w * frac.coerceAtMost(cutFrac), linePx))
                    val dot = 2.dp.toPx()
                    var dx = cut + dot * 2
                    while (dx < fadeEnd) {
                        drawRect(Ink.dim, Offset(dx, y), Size(dot, linePx))
                        dx += dot * 3
                    }
                    if (fadeEnd < w) {
                        drawRect(Ink.line.copy(alpha = 0.35f), Offset(fadeEnd, y), Size(w - fadeEnd, linePx))
                    }
                    drawRect(lerp(Ink.mid, accent, 0.35f), Offset(cut - 0.75.dp.toPx(), 0f), Size(1.5.dp.toPx(), 4.dp.toPx()))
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
                    // LEFT: cover + title + artist (cross-dissolved during AutoMix)
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        val miniSide = if (wide) 56.dp else 62.dp
                        fun smoothMini(): Float? = if (activeMix == null) null else mixThrough.value?.let { v ->
                            val c = v.coerceIn(0f, 1f)
                            c * c * (3f - 2f * c)
                        }
                        Box(Modifier.size(miniSide)) {
                            if (activeMix != null) {
                                Box(Modifier.fillMaxSize().graphicsLayer {
                                    val sm = smoothMini()
                                    alpha = if (sm == null) 0f else (1f - sm * sm).coerceIn(0f, 1f)
                                }) {
                                    if (oldCover != null) Image(oldCover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    else NameCover(activeMix.fromAlbum.ifEmpty { activeMix.fromTitle }, miniSide)
                                }
                            }
                            Box(Modifier.fillMaxSize().graphicsLayer { alpha = smoothMini() ?: 1f }) {
                                if (n.song.kind == "station") StationCover(n.song, Modifier.fillMaxSize(), moving = n.playing)
                                else if (cover != null) Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                else NameCover(n.song.album.ifEmpty { n.song.title }, miniSide)
                            }
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(n.song.title.uppercase(), style = headline(if (wide) 18.sp else 19.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(3.dp))
                            val sub = activeMix?.let {
                                val tag = if (it.mode == Automix.AUTOMIX) "${it.mode} · ${it.style}" else it.mode
                                "$tag from ${it.fromTitle.lowercase()}"
                            } ?: n.song.artist.lowercase()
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
                        } else {
                            Word(
                                "now",
                                pixel(13.sp, if (Pages.nowOpen) Ink.ink else Ink.mid),
                                Modifier.padding(start = 6.dp),
                                touch = 8.dp,
                            ) { Pages.nowOpen = !Pages.nowOpen }
                        }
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
    val mixStyle by Automix.style.collectAsState()
    val sleepAt by Sleep.at.collectAsState()
    val queue by Sound.songs.collectAsState()
    val keptSet by Offline.kept.collectAsState()
    val keepingSet by Offline.keeping.collectAsState()
    val songKept = Offline.isKept(n.song, keptSet)
    val songKeeping = Offline.isKeeping(n.song, keepingSet)
    val density = LocalDensity.current
    val gap = with(density) { 8.dp.roundToPx() }

    val groups = listOfNotNull(
        listOfNotNull(
            "up next" to onOpenQueue,
            when {
                !Offline.keepable(n.song) -> null
                songKept -> "remove offline" to { Offline.remove(listOf(n.song.id)) }
                songKeeping -> "cancel offline download" to { Offline.remove(listOf(n.song.id)) }
                else -> "keep offline" to { Offline.keep(listOf(n.song)) }
            },
            "stop" to { Sound.stop(); Pages.nowOpen = false },
        ),
        listOfNotNull(
            "similar: ${if (radio) "on" else "off"}" to { Sound.radio(!radio) },
            ("mix radio (bpm + key)" to { Sound.playMixRadio(n.song, queue) }).takeIf { n.song.kind != "station" && n.song.kind != "episode" },
            "transition: ${if (mixMode == Automix.OFF) "no fades" else mixMode}" to { Automix.cycleMode() },
            ("mix style: $mixStyle" to { Automix.cycleStyle() }).takeIf { mixMode == Automix.AUTOMIX },
        ),
        listOf(
            "mini player" to onOpenNow,
            "full screen: ${if (PlayerLook.fullScreen.collectAsState().value) "on" else "off"}" to {
                val next = !PlayerLook.fullScreen.value
                PlayerLook.setFullScreen(next)
                if (next) onOpenPlayer()
            },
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
    val mixThrough = remember(mixing, n.playing) { mutableStateOf<Float?>(if (mixing != null) 0f else null) }
    LaunchedEffect(mixing, n.playing) {
        val m = mixing
        if (m == null) {
            mixThrough.value = null
            return@LaunchedEffect
        }
        while (true) {
            val t = m.through(nowMs())
            mixThrough.value = t
            if (t == null || !n.playing) break
            delay(33)
        }
    }
    var sleepOpen by remember { mutableStateOf(false) }
    var toneOpen by remember { mutableStateOf(false) }
    val tonePreset by TonePrefs.preset.collectAsState()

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
                    KeepOfflineWord(listOf(n.song), size = 11.sp, compact = true, upper = true, modifier = Modifier.padding(end = 12.dp))
                    Word("FULL PLAYER", pixel(12.sp, Ink.mid), touch = 6.dp, onClick = onOpenPlayer)
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Word("UP NEXT", pixel(12.sp, if (!sleepOpen && !toneOpen) Ink.ink else Ink.dim), touch = 6.dp) {
                        sleepOpen = false; toneOpen = false
                    }
                    Word(
                        if (tonePreset != "flat" || TonePrefs.isActive()) TonePrefs.summary().uppercase() else "TONE",
                        pixel(12.sp, if (toneOpen || tonePreset != "flat" || TonePrefs.isActive()) Ink.ink else Ink.dim),
                        touch = 6.dp,
                    ) {
                        toneOpen = !toneOpen
                        if (toneOpen) sleepOpen = false
                    }
                    Word("STOP", pixel(12.sp, Ink.mid), touch = 6.dp) { Sound.stop(); onClose() }
                    Word(
                        if (sleepAt == 0L) "SLEEP" else Sleep.said().uppercase(),
                        pixel(12.sp, if (sleepOpen || sleepAt != 0L) Ink.ink else Ink.dim),
                        touch = 6.dp,
                    ) {
                        sleepOpen = !sleepOpen
                        if (sleepOpen) toneOpen = false
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (toneOpen) {
                    ToneConsole(accent = accent, compact = true)
                } else if (sleepOpen) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(15, 30, 60).forEach { m ->
                            Word("SLEEP IN $m MIN", pixel(13.sp), touch = 6.dp) { Sleep.set(m); sleepOpen = false }
                        }
                        Word("SLEEP AT THE SONG'S END", pixel(13.sp), touch = 6.dp) { Sleep.set(0); sleepOpen = false }
                        if (sleepAt != 0L) Word("CANCEL SLEEP", pixel(13.sp, RED), touch = 6.dp) { Sleep.set(null); sleepOpen = false }
                    }
                } else {
                    val list = rememberLazyListState()
                    val avoidCoverAi by SoundPrefs.avoidCoversAndAi.collectAsState()
                    var selecting by remember { mutableStateOf(false) }
                    var selected by remember { mutableStateOf(emptySet<Int>()) }
                    LaunchedEffect(queue.size) {
                        if (selected.isNotEmpty()) selected = selected.filterTo(HashSet()) { it in queue.indices }
                        if (queue.isEmpty()) selecting = false
                    }
                    LaunchedEffect(n.index, queue.size, selecting) {
                        if (!selecting && n.index in queue.indices) list.animateScrollToItem(n.index)
                    }
                    Fit(least = 10f / 12) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Word(
                                if (radio) "KEEP SIMILAR" else "STOPS AT END",
                                pixel(11.sp, if (radio) Ink.ink else Ink.mid),
                                touch = 4.dp,
                            ) { Sound.radio(!radio) }
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Word(
                                    if (avoidCoverAi) "NO COVERS/AI: ON" else "NO COVERS/AI: OFF",
                                    pixel(11.sp, if (avoidCoverAi) Ink.ink else OFF),
                                    touch = 4.dp,
                                ) { Sound.toggleAvoidCoversAndAi() }
                                if (queue.isNotEmpty()) {
                                    Word(
                                        if (selecting) "DONE" else "SELECT",
                                        pixel(11.sp, if (selecting) Ink.ink else Ink.mid),
                                        touch = 4.dp,
                                    ) {
                                        selecting = !selecting
                                        if (!selecting) selected = emptySet()
                                    }
                                }
                            }
                        }
                    }
                    if (selecting) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText("${selected.size} selected", style = pixel(11.sp, Ink.mid), modifier = Modifier.weight(1f))
                            if (selected.isNotEmpty()) {
                                Word("clear", pixel(11.sp, Ink.mid), Modifier.padding(end = 12.dp), touch = 4.dp) {
                                    selected = emptySet()
                                }
                                Word("remove ${selected.size}", pixel(11.sp, RED), touch = 4.dp) {
                                    val drop = selected
                                    selected = emptySet()
                                    selecting = false
                                    Sound.removeAll(drop)
                                }
                            }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                        Spacer(Modifier.height(4.dp))
                    } else {
                        MoodBar(n.song, Modifier.fillMaxWidth().padding(bottom = 6.dp))
                    }
                    LazyColumn(state = list, modifier = Modifier.weight(1f).fillMaxWidth().feather(list)) {
                        itemsIndexed(queue) { i, s ->
                            val on = i == n.index
                            val played = i < n.index
                            val picked = i in selected
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                        if (selecting) {
                                            selected = if (picked) selected - i else selected + i
                                        } else {
                                            Sound.jump(i)
                                        }
                                    })
                                    .padding(vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (selecting) {
                                    PixelCheck(picked)
                                    Spacer(Modifier.width(8.dp))
                                } else if (on) {
                                    Box(Modifier.width(2.dp).height(24.dp).background(accent))
                                    Spacer(Modifier.width(8.dp))
                                } else {
                                    Spacer(Modifier.width(10.dp))
                                }
                                Column(Modifier.weight(1f)) {
                                    BasicText(
                                        s.title.uppercase(),
                                        style = headline(15.sp, if (picked || on) Ink.ink else if (played) Ink.dim else Ink.mid),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    BasicText(
                                        s.artist.lowercase(),
                                        style = pixel(11.sp, if (picked || on) Ink.ink else Ink.dim),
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
    val transMode by Lyrics.transMode.collectAsState()
    val transGen by Lyrics.transGeneration.collectAsState()
    var lastKey by remember { mutableStateOf("") }
    val songKey = "${s.id}|${s.title}|${s.artist}|$on"
    val lines by produceState<List<Line>?>(null, s.id, s.title, s.artist, on, transMode, transGen) {
        if (lastKey != songKey) {
            value = null
            lastKey = songKey
        }
        if (!on || s.kind == "station" || s.kind == "episode") {
            value = null
            return@produceState
        }
        var base: List<Line>?
        while (true) {
            base = Here.off { runCatching { Lyrics.of(s) }.getOrNull() }
            if (base != null) break
            delay(60_000)   // out of reach: asked again in a minute
        }
        value = base
        if (transMode != Lyrics.TRANS_OFF && !base.isNullOrEmpty() && Lyrics.needsTranslation(s, base)) {
            val withTrans = Here.off { runCatching { Lyrics.translateIfNeeded(s, base, transMode) }.getOrNull() }
            if (withTrans != null && withTrans.any { it.translation.isNotBlank() }) {
                value = withTrans
            }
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
private fun LyricsBlock(l: Lyric, modifier: Modifier, fill: Boolean = false, onTap: (() -> Unit)? = null) {
    val tap by rememberUpdatedState(onTap)
    val drift = with(LocalDensity.current) { Motion.drift.roundToPx() }
    val scroll = androidx.compose.foundation.rememberScrollState()
    val scope = rememberCoroutineScope()
    var touched by remember { mutableLongStateOf(0L) }
    val untimed = l.lines.firstOrNull()?.let { it.at < 0 } == true
    Lyrics.roman.collectAsState().value
    Lyrics.transOn.collectAsState().value
    LaunchedEffect(touched) {
        if (touched == 0L) return@LaunchedEffect
        delay(4_000)
        if (!scroll.isScrollInProgress) touched = 0L
    }
    val drag = androidx.compose.foundation.gestures.rememberDraggableState { d -> touched = nowMs(); scroll.dispatchRawDelta(-d) }
    val lyricsSize by PlayerLook.lyricsSize.collectAsState()
    val editorialOn by PlayPrefs.editorialLyrics.collectAsState()
    val lyricMode by PlayPrefs.lyricMode.collectAsState()
    val activeStyle = if (editorialOn) lyricMode else PlayPrefs.LYRIC_SCROLL
    val sizeMul = when (lyricsSize) { "small" -> 0.82f; "large" -> 1.18f; else -> 1.0f }
    BoxWithConstraints(
        modifier.clipToBounds().feather({ if (touched != 0L || (untimed && scroll.value > 0)) 1f else 0f }, { 1f })
            .draggable(drag, androidx.compose.foundation.gestures.Orientation.Vertical, onDragStopped = { v ->
                touched = nowMs()
                scope.launch { scroll.animateScrollBy(-v * .25f, tween(Motion.ENTER * 3, easing = Motion.expo)) }
            })
            .then(if (onTap == null) Modifier else Modifier.pointerInput(Unit) { detectTapGestures(onTap = { tap?.invoke() }) }),
    ) {
        val k = minOf(maxHeight / 330.dp, maxWidth / (if (fill) 350.dp else 380.dp)).coerceIn(.6f, if (fill) 1.3f else 1.15f) * sizeMul
        val ahead = if (fill) ((maxHeight / (56.dp * k)).toInt() - 2).coerceIn(3, 12) else 3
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
                        val ro = Lyrics.romanOf(line)
                        val tr = Lyrics.transOf(line)
                        Column(
                            Modifier.fillMaxWidth().onPlaced { tops[i] = it.positionInParent().y.toInt() }.then(
                                if (untimed) Modifier else Modifier.clickable(remember { MutableInteractionSource() }, indication = null,
                                    onClick = felt { Sound.seek(line.at); touched = 0L })
                            ).padding(bottom = 12.dp * k),
                        ) {
                            BasicText(line.words.uppercase(), style = headline((if (untimed) 20.sp else 24.sp) * k, if (untimed || i == l.index) Ink.ink else Ink.dim))
                            if (ro.isNotEmpty()) BasicText(ro.lowercase(), style = pixel(13.sp * k, Ink.mid), modifier = Modifier.padding(top = 4.dp * k))
                            if (tr.isNotEmpty()) BasicText(tr, style = pixel(14.sp * k, if (untimed || i == l.index) Ink.ink.copy(alpha = 0.85f) else Ink.mid), modifier = Modifier.padding(top = 4.dp * k))
                        }
                    }
                }
            } else if (activeStyle == PlayPrefs.LYRIC_FLASH) {
                val sung = lines.getOrNull(l.index)?.takeIf { it.words.isNotBlank() }
                if (sung == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        BasicText("...", style = headline(40.sp * k, Ink.dim))
                    }
                } else {
                    val activeWord = remember(sung, l.position, l.index) {
                        if (sung.parts.isNotEmpty()) {
                            (sung.parts.lastOrNull { it.first <= l.position + Lyrics.LEAD } ?: sung.parts.first()).second.trim()
                        } else {
                            val tokens = flashWordsOf(sung.words)
                            if (tokens.size <= 1) sung.words.trim()
                            else {
                                val nextAt = lines.drop(l.index + 1).firstOrNull { it.words.isNotBlank() }?.at ?: (sung.at + 3200L)
                                val span = (nextAt - sung.at).coerceIn(800L, 6500L)
                                val prog = ((l.position + Lyrics.LEAD - sung.at).toFloat() / span.toFloat()).coerceIn(0f, 0.999f)
                                tokens[(prog * tokens.size).toInt().coerceIn(0, tokens.lastIndex)]
                            }
                        }
                    }
                    Column(
                        Modifier.fillMaxSize().padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AnimatedContent(
                            targetState = activeWord.uppercase(),
                            transitionSpec = {
                                (scaleIn(tween(90, easing = Motion.expo), initialScale = 0.90f) + fadeIn(tween(90))) togetherWith
                                    fadeOut(tween(70))
                            },
                            label = "wordFlash",
                        ) { w ->
                            Fit(least = 0.42f) {
                                BasicText(
                                    w,
                                    style = headline(72.sp * k, Ink.ink).copy(textAlign = TextAlign.Center),
                                    maxLines = 1,
                                )
                            }
                        }
                        Spacer(Modifier.height(18.dp * k))
                        BasicText(
                            sung.words.uppercase(),
                            style = pixel(13.sp * k, Ink.mid).copy(textAlign = TextAlign.Center),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Lyrics.romanOf(sung).takeIf { it.isNotEmpty() }?.let { ro ->
                            BasicText(ro.lowercase(), style = pixel(11.sp * k, Ink.dim).copy(textAlign = TextAlign.Center), modifier = Modifier.padding(top = 4.dp))
                        }
                        Lyrics.transOf(sung).takeIf { it.isNotEmpty() }?.let { tr ->
                            BasicText(tr, style = pixel(14.sp * k, Ink.ink.copy(alpha = 0.85f)).copy(textAlign = TextAlign.Center), modifier = Modifier.padding(top = 6.dp))
                        }
                    }
                }
            } else if (activeStyle == PlayPrefs.LYRIC_CINEMA) {
                Box(Modifier.fillMaxSize()) {
                    // 16mm film grain & letterbox hairline frame
                    Canvas(Modifier.fillMaxSize()) {
                        val lineW = 1.dp.toPx()
                        drawRect(Ink.line.copy(alpha = 0.6f), Offset.Zero, Size(size.width, lineW))
                        drawRect(Ink.line.copy(alpha = 0.6f), Offset(0f, size.height - lineW), Size(size.width, lineW))
                        val grainSeed = (l.position / 120L).toInt()
                        var g = 0
                        while (g < 28) {
                            val gx = (((grainSeed * 1103515245 + g * 2654435761L).toInt() ushr 16) and 0xFFFF) / 65535f * size.width
                            val gy = (((grainSeed * 214013 + g * 1597334677L).toInt() ushr 16) and 0xFFFF) / 65535f * size.height
                            drawRect(Ink.ink.copy(alpha = 0.06f), Offset(gx, gy), Size(2.dp.toPx(), 1.dp.toPx()))
                            g++
                        }
                    }
                    AnimatedContent(
                        targetState = l.index,
                        transitionSpec = { fadeIn(tween(150)) togetherWith fadeOut(tween(120)) },
                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(bottom = 14.dp, start = 8.dp, end = 8.dp),
                        label = "cinemaSub",
                    ) { i ->
                        val sung = lines.getOrNull(i)?.takeIf { it.words.isNotBlank() }
                        Column(
                            Modifier.fillMaxWidth()
                                .background(Ink.black.copy(alpha = 0.72f))
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            if (sung != null) {
                                BasicText(
                                    sung.words.uppercase(),
                                    style = headline(20.sp * k, Ink.ink).copy(textAlign = TextAlign.Center),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Lyrics.transOf(sung).takeIf { it.isNotEmpty() }?.let { tr ->
                                    BasicText(
                                        tr,
                                        style = pixel(14.sp * k, Ink.ink.copy(alpha = 0.90f)).copy(textAlign = TextAlign.Center),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 5.dp),
                                    )
                                } ?: Lyrics.romanOf(sung).takeIf { it.isNotEmpty() }?.let { ro ->
                                    BasicText(
                                        ro.lowercase(),
                                        style = pixel(12.sp * k, Ink.mid).copy(textAlign = TextAlign.Center),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 5.dp),
                                    )
                                }
                            }
                        }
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
                val after = (i + 1 until lines.size).asSequence().map { lines[it] }.filter { it.words.isNotBlank() }.take(ahead).toList()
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
                        Lyrics.romanOf(it).takeIf { u -> u.isNotEmpty() }?.let { u ->
                            BasicText(u.lowercase(), style = pixel(15.sp * k, Ink.mid), modifier = Modifier.padding(top = 8.dp * k))
                        }
                        Lyrics.transOf(it).takeIf { u -> u.isNotEmpty() }?.let { u ->
                            BasicText(u, style = pixel(17.sp * k, Ink.ink.copy(alpha = 0.88f)), modifier = Modifier.padding(top = 8.dp * k))
                        }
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

/**
 * Full-screen StandBy Desk Vinyl Clock: pure OLED black, giant pixel clock, gently spinning vinyl record sleeve
 * (freezes on pause), live lyric + BPM/Camelot readout, and minimal monochrome transport controls.
 */
/**
 * Full-screen StandBy Desk Instrument: selectable faces (DECK turntable + tonearm, Swiss GRID, cinematic LYRIC),
 * optional fluted/blurred/dithered album atmosphere, live seconds & date, audio-reactive VU meter, and tap-to-clean dock mode.
 */
@Composable
private fun StandByClockOverlay(
    n: Now,
    cover: Art?,
    accent: Color,
    lyric: Lyric?,
    onClose: () -> Unit,
) {
    val less by Moves.less.collectAsState()
    val deskFace by PlayPrefs.deskFace.collectAsState()
    val deskBackdrop by PlayPrefs.deskBackdrop.collectAsState()
    val haptic = LocalHapticFeedback.current
    var chromeVisible by remember { mutableStateOf(true) }

    var angle by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(n.playing, n.moving, less, deskFace) {
        if (!n.playing || !n.moving || less || deskFace != "deck") return@LaunchedEffect
        var lastNs = 0L
        while (true) {
            withFrameNanos { ns ->
                if (lastNs != 0L) {
                    val dt = (ns - lastNs) / 1_000_000_000f
                    angle = (angle + dt * 42f) % 360f
                }
                lastNs = ns
            }
        }
    }

    val clockState by produceState(Triple("--:--", ":00", "")) {
        while (true) {
            val now = localNow()
            val hhmm = "${now.hour.toString().padStart(2, '0')}:${now.minute.toString().padStart(2, '0')}"
            val ss = ":${now.second.toString().padStart(2, '0')}"
            val d = now.date
            val dateStr = "${now.dayOfWeek.name.take(3)} · ${d.day.toString().padStart(2, '0')} ${d.month.name.take(3)} · ${d.year}"
            value = Triple(hhmm, ss, dateStr)
            delay(500)
        }
    }
    val (clockStr, secStr, dateStr) = clockState

    val backdropImg by produceState<ImageBitmap?>(null, cover, deskBackdrop) {
        val a = cover ?: run { value = null; return@produceState }
        val look = when (deskBackdrop) {
            "fluted" -> Look.FLUTED
            "blur" -> Look.BLUR
            "dither" -> Look.DITHER
            else -> null
        }
        value = if (look == null) null else Here.off { Looks.draw(a.image, look, a.accent, 720f, 1f) }
    }

    val endsVer by Automix.endsVersion.collectAsState()
    val ends = remember(n.song.id, endsVer) { Automix.endsOf(n.song.id) }
    val bpm = ends?.tail?.takeIf { it.sure >= Beat.SURE }?.bpm ?: ends?.head?.takeIf { it.sure >= Beat.SURE }?.bpm
    val key = ends?.tailKey?.camelot ?: ends?.headKey?.camelot
    val lineObj = lyric?.lines?.getOrNull(lyric.index)
    val currentLine = lineObj?.words?.takeIf { it.isNotBlank() }
    val currentSub = lineObj?.let { l ->
        l.translation.takeIf { it.isNotBlank() && !it.equals(l.words, ignoreCase = true) }
            ?: l.roman.takeIf { it.isNotBlank() && !it.equals(l.words, ignoreCase = true) }
    }
    val progress = if (n.duration > 0L) (n.position.toFloat() / n.duration.toFloat()).coerceIn(0f, 1f) else 0f

    Box(
        Modifier.fillMaxSize()
            .background(Ink.black)
            .clickable(remember { MutableInteractionSource() }, indication = null) { chromeVisible = !chromeVisible },
    ) {
        // Atmospheric art backdrop
        if (backdropImg != null) {
            Image(
                backdropImg!!,
                null,
                Modifier.fillMaxSize().graphicsLayer { alpha = if (deskBackdrop == "dither") 0.22f else 0.30f },
                contentScale = ContentScale.Crop,
                filterQuality = if (deskBackdrop == "dither") FilterQuality.None else FilterQuality.Low,
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Ink.black.copy(alpha = 0.65f),
                        0.45f to Ink.black.copy(alpha = 0.52f),
                        1f to Ink.black.copy(alpha = 0.88f),
                    ),
                ),
            )
        } else {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(listOf(accent.copy(alpha = 0.16f), Color.Transparent)),
                ),
            )
        }

        Column(
            Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 22.dp, vertical = 18.dp),
        ) {
            // Top Instrument Bar (tap backdrop to hide/show)
            AnimatedVisibility(
                visible = chromeVisible,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(180)),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        PlayPrefs.DESK_FACES.forEach { f ->
                            val active = deskFace == f
                            Word(f.uppercase(), pixel(11.sp, if (active) accent else Ink.dim), touch = 6.dp) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                PlayPrefs.setDeskFace(f)
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Word(
                        deskBackdrop.uppercase(),
                        pixel(11.sp, Ink.mid),
                        Modifier.padding(end = 14.dp),
                        touch = 6.dp,
                    ) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        val idx = PlayPrefs.DESK_BACKDROPS.indexOf(deskBackdrop)
                        PlayPrefs.setDeskBackdrop(PlayPrefs.DESK_BACKDROPS[(idx + 1) % PlayPrefs.DESK_BACKDROPS.size])
                    }
                    Word("EXIT", pixel(11.sp, Ink.ink), touch = 8.dp, onClick = onClose)
                }
            }

            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val wide = maxWidth > maxHeight
                when (deskFace) {
                    "grid" -> {
                        // Swiss / Braun Architectural Desk Grid
                        Column(
                            Modifier.widthIn(max = if (wide) 740.dp else 440.dp)
                                .fillMaxWidth()
                                .border(1.dp, Ink.line)
                                .background(Ink.black.copy(alpha = 0.62f)),
                        ) {
                            // Cell 1: Oversized Clock + Date
                            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    BasicText(dateStr, style = pixel(11.sp, Ink.mid), modifier = Modifier.weight(1f))
                                    BasicText(secStr, style = pixel(12.sp, accent))
                                }
                                Spacer(Modifier.height(6.dp))
                                BasicText(clockStr, style = headline(if (wide) 82.sp else 68.sp, Ink.ink))
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))

                            // Cell 2: Sleeve + Track Metadata
                            Row(
                                Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Box(Modifier.size(if (wide) 96.dp else 76.dp).border(1.dp, Ink.line)) {
                                    if (cover != null) Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                                    else NameCover(n.song.album.ifEmpty { n.song.title }, 76.dp)
                                }
                                Column(Modifier.weight(1f)) {
                                    BasicText(n.song.title.uppercase(), style = headline(if (wide) 24.sp else 20.sp, Ink.ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    BasicText(n.song.artist.lowercase(), style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                                    val spec = listOfNotNull(bpm?.let { "${kotlin.math.round(it).toInt()} BPM" }, key).joinToString(" · ")
                                    if (spec.isNotBlank()) {
                                        BasicText(spec, style = pixel(10.sp, accent), modifier = Modifier.padding(top = 6.dp))
                                    }
                                }
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))

                            // Cell 3: Live Audio Spectrum + Scrubber Progress
                            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                DeskVuMeter(n.playing, accent, Modifier.fillMaxWidth().height(22.dp))
                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) {
                                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(accent))
                                }
                                Spacer(Modifier.height(6.dp))
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    BasicText(clock(n.position), style = pixel(10.sp, Ink.mid))
                                    BasicText("-${clock((n.duration - n.position).coerceAtLeast(0L))}", style = pixel(10.sp, Ink.dim))
                                }
                            }

                            if (currentLine != null) {
                                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                                    BasicText(currentLine.uppercase(), style = pixel(13.sp, Ink.ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    currentSub?.let {
                                        BasicText(it, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                                    }
                                }
                            }

                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Pixel(BACK, "back", Ink.mid, cell = 3.dp) { Sound.previous() }
                                Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                                Pixel(NEXT, "next", Ink.mid, cell = 3.dp) { Sound.next() }
                            }
                        }
                    }

                    "lyric" -> {
                        // Cinematic Ambient Lyric Stage
                        Column(
                            Modifier.widthIn(max = 760.dp).fillMaxSize(),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Row(verticalAlignment = Alignment.Bottom) {
                                    BasicText(clockStr, style = headline(32.sp, Ink.ink))
                                    BasicText(secStr, style = pixel(12.sp, accent), modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
                                }
                                Spacer(Modifier.weight(1f))
                                BasicText(dateStr, style = pixel(11.sp, Ink.mid))
                            }

                            Column(
                                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
                                verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                if (currentLine != null) {
                                    BasicText(
                                        currentLine.uppercase(),
                                        style = headline(if (wide) 42.sp else 32.sp, Ink.ink).copy(textAlign = TextAlign.Center),
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    currentSub?.let {
                                        BasicText(
                                            it,
                                            style = pixel(15.sp, Ink.ink.copy(alpha = 0.78f)).copy(textAlign = TextAlign.Center),
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 14.dp),
                                        )
                                    }
                                } else {
                                    BasicText(
                                        n.song.title.uppercase(),
                                        style = headline(if (wide) 46.sp else 34.sp, Ink.ink).copy(textAlign = TextAlign.Center),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    BasicText(
                                        n.song.artist.lowercase(),
                                        style = pixel(14.sp, accent).copy(textAlign = TextAlign.Center),
                                        modifier = Modifier.padding(top = 10.dp),
                                    )
                                }
                            }

                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                DeskVuMeter(n.playing, accent, Modifier.fillMaxWidth().height(18.dp))
                                Spacer(Modifier.height(10.dp))
                                Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) {
                                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(accent))
                                }
                                Spacer(Modifier.height(10.dp))
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        BasicText(n.song.title.uppercase(), style = headline(15.sp, Ink.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        BasicText(n.song.artist.lowercase(), style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Pixel(BACK, "back", Ink.mid, cell = 2.5.dp) { Sound.previous() }
                                        Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 2.5.dp) { Sound.toggle() }
                                        Pixel(NEXT, "next", Ink.mid, cell = 2.5.dp) { Sound.next() }
                                    }
                                }
                            }
                        }
                    }

                    else -> {
                        // DECK: Precision Turntable Platter + Tonearm + Split Clock
                        val discSize = minOf(maxWidth * if (wide) 0.34f else 0.56f, maxHeight * 0.40f, 256.dp).coerceAtLeast(136.dp)
                        if (wide) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(38.dp, Alignment.CenterHorizontally),
                            ) {
                                StandByTurntable(cover, n.song, discSize, angle, n.playing && n.moving, accent)
                                Column(Modifier.weight(1f, fill = false).widthIn(max = 460.dp)) {
                                    BasicText(dateStr, style = pixel(11.sp, Ink.mid))
                                    Spacer(Modifier.height(4.dp))
                                    Row(verticalAlignment = Alignment.Bottom) {
                                        BasicText(clockStr, style = headline(72.sp, Ink.ink))
                                        BasicText(secStr, style = pixel(16.sp, accent), modifier = Modifier.padding(start = 6.dp, bottom = 10.dp))
                                    }
                                    Spacer(Modifier.height(10.dp))
                                    BasicText(n.song.title.uppercase(), style = headline(26.sp, Ink.ink), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    BasicText(n.song.artist.lowercase(), style = pixel(13.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                                    if (bpm != null || !key.isNullOrBlank()) {
                                        BasicText(
                                            listOfNotNull(bpm?.let { "${kotlin.math.round(it).toInt()} BPM" }, key).joinToString(" · "),
                                            style = pixel(11.sp, accent),
                                            modifier = Modifier.padding(top = 6.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    DeskVuMeter(n.playing, accent, Modifier.fillMaxWidth().height(18.dp))
                                    Spacer(Modifier.height(8.dp))
                                    Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) {
                                        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(accent))
                                    }
                                    if (currentLine != null) {
                                        BasicText(
                                            currentLine.uppercase(),
                                            style = pixel(12.sp, Ink.ink.copy(alpha = 0.86f)),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 12.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(16.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Pixel(BACK, "back", Ink.mid, cell = 3.dp) { Sound.previous() }
                                        Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                                        Pixel(NEXT, "next", Ink.mid, cell = 3.dp) { Sound.next() }
                                    }
                                }
                            }
                        } else {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                BasicText(dateStr, style = pixel(10.sp, Ink.mid))
                                Spacer(Modifier.height(2.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    BasicText(clockStr, style = headline(62.sp, Ink.ink))
                                    BasicText(secStr, style = pixel(14.sp, accent), modifier = Modifier.padding(start = 5.dp, bottom = 8.dp))
                                }
                                Spacer(Modifier.height(16.dp))
                                StandByTurntable(cover, n.song, discSize, angle, n.playing && n.moving, accent)
                                Spacer(Modifier.height(18.dp))
                                BasicText(
                                    n.song.title.uppercase(),
                                    style = headline(24.sp, Ink.ink).copy(textAlign = TextAlign.Center),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                BasicText(
                                    n.song.artist.lowercase(),
                                    style = pixel(13.sp, Ink.mid).copy(textAlign = TextAlign.Center),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 3.dp),
                                )
                                if (bpm != null || !key.isNullOrBlank()) {
                                    BasicText(
                                        listOfNotNull(bpm?.let { "${kotlin.math.round(it).toInt()} BPM" }, key).joinToString(" · "),
                                        style = pixel(11.sp, accent),
                                        modifier = Modifier.padding(top = 6.dp),
                                    )
                                }
                                Spacer(Modifier.height(12.dp))
                                DeskVuMeter(n.playing, accent, Modifier.fillMaxWidth(0.86f).height(16.dp))
                                Spacer(Modifier.height(8.dp))
                                Box(Modifier.fillMaxWidth(0.86f).height(2.dp).background(Ink.line)) {
                                    Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(accent))
                                }
                                if (currentLine != null) {
                                    BasicText(
                                        currentLine.uppercase(),
                                        style = pixel(12.sp, Ink.ink.copy(alpha = 0.85f)).copy(textAlign = TextAlign.Center),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 12.dp, start = 16.dp, end = 16.dp),
                                    )
                                }
                                Spacer(Modifier.height(18.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(26.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Pixel(BACK, "back", Ink.mid, cell = 3.dp) { Sound.previous() }
                                    Pixel(if (n.playing) PAUSE else PLAY, if (n.playing) "pause" else "play", Ink.ink, cell = 3.dp) { Sound.toggle() }
                                    Pixel(NEXT, "next", Ink.mid, cell = 3.dp) { Sound.next() }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StandByTurntable(
    cover: Art?,
    song: Song,
    size: Dp,
    angle: Float,
    engaged: Boolean,
    accent: Color,
) {
    val armAngle by animateFloatAsState(
        targetValue = if (engaged) 22f else 4f,
        animationSpec = tween(420, easing = Motion.expo),
        label = "tonearm",
    )
    Box(Modifier.size(size + 26.dp), contentAlignment = Alignment.Center) {
        // Platter base + strobe dot ring
        Canvas(Modifier.fillMaxSize()) {
            val r = size.toPx() / 2f
            val platterR = r + 10.dp.toPx()
            drawCircle(Color(0xFF0A0A0A), radius = platterR, center = center)
            drawCircle(Ink.line, radius = platterR, center = center, style = Stroke(1.dp.toPx()))
            val dots = 40
            for (i in 0 until dots) {
                val theta = (i.toFloat() / dots) * 2f * PI.toFloat()
                val dx = center.x + cos(theta) * (platterR - 4.dp.toPx())
                val dy = center.y + sin(theta) * (platterR - 4.dp.toPx())
                drawCircle(
                    if (engaged && i % 4 == 0) accent.copy(alpha = 0.72f) else Ink.ink.copy(alpha = 0.20f),
                    radius = 1.1.dp.toPx(),
                    center = Offset(dx, dy),
                )
            }
        }

        // Spinning Vinyl Record
        Box(
            Modifier.size(size)
                .graphicsLayer { rotationZ = angle }
                .clip(CircleShape)
                .border(1.5.dp, Ink.line, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            if (cover != null) {
                Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                NameCover(song.album.ifEmpty { song.title }, size)
            }
            // Subtle concentric vinyl groove rings
            Canvas(Modifier.fillMaxSize()) {
                val r = this.size.minDimension / 2f
                drawCircle(Ink.black.copy(alpha = 0.25f), radius = r * 0.88f, style = Stroke(1.dp.toPx()))
                drawCircle(Ink.black.copy(alpha = 0.22f), radius = r * 0.72f, style = Stroke(1.dp.toPx()))
                drawCircle(Ink.ink.copy(alpha = 0.14f), radius = r * 0.56f, style = Stroke(0.8.dp.toPx()))
            }
            // Center label rim & spindle
            Box(
                Modifier.size(size * 0.18f)
                    .clip(CircleShape)
                    .background(Ink.black)
                    .border(1.5.dp, accent.copy(alpha = 0.75f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(5.dp).clip(CircleShape).background(Ink.ink))
            }
        }

        // Brushed-ink Mechanical Tonearm (pivots from top-right gimbal)
        Canvas(Modifier.fillMaxSize()) {
            val pivot = Offset(this.size.width * 0.89f, this.size.height * 0.12f)
            val rad = armAngle * PI.toFloat() / 180f
            val armLen = this.size.minDimension * 0.44f
            // Arm points down-left onto the record groove
            val tip = Offset(
                pivot.x - sin(rad) * armLen,
                pivot.y + cos(rad) * armLen,
            )
            // Counterweight behind pivot
            val tail = Offset(
                pivot.x + sin(rad) * 14.dp.toPx(),
                pivot.y - cos(rad) * 14.dp.toPx(),
            )
            drawLine(Ink.mid, tail, tip, strokeWidth = 2.6.dp.toPx(), cap = StrokeCap.Round)
            // Pivot gimbal
            drawCircle(Color(0xFF141414), radius = 8.dp.toPx(), center = pivot)
            drawCircle(Ink.ink.copy(alpha = 0.65f), radius = 8.dp.toPx(), center = pivot, style = Stroke(1.2.dp.toPx()))
            drawCircle(accent, radius = 2.5.dp.toPx(), center = pivot)
            // Headshell + stylus cartridge
            drawCircle(Ink.ink, radius = 3.5.dp.toPx(), center = tip)
        }
    }
}

@Composable
private fun DeskVuMeter(
    playing: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val bars = 36
    val history = remember { FloatArray(bars) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing) {
        if (!playing) {
            for (i in history.indices) history[i] = history[i] * 0.35f
            tick++
            return@LaunchedEffect
        }
        while (true) {
            val raw = Sound.audioLevel().coerceIn(0f, 1f)
            val shaped = kotlin.math.sqrt(raw).coerceIn(0.05f, 1f)
            for (i in 0 until bars - 1) history[i] = history[i + 1]
            history[bars - 1] = shaped
            tick++
            delay(46)
        }
    }
    Canvas(modifier) {
        val t = tick
        if (t < 0) return@Canvas
        val step = size.width / bars
        val barW = 2.dp.toPx().coerceAtMost((step * 0.52f).coerceAtLeast(1.5f))
        val cy = size.height / 2f
        for (i in 0 until bars) {
            val amp = history[i].coerceIn(0.06f, 1f)
            val h = (amp * size.height * 0.92f).coerceAtLeast(2.dp.toPx())
            val x = i * step + (step - barW) / 2f
            val recency = i / (bars - 1f)
            val col = if (i >= bars - 6 && playing) accent.copy(alpha = 0.95f)
            else Ink.ink.copy(alpha = (0.18f + 0.56f * recency * amp).coerceIn(0.14f, 0.80f))
            drawRect(col, Offset(x, cy - h / 2f), Size(barW, h))
        }
    }
}

private fun flashWordsOf(text: String): List<String> {
    val clean = text.trim()
    if (clean.isEmpty()) return emptyList()
    val bySpace = clean.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (bySpace.size > 1) return bySpace
    // CJK or single unbroken string: group into crisp 2-char rhythmic pulses
    return clean.chunked(2)
}

