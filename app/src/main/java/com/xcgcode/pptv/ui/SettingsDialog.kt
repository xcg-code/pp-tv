package com.xcgcode.pptv.ui

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.BuildConfig

@Composable
fun SettingsDialog(
    state: TvUiState,
    onToggleCurrentFavorite: () -> Unit,
    onRefreshFeed: () -> Unit,
    onCycleAspectMode: () -> Unit,
    onCycleDramaCropLevel: () -> Unit,
    onToggleDebugMode: () -> Unit,
    onOpenDebugExport: () -> Unit,
    onCheckUpdate: () -> Unit,
    onSaveCustomSourceUrl: (String) -> Unit,
    onBackToHome: () -> Unit,
    onDismiss: () -> Unit
) {
    var customUrlInput by remember(state.customSourceUrl) { mutableStateOf(state.customSourceUrl) }
    var showCustomInput by remember { mutableStateOf(false) }
    val openedAtMs = remember { SystemClock.elapsedRealtime() }
    val firstFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { firstFocus.requestFocus() }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x99000000))
            .pointerInput(Unit) {
                detectTapGestures {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onDismiss()
                    }
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xF5111827))
                .border(1.dp, Color(0xFF334155), RoundedCornerShape(16.dp))
                .pointerInput(Unit) { detectTapGestures { } }
                .verticalScroll(rememberScrollState())
                .padding(22.dp)
        ) {
            Text(
                text = "皮皮家族TV · 设置",
                color = Color.White,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold
            )

            SettingsActionItem(
                title = "🏠 返回「皮皮家族」首页 / 体感高尔夫",
                subtitle = "切回聚合首页进入电视直播或客厅多人体感高尔夫",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onBackToHome()
                    }
                }
            )

            val curFav = state.currentChannel?.let { it.id in state.favoriteIds } == true
            SettingsActionItem(
                title = if (curFav) "取消收藏当前频道" else "收藏当前频道",
                subtitle = state.currentChannel?.name ?: "无正在播放频道",
                modifier = Modifier.focusRequester(firstFocus),
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onToggleCurrentFavorite()
                    }
                }
            )

            SettingsActionItem(
                title = "立即刷新云端直播源",
                subtitle = "当前源更新时间：${state.feedUpdatedAt.ifBlank { "未知" }}",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onRefreshFeed()
                    }
                }
            )

            SettingsActionItem(
                title = "画面比例：${state.aspectMode.label}",
                subtitle = "按确认键在 自适应 / 全屏铺满 / 裁剪放大 间切换，按返回键关闭设置",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onCycleAspectMode()
                    }
                }
            )

            SettingsActionItem(
                title = "经典剧纯净裁边：${state.dramaCropLevel.label}",
                subtitle = "按确认键切换 关闭 / 轻裁 1.08x / 标准 1.13x / 强裁 1.18x",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onCycleDramaCropLevel()
                    }
                }
            )

            SettingsActionItem(
                title = "调试诊断浮窗：${if (state.debugMode) "已开启" else "已关闭"}",
                subtitle = "左上角实时显示线路域名、缓冲时长、解码器与卡顿次数",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onToggleDebugMode()
                    }
                }
            )

            SettingsActionItem(
                title = "导出 / 复制诊断日志",
                subtitle = "支持手机一键复制，电视端扫码或局域网网页直接复制",
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onOpenDebugExport()
                    }
                }
            )

            SettingsActionItem(
                title = if (state.checkingUpdate) {
                    "正在检查更新...（当前 v${BuildConfig.VERSION_NAME}）"
                } else {
                    "检查应用更新（v${BuildConfig.VERSION_NAME}）"
                },
                subtitle = state.updateCheckHint.ifBlank { "并发检测 GitHub 高速镜像，发现新版一键安装" },
                onClick = {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onCheckUpdate()
                    }
                }
            )

            SettingsActionItem(
                title = "高级：自定义临时订阅源（可选）",
                subtitle = if (state.customSourceUrl.isBlank()) "当前使用内置开箱即用云端源" else state.customSourceUrl,
                onClick = { showCustomInput = !showCustomInput }
            )

            if (showCustomInput) {
                OutlinedTextField(
                    value = customUrlInput,
                    onValueChange = { customUrlInput = it },
                    placeholder = { Text("留空恢复内置源，或输入自定义 JSON/M3U 链接", fontSize = 12.sp) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFFF43F5E),
                        unfocusedBorderColor = Color(0xFF475569)
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    horizontalArrangement = Arrangement.End,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SettingsSmallButton(
                        text = "保存并应用",
                        onClick = {
                            onSaveCustomSourceUrl(customUrlInput)
                            onDismiss()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsActionItem(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color(0xFF1D4ED8) else Color(0xFF1E293B))
            .border(
                width = if (focused) 2.dp else 0.dp,
                color = if (focused) Color(0xFF93C5FD) else Color.Transparent,
                shape = RoundedCornerShape(10.dp)
            )
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(
            text = title,
            color = Color.White,
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            color = if (focused) Color(0xFFDBEAFE) else Color(0xFF94A3B8),
            fontSize = 12.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun SettingsSmallButton(text: String, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (focused) Color(0xFFF43F5E) else Color(0xFFE11D48))
            .onFocusChanged { focused = it.isFocused }
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}
