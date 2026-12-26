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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.kart.KartAvatarPortrait
import kotlinx.coroutines.delay

/**
 * 「皮皮家庭娱乐中心」：集中收纳所有客厅多人互动游戏，保持 App 首页极简清爽，后续扩展新游戏统一放这里。
 */
@Composable
fun EntertainmentHubScreen(
    onEnterKartRace: () -> Unit,
    onBackHome: () -> Unit
) {
    val kartFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(70L)
        runCatching { kartFocus.requestFocus() }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xFF0E1326), Color(0xFF1E1033), Color(0xFF0A141E)),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x4538BDF8), Color.Transparent),
                    center = Offset(w * 0.20f, h * 0.25f),
                    radius = w * 0.42f
                ),
                radius = w * 0.42f,
                center = Offset(w * 0.20f, h * 0.25f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x40EC4899), Color.Transparent),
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
                .padding(horizontal = 48.dp, vertical = 30.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // 顶部栏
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
                            text = "手机微信扫码即刻同屏开玩 · 聚会不冷场",
                            color = Color(0xFFCBD5E1),
                            fontSize = 13.sp
                        )
                    }
                }

                HubBackButton(text = "← 返回首页", onClick = onBackHome)
            }

            // 中部游戏库卡片区
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(310.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 主打游戏：萌宠卡丁赛车
                HubGameCard(
                    badge = "🔥 微信扫码 · 2~8人同屏",
                    title = "🏎️ 萌宠卡丁赛车",
                    subtitle = "4 条 4K 写实主题赛道（蔚蓝海岸 / 樱花山谷 / 霓虹都市 / 极光冰川）\n全自动油门 · 漂移紫火 · 追踪导弹 & 香蕉皮欢乐互坑",
                    gradient = listOf(Color(0xFF0C4A6E), Color(0xFF4C1D95), Color(0xFF9D174D)),
                    borderAccent = Color(0xFF7DD3FC),
                    showAvatars = true,
                    modifier = Modifier
                        .weight(1.45f)
                        .fillMaxHeight()
                        .focusRequester(kartFocus),
                    onClick = onEnterKartRace
                )

                // 后续扩展游戏预告卡
                Box(
                    modifier = Modifier
                        .weight(0.65f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0x6612182B))
                        .border(1.2.dp, Color(0x33FFFFFF), RoundedCornerShape(24.dp))
                        .padding(24.dp)
                ) {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0x44FFFFFF))
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(text = "持续更新中", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "✨ 更多客厅互动", color = Color(0xFFE2E8F0), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "后续新增的家庭聚会小游戏都会统一收纳在这里，随时一键体验。",
                                color = Color(0xFF94A3B8),
                                fontSize = 13.sp,
                                lineHeight = 20.sp
                            )
                        }
                    }
                }
            }

            Text(
                text = "按确认键进入游戏 · 按返回键回到皮皮家族首页",
                color = Color(0xFF94A3B8),
                fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun HubGameCard(
    badge: String,
    title: String,
    subtitle: String,
    gradient: List<Color>,
    borderAccent: Color,
    showAvatars: Boolean,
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
            .clip(RoundedCornerShape(26.dp))
            .background(Brush.linearGradient(gradient))
            .border(
                width = if (focused) 3.5.dp else 1.5.dp,
                color = if (focused) Color(0xFFFFFBEB) else borderAccent.copy(alpha = 0.55f),
                shape = RoundedCornerShape(26.dp)
            )
            .clickable { onClick() }
            .padding(26.dp)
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
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(text = badge, color = Color(0xFFFDE047), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                if (showAvatars) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 1, 2, 6, 7).forEach { id ->
                            KartAvatarPortrait(avatarId = id, size = 44.dp, roundedCard = true)
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = title,
                    color = Color.White,
                    fontSize = 30.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = subtitle,
                    color = Color(0xEEFFF5EA),
                    fontSize = 14.sp,
                    lineHeight = 22.sp
                )
            }
        }
    }
}

@Composable
private fun HubBackButton(
    text: String,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(18.dp))
            .background(if (focused) Color(0xFFF59E0B) else Color(0x661E293B))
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
