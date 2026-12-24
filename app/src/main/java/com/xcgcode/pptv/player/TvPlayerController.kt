package com.xcgcode.pptv.player

import android.content.Context
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

private data class ResolvedStream(
    val finalUrl: String,
    val mimeType: String?,
    val headers: Map<String, String>
)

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
    private val playToken = AtomicInteger(0)
    private var resolveJob: Job? = null
    private var watchdogJob: Job? = null

    private val defaultUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(3200, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val playerClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .retryOnConnectionFailure(true)
        .build()

    private val dynamicDataSourceFactory = DataSource.Factory {
        val headers = buildMap {
            put("User-Agent", defaultUa)
            putAll(currentHeaders.get())
        }
        OkHttpDataSource.Factory(playerClient)
            .setDefaultRequestProperties(headers)
            .createDataSource()
    }

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                dynamicDataSourceFactory,
                DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
            )
        )
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 12000,
                    /* maxBufferMs = */ 30000,
                    /* bufferForPlaybackMs = */ 1000,
                    /* bufferForPlaybackAfterRebufferMs = */ 2500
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
                onStreamError(error.errorCodeName)
            }
        })
    }

    fun hasGlobalIpv6(): Boolean {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return false
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val host = addr.hostAddress.orEmpty().lowercase()
                        if (!host.startsWith("fc") && !host.startsWith("fd")) {
                            return true
                        }
                    }
                }
            }
            false
        }.getOrDefault(false)
    }

    fun playStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        timeoutMs: Long = 4500L
    ) {
        val token = playToken.incrementAndGet()
        resolveJob?.cancel()
        cancelWatchdog()
        lastVideoWidth = 0
        lastVideoHeight = 0
        onBuffering()

        resolveJob = scope.launch {
            val resolved = withContext(Dispatchers.IO) {
                resolveAndProbeStream(url, headers)
            }
            if (token != playToken.get()) return@launch
            if (resolved == null) {
                onStreamError("probe_failed")
                return@launch
            }

            currentHeaders.set(resolved.headers)
            val builder = MediaItem.Builder().setUri(resolved.finalUrl)
            if (!resolved.mimeType.isNullOrBlank()) {
                builder.setMimeType(resolved.mimeType)
            }

            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.setMediaItem(builder.build(), startPositionMs)
            exoPlayer.prepare()
            exoPlayer.playWhenReady = true

            watchdogJob = scope.launch {
                delay(timeoutMs)
                if (token == playToken.get() && exoPlayer.playbackState != Player.STATE_READY) {
                    onStreamError("timeout")
                }
            }
        }
    }

    /**
     * 前置极速预解析：
     * 1. 支持 huya://<roomId> 直连提取最新 HLS 流；
     * 2. 跟随跨协议 302 跳转并识别真实 Content-Type / #EXTM3U 魔数，避免无扩展名 URL 被 Media3 误判；
     * 3. 遇到 4xx/5xx/HTML 错误页立即返回 null，毫秒级静默切下一条线路。
     */
    private fun resolveAndProbeStream(
        rawUrl: String,
        baseHeaders: Map<String, String>
    ): ResolvedStream? {
        val targetUrl: String
        val mergedHeaders = baseHeaders.toMutableMap()

        if (rawUrl.startsWith("huya://")) {
            val roomId = rawUrl.removePrefix("huya://").trim()
            val direct = resolveHuyaDirectUrl(roomId) ?: return null
            targetUrl = direct
            mergedHeaders.putIfAbsent("Referer", "https://m.huya.com/")
        } else {
            targetUrl = rawUrl
        }

        // 标准直链 .m3u8 也可以做极速预检过滤死链，避免 ExoPlayer 白等
        return runCatching {
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", mergedHeaders["User-Agent"] ?: defaultUa)
                .header("Range", "bytes=0-511")
            mergedHeaders.forEach { (k, v) ->
                if (!k.equals("User-Agent", ignoreCase = true)) {
                    reqBuilder.header(k, v)
                }
            }

            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val finalUrl = resp.request.url.toString()
                val ctype = (resp.header("Content-Type") ?: "").lowercase()
                val buf = ByteArray(512)
                val read = resp.body?.byteStream()?.read(buf) ?: -1
                if (read <= 0) return@runCatching null

                val headStr = String(buf, 0, minOf(read, 256), Charsets.UTF_8).trimStart()
                val headLower = headStr.lowercase()
                if (ctype.contains("text/html") ||
                    headLower.startsWith("<!doctype") ||
                    headLower.startsWith("<html") ||
                    headLower.startsWith("{\"error\"")
                ) {
                    return@runCatching null
                }

                val mimeType = when {
                    headStr.startsWith("#EXTM3U") ||
                        ctype.contains("mpegurl") ||
                        finalUrl.contains(".m3u8", ignoreCase = true) -> MimeTypes.APPLICATION_M3U8
                    finalUrl.contains(".mpd", ignoreCase = true) ||
                        ctype.contains("dash+xml") -> MimeTypes.APPLICATION_MPD
                    else -> null
                }

                ResolvedStream(
                    finalUrl = finalUrl,
                    mimeType = mimeType,
                    headers = mergedHeaders
                )
            }
        }.getOrNull()
    }

    private fun resolveHuyaDirectUrl(roomId: String): String? {
        if (roomId.isBlank()) return null
        return runCatching {
            val req = Request.Builder()
                .url("https://m.huya.com/$roomId")
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
                )
                .build()
            probeClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val html = resp.body?.string().orEmpty()
                val regex = Regex(""""liveLineUrl"\s*:\s*"([^"]+)"""")
                val b64 = regex.find(html)?.groupValues?.get(1) ?: return@use null
                var decoded = String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
                if (decoded.startsWith("//")) decoded = "https:$decoded"
                decoded
            }
        }.getOrNull()
    }

    fun pause() {
        exoPlayer.playWhenReady = false
    }

    fun resume() {
        exoPlayer.playWhenReady = true
    }

    fun release() {
        playToken.incrementAndGet()
        resolveJob?.cancel()
        cancelWatchdog()
        exoPlayer.release()
    }

    private fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }
}
