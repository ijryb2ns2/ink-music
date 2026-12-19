@file:OptIn(kotlin.time.ExperimentalTime::class)

package app.ink.music

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate

data class YearStats(
    val year: Int,
    val since: Long,
    val minutes: Long,
    val songs: List<Pair<Song, Int>>,
    val artists: List<Pair<String, Int>>,
    val records: List<Pair<Song, Int>>,
    val heard: Int,
    val artistCount: Int,
    val hours: List<Long>,
    val days: Int,
) {
    companion object {
        fun of(all: List<JSONObject>, year: Int = today().year): YearStats {
            val liked = Tube.library.value?.liked.orEmpty().associateBy { it.id }
            val these = all.filter { o ->
                val at = o.optLong("at")
                at > 0 && localAt(at).year == year && !Blocked.isBlocked(Listening.song(o, liked) ?: Song("", o.optString("title"), o.optString("artist"), "", "", null, 0, 0, 1))
            }
            fun who(o: JSONObject) = o.optString("artist").substringBefore(", ").trim().ifEmpty { "unknown" }
            fun songKey(o: JSONObject) = Search.fold(o.optString("artist").substringBefore(",")) + "/" + Search.fold(o.optString("title"))
            val bySong = these.groupBy(::songKey)
            val byRecord = these.filter { it.optString("album").isNotBlank() }.groupBy { it.optString("album").lowercase() + "/" + who(it).lowercase() }
            val byArtist = these.groupBy(::who)
            val hours = LongArray(24)
            val days = HashSet<Int>()
            these.forEach { o ->
                val dt = localAt(o.optLong("at"))
                hours[dt.hour] += o.optLong("ms") / 60_000L
                days += dt.date.toEpochDays().toInt()
            }
            val topSongs = bySong.values.mapNotNull { list ->
                val s = list.asReversed().firstNotNullOfOrNull { Listening.song(it, liked) } ?: return@mapNotNull null
                s to list.size
            }.sortedByDescending { it.second }.take(5)
            val topRecords = byRecord.values.mapNotNull { list ->
                val s = list.asReversed().firstNotNullOfOrNull { Listening.song(it, liked) } ?: return@mapNotNull null
                s to list.size
            }.sortedByDescending { it.second }.take(5)
            val topArtists = byArtist.map { (k, v) -> k to v.size }.filter { it.first != "unknown" }.sortedByDescending { it.second }.take(5)
            return YearStats(
                year = year,
                since = these.minOfOrNull { it.optLong("at") } ?: 0L,
                minutes = these.sumOf { it.optLong("ms") } / 60_000L,
                songs = topSongs,
                artists = topArtists,
                records = topRecords,
                heard = bySong.size,
                artistCount = byArtist.size,
                hours = hours.toList(),
                days = days.size,
            )
        }
    }
}

fun formatComma(n: Long): String {
    val s = n.toString()
    if (s.length <= 3) return s
    val out = StringBuilder()
    s.forEachIndexed { idx, c ->
        if (idx > 0 && (s.length - idx) % 3 == 0) out.append(',')
        out.append(c)
    }
    return out.toString()
}

private data class HistoryEntry(val song: Song, val at: Long, val ms: Long, val source: String)

private fun formatListenTime(at: Long): String {
    if (at <= 0L) return "youtube music"
    val dt = localAt(at)
    val now = today()
    val hh = dt.hour.toString().padStart(2, '0')
    val mm = dt.minute.toString().padStart(2, '0')
    return when {
        dt.date == now -> "today $hh:$mm"
        dt.date.year == now.year -> "${dt.day} ${dt.month.name.lowercase().take(3)} · $hh:$mm"
        else -> "${dt.day} ${dt.month.name.lowercase().take(3)} ${dt.year}"
    }
}

/**
 * Your Year & Unified Listening History: combines local & synced plays (heard.jsonl) with YouTube Music history
 * (FEmusic_history), so everything you've listened to is visible and playable from one place.
 */
@Composable
fun YearPage(initialTab: String = "year", onClose: () -> Unit) {
    var tab by remember(initialTab) { mutableStateOf(when (initialTab) { "history" -> "history"; "liked" -> "liked"; else -> "year" }) }
    var filter by remember { mutableStateOf("all") }
    var likedFilter by remember { mutableStateOf("all") }
    var syncingLiked by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val heardTick by Heard.changed.collectAsState()
    val syncTick by Together.changed.collectAsState()
    val account by Server.account.collectAsState()
    val tubeHistory by Tube.history.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val who by Tube.who.collectAsState()
    val lovedIds by Loved.ids.collectAsState()
    val lovedSongsState by Loved.songs.collectAsState()
    val lovedSort by Loved.sort.collectAsState()
    val albumUpgrades by Tube.albumUpgrades.collectAsState()
    LaunchedEffect(who, tab) {
        if (who != null) {
            if (Tube.library.value == null) Here.off { Tube.readLibrary() }
            else if (tab == "history") Here.off { Tube.refreshHistory() }
            else if (tab == "liked") Here.off { Tube.refreshLiked() }
        }
    }
    LaunchedEffect(account, tab) {
        if (account != null && tab == "liked") {
            Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
        }
    }
    val stats by produceState<YearStats?>(null, heardTick, syncTick) {
        value = Here.off { YearStats.of(Heard.all()) }
    }
    val likedSongs = remember(lovedIds, lovedSongsState, tubeLib, likedFilter, lovedSort, albumUpgrades) {
        val all = Loved.all(tubeLib?.liked.orEmpty())
            .filterNot(Blocked::isBlocked)
            .map { if (it.kind == "youtube") Tube.cachedAlbum(it) else it }
        val filtered = when (likedFilter) {
            "youtube" -> all.filter { it.kind == "youtube" }
            "ink" -> all.filter { it.kind != "youtube" }
            else -> all
        }
        Loved.sorted(filtered, lovedSort)
    }
    LaunchedEffect(tab, likedSongs.size) {
        if (tab == "liked" && likedSongs.isNotEmpty()) {
            Here.off { Tube.upgradeSongs(likedSongs.take(20)) }
        }
    }
    val entries by produceState<List<HistoryEntry>>(emptyList(), heardTick, syncTick, tubeHistory, filter, albumUpgrades) {
        value = Here.off {
            val liked = Tube.library.value?.liked.orEmpty().associateBy { it.id }
            val local = Heard.all().asReversed().mapNotNull { o ->
                val s = Listening.song(o, liked) ?: return@mapNotNull null
                if (Blocked.isBlocked(s)) return@mapNotNull null
                val src = if (s.kind == "youtube") "ink · youtube" else "ink · server"
                HistoryEntry(s, o.optLong("at"), o.optLong("ms"), src)
            }
            val yt = tubeHistory.filterNot(Blocked::isBlocked).map { s ->
                HistoryEntry(Tube.cachedAlbum(s), 0L, s.duration, "youtube music")
            }
            Tube.upgradeSongs((local + yt).take(20).map { it.song })
            when (filter) {
                "ink" -> local
                "youtube" -> (local.filter { it.song.kind == "youtube" } + yt).distinctBy { it.song.id + ":" + it.at }
                else -> {
                    val localYtIds = local.take(30).mapTo(HashSet()) { it.song.id }
                    local + yt.filter { it.song.id !in localYtIds }
                }
            }
        }
    }
    var sureForget by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(Ink.black).clickable(remember { MutableInteractionSource() }, indication = null) {}) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Word("YOUR YEAR", headline(20.sp, if (tab == "year") Ink.ink else Ink.dim), Modifier.padding(end = 16.dp), touch = 6.dp) { tab = "year" }
                Word("HISTORY", headline(20.sp, if (tab == "history") Ink.ink else Ink.dim), Modifier.padding(end = 16.dp), touch = 6.dp) { tab = "history" }
                Word("LIKED", headline(20.sp, if (tab == "liked") Ink.ink else Ink.dim), touch = 6.dp) { tab = "liked" }
                Spacer(Modifier.weight(1f))
                Pixel(CLOSE, "close", Ink.mid, onClick = onClose)
            }

            if (tab == "year") {
                val y = stats
                if (y == null) {
                    BasicText("reading your listens", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(20.dp))
                } else {
                    YearSummaryView(y) { tab = "history" }
                }
            } else if (tab == "liked") {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 120.dp)) {
                    item(key = "liked-head") {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            BasicText("LIKED SONGS", style = headline(30.sp))
                            BasicText(
                                "synced with youtube music likes, your server stars, and ink music hearts",
                                style = pixel(12.sp, Ink.mid),
                                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                Word("all", pixel(13.sp, if (likedFilter == "all") Ink.ink else Ink.dim), touch = 6.dp) { likedFilter = "all" }
                                Word("youtube music", pixel(13.sp, if (likedFilter == "youtube") Ink.ink else Ink.dim), touch = 6.dp) { likedFilter = "youtube" }
                                Word("ink & server", pixel(13.sp, if (likedFilter == "ink") Ink.ink else Ink.dim), touch = 6.dp) { likedFilter = "ink" }
                            }
                            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Loved.Sort.entries.forEach { s ->
                                    Word(s.label, pixel(12.sp, if (lovedSort == s) Ink.ink else Ink.dim), touch = 6.dp) { Loved.setSort(s) }
                                }
                            }
                            val likedDupCount = remember(lovedIds, lovedSongsState, tubeLib) {
                                Loved.findDuplicates(tubeLib?.liked.orEmpty()).sumOf { it.extras.size }
                            }
                            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (likedSongs.isNotEmpty()) {
                                    Word("play all ${likedSongs.size}", pixel(12.sp, Ink.ink), touch = 6.dp) { Sound.play(likedSongs, 0) }
                                    Word("shuffle", pixel(12.sp, Ink.mid), touch = 6.dp) { Sound.play(likedSongs.shuffled(), 0) }
                                }
                                if (who != null || account != null) {
                                    Word(if (syncingLiked) "syncing" else "sync", pixel(12.sp, if (syncingLiked) Ink.dim else Ink.mid), touch = 6.dp) {
                                        if (syncingLiked) return@Word
                                        syncingLiked = true
                                        scope.launch {
                                            if (who != null) Here.off { Tube.refreshLiked() }
                                            if (account != null) Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
                                            syncingLiked = false
                                        }
                                    }
                                }
                                Word(
                                    if (likedDupCount > 0) "duplicates ($likedDupCount)" else "duplicates",
                                    pixel(12.sp, if (likedDupCount > 0) Ink.ink else Ink.mid),
                                    touch = 6.dp,
                                ) { Pages.open(Page.Duplicates) }
                            }
                        }
                    }
                    if (likedSongs.isEmpty()) {
                        item(key = "liked-empty") {
                            BasicText(
                                if (who == null && account == null) "tap the heart on any song, or sign in to youtube music in settings to sync your liked songs"
                                else "no liked songs yet — tap the heart on any song or sync from youtube music",
                                style = pixel(12.sp, Ink.mid),
                                modifier = Modifier.padding(top = 18.dp),
                            )
                        }
                    } else {
                        itemsIndexed(likedSongs, key = { i, s -> "lk:${s.id}:$i" }) { i, s ->
                            val haptic = LocalHapticFeedback.current
                            val tap = felt { Sound.play(likedSongs, i) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .combinedClickable(
                                        remember { MutableInteractionSource() },
                                        indication = null,
                                        hapticFeedbackEnabled = false,
                                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); SongMenu.open(s) },
                                        onClick = tap,
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Cover(s.cover, 200, s.album.ifEmpty { s.title }, Modifier.size(44.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    BasicText(s.title.uppercase(), style = headline(16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = listOfNotNull(
                                        s.artist.lowercase().takeIf { it.isNotBlank() },
                                        if (s.kind == "youtube") "youtube music" else "server",
                                    ).joinToString(" · ")
                                    BasicText(sub, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Heart(s, 2.dp, alwaysRed = true)
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 120.dp)) {
                    item(key = "head") {
                        Column(Modifier.padding(bottom = 10.dp)) {
                            BasicText("LISTENING HISTORY", style = headline(30.sp))
                            BasicText(
                                "your plays on ink music together with youtube music history",
                                style = pixel(12.sp, Ink.mid),
                                modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                Word("all", pixel(13.sp, if (filter == "all") Ink.ink else Ink.dim), touch = 6.dp) { filter = "all" }
                                Word("ink music", pixel(13.sp, if (filter == "ink") Ink.ink else Ink.dim), touch = 6.dp) { filter = "ink" }
                                Word("youtube music", pixel(13.sp, if (filter == "youtube") Ink.ink else Ink.dim), touch = 6.dp) { filter = "youtube" }
                            }
                        }
                    }
                    if (entries.isEmpty()) {
                        item(key = "empty") {
                            BasicText(
                                if (who == null) "nothing heard yet — play a song for 30 s, or sign in to youtube music in settings"
                                else "nothing heard yet — play a song for 30 s",
                                style = pixel(12.sp, Ink.mid),
                                modifier = Modifier.padding(top = 18.dp),
                            )
                        }
                    } else {
                        val songs = entries.map { it.song }
                        itemsIndexed(entries, key = { i, e -> "${e.song.id}:${e.at}:$i" }) { i, e ->
                            val haptic = LocalHapticFeedback.current
                            val tap = felt { Sound.play(songs, i) }
                            Row(
                                Modifier.fillMaxWidth()
                                    .combinedClickable(
                                        remember { MutableInteractionSource() },
                                        indication = null,
                                        hapticFeedbackEnabled = false,
                                        onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); SongMenu.open(e.song) },
                                        onClick = tap,
                                    )
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Cover(e.song.cover, 200, e.song.album.ifEmpty { e.song.title }, Modifier.size(44.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    BasicText(e.song.title.uppercase(), style = headline(16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val sub = listOfNotNull(
                                        e.song.artist.lowercase().takeIf { it.isNotBlank() },
                                        formatListenTime(e.at),
                                    ).joinToString(" · ")
                                    BasicText(sub, style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Heart(e.song, 2.dp)
                            }
                        }
                        if (Heard.all().isNotEmpty()) {
                            item(key = "forget") {
                                Spacer(Modifier.height(20.dp))
                                Word(
                                    if (sureForget) "tap again to clear local history" else "clear local history",
                                    pixel(12.sp, if (sureForget) RED else Ink.dim),
                                    touch = 8.dp,
                                ) {
                                    if (!sureForget) sureForget = true else { Heard.forget(); sureForget = false }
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
private fun YearSummaryView(y: YearStats, onOpenHistory: () -> Unit) {
    val d = today()
    val startOfYear = LocalDate(y.year, 1, 1).toEpochDays()
    val endOfYear = LocalDate(y.year + 1, 1, 1).toEpochDays()
    val totalDays = (endOfYear - startOfYear).toInt().coerceAtLeast(365)
    val dayOfYear = (d.toEpochDays() - startOfYear).toInt().coerceIn(0, totalDays)
    val gone = dayOfYear.toFloat() / totalDays.toFloat()
    val topSong = y.records.firstOrNull()?.first
    val accent = rememberCover(topSong?.cover, 300)?.accent ?: Ink.ink
    val line = remember { Animatable(0f) }
    val counted = remember { Animatable(0f) }
    LaunchedEffect(y) {
        line.snapTo(0f)
        line.animateTo(gone, tween(900, easing = Motion.expo))
        counted.snapTo(0f)
        counted.animateTo(y.minutes.toFloat(), tween(1_100, easing = Motion.expo))
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 120.dp)) {
        item(key = "hero") {
            Column {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val maxW = maxWidth
                    val size = with(LocalDensity.current) { minOf(maxW * 0.28f, 160.dp).toSp() }
                    BasicText(y.year.toString(), style = headline(size).copy(lineHeight = size), maxLines = 1)
                }
                Box(Modifier.fillMaxWidth().height(2.dp).background(Ink.line)) {
                    Box(Modifier.fillMaxWidth(line.value).fillMaxHeight().background(accent))
                }
                BasicText("${(gone * 100).toInt()}% of the year gone", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(26.dp))
                if (y.minutes > 0) {
                    BasicText(formatComma(counted.value.toLong()), style = headline(68.sp))
                    BasicText("minutes", style = pixel(14.sp, Ink.mid))
                    Spacer(Modifier.height(14.dp))
                    BasicText("${y.heard} songs   ${y.artistCount} artists", style = pixel(13.sp))
                    val firstDt = localAt(y.since)
                    val span = (((nowMs() - y.since) / 86_400_000L) + 1).toInt().coerceAtLeast(y.days)
                    BasicText(
                        "listened on ${y.days} of $span days since ${firstDt.day} ${firstDt.month.name.lowercase().take(3)}",
                        style = pixel(12.sp, Ink.mid),
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    Word("SEE FULL LISTENING HISTORY ->", pixel(13.sp, Ink.ink), touch = 6.dp, onClick = onOpenHistory)
                } else {
                    BasicText("STARTS NOW", style = headline(40.sp))
                    Spacer(Modifier.height(10.dp))
                    BasicText(
                        "ink music keeps what you play for 30 s or more here and syncs with your other devices. youtube music listening history is right in the history tab.",
                        style = pixel(12.sp, Ink.mid),
                    )
                    Spacer(Modifier.height(16.dp))
                    Word("OPEN HISTORY TAB ->", pixel(13.sp, Ink.ink), touch = 6.dp, onClick = onOpenHistory)
                }
            }
        }
        if (y.artists.isNotEmpty()) {
            item(key = "artists") {
                Label("top artists")
                y.artists.forEachIndexed { i, (name, count) ->
                    Row(
                        Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Pages.open(Page.Artist(name)) }).padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText("0${i + 1}", style = pixel(12.sp, Ink.dim), modifier = Modifier.width(34.dp))
                        BasicText(name.uppercase(), style = headline(20.sp), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        BasicText("$count plays", style = pixel(12.sp, Ink.mid))
                    }
                }
            }
        }
        if (y.songs.isNotEmpty()) {
            item(key = "songs") {
                Label("top songs")
                val list = y.songs.map { it.first }
                y.songs.forEachIndexed { i, (s, count) ->
                    val haptic = LocalHapticFeedback.current
                    val tap = felt { Sound.play(list, i) }
                    Row(
                        Modifier.fillMaxWidth()
                            .combinedClickable(
                                remember { MutableInteractionSource() },
                                indication = null,
                                hapticFeedbackEnabled = false,
                                onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); SongMenu.open(s) },
                                onClick = tap,
                            )
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText("0${i + 1}", style = pixel(12.sp, Ink.dim), modifier = Modifier.width(34.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(s.title.uppercase(), style = headline(17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            BasicText(s.artist.lowercase(), style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BasicText("$count plays", style = pixel(12.sp, Ink.mid))
                    }
                }
            }
        }
        if (y.records.isNotEmpty()) {
            item(key = "records") {
                Label("top records")
                y.records.forEachIndexed { i, (s, count) ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        BasicText("0${i + 1}", style = pixel(12.sp, Ink.dim), modifier = Modifier.width(34.dp))
                        Cover(s.cover, 200, s.album.ifEmpty { s.title }, Modifier.size(40.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            BasicText(s.album.ifEmpty { s.title }.uppercase(), style = headline(16.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            BasicText(s.artist.lowercase(), style = pixel(11.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        BasicText("$count plays", style = pixel(12.sp, Ink.mid))
                    }
                }
            }
        }
        if (y.hours.any { it > 0L }) {
            item(key = "hours") {
                Label("when you listen")
                val peak = y.hours.maxOrNull()?.coerceAtLeast(1L) ?: 1L
                Row(Modifier.fillMaxWidth().height(64.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                    y.hours.forEach { m ->
                        val frac = (m.toFloat() / peak.toFloat()).coerceIn(0.06f, 1f)
                        Box(Modifier.weight(1f).fillMaxHeight(if (m == 0L) 0.04f else frac).background(if (m == peak) accent else Ink.mid))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    BasicText("00:00", style = pixel(10.sp, Ink.dim))
                    BasicText("12:00", style = pixel(10.sp, Ink.dim))
                    BasicText("23:00", style = pixel(10.sp, Ink.dim))
                }
            }
        }
    }
}
