package com.xcgcode.pptv.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@OptIn(UnstableApi::class)
class TvPlayerController(
    context: Context,
    private val scope: CoroutineScope,
    private val onReady: (width: Int, height: Int) -> Unit,
    private val onBuffering: () -> Unit,
    private val onStreamError: (reason: String) -> Unit,
    private val onEnded: () -> Unit
) {
    private val currentHeaders = AtomicReference<Map<String, String>>(emptyMap())
    private var watchdogJob: Job? = null

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val dynamicDataSourceFactory = DataSource.Factory {
        val headers = buildMap {
            put("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36")
            putAll(currentHeaders.get())
        }
        OkHttpDataSource.Factory(okHttpClient)
            .setDefaultRequestProperties(headers)
            .createDataSource()
    }

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(dynamicDataSourceFactory))
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 1500,
                    /* maxBufferMs = */ 15000,
                    /* bufferForPlaybackMs = */ 800,
                    /* bufferForPlaybackAfterRebufferMs = */ 1500
                )
                .build()
        )
        .build()

    private var lastVideoWidth = 0
    private var lastVideoHeight = 0

    init {
        exoPlayer.playWhenReady = true
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> onBuffering()
                    Player.STATE_READY -> {
                        cancelWatchdog()
                        onReady(lastVideoWidth, lastVideoHeight)
                    }
                    Player.STATE_ENDED -> {
                        cancelWatchdog()
                        onEnded()
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                lastVideoWidth = videoSize.width
                lastVideoHeight = videoSize.height
                if (exoPlayer.playbackState == Player.STATE_READY && videoSize.width > 0) {
                    onReady(videoSize.width, videoSize.height)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelWatchdog()
                val msg = error.errorCodeName.ifBlank { error.localizedMessage ?: "播放错误" }
                onStreamError(msg)
            }
        })
    }

    fun playStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        timeoutMs: Long = 6000L
    ) {
        cancelWatchdog()
        lastVideoWidth = 0
        lastVideoHeight = 0
        currentHeaders.set(headers)

        val mediaItem = MediaItem.fromUri(url)
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        exoPlayer.setMediaItem(mediaItem, startPositionMs)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = true

        watchdogJob = scope.launch {
            delay(timeoutMs)
            if (exoPlayer.playbackState != Player.STATE_READY) {
                onStreamError("连接超时")
            }
        }
    }

    fun pause() {
        exoPlayer.playWhenReady = false
    }

    fun resume() {
        exoPlayer.playWhenReady = true
    }

    fun release() {
        cancelWatchdog()
        exoPlayer.release()
    }

    private fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }
}
