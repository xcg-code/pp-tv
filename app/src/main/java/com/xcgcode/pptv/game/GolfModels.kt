package com.xcgcode.pptv.game

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.xcgcode.pptv.R

enum class GolfPhase {
    LOBBY,
    PLAYING,
    HOLE_SUMMARY,
    PODIUM
}

enum class GolfPlayMode(val label: String, val desc: String) {
    TURN_BASED("轮流竞技", "一人一杆 · 全场围观更刺激"),
    SIMULTANEOUS("全员混战", "全员同时开打 · 适合人多狂欢")
}

data class PetAvatar(
    val id: Int,
    @DrawableRes val drawableRes: Int,
    val emoji: String,
    val label: String,
    val title: String,
    val skillName: String,
    val skillDesc: String,
    val color: Color,
    val trailColor: Color,
    val hex: String,
    val sinkQuote: String,
    val bumpQuote: String
)

object GolfAvatars {
    val all: List<PetAvatar> = listOf(
        PetAvatar(
            id = 0, drawableRes = R.drawable.golf_avatar_0, emoji = "🌸",
            label = "桃桃", title = "软糯甜心",
            skillName = "丝滑过沙", skillDesc = "沙坑阻力减半",
            color = Color(0xFFF472B6), trailColor = Color(0xFFFBCFE8), hex = "#F472B6",
            sinkQuote = "轻轻松松，一杆入魂~", bumpQuote = "不好意思借过一下呀~"
        ),
        PetAvatar(
            id = 1, drawableRes = R.drawable.golf_avatar_1, emoji = "💚",
            label = "绯凛", title = "高岭女神",
            skillName = "精准吸洞", skillDesc = "洞口吸附范围+25%",
            color = Color(0xFF34D399), trailColor = Color(0xFFA7F3D0), hex = "#34D399",
            sinkQuote = "优雅收杆，从不失手。", bumpQuote = "抱歉，挡到我路线了~"
        ),
        PetAvatar(
            id = 2, drawableRes = R.drawable.golf_avatar_2, emoji = "⚡",
            label = "阿驰", title = "王牌球手",
            skillName = "疾风冲刺", skillDesc = "加速带推力+25%",
            color = Color(0xFF38BDF8), trailColor = Color(0xFFBAE6FD), hex = "#38BDF8",
            sinkQuote = "全速冲线，全场欢呼！", bumpQuote = "接招！王牌撞击来啦！"
        ),
        PetAvatar(
            id = 3, drawableRes = R.drawable.golf_avatar_3, emoji = "🎀",
            label = "小满", title = "元气甜妹",
            skillName = "Q弹护体", skillDesc = "撞墙/蘑菇弹性更强",
            color = Color(0xFFC084FC), trailColor = Color(0xFFE9D5FF), hex = "#C084FC",
            sinkQuote = "耶！可爱就是实力✨", bumpQuote = "呀！不小心把你弹飞啦~"
        ),
        PetAvatar(
            id = 4, drawableRes = R.drawable.golf_avatar_4, emoji = "🕶️",
            label = "雷欧", title = "潮流主理人",
            skillName = "重磅撞飞", skillDesc = "撞球击飞力度+28%",
            color = Color(0xFF818CF8), trailColor = Color(0xFFC7D2FE), hex = "#818CF8",
            sinkQuote = "这杆走位，满分设计感！", bumpQuote = "起飞吧您嘞💥"
        ),
        PetAvatar(
            id = 5, drawableRes = R.drawable.golf_avatar_5, emoji = "🧊",
            label = "陆枫", title = "果岭绅士",
            skillName = "冰面稳控", skillDesc = "冰面控球更稳不打滑",
            color = Color(0xFF60A5FA), trailColor = Color(0xFFBFDBFE), hex = "#60A5FA",
            sinkQuote = "风度与精准，缺一不可。", bumpQuote = "承让了，借力打力~"
        ),
        PetAvatar(
            id = 6, drawableRes = R.drawable.golf_avatar_6, emoji = "👑",
            label = "琉璃", title = "鎏金名媛",
            skillName = "弧线魔法", skillDesc = "挥杆弧线幅度+35%",
            color = Color(0xFFF59E0B), trailColor = Color(0xFFFDE68A), hex = "#F59E0B",
            sinkQuote = "完美弧线，天生主角👑", bumpQuote = "闪开啦，别蹭花我的球~"
        ),
        PetAvatar(
            id = 7, drawableRes = R.drawable.golf_avatar_7, emoji = "🐾",
            label = "皮皮", title = "家族吉祥物",
            skillName = "幸运吸纳", skillDesc = "高速球也更容易吃进洞",
            color = Color(0xFFFB923C), trailColor = Color(0xFFFED7AA), hex = "#FB923C",
            sinkQuote = "汪呜！好运爆棚进洞啦！", bumpQuote = "皮皮冲撞，汪汪开路！"
        )
    )

    fun byId(id: Int): PetAvatar = all[((id % all.size) + all.size) % all.size]
}

data class Vec2(val x: Float, val y: Float)

data class RectZone(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

data class BoostPad(
    val zone: RectZone,
    val dirX: Float,
    val dirY: Float,
    val force: Float = 1500f
)

data class RoundBumper(
    val x: Float,
    val y: Float,
    val radius: Float,
    val bounceBoost: Float = 1.25f
)

data class PortalPair(
    val ax: Float,
    val ay: Float,
    val bx: Float,
    val by: Float,
    val radius: Float = 30f
)

/**
 * 旋转风车或往复移动障碍板（60fps 实时更新世界坐标）。
 */
data class MovingWall(
    val pivotX: Float,
    val pivotY: Float,
    val halfLength: Float,
    val thickness: Float,
    val angularSpeed: Float = 0f, // rad/s，非 0 为旋转风车
    val slideAmpX: Float = 0f,    // 往复平移幅度 X
    val slideAmpY: Float = 0f,    // 往复平移幅度 Y
    val slideSpeed: Float = 0f,   // rad/s
    val phaseOffset: Float = 0f
)

data class GolfCourse(
    val number: Int,
    val name: String,
    val subtitle: String,
    val par: Int,
    val bgTop: Color,
    val bgBottom: Color,
    val turfLight: Color,
    val turfDark: Color,
    val bounds: RectZone,
    val teeX: Float,
    val teeY: Float,
    val holeX: Float,
    val holeY: Float,
    val walls: List<RectZone> = emptyList(),
    val waterZones: List<RectZone> = emptyList(),
    val sandZones: List<RectZone> = emptyList(),
    val iceZones: List<RectZone> = emptyList(),
    val boostPads: List<BoostPad> = emptyList(),
    val bumpers: List<RoundBumper> = emptyList(),
    val portals: List<PortalPair> = emptyList(),
    val movingWalls: List<MovingWall> = emptyList()
)

data class GolfPlayerState(
    val id: String,
    val name: String,
    val avatarId: Int,
    val connected: Boolean = true,
    val x: Float = 0f,
    val y: Float = 0f,
    val vx: Float = 0f,
    val vy: Float = 0f,
    val spin: Float = 0f,
    val lastSafeX: Float = 0f,
    val lastSafeY: Float = 0f,
    val aimAngle: Float = 0f,       // radians
    val isCharging: Boolean = false,
    val chargePower: Float = 0f,    // 0..1
    val strokesThisHole: Int = 0,
    val totalStrokes: Int = 0,
    val holeInOnes: Int = 0,
    val bumpsCaused: Int = 0,
    val waterSplashes: Int = 0,
    val sunk: Boolean = false,
    val sunkOrder: Int = 0,
    val sinkAnimProgress: Float = 0f, // 0..1
    val portalCooldown: Float = 0f,
    val dizzyTimer: Float = 0f,       // 被撞击或落水后触发晕眩 × × 表情
    val trail: List<Vec2> = emptyList(),
    val emote: String? = null,
    val emoteTimer: Float = 0f
) {
    val avatar: PetAvatar get() = GolfAvatars.byId(avatarId)
    val isMoving: Boolean get() = (vx * vx + vy * vy) > 225f // > 15 px/s
}

data class GolfParticle(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val radius: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class FloatingCallout(
    val text: String,
    val x: Float,
    val y: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class GolfSnapshot(
    val phase: GolfPhase = GolfPhase.LOBBY,
    val playMode: GolfPlayMode = GolfPlayMode.TURN_BASED,
    val activePlayerId: String? = null,
    val turnSecondsLeft: Float = 25f,
    val courseIndex: Int = 0,
    val totalCourses: Int = 9,
    val course: GolfCourse = GolfCourses.all.first(),
    val players: List<GolfPlayerState> = emptyList(),
    val particles: List<GolfParticle> = emptyList(),
    val callouts: List<FloatingCallout> = emptyList(),
    val elapsedSec: Float = 0f,
    val holeCountdownSec: Float = -1f, // 第一人进洞后启动 25 秒冲刺倒计时
    val screenShake: Float = 0f,
    val summarySecondsLeft: Int = 0
)

data class DiscoveredTvHost(
    val host: String,
    val port: Int,
    val roomName: String,
    val playerCount: Int,
    val lastSeenMs: Long
)
