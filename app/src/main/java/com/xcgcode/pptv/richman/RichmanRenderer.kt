package com.xcgcode.pptv.richman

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
import kotlin.math.sin

@Composable
fun RichmanAvatarPortrait(
    avatarId: Int,
    size: Dp,
    modifier: Modifier = Modifier,
    roundedCard: Boolean = false,
    showCrown: Boolean = false
) {
    val av = RichmanAvatars.byId(avatarId)
    val shape = if (roundedCard) RoundedCornerShape((size.value * 0.24f).dp) else CircleShape
    val bw = if (size >= 60.dp) 2.5.dp else 1.8.dp
    Box(contentAlignment = Alignment.Center, modifier = modifier.size(size)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(shape)
                .background(Brush.linearGradient(listOf(av.color, av.accent, av.color)))
                .border(bw, Brush.linearGradient(listOf(Color.White, av.color)), shape)
                .padding(bw)
        ) {
            Image(
                painter = painterResource(id = av.drawableRes),
                contentDescription = av.label,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(shape)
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

class RichmanAvatarBitmapCache(context: Context) {
    private val bitmaps: Array<Bitmap?> = Array(RichmanAvatars.all.size) { idx ->
        runCatching {
            val av = RichmanAvatars.all[idx]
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

    fun get(avatarId: Int): Bitmap? = bitmaps[((avatarId % bitmaps.size) + bitmaps.size) % bitmaps.size]
}

/**
 * 在已被买下的地产格上渲染 2.5D 拔地而起的建筑（空地徽标 -> 精品小屋 -> 豪华别墅 -> 五星鎏金摩天楼）！
 */
fun DrawScope.drawPropertyOwnershipAndBuilding(
    tile: BoardTileDef,
    state: TileRuntimeState,
    owner: RichmanPlayerState,
    isMonopoly: Boolean,
    wx: (Float) -> Float,
    wy: (Float) -> Float,
    ws: (Float) -> Float,
    elapsedSec: Float
) {
    val left = wx(tile.x - tile.w * 0.5f)
    val top = wy(tile.y - tile.h * 0.5f)
    val w = ws(tile.w)
    val h = ws(tile.h)
    val ownerColor = owner.avatar.color

    // 地产专属归属霓虹描边（凑齐同色垄断后闪耀流光金边！）
    drawRoundRect(
        color = if (isMonopoly) Color(0xFFFDE047) else ownerColor,
        topLeft = Offset(left + ws(1.5f), top + ws(1.5f)),
        size = Size(w - ws(3f), h - ws(3f)),
        cornerRadius = CornerRadius(ws(13f), ws(13f)),
        style = Stroke(width = ws(if (isMonopoly) 4.5f else 3.5f))
    )

    // 左上角归属小彩旗圆章
    drawCircle(color = ownerColor, radius = ws(10.5f), center = Offset(left + ws(15f), top + ws(14f)))
    drawCircle(color = Color.White, radius = ws(10.5f), center = Offset(left + ws(15f), top + ws(14f)), style = Stroke(width = ws(1.5f)))

    // 右上角拔地而起的 2.5D 立体建筑（Lv1 小屋 / Lv2 别墅 / Lv3 五星摩天楼）
    val bx = wx(tile.x + tile.w * 0.28f)
    val by = wy(tile.y - tile.h * 0.26f)
    when (state.level) {
        1 -> {
            // 精品小屋：双坡屋顶 + 暖灯窗户
            drawRect(Color(0x55000000), Offset(bx - ws(11f), by - ws(6f)), Size(ws(24f), ws(18f)))
            drawRect(Color(0xFFFFFBEB), Offset(bx - ws(13f), by - ws(8f)), Size(ws(22f), ws(16f)))
            val roof = Path().apply {
                moveTo(bx - ws(16f), by - ws(7f))
                lineTo(bx - ws(2f), by - ws(19f))
                lineTo(bx + ws(12f), by - ws(7f))
                close()
            }
            drawPath(roof, ownerColor)
            drawRect(Color(0xFFFACC15), Offset(bx - ws(6f), by - ws(3f)), Size(ws(8f), ws(7f)))
        }
        2 -> {
            // 豪华双层别墅
            drawRect(Color(0x55000000), Offset(bx - ws(14f), by - ws(14f)), Size(ws(30f), ws(26f)))
            drawRect(Color(0xFFFFF7ED), Offset(bx - ws(16f), by - ws(16f)), Size(ws(28f), ws(24f)))
            drawRect(ownerColor, Offset(bx - ws(18f), by - ws(20f)), Size(ws(32f), ws(6f)))
            for (row in 0..1) {
                for (col in 0..1) {
                    drawRect(
                        Color(0xFFFDE047),
                        Offset(bx - ws(11f) + col * ws(12f), by - ws(12f) + row * ws(9f)),
                        Size(ws(7f), ws(5.5f))
                    )
                }
            }
        }
        3 -> {
            // 五星地标鎏金摩天楼（带闪烁星冠！）
            val shimmer = 0.85f + sin(elapsedSec * 5f + tile.index) * 0.15f
            drawRect(Color(0x66000000), Offset(bx - ws(13f), by - ws(26f)), Size(ws(28f), ws(38f)))
            drawRoundRect(
                brush = Brush.verticalGradient(listOf(Color(0xFFFDE047), ownerColor, Color(0xFF78350F))),
                topLeft = Offset(bx - ws(15f), by - ws(28f)),
                size = Size(ws(26f), ws(36f)),
                cornerRadius = CornerRadius(ws(4f), ws(4f))
            )
            // 摩天楼高耸尖顶
            drawLine(
                Color(0xFFFFFBEB),
                Offset(bx - ws(2f), by - ws(28f)),
                Offset(bx - ws(2f), by - ws(37f)),
                strokeWidth = ws(2.6f)
            )
            drawCircle(Color(0xFFFDE047).copy(alpha = shimmer), ws(4.2f), Offset(bx - ws(2f), by - ws(38f)))
            for (row in 0..3) {
                drawRect(Color(0xEEFFFBEB), Offset(bx - ws(10f), by - ws(23f) + row * ws(7f)), Size(ws(6f), ws(4f)))
                drawRect(Color(0xEEFFFBEB), Offset(bx + ws(1f), by - ws(23f) + row * ws(7f)), Size(ws(6f), ws(4f)))
            }
        }
    }
}

/**
 * 绘制在 4K 棋盘上蹦跳行走的 3D 潮流人物立绘棋子！
 */
fun DrawScope.drawRichmanPawn(
    player: RichmanPlayerState,
    center: Offset,
    isActive: Boolean,
    scale: Float,
    elapsedSec: Float,
    bitmapCache: RichmanAvatarBitmapCache,
    bitmapPaint: Paint,
    dstRect: RectF
) {
    val av = player.avatar
    val r = 22f * scale
    val jumpY = player.jumpOffsetY * scale
    val headCenter = Offset(center.x, center.y - jumpY)

    // 1. 当前行动玩家黄金聚光呼吸光环
    if (isActive && !player.bankrupt) {
        val haloR = (30f + sin(elapsedSec * 5.5f) * 4f) * scale
        drawCircle(
            brush = Brush.radialGradient(listOf(Color(0x88FDE047), Color.Transparent), center = center, radius = haloR * 1.4f),
            radius = haloR * 1.4f,
            center = center
        )
        drawCircle(color = Color(0xFFFDE047), radius = haloR, center = center, style = Stroke(width = 3.2f * scale))
    }

    // 2. 地面棋子阴影（跳跃越高阴影越柔和）
    val shadowScale = (1f - (player.jumpOffsetY / 70f)).coerceIn(0.6f, 1f)
    drawOval(
        color = Color(0x70000000),
        topLeft = Offset(center.x - r * 0.95f * shadowScale, center.y + r * 0.45f),
        size = Size(r * 1.9f * shadowScale, r * 0.72f * shadowScale)
    )

    // 3. 棋子金属底座 + 高清 3D 人物肖像
    drawCircle(color = Color(0xFF0F172A), radius = r + 2.5f * scale, center = headCenter)
    val bmp = bitmapCache.get(player.avatarId)
    if (bmp != null && !bmp.isRecycled) {
        drawIntoCanvas { canvas ->
            dstRect.set(headCenter.x - r, headCenter.y - r, headCenter.x + r, headCenter.y + r)
            canvas.nativeCanvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        }
    } else {
        drawCircle(color = av.color, radius = r, center = headCenter)
    }

    drawCircle(color = Color.White, radius = r, center = headCenter, style = Stroke(width = 2.2f * scale))
    drawCircle(color = av.color, radius = r + 2.4f * scale, center = headCenter, style = Stroke(width = 2.8f * scale))

    // 4. 免费金盾保护光圈
    if (player.freePassActive) {
        drawCircle(
            color = Color(0xCC34D399),
            radius = r + 6.5f * scale,
            center = headCenter,
            style = Stroke(width = 2.6f * scale)
        )
    }
}

/**
 * 棋盘中央 3D 象牙质感旋转大骰子。
 */
fun DrawScope.draw3DDice(
    center: Offset,
    faceValue: Int,
    rollingProgress: Float,
    scale: Float
) {
    val sizePx = 84f * scale
    val half = sizePx * 0.5f
    val rotDeg = if (rollingProgress in 0.01f..0.99f) rollingProgress * 540f else 0f
    val bounce = if (rollingProgress in 0.01f..0.99f) sin(rollingProgress * kotlin.math.PI.toFloat() * 3f) * 14f * scale else 0f
    val c = Offset(center.x, center.y - kotlin.math.abs(bounce))

    drawCircle(
        brush = Brush.radialGradient(listOf(Color(0x66FDE047), Color.Transparent), center = c, radius = sizePx * 1.15f),
        radius = sizePx * 1.15f,
        center = c
    )
    rotate(degrees = rotDeg, pivot = c) {
        // 阴影与骰体
        drawRoundRect(
            color = Color(0x88000000),
            topLeft = Offset(c.x - half + 5f * scale, c.y - half + 8f * scale),
            size = Size(sizePx, sizePx),
            cornerRadius = CornerRadius(18f * scale, 18f * scale)
        )
        drawRoundRect(
            brush = Brush.linearGradient(listOf(Color(0xFFFFFFFF), Color(0xFFF1F5F9), Color(0xFFE2E8F0))),
            topLeft = Offset(c.x - half, c.y - half),
            size = Size(sizePx, sizePx),
            cornerRadius = CornerRadius(18f * scale, 18f * scale)
        )
        drawRoundRect(
            color = Color(0xFFF59E0B),
            topLeft = Offset(c.x - half, c.y - half),
            size = Size(sizePx, sizePx),
            cornerRadius = CornerRadius(18f * scale, 18f * scale),
            style = Stroke(width = 3.2f * scale)
        )

        val d = 21f * scale
        val pips: List<Offset> = when (faceValue.coerceIn(1, 6)) {
            1 -> listOf(Offset(0f, 0f))
            2 -> listOf(Offset(-d, -d), Offset(d, d))
            3 -> listOf(Offset(-d, -d), Offset(0f, 0f), Offset(d, d))
            4 -> listOf(Offset(-d, -d), Offset(d, -d), Offset(-d, d), Offset(d, d))
            5 -> listOf(Offset(-d, -d), Offset(d, -d), Offset(0f, 0f), Offset(-d, d), Offset(d, d))
            else -> listOf(Offset(-d, -d), Offset(d, -d), Offset(-d, 0f), Offset(d, 0f), Offset(-d, d), Offset(d, d))
        }
        val pipColor = if (faceValue == 1 || faceValue == 4) Color(0xFFDC2626) else Color(0xFF0F172A)
        val pipR = if (faceValue == 1) 11f * scale else 7.2f * scale
        for (p in pips) {
            drawCircle(color = pipColor, radius = pipR, center = Offset(c.x + p.x, c.y + p.y))
        }
    }
}
