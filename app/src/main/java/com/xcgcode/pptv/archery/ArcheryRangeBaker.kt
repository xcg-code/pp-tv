package com.xcgcode.pptv.archery

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * 4K 第一人称景深射箭靶场离线烘焙器（1600×900）：
 * 根据 4 种赛制自动切换 3 大高清电影级主题场景——
 * 1) 阳光奥运草坪靶场（第1/4轮与加赛）
 * 2) 晚霞京都樱花靶院（第2轮移动侧风靶）
 * 3) 霓虹嘉年华欢乐游园场（第3轮气球/金苹果/小鸭/炸弹狂欢）
 */
object ArcheryRangeBaker {

    fun bakeBackdrop(roundType: ArcheryRoundType): Bitmap {
        val w = ArcherySnapshot.WORLD_W.toInt()
        val h = ArcherySnapshot.WORLD_H.toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)

        when {
            roundType.isCarnival -> drawCarnivalRange(c, w.toFloat(), h.toFloat())
            roundType == ArcheryRoundType.MOVING_SAKURA -> drawSakuraRange(c, w.toFloat(), h.toFloat())
            else -> drawOlympicRange(c, w.toFloat(), h.toFloat(), isFinal = roundType == ArcheryRoundType.FINAL_SHOWDOWN || roundType == ArcheryRoundType.SUDDEN_DEATH)
        }
        return bmp
    }

    private fun drawOlympicRange(c: Canvas, w: Float, h: Float, isFinal: Boolean) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizonY = h * 0.56f

        // 1. 晴空 / 黄金决胜落日天空
        p.shader = LinearGradient(
            0f, 0f, 0f, horizonY,
            if (isFinal) intArrayOf(Color.parseColor("#1D1B4B"), Color.parseColor("#7C2D12"), Color.parseColor("#F59E0B"))
            else intArrayOf(Color.parseColor("#0EA5E9"), Color.parseColor("#38BDF8"), Color.parseColor("#E0F2FE")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, horizonY, p)
        p.shader = null

        // 太阳光晕
        val sunX = if (isFinal) w * 0.50f else w * 0.78f
        val sunY = if (isFinal) h * 0.30f else h * 0.19f
        p.shader = RadialGradient(
            sunX, sunY, if (isFinal) 340f else 260f,
            if (isFinal) Color.argb(175, 253, 224, 71) else Color.argb(180, 255, 251, 235),
            Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        c.drawCircle(sunX, sunY, if (isFinal) 340f else 260f, p)
        p.shader = null

        // 柔白云朵
        val cloudPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isFinal) Color.argb(65, 254, 215, 170) else Color.argb(165, 255, 255, 255)
        }
        drawCloud(c, 220f, 128f, 1.0f, cloudPaint)
        drawCloud(c, 580f, 96f, 0.85f, cloudPaint)
        drawCloud(c, 1180f, 140f, 1.1f, cloudPaint)

        // 2. 远景连绵雪山/青黛山脉
        val farMountain = Path().apply {
            moveTo(0f, horizonY)
            lineTo(0f, horizonY - 120f)
            lineTo(240f, horizonY - 220f)
            lineTo(480f, horizonY - 140f)
            lineTo(790f, horizonY - 255f)
            lineTo(1060f, horizonY - 150f)
            lineTo(1350f, horizonY - 230f)
            lineTo(w, horizonY - 135f)
            lineTo(w, horizonY)
            close()
        }
        p.color = if (isFinal) Color.parseColor("#3B2448") else Color.parseColor("#5B8FB9")
        c.drawPath(farMountain, p)

        // 近景翠绿松林轮廓
        val trees = Path().apply {
            moveTo(0f, horizonY)
            lineTo(0f, horizonY - 58f)
            var tx = 0f
            var i = 0
            while (tx < w + 80f) {
                val peak = if (i % 2 == 0) 76f else 48f
                lineTo(tx + 40f, horizonY - peak)
                lineTo(tx + 80f, horizonY - 32f)
                tx += 80f
                i++
            }
            lineTo(w, horizonY)
            close()
        }
        p.color = if (isFinal) Color.parseColor("#133A2E") else Color.parseColor("#166534")
        c.drawPath(trees, p)

        // 3. 纵深透视草坪靶道（条纹割草质感 + 距离标线）
        p.shader = LinearGradient(
            0f, horizonY, 0f, h,
            if (isFinal) intArrayOf(Color.parseColor("#14532D"), Color.parseColor("#15803D"), Color.parseColor("#064E3B"))
            else intArrayOf(Color.parseColor("#22C55E"), Color.parseColor("#16A34A"), Color.parseColor("#15803D")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, horizonY, w, h, p)
        p.shader = null

        // 透视修剪草坪明暗条纹
        val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(30, 255, 255, 255) }
        for (band in 0..5) {
            val yTop = horizonY + band * 68f
            val bandH = 26f + band * 6f
            c.drawRect(0f, yTop, w, yTop + bandH, stripePaint)
        }

        // 射道白色透视边线
        val lanePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 255, 255, 255)
            strokeWidth = 4f
        }
        c.drawLine(w * 0.28f, horizonY, w * 0.04f, h, lanePaint)
        c.drawLine(w * 0.72f, horizonY, w * 0.96f, h, lanePaint)

        // 靶场后方低矮白色体育围栏
        val fencePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isFinal) Color.argb(150, 253, 224, 71) else Color.argb(200, 248, 250, 252)
            strokeWidth = 3.5f
        }
        c.drawLine(0f, horizonY - 12f, w, horizonY - 12f, fencePaint)
        c.drawLine(0f, horizonY - 26f, w, horizonY - 26f, fencePaint)
        var fx = 40f
        while (fx < w) {
            c.drawLine(fx, horizonY - 30f, fx, horizonY, fencePaint)
            fx += 75f
        }
    }

    private fun drawSakuraRange(c: Canvas, w: Float, h: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val horizonY = h * 0.56f

        // 浪漫樱花粉紫黄昏天空
        p.shader = LinearGradient(
            0f, 0f, 0f, horizonY,
            intArrayOf(Color.parseColor("#311B4F"), Color.parseColor("#9D174D"), Color.parseColor("#FDBA74")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, horizonY, p)
        p.shader = null

        // 柔和夕阳圆盘
        p.shader = RadialGradient(w * 0.5f, horizonY - 60f, 290f, Color.argb(170, 254, 240, 138), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawCircle(w * 0.5f, horizonY - 60f, 290f, p)
        p.shader = null

        // 远山与和风庭院屋檐剪影
        val mountain = Path().apply {
            moveTo(0f, horizonY)
            lineTo(0f, horizonY - 110f)
            cubicTo(360f, horizonY - 210f, 680f, horizonY - 90f, 980f, horizonY - 190f)
            cubicTo(1240f, horizonY - 240f, 1460f, horizonY - 120f, w, horizonY - 140f)
            lineTo(w, horizonY)
            close()
        }
        p.color = Color.parseColor("#4A1D4B")
        c.drawPath(mountain, p)

        // 庭院青石板 + 绿苔草地
        p.shader = LinearGradient(
            0f, horizonY, 0f, h,
            intArrayOf(Color.parseColor("#1E3A2F"), Color.parseColor("#14532D"), Color.parseColor("#0B2A22")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, horizonY, w, h, p)
        p.shader = null

        // 移动靶专属胡桃木轨道横梁（清晰展示第 2 轮轨道！）
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#5C2D16") }
        c.drawRoundRect(RectF(260f, horizonY + 18f, w - 260f, horizonY + 40f), 8f, 8f, railPaint)
        val steelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CBD5E1") }
        c.drawRect(275f, horizonY + 23f, w - 275f, horizonY + 28f, steelPaint)

        // 左右两侧垂落的樱花枝簇框景
        drawSakuraCluster(c, 90f, 55f, 1.15f)
        drawSakuraCluster(c, 225f, 28f, 0.85f)
        drawSakuraCluster(c, w - 95f, 60f, 1.15f)
        drawSakuraCluster(c, w - 235f, 30f, 0.85f)
    }

    private fun drawCarnivalRange(c: Canvas, w: Float, h: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val stageY = h * 0.64f

        // 梦幻游乐园星空幕布
        p.shader = LinearGradient(
            0f, 0f, 0f, stageY,
            intArrayOf(Color.parseColor("#0F172A"), Color.parseColor("#31104F"), Color.parseColor("#581C87")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, stageY, p)
        p.shader = null

        // 顶部两道温暖舞台探照灯光束
        val beam = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(w * 0.5f, h * 0.42f, 560f, Color.argb(95, 253, 224, 71), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, w, stageY, beam)

        // 游园会木质射击摊台面 + 红白条纹幕边
        p.shader = LinearGradient(
            0f, stageY, 0f, h,
            intArrayOf(Color.parseColor("#78350F"), Color.parseColor("#451A03"), Color.parseColor("#271005")),
            null, Shader.TileMode.CLAMP
        )
        c.drawRect(0f, stageY, w, h, p)
        p.shader = null

        // 嘉年华木摊台面高光边
        p.color = Color.parseColor("#D97706")
        c.drawRect(0f, stageY, w, stageY + 12f, p)

        // 顶部彩色三角彩旗拉花
        val flagColors = intArrayOf(
            Color.parseColor("#F43F5E"),
            Color.parseColor("#F59E0B"),
            Color.parseColor("#10B981"),
            Color.parseColor("#38BDF8"),
            Color.parseColor("#A855F7")
        )
        val rope = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(190, 254, 240, 138)
            strokeWidth = 3f
            style = Paint.Style.STROKE
        }
        val ropePath = Path().apply {
            moveTo(0f, 46f)
            quadTo(w * 0.5f, 128f, w, 46f)
        }
        c.drawPath(ropePath, rope)

        val flagPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in 0..17) {
            val t = (i + 0.5f) / 18f
            val x = w * t
            val y = 46f + 4f * t * (1f - t) * (128f - 46f)
            flagPaint.color = flagColors[i % flagColors.size]
            val tri = Path().apply {
                moveTo(x - 24f, y)
                lineTo(x + 24f, y)
                lineTo(x, y + 44f)
                close()
            }
            c.drawPath(tri, flagPaint)
        }
    }

    private fun drawCloud(c: Canvas, cx: Float, cy: Float, s: Float, paint: Paint) {
        c.drawCircle(cx, cy, 42f * s, paint)
        c.drawCircle(cx - 38f * s, cy + 12f * s, 30f * s, paint)
        c.drawCircle(cx + 42f * s, cy + 10f * s, 32f * s, paint)
        c.drawRoundRect(RectF(cx - 58f * s, cy + 6f * s, cx + 62f * s, cy + 40f * s), 18f * s, 18f * s, paint)
    }

    private fun drawSakuraCluster(c: Canvas, cx: Float, cy: Float, s: Float) {
        val p1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(215, 244, 114, 182) }
        val p2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(225, 251, 207, 232) }
        c.drawCircle(cx - 40f * s, cy + 12f * s, 52f * s, p1)
        c.drawCircle(cx + 28f * s, cy - 8f * s, 46f * s, p1)
        c.drawCircle(cx, cy + 28f * s, 44f * s, p2)
        c.drawCircle(cx - 18f * s, cy - 16f * s, 36f * s, p2)
    }
}
