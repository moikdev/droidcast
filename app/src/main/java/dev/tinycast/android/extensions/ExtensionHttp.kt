package dev.tinycast.android.extensions

import dev.tinycast.android.KeptText
import dev.tinycast.android.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.Closeable
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal const val EXTENSION_USER_AGENT = "Droidcast Android/0.5.0-nightly"

/**
 * An address the way JavaScript writes it. Its URL parser leaves characters such as `|` alone that Java's refuses,
 * so those are escaped here. The host is never changed.
 */
internal fun extensionAddress(text: String): String {
    val start = Regex("^(?:[A-Za-z][A-Za-z0-9+.-]*:)?//[^/?#]*").find(text)?.value?.length ?: 0
    var part = '/'
    return buildString {
        append(text, 0, start)
        for (index in start until text.length) {
            val char = text[index]
            val allowed = when (char) {
                '%' -> index + 2 < text.length && (1..2).all { text[index + it].let { digit -> digit in '0'..'9' || digit in 'a'..'f' || digit in 'A'..'F' } }
                '#' -> (part != '#').also { part = '#' }
                '?' -> { if (part == '/') part = '?'; true }
                '[', ']' -> part != '/'
                else -> char > ' ' && char != '\u007f' && char !in "\"<>\\^`{|}"
            }
            if (allowed) append(char) else append('%').append(char.code.toString(16).uppercase().padStart(2, '0'))
        }
    }
}

/** Headers that say what is wanted or sent. Only these go to another host after a redirect; any other can hold a key. */
private val PORTABLE_HEADERS = setOf("accept", "accept-language", "cache-control", "content-language", "content-type", "range", "user-agent")

/** Immutable response: the connection is always closed before it reaches its caller. */
data class ExtensionHttpResponse(val status: Int, val message: String, val url: String,
                                 val headers: Map<String, List<String>>, val bytes: ByteArray)

/** Bounded process-wide workers. Closing a command cancels its queued/running requests. */
internal class ExtensionHttpClient(
    private val deadlineMillis: Long = 45_000,
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection }
) : Closeable {
    // Node sends any number of requests at once, and commands ask for one per item of a list.
    private val workers = pool("extension-http", 8, 256)
    // disconnect() can itself block in a platform implementation. Never call it on
    // the UI thread or deadline scheduler; those threads must remain responsive.
    private val closers = pool("extension-http-close", 4, 320)
    private val timer = ScheduledThreadPoolExecutor(1) { task -> Thread(task, "extension-http-deadline").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private val cancellations = ConcurrentHashMap.newKeySet<() -> Unit>()
    private val closed = AtomicBoolean(false)

    init { require(deadlineMillis > 0) }

    suspend fun request(url: String, method: String, headers: Map<String, String>, body: ByteArray?, limit: Int): ExtensionHttpResponse =
        suspendCancellableCoroutine { continuation ->
            require(limit > 0)
            val terminal = AtomicBoolean(false)
            val connection = AtomicReference<HttpURLConnection?>()
            val scheduled = AtomicReference<ScheduledFuture<*>?>()
            val work = AtomicReference<FutureTask<Unit>?>()
            fun disconnect() {
                connection.getAndSet(null)?.let { current ->
                    // Capacity exceeds the maximum number of outstanding requests.
                    runCatching { closers.execute { runCatching { current.disconnect() } } }
                }
            }
            fun stop() {
                work.get()?.let { it.cancel(true); workers.remove(it) }
                scheduled.getAndSet(null)?.cancel(false)
                disconnect()
            }
            val cancel: () -> Unit = {
                if (terminal.compareAndSet(false, true)) {
                    stop()
                    continuation.cancel(CancellationException("Extension request cancelled"))
                }
            }
            cancellations.add(cancel)
            continuation.invokeOnCancellation { cancel(); cancellations.remove(cancel) }
            val task = FutureTask<Unit> {
                fun checkActive() {
                    if (terminal.get() || !continuation.isActive || Thread.currentThread().isInterrupted) throw CancellationException()
                }
                try {
                    var target = URI(extensionAddress(url))
                    var verb = method; var sent = headers; var payload = body
                    for (redirect in 0 until 6) {
                        checkActive()
                        require(target.scheme == "https" && !target.host.isNullOrBlank()) { "Only HTTPS requests are supported" }
                        val current = connect(target)
                        connection.set(current)
                        var response: ExtensionHttpResponse? = null
                        try {
                            checkActive()
                            current.connectTimeout = minOf(15_000L, deadlineMillis).toInt()
                            current.readTimeout = minOf(25_000L, deadlineMillis).toInt()
                            current.instanceFollowRedirects = false; current.useCaches = false; current.requestMethod = verb
                            current.setRequestProperty("User-Agent", EXTENSION_USER_AGENT)
                            current.setRequestProperty("Cache-Control", "no-cache")
                            // Extensions expect a body that is already unpacked. Android only does that when it asks for gzip itself.
                            sent.forEach { (key, value) -> if (!key.equals("Accept-Encoding", true)) current.setRequestProperty(key, value) }
                            if (payload != null && verb !in listOf("GET", "HEAD")) {
                                current.doOutput = true
                                current.outputStream.use { it.write(payload) }
                            }
                            checkActive()
                            val status = current.responseCode
                            if (status in listOf(301, 302, 303, 307, 308)) {
                                val next = target.resolve(extensionAddress(current.getHeaderField("Location") ?: error("Invalid redirect")))
                                val sameOrigin = next.scheme == target.scheme && next.host.equals(target.host, true) &&
                                    (if (next.port < 0) 443 else next.port) == (if (target.port < 0) 443 else target.port)
                                // As in fetch: these answers ask for the next page, not for the same data again.
                                if (if (status == 303) verb !in listOf("GET", "HEAD") else status in 301..302 && verb == "POST") {
                                    verb = "GET"; payload = null
                                    sent = sent.filterKeys { !it.startsWith("Content-", true) }
                                }
                                require(sameOrigin || payload == null) { "A redirect to another host cannot send the request body again" }
                                if (!sameOrigin) sent = sent.filterKeys { it.lowercase(java.util.Locale.ROOT) in PORTABLE_HEADERS }
                                target = next
                            } else {
                                val stream = if (status >= 400) current.errorStream else current.inputStream
                                val bytes = stream?.use { input ->
                                    val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(8192)
                                    while (true) {
                                        checkActive()
                                        val count = input.read(buffer)
                                        if (count < 0) break
                                        requireSaid(count <= limit - out.size()) { KeptText(R.string.extensions_response_exceeds_the_download_limit) }
                                        out.write(buffer, 0, count)
                                    }
                                    out.toByteArray()
                                } ?: byteArrayOf()
                                checkActive()
                                response = ExtensionHttpResponse(status, current.responseMessage.orEmpty(), current.url.toString(),
                                    current.headerFields.filterKeys { it != null }.mapValues { it.value.toList() }, bytes)
                            }
                        } finally {
                            // Leave it published until disconnect returns so cancellation or
                            // the absolute deadline can still unblock a slow platform close.
                            runCatching { current.disconnect() }
                            connection.compareAndSet(current, null)
                        }
                        response?.let { completed ->
                            if (terminal.compareAndSet(false, true)) continuation.resumeWith(Result.success(completed))
                            return@FutureTask
                        }
                    }
                    throw HostFailure(KeptText(R.string.extensions_too_many_redirects))
                } catch (failure: Throwable) {
                    if (terminal.compareAndSet(false, true)) continuation.resumeWith(Result.failure(failure))
                } finally {
                    scheduled.getAndSet(null)?.cancel(false)
                    cancellations.remove(cancel)
                }
            }
            work.set(task)
            try {
                check(!closed.get()) { "HTTP client closed" }
                scheduled.set(timer.schedule({
                    if (terminal.compareAndSet(false, true)) {
                        stop(); cancellations.remove(cancel)
                        continuation.resumeWith(Result.failure(ConnectionFailure(KeptText(R.string.extensions_extension_request_timed_out_try_again))))
                    }
                }, deadlineMillis, TimeUnit.MILLISECONDS))
                if (!terminal.get()) {
                    try { workers.execute(task) } catch (_: RejectedExecutionException) { throw ConnectionFailure(KeptText(R.string.extensions_too_many_requests_at_once_try_again)) }
                } else stop()
            } catch (failure: Throwable) {
                if (terminal.compareAndSet(false, true)) { stop(); continuation.resumeWith(Result.failure(failure)) }
                cancellations.remove(cancel)
            }
        }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            // A completed request can remove its callback while close is iterating.
            for (cancel in cancellations) cancel()
            workers.shutdownNow(); timer.shutdownNow(); closers.shutdown()
        }
    }
    private fun pool(name: String, threads: Int, queue: Int) = ThreadPoolExecutor(threads, threads, 10, TimeUnit.SECONDS,
        ArrayBlockingQueue(queue), { task -> Thread(task, name).apply { isDaemon = true } })
}

object ExtensionHttp {
    private val client = ExtensionHttpClient()
    suspend fun request(url: String, method: String = "GET", headers: Map<String, String> = emptyMap(), body: ByteArray? = null,
                        limit: Int = 32 * 1024 * 1024) = client.request(url, method, headers, body, limit)
    internal suspend fun fetch(envelope: org.json.JSONObject) = client.fetch(envelope)

    suspend fun download(url: String, limit: Int = 32 * 1024 * 1024): ByteArray {
        val response = request(url, limit = limit)
        checkSaid(response.status in 200..299) { KeptText(R.string.extensions_store_request_failed_http_try_again, response.status) }
        return response.bytes
    }
}
