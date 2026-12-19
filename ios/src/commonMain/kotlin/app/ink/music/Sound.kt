package app.ink.music

import kotlinx.coroutines.flow.StateFlow

/** What plays: the song, whether it's moving, where it is (ms), how long it is. */
data class Now(val song: Song, val playing: Boolean, val position: Long, val duration: Long, val index: Int, val count: Int,
               val shuffle: Boolean = false, val repeat: Int = REPEAT_OFF, val moving: Boolean = playing, val speed: Float = 1f) {
    companion object { const val REPEAT_OFF = 0; const val REPEAT_ALL = 1; const val REPEAT_ONE = 2 }
}

data class MoodStatus(
    val mood: Tube.UpMood,
    val state: State,
    val count: Int = 0,
    val seq: Long = 0L,
) {
    enum class State { LOADING, READY, EMPTY }
}

/** The iPhone's player (AVFoundation): a queue of songs, the lock screen and Control Center kept to it. */
expect object Sound {
    val now: StateFlow<Now?>
    /** The queue, told as it changes (up next). */
    val songs: StateFlow<List<Song>>
    /** Varispeed playback rate (0.60x..1.50x): faster raises pitch, slower lowers pitch. */
    val speed: StateFlow<Float>
    fun setSpeed(rate: Float)
    /** Active mood filter for Up Next radio (`Tube.UpMood`), null when using default queue. */
    val queueMood: StateFlow<Tube.UpMood?>
    val moodLoading: StateFlow<Boolean>
    val moodStatus: StateFlow<MoodStatus?>
    fun setQueueMood(mood: Tube.UpMood)
    fun setAvoidCoversAndAi(on: Boolean)
    fun toggleAvoidCoversAndAi()
    fun play(songs: List<Song>, index: Int)
    fun toggle()
    fun next()
    fun previous()
    fun seek(ms: Long)
    /** What's queued and where (for "continue here" on the other devices). */
    fun queue(): List<Song>
    /** When play was last pressed here (sync: a stop asked for before it passed over). */
    val resumedAt: Long
    fun pause()
    /** The rest of the queue shuffled (or put back in its order). */
    fun shuffle()
    /** Repeat: off, the whole queue, this song, in turn. */
    fun repeat()
    /** Stopped: nothing playing, the queue let go. */
    fun stop()
    /** A song put after the one playing. */
    fun playNext(s: Song)
    /** A song put at the queue's end. */
    fun add(s: Song)
    /** Multiple songs inserted right after the playing song (`next = true`) or appended to the queue's end. */
    fun addAll(songs: List<Song>, next: Boolean = false)
    /** The queue's song at `from` moved to `to`, the one playing kept playing. */
    fun move(from: Int, to: Int)
    /** Moves song at `i` directly after the currently playing track. */
    fun moveToNext(i: Int)
    /** Moves the selected queue positions directly after the currently playing track, preserving their order. */
    fun moveAllToNext(indices: Set<Int>)
    /** Removes all songs queued after the currently playing track. */
    fun clearUpcoming()
    /** Reorders upcoming songs for smoothest BPM & Camelot key flow from the current track. */
    fun reorderUpcomingByMix()
    /** The queue's song at `i` taken out (the one playing: on to the next). */
    fun remove(i: Int)
    /** Multiple queued songs at `indices` taken out together, keeping playback and AutoMix consistent. */
    fun removeAll(indices: Set<Int>)
    /** The queue's song at `i` played. */
    fun jump(i: Int)
    /** Radio: on, the queue's end brings more like it (YouTube's radio from its last songs); kept. */
    val radio: StateFlow<Boolean>
    fun radio(on: Boolean)
    /** Builds & plays a harmonically/BPM-matched AutoMix queue starting from [seed] using [pool] + library tracks. */
    fun playMixRadio(seed: Song, pool: List<Song> = emptyList())
    /** Instantaneous audio peak envelope (0..1) from the live audio tap for 1px waveform meters. */
    fun audioLevel(): Float
    /** Silent from now on (pictures of the screens taken while it plays). */
    fun quiet()
    /** Fade down smoothly over 10 seconds and pause (sleep timer). */
    suspend fun sleepFadeOut()
}
