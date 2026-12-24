package dev.tinycast.android

import dev.tinycast.android.extensions.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataInputStream
import java.io.File
import java.io.FileNotFoundException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import kotlin.concurrent.thread

class ExtensionHostApis2Test {
    @get:Rule val temporary = TemporaryFolder()
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun zlibError(method: String, input: ByteArray, limit: Int = ExtensionZlib.LIMIT) =
        assertThrows(NodeError::class.java) { ExtensionZlib.call(method, input, limit) }

    @Test fun zlibReadsKnownDataAndItsOwnOutput() {
        val text = "café 🌱 ".repeat(5000).toByteArray()
        for ((write, read) in listOf("gzip" to "gunzip", "deflate" to "inflate", "deflateRaw" to "inflateRaw")) {
            val small = ExtensionZlib.call(write, text)
            assertTrue(small.size < text.size / 20); assertArrayEquals(write, text, ExtensionZlib.call(read, small))
            assertEquals(0, ExtensionZlib.call(read, ExtensionZlib.call(write, ByteArray(0))).size)
        }
        // Written by Python's zlib and by Google's brotli tool.
        assertEquals("hello", ExtensionZlib.call("inflate", hex("789ccb48cdc9c90700062c0215")).decodeToString())
        assertEquals("hello", ExtensionZlib.call("inflateRaw", hex("cb48cdc9c90700")).decodeToString())
        assertEquals("hello", ExtensionZlib.call("brotliDecompress", hex("0b028068656c6c6f03")).decodeToString())
        // This one uses Brotli's built-in dictionary.
        assertEquals("The quick brown fox jumps over the lazy dog, because the government of the United States said so. ".repeat(20),
            ExtensionZlib.call("brotliDecompress", hex("1fa707a08dd446777328956f6154608323d201a5f442765279c0453f139e69a32e8087aca5133f45ea208626e4b4549700d7fc87ab9ba3b1326c00bce9008b0106")).decodeToString())
    }

    @Test fun brokenOrHugeCompressedDataFailsWithANodeCode() {
        for ((write, read) in listOf("gzip" to "gunzip", "deflate" to "inflate", "deflateRaw" to "inflateRaw")) {
            val good = ExtensionZlib.call(write, ByteArray(100_000))
            assertEquals("ERR_BUFFER_TOO_LARGE", zlibError(read, good, 50_000).code)
            assertEquals(read, "Z_BUF_ERROR", zlibError(read, good.copyOf(good.size / 2)).code)
            assertEquals("Z_BUF_ERROR", zlibError(read, ByteArray(0)).code)
        }
        assertEquals("Z_DATA_ERROR", zlibError("gunzip", "not compressed".toByteArray()).code)
        assertEquals("Z_DATA_ERROR", zlibError("inflate", "not compressed".toByteArray()).code)
        assertEquals("Z_DATA_ERROR", zlibError("brotliDecompress", ByteArray(40) { -1 }).code)
        val deflater = java.util.zip.Deflater().apply { setDictionary("fixture".toByteArray()); setInput("fixture words".toByteArray()); finish() }
        val needsDictionary = ByteArray(100).let { it.copyOf(deflater.deflate(it)) }; deflater.end()
        assertEquals("Z_NEED_DICT", zlibError("inflate", needsDictionary).code)
        assertThrows(IllegalArgumentException::class.java) { ExtensionZlib.call("gzip", ByteArray(11), 10) }
        assertTrue(assertThrows(IllegalStateException::class.java) { ExtensionZlib.call("brotliCompress", ByteArray(1)) }.message!!.startsWith("zlib.brotliCompress is not supported"))
    }

    @Test fun toastsKeepOnlyUsableBoundedButtons() {
        val toast = ExtensionToast.parse(3, JSONObject("""{"style":"FAILURE","title":" ${"t".repeat(400)}","message":"m",
            "primaryAction":{"title":"Retry","token":"toast-1:primary"},"secondaryAction":{"title":"No token"}}"""))
        assertEquals(listOf(3, "failure", 300, listOf("Retry")), listOf(toast.id, toast.style, toast.title.length, toast.actions.map { it.title }))
        assertEquals("toast-1:primary", toast.actions.single().token)
        assertEquals("a · b", ExtensionToast.parse(1, JSONObject("""{"title":"a","message":"b"}""")).text)
        val odd = ExtensionToast.parse(1, JSONObject("""{"title":7,"primaryAction":{"title":" ","token":"x"},"secondaryAction":{"title":"x","token":"${"y".repeat(101)}"}}"""))
        assertEquals("", odd.text); assertTrue(odd.actions.isEmpty())
        assertTrue(ExtensionToast.parse(1, null).actions.isEmpty())
    }

    @Test fun anExtensionOpensOnlyItsOwnFilesWhileInstalled() {
        val files = temporary.root.canonicalFile
        fun file(path: String) = File(files, path).apply { parentFile!!.mkdirs(); writeText(path) }
        val saved = file("extension-data/one/Downloads/a b.png"); val asset = file("extensions/one/assets/icon.png")
        val other = file("extension-data/two/secret"); file("extensions/two/package.json"); val outside = file("palette.db"); val near = file("extension-data/one-more/x")
        fun id(path: String) = ExtensionFiles.documentId(files, "one", path)
        assertEquals("data/one/Downloads/a b.png", id(saved.path)); assertEquals("package/one/assets/icon.png", id(asset.path))
        assertEquals("data/one", id(saved.parentFile!!.parent!!))
        for (known in listOf(saved, asset)) assertEquals(known, ExtensionFiles.find(files, id(known.path)))
        for (path in listOf(other.path, outside.path, near.path, files.path, saved.parent + "/../../two/secret", "/etc/hosts", ""))
            assertThrows(path, IllegalArgumentException::class.java) { id(path) }
        assertThrows(FileNotFoundException::class.java) { id(saved.path + "x") }
        java.nio.file.Files.createSymbolicLink(File(saved.parentFile, "link").toPath(), other.toPath())
        assertThrows(IllegalArgumentException::class.java) { id(saved.parent + "/link") }
        for (bad in listOf("data/one/Downloads/link", "data/one/../two/secret", "data/one/../../palette.db", "data/../one", "data/", "data", "", "other/one/x", "data/three/x", "data/one/missing"))
            assertThrows(bad, FileNotFoundException::class.java) { ExtensionFiles.find(files, bad) }
        File(files, "extensions/one").deleteRecursively()
        assertThrows("Uninstalled", FileNotFoundException::class.java) { ExtensionFiles.find(files, "data/one/Downloads/a b.png") }
    }

    @Test fun webSocketAddressesAndHeadersAreChecked() {
        val plain = ExtensionWebSocketRequest("wss://example.com")
        assertEquals(listOf("example.com", 443, "/"), listOf(plain.host, plain.port, plain.path))
        assertEquals("/a?b=c", ExtensionWebSocketRequest("wss://example.com:8443/a?b=c#d").path)
        fun rejected(url: String = "wss://example.com", protocols: List<String> = emptyList(), headers: Map<String, String> = emptyMap()) =
            assertThrows("$url $protocols $headers", IllegalArgumentException::class.java) { ExtensionWebSocketRequest(url, protocols, headers) }
        for (url in listOf("ws://example.com", "https://example.com", "http://example.com", "file:///x", "", "wss://")) assertTrue(url, rejected(url).message!!.contains("WebSocket"))
        for (url in listOf("wss:///x", "wss://example.com:99999", "wss://example.com/a b", "wss://example.com/\r\nHost: evil", "wss://example.com/" + "a".repeat(9000))) rejected(url)
        for (protocols in listOf(listOf("a", "a"), listOf("a b"), listOf(""), listOf("a\r\nX: y"))) rejected(protocols = protocols)
        for (headers in listOf(mapOf("Host" to "evil"), mapOf("Sec-WebSocket-Key" to "x"), mapOf("X" to "a\r\nY: b"), mapOf("X\n" to "a"), mapOf("X" to "é"), mapOf("X" to "a".repeat(17_000)))) rejected(headers = headers)
    }

    /** A loopback server without TLS. The device tests cover TLS. */
    private class Server(val answer: (key: String) -> String = { "Sec-WebSocket-Accept: ${accept(it)}\r\n" }, val status: String = "101 Switching Protocols",
                         val talk: Server.(DataInputStream) -> Unit) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        lateinit var socket: Socket; val request = StringBuffer(); @Volatile var failure: Throwable? = null
        private val worker = thread(isDaemon = true) {
            try {
                socket = server.accept(); val input = DataInputStream(socket.getInputStream())
                while (!request.endsWith("\r\n\r\n")) request.append(input.read().toChar())
                val key = Regex("Sec-WebSocket-Key: (\\S+)").find(request)!!.groupValues[1]
                socket.getOutputStream().write("HTTP/1.1 $status\r\nUpgrade: WebSocket\r\nConnection: keep-alive, Upgrade\r\n${answer(key)}\r\n".toByteArray())
                talk(input)
            } catch (error: Throwable) { failure = error }
        }
        fun write(vararg bytes: Int) = socket.getOutputStream().run { write(ByteArray(bytes.size) { bytes[it].toByte() }); flush() }
        fun write(opcode: Int, bytes: ByteArray, final: Boolean = true) {
            val length = when { bytes.size < 126 -> byteArrayOf(bytes.size.toByte()); bytes.size < 65536 -> byteArrayOf(126, (bytes.size shr 8).toByte(), bytes.size.toByte())
                else -> byteArrayOf(127, 0, 0, 0, 0, (bytes.size shr 24).toByte(), (bytes.size shr 16).toByte(), (bytes.size shr 8).toByte(), bytes.size.toByte()) }
            socket.getOutputStream().run { write(opcode or if (final) 0x80 else 0); write(length); write(bytes); flush() }
        }
        /** One frame from the client, which must be masked. */
        fun read(input: DataInputStream): Pair<Int, ByteArray> {
            val opcode = input.readUnsignedByte() and 0x0f; val second = input.readUnsignedByte()
            check(second and 0x80 != 0) { "Unmasked client frame" }
            val length = when (val short = second and 0x7f) { 126 -> input.readUnsignedShort(); 127 -> input.readLong().toInt(); else -> short }
            val mask = ByteArray(4).also(input::readFully); val bytes = ByteArray(length).also(input::readFully)
            return opcode to ByteArray(length) { (bytes[it].toInt() xor mask[it % 4].toInt()).toByte() }
        }
        fun client(request: ExtensionWebSocketRequest = ExtensionWebSocketRequest("wss://example.test/live?x=1"), limit: Int = 1024 * 1024) =
            ExtensionWebSocket(request, limit) { _, _, track -> Socket(server.inetAddress, server.localPort).also(track) }
        override fun close() { worker.join(5000); assertFalse("Server still waiting", worker.isAlive); server.close(); runCatching { socket.close() }; failure?.let { throw it } }
        companion object { fun accept(key: String): String = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray())) }
    }
    private fun text(event: ExtensionWebSocket.Event) = (event as ExtensionWebSocket.Message).let { assertFalse(it.binary); it.bytes.decodeToString() }
    private fun closed(event: ExtensionWebSocket.Event) = (event as ExtensionWebSocket.Closed).let { listOf(it.code, it.abnormal) }

    @Test(timeout = 20_000) fun messagesPingsAndTheClosingHandshakeWork() {
        val large = ByteArray(70_000) { it.toByte() }
        Server({ "Sec-WebSocket-Accept: ${Server.accept(it)}\r\nSec-WebSocket-Protocol: two\r\n" }) { input ->
            assertEquals(1 to "hé 🌱", read(input).let { it.first to it.second.decodeToString() })
            read(input).let { assertEquals(2, it.first); assertArrayEquals(large, it.second) }
            write(1, "first ".toByteArray(), final = false); write(9, byteArrayOf(5)); write(0, "é".toByteArray().copyOf(1), final = false); write(0, "é".toByteArray().copyOfRange(1, 2))
            assertEquals("Pong" to 5, read(input).let { (if (it.first == 10) "Pong" else "?") to it.second.single().toInt() })
            write(2, large)
            read(input).let { assertEquals(9, it.first); write(10, it.second) }
            write(8, byteArrayOf(0x0f, 0xa1.toByte()) + "bye".toByteArray())
            assertEquals(8, read(input).first)
        }.use { server ->
            val client = server.client(ExtensionWebSocketRequest("wss://example.test/live?x=1", listOf("one", "two"), mapOf("Authorization" to "Bearer x")))
            assertEquals("two", client.open())
            assertTrue(server.request.startsWith("GET /live?x=1 HTTP/1.1\r\nHost: example.test\r\n") && "Authorization: Bearer x\r\n" in server.request && "Protocol: one, two\r\n" in server.request)
            client.send(false, "hé 🌱".toByteArray()); client.send(true, large)
            assertEquals("first é", text(client.receive()))
            assertArrayEquals(large, (client.receive() as ExtensionWebSocket.Message).bytes)
            val pong = client.ping()
            val end = client.receive() as ExtensionWebSocket.Closed
            assertTrue(pong.isCompleted && pong.getCompletionExceptionOrNull() == null)
            assertEquals(listOf(4001, "bye", false), listOf(end.code, end.reason, end.abnormal))
            assertThrows(java.io.IOException::class.java) { client.send(false, ByteArray(1)) }
        }
    }

    @Test(timeout = 20_000) fun aServerThatBreaksTheProtocolIsCutOff() {
        val frames = listOf<Server.() -> Unit>(
            { write(0xc1, 0) }, { write(0x81, 0x80, 1, 2, 3, 4) }, { write(0x83, 0) }, { write(0x80, 0) }, { write(0x09, 0) }, { write(0x89, 126, 0, 126) }, // RSV, masked, unknown, stray continuation, split ping, long ping.
            { write(1, byteArrayOf(-1)) }, { write(0x82, 127, 0x7f, -1, -1, -1, -1, -1, -1, -1) }, { write(0x82, 127, -1, -1, -1, -1, -1, -1, -1, -1) }, // Bad UTF-8, huge and negative lengths.
            { write(8, byteArrayOf(1)) }, { write(8, byteArrayOf(3, 0xed.toByte())) }, { write(1, ByteArray(0), final = false); write(1, ByteArray(0)) },
            { write(2, ByteArray(60), final = false); write(0, ByteArray(60)) })
        frames.forEachIndexed { index, send ->
            Server { input -> send(); assertEquals("frame $index", 8, read(input).first) }.use { server ->
                val client = server.client(limit = 100); client.open()
                assertEquals("frame $index", listOf(1006, true), closed(client.receive()))
            }
        }
        Server { socket.close() }.use { val client = it.client(); client.open(); assertEquals(listOf(1006, true), closed(client.receive())) }
    }

    @Test(timeout = 20_000) fun onlyACorrectAnswerOpensTheConnection() {
        val answers = listOf<(String) -> String>({ "" }, { "Sec-WebSocket-Accept: wrong\r\n" }, { "Sec-WebSocket-Accept: ${Server.accept(it)}\r\nSec-WebSocket-Protocol: other\r\n" },
            { "Sec-WebSocket-Accept: ${Server.accept(it)}\r\nSec-WebSocket-Extensions: permessage-deflate\r\n" }, { "X: ${"y".repeat(17_000)}\r\n" })
        for (answer in answers) Server(answer) { }.use { server -> assertThrows(java.io.IOException::class.java) { server.client().open() } }
        Server(status = "403 Forbidden") { }.use { server ->
            assertEquals("The server refused the WebSocket connection (HTTP 403)", assertThrows(java.io.IOException::class.java) { server.client().open() }.message)
        }
    }

    private fun spec() = JSONArray().put(JSONObject().put("url", "wss://example.test").put("protocols", JSONArray()).put("headers", JSONObject()))
    @Test(timeout = 20_000) fun closingTheCommandEndsWaitingSockets() = runBlocking {
        Server { input -> assertEquals(-1, input.read()) }.use { server ->
            val sockets = ExtensionWebSockets { server.client() }
            val id = (sockets.call("open", spec()) as JSONObject).getInt("id")
            val waiting = async { sockets.call("receive", JSONArray().put(id)) as JSONObject }
            delay(100); assertTrue(waiting.isActive)
            sockets.close()
            assertEquals(1006, waiting.await().getInt("code"))
            for (method in listOf("receive", "send", "ping")) assertTrue(method, runCatching { sockets.call(method, if (method == "receive") JSONArray().put(id) else JSONArray().put(JSONObject().put("id", id).put("text", "x"))) }.isFailure)
            assertTrue(runCatching { sockets.call("open", spec()) }.exceptionOrNull()!!.message!!.contains("session has ended"))
        }
    }

    @Test(timeout = 20_000) fun aSilentServerTimesOutAndCloseIsAnswered() = runBlocking {
        ServerSocket(0, 16, InetAddress.getLoopbackAddress()).use { silent ->
            val sockets = ExtensionWebSockets(200) { ExtensionWebSocket(it) { _, _, track -> Socket(silent.inetAddress, silent.localPort).also(track) } }
            repeat(9) { assertEquals("Attempts free their place", "The WebSocket connection timed out", runCatching { sockets.call("open", spec()) }.exceptionOrNull()?.message) }
        }
        Server { input -> assertEquals(listOf<Any>(8, 3000, "done"), read(input).let { listOf(it.first, (it.second[0].toInt() and 255 shl 8) or (it.second[1].toInt() and 255), it.second.decodeToString(2)) }); write(8, byteArrayOf(0x0b, 0xb8.toByte())) }.use { server ->
            val sockets = ExtensionWebSockets { server.client() }
            val id = (sockets.call("open", spec()) as JSONObject).getInt("id")
            val waiting = async { sockets.call("receive", JSONArray().put(id)) as JSONObject }
            sockets.call("close", JSONArray().put(JSONObject().put("id", id).put("code", 3000).put("reason", "done")))
            waiting.await().let { assertEquals(3000, it.getInt("code")); assertFalse(it.getBoolean("abnormal")) }
        }
    }
}
