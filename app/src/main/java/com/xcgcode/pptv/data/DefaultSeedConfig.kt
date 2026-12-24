package com.xcgcode.pptv.data

import com.xcgcode.pptv.BuildConfig

/**
 * 开箱即用默认配置：
 * 1. 优先拉取你的 Cloudflare Worker 加速地址（配置在 GitHub Secrets: PP_TV_WORKER_URL）
 * 2. 兜底使用 jsDelivr CDN 与 GitHub Raw 直连
 * 3. 如果首次启动断网或拉取失败，提供内置基础频道骨架避免空屏
 */
object DefaultSeedConfig {
    const val FAVORITE_GROUP_ID = "__favorites__"
    const val FAVORITE_GROUP_NAME = "我的收藏"

    val defaultSourceUrls: List<String> by lazy {
        buildList {
            val worker = BuildConfig.WORKER_BASE_URL.trim().trimEnd('/')
            if (worker.isNotBlank()) {
                add("$worker/channels.json")
                add("$worker/live.m3u")
            }
            val repo = BuildConfig.GITHUB_REPO
            add("https://cdn.jsdelivr.net/gh/$repo@main/sources/dist/channels.json")
            add("https://fastly.jsdelivr.net/gh/$repo@main/sources/dist/channels.json")
            add("https://raw.githubusercontent.com/$repo/main/sources/dist/channels.json")
            add("https://cdn.jsdelivr.net/gh/$repo@main/sources/dist/live.m3u")
        }
    }

    val versionCheckUrls: List<String> by lazy {
        buildList {
            val worker = BuildConfig.WORKER_BASE_URL.trim().trimEnd('/')
            if (worker.isNotBlank()) {
                add("$worker/version.json")
            }
            val repo = BuildConfig.GITHUB_REPO
            add("https://cdn.jsdelivr.net/gh/$repo@main/sources/dist/version.json")
            add("https://raw.githubusercontent.com/$repo/main/sources/dist/version.json")
        }
    }

    /**
     * 仅在无缓存且全部远端拉取失败时作为冷启动兜底提示频道
     */
    fun fallbackSeedFeed(): ChannelFeed {
        return ChannelFeed(
            version = 1,
            updatedAt = "seed",
            groups = listOf(
                ChannelGroup(
                    id = "cctv",
                    name = "央视频道",
                    channels = listOf(
                        Channel(
                            id = "cctv1",
                            name = "CCTV-1 综合",
                            group = "央视频道",
                            number = 1,
                            sources = listOf(
                                StreamSource(
                                    url = "http://[2409:8087:1a01:df::7005]/ottrrs.hl.chinamobile.com/PLTV/88888888/224/3221226016/index.m3u8",
                                    label = "IPv6 备用",
                                    isIpv6 = true
                                )
                            )
                        )
                    )
                )
            )
        )
    }
}
