package dev.tinycast.android

import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.HttpRetryException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import javax.net.ssl.SSLException

/** The only code that talks to an AI provider. It never logs, follows redirects or retries by itself. */
internal class AiClient(private val endpoint: AiEndpoint, private val key: String?,
                        private val connectMillis: Int = 15_000, private val readMillis: Int = 90_000,
                        private val totalMillis: Long = 15 * 60_000L, private val listMillis: Int = 30_000) {

    suspend fun models(): List<AiModel> = exchange(endpoint.modelsUrl, null, minOf(readMillis, listMillis), minOf(totalMillis, listMillis.toLong())) { connection, deadline ->
        AiProtocol.models(String(read(connection.inputStream, MAX_MODELS_BYTES, deadline), Charsets.UTF_8))
    }

    /** [update] receives the whole reply so far and [searched] its web searches, and always their last state before this returns or fails. */
    suspend fun reply(request: AiRequest, searched: suspend (List<AiSearchUse>) -> Unit = {}, update: suspend (String) -> Unit): AiOutcome =
        exchange(if (AiResponses.uses(request)) endpoint.responsesUrl else endpoint.chatUrl, withContext(Dispatchers.Default) { body(request) }) { connection, deadline ->
            if (connection.contentType?.substringBefore(';')?.trim()?.equals("text/event-stream", true) != true)
                throw AiFailure(R.string.ai_this_address_didnt_answer_with_an_ai_reply)
            val reply = AiReply(endpoint.format, key, AiResponses.uses(request))
            var shown = ""
            var searches = emptyList<AiSearchUse>()
            suspend fun show() { reply.searches.let { if (it != searches) { searches = it; searched(it) } }; val text = reply.text(); if (text != shown) { shown = text; update(text) } }
            try {
                val parser = SseParser(reply::event)
                val reader = InputStreamReader(connection.inputStream, Charsets.UTF_8)
                val buffer = CharArray(8192)
                var received = 0L
                var next = 0L
                while (!reply.done) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    currentCoroutineContext().ensureActive()
                    received += count
                    if (received > MAX_STREAM_CHARS) throw AiFailure(R.string.ai_the_provider_sent_too_much_data_so_droidcast)
                    if (System.nanoTime() > deadline) throw AiFailure(R.string.ai_this_reply_took_too_long_so_droidcast)
                    parser.accept(buffer, count)
                    if (System.nanoTime() >= next || reply.searches != searches) { show(); next = System.nanoTime() + UPDATE_NANOS + shown.length * UPDATE_NANOS_PER_CHAR }
                }
                reply.finish()
            } catch (failure: IOException) {
                currentCoroutineContext().ensureActive()
                throw if (failure is SocketTimeoutException) failure else AiFailure(R.string.ai_the_connection_was_lost_before_the_reply)
            } finally { if (currentCoroutineContext().isActive) show() }
        }

    private fun body(request: AiRequest): ByteArray = try { (if (AiResponses.uses(request)) AiResponses.body(request) else AiProtocol.body(endpoint.format, request)).toByteArray() }
        catch (_: OutOfMemoryError) { throw AiFailure(R.string.ai_there_isnt_enough_memory_to_send_these_files) }

    private suspend fun <T> exchange(url: String, body: ByteArray?, readMillis: Int = this.readMillis, totalMillis: Long = this.totalMillis,
                                     receive: suspend (HttpURLConnection, Long) -> T): T = coroutineScope {
        val connection = URL(url).openConnection() as HttpURLConnection
        // A blocked read ignores coroutine cancellation, so closing the socket is what ends it.
        val closer = launch(Dispatchers.IO, CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { withContext(NonCancellable + Dispatchers.IO) { connection.disconnect() } } }
        try {
            withContext(Dispatchers.IO) {
                val deadline = System.nanoTime() + totalMillis * 1_000_000
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = connectMillis
                connection.readTimeout = readMillis
                AiProtocol.headers(endpoint.format, key).forEach(connection::setRequestProperty)
                if (body != null) {
                    connection.requestMethod = "POST"
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.setRequestProperty("Accept", "text/event-stream")
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                if (status != 200) {
                    val detail = try { String(read(connection.errorStream, MAX_ERROR_BYTES, System.nanoTime() + ERROR_NANOS, cut = true), Charsets.UTF_8) }
                        catch (_: IOException) { "" }
                    throw AiFailure(AiErrors.http(status, connection.getHeaderField("Retry-After"), detail, key), refused = status in setOf(400, 404, 413, 415, 422))
                }
                receive(connection, deadline)
            }
        } catch (failure: AiFailure) {
            // Closing the socket to stop a reply can look like a reply that was cut off.
            currentCoroutineContext().ensureActive()
            throw failure
        } catch (failure: IOException) {
            currentCoroutineContext().ensureActive()
            throw AiFailure(when (failure) {
                // Some platforms report a 401 this way when the request body was streamed.
                is HttpRetryException -> AiErrors.http(failure.responseCode(), null, "", key)
                is SocketTimeoutException -> KeptText(R.string.ai_took_too_long_to_answer_try_again, endpoint.host)
                is SSLException -> KeptText(R.string.ai_couldnt_make_a_secure_connection_to, endpoint.host)
                else -> KeptText(R.string.ai_couldnt_reach_check_your_connection_and_the, endpoint.host)
            })
        } finally { closer.cancel() }
    }

    private fun read(stream: InputStream?, limit: Int, deadline: Long, cut: Boolean = false): ByteArray {
        if (stream == null) return ByteArray(0)
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) return result.toByteArray()
            if (System.nanoTime() > deadline) throw SocketTimeoutException()
            if (result.size() + count > limit) {
                if (cut) return result.apply { write(buffer, 0, limit - size()) }.toByteArray()
                throw AiFailure(R.string.ai_the_model_list_is_too_long_to_read_type_the)
            }
            result.write(buffer, 0, count)
        }
    }

    private companion object {
        const val MAX_MODELS_BYTES = 4_000_000
        const val MAX_ERROR_BYTES = 8_000
        const val MAX_STREAM_CHARS = 8_000_000L
        const val ERROR_NANOS = 5_000_000_000L
        const val UPDATE_NANOS = 60_000_000L
        // Every update lays out the whole reply again, so a long one is shown less often.
        const val UPDATE_NANOS_PER_CHAR = 10_000L
    }
}
