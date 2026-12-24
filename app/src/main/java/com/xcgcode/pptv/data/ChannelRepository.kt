package com.xcgcode.pptv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

data class FeedLoadResult(
    val feed: ChannelFeed,
    val fromCache: Boolean,
    val sourceUrl: String
)

class ChannelRepository(
    private val context: Context,
    private val preferencesStore: PreferencesStore
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val cacheFile: File
        get() = File(context.filesDir, "cached_channels_feed.raw")

    /**
     * 对比本地缓存与 APK 内置种子源的 updatedAt，自动选用更新的一份。
     * 避免 OTA 升级新版本后仍沿用旧版磁盘缓存源。
     */
    suspend fun loadBestLocalFeed(): FeedLoadResult? {
        val cached = loadCachedFeed()
        val bundled = loadBundledSeedFeed()
        if (cached == null) return bundled
        if (bundled == null) return cached
        return if (bundled.feed.updatedAt > cached.feed.updatedAt) bundled else cached
    }

    suspend fun loadCachedFeed(): FeedLoadResult? = withContext(Dispatchers.IO) {
        if (!cacheFile.exists()) return@withContext null
        val text = runCatching { cacheFile.readText() }.getOrNull().orEmpty()
        val parsed = M3uParser.parse(text)
        val total = parsed.groups.sumOf { it.channels.size }
        if (total >= 3) {
            FeedLoadResult(feed = parsed, fromCache = true, sourceUrl = "本地缓存")
        } else {
            null
        }
    }

    /**
     * 读取随 APK 打包的内置全量种子源（assets/seed_channels.json），
     * 确保首次安装冷启动 0 延迟即拥有完整央视、卫视与 4 部经典剧轮播。
     */
    suspend fun loadBundledSeedFeed(): FeedLoadResult? = withContext(Dispatchers.IO) {
        val text = runCatching {
            context.assets.open("seed_channels.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
        }.getOrNull().orEmpty()
        if (text.isBlank()) return@withContext null
        val parsed = M3uParser.parse(text)
        if (parsed.groups.any { it.channels.isNotEmpty() }) {
            FeedLoadResult(feed = parsed, fromCache = true, sourceUrl = "内置离线源")
        } else {
            null
        }
    }

    suspend fun fetchRemoteFeed(forceBustCache: Boolean = false): FeedLoadResult? = withContext(Dispatchers.IO) {
        val customUrl = preferencesStore.getCustomSourceUrl()
        val candidates = buildList {
            if (customUrl.isNotBlank()) add(customUrl)
            addAll(DefaultSeedConfig.defaultSourceUrls)
        }.distinct()

        for (rawUrl in candidates) {
            val url = if (forceBustCache) {
                val sep = if (rawUrl.contains("?")) "&" else "?"
                "${rawUrl}${sep}t=${System.currentTimeMillis()}"
            } else {
                rawUrl
            }
            val body = fetchUrlText(url) ?: continue
            val parsed = M3uParser.parse(body)
            val totalChannels = parsed.groups.sumOf { it.channels.size }
            // 防呆守卫：自定义源放行任意非空列表；默认源必须至少包含 5 个频道，自动跳过陈旧占位缓存
            val minExpected = if (customUrl.isNotBlank() && rawUrl == customUrl) 1 else 5
            if (totalChannels >= minExpected) {
                runCatching { cacheFile.writeText(body) }
                return@withContext FeedLoadResult(feed = parsed, fromCache = false, sourceUrl = rawUrl)
            }
        }
        null
    }

    private fun fetchUrlText(url: String): String? {
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "PpFamilyTV/1.1 (Android TV)")
                .header("Cache-Control", "no-cache")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body?.string()
            }
        }.getOrNull()
    }
}
