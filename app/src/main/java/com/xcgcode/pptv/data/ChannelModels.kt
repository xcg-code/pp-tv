package com.xcgcode.pptv.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class ChannelFeed(
    val version: Int = 1,
    @SerialName("updated_at")
    val updatedAt: String = "",
    val groups: List<ChannelGroup> = emptyList()
)

@Serializable
data class ChannelGroup(
    val id: String,
    val name: String,
    val channels: List<Channel> = emptyList()
)

@Serializable
data class Channel(
    val id: String,
    val name: String,
    val group: String,
    val number: Int = 0,
    val mode: ChannelMode = ChannelMode.LIVE,
    val sources: List<StreamSource> = emptyList(),
    @SerialName("virtual_loop")
    val virtualLoop: VirtualLoopConfig? = null
)

@Serializable
enum class ChannelMode {
    @SerialName("live")
    LIVE,

    @SerialName("virtual_loop")
    VIRTUAL_LOOP
}

@Serializable
data class StreamSource(
    val url: String,
    val label: String = "默认线路",
    val headers: Map<String, String> = emptyMap(),
    val priority: Int = 0,
    @SerialName("is_ipv6")
    val isIpv6: Boolean = false
)

@Serializable
data class VirtualLoopConfig(
    @SerialName("epoch_sec")
    val epochSec: Long = 1767225600L, // 2026-01-01 00:00:00 UTC
    val episodes: List<VirtualLoopEpisode> = emptyList()
)

@Serializable
data class VirtualLoopEpisode(
    val title: String,
    val url: String,
    @SerialName("duration_sec")
    val durationSec: Long,
    val headers: Map<String, String> = emptyMap()
)

@Serializable
data class AppVersionInfo(
    @SerialName("version_code")
    val versionCode: Int,
    @SerialName("version_name")
    val versionName: String,
    @SerialName("apk_url")
    val apkUrl: String,
    @SerialName("changelog")
    val changelog: String = "",
    @SerialName("force_update")
    val forceUpdate: Boolean = false
)

enum class AspectMode(val label: String) {
    FIT("自适应"),
    FILL("全屏铺满"),
    ZOOM("裁剪放大")
}

enum class DramaCropLevel(val label: String, val scale: Float) {
    OFF("关闭", 1.0f),
    LIGHT("轻裁 1.08x", 1.08f),
    STANDARD("标准 1.13x", 1.13f),
    STRONG("强裁 1.18x", 1.18f)
}

@Serializable
data class EpgFeed(
    @SerialName("updated_at")
    val updatedAt: String = "",
    val channels: Map<String, List<EpgProgram>> = emptyMap()
)

@Serializable
data class EpgProgram(
    val s: Long,
    val e: Long,
    val t: String
)

data class EpgNowNext(
    val current: EpgProgram? = null,
    val next: EpgProgram? = null
)
