package com.xcgcode.pptv.debug

import android.os.Build
import com.xcgcode.pptv.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

data class DebugLiveMetrics(
    val channelName: String = "",
    val sourceLabel: String = "",
    val finalHost: String = "",
    val videoCodec: String = "",
    val decoderName: String = "",
    val resolution: String = "",
    val bitrateKbps: Int = 0,
    val firstFrameMs: Long = 0L,
    val bufferedSec: Double = 0.0,
    val rebufferCount: Int = 0,
    val droppedFrames: Int = 0,
    val lastEvent: String = ""
)

class DebugLogCollector(private val maxEntries: Int = 240) {

    private val lock = Any()
    private val entries = ArrayDeque<String>(maxEntries + 8)
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _metrics = MutableStateFlow(DebugLiveMetrics())
    val metrics: StateFlow<DebugLiveMetrics> = _metrics.asStateFlow()

    fun log(tag: String, message: String) {
        val ts = synchronized(lock) { timeFmt.format(Date()) }
        val line = "$ts [$tag] $message"
        synchronized(lock) {
            if (entries.size >= maxEntries) {
                entries.removeFirst()
            }
            entries.addLast(line)
        }
        _metrics.update { it.copy(lastEvent = "[$tag] $message") }
    }

    fun resetForNewStream(channelName: String, sourceLabel: String) {
        _metrics.update {
            DebugLiveMetrics(
                channelName = channelName,
                sourceLabel = sourceLabel,
                lastEvent = it.lastEvent
            )
        }
    }

    fun updateMetrics(transform: (DebugLiveMetrics) -> DebugLiveMetrics) {
        _metrics.update(transform)
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
        log("DEBUG", "诊断日志已清空")
    }

    fun buildReport(
        networkBadge: String,
        ipv6Prefix: String?,
        feedUpdatedAt: String,
        feedSource: String
    ): String {
        val snap = _metrics.value
        val lines = synchronized(lock) { entries.toList() }
        val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("=== 皮皮家族TV 诊断报告 ===")
            appendLine("导出时间: $nowStr")
            appendLine("应用版本: v${BuildConfig.VERSION_NAME} (code=${BuildConfig.VERSION_CODE})")
            appendLine("设备型号: ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("网络状态: $networkBadge (ipv6Prefix=${ipv6Prefix ?: "none"})")
            appendLine("频道源: updatedAt=$feedUpdatedAt | from=$feedSource")
            appendLine("--- 当前播放指标 ---")
            appendLine("频道/线路: ${snap.channelName} | ${snap.sourceLabel}")
            appendLine("终态域名: ${snap.finalHost.ifBlank { "-" }}")
            appendLine("视频参数: ${snap.resolution.ifBlank { "-" }} | codec=${snap.videoCodec.ifBlank { "-" }} | bitrate=${snap.bitrateKbps}kbps | decoder=${snap.decoderName.ifBlank { "-" }}")
            appendLine("流畅度指标: firstFrame=${snap.firstFrameMs}ms | buffer=${"%.1f".format(Locale.US, snap.bufferedSec)}s | rebufferCount=${snap.rebufferCount} | droppedFrames=${snap.droppedFrames}")
            appendLine("--- 近期事件日志 (${lines.size} 条) ---")
            for (l in lines) {
                appendLine(l)
            }
        }
    }
}
