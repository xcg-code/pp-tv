package com.xcgcode.pptv.kart

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.layout.aspectRatio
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.util.Locale
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun KartTvScreen(
    onExitToHub: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context) {
        val appCtx = context.applicationContext
        KartGameController(
            scope = scope,
            avatarByteProvider = { id ->
                val av = KartAvatars.byId(id)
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
    val racingFocus = remember { FocusRequester() }
    val isRacing = snap.phase == KartPhase.COUNTDOWN || snap.phase == KartPhase.RACING

    // 离线缓存已烘焙好的 1600x900 高清赛道底图（切赛道秒切、零掉帧）
    val bakedTrackCache = remember { mutableMapOf<Int, Bitmap>() }
    val currentTrackBitmap = remember(snap.trackIndex) {
        bakedTrackCache.getOrPut(snap.trackIndex) {
            KartTrackBaker.bakeTrackBitmap(KartTracks.all[snap.trackIndex])
        }
    }

    BackHandler(enabled = true) {
        if (isRacing || snap.phase == KartPhase.PODIUM) {
            controller.returnToLobby()
        } else {
            onExitToHub()
        }
    }

    LaunchedEffect(isRacing) {
        if (isRacing) {
            delay(50L)
            runCatching { racingFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        controller.startHost()
        onDispose {
            controller.stopHost()
            bakedTrackCache.values.forEach { runCatching { it.recycle() } }
            bakedTrackCache.clear()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF090D18))
            .focusRequester(racingFocus)
            .focusable(enabled = isRacing)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BACK,
                    AndroidKeyEvent.KEYCODE_ESCAPE -> {
                        if (isRacing || snap.phase == KartPhase.PODIUM) {
                            controller.returnToLobby()
                        } else {
                            onExitToHub()
                        }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT,
                    AndroidKeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (isRacing) {
                            controller.nextTrackAndStart()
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
            KartPhase.LOBBY -> KartLobbyView(
                snap = snap,
                trackPreview = currentTrackBitmap,
                serverAddr = serverAddr,
                onSelectTrack = { controller.selectTrack(it) },
                onToggleBots = { controller.toggleFillBots() },
                onStartRace = { controller.startRace() },
                onExit = onExitToHub
            )

            KartPhase.COUNTDOWN, KartPhase.RACING -> {
                KartRaceCanvas(snap = snap, trackBitmap = currentTrackBitmap)
                KartRaceHud(
                    snap = snap,
                    onNextTrack = { controller.nextTrackAndStart() },
                    onBackLobby = { controller.returnToLobby() }
                )
                if (snap.phase == KartPhase.COUNTDOWN) {
                    KartCountdownOverlay(value = snap.countdownValue)
                }
            }

            KartPhase.PODIUM -> KartPodiumView(
                snap = snap,
                onRaceAgain = { controller.startRace() },
                onNextTrack = { controller.nextTrackAndStart() },
                onBackLobby = { controller.returnToLobby() },
                onExit = onExitToHub
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KartLobbyView(
    snap: KartSnapshot,
    trackPreview: Bitmap,
    serverAddr: Pair<String, Int>?,
    onSelectTrack: (Int) -> Unit,
    onToggleBots: () -> Unit,
    onStartRace: () -> Unit,
    onExit: () -> Unit
) {
    val startFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { startFocus.requestFocus() }
    }

    val joinUrl = serverAddr?.let { "http://${it.first}:${it.second}/" }
    val qrBitmap = remember(joinUrl) { joinUrl?.let { generateKartQr(it, 360) } }
    val humanPlayers = snap.racers.filter { !it.isBot }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(Color(0xFF0E162B), Color(0xFF1F1133), Color(0xFF09141C)))
            )
            .padding(horizontal = 40.dp, vertical = 26.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            // 左侧：标题 + 4K 写实赛道实时缩略图预览 + 4 条赛道切换 + 车手入座区 + 开赛按钮
            Column(
                modifier = Modifier
                    .weight(1.42f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(text = "🏎️", fontSize = 36.sp)
                        Column {
                            Text(
                                text = "皮皮萌宠卡丁赛车",
                                color = Color(0xFFFFE5C7),
                                fontSize = 30.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "微信扫码即刻开飙 · 全自动油门 · 漂移紫火 & 导弹香蕉大乱斗",
                                color = Color(0xFFCBD5E1),
                                fontSize = 13.sp
                            )
                        }
                    }

                    // 4K 烘焙赛道真实预览卡片 + 4 赛道切换胶囊
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xAA101829))
                            .border(1.2.dp, Color(0x5538BDF8), RoundedCornerShape(18.dp))
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = trackPreview.asImageBitmap(),
                            contentDescription = snap.track.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(220.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.5.dp, Color(0x88FDE68A), RoundedCornerShape(12.dp))
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = snap.track.name,
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    text = snap.track.badge,
                                    color = Color(0xFFFDE047),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Text(
                                text = snap.track.subtitle,
                                color = Color(0xFFCBD5E1),
                                fontSize = 12.sp
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KartTracks.all.forEach { t ->
                                    val selected = t.index == snap.trackIndex
                                    KartSmallChip(
                                        text = when (t.index) {
                                            0 -> "🌅 海岸"
                                            1 -> "🌸 樱花"
                                            2 -> "🌃 霓虹"
                                            else -> "❄️ 冰川"
                                        },
                                        selected = selected,
                                        onClick = { onSelectTrack(t.index) }
                                    )
                                }
                            }
                        }
                    }

                    // 已扫码上车玩家区
                    Text(
                        text = "已扫码上车车手 (${humanPlayers.count { it.connected }} 人在线 · ${if (snap.fillBots) "开赛自动补齐 AI 陪跑" else "纯真人对决"})",
                        color = Color(0xFFF6B987),
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold
                    )

                    if (humanPlayers.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(0x66161329))
                                .border(1.dp, Color(0x33FFFFFF), RoundedCornerShape(14.dp))
                                .padding(vertical = 18.dp, horizontal = 16.dp)
                        ) {
                            Text(
                                text = "打开微信「扫一扫」扫右侧二维码即可选角上车！免装任何 App，安卓苹果都能一起飙（也可直接点下方开始先看 AI 演示）",
                                color = Color(0xFF94A3B8),
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            )
                        }
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            humanPlayers.forEach { p ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(16.dp))
                                        .background(Color(0xCC181B2C))
                                        .border(2.dp, p.avatar.bodyColor.copy(alpha = if (p.connected) 0.92f else 0.3f), RoundedCornerShape(16.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    KartAvatarPortrait(avatarId = p.avatarId, size = 48.dp, roundedCard = true)
                                    Column {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(text = p.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                            Text(text = p.avatar.title, color = p.avatar.accentColor, fontSize = 11.sp)
                                        }
                                        Text(
                                            text = if (p.connected) "✨ ${p.avatar.perkName}" else "已离线",
                                            color = if (p.connected) Color(0xFF86EFAC) else Color(0xFF94A3B8),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 底部遥控器操作栏
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    KartActionBtn(
                        text = if (humanPlayers.isEmpty()) "🏁 启动 AI 演示赛" else "🏁 开始 3 圈竞速 (${humanPlayers.size}人)",
                        primary = true,
                        modifier = Modifier.focusRequester(startFocus),
                        onClick = onStartRace
                    )
                    KartActionBtn(
                        text = if (snap.fillBots) "🤖 AI陪跑：开" else "🤖 AI陪跑：关",
                        primary = false,
                        onClick = onToggleBots
                    )
                    KartActionBtn(
                        text = "返回家庭娱乐",
                        primary = false,
                        onClick = onExit
                    )
                }
            }

            // 右侧：超大微信扫码入场卡片
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(0.58f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color(0xAA111827))
                    .border(1.5.dp, Color(0x88F6B987), RoundedCornerShape(22.dp))
                    .padding(20.dp)
            ) {
                Text(
                    text = "微信扫一扫 · 立刻飙车",
                    color = Color(0xFFFDE047),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "免装 App · 支持 2~8 人同屏",
                    color = Color(0xFFCBD5E1),
                    fontSize = 12.sp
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
                            contentDescription = "微信扫码进入卡丁赛车",
                            modifier = Modifier.size(215.dp)
                        )
                    }
                } else {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(215.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xFF1E293B))
                    ) {
                        Text(text = "正在启动局域网联机...", color = Color(0xFF94A3B8), fontSize = 13.sp)
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = serverAddr?.let { "${it.first}:${it.second}" } ?: "未获取到局域网 IP",
                    color = Color(0xFF38BDF8),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "请确保手机和电视连接同一 Wi-Fi",
                    color = Color(0xFF94A3B8),
                    fontSize = 11.sp
                )
            }
        }
    }
}

@Composable
private fun KartRaceCanvas(
    snap: KartSnapshot,
    trackBitmap: Bitmap
) {
    val context = LocalContext.current
    val avatarCache = remember(context) { KartAvatarBitmapCache(context.applicationContext) }
    val bmpPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val trackDstRect = remember { RectF() }
    val avatarDstRect = remember { RectF() }
    val textPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
    }
    val pillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    val ambientParticles = remember(snap.trackIndex) {
        List(26) { i ->
            Triple((i * 89 + 40) % 1560 + 20f, (i * 61 + 30) % 860 + 20f, 0.7f + (i % 4) * 0.4f)
        }
    }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val scale = min(size.width / KartTracks.WORLD_W, size.height / KartTracks.WORLD_H)
        val baseOx = (size.width - KartTracks.WORLD_W * scale) * 0.5f
        val baseOy = (size.height - KartTracks.WORLD_H * scale) * 0.5f
        val shakeX = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val shakeY = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val ox = baseOx + shakeX
        val oy = baseOy + shakeY

        fun wx(x: Float) = ox + x * scale
        fun wy(y: Float) = oy + y * scale
        fun ws(v: Float) = v * scale

        // 1. 一笔绘制预烘焙的 4K 高清风景与写实沥青赛道底图（零 CPU 负担，满帧 60fps！）
        drawIntoCanvas { canvas ->
            if (!trackBitmap.isRecycled) {
                trackDstRect.set(ox, oy, ox + KartTracks.WORLD_W * scale, oy + KartTracks.WORLD_H * scale)
                canvas.nativeCanvas.drawBitmap(trackBitmap, null, trackDstRect, bmpPaint)
            }
        }

        // 2. 赛道实时动态流光加速带（彩虹能量箭头）
        for (pad in snap.track.boostPads) {
            drawAnimatedBoostPad(
                center = Offset(wx(pad.x), wy(pad.y)),
                angleRad = pad.angleRad,
                scale = scale,
                elapsed = snap.elapsedSec
            )
        }

        // 3. 实时漂移轮胎焦痕
        for (skid in snap.skidMarks) {
            drawLine(
                color = skid.color.copy(alpha = skid.alpha),
                start = Offset(wx(skid.x1), wy(skid.y1)),
                end = Offset(wx(skid.x2), wy(skid.y2)),
                strokeWidth = ws(6f),
                cap = StrokeCap.Round
            )
        }

        // 4. 赛道炫彩旋转问号道具箱
        for (box in snap.itemBoxes) {
            if (box.respawnTimer > 0f) continue
            val bc = Offset(wx(box.x), wy(box.y))
            val pulse = 1f + sin(snap.elapsedSec * 5f + box.id) * 0.08f
            val r = ws(16f * pulse)
            drawCircle(
                brush = Brush.radialGradient(listOf(Color(0x77FDE047), Color.Transparent), center = bc, radius = r * 1.9f),
                radius = r * 1.9f,
                center = bc
            )
            rotate(degrees = (snap.elapsedSec * 75f + box.id * 45f) % 360f, pivot = bc) {
                drawRoundRect(
                    brush = Brush.linearGradient(listOf(Color(0xFFFDE047), Color(0xFFEC4899), Color(0xFF38BDF8))),
                    topLeft = Offset(bc.x - r, bc.y - r),
                    size = Size(r * 2f, r * 2f),
                    cornerRadius = CornerRadius(ws(5f), ws(5f))
                )
                drawRoundRect(
                    color = Color.White,
                    topLeft = Offset(bc.x - r, bc.y - r),
                    size = Size(r * 2f, r * 2f),
                    cornerRadius = CornerRadius(ws(5f), ws(5f)),
                    style = Stroke(width = ws(2.2f))
                )
            }
            drawIntoCanvas { canvas ->
                textPaint.textSize = ws(18f)
                textPaint.color = Color.White.toArgb()
                canvas.nativeCanvas.drawText("?", bc.x, bc.y + ws(6.5f), textPaint)
            }
        }

        // 5. 赛道上的香蕉皮陷阱
        for (b in snap.bananas) {
            val bc = Offset(wx(b.x), wy(b.y))
            drawCircle(color = Color(0x55000000), radius = ws(12f), center = Offset(bc.x + ws(2f), bc.y + ws(4f)))
            drawIntoCanvas { canvas ->
                textPaint.textSize = ws(24f)
                canvas.nativeCanvas.drawText("🍌", bc.x, bc.y + ws(8f), textPaint)
            }
        }

        // 6. 追踪导弹与红框瞄准锁
        for (m in snap.missiles) {
            val mc = Offset(wx(m.x), wy(m.y))
            val angDeg = (atan2(m.vy, m.vx) * 180.0 / PI).toFloat()
            rotate(degrees = angDeg, pivot = mc) {
                drawCircle(color = Color(0x99FB7185), radius = ws(15f), center = mc)
                drawRoundRect(Color(0xFFEF4444), Offset(mc.x - ws(13f), mc.y - ws(6f)), Size(ws(26f), ws(12f)), CornerRadius(ws(6f), ws(6f)))
                drawCircle(Color(0xFFFDE047), ws(4.5f), Offset(mc.x + ws(8f), mc.y))
            }
            snap.racers.firstOrNull { it.id == m.targetId }?.let { tgt ->
                val tc = Offset(wx(tgt.x), wy(tgt.y))
                drawCircle(
                    color = Color(0xCCEF4444),
                    radius = ws(30f + sin(snap.elapsedSec * 16f) * 3f),
                    center = tc,
                    style = Stroke(width = ws(2.8f))
                )
            }
        }

        // 7. 全部 2.5D 高精度萌宠卡丁赛车 + 浮空磨砂名牌 + 表情气泡
        for (racer in snap.racers) {
            val kc = Offset(wx(racer.x), wy(racer.y))
            drawDetailedKart(
                racer = racer,
                center = kc,
                scale = scale,
                elapsedSec = snap.elapsedSec,
                bitmapCache = avatarCache,
                bitmapPaint = bmpPaint,
                dstRect = avatarDstRect
            )

            drawIntoCanvas { canvas ->
                val nc = canvas.nativeCanvas
                val tagText = "${racer.rank}. ${racer.name}" + (racer.item?.let { " ${it.emoji}" } ?: "")
                textPaint.textSize = ws(13f)
                val tw = textPaint.measureText(tagText)
                val pillW = tw + ws(14f)
                val pillH = ws(20f)
                val pillTop = kc.y - ws(42f)
                pillPaint.color = if (racer.rank == 1) Color(0xDDB45309).toArgb() else Color(0xBB0F172A).toArgb()
                nc.drawRoundRect(kc.x - pillW * 0.5f, pillTop, kc.x + pillW * 0.5f, pillTop + pillH, ws(9f), ws(9f), pillPaint)
                textPaint.color = Color.White.toArgb()
                nc.drawText(tagText, kc.x, pillTop + ws(14.5f), textPaint)

                if (!racer.emote.isNullOrBlank()) {
                    textPaint.textSize = ws(28f)
                    nc.drawText(racer.emote, kc.x, pillTop - ws(8f), textPaint)
                }
            }
        }

        // 8. 赛道动态主题氛围微粒（飘落樱花 / 极光飞雪 / 海面波光 / 霓虹粒子）
        val envColor = when (snap.track.theme) {
            KartTheme.SAKURA_VALLEY -> Color(0xCCF9A8D4)
            KartTheme.AURORA_GLACIER -> Color(0xCCFFFFFF)
            KartTheme.NEON_TOKYO -> Color(0x8822D3EE)
            KartTheme.AZURE_COAST -> Color(0x66FEF08A)
        }
        for ((ax, ay, spd) in ambientParticles) {
            val px = (ax + snap.elapsedSec * 28f * spd) % KartTracks.WORLD_W
            val py = (ay + snap.elapsedSec * 19f * spd) % KartTracks.WORLD_H
            drawCircle(color = envColor, radius = ws(3.4f), center = Offset(wx(px), wy(py)))
        }

        // 9. 爆炸/氮气粒子与解说飘字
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
                textPaint.textSize = ws(22f)
                textPaint.color = Color(0xCC000000).copy(alpha = alpha).toArgb()
                nc.drawText(c.text, wx(c.x) + ws(2f), wy(c.y) + ws(2f), textPaint)
                textPaint.color = c.color.copy(alpha = alpha).toArgb()
                nc.drawText(c.text, wx(c.x), wy(c.y), textPaint)
            }
        }

        // 10. 闪电全场瞬闪特效
        if (snap.lightningFlash > 0.01f) {
            drawRect(color = Color.White.copy(alpha = snap.lightningFlash * 0.45f), size = size)
        }
    }
}

private fun DrawScope.drawAnimatedBoostPad(
    center: Offset,
    angleRad: Float,
    scale: Float,
    elapsed: Float
) {
    val deg = (angleRad * 180.0 / PI).toFloat()
    rotate(degrees = deg, pivot = center) {
        val w = 64f * scale
        val h = 34f * scale
        drawRoundRect(
            brush = Brush.horizontalGradient(listOf(Color(0xCC06B6D4), Color(0xCC8B5CF6), Color(0xCCEC4899))),
            topLeft = Offset(center.x - w * 0.5f, center.y - h * 0.5f),
            size = Size(w, h),
            cornerRadius = CornerRadius(8f * scale, 8f * scale)
        )
        drawRoundRect(
            color = Color(0xDDFFFFFF),
            topLeft = Offset(center.x - w * 0.5f, center.y - h * 0.5f),
            size = Size(w, h),
            cornerRadius = CornerRadius(8f * scale, 8f * scale),
            style = Stroke(width = 2f * scale)
        )
        val phase = (elapsed * 3.5f) % 1f
        for (k in -1..1) {
            val xOff = (k + phase - 0.5f) * 18f * scale
            val tipX = center.x + xOff + 6f * scale
            val backX = center.x + xOff - 5f * scale
            drawLine(Color.White, Offset(backX, center.y - 9f * scale), Offset(tipX, center.y), strokeWidth = 3.2f * scale, cap = StrokeCap.Round)
            drawLine(Color.White, Offset(backX, center.y + 9f * scale), Offset(tipX, center.y), strokeWidth = 3.2f * scale, cap = StrokeCap.Round)
        }
    }
}

@Composable
private fun KartRaceHud(
    snap: KartSnapshot,
    onNextTrack: () -> Unit,
    onBackLobby: () -> Unit
) {
    val ranked = snap.racers.sortedBy { it.rank }
    val leaderLap = ranked.firstOrNull()?.lap ?: 1

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        // 左上：赛道名、圈数与计时
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xC80D1424))
                .border(1.dp, Color(0x6638BDF8), RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp)
        ) {
            Text(text = snap.track.name, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
            Text(text = "第 $leaderLap/${snap.track.laps} 圈", color = Color(0xFFFDE047), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(text = formatRaceClock(snap.raceTimeSec), color = Color(0xFF7DD3FC), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }

        // 右上：实时车手排名条 + 快捷操作
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ranked.take(5).forEach { r ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (r.rank == 1) Color(0xDD92400E) else Color(0xC4111827))
                        .border(1.5.dp, if (r.rank == 1) Color(0xFFFDE047) else r.avatar.bodyColor, RoundedCornerShape(12.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp)
                ) {
                    Text(text = "#${r.rank}", color = Color(0xFFFDE047), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    KartAvatarPortrait(avatarId = r.avatarId, size = 22.dp)
                    Text(
                        text = r.name,
                        color = Color.White,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (r.item != null) {
                        Text(text = r.item.emoji, fontSize = 13.sp)
                    }
                }
            }
            Text(
                text = "右键换赛道",
                color = Color(0xAA94A3B8),
                fontSize = 11.sp,
                modifier = Modifier
                    .clickable { onNextTrack() }
                    .padding(start = 4.dp)
            )
            Text(
                text = "大厅",
                color = Color(0xFFF6B987),
                fontSize = 12.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0x991E293B))
                    .clickable { onBackLobby() }
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
private fun KartCountdownOverlay(value: Int) {
    val label = if (value <= 0) "GO!!" else value.toString()
    val color = when (value) {
        3 -> Color(0xFFEF4444)
        2 -> Color(0xFFF59E0B)
        1 -> Color(0xFFFDE047)
        else -> Color(0xFF4ADE80)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xCC0B1020))
                .border(3.dp, color, RoundedCornerShape(28.dp))
                .padding(horizontal = 52.dp, vertical = 22.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for (i in 3 downTo 1) {
                    val lit = value <= i && value > 0
                    val goLit = value == 0
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(if (goLit) Color(0xFF4ADE80) else if (lit) Color(0xFFEF4444) else Color(0xFF334155))
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = label,
                color = color,
                fontSize = 84.sp,
                fontWeight = FontWeight.Black
            )
        }
    }
}

@Composable
private fun KartPodiumView(
    snap: KartSnapshot,
    onRaceAgain: () -> Unit,
    onNextTrack: () -> Unit,
    onBackLobby: () -> Unit,
    onExit: () -> Unit
) {
    val nextFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { nextFocus.requestFocus() }
    }

    val ranked = snap.racers.sortedBy { it.rank }
    val driftKing = snap.racers.maxByOrNull { it.driftTurbosCount }?.takeIf { it.driftTurbosCount > 0 }
    val hitKing = snap.racers.maxByOrNull { it.hitsLanded }?.takeIf { it.hitsLanded > 0 }
    val bananaVictim = snap.racers.maxByOrNull { it.bananasHit }?.takeIf { it.bananasHit > 0 }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF1F1138), Color(0xFF0A1020))))
            .padding(32.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "🏆 ${snap.track.name} · 荣耀领奖台 🏆",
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
                    val r = top3[rankIdx]
                    val barH = when (rankIdx) {
                        0 -> 144.dp
                        1 -> 108.dp
                        else -> 86.dp
                    }
                    val medal = when (rankIdx) {
                        0 -> "👑 冠军"
                        1 -> "🥈 亚军"
                        else -> "🥉 季军"
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        KartAvatarPortrait(
                            avatarId = r.avatarId,
                            size = if (rankIdx == 0) 104.dp else 78.dp,
                            roundedCard = true,
                            showCrown = rankIdx == 0
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = r.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(text = formatRaceClock(r.finishTimeSec), color = Color(0xFFFDE68A), fontSize = 13.sp)
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier
                                .width(152.dp)
                                .height(barH)
                                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                .background(r.avatar.bodyColor.copy(alpha = 0.88f))
                                .padding(top = 12.dp)
                        ) {
                            Text(text = medal, color = Color(0xFF0F172A), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (driftKing != null) {
                    KartAwardBadge("🔥 漂移车神：${driftKing.name} (${driftKing.driftTurbosCount}次)")
                }
                if (hitKing != null) {
                    KartAwardBadge("🎯 道具狂魔：${hitKing.name} (命中${hitKing.hitsLanded}次)")
                }
                if (bananaVictim != null) {
                    KartAwardBadge("🍌 香蕉磁铁：${bananaVictim.name} (${bananaVictim.bananasHit}次)")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                KartActionBtn(
                    text = "🚀 飙下一条赛道",
                    primary = true,
                    modifier = Modifier.focusRequester(nextFocus),
                    onClick = onNextTrack
                )
                KartActionBtn(text = "再来一局", primary = false, onClick = onRaceAgain)
                KartActionBtn(text = "返回扫码大厅", primary = false, onClick = onBackLobby)
                KartActionBtn(text = "回家庭娱乐", primary = false, onClick = onExit)
            }
        }
    }
}

@Composable
private fun KartAwardBadge(text: String) {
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
private fun KartSmallChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    focused -> Color(0xFFF59E0B)
                    selected -> Color(0xFF0284C7)
                    else -> Color(0xFF1E293B)
                }
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else if (selected) Color(0xFF7DD3FC) else Color(0x33FFFFFF),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 11.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            color = if (focused) Color(0xFF0F172A) else Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

@Composable
private fun KartActionBtn(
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
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = if (focused) Color.White else Color(0x44FFFFFF),
                shape = RoundedCornerShape(14.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
    }
}

private fun formatRaceClock(sec: Float): String {
    val totalTenths = (sec * 10f).toInt().coerceAtLeast(0)
    val mins = totalTenths / 600
    val secs = (totalTenths % 600) / 10
    val tenths = totalTenths % 10
    return String.format(Locale.US, "%02d:%02d.%d", mins, secs, tenths)
}

private fun generateKartQr(content: String, sizePx: Int): Bitmap? = runCatching {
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
