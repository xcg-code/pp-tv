package com.xcgcode.pptv.richman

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
 * 4K 客厅超级大富翁局域网 HTTP + RFC 6455 WebSocket 服务器（默认端口 19528）：
 * - 微信扫码即开，无需安装 App，安卓/苹果全兼容；
 * - 每个人的手机就是「私密资产管家 + 摇一摇骰子器 + 秘密道具卡手牌库」，电视则是 4K 全景大棋盘！
 */
class RichmanLanServer(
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
                else -> Triple(buildWeChatRichmanHtml().toByteArray(Charsets.UTF_8), "text/html; charset=utf-8", "no-store")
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

    private fun buildWeChatRichmanHtml(): String = """
        <!doctype html>
        <html lang="zh-CN">
        <head>
          <meta charset="utf-8" />
          <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no" />
          <title>皮皮客厅大富翁 · 私人管家</title>
          <style>
            *{box-sizing:border-box;-webkit-user-select:none;user-select:none;}
            html,body{margin:0;padding:0;min-height:100%;background:radial-gradient(circle at top,#25163a,#0c0f1d);color:#fff7ed;font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;}
            .page{padding:16px;display:flex;flex-direction:column;gap:12px;max-width:520px;margin:0 auto;}
            .title{text-align:center;font-size:22px;font-weight:900;background:linear-gradient(90deg,#fde047,#f59e0b,#fb7185);-webkit-background-clip:text;-webkit-text-fill-color:transparent;}
            .sub{text-align:center;font-size:12px;color:#cbd5e1;margin-top:-6px;}
            input[type=text]{width:100%;padding:12px 14px;border-radius:12px;border:1.5px solid #334155;background:#111827;color:#fff;font-size:16px;outline:none;}
            input[type=text]:focus{border-color:#fbbf24;}
            .av-grid{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;}
            .av{padding:6px 4px;border-radius:14px;background:#151c2f;border:2px solid #26314a;text-align:center;}
            .av.sel{border-color:#fbbf24;background:#2b1b3e;box-shadow:0 0 14px rgba(251,191,36,.35);}
            .av img{width:54px;height:54px;border-radius:12px;object-fit:cover;display:block;margin:0 auto 4px;border:1.5px solid rgba(255,255,255,.35);}
            .av b{display:block;font-size:12px;color:#fff;}
            .av span{display:block;font-size:10px;color:#94a3b8;}
            .btn-gold{width:100%;padding:15px;border-radius:16px;border:none;font-size:17px;font-weight:900;background:linear-gradient(90deg,#f59e0b,#ea580c,#e11d48);color:#fff;box-shadow:0 6px 20px rgba(245,158,11,.35);}
            .btn-green{flex:1;padding:15px;border-radius:16px;border:none;font-size:16px;font-weight:900;background:linear-gradient(90deg,#10b981,#059669);color:#fff;}
            .btn-gray{flex:0.7;padding:15px;border-radius:16px;border:1px solid #475569;font-size:15px;font-weight:700;background:#1e293b;color:#cbd5e1;}
            .card-box{background:#151a2e;border:1px solid #334155;border-radius:16px;padding:12px;}
            .hud{display:flex;justify-content:space-between;align-items:center;gap:10px;}
            .me{display:flex;align-items:center;gap:10px;}
            .me img{width:44px;height:44px;border-radius:12px;object-fit:cover;border:2px solid #fbbf24;}
            .cash{font-size:20px;font-weight:900;color:#fde047;}
            .net{font-size:11px;color:#7dd3fc;}
            .pill-row{display:flex;gap:8px;flex-wrap:wrap;}
            .pill{flex:1;padding:9px 6px;border-radius:11px;background:#1e293b;border:1.5px solid #334155;color:#e2e8f0;font-size:12px;font-weight:700;text-align:center;}
            .pill.on{border-color:#fbbf24;background:#451a03;color:#fde68a;}
            .dice-btn{width:100%;padding:28px 14px;border-radius:24px;border:3px solid #fde047;background:radial-gradient(circle at center,#b45309,#451a03);color:#fffbeb;font-size:24px;font-weight:900;text-align:center;box-shadow:0 0 28px rgba(251,191,36,.4);}
            .dice-btn small{display:block;font-size:12px;color:#fde68a;margin-top:6px;font-weight:500;}
            .wait-box{padding:24px 16px;border-radius:20px;background:#121728;border:1.5px dashed #334155;text-align:center;}
            .hand-grid{display:grid;grid-template-columns:repeat(2,1fr);gap:8px;margin-top:8px;}
            .item-card{padding:10px;border-radius:14px;background:linear-gradient(135deg,#251942,#161b33);border:1.5px solid #8b5cf6;text-align:left;}
            .item-card.disabled{opacity:.45;border-color:#334155;}
            .item-card b{font-size:14px;color:#fff;display:block;}
            .item-card span{font-size:11px;color:#cbd5e1;display:block;margin-top:3px;line-height:1.35;}
            .modal-panel{background:#1b1330;border:2px solid #f472b6;border-radius:16px;padding:12px;display:flex;flex-direction:column;gap:8px;}
            .choice-grid{display:grid;grid-template-columns:repeat(3,1fr);gap:8px;}
            .choice-btn{padding:11px 6px;border-radius:11px;border:1px solid #6366f1;background:#1e1b4b;color:#fff;font-size:13px;font-weight:700;text-align:center;}
            .props-list{display:flex;flex-wrap:wrap;gap:6px;margin-top:6px;}
            .prop-tag{padding:4px 8px;border-radius:8px;background:#1e293b;border:1px solid #475569;font-size:11px;color:#e2e8f0;}
            .emotes{display:flex;gap:6px;}
            .em{flex:1;padding:9px 2px;border-radius:12px;background:#1a152e;border:1px solid #3b2d56;text-align:center;font-size:12px;color:#fde68a;font-weight:700;}
            .hidden{display:none!important;}
          </style>
        </head>
        <body>
          <div id="joinView" class="page">
            <div class="title">🏛️ 皮皮客厅超级大富翁</div>
            <div class="sub">电视当 4K 大棋盘 · 手机当私人资产管家 & 暗器道具包</div>
            <input type="text" id="nick" maxlength="8" placeholder="输入你的大富翁昵称（如：爸爸 / 妈妈 / 小皮）" />
            <div class="av-grid" id="avGrid"></div>
            <div id="quoteBox" class="card-box" style="text-align:center;font-size:12px;color:#fde68a;"></div>
            <button class="btn-gold" onclick="joinGame()">🎲 微信扫码入座 · 进客厅大棋盘</button>
          </div>

          <div id="playView" class="page hidden">
            <div class="card-box hud">
              <div class="me">
                <img id="meImg" src="/avatar/0.jpg" />
                <div>
                  <div id="meName" style="font-weight:800;font-size:15px;">大富翁</div>
                  <div id="roundTxt" class="net">准备大厅</div>
                </div>
              </div>
              <div style="text-align:right;">
                <div id="cashTxt" class="cash">¥15,000</div>
                <div id="netTxt" class="net">总资产 ¥15,000 · 第1名</div>
              </div>
            </div>

            <!-- 大厅/结算配置面板 -->
            <div id="lobbyBox" class="card-box" style="display:flex;flex-direction:column;gap:10px;">
              <div style="font-size:13px;font-weight:700;color:#fde68a;">🗺️ 选择 4K 棋盘地图</div>
              <div class="pill-row">
                <div class="pill on" id="map0" onclick="send({type:'map',index:0})">🏮 杭州·江南大富翁</div>
                <div class="pill" id="map1" onclick="send({type:'map',index:1})">🌍 环球名城大富翁</div>
              </div>
              <div style="font-size:13px;font-weight:700;color:#fde68a;">⏱️ 赛制回合数</div>
              <div class="pill-row">
                <div class="pill" id="rd12" onclick="send({type:'rounds',value:12})">12轮速战</div>
                <div class="pill on" id="rd15" onclick="send({type:'rounds',value:15})">15轮欢乐</div>
                <div class="pill" id="rd20" onclick="send({type:'rounds',value:20})">20轮经典</div>
              </div>
              <button class="btn-gold" onclick="send({type:'start'})">🚀 立刻发牌开局！</button>
            </div>

            <!-- 动态主操作舞台：轮到你摇骰子 / 买房升级 / 机场传送 / 围观他人 -->
            <div id="stageArea"></div>

            <!-- 道具卡子选择器（选对手 / 选步数 / 选路障格） -->
            <div id="cardModal" class="modal-panel hidden"></div>

            <!-- 我的私密道具手牌 -->
            <div id="handSection" class="card-box hidden">
              <div style="display:flex;justify-content:space-between;align-items:center;">
                <b style="font-size:14px;color:#e9d5ff;">🎴 我的秘密道具卡（轮到你摇骰子前可用 1 张）</b>
                <span id="shieldBadge" style="font-size:11px;color:#34d399;font-weight:700;"></span>
              </div>
              <div id="handGrid" class="hand-grid"></div>
            </div>

            <!-- 我的名下房产一览 -->
            <div id="propsSection" class="card-box hidden">
              <b style="font-size:13px;color:#fde68a;">🏙️ 我名下的黄金地产</b>
              <div id="propsList" class="props-list"></div>
            </div>

            <!-- 客厅实时吐槽互动栏 -->
            <div class="emotes">
              <div class="em" onclick="emote('😂破产吧')">😂破产吧</div>
              <div class="em" onclick="emote('💸快交租')">💸快交租</div>
              <div class="em" onclick="emote('🔥大气!')">🔥大气</div>
              <div class="em" onclick="emote('😱别踩我')">😱别踩我</div>
              <div class="em" onclick="emote('👏666')">👏666</div>
            </div>
          </div>

          <script>
            var avatars=[
              ['桃桃','西湖名媛','整条街都是我的啦~'],
              ['绯凛','地产女皇','路过请自觉扫码交租。'],
              ['阿驰','投资新贵','这波抄底，血赚！'],
              ['小满','锦鲤少女','运气爆棚，又是大红包✨'],
              ['雷欧','金融巨鳄','钞能力解决一切问题！'],
              ['陆枫','江南绅士','稳扎稳打，笑到最后。'],
              ['琉璃','鎏金千金','买下整座城送给自己👑'],
              ['皮皮','旺财锦鲤','汪呜！本汪才是客厅首富！']
            ];
            var selAv=parseInt(localStorage.getItem('pptv_rm_av')||Math.floor(Math.random()*avatars.length),10);
            if(isNaN(selAv)||selAv<0||selAv>=avatars.length) selAv=0;
            var pid=localStorage.getItem('pptv_rm_pid')||('r_'+Math.random().toString(36).slice(2,8));
            localStorage.setItem('pptv_rm_pid',pid);
            document.getElementById('nick').value=localStorage.getItem('pptv_rm_nick')||'';

            function updateQuote(){
              var a=avatars[selAv];
              document.getElementById('quoteBox').innerHTML='<b style="color:#fff;font-size:14px;">'+a[0]+' · 「'+a[1]+'」</b><br/>“'+a[2]+'”';
            }
            var grid=document.getElementById('avGrid');
            avatars.forEach(function(a,i){
              var d=document.createElement('div');
              d.className='av'+(i===selAv?' sel':'');
              d.innerHTML='<img src="/avatar/'+i+'.jpg" /><b>'+a[0]+'</b><span>'+a[1]+'</span>';
              d.onclick=function(){
                selAv=i; localStorage.setItem('pptv_rm_av',i);
                document.querySelectorAll('.av').forEach(function(el,idx){el.className='av'+(idx===i?' sel':'');});
                updateQuote();
              };
              grid.appendChild(d);
            });
            updateQuote();

            var ws=null, myName='', latestState=null, lastShakeMs=0;
            var lastStageKey='', lastHandKey='', lastPropsKey='';
            function send(o){if(ws&&ws.readyState===1) ws.send(JSON.stringify(o));}
            function vib(p){if(navigator.vibrate) navigator.vibrate(p);}
            function emote(e){send({type:'emote',emoji:e}); vib(18);}

            function joinGame(){
              myName=(document.getElementById('nick').value||'').trim()||avatars[selAv][0];
              localStorage.setItem('pptv_rm_nick',myName);
              document.getElementById('joinView').className='page hidden';
              document.getElementById('playView').className='page';
              document.getElementById('meImg').src='/avatar/'+selAv+'.jpg';
              document.getElementById('meName').innerText=myName;
              connectWs();
            }

            // 支持真·摇晃手机掷骰子（浏览器受限时直接点大按钮同样顺畅！）
            window.addEventListener('devicemotion',function(e){
              if(!latestState||!latestState.isMyTurn||latestState.subPhase!=='WAIT_ROLL') return;
              var acc=e.accelerationIncludingGravity||e.acceleration;
              if(!acc) return;
              var mag=Math.hypot(acc.x||0,acc.y||0,acc.z||0);
              var now=Date.now();
              if(mag>22 && now-lastShakeMs>1500){
                lastShakeMs=now;
                triggerRoll();
              }
            });

            function triggerRoll(){
              closeCardModal();
              vib([30,30,50]);
              send({type:'roll'});
            }

            function closeCardModal(){
              var m=document.getElementById('cardModal');
              m.className='modal-panel hidden';
              m.innerHTML='';
            }

            function onTapCard(cardIdx){
              if(!latestState||!latestState.isMyTurn||latestState.subPhase!=='WAIT_ROLL'||latestState.usedCard) return;
              var c=(latestState.cards||[])[cardIdx];
              if(!c) return;
              if(!c.needsTarget && !c.needsDice && !c.needsTile){
                vib(35);
                send({type:'card',cardIndex:cardIdx,param:''});
                return;
              }
              var m=document.getElementById('cardModal');
              var html='<div style="display:flex;justify-content:space-between;align-items:center;"><b>'+c.emoji+' 使用【'+c.label+'】</b><button class="btn-gray" style="flex:0;padding:6px 10px;font-size:12px;" onclick="closeCardModal()">取消</button></div>';
              if(c.needsDice){
                html+='<div style="font-size:12px;color:#fde68a;">选择本回合你想精准走几步：</div><div class="choice-grid">';
                for(var n=1;n<=6;n++){
                  html+='<div class="choice-btn" onclick="castCard('+cardIdx+',\''+n+'\')">🎲 '+n+' 步</div>';
                }
                html+='</div>';
              } else if(c.needsTarget){
                html+='<div style="font-size:12px;color:#fda4af;">选择你要偷袭的目标对手：</div><div class="choice-grid" style="grid-template-columns:repeat(2,1fr);">';
                (latestState.rivals||[]).forEach(function(rv){
                  html+='<div class="choice-btn" onclick="castCard('+cardIdx+',\''+rv.id+'\')">'+rv.name+'<br/><span style="font-size:11px;color:#fde68a;">现金 ¥'+rv.cash+'</span></div>';
                });
                html+='</div>';
              } else if(c.needsTile){
                html+='<div style="font-size:12px;color:#fde68a;">选择要把路障放在哪一格：</div><div class="choice-grid" style="grid-template-columns:repeat(2,1fr);">';
                (latestState.aheadTiles||[]).forEach(function(tl){
                  html+='<div class="choice-btn" onclick="castCard('+cardIdx+',\''+tl.index+'\')">🚧 '+tl.name+'</div>';
                });
                html+='</div>';
              }
              m.innerHTML=html;
              m.className='modal-panel';
            }

            function castCard(cardIdx, param){
              closeCardModal();
              vib([40,30,60]);
              send({type:'card',cardIndex:cardIdx,param:String(param)});
            }

            function renderState(m){
              latestState=m;
              document.getElementById('cashTxt').innerText='¥'+(m.cash||0).toLocaleString();
              document.getElementById('netTxt').innerText='总资产 ¥'+(m.netWorth||0).toLocaleString()+' · 第'+(m.rank||1)+'名';
              document.getElementById('roundTxt').innerText=m.phase==='LOBBY'?'准备大厅 · 等待开局':(m.phase==='PODIUM'?'本局已结束':('第 '+m.round+'/'+m.maxRounds+' 轮'));

              var showLobby=(m.phase==='LOBBY'||m.phase==='PODIUM');
              document.getElementById('lobbyBox').className=showLobby?'card-box':'card-box hidden';
              document.getElementById('map0').className='pill'+(m.mapIndex===0?' on':'');
              document.getElementById('map1').className='pill'+(m.mapIndex===1?' on':'');
              [12,15,20].forEach(function(v){
                var el=document.getElementById('rd'+v);
                if(el) el.className='pill'+(m.maxRounds===v?' on':'');
              });

              var stage=document.getElementById('stageArea');
              var pKey=m.prompt?(m.prompt.tileName+'|'+m.prompt.cost+'|'+m.prompt.nextLevel+'|'+(m.cash>=m.prompt.cost)):'';
              var tKey=(m.teleportTargets||[]).map(function(tl){return tl.index;}).join(',');
              var stageKey=[m.phase,m.subPhase,m.isMyTurn,m.bankrupt,m.spectator,m.activeName,pKey,tKey].join('#');
              if(stageKey!==lastStageKey){
                lastStageKey=stageKey;
                if(m.phase==='LOBBY'){
                  stage.innerHTML='<div class="wait-box"><div style="font-size:28px;">🎉</div><b style="font-size:16px;">已入座客厅大棋盘！</b><div style="font-size:12px;color:#94a3b8;margin-top:6px;">等大家扫码入座后，点上方「立刻发牌开局」即可开玩</div></div>';
                } else if(m.phase==='PODIUM'){
                  stage.innerHTML='<div class="wait-box"><div style="font-size:32px;">🏆</div><b style="font-size:17px;color:#fde047;">抬头看电视领奖台！</b><div style="font-size:12px;color:#cbd5e1;margin-top:6px;">随时可点上方换地图再来一局</div></div>';
                } else if(m.spectator){
                  stage.innerHTML='<div class="wait-box"><div style="font-size:28px;">🍿</div><b style="font-size:16px;color:#7dd3fc;">本局正在激烈进行中</b><div style="font-size:12px;color:#94a3b8;margin-top:6px;">你已预留座位，下一局开盘自动加入！现在可点下方发弹幕吃瓜</div></div>';
                } else if(m.bankrupt){
                  stage.innerHTML='<div class="wait-box"><div style="font-size:30px;">💸</div><b>你已破产清算</b><div style="font-size:12px;color:#94a3b8;margin-top:6px;">可以发下方弹幕给还活着的土豪们捣乱！</div></div>';
                } else if(m.isMyTurn && m.subPhase==='WAIT_ROLL'){
                  stage.innerHTML='<div class="dice-btn" onclick="triggerRoll()">🎲 摇手机 / 点我掷骰子！<small>轮到你的回合（剩 <span id="turnSecTxt">'+m.turnSec+'</span> 秒）· 可先点下方道具卡偷袭对手</small></div>';
                } else if(m.isMyTurn && m.subPhase==='AWAIT_BUY' && m.prompt){
                  var p=m.prompt;
                  var canAfford=(m.cash>=p.cost);
                  var actTitle=p.isUpgrade?('🏗️ 升级【'+p.tileName+'】至 Lv.'+p.nextLevel):('🏠 买下黄金地标【'+p.tileName+'】');
                  stage.innerHTML='<div class="card-box" style="border:2px solid #10b981;background:#0d2622;display:flex;flex-direction:column;gap:10px;">'
                    +'<div style="font-size:18px;font-weight:900;color:#6ee7b7;text-align:center;">'+actTitle+'</div>'
                    +'<div style="font-size:13px;color:#e2e8f0;text-align:center;">花费 <b style="color:#fde047;">¥'+p.cost+'</b> · 升级/购入后过路费飙升至 <b style="color:#fb7185;">¥'+p.nextRent+'</b></div>'
                    +'<div style="display:flex;gap:10px;">'
                    +(canAfford?'<button class="btn-green" onclick="vib(35);send({type:\'buy\',confirm:true})">✅ 买下 / 升级 (¥'+p.cost+')</button>':'<button class="btn-gray" disabled>现金不足 ¥'+p.cost+'</button>')
                    +'<button class="btn-gray" onclick="send({type:\'buy\',confirm:false})">跳过</button>'
                    +'</div></div>';
                } else if(m.isMyTurn && m.subPhase==='AWAIT_TELEPORT'){
                  var tHtml='<div class="card-box" style="border:2px solid #38bdf8;background:#0c2338;"><b style="color:#7dd3fc;font-size:15px;">✈️ 专机起飞！选择你要空降的地标格：</b><div class="choice-grid" style="grid-template-columns:repeat(2,1fr);margin-top:10px;">';
                  (m.teleportTargets||[]).forEach(function(tl){
                    tHtml+='<div class="choice-btn" onclick="vib(35);send({type:\'teleport\',tileIndex:'+tl.index+'})">'+tl.icon+' '+tl.name+'</div>';
                  });
                  tHtml+='</div></div>';
                  stage.innerHTML=tHtml;
                } else if(m.isMyTurn){
                  stage.innerHTML='<div class="wait-box" style="border-color:#fbbf24;"><div style="font-size:28px;">✨</div><b style="color:#fde68a;">快抬头看电视大棋盘！</b><div style="font-size:12px;color:#cbd5e1;margin-top:6px;">正在结算你的骰子与事件...</div></div>';
                } else {
                  stage.innerHTML='<div class="wait-box"><div style="font-size:26px;">👀</div><b style="font-size:16px;">正在围观 '+m.activeName+' 的回合</b><div style="font-size:12px;color:#94a3b8;margin-top:6px;">抬头看电视吃瓜！点下方弹幕按钮实时刷屏</div></div>';
                }
              } else {
                var secEl=document.getElementById('turnSecTxt');
                if(secEl) secEl.innerText=m.turnSec;
              }

              // 手牌区（仅手牌或可用态变化时重绘，避免高频刷新吞掉触屏点击）
              var handSec=document.getElementById('handSection');
              if(m.phase==='PLAYING' && !m.bankrupt && !m.spectator){
                handSec.className='card-box';
                document.getElementById('shieldBadge').innerText=m.freePass?'🛡️ 免单金盾已激活':'';
                var cards=m.cards||[];
                var canUse=(m.isMyTurn && m.subPhase==='WAIT_ROLL' && !m.usedCard);
                var handKey=canUse+'|'+cards.map(function(c){return c.label;}).join(',');
                if(handKey!==lastHandKey){
                  lastHandKey=handKey;
                  if(cards.length===0){
                    document.getElementById('handGrid').innerHTML='<div style="grid-column:1/-1;font-size:12px;color:#64748b;text-align:center;padding:8px;">暂无道具卡，踩中棋盘「🃏 道具黑市」即可抽卡！</div>';
                  } else {
                    document.getElementById('handGrid').innerHTML=cards.map(function(c,idx){
                      return '<div class="item-card'+(canUse?'':' disabled')+'" onclick="onTapCard('+idx+')"><b>'+c.emoji+' '+c.label+'</b><span>'+c.desc+'</span></div>';
                    }).join('');
                  }
                }
              } else {
                handSec.className='card-box hidden';
                lastHandKey='';
                closeCardModal();
              }

              // 我的房产区
              var propSec=document.getElementById('propsSection');
              var myProps=m.myProps||[];
              if(m.phase==='PLAYING' && myProps.length>0){
                propSec.className='card-box';
                var propsKey=myProps.join('|');
                if(propsKey!==lastPropsKey){
                  lastPropsKey=propsKey;
                  document.getElementById('propsList').innerHTML=myProps.map(function(pr){
                    return '<span class="prop-tag">'+pr+'</span>';
                  }).join('');
                }
              } else {
                propSec.className='card-box hidden';
                lastPropsKey='';
              }
            }

            function connectWs(){
              var proto=location.protocol==='https:'?'wss://':'ws://';
              ws=new WebSocket(proto+location.host+'/ws');
              ws.onopen=function(){send({type:'join',id:pid,name:myName,avatar:selAv});};
              ws.onmessage=function(ev){
                try{
                  var m=JSON.parse(ev.data);
                  if(m.type==='state') renderState(m);
                  else if(m.type==='haptic'){
                    if(m.kind==='MY_TURN') vib([40,60,80]);
                    else if(m.kind==='RENT') vib([100,40,120]);
                    else if(m.kind==='GAIN') vib([30,30,60]);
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
        const val DEFAULT_PORT = 19528
    }
}
