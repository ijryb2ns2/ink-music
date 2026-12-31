package app.ink.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val PX_VIDEO = listOf(
    "#########",
    "#.......#",
    "#..##...#",
    "#..###..#",
    "#..##...#",
    "#.......#",
    "#########",
)

data class MvPlaybackState(
    val ready: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = true,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val ended: Boolean = false,
    val failed: Boolean = false,
)

class MvController {
    internal var onPlay: (() -> Unit)? = null
    internal var onPause: (() -> Unit)? = null
    internal var onSeek: ((Long) -> Unit)? = null

    fun play() { onPlay?.invoke() }
    fun pause() { onPause?.invoke() }
    fun seekTo(ms: Long) { onSeek?.invoke(ms.coerceAtLeast(0L)) }
}

@Composable
expect fun MusicVideoSurface(
    url: String,
    controller: MvController,
    fillScreen: Boolean,
    rotate90: Boolean,
    modifier: Modifier = Modifier,
    onState: (MvPlaybackState) -> Unit,
)

/**
 * Full-screen official Music Video theater overlay:
 * - Searches & ranks official MV candidates on YouTube Music (supporting both YouTube & Navidrome server tracks)
 * - Resolves adaptive HLS (.m3u8) or muxed MP4 streams via TubeStream
 * - Provides portrait theater view (video + scrubber + synced lyrics + version switcher) and 90-degree widescreen
 *   cinema mode on portrait iPhones without fighting iOS orientation locks.
 */
@Composable
fun MvPlayerOverlay(
    song: Song,
    onClose: () -> Unit,
) {
    val close by rememberUpdatedState(onClose)
    val controller = remember(song.id) { MvController() }
    val cover = rememberCover(song.cover, 600)
    val accent = cover?.accent ?: Ink.ink
    val romanOn by Lyrics.roman.collectAsState()
    val transOn by Lyrics.transOn.collectAsState()
    val lines = rememberLines(song, true)

    var candidates by remember(song.id) { mutableStateOf<List<Tube.MvCandidate>?>(null) }
    var selectedIdx by remember(song.id) { mutableIntStateOf(0) }
    var retryGen by remember(song.id) { mutableIntStateOf(0) }
    var autoTriedIds by remember(song.id) { mutableStateOf<Set<String>>(emptySet()) }

    var stream by remember(song.id) { mutableStateOf<TubeStream.VideoStream?>(null) }
    var resolvingStream by remember(song.id) { mutableStateOf(false) }
    var streamError by remember(song.id) { mutableStateOf<String?>(null) }

    var playback by remember(song.id) { mutableStateOf(MvPlaybackState()) }
    var fillScreen by remember { mutableStateOf(false) }
    var landscapeCinema by remember { mutableStateOf(false) }
    var lyricsOn by remember { mutableStateOf(true) }
    var hudVisible by remember { mutableStateOf(true) }
    var hudTouchSeq by remember { mutableIntStateOf(0) }
    var scrubPreviewMs by remember { mutableStateOf<Long?>(null) }

    // Pause background audio when MV opens so audio never overlaps
    LaunchedEffect(song.id) {
        if (Sound.now.value?.playing == true) Sound.pause()
    }

    // Hide system bars while in landscape cinema mode
    DisposableEffect(landscapeCinema) {
        FullScreenBridge.set(landscapeCinema || (Pages.player && PlayerLook.fullScreen.value))
        onDispose { FullScreenBridge.set(Pages.player && PlayerLook.fullScreen.value) }
    }

    // 1. Find official MV candidates for this track
    LaunchedEffect(song.id, retryGen) {
        candidates = null
        stream = null
        streamError = null
        val found = Here.off { runCatching { Tube.findMusicVideos(song) }.getOrDefault(emptyList()) }
        candidates = found
        selectedIdx = 0
    }

    val activeCandidate = candidates?.getOrNull(selectedIdx)

    // 2. Resolve playable video stream for the active candidate
    LaunchedEffect(activeCandidate?.videoId, retryGen) {
        val cand = activeCandidate ?: return@LaunchedEffect
        stream = null
        streamError = null
        resolvingStream = true
        playback = MvPlaybackState()
        val resolved = Here.off { runCatching { Tube.videoStream(cand.videoId) }.getOrNull() }
        resolvingStream = false
        if (resolved != null) {
            stream = resolved
            if (Sound.now.value?.playing == true) Sound.pause()
        } else {
            val list = candidates.orEmpty()
            val nextIdx = (selectedIdx + 1).takeIf { it < list.size && list[it].videoId !in autoTriedIds }
            if (nextIdx != null) {
                autoTriedIds = autoTriedIds + cand.videoId
                selectedIdx = nextIdx
            } else {
                streamError = "UNABLE TO LOAD VIDEO STREAM"
            }
        }
    }

    // Auto-fallback if AVPlayer fails mid-stream on a candidate
    LaunchedEffect(playback.failed, activeCandidate?.videoId) {
        val cand = activeCandidate ?: return@LaunchedEffect
        if (!playback.failed) return@LaunchedEffect
        Here.off { Tube.invalidateVideoStream(cand.videoId) }
        val list = candidates.orEmpty()
        val nextIdx = (selectedIdx + 1).takeIf { it < list.size && list[it].videoId !in autoTriedIds }
        if (nextIdx != null) {
            autoTriedIds = autoTriedIds + cand.videoId
            selectedIdx = nextIdx
        } else {
            streamError = "PLAYBACK FAILED"
        }
    }

    // Auto-hide video overlay HUD after 3.2s of uninterrupted playback
    LaunchedEffect(hudVisible, playback.playing, hudTouchSeq, landscapeCinema) {
        if (hudVisible && playback.playing && scrubPreviewMs == null) {
            delay(3_200)
            hudVisible = false
        }
    }

    val pull = remember { Animatable(0f) }
    val pullScope = rememberCoroutineScope()

    val durationMs = (playback.durationMs.takeIf { it > 0L }
        ?: stream?.durationMs?.takeIf { it > 0L }
        ?: activeCandidate?.durationMs?.takeIf { it > 0L }
        ?: song.duration).coerceAtLeast(0L)
    val displayPosMs = scrubPreviewMs ?: playback.positionMs

    // Current synced lyric line for subtitle display
    val activeLine = remember(lines, displayPosMs, lyricsOn) {
        if (!lyricsOn || lines.isNullOrEmpty()) null
        else {
            val idx = lines.indexOfLast { it.at in 0..displayPosMs }
            if (idx >= 0) idx to lines[idx] else null
        }
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .then(
                if (!landscapeCinema) {
                    Modifier.pointerInput(Unit) {
                        val vel = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = { vel.resetTracking() },
                            onDragEnd = {
                                val flung = vel.calculateVelocity().y > 1_800f
                                if (pull.value > size.height / 5f || (flung && pull.value > 0f)) close()
                                else pullScope.launch { pull.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) }
                            },
                            onDragCancel = { pullScope.launch { pull.animateTo(0f, tween(Motion.EXIT, easing = Motion.expo)) } },
                        ) { change, dy ->
                            change.consume()
                            vel.addPosition(change.uptimeMillis, change.position)
                            pullScope.launch { pull.snapTo((pull.value + dy).coerceAtLeast(0f)) }
                        }
                    }
                } else Modifier,
            )
            .graphicsLayer { translationY = if (landscapeCinema) 0f else pull.value }
            .background(Ink.black)
            .clickable(remember { MutableInteractionSource() }, indication = null) {},
    ) {
        val portraitPhone = maxHeight > maxWidth
        val rotateForCinema = landscapeCinema && portraitPhone
        val screenW = maxWidth
        val screenH = maxHeight

        // When rotateForCinema == true, mount the native UIKitView axis-aligned at full screen so AVPlayerLayer rotates
        // itself cleanly via CoreAnimation without hitting Compose UIKitView transform clipping bugs.
        if (rotateForCinema) {
            val playUrl = stream?.url
            if (playUrl != null) {
                MusicVideoSurface(
                    url = playUrl,
                    controller = controller,
                    fillScreen = fillScreen,
                    rotate90 = true,
                    modifier = Modifier.fillMaxSize(),
                    onState = { playback = it },
                )
            }

            // Rotated 90deg clockwise Compose HUD & Cinema Subtitles
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .requiredSize(screenH, screenW)
                        .graphicsLayer { rotationZ = 90f }
                        .clickable(remember { MutableInteractionSource() }, indication = null) {
                            hudVisible = !hudVisible
                            hudTouchSeq += 1
                        }
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                ) {
                    // Subtle scrim when HUD is visible
                    if (hudVisible) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.Black.copy(alpha = 0.65f),
                                            Color.Black.copy(alpha = 0.15f),
                                            Color.Black.copy(alpha = 0.72f),
                                        ),
                                    ),
                                ),
                        )
                    }

                    // Top bar (landscape)
                    AnimatedVisibility(
                        visible = hudVisible,
                        enter = fadeIn(tween(Motion.FADE)),
                        exit = fadeOut(tween(Motion.FADE)),
                        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    BasicText(activeCandidate?.kindLabel ?: "MV", style = pixel(10.sp, accent))
                                    stream?.quality?.let { BasicText(it, style = pixel(10.sp, Ink.mid)) }
                                }
                                BasicText(
                                    "${song.title.uppercase()} · ${song.artist.lowercase()}",
                                    style = headline(15.sp, Ink.ink),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!lines.isNullOrEmpty()) {
                                    Word("LYRICS", pixel(11.sp, if (lyricsOn) Ink.ink else Ink.dim), touch = 6.dp) {
                                        lyricsOn = !lyricsOn
                                        hudTouchSeq += 1
                                    }
                                }
                                Word(if (fillScreen) "FIT" else "FILL", pixel(11.sp, Ink.ink), touch = 6.dp) {
                                    fillScreen = !fillScreen
                                    hudTouchSeq += 1
                                }
                                Word("PORTRAIT", pixel(11.sp, Ink.ink), touch = 6.dp) {
                                    landscapeCinema = false
                                }
                                Pixel(CLOSE, "close", Ink.ink, cell = 2.5.dp) {
                                    landscapeCinema = false
                                    close()
                                }
                            }
                        }
                    }

                    // Center transport (landscape)
                    AnimatedVisibility(
                        visible = hudVisible || !playback.playing || playback.ended,
                        enter = fadeIn(tween(Motion.FADE)),
                        exit = fadeOut(tween(Motion.FADE)),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        MvTransportRow(
                            playing = playback.playing,
                            buffering = resolvingStream || (stream != null && playback.buffering && !playback.playing),
                            ended = playback.ended,
                            onBack10 = {
                                hudTouchSeq += 1
                                controller.seekTo((displayPosMs - 10_000L).coerceAtLeast(0L))
                            },
                            onToggle = {
                                hudTouchSeq += 1
                                if (playback.ended) {
                                    controller.seekTo(0L)
                                    controller.play()
                                } else if (playback.playing) {
                                    controller.pause()
                                } else {
                                    if (Sound.now.value?.playing == true) Sound.pause()
                                    controller.play()
                                }
                            },
                            onFwd10 = {
                                hudTouchSeq += 1
                                val target = (displayPosMs + 10_000L).let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
                                controller.seekTo(target)
                            },
                        )
                    }

                    // Bottom subtitles + scrubber (landscape)
                    Column(
                        Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val curLine = activeLine?.second
                        if (curLine != null && curLine.words.isNotBlank()) {
                            Column(
                                Modifier
                                    .padding(bottom = if (hudVisible) 10.dp else 4.dp)
                                    .background(Color.Black.copy(alpha = 0.62f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                BasicText(
                                    curLine.words,
                                    style = pixel(13.sp, Ink.ink).copy(textAlign = TextAlign.Center),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = when {
                                    transOn && curLine.translation.isNotBlank() && !curLine.translation.equals(curLine.words, ignoreCase = true) -> curLine.translation
                                    romanOn && curLine.roman.isNotBlank() && !curLine.roman.equals(curLine.words, ignoreCase = true) -> curLine.roman.lowercase()
                                    else -> null
                                }
                                if (sub != null) {
                                    BasicText(
                                        sub,
                                        style = pixel(11.sp, Ink.mid).copy(textAlign = TextAlign.Center),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = hudVisible,
                            enter = fadeIn(tween(Motion.FADE)),
                            exit = fadeOut(tween(Motion.FADE)),
                        ) {
                            MvScrubber(
                                positionMs = displayPosMs,
                                durationMs = durationMs,
                                accent = accent,
                                onScrubPreview = {
                                    scrubPreviewMs = it
                                    hudTouchSeq += 1
                                },
                                onSeek = { target ->
                                    scrubPreviewMs = null
                                    hudTouchSeq += 1
                                    controller.seekTo(target)
                                },
                            )
                        }
                    }
                }
            }
            return@BoxWithConstraints
        }

        // Portrait / iPad Theater Mode
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.union(WindowInsets.displayCutout))
                .padding(bottom = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top bar
            Row(
                Modifier
                    .widthIn(max = 920.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Sprite(PX_VIDEO, accent, 2.dp)
                    BasicText(
                        activeCandidate?.kindLabel ?: "OFFICIAL MV",
                        style = pixel(11.sp, Ink.ink),
                    )
                    stream?.quality?.let { q ->
                        BasicText("· $q", style = pixel(10.sp, Ink.mid))
                    }
                }
                Pixel(CLOSE, "close", Ink.mid, cell = 3.dp, onClick = close)
            }

            // 16:9 Cinema Stage
            val stageMaxW = if (screenW >= 720.dp) 760.dp else screenW
            Box(
                Modifier
                    .widthIn(max = stageMaxW)
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .background(Color(0xFF060606))
                    .border(1.dp, Ink.line)
                    .clickable(remember { MutableInteractionSource() }, indication = null) {
                        hudVisible = !hudVisible
                        hudTouchSeq += 1
                    },
            ) {
                // Dimmed cover backdrop while video surface warms up
                val cImg = cover?.image
                if (cImg != null && (!playback.ready || stream == null)) {
                    Image(
                        cImg,
                        null,
                        Modifier.fillMaxSize().alpha(0.22f),
                        contentScale = ContentScale.Crop,
                    )
                }

                val playUrl = stream?.url
                if (playUrl != null) {
                    MusicVideoSurface(
                        url = playUrl,
                        controller = controller,
                        fillScreen = fillScreen,
                        rotate90 = false,
                        modifier = Modifier.fillMaxSize(),
                        onState = { playback = it },
                    )
                }

                // Status / Loading / Error overlay
                val candList = candidates
                when {
                    candList == null -> {
                        MvStatusCenter("FINDING OFFICIAL MV...", accent)
                    }
                    candList.isEmpty() -> {
                        MvErrorCenter(
                            message = "NO OFFICIAL MV FOUND",
                            onRetry = { retryGen += 1 },
                        )
                    }
                    streamError != null -> {
                        MvErrorCenter(
                            message = streamError!!,
                            onRetry = {
                                activeCandidate?.let { Tube.invalidateVideoStream(it.videoId) }
                                autoTriedIds = emptySet()
                                retryGen += 1
                            },
                        )
                    }
                    resolvingStream || (stream != null && (!playback.ready || playback.buffering)) -> {
                        MvStatusCenter(if (resolvingStream) "RESOLVING STREAM..." else "BUFFERING...", accent)
                    }
                }

                // Video Frame Overlay HUD
                val showFrameHud = stream != null && streamError == null && (hudVisible || !playback.playing || playback.ended)
                androidx.compose.animation.AnimatedVisibility(
                    visible = showFrameHud,
                    enter = fadeIn(tween(Motion.FADE)),
                    exit = fadeOut(tween(Motion.FADE)),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = if (playback.playing) 0.35f else 0.50f)),
                    ) {
                        // Top-right frame tools: FIT/FILL + Landscape Cinema (on portrait phones)
                        Row(
                            Modifier.align(Alignment.TopEnd).padding(horizontal = 12.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Word(if (fillScreen) "FIT" else "FILL", pixel(10.sp, Ink.ink), touch = 4.dp) {
                                fillScreen = !fillScreen
                                hudTouchSeq += 1
                            }
                            if (portraitPhone) {
                                Box(
                                    Modifier.border(1.dp, Ink.line).background(Color.Black.copy(alpha = 0.6f))
                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                            landscapeCinema = true
                                            hudVisible = true
                                            hudTouchSeq += 1
                                        })
                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    BasicText("FULL", style = pixel(10.sp, Ink.ink))
                                }
                            }
                        }

                        // Center Transport
                        Box(Modifier.align(Alignment.Center)) {
                            MvTransportRow(
                                playing = playback.playing,
                                buffering = playback.buffering && !playback.playing,
                                ended = playback.ended,
                                onBack10 = {
                                    hudTouchSeq += 1
                                    controller.seekTo((displayPosMs - 10_000L).coerceAtLeast(0L))
                                },
                                onToggle = {
                                    hudTouchSeq += 1
                                    if (playback.ended) {
                                        controller.seekTo(0L)
                                        controller.play()
                                    } else if (playback.playing) {
                                        controller.pause()
                                    } else {
                                        if (Sound.now.value?.playing == true) Sound.pause()
                                        controller.play()
                                    }
                                },
                                onFwd10 = {
                                    hudTouchSeq += 1
                                    val target = (displayPosMs + 10_000L).let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
                                    controller.seekTo(target)
                                },
                            )
                        }
                    }
                }
            }

            // Scrubber + Track Details + Synced Lyrics + Version Switcher
            Column(
                Modifier
                    .widthIn(max = stageMaxW)
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp),
            ) {
                MvScrubber(
                    positionMs = displayPosMs,
                    durationMs = durationMs,
                    accent = accent,
                    onScrubPreview = { scrubPreviewMs = it },
                    onSeek = { target ->
                        scrubPreviewMs = null
                        controller.seekTo(target)
                    },
                )

                Spacer(Modifier.height(16.dp))

                // Track Heading
                BasicText(
                    song.title.uppercase(),
                    style = headline(24.sp, Ink.ink),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    song.artist.lowercase(),
                    style = pixel(13.sp, Ink.mid),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                activeCandidate?.let { cand ->
                    if (!cand.title.equals(song.title, ignoreCase = true)) {
                        Spacer(Modifier.height(4.dp))
                        BasicText(
                            cand.title,
                            style = pixel(11.sp, Ink.dim),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                // Synced Lyrics Cinema Strip
                if (!lines.isNullOrEmpty()) {
                    Spacer(Modifier.height(18.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        BasicText("LYRICS", style = pixel(10.sp, Ink.dim), modifier = Modifier.weight(1f))
                        Word(
                            if (lyricsOn) "ON" else "OFF",
                            pixel(10.sp, if (lyricsOn) accent else Ink.dim),
                            touch = 4.dp,
                        ) { lyricsOn = !lyricsOn }
                    }
                    if (lyricsOn) {
                        Spacer(Modifier.height(8.dp))
                        val curPair = activeLine
                        if (curPair != null) {
                            val (idx, line) = curPair
                            BasicText(
                                line.words.ifBlank { "···" },
                                style = headline(17.sp, Ink.ink),
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                transOn && line.translation.isNotBlank() && !line.translation.equals(line.words, ignoreCase = true) -> line.translation
                                romanOn && line.roman.isNotBlank() && !line.roman.equals(line.words, ignoreCase = true) -> line.roman.lowercase()
                                else -> null
                            }
                            if (sub != null) {
                                BasicText(
                                    sub,
                                    style = pixel(12.sp, Ink.mid),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 5.dp),
                                )
                            }
                            lines.getOrNull(idx + 1)?.words?.takeIf { it.isNotBlank() }?.let { nextWords ->
                                BasicText(
                                    nextWords,
                                    style = pixel(11.sp, Ink.dim),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 8.dp),
                                )
                            }
                        } else {
                            BasicText("···", style = pixel(13.sp, Ink.dim))
                        }
                    }
                }

                // Official / Alternative Video Version Switcher
                val candList = candidates.orEmpty()
                if (candList.size > 1) {
                    Spacer(Modifier.height(20.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                    Spacer(Modifier.height(10.dp))
                    BasicText("VIDEOS (${candList.size})", style = pixel(10.sp, Ink.dim))
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        candList.forEachIndexed { idx, cand ->
                            val selected = idx == selectedIdx
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, if (selected) accent else Ink.line)
                                    .background(if (selected) accent.copy(alpha = 0.10f) else Ink.plate.copy(alpha = 0.30f))
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                        if (idx != selectedIdx) {
                                            selectedIdx = idx
                                            streamError = null
                                        }
                                    })
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                BasicText(
                                    (idx + 1).toString().padStart(2, '0'),
                                    style = pixel(10.sp, if (selected) accent else Ink.dim),
                                    modifier = Modifier.width(26.dp),
                                )
                                Column(Modifier.weight(1f)) {
                                    BasicText(
                                        cand.title,
                                        style = pixel(11.sp, if (selected) Ink.ink else Ink.mid),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = buildString {
                                        append(cand.kindLabel)
                                        if (cand.artist.isNotBlank()) append(" · ${cand.artist}")
                                    }
                                    BasicText(
                                        meta,
                                        style = pixel(9.sp, if (selected) accent else Ink.dim),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                if (cand.durationMs > 0L) {
                                    BasicText(
                                        clock(cand.durationMs),
                                        style = pixel(10.sp, Ink.dim),
                                        modifier = Modifier.padding(start = 10.dp),
                                    )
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
private fun MvStatusCenter(label: String, accent: Color) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .border(1.dp, Ink.line)
                .background(Color.Black.copy(alpha = 0.78f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            BasicText(label, style = pixel(11.sp, accent))
        }
    }
}

@Composable
private fun MvErrorCenter(message: String, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .border(1.dp, Ink.line)
                .background(Color.Black.copy(alpha = 0.85f))
                .padding(horizontal = 18.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(message, style = pixel(11.sp, Ink.mid))
            Box(
                Modifier
                    .background(Ink.ink)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onRetry))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                BasicText("RETRY", style = pixel(11.sp, Ink.black))
            }
        }
    }
}

@Composable
private fun MvTransportRow(
    playing: Boolean,
    buffering: Boolean,
    ended: Boolean,
    onBack10: () -> Unit,
    onToggle: () -> Unit,
    onFwd10: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(26.dp),
    ) {
        Word("-10S", pixel(12.sp, Ink.ink), touch = 8.dp, onClick = onBack10)
        Box(
            Modifier
                .size(54.dp)
                .border(1.dp, Ink.line)
                .background(Color.Black.copy(alpha = 0.70f))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onToggle)),
            contentAlignment = Alignment.Center,
        ) {
            if (buffering) {
                BasicText("...", style = pixel(13.sp, Ink.ink))
            } else {
                Sprite(if (playing && !ended) PAUSE else PLAY, Ink.ink, 3.dp)
            }
        }
        Word("+10S", pixel(12.sp, Ink.ink), touch = 8.dp, onClick = onFwd10)
    }
}

@Composable
private fun MvScrubber(
    positionMs: Long,
    durationMs: Long,
    accent: Color,
    onScrubPreview: (Long) -> Unit,
    onSeek: (Long) -> Unit,
) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var draggingMs by remember { mutableStateOf<Long?>(null) }
    val activeMs = draggingMs ?: positionMs
    val frac = if (durationMs > 0L) (activeMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Column(Modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(26.dp)
                .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(durationMs) {
                    detectTapGestures { pos ->
                        if (durationMs <= 0L) return@detectTapGestures
                        val f = (pos.x / widthPx).coerceIn(0f, 1f)
                        onSeek((f * durationMs).toLong())
                    }
                }
                .pointerInput(durationMs) {
                    detectHorizontalDragGestures(
                        onDragStart = { pos ->
                            if (durationMs <= 0L) return@detectHorizontalDragGestures
                            val t = ((pos.x / widthPx).coerceIn(0f, 1f) * durationMs).toLong()
                            draggingMs = t
                            onScrubPreview(t)
                        },
                        onDragEnd = {
                            val t = draggingMs
                            draggingMs = null
                            if (t != null) onSeek(t)
                        },
                        onDragCancel = {
                            val t = draggingMs
                            draggingMs = null
                            if (t != null) onSeek(t)
                        },
                    ) { change, _ ->
                        change.consume()
                        if (durationMs <= 0L) return@detectHorizontalDragGestures
                        val t = ((change.position.x / widthPx).coerceIn(0f, 1f) * durationMs).toLong()
                        draggingMs = t
                        onScrubPreview(t)
                    }
                },
        ) {
            val y = size.height / 2f
            val lineH = 2.dp.toPx()
            drawRect(Ink.line, Offset(0f, y - lineH / 2f), Size(size.width, lineH))
            val fillW = size.width * frac
            if (fillW > 0f) drawRect(accent, Offset(0f, y - lineH / 2f), Size(fillW, lineH))
            val knob = 7.dp.toPx()
            val kx = (fillW - knob / 2f).coerceIn(0f, (size.width - knob).coerceAtLeast(0f))
            drawRect(Ink.ink, Offset(kx, y - knob / 2f), Size(knob, knob))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            BasicText(clock(activeMs), style = pixel(11.sp, Ink.mid))
            BasicText(if (durationMs > 0L) clock(durationMs) else "--:--", style = pixel(11.sp, Ink.dim))
        }
    }
}
