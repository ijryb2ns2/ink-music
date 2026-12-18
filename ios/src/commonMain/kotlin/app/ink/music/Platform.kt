package app.ink.music

import androidx.compose.ui.graphics.ImageBitmap

/** What the iPhone does its own way: the network, keeping a few words, a sum, a picture, a font. */
expect suspend fun fetch(url: String): ByteArray
expect object Store {
    fun get(key: String): String?
    fun set(key: String, value: String?)
}
expect fun md5(s: String): String
expect fun decodeImage(bytes: ByteArray): ImageBitmap?
expect fun encodeJpeg(img: ImageBitmap): ByteArray?
expect fun fontBytes(name: String): ByteArray

/** The app's own folder for its files (Application Support). */
expect fun appFolder(): String
/** The app's user-visible Documents folder (exposed in the iOS Files app). */
expect fun documentsFolder(): String
/** A file shipped in the app (ink-radio.json). */
expect fun bundleText(name: String, ext: String): String?
/** Services of a type on this wifi (Bonjour), each as (its name, "host:port"); the returned function stops looking. */
expect fun browse(type: String, found: (String, String) -> Unit): () -> Unit
/** This iPhone's name, as it calls itself ("Bronson's iPhone"). */
expect fun deviceName(): String
/** A web page opened in the browser (ink, made by). */
expect fun openLink(url: String)
/** Sign in to YouTube Music on this iPhone: the auth JSON (cookies, visitor, sync, version) or null. */
expect suspend fun youtubeSignIn(): String?
/** The app's version, as its bundle says. */
expect fun appVersion(): String
/** Copy plain text to the system pasteboard. */
expect fun copyText(text: String)
/** Stream-download `url` directly to disk (`$baseDestPath.<ext>`), returning the final file path or null on failure. */
expect suspend fun downloadToFile(url: String, baseDestPath: String, maxBytes: Long = 256L * 1024L * 1024L): String?
/** Save a rendered poster ImageBitmap as lossless PNG into the system Photo Library. */
expect suspend fun savePosterToPhotos(img: ImageBitmap): Result<Unit>
/** Prefetch a motion cover video into the local cache if supported on this platform. */
expect fun prefetchMotionCover(url: String)

interface PhotoSaveDriver {
    fun saveImageAtPath(path: String, done: (String?) -> Unit)
}

object PhotoSaveBridge {
    var driver: PhotoSaveDriver? = null
}

/** Live network reachability / unmetered Wi-Fi state pushed from Swift's NWPathMonitor. */
object OfflineNetworkBridge {
    val online = kotlinx.coroutines.flow.MutableStateFlow(true)
    val unmeteredWifi = kotlinx.coroutines.flow.MutableStateFlow(true)
    var onUnmeteredChanged: (() -> Unit)? = null

    fun update(isOnline: Boolean, isUnmetered: Boolean) {
        val wasUnmetered = unmeteredWifi.value
        online.value = isOnline
        unmeteredWifi.value = isUnmetered
        if (!wasUnmetered && isUnmetered) onUnmeteredChanged?.invoke()
    }
}
