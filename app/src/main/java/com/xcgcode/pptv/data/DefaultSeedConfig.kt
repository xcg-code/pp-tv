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
            add("https://ghproxy.net/$rawChannels")
            add("https://gh-proxy.com/$rawChannels")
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
            add("https://ghproxy.net/$rawVersion")
            add("https://gh-proxy.com/$rawVersion")
            add(rawVersion)
        }
    }

    val epgUrls: List<String> by lazy {
        buildList {
            val worker = BuildConfig.WORKER_BASE_URL.trim().trimEnd('/')
            if (worker.isNotBlank()) {
                add("$worker/epg.json")
            }
            val repo = BuildConfig.GITHUB_REPO
            val rawEpg = "https://raw.githubusercontent.com/$repo/main/sources/dist/epg.json"
            add("https://ghproxy.net/$rawEpg")
            add("https://gh-proxy.com/$rawEpg")
            add(rawEpg)
        }
    }

    fun fallbackSeedFeed(): ChannelFeed = ChannelFeed()
}
