// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material3.rememberTopAppBarState
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.ui.theme.SakuraActivity
import org.yuzu.yuzu_emu.ui.theme.SuyuM3Theme

/**
 * Play-time music, in the home menu instead of over the game: a SimpMusic-style Material 3
 * screen with YouTube Music search, a queue, and a full transport (seek included) for a
 * user-picked folder of local tunes. Playback itself lives in [GameMusicPlayer] and keeps
 * running over emulation; this screen only controls it.
 */
class MusicActivity : SakuraActivity() {
    private val folderPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                lifecycleScope.launch {
                    GameMusicPlayer.setFolder(this@MusicActivity, uri)
                    GameMusicPlayer.play(this@MusicActivity)
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            SuyuM3Theme {
                MusicScreen(onPickFolder = { folderPicker.launch(null) })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicScreen(onPickFolder: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // One counter bumped on every player-state change keeps all reads fresh without a flow.
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        GameMusicPlayer.onStateChanged = { tick++ }
    }

    var query by remember { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf(listOf<YoutubeMusicSource.Track>()) }
    var searched by remember { mutableStateOf(false) }

    fun runSearch() {
        val q = query.trim()
        if (q.isEmpty() || searching) return
        scope.launch {
            searching = true
            results = YoutubeMusicSource.search(q)
            searched = true
            searching = false
        }
    }

    fun playTrack(track: YoutubeMusicSource.Track) {
        if (resolving) return
        scope.launch {
            resolving = true
            GameMusicPlayer.playYoutubeTrack(track, context)
            resolving = false
        }
    }

    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(rememberTopAppBarState())
    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.play_music_title)) },
                navigationIcon = {
                    IconButton(onClick = { (context as? MusicActivity)?.finish() }) {
                        Icon(
                            painterResource(R.drawable.ic_m3_arrow_back),
                            contentDescription = stringResource(R.string.back)
                        )
                    }
                },
                scrollBehavior = scrollBehavior,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { padding ->
        // Poll the transport position while something plays so the seek bar moves.
        LaunchedEffect(tick, GameMusicPlayer.isPlaying) {
            while (GameMusicPlayer.isPlaying) {
                tick++
                kotlinx.coroutines.delay(500)
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { NowPlayingCard(tick) }

            item {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.music_search_hint)) },
                    trailingIcon = {
                        when {
                            searching || resolving -> CircularProgressIndicator(
                                Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                            query.isNotEmpty() -> IconButton(onClick = {
                                query = ""
                                results = emptyList()
                                searched = false
                            }) {
                                Icon(
                                    painterResource(R.drawable.ic_m3_close),
                                    contentDescription = null
                                )
                            }
                            else -> IconButton(onClick = { runSearch() }) {
                                Icon(
                                    painterResource(R.drawable.ic_m3_search),
                                    contentDescription = stringResource(R.string.music_search)
                                )
                            }
                        }
                    },
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onSearch = { runSearch() }
                    ),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search
                    )
                )
            }

            when {
                searching -> item {
                    Text(
                        stringResource(R.string.music_searching),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                searched && results.isEmpty() -> item {
                    Text(
                        stringResource(R.string.music_no_results),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                results.isNotEmpty() -> {
                    item {
                        Text(
                            stringResource(R.string.music_results_title),
                            style = MaterialTheme.typography.titleMedium
                        )
                    }
                    itemsIndexed(results, key = { i, t -> "result$i-${t.watchUrl}" }) { _, track ->
                        TrackRow(
                            title = track.title,
                            subtitle = track.uploader,
                            onClick = { playTrack(track) }
                        )
                    }
                }
            }

            item {
                val queue = GameMusicPlayer.queue
                val playingIndex = GameMusicPlayer.currentIndex
                Text(
                    stringResource(R.string.music_queue),
                    style = MaterialTheme.typography.titleMedium
                )
                if (queue.isEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = onPickFolder) {
                        Text(stringResource(R.string.music_pick_folder))
                    }
                } else {
                    Spacer(Modifier.height(4.dp))
                    queue.forEachIndexed { index, track ->
                        TrackRow(
                            title = track.title,
                            subtitle = if (track.fromYoutube) {
                                stringResource(R.string.music_from_youtube)
                            } else {
                                stringResource(R.string.music_from_folder)
                            },
                            selected = index == playingIndex,
                            onClick = { GameMusicPlayer.playAt(context, index) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NowPlayingCard(tick: Int) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            val context = LocalContext.current
            val hasTrack = GameMusicPlayer.hasTracks
            val title = when {
                !hasTrack -> stringResource(R.string.music_no_folder)
                GameMusicPlayer.isLoading -> stringResource(R.string.music_loading)
                else -> GameMusicPlayer.currentTitle
                    ?: stringResource(R.string.music_no_folder)
            }
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(12.dp))

            val duration = GameMusicPlayer.durationMs
            val position = GameMusicPlayer.positionMs
            if (hasTrack && duration > 0) {
                var dragging by remember { mutableStateOf(false) }
                var dragPosition by remember { mutableIntStateOf(0) }
                val shown = if (dragging) dragPosition else position
                Slider(
                    value = if (duration > 0) shown.toFloat() / duration else 0f,
                    onValueChange = {
                        dragging = true
                        dragPosition = (it * duration).toInt()
                    },
                    onValueChangeFinished = {
                        GameMusicPlayer.seekTo(dragPosition)
                        dragging = false
                    }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatTime(shown), style = MaterialTheme.typography.labelSmall)
                    Text(formatTime(duration), style = MaterialTheme.typography.labelSmall)
                }
            } else {
                LinearPlaceholder()
            }

            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { GameMusicPlayer.skip(context, forward = false) },
                    enabled = hasTrack
                ) {
                    Icon(
                        painterResource(R.drawable.ic_m3_skip_previous),
                        contentDescription = stringResource(R.string.music_previous)
                    )
                }
                Spacer(Modifier.size(8.dp))
                FilledIconButton(
                    onClick = { GameMusicPlayer.toggle(context) },
                    enabled = hasTrack,
                    modifier = Modifier.size(64.dp),
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.primary
                    )
                ) {
                    Icon(
                        painterResource(
                            if (GameMusicPlayer.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
                        ),
                        contentDescription = stringResource(R.string.music_play_pause),
                        modifier = Modifier.size(32.dp),
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
                Spacer(Modifier.size(8.dp))
                IconButton(
                    onClick = { GameMusicPlayer.skip(context, forward = true) },
                    enabled = hasTrack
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

@Composable
private fun LinearPlaceholder() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}

@Composable
private fun TrackRow(
    title: String,
    subtitle: String,
    selected: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurface,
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

private fun formatTime(ms: Int): String {
    val totalSeconds = ms / 1000
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}
