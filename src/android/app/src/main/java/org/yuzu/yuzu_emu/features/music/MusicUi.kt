// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.yuzu.yuzu_emu.R

/**
 * A single ticking counter every player composable reads, so the seek bar and transport refresh
 * without each screen subscribing to [GameMusicPlayer] on its own. Returns a [State] because the
 * caller must read it in its own composition scope for recomposition to propagate.
 */
@Composable
internal fun rememberPlayerTick(): State<Int> {
    val tick = remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val listener: () -> Unit = { tick.intValue++ }
        GameMusicPlayer.addListener(listener)
        onDispose { GameMusicPlayer.removeListener(listener) }
    }
    // Poll while something plays so the position advances between player callbacks.
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            if (GameMusicPlayer.isPlaying) tick.intValue++
        }
    }
    return tick
}

/**
 * The big "now playing" card: track title, source, seek bar and transport. Shared by the full
 * [MusicActivity] screen and the in-game [MusicSheet] so both stay in sync.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MusicNowPlayingCard(tick: Int, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val hasTrack = GameMusicPlayer.hasTracks
    val title = when {
        !hasTrack -> stringResource(R.string.music_nothing_playing)
        GameMusicPlayer.isLoading -> stringResource(R.string.music_loading)
        else -> GameMusicPlayer.currentTitle ?: stringResource(R.string.music_nothing_playing)
    }
    val sourceRes = when (GameMusicPlayer.currentFromYoutube) {
        true -> R.string.music_from_youtube
        false -> R.string.music_from_folder
        null -> R.string.music_no_folder
    }
    val sourceName = stringResource(sourceRes)
    val artist = GameMusicPlayer.currentArtist
    val subtitle = if (artist != null) "$artist • $sourceName" else sourceName

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Box(
            Modifier.background(
                Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer
                    )
                )
            )
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        modifier = Modifier.size(60.dp)
                    ) {
                        val artworkUrl = GameMusicPlayer.currentArtworkUrl
                        if (artworkUrl != null) {
                            TrackArtwork(
                                url = artworkUrl,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painterResource(R.drawable.ic_m3_music_note),
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.music_now_playing).uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                val duration = GameMusicPlayer.durationMs
                val position = GameMusicPlayer.positionMs
                var dragging by remember { mutableStateOf(false) }
                var dragPosition by remember { mutableIntStateOf(0) }
                val shown = if (dragging) dragPosition else position

                if (hasTrack && duration > 0) {
                    Slider(
                        value = shown.toFloat() / duration,
                        onValueChange = {
                            dragging = true
                            dragPosition = (it * duration).toInt()
                        },
                        onValueChangeFinished = {
                            GameMusicPlayer.seekTo(dragPosition)
                            dragging = false
                        }
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            formatTime(shown),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            formatTime(duration),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .background(MaterialTheme.colorScheme.outlineVariant)
                    )
                    Spacer(Modifier.height(10.dp))
                }

                Spacer(Modifier.height(8.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FilledTonalIconButton(
                        onClick = { GameMusicPlayer.skip(context, forward = false) },
                        enabled = hasTrack,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_m3_skip_previous),
                            contentDescription = stringResource(R.string.music_previous)
                        )
                    }
                    Spacer(Modifier.width(20.dp))
                    FilledIconButton(
                        onClick = { GameMusicPlayer.toggle(context) },
                        enabled = hasTrack,
                        modifier = Modifier.size(72.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(
                            painterResource(
                                if (GameMusicPlayer.isPlaying) {
                                    R.drawable.ic_pause
                                } else {
                                    R.drawable.ic_play
                                }
                            ),
                            contentDescription = stringResource(R.string.music_play_pause),
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                    Spacer(Modifier.width(20.dp))
                    FilledTonalIconButton(
                        onClick = { GameMusicPlayer.skip(context, forward = true) },
                        enabled = hasTrack,
                        modifier = Modifier.size(52.dp)
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_m3_skip_next),
                            contentDescription = stringResource(R.string.music_next)
                        )
                    }
                }
            }
        }
    }
}

/** The queue tab: header actions, then one row per track. */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MusicQueuePane(
    tick: Int,
    modifier: Modifier = Modifier,
    onPickFolder: () -> Unit
) {
    val context = LocalContext.current
    val queue = GameMusicPlayer.queue
    val playingIndex = GameMusicPlayer.currentIndex

    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.music_track_count, queue.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            if (queue.isNotEmpty()) {
                TextButton(onClick = { GameMusicPlayer.clearQueue() }) {
                    Text(stringResource(R.string.music_clear_queue))
                }
            }
            FilledTonalButton(onClick = onPickFolder) {
                Icon(
                    painterResource(R.drawable.ic_m3_folder_open),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.music_folder))
            }
        }

        if (queue.isEmpty()) {
            MusicEmptyState(
                iconRes = R.drawable.ic_m3_music_note,
                title = stringResource(R.string.music_queue_empty),
                body = stringResource(R.string.music_queue_empty_body)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                itemsIndexed(
                    queue,
                    key = { index, track -> "$index-${track.uri}-${track.title}" }
                ) { index, track ->
                    val sourceName = stringResource(
                        if (track.fromYoutube) {
                            R.string.music_from_youtube
                        } else {
                            R.string.music_from_folder
                        }
                    )
                    QueueRow(
                        number = index + 1,
                        title = track.title,
                        subtitle = track.artist?.let { "$it • $sourceName" } ?: sourceName,
                        artworkUrl = track.artworkUrl,
                        playing = index == playingIndex,
                        onClick = { GameMusicPlayer.playAt(context, index) },
                        onRemove = { GameMusicPlayer.remove(context, index) }
                    )
                }
            }
        }
    }
}

/** The search tab: YouTube Music lookup and results, tap to play. */
@Composable
internal fun MusicSearchPane(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var resolvingUrl by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf(listOf<YoutubeMusicSource.Track>()) }
    var searched by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun runSearch() {
        val q = query.trim()
        if (q.isEmpty() || searching) return
        scope.launch {
            searching = true
            failed = false
            results = YoutubeMusicSource.search(q)
            searched = true
            searching = false
        }
    }

    fun playTrack(track: YoutubeMusicSource.Track) {
        if (resolving) return
        scope.launch {
            resolving = true
            resolvingUrl = track.watchUrl
            val played = GameMusicPlayer.playYoutubeTrack(track, context)
            failed = !played
            resolving = false
            resolvingUrl = null
        }
    }

    Column(modifier) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                placeholder = { Text(stringResource(R.string.music_search_hint)) },
                leadingIcon = {
                    Icon(
                        painterResource(R.drawable.ic_m3_search),
                        contentDescription = null
                    )
                },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = {
                            query = ""
                            results = emptyList()
                            searched = false
                            failed = false
                        }) {
                            Icon(
                                painterResource(R.drawable.ic_m3_close),
                                contentDescription = null
                            )
                        }
                    }
                },
                keyboardActions = KeyboardActions(onSearch = { runSearch() }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search)
            )
            Spacer(Modifier.width(8.dp))
            FilledIconButton(
                onClick = { runSearch() },
                enabled = query.isNotBlank() && !searching
            ) {
                if (searching) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Icon(
                        painterResource(R.drawable.ic_m3_search),
                        contentDescription = stringResource(R.string.music_search)
                    )
                }
            }
        }

        when {
            searching -> LoadingRow(stringResource(R.string.music_searching))
            failed && results.isEmpty() -> MusicEmptyState(
                iconRes = R.drawable.ic_m3_warning,
                title = stringResource(R.string.music_stream_error),
                body = stringResource(R.string.music_stream_error_body)
            )
            results.isNotEmpty() -> LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (failed) {
                    item {
                        Text(
                            text = stringResource(R.string.music_stream_error_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }
                itemsIndexed(
                    results,
                    key = { index, track -> "$index-${track.watchUrl}" }
                ) { _, track ->
                    SearchResultRow(
                        title = track.title,
                        subtitle = track.uploader,
                        artworkUrl = track.thumbnailUrl,
                        loading = resolvingUrl == track.watchUrl,
                        onClick = { playTrack(track) }
                    )
                }
            }
            searched && results.isEmpty() -> MusicEmptyState(
                iconRes = R.drawable.ic_m3_search,
                title = stringResource(R.string.music_no_results),
                body = stringResource(R.string.music_search_prompt)
            )
            else -> MusicEmptyState(
                iconRes = R.drawable.ic_m3_music_note,
                title = stringResource(R.string.music_search_title),
                body = stringResource(R.string.music_search_prompt)
            )
        }
    }
}

/** Album art pulled from YouTube Music, cropped to fill whatever square it is given. */
@Composable
private fun TrackArtwork(url: String, modifier: Modifier = Modifier) {
    AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

@Composable
private fun LoadingRow(label: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun MusicEmptyState(iconRes: Int, title: String, body: String) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
            modifier = Modifier.size(48.dp)
        )
        Spacer(Modifier.height(12.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(4.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun QueueRow(
    number: Int,
    title: String,
    subtitle: String,
    playing: Boolean,
    artworkUrl: String? = null,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = if (artworkUrl != null) {
                RoundedCornerShape(12.dp)
            } else {
                CircleShape
            },
            color = if (playing) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    artworkUrl != null -> TrackArtwork(
                        url = artworkUrl,
                        modifier = Modifier.fillMaxSize()
                    )
                    playing -> Icon(
                        painterResource(R.drawable.ic_m3_music_note),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                    else -> Text(
                        number.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (playing) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        IconButton(onClick = onRemove) {
            Icon(
                painterResource(R.drawable.ic_m3_close),
                contentDescription = stringResource(R.string.music_remove),
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SearchResultRow(
    title: String,
    subtitle: String,
    loading: Boolean,
    artworkUrl: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !loading, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(
            shape = if (artworkUrl != null) {
                RoundedCornerShape(12.dp)
            } else {
                CircleShape
            },
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.size(40.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                when {
                    loading -> CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    artworkUrl != null -> TrackArtwork(
                        url = artworkUrl,
                        modifier = Modifier.fillMaxSize()
                    )
                    else -> Icon(
                        painterResource(R.drawable.ic_play),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

internal fun formatTime(ms: Int): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
