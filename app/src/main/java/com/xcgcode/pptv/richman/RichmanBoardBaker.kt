package com.xcgcode.pptv.richman

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.ui.graphics.toArgb

/**
 * 4K 客厅大富翁离线精绘棋盘烘焙器（1600x900）：
 * 一次性绘制豪华胡桃木棋盘外框、中心江南西湖/环球名城立体画卷背景、28 格高对比度实体地产卡，
 * 沙发上 3 米外地标名、街区色条、价格与图标清晰锐利，且在海信电视上稳跑 60fps！
 */
object RichmanBoardBaker {

    fun bakeBoardBitmap(map: RichmanMapDef): Bitmap {
        val w = RichmanMaps.WORLD_W.toInt()
        val h = RichmanMaps.WORLD_H.toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)

        // 1. 奢华桌面底座（深胡桃木/夜空丝绒 + 暖金描边）
        p.shader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            intArrayOf(Color.parseColor("#181024"), Color.parseColor("#24152D"), Color.parseColor("#0D1524")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null

        // 外圈金色桌沿镶边
        val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.5f
            color = Color.argb(125, 251, 191, 36)
        }
        c.drawRoundRect(RectF(18f, 18f, w - 18f, h - 18f), 22f, 22f, rimPaint)

        // 2. 棋盘中央大型主题风景画卷（位于外圈 28 格之内：[184..1416] x [170..730]）
        val centerRect = RectF(184f, 170f, 1416f, 730f)
        drawCenterScenicArt(c, map, centerRect)

        // 3. 逐一绘制 28 格豪华实体地产格
        for (tile in map.tiles) {
            drawBoardTile(c, tile)
        }

        return bmp
    }

    private fun drawCenterScenicArt(c: Canvas, map: RichmanMapDef, rect: RectF) {
        c.save()
        val clipPath = Path().apply { addRoundRect(rect, 22f, 22f, Path.Direction.CW) }
        c.clipPath(clipPath)

        val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        if (map.id == 0) {
            // 地图 0：杭州江南西湖锦绣画卷（青绿山水 + 柔金晚霞 + 西湖三潭印月剪影 + 钱塘江弧线）
            bg.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(Color.parseColor("#0B2A38"), Color.parseColor("#0F3B46"), Color.parseColor("#1B2845")),
                null, Shader.TileMode.CLAMP
            )
            c.drawRect(rect, bg)
            bg.shader = null

            // 西湖晚霞暖金柔光
            val sun = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(rect.centerX(), rect.top + 110f, 540f, Color.argb(82, 251, 191, 36), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
            c.drawRect(rect, sun)

            // 远山青黛叠嶂
            val hill1 = Path().apply {
                moveTo(rect.left, rect.bottom)
                lineTo(rect.left, rect.top + 280f)
                cubicTo(rect.left + 280f, rect.top + 140f, rect.left + 540f, rect.top + 290f, rect.centerX() + 120f, rect.top + 200f)
                cubicTo(rect.centerX() + 340f, rect.top + 130f, rect.right - 140f, rect.top + 250f, rect.right, rect.top + 220f)
                lineTo(rect.right, rect.bottom)
                close()
            }
            val hillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(95, 16, 185, 129) }
            c.drawPath(hill1, hillPaint)

            // 柔美西湖翡翠水面 + 优雅苏堤弯桥
            val water = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(rect.centerX(), rect.centerY() + 90f, 520f, Color.argb(120, 45, 212, 191), Color.argb(40, 14, 116, 144), Shader.TileMode.CLAMP)
            }
            c.drawOval(RectF(rect.left + 120f, rect.top + 240f, rect.right - 120f, rect.bottom + 120f), water)

            // 雷峰塔剪影点缀（左上远山巅）
            val pagodaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(85, 253, 224, 71) }
            val px = rect.left + 195f
            val py = rect.top + 195f
            for (tier in 0..3) {
                val tw = 34f - tier * 6f
                c.drawRect(px - tw * 0.5f, py - tier * 14f, px + tw * 0.5f, py - tier * 14f + 9f, pagodaPaint)
            }
            // 三潭印月三座小石灯剪影
            for (dx in listOf(-46f, 0f, 46f)) {
                c.drawCircle(rect.right - 185f + dx, rect.bottom - 95f, 6f, pagodaPaint)
                c.drawRect(rect.right - 188f + dx, rect.bottom - 90f, rect.right - 182f + dx, rect.bottom - 76f, pagodaPaint)
            }
        } else {
            // 地图 1：环球名城午夜蓝金航图（深邃蓝宝石海洋 + 金色洲际航线弧）
            bg.shader = LinearGradient(
                rect.left, rect.top, rect.right, rect.bottom,
                intArrayOf(Color.parseColor("#0B1633"), Color.parseColor("#172554"), Color.parseColor("#1E1B4B")),
                null, Shader.TileMode.CLAMP
            )
            c.drawRect(rect, bg)
            bg.shader = null

            val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(rect.centerX(), rect.centerY(), 560f, Color.argb(65, 56, 189, 248), Color.TRANSPARENT, Shader.TileMode.CLAMP)
            }
            c.drawRect(rect, glow)

            // 经纬航图网格
            val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(28, 251, 191, 36)
                strokeWidth = 1.4f
            }
            var gx = rect.left + 80f
            while (gx < rect.right) {
                c.drawLine(gx, rect.top, gx, rect.bottom, grid)
                gx += 90f
            }
            var gy = rect.top + 70f
            while (gy < rect.bottom) {
                c.drawLine(rect.left, gy, rect.right, gy, grid)
                gy += 90f
            }

            // 金色洲际航线虚线弧
            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.5f
                color = Color.argb(120, 253, 224, 71)
                pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
            }
            val flight1 = Path().apply {
                moveTo(rect.left + 90f, rect.bottom - 90f)
                quadTo(rect.centerX(), rect.top + 40f, rect.right - 90f, rect.bottom - 110f)
            }
            c.drawPath(flight1, arcPaint)
            val flight2 = Path().apply {
                moveTo(rect.left + 120f, rect.top + 130f)
                quadTo(rect.centerX(), rect.bottom - 20f, rect.right - 120f, rect.top + 110f)
            }
            c.drawPath(flight2, arcPaint)
        }

        // 中央典雅装饰底纹水印与金框内线
        val innerBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f
            color = Color.argb(95, 253, 224, 71)
        }
        c.drawRoundRect(
            RectF(rect.left + 8f, rect.top + 8f, rect.right - 8f, rect.bottom - 8f),
            18f, 18f, innerBorder
        )
        c.restore()
    }

    private fun drawBoardTile(c: Canvas, tile: BoardTileDef) {
        val left = tile.x - tile.w * 0.5f
        val top = tile.y - tile.h * 0.5f
        val right = tile.x + tile.w * 0.5f
        val bottom = tile.y + tile.h * 0.5f
        val rect = RectF(left, top, right, bottom)
        val accentArgb = tile.districtColor.toArgb()

        // 1. 立体卡片阴影
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(115, 0, 0, 0) }
        c.drawRoundRect(RectF(left + 3f, top + 5f, right + 3f, bottom + 5f), 14f, 14f, shadowPaint)

        // 2. 卡片主体底色（地产格使用明亮象牙暖白底提高 4K 辨识度，功能格使用炫彩深宝石底）
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (tile.kind == TileKind.LAND) {
            cardPaint.shader = LinearGradient(
                left, top, left, bottom,
                intArrayOf(Color.parseColor("#FFFDF7"), Color.parseColor("#F1F5F9")),
                null, Shader.TileMode.CLAMP
            )
        } else {
            cardPaint.shader = LinearGradient(
                left, top, right, bottom,
                intArrayOf(Color.parseColor("#1E1B3A"), Color.parseColor("#0F172A")),
                null, Shader.TileMode.CLAMP
            )
        }
        c.drawRoundRect(rect, 14f, 14f, cardPaint)
        cardPaint.shader = null

        // 3. 顶部街区色条 / 功能格高亮彩框
        if (tile.kind == TileKind.LAND) {
            c.save()
            val clip = Path().apply { addRoundRect(rect, 14f, 14f, Path.Direction.CW) }
            c.clipPath(clip)
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
            c.drawRect(left, top, right, top + 28f, barPaint)
            // 顶部细微玻璃高光
            val gloss = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(65, 255, 255, 255) }
            c.drawRect(left, top, right, top + 10f, gloss)
            c.restore()
        } else {
            val glowBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3.2f
                color = accentArgb
            }
            c.drawRoundRect(RectF(left + 1.6f, top + 1.6f, right - 1.6f, bottom - 1.6f), 13f, 13f, glowBorder)
        }

        // 精致外轮廓
        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.6f
            color = if (tile.kind == TileKind.LAND) Color.argb(120, 148, 163, 184) else Color.argb(140, 255, 255, 255)
        }
        c.drawRoundRect(rect, 14f, 14f, borderPaint)

        // 4. 绘制高清图标、地标名、价格/功能提示
        val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = if (tile.kind == TileKind.LAND) 30f else 36f
        }
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 20f
            color = if (tile.kind == TileKind.LAND) Color.parseColor("#0F172A") else Color.WHITE
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = 15.5f
            color = if (tile.kind == TileKind.LAND) Color.parseColor("#B45309") else Color.parseColor("#FDE68A")
        }

        if (tile.kind == TileKind.LAND) {
            c.drawText(tile.icon, tile.x, top + 64f, iconPaint)
            c.drawText(tile.name, tile.x, top + 95f, titlePaint)
            c.drawText("¥${tile.basePrice}", tile.x, bottom - 14f, subPaint)
        } else {
            c.drawText(tile.icon, tile.x, top + 54f, iconPaint)
            c.drawText(tile.name, tile.x, top + 90f, titlePaint)
            val hint = when (tile.kind) {
                TileKind.START -> "经过领 ¥2000"
                TileKind.CHANCE -> "随机大事件"
                TileKind.CARD_SHOP -> "抽阴间道具"
                TileKind.TAX -> "缴税 ¥1500"
                TileKind.AIRPORT -> "飞往任意格"
                TileKind.JAIL -> "停赛一回合"
                TileKind.BONUS -> "狂领 ¥2200"
                else -> ""
            }
            c.drawText(hint, tile.x, bottom - 15f, subPaint)
        }
    }
}
