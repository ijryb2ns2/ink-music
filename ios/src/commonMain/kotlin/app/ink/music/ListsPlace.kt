package app.ink.music

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * LISTS place (matching Desktop ListsPage & Android Lists): LIST / GRID toggle, LOVED (unified Ink Music + YouTube
 * Music likes + Server stars), YOUR YEAR (`2026 STARTS NOW`), HISTORY (unified listening history), local lists on
 * this device (HereLists + NEW > A NAME FOR IT), server playlists, and YouTube Music playlists.
 */
@Composable
fun ListsPlace(top: Dp, foot: Dp) {
    var grid by remember { mutableStateOf(Store.get("lists.grid") == "1") }
    fun setGrid(on: Boolean) { grid = on; Store.set("lists.grid", if (on) "1" else "0") }

    val account by Server.account.collectAsState()
    val serverLists by Server.playlists.collectAsState()
    val hereLists by HereLists.all.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val lovedSongsState by Loved.songs.collectAsState()
    val who by Tube.who.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val tubeHistory by Tube.history.collectAsState()
    val heardTick by Heard.changed.collectAsState()
    val syncTick by Together.changed.collectAsState()

    LaunchedEffect(account) { if (account != null) Server.readPlaylists() }
    LaunchedEffect(who) { if (who != null && tubeLib == null) Here.off { Tube.readLibrary() } }

    val loved = remember(lovedIds, lovedSongsState, tubeLib) { Loved.all(tubeLib?.liked.orEmpty()) }
    val yearMinutes by produceState(0L, heardTick, syncTick) {
        value = Here.off { YearStats.of(Heard.all()).minutes }
    }
    val historyCount by produceState(0, heardTick, syncTick, tubeHistory) {
        value = Here.off { (Heard.all().size + tubeHistory.size) }
    }
    val tubeLists = tubeLib?.lists.orEmpty()
    val keptSongs by Offline.songs.collectAsState()
    val keepingIds by Offline.keeping.collectAsState()
    val keptBytes by Offline.bytes.collectAsState()
    val keptSaid = remember(keptSongs.size, keepingIds.size, keptBytes) {
        when {
            keepingIds.isNotEmpty() && keptSongs.isEmpty() -> "keeping ${keepingIds.size}..."
            keptSongs.isEmpty() -> "none yet · offline"
            else -> buildString {
                append("${keptSongs.size} ${if (keptSongs.size == 1) "song" else "songs"} · ${LoveKeeping.said(keptBytes).removePrefix("about ")}")
                if (keepingIds.isNotEmpty()) append(" · +${keepingIds.size}")
            }
        }
    }
    val year = today().year

    if (grid) {
        LazyVerticalGrid(
            GridCells.Adaptive(172.dp),
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top - 8.dp, bottom = foot),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "view") {
                ListsViewHeader(grid, ::setGrid)
            }
            item(key = "loved") {
                ListTileBox(
                    title = "loved",
                    said = "${loved.size} ${if (loved.size == 1) "song" else "songs"}",
                    onClick = { Pages.open(Page.Loved) },
                ) {
                    MosaicArt(loved, "loved")
                }
            }
            item(key = "kept") {
                ListTileBox(
                    title = "kept on this phone",
                    said = keptSaid,
                    onClick = { Pages.open(Page.Kept) },
                ) {
                    MosaicArt(keptSongs, "offline")
                }
            }
            item(key = "year") {
                ListTileBox(
                    title = "your year",
                    said = if (yearMinutes > 0) "${formatComma(yearMinutes)} minutes so far" else "starts now",
                    onClick = { Pages.open(Page.Year("year")) },
                ) {
                    Box(
                        Modifier.fillMaxSize().background(Ink.black).border(1.dp, Ink.line).padding(12.dp),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        BasicText(year.toString(), style = headline(42.sp))
                    }
                }
            }
            item(key = "history") {
                ListTileBox(
                    title = "history",
                    said = if (historyCount > 0) "$historyCount plays recorded" else "ink & youtube music",
                    onClick = { Pages.open(Page.Year("history")) },
                ) {
                    Box(
                        Modifier.fillMaxSize().background(Ink.plate).border(1.dp, Ink.line).padding(12.dp),
                        contentAlignment = Alignment.BottomStart,
                    ) {
                        BasicText("HEARD", style = headline(30.sp))
                    }
                }
            }
            items(hereLists, key = { it.id }) { m ->
                ListTileBox(
                    title = m.name,
                    said = "${m.songs.size} ${if (m.songs.size == 1) "song" else "songs"}",
                    onClick = { Pages.open(Page.LocalList(m.id, m.name)) },
                ) {
                    MosaicArt(m.songs, m.name)
                }
            }
            item(span = { GridItemSpan(maxLineSpan) }, key = "new") {
                NewListPrompt { name ->
                    val m = HereLists.make(name, emptyList())
                    Pages.open(Page.LocalList(m.id, m.name))
                }
            }
            items(serverLists, key = { "srv:" + it.id }) { p ->
                ListTileBox(
                    title = p.name,
                    said = "${p.count} ${if (p.count == 1) "song" else "songs"} · server",
                    onClick = { Pages.open(Page.ServerList(p.id, p.name)) },
                ) {
                    if (p.cover != null) Cover(p.cover, 400, p.name, Modifier.fillMaxSize())
                    else LetterTile(p.name)
                }
            }
            items(tubeLists, key = { "yt:" + it.id }) { a ->
                ListTileBox(
                    title = a.title,
                    said = listOf("youtube music", a.artist.lowercase()).filter { it.isNotEmpty() }.joinToString(" · "),
                    onClick = { Pages.open(Page.Record(a)) },
                ) {
                    if (a.cover != null) Cover(a.cover, 400, a.title, Modifier.fillMaxSize())
                    else LetterTile(a.title)
                }
            }
        }
    } else {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top - 8.dp, bottom = foot),
        ) {
            item(key = "view") { ListsViewHeader(grid, ::setGrid) }
            item(key = "loved") {
                Row(
                    Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Pages.open(Page.Loved) }).padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Sprite(HEART, RED, 3.dp, Modifier.padding(end = 12.dp))
                    Column {
                        BasicText("LOVED", style = headline(22.sp))
                        BasicText("${loved.size} ${if (loved.size == 1) "song" else "songs"} · ink & youtube music", style = pixel(12.sp, Ink.mid))
                    }
                }
            }
            item(key = "kept") {
                Named("kept on this phone", keptSaid, lit = keepingIds.isNotEmpty()) {
                    Pages.open(Page.Kept)
                }
            }
            item(key = "year") {
                Named("your year", if (yearMinutes > 0) "${formatComma(yearMinutes)} minutes so far" else "starts now") {
                    Pages.open(Page.Year("year"))
                }
            }
            item(key = "history") {
                Named("history", if (historyCount > 0) "$historyCount plays recorded · ink & youtube music" else "listening history (ink & youtube music)") {
                    Pages.open(Page.Year("history"))
                }
            }
            item(key = "here-label") { Label("here, on this device") }
            items(hereLists, key = { it.id }) { m ->
                Named(m.name, "${m.songs.size} ${if (m.songs.size == 1) "song" else "songs"}") {
                    Pages.open(Page.LocalList(m.id, m.name))
                }
            }
            item(key = "new") {
                NewListPrompt { name ->
                    val m = HereLists.make(name, emptyList())
                    Pages.open(Page.LocalList(m.id, m.name))
                }
            }
            if (serverLists.isNotEmpty()) {
                item(key = "srv-label") { Label("on your server") }
                items(serverLists, key = { "srv:" + it.id }) { p ->
                    Named(p.name, "${p.count} ${if (p.count == 1) "song" else "songs"}") {
                        Pages.open(Page.ServerList(p.id, p.name))
                    }
                }
            }
            if (tubeLists.isNotEmpty()) {
                item(key = "yt-label") { Label("on youtube music") }
                items(tubeLists, key = { "yt:" + it.id }) { a ->
                    Named(a.title, a.artist.ifEmpty { "youtube music" }) { Pages.open(Page.Record(a)) }
                }
            }
        }
    }
}

@Composable
private fun ListsViewHeader(grid: Boolean, onGrid: (Boolean) -> Unit) {
    Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Word("list", pixel(14.sp, if (!grid) Ink.ink else Ink.dim), touch = 8.dp) { onGrid(false) }
        Word("grid", pixel(14.sp, if (grid) Ink.ink else Ink.dim), touch = 8.dp) { onGrid(true) }
    }
}

@Composable
private fun ListTileBox(title: String, said: String, onClick: () -> Unit, art: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onClick))) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Ink.black)) { art() }
        Spacer(Modifier.height(8.dp))
        UnderCover(title, said, pixel(12.sp, Ink.mid))
    }
}

@Composable
private fun MosaicArt(songs: List<Song>, name: String) {
    val four = remember(songs) { songs.distinctBy { it.albumId.ifEmpty { it.id } }.take(4) }
    when {
        four.size == 4 -> Column(Modifier.fillMaxSize()) {
            four.chunked(2).forEach { row ->
                Row(Modifier.weight(1f)) {
                    row.forEach { s -> Cover(s.cover, 320, s.album.ifEmpty { s.title }, Modifier.weight(1f).aspectRatio(1f)) }
                }
            }
        }
        four.isNotEmpty() -> Cover(four[0].cover, 480, four[0].album.ifEmpty { four[0].title }, Modifier.fillMaxSize())
        else -> LetterTile(name)
    }
}

@Composable
private fun LetterTile(name: String) {
    Box(Modifier.fillMaxSize().background(Ink.plate).padding(12.dp), contentAlignment = Alignment.BottomStart) {
        BasicText(name.uppercase(), style = headline(20.sp, Ink.mid), maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun NewListPrompt(onMake: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicText("NEW > ", style = pixel(13.sp, Ink.mid))
            Box(Modifier.weight(1f)) {
                if (name.isEmpty()) BasicText("A NAME FOR IT", style = pixel(13.sp, Ink.dim))
                BasicTextField(
                    name,
                    { name = it },
                    singleLine = true,
                    textStyle = pixel(13.sp, Ink.ink),
                    cursorBrush = SolidColor(Ink.ink),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (name.isNotBlank()) {
                Word("CREATE", pixel(13.sp, Ink.ink), touch = 6.dp) {
                    val clean = name.trim()
                    name = ""
                    if (clean.isNotEmpty()) onMake(clean)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
    }
}

/**
 * Detail page for LOVED, a local playlist (HereLists), or a server playlist.
 */
@Composable
fun ListDetailPage(kind: String, id: String, title: String, onClose: () -> Unit) {
    val lovedIds by Loved.ids.collectAsState()
    val lovedSongsState by Loved.songs.collectAsState()
    val lovedSort by Loved.sort.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val hereLists by HereLists.all.collectAsState()
    val who by Tube.who.collectAsState()
    val account by Server.account.collectAsState()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var sureDelete by remember { mutableStateOf(false) }

    LaunchedEffect(kind, who, account) {
        if (kind == "loved") {
            if (who != null) Here.off { Tube.refreshLiked() }
            if (account != null) Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
        }
    }

    val serverSongs by produceState<List<Song>?>(null, kind, id) {
        value = if (kind == "server") {
            val remote = runCatching { Server.playlistSongs(id) }.getOrDefault(emptyList())
            if (remote.isNotEmpty()) remote else Offline.songsForPlaylist("server", id)
        } else null
    }
    val mine = if (kind == "local") hereLists.firstOrNull { it.id == id } else null
    val songs: List<Song> = when (kind) {
        "loved" -> remember(lovedIds, lovedSongsState, tubeLib, lovedSort) { Loved.sorted(Loved.all(tubeLib?.liked.orEmpty()), lovedSort) }
        "local" -> mine?.songs.orEmpty()
        else -> serverSongs.orEmpty()
    }
    val dupExtraCount = remember(kind, lovedIds, lovedSongsState, tubeLib) {
        if (kind == "loved") Loved.findDuplicates(tubeLib?.liked.orEmpty()).sumOf { it.extras.size } else 0
    }
    val shownName = mine?.name ?: title
    val now by Sound.now.collectAsState()
    val sigs by Automix.signatures.collectAsState()
    var filterOpen by remember { mutableStateOf(false) }
    var filterText by remember { mutableStateOf("") }
    var listSort by remember { mutableStateOf(0) } // 0=default, 1=title, 2=artist, 3=duration
    val shownSongs = remember(songs, filterText, listSort, kind) {
        val q = filterText.trim().lowercase()
        val filtered = if (q.isEmpty()) songs else songs.filter {
            q in it.title.lowercase() || q in it.artist.lowercase() || q in it.album.lowercase()
        }
        if (kind == "loved") filtered else when (listSort) {
            1 -> filtered.sortedBy { it.title.lowercase() }
            2 -> filtered.sortedBy { it.artist.lowercase() }
            3 -> filtered.sortedByDescending { it.duration }
            else -> filtered
        }
    }
    val leadArt = rememberCover(songs.firstOrNull { !it.cover.isNullOrBlank() }?.cover, 300)
    val listState = rememberLazyListState()
    val scrollFraction by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / 340f).coerceIn(0f, 1f)
        }
    }

    Box(Modifier.fillMaxSize().background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
        AmbientHeaderGlow(leadArt?.accent, scrollFraction, height = 280.dp)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(
                    if (scrollFraction > 0.7f) shownName.uppercase() else if (kind == "loved") "LOVED" else "LIST",
                    style = pixel(12.sp, if (scrollFraction > 0.7f) Ink.ink else Ink.mid),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 120.dp)) {
                item(key = "head") {
                    Column(Modifier.padding(bottom = 16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BasicText(shownName.uppercase(), style = headline(42.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            if (kind == "loved") {
                                Spacer(Modifier.width(14.dp))
                                Sprite(HEART, RED, 5.dp)
                            }
                        }
                        BasicText(
                            if (filterText.isNotBlank()) "${shownSongs.size} of ${songs.size} songs · ${clock(shownSongs.sumOf { it.duration })}"
                            else "${songs.size} ${if (songs.size == 1) "song" else "songs"} · ${clock(songs.sumOf { it.duration })}",
                            style = pixel(12.sp, Ink.mid),
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (shownSongs.isNotEmpty()) {
                                Box(
                                    Modifier.background(Ink.ink)
                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(shownSongs, 0) })
                                        .padding(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    BasicText("PLAY", style = pixel(12.sp, Ink.black))
                                }
                                Word("SHUFFLE", pixel(13.sp, Ink.mid), touch = 6.dp) { Sound.play(shownSongs.shuffled(), 0) }
                                if (shownSongs.size > 1) {
                                    Word("MIX RADIO", pixel(12.sp, Ink.mid), touch = 6.dp) {
                                        Sound.playMixRadio(shownSongs.first(), shownSongs)
                                    }
                                }
                                KeepOfflineWord(
                                    shownSongs,
                                    size = 12.sp,
                                    upper = true,
                                    onKeep = if (kind != "loved") ({ Offline.recordPlaylist(kind, id, shownName, shownSongs) }) else null,
                                )
                            }
                            if (kind == "loved") {
                                Word(
                                    if (dupExtraCount > 0) "DUPLICATES ($dupExtraCount)" else "DUPLICATES",
                                    pixel(12.sp, if (dupExtraCount > 0) Ink.ink else Ink.mid),
                                    touch = 6.dp,
                                ) { Pages.open(Page.Duplicates) }
                            }
                            if (kind == "local" && who != null && songs.isNotEmpty()) {
                                Word("SAVE TO YT MUSIC", pixel(12.sp, Ink.mid), touch = 6.dp) {
                                    status = "saving to youtube music..."
                                    scope.launch {
                                        val made = Here.off { Tube.makePlaylist(shownName, songs) }
                                        status = if (made != null) "saved to youtube music" else "couldn't save to youtube music"
                                    }
                                }
                            }
                            if (kind == "local") {
                                Word(
                                    if (sureDelete) "DELETE: SURE?" else "DELETE",
                                    pixel(12.sp, if (sureDelete) RED else Ink.dim),
                                    touch = 6.dp,
                                ) {
                                    if (!sureDelete) sureDelete = true else { HereLists.delete(id); onClose() }
                                }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (songs.isNotEmpty()) {
                                Word(
                                    if (filterOpen) "HIDE FIND" else "FIND",
                                    pixel(12.sp, if (filterOpen || filterText.isNotEmpty()) Ink.ink else Ink.dim),
                                    touch = 6.dp,
                                ) {
                                    filterOpen = !filterOpen
                                    if (!filterOpen) filterText = ""
                                }
                            }
                            if (kind == "loved") {
                                Loved.Sort.entries.forEach { s ->
                                    Word(
                                        s.label,
                                        pixel(12.sp, if (lovedSort == s) Ink.ink else Ink.dim),
                                        touch = 6.dp,
                                    ) { Loved.setSort(s) }
                                }
                            } else if (songs.size > 1) {
                                listOf("order" to 0, "title" to 1, "artist" to 2, "time" to 3).forEach { (label, m) ->
                                    Word(
                                        label.uppercase(),
                                        pixel(12.sp, if (listSort == m) Ink.ink else Ink.dim),
                                        touch = 6.dp,
                                    ) { listSort = m }
                                }
                            }
                        }
                        if (filterOpen) {
                            Spacer(Modifier.height(8.dp))
                            BasicTextField(
                                filterText,
                                { filterText = it },
                                singleLine = true,
                                textStyle = pixel(13.sp, Ink.ink),
                                cursorBrush = SolidColor(Ink.ink),
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                decorationBox = { inner ->
                                    Box {
                                        if (filterText.isEmpty()) BasicText("filter by song, artist, or album", style = pixel(13.sp, Ink.dim))
                                        inner()
                                    }
                                },
                            )
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                        }
                        status?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp)) }
                    }
                }
                if (kind == "server" && serverSongs == null) {
                    item(key = "loading") { TracklistSkeleton(rows = 7, withLeadingNumber = true) }
                } else if (shownSongs.isEmpty()) {
                    item(key = "empty") {
                        BasicText(
                            when {
                                filterText.isNotBlank() -> "no matching songs in this list"
                                kind == "loved" -> "tap the heart on any song, or like songs on youtube music"
                                else -> "no songs here yet"
                            },
                            style = pixel(12.sp, Ink.mid),
                        )
                    }
                } else {
                    itemsIndexed(shownSongs, key = { i, s -> s.id + ":" + i }) { i, s ->
                        val playing = now?.song?.id == s.id
                        val sig = sigs[s.id]
                        val haptic = LocalHapticFeedback.current
                        val canRemoveFromLocal = kind == "local" && filterText.isBlank() && listSort == 0
                        val tap = felt { Sound.play(shownSongs, i) }
                        Row(
                            Modifier.fillMaxWidth()
                                .combinedClickable(
                                    remember { MutableInteractionSource() },
                                    indication = null,
                                    hapticFeedbackEnabled = false,
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        SongMenu.open(
                                            s,
                                            extraLabel = if (canRemoveFromLocal) "REMOVE FROM LIST" else null,
                                            onExtra = if (canRemoveFromLocal) ({ HereLists.remove(id, i) }) else null,
                                        )
                                    },
                                    onClick = tap,
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            BasicText((i + 1).toString().padStart(2, '0'), style = pixel(12.sp, if (playing) Ink.ink else Ink.dim), modifier = Modifier.width(34.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(s.title.uppercase(), style = headline(17.sp, if (playing) Ink.ink else Ink.ink.copy(alpha = .92f)), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = buildString {
                                    append(s.artist.lowercase())
                                    if (sig != null && (sig.bpm > 0 || sig.camelot != null)) {
                                        append("  ·  ")
                                        append(listOfNotNull(sig.bpm.takeIf { it > 0 }?.toString(), sig.camelot).joinToString(" "))
                                    }
                                }
                                BasicText(sub, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            KeepOfflineWord(listOf(s), size = 11.sp, compact = true, modifier = Modifier.padding(end = 6.dp))
                            Heart(s, 2.dp, alwaysRed = (kind == "loved"))
                            if (kind == "local" && filterText.isBlank() && listSort == 0) {
                                Word("x", pixel(12.sp, Ink.dim), touch = 8.dp) { HereLists.remove(id, i) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Duplicate loved-song finder & cleaner: detects tracks duplicated across different IDs (MV vs official album,
 * Clean vs Explicit, Server vs YouTube Music), pre-selects the best version to keep, and syncs unlikes back.
 */
@Composable
fun DuplicatesPage(onClose: () -> Unit) {
    val lovedIds by Loved.ids.collectAsState()
    val lovedSongsState by Loved.songs.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val who by Tube.who.collectAsState()
    val account by Server.account.collectAsState()
    val scope = rememberCoroutineScope()
    var syncing by remember { mutableStateOf(false) }
    var sureAll by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(who, account) {
        if (who != null) Here.off { Tube.refreshLiked() }
        if (account != null) Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
    }

    val groups = remember(lovedIds, lovedSongsState, tubeLib) {
        Loved.findDuplicates(tubeLib?.liked.orEmpty())
    }
    val totalExtras = remember(groups) { groups.sumOf { it.extras.size } }

    fun songMeta(s: Song): String = listOfNotNull(
        s.artist.lowercase().takeIf { it.isNotBlank() },
        s.album.lowercase().takeIf { it.isNotBlank() },
        if (s.kind == "youtube") "youtube" else "server",
        s.duration.takeIf { it > 0L }?.let(::clock),
    ).joinToString(" · ")

    Box(Modifier.fillMaxSize().background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("DUPLICATE CLEANUP", style = pixel(12.sp, Ink.mid), modifier = Modifier.weight(1f))
                Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 120.dp)) {
                item(key = "head") {
                    Column(Modifier.padding(bottom = 16.dp)) {
                        BasicText("DUPLICATES", style = headline(40.sp))
                        BasicText(
                            if (totalExtras == 0) "no duplicate loved songs found across ink, youtube music, or your server"
                            else "${groups.size} ${if (groups.size == 1) "song" else "songs"} with $totalExtras extra ${if (totalExtras == 1) "copy" else "copies"} (mv vs album, clean vs explicit, server vs youtube)",
                            style = pixel(12.sp, Ink.mid),
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (totalExtras > 0) {
                                Word(
                                    if (sureAll) "TAP AGAIN: REMOVE ALL $totalExtras" else "REMOVE ALL $totalExtras",
                                    pixel(12.sp, if (sureAll) RED else Ink.ink),
                                    touch = 6.dp,
                                ) {
                                    if (!sureAll) {
                                        sureAll = true
                                    } else {
                                        val allExtras = groups.flatMap { it.extras }
                                        Loved.unlikeExtras(allExtras)
                                        sureAll = false
                                        status = "removed $totalExtras duplicates & synced"
                                    }
                                }
                            }
                            if (who != null || account != null) {
                                Word(if (syncing) "syncing" else "refresh", pixel(12.sp, if (syncing) Ink.dim else Ink.mid), touch = 6.dp) {
                                    if (syncing) return@Word
                                    syncing = true
                                    scope.launch {
                                        if (who != null) Here.off { Tube.refreshLiked() }
                                        if (account != null) Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
                                        syncing = false
                                    }
                                }
                            }
                        }
                        status?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp)) }
                    }
                }
                if (groups.isEmpty()) {
                    item(key = "empty") {
                        BasicText("your loved list has no overlapping songs", style = pixel(12.sp, Ink.dim), modifier = Modifier.padding(top = 10.dp))
                    }
                } else {
                    items(groups, key = { "${it.key}:${it.keep.id}" }) { g ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
                            // Keep row
                            Row(
                                Modifier.fillMaxWidth()
                                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(listOf(g.keep), 0) })
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Cover(g.keep.cover, 200, g.keep.album.ifEmpty { g.keep.title }, Modifier.size(44.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    BasicText(g.keep.title.uppercase(), style = headline(16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    BasicText(songMeta(g.keep), style = pixel(11.sp, Ink.mid), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                BasicText("KEEP", style = pixel(11.sp, Ink.ink), modifier = Modifier.padding(start = 8.dp))
                            }
                            // Extra duplicate rows
                            g.extras.forEach { extra ->
                                Row(
                                    Modifier.fillMaxWidth()
                                        .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(listOf(extra), 0) })
                                        .padding(start = 18.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Cover(extra.cover, 200, extra.album.ifEmpty { extra.title }, Modifier.size(38.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        BasicText(extra.title.uppercase(), style = headline(14.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        BasicText(songMeta(extra), style = pixel(10.sp, Ink.dim), maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    Word("use this", pixel(11.sp, Ink.mid), Modifier.padding(end = 10.dp), touch = 6.dp) {
                                        Loved.unlikeExtras(listOf(g.keep))
                                        status = "kept ${extra.title.lowercase()} & removed duplicate"
                                    }
                                    Word("remove", pixel(11.sp, RED), touch = 6.dp) {
                                        Loved.unlikeExtras(listOf(extra))
                                        status = "removed duplicate & synced"
                                    }
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                        }
                    }
                }
            }
        }
    }
}

/**
 * Reusable offline keep/status control (single song or whole album/playlist):
 * - not kept -> `keep offline` (or `keep` when `compact`)
 * - downloading -> `keeping...` / `keeping X of Y` (tap cancels)
 * - all kept -> `offline` (tap once arms `remove it`, tap again removes from device)
 */
@Composable
fun KeepOfflineWord(
    songs: List<Song>,
    size: TextUnit = 13.sp,
    compact: Boolean = false,
    upper: Boolean = false,
    dimIdle: Boolean = false,
    modifier: Modifier = Modifier,
    onKeep: (() -> Unit)? = null,
) {
    val keepable = remember(songs) { songs.filter(Offline::keepable) }
    if (keepable.isEmpty()) return
    val keptSet by Offline.kept.collectAsState()
    val keepingSet by Offline.keeping.collectAsState()
    val failedSet by Offline.failed.collectAsState()
    val doneCount = remember(keepable, keptSet) { keepable.count { Offline.isKept(it, keptSet) } }
    val activeCount = remember(keepable, keepingSet) { keepable.count { Offline.isKeeping(it, keepingSet) } }
    val anyFailed = remember(keepable, failedSet) { keepable.any { it.id in failedSet } }
    var sure by remember(keepable) { mutableStateOf(false) }
    LaunchedEffect(sure) {
        if (sure) {
            kotlinx.coroutines.delay(2_500)
            sure = false
        }
    }
    LaunchedEffect(doneCount, keepable.size) {
        if (doneCount < keepable.size) sure = false
    }

    val allKept = doneCount == keepable.size
    val rawLabel = when {
        allKept && sure -> if (compact) "remove?" else "remove it"
        allKept -> "offline"
        activeCount > 0 -> if (keepable.size == 1) (if (compact) "keeping" else "keeping...") else "keeping $doneCount of ${keepable.size}"
        anyFailed && doneCount == 0 -> if (compact) "retry" else "retry offline"
        doneCount > 0 -> "keep ${keepable.size - doneCount} more"
        else -> if (compact) "keep" else "keep offline"
    }
    val label = if (upper) rawLabel.uppercase() else rawLabel
    val color = when {
        allKept && sure -> RED
        anyFailed && doneCount == 0 -> RED
        allKept || activeCount > 0 -> Ink.ink
        dimIdle -> Ink.dim
        else -> Ink.mid
    }
    Word(label, pixel(size, color), modifier, touch = 6.dp) {
        when {
            allKept && !sure -> sure = true
            allKept && sure -> {
                sure = false
                Offline.remove(keepable.map { it.id })
            }
            activeCount > 0 -> Offline.remove(keepable.filter { Offline.isKeeping(it, keepingSet) }.map { it.id })
            else -> {
                onKeep?.invoke()
                Offline.keep(keepable)
            }
        }
    }
}

private enum class DownloadTab(val label: String) {
    SONGS("songs"),
    ALBUMS("albums"),
    PLAYLISTS("playlists"),
}

private data class KeptPlaylistEntry(
    val kind: String,
    val id: String,
    val name: String,
    val keptSongs: List<Song>,
    val totalCount: Int,
)

/**
 * The DOWNLOAD place in the main menu / pager: shows all songs, albums, and playlists downloaded to this device,
 * stored cleanly under `Documents/Downloads/` so they also appear in the iOS Files app.
 */
@Composable
fun DownloadPlace(top: Dp, foot: Dp) {
    DownloadBody(top = top, foot = foot, showHeadline = false)
}

/**
 * Dedicated overlay page (`Page.Kept`) opened from LISTS -> KEPT ON THIS PHONE or Settings -> OFFLINE.
 */
@Composable
fun KeptPage(onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText("DOWNLOAD", style = pixel(12.sp, Ink.mid), modifier = Modifier.weight(1f))
                Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
            }
            DownloadBody(top = 8.dp, foot = 120.dp, showHeadline = true)
        }
    }
}

@Composable
private fun DownloadBody(top: Dp, foot: Dp, showHeadline: Boolean) {
    LaunchedEffect(Unit) { Here.work.launch { Offline.refresh() } }

    val keptSongs by Offline.songs.collectAsState()
    val keptIds by Offline.kept.collectAsState()
    val keepingIds by Offline.keeping.collectAsState()
    val keptBytes by Offline.bytes.collectAsState()
    val savedPlaylists by Offline.playlists.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val lovedSongsState by Loved.songs.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val hereLists by HereLists.all.collectAsState()
    val now by Sound.now.collectAsState()

    var tab by remember { mutableStateOf(DownloadTab.SONGS) }
    var sort by remember { mutableStateOf(Loved.Sort.RECENT) }
    var query by remember { mutableStateOf("") }
    var sureClear by remember { mutableStateOf(false) }
    LaunchedEffect(sureClear) {
        if (sureClear) {
            kotlinx.coroutines.delay(2_500)
            sureClear = false
        }
    }

    val albums = remember(keptSongs) { Offline.albumsOf(keptSongs) }
    val playlists = remember(keptSongs, keptIds, savedPlaylists, lovedIds, lovedSongsState, tubeLib, hereLists) {
        val out = ArrayList<KeptPlaylistEntry>()
        val keptById = keptSongs.associateBy { it.id }
        val lovedAll = Loved.all(tubeLib?.liked.orEmpty())
        val lovedKept = lovedAll.filter { Offline.isKept(it, keptIds) }
        if (lovedKept.isNotEmpty()) {
            out += KeptPlaylistEntry("loved", "loved", "loved", lovedKept, lovedAll.size)
        }
        val seenKeys = HashSet<String>()
        for (m in hereLists) {
            val k = m.songs.filter { Offline.isKept(it, keptIds) }
            if (k.isNotEmpty()) {
                out += KeptPlaylistEntry("local", m.id, m.name, k, m.songs.size)
                seenKeys += "local:${m.id}"
            }
        }
        for (pl in savedPlaylists) {
            val key = "${pl.kind}:${pl.id}"
            if (key in seenKeys) continue
            val k = pl.songIds.mapNotNull { idItem ->
                keptById[idItem] ?: Tube.aliasesOf(idItem).firstNotNullOfOrNull { keptById[it] }
            }
            if (k.isNotEmpty()) {
                out += KeptPlaylistEntry(pl.kind, pl.id, pl.name, k, pl.songIds.size)
                seenKeys += key
            }
        }
        out
    }

    val shownSongs = remember(keptSongs, sort, query) {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) keptSongs else keptSongs.filter { s ->
            q in s.title.lowercase() || q in s.artist.lowercase() || q in s.album.lowercase()
        }
        Loved.sorted(filtered, sort)
    }
    val shownAlbums = remember(albums, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) albums else albums.filter {
            q in it.album.title.lowercase() || q in it.album.artist.lowercase()
        }
    }
    val shownPlaylists = remember(playlists, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) playlists else playlists.filter { q in it.name.lowercase() }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top, bottom = foot),
    ) {
        item(key = "head") {
            Column(Modifier.padding(bottom = 16.dp)) {
                if (showHeadline) {
                    BasicText("DOWNLOAD", style = headline(42.sp))
                }
                val summary = buildString {
                    append("${keptSongs.size} ${if (keptSongs.size == 1) "song" else "songs"}")
                    if (albums.isNotEmpty()) append(" · ${albums.size} ${if (albums.size == 1) "album" else "albums"}")
                    if (playlists.isNotEmpty()) append(" · ${playlists.size} ${if (playlists.size == 1) "playlist" else "playlists"}")
                    if (keptSongs.isNotEmpty()) {
                        val totalDur = keptSongs.sumOf { it.duration }
                        if (totalDur > 0L) append(" · ${clock(totalDur)}")
                        append(" · ${LoveKeeping.said(keptBytes).removePrefix("about ")}")
                    }
                    if (keepingIds.isNotEmpty()) append(" · keeping ${keepingIds.size}")
                }
                BasicText(summary, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = if (showHeadline) 6.dp else 0.dp))
                BasicText("files app -> on my iphone/ipad -> ink music -> downloads", style = pixel(11.sp, Ink.dim), modifier = Modifier.padding(top = 4.dp))
                if (keptSongs.isNotEmpty() || keepingIds.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (shownSongs.isNotEmpty()) {
                            Word("PLAY", headline(20.sp), touch = 6.dp) { Sound.play(shownSongs, 0) }
                            Word("SHUFFLE", headline(20.sp, Ink.mid), touch = 6.dp) { Sound.play(shownSongs.shuffled(), 0) }
                        }
                        Word(
                            if (sureClear) "REMOVE ALL: SURE?" else "REMOVE ALL",
                            pixel(12.sp, if (sureClear) RED else Ink.dim),
                            touch = 6.dp,
                        ) {
                            if (!sureClear) sureClear = true else {
                                sureClear = false
                                Offline.removeAll()
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
                    DownloadTab.entries.forEach { t ->
                        val count = when (t) {
                            DownloadTab.SONGS -> keptSongs.size
                            DownloadTab.ALBUMS -> albums.size
                            DownloadTab.PLAYLISTS -> playlists.size
                        }
                        val label = if (count > 0) "${t.label} ($count)" else t.label
                        Word(label, pixel(14.sp, if (tab == t) Ink.ink else Ink.dim), touch = 6.dp) { tab = t }
                    }
                }
                if (tab == DownloadTab.SONGS && keptSongs.size > 1) {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Loved.Sort.entries.forEach { s ->
                            Word(s.label, pixel(12.sp, if (sort == s) Ink.ink else Ink.dim), touch = 6.dp) { sort = s }
                        }
                    }
                }
                if (keptSongs.size > 6) {
                    Spacer(Modifier.height(12.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicText("FILTER > ", style = pixel(12.sp, Ink.mid))
                        Box(Modifier.weight(1f)) {
                            if (query.isEmpty()) BasicText("title, artist, album, playlist", style = pixel(12.sp, Ink.dim))
                            BasicTextField(
                                query,
                                { query = it },
                                singleLine = true,
                                textStyle = pixel(12.sp, Ink.ink),
                                cursorBrush = SolidColor(Ink.ink),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (query.isNotEmpty()) {
                            Word("clear", pixel(11.sp, Ink.mid), touch = 6.dp) { query = "" }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
                }
            }
        }

        when (tab) {
            DownloadTab.SONGS -> {
                if (shownSongs.isEmpty()) {
                    item(key = "empty-songs") {
                        BasicText(
                            if (keptSongs.isEmpty()) "no downloaded songs yet — tap keep offline on any song, album, or playlist"
                            else "no downloaded songs match \"$query\"",
                            style = pixel(12.sp, Ink.mid),
                        )
                    }
                } else {
                    itemsIndexed(shownSongs, key = { i, s -> "s:${s.id}:$i" }) { i, s ->
                        val playing = now?.song?.id == s.id
                        val haptic = LocalHapticFeedback.current
                        val tap = felt { Sound.play(shownSongs, i) }
                        Row(
                            Modifier.fillMaxWidth()
                                .combinedClickable(
                                    remember { MutableInteractionSource() },
                                    indication = null,
                                    hapticFeedbackEnabled = false,
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        SongMenu.open(s)
                                    },
                                    onClick = tap,
                                )
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Cover(s.cover, 160, s.album.ifEmpty { s.title }, Modifier.size(40.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(
                                    s.title.uppercase(),
                                    style = headline(17.sp, if (playing) Ink.ink else Ink.ink.copy(alpha = .92f)),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = listOfNotNull(
                                    s.artist.lowercase().takeIf { it.isNotBlank() },
                                    s.album.lowercase().takeIf { it.isNotBlank() },
                                    s.duration.takeIf { it > 0L }?.let { clock(it) },
                                ).joinToString(" · ")
                                BasicText(sub, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (s.kind == "youtube" || s.kind == "server") {
                                Heart(s, 2.dp)
                            }
                            Word("x", pixel(12.sp, Ink.dim), touch = 8.dp) { Offline.remove(listOf(s.id)) }
                        }
                    }
                }
            }
            DownloadTab.ALBUMS -> {
                if (shownAlbums.isEmpty()) {
                    item(key = "empty-albums") {
                        BasicText(
                            if (albums.isEmpty()) "no downloaded albums yet — download an album or songs from an album"
                            else "no downloaded albums match \"$query\"",
                            style = pixel(12.sp, Ink.mid),
                        )
                    }
                } else {
                    items(shownAlbums, key = { "alb:${it.album.id}:${it.album.title}" }) { item ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Pages.open(Page.Record(item.album)) })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Cover(item.album.cover, 240, item.album.title, Modifier.size(56.dp))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(item.album.title.uppercase(), style = headline(18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = listOfNotNull(
                                    item.album.artist.lowercase().takeIf { it.isNotBlank() },
                                    "${item.songs.size} ${if (item.songs.size == 1) "song" else "songs"}",
                                ).joinToString(" · ")
                                BasicText(sub, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Word("play", pixel(12.sp, Ink.ink), touch = 8.dp) { Sound.play(item.songs, 0) }
                        }
                    }
                }
            }
            DownloadTab.PLAYLISTS -> {
                if (shownPlaylists.isEmpty()) {
                    item(key = "empty-playlists") {
                        BasicText(
                            if (playlists.isEmpty()) "no downloaded playlists yet — tap keep offline on any playlist or love songs"
                            else "no downloaded playlists match \"$query\"",
                            style = pixel(12.sp, Ink.mid),
                        )
                    }
                } else {
                    items(shownPlaylists, key = { "pl:${it.kind}:${it.id}" }) { pl ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt {
                                    when (pl.kind) {
                                        "loved" -> Pages.open(Page.Loved)
                                        "local" -> Pages.open(Page.LocalList(pl.id, pl.name))
                                        "tube" -> Pages.open(Page.Record(Album(pl.id, pl.name, "", pl.keptSongs.firstOrNull()?.cover, 0, youtube = true)))
                                        else -> Pages.open(Page.ServerList(pl.id, pl.name))
                                    }
                                })
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(56.dp)) {
                                MosaicArt(pl.keptSongs, pl.name)
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                BasicText(pl.name.uppercase(), style = headline(18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val countLine = if (pl.totalCount > pl.keptSongs.size) {
                                    "${pl.keptSongs.size} of ${pl.totalCount} offline"
                                } else {
                                    "${pl.keptSongs.size} ${if (pl.keptSongs.size == 1) "song" else "songs"} offline"
                                }
                                BasicText(countLine, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Word("play", pixel(12.sp, Ink.ink), touch = 8.dp) { Sound.play(pl.keptSongs, 0) }
                        }
                    }
                }
            }
        }
    }
}
