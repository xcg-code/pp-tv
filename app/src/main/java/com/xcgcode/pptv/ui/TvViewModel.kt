package com.xcgcode.pptv.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xcgcode.pptv.BuildConfig
import com.xcgcode.pptv.data.AppVersionInfo
import com.xcgcode.pptv.data.AspectMode
import com.xcgcode.pptv.data.Channel
import com.xcgcode.pptv.data.ChannelFeed
import com.xcgcode.pptv.data.ChannelGroup
import com.xcgcode.pptv.data.ChannelMode
import com.xcgcode.pptv.data.ChannelRepository
import com.xcgcode.pptv.data.DefaultSeedConfig
import com.xcgcode.pptv.data.DramaCropLevel
import com.xcgcode.pptv.data.PreferencesStore
import com.xcgcode.pptv.data.StreamSource
import com.xcgcode.pptv.debug.DebugLanServer
import com.xcgcode.pptv.debug.DebugLiveMetrics
import com.xcgcode.pptv.debug.DebugLogCollector
import com.xcgcode.pptv.player.TvPlayerController
import com.xcgcode.pptv.player.VirtualLoopEngine
import com.xcgcode.pptv.updater.AppUpdater
import com.xcgcode.pptv.updater.UpdateCheckResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class AppDestination {
    HOME,
    LIVE_TV,
    ENTERTAINMENT_HUB,
    RICHMAN,
    ARCHERY_TV,
    ARCHERY_PHONE
}

data class TvUiState(
    val showSplash: Boolean = true,
    val destination: AppDestination = AppDestination.HOME,
    val groups: List<ChannelGroup> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val currentGroupId: String = "",
    val currentChannel: Channel? = null,
    val currentSourceIndex: Int = 0,
    val currentSourceTotal: Int = 0,
    val currentSourceLabel: String = "",
    val currentEpisodeTitle: String = "",
    val digitInput: String = "",
    val digitMatchedName: String = "",
    val showLoadingSpinner: Boolean = false,
    val playbackUnavailableHint: String? = null,
    val videoResolution: String = "",
    val networkBadge: String = "IPv4",
    val dramaCropLevel: DramaCropLevel = DramaCropLevel.STANDARD,
    val debugMode: Boolean = false,
    val showDebugExport: Boolean = false,
    val debugLanUrl: String? = null,
    val debugMetrics: DebugLiveMetrics = DebugLiveMetrics(),
    val toastMessage: String? = null,
    val showDrawer: Boolean = false,
    val showOsd: Boolean = true,
    val showSettings: Boolean = false,
    val aspectMode: AspectMode = AspectMode.FIT,
    val customSourceUrl: String = "",
    val feedUpdatedAt: String = "",
    val feedSourceLabel: String = "",
    val availableUpdate: AppVersionInfo? = null,
    val checkingUpdate: Boolean = false,
    val updateCheckHint: String = "",
    val updateDownloading: Boolean = false,
    val updateProgress: Float = 0f
)

class TvViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesStore = PreferencesStore(application)
    private val repository = ChannelRepository(application, preferencesStore)
    private val debugCollector = DebugLogCollector()
    private val appUpdater = AppUpdater(application) { tag, msg ->
        debugCollector.log(tag, msg)
    }

    private val _uiState = MutableStateFlow(TvUiState())
    val uiState: StateFlow<TvUiState> = _uiState.asStateFlow()

    private var rawFeed: ChannelFeed = ChannelFeed()
    private var orderedSourcesForCurrentChannel: List<StreamSource> = emptyList()
    private var currentVirtualEpisodeIndex: Int = 0
    private var useOfficialLiveForDrama: Boolean = false
    private var triedFallbackLiveForVirtualLoop: Boolean = false
    private var consecutiveFailures: Int = 0
    private var deviceIpv6Prefix: String? = null
    // 域名级短时熔断冷却表（host -> 冷却截止 elapsedRealtime ms），避免同一慢节点在连续换台时反复卡 4 秒
    private val hostCooldownUntilMs = mutableMapOf<String, Long>()
    private val hostCooldownDurationMs = 5 * 60 * 1000L

    private var osdHideJob: Job? = null
    private var toastHideJob: Job? = null
    private var loadingDelayJob: Job? = null
    private var playDebounceJob: Job? = null
    private var digitCommitJob: Job? = null
    private var prefetchJob: Job? = null
    private var updateCheckJob: Job? = null
    private var prefetchedForChannelId: String? = null

    private val debugLanServer = DebugLanServer(
        scope = viewModelScope,
        reportProvider = { buildDiagnosticReport() }
    )

    val playerController: TvPlayerController = TvPlayerController(
        context = application,
        scope = viewModelScope,
        debugCollector = debugCollector,
        onReady = { width, height ->
            consecutiveFailures = 0
            cancelLoadingSpinner()
            val res = if (width > 0 && height > 0) "${width}x${height}" else ""
            _uiState.update {
                it.copy(
                    showLoadingSpinner = false,
                    playbackUnavailableHint = null,
                    videoResolution = res
                )
            }
            val ch = _uiState.value.currentChannel
            val src = orderedSourcesForCurrentChannel.getOrNull(_uiState.value.currentSourceIndex)
            if (ch != null && src != null && ch.mode == ChannelMode.LIVE) {
                viewModelScope.launch {
                    preferencesStore.savePreferredSourceUrl(preferredSourceKey(ch.id), src.url)
                }
            }
            if (ch != null && ch.mode == ChannelMode.VIRTUAL_LOOP) {
                scheduleAdjacentDramaPrefetch(ch)
            }
            scheduleOsdHide()
        },
        onBuffering = {
            scheduleLoadingSpinner()
        },
        onStreamError = { reason ->
            markCurrentSourceHostCooldown(reason)
            debugCollector.log("FAILOVER", "触发静默切线 reason=$reason")
            handlePlaybackFailureSilently()
        },
        onEnded = {
            handleStreamEnded()
        }
    )

    init {
        refreshNetworkStatus()
        observePreferences()
        observeDebugMetrics()
        playerController.prewarmConnections()
        bootstrapFeed()
        checkUpdateSilently()
    }

    private fun extractSourceHost(url: String): String {
        if (url.startsWith("migu://") || url.startsWith("huya://")) return ""
        return runCatching { Uri.parse(url).host.orEmpty().lowercase() }.getOrDefault("")
    }

    private fun isHostInCooldown(url: String): Boolean {
        val host = extractSourceHost(url)
        if (host.isBlank()) return false
        val until = hostCooldownUntilMs[host] ?: return false
        if (SystemClock.elapsedRealtime() < until) return true
        hostCooldownUntilMs.remove(host)
        return false
    }

    private fun markCurrentSourceHostCooldown(reason: String) {
        val ch = _uiState.value.currentChannel ?: return
        if (ch.mode == ChannelMode.VIRTUAL_LOOP && !useOfficialLiveForDrama && !triedFallbackLiveForVirtualLoop) return
        val src = orderedSourcesForCurrentChannel.getOrNull(_uiState.value.currentSourceIndex) ?: return
        val host = extractSourceHost(src.url)
        if (host.isBlank()) return
        hostCooldownUntilMs[host] = SystemClock.elapsedRealtime() + hostCooldownDurationMs
        debugCollector.log("COOLDOWN", "域名 $host 熔断降权5分钟 (reason=$reason)")
    }

    private fun preferredSourceKey(channelId: String): String {
        return "${_uiState.value.networkBadge}_$channelId"
    }

    private fun refreshNetworkStatus() {
        val prefix = playerController.detectGlobalIpv6Prefix()
        deviceIpv6Prefix = prefix
        val badge = when (prefix) {
            "2408:" -> "联通IPv6"
            "2409:" -> "移动IPv6"
            "240e:" -> "电信IPv6"
            null -> "IPv4"
            else -> "IPv6"
        }
        val changed = _uiState.value.networkBadge != badge
        _uiState.update { it.copy(networkBadge = badge) }
        if (changed) {
            hostCooldownUntilMs.clear()
            debugCollector.log("NET", "网络状态=$badge ipv6Prefix=${prefix ?: "none"}")
        }
    }

    fun dismissSplash() {
        _uiState.update { it.copy(showSplash = false) }
        scheduleOsdHide()
    }

    private fun observeDebugMetrics() {
        viewModelScope.launch {
            debugCollector.metrics.collect { m ->
                _uiState.update { it.copy(debugMetrics = m) }
            }
        }
    }

    private fun observePreferences() {
        viewModelScope.launch {
            preferencesStore.favoriteIdsFlow.collect { favs ->
                _uiState.update { it.copy(favoriteIds = favs) }
                rebuildGroups()
            }
        }
        viewModelScope.launch {
            preferencesStore.aspectModeFlow.collect { mode ->
                _uiState.update { it.copy(aspectMode = mode) }
            }
        }
        viewModelScope.launch {
            preferencesStore.dramaCropLevelFlow.collect { level ->
                _uiState.update { it.copy(dramaCropLevel = level) }
            }
        }
        viewModelScope.launch {
            preferencesStore.customSourceUrlFlow.collect { url ->
                _uiState.update { it.copy(customSourceUrl = url) }
            }
        }
        viewModelScope.launch {
            preferencesStore.debugModeFlow.collect { enabled ->
                _uiState.update { it.copy(debugMode = enabled) }
            }
        }
    }

    private fun bootstrapFeed() {
        viewModelScope.launch {
            val local = repository.loadBestLocalFeed()
            if (local != null) {
                debugCollector.log("FEED", "本地加载: ${local.sourceUrl} updatedAt=${local.feed.updatedAt}")
                applyFeed(local.feed, local.sourceUrl, autoStart = _uiState.value.destination == AppDestination.LIVE_TV)
            }

            val remote = repository.fetchRemoteFeed(forceBustCache = false)
            if (remote != null) {
                debugCollector.log("FEED", "云端同步: ${remote.sourceUrl} updatedAt=${remote.feed.updatedAt}")
                applyFeed(
                    remote.feed,
                    remote.sourceUrl,
                    autoStart = local == null && _uiState.value.destination == AppDestination.LIVE_TV
                )
            } else {
                debugCollector.log("FEED", "云端同步跳过/暂不可达，沿用本地源")
            }
        }
    }

    fun refreshRemoteFeed() {
        viewModelScope.launch {
            showToast("正在同步最新频道源...")
            refreshNetworkStatus()
            hostCooldownUntilMs.clear()
            preferencesStore.clearPreferredSources()
            val remote = repository.fetchRemoteFeed(forceBustCache = true)
            if (remote != null) {
                debugCollector.log("FEED", "手动刷新成功: ${remote.sourceUrl} updatedAt=${remote.feed.updatedAt}")
                applyFeed(remote.feed, remote.sourceUrl, autoStart = _uiState.value.currentChannel == null)
                showToast("频道源已更新")
            } else {
                debugCollector.log("FEED", "手动刷新失败")
                showToast("暂无法连接更新服务，请稍后再试")
            }
        }
    }

    private suspend fun applyFeed(feed: ChannelFeed, sourceLabel: String, autoStart: Boolean) {
        rawFeed = feed
        _uiState.update {
            it.copy(
                feedUpdatedAt = feed.updatedAt,
                feedSourceLabel = sourceLabel
            )
        }
        rebuildGroups()

        if (autoStart && _uiState.value.destination == AppDestination.LIVE_TV) {
            startLastPlayedChannel()
        }
    }

    private suspend fun startLastPlayedChannel() {
        val (lastChId, lastGroupId) = preferencesStore.getLastPlayed()
        val groups = _uiState.value.groups
        val allChannels = groups
            .filter { it.id != DefaultSeedConfig.FAVORITE_GROUP_ID }
            .flatMap { it.channels }

        val targetChannel = allChannels.firstOrNull { it.id == lastChId }
            ?: allChannels.firstOrNull()

        if (targetChannel != null) {
            val targetGroupId = groups.firstOrNull { it.id == lastGroupId }?.id
                ?: groups.firstOrNull { g -> g.channels.any { it.id == targetChannel.id } }?.id
                ?: ""
            playChannel(targetChannel, targetGroupId, debounceMs = 0L)
        }
    }

    fun navigateTo(dest: AppDestination) {
        val prev = _uiState.value.destination
        if (prev == dest) return
        if (dest != AppDestination.LIVE_TV) {
            prefetchJob?.cancel()
            playDebounceJob?.cancel()
            playerController.pause()
            debugLanServer.stop()
            _uiState.update {
                it.copy(
                    destination = dest,
                    showDrawer = false,
                    showSettings = false,
                    showDebugExport = false,
                    debugLanUrl = null
                )
            }
        } else {
            _uiState.update { it.copy(destination = AppDestination.LIVE_TV) }
            if (_uiState.value.currentChannel == null) {
                viewModelScope.launch { startLastPlayedChannel() }
            } else {
                playerController.resume()
            }
        }
    }

    fun resumeIfLiveTv() {
        if (_uiState.value.destination == AppDestination.LIVE_TV && _uiState.value.currentChannel != null) {
            playerController.resume()
        }
    }

    private fun rebuildGroups() {
        val favIds = _uiState.value.favoriteIds
        val allBaseChannels = rawFeed.groups.flatMap { it.channels }
        val favChannels = allBaseChannels.filter { it.id in favIds }.distinctBy { it.id }

        val favGroup = ChannelGroup(
            id = DefaultSeedConfig.FAVORITE_GROUP_ID,
            name = DefaultSeedConfig.FAVORITE_GROUP_NAME,
            channels = favChannels
        )
        val merged = buildList {
            add(favGroup)
            addAll(rawFeed.groups)
        }
        _uiState.update { it.copy(groups = merged) }
    }

    private fun isCrossCarrierIpv6(url: String): Boolean {
        val prefix = deviceIpv6Prefix ?: return true
        val lower = url.lowercase()
        if (lower.contains("://[2409:") && prefix != "2409:") return true
        if (lower.contains("://[2408:") && prefix != "2408:") return true
        if (lower.contains("://[240e:") && prefix != "240e:") return true
        return false
    }

    private fun sourceQualityRank(source: StreamSource): Int {
        val label = source.label.lowercase()
        val url = source.url.lowercase()
        return when {
            url.startsWith("migu://sd/") || label.contains("极速") ||
                label.contains("流畅") || label.contains("480") ||
                url.contains("480p") || url.contains("360p") -> 480
            url.startsWith("migu://hd/") || label.contains("720") || url.contains("/720p/") -> 720
            label.contains("4k") || label.contains("2160") ||
                url.contains("2160p") || url.contains("channel4k") || url.contains("jsws4k") -> 2160
            url.contains("/bfgd/") -> 680
            label.contains("1080") || label.contains("蓝光") ||
                url.contains("1080") ||
                url.contains("bestv.cn") || url.contains("hebtv.com") ||
                url.contains("/pltv/") -> 1080
            label.contains("高清") -> 720
            else -> 700
        }
    }

    private fun buildOrderedSources(channel: Channel, preferredUrl: String?): List<StreamSource> {
        val raw = channel.sources
        if (raw.isEmpty()) return emptyList()

        val v4 = raw.filter { !it.isIpv6 }
        val sameCarrierV6 = raw.filter { it.isIpv6 && !isCrossCarrierIpv6(it.url) }
        val crossCarrierV6 = raw.filter { it.isIpv6 && isCrossCarrierIpv6(it.url) }

        // 清晰度优先 + 逐级降级（4K -> 1080P -> 720P -> 极速流畅），同时严格避开跨运营商 IPv6 限速
        val usable = if (v4.isNotEmpty() || sameCarrierV6.isNotEmpty()) {
            (sameCarrierV6 + v4).ifEmpty { v4 }
        } else {
            crossCarrierV6
        }

        val ordered = usable
            .withIndex()
            .sortedWith(
                compareBy<IndexedValue<StreamSource>> { isHostInCooldown(it.value.url) }
                    .thenByDescending { sourceQualityRank(it.value) }
                    .thenByDescending { it.value.priority }
                    .thenBy { it.index }
            )
            .map { it.value }

        // 仅当记忆源未熔断且属于当前可用线路最高清晰度档位时才置顶；
        val healthy = ordered.filterNot { isHostInCooldown(it.url) }.ifEmpty { ordered }
        val maxRank = healthy.maxOfOrNull { sourceQualityRank(it) } ?: 0
        val pref = healthy.firstOrNull { it.url == preferredUrl && sourceQualityRank(it) >= maxRank }
        return if (pref != null) {
            listOf(pref) + ordered.filter { it.url != preferredUrl }
        } else {
            ordered
        }
    }

    fun playChannel(
        channel: Channel,
        groupId: String = _uiState.value.currentGroupId,
        debounceMs: Long = 0L
    ) {
        playDebounceJob?.cancel()
        prefetchJob?.cancel()
        prefetchedForChannelId = null
        val resolvedGroupId = groupId.ifBlank {
            _uiState.value.groups.firstOrNull { g ->
                g.id != DefaultSeedConfig.FAVORITE_GROUP_ID && g.channels.any { it.id == channel.id }
            }?.id.orEmpty()
        }

        _uiState.update {
            it.copy(
                currentChannel = channel,
                currentGroupId = resolvedGroupId,
                currentSourceIndex = 0,
                currentSourceTotal = channel.sources.size,
                currentSourceLabel = channel.sources.firstOrNull()?.label.orEmpty(),
                currentEpisodeTitle = "",
                playbackUnavailableHint = null,
                videoResolution = "",
                showDrawer = false,
                showOsd = true
            )
        }
        scheduleOsdHide()

        playDebounceJob = viewModelScope.launch {
            if (debounceMs > 0L) delay(debounceMs)

            refreshNetworkStatus()

            consecutiveFailures = 0
            triedFallbackLiveForVirtualLoop = false
            val preferredUrl = preferencesStore.getPreferredSourceUrl(preferredSourceKey(channel.id))
            orderedSourcesForCurrentChannel = buildOrderedSources(channel, preferredUrl)
            // 经典剧若配有虎牙等官方零广告轮播间（huya://），优先直连官方无广直播，下播时无缝回退全集点播轮播
            useOfficialLiveForDrama = channel.mode == ChannelMode.VIRTUAL_LOOP &&
                orderedSourcesForCurrentChannel.any { it.url.startsWith("huya://") }
            if (useOfficialLiveForDrama) {
                orderedSourcesForCurrentChannel = orderedSourcesForCurrentChannel.sortedByDescending {
                    it.url.startsWith("huya://")
                }
            }

            val summary = orderedSourcesForCurrentChannel.take(5).joinToString(" | ") {
                "Q${sourceQualityRank(it)}:${it.label}"
            }
            debugCollector.log(
                "CHANNEL",
                "切台 ${channel.name}(${channel.id}) net=${_uiState.value.networkBadge} lines=[$summary]"
            )

            preferencesStore.saveLastPlayed(channel.id, resolvedGroupId)
            startCurrentChannelPlayback(channel, 0)
        }
    }

    private fun startCurrentChannelPlayback(channel: Channel, sourceIndex: Int) {
        if (channel.mode == ChannelMode.VIRTUAL_LOOP &&
            channel.virtualLoop != null &&
            !useOfficialLiveForDrama &&
            !triedFallbackLiveForVirtualLoop
        ) {
            val pos = VirtualLoopEngine.resolveCurrentPosition(channel.virtualLoop)
            if (pos != null) {
                currentVirtualEpisodeIndex = pos.episodeIndex
                debugCollector.resetForNewStream(channel.name, "24h轮播 · ${pos.episode.title}")
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = pos.episode.title,
                        currentSourceTotal = 0,
                        currentSourceLabel = "24h高清轮播",
                        playbackUnavailableHint = null
                    )
                }
                playerController.playStream(
                    url = pos.episode.url,
                    headers = pos.episode.headers,
                    startPositionMs = pos.positionMs,
                    timeoutMs = 7500L
                )
                return
            }
        }

        val sources = orderedSourcesForCurrentChannel
        val source = sources.getOrNull(sourceIndex)
        if (source == null) {
            cancelLoadingSpinner()
            _uiState.update {
                it.copy(
                    showLoadingSpinner = false,
                    playbackUnavailableHint = "当前频道暂不可用，请按上下键换台"
                )
            }
            return
        }

        debugCollector.resetForNewStream(channel.name, "${source.label} (${sourceIndex + 1}/${sources.size})")
        _uiState.update {
            it.copy(
                currentSourceIndex = sourceIndex,
                currentSourceTotal = sources.size,
                currentSourceLabel = source.label,
                playbackUnavailableHint = null
            )
        }
        val hasFallback = sourceIndex < sources.lastIndex
        val connectTimeoutMs = if (hasFallback && sourceQualityRank(source) >= 1080) 4200L else 5500L
        playerController.playStream(
            url = source.url,
            headers = source.headers,
            startPositionMs = 0L,
            timeoutMs = connectTimeoutMs
        )
    }

    private fun handlePlaybackFailureSilently() {
        val state = _uiState.value
        val channel = state.currentChannel ?: return

        // 0. 经典剧优先官方无广轮播间（huya://）失败时，先尝试下一间，全部下播后无缝切回 24h 全集点播轮播
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && useOfficialLiveForDrama) {
            val huyaSources = orderedSourcesForCurrentChannel.filter { it.url.startsWith("huya://") }
            val nextIdx = state.currentSourceIndex + 1
            if (nextIdx < huyaSources.size) {
                val nextSrc = huyaSources[nextIdx]
                debugCollector.resetForNewStream(channel.name, "${nextSrc.label} (${nextIdx + 1}/${orderedSourcesForCurrentChannel.size})")
                _uiState.update {
                    it.copy(
                        currentSourceIndex = nextIdx,
                        currentSourceLabel = nextSrc.label,
                        playbackUnavailableHint = null
                    )
                }
                playerController.playStream(nextSrc.url, nextSrc.headers, 0L, 5000L)
                return
            }
            useOfficialLiveForDrama = false
            consecutiveFailures = 0
            debugCollector.log("DRAMA", "官方无广轮播间暂不可用，无缝回退 24h 全集轮播")
            startCurrentChannelPlayback(channel, 0)
            return
        }

        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null && !triedFallbackLiveForVirtualLoop) {
            if (consecutiveFailures < 2) {
                val next = VirtualLoopEngine.nextEpisode(channel.virtualLoop, currentVirtualEpisodeIndex)
                if (next != null) {
                    consecutiveFailures++
                    currentVirtualEpisodeIndex = next.episodeIndex
                    debugCollector.resetForNewStream(channel.name, "24h轮播 · ${next.episode.title}")
                    _uiState.update { it.copy(currentEpisodeTitle = next.episode.title) }
                    playerController.playStream(next.episode.url, next.episode.headers, 0L, 6000L)
                    return
                }
            }
            if (orderedSourcesForCurrentChannel.isNotEmpty()) {
                triedFallbackLiveForVirtualLoop = true
                consecutiveFailures = 0
                startCurrentChannelPlayback(channel, 0)
                return
            }
        }

        val sources = orderedSourcesForCurrentChannel
        val totalSources = sources.size
        if (totalSources > 1 && consecutiveFailures < totalSources - 1) {
            consecutiveFailures++
            val nextIndex = (state.currentSourceIndex + 1) % totalSources
            val nextSource = sources[nextIndex]
            debugCollector.resetForNewStream(channel.name, "${nextSource.label} (${nextIndex + 1}/$totalSources)")
            _uiState.update {
                it.copy(
                    currentSourceIndex = nextIndex,
                    currentSourceTotal = totalSources,
                    currentSourceLabel = nextSource.label,
                    playbackUnavailableHint = null
                )
            }
            val hasFallback = consecutiveFailures < totalSources - 1
            val nextTimeoutMs = if (hasFallback && sourceQualityRank(nextSource) >= 1080) 4200L else 5500L
            playerController.playStream(nextSource.url, nextSource.headers, 0L, nextTimeoutMs)
        } else {
            cancelLoadingSpinner()
            debugCollector.log("FAILOVER", "频道 ${channel.name} 全部线路均失败")
            _uiState.update {
                it.copy(
                    showLoadingSpinner = false,
                    playbackUnavailableHint = "当前信号较弱，按上下键换台或按右键重试"
                )
            }
        }
    }

    private fun handleStreamEnded() {
        val channel = _uiState.value.currentChannel ?: return
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null && !triedFallbackLiveForVirtualLoop) {
            val next = VirtualLoopEngine.nextEpisode(channel.virtualLoop, currentVirtualEpisodeIndex)
            if (next != null) {
                currentVirtualEpisodeIndex = next.episodeIndex
                debugCollector.resetForNewStream(channel.name, "24h轮播 · ${next.episode.title}")
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = next.episode.title,
                        showOsd = true
                    )
                }
                playerController.playStream(next.episode.url, next.episode.headers, 0L, 6000L)
                scheduleOsdHide()
            }
        } else {
            handlePlaybackFailureSilently()
        }
    }

    fun switchChannelOffset(delta: Int) {
        val state = _uiState.value
        val activeGroup = state.groups.firstOrNull { it.id == state.currentGroupId }
            ?.takeIf { it.channels.isNotEmpty() }
            ?: state.groups.firstOrNull { it.channels.isNotEmpty() }
            ?: return

        val list = activeGroup.channels
        val curIdx = list.indexOfFirst { it.id == state.currentChannel?.id }.takeIf { it >= 0 } ?: 0
        val nextIdx = ((curIdx + delta) % list.size + list.size) % list.size
        playChannel(list[nextIdx], activeGroup.id, debounceMs = 200L)
    }

    fun switchSourceOrEpisodeOffset(delta: Int) {
        val state = _uiState.value
        val channel = state.currentChannel ?: return

        if (channel.mode == ChannelMode.VIRTUAL_LOOP &&
            channel.virtualLoop != null &&
            !useOfficialLiveForDrama &&
            !triedFallbackLiveForVirtualLoop
        ) {
            val eps = channel.virtualLoop.episodes
            if (eps.isNotEmpty()) {
                consecutiveFailures = 0
                val nextIdx = ((currentVirtualEpisodeIndex + delta) % eps.size + eps.size) % eps.size
                val targetEp = eps[nextIdx]
                currentVirtualEpisodeIndex = nextIdx
                debugCollector.resetForNewStream(channel.name, "24h轮播 · ${targetEp.title}")
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = targetEp.title,
                        playbackUnavailableHint = null,
                        showOsd = true
                    )
                }
                playerController.playStream(targetEp.url, targetEp.headers, 0L, 6000L)
                showToast("切换至：${targetEp.title}")
                scheduleOsdHide()
                return
            }
        }

        val sources = orderedSourcesForCurrentChannel
        if (sources.isEmpty()) return
        if (sources.size == 1) {
            _uiState.update { it.copy(showOsd = true) }
            showToast("当前频道仅 1 条可用线路")
            scheduleOsdHide()
            return
        }
        consecutiveFailures = 0
        val nextIdx = ((state.currentSourceIndex + delta) % sources.size + sources.size) % sources.size
        val nextSrc = sources[nextIdx]
        debugCollector.log("USER", "手动切换线路 -> ${nextIdx + 1}/${sources.size} (${nextSrc.label})")
        _uiState.update { it.copy(showOsd = true, playbackUnavailableHint = null) }
        showToast("切换线路：${nextSrc.label} (${nextIdx + 1}/${sources.size})")
        startCurrentChannelPlayback(channel, nextIdx)
        scheduleOsdHide()
    }

    fun toggleFavorite(channel: Channel) {
        viewModelScope.launch {
            val added = preferencesStore.toggleFavorite(channel.id)
            showToast(if (added) "已收藏：${channel.name}" else "已取消收藏：${channel.name}")
        }
    }

    fun toggleCurrentChannelFavorite() {
        _uiState.value.currentChannel?.let { toggleFavorite(it) }
    }

    fun openDrawer() {
        _uiState.update { it.copy(showDrawer = true, showSettings = false) }
    }

    fun closeDrawer() {
        _uiState.update { it.copy(showDrawer = false) }
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettings = true, showDrawer = false) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettings = false) }
    }

    fun toggleDebugMode() {
        val next = !_uiState.value.debugMode
        viewModelScope.launch {
            preferencesStore.setDebugMode(next)
            debugCollector.log("DEBUG", "调试诊断浮窗=${if (next) "开启" else "关闭"}")
            showToast(if (next) "已开启调试诊断浮窗" else "已关闭调试诊断浮窗")
        }
    }

    fun openDebugExport() {
        viewModelScope.launch {
            val lanUrl = debugLanServer.start()
            debugCollector.log("DEBUG", "导出局域网服务: ${lanUrl ?: "未获取到局域网IP"}")
            _uiState.update {
                it.copy(
                    showSettings = false,
                    showDrawer = false,
                    showDebugExport = true,
                    debugLanUrl = lanUrl
                )
            }
        }
    }

    fun closeDebugExport() {
        debugLanServer.stop()
        _uiState.update { it.copy(showDebugExport = false, debugLanUrl = null) }
    }

    fun copyDebugLogsToClipboard() {
        val report = buildDiagnosticReport()
        val cm = getApplication<Application>().getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("pp-tv-debug-log", report))
            showToast("诊断日志已复制到剪贴板")
        } else {
            showToast("当前设备不支持剪贴板，请扫码打开局域网地址复制")
        }
    }

    fun clearDebugLogs() {
        debugCollector.clear()
        showToast("已清空历史诊断日志")
    }

    private fun buildDiagnosticReport(): String {
        val st = _uiState.value
        return debugCollector.buildReport(
            networkBadge = st.networkBadge,
            ipv6Prefix = deviceIpv6Prefix,
            feedUpdatedAt = st.feedUpdatedAt,
            feedSource = st.feedSourceLabel
        )
    }

    fun cycleAspectMode() {
        val modes = AspectMode.entries
        val next = modes[(_uiState.value.aspectMode.ordinal + 1) % modes.size]
        viewModelScope.launch {
            preferencesStore.setAspectMode(next)
            showToast("画面比例：${next.label}")
        }
    }

    fun cycleDramaCropLevel() {
        val levels = DramaCropLevel.entries
        val next = levels[(_uiState.value.dramaCropLevel.ordinal + 1) % levels.size]
        viewModelScope.launch {
            preferencesStore.setDramaCropLevel(next)
            val msg = if (next == DramaCropLevel.OFF) {
                "已关闭经典剧纯净裁边"
            } else {
                "经典剧纯净裁边：${next.label}"
            }
            showToast(msg)
        }
    }

    fun onDigitPressed(digit: Int) {
        if (digit !in 0..9) return
        val prev = _uiState.value.digitInput
        val next = if (prev.length >= 3) digit.toString() else prev + digit.toString()
        val matched = findChannelByNumber(next.toIntOrNull())
        _uiState.update {
            it.copy(
                digitInput = next,
                digitMatchedName = matched?.first?.name.orEmpty()
            )
        }
        digitCommitJob?.cancel()
        digitCommitJob = viewModelScope.launch {
            delay(1300L)
            commitDigitChannel()
        }
    }

    fun commitDigitChannel() {
        digitCommitJob?.cancel()
        digitCommitJob = null
        val raw = _uiState.value.digitInput
        if (raw.isBlank()) return
        _uiState.update { it.copy(digitInput = "", digitMatchedName = "") }
        val num = raw.toIntOrNull() ?: return
        val matched = findChannelByNumber(num)
        if (matched != null) {
            playChannel(matched.first, matched.second, debounceMs = 0L)
        } else {
            showToast("暂无 $num 号频道")
        }
    }

    fun clearDigitInput() {
        digitCommitJob?.cancel()
        digitCommitJob = null
        _uiState.update { it.copy(digitInput = "", digitMatchedName = "") }
    }

    private fun findChannelByNumber(number: Int?): Pair<Channel, String>? {
        if (number == null || number <= 0) return null
        for (group in _uiState.value.groups) {
            if (group.id == DefaultSeedConfig.FAVORITE_GROUP_ID) continue
            val ch = group.channels.firstOrNull { it.number == number }
            if (ch != null) return ch to group.id
        }
        return null
    }

    fun saveCustomSourceUrl(url: String) {
        viewModelScope.launch {
            preferencesStore.setCustomSourceUrl(url)
            refreshRemoteFeed()
        }
    }

    fun checkUpdateSilently(showNoUpdateToast: Boolean = false) {
        if (_uiState.value.checkingUpdate && !showNoUpdateToast) return
        updateCheckJob?.cancel()
        updateCheckJob = viewModelScope.launch {
            if (!showNoUpdateToast) {
                // 等待电视冷启动 Wi-Fi 与 DNS 就绪，避免 t=0ms 静默检查失败
                delay(900L)
            } else {
                _uiState.update {
                    it.copy(
                        checkingUpdate = true,
                        updateCheckHint = "正在并发连接 7 个高速镜像检查最新版本..."
                    )
                }
            }
            when (val res = appUpdater.checkForUpdate()) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val update = res.info
                    debugLanServer.stop()
                    _uiState.update {
                        it.copy(
                            checkingUpdate = false,
                            updateCheckHint = "发现新版本 v${update.versionName}",
                            showDrawer = false,
                            showSettings = false,
                            showDebugExport = false,
                            debugLanUrl = null,
                            availableUpdate = update
                        )
                    }
                }
                is UpdateCheckResult.UpToDate -> {
                    val hint = "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
                    _uiState.update {
                        it.copy(
                            checkingUpdate = false,
                            updateCheckHint = if (showNoUpdateToast) hint else it.updateCheckHint
                        )
                    }
                    if (showNoUpdateToast) {
                        showToast(hint)
                    }
                }
                is UpdateCheckResult.Failed -> {
                    val hint = "检查更新失败：${res.reason}，请再点一次重试"
                    _uiState.update {
                        it.copy(
                            checkingUpdate = false,
                            updateCheckHint = if (showNoUpdateToast) hint else it.updateCheckHint
                        )
                    }
                    if (showNoUpdateToast) {
                        showToast(hint)
                    }
                }
            }
        }
    }

    fun dismissUpdate() {
        _uiState.update { it.copy(availableUpdate = null, updateDownloading = false, updateProgress = 0f) }
    }

    fun startDownloadAndInstallUpdate() {
        val info = _uiState.value.availableUpdate ?: return
        if (_uiState.value.updateDownloading) return
        viewModelScope.launch {
            _uiState.update { it.copy(updateDownloading = true, updateProgress = 0f) }
            val file = appUpdater.downloadApk(info.apkUrl) { progress ->
                _uiState.update { it.copy(updateProgress = progress) }
            }
            if (file != null) {
                _uiState.update { it.copy(updateDownloading = false, availableUpdate = null) }
                val launched = appUpdater.launchInstaller(file)
                if (!launched) {
                    showToast("无法拉起系统安装器，请检查电视安装权限")
                }
            } else {
                _uiState.update { it.copy(updateDownloading = false) }
                showToast("更新包下载或校验失败，请重试")
            }
        }
    }

    fun showToast(message: String) {
        toastHideJob?.cancel()
        _uiState.update { it.copy(toastMessage = message) }
        toastHideJob = viewModelScope.launch {
            delay(2400L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun scheduleLoadingSpinner() {
        if (loadingDelayJob?.isActive == true) return
        loadingDelayJob = viewModelScope.launch {
            delay(500L)
            _uiState.update { it.copy(showLoadingSpinner = true) }
        }
    }

    private fun cancelLoadingSpinner() {
        loadingDelayJob?.cancel()
        loadingDelayJob = null
    }

    private fun scheduleOsdHide() {
        osdHideJob?.cancel()
        osdHideJob = viewModelScope.launch {
            delay(4000L)
            _uiState.update { it.copy(showOsd = false) }
        }
    }

    /**
     * 当前经典剧稳定出画后，后台静默预热相邻两部剧的当前集 m3u8 + 密钥 + 目标分片，
     * 避免抢占当前流带宽，同时让上下键切剧接近电视直播的秒开速度。
     */
    private fun scheduleAdjacentDramaPrefetch(current: Channel) {
        if (prefetchedForChannelId == current.id) return
        prefetchedForChannelId = current.id
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch {
            delay(1200L)
            val dramaGroup = _uiState.value.groups.firstOrNull { group ->
                group.id != DefaultSeedConfig.FAVORITE_GROUP_ID &&
                    group.channels.any { it.id == current.id }
            } ?: return@launch
            val list = dramaGroup.channels
            if (list.size <= 1) return@launch
            val idx = list.indexOfFirst { it.id == current.id }
            if (idx < 0) return@launch

            val nextCh = list[(idx + 1) % list.size]
            val prevCh = list[(idx - 1 + list.size) % list.size]
            val neighbors = listOf(nextCh, prevCh)
                .distinctBy { it.id }
                .filter { it.id != current.id }

            for (neighbor in neighbors) {
                if (_uiState.value.currentChannel?.id != current.id) break
                val vl = neighbor.virtualLoop ?: continue
                // 若该剧优先走虎牙官方直播间，无需预热点播分片
                if (neighbor.sources.any { it.url.startsWith("huya://") }) continue
                val pos = VirtualLoopEngine.resolveCurrentPosition(vl) ?: continue
                playerController.prefetchHlsVodAt(
                    m3u8Url = pos.episode.url,
                    positionMs = pos.positionMs,
                    label = "${neighbor.name} ${pos.episode.title}"
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        prefetchJob?.cancel()
        debugLanServer.stop()
        playerController.release()
    }
}
