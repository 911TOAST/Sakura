// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.overlay

import android.content.Context
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.ImageButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textview.MaterialTextView
import org.yuzu.yuzu_emu.R
import org.yuzu.yuzu_emu.features.music.GameMusicPlayer

/**
 * Slim play-time music pill for the emulation overlay: folder pick, track title, play/pause,
 * skip. Owns nothing long-lived; all playback state lives in [GameMusicPlayer]. The folder
 * picker is provided by the fragment via [onPickFolder], since only it can hold the
 * ActivityResultLauncher.
 */
class MusicPillView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : MaterialCardView(context, attrs, defStyle) {

    var onPickFolder: (() -> Unit)? = null

    /** Opens a YouTube Music search dialog; hosted by the fragment for its lifecycle scope. */
    var onSearch: (() -> Unit)? = null

    private val titleView: MaterialTextView
    private val playPause: ImageButton

    init {
        LayoutInflater.from(context).inflate(R.layout.view_music_pill, this, true)
        titleView = findViewById(R.id.music_title)
        playPause = findViewById(R.id.music_play_pause)

        findViewById<ImageButton>(R.id.music_search).setOnClickListener { onSearch?.invoke() }
        findViewById<ImageButton>(R.id.music_folder).setOnClickListener { onPickFolder?.invoke() }
        findViewById<ImageButton>(R.id.music_previous).setOnClickListener {
            GameMusicPlayer.skip(context, forward = false)
        }
        findViewById<ImageButton>(R.id.music_next).setOnClickListener {
            GameMusicPlayer.skip(context, forward = true)
        }
        playPause.setOnClickListener { GameMusicPlayer.toggle(context) }

        // The player is a plain object, so the pill refreshes from its callback instead of a
        // LiveData flow: one lambda, no lifecycle wiring.
        GameMusicPlayer.onStateChanged = { post { refresh() } }
        refresh()
    }

    /** Syncs the pill with the player state. Cheap; only called on state changes. */
    fun refresh() {
        titleView.text = when {
            !GameMusicPlayer.hasTracks -> context.getString(R.string.music_no_folder)
            GameMusicPlayer.isPlaying -> GameMusicPlayer.currentTitle
            else -> context.getString(R.string.music_paused)
        }
        playPause.setImageResource(
            if (GameMusicPlayer.isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        )
    }
}
