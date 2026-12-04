// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.ui.theme.SakuraActivity
import org.yuzu.yuzu_emu.ui.theme.SuyuM3Theme

/**
 * Play-time music, in the home menu instead of over the game: a Material 3 screen with a
 * now-playing card, YouTube Music search and a queue for a user-picked folder of local tunes.
 * Playback itself lives in [GameMusicPlayer] and keeps running over emulation; the same controls
 * are available in game through [MusicSheet].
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
    val tick by rememberPlayerTick()
    var tab by remember {
        mutableIntStateOf(if (GameMusicPlayer.hasTracks) TAB_QUEUE else TAB_SEARCH)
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
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            MusicNowPlayingCard(
                tick = tick,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
            TabRow(
                selectedTabIndex = tab,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Tab(
                    selected = tab == TAB_QUEUE,
                    onClick = { tab = TAB_QUEUE },
                    text = { Text(stringResource(R.string.music_tab_queue)) }
                )
                Tab(
                    selected = tab == TAB_SEARCH,
                    onClick = { tab = TAB_SEARCH },
                    text = { Text(stringResource(R.string.music_tab_search)) }
                )
            }
            when (tab) {
                TAB_SEARCH -> MusicSearchPane(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                )
                else -> MusicQueuePane(
                    tick = tick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    onPickFolder = onPickFolder
                )
            }
        }
    }
}

private const val TAB_QUEUE = 0
private const val TAB_SEARCH = 1
