package com.xcgcode.pptv.richman

import androidx.compose.ui.graphics.Color

/**
 * 28 格 16:9 黄金宽屏大富翁棋盘布局（顶部 9 格 + 右侧 5 格 + 底部 9 格 + 左侧 5 格）：
 * 专为 4K 客厅大电视设计，3 米外沙发上每一格地标名、颜色街区、价格、立体建筑全部清晰锐利！
 * 内置两张精品主题地图：「杭州 · 江南大富翁」与「🌍 环球名城大富翁」。
 */
object RichmanMaps {
    const val WORLD_W = 1600f
    const val WORLD_H = 900f
    const val TILE_COUNT = 28

    // 外圈棋盘边距与单格尺寸（10 列 x 6 行外围共 28 格：顶 10 格含两角、底 10 格含两角、左右各 4 格）
    // 10 * 154 = 1540 (左右留 30px 优雅外框)；6 * 140 = 840 (上下留 30px 外框)
    private const val MARGIN_X = 30f
    private const val MARGIN_Y = 30f
    private const val COLS = 10
    private const val ROWS = 6
    const val CELL_W = (WORLD_W - MARGIN_X * 2f) / COLS // 154f
    const val CELL_H = (WORLD_H - MARGIN_Y * 2f) / ROWS // 140f

    val all: List<RichmanMapDef> by lazy {
        listOf(
            buildHangzhouMap(),
            buildWorldTourMap()
        )
    }

    /**
     * 计算第 idx (0..27) 格的顺时针位置（从左下角「起点」出发，沿底边向右 -> 右边向上 -> 顶边向左 -> 左边向下）：
     * - 0..9   : 底边左到右 (row=5, col=0..9)
     * - 10..13 : 右边下到上 (col=9, row=4..1)
     * - 14..23 : 顶边右到左 (row=0, col=9..0)
     * - 24..27 : 左边上到下 (col=0, row=1..4)
     */
    private fun tileGeometry(idx: Int): Pair<Float, Float> {
        val (col, row) = when (idx) {
            in 0..9 -> idx to (ROWS - 1)
            in 10..13 -> (COLS - 1) to (ROWS - 2 - (idx - 10))
            in 14..23 -> (COLS - 1 - (idx - 14)) to 0
            else -> 0 to (1 + (idx - 24))
        }
        val cx = MARGIN_X + col * CELL_W + CELL_W * 0.5f
        val cy = MARGIN_Y + row * CELL_H + CELL_H * 0.5f
        return cx to cy
    }

    private fun land(
        idx: Int,
        name: String,
        icon: String,
        districtId: Int,
        districtColor: Color,
        price: Int
    ): BoardTileDef {
        val (cx, cy) = tileGeometry(idx)
        val upgrade = (price * 0.65f / 100f).toInt() * 100
        val r0 = (price * 0.25f / 100f).toInt() * 100
        val r1 = (price * 0.60f / 100f).toInt() * 100
        val r2 = (price * 1.15f / 100f).toInt() * 100
        val r3 = (price * 1.90f / 100f).toInt() * 100
        return BoardTileDef(
            index = idx, name = name, icon = icon, kind = TileKind.LAND,
            districtId = districtId, districtColor = districtColor,
            basePrice = price, upgradeCost = upgrade.coerceAtLeast(500),
            rents = listOf(r0.coerceAtLeast(300), r1, r2, r3),
            x = cx, y = cy, w = CELL_W - 6f, h = CELL_H - 6f
        )
    }

    private fun special(idx: Int, name: String, icon: String, kind: TileKind, color: Color): BoardTileDef {
        val (cx, cy) = tileGeometry(idx)
        return BoardTileDef(
            index = idx, name = name, icon = icon, kind = kind,
            districtColor = color, x = cx, y = cy, w = CELL_W - 6f, h = CELL_H - 6f
        )
    }

    /**
     * 地图 1：「杭州 · 江南大富翁」（西湖名胜 / 古韵宋街 / 钱江CBD / 未来科技 / 诗画秘境）
     */
    private fun buildHangzhouMap(): RichmanMapDef {
        val cLake = Color(0xFF10B981)   // 西湖翠绿
        val cOld = Color(0xFFF59E0B)    // 南宋琥珀
        val cTech = Color(0xFF8B5CF6)   // 科创紫晶
        val cCbd = Color(0xFF0EA5E9)    // 钱江蔚蓝
        val cRose = Color(0xFFEC4899)   // 樱花玫瑰
        val cGold = Color(0xFFEAB308)   // 皇冠鎏金

        val tiles = listOf(
            special(0, "钱塘起点", "🚩", TileKind.START, Color(0xFFEF4444)),
            land(1, "河坊街", "🏮", 0, cOld, 1200),
            land(2, "南宋御街", "🏯", 0, cOld, 1400),
            special(3, "命运奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(4, "灵隐禅院", "⛰️", 0, cOld, 1600),
            special(5, "道具黑市", "🃏", TileKind.CARD_SHOP, Color(0xFFA855F7)),
            land(6, "湖滨银泰", "🛍️", 1, cLake, 2000),
            land(7, "断桥残雪", "🌉", 1, cLake, 2200),
            land(8, "雷峰夕照", "🗼", 1, cLake, 2600),
            special(9, "交通管制", "🚔", TileKind.JAIL, Color(0xFF64748B)),

            land(10, "西溪湿地", "🛶", 2, cRose, 2400),
            special(11, "命运奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(12, "滨江樱花道", "🌸", 2, cRose, 2600),
            land(13, "宋城千古情", "🎭", 2, cRose, 2800),

            special(14, "萧山机场", "✈️", TileKind.AIRPORT, Color(0xFF06B6D4)),
            land(15, "梦想小镇", "💡", 3, cTech, 2800),
            land(16, "未来科技城", "🚀", 3, cTech, 3200),
            special(17, "豪宅税", "💸", TileKind.TAX, Color(0xFFDC2626)),
            land(18, "良渚古城", "🏛️", 3, cTech, 3000),
            special(19, "道具黑市", "🃏", TileKind.CARD_SHOP, Color(0xFFA855F7)),
            land(20, "城市阳台", "🌃", 4, cCbd, 3400),
            land(21, "大莲花奥体", "🏟️", 4, cCbd, 3800),
            land(22, "钱江新城", "🏙️", 4, cCbd, 4200),
            special(23, "拆迁大红包", "🧧", TileKind.BONUS, Color(0xFFE11D48)),

            land(24, "湘湖游艇湾", "⛵", 5, cGold, 3600),
            special(25, "命运奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(26, "千岛湖岛屿", "🏝️", 5, cGold, 4400),
            land(27, "西湖国宾馆", "👑", 5, cGold, 5000)
        )
        return RichmanMapDef(
            id = 0,
            name = "杭州 · 江南大富翁",
            subtitle = "西湖雷峰塔 / 钱江新城 / 未来科技城 · 本土爆笑新闻事件",
            badge = "🔥 推荐首选",
            tiles = tiles
        )
    }

    /**
     * 地图 2：「环球名城大富翁」（世界地标全收录，买下巴黎铁塔与迪拜帆船酒店！）
     */
    private fun buildWorldTourMap(): RichmanMapDef {
        val cAsia = Color(0xFFF59E0B)
        val cIsland = Color(0xFF10B981)
        val cEuro = Color(0xFFEC4899)
        val cNordic = Color(0xFF0EA5E9)
        val cAmer = Color(0xFF8B5CF6)
        val cLux = Color(0xFFEAB308)

        val tiles = listOf(
            special(0, "环球起点", "🌍", TileKind.START, Color(0xFFEF4444)),
            land(1, "曼谷夜市", "🍜", 0, cAsia, 1200),
            land(2, "首尔明洞", "🎤", 0, cAsia, 1500),
            special(3, "环球奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(4, "东京银座", "🗼", 0, cAsia, 2000),
            special(5, "道具黑市", "🃏", TileKind.CARD_SHOP, Color(0xFFA855F7)),
            land(6, "巴厘岛海湾", "🌺", 1, cIsland, 2200),
            land(7, "普吉游艇港", "⛵", 1, cIsland, 2400),
            land(8, "马尔代夫", "🏝️", 1, cIsland, 2800),
            special(9, "海关滞留", "🛂", TileKind.JAIL, Color(0xFF64748B)),

            land(10, "威尼斯水城", "🛶", 2, cEuro, 2600),
            special(11, "环球奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(12, "罗马斗兽场", "🏛️", 2, cEuro, 2800),
            land(13, "巴黎铁塔", "🥐", 2, cEuro, 3200),

            special(14, "国际航线", "✈️", TileKind.AIRPORT, Color(0xFF06B6D4)),
            land(15, "瑞士雪山", "🏔️", 3, cNordic, 3000),
            land(16, "冰岛极光屋", "🌌", 3, cNordic, 3400),
            special(17, "奢侈品税", "💸", TileKind.TAX, Color(0xFFDC2626)),
            land(18, "伦敦塔桥", "🎡", 3, cNordic, 3200),
            special(19, "道具黑市", "🃏", TileKind.CARD_SHOP, Color(0xFFA855F7)),
            land(20, "旧金山金门", "🌉", 4, cAmer, 3400),
            land(21, "拉斯维加斯", "🎰", 4, cAmer, 3800),
            land(22, "纽约时代广场", "🗽", 4, cAmer, 4200),
            special(23, "头等舱红利", "🧧", TileKind.BONUS, Color(0xFFE11D48)),

            land(24, "上海陆家嘴", "🏙️", 5, cLux, 4000),
            special(25, "环球奇遇", "🎁", TileKind.CHANCE, Color(0xFFF97316)),
            land(26, "北京紫禁城", "🏯", 5, cLux, 4600),
            land(27, "迪拜帆船", "👑", 5, cLux, 5200)
        )
        return RichmanMapDef(
            id = 1,
            name = "环球名城大富翁",
            subtitle = "巴黎铁塔 / 冰岛极光 / 迪拜帆船 / 陆家嘴 · 全球买楼环游",
            badge = "✨ 豪华环球",
            tiles = tiles
        )
    }
}
