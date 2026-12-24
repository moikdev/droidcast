package dev.tinycast.android.extensions

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import kotlinx.coroutines.CompletableDeferred

/** A checked address, with the headers an extension may set on the opening request. */
internal class ExtensionWebSocketRequest(url: String, val protocols: List<String> = emptyList(), val headers: Map<String, String> = emptyMap()) {
    val host: String; val port: Int; val path: String
    init {
        require(url.length <= 8192) { "This WebSocket address is too long" }
        val uri = runCatching { URI(URI(url).toASCIIString()) }.getOrNull()
        require(uri?.scheme.equals("wss", true)) { "WebSocket needs a secure wss:// address on Android" }
        require(!uri!!.host.isNullOrBlank() && uri.port in -1..65535 && uri.port != 0) { "This WebSocket address is not valid" }
        host = uri.host; port = if (uri.port < 0) 443 else uri.port
        path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?$it" } ?: "")
        require(protocols.size <= 16 && protocols.distinct().size == protocols.size && protocols.all { it.length <= 256 && TOKEN.matches(it) }) { "This WebSocket protocol list is not valid" }
        require(headers.size <= 64 && headers.entries.sumOf { it.key.length + it.value.length } <= 16 * 1024) { "This WebSocket request has too many headers" }
        headers.forEach { (name, value) ->
            require(TOKEN.matches(name) && value.none { it.code < 32 && it != '\t' || it.code >= 127 }) { "This WebSocket request has a header that is not valid" }
            require(name.lowercase() !in OWNED && !name.startsWith("sec-websocket-", true)) { "Droidcast sets the $name header itself" }
        }
    }
    private companion object {
        val TOKEN = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        val OWNED = setOf("host", "connection", "upgrade", "content-length", "transfer-encoding")
    }
}

/**
 * One RFC 6455 client connection. Android has no public one, and the usual library puts no limit on an incoming message.
 * Every call blocks and belongs on an I/O thread. [abort] ends them all, from any thread.
 */
internal class ExtensionWebSocket(private val request: ExtensionWebSocketRequest, private val limit: Int = MAX_MESSAGE,
                                  private val dial: (String, Int, (Socket) -> Unit) -> Socket = Companion::dialSecurely) {
    sealed interface Event
    class Message(val binary: Boolean, val bytes: ByteArray) : Event
    class Closed(val code: Int, val reason: String, val abnormal: Boolean) : Event
    private class Violation(val code: Int, message: String) : IOException(message)

    @Volatile private var socket: Socket? = null
    @Volatile private var aborted = false
    private val closeSent = AtomicBoolean(false)
    private val pings = AtomicInteger(); private val pongs = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
    private val random = SecureRandom(); private val writing = Any()
    private lateinit var input: DataInputStream
    private lateinit var output: OutputStream
    /** Completes once the server's answer, an error or [abort] has ended the connection. */
    val ended = CompletableDeferred<Unit>()

    private fun track(next: Socket) { socket = next; if (aborted) { runCatching { next.close() }; throw IOException("The WebSocket was closed") } }
    /** Closes the network connection itself, so a blocked read, write or handshake returns at once. */
    fun abort() {
        aborted = true
        // A TLS read can sit in native code that only notices a shutdown.
        socket?.let { runCatching { it.shutdownInput() }; runCatching { it.shutdownOutput() }; runCatching { it.close() } }
        pongs.values.forEach { it.completeExceptionally(IOException("The WebSocket was closed")) }
        ended.complete(Unit)
    }

    /** Returns the protocol the server chose, or an empty string. */
    fun open(): String = try {
        val connection = dial(request.host, request.port, ::track)
        input = DataInputStream(BufferedInputStream(connection.getInputStream())); output = connection.getOutputStream()
        val key = Base64.getEncoder().encodeToString(ByteArray(16).also(random::nextBytes))
        output.write(buildString {
            append("GET ${request.path} HTTP/1.1\r\nHost: ${request.host}${if (request.port == 443) "" else ":${request.port}"}\r\n")
            append("Upgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n")
            if (request.protocols.isNotEmpty()) append("Sec-WebSocket-Protocol: ${request.protocols.joinToString(", ")}\r\n")
            if (request.headers.keys.none { it.equals("user-agent", true) }) append("User-Agent: $EXTENSION_USER_AGENT\r\n")
            request.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("\r\n")
        }.toByteArray(Charsets.ISO_8859_1))
        output.flush()
        val lines = readHead()
        val status = Regex("HTTP/1\\.1 (\\d{3})(?: .*)?").matchEntire(lines.first())?.groupValues?.get(1) ?: throw IOException("The server did not answer the WebSocket request")
        if (status != "101") throw IOException("The server refused the WebSocket connection (HTTP $status)")
        val headers = lines.drop(1).filter { ':' in it }.groupBy({ it.substringBefore(':').trim().lowercase() }, { it.substringAfter(':').trim() })
        val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + GUID).toByteArray()))
        val protocol = headers["sec-websocket-protocol"]?.joinToString().orEmpty()
        if (headers["sec-websocket-accept"] != listOf(accept) || headers["upgrade"]?.singleOrNull()?.lowercase() != "websocket" ||
            headers["connection"].orEmpty().flatMap { it.split(',') }.none { it.trim().equals("upgrade", true) } ||
            "sec-websocket-extensions" in headers || protocol.isNotEmpty() && protocol !in request.protocols) throw IOException("The server gave an invalid WebSocket answer")
        connection.soTimeout = 0
        protocol
    } catch (failure: Throwable) { abort(); throw failure }

    private fun readHead(): List<String> {
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val next = input.read()
            if (next < 0) throw EOFException("The server closed the connection")
            if (head.length >= 16 * 1024) throw IOException("The server's answer is too long")
            head.append(next.toChar())
        }
        return head.toString().trimEnd().split("\r\n")
    }

    /** Waits for the next whole message, answering pings on the way. The caller asks again only when it is ready for more. */
    fun receive(): Event {
        val parts = java.io.ByteArrayOutputStream(); var binary: Boolean? = null
        try {
            while (true) {
                val first = input.readUnsignedByte(); val second = input.readUnsignedByte()
                val final = first and 0x80 != 0; val opcode = first and 0x0f
                if (first and 0x70 != 0 || second and 0x80 != 0) throw Violation(1002, "The server sent an invalid WebSocket frame")
                val length = when (val short = second and 0x7f) { 126 -> input.readUnsignedShort().toLong(); 127 -> input.readLong(); else -> short.toLong() }
                if (opcode >= 8) {
                    if (!final || length > 125) throw Violation(1002, "The server sent an invalid WebSocket frame")
                    val payload = ByteArray(length.toInt()).also(input::readFully)
                    when (opcode) {
                        CLOSE -> return closedBy(payload)
                        PING -> write(PONG, payload)
                        PONG -> if (payload.size == 4) pongs.remove(ByteBuffer.wrap(payload).int)?.complete(Unit)
                        else -> throw Violation(1002, "The server sent an invalid WebSocket frame")
                    }
                    continue
                }
                if (opcode > 2 || (opcode == 0) != (binary != null)) throw Violation(1002, "The server sent an invalid WebSocket frame")
                if (length < 0 || length > limit - parts.size()) throw Violation(1009, "This WebSocket message is larger than ${limit shr 20} MB")
                if (opcode != 0) binary = opcode == BINARY
                val buffer = ByteArray(minOf(length, 16L * 1024).toInt()); var left = length
                while (left > 0) { val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt()); if (count < 0) throw EOFException(); parts.write(buffer, 0, count); left -= count }
                if (final) return Message(binary == true, parts.toByteArray().also { if (binary == false) text(it) })
            }
        } catch (violation: Violation) {
            runCatching { sendClose(violation.code, "") }; abort()
            return Closed(1006, violation.message!!, true)
        } catch (_: IOException) {
            abort()
            // Many servers just hang up once they were told to close.
            return if (closeSent.get()) Closed(1006, "", false) else Closed(1006, "The WebSocket connection was lost", true)
        }
    }
    private fun text(bytes: ByteArray): String = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        catch (_: CharacterCodingException) { throw Violation(1007, "The server sent text that is not valid") }
    private fun closedBy(payload: ByteArray): Closed {
        val code = when { payload.isEmpty() -> 1005; payload.size == 1 -> 0; else -> ByteBuffer.wrap(payload).short.toInt() and 0xffff }
        if (code != 1005 || payload.isNotEmpty()) if (!sendable(code)) throw Violation(1002, "The server sent an invalid close code")
        val reason = text(payload.drop(2).toByteArray())
        runCatching { sendClose(if (code == 1005) 1000 else code, "") }; abort()
        return Closed(code, reason, false)
    }

    fun send(binary: Boolean, bytes: ByteArray) {
        require(bytes.size <= limit) { "WebSocket messages are limited to ${limit shr 20} MB on Android" }
        write(if (binary) BINARY else TEXT, bytes)
    }
    /** Sends a ping. The result completes when the server answers this one. */
    fun ping(): CompletableDeferred<Unit> {
        check(pongs.size < 16) { "This server is not answering WebSocket pings" }
        val id = pings.incrementAndGet(); val answer = CompletableDeferred<Unit>(); pongs[id] = answer
        try { write(PING, ByteBuffer.allocate(4).putInt(id).array()) } catch (failure: Throwable) { pongs.remove(id); throw failure }
        if (aborted) answer.completeExceptionally(IOException("The WebSocket was closed"))
        return answer
    }
    /** An extension's close code, or 1000 where the protocol does not allow that code. The reason is cut to fit. */
    fun sendClose(code: Int, reason: String) {
        var text = reason.take(123)
        while (text.toByteArray().size > 123) text = text.dropLast(1)
        val payload = ByteBuffer.allocate(2 + text.toByteArray().size).putShort((if (sendable(code)) code else 1000).toShort()).put(text.toByteArray()).array()
        if (closeSent.compareAndSet(false, true)) frame(CLOSE, payload)
    }
    private fun write(opcode: Int, bytes: ByteArray) {
        if (aborted || closeSent.get()) { if (opcode == PONG) return; throw IOException("The WebSocket is closed") }
        frame(opcode, bytes)
    }
    private fun frame(opcode: Int, bytes: ByteArray) {
        val header = ByteBuffer.allocate(14).put((0x80 or opcode).toByte())
        when { bytes.size < 126 -> header.put((0x80 or bytes.size).toByte()); bytes.size < 65536 -> header.put((0x80 or 126).toByte()).putShort(bytes.size.toShort())
            else -> header.put((0x80 or 127).toByte()).putLong(bytes.size.toLong()) }
        val mask = ByteArray(4).also(random::nextBytes); header.put(mask)
        val out = header.array().copyOf(header.position() + bytes.size)
        for (index in bytes.indices) out[header.position() + index] = (bytes[index].toInt() xor mask[index and 3].toInt()).toByte()
        synchronized(writing) { output.write(out); output.flush() }
    }

    companion object {
        const val MAX_MESSAGE = 8 * 1024 * 1024
        private const val GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        private const val TEXT = 1; private const val BINARY = 2; private const val CLOSE = 8; private const val PING = 9; private const val PONG = 10
        private fun sendable(code: Int) = code in 1000..1003 || code in 1007..1014 || code in 3000..4999

        /** TLS with the same certificate and host name checks as `fetch`. */
        private fun dialSecurely(host: String, port: Int, track: (Socket) -> Unit): Socket {
            val name = host.removeSurrounding("[", "]")
            val addresses = InetAddress.getAllByName(name)
            var plain: Socket? = null; var failure: IOException? = null
            for (address in addresses.take(4)) {
                val next = Socket(); track(next)
                try { next.connect(InetSocketAddress(address, port), 15_000 / minOf(addresses.size, 4)); plain = next; break }
                catch (error: IOException) { next.close(); failure = error }
            }
            if (plain == null) throw IOException("Could not connect to $name", failure)
            plain.soTimeout = 15_000; plain.tcpNoDelay = true
            val secure = HttpsURLConnection.getDefaultSSLSocketFactory().createSocket(plain, name, port, true) as SSLSocket
            secure.soTimeout = 15_000; secure.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(name, secure.session)) throw IOException("The certificate does not match $name")
            return secure
        }
    }
}
