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
 * 「皮皮家庭娱乐中心」：集中收纳客厅大屏互动聚会游戏，保持首页极简清爽。
 */
@Composable
fun EntertainmentHubScreen(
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
                            text = "电视当 4K 主舞台 · 手机微信扫码互动，聚会不冷场",
                            color = Color(0xFFCBD5E1),
                            fontSize = 13.sp
                        )
                    }
                }

                HubBackButton(text = "← 返回首页", onClick = onBackHome)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(312.dp),
                horizontalArrangement = Arrangement.spacedBy(26.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HubGameCard(
                    badge = "🔥 微信扫码 · 2~8人同桌互坑",
                    title = "🏛️ 4K 客厅超级大富翁",
                    subtitle = "「杭州·江南」与「环球名城」双 4K 立体大棋盘 · 2.5D 五星地标拔地而起\n手机摇一摇掷骰子 + 私人资产管家 + 均贫卡/路障卡/拆迁炸弹暗算全场！",
                    gradient = listOf(Color(0xFF78350F), Color(0xFF9F1239), Color(0xFF4C1D95)),
                    borderAccent = Color(0xFFFDE047),
                    modifier = Modifier
                        .weight(1.48f)
                        .fillMaxHeight()
                        .focusRequester(mainFocus),
                    onClick = onEnterRichman
                )

                Box(
                    modifier = Modifier
                        .weight(0.62f)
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
                            Text(text = "持续扩充中", color = Color(0xFFCBD5E1), fontSize = 12.sp)
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(text = "✨ 更多大屏派对", color = Color(0xFFE2E8F0), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(
                                text = "后续新增的家庭聚会大屏互动玩法都会统一收纳在这里。",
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
                color = if (focused) Color(0xFFFFFBEB) else borderAccent.copy(alpha = 0.6f),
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0, 1, 2, 6, 7).forEach { id ->
                        RichmanAvatarPortrait(avatarId = id, size = 44.dp, roundedCard = true)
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
