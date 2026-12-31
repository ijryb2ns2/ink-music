package app.ink.music

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/** What's pushed over the places: a record, a show, find, settings. */
sealed class Page {
    data class Record(val album: Album) : Page()
    data class Show(val show: Podcasts.Show) : Page()
    /** An artist: by name (your server's), with YouTube Music's id where it's known. */
    data class Artist(val name: String, val id: String = "") : Page()
    data object Find : Page()
    data object Settings : Page()
    /** One of settings' pages: music, look, sound, listening, about. */
    data class SettingsPart(val part: String) : Page()
    data class Year(val tab: String = "year") : Page()
    data class LocalList(val id: String, val name: String) : Page()
    data class ServerList(val id: String, val name: String) : Page()
    data object Loved : Page()
    data object Kept : Page()
    data object Duplicates : Page()
}

/** The pages pushed over the places (back closes the top one), the pairing page, the place shown. */
object Pages {
    val stack = mutableStateListOf<Page>()
    var place by mutableStateOf("listen")
    var pairing by mutableStateOf(false)
    var player by mutableStateOf(false)
    /** Up next, open over the player or mini player. */
    var queue by mutableStateOf(false)
    /** The compact floating NOW drawer from the mini player's NOW button. */
    var nowOpen by mutableStateOf(false)
    /** Official Music Video theater overlay target song. */
    var mvSong by mutableStateOf<Song?>(null)
    /** The top page's frost, for the mini player's soft edge over it. */
    var frost by mutableStateOf<HazeState?>(null)
    fun open(p: Page) { stack += p }
    fun close() { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1) }
}

/** The places, as the phone's (its albums are your server's records); find and settings open over them, as there. */
val PLACES = listOf("listen", "ink", "albums", "radio", "podcasts", "lists", "download")

/** How far down a place's own words start: under the bar with the place's word + quick tabs. */
private val HEAD = 96.dp

/**
 * The places, as the phone's: one swiped to the next; the place you're on one big word at the top with its chevron (a
 * tap drops every place down as big words, ink's menu), a scrollable quick-place strip underneath, and find at the right.
 * The mini player at the foot, the player over all.
 */
@Composable
fun Places() {
    val now by Sound.now.collectAsState()
    val hidden by PlaceFilter.hidden.collectAsState()
    val shownPlaces = remember(hidden) { PlaceFilter.visiblePlaces() }
    LaunchedEffect(shownPlaces) { if (Pages.place !in shownPlaces) Pages.place = shownPlaces.first() }
    var menu by remember { mutableStateOf(false) }
    val foot = if (now != null) 120.dp else 30.dp
    val pager = rememberPagerState(shownPlaces.indexOf(Pages.place).coerceAtLeast(0)) { shownPlaces.size }
    val scope = rememberCoroutineScope()
    LaunchedEffect(pager, shownPlaces) {
        snapshotFlow { pager.currentPage }.collect { idx -> shownPlaces.getOrNull(idx)?.let { Pages.place = it }; menu = false }
    }
    LaunchedEffect(Pages.place, shownPlaces) {
        val i = shownPlaces.indexOf(Pages.place)
        if (i >= 0 && i != pager.currentPage) pager.animateScrollToPage(i, animationSpec = tween(Motion.ENTER, easing = Motion.expo))
    }
    val activeArt = rememberCover(now?.song?.cover, 200)
    val glowColor by animateColorAsState(
        if (now != null && activeArt != null) activeArt.accent.copy(alpha = 0.14f) else Color.Transparent,
        tween(450),
        label = "ambientGlow",
    )
    val frost = rememberHazeState()
    Box(Modifier.fillMaxSize()) {
        if (glowColor.alpha > 0.005f) {
            Box(
                Modifier.fillMaxWidth().height(280.dp)
                    .background(Brush.verticalGradient(listOf(glowColor, Color.Transparent))),
            )
        }
        Box(Modifier.fillMaxSize().hazeSource(frost).windowInsetsPadding(WindowInsets.safeDrawing)) {
            HorizontalPager(pager, Modifier.fillMaxSize(), key = { shownPlaces[it] },
                flingBehavior = PagerDefaults.flingBehavior(pager, snapAnimationSpec = tween(Motion.ENTER, easing = Motion.expo))) { i ->
                when (shownPlaces[i]) {
                    "listen" -> ListenPlace(HEAD, foot)
                    "albums" -> RecordsPlace(HEAD, foot)
                    "ink" -> InkPlace(HEAD, foot)
                    "podcasts" -> PodcastsPlace(HEAD, foot)
                    "radio" -> RadioPlace(HEAD, foot)
                    "lists" -> ListsPlace(HEAD, foot)
                    "download" -> DownloadPlace(HEAD, foot)
                }
            }
        }
        // the bar on translucent black: the place's word and its chevron, find, and quick place tabs
        Column(Modifier.fillMaxWidth().background(Ink.black.copy(alpha = 0.90f)).windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { menu = !menu }),
                    verticalAlignment = Alignment.CenterVertically) {
                    AnimatedContent(Pages.place, label = "place",
                        transitionSpec = { fadeIn(tween(Motion.ENTER, easing = Motion.expo)) togetherWith fadeOut(tween(Motion.EXIT)) },
                    ) { t -> BasicText(t.uppercase(), style = headline(26.sp)) }
                    Spacer(Modifier.width(10.dp))
                    // the menu's chevron: down while shut, up while open
                    val turn by animateFloatAsState(if (menu) 180f else 0f, tween(Motion.ENTER, easing = Motion.expo), label = "chevron")
                    Sprite(CLOSE, Ink.mid, 2.dp, Modifier.graphicsLayer { rotationZ = turn })
                }
                Word("find", pixel(14.sp, Ink.mid), touch = 8.dp) { menu = false; Pages.open(Page.Find) }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                shownPlaces.forEachIndexed { i, p ->
                    val selected = p == Pages.place
                    Column(
                        Modifier.clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                            menu = false
                            scope.launch { pager.animateScrollToPage(i, animationSpec = tween(Motion.ENTER, easing = Motion.expo)) }
                        }).padding(vertical = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BasicText(p, style = pixel(12.sp, if (selected) Ink.ink else Ink.dim))
                        Spacer(Modifier.height(3.dp))
                        Box(Modifier.width(16.dp).height(2.dp).background(if (selected) Ink.ink else Color.Transparent))
                    }
                }
            }
            // what goes up behind the bar softens just under it
            Box(Modifier.fillMaxWidth().height(BAND).softEdge(frost, towardBottom = false))
        }
        // the places, dropped down under the word: big, the one you're on lit, each arriving in turn; a tap goes there,
        // a tap anywhere else folds it away. Black, never a frosted panel
        AnimatedVisibility(menu, modifier = Modifier.windowInsetsPadding(WindowInsets.statusBars).padding(top = 52.dp),
            enter = expandVertically(tween(Motion.ENTER, easing = Motion.expo), expandFrom = Alignment.Top) + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = shrinkVertically(tween(Motion.EXIT, easing = Motion.expo), shrinkTowards = Alignment.Top) + fadeOut(tween(Motion.EXIT, easing = Motion.expo))) {
            val menuFrost = rememberFrost()
            Column(Modifier.fillMaxSize().hazeSource(menuFrost).background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) { menu = false }
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = foot)) {
                shownPlaces.forEachIndexed { i, p ->
                    Word(p.uppercase(), headline(48.sp, if (p == Pages.place) Ink.ink else Ink.mid), Modifier.arrive(i, menu), touch = 4.dp) {
                        menu = false
                        scope.launch { pager.animateScrollToPage(i, animationSpec = tween(Motion.ENTER, easing = Motion.expo)) }
                    }
                }
                Spacer(Modifier.height(24.dp))
                Word("settings", pixel(14.sp, Ink.mid), Modifier.arrive(shownPlaces.size, menu), touch = 8.dp) { menu = false; Pages.open(Page.Settings) }
                Word("your year", pixel(14.sp, Ink.mid), Modifier.arrive(shownPlaces.size + 1, menu), touch = 8.dp) { menu = false; Pages.open(Page.Year("year")) }
                Word("history", pixel(14.sp, Ink.mid), Modifier.arrive(shownPlaces.size + 2, menu), touch = 8.dp) { menu = false; Pages.open(Page.Year("history")) }
                Row(Modifier.arrive(shownPlaces.size + 3, menu).padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    BasicText("made by ", style = pixel(12.sp, Ink.dim))
                    Word("ink", pixel(12.sp, Ink.mid), touch = 8.dp) { openLink("https://inkhome.app") }
                }
            }
        }
        Pages.stack.lastOrNull()?.let { p ->
            key(p) {
                when (p) {
                    is Page.Record -> Record(p.album) { Pages.close() }
                    is Page.Show -> PageFrost { ShowPage(p.show, foot) { Pages.close() } }
                    is Page.Artist -> PageFrost { ArtistPage(p.name, p.id) { Pages.close() } }
                    Page.Find -> Over("find") { FindPlace(HEAD, foot) }
                    Page.Settings -> PageFrost { SettingsPage(null) { Pages.close() } }
                    is Page.SettingsPart -> PageFrost { SettingsPage(p.part) { Pages.close() } }
                    is Page.Year -> PageFrost { YearPage(p.tab) { Pages.close() } }
                    is Page.LocalList -> PageFrost { ListDetailPage("local", p.id, p.name) { Pages.close() } }
                    is Page.ServerList -> PageFrost { ListDetailPage("server", p.id, p.name) { Pages.close() } }
                    Page.Loved -> PageFrost { ListDetailPage("loved", "loved", "loved") { Pages.close() } }
                    Page.Kept -> PageFrost { KeptPage { Pages.close() } }
                    Page.Duplicates -> PageFrost { DuplicatesPage { Pages.close() } }
                }
            }
        }
        if (Pages.pairing) Pairing { Pages.pairing = false }
        // the mini player rises in; the floating NOW drawer and full player open over everything
        var last by remember { mutableStateOf(now) }
        if (now != null) last = now
        AnimatedVisibility(Pages.nowOpen && !Pages.player && now != null,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it / 4 } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it / 4 } + fadeOut(tween(Motion.EXIT, easing = Motion.expo))) {
            last?.let { n ->
                NowPanel(
                    n = now ?: n,
                    onClose = { Pages.nowOpen = false },
                    onOpenPlayer = { Pages.nowOpen = false; Pages.player = true },
                )
            }
        }
        AnimatedVisibility(now != null, Modifier.align(Alignment.BottomCenter),
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it / 3 } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it / 3 } + fadeOut(tween(Motion.EXIT, easing = Motion.expo))) {
            last?.let { n -> CompositionLocalProvider(LocalFrost provides (Pages.frost ?: frost)) { MiniPlayer(n) { Pages.nowOpen = false; Pages.player = true } } }
        }
        AnimatedVisibility(Pages.queue && !Pages.player,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { (it * .06f).toInt() } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { (it * .04f).toInt() } + fadeOut(tween(Motion.EXIT, easing = Motion.expo))) {
            QueuePage(startComposing = Sound.songs.value.isEmpty()) { Pages.queue = false }
        }
        AnimatedVisibility(Pages.player && now != null,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it } + fadeOut(tween(Motion.EXIT, easing = Motion.expo))) {
            last?.let { n -> Player(now ?: n) { Pages.player = false } }
        }
        SongMenuOverlay()
        AnimatedVisibility(
            Pages.mvSong != null,
            enter = slideInVertically(tween(Motion.ENTER, easing = Motion.expo)) { it / 6 } + fadeIn(tween(Motion.ENTER, easing = Motion.expo)),
            exit = slideOutVertically(tween(Motion.EXIT, easing = Motion.expo)) { it / 6 } + fadeOut(tween(Motion.EXIT, easing = Motion.expo)),
        ) {
            Pages.mvSong?.let { mvTarget ->
                MvPlayerOverlay(song = mvTarget, onClose = { Pages.mvSong = null })
            }
        }
    }
}

/** Wraps an overlay page so MiniPlayer's soft edge samples the active page instead of bleeding the background tab through. */
@Composable
private fun PageFrost(content: @Composable () -> Unit) {
    val frost = rememberFrost()
    Box(Modifier.fillMaxSize().hazeSource(frost)) { content() }
}

/** A page over the places (find, settings): its word at the top as a place's, the close arrow at the right. */
@Composable
private fun Over(name: String, content: @Composable () -> Unit) {
    val frost = rememberFrost()
    Box(Modifier.fillMaxSize().background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
        Box(Modifier.fillMaxSize().hazeSource(frost).windowInsetsPadding(WindowInsets.safeDrawing)) { content() }
        Column(Modifier.fillMaxWidth().background(Ink.black).windowInsetsPadding(WindowInsets.statusBars)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(name.uppercase(), style = headline(26.sp), modifier = Modifier.weight(1f))
                Pixel(CLOSE, "close", Ink.mid) { Pages.close() }
            }
            Box(Modifier.fillMaxWidth().height(BAND).softEdge(frost, towardBottom = false))
        }
    }
}

/** A shelf's name: small, in pixels, at 70%. */
@Composable
fun Label(text: String, modifier: Modifier = Modifier) {
    BasicText(text.lowercase(), style = pixel(12.sp, Ink.mid), modifier = modifier.padding(top = 26.dp, bottom = 10.dp))
}

/** A name and whose under it, as in a list. */
@Composable
fun Named(title: String, by: String, lit: Boolean = false, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val tap = felt(then = onClick)
    val mod = if (onLongClick != null) {
        Modifier.fillMaxWidth().combinedClickable(
            remember { MutableInteractionSource() },
            indication = null,
            hapticFeedbackEnabled = false,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            },
            onClick = tap,
        )
    } else {
        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = tap)
    }
    Column(mod.padding(vertical = 8.dp)) {
        BasicText(title.uppercase(), style = headline(18.sp, if (lit) Ink.ink else Ink.ink.copy(alpha = .92f)), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (by.isNotEmpty()) BasicText(by.lowercase(), style = pixel(12.sp, Ink.mid), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** A row of words to choose between, the chosen lit. */
@Composable
fun Choose(options: List<String>, chosen: String, onPick: (String) -> Unit) {
    Row(Modifier.padding(top = 4.dp)) {
        for (o in options) Word(o, pixel(14.sp, if (o == chosen) Ink.ink else Ink.dim), Modifier.padding(end = 22.dp), touch = 8.dp) { onPick(o) }
    }
}
