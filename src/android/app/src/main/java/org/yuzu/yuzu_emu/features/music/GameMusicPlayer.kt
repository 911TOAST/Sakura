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

    data class Track(
        val uri: Uri,
        val title: String,
        val fromYoutube: Boolean = false,
        val artist: String? = null,
        val artworkUrl: String? = null
    )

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

    private val listeners = mutableSetOf<() -> Unit>()

    /** Registers a state listener. Prefer this over [onStateChanged] when more than one UI exists. */
    fun addListener(listener: () -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: () -> Unit) {
        listeners -= listener
    }

    private fun notifyChanged() {
        onStateChanged?.invoke()
        listeners.toList().forEach { it() }
    }

    val isPlaying: Boolean
        get() = player?.isPlaying == true

    val hasTracks: Boolean
        get() = playlist.isNotEmpty()

    val isLoading: Boolean
        get() = preparing

    val currentTitle: String?
        get() = playlist.getOrNull(currentTrack)?.title

    /** The current track's artist, when known (YouTube Music tracks carry one). */
    val currentArtist: String?
        get() = playlist.getOrNull(currentTrack)?.artist

    /** Album-art URL of the current track, when it came from YouTube Music. */
    val currentArtworkUrl: String?
        get() = playlist.getOrNull(currentTrack)?.artworkUrl

    /** True when the current track came from YouTube Music, false for a local file, null if idle. */
    val currentFromYoutube: Boolean?
        get() = playlist.getOrNull(currentTrack)?.fromYoutube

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
        if (playlist.isEmpty()) {
            release()
        } else {
            // Restart from the new folder's first track instead of leaving the old stream going.
            startTrack(context, autoPlay = true)
        }
    }

    /** Appends a resolved YouTube Music track to the queue and jumps to it. */
    suspend fun playYoutubeTrack(track: YoutubeMusicSource.Track, context: Context): Boolean {
        val streamUrl = YoutubeMusicSource.resolveAudioStream(track.watchUrl) ?: return false
        playlist.add(
            Track(
                uri = Uri.parse(streamUrl),
                title = track.title,
                fromYoutube = true,
                artist = track.uploader,
                artworkUrl = track.thumbnailUrl
            )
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
            notifyChanged()
        }
    }

    fun pause() {
        pendingPlay = false
        player?.takeIf { it.isPlaying }?.pause()
        notifyChanged()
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
            notifyChanged()
        }
    }

    fun skip(context: Context, forward: Boolean = true) {
        if (playlist.isEmpty()) return
        // Keep the pause state across the skip: skipping while paused must not start playback.
        val wasPlaying = isPlaying || (preparing && pendingPlay)
        currentTrack = (currentTrack + if (forward) 1 else -1).mod(playlist.size)
        startTrack(context, autoPlay = wasPlaying)
    }

    /** Jumps straight to a queue entry. Tapping a track always starts it, like any player. */
    fun playAt(context: Context, index: Int) {
        if (index !in playlist.indices) return
        currentTrack = index
        startTrack(context, autoPlay = true)
    }

    /** Removes one entry. Removing the playing track continues with the next one. */
    fun remove(context: Context, index: Int) {
        if (index !in playlist.indices) return
        val wasPlaying = isPlaying || (preparing && pendingPlay)
        playlist.removeAt(index)
        if (playlist.isEmpty()) {
            currentTrack = 0
            release()
            return
        }
        when {
            index < currentTrack -> currentTrack--
            index == currentTrack -> {
                if (currentTrack >= playlist.size) currentTrack = 0
                startTrack(context, autoPlay = wasPlaying)
                return
            }
        }
        notifyChanged()
    }

    /** Empties the queue and stops playback. */
    fun clearQueue() {
        playlist.clear()
        currentTrack = 0
        release()
    }

    private fun startTrack(context: Context, autoPlay: Boolean = true) {
        val track = playlist.getOrNull(currentTrack)
        preparing = false
        pendingPlay = autoPlay
        player?.release()
        player = null
        if (track == null) {
            notifyChanged()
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
                notifyChanged()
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
        notifyChanged()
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
            notifyChanged()
            return
        }
        skip(context)
    }

    /** Releases the player. The queue survives; play() rebuilds the player. */
    fun release() {
        player?.release()
        player = null
        preparing = false
        notifyChanged()
    }
}
