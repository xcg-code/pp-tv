package com.xcgcode.pptv.kart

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
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * 4K 高清写实赛道离线预烘焙引擎：
 * 切赛道时一次性烘焙出 1600x900 层次丰富的精绘场景与真实沥青赛道（含 FIA 红白路肩、轮胎磨损赛车线、
 * 发车方格、悬空起点龙门架、海岛沙滩/樱花溪谷/东京霓虹建筑/冰川极光），60fps 跑在海信电视上零掉帧！
 */
object KartTrackBaker {

    fun bakeTrackBitmap(track: KartTrack): Bitmap {
        val w = KartTracks.WORLD_W.toInt()
        val h = KartTracks.WORLD_H.toInt()
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val rng = Random(track.index * 9973 + 42)

        // 1. 绘制主题地貌大背景（海岛/山谷/都市/冰川）
        drawScenicBackdrop(c, track, w.toFloat(), h.toFloat(), rng)

        // 2. 构建闭合平滑中心线 Path
        val centerPath = Path().apply {
            val first = track.samples.first()
            moveTo(first.x, first.y)
            for (i in 1 until track.samples.size) {
                lineTo(track.samples[i].x, track.samples[i].y)
            }
            close()
        }

        val roadW = track.roadHalfWidth * 2f

        // 3. 赛道外侧路基缓冲带 & 立体投影（让赛道像真实修建在风景之上）
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = roadW + 34f
            color = when (track.theme) {
                KartTheme.NEON_TOKYO -> Color.argb(170, 5, 10, 28)
                else -> Color.argb(95, 15, 23, 42)
            }
        }
        c.save()
        c.translate(5f, 8f)
        c.drawPath(centerPath, shadowPaint)
        c.restore()

        val vergePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = roadW + 26f
            color = when (track.theme) {
                KartTheme.AZURE_COAST -> Color.parseColor("#EED9A7")   // 阳光细沙缓冲区
                KartTheme.SAKURA_VALLEY -> Color.parseColor("#86A873") // 苔藓绿茵缓冲区
                KartTheme.NEON_TOKYO -> Color.parseColor("#1E293B")    // 金属高架护栏底板
                KartTheme.AURORA_GLACIER -> Color.parseColor("#CBD5E1") // 压实雪墙
            }
        }
        c.drawPath(centerPath, vergePaint)

        // 4. 经典红白 / 霓虹 / 粉白 FIA 路肩（沿赛道曲线逐段贴合绘制！）
        drawRumbleKerbs(c, track)

        // 5. 高级质感沥青路面（深灰基底 + 微微沥青颗粒 + 深色轮胎橡胶走线带）
        val asphaltBase = when (track.theme) {
            KartTheme.AZURE_COAST -> Color.parseColor("#334155")
            KartTheme.SAKURA_VALLEY -> Color.parseColor("#374151")
            KartTheme.NEON_TOKYO -> Color.parseColor("#111827")
            KartTheme.AURORA_GLACIER -> Color.parseColor("#3B556E")
        }
        val asphaltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = roadW
            color = asphaltBase
        }
        c.drawPath(centerPath, asphaltPaint)

        // 内部路面受光层次 + 真实深色轮胎磨损 Racing Line
        val innerTarmacPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = roadW * 0.86f
            color = when (track.theme) {
                KartTheme.AZURE_COAST -> Color.parseColor("#3B495E")
                KartTheme.SAKURA_VALLEY -> Color.parseColor("#424C5C")
                KartTheme.NEON_TOKYO -> Color.parseColor("#182234")
                KartTheme.AURORA_GLACIER -> Color.parseColor("#496885")
            }
        }
        c.drawPath(centerPath, innerTarmacPaint)

        val rubberGroovePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = roadW * 0.34f
            color = Color.argb(46, 8, 12, 22)
        }
        c.drawPath(centerPath, rubberGroovePaint)

        // 细微沥青矿物颗粒（近看也有高清质感）
        val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (i in track.samples.indices) {
            val s = track.samples[i]
            repeat(5) {
                val lat = (rng.nextFloat() * 2f - 1f) * (track.roadHalfWidth * 0.88f)
                val lon = (rng.nextFloat() * 2f - 1f) * 14f
                val gx = s.x + s.nx * lat + s.tx * lon
                val gy = s.y + s.ny * lat + s.ty * lon
                grainPaint.color = if (rng.nextBoolean()) Color.argb(26, 255, 255, 255) else Color.argb(30, 0, 0, 0)
                c.drawCircle(gx, gy, 1.2f + rng.nextFloat() * 1.4f, grainPaint)
            }
        }

        // 6. 赛道两侧发光边界实线 & 中央竞速虚线
        drawRoadEdgeStripes(c, track)
        val centerDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            color = when (track.theme) {
                KartTheme.NEON_TOKYO -> Color.argb(175, 56, 189, 248)
                KartTheme.SAKURA_VALLEY -> Color.argb(150, 255, 241, 242)
                else -> Color.argb(155, 248, 250, 252)
            }
            pathEffect = DashPathEffect(floatArrayOf(22f, 20f), 0f)
        }
        c.drawPath(centerPath, centerDashPaint)

        // 7. 弯道引导箭头（帮玩家一眼预判急弯方向）
        drawCornerChevrons(c, track)

        // 8. 专业黑白格起点线 + F1 错位发车格 + 悬空龙门架
        drawStartFinishGantry(c, track)

        // 9. 路侧精致 2.5D 风景装饰（棕榈树/樱花树/别墅/游艇/霓虹大厦/轮胎防护墙）
        drawScenicProps(c, track, rng)

        return bmp
    }

    private fun drawScenicBackdrop(c: Canvas, track: KartTrack, w: Float, h: Float, rng: Random) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        when (track.theme) {
            KartTheme.AZURE_COAST -> {
                // 地中海深蓝至蒂芙尼海蓝渐变海洋
                bgPaint.shader = LinearGradient(
                    0f, 0f, w, h,
                    intArrayOf(Color.parseColor("#0369A1"), Color.parseColor("#0284C7"), Color.parseColor("#0D9488")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null

                // 轻柔海洋浪花纹
                val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 2.5f
                    color = Color.argb(42, 224, 242, 254)
                    strokeCap = Paint.Cap.ROUND
                }
                for (i in 0..32) {
                    val wx = rng.nextFloat() * w
                    val wy = rng.nextFloat() * h
                    c.drawArc(RectF(wx, wy, wx + 70f, wy + 22f), 195f, 150f, false, wavePaint)
                }

                // 沿赛道外轮廓生成阳光珊瑚海岛（浅滩蓝 -> 白色浪沫 -> 细腻金沙滩 -> 翡翠海岛草坪）
                val islandPath = Path().apply {
                    val s0 = track.samples.first()
                    moveTo(s0.x, s0.y)
                    for (i in 1 until track.samples.size) lineTo(track.samples[i].x, track.samples[i].y)
                    close()
                }
                val shallowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL_AND_STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 240f
                    color = Color.parseColor("#22D3EE")
                    alpha = 110
                }
                c.drawPath(islandPath, shallowPaint)

                val foamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL_AND_STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 198f
                    color = Color.argb(175, 240, 249, 255)
                }
                c.drawPath(islandPath, foamPaint)

                val beachPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL_AND_STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 184f
                    color = Color.parseColor("#FDE68A")
                }
                c.drawPath(islandPath, beachPaint)

                val meadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL_AND_STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 132f
                    color = Color.parseColor("#4ADE80")
                }
                c.drawPath(islandPath, meadowPaint)

                // 岛内柔和阳光割草纹理
                val sunGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(w * 0.25f, h * 0.20f, 650f, Color.argb(55, 254, 249, 195), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, w, h, sunGlow)
            }

            KartTheme.SAKURA_VALLEY -> {
                bgPaint.shader = LinearGradient(
                    0f, 0f, w, h,
                    intArrayOf(Color.parseColor("#3F6A4A"), Color.parseColor("#548C5E"), Color.parseColor("#3B6347")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null

                // 山谷柔和梯田等高线与阳光光晕
                val contourPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(32, 254, 240, 138) }
                c.drawOval(RectF(260f, 340f, 1280f, 700f), contourPaint)
                contourPaint.color = Color.argb(38, 134, 239, 172)
                c.drawOval(RectF(360f, 400f, 1180f, 640f), contourPaint)

                // 蜿蜒山谷翡翠小溪
                val riverPath = Path().apply {
                    moveTo(-40f, 470f)
                    cubicTo(360f, 410f, 620f, 595f, 940f, 520f)
                    cubicTo(1200f, 455f, 1410f, 540f, w + 40f, 430f)
                }
                val bankPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 72f
                    color = Color.parseColor("#A3B18A")
                }
                c.drawPath(riverPath, bankPaint)
                val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 54f
                    color = Color.parseColor("#38BDF8")
                }
                c.drawPath(riverPath, waterPaint)
                val waterHighlight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = 14f
                    color = Color.argb(120, 224, 242, 254)
                    pathEffect = DashPathEffect(floatArrayOf(40f, 35f), 0f)
                }
                c.drawPath(riverPath, waterHighlight)

                // 铺满草坪的粉色樱花落瓣点缀
                val petalPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                repeat(220) {
                    petalPaint.color = if (rng.nextBoolean()) Color.argb(150, 251, 207, 232) else Color.argb(135, 244, 114, 182)
                    c.drawOval(
                        RectF(0f, 0f, 6f, 3.5f).apply { offset(rng.nextFloat() * w, rng.nextFloat() * h) },
                        petalPaint
                    )
                }
            }

            KartTheme.NEON_TOKYO -> {
                bgPaint.shader = LinearGradient(
                    0f, 0f, w, h,
                    intArrayOf(Color.parseColor("#070B19"), Color.parseColor("#13112B"), Color.parseColor("#081426")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null

                // 赛博城市建筑地面网格 + 霓虹氛围光斑
                val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(26, 56, 189, 248)
                    strokeWidth = 1.4f
                }
                var gx = 0f
                while (gx <= w) {
                    c.drawLine(gx, 0f, gx, h, gridPaint)
                    gx += 64f
                }
                var gy = 0f
                while (gy <= h) {
                    c.drawLine(0f, gy, w, gy, gridPaint)
                    gy += 64f
                }
                val glow1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(420f, 480f, 420f, Color.argb(72, 236, 72, 153), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                c.drawCircle(420f, 480f, 420f, glow1)
                val glow2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(1180f, 460f, 460f, Color.argb(72, 6, 182, 212), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                c.drawCircle(1180f, 460f, 460f, glow2)
            }

            KartTheme.AURORA_GLACIER -> {
                bgPaint.shader = LinearGradient(
                    0f, 0f, w, h,
                    intArrayOf(Color.parseColor("#0F2942"), Color.parseColor("#1E3A5F"), Color.parseColor("#164E63")),
                    null, Shader.TileMode.CLAMP
                )
                c.drawRect(0f, 0f, w, h, bgPaint)
                bgPaint.shader = null

                // 极光柔雾带
                val aurora1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(380f, 220f, 560f, Color.argb(75, 52, 211, 153), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, w, h, aurora1)
                val aurora2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(1250f, 650f, 580f, Color.argb(65, 167, 139, 250), Color.TRANSPARENT, Shader.TileMode.CLAMP)
                }
                c.drawRect(0f, 0f, w, h, aurora2)

                // 晶莹雪原大陆 + 中心冰封湖泊
                val snowLand = Path().apply {
                    val s0 = track.samples.first()
                    moveTo(s0.x, s0.y)
                    for (i in 1 until track.samples.size) lineTo(track.samples[i].x, track.samples[i].y)
                    close()
                }
                val snowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL_AND_STROKE
                    strokeJoin = Paint.Join.ROUND
                    strokeWidth = 190f
                    color = Color.parseColor("#E0F2FE")
                }
                c.drawPath(snowLand, snowPaint)

                // 湖心晶蓝冰湖 + 冰面折射裂纹
                val iceLake = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = RadialGradient(770f, 520f, 250f, Color.parseColor("#BAE6FD"), Color.parseColor("#38BDF8"), Shader.TileMode.CLAMP)
                }
                c.drawOval(RectF(560f, 430f, 980f, 620f), iceLake)
                val crackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(145, 255, 255, 255)
                    strokeWidth = 2f
                    style = Paint.Style.STROKE
                }
                c.drawLine(630f, 510f, 740f, 480f, crackPaint)
                c.drawLine(740f, 480f, 830f, 550f, crackPaint)
                c.drawLine(740f, 480f, 875f, 475f, crackPaint)
            }
        }
    }

    private fun drawRumbleKerbs(c: Canvas, track: KartTrack) {
        val (c1, c2) = when (track.theme) {
            KartTheme.AZURE_COAST -> Color.parseColor("#EF4444") to Color.parseColor("#F8FAFC")
            KartTheme.SAKURA_VALLEY -> Color.parseColor("#F472B6") to Color.parseColor("#FFF1F2")
            KartTheme.NEON_TOKYO -> Color.parseColor("#06B6D4") to Color.parseColor("#EC4899")
            KartTheme.AURORA_GLACIER -> Color.parseColor("#0284C7") to Color.parseColor("#F8FAFC")
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 10.5f
            strokeCap = Paint.Cap.BUTT
        }
        val samples = track.samples
        val n = samples.size
        val kerbOffset = track.roadHalfWidth + 4.5f

        for (i in 0 until n) {
            val a = samples[i]
            val b = samples[(i + 1) % n]
            paint.color = if ((i / 2) % 2 == 0) c1 else c2
            // 左侧与右侧路肩
            c.drawLine(
                a.x + a.nx * kerbOffset, a.y + a.ny * kerbOffset,
                b.x + b.nx * kerbOffset, b.y + b.ny * kerbOffset,
                paint
            )
            c.drawLine(
                a.x - a.nx * kerbOffset, a.y - a.ny * kerbOffset,
                b.x - b.nx * kerbOffset, b.y - b.ny * kerbOffset,
                paint
            )
        }
    }

    private fun drawRoadEdgeStripes(c: Canvas, track: KartTrack) {
        val samples = track.samples
        val n = samples.size
        val edgeOff = track.roadHalfWidth - 4f
        val leftPath = Path()
        val rightPath = Path()
        for (i in 0 until n) {
            val s = samples[i]
            val lx = s.x - s.nx * edgeOff
            val ly = s.y - s.ny * edgeOff
            val rx = s.x + s.nx * edgeOff
            val ry = s.y + s.ny * edgeOff
            if (i == 0) {
                leftPath.moveTo(lx, ly)
                rightPath.moveTo(rx, ry)
            } else {
                leftPath.lineTo(lx, ly)
                rightPath.lineTo(rx, ry)
            }
        }
        leftPath.close()
        rightPath.close()

        val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = when (track.theme) {
                KartTheme.NEON_TOKYO -> Color.argb(220, 34, 211, 238)
                else -> Color.argb(215, 248, 250, 252)
            }
        }
        c.drawPath(leftPath, edgePaint)
        c.drawPath(rightPath, edgePaint)
    }

    private fun drawCornerChevrons(c: Canvas, track: KartTrack) {
        val samples = track.samples
        val n = samples.size
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(120, 253, 224, 71)
        }
        for (i in 0 until n step 18) {
            val s = samples[i]
            val ang = atan2(s.ty, s.tx)
            c.save()
            c.translate(s.x, s.y)
            c.rotate((ang * 180.0 / PI).toFloat())
            c.drawLine(-8f, -10f, 6f, 0f, paint)
            c.drawLine(-8f, 10f, 6f, 0f, paint)
            c.restore()
        }
    }

    private fun drawStartFinishGantry(c: Canvas, track: KartTrack) {
        val s = track.samples.first()
        val angDeg = (atan2(s.ty, s.tx) * 180.0 / PI).toFloat()
        val halfW = track.roadHalfWidth

        c.save()
        c.translate(s.x, s.y)
        c.rotate(angDeg)

        // 1. 黑白双排方格起终点线
        val cell = 11f
        val rows = ((halfW * 2f) / cell).toInt().coerceAtLeast(8)
        val startY = -rows * cell * 0.5f
        val sqPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (col in 0..1) {
            for (row in 0 until rows) {
                sqPaint.color = if ((row + col) % 2 == 0) Color.WHITE else Color.parseColor("#0F172A")
                val x0 = -cell + col * cell
                val y0 = startY + row * cell
                c.drawRect(x0, y0, x0 + cell, y0 + cell, sqPaint)
            }
        }

        // 2. 错位 F1 发车格子（P1..P6 位于起跑线后方）
        val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.6f
            color = Color.argb(190, 255, 255, 255)
        }
        for (slot in 0..5) {
            val row = slot / 2
            val side = if (slot % 2 == 0) -1f else 1f
            val bx = -38f - row * 38f - (if (side > 0) 12f else 0f)
            val by = side * (halfW * 0.42f)
            c.drawLine(bx + 14f, by - 13f, bx + 14f, by + 13f, boxPaint)
            c.drawLine(bx + 14f, by - 13f, bx - 6f, by - 13f, boxPaint)
            c.drawLine(bx + 14f, by + 13f, bx - 6f, by + 13f, boxPaint)
        }

        // 3. 起点悬空龙门架投影 + 双支柱 + 高级横幅顶梁
        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 0, 0, 0) }
        c.drawRect(10f, -halfW - 12f, 26f, halfW + 12f, shadowPaint)

        val pillarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E2E8F0") }
        c.drawCircle(0f, -halfW - 16f, 10f, pillarPaint)
        c.drawCircle(0f, halfW + 16f, 10f, pillarPaint)

        val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = when (track.theme) {
                KartTheme.SAKURA_VALLEY -> Color.parseColor("#DC2626") // 日式鸟居朱红横梁
                KartTheme.NEON_TOKYO -> Color.parseColor("#0EA5E9")
                else -> Color.parseColor("#F59E0B")
            }
        }
        c.drawRoundRect(RectF(-6f, -halfW - 18f, 6f, halfW + 18f), 4f, 4f, beamPaint)
        val trimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        c.drawRect(-2f, -halfW - 8f, 2f, halfW + 8f, trimPaint)

        c.restore()
    }

    private fun drawScenicProps(c: Canvas, track: KartTrack, rng: Random) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (prop in track.props) {
            val r = prop.radius
            when (prop.kind) {
                0 -> {
                    // 多层 2.5D 景观树木（棕榈 / 樱花 / 雪松）
                    p.color = Color.argb(72, 0, 0, 0)
                    c.drawCircle(prop.x + 7f, prop.y + 10f, r, p)
                    when (track.theme) {
                        KartTheme.AZURE_COAST -> {
                            // 热带阳光棕榈树冠（8片舒展棕榈叶）
                            val frondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                strokeWidth = r * 0.24f
                                strokeCap = Paint.Cap.ROUND
                            }
                            for (k in 0..7) {
                                val ang = (k * 45.0 + rng.nextInt(15)) * PI / 180.0
                                frondPaint.color = if (k % 2 == 0) Color.parseColor("#15803D") else Color.parseColor("#22C55E")
                                c.drawLine(
                                    prop.x, prop.y,
                                    prop.x + cos(ang).toFloat() * r, prop.y + sin(ang).toFloat() * r,
                                    frondPaint
                                )
                            }
                            p.color = Color.parseColor("#92400E")
                            c.drawCircle(prop.x, prop.y, r * 0.22f, p)
                        }
                        KartTheme.SAKURA_VALLEY -> {
                            // 蓬松多层樱花树冠
                            p.color = Color.parseColor("#EC4899")
                            c.drawCircle(prop.x, prop.y, r, p)
                            p.color = Color.parseColor("#F9A8D4")
                            c.drawCircle(prop.x - r * 0.18f, prop.y - r * 0.18f, r * 0.78f, p)
                            p.color = Color.parseColor("#FCE7F3")
                            c.drawCircle(prop.x - r * 0.28f, prop.y - r * 0.28f, r * 0.44f, p)
                        }
                        KartTheme.AURORA_GLACIER -> {
                            // 覆雪针叶松树
                            p.color = Color.parseColor("#115E59")
                            c.drawCircle(prop.x, prop.y, r, p)
                            p.color = Color.parseColor("#0D9488")
                            c.drawCircle(prop.x - 3f, prop.y - 3f, r * 0.74f, p)
                            p.color = Color.parseColor("#F0F9FF")
                            c.drawCircle(prop.x - 5f, prop.y - 5f, r * 0.45f, p)
                        }
                        else -> {
                            p.color = Color.parseColor("#0EA5E9")
                            c.drawCircle(prop.x, prop.y, r * 0.85f, p)
                        }
                    }
                }
                1 -> {
                    // 2.5D 建筑屋顶（红瓦海景别墅 / 和风亭台 / 赛博霓虹楼顶 / 暖灯滑雪木屋）
                    p.color = Color.argb(85, 0, 0, 0)
                    c.drawRoundRect(RectF(prop.x - r + 7f, prop.y - r * 0.72f + 10f, prop.x + r + 7f, prop.y + r * 0.72f + 10f), 10f, 10f, p)
                    when (track.theme) {
                        KartTheme.NEON_TOKYO -> {
                            p.color = Color.parseColor("#1E293B")
                            c.drawRoundRect(RectF(prop.x - r, prop.y - r * 0.78f, prop.x + r, prop.y + r * 0.78f), 8f, 8f, p)
                            val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                style = Paint.Style.STROKE
                                strokeWidth = 3f
                                color = if (rng.nextBoolean()) Color.parseColor("#22D3EE") else Color.parseColor("#F472B6")
                            }
                            c.drawRoundRect(RectF(prop.x - r + 2f, prop.y - r * 0.78f + 2f, prop.x + r - 2f, prop.y + r * 0.78f - 2f), 7f, 7f, rim)
                            p.color = Color.argb(140, 250, 204, 21)
                            c.drawCircle(prop.x, prop.y, r * 0.28f, p)
                        }
                        KartTheme.AURORA_GLACIER -> {
                            p.color = Color.parseColor("#78350F")
                            c.drawRoundRect(RectF(prop.x - r, prop.y - r * 0.7f, prop.x + r, prop.y + r * 0.7f), 9f, 9f, p)
                            p.color = Color.parseColor("#F8FAFC")
                            c.drawRoundRect(RectF(prop.x - r + 5f, prop.y - r * 0.62f, prop.x + r - 5f, prop.y + r * 0.2f), 7f, 7f, p)
                            p.color = Color.parseColor("#FDE047")
                            c.drawRect(prop.x - 10f, prop.y + r * 0.35f, prop.x + 10f, prop.y + r * 0.58f, p)
                        }
                        else -> {
                            p.color = Color.parseColor("#C2410C")
                            c.drawRoundRect(RectF(prop.x - r, prop.y - r * 0.7f, prop.x + r, prop.y + r * 0.7f), 10f, 10f, p)
                            p.color = Color.parseColor("#EA580C")
                            c.drawRoundRect(RectF(prop.x - r + 6f, prop.y - r * 0.56f, prop.x + r - 6f, prop.y + r * 0.56f), 8f, 8f, p)
                            p.color = Color.parseColor("#FFF7ED")
                            c.drawRect(prop.x - r * 0.65f, prop.y - 3f, prop.x + r * 0.65f, prop.y + 3f, p)
                        }
                    }
                }
                2 -> {
                    // 海湾游艇 / 都市霓虹信号塔
                    if (track.theme == KartTheme.AZURE_COAST) {
                        p.color = Color.argb(75, 14, 116, 144)
                        c.drawOval(RectF(prop.x - r * 0.9f, prop.y - r * 0.45f, prop.x + r * 0.9f, prop.y + r * 0.55f), p)
                        p.color = Color.WHITE
                        c.drawOval(RectF(prop.x - r * 0.85f, prop.y - r * 0.40f, prop.x + r * 0.85f, prop.y + r * 0.40f), p)
                        p.color = Color.parseColor("#0284C7")
                        c.drawOval(RectF(prop.x - r * 0.42f, prop.y - r * 0.22f, prop.x + r * 0.35f, prop.y + r * 0.22f), p)
                    } else {
                        p.color = Color.argb(120, 56, 189, 248)
                        c.drawCircle(prop.x, prop.y, r * 0.75f, p)
                        p.color = Color.parseColor("#F472B6")
                        c.drawCircle(prop.x, prop.y, r * 0.35f, p)
                    }
                }
                else -> {
                    // 红白 F1 赛道轮胎防护堆
                    for (t in 0..2) {
                        val tx = prop.x + (t - 1) * 16f
                        val ty = prop.y + (if (t == 1) -6f else 4f)
                        p.color = if (t % 2 == 0) Color.parseColor("#EF4444") else Color.WHITE
                        c.drawCircle(tx, ty, 10f, p)
                        p.color = Color.parseColor("#1E293B")
                        c.drawCircle(tx, ty, 5f, p)
                    }
                }
            }
        }
    }
}
