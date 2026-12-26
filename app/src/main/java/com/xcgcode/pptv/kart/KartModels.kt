package com.xcgcode.pptv.kart

import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import com.xcgcode.pptv.R

enum class KartPhase {
    LOBBY,
    COUNTDOWN,
    RACING,
    PODIUM
}

enum class KartTheme {
    AZURE_COAST,
    SAKURA_VALLEY,
    NEON_TOKYO,
    AURORA_GLACIER
}

enum class KartItemType(
    val emoji: String,
    val label: String,
    val accentHex: String
) {
    NITRO("🚀", "超级氮气", "#38BDF8"),
    BANANA("🍌", "香蕉皮", "#FACC15"),
    MISSILE("🎯", "追踪导弹", "#FB7185"),
    SHIELD("🛡️", "极光护盾", "#34D399"),
    LIGHTNING("⚡", "全场闪电", "#C084FC")
}

data class KartAvatar(
    val id: Int,
    @DrawableRes val drawableRes: Int,
    val label: String,
    val title: String,
    val perkName: String,
    val perkDesc: String,
    val bodyColor: Color,
    val accentColor: Color,
    val hex: String,
    val topSpeedMult: Float,
    val accelMult: Float,
    val driftTurboMult: Float,
    val winQuote: String
)

object KartAvatars {
    val all: List<KartAvatar> = listOf(
        KartAvatar(
            id = 0, drawableRes = R.drawable.golf_avatar_0,
            label = "桃桃", title = "甜心车手",
            perkName = "丝滑起跑", perkDesc = "起步加速更快，过弯稳健",
            bodyColor = Color(0xFFF472B6), accentColor = Color(0xFFFCE7F3), hex = "#F472B6",
            topSpeedMult = 1.00f, accelMult = 1.08f, driftTurboMult = 1.04f,
            winQuote = "优雅过弯，第一名拿下~"
        ),
        KartAvatar(
            id = 1, drawableRes = R.drawable.golf_avatar_1,
            label = "绯凛", title = "冰山女皇",
            perkName = "极速直道", perkDesc = "最高极速+4%，直道制霸",
            bodyColor = Color(0xFF10B981), accentColor = Color(0xFFA7F3D0), hex = "#10B981",
            topSpeedMult = 1.04f, accelMult = 1.00f, driftTurboMult = 1.02f,
            winQuote = "抱歉，你们只能看我尾灯。"
        ),
        KartAvatar(
            id = 2, drawableRes = R.drawable.golf_avatar_2,
            label = "阿驰", title = "漂移王牌",
            perkName = "紫火漂移", perkDesc = "漂移蓄力更快，出弯爆发强",
            bodyColor = Color(0xFF0EA5E9), accentColor = Color(0xFFBAE6FD), hex = "#0EA5E9",
            topSpeedMult = 1.01f, accelMult = 1.02f, driftTurboMult = 1.12f,
            winQuote = "弯道超车，帅就完事了！"
        ),
        KartAvatar(
            id = 3, drawableRes = R.drawable.golf_avatar_3,
            label = "小满", title = "元气甜妹",
            perkName = "元气冲刺", perkDesc = "加速带与氮气持续更久",
            bodyColor = Color(0xFFA855F7), accentColor = Color(0xFFE9D5FF), hex = "#A855F7",
            topSpeedMult = 1.00f, accelMult = 1.06f, driftTurboMult = 1.08f,
            winQuote = "耶！今天也是全速元气满满✨"
        ),
        KartAvatar(
            id = 4, drawableRes = R.drawable.golf_avatar_4,
            label = "雷欧", title = "街头主理人",
            perkName = "重装碰撞", perkDesc = "极速强劲，车身稳如泰山",
            bodyColor = Color(0xFF6366F1), accentColor = Color(0xFFC7D2FE), hex = "#6366F1",
            topSpeedMult = 1.035f, accelMult = 1.01f, driftTurboMult = 1.03f,
            winQuote = "贴地飞行，这就是街头节奏！"
        ),
        KartAvatar(
            id = 5, drawableRes = R.drawable.golf_avatar_5,
            label = "陆枫", title = "赛道绅士",
            perkName = "全能平衡", perkDesc = "速度、加速、漂移全能均衡",
            bodyColor = Color(0xFF3B82F6), accentColor = Color(0xFFBFDBFE), hex = "#3B82F6",
            topSpeedMult = 1.02f, accelMult = 1.04f, driftTurboMult = 1.05f,
            winQuote = "精准走线，冠军实至名归。"
        ),
        KartAvatar(
            id = 6, drawableRes = R.drawable.golf_avatar_6,
            label = "琉璃", title = "鎏金公主",
            perkName = "鎏金氮气", perkDesc = "氮气爆发与漂移手感俱佳",
            bodyColor = Color(0xFFF59E0B), accentColor = Color(0xFFFEF3C7), hex = "#F59E0B",
            topSpeedMult = 1.02f, accelMult = 1.03f, driftTurboMult = 1.10f,
            winQuote = "闪耀全场，天生主角👑"
        ),
        KartAvatar(
            id = 7, drawableRes = R.drawable.golf_avatar_7,
            label = "皮皮", title = "家族吉祥物",
            perkName = "全地形越野", perkDesc = "压草地减速更少，逆风翻盘",
            bodyColor = Color(0xFFFB923C), accentColor = Color(0xFFFFEDD5), hex = "#FB923C",
            topSpeedMult = 1.01f, accelMult = 1.07f, driftTurboMult = 1.06f,
            winQuote = "汪呜！皮皮第一个冲线啦！"
        )
    )

    fun byId(id: Int): KartAvatar = all[((id % all.size) + all.size) % all.size]
}

data class Vec2(val x: Float, val y: Float)

data class SplineSample(
    val x: Float,
    val y: Float,
    val tx: Float, // 单位切向 X
    val ty: Float, // 单位切向 Y
    val nx: Float, // 单位法向 X（右侧）
    val ny: Float, // 单位法向 Y
    val progress: Float // 0..1 赛道进度
)

data class TrackBoostPad(
    val x: Float,
    val y: Float,
    val angleRad: Float,
    val length: Float = 66f,
    val width: Float = 36f
)

data class TrackItemBox(
    val id: Int,
    val x: Float,
    val y: Float,
    val respawnTimer: Float = 0f // 0 表示可用
)

data class TrackProp(
    val x: Float,
    val y: Float,
    val radius: Float,
    val kind: Int // 0=树, 1=建筑/别墅/木屋, 2=船/浮标/灯柱, 3=轮胎堆
)

data class KartTrack(
    val index: Int,
    val name: String,
    val subtitle: String,
    val badge: String,
    val theme: KartTheme,
    val roadHalfWidth: Float,
    val laps: Int,
    val samples: List<SplineSample>,
    val boostPads: List<TrackBoostPad>,
    val itemBoxes: List<TrackItemBox>,
    val props: List<TrackProp>,
    val totalLength: Float
)

data class KartRacerState(
    val id: String,
    val name: String,
    val avatarId: Int,
    val isBot: Boolean = false,
    val connected: Boolean = true,
    val x: Float = 0f,
    val y: Float = 0f,
    val heading: Float = 0f,       // 车身朝向 rad
    val speed: Float = 0f,         // px/s
    val steerInput: Float = 0f,    // -1..1
    val driftHeld: Boolean = false,
    val driftDir: Int = 0,         // -1 左漂, 0 正常, 1 右漂
    val driftCharge: Float = 0f,   // 0..1.5s，>=0.45 蓝火，>=1.0 紫火
    val boostTimer: Float = 0f,    // 剩余加速时长 s
    val shieldTimer: Float = 0f,   // 剩余护盾时长 s
    val spinoutTimer: Float = 0f,  // 被香蕉/导弹击中旋转失控 s
    val shockTimer: Float = 0f,    // 被闪电劈中减速 s
    val item: KartItemType? = null,
    val lap: Int = 1,              // 1..laps
    val splineIndex: Int = 0,
    val lastProgress: Float = 0f,
    val raceScore: Float = 0f,     // lap + progress 用于实时排名
    val rank: Int = 1,
    val finished: Boolean = false,
    val finishTimeSec: Float = 0f,
    val driftTurbosCount: Int = 0,
    val hitsLanded: Int = 0,
    val bananasHit: Int = 0,
    val emote: String? = null,
    val emoteTimer: Float = 0f,
    val offRoad: Boolean = false,
    val botLaneOffset: Float = 0f
) {
    val avatar: KartAvatar get() = KartAvatars.byId(avatarId)
}

data class DroppedBanana(
    val id: Int,
    val ownerId: String,
    val x: Float,
    val y: Float,
    val armTimer: Float = 0.55f // 刚扔出 0.55s 内不误伤自己
)

data class HomingMissile(
    val id: Int,
    val ownerId: String,
    val targetId: String,
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val life: Float = 6.5f
)

data class SkidMark(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val color: Color,
    val alpha: Float
)

data class KartParticle(
    val x: Float,
    val y: Float,
    val vx: Float,
    val vy: Float,
    val radius: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class KartCallout(
    val text: String,
    val x: Float,
    val y: Float,
    val color: Color,
    val life: Float,
    val maxLife: Float
)

data class KartSnapshot(
    val phase: KartPhase = KartPhase.LOBBY,
    val trackIndex: Int = 0,
    val track: KartTrack = KartTracks.all.first(),
    val fillBots: Boolean = true,
    val countdownValue: Int = 3, // 3, 2, 1, 0(GO!)
    val raceTimeSec: Float = 0f,
    val elapsedSec: Float = 0f,
    val racers: List<KartRacerState> = emptyList(),
    val itemBoxes: List<TrackItemBox> = KartTracks.all.first().itemBoxes,
    val bananas: List<DroppedBanana> = emptyList(),
    val missiles: List<HomingMissile> = emptyList(),
    val skidMarks: List<SkidMark> = emptyList(),
    val particles: List<KartParticle> = emptyList(),
    val callouts: List<KartCallout> = emptyList(),
    val screenShake: Float = 0f,
    val lightningFlash: Float = 0f
)
