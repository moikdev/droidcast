package dev.tinycast.android

import android.content.Context
import android.location.Address
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.time.Instant
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.awaitCancellation
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WidgetDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context: Context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val store get() = compose.activity.store
    private val widgets get() = store.widgets
    private var original = emptyMap<String, Any?>()
    private val requests = AtomicInteger()

    @Before fun setup() {
        original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        compose.waitUntil(10000) { !store.loading }
        compose.runOnUiThread {
            store.reset(); widgets.edit { WidgetLayout() }; widgets.choosePlace(null)
            widgets.weather.fetch = { _, _ -> requests.incrementAndGet(); WeatherResponse(forecast(), 0, null) }
        }
        compose.waitForIdle()
    }
    @After fun restore() { restorePalettePreferences(context, original) }

    private fun forecast(): String {
        val start = System.currentTimeMillis().let { it - it % Forecast.HOUR }
        return """{"properties":{"timeseries":[${(0..30).joinToString(",") { """{"time":"${Instant.ofEpochMilli(start + it * Forecast.HOUR)}","data":{"instant":{"details":{"air_temperature":$it}},"next_1_hours":{"summary":{"symbol_code":"cloudy"}}}}""" }}]}}"""
    }
    private fun show(vararg ids: String) { compose.runOnUiThread { widgets.edit { ids.fold(WidgetLayout()) { layout, id -> layout.add(id) } } }; compose.waitForIdle() }
    private fun press(code: Int, meta: Int = 0) { compose.waitForIdle(); device.pressKeyCode(code, meta); compose.waitForIdle() }
    /** One physical hold: a first press followed by repeats, then the release. */
    private fun hold(code: Int, repeats: Int) {
        compose.waitForIdle()
        val down = SystemClock.uptimeMillis()
        fun event(action: Int, repeat: Int) = instrumentation.sendKeySync(KeyEvent(down, SystemClock.uptimeMillis(), action, code, repeat, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD))
        for (repeat in 0..repeats) event(KeyEvent.ACTION_DOWN, repeat)
        event(KeyEvent.ACTION_UP, 0); compose.waitForIdle()
    }
    private fun card(id: String) = compose.onNodeWithTag("widget-$id")
    private fun spoken(id: String) = card(id).fetchSemanticsNode().config[SemanticsProperties.ContentDescription].joinToString()
    private fun firstResult() = compose.onNodeWithTag("result-${store.results().first().id}")
    private fun choose(tag: String) { compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag(tag)); compose.onNodeWithTag(tag).performClick(); compose.waitForIdle() }

    @Test fun theRowTakesNoSpaceUntilItIsUsedAndTheFirstCharacterRemovesIt() {
        compose.onNodeWithTag("widget-row").assertDoesNotExist()
        val without = firstResult().fetchSemanticsNode().boundsInRoot
        show("worldClocks", "memory")
        card("worldClocks").assertIsDisplayed(); card("memory").assertIsDisplayed()
        assertTrue(firstResult().fetchSemanticsNode().boundsInRoot.top > without.top)
        firstResult().assertIsSelected(); card("worldClocks").assertIsNotSelected()
        compose.onNodeWithTag("search").performTextInput(" ")
        compose.onNodeWithTag("widget-row").assertDoesNotExist()
        compose.onNodeWithTag("search").performTextClearance()
        card("memory").assertIsDisplayed()
        compose.runOnUiThread { store.filter("Notes") }; compose.waitForIdle()
        compose.onNodeWithTag("widget-row").assertDoesNotExist()
        compose.runOnUiThread { store.reset(); widgets.edit { it.copy(hidden = true) } }; compose.waitForIdle()
        compose.onNodeWithTag("widget-row").assertDoesNotExist()
        assertEquals(without, firstResult().fetchSemanticsNode().boundsInRoot)
    }

    @Test fun keysReachMoveLeaveAndRunCards() {
        show("worldClocks", "memory", "network")
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN)
        hold(KeyEvent.KEYCODE_DPAD_UP, 6)
        assertNull("Holding Up stops at the first result", widgets.selected); assertEquals(0, store.selected)
        press(KeyEvent.KEYCODE_DPAD_UP)
        card("worldClocks").assertIsSelected(); firstResult().assertIsNotSelected()
        press(KeyEvent.KEYCODE_DPAD_LEFT); assertEquals("worldClocks", widgets.selected)
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }; card("network").assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_DOWN); assertNull(widgets.selected); firstResult().assertIsSelected()
        press(KeyEvent.KEYCODE_DPAD_UP)
        compose.onNodeWithTag("primary-action").assertTextContains("Copy time", substring = true)
        press(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(5000) { store.message == "Copied to clipboard" }
        press(KeyEvent.KEYCODE_A)
        compose.waitUntil(5000) { store.query == "a" }; assertNull(widgets.selected)
        compose.onNodeWithTag("search").performTextClearance()
        firstResult().assertIsSelected()
    }

    @Test fun actionsOpenByKeyHoldAndButtonAndArrangeTheRow() {
        show("worldClocks", "memory")
        press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_K, KeyEvent.META_CTRL_ON)
        choose("widget-Width 75%")
        assertEquals(listOf(9, 3), widgets.layout.slots.map { it.span })
        card("memory").performTouchInput { longClick() }; compose.waitForIdle()
        card("memory").assertIsSelected()
        choose("widget-Move left")
        assertEquals(listOf("memory", "worldClocks"), widgets.layout.slots.map { it.id })
        compose.onNodeWithTag("actions-button").performClick(); compose.waitForIdle()
        choose("widget-Remove widget")
        assertEquals(WidgetLayout().add("worldClocks"), widgets.layout); assertNull(widgets.selected)
        firstResult().assertIsSelected()
    }

    @Test fun holdingAResultAfterSelectingACardOpensThatResultsActions() {
        show("worldClocks", "memory")
        press(KeyEvent.KEYCODE_DPAD_UP); card("worldClocks").assertIsSelected()
        val first = store.results().first()
        firstResult().performTouchInput { longClick() }; compose.waitForIdle()
        card("worldClocks").assertIsNotSelected(); assertEquals(first.id, store.actionCommand?.id)
        compose.onNodeWithTag("inline-menu-search").assertIsDisplayed()
        press(KeyEvent.KEYCODE_ESCAPE)
        assertNull(store.dialog); firstResult().assertIsSelected()
    }

    @Test fun coverArtOfAnyShapeStaysSmall() {
        for ((width, height) in listOf(20 to 6000, 6000 to 20, 1 to 1, 640 to 480)) {
            val art = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
            val kept = cover(art)
            assertEquals("$width x $height", 120 to 120, kept.width to kept.height)
        }
    }

    @Test fun widthKeysStepTheSelectedCard() {
        show("worldClocks", "memory")
        fun spans() = widgets.layout.slots.map { it.span }
        val ctrl = KeyEvent.META_CTRL_ON
        press(KeyEvent.KEYCODE_EQUALS, ctrl); assertEquals("No card is selected", listOf(6, 6), spans())
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_EQUALS, ctrl); assertEquals(listOf(8, 4), spans())
        press(KeyEvent.KEYCODE_EQUALS, ctrl or KeyEvent.META_SHIFT_ON); assertEquals(listOf(9, 3), spans())
        press(KeyEvent.KEYCODE_EQUALS, ctrl); assertEquals("Widest already", listOf(9, 3), spans())
        repeat(5) { press(KeyEvent.KEYCODE_MINUS, ctrl) }; assertEquals(listOf(3, 9), spans())
        card("worldClocks").assertIsSelected(); assertEquals("", store.query)
    }

    @Test fun twelveClocksAreAllReachableByPage() {
        show("worldClocks", "memory", "network", "weather")
        val zones = listOf("Europe/London", "Asia/Tokyo", "America/New_York", "Asia/Jakarta", "Asia/Kolkata", "Australia/Sydney", "Africa/Cairo", "America/Sao_Paulo", "Europe/Paris", "Asia/Dubai", "Pacific/Auckland", "UTC")
        compose.runOnUiThread { widgets.edit { it.copy(zones = zones) } }; compose.waitForIdle()
        press(KeyEvent.KEYCODE_DPAD_UP)
        val pages = mutableSetOf(spoken("worldClocks"))
        assertTrue(pages.first(), pages.first().contains("Page 1 of 4"))
        repeat(3) { press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.META_CTRL_ON or KeyEvent.META_SHIFT_ON); pages += spoken("worldClocks") }
        assertEquals(4, pages.size)
        for (city in listOf("London", "Jakarta", "Cairo", "Auckland")) assertTrue(city, pages.any { it.contains(city) })
    }

    @Test fun samplingStopsWhenTypingOrHidden() {
        show("memory", "network")
        fun latest() = widgets.memory.samples.lastOrNull()?.time ?: 0
        compose.waitUntil(8000) { widgets.memory.samples.size > 2 && widgets.network.samples.size > 1 }
        fun assertStill(state: String) { Thread.sleep(300); val at = latest() to widgets.network.samples.lastOrNull()?.time; Thread.sleep(2500); assertEquals(state, at, latest() to widgets.network.samples.lastOrNull()?.time) }
        compose.onNodeWithTag("search").performTextInput("a"); compose.waitForIdle()
        assertStill("typing")
        fun assertResumes() { val before = latest(); compose.waitUntil(5000) { latest() > before } }
        compose.onNodeWithTag("search").performTextClearance(); assertResumes()
        compose.runOnUiThread { store.filter("Notes") }; compose.waitForIdle()
        assertStill("another category")
        compose.runOnUiThread { store.reset() }; assertResumes()
        compose.runOnUiThread { widgets.edit { it.copy(hidden = true) } }; compose.waitForIdle()
        assertStill("switched off")
        compose.runOnUiThread { widgets.edit { it.copy(hidden = false) } }; assertResumes()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        assertStill("hidden")
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        val hidden = latest(); compose.waitUntil(5000) { latest() > hidden }
        assertTrue("The pause is a gap, not a joined line", widgets.memory.samples.count { it.starts } >= 2)
    }

    @Test fun weatherAsksForNothingUntilACityIsChosen() {
        show("weather")
        assertTrue(spoken("weather").contains("No city chosen"))
        compose.onNodeWithText("Choose a city").assertDoesNotExist() // Spoken once, by the card itself.
        Thread.sleep(1200); assertEquals(0, requests.get())
        compose.runOnUiThread { widgets.choosePlace(WeatherPlace.of("Oslo", 59.9139, 10.7522)) }
        compose.waitUntil(5000) { spoken("weather").contains("MET Norway") }
        assertTrue(spoken("weather"), spoken("weather").contains("Oslo. Now") && spoken("weather").contains("Cloudy"))
        assertEquals(1, requests.get())
        compose.onNodeWithTag("search").performTextInput("a"); compose.onNodeWithTag("search").performTextClearance()
        compose.waitUntil(5000) { spoken("weather").contains("MET Norway") }
        assertEquals("Reopening uses the saved forecast", 1, requests.get())
        compose.runOnUiThread { widgets.choosePlace(null) }; compose.waitForIdle()
        assertTrue(spoken("weather").contains("No city chosen"))
        assertFalse(context.cacheDir.resolve("weather-forecast.json").exists())
    }

    @Test fun weatherTurnsItsPagesAndSaysWhenItCannotUpdate() {
        var answer: () -> WeatherResponse = { WeatherResponse(forecast(), 0, null) }
        compose.runOnUiThread { widgets.weather.fetch = { _, _ -> requests.incrementAndGet(); answer() } }
        fun choose(city: String, latitude: Double) = compose.runOnUiThread { widgets.choosePlace(WeatherPlace.of(city, latitude, 10.0)) }
        fun says(text: String) = compose.waitUntil("$text, not ${spoken("weather")}", 5000) { spoken("weather").contains(text) }
        show("weather", "worldClocks", "memory", "network")
        choose("Oslo", 59.9); says("Oslo. Now")
        press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_ENTER)
        says("Page 2 of 4"); assertTrue(spoken("weather"), spoken("weather").contains("In 1 hour"))

        answer = { throw java.io.IOException() }
        choose("Bergen", 60.3); says("No connection")
        assertEquals("Waits before asking again by itself", 2, requests.get())
        compose.onNodeWithTag("primary-action").assertTextContains("Try again", substring = true)
        answer = { WeatherResponse(forecast(), 0, null) }
        press(KeyEvent.KEYCODE_ENTER); says("Bergen. ")
        assertEquals(3, requests.get())

        // Four hours later the service cannot be reached. The saved hours are still useful.
        answer = { throw java.io.IOException() }
        compose.runOnUiThread { widgets.weather.now = { System.currentTimeMillis() + 4 * Forecast.HOUR } }
        compose.onNodeWithTag("search").performTextInput("a"); compose.onNodeWithTag("search").performTextClearance()
        says("Not updated"); assertTrue(spoken("weather"), spoken("weather").contains("Bergen. "))

        answer = { throw WeatherThrottled() }
        choose("Bodo", 67.2); says("The service is busy")
    }

    @Test fun tryingAgainStopsWhenThePaletteIsLeft() {
        val started = CountDownLatch(1); val stopped = CountDownLatch(1)
        compose.runOnUiThread { widgets.weather.fetch = { _, _ -> throw java.io.IOException() } }
        show("weather"); compose.runOnUiThread { widgets.choosePlace(WeatherPlace.of("Oslo", 59.9139, 10.7522)) }
        compose.waitUntil(5000) { spoken("weather").contains("No connection") }
        compose.runOnUiThread { widgets.weather.fetch = { _, _ -> started.countDown(); try { awaitCancellation() } finally { stopped.countDown() } } }
        card("weather").performClick()
        assertTrue("Asks again at once", started.await(5, TimeUnit.SECONDS))
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        // A request that nothing stops runs into its own time limit after 20 seconds.
        assertTrue("The request outlived the palette", stopped.await(5, TimeUnit.SECONDS))
    }

    @Test fun graphCardsOpenAndroidsOwnScreens() {
        show("memory", "network")
        val instrumentation = instrumentation
        val opened = java.util.Collections.synchronizedList(mutableListOf<String?>())
        // Answering the request keeps the palette and the device where they are.
        val monitor = object : android.app.Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: android.content.Intent) = android.app.Instrumentation.ActivityResult(0, null).also { opened += intent.action }
        }
        compose.waitUntil(8000) { spoken("memory").contains(" used") && spoken("network").contains("Download") }
        instrumentation.addMonitor(monitor)
        try {
            compose.runOnUiThread { widgets.runPrimary("network"); widgets.runPrimary("memory") }
            compose.waitUntil(5000) { opened.size == 2 }
        } finally { instrumentation.removeMonitor(monitor) }
        assertEquals(listOf(android.provider.Settings.ACTION_WIFI_SETTINGS, android.provider.Settings.ACTION_APPLICATION_SETTINGS), opened.toList())
    }

    @Test fun cardsStayWholeAndReachableAtLargeText() {
        try {
            device.executeShellCommand("settings put system font_scale 2.0")
            compose.waitUntil(15000) { compose.activity.resources.configuration.fontScale == 2f }
            show("worldClocks", "memory", "network", "weather")
            val row = compose.onNodeWithTag("widget-row").fetchSemanticsNode().boundsInRoot
            val density = compose.activity.resources.displayMetrics.density
            for (id in listOf("worldClocks", "memory", "network", "weather")) {
                card(id).performScrollTo()
                val bounds = card(id).fetchSemanticsNode().boundsInRoot
                assertTrue("$id is ${bounds.width / density} dp", bounds.width >= minOf(319 * density, row.width - 2))
                assertTrue("$id inside the row", bounds.left >= row.left - 1 && bounds.right <= row.right + 1)
                assertTrue(bounds.height >= 48 * density)
            }
        } finally {
            device.executeShellCommand("settings put system font_scale 1.0")
            compose.waitUntil(15000) { compose.activity.resources.configuration.fontScale == 1f }
        }
    }

    @Test fun nowPlayingNeedsAccessThenFollowsAndControlsTheSession() {
        val listener = "dev.tinycast.android/dev.tinycast.android.MediaAccessService"
        // Android 8.0 has no shell command for this, so the test edits the same setting Android's switch writes.
        val before = device.executeShellCommand("settings get secure enabled_notification_listeners").trim()
        fun access(on: Boolean) {
            if (Build.VERSION.SDK_INT > 26) device.executeShellCommand("cmd notification ${if (on) "allow" else "disallow"}_listener $listener")
            else {
                val others = before.split(':').filter { it.isNotEmpty() && it != "null" && it != listener }
                val value = (others + listOfNotNull(listener.takeIf { on })).joinToString(":")
                device.executeShellCommand(if (value.isEmpty()) "settings delete secure enabled_notification_listeners" else "settings put secure enabled_notification_listeners $value")
            }
        }
        val paused = AtomicInteger(); val played = AtomicInteger()
        var session: MediaSession? = null
        fun state(value: Int) = PlaybackState.Builder().setState(value, 0, 1f).setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT).build()
        try {
            access(false)
            show("nowPlaying")
            compose.waitUntil(5000) { spoken("nowPlaying").contains("Needs access") }
            compose.runOnUiThread {
                session = MediaSession(context, "widget test").apply {
                    setCallback(object : MediaSession.Callback() {
                        override fun onPause() { paused.incrementAndGet(); setPlaybackState(state(PlaybackState.STATE_PAUSED)) }
                        override fun onPlay() { played.incrementAndGet(); setPlaybackState(state(PlaybackState.STATE_PLAYING)) }
                    })
                    setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Test song").putString(MediaMetadata.METADATA_KEY_ARTIST, "Test artist").build())
                    setPlaybackState(state(PlaybackState.STATE_PLAYING)); isActive = true
                }
            }
            access(true)
            compose.waitUntil(5000) { MediaAccessService.granted(context) }
            // Android connects the service, which then disconnects itself. Android lists it as snoozed only after that.
            compose.waitUntil("the listener disconnects", 10000) {
                device.executeShellCommand("dumpsys notification").substringAfter("Snoozed notification listeners", "").substringBefore("\n\n").contains("MediaAccessService")
            }
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(5000) { spoken("nowPlaying").contains("Test song") }
            assertTrue(spoken("nowPlaying"), spoken("nowPlaying").contains("Test artist") && spoken("nowPlaying").contains("Playing"))
            press(KeyEvent.KEYCODE_DPAD_UP); press(KeyEvent.KEYCODE_ENTER)
            compose.waitUntil(5000) { paused.get() == 1 && spoken("nowPlaying").contains("Paused") }
            card("nowPlaying").performClick()
            compose.waitUntil(5000) { played.get() == 1 && spoken("nowPlaying").endsWith("Playing") }
            compose.runOnUiThread { session!!.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, "Second song").build()) }
            compose.waitUntil(5000) { spoken("nowPlaying").contains("Second song") }
            compose.runOnUiThread { session!!.release() }
            compose.waitUntil(5000) { !spoken("nowPlaying").contains("Second song") }
        } finally {
            compose.runOnUiThread { session?.release() }
            access(false)
        }
    }

    @Test fun backupCarriesTheLayoutAndClocksButNeverTheWeatherCity() {
        val layout = WidgetLayout(listOf(WidgetSlot("weather", 8), WidgetSlot("worldClocks", 4)), hidden = true, zones = listOf("Asia/Jakarta", "UTC"))
        compose.runOnUiThread { widgets.edit { layout }; widgets.choosePlace(WeatherPlace.of("Longyearbyen", 78.223, 15.646)) }
        val text = BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet())
        assertFalse(text.contains("Longyearbyen")); assertFalse(text.contains("78"))
        val only = BackupCodec.encode(store.backupSnapshot(), setOf(BackupCategory.PREFERENCES))
        assertEquals("No new version is needed", 1, JSONObject(only).getInt("version"))
        val document = BackupCodec.decode(only)
        assertEquals(layout, document.data.widgets)
        fun plan(current: WidgetLayout?, data: BackupData, policy: RestorePolicy) = BackupPlanner.plan(BackupData(widgets = current), BackupDocument(data, setOf(BackupCategory.PREFERENCES)), setOf(BackupCategory.PREFERENCES), policy, emptyMap()).data.widgets
        val mine = WidgetLayout().add("memory")
        assertEquals(mine, plan(mine, document.data, RestorePolicy.MERGE)); assertEquals(layout, plan(null, document.data, RestorePolicy.MERGE))
        assertEquals(layout, plan(mine, document.data, RestorePolicy.REPLACE))
        assertEquals("An older backup leaves the row alone", mine, plan(mine, BackupData(), RestorePolicy.REPLACE))
        val untouched = BackupCodec.encode(BackupData(), setOf(BackupCategory.PREFERENCES))
        assertFalse(JSONObject(untouched).getJSONObject("categories").getJSONObject("PREFERENCES").has("widgets"))
        val broken = JSONObject(only).apply { getJSONObject("categories").getJSONObject("PREFERENCES").getJSONObject("widgets").put("cards", org.json.JSONArray("[{\"id\":\"weather\",\"span\":5}]")) }
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(broken.toString()) }
    }

    @Test fun typedCityAndTimeZoneSurviveRotation() {
        show("worldClocks", "weather")
        compose.runOnUiThread { widgets.choosePlace(WeatherPlace.of("Oslo", 59.9139, 10.7522)) }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ActivityScenario.launch<SettingsActivity>(android.content.Intent(context, SettingsActivity::class.java).putExtra("page", "widgets")).use { settings ->
            compose.onNodeWithTag("clock-search").performScrollTo().performTextReplacement("jakarta")
            compose.onNodeWithTag("weather-change").performScrollTo().performClick()
            compose.onNodeWithTag("weather-search").performScrollTo().performTextReplacement("Bergen, Norway")
            compose.waitForIdle()
            settings.recreate(); compose.waitForIdle()
            for ((tag, text) in listOf("clock-search" to "jakarta", "weather-search" to "Bergen, Norway")) {
                compose.onNodeWithTag(tag).assertTextContains(text)
                assertEquals("Typing goes on after the text", TextRange(text.length), compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.TextSelectionRange])
            }
        }
    }

    @Test fun citySearchNamesEveryOutcomeAndDropsALateAnswer() {
        show("weather")
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ActivityScenario.launch<SettingsActivity>(android.content.Intent(context, SettingsActivity::class.java).putExtra("page", "widgets")).use { settings ->
            fun change(edit: (Widgets) -> Unit) { settings.onActivity { edit(it.store.widgets) }; compose.waitForIdle() }
            change { it.weather.fetch = { _, _ -> requests.incrementAndGet(); throw java.io.IOException() } }
            // Choosing and removing a city draws the section again.
            fun geocoder(present: Boolean) = change { it.cities.available = { present }; it.choosePlace(WeatherPlace.of("Oslo", 59.9139, 10.7522)) }.also { change { it.choosePlace(null) } }
            geocoder(false)
            compose.onNodeWithText("This device has no city search", substring = true).assertExists()
            compose.onNodeWithTag("weather-search").assertDoesNotExist()
            geocoder(true)
            val late = CountDownLatch(1); val answered = CountDownLatch(1)
            fun address(city: String) = Address(Locale.US).apply { locality = city; countryName = "Norway"; latitude = 60.39299; longitude = 5.32415 }
            change { it.cities.lookup = { text, _ -> when (text) {
                "Nowhere" -> emptyList()
                "Offline" -> throw java.io.IOException()
                "Slow" -> { late.await(10, TimeUnit.SECONDS); answered.countDown(); listOf(address("Slow")) }
                else -> listOf(address("Bergen"))
            } } }
            fun search(text: String) {
                compose.onNodeWithTag("weather-search").performScrollTo().performTextReplacement(text)
                compose.onNodeWithTag("weather-find").performScrollTo().performClick()
            }
            fun message(text: String) = compose.waitUntil(text, 5000) { compose.onAllNodes(hasTestTag("weather-message") and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
            search("Nowhere"); message("No city found")
            search("Offline"); message("City search is unavailable right now")
            search("Slow"); compose.onNodeWithTag("weather-find").assertTextContains("Searching…")
            compose.onNodeWithTag("weather-search").performTextReplacement("Bergen")
            late.countDown(); assertTrue(answered.await(5, TimeUnit.SECONDS)); Thread.sleep(500); compose.waitForIdle()
            compose.onNodeWithTag("weather-pick-0").assertDoesNotExist(); compose.onNodeWithTag("weather-message").assertDoesNotExist()
            compose.onNodeWithTag("weather-find").performScrollTo().performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("weather-pick-0").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("weather-pick-0").performScrollTo().performClick(); compose.waitForIdle()
            compose.onNodeWithTag("weather-city").assertTextEquals("Bergen")
            change { assertEquals(WeatherPlace.of("Bergen", 60.393, 5.324), it.place) }
            compose.onNodeWithText("Weather data from MET Norway, licensed under CC BY 4.0", substring = true).assertExists()
            assertEquals("Choosing a city asks for no forecast by itself", 0, requests.get())
        }
    }

    @Test fun settingsAddReplaceResizeMoveUndoAndSwitchOff() {
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        ActivityScenario.launch<SettingsActivity>(android.content.Intent(context, SettingsActivity::class.java).putExtra("page", "widgets")).use { settings ->
            fun layout(): WidgetLayout { compose.waitForIdle(); var value = WidgetLayout(); settings.onActivity { value = it.store.widgets.layout }; return value }
            fun tap(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
            fun pick(tag: String) { compose.onNodeWithTag(tag).performClick(); compose.waitForIdle() }
            compose.onNodeWithTag("widgets-switch").assertIsNotEnabled()
            for (id in listOf("worldClocks", "weather", "memory", "network")) tap("widget-add-$id")
            assertEquals(listOf(3, 3, 3, 3), layout().slots.map { it.span })
            compose.onNodeWithTag("widget-add-nowPlaying").assertDoesNotExist()
            tap("widget-replace-nowPlaying"); pick("replace-weather")
            assertEquals(listOf("worldClocks", "nowPlaying", "memory", "network"), layout().slots.map { it.id })
            compose.onNodeWithTag("media-access").performScrollTo().assertTextContains("Access is off")
            tap("widgets-undo"); assertEquals("weather", layout().slots[1].id)
            tap("widget-remove-network"); tap("widget-remove-weather")
            tap("widget-width-worldClocks"); pick("width-8")
            assertEquals(listOf(8, 4), layout().slots.map { it.span })
            tap("widget-right-worldClocks")
            assertEquals(listOf(WidgetSlot("memory", 4), WidgetSlot("worldClocks", 8)), layout().slots)
            compose.onNodeWithTag("clock-search").performScrollTo().performTextReplacement("jakarta"); compose.waitForIdle()
            tap("clock-pick-Asia/Jakarta"); tap("clock-remove-Asia/Tokyo")
            assertEquals(listOf("Europe/London", "America/New_York", "Asia/Jakarta"), layout().zones)
            tap("widgets-switch")
            assertTrue(layout().hidden); assertEquals(2, layout().slots.size)
        }
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED); compose.waitForIdle()
        assertTrue("The palette follows Settings", widgets.layout.hidden)
        compose.onNodeWithTag("widget-row").assertDoesNotExist()
    }
}
