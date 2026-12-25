package dev.tinycast.android

import androidx.compose.ui.unit.dp
import java.io.File
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WeatherTest {
    @get:Rule val folder = TemporaryFolder()
    private val start = Instant.parse("2026-12-23T10:20:00Z").toEpochMilli()
    private val hour = Forecast.HOUR
    private val oslo = WeatherPlace.of("Oslo", 59.913868, 10.752245)
    private var time = start
    private val requests = mutableListOf<Pair<WeatherPlace, String?>>()
    private fun body(from: Long = start, count: Int = 60, celsius: Any = 1.4, condition: String = "partlycloudy_day") = """{"type":"Feature","properties":{"meta":{},"timeseries":[${
        (0 until count).joinToString(",") { """{"time":"${Instant.ofEpochMilli(from - from % hour + it * hour)}","data":{"instant":{"details":{"air_temperature":$celsius}},"next_1_hours":{"summary":{"symbol_code":"$condition"},"details":{}}}}""" }
    },{"time":"2027-01-01T00:00:00Z","data":{"instant":{"details":{"air_temperature":0}}}}]}}"""
    private fun weather(file: File = File(folder.root, "forecast.json"), answer: () -> WeatherResponse) = Weather(file, Dispatchers.Unconfined).also {
        it.now = { time }
        it.fetch = { place, modified -> requests += place to modified; answer() }
    }

    @Test fun requestsCarryOnlyThreeDecimalsAndTheAppsOwnName() {
        assertEquals("https://api.met.no/weatherapi/locationforecast/2.0/compact?lat=59.914&lon=10.752", Weather.address(oslo))
        assertTrue(Weather.address(WeatherPlace.of("South", -0.0004, -0.0016)).endsWith("?lat=0.000&lon=-0.002"))
        assertTrue(Weather.address(WeatherPlace.of("Edge", -90.0, 179.9999)).endsWith("?lat=-90.000&lon=180.000"))
        assertTrue(Weather.USER_AGENT, Regex("Droidcast/[A-Za-z0-9.+-]+ https://github\\.com/moikdev/droidcast").matches(Weather.USER_AGENT))
        assertEquals(oslo, WeatherPlace.decode(JSONObject(oslo.encode().toString())))
        for (bad in listOf({ WeatherPlace.of(" ", 0.0, 0.0) }, { WeatherPlace.of("x", 91.0, 0.0) }, { WeatherPlace.of("x", 0.0, Double.NaN) })) assertThrows(IllegalArgumentException::class.java) { bad() }
    }

    @Test fun readsHourlyStepsAndIgnoresLaterOnes() {
        val hours = Forecast.hours(body())
        assertEquals(48, hours.size); assertEquals(WeatherHour(start - start % hour, 1.4, "partlycloudy_day"), hours.first())
        for (bad in listOf("", "[]", "{}", body(celsius = 900), body(celsius = "\"x\""), body(condition = "<b>"), body().replace("T10:", "Tten:")))
            assertThrows(bad.take(40), Exception::class.java) { Forecast.hours(bad) }
    }

    @Test fun conditionsMapToIconsAndWords() {
        fun of(code: String) = WeatherHour(0, 0.0, code).let { it.icon to it.label }
        assertEquals("sun" to "Clear", of("clearsky_day")); assertEquals("moon" to "Clear", of("clearsky_night"))
        assertEquals("cloud-sun" to "Mostly clear", of("fair_day")); assertEquals("cloud-moon" to "Partly cloudy", of("partlycloudy_night"))
        assertEquals("cloud" to "Cloudy", of("cloudy")); assertEquals("fog" to "Fog", of("fog"))
        assertEquals("thunder" to "Thunder", of("lightssnowshowersandthunder_day")); assertEquals("sleet" to "Sleet", of("heavysleet"))
        assertEquals("rain" to "Rain", of("lightrainshowers_polartwilight")); assertEquals("snow" to "Snow", of("snow"))
        assertEquals("21°", degrees(21.4, false)); assertEquals("71°", degrees(21.4, true)); assertEquals("0°", degrees(-0.4, false))
    }

    @Test fun aWiderCardShowsMoreHours() {
        assertEquals("Four pages of one hour on the narrowest card", 1, hoursPerPage(170.dp))
        assertEquals(1, hoursPerPage(219.dp)); assertEquals(2, hoursPerPage(220.dp))
        assertEquals("Four pages of nine hours on a full-width card", 9, hoursPerPage(612.dp)); assertEquals(9, hoursPerPage(2000.dp))
    }

    @Test fun waitsForTheServicesExpiryThenRevalidatesAndKeepsTheSavedHours() = runBlocking {
        val stamp = "Wed, 23 Dec 2026 10:01:02 GMT"
        var response = WeatherResponse(body(), start + 5 * hour, stamp)
        val weather = weather { response }
        weather.refresh(oslo)
        assertEquals(1, weather.forecast!!.remaining(time).first().celsius.toInt())
        time = start + 5 * hour - 1; weather.refresh(oslo); weather.refresh(oslo, retry = true)
        assertEquals("Nothing is asked before the expiry", listOf<Pair<WeatherPlace, String?>>(oslo to null), requests)
        time++; response = WeatherResponse(null, time + hour, null)
        weather.refresh(oslo)
        assertEquals(oslo to stamp, requests.last())
        assertEquals(stamp, weather.forecast!!.modified)
        assertEquals("An early expiry still waits three hours", time + 3 * hour, weather.forecast!!.next)
        assertEquals(start - start % hour + 5 * hour, weather.forecast!!.remaining(time).first().time)
        response = WeatherResponse(body(time), Long.MAX_VALUE, null); time += 3 * hour
        weather.refresh(oslo)
        assertEquals("A hostile expiry is bounded", time + 24 * hour, weather.forecast!!.next)
    }

    @Test fun reusesTheSavedForecastOnlyForTheSamePlace() = runBlocking {
        weather { WeatherResponse(body(), 0, "stamp") }.refresh(oslo)
        time += hour
        val reopened = weather { WeatherResponse(body(), 0, null) }
        reopened.refresh(oslo)
        assertEquals(1, requests.size); assertNotNull(reopened.forecast)
        reopened.refresh(WeatherPlace.of("Bergen", 60.39, 5.32))
        assertEquals(2, requests.size); assertNull("Another city must not send the first one's date", requests.last().second)
        reopened.forget()
        assertNull(reopened.forecast); assertEquals(0, folder.root.list()!!.size)
    }

    @Test fun failuresAreNamedRetriedLaterAndKeepAUsableForecast() = runBlocking {
        var answer: () -> WeatherResponse = { throw IOException() }
        val weather = weather { answer() }
        weather.refresh(oslo); assertEquals(Weather.Failure.OFFLINE, weather.failure)
        weather.refresh(oslo); assertEquals("Waits five minutes by itself", 1, requests.size)
        answer = { WeatherResponse("[".repeat(100_000), 0, null) }
        weather.refresh(oslo, retry = true); assertEquals(Weather.Failure.SERVICE, weather.failure); assertEquals(2, requests.size)
        answer = { throw WeatherThrottled() }
        time += 5 * 60_000; weather.refresh(oslo); assertEquals(Weather.Failure.THROTTLED, weather.failure)
        answer = { WeatherResponse(body(), 0, null) }
        time += 10 * 60_000; weather.refresh(oslo, retry = true); assertEquals("A busy service is left alone", 3, requests.size)
        time += 20 * 60_000; weather.refresh(oslo); assertNull(weather.failure); assertNotNull(weather.forecast)
        answer = { throw IOException() }
        time += 3 * hour; weather.refresh(oslo)
        assertEquals(Weather.Failure.OFFLINE, weather.failure); assertTrue(weather.forecast!!.remaining(time).isNotEmpty())
        time += 3 * hour
        assertTrue("Six hours is too old to show", weather.forecast!!.remaining(time).isEmpty())
    }

    @Test fun aDamagedSavedFileIsReplacedAndAForecastWithoutHoursIsRefused() = runBlocking {
        val file = File(folder.root, "forecast.json").apply { writeText("{\"place\":") }
        val weather = weather(file) { WeatherResponse(body(start - 100 * hour), 0, null) }
        weather.refresh(oslo)
        assertEquals(Weather.Failure.SERVICE, weather.failure); assertNull(weather.forecast)
    }

    @Test fun leavingTheCardCancelsTheRequestWithoutCountingAsAFailure() = runBlocking {
        val weather = weather { error("replaced") }
        val started = CompletableDeferred<Unit>()
        weather.fetch = { _, _ -> started.complete(Unit); CompletableDeferred<WeatherResponse>().await() }
        val job = launch { weather.refresh(oslo) }
        started.await(); job.cancel(); job.join()
        assertNull(weather.failure); assertNull(weather.forecast)
        weather.fetch = { _, _ -> WeatherResponse(body(), 0, null) }
        weather.refresh(oslo)
        assertNotNull(weather.forecast)
    }

    /** A blocked connection cannot be interrupted, so it can still answer after the card has gone and the city was removed. */
    @Test fun aLateAnswerDoesNotBringBackARemovedCity() = runBlocking {
        val weather = weather { error("replaced") }
        val job = launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { weather.refresh(oslo) }
        weather.fetch = { _, _ -> job.cancel(); weather.forget(); WeatherResponse(body(), 0, null) }
        job.join()
        assertNull(weather.forecast); assertNull(weather.failure)
        assertEquals(emptyList<String>(), folder.root.list()!!.toList())
    }
}
