package com.xcgcode.pptv.kart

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
 * 萌宠卡丁赛车局域网 HTTP + RFC 6455 WebSocket 联机服务器（默认端口 19528）：
 * - 全家老小及亲友无需装任何 App，直接微信扫电视二维码即可打开高清赛车手柄；
 * - 支持多点触控左/右转向（支持单指滑动与按键）、漂移蓄力紫火、道具一键发射、实时排名/时速回显与震动反馈。
 */
class KartLanServer(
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

        fun sendText(text: String): Boolean = sendFrame(0x81, text.toByteArray(Charsets.UTF_8))
        fun sendPong(payload: ByteArray): Boolean = sendFrame(0x8A, payload)

        private fun sendFrame(firstByte: Int, payload: ByteArray): Boolean = runCatching {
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
                launch(Dispatchers.IO) { handleConnection(client) }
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
                    headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
                }
            }
            val isWs = headers["upgrade"]?.equals("websocket", ignoreCase = true) == true
            val secKey = headers["sec-websocket-key"]
            if (isWs && !secKey.isNullOrBlank()) {
                handleWebSocket(socket, bis, secKey)
            } else {
                handleHttp(socket, reqLine)
            }
        }.onFailure {
            runCatching { socket.close() }
        }
    }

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
            if (state == 4) return baos.toString(Charsets.UTF_8.name())
        }
        return null
    }

    private fun handleWebSocket(socket: Socket, bis: BufferedInputStream, secKey: String) {
        val accept = computeWebSocketAccept(secKey)
        val out = socket.getOutputStream()
        out.write(
            ("HTTP/1.1 101 Switching Protocols\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII)
        )
        out.flush()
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
                if (len == 126L) len = dis.readUnsignedShort().toLong()
                else if (len == 127L) len = dis.readLong()
                if (len < 0 || len > 65_536L) break

                val maskKey = if (masked) ByteArray(4).also { dis.readFully(it) } else null
                val payload = ByteArray(len.toInt())
                dis.readFully(payload)
                if (maskKey != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor maskKey[i and 3].toInt()).toByte()
                    }
                }
                when (opcode) {
                    0x1 -> onClientMessage(clientId, String(payload, Charsets.UTF_8))
                    0x8 -> break
                    0x9 -> session.sendPong(payload)
                    else -> Unit
                }
            }
        } catch (_: Exception) {
        } finally {
            sessions.remove(clientId)
            session.closeQuietly()
            onClientDisconnected(clientId)
        }
    }

    private fun handleHttp(socket: Socket, reqLine: String) {
        socket.use { sock ->
            val path = reqLine.split(" ").getOrNull(1).orEmpty().substringBefore("?")
            val (bodyBytes, contentType, cacheHeader) = when {
                path == "/ping" -> Triple("ok".toByteArray(Charsets.UTF_8), "text/plain; charset=utf-8", "no-store")
                path.startsWith("/avatar/") -> {
                    val id = path.removePrefix("/avatar/").substringBefore(".").toIntOrNull()
                    val img = id?.let { avatarByteProvider(it) }
                    if (img != null) Triple(img, "image/jpeg", "public, max-age=86400")
                    else Triple(ByteArray(0), "application/octet-stream", "no-store")
                }
                else -> Triple(buildWeChatKartControllerHtml().toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", "no-store")
            }
            val status = if (path.startsWith("/avatar/") && bodyBytes.isEmpty()) "HTTP/1.1 404 Not Found" else "HTTP/1.1 200 OK"
            val header = (
                "$status\r\n" +
                    "Content-Type: $contentType\r\n" +
                    "Content-Length: ${bodyBytes.size}\r\n" +
                    "Cache-Control: $cacheHeader\r\n" +
                    "Connection: close\r\n\r\n"
                ).toByteArray(Charsets.UTF_8)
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
     * 微信扫码免安装直连的「萌宠卡丁车」街机双拇指手柄网页：
     * - 选角页：8 位 3D 潮流人物立绘 + 特性卡 + 赛道直选；
     * - 竞速页：全自动油门，左手大区流畅滑动/点按左右转向，右手巨型「漂移/氮气」与「道具发射」按钮，横屏竖屏皆顺手！
     */
    private fun buildWeChatKartControllerHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>皮皮萌宠卡丁车 · 微信扫码飙车</title>
          <style>
            *{box-sizing:border-box;-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;}
            html,body{margin:0;padding:0;width:100%;height:100%;overflow:hidden;background:radial-gradient(circle at top,#1d1436,#090d19);color:#fff7ed;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;}
            #joinView{height:100%;overflow-y:auto;padding:16px;display:flex;flex-direction:column;gap:12px;-webkit-overflow-scrolling:touch;}
            .title{text-align:center;font-size:22px;font-weight:900;background:linear-gradient(90deg,#fde047,#fb7185,#38bdf8);-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
            .sub{text-align:center;font-size:12px;color:#cbd5e1;margin-top:-6px;}
            input[type=text]{width:100%;padding:11px 14px;border-radius:12px;border:1.5px solid #334155;background:#111827;color:#fff;font-size:15px;outline:none;}
            input[type=text]:focus{border-color:#f59e0b;}
            .av-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;}
            .av{padding:6px 4px;border-radius:14px;background:#151c2f;border:2px solid #26314a;text-align:center;transition:transform .12s,border-color .15s;}
            .av.sel{border-color:#fbbf24;background:#2b1b3e;transform:scale(1.04);box-shadow:0 0 14px rgba(251,191,36,.35);}
            .av img{width:54px;height:54px;border-radius:12px;object-fit:cover;display:block;margin:0 auto 4px;border:1.5px solid rgba(255,255,255,.35);}
            .av b{display:block;font-size:12px;color:#fff;}
            .av span{display:block;font-size:10px;color:#94a3b8;}
            #perkBox{background:#18142b;border:1px solid #f59e0b66;border-radius:14px;padding:10px 12px;font-size:12px;color:#fde68a;text-align:center;line-height:1.5;}
            .go-btn{padding:14px;border-radius:16px;border:none;font-size:17px;font-weight:900;background:linear-gradient(90deg,#f59e0b,#ec4899,#6366f1);color:#fff;box-shadow:0 6px 20px rgba(236,72,153,.35);}
            #raceView{display:none;height:100%;width:100%;padding:10px;flex-direction:column;gap:8px;touch-action:none;}
            .hud{display:flex;justify-content:space-between;align-items:center;background:#131829;border:1px solid #334155;border-radius:14px;padding:8px 12px;gap:8px;}
            .me{display:flex;align-items:center;gap:8px;min-width:0;}
            .me img{width:34px;height:34px;border-radius:10px;object-fit:cover;border:2px solid #fbbf24;}
            .stats{display:flex;gap:8px;align-items:center;font-weight:800;font-size:13px;}
            .badge{padding:4px 9px;border-radius:10px;background:#1e293b;color:#fde68a;}
            .badge.rank1{background:linear-gradient(90deg,#f59e0b,#eab308);color:#111827;}
            #lobbyPanel{display:flex;flex-direction:column;gap:8px;background:#141b2e;border:1px solid #38bdf866;border-radius:16px;padding:10px;}
            .track-row{display:grid;grid-template-columns:repeat(2,1fr);gap:6px;}
            .trk{padding:8px 6px;border-radius:10px;background:#1e293b;border:1.5px solid #334155;color:#e2e8f0;font-size:12px;font-weight:700;text-align:center;}
            .trk.on{border-color:#38bdf8;background:#0c4a6e;color:#fff;}
            .row-btns{display:flex;gap:8px;}
            .btn-sub{flex:1;padding:10px;border-radius:12px;border:1px solid #475569;background:#1e293b;color:#e2e8f0;font-size:13px;font-weight:700;}
            .deck{flex:1;display:flex;gap:10px;min-height:0;touch-action:none;}
            .steer-zone{flex:1.15;display:flex;gap:8px;touch-action:none;}
            .steer-btn{flex:1;border-radius:22px;border:2px solid #38bdf866;background:radial-gradient(circle at center,#182c44,#0d1526);display:flex;flex-direction:column;align-items:center;justify-content:center;font-size:34px;font-weight:900;color:#bae6fd;transition:transform .06s,background .08s;}
            .steer-btn span{font-size:13px;margin-top:4px;color:#94a3b8;}
            .steer-btn.act{background:radial-gradient(circle at center,#0284c7,#0f172a);border-color:#7dd3fc;color:#fff;transform:scale(0.96);}
            .act-zone{flex:1;display:flex;flex-direction:column;gap:8px;touch-action:none;}
            .drift-btn{flex:1.1;border-radius:22px;border:2.5px solid #f59e0b88;background:radial-gradient(circle at center,#522414,#1a0f12);display:flex;flex-direction:column;align-items:center;justify-content:center;font-size:20px;font-weight:900;color:#fef3c7;}
            .drift-btn small{font-size:11px;color:#fdba74;margin-top:4px;}
            .drift-btn.act{background:radial-gradient(circle at center,#ea580c,#7c2d12);border-color:#fde047;box-shadow:0 0 22px rgba(251,146,60,.55);transform:scale(0.97);}
            .item-btn{flex:1;border-radius:22px;border:2px solid #475569;background:radial-gradient(circle at center,#1d1b31,#0e1120);display:flex;flex-direction:column;align-items:center;justify-content:center;font-size:18px;font-weight:900;color:#94a3b8;}
            .item-btn.ready{border-color:#f472b6;background:radial-gradient(circle at center,#701a75,#1e1b4b);color:#fff;box-shadow:0 0 24px rgba(244,114,182,.55);animation:pulse 1s infinite;}
            @keyframes pulse{0%,100%{transform:scale(1);}50%{transform:scale(1.03);}}
            .emotes{display:flex;gap:6px;}
            .em{flex:1;padding:7px 0;border-radius:11px;background:#17182b;border:1px solid #312e4a;text-align:center;font-size:18px;}
            .hidden{display:none!important;}
            @media (orientation:portrait){
              .deck{flex-direction:column-reverse;}
              .steer-zone{flex:1.15;}
              .act-zone{flex-direction:row;flex:0.85;}
            }
          </style>
        </head>
        <body>
          <div id="joinView">
            <div class="title">🏎️ 皮皮萌宠卡丁赛车</div>
            <div class="sub">微信扫码即刻开飙 · 全自动油门 · 漂移道具大乱斗</div>
            <input type="text" id="nick" maxlength="8" placeholder="输入车手昵称（如：爸爸 / 妈妈 / 小皮）" />
            <div class="av-grid" id="avGrid"></div>
            <div id="perkBox"></div>
            <button class="go-btn" onclick="joinRace()">🏁 立即上车 · 连接客厅电视</button>
            <div class="sub">横握手机像 Switch 手柄一样爽，竖握也能单手轻松开！</div>
          </div>

          <div id="raceView">
            <div class="hud">
              <div class="me">
                <img id="myAvImg" src="/avatar/0.jpg" />
                <div>
                  <div id="myNameTxt" style="font-weight:800;font-size:14px;">车手</div>
                  <div id="speedTxt" style="font-size:11px;color:#38bdf8;">0 km/h · 自动加速</div>
                </div>
              </div>
              <div class="stats">
                <span id="rankBadge" class="badge">第 1 名</span>
                <span id="lapBadge" class="badge">大厅</span>
              </div>
            </div>

            <div id="lobbyPanel">
              <div class="track-row" id="trackGrid">
                <div class="trk on" onclick="pickTrack(0)">🌅 蔚蓝海岸</div>
                <div class="trk" onclick="pickTrack(1)">🌸 樱花山谷</div>
                <div class="trk" onclick="pickTrack(2)">🌃 霓虹都市</div>
                <div class="trk" onclick="pickTrack(3)">❄️ 极光冰川</div>
              </div>
              <div class="row-btns">
                <button class="go-btn" style="flex:1.6;padding:11px;font-size:15px;" onclick="send({type:'start'})">🏁 开始 3 圈竞速！</button>
                <button id="botBtn" class="btn-sub" onclick="send({type:'toggle_bots'})">🤖 陪跑AI:开</button>
              </div>
            </div>

            <div class="deck">
              <div class="steer-zone" id="steerZone">
                <div class="steer-btn" id="btnLeft">◀<span>左转</span></div>
                <div class="steer-btn" id="btnRight">▶<span>右转</span></div>
              </div>
              <div class="act-zone">
                <div class="drift-btn" id="btnDrift">🔥 漂移 / 氮气<small id="driftSub">过弯按住蓄力 · 松手喷火</small></div>
                <div class="item-btn" id="btnItem">🎁 撞击赛道问号箱<small style="font-size:11px;margin-top:3px;">自动获取导弹/香蕉/护盾</small></div>
              </div>
            </div>

            <div class="emotes">
              <div class="em" onclick="emote('🔥')">🔥</div>
              <div class="em" onclick="emote('😂')">😂</div>
              <div class="em" onclick="emote('💥')">💥</div>
              <div class="em" onclick="emote('👏')">👏</div>
              <div class="em" onclick="emote('😱')">😱</div>
            </div>
          </div>

          <script>
            var avatars=[
              ['桃桃','甜心车手','丝滑起跑','起步加速更快，过弯稳健','优雅过弯，第一名拿下~'],
              ['绯凛','冰山女皇','极速直道','最高极速+4%，直道制霸','抱歉，你们只能看我尾灯。'],
              ['阿驰','漂移王牌','紫火漂移','漂移蓄力更快，出弯爆发强','弯道超车，帅就完事了！'],
              ['小满','元气甜妹','元气冲刺','加速带与氮气持续更久','耶！今天也是全速元气满满✨'],
              ['雷欧','街头主理人','重装碰撞','极速强劲，车身稳如泰山','贴地飞行，这就是街头节奏！'],
              ['陆枫','赛道绅士','全能平衡','速度、加速、漂移全能均衡','精准走线，冠军实至名归。'],
              ['琉璃','鎏金公主','鎏金氮气','氮气爆发与漂移手感俱佳','闪耀全场，天生主角👑'],
              ['皮皮','家族吉祥物','全地形越野','压草地减速更少，逆风翻盘','汪呜！皮皮第一个冲线啦！']
            ];
            var selAv=parseInt(localStorage.getItem('pptv_kart_av')||Math.floor(Math.random()*avatars.length),10);
            if(isNaN(selAv)||selAv<0||selAv>=avatars.length) selAv=0;
            var pid=localStorage.getItem('pptv_kart_pid')||('k_'+Math.random().toString(36).slice(2,8));
            localStorage.setItem('pptv_kart_pid',pid);
            document.getElementById('nick').value=localStorage.getItem('pptv_kart_nick')||'';

            function renderPerk(){
              var a=avatars[selAv];
              document.getElementById('perkBox').innerHTML='<b style="color:#fff;font-size:14px;">'+a[0]+' · 「'+a[1]+'」</b><br/>✨ 特性【'+a[2]+'】：'+a[3]+'<br/><span style="color:#94a3b8;font-size:11px;">“'+a[4]+'”</span>';
            }
            var grid=document.getElementById('avGrid');
            avatars.forEach(function(a,i){
              var d=document.createElement('div');
              d.className='av'+(i===selAv?' sel':'');
              d.innerHTML='<img src="/avatar/'+i+'.jpg" /><b>'+a[0]+'</b><span>'+a[1]+'</span>';
              d.onclick=function(){
                selAv=i; localStorage.setItem('pptv_kart_av',i);
                document.querySelectorAll('.av').forEach(function(el,idx){el.className='av'+(idx===i?' sel':'');});
                renderPerk();
              };
              grid.appendChild(d);
            });
            renderPerk();

            var ws=null, myName='', steer=0, drift=false, lastSentSteer=9, lastSentDrift=false;
            function send(o){if(ws&&ws.readyState===1) ws.send(JSON.stringify(o));}
            function vib(p){if(navigator.vibrate) navigator.vibrate(p);}
            function emote(e){send({type:'emote',emoji:e}); vib(15);}
            function pickTrack(idx){send({type:'track',index:idx}); vib(15);}

            function pushControl(force){
              if(!force && Math.abs(steer-lastSentSteer)<0.05 && drift===lastSentDrift) return;
              lastSentSteer=steer; lastSentDrift=drift;
              send({type:'ctrl',steer:steer,drift:drift});
            }

            function joinRace(){
              myName=(document.getElementById('nick').value||'').trim()||avatars[selAv][0];
              localStorage.setItem('pptv_kart_nick',myName);
              document.getElementById('joinView').style.display='none';
              document.getElementById('raceView').style.display='flex';
              document.getElementById('myAvImg').src='/avatar/'+selAv+'.jpg';
              document.getElementById('myNameTxt').innerText=myName;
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
                    document.getElementById('speedTxt').innerText=(m.speedKmh||0)+' km/h'+(m.boosting?' 🔥氮气中!':' · 自动加速');
                    var rb=document.getElementById('rankBadge');
                    rb.innerText='第 '+(m.rank||1)+' 名';
                    rb.className=(m.rank===1)?'badge rank1':'badge';
                    document.getElementById('lapBadge').innerText=m.phase==='LOBBY'?'准备大厅':(m.phase==='PODIUM'?'已完赛':('第 '+m.lap+'/'+m.laps+' 圈'));
                    document.getElementById('lobbyPanel').className=(m.phase==='LOBBY'||m.phase==='PODIUM')?'':'hidden';
                    document.getElementById('botBtn').innerText=m.fillBots?'🤖 陪跑AI:开':'🤖 陪跑AI:关';
                    document.querySelectorAll('.trk').forEach(function(el,idx){el.className='trk'+(idx===m.trackIndex?' on':'');});
                    var ib=document.getElementById('btnItem');
                    if(m.itemEmoji){
                      ib.className='item-btn ready';
                      ib.innerHTML='<span style="font-size:30px;">'+m.itemEmoji+'</span><span>点我发射【'+m.itemLabel+'】!</span>';
                    } else {
                      ib.className='item-btn';
                      ib.innerHTML='🎁 撞击赛道问号箱<small style="font-size:11px;margin-top:3px;">获取导弹 / 香蕉 / 护盾 / 氮气</small>';
                    }
                  } else if(m.type==='haptic'){
                    if(m.kind==='BOOST') vib([25,20,45]);
                    else if(m.kind==='HIT') vib([80,40,80]);
                    else if(m.kind==='ITEM') vib(30);
                    else if(m.kind==='GO') vib([40,30,90]);
                    else vib(20);
                  }
                }catch(e){}
              };
              ws.onclose=function(){setTimeout(connectWs,1200);};
            }

            // 丝滑多点触控转向区：左右任意滑动或点按左右大键，绝不丢失手指
            var steerZone=document.getElementById('steerZone');
            var btnL=document.getElementById('btnLeft');
            var btnR=document.getElementById('btnRight');
            var steerTouchId=null;
            function updateSteerFromX(clientX){
              var r=steerZone.getBoundingClientRect();
              var norm=((clientX-r.left)/r.width)*2-1; // -1..1
              if(Math.abs(norm)<0.12) steer=0;
              else steer=Math.max(-1,Math.min(1,norm*1.35));
              btnL.className='steer-btn'+(steer<-0.15?' act':'');
              btnR.className='steer-btn'+(steer>0.15?' act':'');
              pushControl(false);
            }
            steerZone.addEventListener('touchstart',function(e){
              e.preventDefault();
              var t=e.changedTouches[0];
              steerTouchId=t.identifier;
              updateSteerFromX(t.clientX);
            },{passive:false});
            steerZone.addEventListener('touchmove',function(e){
              e.preventDefault();
              for(var i=0;i<e.touches.length;i++){
                if(e.touches[i].identifier===steerTouchId){
                  updateSteerFromX(e.touches[i].clientX);
                  break;
                }
              }
            },{passive:false});
            function clearSteer(e){
              for(var i=0;i<e.changedTouches.length;i++){
                if(e.changedTouches[i].identifier===steerTouchId){
                  steerTouchId=null; steer=0;
                  btnL.className='steer-btn'; btnR.className='steer-btn';
                  pushControl(true);
                  break;
                }
              }
            }
            steerZone.addEventListener('touchend',clearSteer,{passive:false});
            steerZone.addEventListener('touchcancel',clearSteer,{passive:false});

            // 漂移/氮气键
            var btnDrift=document.getElementById('btnDrift');
            btnDrift.addEventListener('touchstart',function(e){
              e.preventDefault(); drift=true; btnDrift.className='drift-btn act'; vib(14); pushControl(true);
            },{passive:false});
            function endDrift(e){
              e.preventDefault(); drift=false; btnDrift.className='drift-btn'; pushControl(true);
            }
            btnDrift.addEventListener('touchend',endDrift,{passive:false});
            btnDrift.addEventListener('touchcancel',endDrift,{passive:false});

            // 道具一键发射
            var btnItem=document.getElementById('btnItem');
            btnItem.addEventListener('touchstart',function(e){
              e.preventDefault(); send({type:'item'}); vib(28);
            },{passive:false});

            // 电脑测试键盘兼容
            window.addEventListener('keydown',function(e){
              if(e.key==='ArrowLeft'||e.key==='a'){steer=-1;btnL.className='steer-btn act';pushControl(true);}
              if(e.key==='ArrowRight'||e.key==='d'){steer=1;btnR.className='steer-btn act';pushControl(true);}
              if(e.key===' '){drift=true;btnDrift.className='drift-btn act';pushControl(true);}
              if(e.key==='e'||e.key==='Enter'){send({type:'item'});}
            });
            window.addEventListener('keyup',function(e){
              if(e.key==='ArrowLeft'||e.key==='a'||e.key==='ArrowRight'||e.key==='d'){steer=0;btnL.className='steer-btn';btnR.className='steer-btn';pushControl(true);}
              if(e.key===' '){drift=false;btnDrift.className='drift-btn';pushControl(true);}
            });
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        const val DEFAULT_PORT = 19528
    }
}
