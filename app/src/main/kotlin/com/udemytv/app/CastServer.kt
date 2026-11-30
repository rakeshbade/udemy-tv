package com.udemytv.app

import android.util.Log
import java.io.BufferedInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Minimal local Wi-Fi HTTP server so any phone/laptop browser on the same network
 * can cast Udemy URLs and send basic playback controls to the TV.
 */
class CastServer(
    private val onCommand: (CastProtocol.CastCommand) -> Unit
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var acceptThread: Thread? = null

    var port: Int = DEFAULT_PORT
        private set

    fun start(): Int {
        if (running.get()) return port
        val socket = try {
            ServerSocket(DEFAULT_PORT)
        } catch (_: IOException) {
            ServerSocket(0)
        }
        serverSocket = socket
        port = socket.localPort
        running.set(true)

        acceptThread = Thread({
            while (running.get()) {
                val client = try {
                    socket.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread { handleClient(client) }.start()
            }
        }, "UdemyTV-CastServer").apply {
            isDaemon = true
            start()
        }
        return port
    }

    fun stop() {
        running.set(false)
        try {
            serverSocket?.close()
        } catch (_: Throwable) {
        }
        serverSocket = null
        acceptThread = null
    }

    fun localUrl(): String? {
        if (!running.get()) return null
        val ip = findLocalIpv4Address() ?: return null
        return "http://$ip:$port"
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 5000
            val input = BufferedInputStream(socket.getInputStream())
            val headerBytes = readHeaders(input)
            if (headerBytes.isEmpty()) return

            val headerText = String(headerBytes, Charsets.UTF_8)
            val lines = headerText.split("\r\n")
            val requestLine = lines.firstOrNull()?.split(" ") ?: return
            val method = requestLine.getOrNull(0)?.uppercase() ?: return
            val path = requestLine.getOrNull(1)?.substringBefore('?') ?: "/"

            var contentLength = 0
            for (line in lines.drop(1)) {
                val idx = line.indexOf(':')
                if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(idx + 1).trim().toIntOrNull() ?: 0
                }
            }

            if (method == "OPTIONS") {
                writeResponse(socket, "204 No Content", "text/plain; charset=utf-8", ByteArray(0))
                return
            }

            if (method == "GET" && (path == "/" || path == "/index.html")) {
                val html = MOBILE_REMOTE_HTML.toByteArray(Charsets.UTF_8)
                writeResponse(socket, "200 OK", "text/html; charset=utf-8", html)
                return
            }

            if (method == "POST" && path == "/cast") {
                val safeLen = contentLength.coerceIn(0, 8192)
                val bodyBytes = ByteArray(safeLen)
                var readTotal = 0
                while (readTotal < safeLen) {
                    val n = input.read(bodyBytes, readTotal, safeLen - readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                val body = String(bodyBytes, 0, readTotal, Charsets.UTF_8)
                val cmd = CastProtocol.parsePayload(body)
                if (cmd != null) {
                    onCommand(cmd)
                    writeResponse(
                        socket,
                        "200 OK",
                        "application/json; charset=utf-8",
                        """{"ok":true}""".toByteArray(Charsets.UTF_8)
                    )
                } else {
                    writeResponse(
                        socket,
                        "400 Bad Request",
                        "application/json; charset=utf-8",
                        """{"ok":false,"error":"Invalid URL or action"}""".toByteArray(Charsets.UTF_8)
                    )
                }
                return
            }

            writeResponse(socket, "404 Not Found", "text/plain; charset=utf-8", "Not Found".toByteArray())
        } catch (t: Throwable) {
            Log.d("UdemyTV", "CastServer client error: ${t.message}")
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun readHeaders(input: BufferedInputStream): ByteArray {
        val buf = java.io.ByteArrayOutputStream()
        var state = 0
        while (buf.size() < 8192) {
            val b = input.read()
            if (b == -1) break
            buf.write(b)
            state = when (state) {
                0 -> if (b == '\r'.code) 1 else 0
                1 -> if (b == '\n'.code) 2 else if (b == '\r'.code) 1 else 0
                2 -> if (b == '\r'.code) 3 else 0
                3 -> if (b == '\n'.code) break else 0
                else -> 0
            }
        }
        return buf.toByteArray()
    }

    private fun writeResponse(socket: Socket, status: String, contentType: String, body: ByteArray) {
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Connection: close\r\n\r\n")
        }
        val out = socket.getOutputStream()
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) {
            out.write(body)
        }
        out.flush()
    }

    companion object {
        const val DEFAULT_PORT = 8765

        fun findLocalIpv4Address(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallback: String? = null
                while (interfaces.hasMoreElements()) {
                    val nif = interfaces.nextElement()
                    if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                    val addrs = nif.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                            val ip = addr.hostAddress ?: continue
                            if (nif.name.startsWith("wlan") || nif.name.startsWith("eth")) {
                                return ip
                            }
                            if (fallback == null) fallback = ip
                        }
                    }
                }
                fallback
            } catch (_: Throwable) {
                null
            }
        }

        private val MOBILE_REMOTE_HTML = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <meta name="viewport" content="width=device-width,initial-scale=1">
              <title>Udemy TV Cast</title>
              <style>
                body{font-family:system-ui,-apple-system,sans-serif;background:#111216;color:#f4f4f6;margin:0;padding:20px;display:flex;justify-content:center}
                .card{width:100%;max-width:440px;background:#1c1d22;border-radius:14px;padding:20px;box-sizing:border-box}
                h1{font-size:20px;margin:0 0 6px}
                p{color:#a8aab3;font-size:14px;margin:0 0 16px}
                input{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #353742;background:#111216;color:#fff;font-size:15px}
                .row{display:flex;gap:10px;margin-top:12px;flex-wrap:wrap}
                button{flex:1;min-width:110px;padding:12px;border:0;border-radius:10px;font-size:15px;font-weight:600;cursor:pointer;background:#2e303a;color:#fff}
                button.primary{background:#a435f0;flex-basis:100%}
                label{display:flex;align-items:center;gap:8px;margin-top:12px;font-size:14px;color:#d2d4dc}
                label input{width:auto}
                .status{margin-top:12px;font-size:13px;min-height:18px;color:#8be9a8}
                .err{color:#ff8080}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Udemy TV Remote</h1>
                <p>Connected over Local Wi-Fi</p>
                <input id="url" type="url" placeholder="https://roku.udemy.com/course/...">
                <label><input id="fs" type="checkbox" checked> Auto-play &amp; Fullscreen</label>
                <div class="row">
                  <button class="primary" onclick="sendUrl()">Play on TV</button>
                  <button onclick="sendAction('play_pause')">Play / Pause</button>
                  <button onclick="sendAction('rw')">-10s</button>
                  <button onclick="sendAction('ff')">+10s</button>
                  <button onclick="sendAction('fullscreen')">Fullscreen</button>
                  <button onclick="sendAction('reload')">Reload</button>
                </div>
                <div id="status" class="status"></div>
              </div>
              <script>
                async function postCmd(payload){
                  const s=document.getElementById('status');
                  s.className='status'; s.textContent='Sending...';
                  try{
                    const r=await fetch('/cast',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});
                    const j=await r.json();
                    if(!r.ok||!j.ok) throw new Error(j.error||'Failed');
                    s.textContent='Sent to TV!';
                  }catch(e){s.className='status err'; s.textContent=e.message;}
                }
                function sendUrl(){
                  const u=document.getElementById('url').value.trim();
                  if(!u) return;
                  const fs=document.getElementById('fs').checked;
                  postCmd({url:u,autoPlay:true,fullscreen:fs});
                }
                function sendAction(a){postCmd({action:a});}
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
