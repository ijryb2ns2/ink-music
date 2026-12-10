@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.ink.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.presentationSize
import platform.AVFoundation.preventsDisplaySleepDuringVideoPlayback
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.CoreGraphics.CGRectGetHeight
import platform.CoreGraphics.CGRectGetWidth
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIView

private class LoopView(val player: AVPlayer, val playerLayer: AVPlayerLayer) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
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
 * Loops both HLS `.m3u8` (Apple Music motion artwork) and `.mp4` (Spotify Canvas) reliably using a plain AVPlayer
 * with an end-of-item observer (AVPlayerLooper does not support HLS `.m3u8` streams on iOS).
 */
private class LoopHolder(val player: AVPlayer, val layer: AVPlayerLayer, val view: LoopView, val endObserver: Any) {
    fun release() {
        NSNotificationCenter.defaultCenter.removeObserver(endObserver)
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        layer.removeFromSuperlayer()
    }
}

@Composable
actual fun VideoLoop(url: String, playing: Boolean, alpha: Float, modifier: Modifier, onReady: () -> Unit) {
    val readyCallback by rememberUpdatedState(onReady)
    val isPlaying by rememberUpdatedState(playing)
    key(url) {
        val holder = remember(url) {
            val localPath = MotionFileCache.cachedPath(url)
            val u = if (localPath != null) NSURL.fileURLWithPath(localPath) else NSURL.URLWithString(url)
            u ?: return@remember null
            val player = AVPlayer(uRL = u)
            player.muted = true
            player.actionAtItemEnd = AVPlayerActionAtItemEndNone
            player.preventsDisplaySleepDuringVideoPlayback = false
            val endObserver = NSNotificationCenter.defaultCenter.addObserverForName(
                AVPlayerItemDidPlayToEndTimeNotification,
                player.currentItem,
                NSOperationQueue.mainQueue,
            ) { _ ->
                player.seekToTime(CMTimeMakeWithSeconds(0.0, 600))
                player.play()
            }
            val layer = AVPlayerLayer.playerLayerWithPlayer(player)
            layer.videoGravity = AVLayerVideoGravityResizeAspectFill
            LoopHolder(player, layer, LoopView(player, layer), endObserver)
        } ?: return@key

        var fired by remember(url) { mutableStateOf(false) }
        LaunchedEffect(url) {
            while (!holder.layer.readyForDisplay) delay(30)
            var waited = 0
            while (waited < 400) {
                val (vw, vh) = holder.player.currentItem?.presentationSize?.useContents { width to height } ?: (0.0 to 0.0)
                val pts = CMTimeGetSeconds(holder.player.currentTime())
                if (vw > 0.0 && vh > 0.0 && (!isPlaying || pts > 0.03)) break
                delay(25)
                waited += 25
            }
            holder.view.setNeedsLayout()
            holder.view.layoutIfNeeded()
            if (!fired) { fired = true; readyCallback() }
        }

        UIKitView(
            factory = {
                holder.view.alpha = alpha.toDouble()
                holder.view.hidden = alpha <= 0.005f
                if (playing) holder.player.play()
                holder.view
            },
            modifier = modifier,
            update = { view ->
                view.alpha = alpha.toDouble()
                view.hidden = alpha <= 0.005f
                if (playing) holder.player.play() else holder.player.pause()
            },
            onRelease = {
                holder.release()
            },
        )
    }
}
