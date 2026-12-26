package com.xcgcode.pptv.game

import android.app.Activity
import android.content.pm.ActivityInfo
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.debug.DebugLanServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * 安卓手机「真实体感高尔夫球杆」界面：
 * - 自动切换竖屏握持体验（离开时自动恢复横屏）；
 * - 1 秒内通过同 Wi-Fi UDP 广播自动发现客厅海信电视，点一下即可连接；
 * - 游戏中整个下半屏幕是一个巨型盲按握杆区：全程抬头看电视，左右转动手机瞄准，按住任意位置真挥手机即击球！
 */
@Composable
fun GolfPhoneClubScreen(
    onExitToHome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 体感球杆模式自动切为自然竖屏握持，退出后恢复横屏
    DisposableEffect(Unit) {
        val activity = context as? Activity
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    val playerId = remember {
        val prefs = context.getSharedPreferences("pp_tv_golf", android.content.Context.MODE_PRIVATE)
        prefs.getString("player_id", null) ?: UUID.randomUUID().toString().take(8).also {
            prefs.edit().putString("player_id", it).apply()
        }
    }
    val prefs = remember { context.getSharedPreferences("pp_tv_golf", android.content.Context.MODE_PRIVATE) }
    var playerName by remember { mutableStateOf(prefs.getString("player_name", "") ?: "") }
    var selectedAvatarId by remember { mutableIntStateOf(prefs.getInt("player_avatar", 0)) }
    var manualIp by remember { mutableStateOf(prefs.getString("last_tv_ip", "") ?: "") }
    // 每台手机独立保存个人体感灵敏度
    var swingSens by remember { mutableFloatStateOf(prefs.getFloat("swing_sens", 1.0f).coerceIn(0.6f, 1.6f)) }
    var aimSens by remember { mutableFloatStateOf(prefs.getFloat("aim_sens", 1.5f).coerceIn(0.8f, 2.2f)) }
    var showSensPanel by remember { mutableStateOf(false) }

    val discoveredHosts = remember { mutableStateListOf<DiscoveredTvHost>() }
    var remoteState by remember { mutableStateOf(PhoneClubRemoteState()) }
    var connectedHost by remember { mutableStateOf<Pair<String, Int>?>(null) }

    var isGripPressed by remember { mutableStateOf(false) }
    var liveChargePower by remember { mutableFloatStateOf(0f) }
    var lastShotBanner by remember { mutableStateOf("") }

    var motionSensorRef by remember { mutableStateOf<MotionGolfSensor?>(null) }

    val client = remember {
        GolfPhoneClient(
            onStateUpdate = { st -> scope.launch(Dispatchers.Main) { remoteState = st } },
            onHapticEvent = { kind -> motionSensorRef?.triggerHapticByKind(kind) }
        )
    }

    val motionSensor = remember(client) {
        MotionGolfSensor(
            context = context,
            onAimChanged = { angle, charging, power ->
                scope.launch(Dispatchers.Main) {
                    liveChargePower = if (charging) power else 0f
                }
                if (remoteState.connected) {
                    client.sendAim(angle, charging, power)
                }
            },
            onSwingFired = { angle, power, spin ->
                val pct = (power * 100).toInt()
                val banner = when {
                    pct >= 85 -> "🔥 全力暴击 $pct%!"
                    pct >= 45 -> "⛳ 稳健挥杆 $pct%"
                    else -> "🎯 温柔推杆 $pct%"
                }
                scope.launch(Dispatchers.Main) {
                    liveChargePower = 0f
                    lastShotBanner = banner
                }
                if (remoteState.connected) {
                    client.sendSwing(angle, power, spin)
                }
            }
        ).also {
            it.swingSensitivity = swingSens
            it.aimSensitivity = aimSens
            motionSensorRef = it
        }
    }

    LaunchedEffect(swingSens, aimSens) {
        motionSensor.swingSensitivity = swingSens
        motionSensor.aimSensitivity = aimSens
        prefs.edit()
            .putFloat("swing_sens", swingSens)
            .putFloat("aim_sens", aimSens)
            .apply()
    }

    LaunchedEffect(lastShotBanner) {
        if (lastShotBanner.isNotBlank()) {
            delay(1400L)
            lastShotBanner = ""
        }
    }

    // 扫描局域网客厅电视
    DisposableEffect(connectedHost) {
        if (connectedHost != null) {
            motionSensor.start()
            onDispose {
                motionSensor.stop()
            }
        } else {
            val localIp = DebugLanServer.detectLanIpv4()
            val scanJob = GolfDiscovery.startPhoneScanner(scope, localIp) { host ->
                scope.launch(Dispatchers.Main) {
                    val idx = discoveredHosts.indexOfFirst { it.host == host.host && it.port == host.port }
                    if (idx >= 0) {
                        discoveredHosts[idx] = host
                    } else {
                        discoveredHosts.add(host)
                    }
                }
            }
            onDispose {
                scanJob.cancel()
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            motionSensor.stop()
            client.disconnect()
        }
    }

    fun connectTo(host: String, port: Int) {
        val cleanIp = host.trim()
        if (cleanIp.isBlank()) return
        val avatar = GolfAvatars.byId(selectedAvatarId)
        val finalName = playerName.trim().ifBlank { avatar.label }
        prefs.edit()
            .putString("player_name", finalName)
            .putInt("player_avatar", selectedAvatarId)
            .putString("last_tv_ip", cleanIp)
            .apply()
        connectedHost = cleanIp to port
        client.connect(cleanIp, port, playerId, finalName, selectedAvatarId)
    }

    if (connectedHost == null) {
        // ====== 阶段 1：选萌宠 + 自动发现客厅电视 ======
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF1A102B), Color(0xFF0D1420)))
                )
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "🏌️ 手机变体感球杆",
                    color = Color(0xFFFFE5C7),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Text(
                    text = "返回首页",
                    color = Color(0xFFCBD5E1),
                    fontSize = 14.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1E293B))
                        .clickable { onExitToHome() }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }

            Text(
                text = "1. 选择你的专属 3D 潮流角色 & 昵称",
                color = Color(0xFFF6B987),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )

            OutlinedTextField(
                value = playerName,
                onValueChange = { if (it.length <= 8) playerName = it },
                singleLine = true,
                placeholder = { Text("输入昵称（如：爸爸 / 妈妈 / 皮皮）", color = Color(0xFF64748B)) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color(0xFFF6B987),
                    unfocusedBorderColor = Color(0xFF334155)
                ),
                modifier = Modifier.fillMaxWidth()
            )

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GolfAvatars.all.chunked(4).forEach { rowAvatars ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowAvatars.forEach { av ->
                            val sel = av.id == selectedAvatarId
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (sel) Color(0xFF2C1B3D) else Color(0xFF141B2B))
                                    .border(
                                        width = if (sel) 2.dp else 1.dp,
                                        color = if (sel) av.color else Color(0x22FFFFFF),
                                        shape = RoundedCornerShape(14.dp)
                                    )
                                    .clickable { selectedAvatarId = av.id }
                                    .padding(vertical = 8.dp)
                            ) {
                                PetMascotPortrait(
                                    avatarId = av.id,
                                    size = 58.dp,
                                    expression = if (sel) PetExpression.HAPPY else PetExpression.IDLE,
                                    roundedCard = true
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(text = av.label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                Text(text = av.title, color = av.trailColor, fontSize = 10.sp)
                            }
                        }
                    }
                }

                // 当前选中角色的专属潮流档案与天赋卡片
                val chosen = GolfAvatars.byId(selectedAvatarId)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xB8201730))
                        .border(1.5.dp, chosen.color.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    PetMascotPortrait(
                        avatarId = chosen.id,
                        size = 64.dp,
                        expression = PetExpression.HAPPY,
                        roundedCard = true
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "${chosen.label} · 「${chosen.title}」",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "✨ 天赋【${chosen.skillName}】：${chosen.skillDesc}",
                            color = Color(0xFFFDE68A),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "“${chosen.sinkQuote}”",
                            color = Color(0xFFCBD5E1),
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            Text(
                text = "2. 点击连接客厅电视（自动搜索同 Wi-Fi）",
                color = Color(0xFFF6B987),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold
            )

            if (discoveredHosts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0x88142130))
                        .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(16.dp))
                        .padding(16.dp)
                ) {
                    Text(
                        text = "正在扫描同 Wi-Fi 下的客厅电视...\n请先在海信电视上打开「皮皮家族TV」→ 点击「客厅体感高尔夫」开房",
                        color = Color(0xFFBAE6FD),
                        fontSize = 13.sp,
                        lineHeight = 20.sp
                    )
                }
            } else {
                discoveredHosts.forEach { host ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFFF59E0B), Color(0xFFE11D48))))
                            .clickable { connectTo(host.host, host.port) }
                            .padding(horizontal = 18.dp, vertical = 16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "📺 ${host.roomName}",
                                color = Color.White,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "${host.host} · 当前 ${host.playerCount} 人在房",
                                color = Color(0xFFFFF7ED),
                                fontSize = 12.sp
                            )
                        }
                        Text(
                            text = "一键进入 →",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 手动输入电视 IP 兜底（防止个别路由器屏蔽 UDP 广播）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = manualIp,
                    onValueChange = { manualIp = it },
                    singleLine = true,
                    placeholder = { Text("也可手动输电视IP 如 192.168.188.134", color = Color(0xFF64748B), fontSize = 13.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color(0xFF38BDF8),
                        unfocusedBorderColor = Color(0xFF334155)
                    ),
                    modifier = Modifier.weight(1f)
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0284C7))
                        .clickable { connectTo(manualIp, GolfLanServer.DEFAULT_PORT) }
                        .padding(horizontal = 16.dp, vertical = 15.dp)
                ) {
                    Text(text = "直连", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    } else {
        // ====== 阶段 2：真·体感球杆握持主控屏（抬头看电视，全屏盲按直接挥手机！） ======
        val av = GolfAvatars.byId(selectedAvatarId)
        val isSpectating = remoteState.phase == GolfPhase.PLAYING &&
            remoteState.playMode == GolfPlayMode.TURN_BASED &&
            !remoteState.isMyTurn &&
            !remoteState.sunk
        val canGripSwing = remoteState.connected &&
            remoteState.phase == GolfPhase.PLAYING &&
            !remoteState.sunk &&
            !isSpectating
        LaunchedEffect(canGripSwing) {
            if (!canGripSwing && isGripPressed) {
                isGripPressed = false
                motionSensor.setGripHeld(false)
            }
        }
        val gripColor by animateColorAsState(
            targetValue = when {
                remoteState.sunk -> Color(0xFF14532D)
                isSpectating -> Color(0xFF111624)
                isGripPressed && liveChargePower > 0.8f -> Color(0xFF9F1239)
                isGripPressed && liveChargePower > 0.4f -> Color(0xFFB45309)
                isGripPressed -> Color(0xFF065F46)
                remoteState.phase == GolfPhase.PLAYING && remoteState.isMyTurn -> Color(0xFF1B2B24)
                else -> Color(0xFF131D2B)
            },
            label = "grip_bg"
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0A0E17))
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 顶部状态栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xFF151C2C))
                    .border(1.dp, av.color.copy(alpha = 0.6f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PetMascotPortrait(
                        avatarId = av.id,
                        size = 38.dp,
                        expression = if (remoteState.sunk) PetExpression.HAPPY else PetExpression.IDLE
                    )
                    Column {
                        Text(
                            text = "${playerName.ifBlank { av.label }} · ${av.skillName}",
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (remoteState.connected) {
                                "第${remoteState.holeNumber}洞 · ${remoteState.strokes}杆 · #${remoteState.rank}"
                            } else {
                                "连接中断，点击重连"
                            },
                            color = if (remoteState.connected) Color(0xFF86EFAC) else Color(0xFFFCA5A5),
                            fontSize = 11.sp
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "⚙️ 灵敏度",
                        color = if (showSensPanel) Color(0xFF1A0F1F) else Color(0xFFBAE6FD),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (showSensPanel) Color(0xFF38BDF8) else Color(0xFF1A293B))
                            .clickable { showSensPanel = !showSensPanel }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                    Text(
                        text = "🎯 居中",
                        color = Color(0xFFFDE68A),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF28203B))
                            .clickable { motionSensor.recenterTo(0f) }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                    Text(
                        text = "断开",
                        color = Color(0xFFCBD5E1),
                        fontSize = 12.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E293B))
                            .clickable {
                                client.disconnect()
                                connectedHost = null
                            }
                            .padding(horizontal = 9.dp, vertical = 6.dp)
                    )
                }
            }

            // 个人独立灵敏度调节抽屉（即时生效、本机记忆，互不影响其他家人）
            if (showSensPanel) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xFF161D2E))
                        .border(1.dp, Color(0x6638BDF8), RoundedCornerShape(16.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SensPresetChip("💪 稳重(大挥)", swingSens <= 0.85f) {
                            swingSens = 0.75f
                            aimSens = 1.15f
                        }
                        SensPresetChip("⛳ 标准", swingSens in 0.86f..1.20f) {
                            swingSens = 1.0f
                            aimSens = 1.5f
                        }
                        SensPresetChip("🪶 省力(轻甩)", swingSens > 1.20f) {
                            swingSens = 1.40f
                            aimSens = 1.85f
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("挥杆力度灵敏度", color = Color(0xFFE2E8F0), fontSize = 12.sp)
                        Text("${(swingSens * 100).toInt()}%", color = Color(0xFFFDE68A), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = swingSens,
                        onValueChange = { swingSens = it },
                        valueRange = 0.6f..1.6f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFFF59E0B),
                            activeTrackColor = Color(0xFFF59E0B),
                            inactiveTrackColor = Color(0xFF334155)
                        ),
                        modifier = Modifier.height(26.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("瞄准转向灵敏度", color = Color(0xFFE2E8F0), fontSize = 12.sp)
                        Text("${(aimSens * 100 / 1.5f).toInt()}%", color = Color(0xFF7DD3FC), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                    Slider(
                        value = aimSens,
                        onValueChange = { aimSens = it },
                        valueRange = 0.8f..2.2f,
                        colors = SliderDefaults.colors(
                            thumbColor = Color(0xFF38BDF8),
                            activeTrackColor = Color(0xFF38BDF8),
                            inactiveTrackColor = Color(0xFF334155)
                        ),
                        modifier = Modifier.height(26.dp)
                    )
                }
            }

            // 大厅/颁奖台一键开局与模式切换按钮
            if (!remoteState.connected) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFE11D48))
                        .clickable {
                            connectedHost?.let { (h, p) -> connectTo(h, p) }
                        }
                        .padding(vertical = 13.dp)
                ) {
                    Text(text = "重新连接客厅电视", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                }
            } else if (remoteState.phase == GolfPhase.LOBBY || remoteState.phase == GolfPhase.PODIUM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1.4f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xFFF59E0B), Color(0xFFE11D48))))
                            .clickable { client.sendCommand("start") }
                            .padding(vertical = 13.dp)
                    ) {
                        Text(
                            text = if (remoteState.phase == GolfPhase.LOBBY) "🚀 开始 9 洞！" else "🏆 再来一局！",
                            color = Color.White,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF1E293B))
                            .border(1.dp, Color(0x66F6B987), RoundedCornerShape(14.dp))
                            .clickable { client.sendCommand("toggle_mode") }
                            .padding(vertical = 13.dp)
                    ) {
                        Text(
                            text = if (remoteState.playMode == GolfPlayMode.TURN_BASED) "🏆 轮流竞技" else "⚡ 全员混战",
                            color = Color(0xFFFDE68A),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            // 巨型全屏盲按「体感握杆区」（轮到你时亮金提示直接挥手机，围观时自动锁定防误触）
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(28.dp))
                    .background(gripColor)
                    .border(
                        width = if (isGripPressed || (canGripSwing && remoteState.isMyTurn)) 3.5.dp else 1.5.dp,
                        color = when {
                            isGripPressed -> Color(0xFFFDE047)
                            canGripSwing && remoteState.isMyTurn -> Color(0xFF4ADE80)
                            else -> Color(0x33FFFFFF)
                        },
                        shape = RoundedCornerShape(28.dp)
                    )
                    .pointerInput(canGripSwing) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!canGripSwing) return@awaitEachGesture
                            isGripPressed = true
                            motionSensor.setGripHeld(true)
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id }
                                if (ch == null || !ch.pressed) break
                            }
                            isGripPressed = false
                            motionSensor.setGripHeld(false)
                        }
                    }
                    .padding(22.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (isSpectating) {
                        PetMascotPortrait(
                            avatarId = remoteState.turnPlayerAvatarId,
                            size = 104.dp,
                            roundedCard = true
                        )
                    } else {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(104.dp)
                                .clip(CircleShape)
                                .background(if (isGripPressed) Color(0x33FDE047) else Color(0x22FFFFFF))
                                .border(2.dp, if (isGripPressed) Color(0xFFFDE047) else Color(0x44FFFFFF), CircleShape)
                        ) {
                            Text(
                                text = when {
                                    remoteState.sunk -> "🏆"
                                    isGripPressed -> "🏌️"
                                    else -> "⛳"
                                },
                                fontSize = 48.sp
                            )
                        }
                    }

                    Text(
                        text = when {
                            lastShotBanner.isNotBlank() -> lastShotBanner
                            isSpectating -> "👀 正在围观 ${remoteState.turnPlayerEmoji} ${remoteState.turnPlayerName} 挥杆"
                            isGripPressed && liveChargePower > 0.14f -> "蓄力 ${(liveChargePower * 100).toInt()}% · 向前挥出！"
                            isGripPressed -> "方向已锁定！现在挥动手机击球！"
                            else -> remoteState.statusText
                        },
                        color = if (isSpectating) Color(0xFFCBD5E1) else Color(0xFFFFFBEB),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )

                    Text(
                        text = when {
                            isSpectating -> "抬头看电视吃瓜！点下面表情给 TA 加油或搞心态"
                            isGripPressed -> "轻挥 = 温柔推杆  |  猛挥 = 火焰抽射\n松开手指可取消本次挥杆"
                            else -> "① 抬头看电视，左右轻转手机瞄准\n② 按住本区域锁定方向，直接挥手机击球！"
                        },
                        color = Color(0xFF94A3B8),
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 20.sp
                    )
                }
            }

            // 底部：微调方向兜底 + 客厅互动表情快捷栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val emotes = listOf("🔥", "😂", "👏", "😱", "💥")
                emotes.forEach { emo ->
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color(0xFF1A152B))
                            .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                            .clickable {
                                client.sendEmote(emo)
                                motionSensor.triggerHapticByKind("WALL")
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(text = emo, fontSize = 22.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.SensPresetChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .weight(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color(0xFFF59E0B) else Color(0xFF1E293B))
            .clickable { onClick() }
            .padding(vertical = 7.dp)
    ) {
        Text(
            text = text,
            color = if (selected) Color(0xFF1A0F1F) else Color(0xFFE2E8F0),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
