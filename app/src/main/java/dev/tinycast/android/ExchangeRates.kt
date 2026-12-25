package dev.tinycast.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.net.ssl.HttpsURLConnection

/** Units of a currency for one US dollar, and the day the source gives for it. */
internal data class Quote(val perDollar: Double, val date: LocalDate)

/** Both requests are fixed: neither contains the amount, the currencies or anything else that was typed. */
internal enum class RateFeed(val source: String, val url: String, val lifetime: Long) {
    FIAT("Frankfurter", "https://api.frankfurter.dev/v2/rates?base=USD", 24 * 3_600_000L),
    CRYPTO("CoinLore", "https://api.coinlore.net/api/v2/price/?vs=usd&ids=" + Currencies.coins.joinToString(",") { it.first.coinId!! }, 3_600_000L);

    /** Keeps only well-formed, positive, dated prices for known currencies. Throws when none are left. */
    fun parse(body: String, today: LocalDate): Map<String, Quote> {
        val quotes = mutableMapOf<String, Quote>()
        fun add(code: String, perDollar: Double, date: LocalDate) {
            if (perDollar.isFinite() && perDollar > 0 && !date.isAfter(today.plusDays(1))) quotes[code] = Quote(perDollar, date)
        }
        when (this) {
            FIAT -> JSONArray(body).let { rows ->
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val code = row.optString("quote")
                    if (row.optString("base") != "USD" || code == "USD" || Currencies.find(code)?.takeIf { it.feed == FIAT && it.code == code } == null) continue
                    add(code, row.optDouble("rate"), runCatching { LocalDate.parse(row.optString("date")) }.getOrNull() ?: continue)
                }
            }
            CRYPTO -> JSONObject(body).let { json ->
                val date = OffsetDateTime.parse(json.getJSONObject("meta").getString("synced_at")).withOffsetSameInstant(ZoneOffset.UTC).toLocalDate()
                val data = json.getJSONObject("data")
                for ((coin, _) in Currencies.coins) {
                    val row = data.optJSONObject(coin.coinId!!)?.takeIf { it.optString("symbol") == coin.code } ?: continue
                    add(coin.code, 1 / (row.optJSONObject("prices")?.optDouble("USD") ?: continue), date)
                }
            }
        }
        check(quotes.isNotEmpty()) { "No usable rates" }
        return quotes
    }
}

/**
 * Rates for typed sums and conversions, cached on disk. Nothing is read or requested until a card asks through [refresh].
 * State is confined to the main thread; files, network and parsing run on [io].
 */
internal class ExchangeRates(private val directory: File, private val scope: CoroutineScope, private val io: CoroutineDispatcher = Dispatchers.IO) {
    var now: () -> Long = System::currentTimeMillis
    var fetch: suspend (RateFeed) -> String = ::download
    var timeout = TIMEOUT

    private data class Entry(val quotes: Map<String, Quote>? = null, val fetchedAt: Long = 0, val loading: Boolean = false,
                             val failedAt: Long = 0, val retryDelay: Long = 0) {
        fun fresh(feed: RateFeed, now: Long) = quotes != null && now - fetchedAt in 0 until feed.lifetime
        /** A clock moved backwards ends the wait too. */
        fun waiting(now: Long) = now - failedAt in 0 until retryDelay
        fun pending(feed: RateFeed, now: Long) = loading || (!fresh(feed, now) && !waiting(now))
    }
    private var entries by mutableStateOf<Map<RateFeed, Entry>?>(null)

    sealed interface State {
        data object Pending : State
        data class Failed(val offline: Boolean) : State
        /** [current] is false when an update failed and these are the saved rates. */
        data class Ready(val current: Boolean) : State
    }

    private var checks by mutableIntStateOf(0)
    private var asked: Triple<String, Any?, Int>? = null
    private var askedAt = 0L

    /** When [query] was asked. It moves only with new rates or [recheck], so that time alone never changes a card under its open Actions menu. */
    fun askedAt(query: String): Long {
        val key = Triple(query, entries, checks)
        if (asked != key) { asked = key; askedAt = now() }
        return askedAt
    }
    /** Looks at the age of the rates again, for a query still on screen when the palette returns. */
    fun recheck() { checks++ }

    /** The rates that are loaded, whatever their age. [state] says whether they may be used. */
    val loaded: Map<RateFeed, Map<String, Quote>> get() = entries.orEmpty().mapNotNull { (feed, entry) -> entry.quotes?.let { feed to it } }.toMap()

    fun state(feeds: Set<RateFeed>, time: Long): State {
        if (feeds.isEmpty()) return State.Ready(true)
        val known = entries ?: return State.Pending
        if (feeds.any { known.getValue(it).pending(it, time) }) return State.Pending
        feeds.firstOrNull { known.getValue(it).quotes == null }?.let { return State.Failed(known.getValue(it).retryDelay == OFFLINE_DELAY) }
        return State.Ready(feeds.all { known.getValue(it).fresh(it, time) })
    }

    fun refresh(feeds: Set<RateFeed>, force: Boolean = false) = scope.launch {
        if (entries == null) {
            val saved = withContext(io) { RateFeed.entries.associateWith(::read) }
            if (entries == null) entries = saved
        }
        for (feed in feeds) {
            val entry = entries!!.getValue(feed)
            if (entry.loading || !(force || entry.pending(feed, now()))) continue
            entries = entries!! + (feed to entry.copy(loading = true))
            launch {
                val loaded = load(feed, entry)
                entries = entries!! + (feed to loaded)
            }
        }
    }

    private suspend fun load(feed: RateFeed, previous: Entry): Entry = try {
        withTimeout(timeout) {
            // Looking up an address or reading headers cannot be interrupted, so a stuck request is left behind.
            val request = CoroutineScope(io).async {
                val body = fetch(feed)
                val time = now()
                val quotes = feed.parse(body, day(time))
                check(quotes.size * 2 >= previous.quotes.orEmpty().size) { "Most rates are missing" }
                ensureActive()
                write(feed, time, body)
                Entry(quotes, time)
            }
            try { request.await() } finally { request.cancel() }
        }
    } catch (e: TimeoutCancellationException) { previous.copy(failedAt = now(), retryDelay = OFFLINE_DELAY)
    } catch (e: CancellationException) { throw e
    } catch (e: IOException) { previous.copy(failedAt = now(), retryDelay = OFFLINE_DELAY)
    } catch (e: Exception) { previous.copy(failedAt = now(), retryDelay = SERVICE_DELAY)
    } catch (e: StackOverflowError) { previous.copy(failedAt = now(), retryDelay = SERVICE_DELAY) } // Deeply nested JSON.

    private fun file(feed: RateFeed) = File(directory, "rates-${feed.name.lowercase()}")
    /** The download time, then the response as received, so saved rates pass the same checks as new ones. */
    private fun write(feed: RateFeed, time: Long, body: String) {
        runCatching {
            directory.mkdirs()
            val next = File(directory, "${file(feed).name}.new")
            next.writeText("$time\n$body")
            check(next.renameTo(file(feed)))
        }
    }
    private fun read(feed: RateFeed): Entry = runCatching {
        val file = file(feed)
        check(file.length() <= MAX_BYTES + 32)
        val (time, body) = file.readText().split('\n', limit = 2)
        Entry(feed.parse(body, day(time.toLong())), time.toLong())
    }.getOrDefault(Entry())
    private fun day(time: Long) = java.time.Instant.ofEpochMilli(time).atOffset(ZoneOffset.UTC).toLocalDate()

    companion object {
        const val MAX_BYTES = 256 * 1024
        private const val TIMEOUT = 10_000L
        private const val OFFLINE_DELAY = 60_000L
        private const val SERVICE_DELAY = 30 * 60_000L

        private suspend fun download(feed: RateFeed): String {
            val connection = URL(feed.url).openConnection() as HttpsURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000; connection.readTimeout = 5_000
            connection.setRequestProperty("User-Agent", "Droidcast")
            connection.setRequestProperty("Accept", "application/json")
            try {
                check(connection.responseCode == 200) { "HTTP ${connection.responseCode}" }
                return connection.inputStream.use { readLimited(it) }
            } finally { connection.disconnect() }
        }
        internal suspend fun readLimited(input: java.io.InputStream): String {
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = input.read(buffer)
                if (read < 0) return output.toString("UTF-8")
                output.write(buffer, 0, read)
                check(output.size() <= MAX_BYTES) { "Response is too large" }
            }
        }
    }
}
