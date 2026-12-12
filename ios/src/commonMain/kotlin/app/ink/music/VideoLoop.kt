package app.ink.music

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** A muted, looping video (Apple Music motion artwork .m3u8 or Spotify Canvas .mp4), paused when [playing] is false. */
@Composable
expect fun VideoLoop(
    url: String,
    playing: Boolean,
    alpha: Float = 1f,
    modifier: Modifier = Modifier,
    onReadyChange: (Boolean) -> Unit = {},
)
