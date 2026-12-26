package com.xcgcode.pptv.archery

import android.graphics.Paint
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 4K 客厅神射手 60fps 电影级靶场动态渲染工具集：
 * - 立体奥运十环靶 + 移动木轨靶架 + 箭矢穿透保留羽毛震颤
 * - 嘉年华气球 / 金苹果 / 跑酷小鸭 / 导火索黑炸弹
 * - 第一人称实时弯曲立体长弓 + 满弦流光 + 蓄力呼吸准星 + 3D 纵深追箭拖尾！
 */
fun DrawScope.drawOlympicTargetAndStand(
    cx: Float,
    cy: Float,
    radius: Float,
    stuckArrows: List<StuckArrow>,
    elapsedSec: Float,
    wx: (Float) -> Float,
    wy: (Float) -> Float,
    ws: (Float) -> Float
) {
    val tx = wx(cx)
    val ty = wy(cy)
    val r = ws(radius)

    // 1. 草坪投影阴影
    drawOval(
        color = Color(0x55000000),
        topLeft = Offset(tx - r * 1.15f, ty + r * 1.18f),
        size = Size(r * 2.3f, r * 0.34f)
    )

    // 2. 立体木质 A 字靶架三脚支架
    val woodDark = Color(0xFF5C2D16)
    val woodLight = Color(0xFF92400E)
    drawLine(woodDark, Offset(tx, ty - r * 1.05f), Offset(tx - r * 0.85f, ty + r * 1.32f), strokeWidth = ws(13f), cap = StrokeCap.Round)
    drawLine(woodDark, Offset(tx, ty - r * 1.05f), Offset(tx + r * 0.85f, ty + r * 1.32f), strokeWidth = ws(13f), cap = StrokeCap.Round)
    drawLine(woodLight, Offset(tx, ty - r * 1.05f), Offset(tx - r * 0.85f, ty + r * 1.32f), strokeWidth = ws(7f), cap = StrokeCap.Round)
    drawLine(woodLight, Offset(tx, ty - r * 1.05f), Offset(tx + r * 0.85f, ty + r * 1.32f), strokeWidth = ws(7f), cap = StrokeCap.Round)

    // 稻草厚靶盘外沿立体厚度
    drawCircle(color = Color(0xFF78350F), radius = r * 1.08f, center = Offset(tx + ws(6f), ty + ws(5f)))
    drawCircle(color = Color(0xFFD97706), radius = r * 1.06f, center = Offset(tx, ty))

    // 3. 标准国际奥运 10 环五色同心靶面（白 / 黑 / 蓝 / 红 / 金）
    val bands = listOf(
        1.00f to Color(0xFFF8FAFC), // 1~2 环：象牙白
        0.80f to Color(0xFF1E293B), // 3~4 环：深曜黑
        0.60f to Color(0xFF0EA5E9), // 5~6 环：奥运蓝
        0.40f to Color(0xFFEF4444), // 7~8 环：热焰红
        0.20f to Color(0xFFFACC15)  // 9~10 环：冠军金
    )
    for ((ratio, col) in bands) {
        drawCircle(color = col, radius = r * ratio, center = Offset(tx, ty))
    }

    // 细分 10 条细环刻度线 + 内十环 X 十字星
    for (ring in 1..10) {
        val rr = r * (ring / 10f)
        val lineCol = if (ring == 7 || ring == 8) Color(0x88FFFFFF) else Color(0x660F172A)
        drawCircle(color = lineCol, radius = rr, center = Offset(tx, ty), style = Stroke(width = ws(1.3f)))
    }
    // 中心 X 环微光
    drawCircle(color = Color(0xFFFFFBEB), radius = r * 0.055f, center = Offset(tx, ty), style = Stroke(width = ws(1.6f)))
    drawLine(Color(0xBB78350F), Offset(tx - ws(5f), ty), Offset(tx + ws(5f), ty), strokeWidth = ws(1.6f))
    drawLine(Color(0xBB78350F), Offset(tx, ty - ws(5f)), Offset(tx, ty + ws(5f)), strokeWidth = ws(1.6f))

    // 4. 绘制插在靶上的所有历史箭矢（带彩色箭羽与中靶震颤！）
    for (arr in stuckArrows) {
        if (!arr.attachedToTarget) continue
        val ax = wx(cx + arr.targetOffsetX)
        val ay = wy(cy + arr.targetOffsetY)
        drawEmbeddedArrow(ax, ay, arr.color, arr.wobbleTimer, elapsedSec, ws)
    }
}

fun DrawScope.drawEmbeddedArrow(
    tipX: Float,
    tipY: Float,
    fletchColor: Color,
    wobbleTimer: Float,
    elapsedSec: Float,
    ws: (Float) -> Float
) {
    val wobble = if (wobbleTimer > 0f) sin(elapsedSec * 52f) * wobbleTimer * ws(9f) else 0f
    // 透视视角下，箭尾微微向右下方朝观众伸出
    val tailX = tipX + ws(20f) + wobble
    val tailY = tipY + ws(26f) + wobble * 0.4f

    // 箭影
    drawLine(Color(0x66000000), Offset(tipX, tipY), Offset(tailX + ws(5f), tailY + ws(4f)), strokeWidth = ws(3.2f), cap = StrokeCap.Round)
    // 扎入点黑洞
    drawCircle(Color(0xFF0F172A), radius = ws(3.4f), center = Offset(tipX, tipY))
    // 碳纤维箭杆
    drawLine(Color(0xFFCBD5E1), Offset(tipX, tipY), Offset(tailX, tailY), strokeWidth = ws(3.0f), cap = StrokeCap.Round)
    // 彩色玩家专属三片箭羽
    val dx = tailX - tipX
    val dy = tailY - tipY
    val perpX = -dy * 0.28f
    val perpY = dx * 0.28f
    val midX = tipX + dx * 0.72f
    val midY = tipY + dy * 0.72f
    val feather1 = Path().apply {
        moveTo(midX, midY)
        lineTo(tailX + perpX, tailY + perpY)
        lineTo(tailX, tailY)
        close()
    }
    val feather2 = Path().apply {
        moveTo(midX, midY)
        lineTo(tailX - perpX, tailY - perpY)
        lineTo(tailX, tailY)
        close()
    }
    drawPath(feather1, fletchColor)
    drawPath(feather2, fletchColor.copy(alpha = 0.85f))
    drawCircle(Color.White, radius = ws(2.6f), center = Offset(tailX, tailY))
}

fun DrawScope.drawCarnivalItems(
    items: List<CarnivalItem>,
    elapsedSec: Float,
    wx: (Float) -> Float,
    wy: (Float) -> Float,
    ws: (Float) -> Float,
    emojiPaint: Paint
) {
    for (item in items) {
        if (!item.alive) continue
        val ix = wx(item.x)
        val iy = wy(item.y)
        val r = ws(item.kind.radius)

        when (item.kind) {
            CarnivalItemKind.BALLOON -> {
                // 飘带细绳
                val sway = sin(elapsedSec * 3.2f + item.phase) * ws(8f)
                drawLine(Color(0xBBFFFFFF), Offset(ix, iy + r * 0.95f), Offset(ix + sway, iy + r * 2.1f), strokeWidth = ws(1.8f))
                //  glossy 3D 气球
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color.White, item.tint, item.tint.copy(alpha = 0.85f)),
                        center = Offset(ix - r * 0.3f, iy - r * 0.3f),
                        radius = r * 1.25f
                    ),
                    radius = r,
                    center = Offset(ix, iy)
                )
                drawCircle(Color(0x99FFFFFF), radius = r * 0.22f, center = Offset(ix - r * 0.32f, iy - r * 0.32f))
                drawCircle(Color.White.copy(alpha = 0.6f), radius = r, center = Offset(ix, iy), style = Stroke(width = ws(1.6f)))
            }

            CarnivalItemKind.GOLDEN_APPLE -> {
                val pulse = 1.0f + sin(elapsedSec * 6f + item.phase) * 0.08f
                // 黄金光晕
                drawCircle(
                    brush = Brush.radialGradient(listOf(Color(0x99FDE047), Color.Transparent), center = Offset(ix, iy), radius = r * 1.9f * pulse),
                    radius = r * 1.9f * pulse,
                    center = Offset(ix, iy)
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        listOf(Color(0xFFFFFBEB), Color(0xFFFACC15), Color(0xFFD97706)),
                        center = Offset(ix - r * 0.25f, iy - r * 0.25f),
                        radius = r * 1.3f
                    ),
                    radius = r,
                    center = Offset(ix, iy)
                )
                drawCircle(Color(0xFFFFFBEB), radius = r, center = Offset(ix, iy), style = Stroke(width = ws(2.4f)))
                drawIntoCanvas { canvas ->
                    emojiPaint.textSize = ws(34f)
                    canvas.nativeCanvas.drawText("🍎", ix, iy + ws(12f), emojiPaint)
                }
            }

            CarnivalItemKind.DUCK -> {
                // 嘉年华滑轨托盘 + 萌鸭
                drawRoundRect(
                    color = Color(0xFF92400E),
                    topLeft = Offset(ix - r * 0.85f, iy + r * 0.52f),
                    size = Size(r * 1.7f, r * 0.32f),
                    cornerRadius = CornerRadius(ws(6f), ws(6f))
                )
                drawCircle(Color(0x44FDE047), radius = r * 1.1f, center = Offset(ix, iy))
                drawIntoCanvas { canvas ->
                    emojiPaint.textSize = ws(48f)
                    canvas.nativeCanvas.drawText("🦆", ix, iy + ws(16f), emojiPaint)
                }
            }

            CarnivalItemKind.BOMB -> {
                val spark = 0.7f + sin(elapsedSec * 16f + item.phase) * 0.3f
                drawCircle(Color(0x55EF4444).copy(alpha = spark), radius = r * 1.35f, center = Offset(ix, iy))
                drawCircle(Color(0xFF18181B), radius = r * 0.92f, center = Offset(ix, iy))
                drawCircle(Color(0xFFEF4444), radius = r * 0.92f, center = Offset(ix, iy), style = Stroke(width = ws(2.5f)))
                drawIntoCanvas { canvas ->
                    emojiPaint.textSize = ws(40f)
                    canvas.nativeCanvas.drawText("💣", ix, iy + ws(14f), emojiPaint)
                }
            }
        }
    }
}

/**
 * 绘制正在飞向远方的 3D 透视抛物线箭矢 + 炫酷破空光带！
 */
fun DrawScope.drawFlyingArrow3D(
    flight: ArrowFlightState,
    wx: (Float) -> Float,
    wy: (Float) -> Float,
    ws: (Float) -> Float
) {
    val t = flight.progress.coerceIn(0f, 1f)
    fun posAt(p: Float): Offset {
        val x = flight.startX + (flight.targetX - flight.startX) * p + sin(p * PI.toFloat()) * flight.windCurveX
        val y = flight.startY + (flight.targetY - flight.startY) * p - sin(p * PI.toFloat()) * flight.arcHeight
        return Offset(wx(x), wy(y))
    }

    // 1. 炫酷流光拖尾（取近 8 个采样点）
    val trailSamples = 8
    for (i in 0 until trailSamples) {
        val p1 = (t - i * 0.032f).coerceAtLeast(0f)
        val p2 = (t - (i + 1) * 0.032f).coerceAtLeast(0f)
        if (p1 <= p2) continue
        val a = posAt(p1)
        val b = posAt(p2)
        val alpha = ((1f - i.toFloat() / trailSamples) * 0.75f).coerceIn(0f, 1f)
        val depthScale = 1.45f - p1 * 0.95f
        drawLine(
            color = flight.shooterColor.copy(alpha = alpha),
            start = a,
            end = b,
            strokeWidth = ws(7f * depthScale),
            cap = StrokeCap.Round
        )
    }

    // 2. 箭矢实体（随着飞向远方自然透视缩小！）
    val head = posAt(t)
    val tail = posAt((t - 0.075f).coerceAtLeast(0f))
    val persp = (1.55f - t * 1.05f).coerceIn(0.45f, 1.55f)
    drawLine(Color(0xFFF8FAFC), tail, head, strokeWidth = ws(4.6f * persp), cap = StrokeCap.Round)
    drawCircle(Color(0xFFFDE047), radius = ws(4.8f * persp), center = head)
    drawCircle(flight.shooterColor, radius = ws(5.5f * persp), center = tail)
}

/**
 * 第一人称底景立体长弓（随手机晃动实时偏移 + 蓄力弯曲弓臂 + 满弦流光 + 超载颤抖！）
 */
fun DrawScope.drawFirstPersonBow(
    snap: ArcherySnapshot,
    shooterColor: Color,
    wx: (Float) -> Float,
    wy: (Float) -> Float,
    ws: (Float) -> Float
) {
    val charge = snap.drawCharge.coerceIn(0f, 1f)
    val tremorX = if (snap.tremorIntensity > 0f) sin(snap.elapsedSec * 41f) * snap.tremorIntensity * 14f else 0f
    val tremorY = if (snap.tremorIntensity > 0f) cos(snap.elapsedSec * 33f) * snap.tremorIntensity * 10f else 0f

    // 弓身锚定在右下/中下前景，随瞄准点小幅透视联动
    val bowCenterX = wx(860f + snap.aimX * 150f + tremorX)
    val bowCenterY = wy(810f + snap.aimY * 70f + tremorY)
    val bend = charge * ws(52f)
    val tiltDeg = snap.aimX * 12f - 8f

    rotate(degrees = tiltDeg, pivot = Offset(bowCenterX, bowCenterY)) {
        val topTip = Offset(bowCenterX - ws(24f) - bend * 0.45f, bowCenterY - ws(215f) + bend * 0.25f)
        val botTip = Offset(bowCenterX - ws(24f) - bend * 0.45f, bowCenterY + ws(150f) - bend * 0.2f)
        val grip = Offset(bowCenterX + ws(24f), bowCenterY - ws(32f))
        val nockX = bowCenterX - ws(26f) - charge * ws(135f)
        val nockY = bowCenterY - ws(32f)

        // 1. 弓弦（蓄力时拉成 V 字紧绷状）
        val stringCol = when {
            snap.tremorIntensity > 0.25f -> Color(0xFFFB7185)
            charge in 0.70f..0.93f -> Color(0xFFFDE047)
            else -> Color(0xFFE2E8F0)
        }
        drawLine(stringCol, topTip, Offset(nockX, nockY), strokeWidth = ws(3.2f), cap = StrokeCap.Round)
        drawLine(stringCol, Offset(nockX, nockY), botTip, strokeWidth = ws(3.2f), cap = StrokeCap.Round)

        // 2. 立体反曲弓臂（碳金奢华材质）
        val bowPath = Path().apply {
            moveTo(topTip.x, topTip.y)
            quadraticTo(grip.x + ws(48f), grip.y - ws(85f), grip.x, grip.y)
            quadraticTo(grip.x + ws(44f), grip.y + ws(80f), botTip.x, botTip.y)
        }
        drawPath(bowPath, Color(0xFF1E293B), style = Stroke(width = ws(19f), cap = StrokeCap.Round))
        drawPath(
            bowPath,
            Brush.verticalGradient(listOf(Color(0xFFF59E0B), Color(0xFF78350F), Color(0xFFF59E0B))),
            style = Stroke(width = ws(11f), cap = StrokeCap.Round)
        )
        // 握把皮革缠带
        drawRoundRect(
            color = Color(0xFF451A03),
            topLeft = Offset(grip.x - ws(12f), grip.y - ws(32f)),
            size = Size(ws(24f), ws(64f)),
            cornerRadius = CornerRadius(ws(8f), ws(8f))
        )

        // 3. 搭在弦上的羽箭（蓄力越满箭尖越亮！）
        val arrowTip = Offset(nockX + ws(235f), nockY - ws(8f))
        drawLine(Color(0xFFF1F5F9), Offset(nockX, nockY), arrowTip, strokeWidth = ws(5.2f), cap = StrokeCap.Round)
        // 箭羽
        drawLine(shooterColor, Offset(nockX + ws(10f), nockY - ws(1f)), Offset(nockX - ws(12f), nockY - ws(14f)), strokeWidth = ws(4.5f), cap = StrokeCap.Round)
        drawLine(shooterColor, Offset(nockX + ws(10f), nockY + ws(1f)), Offset(nockX - ws(12f), nockY + ws(14f)), strokeWidth = ws(4.5f), cap = StrokeCap.Round)
        // 蓄力满甜区箭头金光
        if (charge >= 0.65f) {
            val glowCol = if (snap.tremorIntensity > 0.25f) Color(0xAAFB7185) else Color(0xBBFDE047)
            drawCircle(
                brush = Brush.radialGradient(listOf(glowCol, Color.Transparent), center = arrowTip, radius = ws(34f)),
                radius = ws(34f),
                center = arrowTip
            )
        }
        // 锋利三角箭头
        val headPath = Path().apply {
            moveTo(arrowTip.x + ws(18f), arrowTip.y - ws(1f))
            lineTo(arrowTip.x - ws(6f), arrowTip.y - ws(9f))
            lineTo(arrowTip.x - ws(6f), arrowTip.y + ws(9f))
            close()
        }
        drawPath(headPath, Color(0xFFFDE047))
    }
}

/**
 * 瞄准全息准星（实时随蓄力收拢，黄金甜区发光，超时手抖闪烁预警！）
 */
fun DrawScope.drawAimReticle(
    cx: Float,
    cy: Float,
    charge: Float,
    isDrawing: Boolean,
    tremorIntensity: Float,
    shooterColor: Color,
    ws: (Float) -> Float
) {
    val baseR = ws(if (isDrawing) 48f - charge * 20f else 44f)
    val ringCol = when {
        tremorIntensity > 0.25f -> Color(0xFFFB7185)
        isDrawing && charge in 0.70f..0.93f -> Color(0xFFFDE047)
        isDrawing -> Color(0xFF38BDF8)
        else -> Color.White
    }

    // 准星外柔和光晕
    drawCircle(
        brush = Brush.radialGradient(listOf(ringCol.copy(alpha = 0.26f), Color.Transparent), center = Offset(cx, cy), radius = baseR * 1.45f),
        radius = baseR * 1.45f,
        center = Offset(cx, cy)
    )
    // 外圆环
    drawCircle(color = Color(0x990F172A), radius = baseR, center = Offset(cx, cy), style = Stroke(width = ws(5f)))
    drawCircle(color = ringCol, radius = baseR, center = Offset(cx, cy), style = Stroke(width = ws(2.8f)))

    // 蓄力弧形进度环（紧贴准星外围，眼睛完全不用离开目标就能看清满弦甜区！）
    if (isDrawing && charge > 0.02f) {
        val arcR = baseR + ws(9f)
        // 甜区参考刻度底弧
        drawArc(
            color = Color(0x44FFFFFF),
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = Offset(cx - arcR, cy - arcR),
            size = Size(arcR * 2f, arcR * 2f),
            style = Stroke(width = ws(5.5f), cap = StrokeCap.Round)
        )
        drawArc(
            color = ringCol,
            startAngle = -90f,
            sweepAngle = 360f * charge.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = Offset(cx - arcR, cy - arcR),
            size = Size(arcR * 2f, arcR * 2f),
            style = Stroke(width = ws(5.5f), cap = StrokeCap.Round)
        )
    }

    // 十字精瞄线 + 中心红/金点
    val tick = ws(10f)
    drawLine(ringCol, Offset(cx - baseR - tick, cy), Offset(cx - baseR + ws(4f), cy), strokeWidth = ws(2.5f))
    drawLine(ringCol, Offset(cx + baseR - ws(4f), cy), Offset(cx + baseR + tick, cy), strokeWidth = ws(2.5f))
    drawLine(ringCol, Offset(cx, cy - baseR - tick), Offset(cx, cy - baseR + ws(4f)), strokeWidth = ws(2.5f))
    drawLine(ringCol, Offset(cx, cy + baseR - ws(4f)), Offset(cx, cy + baseR + tick), strokeWidth = ws(2.5f))
    drawCircle(color = shooterColor, radius = ws(4.2f), center = Offset(cx, cy))
    drawCircle(color = Color.White, radius = ws(2.1f), center = Offset(cx, cy))
}

/**
 * 靶场两侧飘动风旗（直观呈现真实风向与风速大小！）
 */
fun DrawScope.drawWindFlag(
    poleX: Float,
    poleBottomY: Float,
    windX: Float,
    elapsedSec: Float,
    ws: (Float) -> Float
) {
    val poleH = ws(110f)
    val topY = poleBottomY - poleH
    drawLine(Color(0xFFE2E8F0), Offset(poleX, poleBottomY), Offset(poleX, topY), strokeWidth = ws(4f), cap = StrokeCap.Round)
    drawCircle(Color(0xFFFDE047), radius = ws(5f), center = Offset(poleX, topY))

    val dir = if (abs(windX) < 0.25f) 1f else if (windX > 0f) 1f else -1f
    val strength = (abs(windX) / 5.2f).coerceIn(0.15f, 1f)
    val flagLen = ws(26f + strength * 58f) * dir
    val flutter = sin(elapsedSec * (6f + strength * 12f)) * ws(6f + strength * 8f)
    val droop = (1f - strength) * ws(28f)

    val flagPath = Path().apply {
        moveTo(poleX, topY + ws(4f))
        quadraticTo(poleX + flagLen * 0.55f, topY + droop * 0.5f + flutter * 0.5f, poleX + flagLen, topY + ws(12f) + droop + flutter)
        lineTo(poleX, topY + ws(32f))
        close()
    }
    drawPath(flagPath, if (abs(windX) >= 3.2f) Color(0xFFEF4444) else Color(0xFFF97316))
}
