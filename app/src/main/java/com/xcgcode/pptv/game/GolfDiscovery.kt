package com.xcgcode.pptv.game

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * 同 Wi-Fi 零配置 UDP 自动发现：
 * 电视开房后每秒广播自身 IP/端口，同时即时响应手机主动探测包；
 * 三台安卓手机进入「体感球杆模式」后 1 秒内自动发现客厅海信电视，无需手输 IP。
 */
object GolfDiscovery {
    const val UDP_PORT = 19529
    private const val PROBE_MAGIC = "PP_TV_GOLF_DISCOVER"

    fun startTvBroadcaster(
        scope: CoroutineScope,
        ipProvider: () -> String?,
        portProvider: () -> Int,
        playerCountProvider: () -> Int
    ): Job = scope.launch(Dispatchers.IO) {
        var listenSocket: DatagramSocket? = null
        val respondJob = launch(Dispatchers.IO) {
            runCatching {
                listenSocket = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(UDP_PORT))
                }
                val buf = ByteArray(256)
                while (isActive) {
                    val pkt = DatagramPacket(buf, buf.size)
                    listenSocket?.receive(pkt) ?: break
                    val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                    if (text == PROBE_MAGIC) {
                        val ip = ipProvider() ?: continue
                        val payload = buildBeaconBytes(ip, portProvider(), playerCountProvider())
                        val reply = DatagramPacket(payload, payload.size, pkt.address, pkt.port)
                        runCatching { listenSocket?.send(reply) }
                    }
                }
            }
        }

        val sendSocket = runCatching { DatagramSocket().apply { broadcast = true } }.getOrNull()
        try {
            while (isActive) {
                val ip = ipProvider()
                if (!ip.isNullOrBlank() && sendSocket != null) {
                    val payload = buildBeaconBytes(ip, portProvider(), playerCountProvider())
                    val targets = buildList {
                        add("255.255.255.255")
                        val prefix = ip.substringBeforeLast('.', "")
                        if (prefix.isNotBlank()) add("$prefix.255")
                    }.distinct()
                    for (target in targets) {
                        runCatching {
                            val addr = InetAddress.getByName(target)
                            sendSocket.send(DatagramPacket(payload, payload.size, addr, UDP_PORT))
                        }
                    }
                }
                delay(1000L)
            }
        } finally {
            respondJob.cancel()
            runCatching { listenSocket?.close() }
            runCatching { sendSocket?.close() }
        }
    }

    fun startPhoneScanner(
        scope: CoroutineScope,
        localIp: String?,
        onHostDiscovered: (DiscoveredTvHost) -> Unit
    ): Job = scope.launch(Dispatchers.IO) {
        val listenSocket = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(UDP_PORT))
                soTimeout = 1200
            }
        }.getOrElse {
            // 若端口被占用则退化为随机端口主动探测接收单播回复
            runCatching { DatagramSocket().apply { broadcast = true; soTimeout = 1200 } }.getOrNull()
        } ?: return@launch

        val probeJob = launch(Dispatchers.IO) {
            val probeBytes = PROBE_MAGIC.toByteArray(Charsets.UTF_8)
            val targets = buildList {
                add("255.255.255.255")
                val prefix = localIp?.substringBeforeLast('.', "").orEmpty()
                if (prefix.isNotBlank()) add("$prefix.255")
            }.distinct()
            while (isActive) {
                for (target in targets) {
                    runCatching {
                        val addr = InetAddress.getByName(target)
                        listenSocket.send(DatagramPacket(probeBytes, probeBytes.size, addr, UDP_PORT))
                    }
                }
                delay(1200L)
            }
        }

        val buf = ByteArray(512)
        try {
            while (isActive) {
                val pkt = DatagramPacket(buf, buf.size)
                val received = runCatching {
                    listenSocket.receive(pkt)
                    true
                }.getOrDefault(false)
                if (!received) continue
                val text = String(pkt.data, 0, pkt.length, Charsets.UTF_8).trim()
                if (!text.startsWith("{")) continue
                runCatching {
                    val obj = JSONObject(text)
                    if (obj.optString("app") == "pp-tv-golf") {
                        val host = obj.optString("host").ifBlank { pkt.address.hostAddress.orEmpty() }
                        val port = obj.optInt("port", GolfLanServer.DEFAULT_PORT)
                        val room = obj.optString("room", "皮皮客厅")
                        val count = obj.optInt("players", 0)
                        if (host.isNotBlank()) {
                            onHostDiscovered(
                                DiscoveredTvHost(
                                    host = host,
                                    port = port,
                                    roomName = room,
                                    playerCount = count,
                                    lastSeenMs = System.currentTimeMillis()
                                )
                            )
                        }
                    }
                }
            }
        } finally {
            probeJob.cancel()
            runCatching { listenSocket.close() }
        }
    }

    private fun buildBeaconBytes(ip: String, port: Int, playerCount: Int): ByteArray {
        val json = JSONObject().apply {
            put("app", "pp-tv-golf")
            put("host", ip)
            put("port", port)
            put("room", "皮皮客厅高尔夫")
            put("players", playerCount)
        }.toString()
        return json.toByteArray(Charsets.UTF_8)
    }
}
