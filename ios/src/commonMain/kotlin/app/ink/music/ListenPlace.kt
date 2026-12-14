package app.ink.music

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** What listen shows from what you've heard (heard.jsonl, here and on the paired devices). */
object Listening {
    data class Shelves(
        val recent: List<Song>,
        val repeat: List<Song>,
        val forgotten: List<Song>,
        val monthPlays: Int = 0,
        val topArtist: String? = null,
    )

    /** A line heard, as a song to play here: YouTube's and your server's (the phone's own files can't be). */
    fun song(o: JSONObject, liked: Map<String, Song> = emptyMap()): Song? {
        val id = o.optString("id")
        val art = o.optString("art").ifEmpty { null }
        return when {
            id.startsWith("y") -> Tube.cachedAlbum(
                liked[id.drop(1)] ?: Song(id.drop(1), o.optString("title"), o.optString("artist"), o.optString("album"),
                    o.optString("record").removePrefix("y"), art ?: "https://i.ytimg.com/vi/${id.drop(1)}/hqdefault.jpg", 0, 0, 1, kind = "youtube"),
            )
            id.startsWith("n") && !id.startsWith("na") -> o.optString("record").removePrefix("na").let { rec ->
                Song(id.drop(1), o.optString("title"), o.optString("artist"), o.optString("album"), rec, art ?: rec.ifEmpty { null }, 0, 0, 1)
            }
            else -> null
        }
    }

    /** Blocking. Jump back in: the latest (local + YouTube Music history), each once; on repeat: the month's most heard; forgotten favorites: much heard, not lately. */
    fun shelves(tubeHistory: List<Song> = emptyList()): Shelves {
        val all = Heard.all()
        val liked = Tube.library.value?.liked.orEmpty().associateBy { it.id }
        val now = nowMs()
        val day = 86_400_000L
        val localRecent = all.asReversed().distinctBy { it.optString("id") }.mapNotNull { song(it, liked) }
        val seenIds = localRecent.mapTo(HashSet()) { it.id }
        val recent = (localRecent + tubeHistory.filter { it.id !in seenIds }).map { Tube.cachedAlbum(it) }.take(20)
        fun counted(lines: List<JSONObject>) = lines.groupBy { it.optString("id") }.mapValues { it.value.size }
        val monthLines = all.filter { now - it.optLong("at") < 30 * day }
        val month = counted(monthLines)
        val repeat = month.filterValues { it >= 3 }.entries.sortedByDescending { it.value }
            .mapNotNull { (id, _) -> all.lastOrNull { it.optString("id") == id }?.let { song(it, liked) } }.take(20)
        val lately = (all.filter { now - it.optLong("at") < 60 * day }.map { it.optString("id") } + tubeHistory.map { "y" + it.id }).toHashSet()
        val forgotten = counted(all).filter { (id, n) -> n >= 4 && id !in lately }.entries.sortedByDescending { it.value }
            .mapNotNull { (id, _) -> all.lastOrNull { it.optString("id") == id }?.let { song(it, liked) } }.take(20)
        val topArtist = monthLines
            .mapNotNull { it.optString("artist").substringBefore(",").trim().takeIf(String::isNotEmpty) }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
        Tube.upgradeSongs(recent + repeat + forgotten)
        return Shelves(recent, repeat, forgotten, monthLines.size, topArtist)
    }

    fun greeting(): String = Eggs.greeting() ?: when (localNow().hour) {
        in 5..11 -> "GOOD MORNING"
        in 12..16 -> "GOOD AFTERNOON"
        in 17..21 -> "GOOD EVENING"
        else -> "LATE NIGHT"
    }

    /** "saturday 7 november", as the phone says the day. */
    fun day(): String = today().let { d ->
        "${d.dayOfWeek.name.lowercase()} ${d.day} ${d.month.name.lowercase()}"
    }
}

/**
 * listen, as the phone's: the greeting and the day; what plays on your computer (continue here); then the shelves,
 * each a row of covers: jump back in, your mixes on youtube music, on repeat, new episodes, ink radio, forgotten
 * favorites, liked on youtube music, your playlists, youtube music's for you, new on your server, from your records.
 */
@Composable
fun ListenPlace(top: Dp, foot: Dp) {
    val offer by Together.theirs.collectAsState()
    val changed by Together.changed.collectAsState()
    val now by Sound.now.collectAsState()
    val activeMood by Sound.queueMood.collectAsState()
    val moodLoading by Sound.moodLoading.collectAsState()
    val who by Tube.who.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    val blocked by Blocked.kept.collectAsState()
    val heardTick by Heard.changed.collectAsState()
    val tubeHistory by Tube.history.collectAsState()
    val albumUpgrades by Tube.albumUpgrades.collectAsState()
    val tubeLive by Tube.library.collectAsState()
    val tube by produceState<Tube.Library?>(tubeLive, who, changed, justYours, albumUpgrades, tubeLive) {
        value = if (justYours) null else (tubeLive ?: Here.off { Tube.readLibrary() })
    }
    val heard by produceState<Listening.Shelves?>(null, changed, heardTick, tube, tubeHistory, blocked, albumUpgrades) {
        value = Here.off {
            Listening.shelves(if (justYours) emptyList() else tubeHistory).let { s ->
                Listening.Shelves(
                    s.recent.filterNot(Blocked::isBlocked),
                    s.repeat.filterNot(Blocked::isBlocked),
                    s.forgotten.filterNot(Blocked::isBlocked),
                    s.monthPlays,
                    s.topArtist,
                )
            }
        }
    }
    val server by produceState<List<Pair<String, List<Album>>>>(emptyList(), changed) {
        val seen = HashSet<String>()
        value = listOf("new on your server" to "newest", "from your records" to "random")
            .map { (name, type) -> name to runCatching { Server.shelf(type, 24) }.getOrDefault(emptyList()).filter { seen.add(it.id) } }
            .filter { it.second.isNotEmpty() }
    }
    val episodes by produceState<List<Pair<Podcasts.Show, Podcasts.Episode>>>(emptyList(), changed, justYours) {
        value = if (justYours) emptyList() else Here.off { Podcasts.fresh(n = 10) }
    }
    val stations = remember(justYours) { if (justYours) emptyList() else Radio.stations().filter { it.star } }
    val opened = remember { nowMs() }
    val quickSeeds = remember(heard, tube) {
        (heard?.recent.orEmpty() + heard?.repeat.orEmpty() + tube?.liked.orEmpty())
            .filter { it.kind != "station" && it.kind != "episode" }
            .distinctBy { it.id }
    }
    val heroSong = now?.song ?: heard?.recent?.firstOrNull() ?: heard?.repeat?.firstOrNull() ?: tube?.liked?.firstOrNull()
    val heroList = remember(now, heard, tube) {
        when {
            heard?.recent?.isNotEmpty() == true -> heard!!.recent
            heard?.repeat?.isNotEmpty() == true -> heard!!.repeat
            tube?.liked?.isNotEmpty() == true -> tube!!.liked
            else -> emptyList()
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = top - 14.dp, bottom = foot)) {
        item {
            Column(Modifier.cascade(0, opened).padding(horizontal = 20.dp).padding(top = 6.dp, bottom = 10.dp)) {
                BasicText(Listening.greeting(), style = headline(38.sp), maxLines = 2)
                BasicText(Listening.day(), style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (!justYours && (now != null || quickSeeds.isNotEmpty())) {
            item(key = "quick-moods") {
                Box(Modifier.cascade(1, opened)) {
                    QuickMoodStrip(
                        activeMood = if (now != null) activeMood else null,
                        loading = moodLoading,
                        onPick = { mood ->
                            val cur = now?.song
                            if (cur != null && cur.kind != "station" && cur.kind != "episode") {
                                Sound.setQueueMood(mood)
                            } else {
                                val seed = quickSeeds.firstOrNull() ?: return@QuickMoodStrip
                                Sound.play(listOf(seed), 0)
                                Sound.setQueueMood(mood)
                            }
                        },
                    )
                }
            }
        }
        offer?.let { o -> item(key = "continue") { Box(Modifier.cascade(1, opened)) { ContinueHere(o) } } }
        if (heroSong != null) {
            item(key = "hero-spotlight") {
                Box(Modifier.cascade(2, opened)) {
                    HeroSpotlight(
                        song = heroSong,
                        isPlayingNow = now?.song?.id == heroSong.id,
                        moving = now?.playing == true,
                        onPrimary = {
                            if (now?.song?.id == heroSong.id) {
                                Pages.player = true
                            } else if (heroList.isNotEmpty()) {
                                val idx = heroList.indexOfFirst { it.id == heroSong.id }.coerceAtLeast(0)
                                Sound.play(heroList, idx)
                            } else {
                                Sound.play(listOf(heroSong), 0)
                            }
                        },
                        onSecondary = {
                            if (now?.song?.id == heroSong.id) {
                                Sound.next()
                            } else if (heroList.size > 1) {
                                Sound.play(heroList.shuffled(), 0)
                            } else if (quickSeeds.isNotEmpty()) {
                                Sound.play(quickSeeds.shuffled(), 0)
                            }
                        },
                        secondaryLabel = if (now?.song?.id == heroSong.id) "next track" else if (heroList.size > 1 || quickSeeds.size > 1) "shuffle" else null,
                    )
                }
            }
        }
        heard?.takeIf { it.monthPlays > 0 || it.topArtist != null }?.let { h ->
            item(key = "month-snapshot") {
                Box(Modifier.cascade(2, opened)) {
                    MonthSnapshotBar(h.monthPlays, h.topArtist)
                }
            }
        }
        val shelves = ArrayList<Pair<String, @Composable () -> Unit>>()
        heard?.recent?.takeIf { it.isNotEmpty() }?.let { r ->
            shelves += "recent" to {
                Row(verticalAlignment = Alignment.Bottom) {
                    ShelfLabel("jump back in")
                    Spacer(Modifier.weight(1f))
                    Word("history", pixel(12.sp, Ink.mid), Modifier.padding(end = 16.dp), touch = 8.dp) { Pages.open(Page.Year("history")) }
                }
                ShelfIndexed(r, key = { _, s -> s.id }) { i, s ->
                    Tile(s.cover, s.title, s.artist, playing = now?.song?.id == s.id) { Sound.play(r, i) }
                }
            }
        }
        tube?.mixes?.takeIf { it.isNotEmpty() }?.let { m ->
            shelves += "mixes" to { ShelfLabel("your mixes on youtube music"); Shelf(m, key = { it.id }) { a -> Tile(a.cover, a.title, a.artist.ifEmpty { "mix" }, dither = true) { Pages.open(Page.Record(a)) } } }
        }
        heard?.repeat?.takeIf { it.isNotEmpty() }?.let { r ->
            shelves += "repeat" to {
                ShelfLabel("on repeat")
                if (r.size >= 4) {
                    CompactRepeatGrid(r.take(6), activeId = now?.song?.id) { i -> Sound.play(r, i) }
                } else {
                    ShelfIndexed(r, key = { _, s -> s.id }) { i, s ->
                        Tile(s.cover, s.title, s.artist, playing = now?.song?.id == s.id) { Sound.play(r, i) }
                    }
                }
            }
        }
        if (episodes.isNotEmpty()) shelves += "episodes" to {
            ShelfLabel("new episodes")
            Shelf(episodes, key = { (_, e) -> e.id }) { (show, e) -> Tile(show.art, e.title, show.title) { Sound.play(listOf(episodeSong(show, e)), 0) } }
        }
        if (stations.isNotEmpty()) shelves += "radio" to {
            Row(verticalAlignment = Alignment.Bottom) {
                ShelfLabel("ink radio")
                Spacer(Modifier.weight(1f))
                Word("all", pixel(12.sp, Ink.mid), Modifier.padding(end = 16.dp), touch = 8.dp) { Pages.place = "radio" }
            }
            ShelfIndexed(stations, key = { _, st -> st.song.id }) { i, st ->
                val on = now?.song?.id == st.song.id
                StationTile(st.song, on, now?.playing == true, if (on) "on now" else st.city) { Sound.play(stations.map { it.song }, i) }
            }
        }
        heard?.forgotten?.takeIf { it.isNotEmpty() }?.let { f ->
            shelves += "forgotten" to {
                ShelfLabel("forgotten favorites")
                ShelfIndexed(f, key = { _, s -> s.id }) { i, s ->
                    Tile(s.cover, s.title, s.artist, playing = now?.song?.id == s.id) { Sound.play(f, i) }
                }
            }
        }
        tube?.liked?.takeIf { it.isNotEmpty() }?.let { l ->
            shelves += "liked" to {
                Row(verticalAlignment = Alignment.Bottom) {
                    ShelfLabel("liked on youtube music")
                    Spacer(Modifier.weight(1f))
                    Word("shuffle all ${l.size}", pixel(12.sp, Ink.mid), Modifier.padding(end = 16.dp), touch = 8.dp) { Sound.play(l.shuffled(), 0) }
                }
                ShelfIndexed(l.take(30), key = { _, s -> s.id }) { i, s ->
                    Tile(s.cover, s.title, s.artist, playing = now?.song?.id == s.id) { Sound.play(l, i) }
                }
            }
        }
        tube?.lists?.takeIf { it.isNotEmpty() }?.let { ls ->
            shelves += "lists" to { ShelfLabel("your playlists"); Shelf(ls, key = { it.id }) { a -> Tile(a.cover, a.title, "playlist", dither = true) { Pages.open(Page.Record(a)) } } }
        }
        tube?.home?.forEach { (name, records) ->
            shelves += "home:$name" to { ShelfLabel(name.lowercase()); Shelf(records, key = { it.id }) { a -> Tile(a.cover, a.title, a.artist) { Pages.open(Page.Record(a)) } } }
        }
        server.forEach { (name, albums) ->
            shelves += "server:$name" to { ShelfLabel(name); Shelf(albums, key = { it.id }) { a -> Tile(a.cover, a.title, a.artist) { Pages.open(Page.Record(a)) } } }
        }
        shelves.forEachIndexed { i, (k, body) -> item(key = k) { Column(Modifier.cascade(3 + i, opened)) { body() } } }
    }
}

@Composable
private fun QuickMoodStrip(
    activeMood: Tube.UpMood?,
    loading: Boolean,
    onPick: (Tube.UpMood) -> Unit,
) {
    val moods = remember {
        listOf(
            Tube.UpMood.ALL,
            Tube.UpMood.CHILL,
            Tube.UpMood.EXCITED,
            Tube.UpMood.SAD,
            Tube.UpMood.SLEEP,
            Tube.UpMood.PARTY,
        )
    }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        moods.forEach { mood ->
            val on = activeMood == mood
            val text = when {
                on && loading -> "${mood.label}..."
                mood == Tube.UpMood.ALL -> "quick mix"
                else -> mood.label
            }
            Box(
                Modifier
                    .background(if (on) Ink.ink else Ink.plate)
                    .border(1.dp, if (on) Ink.ink else Ink.line)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onPick(mood) })
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                BasicText(text, style = pixel(12.sp, if (on) Ink.black else Ink.mid))
            }
        }
    }
}

@Composable
private fun HeroSpotlight(
    song: Song,
    isPlayingNow: Boolean,
    moving: Boolean,
    onPrimary: () -> Unit,
    onSecondary: () -> Unit,
    secondaryLabel: String?,
) {
    val art = rememberCover(song.cover, 200)
    val accentWash by animateColorAsState(
        art?.accent?.copy(alpha = 0.14f) ?: Color.Transparent,
        tween(450),
        label = "heroWash",
    )
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 12.dp)
            .background(Ink.plate)
            .background(Brush.horizontalGradient(listOf(accentWash, Color.Transparent)))
            .border(1.dp, if (isPlayingNow) Ink.ink.copy(alpha = 0.35f) else Ink.line)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onPrimary))
            .padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(84.dp)) {
                Cover(song.cover, 400, song.title, Modifier.fillMaxSize())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                val badge = when {
                    isPlayingNow && moving -> "playing now"
                    isPlayingNow -> "paused"
                    else -> "pick up listening"
                }
                BasicText(badge, style = pixel(12.sp, if (isPlayingNow) Ink.ink else Ink.mid), maxLines = 1)
                Spacer(Modifier.height(4.dp))
                BasicText(song.title.uppercase(), style = headline(19.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                BasicText(
                    listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · ").lowercase(),
                    style = pixel(12.sp, Ink.mid),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 3.dp),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Word(if (isPlayingNow) "OPEN PLAYER >" else "PLAY >", headline(13.sp), touch = 4.dp, onClick = onPrimary)
                    if (secondaryLabel != null) {
                        Word(secondaryLabel, pixel(12.sp, Ink.mid), touch = 4.dp, onClick = onSecondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthSnapshotBar(monthPlays: Int, topArtist: String?) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(bottom = 6.dp)
            .background(Ink.plate)
            .border(1.dp, Ink.line)
            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Pages.open(Page.Year("year")) })
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            val summary = buildList {
                if (monthPlays > 0) add("$monthPlays plays this month")
                if (!topArtist.isNullOrBlank()) add("top: ${topArtist.lowercase()}")
            }.joinToString("  ·  ")
            BasicText(summary, style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(10.dp))
        BasicText("your year >", style = pixel(12.sp, Ink.ink))
    }
}

@Composable
private fun CompactRepeatGrid(songs: List<Song>, activeId: String?, onPick: (Int) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        songs.chunked(2).forEachIndexed { rowIdx, pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEachIndexed { colIdx, s ->
                    val idx = rowIdx * 2 + colIdx
                    val isNow = activeId == s.id
                    Row(
                        Modifier
                            .weight(1f)
                            .background(Ink.plate)
                            .border(1.dp, if (isNow) Ink.ink else Ink.line)
                            .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { onPick(idx) })
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Cover(s.cover, 200, s.title, Modifier.size(44.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(s.title.uppercase(), style = headline(13.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            BasicText(s.artist.lowercase(), style = pixel(12.sp, if (isNow) Ink.ink else Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** A shelf's name, as the phone's: small, in pixels, at 70%, at the page's margin. */
@Composable
fun ShelfLabel(text: String) {
    BasicText(text, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 6.dp))
}

/** A shelf: a row of tiles, sliding sideways, the page's margins at its ends. */
@Composable
fun <T> Shelf(items: List<T>, key: ((T) -> Any)? = null, tile: @Composable (T) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (key != null) items(items, key = key) { tile(it) } else items(items) { tile(it) }
    }
    Spacer(Modifier.height(10.dp))
}

@Composable
fun <T> ShelfIndexed(items: List<T>, key: ((Int, T) -> Any)? = null, tile: @Composable (Int, T) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        if (key != null) itemsIndexed(items, key = key) { i, it -> tile(i, it) } else itemsIndexed(items) { i, it -> tile(i, it) }
    }
    Spacer(Modifier.height(10.dp))
}

/** A tile: a cover, a name big, a word small; numbered on a chart; a mix's or playlist's picture in the dither. */
@Composable
fun Tile(cover: String?, name: String, said: String, number: Int? = null, dither: Boolean = false, playing: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(140.dp).clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onClick))) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).then(if (playing) Modifier.border(1.dp, Ink.ink) else Modifier)) {
            if (dither && cover != null) Dithered(cover, Modifier.fillMaxSize(), px = 400)
            else Cover(cover, 400, name, Modifier.fillMaxSize())
            if (playing) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .background(Ink.black.copy(alpha = 0.85f))
                        .border(1.dp, Ink.ink)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                ) {
                    BasicText("now", style = pixel(12.sp, Ink.ink))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.Top) {
            number?.let { BasicText("$it", style = pixel(12.sp, Ink.mid), modifier = Modifier.width(26.dp).padding(top = 2.dp)) }
            UnderCover(name, said, pixel(12.sp, if (playing) Ink.ink else Ink.mid))
        }
    }
}

/** A name and a word under a cover, always two lines of room for the name, so a row's covers line up. */
@Composable
fun UnderCover(title: String, said: String, saidStyle: TextStyle) {
    Box {
        Column(Modifier.alpha(0f)) {
            BasicText("I\nI", style = headline(15.sp))
            BasicText("i", style = saidStyle)
        }
        Column {
            BasicText(title.uppercase(), style = headline(15.sp), maxLines = 2, overflow = TextOverflow.Ellipsis)
            BasicText(said.lowercase(), style = saidStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A station as a tile: its sleeve (its rings moving while it plays), its name, where or what's on. */
@Composable
fun StationTile(station: Song, on: Boolean, moving: Boolean, said: String, onClick: () -> Unit) {
    Column(Modifier.width(140.dp).clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt(then = onClick))) {
        StationCover(station, Modifier.fillMaxWidth().aspectRatio(1f), moving = on && moving)
        Spacer(Modifier.height(8.dp))
        BasicText(station.title.uppercase(), style = headline(15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        BasicText(said.lowercase(), style = pixel(12.sp, if (on) Ink.ink else Ink.mid), maxLines = 1)
    }
}

/** What the computer was playing: its cover, "on <computer>", the song; continue here (where it was), or not now. */
@Composable
private fun ContinueHere(o: Together.Offer) {
    val s = o.songs[o.index]
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(64.dp).clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Together.take(o) })) {
            Cover(s.cover, 200, s.album.ifEmpty { s.title }, Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            BasicText((if (o.playing) "playing on " else "on ") + o.from, style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText(s.title.uppercase(), style = headline(18.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                Word("CONTINUE HERE", headline(14.sp), Modifier.padding(end = 18.dp), touch = 8.dp) { Together.take(o) }
                Word("not now", pixel(12.sp, Ink.mid), touch = 8.dp) { Together.theirs.value = null }
            }
        }
    }
}
