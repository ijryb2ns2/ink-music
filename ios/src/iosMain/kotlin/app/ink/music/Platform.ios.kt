@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package app.ink.music

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreCrypto.CC_MD5
import platform.Foundation.NSBundle
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileSize
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSNumber
import platform.Foundation.NSURL
import platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
import platform.Foundation.NSURLSession
import platform.Foundation.NSURLSessionConfiguration
import platform.Foundation.NSUserDefaults
import platform.Foundation.dataTaskWithURL
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.downloadTaskWithRequest
import platform.Foundation.setValue
import platform.Foundation.writeToFile
import platform.UIKit.presentationController
import platform.posix.memcpy
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun NSData.toByteArray(): ByteArray = ByteArray(length.toInt()).also { out ->
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
}

fun ByteArray.toNSData(): NSData = usePinned { NSData.dataWithBytes(if (isEmpty()) null else it.addressOf(0), size.convert()) }

actual suspend fun fetch(url: String): ByteArray = suspendCancellableCoroutine { cont ->
    val u = NSURL.URLWithString(url)
    if (u == null) { cont.resumeWithException(IllegalArgumentException("not an address")); return@suspendCancellableCoroutine }
    val task = NSURLSession.sharedSession.dataTaskWithURL(u) { data, response, error ->
        val code = (response as? NSHTTPURLResponse)?.statusCode?.toInt() ?: 200
        when {
            error != null -> cont.resumeWithException(Exception(error.localizedDescription))
            data == null -> cont.resumeWithException(Exception("nothing came back"))
            code >= 400 -> cont.resumeWithException(Exception("the server said $code"))
            else -> cont.resume(data.toByteArray())
        }
    }
    cont.invokeOnCancellation { task.cancel() }
    task.resume()
}

actual object Store {
    private val d get() = NSUserDefaults.standardUserDefaults
    actual fun get(key: String): String? = d.stringForKey(key)
    actual fun set(key: String, value: String?) { if (value == null) d.removeObjectForKey(key) else d.setObject(value, key) }
}

actual fun md5(s: String): String {
    val data = s.encodeToByteArray()
    val out = UByteArray(16)
    data.usePinned { d -> out.usePinned { o -> CC_MD5(if (data.isEmpty()) null else d.addressOf(0), data.size.convert(), o.addressOf(0)) } }
    return out.joinToString("") { it.toString(16).padStart(2, '0') }
}

actual fun decodeImage(bytes: ByteArray): ImageBitmap? = runCatching { org.jetbrains.skia.Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()

actual fun encodeJpeg(img: ImageBitmap): ByteArray? = runCatching {
    org.jetbrains.skia.Image.makeFromBitmap(img.asSkiaBitmap()).encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 92)?.bytes
}.getOrNull()

actual fun fontBytes(name: String): ByteArray =
    NSBundle.mainBundle.pathForResource(name, "ttf")?.let { NSData.dataWithContentsOfFile(it)?.toByteArray() } ?: ByteArray(0)

actual fun appFolder(): String {
    val base = platform.Foundation.NSSearchPathForDirectoriesInDomains(platform.Foundation.NSApplicationSupportDirectory, platform.Foundation.NSUserDomainMask, true)
        .firstOrNull() as? String ?: platform.Foundation.NSTemporaryDirectory()
    return "$base/ink"
}

actual fun documentsFolder(): String {
    val base = platform.Foundation.NSSearchPathForDirectoriesInDomains(platform.Foundation.NSDocumentDirectory, platform.Foundation.NSUserDomainMask, true)
        .firstOrNull() as? String ?: platform.Foundation.NSTemporaryDirectory()
    return base
}

actual fun bundleText(name: String, ext: String): String? =
    NSBundle.mainBundle.pathForResource(name, ext)?.let { NSData.dataWithContentsOfFile(it)?.toByteArray()?.decodeToString() }

actual fun deviceName(): String = platform.UIKit.UIDevice.currentDevice.name

/** Bonjour: browsing for a type, each found resolved to its host and port (kept alive here till stopped). */
private class Browser(val found: (String, String) -> Unit) : platform.darwin.NSObject(),
    platform.Foundation.NSNetServiceBrowserDelegateProtocol, platform.Foundation.NSNetServiceDelegateProtocol {
    val browser = platform.Foundation.NSNetServiceBrowser()
    val resolving = ArrayList<platform.Foundation.NSNetService>()

    override fun netServiceBrowser(browser: platform.Foundation.NSNetServiceBrowser, didFindService: platform.Foundation.NSNetService, moreComing: Boolean) {
        resolving += didFindService
        didFindService.delegate = this
        didFindService.resolveWithTimeout(5.0)
    }

    override fun netServiceDidResolveAddress(sender: platform.Foundation.NSNetService) {
        val host = sender.hostName?.trimEnd('.') ?: return
        found(sender.name, "$host:${sender.port}")
    }
}

private val browsers = ArrayList<Browser>()

actual fun browse(type: String, found: (String, String) -> Unit): () -> Unit {
    val b = Browser { name, at -> platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) { found(name, at) } }
    b.browser.delegate = b
    b.browser.searchForServicesOfType("$type.", "local.")
    browsers += b
    return { b.browser.stop(); b.resolving.forEach { it.stop() }; browsers -= b }
}

actual fun pixelsOf(img: ImageBitmap, n: Int): IntArray {
    val src = org.jetbrains.skia.Image.makeFromBitmap(img.asSkiaBitmap())
    val info = org.jetbrains.skia.ImageInfo(n, n, org.jetbrains.skia.ColorType.BGRA_8888, org.jetbrains.skia.ColorAlphaType.OPAQUE)
    val s = org.jetbrains.skia.Surface.makeRaster(info)
    val side = minOf(src.width, src.height).toFloat()
    val from = org.jetbrains.skia.Rect.makeXYWH((src.width - side) / 2, (src.height - side) / 2, side, side)
    s.canvas.drawImageRect(src, from, org.jetbrains.skia.Rect.makeWH(n.toFloat(), n.toFloat()),
        org.jetbrains.skia.SamplingMode.LINEAR, org.jetbrains.skia.Paint(), true)
    val b = org.jetbrains.skia.Bitmap().apply { allocPixels(info) }
    s.readPixels(b, 0, 0)
    val bytes = b.readPixels() ?: return IntArray(n * n)
    // BGRA bytes, little-endian: an ARGB int each
    return IntArray(n * n) { i ->
        val o = i * 4
        (bytes[o].toInt() and 255) or ((bytes[o + 1].toInt() and 255) shl 8) or ((bytes[o + 2].toInt() and 255) shl 16) or ((bytes[o + 3].toInt() and 255) shl 24)
    }
}

actual fun imageOf(px: IntArray, n: Int): ImageBitmap {
    val bytes = ByteArray(px.size * 4)
    for (i in px.indices) { val p = px[i]; val o = i * 4; bytes[o] = p.toByte(); bytes[o + 1] = (p shr 8).toByte(); bytes[o + 2] = (p shr 16).toByte(); bytes[o + 3] = (p ushr 24).toByte() }
    return org.jetbrains.skia.Image.makeRaster(org.jetbrains.skia.ImageInfo(n, n, org.jetbrains.skia.ColorType.BGRA_8888, org.jetbrains.skia.ColorAlphaType.OPAQUE), bytes, n * 4)
        .toComposeImageBitmap()
}

actual fun openLink(url: String) { platform.Foundation.NSURL.URLWithString(url)?.let { platform.UIKit.UIApplication.sharedApplication.openURL(it, emptyMap<Any?, Any>(), null) } }

/** Kept till the sign-in ends: delegates must outlive the sheet (UIKit/WebKit hold them weakly). */
private var signInHolders: Pair<Any, Any>? = null

/**
 * Sign in to YouTube Music on this iPhone (2026-12-10): a clean modal WKWebView disguised as Mobile Safari
 * ([BotGuard.ua], just as the phone strips `; wv)`), with its own fresh cookie store. Once login lands on
 * YouTube Music with a session cookie, its cookies and page ids (`VISITOR_DATA`, `DATASYNC_ID`, version)
 * are read, the sheet closes, and the auth JSON is returned for [Tube.take].
 */
actual suspend fun youtubeSignIn(): String? = suspendCancellableCoroutine { cont ->
    val url = NSURL.URLWithString(SIGN_IN_URL) ?: run { cont.resume(null); return@suspendCancellableCoroutine }
    var settled = false
    var vcRef: platform.UIKit.UIViewController? = null
    var webRef: platform.WebKit.WKWebView? = null
    fun finish(result: String?) {
        if (settled) return
        settled = true
        signInHolders = null
        webRef?.navigationDelegate = null
        webRef?.stopLoading()
        webRef = null
        val v = vcRef
        vcRef = null
        if (v != null && v.presentingViewController != null) v.dismissViewControllerAnimated(true) { cont.resume(result) }
        else cont.resume(result)
    }
    cont.invokeOnCancellation {
        platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
            settled = true
            signInHolders = null
            webRef?.navigationDelegate = null
            webRef?.stopLoading()
            webRef = null
            vcRef?.takeIf { it.presentingViewController != null }?.dismissViewControllerAnimated(false, null)
            vcRef = null
        }
    }
    platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue()) {
        if (settled) return@dispatch_async
        val app = platform.UIKit.UIApplication.sharedApplication
        val window = app.keyWindow ?: (app.windows.firstOrNull() as? platform.UIKit.UIWindow)
        var top = window?.rootViewController
        while (top?.presentedViewController != null) top = top.presentedViewController
        if (top == null) { finish(null); return@dispatch_async }

        val vc = platform.UIKit.UIViewController()
        vc.view.backgroundColor = platform.UIKit.UIColor.blackColor
        vc.overrideUserInterfaceStyle = platform.UIKit.UIUserInterfaceStyle.UIUserInterfaceStyleDark

        val bar = platform.UIKit.UIView()
        bar.backgroundColor = platform.UIKit.UIColor.blackColor
        bar.translatesAutoresizingMaskIntoConstraints = false

        val title = platform.UIKit.UILabel()
        title.text = "youtube music"
        title.textColor = platform.UIKit.UIColor.lightGrayColor
        title.font = platform.UIKit.UIFont.systemFontOfSize(14.0)
        title.translatesAutoresizingMaskIntoConstraints = false

        val close = platform.UIKit.UIButton.buttonWithType(platform.UIKit.UIButtonTypeSystem)
        close.setTitle("close", platform.UIKit.UIControlStateNormal)
        close.setTitleColor(platform.UIKit.UIColor.lightGrayColor, platform.UIKit.UIControlStateNormal)
        close.translatesAutoresizingMaskIntoConstraints = false
        close.addAction(platform.UIKit.UIAction.actionWithTitle("close", null, null) { _ -> finish(null) }, platform.UIKit.UIControlEventTouchUpInside)

        val config = platform.WebKit.WKWebViewConfiguration()
        config.websiteDataStore = platform.WebKit.WKWebsiteDataStore.nonPersistentDataStore()
        val web = platform.WebKit.WKWebView(frame = platform.CoreGraphics.CGRectMake(0.0, 0.0, 0.0, 0.0), configuration = config)
        web.customUserAgent = BotGuard.ua
        web.backgroundColor = platform.UIKit.UIColor.blackColor
        web.scrollView.backgroundColor = platform.UIKit.UIColor.blackColor
        web.translatesAutoresizingMaskIntoConstraints = false

        var taking = false
        val nav = object : platform.darwin.NSObject(), platform.WebKit.WKNavigationDelegateProtocol {
            override fun webView(webView: platform.WebKit.WKWebView, didFinishNavigation: platform.WebKit.WKNavigation?) {
                if (settled || taking) return
                val current = webView.URL?.absoluteString ?: return
                if (!current.startsWith(InnerTube.BASE)) return
                webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { list ->
                    if (settled || taking) return@getAllCookies
                    val mine = list.orEmpty().filterIsInstance<platform.Foundation.NSHTTPCookie>().filter { "youtube.com" in it.domain }
                    val cookie = mine.joinToString("; ") { "${it.name}=${it.value}" }
                    if ("SAPISID=" !in cookie && "__Secure-3PAPISID=" !in cookie) return@getAllCookies
                    taking = true
                    webView.evaluateJavaScript(
                        "(function(){try{return JSON.stringify([ytcfg.get('VISITOR_DATA'),ytcfg.get('DATASYNC_ID'),ytcfg.get('INNERTUBE_CLIENT_VERSION')])}catch(e){return '[]'}})()"
                    ) { value, _ ->
                        val ids = runCatching { JSONArray(value as? String ?: "[]") }.getOrDefault(JSONArray())
                        fun id(i: Int) = ids.optString(i).takeIf { it.isNotEmpty() && it != "null" }.orEmpty()
                        finish(JSONObject().put("cookie", cookie).put("visitor", id(0)).put("sync", id(1)).put("version", id(2)).toString())
                    }
                }
            }
        }
        val dismiss = object : platform.darwin.NSObject(), platform.UIKit.UIAdaptivePresentationControllerDelegateProtocol {
            override fun presentationControllerDidDismiss(presentationController: platform.UIKit.UIPresentationController) { finish(null) }
        }
        signInHolders = nav to dismiss
        web.navigationDelegate = nav
        vc.presentationController?.delegate = dismiss

        bar.addSubview(title)
        bar.addSubview(close)
        vc.view.addSubview(bar)
        vc.view.addSubview(web)
        platform.UIKit.NSLayoutConstraint.activateConstraints(listOf(
            bar.topAnchor.constraintEqualToAnchor(vc.view.safeAreaLayoutGuide.topAnchor),
            bar.leadingAnchor.constraintEqualToAnchor(vc.view.leadingAnchor),
            bar.trailingAnchor.constraintEqualToAnchor(vc.view.trailingAnchor),
            bar.heightAnchor.constraintEqualToConstant(44.0),
            web.topAnchor.constraintEqualToAnchor(bar.bottomAnchor),
            web.leadingAnchor.constraintEqualToAnchor(vc.view.leadingAnchor),
            web.trailingAnchor.constraintEqualToAnchor(vc.view.trailingAnchor),
            web.bottomAnchor.constraintEqualToAnchor(vc.view.bottomAnchor),
            title.leadingAnchor.constraintEqualToAnchor(bar.leadingAnchor, 16.0),
            title.centerYAnchor.constraintEqualToAnchor(bar.centerYAnchor),
            close.trailingAnchor.constraintEqualToAnchor(bar.trailingAnchor, -16.0),
            close.centerYAnchor.constraintEqualToAnchor(bar.centerYAnchor),
        ))

        vcRef = vc
        webRef = web
        web.loadRequest(platform.Foundation.NSURLRequest.requestWithURL(url))
        top.presentViewController(vc, animated = true, completion = null)
    }
}

/** Google's sign-in, then youtube.com's own sign-in step (its cookies), then YouTube Music (as the phone's). */
private const val SIGN_IN_URL = "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true" +
    "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F"

actual fun appVersion(): String =
    (platform.Foundation.NSBundle.mainBundle.infoDictionary?.get("CFBundleShortVersionString") as? String) ?: "1.0"

actual fun copyText(text: String) {
    platform.UIKit.UIPasteboard.generalPasteboard.string = text
}

private val offlineDownloadSession: NSURLSession by lazy {
    val cfg = platform.Foundation.NSURLSessionConfiguration.defaultSessionConfiguration()
    cfg.URLCache = null
    cfg.requestCachePolicy = platform.Foundation.NSURLRequestReloadIgnoringLocalCacheData
    cfg.timeoutIntervalForRequest = 30.0
    cfg.timeoutIntervalForResource = 600.0
    NSURLSession.sessionWithConfiguration(cfg)
}

actual suspend fun downloadToFile(url: String, baseDestPath: String, maxBytes: Long): String? {
    val u = NSURL.URLWithString(url) ?: return null
    val req = platform.Foundation.NSMutableURLRequest.requestWithURL(u).apply {
        setValue(AGENT, forHTTPHeaderField = "User-Agent")
    }
    return suspendCancellableCoroutine { cont ->
        val task = offlineDownloadSession.downloadTaskWithRequest(req) { tmpUrl, response, error ->
            if (error != null || tmpUrl == null) {
                cont.resume(null)
                return@downloadTaskWithRequest
            }
            val http = response as? NSHTTPURLResponse
            val code = http?.statusCode?.toInt() ?: 200
            if (code >= 400) {
                cont.resume(null)
                return@downloadTaskWithRequest
            }
            val expectedLen = http?.expectedContentLength ?: -1L
            if (expectedLen > maxBytes) {
                cont.resume(null)
                return@downloadTaskWithRequest
            }
            val mime = http?.MIMEType?.lowercase().orEmpty()
            val urlPath = u.path?.lowercase().orEmpty()
            val ext = when {
                "mpeg" in mime || "mp3" in mime -> "mp3"
                "flac" in mime -> "flac"
                "ogg" in mime || "opus" in mime -> "ogg"
                "wav" in mime -> "wav"
                "aac" in mime || "adts" in mime -> "aac"
                "mp4" in mime || "m4a" in mime -> "m4a"
                urlPath.endsWith(".mp3") -> "mp3"
                urlPath.endsWith(".flac") -> "flac"
                urlPath.endsWith(".ogg") -> "ogg"
                urlPath.endsWith(".wav") -> "wav"
                else -> "m4a"
            }
            val finalPath = "$baseDestPath.$ext"
            val destUrl = NSURL.fileURLWithPath(finalPath)
            val fm = platform.Foundation.NSFileManager.defaultManager
            runCatching { fm.removeItemAtURL(destUrl, null) }
            val moved = fm.moveItemAtURL(tmpUrl, destUrl, null)
            val size = (fm.attributesOfItemAtPath(finalPath, null)?.get(platform.Foundation.NSFileSize) as? platform.Foundation.NSNumber)?.longLongValue ?: 0L
            if (moved && size in 4_096L..maxBytes) {
                cont.resume(finalPath)
            } else {
                runCatching { fm.removeItemAtURL(destUrl, null) }
                cont.resume(null)
            }
        }
        cont.invokeOnCancellation { task.cancel() }
        task.resume()
    }
}

actual suspend fun savePosterToPhotos(img: ImageBitmap): Result<Unit> {
    val bytes = runCatching {
        org.jetbrains.skia.Image.makeFromBitmap(img.asSkiaBitmap())
            .encodeToData(org.jetbrains.skia.EncodedImageFormat.PNG, 100)?.bytes
    }.getOrNull() ?: return Result.failure(IllegalStateException("could not encode poster"))
    val driver = PhotoSaveBridge.driver
        ?: return Result.failure(IllegalStateException("photo saver unavailable"))
    val tmpDir = platform.Foundation.NSTemporaryDirectory().trimEnd('/')
    val path = "$tmpDir/ink-broadside-${nowMs()}.png"
    val wrote = bytes.toNSData().writeToFile(path, true)
    if (!wrote) return Result.failure(IllegalStateException("could not write temporary poster"))
    return suspendCancellableCoroutine { cont ->
        driver.saveImageAtPath(path) { err ->
            runCatching { NSFileManager.defaultManager.removeItemAtPath(path, null) }
            if (cont.isActive) {
                if (err == null) cont.resume(Result.success(Unit))
                else cont.resume(Result.failure(IllegalStateException(err)))
            }
        }
    }
}

actual fun prefetchMotionCover(url: String) {
    MotionFileCache.prefetch(url)
}

