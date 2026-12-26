package com.xcgcode.pptv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.richman.RichmanAvatarPortrait
import kotlinx.coroutines.delay

/**
 * 「皮皮家庭娱乐中心」：集中收纳客厅大屏互动聚会游戏（4K 客厅神射手 + 4K 客厅超级大富翁），
 * 同时提供手机端一键变身「100Hz 原生陀螺仪体感弓箭手柄」入口。
 */
@Composable
fun EntertainmentHubScreen(
    onEnterArcheryTv: () -> Unit,
    onEnterArcheryPhone: () -> Unit,
    onEnterRichman: () -> Unit,
    onBackHome: () -> Unit
) {
    val mainFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(70L)
        runCatching { mainFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xFF130E24), Color(0xFF231135), Color(0xFF0A141E)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x45F59E0B), Color.Transparent),
                    center = Offset(w * 0.22f, h * 0.25f),
                    radius = w * 0.42f
                ),
                radius = w * 0.42f,
                center = Offset(w * 0.22f, h * 0.25f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x4038BDF8), Color.Transparent),
                    center = Offset(w * 0.82f, h * 0.78f),
                    radius = w * 0.45f
                ),
                radius = w * 0.45f,
                center = Offset(w * 0.82f, h * 0.78f)
            )
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 44.dp, vertical = 26.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(text = "🎮", fontSize = 34.sp)
                    Column {
                        Text(
                            text = "家庭娱乐中心",
                            color = Color(0xFFFFE5C7),
                            fontSize = 28.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "电视当 4K 主舞台 · 手机体感/扫码联机，全家围观开黑",
                            color = Color(0xFFCBD5E1),
                            fontSize = 13.sp
                        )
                    }
                }

                HubPillButton(text = "← 返回首页", highlight = false, onClick = onBackHome)
            }

            // 双王牌大屏互动游戏并排展示
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(274.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubGameCard(
                    badge = "✨ 上新 · 体感瞄准 + 单键蓄力",
                    title = "🏹 4K 客厅神射手",
                    subtitle = "晃动手机瞄准 · 按住蓄力松手放箭 · 慢镜头追箭特写\n4 轮综艺赛：奥运十环 / 樱花移动靶 / 金苹果炸弹 / 2× 决胜",
                    avatars = listOf(0, 2, 3, 7),
                    gradient = listOf(Color(0xFF0C4A6E), Color(0xFF1D4ED8), Color(0xFF6D28D9)),
                    borderAccent = Color(0xFF38BDF8),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .focusRequester(mainFocus),
                    onClick = onEnterArcheryTv
                )

                HubGameCard(
                    badge = "🔥 微信扫码 · 2~8人同桌互坑",
                    title = "🏛️ 4K 客厅超级大富翁",
                    subtitle = "「杭州·江南」与「环球名城」双 4K 立体大棋盘\n手机摇骰买楼 + 均贫卡 / 路障卡 / 拆迁炸弹暗算全场",
                    avatars = listOf(1, 4, 5, 6),
                    gradient = listOf(Color(0xFF78350F), Color(0xFF9F1239), Color(0xFF4C1D95)),
                    borderAccent = Color(0xFFFDE047),
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    onClick = onEnterRichman
                )
            }

            // 手机端一键进入原生 100Hz 陀螺仪体感弓箭手柄（大屏电视上同样可直接遥控器选到或忽略）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubPhoneCompanionBar(
                    onClick = onEnterArcheryPhone,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun HubGameCard(
    badge: String,
    title: String,
    subtitle: String,
    avatars: List<Int>,
    gradient: List<Color>,
    borderAccent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1.0f,
        label = "hub_game_scale"
    )

    Box(
        modifier = modifier
            .scale(scale)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(gradient))
            .border(
                width = if (focused) 3.5.dp else 1.5.dp,
                color = if (focused) Color(0xFFFFFBEB) else borderAccent.copy(alpha = 0.65f),
                shape = RoundedCornerShape(24.dp)
            )
            .clickable { onClick() }
            .padding(22.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0x66000000))
                        .padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Text(text = badge, color = Color(0xFFFDE047), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    avatars.forEach { id ->
                        RichmanAvatarPortrait(avatarId = id, size = 38.dp, roundedCard = true)
                    }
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
                    fontSize = 13.sp,
                    lineHeight = 20.sp
                )
            }
        }
    }
}

@Composable
private fun HubPhoneCompanionBar(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    var focused by remember { mutableStateOf(false) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(18.dp))
            .background(
                if (focused) Brush.horizontalGradient(listOf(Color(0xFFD97706), Color(0xFFE11D48)))
                else Brush.horizontalGradient(listOf(Color(0xAA16213E), Color(0xAA24163D)))
            )
            .border(
                width = if (focused) 2.5.dp else 1.2.dp,
                color = if (focused) Color.White else Color(0x8838BDF8),
                shape = RoundedCornerShape(18.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(text = "📱", fontSize = 24.sp)
            Column {
                Text(
                    text = "手机端专用：一键变身「100Hz 真陀螺仪体感弓箭手柄」",
                    color = Color(0xFFFFFBEB),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "家里安卓手机打开皮皮家族点这里 → 自动发现客厅电视，零延迟物理晃动瞄准 + 震动拉弓！",
                    color = Color(0xFFBAE6FD),
                    fontSize = 12.sp
                )
            }
        }
        Text(
            text = "进入手柄 →",
            color = Color(0xFFFDE047),
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold
        )
    }
}

@Composable
private fun HubPillButton(
    text: String,
    highlight: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Color(0xFFF59E0B) else if (highlight) Color(0xFF0284C7) else Color(0x661E293B))
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else Color(0x55FFFFFF),
                shape = RoundedCornerShape(18.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(
            text = text,
            color = if (focused) Color(0xFF0F172A) else Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
