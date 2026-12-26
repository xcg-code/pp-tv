package com.xcgcode.pptv.kart

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * 电影级 3D 潮流车手立绘框（用于大厅玩家卡、顶栏排名条、黄金领奖台）。
 */
@Composable
fun KartAvatarPortrait(
    avatarId: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    roundedCard: Boolean = false,
    showCrown: Boolean = false
) {
    val av = KartAvatars.byId(avatarId)
    val shape = if (roundedCard) RoundedCornerShape((size.value * 0.24f).dp) else CircleShape
    val borderWidth = if (size >= 64.dp) 2.5.dp else 1.8.dp

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(
                    Brush.linearGradient(listOf(av.bodyColor, av.accentColor, av.bodyColor))
                )
                .border(
                    width = borderWidth,
                    brush = Brush.linearGradient(listOf(Color.White.copy(alpha = 0.92f), av.bodyColor, av.accentColor)),
                    shape = shape
                )
                .padding(borderWidth)
        ) {
            Image(
                painter = painterResource(id = av.drawableRes),
                contentDescription = av.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0x28FFFFFF),
                            0.35f to Color.Transparent,
                            0.78f to Color.Transparent,
                            1f to Color(0x36000000)
                        )
                    )
            )
        }
        if (showCrown) {
            Text(
                text = "👑",
                fontSize = (size.value * 0.26f).coerceIn(13f, 26f).sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(1.dp)
            )
        }
    }
}

/**
 * 预裁切好的 60fps 圆形 3D 车手头像缓存（每帧零分配，保障海信电视满帧丝滑）。
 */
class KartAvatarBitmapCache(context: Context) {
    private val bitmaps: Array<Bitmap?> = Array(KartAvatars.all.size) { idx ->
        runCatching {
            val av = KartAvatars.all[idx]
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            val raw = BitmapFactory.decodeResource(context.resources, av.drawableRes, opts)
                ?: return@runCatching null
            val outSize = 160
            val scaled = Bitmap.createScaledBitmap(raw, outSize, outSize, true)
            if (scaled !== raw) raw.recycle()
            val out = Bitmap.createBitmap(outSize, outSize, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(out)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                shader = BitmapShader(scaled, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            val r = outSize * 0.5f
            canvas.drawCircle(r, r, r, paint)
            scaled.recycle()
            out
        }.getOrNull()
    }

    fun get(avatarId: Int): Bitmap? {
        val idx = ((avatarId % bitmaps.size) + bitmaps.size) % bitmaps.size
        return bitmaps[idx]
    }
}

/**
 * 2.5D 高精度萌宠卡丁赛车实时渲染器：
 * - 带可转向双前轮、流线赛车涂装、尾翼、双排气管喷射氮气火焰 / 蓝紫漂移火花；
 * - 驾驶舱居中嵌入高清 3D 潮流人物立绘（保持正立不倒转，沙发上 3 米外一眼认出自己！）；
 * - 极光护盾、打滑旋转晕星、闪电特效实时联动！
 */
fun DrawScope.drawDetailedKart(
    racer: KartRacerState,
    center: Offset,
    scale: Float,
    elapsedSec: Float,
    bitmapCache: KartAvatarBitmapCache,
    bitmapPaint: Paint,
    dstRect: RectF
) {
    val av = racer.avatar
    val shockScale = if (racer.shockTimer > 0f) 0.78f else 1f
    val s = scale * shockScale
    val visualSpin = if (racer.spinoutTimer > 0f) racer.spinoutTimer * 13f else 0f
    val driftVisualSlip = racer.driftDir * 0.34f
    val bodyDeg = ((racer.heading + driftVisualSlip + visualSpin) * 180.0 / PI).toFloat()

    // 1. 地面阳光斜投影
    rotate(degrees = bodyDeg, pivot = Offset(center.x + 4f * s, center.y + 7f * s)) {
        drawRoundRect(
            color = Color(0x66000000),
            topLeft = Offset(center.x - 24f * s + 4f * s, center.y - 16f * s + 7f * s),
            size = Size(48f * s, 32f * s),
            cornerRadius = CornerRadius(11f * s, 11f * s)
        )
    }

    // 2. 旋转到车身航向绘制 2.5D 卡丁赛车底盘、四轮、尾翼与尾焰
    rotate(degrees = bodyDeg, pivot = center) {
        val cx = center.x
        val cy = center.y

        // 氮气喷射双尾焰（超燃加速视觉）
        if (racer.boostTimer > 0f) {
            val flameLen = (18f + sin(elapsedSec * 45f) * 6f) * s
            for (side in listOf(-8f, 8f)) {
                val fy = cy + side * s
                val flame = Path().apply {
                    moveTo(cx - 22f * s, fy - 4.5f * s)
                    lineTo(cx - 22f * s - flameLen, fy)
                    lineTo(cx - 22f * s, fy + 4.5f * s)
                    close()
                }
                drawPath(flame, Color(0xFF38BDF8))
                val core = Path().apply {
                    moveTo(cx - 22f * s, fy - 2.3f * s)
                    lineTo(cx - 22f * s - flameLen * 0.6f, fy)
                    lineTo(cx - 22f * s, fy + 2.3f * s)
                    close()
                }
                drawPath(core, Color(0xFFFFFBEB))
            }
        } else if (racer.driftDir != 0 && racer.driftCharge > 0.25f) {
            // 漂移蓄力火花（蓝火 -> 橙火 -> 紫火）
            val sparkColor = when {
                racer.driftCharge >= 0.95f -> Color(0xFFD946EF)
                racer.driftCharge >= 0.45f -> Color(0xFFF97316)
                else -> Color(0xFF38BDF8)
            }
            for (side in listOf(-12f, 12f)) {
                drawCircle(
                    color = sparkColor.copy(alpha = 0.85f),
                    radius = (4.5f + sin(elapsedSec * 36f) * 1.8f) * s,
                    center = Offset(cx - 21f * s, cy + side * s)
                )
            }
        }

        // 双后宽胎 + 可转向双前胎
        val tireColor = Color(0xFF0F172A)
        drawRoundRect(tireColor, Offset(cx - 20f * s, cy - 18.5f * s), Size(14f * s, 7f * s), CornerRadius(3f * s, 3f * s))
        drawRoundRect(tireColor, Offset(cx - 20f * s, cy + 11.5f * s), Size(14f * s, 7f * s), CornerRadius(3f * s, 3f * s))

        val frontTurnDeg = racer.steerInput * 24f
        rotate(degrees = frontTurnDeg, pivot = Offset(cx + 13f * s, cy - 14.5f * s)) {
            drawRoundRect(tireColor, Offset(cx + 7f * s, cy - 17.5f * s), Size(12f * s, 6f * s), CornerRadius(2.5f * s, 2.5f * s))
        }
        rotate(degrees = frontTurnDeg, pivot = Offset(cx + 13f * s, cy + 14.5f * s)) {
            drawRoundRect(tireColor, Offset(cx + 7f * s, cy + 11.5f * s), Size(12f * s, 6f * s), CornerRadius(2.5f * s, 2.5f * s))
        }

        // 金属双排气管
        drawRoundRect(Color(0xFF94A3B8), Offset(cx - 25f * s, cy - 10.5f * s), Size(8f * s, 4f * s), CornerRadius(2f * s, 2f * s))
        drawRoundRect(Color(0xFF94A3B8), Offset(cx - 25f * s, cy + 6.5f * s), Size(8f * s, 4f * s), CornerRadius(2f * s, 2f * s))

        // 流线 F1 卡丁车立体车身（带高光车鼻与白色赛道拉花）
        drawRoundRect(
            brush = Brush.verticalGradient(
                listOf(av.accentColor, av.bodyColor, Color(0xFF1E293B)),
                startY = cy - 14f * s,
                endY = cy + 15f * s
            ),
            topLeft = Offset(cx - 21f * s, cy - 13.5f * s),
            size = Size(44f * s, 27f * s),
            cornerRadius = CornerRadius(11f * s, 11f * s)
        )
        // 车头锐利空气动力前翼
        drawRoundRect(
            color = Color.White,
            topLeft = Offset(cx + 16f * s, cy - 11f * s),
            size = Size(9f * s, 22f * s),
            cornerRadius = CornerRadius(4f * s, 4f * s)
        )
        drawRoundRect(
            color = av.bodyColor,
            topLeft = Offset(cx + 18f * s, cy - 8f * s),
            size = Size(6f * s, 16f * s),
            cornerRadius = CornerRadius(3f * s, 3f * s)
        )
        // 中央赛车条纹
        drawLine(
            color = Color(0xCCFFFFFF),
            start = Offset(cx - 16f * s, cy),
            end = Offset(cx + 21f * s, cy),
            strokeWidth = 3.2f * s,
            cap = StrokeCap.Round
        )
        // 霸气后尾翼
        drawRoundRect(
            color = Color(0xFF0F172A),
            topLeft = Offset(cx - 24f * s, cy - 16f * s),
            size = Size(7f * s, 32f * s),
            cornerRadius = CornerRadius(3f * s, 3f * s)
        )
        drawRoundRect(
            color = av.bodyColor,
            topLeft = Offset(cx - 23f * s, cy - 14.5f * s),
            size = Size(4.5f * s, 29f * s),
            cornerRadius = CornerRadius(2f * s, 2f * s)
        )
    }

    // 3. 驾驶舱高清 3D 潮流车手头像（保持正向直立，大屏辨识度爆棚！）
    val headR = 14.5f * s
    val headCenter = Offset(center.x, center.y - 2f * s)
    drawCircle(color = Color(0xFF0F172A), radius = headR + 1.5f * s, center = headCenter)
    val bmp = bitmapCache.get(racer.avatarId)
    if (bmp != null && !bmp.isRecycled) {
        drawIntoCanvas { canvas ->
            dstRect.set(headCenter.x - headR, headCenter.y - headR, headCenter.x + headR, headCenter.y + headR)
            canvas.nativeCanvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }
    } else {
        drawCircle(color = av.bodyColor, radius = headR, center = headCenter)
    }
    drawCircle(
        color = Color.White,
        radius = headR,
        center = headCenter,
        style = Stroke(width = 1.6f * s)
    )
    drawCircle(
        color = av.bodyColor,
        radius = headR + 1.8f * s,
        center = headCenter,
        style = Stroke(width = 2.0f * s)
    )

    // 4. 极光护盾半透明气泡
    if (racer.shieldTimer > 0f) {
        val shieldR = (29f + sin(elapsedSec * 9f) * 2f) * s
        drawCircle(
            brush = Brush.radialGradient(
                listOf(Color(0x1834D399), Color(0x6634D399)),
                center = center,
                radius = shieldR
            ),
            radius = shieldR,
            center = center
        )
        drawCircle(
            color = Color(0xDD6EE7B7),
            radius = shieldR,
            center = center,
            style = Stroke(width = 2.6f * s)
        )
    }

    // 5. 被香蕉/导弹击中旋转晕眩金星
    if (racer.spinoutTimer > 0f) {
        for (k in 0..2) {
            val ang = elapsedSec * 8f + k * (2f * PI.toFloat() / 3f)
            val sx = center.x + cos(ang) * 24f * s
            val sy = center.y - 16f * s + sin(ang) * 9f * s
            drawCircle(color = Color(0xFFFDE047), radius = 4f * s, center = Offset(sx, sy))
        }
    }

    // 6. 闪电劈中紫色电弧光环
    if (racer.shockTimer > 0f) {
        drawCircle(
            color = Color(0xDDC084FC),
            radius = 23f * s,
            center = center,
            style = Stroke(width = 2.5f * s)
        )
    }
}
