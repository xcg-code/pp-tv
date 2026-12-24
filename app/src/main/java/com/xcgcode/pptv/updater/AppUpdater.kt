package com.xcgcode.pptv.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.xcgcode.pptv.BuildConfig
import com.xcgcode.pptv.data.AppVersionInfo
import com.xcgcode.pptv.data.DefaultSeedConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

class AppUpdater(private val context: Context) {

    private val json = Json { ignoreUnknownKeys = true }

    private val checkClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun checkForUpdate(): AppVersionInfo? = withContext(Dispatchers.IO) {
        var latestFound: AppVersionInfo? = null
        val ts = System.currentTimeMillis()

        for (rawUrl in DefaultSeedConfig.versionCheckUrls) {
            val sep = if (rawUrl.contains("?")) "&" else "?"
            val url = "${rawUrl}${sep}t=$ts"
            val text = runCatching {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", "PpFamilyTV/${BuildConfig.VERSION_NAME}")
                    .header("Cache-Control", "no-cache")
                    .build()
                checkClient.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    resp.body?.string()
                }
            }.getOrNull() ?: continue

            val info = runCatching { json.decodeFromString<AppVersionInfo>(text) }.getOrNull()
                ?: continue

            if (info.apkUrl.isNotBlank() &&
                (latestFound == null || info.versionCode > latestFound.versionCode)
            ) {
                latestFound = info
            }
        }

        latestFound?.takeIf { it.versionCode > BuildConfig.VERSION_CODE }
    }

    suspend fun downloadApk(
        apkUrl: String,
        onProgress: (Float) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val candidates = buildList {
            if (apkUrl.startsWith("https://github.com/")) {
                add("https://hk.gh-proxy.com/$apkUrl")
                add("https://gh-proxy.org/$apkUrl")
                add("https://gh-proxy.com/$apkUrl")
                add("https://ghproxy.net/$apkUrl")
            }
            add(apkUrl)
        }.distinct()

        candidates.forEachIndexed { idx, targetUrl ->
            val hasMore = idx < candidates.lastIndex
            onProgress(0f)
            val downloaded = downloadSingleUrl(targetUrl, allowSlowAbort = hasMore, onProgress = onProgress)
            if (downloaded != null && downloaded.length() > 100_000L) {
                return@withContext downloaded
            }
        }
        null
    }

    private fun downloadSingleUrl(
        url: String,
        allowSlowAbort: Boolean,
        onProgress: (Float) -> Unit
    ): File? {
        return runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val target = File(dir, "pp-tv-update.apk")
            if (target.exists()) target.delete()

            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "PpFamilyTV/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@runCatching null
                val body = response.body ?: return@runCatching null
                val totalBytes = body.contentLength()
                var downloaded = 0L
                val buffer = ByteArray(32 * 1024)
                val startMs = System.currentTimeMillis()

                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress((downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f))
                            }
                            // 若还有备用镜像且下载超 3.5 秒均速低于 80KB/s，立即放弃慢节点切换高速镜像
                            if (allowSlowAbort && totalBytes > 0L && downloaded < totalBytes) {
                                val elapsedMs = System.currentTimeMillis() - startMs
                                if (elapsedMs >= 3500L) {
                                    val kbps = (downloaded / 1024.0) / (elapsedMs / 1000.0)
                                    if (kbps < 80.0) {
                                        return@runCatching null
                                    }
                                }
                            }
                        }
                    }
                }
                if (totalBytes > 0L && downloaded < totalBytes) {
                    return@runCatching null
                }
            }
            onProgress(1f)
            target
        }.getOrNull()
    }

    fun launchInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }
}
