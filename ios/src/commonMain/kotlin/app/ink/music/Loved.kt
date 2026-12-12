package app.ink.music

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * The songs you love (unified across Ink Music, YouTube Music liked songs, your server's starred songs, and
 * paired devices via Sync): kept in loved.json + loved-songs.json.
 */
object Loved {
    private val file get() = File(Here.dir, "loved.json")
    private val songsFile get() = File(Here.dir, "loved-songs.json")

    val ids = MutableStateFlow(runCatching { JSONArray(File(Here.dir, "loved.json").readText()).let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } }.getOrDefault(emptySet()))
    val songs = MutableStateFlow<List<Song>>(readSongs())

    enum class Sort(val id: String, val label: String) {
        RECENT("recent", "recent"),
        ARTIST("artist", "artist a-z"),
        TITLE("title", "title a-z"),
    }

    private val _sort = MutableStateFlow(Sort.entries.firstOrNull { it.id == Store.get("loved.sort") } ?: Sort.RECENT)
    val sort: kotlinx.coroutines.flow.StateFlow<Sort> = _sort

    fun setSort(s: Sort) {
        _sort.value = s
        Store.set("loved.sort", s.id)
    }

    fun sorted(list: List<Song>, s: Sort = _sort.value): List<Song> = when (s) {
        Sort.RECENT -> list
        Sort.ARTIST -> list.sortedWith(
            compareBy<Song>(
                { Search.fold(dupArtist(it.artist)).ifBlank { "\uFFFF" } },
                { Search.fold(dupTitle(it.title, dupArtist(it.artist))) },
            ),
        )
        Sort.TITLE -> list.sortedWith(
            compareBy<Song>(
                { Search.fold(dupTitle(it.title, dupArtist(it.artist))).ifBlank { "\uFFFF" } },
                { Search.fold(dupArtist(it.artist)) },
            ),
        )
    }

    private fun readSongs(): List<Song> = runCatching {
        val a = JSONArray(songsFile.readText())
        (0 until a.length()).mapNotNull { i -> runCatching { songFromJson(a.getJSONObject(i)) }.getOrNull() }
    }.getOrDefault(emptyList())

    private fun keep() {
        runCatching { Keep.write(file, JSONArray(ids.value.toList()).toString()) }
        runCatching { Keep.write(songsFile, JSONArray(songs.value.map(::songToJson)).toString()) }
    }

    /** Your YouTube Music likes or server starred songs read in. */
    fun liked(moreSongs: List<Song>) {
        if (moreSongs.isEmpty()) return
        val moreIds = moreSongs.map { it.id }.toSet()
        val merged = (moreSongs + songs.value).distinctBy { it.id }
        val changed = !ids.value.containsAll(moreIds) || merged.size != songs.value.size
        if (changed) {
            ids.value = ids.value + moreIds
            songs.value = merged
            keep()
        }
    }

    /** Unified list of loved songs (local + YouTube Music liked + cached). */
    fun all(tubeLiked: List<Song> = Tube.library.value?.liked.orEmpty()): List<Song> {
        val set = ids.value
        val byId = (tubeLiked + songs.value).associateBy { it.id }
        return (tubeLiked.filter { it.id in set } + songs.value.filter { it.id in set }).distinctBy { it.id }
            .ifEmpty { set.mapNotNull { byId[it] } }
    }

    /** Taken from a paired device via Sync. */
    fun fromSync(on: Boolean, s: Song) {
        if (on) {
            ids.value = ids.value + s.id
            songs.value = (listOf(s) + songs.value.filter { it.id != s.id })
        } else {
            ids.value = ids.value - s.id
            songs.value = songs.value.filter { it.id != s.id }
        }
        keep()
    }

    fun toggle(s: Song) {
        val on = s.id !in ids.value
        ids.value = if (on) ids.value + s.id else ids.value - s.id
        songs.value = if (on) (listOf(s) + songs.value.filter { it.id != s.id }) else songs.value.filter { it.id != s.id }
        keep()
        runCatching { Together.kept.putLove(Sync.songKey(s.title, s.artist), on, nowMs(), Together.wire(s)) }
        Here.work.launch {
            when (s.kind) {
                "youtube" -> runCatching {
                    Tube.api.like(s.id, on)
                    Tube.library.value = Tube.library.value?.let { lib ->
                        val nextLiked = if (on) (listOf(s) + lib.liked.filter { it.id != s.id }) else lib.liked.filter { it.id != s.id }
                        lib.copy(liked = nextLiked)
                    }
                }
                "server" -> Server.star(s.id, on)
            }
        }
    }

    data class DuplicateGroup(val key: String, val keep: Song, val extras: List<Song>)

    private val stripTagRe = Regex(
        """\s*(?:[\[(][^)\]]*(?:official|music video|video|m/v|mv|audio|lyrics?|lyric|ver\.|version|performance|visualizer|4k|hd|uhd|hq|topic|remaster(?:ed)?|explicit|clean|censored|radio\s*edit|extended|deluxe|bonus|feat\.?|ft\.?|中字|歌詞|純享|動態|高音質|音頻)[^)\]]*[\])]|【[^】]*(?:mv|m/v|audio|official|lyrics?|topic|中字|歌詞|純享|動態|高音質|音頻|官方)[^】]*】|「[^」]*(?:mv|audio|official|歌詞|中字)[^」]*」)""",
        RegexOption.IGNORE_CASE,
    )
    private val featTailRe = Regex("""\s+(?:feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val cleanMarkRe = Regex("""(?:[\[(]\s*(?:clean(?:\s+(?:version|edit))?|censored|radio\s*edit)\s*[\])]|\bclean\s+(?:version|edit)\b)""", RegexOption.IGNORE_CASE)
    private val nonSquareRe = Regex("""=w(\d+)-h(\d+)""")

    private fun dupArtist(raw: String): String =
        raw.split(',', '&', '、').firstOrNull().orEmpty()
            .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+Official$""", RegexOption.IGNORE_CASE), "")
            .replace(featTailRe, "")
            .trim()

    private fun dupTitle(raw: String, artist: String): String {
        var t = raw
            .replace(stripTagRe, "")
            .replace(featTailRe, "")
            .replace(Regex("""\s*\|\s*(?:official|music\s*video|mv|m/v|audio|lyrics?).*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*[-–]\s*(?:official\s*(?:music\s*)?video|official\s*audio|lyric\s*video|m/v|mv|\d{4}\s*remaster(?:ed)?|remaster(?:ed)?)\s*$""", RegexOption.IGNORE_CASE), "")
            .trim()
        if (" - " in t && artist.isNotEmpty() && Search.fold(t.substringBefore(" - ")).contains(Search.fold(artist))) {
            t = t.substringAfter(" - ").trim()
        }
        return t.ifBlank { raw.trim() }
    }

    private fun duplicateKey(s: Song): String {
        val a = dupArtist(s.artist)
        val t = dupTitle(s.title, a)
        return Search.fold(a) + "/" + Search.fold(t)
    }

    private fun isSquareCover(url: String?): Boolean {
        if (url.isNullOrBlank() || "i.ytimg.com" in url) return false
        val m = nonSquareRe.find(url) ?: return true
        val w = m.groupValues[1].toIntOrNull() ?: return true
        val h = m.groupValues[2].toIntOrNull() ?: return true
        return w > 0 && h > 0 && w == h
    }

    private fun keepScore(s: Song): Int {
        var score = 0
        if (isSquareCover(s.cover)) score += 40
        if (!cleanMarkRe.containsMatchIn(s.title)) score += 30
        if (s.album.isNotBlank()) score += 20
        if (s.albumId.startsWith("MPREb") || s.kind == "server") score += 15
        if (dupTitle(s.title, dupArtist(s.artist)) == s.title.trim()) score += 15
        if (s.duration > 0L) score += 5
        return score
    }

    /** Finds groups of loved songs that represent the same track under different IDs (MV vs album, server vs YouTube, clean vs explicit). */
    fun findDuplicates(tubeLiked: List<Song> = Tube.library.value?.liked.orEmpty()): List<DuplicateGroup> {
        val allLoved = all(tubeLiked).filterNot(Blocked::isBlocked)
        val byKey = allLoved.groupBy(::duplicateKey).filterKeys { !it.startsWith("/") && !it.endsWith("/") }
        val groups = ArrayList<DuplicateGroup>()
        for ((key, list) in byKey) {
            if (list.size < 2) continue
            // Split further only if durations clearly differ by > 30 s (avoids merging radio edit vs 7-min extended club mix)
            val clusters = ArrayList<MutableList<Song>>()
            for (item in list.sortedByDescending(::keepScore)) {
                val match = clusters.firstOrNull { cluster ->
                    val ref = cluster.first()
                    ref.duration <= 0L || item.duration <= 0L || kotlin.math.abs(ref.duration - item.duration) <= 30_000L
                }
                if (match != null) match += item else clusters += mutableListOf(item)
            }
            clusters.filter { it.size >= 2 }.forEach { cluster ->
                val ranked = cluster.sortedByDescending(::keepScore)
                groups += DuplicateGroup(key, ranked.first(), ranked.drop(1))
            }
        }
        return groups
    }

    /** Removes duplicate copies from Loved and unlikes/unstars those redundant IDs on YouTube Music / Server while keeping the chosen copy. */
    fun unlikeExtras(extras: List<Song>) {
        if (extras.isEmpty()) return
        val removeIds = extras.map { it.id }.toSet()
        ids.value = ids.value - removeIds
        songs.value = songs.value.filter { it.id !in removeIds }
        keep()
        val remainingKeys = all(Tube.library.value?.liked.orEmpty().filterNot { it.id in removeIds })
            .mapTo(HashSet()) { Sync.songKey(it.title, it.artist) }
        extras.forEach { s ->
            val syncKey = Sync.songKey(s.title, s.artist)
            if (syncKey !in remainingKeys) {
                runCatching { Together.kept.putLove(syncKey, false, nowMs(), Together.wire(s)) }
            }
        }
        Here.work.launch {
            Tube.library.value = Tube.library.value?.let { lib ->
                lib.copy(liked = lib.liked.filterNot { it.id in removeIds })
            }
            extras.forEach { s ->
                when (s.kind) {
                    "youtube" -> runCatching { Tube.api.like(s.id, false) }
                    "server" -> Server.star(s.id, false)
                }
            }
        }
    }
}

/** The desktop bar's heart (waybar/heart/make-hearts.py), 7 x 6 on Silkscreen's grid. */
val HEART = listOf(".##.##.", "#######", "#######", ".#####.", "..###..", "...#...")

/** The heart's red, the desktop's: shown only a moment after loving, the one colour that isn't the art. */
val RED = Color(0xFFE8302A)

/** A song's heart, as the phone's: 35% while not loved; loving it, red two seconds, then ink (or always red when [alwaysRed]). A tap loves or unloves. */
@Composable
fun Heart(song: Song?, cell: Dp = 3.dp, modifier: Modifier = Modifier, alwaysRed: Boolean = false) {
    val loved by Loved.ids.collectAsState()
    val on = song != null && song.id in loved
    var red by remember { mutableStateOf(false) }
    var lovedAt by remember { mutableStateOf(0L) }
    LaunchedEffect(lovedAt) { if (lovedAt > 0) { red = true; delay(2_000); red = false } }
    LaunchedEffect(on) { if (!on) red = false }
    val colour by animateColorAsState(when { red -> RED; on -> if (alwaysRed) RED else Ink.ink; else -> Ink.dim },
        tween(if (red) Motion.FADE else Motion.ENTER, easing = Motion.expo), label = "heart")
    val haptic = LocalHapticFeedback.current
    Box(modifier.clickable(remember { MutableInteractionSource() }, indication = null) {
        val s = song?.takeIf { it.kind == "youtube" || it.kind == "server" } ?: return@clickable
        haptic.performHapticFeedback(if (s.id in loved) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
        if (s.id !in loved) lovedAt = nowMs()
        Loved.toggle(s)
    }.padding(8.dp), contentAlignment = Alignment.Center) { Sprite(HEART, colour, cell) }
}
