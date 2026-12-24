package com.xcgcode.pptv.debug

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket

/**
 * 极轻量局域网只读 HTTP 导出服务：
 * 电视端扫码或手机浏览器打开 http://<电视局域网IP>:19527/debug 即可一键全选复制诊断日志。
 * 仅在导出弹窗打开时启动，关闭弹窗自动停止，不经过任何外部服务器。
 */
class DebugLanServer(
    private val scope: CoroutineScope,
    private val reportProvider: () -> String
) {
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    fun start(): String? {
        stop()
        val ip = detectLanIpv4() ?: return null
        val socket = runCatching { ServerSocket(19527) }
            .recoverCatching { ServerSocket(0) }
            .getOrNull() ?: return null
        serverSocket = socket
        val port = socket.localPort

        acceptJob = scope.launch(Dispatchers.IO) {
            while (isActive && !socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                launch(Dispatchers.IO) {
                    handleClient(client)
                }
            }
        }
        return "http://$ip:$port/debug"
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun handleClient(client: Socket) {
        runCatching {
            client.soTimeout = 4000
            client.use { sock ->
                val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                val requestLine = reader.readLine().orEmpty()
                val path = requestLine.split(" ").getOrNull(1).orEmpty().substringBefore("?")
                val report = reportProvider()

                val (contentType, bodyBytes) = if (path == "/debug.txt") {
                    "text/plain; charset=utf-8" to report.toByteArray(Charsets.UTF_8)
                } else {
                    "text/html; charset=utf-8" to buildHtmlPage(report).toByteArray(Charsets.UTF_8)
                }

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
            }
        }
    }

    private fun buildHtmlPage(report: String): String {
        val escaped = report
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>皮皮家族TV · 诊断日志</title>
              <style>
                body{margin:0;padding:16px;background:#0b1120;color:#e2e8f0;font-family:-apple-system,BlinkMacSystemFont,sans-serif;}
                h2{margin:0 0 12px;font-size:18px;color:#f6b987;}
                .bar{display:flex;gap:10px;margin-bottom:12px;flex-wrap:wrap;}
                button,a{padding:10px 16px;border-radius:10px;border:none;font-size:14px;font-weight:600;text-decoration:none;cursor:pointer;}
                .btn{background:#e11d48;color:#fff;}
                .btn2{background:#1e293b;color:#cbd5e1;}
                #tip{font-size:13px;color:#4ade80;align-self:center;}
                pre{white-space:pre-wrap;word-break:break-all;background:#111827;border:1px solid #334155;border-radius:12px;padding:14px;font-size:12px;line-height:1.5;margin:0;}
              </style>
            </head>
            <body>
              <h2>皮皮家族TV · 诊断日志</h2>
              <div class="bar">
                <button class="btn" onclick="copyLog()">一键复制全部日志</button>
                <a class="btn2" href="/debug.txt">纯文本打开</a>
                <a class="btn2" href="/debug">刷新最新</a>
                <span id="tip"></span>
              </div>
              <pre id="log">$escaped</pre>
              <script>
                function copyLog(){
                  var txt = document.getElementById('log').innerText;
                  var tip = document.getElementById('tip');
                  if(navigator.clipboard && navigator.clipboard.writeText){
                    navigator.clipboard.writeText(txt).then(function(){ tip.innerText='已复制到剪贴板！'; }, function(){ fallbackCopy(txt, tip); });
                  } else { fallbackCopy(txt, tip); }
                }
                function fallbackCopy(txt, tip){
                  var ta = document.createElement('textarea');
                  ta.value = txt;
                  document.body.appendChild(ta);
                  ta.select();
                  try { document.execCommand('copy'); tip.innerText='已复制到剪贴板！'; } catch(e){ tip.innerText='请长按下方日志全选复制'; }
                  document.body.removeChild(ta);
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }

    companion object {
        fun detectLanIpv4(): String? {
            return runCatching {
                val candidates = mutableListOf<String>()
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback) continue
                    val addrs = iface.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            val ip = addr.hostAddress.orEmpty()
                            if (ip.isNotBlank()) candidates.add(ip)
                        }
                    }
                }
                candidates.firstOrNull { it.startsWith("192.168.") }
                    ?: candidates.firstOrNull { it.startsWith("10.") }
                    ?: candidates.firstOrNull { it.startsWith("172.") }
                    ?: candidates.firstOrNull()
            }.getOrNull()
        }
    }
}
