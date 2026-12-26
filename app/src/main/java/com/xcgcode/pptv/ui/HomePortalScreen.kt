package com.xcgcode.pptv.ui

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.BuildConfig
import com.xcgcode.pptv.R
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「皮皮家族」4K 暖霞极光聚合首页：
 * - 电视遥控器默认焦点落在「电视直播」，按确定键零等待秒进；
 * - 电视端选「客厅体感高尔夫」开启 9 洞大屏多人房，手机端选「手机变体感球杆」同 Wi-Fi 秒连真挥杆！
 */
@Composable
fun HomePortalScreen(
    state: TvUiState,
    onEnterLiveTv: () -> Unit,
    onEnterGolfTvHost: () -> Unit,
    onEnterGolfPhoneClub: () -> Unit,
    onCheckUpdate: () -> Unit
) {
    val context = LocalContext.current
    val isTv = remember(context) { isTelevisionDevice(context) }
    val liveTvFocus = remember { FocusRequester() }
    var clockText by remember { mutableStateOf(formatNowClock()) }

    LaunchedEffect(Unit) {
        while (true) {
            clockText = formatNowClock()
            delay(15_000L)
        }
    }

    LaunchedEffect(state.showSplash, state.availableUpdate) {
        if (!state.showSplash && state.availableUpdate == null) {
            delay(60L)
            runCatching { liveTvFocus.requestFocus() }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        // 1. 与开屏页一脉相承的 4K 原生 GPU 暖霞极光背景
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(Color(0xFF170B22), Color(0xFF251026), Color(0xFF0E0919)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x52F59E6C), Color(0x28D95F76), Color.Transparent),
                    center = Offset(w * 0.85f, h * 0.22f),
                    radius = w * 0.45f
                ),
                radius = w * 0.45f,
                center = Offset(w * 0.85f, h * 0.22f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x4038BDF8), Color(0x1810B981), Color.Transparent),
                    center = Offset(w * 0.16f, h * 0.82f),
                    radius = w * 0.42f
                ),
                radius = w * 0.42f,
                center = Offset(w * 0.16f, h * 0.82f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 48.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 顶部品牌与时间栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_splash_tv),
                        contentDescription = "皮皮家族",
                        modifier = Modifier.size(46.dp)
                    )
                    Column {
                        Text(
                            text = "皮皮家族",
                            color = Color(0xFFFFE5C7),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 3.sp
                        )
                        Text(
                            text = "全家人的专属客厅娱乐中心",
                            color = Color(0xFFD6B8A2),
                            fontSize = 13.sp
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!isTv) {
                        HomeSmallPillButton(
                            text = "⛳ 发起房间",
                            onClick = onEnterGolfTvHost
                        )
                    }
                    HomeSmallPillButton(
                        text = if (state.checkingUpdate) "检查中..." else "检查更新 v${BuildConfig.VERSION_NAME}",
                        onClick = onCheckUpdate
                    )
                    Text(
                        text = clockText,
                        color = Color(0xFFFFF5EA),
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // 中部双核心大卡片（电视端只展示电视直播 + 客厅高尔夫，手机端展示电视直播 + 100Hz 体感球杆）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(286.dp),
                horizontalArrangement = Arrangement.spacedBy(28.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PortalFeatureCard(
                    emoji = "📺",
                    badge = "高清秒开",
                    title = "电视直播",
                    subtitle = "央视 · 卫视频道\n14 部经典剧 24h 轮播",
                    gradient = listOf(Color(0xFF9F1239), Color(0xFFEA580C)),
                    borderAccent = Color(0xFFFDBA74),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusRequester(liveTvFocus),
                    onClick = onEnterLiveTv
                )

                if (isTv) {
                    PortalFeatureCard(
                        emoji = "⛳",
                        badge = "2~12 人联机",
                        title = "客厅体感高尔夫",
                        subtitle = "2.5D 立体 9 洞果岭 · 轮流竞技\n手机扫码或同 Wi-Fi 挥杆互撞",
                        gradient = listOf(Color(0xFF065F46), Color(0xFF0284C7)),
                        borderAccent = Color(0xFF6EE7B7),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        onClick = onEnterGolfTvHost
                    )
                } else {
                    PortalFeatureCard(
                        emoji = "🏌️",
                        badge = "100Hz 真挥杆",
                        title = "手机变体感球杆",
                        subtitle = "同 Wi-Fi 自动发现客厅电视\n全程抬头看电视 · 真实挥手机打球",
                        gradient = listOf(Color(0xFF5B21B6), Color(0xFFDB2777)),
                        borderAccent = Color(0xFFF0ABFC),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        onClick = onEnterGolfPhoneClub
                    )
                }
            }

            // 底部温和提示栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isTv) {
                        "遥控器左右选卡片 · 按确认键进入"
                    } else {
                        "点击进入电视直播或一键变身客厅高尔夫体感球杆"
                    },
                    color = Color(0xFFB5A4BC),
                    fontSize = 13.sp
                )
                Text(
                    text = "网络：${state.networkBadge} · 频道源 ${state.feedUpdatedAt.ifBlank { "就绪" }}",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun PortalFeatureCard(
    emoji: String,
    badge: String,
    title: String,
    subtitle: String,
    gradient: List<Color>,
    borderAccent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.04f else 1.0f,
        label = "portal_card_scale"
    )

    Box(
        modifier = modifier
            .scale(scale)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(gradient))
            .border(
                width = if (focused) 3.5.dp else 1.5.dp,
                color = if (focused) Color(0xFFFFFBEB) else borderAccent.copy(alpha = 0.45f),
                shape = RoundedCornerShape(24.dp)
            )
            .clickable { onClick() }
            .padding(24.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Text(text = emoji, fontSize = 52.sp)
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0x55000000))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = badge,
                        color = Color(0xFFFFF7ED),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 26.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = subtitle,
                    color = Color(0xEEFFF5EA),
                    fontSize = 14.sp,
                    lineHeight = 20.sp
                )
            }
        }
    }
}

@Composable
private fun HomeSmallPillButton(
    text: String,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(20.dp))
            .background(if (focused) Color(0xFFF59E0B) else Color(0x55241736))
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color(0x55F6B987),
                shape = RoundedCornerShape(20.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(
            text = text,
            color = if (focused) Color(0xFF1A0E22) else Color(0xFFFFEFE0),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun isTelevisionDevice(context: Context): Boolean {
    val uiMode = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
    if (uiMode?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) return true
    val pm = context.packageManager
    if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return true
    if (!pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)) return true
    return Build.MODEL.contains("TV", ignoreCase = true)
}

private fun formatNowClock(): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date())
