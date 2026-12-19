package com.manish.bttvremote

import android.content.Context
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/**
 * Direct local LAN client for LG webOS / webOS Hub TVs (e.g. webOS TV LED43FWA1).
 * Connects directly to ws://<TV_IP>:3000 (or falls back to wss://<TV_IP>:3001)
 * on the same home Wi-Fi or phone hotspot.
 * Zero internet, zero 3rd-party server, 100% free.
 */
class WebOsRemoteClient(
    private val context: Context,
    private val listener: Listener
) {
    interface Listener {
        fun onStatus(connected: Boolean, message: String)
        fun onLog(message: String, isError: Boolean)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("webos_remote_prefs", Context.MODE_PRIVATE)
    private val reqId = AtomicInteger(1)

    private val client: OkHttpClient = buildLocalClient()
    private var mainSocket: WebSocket? = null
    private var inputSocket: WebSocket? = null

    private var currentIp: String = ""
    private var isConnected = false
    private var isMuted = false
    private var isPlaying = true
    private var triedSslFallback = false

    private fun buildLocalClient(): OkHttpClient {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(null, trustAll, SecureRandom())

        return OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.SECONDS)
            .pingInterval(20, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, trustAll[0] as X509TrustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    fun getSavedIp(): String = prefs.getString("tv_ip", "") ?: ""

    fun connect(ip: String, useSsl: Boolean = false) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty()) {
            postLog("Pehle TV ka IP address daalein (e.g. 192.168.1.5)", true)
            return
        }
        currentIp = cleanIp
        triedSslFallback = useSsl
        prefs.edit().putString("tv_ip", cleanIp).apply()

        disconnectSilent()
        val url = if (useSsl) "wss://$cleanIp:3001" else "ws://$cleanIp:3000"
        postStatus(false, "Connecting to $url ...")
        postLog("Connecting: $url", false)

        val request = Request.Builder().url(url).build()
        mainSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                postLog("Socket open — registering...", false)
                sendRegister(webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!triedSslFallback) {
                    postLog("Port 3000 failed, trying wss://3001 ...", false)
                    mainHandler.post { connect(currentIp, useSsl = true) }
                    return
                }
                isConnected = false
                postStatus(false, "Connect fail: check TV IP / same Wi-Fi")
                postLog("ERR: ${t.message ?: "Connection failed"}", true)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                isConnected = false
                postStatus(false, "Disconnected from TV")
                postLog("Closed ($code)", true)
            }
        })
    }

    private fun sendRegister(ws: WebSocket) {
        val clientKey = prefs.getString("client_key_$currentIp", null)
        val permissions = JSONArray(
            listOf(
                "LAUNCH", "LAUNCH_WEBAPP", "CONTROL_AUDIO", "CONTROL_DISPLAY",
                "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_RECORDING",
                "CONTROL_INPUT_MEDIA_PLAYBACK", "CONTROL_INPUT_TV",
                "CONTROL_POWER", "READ_APP_STATUS", "READ_CURRENT_CHANNEL",
                "READ_INPUT_DEVICE_LIST", "READ_NETWORK_STATE", "READ_RUNNING_APPS",
                "READ_TV_CHANNEL_LIST", "WRITE_NOTIFICATION_TOAST",
                "CONTROL_INPUT_TEXT", "CONTROL_MOUSE_AND_KEYBOARD"
            )
        )
        val manifest = JSONObject()
            .put("manifestVersion", 1)
            .put("appVersion", "3.0")
            .put("permissions", permissions)

        val payload = JSONObject().put("manifest", manifest)
        if (!clientKey.isNullOrEmpty()) {
            payload.put("client-key", clientKey)
        } else {
            postLog("TV screen par 'ALLOW / YES' dabayein!", false)
        }

        val registerMsg = JSONObject()
            .put("type", "register")
            .put("id", "reg_${reqId.getAndIncrement()}")
            .put("payload", payload)

        ws.send(registerMsg.toString())
    }

    private fun handleMessage(text: String) {
        try {
            val json = JSONObject(text)
            val type = json.optString("type")
            val id = json.optString("id")
            val payload = json.optJSONObject("payload")

            when (type) {
                "registered" -> {
                    val key = payload?.optString("client-key")
                    if (!key.isNullOrEmpty()) {
                        prefs.edit().putString("client_key_$currentIp", key).apply()
                    }
                    isConnected = true
                    postStatus(true, "Connected: webOS ($currentIp)")
                    postLog("PAIRED OK! Ready to operate", false)
                    requestPointerSocket()
                }
                "response" -> {
                    if (id == "ptr_sock") {
                        val socketPath = payload?.optString("socketPath")
                        if (!socketPath.isNullOrEmpty()) {
                            openPointerSocket(socketPath)
                        }
                    } else if (payload?.optBoolean("returnValue", true) == false) {
                        postLog("TV rejected $id", true)
                    }
                }
                "error" -> {
                    val err = json.optString("error", "Unknown error")
                    postLog("TV ERR: $err", true)
                }
            }
        } catch (e: Exception) {
            postLog("Parse err: ${e.message}", true)
        }
    }

    private fun requestPointerSocket() {
        val msg = JSONObject()
            .put("type", "request")
            .put("id", "ptr_sock")
            .put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket")
        mainSocket?.send(msg.toString())
    }

    private fun openPointerSocket(socketPath: String) {
        try {
            inputSocket?.close(1000, "reopen")
        } catch (_: Exception) {}

        val req = Request.Builder().url(socketPath).build()
        inputSocket = client.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                postLog("D-Pad / Nav socket READY!", false)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                postLog("Nav socket err: ${t.message}", true)
            }
        })
    }

    fun sendButton(name: String) {
        if (!isConnected) {
            postLog("Pehle Connect dabayein", true)
            return
        }
        val ws = inputSocket
        if (ws == null) {
            postLog("Re-opening nav socket...", false)
            requestPointerSocket()
            return
        }
        val ok = ws.send("type:button\nname:$name\n\n")
        postLog(if (ok) "OK: BTN $name" else "FAIL: BTN $name", !ok)
    }

    fun sendMouseMove(dx: Int, dy: Int) {
        val ws = inputSocket ?: return
        ws.send("type:move\ndx:$dx\ndy:$dy\ndown:0\n\n")
    }

    fun sendMouseClick() {
        val ws = inputSocket ?: return
        val ok = ws.send("type:click\n\n")
        postLog(if (ok) "OK: CLICK" else "FAIL: CLICK", !ok)
    }

    fun sendUri(uri: String, payload: JSONObject? = null, label: String = "") {
        if (!isConnected) {
            postLog("Pehle Connect dabayein", true)
            return
        }
        val msg = JSONObject()
            .put("type", "request")
            .put("id", "cmd_${reqId.getAndIncrement()}")
            .put("uri", uri)
        if (payload != null) {
            msg.put("payload", payload)
        }
        val ok = mainSocket?.send(msg.toString()) ?: false
        val tag = if (label.isNotEmpty()) label else uri.substringAfterLast("/")
        postLog(if (ok) "OK: $tag" else "FAIL: $tag", !ok)
    }

    fun toggleMute() {
        isMuted = !isMuted
        sendUri("ssap://audio/setMute", JSONObject().put("mute", isMuted), if (isMuted) "MUTE ON" else "MUTE OFF")
    }

    fun togglePlayPause() {
        isPlaying = !isPlaying
        if (isPlaying) {
            sendUri("ssap://media.controls/play", null, "PLAY")
        } else {
            sendUri("ssap://media.controls/pause", null, "PAUSE")
        }
    }

    fun sendText(text: String, sendEnter: Boolean) {
        sendUri(
            "ssap://com.webos.service.ime/insertText",
            JSONObject().put("text", text).put("replace", 0),
            "TYPE TEXT"
        )
        if (sendEnter) {
            mainHandler.postDelayed({
                sendUri("ssap://com.webos.service.ime/sendEnterKey", null, "ENTER")
            }, 220L)
        }
    }

    fun connected(): Boolean = isConnected

    private fun disconnectSilent() {
        try {
            inputSocket?.close(1000, "reconnect")
            mainSocket?.close(1000, "reconnect")
        } catch (_: Exception) {}
        inputSocket = null
        mainSocket = null
        isConnected = false
    }

    fun disconnect() {
        disconnectSilent()
        postStatus(false, "Disconnected")
        postLog("Disconnected by user", false)
    }

    private fun postStatus(connected: Boolean, msg: String) {
        mainHandler.post { listener.onStatus(connected, msg) }
    }

    private fun postLog(msg: String, isError: Boolean) {
        mainHandler.post { listener.onLog(msg, isError) }
    }
}
