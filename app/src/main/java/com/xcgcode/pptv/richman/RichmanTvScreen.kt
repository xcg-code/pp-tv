package com.xcgcode.pptv.richman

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
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@Composable
fun RichmanTvScreen(
    onExitToHub: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(context) {
        val appCtx = context.applicationContext
        RichmanGameController(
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
    val isPlaying = snap.phase == RichmanPhase.PLAYING

    val boardCache = remember { mutableMapOf<Int, Bitmap>() }
    val currentBoardBitmap = remember(snap.mapIndex) {
        boardCache.getOrPut(snap.mapIndex) {
            RichmanBoardBaker.bakeBoardBitmap(RichmanMaps.all[snap.mapIndex])
        }
    }

    BackHandler(enabled = true) {
        if (isPlaying || snap.phase == RichmanPhase.PODIUM) {
            controller.returnToLobby()
        } else {
            onExitToHub()
        }
    }

    LaunchedEffect(isPlaying) {
        if (isPlaying) {
            delay(50L)
            runCatching { playFocus.requestFocus() }
        }
    }

    DisposableEffect(Unit) {
        controller.startHost()
        onDispose {
            controller.stopHost()
            boardCache.values.forEach { runCatching { it.recycle() } }
            boardCache.clear()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0E0A19))
            .focusRequester(playFocus)
            .focusable(enabled = isPlaying)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    AndroidKeyEvent.KEYCODE_BACK,
                    AndroidKeyEvent.KEYCODE_ESCAPE -> {
                        if (isPlaying || snap.phase == RichmanPhase.PODIUM) {
                            controller.returnToLobby()
                        } else {
                            onExitToHub()
                        }
                        true
                    }
                    else -> false
                }
            }
    ) {
        when (snap.phase) {
            RichmanPhase.LOBBY -> RichmanLobbyView(
                snap = snap,
                boardPreview = currentBoardBitmap,
                serverAddr = serverAddr,
                onSelectMap = { controller.selectMap(it) },
                onSelectRounds = { controller.selectRounds(it) },
                onStartMatch = { controller.startMatch() },
                onExit = onExitToHub
            )

            RichmanPhase.PLAYING -> {
                RichmanBoardCanvas(snap = snap, boardBitmap = currentBoardBitmap)
                RichmanCenterStageHud(
                    snap = snap,
                    onBackLobby = { controller.returnToLobby() }
                )
            }

            RichmanPhase.PODIUM -> RichmanPodiumView(
                snap = snap,
                onPlayAgain = { controller.startMatch() },
                onSwitchMapAndPlay = {
                    controller.selectMap((snap.mapIndex + 1) % RichmanMaps.all.size)
                    controller.startMatch()
                },
                onBackLobby = { controller.returnToLobby() },
                onExit = onExitToHub
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RichmanLobbyView(
    snap: RichmanSnapshot,
    boardPreview: Bitmap,
    serverAddr: Pair<String, Int>?,
    onSelectMap: (Int) -> Unit,
    onSelectRounds: (Int) -> Unit,
    onStartMatch: () -> Unit,
    onExit: () -> Unit
) {
    val startFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { startFocus.requestFocus() }
    }

    val joinUrl = serverAddr?.let { "http://${it.first}:${it.second}/" }
    val qrBitmap = remember(joinUrl) { joinUrl?.let { generateRichmanQr(it, 360) } }
    val humanPlayers = snap.players.filter { !it.isBot }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(listOf(Color(0xFF170D28), Color(0xFF261233), Color(0xFF0C1524)))
            )
            .padding(horizontal = 40.dp, vertical = 26.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(28.dp)
        ) {
            Column(
                modifier = Modifier
                    .weight(1.42f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(text = "🏛️", fontSize = 36.sp)
                        Column {
                            Text(
                                text = "4K 客厅超级大富翁",
                                color = Color(0xFFFFE5C7),
                                fontSize = 30.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                            Text(
                                text = "电视当超大立体棋盘 · 手机微信扫码摇骰子 + 秘密道具卡互坑",
                                color = Color(0xFFCBD5E1),
                                fontSize = 13.sp
                            )
                        }
                    }

                    // 4K 棋盘预览 + 地图与回合切换
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xAA12162A))
                            .border(1.2.dp, Color(0x66F59E0B), RoundedCornerShape(18.dp))
                            .padding(12.dp)
                    ) {
                        Image(
                            bitmap = boardPreview.asImageBitmap(),
                            contentDescription = snap.map.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(224.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(12.dp))
                                .border(1.5.dp, Color(0x99FDE047), RoundedCornerShape(12.dp))
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(text = snap.map.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                                Text(text = snap.map.badge, color = Color(0xFFFDE047), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                            Text(text = snap.map.subtitle, color = Color(0xFFCBD5E1), fontSize = 12.sp)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RichmanChip("🏮 杭州江南", snap.mapIndex == 0) { onSelectMap(0) }
                                RichmanChip("🌍 环球名城", snap.mapIndex == 1) { onSelectMap(1) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                RichmanChip("12轮速战", snap.maxRounds == 12) { onSelectRounds(12) }
                                RichmanChip("15轮欢乐", snap.maxRounds == 15) { onSelectRounds(15) }
                                RichmanChip("20轮经典", snap.maxRounds == 20) { onSelectRounds(20) }
                            }
                        }
                    }

                    Text(
                        text = "已入座玩家 (${humanPlayers.count { it.connected }} 人在线 · 不足 3 人开局自动配 AI 富豪)",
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
                                text = "打开微信「扫一扫」扫右侧二维码即可选 3D 人物入座！每人开局送 ¥15,000 + 2 张秘密道具卡（均贫卡 / 路障卡 / 遥控骰子 / 拆迁炸弹）",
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
                                        .border(2.dp, p.avatar.color.copy(alpha = if (p.connected) 0.92f else 0.3f), RoundedCornerShape(16.dp))
                                        .padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    RichmanAvatarPortrait(avatarId = p.avatarId, size = 48.dp, roundedCard = true)
                                    Column {
                                        Text(text = p.name, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                        Text(
                                            text = if (p.connected) "${p.avatar.title} · 已就绪" else "已离线",
                                            color = if (p.connected) Color(0xFF86EFAC) else Color(0xFF94A3B8),
                                            fontSize = 11.sp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    RichmanActionBtn(
                        text = if (humanPlayers.isEmpty()) "🎲 启动 AI 演示局" else "🚀 立即发牌开盘 (${humanPlayers.size}人)",
                        primary = true,
                        modifier = Modifier.focusRequester(startFocus),
                        onClick = onStartMatch
                    )
                    RichmanActionBtn(
                        text = "返回家庭娱乐",
                        primary = false,
                        onClick = onExit
                    )
                }
            }

            // 右侧微信扫码卡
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
                Text(text = "微信扫一扫 · 手机入座", color = Color(0xFFFDE047), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = "免装 App · 支持 2~8 人同桌互坑", color = Color(0xFFCBD5E1), fontSize = 12.sp)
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
                            contentDescription = "微信扫码加入大富翁",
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
                Text(text = "手机和电视需连同一 Wi-Fi", color = Color(0xFF94A3B8), fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun RichmanBoardCanvas(
    snap: RichmanSnapshot,
    boardBitmap: Bitmap
) {
    val context = LocalContext.current
    val avatarCache = remember(context) { RichmanAvatarBitmapCache(context.applicationContext) }
    val bmpPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }
    val boardDst = remember { RectF() }
    val pawnDst = remember { RectF() }
    val textPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
    }
    val pillPaint = remember { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }

    Canvas(modifier = Modifier.fillMaxSize()) {
        val scale = min(size.width / RichmanMaps.WORLD_W, size.height / RichmanMaps.WORLD_H)
        val baseOx = (size.width - RichmanMaps.WORLD_W * scale) * 0.5f
        val baseOy = (size.height - RichmanMaps.WORLD_H * scale) * 0.5f
        val shakeX = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val shakeY = if (snap.screenShake > 0.1f) (Random.nextFloat() * 2f - 1f) * snap.screenShake * scale else 0f
        val ox = baseOx + shakeX
        val oy = baseOy + shakeY

        val wx: (Float) -> Float = { ox + it * scale }
        val wy: (Float) -> Float = { oy + it * scale }
        val ws: (Float) -> Float = { it * scale }

        // 1. 4K 预烘焙精绘棋盘底图
        drawIntoCanvas { canvas ->
            if (!boardBitmap.isRecycled) {
                boardDst.set(ox, oy, ox + RichmanMaps.WORLD_W * scale, oy + RichmanMaps.WORLD_H * scale)
                canvas.nativeCanvas.drawBitmap(boardBitmap, null, boardDst, bmpPaint)
            }
        }

        // 2. 已买地产的归属光框、2.5D 立体建筑（小屋/别墅/五星摩天楼）及路障标记
        snap.map.tiles.forEachIndexed { idx, tile ->
            val st = snap.tileStates.getOrNull(idx) ?: return@forEachIndexed
            val owner = st.ownerId?.let { oid -> snap.players.firstOrNull { it.id == oid } }
            if (owner != null) {
                drawPropertyOwnershipAndBuilding(
                    tile = tile,
                    state = st,
                    owner = owner,
                    isMonopoly = snap.hasMonopoly(owner.id, tile.districtId),
                    wx = wx,
                    wy = wy,
                    ws = ws,
                    elapsedSec = snap.elapsedSec
                )
            }
            if (st.hasRoadblock) {
                drawIntoCanvas { canvas ->
                    textPaint.textSize = ws(34f)
                    canvas.nativeCanvas.drawText("🚧", wx(tile.x), wy(tile.y + 8f), textPaint)
                }
            }
        }

        // 3. 棋盘上的 3D 人物棋子（同格多人自动优雅错开，绝不叠死）
        val groupedByTile = snap.players.filter { !it.bankrupt }.groupBy { it.tileIndex }
        for (p in snap.players) {
            if (p.bankrupt) continue
            val isMovingMe = snap.subPhase == TurnSubPhase.MOVING && p.id == snap.activePlayerId
            val sameTileList = groupedByTile[p.tileIndex].orEmpty()
            val slotIdx = sameTileList.indexOfFirst { it.id == p.id }.coerceAtLeast(0)
            val spreadX = if (!isMovingMe && sameTileList.size > 1) {
                (slotIdx - (sameTileList.size - 1) * 0.5f) * 26f
            } else {
                0f
            }
            val spreadY = if (!isMovingMe && sameTileList.size > 1) {
                if (slotIdx % 2 == 0) 14f else -8f
            } else {
                10f
            }
            val pc = Offset(wx(p.visualX + spreadX), wy(p.visualY + spreadY))
            drawRichmanPawn(
                player = p,
                center = pc,
                isActive = p.id == snap.activePlayerId,
                scale = scale,
                elapsedSec = snap.elapsedSec,
                bitmapCache = avatarCache,
                bitmapPaint = bmpPaint,
                dstRect = pawnDst
            )

            // 棋子浮空吐槽弹幕气泡
            if (!p.emote.isNullOrBlank()) {
                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    textPaint.textSize = ws(16f)
                    val tw = textPaint.measureText(p.emote)
                    val pw = tw + ws(18f)
                    val ph = ws(26f)
                    val pt = pc.y - ws(56f)
                    pillPaint.color = Color(0xE6F43F5E).toArgb()
                    nc.drawRoundRect(pc.x - pw * 0.5f, pt, pc.x + pw * 0.5f, pt + ph, ws(12f), ws(12f), pillPaint)
                    textPaint.color = Color.White.toArgb()
                    nc.drawText(p.emote, pc.x, pt + ws(18.5f), textPaint)
                }
            }
        }

        // 4. 棋盘中央 3D 掷骰子演出
        if (snap.subPhase == TurnSubPhase.ROLLING_DICE || snap.subPhase == TurnSubPhase.MOVING) {
            draw3DDice(
                center = Offset(wx(RichmanMaps.WORLD_W * 0.5f), wy(RichmanMaps.WORLD_H * 0.50f)),
                faceValue = snap.diceValue,
                rollingProgress = snap.diceRollingProgress,
                scale = scale
            )
        }

        // 5. 交租 / 抢钱飞舞金币特效
        for (fc in snap.flyingCoins) {
            if (fc.delay > 0f) continue
            val t = fc.progress
            val cx = fc.fromX + (fc.toX - fc.fromX) * t
            val cy = fc.fromY + (fc.toY - fc.fromY) * t - sin(t * PI.toFloat()) * 90f
            drawCircle(color = Color(0xFFF59E0B), radius = ws(10f), center = Offset(wx(cx), wy(cy)))
            drawCircle(color = Color(0xFFFEF08A), radius = ws(6.5f), center = Offset(wx(cx - 1.5f), wy(cy - 1.5f)))
        }

        // 6. 粒子礼花
        for (pt in snap.particles) {
            val alpha = (pt.life / pt.maxLife).coerceIn(0f, 1f)
            drawCircle(
                color = pt.color.copy(alpha = alpha),
                radius = ws(pt.radius * (0.4f + 0.6f * alpha)),
                center = Offset(wx(pt.x), wy(pt.y))
            )
        }
    }
}

/**
 * 巧妙嵌在棋盘中心风景画卷内的电视信息大舞台（绝不遮挡外圈 28 格任何一块地产！）：
 * 展示当前轮次、富豪实时资产榜、以及《钱塘晚报》爆笑事件/交租/买地特写卡片。
 */
@Composable
private fun RichmanCenterStageHud(
    snap: RichmanSnapshot,
    onBackLobby: () -> Unit
) {
    val active = snap.players.firstOrNull { it.id == snap.activePlayerId }
    val ranked = snap.players.sortedByDescending { if (it.bankrupt) -1 else snap.netWorthOf(it) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 118.dp, vertical = 108.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 8.dp)
        ) {
            // 顶部：轮次 + 当前行动聚光条 + 返回大厅
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xCC0D1426))
                        .border(1.dp, Color(0x66F59E0B), RoundedCornerShape(14.dp))
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                ) {
                    Text(text = snap.map.name, color = Color(0xFFFDE68A), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                    Text(text = "第 ${snap.currentRound}/${snap.maxRounds} 轮", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                }

                if (active != null) {
                    val actionDesc = when (snap.subPhase) {
                        TurnSubPhase.WAIT_ROLL -> "摇骰子 / 出道具卡 (${snap.turnSecondsLeft.toInt()}s)"
                        TurnSubPhase.ROLLING_DICE -> "骰子翻滚中..."
                        TurnSubPhase.MOVING -> "掷出 ${snap.diceValue} 点前进中！"
                        TurnSubPhase.AWAIT_BUY -> "决定是否买地/盖楼 (${snap.turnSecondsLeft.toInt()}s)"
                        TurnSubPhase.AWAIT_TELEPORT -> "选择专机降落地标..."
                        TurnSubPhase.EVENT_BANNER -> "结算大事件..."
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(Brush.horizontalGradient(listOf(Color(0xE6B45309), Color(0xE69F1239))))
                            .border(2.dp, Color(0xFFFDE047), RoundedCornerShape(22.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        RichmanAvatarPortrait(avatarId = active.avatarId, size = 28.dp)
                        Text(
                            text = "轮到 ${active.name}：$actionDesc",
                            color = Color(0xFFFFFBEB),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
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

            // 中央：新闻特讯 / 买地提示卡片（骰子滚动时不遮挡中央 3D 骰子）
            val banner = snap.newsBanner
            val prompt = snap.pendingPrompt
            if (snap.subPhase == TurnSubPhase.AWAIT_BUY && prompt != null && active != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xE810222A))
                        .border(2.dp, Color(0xFF10B981), RoundedCornerShape(18.dp))
                        .padding(horizontal = 22.dp, vertical = 14.dp)
                ) {
                    RichmanAvatarPortrait(avatarId = active.avatarId, size = 50.dp, roundedCard = true)
                    Column {
                        Text(
                            text = if (prompt.isUpgrade) "🏗️ ${active.name} 可升级【${prompt.tileName}】至 Lv.${prompt.nextLevel}！"
                            else "🏠 ${active.name} 踩中无主黄金地标【${prompt.tileName}】！",
                            color = Color(0xFF6EE7B7),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "请在手机上点击确认：花费 ¥${prompt.cost}（过路费将达 ¥${prompt.nextRent}）",
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp
                        )
                    }
                }
            } else if (banner != null && snap.subPhase != TurnSubPhase.ROLLING_DICE && snap.subPhase != TurnSubPhase.MOVING) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xE8141528))
                        .border(2.dp, banner.accent, RoundedCornerShape(18.dp))
                        .padding(horizontal = 22.dp, vertical = 14.dp)
                ) {
                    Text(text = banner.icon, fontSize = 36.sp)
                    Column {
                        Text(text = banner.headline, color = Color(0xFFFFFBEB), fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                        Text(text = banner.detail, color = Color(0xFFCBD5E1), fontSize = 13.sp)
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(60.dp))
            }

            // 底部：实时富豪资产排行榜条
            val compactCards = ranked.size >= 4
            Row(
                horizontalArrangement = Arrangement.spacedBy(if (compactCards) 7.dp else 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ranked.take(5).forEachIndexed { idx, p ->
                    val isTurn = p.id == snap.activePlayerId
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(if (compactCards) 6.dp else 8.dp),
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (p.bankrupt) Color(0xAA1F151D) else if (isTurn) Color(0xDD451A03) else Color(0xCC0F172A))
                            .border(
                                width = if (isTurn) 2.5.dp else 1.2.dp,
                                color = if (isTurn) Color(0xFFFDE047) else p.avatar.color.copy(alpha = 0.7f),
                                shape = RoundedCornerShape(14.dp)
                            )
                            .padding(horizontal = if (compactCards) 8.dp else 10.dp, vertical = 6.dp)
                    ) {
                        RichmanAvatarPortrait(
                            avatarId = p.avatarId,
                            size = if (compactCards) 30.dp else 36.dp,
                            roundedCard = true,
                            showCrown = idx == 0 && !p.bankrupt
                        )
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = p.name,
                                    color = if (p.bankrupt) Color(0xFF94A3B8) else Color.White,
                                    fontSize = if (compactCards) 12.sp else 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (p.bankrupt) "破产" else "🏠${snap.propertyCountOf(p.id)} 🎴${p.cards.size}",
                                    color = Color(0xFFBAE6FD),
                                    fontSize = 10.sp,
                                    maxLines = 1
                                )
                            }
                            Text(
                                text = "¥${p.cash} · 总¥${snap.netWorthOf(p)}",
                                color = Color(0xFFFDE047),
                                fontSize = if (compactCards) 10.sp else 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RichmanPodiumView(
    snap: RichmanSnapshot,
    onPlayAgain: () -> Unit,
    onSwitchMapAndPlay: () -> Unit,
    onBackLobby: () -> Unit,
    onExit: () -> Unit
) {
    val replayFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80L)
        runCatching { replayFocus.requestFocus() }
    }

    val ranked = snap.players.sortedByDescending { if (it.bankrupt) -1 else snap.netWorthOf(it) }
    val tollKing = snap.players.maxByOrNull { it.tollsCollected }?.takeIf { it.tollsCollected > 0 }
    val victimKing = snap.players.maxByOrNull { it.tollsPaid }?.takeIf { it.tollsPaid > 0 }
    val cardKing = snap.players.maxByOrNull { it.cardsUsed }?.takeIf { it.cardsUsed > 0 }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF23113B), Color(0xFF0A1020))))
            .padding(32.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "👑 ${snap.map.name} · 客厅首富榜 👑",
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
                        0 -> 144.dp
                        1 -> 108.dp
                        else -> 86.dp
                    }
                    val medal = when (rankIdx) {
                        0 -> "👑 客厅首富"
                        1 -> "🥈 地产大亨"
                        else -> "🥉 黄金新贵"
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        RichmanAvatarPortrait(
                            avatarId = p.avatarId,
                            size = if (rankIdx == 0) 104.dp else 78.dp,
                            roundedCard = true,
                            showCrown = rankIdx == 0
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(text = p.name, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        Text(
                            text = "总资产 ¥${snap.netWorthOf(p)} (🏠${snap.propertyCountOf(p.id)})",
                            color = Color(0xFFFDE68A),
                            fontSize = 13.sp
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Box(
                            contentAlignment = Alignment.TopCenter,
                            modifier = Modifier
                                .width(164.dp)
                                .height(barH)
                                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                                .background(p.avatar.color.copy(alpha = 0.88f))
                                .padding(top = 12.dp)
                        ) {
                            Text(text = medal, color = Color(0xFF0F172A), fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (tollKing != null) {
                    RichmanAwardBadge("🤑 收租恶霸：${tollKing.name} (收¥${tollKing.tollsCollected})")
                }
                if (victimKing != null) {
                    RichmanAwardBadge("😭 慈善大冤种：${victimKing.name} (交¥${victimKing.tollsPaid})")
                }
                if (cardKing != null) {
                    RichmanAwardBadge("🃏 阴间卡牌王：${cardKing.name} (${cardKing.cardsUsed}张)")
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                RichmanActionBtn(
                    text = "🗺️ 换地图再来一局",
                    primary = true,
                    modifier = Modifier.focusRequester(replayFocus),
                    onClick = onSwitchMapAndPlay
                )
                RichmanActionBtn(text = "原图重开", primary = false, onClick = onPlayAgain)
                RichmanActionBtn(text = "返回扫码大厅", primary = false, onClick = onBackLobby)
                RichmanActionBtn(text = "回家庭娱乐", primary = false, onClick = onExit)
            }
        }
    }
}

@Composable
private fun RichmanAwardBadge(text: String) {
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
private fun RichmanChip(text: String, selected: Boolean, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(10.dp))
            .background(
                when {
                    focused -> Color(0xFFF59E0B)
                    selected -> Color(0xFF7C3AED)
                    else -> Color(0xFF1E293B)
                }
            )
            .border(
                width = if (focused) 2.dp else 1.dp,
                color = if (focused) Color.White else if (selected) Color(0xFFC4B5FD) else Color(0x33FFFFFF),
                shape = RoundedCornerShape(10.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 12.dp, vertical = 6.dp)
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
private fun RichmanActionBtn(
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

private fun generateRichmanQr(content: String, sizePx: Int): Bitmap? = runCatching {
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
