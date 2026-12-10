package app.ink.music

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Sleep timer (matching Desktop Sleep.kt): pauses after N minutes (fading down smoothly) or at the end of the song.
 */
object Sleep {
    const val END_OF_SONG = -1L
    val CHOICES = listOf(15, 30, 45, 60, 90)
    val at = MutableStateFlow(0L)
    private var job: Job? = null

    fun set(minutes: Int?) {
        job?.cancel()
        at.value = 0L
        if (minutes == null) return
        if (minutes == 0) {
            at.value = END_OF_SONG
            job = Here.work.launch {
                val was = Sound.now.value?.let { it.song.id to it.index }
                Sound.now.map { it?.let { n -> n.song.id to n.index } }.distinctUntilChanged().drop(1).first { it != was }
                if (Sound.now.value?.playing == true) Sound.pause()
                Sound.seek(0)
                at.value = 0L
            }
            return
        }
        at.value = nowMs() + minutes * 60_000L
        job = Here.work.launch {
            delay((minutes * 60_000L - 10_000L).coerceAtLeast(0L))
            Sound.sleepFadeOut()
            at.value = 0L
        }
    }

    fun next() = when (val a = at.value) {
        0L -> set(15)
        END_OF_SONG -> set(null)
        else -> when (((a - nowMs()) / 60_000L).toInt()) {
            in 0..14 -> set(30)
            in 15..29 -> set(60)
            else -> set(0)
        }
    }

    fun said(now: Long = nowMs()): String = when (val a = at.value) {
        0L -> "sleep"
        END_OF_SONG -> "sleep · song's end"
        else -> "sleep · ${((a - now + 59_999L) / 60_000L).coerceAtLeast(1)} min"
    }
}
