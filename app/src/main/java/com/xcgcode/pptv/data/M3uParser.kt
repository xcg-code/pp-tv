package com.xcgcode.pptv.data

import kotlinx.serialization.json.Json

object M3uParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }

    private val groupRegex = Regex("""group-title="([^"]*)"""")
    private val userAgentRegex = Regex("""http-user-agent="([^"]*)"""")
    private val referrerRegex = Regex("""http-referrer="([^"]*)"""")

    /**
     * 自动识别 JSON (channels.json) 或 M3U/TXT 直播源文本，统一转换为 ChannelFeed
     */
    fun parse(rawText: String): ChannelFeed {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return ChannelFeed()
        if (trimmed.startsWith("{")) {
            return runCatching {
                val feed = json.decodeFromString<ChannelFeed>(trimmed)
                assignChannelNumbers(feed)
            }.getOrDefault(ChannelFeed())
        }
        return if (trimmed.contains("#EXTM3U") || trimmed.contains("#EXTINF")) {
            parseM3u(trimmed)
        } else {
            parseTxtGenreFormat(trimmed)
        }
    }

    private fun parseM3u(content: String): ChannelFeed {
        val groupOrder = mutableListOf<String>()
        val groupChannelMap = linkedMapOf<String, LinkedHashMap<String, MutableList<StreamSource>>>()

        var pendingGroup = "默认频道"
        var pendingName = ""
        val pendingHeaders = mutableMapOf<String, String>()

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            when {
                line.startsWith("#EXTINF:") -> {
                    pendingHeaders.clear()
                    pendingGroup = groupRegex.find(line)?.groupValues?.get(1)?.ifBlank { "默认频道" } ?: "默认频道"
                    userAgentRegex.find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let {
                        pendingHeaders["User-Agent"] = it
                    }
                    referrerRegex.find(line)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let {
                        pendingHeaders["Referer"] = it
                    }
                    pendingName = line.substringAfterLast(",", "").trim().ifBlank { "未知频道" }
                }

                line.startsWith("#EXTVLCOPT:") -> {
                    val opt = line.removePrefix("#EXTVLCOPT:").trim()
                    when {
                        opt.startsWith("http-user-agent=") -> {
                            pendingHeaders["User-Agent"] = opt.removePrefix("http-user-agent=").trim()
                        }
                        opt.startsWith("http-referrer=") -> {
                            pendingHeaders["Referer"] = opt.removePrefix("http-referrer=").trim()
                        }
                    }
                }

                !line.startsWith("#") && pendingName.isNotBlank() -> {
                    if (pendingGroup !in groupOrder) groupOrder.add(pendingGroup)
                    val channelsInGroup = groupChannelMap.getOrPut(pendingGroup) { linkedMapOf() }
                    val sources = channelsInGroup.getOrPut(pendingName) { mutableListOf() }
                    val isIpv6 = line.contains("://[")
                    sources.add(
                        StreamSource(
                            url = line,
                            label = if (isIpv6) "IPv6 线路${sources.size + 1}" else "线路${sources.size + 1}",
                            headers = pendingHeaders.toMap(),
                            isIpv6 = isIpv6
                        )
                    )
                    pendingName = ""
                    pendingHeaders.clear()
                }
            }
        }

        return buildFeed(groupOrder, groupChannelMap)
    }

    private fun parseTxtGenreFormat(content: String): ChannelFeed {
        val groupOrder = mutableListOf<String>()
        val groupChannelMap = linkedMapOf<String, LinkedHashMap<String, MutableList<StreamSource>>>()
        var currentGroup = "默认频道"

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEach

            if (line.endsWith(",#genre#")) {
                currentGroup = line.removeSuffix(",#genre#").trim().ifBlank { "默认频道" }
                if (currentGroup !in groupOrder) groupOrder.add(currentGroup)
                return@forEach
            }

            val idx = line.indexOf(',')
            if (idx > 0 && idx < line.lastIndex) {
                val name = line.substring(0, idx).trim()
                val url = line.substring(idx + 1).trim()
                if (name.isNotBlank() && (url.startsWith("http") || url.startsWith("rtsp") || url.startsWith("rtmp"))) {
                    if (currentGroup !in groupOrder) groupOrder.add(currentGroup)
                    val channelsInGroup = groupChannelMap.getOrPut(currentGroup) { linkedMapOf() }
                    val sources = channelsInGroup.getOrPut(name) { mutableListOf() }
                    val isIpv6 = url.contains("://[")
                    sources.add(
                        StreamSource(
                            url = url,
                            label = if (isIpv6) "IPv6 线路${sources.size + 1}" else "线路${sources.size + 1}",
                            isIpv6 = isIpv6
                        )
                    )
                }
            }
        }

        return buildFeed(groupOrder, groupChannelMap)
    }

    private fun buildFeed(
        groupOrder: List<String>,
        groupChannelMap: Map<String, Map<String, List<StreamSource>>>
    ): ChannelFeed {
        var number = 1
        val groups = groupOrder.mapNotNull { groupName ->
            val channels = groupChannelMap[groupName]?.map { (chName, sources) ->
                val chId = "${groupName}_$chName".lowercase().replace(Regex("\\s+"), "_")
                Channel(
                    id = chId,
                    name = chName,
                    group = groupName,
                    number = number++,
                    sources = sources.distinctBy { it.url }
                )
            }.orEmpty()
            if (channels.isEmpty()) null else ChannelGroup(
                id = groupName.lowercase().replace(Regex("\\s+"), "_"),
                name = groupName,
                channels = channels
            )
        }
        return ChannelFeed(groups = groups)
    }

    private fun assignChannelNumbers(feed: ChannelFeed): ChannelFeed {
        var counter = 1
        val numberedGroups = feed.groups.map { group ->
            group.copy(
                channels = group.channels.map { ch ->
                    val assigned = if (ch.number > 0) ch.number else counter
                    counter = maxOf(counter + 1, assigned + 1)
                    ch.copy(number = assigned, group = ch.group.ifBlank { group.name })
                }
            )
        }
        return feed.copy(groups = numberedGroups)
    }
}
