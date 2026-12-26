package com.xcgcode.pptv.game

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class PhoneClubRemoteState(
    val connected: Boolean = false,
    val phase: GolfPhase = GolfPhase.LOBBY,
    val holeNumber: Int = 1,
    val totalHoles: Int = 9,
    val holeName: String = "",
    val par: Int = 2,
    val strokes: Int = 0,
    val totalStrokes: Int = 0,
    val rank: Int = 1,
    val playerCount: Int = 1,
    val sunk: Boolean = false,
    val ballMoving: Boolean = false,
    val statusText: String = "等待连接电视..."
)

/**
 * 手机体感球杆端的 OkHttp WebSocket 客户端，与客厅电视建立 5~15ms 局域网实时长连接。
 */
class GolfPhoneClient(
    private val onStateUpdate: (PhoneClubRemoteState) -> Unit,
    private val onHapticEvent: (String) -> Unit
) {
    private val wsClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var latestState = PhoneClubRemoteState()

    fun connect(
        host: String,
        port: Int,
        playerId: String,
        playerName: String,
        avatarId: Int
    ) {
        disconnect()
        latestState = PhoneClubRemoteState(
            connected = false,
            statusText = "正在连接 $host:$port ..."
        )
        onStateUpdate(latestState)

        val request = Request.Builder()
            .url("ws://$host:$port/ws")
            .build()

        webSocket = wsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                latestState = latestState.copy(
                    connected = true,
                    statusText = "已连上客厅电视！抬头看电视挥杆"
                )
                onStateUpdate(latestState)
                sendJson(
                    JSONObject().apply {
                        put("type", "join")
                        put("id", playerId)
                        put("name", playerName)
                        put("avatar", avatarId)
                    }
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val obj = JSONObject(text)
                    when (obj.optString("type")) {
                        "state" -> {
                            val phaseStr = obj.optString("phase", "LOBBY")
                            val phase = runCatching { GolfPhase.valueOf(phaseStr) }.getOrDefault(GolfPhase.LOBBY)
                            latestState = latestState.copy(
                                connected = true,
                                phase = phase,
                                holeNumber = obj.optInt("hole", 1),
                                totalHoles = obj.optInt("totalHoles", 9),
                                holeName = obj.optString("holeName", ""),
                                par = obj.optInt("par", 2),
                                strokes = obj.optInt("strokes", 0),
                                totalStrokes = obj.optInt("totalStrokes", 0),
                                rank = obj.optInt("rank", 1),
                                playerCount = obj.optInt("playerCount", 1),
                                sunk = obj.optBoolean("sunk", false),
                                ballMoving = obj.optBoolean("ballMoving", false),
                                statusText = when {
                                    phase == GolfPhase.LOBBY -> "已进房！等待全员开始发球"
                                    phase == GolfPhase.PODIUM -> "🏆 比赛结束！看看电视颁奖台"
                                    phase == GolfPhase.HOLE_SUMMARY -> "本洞结算中，马上切下一洞..."
                                    obj.optBoolean("sunk", false) -> "🎉 已进洞！看电视等家人收尾"
                                    obj.optBoolean("ballMoving", false) -> "球滚动中，抬头看电视..."
                                    else -> "抬头瞄准，按住屏幕挥手机击球！"
                                }
                            )
                            onStateUpdate(latestState)
                        }
                        "haptic" -> {
                            onHapticEvent(obj.optString("kind", "HIT"))
                        }
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                latestState = latestState.copy(
                    connected = false,
                    statusText = "与电视断开连接，请检查同一 Wi-Fi 后重连"
                )
                onStateUpdate(latestState)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                latestState = latestState.copy(
                    connected = false,
                    statusText = "已退出房间"
                )
                onStateUpdate(latestState)
            }
        })
    }

    fun sendAim(angleRad: Float, charging: Boolean, power: Float) {
        sendJson(
            JSONObject().apply {
                put("type", "aim")
                put("angle", angleRad.toDouble())
                put("charging", charging)
                put("power", power.toDouble())
            }
        )
    }

    fun sendSwing(angleRad: Float, power: Float, spin: Float) {
        sendJson(
            JSONObject().apply {
                put("type", "swing")
                put("angle", angleRad.toDouble())
                put("power", power.toDouble())
                put("spin", spin.toDouble())
            }
        )
    }

    fun sendCommand(type: String) {
        sendJson(JSONObject().apply { put("type", type) })
    }

    fun sendEmote(emoji: String) {
        sendJson(
            JSONObject().apply {
                put("type", "emote")
                put("emoji", emoji)
            }
        )
    }

    fun updateProfile(playerId: String, name: String, avatarId: Int) {
        sendJson(
            JSONObject().apply {
                put("type", "join")
                put("id", playerId)
                put("name", name)
                put("avatar", avatarId)
            }
        )
    }

    private fun sendJson(obj: JSONObject) {
        runCatching { webSocket?.send(obj.toString()) }
    }

    fun disconnect() {
        runCatching { webSocket?.close(1000, "bye") }
        webSocket = null
    }
}
