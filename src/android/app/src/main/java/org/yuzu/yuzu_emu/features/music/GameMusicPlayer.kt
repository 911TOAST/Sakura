// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.yuzu.yuzu_emu.utils.Log

/**
 * Play-time music: a shuffled queue of tunes played on the MUSIC stream on top of the game's own
 * audio (no audio-focus request, nothing gets ducked). The queue mixes local files from a
 * user-picked folder and YouTube Music tracks resolved through [YoutubeMusicSource].
 *
 * Deliberately lightweight: a single [MediaPlayer], no foreground service, no notification, no
 * widget. Playback lives as long as the process does; the picked folder is remembered.
 */
object GameMusicPlayer {
    private const val PREF_MUSIC_FOLDER = "PlayMusicFolderUri"

    data class Track(val uri: Uri, val title: String, val fromYoutube: Boolean = false)

    private var player: MediaPlayer? = null
    private val playlist = mutableListOf<Track>()
    private var currentTrack = 0

    var onStateChanged: (() -> Unit)? = null

    val isPlaying: Boolean
        get() = player?.isPlaying == true

    val hasTracks: Boolean
        get() = playlist.isNotEmpty()

    val currentTitle: String?
        get() = playlist.getOrNull(currentTrack)?.title

    fun rememberedFolder(context: Context): Uri? =
        PreferenceManager.getDefaultSharedPreferences(context)
            .getString(PREF_MUSIC_FOLDER, null)?.let(Uri::parse)

    /** Rebuilds the shuffled local playlist from the folder; remote tracks stay in the queue. */
    suspend fun setFolder(context: Context, folder: Uri) {
        PreferenceManager.getDefaultSharedPreferences(context)
            .edit { putString(PREF_MUSIC_FOLDER, folder.toString()) }
        val localTracks = withContext(Dispatchers.IO) {
            val dir = DocumentFile.fromTreeUri(context, folder)
            dir?.listFiles()
                ?.filter { it.isFile && it.type?.startsWith("audio/") == true }
                ?.map { Track(it.uri, it.name ?: it.uri.lastPathSegment.orEmpty()) }
                .orEmpty()
                .shuffled()
        }
        playlist.removeAll { !it.fromYoutube }
        playlist.addAll(0, localTracks)
        currentTrack = 0
        Log.info("GameMusicPlayer: ${playlist.size} tracks")
        onStateChanged?.invoke()
    }

    /** Appends resolved YouTube Music tracks to the end of the queue and jumps to the first. */
    suspend fun playYoutubeTrack(track: YoutubeMusicSource.Track, context: Context): Boolean {
        val streamUrl = YoutubeMusicSource.resolveAudioStream(track.watchUrl) ?: return false
        playlist.add(
            Track(Uri.parse(streamUrl), "${track.title} — ${track.uploader}", fromYoutube = true)
        )
        // Play the freshly added track right away.
        currentTrack = playlist.size - 1
        player?.release()
        player = null
        startTrack(context)
        return true
    }

    /** Starts (or resumes) playback. Safe to call with no folder or an empty playlist. */
    fun play(context: Context) {
        if (playlist.isEmpty()) return
        if (player?.isPlaying == true) return
        if (player == null) {
            startTrack(context)
        } else {
            player?.start()
            onStateChanged?.invoke()
        }
    }

    fun pause() {
        player?.takeIf { it.isPlaying }?.pause()
        onStateChanged?.invoke()
    }

    fun toggle(context: Context) {
        if (isPlaying) pause() else play(context)
    }

    fun skip(context: Context, forward: Boolean = true) {
        if (playlist.isEmpty()) return
        // Keep the pause state across the skip: skipping while paused must not start playback.
        val wasPlaying = isPlaying
        currentTrack = (currentTrack + if (forward) 1 else -1).mod(playlist.size)
        player?.release()
        player = null
        startTrack(context, autoPlay = wasPlaying)
    }

    private fun startTrack(context: Context, autoPlay: Boolean = true) {
        val track = playlist.getOrNull(currentTrack)
        if (track == null) {
            onStateChanged?.invoke()
            return
        }
        try {
            val p = MediaPlayer()
            p.setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            if (track.fromYoutube) {
                p.setDataSource(context, track.uri)
            } else {
                val fd = context.contentResolver.openFileDescriptor(track.uri, "r")
                if (fd == null) {
                    // Track vanished between scan and play: hop to the next one.
                    p.release()
                    skip(context)
                    return
                }
                p.setDataSource(fd.fileDescriptor)
                fd.close()
            }
            p.setOnCompletionListener {
                skip(context, forward = true)
            }
            p.setOnErrorListener { _, _, _ ->
                skip(context, forward = true)
                true
            }
            p.prepare()
            if (autoPlay) p.start()
            player = p
        } catch (e: Exception) {
            Log.error("GameMusicPlayer: ${e.message}")
            player?.release()
            player = null
        }
        onStateChanged?.invoke()
    }

    /** Releases the player. The queue survives; play() rebuilds the player. */
    fun release() {
        player?.release()
        player = null
        onStateChanged?.invoke()
    }
}
