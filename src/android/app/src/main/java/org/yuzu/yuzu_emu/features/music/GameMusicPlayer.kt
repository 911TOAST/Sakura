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
 * Playback is driven from the Music screen in the home menu, not from an overlay: it keeps
 * playing over the game and is controlled there. Deliberately lightweight: a single
 * [MediaPlayer] prepared asynchronously (never on the caller's thread), no foreground service,
 * no notification. Playback lives as long as the process does; the picked folder is remembered.
 */
object GameMusicPlayer {
    private const val PREF_MUSIC_FOLDER = "PlayMusicFolderUri"

    data class Track(val uri: Uri, val title: String, val fromYoutube: Boolean = false)

    private var player: MediaPlayer? = null
    private val playlist = mutableListOf<Track>()
    private var currentTrack = 0

    /** True between startTrack() and the prepared callback: the track is still loading. */
    @Volatile
    private var preparing = false

    /** Playback requested for the track being prepared but not yet applied. */
    @Volatile
    private var pendingPlay = true

    /** Consecutive failed tracks; reset on any successful prepare. */
    private var consecutiveErrors = 0

    var onStateChanged: (() -> Unit)? = null

    val isPlaying: Boolean
        get() = player?.isPlaying == true

    val hasTracks: Boolean
        get() = playlist.isNotEmpty()

    val isLoading: Boolean
        get() = preparing

    val currentTitle: String?
        get() = playlist.getOrNull(currentTrack)?.title

    val queue: List<Track>
        get() = playlist.toList()

    val currentIndex: Int
        get() = currentTrack

    /** Duration of the current track in ms; 0 while unknown (still preparing). */
    val durationMs: Int
        get() = if (preparing) 0 else player?.duration?.takeIf { it > 0 } ?: 0

    /** Elapsed position of the current track in ms; 0 while preparing. */
    val positionMs: Int
        get() = if (preparing) 0 else player?.currentPosition ?: 0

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

    /** Appends a resolved YouTube Music track to the queue and jumps to it. */
    suspend fun playYoutubeTrack(track: YoutubeMusicSource.Track, context: Context): Boolean {
        val streamUrl = YoutubeMusicSource.resolveAudioStream(track.watchUrl) ?: return false
        playlist.add(
            Track(Uri.parse(streamUrl), "${track.title} — ${track.uploader}", fromYoutube = true)
        )
        // Play the freshly added track right away.
        currentTrack = playlist.size - 1
        startTrack(context)
        return true
    }

    /** Starts (or resumes) playback. Safe to call with no folder or an empty playlist. */
    fun play(context: Context) {
        if (playlist.isEmpty()) return
        if (player?.isPlaying == true) return
        if (player == null) {
            startTrack(context)
        } else if (preparing) {
            pendingPlay = true
        } else {
            player?.start()
            onStateChanged?.invoke()
        }
    }

    fun pause() {
        pendingPlay = false
        player?.takeIf { it.isPlaying }?.pause()
        onStateChanged?.invoke()
    }

    fun toggle(context: Context) {
        if (isPlaying) pause() else play(context)
    }

    /** Seeks within the current track. No-op while the track is still loading. */
    fun seekTo(positionMs: Int) {
        if (preparing) return
        val p = player ?: return
        if (p.duration > 0) {
            p.seekTo(positionMs.coerceIn(0, p.duration))
            onStateChanged?.invoke()
        }
    }

    fun skip(context: Context, forward: Boolean = true) {
        if (playlist.isEmpty()) return
        // Keep the pause state across the skip: skipping while paused must not start playback.
        val wasPlaying = isPlaying || (preparing && pendingPlay)
        currentTrack = (currentTrack + if (forward) 1 else -1).mod(playlist.size)
        startTrack(context, autoPlay = wasPlaying)
    }

    /** Jumps straight to a queue entry. */
    fun playAt(context: Context, index: Int) {
        if (index !in playlist.indices) return
        val wasPlaying = isPlaying || (preparing && pendingPlay)
        currentTrack = index
        startTrack(context, autoPlay = wasPlaying || playlist.size == 1 && !preparing)
    }

    private fun startTrack(context: Context, autoPlay: Boolean = true) {
        val track = playlist.getOrNull(currentTrack)
        preparing = false
        pendingPlay = autoPlay
        player?.release()
        player = null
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
                    fd?.close()
                    handleUnplayable(context)
                    return
                }
                p.setDataSource(fd.fileDescriptor)
                fd.close()
            }
            p.setOnPreparedListener { prepared ->
                preparing = false
                consecutiveErrors = 0
                if (pendingPlay) prepared.start()
                onStateChanged?.invoke()
            }
            p.setOnCompletionListener {
                skip(context, forward = true)
            }
            p.setOnErrorListener { _, _, _ ->
                handleUnplayable(context)
                true
            }
            preparing = true
            // prepareAsync keeps the caller's thread (usually the UI) free while the
            // demuxer opens the file or the network stream buffers.
            p.prepareAsync()
            player = p
        } catch (e: Exception) {
            Log.error("GameMusicPlayer: ${e.message}")
            player?.release()
            player = null
            preparing = false
            handleUnplayable(context)
            return
        }
        onStateChanged?.invoke()
    }

    /** The current track cannot be played: move on, but stop after a full lap of failures. */
    private fun handleUnplayable(context: Context) {
        consecutiveErrors++
        if (consecutiveErrors >= playlist.size) {
            Log.error("GameMusicPlayer: every track failed; stopping")
            preparing = false
            pendingPlay = false
            player?.release()
            player = null
            onStateChanged?.invoke()
            return
        }
        skip(context)
    }

    /** Releases the player. The queue survives; play() rebuilds the player. */
    fun release() {
        player?.release()
        player = null
        preparing = false
        onStateChanged?.invoke()
    }
}
