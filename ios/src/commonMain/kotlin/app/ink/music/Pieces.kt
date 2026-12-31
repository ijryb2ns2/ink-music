package app.ink.music

// From ink (the launcher): the marquee, the word you press, the coverless sleeve. Kept as ink has
// them, so the two read as one family.

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlin.math.pow
import kotlin.math.roundToInt

fun clock(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000).toInt()
    fun two(v: Int) = v.toString().padStart(2, '0')
    return if (s >= 3600) "${s / 3600}:${two(s / 60 % 60)}:${two(s % 60)}" else "${s / 60}:${two(s % 60)}"
}

/** The giant artist running off both edges; still while paused. A new artist drops and rises. */
@Composable
fun Marquee(artist: String, playing: Boolean, modifier: Modifier, size: androidx.compose.ui.unit.TextUnit = 150.sp) {
    AnimatedContent(
        targetState = artist.uppercase(),
        transitionSpec = {
            // no size animation: the lane is the same size whatever the name (resizing re-laid
            // the 230 px name out every frame of the change on the onn)
            (slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it } togetherWith
                slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it }) using null
        },
        modifier = modifier,
        label = "marquee",
    ) { shown -> Drift(shown, headline(size), playing, Modifier.fillMaxWidth().padding(bottom = 4.dp)) }
}

/**
 * Text wider than the screen, sliding left in a seamless loop (the name, a gap, the name again).
 * Pausing eases it to a stop where it is and playing eases it back up from there: it never
 * jumps to the start or waits at it. Still, it asks for no frames.
 */
@Composable
private fun Drift(text: String, style: TextStyle, moving: Boolean, modifier: Modifier) {
    // as the desktop's (eww/scripts/marquee.py): the name and a gap (0.7 of the type's size, so
    // the repeats read apart) as one tile, repeated across, sliding a tile a loop at a screen
    // width every 22 seconds, endlessly, whether the name fits or not
    val measurer = rememberTextMeasurer()
    // measured once a name (the TV's warm-up measured it already: laying out 230 px type in the
    // frame the name changed was a 57 ms frame on the onn)
    val density = LocalDensity.current
    val key = Drawn.key(text, style, density)
    val laid = remember(key) { Drawn.laid(key) ?: measurer.measure(text, style, maxLines = 1, softWrap = false) }
    val gap = with(LocalDensity.current) { style.fontSize.toPx() * .7f }
    val tile = laid.size.width + gap
    var offset by remember { mutableFloatStateOf(0f) }
    val width = remember { FloatArray(1) }             // the page's width, px, for the speed
    val speed = remember { Animatable(if (moving) 1f else 0f) }

    LaunchedEffect(moving, tile) {
        coroutineScope {
            launch { speed.animateTo(if (moving) 1f else 0f, tween(Motion.ENTER, easing = Motion.expo)) }
            var last = -1L
            while (moving || speed.value > 0f) {
                withFrameNanos { now ->
                    if (last >= 0 && tile > 0f) offset = (offset + (now - last) / 1e9f * width[0] / 22f * speed.value) % tile
                    last = now
                }
            }
        }
    }

    // the name drawn once into a bitmap: type this big is past the glyph cache, so drawn as text
    // every frame each letter was a path again (20 ms a frame on the onn, over a 60 Hz frame);
    // a bitmap slides for nothing, and at fractions of a pixel (filtered), so it never steps
    // Drawn off the main thread (a 230 px name took frames to draw on the onn, a hitch every time
    // the marquee changed), and the last few kept, so a name come back to costs nothing
    val dir = LocalLayoutDirection.current
    // the bitmap with the name and size it was drawn for: only that one is drawn at this tile. A
    // bitmap kept from before a change (the phone turned: 150 sp upright, 84 sp sideways) drawn at
    // the new tile's spacing overlapped itself
    val big = Drawn.tooBig(laid)
    val drawn by produceState(Drawn.get(key)?.let { key to it }, key) {
        if (value?.first == key || big) return@produceState
        value = key to (Drawn.get(key) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val w = kotlin.math.ceil(laid.size.width.toFloat()).toInt().coerceAtLeast(1)
            val h = laid.size.height.coerceAtLeast(1)
            ImageBitmap(w, h).also { b ->
                CanvasDrawScope().draw(density, dir, androidx.compose.ui.graphics.Canvas(b), Size(w.toFloat(), h.toFloat())) { drawText(laid) }
            }
        }.also { Drawn.put(key, it) })
    }
    // clipped to its page: the copies waiting off the edge mustn't draw over the apps tab. The
    // tiles are drawn once; each frame only moves the layer they're on
    Box(
        modifier.clipToBounds().height(with(density) { laid.size.height.toDp() })
            .onSizeChanged { width[0] = it.width.toFloat() },
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer { translationX = -offset }) {
            val b = drawn?.takeIf { it.first == key }?.second
            if (text.isEmpty() || tile <= 0f) return@Canvas
            if (big) {   // too big a bitmap to draw: as text, slower but there
                var x = 0f
                while (x < size.width + tile) { drawText(laid, topLeft = Offset(x, 0f)); x += tile }
                return@Canvas
            }
            if (b == null) return@Canvas
            var x = 0f
            while (x < size.width + tile) {
                drawImage(b, topLeft = Offset(x, 0f))
                x += tile
            }
        }
    }
}

/** The marquee's names as drawn, the last few (a TV's reel comes back round to them). */
private object Drawn {
    /** A name as drawn: its words, size and colour, and the screen's density and font scale. */
    fun key(text: String, style: TextStyle, d: androidx.compose.ui.unit.Density) =
        "$text|${style.fontSize}|${style.color}|${d.density}|${d.fontScale}"

    private val kept = Lru<String, ImageBitmap>(24 * 1024 * 1024) { it.width * it.height * 4 }
    fun get(key: String): ImageBitmap? = kept.get(key)
    /** A long list of artists at 150 sp passes what Android will draw as one bitmap (100 MB) and throws. */
    fun tooBig(l: androidx.compose.ui.text.TextLayoutResult) = l.size.width.toLong() * l.size.height * 4 > 48L * 1024 * 1024
    fun put(key: String, b: ImageBitmap) { kept.put(key, b) }

    // and how each was laid out, so the name it changes to isn't measured in that frame
    private val layouts = Lru<String, androidx.compose.ui.text.TextLayoutResult>(8) { 1 }
    fun laid(key: String): androidx.compose.ui.text.TextLayoutResult? = layouts.get(key)
    fun keepLaid(key: String, l: androidx.compose.ui.text.TextLayoutResult) { layouts.put(key, l) }
}

/**
 * A word you can press: brightness is the feedback (ink, 55% while held). `touch`: its press reaches that far past it (half across).
 */
@Composable
fun Word(text: String, style: androidx.compose.ui.text.TextStyle, modifier: Modifier = Modifier, touch: Dp = 0.dp, onClick: () -> Unit) {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    val c by animateColorAsState(if (pressed) Ink.mid else style.color, tween(Motion.FADE), label = "word")
    BasicText(
        text, style = style.copy(color = c), maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.clickable(src, indication = null, onClick = felt(then = onClick)).padding(vertical = touch, horizontal = touch / 2),
    )
}

/**
 * A record with no cover anywhere: ink draws its own sleeve, the album's name (or the song's)
 * in Archivo at the bottom of the plate, as the recap shows a coverless album by its name.
 */
@Composable
fun NameCover(name: String, side: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(side).background(Ink.plate).padding(side / 11), contentAlignment = Alignment.BottomStart) {
        BasicText(
            name.uppercase(), style = headline((side.value / 7f).sp, Ink.mid),
            maxLines = 4, overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The feather: where content runs behind something (a list under the mini player, under the tab
 * row), it fades out over `topSize` / `bottomSize` instead of ending on a cut. Its own opacity
 * masked (ink tv's list over the marquee), never a colour painted over it. `top` / `bottom` say
 * how much of each edge's fade is on (0 to 1): only where something is behind, so a list at its
 * top doesn't fade its first row.
 */
fun Modifier.feather(
    top: () -> Float, bottom: () -> Float,
    // a short fade (2026-10-25: subtler than ink tv's): it softens the edge, not a band
    topSize: Dp = 20.dp, bottomSize: Dp = 32.dp,
): Modifier = this
    .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val h = size.height
        if (h <= 0f) return@drawWithContent
        val t = (topSize.toPx() * top()).coerceIn(0f, h / 2) / h
        val b = (bottomSize.toPx() * bottom()).coerceIn(0f, h / 2) / h
        if (t <= 0f && b <= 0f) return@drawWithContent
        val stops = buildList {
            add(0f to if (t > 0f) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color.Black)
            if (t > 0f) add(t to androidx.compose.ui.graphics.Color.Black)
            if (b > 0f) add(1f - b to androidx.compose.ui.graphics.Color.Black)
            add(1f to if (b > 0f) androidx.compose.ui.graphics.Color.Transparent else androidx.compose.ui.graphics.Color.Black)
        }.toTypedArray()
        drawRect(androidx.compose.ui.graphics.Brush.verticalGradient(*stops), blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
    }

/** A scrolling list's feather: each edge on while there's more of the list that way, easing on and off. */
@Composable
fun Modifier.feather(state: androidx.compose.foundation.gestures.ScrollableState, topSize: Dp = 20.dp, bottomSize: Dp = 32.dp): Modifier {
    val top by androidx.compose.animation.core.animateFloatAsState(if (state.canScrollBackward) 1f else 0f, tween(Motion.FADE), label = "top")
    val bottom by androidx.compose.animation.core.animateFloatAsState(if (state.canScrollForward) 1f else 0f, tween(Motion.FADE), label = "bottom")
    return feather({ top }, { bottom }, topSize, bottomSize)
}

/**
 * Restrained top ambient cover glow matching ListenPlace / Places: fades smoothly with [scrollFraction]
 * (0 = top, 1 = scrolled past hero) so editorial pages breathe without feeling busy.
 */
@Composable
fun AmbientHeaderGlow(
    accent: Color?,
    scrollFraction: Float = 0f,
    height: Dp = 320.dp,
) {
    val targetAlpha = if (accent == null) 0f else (0.16f * (1f - scrollFraction.coerceIn(0f, 1f)))
    val shownColor by animateColorAsState(
        (accent ?: Ink.ink).copy(alpha = targetAlpha),
        tween(380),
        label = "pageAmbientGlow",
    )
    if (shownColor.alpha > 0.004f) {
        Box(
            Modifier.fillMaxWidth().height(height).background(
                Brush.verticalGradient(listOf(shownColor, Color.Transparent)),
            ),
        )
    }
}

/**
 * Low-contrast Ink.plate pulsing placeholder block (no harsh white shimmer, obeys Moves.less).
 */
@Composable
fun SkeletonBlock(modifier: Modifier) {
    val alpha = if (Moves.less.value) {
        0.78f
    } else {
        val transition = rememberInfiniteTransition(label = "skeletonPulse")
        val anim by transition.animateFloat(
            initialValue = 0.50f,
            targetValue = 0.96f,
            animationSpec = infiniteRepeatable(
                animation = tween(950, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "skeletonAlpha",
        )
        anim
    }
    Box(modifier.graphicsLayer { this.alpha = alpha }.background(Ink.plate))
}

/** Clean editorial tracklist skeleton rows matching SongRow proportions. */
@Composable
fun TracklistSkeleton(rows: Int = 6, withLeadingNumber: Boolean = false) {
    Column(Modifier.fillMaxWidth()) {
        repeat(rows) { i ->
            Row(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (withLeadingNumber) {
                    SkeletonBlock(Modifier.size(width = 18.dp, height = 12.dp))
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    val titleFrac = when (i % 3) { 0 -> 0.72f; 1 -> 0.56f; else -> 0.64f }
                    SkeletonBlock(Modifier.fillMaxWidth(titleFrac).height(16.dp))
                    Spacer(Modifier.height(6.dp))
                    SkeletonBlock(Modifier.fillMaxWidth(0.36f).height(10.dp))
                }
                Spacer(Modifier.width(14.dp))
                SkeletonBlock(Modifier.size(width = 32.dp, height = 11.dp))
            }
        }
    }
}

/**
 * Live 3-band Tone / EQ & Space Reverb console wired straight to SwiftAudioCrossover's DSP tap.
 * Supports one-tap presets (`FLAT`, `WARM`, `BASS`, `VOCAL`, `LATE NIGHT`) and continuous pixel sliders.
 */
@Composable
fun ToneConsole(
    accent: Color = Ink.ink,
    compact: Boolean = false,
) {
    val preset by TonePrefs.preset.collectAsState()
    val bass by TonePrefs.bassDb.collectAsState()
    val mid by TonePrefs.midDb.collectAsState()
    val treble by TonePrefs.trebleDb.collectAsState()
    val space by TonePrefs.spaceWet.collectAsState()

    Column(Modifier.fillMaxWidth()) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            TonePrefs.PRESETS.forEach { p ->
                val active = preset == p.id
                Word(
                    p.label.uppercase(),
                    pixel(12.sp, if (active) Ink.ink else Ink.dim),
                    touch = 6.dp,
                ) { TonePrefs.selectPreset(p.id) }
            }
            if (preset == "custom") {
                BasicText("CUSTOM", style = pixel(12.sp, accent), modifier = Modifier.padding(vertical = 6.dp))
            }
        }
        Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
        ToneSliderRow(
            label = "bass",
            valueText = fmtDb(bass),
            fraction = ((bass + 9f) / 18f).coerceIn(0f, 1f),
            centerZero = true,
            accent = accent,
            onFraction = { f -> TonePrefs.setBands(bassDb = snapHalf((f * 18f) - 9f)) },
        )
        ToneSliderRow(
            label = "vocal",
            valueText = fmtDb(mid),
            fraction = ((mid + 9f) / 18f).coerceIn(0f, 1f),
            centerZero = true,
            accent = accent,
            onFraction = { f -> TonePrefs.setBands(midDb = snapHalf((f * 18f) - 9f)) },
        )
        ToneSliderRow(
            label = "air",
            valueText = fmtDb(treble),
            fraction = ((treble + 9f) / 18f).coerceIn(0f, 1f),
            centerZero = true,
            accent = accent,
            onFraction = { f -> TonePrefs.setBands(trebleDb = snapHalf((f * 18f) - 9f)) },
        )
        ToneSliderRow(
            label = "space",
            valueText = "${kotlin.math.round(space / 0.40f * 100f).toInt()}%",
            fraction = (space / 0.40f).coerceIn(0f, 1f),
            centerZero = false,
            accent = accent,
            onFraction = { f -> TonePrefs.setBands(spaceWet = (f * 0.40f).coerceIn(0f, 0.40f)) },
        )
    }
}

private fun snapHalf(v: Float): Float = (kotlin.math.round(v * 2f) / 2f).coerceIn(-9f, 9f)

private fun fmtDb(v: Float): String {
    val tenths = kotlin.math.round(v * 10f).toInt()
    val sign = if (tenths > 0) "+" else if (tenths < 0) "-" else ""
    val absT = kotlin.math.abs(tenths)
    return "$sign${absT / 10}.${absT % 10} db"
}

@Composable
private fun ToneSliderRow(
    label: String,
    valueText: String,
    fraction: Float,
    centerZero: Boolean,
    accent: Color,
    onFraction: (Float) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    var trackWidth by remember { mutableFloatStateOf(1f) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, style = pixel(11.sp, Ink.mid), modifier = Modifier.width(52.dp))
        Canvas(
            Modifier.weight(1f).height(24.dp)
                .onSizeChanged { trackWidth = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(centerZero) {
                    detectTapGestures { pos ->
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onFraction((pos.x / trackWidth).coerceIn(0f, 1f))
                    }
                }
                .pointerInput(centerZero) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        onFraction((change.position.x / trackWidth).coerceIn(0f, 1f))
                    }
                },
        ) {
            val y = size.height / 2f
            val lineH = 2.dp.toPx()
            drawRect(Ink.line, Offset(0f, y - lineH / 2f), Size(size.width, lineH))
            if (centerZero) {
                val midX = size.width / 2f
                val curX = size.width * fraction.coerceIn(0f, 1f)
                drawRect(Ink.dim, Offset(midX - 0.75.dp.toPx(), y - 4.dp.toPx()), Size(1.5.dp.toPx(), 8.dp.toPx()))
                val startX = minOf(midX, curX)
                val spanW = kotlin.math.abs(curX - midX)
                if (spanW > 1f) {
                    drawRect(accent, Offset(startX, y - lineH / 2f), Size(spanW, lineH))
                }
                drawRect(Ink.ink, Offset(curX - 2.dp.toPx(), y - 5.dp.toPx()), Size(4.dp.toPx(), 10.dp.toPx()))
            } else {
                val curX = size.width * fraction.coerceIn(0f, 1f)
                if (curX > 1f) {
                    drawRect(accent, Offset(0f, y - lineH / 2f), Size(curX, lineH))
                }
                drawRect(Ink.ink, Offset(curX - 2.dp.toPx(), y - 5.dp.toPx()), Size(4.dp.toPx(), 10.dp.toPx()))
            }
        }
        BasicText(
            valueText,
            style = pixel(11.sp, Ink.mid),
            modifier = Modifier.padding(start = 10.dp).width(58.dp),
            maxLines = 1,
        )
    }
}

/**
 * Real-time 1.5dp pixel audio envelope meter sampled directly from SwiftAudioCrossover's audio tap.
 */
@Composable
fun LiveWaveform(
    playing: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val enabled by PlayPrefs.liveWaveform.collectAsState()
    if (!enabled) return
    val bars = 40
    val history = remember { FloatArray(bars) }
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(playing, enabled) {
        if (!playing) {
            for (i in history.indices) history[i] = history[i] * 0.4f
            tick++
            return@LaunchedEffect
        }
        while (true) {
            val raw = Sound.audioLevel().coerceIn(0f, 1f)
            val shaped = kotlin.math.sqrt(raw).coerceIn(0.03f, 1f)
            for (i in 0 until bars - 1) history[i] = history[i + 1]
            history[bars - 1] = shaped
            tick++
            delay(44)
        }
    }
    Canvas(modifier.height(16.dp)) {
        val t = tick // subscribe to tick
        if (t < 0) return@Canvas
        val step = size.width / bars
        val barW = 1.5.dp.toPx().coerceAtMost((step * 0.55f).coerceAtLeast(1f))
        val cy = size.height / 2f
        for (i in 0 until bars) {
            val amp = history[i].coerceIn(0.04f, 1f)
            val h = (amp * size.height * 0.92f).coerceAtLeast(2.dp.toPx())
            val x = i * step + (step - barW) / 2f
            val recency = i / (bars - 1f)
            val col = if (i >= bars - 6 && playing) accent.copy(alpha = 0.92f)
            else Ink.ink.copy(alpha = (0.18f + 0.48f * recency * amp).coerceIn(0.14f, 0.72f))
            drawRect(col, Offset(x, cy - h / 2f), Size(barW, h))
        }
    }
}

/**
 * Interactive DJ Playground: Vibe presets (Slowed+Reverb / Nightcore / Tape), XY Filter + Echo/Reverb touchpad,
 * Hold-to-Stutter beat pads, independent Key Shift (-6..+6 st), and A-B Practice Loop.
 */
@Composable
fun LiveFxConsole(
    positionMs: Long,
    accent: Color = Ink.ink,
    compact: Boolean = false,
) {
    val vibe by LiveFx.vibe.collectAsState()
    val filterNorm by LiveFx.filterNorm.collectAsState()
    val washWet by LiveFx.washWet.collectAsState()
    val fxHold by LiveFx.fxHold.collectAsState()
    val keyShift by LiveFx.keyShift.collectAsState()
    val stutterSubdiv by LiveFx.stutterSubdiv.collectAsState()
    val abStart by LiveFx.abStartMs.collectAsState()
    val abEnd by LiveFx.abEndMs.collectAsState()
    val haptic = LocalHapticFeedback.current

    Column(Modifier.fillMaxWidth()) {
        // 1. Vibe presets + Reset
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            LiveFx.VIBES.forEach { v ->
                val active = vibe == v.id
                Word(
                    v.label.uppercase(),
                    pixel(12.sp, if (active) Ink.ink else Ink.dim),
                    touch = 5.dp,
                ) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    LiveFx.selectVibe(v.id)
                }
            }
            if (LiveFx.isActive()) {
                Word("RESET", pixel(11.sp, accent), touch = 5.dp) {
                    LiveFx.resetAll()
                }
            }
        }
        Spacer(Modifier.height(if (compact) 8.dp else 10.dp))

        // 2. XY Filter & Echo/Reverb Touchpad + Hold Latch
        Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val filterText = when {
                filterNorm < -0.04f -> {
                    val hz = (18_000.0 * (260.0 / 18_000.0).pow((-filterNorm).toDouble())).roundToInt()
                    if (hz >= 1000) "LPF ${hz / 1000}.${(hz % 1000) / 100}K" else "LPF $hz"
                }
                filterNorm > 0.04f -> {
                    val hz = (20.0 * (3_200.0 / 20.0).pow(filterNorm.toDouble())).roundToInt()
                    if (hz >= 1000) "HPF ${hz / 1000}.${(hz % 1000) / 100}K" else "HPF $hz"
                }
                else -> "FILTER FLAT"
            }
            val washPct = (washWet * 100f).roundToInt()
            BasicText("$filterText · WASH $washPct%", style = pixel(11.sp, Ink.mid), modifier = Modifier.weight(1f))
            Word(
                if (fxHold) "HOLD: ON" else "HOLD: OFF",
                pixel(11.sp, if (fxHold) Ink.ink else Ink.dim),
                touch = 4.dp,
            ) { LiveFx.setHold(!fxHold) }
        }
        var padW by remember { mutableFloatStateOf(1f) }
        var padH by remember { mutableFloatStateOf(1f) }
        Box(
            Modifier.fillMaxWidth().height(if (compact) 88.dp else 124.dp)
                .border(1.dp, Ink.line)
                .background(Ink.plate.copy(alpha = 0.45f))
                .onSizeChanged { padW = it.width.toFloat().coerceAtLeast(1f); padH = it.height.toFloat().coerceAtLeast(1f) }
                .pointerInput(fxHold) {
                    detectTapGestures(
                        onPress = { pos ->
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            val fx = ((pos.x / padW) * 2f - 1f).coerceIn(-1f, 1f)
                            val fy = (1f - (pos.y / padH)).coerceIn(0f, 1f)
                            LiveFx.setXy(if (kotlin.math.abs(fx) < 0.07f) 0f else fx, if (fy < 0.06f) 0f else fy)
                            val released = tryAwaitRelease()
                            if (released && !LiveFx.fxHold.value) {
                                LiveFx.setXy(0f, 0f)
                            }
                        },
                    )
                }
                .pointerInput(fxHold) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            val fx = ((pos.x / padW) * 2f - 1f).coerceIn(-1f, 1f)
                            val fy = (1f - (pos.y / padH)).coerceIn(0f, 1f)
                            LiveFx.setXy(if (kotlin.math.abs(fx) < 0.07f) 0f else fx, if (fy < 0.06f) 0f else fy)
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val fx = ((change.position.x / padW) * 2f - 1f).coerceIn(-1f, 1f)
                            val fy = (1f - (change.position.y / padH)).coerceIn(0f, 1f)
                            LiveFx.setXy(if (kotlin.math.abs(fx) < 0.07f) 0f else fx, if (fy < 0.06f) 0f else fy)
                        },
                        onDragEnd = {
                            if (!LiveFx.fxHold.value) LiveFx.setXy(0f, 0f)
                        },
                        onDragCancel = {
                            if (!LiveFx.fxHold.value) LiveFx.setXy(0f, 0f)
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val midX = size.width / 2f
                val midY = size.height / 2f
                drawLine(Ink.line, Offset(midX, 0f), Offset(midX, size.height), strokeWidth = 1.dp.toPx())
                drawLine(Ink.line, Offset(0f, midY), Offset(size.width, midY), strokeWidth = 1.dp.toPx())
                val px = ((filterNorm + 1f) / 2f).coerceIn(0f, 1f) * size.width
                val py = (1f - washWet.coerceIn(0f, 1f)) * size.height
                drawLine(accent.copy(alpha = 0.45f), Offset(px, 0f), Offset(px, size.height), strokeWidth = 1.dp.toPx())
                drawLine(accent.copy(alpha = 0.45f), Offset(0f, py), Offset(size.width, py), strokeWidth = 1.dp.toPx())
                val dot = 8.dp.toPx()
                drawRect(Ink.ink, Offset(px - dot / 2f, py - dot / 2f), Size(dot, dot))
            }
            BasicText("LPF", style = pixel(9.sp, Ink.dim), modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
            BasicText("WASH", style = pixel(9.sp, Ink.dim), modifier = Modifier.align(Alignment.TopCenter).padding(top = 4.dp))
            BasicText("HPF", style = pixel(9.sp, Ink.dim), modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
        }
        Spacer(Modifier.height(if (compact) 8.dp else 10.dp))

        // 3. Hold-to-Stutter DJ Pads
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(2 to "1/2 BEAT", 4 to "1/4 BEAT", 8 to "1/8 STUTTER").forEach { (subdiv, label) ->
                val active = stutterSubdiv == subdiv
                Box(
                    Modifier.weight(1f)
                        .border(1.dp, if (active) accent else Ink.line)
                        .background(if (active) accent.copy(alpha = 0.22f) else Color.Transparent)
                        .pointerInput(subdiv) {
                            detectTapGestures(
                                onPress = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    LiveFx.setStutter(subdiv)
                                    tryAwaitRelease()
                                    LiveFx.setStutter(0)
                                },
                            )
                        }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(label, style = pixel(11.sp, if (active) Ink.ink else Ink.mid), maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(if (compact) 8.dp else 10.dp))

        // 4. Independent Key Shift + A-B Practice Loop
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val st = kotlin.math.round(keyShift * 2f) / 2f
            val keyStr = when {
                st > 0.05f -> "+${st.toInt()}"
                st < -0.05f -> "${st.toInt()}"
                else -> "0"
            }
            BasicText("KEY $keyStr ST", style = pixel(11.sp, if (kotlin.math.abs(st) > 0.05f) Ink.ink else Ink.mid))
            Spacer(Modifier.width(10.dp))
            Word("-", pixel(14.sp, Ink.mid), touch = 6.dp) { LiveFx.setKeyShift((keyShift - 1f).roundToInt().toFloat()) }
            Spacer(Modifier.width(4.dp))
            Word("0", pixel(11.sp, Ink.dim), touch = 6.dp) { LiveFx.setKeyShift(0f) }
            Spacer(Modifier.width(4.dp))
            Word("+", pixel(14.sp, Ink.mid), touch = 6.dp) { LiveFx.setKeyShift((keyShift + 1f).roundToInt().toFloat()) }
            Spacer(Modifier.weight(1f))
            val a = abStart
            val b = abEnd
            val abLabel = when {
                a == null -> "LOOP: SET A"
                b == null -> "A ${clock(a)} · SET B"
                else -> "${clock(a)}-${clock(b)} · CLR"
            }
            Word(
                abLabel,
                pixel(11.sp, if (abStart != null) Ink.ink else Ink.mid),
                touch = 6.dp,
            ) {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                LiveFx.tapAb(positionMs)
            }
        }
    }
}

/**
 * Thermal-paper Ink Records Listening Receipt generated from local `Heard` history + `Automix.signatures`.
 */
@Composable
fun ListeningReceiptSheet(onClose: () -> Unit) {
    val heardTick by Heard.changed.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val receipt by produceState<ReceiptData?>(null, heardTick, sigs, tubeLib) {
        value = Here.off { buildReceiptData(sigs, tubeLib?.liked.orEmpty()) }
    }
    Box(
        Modifier.fillMaxSize()
            .background(Ink.black.copy(alpha = 0.82f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onClose() }
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 380.dp).fillMaxWidth(0.90f)
                .heightIn(max = 620.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Serrated top thermal-paper edge
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val tooth = 8.dp.toPx()
                val n = (size.width / tooth).toInt().coerceAtLeast(12)
                val step = size.width / n
                val path = Path().apply {
                    moveTo(0f, size.height)
                    for (i in 0 until n) {
                        lineTo(i * step + step / 2f, 0f)
                        lineTo((i + 1) * step, size.height)
                    }
                    close()
                }
                drawPath(path, Ink.ink)
            }
            Column(
                Modifier.fillMaxWidth()
                    .background(Ink.ink)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                BasicText("INK RECORDS · RECEIPT", style = headline(22.sp, Ink.black))
                BasicText(
                    "ISSUE ${Moment.issue()}   ${Listening.day().uppercase()}",
                    style = pixel(11.sp, Ink.black.copy(alpha = 0.65f)),
                    modifier = Modifier.padding(top = 2.dp),
                )
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.black.copy(alpha = 0.25f)))
                Spacer(Modifier.height(10.dp))
                val r = receipt
                if (r == null) {
                    BasicText("PRINTING RECEIPT...", style = pixel(12.sp, Ink.black.copy(alpha = 0.7f)))
                } else if (r.totalPlays == 0) {
                    BasicText("NO TRACKS HEARD YET — PLAY A RECORD TO PRINT YOUR RECEIPT", style = pixel(12.sp, Ink.black.copy(alpha = 0.7f)))
                } else {
                    ReceiptStatRow("TOTAL PLAYS", "${r.totalPlays} TRACKS")
                    ReceiptStatRow("LISTENING TIME", "${r.totalMinutes} MIN")
                    r.avgBpm?.let { ReceiptStatRow("AVG TEMPO", "$it BPM") }
                    r.topKey?.let { ReceiptStatRow("FAV KEY", it) }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.black.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(10.dp))
                    BasicText("TOP ROTATION", style = pixel(11.sp, Ink.black.copy(alpha = 0.65f)))
                    Spacer(Modifier.height(6.dp))
                    r.topSongs.forEachIndexed { idx, entry ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                    Sound.play(r.topSongs.map { it.song }, idx)
                                    onClose()
                                })
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText("${idx + 1}".padStart(2, '0'), style = pixel(11.sp, Ink.black.copy(alpha = 0.65f)), modifier = Modifier.width(24.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(entry.song.title.uppercase(), style = headline(14.sp, Ink.black), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                BasicText(entry.song.artist.lowercase(), style = pixel(10.sp, Ink.black.copy(alpha = 0.65f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            BasicText("${entry.plays}X", style = pixel(12.sp, Ink.black), modifier = Modifier.padding(start = 10.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.black.copy(alpha = 0.25f)))
                    Spacer(Modifier.height(10.dp))
                    BasicText(r.archetype, style = headline(15.sp, Ink.black))
                    BasicText(r.note, style = pixel(11.sp, Ink.black.copy(alpha = 0.68f)), modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.background(Ink.black)
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                    Sound.play(r.topSongs.map { it.song }, 0)
                                    onClose()
                                })
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            BasicText("PLAY TOP ${r.topSongs.size}", style = pixel(12.sp, Ink.ink))
                        }
                        Spacer(Modifier.weight(1f))
                        Word("CLOSE", pixel(12.sp, Ink.black), touch = 6.dp, onClick = onClose)
                    }
                }
                if (r != null && r.totalPlays == 0) {
                    Spacer(Modifier.height(12.dp))
                    Word("CLOSE", pixel(12.sp, Ink.black), touch = 6.dp, onClick = onClose)
                }
            }
            // Serrated bottom thermal-paper edge
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val tooth = 8.dp.toPx()
                val n = (size.width / tooth).toInt().coerceAtLeast(12)
                val step = size.width / n
                val path = Path().apply {
                    moveTo(0f, 0f)
                    for (i in 0 until n) {
                        lineTo(i * step + step / 2f, size.height)
                        lineTo((i + 1) * step, 0f)
                    }
                    close()
                }
                drawPath(path, Ink.ink)
            }
        }
    }
}

@Composable
private fun ReceiptStatRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(label, style = pixel(11.sp, Ink.black.copy(alpha = 0.65f)), modifier = Modifier.weight(1f))
        BasicText(value, style = pixel(12.sp, Ink.black).copy(textAlign = TextAlign.End))
    }
}

private data class ReceiptSong(val song: Song, val plays: Int)
private data class ReceiptData(
    val totalPlays: Int,
    val totalMinutes: Int,
    val avgBpm: Int?,
    val topKey: String?,
    val topSongs: List<ReceiptSong>,
    val archetype: String,
    val note: String,
)

private fun buildReceiptData(sigs: Map<String, Automix.TrackSig>, liked: List<Song>): ReceiptData {
    val all = Heard.all()
    if (all.isEmpty()) return ReceiptData(0, 0, null, null, emptyList(), "NEW LISTENER", "")
    val likedMap = liked.associateBy { it.id }
    val totalMs = all.sumOf { it.optLong("ms").coerceAtLeast(0L) }
    val counts = HashMap<String, Int>()
    val lastObj = HashMap<String, JSONObject>()
    val bpms = ArrayList<Int>()
    val keys = HashMap<String, Int>()
    var lateNight = 0
    for (o in all) {
        val id = o.optString("id")
        if (id.isEmpty()) continue
        counts[id] = (counts[id] ?: 0) + 1
        lastObj[id] = o
        val rawId = id.removePrefix("y").removePrefix("n")
        val sig = sigs[rawId]
        if (sig != null) {
            if (sig.bpm > 0) bpms += sig.bpm
            sig.camelot?.let { keys[it] = (keys[it] ?: 0) + 1 }
        }
        val at = o.optLong("at")
        if (at > 0L) {
            val hour = ((at / 3_600_000L) % 24L).toInt()
            if (hour >= 23 || hour <= 4) lateNight++
        }
    }
    val topSongs = counts.entries.sortedByDescending { it.value }.mapNotNull { (id, n) ->
        val obj = lastObj[id] ?: return@mapNotNull null
        val s = Listening.song(obj, likedMap) ?: return@mapNotNull null
        ReceiptSong(s, n)
    }.take(5)
    val avgBpm = if (bpms.isNotEmpty()) bpms.sum() / bpms.size else null
    val topKey = keys.maxByOrNull { it.value }?.key
    val archetype = when {
        lateNight > all.size / 3 -> "MIDNIGHT CRATE DIGGER"
        (avgBpm ?: 0) >= 122 -> "HIGH-TEMPO RUNNER"
        topKey != null && keys.size <= 4 -> "HARMONIC PURIST"
        counts.size >= 40 -> "OMNIVOROUS ARCHIVIST"
        else -> "ANALOG OBSESSIVE"
    }
    val note = when {
        avgBpm != null && topKey != null -> "avg $avgBpm bpm · most resonant in $topKey"
        topSongs.isNotEmpty() -> "${topSongs.first().song.title.lowercase()} led your rotation"
        else -> "pressed from your listening log"
    }
    return ReceiptData(
        totalPlays = all.size,
        totalMinutes = (totalMs / 60_000L).toInt().coerceAtLeast(1),
        avgBpm = avgBpm,
        topKey = topKey,
        topSongs = topSongs,
        archetype = archetype,
        note = note,
    )
}

/**
 * Luxury Daily Lyric Broadside Press:
 * Opens with a matte-black mechanical extractor from which the poster card physically pulls downward out of the slit.
 * Supports 4 editorial layouts (SWISS / GALLERY / OBI / TICKET), 5 print finishes (CLEAR / DITHER / FLUTED / PIXELS / MONO),
 * Album-derived adaptive color themes, curated studio swatches, custom HSL color picker, quote cycling, and 1080x1920 PNG export.
 */
@Composable
fun BroadsideSheet(
    initialSong: Song? = null,
    onClose: () -> Unit,
) {
    val heardTick by Heard.changed.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    val now by Sound.now.collectAsState()

    val artLook by PlayPrefs.posterArtLook.collectAsState()
    val layoutStyle by PlayPrefs.posterLayout.collectAsState()
    val colorMode by PlayPrefs.posterColorMode.collectAsState()
    val albumDark by PlayPrefs.posterAlbumDark.collectAsState()
    val showTranslation by PlayPrefs.posterShowTranslation.collectAsState()
    val customHue by PlayPrefs.posterCustomHue.collectAsState()
    val customSat by PlayPrefs.posterCustomSat.collectAsState()
    val customLight by PlayPrefs.posterCustomLight.collectAsState()

    val picked by produceState<BroadsidePick?>(null, heardTick, tubeLib) {
        value = Here.off { resolveYesterdayPick(tubeLib?.liked.orEmpty()) }
    }
    var useNow by remember(initialSong?.id) { mutableStateOf(initialSong != null && picked?.song?.id != initialSong.id) }
    val activePick = remember(picked, now?.song, initialSong, useNow) {
        val live = initialSong ?: now?.song
        when {
            useNow && live != null -> BroadsidePick(live, 0, "NOW PLAYING")
            picked != null -> picked!!
            live != null -> BroadsidePick(live, 0, "NOW PLAYING")
            else -> null
        }
    }
    val song = activePick?.song
    val quotes by produceState<List<Line>>(emptyList(), song?.id) {
        val s = song ?: run { value = emptyList(); return@produceState }
        value = Here.off {
            val base = runCatching { Lyrics.of(s) }.getOrNull().orEmpty()
            val withTrans = if (base.isNotEmpty() && Lyrics.needsTranslation(s, base)) {
                runCatching { Lyrics.translateIfNeeded(s, base, Lyrics.TRANS_AUTO) }.getOrNull() ?: base
            } else {
                base
            }
            cleanBroadsideLyrics(withTrans)
        }
    }
    val hasTranslation = remember(quotes) {
        quotes.any { it.translation.isNotBlank() && !it.translation.equals(it.words, ignoreCase = true) }
    }
    var quoteIdx by remember(song?.id) { mutableIntStateOf(0) }
    LaunchedEffect(song?.id, quotes) {
        if (quotes.isNotEmpty()) {
            quoteIdx = bestBroadsideQuoteIndex(quotes)
        }
    }
    var studioTab by remember(song?.id) { mutableStateOf<String?>("lyric") } // "lyric" | "color" | "look" | null
    var showCustomPicker by remember { mutableStateOf(false) }
    var saveNote by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current

    val art = song?.let { rememberCover(it.cover, 1200) }
    val albumHsl = remember(art?.image) {
        art?.image?.let { extractAlbumHsl(it) }
    }
    val palette = remember(colorMode, albumDark, customHue, customSat, customLight, albumHsl, art?.accent) {
        resolvePosterPalette(
            mode = colorMode,
            albumDark = albumDark,
            customHue = customHue,
            customSat = customSat,
            customLight = customLight,
            albumHsl = albumHsl,
            albumAccent = art?.accent,
        )
    }

    val animBg by animateColorAsState(palette.bg, tween(220), label = "posterBg")
    val animFg by animateColorAsState(palette.fg, tween(220), label = "posterFg")
    val animAccent by animateColorAsState(palette.accent, tween(220), label = "posterAccent")
    val animPalette = remember(animBg, animFg, animAccent, palette) {
        palette.copy(
            bg = animBg,
            fg = animFg,
            dim = animFg.copy(alpha = if (palette.dark) 0.62f else 0.56f),
            line = animFg.copy(alpha = if (palette.dark) 0.18f else 0.20f),
            accent = animAccent,
        )
    }

    val processedArt by produceState<ImageBitmap?>(null, art, artLook, palette.bg, palette.fg, palette.accent, palette.dark) {
        val a = art ?: run { value = null; return@produceState }
        value = when (artLook) {
            "clear" -> a.image
            "dither" -> Here.off {
                val hi = if (palette.dark) palette.fg else palette.bg
                val lo = if (palette.dark) palette.bg else palette.fg
                Looks.drawPosterDither(a.image, 360, hi, lo)
            } ?: a.image
            "fluted" -> Here.off { Looks.draw(a.image, Look.FLUTED, palette.accent, 680f, 1f) } ?: a.image
            "pixels" -> Here.off { Looks.draw(a.image, Look.PIXELS, palette.accent, 680f, 1f) } ?: a.image
            "mono" -> Here.off {
                val baseDark = if (palette.dark) lerp(palette.bg, Color.Black, 0.45f) else lerp(palette.fg, Color.Black, 0.25f)
                val baseLight = if (palette.dark) lerp(palette.fg, Color.White, 0.15f) else lerp(palette.bg, Color.White, 0.22f)
                Looks.drawPosterDuotone(a.image, 480, baseDark, baseLight)
            } ?: a.image
            else -> a.image
        }
    }

    val rawSig = song?.let { sigs[it.id.removePrefix("y").removePrefix("n")] }
    val quote = quotes.getOrNull(if (quotes.isEmpty()) 0 else quoteIdx % quotes.size)
    val dateHeader = remember {
        val d = localNow().date
        "${d.day.toString().padStart(2, '0')} · ${d.month.name.take(3)} · ${d.year}"
    }
    val issueTag = remember { "ISSUE #${Moment.issue().toString().padStart(3, '0')}" }

    // Matte-black extractor + tactile pull-down reveal state
    var ejected by remember { mutableStateOf(Moves.less.value) }
    var isPulling by remember { mutableStateOf(false) }
    val chassisAnim = remember { Animatable(0f) }
    val pullAnim = remember { Animatable(if (Moves.less.value) 1f else 0f) }
    var cardHeightPx by remember { mutableFloatStateOf(920f) }
    var lastDetent by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        if (Moves.less.value) {
            ejected = true
            pullAnim.snapTo(1f)
            chassisAnim.snapTo(0f)
        } else {
            chassisAnim.animateTo(1f, tween(240, easing = Motion.expo))
            pullAnim.animateTo(0.22f, tween(280, easing = Motion.expo))
        }
    }

    fun completePull() {
        if (ejected) return
        scope.launch {
            isPulling = true
            pullAnim.animateTo(1f, tween(420, easing = Motion.expo))
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            delay(130)
            isPulling = false
            ejected = true
        }
    }

    fun replayExtractor() {
        scope.launch {
            saveNote = null
            showCustomPicker = false
            ejected = false
            lastDetent = 0
            chassisAnim.snapTo(0f)
            pullAnim.snapTo(0f)
            chassisAnim.animateTo(1f, tween(220, easing = Motion.expo))
            pullAnim.animateTo(0.22f, tween(260, easing = Motion.expo))
        }
    }

    Box(
        Modifier.fillMaxSize()
            .background(Color.Black.copy(alpha = 0.90f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onClose() }
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 400.dp).fillMaxWidth(0.92f)
                .heightIn(max = 740.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 1. Matte-Black Extractor Housing (visible until the card finishes pulling out)
            AnimatedVisibility(
                visible = !ejected,
                enter = fadeIn(tween(180)) + expandVertically(tween(240, easing = Motion.expo)),
                exit = fadeOut(tween(180)) + shrinkVertically(tween(260, easing = Motion.expo)),
            ) {
                ExtractorHousing(
                    issueTag = issueTag,
                    accent = animPalette.accent,
                    progress = pullAnim.value,
                    isPulling = isPulling,
                    chassisProgress = chassisAnim.value,
                    onClose = onClose,
                )
            }

            // 2. Poster Card Stage (emerging out of the extractor slit before ejection, scrollable after ejection)
            if (!ejected) {
                val dragMod = Modifier.pointerInput(Unit) {
                    var lastDy = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            isPulling = true
                            lastDy = 0f
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },
                        onDragEnd = {
                            isPulling = false
                            if (pullAnim.value >= 0.36f || lastDy > 8f) {
                                completePull()
                            } else {
                                scope.launch {
                                    pullAnim.animateTo(0.22f, tween(240, easing = Motion.expo))
                                    lastDetent = 0
                                }
                            }
                        },
                        onDragCancel = {
                            isPulling = false
                            scope.launch {
                                pullAnim.animateTo(0.22f, tween(240, easing = Motion.expo))
                                lastDetent = 0
                            }
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            lastDy = dragAmount
                            val travel = (cardHeightPx * 0.72f).coerceAtLeast(240f)
                            val next = (pullAnim.value + dragAmount / travel).coerceIn(0.10f, 1f)
                            val detent = when {
                                next >= 0.85f -> 3
                                next >= 0.60f -> 2
                                next >= 0.38f -> 1
                                else -> 0
                            }
                            if (detent > lastDetent) {
                                lastDetent = detent
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            } else if (detent < lastDetent) {
                                lastDetent = detent
                            }
                            scope.launch { pullAnim.snapTo(next) }
                        },
                    )
                }

                Column(
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .then(dragMod),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth()
                            .weight(1f, fill = false)
                            .clipToBounds()
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints.copy(maxHeight = Constraints.Infinity))
                                cardHeightPx = placeable.height.toFloat().coerceAtLeast(300f)
                                val p = pullAnim.value.coerceIn(0f, 1f)
                                val rawH = (placeable.height * p).roundToInt().coerceAtLeast(1)
                                val visibleH = if (constraints.hasBoundedHeight) minOf(rawH, constraints.maxHeight) else rawH
                                layout(placeable.width, visibleH) {
                                    placeable.placeRelative(0, visibleH - placeable.height)
                                }
                            },
                    ) {
                        PosterCardView(
                            layoutStyle = layoutStyle,
                            artLook = artLook,
                            palette = animPalette,
                            song = song,
                            activePick = activePick,
                            coverImg = processedArt ?: art?.image,
                            quote = quote,
                            showTranslation = showTranslation,
                            bpm = rawSig?.bpm?.takeIf { it > 0 },
                            camelot = rawSig?.camelot,
                            dateHeader = dateHeader,
                            issueTag = issueTag,
                        )
                        // Recessed dark mouth shadow right under the extractor slit
                        val slitShadowAlpha = (1f - pullAnim.value).coerceIn(0f, 1f) * 0.88f
                        if (slitShadowAlpha > 0.02f) {
                            Box(
                                Modifier.fillMaxWidth().height(26.dp).align(Alignment.TopCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                Color.Black.copy(alpha = slitShadowAlpha),
                                                Color.Transparent,
                                            ),
                                        ),
                                    ),
                            )
                        }
                    }

                    // Tactile perforated pull-tab attached below the emerging card
                    ExtractorPullTab(
                        progress = pullAnim.value,
                        accent = animPalette.accent,
                        onTap = { completePull() },
                    )
                }
            } else {
                // Fully extracted poster inside scrollable stage
                Column(
                    Modifier.fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PosterCardView(
                        layoutStyle = layoutStyle,
                        artLook = artLook,
                        palette = animPalette,
                        song = song,
                        activePick = activePick,
                        coverImg = processedArt ?: art?.image,
                        quote = quote,
                        showTranslation = showTranslation,
                        bpm = rawSig?.bpm?.takeIf { it > 0 },
                        camelot = rawSig?.camelot,
                        dateHeader = dateHeader,
                        issueTag = issueTag,
                        onQuoteTap = if (quotes.isNotEmpty()) {
                            { studioTab = "lyric" }
                        } else null,
                    )
                }
            }

            // 3. Studio Customization & Export Controls (clean tabbed layout after card is extracted)
            AnimatedVisibility(
                visible = ejected,
                enter = fadeIn(tween(220)) + expandVertically(tween(260, easing = Motion.expo)),
                exit = fadeOut(tween(140)) + shrinkVertically(tween(160)),
            ) {
                val safeQuoteIdx = if (quotes.isEmpty()) 0 else quoteIdx.coerceIn(0, quotes.lastIndex)
                Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                    // Studio Tab Strip: LYRIC · COLOR · LOOK (+ TRANS quick toggle when lyrics exist)
                    Row(
                        Modifier.fillMaxWidth()
                            .border(1.dp, Ink.line)
                            .background(Color(0xFF0A0A0A))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            Modifier.weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            listOf("lyric" to "LYRIC", "color" to "COLOR", "look" to "LOOK").forEach { (id, label) ->
                                val active = studioTab == id
                                Word(
                                    label,
                                    pixel(10.sp, if (active) animPalette.accent else Ink.mid),
                                    touch = 4.dp,
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    studioTab = if (active) null else id
                                }
                            }
                        }
                        if (hasTranslation) {
                            Word(
                                "TRANS: ${if (showTranslation) "ON" else "OFF"}",
                                pixel(10.sp, if (showTranslation) Ink.ink else Ink.dim),
                                touch = 4.dp,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                PlayPrefs.setPosterShowTranslation(!showTranslation)
                                saveNote = null
                            }
                        }
                    }

                    when (studioTab) {
                        "lyric" -> {
                            Column(
                                Modifier.fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .border(1.dp, Ink.line)
                                    .background(Ink.plate.copy(alpha = 0.45f))
                                    .padding(10.dp),
                            ) {
                                if (quotes.isEmpty()) {
                                    BasicText("NO LYRICS FOUND FOR THIS TRACK", style = pixel(10.sp, Ink.dim))
                                } else {
                                    Row(
                                        Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Word("‹ PREV", pixel(10.sp, Ink.mid), touch = 4.dp) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                quoteIdx = (safeQuoteIdx - 1 + quotes.size) % quotes.size
                                                saveNote = null
                                            }
                                            BasicText("${safeQuoteIdx + 1} / ${quotes.size}", style = pixel(10.sp, Ink.ink))
                                            Word("NEXT ›", pixel(10.sp, Ink.mid), touch = 4.dp) {
                                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                quoteIdx = (safeQuoteIdx + 1) % quotes.size
                                                saveNote = null
                                            }
                                        }
                                        BasicText("FULL SONG", style = pixel(9.sp, Ink.dim))
                                    }
                                    val listState = rememberLazyListState()
                                    LaunchedEffect(song?.id, studioTab == "lyric") {
                                        if (studioTab == "lyric" && quotes.isNotEmpty()) {
                                            listState.scrollToItem((safeQuoteIdx - 1).coerceAtLeast(0))
                                        }
                                    }
                                    LazyColumn(
                                        state = listState,
                                        modifier = Modifier.fillMaxWidth().heightIn(max = 168.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        itemsIndexed(quotes) { idx, line ->
                                            val selected = idx == safeQuoteIdx
                                            val lineTrans = line.translation.takeIf {
                                                showTranslation && it.isNotBlank() && !it.equals(line.words, ignoreCase = true)
                                            }
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .border(1.dp, if (selected) animPalette.accent else Color.Transparent)
                                                    .background(if (selected) animPalette.accent.copy(alpha = 0.12f) else Color.Transparent)
                                                    .clickable(remember { MutableInteractionSource() }, indication = null) {
                                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                        quoteIdx = idx
                                                        saveNote = null
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.Top,
                                            ) {
                                                BasicText(
                                                    (idx + 1).toString().padStart(2, '0'),
                                                    style = pixel(9.sp, if (selected) animPalette.accent else Ink.dim),
                                                    modifier = Modifier.width(26.dp).padding(top = 2.dp),
                                                )
                                                Column(Modifier.weight(1f)) {
                                                    BasicText(
                                                        line.words,
                                                        style = pixel(11.sp, if (selected) Ink.ink else Ink.ink.copy(alpha = 0.85f)),
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                    if (lineTrans != null) {
                                                        BasicText(
                                                            lineTrans,
                                                            style = pixel(9.sp, Ink.dim),
                                                            maxLines = 1,
                                                            overflow = TextOverflow.Ellipsis,
                                                            modifier = Modifier.padding(top = 2.dp),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        "color" -> {
                            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                                PosterColorRail(
                                    colorMode = colorMode,
                                    albumDark = albumDark,
                                    customHue = customHue,
                                    customSat = customSat,
                                    customLight = customLight,
                                    albumAccent = art?.accent ?: Ink.ink,
                                    albumHsl = albumHsl,
                                    showCustomPicker = showCustomPicker,
                                    onSelectMode = { mode ->
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (mode == "album" && colorMode == "album") {
                                            PlayPrefs.setPosterAlbumDark(!albumDark)
                                        } else {
                                            PlayPrefs.setPosterColorMode(mode)
                                            showCustomPicker = (mode == "custom")
                                        }
                                        saveNote = null
                                    },
                                    onToggleAlbumTone = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        PlayPrefs.setPosterAlbumDark(!albumDark)
                                        saveNote = null
                                    },
                                    onToggleCustom = {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        if (colorMode != "custom") {
                                            PlayPrefs.setPosterColorMode("custom")
                                            showCustomPicker = true
                                        } else {
                                            showCustomPicker = !showCustomPicker
                                        }
                                        saveNote = null
                                    },
                                )

                                AnimatedVisibility(visible = showCustomPicker && colorMode == "custom") {
                                    PosterCustomColorSliders(
                                        hue = customHue,
                                        sat = customSat,
                                        light = customLight,
                                        onChange = { h, s, l ->
                                            PlayPrefs.setPosterCustomColor(h, s, l)
                                            saveNote = null
                                        },
                                    )
                                }
                            }
                        }

                        "look" -> {
                            Column(
                                Modifier.fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .border(1.dp, Ink.line)
                                    .background(Ink.plate.copy(alpha = 0.45f))
                                    .padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicText("STYLE", style = pixel(9.sp, Ink.dim))
                                    PlayPrefs.POSTER_LAYOUTS.forEach { styleId ->
                                        val active = layoutStyle == styleId
                                        Word(
                                            styleId.uppercase(),
                                            pixel(10.sp, if (active) animPalette.accent else Ink.mid),
                                            touch = 4.dp,
                                        ) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            PlayPrefs.setPosterLayout(styleId)
                                            saveNote = null
                                        }
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    BasicText("PRINT", style = pixel(9.sp, Ink.dim))
                                    PlayPrefs.POSTER_ART_LOOKS.forEach { lookId ->
                                        val active = artLook == lookId
                                        Word(
                                            lookId.uppercase(),
                                            pixel(10.sp, if (active) Ink.ink else Ink.dim),
                                            touch = 4.dp,
                                        ) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            PlayPrefs.setPosterArtLook(lookId)
                                            saveNote = null
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))

                    // Clean Primary Action Strip
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (song != null) {
                                Box(
                                    Modifier.background(Ink.ink)
                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                            if (saving) return@felt
                                            saving = true
                                            saveNote = "RENDERING..."
                                            scope.launch {
                                                val bmp = renderBroadsidePoster(
                                                    layoutStyle = layoutStyle,
                                                    artLook = artLook,
                                                    palette = palette,
                                                    song = song,
                                                    coverImg = processedArt ?: art?.image,
                                                    quote = quote,
                                                    showTranslation = showTranslation,
                                                    sourceTag = activePick.sourceTag,
                                                    plays = activePick.plays,
                                                    bpm = rawSig?.bpm?.takeIf { it > 0 },
                                                    camelot = rawSig?.camelot,
                                                    dateHeader = dateHeader,
                                                    issueTag = issueTag,
                                                    textMeasurer = textMeasurer,
                                                )
                                                val res = savePosterToPhotos(bmp)
                                                saveNote = if (res.isSuccess) "SAVED TO PHOTOS" else (res.exceptionOrNull()?.message?.uppercase() ?: "SAVE FAILED")
                                                saving = false
                                            }
                                        })
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                ) {
                                    BasicText(if (saving) "SAVING..." else "SAVE TO PHOTOS", style = pixel(11.sp, Ink.black))
                                }
                                val altSong = initialSong ?: now?.song
                                if (altSong != null && picked?.song != null && altSong.id != picked?.song?.id) {
                                    Word(if (useNow) "YESTERDAY" else "NOW", pixel(10.sp, Ink.mid), touch = 5.dp) {
                                        useNow = !useNow
                                        saveNote = null
                                    }
                                }
                                Word("RE-PULL", pixel(10.sp, Ink.dim), touch = 5.dp) { replayExtractor() }
                            }
                        }
                        Word("CLOSE", pixel(11.sp, Ink.ink), touch = 5.dp, onClick = onClose)
                    }
                    saveNote?.let {
                        BasicText(it, style = pixel(10.sp, Ink.ink), modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtractorHousing(
    issueTag: String,
    accent: Color,
    progress: Float,
    isPulling: Boolean,
    chassisProgress: Float,
    onClose: () -> Unit,
) {
    val pulse = rememberInfiniteTransition(label = "extractorLed")
    val ledAlpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "ledAlpha",
    )

    Column(
        Modifier.fillMaxWidth()
            .graphicsLayer {
                alpha = chassisProgress
                translationY = -(1f - chassisProgress) * 42f
            }
            .border(1.dp, Ink.ink.copy(alpha = 0.24f))
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF101010), Color(0xFF060606), Color(0xFF020202)),
                ),
            ),
    ) {
        // Top machined instrument bar
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(6.dp)
                    .background(accent.copy(alpha = if (isPulling) 1f else ledAlpha)),
            )
            Spacer(Modifier.width(8.dp))
            BasicText(
                if (isPulling) "FEEDING ARCHIVE PRINT..." else "INK PRESS // EXTRACTOR",
                style = pixel(10.sp, Ink.ink),
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            BasicText(issueTag, style = pixel(9.sp, Ink.dim), modifier = Modifier.padding(end = 10.dp))
            Word("CLOSE", pixel(10.sp, Ink.mid), touch = 6.dp, onClick = onClose)
        }

        // Machined micro-scale & tension progress gauge
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val ticks = 28
                for (i in 0..ticks) {
                    val x = size.width * (i / ticks.toFloat())
                    val h = if (i % 7 == 0) size.height * 0.7f else size.height * 0.35f
                    drawLine(Ink.ink.copy(alpha = 0.16f), Offset(x, size.height - h), Offset(x, size.height), 1f)
                }
                val barW = size.width * progress.coerceIn(0f, 1f)
                if (barW > 0f) {
                    drawRect(accent.copy(alpha = 0.85f), Offset(0f, size.height - 2.dp.toPx()), Size(barW, 2.dp.toPx()))
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        // Recessed black feed slit mouth
        Box(
            Modifier.fillMaxWidth()
                .height(8.dp)
                .background(Color.Black)
                .border(1.dp, Ink.ink.copy(alpha = 0.14f)),
        ) {
            Box(
                Modifier.fillMaxWidth().height(1.dp).align(Alignment.BottomCenter)
                    .background(Ink.ink.copy(alpha = 0.25f)),
            )
        }
    }
}

@Composable
private fun ExtractorPullTab(
    progress: Float,
    accent: Color,
    onTap: () -> Unit,
) {
    val pulse = rememberInfiniteTransition(label = "pullArrow")
    val nudge by pulse.animateFloat(
        initialValue = 0f,
        targetValue = 4f,
        animationSpec = infiniteRepeatable(tween(750, easing = LinearEasing), RepeatMode.Reverse),
        label = "nudge",
    )

    Column(
        Modifier.fillMaxWidth()
            .background(Color(0xFF0A0A0A))
            .border(1.dp, Ink.ink.copy(alpha = 0.20f))
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onTap)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Perforated tear line
        Canvas(Modifier.fillMaxWidth().height(2.dp)) {
            drawLine(
                color = Ink.ink.copy(alpha = 0.24f),
                start = Offset(0f, size.height / 2f),
                end = Offset(size.width, size.height / 2f),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f),
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BasicText("≡", style = pixel(12.sp, accent))
            BasicText(
                if (progress > 0.36f) "RELEASE TO PRINT" else "PULL DOWN TO EXTRACT",
                style = pixel(10.sp, Ink.ink),
            )
            BasicText(
                "↓",
                style = pixel(12.sp, accent),
                modifier = Modifier.graphicsLayer { translationY = nudge },
            )
        }
    }
}

private data class PosterPalette(
    val bg: Color,
    val fg: Color,
    val dim: Color,
    val line: Color,
    val accent: Color,
    val dark: Boolean,
    val label: String,
)

private data class PosterPreset(
    val id: String,
    val bg: Color,
    val fg: Color,
    val accent: Color,
    val dark: Boolean,
)

private val POSTER_PRESETS = listOf(
    PosterPreset("ink", Color.Black, Color(0xFFF1F0EC), Color(0xFFF1F0EC), true),
    PosterPreset("paper", Color(0xFFF1F0EC), Color(0xFF0B0B0B), Color(0xFF2B2B2B), false),
    PosterPreset("cream", Color(0xFFE8DFCE), Color(0xFF1D1813), Color(0xFF9E4427), false),
    PosterPreset("vermilion", Color(0xFFB52F24), Color(0xFFF7F2EA), Color(0xFFF6D28B), true),
    PosterPreset("cobalt", Color(0xFF133463), Color(0xFFEEF2F7), Color(0xFF8EC5FC), true),
    PosterPreset("forest", Color(0xFF153326), Color(0xFFEBF0EC), Color(0xFFA3D9B1), true),
    PosterPreset("oxblood", Color(0xFF45141E), Color(0xFFF4E8EA), Color(0xFFE5A9B3), true),
    PosterPreset("ochre", Color(0xFFCFA042), Color(0xFF151109), Color(0xFF4A2B0A), false),
)

private fun colorLum(c: Color): Float =
    0.2126f * c.red * c.red + 0.7152f * c.green * c.green + 0.0722f * c.blue * c.blue

private fun contrastingOn(bg: Color): Color =
    if (colorLum(bg) > 0.30f) Color(0xFF101010) else Color(0xFFF4F2ED)

private fun resolvePosterPalette(
    mode: String,
    albumDark: Boolean,
    customHue: Float,
    customSat: Float,
    customLight: Float,
    albumHsl: FloatArray?,
    albumAccent: Color?,
): PosterPalette {
    if (mode == "album") {
        val h = albumHsl?.getOrNull(0) ?: 36f
        val s = albumHsl?.getOrNull(1) ?: 0.08f
        return if (albumDark) {
            val bg = Color.hsl(h, (s * 0.44f).coerceIn(0.06f, 0.44f), 0.10f)
            val fg = Color.hsl(h, (s * 0.14f).coerceIn(0.02f, 0.16f), 0.93f)
            val acc = albumAccent?.takeIf { colorLum(it) > 0.18f } ?: Color.hsl(h, (s * 0.85f).coerceIn(0.20f, 0.85f), 0.68f)
            PosterPalette(
                bg = bg,
                fg = fg,
                dim = fg.copy(alpha = 0.62f),
                line = fg.copy(alpha = 0.18f),
                accent = acc,
                dark = true,
                label = "ALBUM DARK",
            )
        } else {
            val bg = Color.hsl(h, (s * 0.28f).coerceIn(0.05f, 0.34f), 0.90f)
            val fg = Color.hsl(h, (s * 0.36f).coerceIn(0.06f, 0.38f), 0.12f)
            val acc = Color.hsl(h, (s * 0.82f).coerceIn(0.24f, 0.86f), 0.38f)
            PosterPalette(
                bg = bg,
                fg = fg,
                dim = fg.copy(alpha = 0.56f),
                line = fg.copy(alpha = 0.20f),
                accent = acc,
                dark = false,
                label = "ALBUM PAPER",
            )
        }
    }

    if (mode == "custom") {
        val bg = Color.hsl(customHue.coerceIn(0f, 360f), customSat.coerceIn(0f, 1f), customLight.coerceIn(0.06f, 0.92f))
        val lightCard = colorLum(bg) > 0.30f
        val fg = if (lightCard) Color(0xFF101010) else Color(0xFFF3F1EC)
        val acc = if (lightCard) {
            Color.hsl(customHue.coerceIn(0f, 360f), (customSat * 0.90f).coerceAtLeast(0.25f), 0.28f)
        } else {
            Color.hsl(customHue.coerceIn(0f, 360f), (customSat * 0.85f).coerceAtLeast(0.25f), 0.72f)
        }
        return PosterPalette(
            bg = bg,
            fg = fg,
            dim = fg.copy(alpha = if (lightCard) 0.56f else 0.62f),
            line = fg.copy(alpha = if (lightCard) 0.20f else 0.18f),
            accent = acc,
            dark = !lightCard,
            label = "CUSTOM",
        )
    }

    val p = POSTER_PRESETS.firstOrNull { it.id == mode } ?: POSTER_PRESETS.first()
    val acc = if (p.id == "ink") (albumAccent ?: p.accent) else p.accent
    return PosterPalette(
        bg = p.bg,
        fg = p.fg,
        dim = p.fg.copy(alpha = if (p.dark) 0.62f else 0.56f),
        line = p.fg.copy(alpha = if (p.dark) 0.18f else 0.20f),
        accent = acc,
        dark = p.dark,
        label = p.id.uppercase(),
    )
}

@Composable
private fun PosterColorRail(
    colorMode: String,
    albumDark: Boolean,
    customHue: Float,
    customSat: Float,
    customLight: Float,
    albumAccent: Color,
    albumHsl: FloatArray?,
    showCustomPicker: Boolean,
    onSelectMode: (String) -> Unit,
    onToggleAlbumTone: () -> Unit,
    onToggleCustom: () -> Unit,
) {
    val albumBg = remember(albumHsl, albumDark) {
        val h = albumHsl?.getOrNull(0) ?: 36f
        val s = albumHsl?.getOrNull(1) ?: 0.08f
        if (albumDark) Color.hsl(h, (s * 0.44f).coerceIn(0.06f, 0.44f), 0.16f)
        else Color.hsl(h, (s * 0.30f).coerceIn(0.05f, 0.34f), 0.86f)
    }
    val customPreview = remember(customHue, customSat, customLight) {
        Color.hsl(customHue.coerceIn(0f, 360f), customSat.coerceIn(0f, 1f), customLight.coerceIn(0.06f, 0.92f))
    }

    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // ALBUM auto-color chip
        val albumActive = colorMode == "album"
        Row(
            Modifier
                .border(1.dp, if (albumActive) Ink.ink else Ink.line)
                .background(if (albumActive) Ink.plate else Color.Transparent)
                .clickable(remember { MutableInteractionSource() }, indication = null) { onSelectMode("album") }
                .padding(horizontal = 7.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                Modifier.size(12.dp).clip(CircleShape).background(albumBg).border(1.dp, albumAccent, CircleShape),
            )
            BasicText("ALBUM", style = pixel(9.sp, if (albumActive) Ink.ink else Ink.mid))
            if (albumActive) {
                BasicText(
                    if (albumDark) "DARK" else "LIGHT",
                    style = pixel(8.sp, albumAccent),
                    modifier = Modifier.clickable(remember { MutableInteractionSource() }, indication = null) { onToggleAlbumTone() },
                )
            }
        }

        // Curated studio swatches
        POSTER_PRESETS.forEach { preset ->
            val active = colorMode == preset.id
            Box(
                Modifier.size(22.dp)
                    .border(if (active) 2.dp else 1.dp, if (active) Ink.ink else Ink.line)
                    .padding(2.dp)
                    .background(preset.bg)
                    .clickable(remember { MutableInteractionSource() }, indication = null) { onSelectMode(preset.id) },
            )
        }

        // Custom spectrum swatch
        val customActive = colorMode == "custom"
        Row(
            Modifier
                .border(1.dp, if (customActive) Ink.ink else Ink.line)
                .background(if (customActive) Ink.plate else Color.Transparent)
                .clickable(remember { MutableInteractionSource() }, indication = null) { onToggleCustom() }
                .padding(horizontal = 7.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier.size(12.dp).clip(CircleShape).background(
                    if (customActive) customPreview else Color.Transparent,
                ).border(1.dp, Ink.ink, CircleShape),
            ) {
                if (!customActive) {
                    Canvas(Modifier.fillMaxSize()) {
                        drawCircle(
                            Brush.sweepGradient(
                                listOf(Color(0xFFE05252), Color(0xFFE0C852), Color(0xFF52E08A), Color(0xFF5292E0), Color(0xFFC052E0), Color(0xFFE05252)),
                            ),
                        )
                    }
                }
            }
            BasicText(if (customActive && showCustomPicker) "PICK −" else "PICK +", style = pixel(9.sp, if (customActive) Ink.ink else Ink.mid))
        }
    }
}

@Composable
private fun PosterCustomColorSliders(
    hue: Float,
    sat: Float,
    light: Float,
    onChange: (Float, Float, Float) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(top = 8.dp).border(1.dp, Ink.line).background(Ink.plate.copy(alpha = 0.55f)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Hue Bar
        SliderStrip(
            label = "HUE",
            value = (hue / 360f).coerceIn(0f, 1f),
            brush = Brush.horizontalGradient(
                listOf(
                    Color.hsl(0f, 0.85f, 0.5f),
                    Color.hsl(60f, 0.85f, 0.5f),
                    Color.hsl(120f, 0.85f, 0.5f),
                    Color.hsl(180f, 0.85f, 0.5f),
                    Color.hsl(240f, 0.85f, 0.5f),
                    Color.hsl(300f, 0.85f, 0.5f),
                    Color.hsl(360f, 0.85f, 0.5f),
                ),
            ),
            onValue = { u -> onChange(u * 360f, sat, light) },
        )
        // Tone / Lightness Bar
        SliderStrip(
            label = "TONE",
            value = ((light - 0.06f) / 0.86f).coerceIn(0f, 1f),
            brush = Brush.horizontalGradient(
                listOf(
                    Color.hsl(hue, sat, 0.06f),
                    Color.hsl(hue, sat, 0.48f),
                    Color.hsl(hue, sat, 0.92f),
                ),
            ),
            onValue = { u -> onChange(hue, sat, 0.06f + u * 0.86f) },
        )
        // Saturation Bar
        SliderStrip(
            label = "SAT",
            value = sat.coerceIn(0f, 1f),
            brush = Brush.horizontalGradient(
                listOf(
                    Color.hsl(hue, 0f, light),
                    Color.hsl(hue, 1f, light),
                ),
            ),
            onValue = { u -> onChange(hue, u, light) },
        )
    }
}

@Composable
private fun SliderStrip(
    label: String,
    value: Float,
    brush: Brush,
    onValue: (Float) -> Unit,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(label, style = pixel(9.sp, Ink.dim), modifier = Modifier.width(34.dp))
        Box(
            Modifier.weight(1f).height(16.dp)
                .border(1.dp, Ink.line)
                .background(brush)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(Unit) {
                    detectTapGestures { pos -> onValue((pos.x / widthPx).coerceIn(0f, 1f)) }
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { pos -> onValue((pos.x / widthPx).coerceIn(0f, 1f)) },
                    ) { change, _ ->
                        change.consume()
                        onValue((change.position.x / widthPx).coerceIn(0f, 1f))
                    }
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val x = (value.coerceIn(0f, 1f) * size.width).coerceIn(2.dp.toPx(), size.width - 2.dp.toPx())
                drawRect(Color.Black, Offset(x - 2.5.dp.toPx(), 0f), Size(5.dp.toPx(), size.height))
                drawRect(Ink.ink, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
            }
        }
    }
}

@Composable
private fun PosterCardView(
    layoutStyle: String,
    artLook: String,
    palette: PosterPalette,
    song: Song?,
    activePick: BroadsidePick?,
    coverImg: ImageBitmap?,
    quote: Line?,
    showTranslation: Boolean,
    bpm: Int?,
    camelot: String?,
    dateHeader: String,
    issueTag: String,
    onQuoteTap: (() -> Unit)? = null,
) {
    val crispFilter = if (artLook == "dither" || artLook == "pixels") FilterQuality.None else FilterQuality.Low
    val printTag = artLook.uppercase()
    val quoteTapMod = if (onQuoteTap != null) {
        Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = onQuoteTap)
    } else Modifier

    if (song == null || activePick == null) {
        Column(Modifier.fillMaxWidth().border(1.dp, palette.line).background(palette.bg).padding(20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BasicText(issueTag, style = pixel(11.sp, palette.fg), modifier = Modifier.weight(1f))
                BasicText(dateHeader, style = pixel(11.sp, palette.dim))
            }
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
            Spacer(Modifier.height(14.dp))
            BasicText("NO TRACKS HEARD YET — PLAY A RECORD TO PRINT A POSTER", style = pixel(12.sp, palette.dim))
        }
        return
    }

    when (layoutStyle) {
        "gallery" -> {
            // Exhibition Mat Frame Layout
            Column(
                Modifier.fillMaxWidth()
                    .border(1.dp, palette.line)
                    .background(palette.bg)
                    .padding(20.dp),
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .border(1.dp, palette.line)
                        .padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicText("PLATE · ${issueTag.removePrefix("ISSUE ")}", style = pixel(9.sp, palette.dim), modifier = Modifier.weight(1f))
                        BasicText(dateHeader, style = pixel(9.sp, palette.dim))
                    }
                    Spacer(Modifier.height(14.dp))
                    Box(
                        Modifier.fillMaxWidth(0.84f).aspectRatio(1f).border(1.dp, palette.line),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (coverImg != null) {
                            Image(coverImg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = crispFilter)
                        } else {
                            BasicText(song.title.take(1).uppercase(), style = headline(56.sp, palette.dim))
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    BasicText(
                        song.title.uppercase(),
                        style = headline(22.sp, palette.fg).copy(textAlign = TextAlign.Center),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BasicText(
                        song.artist.lowercase(),
                        style = pixel(11.sp, palette.accent).copy(textAlign = TextAlign.Center),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    val specLine = listOfNotNull(
                        bpm?.let { "$it BPM" },
                        camelot,
                        printTag,
                    ).joinToString(" · ")
                    BasicText(specLine, style = pixel(9.sp, palette.dim), modifier = Modifier.padding(top = 6.dp))
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth(0.45f).height(1.dp).background(palette.line))
                    Spacer(Modifier.height(14.dp))
                    if (quote != null) {
                        Column(quoteTapMod, horizontalAlignment = Alignment.CenterHorizontally) {
                            BasicText(
                                "“${quote.words.uppercase()}”",
                                style = headline(17.sp, palette.fg).copy(textAlign = TextAlign.Center),
                            )
                            if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                                BasicText(
                                    quote.translation,
                                    style = pixel(12.sp, palette.fg.copy(alpha = 0.82f)).copy(textAlign = TextAlign.Center),
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        }
                    } else {
                        BasicText(
                            (song.album.ifBlank { "INK ARCHIVE EDITION" }).uppercase(),
                            style = headline(15.sp, palette.dim).copy(textAlign = TextAlign.Center),
                        )
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        BasicText("INK EXHIBITION ARCHIVE", style = pixel(8.sp, palette.dim))
                        BasicText(activePick.sourceTag, style = pixel(8.sp, palette.accent))
                    }
                }
            }
        }

        "obi" -> {
            // Vinyl Sleeve + Vertical Obi Strip Layout
            val obiFg = contrastingOn(palette.accent)
            Row(
                Modifier.fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .border(1.dp, palette.line)
                    .background(palette.bg),
            ) {
                Column(Modifier.weight(1f).padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicText("SIDE A · STEREO", style = pixel(9.sp, palette.accent), modifier = Modifier.weight(1f))
                        BasicText(dateHeader, style = pixel(9.sp, palette.dim))
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth()) {
                        // Subtle vinyl disc arc peeking out on the right behind the cover
                        Canvas(Modifier.fillMaxWidth(0.92f).aspectRatio(1f).align(Alignment.CenterEnd)) {
                            val r = size.minDimension * 0.48f
                            val cx = size.width - r * 0.85f
                            val cy = size.height / 2f
                            drawCircle(Color(0xFF141414), radius = r, center = Offset(cx, cy))
                            drawCircle(palette.fg.copy(alpha = 0.25f), radius = r, center = Offset(cx, cy), style = Stroke(1.5f))
                            drawCircle(palette.fg.copy(alpha = 0.14f), radius = r * 0.72f, center = Offset(cx, cy), style = Stroke(1f))
                            drawCircle(palette.accent, radius = r * 0.24f, center = Offset(cx, cy))
                        }
                        Box(
                            Modifier.fillMaxWidth(0.84f).aspectRatio(1f).border(1.dp, palette.line).background(palette.bg),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (coverImg != null) {
                                Image(coverImg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = crispFilter)
                            } else {
                                BasicText(song.title.take(1).uppercase(), style = headline(48.sp, palette.dim))
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    BasicText(song.title.uppercase(), style = headline(23.sp, palette.fg), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    BasicText(song.artist.lowercase(), style = pixel(11.sp, palette.dim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.height(12.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
                    Spacer(Modifier.height(12.dp))
                    if (quote != null) {
                        Column(quoteTapMod) {
                            BasicText("“${quote.words.uppercase()}”", style = headline(17.sp, palette.fg))
                            if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                                BasicText(quote.translation, style = pixel(12.sp, palette.fg.copy(alpha = 0.84f)), modifier = Modifier.padding(top = 7.dp))
                            }
                        }
                    } else {
                        BasicText(song.album.ifBlank { "INK PRESSINGS" }.uppercase(), style = headline(15.sp, palette.dim))
                    }
                }

                // Right Obi Strip
                Column(
                    Modifier.width(64.dp).fillMaxHeight()
                        .background(palette.accent)
                        .padding(horizontal = 6.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        BasicText("INK", style = headline(13.sp, obiFg), maxLines = 1)
                        BasicText(issueTag.removePrefix("ISSUE "), style = pixel(9.sp, obiFg.copy(alpha = 0.85f)), maxLines = 1)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        bpm?.let {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                BasicText("BPM", style = pixel(7.sp, obiFg.copy(alpha = 0.72f)), maxLines = 1)
                                BasicText("$it", style = headline(12.sp, obiFg), maxLines = 1)
                            }
                        }
                        camelot?.let {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                BasicText("KEY", style = pixel(7.sp, obiFg.copy(alpha = 0.72f)), maxLines = 1)
                                BasicText(it, style = headline(12.sp, obiFg), maxLines = 1)
                            }
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            BasicText("ART", style = pixel(7.sp, obiFg.copy(alpha = 0.72f)), maxLines = 1)
                            BasicText(printTag.take(4), style = pixel(9.sp, obiFg), maxLines = 1)
                        }
                    }
                    // Vertical barcode inside Obi
                    Canvas(Modifier.fillMaxWidth().height(42.dp)) {
                        val bars = 14
                        val step = size.height / bars
                        val seed = song.id.hashCode()
                        for (i in 0 until bars) {
                            val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 11)) and 0x7
                            val bh = (step * (0.30f + (v % 3) * 0.24f)).coerceAtLeast(1.5f)
                            drawRect(obiFg.copy(alpha = if (v > 1) 0.88f else 0.35f), Offset(0f, i * step), Size(size.width, bh))
                        }
                    }
                }
            }
        }

        "ticket" -> {
            // Archival Press Ticket Layout with perforated notches & dotted rules
            Column(
                Modifier.fillMaxWidth()
                    .border(1.dp, palette.line)
                    .background(palette.bg)
                    .padding(18.dp),
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    BasicText("** INK PRESS TICKET **", style = pixel(10.sp, palette.accent))
                    BasicText(issueTag, style = pixel(10.sp, palette.fg))
                }
                Spacer(Modifier.height(8.dp))
                TicketDottedLine(palette.line)
                Spacer(Modifier.height(10.dp))

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.size(104.dp).border(1.dp, palette.line), contentAlignment = Alignment.Center) {
                        if (coverImg != null) {
                            Image(coverImg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = crispFilter)
                        } else {
                            BasicText(song.title.take(1).uppercase(), style = headline(36.sp, palette.dim))
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        TicketSpecRow("TRACK", song.title.uppercase(), palette.fg, palette.dim)
                        TicketSpecRow("ARTIST", song.artist.lowercase(), palette.fg, palette.dim)
                        if (bpm != null || camelot != null) {
                            TicketSpecRow(
                                "SPEC",
                                listOfNotNull(bpm?.let { "${it}BPM" }, camelot, printTag).joinToString(" / "),
                                palette.accent,
                                palette.dim,
                            )
                        }
                        TicketSpecRow("DATE", dateHeader, palette.fg, palette.dim)
                    }
                }

                Spacer(Modifier.height(12.dp))
                TicketDottedLine(palette.line)
                Spacer(Modifier.height(12.dp))

                if (quote != null) {
                    Column(quoteTapMod) {
                        BasicText("“${quote.words.uppercase()}”", style = headline(19.sp, palette.fg))
                        if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                            BasicText(quote.translation, style = pixel(12.sp, palette.fg.copy(alpha = 0.85f)), modifier = Modifier.padding(top = 7.dp))
                        }
                    }
                } else {
                    BasicText(song.album.ifBlank { "ARCHIVE PRESSING" }.uppercase(), style = headline(17.sp, palette.dim))
                }

                Spacer(Modifier.height(14.dp))
                TicketDottedLine(palette.line)
                Spacer(Modifier.height(12.dp))

                PosterBarcode(song.id, palette.fg, Modifier.fillMaxWidth().height(22.dp))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText(activePick.sourceTag, style = pixel(9.sp, palette.dim))
                    BasicText(if (activePick.plays > 0) "${activePick.plays} PLAYS" else song.id.take(8).uppercase(), style = pixel(9.sp, palette.dim))
                }
            }
        }

        else -> {
            // Classic Swiss Internationalist Broadside
            Column(
                Modifier.fillMaxWidth()
                    .border(1.dp, palette.line)
                    .background(palette.bg)
                    .padding(18.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(issueTag, style = pixel(11.sp, palette.fg), modifier = Modifier.weight(1f))
                    BasicText(dateHeader, style = pixel(11.sp, palette.dim))
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
                Spacer(Modifier.height(10.dp))

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(activePick.sourceTag, style = pixel(10.sp, palette.accent), modifier = Modifier.weight(1f))
                    if (activePick.plays > 0) {
                        BasicText("${activePick.plays} PLAYS", style = pixel(10.sp, palette.dim))
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                    Box(
                        Modifier.weight(1f).aspectRatio(1f).border(1.dp, palette.line),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (coverImg != null) {
                            Image(coverImg, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = crispFilter)
                        } else {
                            BasicText(song.title.take(1).uppercase(), style = headline(56.sp, palette.dim))
                        }
                    }
                    Column(Modifier.width(74.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        bpm?.let { BroadsideMetaCell("TEMPO", "$it", palette.fg, palette.dim, palette.line) }
                        camelot?.let { BroadsideMetaCell("KEY", it, palette.fg, palette.dim, palette.line) }
                        BroadsideMetaCell("PRINT", printTag, palette.fg, palette.dim, palette.line)
                    }
                }
                Spacer(Modifier.height(14.dp))
                BasicText(song.title.uppercase(), style = headline(26.sp, palette.fg), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText(song.artist.lowercase(), style = pixel(12.sp, palette.dim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                Spacer(Modifier.height(14.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
                Spacer(Modifier.height(14.dp))

                if (quote != null) {
                    Column(quoteTapMod) {
                        BasicText("“${quote.words.uppercase()}”", style = headline(20.sp, palette.fg))
                        if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                            BasicText(quote.translation, style = pixel(13.sp, palette.fg.copy(alpha = 0.85f)), modifier = Modifier.padding(top = 8.dp))
                        } else if (showTranslation && quote.roman.isNotBlank() && !quote.roman.equals(quote.words, ignoreCase = true)) {
                            BasicText(quote.roman.lowercase(), style = pixel(12.sp, palette.dim), modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                } else {
                    BasicText(
                        if (song.album.isNotBlank()) song.album.uppercase() else "INK RECORDS ARCHIVE EDITION",
                        style = headline(18.sp, palette.dim),
                    )
                }
                Spacer(Modifier.height(16.dp))
                PosterBarcode(song.id, palette.fg, Modifier.fillMaxWidth().height(20.dp))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText("INK RECORDS · DAILY BROADSIDE", style = pixel(9.sp, palette.dim))
                    BasicText(song.id.take(8).uppercase(), style = pixel(9.sp, palette.dim))
                }
            }
        }
    }
}

@Composable
private fun PosterBarcode(seedId: String, fg: Color, modifier: Modifier) {
    Canvas(modifier) {
        val bars = 46
        val step = size.width / bars
        val seed = seedId.hashCode()
        for (i in 0 until bars) {
            val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 13)) and 0x7
            val w = (step * (0.28f + (v % 3) * 0.24f)).coerceAtLeast(1.5f)
            drawRect(fg.copy(alpha = if (v > 1) 0.85f else 0.35f), Offset(i * step, 0f), Size(w, size.height))
        }
    }
}

@Composable
private fun TicketDottedLine(line: Color) {
    Canvas(Modifier.fillMaxWidth().height(2.dp)) {
        drawLine(
            color = line,
            start = Offset(0f, size.height / 2f),
            end = Offset(size.width, size.height / 2f),
            strokeWidth = 1.5.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f),
        )
    }
}

@Composable
private fun TicketSpecRow(label: String, value: String, fg: Color, dim: Color) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicText(label, style = pixel(8.sp, dim), modifier = Modifier.width(52.dp))
        BasicText(value, style = pixel(10.sp, fg), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun BroadsideMetaCell(label: String, value: String, fg: Color, dim: Color, line: Color) {
    Column(Modifier.fillMaxWidth().border(1.dp, line).padding(horizontal = 8.dp, vertical = 6.dp)) {
        BasicText(label, style = pixel(9.sp, dim))
        BasicText(value, style = headline(15.sp, fg), maxLines = 1)
    }
}

private data class BroadsidePick(val song: Song, val plays: Int, val sourceTag: String)

private fun resolveYesterdayPick(liked: List<Song>): BroadsidePick? {
    val all = Heard.all()
    if (all.isEmpty()) return null
    val likedMap = liked.associateBy { it.id }
    val yesterday = localDay(nowMs() - 86_400_000L)
    val yCounts = HashMap<String, Int>()
    val yObj = HashMap<String, JSONObject>()
    val allCounts = HashMap<String, Int>()
    val allObj = HashMap<String, JSONObject>()
    for (o in all) {
        val id = o.optString("id")
        if (id.isEmpty()) continue
        allCounts[id] = (allCounts[id] ?: 0) + 1
        allObj[id] = o
        val at = o.optLong("at")
        if (at > 0L && localDay(at) == yesterday) {
            yCounts[id] = (yCounts[id] ?: 0) + 1
            yObj[id] = o
        }
    }
    val yWinner = yCounts.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { (id, n) ->
        val obj = yObj[id] ?: return@firstNotNullOfOrNull null
        Listening.song(obj, likedMap)?.let { BroadsidePick(it, n, "YESTERDAY'S PICK") }
    }
    if (yWinner != null) return yWinner
    return allCounts.entries.sortedByDescending { it.value }.firstNotNullOfOrNull { (id, n) ->
        val obj = allObj[id] ?: return@firstNotNullOfOrNull null
        Listening.song(obj, likedMap)?.let { BroadsidePick(it, n, "HEAVY ROTATION") }
    }
}

private fun cleanBroadsideLyrics(lines: List<Line>): List<Line> {
    val noise = listOf("作词", "作詞", "作曲", "编曲", "編曲", "制作", "製作", "词/", "曲/", "lyrics by", "produced by", "arranged by", "mixed by")
    return lines.filter { l ->
        val w = l.words.trim()
        w.length >= 2 && noise.none { w.lowercase().contains(it) }
    }
}

private fun bestBroadsideQuoteIndex(lines: List<Line>): Int {
    if (lines.isEmpty()) return 0
    var bestIdx = 0
    var bestScore = Int.MIN_VALUE
    lines.forEachIndexed { idx, l ->
        val len = l.words.trim().length
        var score = if (len < 6) -50 else 0
        if (l.translation.isNotBlank() && !l.translation.equals(l.words, ignoreCase = true)) score += 100
        if (l.roman.isNotBlank() && !l.roman.equals(l.words, ignoreCase = true)) score += 20
        if (len in 14..58) score += 40 else if (len in 8..80) score += 15
        if (score > bestScore) {
            bestScore = score
            bestIdx = idx
        }
    }
    return bestIdx
}

private fun renderBroadsidePoster(
    layoutStyle: String,
    artLook: String,
    palette: PosterPalette,
    song: Song,
    coverImg: ImageBitmap?,
    quote: Line?,
    showTranslation: Boolean,
    sourceTag: String,
    plays: Int,
    bpm: Int?,
    camelot: String?,
    dateHeader: String,
    issueTag: String,
    textMeasurer: TextMeasurer,
): ImageBitmap {
    val w = 1080
    val h = 1920
    val out = ImageBitmap(w, h)
    val bg = palette.bg
    val fg = palette.fg
    val dim = palette.dim
    val line = palette.line
    val accent = palette.accent
    val printTag = artLook.uppercase()
    val crispFilter = if (artLook == "dither" || artLook == "pixels") FilterQuality.None else FilterQuality.Low

    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(out), Size(w.toFloat(), h.toFloat())) {
        drawRect(bg, Offset.Zero, Size(w.toFloat(), h.toFloat()))

        fun drawBoxBorder(x: Float, y: Float, bw: Float, bh: Float, col: Color, stroke: Float = 2f) {
            drawLine(col, Offset(x, y), Offset(x + bw, y), stroke)
            drawLine(col, Offset(x, y + bh), Offset(x + bw, y + bh), stroke)
            drawLine(col, Offset(x, y), Offset(x, y + bh), stroke)
            drawLine(col, Offset(x + bw, y), Offset(x + bw, y + bh), stroke)
        }

        fun drawArtworkAt(ax: Int, ay: Int, side: Int) {
            if (coverImg != null) {
                drawImage(
                    image = coverImg,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(coverImg.width, coverImg.height),
                    dstOffset = IntOffset(ax, ay),
                    dstSize = IntSize(side, side),
                    filterQuality = crispFilter,
                )
            } else {
                drawRect(fg.copy(alpha = 0.08f), Offset(ax.toFloat(), ay.toFloat()), Size(side.toFloat(), side.toFloat()))
            }
            drawBoxBorder(ax.toFloat(), ay.toFloat(), side.toFloat(), side.toFloat(), line, 2f)
        }

        when (layoutStyle) {
            "gallery" -> {
                val mat = 72f
                val innerPad = 56f
                drawBoxBorder(mat, mat, w - mat * 2f, h - mat * 2f, line, 2f)
                val contentX = mat + innerPad
                val contentW = w - contentX * 2f
                var y = mat + innerPad

                val plateM = textMeasurer.measure("PLATE · ${issueTag.removePrefix("ISSUE ")}", pixel(22.sp, dim))
                val dateM = textMeasurer.measure(dateHeader, pixel(22.sp, dim))
                drawText(plateM, topLeft = Offset(contentX, y))
                drawText(dateM, topLeft = Offset(w - contentX - dateM.size.width, y))
                y += maxOf(plateM.size.height, dateM.size.height) + 46f

                val artSide = 740
                val artX = ((w - artSide) / 2f).toInt()
                drawArtworkAt(artX, y.toInt(), artSide)
                y += artSide + 52f

                val titleM = textMeasurer.measure(
                    song.title.uppercase(),
                    headline(56.sp, fg).copy(textAlign = TextAlign.Center),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(minWidth = contentW.toInt(), maxWidth = contentW.toInt()),
                )
                drawText(titleM, topLeft = Offset(contentX, y))
                y += titleM.size.height + 16f

                val artistM = textMeasurer.measure(
                    song.artist.lowercase(),
                    pixel(28.sp, accent).copy(textAlign = TextAlign.Center),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(minWidth = contentW.toInt(), maxWidth = contentW.toInt()),
                )
                drawText(artistM, topLeft = Offset(contentX, y))
                y += artistM.size.height + 18f

                val specText = listOfNotNull(bpm?.let { "$it BPM" }, camelot, printTag).joinToString(" · ")
                val specM = textMeasurer.measure(
                    specText,
                    pixel(22.sp, dim).copy(textAlign = TextAlign.Center),
                    constraints = Constraints(minWidth = contentW.toInt(), maxWidth = contentW.toInt()),
                )
                drawText(specM, topLeft = Offset(contentX, y))
                y += specM.size.height + 38f

                drawRect(line, Offset((w - 340f) / 2f, y), Size(340f, 2f))
                y += 42f

                if (quote != null) {
                    val qM = textMeasurer.measure(
                        "“${quote.words.uppercase()}”",
                        headline(40.sp, fg).copy(textAlign = TextAlign.Center),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(minWidth = contentW.toInt(), maxWidth = contentW.toInt()),
                    )
                    drawText(qM, topLeft = Offset(contentX, y))
                    y += qM.size.height + 20f
                    if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                        val tM = textMeasurer.measure(
                            quote.translation,
                            pixel(28.sp, fg.copy(alpha = 0.84f)).copy(textAlign = TextAlign.Center),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(minWidth = contentW.toInt(), maxWidth = contentW.toInt()),
                        )
                        drawText(tM, topLeft = Offset(contentX, y))
                    }
                }

                val footY = h - mat - innerPad - 26f
                val footL = textMeasurer.measure("INK EXHIBITION ARCHIVE", pixel(20.sp, dim))
                val footR = textMeasurer.measure(sourceTag, pixel(20.sp, accent))
                drawText(footL, topLeft = Offset(contentX, footY))
                drawText(footR, topLeft = Offset(w - contentX - footR.size.width, footY))
            }

            "obi" -> {
                val obiW = 190f
                val obiX = w - obiW
                val obiFg = contrastingOn(accent)
                val pad = 70f
                val mainW = obiX - pad * 2f
                var y = 100f

                val sideM = textMeasurer.measure("SIDE A · STEREO", pixel(22.sp, accent))
                val dateM = textMeasurer.measure(dateHeader, pixel(22.sp, dim))
                drawText(sideM, topLeft = Offset(pad, y))
                drawText(dateM, topLeft = Offset(obiX - pad - dateM.size.width, y))
                y += maxOf(sideM.size.height, dateM.size.height) + 34f

                val artSide = 620
                // Vinyl disc arc peeking out to the right
                val r = artSide * 0.48f
                val cx = pad + artSide * 0.96f
                val cy = y + artSide / 2f
                drawCircle(Color(0xFF141414), radius = r, center = Offset(cx, cy))
                drawCircle(fg.copy(alpha = 0.25f), radius = r, center = Offset(cx, cy), style = Stroke(3f))
                drawCircle(fg.copy(alpha = 0.14f), radius = r * 0.72f, center = Offset(cx, cy), style = Stroke(2f))
                drawCircle(accent, radius = r * 0.24f, center = Offset(cx, cy))

                drawRect(bg, Offset(pad, y), Size(artSide.toFloat(), artSide.toFloat()))
                drawArtworkAt(pad.toInt(), y.toInt(), artSide)
                y += artSide + 54f

                val titleM = textMeasurer.measure(
                    song.title.uppercase(),
                    headline(58.sp, fg),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = mainW.toInt()),
                )
                drawText(titleM, topLeft = Offset(pad, y))
                y += titleM.size.height + 14f

                val artistM = textMeasurer.measure(
                    song.artist.lowercase(),
                    pixel(28.sp, dim),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = mainW.toInt()),
                )
                drawText(artistM, topLeft = Offset(pad, y))
                y += artistM.size.height + 36f

                drawRect(line, Offset(pad, y), Size(mainW, 2f))
                y += 40f

                if (quote != null) {
                    val qM = textMeasurer.measure(
                        "“${quote.words.uppercase()}”",
                        headline(44.sp, fg),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = mainW.toInt()),
                    )
                    drawText(qM, topLeft = Offset(pad, y))
                    y += qM.size.height + 22f
                    if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                        val tM = textMeasurer.measure(
                            quote.translation,
                            pixel(30.sp, fg.copy(alpha = 0.85f)),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = mainW.toInt()),
                        )
                        drawText(tM, topLeft = Offset(pad, y))
                    }
                }

                // Right Obi Strip
                drawRect(accent, Offset(obiX, 0f), Size(obiW, h.toFloat()))
                val inkTitle = textMeasurer.measure("INK", headline(36.sp, obiFg))
                drawText(inkTitle, topLeft = Offset(obiX + (obiW - inkTitle.size.width) / 2f, 100f))
                val issueM = textMeasurer.measure(issueTag.removePrefix("ISSUE "), pixel(22.sp, obiFg.copy(alpha = 0.85f)))
                drawText(issueM, topLeft = Offset(obiX + (obiW - issueM.size.width) / 2f, 152f))

                var obiY = 640f
                listOfNotNull(
                    bpm?.let { "BPM" to "$it" },
                    camelot?.let { "KEY" to it },
                    "ART" to printTag.take(5),
                ).forEach { (lbl, valStr) ->
                    val lm = textMeasurer.measure(lbl, pixel(18.sp, obiFg.copy(alpha = 0.72f)))
                    val vm = textMeasurer.measure(valStr, headline(32.sp, obiFg))
                    drawText(lm, topLeft = Offset(obiX + (obiW - lm.size.width) / 2f, obiY))
                    drawText(vm, topLeft = Offset(obiX + (obiW - vm.size.width) / 2f, obiY + lm.size.height + 6f))
                    obiY += lm.size.height + vm.size.height + 56f
                }

                // Vertical Obi Barcode
                val barTop = h - 280f
                val bars = 18
                val step = 180f / bars
                val seed = song.id.hashCode()
                for (i in 0 until bars) {
                    val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 11)) and 0x7
                    val bh = (step * (0.30f + (v % 3) * 0.24f)).coerceAtLeast(3f)
                    drawRect(obiFg.copy(alpha = if (v > 1) 0.88f else 0.35f), Offset(obiX + 26f, barTop + i * step), Size(obiW - 52f, bh))
                }
            }

            "ticket" -> {
                val pad = 84f
                val innerW = w - pad * 2f
                var y = 110f

                val hL = textMeasurer.measure("** INK PRESS TICKET **", pixel(24.sp, accent))
                val hR = textMeasurer.measure(issueTag, pixel(24.sp, fg))
                drawText(hL, topLeft = Offset(pad, y))
                drawText(hR, topLeft = Offset(w - pad - hR.size.width, y))
                y += maxOf(hL.size.height, hR.size.height) + 28f

                val dash = PathEffect.dashPathEffect(floatArrayOf(12f, 16f), 0f)
                drawLine(line, Offset(pad, y), Offset(w - pad, y), 3f, pathEffect = dash)
                y += 38f

                val artSide = 360
                drawArtworkAt(pad.toInt(), y.toInt(), artSide)

                val specX = pad + artSide + 36f
                val specW = (w - pad - specX).toInt().coerceAtLeast(180)
                var sy = y
                listOfNotNull(
                    "TRACK" to song.title.uppercase(),
                    "ARTIST" to song.artist.lowercase(),
                    "SPEC" to listOfNotNull(bpm?.let { "${it}BPM" }, camelot, printTag).joinToString(" / "),
                    "DATE" to dateHeader,
                ).forEach { (k, v) ->
                    val km = textMeasurer.measure(k, pixel(20.sp, dim))
                    val vm = textMeasurer.measure(
                        v,
                        pixel(24.sp, if (k == "SPEC") accent else fg),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = specW - 120),
                    )
                    drawText(km, topLeft = Offset(specX, sy))
                    drawText(vm, topLeft = Offset(specX + 120f, sy))
                    sy += maxOf(km.size.height, vm.size.height) + 24f
                }

                y += artSide + 44f
                drawLine(line, Offset(pad, y), Offset(w - pad, y), 3f, pathEffect = dash)
                y += 46f

                if (quote != null) {
                    val qM = textMeasurer.measure(
                        "“${quote.words.uppercase()}”",
                        headline(48.sp, fg),
                        maxLines = 5,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = innerW.toInt()),
                    )
                    drawText(qM, topLeft = Offset(pad, y))
                    y += qM.size.height + 24f
                    if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                        val tM = textMeasurer.measure(
                            quote.translation,
                            pixel(32.sp, fg.copy(alpha = 0.86f)),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = innerW.toInt()),
                        )
                        drawText(tM, topLeft = Offset(pad, y))
                    }
                }

                val footDashY = h - 250f
                drawLine(line, Offset(pad, footDashY), Offset(w - pad, footDashY), 3f, pathEffect = dash)

                val barY = h - 200f
                val bars = 56
                val step = innerW / bars
                val seed = song.id.hashCode()
                for (i in 0 until bars) {
                    val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 13)) and 0x7
                    val bw = (step * (0.28f + (v % 3) * 0.24f)).coerceAtLeast(3f)
                    drawRect(fg.copy(alpha = if (v > 1) 0.88f else 0.35f), Offset(pad + i * step, barY), Size(bw, 64f))
                }
                val footL = textMeasurer.measure(sourceTag, pixel(20.sp, dim))
                val footR = textMeasurer.measure(if (plays > 0) "$plays PLAYS" else song.id.take(10).uppercase(), pixel(20.sp, dim))
                drawText(footL, topLeft = Offset(pad, barY + 82f))
                drawText(footR, topLeft = Offset(w - pad - footR.size.width, barY + 82f))
            }

            else -> {
                // Classic Swiss Broadside
                val pad = 84f
                val innerW = w - pad * 2f
                var y = 110f

                val issueM = textMeasurer.measure(issueTag, pixel(26.sp, fg))
                val dateM = textMeasurer.measure(dateHeader, pixel(26.sp, dim))
                drawText(issueM, topLeft = Offset(pad, y))
                drawText(dateM, topLeft = Offset(w - pad - dateM.size.width, y))
                y += maxOf(issueM.size.height, dateM.size.height) + 24f
                drawRect(line, Offset(pad, y), Size(innerW, 2f))
                y += 28f

                val tagM = textMeasurer.measure(if (plays > 0) "$sourceTag · $plays PLAYS" else sourceTag, pixel(22.sp, accent))
                drawText(tagM, topLeft = Offset(pad, y))
                y += tagM.size.height + 28f

                val artSide = 700
                drawArtworkAt(pad.toInt(), y.toInt(), artSide)

                val metaX = pad + artSide + 28f
                val metaW = (w - pad - metaX).toInt().coerceAtLeast(120)
                var metaY = y
                listOfNotNull(
                    bpm?.let { "TEMPO" to "$it" },
                    camelot?.let { "KEY" to it },
                    "PRINT" to printTag,
                ).forEach { (lbl, v) ->
                    val lM = textMeasurer.measure(lbl, pixel(20.sp, dim), constraints = Constraints(maxWidth = metaW - 24))
                    val vM = textMeasurer.measure(v, headline(32.sp, fg), maxLines = 1, constraints = Constraints(maxWidth = metaW - 24))
                    val cellH = lM.size.height + vM.size.height + 34f
                    drawBoxBorder(metaX, metaY, metaW.toFloat(), cellH, line, 2f)
                    drawText(lM, topLeft = Offset(metaX + 14f, metaY + 14f))
                    drawText(vM, topLeft = Offset(metaX + 14f, metaY + 18f + lM.size.height))
                    metaY += cellH + 20f
                }
                y += artSide + 46f

                val titleM = textMeasurer.measure(
                    song.title.uppercase(),
                    headline(62.sp, fg),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = innerW.toInt()),
                )
                drawText(titleM, topLeft = Offset(pad, y))
                y += titleM.size.height + 12f
                val artistM = textMeasurer.measure(
                    song.artist.lowercase(),
                    pixel(28.sp, dim),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = innerW.toInt()),
                )
                drawText(artistM, topLeft = Offset(pad, y))
                y += artistM.size.height + 36f
                drawRect(line, Offset(pad, y), Size(innerW, 2f))
                y += 42f

                if (quote != null) {
                    val qM = textMeasurer.measure(
                        "“${quote.words.uppercase()}”",
                        headline(46.sp, fg),
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        constraints = Constraints(maxWidth = innerW.toInt()),
                    )
                    drawText(qM, topLeft = Offset(pad, y))
                    y += qM.size.height + 24f
                    if (showTranslation && quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                        val tM = textMeasurer.measure(
                            quote.translation,
                            pixel(32.sp, fg.copy(alpha = 0.86f)),
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = innerW.toInt()),
                        )
                        drawText(tM, topLeft = Offset(pad, y))
                    } else if (showTranslation && quote.roman.isNotBlank() && !quote.roman.equals(quote.words, ignoreCase = true)) {
                        val rM = textMeasurer.measure(
                            quote.roman.lowercase(),
                            pixel(26.sp, dim),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            constraints = Constraints(maxWidth = innerW.toInt()),
                        )
                        drawText(rM, topLeft = Offset(pad, y))
                    }
                }

                val barY = h - 180f
                val bars = 56
                val step = innerW / bars
                val seed = song.id.hashCode()
                for (i in 0 until bars) {
                    val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 13)) and 0x7
                    val bw = (step * (0.28f + (v % 3) * 0.24f)).coerceAtLeast(3f)
                    drawRect(fg.copy(alpha = if (v > 1) 0.88f else 0.35f), Offset(pad + i * step, barY), Size(bw, 56f))
                }
                val footL = textMeasurer.measure("INK RECORDS · DAILY BROADSIDE", pixel(20.sp, dim))
                val footR = textMeasurer.measure(song.id.take(10).uppercase(), pixel(20.sp, dim))
                drawText(footL, topLeft = Offset(pad, barY + 72f))
                drawText(footR, topLeft = Offset(w - pad - footR.size.width, barY + 72f))
            }
        }
    }
    return out
}

/**
 * Global pixel-styled context menu for songs long-pressed from Home, Playlists, Albums, Search, or History.
 * Gives instant access to `PLAY NEXT (UP NEXT)`, `ADD TO UP NEXT`, `PLAY NOW`, `MIX RADIO`, `ADD TO LIST`,
 * `LOVE`, `KEEP OFFLINE`, `OPEN ALBUM`, and `OPEN ARTIST`.
 */
object SongMenu {
    data class Entry(
        val song: Song,
        val extraLabel: String? = null,
        val onExtra: (() -> Unit)? = null,
    )

    val current = MutableStateFlow<Entry?>(null)
    val toast = MutableStateFlow<String?>(null)

    fun open(song: Song, extraLabel: String? = null, onExtra: (() -> Unit)? = null) {
        current.value = Entry(song, extraLabel, onExtra)
    }

    fun close() {
        current.value = null
    }

    fun flash(message: String) {
        toast.value = message
    }
}

@Composable
fun SongMenuOverlay() {
    val entry by SongMenu.current.collectAsState()
    val toastMsg by SongMenu.toast.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val keptSet by Offline.kept.collectAsState()
    val keepingSet by Offline.keeping.collectAsState()
    val sets by HereLists.all.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    val haptic = LocalHapticFeedback.current

    var listPickerOpen by remember(entry?.song?.id) { mutableStateOf(false) }
    var newListName by remember(entry?.song?.id) { mutableStateOf("") }

    LaunchedEffect(toastMsg) {
        if (toastMsg != null) {
            delay(1800)
            SongMenu.toast.value = null
        }
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = entry != null,
            enter = fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            val e = entry ?: return@AnimatedVisibility
            val s = e.song
            val sig = sigs[s.id]
            val isLoved = Loved.isLoved(s, lovedIds)
            val isKept = Offline.isKept(s, keptSet)
            val isKeeping = Offline.isKeeping(s, keepingSet)
            val canMix = s.kind != "station" && s.kind != "episode"

            Box(
                Modifier
                    .fillMaxSize()
                    .background(Ink.black.copy(alpha = 0.76f))
                    .clickable(remember { MutableInteractionSource() }, indication = null) { SongMenu.close() }
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .widthIn(min = 276.dp, max = 356.dp)
                        .fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, indication = null) {}
                        .background(Ink.black)
                        .border(1.dp, Ink.line),
                ) {
                    // 4-corner pixel aiming brackets [ ]
                    Canvas(Modifier.matchParentSize()) {
                        val arm = 8.dp.toPx()
                        val st = 1.5.dp.toPx()
                        val w = size.width
                        val h = size.height
                        val col = Ink.ink
                        drawRect(col, Offset(0f, 0f), Size(arm, st))
                        drawRect(col, Offset(0f, 0f), Size(st, arm))
                        drawRect(col, Offset(w - arm, 0f), Size(arm, st))
                        drawRect(col, Offset(w - st, 0f), Size(st, arm))
                        drawRect(col, Offset(0f, h - st), Size(arm, st))
                        drawRect(col, Offset(0f, h - arm), Size(st, arm))
                        drawRect(col, Offset(w - arm, h - st), Size(arm, st))
                        drawRect(col, Offset(w - st, h - arm), Size(st, arm))
                    }

                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        // Song pixel header card
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Ink.plate.copy(alpha = 0.48f))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(40.dp).border(1.dp, Ink.line)) {
                                Cover(s.cover, 160, s.title, Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(
                                    s.title.uppercase(),
                                    style = headline(15.sp, Ink.ink),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val meta = buildString {
                                    append(s.artist.ifBlank { "unknown artist" }.lowercase())
                                    if (s.duration > 0L) append(" · ${clock(s.duration)}")
                                    if (sig != null && (sig.bpm > 0 || sig.camelot != null)) {
                                        val b = listOfNotNull(sig.bpm.takeIf { it > 0 }?.toString(), sig.camelot).joinToString(" ")
                                        if (b.isNotEmpty()) append(" · $b")
                                    }
                                }
                                BasicText(
                                    meta,
                                    style = pixel(11.sp, Ink.mid),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Pixel(CLOSE, "close", Ink.mid, cell = 2.dp) { SongMenu.close() }
                        }

                        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))

                        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
                            PixelMenuAction(
                                icon = NEXT,
                                label = "PLAY NEXT (UP NEXT)",
                                hint = "FIRST",
                                highlight = true,
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                Sound.playNext(s)
                                SongMenu.flash("QUEUED UP NEXT · ${s.title.uppercase()}")
                                SongMenu.close()
                            }

                            PixelMenuAction(
                                icon = PX_NOTE,
                                label = "ADD TO UP NEXT",
                                hint = "END",
                            ) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                Sound.add(s)
                                SongMenu.flash("ADDED TO UP NEXT · ${s.title.uppercase()}")
                                SongMenu.close()
                            }

                            PixelMenuAction(
                                icon = PLAY,
                                label = "PLAY NOW",
                            ) {
                                Sound.play(listOf(s), 0)
                                SongMenu.close()
                            }

                            if (canMix) {
                                PixelMenuAction(
                                    icon = SHUFFLE,
                                    label = "START MIX RADIO",
                                    hint = "BPM+KEY",
                                ) {
                                    Sound.playMixRadio(s)
                                    SongMenu.flash("MIX RADIO · ${s.title.uppercase()}")
                                    SongMenu.close()
                                }

                                PixelMenuAction(
                                    icon = PX_VIDEO,
                                    label = "WATCH OFFICIAL MV",
                                    hint = "MV",
                                ) {
                                    SongMenu.close()
                                    Pages.mvSong = s
                                }

                                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Ink.line))

                                PixelMenuAction(
                                    icon = PX_TAPE,
                                    label = if (listPickerOpen) "ADD TO LIST  [-]" else "ADD TO LIST  [+]",
                                    hint = if (sets.isNotEmpty()) "${sets.size}" else null,
                                ) {
                                    listPickerOpen = !listPickerOpen
                                }

                                AnimatedVisibility(visible = listPickerOpen) {
                                    Column(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(start = 18.dp, bottom = 8.dp, top = 2.dp)
                                            .border(1.dp, Ink.line)
                                            .background(Ink.plate.copy(alpha = 0.25f))
                                            .padding(horizontal = 10.dp, vertical = 8.dp),
                                    ) {
                                        if (sets.isEmpty()) {
                                            BasicText("no local lists yet", style = pixel(11.sp, Ink.dim))
                                            Spacer(Modifier.height(6.dp))
                                        } else {
                                            sets.forEach { list ->
                                                val already = list.songs.any { it.id == s.id }
                                                Row(
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                                            HereLists.add(list.id, listOf(s))
                                                            SongMenu.flash("SAVED TO ${list.name.uppercase()}")
                                                            SongMenu.close()
                                                        })
                                                        .padding(vertical = 6.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    Sprite(PX_CURSOR, if (already) Ink.dim else Ink.ink, 1.dp)
                                                    Spacer(Modifier.width(8.dp))
                                                    BasicText(
                                                        list.name.uppercase(),
                                                        style = pixel(11.sp, if (already) Ink.mid else Ink.ink),
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                    BasicText(
                                                        if (already) "IN LIST" else "${list.songs.size}",
                                                        style = pixel(10.sp, Ink.dim),
                                                    )
                                                }
                                            }
                                            Spacer(Modifier.height(4.dp))
                                        }
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .border(1.dp, Ink.line)
                                                .background(Ink.black)
                                                .padding(horizontal = 8.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            BasicTextField(
                                                value = newListName,
                                                onValueChange = { newListName = it },
                                                singleLine = true,
                                                textStyle = pixel(11.sp, Ink.ink),
                                                cursorBrush = SolidColor(Ink.ink),
                                                modifier = Modifier.weight(1f),
                                                decorationBox = { inner ->
                                                    Box {
                                                        if (newListName.isEmpty()) BasicText("+ new list name...", style = pixel(11.sp, Ink.dim))
                                                        inner()
                                                    }
                                                },
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Word("CREATE", pixel(10.sp, Ink.ink), touch = 4.dp) {
                                                val made = HereLists.make(newListName.ifBlank { s.title }, listOf(s))
                                                SongMenu.flash("CREATED ${made.name.uppercase()}")
                                                SongMenu.close()
                                            }
                                        }
                                    }
                                }
                            }

                            if (s.kind == "youtube" || s.kind == "server") {
                                PixelMenuAction(
                                    icon = PX_HEART,
                                    label = if (isLoved) "UNLOVE" else "LOVE",
                                    tint = if (isLoved) RED else Ink.ink,
                                ) {
                                    Loved.toggle(s)
                                    SongMenu.flash(if (isLoved) "REMOVED FROM LOVED" else "LOVED · ${s.title.uppercase()}")
                                    SongMenu.close()
                                }
                            }

                            if (Offline.keepable(s)) {
                                val offLabel = when {
                                    isKept -> "REMOVE OFFLINE"
                                    isKeeping -> "CANCEL OFFLINE"
                                    else -> "KEEP OFFLINE"
                                }
                                PixelMenuAction(
                                    icon = PX_DISC,
                                    label = offLabel,
                                ) {
                                    if (isKept || isKeeping) {
                                        Offline.remove(listOf(s.id))
                                        SongMenu.flash("REMOVED OFFLINE")
                                    } else {
                                        Offline.keep(listOf(s))
                                        SongMenu.flash("KEEPING OFFLINE")
                                    }
                                    SongMenu.close()
                                }
                            }

                            if ((s.albumId.isNotBlank() && s.kind != "episode") || s.artist.isNotBlank()) {
                                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Ink.line))
                            }

                            if (s.albumId.isNotBlank() && s.kind != "episode") {
                                PixelMenuAction(
                                    icon = PX_DISC,
                                    label = "OPEN ALBUM",
                                    tint = Ink.mid,
                                ) {
                                    SongMenu.close()
                                    Pages.open(Page.Record(Album(s.albumId, s.album, s.artist, s.cover, 0, youtube = s.kind == "youtube")))
                                }
                            }

                            if (s.artist.isNotBlank() && s.kind != "station") {
                                PixelMenuAction(
                                    icon = PX_SPARK,
                                    label = "OPEN ARTIST",
                                    tint = Ink.mid,
                                ) {
                                    SongMenu.close()
                                    Pages.open(Page.Artist(s.artist.substringBefore(", ")))
                                }
                            }

                            if (e.extraLabel != null && e.onExtra != null) {
                                Box(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(1.dp).background(Ink.line))
                                PixelMenuAction(
                                    icon = CLOSE,
                                    label = e.extraLabel.uppercase(),
                                    tint = RED,
                                ) {
                                    e.onExtra.invoke()
                                    SongMenu.close()
                                }
                            }
                        }
                    }
                }
            }
        }

        // Bottom pixel feedback toast
        AnimatedVisibility(
            visible = toastMsg != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 24.dp, vertical = 92.dp),
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it / 2 } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it / 2 } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            val msg = toastMsg ?: return@AnimatedVisibility
            Row(
                Modifier
                    .background(Ink.black)
                    .border(1.dp, Ink.ink)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Sprite(PX_NOTE, Ink.ink, 1.5.dp)
                Spacer(Modifier.width(8.dp))
                BasicText(msg, style = pixel(11.sp, Ink.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun PixelMenuAction(
    icon: List<String>,
    label: String,
    hint: String? = null,
    tint: Color = Ink.ink,
    highlight: Boolean = false,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (highlight) Modifier.background(Ink.plate.copy(alpha = 0.22f)) else Modifier)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onClick))
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(20.dp), contentAlignment = Alignment.CenterStart) {
            Sprite(icon, tint, 1.5.dp)
        }
        Spacer(Modifier.width(8.dp))
        BasicText(
            label,
            style = pixel(12.sp, tint),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (hint != null) {
            Spacer(Modifier.width(8.dp))
            BasicText(hint, style = pixel(10.sp, Ink.dim))
        }
    }
}

