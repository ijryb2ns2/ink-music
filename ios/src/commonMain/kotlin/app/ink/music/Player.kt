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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.graphicsLayer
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2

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

/** Where it is now, read between the player's half-second ticks (a playing song's clock runs on). */
private fun Now.positionNow(at: Long, since: Long): Long = if (playing) (position + nowMs() - since).coerceAtMost(if (duration > 0) duration else Long.MAX_VALUE) else position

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
        val accent by animateColorAsState(cover?.accent ?: Ink.ink, tween(Motion.ENTER), label = "accent")
        Box(Modifier.fillMaxSize()) { Backdrop(cover, n) }
        val sing by Lyrics.on.collectAsState()
        val lines = rememberLines(n.song, sing)
        val lyric = rememberLyric(n, lines)
        val fullScreen by PlayerLook.fullScreen.collectAsState()
        val marqueeOn by PlayerLook.marquee.collectAsState()
        val nameSize by PlayerLook.nameSize.collectAsState()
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
        Column(Modifier.fillMaxSize().then(if (fullScreen) Modifier.padding(top = 10.dp) else Modifier.windowInsetsPadding(WindowInsets.statusBars))) {
            Fit(least = 12f / 13) {
                Centred(
                    start = { Word(if (n.count > 1) "${n.index + 1} of ${n.count}" else "queue", pixel(SMALL, SAID), touch = 10.dp) { queueUp = true } },
                    middle = { Box(Modifier.padding(10.dp)) { Sprite(SPEAKER, SAID, 2.dp) } },
                    end = { Pixel(CLOSE, "close", SAID, onClick = onClose) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
            val words = lyric != null
            AnimatedContent(words, Modifier.weight(1f),
                transitionSpec = { fadeIn(tween(Motion.ENTER, easing = Motion.expo)) togetherWith fadeOut(tween(Motion.EXIT, easing = Motion.expo)) },
                label = "lyrics") { withLyrics ->
              BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                val wide = maxWidth >= 680.dp && maxWidth > maxHeight
                if (wide) {
                    val live by rememberUpdatedState(n)
                    if (withLyrics && lyric != null) {
                        val side = minOf(maxHeight - 150.dp, 300.dp).coerceAtLeast(140.dp)
                        Row(Modifier.widthIn(max = 1040.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(0.42f)) {
                                Scrubber(n, accent, scrub, line = 2.dp)
                                Sleeve(n, side, Modifier.clickwheel({ live }, scrub, { dir = -1 }, { dir = 1 }), mixing, mixThrough)
                                Spacer(Modifier.height(16.dp))
                                SongWords(n)
                            }
                            Spacer(Modifier.width(32.dp))
                            LyricsBlock(lyric, Modifier.weight(0.58f).fillMaxHeight().padding(vertical = 12.dp))
                        }
                    } else {
                        val side = minOf(maxHeight - 24.dp, maxWidth * 0.44f, 420.dp).coerceAtLeast(180.dp)
                        Row(Modifier.widthIn(max = 960.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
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
                                label = "push-wide",
                            ) { t ->
                                val liveT by rememberUpdatedState(t)
                                Sleeve(t, side, Modifier.clickwheel({ liveT }, scrub, { dir = -1 }, { dir = 1 }), mixing, mixThrough)
                            }
                            Spacer(Modifier.width(36.dp))
                            Column(Modifier.weight(1f)) {
                                SongWords(n)
                                Spacer(Modifier.height(24.dp))
                                Scrubber(n, accent, scrub)
                            }
                        }
                    }
                } else Column(Modifier.widthIn(max = 560.dp).fillMaxSize()) {
                if (withLyrics && lyric != null) {
                    LyricsBlock(lyric, Modifier.weight(1f).fillMaxWidth().padding(top = 8.dp, bottom = 20.dp))
                    // lyrics up: the line a little heavier over the small cover
                    Scrubber(n, accent, scrub, line = 2.dp)
                    Song(n, dir, scrub, 96.dp, small = true, mixing = mixing, mixThrough = mixThrough, onBack = { dir = -1 }, onNext = { dir = 1 })
                    Spacer(Modifier.height(12.dp))
                } else Box(Modifier.fillMaxSize()) {
                // the cover as big as the width allows, unless the song's words under it would run under the controls:
                // then it gives up just that much. What's left over goes above and below (1 : .4)
                val body = @Composable { room: Dp ->
                    Column {
                        Scrubber(n, accent, scrub)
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
            // the controls on black, so their small words read over any look
            Column(Modifier.fillMaxWidth().background(Ink.black).then(if (fullScreen) Modifier else Modifier.windowInsetsPadding(WindowInsets.navigationBars)).padding(top = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 14.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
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
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween) {
                            Word("up next", pixel(14.sp, SAID), touch = 10.dp) { queueUp = true }
                            // selection is brightness: lit is on; on, for a song with no lines found, it says so
                            val none = sing && lines?.isEmpty() == true
                            Word(if (none) "no lyrics" else "lyrics", pixel(14.sp, if (sing && !none) Ink.ink else OFF), touch = 10.dp) { Lyrics.toggle() }
                            val mixLabel = when (mixMode) { Automix.AUTOMIX -> "automix"; Automix.CROSSFADE -> "xfade"; else -> "mix off" }
                            Word(mixLabel, pixel(14.sp, if (mixMode != Automix.OFF) Ink.ink else OFF), touch = 10.dp) { Automix.cycleMode() }
                            Word("stop", pixel(14.sp, if (n.playing) SAID else OFF), touch = 10.dp) { Sound.stop(); onClose() }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                // the artist's name, big, a way to their page too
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
        AnimatedVisibility(
            queueUp,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .06f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .04f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) { QueuePage { queueUp = false } }
    }
}

/**
 * The times, then the 1 px line filling with the song in the cover's colour, ruled straight onto the cover's top edge.
 * Drag along it, or tap, to scrub: the times light and the line grows to 4 dp while the finger is down, the song jumps
 * there on letting go. The finger's room reaches [REACH] above the times.
 */
@Composable
private fun Scrubber(n: Now, accent: Color, scrub: Scrub, line: Dp = 1.dp) {
    var pos by remember { mutableLongStateOf(n.position) }
    LaunchedEffect(n) {
        val since = nowMs()
        while (true) { pos = n.positionNow(0, since); if (!n.playing) break; delay(250) }
    }
    val point by Automix.point.collectAsState()
    val mixMode by Automix.mode.collectAsState()
    val activePoint = point?.takeIf { it.songId == n.song.id && n.duration > 0 }
    val shown = scrub.at ?: pos
    val frac = if (n.duration > 0) (shown.toFloat() / n.duration).coerceIn(0f, 1f) else 0f
    val times by animateColorAsState(if (scrub.at != null) Ink.ink else SAID, tween(Motion.FADE), label = "times")
    val duration by rememberUpdatedState(n.duration)
    fun where(x: Float, width: Int) = ((x / width).coerceIn(0f, 1f) * duration).toLong().coerceAtMost((duration - 500).coerceAtLeast(0))
    Column(
        Modifier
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
            .padding(top = REACH),
    ) {
        Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            BasicText(clock(shown), style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterStart))
            val middle = if (activePoint != null && activePoint.cutMs - shown in 0L..15_000L) {
                "${mixMode} in ${((activePoint.cutMs - shown) / 1000L + 1L)}s"
            } else quality(n.song)
            BasicText(middle, style = pixel(SMALL, SAID), modifier = Modifier.align(Alignment.Center))
            BasicText(if (n.duration > 0) "-" + clock(n.duration - shown) else "", style = pixel(SMALL, times), modifier = Modifier.align(Alignment.CenterEnd))
        }
        val held = scrub.at != null
        val thick by animateDpAsState(if (held) maxOf(line, 4.dp) else line, tween(if (held) Motion.ENTER else Motion.EXIT, easing = Motion.expo), label = "line")
        Box(Modifier.fillMaxWidth().height(line)) {
            Box(Modifier.align(Alignment.BottomStart).wrapContentHeight(Alignment.Bottom, unbounded = true).fillMaxWidth().height(thick).background(Ink.line)) {
                if (activePoint != null) {
                    val cutFrac = (activePoint.cutMs.toFloat() / n.duration).coerceIn(0.01f, 0.99f)
                    Row(Modifier.fillMaxWidth().height(thick)) {
                        Spacer(Modifier.weight(cutFrac))
                        Box(Modifier.width(2.dp).height(thick).background(accent.copy(alpha = 0.85f)))
                        Box(Modifier.weight((1f - cutFrac).coerceAtLeast(0.001f)).height(thick).background(accent.copy(alpha = 0.30f)))
                    }
                }
                Box(Modifier.fillMaxWidth(frac).height(thick).background(accent))
            }
        }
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
        } else Column {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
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
                    FadeText(t.song.album.lowercase(), pixel(SMALL, SAID), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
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
            if (t.song.kind == "station" && t.song.cover == null) StationCover(t.song, Modifier.fillMaxSize(), moving = t.playing)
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
    var canvasShown by remember(n.song.id) { mutableStateOf(false) }
    val dimStatic by animateFloatAsState(if (canvasShown) 0.42f else 1f, tween(600), label = "canvas-dim")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current.density
        val shown = maxOf(maxWidth, maxHeight).value * density
        val drawn by produceState<Pair<androidx.compose.ui.graphics.ImageBitmap, Look>?>(null, cover, look, shown) {
            if (cover == null || look == Look.PLAIN) { value = null; return@produceState }
            Here.off { Looks.draw(cover.image, look, cover.accent, shown, density) }?.let { value = it to look }
        }
        drawn?.let { (img, shape) ->
            val fade = remember(img) { Animatable(0f) }
            LaunchedEffect(img) { fade.animateTo(shape.alpha, tween(600)) }
            Image(img, null, Modifier.fillMaxSize().graphicsLayer { alpha = fade.value * dimStatic }, contentScale = ContentScale.Crop,
                filterQuality = if (shape.crisp) FilterQuality.None else FilterQuality.Low)
        }
        if (look != Look.PLAIN && n.song.kind != "station") {
            CanvasBehind(
                title = n.song.title,
                artist = n.song.artist,
                album = n.song.album,
                playing = n.playing,
                strength = if (look == Look.AS_IS) 0.55f else look.alpha.coerceAtLeast(0.42f),
                modifier = Modifier.fillMaxSize(),
                onShown = { canvasShown = true },
            )
            if (canvasShown) Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        0f to Ink.black.copy(alpha = 0.28f),
                        0.45f to Ink.black.copy(alpha = 0.16f),
                        1f to Ink.black.copy(alpha = 0.68f),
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

/** A pixel control: dimmer while pressed (as a word is), felt, room round it to touch. */
@Composable
fun Pixel(rows: List<String>, name: String, colour: Color, modifier: Modifier = Modifier, cell: Dp = 2.dp, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val c by animateColorAsState(if (pressed) Ink.mid else colour, tween(Motion.FADE), label = name)
    Box(modifier.clickable(src, indication = null, onClick = felt(then = onClick)).padding(horizontal = cell * 4, vertical = cell * 6)) { Sprite(rows, c, cell) }
}

/** At the foot (the phone's mini player): the line in the cover's colour, the cover, the song, pause; a tap opens the player. */
@Composable
fun MiniPlayer(n: Now, onOpen: () -> Unit) {
    val cover = rememberCover(n.song.cover, 400)
    val mixing by Automix.mixing.collectAsState()
    var pos by remember { mutableLongStateOf(n.position) }
    LaunchedEffect(n) { val since = nowMs(); while (true) { pos = n.positionNow(0, since); if (!n.playing) break; delay(500) } }
    val frac = if (n.duration > 0) (pos.toFloat() / n.duration).coerceIn(0f, 1f) else 0f
    Column(Modifier.fillMaxWidth()) {
    // what scrolls under it softens just above it
    LocalFrost.current?.let { Box(Modifier.fillMaxWidth().height(BAND).softEdge(it, towardBottom = true)) }
    Column(Modifier.fillMaxWidth().background(Ink.black).windowInsetsPadding(WindowInsets.navigationBars).padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line)) { Box(Modifier.fillMaxWidth(frac).height(1.dp).background(cover?.accent ?: Ink.ink)) }
        Row(Modifier.widthIn(max = 840.dp).fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onOpen)),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(72.dp)) {
                if (cover != null) Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                else NameCover(n.song.album.ifEmpty { n.song.title }, 72.dp)
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                BasicText(n.song.title.uppercase(), style = headline(20.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                val sub = mixing?.takeIf { it.intoId == n.song.id }?.let { "${it.mode} from ${it.fromTitle.lowercase()}" } ?: n.song.artist.lowercase()
                BasicText(sub, style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Word(if (n.playing) "pause" else "play", pixel(14.sp), Modifier.padding(start = 14.dp), touch = 12.dp) { Sound.toggle() }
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
        while (true) { value = n.positionNow(0, since); if (!n.playing) break; delay(100) }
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
