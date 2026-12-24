package com.xcgcode.pptv.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import com.xcgcode.pptv.debug.DebugLogCollector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Cache
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.Inet6Address
import java.net.NetworkInterface
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

private data class ResolvedStream(
    val finalUrl: String,
    val mimeType: String?,
    val headers: Map<String, String>
)

@OptIn(UnstableApi::class)
class TvPlayerController(
    context: Context,
    private val scope: CoroutineScope,
    private val debugCollector: DebugLogCollector,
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
    private var bufferMetricsJob: Job? = null
    private var hasRenderedFirstFrame: Boolean = false
    private var hasInitializedDecoder: Boolean = false
    private var playStartElapsedMs: Long = 0L
    private var rebufferStartElapsedMs: Long = 0L
    private var rebufferCountForStream: Int = 0
    private var droppedFramesForStream: Int = 0

    private val defaultUa = "okhttp/3.15"
    private val miguClientId: String = md5Hex(System.currentTimeMillis().toString())

    private val probeClient = OkHttpClient.Builder()
        .connectTimeout(2200, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val noRedirectClient = OkHttpClient.Builder()
        .connectTimeout(2200, TimeUnit.MILLISECONDS)
        .readTimeout(3500, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private fun isImmutableVodHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "hn.bfvvs.com" || h.endsWith(".bfvvs.com") ||
            h == "hnts.ymuuy.com" || h.endsWith(".ymuuy.com")
    }

    private val vodMediaCache = Cache(File(context.cacheDir, "vod_media_cache"), 64L * 1024 * 1024)

    // 仅对不可变经典剧点播 CDN 启用磁盘缓存，直播流一律走 no-store 永不污染缓存
    private val liveNoStoreInterceptor = Interceptor { chain ->
        val req = chain.request()
        if (isImmutableVodHost(req.url.host)) {
            chain.proceed(req)
        } else {
            chain.proceed(req.newBuilder().header("Cache-Control", "no-store").build())
        }
    }

    private val vodForceCacheInterceptor = Interceptor { chain ->
        val req = chain.request()
        val resp = chain.proceed(req)
        if (req.method == "GET" && resp.isSuccessful && isImmutableVodHost(req.url.host)) {
            resp.newBuilder()
                .removeHeader("Pragma")
                .removeHeader("Expires")
                .header("Cache-Control", "public, max-age=1800")
                .build()
        } else {
            resp
        }
    }

    private val playerClient = OkHttpClient.Builder()
        .cache(vodMediaCache)
        .addInterceptor(liveNoStoreInterceptor)
        .addNetworkInterceptor(vodForceCacheInterceptor)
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

    private val fastFailLoadErrorPolicy = object : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val ex = loadErrorInfo.exception
            if (ex is HttpDataSource.InvalidResponseCodeException &&
                ex.responseCode in listOf(401, 403, 404, 410, 451, 660)
            ) {
                return C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        override fun getMinimumLoadableRetryCount(dataType: Int): Int = 2
    }

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setMediaSourceFactory(
            DefaultMediaSourceFactory(
                dynamicDataSourceFactory,
                DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
            ).setLoadErrorHandlingPolicy(fastFailLoadErrorPolicy)
        )
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    /* minBufferMs = */ 15000,
                    /* maxBufferMs = */ 35000,
                    /* bufferForPlaybackMs = */ 500,
                    /* bufferForPlaybackAfterRebufferMs = */ 2000
                )
                .build()
        )
        .build()

    private var lastVideoWidth = 0
    private var lastVideoHeight = 0

    init {
        exoPlayer.setSeekParameters(SeekParameters.PREVIOUS_SYNC)
        exoPlayer.playWhenReady = true
        exoPlayer.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        onBuffering()
                        if (hasRenderedFirstFrame && exoPlayer.playWhenReady) {
                            rebufferCountForStream++
                            rebufferStartElapsedMs = SystemClock.elapsedRealtime()
                            debugCollector.updateMetrics { it.copy(rebufferCount = rebufferCountForStream) }
                            debugCollector.log("BUFFER", "中途缓冲第${rebufferCountForStream}次开始")
                            startRebufferStallWatchdog()
                        }
                    }
                    Player.STATE_READY -> {
                        val now = SystemClock.elapsedRealtime()
                        if (!hasRenderedFirstFrame) {
                            hasRenderedFirstFrame = true
                            val ffMs = (now - playStartElapsedMs).coerceAtLeast(0L)
                            debugCollector.updateMetrics { it.copy(firstFrameMs = ffMs) }
                            debugCollector.log("READY", "首帧出画耗时=${ffMs}ms")
                        } else if (rebufferStartElapsedMs > 0L) {
                            val dur = (now - rebufferStartElapsedMs).coerceAtLeast(0L)
                            rebufferStartElapsedMs = 0L
                            debugCollector.log("BUFFER", "缓冲恢复，耗时=${dur}ms")
                        }
                        cancelWatchdog()
                        cancelRebufferWatchdog()
                        onReady(lastVideoWidth, lastVideoHeight)
                    }
                    Player.STATE_ENDED -> {
                        cancelWatchdog()
                        cancelRebufferWatchdog()
                        debugCollector.log("STATE", "播放结束 STATE_ENDED")
                        onEnded()
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                lastVideoWidth = videoSize.width
                lastVideoHeight = videoSize.height
                if (videoSize.width > 0 && videoSize.height > 0) {
                    debugCollector.updateMetrics { it.copy(resolution = "${videoSize.width}x${videoSize.height}") }
                }
                if (exoPlayer.playbackState == Player.STATE_READY && videoSize.width > 0) {
                    onReady(videoSize.width, videoSize.height)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                cancelWatchdog()
                cancelRebufferWatchdog()
                val cause = error.cause
                val extra = if (cause is HttpDataSource.InvalidResponseCodeException) {
                    "HTTP ${cause.responseCode}"
                } else {
                    cause?.javaClass?.simpleName ?: ""
                }
                debugCollector.log("ERROR", "ExoPlayer错误: ${error.errorCodeName} $extra ${error.message.orEmpty().take(80)}")
                onStreamError(error.errorCodeName)
            }
        })

        exoPlayer.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                hasInitializedDecoder = true
                debugCollector.updateMetrics { it.copy(decoderName = decoderName) }
                debugCollector.log("DECODER", "视频解码器: $decoderName (${initializationDurationMs}ms)")
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: DecoderReuseEvaluation?
            ) {
                hasInitializedDecoder = true
                val codec = format.sampleMimeType.orEmpty().removePrefix("video/")
                val kbps = if (format.bitrate > 0) format.bitrate / 1000 else 0
                val res = if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else ""
                debugCollector.updateMetrics {
                    it.copy(
                        videoCodec = codec,
                        bitrateKbps = if (kbps > 0) kbps else it.bitrateKbps,
                        resolution = if (res.isNotBlank()) res else it.resolution
                    )
                }
                debugCollector.log("FORMAT", "codec=$codec ${res} fps=${format.frameRate} bitrate=${kbps}kbps")
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                droppedFramesForStream += droppedFrames
                debugCollector.updateMetrics { it.copy(droppedFrames = droppedFramesForStream) }
                if (droppedFrames >= 5) {
                    debugCollector.log("DROP", "丢帧+$droppedFrames (累计=$droppedFramesForStream)")
                }
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean
            ) {
                if (wasCanceled) return
                val host = runCatching { Uri.parse(loadEventInfo.uri.toString()).host.orEmpty() }.getOrDefault("")
                val detail = if (error is HttpDataSource.InvalidResponseCodeException) {
                    "HTTP ${error.responseCode}"
                } else {
                    "${error.javaClass.simpleName}: ${error.message.orEmpty().take(60)}"
                }
                debugCollector.log("LOAD_ERR", "host=$host $detail")
            }
        })

        startBufferMetricsTicker()
    }

    private fun startBufferMetricsTicker() {
        bufferMetricsJob?.cancel()
        bufferMetricsJob = scope.launch {
            while (isActive) {
                delay(1000L)
                val st = exoPlayer.playbackState
                if (st == Player.STATE_READY || st == Player.STATE_BUFFERING) {
                    val bufMs = (exoPlayer.bufferedPosition - exoPlayer.currentPosition).coerceAtLeast(0L)
                    debugCollector.updateMetrics { it.copy(bufferedSec = bufMs / 1000.0) }
                }
            }
        }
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

    /**
     * 开屏期间后台预热咪咕与经典剧 CDN 的 DNS/TLS 连接池，大幅压缩首次切台冷启动耗时。
     */
    fun prewarmConnections() {
        val targets = listOf(
            probeClient to "https://play.miguvideo.com/",
            playerClient to "https://hn.bfvvs.com/",
            playerClient to "https://hnts.ymuuy.com:65/"
        )
        for ((httpClient, url) in targets) {
            scope.launch(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url(url)
                        .head()
                        .header("User-Agent", defaultUa)
                        .build()
                    httpClient.newCall(req).execute().close()
                }
            }
        }
    }

    /**
     * 后台静默预热相邻经典剧的 m3u8 + AES key + 当前时间点对应的首个 TS 分片到 playerClient 磁盘缓存。
     * 用户按上下键切换经典剧时，三大串行网络请求全命中本地缓存，实现接近电视直播的秒切体验。
     */
    suspend fun prefetchHlsVodAt(
        m3u8Url: String,
        positionMs: Long,
        label: String
    ): Boolean = withContext(Dispatchers.IO) {
        val t0 = SystemClock.elapsedRealtime()
        runCatching {
            currentCoroutineContext().ensureActive()
            val m3u8Req = Request.Builder()
                .url(m3u8Url)
                .header("User-Agent", defaultUa)
                .header("Accept-Encoding", "identity")
                .build()
            val (m3u8Text, finalM3u8Url) = playerClient.newCall(m3u8Req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching false
                val text = resp.body?.string().orEmpty()
                if (!text.contains("#EXTM3U")) return@runCatching false
                text to resp.request.url.toString()
            }

            currentCoroutineContext().ensureActive()
            val baseUrl = URL(finalM3u8Url)

            // 1. 预热 AES-128 解密密钥（如有）
            val keyMatch = Regex("""#EXT-X-KEY:[^\n]*URI="([^"]+)"""").find(m3u8Text)
            if (keyMatch != null) {
                val keyUrl = URL(baseUrl, keyMatch.groupValues[1]).toString()
                val keyReq = Request.Builder()
                    .url(keyUrl)
                    .header("User-Agent", defaultUa)
                    .header("Accept-Encoding", "identity")
                    .build()
                playerClient.newCall(keyReq).execute().use { resp ->
                    resp.body?.bytes()
                }
            }

            currentCoroutineContext().ensureActive()
            // 2. 定位 positionMs 所在分片及紧邻下一分片（覆盖未来 ~10-14 秒切台窗口，与 PREVIOUS_SYNC 对齐）
            val targetSec = (positionMs / 1000.0).coerceAtLeast(0.0)
            var accumSec = 0.0
            var pendingDur = 0.0
            val segments = mutableListOf<String>()
            var targetSegIdx = -1

            for (rawLine in m3u8Text.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                if (line.startsWith("#EXTINF:")) {
                    pendingDur = line.removePrefix("#EXTINF:")
                        .substringBefore(",")
                        .toDoubleOrNull() ?: 0.0
                } else if (!line.startsWith("#")) {
                    val idx = segments.size
                    segments.add(line)
                    if (targetSegIdx < 0 && accumSec + pendingDur > targetSec) {
                        targetSegIdx = idx
                    }
                    accumSec += pendingDur
                    pendingDur = 0.0
                    if (targetSegIdx >= 0 && segments.size >= targetSegIdx + 2) {
                        break
                    }
                }
            }
            if (segments.isEmpty()) return@runCatching false
            if (targetSegIdx < 0) targetSegIdx = 0

            val prefetchIndices = listOf(targetSegIdx, targetSegIdx + 1)
                .filter { it in segments.indices }

            // 3. 预热目标分片进本地磁盘缓存（与 ExoPlayer OkHttpDataSource 请求头一致确保 100% 命中）
            var totalBytes = 0L
            var allFromCache = true
            val buf = ByteArray(32 * 1024)
            for (segIdx in prefetchIndices) {
                currentCoroutineContext().ensureActive()
                val resolvedSegUrl = URL(baseUrl, segments[segIdx]).toString()
                val segReq = Request.Builder()
                    .url(resolvedSegUrl)
                    .header("User-Agent", defaultUa)
                    .header("Accept-Encoding", "identity")
                    .build()
                playerClient.newCall(segReq).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching false
                    if (resp.cacheResponse == null) allFromCache = false
                    val stream = resp.body?.byteStream() ?: return@runCatching false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = stream.read(buf)
                        if (n == -1) break
                        totalBytes += n
                    }
                }
            }
            val dt = SystemClock.elapsedRealtime() - t0
            val tag = if (allFromCache) "命中缓存" else "预热完成"
            debugCollector.log("PREFETCH", "$tag: $label seg#$targetSegIdx(+${prefetchIndices.size - 1}) (${totalBytes / 1024}KB ${dt}ms)")
            true
        }.getOrDefault(false)
    }

    fun playStream(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startPositionMs: Long = 0L,
        timeoutMs: Long = 5500L
    ) {
        val token = playToken.incrementAndGet()
        resolveJob?.cancel()
        cancelWatchdog()
        cancelRebufferWatchdog()
        hasRenderedFirstFrame = false
        hasInitializedDecoder = false
        playStartElapsedMs = SystemClock.elapsedRealtime()
        rebufferStartElapsedMs = 0L
        rebufferCountForStream = 0
        droppedFramesForStream = 0
        lastVideoWidth = 0
        lastVideoHeight = 0
        onBuffering()

        val shortUrl = if (url.length > 72) url.take(72) + "..." else url
        debugCollector.log("PLAY", "开始加载: $shortUrl (timeout=${timeoutMs}ms)")

        resolveJob = scope.launch {
            val directMime = inferDirectMimeType(url)
            val resolved = if (directMime != null) {
                ResolvedStream(finalUrl = url, mimeType = directMime, headers = headers)
            } else {
                withContext(Dispatchers.IO) {
                    resolveAndProbeStream(url, headers)
                }
            }
            if (token != playToken.get()) return@launch
            if (resolved == null) {
                debugCollector.log("RESOLVE_FAIL", "前置解析失败: $shortUrl")
                onStreamError("probe_failed")
                return@launch
            }

            val finalHost = runCatching { Uri.parse(resolved.finalUrl).host.orEmpty() }.getOrDefault("")
            debugCollector.updateMetrics { it.copy(finalHost = finalHost) }
            debugCollector.log("RESOLVED", "终态域名=$finalHost mime=${resolved.mimeType ?: "auto"}")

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
                    if (hasInitializedDecoder) {
                        // 解码器已就绪说明流已连通且正在拉首帧，宽限 2.5s 避免误杀 1080P 优质国内源
                        debugCollector.log("TIMEOUT_GRACE", "解码器已就绪，宽限+2500ms等待首帧 host=$finalHost")
                        delay(2500L)
                    }
                    if (token == playToken.get() && exoPlayer.playbackState != Player.STATE_READY) {
                        debugCollector.log("TIMEOUT", "首帧超时 host=$finalHost")
                        onStreamError("timeout")
                    }
                }
            }
        }
    }

    private fun inferDirectMimeType(rawUrl: String): String? {
        val lower = rawUrl.lowercase()
        if (lower.startsWith("huya://") || lower.startsWith("migu://")) return null
        return when {
            lower.contains(".m3u8") || lower.contains("/pltv/") -> MimeTypes.APPLICATION_M3U8
            lower.contains(".mpd") -> MimeTypes.APPLICATION_MPD
            else -> null
        }
    }

    /**
     * 对 migu://、huya:// 及无扩展名代理地址做前置解析（绝不缓存过期签名）。
     */
    private fun resolveAndProbeStream(
        rawUrl: String,
        baseHeaders: Map<String, String>
    ): ResolvedStream? {
        // 1. 咪咕官方 H.264 实时直连协议：migu://hd/<pid> 或 migu://sd/<pid>
        if (rawUrl.startsWith("migu://")) {
            val rest = rawUrl.removePrefix("migu://").trim()
            val (mode, pid) = if (rest.contains("/")) {
                rest.substringBefore("/") to rest.substringAfter("/")
            } else {
                "hd" to rest
            }
            val preferHd = !mode.equals("sd", ignoreCase = true)
            val resolvedUrl = resolveMiguDirectUrl(pid.trim(), preferHd) ?: return null
            return ResolvedStream(
                finalUrl = resolvedUrl,
                mimeType = MimeTypes.APPLICATION_M3U8,
                headers = baseHeaders
            )
        }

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
                if (!resp.isSuccessful) {
                    debugCollector.log("PROBE", "HTTP ${resp.code} on ${resp.request.url.host}")
                    return@runCatching null
                }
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

    /**
     * 客户端直接向咪咕官方接口实时签发 H.264 播放地址（零代理、永不过期、纯硬解 H.264、三网直连）。
     */
    private fun resolveMiguDirectUrl(pid: String, preferHd: Boolean): String? {
        if (pid.length < 7) return null
        val t0 = SystemClock.elapsedRealtime()
        val signedUrl = requestMiguPlayUrl(pid, useHd720p = preferHd) ?: return null

        // 跟随 302 获取真实 CDN 边缘 m3u8 地址；遇 http://bofang 临时占位时按官方策略短间隔重试
        var current = signedUrl
        for (hop in 0 until 3) {
            var nextUrl: String? = null
            var isTerminal = false
            for (attempt in 1..4) {
                val req = Request.Builder()
                    .url(current)
                    .header("User-Agent", defaultUa)
                    .header("Connection", "close")
                    .build()
                val outcome = runCatching {
                    noRedirectClient.newCall(req).execute().use { resp ->
                        val loc = resp.header("Location")
                        when {
                            resp.code in 300..399 && !loc.isNullOrBlank() -> {
                                if (loc.startsWith("http://bofang")) {
                                    "BOFANG"
                                } else {
                                    "LOC:$loc"
                                }
                            }
                            resp.isSuccessful -> "OK"
                            else -> "HTTP:${resp.code}"
                        }
                    }
                }.getOrElse { "ERR:${it.javaClass.simpleName}:${it.message.orEmpty().take(40)}" }

                when {
                    outcome == "OK" -> {
                        isTerminal = true
                        break
                    }
                    outcome.startsWith("LOC:") -> {
                        nextUrl = outcome.removePrefix("LOC:")
                        break
                    }
                    outcome == "BOFANG" -> {
                        debugCollector.log("MIGU", "302命中占位(第${attempt}次) pid=$pid mode=${if (preferHd) "HD" else "SD"}")
                        if (attempt < 4) runCatching { Thread.sleep(160L) }
                    }
                    outcome.startsWith("ERR:") && attempt < 3 -> {
                        debugCollector.log("MIGU", "302临时异常重试(第${attempt}次 $outcome) pid=$pid")
                        runCatching { Thread.sleep(180L) }
                    }
                    else -> {
                        debugCollector.log("MIGU", "302异常($outcome) pid=$pid mode=${if (preferHd) "HD" else "SD"}")
                        return null
                    }
                }
            }
            if (isTerminal) break
            if (nextUrl.isNullOrBlank()) return null
            current = nextUrl
        }

        val elapsed = SystemClock.elapsedRealtime() - t0
        val host = runCatching { Uri.parse(current).host.orEmpty() }.getOrDefault("")
        debugCollector.log("MIGU", "直连成功 pid=$pid mode=${if (preferHd) "HD" else "SD"} ${elapsed}ms -> $host")
        return current
    }

    private fun requestMiguPlayUrl(pid: String, useHd720p: Boolean): String? {
        return runCatching {
            val ts = System.currentTimeMillis().toString()
            val apiUrl: String
            val reqBuilder = Request.Builder().header("User-Agent", defaultUa)

            if (useHd720p) {
                val appVer = "2600034600"
                val salt = String.format(Locale.US, "%06d25", Random.nextInt(1_000_000))
                val md5Part = md5Hex(ts + pid + appVer.substring(0, 8))
                val sign = md5Hex(md5Part + "2cac4f2c6c3346a5b34e085725ef7e33migu" + salt.substring(0, 4))
                apiUrl = "https://play.miguvideo.com/playurl/v1/play/playurl" +
                    "?sign=$sign&rateType=3&contId=$pid&timestamp=$ts&salt=$salt&flvEnable=true"
                reqBuilder
                    .url(apiUrl)
                    .header("AppVersion", appVer)
                    .header("TerminalId", "android")
                    .header("X-UP-CLIENT-CHANNEL-ID", "$appVer-99000-201600010010028")
                    .header("ClientId", miguClientId)
            } else {
                val appVer = "26000370"
                val salt = "1230024"
                val md5Part = md5Hex(ts + pid + appVer)
                val sign = md5Hex(md5Part + "3ce941cc3cbc40528bfd1c64f9fdf6c0migu0123")
                apiUrl = "https://play.miguvideo.com/playurl/v1/play/playurl" +
                    "?sign=$sign&rateType=2&contId=$pid&timestamp=$ts&salt=$salt&flvEnable=true"
                reqBuilder
                    .url(apiUrl)
                    .header("AppVersion", "2600037000")
                    .header("TerminalId", "android")
                    .header("X-UP-CLIENT-CHANNEL-ID", "2600037000-99000-200300220100002")
            }

            probeClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    debugCollector.log("MIGU", "API HTTP ${resp.code} pid=$pid hd=$useHd720p")
                    return@runCatching null
                }
                val bodyStr = resp.body?.string().orEmpty()
                val root = JSONObject(bodyStr)
                val body = root.optJSONObject("body")
                val rawUrl = body?.optJSONObject("urlInfo")?.optString("url").orEmpty()
                if (rawUrl.isBlank() || !rawUrl.contains("&puData=")) {
                    val rid = root.optString("rid", "")
                    debugCollector.log("MIGU", "无播放地址 pid=$pid hd=$useHd720p rid=$rid")
                    return@runCatching null
                }
                val contId = body?.optJSONObject("content")?.optString("contId")
                    ?.takeIf { it.length >= 7 } ?: pid
                buildMiguDdCalcuUrl(rawUrl, contId, dateDigitIndex = if (useHd720p) 2 else 0)
            }
        }.onFailure { err ->
            debugCollector.log("MIGU", "API异常 pid=$pid hd=$useHd720p ${err.javaClass.simpleName}: ${err.message.orEmpty().take(50)}")
        }.getOrNull()
    }

    private fun buildMiguDdCalcuUrl(rawUrl: String, programId: String, dateDigitIndex: Int): String? {
        val puData = rawUrl.substringAfter("&puData=", "").substringBefore("&")
        if (puData.length < 10 || programId.length < 7) return null
        val keys = "cdabyzwxkl"
        val dateStr = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("Asia/Shanghai")
        }.format(Date())
        val dateDigit = dateStr.getOrNull(dateDigitIndex)?.digitToIntOrNull() ?: return null
        val pidDigit = programId.getOrNull(6)?.digitToIntOrNull() ?: return null

        val sb = StringBuilder(puData.length + 8)
        val half = puData.length / 2
        for (i in 0 until half) {
            sb.append(puData[puData.length - i - 1])
            sb.append(puData[i])
            when (i) {
                1 -> sb.append('v')
                2 -> sb.append(keys[dateDigit])
                3 -> sb.append(keys[pidDigit])
                4 -> sb.append('a')
            }
        }
        return "$rawUrl&ddCalcu=$sb&sv=10004&ct=android"
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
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
        bufferMetricsJob?.cancel()
        cancelWatchdog()
        cancelRebufferWatchdog()
        exoPlayer.release()
    }

    private fun startRebufferStallWatchdog() {
        if (rebufferStallJob?.isActive == true) return
        val token = playToken.get()
        rebufferStallJob = scope.launch {
            delay(6500L)
            if (token == playToken.get() &&
                exoPlayer.playbackState == Player.STATE_BUFFERING &&
                exoPlayer.playWhenReady
            ) {
                debugCollector.log("STALL", "中途持续缓冲超6.5s，自动切换备用线路")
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
