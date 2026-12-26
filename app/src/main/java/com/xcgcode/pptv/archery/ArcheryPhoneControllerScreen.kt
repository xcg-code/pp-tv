package com.xcgcode.pptv.archery

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Surface
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xcgcode.pptv.richman.RichmanAvatarPortrait
import com.xcgcode.pptv.richman.RichmanAvatars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.atan2

private data class DiscoveredTvHost(
    val ip: String,
    val port: Int,
    val device: String,
    val lastSeenMs: Long
)

private data class PhoneArcheryUiState(
    val phase: String = "LOBBY",
    val roundTitle: String = "准备大厅",
    val isMyTurn: Boolean = false,
    val activeName: String = "",
    val score: Float = 0f,
    val rank: Int = 1,
    val arrowIdx: Int = 1,
    val arrowsTotal: Int = 2,
    val turnSec: Int = 0,
    val drawing: Boolean = false,
    val charge: Float = 0f,
    val tremor: Float = 0f,
    val lastLabel: String = "",
    val windX: Float = 0f
)

/**
 * 手机原生 100Hz 陀螺仪单键体感弓箭手柄（路线 1 核心体验）：
 * - 零配置 UDP 自动发现客厅电视（0.5 秒一键连入，记住上次 IP，免输免相机权限）；
 * - 采用 Android 原生 TYPE_GAME_ROTATION_VECTOR + 屏幕旋转重映射 + 三维前向向量投影算法（彻底无万向节锁与轴翻转）；
 * - 整个右侧 70% 屏幕就是 1 个发光蓄力大按钮：晃动手机调准星，按住蓄力并随张力渐强震动，松手即射！
 */
@Composable
fun ArcheryPhoneControllerScreen(
    onExitToHub: () -> Unit
) {
    val context = LocalContext.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    val prefs = remember(context) { context.getSharedPreferences("pptv_archery_phone", Context.MODE_PRIVATE) }

    val playerId = remember {
        prefs.getString("pid", null) ?: ("app_" + UUID.randomUUID().toString().take(6)).also {
            prefs.edit().putString("pid", it).apply()
        }
    }
    var nickname by remember { mutableStateOf(prefs.getString("nick", "") ?: "") }
    var selectedAvatar by remember { mutableIntStateOf(prefs.getInt("av", 0).coerceIn(0, RichmanAvatars.all.lastIndex)) }
    var sensitivityLevel by remember { mutableIntStateOf(prefs.getInt("sens", 1).coerceIn(0, 2)) }
    var manualHostText by remember { mutableStateOf(prefs.getString("last_host", "") ?: "") }

    val discoveredHosts = remember { mutableStateListOf<DiscoveredTvHost>() }
    var connectedAddress by remember { mutableStateOf<String?>(null) }
    var wsStatus by remember { mutableStateOf("未连接") }
    var activeWs by remember { mutableStateOf<WebSocket?>(null) }
    var remoteState by remember { mutableStateOf(PhoneArcheryUiState()) }
    var localDrawing by remember { mutableStateOf(false) }
    var sensorStatusText by remember { mutableStateOf("正在初始化原生陀螺仪...") }
    var hasNativeGyro by remember { mutableStateOf(false) }

    // 供传感器实时回调使用的无锁瞄准状态与校准触发器
    val liveAimX = remember { floatArrayOf(0f) }
    val liveAimY = remember { floatArrayOf(0f) }
    val needRecenter = remember { booleanArrayOf(true) }
    val currentSens by rememberUpdatedState(sensitivityLevel)
    val currentRemoteState by rememberUpdatedState(remoteState)
    val currentWs by rememberUpdatedState(activeWs)

    val okClient = remember {
        OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .build()
    }

    fun vibratePattern(ms: Long, amp: Int = 180) {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createOneShot(ms, amp.coerceIn(1, 255)))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(ms)
            }
        }
    }

    fun sendJson(obj: JSONObject) {
        currentWs?.send(obj.toString())
    }

    fun disconnectWs() {
        runCatching { activeWs?.close(1000, "exit") }
        activeWs = null
        connectedAddress = null
        localDrawing = false
        wsStatus = "未连接"
    }

    fun connectToHost(ip: String, port: Int) {
        val cleanIp = ip.trim()
        if (cleanIp.isBlank()) return
        val finalName = nickname.trim().take(8).ifBlank { RichmanAvatars.byId(selectedAvatar).label }
        prefs.edit()
            .putString("nick", finalName)
            .putInt("av", selectedAvatar)
            .putString("last_host", "$cleanIp:$port")
            .apply()
        manualHostText = "$cleanIp:$port"

        runCatching { activeWs?.close(1000, "reconnect") }
        wsStatus = "正在连接 $cleanIp:$port ..."
        connectedAddress = "$cleanIp:$port"
        needRecenter[0] = true

        val req = Request.Builder().url("ws://$cleanIp:$port/ws").build()
        activeWs = okClient.newWebSocket(
            req,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    mainHandler.post { wsStatus = "已直连 $cleanIp" }
                    val join = JSONObject().apply {
                        put("type", "join")
                        put("id", playerId)
                        put("name", finalName)
                        put("avatar", selectedAvatar)
                        put("nativeGyro", hasNativeGyro)
                    }
                    webSocket.send(join.toString())
                    vibratePattern(35L, 160)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    runCatching {
                        val m = JSONObject(text)
                        when (m.optString("type")) {
                            "state" -> {
                                val next = PhoneArcheryUiState(
                                    phase = m.optString("phase", "LOBBY"),
                                    roundTitle = m.optString("roundTitle", "准备大厅"),
                                    isMyTurn = m.optBoolean("isMyTurn", false),
                                    activeName = m.optString("activeName", ""),
                                    score = m.optDouble("score", 0.0).toFloat(),
                                    rank = m.optInt("rank", 1),
                                    arrowIdx = m.optInt("arrowIdx", 1),
                                    arrowsTotal = m.optInt("arrowsTotal", 2),
                                    turnSec = m.optInt("turnSec", 0),
                                    drawing = m.optBoolean("drawing", false),
                                    charge = m.optDouble("charge", 0.0).toFloat(),
                                    tremor = m.optDouble("tremor", 0.0).toFloat(),
                                    lastLabel = m.optString("lastLabel", ""),
                                    windX = m.optDouble("windX", 0.0).toFloat()
                                )
                                mainHandler.post {
                                    // 刚切到自己回合时自动轻校准一次当前握持姿势
                                    if (next.isMyTurn && next.phase == "AIMING" &&
                                        (!remoteState.isMyTurn || remoteState.phase != "AIMING")
                                    ) {
                                        needRecenter[0] = true
                                    }
                                    if (next.phase != "AIMING") {
                                        localDrawing = false
                                    }
                                    remoteState = next
                                }
                            }

                            "haptic" -> {
                                when (m.optString("kind")) {
                                    "MY_TURN" -> vibratePattern(70L, 210)
                                    "BULLSEYE" -> vibratePattern(130L, 255)
                                    "BOMB" -> vibratePattern(200L, 255)
                                    else -> vibratePattern(40L, 160)
                                }
                            }
                        }
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    mainHandler.post {
                        if (activeWs === webSocket) {
                            wsStatus = "连接中断：${t.javaClass.simpleName}"
                            activeWs = null
                            localDrawing = false
                        }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    mainHandler.post {
                        if (activeWs === webSocket) {
                            wsStatus = "连接已断开"
                            activeWs = null
                            localDrawing = false
                        }
                    }
                }
            }
        )
    }

    BackHandler(enabled = true) {
        if (connectedAddress != null) disconnectWs() else onExitToHub()
    }

    // 1. 局域网 UDP 自动发现客厅电视（未连接时常驻监听 19530 端口）
    LaunchedEffect(connectedAddress) {
        if (connectedAddress != null) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            val wifiMgr = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mLock = runCatching { wifiMgr?.createMulticastLock("pptv_archery_scan")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    soTimeout = 1000
                    bind(InetSocketAddress(ArcheryLanServer.BEACON_PORT))
                }
                val buf = ByteArray(1024)
                while (isActive) {
                    val pkt = DatagramPacket(buf, buf.size)
                    val ok = runCatching { sock.receive(pkt); true }.getOrDefault(false)
                    if (!ok) continue
                    val msg = String(pkt.data, 0, pkt.length, Charsets.UTF_8)
                    val obj = runCatching { JSONObject(msg) }.getOrNull() ?: continue
                    if (obj.optString("app") != ArcheryLanServer.BEACON_MAGIC) continue
                    val ip = obj.optString("ip").ifBlank { pkt.address?.hostAddress.orEmpty() }
                    val port = obj.optInt("port", ArcheryLanServer.DEFAULT_PORT)
                    val dev = obj.optString("device", "客厅电视")
                    if (ip.isBlank()) continue
                    val now = System.currentTimeMillis()
                    withContext(Dispatchers.Main) {
                        val idx = discoveredHosts.indexOfFirst { it.ip == ip && it.port == port }
                        val item = DiscoveredTvHost(ip, port, dev, now)
                        if (idx >= 0) discoveredHosts[idx] = item else discoveredHosts.add(item)
                    }
                }
            } catch (_: Exception) {
            } finally {
                runCatching { sock?.close() }
                runCatching { if (mLock?.isHeld == true) mLock.release() }
            }
        }
    }

    // 2. 原生 100Hz 陀螺仪监听（三维前向向量投影，彻底无万向节锁！）
    DisposableEffect(Unit) {
        val sensorMgr = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val rotSensor = sensorMgr?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorMgr?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val gyroSensor = sensorMgr?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val chosenSensor = rotSensor ?: gyroSensor
        hasNativeGyro = chosenSensor != null
        sensorStatusText = when (chosenSensor?.type) {
            Sensor.TYPE_GAME_ROTATION_VECTOR -> "🎯 100Hz 原生游戏陀螺仪已就绪"
            Sensor.TYPE_ROTATION_VECTOR -> "🎯 原生姿态融合传感器已就绪"
            Sensor.TYPE_GYROSCOPE -> "🎯 原生三轴陀螺仪已就绪"
            else -> "💡 本机无陀螺仪，已启用单键微滑瞄准"
        }

        val rawR = FloatArray(9)
        val remappedR = FloatArray(9)
        val refForward = FloatArray(3)
        val refRight = FloatArray(3)
        val refUp = FloatArray(3)
        var refValid = false
        var lastGyroNs = 0L
        var gyroAccX = 0f
        var gyroAccY = 0f
        var lastSendMs = 0L

        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val rangeDeg = when (currentSens) {
                    0 -> 26f // 稳手
                    2 -> 14f // 敏锐
                    else -> 20f // 标准
                }

                if (event.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR ||
                    event.sensor.type == Sensor.TYPE_ROTATION_VECTOR
                ) {
                    SensorManager.getRotationMatrixFromVector(rawR, event.values)
                    val rot = runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            context.display?.rotation
                        } else {
                            @Suppress("DEPRECATION")
                            (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.defaultDisplay?.rotation
                        }
                    }.getOrNull() ?: Surface.ROTATION_90

                    val (axX, axY) = when (rot) {
                        Surface.ROTATION_0 -> SensorManager.AXIS_X to SensorManager.AXIS_Y
                        Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                        Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
                        Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
                        else -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
                    }
                    SensorManager.remapCoordinateSystem(rawR, axX, axY, remappedR)

                    // 屏幕坐标系下的世界基向量：Col0=右, Col1=上, -Col2=手机背面指向电视方向
                    val fx = -remappedR[2]
                    val fy = -remappedR[5]
                    val fz = -remappedR[8]

                    if (needRecenter[0] || !refValid) {
                        refRight[0] = remappedR[0]; refRight[1] = remappedR[3]; refRight[2] = remappedR[6]
                        refUp[0] = remappedR[1]; refUp[1] = remappedR[4]; refUp[2] = remappedR[7]
                        refForward[0] = fx; refForward[1] = fy; refForward[2] = fz
                        refValid = true
                        needRecenter[0] = false
                        liveAimX[0] = 0f
                        liveAimY[0] = 0f
                    }

                    val dx = fx * refRight[0] + fy * refRight[1] + fz * refRight[2]
                    val dy = fx * refUp[0] + fy * refUp[1] + fz * refUp[2]
                    val dz = (fx * refForward[0] + fy * refForward[1] + fz * refForward[2]).coerceAtLeast(0.18f)

                    val yawDeg = (atan2(dx.toDouble(), dz.toDouble()) * 180.0 / PI).toFloat()
                    val pitchDeg = (atan2(dy.toDouble(), dz.toDouble()) * 180.0 / PI).toFloat()

                    val targetX = (yawDeg / rangeDeg).coerceIn(-1f, 1f)
                    val targetY = (-pitchDeg / (rangeDeg * 0.85f)).coerceIn(-1f, 1f)
                    liveAimX[0] = liveAimX[0] + (targetX - liveAimX[0]) * 0.32f
                    liveAimY[0] = liveAimY[0] + (targetY - liveAimY[0]) * 0.32f
                } else if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
                    if (needRecenter[0]) {
                        gyroAccX = 0f
                        gyroAccY = 0f
                        needRecenter[0] = false
                    }
                    if (lastGyroNs > 0L) {
                        val dt = ((event.timestamp - lastGyroNs) / 1_000_000_000f).coerceIn(0f, 0.05f)
                        val degPerRad = (180.0 / PI).toFloat()
                        gyroAccX = (gyroAccX - event.values[0] * dt * degPerRad / rangeDeg).coerceIn(-1f, 1f)
                        gyroAccY = (gyroAccY - event.values[1] * dt * degPerRad / rangeDeg).coerceIn(-1f, 1f)
                        liveAimX[0] = gyroAccX
                        liveAimY[0] = gyroAccY
                    }
                    lastGyroNs = event.timestamp
                }

                val st = currentRemoteState
                val now = System.currentTimeMillis()
                if (st.isMyTurn && st.phase == "AIMING" && now - lastSendMs >= 20L) {
                    lastSendMs = now
                    sendJson(
                        JSONObject().apply {
                            put("type", "aim")
                            put("x", (liveAimX[0] * 1000).toInt() / 1000.0)
                            put("y", (liveAimY[0] * 1000).toInt() / 1000.0)
                        }
                    )
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        if (chosenSensor != null) {
            sensorMgr?.registerListener(listener, chosenSensor, SensorManager.SENSOR_DELAY_GAME)
        }
        onDispose {
            sensorMgr?.unregisterListener(listener)
            disconnectWs()
        }
    }

    // 3. 拉弓蓄力时随弓弦张力渐强震动反馈（闭眼也能感受到满弦与手抖！）
    LaunchedEffect(localDrawing, remoteState.tremor) {
        if (!localDrawing) return@LaunchedEffect
        while (isActive && localDrawing) {
            val ch = remoteState.charge
            val tr = remoteState.tremor
            when {
                tr > 0.2f -> {
                    vibratePattern(38L, 240)
                    delay(110L)
                }
                ch >= 0.70f -> {
                    vibratePattern(22L, 165)
                    delay(180L)
                }
                else -> {
                    vibratePattern(14L, 90)
                    delay(260L)
                }
            }
        }
    }

    // ==================== 界面渲染 ====================
    if (connectedAddress == null) {
        // 连接大厅页（横屏自适应：左选角色，右自动发现客厅电视一键直连）
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(Color(0xFF10152B), Color(0xFF211235), Color(0xFF0A141E))))
                .padding(horizontal = 24.dp, vertical = 18.dp)
        ) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(text = "🏹 手机变体感弓箭手柄", color = Color(0xFFFFE5C7), fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                        Text(text = sensorStatusText, color = Color(0xFF7DD3FC), fontSize = 12.sp)
                    }
                    PhonePillBtn(text = "← 返回", selected = false, onClick = onExitToHub)
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp)
                ) {
                    // 左：选 3D 头像 + 输入昵称
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .weight(1.1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xAA131A2D))
                            .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(18.dp))
                            .padding(14.dp)
                    ) {
                        Text(text = "1. 选你的射手形象与昵称", color = Color(0xFFFDE68A), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            RichmanAvatars.all.forEach { av ->
                                val sel = av.id == selectedAvatar
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (sel) Color(0x66F59E0B) else Color(0x441E293B))
                                        .border(if (sel) 2.dp else 1.dp, if (sel) Color(0xFFFDE047) else Color(0x33FFFFFF), RoundedCornerShape(12.dp))
                                        .clickable { selectedAvatar = av.id }
                                        .padding(6.dp)
                                ) {
                                    RichmanAvatarPortrait(avatarId = av.id, size = 46.dp, roundedCard = true)
                                    Text(text = av.label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF0F172A))
                                .border(1.dp, Color(0x5538BDF8), RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            if (nickname.isEmpty()) {
                                Text(
                                    text = "输入昵称（留空默认：${RichmanAvatars.byId(selectedAvatar).label}）",
                                    color = Color(0xFF64748B),
                                    fontSize = 13.sp
                                )
                            }
                            BasicTextField(
                                value = nickname,
                                onValueChange = { nickname = it.take(8) },
                                singleLine = true,
                                textStyle = TextStyle(color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold),
                                cursorBrush = SolidColor(Color(0xFFFDE047)),
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    // 右：自动发现客厅电视一键连接 + 手动 IP 兜底
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .weight(1.0f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Color(0xAA131A2D))
                            .border(1.2.dp, Color(0x6638BDF8), RoundedCornerShape(18.dp))
                            .padding(14.dp)
                    ) {
                        Text(text = "2. 连接客厅电视（同 Wi-Fi 自动发现）", color = Color(0xFF7DD3FC), fontSize = 14.sp, fontWeight = FontWeight.Bold)

                        if (discoveredHosts.isEmpty()) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .weight(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color(0x660F172A))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = "📡 正在自动搜索客厅电视...\n请先在电视打开「家庭娱乐 → 4K 客厅神射手」",
                                    color = Color(0xFF94A3B8),
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    lineHeight = 18.sp
                                )
                            }
                        } else {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                discoveredHosts.forEach { host ->
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(Brush.horizontalGradient(listOf(Color(0xFFD97706), Color(0xFFE11D48))))
                                            .border(2.dp, Color(0xFFFDE047), RoundedCornerShape(14.dp))
                                            .clickable { connectToHost(host.ip, host.port) }
                                            .padding(horizontal = 14.dp, vertical = 12.dp)
                                    ) {
                                        Column {
                                            Text(text = "📺 ${host.device}", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                                            Text(text = "${host.ip}:${host.port}", color = Color(0xFFFFFBEB), fontSize = 11.sp)
                                        }
                                        Text(text = "一键连入 →", color = Color(0xFFFFFBEB), fontSize = 14.sp, fontWeight = FontWeight.ExtraBold)
                                    }
                                }
                            }
                        }

                        // 手动输入 IP / 上次地址快速直连兜底
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(0xFF0F172A))
                                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(10.dp))
                                    .padding(horizontal = 10.dp, vertical = 9.dp)
                            ) {
                                if (manualHostText.isEmpty()) {
                                    Text(text = "手动 IP（如 192.168.188.134）", color = Color(0xFF64748B), fontSize = 12.sp)
                                }
                                BasicTextField(
                                    value = manualHostText,
                                    onValueChange = { manualHostText = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
                                    cursorBrush = SolidColor(Color(0xFF38BDF8)),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            PhonePillBtn(
                                text = "直连",
                                selected = true,
                                onClick = {
                                    val parts = manualHostText.trim().split(":")
                                    val ip = parts.firstOrNull().orEmpty()
                                    val port = parts.getOrNull(1)?.toIntOrNull() ?: ArcheryLanServer.DEFAULT_PORT
                                    connectToHost(ip, port)
                                }
                            )
                        }
                    }
                }
            }
        }
    } else {
        // 已连接：极简单键体感弓箭控制器（左侧精简信息 + 右侧 70% 巨型单键蓄力区）
        val st = remoteState
        val isReadyToShoot = st.isMyTurn && st.phase == "AIMING"
        val isLobbyOrPodium = st.phase == "LOBBY" || st.phase == "PODIUM"

        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.linearGradient(listOf(Color(0xFF0D1124), Color(0xFF1B102E))))
                .padding(14.dp)
        ) {
            // 左侧精简状态栏（30%）
            Column(
                verticalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .weight(0.32f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color(0xCC13192C))
                    .border(1.dp, Color(0x44FFFFFF), RoundedCornerShape(20.dp))
                    .padding(12.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        RichmanAvatarPortrait(avatarId = selectedAvatar, size = 40.dp, roundedCard = true)
                        Column {
                            Text(
                                text = nickname.ifBlank { RichmanAvatars.byId(selectedAvatar).label },
                                color = Color.White,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(text = wsStatus, color = Color(0xFF86EFAC), fontSize = 10.sp)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0x880F172A))
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = "第 ${st.rank} 名", color = Color(0xFF7DD3FC), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(text = "${String.format(Locale.US, "%.1f", st.score)} 分", color = Color(0xFFFDE047), fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                    }

                    Text(text = st.roundTitle, color = Color(0xFFCBD5E1), fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

                    // 个人灵敏度三档调节
                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("稳手", "标准", "敏锐").forEachIndexed { idx, label ->
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (sensitivityLevel == idx) Color(0xFFB45309) else Color(0xFF1E293B))
                                    .border(1.dp, if (sensitivityLevel == idx) Color(0xFFFDE047) else Color(0x33FFFFFF), RoundedCornerShape(9.dp))
                                    .clickable {
                                        sensitivityLevel = idx
                                        prefs.edit().putInt("sens", idx).apply()
                                        vibratePattern(15L, 120)
                                    }
                                    .padding(vertical = 6.dp)
                            ) {
                                Text(text = label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 一键回正准星（任意坐姿舒适标定）
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF0C4A6E))
                            .border(1.5.dp, Color(0xFF38BDF8), RoundedCornerShape(12.dp))
                            .clickable {
                                needRecenter[0] = true
                                sendJson(JSONObject().apply { put("type", "aim"); put("x", 0.0); put("y", 0.0) })
                                vibratePattern(25L, 180)
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Text(text = "🎯 回正准星中心", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                    }

                    if (isLobbyOrPodium) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(Brush.horizontalGradient(listOf(Color(0xFFF59E0B), Color(0xFFE11D48))))
                                .clickable {
                                    vibratePattern(35L, 200)
                                    sendJson(JSONObject().apply { put("type", "start") })
                                }
                                .padding(vertical = 10.dp)
                        ) {
                            Text(text = "🚀 立刻开赛！", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                        }
                    }

                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0x661E293B))
                            .clickable { disconnectWs() }
                            .padding(vertical = 7.dp)
                    ) {
                        Text(text = "断开返回", color = Color(0xFF94A3B8), fontSize = 11.sp)
                    }
                }
            }

            // 右侧 68% 唯一巨型盲操拉弓按钮（按住蓄力、晃动手机瞄准、松手即射！）
            val borderCol = when {
                !isReadyToShoot -> Color(0xFF334155)
                st.tremor > 0.25f -> Color(0xFFFB7185)
                localDrawing || st.drawing -> Color(0xFFFDE047)
                else -> Color(0xFFF59E0B)
            }
            val bgBrush = when {
                !isReadyToShoot -> Brush.radialGradient(listOf(Color(0xFF141B2D), Color(0xFF0B0F1D)))
                st.tremor > 0.25f -> Brush.radialGradient(listOf(Color(0xFF881337), Color(0xFF22102B)))
                localDrawing || st.drawing -> Brush.radialGradient(listOf(Color(0xFF78350F), Color(0xFF1F122D)))
                else -> Brush.radialGradient(listOf(Color(0xFF3A1C54), Color(0xFF13152A)))
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(0.68f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(28.dp))
                    .background(bgBrush)
                    .border(3.dp, borderCol, RoundedCornerShape(28.dp))
                    .pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (!currentRemoteState.isMyTurn || currentRemoteState.phase != "AIMING") {
                                // 等待松手
                                while (true) {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.none { it.pressed }) break
                                }
                                return@awaitEachGesture
                            }
                            localDrawing = true
                            vibratePattern(30L, 175)
                            sendJson(JSONObject().apply { put("type", "draw_start") })

                            var lastPos = down.position
                            var lastFallbackSend = 0L
                            while (true) {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.id == down.id }
                                if (ch == null || !ch.pressed) {
                                    break
                                }
                                // 若极端老机型无陀螺仪，兜底支持按住滑动微调
                                if (!hasNativeGyro) {
                                    val dx = ch.position.x - lastPos.x
                                    val dy = ch.position.y - lastPos.y
                                    lastPos = ch.position
                                    val mult = when (currentSens) { 0 -> 0.0038f; 2 -> 0.0072f; else -> 0.0052f }
                                    liveAimX[0] = (liveAimX[0] + dx * mult).coerceIn(-1f, 1f)
                                    liveAimY[0] = (liveAimY[0] + dy * mult).coerceIn(-1f, 1f)
                                    val now = System.currentTimeMillis()
                                    if (now - lastFallbackSend >= 22L) {
                                        lastFallbackSend = now
                                        sendJson(JSONObject().apply { put("type", "aim"); put("x", liveAimX[0].toDouble()); put("y", liveAimY[0].toDouble()) })
                                    }
                                }
                            }
                            if (localDrawing) {
                                localDrawing = false
                                vibratePattern(65L, 255)
                                sendJson(
                                    JSONObject().apply {
                                        put("type", "shoot")
                                        put("x", (liveAimX[0] * 1000).toInt() / 1000.0)
                                        put("y", (liveAimY[0] * 1000).toInt() / 1000.0)
                                    }
                                )
                            }
                        }
                    }
            ) {
                // 巨型圆形蓄力张力光环
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val r = minOf(size.width, size.height) * 0.38f
                    val c = Offset(size.width * 0.5f, size.height * 0.5f)
                    drawCircle(
                        color = Color(0x33FFFFFF),
                        radius = r,
                        center = c,
                        style = Stroke(width = 12.dp.toPx())
                    )
                    if (isReadyToShoot && st.charge > 0.01f) {
                        val ringCol = when {
                            st.tremor > 0.25f -> Color(0xFFFB7185)
                            st.charge in 0.70f..0.93f -> Color(0xFFFDE047)
                            else -> Color(0xFF38BDF8)
                        }
                        drawArc(
                            color = ringCol,
                            startAngle = -90f,
                            sweepAngle = 360f * st.charge.coerceIn(0f, 1f),
                            useCenter = false,
                            topLeft = Offset(c.x - r, c.y - r),
                            size = Size(r * 2f, r * 2f),
                            style = Stroke(width = 14.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
                    val pct = (st.charge * 100).toInt()
                    val (emoji, headline, sub) = when {
                        st.phase == "LOBBY" -> Triple("🏹", "已连上客厅电视！", "大家就位后，点左侧「立刻开赛」即可开射")
                        st.phase == "PODIUM" -> Triple("🏆", "本局比赛结束！", "抬头看电视领奖台，随时可再开一局")
                        isReadyToShoot && st.tremor > 0.25f -> Triple("🔥", "手在抖了！快松手！", "蓄力 $pct% · 立刻松开放箭！")
                        isReadyToShoot && (localDrawing || st.drawing) -> Triple(
                            "🏹",
                            "拉弓蓄力 $pct%",
                            if (pct >= 70) "✨ 进入黄金满弦区，松手放箭！" else "晃动手机微调电视准星，继续按住..."
                        )
                        isReadyToShoot -> Triple(
                            "🎯",
                            "按住蓄力 · 松手放箭",
                            "晃动手机瞄准电视靶心（第 ${st.arrowIdx}/${st.arrowsTotal} 箭 · 剩 ${st.turnSec}s）"
                        )
                        st.isMyTurn && (st.phase == "FLIGHT" || st.phase == "IMPACT") -> Triple(
                            "✨",
                            st.lastLabel.ifBlank { "箭矢飞驰中！" },
                            "抬头看电视慢镜头特写！"
                        )
                        else -> Triple(
                            "👀",
                            "观看 ${st.activeName.ifBlank { "对手" }} 射箭",
                            "抬头看 4K 电视大屏，马上轮到你上场"
                        )
                    }
                    Text(text = emoji, fontSize = 54.sp)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = headline, color = Color(0xFFFFFBEB), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(text = sub, color = Color(0xFFFDE68A), fontSize = 13.sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun PhonePillBtn(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) Color(0xFFD97706) else Color(0x661E293B))
            .border(1.dp, if (selected) Color(0xFFFDE047) else Color(0x44FFFFFF), RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(text = text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    }
}
