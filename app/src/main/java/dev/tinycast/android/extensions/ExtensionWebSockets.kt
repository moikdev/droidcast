package dev.tinycast.android.extensions

import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.Base64

/** The open WebSockets of one running command. [close] ends them all and refuses new ones. */
internal class ExtensionWebSockets(private val deadlineMillis: Long = 20_000, private val connect: (ExtensionWebSocketRequest) -> ExtensionWebSocket = { ExtensionWebSocket(it) }) {
    private val sockets = HashMap<Int, ExtensionWebSocket>()
    private var next = 1
    private var closed = false

    suspend fun call(method: String, a: JSONArray): Any? = when (method) {
        "open" -> open(a.getJSONObject(0))
        "receive" -> receive(a.getInt(0))
        "send" -> { val message = a.getJSONObject(0); val socket = find(message.getInt("id"))
            withContext(Dispatchers.IO) { if (message.has("text")) socket.send(false, message.getString("text").toByteArray()) else socket.send(true, Base64.getDecoder().decode(message.getString("base64"))) }; null }
        "ping" -> { val socket = find(a.getJSONObject(0).getInt("id"))
            withTimeoutOrNull(30_000) { withContext(Dispatchers.IO) { socket.ping() }.await(); true } ?: throw IOException("The server did not answer a WebSocket ping"); null }
        "close" -> { val options = a.getJSONObject(0)
            synchronized(sockets) { sockets[options.getInt("id")] }?.let { socket ->
                withContext(Dispatchers.IO) {
                    val giveUp = launch { delay(3000); socket.abort() }
                    runCatching { socket.sendClose(options.optInt("code", 1000), options.optString("reason")) }.onFailure { socket.abort() }
                    socket.ended.await(); giveUp.cancel()
                }
            }; null }
        else -> error(unsupportedApi("websocket", method))
    }
    private fun find(id: Int) = synchronized(sockets) { sockets[id] } ?: throw IOException("The WebSocket is closed")
    private fun remove(id: Int) { synchronized(sockets) { sockets.remove(id) } }

    private suspend fun open(spec: JSONObject): JSONObject = coroutineScope {
        val headers = spec.optJSONObject("headers") ?: JSONObject(); val protocols = spec.optJSONArray("protocols") ?: JSONArray()
        val request = ExtensionWebSocketRequest(spec.getString("url"), (0 until protocols.length()).map(protocols::getString), headers.keys().asSequence().associateWith { headers.get(it).toString() })
        val socket = connect(request)
        val id = synchronized(sockets) {
            check(!closed) { "This command session has ended" }
            check(sockets.size < 8) { "A command can keep 8 WebSockets open on Android" }
            next++.also { sockets[it] = socket }
        }
        var late = false
        val deadline = launch(Dispatchers.IO) { delay(deadlineMillis); late = true; socket.abort() }
        try { JSONObject().put("id", id).put("protocol", withContext(Dispatchers.IO) { socket.open() }) }
        catch (failure: IOException) { remove(id); throw if (late) IOException("The WebSocket connection timed out") else failure }
        catch (failure: Throwable) { remove(id); socket.abort(); throw failure }
        finally { deadline.cancel() }
    }
    private suspend fun receive(id: Int): JSONObject {
        val socket = find(id)
        return withContext(Dispatchers.IO) {
            when (val event = socket.receive()) {
                is ExtensionWebSocket.Message -> if (event.binary) JSONObject().put("type", "binary").put("base64", Base64.getEncoder().encodeToString(event.bytes))
                    else JSONObject().put("type", "text").put("text", event.bytes.decodeToString())
                is ExtensionWebSocket.Closed -> { remove(id); JSONObject().put("type", "close").put("code", event.code).put("reason", event.reason).put("abnormal", event.abnormal) }
            }
        }
    }

    fun close() {
        val open = synchronized(sockets) { closed = true; sockets.values.toList().also { sockets.clear() } }
        open.forEach { it.abort() }
    }
}
