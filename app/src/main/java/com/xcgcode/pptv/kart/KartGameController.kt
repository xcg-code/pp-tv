package com.xcgcode.pptv.kart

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
 * 60fps 萌宠卡丁赛车核心竞速引擎：
 * - 街机级自动加速 + 漂移蓝火/紫火爆发 + 顺滑防卡墙物理 + 真实排名/圈数追踪；
 * - 5 大欢乐马里奥赛车道具（氮气/香蕉皮/追踪导弹/极光护盾/全场闪电）+ 智能橡皮筋平衡；
 * - 自动补齐 AI 萌宠陪跑（可一键开关），即便 1~3 人在家也能瞬间开启热火朝天的 4~8 车狂飙！
 */
class KartGameController(
    private val scope: CoroutineScope,
    private val avatarByteProvider: (Int) -> ByteArray? = { null }
) {
    private val soundEngine = KartSoundEngine(scope)
    private val lock = Any()

    private val _snapshot = MutableStateFlow(KartSnapshot())
    val snapshot: StateFlow<KartSnapshot> = _snapshot.asStateFlow()

    private val _serverAddress = MutableStateFlow<Pair<String, Int>?>(null)
    val serverAddress: StateFlow<Pair<String, Int>?> = _serverAddress.asStateFlow()

    private val humansById = LinkedHashMap<String, KartRacerState>()
    private val racersById = LinkedHashMap<String, KartRacerState>()
    private val clientToPlayerId = ConcurrentHashMap<String, String>()
    private val playerToClientId = ConcurrentHashMap<String, String>()

    private var phase = KartPhase.LOBBY
    private var trackIndex = 0
    private var fillBots = true
    private var countdownTimer = 3.2f
    private var lastCountdownBeep = 4
    private var raceTimeSec = 0f
    private var elapsedSec = 0f
    private var postFinishTimer = -1f
    private var screenShake = 0f
    private var lightningFlash = 0f

    private var itemBoxes = mutableListOf<TrackItemBox>()
    private val bananas = mutableListOf<DroppedBanana>()
    private val missiles = mutableListOf<HomingMissile>()
    private val skidMarks = ArrayDeque<SkidMark>(260)
    private val particles = mutableListOf<KartParticle>()
    private val callouts = mutableListOf<KartCallout>()
    private var entityIdSeq = 1

    private var loopJob: Job? = null
    private var lastClientSyncMs = 0L

    private val lanServer = KartLanServer(
        scope = scope,
        onClientMessage = { cid, text -> handleIncomingMessage(cid, text) },
        onClientDisconnected = { cid -> handleClientDisconnected(cid) },
        avatarByteProvider = avatarByteProvider
    )

    fun startHost() {
        stopHost()
        synchronized(lock) {
            phase = KartPhase.LOBBY
            trackIndex = 0
            elapsedSec = 0f
            raceTimeSec = 0f
            humansById.clear()
            racersById.clear()
            clientToPlayerId.clear()
            playerToClientId.clear()
            resetTrackEntitiesLocked()
        }
        publishSnapshot()

        scope.launch {
            _serverAddress.value = lanServer.start()
        }
        startPhysicsLoop()
    }

    fun stopHost() {
        loopJob?.cancel()
        loopJob = null
        lanServer.stop()
        _serverAddress.value = null
    }

    fun selectTrack(idx: Int) {
        synchronized(lock) {
            trackIndex = ((idx % KartTracks.all.size) + KartTracks.all.size) % KartTracks.all.size
            if (phase == KartPhase.LOBBY) {
                resetTrackEntitiesLocked()
            }
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun nextTrackAndStart() {
        synchronized(lock) {
            trackIndex = (trackIndex + 1) % KartTracks.all.size
        }
        startRace()
    }

    fun toggleFillBots() {
        synchronized(lock) {
            fillBots = !fillBots
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun returnToLobby() {
        synchronized(lock) {
            phase = KartPhase.LOBBY
            postFinishTimer = -1f
            racersById.clear()
            racersById.putAll(humansById)
            resetTrackEntitiesLocked()
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun startRace() {
        synchronized(lock) {
            val track = KartTracks.all[trackIndex]
            racersById.clear()

            // 加入所有已连上的真人玩家
            humansById.values.filter { it.connected }.forEach { h ->
                racersById[h.id] = h
            }

            // 如果开启陪跑 AI，或目前无人连入想在电视单机观赛，自动补满 4~6 辆炫酷车手
            val targetMin = if (racersById.isEmpty()) 4 else if (fillBots) max(4, racersById.size + 1).coerceAtMost(6) else racersById.size
            val usedAvatars = racersById.values.map { it.avatarId }.toMutableSet()
            var botNum = 1
            while (racersById.size < targetMin) {
                val avId = (0 until KartAvatars.all.size).firstOrNull { it !in usedAvatars } ?: (botNum % KartAvatars.all.size)
                usedAvatars.add(avId)
                val av = KartAvatars.byId(avId)
                val botId = "bot_$botNum"
                racersById[botId] = KartRacerState(
                    id = botId,
                    name = "${av.label}(AI)",
                    avatarId = avId,
                    isBot = true,
                    connected = true,
                    botLaneOffset = ((botNum % 3) - 1) * 24f
                )
                botNum++
            }

            // 按错位 F1 发车网格把车排在起跑线后方
            val startSample = track.samples.first()
            val startHeading = atan2(startSample.ty, startSample.tx)
            val orderedIds = racersById.keys.toList()
            orderedIds.forEachIndexed { slot, id ->
                val r = racersById[id] ?: return@forEachIndexed
                val row = slot / 2
                val side = if (slot % 2 == 0) -1f else 1f
                val backDist = 36f + row * 38f + if (side > 0) 12f else 0f
                val latDist = side * (track.roadHalfWidth * 0.42f)
                val sx = startSample.x - startSample.tx * backDist + startSample.nx * latDist
                val sy = startSample.y - startSample.ty * backDist + startSample.ny * latDist
                val (sIdx, _) = KartTracks.findNearestSample(track, sx, sy, 0)
                val prog = track.samples[sIdx].progress
                racersById[id] = r.copy(
                    x = sx,
                    y = sy,
                    heading = startHeading,
                    speed = 0f,
                    steerInput = 0f,
                    driftHeld = false,
                    driftDir = 0,
                    driftCharge = 0f,
                    boostTimer = 0f,
                    shieldTimer = 0f,
                    spinoutTimer = 0f,
                    shockTimer = 0f,
                    item = null,
                    lap = 1,
                    splineIndex = sIdx,
                    lastProgress = prog,
                    raceScore = 0f - slot * 0.005f,
                    rank = slot + 1,
                    finished = false,
                    finishTimeSec = 0f,
                    driftTurbosCount = 0,
                    hitsLanded = 0,
                    bananasHit = 0,
                    offRoad = false
                )
            }

            resetTrackEntitiesLocked()
            phase = KartPhase.COUNTDOWN
            countdownTimer = 3.2f
            lastCountdownBeep = 4
            raceTimeSec = 0f
            postFinishTimer = -1f
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    private fun resetTrackEntitiesLocked() {
        val track = KartTracks.all[trackIndex]
        itemBoxes = track.itemBoxes.map { it.copy(respawnTimer = 0f) }.toMutableList()
        bananas.clear()
        missiles.clear()
        skidMarks.clear()
        particles.clear()
        callouts.clear()
        screenShake = 0f
        lightningFlash = 0f
    }

    private fun handleIncomingMessage(clientId: String, text: String) {
        runCatching {
            val obj = JSONObject(text)
            when (obj.optString("type")) {
                "join" -> {
                    val reqId = obj.optString("id").ifBlank { clientId }
                    val avId = obj.optInt("avatar", humansById.size % KartAvatars.all.size)
                    val rawName = obj.optString("name").trim().take(8)
                    val name = rawName.ifBlank { KartAvatars.byId(avId).label }

                    synchronized(lock) {
                        clientToPlayerId[clientId] = reqId
                        playerToClientId[reqId] = clientId
                        val existing = humansById[reqId]
                        val updated = existing?.copy(name = name, avatarId = avId, connected = true)
                            ?: KartRacerState(id = reqId, name = name, avatarId = avId, isBot = false, connected = true)
                        humansById[reqId] = updated
                        if (phase == KartPhase.LOBBY) {
                            racersById[reqId] = updated
                        } else if (racersById.containsKey(reqId)) {
                            racersById[reqId] = racersById[reqId]!!.copy(name = name, avatarId = avId, connected = true)
                        }
                    }
                    publishSnapshot()
                    syncAllClients(force = true)
                }

                "ctrl" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val steer = obj.optDouble("steer", 0.0).toFloat().coerceIn(-1f, 1f)
                    val drift = obj.optBoolean("drift", false)
                    synchronized(lock) {
                        val r = racersById[pid] ?: return
                        racersById[pid] = r.copy(steerInput = steer, driftHeld = drift)
                    }
                }

                "item" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    useItemForPlayer(pid)
                }

                "emote" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val emo = obj.optString("emoji").take(4)
                    if (emo.isBlank()) return
                    synchronized(lock) {
                        racersById[pid]?.let { racersById[pid] = it.copy(emote = emo, emoteTimer = 2.2f) }
                    }
                }

                "track" -> selectTrack(obj.optInt("index", 0))
                "toggle_bots" -> toggleFillBots()
                "start" -> startRace()
            }
        }
    }

    private fun handleClientDisconnected(clientId: String) {
        val pid = clientToPlayerId.remove(clientId) ?: return
        synchronized(lock) {
            if (playerToClientId[pid] == clientId) {
                playerToClientId.remove(pid)
                humansById[pid]?.let { humansById[pid] = it.copy(connected = false, steerInput = 0f, driftHeld = false) }
                racersById[pid]?.let { racersById[pid] = it.copy(connected = false, steerInput = 0f, driftHeld = false) }
            }
        }
        publishSnapshot()
    }

    private fun useItemForPlayer(playerId: String) {
        var playBoost = false
        var playMissile = false
        var playLightning = false
        var playBanana = false
        val haptics = mutableListOf<Pair<String, String>>()

        synchronized(lock) {
            if (phase != KartPhase.RACING) return
            val r = racersById[playerId] ?: return
            val item = r.item ?: return
            if (r.finished) return

            when (item) {
                KartItemType.NITRO -> {
                    val dur = 2.15f * r.avatar.driftTurboMult
                    racersById[playerId] = r.copy(item = null, boostTimer = max(r.boostTimer, dur))
                    spawnBurstLocked(r.x, r.y, Color(0xFF38BDF8), 16, 220f)
                    addCalloutLocked("🚀 ${r.name} 超级氮气喷射!", r.x, r.y - 30f, Color(0xFF38BDF8))
                    playBoost = true
                    haptics.add(playerId to "BOOST")
                }

                KartItemType.SHIELD -> {
                    racersById[playerId] = r.copy(item = null, shieldTimer = 6.0f)
                    spawnBurstLocked(r.x, r.y, Color(0xFF34D399), 14, 170f)
                    addCalloutLocked("🛡️ ${r.name} 开启极光护盾!", r.x, r.y - 30f, Color(0xFF6EE7B7))
                    playBoost = true
                    haptics.add(playerId to "ITEM")
                }

                KartItemType.BANANA -> {
                    racersById[playerId] = r.copy(item = null)
                    val bx = r.x - cos(r.heading) * 30f
                    val by = r.y - sin(r.heading) * 30f
                    bananas.add(DroppedBanana(id = entityIdSeq++, ownerId = r.id, x = bx, y = by))
                    if (bananas.size > 16) bananas.removeAt(0)
                    addCalloutLocked("🍌 ${r.name} 阴险扔出香蕉皮!", r.x, r.y - 28f, Color(0xFFFDE047))
                    playBanana = true
                }

                KartItemType.MISSILE -> {
                    // 优先锁定排在自己正前方的车手（若是第一名则锁第二名）
                    val candidates = racersById.values.filter { it.id != r.id && !it.finished }
                    val target = candidates.filter { it.rank < r.rank }.maxByOrNull { it.rank }
                        ?: candidates.minByOrNull { it.rank }
                    racersById[playerId] = r.copy(item = null)
                    if (target != null) {
                        val spd = 610f
                        missiles.add(
                            HomingMissile(
                                id = entityIdSeq++,
                                ownerId = r.id,
                                targetId = target.id,
                                x = r.x + cos(r.heading) * 26f,
                                y = r.y + sin(r.heading) * 26f,
                                vx = cos(r.heading) * spd,
                                vy = sin(r.heading) * spd
                            )
                        )
                        addCalloutLocked("🎯 ${r.name} 导弹锁定 ${target.name}!", r.x, r.y - 30f, Color(0xFFFB7185))
                        playMissile = true
                        haptics.add(playerId to "ITEM")
                    }
                }

                KartItemType.LIGHTNING -> {
                    racersById[playerId] = r.copy(item = null)
                    lightningFlash = 0.75f
                    screenShake = max(screenShake, 8f)
                    var hits = 0
                    for (oid in racersById.keys.toList()) {
                        val o = racersById[oid] ?: continue
                        if (o.id == r.id || o.finished) continue
                        if (o.shieldTimer > 0f) {
                            racersById[oid] = o.copy(shieldTimer = 0f)
                            addCalloutLocked("🛡️ ${o.name} 护盾挡下闪电!", o.x, o.y - 26f, Color(0xFF6EE7B7))
                        } else {
                            racersById[oid] = o.copy(shockTimer = 2.0f, speed = o.speed * 0.55f, boostTimer = 0f)
                            spawnBurstLocked(o.x, o.y, Color(0xFFC084FC), 12, 180f)
                            haptics.add(oid to "HIT")
                            hits++
                        }
                    }
                    racersById[playerId] = racersById[playerId]!!.copy(hitsLanded = r.hitsLanded + hits)
                    addCalloutLocked("⚡ ${r.name} 召唤全场雷暴!", r.x, r.y - 34f, Color(0xFFE879F9))
                    playLightning = true
                }
            }
        }

        if (playBoost) soundEngine.playBoost()
        if (playMissile) soundEngine.playMissileLaunch()
        if (playBanana) soundEngine.playItemPickup()
        if (playLightning) soundEngine.playHitExplosion()
        haptics.forEach { (pid, k) -> sendHaptic(pid, k) }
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
                delay(16L)
            }
        }
    }

    private fun stepWorld(dt: Float) {
        var beepGo: Boolean? = null
        var playBoost = false
        var playItem = false
        var playSlip = false
        var playBoom = false
        var playLap = false
        var playFinish = false
        val haptics = mutableListOf<Pair<String, String>>()
        val botItemUses = mutableListOf<String>()

        synchronized(lock) {
            elapsedSec += dt
            screenShake = max(0f, screenShake - dt * 26f)
            lightningFlash = max(0f, lightningFlash - dt * 2.2f)
            updateEffectsLocked(dt)

            // 更新表情倒计时
            for (id in racersById.keys.toList()) {
                val r = racersById[id] ?: continue
                if (r.emoteTimer > 0f) {
                    val left = (r.emoteTimer - dt).coerceAtLeast(0f)
                    racersById[id] = r.copy(emoteTimer = left, emote = if (left > 0f) r.emote else null)
                }
            }

            if (phase == KartPhase.COUNTDOWN) {
                countdownTimer -= dt
                val sec = when {
                    countdownTimer > 2.2f -> 3
                    countdownTimer > 1.2f -> 2
                    countdownTimer > 0.2f -> 1
                    else -> 0
                }
                if (sec < lastCountdownBeep) {
                    lastCountdownBeep = sec
                    beepGo = (sec == 0)
                    racersById.keys.forEach { haptics.add(it to if (sec == 0) "GO" else "BEEP") }
                }
                if (countdownTimer <= 0f) {
                    phase = KartPhase.RACING
                }
                return@synchronized
            }

            if (phase != KartPhase.RACING) return@synchronized

            raceTimeSec += dt
            val track = KartTracks.all[trackIndex]
            val ids = racersById.keys.toList()

            // 1. 道具箱重生倒计时
            for (i in itemBoxes.indices) {
                val box = itemBoxes[i]
                if (box.respawnTimer > 0f) {
                    itemBoxes[i] = box.copy(respawnTimer = (box.respawnTimer - dt).coerceAtLeast(0f))
                }
            }

            // 2. 更新香蕉武装计时
            for (i in bananas.indices) {
                if (bananas[i].armTimer > 0f) {
                    bananas[i] = bananas[i].copy(armTimer = (bananas[i].armTimer - dt).coerceAtLeast(0f))
                }
            }

            // 3. 推进每辆卡丁车的物理、漂移、加速带、赛道约束、圈数
            for (id in ids) {
                val r0 = racersById[id] ?: continue
                var r = r0

                // AI 或已完赛车辆自动巡航控制
                if (r.isBot || r.finished || !r.connected) {
                    val lookIdx = (r.splineIndex + 10) % track.samples.size
                    val look = track.samples[lookIdx]
                    val targetX = look.x + look.nx * r.botLaneOffset
                    val targetY = look.y + look.ny * r.botLaneOffset
                    val desired = atan2(targetY - r.y, targetX - r.x)
                    val diff = normalizeAngle(desired - r.heading)
                    val steer = (diff * 2.4f).coerceIn(-1f, 1f)
                    val shouldDrift = abs(diff) > 0.42f && r.speed > 210f
                    r = r.copy(steerInput = steer, driftHeld = shouldDrift)
                    if (r.isBot && !r.finished && r.item != null && Random.nextFloat() < dt * 0.55f) {
                        botItemUses.add(r.id)
                    }
                }

                var boostT = (r.boostTimer - dt).coerceAtLeast(0f)
                val shieldT = (r.shieldTimer - dt).coerceAtLeast(0f)
                val spinT = (r.spinoutTimer - dt).coerceAtLeast(0f)
                val shockT = (r.shockTimer - dt).coerceAtLeast(0f)

                // 漂移蓄力与释放紫火爆发
                var driftDir = r.driftDir
                var driftCharge = r.driftCharge
                var driftTurbos = r.driftTurbosCount
                if (spinT > 0f) {
                    driftDir = 0
                    driftCharge = 0f
                } else if (r.driftHeld && r.speed > 175f) {
                    if (driftDir == 0 && abs(r.steerInput) > 0.2f) {
                        driftDir = if (r.steerInput > 0f) 1 else -1
                    }
                    if (driftDir != 0) {
                        driftCharge = (driftCharge + dt * r.avatar.driftTurboMult).coerceAtMost(1.5f)
                    }
                } else {
                    if (driftDir != 0 && driftCharge >= 0.45f) {
                        val isSuper = driftCharge >= 0.95f
                        val turboDur = if (isSuper) 1.35f else 0.78f
                        boostT = max(boostT, turboDur)
                        driftTurbos++
                        playBoost = true
                        haptics.add(r.id to "BOOST")
                        spawnBurstLocked(
                            r.x, r.y,
                            if (isSuper) Color(0xFFD946EF) else Color(0xFF38BDF8),
                            if (isSuper) 14 else 9,
                            200f
                        )
                        if (!r.isBot && isSuper) {
                            addCalloutLocked("🔥 ${r.name} 紫火漂移!", r.x, r.y - 28f, Color(0xFFF0ABFC))
                        }
                    }
                    driftDir = 0
                    driftCharge = 0f
                }

                // 转向速度
                val turnRate = when {
                    spinT > 0f -> 0f
                    driftDir != 0 -> 3.05f
                    else -> 2.65f
                }
                val effSteer = if (driftDir != 0) {
                    (driftDir * 0.52f + r.steerInput * 0.65f).coerceIn(-1.15f, 1.15f)
                } else {
                    r.steerInput
                }
                val speedSteerFactor = (r.speed / 120f).coerceIn(0.35f, 1f)
                var heading = normalizeAngle(r.heading + effSteer * turnRate * speedSteerFactor * dt)

                // 自动巡航目标速度（含角色属性、草地减速、AI 温柔橡皮筋、氮气爆发）
                val av = r.avatar
                val botScale = if (r.isBot) 0.91f else 1.0f
                var maxSpeed = 328f * av.topSpeedMult * botScale
                if (r.offRoad && boostT <= 0f) {
                    val offMult = if (r.avatarId == 7) 0.88f else 0.74f // 皮皮全地形越野减损小
                    maxSpeed *= offMult
                }
                if (shockT > 0f) maxSpeed *= 0.62f
                if (spinT > 0f) maxSpeed = 70f
                if (boostT > 0f) maxSpeed = 485f * av.topSpeedMult
                if (r.finished) maxSpeed = 230f

                val accel = (if (boostT > 0f) 680f else 285f) * av.accelMult
                var speed = r.speed
                speed = if (speed < maxSpeed) {
                    min(maxSpeed, speed + accel * dt)
                } else {
                    max(maxSpeed, speed - 360f * dt)
                }

                val prevX = r.x
                val prevY = r.y
                var nx = r.x + cos(heading) * speed * dt
                var ny = r.y + sin(heading) * speed * dt

                // 赛道中心线最近点投影 + 顺滑防卡墙护栏
                val (sIdx, dist) = KartTracks.findNearestSample(track, nx, ny, r.splineIndex)
                val sample = track.samples[sIdx]
                val offRoad = dist > track.roadHalfWidth
                val maxAllowedDist = track.roadHalfWidth + 34f
                if (dist > maxAllowedDist && dist > 0.01f) {
                    val ox = nx - sample.x
                    val oy = ny - sample.y
                    val ratio = maxAllowedDist / dist
                    nx = sample.x + ox * ratio
                    ny = sample.y + oy * ratio
                    speed *= 0.88f
                    // 轻轻把车头顺着赛道切向回正，彻底杜绝卡墙！
                    val trackHeading = atan2(sample.ty, sample.tx)
                    val hDiff = normalizeAngle(trackHeading - heading)
                    heading = normalizeAngle(heading + hDiff * 0.25f)
                }

                // 漂移轮胎焦痕 & 越野尘土
                if (driftDir != 0 && speed > 170f) {
                    val markColor = if (driftCharge >= 0.95f) Color(0xFFD946EF) else Color(0xFF0F172A)
                    if (skidMarks.size >= 240) skidMarks.removeFirst()
                    skidMarks.addLast(SkidMark(prevX, prevY, nx, ny, markColor, 0.45f))
                } else if (offRoad && speed > 140f && Random.nextFloat() < 0.35f) {
                    val dustCol = when (track.theme) {
                        KartTheme.AURORA_GLACIER -> Color(0xFFE0F2FE)
                        KartTheme.AZURE_COAST -> Color(0xFFFDE68A)
                        KartTheme.SAKURA_VALLEY -> Color(0xFFFBCFE8)
                        KartTheme.NEON_TOKYO -> Color(0xFF38BDF8)
                    }
                    spawnBurstLocked(nx, ny, dustCol, 1, 55f)
                }

                // 踩中赛道加速带
                for (pad in track.boostPads) {
                    if (hypot(nx - pad.x, ny - pad.y) < 34f && boostT < 0.85f) {
                        boostT = max(boostT, 1.25f)
                        playBoost = true
                        haptics.add(r.id to "BOOST")
                        spawnBurstLocked(nx, ny, Color(0xFF38BDF8), 12, 220f)
                    }
                }

                // 撞击道具问号箱
                var curItem = r.item
                if (!r.finished && curItem == null) {
                    for (bi in itemBoxes.indices) {
                        val box = itemBoxes[bi]
                        if (box.respawnTimer <= 0f && hypot(nx - box.x, ny - box.y) < 28f) {
                            itemBoxes[bi] = box.copy(respawnTimer = 4.8f)
                            curItem = rollSmartItem(r.rank, racersById.size)
                            playItem = true
                            haptics.add(r.id to "ITEM")
                            spawnBurstLocked(box.x, box.y, Color(0xFFFDE047), 12, 180f)
                            break
                        }
                    }
                }

                // 踩中香蕉皮
                var finalSpinT = spinT
                var bananasHit = r.bananasHit
                if (!r.finished && finalSpinT <= 0f) {
                    val bIter = bananas.iterator()
                    while (bIter.hasNext()) {
                        val b = bIter.next()
                        if (b.armTimer > 0f && b.ownerId == r.id) continue
                        if (hypot(nx - b.x, ny - b.y) < 24f) {
                            bIter.remove()
                            if (shieldT > 0f) {
                                addCalloutLocked("🛡️ ${r.name} 护盾碾碎香蕉!", nx, ny - 26f, Color(0xFF6EE7B7))
                            } else {
                                finalSpinT = 1.05f
                                boostT = 0f
                                speed *= 0.4f
                                bananasHit++
                                playSlip = true
                                haptics.add(r.id to "HIT")
                                spawnBurstLocked(nx, ny, Color(0xFFFACC15), 14, 190f)
                                addCalloutLocked("🍌 ${r.name} 踩香蕉打滑啦!", nx, ny - 28f, Color(0xFFFDE047))
                                racersById[b.ownerId]?.let { owner ->
                                    if (owner.id != r.id) {
                                        racersById[owner.id] = owner.copy(hitsLanded = owner.hitsLanded + 1)
                                    }
                                }
                            }
                            break
                        }
                    }
                }

                // 圈数与冲线判定（检测 progress 从 >0.82 顺向跨越到 <0.18）
                val newProg = sample.progress
                var lap = r.lap
                var finished = r.finished
                var finishTime = r.finishTimeSec
                if (!finished && r.lastProgress > 0.82f && newProg < 0.18f) {
                    lap++
                    if (lap > track.laps) {
                        finished = true
                        finishTime = raceTimeSec
                        playFinish = true
                        spawnCelebrationLocked(nx, ny)
                        val rankNow = racersById.values.count { it.finished } + 1
                        val crown = if (rankNow == 1) "🏆 冠军冲线! ${av.winQuote}" else "🏁 第${rankNow}名完赛!"
                        addCalloutLocked("${r.name}：$crown", nx, ny - 34f, Color(0xFFFDE047))
                        if (postFinishTimer < 0f) {
                            postFinishTimer = 7.5f // 第一名冲线后留 7.5 秒给后车冲线
                        }
                    } else {
                        playLap = true
                        val lapMsg = if (lap == track.laps) "🔥 ${r.name} 最后一圈!" else "⚡ ${r.name} 第 $lap/${track.laps} 圈"
                        addCalloutLocked(lapMsg, nx, ny - 28f, Color(0xFF7DD3FC))
                    }
                }

                // 防止刚起跑在起跑线后方（progress ~ 0.96）被误算领先一整圈
                val effectiveProgress = if (lap == 1 && newProg > 0.85f && raceTimeSec < 3.5f) {
                    newProg - 1f
                } else {
                    newProg
                }
                val score = if (finished) 100f - finishTime * 0.01f else (lap - 1) + effectiveProgress

                racersById[id] = r.copy(
                    x = nx,
                    y = ny,
                    heading = heading,
                    speed = speed,
                    driftDir = driftDir,
                    driftCharge = driftCharge,
                    boostTimer = boostT,
                    shieldTimer = shieldT,
                    spinoutTimer = finalSpinT,
                    shockTimer = shockT,
                    item = curItem,
                    lap = lap.coerceAtMost(track.laps),
                    splineIndex = sIdx,
                    lastProgress = newProg,
                    raceScore = score,
                    finished = finished,
                    finishTimeSec = finishTime,
                    driftTurbosCount = driftTurbos,
                    bananasHit = bananasHit,
                    offRoad = offRoad
                )
            }

            // 4. 赛车之间弹性碰撞挤压
            for (i in 0 until ids.size) {
                val a = racersById[ids[i]] ?: continue
                for (j in i + 1 until ids.size) {
                    val b = racersById[ids[j]] ?: continue
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    val d = hypot(dx, dy)
                    val minDist = KartTracks.KART_RADIUS * 2f
                    if (d < minDist && d > 0.01f) {
                        val push = (minDist - d) * 0.52f
                        val ux = dx / d
                        val uy = dy / d
                        racersById[a.id] = a.copy(x = a.x - ux * push, y = a.y - uy * push)
                        racersById[b.id] = b.copy(x = b.x + ux * push, y = b.y + uy * push)
                    }
                }
            }

            // 5. 更新追踪导弹并判定命中
            val mIter = missiles.listIterator()
            while (mIter.hasNext()) {
                val m = mIter.next()
                val nl = m.life - dt
                val target = racersById[m.targetId]
                if (nl <= 0f || target == null || target.finished) {
                    mIter.remove()
                    continue
                }
                val toTargetAng = atan2(target.y - m.y, target.x - m.x)
                val curAng = atan2(m.vy, m.vx)
                val nextAng = normalizeAngle(curAng + normalizeAngle(toTargetAng - curAng).coerceIn(-5.2f * dt, 5.2f * dt))
                val spd = 590f
                val mx = m.x + cos(nextAng) * spd * dt
                val my = m.y + sin(nextAng) * spd * dt

                if (hypot(mx - target.x, my - target.y) < 28f) {
                    mIter.remove()
                    if (target.shieldTimer > 0f) {
                        racersById[target.id] = target.copy(shieldTimer = 0f)
                        spawnBurstLocked(mx, my, Color(0xFF34D399), 16, 220f)
                        addCalloutLocked("🛡️ ${target.name} 护盾弹飞导弹!", target.x, target.y - 30f, Color(0xFF6EE7B7))
                    } else {
                        racersById[target.id] = target.copy(
                            spinoutTimer = 1.25f,
                            speed = target.speed * 0.3f,
                            boostTimer = 0f
                        )
                        racersById[m.ownerId]?.let { ow ->
                            racersById[ow.id] = ow.copy(hitsLanded = ow.hitsLanded + 1)
                        }
                        screenShake = max(screenShake, 7f)
                        playBoom = true
                        haptics.add(target.id to "HIT")
                        spawnBurstLocked(mx, my, Color(0xFFFB7185), 22, 260f)
                        addCalloutLocked("💥 ${target.name} 被导弹炸飞啦!", target.x, target.y - 32f, Color(0xFFFCA5A5))
                    }
                } else {
                    mIter.set(m.copy(x = mx, y = my, vx = cos(nextAng) * spd, vy = sin(nextAng) * spd, life = nl))
                    if (Random.nextFloat() < 0.6f) {
                        spawnBurstLocked(mx, my, Color(0xFFFB923C), 1, 45f)
                    }
                }
            }

            // 6. 刷新实时排名
            val sorted = racersById.values.sortedByDescending { it.raceScore }
            sorted.forEachIndexed { idx, racer ->
                if (racer.rank != idx + 1) {
                    racersById[racer.id] = racer.copy(rank = idx + 1)
                }
            }

            // 7. 判定全员完赛或首车冲线倒计时结束 -> 进入颁奖台
            val humans = racersById.values.filter { !it.isBot }
            val allHumansDone = humans.isNotEmpty() && humans.all { it.finished }
            val allDone = racersById.values.all { it.finished }
            if (postFinishTimer >= 0f) {
                postFinishTimer -= dt
            }
            if (allDone || allHumansDone || (postFinishTimer <= 0f && racersById.values.any { it.finished })) {
                // 未冲线的按当前进度估算时间
                racersById.keys.toList().forEach { rid ->
                    val rr = racersById[rid] ?: return@forEach
                    if (!rr.finished) {
                        racersById[rid] = rr.copy(finishTimeSec = raceTimeSec + (rr.rank * 0.6f))
                    }
                }
                phase = KartPhase.PODIUM
                spawnCelebrationLocked(KartTracks.WORLD_W * 0.5f, KartTracks.WORLD_H * 0.45f)
                playFinish = true
            }
        }

        botItemUses.forEach { useItemForPlayer(it) }
        beepGo?.let { soundEngine.playCountdownBeep(it) }
        if (playFinish) soundEngine.playFinishFanfare()
        else if (playBoom) soundEngine.playHitExplosion()
        else if (playSlip) soundEngine.playBananaSlip()
        else if (playLap) soundEngine.playLapChime()
        else if (playBoost) soundEngine.playBoost()
        else if (playItem) soundEngine.playItemPickup()
        haptics.distinct().forEach { (pid, k) -> sendHaptic(pid, k) }
    }

    /**
     * 马里奥赛车经典橡皮筋道具概率：领跑者偏防守，落后玩家更容易拿到强力翻盘氮气/导弹/闪电！
     */
    private fun rollSmartItem(rank: Int, total: Int): KartItemType {
        val roll = Random.nextFloat()
        return when {
            rank == 1 -> when {
                roll < 0.42f -> KartItemType.BANANA
                roll < 0.78f -> KartItemType.SHIELD
                else -> KartItemType.NITRO
            }
            rank >= max(3, total) -> when {
                roll < 0.34f -> KartItemType.NITRO
                roll < 0.66f -> KartItemType.MISSILE
                roll < 0.88f -> KartItemType.LIGHTNING
                else -> KartItemType.SHIELD
            }
            else -> when {
                roll < 0.30f -> KartItemType.MISSILE
                roll < 0.58f -> KartItemType.NITRO
                roll < 0.78f -> KartItemType.BANANA
                roll < 0.92f -> KartItemType.SHIELD
                else -> KartItemType.LIGHTNING
            }
        }
    }

    private fun normalizeAngle(a: Float): Float {
        var r = a
        val twoPi = (2.0 * PI).toFloat()
        while (r > PI) r -= twoPi
        while (r < -PI) r += twoPi
        return r
    }

    private fun spawnBurstLocked(x: Float, y: Float, color: Color, count: Int, speed: Float) {
        if (particles.size > 150) return
        repeat(count) {
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = speed * (0.35f + Random.nextFloat() * 0.75f)
            val life = 0.32f + Random.nextFloat() * 0.42f
            particles.add(KartParticle(x, y, cos(a) * s, sin(a) * s, 3.5f + Random.nextFloat() * 4f, color, life, life))
        }
    }

    private fun spawnCelebrationLocked(x: Float, y: Float) {
        val cols = listOf(Color(0xFFFDE047), Color(0xFFFB7185), Color(0xFF38BDF8), Color(0xFF4ADE80), Color(0xFFC084FC))
        repeat(46) { i ->
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = 130f + Random.nextFloat() * 420f
            val life = 0.8f + Random.nextFloat() * 0.9f
            particles.add(KartParticle(x, y, cos(a) * s, sin(a) * s, 5f + Random.nextFloat() * 5f, cols[i % cols.size], life, life))
        }
    }

    private fun addCalloutLocked(text: String, x: Float, y: Float, color: Color) {
        callouts.add(KartCallout(text, x.coerceIn(180f, KartTracks.WORLD_W - 180f), y.coerceIn(90f, KartTracks.WORLD_H - 60f), color, 1.6f, 1.6f))
        if (callouts.size > 7) callouts.removeAt(0)
    }

    private fun updateEffectsLocked(dt: Float) {
        val pi = particles.listIterator()
        while (pi.hasNext()) {
            val pt = pi.next()
            val nl = pt.life - dt
            if (nl <= 0f) pi.remove()
            else pi.set(pt.copy(x = pt.x + pt.vx * dt, y = pt.y + pt.vy * dt, vx = pt.vx * (1f - 2.3f * dt), vy = pt.vy * (1f - 2.3f * dt), life = nl))
        }
        val ci = callouts.listIterator()
        while (ci.hasNext()) {
            val c = ci.next()
            val nl = c.life - dt
            if (nl <= 0f) ci.remove()
            else ci.set(c.copy(y = c.y - 26f * dt, life = nl))
        }
    }

    private fun sendHaptic(playerId: String, kind: String) {
        val cid = playerToClientId[playerId] ?: return
        lanServer.sendTo(cid, JSONObject().apply { put("type", "haptic"); put("kind", kind) }.toString())
    }

    private fun syncAllClients(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastClientSyncMs < 180L) return
        lastClientSyncMs = now

        val snap = _snapshot.value
        for (r in snap.racers) {
            if (r.isBot) continue
            val cid = playerToClientId[r.id] ?: continue
            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("trackIndex", snap.trackIndex)
                put("fillBots", snap.fillBots)
                put("rank", r.rank)
                put("lap", r.lap)
                put("laps", snap.track.laps)
                put("speedKmh", (r.speed * 0.62f).toInt())
                put("boosting", r.boostTimer > 0f)
                put("itemEmoji", r.item?.emoji.orEmpty())
                put("itemLabel", r.item?.label.orEmpty())
            }.toString()
            lanServer.sendTo(cid, msg)
        }
    }

    private fun publishSnapshot() {
        val next = synchronized(lock) {
            val cd = when {
                countdownTimer > 2.2f -> 3
                countdownTimer > 1.2f -> 2
                countdownTimer > 0.2f -> 1
                else -> 0
            }
            KartSnapshot(
                phase = phase,
                trackIndex = trackIndex,
                track = KartTracks.all[trackIndex],
                fillBots = fillBots,
                countdownValue = cd,
                raceTimeSec = raceTimeSec,
                elapsedSec = elapsedSec,
                racers = racersById.values.toList(),
                itemBoxes = itemBoxes.toList(),
                bananas = bananas.toList(),
                missiles = missiles.toList(),
                skidMarks = skidMarks.toList(),
                particles = particles.toList(),
                callouts = callouts.toList(),
                screenShake = screenShake,
                lightningFlash = lightningFlash
            )
        }
        _snapshot.value = next
    }
}
