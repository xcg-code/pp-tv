package com.xcgcode.pptv.game

import androidx.compose.ui.graphics.Color

/**
 * 9 大奇趣多人高尔夫球洞（统一 1600×900 逻辑坐标系，4K 矢量无损缩放）。
 * 每洞均经过几何防卡死校验：开球区与球洞远离墙体和水域，且自带弹性互撞与趣味机关。
 */
object GolfCourses {
    const val WORLD_W = 1600f
    const val WORLD_H = 900f
    const val BALL_RADIUS = 18f
    const val CUP_RADIUS = 29f

    private val defaultBounds = RectZone(100f, 120f, 1500f, 840f)

    val all: List<GolfCourse> = listOf(
        // 第 1 洞：阳光迎宾果岭
        GolfCourse(
            number = 1,
            name = "阳光迎宾果岭",
            subtitle = "暖身直道 · 顺手体验一杆进洞与球撞球",
            par = 2,
            bgTop = Color(0xFF0E2923),
            bgBottom = Color(0xFF091A1C),
            turfLight = Color(0xFF2D9A5E),
            turfDark = Color(0xFF258550),
            bounds = defaultBounds,
            teeX = 260f,
            teeY = 480f,
            holeX = 1330f,
            holeY = 480f,
            boostPads = listOf(
                BoostPad(RectZone(680f, 445f, 890f, 515f), dirX = 1f, dirY = 0f, force = 1100f)
            ),
            bumpers = listOf(
                RoundBumper(785f, 330f, 36f, 1.28f),
                RoundBumper(785f, 630f, 36f, 1.28f)
            )
        ),

        // 第 2 洞：旋转大风车
        GolfCourse(
            number = 2,
            name = "微风大风车",
            subtitle = "抓准风车扇叶空隙 · 善用护栏反弹",
            par = 3,
            bgTop = Color(0xFF152536),
            bgBottom = Color(0xFF0A1420),
            turfLight = Color(0xFF34A16A),
            turfDark = Color(0xFF2B8B5A),
            bounds = defaultBounds,
            teeX = 240f,
            teeY = 670f,
            holeX = 1340f,
            holeY = 270f,
            walls = listOf(
                RectZone(540f, 480f, 585f, 840f),
                RectZone(1015f, 120f, 1060f, 460f)
            ),
            sandZones = listOf(
                RectZone(1120f, 590f, 1440f, 790f)
            ),
            bumpers = listOf(
                RoundBumper(250f, 230f, 42f, 1.3f),
                RoundBumper(1350f, 700f, 34f, 1.25f)
            ),
            movingWalls = listOf(
                MovingWall(
                    pivotX = 800f,
                    pivotY = 480f,
                    halfLength = 155f,
                    thickness = 24f,
                    angularSpeed = 1.15f
                )
            )
        ),

        // 第 3 洞：蜜桃水上孤岛
        GolfCourse(
            number = 3,
            name = "蜜桃水上孤岛",
            subtitle = "双桥争道 · 把家人撞进水塘的快乐时刻",
            par = 3,
            bgTop = Color(0xFF0E2A3F),
            bgBottom = Color(0xFF081B2C),
            turfLight = Color(0xFF2FA46F),
            turfDark = Color(0xFF278E5F),
            bounds = defaultBounds,
            teeX = 240f,
            teeY = 480f,
            holeX = 1340f,
            holeY = 480f,
            waterZones = listOf(
                RectZone(430f, 120f, 1170f, 255f),
                RectZone(430f, 705f, 1170f, 840f),
                RectZone(640f, 395f, 960f, 565f)
            ),
            boostPads = listOf(
                BoostPad(RectZone(700f, 290f, 900f, 355f), dirX = 1f, dirY = 0f, force = 1250f),
                BoostPad(RectZone(700f, 605f, 900f, 670f), dirX = 1f, dirY = 0f, force = 1250f)
            ),
            bumpers = listOf(
                RoundBumper(1150f, 480f, 34f, 1.25f)
            )
        ),

        // 第 4 洞：时空双传送门
        GolfCourse(
            number = 4,
            name = "时空双传送门",
            subtitle = "高墙绝壁 · 钻进紫门空降洞口！",
            par = 3,
            bgTop = Color(0xFF21133A),
            bgBottom = Color(0xFF100A22),
            turfLight = Color(0xFF399A73),
            turfDark = Color(0xFF2E8361),
            bounds = defaultBounds,
            teeX = 250f,
            teeY = 480f,
            holeX = 1340f,
            holeY = 480f,
            walls = listOf(
                RectZone(775f, 120f, 825f, 840f)
            ),
            portals = listOf(
                PortalPair(ax = 580f, ay = 260f, bx = 1020f, by = 690f, radius = 34f),
                PortalPair(ax = 580f, ay = 700f, bx = 1020f, by = 270f, radius = 34f)
            ),
            bumpers = listOf(
                RoundBumper(500f, 480f, 38f, 1.3f),
                RoundBumper(1160f, 480f, 36f, 1.25f)
            )
        ),

        // 第 5 洞：极地冰面大滑梯
        GolfCourse(
            number = 5,
            name = "极地冰面滑梯",
            subtitle = "超低摩擦溜冰场 · 轻推也能丝滑绕弯",
            par = 3,
            bgTop = Color(0xFF0C273A),
            bgBottom = Color(0xFF081726),
            turfLight = Color(0xFF369B7B),
            turfDark = Color(0xFF2D8569),
            bounds = defaultBounds,
            teeX = 230f,
            teeY = 260f,
            holeX = 250f,
            holeY = 700f,
            walls = listOf(
                RectZone(100f, 460f, 1080f, 505f)
            ),
            iceZones = listOf(
                RectZone(420f, 145f, 1465f, 815f)
            ),
            sandZones = listOf(
                RectZone(470f, 560f, 700f, 780f)
            ),
            bumpers = listOf(
                RoundBumper(1310f, 310f, 44f, 1.22f),
                RoundBumper(1310f, 650f, 44f, 1.22f)
            )
        ),

        // 第 6 洞：霓虹弹珠狂欢
        GolfCourse(
            number = 6,
            name = "霓虹弹珠狂欢",
            subtitle = "满屏 Q 弹蘑菇柱 · 运气爆棚奇迹弹球",
            par = 4,
            bgTop = Color(0xFF2A1230),
            bgBottom = Color(0xFF12081B),
            turfLight = Color(0xFF2E9768),
            turfDark = Color(0xFF257F56),
            bounds = defaultBounds,
            teeX = 220f,
            teeY = 480f,
            holeX = 1360f,
            holeY = 480f,
            boostPads = listOf(
                BoostPad(RectZone(360f, 445f, 510f, 515f), dirX = 1f, dirY = 0f, force = 1350f)
            ),
            bumpers = listOf(
                RoundBumper(620f, 310f, 40f, 1.35f),
                RoundBumper(620f, 650f, 40f, 1.35f),
                RoundBumper(800f, 480f, 48f, 1.40f),
                RoundBumper(980f, 270f, 38f, 1.35f),
                RoundBumper(980f, 690f, 38f, 1.35f),
                RoundBumper(1150f, 390f, 34f, 1.32f),
                RoundBumper(1150f, 570f, 34f, 1.32f)
            )
        ),

        // 第 7 洞：双闸门节奏冲刺
        GolfCourse(
            number = 7,
            name = "节奏双闸门",
            subtitle = "看准移动闸门节奏 · 一杆贯穿直达洞口",
            par = 4,
            bgTop = Color(0xFF1A2238),
            bgBottom = Color(0xFF0C1222),
            turfLight = Color(0xFF329C64),
            turfDark = Color(0xFF2A8554),
            bounds = defaultBounds,
            teeX = 220f,
            teeY = 480f,
            holeX = 1360f,
            holeY = 480f,
            waterZones = listOf(
                RectZone(730f, 120f, 870f, 290f),
                RectZone(730f, 670f, 870f, 840f)
            ),
            boostPads = listOf(
                BoostPad(RectZone(710f, 445f, 890f, 515f), dirX = 1f, dirY = 0f, force = 1400f)
            ),
            movingWalls = listOf(
                MovingWall(
                    pivotX = 560f,
                    pivotY = 480f,
                    halfLength = 120f,
                    thickness = 28f,
                    slideAmpY = 185f,
                    slideSpeed = 1.65f,
                    phaseOffset = 0f
                ),
                MovingWall(
                    pivotX = 1040f,
                    pivotY = 480f,
                    halfLength = 120f,
                    thickness = 28f,
                    slideAmpY = 185f,
                    slideSpeed = 1.65f,
                    phaseOffset = 3.14159f
                )
            )
        ),

        // 第 8 洞：勇气独木桥
        GolfCourse(
            number = 8,
            name = "勇气独木桥",
            subtitle = "上面稳健冰道绕行 · 下面窄桥极速一杆拼胆量",
            par = 4,
            bgTop = Color(0xFF142838),
            bgBottom = Color(0xFF09141F),
            turfLight = Color(0xFF309C68),
            turfDark = Color(0xFF278658),
            bounds = defaultBounds,
            teeX = 220f,
            teeY = 660f,
            holeX = 1360f,
            holeY = 660f,
            walls = listOf(
                RectZone(430f, 380f, 1170f, 425f)
            ),
            waterZones = listOf(
                RectZone(440f, 445f, 1160f, 590f),
                RectZone(440f, 730f, 1160f, 840f)
            ),
            iceZones = listOf(
                RectZone(430f, 145f, 1170f, 365f)
            ),
            boostPads = listOf(
                BoostPad(RectZone(580f, 620f, 990f, 700f), dirX = 1f, dirY = 0f, force = 1500f)
            ),
            bumpers = listOf(
                RoundBumper(800f, 255f, 36f, 1.25f)
            )
        ),

        // 第 9 洞：皮皮终极嘉年华
        GolfCourse(
            number = 9,
            name = "皮皮终极嘉年华",
            subtitle = "风车 × 传送门 × 加速带全明星大决战！",
            par = 5,
            bgTop = Color(0xFF28132B),
            bgBottom = Color(0xFF100717),
            turfLight = Color(0xFF33A36A),
            turfDark = Color(0xFF298A58),
            bounds = defaultBounds,
            teeX = 220f,
            teeY = 700f,
            holeX = 1350f,
            holeY = 260f,
            walls = listOf(
                RectZone(530f, 430f, 575f, 840f),
                RectZone(1030f, 120f, 1075f, 520f)
            ),
            waterZones = listOf(
                RectZone(620f, 690f, 990f, 840f),
                RectZone(620f, 120f, 990f, 230f)
            ),
            iceZones = listOf(
                RectZone(1090f, 540f, 1465f, 815f)
            ),
            boostPads = listOf(
                BoostPad(RectZone(180f, 260f, 265f, 450f), dirX = 0f, dirY = -1f, force = 1300f)
            ),
            portals = listOf(
                PortalPair(ax = 350f, ay = 210f, bx = 1270f, by = 690f, radius = 34f)
            ),
            bumpers = listOf(
                RoundBumper(1210f, 350f, 34f, 1.3f),
                RoundBumper(1390f, 430f, 32f, 1.3f)
            ),
            movingWalls = listOf(
                MovingWall(
                    pivotX = 805f,
                    pivotY = 460f,
                    halfLength = 145f,
                    thickness = 24f,
                    angularSpeed = -1.25f
                )
            )
        )
    )
}
