package dev.tinycast.android

import dev.tinycast.android.extensions.ExtensionHttpClient
import dev.tinycast.android.extensions.extensionAddress
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ExtensionHttpTest {
    @get:Rule val english = EnglishText()
    private class Connection(private val source: InputStream, private val code: Int = 200,
                             private val location: String? = null) : HttpURLConnection(URL("https://fixture.example/body")) {
        val started = CountDownLatch(1)
        val disconnected = CountDownLatch(1)
        val sent = linkedMapOf<String,String>()
        val written = java.io.ByteArrayOutputStream()
        override fun setRequestProperty(key: String, value: String) { sent[key]=value }
        override fun getRequestProperty(key: String): String? = sent[key]
        override fun getOutputStream() = written
        override fun connect() = Unit
        override fun usingProxy() = false
        override fun disconnect() { disconnected.countDown() }
        override fun getResponseCode(): Int = code
        override fun getResponseMessage() = "Fixture"
        override fun getHeaderFields(): Map<String,List<String>> = mapOf("Content-Type" to listOf("text/plain"))
        override fun getHeaderField(name: String?): String? = if (name == "Location") location else null
        override fun getInputStream(): InputStream { started.countDown(); return source }
    }
    private fun await(latch: CountDownLatch) { assertTrue("Expected transport event", latch.await(5,TimeUnit.SECONDS)) }
    private suspend fun get(client: ExtensionHttpClient, headers: Map<String,String> = emptyMap(), limit: Int = 1024) =
        client.request("https://fixture.example/body", "GET", headers, null, limit)

    @Test fun absoluteDeadlineStopsAStreamThatKeepsDeliveringBytes() = runBlocking {
        val stream = object : InputStream() {
            override fun read(): Int { Thread.sleep(10); return 65 }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int { bytes[offset]=read().toByte(); return 1 }
        }
        val connection=Connection(stream)
        ExtensionHttpClient(deadlineMillis=200,connect={connection}).use { client ->
            val result=runCatching { withTimeout(5000) { get(client) } }
            assertTrue(result.exceptionOrNull() is IOException)
            assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("timed out"))
            await(connection.disconnected)
        }
    }
    @Test fun cancellationDisconnectsAReadThatIgnoresThreadInterruption() = runBlocking {
        lateinit var connection: Connection
        val stream=object:InputStream() {
            override fun read(): Int {
                while(connection.disconnected.count > 0) {
                    try { connection.disconnected.await(20,TimeUnit.MILLISECONDS) } catch (_:InterruptedException) { /* Deliberately uncooperative read. */ }
                }
                throw IOException("Transport closed")
            }
        }
        connection=Connection(stream)
        ExtensionHttpClient(connect={connection}).use { client ->
            val job=launch(Dispatchers.Default) { get(client) }
            withContext(Dispatchers.IO) { await(connection.started) }
            job.cancelAndJoin()
            withContext(Dispatchers.IO) { await(connection.disconnected) }
            assertTrue(job.isCancelled)
        }
    }
    @Test fun repeatedCommandScopeCancellationReleasesEveryTransport() = runBlocking {
        val started=kotlinx.coroutines.channels.Channel<Connection>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        ExtensionHttpClient(connect={
            lateinit var connection: Connection
            connection=Connection(object:InputStream() {
                override fun read():Int {
                    started.trySend(connection)
                    while(connection.disconnected.count>0) {
                        try { connection.disconnected.await(20,TimeUnit.MILLISECONDS) } catch (_:InterruptedException) { }
                    }
                    throw IOException("Transport closed")
                }
            })
            connection
        }).use { client ->
            repeat(12) {
                val scope=CoroutineScope(SupervisorJob()+Dispatchers.Default)
                val job=scope.launch { get(client) }
                val connection=withTimeout(5000) { started.receive() }
                scope.cancel(); job.join()
                withContext(Dispatchers.IO) { await(connection.disconnected) }
            }
        }
        started.close()
        Unit
    }
    @Test fun androidChoosesTheCompressionSoThatItCanUndoIt() = runBlocking {
        val connection=Connection(ByteArrayInputStream("body".toByteArray()))
        ExtensionHttpClient(connect={connection}).use { client -> get(client,mapOf("accept-encoding" to "gzip, br","Accept" to "text/plain")) }
        assertNull(connection.getRequestProperty("Accept-Encoding")); assertEquals("text/plain",connection.getRequestProperty("Accept"))
    }
    @Test fun aRequestForEveryItemOfALongListIsAnsweredAndExcessIsExplained() = runBlocking {
        val open=CountDownLatch(1)
        val client=ExtensionHttpClient(connect={ Connection(object:InputStream() {
            var sent=false
            override fun read(): Int { open.await(5,TimeUnit.SECONDS); return if(sent) -1 else { sent=true; 65 } }
            override fun read(bytes: ByteArray, offset: Int, length: Int): Int { val value=read(); if(value<0) return -1; bytes[offset]=value.toByte(); return 1 }
        }) })
        client.use {
            val results=(1..300).map { async(Dispatchers.Default) { runCatching { get(client) } } }
            while(results.none { it.isCompleted }) delay(5)
            open.countDown()
            val (answered,refused)=results.awaitAll().partition { it.isSuccess }
            assertTrue("${answered.size} answered",answered.size>=256)
            assertEquals(setOf("Too many requests at once. Try again."),refused.map { it.exceptionOrNull()?.message }.toSet())
        }
    }
    @Test fun boundedBodyAlwaysClosesTheConnection() = runBlocking {
        val connection=Connection(ByteArrayInputStream(ByteArray(20)))
        ExtensionHttpClient(connect={connection}).use { client ->
            assertTrue(runCatching { get(client,limit=10) }.exceptionOrNull() is IllegalArgumentException)
            await(connection.disconnected)
        }
    }
    /** Answers with a redirect first and a body second, and keeps what each connection was asked. */
    private fun redirected(status: Int, location: String, method: String, headers: Map<String,String>, body: ByteArray?): Pair<List<Pair<String,Connection>>, Result<String>> = runBlocking {
        val opened=mutableListOf<Pair<String,Connection>>()
        ExtensionHttpClient(connect={ uri ->
            (if(opened.isEmpty()) Connection(ByteArrayInputStream(byteArrayOf()),status,location) else Connection(ByteArrayInputStream("body".toByteArray()))).also { opened+=uri.toString() to it }
        }).use { client -> opened to runCatching { String(client.request("https://fixture.example/body",method,headers,body,1024).bytes) } }
    }
    @Test fun aRedirectToAnotherOriginLeavesKeysBehind() {
        val headers=mapOf("Accept" to "application/json","Authorization" to "test fixture","Cookie" to "test fixture","X-Api-Key" to "test fixture")
        for(next in listOf("https://fixture.example:444/next","https://other.example/next")) {
            val (opened,result)=redirected(302,next,"GET",headers,null)
            assertEquals("body",result.getOrThrow()); assertEquals(next,opened[1].first)
            assertEquals("test fixture",opened[0].second.sent["X-Api-Key"])
            assertEquals(setOf("User-Agent","Cache-Control","Accept"),opened[1].second.sent.keys)
        }
        assertEquals("test fixture",redirected(302,"/next","GET",headers,null).first[1].second.sent["Authorization"])
    }
    @Test fun aRedirectAfterAPostAsksForTheNextPageWithoutTheData() {
        val headers=mapOf("Content-Type" to "text/plain","Accept" to "text/html"); val body="data".toByteArray()
        for(status in listOf(301,302,303)) for(next in listOf("/next","https://other.example/next")) {
            val (opened,result)=redirected(status,next,"POST",headers,body)
            assertEquals("body",result.getOrThrow())
            assertEquals("data",opened[0].second.written.toString()); assertEquals("GET",opened[1].second.requestMethod)
            assertEquals("",opened[1].second.written.toString()); assertNull(opened[1].second.sent["Content-Type"])
        }
        assertEquals("DELETE",redirected(302,"/next","DELETE",headers,null).first[1].second.requestMethod)
        assertEquals("GET",redirected(303,"/next","DELETE",headers,null).first[1].second.requestMethod)
        val again=redirected(307,"/next","POST",headers,body).first[1].second
        assertEquals("POST data",again.requestMethod+" "+again.written)
        val (opened,result)=redirected(307,"https://other.example/next","POST",headers,body)
        assertEquals("A redirect to another host cannot send the request body again",result.exceptionOrNull()?.message); assertEquals(1,opened.size)
    }
    @Test fun addressesAsJavaScriptWritesThemAreAccepted() {
        for((written,used) in listOf(
            "https://a.example/x?q=a|b{c}^`d&e[]=1" to "https://a.example/x?q=a%7Cb%7Bc%7D%5E%60d&e[]=1",
            "https://a.example/a|b[1]/100%?50%25=5%" to "https://a.example/a%7Cb%5B1%5D/100%25?50%25=5%25",
            "https://[2001:db8::1]:8443/x[1]" to "https://[2001:db8::1]:8443/x%5B1%5D",
            "https://a.example/日本?q=é#a#b?c" to "https://a.example/日本?q=é#a%23b?c",
            "https://a.example" to "https://a.example", "/next page?a|b" to "/next%20page?a%7Cb",
            "//b.example/a\\b" to "//b.example/a%5Cb")) {
            assertEquals(used,extensionAddress(written)); java.net.URI(used)
        }
        assertEquals("https://fixture.example/a%7Cb",redirected(302,"/a|b","GET",emptyMap(),null).first[1].first)
        // Only the characters after the host are escaped, so an address can never point to another host than before.
        assertTrue(runCatching { java.net.URI(extensionAddress("https://a.example|b.example/")) }.isFailure)
    }
    @Test fun closingImmediatelyAfterCompletionKeepsTheSuccessfulResponse() = runBlocking {
        repeat(300) {
            val fixture = Connection(ByteArrayInputStream(byteArrayOf(42)))
            val response = ExtensionHttpClient(connect = { fixture }).use { client -> get(client) }
            assertArrayEquals(byteArrayOf(42), response.bytes)
        }
    }
    @Test fun completedResponseContainsNoLiveConnection() = runBlocking {
        val connection=Connection(ByteArrayInputStream("body".toByteArray()))
        ExtensionHttpClient(connect={connection}).use { client ->
            val response=get(client)
            assertEquals("body",String(response.bytes)); assertEquals(200,response.status)
            assertEquals(listOf("text/plain"),response.headers["Content-Type"])
            assertEquals(0,connection.disconnected.count.toInt())
        }
    }
    @Test fun plaintextIsRejectedBeforeCreatingATransport() = runBlocking {
        ExtensionHttpClient(connect={error("Must not open plaintext")}).use { client ->
            val failure=runCatching { client.request("http://fixture.example","GET",emptyMap(),null,1024) }.exceptionOrNull()
            assertTrue(failure is IllegalArgumentException)
        }
    }
}
