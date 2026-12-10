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
import platform.AVFoundation.AVPlayerActionAtItemEndNone
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerLooper
import platform.AVFoundation.AVQueuePlayer
import platform.AVFoundation.actionAtItemEnd
import platform.AVFoundation.muted
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.preventsDisplaySleepDuringVideoPlayback
import platform.AVFoundation.readyForDisplay
import platform.AVFoundation.removeAllItems
import platform.CoreGraphics.CGRectMake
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

private class LoopHolder(val player: AVQueuePlayer, val looper: AVPlayerLooper, val layer: AVPlayerLayer, val view: LoopView) {
    fun release() {
        looper.disableLooping()
        player.pause()
        player.removeAllItems()
        layer.removeFromSuperlayer()
    }
}

@Composable
actual fun VideoLoop(url: String, playing: Boolean, alpha: Float, modifier: Modifier, onReady: () -> Unit) {
    val readyCallback by rememberUpdatedState(onReady)
    key(url) {
        val holder = remember(url) {
            val u = NSURL.URLWithString(url) ?: return@remember null
            val item = AVPlayerItem(uRL = u)
            val player = AVQueuePlayer()
            player.muted = true
            player.actionAtItemEnd = AVPlayerActionAtItemEndNone
            player.preventsDisplaySleepDuringVideoPlayback = false
            val looper = AVPlayerLooper.playerLooperWithPlayer(player, item)
            val layer = AVPlayerLayer.playerLayerWithPlayer(player)
            layer.videoGravity = AVLayerVideoGravityResizeAspectFill
            LoopHolder(player, looper, layer, LoopView(layer))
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
