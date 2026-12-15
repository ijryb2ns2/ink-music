package app.ink.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay

private data class FindResults(
    val records: List<Album>,
    val songs: List<Song>,
    val artists: List<InnerTube.Item> = emptyList(),
)

/** find: your server's records and songs first, then YouTube Music's, as you type. */
@Composable
fun FindPlace(top: Dp, foot: Dp) {
    val now by Sound.now.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    val blocked by Blocked.kept.collectAsState()
    var q by rememberSaveable { mutableStateOf("") }
    var mine by remember { mutableStateOf<FindResults?>(null) }
    var tube by remember { mutableStateOf<FindResults?>(null) }
    LaunchedEffect(q, justYours, blocked) {
        val rawQ = Search.online(q)
        if (!Search.enough(rawQ)) { mine = null; tube = null; return@LaunchedEffect }
        delay(350)
        val plainQ = Search.plain(rawQ)
        coroutineScope {
            val a = async {
                runCatching { Server.search(rawQ, 12, 20) }.getOrNull()
                    ?.let { (r, s) -> FindResults(r, s.filterNot(Blocked::isBlocked)) }
            }
            val b = async {
                if (justYours) null else Here.off {
                    runCatching {
                        coroutineScope {
                            val recsJob = async { Tube.api.searchItems(rawQ, InnerTube.Kind.RECORD, 12).map(Tube::record) }
                            val artistsJob = async { Tube.api.searchItems(rawQ, InnerTube.Kind.ARTIST, 4) }
                            val songsJob = async { Tube.api.searchSongs(rawQ, 20).map { Tube.song(it) }.filterNot(Blocked::isBlocked) }
                            val plainSongsJob = if (plainQ != rawQ && Search.enough(plainQ)) {
                                async { Tube.api.searchSongs(plainQ, 12).map { Tube.song(it) }.filterNot(Blocked::isBlocked) }
                            } else null

                            var recs = recsJob.await()
                            var artists = artistsJob.await()
                            val primarySongs = songsJob.await()
                            val plainSongs = plainSongsJob?.await().orEmpty()
                            var songs = (primarySongs + plainSongs).distinctBy { it.id }

                            val foldedQ = Search.fold(rawQ)
                            val hasGoodMatch = primarySongs.size >= 4 && primarySongs.any { s ->
                                Search.rank(foldedQ, s.title, s.artist, s.album) != null
                            }
                            if (!hasGoodMatch) {
                                val allRawJob = async { Tube.api.searchAll(rawQ) }
                                val allPlainJob = if (plainQ != rawQ && Search.enough(plainQ)) {
                                    async { Tube.api.searchAll(plainQ) }
                                } else null
                                val vidQuery = if (Search.enough(plainQ)) plainQ else rawQ
                                val vidJob = async { Tube.api.searchVideos(vidQuery, 12).map { Tube.song(it) }.filterNot(Blocked::isBlocked) }

                                val allRaw = allRawJob.await()
                                val allPlain = allPlainJob?.await()
                                val extraTracks = (allRaw.tracks + allPlain?.tracks.orEmpty())
                                    .map { Tube.song(it) }
                                    .filterNot(Blocked::isBlocked)
                                val extraRecs = (allRaw.records + allPlain?.records.orEmpty()).map(Tube::record)
                                val extraArtists = allRaw.artists + allPlain?.artists.orEmpty()
                                val videos = vidJob.await()

                                val fallbackSongs = Search.best(rawQ, (extraTracks + videos).distinctBy { it.id }, { it.title }, { it.artist }, { it.album })
                                songs = (songs + fallbackSongs).distinctBy { it.id }
                                recs = (recs + extraRecs).distinctBy { it.id }
                                artists = (artists + extraArtists).distinctBy { it.id }
                            }
                            FindResults(recs, songs, artists.take(4))
                        }
                    }.getOrNull()
                }
            }
            mine = a.await(); tube = b.await()
        }
    }
    LazyColumn(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top, bottom = foot)) {
        item {
            Column(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                BasicTextField(q, { q = it }, singleLine = true, textStyle = headline(22.sp), cursorBrush = SolidColor(Ink.ink), modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner -> Box { if (q.isEmpty()) BasicText("a song, a record, someone", style = pixel(14.sp, Ink.dim)); inner() } })
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
            }
        }
        for ((source, found) in listOf("yours" to mine, "youtube music" to tube)) {
            if (found == null) continue
            val (records, songs, artists) = found
            if (records.isEmpty() && songs.isEmpty() && artists.isEmpty()) continue
            if (records.isNotEmpty()) item(key = "$source records") {
                Column(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                    Label("$source: records")
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(records, key = { it.id }) { a -> RecordTile(a, Modifier.width(130.dp)) }
                    }
                }
            }
            if (artists.isNotEmpty()) {
                item(key = "$source artists") { Label("$source: artists", Modifier.widthIn(max = 840.dp).fillMaxWidth()) }
                items(artists, key = { source + "artist" + it.id }) { a ->
                    Box(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                        Named(a.title, a.subtitle.ifBlank { "artist" }) { Pages.open(Page.Artist(a.title, a.id)) }
                    }
                }
            }
            if (songs.isNotEmpty()) {
                item(key = "$source songs") { Label("$source: songs", Modifier.widthIn(max = 840.dp).fillMaxWidth()) }
                items(songs.take(16), key = { source + it.id }) { s ->
                    Box(Modifier.widthIn(max = 840.dp).fillMaxWidth()) {
                        Named(s.title, "${s.artist}   ${clock(s.duration)}", lit = now?.song?.id == s.id) { Sound.play(listOf(s), 0) }
                    }
                }
            }
        }
        if (Search.enough(Search.online(q)) && mine == null && tube == null) item { Label("looking", Modifier.widthIn(max = 840.dp).fillMaxWidth()) }
    }
}
