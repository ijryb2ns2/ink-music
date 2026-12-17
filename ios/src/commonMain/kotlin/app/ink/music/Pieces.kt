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
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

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
