// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.ui.theme.SuyuM3Theme
import org.yuzu.yuzu_emu.utils.ArtworkColors

private const val MUSIC_SHEET_TAG = "sakura_music_sheet"
private const val TAB_QUEUE = 0
private const val TAB_SEARCH = 1

/**
 * Opens the music controls over the running emulator as a bottom sheet, without leaving the game.
 * Hosted in the activity's own content view (like the tweaks sheet) so the emulator surface keeps
 * rendering underneath and playback never stops.
 */
fun showMusicSheet(activity: ComponentActivity, onPickFolder: () -> Unit) {
    val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
    // One sheet at a time: a second tap on the menu entry just reuses the open one.
    if (root.findViewWithTag<View>(MUSIC_SHEET_TAG) != null) return

    val sheet = ComposeView(activity)
    sheet.tag = MUSIC_SHEET_TAG
    sheet.setViewTreeLifecycleOwner(activity)
    sheet.setViewTreeSavedStateRegistryOwner(activity)
    root.addView(sheet, FrameLayout.LayoutParams(-1, -1))
    sheet.setContent {
        val artworkSeed by ArtworkColors.seed.collectAsState()
        SuyuM3Theme(artworkSeed = artworkSeed) {
            MusicSheet(
                onPickFolder = onPickFolder,
                onDismiss = { root.removeView(sheet) }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MusicSheet(onPickFolder: () -> Unit, onDismiss: () -> Unit) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tick by rememberPlayerTick()
    var tab by remember {
        mutableIntStateOf(if (GameMusicPlayer.hasTracks) TAB_QUEUE else TAB_SEARCH)
    }

    BackHandler { onDismiss() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.85f)
        ) {
            Text(
                text = stringResource(R.string.play_music_title),
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
            )
            MusicNowPlayingCard(
                tick = tick,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
            TabRow(
                selectedTabIndex = tab,
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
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
