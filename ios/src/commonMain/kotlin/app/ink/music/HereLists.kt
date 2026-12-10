package app.ink.music

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Playlists kept locally on this iPhone / iPad (lists.json) and synced across devices via Together / ListsSync.
 */
object HereLists {
    data class Mine(val id: String, val name: String, val songs: List<Song>, val at: Long = 0L)

    const val PREFIX = "here:"
    private val file get() = File(Here.dir, "lists.json")
    private val guard = Guard()
    val all = MutableStateFlow<List<Mine>>(emptyList())

    fun start() {
        all.value = read()
    }

    private fun read(): List<Mine> = runCatching {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
            val arr = o.optJSONArray("songs")
            val songs = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { i ->
                runCatching { songFromJson(arr.getJSONObject(i)) }.getOrNull()
            }
            Mine(o.getString("id"), o.getString("name"), songs, o.optLong("at"))
        }
    }.getOrDefault(emptyList())

    private fun save(v: List<Mine>) = runCatching {
        Keep.write(file, JSONArray(v.map { m ->
            JSONObject().put("id", m.id).put("name", m.name).put("songs", JSONArray(m.songs.map(::songToJson))).put("at", m.at)
        }).toString())
    }

    private fun set(v: List<Mine>) = guard.run {
        val now = nowMs()
        val (changed, gone) = ListsSync.touched(all.value, v, { it.id }) { a, b ->
            a.name == b.name && a.songs.map { it.id } == b.songs.map { it.id }
        }
        ListsSync.Gone(Here.dir).add(gone, now)
        val next = v.map { if (it.id in changed) it.copy(at = now) else it }
        all.value = next
        save(next)
    }

    fun of(id: String): Mine? = all.value.firstOrNull { it.id == id }

    fun make(name: String, songs: List<Song>): Mine {
        val clean = name.trim().ifEmpty { "new list" }
        var id = PREFIX + nowMs()
        while (all.value.any { it.id == id }) id = PREFIX + (nowMs() + 1)
        val m = Mine(id, clean, songs.filter(::fits).distinctBy { it.id })
        set(all.value + m)
        return of(m.id) ?: m
    }

    fun add(id: String, songs: List<Song>) =
        set(all.value.map { m -> if (m.id != id) m else m.copy(songs = (m.songs + songs.filter(::fits)).distinctBy { it.id }) })

    fun remove(id: String, index: Int) =
        set(all.value.map { m -> if (m.id != id) m else m.copy(songs = m.songs.filterIndexed { i, _ -> i != index }) })

    fun rename(id: String, name: String) {
        val clean = name.trim().ifEmpty { return }
        set(all.value.map { m -> if (m.id != id) m else m.copy(name = clean) })
    }

    fun delete(id: String) = set(all.value.filter { it.id != id })

    fun syncPart(wire: (Song) -> JSONObject): JSONObject =
        ListsSync.part(all.value.map { ListsSync.Wired(it.id, it.name, it.songs.map(wire), it.at) }, ListsSync.Gone(Here.dir).read())

    fun takeSync(part: JSONObject, resolve: (JSONObject) -> Song?) = guard.run {
        val gone = ListsSync.Gone(Here.dir)
        val (theirs, theirGone) = ListsSync.read(part)
        val mine = all.value
        val m = ListsSync.merge(mine.map { ListsSync.Wired(it.id, it.name, it.songs.map(Together::wire), it.at) }, gone.read(), theirs, theirGone)
        if (!m.changed) return@run
        val byId = mine.associateBy { it.id }
        gone.write(m.gone)
        val next = m.lists.map { k ->
            val l = k.list
            if (!k.theirs) byId.getValue(l.id)
            else Mine(l.id, l.name, l.songs.mapNotNull { o -> runCatching { resolve(o) }.getOrNull() }.filter(::fits).distinctBy { it.id }, l.at)
        }
        all.value = next
        save(next)
    }

    private fun fits(s: Song) = s.kind != "station" && s.kind != "episode"
}

fun songToJson(s: Song): JSONObject = JSONObject()
    .put("id", s.id)
    .put("title", s.title)
    .put("artist", s.artist)
    .put("album", s.album)
    .put("albumId", s.albumId)
    .put("cover", s.cover ?: "")
    .put("duration", s.duration)
    .put("track", s.track)
    .put("disc", s.disc)
    .put("kind", s.kind)
    .put("url", s.url ?: "")

fun songFromJson(o: JSONObject): Song = Song(
    id = o.getString("id"),
    title = o.optString("title"),
    artist = o.optString("artist"),
    album = o.optString("album"),
    albumId = o.optString("albumId"),
    cover = o.optString("cover").ifEmpty { null },
    duration = o.optLong("duration"),
    track = o.optInt("track"),
    disc = o.optInt("disc", 1),
    kind = o.optString("kind", "server"),
    url = o.optString("url").ifEmpty { null },
)
