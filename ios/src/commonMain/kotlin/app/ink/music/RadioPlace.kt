package app.ink.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** radio: ink radio's stations as dithered sleeves, each with its city and what's on air, the playing one lit. */
@Composable
fun RadioPlace(top: Dp, foot: Dp) {
    val now by Sound.now.collectAsState()
    val stations = remember { Radio.stations() }
    val onAir by produceState(emptyMap<String, Curation.Aired>()) {
        while (true) { value = Here.off { Curation.onAir() }.associateBy { "s" + it.station }; delay(60_000) }
    }
    LazyVerticalGrid(
        GridCells.Adaptive(154.dp),
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = top, bottom = foot),
        horizontalArrangement = Arrangement.spacedBy(18.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        items(stations, key = { it.song.id }) { st ->
            val on = now?.song?.id == st.song.id
            val moving = on && now?.playing == true
            val aired = onAir[st.song.id]
            val sub = when {
                aired != null -> "${aired.title} — ${aired.artist}"
                else -> listOf(st.city, st.genre.substringBefore(",")).filter { it.isNotEmpty() }.joinToString(" · ")
            }
            Column(
                Modifier.fillMaxWidth()
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = felt { Sound.play(listOf(st.song), 0) }),
            ) {
                StationCover(st.song, Modifier.fillMaxWidth().aspectRatio(1f), moving = moving)
                Spacer(Modifier.height(8.dp))
                BasicText(
                    st.song.title.uppercase(),
                    style = headline(15.sp, if (on || now == null) Ink.ink else Ink.ink.copy(alpha = 0.9f)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    if (on) "playing · $sub".lowercase() else sub.lowercase(),
                    style = pixel(12.sp, if (on) Ink.ink else Ink.mid),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
