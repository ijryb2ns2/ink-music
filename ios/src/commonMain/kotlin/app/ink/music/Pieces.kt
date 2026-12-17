package app.ink.music

// From ink (the launcher): the marquee, the word you press, the coverless sleeve. Kept as ink has
// them, so the two read as one family.

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.graphicsLayer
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
 * Swiss Internationalist Daily Lyric Broadside poster for yesterday's top replayed song (or the playing song).
 * Supports Ink Black / Archival Paper inversion, Dither cover toggle, quote cycling, and 1080x1920 PNG Photos export.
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
            curateBroadsideQuotes(withTrans)
        }
    }
    var quoteIdx by remember(song?.id) { mutableIntStateOf(0) }
    var invert by remember { mutableStateOf(false) }
    var dither by remember { mutableStateOf(true) }
    var saveNote by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val textMeasurer = rememberTextMeasurer()
    val haptic = LocalHapticFeedback.current

    val art = song?.let { rememberCover(it.cover, 1200) }
    val ditheredArt by produceState<ImageBitmap?>(null, art, dither) {
        val a = art ?: run { value = null; return@produceState }
        value = if (!dither) a.image else Here.off { Looks.draw(a.image, Look.DITHER, a.accent, 680f, 1f) } ?: a.image
    }
    val rawSig = song?.let { sigs[it.id.removePrefix("y").removePrefix("n")] }
    val quote = quotes.getOrNull(if (quotes.isEmpty()) 0 else quoteIdx % quotes.size)
    val bg = if (invert) Ink.ink else Ink.black
    val fg = if (invert) Ink.black else Ink.ink
    val dim = if (invert) Ink.black.copy(alpha = 0.55f) else Ink.mid
    val line = if (invert) Ink.black.copy(alpha = 0.22f) else Ink.line
    val accent = art?.accent ?: fg
    val dateHeader = remember {
        val d = localNow().date
        "${d.day.toString().padStart(2, '0')} · ${d.month.name.take(3)} · ${d.year}"
    }
    val issueTag = remember { "ISSUE #${Moment.issue().toString().padStart(3, '0')}" }

    Box(
        Modifier.fillMaxSize()
            .background(Ink.black.copy(alpha = 0.88f))
            .clickable(remember { MutableInteractionSource() }, indication = null) { onClose() }
            .windowInsetsPadding(WindowInsets.safeDrawing),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 390.dp).fillMaxWidth(0.90f)
                .heightIn(max = 680.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) {},
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .border(1.dp, line)
                    .background(bg)
                    .padding(18.dp),
            ) {
                // Swiss Internationalist top masthead
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BasicText(issueTag, style = pixel(11.sp, fg), modifier = Modifier.weight(1f))
                    BasicText(dateHeader, style = pixel(11.sp, dim))
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(line))
                Spacer(Modifier.height(10.dp))

                if (song == null) {
                    BasicText("NO TRACKS HEARD YET — PLAY A RECORD TO PRINT A POSTER", style = pixel(12.sp, dim))
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicText(activePick.sourceTag, style = pixel(10.sp, accent), modifier = Modifier.weight(1f))
                        if (activePick.plays > 0) {
                            BasicText("${activePick.plays} PLAYS", style = pixel(10.sp, dim))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
                        Box(
                            Modifier.weight(1f).aspectRatio(1f).border(1.dp, line),
                            contentAlignment = Alignment.Center,
                        ) {
                            val img = ditheredArt ?: art?.image
                            if (img != null) {
                                Image(
                                    img,
                                    null,
                                    Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                    filterQuality = if (dither) FilterQuality.None else FilterQuality.Low,
                                )
                            } else {
                                BasicText(song.title.take(1).uppercase(), style = headline(56.sp, dim))
                            }
                        }
                        Column(Modifier.width(74.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            rawSig?.bpm?.takeIf { it > 0 }?.let { bpm ->
                                BroadsideMetaCell("TEMPO", "$bpm", fg, dim, line)
                            }
                            rawSig?.camelot?.let { key ->
                                BroadsideMetaCell("KEY", key, fg, dim, line)
                            }
                            BroadsideMetaCell("PRINT", if (dither) "DITHER" else "CLEAR", fg, dim, line)
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    BasicText(song.title.uppercase(), style = headline(26.sp, fg), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    BasicText(song.artist.lowercase(), style = pixel(12.sp, dim), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    Spacer(Modifier.height(14.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(line))
                    Spacer(Modifier.height(14.dp))

                    if (quote != null) {
                        BasicText("“${quote.words.uppercase()}”", style = headline(20.sp, fg))
                        if (quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                            BasicText(quote.translation, style = pixel(13.sp, fg.copy(alpha = 0.85f)), modifier = Modifier.padding(top = 8.dp))
                        } else if (quote.roman.isNotBlank() && !quote.roman.equals(quote.words, ignoreCase = true)) {
                            BasicText(quote.roman.lowercase(), style = pixel(12.sp, dim), modifier = Modifier.padding(top = 8.dp))
                        }
                    } else {
                        BasicText(
                            if (song.album.isNotBlank()) song.album.uppercase() else "INK RECORDS ARCHIVE EDITION",
                            style = headline(18.sp, dim),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    // Deterministic pixel barcode
                    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                        val bars = 46
                        val step = size.width / bars
                        val seed = song.id.hashCode()
                        for (i in 0 until bars) {
                            val v = ((seed xor (i * 2654435761L).toInt()) ushr (i % 13)) and 0x7
                            val w = (step * (0.28f + (v % 3) * 0.24f)).coerceAtLeast(1.5f)
                            drawRect(fg.copy(alpha = if (v > 1) 0.85f else 0.35f), Offset(i * step, 0f), Size(w, size.height))
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        BasicText("INK RECORDS · DAILY BROADSIDE", style = pixel(9.sp, dim))
                        BasicText(song.id.take(8).uppercase(), style = pixel(9.sp, dim))
                    }
                }
            }

            // Control strip below the poster
            Spacer(Modifier.height(10.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                        bg = bg,
                                        fg = fg,
                                        dim = dim,
                                        line = line,
                                        accent = accent,
                                        song = song,
                                        coverImg = ditheredArt ?: art?.image,
                                        quote = quote,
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
                    if (quotes.size > 1) {
                        Word("NEXT QUOTE", pixel(11.sp, Ink.ink), touch = 6.dp) {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            quoteIdx = (quoteIdx + 1) % quotes.size
                            saveNote = null
                        }
                    }
                    Word(if (invert) "INK BLACK" else "PAPER", pixel(11.sp, Ink.mid), touch = 6.dp) { invert = !invert; saveNote = null }
                    Word(if (dither) "CLEAR ART" else "DITHER", pixel(11.sp, Ink.mid), touch = 6.dp) { dither = !dither; saveNote = null }
                    val altSong = initialSong ?: now?.song
                    if (altSong != null && picked?.song != null && altSong.id != picked?.song?.id) {
                        Word(if (useNow) "YESTERDAY" else "NOW", pixel(11.sp, Ink.mid), touch = 6.dp) { useNow = !useNow; saveNote = null }
                    }
                }
                Word("CLOSE", pixel(11.sp, Ink.ink), touch = 6.dp, onClick = onClose)
            }
            saveNote?.let {
                BasicText(it, style = pixel(10.sp, Ink.ink), modifier = Modifier.padding(top = 6.dp))
            }
        }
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

private fun curateBroadsideQuotes(lines: List<Line>): List<Line> {
    val noise = listOf("作词", "作詞", "作曲", "编曲", "編曲", "制作", "製作", "词/", "曲/", "lyrics by", "produced by", "arranged by", "mixed by")
    val cleaned = lines.filter { l ->
        val w = l.words.trim()
        w.length >= 6 && noise.none { w.lowercase().contains(it) }
    }
    if (cleaned.isEmpty()) return emptyList()
    return cleaned.sortedByDescending { l ->
        var score = 0
        if (l.translation.isNotBlank() && !l.translation.equals(l.words, ignoreCase = true)) score += 100
        if (l.roman.isNotBlank() && !l.roman.equals(l.words, ignoreCase = true)) score += 20
        val len = l.words.trim().length
        if (len in 14..58) score += 40 else if (len in 8..80) score += 15
        score
    }.take(16)
}

private fun renderBroadsidePoster(
    bg: Color,
    fg: Color,
    dim: Color,
    line: Color,
    accent: Color,
    song: Song,
    coverImg: ImageBitmap?,
    quote: Line?,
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
    val pad = 84f
    val innerW = w - pad * 2f
    val out = ImageBitmap(w, h)
    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(out), Size(w.toFloat(), h.toFloat())) {
        drawRect(bg, Offset.Zero, Size(w.toFloat(), h.toFloat()))
        var y = 110f

        // Header bar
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

        // Artwork + side catalog rail
        val artSide = 700
        val artX = pad.toInt()
        val artY = y.toInt()
        if (coverImg != null) {
            drawImage(
                image = coverImg,
                srcOffset = IntOffset.Zero,
                srcSize = IntSize(coverImg.width, coverImg.height),
                dstOffset = IntOffset(artX, artY),
                dstSize = IntSize(artSide, artSide),
                filterQuality = FilterQuality.None,
            )
        } else {
            drawRect(fg.copy(alpha = 0.08f), Offset(artX.toFloat(), artY.toFloat()), Size(artSide.toFloat(), artSide.toFloat()))
        }
        // Border around art
        drawLine(line, Offset(artX.toFloat(), artY.toFloat()), Offset(artX + artSide.toFloat(), artY.toFloat()), 2f)
        drawLine(line, Offset(artX.toFloat(), artY + artSide.toFloat()), Offset(artX + artSide.toFloat(), artY + artSide.toFloat()), 2f)
        drawLine(line, Offset(artX.toFloat(), artY.toFloat()), Offset(artX.toFloat(), artY + artSide.toFloat()), 2f)
        drawLine(line, Offset(artX + artSide.toFloat(), artY.toFloat()), Offset(artX + artSide.toFloat(), artY + artSide.toFloat()), 2f)

        val metaX = pad + artSide + 28f
        val metaW = (w - pad - metaX).toInt().coerceAtLeast(120)
        var metaY = y
        listOfNotNull(
            bpm?.let { "TEMPO" to "$it" },
            camelot?.let { "KEY" to it },
            "FORMAT" to "ARCHIVE",
        ).forEach { (lbl, v) ->
            val lM = textMeasurer.measure(lbl, pixel(20.sp, dim), constraints = Constraints(maxWidth = metaW - 24))
            val vM = textMeasurer.measure(v, headline(36.sp, fg), maxLines = 1, constraints = Constraints(maxWidth = metaW - 24))
            val cellH = lM.size.height + vM.size.height + 34f
            drawLine(line, Offset(metaX, metaY), Offset(metaX + metaW, metaY), 2f)
            drawLine(line, Offset(metaX, metaY + cellH), Offset(metaX + metaW, metaY + cellH), 2f)
            drawLine(line, Offset(metaX, metaY), Offset(metaX, metaY + cellH), 2f)
            drawLine(line, Offset(metaX + metaW, metaY), Offset(metaX + metaW, metaY + cellH), 2f)
            drawText(lM, topLeft = Offset(metaX + 14f, metaY + 14f))
            drawText(vM, topLeft = Offset(metaX + 14f, metaY + 18f + lM.size.height))
            metaY += cellH + 20f
        }
        y += artSide + 46f

        // Title & artist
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

        // Featured bilingual lyric quote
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
            if (quote.translation.isNotBlank() && !quote.translation.equals(quote.words, ignoreCase = true)) {
                val tM = textMeasurer.measure(
                    quote.translation,
                    pixel(32.sp, fg.copy(alpha = 0.86f)),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    constraints = Constraints(maxWidth = innerW.toInt()),
                )
                drawText(tM, topLeft = Offset(pad, y))
            } else if (quote.roman.isNotBlank() && !quote.roman.equals(quote.words, ignoreCase = true)) {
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

        // Footer barcode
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
    return out
}

