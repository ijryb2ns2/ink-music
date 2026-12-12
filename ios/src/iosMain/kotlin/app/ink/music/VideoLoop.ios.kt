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
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.allowsExternalPlayback
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.presentationSize
import platform.AVFoundation.preventsDisplaySleepDuringVideoPlayback
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.status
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
    private val observers = mutableListOf<Any>()

    init {
        val nc = NSNotificationCenter.defaultCenter
        val q = NSOperationQueue.mainQueue
        observers += nc.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, q) { note ->
            if (note?.`object` === player.currentItem && shouldPlay) {
                player.seekToTime(CMTimeMakeWithSeconds(0.0, 600))
                player.play()
            }
        }
        observers += nc.addObserverForName(AVPlayerItemPlaybackStalledNotification, null, q) { note ->
            if (note?.`object` === player.currentItem && shouldPlay) {
                player.play()
            }
        }
        observers += nc.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, q) { _ ->
            // Hide immediately when entering background/lock so stale black surfaces never obscure album art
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
        if (!layer.readyForDisplay) {
            view.surfaceReady = false
            view.applyVisibility()
            onSurfaceChanged(false)
        }
        onWake()
    }

    fun forceReloadItem() {
        val prevSec = CMTimeGetSeconds(player.currentTime()).takeIf { !it.isNaN() && it > 0.0 } ?: 0.0
        val fresh = AVPlayerItem(uRL = sourceUrl)
        player.replaceCurrentItemWithPlayerItem(fresh)
        if (prevSec > 0.05) {
            val zero = CMTimeMake(0, 1)
            player.seekToTime(CMTimeMakeWithSeconds(prevSec, 600), toleranceBefore = zero, toleranceAfter = zero)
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
        if (shouldPlay) player.play() else player.pause()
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
    // Off-main check for local .mp4 cache; if uncached during an active AutoMix fade, download via Here.off
    // rather than spinning up a competing remote HLS AVPlayer while audio is crossfading.
    val resolvedSource by produceState<String?>(null, url, mixing != null) {
        if (value != null) return@produceState
        val local = Here.off { MotionFileCache.cachedPath(url) }
        if (local != null) {
            value = local
        } else if (mixing != null) {
            val downloaded = withContext(Dispatchers.IO) { MotionFileCache.videoPath(url) }
            if (downloaded != null) value = downloaded
        } else {
            value = url
            MotionFileCache.prefetch(url)
        }
    }
    val playSource = resolvedSource ?: return
    val isLocalFile = !playSource.startsWith("http")
    key(url, isLocalFile) {
        var wakeGen by remember(url, isLocalFile) { mutableIntStateOf(0) }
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
            while (!holder.layer.readyForDisplay && waited < 600) {
                delay(30)
                waited += 30
            }
            // If iOS dropped the HLS/MP4 decoder on lock screen and readyForDisplay didn't recover, rebuild the item once
            if (!holder.layer.readyForDisplay && wakeGen > 0) {
                holder.forceReloadItem()
                var reloadWait = 0
                while (!holder.layer.readyForDisplay && reloadWait < 1_500) {
                    delay(30)
                    reloadWait += 30
                }
            }
            if (holder.layer.readyForDisplay) {
                var frameWait = 0
                while (frameWait < 400) {
                    val (vw, vh) = holder.player.currentItem?.presentationSize?.useContents { width to height } ?: (0.0 to 0.0)
                    val pts = CMTimeGetSeconds(holder.player.currentTime())
                    if (vw > 0.0 && vh > 0.0 && (!isPlaying || pts > 0.03)) break
                    delay(25)
                    frameWait += 25
                }
                holder.view.surfaceReady = true
                holder.view.setNeedsLayout()
                holder.view.layoutIfNeeded()
                holder.view.applyVisibility()
                readyCallback(true)
            } else {
                holder.view.surfaceReady = false
                holder.view.applyVisibility()
                readyCallback(false)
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
                if (holder.layer.readyForDisplay && !view.surfaceReady) {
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
