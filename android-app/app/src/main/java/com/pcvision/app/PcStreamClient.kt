package com.pcvision.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Low-latency WebSocket client that receives binary JPEG frames from pc-server/server.py
 * and sends JSON mouse/keyboard/scroll events back to the PC.
 */
class PcStreamClient(
    private val serverAddress: String,
    private val onFrame: (Bitmap, Int) -> Unit,
    private val onMeta: (width: Int, height: Int) -> Unit,
    private val onStatus: (connected: Boolean, text: String) -> Unit
) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(10, TimeUnit.SECONDS)
        .build()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webSocket: WebSocket? = null
    @Volatile private var stopped = false

    private var fpsCounter = 0
    private var fpsWindowStart = SystemClock.elapsedRealtime()
    private var currentFps = 0

    private var lastMoveSendMs = 0L

    private fun buildUrl(): String {
        val trimmed = serverAddress.trim().removePrefix("http://").removePrefix("https://")
        return when {
            trimmed.startsWith("ws://") || trimmed.startsWith("wss://") -> trimmed
            trimmed.contains(":") -> "ws://$trimmed"
            else -> "ws://$trimmed:8765"
        }
    }

    fun start() {
        stopped = false
        connect()
    }

    private fun connect() {
        if (stopped) return
        val url = buildUrl()
        onStatus(false, "Connecting $url...")

        val request = Request.Builder().url(url).build()
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                onStatus(true, "Connected")
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type")
                    if (type == "hello" || type == "pong") {
                        val w = json.optInt("width", 1920)
                        val h = json.optInt("height", 1080)
                        if (w > 0 && h > 0) onMeta(w, h)
                    }
                } catch (_: Throwable) {
                }
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                val bmp = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return

                fpsCounter++
                val now = SystemClock.elapsedRealtime()
                if (now - fpsWindowStart >= 1000L) {
                    currentFps = fpsCounter
                    fpsCounter = 0
                    fpsWindowStart = now
                }
                onFrame(bmp, currentFps)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                onStatus(false, "Disconnected")
                scheduleReconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                onStatus(false, "No PC (${t.javaClass.simpleName})")
                scheduleReconnect()
            }
        })
    }

    private fun scheduleReconnect() {
        if (stopped) return
        mainHandler.postDelayed({
            if (!stopped) connect()
        }, 2000L)
    }

    fun sendMove(nx: Float, ny: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastMoveSendMs < 20L) return
        lastMoveSendMs = now
        sendJson(
            JSONObject()
                .put("type", "move")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
        )
    }

    fun sendDown(nx: Float, ny: Float) {
        sendJson(
            JSONObject()
                .put("type", "down")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
                .put("button", "left")
        )
    }

    fun sendUp(nx: Float, ny: Float) {
        sendJson(
            JSONObject()
                .put("type", "up")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
                .put("button", "left")
        )
    }

    fun sendClick(nx: Float, ny: Float) {
        sendJson(
            JSONObject()
                .put("type", "click")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
                .put("button", "left")
        )
    }

    fun sendRightClick(nx: Float, ny: Float) {
        sendJson(
            JSONObject()
                .put("type", "right_click")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
        )
    }

    fun sendDoubleClick(nx: Float, ny: Float) {
        sendJson(
            JSONObject()
                .put("type", "double_click")
                .put("x", nx.toDouble())
                .put("y", ny.toDouble())
        )
    }

    fun sendScroll(dy: Float) {
        sendJson(JSONObject().put("type", "scroll").put("dy", dy.toDouble()))
    }

    fun sendKey(key: String) {
        sendJson(JSONObject().put("type", "key").put("key", key))
    }

    fun sendText(text: String) {
        sendJson(JSONObject().put("type", "text").put("text", text))
    }

    private fun sendJson(obj: JSONObject) {
        webSocket?.send(obj.toString())
    }

    fun stop() {
        stopped = true
        try {
            webSocket?.close(1000, "Client closing")
        } catch (_: Throwable) {
        }
        webSocket = null
        mainHandler.removeCallbacksAndMessages(null)
        client.dispatcher.executorService.shutdown()
    }
}
