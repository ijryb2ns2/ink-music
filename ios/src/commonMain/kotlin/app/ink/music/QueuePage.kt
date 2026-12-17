package app.ink.music

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlin.math.roundToInt

private val ROW = 58.dp   // every row the same height, so a carried one knows the place it's over

/**
 * The queue, as words, as the phone's: played dim, the one playing lit, the rest at 70%. A tap plays from there.
 * Hold one and it lifts: carried, the others slide aside to where it would go (a tick a place), let go it settles
 * there. Held and let go without moving, its "remove" shows beside it.
 */
@Composable
fun QueuePage(onClose: () -> Unit) {
    val queue by Sound.songs.collectAsState()
    val now by Sound.now.collectAsState()
    val radio by Sound.radio.collectAsState()
    val avoidCoverAi by SoundPrefs.avoidCoversAndAi.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    val playing = now?.index ?: -1
    val haptic = LocalHapticFeedback.current
    val rowPx = with(LocalDensity.current) { ROW.toPx() }
    var lifted by remember { mutableStateOf<Int?>(null) }
    var drag by remember { mutableFloatStateOf(0f) }
    var options by remember { mutableStateOf<Int?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<Int>()) }
    val list = rememberLazyListState()
    LaunchedEffect(queue.size) {
        if (selected.isNotEmpty()) selected = selected.filterTo(HashSet()) { it in queue.indices }
        if (queue.isEmpty()) selecting = false
    }
    LaunchedEffect(Unit) { if (playing > 0) list.scrollToItem((playing - 1).coerceAtLeast(0)) }
    // where the carried row would land
    val target = lifted?.let { (it + (drag / rowPx).roundToInt()).coerceIn(0, (queue.size - 1).coerceAtLeast(0)) }
    var lastTarget by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(target) {
        if (target != null && lastTarget != null && target != lastTarget) haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
        lastTarget = target
    }

    Box(
        Modifier.fillMaxSize().background(Ink.black)
            .clickable(remember { MutableInteractionSource() }, indication = null) { options = null }
            .windowInsetsPadding(WindowInsets.statusBars).windowInsetsPadding(WindowInsets.navigationBars),
        contentAlignment = Alignment.TopCenter,
    ) {
    Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                BasicText("UP NEXT", style = headline(40.sp))
                Spacer(Modifier.height(6.dp))
                BasicText(
                    when {
                        queue.isEmpty() -> "nothing queued"
                        selecting -> "${selected.size} selected   tap songs to exclude"
                        else -> "${queue.size} songs   hold one to move it"
                    },
                    style = pixel(12.sp, Ink.mid),
                )
            }
            if (queue.isNotEmpty()) {
                Word(
                    if (selecting) "done" else "select",
                    pixel(13.sp, if (selecting) Ink.ink else Ink.mid),
                    Modifier.padding(top = 8.dp, end = 6.dp),
                    touch = 8.dp,
                ) {
                    selecting = !selecting
                    options = null
                    if (!selecting) selected = emptySet()
                }
            }
            Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
        }
        // radio + version filter: lit, the queue's end brings more like these (avoiding covers & AI songs when lit)
        Fit(least = 10f / 12) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Word("radio", pixel(13.sp, if (radio) Ink.ink else Ink.dim), touch = 8.dp) { Sound.radio(!radio) }
                BasicText(if (radio) "  then more like these" else "  stops at the end", style = pixel(12.sp, Ink.mid), modifier = Modifier.weight(1f))
                val cur = now?.song
                if (cur != null && cur.kind != "station" && cur.kind != "episode") {
                    Word("mix radio", pixel(12.sp, Ink.mid), Modifier.padding(end = 12.dp), touch = 8.dp) {
                        Sound.playMixRadio(cur, queue)
                    }
                }
                Word(
                    if (avoidCoverAi) "no covers/ai: on" else "no covers/ai: off",
                    pixel(12.sp, if (avoidCoverAi) Ink.ink else Ink.dim),
                    touch = 8.dp,
                ) { Sound.toggleAvoidCoversAndAi() }
            }
        }
        if (selecting) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText("${selected.size} selected", style = pixel(12.sp, Ink.mid), modifier = Modifier.weight(1f))
                if (selected.isNotEmpty()) {
                    Word("clear", pixel(12.sp, Ink.mid), Modifier.padding(end = 16.dp), touch = 8.dp) {
                        selected = emptySet()
                    }
                    Word("remove ${selected.size}", pixel(12.sp, RED), touch = 8.dp) {
                        val drop = selected
                        selected = emptySet()
                        selecting = false
                        Sound.removeAll(drop)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(Ink.line))
        } else {
            MoodBar(now?.song, Modifier.fillMaxWidth().padding(start = 14.dp, end = 20.dp, top = 8.dp))
        }
        Spacer(Modifier.height(10.dp))
        // the list softens just under the heading as it goes behind it
        val soft = rememberHazeState()
        Box(Modifier.fillMaxSize()) {
            LazyColumn(state = list, modifier = Modifier.fillMaxSize().hazeSource(soft),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp)) {
                // no keys: one song can be queued twice
                itemsIndexed(queue) { i, q ->
                    val l = lifted
                    val picked = i in selected
                    // the others step aside for the carried one, easing there
                    val shift = when {
                        l == null || target == null || i == l -> 0f
                        i in (l + 1)..target -> -rowPx
                        i in target until l -> rowPx
                        else -> 0f
                    }
                    val eased by animateFloatAsState(shift, tween(Motion.ENTER, easing = Motion.expo), label = "make room")
                    val tone = when {
                        selecting && picked -> Ink.ink
                        l != null && i != l -> Ink.dim
                        i == playing -> Ink.ink
                        i < playing -> Ink.dim
                        else -> Ink.mid
                    }
                    Row(
                        Modifier.fillMaxWidth().height(ROW)
                            .zIndex(if (i == l) 1f else 0f)   // the carried one over the rest
                            .graphicsLayer { translationY = if (i == l) drag else eased }
                            .then(
                                if (selecting) Modifier
                                else Modifier.pointerInput(i, queue.size) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            options = null; lifted = i; drag = 0f
                                        },
                                        onDragEnd = {
                                            val to = target
                                            if (to != null && to != i) Sound.move(i, to)
                                            else if (kotlin.math.abs(drag) < rowPx / 3) options = i   // held still: its options
                                            lifted = null; drag = 0f
                                        },
                                        onDragCancel = { lifted = null; drag = 0f },
                                    ) { c, d -> c.consume(); drag += d.y }
                                },
                            )
                            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                if (selecting) {
                                    selected = if (picked) selected - i else selected + i
                                } else {
                                    options = null
                                    Sound.jump(i)
                                }
                            }),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selecting) {
                            PixelCheck(picked)
                            Spacer(Modifier.width(12.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            BasicText(q.title.uppercase(), style = headline(18.sp, tone), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            BasicText(q.artist.lowercase(), style = pixel(12.sp, if (tone == Ink.ink) Ink.mid else Ink.dim), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        val sig = sigs[q.id]
                        if (sig != null && (sig.bpm > 0 || sig.camelot != null) && !(!selecting && options == i)) {
                            val badge = listOfNotNull(sig.bpm.takeIf { it > 0 }?.toString(), sig.camelot).joinToString(" · ")
                            BasicText(
                                badge,
                                style = pixel(11.sp, if (i == playing) Ink.ink else Ink.dim),
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        if (!selecting && options == i) {
                            Spacer(Modifier.width(12.dp))
                            Word("remove", pixel(13.sp), touch = 10.dp) { options = null; Sound.remove(i) }
                        } else if (i == playing) {
                            Spacer(Modifier.width(12.dp))
                            BasicText("playing", style = pixel(12.sp, Ink.mid))
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(BAND).softEdge(soft, towardBottom = false))
        }
    }
    }
}
