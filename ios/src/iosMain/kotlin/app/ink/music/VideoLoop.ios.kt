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
import kotlinx.coroutines.delay
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.currentItem
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.preventsDisplaySleepDuringVideoPlayback
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.CoreGraphics.CGRectMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.QuartzCore.CATransaction
import platform.UIKit.UIColor
import platform.UIKit.UIView

private class LoopView(val playerLayer: AVPlayerLayer) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    init {
        backgroundColor = UIColor.clearColor
        userInteractionEnabled = false
        clipsToBounds = true
        layer.addSublayer(playerLayer)
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        playerLayer.frame = bounds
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
    key(url) {
        val holder = remember(url) {
            val u = NSURL.URLWithString(url) ?: return@remember null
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
            LoopHolder(player, layer, LoopView(layer), endObserver)
        } ?: return@key

        var fired by remember(url) { mutableStateOf(false) }
        LaunchedEffect(url) {
            while (!holder.layer.readyForDisplay) delay(50)
            if (!fired) { fired = true; readyCallback() }
        }

        UIKitView(
            factory = {
                holder.view.alpha = alpha.toDouble()
                if (playing) holder.player.play()
                holder.view
            },
            modifier = modifier,
            update = { view ->
                view.alpha = alpha.toDouble()
                if (playing) holder.player.play() else holder.player.pause()
            },
            onRelease = {
                holder.release()
            },
        )
    }
}
