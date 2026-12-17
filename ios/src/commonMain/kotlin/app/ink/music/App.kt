package app.ink.music

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * ink music on the iPhone (2026-11-07): your server (signed in here, or brought by pairing with your computer), or
 * YouTube Music (signed in here, or as a visitor), and the places the phone has: listen, records, INK, podcasts,
 * radio, settings. No server needed: YouTube Music alone opens the places (2026-12-10).
 */
@Composable
fun App() {
    val account by Server.account.collectAsState()
    val who by Tube.who.collectAsState()
    val peers by Together.peers.collectAsState()
    var youtubeOnly by remember { mutableStateOf(Store.get("youtube.only") == "1") }
    LaunchedEffect(Unit) {
        Here.dir
        Here.off {
            Blocked.load()
            HereLists.start()
            Offline.start()
            KeepLoved.start()
            Automix.loadSignatures()
            TonePrefs.registerApplier { bass, mid, treble, space ->
                AudioFilterBridge.driver?.setToneEq(bass, mid, treble, space)
            }
            ListenBrainz.start(Here.dir)
            Tube.start()
            SpotifyHanded.start()
        }
        Together.open()
        Here.off { Tube.warm() }
        if (account != null) {
            Server.starredSongsOrNull()?.let { Loved.reconcileServer(it) }
            runCatching { Server.readPlaylists() }
        }
    }
    Box(Modifier.fillMaxSize().background(Ink.black)) {
        if (account == null && who == null && !youtubeOnly) {
            if (Pages.pairing) Pairing { Pages.pairing = false } else SignIn(paired = peers.isNotEmpty()) {
                youtubeOnly = true; Store.set("youtube.only", "1")
            }
        } else Places()
    }
}

@Composable
fun Field(name: String, value: String, onValue: (String) -> Unit, secret: Boolean = false, type: KeyboardType = KeyboardType.Text) {
    Column(Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        BasicText(name, style = pixel(12.sp, Ink.mid))
        Spacer(Modifier.height(6.dp))
        BasicTextField(value, onValue, singleLine = true, textStyle = headline(18.sp), cursorBrush = SolidColor(Ink.ink),
            keyboardOptions = KeyboardOptions(keyboardType = type, autoCorrectEnabled = false),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.line))
    }
}

/** Your server, once: its address, you, your password (kept as a token, never as it is); or YouTube Music, signed in or as a visitor. */
@Composable
private fun SignIn(paired: Boolean, onYoutube: () -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var said by remember { mutableStateOf<String?>(null) }
    var tube by remember { mutableStateOf<String?>(null) }
    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 24.dp).padding(top = 40.dp, bottom = 32.dp)) {
        BasicText("INK MUSIC", style = headline(52.sp))
        BasicText("your server: navidrome, or any subsonic", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 6.dp, bottom = 32.dp))
        Field("address", address, { address = it }, type = KeyboardType.Uri)
        Field("name", user, { user = it })
        Field("password", password, { password = it }, secret = true, type = KeyboardType.Password)
        Word(if (said == "signing in") "SIGNING IN" else "SIGN IN", headline(40.sp, if (said == "signing in") Ink.dim else Ink.ink)) {
            if (said == "signing in") return@Word
            said = "signing in"
            scope.launch { said = runCatching { Server.signIn(address, user, password) }.exceptionOrNull()?.let { "couldn't: ${it.message.orEmpty().lowercase()}" } }
        }
        said?.takeIf { it != "signing in" }?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(36.dp))
        BasicText("or youtube music: search and play anything, no account needed", style = pixel(12.sp, Ink.mid))
        Spacer(Modifier.height(12.dp))
        Word(if (tube == "signing in") "SIGNING IN" else "SIGN IN TO YOUTUBE MUSIC", headline(22.sp, if (tube == "signing in") Ink.dim else Ink.ink)) {
            if (tube == "signing in") return@Word
            tube = "signing in"
            scope.launch {
                val auth = runCatching { youtubeSignIn() }.getOrNull()
                if (auth != null) {
                    Here.off { Tube.take(auth) }
                    if (Tube.who.value != null) onYoutube() else tube = "youtube music didn't take it. try again"
                } else tube = "not signed in. try again"
            }
        }
        Word("USE YOUTUBE MUSIC", headline(22.sp)) { onYoutube() }
        tube?.takeIf { it != "signing in" }?.let { BasicText(it, style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 8.dp)) }
        Spacer(Modifier.height(36.dp))
        BasicText(if (paired) "paired: your server comes across at the next sync" else "or bring it from ink music on your computer",
            style = pixel(12.sp, Ink.mid))
        if (!paired) Word("PAIR WITH YOUR COMPUTER", headline(22.sp)) { Pages.pairing = true }
        }
    }
}

@Composable
fun Cover(id: String?, size: Int, name: String, modifier: Modifier) {
    val img by produceState<ImageBitmap?>(Images.cached(id, size), id, size) {
        value = Images.cached(id, size)
        if (value == null && id != null) value = Images.load(id, size)
    }
    Box(modifier.background(Ink.plate)) {
        val i = img
        if (i != null) Image(i, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else BasicText(name.uppercase(), style = headline(16.sp, Ink.mid), maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp))
    }
}

/** Every saved record on your server and YouTube Music, newest or a to z. */
@Composable
fun RecordsPlace(top: androidx.compose.ui.unit.Dp, foot: androidx.compose.ui.unit.Dp) {
    val account by Server.account.collectAsState()
    val who by Tube.who.collectAsState()
    val tubeLib by Tube.library.collectAsState()
    val justYours by PlaceFilter.justYours.collectAsState()
    var order by remember { mutableStateOf("newest") }
    LaunchedEffect(who, justYours) {
        if (who != null && !justYours && Tube.library.value == null) Here.off { Tube.readLibrary() }
    }
    val serverAlbums by produceState<List<Album>?>(null, order, account) {
        value = if (account == null) emptyList()
        else runCatching { Server.albums(if (order == "newest") "newest" else "alphabeticalByName") }.getOrDefault(emptyList())
    }
    val tubeAlbums = remember(tubeLib, order, who, justYours) {
        if (who == null || justYours) emptyList()
        else {
            val raw = tubeLib?.albums.orEmpty()
            if (order == "a to z") raw.sortedBy { it.title.lowercase() } else raw
        }
    }
    val combined = remember(serverAlbums, tubeAlbums, order) {
        val list = serverAlbums.orEmpty() + tubeAlbums
        if (order == "a to z") list.sortedBy { it.title.lowercase() } else list
    }
    val loading = (account != null && serverAlbums == null) || (who != null && !justYours && tubeLib == null)
    LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top, bottom = foot),
        horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
                    for (o in listOf("newest", "a to z")) Word(o, pixel(14.sp, if (order == o) Ink.ink else Ink.dim)) { order = o }
                }
                when {
                    account == null && (who == null || justYours) ->
                        BasicText("no server or youtube music signed in — add one in settings", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 10.dp))
                    combined.isEmpty() && !loading ->
                        BasicText("no saved albums yet — open any album and tap save to library", style = pixel(12.sp, Ink.mid), modifier = Modifier.padding(top = 10.dp))
                }
            }
        }
        if (loading && combined.isEmpty()) {
            items(6) {
                Column(Modifier.fillMaxWidth()) {
                    SkeletonBlock(Modifier.fillMaxWidth().aspectRatio(1f))
                    Spacer(Modifier.height(8.dp))
                    SkeletonBlock(Modifier.fillMaxWidth(0.75f).height(14.dp))
                    Spacer(Modifier.height(5.dp))
                    SkeletonBlock(Modifier.fillMaxWidth(0.48f).height(10.dp))
                }
            }
        } else {
            items(combined, key = { it.id }) { a -> RecordTile(a, Modifier.fillMaxWidth()) }
        }
    }
}

/** A record as a cover, its name, whose: opens it. */
@Composable
fun RecordTile(a: Album, modifier: Modifier, showYear: Boolean = false) {
    Column(modifier.clickable(remember { MutableInteractionSource() }, indication = null) { Pages.open(Page.Record(a)) }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            Cover(a.cover, 400, a.title, Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().border(1.dp, Ink.line))
        }
        BasicText(a.title.uppercase(), style = headline(15.sp), maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
        val sub = if (showYear && a.year > 0) "${a.year} · ${a.artist.lowercase()}".trimEnd(' ', '·') else a.artist.lowercase()
        if (sub.isNotEmpty()) BasicText(sub, style = pixel(12.sp, Ink.mid), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
