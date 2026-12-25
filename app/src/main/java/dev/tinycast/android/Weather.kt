package dev.tinycast.android

import android.content.Context
import android.location.Address
import android.location.Geocoder
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.text.util.LocalePreferences
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.Locale
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/** The chosen city. Coordinates are kept at three decimals, about 100 metres, so nothing finer is stored or sent. */
internal class WeatherPlace private constructor(val city: String, private val north: Int, private val east: Int) {
    val latitude get() = coordinate(north)
    val longitude get() = coordinate(east)
    private fun coordinate(thousandths: Int) = (if (thousandths < 0) "-" else "") + "${Math.abs(thousandths) / 1000}." + "${Math.abs(thousandths) % 1000}".padStart(3, '0')
    fun encode(): JSONObject = JSONObject().put("city", city).put("latitude", north).put("longitude", east)
    override fun equals(other: Any?) = other is WeatherPlace && city == other.city && north == other.north && east == other.east
    override fun hashCode() = (city.hashCode() * 31 + north) * 31 + east

    companion object {
        fun of(city: String, latitude: Double, longitude: Double): WeatherPlace {
            require(city.isNotBlank() && latitude in -90.0..90.0 && longitude in -180.0..180.0) { "Invalid place" }
            return WeatherPlace(city.trim().take(80), Math.round(latitude * 1000).toInt(), Math.round(longitude * 1000).toInt())
        }
        fun decode(json: JSONObject) = of(json.getString("city"), json.getInt("latitude") / 1000.0, json.getInt("longitude") / 1000.0)
    }
}

/** One hour. [condition] is MET Norway's symbol code, such as `partlycloudy_day`. */
internal data class WeatherHour(val time: Long, val celsius: Double, val condition: String) {
    private val night get() = condition.endsWith("_night")
    val icon get() = when {
        "thunder" in condition -> "thunder"; "sleet" in condition -> "sleet"; "snow" in condition -> "snow"; "rain" in condition -> "rain"; "fog" in condition -> "fog"
        condition.startsWith("clearsky") -> if (night) "moon" else "sun"
        condition == "cloudy" -> "cloud"
        else -> if (night) "cloud-moon" else "cloud-sun"
    }
    val label get() = when (icon) {
        "thunder" -> tr(R.string.widgets_thunder); "sleet" -> tr(R.string.widgets_sleet); "snow" -> tr(R.string.widgets_snow); "rain" -> tr(R.string.widgets_rain); "fog" -> tr(R.string.widgets_fog); "sun", "moon" -> tr(R.string.widgets_clear_sky); "cloud" -> tr(R.string.widgets_cloudy)
        else -> if (condition.startsWith("fair")) tr(R.string.widgets_mostly_clear) else tr(R.string.widgets_partly_cloudy)
    }
}

/** [next] is the earliest time the service may be asked again. */
internal data class Forecast(val place: WeatherPlace, val hours: List<WeatherHour>, val fetched: Long, val next: Long, val modified: String?) {
    /** Hours not over yet. After six hours the forecast is not shown, unless the service said it is still current. */
    fun remaining(now: Long) = if (now !in fetched until maxOf(fetched + 6 * HOUR, next)) emptyList() else hours.dropWhile { it.time + HOUR <= now }
    fun encode(): JSONObject = JSONObject().put("place", place.encode()).put("fetched", fetched).put("next", next).putOpt("modified", modified)
        .put("hours", JSONArray(hours.map { JSONArray(listOf(it.time, it.celsius, it.condition)) }))

    companion object {
        const val HOUR = 3_600_000L
        private val conditionPattern = Regex("[a-z_]{1,60}")
        private fun hour(time: Long, celsius: Double, condition: String): WeatherHour {
            require(celsius in -100.0..70.0 && conditionPattern.matches(condition)) { "Invalid forecast" }
            return WeatherHour(time, celsius, condition)
        }
        fun decode(json: JSONObject): Forecast {
            val hours = json.getJSONArray("hours")
            return Forecast(WeatherPlace.decode(json.getJSONObject("place")), (0 until hours.length()).map { hours.getJSONArray(it).let { h -> hour(h.getLong(0), h.getDouble(1), h.getString(2)) } },
                json.getLong("fetched"), json.getLong("next"), json.optString("modified").ifEmpty { null })
        }
        /** Locationforecast 2.0 compact. Only the first days have hourly steps, so later steps are left out. */
        fun hours(body: String): List<WeatherHour> {
            val steps = JSONObject(body).getJSONObject("properties").getJSONArray("timeseries")
            return (0 until steps.length()).mapNotNull { index ->
                val step = steps.getJSONObject(index); val data = step.getJSONObject("data")
                val condition = data.optJSONObject("next_1_hours")?.getJSONObject("summary")?.getString("symbol_code") ?: return@mapNotNull null
                hour(Instant.parse(step.getString("time")).toEpochMilli(), data.getJSONObject("instant").getJSONObject("details").getDouble("air_temperature"), condition)
            }.sortedBy { it.time }.take(48)
        }
    }
}

/** [body] is null when the saved forecast is still current. [expires] is 0 when the service sent no expiry. */
internal class WeatherResponse(val body: String?, val expires: Long, val modified: String?)
internal class WeatherThrottled : IOException("The weather service is limiting requests")

/**
 * MET Norway forecasts for the one chosen city, with the last one kept on disk. Nothing is requested until the card asks through [refresh].
 * State is confined to the main thread; files, network and parsing run on [io].
 */
internal class Weather(private val file: File, private val io: CoroutineDispatcher = Dispatchers.IO) {
    enum class Failure { OFFLINE, SERVICE, THROTTLED }
    var now: () -> Long = System::currentTimeMillis
    var fetch: suspend (WeatherPlace, String?) -> WeatherResponse = ::download
    var forecast by mutableStateOf<Forecast?>(null); private set
    var failure by mutableStateOf<Failure?>(null); private set
    private var failedAt = 0L
    private var place: WeatherPlace? = null
    private val busy = Mutex()

    suspend fun refresh(next: WeatherPlace, retry: Boolean = false) = busy.withLock {
        if (place != next) {
            place = next; failure = null
            forecast = withContext(io) { runCatching { Forecast.decode(JSONObject(file.readText())) }.getOrNull() }?.takeIf { it.place == next }
        }
        val saved = forecast
        if (saved != null && now() in saved.fetched until saved.next) return@withLock
        val wait = if (failure == Failure.THROTTLED) THROTTLE_DELAY else RETRY_DELAY
        if (failure != null && now() - failedAt in 0 until wait && !(retry && failure != Failure.THROTTLED)) return@withLock
        try {
            forecast = withTimeout(TIMEOUT) { withContext(io) { load(next, saved) } }
            failure = null
        } catch (e: TimeoutCancellationException) { failed(Failure.OFFLINE)
        } catch (e: CancellationException) { throw e
        } catch (e: WeatherThrottled) { failed(Failure.THROTTLED)
        } catch (e: IOException) { failed(Failure.OFFLINE)
        } catch (e: Exception) { failed(Failure.SERVICE)
        } catch (e: StackOverflowError) { failed(Failure.SERVICE) } // Deeply nested JSON.
    }
    private fun failed(reason: Failure) { failure = reason; failedAt = now() }

    private suspend fun load(next: WeatherPlace, saved: Forecast?): Forecast {
        val response = fetch(next, saved?.modified)
        val time = now()
        val hours = response.body?.let(Forecast::hours) ?: checkNotNull(saved).hours
        val result = Forecast(next, hours, time, response.expires.coerceIn(time + MINIMUM_AGE, time + 24 * Forecast.HOUR), response.modified ?: saved?.modified?.takeIf { response.body == null })
        check(result.remaining(time).isNotEmpty()) { "The forecast has no hours left" }
        // The city may have been removed while the answer was on its way. Its forecast must not come back.
        currentCoroutineContext().ensureActive()
        runCatching {
            val part = File(file.path + ".new")
            part.writeText(result.encode().toString())
            check(part.renameTo(file))
        }
        return result
    }

    /** Drops the saved forecast when the user removes the city. */
    fun forget() { place = null; forecast = null; failure = null; file.delete() }

    companion object {
        const val SOURCE = "https://api.met.no/weatherapi/locationforecast/2.0/documentation"
        const val LICENSE = "https://creativecommons.org/licenses/by/4.0/"
        /** MET Norway asks for a name and a contact page. This names the app and its public repository, never the person using it. */
        val USER_AGENT = "Droidcast/${BuildConfig.VERSION_NAME} https://github.com/moikdev/droidcast"
        private const val TIMEOUT = 20_000L
        private const val RETRY_DELAY = 5 * 60_000L
        private const val THROTTLE_DELAY = 30 * 60_000L
        private const val MINIMUM_AGE = 3 * Forecast.HOUR
        private const val MAX_BYTES = 1024 * 1024

        fun address(place: WeatherPlace) = "https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=${place.latitude}&lon=${place.longitude}"

        private suspend fun download(place: WeatherPlace, modified: String?): WeatherResponse {
            val connection = URL(address(place)).openConnection() as HttpsURLConnection
            connection.connectTimeout = 8_000; connection.readTimeout = 8_000
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/json")
            if (modified != null) connection.setRequestProperty("If-Modified-Since", modified)
            try {
                val status = connection.responseCode
                if (status == 429 || status == 403) throw WeatherThrottled()
                if (status != 200 && status != 203 && !(status == 304 && modified != null)) error("HTTP $status")
                val body = if (status == 304) null else connection.inputStream.use { input ->
                    val output = ByteArrayOutputStream(); val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        check(output.size() <= MAX_BYTES) { "The response is too large" }
                    }
                    output.toString("UTF-8")
                }
                return WeatherResponse(body, connection.expiration, connection.getHeaderField("Last-Modified"))
            } finally { connection.disconnect() }
        }
    }
}

/** Cities from Android's own geocoder. Null means this device has none. */
internal class CitySearch(private val context: Context) {
    data class Match(val place: WeatherPlace, val detail: String)
    val available get() = Geocoder.isPresent()

    /** Throws [IOException] or a timeout when the provider cannot be reached. */
    suspend fun find(text: String, locale: Locale): List<Match> {
        val answer = CompletableDeferred<Result<List<Address>>>()
        // The lookup blocks and cannot be interrupted, so it gets a thread that a timeout can leave behind.
        @Suppress("DEPRECATION")
        thread(name = "city-search") { answer.complete(runCatching { Geocoder(context, locale).getFromLocationName(text, 5).orEmpty() }) }
        return withTimeout(15_000) { answer.await() }.getOrThrow().mapNotNull(::match).distinctBy { it.place }
    }
    private fun match(address: Address): Match? {
        val city = listOf(address.locality, address.subAdminArea, address.adminArea, address.featureName).firstOrNull { !it.isNullOrBlank() } ?: return null
        val detail = listOf(address.adminArea, address.countryName).filter { !it.isNullOrBlank() && it != city }.distinct().joinToString(", ")
        return runCatching { Match(WeatherPlace.of(city, address.latitude, address.longitude), detail) }.getOrNull()
    }
}

internal fun usesFahrenheit(locale: Locale): Boolean = LocalePreferences.getTemperatureUnit(locale) == LocalePreferences.TemperatureUnit.FAHRENHEIT
internal fun degrees(celsius: Double, fahrenheit: Boolean) = "${Math.round(if (fahrenheit) celsius * 9 / 5 + 32 else celsius)}°"

@Composable
internal fun weatherFace(scope: WidgetScope): WidgetFace {
    val widgets = scope.store.widgets
    val settings = WidgetAction(if (widgets.place == null) tr(R.string.widgets_choose_a_city) else tr(R.string.widgets_change_city), "settings") { scope.openSettings() }
    val place = widgets.place ?: return WidgetFace(tr(R.string.widgets_no_city_chosen), listOf(settings)) { WidgetStatus("cloud-sun", tr(R.string.widgets_weather), tr(R.string.widgets_choose_a_city)) }
    val weather = widgets.weather
    val tasks = rememberCoroutineScope()
    val now = rememberMinute()
    WhileShown(place) { while (true) { weather.refresh(place); delay(60_000) } }
    val retry = WidgetAction(tr(R.string.try_again), "command") { tasks.launch { weather.refresh(place, retry = true) } }
    val source = WidgetAction(tr(R.string.widgets_forecast_by_met_norway), "link") { scope.run(Command("web", "MET Norway", "", payload = Weather.SOURCE)) }
    // The saved forecast can be newer than the minute the card last ticked on.
    val hours = weather.forecast?.takeIf { it.place == place }?.let { it.remaining(maxOf(now, it.fetched)) }.orEmpty()
    if (hours.isEmpty()) return when (weather.failure) {
        null -> WidgetFace(tr(R.string.widgets_loading_the_forecast_for, place.city), listOf(settings)) { WidgetStatus("cloud-sun", place.city, tr(R.string.loading)) }
        Weather.Failure.OFFLINE -> WidgetFace(tr(R.string.widgets_no_connection), listOf(retry, settings)) { WidgetStatus("cloud-sun", place.city, tr(R.string.widgets_no_connection_tap_to_try_again)) }
        Weather.Failure.SERVICE -> WidgetFace(tr(R.string.widgets_forecast_unavailable), listOf(retry, settings)) { WidgetStatus("cloud-sun", place.city, tr(R.string.widgets_forecast_unavailable_tap_to_try_again)) }
        Weather.Failure.THROTTLED -> WidgetFace(tr(R.string.widgets_the_service_is_busy_droidcast_will_try_again), listOf(settings, source)) { WidgetStatus("cloud-sun", place.city, tr(R.string.widgets_the_service_is_busy_trying_again_later)) }
    }
    val fahrenheit = usesFahrenheit(Languages.device.first())
    val capacity = 1 + ((scope.room - 164.dp) / 56.dp).toInt().coerceIn(0, 8)
    val pages = scope.pages(hours.size, capacity).coerceAtMost(4)
    val page = scope.page(pages)
    val shown = hours.drop(page * capacity).take(capacity)
    val first = shown.first()
    // Android's geocoder gives no time zone, so hours count from now instead of showing a clock that could be wrong there.
    fun offset(hour: WeatherHour) = (hour.time - hours.first().time) / Forecast.HOUR
    fun ahead(hour: WeatherHour) = offset(hour).let { if (it == 0L) tr(R.string.widgets_now) else tr(R.string.widgets_hours_ahead, it) }
    fun spoken(hour: WeatherHour): String {
        val hours = offset(hour).toInt(); val warmth = degrees(hour.celsius, fahrenheit)
        return if (hours == 0) tr(R.string.widgets_now_2, warmth, hour.label) else trCount(R.plurals.widgets_in_hours, hours, warmth, hour.label)
    }
    val stale = weather.failure != null
    val actions = listOfNotNull(retry.takeIf { stale }) + turnActions(scope, pages, R.string.widgets_next_hours, R.string.widgets_previous_hours) + settings + source
    val forecast = shown.joinToString(". ", transform = ::spoken)
    return WidgetFace(if (stale) tr(R.string.widgets_forecast_stale, place.city, forecast) else tr(R.string.widgets_forecast_spoken, place.city, forecast), actions, pages) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WidgetGlyph(first.icon, PaletteTheme.ink, 30)
            Column(Modifier.weight(1f)) {
                Text(place.city, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(degrees(first.celsius, fahrenheit), fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    Text(ahead(first), fontSize = 12.sp, lineHeight = 16.sp, color = PaletteTheme.secondary, maxLines = 1)
                }
                Text(if (stale) tr(R.string.widgets_not_updated) else "MET Norway", fontSize = 11.sp, lineHeight = 15.sp, color = PaletteTheme.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            shown.drop(1).forEach { hour ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.widthIn(min = 48.dp)) {
                    Text(ahead(hour), fontSize = 11.sp, lineHeight = 15.sp, color = PaletteTheme.secondary, maxLines = 1)
                    WidgetGlyph(hour.icon, PaletteTheme.secondary, 18)
                    Text(degrees(hour.celsius, fahrenheit), fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1)
                }
            }
        }
    }
}
