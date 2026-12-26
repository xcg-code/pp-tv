package com.xcgcode.pptv.ui

import android.view.KeyEvent as AndroidKeyEvent
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import com.xcgcode.pptv.R
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.xcgcode.pptv.archery.ArcheryPhoneControllerScreen
import com.xcgcode.pptv.archery.ArcheryTvScreen
import com.xcgcode.pptv.data.AspectMode
import com.xcgcode.pptv.data.ChannelMode
import com.xcgcode.pptv.richman.RichmanTvScreen
import kotlin.math.abs

@OptIn(UnstableApi::class)
@Composable
fun TvAppScreen(
    viewModel: TvViewModel,
    onRequestExit: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val rootFocusRequester = remember { FocusRequester() }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    // 记录在主界面触发“打开弹窗/跳过开屏”的按键码，连同对应的 KeyUp 一并吞噬，
    // 防止电视遥控器松开确认键时 KeyUp 穿透到刚打开的选台抽屉/设置弹窗导致瞬间自动关闭。
    var swallowKeyUpCode by remember { mutableIntStateOf(-1) }

    val hasModalOpen = state.showDrawer || state.showSettings || state.showDebugExport || state.availableUpdate != null
    val isLiveTv = state.destination == AppDestination.LIVE_TV
    val currentHasModalOpen by rememberUpdatedState(hasModalOpen)
    val currentShowSplash by rememberUpdatedState(state.showSplash)

    fun handleBackAction() {
        when {
            state.showSplash -> viewModel.dismissSplash()
            state.availableUpdate != null && !state.updateDownloading -> viewModel.dismissUpdate()
            state.destination == AppDestination.RICHMAN ||
                state.destination == AppDestination.ARCHERY_TV ||
                state.destination == AppDestination.ARCHERY_PHONE -> viewModel.navigateTo(AppDestination.ENTERTAINMENT_HUB)
            state.destination == AppDestination.ENTERTAINMENT_HUB -> viewModel.navigateTo(AppDestination.HOME)
            state.showDebugExport -> viewModel.closeDebugExport()
            state.showSettings -> viewModel.closeSettings()
            state.showDrawer -> viewModel.closeDrawer()
            state.digitInput.isNotBlank() -> viewModel.clearDigitInput()
            state.destination == AppDestination.LIVE_TV -> viewModel.navigateTo(AppDestination.HOME)
            else -> {
                val now = System.currentTimeMillis()
                if (now - lastBackPressMs < 2000L) {
                    onRequestExit()
                } else {
                    lastBackPressMs = now
                    viewModel.showToast("再按一次返回退出皮皮家族TV")
                }
            }
        }
    }

    // 适配手机全面屏侧滑返回手势，确保逐层关闭抽屉/弹窗或退回皮皮首页
    BackHandler(enabled = true) {
        handleBackAction()
    }

    LaunchedEffect(hasModalOpen, isLiveTv) {
        if (isLiveTv && !hasModalOpen) {
            runCatching { rootFocusRequester.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .focusRequester(rootFocusRequester)
            .focusable(enabled = isLiveTv && !hasModalOpen)
            .onPreviewKeyEvent { event ->
                val keyCode = event.nativeKeyEvent.keyCode

                // 吞噬由本次 KeyDown 打开抽屉/弹窗所产生的匹配 KeyUp，杜绝电视遥控器按确认键闪退
                if (event.type == KeyEventType.KeyUp) {
                    if (swallowKeyUpCode == keyCode) {
                        swallowKeyUpCode = -1
                        return@onPreviewKeyEvent true
                    }
                    return@onPreviewKeyEvent false
                }
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false

                // 开屏页展示期间按任意键可提前跳过进入首页
                if (state.showSplash) {
                    swallowKeyUpCode = keyCode
                    viewModel.dismissSplash()
                    return@onPreviewKeyEvent true
                }

                // 游戏与手机手柄页自己处理分层返回
                if (state.destination == AppDestination.RICHMAN ||
                    state.destination == AppDestination.ARCHERY_TV ||
                    state.destination == AppDestination.ARCHERY_PHONE
                ) {
                    return@onPreviewKeyEvent false
                }

                // 优先处理返回键
                if (keyCode == AndroidKeyEvent.KEYCODE_BACK || keyCode == AndroidKeyEvent.KEYCODE_ESCAPE) {
                    swallowKeyUpCode = keyCode
                    handleBackAction()
                    return@onPreviewKeyEvent true
                }

                // 首页或手机球杆页直接交由子页面控件处理方向键/确认键
                if (!isLiveTv) return@onPreviewKeyEvent false

                // 弹窗打开时交由弹窗内部组件处理方向键
                if (state.showDrawer || state.showSettings || state.showDebugExport || state.availableUpdate != null) {
                    if (keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        swallowKeyUpCode = keyCode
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
                        swallowKeyUpCode = keyCode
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
                        swallowKeyUpCode = keyCode
                        viewModel.openSettings()
                        true
                    }
                    else -> false
                }
            }
    ) {
        when (state.destination) {
            AppDestination.HOME -> {
                HomePortalScreen(
                    state = state,
                    onEnterLiveTv = { viewModel.navigateTo(AppDestination.LIVE_TV) },
                    onEnterEntertainmentHub = { viewModel.navigateTo(AppDestination.ENTERTAINMENT_HUB) },
                    onCheckUpdate = { viewModel.checkUpdateSilently(showNoUpdateToast = true) }
                )
            }

            AppDestination.ENTERTAINMENT_HUB -> {
                EntertainmentHubScreen(
                    onEnterArcheryTv = { viewModel.navigateTo(AppDestination.ARCHERY_TV) },
                    onEnterArcheryPhone = { viewModel.navigateTo(AppDestination.ARCHERY_PHONE) },
                    onEnterRichman = { viewModel.navigateTo(AppDestination.RICHMAN) },
                    onBackHome = { viewModel.navigateTo(AppDestination.HOME) }
                )
            }

            AppDestination.ARCHERY_TV -> {
                ArcheryTvScreen(
                    onExitToHub = { viewModel.navigateTo(AppDestination.ENTERTAINMENT_HUB) }
                )
            }

            AppDestination.ARCHERY_PHONE -> {
                ArcheryPhoneControllerScreen(
                    onExitToHub = { viewModel.navigateTo(AppDestination.ENTERTAINMENT_HUB) }
                )
            }

            AppDestination.RICHMAN -> {
                RichmanTvScreen(
                    onExitToHub = { viewModel.navigateTo(AppDestination.ENTERTAINMENT_HUB) }
                )
            }

            AppDestination.LIVE_TV -> {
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
                                isClickable = false
                                isFocusable = false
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
                    )

                    // 手机触屏手势捕获层（位于视频层之上、弹窗层之下，不抢占电视遥控器焦点）
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    if (currentHasModalOpen || currentShowSplash) return@awaitEachGesture

                                    val startPos = down.position
                                    val touchSlop = viewConfiguration.touchSlop
                                    val swipeThresholdPx = 48.dp.toPx()
                                    val edgeMarginPx = 24.dp.toPx()
                                    val startedAtEdge = startPos.x < edgeMarginPx ||
                                        startPos.x > size.width - edgeMarginPx ||
                                        startPos.y < edgeMarginPx ||
                                        startPos.y > size.height - edgeMarginPx

                                    var lastPos = startPos
                                    var moved = false
                                    var multiTouch = false

                                    while (true) {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } > 1) {
                                            multiTouch = true
                                        }
                                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                        lastPos = change.position
                                        val dx = lastPos.x - startPos.x
                                        val dy = lastPos.y - startPos.y
                                        if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                                            moved = true
                                        }
                                        if (!change.pressed) {
                                            if (!multiTouch && !currentHasModalOpen && !currentShowSplash) {
                                                val absX = abs(dx)
                                                val absY = abs(dy)
                                                when {
                                                    !startedAtEdge && absY >= swipeThresholdPx && absY > absX * 1.2f -> {
                                                        // 上滑下一台，下滑上一台
                                                        if (dy < 0f) {
                                                            viewModel.switchChannelOffset(1)
                                                        } else {
                                                            viewModel.switchChannelOffset(-1)
                                                        }
                                                    }
                                                    !startedAtEdge && absX >= swipeThresholdPx && absX > absY * 1.2f -> {
                                                        // 左滑下一源/集，右滑上一源/集
                                                        if (dx < 0f) {
                                                            viewModel.switchSourceOrEpisodeOffset(1)
                                                        } else {
                                                            viewModel.switchSourceOrEpisodeOffset(-1)
                                                        }
                                                    }
                                                    !moved && absX < touchSlop && absY < touchSlop -> {
                                                        viewModel.openDrawer()
                                                    }
                                                }
                                            }
                                            break
                                        }
                                    }
                                }
                            }
                    )
                }

                // OSD 信息层
                PlayerOsdOverlay(state = state)

                // 选台与收藏抽屉（更新弹窗显示时互斥隐藏，防止焦点被底层列表抢走）
                if (state.showDrawer && state.availableUpdate == null) {
                    ChannelDrawer(
                        state = state,
                        onSelectChannel = { ch, gid -> viewModel.playChannel(ch, gid) },
                        onToggleFavorite = { ch -> viewModel.toggleFavorite(ch) },
                        onOpenSettings = { viewModel.openSettings() },
                        onDismiss = { viewModel.closeDrawer() }
                    )
                }

                // 设置弹窗
                if (state.showSettings && state.availableUpdate == null) {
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
                        onBackToHome = { viewModel.navigateTo(AppDestination.HOME) },
                        onDismiss = { viewModel.closeSettings() }
                    )
                }

                // 诊断日志导出弹窗（含二维码 + 局域网地址 + 剪贴板一键复制）
                if (state.showDebugExport && state.availableUpdate == null) {
                    DebugExportDialog(
                        lanUrl = state.debugLanUrl,
                        onCopyToClipboard = { viewModel.copyDebugLogsToClipboard() },
                        onClearLogs = { viewModel.clearDebugLogs() },
                        onDismiss = { viewModel.closeDebugExport() }
                    )
                }
            }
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

        // 顶部 Toast 永远置顶于所有弹窗之上，确保在设置页操作时提示清晰可见
        TopToastOverlay(toastMessage = state.toastMessage)

        // 方案 B「皮皮家族」开屏页（最多展示 2 秒，后台同步预播首台）
        SplashOverlay(
            visible = state.showSplash,
            onFinish = { viewModel.dismissSplash() }
        )
    }
}
