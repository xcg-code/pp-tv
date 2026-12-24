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

    suspend fun loadCachedFeed(): FeedLoadResult? = withContext(Dispatchers.IO) {
        if (!cacheFile.exists()) return@withContext null
        val text = runCatching { cacheFile.readText() }.getOrNull().orEmpty()
        val parsed = M3uParser.parse(text)
        if (parsed.groups.isNotEmpty()) {
            FeedLoadResult(feed = parsed, fromCache = true, sourceUrl = "本地缓存")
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
            if (parsed.groups.any { it.channels.isNotEmpty() }) {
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
                .header("User-Agent", "PpFamilyTV/1.0 (Android TV)")
                .build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                response.body?.string()
            }
        }.getOrNull()
    }
}
