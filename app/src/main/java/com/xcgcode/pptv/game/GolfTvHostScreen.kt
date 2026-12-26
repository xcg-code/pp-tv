package com.xcgcode.pptv.game

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun GolfTvHostScreen(
    onExitToHome: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val controller = remember { GolfGameController(scope) }
    val snap by controller.snapshot.collectAsState()
    val serverAddr by controller.serverAddress.collectAsState()
    val playingFocus = remember { FocusRequester() }
    val inActiveHole = snap.phase == GolfPhase.PLAYING || snap.phase == GolfPhase.HOLE_SUMMARY

    BackHandler(enabled = true) {
        if (inActiveHole) {
            controller.returnToLobby()
        } else {
            onExitToHome()
        }
    }

    LaunchedEffect(inActiveHole) {
        if (inActiveHole) {
            delay(50L)
            runCatching { playingFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        controller.startHost()
        onDispose {
            controller.stopHost()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0F1A))
            .focusRequester(playingFocus)
            .focusable(enabled = inActiveHole)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BACK,
                    AndroidKeyEvent.KEYCODE_ESCAPE -> {
                        if (snap.phase == GolfPhase.PLAYING || snap.phase == GolfPhase.HOLE_SUMMARY) {
                            controller.returnToLobby()
                        } else {
                            onExitToHome()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (snap.phase == GolfPhase.PLAYING || snap.phase == GolfPhase.HOLE_SUMMARY) {
                            controller.nextHoleNow()
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
    ) {
        when (snap.phase) {
            GolfPhase.LOBBY -> GolfLobbyView(
                snap = snap,
                serverAddr = serverAddr,
                onToggleMode = { controller.togglePlayMode() },
                onStartMatch = {
                    if (snap.players.isEmpty()) controller.startSoloPracticeIfEmpty() else controller.startMatch()
                },
                onExit = onExitToHome
            )

            GolfPhase.PLAYING, GolfPhase.HOLE_SUMMARY -> {
                GolfCourseCanvas(snap = snap)
                GolfHudOverlay(
                    snap = snap,
                    onNextHole = { controller.nextHoleNow() },
                    onBackLobby = { controller.returnToLobby() }
                )
                if (snap.phase == GolfPhase.HOLE_SUMMARY) {
                    GolfHoleSummaryOverlay(snap = snap)
                }
            }

            GolfPhase.PODIUM -> GolfPodiumView(
                snap = snap,
                onPlayAgain = { controller.startMatch() },
                onBackLobby = { controller.returnToLobby() },
                onExit = onExitToHome
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GolfLobbyView(
    snap: GolfSnapshot,
    serverAddr: Pair<String, Int>?,
    onToggleMode: () -> Unit,
    onStartMatch: () -> Unit,
    onExit: () -> Unit
) {
    val startFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { startFocus.requestFocus() }
    }

    val joinUrl = serverAddr?.let { "http://${it.first}:${it.second}/" }
    val qrBitmap = remember(joinUrl) {
        joinUrl?.let { generateGolfQr(it, 360) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF121C2B), Color(0xFF1C132A), Color(0xFF0B1418))
                )
            )
            .padding(horizontal = 44.dp, vertical = 30.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(32.dp)
        ) {
            // 左侧：标题、连接指引、已加入玩家列表与开局按钮
            Column(
                modifier = Modifier
                    .weight(1.35f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(text = "⛳", fontSize = 36.sp)
                        Column {
                            Text(
                                text = "皮皮客厅体感高尔夫",
                                color = Color(0xFFFFE5C7),
                                fontSize = 32.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "9 大奇趣机关球洞 · 球撞球互坑 · 全程抬头看电视挥手机！",
                                color = Color(0xFFCBD5E1),
                                fontSize = 14.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0x8814232E))
                            .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(16.dp))
                            .padding(horizontal = 18.dp, vertical = 14.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "🏌️ 推荐玩法（安卓真挥杆体感 · 0 延迟）",
                                color = Color(0xFF7DD3FC),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "1. 每台安卓手机打开「皮皮家族TV」→ 点击「手机变体感球杆」",
                                color = Color(0xFFE2E8F0),
                                fontSize = 14.sp
                            )
                            Text(
                                text = "2. 连同一 Wi-Fi 自动秒连本电视 → 按住屏幕任意位置，直接挥手机打球！",
                                color = Color(0xFFE2E8F0),
                                fontSize = 14.sp
                            )
                            Text(
                                text = "💡 亲友没装 App 也可直接扫右侧二维码用浏览器拉杆加入（支持 2~12 人）",
                                color = Color(0xFFFDE68A),
                                fontSize = 13.sp
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = "已加入玩家 (${snap.players.count { it.connected }} 人在线)",
                        color = Color(0xFFF6B987),
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (snap.players.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x55181226))
                                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                                .padding(vertical = 22.dp, horizontal = 18.dp)
                        ) {
                            Text(
                                text = "等待家里手机连接中... 手机打开「体感球杆」或扫右侧二维码即可上桌！",
                                color = Color(0xFF94A3B8),
                                fontSize = 15.sp
                            )
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            snap.players.forEach { p ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(Color(0xCC181B2C))
                                        .border(2.dp, p.avatar.color.copy(alpha = if (p.connected) 0.9f else 0.3f), RoundedCornerShape(14.dp))
                                        .padding(horizontal = 14.dp, vertical = 10.dp)
                                ) {
                                    Text(text = p.avatar.emoji, fontSize = 24.sp)
                                    Column {
                                        Text(
                                            text = p.name,
                                            color = Color.White,
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = if (p.connected) "已就绪" else "已离线",
                                            color = if (p.connected) Color(0xFF4ADE80) else Color(0xFF94A3B8),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部电视遥控器操作栏
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    GolfActionBtn(
                        text = if (snap.players.isEmpty()) "单人预览球场" else "🚀 开始 9 洞 (${snap.players.size}人)",
                        primary = true,
                        modifier = Modifier.focusRequester(startFocus),
                        onClick = onStartMatch
                    )
                    GolfActionBtn(
                        text = if (snap.playMode == GolfPlayMode.TURN_BASED) "🏆 轮流竞技(点切换)" else "⚡ 全员混战(点切换)",
                        primary = false,
                        onClick = onToggleMode
                    )
                    GolfActionBtn(
                        text = "返回首页",
                        primary = false,
                        onClick = onExit
                    )
                }
            }

            // 右侧：局域网二维码与房间号卡片
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(0.65f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0x99111827))
                    .border(1.5.dp, Color(0x66F6B987), RoundedCornerShape(22.dp))
                    .padding(22.dp)
            ) {
                Text(
                    text = "扫码快速加入",
                    color = Color(0xFFF6B987),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(14.dp))
                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(10.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "扫码加入高尔夫",
                            modifier = Modifier.size(210.dp)
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(210.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1E293B))
                    ) {
                        Text(text = "正在启动局域网服务...", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = serverAddr?.let { "${it.first}:${it.second}" } ?: "未获取到局域网 IP",
                    color = Color(0xFF38BDF8),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "保持手机与电视在同一 Wi-Fi",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun GolfCourseCanvas(snap: GolfSnapshot) {
    val course = snap.course
    val emojiPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
    }
    val namePaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val scale = min(size.width / GolfCourses.WORLD_W, size.height / GolfCourses.WORLD_H)
        val baseOffX = (size.width - GolfCourses.WORLD_W * scale) * 0.5f
        val baseOffY = (size.height - GolfCourses.WORLD_H * scale) * 0.5f
        val shakeX = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val shakeY = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val ox = baseOffX + shakeX
        val oy = baseOffY + shakeY

        fun wx(x: Float) = ox + x * scale
        fun wy(y: Float) = oy + y * scale
        fun ws(v: Float) = v * scale

        // 1. 全屏背景渐变
        drawRect(
            brush = Brush.verticalGradient(listOf(course.bgTop, course.bgBottom)),
            size = size
        )

        val b = course.bounds
        val bw = ws(b.right - b.left)
        val bh = ws(b.bottom - b.top)

        // 2. 外木框阴影与暖木护栏
        drawRoundRect(
            color = Color(0x66000000),
            topLeft = Offset(wx(b.left - 18f), wy(b.top - 12f)),
            size = Size(ws(b.right - b.left + 36f), ws(b.bottom - b.top + 38f)),
            cornerRadius = CornerRadius(ws(26f), ws(26f))
        )
        drawRoundRect(
            brush = Brush.linearGradient(listOf(Color(0xFF9C6644), Color(0xFF6B4226))),
            topLeft = Offset(wx(b.left - 14f), wy(b.top - 14f)),
            size = Size(ws(b.right - b.left + 28f), ws(b.bottom - b.top + 28f)),
            cornerRadius = CornerRadius(ws(22f), ws(22f))
        )

        // 3. 翠绿双色修剪草坪条纹
        drawRoundRect(
            color = course.turfLight,
            topLeft = Offset(wx(b.left), wy(b.top)),
            size = Size(bw, bh),
            cornerRadius = CornerRadius(ws(12f), ws(12f))
        )
        val stripeWidth = 70f
        var sx = b.left
        var alt = false
        while (sx < b.right) {
            if (alt) {
                val sw = min(stripeWidth, b.right - sx)
                drawRect(
                    color = course.turfDark,
                    topLeft = Offset(wx(sx), wy(b.top)),
                    size = Size(ws(sw), bh)
                )
            }
            sx += stripeWidth
            alt = !alt
        }

        // 4. 冰面滑梯区
        for (ice in course.iceZones) {
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xCC7DD3FC), Color(0xCCBAE6FD)),
                    start = Offset(wx(ice.left), wy(ice.top)),
                    end = Offset(wx(ice.right), wy(ice.bottom))
                ),
                topLeft = Offset(wx(ice.left), wy(ice.top)),
                size = Size(ws(ice.right - ice.left), ws(ice.bottom - ice.top)),
                cornerRadius = CornerRadius(ws(14f), ws(14f))
            )
            drawRoundRect(
                color = Color(0xAAFFFFFF),
                topLeft = Offset(wx(ice.left), wy(ice.top)),
                size = Size(ws(ice.right - ice.left), ws(ice.bottom - ice.top)),
                cornerRadius = CornerRadius(ws(14f), ws(14f)),
                style = Stroke(width = ws(3f))
            )
        }

        // 5. 沙坑区
        for (sand in course.sandZones) {
            drawRoundRect(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFFDE68A), Color(0xFFEAB308)),
                    center = Offset(wx((sand.left + sand.right) / 2f), wy((sand.top + sand.bottom) / 2f)),
                    radius = ws(maxOf(sand.right - sand.left, sand.bottom - sand.top) * 0.7f)
                ),
                topLeft = Offset(wx(sand.left), wy(sand.top)),
                size = Size(ws(sand.right - sand.left), ws(sand.bottom - sand.top)),
                cornerRadius = CornerRadius(ws(26f), ws(26f))
            )
        }

        // 6. 水塘区（带动态水波纹）
        for (water in course.waterZones) {
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFF0284C7), Color(0xFF0369A1)),
                    startY = wy(water.top),
                    endY = wy(water.bottom)
                ),
                topLeft = Offset(wx(water.left), wy(water.top)),
                size = Size(ws(water.right - water.left), ws(water.bottom - water.top)),
                cornerRadius = CornerRadius(ws(14f), ws(14f))
            )
            val waveShift = sin(snap.elapsedSec * 2.5f) * 10f
            var wyPos = water.top + 36f
            while (wyPos < water.bottom - 20f) {
                drawLine(
                    color = Color(0x44BAE6FD),
                    start = Offset(wx(water.left + 22f + waveShift), wy(wyPos)),
                    end = Offset(wx(water.right - 22f + waveShift), wy(wyPos)),
                    strokeWidth = ws(3f),
                    cap = StrokeCap.Round
                )
                wyPos += 42f
            }
        }

        // 7. 发光加速带（流动箭头）
        for (pad in course.boostPads) {
            val z = pad.zone
            drawRoundRect(
                color = Color(0xCC10B981),
                topLeft = Offset(wx(z.left), wy(z.top)),
                size = Size(ws(z.right - z.left), ws(z.bottom - z.top)),
                cornerRadius = CornerRadius(ws(10f), ws(10f))
            )
            drawRoundRect(
                color = Color(0xFF6EE7B7),
                topLeft = Offset(wx(z.left), wy(z.top)),
                size = Size(ws(z.right - z.left), ws(z.bottom - z.top)),
                cornerRadius = CornerRadius(ws(10f), ws(10f)),
                style = Stroke(width = ws(2.5f))
            )
            val cx = (z.left + z.right) * 0.5f
            val cy = (z.top + z.bottom) * 0.5f
            val phase = (snap.elapsedSec * 2.2f) % 1f
            for (k in -1..1) {
                val shift = (k + phase - 0.5f) * 44f
                val ax = cx + pad.dirX * shift
                val ay = cy + pad.dirY * shift
                drawBoostChevron(wx(ax), wy(ay), pad.dirX, pad.dirY, ws(14f))
            }
        }

        // 8. 时空传送门
        for (portal in course.portals) {
            drawPortalGlow(wx(portal.ax), wy(portal.ay), ws(portal.radius), Color(0xFFA855F7), snap.elapsedSec)
            drawPortalGlow(wx(portal.bx), wy(portal.by), ws(portal.radius), Color(0xFFF59E0B), -snap.elapsedSec)
        }

        // 9. 静态护栏墙
        for (wall in course.walls) {
            drawRoundRect(
                color = Color(0x55000000),
                topLeft = Offset(wx(wall.left + 4f), wy(wall.top + 6f)),
                size = Size(ws(wall.right - wall.left), ws(wall.bottom - wall.top)),
                cornerRadius = CornerRadius(ws(8f), ws(8f))
            )
            drawRoundRect(
                brush = Brush.linearGradient(listOf(Color(0xFFB07D56), Color(0xFF7F5539))),
                topLeft = Offset(wx(wall.left), wy(wall.top)),
                size = Size(ws(wall.right - wall.left), ws(wall.bottom - wall.top)),
                cornerRadius = CornerRadius(ws(8f), ws(8f))
            )
            drawRoundRect(
                color = Color(0x66FFE4C4),
                topLeft = Offset(wx(wall.left), wy(wall.top)),
                size = Size(ws(wall.right - wall.left), ws(wall.bottom - wall.top)),
                cornerRadius = CornerRadius(ws(8f), ws(8f)),
                style = Stroke(width = ws(2f))
            )
        }

        // 10. 旋转风车与移动闸门
        for (mw in course.movingWalls) {
            val angle = mw.angularSpeed * snap.elapsedSec + mw.phaseOffset
            val cx = mw.pivotX + sin(mw.slideSpeed * snap.elapsedSec + mw.phaseOffset) * mw.slideAmpX
            val cy = mw.pivotY + sin(mw.slideSpeed * snap.elapsedSec + mw.phaseOffset) * mw.slideAmpY
            val ux = cos(angle) * mw.halfLength
            val uy = sin(angle) * mw.halfLength
            drawLine(
                color = Color(0x55000000),
                start = Offset(wx(cx - ux + 4f), wy(cy - uy + 6f)),
                end = Offset(wx(cx + ux + 4f), wy(cy + uy + 6f)),
                strokeWidth = ws(mw.thickness),
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color(0xFFF59E0B),
                start = Offset(wx(cx - ux), wy(cy - uy)),
                end = Offset(wx(cx + ux), wy(cy + uy)),
                strokeWidth = ws(mw.thickness),
                cap = StrokeCap.Round
            )
            drawLine(
                color = Color(0xFFFFFBEB),
                start = Offset(wx(cx - ux * 0.85f), wy(cy - uy * 0.85f)),
                end = Offset(wx(cx + ux * 0.85f), wy(cy + uy * 0.85f)),
                strokeWidth = ws(mw.thickness * 0.35f),
                cap = StrokeCap.Round
            )
            drawCircle(
                color = Color(0xFFEA580C),
                radius = ws(mw.thickness * 0.72f),
                center = Offset(wx(cx), wy(cy))
            )
        }

        // 11. Q 弹蘑菇柱
        for (bumper in course.bumpers) {
            val pulse = 1f + sin(snap.elapsedSec * 4f + bumper.x * 0.01f) * 0.04f
            val br = ws(bumper.radius * pulse)
            drawCircle(
                color = Color(0x55000000),
                radius = br,
                center = Offset(wx(bumper.x + 4f), wy(bumper.y + 6f))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFFDA4AF), Color(0xFFE11D48)),
                    center = Offset(wx(bumper.x - bumper.radius * 0.25f), wy(bumper.y - bumper.radius * 0.25f)),
                    radius = br * 1.2f
                ),
                radius = br,
                center = Offset(wx(bumper.x), wy(bumper.y))
            )
            drawCircle(
                color = Color(0xFFFFF1F2),
                radius = br,
                center = Offset(wx(bumper.x), wy(bumper.y)),
                style = Stroke(width = ws(3.5f))
            )
        }

        // 12. 发球区标记与球洞旗杆
        drawCircle(
            color = Color(0x33FFFFFF),
            radius = ws(42f),
            center = Offset(wx(course.teeX), wy(course.teeY)),
            style = Stroke(width = ws(2.5f))
        )
        // 球洞光圈与黑洞
        val cupCenter = Offset(wx(course.holeX), wy(course.holeY))
        drawCircle(
            color = Color(0x44FDE047),
            radius = ws(GolfCourses.CUP_RADIUS + 8f + sin(snap.elapsedSec * 3.5f) * 3f),
            center = cupCenter,
            style = Stroke(width = ws(3f))
        )
        drawCircle(color = Color(0xFF0F172A), radius = ws(GolfCourses.CUP_RADIUS), center = cupCenter)
        drawCircle(color = Color(0xFFCBD5E1), radius = ws(GolfCourses.CUP_RADIUS), center = cupCenter, style = Stroke(width = ws(3f)))

        // 飘动小红旗
        val poleTop = Offset(cupCenter.x, cupCenter.y - ws(64f))
        drawLine(color = Color(0xFFFFFBEB), start = cupCenter, end = poleTop, strokeWidth = ws(4f), cap = StrokeCap.Round)
        val wave = sin(snap.elapsedSec * 5f) * ws(4f)
        val flagPath = Path().apply {
            moveTo(poleTop.x, poleTop.y)
            lineTo(poleTop.x + ws(42f), poleTop.y + ws(12f) + wave)
            lineTo(poleTop.x, poleTop.y + ws(26f))
            close()
        }
        drawPath(flagPath, color = Color(0xFFEF4444))

        // 13. 玩家球拖尾、实时瞄准线、力度蓄力条、萌宠球体与气泡
        for (p in snap.players) {
            if (p.sunk && p.sinkAnimProgress >= 0.99f) continue

            // 拖尾
            if (p.trail.size >= 2) {
                for (i in 1 until p.trail.size) {
                    val alpha = (i.toFloat() / p.trail.size) * 0.55f
                    drawLine(
                        color = p.avatar.color.copy(alpha = alpha),
                        start = Offset(wx(p.trail[i - 1].x), wy(p.trail[i - 1].y)),
                        end = Offset(wx(p.trail[i].x), wy(p.trail[i].y)),
                        strokeWidth = ws(GolfCourses.BALL_RADIUS * 1.15f * (i.toFloat() / p.trail.size)),
                        cap = StrokeCap.Round
                    )
                }
            }

            val ballCenter = Offset(wx(p.x), wy(p.y))
            val ballScale = if (p.sunk) (1f - p.sinkAnimProgress * 0.85f).coerceAtLeast(0.15f) else 1f
            val ballR = ws(GolfCourses.BALL_RADIUS * ballScale)
            val isActiveTurn = snap.playMode == GolfPlayMode.SIMULTANEOUS || p.id == snap.activePlayerId

            // 轮流竞技模式下，为当前击球手绘制醒目金色聚光呼吸环
            if (snap.playMode == GolfPlayMode.TURN_BASED && isActiveTurn && !p.sunk) {
                val haloR = ws(GolfCourses.BALL_RADIUS + 14f + sin(snap.elapsedSec * 5f) * 4f)
                drawCircle(
                    color = Color(0x55FDE047),
                    radius = haloR + ws(6f),
                    center = ballCenter
                )
                drawCircle(
                    color = Color(0xFFFDE047),
                    radius = haloR,
                    center = ballCenter,
                    style = Stroke(width = ws(3.5f))
                )
            }

            // 实时瞄准激光线与蓄力弧（仅轮到该玩家且停球未进洞时展示，全场聚焦不杂乱）
            if (isActiveTurn && !p.sunk && !p.isMoving && p.connected) {
                val aimLen = if (p.isCharging) ws(95f + p.chargePower * 220f) else ws(115f)
                val endX = ballCenter.x + cos(p.aimAngle) * aimLen
                val endY = ballCenter.y + sin(p.aimAngle) * aimLen
                val aimColor = when {
                    !p.isCharging -> p.avatar.color.copy(alpha = 0.8f)
                    p.chargePower < 0.45f -> Color(0xFF4ADE80)
                    p.chargePower < 0.80f -> Color(0xFFFACC15)
                    else -> Color(0xFFFB7185)
                }
                drawLine(
                    color = aimColor,
                    start = ballCenter,
                    end = Offset(endX, endY),
                    strokeWidth = ws(if (p.isCharging) 6.5f else 4f),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(ws(12f), ws(9f)), -snap.elapsedSec * ws(45f))
                )
                drawCircle(color = aimColor, radius = ws(5.5f), center = Offset(endX, endY))

                if (p.isCharging) {
                    val arcR = ws(GolfCourses.BALL_RADIUS + 14f)
                    drawArc(
                        color = aimColor,
                        startAngle = -90f,
                        sweepAngle = 360f * p.chargePower,
                        useCenter = false,
                        topLeft = Offset(ballCenter.x - arcR, ballCenter.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = ws(5.5f), cap = StrokeCap.Round)
                    )
                }
            }

            // 球体阴影 + 3D 球体 + 彩色外框
            drawCircle(
                color = Color(0x55000000),
                radius = ballR,
                center = Offset(ballCenter.x + ws(3f), ballCenter.y + ws(5f))
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color.White, Color(0xFFF1F5F9), p.avatar.color.copy(alpha = 0.35f)),
                    center = Offset(ballCenter.x - ballR * 0.3f, ballCenter.y - ballR * 0.3f),
                    radius = ballR * 1.4f
                ),
                radius = ballR,
                center = ballCenter
            )
            drawCircle(
                color = p.avatar.color,
                radius = ballR,
                center = ballCenter,
                style = Stroke(width = ws(3.5f))
            )

            // 球面萌宠头像 + 头顶名字 + 表情气泡
            drawIntoCanvas { canvas ->
                val nc = canvas.nativeCanvas
                emojiPaint.textSize = ballR * 1.25f
                nc.drawText(p.avatar.emoji, ballCenter.x, ballCenter.y + ballR * 0.44f, emojiPaint)

                if (!p.sunk) {
                    namePaint.textSize = ws(14.5f)
                    namePaint.color = Color(0xCC000000).toArgb()
                    nc.drawText(p.name, ballCenter.x + ws(1.5f), ballCenter.y - ballR - ws(6.5f), namePaint)
                    namePaint.color = Color.White.toArgb()
                    nc.drawText(p.name, ballCenter.x, ballCenter.y - ballR - ws(8f), namePaint)

                    if (!p.emote.isNullOrBlank()) {
                        emojiPaint.textSize = ws(28f)
                        nc.drawText(p.emote, ballCenter.x, ballCenter.y - ballR - ws(28f), emojiPaint)
                    }
                }
            }
        }

        // 14. 礼花/撞击粒子与飘字提示
        for (pt in snap.particles) {
            val alpha = (pt.life / pt.maxLife).coerceIn(0f, 1f)
            drawCircle(
                color = pt.color.copy(alpha = alpha),
                radius = ws(pt.radius * (0.4f + 0.6f * alpha)),
                center = Offset(wx(pt.x), wy(pt.y))
            )
        }
        drawIntoCanvas { canvas ->
            val nc = canvas.nativeCanvas
            for (c in snap.callouts) {
                val alpha = (c.life / c.maxLife).coerceIn(0f, 1f)
                namePaint.textSize = ws(22f)
                namePaint.color = c.color.copy(alpha = alpha).toArgb()
                nc.drawText(c.text, wx(c.x), wy(c.y), namePaint)
            }
        }
    }
}

private fun DrawScope.drawBoostChevron(cx: Float, cy: Float, dx: Float, dy: Float, size: Float) {
    val px = -dy
    val py = dx
    val tip = Offset(cx + dx * size * 0.6f, cy + dy * size * 0.6f)
    val left = Offset(cx - dx * size * 0.4f + px * size * 0.65f, cy - dy * size * 0.4f + py * size * 0.65f)
    val right = Offset(cx - dx * size * 0.4f - px * size * 0.65f, cy - dy * size * 0.4f - py * size * 0.65f)
    drawLine(Color(0xEEECFDF5), left, tip, strokeWidth = size * 0.25f, cap = StrokeCap.Round)
    drawLine(Color(0xEEECFDF5), right, tip, strokeWidth = size * 0.25f, cap = StrokeCap.Round)
}

private fun DrawScope.drawPortalGlow(cx: Float, cy: Float, r: Float, color: Color, t: Float) {
    val center = Offset(cx, cy)
    drawCircle(
        brush = Brush.radialGradient(
            listOf(color.copy(alpha = 0.85f), color.copy(alpha = 0.25f), Color.Transparent),
            center = center,
            radius = r * 1.45f
        ),
        radius = r * 1.45f,
        center = center
    )
    drawCircle(color = Color(0xFF0F172A), radius = r * 0.52f, center = center)
    val startDeg = ((t * 140f) % 360f)
    drawArc(
        color = Color.White,
        startAngle = startDeg,
        sweepAngle = 210f,
        useCenter = false,
        topLeft = Offset(cx - r * 0.82f, cy - r * 0.82f),
        size = Size(r * 1.64f, r * 1.64f),
        style = Stroke(width = r * 0.14f, cap = StrokeCap.Round)
    )
}

@Composable
private fun GolfHudOverlay(
    snap: GolfSnapshot,
    onNextHole: () -> Unit,
    onBackLobby: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        // 左：球洞与标准杆
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xB80E1624))
                .border(1.dp, Color(0x55F6B987), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            Text(
                text = "第 ${snap.course.number}/${snap.totalCourses} 洞",
                color = Color(0xFFF6B987),
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Text(
                text = "${snap.course.name} · Par ${snap.course.par}",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }

        // 中：轮流竞技当前击球手聚光横幅 / 全员混战冲刺倒计时
        val turnPlayer = snap.players.firstOrNull { it.id == snap.activePlayerId }
        if (snap.playMode == GolfPlayMode.TURN_BASED && turnPlayer != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(22.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xE6B45309), Color(0xE69F1239))))
                    .border(2.dp, Color(0xFFFDE047), RoundedCornerShape(22.dp))
                    .padding(horizontal = 20.dp, vertical = 7.dp)
            ) {
                Text(
                    text = "🎯 轮到 ${turnPlayer.avatar.emoji} ${turnPlayer.name} 挥杆 · ${snap.turnSecondsLeft.toInt()}s",
                    color = Color(0xFFFFFBEB),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold
                )
            }
        } else if (snap.holeCountdownSec >= 0f) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xDD991B1B))
                    .border(1.5.dp, Color(0xFFFDE047), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(
                    text = "⏱ 冲刺倒计时 ${snap.holeCountdownSec.toInt()}s",
                    color = Color(0xFFFFFBEB),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // 右：实时玩家杆数条 + 快捷键提示
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            snap.players.take(6).forEach { p ->
                val isTurn = snap.playMode == GolfPlayMode.TURN_BASED && p.id == snap.activePlayerId
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            when {
                                p.sunk -> Color(0xCC14532D)
                                isTurn -> Color(0xDD78350F)
                                else -> Color(0xB8111827)
                            }
                        )
                        .border(if (isTurn) 2.5.dp else 1.5.dp, if (isTurn) Color(0xFFFDE047) else p.avatar.color, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(text = p.avatar.emoji, fontSize = 15.sp)
                    Text(
                        text = p.name,
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (p.sunk) "⛳${p.strokesThisHole}" else "${p.strokesThisHole}杆",
                        color = if (p.sunk) Color(0xFF86EFAC) else Color(0xFFFDE68A),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Text(
                text = "右键跳洞 · 返回大厅",
                color = Color(0xAA94A3B8),
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable { onNextHole() }
                    .padding(start = 6.dp)
            )
            // 供触屏快速返回
            Text(
                text = "大厅",
                color = Color(0xCCF6B987),
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x881E293B))
                    .clickable { onBackLobby() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun GolfHoleSummaryOverlay(snap: GolfSnapshot) {
    val ranked = snap.players.sortedWith(compareBy<GolfPlayerState> { it.totalStrokes }.thenBy { it.strokesThisHole })
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0x88070B14))
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .width(520.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(Color(0xF013192B))
                .border(1.5.dp, Color(0x99F6B987), RoundedCornerShape(22.dp))
                .padding(26.dp)
        ) {
            Text(
                text = "⛳ 第 ${snap.course.number} 洞 · ${snap.course.name} 战报",
                color = Color(0xFFF6B987),
                fontSize = 22.sp,
                fontWeight = FontWeight.ExtraBold
            )
            ranked.forEachIndexed { idx, p ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (idx == 0) Color(0x44F59E0B) else Color(0x441E293B))
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(text = "#${idx + 1}", color = Color(0xFFFDE68A), fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(text = p.avatar.emoji, fontSize = 22.sp)
                        Text(text = p.name, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = "本洞 ${p.strokesThisHole} 杆  |  总计 ${p.totalStrokes} 杆",
                        color = Color(0xFFBAE6FD),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Text(
                text = "${snap.summarySecondsLeft} 秒后自动进入下一洞...",
                color = Color(0xFF94A3B8),
                fontSize = 13.sp
            )
        }
    }
}

@Composable
private fun GolfPodiumView(
    snap: GolfSnapshot,
    onPlayAgain: () -> Unit,
    onBackLobby: () -> Unit,
    onExit: () -> Unit
) {
    val replayFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { replayFocus.requestFocus() }
    }

    val ranked = snap.players.sortedWith(compareBy<GolfPlayerState> { it.totalStrokes }.thenByDescending { it.holeInOnes })
    val bumpKing = snap.players.maxByOrNull { it.bumpsCaused }?.takeIf { it.bumpsCaused > 0 }
    val waterKing = snap.players.maxByOrNull { it.waterSplashes }?.takeIf { it.waterSplashes > 0 }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(listOf(Color(0xFF1F1135), Color(0xFF0B1120)))
            )
            .padding(36.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(18.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "🏆 皮皮家族高尔夫 · 黄金颁奖台 🏆",
                color = Color(0xFFFDE047),
                fontSize = 32.sp,
                fontWeight = FontWeight.ExtraBold
            )

            // 前三名颁奖台
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.padding(top = 12.dp)
            ) {
                val top3 = ranked.take(3)
                val order = when (top3.size) {
                    1 -> listOf(0)
                    2 -> listOf(1, 0)
                    else -> listOf(1, 0, 2)
                }
                for (rankIdx in order) {
                    val p = top3[rankIdx]
                    val barHeight = when (rankIdx) {
                        0 -> 150.dp
                        1 -> 112.dp
                        else -> 88.dp
                    }
                    val medal = when (rankIdx) {
                        0 -> "👑 冠军"
                        1 -> "🥈 亚军"
                        else -> "🥉 季军"
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(text = p.avatar.emoji, fontSize = if (rankIdx == 0) 52.sp else 40.sp)
                        Text(text = p.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(text = "总计 ${p.totalStrokes} 杆", color = Color(0xFFFDE68A), fontSize = 14.sp)
                        Spacer(modifier = Modifier.height(8.dp))
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier
                                .width(150.dp)
                                .height(barHeight)
                                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                .background(p.avatar.color.copy(alpha = 0.85f))
                                .padding(top = 14.dp)
                        ) {
                            Text(text = medal, color = Color(0xFF0F172A), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            // 趣味称号条
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (bumpKing != null) {
                    AwardBadge("💥 撞人狂魔：${bumpKing.name} (${bumpKing.bumpsCaused}次)")
                }
                if (waterKing != null) {
                    AwardBadge("🌊 落水专业户：${waterKing.name} (${waterKing.waterSplashes}次)")
                }
                val hio = snap.players.maxByOrNull { it.holeInOnes }?.takeIf { it.holeInOnes > 0 }
                if (hio != null) {
                    AwardBadge("🎯 一杆奇迹王：${hio.name} (${hio.holeInOnes}次)")
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                GolfActionBtn(
                    text = "再来 9 洞大乱斗",
                    primary = true,
                    modifier = Modifier.focusRequester(replayFocus),
                    onClick = onPlayAgain
                )
                GolfActionBtn(text = "返回扫码大厅", primary = false, onClick = onBackLobby)
                GolfActionBtn(text = "回皮皮首页", primary = false, onClick = onExit)
            }
        }
    }
}

@Composable
private fun AwardBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0x552E1065))
            .border(1.dp, Color(0x88C084FC), RoundedCornerShape(20.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Text(text = text, color = Color(0xFFF3E8FF), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun GolfActionBtn(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused && primary -> Color(0xFFF59E0B)
        focused -> Color(0xFF334155)
        primary -> Color(0xFFE11D48)
        else -> Color(0xFF1E293B)
    }
    Box(
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color(0xFFFFFBEB) else Color(0x44FFFFFF),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 24.dp, vertical = 14.dp)
    ) {
        Text(
            text = text,
            color = if (focused && primary) Color(0xFF1A0F1F) else Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

private fun generateGolfQr(content: String, sizePx: Int): Bitmap? {
    return runCatching {
        val hints = mapOf(
            EncodeHintType.MARGIN to 1,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) 0xFF111827.toInt() else 0xFFFFFFFF.toInt()
            }
        }
        Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    }.getOrNull()
}
