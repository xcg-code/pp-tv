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
    private val onClientDisconnected: (clientId: String) -> Unit,
    private val avatarByteProvider: (Int) -> ByteArray? = { null }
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
            val (bodyBytes, contentType, cacheHeader) = when {
                path == "/ping" -> Triple("ok".toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8", "no-store")
                path.startsWith("/avatar/") -> {
                    val id = path.removePrefix("/avatar/").substringBefore(".").toIntOrNull()
                    val img = id?.let { avatarByteProvider(it) }
                    if (img != null) {
                        Triple(img, "image/jpeg", "public, max-age=86400")
                    } else {
                        Triple(ByteArray(0), "application/octet-stream", "no-store")
                    }
                }
                else -> Triple(buildWebFallbackControllerHtml().toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", "no-store")
            }
            val statusLine = if (path.startsWith("/avatar/") && bodyBytes.isEmpty()) "HTTP/1.1 404 Not Found" else "HTTP/1.1 200 OK"
            val header = buildString {
                append("$statusLine\r\n")
                append("Content-Type: $contentType\r\n")
                append("Content-Length: ${bodyBytes.size}\r\n")
                append("Cache-Control: $cacheHeader\r\n")
                append("Connection: close\r\n\r\n")
            }.toByteArray(Charsets.UTF_8)
            val out = sock.getOutputStream()
            out.write(header)
            if (bodyBytes.isNotEmpty()) out.write(bodyBytes)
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
     * 微信/手机浏览器免装扫码主控球杆页（零安装、苹果安卓通吃）：
     * - 自动检测浏览器是否允许体感传感器：允许时直接支持「真挥杆模式」，拦截时无缝使用「抬头单手盲拉弹射」；
     * - 支持个人灵敏度滑块调节、轮流竞技围观锁、快捷模式切换与客厅打 Call 表情。
     */
    private fun buildWebFallbackControllerHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>皮皮体感高尔夫 · 扫码即玩</title>
          <style>
            *{box-sizing:border-box;-webkit-user-select:none;user-select:none;touch-action:none;}
            body{margin:0;background:radial-gradient(circle at top,#241536,#0c0814);color:#fff6ea;font-family:-apple-system,BlinkMacSystemFont,sans-serif;height:100vh;overflow:hidden;display:flex;flex-direction:column;}
            .panel{padding:18px;display:flex;flex-direction:column;gap:14px;height:100%;}
            h1{margin:0;font-size:22px;color:#f6b987;text-align:center;}
            .sub{font-size:13px;color:#cbd5e1;text-align:center;margin-top:-6px;}
            input[type=text]{width:100%;padding:12px 14px;border-radius:12px;border:1px solid #475569;background:#141b2d;color:#fff;font-size:16px;outline:none;}
            .avatars{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;}
            .av{padding:6px 4px;border-radius:14px;background:#171c2e;border:2px solid #283148;text-align:center;transition:transform .12s,border-color .15s;}
            .av.sel{border-color:#f6b987;background:#2b1c36;transform:scale(1.04);}
            .av img{width:54px;height:54px;border-radius:12px;object-fit:cover;display:block;margin:0 auto 4px;border:1.5px solid rgba(255,255,255,.3);}
            .av b{display:block;font-size:12px;color:#fff;}
            .av span{display:block;font-size:10px;color:#cbd5e1;margin-top:1px;}
            #playerBadge{display:flex;align-items:center;gap:8px;font-weight:700;}
            #playerBadge img{width:28px;height:28px;border-radius:50%;object-fit:cover;border:1.5px solid #f6b987;}
            .btn{padding:13px;border-radius:14px;border:none;font-size:16px;font-weight:700;background:linear-gradient(90deg,#f59e0b,#f43f5e);color:#fff;}
            .btn2{padding:10px 12px;border-radius:12px;border:1px solid #475569;background:#1e293b;color:#f8fafc;font-size:13px;font-weight:600;}
            .pill{padding:6px 10px;border-radius:10px;background:#1e293b;color:#bae6fd;font-size:12px;border:1px solid #334155;}
            .pill.on{background:#38bdf8;color:#0f172a;font-weight:700;}
            #playView{display:none;flex:1;flex-direction:column;padding:12px;gap:9px;}
            .topbar{display:flex;justify-content:space-between;align-items:center;background:#171326;border:1px solid #3b274d;border-radius:14px;padding:10px 12px;font-size:13px;}
            #sensBox{display:none;background:#141b2d;border:1px solid #38bdf866;border-radius:14px;padding:10px 12px;font-size:12px;gap:6px;flex-direction:column;}
            #sensBox input[type=range]{width:100%;accent-color:#f59e0b;}
            #pad{flex:1;border-radius:24px;border:2px solid #f6b98766;background:radial-gradient(circle at center,#1d3328,#0e1714);display:flex;flex-direction:column;align-items:center;justify-content:center;position:relative;overflow:hidden;transition:background .2s,border-color .2s;}
            #pad.wait{background:radial-gradient(circle at center,#151a2a,#0b0f1a);border-color:#334155;}
            #pad.armed{background:radial-gradient(circle at center,#78350f,#1c130a);border-color:#fde047;}
            #padHint{font-size:19px;font-weight:800;color:#fffbeb;pointer-events:none;text-align:center;padding:0 18px;}
            #padSub{font-size:13px;color:#cbd5e1;margin-top:8px;pointer-events:none;text-align:center;padding:0 22px;line-height:1.5;}
            #powerTxt{font-size:38px;font-weight:900;color:#4ade80;margin-top:6px;pointer-events:none;}
            .emotes{display:flex;justify-content:space-around;gap:8px;}
            .em{flex:1;padding:10px 0;border-radius:12px;background:#1e162e;border:1px solid #3b2d52;font-size:20px;text-align:center;}
            .hidden{display:none!important;}
          </style>
        </head>
        <body>
          <div id="joinView" class="panel">
            <h1>⛳ 皮皮体感高尔夫</h1>
            <div class="sub">免装 App · 微信/浏览器扫码直接开打</div>
            <input type="text" id="nick" maxlength="8" placeholder="输入昵称（如：爸爸 / 妈妈 / 小皮）" />
            <div class="avatars" id="avGrid"></div>
            <div id="skillCard" style="background:#1c152e;border:1px solid #f6b98766;border-radius:12px;padding:10px 12px;font-size:12px;color:#fde68a;text-align:center;"></div>
            <button class="btn" onclick="joinRoom()">扫码进入电视房间</button>
            <div class="sub">支持体感挥杆（自动探测浏览器支持）与单手盲拉弹射</div>
          </div>
          <div id="playView">
            <div class="topbar">
              <div id="playerBadge">🦫 准备就绪</div>
              <div style="display:flex;gap:6px;align-items:center;">
                <span id="holeBadge" style="color:#fde68a;font-weight:700;">大厅</span>
                <button id="motionBtn" class="pill" onclick="toggleMotionMode()">🎯 拉杆</button>
                <button class="pill" onclick="toggleSens()">⚙️ 灵敏度</button>
              </div>
            </div>
            <div id="sensBox">
              <div style="display:flex;justify-content:space-between;"><span>挥杆/拉杆力度灵敏度</span><span id="swVal" style="color:#fde68a;font-weight:700;">100%</span></div>
              <input id="swRange" type="range" min="60" max="160" value="100" oninput="setSens()" />
              <div style="display:flex;justify-content:space-between;"><span>瞄准转向灵敏度</span><span id="amVal" style="color:#7dd3fc;font-weight:700;">100%</span></div>
              <input id="amRange" type="range" min="70" max="170" value="100" oninput="setSens()" />
              <div id="sensorNote" style="color:#94a3b8;font-size:11px;">若手机浏览器拦截局域网 http 陀螺仪，可使用拉杆盲操或打开安卓 App 体验 100Hz 原生真挥杆</div>
            </div>
            <div id="pad">
              <div id="padHint">抬头看电视，按住屏幕瞄准发球！</div>
              <div id="powerTxt"></div>
              <div id="padSub">单手按住向后拉瞄准，松手击球</div>
            </div>
            <div id="lobbyBar" style="display:flex;gap:8px;">
              <button id="startBtn" class="btn" style="flex:1.4;" onclick="send({type:'start'})">🚀 开始 9 洞</button>
              <button id="modeBtn" class="btn2" style="flex:1;" onclick="send({type:'toggle_mode'})">🏆 轮流竞技</button>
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
            var avatars=[
              ['桃桃','软糯甜心','丝滑过沙','沙坑阻力减半','轻轻松松，一杆入魂~'],
              ['绯凛','高岭女神','精准吸洞','洞口吸附范围+25%','优雅收杆，从不失手。'],
              ['阿驰','王牌球手','疾风冲刺','加速带推力+25%','全速冲线，全场欢呼！'],
              ['小满','元气甜妹','Q弹护体','撞墙/蘑菇弹性更强','耶！可爱就是实力✨'],
              ['雷欧','潮流主理人','重磅撞飞','撞球击飞力度+28%','这杆走位，满分设计感！'],
              ['陆枫','果岭绅士','冰面稳控','冰面控球更稳不打滑','风度与精准，缺一不可。'],
              ['琉璃','鎏金名媛','弧线魔法','挥杆弧线幅度+35%','完美弧线，天生主角👑'],
              ['皮皮','家族吉祥物','幸运吸纳','高速球也更容易吃进洞','汪呜！好运爆棚进洞啦！']
            ];
            var selAv=parseInt(localStorage.getItem('pptv_av')||Math.floor(Math.random()*avatars.length),10);
            if(isNaN(selAv)||selAv<0||selAv>=avatars.length) selAv=0;
            var pid=localStorage.getItem('pptv_pid')||('w_'+Math.random().toString(36).slice(2,8));
            localStorage.setItem('pptv_pid',pid);
            document.getElementById('nick').value=localStorage.getItem('pptv_nick')||'';
            function renderSkillCard(){
              var a=avatars[selAv];
              document.getElementById('skillCard').innerHTML='<b style="color:#fff;font-size:14px;">'+a[0]+' · 「'+a[1]+'」</b><br/>✨ 专属天赋【'+a[2]+'】：'+a[3]+'<br/><span style="color:#cbd5e1;font-size:11px;">“'+a[4]+'”</span>';
            }
            var grid=document.getElementById('avGrid');
            avatars.forEach(function(a,i){
              var d=document.createElement('div');
              d.className='av'+(i===selAv?' sel':'');
              d.innerHTML='<img src="/avatar/'+i+'.jpg" alt="'+a[0]+'" /><b>'+a[0]+'</b><span>'+a[1]+'</span>';
              d.onclick=function(){selAv=i;localStorage.setItem('pptv_av',i);document.querySelectorAll('.av').forEach(function(e,idx){e.className='av'+(idx===i?' sel':'');});renderSkillCard();};
              grid.appendChild(d);
            });
            renderSkillCard();
            var swSens=parseFloat(localStorage.getItem('pptv_sw')||'1.0');
            var amSens=parseFloat(localStorage.getItem('pptv_am')||'1.0');
            document.getElementById('swRange').value=Math.round(swSens*100);
            document.getElementById('amRange').value=Math.round(amSens*100);
            document.getElementById('swVal').innerText=Math.round(swSens*100)+'%';
            document.getElementById('amVal').innerText=Math.round(amSens*100)+'%';
            function setSens(){
              swSens=parseInt(document.getElementById('swRange').value,10)/100;
              amSens=parseInt(document.getElementById('amRange').value,10)/100;
              localStorage.setItem('pptv_sw',swSens); localStorage.setItem('pptv_am',amSens);
              document.getElementById('swVal').innerText=Math.round(swSens*100)+'%';
              document.getElementById('amVal').innerText=Math.round(amSens*100)+'%';
            }
            function toggleSens(){
              var b=document.getElementById('sensBox');
              b.style.display=(b.style.display==='flex')?'none':'flex';
            }
            var ws=null, myName='', angle=0, dragging=false, sx=0, sy=0, power=0, lastSend=0, myTurn=true, phase='LOBBY';
            var motionMode=false, sensorAlive=false, zeroAlpha=null, gripDown=false, peakM=0, firedM=false, lastSwingMs=0;
            function send(o){if(ws&&ws.readyState===1) ws.send(JSON.stringify(o));}
            function emote(e){send({type:'emote',emoji:e}); if(navigator.vibrate)navigator.vibrate(15);}
            function toggleMotionMode(){
              motionMode=!motionMode;
              var mb=document.getElementById('motionBtn');
              mb.className=motionMode?'pill on':'pill';
              mb.innerText=motionMode?'🏌️ 体感':'🎯 拉杆';
              zeroAlpha=null;
              if(motionMode && !sensorAlive){
                document.getElementById('sensorNote').innerText='当前浏览器受限于局域网 http 安全策略未开放陀螺仪，已保留拉杆操作（如需真挥杆可用安卓 App 体感球杆模式）';
                document.getElementById('sensBox').style.display='flex';
              }
              updatePadText();
            }
            window.addEventListener('deviceorientation',function(e){
              if(e.alpha===null||e.alpha===undefined)return;
              sensorAlive=true;
              if(!motionMode||!myTurn||gripDown||phase!=='PLAYING')return;
              if(zeroAlpha===null) zeroAlpha=e.alpha;
              var diff=((zeroAlpha-e.alpha+540)%360)-180;
              angle=(diff*Math.PI/180)*1.5*amSens;
              var now=Date.now();
              if(now-lastSend>35){lastSend=now;send({type:'aim',angle:angle,charging:false,power:0});}
            });
            window.addEventListener('devicemotion',function(e){
              var acc=e.acceleration||e.accelerationIncludingGravity;
              if(!acc||(acc.x===null&&acc.y===null))return;
              sensorAlive=true;
              if(!motionMode||!gripDown||firedM||!myTurn||phase!=='PLAYING')return;
              var now=Date.now();
              if(now-lastSwingMs<650)return;
              var rr=e.rotationRate||{};
              var gMag=Math.hypot(rr.alpha||0,rr.beta||0,rr.gamma||0)/57.3;
              var aMag=Math.hypot(acc.x||0,acc.y||0,acc.z||0);
              var score=((gMag/10)*0.65+(aMag/22)*0.35)*swSens;
              if(score>peakM) peakM=score;
              var lp=Math.min(1,Math.max(0.1,(peakM-0.1)/0.9));
              if(peakM>0.18){
                document.getElementById('powerTxt').innerText=Math.round(lp*100)+'%';
                if(now-lastSend>35){lastSend=now;send({type:'aim',angle:angle,charging:true,power:lp});}
              }
              if(peakM>=0.26 && score<peakM*0.7){
                firedM=true; lastSwingMs=now;
                var fp=Math.min(1,Math.max(0.18,(peakM-0.12)/0.9));
                peakM=0;
                document.getElementById('powerTxt').innerText='⛳ '+Math.round(fp*100)+'%';
                send({type:'swing',angle:angle,power:fp,spin:0});
                if(navigator.vibrate)navigator.vibrate(50);
              }
            });
            function joinRoom(){
              myName=(document.getElementById('nick').value||'').trim()||avatars[selAv][0];
              localStorage.setItem('pptv_nick',myName);
              document.getElementById('joinView').style.display='none';
              document.getElementById('playView').style.display='flex';
              document.getElementById('playerBadge').innerHTML='<img src="/avatar/'+selAv+'.jpg" /><span>'+myName+'</span>';
              connectWs();
            }
            var lastTurnInfo={sunk:false,moving:false,turnEmoji:'',turnName:'',sec:25};
            function updatePadText(){
              var p=document.getElementById('pad');
              var h=document.getElementById('padHint');
              var s=document.getElementById('padSub');
              if(phase==='LOBBY'){p.className='';h.innerText='已入座！等待开始发球';s.innerText='点击下方「开始 9 洞」即可开打';return;}
              if(lastTurnInfo.sunk){p.className='wait';h.innerText='🎉 已进洞！';s.innerText='看电视给家人加油打 Call';return;}
              if(phase==='PLAYING'&&!myTurn){p.className='wait';h.innerText='👀 正在围观 '+lastTurnInfo.turnEmoji+' '+lastTurnInfo.turnName+' 挥杆';s.innerText='点下方表情刷弹幕搞心态！';return;}
              if(lastTurnInfo.moving){p.className='wait';h.innerText='球滚动中，抬头看电视...';s.innerText='';return;}
              p.className=gripDown?'armed':'';
              h.innerText='🎯 轮到你了！（'+lastTurnInfo.sec+'s）';
              s.innerText=(motionMode&&sensorAlive)?'左右转手机瞄准 · 按住此处直接挥手机！':'按住屏幕任意位置向后拉瞄准，松手击球！';
            }
            function connectWs(){
              var proto=location.protocol==='https:'?'wss://':'ws://';
              ws=new WebSocket(proto+location.host+'/ws');
              ws.onopen=function(){send({type:'join',id:pid,name:myName,avatar:selAv});};
              ws.onmessage=function(ev){
                try{
                  var m=JSON.parse(ev.data);
                  if(m.type==='state'){
                    phase=m.phase;
                    myTurn=(m.mode!=='TURN_BASED')||!!m.isMyTurn;
                    lastTurnInfo={sunk:!!m.sunk,moving:!!m.ballMoving,turnEmoji:m.turnPlayerEmoji||'',turnName:m.turnPlayerName||'',sec:m.turnSecondsLeft||25};
                    document.getElementById('holeBadge').innerText=m.phase==='LOBBY'?'大厅':('第'+m.hole+'洞·'+m.strokes+'杆');
                    document.getElementById('lobbyBar').className=(m.phase==='LOBBY'||m.phase==='PODIUM')?'':'hidden';
                    document.getElementById('modeBtn').innerText=(m.mode==='TURN_BASED')?'🏆 轮流竞技':'⚡ 全员混战';
                    updatePadText();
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
              if(!myTurn||phase!=='PLAYING')return;
              var t=e.touches[0]; sx=t.clientX; sy=t.clientY;
              gripDown=true; dragging=true; power=0; peakM=0; firedM=false;
              if(navigator.vibrate)navigator.vibrate(14);
              updatePadText();
            });
            pad.addEventListener('touchmove',function(e){
              if(!dragging)return;
              if(motionMode&&sensorAlive)return;
              var t=e.touches[0];
              var dx=sx-t.clientX, dy=sy-t.clientY;
              var dist=Math.hypot(dx,dy);
              if(dist>14){
                angle=Math.atan2(dy,dx);
                power=Math.min(1,Math.max(0.12,((dist-14)/180)*swSens));
                document.getElementById('powerTxt').innerText=Math.round(power*100)+'%';
                var now=Date.now();
                if(now-lastSend>35){lastSend=now;send({type:'aim',angle:angle,charging:true,power:power});}
              }
            });
            pad.addEventListener('touchend',function(){
              if(!dragging)return;
              gripDown=false; dragging=false;
              if(!(motionMode&&sensorAlive)){
                document.getElementById('powerTxt').innerText='';
                if(power>=0.14){
                  send({type:'swing',angle:angle,power:power,spin:0});
                  if(navigator.vibrate)navigator.vibrate(40);
                } else {
                  send({type:'aim',angle:angle,charging:false,power:0});
                }
              }
              power=0;
              updatePadText();
            });
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        const val DEFAULT_PORT = 19528
    }
}
