package com.xcgcode.pptv.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun PlayerOsdOverlay(
    state: TvUiState,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize()) {
        // 顶部简洁提示 Toast
        AnimatedVisibility(
            visible = state.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 28.dp)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color(0xCC181024))
                    .padding(horizontal = 24.dp, vertical = 10.dp)
            ) {
                Text(
                    text = state.toastMessage.orEmpty(),
                    color = Color(0xFFFFF4E6),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        // 右上角遥控器数字键直达频道 HUD
        AnimatedVisibility(
            visible = state.digitInput.isNotBlank() && !state.showSplash,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 28.dp, end = 36.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.End,
                modifier = Modifier
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xDE160E21))
                    .border(1.5.dp, Color(0x99F6B987), RoundedCornerShape(16.dp))
                    .padding(horizontal = 22.dp, vertical = 12.dp)
            ) {
                Text(
                    text = state.digitInput,
                    color = Color(0xFFF6B987),
                    fontSize = 40.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = state.digitMatchedName.ifBlank { "按确定或稍候直达" },
                    color = Color(0xFFFFF4E6),
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 极简缓冲态：仅在缓冲超 0.5 秒后显示轻量小圆环，绝不展示技术报错码
        AnimatedVisibility(
            visible = state.showLoadingSpinner && state.playbackUnavailableHint == null && !state.showSplash,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(Color(0x660E0916))
            ) {
                CircularProgressIndicator(
                    color = Color(0xFFF6B987),
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(30.dp)
                )
            }
        }

        // 仅当全部线路尝试完毕仍无法播放时，给出温和简洁提示
        AnimatedVisibility(
            visible = state.playbackUnavailableHint != null && !state.showSplash,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.Center)
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xB8140C1E))
                    .padding(horizontal = 28.dp, vertical = 16.dp)
            ) {
                Text(
                    text = state.playbackUnavailableHint.orEmpty(),
                    color = Color(0xFFF3E2D0),
                    fontSize = 15.sp
                )
            }
        }

        // 底部频道 OSD 信息条
        val channel = state.currentChannel
        AnimatedVisibility(
            visible = state.showOsd && channel != null && !state.showDrawer && !state.showSettings && !state.showSplash,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            if (channel != null) {
                val isFav = channel.id in state.favoriteIds
                val isVirtualLoop = state.currentEpisodeTitle.isNotBlank()

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0xE60B0712))
                            )
                        )
                        .padding(horizontal = 36.dp, vertical = 24.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.Bottom
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = channel.number.toString().padStart(2, '0'),
                                    color = Color(0xFFF6B987),
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Text(
                                    text = channel.name,
                                    color = Color.White,
                                    fontSize = 26.sp,
                                    fontWeight = FontWeight.Bold
                                )
                                if (isFav) {
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Icon(
                                        imageVector = Icons.Rounded.Star,
                                        contentDescription = "已收藏",
                                        tint = Color(0xFFFBBF24),
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            if (!isVirtualLoop && (state.currentProgramTitle.isNotBlank() || state.nextProgramTitle.isNotBlank())) {
                                val epgLine = buildString {
                                    if (state.currentProgramTitle.isNotBlank()) {
                                        append("正在播放：")
                                        append(state.currentProgramTitle)
                                    }
                                    if (state.nextProgramTitle.isNotBlank()) {
                                        if (isNotEmpty()) append("   ·   ")
                                        append("稍后：")
                                        append(state.nextProgramTitle)
                                    }
                                }
                                Text(
                                    text = epgLine,
                                    color = Color(0xFFFDE6C4),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                            }

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OsChip(text = channel.group, bg = Color(0xFF281A36))
                                if (isVirtualLoop) {
                                    OsChip(text = "正在轮播：${state.currentEpisodeTitle}", bg = Color(0xFF6B2444))
                                } else if (state.currentSourceTotal > 0) {
                                    val label = state.currentSourceLabel.ifBlank { "线路${state.currentSourceIndex + 1}" }
                                    OsChip(
                                        text = "$label (${state.currentSourceIndex + 1}/${state.currentSourceTotal})",
                                        bg = Color(0xFF1F2D4A)
                                    )
                                }
                                if (state.videoResolution.isNotBlank()) {
                                    OsChip(text = state.videoResolution, bg = Color(0xFF1A4331))
                                }
                                OsChip(
                                    text = state.networkBadge,
                                    bg = if (state.networkBadge.contains("IPv6")) Color(0xFF164E63) else Color(0xFF3F3F46)
                                )
                            }
                        }

                        Text(
                            text = if (isVirtualLoop) {
                                "上下换台 · 左右选集 · 数字直达 · 菜单设置"
                            } else {
                                "上下换台 · 左右切线 · 数字直达 · 确定选台"
                            },
                            color = Color(0xFFD6C7D9),
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OsChip(text: String, bg: Color) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = Color(0xFFFFF5EA),
            fontSize = 13.sp
        )
    }
}
