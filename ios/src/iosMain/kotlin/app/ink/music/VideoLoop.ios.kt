@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.ink.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.allowsExternalPlayback
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.presentationSize
import platform.AVFoundation.preventsDisplaySleepDuringVideoPlayback
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.status
import platform.AVFoundation.timeControlStatus
import platform.CoreGraphics.CGRectGetHeight
import platform.CoreGraphics.CGRectGetWidth
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIColor
import platform.UIKit.UIView

private class LoopView(
    val player: AVPlayer,
    val playerLayer: AVPlayerLayer,
    var onAttach: (() -> Unit)? = null,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    var surfaceReady: Boolean = false
    var targetAlpha: Double = 0.0

    init {
        backgroundColor = UIColor.clearColor
        opaque = false
        layer.opaque = false
        userInteractionEnabled = false
        clipsToBounds = true
        hidden = true
        alpha = 0.0
        playerLayer.opaque = false
        playerLayer.backgroundColor = UIColor.clearColor.CGColor
        layer.addSublayer(playerLayer)
    }

    fun applyVisibility() {
        val visible = surfaceReady && targetAlpha > 0.005
        hidden = !visible
        alpha = if (visible) targetAlpha else 0.0
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) onAttach?.invoke()
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        val bw = CGRectGetWidth(bounds)
        val bh = CGRectGetHeight(bounds)
        val (vw, vh) = player.currentItem?.presentationSize?.useContents { width to height } ?: (0.0 to 0.0)
        val target = if (bw > 0.0 && bh > 0.0 && vw > 0.0 && vh > 0.0) {
            val scale = maxOf(bw / vw, bh / vh)
            val rw = vw * scale
            val rh = vh * scale
            val x = (bw - rw) / 2.0
            // Bias vertical crop upward (18% top / 82% bottom) so portraits/heads aren't sliced off
            val y = (bh - rh) * 0.18
            CGRectMake(x, y, rw, rh)
        } else {
            bounds
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        playerLayer.frame = target
        CATransaction.commit()
    }
}

/**
 * Loops both HLS `.m3u8` (Apple Music motion artwork) and `.mp4` (Spotify Canvas) reliably using a plain AVPlayer.
 * Recovers AVPlayerLayer video surfaces after iOS Lock Screen / backgrounding (re-attaching layer.player, hiding
 * the view whenever !readyForDisplay so static artwork beneath never turns black, and nudging paused frames).
 */
private class LoopHolder(
    val sourceUrl: NSURL,
    val isLocalFile: Boolean,
    val player: AVPlayer,
    val layer: AVPlayerLayer,
    val view: LoopView,
    var onSurfaceChanged: (Boolean) -> Unit,
    var onWake: () -> Unit,
) {
    var shouldPlay: Boolean = false
    var wakeSettling: Boolean = false
    private val observers = mutableListOf<Any>()

    init {
        val nc = NSNotificationCenter.defaultCenter
        val q = NSOperationQueue.mainQueue
        observers += nc.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, q) { note ->
            if (note?.`object` === player.currentItem && shouldPlay) {
                val zero = CMTimeMake(0, 1)
                player.seekToTime(CMTimeMakeWithSeconds(0.0, 600), toleranceBefore = zero, toleranceAfter = zero) { finished ->
                    if (finished && shouldPlay) player.play()
                }
            }
        }
        observers += nc.addObserverForName(AVPlayerItemPlaybackStalledNotification, null, q) { note ->
            if (note?.`object` === player.currentItem && shouldPlay) {
                player.play()
            }
        }
        observers += nc.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, null, q) { note ->
            if (note?.`object` === player.currentItem && shouldPlay) {
                forceReloadItem()
            }
        }
        observers += nc.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, q) { _ ->
            // Pause & hide immediately when entering background/lock so stale black surfaces never obscure album art
            wakeSettling = true
            player.pause()
            view.surfaceReady = false
            view.applyVisibility()
            onSurfaceChanged(false)
        }
        observers += nc.addObserverForName(UIApplicationWillEnterForegroundNotification, null, q) { _ ->
            recoverSurfaceAndResume(rebindLayer = true)
        }
        observers += nc.addObserverForName(UIApplicationDidBecomeActiveNotification, null, q) { _ ->
            recoverSurfaceAndResume(rebindLayer = !layer.readyForDisplay)
        }
        view.onAttach = { recoverSurfaceAndResume(rebindLayer = !layer.readyForDisplay) }
    }

    fun recoverSurfaceAndResume(rebindLayer: Boolean) {
        wakeSettling = true
        view.surfaceReady = false
        view.applyVisibility()
        onSurfaceChanged(false)
        if (rebindLayer) {
            // Re-binding layer.player forces CoreAnimation to recreate the VideoToolbox render surface after lock/background
            CATransaction.begin()
            CATransaction.setDisableActions(true)
            layer.player = null
            layer.player = player
            CATransaction.commit()
        }
        val item = player.currentItem
        if (item == null || item.status == AVPlayerItemStatusFailed) {
            val fresh = AVPlayerItem(uRL = sourceUrl)
            player.replaceCurrentItemWithPlayerItem(fresh)
        }
        if (shouldPlay) {
            player.play()
        } else {
            val t = player.currentTime()
            val zero = CMTimeMake(0, 1)
            player.seekToTime(t, toleranceBefore = zero, toleranceAfter = zero)
        }
        onWake()
    }

    fun forceReloadItem() {
        wakeSettling = true
        view.surfaceReady = false
        view.applyVisibility()
        onSurfaceChanged(false)
        val prevSec = CMTimeGetSeconds(player.currentTime()).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val fresh = AVPlayerItem(uRL = sourceUrl)
        player.replaceCurrentItemWithPlayerItem(fresh)
        if (prevSec > 0.05) {
            val zero = CMTimeMake(0, 1)
            player.seekToTime(CMTimeMakeWithSeconds(prevSec, 600), toleranceBefore = zero, toleranceAfter = zero) { finished ->
                if (finished && shouldPlay) player.play()
            }
        }
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.player = null
        layer.player = player
        CATransaction.commit()
        if (shouldPlay) player.play()
    }

    fun resumeIfNeeded() {
        val item = player.currentItem
        if (item == null || item.status == AVPlayerItemStatusFailed) {
            player.replaceCurrentItemWithPlayerItem(AVPlayerItem(uRL = sourceUrl))
        }
        if (shouldPlay) {
            if (player.rate == 0f) player.play()
        } else {
            player.pause()
        }
    }

    fun release() {
        view.onAttach = null
        val nc = NSNotificationCenter.defaultCenter
        observers.forEach { nc.removeObserver(it) }
        observers.clear()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        layer.player = null
        layer.removeFromSuperlayer()
    }
}

@Composable
actual fun VideoLoop(
    url: String,
    playing: Boolean,
    alpha: Float,
    modifier: Modifier,
    onReadyChange: (Boolean) -> Unit,
) {
    val readyCallback by rememberUpdatedState(onReadyChange)
    val isPlaying by rememberUpdatedState(playing)
    val mixing by Automix.mixing.collectAsState()
    val online by OfflineNetworkBridge.online.collectAsState()
    var resolvedSource by remember(url) { mutableStateOf<String?>(null) }
    // Off-main check for local .mp4 cache; start fast with HLS if uncached (outside AutoMix) when online, and promote
    // cleanly to local .mp4 once downloaded. Never mount UIKitView with an uncached network URL while offline so the
    // UIKit punch-hole never obscures the offline static album cover.
    LaunchedEffect(url, mixing != null, online) {
        if (resolvedSource != null && !resolvedSource!!.startsWith("http")) return@LaunchedEffect
        val local = Here.off { MotionFileCache.cachedPath(url) }
        if (local != null) {
            resolvedSource = local
            return@LaunchedEffect
        }
        if (!online) {
            resolvedSource = null
            return@LaunchedEffect
        }
        if (mixing != null) {
            val downloaded = withContext(Dispatchers.IO) { MotionFileCache.videoPath(url) }
            if (downloaded != null) resolvedSource = downloaded
            return@LaunchedEffect
        }
        // Stagger uncached HLS AVPlayer cold-start slightly if resolvedSource was previously withheld during AutoMix
        if (resolvedSource == null) delay(240)
        resolvedSource = url
        val downloaded = withContext(Dispatchers.IO) { MotionFileCache.videoPath(url) }
        if (downloaded != null) resolvedSource = downloaded
    }
    val playSource = resolvedSource ?: run {
        LaunchedEffect(url, online) { readyCallback(false) }
        return
    }
    val isLocalFile = !playSource.startsWith("http")
    key(url, isLocalFile) {
        var wakeGen by remember(url, isLocalFile) { mutableIntStateOf(0) }
        var loadFailed by remember(url, isLocalFile) { mutableStateOf(false) }
        if (loadFailed) return@key
        val holder = remember(url, isLocalFile) {
            val u = if (isLocalFile) NSURL.fileURLWithPath(playSource) else NSURL.URLWithString(playSource)
            u ?: return@remember null
            val player = AVPlayer(uRL = u)
            player.muted = true
            player.allowsExternalPlayback = false
            player.automaticallyWaitsToMinimizeStalling = !isLocalFile
            player.actionAtItemEnd = AVPlayerActionAtItemEndNone
            player.preventsDisplaySleepDuringVideoPlayback = false
            val layer = AVPlayerLayer.playerLayerWithPlayer(player)
            layer.videoGravity = AVLayerVideoGravityResizeAspectFill
            val view = LoopView(player, layer)
            LoopHolder(
                sourceUrl = u,
                isLocalFile = isLocalFile,
                player = player,
                layer = layer,
                view = view,
                onSurfaceChanged = { readyCallback(it) },
                onWake = { wakeGen += 1 },
            )
        } ?: return@key

        LaunchedEffect(url, isLocalFile, wakeGen) {
            holder.onSurfaceChanged = { readyCallback(it) }
            var waited = 0
            while ((!holder.layer.readyForDisplay || holder.player.currentItem?.status != AVPlayerItemStatusReadyToPlay) && waited < 900) {
                delay(30)
                waited += 30
            }
            // If iOS dropped the HLS/MP4 decoder on lock screen and readyForDisplay didn't recover, rebuild the item once
            if (!holder.layer.readyForDisplay && wakeGen > 0) {
                holder.forceReloadItem()
                var reloadWait = 0
                while ((!holder.layer.readyForDisplay || holder.player.currentItem?.status != AVPlayerItemStatusReadyToPlay) && reloadWait < 1_500) {
                    delay(30)
                    reloadWait += 30
                }
            }
            if (holder.layer.readyForDisplay) {
                val startPts = CMTimeGetSeconds(holder.player.currentTime()).let { if (it.isNaN()) 0.0 else it }
                var frameWait = 0
                while (frameWait < 550) {
                    val (vw, vh) = holder.player.currentItem?.presentationSize?.useContents { width to height } ?: (0.0 to 0.0)
                    val pts = CMTimeGetSeconds(holder.player.currentTime()).let { if (it.isNaN()) 0.0 else it }
                    val moved = if (holder.wakeSettling && isPlaying) {
                        kotlin.math.abs(pts - startPts) > 0.03 || frameWait >= 150
                    } else {
                        !isPlaying || pts > 0.03
                    }
                    if (vw > 0.0 && vh > 0.0 && moved) break
                    delay(25)
                    frameWait += 25
                }
                holder.wakeSettling = false
                holder.view.surfaceReady = true
                holder.view.setNeedsLayout()
                holder.view.layoutIfNeeded()
                holder.view.applyVisibility()
                readyCallback(true)
            } else {
                holder.wakeSettling = false
                holder.view.surfaceReady = false
                holder.view.applyVisibility()
                readyCallback(false)
                // If an uncached network stream couldn't render within timeout (e.g. captive portal / flaky 4G),
                // unmount UIKitView so its punch-hole never turns the album art underneath black.
                if (!isLocalFile && !OfflineNetworkBridge.online.value) {
                    loadFailed = true
                    return@LaunchedEffect
                }
            }

            // Watchdog: keep looping reliably if iOS pauses/stalls HLS or misses an end-of-item notification
            var prevPts = -1.0
            var stalledTicks = 0
            while (true) {
                delay(1_200)
                if (!isPlaying) {
                    stalledTicks = 0
                    continue
                }
                val item = holder.player.currentItem
                if (item == null || item.status == AVPlayerItemStatusFailed) {
                    holder.forceReloadItem()
                    stalledTicks = 0
                    continue
                }
                val dur = CMTimeGetSeconds(item.duration).let { if (it.isNaN() || it <= 0.0) 0.0 else it }
                val pts = CMTimeGetSeconds(holder.player.currentTime()).let { if (it.isNaN()) 0.0 else it }
                if (dur > 0.5 && pts >= dur - 0.12) {
                    val zero = CMTimeMake(0, 1)
                    holder.player.seekToTime(CMTimeMakeWithSeconds(0.0, 600), toleranceBefore = zero, toleranceAfter = zero) { finished ->
                        if (finished && holder.shouldPlay) holder.player.play()
                    }
                    stalledTicks = 0
                    prevPts = 0.0
                    continue
                }
                val moving = holder.player.timeControlStatus == AVPlayerTimeControlStatusPlaying &&
                    holder.player.rate > 0f &&
                    (prevPts < 0.0 || kotlin.math.abs(pts - prevPts) > 0.02)
                if (!moving) {
                    stalledTicks++
                    holder.player.play()
                    if (stalledTicks >= 3) {
                        holder.forceReloadItem()
                        stalledTicks = 0
                    }
                } else {
                    stalledTicks = 0
                }
                prevPts = pts
            }
        }

        UIKitView(
            factory = {
                holder.shouldPlay = playing
                holder.view.targetAlpha = alpha.toDouble()
                holder.view.applyVisibility()
                holder.resumeIfNeeded()
                holder.view
            },
            modifier = modifier,
            update = { view ->
                holder.shouldPlay = playing
                view.targetAlpha = alpha.toDouble()
                if (!holder.wakeSettling && holder.layer.readyForDisplay && !view.surfaceReady) {
                    view.surfaceReady = true
                } else if (!holder.layer.readyForDisplay && view.surfaceReady) {
                    view.surfaceReady = false
                    readyCallback(false)
                }
                view.applyVisibility()
                holder.resumeIfNeeded()
            },
            onRelease = {
                holder.release()
            },
        )
    }
}
