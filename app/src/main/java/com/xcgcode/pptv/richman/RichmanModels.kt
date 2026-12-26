package com.xcgcode.pptv.richman

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.xcgcode.pptv.R

enum class RichmanPhase {
    LOBBY,
    PLAYING,
    PODIUM
}

/**
 * 单回合内清晰的有限状态机，确保电视动画与手机操作严丝合缝、绝不卡死。
 */
enum class TurnSubPhase {
    WAIT_ROLL,       // 等待当前玩家使用道具卡或摇骰子
    ROLLING_DICE,    // 电视中心 3D 骰子翻滚演出
    MOVING,          // 棋子沿棋盘逐格跳跃前进
    AWAIT_BUY,       // 踩到空地或自家可升级地产，等待手机确认买/升/跳过
    AWAIT_TELEPORT,  // 踩到机场传送格，等待手机选择任意目的地
    EVENT_BANNER     // 展示收租/新闻/破产等大屏特写动画，自动推进下一位
}

enum class TileKind {
    START,      // 起点（经过/停留领补贴）
    LAND,       // 可买可盖楼的地标地产
    CHANCE,     // 命运奇遇（爆笑大新闻）
    CARD_SHOP,  // 道具黑市（抽秘密卡牌）
    TAX,        // 豪宅税/物业费
    AIRPORT,    // 航空枢纽（飞往任意格）
    JAIL,       // 交通管制（停一回合）
    BONUS       // 拆迁/旅游红利格
}

enum class RichmanCardType(
    val emoji: String,
    val label: String,
    val desc: String,
    val needsTargetPlayer: Boolean = false,
    val needsDicePick: Boolean = false,
    val needsTileAhead: Boolean = false
) {
    REMOTE_DICE("🎲", "遥控骰子", "指定本回合精准步数 1~6", needsDicePick = true),
    ROADBLOCK("🚧", "路障卡", "在前方设路障，逼下位对手强制停在指定格", needsTileAhead = true),
    STEAL_CASH("💰", "顺手牵羊", "从指定对手口袋摸走 20% 现金(最多¥2000)", needsTargetPlayer = true),
    GRAB_LAND("🔄", "强购卡", "按原价强行买走对手一座未满级地产", needsTargetPlayer = true),
    EQUALIZE("⚖️", "均贫卡", "全场现金收归一起重新平均分配！翻盘神卡"),
    DEMOLISH("💣", "拆迁炸弹", "炸掉对手最贵地标 1 层建筑等级", needsTargetPlayer = true),
    FREE_PASS("🛡️", "免费金盾", "自动免疫下一次踩中对手豪宅的过路费")
}

data class RichmanAvatar(
    val id: Int,
    @DrawableRes val drawableRes: Int,
    val label: String,
    val title: String,
    val color: Color,
    val accent: Color,
    val hex: String,
    val richQuote: String
)

object RichmanAvatars {
    val all: List<RichmanAvatar> = listOf(
        RichmanAvatar(0, R.drawable.golf_avatar_0, "桃桃", "西湖名媛", Color(0xFFF472B6), Color(0xFFFCE7F3), "#F472B6", "整条街都是我的啦~"),
        RichmanAvatar(1, R.drawable.golf_avatar_1, "绯凛", "地产女皇", Color(0xFF10B981), Color(0xFFA7F3D0), "#10B981", "路过请自觉扫码交租。"),
        RichmanAvatar(2, R.drawable.golf_avatar_2, "阿驰", "投资新贵", Color(0xFF0EA5E9), Color(0xFFBAE6FD), "#0EA5E9", "这波抄底，血赚！"),
        RichmanAvatar(3, R.drawable.golf_avatar_3, "小满", "锦鲤少女", Color(0xFFA855F7), Color(0xFFE9D5FF), "#A855F7", "运气爆棚，又是大红包✨"),
        RichmanAvatar(4, R.drawable.golf_avatar_4, "雷欧", "金融巨鳄", Color(0xFF6366F1), Color(0xFFC7D2FE), "#6366F1", "钞能力解决一切问题！"),
        RichmanAvatar(5, R.drawable.golf_avatar_5, "陆枫", "江南绅士", Color(0xFF3B82F6), Color(0xFFBFDBFE), "#3B82F6", "稳扎稳打，笑到最后。"),
        RichmanAvatar(6, R.drawable.golf_avatar_6, "琉璃", "鎏金千金", Color(0xFFF59E0B), Color(0xFFFEF3C7), "#F59E0B", "买下整座城送给自己👑"),
        RichmanAvatar(7, R.drawable.golf_avatar_7, "皮皮", "旺财锦鲤", Color(0xFFFB923C), Color(0xFFFFEDD5), "#FB923C", "汪呜！本汪才是客厅首富！")
    )

    fun byId(id: Int): RichmanAvatar = all[((id % all.size) + all.size) % all.size]
}

data class BoardTileDef(
    val index: Int,
    val name: String,
    val icon: String,
    val kind: TileKind,
    val districtId: Int = -1,       // 同色街区 ID（凑齐同色租金 ×1.5）
    val districtColor: Color = Color(0xFF64748B),
    val basePrice: Int = 0,
    val upgradeCost: Int = 0,
    val rents: List<Int> = emptyList(), // Lv0, Lv1, Lv2, Lv3(五星地标)
    val x: Float = 0f,              // 1600x900 棋盘上的中心坐标 X
    val y: Float = 0f,              // 1600x900 棋盘上的中心坐标 Y
    val w: Float = 148f,
    val h: Float = 120f
)

data class RichmanMapDef(
    val id: Int,
    val name: String,
    val subtitle: String,
    val badge: String,
    val tiles: List<BoardTileDef>
)

data class TileRuntimeState(
    val ownerId: String? = null,
    val level: Int = 0, // 0=空地, 1=精品小屋, 2=豪华别墅, 3=五星地标摩天楼
    val hasRoadblock: Boolean = false
)

data class RichmanPlayerState(
    val id: String,
    val name: String,
    val avatarId: Int,
    val isBot: Boolean = false,
    val connected: Boolean = true,
    val tileIndex: Int = 0,
    val visualX: Float = 0f,
    val visualY: Float = 0f,
    val jumpOffsetY: Float = 0f,
    val cash: Int = 15000,
    val cards: List<RichmanCardType> = emptyList(),
    val freePassActive: Boolean = false,
    val skipTurns: Int = 0,
    val bankrupt: Boolean = false,
    val tollsCollected: Int = 0,
    val tollsPaid: Int = 0,
    val cardsUsed: Int = 0,
    val emote: String? = null,
    val emoteTimer: Float = 0f
) {
    val avatar: RichmanAvatar get() = RichmanAvatars.byId(avatarId)
}

data class PendingPrompt(
    val playerId: String,
    val tileIndex: Int,
    val tileName: String,
    val isUpgrade: Boolean,
    val cost: Int,
    val nextLevel: Int,
    val nextRent: Int
)

data class NewsBanner(
    val headline: String,
    val detail: String,
    val accent: Color,
    val icon: String
)

data class FlyingCoin(
    val fromX: Float,
    val fromY: Float,
    val toX: Float,
    val toY: Float,
    val progress: Float, // 0..1
    val delay: Float
)

data class RichmanParticle(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val radius: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class RichmanSnapshot(
    val phase: RichmanPhase = RichmanPhase.LOBBY,
    val mapIndex: Int = 0,
    val map: RichmanMapDef = RichmanMaps.all.first(),
    val maxRounds: Int = 15,
    val currentRound: Int = 1,
    val fillBotIfSolo: Boolean = true,
    val subPhase: TurnSubPhase = TurnSubPhase.WAIT_ROLL,
    val activePlayerId: String? = null,
    val turnSecondsLeft: Float = 30f,
    val diceValue: Int = 6,
    val diceRollingProgress: Float = 0f,
    val usedCardThisTurn: Boolean = false,
    val players: List<RichmanPlayerState> = emptyList(),
    val tileStates: List<TileRuntimeState> = List(RichmanMaps.TILE_COUNT) { TileRuntimeState() },
    val pendingPrompt: PendingPrompt? = null,
    val newsBanner: NewsBanner? = null,
    val flyingCoins: List<FlyingCoin> = emptyList(),
    val particles: List<RichmanParticle> = emptyList(),
    val elapsedSec: Float = 0f,
    val screenShake: Float = 0f
) {
    fun netWorthOf(player: RichmanPlayerState): Int {
        var total = player.cash
        tileStates.forEachIndexed { idx, st ->
            if (st.ownerId == player.id) {
                val def = map.tiles[idx]
                total += def.basePrice + st.level * def.upgradeCost
            }
        }
        return total
    }

    fun propertyCountOf(playerId: String): Int = tileStates.count { it.ownerId == playerId }

    fun hasMonopoly(playerId: String, districtId: Int): Boolean {
        if (districtId < 0) return false
        val inDistrict = map.tiles.filter { it.districtId == districtId }
        return inDistrict.isNotEmpty() && inDistrict.all { tileStates[it.index].ownerId == playerId }
    }

    fun currentRentAt(tileIdx: Int): Int {
        val def = map.tiles[tileIdx]
        val st = tileStates[tileIdx]
        val ownerId = st.ownerId ?: return 0
        val base = def.rents.getOrElse(st.level) { def.rents.lastOrNull() ?: 400 }
        return if (hasMonopoly(ownerId, def.districtId)) (base * 1.5f).toInt() else base
    }
}
