package com.xcgcode.pptv.archery

import android.os.Build
import android.util.Base64
import com.xcgcode.pptv.debug.DebugLanServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * 4K 客厅神射手局域网服务器：
 * 1) HTTP + RFC 6455 WebSocket（默认端口 19529）：同时服务「手机 pp-tv 原生 100Hz 陀螺仪手柄」和「微信扫码免装网页版」；
 * 2) UDP 局域网自动发现信标（端口 19530）：电视打开神射手即广播本机 IP，家里安卓手机打开 App 0.5 秒自动搜到一键直连，无需手输 IP 也不用相机权限！
 */
class ArcheryLanServer(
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
    private var beaconJob: Job? = null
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
        startUdpBeacon(ip, socket.localPort)
        ip to socket.localPort
    }

    fun stop() {
        beaconJob?.cancel()
        beaconJob = null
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

    private fun startUdpBeacon(ip: String, port: Int) {
        beaconJob?.cancel()
        beaconJob = scope.launch(Dispatchers.IO) {
            val payload = JSONObject().apply {
                put("app", BEACON_MAGIC)
                put("ip", ip)
                put("port", port)
                put("device", Build.MODEL.orEmpty().ifBlank { "客厅电视" })
            }.toString().toByteArray(Charsets.UTF_8)

            val targets = buildList {
                runCatching { add(InetAddress.getByName("255.255.255.255")) }
                val parts = ip.split(".")
                if (parts.size == 4) {
                    runCatching { add(InetAddress.getByName("${parts[0]}.${parts[1]}.${parts[2]}.255")) }
                }
            }.distinct()

            var udp: DatagramSocket? = null
            try {
                udp = DatagramSocket().apply { broadcast = true }
                while (isActive) {
                    for (addr in targets) {
                        runCatching {
                            udp.send(DatagramPacket(payload, payload.size, addr, BEACON_PORT))
                        }
                    }
                    delay(700L)
                }
            } catch (_: Exception) {
            } finally {
                runCatching { udp?.close() }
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
                else -> Triple(buildWeChatArcheryHtml().toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", "no-store")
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
     * 微信扫码免装网页版弓箭手柄：
     * - 仅一个超大发光蓄力按钮（按住拉弓、松手放箭），极简清爽、无起哄干扰；
     * - 自动检测陀螺仪：浏览器放行则物理晃动手机瞄准；若微信 HTTP 拦截陀螺仪，则自动无缝支持「按住大按钮微微滑动拇指同步调准星 + 蓄力 + 松手放箭」！
     */
    private fun buildWeChatArcheryHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>皮皮客厅神射手 · 单键弓箭</title>
          <style>
            *{box-sizing:border-box;-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;}
            html,body{margin:0;padding:0;height:100%;overflow:hidden;background:radial-gradient(circle at top,#1c1638,#090d1a);color:#fff7ed;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;}
            .page{height:100%;padding:16px;display:flex;flex-direction:column;gap:12px;max-width:520px;margin:0 auto;}
            .join-scroll{overflow-y:auto;height:100%;}
            .title{text-align:center;font-size:22px;font-weight:900;background:linear-gradient(90deg,#fde047,#fb923c,#f472b6);-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
            .sub{text-align:center;font-size:12px;color:#cbd5e1;margin-top:-6px;}
            input[type=text]{width:100%;padding:12px 14px;border-radius:12px;border:1.5px solid #334155;background:#111827;color:#fff;font-size:16px;outline:none;}
            .av-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;}
            .av{padding:6px 4px;border-radius:14px;background:#151c2f;border:2px solid #26314a;text-align:center;}
            .av.sel{border-color:#fbbf24;background:#2b1b3e;box-shadow:0 0 12px rgba(251,191,36,.35);}
            .av img{width:54px;height:54px;border-radius:12px;object-fit:cover;display:block;margin:0 auto 4px;}
            .av b{display:block;font-size:12px;color:#fff;}
            .btn-gold{width:100%;padding:15px;border-radius:16px;border:none;font-size:17px;font-weight:900;background:linear-gradient(90deg,#f59e0b,#ea580c,#e11d48);color:#fff;}
            .top-bar{display:flex;justify-content:space-between;align-items:center;background:#141a2e;border:1px solid #334155;border-radius:14px;padding:10px 12px;}
            .me{display:flex;align-items:center;gap:10px;}
            .me img{width:40px;height:40px;border-radius:10px;object-fit:cover;border:2px solid #fbbf24;}
            .score{font-size:20px;font-weight:900;color:#fde047;text-align:right;}
            .tools{display:flex;gap:8px;align-items:center;}
            .pill{flex:1;padding:8px 6px;border-radius:10px;background:#1e293b;border:1.5px solid #334155;color:#cbd5e1;font-size:12px;font-weight:700;text-align:center;}
            .pill.on{border-color:#fbbf24;background:#451a03;color:#fde68a;}
            .bow-zone{flex:1;position:relative;border-radius:28px;border:3px solid #f59e0b;background:radial-gradient(circle at center,#3b1d52,#13162b);display:flex;flex-direction:column;align-items:center;justify-content:center;text-align:center;touch-action:none;overflow:hidden;box-shadow:inset 0 0 40px rgba(245,158,11,.25);}
            .bow-zone.drawing{border-color:#fde047;background:radial-gradient(circle at center,#78350f,#1e1430);box-shadow:inset 0 0 60px rgba(253,224,71,.45);}
            .bow-zone.tremor{border-color:#fb7185;background:radial-gradient(circle at center,#881337,#1e1430);}
            .bow-zone.waiting{border-color:#334155;background:#111728;opacity:.85;}
            .power-fill{position:absolute;left:0;right:0;bottom:0;height:0%;background:linear-gradient(to top,rgba(245,158,11,.5),rgba(253,224,71,.2));pointer-events:none;transition:height .05s linear;}
            .bow-icon{font-size:66px;position:relative;z-index:2;}
            .bow-main{font-size:24px;font-weight:900;color:#fffbeb;margin-top:8px;position:relative;z-index:2;}
            .bow-hint{font-size:13px;color:#fde68a;margin-top:8px;padding:0 18px;line-height:1.5;position:relative;z-index:2;}
            .mode-tag{font-size:11px;color:#7dd3fc;text-align:center;}
            .hidden{display:none!important;}
          </style>
        </head>
        <body>
          <div id="joinView" class="page join-scroll">
            <div class="title">🏹 4K 客厅神射手</div>
            <div class="sub">电视看靶场 · 手机单键按住蓄力松手放箭</div>
            <input type="text" id="nick" maxlength="8" placeholder="输入射手昵称（如：爸爸 / 妈妈 / 小皮）" />
            <div class="av-grid" id="avGrid"></div>
            <button class="btn-gold" onclick="joinGame()">🎯 加入射箭赛场</button>
          </div>

          <div id="playView" class="page hidden">
            <div class="top-bar">
              <div class="me">
                <img id="meImg" src="/avatar/0.jpg" />
                <div>
                  <div id="meName" style="font-weight:800;font-size:15px;">射手</div>
                  <div id="roundTxt" style="font-size:11px;color:#7dd3fc;">准备大厅</div>
                </div>
              </div>
              <div>
                <div id="scoreTxt" class="score">0.0 分</div>
                <div id="rankTxt" style="font-size:11px;color:#cbd5e1;text-align:right;">第 1 名</div>
              </div>
            </div>

            <div class="tools">
              <div class="pill" id="s0" onclick="setSens(0)">稳手</div>
              <div class="pill on" id="s1" onclick="setSens(1)">标准</div>
              <div class="pill" id="s2" onclick="setSens(2)">敏锐</div>
              <div class="pill" style="border-color:#38bdf8;color:#7dd3fc;" onclick="recenter()">🎯回正</div>
            </div>

            <div id="lobbyStartWrap" class="hidden">
              <button class="btn-gold" onclick="send({type:'start'})">🚀 立刻开始 4 轮射箭大赛！</button>
            </div>

            <div id="bowZone" class="bow-zone waiting">
              <div id="powerFill" class="power-fill"></div>
              <div id="bowIcon" class="bow-icon">🏹</div>
              <div id="bowMain" class="bow-main">等待开赛</div>
              <div id="bowHint" class="bow-hint">人齐后点上方开始按钮即可开射</div>
            </div>

            <div id="modeTag" class="mode-tag">正在检测体感传感器...</div>
          </div>

          <script>
            var avatars=['桃桃','绯凛','阿驰','小满','雷欧','陆枫','琉璃','皮皮'];
            var selAv=parseInt(localStorage.getItem('pptv_ar_av')||Math.floor(Math.random()*avatars.length),10);
            if(isNaN(selAv)||selAv<0||selAv>=avatars.length) selAv=0;
            var pid=localStorage.getItem('pptv_ar_pid')||('a_'+Math.random().toString(36).slice(2,8));
            localStorage.setItem('pptv_ar_pid',pid);
            document.getElementById('nick').value=localStorage.getItem('pptv_ar_nick')||'';

            var grid=document.getElementById('avGrid');
            avatars.forEach(function(nm,i){
              var d=document.createElement('div');
              d.className='av'+(i===selAv?' sel':'');
              d.innerHTML='<img src="/avatar/'+i+'.jpg" /><b>'+nm+'</b>';
              d.onclick=function(){
                selAv=i; localStorage.setItem('pptv_ar_av',i);
                document.querySelectorAll('.av').forEach(function(el,idx){el.className='av'+(idx===i?' sel':'');});
              };
              grid.appendChild(d);
            });

            var ws=null, myName='', latest=null;
            var sensIdx=1, sensScale=[0.72,1.0,1.42];
            var hasGyro=false, baseAlpha=null, baseBeta=null, aimX=0, aimY=0;
            var drawing=false, touchId=null, lastTx=0, lastTy=0, lastAimSend=0;

            function send(o){if(ws&&ws.readyState===1) ws.send(JSON.stringify(o));}
            function vib(p){if(navigator.vibrate) navigator.vibrate(p);}
            function clamp(v,lo,hi){return Math.max(lo,Math.min(hi,v));}

            function setSens(i){
              sensIdx=i;
              [0,1,2].forEach(function(k){document.getElementById('s'+k).className='pill'+(k===i?' on':'');});
            }

            function recenter(){
              baseAlpha=null; baseBeta=null;
              aimX=0; aimY=0;
              send({type:'aim',x:0,y:0});
              vib(20);
            }

            function joinGame(){
              myName=(document.getElementById('nick').value||'').trim()||avatars[selAv];
              localStorage.setItem('pptv_ar_nick',myName);
              document.getElementById('joinView').className='page join-scroll hidden';
              document.getElementById('playView').className='page';
              document.getElementById('meImg').src='/avatar/'+selAv+'.jpg';
              document.getElementById('meName').innerText=myName;
              initGyroProbe();
              connectWs();
            }

            function initGyroProbe(){
              function onOri(e){
                if(e.alpha===null && e.beta===null) return;
                if(!hasGyro){
                  hasGyro=true;
                  document.getElementById('modeTag').innerText='✅ 网页陀螺仪已就绪：晃动手机瞄准，按住大按钮蓄力松手放箭';
                }
                if(baseAlpha===null){ baseAlpha=e.alpha||0; baseBeta=e.beta||0; }
                var da=(((e.alpha||0)-baseAlpha+540)%360)-180;
                var db=(e.beta||0)-baseBeta;
                var s=sensScale[sensIdx];
                aimX=clamp((-da/22)*s,-1,1);
                aimY=clamp((-db/20)*s,-1,1);
                pushAim();
              }
              if(typeof DeviceOrientationEvent!=='undefined' && typeof DeviceOrientationEvent.requestPermission==='function'){
                DeviceOrientationEvent.requestPermission().then(function(r){
                  if(r==='granted') window.addEventListener('deviceorientation',onOri);
                }).catch(function(){});
              } else {
                window.addEventListener('deviceorientation',onOri);
              }
              setTimeout(function(){
                if(!hasGyro){
                  document.getElementById('modeTag').innerText='💡 微信HTTP已自动切至「单键微滑瞄准」：按住大按钮轻移拇指调准星、松手放箭（用手机 pp-tv App 可享原生真陀螺仪）';
                }
              },750);
            }

            function pushAim(){
              if(!latest||!latest.isMyTurn||latest.phase!=='AIMING') return;
              var now=Date.now();
              if(now-lastAimSend<22) return;
              lastAimSend=now;
              send({type:'aim',x:+aimX.toFixed(3),y:+aimY.toFixed(3)});
            }

            var zone=document.getElementById('bowZone');
            zone.addEventListener('touchstart',function(ev){
              ev.preventDefault();
              if(!latest||!latest.isMyTurn||latest.phase!=='AIMING') return;
              var t=ev.changedTouches[0];
              touchId=t.identifier;
              lastTx=t.clientX; lastTy=t.clientY;
              drawing=true;
              vib(28);
              send({type:'draw_start'});
            },{passive:false});

            zone.addEventListener('touchmove',function(ev){
              ev.preventDefault();
              if(!drawing||hasGyro) return;
              for(var i=0;i<ev.changedTouches.length;i++){
                var t=ev.changedTouches[i];
                if(t.identifier===touchId){
                  var dx=t.clientX-lastTx, dy=t.clientY-lastTy;
                  lastTx=t.clientX; lastTy=t.clientY;
                  var s=sensScale[sensIdx]*0.0055;
                  aimX=clamp(aimX+dx*s,-1,1);
                  aimY=clamp(aimY+dy*s,-1,1);
                  pushAim();
                }
              }
            },{passive:false});

            function endDraw(ev){
              if(!drawing) return;
              ev.preventDefault();
              drawing=false; touchId=null;
              vib([45,25,30]);
              send({type:'shoot',x:+aimX.toFixed(3),y:+aimY.toFixed(3)});
            }
            zone.addEventListener('touchend',endDraw,{passive:false});
            zone.addEventListener('touchcancel',endDraw,{passive:false});

            function render(m){
              latest=m;
              document.getElementById('scoreTxt').innerText=(m.score||0).toFixed(1)+' 分';
              document.getElementById('rankTxt').innerText='第 '+(m.rank||1)+' 名';
              document.getElementById('roundTxt').innerText=m.roundTitle||'准备大厅';
              var showStart=(m.phase==='LOBBY'||m.phase==='PODIUM');
              document.getElementById('lobbyStartWrap').className=showStart?'':'hidden';

              var fill=document.getElementById('powerFill');
              var icon=document.getElementById('bowIcon');
              var main=document.getElementById('bowMain');
              var hint=document.getElementById('bowHint');

              if(m.phase==='LOBBY'){
                zone.className='bow-zone waiting'; fill.style.height='0%';
                icon.innerText='🏹'; main.innerText='已就位！'; hint.innerText='抬头看电视，大家入座后点上方按钮开赛';
              } else if(m.phase==='PODIUM'){
                zone.className='bow-zone waiting'; fill.style.height='0%';
                icon.innerText='🏆'; main.innerText='比赛结束！'; hint.innerText='抬头看客厅箭神颁奖台，点上方可再来一局';
              } else if(m.isMyTurn && m.phase==='AIMING'){
                var pct=Math.round((m.charge||0)*100);
                fill.style.height=pct+'%';
                if(m.tremor>0.25){
                  zone.className='bow-zone tremor';
                  icon.innerText='🔥'; main.innerText='手在抖了！快松手！'; hint.innerText='蓄力 '+pct+'% · 立刻松开手指放箭！';
                } else if(m.drawing){
                  zone.className='bow-zone drawing';
                  icon.innerText='🏹'; main.innerText='蓄力中 '+pct+'%'; hint.innerText=pct>=70?'✨ 进入黄金满弦区，松手放箭！':'继续按住拉满弓弦...';
                } else {
                  zone.className='bow-zone';
                  icon.innerText='🎯'; main.innerText='按住蓄力 · 松手放箭';
                  hint.innerText=(hasGyro?'晃动手机瞄准电视靶心':'按住此区域微移拇指瞄准')+'（第 '+m.arrowIdx+'/'+m.arrowsTotal+' 箭 · 剩 '+m.turnSec+'s）';
                }
              } else if(m.isMyTurn && (m.phase==='FLIGHT'||m.phase==='IMPACT')){
                zone.className='bow-zone waiting'; fill.style.height='0%';
                icon.innerText='✨'; main.innerText=m.lastLabel||'箭矢飞驰中！'; hint.innerText='快抬头看电视慢镜头特写！';
              } else {
                zone.className='bow-zone waiting'; fill.style.height='0%';
                icon.innerText='👀'; main.innerText='观看 '+(m.activeName||'对手')+' 射箭'; hint.innerText='抬头看 4K 电视大屏，马上轮到你上场';
              }
            }

            function connectWs(){
              var proto=location.protocol==='https:'?'wss://':'ws://';
              ws=new WebSocket(proto+location.host+'/ws');
              ws.onopen=function(){send({type:'join',id:pid,name:myName,avatar:selAv,nativeGyro:false});};
              ws.onmessage=function(ev){
                try{
                  var m=JSON.parse(ev.data);
                  if(m.type==='state') render(m);
                  else if(m.type==='haptic'){
                    if(m.kind==='MY_TURN') vib([35,50,70]);
                    else if(m.kind==='BULLSEYE') vib([40,30,40,30,90]);
                    else if(m.kind==='BOMB') vib([120,40,120]);
                    else vib(25);
                  }
                }catch(e){}
              };
              ws.onclose=function(){setTimeout(connectWs,1200);};
            }
          </script>
        </body>
        </html>
    """.trimIndent()

    companion object {
        const val DEFAULT_PORT = 19529
        const val BEACON_PORT = 19530
        const val BEACON_MAGIC = "pptv_archery_v1"
    }
}
