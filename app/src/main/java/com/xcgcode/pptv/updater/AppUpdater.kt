package com.xcgcode.pptv.updater

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import com.xcgcode.pptv.BuildConfig
import com.xcgcode.pptv.data.AppVersionInfo
import com.xcgcode.pptv.data.DefaultSeedConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val info: AppVersionInfo, val sourceHost: String) : UpdateCheckResult
    data class UpToDate(val remoteVersion: String, val sourceHost: String) : UpdateCheckResult
    data class Failed(val reason: String) : UpdateCheckResult
}

/**
 * 优先返回 IPv4 地址，避免纯 IPv4 家庭宽带（如海信电视）在连接 Cloudflare / GitHub 代理时
 * 卡在不可达的 IPv6 AAAA 握手而导致检查更新超时。
 */
private object Ipv4FirstDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val all = Dns.SYSTEM.lookup(hostname)
        val v4 = all.filterIsInstance<Inet4Address>()
        return if (v4.isNotEmpty()) v4 + all.filterNot { it is Inet4Address } else all
    }
}

class AppUpdater(
    private val context: Context,
    private val onLog: (String, String) -> Unit = { _, _ -> }
) {

    private val json = Json { ignoreUnknownKeys = true }

    private val checkClient = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val client = OkHttpClient.Builder()
        .dns(Ipv4FirstDns)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private data class MirrorFetchResult(
        val host: String,
        val info: AppVersionInfo?,
        val error: String?
    )

    /**
     * 并发竞速查询所有镜像与 CDN 节点的 version.json：
     * - 任何节点响应新版后再给其余快节点 900ms 汇合窗口，确保始终拿到最高版本号；
     * - 明确区分「已是最新」与「网络/镜像全部失败」，不再把超时误报为已是最新。
     */
    suspend fun checkForUpdate(): UpdateCheckResult = withContext(Dispatchers.IO) {
        val urls = DefaultSeedConfig.versionCheckUrls
        if (urls.isEmpty()) return@withContext UpdateCheckResult.Failed("未配置更新源")
        val ts = System.currentTimeMillis()

        val result = withTimeoutOrNull(10_500L) {
            coroutineScope {
                val resultChan = Channel<MirrorFetchResult>(capacity = urls.size)
                val jobs = urls.map { rawUrl ->
                    launch(Dispatchers.IO) {
                        val res = fetchSingleVersion(rawUrl, ts)
                        resultChan.trySend(res)
                    }
                }

                var bestInfo: AppVersionInfo? = null
                var bestHost = ""
                var received = 0
                var firstUpdateFoundAtMs = 0L

                while (received < urls.size) {
                    val waitMs = if (firstUpdateFoundAtMs > 0L) {
                        (900L - (System.currentTimeMillis() - firstUpdateFoundAtMs)).coerceAtLeast(1L)
                    } else {
                        9_500L
                    }
                    val item = withTimeoutOrNull(waitMs) { resultChan.receive() } ?: break
                    received++
                    val info = item.info
                    if (info != null && info.apkUrl.isNotBlank()) {
                        if (bestInfo == null || isStrictlyHigher(info, bestInfo)) {
                            bestInfo = info
                            bestHost = item.host
                        }
                        if (isNewerThanLocal(info) && firstUpdateFoundAtMs == 0L) {
                            firstUpdateFoundAtMs = System.currentTimeMillis()
                        }
                    }
                }
                jobs.forEach { it.cancel() }

                val finalBest = bestInfo
                when {
                    finalBest == null -> {
                        onLog("UPDATE", "检查失败：全部 ${urls.size} 个更新镜像无有效响应")
                        UpdateCheckResult.Failed("所有更新镜像均超时或不可达")
                    }
                    isNewerThanLocal(finalBest) -> {
                        onLog("UPDATE", "发现新版本 v${finalBest.versionName}(code=${finalBest.versionCode}) from=$bestHost")
                        UpdateCheckResult.UpdateAvailable(finalBest, bestHost)
                    }
                    else -> {
                        onLog("UPDATE", "已是最新：云端 v${finalBest.versionName}(code=${finalBest.versionCode}) 本机 v${BuildConfig.VERSION_NAME}(code=${BuildConfig.VERSION_CODE}) from=$bestHost")
                        UpdateCheckResult.UpToDate(finalBest.versionName, bestHost)
                    }
                }
            }
        }
        result ?: UpdateCheckResult.Failed("检查更新超时").also {
            onLog("UPDATE", "检查更新整体超时(10.5s)")
        }
    }

    private fun isNewerThanLocal(remote: AppVersionInfo): Boolean {
        if (remote.versionCode > BuildConfig.VERSION_CODE) return true
        return compareSemVer(remote.versionName, BuildConfig.VERSION_NAME) > 0
    }

    private fun isStrictlyHigher(a: AppVersionInfo, b: AppVersionInfo): Boolean {
        if (a.versionCode != b.versionCode) return a.versionCode > b.versionCode
        return compareSemVer(a.versionName, b.versionName) > 0
    }

    private fun compareSemVer(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").removePrefix("V").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").removePrefix("V").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    private fun fetchSingleVersion(rawUrl: String, ts: Long): MirrorFetchResult {
        val host = runCatching { URI(rawUrl).host.orEmpty() }.getOrDefault(rawUrl)
        val sep = if (rawUrl.contains("?")) "&" else "?"
        val url = "${rawUrl}${sep}t=$ts"
        val startMs = System.currentTimeMillis()
        return runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "PpFamilyTV/${BuildConfig.VERSION_NAME}")
                .header("Cache-Control", "no-cache")
                .build()
            checkClient.newCall(request).execute().use { resp ->
                val cost = System.currentTimeMillis() - startMs
                if (!resp.isSuccessful) {
                    onLog("UPDATE", "镜像失败 $host HTTP ${resp.code} (${cost}ms)")
                    return@use MirrorFetchResult(host, null, "HTTP ${resp.code}")
                }
                val bodyText = resp.body?.string().orEmpty()
                val parsed = runCatching { json.decodeFromString<AppVersionInfo>(bodyText) }.getOrNull()
                if (parsed == null) {
                    onLog("UPDATE", "镜像返回非JSON $host (${cost}ms)")
                    MirrorFetchResult(host, null, "invalid_json")
                } else {
                    onLog("UPDATE", "镜像响应 $host v${parsed.versionName}(code=${parsed.versionCode}) ${cost}ms")
                    MirrorFetchResult(host, parsed, null)
                }
            }
        }.getOrElse { err ->
            val cost = System.currentTimeMillis() - startMs
            onLog("UPDATE", "镜像异常 $host ${err.javaClass.simpleName} (${cost}ms)")
            MirrorFetchResult(host, null, err.javaClass.simpleName)
        }
    }

    suspend fun downloadApk(
        apkUrl: String,
        onProgress: (Float) -> Unit
    ): File? = withContext(Dispatchers.IO) {
        val candidates = buildList {
            if (apkUrl.startsWith("https://github.com/")) {
                add("https://gh-proxy.org/$apkUrl")
                add("https://ghproxy.net/$apkUrl")
                add("https://gh-proxy.com/$apkUrl")
                add("https://hk.gh-proxy.com/$apkUrl")
            }
            add(apkUrl)
        }.distinct()

        candidates.forEachIndexed { idx, targetUrl ->
            val hasMore = idx < candidates.lastIndex
            onProgress(0f)
            val downloaded = downloadSingleUrl(targetUrl, allowSlowAbort = hasMore, onProgress = onProgress)
            if (downloaded != null) {
                return@withContext downloaded
            }
        }
        onLog("UPDATE", "所有镜像均下载或校验失败")
        null
    }

    private fun resolveUpdateDir(): File {
        val bases = listOfNotNull(context.externalCacheDir, context.cacheDir, context.filesDir)
        for (base in bases) {
            val dir = File(base, "updates")
            if (dir.exists() || dir.mkdirs()) {
                return dir
            }
        }
        return File(context.cacheDir, "updates").apply { mkdirs() }
    }

    private fun downloadSingleUrl(
        url: String,
        allowSlowAbort: Boolean,
        onProgress: (Float) -> Unit
    ): File? {
        val dir = resolveUpdateDir()
        val tmpFile = File(dir, "pp-tv-update.apk.tmp")
        val target = File(dir, "pp-tv-update.apk")
        if (tmpFile.exists()) tmpFile.delete()

        val result = runCatching {
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", "PpFamilyTV/${BuildConfig.VERSION_NAME}")
                .header("Accept-Encoding", "identity")
                .build()

            var expectedBytes = -1L
            var downloaded = 0L

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    onLog("UPDATE", "镜像HTTP ${response.code}: $url")
                    return@runCatching null
                }
                val contentType = response.header("Content-Type").orEmpty().lowercase()
                if (contentType.contains("text/html") || contentType.contains("application/json")) {
                    onLog("UPDATE", "镜像返回非安装包($contentType): $url")
                    return@runCatching null
                }
                val body = response.body ?: return@runCatching null
                expectedBytes = body.contentLength()
                val buffer = ByteArray(32 * 1024)
                val startMs = System.currentTimeMillis()

                body.byteStream().use { input ->
                    tmpFile.outputStream().use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (expectedBytes > 0L) {
                                onProgress((downloaded.toFloat() / expectedBytes.toFloat()).coerceIn(0f, 1f))
                            }
                            // 若还有备用镜像且下载超 3.5 秒均速低于 80KB/s，立即放弃慢节点切换高速镜像
                            if (allowSlowAbort && expectedBytes > 0L && downloaded < expectedBytes) {
                                val elapsedMs = System.currentTimeMillis() - startMs
                                if (elapsedMs >= 3500L) {
                                    val kbps = (downloaded / 1024.0) / (elapsedMs / 1000.0)
                                    if (kbps < 80.0) {
                                        onLog("UPDATE", "慢速熔断(${kbps.toInt()}KB/s): $url")
                                        return@runCatching null
                                    }
                                }
                            }
                        }
                        output.flush()
                    }
                }
            }

            // 完整四重校验（大小 + ZIP头 + ZIP目录 + 系统PackageManager预解析），彻底杜绝“解析软件包出问题”
            val invalidReason = validateApkFile(tmpFile, expectedBytes)
            if (invalidReason != null) {
                onLog("UPDATE", "APK校验失败($invalidReason): $url")
                tmpFile.delete()
                return@runCatching null
            }

            if (target.exists()) target.delete()
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
            onProgress(1f)
            onLog("UPDATE", "下载并校验通过(${target.length()}B): $url")
            target
        }.onFailure { err ->
            onLog("UPDATE", "下载异常(${err.javaClass.simpleName}): $url")
            tmpFile.delete()
        }.getOrNull()

        if (result == null && tmpFile.exists()) {
            tmpFile.delete()
        }
        return result
    }

    /**
     * 校验下载完成的 APK 是否完整且可被本机系统解析；返回 null 表示完全合法。
     */
    private fun validateApkFile(file: File, expectedBytes: Long): String? {
        if (!file.exists()) return "文件不存在"
        val actualSize = file.length()
        if (actualSize < 500_000L) {
            return "文件过小(${actualSize}B)"
        }
        if (expectedBytes > 0L && actualSize != expectedBytes) {
            return "下载截断($actualSize/$expectedBytes)"
        }

        // 1. 校验 ZIP 魔数 PK\x03\x04（排除代理错误 HTML 页）
        val header = ByteArray(4)
        val headerRead = runCatching {
            FileInputStream(file).use { it.read(header) }
        }.getOrDefault(-1)
        if (headerRead < 4 ||
            header[0] != 0x50.toByte() ||
            header[1] != 0x4B.toByte() ||
            header[2] != 0x03.toByte() ||
            header[3] != 0x04.toByte()
        ) {
            return "非APK文件头"
        }

        // 2. 校验 ZIP 中央目录与核心条目（即便 chunked 传输无 Content-Length 也能捕获截断）
        val zipError = runCatching {
            ZipFile(file).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") == null) {
                    "缺少AndroidManifest.xml"
                } else if (zip.getEntry("classes.dex") == null) {
                    "缺少classes.dex"
                } else {
                    null
                }
            }
        }.getOrElse { e -> "ZIP结构损坏(${e.javaClass.simpleName})" }
        if (zipError != null) return zipError

        // 3. 调用系统 PackageManager 预解析安装包，确保 Android 电视安装器可无错解析
        val pkgInfo = runCatching {
            getArchivePackageInfo(file.absolutePath)
        }.getOrNull() ?: return "系统预解析失败"

        if (pkgInfo.packageName != context.packageName) {
            return "包名不匹配(${pkgInfo.packageName})"
        }
        return null
    }

    private fun getArchivePackageInfo(apkPath: String): PackageInfo? {
        val pm = context.packageManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(apkPath, 0)
        }
    }

    fun launchInstaller(apkFile: File): Boolean {
        if (!apkFile.exists() || !apkFile.canRead()) {
            onLog("UPDATE", "拉起安装失败: 文件不可读 ${apkFile.absolutePath}")
            return false
        }
        val uri = runCatching {
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile
            )
        }.onFailure { err ->
            onLog("UPDATE", "FileProvider构造URI失败: ${err.message}")
        }.getOrNull() ?: return false

        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        grantReadPermissionToInstallers(viewIntent, uri)

        val launchedView = runCatching {
            context.startActivity(viewIntent)
            true
        }.onFailure { err ->
            onLog("UPDATE", "ACTION_VIEW安装器拉起失败: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
        if (launchedView) {
            onLog("UPDATE", "已拉起系统安装器(ACTION_VIEW): ${apkFile.name}")
            return true
        }

        @Suppress("DEPRECATION")
        val fallbackIntent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            data = uri
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        }
        grantReadPermissionToInstallers(fallbackIntent, uri)

        return runCatching {
            context.startActivity(fallbackIntent)
            onLog("UPDATE", "已拉起系统安装器(INSTALL_PACKAGE): ${apkFile.name}")
            true
        }.onFailure { err ->
            onLog("UPDATE", "兜底安装器拉起失败: ${err.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    private fun grantReadPermissionToInstallers(intent: Intent, uri: Uri) {
        val pm = context.packageManager
        val targets = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrDefault(emptyList())

        for (info in targets) {
            val pkg = info.activityInfo?.packageName ?: continue
            runCatching {
                context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }
}
