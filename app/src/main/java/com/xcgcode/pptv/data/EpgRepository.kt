package com.xcgcode.pptv.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class EpgRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val cacheFile: File
        get() = File(context.filesDir, "cached_epg.json")

    suspend fun loadLocalEpg(): EpgFeed? = withContext(Dispatchers.IO) {
        if (cacheFile.exists()) {
            val cached = runCatching {
                json.decodeFromString<EpgFeed>(cacheFile.readText())
            }.getOrNull()
            if (cached != null && cached.channels.isNotEmpty()) {
                return@withContext cached
            }
        }
        runCatching {
            val raw = context.assets.open("seed_epg.json").bufferedReader(Charsets.UTF_8).use { it.readText() }
            json.decodeFromString<EpgFeed>(raw)
        }.getOrNull()?.takeIf { it.channels.isNotEmpty() }
    }

    suspend fun fetchRemoteEpg(forceBustCache: Boolean = false): EpgFeed? = withContext(Dispatchers.IO) {
        for (rawUrl in DefaultSeedConfig.epgUrls) {
            val url = if (forceBustCache) {
                val sep = if (rawUrl.contains("?")) "&" else "?"
                "${rawUrl}${sep}t=${System.currentTimeMillis()}"
            } else {
                rawUrl
            }
            val body = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", "PpFamilyTV/1.2 (Android TV)")
                    .header("Cache-Control", "no-cache")
                    .build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull() ?: continue

            val parsed = runCatching { json.decodeFromString<EpgFeed>(body) }.getOrNull()
            if (parsed != null && parsed.channels.isNotEmpty()) {
                runCatching { cacheFile.writeText(body) }
                return@withContext parsed
            }
        }
        null
    }

    companion object {
        fun findNowNext(
            programs: List<EpgProgram>?,
            nowSec: Long = System.currentTimeMillis() / 1000L
        ): EpgNowNext {
            if (programs.isNullOrEmpty()) return EpgNowNext()
            val current = programs.firstOrNull { nowSec in it.s until it.e }
            val next = if (current != null) {
                programs.firstOrNull { it.s >= current.e }
            } else {
                programs.firstOrNull { it.s > nowSec }
            }
            return EpgNowNext(current = current, next = next)
        }
    }
}
