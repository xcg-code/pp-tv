package com.xcgcode.pptv.data

import com.xcgcode.pptv.BuildConfig

/**
 * 开箱即用默认配置：
 * 1. 优先拉取你的 Cloudflare Worker（若配置）与实时 GitHub Raw 加速节点（避免 jsDelivr @main 长期陈旧缓存）
 * 2. 同时 APK 内置打包了最新的 assets/seed_channels.json 全量频道，冷启动断网也能秒开全部频道
 */
object DefaultSeedConfig {
    const val FAVORITE_GROUP_ID = "__favorites__"
    const val FAVORITE_GROUP_NAME = "我的收藏"

    val defaultSourceUrls: List<String> by lazy {
        buildList {
            val worker = BuildConfig.WORKER_BASE_URL.trim().trimEnd('/')
            if (worker.isNotBlank()) {
                add("$worker/channels.json")
            }
            val repo = BuildConfig.GITHUB_REPO
            val rawChannels = "https://raw.githubusercontent.com/$repo/main/sources/dist/channels.json"
            add("https://gh-proxy.org/$rawChannels")
            add("https://ghproxy.net/$rawChannels")
            add("https://gh-proxy.com/$rawChannels")
            add("https://hk.gh-proxy.com/$rawChannels")
            add("https://cdn.jsdelivr.net/gh/$repo@main/sources/dist/channels.json")
            add(rawChannels)
        }
    }

    val versionCheckUrls: List<String> by lazy {
        buildList {
            val worker = BuildConfig.WORKER_BASE_URL.trim().trimEnd('/')
            if (worker.isNotBlank()) {
                add("$worker/version.json")
            }
            val repo = BuildConfig.GITHUB_REPO
            val rawVersion = "https://raw.githubusercontent.com/$repo/main/sources/dist/version.json"
            // 多家极速直连镜像 + 每次发版自动刷新的 jsDelivr CDN 并发竞速，确保国内 IPv4 电视稳定秒检
            add("https://gh-proxy.org/$rawVersion")
            add("https://ghproxy.net/$rawVersion")
            add("https://cdn.jsdelivr.net/gh/$repo@main/sources/dist/version.json")
            add("https://gcore.jsdelivr.net/gh/$repo@main/sources/dist/version.json")
            add("https://gh-proxy.com/$rawVersion")
            add("https://hk.gh-proxy.com/$rawVersion")
            add(rawVersion)
        }
    }

    fun fallbackSeedFeed(): ChannelFeed = ChannelFeed()
}
