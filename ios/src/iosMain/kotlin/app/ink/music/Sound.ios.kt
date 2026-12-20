@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package app.ink.music

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionCategoryPlayback
import platform.AVFAudio.AVAudioSessionInterruptionNotification
import platform.AVFAudio.AVAudioSessionMediaServicesWereResetNotification
import platform.AVFAudio.setActive
import platform.AVFoundation.AVAudioTimePitchAlgorithmSpectral
import platform.AVFoundation.AVAudioTimePitchAlgorithmTimeDomain
import platform.AVFoundation.AVAudioTimePitchAlgorithmVarispeed
import platform.AVFoundation.AVPlayer
import platform.AVFoundation.AVPlayerItem
import platform.AVFoundation.AVPlayerItemDidPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemFailedToPlayToEndTimeNotification
import platform.AVFoundation.AVPlayerItemPlaybackStalledNotification
import platform.AVFoundation.AVPlayerItemStatusFailed
import platform.AVFoundation.AVPlayerTimeControlStatusPlaying
import platform.AVFoundation.AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate
import platform.AVFoundation.addPeriodicTimeObserverForInterval
import platform.AVFoundation.audioTimePitchAlgorithm
import platform.AVFoundation.automaticallyWaitsToMinimizeStalling
import platform.AVFoundation.currentItem
import platform.AVFoundation.currentTime
import platform.AVFoundation.duration
import platform.AVFoundation.error
import platform.AVFoundation.pause
import platform.AVFoundation.play
import platform.AVFoundation.rate
import platform.AVFoundation.replaceCurrentItemWithPlayerItem
import platform.AVFoundation.seekToTime
import platform.AVFoundation.status
import platform.AVFoundation.timeControlStatus
import platform.AVFoundation.volume
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSURL
import platform.MediaPlayer.MPChangePlaybackPositionCommandEvent
import platform.MediaPlayer.MPMediaItemArtwork
import platform.MediaPlayer.MPMediaItemPropertyAlbumTitle
import platform.MediaPlayer.MPMediaItemPropertyArtist
import platform.MediaPlayer.MPMediaItemPropertyArtwork
import platform.MediaPlayer.MPMediaItemPropertyPlaybackDuration
import platform.MediaPlayer.MPMediaItemPropertyTitle
import platform.MediaPlayer.MPNowPlayingInfoCenter
import platform.MediaPlayer.MPNowPlayingInfoPropertyElapsedPlaybackTime
import platform.MediaPlayer.MPNowPlayingInfoPropertyPlaybackRate
import platform.MediaPlayer.MPRemoteCommandCenter
import platform.MediaPlayer.MPRemoteCommandHandlerStatusSuccess
import platform.UIKit.UIApplication
import platform.UIKit.UIBackgroundTaskIdentifier
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UIKit.UIImage
import kotlin.math.pow

/**
 * The player: two AVPlayers alternating across crossfade and automix transitions (equal-power curves, vocal
 * protection from timed lyrics), the queue kept here, the lock screen and Control Center kept to the active song.
 */
actual object Sound {
    private val _now = MutableStateFlow<Now?>(null)
    actual val now: StateFlow<Now?> = _now
    private val players = arrayOf(AVPlayer(), AVPlayer())
    private var active = 0
    private val player get() = players[active]
    private val outgoing get() = players[1 - active]
    private val _songs = MutableStateFlow<List<Song>>(emptyList())
    actual val songs: StateFlow<List<Song>> = _songs
    private val _speed = MutableStateFlow(1f)
    actual val speed: StateFlow<Float> = _speed
    private val _queueMood = MutableStateFlow<Tube.UpMood?>(null)
    actual val queueMood: StateFlow<Tube.UpMood?> = _queueMood
    private val _moodLoading = MutableStateFlow(false)
    actual val moodLoading: StateFlow<Boolean> = _moodLoading
    private val _moodStatus = MutableStateFlow<MoodStatus?>(null)
    actual val moodStatus: StateFlow<MoodStatus?> = _moodStatus
    private var moodStatusSeq = 0L
    private var queueEpoch = 0L
    private var lastSequencedKey: String? = null
    private var moodJob: Job? = null
    private var aheadJob: Job? = null
    private var loadJob: Job? = null
    private var analysisJob: Job? = null
    private var queue: List<Song>
        get() = _songs.value
        set(v) { _songs.value = v }
    private var index = 0
    private var started = false
    private var muted = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val endObservers = arrayOfNulls<Any>(2)
    private val failObservers = arrayOfNulls<Any>(2)
    private val stallObservers = arrayOfNulls<Any>(2)
    private var userPaused = false
    private var userSelectedTrack = false
    private val retryCounts = HashMap<String, Int>()
    private val fallbackOrigin = HashMap<String, Song>()
    private var pendingResumeMs: Long = 0L
    private var watchJob: Job? = null
    private var fadeJob: Job? = null
    private var rideJob: Job? = null
    private var softJob: Job? = null
    private var artImg: UIImage? = null
    private var artFor: String? = null
    private var animToken: String? = null
    private var animSongKey: String? = null
    private var animLoadingKey: String? = null
    private var lastNowPlayingPushAt = 0L
    private var lastNowPlayingMoving: Boolean? = null
    private var lastNowPlayingSongKey: String? = null
    private var lastNowEmitAt = 0L
    private var lastNowStateKey = ""
    private var lastCheckMixAt = 0L
    private var cachedNextLocalId: String? = null
    private var cachedNextLocalUrl: NSURL? = null
    private var resumed = 0L
    actual val resumedAt: Long get() = resumed
    // the listen being counted: which, when it began, how long it's been heard so far
    private var heardOf: Song? = null
    private var heardAt = 0L
    private var heardMs = 0L
    private var tickAt = 0L
    private var placeAt = 0L
    // automix planning state for the active song
    private var planSongId: String? = null
    private var planNextId: String? = null
    private var planMode: String = ""
    private var planRecords: Boolean = false
    private var planLengthSec: Int = 0
    private var planStyle: String = ""
    private var planRepeat: Int = -1
    private var planDuration: Long = -1L
    private var currentPlan: Automix.MixPoint? = null
    private val cachedLyrics = HashMap<String, List<Line>?>()
    private val cachedVocals = HashMap<String, List<LongRange>?>()
    private val autoQueuedGuard = Guard()
    private val autoQueuedIds = HashSet<String>()
    private val fetchingLyrics = HashSet<String>()

    private fun isAutoQueued(id: String): Boolean = autoQueuedGuard.run { id in autoQueuedIds }
    private fun markAutoQueued(ids: Iterable<String>) = autoQueuedGuard.run { autoQueuedIds.addAll(ids) }
    private fun markAutoQueued(id: String) = autoQueuedGuard.run { autoQueuedIds += id }
    private fun unmarkAutoQueued(id: String) = autoQueuedGuard.run { autoQueuedIds -= id }
    private fun retainAutoQueued(ids: Set<String>) = autoQueuedGuard.run { autoQueuedIds.retainAll(ids) }
    private fun clearAutoQueued() = autoQueuedGuard.run { autoQueuedIds.clear() }
    private val notMusic = HashMap<String, List<LongRange>>()
    private val fetchingSkips = HashSet<String>()
    private var skipLoggedFor: String? = null
    private var preloadedId: String? = null
    private var preloadedUrl: NSURL? = null
    private var preloadedStartMs: Long = 0L
    private var preloadedSettingsKey: String? = null
    private var preloadingId: String? = null
    private var lastPrepareCheckAt: Long = 0L

    actual fun queue(): List<Song> = queue
    private var shuffled = false
    private var repeating = Now.REPEAT_OFF
    private var ordered: List<Song>? = null

    actual fun shuffle() {
        val cur = queue.getOrNull(index)
        if (!shuffled) {
            ordered = queue
            queue = queue.take(index + 1) + queue.drop(index + 1).shuffled()
        } else {
            val back = ordered ?: queue
            queue = back
            index = cur?.let { c -> back.indexOfFirst { it.id == c.id } }?.takeIf { it >= 0 } ?: index
            ordered = null
        }
        shuffled = !shuffled
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun playNext(s: Song) {
        if (queue.isEmpty()) { play(listOf(s), 0); return }
        unmarkAutoQueued(s.id)
        queue = queue.take(index + 1) + s + queue.drop(index + 1)
        ordered = ordered?.let { it + s }
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun add(s: Song) {
        if (queue.isEmpty()) { play(listOf(s), 0); return }
        unmarkAutoQueued(s.id)
        queue = queue + s; ordered = ordered?.let { it + s }
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun addAll(songs: List<Song>, next: Boolean) {
        val clean = songs.filter { !Blocked.isBlocked(it) }
        if (clean.isEmpty()) return
        if (queue.isEmpty()) { play(clean, 0); return }
        clean.forEach { unmarkAutoQueued(it.id) }
        queue = if (next) {
            queue.take(index + 1) + clean + queue.drop(index + 1)
        } else {
            queue + clean
        }
        ordered = ordered?.let {
            if (next) it.take(index + 1) + clean + it.drop(index + 1) else it + clean
        }
        val nextSong = queue.getOrNull(nextIndex())
        if (fadeJob == null && preloadedId != null && preloadedId != nextSong?.id) clearPreloaded()
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val q = queue.toMutableList(); val s = q.removeAt(from); q.add(to, s)
        queue = q
        index = when {
            index == from -> to
            from < index && to >= index -> index - 1
            from > index && to <= index -> index + 1
            else -> index
        }
        val nextSong = queue.getOrNull(nextIndex())
        if (fadeJob == null && preloadedId != null && preloadedId != nextSong?.id) clearPreloaded()
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun moveToNext(i: Int) {
        if (i !in queue.indices || index !in queue.indices || i == index) return
        val to = if (i < index) index else (index + 1).coerceAtMost(queue.lastIndex)
        if (i != to) move(i, to)
    }

    actual fun moveAllToNext(indices: Set<Int>) {
        if (queue.isEmpty() || index !in queue.indices) return
        val cur = queue[index]
        val picked = indices.filter { it in queue.indices && it != index }.sorted().map { queue[it] }
        if (picked.isEmpty()) return
        val before = queue.indices.filter { it < index && it !in indices }.map { queue[it] }
        val after = queue.indices.filter { it > index && it !in indices }.map { queue[it] }
        queue = before + listOf(cur) + picked + after
        index = before.size
        ordered = null
        shuffled = false
        val nextSong = queue.getOrNull(nextIndex())
        if (fadeJob == null && preloadedId != null && preloadedId != nextSong?.id) clearPreloaded()
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun clearUpcoming() {
        if (index !in queue.indices || index >= queue.lastIndex) return
        removeAll(((index + 1) until queue.size).toSet())
    }

    actual fun reorderUpcomingByMix() {
        val cur = queue.getOrNull(index) ?: return
        val upcoming = queue.drop(index + 1)
        if (upcoming.size < 2) return
        val reordered = Automix.orderUpcoming(cur, upcoming)
        queue = queue.take(index + 1) + reordered
        ordered = null
        shuffled = false
        val nextSong = queue.getOrNull(nextIndex())
        if (fadeJob == null && preloadedId != null && preloadedId != nextSong?.id) clearPreloaded()
        invalidatePlan()
        ahead()
        tell()
    }

    actual fun remove(i: Int) {
        removeAll(setOf(i))
    }

    actual fun removeAll(indices: Set<Int>) {
        val drop = indices.filter { it in queue.indices }.toSet()
        if (drop.isEmpty()) return
        val curIdx = index
        val playingRemoved = curIdx in drop
        val droppedIds = drop.map { queue[it].id }
        val dropCounts = HashMap<String, Int>()
        for (id in droppedIds) dropCounts[id] = (dropCounts[id] ?: 0) + 1
        val newQueue = queue.filterIndexed { i, _ -> i !in drop }
        if (newQueue.isEmpty()) {
            ordered = null
            stop()
            return
        }
        ordered = ordered?.let { ord ->
            val rem = HashMap(dropCounts)
            ord.filter { s ->
                val c = rem[s.id] ?: 0
                if (c > 0) {
                    rem[s.id] = c - 1
                    false
                } else {
                    true
                }
            }
        }
        val keepIds = newQueue.mapTo(HashSet()) { it.id }
        retainAutoQueued(keepIds)
        val newIndex = if (!playingRemoved) {
            (curIdx - drop.count { it < curIdx }).coerceIn(0, newQueue.lastIndex)
        } else {
            val nextSurvivor = (curIdx until queue.size).firstOrNull { it !in drop }
            if (nextSurvivor != null) (nextSurvivor - drop.count { it < nextSurvivor }).coerceIn(0, newQueue.lastIndex)
            else newQueue.lastIndex
        }
        queue = newQueue
        index = newIndex
        if (playingRemoved) {
            load()
        } else {
            val nextSong = queue.getOrNull(nextIndex())
            if (fadeJob == null && preloadedId != null && preloadedId != nextSong?.id) {
                clearPreloaded()
            }
            invalidatePlan()
            ahead()
            topUp()
            tell()
        }
    }

    private val _radio = MutableStateFlow(Store.get("radio") != "off")
    actual val radio: StateFlow<Boolean> = _radio
    actual fun radio(on: Boolean) { _radio.value = on; Store.set("radio", if (on) "on" else "off"); if (on) topUp() }
    private var toppingUp = false

    /**
     * Near the queue's end with radio on: more like it, YouTube's radio from the last song (found on YouTube if it's
     * your server's), the ones already queued left out. Not for stations or episodes.
     */
    private var sessionConfigured = false

    private fun ensureAudioSession(force: Boolean = false) {
        if (sessionConfigured && !force) return
        val session = AVAudioSession.sharedInstance()
        session.setCategory(AVAudioSessionCategoryPlayback, null)
        session.setActive(true, null)
        sessionConfigured = true
    }

    private fun applyPitchAlgorithm(
        item: AVPlayerItem,
        rate: Float = _speed.value,
        useVarispeed: Boolean = false,
    ) {
        item.audioTimePitchAlgorithm = when {
            kotlin.math.abs(rate - 1f) > 0.005f || useVarispeed -> AVAudioTimePitchAlgorithmVarispeed
            else -> AVAudioTimePitchAlgorithmSpectral
        }
    }

    private fun playAtSpeed(p: AVPlayer = player, mult: Float = 1f, prepared: Boolean = false) {
        ensureAudioSession()
        val r = (_speed.value * mult).coerceIn(0.5f, 2.0f)
        if (prepared) {
            val driver = AudioFilterBridge.driver
            if (driver != null) {
                driver.startPrepared(p, r)
                return
            }
        }
        if (kotlin.math.abs(r - 1f) > 0.005f) {
            p.rate = r
        } else {
            p.play()
        }
    }

    actual fun setSpeed(rate: Float) {
        val clamped = rate.coerceIn(0.60f, 1.50f)
        val r = if (kotlin.math.abs(clamped - 1f) < 0.015f) 1f else (kotlin.math.round(clamped * 100f) / 100f)
        if (kotlin.math.abs(r - _speed.value) < 0.001f) return
        _speed.value = r
        player.currentItem?.let { applyPitchAlgorithm(it, r) }
        outgoing.currentItem?.let { applyPitchAlgorithm(it, r) }
        if (player.rate > 0f) player.rate = r
        if (fadeJob != null && outgoing.rate > 0f) {
            val outMult = currentPlan?.takeIf { it.matched }?.speed?.toFloat() ?: 1f
            outgoing.rate = (r * outMult).coerceIn(0.5f, 2.0f)
        }
        tell()
    }

    actual fun setQueueMood(mood: Tube.UpMood) {
        val seed = queue.getOrNull(index) ?: return
        if (seed.kind == "station" || seed.kind == "episode") return
        val epoch = ++queueEpoch
        moodJob?.cancel()
        aheadJob?.cancel(); aheadJob = null
        _queueMood.value = mood
        _moodLoading.value = true
        _moodStatus.value = MoodStatus(mood, MoodStatus.State.LOADING, 0, ++moodStatusSeq)
        moodJob = scope.launch {
            delay(200)
            val fresh = Here.off { runCatching { Tube.moodQueue(seed, mood, max = 35) }.getOrDefault(emptyList()) }
            if (queueEpoch != epoch || _queueMood.value != mood || queue.getOrNull(index)?.id != seed.id) {
                _moodLoading.value = false
                return@launch
            }
            _moodLoading.value = false
            val kept = queue.take(index + 1)
            val keptIds = kept.mapTo(HashSet()) { it.id }
            val upcoming = fresh.filter { it.id !in keptIds }
            if (upcoming.isNotEmpty()) {
                retainAutoQueued(keptIds)
                markAutoQueued(upcoming.map { it.id })
                queue = kept + upcoming
                ordered = null
                shuffled = false
                // Release any stale preloaded item on the spare deck ONLY if not mid-crossfade
                if (fadeJob == null && preloadedId != null && preloadedId != queue.getOrNull(nextIndex())?.id) {
                    clearPreloaded()
                }
                invalidatePlan()
                ahead(immediate = true)
                checkMix()
                tell()
                _moodStatus.value = MoodStatus(mood, MoodStatus.State.READY, upcoming.size, ++moodStatusSeq)
            } else {
                _moodStatus.value = MoodStatus(mood, MoodStatus.State.EMPTY, 0, ++moodStatusSeq)
            }
        }
    }

    actual fun setAvoidCoversAndAi(on: Boolean) {
        if (SoundPrefs.avoidCoversAndAi.value == on) return
        SoundPrefs.setAvoidCoversAndAi(on)
        if (!on || queue.isEmpty()) return
        queueEpoch++
        val kept = queue.take(index + 1)
        val upcoming = queue.drop(index + 1)
        val filtered = upcoming.filter { !Tube.isCoverOrAiSong(it) }
        val pruned = filtered.size != upcoming.size
        if (pruned) {
            aheadJob?.cancel(); aheadJob = null
            queue = kept + filtered
            ordered = ordered?.let { o ->
                val keptIds = kept.mapTo(HashSet()) { it.id }
                o.filter { it.id in keptIds || !Tube.isCoverOrAiSong(it) }
            }
            if (fadeJob == null && preloadedId != null && preloadedId != queue.getOrNull(nextIndex())?.id) {
                clearPreloaded()
            }
            invalidatePlan()
            ahead(immediate = true)
            checkMix()
            tell()
        }
        val activeMood = _queueMood.value
        if (activeMood != null && (pruned || filtered.size < 8)) {
            setQueueMood(activeMood)
        } else if (_radio.value && queue.size - index <= 5) {
            topUp()
        }
    }

    actual fun toggleAvoidCoversAndAi() {
        setAvoidCoversAndAi(!SoundPrefs.avoidCoversAndAi.value)
    }

    private fun topUp() {
        if (!_radio.value || toppingUp || queue.isEmpty() || queue.size - index > 5 || PlaceFilter.justYours.value) return
        val seed = queue.last().takeIf { it.kind != "station" && it.kind != "episode" } ?: return
        val activeMood = _queueMood.value
        val epoch = queueEpoch
        toppingUp = true
        scope.launch {
            val more = Here.off {
                runCatching {
                    Tube.moodQueue(seed, activeMood ?: Tube.UpMood.ALL, max = 30)
                }.getOrDefault(emptyList())
            }
            toppingUp = false
            if (!_radio.value || queue.isEmpty() || queueEpoch != epoch) return@launch
            val avoidCoverAi = SoundPrefs.avoidCoversAndAi.value
            val have = queue.mapTo(HashSet()) { it.id }
            val haveKeys = queue.mapTo(HashSet()) {
                Search.fold(it.title) + "|" + Search.fold(it.artist.substringBefore(","))
            }
            val fresh = more.filter {
                it.id !in have &&
                    (Search.fold(it.title) + "|" + Search.fold(it.artist.substringBefore(","))) !in haveKeys &&
                    !Blocked.isBlocked(it) &&
                    (!avoidCoverAi || !Tube.isCoverOrAiSong(it)) &&
                    Tube.matchesScript(seed, it)
            }
            if (fresh.isNotEmpty()) {
                markAutoQueued(fresh.map { it.id })
                queue = queue + fresh; ordered = ordered?.let { it + fresh }; invalidatePlan(); tell(); ahead()
            }
        }
    }

    actual fun jump(i: Int) { if (i in queue.indices && i != index) { userSelectedTrack = true; pendingResumeMs = 0L; index = i; load() } }

    actual fun repeat() { repeating = (repeating + 1) % 3; invalidatePlan(); tell() }

    actual fun stop() {
        queueEpoch++
        watchJob?.cancel(); watchJob = null
        loadJob?.cancel(); loadJob = null
        analysisJob?.cancel(); analysisJob = null
        softJob?.cancel(); softJob = null
        moodJob?.cancel(); moodJob = null
        aheadJob?.cancel(); aheadJob = null
        userSelectedTrack = false
        pendingResumeMs = 0L
        retryCounts.clear()
        fallbackOrigin.clear()
        clearAutoQueued()
        _queueMood.value = null
        _moodLoading.value = false
        _moodStatus.value = null
        cancelFade()
        player.pause()
        done()
        player.replaceCurrentItemWithPlayerItem(null)
        queue = emptyList(); index = 0; ordered = null
        invalidatePlan()
        Automix.setStage(Automix.Stage.OFF)
        _now.value = null
        animToken = null
        animSongKey = null
        animLoadingKey = null
        lastNowPlayingPushAt = 0L
        lastNowPlayingMoving = null
        lastNowPlayingSongKey = null
        LockArtworkBridge.driver?.clearNowPlaying()
            ?: run { MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = null }
    }
    actual fun pause() { softPause() }
    actual fun quiet() { muted = true; softJob?.cancel(); softJob = null; players.forEach { it.volume = 0f } }
    actual suspend fun sleepFadeOut() {
        if (player.rate > 0f) {
            for (i in 1..50) {
                if (!muted) {
                    val g = (50 - i) / 50f
                    player.volume = g
                    if (fadeJob != null) outgoing.volume = g
                }
                delay(200)
            }
            cancelFade()
            player.pause()
        }
        delay(300)
        players.forEach { it.volume = if (muted) 0f else 1f }
        tell()
    }

    private fun softPause() {
        userPaused = true
        softJob?.cancel(); softJob = null
        LiveFx.setBrakeFilter(null)
        if (muted || fadeJob != null || player.rate <= 0f) {
            player.pause()
            if (fadeJob != null) outgoing.pause()
            tell()
            return
        }
        if (PlayPrefs.turntableBrake.value) {
            val baseRate = _speed.value.coerceIn(0.6f, 1.5f)
            softJob = scope.launch {
                try {
                    for (step in 1..7) {
                        val t = step / 7f
                        player.rate = (baseRate * (1f - t * 0.48f)).coerceAtLeast(0.50f)
                        LiveFx.setBrakeFilter(-0.72f * t * t)
                        if (!muted) player.volume = (1f - t * 0.86f).coerceIn(0.10f, 1f)
                        delay(40)
                    }
                    player.pause()
                    player.volume = if (muted) 0f else 1f
                } finally {
                    LiveFx.setBrakeFilter(null)
                    softJob = null
                    tell()
                }
            }
            return
        }
        if (!SoundPrefs.softPause.value) {
            player.pause()
            tell()
            return
        }
        softJob = scope.launch {
            for (i in 7 downTo 0) {
                if (!muted) player.volume = i / 8f
                delay(20)
            }
            player.pause()
            player.volume = if (muted) 0f else 1f
            softJob = null
            tell()
        }
    }

    private fun softPlay() {
        userPaused = false
        softJob?.cancel(); softJob = null
        LiveFx.setBrakeFilter(null)
        resumed = nowMs()
        if (muted || fadeJob != null) {
            playAtSpeed(player)
            if (fadeJob != null) {
                val outMult = currentPlan?.takeIf { it.matched }?.speed?.toFloat() ?: 1f
                playAtSpeed(outgoing, outMult)
            }
            tell()
            queue.getOrNull(index)?.let { if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) watchBuffering(it, player.currentItem) }
            return
        }
        if (PlayPrefs.turntableBrake.value) {
            val targetRate = _speed.value.coerceIn(0.6f, 1.5f)
            player.volume = 0.25f
            ensureAudioSession()
            player.play()
            player.rate = (targetRate * 0.62f).coerceAtLeast(0.55f)
            LiveFx.setBrakeFilter(-0.42f)
            tell()
            queue.getOrNull(index)?.let { if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) watchBuffering(it, player.currentItem) }
            softJob = scope.launch {
                try {
                    for (step in 1..5) {
                        val t = step / 5f
                        if (player.rate > 0f) {
                            player.rate = (targetRate * (0.62f + 0.38f * t)).coerceIn(0.55f, 2.0f)
                        }
                        LiveFx.setBrakeFilter(if (t < 1f) -0.42f * (1f - t) else null)
                        if (!muted) player.volume = (0.25f + 0.75f * t).coerceIn(0f, 1f)
                        delay(38)
                    }
                    player.volume = if (muted) 0f else 1f
                    if (player.rate > 0f) player.rate = targetRate
                } finally {
                    LiveFx.setBrakeFilter(null)
                    softJob = null
                }
            }
            return
        }
        if (!SoundPrefs.softPause.value) {
            playAtSpeed(player)
            tell()
            queue.getOrNull(index)?.let { if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) watchBuffering(it, player.currentItem) }
            return
        }
        player.volume = 0f
        playAtSpeed(player)
        tell()
        queue.getOrNull(index)?.let { if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) watchBuffering(it, player.currentItem) }
        softJob = scope.launch {
            for (i in 1..8) {
                if (!muted && player.rate > 0f) player.volume = i / 8f
                delay(20)
            }
            player.volume = if (muted) 0f else 1f
            softJob = null
        }
    }

    private fun start() {
        if (started) return
        started = true
        ensureAudioSession()
        val nc = NSNotificationCenter.defaultCenter
        nc.addObserverForName(AVAudioSessionInterruptionNotification, null, NSOperationQueue.mainQueue) { note ->
            val type = (note?.userInfo?.get("AVAudioSessionInterruptionTypeKey") as? NSNumber)?.intValue
            if (type == 1) {
                sessionConfigured = false
                if (fadeJob != null) cancelFade()
                player.pause()
                tell()
            } else if (type == 0) {
                val opts = (note?.userInfo?.get("AVAudioSessionInterruptionOptionKey") as? NSNumber)?.intValue ?: 0
                ensureAudioSession(force = true)
                if ((opts and 1) != 0 && !userPaused && queue.isNotEmpty()) {
                    playAtSpeed(player)
                    tell()
                }
            }
        }
        nc.addObserverForName(AVAudioSessionMediaServicesWereResetNotification, null, NSOperationQueue.mainQueue) { _ ->
            println("ink-sound: audio media services reset, recovering")
            sessionConfigured = false
            ensureAudioSession(force = true)
            if (queue.isNotEmpty() && !userPaused) {
                load()
            }
        }
        // let AVPlayer buffer enough audio before starting so weak networks do not advance silently and reset to 0:00
        Automix.registerEndsLookup { AudioAnalysis.endsOf(it) }
        LiveFx.registerSpeedApplier { spd -> setSpeed(spd) }
        LiveFx.registerBeatMsProvider {
            val s = queue.getOrNull(index) ?: return@registerBeatMsProvider null
            AudioAnalysis.endsOf(s.id)?.tail?.period
        }
        Automix.registerReplanHook {
            scope.launch {
                invalidatePlan()
                ahead()
                checkMix()
            }
        }
        players.forEachIndexed { slot, p ->
            p.automaticallyWaitsToMinimizeStalling = true
            p.addPeriodicTimeObserverForInterval(CMTimeMakeWithSeconds(0.1, 600), null) { _ ->
                if (slot == active) {
                    if (PlayPrefs.liveFx.value && fadeJob == null && p.rate > 0f) {
                        val a = LiveFx.abStartMs.value
                        val b = LiveFx.abEndMs.value
                        if (a != null && b != null && b > a + 400L && position() >= b) {
                            p.seekToTime(CMTimeMakeWithSeconds(a / 1000.0, 600))
                        }
                    }
                    count()
                    tell(pushNowPlaying = false)
                    if (fadeJob == null) {
                        val tNow = nowMs()
                        val plan = currentPlan
                        val nearCut = plan != null && position() >= plan.cutMs - 20_000L
                        if (nearCut || tNow - lastCheckMixAt >= 450L) {
                            lastCheckMixAt = tNow
                            checkMix()
                        }
                    }
                }
            }
        }
        val c = MPRemoteCommandCenter.sharedCommandCenter()
        c.playCommand.addTargetWithHandler { _ -> softPlay(); MPRemoteCommandHandlerStatusSuccess }
        c.pauseCommand.addTargetWithHandler { _ -> pause(); MPRemoteCommandHandlerStatusSuccess }
        c.togglePlayPauseCommand.addTargetWithHandler { _ -> toggle(); MPRemoteCommandHandlerStatusSuccess }
        c.nextTrackCommand.addTargetWithHandler { _ -> next(); MPRemoteCommandHandlerStatusSuccess }
        c.previousTrackCommand.addTargetWithHandler { _ -> previous(); MPRemoteCommandHandlerStatusSuccess }
        c.changePlaybackPositionCommand.addTargetWithHandler { e ->
            (e as? MPChangePlaybackPositionCommandEvent)?.let { seek((it.positionTime * 1000).toLong()) }
            MPRemoteCommandHandlerStatusSuccess
        }
        scope.launch {
            var prev = Moving.lockScreen.value
            Moving.lockScreen.collect { on ->
                if (on != prev) {
                    prev = on
                    val cur = queue.getOrNull(index)
                    if (cur != null) {
                        if (!on) {
                            animToken = null
                            animSongKey = null
                            animLoadingKey = null
                            tell(pushNowPlaying = true)
                        } else {
                            cover(cur)
                        }
                    }
                }
            }
        }
    }

    actual fun play(songs: List<Song>, index: Int) {
        if (songs.isEmpty()) return
        start()
        queueEpoch++
        moodJob?.cancel(); moodJob = null
        aheadJob?.cancel(); aheadJob = null
        clearAutoQueued()
        _queueMood.value = null
        _moodLoading.value = false
        _moodStatus.value = null
        retryCounts.clear()
        fallbackOrigin.clear()
        pendingResumeMs = 0L
        cancelFade()
        userSelectedTrack = true
        queue = songs; this.index = index.coerceIn(0, songs.size - 1)
        shuffled = false; ordered = null
        load()
    }

    actual fun audioLevel(): Float = AudioFilterBridge.driver?.currentAudioLevel() ?: 0f

    actual fun playMixRadio(seed: Song, pool: List<Song>) {
        if (seed.kind == "station" || seed.kind == "episode") return
        start()
        if (Automix.mode.value == Automix.OFF) Automix.setMode(Automix.AUTOMIX)
        val combined = (pool + Loved.all(Tube.library.value?.liked.orEmpty()) + Offline.songs.value)
            .filter { it.kind != "station" && it.kind != "episode" && !Blocked.isBlocked(it) }
            .distinctBy { it.id }
        val built = Automix.buildMixRadioQueue(seed, combined, limit = 25)
        val sig = Automix.signatureOf(seed.id)
        val sigText = listOfNotNull(
            sig?.bpm?.takeIf { it > 0 }?.let { "$it bpm" },
            sig?.camelot?.lowercase(),
        ).joinToString(" · ")
        val cur = _now.value
        if (cur != null && cur.song.id == seed.id && queue.isNotEmpty() && index in queue.indices) {
            val head = queue.take((index + 1).coerceAtMost(queue.size))
            val tail = built.drop(1).filter { t -> head.none { it.id == t.id } }
            clearAutoQueued()
            markAutoQueued(tail.map { it.id })
            queueEpoch++
            lastSequencedKey = null
            queue = head + tail
            shuffled = false; ordered = null
            if (preloadedId != null) clearPreloaded()
            invalidatePlan()
            tell()
            ahead(immediate = true)
            checkMix()
            Automix.record("mix radio (${tail.size} tracks)${if (sigText.isNotEmpty()) " · $sigText" else ""}")
        } else {
            play(built, 0)
            markAutoQueued(built.drop(1).map { it.id })
            Automix.record("mix radio: ${seed.title.lowercase()}${if (sigText.isNotEmpty()) " · $sigText" else ""}")
        }
        if (built.size < 8 && seed.kind == "youtube" && !PlaceFilter.justYours.value) {
            radio(true)
            val epoch = queueEpoch
            Here.work.launch {
                val avoidCoverAi = SoundPrefs.avoidCoversAndAi.value
                val more = runCatching { Tube.moodQueue(seed, _queueMood.value ?: Tube.UpMood.ALL, max = 30) }.getOrDefault(emptyList())
                    .filter { !Blocked.isBlocked(it) && (!avoidCoverAi || !Tube.isCoverOrAiSong(it)) }
                if (more.isEmpty()) return@launch
                scope.launch {
                    if (queueEpoch != epoch) return@launch
                    val curIds = queue.mapTo(HashSet()) { it.id }
                    val add = more.filter { it.id !in curIds }
                    if (add.isNotEmpty()) {
                        markAutoQueued(add.map { it.id })
                        queue = queue + add
                        ordered = null
                        invalidatePlan()
                        tell()
                        ahead(immediate = true)
                    }
                }
            }
        }
    }

    private fun clearPreloaded() {
        outgoing.pause()
        outgoing.rate = 1f
        outgoing.replaceCurrentItemWithPlayerItem(null)
        preloadedId = null
        preloadedUrl = null
        preloadedStartMs = 0L
        preloadedSettingsKey = null
        preloadingId = null
    }

    private fun cancelFade() {
        fadeJob?.cancel()
        fadeJob = null
        rideJob?.cancel()
        rideJob = null
        clearPreloaded()
        outgoing.volume = if (muted) 0f else 1f
        player.volume = if (muted) 0f else 1f
        if (player.rate > 0f) playAtSpeed(player)
        AudioFilterBridge.driver?.setCutoffs(0, 10f, 20000f)
        AudioFilterBridge.driver?.setCutoffs(1, 10f, 20000f)
        AudioFilterBridge.driver?.setMixEffects(0, 0f, 1f, 0f, 375f, 0f, 0f, false)
        AudioFilterBridge.driver?.setMixEffects(1, 0f, 1f, 0f, 375f, 0f, 0f, false)
        AudioFilterBridge.driver?.setRemixFx(0, 0f, 0.72f, 0f, 375f)
        AudioFilterBridge.driver?.setRemixFx(1, 0f, 0.72f, 0f, 375f)
        Automix.clearFade()
    }

    private fun invalidatePlan() {
        planSongId = null
        planNextId = null
        currentPlan = null
        lastPrepareCheckAt = 0L
        lastCheckMixAt = 0L
        cachedNextLocalId = null
        cachedNextLocalUrl = null
        Automix.setPoint(null)
    }

    private fun nextIndex(): Int = when {
        index + 1 < queue.size -> index + 1
        repeating == Now.REPEAT_ALL && queue.isNotEmpty() -> 0
        else -> -1
    }

    private fun load() {
        watchJob?.cancel(); watchJob = null
        loadJob?.cancel(); loadJob = null
        analysisJob?.cancel(); analysisJob = null
        LiveFx.setBrakeFilter(null)
        LiveFx.clearAbLoop()
        cancelFade()
        invalidatePlan()
        val s = queue.getOrNull(index) ?: return
        done()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
        heardOf = s; heardAt = nowMs(); heardMs = 0; tickAt = 0
        resumed = nowMs()
        if (s.kind == "youtube") {
            val allowLive = isAutoQueued(s.id)
            val cachedBase = Tube.cachedAlbum(s, allowLiveToStudio = allowLive)
            val offlinePath = Offline.filePath(cachedBase)
            if (offlinePath != null && !(allowLive && Tube.isLiveVersion(cachedBase))) {
                val ready = Offline.songMeta(cachedBase.id)?.let { meta ->
                    cachedBase.copy(
                        album = cachedBase.album.ifBlank { meta.album },
                        albumId = cachedBase.albumId.ifBlank { meta.albumId },
                        cover = cachedBase.cover ?: meta.cover,
                        duration = cachedBase.duration.takeIf { it > 0L } ?: meta.duration,
                    )
                } ?: cachedBase
                if (ready != s) {
                    if (allowLive) markAutoQueued(ready.id)
                    val q = queue.toMutableList()
                    if (index in q.indices) q[index] = ready
                    queue = q
                    heardOf = ready
                }
                _now.value = Now(ready, false, 0, ready.duration, index, queue.size, shuffled, repeating, moving = false)
                start(ready, NSURL.fileURLWithPath(offlinePath))
                return
            }
            // Stream immediately (only running fast YT audio-swap if MV/clean/live markers are present), then polish cover/album in background
            val at = index
            val base = cachedBase
            if (base != s) {
                if (allowLive) markAutoQueued(base.id)
                val q = queue.toMutableList()
                if (at in q.indices) q[at] = base
                queue = q
                heardOf = base
            }
            _now.value = Now(base, false, 0, base.duration, index, queue.size, shuffled, repeating, moving = false)
            val needsSwap = Tube.needsFastAudioSwap(base, allowLiveToStudio = allowLive)
            val cachedUrl = if (!needsSwap) Tube.cachedStream(base.id) else null
            if (cachedUrl != null) {
                val readySong = if (base.duration <= 0L) {
                    Tube.streamDuration(base.id)?.takeIf { it > 0L }?.let { d ->
                        val withDur = base.copy(duration = d)
                        val q = queue.toMutableList()
                        if (at in q.indices) q[at] = withDur
                        queue = q
                        heardOf = withDur
                        withDur
                    } ?: base
                } else base
                NSURL.URLWithString(cachedUrl)?.let { nsUrl ->
                    start(readySong, nsUrl)
                    return
                }
            }
            loadJob = scope.launch {
                var resolved = if (needsSwap) {
                    Here.off { Tube.preferAlbumAudio(base, allowLiveToStudio = allowLive) }
                } else base
                if (index != at || queue.getOrNull(index)?.id != base.id) return@launch
                if (resolved != base) {
                    if (allowLive) markAutoQueued(resolved.id)
                    fallbackOrigin[resolved.id] = base
                    val q = queue.toMutableList()
                    if (at in q.indices) q[at] = resolved
                    queue = q
                    heardOf = resolved
                }
                val resolvedOffline = Offline.filePath(resolved)
                if (resolvedOffline != null) {
                    start(resolved, NSURL.fileURLWithPath(resolvedOffline))
                    return@launch
                }
                var link = Here.off { Tube.stream(resolved.id) }
                if (index != at || queue.getOrNull(index)?.id != resolved.id) return@launch
                if (link == null && resolved.id != base.id) {
                    val fallbackLink = Here.off { Tube.stream(base.id) }
                    if (index != at || queue.getOrNull(index)?.id != resolved.id) return@launch
                    if (fallbackLink != null) {
                        resolved = base
                        link = fallbackLink
                        val q = queue.toMutableList()
                        if (at in q.indices) q[at] = base
                        queue = q
                        heardOf = base
                    }
                }
                if (link == null) {
                    println("ink-youtube ${resolved.id}: no stream (userSelected=$userSelectedTrack)")
                    if (userSelectedTrack) {
                        Automix.record("unavailable ${resolved.title.lowercase()}")
                        tell()
                    } else {
                        val nextIdx = nextIndex()
                        if (nextIdx >= 0 && nextIdx != index) {
                            Automix.record("skipped ${resolved.title.lowercase()}")
                            index = nextIdx
                            load()
                        } else {
                            Automix.record("unavailable ${resolved.title.lowercase()}")
                            tell()
                        }
                    }
                    return@launch
                }
                val readySong = if (resolved.duration <= 0L) {
                    Tube.streamDuration(resolved.id)?.takeIf { it > 0L }?.let { d ->
                        val withDur = resolved.copy(duration = d)
                        val q = queue.toMutableList()
                        if (at in q.indices) q[at] = withDur
                        queue = q
                        heardOf = withDur
                        withDur
                    } ?: resolved
                } else resolved
                val nsUrl = NSURL.URLWithString(link)
                if (nsUrl == null) {
                    recoverFailedItem(readySong, null)
                    return@launch
                }
                start(readySong, nsUrl)
                if (SoundPrefs.preferAlbumVersion.value || allowLive) {
                    Here.work.launch {
                        val polished = Tube.preferAlbum(readySong, allowLiveToStudio = allowLive)
                        if (polished != readySong) {
                            scope.launch {
                                val q = queue.toMutableList()
                                if (index == at && q.getOrNull(at)?.id == readySong.id) {
                                    val updated = polished.copy(
                                        id = readySong.id,
                                        duration = readySong.duration.takeIf { it > 0 } ?: polished.duration,
                                    )
                                    q[at] = updated
                                    queue = q
                                    if (heardOf?.id == readySong.id) heardOf = updated
                                    cover(updated)
                                    tell()
                                }
                            }
                        }
                    }
                }
            }
            return
        }
        val offlineUrl = Offline.filePath(s)?.let { NSURL.fileURLWithPath(it) }
        val url = offlineUrl ?: Server.stream(s)?.let { NSURL.URLWithString(it) }
        if (url == null) {
            println("ink-sound ${s.id}: no stream URL")
            Automix.record("unavailable ${s.title.lowercase()}")
            tell()
            if (!userSelectedTrack) {
                val nextIdx = nextIndex()
                if (nextIdx >= 0 && nextIdx != index) {
                    index = nextIdx
                    load()
                }
            }
            return
        }
        start(s, url)
    }

    private fun recoverFailedItem(s: Song, item: AVPlayerItem?) {
        if (queue.getOrNull(index)?.id != s.id) return
        if (item != null && player.currentItem !== item) return
        if (fadeJob != null) cancelFade()
        AudioAnalysis.dropCached(s.id)
        if (s.kind == "youtube" && Offline.filePath(s) == null) {
            val attempts = retryCounts[s.id] ?: 0
            if (attempts < 2) {
                retryCounts[s.id] = attempts + 1
                val curPos = position()
                if (curPos > 2_000L) pendingResumeMs = curPos
                Tube.invalidateStream(s.id, rejected = true)
                Automix.record("retrying ${s.title.lowercase()}")
                load()
                return
            }
            val orig = fallbackOrigin.remove(s.id)
            if (orig != null && orig.id != s.id) {
                Tube.invalidateStream(s.id, rejected = true)
                retryCounts.remove(orig.id)
                pendingResumeMs = 0L
                val q = queue.toMutableList()
                if (index in q.indices) q[index] = orig
                queue = q
                Automix.record("trying original ${orig.title.lowercase()}")
                load()
                return
            }
        }
        pendingResumeMs = 0L
        if (userSelectedTrack) {
            Automix.record("couldn't play ${s.title.lowercase()}")
            player.pause()
            player.volume = if (muted) 0f else 1f
            tell()
            return
        }
        val nextIdx = nextIndex()
        Automix.record("skipped ${s.title.lowercase()}")
        if (nextIdx >= 0 && nextIdx != index) {
            index = nextIdx
            load()
        } else {
            player.pause()
            player.volume = if (muted) 0f else 1f
            tell()
        }
    }

    private fun attachEndObserver(slot: Int, item: AVPlayerItem, s: Song, itemUrl: NSURL? = null) {
        endObservers[slot]?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        failObservers[slot]?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        stallObservers[slot]?.let { NSNotificationCenter.defaultCenter.removeObserver(it) }
        endObservers[slot] = NSNotificationCenter.defaultCenter.addObserverForName(AVPlayerItemDidPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
            if (slot != active) {
                players[slot].pause()
                players[slot].replaceCurrentItemWithPlayerItem(null)
                return@addObserverForName
            }
            if (s.kind == "episode") Podcasts.setPlace(s.id, -1)
            userSelectedTrack = false
            when {
                repeating == Now.REPEAT_ONE -> { done(); heardOf = s; heardAt = nowMs(); heardMs = 0; seek(0); playAtSpeed(player) }
                index + 1 < queue.size -> { index++; load() }
                repeating == Now.REPEAT_ALL && queue.isNotEmpty() -> { index = 0; load() }
                else -> { player.pause(); done(); tell() }
            }
        }
        failObservers[slot] = NSNotificationCenter.defaultCenter.addObserverForName(AVPlayerItemFailedToPlayToEndTimeNotification, item, NSOperationQueue.mainQueue) { _ ->
            val err = item.error?.localizedDescription ?: "stream failed"
            println("ink-sound ${s.id}: failed ($err)")
            if (slot != active) {
                if (players[slot].currentItem === item) {
                    players[slot].pause()
                    players[slot].replaceCurrentItemWithPlayerItem(null)
                }
                if (preloadedId == s.id) {
                    preloadedId = null
                    preloadedUrl = null
                    preloadedStartMs = 0L
                }
                AudioAnalysis.dropCached(s.id)
                if (s.kind == "youtube") Tube.invalidateStream(s.id, rejected = true)
                return@addObserverForName
            }
            if (s.kind == "station") {
                val cur = itemUrl?.absoluteString ?: s.url.orEmpty()
                if (cur.startsWith("http://")) {
                    val httpsUrl = NSURL.URLWithString("https://" + cur.removePrefix("http://"))
                    if (httpsUrl != null) { start(s, httpsUrl); return@addObserverForName }
                }
                tell()
                return@addObserverForName
            }
            recoverFailedItem(s, item)
        }
        stallObservers[slot] = NSNotificationCenter.defaultCenter.addObserverForName(AVPlayerItemPlaybackStalledNotification, item, NSOperationQueue.mainQueue) { _ ->
            if (slot == active && !userPaused && player.currentItem === item && fadeJob == null) {
                playAtSpeed(player)
                watchBuffering(s, item)
            }
        }
    }

    private fun start(s: Song, url: NSURL) {
        userPaused = false
        ensureAudioSession()
        softJob?.cancel(); softJob = null
        watchJob?.cancel(); watchJob = null
        rideJob?.cancel(); rideJob = null
        player.automaticallyWaitsToMinimizeStalling = true
        val isOfflineUrl = url.scheme == "file"
        val playUrl = if (isOfflineUrl) url else if (s.kind != "station" && s.kind != "episode") {
            Offline.filePath(s)?.let { NSURL.fileURLWithPath(it) }
                ?: AudioAnalysis.cachedPath(s.id)?.let { NSURL.fileURLWithPath(it) }
                ?: url
        } else url
        val item = AVPlayerItem(uRL = playUrl).apply {
            applyPitchAlgorithm(this)
        }
        if (Automix.mode.value != Automix.OFF && s.kind != "station" && s.kind != "episode") {
            AudioFilterBridge.driver?.attach(item, active)
        }
        AudioFilterBridge.driver?.setCutoffs(active, 10f, 20000f)
        AudioFilterBridge.driver?.setMixEffects(active, 0f, 1f, 0f, 375f, 0f, 0f, false)
        AudioFilterBridge.driver?.setRemixFx(active, 0f, 0.72f, 0f, 375f)
        attachEndObserver(active, item, s, url)
        player.volume = if (muted) 0f else 1f
        player.replaceCurrentItemWithPlayerItem(item)
        // an episode carries on where it was left; a stalled stream resumes where it dropped
        if (s.kind == "episode") {
            Podcasts.place(s.id).takeIf { it > 0 }?.let { player.seekToTime(CMTimeMakeWithSeconds(it / 1000.0, 600)) }
        } else if (pendingResumeMs > 0L) {
            val resumeAt = pendingResumeMs
            pendingResumeMs = 0L
            val tol = CMTimeMakeWithSeconds(0.25, 600)
            player.seekToTime(CMTimeMakeWithSeconds(resumeAt / 1000.0, 600), toleranceBefore = tol, toleranceAfter = tol)
        }
        playAtSpeed(player)
        tell()
        watchBuffering(s, item)
        if (!ListeningPrefs.privateOn.value && s.kind != "station" && s.kind != "episode") {
            Here.work.launch { runCatching { ListenBrainz.playingNow(Here.dir, said(s)) } }
        }
        val streamStr = playUrl.absoluteString
        if (Automix.mode.value != Automix.OFF && s.kind != "station" && s.kind != "episode" && streamStr != null) {
            val needBeats = Automix.mode.value == Automix.AUTOMIX
            if (AudioAnalysis.needsPrepare(s.id, needBeats)) {
                val alreadyCached = playUrl.scheme == "file" || AudioAnalysis.cachedPath(s.id) != null
                analysisJob = scope.launch {
                    // Let AVPlayer claim full initial bandwidth & start playing before downloading/analyzing the full file
                    if (!alreadyCached) {
                        var waited = 0
                        while (waited < 8_000 && queue.getOrNull(index)?.id == s.id &&
                            player.timeControlStatus != AVPlayerTimeControlStatusPlaying
                        ) {
                            delay(200)
                            waited += 200
                        }
                        if (queue.getOrNull(index)?.id != s.id) return@launch
                        delay(400)
                    }
                    if (queue.getOrNull(index)?.id != s.id) return@launch
                    Here.work.launch {
                        if (queue.getOrNull(index)?.id != s.id) return@launch
                        val ep = queueEpoch
                        AudioAnalysis.prepare(s, streamStr, needBeats) {
                            scope.launch {
                                invalidatePlan()
                                checkMix()
                                if (Automix.mode.value == Automix.AUTOMIX && queueEpoch == ep &&
                                    queue.getOrNull(index)?.id == s.id && lastSequencedKey != "${s.id}|$ep"
                                ) {
                                    Here.work.launch { maybeSequenceUpcoming(s, ep) }
                                }
                            }
                        }
                    }
                }
            }
        }
        fetchSkipTalking(s)
        cover(s)
        ahead()
        topUp()
        checkMix()
    }

    private fun watchBuffering(s: Song, item: AVPlayerItem?) {
        watchJob?.cancel()
        if (item == null) { watchJob = null; return }
        watchJob = scope.launch {
            var anchorPos = position()
            var stalledTicks = 0
            repeat(240) {
                delay(150)
                if (queue.getOrNull(index)?.id != s.id || player.currentItem !== item) return@launch
                if (item.status == AVPlayerItemStatusFailed) {
                    if (s.kind == "station") {
                        println("ink-radio ${s.id}: item failed (${item.error?.localizedDescription})")
                        tell()
                    } else {
                        recoverFailedItem(s, item)
                    }
                    return@launch
                }
                tell()
                if (player.timeControlStatus == AVPlayerTimeControlStatusPlaying || player.rate <= 0f) return@launch
                val curPos = position()
                if (kotlin.math.abs(curPos - anchorPos) > 600L) {
                    anchorPos = curPos
                    stalledTicks = 0
                } else if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) {
                    stalledTicks += 1
                    if (s.kind != "station" && fadeJob == null && stalledTicks >= 67) {
                        println("ink-sound ${s.id}: buffered >10s at ${curPos}ms without progress, recovering")
                        recoverFailedItem(s, item)
                        return@launch
                    }
                }
            }
        }
    }

    private fun fetchSkipTalking(s: Song) {
        if (s.kind != "youtube" || !ListeningPrefs.skipTalking.value || PlaceFilter.justYours.value) return
        if (s.id in notMusic || s.id in fetchingSkips) return
        fetchingSkips += s.id
        scope.launch {
            val segs = Here.off { SponsorBlock.notMusic(s.id) }
            fetchingSkips -= s.id
            notMusic[s.id] = segs
        }
    }

    private fun ensureVocals(s: Song) {
        if (s.kind == "station" || s.kind == "episode") return
        if (s.id in cachedVocals || s.id in fetchingLyrics) return
        fetchingLyrics += s.id
        scope.launch {
            val found = Here.off { runCatching { Lyrics.of(s) }.getOrNull() }
            fetchingLyrics -= s.id
            cachedLyrics[s.id] = found
            cachedVocals[s.id] = found?.let { lines ->
                Vocals.spans(lines.map { Vocals.Sung(it.at, it.words, it.parts.lastOrNull()?.first) })
            }
            invalidatePlan()
            checkMix()
        }
    }

    /** Ensure automix plan is up to date, skip SponsorBlock talking segments, and trigger AutoMix v3 transitions. */
    private fun checkMix() {
        val s = queue.getOrNull(index) ?: return
        val len = length(s)
        val pos = position()
        if (ListeningPrefs.skipTalking.value && s.kind == "youtube" && player.rate > 0f && len > 0L) {
            val seg = notMusic[s.id]?.firstOrNull { pos in it && it.last + 200L < len }
            if (seg != null) { seek(seg.last + 150L); return }
        }
        val nextIdx = nextIndex()
        val nextSong = queue.getOrNull(nextIdx)
        val mode = Automix.mode.value
        val recs = Automix.records.value
        val lenSec = Automix.lengthSec.value
        val style = Automix.style.value
        val now = nowMs()
        val planInputsDirty = planSongId != s.id || planNextId != nextSong?.id || planMode != mode ||
            planRecords != recs || planLengthSec != lenSec || planStyle != style ||
            planRepeat != repeating || (len > 0 && planDuration != len)
        if (planInputsDirty || now - lastPrepareCheckAt >= 1_500L) {
            lastPrepareCheckAt = now
            if (nextSong != null) {
                val localPath = Offline.filePath(nextSong) ?: AudioAnalysis.cachedPath(nextSong.id)
                cachedNextLocalId = nextSong.id
                cachedNextLocalUrl = localPath?.let { NSURL.fileURLWithPath(it) }
            } else {
                cachedNextLocalId = null
                cachedNextLocalUrl = null
            }
            if (mode == Automix.AUTOMIX) {
                ensureVocals(s)
                if (nextSong != null) ensureVocals(nextSong)
            }
            if (mode != Automix.OFF && s.kind != "station" && s.kind != "episode") {
                val needBeats = mode == Automix.AUTOMIX
                val tooLateForCurAnalysis = len > 0L && pos >= len - 20_000L
                if (!tooLateForCurAnalysis &&
                    (player.timeControlStatus == AVPlayerTimeControlStatusPlaying || AudioAnalysis.cachedPath(s.id) != null || Offline.filePath(s) != null) &&
                    AudioAnalysis.needsPrepare(s.id, needBeats)
                ) {
                    val curLink = Offline.filePath(s)?.let { "file://$it" }
                        ?: AudioAnalysis.cachedPath(s.id)?.let { "file://$it" }
                        ?: if (s.kind == "youtube") Tube.cachedStream(s.id) else Server.stream(s)
                    if (curLink != null) {
                        Here.work.launch {
                            AudioAnalysis.prepare(s, curLink, needBeats) { scope.launch { invalidatePlan(); checkMix() } }
                        }
                    }
                }
                if (nextSong != null && nextSong.kind != "station" && nextSong.kind != "episode" &&
                    AudioAnalysis.needsPrepare(nextSong.id, needBeats) &&
                    (player.timeControlStatus == AVPlayerTimeControlStatusPlaying || AudioAnalysis.cachedPath(nextSong.id) != null || Offline.filePath(nextSong) != null)
                ) {
                    val nextLink = Offline.filePath(nextSong)?.let { "file://$it" }
                        ?: AudioAnalysis.cachedPath(nextSong.id)?.let { "file://$it" }
                        ?: if (nextSong.kind == "youtube") Tube.cachedStream(nextSong.id) else Server.stream(nextSong)
                    if (nextLink != null) {
                        Here.work.launch {
                            AudioAnalysis.prepare(nextSong, nextLink, needBeats) { scope.launch { invalidatePlan(); checkMix() } }
                        }
                    }
                }
            }
        }
        if (planInputsDirty) {
            planSongId = s.id
            planNextId = nextSong?.id
            planMode = mode
            planRecords = recs
            planLengthSec = lenSec
            planStyle = style
            planRepeat = repeating
            planDuration = len
            val sameAlbumQueue = s.albumId.isNotBlank() && queue.all { it.albumId == s.albumId }
            currentPlan = Automix.plan(
                cur = s,
                next = nextSong,
                duration = len,
                shuffled = shuffled,
                repeating = repeating,
                queueAllSameAlbum = sameAlbumQueue,
                es = AudioAnalysis.endsOf(s.id),
                en = nextSong?.let { AudioAnalysis.endsOf(it.id) },
                vo = cachedVocals[s.id],
                vn = nextSong?.let { cachedVocals[it.id] },
            )
        }
        val plan = currentPlan
        if (plan == null) {
            if (fadeJob == null) Automix.setStage(Automix.Stage.OFF)
            return
        }
        if (fadeJob != null || player.rate <= 0f || nextIdx < 0 || nextSong == null) return
        if (preloadedId != null && preloadedId != nextSong.id) {
            clearPreloaded()
        }
        val lateAbortMs = if (preloadedId == nextSong.id) 5_000L else 1_500L
        if (pos > plan.cutMs + lateAbortMs || (preloadedId == nextSong.id && pos >= len - 800L)) {
            Automix.setPoint(null)
            Automix.setStage(Automix.Stage.OFF)
            return
        }
        if (Automix.point.value != plan) {
            Automix.setPoint(plan)
        }
        Automix.setStage(
            when {
                preloadedId == nextSong.id -> Automix.Stage.ARMED
                plan.note.startsWith("pending-pcm") && mode == Automix.AUTOMIX -> Automix.Stage.ANALYZING
                else -> Automix.Stage.PLANNED
            },
        )
        // Early-warm next YouTube stream + AudioAnalysis 35 s ahead so intro/beat/key analysis finishes before cutMs
        if (pos >= (plan.cutMs - 35_000L).coerceAtLeast(0L) && nextSong.kind == "youtube" &&
            Offline.filePath(nextSong) == null && Tube.cachedStream(nextSong.id) == null &&
            preloadingId != nextSong.id && preloadedId != nextSong.id
        ) {
            preloadingId = nextSong.id
            Here.work.launch {
                runCatching { Tube.stream(nextSong.id) }
                scope.launch {
                    if (preloadingId == nextSong.id) preloadingId = null
                    checkMix()
                }
            }
        }
        // Pre-load next track on spare player 18 s ahead (preferring local offline or mix-cache file),
        // and keep it upgraded/re-seeked if AudioAnalysis finishes well before cutMs arrives.
        val wantPreloadWindow = pos >= plan.cutMs - 18_000L
        if (wantPreloadWindow) {
            val cachedFile = if (cachedNextLocalId == nextSong.id) cachedNextLocalUrl else null
            val nextSlot = 1 - active
            val incoming = players[nextSlot]
            val shouldUpgradeToLocal = preloadedId == nextSong.id && cachedFile != null &&
                preloadedUrl?.scheme != "file" && pos < plan.cutMs - 6_000L
            if (preloadedId != nextSong.id || shouldUpgradeToLocal) {
                val link = if (cachedFile != null) null else if (nextSong.kind == "youtube") Tube.cachedStream(nextSong.id) else Server.stream(nextSong)
                if (cachedFile == null && link == null && nextSong.kind == "youtube" && preloadingId != nextSong.id) {
                    preloadingId = nextSong.id
                    Here.work.launch {
                        runCatching { Tube.stream(nextSong.id) }
                        scope.launch {
                            if (preloadingId == nextSong.id) preloadingId = null
                            checkMix()
                        }
                    }
                } else {
                    val u = cachedFile ?: link?.let { NSURL.URLWithString(it) }
                    if (u != null) {
                        preloadOnSpare(nextSong, plan, u)
                    }
                }
            } else if (preloadedId == nextSong.id && pos < plan.cutMs - 1_500L) {
                // Keep filter/pitch and seek position aligned if AudioAnalysis updated plan.startMs mid-preload
                applyPreloadMixSettings(plan, nextSlot)
                val updatedSeekMs = preloadSeekTargetMs(nextSong, plan, nextSlot)
                if (kotlin.math.abs(preloadedStartMs - updatedSeekMs) > 350L) {
                    val driver = AudioFilterBridge.driver
                    val inStartMult = if (plan.matched && plan.speed != 1.0) (1.0 / plan.speed).toFloat() else 1f
                    val item = incoming.currentItem
                    if (driver != null && item != null) {
                        driver.prepareSpare(incoming, item, nextSlot, updatedSeekMs / 1000.0, (_speed.value * inStartMult).coerceIn(0.5f, 2.0f))
                    } else {
                        val tol = CMTimeMakeWithSeconds(0.05, 600)
                        incoming.seekToTime(CMTimeMakeWithSeconds(updatedSeekMs / 1000.0, 600), toleranceBefore = tol, toleranceAfter = tol)
                    }
                    preloadedStartMs = updatedSeekMs
                }
            }
        }
        if (pos < plan.cutMs - 90L || pos >= len - 150L) return
        if (preloadedId == nextSong.id && players[1 - active].currentItem?.status == AVPlayerItemStatusFailed) {
            println("ink-sound preloaded ${nextSong.id} failed, invalidating")
            AudioAnalysis.dropCached(nextSong.id)
            if (nextSong.kind == "youtube") Tube.invalidateStream(nextSong.id)
            clearPreloaded()
        }
        if (preloadedId == nextSong.id && preloadedUrl != null) {
            val nextSlot = 1 - active
            val pItem = players[nextSlot].currentItem
            val isRemote = preloadedUrl?.scheme != "file"
            val driver = AudioFilterBridge.driver
            val itemReady = pItem != null && (
                driver?.isItemReady(pItem, requireBuffered = isRemote)
                    ?: (pItem.status == platform.AVFoundation.AVPlayerItemStatusReadyToPlay)
                )
            val tapReady = driver?.isTapReady(nextSlot) ?: true
            val spareReady = driver?.isSpareReady(nextSlot) ?: true
            val readyToRoll = itemReady && tapReady && (spareReady || pos >= plan.cutMs + 600L || pos >= len - 1_800L)
            if (!readyToRoll && pos < len - 1_500L) {
                // Keep outgoing playing smoothly for another tick while incoming finishes tap attach / seek / preroll
                return
            }
            crossfadeTo(s, nextIdx, nextSong, preloadedUrl!!, plan, alreadyLoaded = true)
            return
        }
        val cached = (if (cachedNextLocalId == nextSong.id) cachedNextLocalUrl else null)
            ?: (Offline.filePath(nextSong) ?: AudioAnalysis.cachedPath(nextSong.id))?.let { NSURL.fileURLWithPath(it) }
        val link = if (cached != null) null else if (nextSong.kind == "youtube") Tube.cachedStream(nextSong.id) else Server.stream(nextSong)
        val nextUrl = cached ?: link?.let { NSURL.URLWithString(it) }
        if (nextUrl == null) {
            if (skipLoggedFor != s.id) {
                skipLoggedFor = s.id
                Automix.record("waiting on stream for ${nextSong.title.lowercase()}")
            }
            ahead()
            return
        }
        if (pos < len - 1_500L) {
            // Preload & attach tap cleanly first rather than cold-starting on the transition frame
            preloadOnSpare(nextSong, plan, nextUrl)
            return
        }
        crossfadeTo(s, nextIdx, nextSong, nextUrl, plan, alreadyLoaded = false)
    }

    private fun preloadSeekTargetMs(nextSong: Song, plan: Automix.MixPoint, nextSlot: Int): Long {
        val preloadPitchOn = plan.pitchShift != 0
        val preloadLatMs = if (preloadPitchOn) (AudioFilterBridge.driver?.pitchLatencyMs(nextSlot)?.toLong() ?: 85L) else 0L
        val nextDur = nextSong.duration.takeIf { it > 0L }
            ?: (if (nextSong.kind == "youtube") Tube.streamDuration(nextSong.id) else null)
            ?: 0L
        val raw = plan.startMs + preloadLatMs
        return if (nextDur > 8_000L) raw.coerceIn(0L, nextDur - 8_000L) else raw.coerceAtLeast(0L)
    }

    private fun applyPreloadMixSettings(plan: Automix.MixPoint, nextSlot: Int) {
        val key = "${plan.style}|${plan.matched}|${plan.pitchShift}|$nextSlot"
        if (preloadedSettingsKey == key) return
        preloadedSettingsKey = key
        when (plan.style) {
            Automix.STYLE_BLEND -> AudioFilterBridge.driver?.setCutoffs(nextSlot, 220f, if (plan.matched) 14000f else 20000f)
            Automix.STYLE_SWEEP -> AudioFilterBridge.driver?.setCutoffs(nextSlot, 160f, 20000f)
            Automix.STYLE_REVERB -> AudioFilterBridge.driver?.setCutoffs(nextSlot, 180f, 1200f)
            Automix.STYLE_REPEATER -> AudioFilterBridge.driver?.setCutoffs(nextSlot, 180f, 16000f)
            else -> AudioFilterBridge.driver?.setCutoffs(nextSlot, 10f, 20000f)
        }
        AudioFilterBridge.driver?.setMixEffects(
            nextSlot,
            0f,
            1f,
            0f,
            375f,
            0f,
            plan.pitchShift.toFloat(),
            plan.pitchShift != 0,
        )
        AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
    }

    private fun preloadOnSpare(nextSong: Song, plan: Automix.MixPoint, nextUrl: NSURL) {
        val nextSlot = 1 - active
        val incoming = players[nextSlot]
        incoming.automaticallyWaitsToMinimizeStalling = true
        val tempoMatched = plan.matched && kotlin.math.abs(plan.speed - 1.0) >= 0.012
        val useVarispeed = tempoMatched && kotlin.math.abs(plan.speed - 1.0) <= 0.045
        val item = AVPlayerItem(uRL = nextUrl).apply {
            applyPitchAlgorithm(this, useVarispeed = useVarispeed)
        }
        val driver = AudioFilterBridge.driver
        driver?.attach(item, nextSlot)
        preloadedSettingsKey = null
        applyPreloadMixSettings(plan, nextSlot)
        val preloadSeekMs = preloadSeekTargetMs(nextSong, plan, nextSlot)
        attachEndObserver(nextSlot, item, nextSong)
        incoming.pause()
        incoming.rate = 1f
        incoming.volume = 0f
        incoming.replaceCurrentItemWithPlayerItem(item)
        val inStartMult = if (tempoMatched) (1.0 / plan.speed).toFloat() else 1f
        if (driver != null) {
            driver.prepareSpare(incoming, item, nextSlot, preloadSeekMs / 1000.0, (_speed.value * inStartMult).coerceIn(0.5f, 2.0f))
        } else if (preloadSeekMs > 0L) {
            val tol = CMTimeMakeWithSeconds(0.05, 600)
            incoming.seekToTime(CMTimeMakeWithSeconds(preloadSeekMs / 1000.0, 600), toleranceBefore = tol, toleranceAfter = tol)
        }
        preloadedId = nextSong.id
        preloadedUrl = nextUrl
        preloadedStartMs = preloadSeekMs
    }

    private fun crossfadeTo(
        oldSong: Song,
        nextIdx: Int,
        nextSong: Song,
        nextUrl: NSURL,
        plan: Automix.MixPoint,
        alreadyLoaded: Boolean,
    ) {
        userPaused = false
        LiveFx.setBrakeFilter(null)
        LiveFx.clearAbLoop()
        ensureAudioSession()
        softJob?.cancel(); softJob = null
        rideJob?.cancel(); rideJob = null
        val outSlot = active
        val nextSlot = 1 - active
        val incoming = players[nextSlot]
        val usePitch = plan.pitchShift != 0
        val tempoMatched = plan.matched && kotlin.math.abs(plan.speed - 1.0) >= 0.012
        val useVarispeed = tempoMatched && kotlin.math.abs(plan.speed - 1.0) <= 0.045
        val pitchLatMs = if (usePitch) (AudioFilterBridge.driver?.pitchLatencyMs(nextSlot)?.toLong() ?: 58L) else 0L
        val nextDur = nextSong.duration.takeIf { it > 0L }
            ?: (if (nextSong.kind == "youtube") Tube.streamDuration(nextSong.id) else null)
            ?: 0L
        val rawStartMs = plan.startMs + pitchLatMs
        val effectiveStartMs = if (nextDur > 8_000L) rawStartMs.coerceIn(0L, nextDur - 8_000L) else rawStartMs.coerceAtLeast(0L)
        if (!alreadyLoaded) {
            val item = AVPlayerItem(uRL = nextUrl).apply {
                applyPitchAlgorithm(this, useVarispeed = useVarispeed)
            }
            AudioFilterBridge.driver?.attach(item, nextSlot)
            preloadedSettingsKey = null
            applyPreloadMixSettings(plan, nextSlot)
            attachEndObserver(nextSlot, item, nextSong)
            incoming.volume = 0f
            incoming.replaceCurrentItemWithPlayerItem(item)
            if (effectiveStartMs > 0L) {
                val tol = CMTimeMakeWithSeconds(0.05, 600)
                incoming.seekToTime(CMTimeMakeWithSeconds(effectiveStartMs / 1000.0, 600), toleranceBefore = tol, toleranceAfter = tol)
            }
        } else {
            // Do not re-seek over small analysis jitter or mutate audioTimePitchAlgorithm on an already-buffered item
            if (kotlin.math.abs(preloadedStartMs - effectiveStartMs) > 450L) {
                val tol = CMTimeMakeWithSeconds(0.05, 600)
                incoming.seekToTime(CMTimeMakeWithSeconds(effectiveStartMs / 1000.0, 600), toleranceBefore = tol, toleranceAfter = tol)
            }
            incoming.volume = 0f
            preloadedSettingsKey = null
            applyPreloadMixSettings(plan, nextSlot)
        }
        // Keep outgoing's existing audioTimePitchAlgorithm intact so CoreAudio never flushes/rebuilds mid-playback
        AudioFilterBridge.driver?.setMixEffects(outSlot, 0f, 1f, 0f, plan.echoPeriodMs.toFloat(), 0f, 0f, false)
        AudioFilterBridge.driver?.setCutoffs(outSlot, 10f, 20000f)
        if (tempoMatched) {
            // Start outgoing at its natural tempo (zero sudden pitch snap) and match incoming to outgoing's BPM
            val natOutRate = _speed.value.coerceIn(0.5f, 2.0f)
            if (kotlin.math.abs(players[outSlot].rate - natOutRate) >= 0.008f) players[outSlot].rate = natOutRate
        }
        preloadedId = null
        preloadedUrl = null
        preloadedStartMs = 0L
        preloadedSettingsKey = null
        preloadingId = null

        val speedAtStart = _speed.value.toDouble().coerceIn(0.5, 2.0)
        val fadeMs = if (kotlin.math.abs(speedAtStart - 1.0) > 0.005) (plan.fadeMs / speedAtStart).toLong().coerceIn(2_000L, 25_000L) else plan.fadeMs
        val rideDb = AudioAnalysis.rideDb(oldSong.id, nextSong.id, plan.cutMs, plan.startMs, plan.fadeMs)
        val ride0 = 10.0.pow(rideDb / 20.0)
        // Publish Automix.mixing BEFORE switching active slot & calling tell() so Backdrop/Sleeve/AnimatedContent
        // enter synchronized AutoMix mode on frame 0 without triggering manual skip slide/fade animations.
        Automix.beginFade(
            from = oldSong,
            into = nextSong,
            lengthMs = fadeMs,
            note = plan.note,
            style = plan.style,
            bpmFrom = if (plan.matched) plan.bpmFrom else 0.0,
            bpmTo = if (plan.matched) plan.bpmTo else 0.0,
            beatFirst = if (plan.matched) (plan.beatFirst - plan.startMs).coerceAtLeast(0.0) else 0.0,
            beatPeriod = if (plan.matched) plan.beatPeriod else 0.0,
            echoOut = plan.echoOut,
            pitchShift = plan.pitchShift,
        )

        val inStartMult = if (tempoMatched) (1.0 / plan.speed).toFloat() else 1f
        val preparedStart = alreadyLoaded && (AudioFilterBridge.driver?.isSpareReady(nextSlot) ?: false)
        playAtSpeed(incoming, mult = inStartMult, prepared = preparedStart)

        active = nextSlot
        index = nextIdx
        userSelectedTrack = false
        invalidatePlan()
        done()
        heardOf = nextSong; heardAt = nowMs(); heardMs = 0; tickAt = 0
        resumed = nowMs()
        tell()
        if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) {
            watchBuffering(nextSong, player.currentItem)
        }
        if (!ListeningPrefs.privateOn.value && nextSong.kind != "station" && nextSong.kind != "episode") {
            Here.work.launch { runCatching { ListenBrainz.playingNow(Here.dir, said(nextSong)) } }
        }
        fetchSkipTalking(nextSong)
        cover(nextSong)
        topUp()
        fadeJob = scope.launch {
            var elapsed = 0L
            var waited = 0L
            var midStallMs = 0L
            var syncedOnce = false
            var kickedPlay = false
            var last = nowMs()
            var lastRateAt = 0L
            var lastDspAt = 0L
            while (elapsed < fadeMs) {
                delay(25)
                val now = nowMs()
                val dt = (now - last).coerceIn(0L, 200L)
                last = now
                val curItem = player.currentItem
                if (curItem == null || curItem.status == AVPlayerItemStatusFailed) {
                    println("ink-sound ${nextSong.id}: incoming failed during fade, recovering")
                    recoverFailedItem(nextSong, curItem)
                    return@launch
                }
                if (userPaused) continue
                val incomingPlaying = player.timeControlStatus == AVPlayerTimeControlStatusPlaying
                if (elapsed == 0L && !incomingPlaying) {
                    if (player.rate <= 0f && !kickedPlay) {
                        kickedPlay = true
                        playAtSpeed(player, mult = inStartMult)
                    }
                    waited += dt
                    if (waited < 3_000L) {
                        if (!muted) {
                            player.volume = 0f
                            outgoing.volume = 1f
                        }
                        continue
                    }
                    // Incoming failed to start producing audio within 3s — recover cleanly instead of fading into silence
                    println("ink-sound ${nextSong.id}: incoming did not start playing within 3s, recovering")
                    recoverFailedItem(nextSong, curItem)
                    return@launch
                }
                if (incomingPlaying) {
                    midStallMs = 0L
                    if (!syncedOnce) {
                        Automix.syncStart(elapsed)
                        syncedOnce = true
                    }
                    elapsed += dt
                } else {
                    if (player.rate <= 0f && !kickedPlay) {
                        kickedPlay = true
                        playAtSpeed(player, mult = inStartMult)
                    }
                    if (player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) {
                        midStallMs += dt
                        if (midStallMs < 2_500L) {
                            // Hold fade position & keep outgoing audible without snapping incoming volume to 0
                            if (!muted && outgoing.volume < 0.35f) outgoing.volume = 0.35f
                            continue
                        }
                        println("ink-sound ${nextSong.id}: incoming stalled mid-fade for >2.5s, recovering")
                        recoverFailedItem(nextSong, curItem)
                        return@launch
                    }
                    elapsed += dt
                }
                val k = (elapsed.toDouble() / fadeMs).coerceIn(0.0, 1.0)

                // Apple Music-style dual-deck tempo glide: lock beats from k=0, glide smoothly at >=320ms cadence to avoid CoreAudio phase jitter
                if (tempoMatched && player.rate > 0f && (now - lastRateAt >= 320L || elapsed + 30L >= fadeMs)) {
                    lastRateAt = now
                    val glideT = ((k - 0.15) / 0.70).coerceIn(0.0, 1.0)
                    val glide = 0.5 - 0.5 * kotlin.math.cos(kotlin.math.PI * glideT)
                    val curRatio = plan.speed.pow(glide)
                    val outRate = (speedAtStart * curRatio).toFloat().coerceIn(0.5f, 2.0f)
                    val inRate = (speedAtStart * (curRatio / plan.speed)).toFloat().coerceIn(0.5f, 2.0f)
                    val stepThresh = if (elapsed + 30L >= fadeMs) 0.004f else 0.018f
                    if (outgoing.rate > 0f && kotlin.math.abs(outgoing.rate - outRate) >= stepThresh) outgoing.rate = outRate
                    if (kotlin.math.abs(player.rate - inRate) >= stepThresh) player.rate = inRate
                }

                val (gNew0, gOld) = Automix.gains(k, plan.hold, plan.matched, plan.cold, plan.style)
                val ride = ride0 + (1.0 - ride0) * (elapsed.toDouble() / (fadeMs + 4_000.0)).coerceIn(0.0, 1.0)
                val gNew = gNew0 * ride
                val keep = AudioAnalysis.keepFactor(
                    fromId = oldSong.id,
                    intoId = nextSong.id,
                    oldMs = plan.cutMs + elapsed * speedAtStart * plan.speed,
                    newMs = plan.startMs + elapsed * speedAtStart,
                    gOld = gOld,
                    gNew = gNew,
                    t = k,
                    ride = ride,
                )
                val echoVol = if (plan.echoOut) maxOf(gOld * keep, 0.72 * (1.0 - k).pow(0.75)) else gOld * keep
                if (!muted) {
                    player.volume = (gNew * keep).coerceIn(0.0, 1.0).toFloat()
                    outgoing.volume = echoVol.coerceIn(0.0, 1.0).toFloat()
                }
                if (now - lastDspAt >= 50L || elapsed + 30L >= fadeMs) {
                    lastDspAt = now
                    val vCut = if (plan.matched || plan.filter) (-5.5 * ((k - 0.16) / 0.55).coerceIn(0.0, 1.0)).toFloat() else 0f
                    when (plan.style) {
                        Automix.STYLE_SWEEP -> {
                            // Apple Music High-to-Low filter sweep + subtle wash
                            val sweepT = ((k - 0.08) / 0.87).coerceIn(0.0, 1.0)
                            val outHp = (10.0 * (360.0).pow(sweepT)).toFloat()
                            val outLp = (20_000.0 * (5_500.0 / 20_000.0).pow(sweepT)).toFloat()
                            val inHp = (160.0 * (10.0 / 160.0).pow((k / 0.45).coerceIn(0.0, 1.0))).toFloat()
                            val wash = (0.20 * kotlin.math.sin(kotlin.math.PI * k)).toFloat()
                            AudioFilterBridge.driver?.setCutoffs(outSlot, outHp, outLp)
                            AudioFilterBridge.driver?.setCutoffs(nextSlot, inHp, 20_000f)
                            AudioFilterBridge.driver?.setMixEffects(outSlot, vCut, 1f, 0f, plan.echoPeriodMs.toFloat(), 0f, 0f, false)
                            AudioFilterBridge.driver?.setRemixFx(outSlot, wash, 0.78f, 0f, 375f)
                            AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
                        }
                        Automix.STYLE_REVERB -> {
                            // Apple Music Filter + Reverb Wash (long atmospheric tail + gentle incoming LP/HP open)
                            val sweepT = ((k - 0.06) / 0.88).coerceIn(0.0, 1.0)
                            val outHp = (10.0 * (140.0).pow(sweepT)).toFloat()
                            val outLp = (20_000.0 * (1_800.0 / 20_000.0).pow(sweepT)).toFloat()
                            val openT = (k / 0.55).coerceIn(0.0, 1.0)
                            val inHp = (180.0 * (10.0 / 180.0).pow(openT)).toFloat()
                            val inLp = (1_200.0 * (20_000.0 / 1_200.0).pow(openT)).toFloat()
                            val dryOut = (1.0 - (k / 0.78).coerceIn(0.0, 1.0) * 0.45).toFloat()
                            val revWet = (0.72 * kotlin.math.sin(kotlin.math.PI * (k * 0.85 + 0.08))).toFloat()
                            val inAir = (0.16 * (1.0 - openT)).toFloat()
                            AudioFilterBridge.driver?.setCutoffs(outSlot, outHp, outLp)
                            AudioFilterBridge.driver?.setCutoffs(nextSlot, inHp, inLp)
                            AudioFilterBridge.driver?.setMixEffects(outSlot, vCut, dryOut, 0f, plan.echoPeriodMs.toFloat(), 0f, 0f, false)
                            AudioFilterBridge.driver?.setRemixFx(outSlot, revWet, 0.86f, 0f, 375f)
                            AudioFilterBridge.driver?.setRemixFx(nextSlot, inAir, 0.68f, 0f, 375f)
                        }
                        Automix.STYLE_REPEATER -> {
                            // Apple Music Dance Repeater: beat-synced 1x -> 2x -> 4x stutter + resonant HPF + tail reverb
                            val beatMs = plan.beatPeriod.takeIf { it in 250.0..1200.0 } ?: (plan.echoPeriodMs * 2.0).coerceIn(280.0, 900.0)
                            val repEngaged = k >= 0.36
                            val repMix = if (repEngaged) ((k - 0.36) / 0.14).coerceIn(0.0, 1.0).toFloat() else 0f
                            val sliceMs = when {
                                k >= 0.82 -> (beatMs * 0.25).toFloat()
                                k >= 0.64 -> (beatMs * 0.50).toFloat()
                                else -> beatMs.toFloat()
                            }
                            val hpT = ((k - 0.24) / 0.72).coerceIn(0.0, 1.0)
                            val outHp = (10.0 * (260.0).pow(hpT)).toFloat()
                            val inT = ((k - 0.42) / 0.48).coerceIn(0.0, 1.0)
                            val inHp = (180.0 * (10.0 / 180.0).pow(inT)).toFloat()
                            val inLp = (16_000.0 * (20_000.0 / 16_000.0).pow(inT)).toFloat()
                            val revWet = if (k >= 0.45) (0.44 * ((k - 0.45) / 0.55).coerceIn(0.0, 1.0)).toFloat() else 0f
                            AudioFilterBridge.driver?.setCutoffs(outSlot, outHp, 20_000f)
                            AudioFilterBridge.driver?.setCutoffs(nextSlot, inHp, inLp)
                            AudioFilterBridge.driver?.setMixEffects(outSlot, vCut, 1f, 0f, plan.echoPeriodMs.toFloat(), 0f, 0f, false)
                            AudioFilterBridge.driver?.setRemixFx(outSlot, revWet, 0.78f, repMix, sliceMs)
                            AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
                        }
                        Automix.STYLE_ECHO -> {
                            // Damped stereo ping-pong echo-out (4 kHz LP / 150 Hz HP feedback damping)
                            val dry = (1.0 - (k / 0.52).coerceIn(0.0, 1.0)).toFloat()
                            val wet = (0.56 * kotlin.math.sin(kotlin.math.PI * k)).toFloat()
                            val fb = (0.48 + 0.14 * (1.0 - k)).toFloat()
                            val echoVcut = (-5.0 * (k / 0.45).coerceIn(0.0, 1.0)).toFloat()
                            val outHp = (10.0 * (16.0).pow((k / 0.65).coerceIn(0.0, 1.0))).toFloat()
                            AudioFilterBridge.driver?.setCutoffs(outSlot, outHp, 20_000f)
                            AudioFilterBridge.driver?.setCutoffs(nextSlot, 10f, 20_000f)
                            AudioFilterBridge.driver?.setMixEffects(outSlot, echoVcut, dry, wet, plan.echoPeriodMs.toFloat(), fb, 0f, false)
                            AudioFilterBridge.driver?.setRemixFx(outSlot, 0f, 0.72f, 0f, 375f)
                            AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
                        }
                        else -> {
                            // Filter Expansion + Bass-Swap Blend: 4th-order TPT-SVF crossover trades bass cleanly across k=0.28..0.64
                            val swap = ((k - 0.28) / 0.36).coerceIn(0.0, 1.0)
                            val outHp = (10.0 * (24.0).pow(swap)).toFloat()
                            val inHp = (220.0 * (10.0 / 220.0).pow(swap)).toFloat()
                            val inLp = if (plan.matched) {
                                (14_000.0 * (20_000.0 / 14_000.0).pow((k / 0.45).coerceIn(0.0, 1.0))).toFloat()
                            } else 20_000f
                            val outLp = if (k >= 0.48) {
                                val hi = ((k - 0.48) / 0.52).coerceIn(0.0, 1.0)
                                (20_000.0 * (1_800.0 / 20_000.0).pow(hi)).toFloat()
                            } else 20_000f
                            val air = (0.12 * kotlin.math.sin(kotlin.math.PI * k)).toFloat()
                            AudioFilterBridge.driver?.setCutoffs(outSlot, outHp, outLp)
                            AudioFilterBridge.driver?.setCutoffs(nextSlot, inHp, inLp)
                            AudioFilterBridge.driver?.setMixEffects(outSlot, vCut, 1f, 0f, plan.echoPeriodMs.toFloat(), 0f, 0f, false)
                            AudioFilterBridge.driver?.setRemixFx(outSlot, air, 0.65f, 0f, 375f)
                            AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
                        }
                    }
                }
            }
            if (!userPaused && (player.rate <= 0f || kotlin.math.abs(player.rate - _speed.value) > 0.008f)) {
                playAtSpeed(player)
            }
            outgoing.volume = 0f
            outgoing.pause()
            AudioFilterBridge.driver?.setCutoffs(nextSlot, 10f, 20000f)
            AudioFilterBridge.driver?.setRemixFx(nextSlot, 0f, 0.72f, 0f, 375f)
            Automix.clearFade()
            fadeJob = null
            // Defer AVPlayerItem + MTAudioProcessingTap teardown off the exact transition frame
            scope.launch {
                delay(320)
                if (fadeJob == null && active == nextSlot && preloadedId == null) {
                    outgoing.rate = 1f
                    outgoing.replaceCurrentItemWithPlayerItem(null)
                    outgoing.volume = if (muted) 0f else 1f
                    AudioFilterBridge.driver?.setCutoffs(outSlot, 10f, 20000f)
                    AudioFilterBridge.driver?.setMixEffects(outSlot, 0f, 1f, 0f, 375f, 0f, 0f, false)
                    AudioFilterBridge.driver?.setRemixFx(outSlot, 0f, 0.72f, 0f, 375f)
                }
            }
            ahead()
            if ((rideDb < -0.5 && !muted) || usePitch) {
                val tailDuration = if (usePitch) 6_000L else 4_000L
                rideJob = scope.launch {
                    var extra = 0L
                    var tLast = nowMs()
                    while (extra < tailDuration && active == nextSlot) {
                        delay(25)
                        val tNow = nowMs()
                        if (player.rate > 0f) extra += (tNow - tLast).coerceIn(0L, 200L)
                        tLast = tNow
                        if (rideDb < -0.5 && !muted && extra <= 4_000L) {
                            val ride = ride0 + (1.0 - ride0) * ((fadeMs + extra).toDouble() / (fadeMs + 4_000.0)).coerceIn(0.0, 1.0)
                            player.volume = ride.coerceIn(0.0, 1.0).toFloat()
                        } else if (!muted && active == nextSlot) {
                            player.volume = 1f
                        }
                        if (usePitch) {
                            val pT = (extra.toDouble() / 6_000.0).coerceIn(0.0, 1.0)
                            val curShift = (plan.pitchShift * (1.0 - pT)).toFloat()
                            AudioFilterBridge.driver?.setMixEffects(nextSlot, 0f, 1f, 0f, 375f, 0f, curShift, true)
                        }
                    }
                    if (!muted && active == nextSlot) player.volume = 1f
                    if (usePitch && active == nextSlot) {
                        AudioFilterBridge.driver?.setMixEffects(nextSlot, 0f, 1f, 0f, 375f, 0f, 0f, false)
                    }
                    rideJob = null
                }
            } else {
                AudioFilterBridge.driver?.setMixEffects(nextSlot, 0f, 1f, 0f, 375f, 0f, 0f, false)
                player.volume = if (muted) 0f else 1f
            }
        }
    }

    /**
     * Prioritized concurrent look-ahead & James-H42 DJ auto-sequencer:
     * 1) Resolve + download + analyze the immediate next track FIRST (never competing with active playback),
     * 2) Concurrently warm +2/+3 stream links so skipping & DJ look-ahead are fast,
     * 3) Run `maybeSequenceUpcoming` across up to 4 contiguous auto-queued tracks (never touching user picks
     *    and never reordering once inside the 22s preload window).
     */
    private fun ahead(immediate: Boolean = false) {
        aheadJob?.cancel()
        val nextIdx = nextIndex()
        if (nextIdx < 0) {
            aheadJob = null
            return
        }
        val activeSong = queue.getOrNull(index) ?: return
        val activeId = activeSong.id
        val epoch = queueEpoch
        aheadJob = Here.work.launch {
            if (!immediate) delay(350)
            while (fadeJob != null && queueEpoch == epoch && queue.getOrNull(index)?.id == activeId) {
                delay(200)
            }
            if (queueEpoch != epoch || queue.getOrNull(index)?.id != activeId) return@launch
            // Let a remote active track start playing before spending bandwidth/connections on look-ahead downloads
            if (activeSong.kind == "youtube" && Offline.filePath(activeSong) == null && AudioAnalysis.cachedPath(activeSong.id) == null) {
                var waited = 0
                while (waited < 5_000 && queueEpoch == epoch && queue.getOrNull(index)?.id == activeId) {
                    val curNow = _now.value
                    if (curNow != null && curNow.song.id == activeId && curNow.moving) break
                    delay(200)
                    waited += 200
                }
                if (queueEpoch != epoch || queue.getOrNull(index)?.id != activeId) return@launch
            }
            val nextSong = prepareAheadTrack(nextIdx)

            // Warm +2 and +3 stream links concurrently (lightweight lookup), then analyze +2 sequentially if AutoMix is on
            val warmIndices = (1..2).mapNotNull { offset ->
                val i = nextIdx + offset
                i.takeIf { it in queue.indices && it != index }
            }
            if (warmIndices.isNotEmpty() && Tube.backoffRemainingMs() == 0L) {
                val warmed = coroutineScope {
                    warmIndices.map { wi ->
                        async {
                            if (queueEpoch != epoch) return@async null
                            val ws = queue.getOrNull(wi) ?: return@async null
                            if (ws.kind == "youtube" && Offline.filePath(ws) == null) {
                                val baseW = Tube.cachedAlbum(ws, allowLiveToStudio = isAutoQueued(ws.id))
                                val link = runCatching { Tube.stream(baseW.id) }.getOrNull()
                                if (link != null && Automix.mode.value == Automix.AUTOMIX && isAutoQueued(ws.id) &&
                                    AudioAnalysis.needsPrepare(baseW.id, needBeats = true)
                                ) {
                                    return@async baseW to link
                                }
                            }
                            null
                        }
                    }.mapNotNull { it.await() }
                }
                if (queueEpoch == epoch && Automix.mode.value == Automix.AUTOMIX) {
                    warmed.firstOrNull()?.let { (baseW, link) ->
                        AudioAnalysis.prepare(baseW, link, needBeats = true) {}
                    }
                }
            }

            // DJ auto-sequencer: promote best BPM/Camelot/loudness match among contiguous auto-queued tracks
            if (Automix.mode.value == Automix.AUTOMIX && queueEpoch == epoch) {
                maybeSequenceUpcoming(activeSong, epoch)
            }

            if (nextSong != null && Moving.on.value &&
                (Moving.canvasOn.value || (Moving.lockScreen.value && LockArtworkBridge.driver?.isSupported() == true))
            ) {
                val canvasUrl = if (Moving.canvasOn.value) SpotifyHanded.canvas(nextSong.title, primaryArtist(nextSong.artist)) else null
                canvasUrl?.let { MotionFileCache.prefetch(it) }
                val pack = resolveMotionPack(nextSong)
                pack?.tallUrl?.let { MotionFileCache.prefetch(it) }
                pack?.squareUrl?.let { MotionFileCache.prefetch(it) }
            }
        }
    }

    /**
     * Evaluates up to 4 contiguous `isAutoQueued` tracks starting at `index + 1` using `Automix.sequenceScore`,
     * promoting a clearly better DJ match to `index + 1` without touching manual user picks or active preloads.
     */
    private fun maybeSequenceUpcoming(cur: Song, epoch: Long) {
        val key = "${cur.id}|$epoch"
        if (lastSequencedKey == key) return
        val curEnds = AudioAnalysis.endsOf(cur.id) ?: return
        val snapshot = queue
        val curIdx = index
        if (curIdx !in snapshot.indices || snapshot[curIdx].id != cur.id) return
        if (shuffled || repeating == Now.REPEAT_ONE) return

        // Gather contiguous auto-queued candidates starting immediately after `curIdx`
        val window = ArrayList<Pair<Int, Song>>(4)
        var ptr = curIdx + 1
        while (ptr < snapshot.size && window.size < 4) {
            val cand = snapshot[ptr]
            if (!isAutoQueued(cand.id)) break
            window += ptr to cand
            ptr++
        }
        if (window.size < 2) return

        val currentNext = window.first().second
        val currentNextEnds = AudioAnalysis.endsOf(currentNext.id)
            ?: AudioAnalysis.endsOf(Tube.cachedAlbum(currentNext, allowLiveToStudio = true).id)
            ?: return
        val currentScore = Automix.sequenceScore(cur, curEnds, currentNext, currentNextEnds)

        var bestOffset = 0
        var bestScore = currentScore
        for (k in 1 until window.size) {
            val cand = window[k].second
            val candEnds = AudioAnalysis.endsOf(cand.id)
                ?: AudioAnalysis.endsOf(Tube.cachedAlbum(cand, allowLiveToStudio = true).id)
                ?: continue
            val sc = Automix.sequenceScore(cur, curEnds, cand, candEnds)
            if (sc > bestScore) {
                bestScore = sc
                bestOffset = k
            }
        }
        if (bestOffset == 0 || bestScore <= currentScore + 0.18) {
            lastSequencedKey = key
            return
        }
        val promoteId = window[bestOffset].second.id

        scope.launch {
            if (queueEpoch != epoch || fadeJob != null || preloadedId != null) return@launch
            val live = queue.toMutableList()
            if (index !in live.indices || live[index].id != cur.id) return@launch
            val cutAt = currentPlan?.cutMs ?: Long.MAX_VALUE
            if (position() >= cutAt - 22_000L) return@launch

            val insertAt = index + 1
            val foundIdx = (insertAt until minOf(live.size, insertAt + 5)).firstOrNull { live[it].id == promoteId } ?: return@launch
            if (foundIdx == insertAt) return@launch
            // Verify contiguous block is still auto-queued
            if (!(insertAt..foundIdx).all { isAutoQueued(live[it].id) }) return@launch

            val chosen = live.removeAt(foundIdx)
            live.add(insertAt, chosen)
            lastSequencedKey = key
            queue = live
            ordered = null
            invalidatePlan()
            checkMix()
            tell()
            Automix.record("dj sequencer: queued ${chosen.title.lowercase()} next")
        }
    }

    private suspend fun prepareAheadTrack(targetIdx: Int): Song? {
        val n = queue.getOrNull(targetIdx) ?: return null
        if (n.kind == "station" || n.kind == "episode") return null
        val needMix = Automix.mode.value != Automix.OFF
        val needBeats = Automix.mode.value == Automix.AUTOMIX
        if (needBeats && targetIdx == nextIndex()) {
            scope.launch { ensureVocals(n) }
        }
        if (n.kind == "youtube") {
            val allowLive = isAutoQueued(n.id)
            val base = Tube.cachedAlbum(n, allowLiveToStudio = allowLive)
            val localOffline = Offline.filePath(base)
            if (localOffline != null && !(allowLive && Tube.isLiveVersion(base))) {
                if (base != n) {
                    if (allowLive) markAutoQueued(base.id)
                    scope.launch {
                        val q = queue.toMutableList()
                        if (targetIdx in q.indices && q[targetIdx].id == n.id) {
                            q[targetIdx] = base
                            queue = q
                            if (targetIdx == nextIndex()) {
                                if (preloadedId == n.id) clearPreloaded()
                                invalidatePlan()
                                checkMix()
                            }
                        }
                    }
                }
                if (needMix) {
                    AudioAnalysis.prepare(base, "file://$localOffline", needBeats) {
                        scope.launch { invalidatePlan(); checkMix() }
                    }
                }
                return base
            }
            val resolved = if (Tube.needsFastAudioSwap(base, allowLiveToStudio = allowLive)) Tube.preferAlbumAudio(base, allowLiveToStudio = allowLive) else base
            if (resolved != n) {
                if (allowLive) markAutoQueued(resolved.id)
                scope.launch {
                    val q = queue.toMutableList()
                    if (targetIdx in q.indices && q[targetIdx].id == n.id) {
                        q[targetIdx] = resolved
                        queue = q
                        if (targetIdx == nextIndex()) {
                            if (preloadedId == n.id) clearPreloaded()
                            invalidatePlan()
                            checkMix()
                        }
                    }
                }
            }
            val link = Offline.filePath(resolved)?.let { "file://$it" } ?: runCatching { Tube.stream(resolved.id) }.getOrNull()
            if (link != null && targetIdx == nextIndex()) {
                scope.launch { checkMix() }
            }
            if (needMix && link != null) {
                AudioAnalysis.prepare(resolved, link, needBeats) {
                    scope.launch { invalidatePlan(); checkMix() }
                }
            }
            return resolved
        } else {
            if (needMix) {
                val link = Offline.filePath(n)?.let { "file://$it" } ?: Server.stream(n)
                if (link != null) {
                    AudioAnalysis.prepare(n, link, needBeats) {
                        scope.launch { invalidatePlan(); checkMix() }
                    }
                }
            }
            return n
        }
    }

    actual fun toggle() {
        if (player.rate > 0f) softPause() else softPlay()
    }
    actual fun next() { if (index + 1 < queue.size) { userSelectedTrack = true; pendingResumeMs = 0L; index++; load() } else if (repeating == Now.REPEAT_ALL && queue.isNotEmpty()) { userSelectedTrack = true; pendingResumeMs = 0L; index = 0; load() } }
    actual fun previous() {
        if (position() > 3_000 || index == 0) seek(0) else { userSelectedTrack = true; pendingResumeMs = 0L; index--; load() }
    }
    actual fun seek(ms: Long) {
        val wasFading = fadeJob != null
        if (fadeJob != null || rideJob != null) cancelFade()
        invalidatePlan()
        player.seekToTime(CMTimeMakeWithSeconds(ms / 1000.0, 600))
        tell()
        checkMix()
        if (wasFading) ahead()
        val s = queue.getOrNull(index)
        if (s != null && player.rate > 0f && player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate) {
            watchBuffering(s, player.currentItem)
        }
    }

    private fun position(): Long = CMTimeGetSeconds(player.currentTime()).takeIf { !it.isNaN() }?.times(1000)?.toLong() ?: 0L

    /**
     * Authoritative playable duration: prefer track metadata or YouTube player `approxDurationMs`
     * over AVPlayerItem.duration, which can report ~2x on fragmented YouTube MP4 streams.
     */
    private fun length(s: Song): Long {
        if (s.kind == "station") return 0L
        val meta = s.duration.takeIf { it > 0L }
            ?: (if (s.kind == "youtube") Tube.streamDuration(s.id) else null)
            ?: 0L
        if (meta > 0L) return meta
        return player.currentItem?.duration?.let { CMTimeGetSeconds(it) }
            ?.takeIf { !it.isNaN() && it > 0.0 }?.times(1000)?.toLong() ?: 0L
    }

    /** Every half second while it plays: the listen counted on, an episode's place kept now and then. */
    private fun count() {
        val t = nowMs()
        if (player.timeControlStatus == AVPlayerTimeControlStatusPlaying && tickAt > 0) heardMs += (t - tickAt).coerceIn(0, 2_000)
        tickAt = t
        val s = heardOf ?: return
        if (heardMs >= 2_000L) userSelectedTrack = false
        if (heardMs >= 5_000L) {
            retryCounts.remove(s.id)
            fallbackOrigin.remove(s.id)
        }
        if (s.kind == "episode" && player.timeControlStatus == AVPlayerTimeControlStatusPlaying && t - placeAt > 10_000) { placeAt = t; val p = position(); Here.work.launch { Podcasts.setPlace(s.id, p) } }
    }

    private fun said(s: Song) = ListenBrainz.Said(s.title, s.artist, s.album, length(s), s.track, s.id.takeIf { s.kind == "youtube" })

    /** The song before is done with: a listen if it was heard long enough, the server told. */
    private fun done() {
        val s = heardOf ?: return
        heardOf = null
        val priv = ListeningPrefs.privateOn.value
        if (!priv && heardMs >= Heard.ENOUGH) {
            Heard.add(s, heardAt, heardMs)
            if (s.kind == "server") scope.launch { Server.scrobble(s.id) }
            if (s.kind == "youtube") Here.work.launch { Tube.played(s.id); Tube.recordLocalHistory(s) }
        }
        // ListenBrainz: a listen at half the song, or four minutes (skipped in Private Listening)
        if (!priv && s.kind != "station" && s.kind != "episode" && heardMs >= minOf(length(s) / 2, 240_000L).coerceAtLeast(Heard.ENOUGH)) {
            val at = heardAt
            Here.work.launch { runCatching { ListenBrainz.listened(Here.dir, said(s), at) } }
        }
        if (s.kind == "episode") { val p = position(); Here.work.launch { if (Podcasts.place(s.id) != -1L) Podcasts.setPlace(s.id, p) } }
    }

    /** The screens and the lock screen told where it is. */
    private fun tell(pushNowPlaying: Boolean = true) {
        val s = queue.getOrNull(index) ?: return
        val status = player.timeControlStatus
        val failed = player.currentItem?.status == AVPlayerItemStatusFailed
        val waiting = status == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate && !failed
        val moving = status == AVPlayerTimeControlStatusPlaying
        val playing = player.rate > 0f || (s.kind == "station" && waiting)
        val pos = position()
        val len = length(s)
        val spd = _speed.value
        val nowTime = nowMs()
        val stateKey = "${s.id}|$index|${queue.size}|$playing|$moving|$shuffled|$repeating|$spd|$len"
        if (pushNowPlaying || stateKey != lastNowStateKey || (nowTime - lastNowEmitAt) >= 1_000L) {
            lastNowEmitAt = nowTime
            lastNowStateKey = stateKey
            _now.value = Now(s, playing, pos, len, index, queue.size, shuffled, repeating, moving = moving, speed = spd)
        }
        val curKey = songKey(s)
        val shouldPush = pushNowPlaying ||
            lastNowPlayingMoving != moving ||
            lastNowPlayingSongKey != curKey ||
            (nowTime - lastNowPlayingPushAt) >= 5_000L
        if (!shouldPush) return
        lastNowPlayingPushAt = nowTime
        lastNowPlayingMoving = moving
        lastNowPlayingSongKey = curKey
        val activeToken = if (Moving.lockScreen.value && s.kind != "station" && s.kind != "episode" && animSongKey == curKey) animToken else null
        val driver = LockArtworkBridge.driver
        if (driver != null) {
            driver.publishNowPlaying(
                title = s.title,
                artist = s.artist,
                album = s.album,
                isLive = s.kind == "station",
                durationSec = len / 1000.0,
                elapsedSec = pos / 1000.0,
                rate = if (moving) spd.toDouble() else 0.0,
                playing = moving,
                queueIndex = index,
                queueCount = queue.size,
                coverKey = if (artFor == s.cover) artFor else null,
                coverImage = if (artFor == s.cover) artImg else null,
                animToken = activeToken,
            )
        } else {
            val info = mutableMapOf<Any?, Any?>(
                MPMediaItemPropertyTitle to s.title, MPMediaItemPropertyArtist to s.artist, MPMediaItemPropertyAlbumTitle to s.album,
                MPMediaItemPropertyPlaybackDuration to len / 1000.0, MPNowPlayingInfoPropertyElapsedPlaybackTime to pos / 1000.0,
                MPNowPlayingInfoPropertyPlaybackRate to if (moving) spd.toDouble() else 0.0,
            )
            if (artFor == s.cover) artImg?.let { img -> info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize = img.size) { _ -> img } }
            MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = info
        }
    }

    private fun songKey(s: Song) = "${s.artist}\u0000${s.album}\u0000${s.title}"

    private fun primaryArtist(artist: String): String =
        artist.substringBefore(", ").substringBefore(" & ").substringBefore(" feat. ").substringBefore(" ft. ").trim()

    private fun resolveMotionPack(s: Song): MotionCover.MotionPack? {
        val primary = primaryArtist(s.artist)
        if (s.album.isNotBlank()) {
            MotionCover.pack(primary, s.album)?.let { return it }
            if (primary != s.artist) MotionCover.pack(s.artist, s.album)?.let { return it }
        }
        return MotionCover.packForSong(primary, s.title)
            ?: if (primary != s.artist) MotionCover.packForSong(s.artist, s.title) else null
    }

    private fun hiResCoverId(id: String): String {
        if ("lh3.googleusercontent.com" in id) {
            return id
                .replace(Regex("""=w(\d+)-h\1(?=\b|-|$)"""), "=w1400-h1400")
                .replace(Regex("""=s(\d+)(?=\b|-|$)"""), "=s1400")
        }
        if ("mzstatic.com" in id) {
            return id.replace(Regex("""/\d+x\d+bb\."""), "/1400x1400bb.")
        }
        return id
    }

    /** The song's cover (plus iOS 26+ animated Lock Screen artwork) read once per track/album. */
    private fun cover(s: Song) {
        if (s.kind == "station") {
            artImg = null; artFor = null
            animToken = null; animSongKey = null; animLoadingKey = null
            tell()
            return
        }
        val id = s.cover
        val key = songKey(s)
        val wantLockArt = s.kind != "episode" && Moving.lockScreen.value && LockArtworkBridge.driver?.isSupported() == true
        if (!wantLockArt) {
            animToken = null; animSongKey = null; animLoadingKey = null
        }

        if (id != null && artFor != id) {
            scope.launch {
                val hiId = hiResCoverId(id)
                val bytes = Images.bytes(hiId, 1400) ?: Images.bytes(id, 1400) ?: return@launch
                val img = UIImage.imageWithData(bytes.toNSData()) ?: return@launch
                artImg = img
                artFor = id
                tell()
                if (wantLockArt && queue.getOrNull(index)?.let(::songKey) == key && animSongKey != key && animLoadingKey != key) {
                    prepareLockArt(s, key, id, img)
                }
            }
        }
        if (wantLockArt && (animSongKey != key || animToken == null) && animLoadingKey != key) {
            prepareLockArt(s, key, id, if (artFor == id) artImg else null)
        }
    }

    private fun prepareLockArt(s: Song, key: String, coverId: String?, loadedArtImg: UIImage?) {
        animLoadingKey = key
        val driver = LockArtworkBridge.driver ?: run { animLoadingKey = null; return }
        val want1x1 = driver.supportsSlot(tall = false)
        val want3x4 = driver.supportsSlot(tall = true)
        if (!want1x1 && !want3x4) { animLoadingKey = null; return }

        var bgTask: UIBackgroundTaskIdentifier = UIBackgroundTaskInvalid
        fun endBgTask() {
            val id = bgTask
            if (id != UIBackgroundTaskInvalid) {
                bgTask = UIBackgroundTaskInvalid
                UIApplication.sharedApplication.endBackgroundTask(id)
            }
        }
        bgTask = UIApplication.sharedApplication.beginBackgroundTaskWithName("ink-lock-art") { endBgTask() }

        Here.work.launch {
            try {
                val pack = resolveMotionPack(s)
                val squareUrl = pack?.squareUrl
                val tallUrl = pack?.tallUrl
                if (squareUrl != null || tallUrl != null) {
                    MotionFileCache.pin(listOfNotNull(squareUrl, tallUrl))
                }
                val (squarePath, tallPath) = coroutineScope {
                    val sq = if (want1x1 || tallUrl == null) async { squareUrl?.let { MotionFileCache.videoPath(it) } } else null
                    val tl = if (want3x4 || squareUrl == null) async { tallUrl?.let { MotionFileCache.videoPath(it) } } else null
                    var resolvedTl = tl?.await()
                    var resolvedSq = sq?.await()
                    // On iPhone (3x4 only), if tallUrl existed in metadata but failed to download, fall back to squareUrl
                    if (want3x4 && resolvedTl == null && resolvedSq == null && squareUrl != null) {
                        resolvedSq = MotionFileCache.videoPath(squareUrl)
                    }
                    if (want1x1 && resolvedSq == null && resolvedTl == null && tallUrl != null) {
                        resolvedTl = MotionFileCache.videoPath(tallUrl)
                    }
                    resolvedSq to resolvedTl
                }

                // Only download HTTP preview images if the video file itself wasn't obtained (LockArtwork extracts frame 0 from .mp4)
                val sqPreview = if (squarePath == null) pack?.squarePreview?.let { MotionFileCache.fetchPreviewImage(it) } else null
                val tallPreview = if (tallPath == null) pack?.tallPreview?.let { MotionFileCache.fetchPreviewImage(it) } else null

                // Always provide fallback artwork so even if Apple Music has no video (or a clip fails to decode),
                // LOCK SCREEN ART still expands to full-screen 3:4 & 1:1 on iOS/iPadOS 26+.
                var fbImg = loadedArtImg ?: if (artFor == coverId) artImg else null
                if (fbImg == null && coverId != null) {
                    repeat(20) {
                        delay(150)
                        if (artFor == coverId && artImg != null) { fbImg = artImg; return@repeat }
                        if (queue.getOrNull(index)?.let(::songKey) != key) return@launch
                    }
                }
                val readyFallbackImg = fbImg
                val readyFallbackId = if (readyFallbackImg != null) md5(coverId ?: key) else null

                if (squarePath == null && tallPath == null && readyFallbackId == null) {
                    scope.launch { if (animLoadingKey == key) animLoadingKey = null }
                    return@launch
                }
                val packKey = if (squarePath != null || tallPath != null) {
                    "${squarePath.orEmpty()}|${tallPath.orEmpty()}|${readyFallbackId.orEmpty()}"
                } else {
                    "fb:${readyFallbackId.orEmpty()}"
                }
                val sqId = squareUrl?.let { md5(it) }
                val tlId = tallUrl?.let { md5(it) }
                val ok = driver.prepareAnimatedEntries(
                    animToken = packKey,
                    squareArtworkId = sqId,
                    squareVideoPath = squarePath,
                    squarePreviewImage = sqPreview,
                    tallArtworkId = tlId,
                    tallVideoPath = tallPath,
                    tallPreviewImage = tallPreview,
                    fallbackArtworkId = readyFallbackId,
                    fallbackImage = readyFallbackImg,
                )
                scope.launch {
                    if (animLoadingKey == key) animLoadingKey = null
                    if (queue.getOrNull(index)?.let(::songKey) != key) return@launch
                    if (!Moving.lockScreen.value) return@launch
                    animToken = if (ok) packKey else null
                    animSongKey = if (ok) key else null
                    tell()
                }
            } finally {
                scope.launch {
                    endBgTask()
                    if (animLoadingKey == key) animLoadingKey = null
                }
            }
        }
    }
}
