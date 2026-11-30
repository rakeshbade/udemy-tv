package com.udemytv.app

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight HTTPS stream listener for ntfy.sh so phones on cellular data or
 * different Wi-Fi networks can cast Udemy URLs and remote actions to the TV.
 */
class CastRelayClient(
    private val onCommand: (CastProtocol.CastCommand) -> Unit
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var activeConnection: HttpURLConnection? = null
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var currentChannelId: String = ""

    fun start(channelId: String) {
        if (channelId.isBlank()) return
        if (running.get() && currentChannelId == channelId) return
        stop()

        currentChannelId = channelId
        running.set(true)
        workerThread = Thread({
            listenLoop(channelId)
        }, "UdemyTV-CastRelay").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running.set(false)
        try {
            activeConnection?.disconnect()
        } catch (_: Throwable) {
        }
        activeConnection = null
        workerThread?.interrupt()
        workerThread = null
    }

    private fun listenLoop(channelId: String) {
        var backoffMs = 2_000L
        val streamUrl = CastProtocol.buildRelayStreamUrl(channelId)

        while (running.get()) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 90_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/x-ndjson")
                    setRequestProperty("User-Agent", "UdemyTV-CastRelay/1.0")
                }
                activeConnection = conn
                val code = conn.responseCode
                if (code !in 200..299) {
                    Log.w("UdemyTV", "CastRelay HTTP $code")
                } else {
                    backoffMs = 2_000L
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        while (running.get()) {
                            val line = reader.readLine() ?: break
                            val cmd = CastProtocol.parseNtfyEventLine(line) ?: continue
                            onCommand(cmd)
                        }
                    }
                }
            } catch (t: Throwable) {
                if (running.get()) {
                    Log.d("UdemyTV", "CastRelay reconnecting: ${t.message}")
                }
            } finally {
                try {
                    conn?.disconnect()
                } catch (_: Throwable) {
                }
                if (activeConnection === conn) {
                    activeConnection = null
                }
            }

            if (!running.get()) break
            try {
                Thread.sleep(backoffMs)
            } catch (_: InterruptedException) {
                break
            }
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }
}
