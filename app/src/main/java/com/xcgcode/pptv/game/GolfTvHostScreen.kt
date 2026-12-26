package com.xcgcode.pptv.game

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RectF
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun GolfTvHostScreen(
    onExitToHome: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context) {
        val appCtx = context.applicationContext
        GolfGameController(
            scope = scope,
            avatarByteProvider = { id ->
                val av = GolfAvatars.byId(id)
                runCatching {
                    appCtx.resources.openRawResource(av.drawableRes).use { it.readBytes() }
                }.getOrNull() ?: runCatching {
                    val bmp = android.graphics.BitmapFactory.decodeResource(appCtx.resources, av.drawableRes)
                        ?: return@runCatching null
                    val baos = java.io.ByteArrayOutputStream()
                    bmp.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                    bmp.recycle()
                    baos.toByteArray()
                }.getOrNull()
            }
        )
    }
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
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xCC181B2C))
                                        .border(2.dp, p.avatar.color.copy(alpha = if (p.connected) 0.9f else 0.3f), RoundedCornerShape(16.dp))
                                        .padding(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    PetMascotPortrait(
                                        avatarId = p.avatarId,
                                        size = 56.dp,
                                        roundedCard = true
                                    )
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                text = p.name,
                                                color = Color.White,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                text = p.avatar.title,
                                                color = p.avatar.trailColor,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Text(
                                            text = if (p.connected) "✨ ${p.avatar.skillName} · ${p.avatar.skillDesc}" else "已离线",
                                            color = if (p.connected) Color(0xFF86EFAC) else Color(0xFF94A3B8),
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
    val context = LocalContext.current
    val course = snap.course
    val avatarCache = remember(context) { GolfAvatarBitmapCache(context.applicationContext) }
    val avatarBitmapPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val avatarDstRect = remember { RectF() }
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
    val pillBgPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
    }
    // 外围风景树与花丛固定点位（零每帧随机抖动）
    val sceneryTrees = remember(course.number) {
        listOf(
            Triple(42f, 165f, 44f),
            Triple(36f, 415f, 50f),
            Triple(48f, 690f, 46f),
            Triple(1558f, 180f, 48f),
            Triple(1564f, 460f, 44f),
            Triple(1552f, 740f, 52f),
            Triple(290f, 882f, 38f),
            Triple(1290f, 884f, 42f)
        )
    }
    val ambientMotes = remember {
        List(18) { i ->
            Triple((i * 97 + 60) % 1540 + 30f, (i * 53 + 110) % 760 + 90f, 0.6f + (i % 4) * 0.35f)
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

        // 1. 度假海岛/极光氛围外景底图 + 阳光光晕
        drawRect(
            brush = Brush.verticalGradient(listOf(course.bgTop, course.bgBottom)),
            size = size
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0x38FDE68A), Color(0x1438BDF8), Color.Transparent),
                center = Offset(wx(260f), wy(120f)),
                radius = ws(680f)
            ),
            radius = ws(680f),
            center = Offset(wx(260f), wy(120f))
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0x28F472B6), Color.Transparent),
                center = Offset(wx(1420f), wy(760f)),
                radius = ws(520f)
            ),
            radius = ws(520f),
            center = Offset(wx(1420f), wy(760f))
        )

        val b = course.bounds
        val bw = ws(b.right - b.left)
        val bh = ws(b.bottom - b.top)

        // 外围草坪裙边与木质露台底座（2.5D 立体沙盘感）
        drawRoundRect(
            color = Color(0x88000000),
            topLeft = Offset(wx(b.left - 24f), wy(b.top - 8f)),
            size = Size(ws(b.right - b.left + 52f), ws(b.bottom - b.top + 54f)),
            cornerRadius = CornerRadius(ws(34f), ws(34f))
        )
        // 2.5D 底座深色厚度前立面
        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(Color(0xFF5A331C), Color(0xFF3A1F10)),
                startY = wy(b.top),
                endY = wy(b.bottom + 32f)
            ),
            topLeft = Offset(wx(b.left - 20f), wy(b.top - 6f)),
            size = Size(ws(b.right - b.left + 40f), ws(b.bottom - b.top + 36f)),
            cornerRadius = CornerRadius(ws(26f), ws(26f))
        )
        // 2.5D 顶部暖柚木护栏框 + 铜钉装饰
        drawRoundRect(
            brush = Brush.linearGradient(
                listOf(Color(0xFFC08552), Color(0xFF9C6644), Color(0xFF7B4B2A)),
                start = Offset(wx(b.left - 20f), wy(b.top - 20f)),
                end = Offset(wx(b.right + 20f), wy(b.bottom + 20f))
            ),
            topLeft = Offset(wx(b.left - 20f), wy(b.top - 20f)),
            size = Size(ws(b.right - b.left + 40f), ws(b.bottom - b.top + 38f)),
            cornerRadius = CornerRadius(ws(24f), ws(24f))
        )
        drawRoundRect(
            color = Color(0x55FFF1D6),
            topLeft = Offset(wx(b.left - 19f), wy(b.top - 19f)),
            size = Size(ws(b.right - b.left + 38f), ws(b.bottom - b.top + 36f)),
            cornerRadius = CornerRadius(ws(23f), ws(23f)),
            style = Stroke(width = ws(2.5f))
        )
        // 四角黄铜铆钉
        val cornerStuds = listOf(
            Offset(wx(b.left - 10f), wy(b.top - 10f)),
            Offset(wx(b.right + 10f), wy(b.top - 10f)),
            Offset(wx(b.left - 10f), wy(b.bottom + 8f)),
            Offset(wx(b.right + 10f), wy(b.bottom + 8f))
        )
        for (stud in cornerStuds) {
            drawCircle(color = Color(0xFF5C3A21), radius = ws(5.5f), center = stud)
            drawCircle(color = Color(0xFFFDE68A), radius = ws(3.8f), center = Offset(stud.x - ws(0.8f), stud.y - ws(0.8f)))
        }

        // 3. 精细修剪草坪（双色竖条纹 + 棋盘微光 + 四周内凹阴影 AO）
        drawRoundRect(
            color = course.turfLight,
            topLeft = Offset(wx(b.left), wy(b.top)),
            size = Size(bw, bh),
            cornerRadius = CornerRadius(ws(10f), ws(10f))
        )
        val stripeWidth = 64f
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
        // 柔和横向交叉割草微光（球场真实立体条纹感）
        var sy = b.top
        var altY = false
        while (sy < b.bottom) {
            if (altY) {
                val sh = min(64f, b.bottom - sy)
                drawRect(
                    color = Color(0x0EFFFFFF),
                    topLeft = Offset(wx(b.left), wy(sy)),
                    size = Size(bw, ws(sh))
                )
            }
            sy += 64f
            altY = !altY
        }
        // 顶部与左侧内凹环境光遮蔽阴影（让草坪真正嵌在木框里面！）
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color(0x52000000), Color.Transparent),
                startY = wy(b.top),
                endY = wy(b.top + 28f)
            ),
            topLeft = Offset(wx(b.left), wy(b.top)),
            size = Size(bw, ws(28f))
        )
        drawRect(
            brush = Brush.horizontalGradient(
                listOf(Color(0x3D000000), Color.Transparent),
                startX = wx(b.left),
                endX = wx(b.left + 24f)
            ),
            topLeft = Offset(wx(b.left), wy(b.top)),
            size = Size(ws(24f), bh)
        )

        // 果岭洞口周围的嫩绿推杆光环
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0x4086EFAC), Color(0x1A4ADE80), Color.Transparent),
                center = Offset(wx(course.holeX), wy(course.holeY)),
                radius = ws(115f)
            ),
            radius = ws(115f),
            center = Offset(wx(course.holeX), wy(course.holeY))
        )

        // 4. 冰面滑梯区（霜晶质感 + 动态斜向玻璃反光）
        for (ice in course.iceZones) {
            val iw = ws(ice.right - ice.left)
            val ih = ws(ice.bottom - ice.top)
            drawRoundRect(
                color = Color(0x330C4A6E),
                topLeft = Offset(wx(ice.left - 3f), wy(ice.top - 3f)),
                size = Size(iw + ws(6f), ih + ws(6f)),
                cornerRadius = CornerRadius(ws(18f), ws(18f))
            )
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xD87DD3FC), Color(0xE0E0F2FE), Color(0xD838BDF8)),
                    start = Offset(wx(ice.left), wy(ice.top)),
                    end = Offset(wx(ice.right), wy(ice.bottom))
                ),
                topLeft = Offset(wx(ice.left), wy(ice.top)),
                size = Size(iw, ih),
                cornerRadius = CornerRadius(ws(15f), ws(15f))
            )
            // 斜向冰面晶莹高光条
            val sheen = ((snap.elapsedSec * 40f) % (ice.right - ice.left))
            val glX = ice.left + sheen
            drawLine(
                color = Color(0x55FFFFFF),
                start = Offset(wx(glX.coerceIn(ice.left + 12f, ice.right - 12f)), wy(ice.top + 10f)),
                end = Offset(wx((glX - 60f).coerceIn(ice.left + 12f, ice.right - 12f)), wy(ice.bottom - 10f)),
                strokeWidth = ws(16f),
                cap = StrokeCap.Round
            )
            drawRoundRect(
                color = Color(0xCCFFFFFF),
                topLeft = Offset(wx(ice.left), wy(ice.top)),
                size = Size(iw, ih),
                cornerRadius = CornerRadius(ws(15f), ws(15f)),
                style = Stroke(width = ws(3f))
            )
        }

        // 5. 沙坑区（下凹阴影唇边 + 细沙耙纹）
        for (sand in course.sandZones) {
            val sw = ws(sand.right - sand.left)
            val sh = ws(sand.bottom - sand.top)
            drawRoundRect(
                color = Color(0xFF92600A),
                topLeft = Offset(wx(sand.left), wy(sand.top)),
                size = Size(sw, sh),
                cornerRadius = CornerRadius(ws(28f), ws(28f))
            )
            drawRoundRect(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFFEF3C7), Color(0xFFFCD34D), Color(0xFFD97706)),
                    center = Offset(wx((sand.left + sand.right) * 0.45f), wy((sand.top + sand.bottom) * 0.42f)),
                    radius = ws(maxOf(sand.right - sand.left, sand.bottom - sand.top) * 0.72f)
                ),
                topLeft = Offset(wx(sand.left + 3f), wy(sand.top + 6f)),
                size = Size(sw - ws(6f), sh - ws(8f)),
                cornerRadius = CornerRadius(ws(25f), ws(25f))
            )
            // 日式枯山水沙坑耙纹
            var ry = sand.top + 28f
            while (ry < sand.bottom - 22f) {
                drawLine(
                    color = Color(0x38B45309),
                    start = Offset(wx(sand.left + 26f), wy(ry)),
                    end = Offset(wx(sand.right - 26f), wy(ry)),
                    strokeWidth = ws(2.5f),
                    cap = StrokeCap.Round
                )
                ry += 22f
            }
        }

        // 6. 碧蓝水塘（浅滩石岸 + 深浅渐变 + 动态水波 + 浮动荷叶与粉荷花）
        for (water in course.waterZones) {
            val ww = ws(water.right - water.left)
            val wh = ws(water.bottom - water.top)
            // 浅石护岸外圈
            drawRoundRect(
                color = Color(0xFF155E75),
                topLeft = Offset(wx(water.left - 3f), wy(water.top - 3f)),
                size = Size(ww + ws(6f), wh + ws(6f)),
                cornerRadius = CornerRadius(ws(18f), ws(18f))
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0xFF0EA5E9), Color(0xFF0284C7), Color(0xFF0369A1)),
                    startY = wy(water.top),
                    endY = wy(water.bottom)
                ),
                topLeft = Offset(wx(water.left), wy(water.top + 4f)),
                size = Size(ww, wh - ws(4f)),
                cornerRadius = CornerRadius(ws(15f), ws(15f))
            )
            // 内岸顶阴影
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color(0x55082F49), Color.Transparent),
                    startY = wy(water.top + 4f),
                    endY = wy(water.top + 22f)
                ),
                topLeft = Offset(wx(water.left + 4f), wy(water.top + 4f)),
                size = Size(ww - ws(8f), ws(18f))
            )
            // 动态亮晶晶水波纹
            val waveShift = sin(snap.elapsedSec * 2.2f) * 14f
            var wyPos = water.top + 34f
            var rowIdx = 0
            while (wyPos < water.bottom - 20f) {
                val dir = if (rowIdx % 2 == 0) 1f else -1f
                drawLine(
                    color = Color(0x48E0F2FE),
                    start = Offset(wx(water.left + 24f + waveShift * dir), wy(wyPos)),
                    end = Offset(wx(water.right - 24f + waveShift * dir), wy(wyPos)),
                    strokeWidth = ws(3f),
                    cap = StrokeCap.Round,
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(ws(36f), ws(24f)), 0f)
                )
                wyPos += 38f
                rowIdx++
            }
            // 精致小荷叶 + 粉荷花点缀
            if (water.right - water.left > 140f && water.bottom - water.top > 95f) {
                val lx = water.left + (water.right - water.left) * 0.28f + sin(snap.elapsedSec * 1.3f) * 4f
                val ly = water.top + (water.bottom - water.top) * 0.55f + cos(snap.elapsedSec * 1.1f) * 3f
                drawCircle(color = Color(0xFF15803D), radius = ws(16f), center = Offset(wx(lx), wy(ly)))
                drawCircle(color = Color(0xFF22C55E), radius = ws(13f), center = Offset(wx(lx - 1f), wy(ly - 1f)))
                drawCircle(color = Color(0xFFF9A8D4), radius = ws(6.5f), center = Offset(wx(lx + 2f), wy(ly - 2f)))
                drawCircle(color = Color(0xFFFDE047), radius = ws(2.6f), center = Offset(wx(lx + 2f), wy(ly - 2f)))
            }
        }

        // 7. 发光能量加速带（金属槽边框 + 多层呼吸流光箭头）
        for (pad in course.boostPads) {
            val z = pad.zone
            drawRoundRect(
                color = Color(0xFF064E3B),
                topLeft = Offset(wx(z.left - 3f), wy(z.top - 3f)),
                size = Size(ws(z.right - z.left + 6f), ws(z.bottom - z.top + 6f)),
                cornerRadius = CornerRadius(ws(13f), ws(13f))
            )
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xDD059669), Color(0xDD10B981), Color(0xDD34D399)),
                    start = Offset(wx(z.left), wy(z.top)),
                    end = Offset(wx(z.right), wy(z.bottom))
                ),
                topLeft = Offset(wx(z.left), wy(z.top)),
                size = Size(ws(z.right - z.left), ws(z.bottom - z.top)),
                cornerRadius = CornerRadius(ws(10f), ws(10f))
            )
            val cx = (z.left + z.right) * 0.5f
            val cy = (z.top + z.bottom) * 0.5f
            val phase = (snap.elapsedSec * 2.5f) % 1f
            for (k in -1..1) {
                val shift = (k + phase - 0.5f) * 44f
                val ax = cx + pad.dirX * shift
                val ay = cy + pad.dirY * shift
                drawBoostChevron(wx(ax), wy(ay), pad.dirX, pad.dirY, ws(16f))
            }
        }

        // 8. 星云漩涡传送门
        for (portal in course.portals) {
            drawPortalGlow(wx(portal.ax), wy(portal.ay), ws(portal.radius), Color(0xFFA855F7), snap.elapsedSec)
            drawPortalGlow(wx(portal.bx), wy(portal.by), ws(portal.radius), Color(0xFFF59E0B), -snap.elapsedSec)
        }

        // 9. 2.5D 立体厚实木质内墙（阴影 + 暗色前立面 + 高光木纹顶面 + 金属铆钉）
        for (wall in course.walls) {
            val ww = ws(wall.right - wall.left)
            val wh = ws(wall.bottom - wall.top)
            // 地面投影
            drawRoundRect(
                color = Color(0x55000000),
                topLeft = Offset(wx(wall.left + 7f), wy(wall.top + 11f)),
                size = Size(ww, wh + ws(4f)),
                cornerRadius = CornerRadius(ws(10f), ws(10f))
            )
            // 3D 前立面厚度
            drawRoundRect(
                color = Color(0xFF5A331C),
                topLeft = Offset(wx(wall.left), wy(wall.top + 8f)),
                size = Size(ww, wh),
                cornerRadius = CornerRadius(ws(9f), ws(9f))
            )
            // 受光顶面
            drawRoundRect(
                brush = Brush.linearGradient(
                    listOf(Color(0xFFC88F5E), Color(0xFF9C6644)),
                    start = Offset(wx(wall.left), wy(wall.top)),
                    end = Offset(wx(wall.right), wy(wall.bottom))
                ),
                topLeft = Offset(wx(wall.left), wy(wall.top)),
                size = Size(ww, wh - ws(4f)),
                cornerRadius = CornerRadius(ws(9f), ws(9f))
            )
            drawRoundRect(
                color = Color(0x66FFF3DB),
                topLeft = Offset(wx(wall.left + 1f), wy(wall.top + 1f)),
                size = Size(ww - ws(2f), wh - ws(6f)),
                cornerRadius = CornerRadius(ws(8f), ws(8f)),
                style = Stroke(width = ws(2f))
            )
        }

        // 10. 立体旋转风车与移动闸门（带风车木翼格栅 + 红色尖顶塔心）
        for (mw in course.movingWalls) {
            val angle = mw.angularSpeed * snap.elapsedSec + mw.phaseOffset
            val cx = mw.pivotX + sin(mw.slideSpeed * snap.elapsedSec + mw.phaseOffset) * mw.slideAmpX
            val cy = mw.pivotY + sin(mw.slideSpeed * snap.elapsedSec + mw.phaseOffset) * mw.slideAmpY
            val ux = cos(angle) * mw.halfLength
            val uy = sin(angle) * mw.halfLength
            // 地面深阴影
            drawLine(
                color = Color(0x55000000),
                start = Offset(wx(cx - ux + 7f), wy(cy - uy + 12f)),
                end = Offset(wx(cx + ux + 7f), wy(cy + uy + 12f)),
                strokeWidth = ws(mw.thickness + 2f),
                cap = StrokeCap.Round
            )
            // 暗木底层厚度
            drawLine(
                color = Color(0xFFB45309),
                start = Offset(wx(cx - ux), wy(cy - uy + 4f)),
                end = Offset(wx(cx + ux), wy(cy + uy + 4f)),
                strokeWidth = ws(mw.thickness),
                cap = StrokeCap.Round
            )
            // 暖金受光扇叶
            drawLine(
                color = Color(0xFFFBBF24),
                start = Offset(wx(cx - ux), wy(cy - uy)),
                end = Offset(wx(cx + ux), wy(cy + uy)),
                strokeWidth = ws(mw.thickness * 0.88f),
                cap = StrokeCap.Round
            )
            // 中心高光条纹
            drawLine(
                color = Color(0xFFFFFBEB),
                start = Offset(wx(cx - ux * 0.88f), wy(cy - uy * 0.88f)),
                end = Offset(wx(cx + ux * 0.88f), wy(cy + uy * 0.88f)),
                strokeWidth = ws(mw.thickness * 0.28f),
                cap = StrokeCap.Round
            )
            // 立体红顶风车轴心
            drawCircle(color = Color(0x66000000), radius = ws(mw.thickness * 0.88f), center = Offset(wx(cx + 3f), wy(cy + 6f)))
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFFB7185), Color(0xFFBE123C)),
                    center = Offset(wx(cx - 4f), wy(cy - 4f)),
                    radius = ws(mw.thickness)
                ),
                radius = ws(mw.thickness * 0.84f),
                center = Offset(wx(cx), wy(cy))
            )
            drawCircle(color = Color(0xFFFDE68A), radius = ws(mw.thickness * 0.34f), center = Offset(wx(cx), wy(cy)))
        }

        // 11. 3D 糖果感 Q 弹蘑菇柱（发光外圈 + 3D 穹顶高光 + 星星徽章）
        for (bumper in course.bumpers) {
            val pulse = 1f + sin(snap.elapsedSec * 4.2f + bumper.x * 0.01f) * 0.045f
            val br = ws(bumper.radius * pulse)
            val bc = Offset(wx(bumper.x), wy(bumper.y))
            // 柔和霓虹光圈
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x55FB7185), Color.Transparent),
                    center = bc,
                    radius = br * 1.48f
                ),
                radius = br * 1.48f,
                center = bc
            )
            // 地面投影
            drawCircle(
                color = Color(0x5A000000),
                radius = br,
                center = Offset(bc.x + ws(5f), bc.y + ws(9f))
            )
            // 3D 糖果立体半球
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xFFFFE4E6), Color(0xFFFB7185), Color(0xFFBE123C)),
                    center = Offset(bc.x - br * 0.3f, bc.y - br * 0.32f),
                    radius = br * 1.3f
                ),
                radius = br,
                center = bc
            )
            // 奶油白弹力外圈 + 顶部镜面高光月牙
            drawCircle(color = Color(0xFFFFF1F2), radius = br * 0.94f, center = bc, style = Stroke(width = ws(3.8f)))
            drawCircle(color = Color(0xAAFFFFFF), radius = br * 0.24f, center = Offset(bc.x - br * 0.32f, bc.y - br * 0.32f))
            drawCircle(color = Color(0xFFFDE047), radius = br * 0.26f, center = bc)
        }

        // 12. 精致木纹发球垫 + 3D 球洞与三波飘动丝绸旗帜
        drawRoundRect(
            color = Color(0x4414532D),
            topLeft = Offset(wx(course.teeX - 44f), wy(course.teeY - 44f)),
            size = Size(ws(88f), ws(88f)),
            cornerRadius = CornerRadius(ws(18f), ws(18f))
        )
        drawRoundRect(
            color = Color(0x66BBF7D0),
            topLeft = Offset(wx(course.teeX - 44f), wy(course.teeY - 44f)),
            size = Size(ws(88f), ws(88f)),
            cornerRadius = CornerRadius(ws(18f), ws(18f)),
            style = Stroke(width = ws(2.5f))
        )
        // 两个小白发球标桩
        drawCircle(color = Color.White, radius = ws(5f), center = Offset(wx(course.teeX - 30f), wy(course.teeY - 30f)))
        drawCircle(color = Color.White, radius = ws(5f), center = Offset(wx(course.teeX - 30f), wy(course.teeY + 30f)))

        val cupCenter = Offset(wx(course.holeX), wy(course.holeY))
        // 球洞脉冲金环 + 3D 内壁深度
        drawCircle(
            color = Color(0x55FDE047),
            radius = ws(GolfCourses.CUP_RADIUS + 10f + sin(snap.elapsedSec * 3.5f) * 3.5f),
            center = cupCenter,
            style = Stroke(width = ws(3f))
        )
        drawCircle(color = Color(0xFF020617), radius = ws(GolfCourses.CUP_RADIUS), center = cupCenter)
        drawCircle(
            brush = Brush.verticalGradient(
                listOf(Color(0xFF334155), Color(0xFF020617)),
                startY = cupCenter.y - ws(GolfCourses.CUP_RADIUS),
                endY = cupCenter.y + ws(GolfCourses.CUP_RADIUS)
            ),
            radius = ws(GolfCourses.CUP_RADIUS * 0.85f),
            center = Offset(cupCenter.x, cupCenter.y + ws(3f))
        )
        drawCircle(color = Color(0xFFE2E8F0), radius = ws(GolfCourses.CUP_RADIUS), center = cupCenter, style = Stroke(width = ws(3.5f)))

        // 旗杆地面斜阴影 + 金属旗杆 + 丝绸波浪红旗
        drawLine(
            color = Color(0x3D000000),
            start = cupCenter,
            end = Offset(cupCenter.x + ws(48f), cupCenter.y + ws(20f)),
            strokeWidth = ws(4.5f),
            cap = StrokeCap.Round
        )
        val poleTop = Offset(cupCenter.x, cupCenter.y - ws(74f))
        drawLine(color = Color(0xFFF8FAFC), start = cupCenter, end = poleTop, strokeWidth = ws(4.5f), cap = StrokeCap.Round)
        drawCircle(color = Color(0xFFFACC15), radius = ws(5f), center = poleTop)
        val w1 = sin(snap.elapsedSec * 5.2f) * ws(4.5f)
        val w2 = cos(snap.elapsedSec * 5.2f) * ws(3.5f)
        val flagPath = Path().apply {
            moveTo(poleTop.x + ws(2f), poleTop.y + ws(2f))
            quadraticBezierTo(
                poleTop.x + ws(24f), poleTop.y + ws(4f) + w1,
                poleTop.x + ws(50f), poleTop.y + ws(15f) + w2
            )
            quadraticBezierTo(
                poleTop.x + ws(24f), poleTop.y + ws(28f) + w1,
                poleTop.x + ws(2f), poleTop.y + ws(30f)
            )
            close()
        }
        drawPath(
            path = flagPath,
            brush = Brush.horizontalGradient(
                listOf(Color(0xFFEF4444), Color(0xFFFB7185)),
                startX = poleTop.x,
                endX = poleTop.x + ws(52f)
            )
        )

        // 13. 玩家球拖尾、带真实一跳反弹预测的瞄准激光线、3D 萌宠球体与磨砂名牌
        for (p in snap.players) {
            if (p.sunk && p.sinkAnimProgress >= 0.99f) continue

            // 霓虹丝滑拖尾
            if (p.trail.size >= 2) {
                for (i in 1 until p.trail.size) {
                    val frac = i.toFloat() / p.trail.size
                    drawLine(
                        color = p.avatar.color.copy(alpha = frac * 0.6f),
                        start = Offset(wx(p.trail[i - 1].x), wy(p.trail[i - 1].y)),
                        end = Offset(wx(p.trail[i].x), wy(p.trail[i].y)),
                        strokeWidth = ws(GolfCourses.BALL_RADIUS * 1.25f * frac),
                        cap = StrokeCap.Round
                    )
                }
            }

            val ballCenter = Offset(wx(p.x), wy(p.y))
            val ballScale = if (p.sunk) (1f - p.sinkAnimProgress * 0.85f).coerceAtLeast(0.15f) else 1f
            val ballR = ws(GolfCourses.BALL_RADIUS * ballScale)
            val isActiveTurn = snap.playMode == GolfPlayMode.SIMULTANEOUS || p.id == snap.activePlayerId

            // 轮流竞技聚光呼吸光环
            if (snap.playMode == GolfPlayMode.TURN_BASED && isActiveTurn && !p.sunk) {
                val haloR = ws(GolfCourses.BALL_RADIUS + 15f + sin(snap.elapsedSec * 5f) * 4.5f)
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0x66FDE047), Color.Transparent),
                        center = ballCenter,
                        radius = haloR * 1.45f
                    ),
                    radius = haloR * 1.45f,
                    center = ballCenter
                )
                drawCircle(
                    color = Color(0xFFFDE047),
                    radius = haloR,
                    center = ballCenter,
                    style = Stroke(width = ws(3.5f))
                )
            }

            // 实时瞄准激光线（带真实撞墙 1 次反弹折射预测！）+ 分段力度弧
            if (isActiveTurn && !p.sunk && !p.isMoving && p.connected) {
                val aimWorldLen = if (p.isCharging) 130f + p.chargePower * 290f else 175f
                val aimColor = when {
                    !p.isCharging -> p.avatar.color.copy(alpha = 0.9f)
                    p.chargePower < 0.45f -> Color(0xFF4ADE80)
                    p.chargePower < 0.80f -> Color(0xFFFACC15)
                    else -> Color(0xFFFB7185)
                }
                val segments = raycastAimWithBounce(
                    startX = p.x,
                    startY = p.y,
                    angleRad = p.aimAngle,
                    maxLen = aimWorldLen,
                    course = course
                )
                segments.forEachIndexed { segIdx, seg ->
                    val segAlpha = if (segIdx == 0) 1f else 0.72f
                    drawLine(
                        color = aimColor.copy(alpha = segAlpha),
                        start = Offset(wx(seg.first.x), wy(seg.first.y)),
                        end = Offset(wx(seg.second.x), wy(seg.second.y)),
                        strokeWidth = ws(if (p.isCharging) 6.5f else 4.2f),
                        cap = StrokeCap.Round,
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(ws(12f), ws(9f)), -snap.elapsedSec * ws(52f))
                    )
                    if (segIdx == 0 && segments.size > 1) {
                        // 撞墙反弹光点
                        drawCircle(color = Color.White, radius = ws(5.5f), center = Offset(wx(seg.second.x), wy(seg.second.y)))
                    }
                }
                segments.lastOrNull()?.let { lastSeg ->
                    drawCircle(color = aimColor, radius = ws(6.5f), center = Offset(wx(lastSeg.second.x), wy(lastSeg.second.y)))
                    drawCircle(color = Color.White, radius = ws(3f), center = Offset(wx(lastSeg.second.x), wy(lastSeg.second.y)))
                }

                if (p.isCharging) {
                    val arcR = ws(GolfCourses.BALL_RADIUS + 15f)
                    drawArc(
                        color = Color(0x55000000),
                        startAngle = -90f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(ballCenter.x - arcR, ballCenter.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = ws(6.5f))
                    )
                    drawArc(
                        color = aimColor,
                        startAngle = -90f,
                        sweepAngle = 360f * p.chargePower,
                        useCenter = false,
                        topLeft = Offset(ballCenter.x - arcR, ballCenter.y - arcR),
                        size = Size(arcR * 2f, arcR * 2f),
                        style = Stroke(width = ws(6.5f), cap = StrokeCap.Round)
                    )
                }
            }

            // 3D 球体地面投影 + 手工 4K 矢量萌宠球体（带 6 种实时动态微表情与呼吸感！）
            drawOval(
                color = Color(0x66000000),
                topLeft = Offset(ballCenter.x - ballR * 0.92f + ws(4f), ballCenter.y - ballR * 0.55f + ws(9f)),
                size = Size(ballR * 1.88f, ballR * 1.32f)
            )
            val spd = hypot(p.vx, p.vy)
            val blinkWindow = ((snap.elapsedSec + p.avatarId * 1.37f) % 4.2f)
            val expr = when {
                p.sunk -> PetExpression.HAPPY
                p.dizzyTimer > 0f -> PetExpression.DIZZY
                p.isCharging -> PetExpression.CHARGING
                spd > 360f -> PetExpression.EXCITED
                blinkWindow < 0.16f -> PetExpression.BLINK
                else -> PetExpression.IDLE
            }
            val breathe = if (!p.isMoving && !p.sunk) (1f + sin(snap.elapsedSec * 3.8f + p.avatarId) * 0.032f) else 1f
            drawDesignerAvatarBall(
                avatarId = p.avatarId,
                bitmapCache = avatarCache,
                bitmapPaint = avatarBitmapPaint,
                dstRect = avatarDstRect,
                center = ballCenter,
                radius = ballR * breathe,
                expression = expr,
                elapsedSec = snap.elapsedSec
            )

            // 磨砂圆角名字胶囊 + 表情气泡
            drawIntoCanvas { canvas ->
                val nc = canvas.nativeCanvas
                if (!p.sunk) {
                    namePaint.textSize = ws(13.5f)
                    val tw = namePaint.measureText(p.name)
                    val pillW = tw + ws(16f)
                    val pillH = ws(21f)
                    val pillTop = ballCenter.y - ballR - ws(34f)
                    pillBgPaint.color = if (isActiveTurn && snap.playMode == GolfPlayMode.TURN_BASED) {
                        Color(0xDD78350F).toArgb()
                    } else {
                        Color(0xB80F172A).toArgb()
                    }
                    nc.drawRoundRect(
                        ballCenter.x - pillW * 0.5f,
                        pillTop,
                        ballCenter.x + pillW * 0.5f,
                        pillTop + pillH,
                        ws(10f),
                        ws(10f),
                        pillBgPaint
                    )
                    namePaint.color = Color.White.toArgb()
                    nc.drawText(p.name, ballCenter.x, pillTop + ws(15.5f), namePaint)

                    if (!p.emote.isNullOrBlank()) {
                        emojiPaint.textSize = ws(30f)
                        nc.drawText(p.emote, ballCenter.x, pillTop - ws(8f), emojiPaint)
                    }
                }
            }
        }

        // 14. 外围微风摇曳的 3 层立体绿树丛（增强 2.5D 立体景深）
        for ((tx, ty, tr) in sceneryTrees) {
            val sway = sin(snap.elapsedSec * 1.6f + tx * 0.02f) * 3.5f
            val tc = Offset(wx(tx + sway), wy(ty))
            drawCircle(color = Color(0x48000000), radius = ws(tr), center = Offset(tc.x + ws(6f), tc.y + ws(10f)))
            drawCircle(color = Color(0xFF14532D), radius = ws(tr), center = tc)
            drawCircle(color = Color(0xFF15803D), radius = ws(tr * 0.78f), center = Offset(tc.x - ws(4f), tc.y - ws(5f)))
            drawCircle(color = Color(0xFF4ADE80), radius = ws(tr * 0.44f), center = Offset(tc.x - ws(8f), tc.y - ws(9f)))
        }

        // 15. 氛围飘浮光斑微粒
        for ((mx, my, spd) in ambientMotes) {
            val driftX = sin(snap.elapsedSec * spd + my * 0.01f) * 18f
            val driftY = cos(snap.elapsedSec * spd * 0.8f + mx * 0.01f) * 12f
            val alpha = 0.14f + 0.14f * ((sin(snap.elapsedSec * 2f + mx) + 1f) * 0.5f)
            drawCircle(
                color = Color(0xFFFFFBEB).copy(alpha = alpha),
                radius = ws(3.5f),
                center = Offset(wx(mx + driftX), wy(my + driftY))
            )
        }

        // 16. 礼花/撞击粒子与描边飘字提示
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
                namePaint.textSize = ws(23f)
                namePaint.color = Color(0xCC000000).copy(alpha = alpha).toArgb()
                nc.drawText(c.text, wx(c.x) + ws(2f), wy(c.y) + ws(2f), namePaint)
                namePaint.color = c.color.copy(alpha = alpha).toArgb()
                nc.drawText(c.text, wx(c.x), wy(c.y), namePaint)
            }
        }
    }
}

/**
 * 实时计算瞄准射线遇到木护栏/内墙时的 1 次物理反弹轨迹预览（类似 Switch 专业高尔夫）。
 */
private fun raycastAimWithBounce(
    startX: Float,
    startY: Float,
    angleRad: Float,
    maxLen: Float,
    course: GolfCourse
): List<Pair<Vec2, Vec2>> {
    val r = GolfCourses.BALL_RADIUS
    val step = 6f
    var cx = startX
    var cy = startY
    var dx = cos(angleRad)
    var dy = sin(angleRad)
    var segStart = Vec2(cx, cy)
    val result = mutableListOf<Pair<Vec2, Vec2>>()
    var bounced = false
    var traveled = 0f

    while (traveled < maxLen) {
        val nx = cx + dx * step
        val ny = cy + dy * step
        var hitX = false
        var hitY = false

        if (nx - r < course.bounds.left || nx + r > course.bounds.right) hitX = true
        if (ny - r < course.bounds.top || ny + r > course.bounds.bottom) hitY = true

        if (!hitX && !hitY) {
            for (w in course.walls) {
                val inExpanded = nx in (w.left - r)..(w.right + r) && ny in (w.top - r)..(w.bottom + r)
                if (inExpanded) {
                    val prevInX = cx in (w.left - r)..(w.right + r)
                    if (prevInX) hitY = true else hitX = true
                    break
                }
            }
        }

        if (hitX || hitY) {
            result.add(segStart to Vec2(cx, cy))
            if (bounced) return result
            bounced = true
            if (hitX) dx = -dx
            if (hitY) dy = -dy
            segStart = Vec2(cx, cy)
            traveled += step
            continue
        }

        cx = nx
        cy = ny
        traveled += step
    }
    if (hypot(cx - segStart.x, cy - segStart.y) > 4f) {
        result.add(segStart to Vec2(cx, cy))
    }
    return result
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Brush.horizontalGradient(listOf(Color(0xE6B45309), Color(0xE69F1239))))
                    .border(2.dp, Color(0xFFFDE047), RoundedCornerShape(24.dp))
                    .padding(horizontal = 14.dp, vertical = 5.dp)
            ) {
                PetMascotPortrait(avatarId = turnPlayer.avatarId, size = 28.dp)
                Text(
                    text = "轮到 ${turnPlayer.name} 挥杆 · ${snap.turnSecondsLeft.toInt()}s",
                    color = Color(0xFFFFFBEB),
                    fontSize = 15.sp,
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
                    PetMascotPortrait(avatarId = p.avatarId, size = 22.dp)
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
                        PetMascotPortrait(avatarId = p.avatarId, size = 34.dp, roundedCard = true)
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
                        PetMascotPortrait(
                            avatarId = p.avatarId,
                            size = if (rankIdx == 0) 104.dp else 78.dp,
                            expression = if (rankIdx == 0) PetExpression.HAPPY else PetExpression.IDLE,
                            roundedCard = true,
                            showCrown = rankIdx == 0
                        )
                        Text(text = p.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(text = "${p.avatar.title} · 总计 ${p.totalStrokes} 杆", color = Color(0xFFFDE68A), fontSize = 13.sp)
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
