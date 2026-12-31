@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.ink.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.useContents
import kotlinx.coroutines.delay
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.setActive
import platform.AVFoundation.AVLayerVideoGravityResizeAspect
import platform.AVFoundation.AVLayerVideoGravityResizeAspectFill
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerActionAtItemEndPause
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerItemStatusReadyToPlay
import platform.AVFoundation.AVPlayerLayer
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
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
import platform.CoreGraphics.CGAffineTransformMakeRotation
import platform.CoreGraphics.CGPointMake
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
import platform.UIKit.UIColor
import platform.UIKit.UIView
import kotlin.math.PI

private class MvStageView(
    val player: AVPlayer,
    val playerLayer: AVPlayerLayer,
    var onAttach: (() -> Unit)? = null,
) : UIView(frame = CGRectMake(0.0, 0.0, 0.0, 0.0)) {
    var rotate90: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                setNeedsLayout()
            }
        }

    var fillScreen: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                playerLayer.videoGravity = if (value) AVLayerVideoGravityResizeAspectFill else AVLayerVideoGravityResizeAspect
            }
        }

    init {
        backgroundColor = UIColor.blackColor
        opaque = true
        userInteractionEnabled = false
        clipsToBounds = true
        playerLayer.videoGravity = AVLayerVideoGravityResizeAspect
        playerLayer.backgroundColor = UIColor.blackColor.CGColor
        layer.addSublayer(playerLayer)
    }

    override fun didMoveToWindow() {
        super.didMoveToWindow()
        if (window != null) onAttach?.invoke()
    }

    override fun layoutSubviews() {
        super.layoutSubviews()
        val bw = CGRectGetWidth(bounds)
        val bh = CGRectGetHeight(bounds)
        if (bw <= 0.0 || bh <= 0.0) return
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if (rotate90) {
            playerLayer.setAffineTransform(CGAffineTransformMakeRotation(PI / 2.0))
            playerLayer.bounds = CGRectMake(0.0, 0.0, bh, bw)
            playerLayer.position = CGPointMake(bw / 2.0, bh / 2.0)
        } else {
            playerLayer.setAffineTransform(CGAffineTransformMakeRotation(0.0))
            playerLayer.bounds = CGRectMake(0.0, 0.0, bw, bh)
            playerLayer.position = CGPointMake(bw / 2.0, bh / 2.0)
        }
        CATransaction.commit()
    }
}

private class MvHolder(
    val player: AVPlayer,
    val layer: AVPlayerLayer,
    val view: MvStageView,
) {
    var ended: Boolean = false
    var failed: Boolean = false
    private val observers = mutableListOf<Any>()

    init {
        val nc = NSNotificationCenter.defaultCenter
        val q = NSOperationQueue.mainQueue
        observers += nc.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, null, q) { note ->
            if (note?.`object` === player.currentItem) {
                ended = true
            }
        }
        observers += nc.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, null, q) { note ->
            if (note?.`object` === player.currentItem) {
                failed = true
            }
        }
        observers += nc.addObserverForName(UIApplicationDidBecomeActiveNotification, null, q) { _ ->
            if (!layer.readyForDisplay) rebindSurface()
        }
        view.onAttach = {
            if (!layer.readyForDisplay) rebindSurface()
        }
    }

    fun rebindSurface() {
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        layer.player = null
        layer.player = player
        CATransaction.commit()
    }

    fun snapshot(): MvPlaybackState {
        val item = player.currentItem
        val itemFailed = failed || item?.status == AVPlayerItemStatusFailed
        val itemReady = item?.status == AVPlayerItemStatusReadyToPlay || layer.readyForDisplay
        val (vw, vh) = item?.presentationSize?.useContents { width.toInt() to height.toInt() } ?: (0 to 0)
        val posSec = CMTimeGetSeconds(player.currentTime()).let { if (it.isNaN() || it < 0.0) 0.0 else it }
        val durSec = item?.duration?.let { d -> CMTimeGetSeconds(d).let { if (it.isNaN() || it <= 0.0) 0.0 else it } } ?: 0.0
        val posMs = (posSec * 1000.0).toLong().coerceAtLeast(0L)
        val durMs = (durSec * 1000.0).toLong().coerceAtLeast(0L)
        val isPlaying = player.timeControlStatus == AVPlayerTimeControlStatusPlaying || player.rate > 0f
        val isBuffering = !itemFailed && !ended && (
            player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate ||
                (!itemReady && !isPlaying)
            )
        return MvPlaybackState(
            ready = itemReady && (vw > 0 || durMs > 0L),
            playing = isPlaying && !ended,
            buffering = isBuffering,
            positionMs = posMs,
            durationMs = durMs,
            videoWidth = vw,
            videoHeight = vh,
            ended = ended,
            failed = itemFailed,
        )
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
actual fun MusicVideoSurface(
    url: String,
    controller: MvController,
    fillScreen: Boolean,
    rotate90: Boolean,
    modifier: Modifier,
    onState: (MvPlaybackState) -> Unit,
) {
    val stateCallback by rememberUpdatedState(onState)

    key(url) {
        val holder = remember(url) {
            val u = NSURL.URLWithString(url) ?: return@remember null
            runCatching {
                val s = AVAudioSession.sharedInstance()
                s.setCategory(AVAudioSessionCategoryPlayback, error = null)
                s.setActive(true, error = null)
            }
            val player = AVPlayer(uRL = u)
            player.muted = false
            player.allowsExternalPlayback = true
            player.automaticallyWaitsToMinimizeStalling = true
            player.actionAtItemEnd = AVPlayerActionAtItemEndPause
            player.preventsDisplaySleepDuringVideoPlayback = true
            val layer = AVPlayerLayer.playerLayerWithPlayer(player)
            val view = MvStageView(player, layer)
            MvHolder(player, layer, view).also {
                player.play()
            }
        } ?: run {
            LaunchedEffect(url) { stateCallback(MvPlaybackState(buffering = false, failed = true)) }
            return@key
        }

        LaunchedEffect(url, controller) {
            controller.onPlay = {
                holder.ended = false
                holder.player.play()
                stateCallback(holder.snapshot())
            }
            controller.onPause = {
                holder.player.pause()
                stateCallback(holder.snapshot())
            }
            controller.onSeek = { targetMs ->
                holder.ended = false
                val tol = CMTimeMake(1, 60)
                val target = CMTimeMakeWithSeconds(targetMs / 1000.0, 600)
                holder.player.seekToTime(target, toleranceBefore = tol, toleranceAfter = tol) { _ ->
                    stateCallback(holder.snapshot())
                }
            }
            var last: MvPlaybackState? = null
            while (true) {
                val snap = holder.snapshot()
                if (snap != last) {
                    last = snap
                    stateCallback(snap)
                }
                delay(180)
            }
        }

        UIKitView(
            factory = {
                holder.view.fillScreen = fillScreen
                holder.view.rotate90 = rotate90
                holder.view
            },
            modifier = modifier,
            update = { view ->
                view.fillScreen = fillScreen
                view.rotate90 = rotate90
            },
            onRelease = {
                controller.onPlay = null
                controller.onPause = null
                controller.onSeek = null
                holder.release()
            },
        )
    }
}
