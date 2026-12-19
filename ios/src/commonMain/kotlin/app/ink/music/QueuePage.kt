package app.ink.music

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val ROW = 58.dp   // every row the same height, so a carried one knows the place it's over

private enum class ComposerTab(val label: String) {
    LIKED("LIKED"),
    RECENT("RECENT"),
    OFFLINE("OFFLINE"),
    SETS("SETS"),
}

/**
 * The queue, as words, as the phone's: played dim, the one playing lit, the rest at 70%. A tap plays from there.
 * Hold one and it lifts: carried, the others slide aside to where it would go (a tick a place), let go it settles
 * there. Held and let go without moving, its options ("next", "remove") show beside it.
 *
 * Also hosts custom queue composing (`+ add`), harmonic ordering (`mix order`), batch editing, and saving the
 * current or selected lineup as a reusable set (`HereLists`).
 */
@Composable
fun QueuePage(onClose: () -> Unit, startComposing: Boolean = false) {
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
    var composing by remember { mutableStateOf(startComposing) }
    var savingSet by remember { mutableStateOf(false) }
    var saveTargetSongs by remember { mutableStateOf<List<Song>?>(null) }
    var setName by remember { mutableStateOf("") }
    var statusFlash by remember { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()

    val upcomingCount = if (playing in queue.indices) (queue.size - playing - 1).coerceAtLeast(0) else queue.size
    val upcomingMs = remember(queue, playing) {
        val tail = if (playing in queue.indices) queue.drop(playing + 1) else queue
        tail.sumOf { it.duration.coerceAtLeast(0) }
    }

    LaunchedEffect(queue.size) {
        if (selected.isNotEmpty()) selected = selected.filterTo(HashSet()) { it in queue.indices }
        if (queue.isEmpty()) selecting = false
    }
    LaunchedEffect(statusFlash) {
        if (statusFlash != null) {
            delay(2200)
            statusFlash = null
        }
    }
    LaunchedEffect(Unit) { if (playing > 0) list.scrollToItem((playing - 1).coerceAtLeast(0)) }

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
                            statusFlash != null -> statusFlash!!
                            queue.isEmpty() -> "nothing queued · tap + add to build"
                            selecting -> "${selected.size} selected · pick songs to move or drop"
                            upcomingCount > 0 -> {
                                val dur = if (upcomingMs > 0) " · ${clock(upcomingMs)}" else ""
                                "$upcomingCount upcoming$dur · hold to move"
                            }
                            else -> "${queue.size} queued · hold to move"
                        },
                        style = pixel(12.sp, if (statusFlash != null) Ink.ink else Ink.mid),
                    )
                }
                Word(
                    "+ add",
                    pixel(13.sp, Ink.ink),
                    Modifier.padding(top = 8.dp, end = 10.dp),
                    touch = 8.dp,
                ) {
                    options = null
                    composing = true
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
            if (!selecting && queue.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (upcomingCount >= 2) {
                        Word("mix order", pixel(11.sp, Ink.mid), touch = 6.dp) {
                            Sound.reorderUpcomingByMix()
                            statusFlash = "ordered upcoming by bpm & key"
                        }
                        Word("shuffle next", pixel(11.sp, Ink.mid), touch = 6.dp) {
                            Sound.shuffle()
                            statusFlash = "shuffled upcoming"
                        }
                    }
                    if (upcomingCount >= 1) {
                        Word("clear next", pixel(11.sp, Ink.dim), touch = 6.dp) {
                            Sound.clearUpcoming()
                            statusFlash = "cleared upcoming tracks"
                        }
                    }
                    Word(
                        if (savingSet) "cancel save" else "save set",
                        pixel(11.sp, if (savingSet) Ink.ink else Ink.mid),
                        touch = 6.dp,
                    ) {
                        if (savingSet) {
                            savingSet = false
                        } else {
                            saveTargetSongs = queue
                            setName = defaultSetName(now?.song)
                            savingSet = true
                        }
                    }
                }
            }
            if (selecting) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText("${selected.size} selected", style = pixel(12.sp, Ink.mid), modifier = Modifier.weight(1f))
                    if (selected.isNotEmpty()) {
                        Word("clear", pixel(12.sp, Ink.mid), Modifier.padding(end = 14.dp), touch = 8.dp) {
                            selected = emptySet()
                        }
                        if (playing in queue.indices && selected.any { it != playing }) {
                            Word("next", pixel(12.sp, Ink.ink), Modifier.padding(end = 14.dp), touch = 8.dp) {
                                val moved = selected.count { it != playing }
                                Sound.moveAllToNext(selected)
                                selected = emptySet()
                                selecting = false
                                statusFlash = "moved $moved up next"
                            }
                        }
                        Word("save set", pixel(12.sp, Ink.mid), Modifier.padding(end = 14.dp), touch = 8.dp) {
                            saveTargetSongs = selected.sorted().mapNotNull { queue.getOrNull(it) }
                            setName = defaultSetName(saveTargetSongs?.firstOrNull())
                            savingSet = true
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
                MoodBar(now?.song, Modifier.fillMaxWidth().padding(start = 14.dp, end = 20.dp, top = 4.dp))
            }
            AnimatedVisibility(visible = savingSet) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .border(1.dp, Ink.line)
                            .background(Ink.plate.copy(alpha = 0.45f))
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicTextField(
                            value = setName,
                            onValueChange = { setName = it },
                            singleLine = true,
                            textStyle = pixel(13.sp, Ink.ink),
                            cursorBrush = SolidColor(Ink.ink),
                            modifier = Modifier.weight(1f),
                            decorationBox = { inner ->
                                Box {
                                    if (setName.isEmpty()) BasicText("name this set...", style = pixel(13.sp, Ink.dim))
                                    inner()
                                }
                            },
                        )
                        Spacer(Modifier.width(12.dp))
                        val toSave = saveTargetSongs ?: queue
                        Word("SAVE (${toSave.size})", pixel(12.sp, Ink.ink), touch = 6.dp) {
                            val saved = HereLists.make(setName, toSave)
                            savingSet = false
                            saveTargetSongs = null
                            selecting = false
                            selected = emptySet()
                            statusFlash = "saved \"${saved.name.lowercase()}\" (${saved.songs.size})"
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            if (queue.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(horizontal = 20.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        BasicText("QUEUE IS OPEN", style = headline(24.sp, Ink.ink))
                        Spacer(Modifier.height(8.dp))
                        BasicText("search tracks, pick from liked, recent, offline or saved sets", style = pixel(12.sp, Ink.mid))
                        Spacer(Modifier.height(18.dp))
                        Box(
                            Modifier
                                .border(1.dp, Ink.ink)
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { composing = true })
                                .padding(horizontal = 18.dp, vertical = 10.dp),
                        ) {
                            BasicText("+ BUILD UP NEXT", style = pixel(12.sp, Ink.ink))
                        }
                    }
                }
            } else {
                // the list softens just under the heading as it goes behind it
                val soft = rememberHazeState()
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = list,
                        modifier = Modifier.fillMaxSize().hazeSource(soft),
                        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
                    ) {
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
                                    if (playing in queue.indices && i != playing && i != playing + 1) {
                                        Spacer(Modifier.width(12.dp))
                                        Word("next", pixel(13.sp, Ink.ink), touch = 10.dp) {
                                            options = null
                                            Sound.moveToNext(i)
                                            statusFlash = "moved up next"
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Word("remove", pixel(13.sp, RED), touch = 10.dp) { options = null; Sound.remove(i) }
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

        AnimatedVisibility(
            composing,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .08f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .05f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            UpNextComposerSheet(onClose = { composing = false })
        }
    }
}

private fun defaultSetName(seed: Song?): String {
    val base = seed?.artist?.trim()?.takeIf { it.isNotEmpty() }
    return if (base != null) "$base mix" else "my up next"
}

/**
 * Full-screen / centered Up Next builder shared by iPhone `QueuePage` and iPad `WideQueuePanel`.
 * Searches server + YouTube Music + local pools and lets the user browse LIKED, RECENT, OFFLINE, and saved SETS,
 * inserting tracks immediately as `NEXT` or appending with `+ ADD`.
 */
@Composable
fun UpNextComposerSheet(onClose: () -> Unit) {
    val queue by Sound.songs.collectAsState()
    val now by Sound.now.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    val blocked by Blocked.kept.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val lovedSaved by Loved.songs.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val offlineSongs by Offline.songs.collectAsState()
    val sets by HereLists.all.collectAsState()
    val haptic = LocalHapticFeedback.current

    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(ComposerTab.LIKED) }
    var searching by remember { mutableStateOf(false) }
    var serverHits by remember { mutableStateOf<List<Song>>(emptyList()) }
    var tubeHits by remember { mutableStateOf<List<Song>>(emptyList()) }
    var expandedSetId by remember { mutableStateOf<String?>(null) }
    val justQueued = remember { mutableStateMapOf<String, String>() }

    val likedPool = remember(lovedIds, lovedSaved, tubeLib, blocked) {
        Loved.all(tubeLib?.liked.orEmpty()).filterNot(Blocked::isBlocked)
    }
    val recentPool = remember(likedPool, blocked) {
        val likedMap = likedPool.associateBy { it.id }
        Heard.all().asReversed()
            .mapNotNull { Listening.song(it, likedMap) }
            .filterNot(Blocked::isBlocked)
            .distinctBy { it.id }
    }
    val offlinePool = remember(offlineSongs, blocked) {
        offlineSongs.filterNot(Blocked::isBlocked)
    }
    val localPool = remember(likedPool, recentPool, offlinePool) {
        (likedPool + recentPool + offlinePool).distinctBy { it.id }
    }
    val queuedIds = remember(queue) { queue.mapTo(HashSet()) { it.id } }

    LaunchedEffect(query, justYours, blocked) {
        val rawQ = Search.online(query)
        if (!Search.enough(rawQ)) {
            searching = false
            serverHits = emptyList()
            tubeHits = emptyList()
            return@LaunchedEffect
        }
        searching = true
        delay(320)
        coroutineScope {
            val sJob = async {
                runCatching { Server.search(rawQ, 0, 20).second.filterNot(Blocked::isBlocked) }.getOrDefault(emptyList())
            }
            val tJob = async {
                if (justYours) emptyList()
                else runCatching {
                    Here.off { Tube.api.searchSongs(rawQ, 20).map { Tube.song(it) }.filterNot(Blocked::isBlocked) }
                }.getOrDefault(emptyList())
            }
            serverHits = sJob.await().distinctBy { it.id }
            tubeHits = tJob.await().distinctBy { it.id }
        }
        searching = false
    }

    val localMatches = remember(query, localPool) {
        val rawQ = Search.online(query)
        val qFold = Search.fold(rawQ)
        if (qFold.isBlank()) emptyList()
        else localPool.mapNotNull { s ->
            Search.rank(qFold, s.title, s.artist, s.album)?.let { r -> r to s }
        }.sortedBy { it.first }.map { it.second }.take(20)
    }

    val activeIndex = now?.index ?: -1
    val upcomingCount = if (activeIndex in queue.indices) (queue.size - activeIndex - 1).coerceAtLeast(0) else queue.size
    val upcomingMs = remember(queue, activeIndex) {
        val tail = if (activeIndex in queue.indices) queue.drop(activeIndex + 1) else queue
        tail.sumOf { it.duration.coerceAtLeast(0) }
    }

    fun markFeedback(id: String, label: String) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        justQueued[id] = label
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Ink.black)
            .clickable(remember { MutableInteractionSource() }, indication = null) {}
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
            // Header
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    BasicText("COMPOSE UP NEXT", style = headline(30.sp))
                    Spacer(Modifier.height(4.dp))
                    BasicText(
                        if (queue.isEmpty()) "empty queue · tap NEXT or + ADD to start"
                        else "${queue.size} in queue · $upcomingCount upcoming${if (upcomingMs > 0) " (${clock(upcomingMs)})" else ""}",
                        style = pixel(11.sp, Ink.mid),
                    )
                }
                Word("DONE", pixel(13.sp, Ink.ink), Modifier.padding(top = 8.dp, end = 8.dp), touch = 8.dp, onClick = onClose)
            }

            // Search bar
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .border(1.dp, if (query.isNotEmpty()) Ink.ink else Ink.line)
                        .background(Ink.plate.copy(alpha = 0.35f))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = headline(17.sp, Ink.ink),
                        cursorBrush = SolidColor(Ink.ink),
                        modifier = Modifier.weight(1f),
                        decorationBox = { inner ->
                            Box {
                                if (query.isEmpty()) BasicText("SEARCH SONGS, ARTISTS, ALBUMS...", style = pixel(12.sp, Ink.dim))
                                inner()
                            }
                        },
                    )
                    if (query.isNotEmpty()) {
                        Spacer(Modifier.width(10.dp))
                        Word("CLEAR", pixel(11.sp, Ink.mid), touch = 6.dp) { query = "" }
                    }
                }
            }

            // Source tabs (shown when not actively typing a search query)
            if (query.isBlank()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ComposerTab.entries.forEach { t ->
                        val count = when (t) {
                            ComposerTab.LIKED -> likedPool.size
                            ComposerTab.RECENT -> recentPool.size
                            ComposerTab.OFFLINE -> offlinePool.size
                            ComposerTab.SETS -> sets.size
                        }
                        val active = tab == t
                        Column(
                            Modifier
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { tab = t })
                                .padding(vertical = 4.dp),
                        ) {
                            BasicText("${t.label} $count", style = pixel(12.sp, if (active) Ink.ink else Ink.dim))
                            Spacer(Modifier.height(3.dp))
                            Box(
                                Modifier
                                    .width(if (active) 24.dp else 0.dp)
                                    .height(1.5.dp)
                                    .background(if (active) Ink.ink else Color.Transparent),
                            )
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp).height(1.dp).background(Ink.line))
            }

            // Results / Library list
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 18.dp),
            ) {
                if (query.isNotBlank()) {
                    if (localMatches.isNotEmpty()) {
                        item(key = "hdr-local") { ComposerSectionHeader("IN YOUR LIBRARY") }
                        items(localMatches, key = { "loc-${it.id}" }) { s ->
                            ComposerSongRow(
                                song = s,
                                sig = sigs[s.id],
                                isQueued = s.id in queuedIds,
                                flash = justQueued[s.id],
                                onNext = {
                                    Sound.playNext(s)
                                    markFeedback(s.id, "NEXT ✓")
                                },
                                onAdd = {
                                    Sound.add(s)
                                    markFeedback(s.id, "ADDED ✓")
                                },
                            )
                        }
                    }
                    if (serverHits.isNotEmpty()) {
                        item(key = "hdr-server") { ComposerSectionHeader("YOUR SERVER") }
                        items(serverHits.take(20), key = { "srv-${it.id}" }) { s ->
                            ComposerSongRow(
                                song = s,
                                sig = sigs[s.id],
                                isQueued = s.id in queuedIds,
                                flash = justQueued[s.id],
                                onNext = {
                                    Sound.playNext(s)
                                    markFeedback(s.id, "NEXT ✓")
                                },
                                onAdd = {
                                    Sound.add(s)
                                    markFeedback(s.id, "ADDED ✓")
                                },
                            )
                        }
                    }
                    if (tubeHits.isNotEmpty()) {
                        item(key = "hdr-tube") { ComposerSectionHeader("YOUTUBE MUSIC") }
                        items(tubeHits.take(20), key = { "ytm-${it.id}" }) { s ->
                            ComposerSongRow(
                                song = s,
                                sig = sigs[s.id],
                                isQueued = s.id in queuedIds,
                                flash = justQueued[s.id],
                                onNext = {
                                    Sound.playNext(s)
                                    markFeedback(s.id, "NEXT ✓")
                                },
                                onAdd = {
                                    Sound.add(s)
                                    markFeedback(s.id, "ADDED ✓")
                                },
                            )
                        }
                    }
                    if (searching && serverHits.isEmpty() && tubeHits.isEmpty()) {
                        item(key = "searching") {
                            BasicText("searching...", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(vertical = 18.dp))
                        }
                    } else if (!searching && localMatches.isEmpty() && serverHits.isEmpty() && tubeHits.isEmpty()) {
                        item(key = "none") {
                            BasicText("no tracks found for \"${query.trim()}\"", style = pixel(12.sp, Ink.dim), modifier = Modifier.padding(vertical = 18.dp))
                        }
                    }
                } else {
                    when (tab) {
                        ComposerTab.LIKED, ComposerTab.RECENT, ComposerTab.OFFLINE -> {
                            val pool = when (tab) {
                                ComposerTab.LIKED -> likedPool
                                ComposerTab.RECENT -> recentPool
                                ComposerTab.OFFLINE -> offlinePool
                                ComposerTab.SETS -> emptyList()
                            }
                            if (pool.isNotEmpty()) {
                                item(key = "batch-${tab.name}") {
                                    Row(
                                        Modifier.fillMaxWidth().padding(vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        val takeBatch = pool.take(25)
                                        Word("NEXT ${takeBatch.size.coerceAtMost(10)}", pixel(11.sp, Ink.ink), touch = 6.dp) {
                                            Sound.addAll(pool.take(10), next = true)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        Word("+ ADD ${takeBatch.size}", pixel(11.sp, Ink.mid), touch = 6.dp) {
                                            Sound.addAll(takeBatch, next = false)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        Word("SHUFFLE + ${takeBatch.size}", pixel(11.sp, Ink.mid), touch = 6.dp) {
                                            Sound.addAll(pool.shuffled().take(25), next = false)
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                                items(pool, key = { "${tab.name}-${it.id}" }) { s ->
                                    ComposerSongRow(
                                        song = s,
                                        sig = sigs[s.id],
                                        isQueued = s.id in queuedIds,
                                        flash = justQueued[s.id],
                                        onNext = {
                                            Sound.playNext(s)
                                            markFeedback(s.id, "NEXT ✓")
                                        },
                                        onAdd = {
                                            Sound.add(s)
                                            markFeedback(s.id, "ADDED ✓")
                                        },
                                    )
                                }
                            } else {
                                item(key = "empty-${tab.name}") {
                                    BasicText(
                                        when (tab) {
                                            ComposerTab.LIKED -> "no liked tracks yet"
                                            ComposerTab.RECENT -> "no recent listening history yet"
                                            ComposerTab.OFFLINE -> "no offline tracks saved yet"
                                            ComposerTab.SETS -> ""
                                        },
                                        style = pixel(12.sp, Ink.dim),
                                        modifier = Modifier.padding(vertical = 20.dp),
                                    )
                                }
                            }
                        }

                        ComposerTab.SETS -> {
                            if (sets.isEmpty()) {
                                item(key = "sets-empty") {
                                    BasicText(
                                        "no saved sets yet · queue songs and tap \"save set\" in UP NEXT",
                                        style = pixel(12.sp, Ink.dim),
                                        modifier = Modifier.padding(vertical = 20.dp),
                                    )
                                }
                            } else {
                                items(sets, key = { it.id }) { list ->
                                    val expanded = expandedSetId == list.id
                                    val totalMs = remember(list.songs) { list.songs.sumOf { it.duration.coerceAtLeast(0) } }
                                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .border(1.dp, if (expanded) Ink.ink else Ink.line)
                                                .background(Ink.plate.copy(alpha = 0.28f))
                                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                                    expandedSetId = if (expanded) null else list.id
                                                })
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                BasicText(
                                                    list.name.uppercase(),
                                                    style = headline(17.sp, Ink.ink),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Spacer(Modifier.height(2.dp))
                                                BasicText(
                                                    "${list.songs.size} tracks${if (totalMs > 0) " · ${clock(totalMs)}" else ""} · ${if (expanded) "hide" else "inspect"}",
                                                    style = pixel(11.sp, Ink.mid),
                                                )
                                            }
                                            if (list.songs.isNotEmpty()) {
                                                Spacer(Modifier.width(10.dp))
                                                Word("NEXT ALL", pixel(11.sp, Ink.ink), touch = 6.dp) {
                                                    Sound.addAll(list.songs, next = true)
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                                Spacer(Modifier.width(10.dp))
                                                Word("+ ALL", pixel(11.sp, Ink.mid), touch = 6.dp) {
                                                    Sound.addAll(list.songs, next = false)
                                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                }
                                            }
                                        }
                                        if (expanded && list.songs.isNotEmpty()) {
                                            Column(Modifier.fillMaxWidth().padding(start = 10.dp, top = 4.dp)) {
                                                list.songs.forEach { s ->
                                                    ComposerSongRow(
                                                        song = s,
                                                        sig = sigs[s.id],
                                                        isQueued = s.id in queuedIds,
                                                        flash = justQueued[s.id],
                                                        onNext = {
                                                            Sound.playNext(s)
                                                            markFeedback(s.id, "NEXT ✓")
                                                        },
                                                        onAdd = {
                                                            Sound.add(s)
                                                            markFeedback(s.id, "ADDED ✓")
                                                        },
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
            }

            // Bottom live queue footer
            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Ink.black)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    val cur = now?.song
                    BasicText(
                        if (cur != null) "NOW: ${cur.title.uppercase()}" else "READY TO PLAY",
                        style = pixel(11.sp, Ink.ink),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    BasicText(
                        "$upcomingCount upcoming${if (upcomingMs > 0) " · ${clock(upcomingMs)}" else ""}",
                        style = pixel(11.sp, Ink.mid),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Box(
                    Modifier
                        .border(1.dp, Ink.ink)
                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onClose))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    BasicText("BACK TO QUEUE", style = pixel(11.sp, Ink.ink))
                }
            }
        }
    }
}

@Composable
private fun ComposerSectionHeader(title: String) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp)) {
        BasicText(title, style = pixel(11.sp, Ink.mid))
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
    }
}

@Composable
private fun ComposerSongRow(
    song: Song,
    sig: Automix.TrackSig?,
    isQueued: Boolean,
    flash: String?,
    onNext: () -> Unit,
    onAdd: () -> Unit,
) {
    val thumb by produceState<ImageBitmap?>(Images.cached(song.cover, 120), song.cover) {
        value = Images.cached(song.cover, 120)
        if (value == null && song.cover != null) value = Images.load(song.cover, 120)
    }
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(38.dp)
                .background(Ink.plate)
                .border(0.5.dp, Ink.line),
            contentAlignment = Alignment.Center,
        ) {
            val img = thumb
            if (img != null) {
                Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Sprite(PX_NOTE, Ink.dim, 1.5.dp)
            }
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            BasicText(
                song.title.uppercase(),
                style = headline(16.sp, if (isQueued) Ink.ink else Ink.mid),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                append(song.artist.lowercase())
                if (song.duration > 0) append(" · ${clock(song.duration)}")
                if (sig != null && (sig.bpm > 0 || sig.camelot != null)) {
                    val b = listOfNotNull(sig.bpm.takeIf { it > 0 }?.toString(), sig.camelot).joinToString(" ")
                    if (b.isNotEmpty()) append(" · $b")
                }
                if (isQueued && flash == null) append(" · in queue")
            }
            BasicText(
                meta,
                style = pixel(11.sp, if (flash != null) Ink.ink else Ink.dim),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        if (flash != null) {
            BasicText(flash, style = pixel(11.sp, Ink.ink), modifier = Modifier.padding(end = 6.dp))
        }
        Box(
            Modifier
                .border(1.dp, Ink.line)
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onNext))
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            BasicText("NEXT", style = pixel(10.sp, Ink.ink))
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier
                .border(1.dp, Ink.ink.copy(alpha = 0.7f))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onAdd))
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            BasicText("+ ADD", style = pixel(10.sp, Ink.ink))
        }
    }
}
