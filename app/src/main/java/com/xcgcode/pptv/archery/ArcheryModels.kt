package com.xcgcode.pptv.archery

import androidx.compose.ui.graphics.Color
import com.xcgcode.pptv.richman.RichmanAvatar
import com.xcgcode.pptv.richman.RichmanAvatars

enum class ArcheryPhase {
    LOBBY,
    ROUND_INTRO,
    AIMING,
    FLIGHT,
    IMPACT,
    ROUND_SUMMARY,
    PODIUM
}

/**
 * 4 轮综艺闯关赛制 + 同分加赛「一箭定生死」：
 * 每轮画风、靶型与风场突变，确保 3~4 分钟一局全程高能不单调！
 */
enum class ArcheryRoundType(
    val roundNum: Int,
    val title: String,
    val subtitle: String,
    val badge: String,
    val arrowsPerPlayer: Int,
    val scoreMultiplier: Float,
    val targetRadius: Float,
    val isMoving: Boolean,
    val isCarnival: Boolean,
    val windRange: ClosedFloatingPointRange<Float>
) {
    CLASSIC_BULLSEYE(
        roundNum = 1,
        title = "第 1 轮 · 奥运十环热身",
        subtitle = "静止标准十环靶 · 轻风热身，精准计至 10.9 环！",
        badge = "🎯 标准十环",
        arrowsPerPlayer = 2,
        scoreMultiplier = 1f,
        targetRadius = 152f,
        isMoving = false,
        isCarnival = false,
        windRange = -1.2f..1.2f
    ),
    MOVING_SAKURA(
        roundNum = 2,
        title = "第 2 轮 · 樱花侧风移动靶",
        subtitle = "靶架左右变速滑动 + 中强侧风，预判提前量一箭穿心！",
        badge = "🌸 移动 + 侧风",
        arrowsPerPlayer = 2,
        scoreMultiplier = 1f,
        targetRadius = 144f,
        isMoving = true,
        isCarnival = false,
        windRange = -3.8f..3.8f
    ),
    PARTY_CARNIVAL(
        roundNum = 3,
        title = "第 3 轮 · 派对疯狂靶场",
        subtitle = "🎈彩球+10 · 🦆小鸭+15 · 🍎金苹果+20 · 💣黑炸弹-10！一箭双雕额外+10",
        badge = "🍎 趣味反杀局",
        arrowsPerPlayer = 3,
        scoreMultiplier = 1f,
        targetRadius = 150f,
        isMoving = false,
        isCarnival = true,
        windRange = -2.2f..2.2f
    ),
    FINAL_SHOWDOWN(
        roundNum = 4,
        title = "第 4 轮 · 风口双倍决胜局",
        subtitle = "缩小精靶 + 强阵风 + 双倍积分！最高单箭狂砍 21.8 分！",
        badge = "🔥 2× 双倍积分",
        arrowsPerPlayer = 2,
        scoreMultiplier = 2f,
        targetRadius = 124f,
        isMoving = true,
        isCarnival = false,
        windRange = -5.2f..5.2f
    ),
    SUDDEN_DEATH(
        roundNum = 5,
        title = "👑 加赛 · 一箭定生死",
        subtitle = "榜首同分终极加时！每人仅 1 箭，离靶心最近者加冕客厅箭神！",
        badge = "⚡ 黄金加时赛",
        arrowsPerPlayer = 1,
        scoreMultiplier = 1f,
        targetRadius = 132f,
        isMoving = false,
        isCarnival = false,
        windRange = -3.2f..3.2f
    )
}

enum class CarnivalItemKind(val emoji: String, val points: Float, val radius: Float) {
    BALLOON("🎈", 10f, 36f),
    DUCK("🦆", 15f, 38f),
    GOLDEN_APPLE("🍎", 20f, 29f),
    BOMB("💣", -10f, 34f)
}

data class CarnivalItem(
    val id: Int,
    val kind: CarnivalItemKind,
    val x: Float,
    val y: Float,
    val baseY: Float,
    val vx: Float,
    val bobAmp: Float,
    val bobSpeed: Float,
    val phase: Float,
    val tint: Color,
    val alive: Boolean = true
)

data class ArcheryPlayerState(
    val id: String,
    val name: String,
    val avatarId: Int,
    val isBot: Boolean = false,
    val connected: Boolean = true,
    val isNativeGyro: Boolean = false,
    val totalScore: Float = 0f,
    val roundScore: Float = 0f,
    val arrowsShotInRound: Int = 0,
    val lastShotScore: Float = 0f,
    val lastShotLabel: String = "",
    val bullseyes: Int = 0,
    val applesHit: Int = 0,
    val bombsHit: Int = 0,
    val maxSingleShot: Float = 0f,
    val suddenDeathDist: Float = 9999f
) {
    val avatar: RichmanAvatar get() = RichmanAvatars.byId(avatarId)
}

data class StuckArrow(
    val targetOffsetX: Float, // 相对靶心的偏移 X（随移动靶一起运动！）
    val targetOffsetY: Float,
    val worldX: Float,        // 仅用于嘉年华/脱靶模式固定落点
    val worldY: Float,
    val attachedToTarget: Boolean,
    val playerId: String,
    val color: Color,
    val wobbleTimer: Float = 0.65f
)

data class ArrowFlightState(
    val shooterId: String,
    val shooterColor: Color,
    val startX: Float,
    val startY: Float,
    val targetX: Float,       // 箭矢最终命中的世界坐标 X
    val targetY: Float,       // 箭矢最终命中的世界坐标 Y
    val arcHeight: Float,     // 抛物线最高抬升
    val windCurveX: Float,    // 侧风弯曲量
    val power: Float,
    val progress: Float = 0f, // 0..1
    val durationSec: Float = 0.62f,
    val resolvedScore: Float = 0f,
    val resolvedLabel: String = "",
    val resolvedDetail: String = "",
    val isBullseye: Boolean = false,
    val isBomb: Boolean = false,
    val isMiss: Boolean = false,
    val accentColor: Color = Color(0xFFFDE047)
)

data class WindPetal(
    val x: Float,
    val y: Float,
    val size: Float,
    val speedScale: Float,
    val rotDeg: Float,
    val color: Color
)

data class ArcheryParticle(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val radius: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class ArcherySnapshot(
    val phase: ArcheryPhase = ArcheryPhase.LOBBY,
    val roundType: ArcheryRoundType = ArcheryRoundType.CLASSIC_BULLSEYE,
    val roundOrderIndex: Int = 0,
    val totalPlannedRounds: Int = 4,
    val fillBotIfSolo: Boolean = true,
    val players: List<ArcheryPlayerState> = emptyList(),
    val activePlayerId: String? = null,
    val currentArrowIndex: Int = 1,
    val turnSecondsLeft: Float = 25f,
    val stateBannerTimer: Float = 0f,

    // 实时瞄准与蓄力状态（手机 50Hz 推送 + 手抖物理）
    val aimX: Float = 0f,           // -1f..1f
    val aimY: Float = 0f,           // -1f..1f
    val reticleWorldX: Float = 800f,
    val reticleWorldY: Float = 430f,
    val isDrawing: Boolean = false,
    val drawCharge: Float = 0f,     // 0f..1f
    val drawHoldSec: Float = 0f,
    val tremorIntensity: Float = 0f, // >0 表示拉弦太久手开始抖

    // 靶场动态环境
    val targetCenterX: Float = 800f,
    val targetCenterY: Float = 420f,
    val windX: Float = 0f,          // 负值向左吹，正值向右吹（m/s）
    val windY: Float = 0f,

    // 演出对象
    val stuckArrows: List<StuckArrow> = emptyList(),
    val carnivalItems: List<CarnivalItem> = emptyList(),
    val activeFlight: ArrowFlightState? = null,
    val petals: List<WindPetal> = emptyList(),
    val particles: List<ArcheryParticle> = emptyList(),

    // 镜头演出参数
    val cameraZoom: Float = 1f,
    val cameraFocusX: Float = 800f,
    val cameraFocusY: Float = 430f,
    val screenShake: Float = 0f,
    val elapsedSec: Float = 0f
) {
    companion object {
        const val WORLD_W = 1600f
        const val WORLD_H = 900f
        const val BASE_TARGET_X = 800f
        const val BASE_TARGET_Y = 415f
    }
}
