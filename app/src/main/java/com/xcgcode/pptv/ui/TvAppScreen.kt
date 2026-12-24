package com.xcgcode.pptv.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.OptIn
import com.xcgcode.pptv.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.xcgcode.pptv.data.AspectMode
import com.xcgcode.pptv.data.ChannelMode

@OptIn(UnstableApi::class)
@Composable
fun TvAppScreen(
    viewModel: TvViewModel,
    onRequestExit: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val rootFocusRequester = remember { FocusRequester() }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }

    LaunchedEffect(state.showDrawer, state.showSettings, state.showDebugExport, state.availableUpdate) {
        if (!state.showDrawer && !state.showSettings && !state.showDebugExport && state.availableUpdate == null) {
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val keyCode = event.nativeKeyEvent.keyCode

                // 开屏页展示期间按任意键可提前跳过进入频道页
                if (state.showSplash) {
                    viewModel.dismissSplash()
                    return@onPreviewKeyEvent true
                }

                // 优先处理返回键
                if (keyCode == AndroidKeyEvent.KEYCODE_BACK || keyCode == AndroidKeyEvent.KEYCODE_ESCAPE) {
                    return@onPreviewKeyEvent when {
                        state.availableUpdate != null && !state.updateDownloading -> {
                            viewModel.dismissUpdate()
                            true
                        }
                        state.showDebugExport -> {
                            viewModel.closeDebugExport()
                            true
                        }
                        state.showSettings -> {
                            viewModel.closeSettings()
                            true
                        }
                        state.showDrawer -> {
                            viewModel.closeDrawer()
                            true
                        }
                        state.digitInput.isNotBlank() -> {
                            viewModel.clearDigitInput()
                            true
                        }
                        else -> {
                            val now = System.currentTimeMillis()
                            if (now - lastBackPressMs < 2000L) {
                                onRequestExit()
                            } else {
                                lastBackPressMs = now
                                viewModel.showToast("再按一次返回键退出皮皮家族TV")
                            }
                            true
                        }
                    }
                }

                // 弹窗打开时交由弹窗内部组件处理方向键
                if (state.showDrawer || state.showSettings || state.showDebugExport || state.availableUpdate != null) {
                    if (keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        viewModel.openSettings()
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }

                // 主播放界面快捷键
                when (keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_UP,
                    AndroidKeyEvent.KEYCODE_CHANNEL_UP -> {
                        viewModel.switchChannelOffset(-1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN,
                    AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> {
                        viewModel.switchChannelOffset(1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> {
                        viewModel.switchSourceOrEpisodeOffset(-1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> {
                        viewModel.switchSourceOrEpisodeOffset(1)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER -> {
                        if (state.digitInput.isNotBlank()) {
                            viewModel.commitDigitChannel()
                        } else {
                            viewModel.openDrawer()
                        }
                        true
                    }
                    in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> {
                        viewModel.onDigitPressed(keyCode - AndroidKeyEvent.KEYCODE_0)
                        true
                    }
                    in AndroidKeyEvent.KEYCODE_NUMPAD_0..AndroidKeyEvent.KEYCODE_NUMPAD_9 -> {
                        viewModel.onDigitPressed(keyCode - AndroidKeyEvent.KEYCODE_NUMPAD_0)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MENU,
                    AndroidKeyEvent.KEYCODE_INFO -> {
                        viewModel.openSettings()
                        true
                    }
                    else -> false
                }
            }
    ) {
        // 全屏视频播放层（仅在播放点播轮播剧集时按纯净裁边倍率裁剪，官方无广直播不裁剪）
        val cropScale = if (state.currentChannel?.mode == ChannelMode.VIRTUAL_LOOP && state.currentEpisodeTitle.isNotBlank()) {
            state.dramaCropLevel.scale
        } else {
            1f
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
        ) {
            AndroidView(
                factory = { ctx ->
                    (LayoutInflater.from(ctx).inflate(R.layout.view_tv_player, null) as PlayerView).apply {
                        useController = false
                        keepScreenOn = true
                        player = viewModel.playerController.exoPlayer
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                },
                update = { playerView ->
                    playerView.resizeMode = when (state.aspectMode) {
                        AspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                        AspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                        AspectMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = cropScale,
                        scaleY = cropScale
                    )
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        // 兼容手机/触屏测试：点屏幕打开选台抽屉
                        if (!state.showDrawer && !state.showSettings) {
                            viewModel.openDrawer()
                        }
                    }
            )
        }

        // OSD 信息层
        PlayerOsdOverlay(state = state)

        // 选台与收藏抽屉
        if (state.showDrawer) {
            ChannelDrawer(
                state = state,
                onSelectChannel = { ch, gid -> viewModel.playChannel(ch, gid) },
                onToggleFavorite = { ch -> viewModel.toggleFavorite(ch) },
                onOpenSettings = { viewModel.openSettings() },
                onDismiss = { viewModel.closeDrawer() }
            )
        }

        // 设置弹窗
        if (state.showSettings) {
            SettingsDialog(
                state = state,
                onToggleCurrentFavorite = { viewModel.toggleCurrentChannelFavorite() },
                onRefreshFeed = { viewModel.refreshRemoteFeed() },
                onCycleAspectMode = { viewModel.cycleAspectMode() },
                onCycleDramaCropLevel = { viewModel.cycleDramaCropLevel() },
                onToggleDebugMode = { viewModel.toggleDebugMode() },
                onOpenDebugExport = { viewModel.openDebugExport() },
                onCheckUpdate = { viewModel.checkUpdateSilently(showNoUpdateToast = true) },
                onSaveCustomSourceUrl = { url -> viewModel.saveCustomSourceUrl(url) },
                onDismiss = { viewModel.closeSettings() }
            )
        }

        // 诊断日志导出弹窗（含二维码 + 局域网地址 + 剪贴板一键复制）
        if (state.showDebugExport) {
            DebugExportDialog(
                lanUrl = state.debugLanUrl,
                onCopyToClipboard = { viewModel.copyDebugLogsToClipboard() },
                onClearLogs = { viewModel.clearDebugLogs() },
                onDismiss = { viewModel.closeDebugExport() }
            )
        }

        // 自更新弹窗
        state.availableUpdate?.let { updateInfo ->
            UpdateDialog(
                info = updateInfo,
                downloading = state.updateDownloading,
                progress = state.updateProgress,
                onConfirm = { viewModel.startDownloadAndInstallUpdate() },
                onDismiss = { viewModel.dismissUpdate() }
            )
        }

        // 方案 B「皮皮家族」开屏页（最多展示 2 秒，后台同步预播首台）
        SplashOverlay(
            visible = state.showSplash,
            onFinish = { viewModel.dismissSplash() }
        )
    }
}
