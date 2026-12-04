// SPDX-FileCopyrightText: Copyright 2026 suyu Emulator Project
// SPDX-License-Identifier: GPL-3.0-or-later

package org.yuzu.yuzu_emu.features.music

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.yuzu.yuzu_emu.utils.Log

/**
 * YouTube Music stream resolution on top of [NewPipeExtractor] (GPLv3, by TeamNewPipe — credited
 * here and in the About screen). This is the same extraction library family ArchiveTune builds
 * on, but taken from upstream rather than copied from any fork, per that project's no-AI policy.
 *
 * No credentials, no downloads, no bypassing of any protection: search + resolve a public audio
 * stream URL, exactly like any third-party client. Parsing runs on IO; the caller decides what
 * plays it.
 */
object YoutubeMusicSource {
    private val client = OkHttpClient.Builder().build()

    @Volatile
    private var initialized = false

    private fun ensureInit() {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            NewPipe.init(object : Downloader() {
                override fun execute(request: Request): Response {
                    val builder = okhttp3.Request.Builder().url(request.url())
                    request.headers().forEach { (name, values) ->
                        values.firstOrNull()?.let { builder.header(name, it) }
                    }
                    val body = request.dataToSend()
                    when (request.httpMethod().uppercase()) {
                        "POST" -> builder.post(
                            (body ?: ByteArray(0))
                                .toRequestBody("application/json".toMediaTypeOrNull())
                        )
                        "HEAD" -> builder.head()
                        else -> builder.get()
                    }
                    client.newCall(builder.build()).execute().use { response ->
                        val responseBody = response.body?.string().orEmpty()
                        val headers = response.headers.toMultimap()
                        return Response(
                            response.code,
                            response.message,
                            headers,
                            responseBody,
                            response.request.url.toString()
                        )
                    }
                }
            })
            initialized = true
        }
    }

    data class Track(
        val title: String,
        val uploader: String,
        val watchUrl: String,
        val durationSeconds: Long,
        val thumbnailUrl: String? = null
    )

    /** YouTube Music song search. Titles are "title — uploader" ready for a compact list. */
    suspend fun search(query: String): List<Track> = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            val service = ServiceList.YouTube
            val handler = service.searchQHFactory.fromQuery(
                query,
                listOf(org.schabi.newpipe.extractor.services.youtube.linkHandler
                    .YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
                ""
            )
            val info = SearchInfo.getInfo(service, handler)
            info.relatedItems
                .filterIsInstance<StreamInfoItem>()
                .map {
                    Track(
                        title = it.name.orEmpty(),
                        uploader = it.uploaderName.orEmpty(),
                        watchUrl = it.url,
                        durationSeconds = it.duration,
                        thumbnailUrl = it.thumbnails
                            .maxByOrNull { image -> image.height }
                            ?.url
                    )
                }
        } catch (e: Exception) {
            Log.error("YoutubeMusicSource search: ${e.message}")
            emptyList()
        }
    }

    /** Resolves the best audio-only stream URL for a track. Null when none is reachable. */
    suspend fun resolveAudioStream(watchUrl: String): String? = withContext(Dispatchers.IO) {
        ensureInit()
        try {
            val info = StreamInfo.getInfo(ServiceList.YouTube, watchUrl)
            info.audioStreams
                .maxByOrNull { it.bitrate }
                ?.content
        } catch (e: Exception) {
            Log.error("YoutubeMusicSource resolve: ${e.message}")
            null
        }
    }
}
