package com.xcgcode.pptv.game

import android.util.Base64
import com.xcgcode.pptv.debug.DebugLanServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 极轻量纯 Kotlin 局域网 HTTP + RFC 6455 WebSocket 联机服务端（默认端口 19528）：
 * - 原生安卓「体感球杆模式」通过 WebSocket 直连（延迟 5~15ms，100Hz 体感同步）；
 * - 临时来访亲友没装 App 也可微信/浏览器扫码打开兜底拉杆手柄页，无缝同桌竞技。
 */
class GolfLanServer(
    private val scope: CoroutineScope,
    private val onClientMessage: (clientId: String, text: String) -> Unit,
    private val onClientDisconnected: (clientId: String) -> Unit
) {
    private class WsSession(
        val id: String,
        val socket: Socket,
        val output: OutputStream
    ) {
        val writeLock = Any()

        fun sendText(text: String): Boolean {
            val payload = text.toByteArray(Charsets.UTF_8)
            return sendFrame(0x81, payload)
        }

        fun sendPong(payload: ByteArray): Boolean = sendFrame(0x8A, payload)

        private fun sendFrame(firstByte: Int, payload: ByteArray): Boolean {
            return runCatching {
                synchronized(writeLock) {
                    val header = ByteArrayOutputStream(10)
                    header.write(firstByte)
                    val len = payload.size
                    when {
                        len <= 125 -> header.write(len)
                        len <= 65535 -> {
                            header.write(126)
                            header.write((len ushr 8) and 0xFF)
                            header.write(len and 0xFF)
                        }
                        else -> {
                            header.write(127)
                            val longLen = len.toLong()
                            for (shift in 56 downTo 0 step 8) {
                                header.write(((longLen ushr shift) and 0xFFL).toInt())
                            }
                        }
                    }
                    output.write(header.toByteArray())
                    output.write(payload)
                    output.flush()
                }
                true
            }.getOrDefault(false)
        }

        fun closeQuietly() {
            runCatching { socket.close() }
        }
    }

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val sessions = ConcurrentHashMap<String, WsSession>()

    @Volatile
    var boundIp: String? = null
        private set

    @Volatile
    var boundPort: Int = DEFAULT_PORT
        private set

    suspend fun start(): Pair<String, Int>? = withContext(Dispatchers.IO) {
        stop()
        val ip = DebugLanServer.detectLanIpv4() ?: return@withContext null
        val socket = bindPort(DEFAULT_PORT) ?: bindPort(0) ?: return@withContext null
        serverSocket = socket
        boundIp = ip
        boundPort = socket.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    handleConnection(client)
                }
            }
        }
        ip to socket.localPort
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        sessions.values.forEach { it.closeQuietly() }
        sessions.clear()
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundIp = null
    }

    fun sendTo(clientId: String, jsonText: String) {
        val session = sessions[clientId] ?: return
        scope.launch(Dispatchers.IO) {
            if (!session.sendText(jsonText)) {
                sessions.remove(clientId)
                session.closeQuietly()
            }
        }
    }

    fun broadcast(jsonText: String) {
        if (sessions.isEmpty()) return
        val snapshot = sessions.values.toList()
        scope.launch(Dispatchers.IO) {
            for (s in snapshot) {
                if (!s.sendText(jsonText)) {
                    sessions.remove(s.id)
                    s.closeQuietly()
                }
            }
        }
    }

    private fun bindPort(port: Int): ServerSocket? = runCatching {
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress("0.0.0.0", port))
        }
    }.getOrNull()

    private fun handleConnection(socket: Socket) {
        runCatching {
            socket.tcpNoDelay = true
            socket.soTimeout = 10_000
            val bis = BufferedInputStream(socket.getInputStream(), 8192)
            val headerText = readHttpHeaderBlock(bis)
            if (headerText.isNullOrBlank()) {
                socket.close()
                return
            }

            val lines = headerText.split("\r\n")
            val reqLine = lines.firstOrNull().orEmpty()
            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(':')
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] =
                        lines[i].substring(idx + 1).trim()
                }
            }

            val isWebSocket = headers["upgrade"]?.equals("websocket", ignoreCase = true) == true
            val secKey = headers["sec-websocket-key"]
            if (isWebSocket && !secKey.isNullOrBlank()) {
                handleWebSocket(socket, bis, secKey)
            } else {
                handleHttpFallback(socket, reqLine)
            }
        }.onFailure {
            runCatching { socket.close() }
        }
    }

    /**
     * 从 BufferedInputStream 按字节读到 \r\n\r\n，确保后续 WebSocket 帧字节零丢失。
     */
    private fun readHttpHeaderBlock(bis: BufferedInputStream): String? {
        val baos = ByteArrayOutputStream(512)
        var state = 0
        var count = 0
        while (count < 8192) {
            val b = bis.read()
            if (b == -1) return null
            baos.write(b)
            count++
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) 4 else if (b == '\r'.code) 1 else 0
                else -> 0
            }
            if (state == 4) {
                return baos.toString(Charsets.UTF_8.name())
            }
        }
        return null
    }

    private fun handleWebSocket(socket: Socket, bis: BufferedInputStream, secKey: String) {
        val accept = computeWebSocketAccept(secKey)
        val out = socket.getOutputStream()
        val handshake = buildString {
            append("HTTP/1.1 101 Switching Protocols\r\n")
            append("Upgrade: websocket\r\n")
            append("Connection: Upgrade\r\n")
            append("Sec-WebSocket-Accept: $accept\r\n\r\n")
        }.toByteArray(Charsets.US_ASCII)
        out.write(handshake)
        out.flush()

        // WebSocket 连接建立后取消短读超时，允许玩家思考瞄准不断连
        socket.soTimeout = 0
        val clientId = UUID.randomUUID().toString().take(8)
        val session = WsSession(clientId, socket, out)
        sessions[clientId] = session

        val dis = DataInputStream(bis)
        try {
            while (true) {
                val b0 = dis.read()
                if (b0 == -1) break
                val b1 = dis.read()
                if (b1 == -1) break

                val opcode = b0 and 0x0F
                val masked = (b1 and 0x80) != 0
                var len = (b1 and 0x7F).toLong()
                if (len == 126L) {
                    len = dis.readUnsignedShort().toLong()
                } else if (len == 127L) {
                    len = dis.readLong()
                }
                if (len < 0 || len > 65_536L) break

                val maskKey = if (masked) {
                    ByteArray(4).also { dis.readFully(it) }
                } else {
                    null
                }
                val payload = ByteArray(len.toInt())
                dis.readFully(payload)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                    }
                }

                when (opcode) {
                    0x1 -> onClientMessage(clientId, String(payload, Charsets.UTF_8))
                    0x8 -> break // Close
                    0x9 -> session.sendPong(payload) // Ping -> Pong
                    else -> Unit
                }
            }
        } catch (_: Exception) {
            // 连接断开，统一走清理
        } finally {
            sessions.remove(clientId)
            session.closeQuietly()
            onClientDisconnected(clientId)
        }
    }

    private fun handleHttpFallback(socket: Socket, reqLine: String) {
        socket.use { sock ->
            val path = reqLine.split(" ").getOrNull(1).orEmpty().substringBefore("?")
            val bodyBytes = if (path == "/ping") {
                "ok".toByteArray(Charsets.UTF_8)
            } else {
                buildWebFallbackControllerHtml().toByteArray(Charsets.UTF_8)
            }
            val contentType = if (path == "/ping") "text/plain; charset=utf-8" else "text/html; charset=utf-8"
            val header = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Cache-Control: no-store\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)
            val out = sock.getOutputStream()
            out.write(header)
            out.write(bodyBytes)
            out.flush()
            runCatching { sock.shutdownOutput() }
        }
    }

    private fun computeWebSocketAccept(key: String): String {
        val sha1 = MessageDigest.getInstance("SHA-1")
        val hash = sha1.digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(hash, Base64.NO_WRAP)
    }

    /**
     * 亲友未安装 App 时微信/浏览器扫码的兜底网页球杆（全屏按住拉弓瞄准松手击球 + 萌宠选角 + 表情互动）。
     */
    private fun buildWebFallbackControllerHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>皮皮体感高尔夫 · 手机球杆</title>
          <style>
            *{box-sizing:border-box;-webkit-user-select:none;user-select:none;touch-action:none;}
            body{margin:0;background:radial-gradient(circle at top,#241536,#0c0814);color:#fff6ea;font-family:-apple-system,BlinkMacSystemFont,sans-serif;height:100vh;overflow:hidden;display:flex;flex-direction:column;}
            .panel{padding:18px;display:flex;flex-direction:column;gap:14px;height:100%;}
            h1{margin:0;font-size:22px;color:#f6b987;text-align:center;}
            .sub{font-size:13px;color:#cbd5e1;text-align:center;margin-top:-6px;}
            input{width:100%;padding:12px 14px;border-radius:12px;border:1px solid #475569;background:#141b2d;color:#fff;font-size:16px;outline:none;}
            .avatars{display:grid;grid-template-columns:repeat(4,1fr);gap:10px;}
            .av{padding:10px 4px;border-radius:14px;background:#171c2e;border:2px solid transparent;text-align:center;font-size:26px;}
            .av.sel{border-color:#f6b987;background:#2b1c36;}
            .av span{display:block;font-size:11px;color:#e2e8f0;margin-top:2px;}
            .btn{padding:14px;border-radius:14px;border:none;font-size:17px;font-weight:700;background:linear-gradient(90deg,#f59e0b,#f43f5e);color:#fff;}
            .btn2{padding:10px 14px;border-radius:12px;border:1px solid #475569;background:#1e293b;color:#f8fafc;font-size:14px;}
            #playView{display:none;flex:1;flex-direction:column;padding:12px;gap:10px;}
            .topbar{display:flex;justify-content:space-between;align-items:center;background:#171326;border:1px solid #3b274d;border-radius:14px;padding:10px 14px;font-size:14px;}
            #pad{flex:1;border-radius:22px;border:2px dashed #f6b98766;background:radial-gradient(circle at center,#1d2d25,#0e1714);display:flex;flex-direction:column;align-items:center;justify-content:center;position:relative;overflow:hidden;}
            #padHint{font-size:18px;font-weight:700;color:#fde68a;pointer-events:none;text-align:center;padding:0 20px;}
            #powerTxt{font-size:36px;font-weight:800;color:#4ade80;margin-top:8px;pointer-events:none;}
            .emotes{display:flex;justify-content:space-around;gap:8px;}
            .em{flex:1;padding:10px 0;border-radius:12px;background:#1e162e;border:1px solid #3b2d52;font-size:20px;text-align:center;}
            .hidden{display:none!important;}
          </style>
        </head>
        <body>
          <div id="joinView" class="panel">
            <h1>⛳ 皮皮萌宠高尔夫</h1>
            <div class="sub">扫码免装版 · 抬头看电视，单手拉杆击球</div>
            <input id="nick" maxlength="8" placeholder="输入你的昵称（如：爸爸 / 妈妈 / 小皮）" />
            <div class="avatars" id="avGrid"></div>
            <button class="btn" onclick="joinRoom()">加入电视房间</button>
            <div id="connTip" class="sub">提示：安卓装「皮皮家族TV」切体感球杆模式支持真挥杆哦</div>
          </div>
          <div id="playView">
            <div class="topbar">
              <div id="playerBadge">🦫 准备就绪</div>
              <div id="holeBadge">大厅等待开始</div>
            </div>
            <div id="pad">
              <div id="padHint">按住向后拉瞄准，松手击球！</div>
              <div id="powerTxt"></div>
            </div>
            <div style="display:flex;gap:8px;">
              <button id="startBtn" class="btn" style="flex:1;" onclick="send({type:'start'})">全员开始发球</button>
              <button class="btn2" onclick="send({type:'next_hole'})">下一洞</button>
            </div>
            <div class="emotes">
              <div class="em" onclick="emote('🔥')">🔥</div>
              <div class="em" onclick="emote('😂')">😂</div>
              <div class="em" onclick="emote('👏')">👏</div>
              <div class="em" onclick="emote('😱')">😱</div>
              <div class="em" onclick="emote('💥')">💥</div>
            </div>
          </div>
          <script>
            var avatars=[['🦫','卡皮巴拉'],['🐱','奶酪橘猫'],['🐶','元气柴犬'],['🐰','蜜桃小兔'],['🐻','焦糖小熊'],['🐧','冰爽企鹅'],['🦊','闪电狐狸'],['🐼','功夫熊猫']];
            var selAv=Math.floor(Math.random()*avatars.length);
            var pid=localStorage.getItem('pptv_pid')||('w_'+Math.random().toString(36).slice(2,8));
            localStorage.setItem('pptv_pid',pid);
            var grid=document.getElementById('avGrid');
            avatars.forEach(function(a,i){
              var d=document.createElement('div');
              d.className='av'+(i===selAv?' sel':'');
              d.innerHTML=a[0]+'<span>'+a[1]+'</span>';
              d.onclick=function(){selAv=i;document.querySelectorAll('.av').forEach(function(e,idx){e.className='av'+(idx===i?' sel':'');});};
              grid.appendChild(d);
            });
            var ws=null, myName='', angle=0, dragging=false, sx=0, sy=0, power=0, lastSend=0, myTurn=true;
            function send(o){if(ws&&ws.readyState===1) ws.send(JSON.stringify(o));}
            function emote(e){send({type:'emote',emoji:e}); if(navigator.vibrate)navigator.vibrate(15);}
            function joinRoom(){
              myName=(document.getElementById('nick').value||'').trim()||avatars[selAv][1];
              document.getElementById('joinView').style.display='none';
              document.getElementById('playView').style.display='flex';
              document.getElementById('playerBadge').innerText=avatars[selAv][0]+' '+myName;
              connectWs();
            }
            function connectWs(){
              var proto=location.protocol==='https:'?'wss://':'ws://';
              ws=new WebSocket(proto+location.host+'/ws');
              ws.onopen=function(){send({type:'join',id:pid,name:myName,avatar:selAv});};
              ws.onmessage=function(ev){
                try{
                  var m=JSON.parse(ev.data);
                  if(m.type==='state'){
                    myTurn=(m.mode!=='TURN_BASED')||!!m.isMyTurn;
                    document.getElementById('holeBadge').innerText=m.phase==='LOBBY'?'大厅等待':('第'+m.hole+'洞 · '+m.strokes+'杆');
                    document.getElementById('startBtn').className=(m.phase==='LOBBY'||m.phase==='PODIUM')?'btn':'btn hidden';
                    if(m.sunk) document.getElementById('padHint').innerText='🎉 已进洞！看电视给家人加油';
                    else if(m.phase==='PLAYING'&&!myTurn) document.getElementById('padHint').innerText='👀 正在围观 '+(m.turnPlayerEmoji||'')+' '+(m.turnPlayerName||'')+' 挥杆...';
                    else if(m.ballMoving) document.getElementById('padHint').innerText='球滚动中，抬头看电视...';
                    else document.getElementById('padHint').innerText='🎯 轮到你了！按住向后拉瞄准，松手击球！';
                  } else if(m.type==='haptic' && navigator.vibrate){
                    if(m.kind==='SINK') navigator.vibrate([40,50,80]);
                    else if(m.kind==='MY_TURN') navigator.vibrate([35,55,65]);
                    else if(m.kind==='BUMP') navigator.vibrate(45);
                    else navigator.vibrate(25);
                  }
                }catch(e){}
              };
              ws.onclose=function(){setTimeout(connectWs,1200);};
            }
            var pad=document.getElementById('pad');
            pad.addEventListener('touchstart',function(e){
              if(!myTurn)return;
              var t=e.touches[0]; sx=t.clientX; sy=t.clientY; dragging=true; power=0;
              if(navigator.vibrate)navigator.vibrate(12);
            });
            pad.addEventListener('touchmove',function(e){
              if(!dragging)return;
              var t=e.touches[0];
              var dx=sx-t.clientX, dy=sy-t.clientY;
              var dist=Math.hypot(dx,dy);
              if(dist>14){
                angle=Math.atan2(dy,dx);
                power=Math.min(1,Math.max(0.12,(dist-14)/180));
                document.getElementById('powerTxt').innerText=Math.round(power*100)+'%';
                var now=Date.now();
                if(now-lastSend>35){lastSend=now;send({type:'aim',angle:angle,charging:true,power:power});}
              }
            });
            pad.addEventListener('touchend',function(){
              if(!dragging)return; dragging=false;
              document.getElementById('powerTxt').innerText='';
              if(power>=0.14){
                send({type:'swing',angle:angle,power:power,spin:0});
                if(navigator.vibrate)navigator.vibrate(40);
              } else {
                send({type:'aim',angle:angle,charging:false,power:0});
              }
              power=0;
            });
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        const val DEFAULT_PORT = 19528
    }
}
