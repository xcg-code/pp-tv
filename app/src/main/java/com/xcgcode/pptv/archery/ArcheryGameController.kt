package com.xcgcode.pptv.archery

import androidx.compose.ui.graphics.Color
import com.xcgcode.pptv.richman.RichmanAvatars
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * 4K 客厅神射手 60fps 核心回合引擎：
 * - 4 轮综艺闯关（奥运十环 -> 樱花移动侧风 -> 派对气球/金苹果/炸弹 -> 双倍决胜局）+ 同分「一箭定生死」；
 * - 真实拉弓蓄力抛物线 + 侧风弧线 + 超时手抖生理颤动 + 慢镜头追箭特写 + 箭羽保留在靶面；
 * - 同时兼容「手机 pp-tv 原生 100Hz 陀螺仪」和「微信扫码免装网页版」，支持 1~8 人同乐。
 */
class ArcheryGameController(
    private val scope: CoroutineScope,
    private val avatarByteProvider: (Int) -> ByteArray? = { null }
) {
    private val soundEngine = ArcherySoundEngine(scope)
    private val lock = Any()

    private val _snapshot = MutableStateFlow(ArcherySnapshot())
    val snapshot: StateFlow<ArcherySnapshot> = _snapshot.asStateFlow()

    private val _serverAddress = MutableStateFlow<Pair<String, Int>?>(null)
    val serverAddress: StateFlow<Pair<String, Int>?> = _serverAddress.asStateFlow()

    private val humansById = LinkedHashMap<String, ArcheryPlayerState>()
    private val playersById = LinkedHashMap<String, ArcheryPlayerState>()
    private val clientToPlayerId = ConcurrentHashMap<String, String>()
    private val playerToClientId = ConcurrentHashMap<String, String>()

    private val mainRounds = listOf(
        ArcheryRoundType.CLASSIC_BULLSEYE,
        ArcheryRoundType.MOVING_SAKURA,
        ArcheryRoundType.PARTY_CARNIVAL,
        ArcheryRoundType.FINAL_SHOWDOWN
    )

    private var phase = ArcheryPhase.LOBBY
    private var roundType = ArcheryRoundType.CLASSIC_BULLSEYE
    private var roundOrderIndex = 0
    private var fillBotIfSolo = true

    private var activePlayerIdsForRound = listOf<String>()
    private var turnPlayerCursor = 0
    private var currentArrowIndex = 1
    private var activePlayerId: String? = null
    private var turnSecondsLeft = 25f
    private var stateBannerTimer = 0f

    // 实时瞄准与蓄力
    private var rawAimX = 0f
    private var rawAimY = 0f
    private var smoothAimX = 0f
    private var smoothAimY = 0f
    private var reticleWorldX = ArcherySnapshot.BASE_TARGET_X
    private var reticleWorldY = ArcherySnapshot.BASE_TARGET_Y
    private var isDrawing = false
    private var drawCharge = 0f
    private var drawHoldSec = 0f
    private var tremorIntensity = 0f
    private var heartbeatCooldown = 0f

    // AI 射手演出状态
    private var botPhaseTimer = 0f
    private var botTargetAimX = 0f
    private var botTargetAimY = 0f
    private var botDesiredCharge = 0.84f

    // 靶场动态环境
    private var targetCenterX = ArcherySnapshot.BASE_TARGET_X
    private var targetCenterY = ArcherySnapshot.BASE_TARGET_Y
    private var windX = 0.6f
    private var windY = 0f
    private val stuckArrows = mutableListOf<StuckArrow>()
    private val carnivalItems = mutableListOf<CarnivalItem>()
    private var activeFlight: ArrowFlightState? = null
    private val petals = mutableListOf<WindPetal>()
    private val particles = mutableListOf<ArcheryParticle>()

    private var cameraZoom = 1f
    private var cameraFocusX = ArcherySnapshot.BASE_TARGET_X
    private var cameraFocusY = ArcherySnapshot.BASE_TARGET_Y
    private var screenShake = 0f
    private var elapsedSec = 0f

    private var loopJob: Job? = null
    private var lastClientSyncMs = 0L

    private val lanServer = ArcheryLanServer(
        scope = scope,
        onClientMessage = { cid, text -> handleIncomingMessage(cid, text) },
        onClientDisconnected = { cid -> handleClientDisconnected(cid) },
        avatarByteProvider = avatarByteProvider
    )

    fun startHost() {
        stopHost()
        synchronized(lock) {
            phase = ArcheryPhase.LOBBY
            roundType = ArcheryRoundType.CLASSIC_BULLSEYE
            roundOrderIndex = 0
            humansById.clear()
            playersById.clear()
            clientToPlayerId.clear()
            playerToClientId.clear()
            resetArenaLocked()
            seedPetalsLocked()
        }
        publishSnapshot()

        scope.launch {
            _serverAddress.value = lanServer.start()
        }
        startLoop()
    }

    fun stopHost() {
        loopJob?.cancel()
        loopJob = null
        lanServer.stop()
        _serverAddress.value = null
    }

    fun toggleFillBots() {
        synchronized(lock) { fillBotIfSolo = !fillBotIfSolo }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun returnToLobby() {
        synchronized(lock) {
            phase = ArcheryPhase.LOBBY
            playersById.clear()
            playersById.putAll(humansById)
            resetArenaLocked()
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun startMatch() {
        synchronized(lock) {
            resetArenaLocked()
            playersById.clear()
            humansById.values.filter { it.connected }.forEach { h ->
                playersById[h.id] = h.copy(
                    totalScore = 0f,
                    roundScore = 0f,
                    arrowsShotInRound = 0,
                    lastShotScore = 0f,
                    lastShotLabel = "",
                    bullseyes = 0,
                    applesHit = 0,
                    bombsHit = 0,
                    maxSingleShot = 0f,
                    suddenDeathDist = 9999f
                )
            }

            val minPlayers = when {
                playersById.isEmpty() -> 3
                playersById.size == 1 && fillBotIfSolo -> 3
                else -> playersById.size
            }
            val usedAv = playersById.values.map { it.avatarId }.toMutableSet()
            var botIdx = 1
            while (playersById.size < minPlayers) {
                val avId = (0 until RichmanAvatars.all.size).firstOrNull { it !in usedAv } ?: (botIdx % RichmanAvatars.all.size)
                usedAv.add(avId)
                val av = RichmanAvatars.byId(avId)
                val bid = "bot_$botIdx"
                playersById[bid] = ArcheryPlayerState(
                    id = bid,
                    name = "${av.label}(AI)",
                    avatarId = avId,
                    isBot = true,
                    connected = true
                )
                botIdx++
            }

            roundOrderIndex = 0
            setupRoundLocked(mainRounds[0], playersById.keys.toList())
        }
        soundEngine.playRoundFanfare()
        publishSnapshot()
        syncAllClients(force = true)
    }

    private fun setupRoundLocked(type: ArcheryRoundType, participants: List<String>) {
        roundType = type
        activePlayerIdsForRound = participants
        turnPlayerCursor = 0
        currentArrowIndex = 1
        activePlayerId = participants.firstOrNull()
        stuckArrows.clear()
        particles.clear()
        activeFlight = null
        targetCenterX = ArcherySnapshot.BASE_TARGET_X
        targetCenterY = ArcherySnapshot.BASE_TARGET_Y
        resetAimStateLocked()

        for (id in playersById.keys.toList()) {
            val p = playersById[id] ?: continue
            playersById[id] = p.copy(roundScore = 0f, arrowsShotInRound = 0, suddenDeathDist = 9999f)
        }

        // 随机本轮初始风速（第 2、4 轮风感更明显）
        windX = randomWindForRound(type)
        windY = Random.nextFloat() * 0.6f - 0.3f

        carnivalItems.clear()
        if (type.isCarnival) {
            spawnCarnivalBoardLocked()
        }
        seedPetalsLocked()

        phase = ArcheryPhase.ROUND_INTRO
        stateBannerTimer = 2.6f
        cameraZoom = 1f
        cameraFocusX = ArcherySnapshot.BASE_TARGET_X
        cameraFocusY = ArcherySnapshot.BASE_TARGET_Y
    }

    private fun randomWindForRound(type: ArcheryRoundType): Float {
        val lo = type.windRange.start
        val hi = type.windRange.endInclusive
        var w = lo + Random.nextFloat() * (hi - lo)
        // 第 2/4 轮确保风速有足够存在感（至少 1.6 m/s）
        if ((type == ArcheryRoundType.MOVING_SAKURA || type == ArcheryRoundType.FINAL_SHOWDOWN) && abs(w) < 1.6f) {
            w = if (w >= 0f) 2.2f else -2.2f
        }
        return w
    }

    private fun spawnCarnivalBoardLocked() {
        carnivalItems.clear()
        val balloonColors = listOf(Color(0xFFFB7185), Color(0xFF38BDF8), Color(0xFFA855F7), Color(0xFF34D399), Color(0xFFF59E0B))
        var nextId = 1
        // 5 个漂浮彩球（上层）
        for (i in 0..4) {
            val bx = 420f + i * 190f
            val by = 270f + (i % 2) * 55f
            carnivalItems.add(
                CarnivalItem(
                    id = nextId++,
                    kind = CarnivalItemKind.BALLOON,
                    x = bx,
                    y = by,
                    baseY = by,
                    vx = if (i % 2 == 0) 48f else -42f,
                    bobAmp = 24f,
                    bobSpeed = 2.1f + i * 0.25f,
                    phase = i * 1.1f,
                    tint = balloonColors[i % balloonColors.size]
                )
            )
        }
        // 2 个珍贵摇晃金苹果（高分反杀！）
        for (i in 0..1) {
            val ax = if (i == 0) 600f else 1010f
            val ay = 390f
            carnivalItems.add(
                CarnivalItem(
                    id = nextId++,
                    kind = CarnivalItemKind.GOLDEN_APPLE,
                    x = ax,
                    y = ay,
                    baseY = ay,
                    vx = if (i == 0) 92f else -98f,
                    bobAmp = 34f,
                    bobSpeed = 3.1f,
                    phase = i * 2.4f,
                    tint = Color(0xFFFACC15)
                )
            )
        }
        // 3 只滑轨小黄鸭（下层轨道）
        for (i in 0..2) {
            val dx = 480f + i * 310f
            val dy = 528f
            carnivalItems.add(
                CarnivalItem(
                    id = nextId++,
                    kind = CarnivalItemKind.DUCK,
                    x = dx,
                    y = dy,
                    baseY = dy,
                    vx = 115f,
                    bobAmp = 6f,
                    bobSpeed = 5.5f,
                    phase = i * 1.7f,
                    tint = Color(0xFFFDE047)
                )
            )
        }
        // 2 颗捣蛋黑炸弹（穿插巡逻，千万别射中！）
        for (i in 0..1) {
            val bx = if (i == 0) 700f else 920f
            val by = if (i == 0) 335f else 460f
            carnivalItems.add(
                CarnivalItem(
                    id = nextId++,
                    kind = CarnivalItemKind.BOMB,
                    x = bx,
                    y = by,
                    baseY = by,
                    vx = if (i == 0) -78f else 84f,
                    bobAmp = 18f,
                    bobSpeed = 2.6f,
                    phase = i * 2.1f,
                    tint = Color(0xFF18181B)
                )
            )
        }
    }

    private fun seedPetalsLocked() {
        petals.clear()
        val petalColor = when {
            roundType == ArcheryRoundType.MOVING_SAKURA -> Color(0xFFF9A8D4)
            roundType.isCarnival -> Color(0xFFFDE047)
            else -> Color(0xCCFFFFFF)
        }
        repeat(24) {
            petals.add(
                WindPetal(
                    x = Random.nextFloat() * ArcherySnapshot.WORLD_W,
                    y = Random.nextFloat() * ArcherySnapshot.WORLD_H * 0.75f,
                    size = 4f + Random.nextFloat() * 5.5f,
                    speedScale = 0.65f + Random.nextFloat() * 0.85f,
                    rotDeg = Random.nextFloat() * 360f,
                    color = petalColor
                )
            )
        }
    }

    private fun resetArenaLocked() {
        stuckArrows.clear()
        carnivalItems.clear()
        particles.clear()
        activeFlight = null
        resetAimStateLocked()
        cameraZoom = 1f
        cameraFocusX = ArcherySnapshot.BASE_TARGET_X
        cameraFocusY = ArcherySnapshot.BASE_TARGET_Y
        screenShake = 0f
    }

    private fun resetAimStateLocked() {
        rawAimX = 0f
        rawAimY = 0f
        smoothAimX = 0f
        smoothAimY = 0f
        reticleWorldX = ArcherySnapshot.BASE_TARGET_X
        reticleWorldY = ArcherySnapshot.BASE_TARGET_Y
        isDrawing = false
        drawCharge = 0f
        drawHoldSec = 0f
        tremorIntensity = 0f
        heartbeatCooldown = 0f
    }

    private fun handleIncomingMessage(clientId: String, text: String) {
        var playDrawSfx = false
        var playLooseSfx = false
        var shouldSync = false

        runCatching {
            val obj = JSONObject(text)
            when (obj.optString("type")) {
                "join" -> {
                    val reqId = obj.optString("id").ifBlank { clientId }
                    val avId = obj.optInt("avatar", humansById.size % RichmanAvatars.all.size)
                    val rawName = obj.optString("name").trim().take(8)
                    val name = rawName.ifBlank { RichmanAvatars.byId(avId).label }
                    val nativeGyro = obj.optBoolean("nativeGyro", false)

                    synchronized(lock) {
                        clientToPlayerId[clientId] = reqId
                        playerToClientId[reqId] = clientId
                        val updated = humansById[reqId]?.copy(
                            name = name, avatarId = avId, connected = true, isNativeGyro = nativeGyro
                        ) ?: ArcheryPlayerState(
                            id = reqId, name = name, avatarId = avId, isBot = false, connected = true, isNativeGyro = nativeGyro
                        )
                        humansById[reqId] = updated
                        if (phase == ArcheryPhase.LOBBY) {
                            playersById[reqId] = updated
                        } else if (playersById.containsKey(reqId)) {
                            playersById[reqId] = playersById[reqId]!!.copy(name = name, avatarId = avId, connected = true, isNativeGyro = nativeGyro)
                        }
                    }
                    shouldSync = true
                }

                "aim" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val x = obj.optDouble("x", 0.0).toFloat().coerceIn(-1f, 1f)
                    val y = obj.optDouble("y", 0.0).toFloat().coerceIn(-1f, 1f)
                    synchronized(lock) {
                        if (phase == ArcheryPhase.AIMING && activePlayerId == pid) {
                            rawAimX = x
                            rawAimY = y
                        }
                    }
                }

                "draw_start" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    synchronized(lock) {
                        if (phase == ArcheryPhase.AIMING && activePlayerId == pid && !isDrawing) {
                            isDrawing = true
                            drawCharge = 0.05f
                            drawHoldSec = 0f
                            tremorIntensity = 0f
                            playDrawSfx = true
                            shouldSync = true
                        }
                    }
                }

                "shoot" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val hasCoords = obj.has("x") && obj.has("y")
                    val x = obj.optDouble("x", rawAimX.toDouble()).toFloat().coerceIn(-1f, 1f)
                    val y = obj.optDouble("y", rawAimY.toDouble()).toFloat().coerceIn(-1f, 1f)
                    synchronized(lock) {
                        if (phase == ArcheryPhase.AIMING && activePlayerId == pid && isDrawing) {
                            if (hasCoords) {
                                rawAimX = x
                                rawAimY = y
                            }
                            fireCurrentArrowLocked(slipFatigue = false)
                            playLooseSfx = true
                            shouldSync = true
                        }
                    }
                }

                "start" -> {
                    startMatch()
                    return
                }
            }
        }

        if (playLooseSfx) soundEngine.playArrowLoose()
        else if (playDrawSfx) soundEngine.playDrawStart()

        if (shouldSync) {
            publishSnapshot()
            syncAllClients(force = true)
        }
    }

    private fun handleClientDisconnected(clientId: String) {
        val pid = clientToPlayerId.remove(clientId) ?: return
        synchronized(lock) {
            if (playerToClientId[pid] == clientId) {
                playerToClientId.remove(pid)
                humansById[pid]?.let { humansById[pid] = it.copy(connected = false) }
                playersById[pid]?.let { playersById[pid] = it.copy(connected = false) }
            }
        }
        publishSnapshot()
    }

    private fun startLoop() {
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.Default) {
            var lastNs = System.nanoTime()
            while (isActive) {
                val nowNs = System.nanoTime()
                val dt = ((nowNs - lastNs) / 1_000_000_000f).coerceIn(0.004f, 0.04f)
                lastNs = nowNs

                val forceSync = stepWorld(dt)
                publishSnapshot()
                syncAllClients(force = forceSync)
                delay(16L)
            }
        }
    }

    private fun stepWorld(dt: Float): Boolean {
        var playDraw = false
        var playHeartbeat = false
        var playLoose = false
        var playImpact: String? = null
        var playRound = false
        var playWin = false
        var hapticToSend: Pair<String, String>? = null
        var forceSync = false

        synchronized(lock) {
            elapsedSec += dt
            screenShake = max(0f, screenShake - dt * 26f)
            updateAmbientAndEffectsLocked(dt)

            if (phase == ArcheryPhase.LOBBY || phase == ArcheryPhase.PODIUM) {
                return@synchronized
            }

            // 靶子动态运动（第 2、4 轮移动靶 + 第 3 轮嘉年华靶物）
            updateTargetsLocked(dt)

            when (phase) {
                ArcheryPhase.ROUND_INTRO -> {
                    stateBannerTimer -= dt
                    if (stateBannerTimer <= 0f) {
                        beginCurrentArcherTurnLocked()
                        activePlayerId?.let { id ->
                            if (playersById[id]?.isBot == false) hapticToSend = id to "MY_TURN"
                        }
                        forceSync = true
                    }
                }

                ArcheryPhase.AIMING -> {
                    val activeId = activePlayerId ?: return@synchronized
                    val active = playersById[activeId] ?: return@synchronized

                    // AI 射手全自动逼真瞄准 + 拉弓 + 放箭演出
                    if (active.isBot || !active.connected) {
                        botPhaseTimer -= dt
                        if (!isDrawing) {
                            rawAimX += (botTargetAimX - rawAimX) * (dt * 3.5f).coerceAtMost(1f)
                            rawAimY += (botTargetAimY - rawAimY) * (dt * 3.5f).coerceAtMost(1f)
                            if (botPhaseTimer <= 0f) {
                                isDrawing = true
                                drawCharge = 0.05f
                                drawHoldSec = 0f
                                playDraw = true
                            }
                        } else {
                            // AI 实时小幅追踪移动靶，但保留一点拟人误差
                            if (roundType.isMoving) {
                                val desiredX = ((targetCenterX - ArcherySnapshot.BASE_TARGET_X - windX * 22f) / 480f).coerceIn(-0.85f, 0.85f)
                                rawAimX += (desiredX - rawAimX) * (dt * 2.8f).coerceAtMost(1f)
                            }
                            if (drawCharge >= botDesiredCharge) {
                                fireCurrentArrowLocked(slipFatigue = false)
                                playLoose = true
                                forceSync = true
                            }
                        }
                    } else {
                        turnSecondsLeft = max(0f, turnSecondsLeft - dt)
                        if (turnSecondsLeft <= 0f) {
                            if (!isDrawing) drawCharge = 0.72f
                            fireCurrentArrowLocked(slipFatigue = true)
                            playLoose = true
                            forceSync = true
                        }
                    }

                    // 更新蓄力条 + 超时手抖生理颤动 + 镜头拉近变焦
                    if (phase == ArcheryPhase.AIMING) {
                        if (isDrawing) {
                            drawHoldSec += dt
                            // 约 1.35 秒拉满到 100%，前 0.95~1.25 秒为黄金满弦甜区 (70%~93%)
                            drawCharge = (drawCharge + dt / 1.35f).coerceAtMost(1f)
                            if (drawHoldSec > 1.55f) {
                                tremorIntensity = ((drawHoldSec - 1.55f) / 1.4f).coerceIn(0f, 1.25f)
                                heartbeatCooldown -= dt
                                if (heartbeatCooldown <= 0f) {
                                    heartbeatCooldown = 0.48f
                                    playHeartbeat = true
                                }
                            } else {
                                tremorIntensity = 0f
                            }
                            // 死按超过 3.8 秒：手臂酸软自动滑弦脱手！
                            if (drawHoldSec >= 3.8f) {
                                fireCurrentArrowLocked(slipFatigue = true)
                                playLoose = true
                                forceSync = true
                            }
                        } else {
                            drawCharge = max(0f, drawCharge - dt * 2.5f)
                            tremorIntensity = 0f
                        }

                        // 平滑瞄准 + 生理微呼吸/手抖叠加
                        val alpha = (dt * 14f).coerceIn(0.12f, 0.45f)
                        smoothAimX += (rawAimX - smoothAimX) * alpha
                        smoothAimY += (rawAimY - smoothAimY) * alpha
                        val breathX = sin(elapsedSec * 2.1f) * 8f
                        val breathY = cos(elapsedSec * 1.7f) * 6f
                        val shakeX = sin(elapsedSec * 29f) * tremorIntensity * 46f
                        val shakeY = cos(elapsedSec * 23f) * tremorIntensity * 38f

                        reticleWorldX = (ArcherySnapshot.BASE_TARGET_X + smoothAimX * 480f + breathX + shakeX)
                            .coerceIn(140f, ArcherySnapshot.WORLD_W - 140f)
                        reticleWorldY = (ArcherySnapshot.BASE_TARGET_Y + smoothAimY * 265f + breathY + shakeY)
                            .coerceIn(115f, ArcherySnapshot.WORLD_H - 180f)

                        // 拉弓时镜头平滑推进（1.0x -> 1.32x）营造奥运决赛屏息感！
                        val desiredZoom = if (isDrawing) 1.0f + drawCharge * 0.30f else 1.0f
                        cameraZoom += (desiredZoom - cameraZoom) * (dt * 5.5f).coerceAtMost(1f)
                        val desiredFx = ArcherySnapshot.BASE_TARGET_X + (reticleWorldX - ArcherySnapshot.BASE_TARGET_X) * 0.35f
                        val desiredFy = ArcherySnapshot.BASE_TARGET_Y + (reticleWorldY - ArcherySnapshot.BASE_TARGET_Y) * 0.35f
                        cameraFocusX += (desiredFx - cameraFocusX) * (dt * 5f).coerceAtMost(1f)
                        cameraFocusY += (desiredFy - cameraFocusY) * (dt * 5f).coerceAtMost(1f)
                    }
                }

                ArcheryPhase.FLIGHT -> {
                    val fl = activeFlight ?: run {
                        advanceAfterImpactLocked()
                        return@synchronized
                    }
                    val nextP = fl.progress + dt / fl.durationSec
                    if (nextP >= 1f) {
                        val finalized = resolveArrowImpactLocked(fl.copy(progress = 1f))
                        activeFlight = finalized
                        phase = ArcheryPhase.IMPACT
                        stateBannerTimer = if (finalized.isBullseye || finalized.isBomb) 2.25f else 1.75f
                        playImpact = when {
                            finalized.isBomb -> "BOMB"
                            finalized.isBullseye -> "BULLSEYE"
                            finalized.isMiss -> "MISS"
                            roundType.isCarnival -> "POP"
                            else -> "HIT"
                        }
                        if (playersById[finalized.shooterId]?.isBot == false) {
                            hapticToSend = finalized.shooterId to when {
                                finalized.isBomb -> "BOMB"
                                finalized.isBullseye -> "BULLSEYE"
                                else -> "HIT"
                            }
                        }
                        forceSync = true
                    } else {
                        activeFlight = fl.copy(progress = nextP)
                        // 箭飞向远方时，镜头平滑推进锁定预期落点
                        val desiredZoom = 1.15f + nextP * 0.58f
                        cameraZoom += (desiredZoom - cameraZoom) * (dt * 7f).coerceAtMost(1f)
                        cameraFocusX += (fl.targetX - cameraFocusX) * (dt * 6f).coerceAtMost(1f)
                        cameraFocusY += (fl.targetY - cameraFocusY) * (dt * 6f).coerceAtMost(1f)
                    }
                }

                ArcheryPhase.IMPACT -> {
                    val fl = activeFlight
                    if (fl != null) {
                        // 命中瞬间 1.78x 靶面慢动作特写！
                        val focusX = if (roundType.isMoving && !roundType.isCarnival) targetCenterX else fl.targetX
                        val focusY = if (roundType.isMoving && !roundType.isCarnival) targetCenterY else fl.targetY
                        cameraZoom += (1.76f - cameraZoom) * (dt * 8f).coerceAtMost(1f)
                        cameraFocusX += (focusX - cameraFocusX) * (dt * 8f).coerceAtMost(1f)
                        cameraFocusY += (focusY - cameraFocusY) * (dt * 8f).coerceAtMost(1f)
                    }
                    stateBannerTimer -= dt
                    if (stateBannerTimer <= 0f) {
                        val transition = advanceAfterImpactLocked()
                        if (transition == "NEXT_TURN") {
                            activePlayerId?.let { id ->
                                if (playersById[id]?.isBot == false) hapticToSend = id to "MY_TURN"
                            }
                        } else if (transition == "ROUND_SUMMARY") {
                            playRound = true
                        } else if (transition == "PODIUM") {
                            playWin = true
                        }
                        forceSync = true
                    }
                }

                ArcheryPhase.ROUND_SUMMARY -> {
                    cameraZoom += (1.0f - cameraZoom) * (dt * 6f).coerceAtMost(1f)
                    cameraFocusX += (ArcherySnapshot.BASE_TARGET_X - cameraFocusX) * (dt * 6f).coerceAtMost(1f)
                    cameraFocusY += (ArcherySnapshot.BASE_TARGET_Y - cameraFocusY) * (dt * 6f).coerceAtMost(1f)
                    stateBannerTimer -= dt
                    if (stateBannerTimer <= 0f) {
                        val nextEvent = proceedAfterRoundSummaryLocked()
                        if (nextEvent == "PODIUM") playWin = true
                        else playRound = true
                        forceSync = true
                    }
                }

                else -> Unit
            }
        }

        if (playWin) soundEngine.playWinFanfare()
        else if (playRound) soundEngine.playRoundFanfare()
        else if (playLoose) soundEngine.playArrowLoose()
        else if (playDraw) soundEngine.playDrawStart()
        else if (playHeartbeat) soundEngine.playHeartbeat()
        else if (playImpact != null) {
            when (playImpact) {
                "BOMB" -> soundEngine.playBomb()
                "BULLSEYE" -> soundEngine.playBullseye()
                "POP" -> soundEngine.playPop(golden = false)
                "MISS" -> soundEngine.playMiss()
                else -> soundEngine.playTargetHit()
            }
        }

        hapticToSend?.let { (pid, k) -> sendHaptic(pid, k) }
        return forceSync
    }

    private fun beginCurrentArcherTurnLocked() {
        phase = ArcheryPhase.AIMING
        activeFlight = null
        resetAimStateLocked()
        turnSecondsLeft = 24f
        cameraZoom = 1f
        cameraFocusX = ArcherySnapshot.BASE_TARGET_X
        cameraFocusY = ArcherySnapshot.BASE_TARGET_Y

        // 每位射手出箭前微调一阵自然风（保留风向连贯感，第 4 轮阵风变化更大）
        if (roundType == ArcheryRoundType.FINAL_SHOWDOWN) {
            windX = randomWindForRound(roundType)
        } else {
            windX = (windX + (Random.nextFloat() * 0.8f - 0.4f))
                .coerceIn(roundType.windRange.start, roundType.windRange.endInclusive)
        }

        // 若是嘉年华模式且存活靶子太少，自动刷新补齐靶面
        if (roundType.isCarnival && carnivalItems.count { it.alive && it.kind != CarnivalItemKind.BOMB } <= 3) {
            spawnCarnivalBoardLocked()
        }

        // 配置 AI 瞄准演出目标
        val active = activePlayerId?.let { playersById[it] }
        if (active != null && (active.isBot || !active.connected)) {
            botPhaseTimer = 0.85f
            botDesiredCharge = 0.76f + Random.nextFloat() * 0.16f
            if (roundType.isCarnival) {
                val pick = carnivalItems.filter { it.alive && it.kind != CarnivalItemKind.BOMB }.randomOrNull()
                if (pick != null) {
                    botTargetAimX = ((pick.x - ArcherySnapshot.BASE_TARGET_X) / 480f + (Random.nextFloat() * 0.14f - 0.07f)).coerceIn(-0.85f, 0.85f)
                    botTargetAimY = ((pick.y - ArcherySnapshot.BASE_TARGET_Y) / 265f + (Random.nextFloat() * 0.14f - 0.07f)).coerceIn(-0.8f, 0.8f)
                }
            } else {
                // 拟人风偏补偿 + 适度偏差（让真人有十足成就感击败 AI）
                val errX = (Random.nextFloat() * 2f - 1f) * 0.16f
                val errY = (Random.nextFloat() * 2f - 1f) * 0.16f
                botTargetAimX = ((-windX * 24f) / 480f + errX).coerceIn(-0.75f, 0.75f)
                botTargetAimY = (-0.06f + errY).coerceIn(-0.75f, 0.75f)
            }
        }
    }

    private fun fireCurrentArrowLocked(slipFatigue: Boolean) {
        val activeId = activePlayerId ?: return
        val active = playersById[activeId] ?: return
        val pwr = if (slipFatigue) 0.52f else drawCharge.coerceIn(0.18f, 1f)

        // 真实弹道物理：
        // 1) 重力下坠：75%~93% 满弦甜区下坠极微，松手太早下坠明显！
        val sweetFactor = (0.86f - pwr).coerceAtLeast(0f)
        val gravityDropY = sweetFactor.pow(1.55f) * 320f + (if (pwr < 0.70f) 24f else 4f)
        // 2) 侧风偏移：蓄力越强箭越快，受风偏越小
        val windDriftX = windX * 26f * (1.28f - 0.42f * pwr)
        val windDriftY = windY * 12f
        // 3) 手酸滑弦或超载抖动带来额外发散
        val slipErrX = if (slipFatigue) (Random.nextFloat() * 2f - 1f) * 140f else 0f
        val slipErrY = if (slipFatigue) (Random.nextFloat() * 2f - 1f) * 90f else 0f

        val landX = (reticleWorldX + windDriftX + slipErrX).coerceIn(80f, ArcherySnapshot.WORLD_W - 80f)
        val landY = (reticleWorldY + gravityDropY + windDriftY + slipErrY).coerceIn(80f, ArcherySnapshot.WORLD_H - 90f)
        val flightSec = (0.76f - pwr * 0.24f).coerceIn(0.46f, 0.78f)

        activeFlight = ArrowFlightState(
            shooterId = activeId,
            shooterColor = active.avatar.color,
            startX = 850f + smoothAimX * 120f,
            startY = 820f,
            targetX = landX,
            targetY = landY,
            arcHeight = 70f + (1f - pwr) * 115f,
            windCurveX = windDriftX * 0.45f,
            power = pwr,
            progress = 0f,
            durationSec = flightSec
        )
        isDrawing = false
        drawCharge = 0f
        drawHoldSec = 0f
        tremorIntensity = 0f
        phase = ArcheryPhase.FLIGHT
    }

    private fun resolveArrowImpactLocked(flight: ArrowFlightState): ArrowFlightState {
        val shooter = playersById[flight.shooterId] ?: return flight

        if (roundType.isCarnival) {
            // 嘉年华模式：检查命中的靶物（允许一箭双雕穿透两个重叠/邻近靶物！）
            val hitItems = mutableListOf<CarnivalItem>()
            for (i in carnivalItems.indices) {
                val it = carnivalItems[i]
                if (!it.alive) continue
                val d = hypot(flight.targetX - it.x, flight.targetY - it.y)
                if (d <= it.kind.radius + 22f) {
                    carnivalItems[i] = it.copy(alive = false)
                    hitItems.add(it)
                }
            }

            if (hitItems.isEmpty()) {
                stuckArrows.add(
                    StuckArrow(0f, 0f, flight.targetX, flight.targetY, attachedToTarget = false, shooter.id, shooter.avatar.color)
                )
                playersById[shooter.id] = shooter.copy(
                    arrowsShotInRound = shooter.arrowsShotInRound + 1,
                    lastShotScore = 0f,
                    lastShotLabel = "💨 空箭脱靶"
                )
                return flight.copy(
                    resolvedScore = 0f,
                    resolvedLabel = "💨 哎呀，射空了！",
                    resolvedDetail = "箭矢擦着气球呼啸飞过~",
                    isMiss = true,
                    accentColor = Color(0xFF94A3B8)
                )
            }

            val hitBomb = hitItems.any { it.kind == CarnivalItemKind.BOMB }
            val hitApple = hitItems.any { it.kind == CarnivalItemKind.GOLDEN_APPLE }
            var score = hitItems.sumOf { it.kind.points.toDouble() }.toFloat()
            val comboBonus = if (!hitBomb && hitItems.size >= 2) 10f else 0f
            score += comboBonus

            hitItems.forEach { it ->
                val burstCol = if (it.kind == CarnivalItemKind.BOMB) Color(0xFFEF4444) else it.tint
                spawnBurstLocked(it.x, it.y, burstCol, if (it.kind == CarnivalItemKind.BOMB) 36 else 22, 260f)
            }
            if (hitBomb) screenShake = 13f
            else if (hitApple || comboBonus > 0f) screenShake = 7f

            val label = when {
                hitBomb -> "💣 轰隆！炸中黑炸弹 ${formatSigned(score)} 分！"
                comboBonus > 0f -> "🔥 一箭双雕！！+${score.toInt()} 分！"
                hitApple -> "🍎 爆射金苹果！+${score.toInt()} 分！"
                else -> "${hitItems.first().kind.emoji} 精准命中！+${score.toInt()} 分！"
            }
            val detail = when {
                hitBomb -> "全靶场硝烟弥漫，惨遭扣分！"
                comboBonus > 0f -> "一箭连穿 ${hitItems.size} 个目标，额外触发 +10 暴击！"
                hitApple -> "苹果爆汁四溅，全场尖叫！"
                else -> "干得漂亮，继续收割高分！"
            }

            playersById[shooter.id] = shooter.copy(
                totalScore = shooter.totalScore + score,
                roundScore = shooter.roundScore + score,
                arrowsShotInRound = shooter.arrowsShotInRound + 1,
                lastShotScore = score,
                lastShotLabel = label,
                applesHit = shooter.applesHit + hitItems.count { it.kind == CarnivalItemKind.GOLDEN_APPLE },
                bombsHit = shooter.bombsHit + hitItems.count { it.kind == CarnivalItemKind.BOMB },
                maxSingleShot = max(shooter.maxSingleShot, score)
            )
            return flight.copy(
                resolvedScore = score,
                resolvedLabel = label,
                resolvedDetail = detail,
                isBullseye = hitApple || comboBonus > 0f,
                isBomb = hitBomb,
                accentColor = when {
                    hitBomb -> Color(0xFFEF4444)
                    hitApple || comboBonus > 0f -> Color(0xFFFDE047)
                    else -> Color(0xFF34D399)
                }
            )
        }

        // 标准十环 / 移动靶 / 双倍决胜 / 一箭定生死：计算相对实时靶心的精确距离！
        val offX = flight.targetX - targetCenterX
        val offY = flight.targetY - targetCenterY
        val dist = hypot(offX, offY)
        val r = roundType.targetRadius
        val hitTarget = dist <= r * 1.03f

        val rawRing = if (hitTarget) {
            val exact = 10.95f - (dist / r) * 10.0f
            ((exact * 10f).toInt() / 10f).coerceIn(1.0f, 10.9f)
        } else {
            0f
        }
        val finalScore = if (hitTarget) {
            ((rawRing * roundType.scoreMultiplier * 10f).toInt() / 10f)
        } else {
            0f
        }
        val isBullseye = rawRing >= 10.0f

        stuckArrows.add(
            StuckArrow(
                targetOffsetX = offX,
                targetOffsetY = offY,
                worldX = flight.targetX,
                worldY = flight.targetY,
                attachedToTarget = hitTarget,
                playerId = shooter.id,
                color = shooter.avatar.color,
                wobbleTimer = 0.7f
            )
        )

        if (isBullseye) {
            spawnBurstLocked(flight.targetX, flight.targetY, Color(0xFFFDE047), 30, 250f)
            screenShake = 8f
        } else if (hitTarget) {
            spawnBurstLocked(flight.targetX, flight.targetY, shooter.avatar.color, 14, 170f)
            screenShake = 3.5f
        } else {
            spawnBurstLocked(flight.targetX, flight.targetY, Color(0xFF86EFAC), 10, 130f)
        }

        val multTag = if (roundType.scoreMultiplier > 1f) " ×2 = ${format1(finalScore)} 分" else ""
        val label = when {
            rawRing >= 10.7f -> "👑 神乎其技！${format1(rawRing)} 环绝杀$multTag！"
            rawRing >= 10.0f -> "🎯 命中十环！${format1(rawRing)} 环$multTag！"
            rawRing >= 8.0f -> "🔥 精准 ${format1(rawRing)} 环$multTag！"
            hitTarget -> "🏹 命中 ${format1(rawRing)} 环$multTag"
            else -> "💨 脱靶了！0 环"
        }
        val detail = when {
            rawRing >= 10.7f -> "正中红心 X 点，箭神附体！"
            rawRing >= 10.0f -> "稳稳扎入冠军金圈，太强了！"
            hitTarget -> if (roundType == ArcheryRoundType.SUDDEN_DEATH) "距靶心 ${(dist * 0.8f).toInt()} 毫米！" else "箭羽稳稳钉在靶盘上！"
            else -> if (flight.power < 0.65f) "蓄力稍短箭矢下坠啦，下次多按一会儿！" else "受侧风吹偏了一点点，下次逆风微调！"
        }

        val updatedTotal = if (roundType == ArcheryRoundType.SUDDEN_DEATH) shooter.totalScore else shooter.totalScore + finalScore
        playersById[shooter.id] = shooter.copy(
            totalScore = updatedTotal,
            roundScore = shooter.roundScore + finalScore,
            arrowsShotInRound = shooter.arrowsShotInRound + 1,
            lastShotScore = finalScore,
            lastShotLabel = label,
            bullseyes = shooter.bullseyes + (if (isBullseye) 1 else 0),
            maxSingleShot = max(shooter.maxSingleShot, finalScore),
            suddenDeathDist = if (roundType == ArcheryRoundType.SUDDEN_DEATH) dist else shooter.suddenDeathDist
        )

        return flight.copy(
            resolvedScore = finalScore,
            resolvedLabel = label,
            resolvedDetail = detail,
            isBullseye = isBullseye,
            isMiss = !hitTarget,
            accentColor = when {
                isBullseye -> Color(0xFFFDE047)
                hitTarget -> shooter.avatar.color
                else -> Color(0xFF94A3B8)
            }
        )
    }

    private fun advanceAfterImpactLocked(): String {
        val ids = activePlayerIdsForRound
        if (ids.isEmpty()) {
            phase = ArcheryPhase.PODIUM
            return "PODIUM"
        }
        // 轮流制：第 1 箭全员各射 1 箭 -> 第 2 箭全员各射 1 箭，人人等待时间最短、节奏最刺激！
        if (turnPlayerCursor + 1 < ids.size) {
            turnPlayerCursor++
            activePlayerId = ids[turnPlayerCursor]
            beginCurrentArcherTurnLocked()
            return "NEXT_TURN"
        }
        if (currentArrowIndex < roundType.arrowsPerPlayer) {
            currentArrowIndex++
            turnPlayerCursor = 0
            activePlayerId = ids[0]
            beginCurrentArcherTurnLocked()
            return "NEXT_TURN"
        }

        // 本轮所有人的箭都射完啦！
        if (roundType == ArcheryRoundType.SUDDEN_DEATH) {
            // 按加赛离靶心距离最近者直接加微弱胜出分（+0.1）打破平局，进领奖台！
            val winnerId = ids.minByOrNull { playersById[it]?.suddenDeathDist ?: 9999f }
            if (winnerId != null) {
                playersById[winnerId]?.let { w ->
                    playersById[winnerId] = w.copy(totalScore = w.totalScore + 0.1f)
                }
            }
            phase = ArcheryPhase.PODIUM
            spawnBurstLocked(ArcherySnapshot.WORLD_W * 0.5f, ArcherySnapshot.WORLD_H * 0.35f, Color(0xFFFDE047), 48, 340f)
            return "PODIUM"
        }

        phase = ArcheryPhase.ROUND_SUMMARY
        stateBannerTimer = 3.2f
        return "ROUND_SUMMARY"
    }

    private fun proceedAfterRoundSummaryLocked(): String {
        val nextOrder = roundOrderIndex + 1
        if (nextOrder < mainRounds.size) {
            roundOrderIndex = nextOrder
            setupRoundLocked(mainRounds[nextOrder], playersById.keys.toList())
            return "NEXT_ROUND"
        }

        // 4 轮打完，检查榜首是否同分 -> 触发「👑 一箭定生死」加时绝杀！
        val sorted = playersById.values.sortedByDescending { it.totalScore }
        if (sorted.size >= 2 && abs(sorted[0].totalScore - sorted[1].totalScore) < 0.05f) {
            val topScore = sorted[0].totalScore
            val tiedIds = sorted.filter { abs(it.totalScore - topScore) < 0.05f }.map { it.id }
            setupRoundLocked(ArcheryRoundType.SUDDEN_DEATH, tiedIds)
            return "SUDDEN_DEATH"
        }

        phase = ArcheryPhase.PODIUM
        spawnBurstLocked(ArcherySnapshot.WORLD_W * 0.5f, ArcherySnapshot.WORLD_H * 0.35f, Color(0xFFFDE047), 48, 340f)
        return "PODIUM"
    }

    private fun updateTargetsLocked(dt: Float) {
        if (roundType.isMoving && !roundType.isCarnival) {
            val speed = if (roundType == ArcheryRoundType.FINAL_SHOWDOWN) 1.55f else 1.15f
            val amp = if (roundType == ArcheryRoundType.FINAL_SHOWDOWN) 310f else 265f
            targetCenterX = ArcherySnapshot.BASE_TARGET_X + sin(elapsedSec * speed) * amp
            targetCenterY = ArcherySnapshot.BASE_TARGET_Y + sin(elapsedSec * speed * 0.6f) * 18f
        } else {
            targetCenterX = ArcherySnapshot.BASE_TARGET_X
            targetCenterY = ArcherySnapshot.BASE_TARGET_Y
        }

        if (roundType.isCarnival) {
            for (i in carnivalItems.indices) {
                val it = carnivalItems[i]
                if (!it.alive) continue
                var nx = it.x + it.vx * dt
                var nvx = it.vx
                if (nx < 310f) {
                    nx = 310f
                    nvx = abs(nvx)
                } else if (nx > ArcherySnapshot.WORLD_W - 310f) {
                    nx = ArcherySnapshot.WORLD_W - 310f
                    nvx = -abs(nvx)
                }
                val ny = it.baseY + sin(elapsedSec * it.bobSpeed + it.phase) * it.bobAmp
                carnivalItems[i] = it.copy(x = nx, y = ny, vx = nvx)
            }
        }
    }

    private fun updateAmbientAndEffectsLocked(dt: Float) {
        // 靶上插箭的震颤衰减
        for (i in stuckArrows.indices) {
            val arr = stuckArrows[i]
            if (arr.wobbleTimer > 0f) {
                stuckArrows[i] = arr.copy(wobbleTimer = (arr.wobbleTimer - dt).coerceAtLeast(0f))
            }
        }
        // 随风飘舞的花瓣 / 风丝
        for (i in petals.indices) {
            val pt = petals[i]
            val driftX = (windX * 52f + (if (abs(windX) < 0.2f) 18f else 0f)) * pt.speedScale
            val fallY = (32f + abs(windX) * 6f) * pt.speedScale
            var nx = pt.x + driftX * dt
            var ny = pt.y + fallY * dt
            if (nx < -20f) nx = ArcherySnapshot.WORLD_W + 20f
            if (nx > ArcherySnapshot.WORLD_W + 20f) nx = -20f
            if (ny > ArcherySnapshot.WORLD_H * 0.78f) {
                ny = -15f
                nx = Random.nextFloat() * ArcherySnapshot.WORLD_W
            }
            petals[i] = pt.copy(x = nx, y = ny, rotDeg = (pt.rotDeg + dt * 90f * pt.speedScale) % 360f)
        }
        // 粒子火花
        val pi = particles.listIterator()
        while (pi.hasNext()) {
            val pt = pi.next()
            val nl = pt.life - dt
            if (nl <= 0f) pi.remove()
            else pi.set(
                pt.copy(
                    x = pt.x + pt.vx * dt,
                    y = pt.y + pt.vy * dt,
                    vx = pt.vx * (1f - 2.0f * dt),
                    vy = pt.vy + 220f * dt,
                    life = nl
                )
            )
        }
    }

    private fun spawnBurstLocked(x: Float, y: Float, color: Color, count: Int, speed: Float) {
        if (particles.size > 160) return
        repeat(count) {
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = speed * (0.3f + Random.nextFloat() * 0.8f)
            val life = 0.42f + Random.nextFloat() * 0.55f
            particles.add(ArcheryParticle(x, y, cos(a) * s, sin(a) * s - 40f, 4.5f + Random.nextFloat() * 4.5f, color, life, life))
        }
    }

    private fun sendHaptic(playerId: String, kind: String) {
        val cid = playerToClientId[playerId] ?: return
        lanServer.sendTo(cid, JSONObject().apply { put("type", "haptic"); put("kind", kind) }.toString())
    }

    private fun syncAllClients(force: Boolean) {
        val now = System.currentTimeMillis()
        val interval = if (_snapshot.value.isDrawing) 75L else 180L
        if (!force && now - lastClientSyncMs < interval) return
        lastClientSyncMs = now

        val snap = _snapshot.value
        val ranked = snap.players.sortedByDescending { it.totalScore }
        val rankMap = ranked.mapIndexed { idx, p -> p.id to (idx + 1) }.toMap()
        val activeName = snap.players.firstOrNull { it.id == snap.activePlayerId }?.name.orEmpty()

        val sentPids = mutableSetOf<String>()
        for (p in snap.players) {
            if (p.isBot) continue
            val cid = playerToClientId[p.id] ?: continue
            sentPids.add(p.id)
            val isMyTurn = p.id == snap.activePlayerId
            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("roundTitle", if (snap.phase == ArcheryPhase.LOBBY) "准备大厅 · 4 轮赛制" else snap.roundType.title)
                put("isMyTurn", isMyTurn)
                put("activeName", activeName)
                put("score", p.totalScore.toDouble())
                put("rank", rankMap[p.id] ?: 1)
                put("arrowIdx", snap.currentArrowIndex)
                put("arrowsTotal", snap.roundType.arrowsPerPlayer)
                put("turnSec", snap.turnSecondsLeft.toInt().coerceAtLeast(0))
                put("drawing", isMyTurn && snap.isDrawing)
                put("charge", if (isMyTurn) snap.drawCharge.toDouble() else 0.0)
                put("tremor", if (isMyTurn) snap.tremorIntensity.toDouble() else 0.0)
                put("lastLabel", snap.activeFlight?.resolvedLabel?.ifBlank { p.lastShotLabel } ?: p.lastShotLabel)
                put("windX", snap.windX.toDouble())
            }.toString()
            lanServer.sendTo(cid, msg)
        }

        // 中途连入的手机也同步状态
        for ((pid, cid) in playerToClientId.entries) {
            if (pid in sentPids) continue
            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("roundTitle", snap.roundType.title)
                put("isMyTurn", false)
                put("activeName", activeName)
                put("score", 0.0)
                put("rank", snap.players.size + 1)
                put("arrowIdx", 1)
                put("arrowsTotal", 2)
                put("turnSec", 0)
                put("drawing", false)
                put("charge", 0.0)
                put("tremor", 0.0)
                put("lastLabel", "")
                put("windX", snap.windX.toDouble())
            }.toString()
            lanServer.sendTo(cid, msg)
        }
    }

    private fun buildSnapshotLocked(): ArcherySnapshot = ArcherySnapshot(
        phase = phase,
        roundType = roundType,
        roundOrderIndex = roundOrderIndex,
        totalPlannedRounds = mainRounds.size,
        fillBotIfSolo = fillBotIfSolo,
        players = playersById.values.toList(),
        activePlayerId = activePlayerId,
        currentArrowIndex = currentArrowIndex,
        turnSecondsLeft = turnSecondsLeft,
        stateBannerTimer = stateBannerTimer,
        aimX = smoothAimX,
        aimY = smoothAimY,
        reticleWorldX = reticleWorldX,
        reticleWorldY = reticleWorldY,
        isDrawing = isDrawing,
        drawCharge = drawCharge,
        drawHoldSec = drawHoldSec,
        tremorIntensity = tremorIntensity,
        targetCenterX = targetCenterX,
        targetCenterY = targetCenterY,
        windX = windX,
        windY = windY,
        stuckArrows = stuckArrows.toList(),
        carnivalItems = carnivalItems.toList(),
        activeFlight = activeFlight,
        petals = petals.toList(),
        particles = particles.toList(),
        cameraZoom = cameraZoom,
        cameraFocusX = cameraFocusX,
        cameraFocusY = cameraFocusY,
        screenShake = screenShake,
        elapsedSec = elapsedSec
    )

    private fun publishSnapshot() {
        _snapshot.value = synchronized(lock) { buildSnapshotLocked() }
    }

    private fun format1(v: Float): String = String.format(Locale.US, "%.1f", v)
    private fun formatSigned(v: Float): String = if (v >= 0f) "+${v.toInt()}" else "${v.toInt()}"
}
