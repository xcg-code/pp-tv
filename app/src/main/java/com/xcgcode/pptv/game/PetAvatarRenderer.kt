package com.xcgcode.pptv.game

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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class PetExpression {
    IDLE,
    BLINK,
    CHARGING,
    EXCITED,
    DIZZY,
    HAPPY
}

/**
 * 电影级 3D 潮流人物立绘框（支持圆角收藏卡与精致圆形徽章两种构图）：
 * 用于电视大厅玩家卡、黄金颁奖台、顶栏战绩条、手机选角画廊。
 */
@Composable
fun PetMascotPortrait(
    avatarId: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    expression: PetExpression = PetExpression.IDLE,
    roundedCard: Boolean = false,
    showCrown: Boolean = false
) {
    val av = GolfAvatars.byId(avatarId)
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
                    Brush.linearGradient(
                        listOf(av.color.copy(alpha = 0.85f), av.trailColor.copy(alpha = 0.95f), av.color)
                    )
                )
                .border(
                    width = borderWidth,
                    brush = Brush.linearGradient(
                        listOf(Color.White.copy(alpha = 0.92f), av.color, av.trailColor)
                    ),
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
            // 柔和顶部玻璃釉面反光，强化高级潮玩收藏卡质感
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

        if (showCrown || expression == PetExpression.HAPPY && size >= 52.dp) {
            Text(
                text = if (showCrown) "👑" else "✨",
                fontSize = (size.value * 0.24f).coerceIn(12f, 24f).sp,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(1.dp)
            )
        }
    }
}

/**
 * 为 4K 60fps 球场 Canvas 预解码并预裁切好的圆形 3D 人物晶球位图缓存，
 * 渲染每帧零 GC 分配，确保海信 Android 11 电视丝滑满帧。
 */
class GolfAvatarBitmapCache(context: Context) {
    private val circleBitmaps: Array<Bitmap?> = Array(GolfAvatars.all.size) { idx ->
        runCatching {
            val av = GolfAvatars.all[idx]
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 } // 800 -> 200px 清晰且省内存
            val raw = BitmapFactory.decodeResource(context.resources, av.drawableRes, opts)
                ?: return@runCatching null
            val outSize = 192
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
        val idx = ((avatarId % circleBitmaps.size) + circleBitmaps.size) % circleBitmaps.size
        return circleBitmaps[idx]
    }
}

/**
 * 4K 球场上的高级 3D 人物水晶徽章球渲染器：
 * - 居中显示预裁切的电影级 3D 人物头像；
 * - 叠加球面玻璃光泽高光、主题色金属描边外环；
 * - 蓄力火焰光环、高速彗星光晕、被撞晕眩旋转金星、进洞金色星芒实时联动！
 */
fun DrawScope.drawDesignerAvatarBall(
    avatarId: Int,
    bitmapCache: GolfAvatarBitmapCache,
    bitmapPaint: Paint,
    dstRect: RectF,
    center: Offset,
    radius: Float,
    expression: PetExpression,
    elapsedSec: Float
) {
    val av = GolfAvatars.byId(avatarId)
    val cx = center.x
    val cy = center.y
    val r = radius

    // 1. 状态氛围外光环（蓄力燃烧 / 高速流光 / 进洞星辉）
    when (expression) {
        PetExpression.CHARGING -> {
            val pulse = 1.28f + sin(elapsedSec * 12f) * 0.08f
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0x99FDE047), Color(0x44FB923C), Color.Transparent),
                    center = center,
                    radius = r * pulse
                ),
                radius = r * pulse,
                center = center
            )
        }
        PetExpression.EXCITED -> {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(av.trailColor.copy(alpha = 0.72f), Color.Transparent),
                    center = center,
                    radius = r * 1.32f
                ),
                radius = r * 1.32f,
                center = center
            )
        }
        PetExpression.HAPPY -> {
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(Color(0xAAFDE047), Color.Transparent),
                    center = center,
                    radius = r * 1.45f
                ),
                radius = r * 1.45f,
                center = center
            )
        }
        else -> Unit
    }

    // 2. 底座白金内托 + 3D 人物高清圆形肖像
    drawCircle(color = Color(0xFF0F172A), radius = r, center = center)
    val bmp = bitmapCache.get(avatarId)
    if (bmp != null && !bmp.isRecycled) {
        drawIntoCanvas { canvas ->
            dstRect.set(cx - r * 0.94f, cy - r * 0.94f, cx + r * 0.94f, cy + r * 0.94f)
            canvas.nativeCanvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }
    } else {
        drawCircle(color = av.color, radius = r * 0.92f, center = center)
    }

    // 3. 水晶球顶部通透反光月牙 + 底部暗部立体弧影
    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(Color(0x4CFFFFFF), Color.Transparent),
            center = Offset(cx - r * 0.34f, cy - r * 0.38f),
            radius = r * 0.72f
        ),
        radius = r * 0.92f,
        center = center
    )

    // 4. 双层金属质感外框（白金内高光 + 主题色外环）
    drawCircle(
        color = Color(0xE6FFFFFF),
        radius = r * 0.95f,
        center = center,
        style = Stroke(width = (r * 0.10f).coerceAtLeast(1.5f))
    )
    drawCircle(
        color = av.color,
        radius = r * 1.03f,
        center = center,
        style = Stroke(width = (r * 0.14f).coerceAtLeast(2.2f))
    )

    // 5. 被撞/落水晕眩特效：三颗围绕头顶飞旋的卡通金星 + 晕眩环
    if (expression == PetExpression.DIZZY) {
        val orbitR = r * 1.18f
        drawArc(
            color = Color(0xCCFDE047),
            startAngle = (elapsedSec * 280f) % 360f,
            sweepAngle = 220f,
            useCenter = false,
            topLeft = Offset(cx - orbitR, cy - orbitR * 0.52f - r * 0.65f),
            size = Size(orbitR * 2f, orbitR * 0.72f),
            style = Stroke(width = (r * 0.11f).coerceAtLeast(2f), cap = StrokeCap.Round)
        )
        for (k in 0..2) {
            val ang = elapsedSec * 6.5f + k * (2f * PI.toFloat() / 3f)
            val sx = cx + cos(ang) * orbitR
            val sy = cy - r * 0.62f + sin(ang) * (r * 0.36f)
            drawCircle(color = Color(0xFFFDE047), radius = (r * 0.19f).coerceAtLeast(3.5f), center = Offset(sx, sy))
            drawCircle(color = Color.White, radius = (r * 0.09f).coerceAtLeast(1.8f), center = Offset(sx, sy))
        }
    }
}
