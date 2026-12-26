package com.xcgcode.pptv.game

import androidx.compose.ui.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/**
 * 电视端 60fps 体感高尔夫主机引擎：
 * - 统一管理局域网 WebSocket 服务 + UDP 自动发现 + 2~12 人联机房间；
 * - 4 子步精确物理引擎（草坪/冰面/沙坑/水塘/加速带/旋转风车/移动闸门/传送门/弹性柱/球撞球互坑）；
 * - 实时同步状态与精准触觉反馈（撞墙/撞球/落水/传送/进洞）回传到每台手机。
 */
class GolfGameController(
    private val scope: CoroutineScope,
    private val avatarByteProvider: (Int) -> ByteArray? = { null }
) {
    private val soundEngine = GolfSoundEngine(scope)
    private val lock = Any()

    private val _snapshot = MutableStateFlow(GolfSnapshot())
    val snapshot: StateFlow<GolfSnapshot> = _snapshot.asStateFlow()

    private val _serverAddress = MutableStateFlow<Pair<String, Int>?>(null)
    val serverAddress: StateFlow<Pair<String, Int>?> = _serverAddress.asStateFlow()

    private val playersById = LinkedHashMap<String, GolfPlayerState>()
    private val clientToPlayerId = ConcurrentHashMap<String, String>()
    private val playerToClientId = ConcurrentHashMap<String, String>()

    private var phase = GolfPhase.LOBBY
    private var playMode = GolfPlayMode.TURN_BASED
    private var activePlayerId: String? = null
    private var turnTimerSec = 25f
    private var waitingForShotSettle = false
    private var settleTimerSec = 0f
    private var courseIndex = 0
    private var elapsedSec = 0f
    private var holeCountdownSec = -1f
    private var summaryRemainingSec = 0f
    private var screenShake = 0f
    private var sunkCounter = 0

    private val particles = mutableListOf<GolfParticle>()
    private val callouts = mutableListOf<FloatingCallout>()

    private var loopJob: Job? = null
    private var discoveryJob: Job? = null
    private var lastClientSyncMs = 0L

    private val lanServer = GolfLanServer(
        scope = scope,
        onClientMessage = { clientId, text -> handleIncomingMessage(clientId, text) },
        onClientDisconnected = { clientId -> handleClientDisconnected(clientId) },
        avatarByteProvider = avatarByteProvider
    )

    fun startHost() {
        stopHost()
        synchronized(lock) {
            phase = GolfPhase.LOBBY
            courseIndex = 0
            elapsedSec = 0f
            holeCountdownSec = -1f
            summaryRemainingSec = 0f
            screenShake = 0f
            sunkCounter = 0
            particles.clear()
            callouts.clear()
            playersById.clear()
            clientToPlayerId.clear()
            playerToClientId.clear()
        }
        publishSnapshot()

        scope.launch {
            val bound = lanServer.start()
            _serverAddress.value = bound
            if (bound != null) {
                discoveryJob = GolfDiscovery.startTvBroadcaster(
                    scope = scope,
                    ipProvider = { lanServer.boundIp },
                    portProvider = { lanServer.boundPort },
                    playerCountProvider = { synchronized(lock) { playersById.count { it.value.connected } } }
                )
            }
        }
        startPhysicsLoop()
    }

    fun stopHost() {
        loopJob?.cancel()
        loopJob = null
        discoveryJob?.cancel()
        discoveryJob = null
        lanServer.stop()
        _serverAddress.value = null
    }

    fun togglePlayMode() {
        synchronized(lock) {
            playMode = if (playMode == GolfPlayMode.TURN_BASED) {
                GolfPlayMode.SIMULTANEOUS
            } else {
                GolfPlayMode.TURN_BASED
            }
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    /**
     * 电视端直接开局（若暂时没人加入，允许加一名演示体验球或等手机加入）。
     */
    fun startMatch() {
        synchronized(lock) {
            if (playersById.isEmpty()) return
            courseIndex = 0
            for (id in playersById.keys.toList()) {
                val p = playersById[id] ?: continue
                playersById[id] = p.copy(
                    totalStrokes = 0,
                    holeInOnes = 0,
                    bumpsCaused = 0,
                    waterSplashes = 0
                )
            }
            setupCourseLocked(0)
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun startSoloPracticeIfEmpty() {
        synchronized(lock) {
            if (playersById.isEmpty()) {
                val id = "tv_demo"
                playersById[id] = GolfPlayerState(id = id, name = "客厅演示", avatarId = 0, connected = true)
            }
        }
        startMatch()
    }

    fun nextHoleNow() {
        synchronized(lock) {
            if (phase == GolfPhase.LOBBY) {
                if (playersById.isNotEmpty()) setupCourseLocked(0)
                return@synchronized
            }
            if (phase == GolfPhase.PODIUM) {
                courseIndex = 0
                for ((id, p) in playersById) {
                    playersById[id] = p.copy(
                        totalStrokes = 0,
                        holeInOnes = 0,
                        bumpsCaused = 0,
                        waterSplashes = 0
                    )
                }
                setupCourseLocked(0)
                return@synchronized
            }
            if (courseIndex + 1 < GolfCourses.all.size) {
                courseIndex++
                setupCourseLocked(courseIndex)
            } else {
                phase = GolfPhase.PODIUM
                spawnCelebrationBurst(GolfCourses.WORLD_W / 2f, GolfCourses.WORLD_H / 2f)
                soundEngine.playSink()
            }
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun returnToLobby() {
        synchronized(lock) {
            phase = GolfPhase.LOBBY
            holeCountdownSec = -1f
            particles.clear()
            callouts.clear()
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    private fun setupCourseLocked(idx: Int) {
        val course = GolfCourses.all[idx]
        phase = GolfPhase.PLAYING
        holeCountdownSec = -1f
        summaryRemainingSec = 0f
        sunkCounter = 0
        waitingForShotSettle = false
        settleTimerSec = 0f
        turnTimerSec = 25f
        particles.clear()
        callouts.clear()

        val list = playersById.values.toList()
        val defaultAim = atan2(course.holeY - course.teeY, course.holeX - course.teeX)
        list.forEachIndexed { i, p ->
            // 略微错开开球坐标，避免刚开局就重叠卡球
            val offsetAngle = (i * 2.0 * PI / max(1, list.size)).toFloat()
            val ring = if (list.size <= 1) 0f else 28f
            val sx = (course.teeX + cos(offsetAngle) * ring)
                .coerceIn(course.bounds.left + 32f, course.bounds.right - 32f)
            val sy = (course.teeY + sin(offsetAngle) * ring)
                .coerceIn(course.bounds.top + 32f, course.bounds.bottom - 32f)

            playersById[p.id] = p.copy(
                x = sx,
                y = sy,
                vx = 0f,
                vy = 0f,
                spin = 0f,
                lastSafeX = sx,
                lastSafeY = sy,
                aimAngle = defaultAim,
                isCharging = false,
                chargePower = 0f,
                strokesThisHole = 0,
                sunk = false,
                sunkOrder = 0,
                sinkAnimProgress = 0f,
                portalCooldown = 0f,
                trail = emptyList()
            )
        }

        // 每洞轮换先手玩家，保证公平竞技感
        activePlayerId = if (playMode == GolfPlayMode.TURN_BASED && list.isNotEmpty()) {
            list[idx % list.size].id
        } else {
            null
        }
        activePlayerId?.let { firstId ->
            playersById[firstId]?.let { fp ->
                addCalloutLocked("🎯 ${fp.name} 先手发球!", fp.x, fp.y - 34f, Color(0xFFFDE047))
            }
            sendHaptic(firstId, "MY_TURN")
        }
    }

    private fun advanceTurnLocked(): String? {
        if (playMode != GolfPlayMode.TURN_BASED) return null
        val ordered = playersById.values.toList()
        val unsunk = ordered.filter { !it.sunk }
        if (unsunk.isEmpty()) {
            activePlayerId = null
            return null
        }
        val curIdx = ordered.indexOfFirst { it.id == activePlayerId }
        var nextPlayer: GolfPlayerState? = null
        // 优先挑选在线且未进洞的下一位玩家
        for (step in 1..ordered.size) {
            val cand = ordered[(curIdx + step) % ordered.size]
            if (!cand.sunk && cand.connected) {
                nextPlayer = cand
                break
            }
        }
        if (nextPlayer == null) {
            nextPlayer = unsunk.first()
        }
        activePlayerId = nextPlayer.id
        turnTimerSec = 25f
        waitingForShotSettle = false
        settleTimerSec = 0f
        // 清除非当前轮次玩家的残留蓄力态
        for (id in playersById.keys.toList()) {
            val p = playersById[id] ?: continue
            if (id != activePlayerId && (p.isCharging || p.chargePower > 0f)) {
                playersById[id] = p.copy(isCharging = false, chargePower = 0f)
            }
        }
        addCalloutLocked("🎯 轮到 ${nextPlayer.name}!", nextPlayer.x, nextPlayer.y - 34f, Color(0xFFFDE047))
        return nextPlayer.id
    }

    private fun handleIncomingMessage(clientId: String, text: String) {
        runCatching {
            val obj = JSONObject(text)
            when (obj.optString("type")) {
                "join" -> {
                    val reqId = obj.optString("id").ifBlank { clientId }
                    val rawName = obj.optString("name").trim().take(8)
                    val avId = obj.optInt("avatar", playersById.size % GolfAvatars.all.size)
                    val name = rawName.ifBlank { GolfAvatars.byId(avId).label }

                    synchronized(lock) {
                        clientToPlayerId[clientId] = reqId
                        playerToClientId[reqId] = clientId
                        val existing = playersById[reqId]
                        if (existing != null) {
                            playersById[reqId] = existing.copy(
                                name = name,
                                avatarId = avId,
                                connected = true
                            )
                        } else {
                            val course = GolfCourses.all[courseIndex]
                            val defaultAim = atan2(course.holeY - course.teeY, course.holeX - course.teeX)
                            val jitterX = Random.nextFloat() * 36f - 18f
                            val jitterY = Random.nextFloat() * 36f - 18f
                            playersById[reqId] = GolfPlayerState(
                                id = reqId,
                                name = name,
                                avatarId = avId,
                                connected = true,
                                x = course.teeX + jitterX,
                                y = course.teeY + jitterY,
                                lastSafeX = course.teeX + jitterX,
                                lastSafeY = course.teeY + jitterY,
                                aimAngle = defaultAim
                            )
                        }
                    }
                    publishSnapshot()
                    syncAllClients(force = true)
                }

                "aim" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val angle = obj.optDouble("angle", 0.0).toFloat()
                    val charging = obj.optBoolean("charging", false)
                    val power = obj.optDouble("power", 0.0).toFloat().coerceIn(0f, 1f)
                    synchronized(lock) {
                        if (playMode == GolfPlayMode.TURN_BASED && phase == GolfPhase.PLAYING) {
                            if (pid != activePlayerId || waitingForShotSettle) return
                        }
                        val p = playersById[pid] ?: return
                        if (!p.sunk) {
                            playersById[pid] = p.copy(
                                aimAngle = angle,
                                isCharging = charging && !p.isMoving,
                                chargePower = if (charging && !p.isMoving) power else 0f
                            )
                        }
                    }
                }

                "swing" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val angle = obj.optDouble("angle", 0.0).toFloat()
                    val power = obj.optDouble("power", 0.5).toFloat().coerceIn(0.14f, 1f)
                    val spin = obj.optDouble("spin", 0.0).toFloat().coerceIn(-0.45f, 0.45f)
                    var struck = false
                    synchronized(lock) {
                        if (phase != GolfPhase.PLAYING) return
                        if (playMode == GolfPlayMode.TURN_BASED) {
                            if (pid != activePlayerId || waitingForShotSettle) return
                        }
                        val p = playersById[pid] ?: return
                        if (p.sunk || p.isMoving) return
                        val speed = 220f + power * 1060f
                        playersById[pid] = p.copy(
                            aimAngle = angle,
                            vx = cos(angle) * speed,
                            vy = sin(angle) * speed,
                            spin = spin * power,
                            lastSafeX = p.x,
                            lastSafeY = p.y,
                            isCharging = false,
                            chargePower = 0f,
                            strokesThisHole = p.strokesThisHole + 1,
                            totalStrokes = p.totalStrokes + 1
                        )
                        if (playMode == GolfPlayMode.TURN_BASED) {
                            waitingForShotSettle = true
                            settleTimerSec = 0f
                        }
                        spawnParticlesLocked(p.x, p.y, p.avatar.color, count = (8 + power * 12).toInt(), speed = 220f)
                        if (power > 0.85f) {
                            addCalloutLocked("🔥 全力暴击!", p.x, p.y - 26f, Color(0xFFFBBF24))
                            screenShake = max(screenShake, 5f)
                        }
                        struck = true
                    }
                    if (struck) {
                        soundEngine.playSwing(power)
                        sendHaptic(pid, "HIT")
                        syncAllClients(force = true)
                    }
                }

                "emote" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val emoji = obj.optString("emoji").take(4)
                    if (emoji.isBlank()) return
                    synchronized(lock) {
                        val p = playersById[pid] ?: return
                        playersById[pid] = p.copy(emote = emoji, emoteTimer = 2.4f)
                    }
                }

                "toggle_mode" -> togglePlayMode()
                "start", "restart" -> startMatch()
                "next_hole" -> nextHoleNow()
            }
        }
    }

    private fun handleClientDisconnected(clientId: String) {
        val pid = clientToPlayerId.remove(clientId) ?: return
        synchronized(lock) {
            if (playerToClientId[pid] == clientId) {
                playerToClientId.remove(pid)
                playersById[pid]?.let {
                    playersById[pid] = it.copy(connected = false, isCharging = false, chargePower = 0f)
                }
            }
        }
        publishSnapshot()
    }

    private fun startPhysicsLoop() {
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.Default) {
            var lastNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.04f)
                lastNs = nowNs

                stepWorld(dt)
                publishSnapshot()
                syncAllClients(force = false)
                delay(16L) // ~60fps
            }
        }
    }

    private fun stepWorld(dt: Float) {
        val hapticsToSend = mutableListOf<Pair<String, String>>()
        var playWallSound = false
        var playBumpSound = false
        var playWaterSound = false
        var playPortalSound = false
        var playSinkSound = false

        synchronized(lock) {
            elapsedSec += dt
            screenShake = max(0f, screenShake - dt * 28f)

            // 更新粒子与飘字
            updateParticlesLocked(dt)

            // 更新表情与晕眩微表情倒计时
            for (id in playersById.keys.toList()) {
                val p = playersById[id] ?: continue
                if (p.emoteTimer > 0f || p.dizzyTimer > 0f) {
                    val leftE = (p.emoteTimer - dt).coerceAtLeast(0f)
                    val leftD = (p.dizzyTimer - dt).coerceAtLeast(0f)
                    playersById[id] = p.copy(
                        emoteTimer = leftE,
                        emote = if (leftE > 0f) p.emote else null,
                        dizzyTimer = leftD
                    )
                }
            }

            if (phase == GolfPhase.HOLE_SUMMARY) {
                summaryRemainingSec -= dt
                if (summaryRemainingSec <= 0f) {
                    if (courseIndex + 1 < GolfCourses.all.size) {
                        courseIndex++
                        setupCourseLocked(courseIndex)
                    } else {
                        phase = GolfPhase.PODIUM
                        spawnCelebrationBurst(GolfCourses.WORLD_W / 2f, GolfCourses.WORLD_H / 2f)
                        playSinkSound = true
                    }
                }
                return@synchronized
            }

            if (phase != GolfPhase.PLAYING) return@synchronized

            val course = GolfCourses.all[courseIndex]
            val subSteps = 4
            val subDt = dt / subSteps
            val activeIds = playersById.keys.toList()

            repeat(subSteps) {
                // 1. 推进每颗球的运动、曲球旋转、地形摩擦、加速带与边界碰撞
                for (id in activeIds) {
                    val p = playersById[id] ?: continue
                    if (p.sunk) {
                        val anim = min(1f, p.sinkAnimProgress + subDt * 2.8f)
                        val nx = p.x + (course.holeX - p.x) * min(1f, subDt * 12f)
                        val ny = p.y + (course.holeY - p.y) * min(1f, subDt * 12f)
                        playersById[id] = p.copy(x = nx, y = ny, sinkAnimProgress = anim)
                        continue
                    }

                    var x = p.x
                    var y = p.y
                    var vx = p.vx
                    var vy = p.vy
                    var spin = p.spin
                    var portalCd = max(0f, p.portalCooldown - subDt)

                    val speed = hypot(vx, vy)
                    if (speed > 2f) {
                        // 轻微挥杆弧线效果（🦊烈焰狐狸天赋：弧线幅度 +35%）
                        if (abs(spin) > 0.01f && speed > 100f) {
                            val spinMult = if (p.avatarId == 6) 1.35f else 1.0f
                            val turn = spin * subDt * 1.15f * spinMult
                            val cs = cos(turn)
                            val sn = sin(turn)
                            val nvx = vx * cs - vy * sn
                            val nvy = vx * sn + vy * cs
                            vx = nvx
                            vy = nvy
                            spin *= (1f - subDt * 1.8f).coerceAtLeast(0f)
                        }

                        // 地形摩擦（🦫卡皮巴拉：沙坑阻力减半；🐧极地企鹅：冰面控球更稳）
                        val inIce = course.iceZones.any { it.contains(x, y) }
                        val inSand = course.sandZones.any { it.contains(x, y) }
                        val damping = when {
                            inSand -> if (p.avatarId == 0) 1.65f else 3.4f
                            inIce -> if (p.avatarId == 5) 0.48f else 0.24f
                            else -> 0.92f
                        }
                        val factor = (1f - damping * subDt).coerceAtLeast(0f)
                        vx *= factor
                        vy *= factor

                        // 低速平滑停球，防止无限慢蠕动
                        val newSpd = hypot(vx, vy)
                        if (newSpd < 16f && !inIce) {
                            vx = 0f
                            vy = 0f
                            spin = 0f
                        } else if (newSpd < 8f) {
                            vx = 0f
                            vy = 0f
                            spin = 0f
                        }
                    }

                    // 加速带（🐶元气柴犬天赋：加速带推力 +25%）
                    val boostMult = if (p.avatarId == 2) 1.25f else 1.0f
                    for (pad in course.boostPads) {
                        if (pad.zone.contains(x, y)) {
                            vx += pad.dirX * pad.force * boostMult * subDt
                            vy += pad.dirY * pad.force * boostMult * subDt
                        }
                    }

                    // 限速
                    val spdNow = hypot(vx, vy)
                    if (spdNow > 1480f) {
                        val s = 1480f / spdNow
                        vx *= s
                        vy *= s
                    }

                    x += vx * subDt
                    y += vy * subDt

                    // 外边框反弹（🐰蜜桃小兔天赋：弹性更强）
                    val wallRest = if (p.avatarId == 3) 0.92f else 0.84f
                    val r = GolfCourses.BALL_RADIUS
                    if (x - r < course.bounds.left) {
                        x = course.bounds.left + r
                        vx = abs(vx) * wallRest
                        playWallSound = true
                    } else if (x + r > course.bounds.right) {
                        x = course.bounds.right - r
                        vx = -abs(vx) * wallRest
                        playWallSound = true
                    }
                    if (y - r < course.bounds.top) {
                        y = course.bounds.top + r
                        vy = abs(vy) * wallRest
                        playWallSound = true
                    } else if (y + r > course.bounds.bottom) {
                        y = course.bounds.bottom - r
                        vy = -abs(vy) * wallRest
                        playWallSound = true
                    }

                    // 静态矩形墙碰撞
                    for (wall in course.walls) {
                        val res = resolveCircleRect(x, y, vx, vy, r, wall, restitution = wallRest)
                        if (res != null) {
                            x = res.x; y = res.y; vx = res.vx; vy = res.vy
                            playWallSound = true
                        }
                    }

                    // 旋转风车 / 往复移动闸门碰撞
                    for (mw in course.movingWalls) {
                        val res = resolveCircleMovingWall(x, y, vx, vy, r, mw, elapsedSec)
                        if (res != null) {
                            x = res.x; y = res.y; vx = res.vx; vy = res.vy
                            playWallSound = true
                            hapticsToSend.add(id to "WALL")
                        }
                    }

                    // 圆形弹性蘑菇柱碰撞（🐰蜜桃小兔弹性更足）
                    for (bumper in course.bumpers) {
                        val dx = x - bumper.x
                        val dy = y - bumper.y
                        val dist = hypot(dx, dy)
                        val minDist = r + bumper.radius
                        if (dist < minDist && dist > 0.001f) {
                            val nx = dx / dist
                            val ny = dy / dist
                            x = bumper.x + nx * minDist
                            y = bumper.y + ny * minDist
                            val dot = vx * nx + vy * ny
                            if (dot < 0f) {
                                vx -= 2f * dot * nx
                                vy -= 2f * dot * ny
                                val bBoost = bumper.bounceBoost + if (p.avatarId == 3) 0.10f else 0f
                                val boosted = max(380f, hypot(vx, vy) * bBoost).coerceAtMost(1380f)
                                val mag = hypot(vx, vy).coerceAtLeast(1f)
                                vx = (vx / mag) * boosted
                                vy = (vy / mag) * boosted
                                playBumpSound = true
                                hapticsToSend.add(id to "BUMP")
                                spawnParticlesLocked(x - nx * r, y - ny * r, p.avatar.trailColor, 8, 190f)
                            }
                        }
                    }

                    // 传送门检测
                    if (portalCd <= 0f) {
                        for (portal in course.portals) {
                            val dA = hypot(x - portal.ax, y - portal.ay)
                            val dB = hypot(x - portal.bx, y - portal.by)
                            if (dA < portal.radius) {
                                x = portal.bx
                                y = portal.by
                                portalCd = 0.55f
                                playPortalSound = true
                                hapticsToSend.add(id to "PORTAL")
                                spawnParticlesLocked(portal.ax, portal.ay, Color(0xFFC084FC), 10, 200f)
                                spawnParticlesLocked(portal.bx, portal.by, Color(0xFFFBBF24), 12, 220f)
                                addCalloutLocked("✨ 空间跃迁!", x, y - 24f, Color(0xFFE879F9))
                                break
                            } else if (dB < portal.radius) {
                                x = portal.ax
                                y = portal.ay
                                portalCd = 0.55f
                                playPortalSound = true
                                hapticsToSend.add(id to "PORTAL")
                                spawnParticlesLocked(portal.bx, portal.by, Color(0xFFFBBF24), 10, 200f)
                                spawnParticlesLocked(portal.ax, portal.ay, Color(0xFFC084FC), 12, 220f)
                                break
                            }
                        }
                    }

                    // 水塘落水检测（退回上一杆安全点 + 罚 1 杆）
                    if (course.waterZones.any { it.contains(x, y) }) {
                        spawnParticlesLocked(x, y, Color(0xFF38BDF8), 16, 240f)
                        addCalloutLocked("💦 扑通! +1杆", x, y - 24f, Color(0xFF7DD3FC))
                        x = p.lastSafeX
                        y = p.lastSafeY
                        vx = 0f
                        vy = 0f
                        spin = 0f
                        playWaterSound = true
                        hapticsToSend.add(id to "WATER")
                        playersById[id] = p.copy(
                            x = x,
                            y = y,
                            vx = 0f,
                            vy = 0f,
                            spin = 0f,
                            strokesThisHole = p.strokesThisHole + 1,
                            totalStrokes = p.totalStrokes + 1,
                            waterSplashes = p.waterSplashes + 1,
                            portalCooldown = 0.3f,
                            dizzyTimer = 1.2f,
                            trail = emptyList()
                        )
                        continue
                    }

                    // 球洞吸球与进洞判定（🐱奶酪橘猫：吸洞+25%；🐼功夫熊猫：高速吃球更稳）
                    val dxCup = course.holeX - x
                    val dyCup = course.holeY - y
                    val distCup = hypot(dxCup, dyCup)
                    val pullRadius = if (p.avatarId == 1) GolfCourses.CUP_RADIUS + 18f else GolfCourses.CUP_RADIUS + 8f
                    val maxSinkSpeed = if (p.avatarId == 7) 840f else 680f
                    if (distCup < pullRadius) {
                        val curSpeed = hypot(vx, vy)
                        if (distCup < GolfCourses.CUP_RADIUS * 0.90f && curSpeed < maxSinkSpeed) {
                            sunkCounter++
                            val isHoleInOne = p.strokesThisHole == 1
                            val label = when {
                                isHoleInOne -> "🏆 一杆进洞!! ${p.avatar.sinkQuote}"
                                p.strokesThisHole < course.par -> "🦅 小鸟球! ${p.avatar.sinkQuote}"
                                p.strokesThisHole == course.par -> "✨ 标准杆! ${p.avatar.sinkQuote}"
                                else -> "⛳ 进洞! ${p.avatar.sinkQuote}"
                            }
                            playersById[id] = p.copy(
                                x = course.holeX,
                                y = course.holeY,
                                vx = 0f,
                                vy = 0f,
                                spin = 0f,
                                sunk = true,
                                sunkOrder = sunkCounter,
                                sinkAnimProgress = 0.1f,
                                holeInOnes = p.holeInOnes + if (isHoleInOne) 1 else 0,
                                isCharging = false,
                                chargePower = 0f
                            )
                            playSinkSound = true
                            hapticsToSend.add(id to "SINK")
                            spawnCelebrationBurst(course.holeX, course.holeY)
                            addCalloutLocked("${p.name}：$label", course.holeX, course.holeY - 40f, Color(0xFFFDE047))
                            if (holeCountdownSec < 0f) {
                                holeCountdownSec = 25f
                            }
                            continue
                        } else if (distCup > 0.01f && curSpeed < 540f) {
                            val pull = (if (p.avatarId == 1) 360f else 280f) * subDt
                            vx += (dxCup / distCup) * pull
                            vy += (dyCup / distCup) * pull
                        }
                    }

                    playersById[id] = p.copy(
                        x = x,
                        y = y,
                        vx = vx,
                        vy = vy,
                        spin = spin,
                        portalCooldown = portalCd
                    )
                }

                // 2. 球撞球完全弹性碰撞（全家客厅爆笑互坑核心！）
                for (i in 0 until activeIds.size) {
                    val a = playersById[activeIds[i]] ?: continue
                    if (a.sunk) continue
                    for (j in i + 1 until activeIds.size) {
                        val b = playersById[activeIds[j]] ?: continue
                        if (b.sunk) continue
                        val dx = b.x - a.x
                        val dy = b.y - a.y
                        val dist = hypot(dx, dy)
                        val minDist = GolfCourses.BALL_RADIUS * 2f
                        if (dist < minDist && dist > 0.001f) {
                            val nx = dx / dist
                            val ny = dy / dist
                            val overlap = (minDist - dist) * 0.5f + 0.5f
                            val ax = a.x - nx * overlap
                            val ay = a.y - ny * overlap
                            val bx = b.x + nx * overlap
                            val by = b.y + ny * overlap

                            val rvx = b.vx - a.vx
                            val rvy = b.vy - a.vy
                            val velAlongNormal = rvx * nx + rvy * ny
                            if (velAlongNormal < 0f) {
                                val impulse = -(1f + 0.94f) * velAlongNormal * 0.5f
                                val spdA = hypot(a.vx, a.vy)
                                val spdB = hypot(b.vx, b.vy)
                                val strongHit = abs(velAlongNormal) > 130f
                                // 🐻焦糖小熊天赋：撞击对手时击飞力度 +28%
                                val aBoost = if (b.avatarId == 4 && spdB > spdA) 1.28f else 1.0f
                                val bBoost = if (a.avatarId == 4 && spdA > spdB) 1.28f else 1.0f
                                val avx = a.vx - impulse * nx * aBoost
                                val avy = a.vy - impulse * ny * aBoost
                                val bvx = b.vx + impulse * nx * bBoost
                                val bvy = b.vy + impulse * ny * bBoost

                                playersById[a.id] = a.copy(
                                    x = ax, y = ay, vx = avx, vy = avy,
                                    dizzyTimer = if (strongHit) 1.15f else a.dizzyTimer,
                                    bumpsCaused = a.bumpsCaused + if (strongHit && spdA > spdB) 1 else 0
                                )
                                playersById[b.id] = b.copy(
                                    x = bx, y = by, vx = bvx, vy = bvy,
                                    dizzyTimer = if (strongHit) 1.15f else b.dizzyTimer,
                                    bumpsCaused = b.bumpsCaused + if (strongHit && spdB > spdA) 1 else 0
                                )

                                if (strongHit) {
                                    playBumpSound = true
                                    screenShake = max(screenShake, 4.5f)
                                    hapticsToSend.add(a.id to "BUMP")
                                    hapticsToSend.add(b.id to "BUMP")
                                    val mx = (ax + bx) * 0.5f
                                    val my = (ay + by) * 0.5f
                                    val striker = if (spdA >= spdB) a else b
                                    spawnParticlesLocked(mx, my, striker.avatar.trailColor, 12, 230f)
                                    addCalloutLocked("💥 ${striker.avatar.bumpQuote}", mx, my - 22f, Color(0xFFFCA5A5))
                                }
                            } else {
                                playersById[a.id] = a.copy(x = ax, y = ay)
                                playersById[b.id] = b.copy(x = bx, y = by)
                            }
                        }
                    }
                }
            }

            // 更新炫酷角色专属运动拖尾与星光粒子
            for (id in activeIds) {
                val p = playersById[id] ?: continue
                if (!p.sunk && p.isMoving) {
                    val nextTrail = (p.trail + Vec2(p.x, p.y)).takeLast(14)
                    playersById[id] = p.copy(trail = nextTrail)
                    if (hypot(p.vx, p.vy) > 420f && Random.nextFloat() < 0.38f) {
                        spawnParticlesLocked(p.x, p.y, p.avatar.trailColor, count = 1, speed = 55f)
                    }
                } else if (p.trail.isNotEmpty()) {
                    playersById[id] = p.copy(trail = p.trail.drop(1))
                }
            }

            // 推进回合切换与本洞结束判定
            val allPlayers = playersById.values.toList()
            val allSunk = allPlayers.isNotEmpty() && allPlayers.all { it.sunk }

            if (playMode == GolfPlayMode.TURN_BASED && !allSunk && allPlayers.isNotEmpty()) {
                val anyBallMoving = allPlayers.any { !it.sunk && it.isMoving }
                if (waitingForShotSettle) {
                    if (!anyBallMoving) {
                        settleTimerSec += dt
                        if (settleTimerSec >= 0.45f) {
                            val nextId = advanceTurnLocked()
                            if (nextId != null) {
                                hapticsToSend.add(nextId to "MY_TURN")
                            }
                        }
                    } else {
                        settleTimerSec = 0f
                    }
                } else {
                    val active = playersById[activePlayerId]
                    if (active == null || active.sunk || (!active.connected && allPlayers.any { !it.sunk && it.connected })) {
                        val nextId = advanceTurnLocked()
                        if (nextId != null) hapticsToSend.add(nextId to "MY_TURN")
                    } else {
                        turnTimerSec = max(0f, turnTimerSec - dt)
                        if (turnTimerSec <= 0f) {
                            if (allPlayers.count { !it.sunk } > 1) {
                                addCalloutLocked("⏰ 超时换人", active.x, active.y - 28f, Color(0xFFFCA5A5))
                                val nextId = advanceTurnLocked()
                                if (nextId != null) hapticsToSend.add(nextId to "MY_TURN")
                            } else {
                                turnTimerSec = 25f
                            }
                        }
                    }
                }
            } else if (playMode == GolfPlayMode.SIMULTANEOUS) {
                if (holeCountdownSec >= 0f) {
                    holeCountdownSec = max(0f, holeCountdownSec - dt)
                }
            }

            if (allSunk || (playMode == GolfPlayMode.SIMULTANEOUS && holeCountdownSec == 0f && allPlayers.isNotEmpty())) {
                // 超时未进洞按 Par + 4 结算
                val maxCap = course.par + 4
                for (id in playersById.keys.toList()) {
                    val p = playersById[id] ?: continue
                    if (!p.sunk) {
                        val penalty = (maxCap - p.strokesThisHole).coerceAtLeast(1)
                        playersById[id] = p.copy(
                            strokesThisHole = p.strokesThisHole + penalty,
                            totalStrokes = p.totalStrokes + penalty,
                            vx = 0f,
                            vy = 0f
                        )
                    }
                }
                phase = GolfPhase.HOLE_SUMMARY
                summaryRemainingSec = 3.8f
                holeCountdownSec = -1f
                activePlayerId = null
                waitingForShotSettle = false
            }
        }

        if (playSinkSound) soundEngine.playSink()
        else if (playBumpSound) soundEngine.playBump()
        else if (playPortalSound) soundEngine.playPortal()
        else if (playWaterSound) soundEngine.playWater()
        else if (playWallSound) soundEngine.playWall()

        for ((pid, kind) in hapticsToSend.distinct()) {
            sendHaptic(pid, kind)
        }
    }

    private data class CollisionOut(val x: Float, val y: Float, val vx: Float, val vy: Float)

    private fun resolveCircleRect(
        cx: Float, cy: Float, vx: Float, vy: Float, r: Float,
        rect: RectZone, restitution: Float
    ): CollisionOut? {
        val closestX = cx.coerceIn(rect.left, rect.right)
        val closestY = cy.coerceIn(rect.top, rect.bottom)
        val dx = cx - closestX
        val dy = cy - closestY
        val distSq = dx * dx + dy * dy
        if (distSq >= r * r) return null

        val dist = hypot(dx, dy)
        val nx: Float
        val ny: Float
        val push: Float
        if (dist > 0.001f) {
            nx = dx / dist
            ny = dy / dist
            push = r - dist
        } else {
            val leftPen = cx - rect.left
            val rightPen = rect.right - cx
            val topPen = cy - rect.top
            val botPen = rect.bottom - cy
            val m = min(min(leftPen, rightPen), min(topPen, botPen))
            when (m) {
                leftPen -> { nx = -1f; ny = 0f; push = leftPen + r }
                rightPen -> { nx = 1f; ny = 0f; push = rightPen + r }
                topPen -> { nx = 0f; ny = -1f; push = topPen + r }
                else -> { nx = 0f; ny = 1f; push = botPen + r }
            }
        }
        val outX = cx + nx * push
        val outY = cy + ny * push
        val dot = vx * nx + vy * ny
        val outVx = if (dot < 0f) vx - (1f + restitution) * dot * nx else vx
        val outVy = if (dot < 0f) vy - (1f + restitution) * dot * ny else vy
        return CollisionOut(outX, outY, outVx, outVy)
    }

    private fun resolveCircleMovingWall(
        cx: Float, cy: Float, vx: Float, vy: Float, r: Float,
        mw: MovingWall, timeSec: Float
    ): CollisionOut? {
        val angle = mw.angularSpeed * timeSec + mw.phaseOffset
        val centerX = mw.pivotX + sin(mw.slideSpeed * timeSec + mw.phaseOffset) * mw.slideAmpX
        val centerY = mw.pivotY + sin(mw.slideSpeed * timeSec + mw.phaseOffset) * mw.slideAmpY

        val ux = cos(angle)
        val uy = sin(angle)
        val relX = cx - centerX
        val relY = cy - centerY
        // 转换到障碍板局部坐标系（沿长轴 u 与法向 v）
        val localU = relX * ux + relY * uy
        val localV = -relX * uy + relY * ux

        val halfThick = mw.thickness * 0.5f
        val clampedU = localU.coerceIn(-mw.halfLength, mw.halfLength)
        val clampedV = localV.coerceIn(-halfThick, halfThick)
        val du = localU - clampedU
        val dv = localV - clampedV
        val dist = hypot(du, dv)
        if (dist >= r) return null

        val lnx: Float
        val lny: Float
        val push: Float
        if (dist > 0.001f) {
            lnx = du / dist
            lny = dv / dist
            push = r - dist + 0.5f
        } else {
            lnx = 0f
            lny = if (localV >= 0f) 1f else -1f
            push = halfThick + r
        }

        // 转回世界坐标法线
        val wnx = lnx * ux - lny * uy
        val wny = lnx * uy + lny * ux
        val outX = cx + wnx * push
        val outY = cy + wny * push
        val dot = vx * wnx + vy * wny
        val kick = if (mw.angularSpeed != 0f) 110f else 85f
        val outVx = (if (dot < 0f) vx - 1.88f * dot * wnx else vx) + wnx * kick
        val outVy = (if (dot < 0f) vy - 1.88f * dot * wny else vy) + wny * kick
        return CollisionOut(outX, outY, outVx, outVy)
    }

    private fun spawnParticlesLocked(x: Float, y: Float, color: Color, count: Int, speed: Float) {
        if (particles.size > 140) return
        repeat(count) {
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = speed * (0.35f + Random.nextFloat() * 0.75f)
            val life = 0.35f + Random.nextFloat() * 0.45f
            particles.add(
                GolfParticle(
                    x = x,
                    y = y,
                    vx = cos(a) * s,
                    vy = sin(a) * s,
                    radius = 3.5f + Random.nextFloat() * 4.5f,
                    color = color,
                    life = life,
                    maxLife = life
                )
            )
        }
    }

    private fun spawnCelebrationBurst(x: Float, y: Float) {
        val palette = listOf(
            Color(0xFFFDE047), Color(0xFFFB7185), Color(0xFF38BDF8),
            Color(0xFF4ADE80), Color(0xFFC084FC), Color(0xFFFB923C)
        )
        repeat(42) { i ->
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = 120f + Random.nextFloat() * 420f
            val life = 0.7f + Random.nextFloat() * 0.8f
            particles.add(
                GolfParticle(
                    x = x,
                    y = y,
                    vx = cos(a) * s,
                    vy = sin(a) * s,
                    radius = 5f + Random.nextFloat() * 5f,
                    color = palette[i % palette.size],
                    life = life,
                    maxLife = life
                )
            )
        }
    }

    private fun addCalloutLocked(text: String, x: Float, y: Float, color: Color) {
        callouts.add(FloatingCallout(text = text, x = x, y = y, color = color, life = 1.4f, maxLife = 1.4f))
        if (callouts.size > 8) callouts.removeAt(0)
    }

    private fun updateParticlesLocked(dt: Float) {
        val pIter = particles.listIterator()
        while (pIter.hasNext()) {
            val pt = pIter.next()
            val nl = pt.life - dt
            if (nl <= 0f) {
                pIter.remove()
            } else {
                pIter.set(
                    pt.copy(
                        x = pt.x + pt.vx * dt,
                        y = pt.y + pt.vy * dt,
                        vx = pt.vx * (1f - 2.2f * dt).coerceAtLeast(0f),
                        vy = pt.vy * (1f - 2.2f * dt).coerceAtLeast(0f),
                        life = nl
                    )
                )
            }
        }
        val cIter = callouts.listIterator()
        while (cIter.hasNext()) {
            val c = cIter.next()
            val nl = c.life - dt
            if (nl <= 0f) {
                cIter.remove()
            } else {
                cIter.set(c.copy(y = c.y - 28f * dt, life = nl))
            }
        }
    }

    private fun sendHaptic(playerId: String, kind: String) {
        val cid = playerToClientId[playerId] ?: return
        val json = JSONObject().apply {
            put("type", "haptic")
            put("kind", kind)
        }.toString()
        lanServer.sendTo(cid, json)
    }

    private fun syncAllClients(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastClientSyncMs < 240L) return
        lastClientSyncMs = now

        val snap = _snapshot.value
        val ranked = snap.players.sortedWith(compareBy<GolfPlayerState> { it.totalStrokes }.thenBy { it.sunkOrder })
        val rankMap = ranked.mapIndexed { idx, p -> p.id to (idx + 1) }.toMap()
        val turnPlayer = snap.players.firstOrNull { it.id == snap.activePlayerId }

        for (p in snap.players) {
            val cid = playerToClientId[p.id] ?: continue
            val isMyTurn = snap.playMode == GolfPlayMode.SIMULTANEOUS || p.id == snap.activePlayerId
            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("mode", snap.playMode.name)
                put("isMyTurn", isMyTurn)
                put("turnPlayerName", turnPlayer?.name.orEmpty())
                put("turnPlayerEmoji", turnPlayer?.avatar?.emoji ?: "⛳")
                put("turnPlayerAvatarId", turnPlayer?.avatarId ?: 0)
                put("turnSecondsLeft", snap.turnSecondsLeft.toInt().coerceAtLeast(0))
                put("hole", snap.course.number)
                put("totalHoles", snap.totalCourses)
                put("holeName", snap.course.name)
                put("par", snap.course.par)
                put("strokes", p.strokesThisHole)
                put("totalStrokes", p.totalStrokes)
                put("rank", rankMap[p.id] ?: 1)
                put("playerCount", snap.players.size)
                put("sunk", p.sunk)
                put("ballMoving", p.isMoving)
            }.toString()
            lanServer.sendTo(cid, msg)
        }
    }

    private fun publishSnapshot() {
        val next = synchronized(lock) {
            GolfSnapshot(
                phase = phase,
                playMode = playMode,
                activePlayerId = activePlayerId,
                turnSecondsLeft = turnTimerSec,
                courseIndex = courseIndex,
                totalCourses = GolfCourses.all.size,
                course = GolfCourses.all[courseIndex],
                players = playersById.values.toList(),
                particles = particles.toList(),
                callouts = callouts.toList(),
                elapsedSec = elapsedSec,
                holeCountdownSec = holeCountdownSec,
                screenShake = screenShake,
                summarySecondsLeft = summaryRemainingSec.toInt().coerceAtLeast(1)
            )
        }
        _snapshot.value = next
    }
}
