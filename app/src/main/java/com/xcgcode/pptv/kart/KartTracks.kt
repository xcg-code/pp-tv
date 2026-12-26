package com.xcgcode.pptv.kart

import kotlin.math.atan2
import kotlin.math.hypot

/**
 * 4 条手工精调的 1600x900 闭合 Catmull-Rom 专业卡丁赛道：
 * - 全部经过防自交与弯道半径校验，宽敞易上手（roadHalfWidth=64~70px），既有全速大直道也有刺激连续 S 弯与发卡弯；
 * - 每条赛道提供独立风景主题（海岸 / 樱花山谷 / 霓虹都市夜赛 / 极光冰川）、专属加速带、道具箱与路侧景观建筑。
 */
object KartTracks {
    const val WORLD_W = 1600f
    const val WORLD_H = 900f
    const val KART_RADIUS = 19f
    private const val SAMPLES_PER_TRACK = 200

    val all: List<KartTrack> by lazy {
        listOf(
            buildAzureCoastTrack(),
            buildSakuraValleyTrack(),
            buildNeonTokyoTrack(),
            buildAuroraGlacierTrack()
        )
    }

    /**
     * 赛道 1：蔚蓝海岸大环线（宽阔畅快 · 适合首局全家人热身，海岸发卡弯 + 高速沙滩直道）
     */
    private fun buildAzureCoastTrack(): KartTrack {
        val ctrl = listOf(
            Vec2(480f, 755f),  // 起点大直道
            Vec2(980f, 755f),
            Vec2(1375f, 710f), // 海岸一号大弯
            Vec2(1435f, 480f),
            Vec2(1320f, 225f), // 棕榈弯道
            Vec2(1040f, 185f),
            Vec2(845f, 365f),  // 经典海湾 S 弯
            Vec2(655f, 210f),
            Vec2(320f, 195f),  // 灯塔急弯
            Vec2(165f, 365f),
            Vec2(185f, 620f),
            Vec2(305f, 745f)
        )
        return buildTrack(
            index = 0,
            name = "蔚蓝海岸赛道",
            subtitle = "地中海阳光海湾 · 宽敞高速S弯 · 全家热身必玩",
            badge = "⭐⭐ 畅快",
            theme = KartTheme.AZURE_COAST,
            roadHalfWidth = 68f,
            laps = 3,
            controlPoints = ctrl,
            boostProgresses = listOf(0.11f, 0.34f, 0.62f, 0.87f),
            itemProgresses = listOf(0.22f, 0.50f, 0.78f),
            props = listOf(
                // 掌心棕榈树 & 海景别墅 & 停泊游艇
                TrackProp(540f, 520f, 34f, 0), TrackProp(650f, 560f, 38f, 1),
                TrackProp(840f, 565f, 36f, 0), TrackProp(1060f, 515f, 40f, 1),
                TrackProp(1195f, 430f, 32f, 0), TrackProp(425f, 445f, 36f, 0),
                TrackProp(100f, 125f, 42f, 0), TrackProp(1495f, 130f, 40f, 0),
                TrackProp(1515f, 790f, 38f, 2), TrackProp(85f, 785f, 36f, 2),
                TrackProp(850f, 115f, 30f, 2), TrackProp(1535f, 380f, 34f, 2),
                TrackProp(360f, 540f, 24f, 3), TrackProp(1245f, 555f, 24f, 3)
            )
        )
    }

    /**
     * 赛道 2：樱花山谷赛道（粉色花海 + 双发卡弯漂移天堂 + 溪流木桥）
     */
    private fun buildSakuraValleyTrack(): KartTrack {
        val ctrl = listOf(
            Vec2(500f, 760f),
            Vec2(1020f, 765f),
            Vec2(1415f, 675f),
            Vec2(1425f, 455f),
            Vec2(1140f, 435f), // 山谷内切发卡弯
            Vec2(1070f, 295f),
            Vec2(1345f, 175f), // 樱花山顶回头弯
            Vec2(910f, 145f),
            Vec2(640f, 295f),
            Vec2(400f, 180f),
            Vec2(165f, 285f),
            Vec2(175f, 595f),
            Vec2(315f, 745f)
        )
        return buildTrack(
            index = 1,
            name = "樱花山谷赛道",
            subtitle = "漫天粉樱飘落 · 连续发卡漂移弯 · 紫火刷到爽",
            badge = "⭐⭐⭐ 漂移",
            theme = KartTheme.SAKURA_VALLEY,
            roadHalfWidth = 65f,
            laps = 3,
            controlPoints = ctrl,
            boostProgresses = listOf(0.09f, 0.30f, 0.56f, 0.84f),
            itemProgresses = listOf(0.19f, 0.45f, 0.72f, 0.91f),
            props = listOf(
                TrackProp(540f, 550f, 42f, 0), TrackProp(760f, 555f, 46f, 0),
                TrackProp(935f, 590f, 38f, 1), TrackProp(405f, 455f, 40f, 0),
                TrackProp(855f, 360f, 34f, 0), TrackProp(1525f, 295f, 42f, 0),
                TrackProp(1510f, 795f, 44f, 0), TrackProp(90f, 130f, 46f, 0),
                TrackProp(90f, 780f, 40f, 0), TrackProp(655f, 110f, 38f, 1),
                TrackProp(1245f, 575f, 24f, 3), TrackProp(320f, 555f, 24f, 3)
            )
        )
    }

    /**
     * 赛道 3：霓虹都市夜赛（赛博光轨 + 高速双直道 + 90度街道竞速）
     */
    private fun buildNeonTokyoTrack(): KartTrack {
        val ctrl = listOf(
            Vec2(480f, 765f),
            Vec2(1140f, 765f),
            Vec2(1435f, 675f),
            Vec2(1435f, 390f),
            Vec2(1335f, 175f),
            Vec2(1010f, 175f),
            Vec2(915f, 355f),
            Vec2(920f, 540f), // 都市立交内环
            Vec2(665f, 540f),
            Vec2(665f, 275f),
            Vec2(530f, 165f),
            Vec2(215f, 195f),
            Vec2(165f, 445f),
            Vec2(215f, 715f)
        )
        return buildTrack(
            index = 2,
            name = "霓虹都市夜赛",
            subtitle = "赛博东京深夜高速 · 霓虹护栏 · 极速氮气狂飙",
            badge = "⭐⭐⭐⭐ 刺激",
            theme = KartTheme.NEON_TOKYO,
            roadHalfWidth = 63f,
            laps = 3,
            controlPoints = ctrl,
            boostProgresses = listOf(0.08f, 0.25f, 0.49f, 0.72f, 0.90f),
            itemProgresses = listOf(0.18f, 0.40f, 0.64f, 0.84f),
            props = listOf(
                TrackProp(425f, 415f, 48f, 1), TrackProp(425f, 565f, 42f, 1),
                TrackProp(1170f, 420f, 52f, 1), TrackProp(1175f, 575f, 42f, 1),
                TrackProp(795f, 130f, 36f, 2), TrackProp(795f, 370f, 34f, 2),
                TrackProp(1525f, 120f, 42f, 1), TrackProp(1535f, 795f, 42f, 1),
                TrackProp(80f, 120f, 42f, 1), TrackProp(80f, 795f, 42f, 1),
                TrackProp(1065f, 640f, 22f, 3), TrackProp(510f, 645f, 22f, 3)
            )
        )
    }

    /**
     * 赛道 4：极光冰雪峡湾（冰蓝飘雪极光赛道 + 超长漂移大弯，互坑最欢乐）
     */
    private fun buildAuroraGlacierTrack(): KartTrack {
        val cleanCtrl = listOf(
            Vec2(480f, 755f),
            Vec2(1050f, 755f),
            Vec2(1425f, 640f),
            Vec2(1405f, 345f),
            Vec2(1170f, 175f),
            Vec2(895f, 275f),
            Vec2(770f, 495f),
            Vec2(575f, 325f),
            Vec2(345f, 185f),
            Vec2(165f, 330f),
            Vec2(185f, 625f),
            Vec2(315f, 745f)
        )
        return buildTrack(
            index = 3,
            name = "极光冰雪峡湾",
            subtitle = "梦幻北极光冰湖 · 丝滑漂移大弯 · 道具大乱斗",
            badge = "⭐⭐⭐⭐ 欢乐",
            theme = KartTheme.AURORA_GLACIER,
            roadHalfWidth = 66f,
            laps = 3,
            controlPoints = cleanCtrl,
            boostProgresses = listOf(0.10f, 0.32f, 0.57f, 0.85f),
            itemProgresses = listOf(0.21f, 0.48f, 0.74f, 0.92f),
            props = listOf(
                TrackProp(450f, 540f, 40f, 0), TrackProp(560f, 575f, 36f, 1),
                TrackProp(1065f, 520f, 44f, 1), TrackProp(1195f, 445f, 38f, 0),
                TrackProp(1015f, 415f, 34f, 0), TrackProp(760f, 120f, 42f, 0),
                TrackProp(1525f, 150f, 44f, 0), TrackProp(1520f, 785f, 42f, 0),
                TrackProp(85f, 140f, 44f, 0), TrackProp(85f, 790f, 40f, 0),
                TrackProp(1255f, 575f, 24f, 3), TrackProp(340f, 545f, 24f, 3)
            )
        )
    }

    private fun buildTrack(
        index: Int,
        name: String,
        subtitle: String,
        badge: String,
        theme: KartTheme,
        roadHalfWidth: Float,
        laps: Int,
        controlPoints: List<Vec2>,
        boostProgresses: List<Float>,
        itemProgresses: List<Float>,
        props: List<TrackProp>
    ): KartTrack {
        val rawPts = sampleClosedCatmullRom(controlPoints, SAMPLES_PER_TRACK)
        // 按等弧长重采样，确保 progress 严格线性且弯道曲率极度丝滑
        val cumLen = FloatArray(rawPts.size + 1)
        for (i in rawPts.indices) {
            val next = rawPts[(i + 1) % rawPts.size]
            cumLen[i + 1] = cumLen[i] + hypot(next.x - rawPts[i].x, next.y - rawPts[i].y)
        }
        val totalLen = cumLen.last().coerceAtLeast(1f)
        val uniformPts = ArrayList<Vec2>(SAMPLES_PER_TRACK)
        var seg = 0
        for (i in 0 until SAMPLES_PER_TRACK) {
            val targetDist = (i.toFloat() / SAMPLES_PER_TRACK) * totalLen
            while (seg < rawPts.size - 1 && cumLen[seg + 1] < targetDist) seg++
            val d0 = cumLen[seg]
            val d1 = cumLen[seg + 1]
            val t = if (d1 > d0) (targetDist - d0) / (d1 - d0) else 0f
            val a = rawPts[seg]
            val b = rawPts[(seg + 1) % rawPts.size]
            uniformPts.add(Vec2(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
        }

        val samples = List(SAMPLES_PER_TRACK) { i ->
            val prev = uniformPts[(i - 1 + SAMPLES_PER_TRACK) % SAMPLES_PER_TRACK]
            val cur = uniformPts[i]
            val next = uniformPts[(i + 1) % SAMPLES_PER_TRACK]
            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val len = hypot(dx, dy).coerceAtLeast(0.001f)
            val tx = dx / len
            val ty = dy / len
            SplineSample(
                x = cur.x,
                y = cur.y,
                tx = tx,
                ty = ty,
                nx = -ty,
                ny = tx,
                progress = i.toFloat() / SAMPLES_PER_TRACK
            )
        }

        val boostPads = boostProgresses.map { prog ->
            val s = samples[((prog * SAMPLES_PER_TRACK).toInt() % SAMPLES_PER_TRACK + SAMPLES_PER_TRACK) % SAMPLES_PER_TRACK]
            TrackBoostPad(
                x = s.x,
                y = s.y,
                angleRad = atan2(s.ty, s.tx)
            )
        }

        // 每个道具点横排放置 3 个炫彩道具箱，多人并排争夺超欢乐
        val itemBoxes = mutableListOf<TrackItemBox>()
        var boxId = 0
        for (prog in itemProgresses) {
            val s = samples[((prog * SAMPLES_PER_TRACK).toInt() % SAMPLES_PER_TRACK + SAMPLES_PER_TRACK) % SAMPLES_PER_TRACK]
            for (lane in listOf(-0.46f, 0f, 0.46f)) {
                itemBoxes.add(
                    TrackItemBox(
                        id = boxId++,
                        x = s.x + s.nx * (roadHalfWidth * lane),
                        y = s.y + s.ny * (roadHalfWidth * lane)
                    )
                )
            }
        }

        return KartTrack(
            index = index,
            name = name,
            subtitle = subtitle,
            badge = badge,
            theme = theme,
            roadHalfWidth = roadHalfWidth,
            laps = laps,
            samples = samples,
            boostPads = boostPads,
            itemBoxes = itemBoxes,
            props = props,
            totalLength = totalLen
        )
    }

    private fun sampleClosedCatmullRom(pts: List<Vec2>, totalSamples: Int): List<Vec2> {
        val n = pts.size
        val out = ArrayList<Vec2>(totalSamples)
        for (i in 0 until totalSamples) {
            val u = (i.toFloat() / totalSamples) * n
            val seg = u.toInt() % n
            val t = u - u.toInt()
            val p0 = pts[(seg - 1 + n) % n]
            val p1 = pts[seg]
            val p2 = pts[(seg + 1) % n]
            val p3 = pts[(seg + 2) % n]
            val t2 = t * t
            val t3 = t2 * t
            val x = 0.5f * (
                (2f * p1.x) +
                    (-p0.x + p2.x) * t +
                    (2f * p0.x - 5f * p1.x + 4f * p2.x - p3.x) * t2 +
                    (-p0.x + 3f * p1.x - 3f * p2.x + p3.x) * t3
                )
            val y = 0.5f * (
                (2f * p1.y) +
                    (-p0.y + p2.y) * t +
                    (2f * p0.y - 5f * p1.y + 4f * p2.y - p3.y) * t2 +
                    (-p0.y + 3f * p1.y - 3f * p2.y + p3.y) * t3
                )
            out.add(Vec2(x, y))
        }
        return out
    }

    /**
     * 快速查询任意世界坐标距离赛道中心线的最近采样点（支持局部窗口加速 + 全局回退）。
     */
    fun findNearestSample(track: KartTrack, x: Float, y: Float, hintIndex: Int = -1): Pair<Int, Float> {
        val list = track.samples
        val n = list.size
        var bestIdx = 0
        var bestDistSq = Float.MAX_VALUE
        if (hintIndex in 0 until n) {
            for (delta in -22..22) {
                val idx = (hintIndex + delta + n) % n
                val s = list[idx]
                val dSq = (x - s.x) * (x - s.x) + (y - s.y) * (y - s.y)
                if (dSq < bestDistSq) {
                    bestDistSq = dSq
                    bestIdx = idx
                }
            }
            if (bestDistSq < 190f * 190f) {
                return bestIdx to kotlin.math.sqrt(bestDistSq)
            }
        }
        for (i in 0 until n) {
            val s = list[i]
            val dSq = (x - s.x) * (x - s.x) + (y - s.y) * (y - s.y)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestIdx = i
            }
        }
        return bestIdx to kotlin.math.sqrt(bestDistSq)
    }
}
