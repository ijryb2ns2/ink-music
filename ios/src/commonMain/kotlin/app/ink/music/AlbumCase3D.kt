package app.ink.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin

private fun wrapSignedDeg(d: Float): Float {
    var v = ((d % 360f) + 360f) % 360f
    if (v >= 180f) v -= 360f
    return v
}

/**
 * 4-face touch-rotatable 3D physical album case (Jewel Case + Japanese OBI + Back Tracklist + Spinning Disc).
 * - Face 0 (0°):   Front cover with translucent jewel-case ribbed hinge + dynamic acrylic sheen (+ AutoMix fade)
 * - Face 1 (90°):  Collector's side spine + OBI strip (catalog, quality, BPM, Camelot key, LUFS)
 * - Face 2 (180°): Back cover insert with interactive album tracklist (tap any track to play)
 * - Face 3 (270°): Open tray with live 33⅓ RPM spinning disc & center label
 */
@Composable
fun AlbumCase3D(
    t: Now,
    side: Dp,
    cover: Art?,
    styledCover: Pair<ImageBitmap, Boolean>?,
    late: Boolean,
    mixing: Automix.Mixing?,
    mixThrough: State<Float?>,
    prevCover: Art?,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current.density
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val stripReserve = 18.dp
    val boxSide = (side - stripReserve).coerceAtLeast(120.dp)
    val boxPx = boxSide.value * density
    val accent = cover?.accent ?: Ink.ink

    val yaw = remember { Animatable(0f) }
    val tiltX = remember { Animatable(0f) }
    var hasRotated by remember(t.song.id) { mutableStateOf(false) }

    val activeMix = mixing?.takeIf { it.intoId == t.song.id }
    val style = activeMix?.style ?: Automix.STYLE_BLEND

    // Return smoothly to front cover when an AutoMix transition begins so the dual-cover fade stays synchronized
    LaunchedEffect(activeMix != null) {
        if (activeMix != null && abs(wrapSignedDeg(yaw.value)) > 2f) {
            val nearestZero = round(yaw.value / 360f) * 360f
            launch { yaw.animateTo(nearestZero, spring(dampingRatio = 0.82f, stiffness = 260f)) }
            launch { tiltX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 300f)) }
        }
    }

    val activeFace by remember {
        derivedStateOf {
            val norm = ((yaw.value % 360f) + 360f) % 360f
            (round(norm / 90f).toInt() % 4 + 4) % 4
        }
    }

    // Track whether each face is currently forward-facing so offscreen faces aren't composed at 0° idle
    val faceVisible0 by remember { derivedStateOf { cos(wrapSignedDeg(yaw.value - 0f) * (PI / 180.0)) > 0.02 } }
    val faceVisible1 by remember { derivedStateOf { cos(wrapSignedDeg(yaw.value - 90f) * (PI / 180.0)) > 0.02 } }
    val faceVisible2 by remember { derivedStateOf { cos(wrapSignedDeg(yaw.value - 180f) * (PI / 180.0)) > 0.02 } }
    val faceVisible3 by remember { derivedStateOf { cos(wrapSignedDeg(yaw.value - 270f) * (PI / 180.0)) > 0.02 } }

    LaunchedEffect(activeFace) {
        if (activeFace != 0) hasRotated = true
    }

    // Lazily load the album tracklist only once the user turns toward the back / OBI faces
    val queueSongs by Sound.songs.collectAsState()
    val albumTracks by produceState<List<Song>?>(null, t.song.albumId, t.song.id, hasRotated || faceVisible2) {
        if (!hasRotated && !faceVisible2) return@produceState
        val s = t.song
        if (s.albumId.isBlank()) {
            val fromQueue = queueSongs.filter {
                s.album.isNotBlank() && it.album.equals(s.album, ignoreCase = true)
            }
            value = fromQueue.ifEmpty { listOf(s) }
            return@produceState
        }
        val alb = Album(
            id = s.albumId,
            title = s.album.ifBlank { s.title },
            artist = s.artist,
            cover = s.cover,
            year = 0,
            youtube = s.kind == "youtube",
        )
        val loaded = if (alb.id.startsWith("offline:")) {
            Here.off { Offline.songsForAlbum(alb) }
        } else {
            val remote = runCatching {
                if (alb.youtube) Here.off { Tube.songs(alb) } else Server.songs(alb.id)
            }.getOrDefault(emptyList())
            remote.ifEmpty { Here.off { Offline.songsForAlbum(alb) } }
        }
        value = loaded.ifEmpty {
            queueSongs.filter { it.albumId == s.albumId }.ifEmpty { listOf(s) }
        }
    }

    fun snapToFace(targetIdx: Int) {
        hasRotated = true
        val current = yaw.value
        val curTurn = round((current - targetIdx * 90f) / 360f)
        val targetDeg = curTurn * 360f + targetIdx * 90f
        haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
        scope.launch {
            launch { yaw.animateTo(targetDeg, spring(dampingRatio = 0.78f, stiffness = 280f)) }
            launch { tiltX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 320f)) }
        }
    }

    Column(
        modifier = modifier.size(side),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(boxSide)
                .pointerInput(t.song.id) {
                    val tracker = VelocityTracker()
                    detectDragGestures(
                        onDragStart = {
                            hasRotated = true
                            tracker.resetTracking()
                        },
                        onDragEnd = {
                            val vx = tracker.calculateVelocity().x
                            val projected = yaw.value - (vx / boxPx) * 28f
                            val snapped = round(projected / 90f) * 90f
                            haptic.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                            scope.launch {
                                launch { yaw.animateTo(snapped, spring(dampingRatio = 0.78f, stiffness = 260f)) }
                                launch { tiltX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 300f)) }
                            }
                        },
                        onDragCancel = {
                            val snapped = round(yaw.value / 90f) * 90f
                            scope.launch {
                                launch { yaw.animateTo(snapped, spring(dampingRatio = 0.8f, stiffness = 260f)) }
                                launch { tiltX.animateTo(0f, spring(dampingRatio = 0.8f, stiffness = 300f)) }
                            }
                        },
                    ) { change, dragAmount ->
                        change.consume()
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val dyDeg = (-dragAmount.y / boxPx * 32f)
                        scope.launch {
                            yaw.snapTo(yaw.value - (dragAmount.x / boxPx) * 145f)
                            tiltX.snapTo((tiltX.value + dyDeg).coerceIn(-14f, 14f))
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val faces = listOf(0 to faceVisible0, 1 to faceVisible1, 2 to faceVisible2, 3 to faceVisible3)
            for ((idx, visible) in faces) {
                if (!visible) continue
                val baseDeg = idx * 90f
                val faceZ by remember(idx) {
                    derivedStateOf {
                        val rel = wrapSignedDeg(yaw.value - baseDeg)
                        cos(rel * (PI / 180.0)).toFloat()
                    }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .zIndex(faceZ)
                        .graphicsLayer {
                            val rel = wrapSignedDeg(yaw.value - baseDeg)
                            val rad = rel * (PI / 180.0)
                            val cosA = cos(rad).toFloat().coerceAtLeast(0f)
                            val sinA = sin(rad).toFloat()
                            cameraDistance = 14f * density
                            rotationY = -rel
                            rotationX = tiltX.value * cosA
                            translationX = -sinA * (boxPx * 0.45f)
                            val sc = 0.88f + 0.12f * cosA
                            scaleX = sc
                            scaleY = sc
                            alpha = ((cosA - 0.02f) / 0.10f).coerceIn(0f, 1f)
                        }
                        .drawWithContent {
                            drawContent()
                            val rel = wrapSignedDeg(yaw.value - baseDeg)
                            val cosA = cos(rel * (PI / 180.0)).toFloat().coerceIn(0f, 1f)
                            // Realistic directional lighting shade as the face angles away
                            val shade = ((1f - cosA) * 0.52f).coerceIn(0f, 0.52f)
                            if (shade > 0.01f) {
                                drawRect(Ink.black.copy(alpha = shade))
                            }
                            // Subtle acrylic specular sheen band moving across the surface while angled
                            val sheenShift = (-rel / 90f).coerceIn(-1f, 1f)
                            val sheenAlpha = (abs(rel) / 45f).coerceIn(0f, 1f) * 0.14f + 0.035f
                            val cx = size.width * (0.35f + 0.35f * sheenShift)
                            drawRect(
                                brush = Brush.linearGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Ink.ink.copy(alpha = sheenAlpha),
                                        Color.Transparent,
                                    ),
                                    start = Offset(cx - size.width * 0.25f, 0f),
                                    end = Offset(cx + size.width * 0.25f, size.height),
                                ),
                            )
                        },
                ) {
                    when (idx) {
                        0 -> FrontCoverFace(
                            t = t,
                            boxSide = boxSide,
                            cover = cover,
                            styledCover = styledCover,
                            late = late,
                            activeMix = activeMix,
                            mixThrough = mixThrough,
                            prevCover = prevCover,
                            style = style,
                            pxSide = boxPx,
                            onTap = { Sound.toggle() },
                        )
                        1 -> ObiSpineFace(t = t, accent = accent)
                        2 -> BackTracklistFace(
                            t = t,
                            accent = accent,
                            tracks = albumTracks,
                        )
                        else -> OpenDiscFace(
                            t = t,
                            cover = cover,
                            accent = accent,
                            onTap = { Sound.toggle() },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        // 4-face tactile selector dots
        Row(
            Modifier.height(12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(4) { idx ->
                val selected = activeFace == idx
                Box(
                    Modifier
                        .size(width = 16.dp, height = 12.dp)
                        .clickable(
                            remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { snapToFace(idx) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(if (selected) 7.dp else 5.dp)
                            .clip(CircleShape)
                            .background(if (selected) Ink.ink else Ink.ink.copy(alpha = 0.28f)),
                    )
                }
            }
        }
    }
}

@Composable
private fun FrontCoverFace(
    t: Now,
    boxSide: Dp,
    cover: Art?,
    styledCover: Pair<ImageBitmap, Boolean>?,
    late: Boolean,
    activeMix: Automix.Mixing?,
    mixThrough: State<Float?>,
    prevCover: Art?,
    style: String,
    pxSide: Float,
    onTap: () -> Unit,
) {
    fun smoothStep(): Float? = if (activeMix == null) null else mixThrough.value?.let { v ->
        val cv = v.coerceIn(0f, 1f)
        cv * cv * (3f - 2f * cv)
    }

    var showMotion by remember(t.song.id) { mutableStateOf(activeMix == null) }
    LaunchedEffect(activeMix == null, t.song.id) {
        if (activeMix == null) {
            if (!showMotion) {
                kotlinx.coroutines.delay(420)
                showMotion = true
            }
        } else {
            showMotion = false
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .border(1.dp, Ink.ink.copy(alpha = 0.22f))
            .background(Ink.black)
            .pointerInput(t.song.id) {
                detectTapGestures(onTap = { onTap() })
            },
    ) {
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
                    Automix.STYLE_REPEATER -> 1f + 0.03f * sin(smooth * PI.toFloat() * 4f)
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
                if (prevCover != null) {
                    Image(prevCover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
                } else {
                    NameCover(activeMix.fromAlbum.ifEmpty { activeMix.fromTitle }, boxSide)
                }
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
            if (styledCover != null) {
                val (img, crisp) = styledCover
                Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = if (crisp) FilterQuality.None else FilterQuality.Low)
            } else if (cover != null) {
                Image(cover.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
            } else if (late || t.song.cover == null) {
                NameCover(t.song.album.ifEmpty { t.song.title }, boxSide)
            }
            if (activeMix == null && showMotion) {
                MovingCover(t.song.artist, t.song.album, t.song.title, t.playing, Modifier.fillMaxSize())
            }
        }

        // Jewel case left translucent tray hinge with subtle moulded acrylic ribs
        Canvas(Modifier.fillMaxHeight().width(10.dp).align(Alignment.CenterStart)) {
            drawRect(Ink.black.copy(alpha = 0.42f))
            drawLine(Ink.ink.copy(alpha = 0.28f), Offset(size.width, 0f), Offset(size.width, size.height), 1.dp.toPx())
            val ribStep = 4.dp.toPx()
            var y = ribStep * 0.5f
            while (y < size.height) {
                drawRect(Ink.ink.copy(alpha = 0.16f), Offset(2.dp.toPx(), y), Size(size.width - 4.dp.toPx(), 1.dp.toPx()))
                y += ribStep
            }
        }
    }
}

@Composable
private fun ObiSpineFace(t: Now, accent: Color) {
    val endsVer by Automix.endsVersion.collectAsState()
    val ends = remember(t.song.id, endsVer) { Automix.endsOf(t.song.id) }
    val keptSet by Offline.kept.collectAsState()
    val kept = remember(t.song.id, keptSet) { Offline.isKept(t.song, keptSet) }
    val sourceLabel = when {
        kept -> "OFFLINE KEPT"
        t.song.kind == "youtube" -> "YOUTUBE MUSIC"
        t.song.kind == "server" -> "PRIVATE SERVER"
        else -> t.song.kind.uppercase()
    }
    val quality = when (t.song.kind) {
        "youtube" -> Tube.quality(t.song.id)?.uppercase() ?: "AAC"
        else -> "HI-FI"
    }
    val bpm = ends?.head?.takeIf { it.sure >= Beat.SURE }?.bpm ?: ends?.tail?.takeIf { it.sure >= Beat.SURE }?.bpm
    val camelot = (ends?.headKey ?: ends?.tailKey)?.camelot
    val catCode = "INK-${t.song.id.filter { it.isLetterOrDigit() }.take(6).uppercase().ifEmpty { "001" }}"

    Row(
        Modifier
            .fillMaxSize()
            .background(Ink.black)
            .border(1.dp, Ink.line),
    ) {
        // Left spine column (mimicking a printed CD jewel case spine)
        Column(
            Modifier
                .fillMaxHeight()
                .width(44.dp)
                .background(accent.copy(alpha = 0.14f))
                .border(1.dp, Ink.line)
                .padding(vertical = 12.dp, horizontal = 6.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BasicText("STEREO", style = pixel(8.sp, accent))
            Column(
                Modifier.weight(1f).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                BasicText(
                    t.song.artist.uppercase(),
                    style = pixel(9.sp, Ink.mid),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))
                Box(Modifier.width(14.dp).height(1.dp).background(Ink.line))
                Spacer(Modifier.height(6.dp))
                BasicText(
                    (t.song.album.ifBlank { t.song.title }).uppercase(),
                    style = pixel(10.sp, Ink.ink),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            BasicText(catCode.take(8), style = pixel(8.sp, Ink.dim))
        }

        // Collector OBI strip body
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .padding(16.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText("OBI · EDITION", style = pixel(10.sp, accent))
                    BasicText(catCode, style = pixel(10.sp, Ink.dim))
                }
                Spacer(Modifier.height(10.dp))
                BasicText(
                    (t.song.album.ifBlank { t.song.title }).uppercase(),
                    style = headline(20.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    t.song.artist.lowercase(),
                    style = pixel(12.sp, Ink.mid),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                ObiRow("SOURCE", sourceLabel)
                ObiRow("FORMAT", quality)
                if (t.song.track > 0) ObiRow("TRACK", "#${t.song.track.toString().padStart(2, '0')}")
                if (t.duration > 0L) ObiRow("LENGTH", clock(t.duration))
                if (bpm != null) ObiRow("TEMPO", "${round(bpm).toInt()} BPM")
                if (!camelot.isNullOrBlank()) ObiRow("HARMONY", camelot)
                if (ends != null) ObiRow("LOUDNESS", "${round(ends.tailDb * 10.0) / 10.0} LUFS")
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText("INK MUSIC", style = pixel(9.sp, Ink.dim))
                    BasicText("DRAG FOR BACK →", style = pixel(9.sp, Ink.dim))
                }
            }
        }
    }
}

@Composable
private fun ObiRow(k: String, v: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        BasicText(k, style = pixel(10.sp, Ink.dim))
        BasicText(v, style = pixel(10.sp, Ink.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun BackTracklistFace(
    t: Now,
    accent: Color,
    tracks: List<Song>?,
) {
    val list = tracks.orEmpty()
    val totalMs = list.sumOf { it.duration }
    val scroll = rememberScrollState()

    Column(
        Modifier
            .fillMaxSize()
            .background(Ink.black)
            .border(1.dp, Ink.line)
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            BasicText(
                (t.song.album.ifBlank { t.song.title }).uppercase(),
                style = pixel(11.sp, Ink.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
            )
            BasicText(
                if (list.isNotEmpty()) "${list.size} TRACKS" else "LOADING",
                style = pixel(10.sp, Ink.dim),
            )
        }
        BasicText(
            t.song.artist.lowercase(),
            style = pixel(10.sp, Ink.mid),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
        Spacer(Modifier.height(6.dp))

        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (tracks == null) {
                BasicText("reading insert...", style = pixel(11.sp, Ink.dim), modifier = Modifier.padding(top = 8.dp))
            } else {
                list.forEachIndexed { i, item ->
                    val current = item.id == t.song.id
                    val num = (item.track.takeIf { it > 0 } ?: (i + 1)).toString().padStart(2, '0')
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(if (current) accent.copy(alpha = 0.14f) else Color.Transparent)
                            .clickable(
                                remember { MutableInteractionSource() },
                                indication = null,
                                onClick = felt { Sound.play(list, i) },
                            )
                            .padding(horizontal = 4.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            if (current) "▶" else num,
                            style = pixel(10.sp, if (current) accent else Ink.dim),
                            modifier = Modifier.width(22.dp),
                        )
                        BasicText(
                            item.title.uppercase(),
                            style = pixel(11.sp, if (current) Ink.ink else Ink.mid),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        if (item.duration > 0L) {
                            BasicText(clock(item.duration), style = pixel(10.sp, Ink.dim))
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            // Minimalist pixel barcode motif
            Canvas(Modifier.width(56.dp).height(12.dp)) {
                val pattern = intArrayOf(2, 1, 3, 1, 1, 2, 1, 3, 2, 1, 2, 1, 3)
                var x = 0f
                for ((idx, w) in pattern.withIndex()) {
                    val bw = w * 1.3.dp.toPx()
                    if (idx % 2 == 0) drawRect(Ink.dim, Offset(x, 0f), Size(bw, size.height))
                    x += bw
                }
            }
            BasicText(
                if (totalMs > 0L) "TOTAL ${clock(totalMs)}" else "INK MUSIC · BACK",
                style = pixel(9.sp, Ink.dim),
            )
        }
    }
}

@Composable
private fun OpenDiscFace(
    t: Now,
    cover: Art?,
    accent: Color,
    onTap: () -> Unit,
) {
    var spinDeg by remember { mutableFloatStateOf(0f) }
    val spinning = t.playing && t.moving
    LaunchedEffect(spinning) {
        if (!spinning) return@LaunchedEffect
        var last = 0L
        while (true) {
            withFrameMillis { ms ->
                if (last > 0L) {
                    val dt = (ms - last).coerceIn(0L, 100L)
                    // 33.3 RPM = 200 deg/sec
                    spinDeg = (spinDeg + dt * 0.20f) % 360f
                }
                last = ms
            }
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink.black)
            .border(1.dp, Ink.line)
            .pointerInput(t.song.id) {
                detectTapGestures(onTap = { onTap() })
            }
            .padding(14.dp),
    ) {
        Row(Modifier.fillMaxWidth().align(Alignment.TopStart), horizontalArrangement = Arrangement.SpaceBetween) {
            BasicText("DISC TRAY", style = pixel(9.sp, Ink.dim))
            BasicText(if (spinning) "33⅓ RPM · PLAYING" else "PAUSED", style = pixel(9.sp, if (spinning) accent else Ink.dim))
        }

        // Spinning disc
        Box(
            Modifier
                .fillMaxSize(0.76f)
                .align(Alignment.Center)
                .graphicsLayer { rotationZ = spinDeg },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension / 2f
                val c = Offset(size.width / 2f, size.height / 2f)
                // Outer disc body
                drawCircle(Color(0xFF101012), radius = r, center = c)
                drawCircle(Ink.ink.copy(alpha = 0.22f), radius = r, center = c, style = Stroke(1.2.dp.toPx()))
                // Concentric grooves
                var gr = r * 0.44f
                while (gr < r * 0.95f) {
                    drawCircle(Ink.ink.copy(alpha = 0.08f), radius = gr, center = c, style = Stroke(0.7.dp.toPx()))
                    gr += 5.dp.toPx()
                }
                // Iridescent specular arcs
                drawArc(
                    color = accent.copy(alpha = 0.22f),
                    startAngle = -35f,
                    sweepAngle = 55f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 0.72f, c.y - r * 0.72f),
                    size = Size(r * 1.44f, r * 1.44f),
                    style = Stroke(r * 0.24f),
                )
                drawArc(
                    color = Ink.ink.copy(alpha = 0.14f),
                    startAngle = 145f,
                    sweepAngle = 55f,
                    useCenter = false,
                    topLeft = Offset(c.x - r * 0.72f, c.y - r * 0.72f),
                    size = Size(r * 1.44f, r * 1.44f),
                    style = Stroke(r * 0.24f),
                )
            }

            // Center label artwork cropped circularly
            Box(
                Modifier
                    .fillMaxSize(0.38f)
                    .clip(CircleShape)
                    .border(1.dp, accent.copy(alpha = 0.55f), CircleShape)
                    .background(Ink.black),
                contentAlignment = Alignment.Center,
            ) {
                if (cover != null) {
                    Image(cover.image, null, Modifier.fillMaxSize().clipToBounds(), contentScale = ContentScale.Crop, filterQuality = FilterQuality.Low)
                }
                // Center spindle hole
                Box(
                    Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(Ink.black)
                        .border(1.dp, Ink.ink.copy(alpha = 0.6f), CircleShape),
                )
            }
        }

        BasicText(
            t.song.title.uppercase(),
            style = pixel(10.sp, Ink.ink),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }
}
