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
    private var rebufferStallJob: Job? = null
    private var hasRenderedFirstFrame: Boolean = false

    private val defaultUa = "okhttp/3.15"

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
                    Player.STATE_BUFFERING -> {
                        onBuffering()
                        if (hasRenderedFirstFrame && exoPlayer.playWhenReady) {
                            startRebufferStallWatchdog()
                        }
                    }
                    Player.STATE_READY -> {
                        hasRenderedFirstFrame = true
                        cancelWatchdog()
                        cancelRebufferWatchdog()
                        onReady(lastVideoWidth, lastVideoHeight)
                    }
                    Player.STATE_ENDED -> {
                        cancelWatchdog()
                        cancelRebufferWatchdog()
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
                cancelRebufferWatchdog()
                onStreamError(error.errorCodeName)
            }
        })
    }

    /**
     * 检测本机公网 IPv6 地址并返回运营商前缀（如 "2408:" 联通、"2409:" 移动、"240e:" 电信），
     * 无公网 IPv6 时返回 null。用于精准规避跨运营商专网 IPv6 限速。
     */
    fun detectGlobalIpv6Prefix(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet6Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress && !addr.isSiteLocalAddress) {
                        val host = addr.hostAddress.orEmpty().lowercase().substringBefore('%')
                        if (!host.startsWith("fc") && !host.startsWith("fd") && host.contains(":")) {
                            return host.substringBefore(":") + ":"
                        }
                    }
                }
            }
            null
        }.getOrNull()
    }

    fun hasGlobalIpv6(): Boolean = detectGlobalIpv6Prefix() != null

    fun playStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        timeoutMs: Long = 4500L
    ) {
        val token = playToken.incrementAndGet()
        resolveJob?.cancel()
        cancelWatchdog()
        cancelRebufferWatchdog()
        hasRenderedFirstFrame = false
        lastVideoWidth = 0
        lastVideoHeight = 0
        onBuffering()

        resolveJob = scope.launch {
            val directMime = inferDirectMimeType(url)
            val resolved = if (directMime != null) {
                // 标准 .m3u8 / .mpd（含三大运营商官方 IPv6 / PLTV 源）直接交给 ExoPlayer 播放，
                // 不发多余的前置 Range 预检，避免被运营商 OTT 节点误拒并省去一次 RTT！
                ResolvedStream(finalUrl = url, mimeType = directMime, headers = headers)
            } else {
                withContext(Dispatchers.IO) {
                    resolveAndProbeStream(url, headers)
                }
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

    private fun inferDirectMimeType(rawUrl: String): String? {
        val lower = rawUrl.lowercase()
        if (lower.startsWith("huya://")) return null
        return when {
            lower.contains(".m3u8") || lower.contains("/pltv/") -> MimeTypes.APPLICATION_M3U8
            lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    /**
     * 仅对无扩展名代理地址或 huya:// 做前置 302 解析（不带 Range 头，避免直播节点拒流）。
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

        return runCatching {
            val reqBuilder = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", mergedHeaders["User-Agent"] ?: defaultUa)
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
        cancelRebufferWatchdog()
        exoPlayer.playWhenReady = false
    }

    fun resume() {
        exoPlayer.playWhenReady = true
    }

    fun release() {
        playToken.incrementAndGet()
        resolveJob?.cancel()
        cancelWatchdog()
        cancelRebufferWatchdog()
        exoPlayer.release()
    }

    private fun startRebufferStallWatchdog() {
        if (rebufferStallJob?.isActive == true) return
        val token = playToken.get()
        rebufferStallJob = scope.launch {
            // 播放中途若连续缓冲卡死超过 6.5 秒，自动静默触发切换下一条备用线路
            delay(6500L)
            if (token == playToken.get() &&
                exoPlayer.playbackState == Player.STATE_BUFFERING &&
                exoPlayer.playWhenReady
            ) {
                onStreamError("rebuffer_stall")
            }
        }
    }

    private fun cancelRebufferWatchdog() {
        rebufferStallJob?.cancel()
        rebufferStallJob = null
    }

    private fun cancelWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = null
    }
}
