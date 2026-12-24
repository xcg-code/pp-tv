package com.xcgcode.pptv.ui

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarOutline
import androidx.compose.material3.Icon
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
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.data.Channel
import com.xcgcode.pptv.data.ChannelGroup
import com.xcgcode.pptv.data.DefaultSeedConfig
import kotlinx.coroutines.delay

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChannelDrawer(
    state: TvUiState,
    onSelectChannel: (Channel, String) -> Unit,
    onToggleFavorite: (Channel) -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val groups = state.groups
    var selectedGroupId by remember(state.currentGroupId, groups) {
        mutableStateOf(
            state.currentGroupId.takeIf { id -> groups.any { it.id == id } }
                ?: groups.firstOrNull { it.id != DefaultSeedConfig.FAVORITE_GROUP_ID && it.channels.isNotEmpty() }?.id
                ?: groups.firstOrNull()?.id.orEmpty()
        )
    }

    val openedAtMs = remember { SystemClock.elapsedRealtime() }
    val activeGroup: ChannelGroup? = groups.firstOrNull { it.id == selectedGroupId }
    val activeChannels = activeGroup?.channels.orEmpty()
    val initialFocusChannelIndex = remember(selectedGroupId, activeChannels, state.currentChannel?.id) {
        activeChannels.indexOfFirst { it.id == state.currentChannel?.id }.takeIf { it >= 0 } ?: 0
    }
    val channelListState = rememberLazyListState()
    val targetChannelFocus = remember { FocusRequester() }
    val firstGroupFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (activeChannels.isNotEmpty()) {
            runCatching { channelListState.scrollToItem(initialFocusChannelIndex) }
            delay(40L)
            runCatching { targetChannelFocus.requestFocus() }
        } else {
            delay(40L)
            runCatching { firstGroupFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x66000000))
            .pointerInput(Unit) {
                detectTapGestures {
                    if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                        onDismiss()
                    }
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(end = 64.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .background(Color(0xEB0B1120))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(vertical = 20.dp, horizontal = 14.dp)
        ) {
            // 左栏：分类列表
            Column(
                modifier = Modifier
                    .width(175.dp)
                    .fillMaxHeight()
            ) {
                Text(
                    text = "皮皮家族TV",
                    color = Color(0xFFF43F5E),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
                Spacer(modifier = Modifier.height(8.dp))

                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(groups, key = { _, g -> g.id }) { index, group ->
                        var isFocused by remember { mutableStateOf(false) }
                        val isSelected = group.id == selectedGroupId
                        val bg = when {
                            isFocused -> Color(0xFFE11D48)
                            isSelected -> Color(0xFF1E293B)
                            else -> Color.Transparent
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(bg)
                                .border(
                                    width = if (isFocused) 2.dp else 0.dp,
                                    color = if (isFocused) Color(0xFFFDA4AF) else Color.Transparent,
                                    shape = RoundedCornerShape(10.dp)
                                )
                                .then(if (index == 0) Modifier.focusRequester(firstGroupFocus) else Modifier)
                                .onFocusChanged {
                                    isFocused = it.isFocused
                                    if (it.isFocused) selectedGroupId = group.id
                                }
                                .clickable { selectedGroupId = group.id }
                                .padding(horizontal = 12.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = group.name,
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = if (isSelected || isFocused) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${group.channels.size}",
                                color = Color(0xFF94A3B8),
                                fontSize = 12.sp
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))

                var settingsFocused by remember { mutableStateOf(false) }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (settingsFocused) Color(0xFF334155) else Color(0xFF111827))
                        .onFocusChanged { settingsFocused = it.isFocused }
                        .clickable { onOpenSettings() }
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "设置",
                        tint = Color(0xFFCBD5E1),
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "设置与更新",
                        color = Color(0xFFE2E8F0),
                        fontSize = 14.sp
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            // 右栏：频道列表
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = activeGroup?.name ?: "频道列表",
                        color = Color(0xFFE2E8F0),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "长按确定键收藏",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                val channels = activeGroup?.channels.orEmpty()
                if (channels.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (selectedGroupId == DefaultSeedConfig.FAVORITE_GROUP_ID) {
                                "暂无收藏频道\n在任意频道上长按“确定”即可收藏"
                            } else {
                                "该分组暂无频道"
                            },
                            color = Color(0xFF94A3B8),
                            fontSize = 14.sp
                        )
                    }
                } else {
                    LazyColumn(
                        state = channelListState,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(channels, key = { _, ch -> "${selectedGroupId}_${ch.id}" }) { index, channel ->
                            var isFocused by remember { mutableStateOf(false) }
                            val isPlaying = state.currentChannel?.id == channel.id
                            val isFav = channel.id in state.favoriteIds

                            val bg = when {
                                isFocused -> Color(0xFF1D4ED8)
                                isPlaying -> Color(0xFF1E293B)
                                else -> Color(0xFF0F172A)
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(bg)
                                    .border(
                                        width = if (isFocused) 2.dp else 1.dp,
                                        color = if (isFocused) Color(0xFF93C5FD) else Color(0xFF1E293B),
                                        shape = RoundedCornerShape(10.dp)
                                    )
                                    .then(
                                        if (index == initialFocusChannelIndex) {
                                            Modifier.focusRequester(targetChannelFocus)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .onFocusChanged { isFocused = it.isFocused }
                                    .onPreviewKeyEvent { keyEvent ->
                                        val code = keyEvent.nativeKeyEvent.keyCode
                                        val isOkKey = code == AndroidKeyEvent.KEYCODE_DPAD_CENTER || code == AndroidKeyEvent.KEYCODE_ENTER
                                        if (isOkKey && keyEvent.type == KeyEventType.KeyDown && keyEvent.nativeKeyEvent.repeatCount == 1) {
                                            onToggleFavorite(channel)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    .combinedClickable(
                                        onClick = {
                                            // 刚打开抽屉 280ms 内忽略残余确认键事件，彻底防止电视遥控器按确认键闪关
                                            if (SystemClock.elapsedRealtime() - openedAtMs > 280L) {
                                                onSelectChannel(channel, selectedGroupId)
                                            }
                                        },
                                        onLongClick = { onToggleFavorite(channel) }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 12.dp)
                            ) {
                                Text(
                                    text = channel.number.toString().padStart(2, '0'),
                                    color = if (isPlaying) Color(0xFFF43F5E) else Color(0xFF94A3B8),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.width(34.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = channel.name,
                                        color = Color.White,
                                        fontSize = 15.sp,
                                        fontWeight = if (isPlaying || isFocused) FontWeight.SemiBold else FontWeight.Normal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val lineInfo = if (channel.virtualLoop != null) {
                                        "24h经典轮播"
                                    } else {
                                        "${channel.sources.size} 条线路"
                                    }
                                    Text(
                                        text = if (isPlaying) "正在播放 · $lineInfo" else lineInfo,
                                        color = if (isPlaying) Color(0xFFFDA4AF) else Color(0xFF94A3B8),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarOutline,
                                    contentDescription = "收藏",
                                    tint = if (isFav) Color(0xFFFBBF24) else Color(0xFF64748B),
                                    modifier = Modifier
                                        .size(22.dp)
                                        .pointerInput(channel.id) {
                                            detectTapGestures { onToggleFavorite(channel) }
                                        }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
