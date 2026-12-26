package com.xcgcode.pptv.game

import androidx.compose.ui.graphics.Color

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
    val emoji: String,
    val label: String,
    val color: Color,
    val hex: String
)

object GolfAvatars {
    val all: List<PetAvatar> = listOf(
        PetAvatar(0, "🦫", "卡皮巴拉", Color(0xFFF59E0B), "#F59E0B"),
        PetAvatar(1, "🐱", "奶酪橘猫", Color(0xFFFB7185), "#FB7185"),
        PetAvatar(2, "🐶", "元气柴犬", Color(0xFF38BDF8), "#38BDF8"),
        PetAvatar(3, "🐰", "蜜桃小兔", Color(0xFFF472B6), "#F472B6"),
        PetAvatar(4, "🐻", "焦糖小熊", Color(0xFFA78BFA), "#A78BFA"),
        PetAvatar(5, "🐧", "冰爽企鹅", Color(0xFF34D399), "#34D399"),
        PetAvatar(6, "🦊", "闪电狐狸", Color(0xFFFB923C), "#FB923C"),
        PetAvatar(7, "🐼", "功夫熊猫", Color(0xFF60A5FA), "#60A5FA")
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
