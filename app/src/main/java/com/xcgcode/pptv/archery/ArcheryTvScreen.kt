package com.xcgcode.pptv.archery

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.RectF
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.xcgcode.pptv.richman.RichmanAvatarPortrait
import com.xcgcode.pptv.richman.RichmanAvatars
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.random.Random

@Composable
fun ArcheryTvScreen(
    onExitToHub: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context) {
        val appCtx = context.applicationContext
        ArcheryGameController(
            scope = scope,
            avatarByteProvider = { id ->
                val av = RichmanAvatars.byId(id)
                runCatching {
                    appCtx.resources.openRawResource(av.drawableRes).use { it.readBytes() }
                }.getOrNull() ?: runCatching {
                    val bmp = BitmapFactory.decodeResource(appCtx.resources, av.drawableRes)
                        ?: return@runCatching null
                    val baos = ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                    bmp.recycle()
                    baos.toByteArray()
                }.getOrNull()
            }
        )
    }

    val snap by controller.snapshot.collectAsState()
    val serverAddr by controller.serverAddress.collectAsState()
    val playFocus = remember { FocusRequester() }
    val isInMatch = snap.phase != ArcheryPhase.LOBBY && snap.phase != ArcheryPhase.PODIUM

    val backdropCache = remember { mutableMapOf<ArcheryRoundType, Bitmap>() }
    val currentBackdrop = remember(snap.roundType) {
        backdropCache.getOrPut(snap.roundType) {
            ArcheryRangeBaker.bakeBackdrop(snap.roundType)
        }
    }

    BackHandler(enabled = true) {
        if (snap.phase != ArcheryPhase.LOBBY) {
            controller.returnToLobby()
        } else {
            onExitToHub()
        }
    }

    LaunchedEffect(isInMatch) {
        if (isInMatch) {
            delay(50L)
            runCatching { playFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        controller.startHost()
        onDispose {
            controller.stopHost()
            backdropCache.values.forEach { runCatching { it.recycle() } }
            backdropCache.clear()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0E1B))
            .focusRequester(playFocus)
            .focusable(enabled = isInMatch)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BACK,
                    AndroidKeyEvent.KEYCODE_ESCAPE -> {
                        if (snap.phase != ArcheryPhase.LOBBY) controller.returnToLobby()
                        else onExitToHub()
                        true
                    }
                    else -> false
                }
            }
    ) {
        when (snap.phase) {
            ArcheryPhase.LOBBY -> ArcheryLobbyView(
                snap = snap,
                serverAddr = serverAddr,
                onToggleBots = { controller.toggleFillBots() },
                onStartMatch = { controller.startMatch() },
                onExit = onExitToHub
            )

            ArcheryPhase.PODIUM -> ArcheryPodiumView(
                snap = snap,
                onPlayAgain = { controller.startMatch() },
                onBackLobby = { controller.returnToLobby() },
                onExit = onExitToHub
            )

            else -> {
                ArcheryRangeCanvas(snap = snap, backdrop = currentBackdrop)
                ArcheryMatchHudOverlay(
                    snap = snap,
                    onBackLobby = { controller.returnToLobby() }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArcheryLobbyView(
    snap: ArcherySnapshot,
    serverAddr: Pair<String, Int>?,
    onToggleBots: () -> Unit,
    onStartMatch: () -> Unit,
    onExit: () -> Unit
) {
    val startFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { startFocus.requestFocus() }
    }

    val joinUrl = serverAddr?.let { "http://${it.first}:${it.second}/" }
    val qrBitmap = remember(joinUrl) { joinUrl?.let { generateArcheryQr(it, 340) } }
    val humans = snap.players.filter { !it.isBot }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Color(0xFF0E172A), Color(0xFF1E1338), Color(0xFF0F241E))))
            .padding(horizontal = 40.dp, vertical = 26.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(26.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.42f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(text = "🏹", fontSize = 36.sp)
                        Column {
                            Text(
                                text = "4K 客厅神射手",
                                color = Color(0xFFFFE5C7),
                                fontSize = 30.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "第一人称景深靶场 · 晃动手机瞄准 · 单键长按蓄力松手放箭",
                                color = Color(0xFFCBD5E1),
                                fontSize = 13.sp
                            )
                        }
                    }

                    // 4 轮综艺闯关赛程卡
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        val stages = listOf(
                            Triple("1. 奥运十环", "静止标准靶", Color(0xFF0EA5E9)),
                            Triple("2. 樱花移靶", "侧风 + 移动", Color(0xFFEC4899)),
                            Triple("3. 派对狂欢", "气球金苹果炸弹", Color(0xFFF59E0B)),
                            Triple("4. 双倍决胜", "强风 2× 翻盘", Color(0xFFEF4444))
                        )
                        stages.forEach { (t, sub, col) ->
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0xAA131A2C))
                                    .border(1.2.dp, col.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                Text(text = t, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                                Text(text = sub, color = col, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "已就位射手 (${humans.count { it.connected }} 人在线)",
                            color = Color(0xFFF6B987),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        ArcherySmallChip(
                            text = if (snap.fillBotIfSolo) "单人自动配 AI 陪练：开" else "单人自动配 AI 陪练：关",
                            selected = snap.fillBotIfSolo,
                            onClick = onToggleBots
                        )
                    }

                    if (humans.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x66161329))
                                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                                .padding(vertical = 16.dp, horizontal = 16.dp)
                        ) {
                            Text(
                                text = "🔥 家里安卓手机（推荐）：打开手机版「皮皮家族TV」→ 家庭娱乐 →「手机变体感弓箭」，0.5 秒自动搜到客厅电视，享 100Hz 原生真陀螺仪晃动瞄准！\n💡 来客免装：直接微信扫右侧二维码即可加入一起玩。",
                                color = Color(0xFFCBD5E1),
                                fontSize = 13.sp,
                                lineHeight = 20.sp
                            )
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            humans.forEach { p ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xCC181B2C))
                                        .border(2.dp, p.avatar.color.copy(alpha = if (p.connected) 0.95f else 0.3f), RoundedCornerShape(16.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    RichmanAvatarPortrait(avatarId = p.avatarId, size = 46.dp, roundedCard = true)
                                    Column {
                                        Text(text = p.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = when {
                                                !p.connected -> "已离线"
                                                p.isNativeGyro -> "🎯 原生真陀螺仪"
                                                else -> "📱 微信扫码已连"
                                            },
                                            color = if (p.isNativeGyro) Color(0xFFFDE047) else Color(0xFF86EFAC),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ArcheryActionBtn(
                        text = if (humans.isEmpty()) "🏹 启动 AI 表演赛" else "🚀 立即开始 4 轮射箭赛 (${humans.size}人)",
                        primary = true,
                        modifier = Modifier.focusRequester(startFocus),
                        onClick = onStartMatch
                    )
                    ArcheryActionBtn(text = "返回家庭娱乐", primary = false, onClick = onExit)
                }
            }

            // 右侧接入说明 + 微信扫码兜底
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xAA111827))
                    .border(1.5.dp, Color(0x8838BDF8), RoundedCornerShape(22.dp))
                    .padding(18.dp)
            ) {
                Text(text = "📱 手机接入方式", color = Color(0xFFFDE047), fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "App 原生陀螺仪自动发现 · 客人微信扫码直入",
                    color = Color(0xFFCBD5E1),
                    fontSize = 11.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                if (qrBitmap != null) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.White)
                            .padding(10.dp)
                    ) {
                        Image(
                            bitmap = qrBitmap.asImageBitmap(),
                            contentDescription = "微信扫码加入神射手",
                            modifier = Modifier.size(205.dp)
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(205.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1E293B))
                    ) {
                        Text(text = "正在启动局域网联机...", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = serverAddr?.let { "${it.first}:${it.second}" } ?: "未获取到局域网 IP",
                    color = Color(0xFF38BDF8),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "同 Wi-Fi 自动广播信标已开启", color = Color(0xFF86EFAC), fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ArcheryRangeCanvas(
    snap: ArcherySnapshot,
    backdrop: Bitmap
) {
    val bmpPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val emojiPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER } }
    val dstRect = remember { RectF() }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val baseScale = min(size.width / ArcherySnapshot.WORLD_W, size.height / ArcherySnapshot.WORLD_H)
        val zoom = snap.cameraZoom.coerceIn(1f, 2.0f)
        val scale = baseScale * zoom

        val shakeX = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * baseScale else 0f
        val shakeY = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * baseScale else 0f

        val ox = size.width * 0.5f - snap.cameraFocusX * scale + shakeX
        val oy = size.height * 0.5f - snap.cameraFocusY * scale + shakeY

        val wx: (Float) -> Float = { ox + it * scale }
        val wy: (Float) -> Float = { oy + it * scale }
        val ws: (Float) -> Float = { it * scale }

        // 1. 4K 预烘焙靶场大背景
        drawIntoCanvas { canvas ->
            if (!backdrop.isRecycled) {
                dstRect.set(wx(0f), wy(0f), wx(ArcherySnapshot.WORLD_W), wy(ArcherySnapshot.WORLD_H))
                canvas.nativeCanvas.drawBitmap(backdrop, null, dstRect, bmpPaint)
            }
        }

        // 2. 靶场两侧飘动风旗（直观呈现实时侧风！）
        if (!snap.roundType.isCarnival) {
            drawWindFlag(wx(300f), wy(505f), snap.windX, snap.elapsedSec, ws)
            drawWindFlag(wx(1300f), wy(505f), snap.windX, snap.elapsedSec, ws)
        }

        // 3. 靶盘 / 嘉年华靶物
        if (snap.roundType.isCarnival) {
            drawCarnivalItems(snap.carnivalItems, snap.elapsedSec, wx, wy, ws, emojiPaint)
            for (arr in snap.stuckArrows) {
                drawEmbeddedArrow(wx(arr.worldX), wy(arr.worldY), arr.color, arr.wobbleTimer, snap.elapsedSec, ws)
            }
        } else {
            drawOlympicTargetAndStand(
                cx = snap.targetCenterX,
                cy = snap.targetCenterY,
                radius = snap.roundType.targetRadius,
                stuckArrows = snap.stuckArrows,
                elapsedSec = snap.elapsedSec,
                wx = wx,
                wy = wy,
                ws = ws
            )
            // 脱靶插在草地/空气中的箭
            for (arr in snap.stuckArrows) {
                if (!arr.attachedToTarget) {
                    drawEmbeddedArrow(wx(arr.worldX), wy(arr.worldY), arr.color, arr.wobbleTimer, snap.elapsedSec, ws)
                }
            }
        }

        // 4. 随风飘舞的樱花瓣/风丝
        for (pt in snap.petals) {
            val px = wx(pt.x)
            val py = wy(pt.y)
            rotate(degrees = pt.rotDeg, pivot = Offset(px, py)) {
                drawOval(
                    color = pt.color,
                    topLeft = Offset(px - ws(pt.size), py - ws(pt.size * 0.55f)),
                    size = androidx.compose.ui.geometry.Size(ws(pt.size * 2f), ws(pt.size * 1.1f))
                )
            }
        }

        // 5. 飞行中的 3D 抛物线箭矢
        val flight = snap.activeFlight
        if (snap.phase == ArcheryPhase.FLIGHT && flight != null) {
            drawFlyingArrow3D(flight, wx, wy, ws)
        }

        // 6. 粒子爆炸 / 十环金花 / 苹果爆汁
        for (pt in snap.particles) {
            val alpha = (pt.life / pt.maxLife).coerceIn(0f, 1f)
            drawCircle(
                color = pt.color.copy(alpha = alpha),
                radius = ws(pt.radius * (0.45f + 0.55f * alpha)),
                center = Offset(wx(pt.x), wy(pt.y))
            )
        }

        // 7. 瞄准阶段：全息准星 + 前景第一人称立体长弓（前景弓不随变焦消失，始终紧贴视线下方！）
        if (snap.phase == ArcheryPhase.AIMING) {
            val shooterColor = snap.players.firstOrNull { it.id == snap.activePlayerId }?.avatar?.color ?: Color(0xFFF59E0B)
            drawAimReticle(
                cx = wx(snap.reticleWorldX),
                cy = wy(snap.reticleWorldY),
                charge = snap.drawCharge,
                isDrawing = snap.isDrawing,
                tremorIntensity = snap.tremorIntensity,
                shooterColor = shooterColor,
                ws = ws
            )

            // 前景弓按基础屏幕坐标绘制，模拟眼睛紧贴弓弦拉近的沉浸感
            val hudOx = (size.width - ArcherySnapshot.WORLD_W * baseScale) * 0.5f
            val hudOy = (size.height - ArcherySnapshot.WORLD_H * baseScale) * 0.5f
            val hx: (Float) -> Float = { hudOx + it * baseScale }
            val hy: (Float) -> Float = { hudOy + it * baseScale }
            val hs: (Float) -> Float = { it * baseScale }
            drawFirstPersonBow(snap, shooterColor, hx, hy, hs)

            // 拉满弓弦时边缘电影级暗角压迫感
            if (snap.isDrawing && snap.drawCharge > 0.3f) {
                val vigAlpha = ((snap.drawCharge - 0.3f) * 0.45f).coerceIn(0f, 0.36f)
                drawRect(
                    brush = Brush.radialGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = vigAlpha)),
                        center = Offset(size.width * 0.5f, size.height * 0.5f),
                        radius = size.width * 0.62f
                    )
                )
            }
        }
    }
}

@Composable
private fun ArcheryMatchHudOverlay(
    snap: ArcherySnapshot,
    onBackLobby: () -> Unit
) {
    val active = snap.players.firstOrNull { it.id == snap.activePlayerId }
    val ranked = snap.players.sortedByDescending { it.totalScore }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 18.dp)
    ) {
        // 顶部状态栏：赛制轮次 + 实时风向仪 + 当前射手聚光条 + 返回大厅
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xCC0D1426))
                        .border(1.2.dp, Color(0x88F59E0B), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(text = snap.roundType.title, color = Color(0xFFFDE68A), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                    Text(text = snap.roundType.badge, color = Color(0xFF7DD3FC), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }

                // 实时风向指示牌
                val windDir = when {
                    abs(snap.windX) < 0.35f -> "🍃 微风无偏"
                    snap.windX > 0f -> "💨 向右吹 ${String.format(Locale.US, "%.1f", abs(snap.windX))} m/s →"
                    else -> "← 向左吹 ${String.format(Locale.US, "%.1f", abs(snap.windX))} m/s 💨"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (abs(snap.windX) >= 3.2f) Color(0xDD7F1D1D) else Color(0xCC0F172A))
                        .border(1.2.dp, if (abs(snap.windX) >= 3.2f) Color(0xFFFB7185) else Color(0x6638BDF8), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(text = windDir, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (active != null && (snap.phase == ArcheryPhase.AIMING || snap.phase == ArcheryPhase.FLIGHT)) {
                val statusTxt = when {
                    snap.phase == ArcheryPhase.FLIGHT -> "箭矢破空飞驰！"
                    snap.tremorIntensity > 0.25f -> "手在抖了！快放箭！"
                    snap.isDrawing -> "满弦蓄力 ${(snap.drawCharge * 100).toInt()}%"
                    else -> "第 ${snap.currentArrowIndex}/${snap.roundType.arrowsPerPlayer} 箭 · 剩 ${snap.turnSecondsLeft.toInt()}s"
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(24.dp))
                        .background(Brush.horizontalGradient(listOf(Color(0xE6B45309), Color(0xE69F1239))))
                        .border(2.dp, Color(0xFFFDE047), RoundedCornerShape(24.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    RichmanAvatarPortrait(avatarId = active.avatarId, size = 32.dp)
                    Column {
                        Text(text = "当前射手：${active.name}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                        Text(text = statusTxt, color = Color(0xFFFDE68A), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Text(
                text = "返回大厅",
                color = Color(0xFFF6B987),
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xAA1E293B))
                    .clickable { onBackLobby() }
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
        }

        // 中央大屏特写提示：开轮预告 / 命中高光播报 / 轮次小结
        when (snap.phase) {
            ArcheryPhase.ROUND_INTRO -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xE810162B))
                        .border(2.5.dp, Color(0xFFFDE047), RoundedCornerShape(24.dp))
                        .padding(horizontal = 36.dp, vertical = 22.dp)
                ) {
                    Text(text = snap.roundType.badge, color = Color(0xFFFDE047), fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(text = snap.roundType.title, color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
                    Text(text = snap.roundType.subtitle, color = Color(0xFFCBD5E1), fontSize = 15.sp)
                }
            }

            ArcheryPhase.IMPACT -> {
                val fl = snap.activeFlight
                if (fl != null) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 74.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xE810162B))
                            .border(2.5.dp, fl.accentColor, RoundedCornerShape(20.dp))
                            .padding(horizontal = 28.dp, vertical = 14.dp)
                    ) {
                        Text(text = fl.resolvedLabel, color = Color(0xFFFFFBEB), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                        Text(text = fl.resolvedDetail, color = Color(0xFFCBD5E1), fontSize = 14.sp)
                    }
                }
            }

            ArcheryPhase.ROUND_SUMMARY -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color(0xEE0F172A))
                        .border(2.dp, Color(0xFFF59E0B), RoundedCornerShape(24.dp))
                        .padding(horizontal = 32.dp, vertical = 20.dp)
                ) {
                    Text(text = "📊 ${snap.roundType.title} · 积分榜", color = Color(0xFFFDE047), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    ranked.forEachIndexed { idx, p ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .width(380.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (idx == 0) Color(0x55B45309) else Color(0x661E293B))
                                .padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Text(text = "#${idx + 1}", color = Color(0xFFFDE047), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                            RichmanAvatarPortrait(avatarId = p.avatarId, size = 34.dp, roundedCard = true, showCrown = idx == 0)
                            Text(text = p.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            Text(text = "本轮 +${String.format(Locale.US, "%.1f", p.roundScore)}", color = Color(0xFF7DD3FC), fontSize = 13.sp)
                            Text(text = "总 ${String.format(Locale.US, "%.1f", p.totalScore)}", color = Color(0xFFFDE047), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            else -> Unit
        }

        // 底部实时射手得分条（简洁紧凑，绝不遮挡靶面和前景弓！）
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.align(Alignment.BottomStart)
        ) {
            ranked.take(4).forEachIndexed { idx, p ->
                val isTurn = p.id == snap.activePlayerId
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(if (isTurn) Color(0xDD451A03) else Color(0xCC0F172A))
                        .border(if (isTurn) 2.2.dp else 1.dp, if (isTurn) Color(0xFFFDE047) else p.avatar.color.copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    RichmanAvatarPortrait(avatarId = p.avatarId, size = 32.dp, roundedCard = true, showCrown = idx == 0)
                    Column {
                        Text(
                            text = p.name,
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${String.format(Locale.US, "%.1f", p.totalScore)} 分",
                            color = Color(0xFFFDE047),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArcheryPodiumView(
    snap: ArcherySnapshot,
    onPlayAgain: () -> Unit,
    onBackLobby: () -> Unit,
    onExit: () -> Unit
) {
    val replayFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { replayFocus.requestFocus() }
    }

    val ranked = snap.players.sortedByDescending { it.totalScore }
    val sniper = snap.players.maxByOrNull { it.maxSingleShot }?.takeIf { it.maxSingleShot > 0f }
    val bullKing = snap.players.maxByOrNull { it.bullseyes }?.takeIf { it.bullseyes > 0 }
    val appleKing = snap.players.maxByOrNull { it.applesHit }?.takeIf { it.applesHit > 0 }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1F123B), Color(0xFF0A1020))))
            .padding(32.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "👑 4K 客厅神射手 · 颁奖领奖台 👑",
                color = Color(0xFFFDE047),
                fontSize = 30.sp,
                fontWeight = FontWeight.ExtraBold
            )

            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.padding(top = 8.dp)
            ) {
                val top3 = ranked.take(3)
                val order = when (top3.size) {
                    1 -> listOf(0)
                    2 -> listOf(1, 0)
                    else -> listOf(1, 0, 2)
                }
                for (rankIdx in order) {
                    val p = top3[rankIdx]
                    val barH = when (rankIdx) {
                        0 -> 142.dp
                        1 -> 106.dp
                        else -> 84.dp
                    }
                    val medal = when (rankIdx) {
                        0 -> "👑 客厅箭神"
                        1 -> "🥈 百步穿杨"
                        else -> "🥉 追风射手"
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        RichmanAvatarPortrait(avatarId = p.avatarId, size = if (rankIdx == 0) 102.dp else 76.dp, roundedCard = true, showCrown = rankIdx == 0)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = p.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(text = "总分 ${String.format(Locale.US, "%.1f", p.totalScore)}", color = Color(0xFFFDE68A), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier
                                .width(164.dp)
                                .height(barH)
                                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                .background(p.avatar.color.copy(alpha = 0.9f))
                                .padding(top = 12.dp)
                        ) {
                            Text(text = medal, color = Color(0xFF0F172A), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sniper != null) {
                    ArcheryBadge("🎯 最佳单箭：${sniper.name} (${String.format(Locale.US, "%.1f", sniper.maxSingleShot)}分)")
                }
                if (bullKing != null) {
                    ArcheryBadge("🔥 十环狂魔：${bullKing.name} (${bullKing.bullseyes}次十环)")
                }
                if (appleKing != null) {
                    ArcheryBadge("🍎 金苹果杀手：${appleKing.name} (${appleKing.applesHit}颗)")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ArcheryActionBtn(
                    text = "🏹 再来一局！",
                    primary = true,
                    modifier = Modifier.focusRequester(replayFocus),
                    onClick = onPlayAgain
                )
                ArcheryActionBtn(text = "返回扫码大厅", primary = false, onClick = onBackLobby)
                ArcheryActionBtn(text = "回家庭娱乐", primary = false, onClick = onExit)
            }
        }
    }
}

@Composable
private fun ArcheryBadge(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color(0x552E1065))
            .border(1.dp, Color(0x88C084FC), RoundedCornerShape(20.dp))
            .padding(horizontal = 14.dp, vertical = 7.dp)
    ) {
        Text(text = text, color = Color(0xFFF3E8FF), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ArcherySmallChip(text: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(if (focused) Color(0xFFF59E0B) else if (selected) Color(0xFF0EA5E9) else Color(0xFF1E293B))
            .border(if (focused) 2.dp else 1.dp, if (focused) Color.White else Color(0x55FFFFFF), RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(text = text, color = if (focused) Color(0xFF0F172A) else Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ArcheryActionBtn(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused && primary -> Brush.horizontalGradient(listOf(Color(0xFFFBBF24), Color(0xFFF43F5E)))
        primary -> Brush.horizontalGradient(listOf(Color(0xFFD97706), Color(0xFFE11D48)))
        focused -> Brush.horizontalGradient(listOf(Color(0xFF334155), Color(0xFF475569)))
        else -> Brush.horizontalGradient(listOf(Color(0xFF1E293B), Color(0xFF1E293B)))
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Color(0x44FFFFFF), RoundedCornerShape(14.dp))
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

private fun generateArcheryQr(content: String, sizePx: Int): Bitmap? = runCatching {
    val hints = mapOf(EncodeHintType.MARGIN to 1)
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        val offset = y * sizePx
        for (x in 0 until sizePx) {
            pixels[offset + x] = if (matrix[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888).apply {
        setPixels(pixels, 0, sizePx, 0, 0, sizePx, sizePx)
    }
}.getOrNull()
