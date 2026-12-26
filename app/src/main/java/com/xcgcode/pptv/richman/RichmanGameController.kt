package com.xcgcode.pptv.richman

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
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * 4K 客厅超级大富翁核心回合引擎：
 * - 完整管理 2~8 人扫码入座、双 4K 主题地图、3D 骰子翻滚、逐格跳跃动画、路障拦截、收租金币飞舞；
 * - 7 张爆笑阴间道具卡（遥控骰子/路障/顺手牵羊/强购/均贫卡/拆迁炸弹/免费金盾）+ 14 条爆笑新闻奇遇；
 * - 内置智能 AI 陪玩（1 人单测或 2 人凑局自动补位，3 人以上纯真人也可随时切换）。
 */
class RichmanGameController(
    private val scope: CoroutineScope,
    private val avatarByteProvider: (Int) -> ByteArray? = { null }
) {
    private val soundEngine = RichmanSoundEngine(scope)
    private val lock = Any()

    private val _snapshot = MutableStateFlow(RichmanSnapshot())
    val snapshot: StateFlow<RichmanSnapshot> = _snapshot.asStateFlow()

    private val _serverAddress = MutableStateFlow<Pair<String, Int>?>(null)
    val serverAddress: StateFlow<Pair<String, Int>?> = _serverAddress.asStateFlow()

    private val humansById = LinkedHashMap<String, RichmanPlayerState>()
    private val playersById = LinkedHashMap<String, RichmanPlayerState>()
    private val clientToPlayerId = ConcurrentHashMap<String, String>()
    private val playerToClientId = ConcurrentHashMap<String, String>()

    private var phase = RichmanPhase.LOBBY
    private var mapIndex = 0
    private var maxRounds = 15
    private var currentRound = 1
    private var fillBotIfSolo = true

    private var subPhase = TurnSubPhase.WAIT_ROLL
    private var activePlayerId: String? = null
    private var turnOrderIndex = 0
    private var turnTimerSec = 30f
    private var usedCardThisTurn = false

    private var diceValue = 6
    private var targetDiceValue = 6
    private var diceAnimTimer = 0f

    private var stepsRemaining = 0
    private var stepMoveProgress = 0f
    private var stepFromTile = 0
    private var stepToTile = 0
    private var bannerHoldTimer = 0f
    private var botThinkTimer = 0f

    private val tileStates = MutableList(RichmanMaps.TILE_COUNT) { TileRuntimeState() }
    private var pendingPrompt: PendingPrompt? = null
    private var newsBanner: NewsBanner? = null
    private val flyingCoins = mutableListOf<FlyingCoin>()
    private val particles = mutableListOf<RichmanParticle>()
    private var elapsedSec = 0f
    private var screenShake = 0f

    private var loopJob: Job? = null
    private var lastClientSyncMs = 0L

    private val lanServer = RichmanLanServer(
        scope = scope,
        onClientMessage = { cid, text -> handleIncomingMessage(cid, text) },
        onClientDisconnected = { cid -> handleClientDisconnected(cid) },
        avatarByteProvider = avatarByteProvider
    )

    fun startHost() {
        stopHost()
        synchronized(lock) {
            phase = RichmanPhase.LOBBY
            mapIndex = 0
            maxRounds = 15
            currentRound = 1
            humansById.clear()
            playersById.clear()
            clientToPlayerId.clear()
            playerToClientId.clear()
            resetBoardLocked()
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

    fun selectMap(idx: Int) {
        synchronized(lock) {
            mapIndex = ((idx % RichmanMaps.all.size) + RichmanMaps.all.size) % RichmanMaps.all.size
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun selectRounds(rounds: Int) {
        synchronized(lock) {
            maxRounds = rounds.coerceIn(8, 30)
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun toggleFillBots() {
        synchronized(lock) {
            fillBotIfSolo = !fillBotIfSolo
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun returnToLobby() {
        synchronized(lock) {
            phase = RichmanPhase.LOBBY
            playersById.clear()
            playersById.putAll(humansById)
            resetBoardLocked()
        }
        publishSnapshot()
        syncAllClients(force = true)
    }

    fun startMatch() {
        var firstHumanToNotify: String? = null
        synchronized(lock) {
            resetBoardLocked()
            val map = RichmanMaps.all[mapIndex]
            val startTile = map.tiles.first()
            playersById.clear()

            humansById.values.filter { it.connected }.forEach { h ->
                playersById[h.id] = h.copy(
                    tileIndex = 0,
                    visualX = startTile.x,
                    visualY = startTile.y,
                    jumpOffsetY = 0f,
                    cash = 15000,
                    cards = listOf(randomCard(), randomCard()),
                    freePassActive = false,
                    skipTurns = 0,
                    bankrupt = false,
                    tollsCollected = 0,
                    tollsPaid = 0,
                    cardsUsed = 0
                )
            }

            // 没人或人数不足时补齐 AI 富豪（3 位真人以上则纯真人开搓，若开启陪玩可最多补到 3~4 人）
            val minPlayers = when {
                playersById.isEmpty() -> 3
                playersById.size == 1 -> 3
                fillBotIfSolo && playersById.size == 2 -> 3
                else -> playersById.size
            }
            val usedAv = playersById.values.map { it.avatarId }.toMutableSet()
            var botIdx = 1
            while (playersById.size < minPlayers) {
                val avId = (0 until RichmanAvatars.all.size).firstOrNull { it !in usedAv } ?: (botIdx % RichmanAvatars.all.size)
                usedAv.add(avId)
                val av = RichmanAvatars.byId(avId)
                val bid = "bot_$botIdx"
                playersById[bid] = RichmanPlayerState(
                    id = bid,
                    name = "${av.label}(AI)",
                    avatarId = avId,
                    isBot = true,
                    connected = true,
                    tileIndex = 0,
                    visualX = startTile.x,
                    visualY = startTile.y,
                    cash = 15000,
                    cards = listOf(randomCard(), randomCard())
                )
                botIdx++
            }

            phase = RichmanPhase.PLAYING
            currentRound = 1
            turnOrderIndex = 0
            val firstId = playersById.keys.firstOrNull()
            activePlayerId = firstId
            subPhase = TurnSubPhase.WAIT_ROLL
            turnTimerSec = 30f
            usedCardThisTurn = false
            botThinkTimer = 1.1f
            newsBanner = NewsBanner(
                headline = "🏛️ ${map.name} · 正式开盘！",
                detail = "每人获赠 ¥15,000 启动资金 + 2 张秘密道具卡，${maxRounds} 回合后总资产最高者加冕首富！",
                accent = Color(0xFFF59E0B),
                icon = "🎉"
            )
            if (firstId != null && playersById[firstId]?.isBot == false) {
                firstHumanToNotify = firstId
            }
        }
        publishSnapshot()
        syncAllClients(force = true)
        soundEngine.playBuyOrBuild()
        firstHumanToNotify?.let { sendHaptic(it, "MY_TURN") }
    }

    private fun resetBoardLocked() {
        for (i in tileStates.indices) tileStates[i] = TileRuntimeState()
        pendingPrompt = null
        newsBanner = null
        flyingCoins.clear()
        particles.clear()
        stepsRemaining = 0
        stepMoveProgress = 0f
        diceAnimTimer = 0f
        bannerHoldTimer = 0f
        screenShake = 0f
    }

    private fun handleIncomingMessage(clientId: String, text: String) {
        runCatching {
            val obj = JSONObject(text)
            when (obj.optString("type")) {
                "join" -> {
                    val reqId = obj.optString("id").ifBlank { clientId }
                    val avId = obj.optInt("avatar", humansById.size % RichmanAvatars.all.size)
                    val rawName = obj.optString("name").trim().take(8)
                    val name = rawName.ifBlank { RichmanAvatars.byId(avId).label }

                    synchronized(lock) {
                        clientToPlayerId[clientId] = reqId
                        playerToClientId[reqId] = clientId
                        val stTile = RichmanMaps.all[mapIndex].tiles.first()
                        val updated = humansById[reqId]?.copy(name = name, avatarId = avId, connected = true)
                            ?: RichmanPlayerState(
                                id = reqId, name = name, avatarId = avId,
                                isBot = false, connected = true,
                                visualX = stTile.x, visualY = stTile.y
                            )
                        humansById[reqId] = updated
                        if (phase == RichmanPhase.LOBBY) {
                            playersById[reqId] = updated
                        } else if (playersById.containsKey(reqId)) {
                            playersById[reqId] = playersById[reqId]!!.copy(name = name, avatarId = avId, connected = true)
                        }
                    }
                    publishSnapshot()
                    syncAllClients(force = true)
                }

                "roll" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    triggerDiceRoll(pid, forcedDice = null)
                }

                "buy" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val confirm = obj.optBoolean("confirm", false)
                    handleBuyDecision(pid, confirm)
                }

                "teleport" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val targetTile = obj.optInt("tileIndex", 0)
                    handleTeleportDecision(pid, targetTile)
                }

                "card" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val cardIdx = obj.optInt("cardIndex", -1)
                    val param = obj.optString("param", "")
                    handlePlayCard(pid, cardIdx, param)
                }

                "emote" -> {
                    val pid = clientToPlayerId[clientId] ?: return
                    val emo = obj.optString("emoji").take(8)
                    if (emo.isBlank()) return
                    synchronized(lock) {
                        playersById[pid]?.let { playersById[pid] = it.copy(emote = emo, emoteTimer = 2.6f) }
                    }
                }

                "map" -> selectMap(obj.optInt("index", 0))
                "rounds" -> selectRounds(obj.optInt("value", 15))
                "start" -> startMatch()
            }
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

    private fun triggerDiceRoll(playerId: String, forcedDice: Int?) {
        var started = false
        synchronized(lock) {
            if (phase != RichmanPhase.PLAYING || subPhase != TurnSubPhase.WAIT_ROLL || activePlayerId != playerId) return
            targetDiceValue = forcedDice?.coerceIn(1, 6) ?: Random.nextInt(1, 7)
            diceAnimTimer = 0.92f
            subPhase = TurnSubPhase.ROLLING_DICE
            newsBanner = null
            started = true
        }
        if (started) {
            soundEngine.playDiceRoll()
            publishSnapshot()
            syncAllClients(force = true)
        }
    }

    private fun handleBuyDecision(playerId: String, confirm: Boolean) {
        var bought = false
        synchronized(lock) {
            if (phase != RichmanPhase.PLAYING || subPhase != TurnSubPhase.AWAIT_BUY || activePlayerId != playerId) return
            val prompt = pendingPrompt ?: return
            val player = playersById[playerId] ?: return
            val map = RichmanMaps.all[mapIndex]
            val tile = map.tiles[prompt.tileIndex]

            if (confirm && player.cash >= prompt.cost) {
                playersById[playerId] = player.copy(cash = player.cash - prompt.cost)
                tileStates[prompt.tileIndex] = tileStates[prompt.tileIndex].copy(
                    ownerId = playerId,
                    level = prompt.nextLevel
                )
                spawnBurstLocked(tile.x, tile.y, player.avatar.color, 18, 210f)
                val actionLabel = when (prompt.nextLevel) {
                    0 -> "购入地标【${tile.name}】"
                    1 -> "建成精品小屋【${tile.name}】"
                    2 -> "升级豪华别墅【${tile.name}】"
                    else -> "落成五星地标摩天楼【${tile.name}】👑"
                }
                newsBanner = NewsBanner(
                    headline = "🏗️ ${player.name} $actionLabel！",
                    detail = "花费 ¥${prompt.cost}，如今过路费已高达 ¥${prompt.nextRent}！",
                    accent = player.avatar.color,
                    icon = tile.icon
                )
                bought = true
            } else {
                newsBanner = NewsBanner(
                    headline = "${player.name} 放弃了【${tile.name}】",
                    detail = "留着现金等待更好的抄底机会~",
                    accent = Color(0xFF94A3B8),
                    icon = "👋"
                )
            }
            pendingPrompt = null
            subPhase = TurnSubPhase.EVENT_BANNER
            bannerHoldTimer = if (bought) 1.75f else 1.0f
        }
        if (bought) soundEngine.playBuyOrBuild()
        publishSnapshot()
        syncAllClients(force = true)
    }

    private fun handleTeleportDecision(playerId: String, targetTileIdx: Int) {
        var hopped = false
        synchronized(lock) {
            if (phase != RichmanPhase.PLAYING || subPhase != TurnSubPhase.AWAIT_TELEPORT || activePlayerId != playerId) return
            val player = playersById[playerId] ?: return
            val map = RichmanMaps.all[mapIndex]
            val idx = ((targetTileIdx % map.tiles.size) + map.tiles.size) % map.tiles.size
            val dest = map.tiles[idx]
            playersById[playerId] = player.copy(tileIndex = idx, visualX = dest.x, visualY = dest.y, jumpOffsetY = 0f)
            spawnBurstLocked(dest.x, dest.y, Color(0xFF38BDF8), 20, 220f)
            hopped = true
            resolveLandedTileLocked(playerId, idx)
        }
        if (hopped) soundEngine.playCardCast()
        publishSnapshot()
        syncAllClients(force = true)
    }

    private fun handlePlayCard(playerId: String, cardIndex: Int, param: String) {
        var playedBomb = false
        var playedCast = false
        var startRemoteRoll: Int? = null

        synchronized(lock) {
            if (phase != RichmanPhase.PLAYING || subPhase != TurnSubPhase.WAIT_ROLL || activePlayerId != playerId) return
            if (usedCardThisTurn) return
            val player = playersById[playerId] ?: return
            if (cardIndex !in player.cards.indices) return
            val card = player.cards[cardIndex]
            val remainCards = player.cards.toMutableList().apply { removeAt(cardIndex) }
            val map = RichmanMaps.all[mapIndex]

            when (card) {
                RichmanCardType.REMOTE_DICE -> {
                    val steps = param.toIntOrNull()?.coerceIn(1, 6) ?: 6
                    playersById[playerId] = player.copy(cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    usedCardThisTurn = true
                    newsBanner = NewsBanner(
                        headline = "🎲 ${player.name} 启动【遥控骰子】！",
                        detail = "精准锁定 $steps 步，指哪打哪！",
                        accent = Color(0xFF38BDF8),
                        icon = "🎲"
                    )
                    startRemoteRoll = steps
                    playedCast = true
                }

                RichmanCardType.ROADBLOCK -> {
                    val tileIdx = param.toIntOrNull()?.coerceIn(0, map.tiles.lastIndex)
                        ?: ((player.tileIndex + 3) % map.tiles.size)
                    tileStates[tileIdx] = tileStates[tileIdx].copy(hasRoadblock = true)
                    playersById[playerId] = player.copy(cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    usedCardThisTurn = true
                    val t = map.tiles[tileIdx]
                    spawnBurstLocked(t.x, t.y, Color(0xFFEF4444), 16, 180f)
                    newsBanner = NewsBanner(
                        headline = "🚧 ${player.name} 在【${t.name}】埋下路障！",
                        detail = "下一位路过此地的倒霉蛋将被迫原地急刹！",
                        accent = Color(0xFFEF4444),
                        icon = "🚧"
                    )
                    playedCast = true
                }

                RichmanCardType.STEAL_CASH -> {
                    val target = playersById[param]?.takeIf { !it.bankrupt && it.id != playerId }
                        ?: playersById.values.filter { !it.bankrupt && it.id != playerId }.maxByOrNull { it.cash }
                        ?: return
                    val stolen = (target.cash * 0.20f).toInt().coerceIn(300, 2000).coerceAtMost(target.cash.coerceAtLeast(0))
                    playersById[target.id] = target.copy(cash = target.cash - stolen)
                    playersById[playerId] = player.copy(cash = player.cash + stolen, cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    usedCardThisTurn = true
                    spawnCoinsLocked(target.visualX, target.visualY, player.visualX, player.visualY, 10)
                    newsBanner = NewsBanner(
                        headline = "💰 ${player.name} 对 ${target.name} 使出【顺手牵羊】！",
                        detail = "神不知鬼不觉顺走了 ¥$stolen 现金！",
                        accent = Color(0xFFFACC15),
                        icon = "💰"
                    )
                    playedCast = true
                }

                RichmanCardType.GRAB_LAND -> {
                    val target = playersById[param]?.takeIf { !it.bankrupt && it.id != playerId }
                        ?: playersById.values.filter { !it.bankrupt && it.id != playerId }.firstOrNull()
                        ?: return
                    val propIdx = tileStates.indices
                        .filter { tileStates[it].ownerId == target.id && tileStates[it].level < 3 }
                        .maxByOrNull { map.tiles[it].basePrice + tileStates[it].level * 1000 }
                    if (propIdx == null) {
                        newsBanner = NewsBanner("🔄 对方没有可强购的地产！", "强购卡已退回手牌。", Color(0xFF94A3B8), "🔄")
                        return@synchronized
                    }
                    val tile = map.tiles[propIdx]
                    val cost = tile.basePrice
                    if (player.cash < cost) {
                        newsBanner = NewsBanner("💸 现金不足 ¥$cost，无法强购【${tile.name}】！", "卡牌已退回手牌。", Color(0xFFFCA5A5), "💸")
                        return@synchronized
                    }
                    tileStates[propIdx] = tileStates[propIdx].copy(ownerId = playerId)
                    playersById[playerId] = player.copy(cash = player.cash - cost, cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    playersById[target.id] = target.copy(cash = target.cash + cost)
                    usedCardThisTurn = true
                    spawnBurstLocked(tile.x, tile.y, player.avatar.color, 20, 220f)
                    newsBanner = NewsBanner(
                        headline = "🔄 ${player.name} 强行收购了 ${target.name} 的【${tile.name}】！",
                        detail = "按原价 ¥$cost 霸道过户，气死老房东！",
                        accent = Color(0xFFA855F7),
                        icon = "🔄"
                    )
                    playedCast = true
                }

                RichmanCardType.EQUALIZE -> {
                    val alive = playersById.values.filter { !it.bankrupt }
                    if (alive.isEmpty()) return
                    val totalCash = alive.sumOf { it.cash.coerceAtLeast(0) }
                    val avg = totalCash / alive.size
                    alive.forEach { p ->
                        playersById[p.id] = p.copy(
                            cash = avg,
                            cards = if (p.id == playerId) remainCards else p.cards,
                            cardsUsed = if (p.id == playerId) p.cardsUsed + 1 else p.cardsUsed
                        )
                    }
                    usedCardThisTurn = true
                    screenShake = 9f
                    spawnBurstLocked(RichmanMaps.WORLD_W * 0.5f, RichmanMaps.WORLD_H * 0.5f, Color(0xFFFDE047), 32, 320f)
                    newsBanner = NewsBanner(
                        headline = "⚖️ 核爆警报！${player.name} 打出【均贫卡】！！",
                        detail = "全场所有人的现金充公重分，现在人人都有 ¥$avg！土豪心态崩了！",
                        accent = Color(0xFFF43F5E),
                        icon = "⚖️"
                    )
                    playedBomb = true
                }

                RichmanCardType.DEMOLISH -> {
                    val target = playersById[param]?.takeIf { !it.bankrupt && it.id != playerId }
                        ?: playersById.values.filter { !it.bankrupt && it.id != playerId }.firstOrNull()
                        ?: return
                    val bestIdx = tileStates.indices
                        .filter { tileStates[it].ownerId == target.id && tileStates[it].level > 0 }
                        .maxByOrNull { tileStates[it].level * 10000 + map.tiles[it].basePrice }
                    if (bestIdx == null) {
                        newsBanner = NewsBanner("💣 对方目前没有楼可拆！", "拆迁炸弹已退回手牌。", Color(0xFF94A3B8), "💣")
                        return@synchronized
                    }
                    val tile = map.tiles[bestIdx]
                    tileStates[bestIdx] = tileStates[bestIdx].copy(level = (tileStates[bestIdx].level - 1).coerceAtLeast(0))
                    playersById[playerId] = player.copy(cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    usedCardThisTurn = true
                    screenShake = 8f
                    spawnBurstLocked(tile.x, tile.y, Color(0xFFFB7185), 24, 240f)
                    newsBanner = NewsBanner(
                        headline = "💣 轰隆！${player.name} 炸掉了 ${target.name} 的【${tile.name}】！",
                        detail = "建筑等级 -1，现场一片欢呼（房东除外）！",
                        accent = Color(0xFFFB7185),
                        icon = "💣"
                    )
                    playedBomb = true
                }

                RichmanCardType.FREE_PASS -> {
                    playersById[playerId] = player.copy(freePassActive = true, cards = remainCards, cardsUsed = player.cardsUsed + 1)
                    usedCardThisTurn = true
                    spawnBurstLocked(player.visualX, player.visualY, Color(0xFF34D399), 16, 180f)
                    newsBanner = NewsBanner(
                        headline = "🛡️ ${player.name} 开启【免费金盾】！",
                        detail = "下次踩到对手五星酒店直接 ¥0 免单走人！",
                        accent = Color(0xFF34D399),
                        icon = "🛡️"
                    )
                    playedCast = true
                }
            }
        }

        if (playedBomb) soundEngine.playBomb()
        else if (playedCast) soundEngine.playCardCast()
        publishSnapshot()
        syncAllClients(force = true)
        startRemoteRoll?.let { triggerDiceRoll(playerId, forcedDice = it) }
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
        var playDice = false
        var playHop = false
        var playCash = false
        var playRent = false
        var playCard = false
        var playWin = false
        var hapticToSend: Pair<String, String>? = null
        var forceSync = false

        synchronized(lock) {
            elapsedSec += dt
            screenShake = max(0f, screenShake - dt * 24f)
            updateEffectsLocked(dt)

            // 更新表情气泡
            for (id in playersById.keys.toList()) {
                val p = playersById[id] ?: continue
                if (p.emoteTimer > 0f) {
                    val left = (p.emoteTimer - dt).coerceAtLeast(0f)
                    playersById[id] = p.copy(emoteTimer = left, emote = if (left > 0f) p.emote else null)
                }
            }

            if (phase != RichmanPhase.PLAYING) return@synchronized
            val activeId = activePlayerId ?: return@synchronized
            val active = playersById[activeId] ?: return@synchronized
            val map = RichmanMaps.all[mapIndex]

            when (subPhase) {
                TurnSubPhase.WAIT_ROLL -> {
                    if (active.skipTurns > 0) {
                        playersById[activeId] = active.copy(skipTurns = active.skipTurns - 1)
                        newsBanner = NewsBanner(
                            headline = "🚔 ${active.name} 交通管制休息中",
                            detail = "本回合暂停行动，下回合满血复活！",
                            accent = Color(0xFF94A3B8),
                            icon = "🚔"
                        )
                        subPhase = TurnSubPhase.EVENT_BANNER
                        bannerHoldTimer = 1.5f
                        forceSync = true
                    } else if (active.isBot || !active.connected) {
                        botThinkTimer -= dt
                        if (botThinkTimer <= 0f) {
                            // AI 偶尔也会用道具卡制造节目效果
                            if (!usedCardThisTurn && active.cards.isNotEmpty() && Random.nextFloat() < 0.35f) {
                                val cIdx = active.cards.indexOfFirst { it != RichmanCardType.REMOTE_DICE && it != RichmanCardType.ROADBLOCK }
                                if (cIdx >= 0) {
                                    // 留到解锁后直接 roll，先简单出免单或均贫
                                    val c = active.cards[cIdx]
                                    if (c == RichmanCardType.FREE_PASS) {
                                        val rem = active.cards.toMutableList().apply { removeAt(cIdx) }
                                        playersById[activeId] = active.copy(freePassActive = true, cards = rem, cardsUsed = active.cardsUsed + 1)
                                        usedCardThisTurn = true
                                    }
                                }
                            }
                            targetDiceValue = Random.nextInt(1, 7)
                            diceAnimTimer = 0.85f
                            subPhase = TurnSubPhase.ROLLING_DICE
                            newsBanner = null
                            playDice = true
                            forceSync = true
                        }
                    } else {
                        turnTimerSec = max(0f, turnTimerSec - dt)
                        if (turnTimerSec <= 0f) {
                            targetDiceValue = Random.nextInt(1, 7)
                            diceAnimTimer = 0.85f
                            subPhase = TurnSubPhase.ROLLING_DICE
                            newsBanner = null
                            playDice = true
                            forceSync = true
                        }
                    }
                }

                TurnSubPhase.ROLLING_DICE -> {
                    diceAnimTimer -= dt
                    if (diceAnimTimer > 0.12f) {
                        if ((elapsedSec * 22f).toInt() % 2 == 0) {
                            diceValue = Random.nextInt(1, 7)
                        }
                    } else {
                        diceValue = targetDiceValue
                    }
                    if (diceAnimTimer <= 0f) {
                        diceValue = targetDiceValue
                        stepsRemaining = targetDiceValue
                        stepFromTile = active.tileIndex
                        stepToTile = (active.tileIndex + 1) % map.tiles.size
                        stepMoveProgress = 0f
                        subPhase = TurnSubPhase.MOVING
                        playHop = true
                        forceSync = true
                    }
                }

                TurnSubPhase.MOVING -> {
                    stepMoveProgress += dt / 0.26f
                    val fromT = map.tiles[stepFromTile]
                    val toT = map.tiles[stepToTile]
                    val t = stepMoveProgress.coerceIn(0f, 1f)
                    val vx = fromT.x + (toT.x - fromT.x) * t
                    val vy = fromT.y + (toT.y - fromT.y) * t
                    val jumpY = sin(t * PI.toFloat()) * 28f
                    playersById[activeId] = active.copy(visualX = vx, visualY = vy, jumpOffsetY = jumpY)

                    if (stepMoveProgress >= 1f) {
                        var cur = playersById[activeId]!!.copy(
                            tileIndex = stepToTile,
                            visualX = toT.x,
                            visualY = toT.y,
                            jumpOffsetY = 0f
                        )
                        // 经过起点领 ¥2000 补贴！
                        if (stepToTile == 0 && stepsRemaining > 1) {
                            cur = cur.copy(cash = cur.cash + 2000)
                            spawnBurstLocked(toT.x, toT.y, Color(0xFFFDE047), 14, 180f)
                            playCash = true
                        }
                        playersById[activeId] = cur
                        stepsRemaining--

                        // 检查是否撞上对手埋伏的路障！
                        if (tileStates[stepToTile].hasRoadblock) {
                            tileStates[stepToTile] = tileStates[stepToTile].copy(hasRoadblock = false)
                            stepsRemaining = 0
                            screenShake = 6f
                            newsBanner = NewsBanner(
                                headline = "🚧 急刹车！${cur.name} 撞上【${toT.name}】路障！",
                                detail = "被迫提前停下！到底是谁设的局？！",
                                accent = Color(0xFFEF4444),
                                icon = "🚧"
                            )
                        }

                        if (stepsRemaining > 0) {
                            stepFromTile = stepToTile
                            stepToTile = (stepToTile + 1) % map.tiles.size
                            stepMoveProgress = 0f
                            playHop = true
                        } else {
                            val outcome = resolveLandedTileLocked(activeId, stepToTile)
                            if (outcome == "RENT") {
                                playRent = true
                                hapticToSend = activeId to "RENT"
                            } else if (outcome == "GAIN") {
                                playCash = true
                                hapticToSend = activeId to "GAIN"
                            } else if (outcome == "CARD") {
                                playCard = true
                                hapticToSend = activeId to "GAIN"
                            }
                            forceSync = true
                        }
                    }
                }

                TurnSubPhase.AWAIT_BUY -> {
                    val prompt = pendingPrompt
                    if (prompt == null) {
                        subPhase = TurnSubPhase.EVENT_BANNER
                        bannerHoldTimer = 0.8f
                    } else if (active.isBot || !active.connected) {
                        botThinkTimer -= dt
                        if (botThinkTimer <= 0f) {
                            val shouldBuy = active.cash - prompt.cost >= 2200
                            val tile = map.tiles[prompt.tileIndex]
                            if (shouldBuy) {
                                playersById[activeId] = active.copy(cash = active.cash - prompt.cost)
                                tileStates[prompt.tileIndex] = tileStates[prompt.tileIndex].copy(ownerId = activeId, level = prompt.nextLevel)
                                spawnBurstLocked(tile.x, tile.y, active.avatar.color, 16, 190f)
                                newsBanner = NewsBanner(
                                    headline = "🏗️ ${active.name} 购入/升级了【${tile.name}】！",
                                    detail = "花费 ¥${prompt.cost}，如今过路费 ¥${prompt.nextRent}！",
                                    accent = active.avatar.color,
                                    icon = tile.icon
                                )
                                playCash = true
                            } else {
                                newsBanner = NewsBanner(
                                    headline = "${active.name} 暂未出手【${tile.name}】",
                                    detail = "保留现金观望行情~",
                                    accent = Color(0xFF94A3B8),
                                    icon = "👋"
                                )
                            }
                            pendingPrompt = null
                            subPhase = TurnSubPhase.EVENT_BANNER
                            bannerHoldTimer = if (shouldBuy) 1.4f else 0.9f
                            forceSync = true
                        }
                    } else {
                        turnTimerSec = max(0f, turnTimerSec - dt)
                        if (turnTimerSec <= 0f) {
                            pendingPrompt = null
                            subPhase = TurnSubPhase.EVENT_BANNER
                            bannerHoldTimer = 0.6f
                            forceSync = true
                        }
                    }
                }

                TurnSubPhase.AWAIT_TELEPORT -> {
                    if (active.isBot || !active.connected) {
                        botThinkTimer -= dt
                        if (botThinkTimer <= 0f) {
                            val targetIdx = map.tiles.indices
                                .filter { map.tiles[it].kind == TileKind.LAND && tileStates[it].ownerId == null }
                                .maxByOrNull { map.tiles[it].basePrice } ?: 23
                            val dest = map.tiles[targetIdx]
                            playersById[activeId] = active.copy(tileIndex = targetIdx, visualX = dest.x, visualY = dest.y)
                            resolveLandedTileLocked(activeId, targetIdx)
                            playCard = true
                            forceSync = true
                        }
                    } else {
                        turnTimerSec = max(0f, turnTimerSec - dt)
                        if (turnTimerSec <= 0f) {
                            subPhase = TurnSubPhase.EVENT_BANNER
                            bannerHoldTimer = 0.6f
                            forceSync = true
                        }
                    }
                }

                TurnSubPhase.EVENT_BANNER -> {
                    bannerHoldTimer -= dt
                    if (bannerHoldTimer <= 0f) {
                        val ended = advanceToNextPlayerLocked()
                        if (ended) {
                            playWin = true
                        } else {
                            activePlayerId?.let { nextId ->
                                if (playersById[nextId]?.isBot == false) {
                                    hapticToSend = nextId to "MY_TURN"
                                }
                            }
                        }
                        forceSync = true
                    }
                }
            }
        }

        if (playWin) soundEngine.playWinFanfare()
        else if (playDice) soundEngine.playDiceRoll()
        else if (playRent) soundEngine.playPayRent()
        else if (playCash) soundEngine.playCashGain()
        else if (playCard) soundEngine.playCardCast()
        else if (playHop) soundEngine.playHop()
        hapticToSend?.let { (pid, k) -> sendHaptic(pid, k) }
        return forceSync
    }

    /**
     * 玩家停稳在某格后的完整规则结算，返回音效提示类型。
     */
    private fun resolveLandedTileLocked(playerId: String, tileIdx: Int): String {
        val player = playersById[playerId] ?: return ""
        val map = RichmanMaps.all[mapIndex]
        val tile = map.tiles[tileIdx]
        val st = tileStates[tileIdx]

        when (tile.kind) {
            TileKind.START -> {
                playersById[playerId] = player.copy(cash = player.cash + 3000)
                spawnBurstLocked(tile.x, tile.y, Color(0xFFFDE047), 20, 220f)
                newsBanner = NewsBanner("🚩 精准停在起点！双倍补贴 +¥3,000！", "天选打工人，老板直接发年终奖！", Color(0xFFF59E0B), "🚩")
                subPhase = TurnSubPhase.EVENT_BANNER
                bannerHoldTimer = 1.9f
                return "GAIN"
            }

            TileKind.BONUS -> {
                playersById[playerId] = player.copy(cash = player.cash + 2200)
                spawnBurstLocked(tile.x, tile.y, Color(0xFFF43F5E), 22, 230f)
                newsBanner = NewsBanner("🧧 ${player.name} 喜提【${tile.name}】+¥2,200！", "拆迁款到账，今晚全客厅奶茶我请客！", Color(0xFFE11D48), "🧧")
                subPhase = TurnSubPhase.EVENT_BANNER
                bannerHoldTimer = 2.0f
                return "GAIN"
            }

            TileKind.TAX -> {
                val tax = 1500
                playersById[playerId] = player.copy(cash = player.cash - tax, tollsPaid = player.tollsPaid + tax)
                newsBanner = NewsBanner("💸 ${player.name} 缴纳【${tile.name}】-¥$tax", "房产太多也是甜蜜的烦恼~", Color(0xFFDC2626), "💸")
                checkBankruptcyLocked(playerId)
                subPhase = TurnSubPhase.EVENT_BANNER
                bannerHoldTimer = 1.8f
                return "RENT"
            }

            TileKind.JAIL -> {
                playersById[playerId] = player.copy(skipTurns = 1)
                newsBanner = NewsBanner("🚔 ${player.name} 遇上【${tile.name}】！", "下回合停赛 1 轮，安心在路边喝茶吃瓜~", Color(0xFF64748B), "🚔")
                subPhase = TurnSubPhase.EVENT_BANNER
                bannerHoldTimer = 2.0f
                return "RENT"
            }

            TileKind.CARD_SHOP -> {
                val drawn = randomCard()
                val nextCards = (player.cards + drawn).takeLast(4)
                playersById[playerId] = player.copy(cards = nextCards)
                spawnBurstLocked(tile.x, tile.y, Color(0xFFA855F7), 18, 200f)
                newsBanner = NewsBanner(
                    headline = "🃏 ${player.name} 潜入道具黑市，抽到神秘卡！",
                    detail = "已悄悄塞进手机私密手牌，大家小心提防！",
                    accent = Color(0xFFA855F7),
                    icon = "🃏"
                )
                subPhase = TurnSubPhase.EVENT_BANNER
                bannerHoldTimer = 2.0f
                return "CARD"
            }

            TileKind.AIRPORT -> {
                newsBanner = NewsBanner(
                    headline = "✈️ ${player.name} 登上头等舱！",
                    detail = "请在手机上选择任意地标格，专机立刻空降！",
                    accent = Color(0xFF06B6D4),
                    icon = "✈️"
                )
                subPhase = TurnSubPhase.AWAIT_TELEPORT
                turnTimerSec = 22f
                botThinkTimer = 1.0f
                return "CARD"
            }

            TileKind.CHANCE -> {
                return triggerChanceEventLocked(playerId, tile)
            }

            TileKind.LAND -> {
                val ownerId = st.ownerId
                if (ownerId == null) {
                    // 空地：弹出买地决策
                    val rent0 = tile.rents.firstOrNull() ?: 400
                    pendingPrompt = PendingPrompt(
                        playerId = playerId,
                        tileIndex = tileIdx,
                        tileName = tile.name,
                        isUpgrade = false,
                        cost = tile.basePrice,
                        nextLevel = 0,
                        nextRent = rent0
                    )
                    subPhase = TurnSubPhase.AWAIT_BUY
                    turnTimerSec = 22f
                    botThinkTimer = 0.9f
                    return ""
                } else if (ownerId == playerId) {
                    if (st.level < 3) {
                        val nextLv = st.level + 1
                        val nextRent = tile.rents.getOrElse(nextLv) { tile.rents.last() }
                        pendingPrompt = PendingPrompt(
                            playerId = playerId,
                            tileIndex = tileIdx,
                            tileName = tile.name,
                            isUpgrade = true,
                            cost = tile.upgradeCost,
                            nextLevel = nextLv,
                            nextRent = nextRent
                        )
                        subPhase = TurnSubPhase.AWAIT_BUY
                        turnTimerSec = 22f
                        botThinkTimer = 0.9f
                        return ""
                    } else {
                        newsBanner = NewsBanner("👑 回到自家满级五星地标【${tile.name}】！", "巡视自家产业，顺便收一笔好评 +¥500！", player.avatar.color, "👑")
                        playersById[playerId] = player.copy(cash = player.cash + 500)
                        subPhase = TurnSubPhase.EVENT_BANNER
                        bannerHoldTimer = 1.6f
                        return "GAIN"
                    }
                } else {
                    // 踩中对手地产 -> 交租（或触发免单金盾）！
                    val owner = playersById[ownerId]
                    if (owner == null || owner.bankrupt) {
                        subPhase = TurnSubPhase.EVENT_BANNER
                        bannerHoldTimer = 0.6f
                        return ""
                    }
                    val snap = buildCurrentSnapshotLocked()
                    val rent = snap.currentRentAt(tileIdx)
                    if (player.freePassActive) {
                        playersById[playerId] = player.copy(freePassActive = false)
                        spawnBurstLocked(tile.x, tile.y, Color(0xFF34D399), 20, 210f)
                        newsBanner = NewsBanner(
                            headline = "🛡️ ${player.name} 亮出【免费金盾】白嫖【${tile.name}】！",
                            detail = "成功省下 ¥$rent 巨额过路费，房东 ${owner.name} 哭晕在厕所！",
                            accent = Color(0xFF34D399),
                            icon = "🛡️"
                        )
                        subPhase = TurnSubPhase.EVENT_BANNER
                        bannerHoldTimer = 2.4f
                        return "GAIN"
                    }
                    val actualPay = rent
                    playersById[playerId] = player.copy(cash = player.cash - actualPay, tollsPaid = player.tollsPaid + actualPay)
                    playersById[ownerId] = owner.copy(cash = owner.cash + actualPay, tollsCollected = owner.tollsCollected + actualPay)
                    spawnCoinsLocked(player.visualX, player.visualY, owner.visualX, owner.visualY, 12)
                    screenShake = if (rent >= 2500) 8f else 4f
                    val monoText = if (snap.hasMonopoly(ownerId, tile.districtId)) "（同色垄断 1.5 倍暴击！）" else ""
                    newsBanner = NewsBanner(
                        headline = "💸 惨啦！${player.name} 误入 ${owner.name} 的【${tile.name}】！",
                        detail = "含泪支付过路费 ¥$actualPay $monoText",
                        accent = Color(0xFFFB7185),
                        icon = "💸"
                    )
                    checkBankruptcyLocked(playerId)
                    subPhase = TurnSubPhase.EVENT_BANNER
                    bannerHoldTimer = 2.5f
                    return "RENT"
                }
            }
        }
    }

    private fun triggerChanceEventLocked(playerId: String, tile: BoardTileDef): String {
        val player = playersById[playerId] ?: return ""
        val aliveOthers = playersById.values.filter { !it.bankrupt && it.id != playerId }
        val roll = Random.nextInt(10)
        val resultType = when (roll) {
            0 -> {
                playersById[playerId] = player.copy(cash = player.cash + 2000)
                newsBanner = NewsBanner("📰 钱塘晚报：${player.name} 买的基金暴涨！", "喜提分红 +¥2,000，今晚加鸡腿！", Color(0xFF10B981), "📈")
                "GAIN"
            }
            1 -> {
                val per = 500
                var sum = 0
                newsBanner = NewsBanner("🎂 今天是 ${player.name} 的幸运日！", "全场每人乖乖送上 ¥500 大红包！", Color(0xFFF59E0B), "🧧")
                aliveOthers.forEach { o ->
                    playersById[o.id] = o.copy(cash = o.cash - per)
                    spawnCoinsLocked(o.visualX, o.visualY, player.visualX, player.visualY, 6)
                    checkBankruptcyLocked(o.id)
                    sum += per
                }
                playersById[playerId] = player.copy(cash = player.cash + sum)
                "GAIN"
            }
            2 -> {
                val per = 400
                var sum = 0
                aliveOthers.forEach { o ->
                    playersById[o.id] = o.copy(cash = o.cash + per)
                    spawnCoinsLocked(player.visualX, player.visualY, o.visualX, o.visualY, 5)
                    sum += per
                }
                playersById[playerId] = player.copy(cash = player.cash - sum)
                newsBanner = NewsBanner("🧋 ${player.name} 大气请全客厅喝奶茶！", "给每位对手发 ¥400 下午茶红包，共支出 -¥$sum！", Color(0xFFEC4899), "🧋")
                checkBankruptcyLocked(playerId)
                "RENT"
            }
            3 -> {
                val myIdx = tileStates.indices.firstOrNull { tileStates[it].ownerId == playerId && tileStates[it].level < 3 }
                if (myIdx != null) {
                    val t = RichmanMaps.all[mapIndex].tiles[myIdx]
                    tileStates[myIdx] = tileStates[myIdx].copy(level = tileStates[myIdx].level + 1)
                    spawnBurstLocked(t.x, t.y, Color(0xFFFDE047), 22, 220f)
                    newsBanner = NewsBanner("🏗️ 天降市政改造红利！", "${player.name} 的【${t.name}】免费连升 1 级！", Color(0xFF38BDF8), "🏗️")
                } else {
                    playersById[playerId] = player.copy(cash = player.cash + 1500)
                    newsBanner = NewsBanner("🎁 市政府发放创业补贴！", "${player.name} 获得 +¥1,500 现金！", Color(0xFF38BDF8), "🎁")
                }
                "GAIN"
            }
            4 -> {
                val loss = 1200
                playersById[playerId] = player.copy(cash = player.cash - loss)
                newsBanner = NewsBanner("🛍️ ${player.name} 深夜逛直播间剁手失控！", "冲动下单花费 -¥$loss！", Color(0xFFFB7185), "🛍️")
                checkBankruptcyLocked(playerId)
                "RENT"
            }
            5 -> {
                val c1 = randomCard()
                val c2 = randomCard()
                playersById[playerId] = player.copy(cards = (player.cards + c1 + c2).takeLast(4))
                newsBanner = NewsBanner("🃏 神秘黑衣人送给 ${player.name} 两张道具卡！", "手牌瞬间充盈，准备暗算全场吧！", Color(0xFFA855F7), "🃏")
                "CARD"
            }
            6 -> {
                playersById[playerId] = player.copy(cash = player.cash + 2600)
                newsBanner = NewsBanner("🎰 ${player.name} 随手买张刮刮乐中大奖！", "奖金 +¥2,600 秒速到账！", Color(0xFFFACC15), "🎰")
                "GAIN"
            }
            7 -> {
                val propCnt = tileStates.count { it.ownerId == playerId }
                val fee = max(600, propCnt * 350)
                playersById[playerId] = player.copy(cash = player.cash - fee)
                newsBanner = NewsBanner("🔧 物业大修基金征收！", "${player.name} 为名下 $propCnt 处房产缴纳维护费 -¥$fee！", Color(0xFFF97316), "🔧")
                checkBankruptcyLocked(playerId)
                "RENT"
            }
            8 -> {
                playersById[playerId] = player.copy(freePassActive = true)
                newsBanner = NewsBanner("🛡️ ${player.name} 捡到一张【免费金盾】！", "下次踩中豪宅免费通行！", Color(0xFF34D399), "🛡️")
                "CARD"
            }
            else -> {
                playersById[playerId] = player.copy(cash = player.cash + 1800)
                newsBanner = NewsBanner("🌟 网红打卡带火商圈！", "${player.name} 客流暴增，额外进账 +¥1,800！", Color(0xFF0EA5E9), "🌟")
                "GAIN"
            }
        }
        spawnBurstLocked(tile.x, tile.y, Color(0xFFFDE047), 16, 190f)
        subPhase = TurnSubPhase.EVENT_BANNER
        bannerHoldTimer = 2.3f
        return resultType
    }

    private fun checkBankruptcyLocked(playerId: String) {
        val p = playersById[playerId] ?: return
        if (p.cash >= 0) return
        // 资金为负时先自动低价变卖名下地产抵债，实在无产可卖才宣布破产
        var cash = p.cash
        val map = RichmanMaps.all[mapIndex]
        while (cash < 0) {
            val sellIdx = tileStates.indices.firstOrNull { tileStates[it].ownerId == playerId } ?: break
            val valSell = (map.tiles[sellIdx].basePrice * 0.7f).toInt() + tileStates[sellIdx].level * (map.tiles[sellIdx].upgradeCost / 2)
            tileStates[sellIdx] = tileStates[sellIdx].copy(ownerId = null, level = 0)
            cash += valSell
        }
        if (cash < 0) {
            playersById[playerId] = p.copy(cash = 0, bankrupt = true)
            newsBanner = NewsBanner(
                headline = "💀 破产大新闻！${p.name} 宣告破产清算！！",
                detail = "地产全部充公，痛失首富争夺权！",
                accent = Color(0xFFEF4444),
                icon = "💀"
            )
            screenShake = 10f
        } else {
            playersById[playerId] = p.copy(cash = cash)
        }
    }

    private fun advanceToNextPlayerLocked(): Boolean {
        val ids = playersById.keys.toList()
        val aliveCount = playersById.values.count { !it.bankrupt }
        if (ids.isEmpty() || (ids.size > 1 && aliveCount <= 1)) {
            phase = RichmanPhase.PODIUM
            spawnBurstLocked(RichmanMaps.WORLD_W * 0.5f, RichmanMaps.WORLD_H * 0.45f, Color(0xFFFDE047), 45, 340f)
            return true
        }

        for (step in 1..ids.size) {
            val nextIdx = (turnOrderIndex + step) % ids.size
            if (nextIdx <= turnOrderIndex) {
                currentRound++
                if (currentRound > maxRounds) {
                    currentRound = maxRounds
                    phase = RichmanPhase.PODIUM
                    spawnBurstLocked(RichmanMaps.WORLD_W * 0.5f, RichmanMaps.WORLD_H * 0.45f, Color(0xFFFDE047), 45, 340f)
                    return true
                }
            }
            val candId = ids[nextIdx]
            if (playersById[candId]?.bankrupt == false) {
                turnOrderIndex = nextIdx
                activePlayerId = candId
                subPhase = TurnSubPhase.WAIT_ROLL
                turnTimerSec = 30f
                usedCardThisTurn = false
                botThinkTimer = 1.0f
                newsBanner = null
                return false
            }
        }
        phase = RichmanPhase.PODIUM
        return true
    }

    private fun randomCard(): RichmanCardType {
        val pool = RichmanCardType.entries
        return pool[Random.nextInt(pool.size)]
    }

    private fun spawnCoinsLocked(fx: Float, fy: Float, tx: Float, ty: Float, count: Int) {
        repeat(count) { i ->
            flyingCoins.add(FlyingCoin(fx, fy, tx, ty, progress = 0f, delay = i * 0.055f))
        }
    }

    private fun spawnBurstLocked(x: Float, y: Float, color: Color, count: Int, speed: Float) {
        if (particles.size > 140) return
        repeat(count) {
            val a = Random.nextFloat() * (2f * PI.toFloat())
            val s = speed * (0.35f + Random.nextFloat() * 0.75f)
            val life = 0.4f + Random.nextFloat() * 0.55f
            particles.add(RichmanParticle(x, y, cos(a) * s, sin(a) * s, 4f + Random.nextFloat() * 4.5f, color, life, life))
        }
    }

    private fun updateEffectsLocked(dt: Float) {
        val ci = flyingCoins.listIterator()
        while (ci.hasNext()) {
            val fc = ci.next()
            if (fc.delay > 0f) {
                ci.set(fc.copy(delay = (fc.delay - dt).coerceAtLeast(0f)))
            } else {
                val np = fc.progress + dt * 1.45f
                if (np >= 1f) ci.remove() else ci.set(fc.copy(progress = np))
            }
        }
        val pi = particles.listIterator()
        while (pi.hasNext()) {
            val pt = pi.next()
            val nl = pt.life - dt
            if (nl <= 0f) pi.remove()
            else pi.set(pt.copy(x = pt.x + pt.vx * dt, y = pt.y + pt.vy * dt, vx = pt.vx * (1f - 2.2f * dt), vy = pt.vy * (1f - 2.2f * dt), life = nl))
        }
    }

    private fun sendHaptic(playerId: String, kind: String) {
        val cid = playerToClientId[playerId] ?: return
        lanServer.sendTo(cid, JSONObject().apply { put("type", "haptic"); put("kind", kind) }.toString())
    }

    private fun syncAllClients(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - lastClientSyncMs < 240L) return
        lastClientSyncMs = now

        val snap = _snapshot.value
        val ranked = snap.players.sortedByDescending { if (it.bankrupt) -1 else snap.netWorthOf(it) }
        val rankMap = ranked.mapIndexed { idx, p -> p.id to (idx + 1) }.toMap()
        val activeName = snap.players.firstOrNull { it.id == snap.activePlayerId }?.name.orEmpty()

        val sentPlayerIds = mutableSetOf<String>()
        for (p in snap.players) {
            if (p.isBot) continue
            val cid = playerToClientId[p.id] ?: continue
            sentPlayerIds.add(p.id)
            val isMyTurn = p.id == snap.activePlayerId
            val cardsArr = JSONArray().apply {
                p.cards.forEach { c ->
                    put(
                        JSONObject().apply {
                            put("emoji", c.emoji)
                            put("label", c.label)
                            put("desc", c.desc)
                            put("needsTarget", c.needsTargetPlayer)
                            put("needsDice", c.needsDicePick)
                            put("needsTile", c.needsTileAhead)
                        }
                    )
                }
            }
            val rivalsArr = JSONArray().apply {
                snap.players.filter { !it.bankrupt && it.id != p.id }.forEach { rv ->
                    put(JSONObject().apply { put("id", rv.id); put("name", rv.name); put("cash", rv.cash) })
                }
            }
            val aheadArr = JSONArray().apply {
                for (step in 1..8) {
                    val idx = (p.tileIndex + step) % snap.map.tiles.size
                    val tl = snap.map.tiles[idx]
                    put(JSONObject().apply { put("index", idx); put("name", tl.name) })
                }
            }
            val teleportArr = JSONArray().apply {
                if (isMyTurn && snap.subPhase == TurnSubPhase.AWAIT_TELEPORT) {
                    snap.map.tiles.filter { it.kind == TileKind.LAND || it.kind == TileKind.BONUS || it.kind == TileKind.CARD_SHOP }.take(14).forEach { tl ->
                        put(JSONObject().apply { put("index", tl.index); put("icon", tl.icon); put("name", tl.name) })
                    }
                }
            }
            val myPropsArr = JSONArray().apply {
                snap.tileStates.forEachIndexed { idx, st ->
                    if (st.ownerId == p.id) {
                        val t = snap.map.tiles[idx]
                        val star = if (st.level > 0) " ★${st.level}" else ""
                        put("${t.icon}${t.name}$star")
                    }
                }
            }

            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("subPhase", snap.subPhase.name)
                put("mapIndex", snap.mapIndex)
                put("round", snap.currentRound)
                put("maxRounds", snap.maxRounds)
                put("isMyTurn", isMyTurn)
                put("activeName", activeName)
                put("turnSec", snap.turnSecondsLeft.toInt().coerceAtLeast(0))
                put("usedCard", snap.usedCardThisTurn)
                put("cash", p.cash)
                put("netWorth", snap.netWorthOf(p))
                put("rank", rankMap[p.id] ?: 1)
                put("bankrupt", p.bankrupt)
                put("freePass", p.freePassActive)
                put("cards", cardsArr)
                put("rivals", rivalsArr)
                put("aheadTiles", aheadArr)
                put("teleportTargets", teleportArr)
                put("myProps", myPropsArr)
                val pr = snap.pendingPrompt
                if (isMyTurn && pr != null) {
                    put(
                        "prompt",
                        JSONObject().apply {
                            put("tileName", pr.tileName)
                            put("isUpgrade", pr.isUpgrade)
                            put("cost", pr.cost)
                            put("nextLevel", pr.nextLevel)
                            put("nextRent", pr.nextRent)
                        }
                    )
                }
            }.toString()
            lanServer.sendTo(cid, msg)
        }

        // 中途扫码围观或结算页新入座的手机也实时收到当前状态，下局自动入座
        for ((pid, cid) in playerToClientId.entries) {
            if (pid in sentPlayerIds) continue
            val msg = JSONObject().apply {
                put("type", "state")
                put("phase", snap.phase.name)
                put("subPhase", snap.subPhase.name)
                put("mapIndex", snap.mapIndex)
                put("round", snap.currentRound)
                put("maxRounds", snap.maxRounds)
                put("isMyTurn", false)
                put("activeName", activeName)
                put("turnSec", snap.turnSecondsLeft.toInt().coerceAtLeast(0))
                put("usedCard", true)
                put("cash", 0)
                put("netWorth", 0)
                put("rank", snap.players.size + 1)
                put("bankrupt", false)
                put("spectator", snap.phase == RichmanPhase.PLAYING)
                put("freePass", false)
                put("cards", JSONArray())
                put("rivals", JSONArray())
                put("aheadTiles", JSONArray())
                put("teleportTargets", JSONArray())
                put("myProps", JSONArray())
            }.toString()
            lanServer.sendTo(cid, msg)
        }
    }

    private fun buildCurrentSnapshotLocked(): RichmanSnapshot {
        val progress = if (subPhase == TurnSubPhase.ROLLING_DICE) (1f - (diceAnimTimer / 0.92f)).coerceIn(0f, 1f) else 0f
        return RichmanSnapshot(
            phase = phase,
            mapIndex = mapIndex,
            map = RichmanMaps.all[mapIndex],
            maxRounds = maxRounds,
            currentRound = currentRound,
            fillBotIfSolo = fillBotIfSolo,
            subPhase = subPhase,
            activePlayerId = activePlayerId,
            turnSecondsLeft = turnTimerSec,
            diceValue = diceValue,
            diceRollingProgress = progress,
            usedCardThisTurn = usedCardThisTurn,
            players = playersById.values.toList(),
            tileStates = tileStates.toList(),
            pendingPrompt = pendingPrompt,
            newsBanner = newsBanner,
            flyingCoins = flyingCoins.toList(),
            particles = particles.toList(),
            elapsedSec = elapsedSec,
            screenShake = screenShake
        )
    }

    private fun publishSnapshot() {
        _snapshot.value = synchronized(lock) { buildCurrentSnapshotLocked() }
    }
}
