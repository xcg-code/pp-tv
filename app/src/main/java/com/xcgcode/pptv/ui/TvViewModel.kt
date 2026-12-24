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
    val groups: List<ChannelGroup> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val currentGroupId: String = "",
    val currentChannel: Channel? = null,
    val currentSourceIndex: Int = 0,
    val currentEpisodeTitle: String = "",
    val isBuffering: Boolean = true,
    val videoResolution: String = "",
    val statusMessage: String = "正在加载频道...",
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
    private var currentVirtualEpisodeIndex: Int = 0
    private var consecutiveFailures: Int = 0
    private var osdHideJob: Job? = null
    private var toastHideJob: Job? = null

    val playerController: TvPlayerController = TvPlayerController(
        context = application,
        scope = viewModelScope,
        onReady = { width, height ->
            consecutiveFailures = 0
            val res = if (width > 0 && height > 0) "${width}x${height}" else ""
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    videoResolution = res,
                    statusMessage = ""
                )
            }
            val ch = _uiState.value.currentChannel
            val src = ch?.sources?.getOrNull(_uiState.value.currentSourceIndex)
            if (ch != null && src != null) {
                viewModelScope.launch {
                    preferencesStore.savePreferredSourceUrl(ch.id, src.url)
                }
            }
            scheduleOsdHide()
        },
        onBuffering = {
            _uiState.update { it.copy(isBuffering = true) }
        },
        onStreamError = { reason ->
            handlePlaybackFailure(reason)
        },
        onEnded = {
            handleStreamEnded()
        }
    )

    init {
        observePreferences()
        bootstrapFeed()
        checkUpdateSilently()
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
            preferencesStore.customSourceUrlFlow.collect { url ->
                _uiState.update { it.copy(customSourceUrl = url) }
            }
        }
    }

    private fun bootstrapFeed() {
        viewModelScope.launch {
            // 1. 优先读本地缓存，实现秒开
            val cached = repository.loadCachedFeed()
            if (cached != null) {
                applyFeed(cached.feed, cached.sourceUrl, autoStart = true)
            }

            // 2. 后台拉取最新云端源，更新频道与线路
            val remote = repository.fetchRemoteFeed()
            if (remote != null) {
                applyFeed(remote.feed, remote.sourceUrl, autoStart = cached == null)
                if (cached != null) {
                    showToast("频道源已同步至最新")
                }
            } else if (cached == null) {
                applyFeed(DefaultSeedConfig.fallbackSeedFeed(), "内置兜底源", autoStart = true)
                showToast("云端源暂不可达，已启用内置兜底源")
            }
        }
    }

    fun refreshRemoteFeed() {
        viewModelScope.launch {
            showToast("正在刷新最新直播源...")
            val remote = repository.fetchRemoteFeed()
            if (remote != null) {
                applyFeed(remote.feed, remote.sourceUrl, autoStart = _uiState.value.currentChannel == null)
                showToast("直播源刷新成功")
            } else {
                showToast("刷新失败，请检查网络连接")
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
                playChannel(targetChannel, targetGroupId)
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

    fun playChannel(channel: Channel, groupId: String = _uiState.value.currentGroupId) {
        viewModelScope.launch {
            consecutiveFailures = 0
            val preferredUrl = preferencesStore.getPreferredSourceUrl(channel.id)
            val startIndex = channel.sources.indexOfFirst { it.url == preferredUrl }
                .takeIf { it >= 0 } ?: 0

            val resolvedGroupId = groupId.ifBlank {
                _uiState.value.groups.firstOrNull { g ->
                    g.id != DefaultSeedConfig.FAVORITE_GROUP_ID && g.channels.any { it.id == channel.id }
                }?.id.orEmpty()
            }

            _uiState.update {
                it.copy(
                    currentChannel = channel,
                    currentGroupId = resolvedGroupId,
                    currentSourceIndex = startIndex,
                    currentEpisodeTitle = "",
                    isBuffering = true,
                    videoResolution = "",
                    statusMessage = "正在连接 ${channel.name}...",
                    showDrawer = false,
                    showOsd = true
                )
            }
            preferencesStore.saveLastPlayed(channel.id, resolvedGroupId)
            startCurrentChannelPlayback(channel, startIndex)
            scheduleOsdHide()
        }
    }

    private fun startCurrentChannelPlayback(channel: Channel, sourceIndex: Int) {
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null) {
            val pos = VirtualLoopEngine.resolveCurrentPosition(channel.virtualLoop)
            if (pos != null) {
                currentVirtualEpisodeIndex = pos.episodeIndex
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = pos.episode.title,
                        statusMessage = "正在同步轮播：${pos.episode.title}"
                    )
                }
                playerController.playStream(
                    url = pos.episode.url,
                    headers = pos.episode.headers,
                    startPositionMs = pos.positionMs,
                    timeoutMs = 8000L
                )
                return
            }
        }

        val source = channel.sources.getOrNull(sourceIndex)
        if (source == null) {
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    statusMessage = "该频道暂无可用线路，请按菜单刷新源"
                )
            }
            return
        }

        _uiState.update {
            it.copy(
                currentSourceIndex = sourceIndex,
                statusMessage = "正在连接 ${channel.name}（${source.label}）..."
            )
        }
        playerController.playStream(
            url = source.url,
            headers = source.headers,
            startPositionMs = 0L,
            timeoutMs = 6000L
        )
    }

    private fun handlePlaybackFailure(reason: String) {
        val state = _uiState.value
        val channel = state.currentChannel ?: return

        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null) {
            val next = VirtualLoopEngine.nextEpisode(channel.virtualLoop, currentVirtualEpisodeIndex)
            if (next != null && consecutiveFailures < 2) {
                consecutiveFailures++
                currentVirtualEpisodeIndex = next.episodeIndex
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = next.episode.title,
                        statusMessage = "当前集异常($reason)，自动切下一集..."
                    )
                }
                playerController.playStream(next.episode.url, next.episode.headers, 0L, 8000L)
                return
            }
        }

        val totalSources = channel.sources.size
        if (totalSources > 1 && consecutiveFailures < totalSources - 1) {
            consecutiveFailures++
            val nextIndex = (state.currentSourceIndex + 1) % totalSources
            val nextSource = channel.sources[nextIndex]
            _uiState.update {
                it.copy(
                    currentSourceIndex = nextIndex,
                    isBuffering = true,
                    showOsd = true,
                    statusMessage = "线路异常($reason)，自动切换 ${nextSource.label} (${nextIndex + 1}/$totalSources)"
                )
            }
            playerController.playStream(nextSource.url, nextSource.headers, 0L, 6000L)
        } else {
            _uiState.update {
                it.copy(
                    isBuffering = false,
                    showOsd = true,
                    statusMessage = "所有线路暂不可播($reason)，请按上下键换台或按菜单刷新源"
                )
            }
        }
    }

    private fun handleStreamEnded() {
        val channel = _uiState.value.currentChannel ?: return
        if (channel.mode == ChannelMode.VIRTUAL_LOOP && channel.virtualLoop != null) {
            val next = VirtualLoopEngine.nextEpisode(channel.virtualLoop, currentVirtualEpisodeIndex)
            if (next != null) {
                currentVirtualEpisodeIndex = next.episodeIndex
                _uiState.update {
                    it.copy(
                        currentEpisodeTitle = next.episode.title,
                        showOsd = true
                    )
                }
                playerController.playStream(next.episode.url, next.episode.headers, 0L, 8000L)
                scheduleOsdHide()
            }
        } else {
            // 直播流意外结束时自动尝试下一线路/重连
            handlePlaybackFailure("流已中断")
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
        playChannel(list[nextIdx], activeGroup.id)
    }

    fun switchSourceOffset(delta: Int) {
        val state = _uiState.value
        val channel = state.currentChannel ?: return
        if (channel.sources.size <= 1) {
            showToast("当前频道仅有一条线路")
            return
        }
        consecutiveFailures = 0
        val nextIdx = ((state.currentSourceIndex + delta) % channel.sources.size + channel.sources.size) % channel.sources.size
        _uiState.update { it.copy(showOsd = true, isBuffering = true) }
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

    fun showOsdTemporarily() {
        _uiState.update { it.copy(showOsd = true) }
        scheduleOsdHide()
    }

    fun cycleAspectMode() {
        val modes = AspectMode.entries
        val next = modes[(_uiState.value.aspectMode.ordinal + 1) % modes.size]
        viewModelScope.launch {
            preferencesStore.setAspectMode(next)
            showToast("画面比例：${next.label}")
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
            delay(2600L)
            _uiState.update { it.copy(toastMessage = null) }
        }
    }

    private fun scheduleOsdHide() {
        osdHideJob?.cancel()
        osdHideJob = viewModelScope.launch {
            delay(4500L)
            _uiState.update { it.copy(showOsd = false) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        playerController.release()
    }
}
