package com.xcgcode.pptv.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.xcgcode.pptv.data.AppVersionInfo
import com.xcgcode.pptv.data.AspectMode
import com.xcgcode.pptv.data.Channel
import com.xcgcode.pptv.data.ChannelFeed
import com.xcgcode.pptv.data.ChannelGroup
import com.xcgcode.pptv.data.ChannelMode
import com.xcgcode.pptv.data.ChannelRepository
import com.xcgcode.pptv.data.DefaultSeedConfig
import com.xcgcode.pptv.data.PreferencesStore
import com.xcgcode.pptv.data.StreamSource
import com.xcgcode.pptv.player.TvPlayerController
import com.xcgcode.pptv.player.VirtualLoopEngine
import com.xcgcode.pptv.updater.AppUpdater
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class TvUiState(
    val showSplash: Boolean = true,
    val groups: List<ChannelGroup> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val currentGroupId: String = "",
    val currentChannel: Channel? = null,
    val currentSourceIndex: Int = 0,
    val currentSourceTotal: Int = 0,
    val currentSourceLabel: String = "",
    val currentEpisodeTitle: String = "",
    val showLoadingSpinner: Boolean = false,
    val playbackUnavailableHint: String? = null,
    val videoResolution: String = "",
    val networkBadge: String = "IPv4",
    val dramaCropClean: Boolean = true,
    val toastMessage: String? = null,
    val showDrawer: Boolean = false,
    val showOsd: Boolean = true,
    val showSettings: Boolean = false,
    val aspectMode: AspectMode = AspectMode.FIT,
    val customSourceUrl: String = "",
    val feedUpdatedAt: String = "",
    val feedSourceLabel: String = "",
    val availableUpdate: AppVersionInfo? = null,
    val updateDownloading: Boolean = false,
    val updateProgress: Float = 0f
)

class TvViewModel(application: Application) : AndroidViewModel(application) {

    private val preferencesStore = PreferencesStore(application)
    private val repository = ChannelRepository(application, preferencesStore)
    private val appUpdater = AppUpdater(application)

    private val _uiState = MutableStateFlow(TvUiState())
    val uiState: StateFlow<TvUiState> = _uiState.asStateFlow()

    private var rawFeed: ChannelFeed = ChannelFeed()
    private var orderedSourcesForCurrentChannel: List<StreamSource> = emptyList()
    private var currentVirtualEpisodeIndex: Int = 0
    private var triedFallbackLiveForVirtualLoop: Boolean = false
    private var consecutiveFailures: Int = 0
    private var deviceIpv6Prefix: String? = null

    private var osdHideJob: Job? = null
    private var toastHideJob: Job? = null
    private var loadingDelayJob: Job? = null
    private var playDebounceJob: Job? = null

    val playerController: TvPlayerController = TvPlayerController(
        context = application,
        scope = viewModelScope,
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
                    preferencesStore.savePreferredSourceUrl(ch.id, src.url)
                }
            }
            scheduleOsdHide()
        },
        onBuffering = {
            scheduleLoadingSpinner()
        },
        onStreamError = { _ ->
            // 100% 静默切下一条线路，绝不在页面上弹出技术错误码
            handlePlaybackFailureSilently()
        },
        onEnded = {
            handleStreamEnded()
        }
    )

    init {
        refreshNetworkStatus()
        observePreferences()
        bootstrapFeed()
        checkUpdateSilently()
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
        _uiState.update { it.copy(networkBadge = badge) }
    }

    fun dismissSplash() {
        _uiState.update { it.copy(showSplash = false) }
        scheduleOsdHide()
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
            preferencesStore.dramaCropCleanFlow.collect { enabled ->
                _uiState.update { it.copy(dramaCropClean = enabled) }
            }
        }
        viewModelScope.launch {
            preferencesStore.customSourceUrlFlow.collect { url ->
                _uiState.update { it.copy(customSourceUrl = url) }
            }
        }
    }

    private fun bootstrapFeed() {
        viewModelScope.launch {
            // 1. 优先读本地缓存，没有缓存则立即读取 APK 内置全量源（0 延迟开箱即用，绝不空屏）
            val local = repository.loadCachedFeed() ?: repository.loadBundledSeedFeed()
            if (local != null) {
                applyFeed(local.feed, local.sourceUrl, autoStart = true)
            }

            // 2. 后台静默拉取云端最新实时源，平滑更新频道线路
            val remote = repository.fetchRemoteFeed(forceBustCache = false)
            if (remote != null) {
                applyFeed(remote.feed, remote.sourceUrl, autoStart = local == null)
            }
        }
    }

    fun refreshRemoteFeed() {
        viewModelScope.launch {
            showToast("正在同步最新频道源...")
            refreshNetworkStatus()
            preferencesStore.clearPreferredSources()
            val remote = repository.fetchRemoteFeed(forceBustCache = true)
            if (remote != null) {
                applyFeed(remote.feed, remote.sourceUrl, autoStart = _uiState.value.currentChannel == null)
                showToast("频道源已更新")
            } else {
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

        if (autoStart) {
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
        // 联通(2408:) / 电信(240e:) 跨网连中国移动专网(2409:)会被限死成几帧，必须避开
        if (lower.contains("://[2409:") && prefix != "2409:") return true
        if (lower.contains("://[2408:") && prefix != "2408:") return true
        if (lower.contains("://[240e:") && prefix != "240e:") return true
        return false
    }

    private fun buildOrderedSources(channel: Channel, preferredUrl: String?): List<StreamSource> {
        val raw = channel.sources
        if (raw.isEmpty()) return emptyList()

        val v4 = raw.filter { !it.isIpv6 }
        val sameCarrierV6 = raw.filter { it.isIpv6 && !isCrossCarrierIpv6(it.url) }
        val crossCarrierV6 = raw.filter { it.isIpv6 && isCrossCarrierIpv6(it.url) }

        // 运营商感知智能排序：
        // 1. 优先三网高速实测 IPv4 与同运营商 IPv6；
        // 2. 跨运营商专网 IPv6（如联通连移动 2409:）绝不优先，仅在无其他线路时做最后兜底。
        val ordered = if (deviceIpv6Prefix == "2409:" && sameCarrierV6.isNotEmpty()) {
            sameCarrierV6 + v4
        } else {
            val primary = v4 + sameCarrierV6
            if (primary.isNotEmpty()) primary else crossCarrierV6
        }

        val pref = ordered.firstOrNull { it.url == preferredUrl }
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
        val resolvedGroupId = groupId.ifBlank {
            _uiState.value.groups.firstOrNull { g ->
                g.id != DefaultSeedConfig.FAVORITE_GROUP_ID && g.channels.any { it.id == channel.id }
            }?.id.orEmpty()
        }

        // 立即更新 OSD，让连续上下翻台零卡顿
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

            // 每次切台动态刷新网络与运营商状态
            refreshNetworkStatus()

            consecutiveFailures = 0
            triedFallbackLiveForVirtualLoop = false
            val preferredUrl = preferencesStore.getPreferredSourceUrl(channel.id)
            orderedSourcesForCurrentChannel = buildOrderedSources(channel, preferredUrl)

            preferencesStore.saveLastPlayed(channel.id, resolvedGroupId)
            startCurrentChannelPlayback(channel, 0)
        }
    }

    private fun startCurrentChannelPlayback(channel: Channel, sourceIndex: Int) {
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null && !triedFallbackLiveForVirtualLoop) {
            val pos = VirtualLoopEngine.resolveCurrentPosition(channel.virtualLoop)
            if (pos != null) {
                currentVirtualEpisodeIndex = pos.episodeIndex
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
                    timeoutMs = 5500L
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

        _uiState.update {
            it.copy(
                currentSourceIndex = sourceIndex,
                currentSourceTotal = sources.size,
                currentSourceLabel = source.label,
                playbackUnavailableHint = null
            )
        }
        playerController.playStream(
            url = source.url,
            headers = source.headers,
            startPositionMs = 0L,
            timeoutMs = 4500L
        )
    }

    private fun handlePlaybackFailureSilently() {
        val state = _uiState.value
        val channel = state.currentChannel ?: return

        // 1. 经典剧伪轮播模式：先尝试切下一集，再静默降级到备用直播源
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null && !triedFallbackLiveForVirtualLoop) {
            if (consecutiveFailures < 2) {
                val next = VirtualLoopEngine.nextEpisode(channel.virtualLoop, currentVirtualEpisodeIndex)
                if (next != null) {
                    consecutiveFailures++
                    currentVirtualEpisodeIndex = next.episodeIndex
                    _uiState.update { it.copy(currentEpisodeTitle = next.episode.title) }
                    playerController.playStream(next.episode.url, next.episode.headers, 0L, 5500L)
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

        // 2. 普通直播多线路：完全静默依次尝试下一条线路，绝不弹窗报技术错
        val sources = orderedSourcesForCurrentChannel
        val totalSources = sources.size
        if (totalSources > 1 && consecutiveFailures < totalSources - 1) {
            consecutiveFailures++
            val nextIndex = (state.currentSourceIndex + 1) % totalSources
            val nextSource = sources[nextIndex]
            _uiState.update {
                it.copy(
                    currentSourceIndex = nextIndex,
                    currentSourceTotal = totalSources,
                    currentSourceLabel = nextSource.label,
                    playbackUnavailableHint = null
                )
            }
            playerController.playStream(nextSource.url, nextSource.headers, 0L, 4500L)
        } else {
            cancelLoadingSpinner()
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
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = next.episode.title,
                        showOsd = true
                    )
                }
                playerController.playStream(next.episode.url, next.episode.headers, 0L, 5500L)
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

        // 经典剧轮播支持左右键切换上下集
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null && !triedFallbackLiveForVirtualLoop) {
            val eps = channel.virtualLoop.episodes
            if (eps.isNotEmpty()) {
                consecutiveFailures = 0
                val nextIdx = ((currentVirtualEpisodeIndex + delta) % eps.size + eps.size) % eps.size
                val targetEp = eps[nextIdx]
                currentVirtualEpisodeIndex = nextIdx
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = targetEp.title,
                        playbackUnavailableHint = null,
                        showOsd = true
                    )
                }
                playerController.playStream(targetEp.url, targetEp.headers, 0L, 5500L)
                scheduleOsdHide()
                return
            }
        }

        val sources = orderedSourcesForCurrentChannel
        if (sources.isEmpty()) return
        consecutiveFailures = 0
        val nextIdx = ((state.currentSourceIndex + delta) % sources.size + sources.size) % sources.size
        _uiState.update { it.copy(showOsd = true, playbackUnavailableHint = null) }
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

    fun cycleAspectMode() {
        val modes = AspectMode.entries
        val next = modes[(_uiState.value.aspectMode.ordinal + 1) % modes.size]
        viewModelScope.launch {
            preferencesStore.setAspectMode(next)
            showToast("画面比例：${next.label}")
        }
    }

    fun toggleDramaCropClean() {
        val next = !_uiState.value.dramaCropClean
        viewModelScope.launch {
            preferencesStore.setDramaCropClean(next)
            showToast(if (next) "已开启经典剧纯净裁边（隐藏边缘横幅）" else "已关闭经典剧纯净裁边")
        }
    }

    fun saveCustomSourceUrl(url: String) {
        viewModelScope.launch {
            preferencesStore.setCustomSourceUrl(url)
            refreshRemoteFeed()
        }
    }

    fun checkUpdateSilently(showNoUpdateToast: Boolean = false) {
        viewModelScope.launch {
            val update = appUpdater.checkForUpdate()
            if (update != null) {
                _uiState.update { it.copy(availableUpdate = update) }
            } else if (showNoUpdateToast) {
                showToast("当前已是最新版本")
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
                appUpdater.launchInstaller(file)
            } else {
                _uiState.update { it.copy(updateDownloading = false) }
                showToast("下载更新包失败，请稍后重试")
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

    override fun onCleared() {
        super.onCleared()
        playerController.release()
    }
}
